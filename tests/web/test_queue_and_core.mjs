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
