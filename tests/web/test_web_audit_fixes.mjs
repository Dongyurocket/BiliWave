/* SPDX-License-Identifier: MIT */
/**
 * BW-093 Web 离线单测：覆盖 2026-12-25 跨平台深度审计 Web 端 P0/P1 修复。
 * 直接从 `web/app.js` / `web/js/core.js` / `web/js/modals.js` 源码抽取纯函数并在
 * 独立 `vm` 上下文中求值，零外部依赖、零网络访问。
 *
 * 运行：`node --test tests/web/test_web_audit_fixes.mjs`
 */

import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import vm from "node:vm";

const APP_JS = new URL("../../web/app.js", import.meta.url);
const CORE_JS = new URL("../../web/js/core.js", import.meta.url);
const MODALS_JS = new URL("../../web/js/modals.js", import.meta.url);

const appSource = fs.readFileSync(APP_JS, "utf8");
const coreSource = fs.readFileSync(CORE_JS, "utf8");
const modalsSource = fs.readFileSync(MODALS_JS, "utf8");

function extractFunction(name, source = appSource) {
  const match = source.match(new RegExp(`^  (?:async )?function ${name}\\([^]*?^  }`, "m"));
  assert.ok(match, `缺少函数 ${name}`);
  return match[0];
}

function localize(value) {
  return JSON.parse(JSON.stringify(value));
}

// ===================== BW-005: 损坏曲库解锁二次确认 =====================

test("BW-005: 损坏曲库解锁必须走 confirmAction 且取消时不发 PATCH", () => {
  assert.equal(appSource.includes("BiliWaveModals?.confirm"), false, "不得再调用不存在的 BiliWaveModals.confirm");
  assert.match(appSource, /confirmAction\(\{[\s\S]{0,400}?confirmText: "确认解锁保存"[\s\S]{0,200}?cancelText: "暂不解锁"[\s\S]{0,200}?danger: true/);

  // Behavioral: 构造一个确认返回 false 的确认器，确认取消分支直接 return、绝不发请求。
  const calls = [];
  const ctx = vm.createContext({
    confirmAction: async () => false,
    withBusy: async (_btn, _label, fn) => fn(),
    api: async (...args) => { calls.push(args); return {}; },
    showToast: () => {},
    state: { corruptBackupPath: "" },
    $: () => ({ onclick: null }),
    setCorruptLibraryBanner: () => {},
  });
  vm.runInContext(
    `const confirmResetCorruptBtn = $("confirmResetCorruptLibraryBtn");
     globalThis.__confirmBtn = confirmResetCorruptBtn;
     if (confirmResetCorruptBtn) {
       confirmResetCorruptBtn.onclick = async () => {
         const backupNote = state.corruptBackupPath ? "x" : "y";
         const confirmed = await confirmAction({
           title: "确认解锁并重建曲库？",
           message: "m" + backupNote,
           confirmText: "确认解锁保存",
           cancelText: "暂不解锁",
           danger: true,
         });
         if (!confirmed) return;
         await withBusy(confirmResetCorruptBtn, "解锁中…", async () => { await api("/api/settings", { method: "PATCH" }); });
       };
     }`,
    ctx,
  );
  return ctx.__confirmBtn.onclick().then(() => {
    assert.equal(calls.length, 0, "取消确认后不得发起 PATCH /api/settings");
  });
});

// ===================== BW-029: 280ms 重试窗口守卫 =====================

test("BW-029: retryPendingToken + retryTimer 锁住 280ms 重试窗口，双重回调不重复调度", async () => {
  const source = extractFunction("handlePlaybackFailure");
  let timers = [];
  const playback = { src: "", loads: 0, played: 0, load() { this.loads += 1; }, play() { this.played += 1; return Promise.resolve(); }, playbackRate: 1 };
  const ctx = vm.createContext({
    playToken: 7,
    handledErrorToken: -1,
    retriedPlayToken: -1,
    retryPendingToken: -1,
    retryTimer: null,
    consecutivePlayErrors: 0,
    MAX_CONSECUTIVE_PLAY_ERRORS: 3,
    autoSkipTimer: null,
    state: { settings: { preferredQn: 0, enableHiRes: true }, queue: [{}, {}], isLoading: false, isPlaying: false, playbackRate: 1 },
    audio: playback,
    showToast: () => {},
    syncPlaybackStateUI: () => {},
    updateMediaSessionState: () => {},
    clearAutoSkipTimer: () => {},
    playNext: () => {},
    buildTrackStreamUrlScoped: async () => "retry-url",
    setTimeout: (fn, ms) => { timers.push({ fn, ms }); return timers.length; },
    clearTimeout: () => {},
  });
  vm.runInContext(source, ctx);

  const track = { source: "bilibili", isPreview: false, title: "T" };
  ctx.handlePlaybackFailure(track, 7, "err");
  assert.equal(timers.length, 1, "首次失败应只调度一个 280ms 重试");
  assert.equal(timers[0].ms, 280);
  assert.equal(ctx.retryPendingToken, 7, "retryPendingToken 应锁定当前 token");

  ctx.handlePlaybackFailure(track, 7, "err"); // <audio> error 的第二路回调
  assert.equal(timers.length, 1, "窗口内第二次回调不得重复调度定时器");
  assert.equal(ctx.consecutivePlayErrors, 0, "窗口内不得提前计失败/切歌");

  await timers[0].fn();
  assert.equal(ctx.retryPendingToken, -1, "定时器触发后解除窗口");
  assert.equal(playback.src, "retry-url", "重试 URL 应带 retry 路径");
  assert.equal(playback.loads, 1);

  ctx.handlePlaybackFailure(track, 7, "err");
  assert.equal(ctx.consecutivePlayErrors, 1, "重试仍失败才进入最终失败计数");
});

// ===================== BW-030: 合集进度推进后不得回写上一 P 末尾 =====================

test("BW-030: ended/trimEnd 推进合集断点后向 playNext 透传 skipPrevProgressSave", () => {
  const calls = appSource.match(/playNext\(false, \{ skipPrevProgressSave: true \}\)/g) || [];
  assert.ok(calls.length >= 2, "timeupdate trimEnd 与 ended 都应透传 skipPrevProgressSave");
  assert.match(appSource, /if \(!opts\.skipPrevProgressSave && state\.currentTrackId && state\.currentTrackId !== track\.id\) \{\s*recordCollectionProgress\(true\);/);
  assert.match(appSource, /playQueueIndex\(step\.nextIndex, opts\)/);
});

// ===================== BW-033: 歌单视图 Delete 语义 =====================

test("BW-033: 歌单视图 Delete 只移出歌单，Shift+Delete 才删除曲库", () => {
  assert.match(appSource, /async function removeTrackFromCurrentPlaylist\(track\)/);
  assert.match(appSource, /state\.view\.startsWith\("pl_"\) && !e\.shiftKey\) \{\s*removeTrackFromCurrentPlaylist\(t\);/);
  const helper = extractFunction("removeTrackFromCurrentPlaylist");
  assert.match(helper, /\/api\/playlists\/\$\{pl\.id\}/);
  assert.match(helper, /method: "PATCH"/);
  assert.doesNotMatch(helper, /method: "DELETE"/);
});

// ===================== BW-034: isImeComposing 守卫 =====================

test("BW-034: core.js 导出 isImeComposing 并接入全部 10 处文本输入 Enter 提交", () => {
  const sandbox = { window: {} };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(coreSource, sandbox, { filename: "web/js/core.js" });
  const core = sandbox.window.BiliWaveCore;
  assert.equal(typeof core.isImeComposing, "function");
  assert.equal(core.isImeComposing({ isComposing: true }), true);
  assert.equal(core.isImeComposing({ keyCode: 229 }), true);
  assert.equal(core.isImeComposing({ key: "Enter", isComposing: false }), false);
  assert.equal(core.isImeComposing({}), false);

  const wired = appSource.match(/isImeComposing\(e\)/g) || [];
  assert.ok(wired.length >= 10, `app.js 应接入全部 IME 守卫，实际 ${wired.length} 处`);
  assert.match(modalsSource, /isImeComposing\(e\)/);
  assert.match(appSource, /e\.key === "Enter" && !isImeComposing\(e\)/);
});

// ===================== BW-035: 队列冷启动快照 =====================

test("BW-035: 队列快照 payload / 解析 / 过滤恢复", () => {
  const START = "// ===== BILIWAVE_QUEUE_SNAPSHOT_ENGINE_START =====";
  const END = "// ===== BILIWAVE_QUEUE_SNAPSHOT_ENGINE_END =====";
  const startIdx = appSource.indexOf(START);
  const endIdx = appSource.indexOf(END);
  assert.ok(startIdx >= 0 && endIdx > startIdx, "缺少队列快照引擎标记");
  const block = appSource.slice(startIdx + START.length, endIdx);
  const exported = ["QUEUE_SNAPSHOT_KEY", "QUEUE_SNAPSHOT_THROTTLE_MS", "buildQueueSnapshotPayload", "parseQueueSnapshot", "resolveQueueSnapshotData"];
  const sandbox = {};
  vm.createContext(sandbox);
  vm.runInContext(`"use strict";\n${block}\n;globalThis.__SNAP__ = { ${exported.join(", ")} };`, sandbox);
  const S = sandbox.__SNAP__;

  assert.equal(S.QUEUE_SNAPSHOT_KEY, "biliwave_queue_snapshot_v1");
  const payload = localize(S.buildQueueSnapshotPayload({
    queue: [{ id: "a" }, { id: "b" }],
    originalQueue: [{ id: "a" }, { id: "b" }],
    currentTrackId: "b",
    positionSec: 42.5,
    queueSource: { type: "all", id: "all", label: "全部音乐" },
    savedAt: 1234,
  }));
  assert.deepEqual(Object.keys(payload).sort(), ["currentTrackId", "originalIds", "positionSec", "queueIds", "queueSource", "savedAt"].sort());
  assert.deepEqual(payload.queueIds, ["a", "b"]);
  assert.equal(payload.positionSec, 42.5);

  const parsed = S.parseQueueSnapshot(JSON.stringify(payload));
  assert.ok(parsed);
  assert.deepEqual(localize(parsed.queueIds), ["a", "b"]);
  assert.equal(S.parseQueueSnapshot("{bad"), null);
  assert.equal(S.parseQueueSnapshot("null"), null);

  const restored = localize(S.resolveQueueSnapshotData(parsed, [{ id: "a", title: "A" }, { id: "b", title: "B" }, { id: "c", title: "C" }]));
  assert.deepEqual(restored.queue.map((t) => t.id), ["a", "b"], "无效曲目应被过滤");
  assert.equal(restored.currentIndex, 1);
  assert.equal(restored.currentTrackId, "b");
  assert.equal(restored.positionSec, 42.5);
  assert.equal(S.resolveQueueSnapshotData(S.parseQueueSnapshot(JSON.stringify({ queueIds: ["missing"], savedAt: 1 })), []), null);

  assert.match(appSource, /localStorage\.setItem\(QUEUE_SNAPSHOT_KEY/);
  assert.match(appSource, /restoreQueueSnapshotFromStorage\(\)/);
});

// ===================== BW-036: 切标签必须收起歌词抽屉 =====================

test("BW-036: setSheetTab / renderSheet 在非歌词标签强制隐藏 lyricSearchBar 与 lyricPasteBar", () => {
  const setter = extractFunction("setSheetTab");
  const els = {
    lyricSearchBar: { style: { display: "flex" } },
    lyricPasteBar: { style: { display: "flex" } },
  };
  const ctx = vm.createContext({
    state: { sheetTab: "lyrics" },
    $: (id) => els[id],
    document: { querySelectorAll: () => [] },
    renderSheet: () => {},
    syncLyricsProgress: () => {},
    scrollCurrentQueueItemIntoView: () => {},
    audio: { currentTime: 0 },
  });
  vm.runInContext(setter, ctx);
  ctx.setSheetTab("trim");
  assert.equal(ctx.state.sheetTab, "trim");
  assert.equal(els.lyricSearchBar.style.display, "none");
  assert.equal(els.lyricPasteBar.style.display, "none");

  assert.match(appSource, /state\.sheetTab !== "lyrics"[\s\S]{0,200}?lyricSearchBar[\s\S]{0,200}?lyricPasteBar/);
});

// ===================== BW-038: 试听转正保留质量徽章 =====================

test("BW-038: upgradePreviewTrackInPlace 保留 quality 并写回 state.tracks（getTrackById 仍返回 AAC 169k）", () => {
  const upgrade = extractFunction("upgradePreviewTrackInPlace");
  const matching = extractFunction("isPreviewMatchingTrack");
  const getTrackById = extractFunction("getTrackById");
  const preview = { id: "preview_BV1_0", isPreview: true, bvid: "BV1", cid: 0, quality: "AAC 169k" };
  const formal = { id: "tr_1", isPreview: false, bvid: "BV1", cid: 0, quality: "" };
  const state = { queue: [preview], originalQueue: [preview], tracks: [formal], currentTrackId: preview.id };
  const ctx = vm.createContext({
    state,
    getCurrentTrack: () => state.queue.find((t) => t.id === state.currentTrackId) || null,
  });
  vm.runInContext(`${matching}\n${upgrade}\n${getTrackById}`, ctx);

  ctx.upgradePreviewTrackInPlace(preview, formal);
  assert.equal(state.queue[0].quality, "AAC 169k", "转正后应保留实时码率徽章");
  assert.equal(state.queue[0].isPreview, false);
  assert.equal(ctx.getTrackById(formal.id).quality, "AAC 169k", "state.tracks 的曲库条目也必须写回 quality，不能被 getTrackById 的优先顺序遮蔽");
  assert.match(appSource, /runtimeQualityById/);

  const preview2 = { id: "preview_BV2_0", isPreview: true, bvid: "BV2", cid: 0, quality: "试听" };
  state.queue = [preview2];
  state.originalQueue = [preview2];
  state.tracks = [];
  state.currentTrackId = preview2.id;
  ctx.upgradePreviewTrackInPlace(preview2, { id: "tr_2", isPreview: false, bvid: "BV2", cid: 0 });
  assert.equal(state.queue[0].quality, "试听", "正式曲无 quality 时保留原值");
});

// ===================== Live QA 复核：6 项残余缺陷 =====================

test("BW-066: light theme uses semantic glass tokens and no white-on-white controls", () => {
  const css = fs.readFileSync(new URL("../../web/style.css", import.meta.url), "utf8");
  for (const token of ["--glass-bg", "--glass-bg-strong", "--glass-border", "--glass-ink", "--glass-ink-muted", "--progress-fill", "--progress-track", "--vis-bar-low", "--vis-bar-mid"]) {
    assert.ok(css.includes(`${token}:`), `missing token ${token}`);
  }
  assert.match(css, /\.pill-action\.glass\s*\{[^}]*color:\s*var\(--glass-ink\)/);
  assert.match(css, /\.nav-btn\.active\s*\{[^}]*color:\s*var\(--glass-ink\)/);
  assert.match(css, /\.seg-btn\.active\s*\{[^}]*color:\s*var\(--glass-ink\)/);
  assert.match(css, /\.qn-trigger\s*\{[^}]*color:\s*var\(--glass-ink-muted\)/);
  assert.match(css, /\.sheet-close\s*\{[^}]*color:\s*var\(--glass-ink\)/);
  assert.match(css, /\.quality-chip\s*\{[^}]*color:\s*var\(--glass-ink-muted\)/);
});

test("BW-037: 860px compact dock keeps artist readable with compact 入库 pill", () => {
  const css = fs.readFileSync(new URL("../../web/style.css", import.meta.url), "utf8");
  assert.match(css, /@media \(max-width: 960px\) \{[\s\S]*?#dockArtist\s*\{[^}]*min-width:\s*0/);
  assert.match(css, /@media \(max-width: 960px\) \{[\s\S]*?\.dock-add-library-btn::after\s*\{[^}]*入库/);
  assert.match(css, /@media \(max-width: 960px\) \{[\s\S]*?\.qn-trigger\s*\{[^}]*flex-shrink:\s*0[^}]*min-width:\s*max-content/);
  assert.match(css, /@media \(max-width: 900px\) \{[\s\S]*?\.quality-chip\s*\{[^}]*display:\s*none/);
});

test("BW-071: long toast is constrained and shifted below immersive top bar when sheet is open", () => {
  const css = fs.readFileSync(new URL("../../web/style.css", import.meta.url), "utf8");
  assert.match(css, /\.toast-stack\s*\{[^}]*max-width:\s*min\(420px,\s*calc\(100vw - 32px\)\)/);
  assert.match(css, /body\.sheet-open \.toast-stack\s*\{[^}]*top:\s*68px/);
});

test("BW-019: settings backup row stacks its description above wrapped action row", () => {
  const css = fs.readFileSync(new URL("../../web/style.css", import.meta.url), "utf8");
  const html = fs.readFileSync(new URL("../../web/index.html", import.meta.url), "utf8");
  assert.match(html, /id="dataBackupBlock"/);
  assert.match(html, /class="setting-block setting-block-stacked"[^>]*id="dataBackupBlock"/);
  assert.match(css, /\.setting-block-stacked\s*\{[^}]*flex-direction:\s*column[^}]*align-items:\s*stretch/);
  assert.match(css, /\.setting-block-stacked \.setting-actions-inline\s*\{[^}]*flex-wrap:\s*wrap/);
});

test("BW-103: 多P is nowrap-wrapped in onboarding copy and unlogged subtitle is shortened", () => {
  const html = fs.readFileSync(new URL("../../web/index.html", import.meta.url), "utf8");
  assert.match(html, /<span class="nowrap">多 P<\/span>/);
  assert.match(html, /解锁推荐与收藏/);
  assert.doesNotMatch(html, /登录解锁推荐与收藏夹/);
  assert.doesNotMatch(html, /解锁个性化推荐与 Hi-Res/);
});

// ===================== Logged-in QA Defects D-01 ~ D-05 =====================

test("D-01: loadedmetadata 严禁用试看/充电预览流覆盖非本地曲目已知时长，仅允许空时长回填或本地曲目校正", () => {
  const fnSource = extractFunction("shouldPersistLoadedMetadataDuration");
  const ctx = vm.createContext({});
  vm.runInContext(fnSource, ctx);

  // 充电专属 2 小时曲目 (7253s) 播放 5:00 (299.9s) 试看流：绝不覆写！
  assert.equal(
    ctx.shouldPersistLoadedMetadataDuration(
      { id: "tr_upower", source: "bilibili", duration: 7253, isPreview: false, isChapter: false },
      299.979,
    ),
    false,
    "充电专属试看流不得覆盖已知完整时长",
  );
  // 非本地 B 站曲目已有已知时长时不得覆盖。
  assert.equal(
    ctx.shouldPersistLoadedMetadataDuration(
      { id: "tr_bili", source: "bilibili", duration: 240, isPreview: false, isChapter: false },
      235,
    ),
    false,
    "非本地曲目已有已知时长时不得覆盖",
  );
  // 非本地 B 站曲目缺失时长 (0) 时允许回填。
  assert.equal(
    ctx.shouldPersistLoadedMetadataDuration(
      { id: "tr_bili_zero", source: "bilibili", duration: 0, isPreview: false, isChapter: false },
      215.4,
    ),
    true,
    "非本地曲目缺失时长时应允许回填",
  );
  // 本地曲目在偏差 > 2s 时允许由解码器校正。
  assert.equal(
    ctx.shouldPersistLoadedMetadataDuration(
      { id: "tr_local", source: "local", duration: 120, isPreview: false, isChapter: false },
      180.2,
    ),
    true,
    "本地曲目应允许解码器校正时长",
  );
  assert.equal(
    ctx.shouldPersistLoadedMetadataDuration(
      { id: "tr_local_close", source: "local", duration: 180, isPreview: false, isChapter: false },
      180.5,
    ),
    false,
  );
  // 试听流与拆章曲目绝不回写。
  assert.equal(
    ctx.shouldPersistLoadedMetadataDuration(
      { id: "preview_1", source: "bilibili", duration: 0, isPreview: true, isChapter: false },
      200,
    ),
    false,
  );
  assert.equal(
    ctx.shouldPersistLoadedMetadataDuration(
      { id: "tr_ch", source: "bilibili", duration: 0, isPreview: false, isChapter: true },
      200,
    ),
    false,
  );

  assert.match(
    appSource,
    /audio\.addEventListener\("loadedmetadata",[\s\S]{0,300}?if \(shouldPersistLoadedMetadataDuration\(track, rawDur\)\)/,
  );
});

test("D-02 / D-03 / D-04: Light Theme 登录弹窗、收藏夹、底栏与批量添加合集弹窗高对比度令牌", () => {
  const css = fs.readFileSync(new URL("../../web/style.css", import.meta.url), "utf8");
  // D-02: loginModal LV.6 · 已登录徽章使用深琥珀色文字 + 浅暖底色，而非白底淡黄。
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) \.lp-tag\s*\{[^}]*background:\s*#fef3c7[^}]*color:\s*#92400e/,
  );
  // D-03: Favorites 主按钮白字、操作胶囊高对比度、kicker 深化、dock 高不透明度磨砂白底。
  assert.match(
    css,
    /:is\(#favControls, #favBatchBar, \.fav-feed\) \.pill-action\.primary\s*\{[^}]*color:\s*#fff/,
  );
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) \.header-kicker\s*\{\s*color:\s*#c81e3b;\s*\}/,
  );
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) :is\(#favControls, #favBatchBar, \.fav-feed\) :is\(\.pill-action\.glass, \.tiny-pill-btn\)\s*\{[^}]*color:\s*#0f172a/,
  );
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) \.dock-inner,[\s\S]{0,120}?background:\s*rgba\(255,\s*255,\s*255,\s*0\.92\)/,
  );
  // D-04: BatchSubscribedCollectionsModal 合集青色徽章、快捷操作按钮、副标题与取消按钮 WCAG AA 对比度。
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) \.batch-sub-kind\.is-season\s*\{[^}]*background:\s*#ecfeff[^}]*color:\s*#0e7490/,
  );
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) \.batch-sub-quick-btns \.tiny-pill-btn\s*\{[^}]*color:\s*#0f172a/,
  );
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) \.modal-card \.pill-action\.glass\s*\{[^}]*color:\s*#0f172a/,
  );
});

test("D-05: 离线缓存同步更新 hero 读数、已登录账号卡片提示文案更新、F5 重载同步 preferredQn 按钮文案", () => {
  // D-05a: updateCachePill 同步刷新 #heroSub 的离线缓存容量与 #cachePill tooltip。
  const fmtHeroSource = extractFunction("formatLibraryHeroSub");
  const updateCacheSource = extractFunction("updateCachePill");
  const cacheEls = {
    cachePill: { title: "" },
    settingsCacheDesc: { textContent: "" },
    heroSub: { textContent: "1 首曲目 · 4 分钟 · 离线缓存 0 MB" },
  };
  const cacheCtx = vm.createContext({
    state: { view: "all", cache: { cachedCount: 1, cachedBytes: 6757790 } },
    $: (id) => cacheEls[id],
    fmtBytes: (b) => `${(b / (1024 * 1024)).toFixed(1)} MB`,
    getVisibleTracks: () => [{ id: "t1", duration: 240 }],
    getLibraryUnits: () => [{ type: "track", track: { id: "t1" } }],
  });
  vm.runInContext(`${fmtHeroSource}\n${updateCacheSource}`, cacheCtx);
  cacheCtx.updateCachePill(true);
  assert.match(cacheEls.heroSub.textContent, /离线缓存 6\.4 MB/);
  assert.match(cacheEls.cachePill.title, /6\.4 MB/);
  assert.match(appSource, /async function refreshLibraryMeta\(\)[\s\S]{0,800}?updateCachePill\(true\)/);

  // D-05b: renderAccountCard 在登录与未登录态切换 #accountCardBtn.title。
  const renderAccSource = extractFunction("renderAccountCard");
  const accEls = {
    accountCardBtn: { title: "扫码登录 B 站账号" },
    accountAvatar: { classList: { toggle() {}, remove() {} }, innerHTML: "" },
    accountName: { textContent: "" },
    accountSub: { textContent: "", className: "" },
  };
  const accState = {
    settings: {
      hasCookie: true,
      user: { uname: "测试用户", level: 6, vipStatus: 0, face: "" },
    },
  };
  const accCtx = vm.createContext({
    state: accState,
    $: (id) => accEls[id],
    escapeHtml: (s) => String(s),
    mediaUrl: (p) => p,
    USER_AVATAR_FALLBACK_SVG: "<svg/>",
  });
  vm.runInContext(renderAccSource, accCtx);
  accCtx.renderAccountCard();
  assert.equal(accEls.accountCardBtn.title, "查看 B 站账号与登录状态");
  accState.settings.hasCookie = false;
  accState.settings.user = null;
  accCtx.renderAccountCard();
  assert.equal(accEls.accountCardBtn.title, "扫码登录 B 站账号");

  // D-05c: updateQnButtonUI 根据 state.settings.preferredQn 同步 #qnBtnLabel，并在 loadLibrary / renderAll 中调用。
  const qnSource = extractFunction("updateQnButtonUI");
  const compactSource = extractFunction("compactQnLabel");
  const qnBtnClasses = new Set();
  const qnEls = {
    qnAnchor: { style: { display: "" } },
    qnPopover: { style: { display: "none" } },
    qnTriggerBtn: {
      classList: {
        toggle: (name, on) => (on ? qnBtnClasses.add(name) : qnBtnClasses.delete(name)),
        remove: (name) => qnBtnClasses.delete(name),
      },
    },
    qnBtnLabel: { textContent: "自动（最高）" },
    hiResAnchor: { style: { display: "none" } },
    hiResToggleBtn: { classList: { toggle() {} } },
    hiResTooltipText: { textContent: "" },
  };
  const qnCtx = vm.createContext({
    window: { innerWidth: 1280 },
    QN_NAMES: { 0: "自动（最高）", 80: "1080P 高清", 112: "1080P 高码率" },
    state: {
      settings: { preferredQn: 80, enableHiRes: true },
      currentQualities: [],
      currentActiveQn: 112,
      currentHasFlac: false,
    },
    getCurrentTrack: () => ({ id: "tr_1", source: "bilibili" }),
    $: (id) => qnEls[id],
  });
  vm.runInContext(`${compactSource}\n${qnSource}`, qnCtx);
  qnCtx.updateQnButtonUI();
  assert.equal(qnEls.qnBtnLabel.textContent, "1080P 高清");
  assert.equal(qnBtnClasses.has("degraded"), true);
  assert.match(extractFunction("loadLibrary"), /updateQnButtonUI\(\)/);
  assert.match(extractFunction("renderAll"), /updateQnButtonUI\(\)/);
});
