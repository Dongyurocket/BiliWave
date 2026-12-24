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
