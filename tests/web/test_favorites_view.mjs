/* SPDX-License-Identifier: MIT */
import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import vm from "node:vm";

const source = fs.readFileSync(new URL("../../web/app.js", import.meta.url), "utf8");
const html = fs.readFileSync(new URL("../../web/index.html", import.meta.url), "utf8");

// 只提取应用顶层函数，不启动播放器、桌面桥或网络请求。
function extract(name) {
  const match = source.match(new RegExp(`^  (?:async )?function ${name}\\([^]*?^  }`, "m"));
  assert.ok(match, `缺少函数 ${name}`);
  return match[0];
}

const functions = [
  "initialFavState", "currentFavFolder", "getVisibleFavItems", "setFavSelectMode",
  "toggleFavSelection", "selectFavItems", "resetFavState", "leaveFavView",
  "handleFavError", "loadFavFolders", "loadFavItems", "importFavSelection",
  "favFolderCompositeKey", "fetchAllItemsForFolderEntry", "importWholeCurrentFavFolder",
  "getBatchSubVisibleFolders", "syncBatchSubSummaryUI", "reloadBatchSubscribedFolders",
  "confirmBatchSubscribedImport", "quickResolveAndPlay",
  "canCloseModal", "isTopModalCloseBlocked", "closeModal", "closeTopModal", "registerModal",
  "buildPreviewTrackId", "findLibraryTrackForItem", "mergeDiscoverItems",
  "getDiscoverSource", "resolveCurrentSourceView", "syncLibraryViewToolbar",
  "refreshAuthStatusInBackground", "favEmptyState", "renderCardsIntoRecommendGrid",
].map(extract).join("\n");

const folders = [{ id: 7, title: "钢琴", count: 3 }, { id: 8, title: "民谣", count: 1 }];
const items = [
  { bvid: "BV1", title: "Night", artist: "小雨", cid: 0 },
  { bvid: "BV2", title: "清晨", artist: "Night Sky", cid: 0 },
  { bvid: "BV3", title: "黄昏", artist: "小雨", cid: 0 },
];

function setup() {
  const toolbar = { style: {} };
  const elements = {
    favCreatePl: { checked: false },
    stageScroll: {},
    recommendGrid: { replaceChildren() {} },
    favStrip: { replaceChildren() {} },
  };
  const state = {
    view: "bili_fav", search: "", tracks: [], settings: { hasCookie: true },
    favImporting: false,
  };
  const ctx = vm.createContext({
    state, toolbar, favSeq: 0, authRevision: 0, authRefreshInFlight: false,
    document: { querySelector: (selector) => selector === ".stage-top-actions" ? toolbar : null },
    $: (id) => elements[id],
    renderStage() {}, updateAudioModeUI() {}, showToast() {},
  });
  vm.runInContext(functions, ctx);
  Object.assign(state, ctx.initialFavState(), {
    favFolders: folders, favSelectedFolderId: 7, favItems: items, favPage: 1,
  });
  return ctx;
}

test("B 站收藏夹紧邻音乐推荐，两个旧入口均跳转到一级视图", () => {
  assert.match(html, /data-view="recommend"[^]*?<\/button>\s*<button[^>]+data-view="bili_fav"[^]*?<span>B 站收藏夹<\/span>/);
  assert.match(html, /data-view="favorites"/);
  assert.doesNotMatch(html + source, /favImportModal/i);
  for (const id of ["openFavImportBtn", "topFavImportBtn"]) {
    assert.ok(source.includes(`$("${id}").onclick = () => switchView("bili_fav")`));
  }
});

test("按视频与分 P 切换勾选，全选未入库排除已入库的零 cid 条目", () => {
  const ctx = setup();
  const { state } = ctx;
  state.tracks = [{ bvid: "BV1", cid: 9 }];
  ctx.setFavSelectMode(true);
  ctx.toggleFavSelection(items[0]);
  ctx.toggleFavSelection({ ...items[0], cid: 2 });
  assert.equal(state.favSelectedKeys.size, 2);
  ctx.toggleFavSelection({ ...items[0] });
  assert.equal(state.favSelectedKeys.size, 1);
  ctx.selectFavItems(true);
  assert.deepEqual([...state.favSelectedKeys], ["preview_BV2_0", "preview_BV3_0"]);
  ctx.selectFavItems(false);
  assert.equal(state.favSelectedKeys.size, 3);
  ctx.setFavSelectMode(false);
  assert.equal(state.favSelectedKeys.size, 0);
});

test("夹内筛选匹配标题和 UP 主，全选本页限于可见结果", () => {
  const ctx = setup();
  ctx.state.search = "  niGHT ";
  assert.deepEqual(ctx.getVisibleFavItems(), items.slice(0, 2));
  ctx.selectFavItems(false);
  assert.equal(ctx.state.favSelectedKeys.size, 2);
  ctx.state.search = "黄昏";
  assert.deepEqual(ctx.getVisibleFavItems(), [items[2]]);
});

test("队列来源定位到收藏夹，空曲库操作栏只在曲库显示", () => {
  const ctx = setup();
  ctx.state.queueSource = ctx.getDiscoverSource();
  assert.deepEqual({ ...ctx.state.queueSource }, { type: "bili_fav", id: "7", label: "收藏夹 · 钢琴" });
  assert.equal(ctx.resolveCurrentSourceView(), "bili_fav");
  ctx.syncLibraryViewToolbar(0);
  assert.equal(ctx.toolbar.style.display, "none");
  ctx.state.view = "favorites";
  ctx.syncLibraryViewToolbar(0);
  assert.equal(ctx.toolbar.style.display, "flex");
});

function createDeferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

test("后台检测登出后清空多选与缓存，未完成的目录请求不能回填", async () => {
  const ctx = setup();
  const { state } = ctx;
  const pending = createDeferred();
  ctx.api = () => pending.promise;
  const loading = ctx.loadFavFolders(true);
  ctx.setFavSelectMode(true);
  ctx.toggleFavSelection(items[0]);
  ctx.api = async () => ({ loggedIn: false });
  await ctx.refreshAuthStatusInBackground();
  pending.resolve({ folders });
  await loading;
  assert.equal(state.favSelectedFolderId, null);
  assert.equal(state.favItems.length + state.favFolders.length, 0);
  assert.equal(state.favSelectMode, false);
  assert.equal(state.favSelectedKeys.size, 0);
  assert.equal(state.favLoading, false);
  assert.equal(ctx.favEmptyState()[1], "重新登录");
});

test("切夹与离开视图使慢响应失效，重复分页终止加载", async () => {
  const ctx = setup();
  const pending = createDeferred();
  ctx.api = () => pending.promise;
  const first = ctx.loadFavItems(7);
  const urls = [];
  ctx.api = async (url) => {
    urls.push(url);
    return { items: [items[1]], hasMore: true };
  };
  await ctx.loadFavItems(8);
  pending.resolve({ items });
  await first;
  assert.equal(ctx.state.favSelectedFolderId, 8);
  assert.equal(ctx.state.favHasMore, true);
  await ctx.loadFavItems(8, true);
  assert.equal(ctx.state.favItems.length, 1);
  assert.equal(ctx.state.favHasMore, false);
  assert.deepEqual(urls, ["/api/fav/items?media_id=8&page=1", "/api/fav/items?media_id=8&page=2"]);
  const leaving = ctx.loadFavItems(7);
  ctx.leaveFavView();
  await leaving;
  assert.equal(ctx.state.favItems.length, 0);
});

test("未登录不请求，鉴权失效清缓存，普通网络错误可重试", async () => {
  const ctx = setup();
  ctx.state.settings.hasCookie = false;
  ctx.resetFavState();
  await ctx.loadFavFolders();
  assert.equal(ctx.favEmptyState()[1], "扫码 / Cookie 登录");
  ctx.state.settings.hasCookie = true;
  ctx.api = async () => { throw new Error("网络异常"); };
  await ctx.loadFavFolders();
  assert.equal(ctx.favEmptyState()[1], "重试");
  ctx.api = async () => { throw new Error("请先扫码登录 B 站账号后再读取收藏夹"); };
  await ctx.loadFavFolders();
  assert.equal(ctx.state.settings.hasCookie, false);
  assert.equal(ctx.favEmptyState()[1], "重新登录");
});

test("确认导入防重入，按原顺序提交、截断歌单名并刷新曲库", async () => {
  const ctx = setup();
  ctx.state.favFolders = [{ id: 7, title: "长".repeat(30) }];
  ctx.setFavSelectMode(true);
  ctx.$("favCreatePl").checked = true;
  ctx.toggleFavSelection(items[2]);
  ctx.toggleFavSelection(items[0]);
  const calls = [];
  ctx.api = async (url, options) => {
    calls.push([url, options.method, JSON.parse(options.body)]);
    return { added: [items[2]] };
  };
  let reloads = 0;
  ctx.loadLibrary = async () => { reloads++; };
  await Promise.all([ctx.importFavSelection(), ctx.importFavSelection()]);
  assert.deepEqual(calls, [["/api/tracks/import", "POST", {
    items: [items[0], items[2]], newPlaylistName: "长".repeat(28),
  }]]);
  assert.equal(reloads, 1);
  assert.equal(ctx.state.favSelectMode, false);
  assert.equal(ctx.state.favImporting, false);
});

test("共享卡片默认试听和右键菜单，多选时点击、回车和空格只切换勾选", () => {
  const ctx = setup();
  const grid = ctx.$("recommendGrid");
  grid.removeAttribute = () => {};
  grid.appendChild = (card) => { grid.card = card; };
  ctx.document.createElement = () => ({
    dataset: {},
    setAttribute(name, value) { this[name] = value; },
    querySelector() { return {}; },
  });
  const calls = [];
  Object.assign(ctx, {
    resolveDiscoverTrack: () => ({ id: "track" }),
    escapeHtml: String, fmtTime: String, fmtViews: String, MUSIC_NOTE_FALLBACK_SVG: "",
    playDiscoverFeed: (_, index) => calls.push(["play", index]),
    openDiscoverContextMenu: (_, item) => calls.push(["menu", item.bvid]),
  });
  const feed = [items[0]];
  ctx.renderCardsIntoRecommendGrid(feed, "");
  grid.card.onclick();
  grid.card.oncontextmenu({ preventDefault() {} });
  ctx.renderCardsIntoRecommendGrid(feed, "", {
    selectionMode: true,
    selectedKeys: ctx.state.favSelectedKeys,
    onToggleSelect: ctx.toggleFavSelection,
  });
  const { card } = grid;
  assert.match(card.innerHTML, /已在曲库 ✓/);
  assert.equal(card["aria-pressed"], "false");
  card.onclick();
  assert.equal(card["aria-pressed"], "true");
  card.onkeydown({ key: "Enter", target: card, preventDefault() {} });
  assert.equal(card["aria-pressed"], "false");
  card.onkeydown({ key: " ", target: card, preventDefault() {} });
  assert.equal(card["aria-pressed"], "true");
  card.oncontextmenu({ preventDefault() {} });
  assert.deepEqual(calls, [["play", 0], ["menu", "BV1"]]);
});

test("新增收藏夹分类条、整套导入、批量合集弹窗与多行导入 DOM 契约存在", () => {
  assert.match(html, /id="favCategoryBar"/);
  assert.match(html, /id="favImportWholeBtn"/);
  assert.match(html, /id="favBatchFoldersBtn"/);
  assert.match(html, /id="batchSubscribedModal"/);
  assert.match(html, /<textarea[^>]+id="modalUrlInput"/);
  assert.match(html, /id="rpSeasonSwitchBar"/);
});

test("订阅合集与分类筛选：加载含 collectedFolders，联合键定位同 id 不同 kind，支持搜索过滤", async () => {
  const ctx = setup();
  const created = [{ id: 100, title: "自建收藏", count: 5 }];
  const collected = [
    { id: 100, kind: "season", title: "追更音乐合集", count: 12, upperName: "音乐君", upperMid: 9988 },
    { id: 200, kind: "collected_folder", title: "他人收藏夹", count: 8, upperName: "精选UP" },
  ];
  const urls = [];
  ctx.api = async (url) => {
    urls.push(url);
    if (url.startsWith("/api/fav/folders")) return { folders: created, collectedFolders: collected };
    return { items: [items[0]], hasMore: false };
  };
  await ctx.loadFavFolders(true);
  assert.equal(urls[0], "/api/fav/folders?include_collected=1");
  assert.equal(ctx.state.favFolders.length, 3);

  await ctx.loadFavItems(100, false, "season");
  assert.equal(urls[urls.length - 1], "/api/fav/items?media_id=100&page=1&kind=season&mid=9988");
  assert.equal(ctx.currentFavFolder().kind, "season");
  assert.equal(ctx.currentFavFolder().title, "追更音乐合集");

  ctx.batchSubState = { tab: "collected", filter: "", selectedKeys: new Set(), running: false, loadingDirs: false };
  assert.deepEqual([...ctx.getBatchSubVisibleFolders().map((f) => f.title)], ["追更音乐合集", "他人收藏夹"]);
  ctx.batchSubState.filter = "音乐君";
  assert.deepEqual([...ctx.getBatchSubVisibleFolders().map((f) => f.title)], ["追更音乐合集"]);
  ctx.batchSubState.tab = "created";
  ctx.batchSubState.filter = "";
  assert.deepEqual([...ctx.getBatchSubVisibleFolders().map((f) => f.title)], ["自建收藏"]);
});

test("authRevision 竞态中断：importWholeCurrentFavFolder 在登出后中止导入且不刷视图", async () => {
  const ctx = setup();
  const pending = createDeferred();
  const calls = [];
  let stageRenders = 0;
  let libraryLoads = 0;
  ctx.withBusy = async (_btn, _label, fn) => fn();
  ctx.renderStage = () => { stageRenders++; };
  ctx.loadLibrary = async () => { libraryLoads++; };
  ctx.api = (url) => {
    calls.push(url);
    return pending.promise;
  };
  const running = ctx.importWholeCurrentFavFolder();
  const rendersBeforeLogout = stageRenders;
  ctx.resetFavState(true);
  const rendersAfterLogout = stageRenders;
  pending.resolve({ items: [items[0], items[1]] });
  await running;

  assert.equal(calls.length, 1, "登出后不应继续提交 /api/tracks/import");
  assert.equal(libraryLoads, 0, "登出后不应刷新旧账号曲库");
  assert.equal(ctx.state.favImporting, false);
  assert.equal(rendersAfterLogout, rendersBeforeLogout + 1);
  assert.equal(stageRenders, rendersAfterLogout, "登出后 finally 不应再次覆盖视图");
});

test("authRevision 竞态中断：confirmBatchSubscribedImport 与目录刷新在切号后立即终止后续循环", async () => {
  const ctx = setup();
  const f1 = { id: 1, kind: "season", title: "合集A", count: 2, upperMid: 11 };
  const f2 = { id: 2, kind: "season", title: "合集B", count: 2, upperMid: 22 };
  ctx.state.favFolders = [f1, f2];
  ctx.batchSubState = {
    tab: "collected",
    filter: "",
    selectedKeys: new Set(["season:1", "season:2"]),
    running: false,
    loadingDirs: false,
  };
  const modalsClosed = [];
  const toasts = [];
  const apiCalls = [];
  let libraryLoads = 0;
  const firstFetch = createDeferred();
  ctx.withBusy = async (_btn, _label, fn) => fn();
  ctx.renderBatchSubscribedModal = () => {};
  ctx.closeModal = (id, opts) => { modalsClosed.push([id, !!opts?.force]); };
  ctx.showToast = (msg) => { toasts.push(msg); };
  ctx.loadLibrary = async () => { libraryLoads++; };
  ctx.api = (url) => {
    apiCalls.push(url);
    return firstFetch.promise;
  };
  const job = ctx.confirmBatchSubscribedImport();
  assert.equal(ctx.batchSubState.running, true);
  ctx.resetFavState(true);
  firstFetch.resolve({ items: [items[0]] });
  await job;

  assert.equal(apiCalls.length, 1, "切号后应立即跳出循环，不拉取第二个合集也不调用 import");
  assert.equal(libraryLoads, 0);
  assert.equal(ctx.batchSubState.running, false);
  assert.deepEqual(toasts, []);
  assert.ok(modalsClosed.some(([id, force]) => id === "batchSubscribedModal" && force));

  // 测试弹窗内刷新目录的 authRevision 保护
  ctx.state.settings.hasCookie = true;
  ctx.state.favExpired = false;
  ctx.state.favFolders = [];
  const reloadDeferred = createDeferred();
  ctx.api = () => reloadDeferred.promise;
  const reloading = ctx.reloadBatchSubscribedFolders();
  ctx.resetFavState(true);
  reloadDeferred.resolve({ folders: [{ id: 9, title: "旧账号夹", count: 1 }], collectedFolders: [] });
  const ok = await reloading;
  assert.equal(ok, false);
  assert.equal(ctx.state.favFolders.length, 0, "旧目录响应不得回填到新状态");
  assert.equal(ctx.batchSubState.loadingDirs, false);
});

test("D-04：quickResolveAndPlay 遇到带 res.season 的单视频时静默入库并 Toast 提示合集", async () => {
  const ctx = setup();
  const openedModals = [];
  const toasts = [];
  const importedBodies = [];
  ctx.openImportModal = (...args) => openedModals.push(args);
  ctx.showToast = (msg) => toasts.push(msg);
  ctx.loadLibrary = async () => {};
  ctx.getVisibleTracksForPlayback = () => [{ id: "tr_1", title: "单曲甲" }];
  ctx.playTrackFromList = () => {};
  ctx.resolveVideo = async () => ({
    title: "单曲甲",
    artist: "UP",
    isMultiPart: false,
    items: [{ bvid: "BV1single001", cid: 101, page: 1, title: "单曲甲", artist: "UP" }],
    season: {
      title: "精选现场合集",
      collectionId: "bili_season_77",
      items: [{ bvid: "BV1single001", cid: 101, page: 1, title: "单曲甲" }],
    },
  });
  ctx.api = async (url, opts) => {
    importedBodies.push([url, JSON.parse(opts.body)]);
    return { added: [{ id: "tr_1", title: "单曲甲" }] };
  };

  await ctx.quickResolveAndPlay("BV1single001");
  assert.equal(openedModals.length, 0, "单视频含 res.season 不应强行弹导入窗");
  assert.equal(importedBodies.length, 1);
  assert.ok(
    toasts.some((m) => m.includes("检测到所属合集《精选现场合集》，可在导入窗口整套导入")),
    `Toast 应提示所属合集，实际：${JSON.stringify(toasts)}`,
  );

  // 真多 P / 合集链接仍打开导入弹窗并透传 preResolved
  const multiRes = {
    title: "整套合集",
    isMultiPart: true,
    items: [items[0], items[1]],
    collectionId: "bili_season_88",
  };
  ctx.resolveVideo = async () => multiRes;
  await ctx.quickResolveAndPlay("https://space.bilibili.com/1/channel/collectiondetail?sid=88");
  assert.equal(openedModals.length, 1);
  assert.equal(openedModals[0][1].preResolved, multiRes);
});

test("运行中防误关：batchSubscribedModal 导入期间拦截遮罩点击与 Esc，且不影响其他弹窗", () => {
  const ctx = setup();
  const baseCalls = [];
  const clickListeners = new Map();
  const modals = {
    batchSubscribedModal: {
      id: "batchSubscribedModal",
      style: { display: "grid" },
      dataset: {},
      addEventListener(evt, fn) {
        if (evt === "click") clickListeners.set("batchSubscribedModal", fn);
      },
    },
    settingsModal: {
      id: "settingsModal",
      style: { display: "none" },
      dataset: {},
      addEventListener(evt, fn) {
        if (evt === "click") clickListeners.set("settingsModal", fn);
      },
    },
  };
  ctx.modalCanCloseGuards = new Map();
  ctx.batchSubState = { running: true };
  ctx.$ = (id) => modals[id] || null;
  ctx.syncModalBackground = () => {};
  ctx.window = {
    BiliWaveModals: {
      registerModal(id, opts) {
        baseCalls.push(["register", id, opts.closeOnBackdrop]);
      },
      closeModal(id) {
        baseCalls.push(["close", id]);
        if (modals[id]) modals[id].style.display = "none";
      },
      closeTopModal() {
        baseCalls.push(["closeTop"]);
        return true;
      },
    },
  };

  ctx.registerModal("batchSubscribedModal", { canClose: () => !ctx.batchSubState.running });
  ctx.registerModal("settingsModal");

  assert.deepEqual(baseCalls[0], ["register", "batchSubscribedModal", false]);
  assert.deepEqual(baseCalls[1], ["register", "settingsModal", true]);

  // running === true 时：遮罩点击、Esc(closeTopModal) 与 closeModal 均被拦截
  assert.equal(ctx.isTopModalCloseBlocked(), true);
  clickListeners.get("batchSubscribedModal")({ target: modals.batchSubscribedModal });
  assert.equal(ctx.closeTopModal(), false);
  assert.equal(ctx.closeModal("batchSubscribedModal"), false);
  assert.equal(modals.batchSubscribedModal.style.display, "grid");

  // 不影响其他弹窗
  assert.equal(ctx.closeModal("settingsModal"), true);

  // running === false 后恢复正常关闭
  ctx.batchSubState.running = false;
  assert.equal(ctx.isTopModalCloseBlocked(), false);
  clickListeners.get("batchSubscribedModal")({ target: modals.batchSubscribedModal });
  assert.equal(modals.batchSubscribedModal.style.display, "none");
  assert.equal(ctx.closeTopModal(), true);
});
