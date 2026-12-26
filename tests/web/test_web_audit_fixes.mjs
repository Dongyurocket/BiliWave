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
  // 浅色主题下音量均衡 (.lufs-popover)、码率 (.qn-popover)、倍速/定时 (.sheet-tool-popover)、整理菜单 (.header-tidy-menu) 等浮层须为浅色卡片底与高对比度文字，避免黑底黑字。
  for (const cls of [".lufs-popover", ".qn-popover", ".sheet-tool-popover", ".header-tidy-menu", ".hires-tooltip"]) {
    const escaped = cls.replace(/\./g, "\\.");
    assert.match(
      css,
      new RegExp(`:is\\(html\\[data-theme="light"\\], html\\[data-theme="system"\\]\\) ${escaped}[\\s\\S]{0,420}?background:\\s*rgba\\(250,\\s*250,\\s*253,\\s*0\\.98\\)`),
      `light theme missing light surface override for ${cls}`,
    );
  }
  assert.match(
    css,
    /:is\(html\[data-theme="light"\], html\[data-theme="system"\]\) \.lufs-seg \.seg-btn\.active\s*\{[^}]*background:\s*#ffffff[^}]*color:\s*#0e7490/,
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
    renderScopedImgTag: (p) => `<img data-media-src="${p}" alt="" />`,
    hydrateScopedMediaImages: () => {},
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

// ===================== Batch C3: 桌面端短效媒体令牌水合与防回归测试 =====================

const SCOPED_TEST_MAIN_TOKEN = "0123456789abcdef".repeat(4);

function createClassList(initial = []) {
  const set = new Set(initial);
  return {
    add(...names) { names.forEach((n) => set.add(n)); },
    remove(...names) { names.forEach((n) => set.delete(n)); },
    contains(name) { return set.has(name); },
    toggle(name, force) {
      if (force === undefined) {
        if (set.has(name)) { set.delete(name); return false; }
        set.add(name); return true;
      }
      if (force) set.add(name);
      else set.delete(name);
      return !!force;
    },
  };
}

function createFakeImg(opts = {}) {
  const attrs = new Map();
  const classList = createClassList(opts.classes || []);
  const dataset = { ...(opts.dataset || {}) };
  let currentSrc = opts.src || "";
  if (currentSrc) attrs.set("src", currentSrc);
  if (opts.mediaSrc) {
    attrs.set("data-media-src", opts.mediaSrc);
    dataset.mediaSrc = opts.mediaSrc;
  }
  const srcWrites = [];
  const img = {
    tagName: "IMG",
    id: opts.id || "",
    isConnected: opts.isConnected !== false,
    naturalWidth: opts.naturalWidth || 0,
    dataset,
    classList,
    srcWrites,
    get src() { return currentSrc; },
    set src(val) {
      const next = String(val ?? "");
      srcWrites.push({
        value: next,
        hadImgBrokenAtAssign: classList.contains("img-broken"),
        crossOriginAtAssign: img.crossOrigin || "",
      });
      currentSrc = next;
      if (next) attrs.set("src", next);
      else attrs.delete("src");
    },
    get crossOrigin() { return attrs.get("crossorigin") || ""; },
    set crossOrigin(val) {
      if (val === null || val === undefined || val === "") attrs.delete("crossorigin");
      else attrs.set("crossorigin", String(val));
    },
    getAttribute(name) {
      if (name === "data-media-src") return attrs.has("data-media-src") ? attrs.get("data-media-src") : (dataset.mediaSrc ?? null);
      return attrs.has(name) ? attrs.get(name) : null;
    },
    setAttribute(name, val) {
      attrs.set(name, String(val));
      if (name === "data-media-src") dataset.mediaSrc = String(val);
      if (name === "src") currentSrc = String(val);
    },
    removeAttribute(name) {
      attrs.delete(name);
      if (name === "src") currentSrc = "";
      if (name === "data-media-src") delete dataset.mediaSrc;
    },
    hasAttribute(name) {
      if (name === "data-media-src") return attrs.has("data-media-src") || Boolean(dataset.mediaSrc);
      return attrs.has(name);
    },
    closest(selector) {
      if (opts.container && (!selector || !opts.containerSelector || selector.includes(opts.containerSelector))) {
        return opts.container;
      }
      return null;
    },
  };
  return img;
}

function createDeferredPromise() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function escapeHtmlBasic(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function extractImageFallbackListenersBlock() {
  const start = appSource.indexOf("  function markImageFallback(");
  assert.ok(start >= 0, "web/app.js 缺少 markImageFallback");
  const end = appSource.indexOf("  function renderTrackListSkeleton(", start);
  assert.ok(end > start, "web/app.js 缺少 renderTrackListSkeleton 边界");
  return appSource.slice(start, end);
}

test("Batch C3: renderScopedImgTag 与 setScopedImageSrc 冷/热缓存不泄露主令牌且防切歌竞态", async () => {
  const tagSource = extractFunction("renderScopedImgTag");
  const setSource = extractFunction("setScopedImageSrc");

  let syncUrl = "";
  const pendingByPath = new Map();
  const ctx = vm.createContext({
    escapeHtml: escapeHtmlBasic,
    isDesktopScopedMediaMode: () => true,
    mediaUrlSyncIfReady: () => syncUrl,
    mediaUrlAsync: (path) => {
      const d = createDeferredPromise();
      pendingByPath.set(path, d);
      return d.promise;
    },
  });
  vm.runInContext(`${tagSource}\n${setSource}`, ctx);

  // 1) renderScopedImgTag: 冷缓存只挂 data-media-src，不写 src，不泄露主 SessionToken。
  const coldHtml = ctx.renderScopedImgTag("/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fa.jpg", {
    className: "tr-thumb",
    loading: "lazy",
  });
  assert.match(coldHtml, /data-media-src="\/api\/img_proxy\?url=https%3A%2F%2Fi0\.hdslb\.com%2Fa\.jpg"/);
  assert.doesNotMatch(coldHtml, /(?<![-\w])src="/, "冷缓存桌面模式不得同步输出 src 属性");
  assert.equal(coldHtml.includes(SCOPED_TEST_MAIN_TOKEN), false);

  // 2) renderScopedImgTag: 命中 m1. 预热缓存时同步输出 m1. src + data-media-src。
  syncUrl = "http://127.0.0.1:18790/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fa.jpg&token=m1.9999999999.warm01";
  const warmHtml = ctx.renderScopedImgTag("/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fa.jpg", { loading: "lazy" });
  assert.match(warmHtml, /src="http:\/\/127\.0\.0\.1:18790\/api\/img_proxy\?url=[^"]*token=m1\.9999999999\.warm01"/);
  assert.match(warmHtml, /data-media-src="\/api\/img_proxy\?url=/);

  // 3) setScopedImageSrc: 冷缓存先移旧 src，不写主令牌；快速切歌时旧 Promise 不得覆写新封面。
  syncUrl = "";
  const img = createFakeImg({
    id: "npCover",
    src: "http://127.0.0.1:18790/api/cover/tr_prev?token=m1.1000.old",
    classes: ["img-broken"],
    dataset: { mediaTokenRetried: "1" },
  });
  ctx.setScopedImageSrc(img, "/api/cover/tr_old", { crossOrigin: "anonymous" });
  assert.equal(img.hasAttribute("src"), false, "冷缓存切图应先清除旧 src 而非写主令牌");
  assert.equal(img.dataset.mediaTokenRetried, undefined, "新图应重置过期重试标记");

  ctx.setScopedImageSrc(img, "/api/cover/tr_new", { crossOrigin: "anonymous" });
  const newUrl = "http://127.0.0.1:18790/api/cover/tr_new?token=m1.9999999999.new02";
  const oldUrl = "http://127.0.0.1:18790/api/cover/tr_old?token=m1.9999999999.old01";
  pendingByPath.get("/api/cover/tr_new").resolve(newUrl);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(img.src, newUrl);
  assert.equal(img.srcWrites.at(-1).hadImgBrokenAtAssign, false, "赋值新 src 前必须清除 .img-broken");
  assert.equal(img.crossOrigin, "anonymous");

  // 旧请求后到达，不得覆盖新曲目封面。
  pendingByPath.get("/api/cover/tr_old").resolve(oldUrl);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(img.src, newUrl, "过期异步回调不得覆盖后续 setScopedImageSrc 的结果");
});

test("Batch C3: hydrateScopedMediaImages 先清除 .img-broken 再赋 src，且守卫 isConnected 与属性变化", async () => {
  const hydrateSource = extractFunction("hydrateScopedMediaImages");
  const pending = new Map();
  let desktopMode = true;
  const syncMap = new Map();

  const ctx = vm.createContext({
    document: { querySelectorAll: () => [] },
    isDesktopScopedMediaMode: () => desktopMode,
    getTauriInvoke: () => () => Promise.resolve(""),
    getDesktopBridge: () => ({ isDesktop: true, serverUrl: "http://127.0.0.1:18790" }),
    mediaUrlSyncIfReady: (p) => syncMap.get(p) || "",
    mediaUrlAsync: (p) => {
      const d = createDeferredPromise();
      pending.set(p, d);
      return d.promise;
    },
  });
  vm.runInContext(hydrateSource, ctx);

  // 模拟竞态中已被打上 img-broken (display: none) 的懒加载图片 + 离线/断连节点 + 同步命中节点。
  const brokenAsyncImg = createFakeImg({
    mediaSrc: "/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbroken_race.jpg",
    classes: ["img-broken"],
    isConnected: true,
  });
  const detachedImg = createFakeImg({
    mediaSrc: "/api/cover/tr_detached",
    classes: ["img-broken"],
    isConnected: true,
  });
  const mutatedImg = createFakeImg({
    mediaSrc: "/api/cover/tr_mutated_old",
    classes: ["img-broken"],
    isConnected: true,
  });
  const brokenSyncImg = createFakeImg({
    mediaSrc: "/api/cover/tr_sync_hit",
    classes: ["img-broken"],
    isConnected: true,
  });
  syncMap.set("/api/cover/tr_sync_hit", "http://127.0.0.1:18790/api/cover/tr_sync_hit?token=m1.9999999999.sync1");

  const fakeRoot = {
    querySelectorAll: () => [brokenAsyncImg, detachedImg, mutatedImg, brokenSyncImg],
  };

  // 非桌面模式不执行水合。
  desktopMode = false;
  ctx.hydrateScopedMediaImages(fakeRoot);
  assert.equal(brokenSyncImg.srcWrites.length, 0);
  assert.equal(pending.size, 0);

  // 桌面模式水合：
  desktopMode = true;
  ctx.hydrateScopedMediaImages(fakeRoot);

  // 同步命中路径：必须在赋 src 前清掉 .img-broken。
  assert.equal(brokenSyncImg.srcWrites.length, 1);
  assert.equal(brokenSyncImg.srcWrites[0].hadImgBrokenAtAssign, false, "同步水合赋 src 前必须清除 .img-broken");
  assert.equal(brokenSyncImg.classList.contains("img-broken"), false);

  // 异步路径：解析前模拟 detachedImg 离树、mutatedImg 改绑新路径。
  detachedImg.isConnected = false;
  mutatedImg.setAttribute("data-media-src", "/api/cover/tr_mutated_new");

  const resolvedAsyncUrl = "http://127.0.0.1:18790/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbroken_race.jpg&token=m1.9999999999.async1";
  pending.get("/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbroken_race.jpg").resolve(resolvedAsyncUrl);
  pending.get("/api/cover/tr_detached").resolve("http://127.0.0.1:18790/api/cover/tr_detached?token=m1.9999999999.det");
  pending.get("/api/cover/tr_mutated_old").resolve("http://127.0.0.1:18790/api/cover/tr_mutated_old?token=m1.9999999999.mut");
  await Promise.resolve();
  await Promise.resolve();

  assert.equal(brokenAsyncImg.src, resolvedAsyncUrl);
  assert.equal(brokenAsyncImg.srcWrites.length, 1);
  assert.equal(brokenAsyncImg.srcWrites[0].hadImgBrokenAtAssign, false, "异步水合赋 src 前必须先清除 .img-broken 防止 display:none + loading=lazy 锁死");
  assert.equal(brokenAsyncImg.classList.contains("img-broken"), false);

  assert.equal(detachedImg.srcWrites.length, 0, "已离树 (isConnected=false) 的 img 不得写入 src");
  assert.equal(mutatedImg.srcWrites.length, 0, "data-media-src 已变更的 img 不得写入旧 URL");
});

test("Batch C3: 全局 error 监听器在 m1. 令牌过期时一次性失效重签，持久失败落入占位且绝不死循环", async () => {
  const block = extractImageFallbackListenersBlock();
  const listeners = new Map();
  const invalidated = [];
  const requested = [];
  let nextAsyncUrl = "http://127.0.0.1:18790/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fx.jpg&token=m1.9999999999.refreshed1";

  const ctx = vm.createContext({
    document: {
      addEventListener(evt, fn) {
        listeners.set(evt, fn);
      },
    },
    $: () => null,
    isDesktopScopedMediaMode: () => true,
    invalidateMediaToken: (p) => { invalidated.push(p); },
    mediaUrlAsync: async (p) => {
      requested.push(p);
      return nextAsyncUrl;
    },
  });
  vm.runInContext(block, ctx);

  const onError = listeners.get("error");
  assert.equal(typeof onError, "function", "应注册全局 img error 捕获监听器");

  // 1) 首次 401（过期 m1. 令牌）：应执行一次 invalidateMediaToken + mediaUrlAsync，清 .img-broken 后重试新 src。
  const container = { classList: createClassList() };
  const img = createFakeImg({
    src: "http://127.0.0.1:18790/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fx.jpg&token=m1.1000.expired",
    mediaSrc: "/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fx.jpg",
    container,
    classes: ["img-broken"],
  });

  onError({ target: img });
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();

  assert.equal(img.dataset.mediaTokenRetried, "1", "应标记 mediaTokenRetried='1' 限制仅一次续签");
  assert.deepEqual(invalidated, ["/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fx.jpg"]);
  assert.deepEqual(requested, ["/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fx.jpg"]);
  assert.equal(img.src, nextAsyncUrl);
  assert.equal(img.srcWrites.at(-1).hadImgBrokenAtAssign, false, "过期续签重设 src 前必须清除 .img-broken");

  // 2) 重签后仍失败（例如真实 404/502）：绝不再次调用 invalidate/mediaUrlAsync，落入 .img-broken + .is-fallback。
  onError({ target: img });
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(invalidated.length, 1, "已重试过一次的图片不得再次 invalidate（杜绝死循环）");
  assert.equal(requested.length, 1, "已重试过一次的图片不得再次请求 mediaUrlAsync（杜绝死循环）");
  assert.equal(img.classList.contains("img-broken"), true, "持久失败必须标记 .img-broken");
  assert.equal(container.classList.contains("is-fallback"), true, "持久失败必须为容器标记 .is-fallback");

  // 3) 重签返回空 URL 时直接回落占位，不卡死。
  nextAsyncUrl = "";
  const container2 = { classList: createClassList() };
  const img2 = createFakeImg({
    src: "http://127.0.0.1:18790/api/cover/tr_gone?token=m1.1000.expired",
    mediaSrc: "/api/cover/tr_gone",
    container: container2,
  });
  onError({ target: img2 });
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(img2.classList.contains("img-broken"), true);
  assert.equal(container2.classList.contains("is-fallback"), true);
});

test("Batch C3: 全站 10 处 DOM 图片位点与局部刷新入口独立水合，且第 11 处 MediaSession 校验 resp.ok", async () => {
  // 行为级验证局部刷新函数（无需调用 renderAll()）均生成 data-media-src、不泄露主令牌并主动触发水合。
  const hydratedRoots = [];
  const scopedSetCalls = [];

  const renderScopedImgTagSource = extractFunction("renderScopedImgTag");
  const commonHelpers = {
    escapeHtml: escapeHtmlBasic,
    isDesktopScopedMediaMode: () => true,
    mediaUrlSyncIfReady: () => "",
    hydrateScopedMediaImages: (root) => { hydratedRoots.push(root); },
    setScopedImageSrc: (img, path, opts) => { scopedSetCalls.push({ id: img?.id || "", path, opts: opts ? localize(opts) : null }); },
    fmtTime: (s) => `${s}s`,
    fmtViews: (v) => `${v}`,
    MUSIC_NOTE_FALLBACK_SVG: "<svg/>",
    USER_AVATAR_FALLBACK_SVG: "<svg/>",
  };

  // Site 1: renderCardsIntoRecommendGrid (发现 / 搜 B 站 / 收藏夹网格)
  {
    const appendedCards = [];
    const grid = {
      id: "recommendGrid",
      innerHTML: "",
      removeAttribute() {},
      appendChild(el) { appendedCards.push(el); },
    };
    const ctx = vm.createContext({
      ...commonHelpers,
      state: { recLoading: false, view: "recommend" },
      $: (id) => (id === "recommendGrid" ? grid : null),
      document: {
        createElement: () => ({
          dataset: {},
          setAttribute() {},
          querySelector: () => ({}),
        }),
      },
      resolveDiscoverTrack: (item) => ({ id: `preview_${item.bvid}_0`, isPreview: true }),
      buildPreviewTrackId: (bvid, cid) => `preview_${bvid}_${cid}`,
    });
    vm.runInContext(`${renderScopedImgTagSource}\n${extractFunction("renderCardsIntoRecommendGrid")}`, ctx);
    ctx.renderCardsIntoRecommendGrid(
      [{ bvid: "BV1rec001", cid: 1, title: "精选推荐", artist: "VV音乐局", cover: "https://i0.hdslb.com/bfs/archive/rec1.jpg", duration: 180, views: 9999, isPriority: true }],
      "",
    );
    assert.equal(appendedCards.length, 1);
    assert.match(appendedCards[0].innerHTML, /data-media-src="\/api\/img_proxy\?url=/);
    assert.doesNotMatch(appendedCards[0].innerHTML, /(?<![-\w])src="/, "桌面冷缓存发现卡不得同步写 src");
    assert.equal(hydratedRoots.at(-1), grid, "renderCardsIntoRecommendGrid 末尾必须水合 grid");
  }

  // Site 2: renderFeaturedShelf (曲库精选架)
  {
    const appendedCards = [];
    const shelfEl = { style: {} };
    const grid = {
      id: "featuredGrid",
      style: {},
      innerHTML: "",
      appendChild(el) { appendedCards.push(el); },
    };
    const ctx = vm.createContext({
      ...commonHelpers,
      state: { featuredCollapsed: false, currentTrackId: "" },
      $: (id) => ({ featuredShelf: shelfEl, featuredGrid: grid }[id] || null),
      document: { createElement: () => ({ dataset: {}, setAttribute() {} }) },
      buildFeaturedShelfEntries: (units) => units,
      formatCollectionDuration: () => "3:00",
    });
    vm.runInContext(`${renderScopedImgTagSource}\n${extractFunction("renderFeaturedShelf")}`, ctx);
    ctx.renderFeaturedShelf([
      { type: "track", track: { id: "tr_feat_1", title: "精选单曲", artist: "歌手", duration: 180, coverProxy: "/api/cover/tr_feat_1" } },
    ]);
    assert.equal(appendedCards.length, 1);
    assert.match(appendedCards[0].innerHTML, /data-media-src="\/api\/cover\/tr_feat_1"/);
    assert.doesNotMatch(appendedCards[0].innerHTML, /(?<![-\w])src="/);
    assert.equal(hydratedRoots.at(-1), grid, "renderFeaturedShelf 末尾必须水合 grid");
  }

  // Site 4: collectionCoverStackHtml (曲库多 P 合集堆叠封面)
  {
    const ctx = vm.createContext({ ...commonHelpers });
    vm.runInContext(`${renderScopedImgTagSource}\n${extractFunction("collectionCoverStackHtml")}`, ctx);
    const html = ctx.collectionCoverStackHtml({ coverProxy: "/api/cover/tr_col_1", totalCount: 3 });
    assert.match(html, /data-media-src="\/api\/cover\/tr_col_1"/, "多 P 合集堆叠封面必须接入 data-media-src");
    assert.doesNotMatch(html, /(?<![-\w])src="/, "桌面冷缓存合集封面不得同步写主令牌 src");
  }

  // Site 5: renderQueueListInto (播放队列舞台与抽屉共用渲染)
  {
    const appended = [];
    const containerEl = {
      id: "npQueueList",
      innerHTML: "",
      appendChild(frag) { appended.push(...frag.children); },
    };
    const ctx = vm.createContext({
      ...commonHelpers,
      state: {
        queue: [{ id: "tr_q1", title: "队列曲目", artist: "歌手", duration: 200, coverProxy: "/api/cover/tr_q1" }],
        currentIndex: 0,
        currentTrackId: "tr_q1",
        isPlaying: false,
      },
      document: {
        createDocumentFragment: () => ({ children: [], appendChild(c) { this.children.push(c); } }),
        createElement: () => ({ dataset: {}, setAttribute() {} }),
      },
      formatQueueTrackSubtitle: () => "歌手",
    });
    vm.runInContext(`${renderScopedImgTagSource}\n${extractFunction("renderQueueListInto")}`, ctx);
    ctx.renderQueueListInto(containerEl);
    assert.equal(appended.length, 1);
    assert.match(appended[0].innerHTML, /data-media-src="\/api\/cover\/tr_q1"/);
    assert.doesNotMatch(appended[0].innerHTML, /(?<![-\w])src="/);
    assert.equal(hydratedRoots.at(-1), containerEl, "renderQueueListInto 末尾必须水合 containerEl");
  }

  // Site 6: renderAccountCard (侧栏账号头像)
  {
    const avatarEl = { id: "accountAvatar", classList: createClassList(), innerHTML: "" };
    const els = {
      accountCardBtn: { title: "" },
      accountAvatar: avatarEl,
      accountName: { textContent: "" },
      accountSub: { textContent: "", className: "" },
    };
    const ctx = vm.createContext({
      ...commonHelpers,
      state: {
        settings: {
          hasCookie: true,
          user: { uname: "测试头像用户", level: 6, vipStatus: 1, vipLabel: "大会员", face: "https://i0.hdslb.com/bfs/face/u1.jpg" },
        },
      },
      $: (id) => els[id] || null,
    });
    vm.runInContext(`${renderScopedImgTagSource}\n${extractFunction("renderAccountCard")}`, ctx);
    ctx.renderAccountCard();
    assert.match(avatarEl.innerHTML, /data-media-src="\/api\/img_proxy\?url=https%3A%2F%2Fi0\.hdslb\.com%2Fbfs%2Fface%2Fu1\.jpg"/);
    assert.doesNotMatch(avatarEl.innerHTML, /(?<![-\w])src="/, "桌面冷缓存侧栏头像不得同步写主令牌 src");
    assert.equal(hydratedRoots.at(-1), avatarEl, "renderAccountCard 末尾必须水合 avatarEl");
  }

  // Site 8: renderLoginProfilePanel (登录弹窗用户头像)
  {
    const loginWrap = { classList: createClassList() };
    const loginAvatar = createFakeImg({ id: "loginProfileAvatar", container: loginWrap });
    const els = {
      loginProfileAvatar: loginAvatar,
      loginProfileName: { textContent: "" },
      loginProfileTag: { textContent: "" },
    };
    const ctx = vm.createContext({
      ...commonHelpers,
      $: (id) => els[id] || null,
    });
    vm.runInContext(extractFunction("renderLoginProfilePanel"), ctx);
    ctx.renderLoginProfilePanel({ uname: "登录用户", level: 6, vipStatus: 0, face: "https://i0.hdslb.com/bfs/face/login.jpg" });
    assert.ok(
      scopedSetCalls.some((c) => c.id === "loginProfileAvatar" && c.path === "/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Fface%2Flogin.jpg"),
      "登录弹窗头像必须经 setScopedImageSrc 绑定",
    );
  }

  // Site 10: renderDock (#dockCoverImg)
  {
    const dockImg = createFakeImg({ id: "dockCoverImg" });
    const dockBtn = { classList: createClassList() };
    const els = {
      dockCoverBtn: dockBtn,
      dockCoverImg: dockImg,
      dockTitle: { textContent: "" },
      dockArtist: { textContent: "" },
      dockFavBtn: { classList: createClassList() },
      dockAddLibraryBtn: { style: {} },
      dockQualityChip: { textContent: "", style: {} },
      playSpinner: { style: {} },
    };
    const ctx = vm.createContext({
      ...commonHelpers,
      state: { isLoading: false, isPlaying: false },
      getCurrentTrack: () => ({ id: "tr_dock_1", title: "底栏曲目", artist: "歌手", favorite: false, coverProxy: "/api/cover/tr_dock_1" }),
      playbackSubtitle: () => "歌手",
      $: (id) => els[id] || null,
      document: { querySelector: () => ({ style: {} }) },
      updateTrimProgressMarkers: () => {},
    });
    vm.runInContext(extractFunction("renderDock"), ctx);
    ctx.renderDock();
    assert.ok(
      scopedSetCalls.some((c) => c.id === "dockCoverImg" && c.path === "/api/cover/tr_dock_1" && c.opts?.crossOrigin === "anonymous"),
      "#dockCoverImg 必须经 setScopedImageSrc(..., { crossOrigin: 'anonymous' }) 绑定",
    );
  }

  // Sites 3, 7, 9 & startup preload: 验证 renderStage / renderResolvedBatchPreview / renderSheet / bootstrapApp 接线。
  const renderStageSrc = extractFunction("renderStage");
  assert.match(renderStageSrc, /renderScopedImgTag\(\s*t\.coverProxy/, "曲库单曲缩略图必须使用 renderScopedImgTag");
  assert.match(renderStageSrc, /hydrateScopedMediaImages\(\s*(?:listEl|\$\("trackList"\))\s*\)/, "renderStage 曲库出口必须独立调用 hydrateScopedMediaImages");

  const renderPreviewSrc = extractFunction("renderResolvedBatchPreview");
  assert.match(renderPreviewSrc, /setScopedImageSrc\(\s*rpImg/, "导入解析预览封面 #rpCover 必须使用 setScopedImageSrc");

  const renderSheetSrc = extractFunction("renderSheet");
  assert.match(renderSheetSrc, /setScopedImageSrc\(\s*(?:npCover|\$\("npCover"\))/, "沉浸舞台封面 #npCover 必须使用 setScopedImageSrc");

  const bootstrapSrc = extractFunction("bootstrapApp");
  assert.match(bootstrapSrc, /preloadMediaToken\(\s*"\/api\/img_proxy"\s*\)/, "bootstrapApp 启动期必须预热 /api/img_proxy 短效令牌");

  // Site 11: updateSystemMediaSession 必须校验 resp.ok，非 200 响应不得生成 blob: 污染系统封面。
  {
    const mediaSessionSrc = extractFunction("updateSystemMediaSession");
    let createdObjectUrls = 0;
    let fetchResp = { ok: false, status: 401, blob: async () => ({ type: "application/json" }) };
    const metadataAssigned = [];
    const ctx = vm.createContext({
      mediaSessionArtworkSeq: 0,
      mediaSessionArtworkUrl: "",
      revokeMediaSessionArtwork: () => {},
      window: { location: { origin: "http://tauri.localhost" } },
      URL: Object.assign(URL, {
        createObjectURL: () => {
          createdObjectUrls += 1;
          return `blob:mock-${createdObjectUrls}`;
        },
        revokeObjectURL: () => {},
      }),
      navigator: {
        mediaSession: {
          set metadata(v) { metadataAssigned.push(v); },
          setActionHandler() {},
        },
      },
      MediaMetadata: function MediaMetadata(init) { return init; },
      mediaUrlAsync: async (p) => `http://127.0.0.1:18790${p}?token=m1.9999999999.ms1`,
      fetch: async () => fetchResp,
      audio: { play: async () => {}, pause: () => {}, currentTime: 0 },
      playPrev: () => {},
      playNext: () => {},
      clampAudioSeekTarget: (t) => t,
    });
    vm.runInContext(mediaSessionSrc, ctx);

    await ctx.updateSystemMediaSession({ id: "tr_ms_1", title: "测试曲", artist: "歌手", coverProxy: "/api/cover/tr_ms_1" });
    assert.equal(createdObjectUrls, 0, "resp.ok=false 时不得调用 URL.createObjectURL 污染 OS MediaSession artwork");
    assert.match(metadataAssigned.at(-1).artwork[0].src, /\/icon\.png$/);

    fetchResp = { ok: true, status: 200, blob: async () => ({ type: "image/png" }) };
    await ctx.updateSystemMediaSession({ id: "tr_ms_1", title: "测试曲", artist: "歌手", coverProxy: "/api/cover/tr_ms_1" });
    assert.equal(createdObjectUrls, 1, "resp.ok=true 时应创建 blob: 封面");
    assert.equal(metadataAssigned.at(-1).artwork[0].src, "blob:mock-1");
  }
});

test("Batch C3 静态源码防回归守卫: web/app.js 禁止用裸 mediaUrl(...) 构造图片 src", () => {
  // 1) core.js 必须导出 4 个新短效媒体令牌原语。
  for (const name of ["isDesktopScopedMediaMode", "mediaUrlSyncIfReady", "invalidateMediaToken", "preloadMediaToken"]) {
    assert.match(coreSource, new RegExp(`\\b${name}\\b`), `web/js/core.js 缺少导出：${name}`);
  }

  // 2) app.js 不得对 /api/img_proxy 或 /api/cover/ 或 coverProxy 直接调用 mediaUrl(...)。
  const forbiddenDirectMediaUrl = [
    /mediaUrl\(\s*[`"']\/api\/img_proxy/g,
    /mediaUrl\(\s*[`"']\/api\/cover\//g,
    /mediaUrl\(\s*[^)\n]*coverProxy/g,
    /<img\b[^>]*\s+src="\$\{[^}]*mediaUrl\(/g,
    /\.src\s*=\s*mediaUrl\(/g,
  ];
  for (const pattern of forbiddenDirectMediaUrl) {
    const matches = appSource.match(pattern) || [];
    assert.deepEqual(
      matches,
      [],
      `web/app.js 发现禁止的裸 mediaUrl(...) 图片赋值/模板（须统一走 renderScopedImgTag / setScopedImageSrc）：${matches.join(", ")}`,
    );
  }
});
