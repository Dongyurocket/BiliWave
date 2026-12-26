#!/usr/bin/env node
/* SPDX-License-Identifier: MIT */
/**
 * Batch 6 离线单测：队列引擎（随机模式拖拽保序、多模式切换、裁剪区间钳位）、
 * BiliWaveCore（escapeHtml 含单引号、openInUserBrowser）与 BiliWaveModals（Tab 焦点循环、promptAction）。
 *
 * 零外部依赖，直接从 `web/app.js`、`web/js/core.js`、`web/js/modals.js` 源码抽取并在独立 `vm` 上下文求值。
 * 运行：`node --test tests/web/test_queue_and_core.mjs`
 */

import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, "..", "..");
const APP_JS = path.join(REPO_ROOT, "web", "app.js");
const CORE_JS = path.join(REPO_ROOT, "web", "js", "core.js");
const MODALS_JS = path.join(REPO_ROOT, "web", "js", "modals.js");

const QUEUE_START = "// ===== BILIWAVE_QUEUE_ENGINE_START =====";
const QUEUE_END = "// ===== BILIWAVE_QUEUE_ENGINE_END =====";

function localizeValue(value, seen = new WeakMap()) {
  if (value === null || typeof value !== "object") return value;
  if (seen.has(value)) return seen.get(value);
  if (Array.isArray(value)) {
    const out = [];
    seen.set(value, out);
    value.forEach((item) => out.push(localizeValue(item, seen)));
    return out;
  }
  const out = {};
  seen.set(value, out);
  Object.keys(value).forEach((key) => {
    out[key] = localizeValue(value[key], seen);
  });
  return out;
}

function loadQueueEngine() {
  const source = fs.readFileSync(APP_JS, "utf8");
  const startIdx = source.indexOf(QUEUE_START);
  const endIdx = source.indexOf(QUEUE_END);
  assert.ok(startIdx >= 0, `web/app.js 缺少起始标记：${QUEUE_START}`);
  assert.ok(endIdx > startIdx, `web/app.js 缺少结束标记：${QUEUE_END}`);
  const block = source.slice(startIdx + QUEUE_START.length, endIdx);

  const exported = [
    "PLAY_MODE_ORDER",
    "PLAY_MODE_META",
    "normalizePlayMode",
    "normalizePlaylistDefaultPlayMode",
    "nextPlayMode",
    "fisherYatesShuffle",
    "buildShuffledQueue",
    "reshuffleNextRound",
    "reconcileQueueForModeChange",
    "computeNextQueueStep",
    "computePrevQueueStep",
    "reorderItemsByDrop",
    "reorderQueueByIndex",
    "applyQueueDragReorder",
    "getTrackClipRange",
    "clampSeekToClipRange",
    "sortTracksForView",
  ];

  const sandbox = {};
  const code = `"use strict";\n${block}\n;globalThis.__QUEUE_ENGINE__ = { ${exported.join(", ")} };`;
  vm.createContext(sandbox);
  vm.runInContext(code, sandbox, { filename: "app.js#queue-engine" });

  const wrapped = {};
  exported.forEach((name) => {
    const val = sandbox.__QUEUE_ENGINE__[name];
    assert.ok(val !== undefined, `队列引擎缺少导出：${name}`);
    wrapped[name] = typeof val === "function"
      ? (...args) => localizeValue(val(...args))
      : localizeValue(val);
  });
  return wrapped;
}

function loadCore(envOverrides = {}) {
  const source = fs.readFileSync(CORE_JS, "utf8");
  const win = {
    document: { getElementById: () => null },
    Headers,
    fetch: envOverrides.fetch || (async () => ({ ok: true, json: async () => ({}) })),
    open: envOverrides.open || (() => {}),
    ...envOverrides.windowProps,
  };
  win.window = win;
  const sandbox = {
    window: win,
    document: win.document,
    Headers,
    fetch: win.fetch,
    setTimeout,
    clearTimeout,
  };
  vm.createContext(sandbox);
  vm.runInContext(source, sandbox, { filename: "web/js/core.js" });
  return win.BiliWaveCore;
}

function loadModalsWithFakeDom() {
  const source = fs.readFileSync(MODALS_JS, "utf8");
  const keydownListeners = [];
  let activeElement = null;

  function makeButton(id) {
    const el = {
      id,
      style: {},
      dataset: {},
      hasAttribute: () => false,
      getAttribute: () => null,
      offsetParent: {},
      getClientRects: () => [{}],
      focus() { activeElement = el; },
      addEventListener() {},
    };
    return el;
  }

  const btn1 = makeButton("modalBtn1");
  const btn2 = makeButton("modalBtn2");
  const modalEl = {
    id: "testModal",
    style: { display: "none" },
    dataset: {},
    contains: (node) => node === btn1 || node === btn2 || node === modalEl,
    querySelectorAll: () => [btn1, btn2],
    addEventListener() {},
  };

  const elementsById = { testModal: modalEl };
  const fakeDoc = {
    body: {},
    get activeElement() { return activeElement; },
    set activeElement(v) { activeElement = v; },
    contains: () => true,
    getElementById: (id) => elementsById[id] || null,
    querySelectorAll: (sel) => (sel === ".modal-backdrop" ? [modalEl] : []),
    addEventListener: (evt, fn) => {
      if (evt === "keydown") keydownListeners.push(fn);
    },
  };

  const win = {
    document: fakeDoc,
    confirm: () => true,
    prompt: () => "fallback",
  };
  win.window = win;
  const sandbox = { window: win, document: fakeDoc, setTimeout, clearTimeout };
  vm.createContext(sandbox);
  vm.runInContext(source, sandbox, { filename: "web/js/modals.js" });

  return {
    modals: win.BiliWaveModals,
    btn1,
    btn2,
    modalEl,
    setActive(el) { activeElement = el; },
    getActive() { return activeElement; },
    dispatchKeydown(key, shiftKey = false) {
      let prevented = false;
      const ev = { key, shiftKey, preventDefault() { prevented = true; } };
      keydownListeners.forEach((fn) => fn(ev));
      return prevented;
    },
  };
}

const Q = loadQueueEngine();

function interruptedPlayback(position, track = {}, buildUrl = async () => "retry") {
  const source = fs.readFileSync(APP_JS, "utf8");
  const audio = Object.assign(new EventTarget(), {
    currentTime: position, duration: 180, playbackRate: 1.5,
    load() { this.currentTime = 0; this.playbackRate = 1; },
    async play() {},
  });
  const context = vm.createContext({
    audio, state: { settings: {}, playbackRate: 1.5 },
    playToken: 1, handledErrorToken: -1, retriedPlayToken: -1,
    retryPendingToken: -1, retryTimer: null,
    pendingAudioMetaHandler: null, getTrackClipRange: Q.getTrackClipRange,
    buildTrackStreamUrlScoped: buildUrl,
    setTimeout(callback) { context.retry = callback; return 1; },
    clearTimeout() {},
  });
  for (const name of ["setAudioMetadataOnce", "handlePlaybackFailure"]) {
    const match = source.match(new RegExp(`^  function ${name}\\([^]*?^  }`, "m"));
    vm.runInContext(match[0], context);
  }
  context.handlePlaybackFailure({ source: "bilibili", ...track }, 1, "network");
  return context;
}

test("断流重试：恢复绝对秒数与倍速，只定位一次", async () => {
  const { audio, retry } = interruptedPlayback(14.304);
  await retry();
  audio.dispatchEvent(new Event("loadedmetadata"));
  assert.equal(audio.currentTime, 14.304);
  assert.equal(audio.playbackRate, 1.5);
  audio.currentTime = 27;
  audio.dispatchEvent(new Event("loadedmetadata"));
  assert.equal(audio.currentTime, 27);
});

test("断流重试：章节不重复叠加起点，避开提前切歌区间", async () => {
  const chapter = { isChapter: true, trimStart: 30, trimEnd: 60 };
  for (const [position, expected] of [[42, 42], [63, 59.7]]) {
    const { audio, retry } = interruptedPlayback(position, chapter);
    await retry();
    audio.dispatchEvent(new Event("loadedmetadata"));
    assert.equal(audio.currentTime, expected);
  }
});

test("断流重试：切歌后旧定时器、异步等待与旧元数据回调不干扰新曲目", async () => {
  const before = interruptedPlayback(14);
  before.playToken++;
  await before.retry();
  assert.equal(before.audio.src, undefined);

  let resolveUrl;
  const duringAwait = interruptedPlayback(14, {}, () => new Promise((r) => { resolveUrl = r; }));
  const pendingRetry = duringAwait.retry();
  duringAwait.playToken++;
  resolveUrl("stale-retry");
  await pendingRetry;
  assert.equal(duringAwait.audio.src, undefined);
  duringAwait.audio.currentTime = 5;
  duringAwait.audio.dispatchEvent(new Event("loadedmetadata"));
  assert.equal(duringAwait.audio.currentTime, 5);

  const after = interruptedPlayback(14);
  await after.retry();
  after.playToken++;
  after.audio.currentTime = 5;
  after.audio.dispatchEvent(new Event("loadedmetadata"));
  assert.equal(after.audio.currentTime, 5);
});

function mkTrack(id, extra = {}) {
  return { id, title: `Track ${id}`, duration: 200, trimStart: 0, trimEnd: 0, ...extra };
}

// ===================== 1. Queue Drag Reorder (WA-15) =====================

test("WA-15: shuffle 模式下拖拽队列不破坏 originalQueue，且正确维护 currentIndex", () => {
  const original = [mkTrack("a"), mkTrack("b"), mkTrack("c"), mkTrack("d")];
  const shuffled = [mkTrack("c"), mkTrack("a"), mkTrack("d"), mkTrack("b")];

  // 把下标 3 (b) 拖到下标 1 (a) 之前 -> [c, b, a, d]；当前播放仍在下标 0 (c)
  const res = Q.applyQueueDragReorder({
    originalQueue: original,
    queue: shuffled,
    currentIndex: 0,
    mode: "shuffle",
    fromIndex: 3,
    targetIndex: 1,
    placeAfter: false,
  });

  assert.deepEqual(res.queue.map((t) => t.id), ["c", "b", "a", "d"]);
  assert.deepEqual(res.originalQueue.map((t) => t.id), ["a", "b", "c", "d"], "shuffle 拖拽不得覆写 originalQueue");
  assert.equal(res.currentIndex, 0);

  // 把当前播放曲目 (index 0: c) 拖到下标 2 (a) 之后 -> [b, a, c, d]
  const res2 = Q.applyQueueDragReorder({
    originalQueue: res.originalQueue,
    queue: res.queue,
    currentIndex: res.currentIndex,
    mode: "shuffle",
    fromIndex: 0,
    targetIndex: 2,
    placeAfter: true,
  });
  assert.deepEqual(res2.queue.map((t) => t.id), ["b", "a", "c", "d"]);
  assert.equal(res2.currentIndex, 2);
  assert.deepEqual(res2.originalQueue.map((t) => t.id), ["a", "b", "c", "d"]);
});

test("WA-15: 非 shuffle 模式下拖拽队列同步更新 originalQueue", () => {
  const list = [mkTrack("a"), mkTrack("b"), mkTrack("c")];
  const res = Q.applyQueueDragReorder({
    originalQueue: list,
    queue: list,
    currentIndex: 1,
    mode: "list_loop",
    fromIndex: 0,
    targetIndex: 2,
    placeAfter: true,
  });
  assert.deepEqual(res.queue.map((t) => t.id), ["b", "c", "a"]);
  assert.deepEqual(res.originalQueue.map((t) => t.id), ["b", "c", "a"]);
  assert.equal(res.currentIndex, 0, "当前曲目 b 左移至下标 0");
});

test("WA-15: 队列存在重复曲目 ID 时仅移动目标下标条目", () => {
  const dupQueue = [mkTrack("dup"), mkTrack("x"), mkTrack("dup"), mkTrack("y")];
  // 仅移动下标 2 的 dup 到下标 3 (y) 之后 -> [dup(0), x(1), y(2), dup(3)]
  const res = Q.reorderQueueByIndex(dupQueue, 2, 3, true, 0);
  assert.deepEqual(res.items.map((t) => t.id), ["dup", "x", "y", "dup"]);
  assert.equal(res.currentIndex, 0);
  assert.equal(res.items.length, 4);
});

// ===================== 2. Play Mode Transitions & Step Engine =====================

test("播放模式归一化与 4 态循环（兼容旧 sequence）", () => {
  assert.equal(Q.normalizePlayMode("sequence"), "list_loop");
  assert.equal(Q.normalizePlayMode("unknown"), "list_loop");
  assert.equal(Q.normalizePlaylistDefaultPlayMode("sequence"), "list_loop");
  assert.equal(Q.normalizePlaylistDefaultPlayMode("bad_mode"), "");

  assert.equal(Q.nextPlayMode("list_loop"), "shuffle");
  assert.equal(Q.nextPlayMode("shuffle"), "single");
  assert.equal(Q.nextPlayMode("single"), "order_once");
  assert.equal(Q.nextPlayMode("order_once"), "list_loop");
});

test("reconcileQueueForModeChange: 进入随机置顶当前曲，退出随机恢复 originalQueue", () => {
  const orig = [mkTrack("a"), mkTrack("b"), mkTrack("c"), mkTrack("d")];
  const fixedRng = () => 0.1;

  const toShuffle = Q.reconcileQueueForModeChange({
    originalQueue: orig,
    queue: orig,
    currentTrackId: "c",
    prevMode: "list_loop",
    nextMode: "shuffle",
    rng: fixedRng,
  });
  assert.equal(toShuffle.queue[0].id, "c", "当前曲目应在随机队列首位");
  assert.equal(toShuffle.currentIndex, 0);
  assert.equal(toShuffle.queue.length, 4);
  assert.deepEqual(toShuffle.originalQueue.map((t) => t.id), ["a", "b", "c", "d"]);

  const backToList = Q.reconcileQueueForModeChange({
    originalQueue: toShuffle.originalQueue,
    queue: toShuffle.queue,
    currentTrackId: "c",
    prevMode: "shuffle",
    nextMode: "list_loop",
  });
  assert.deepEqual(backToList.queue.map((t) => t.id), ["a", "b", "c", "d"]);
  assert.equal(backToList.currentIndex, 2);
});

test("computeNextQueueStep / computePrevQueueStep: order_once、single、list_loop、shuffle 边界", () => {
  const q = [mkTrack("a"), mkTrack("b")];

  // order_once 末首自动结束停止，手动提示已到末首
  assert.equal(
    Q.computeNextQueueStep({ originalQueue: q, queue: q, currentIndex: 1, currentTrackId: "b", mode: "order_once", manual: false }).action,
    "stop_end",
  );
  assert.equal(
    Q.computeNextQueueStep({ originalQueue: q, queue: q, currentIndex: 1, currentTrackId: "b", mode: "order_once", manual: true }).action,
    "at_end_manual",
  );
  // order_once 首曲上一首重启而非回绕
  assert.deepEqual(
    Q.computePrevQueueStep({ queue: q, currentIndex: 0, mode: "order_once", elapsedInTrack: 1 }),
    { action: "restart", prevIndex: 0 },
  );
  // single 自然结束重播，手动切下一首推进
  assert.equal(
    Q.computeNextQueueStep({ originalQueue: q, queue: q, currentIndex: 0, currentTrackId: "a", mode: "single", manual: false }).action,
    "replay",
  );
  assert.deepEqual(
    Q.computeNextQueueStep({ originalQueue: q, queue: q, currentIndex: 0, currentTrackId: "a", mode: "single", manual: true }),
    { action: "play", nextIndex: 1 },
  );
  // shuffle 末首自动重新洗牌且不连播同一首
  const reshuffled = Q.computeNextQueueStep({
    originalQueue: q,
    queue: q,
    currentIndex: 1,
    currentTrackId: "b",
    mode: "shuffle",
    manual: false,
    rng: () => 0.0,
  });
  assert.equal(reshuffled.action, "play");
  assert.equal(reshuffled.nextIndex, 0);
  assert.notEqual(reshuffled.nextQueue[0].id, "b");
});

// ===================== 3. Clip Range & Seek Clamping (WA-04 / WA-22) =====================

test("WA-04 / WA-22: getTrackClipRange 与 clampSeekToClipRange 钳位裁剪区间", () => {
  const chapter = mkTrack("ch1", { isChapter: true, trimStart: 100, trimEnd: 220, duration: 600 });
  const range = Q.getTrackClipRange(chapter, 600);
  assert.equal(range.isChapterClip, true);
  assert.equal(range.start, 100);
  assert.equal(range.end, 220);
  assert.equal(range.clipDuration, 120);

  // 非编辑裁剪页时，快退/快进必须钳位在 [100, 219.9]
  assert.equal(Q.clampSeekToClipRange(50, chapter, 600, false), 100);
  assert.equal(Q.clampSeekToClipRange(250, chapter, 600, false), 219.9);
  assert.equal(Q.clampSeekToClipRange(150, chapter, 600, false), 150);

  // 编辑裁剪页时允许在全曲 [0, 600] 自由定位
  assert.equal(Q.clampSeekToClipRange(50, chapter, 600, true), 50);
  assert.equal(Q.clampSeekToClipRange(700, chapter, 600, true), 600);
});

// ===================== 4. BiliWaveCore: escapeHtml & openInUserBrowser (WA-07 / WA-28) =====================

test("WA-07: BiliWaveCore.escapeHtml 转义 & < > \" 和单引号 '", () => {
  const core = loadCore();
  assert.equal(
    core.escapeHtml(`<img src='x' onerror="alert(&quot;1&quot;)">`),
    "&lt;img src=&#39;x&#39; onerror=&quot;alert(&amp;quot;1&amp;quot;)&quot;&gt;",
  );
  assert.equal(core.escapeHtml("it's a 'test'"), "it&#39;s a &#39;test&#39;");
  assert.equal(core.escapeHtml(null), "");
  assert.equal(core.escapeHtml(undefined), "");
  assert.equal(core.escapeHtml(0), "0");
});

test("WA-28: BiliWaveCore.openInUserBrowser 优先通过 Tauri invoke 调用 plugin:opener|open_url 并支持回退", async () => {
  const invoked = [];
  const coreWithTauri = loadCore({
    windowProps: {
      __TAURI__: {
        core: {
          invoke: async (cmd, payload) => {
            invoked.push({ cmd, payload });
          },
        },
      },
    },
  });
  await coreWithTauri.openInUserBrowser("https://www.bilibili.com/video/BV1test");
  assert.deepEqual(localizeValue(invoked), [
    { cmd: "plugin:opener|open_url", payload: { url: "https://www.bilibili.com/video/BV1test" } },
  ]);

  // 无 Tauri 时回退 /api/open_external
  const fetched = [];
  const coreFallback = loadCore({
    fetch: async (url, opts) => {
      fetched.push({ url, method: opts.method, body: JSON.parse(opts.body) });
      return { ok: true, json: async () => ({ ok: true }) };
    },
  });
  await coreFallback.openInUserBrowser("https://github.com/Dongyurocket/BiliWave");
  assert.deepEqual(localizeValue(fetched), [
    { url: "/api/open_external", method: "POST", body: { url: "https://github.com/Dongyurocket/BiliWave" } },
  ]);
});

// ===================== 5. BiliWaveModals: Focus Trap & promptAction (WA-20 / WA-25) =====================

test("WA-20 / WA-25: BiliWaveModals 暴露 promptAction 并在弹窗打开时循环 Tab 焦点", () => {
  const env = loadModalsWithFakeDom();
  assert.equal(typeof env.modals.promptAction, "function");

  env.modals.registerModal("testModal");
  env.modals.openModal("testModal");

  // 焦点在最后一个按钮时按 Tab -> 循环到第一个按钮
  env.setActive(env.btn2);
  const preventedFwd = env.dispatchKeydown("Tab", false);
  assert.equal(preventedFwd, true);
  assert.equal(env.getActive(), env.btn1);

  // 焦点在第一个按钮时按 Shift+Tab -> 循环到最后一个按钮
  const preventedBack = env.dispatchKeydown("Tab", true);
  assert.equal(preventedBack, true);
  assert.equal(env.getActive(), env.btn2);

  env.modals.closeModal("testModal");
});

// ===================== 6. Extended looksLikeVideoInput & Platform Adaptive Copy =====================

test("BiliWaveCore.looksLikeVideoInput 识别单曲、av号、短链、合集、系列、收藏夹与 YouTube", () => {
  const core = loadCore();
  const validInputs = [
    "BV1xx411c7mD",
    "av170001",
    "分享给你 av1234567 快听",
    "https://b23.tv/abc123",
    "https://b22.top/xyz789",
    "https://www.bilibili.com/video/BV1xx411c7mD",
    "https://www.bilibili.com/medialist/play/ml123456",
    "https://www.bilibili.com/list/123456?sid=789",
    "https://space.bilibili.com/12345/favlist?fid=999",
    "https://space.bilibili.com/12345/channel/collectiondetail?sid=888",
    "https://space.bilibili.com/12345/channel/seriesdetail?sid=777",
    "https://space.bilibili.com/12345/lists/666?type=season",
    "https://youtu.be/dQw4w9WgXcQ",
    "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
  ];
  for (const input of validInputs) {
    assert.equal(core.looksLikeVideoInput(input), true, `应识别为视频/合集输入：${input}`);
  }

  const invalidInputs = [
    "周杰伦 晴天",
    "avatar ost",
    "have12345",
    "https://example.com/music",
  ];
  for (const input of invalidInputs) {
    assert.equal(core.looksLikeVideoInput(input), false, `不应误判为视频输入：${input}`);
  }
});

test("BiliWaveCore.isMacPlatform 与 macOS/Windows 平台自适应文案（yt-dlp / 快捷键 / .dmg 更新）", () => {
  const macByBridge = loadCore({ windowProps: { __BILIWAVE_DESKTOP__: { platform: "macos" } } });
  assert.equal(macByBridge.isMacPlatform(), true);

  const winByBridge = loadCore({
    windowProps: {
      __BILIWAVE_DESKTOP__: { platform: "windows" },
      navigator: { platform: "MacIntel" },
    },
  });
  assert.equal(winByBridge.isMacPlatform(), false, "显式 bridge platform 优先于 navigator");

  const macByNav = loadCore({ windowProps: { navigator: { platform: "MacIntel" } } });
  assert.equal(macByNav.isMacPlatform(), true);

  const winByNav = loadCore({ windowProps: { navigator: { platform: "Win32" } } });
  assert.equal(winByNav.isMacPlatform(), false);

  const appSource = fs.readFileSync(APP_JS, "utf8");
  const extractFn = (name) => {
    const match = appSource.match(new RegExp(`^  function ${name}\\([^]*?^  }`, "m"));
    assert.ok(match, `缺少函数 ${name}`);
    return match[0];
  };
  const sandbox = { isMacPlatform: () => false };
  vm.createContext(sandbox);
  vm.runInContext(["getPlatformCopy", "getUpdateUiCopy"].map(extractFn).join("\n"), sandbox);

  const macCopy = sandbox.getPlatformCopy(true);
  assert.match(macCopy.ytDlpTitleHtml, /yt-dlp/);
  assert.doesNotMatch(macCopy.ytDlpTitleHtml, /\.exe/i);
  assert.match(macCopy.ytDlpPlaceholder, /\/opt\/homebrew\/bin\/yt-dlp/);
  assert.doesNotMatch(macCopy.ytDlpHintEmptyHtml, /仅支持.*\.exe/);
  assert.match(macCopy.desktopShortcutsTitle, /Control\+Option/);
  assert.match(macCopy.importShortcutHint, /⌘\+Enter/);

  const winCopy = sandbox.getPlatformCopy(false);
  assert.match(winCopy.ytDlpTitleHtml, /yt-dlp\.exe/);
  assert.match(winCopy.desktopShortcutsTitle, /Ctrl\+Alt/);

  const macUpdate = sandbox.getUpdateUiCopy({ isMac: true, isPortable: false });
  assert.match(macUpdate.packageLabel, /\.dmg/);
  assert.equal(macUpdate.launchToast, "已校验并挂载 .dmg，请将 BiliWave.app 拖入应用程序目录覆盖更新");
  assert.match(macUpdate.readyHint, /BiliWave\.app/);

  const winUpdate = sandbox.getUpdateUiCopy({ isMac: false, isPortable: false });
  assert.match(winUpdate.packageLabel, /\.exe/);
});

// ===================== 7. Desktop Scoped Media Token Primitives (Batch C1 / C3) =====================

const TEST_MAIN_SESSION_TOKEN = "0123456789abcdef".repeat(4);

function makeScopedToken(tag = "sig01", ttlSec = 600) {
  const exp = Math.floor(Date.now() / 1000) + ttlSec;
  return `m1.${exp}.${tag}`;
}

function createDeferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function loadDesktopScopedCore(invokeImpl, extraWindowProps = {}) {
  return loadCore({
    windowProps: {
      __BILIWAVE_DESKTOP__: {
        isDesktop: true,
        serverUrl: "http://127.0.0.1:18790",
        token: TEST_MAIN_SESSION_TOKEN,
        tokenHeader: "X-BiliWave-Token",
      },
      __TAURI__: {
        core: {
          invoke: invokeImpl,
        },
      },
      ...extraWindowProps,
    },
  });
}

test("Desktop scoped media: isDesktopScopedMediaMode 仅在 Tauri 桌面桥接就绪时返回 true", () => {
  const desktopTauri = loadDesktopScopedCore(async () => ({ token: makeScopedToken() }));
  assert.equal(desktopTauri.isDesktopScopedMediaMode(), true);

  const desktopInternals = loadCore({
    windowProps: {
      __BILIWAVE_DESKTOP__: {
        isDesktop: true,
        serverUrl: "http://127.0.0.1:18790",
        token: TEST_MAIN_SESSION_TOKEN,
      },
      __TAURI_INTERNALS__: {
        invoke: async () => ({ token: makeScopedToken() }),
      },
    },
  });
  assert.equal(desktopInternals.isDesktopScopedMediaMode(), true);

  const standaloneBrowser = loadCore();
  assert.equal(standaloneBrowser.isDesktopScopedMediaMode(), false);

  const bridgeWithoutTauri = loadCore({
    windowProps: {
      __BILIWAVE_DESKTOP__: {
        isDesktop: true,
        serverUrl: "http://127.0.0.1:18790",
        token: TEST_MAIN_SESSION_TOKEN,
      },
    },
  });
  assert.equal(bridgeWithoutTauri.isDesktopScopedMediaMode(), false);

  const tauriWithoutBridge = loadCore({
    windowProps: {
      __TAURI__: { core: { invoke: async () => ({ token: makeScopedToken() }) } },
    },
  });
  assert.equal(tauriWithoutBridge.isDesktopScopedMediaMode(), false);
});

test("Desktop scoped media: mediaUrlSyncIfReady 冷缓存绝不泄露主 SessionToken，预热后同步返回 m1. 签名 URL", async () => {
  const calls = [];
  const token = makeScopedToken("preloaded01", 600);
  const core = loadDesktopScopedCore(async (cmd, payload) => {
    calls.push({ cmd, payload: localizeValue(payload) });
    return { token };
  });

  const proxyPathA = "/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Farchive%2Fa.jpg";
  const proxyPathB = "/api/img_proxy?url=https%3A%2F%2Fi1.hdslb.com%2Fbfs%2Farchive%2Fb.jpg";
  const coverPath = "/api/cover/tr_cold_01";

  // 冷缓存必须返回空字符串，绝不能回退拼接 64 位主 SessionToken。
  assert.equal(core.mediaUrlSyncIfReady(proxyPathA), "");
  assert.equal(core.mediaUrlSyncIfReady(coverPath), "");
  assert.equal(calls.length, 0);

  // 启动预热 /api/img_proxy 后，所有 /api/img_proxy 查询同步命中缓存且零额外 IPC。
  await core.preloadMediaToken("/api/img_proxy");
  assert.equal(calls.length, 1);
  assert.deepEqual(calls[0], { cmd: "issue_media_token", payload: { path: "/api/img_proxy" } });

  const urlA = core.mediaUrlSyncIfReady(proxyPathA);
  const urlB = core.mediaUrlSyncIfReady(proxyPathB);
  assert.equal(urlA, `http://127.0.0.1:18790${proxyPathA}&token=${encodeURIComponent(token)}`);
  assert.equal(urlB, `http://127.0.0.1:18790${proxyPathB}&token=${encodeURIComponent(token)}`);
  assert.equal(urlA.includes(TEST_MAIN_SESSION_TOKEN), false, "URL 绝不得泄露主 SessionToken");
  assert.equal(urlB.includes(TEST_MAIN_SESSION_TOKEN), false, "URL 绝不得泄露主 SessionToken");
  assert.equal(calls.length, 1, "缓存命中后 mediaUrlSyncIfReady 不得追加 IPC");

  // 不同路径的封面仍处于冷缓存。
  assert.equal(core.mediaUrlSyncIfReady(coverPath), "");
});

test("Desktop scoped media: 18 次并发 issueMediaToken / mediaUrlAsync 去重为 1 次 IPC", async () => {
  const calls = [];
  const deferredByPath = new Map();
  const core = loadDesktopScopedCore((cmd, payload) => {
    const cleanPath = payload?.path || "";
    calls.push({ cmd, path: cleanPath });
    const d = createDeferred();
    deferredByPath.set(cleanPath, d);
    return d.promise;
  });

  // 模拟发现页首屏 18 张推荐卡片冷启动并发请求 /api/img_proxy 令牌。
  const proxyPromises = Array.from({ length: 18 }, (_, i) =>
    core.mediaUrlAsync(`/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Farchive%2Fcard_${i}.jpg`),
  );
  // 同时并发直接调用 issueMediaToken("/api/img_proxy") 也应复用同一条在途 IPC。
  const directTokenPromises = [
    core.issueMediaToken("/api/img_proxy"),
    core.issueMediaToken("/api/img_proxy"),
  ];

  assert.equal(calls.length, 1, "18+2 次并发请求同路径必须收敛为 1 次 invoke('issue_media_token')");
  assert.equal(calls[0].cmd, "issue_media_token");
  assert.equal(calls[0].path, "/api/img_proxy");

  const token = makeScopedToken("dedup18", 600);
  deferredByPath.get("/api/img_proxy").resolve({ token });

  const [urls, directTokens] = await Promise.all([
    Promise.all(proxyPromises),
    Promise.all(directTokenPromises),
  ]);

  assert.equal(calls.length, 1, "完成后仍仅产生 1 次 IPC");
  assert.deepEqual(directTokens, [token, token]);
  urls.forEach((url, i) => {
    assert.equal(
      url,
      `http://127.0.0.1:18790/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Farchive%2Fcard_${i}.jpg&token=${encodeURIComponent(token)}`,
    );
    assert.equal(url.includes(TEST_MAIN_SESSION_TOKEN), false);
  });

  // 不同路径独立签发，不互相串用。
  const coverA = core.mediaUrlAsync("/api/cover/tr_a");
  const coverA2 = core.mediaUrlAsync("/api/cover/tr_a");
  const coverB = core.mediaUrlAsync("/api/cover/tr_b");
  assert.equal(calls.length, 3, "两个不同封面路径应各发 1 次 IPC");
  const tokA = makeScopedToken("coverA", 600);
  const tokB = makeScopedToken("coverB", 600);
  deferredByPath.get("/api/cover/tr_a").resolve({ token: tokA });
  deferredByPath.get("/api/cover/tr_b").resolve({ token: tokB });
  const [urlA1, urlA2, urlB] = await Promise.all([coverA, coverA2, coverB]);
  assert.equal(urlA1, `http://127.0.0.1:18790/api/cover/tr_a?token=${encodeURIComponent(tokA)}`);
  assert.equal(urlA2, urlA1);
  assert.equal(urlB, `http://127.0.0.1:18790/api/cover/tr_b?token=${encodeURIComponent(tokB)}`);
});

test("Desktop scoped media: invalidateMediaToken 清除缓存并触发重新签发新令牌", async () => {
  let seq = 0;
  const calls = [];
  const core = loadDesktopScopedCore(async (cmd, payload) => {
    seq += 1;
    calls.push({ cmd, path: payload?.path });
    return { token: makeScopedToken(`fresh_v${seq}`, 600) };
  });

  const pathWithQuery = "/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Farchive%2Fx.jpg";
  const firstUrl = await core.mediaUrlAsync(pathWithQuery);
  assert.match(firstUrl, /token=m1\.\d+\.fresh_v1$/);
  assert.equal(core.mediaUrlSyncIfReady(pathWithQuery), firstUrl);
  assert.equal(calls.length, 1);

  // 传入带 query 的路径也应按 cleanPath 正确清除 /api/img_proxy 缓存。
  core.invalidateMediaToken("/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Farchive%2Fother.jpg");
  assert.equal(core.mediaUrlSyncIfReady(pathWithQuery), "", "invalidate 后同步读取应回到冷缓存");

  const secondUrl = await core.mediaUrlAsync(pathWithQuery);
  assert.match(secondUrl, /token=m1\.\d+\.fresh_v2$/);
  assert.notEqual(secondUrl, firstUrl);
  assert.equal(secondUrl.includes(TEST_MAIN_SESSION_TOKEN), false);
  assert.equal(calls.length, 2);
});

test("Desktop scoped media: IPC 失败或返回空值时 mediaUrlAsync 返回空字符串且绝不泄露主令牌", async () => {
  let mode = "throw";
  let attempts = 0;
  const core = loadDesktopScopedCore(async () => {
    attempts += 1;
    if (mode === "throw") throw new Error("ipc bridge unavailable");
    if (mode === "empty") return { token: "" };
    return { token: makeScopedToken("recovered01", 600) };
  });

  const proxyPath = "/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Farchive%2Ffail.jpg";
  const failedThrow = await core.mediaUrlAsync(proxyPath);
  assert.equal(failedThrow, "", "IPC 异常时桌面模式必须返回空字符串，不得回落主 SessionToken");
  assert.equal(failedThrow.includes(TEST_MAIN_SESSION_TOKEN), false);

  mode = "empty";
  const failedEmpty = await core.mediaUrlAsync("/api/cover/tr_fail_01");
  assert.equal(failedEmpty, "", "IPC 返回空令牌时桌面模式必须返回空字符串");
  assert.equal(failedEmpty.includes(TEST_MAIN_SESSION_TOKEN), false);

  // 确认失败后 in-flight Map 已清理，IPC 恢复后可正常签发。
  mode = "ok";
  const recovered = await core.mediaUrlAsync(proxyPath);
  assert.match(recovered, /token=m1\.\d+\.recovered01$/);
  assert.equal(recovered.includes(TEST_MAIN_SESSION_TOKEN), false);
  assert.equal(attempts, 3);
});

test("Desktop scoped media: 独立浏览器与非 Tauri 桥接保持向后兼容", async () => {
  const pathWithQuery = "/api/img_proxy?url=https%3A%2F%2Fi0.hdslb.com%2Fbfs%2Farchive%2Fweb.jpg";
  const standalone = loadCore();
  assert.equal(standalone.isDesktopScopedMediaMode(), false);
  assert.equal(standalone.mediaUrl(pathWithQuery), pathWithQuery);
  assert.equal(standalone.mediaUrlSyncIfReady(pathWithQuery), pathWithQuery);
  assert.equal(await standalone.mediaUrlAsync(pathWithQuery), pathWithQuery);

  const nonTauriBridge = loadCore({
    windowProps: {
      __BILIWAVE_DESKTOP__: {
        isDesktop: true,
        serverUrl: "http://127.0.0.1:18790",
        token: TEST_MAIN_SESSION_TOKEN,
      },
    },
  });
  const legacyExpected = `http://127.0.0.1:18790${pathWithQuery}&token=${encodeURIComponent(TEST_MAIN_SESSION_TOKEN)}`;
  assert.equal(nonTauriBridge.isDesktopScopedMediaMode(), false);
  assert.equal(nonTauriBridge.mediaUrl(pathWithQuery), legacyExpected);
  assert.equal(nonTauriBridge.mediaUrlSyncIfReady(pathWithQuery), legacyExpected);
  assert.equal(await nonTauriBridge.mediaUrlAsync(pathWithQuery), legacyExpected);
});
