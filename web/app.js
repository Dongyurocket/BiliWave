/* BiliWave V2.0 — Bit-Perfect Direct Audio + Seamless Apple Music UI */
/* SPDX-License-Identifier: MIT */

(() => {
  "use strict";

  const {
    $,
    fmtTime,
    fmtBytes,
    fmtViews,
    escapeHtml,
    looksLikeVideoInput,
    isMacPlatform,
    isImeComposing,
    debounce,
    showToast,
    prefersReducedMotion,
    getDesktopBridge,
    getTauriInvoke,
    isDesktopScopedMediaMode,
    mediaUrl,
    mediaUrlSyncIfReady,
    mediaUrlAsync,
    issueMediaToken,
    invalidateMediaToken,
    preloadMediaToken,
    api,
    fetchBackendHealth,
    openInUserBrowser,
    syncDesktopTrayPlayback,
    withBusy,
  } = window.BiliWaveCore;

  const {
    isAnyModalOpen,
  } = window.BiliWaveModals;

  const modalCanCloseGuards = new Map();
  let updateDownloadActive = false;

  function canCloseModal(id) {
    const guard = modalCanCloseGuards.get(id);
    return typeof guard === "function" ? !!guard() : true;
  }

  function isTopModalCloseBlocked() {
    if (typeof window.BiliWaveModals?.getTopModalId === "function") {
      const topId = window.BiliWaveModals.getTopModalId();
      if (!topId) return false;
      const topGuard = modalCanCloseGuards.get(topId);
      return typeof topGuard === "function" ? !topGuard() : false;
    }
    // Fallback for hosts without the stack API (kept for legacy unit sandboxes).
    for (const [id, guard] of modalCanCloseGuards.entries()) {
      const el = $(id);
      if (el && el.style.display && el.style.display !== "none" && !guard()) {
        return true;
      }
    }
    return false;
  }

  function closeModal(id, opts = {}) {
    if (!opts?.force && !canCloseModal(id)) return false;
    window.BiliWaveModals.closeModal(id);
    return true;
  }

  function closeTopModal() {
    if (isTopModalCloseBlocked()) return false;
    return window.BiliWaveModals.closeTopModal();
  }

  function syncModalBackground() {
    const modalBlocked = isAnyModalOpen();
    const sheetOpen = !!state.sheetOpen;
    const drawerOpen = !!state.queueDrawerOpen;
    document.querySelector(".app-shell").inert = modalBlocked || sheetOpen || drawerOpen;
    $("playerDock").inert = modalBlocked || drawerOpen;
    $("immersiveSheet").inert = modalBlocked || !sheetOpen || drawerOpen;
  }

  function registerModal(id, options = {}) {
    const hasCanClose = typeof options.canClose === "function";
    if (hasCanClose) {
      modalCanCloseGuards.set(id, options.canClose);
    } else {
      modalCanCloseGuards.delete(id);
    }
    const { canClose, ...restOptions } = options;
    const passBackdropToBase = !hasCanClose && restOptions.closeOnBackdrop !== false;
    // 遮罩、Escape 和关闭按钮共用此回调，在弹窗栈恢复焦点前解除 inert。
    window.BiliWaveModals.registerModal(id, {
      ...restOptions,
      closeOnBackdrop: passBackdropToBase,
      onClose() {
        syncModalBackground();
        options.onClose?.();
      },
    });
    if (hasCanClose && restOptions.closeOnBackdrop !== false) {
      const el = $(id);
      if (el && !el.dataset.guardedBackdropBound) {
        el.dataset.guardedBackdropBound = "1";
        el.addEventListener("click", (e) => {
          if (e.target === el) {
            closeModal(id);
          }
        });
      }
    }
  }

  function openModal(id, show = window.BiliWaveModals.openModal) {
    closeAllPopovers();
    if (state.queueDrawerOpen) closeQueueDrawer();
    const opener = document.activeElement;
    const result = show(id);
    syncModalBackground();
    const dialog = $(id);
    dialog.tabIndex = -1;
    const input = [...dialog.querySelectorAll('input[type="text"]:enabled, textarea:enabled')]
      .find((el) => el.getClientRects().length);
    (input || dialog).focus({ preventScroll: true });

    // 确认和输入弹窗由公共模块自行注册及关闭。
    if (result) {
      return result.finally(() => {
        syncModalBackground();
        if (document.activeElement === document.body) opener?.focus({ preventScroll: true });
      });
    }
  }

  function confirmAction(options) {
    return openModal("confirmModal", () => window.BiliWaveModals.confirmAction(options));
  }

  function promptAction(options) {
    return openModal("promptModal", () => window.BiliWaveModals.promptAction(options));
  }

  const SORT_ORDER_VALUES = ["default", "added", "played", "title", "duration"];
  const SORT_ORDER_LABELS = {
    default: "默认顺序",
    added: "最近添加",
    played: "最多播放",
    title: "歌名 A-Z",
    duration: "时长",
  };
  const PLAYBACK_RATES = [0.75, 1, 1.25, 1.5, 2];

  function readUiPref(key, fallback = "") {
    try {
      const val = window.localStorage.getItem(key);
      return val == null ? fallback : val;
    } catch (_) {
      return fallback;
    }
  }

  function writeUiPref(key, value) {
    try {
      if (value == null) window.localStorage.removeItem(key);
      else window.localStorage.setItem(key, String(value));
    } catch (_) {}
  }

  const initialSortOrder = readUiPref("biliwave_library_sort", "default");
  const initialPlaybackRate = Number(readUiPref("biliwave_playback_rate", "1"));

  const state = {
    tracks: [],
    playlists: [],
    settings: {
      volume: 0.85,
      playMode: "list_loop",
      visualizer: false, // Off by default for bit-perfect direct audio output
      vinylMode: false,
      autoCache: true,
      maxCacheMB: 500,
      hasCookie: false,
      user: null,
      preferredQn: 0,
      enableHiRes: true,
      volumeNorm: "off", // off | standard | dynamic
      priorityUps: [],
      closeToTray: true,
      trayHintShown: false,
      globalShortcutsEnabled: true,
      ytDlpPath: "",
      dynamicAmbient: true,
      theme: "dark",
    },
    capabilities: {
      whisperTranscribe: true,
      ytDlpConfigured: false,
    },
    appVersion: "",
    backendConnected: true,
    hasLoadedOnce: false,
    cache: { cachedCount: 0, cachedBytes: 0 },
    view: "all",
    sheetOpen: false,
    queueDrawerOpen: false,
    search: "",
    globalPlayMode: "list_loop",
    modeOverrideSource: null,
    originalQueue: [],
    queue: [],
    queueSource: null,
    currentIndex: -1,
    currentTrackId: null,
    currentQualities: [],
    currentActiveQn: 112,
    currentHasFlac: false,
    renamingTrackId: null,
    sheetTab: "lyrics", // lyrics | queue | trim
    mvMode: false,
    mvTheater: false,
    lyrics: [],
    lyricSource: "",
    lyricOffset: 0.0,
    activeLyricIdx: -1,
    isPlaying: false,
    isLoading: false,
    resolvedBatch: null,
    recMode: "ups",
    recUpMid: "all",
    recUpOrder: "click",
    recPage: 1,
    ...initialFavState(),
    favImporting: false,
    recItems: [],
    recLoading: false,
    searchQueryRemote: "",
    searchRemoteOrder: "totalrank",
    searchRemoteItems: [],
    searchRemotePage: 1,
    searchRemoteHasMore: true,
    recHasMore: true,
    sortOrder: SORT_ORDER_VALUES.includes(initialSortOrder) ? initialSortOrder : "default",
    featuredCollapsed: readUiPref("biliwave_featured_collapsed", "0") === "1",
    // Batch C4: library collection (multi-P / chapter / explicit) view state.
    expandedCollections: new Set(),
    collapsedCollections: new Set(),
    collectionShowAll: new Set(),
    collectionOrder: {},
    collectionProgress: {},
    collectionPartFilter: {},
    collectionOnly: false,
    lastCollectionProgressSaveAt: 0,
    pendingCollectionSeek: null,
    importPendingOptions: null,
    multiSelectMode: false,
    selectedTrackIds: new Set(),
    selectionAnchorId: null,
    playbackRate: PLAYBACK_RATES.includes(initialPlaybackRate) ? initialPlaybackRate : 1,
    sleepTimerMode: "off",
    sleepTimerUntil: 0,
    sleepTimerMinutes: 0,
  };

  const audio = $("audioEl");
  const mvVideo = $("mvVideoEl");
  let trackDragPayload = null;
  let sleepTimerTicker = null;
  let queueSnapshotTimer = null;
  let queueSnapshotRestored = false;

  function writeQueueSnapshotNow() {
    try {
      window.localStorage.setItem(QUEUE_SNAPSHOT_KEY, JSON.stringify(buildQueueSnapshotPayload({
        queue: state.queue,
        originalQueue: state.originalQueue,
        currentTrackId: state.currentTrackId,
        positionSec: Number.isFinite(audio.currentTime) ? audio.currentTime : 0,
        queueSource: state.queueSource,
        savedAt: Date.now(),
      })));
    } catch (_) {}
  }

  function scheduleQueueSnapshotSave(delayMs = QUEUE_SNAPSHOT_THROTTLE_MS) {
    if (!queueSnapshotRestored || queueSnapshotTimer) return;
    queueSnapshotTimer = setTimeout(() => {
      queueSnapshotTimer = null;
      writeQueueSnapshotNow();
    }, delayMs);
  }

  function restoreQueueSnapshotFromStorage() {
    if (queueSnapshotRestored) return false;
    queueSnapshotRestored = true;
    let snapshot = null;
    try {
      snapshot = parseQueueSnapshot(window.localStorage.getItem(QUEUE_SNAPSHOT_KEY));
    } catch (_) {
      return false;
    }
    const resolved = resolveQueueSnapshotData(snapshot, state.tracks);
    if (!resolved) return false;
    state.queue = resolved.queue;
    state.originalQueue = resolved.originalQueue;
    state.currentIndex = resolved.currentIndex;
    state.currentTrackId = resolved.currentTrackId;
    state.queueSource = resolved.queueSource;
    state.isPlaying = false;
    state.isLoading = false;
    if (resolved.positionSec > 0.5) {
      state.pendingCollectionSeek = { trackId: resolved.currentTrackId, positionSec: resolved.positionSec };
    }
    renderAll();
    return true;
  }

  function resolveThemeName(pref) {
    const value = String(pref || "dark").toLowerCase();
    if (value === "light") return "light";
    if (value === "system") {
      return window.matchMedia && window.matchMedia("(prefers-color-scheme: light)").matches ? "light" : "dark";
    }
    return "dark";
  }

  function applyThemePreference(pref = state.settings.theme || "dark") {
    const value = ["dark", "light", "system"].includes(pref) ? pref : "dark";
    document.documentElement.dataset.theme = resolveThemeName(value);
    const invoke = getTauriInvoke();
    if (invoke) {
      try { invoke("set_window_theme", { theme: value }).catch(() => {}); } catch (_) {}
    }
  }

  function syncAmbientMotion() {
    const enabled = state.settings.dynamicAmbient !== false;
    document.body.classList.toggle("ambient-idle", !state.isPlaying || !enabled);
  }

  // ===================== 4-Mode Playback & Fisher-Yates Queue Engine =====================
  // ===== BILIWAVE_QUEUE_ENGINE_START =====

  const PLAY_MODE_ORDER = ["list_loop", "shuffle", "single", "order_once"];

  const PLAY_MODE_META = {
    list_loop: {
      label: "列表循环",
      svg: `<svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><path d="M4 7h10a3 3 0 0 1 3 3v0a3 3 0 0 1-3 3H5m0 0 2.4-2.4M5 13l2.4 2.4" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/></svg>`,
    },
    shuffle: {
      label: "随机播放",
      svg: `<svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><path d="M3 6h2.8c1.5 0 2.6.9 3.6 2.5l1.2 2c1 1.6 2.1 2.5 3.6 2.5H17m0 0-2.4-2.4M17 13l-2.4 2.4M3 14h2.8c1 0 1.9-.4 2.6-1.2M17 6h-2.8c-1 0-1.9.4-2.6 1.2M17 6l-2.4-2.4M17 6l-2.4 2.4" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/></svg>`,
    },
    single: {
      label: "单曲循环",
      svg: `<svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><path d="M4 7h10a3 3 0 0 1 3 3v0a3 3 0 0 1-3 3H5m0 0 2.4-2.4M5 13l2.4 2.4" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/><text x="9.5" y="11.5" font-size="6.5" fill="currentColor" text-anchor="middle" font-weight="700">1</text></svg>`,
    },
    order_once: {
      label: "播完停止",
      svg: `<svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><path d="M3.5 10h10.2m0 0-2.7-2.7M13.7 10 11 12.7M16.2 6.2v7.6" stroke="currentColor" stroke-width="1.55" stroke-linecap="round" stroke-linejoin="round"/></svg>`,
    },
  };

  function normalizePlayMode(mode) {
    if (mode === "sequence" || mode === "list_loop") return "list_loop";
    if (mode === "shuffle" || mode === "single" || mode === "order_once") return mode;
    return "list_loop";
  }

  function normalizePlaylistDefaultPlayMode(mode) {
    if (!mode || typeof mode !== "string") return "";
    const trimmed = mode.trim();
    if (!trimmed) return "";
    if (trimmed === "sequence") return "list_loop";
    return PLAY_MODE_ORDER.includes(trimmed) ? trimmed : "";
  }

  function nextPlayMode(currentMode) {
    const norm = normalizePlayMode(currentMode);
    const idx = PLAY_MODE_ORDER.indexOf(norm);
    return PLAY_MODE_ORDER[(idx + 1) % PLAY_MODE_ORDER.length];
  }

  function fisherYatesShuffle(items, rng = Math.random) {
    const arr = Array.isArray(items) ? items.slice() : [];
    for (let i = arr.length - 1; i > 0; i--) {
      const j = Math.floor(rng() * (i + 1));
      const tmp = arr[i];
      arr[i] = arr[j];
      arr[j] = tmp;
    }
    return arr;
  }

  function buildShuffledQueue(originalQueue, currentTrackId, rng = Math.random) {
    const base = Array.isArray(originalQueue) ? originalQueue.slice() : [];
    if (base.length <= 1) {
      return { queue: base, currentIndex: base.length === 1 ? 0 : -1 };
    }
    const curIdx = currentTrackId ? base.findIndex((t) => t && t.id === currentTrackId) : -1;
    if (curIdx >= 0) {
      const currentTrack = base[curIdx];
      const rest = base.filter((_, i) => i !== curIdx);
      return {
        queue: [currentTrack, ...fisherYatesShuffle(rest, rng)],
        currentIndex: 0,
      };
    }
    return {
      queue: fisherYatesShuffle(base, rng),
      currentIndex: -1,
    };
  }

  function reshuffleNextRound(originalQueue, lastTrackId, rng = Math.random) {
    const base = Array.isArray(originalQueue) ? originalQueue.slice() : [];
    if (base.length <= 1) return base;
    const shuffled = fisherYatesShuffle(base, rng);
    if (lastTrackId && shuffled[0]?.id === lastTrackId) {
      const swapIdx = 1 + Math.floor(rng() * (shuffled.length - 1));
      const tmp = shuffled[0];
      shuffled[0] = shuffled[swapIdx];
      shuffled[swapIdx] = tmp;
    }
    return shuffled;
  }

  function reconcileQueueForModeChange({ originalQueue, queue, currentTrackId, prevMode, nextMode, rng = Math.random }) {
    const prev = normalizePlayMode(prevMode);
    const next = normalizePlayMode(nextMode);
    const orig = Array.isArray(originalQueue) && originalQueue.length
      ? originalQueue.slice()
      : (Array.isArray(queue) ? queue.slice() : []);
    if (!orig.length) {
      return { originalQueue: [], queue: [], currentIndex: -1 };
    }
    if (prev !== "shuffle" && next === "shuffle") {
      const built = buildShuffledQueue(orig, currentTrackId, rng);
      return { originalQueue: orig, queue: built.queue, currentIndex: built.currentIndex };
    }
    if (prev === "shuffle" && next !== "shuffle") {
      const restored = orig.slice();
      const idx = currentTrackId ? restored.findIndex((t) => t && t.id === currentTrackId) : -1;
      return { originalQueue: orig, queue: restored, currentIndex: idx };
    }
    const active = Array.isArray(queue) && queue.length ? queue.slice() : orig.slice();
    const idx = currentTrackId ? active.findIndex((t) => t && t.id === currentTrackId) : -1;
    return { originalQueue: orig, queue: active, currentIndex: idx };
  }

  function computeNextQueueStep({ originalQueue, queue, currentIndex, currentTrackId, mode, manual = false, isAutoSkip = false, rng = Math.random }) {
    const active = Array.isArray(queue) ? queue : [];
    if (!active.length) return { action: "none" };
    const norm = normalizePlayMode(mode);
    if (!manual && !isAutoSkip && norm === "single") {
      return { action: "replay", nextIndex: currentIndex };
    }
    const nextIdx = currentIndex + 1;
    if (norm === "order_once") {
      if (nextIdx >= active.length) {
        return { action: manual ? "at_end_manual" : "stop_end", nextIndex: currentIndex };
      }
      return { action: "play", nextIndex: nextIdx };
    }
    if (norm === "shuffle") {
      if (nextIdx < active.length) {
        return { action: "play", nextIndex: nextIdx };
      }
      const pool = Array.isArray(originalQueue) && originalQueue.length ? originalQueue : active;
      const lastId = currentTrackId || active[active.length - 1]?.id || null;
      const reshuffled = reshuffleNextRound(pool, lastId, rng);
      return { action: "play", nextIndex: 0, nextQueue: reshuffled };
    }
    // list_loop (and manual/auto-skip while in single mode)
    return { action: "play", nextIndex: nextIdx >= active.length ? 0 : Math.max(0, nextIdx) };
  }

  function computePrevQueueStep({ queue, currentIndex, mode, elapsedInTrack = 0 }) {
    const active = Array.isArray(queue) ? queue : [];
    if (!active.length) return { action: "none" };
    if (elapsedInTrack > 3) {
      return { action: "restart", prevIndex: currentIndex };
    }
    if (currentIndex > 0) {
      return { action: "play", prevIndex: currentIndex - 1 };
    }
    const norm = normalizePlayMode(mode);
    if (norm === "order_once") {
      return { action: "restart", prevIndex: 0 };
    }
    return { action: "play", prevIndex: active.length - 1 };
  }

  function itemIdOf(item) {
    return typeof item === "string" ? item : item?.id;
  }

  /**
   * Reorders an array by dropping the dragged IDs before/after the target item.
   * Items keep their relative order; returns a new array (original array untouched).
   */
  function reorderItemsByDrop(items, draggedIds, targetId, placeAfter) {
    const list = Array.isArray(items) ? items : [];
    const dragSet = new Set(Array.isArray(draggedIds) ? draggedIds : [draggedIds]);
    const dragged = list.filter((item) => dragSet.has(itemIdOf(item)));
    if (!dragged.length) return list.slice();
    const remaining = list.filter((item) => !dragSet.has(itemIdOf(item)));
    const targetIdx = remaining.findIndex((item) => itemIdOf(item) === targetId);
    if (targetIdx < 0) return list.slice();
    const insertIdx = targetIdx + (placeAfter ? 1 : 0);
    return [...remaining.slice(0, insertIdx), ...dragged, ...remaining.slice(insertIdx)];
  }

  /**
   * Reorders an array by moving the item at `fromIndex` before/after `targetIndex`.
   * Safe with duplicate track IDs and updates `currentIndex` accurately.
   */
  function reorderQueueByIndex(items, fromIndex, targetIndex, placeAfter, currentIndex = -1) {
    const list = Array.isArray(items) ? items.slice() : [];
    if (
      !Number.isInteger(fromIndex) || !Number.isInteger(targetIndex) ||
      fromIndex < 0 || fromIndex >= list.length ||
      targetIndex < 0 || targetIndex >= list.length ||
      fromIndex === targetIndex
    ) {
      return { items: list, currentIndex };
    }
    const [moved] = list.splice(fromIndex, 1);
    const adjTarget = fromIndex < targetIndex ? targetIndex - 1 : targetIndex;
    const insertAt = Math.max(0, Math.min(list.length, adjTarget + (placeAfter ? 1 : 0)));
    list.splice(insertAt, 0, moved);
    let nextCurrent = currentIndex;
    if (Number.isInteger(currentIndex) && currentIndex >= 0 && currentIndex < items.length) {
      if (currentIndex === fromIndex) {
        nextCurrent = insertAt;
      } else {
        let shifted = currentIndex;
        if (fromIndex < shifted) shifted -= 1;
        if (insertAt <= shifted) shifted += 1;
        nextCurrent = shifted;
      }
    }
    return { items: list, currentIndex: nextCurrent };
  }

  /**
   * Applies a drag-reorder to the active queue while preserving `originalQueue` in shuffle mode.
   */
  function applyQueueDragReorder({ originalQueue, queue, currentIndex, mode, fromIndex, targetIndex, placeAfter }) {
    const orig = Array.isArray(originalQueue) ? originalQueue.slice() : [];
    const reordered = reorderQueueByIndex(queue, fromIndex, targetIndex, placeAfter, currentIndex);
    const norm = normalizePlayMode(mode);
    return {
      queue: reordered.items,
      originalQueue: norm === "shuffle" ? orig : reordered.items.slice(),
      currentIndex: reordered.currentIndex,
    };
  }

  function getTrackClipRange(track, rawDuration) {
    const rawDur = isFinite(rawDuration) && rawDuration > 0
      ? rawDuration
      : Number(track?.duration || 0);
    const start = Math.max(0, Number(track?.trimStart || 0));
    const rawEnd = Number(track?.trimEnd || 0);
    const hasValidEnd = rawEnd > start + 1 && (!rawDur || rawEnd <= rawDur + 0.5);
    const end = hasValidEnd
      ? (rawDur > 0 ? Math.min(rawEnd, rawDur) : rawEnd)
      : rawDur;
    const hasTrim = start > 0 || (hasValidEnd && rawDur > 0 && end < rawDur - 0.5);
    const isChapterClip = !!(track?.isChapter && hasTrim && end > start + 1);
    return {
      rawDur,
      start: rawDur > 0 ? Math.min(start, Math.max(0, rawDur - 0.5)) : start,
      end,
      hasValidEnd,
      hasTrim,
      isChapterClip,
      clipDuration: Math.max(0, end - start),
    };
  }

  function clampSeekToClipRange(targetSec, track, rawDuration, editingTrim = false) {
    const range = getTrackClipRange(track, rawDuration);
    const val = Number(targetSec) || 0;
    if (!range.rawDur) return Math.max(0, val);
    if (range.hasTrim && !editingTrim) {
      const maxSec = Math.max(range.start, range.end - 0.1);
      return Math.min(maxSec, Math.max(range.start, val));
    }
    return Math.min(range.rawDur, Math.max(0, val));
  }

  function sortTracksForView(tracks, order = "default") {
    const list = Array.isArray(tracks) ? tracks.slice() : [];
    if (order === "added") {
      return list.sort((a, b) => (Number(b.addedAt) || 0) - (Number(a.addedAt) || 0));
    }
    if (order === "played") {
      return list.sort((a, b) => (Number(b.playCount) || 0) - (Number(a.playCount) || 0));
    }
    if (order === "title") {
      return list.sort((a, b) => String(a.title || "").localeCompare(String(b.title || ""), "zh-Hans-CN", { sensitivity: "base" }));
    }
    if (order === "duration") {
      return list.sort((a, b) => (Number(b.duration) || 0) - (Number(a.duration) || 0));
    }
    return list;
  }

  // ===== BILIWAVE_QUEUE_ENGINE_END =====

  // ===================== Batch C4: Library Collection Engine (pure, offline-testable) =====================
  // The block below is intentionally DOM-free and side-effect-free so that
  // `tests/web/test_library_collections.mjs` can extract and evaluate it in Node.
  // ===== BILIWAVE_COLLECTION_ENGINE_START =====
  const COLLECTION_PROGRESS_KEY = "biliwave_collection_progress_v1";
  const COLLECTION_PROGRESS_INTERVAL_MS = 5000;
  const COLLECTION_PROGRESS_TAIL_SEC = 5;
  const LONG_AUDIO_RESUME_SEC = 600;
  const COLLECTION_MIN_GROUP_SIZE = 2;
  const COLLECTION_TITLE_MIN_PREFIX = 4;
  const COLLECTION_PART_SEARCH_MIN = 15;

  /** 合集归组键：显式 collectionId → 拆章 chapter:<bvid> → 多 P bvid:<bvid>；不归组返回 ""。 */
  function collectionGroupKey(track) {
    if (!track || typeof track !== "object") return "";
    const collectionId = String(track.collectionId || "").trim();
    if (collectionId) return `col:${collectionId}`;
    const bvid = String(track.bvid || "").trim();
    if (!bvid) return "";
    if (track.isChapter === true) return `chapter:${bvid}`;
    if (track.source === "bilibili") return `bvid:${bvid}`;
    return "";
  }

  function isChapterGroupKey(groupKey) {
    return String(groupKey || "").startsWith("chapter:");
  }

  /** 组内排序值：拆章按 (trimStart, page, addedAt)，多 P 按 (page, addedAt, trimStart)。 */
  function collectionMemberSortValue(track, groupKey) {
    const page = Number(track?.page) || 0;
    const addedAt = Number(track?.addedAt) || 0;
    const trimStart = Number(track?.trimStart) || 0;
    return isChapterGroupKey(groupKey) ? [trimStart, page, addedAt] : [page, addedAt, trimStart];
  }

  function sortCollectionMembers(members, groupKey, reverse = false) {
    const list = (Array.isArray(members) ? members : []).filter(Boolean).slice();
    list.sort((a, b) => {
      const av = collectionMemberSortValue(a, groupKey);
      const bv = collectionMemberSortValue(b, groupKey);
      for (let i = 0; i < av.length; i += 1) {
        if (av[i] !== bv[i]) return av[i] - bv[i];
      }
      return String(a.id || "").localeCompare(String(b.id || ""));
    });
    return reverse ? list.reverse() : list;
  }

  /** 去掉标题开头的 `P12` / `第12集` 等分集噪声，用于合集标题兜底。 */
  function stripCollectionTitleNoise(raw) {
    return String(raw || "")
      .replace(/^\s*[Pp]\s*\d{1,4}\s*[·:：\-—_|｜.．、]?\s*/, "")
      .replace(/^\s*第\s*\d{1,4}\s*[集期章话节]\s*[·:：\-—_|｜.．、]?\s*/, "")
      .trim();
  }

  function longestCommonPrefix(strings) {
    const list = (Array.isArray(strings) ? strings : []).map((s) => String(s || "").trim()).filter(Boolean);
    if (!list.length) return "";
    let prefix = list[0];
    for (let i = 1; i < list.length; i += 1) {
      let j = 0;
      while (j < prefix.length && j < list[i].length && prefix[j] === list[i][j]) j += 1;
      prefix = prefix.slice(0, j);
      if (!prefix) return "";
    }
    return prefix;
  }

  function cleanCollectionTitleCandidate(raw) {
    return String(raw || "").replace(/[\s·:：\-—_|｜/、,，.。~～]+$/u, "").trim();
  }

  /** 公共前缀若停在「第 / 集 / P」等分集标记上，则回退到上一个分隔边界。 */
  function trimCollectionPrefixTail(prefix) {
    const text = cleanCollectionTitleCandidate(prefix);
    if (!text) return "";
    const tailNoise = /[第集期章话节Pp]\s*$/u;
    if (!tailNoise.test(text)) return text;
    return cleanCollectionTitleCandidate(
      text.replace(/[\s·:：\-—_|｜/、,，.。~～]*[第集期章话节Pp]\s*$/u, ""),
    );
  }

  /** 合集标题：collectionTitle → 首个非空 album → 最长公共前缀（≥4）→ P1 清洗标题 → bvid。 */
  function deriveCollectionTitle(members) {
    const list = (Array.isArray(members) ? members : []).filter(Boolean);
    if (!list.length) return "";
    for (const member of list) {
      const explicit = String(member.collectionTitle || "").trim();
      if (explicit) return explicit;
    }
    for (const member of list) {
      const album = String(member.album || "").trim();
      if (album) return album;
    }
    const prefix = trimCollectionPrefixTail(longestCommonPrefix(list.map((m) => m.title)));
    if (prefix.length >= COLLECTION_TITLE_MIN_PREFIX) return prefix;
    const ordered = sortCollectionMembers(list, collectionGroupKey(list[0]));
    const head = ordered[0] || list[0];
    const cleaned = stripCollectionTitleNoise(head.title);
    if (cleaned) return cleaned;
    return String(head.bvid || "").trim();
  }

  /** 合集外层聚合值：added=max、played=sum、duration=sum、封面/作者取 page 最小成员。 */
  function collectionAggregate(members, title) {
    const list = (Array.isArray(members) ? members : []).filter(Boolean);
    let addedAt = 0;
    let playCount = 0;
    let duration = 0;
    list.forEach((m) => {
      addedAt = Math.max(addedAt, Number(m.addedAt) || 0);
      playCount += Number(m.playCount) || 0;
      duration += Number(m.duration) || 0;
    });
    const ordered = sortCollectionMembers(list, collectionGroupKey(list[0]));
    const head = ordered[0] || list[0] || {};
    const firstWith = (field) => {
      if (head[field]) return head[field];
      const hit = list.find((m) => m[field]);
      return hit ? hit[field] : "";
    };
    return {
      addedAt,
      playCount,
      duration,
      title: String(title || ""),
      cover: firstWith("cover"),
      coverProxy: firstWith("coverProxy"),
      artist: firstWith("artist"),
    };
  }

  function trackMatchesLibrarySearch(track, query) {
    const q = String(query || "").trim().toLowerCase();
    if (!q) return true;
    if (!track) return false;
    return (
      String(track.title || "").toLowerCase().includes(q) ||
      String(track.artist || "").toLowerCase().includes(q) ||
      String(track.album || "").toLowerCase().includes(q) ||
      String(track.collectionTitle || "").toLowerCase().includes(q) ||
      String(track.bvid || "").toLowerCase().includes(q)
    );
  }

  function collectionMatchesLibrarySearch(unit, query) {
    const q = String(query || "").trim().toLowerCase();
    if (!q) return true;
    if (!unit) return false;
    return [unit.title, unit.artist, unit.bvid, unit.album, unit.collectionTitle]
      .some((field) => String(field || "").toLowerCase().includes(q));
  }

  function isCollectionLibraryView(view) {
    return view === "all" || view === "favorites" || view === "cached";
  }

  function collectionViewPredicate(view) {
    if (view === "favorites") return (t) => !!t.favorite;
    if (view === "cached") return (t) => !!t.cached;
    return () => true;
  }

  function formatClock(sec) {
    const total = Math.max(0, Math.floor(Number(sec) || 0));
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    if (h > 0) return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
    return `${m}:${String(s).padStart(2, "0")}`;
  }

  function formatCollectionDuration(sec) {
    const total = Math.max(0, Math.floor(Number(sec) || 0));
    if (total < 60) return `${total} 秒`;
    if (total < 3600) return `${Math.round(total / 60)} 分钟`;
    const h = Math.floor(total / 3600);
    const m = Math.round((total % 3600) / 60);
    return m > 0 ? `${h} 小时 ${m} 分` : `${h} 小时`;
  }

  function formatCollectionPartLabel(page) {
    const n = Number(page) || 0;
    return n > 0 ? `P${String(n).padStart(2, "0")}` : "P--";
  }

  function formatCollectionResumeLine(resume) {
    if (!resume || !resume.hasProgress) return "";
    if (resume.finished) return "已播完";
    const page = Number(resume.lastPage) || 0;
    const time = formatClock(resume.positionSec);
    return page > 0 ? `上次听到 P${page} · ${time}` : `上次听到 ${time}`;
  }

  function normalizeCollectionProgressEntry(raw) {
    if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
    const lastTrackId = String(raw.lastTrackId || "").trim();
    if (!lastTrackId) return null;
    return {
      lastTrackId,
      lastPage: Math.max(0, Number(raw.lastPage) || 0),
      lastPositionSec: Math.max(0, Number(raw.lastPositionSec) || 0),
      lastDurationSec: Math.max(0, Number(raw.lastDurationSec) || 0),
      updatedAt: Math.max(0, Number(raw.updatedAt) || 0),
    };
  }

  function parseCollectionProgress(raw) {
    if (!raw) return {};
    let parsed = raw;
    if (typeof raw === "string") {
      try {
        parsed = JSON.parse(raw);
      } catch (_) {
        return {};
      }
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return {};
    const out = {};
    Object.keys(parsed).forEach((key) => {
      const entry = normalizeCollectionProgressEntry(parsed[key]);
      if (entry) out[key] = entry;
    });
    return out;
  }

  function serializeCollectionProgress(map) {
    const out = {};
    const source = map && typeof map === "object" ? map : {};
    Object.keys(source).forEach((key) => {
      const entry = normalizeCollectionProgressEntry(source[key]);
      if (entry) out[key] = entry;
    });
    return JSON.stringify(out);
  }

  /** 由持久化进度与当前成员列表派生续播状态（已播完则回到 P1 重播）。 */
  function getCollectionResumeState(progress, groupKey, members) {
    const list = (Array.isArray(members) ? members : []).filter(Boolean);
    const entry = normalizeCollectionProgressEntry((progress || {})[groupKey]);
    if (!entry) {
      return {
        entry: null,
        lastTrackId: "",
        lastPage: 0,
        positionSec: 0,
        resumeIndex: 0,
        finished: false,
        hasProgress: false,
      };
    }
    let idx = list.findIndex((t) => t && t.id === entry.lastTrackId);
    if (idx < 0 && entry.lastPage > 0) {
      idx = list.findIndex((t) => t && Number(t.page) === entry.lastPage);
    }
    const finished = entry.lastDurationSec > 0 && entry.lastPositionSec >= entry.lastDurationSec - 0.5;
    return {
      entry,
      lastTrackId: idx >= 0 ? list[idx].id : entry.lastTrackId,
      lastPage: idx >= 0 ? Number(list[idx].page) || entry.lastPage : entry.lastPage,
      positionSec: finished ? 0 : entry.lastPositionSec,
      resumeIndex: finished ? 0 : (idx >= 0 ? idx : 0),
      finished,
      hasProgress: true,
    };
  }

  function buildCollectionProgressEntry({ track, currentTime, duration, updatedAt } = {}) {
    if (!track || !track.id) return null;
    const dur = Math.max(0, Number(duration) || Number(track.duration) || 0);
    const rawPos = Math.max(0, Number(currentTime) || 0);
    const pos = dur > 0 ? Math.min(rawPos, dur) : rawPos;
    return {
      lastTrackId: String(track.id),
      lastPage: Number(track.page) || 0,
      lastPositionSec: Math.round(pos * 10) / 10,
      lastDurationSec: Math.round(dur * 10) / 10,
      updatedAt: Number(updatedAt) || 0,
    };
  }

  /** 合集内任意分 P，或时长 ≥ 600s 的长音频才记录断点。 */
  function shouldTrackCollectionProgress(track, groupKey) {
    if (!track || track.isPreview) return false;
    if (groupKey) return true;
    return (Number(track.duration) || 0) >= LONG_AUDIO_RESUME_SEC;
  }

  function isCollectionTailReached(positionSec, durationSec) {
    const dur = Number(durationSec) || 0;
    if (dur <= 0) return false;
    return (Number(positionSec) || 0) >= dur - COLLECTION_PROGRESS_TAIL_SEC;
  }

  function shouldSaveCollectionProgress(lastSavedAt, now, intervalMs = COLLECTION_PROGRESS_INTERVAL_MS) {
    return (Number(now) || 0) - (Number(lastSavedAt) || 0) >= intervalMs;
  }

  /** 播到集尾：自动推进到下一 P 的 0 秒；已是最后一 P 则把断点定格在结尾（已播完）。 */
  function advanceCollectionProgressAtEnd(entry, members, updatedAt) {
    const list = (Array.isArray(members) ? members : []).filter(Boolean);
    const current = normalizeCollectionProgressEntry(entry);
    if (!current) return null;
    const idx = list.findIndex((t) => t && t.id === current.lastTrackId);
    const next = idx >= 0 ? list[idx + 1] : null;
    const stamp = Number(updatedAt) || current.updatedAt;
    if (next) {
      return {
        lastTrackId: String(next.id),
        lastPage: Number(next.page) || 0,
        lastPositionSec: 0,
        lastDurationSec: Math.max(0, Number(next.duration) || 0),
        updatedAt: stamp,
      };
    }
    return {
      lastTrackId: current.lastTrackId,
      lastPage: current.lastPage,
      lastPositionSec: current.lastDurationSec || current.lastPositionSec,
      lastDurationSec: current.lastDurationSec,
      updatedAt: stamp,
    };
  }

  /** 合集行三态：none / partial / all。 */
  function computeCollectionSelectionState(selectedIds, memberIds) {
    const selected = selectedIds instanceof Set ? selectedIds : new Set(selectedIds || []);
    const ids = (Array.isArray(memberIds) ? memberIds : []).filter(Boolean);
    if (!ids.length) return "none";
    let hit = 0;
    ids.forEach((id) => {
      if (selected.has(id)) hit += 1;
    });
    if (hit === 0) return "none";
    if (hit === ids.length) return "all";
    return "partial";
  }

  function collectionUnitDedupeKey(unit) {
    if (!unit) return "";
    if (unit.type === "collection") return unit.groupKey || `collection:${unit.title || ""}`;
    const track = unit.track || {};
    return collectionGroupKey(track) || `id:${track.id || ""}`;
  }

  /** 「最近加入」书架：按分组后的单元取前 N 项，天然消除同封面霸屏。 */
  function buildFeaturedShelfEntries(units, limit = 4) {
    const list = (Array.isArray(units) ? units : []).filter(Boolean);
    const max = Math.max(1, Number(limit) || 4);
    const seen = new Set();
    const out = [];
    for (const unit of list) {
      const key = collectionUnitDedupeKey(unit);
      if (key && seen.has(key)) continue;
      if (key) seen.add(key);
      out.push(unit);
      if (out.length >= max) break;
    }
    return out;
  }

  function makeSingleTrackUnit(track, position, extra = {}) {
    return {
      type: "track",
      track,
      position: Number.isFinite(position) ? position : Number.MAX_SAFE_INTEGER,
      groupKey: collectionGroupKey(track),
      albumHint: extra.albumHint || "",
      degradeGroupKey: extra.degradeGroupKey || "",
      aggregate: {
        addedAt: Number(track?.addedAt) || 0,
        playCount: Number(track?.playCount) || 0,
        duration: Number(track?.duration) || 0,
        title: String(track?.title || ""),
      },
    };
  }

  function sortLibraryUnits(units, order) {
    const list = (Array.isArray(units) ? units : []).slice();
    const byPosition = (a, b) => (a.position - b.position) ||
      String(a.groupKey || a.track?.id || "").localeCompare(String(b.groupKey || b.track?.id || ""));
    if (order === "added") {
      return list.sort((a, b) => (b.aggregate.addedAt - a.aggregate.addedAt) || byPosition(a, b));
    }
    if (order === "played") {
      return list.sort((a, b) => (b.aggregate.playCount - a.aggregate.playCount) || byPosition(a, b));
    }
    if (order === "title") {
      return list.sort((a, b) => String(a.aggregate.title || "")
        .localeCompare(String(b.aggregate.title || ""), "zh-Hans-CN", { sensitivity: "base" }) || byPosition(a, b));
    }
    if (order === "duration") {
      return list.sort((a, b) => (b.aggregate.duration - a.aggregate.duration) || byPosition(a, b));
    }
    return list.sort(byPosition);
  }

  /**
   * 曲库智能合集分组。
   *
   * @param {Array} allTracks 全库曲目（用于 ≥2 成组门槛与「共 N 集」）。
   * @param {Array} visibleTracks 当前视图（含搜索）命中的曲目。
   * @param {Object} options `{ view, order, search, reverseKeys, collectionOnly, progress }`
   * @returns {Array} 展示单元数组：`{ type: "track" }` 或 `{ type: "collection" }`。
   */
  function groupTracksForLibrary(allTracks, visibleTracks, options = {}) {
    const opts = options && typeof options === "object" ? options : {};
    const view = String(opts.view || "all");
    const order = String(opts.order || "default");
    const search = String(opts.search || "").trim().toLowerCase();
    const collectionOnly = !!opts.collectionOnly;
    const reverseKeys = opts.reverseKeys instanceof Set ? opts.reverseKeys : new Set(opts.reverseKeys || []);
    const showAllKeys = opts.showAllKeys instanceof Set ? opts.showAllKeys : new Set(opts.showAllKeys || []);
    const progress = opts.progress && typeof opts.progress === "object" ? opts.progress : {};

    const all = (Array.isArray(allTracks) ? allTracks : []).filter(Boolean);
    const visible = (Array.isArray(visibleTracks) ? visibleTracks : []).filter(Boolean);

    if (!isCollectionLibraryView(view)) {
      if (collectionOnly) return [];
      return visible.map((track, idx) => makeSingleTrackUnit(track, idx));
    }

    const visibleIndex = new Map();
    visible.forEach((track, idx) => {
      if (track && track.id && !visibleIndex.has(track.id)) visibleIndex.set(track.id, idx);
    });
    const allIndex = new Map();
    all.forEach((track, idx) => {
      if (track && track.id && !allIndex.has(track.id)) allIndex.set(track.id, idx);
    });
    const positionOf = (track) => {
      if (!track || !track.id) return Number.MAX_SAFE_INTEGER;
      if (visibleIndex.has(track.id)) return visibleIndex.get(track.id);
      if (allIndex.has(track.id)) return visible.length + allIndex.get(track.id);
      return Number.MAX_SAFE_INTEGER;
    };

    const groups = new Map();
    all.forEach((track) => {
      const key = collectionGroupKey(track);
      if (!key) return;
      if (!groups.has(key)) groups.set(key, []);
      groups.get(key).push(track);
    });

    const viewMatch = collectionViewPredicate(view);
    const units = [];
    const claimed = new Set();

    groups.forEach((members, groupKey) => {
      if (members.length < COLLECTION_MIN_GROUP_SIZE) return;
      const viewMembers = members.filter(viewMatch);
      if (!viewMembers.length) return;

      const ordered = sortCollectionMembers(viewMembers, groupKey, reverseKeys.has(groupKey));
      const title = deriveCollectionTitle(ordered);
      const aggregate = collectionAggregate(ordered, title);
      const head = ordered[0] || {};
      let position = Number.MAX_SAFE_INTEGER;
      ordered.forEach((track) => {
        const idx = positionOf(track);
        if (idx < position) position = idx;
      });

      const unit = {
        type: "collection",
        groupKey,
        title,
        artist: aggregate.artist,
        cover: aggregate.cover,
        coverProxy: aggregate.coverProxy,
        bvid: String(head.bvid || ""),
        album: String(head.album || ""),
        collectionTitle: String(head.collectionTitle || ""),
        totalCount: members.length,
        viewCount: ordered.length,
        matchedCount: ordered.length,
        members: ordered,
        allMembers: ordered,
        aggregate,
        position,
        reverse: reverseKeys.has(groupKey),
        partial: false,
        searchScope: "none",
        resume: getCollectionResumeState(progress, groupKey, ordered),
      };

      let displayMembers = ordered;
      if (search) {
        if (collectionMatchesLibrarySearch(unit, search)) {
          unit.searchScope = "collection";
        } else {
          const hits = ordered.filter((track) => trackMatchesLibrarySearch(track, search));
          if (!hits.length) return;
          // 命中组内部分分 P 时自动临时展开该合集；用户点「显示全部 N 集」后恢复整集。
          if (showAllKeys.has(groupKey)) {
            unit.searchScope = "collection";
            unit.showAllOverride = true;
          } else {
            displayMembers = hits;
            unit.searchScope = "parts";
            unit.partial = hits.length < ordered.length;
            unit.autoExpand = true;
          }
        }
      }

      // 「我喜欢 / 离线已缓存」筛选视图内仅命中 1 条时退化为普通单曲行（副标附带合集名）。
      // 搜索命中部分分 P 时不下沉：保留合集节点以承载「显示全部 N 集」入口。
      const isFilterView = view === "favorites" || view === "cached";
      if (isFilterView && !search && displayMembers.length < COLLECTION_MIN_GROUP_SIZE) {
        displayMembers.forEach((track) => {
          if (!track || !track.id || claimed.has(track.id)) return;
          claimed.add(track.id);
          units.push(makeSingleTrackUnit(track, positionOf(track), {
            albumHint: title,
            degradeGroupKey: groupKey,
          }));
        });
        return;
      }

      unit.members = displayMembers;
      unit.matchedCount = displayMembers.length;
      unit.resume = getCollectionResumeState(progress, groupKey, displayMembers);
      displayMembers.forEach((track) => {
        if (track && track.id) claimed.add(track.id);
      });
      units.push(unit);
    });

    visible.forEach((track, idx) => {
      if (!track || !track.id || claimed.has(track.id)) return;
      units.push(makeSingleTrackUnit(track, idx));
    });

    const filtered = collectionOnly ? units.filter((unit) => unit.type === "collection") : units;
    return sortLibraryUnits(filtered, order);
  }

  // ===== BILIWAVE_COLLECTION_ENGINE_END =====

  // ===================== Queue Cold-Start Snapshot Engine (BW-035) =====================
  // ===== BILIWAVE_QUEUE_SNAPSHOT_ENGINE_START =====
  const QUEUE_SNAPSHOT_KEY = "biliwave_queue_snapshot_v1";
  const QUEUE_SNAPSHOT_THROTTLE_MS = 1200;

  function buildQueueSnapshotPayload({ queue, originalQueue, currentTrackId, positionSec, queueSource, savedAt } = {}) {
    return {
      queueIds: (Array.isArray(queue) ? queue : []).map((t) => (t && t.id) || "").filter(Boolean),
      originalIds: (Array.isArray(originalQueue) ? originalQueue : []).map((t) => (t && t.id) || "").filter(Boolean),
      currentTrackId: currentTrackId || null,
      positionSec: Number.isFinite(Number(positionSec)) ? Math.max(0, Number(positionSec)) : 0,
      queueSource: queueSource || null,
      savedAt: Number.isFinite(Number(savedAt)) ? Number(savedAt) : Date.now(),
    };
  }

  function parseQueueSnapshot(raw) {
    try {
      const obj = typeof raw === "string" ? JSON.parse(raw) : raw;
      if (!obj || typeof obj !== "object" || Array.isArray(obj)) return null;
      const queueIds = Array.isArray(obj.queueIds)
        ? obj.queueIds.filter((id) => typeof id === "string" && id)
        : [];
      if (!queueIds.length) return null;
      const originalIds = Array.isArray(obj.originalIds)
        ? obj.originalIds.filter((id) => typeof id === "string" && id)
        : [];
      return {
        queueIds,
        originalIds,
        currentTrackId: typeof obj.currentTrackId === "string" ? obj.currentTrackId : null,
        positionSec: Number.isFinite(Number(obj.positionSec)) ? Math.max(0, Number(obj.positionSec)) : 0,
        queueSource: obj.queueSource && typeof obj.queueSource === "object" ? obj.queueSource : null,
        savedAt: Number.isFinite(Number(obj.savedAt)) ? Number(obj.savedAt) : 0,
      };
    } catch (_) {
      return null;
    }
  }

  function resolveQueueSnapshotData(snapshot, tracks) {
    if (!snapshot) return null;
    const list = Array.isArray(tracks) ? tracks : [];
    const byId = new Map(list.map((t) => [t && t.id, t]));
    const queue = (snapshot.queueIds || []).map((id) => byId.get(id)).filter(Boolean);
    if (!queue.length) return null;
    const originalQueue = (snapshot.originalIds || []).map((id) => byId.get(id)).filter(Boolean);
    let currentIndex = queue.findIndex((t) => t.id === snapshot.currentTrackId);
    if (currentIndex < 0) currentIndex = 0;
    return {
      queue,
      originalQueue: originalQueue.length ? originalQueue : queue.slice(),
      currentIndex,
      currentTrackId: queue[currentIndex].id,
      positionSec: Math.max(0, Number(snapshot.positionSec) || 0),
      queueSource: snapshot.queueSource || null,
      savedAt: Number(snapshot.savedAt) || 0,
    };
  }
  // ===== BILIWAVE_QUEUE_SNAPSHOT_ENGINE_END =====

  function buildPreviewTrackId(bvid, cid = 0) {
    return `preview_${bvid || ""}_${Number(cid) || 0}`;
  }

  window.__BILIWAVE_QUEUE_ENGINE__ = Object.freeze({
    PLAY_MODE_ORDER,
    PLAY_MODE_META,
    normalizePlayMode,
    normalizePlaylistDefaultPlayMode,
    nextPlayMode,
    fisherYatesShuffle,
    buildShuffledQueue,
    reshuffleNextRound,
    reconcileQueueForModeChange,
    computeNextQueueStep,
    computePrevQueueStep,
    reorderItemsByDrop,
    reorderQueueByIndex,
    applyQueueDragReorder,
    getTrackClipRange,
    clampSeekToClipRange,
    sortTracksForView,
    buildPreviewTrackId,
    // Batch C4 library collection engine (pure functions, offline-testable)
    COLLECTION_PROGRESS_KEY,
    COLLECTION_PROGRESS_INTERVAL_MS,
    COLLECTION_PROGRESS_TAIL_SEC,
    LONG_AUDIO_RESUME_SEC,
    COLLECTION_MIN_GROUP_SIZE,
    COLLECTION_PART_SEARCH_MIN,
    collectionGroupKey,
    sortCollectionMembers,
    deriveCollectionTitle,
    collectionAggregate,
    trackMatchesLibrarySearch,
    collectionMatchesLibrarySearch,
    isCollectionLibraryView,
    formatClock,
    formatCollectionDuration,
    formatCollectionPartLabel,
    formatCollectionResumeLine,
    parseCollectionProgress,
    serializeCollectionProgress,
    normalizeCollectionProgressEntry,
    getCollectionResumeState,
    buildCollectionProgressEntry,
    shouldTrackCollectionProgress,
    isCollectionTailReached,
    shouldSaveCollectionProgress,
    advanceCollectionProgressAtEnd,
    computeCollectionSelectionState,
    buildFeaturedShelfEntries,
    groupTracksForLibrary,
  });

  // Monotonic playback token & error recovery state (W-01 / W-05 / W-06)
  let playToken = 0;
  let creditedPlayToken = -1;
  let recSeq = 0;
  let searchSeq = 0;
  let favSeq = 0;
  let consecutivePlayErrors = 0;
  const MAX_CONSECUTIVE_PLAY_ERRORS = 3;
  let retriedPlayToken = -1;
  let handledErrorToken = -1;
  let retryPendingToken = -1;
  let retryTimer = null;
  let autoSkipTimer = null;
  let trimAdvancingToken = -1;
  let pendingAudioMetaHandler = null;
  let pendingMvMetaHandler = null;
  let mvFallbackStage = 0; // 0 = preferred/auto, 1 = qn 80, 2 = qn 64

  // Lyrics manual scroll cooldown state (W-07)
  let lyricManualScrollUntil = 0;
  let lyricCooldownTimer = null;

  // Optional Web Audio Graph (Visualizer & Volume Normalization — true bypass when both off)
  let audioCtx = null;
  let analyser = null;
  let mediaSource = null;
  let normComp = null;
  let normGain = null;
  let freqData = null;
  let webAudioRouting = "none"; // none | bypass | processed
  let webAudioFailed = false;
  let smoothBars = new Float32Array(44);
  let rafId = null;

  function setAudioMetadataOnce(handler) {
    if (pendingAudioMetaHandler) {
      audio.removeEventListener("loadedmetadata", pendingAudioMetaHandler);
      pendingAudioMetaHandler = null;
    }
    if (!handler) return;
    const wrapped = () => {
      audio.removeEventListener("loadedmetadata", wrapped);
      if (pendingAudioMetaHandler === wrapped) pendingAudioMetaHandler = null;
      handler();
    };
    pendingAudioMetaHandler = wrapped;
    audio.addEventListener("loadedmetadata", wrapped);
  }

  function setMvMetadataOnce(handler) {
    if (pendingMvMetaHandler) {
      mvVideo.removeEventListener("loadedmetadata", pendingMvMetaHandler);
      pendingMvMetaHandler = null;
    }
    if (!handler) return;
    const wrapped = () => {
      mvVideo.removeEventListener("loadedmetadata", wrapped);
      if (pendingMvMetaHandler === wrapped) pendingMvMetaHandler = null;
      handler();
    };
    pendingMvMetaHandler = wrapped;
    mvVideo.addEventListener("loadedmetadata", wrapped);
  }

  function clearAutoSkipTimer() {
    if (autoSkipTimer) {
      clearTimeout(autoSkipTimer);
      autoSkipTimer = null;
    }
  }

  function clearRetryWindow() {
    if (retryTimer) {
      clearTimeout(retryTimer);
      retryTimer = null;
    }
    retryPendingToken = -1;
  }

  // ===================== Web Audio & On-Demand Visualizer (W-02 / W-09) =====================

  function disconnectWebAudioGraph() {
    try { mediaSource?.disconnect(); } catch (_) {}
    try { normComp?.disconnect(); } catch (_) {}
    try { normGain?.disconnect(); } catch (_) {}
    try { analyser?.disconnect(); } catch (_) {}
  }

  function syncAudioProcessing(userInitiated = false) {
    const mode = state.settings.volumeNorm || "off";
    const needWebAudio = !!state.settings.visualizer || mode !== "off";
    updateLufsUI();
    updateVisualizerScheduling();

    if (!needWebAudio && !audioCtx) return;
    if (webAudioFailed) return;

    if (!audioCtx) {
      try {
        if (audio.crossOrigin !== "anonymous") {
          audio.crossOrigin = "anonymous";
        }
        const AC = window.AudioContext || window.webkitAudioContext;
        if (!AC) {
          webAudioFailed = true;
          return;
        }
        const ctx = new AC();
        const src = ctx.createMediaElementSource(audio);
        const comp = ctx.createDynamicsCompressor();
        const gain = ctx.createGain();
        const ana = ctx.createAnalyser();
        ana.fftSize = 256;
        ana.smoothingTimeConstant = 0.82;
        audioCtx = ctx;
        mediaSource = src;
        normComp = comp;
        normGain = gain;
        analyser = ana;
        freqData = new Uint8Array(ana.frequencyBinCount);
        webAudioRouting = "none";
      } catch (_) {
        // Degrade gracefully without muting `<audio>` if Web Audio attach fails.
        audioCtx = null;
        mediaSource = null;
        normComp = null;
        normGain = null;
        analyser = null;
        freqData = null;
        webAudioRouting = "none";
        webAudioFailed = true;
        if (userInitiated) {
          showToast("音频可视化/均衡初始化失败，已自动保持原盘直通播放");
        }
        return;
      }
    }

    if (audioCtx.state === "suspended") {
      audioCtx.resume().catch(() => {});
    }

    const desiredRouting = needWebAudio ? "processed" : "bypass";
    if (webAudioRouting !== desiredRouting) {
      disconnectWebAudioGraph();
      if (desiredRouting === "bypass") {
        mediaSource.connect(audioCtx.destination);
      } else {
        mediaSource.connect(normComp);
        normComp.connect(normGain);
        normGain.connect(analyser);
        analyser.connect(audioCtx.destination);
      }
      webAudioRouting = desiredRouting;
    }

    if (desiredRouting === "processed") {
      const now = audioCtx.currentTime;
      if (mode === "standard") {
        normComp.threshold.setTargetAtTime(-16, now, 0.04);
        normComp.knee.setTargetAtTime(12, now, 0.04);
        normComp.ratio.setTargetAtTime(4.0, now, 0.04);
        normComp.attack.setTargetAtTime(0.012, now, 0.04);
        normComp.release.setTargetAtTime(0.22, now, 0.04);
        normGain.gain.setTargetAtTime(1.32, now, 0.04);
      } else if (mode === "dynamic") {
        normComp.threshold.setTargetAtTime(-7, now, 0.04);
        normComp.knee.setTargetAtTime(8, now, 0.04);
        normComp.ratio.setTargetAtTime(2.0, now, 0.04);
        normComp.attack.setTargetAtTime(0.025, now, 0.04);
        normComp.release.setTargetAtTime(0.32, now, 0.04);
        normGain.gain.setTargetAtTime(1.08, now, 0.04);
      } else {
        normComp.threshold.setTargetAtTime(0, now, 0.04);
        normComp.ratio.setTargetAtTime(1.0, now, 0.04);
        normGain.gain.setTargetAtTime(1.0, now, 0.04);
      }
    }
  }

  function updateLufsUI() {
    const mode = state.settings.volumeNorm || "off";
    const btn = $("lufsTriggerBtn");
    const lbl = $("lufsBtnLabel");
    const desc = $("lufsDesc");
    if (!btn || !lbl || !desc) return;
    btn.classList.toggle("active", mode !== "off");
    if (mode === "standard") {
      lbl.textContent = "均衡:标准";
      desc.textContent = "标准均衡：自动拉齐不同 UP 主音量落差，连续听歌不炸耳";
    } else if (mode === "dynamic") {
      lbl.textContent = "均衡:高动态";
      desc.textContent = "高动态：仅做轻柔峰值保护，完整保留录音棚大动态冲击感";
    } else {
      lbl.textContent = "音量均衡";
      desc.textContent = "关闭均衡：100% 原盘直通输出，不做任何动态处理";
    }
    document.querySelectorAll(".seg-btn[data-lufs]").forEach((b) => {
      b.classList.toggle("active", b.dataset.lufs === mode);
    });
  }

  function drawVisualizerFrame() {
    const canvas = $("visCanvas");
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth;
    const h = canvas.clientHeight;
    if (!w || !h) return;
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    const bars = smoothBars.length;
    if (analyser && freqData && state.isPlaying) {
      analyser.getByteFrequencyData(freqData);
      for (let i = 0; i < bars; i++) {
        const bin = Math.min(freqData.length - 1, Math.floor(Math.pow(i / bars, 1.35) * (freqData.length * 0.72)));
        smoothBars[i] += (freqData[bin] / 255 - smoothBars[i]) * 0.24;
      }
    } else {
      for (let i = 0; i < bars; i++) {
        smoothBars[i] = 0.06;
      }
    }

    const gap = 4;
    const barW = Math.max(3, (w - gap * (bars - 1)) / bars);
    const themeStyle = getComputedStyle(document.documentElement);
    const visBarLow = themeStyle.getPropertyValue("--vis-bar-low").trim() || "rgba(255,255,255,0.25)";
    const visBarMid = themeStyle.getPropertyValue("--vis-bar-mid").trim() || "rgba(255,255,255,0.78)";
    const visAccent = themeStyle.getPropertyValue("--accent").trim() || "#ff4d6d";
    const grad = ctx.createLinearGradient(0, h, 0, 0);
    grad.addColorStop(0, visBarLow);
    grad.addColorStop(0.55, visBarMid);
    grad.addColorStop(1, visAccent);
    ctx.fillStyle = grad;
    for (let i = 0; i < bars; i++) {
      const bh = Math.max(0.06, smoothBars[i]) * (h - 12);
      const x = i * (barW + gap);
      const y = (h - bh) * 0.5;
      ctx.beginPath();
      ctx.roundRect(x, y, barW, bh, barW / 2);
      ctx.fill();
    }
  }

  function stopVisualizerLoop() {
    if (rafId !== null) {
      cancelAnimationFrame(rafId);
      rafId = null;
    }
  }

  function shouldRunVisualizer() {
    return !!state.settings.visualizer && !!state.sheetOpen && !!state.isPlaying && !document.hidden;
  }

  function updateVisualizerScheduling() {
    if (!shouldRunVisualizer()) {
      stopVisualizerLoop();
      if (state.settings.visualizer && state.sheetOpen && !document.hidden) {
        drawVisualizerFrame();
      }
      return;
    }
    if (rafId !== null) return;
    const tick = () => {
      if (!shouldRunVisualizer()) {
        rafId = null;
        return;
      }
      drawVisualizerFrame();
      rafId = requestAnimationFrame(tick);
    };
    rafId = requestAnimationFrame(tick);
  }

  document.addEventListener("visibilitychange", () => {
    document.body.classList.toggle("page-hidden", document.hidden);
    updateVisualizerScheduling();
  });

  // ===================== Unified Cover & Avatar Fallback (U-03) =====================

  const MUSIC_NOTE_FALLBACK_SVG = `<svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M9 17a2.4 2.4 0 1 1-4.8 0 2.4 2.4 0 0 1 4.8 0Zm10-2a2.4 2.4 0 1 1-4.8 0 2.4 2.4 0 0 1 4.8 0Z" stroke="currentColor" stroke-width="1.7"/><path d="M9 17V6l10-2v11" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
  const USER_AVATAR_FALLBACK_SVG = `<svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><circle cx="10" cy="7.5" r="3.2" stroke="currentColor" stroke-width="1.55"/><path d="M4.2 16.2c.8-2.8 3-4.2 5.8-4.2s5 1.4 5.8 4.2" stroke="currentColor" stroke-width="1.55" stroke-linecap="round"/></svg>`;

  function markImageFallback(img, broken) {
    if (!img || img.tagName !== "IMG") return;
    img.classList.toggle("img-broken", !!broken);
    if (img.id === "dockCoverImg") {
      const box = $("dockCoverBtn");
      if (box) box.classList.toggle("has-img", !broken && !!img.getAttribute("src"));
      return;
    }
    if (img.id === "npCover") {
      const card = $("artworkCard");
      if (card) card.classList.toggle("no-cover", !!broken || !img.getAttribute("src"));
      return;
    }
    const container = typeof img.closest === "function"
      ? img.closest(".cover-box, .rec-thumb-wrap, .art-card-img-wrap, .tr-thumb-wrap, .sq-thumb-wrap, .rp-cover-wrap, .account-avatar, .login-avatar-wrap")
      : null;
    if (container) {
      container.classList.toggle("is-fallback", !!broken);
    }
  }

  function retryImageWithoutCors(img) {
    if (
      (img.id === "dockCoverImg" || img.id === "npCover") &&
      img.crossOrigin === "anonymous" &&
      img.dataset?.corsRetried !== "1" &&
      (typeof img.hasAttribute === "function" ? img.hasAttribute("src") : !!img.src)
    ) {
      if (img.dataset) img.dataset.corsRetried = "1";
      if (typeof img.removeAttribute === "function") img.removeAttribute("crossorigin");
      if (img.crossOrigin != null) img.crossOrigin = null;
      img.src = img.src;
      return true;
    }
    return false;
  }

  document.addEventListener("error", (e) => {
    if (!e.target || e.target.tagName !== "IMG") return;
    const img = e.target;
    const mediaPath = typeof img.getAttribute === "function" ? img.getAttribute("data-media-src") : "";
    if (isDesktopScopedMediaMode() && mediaPath && img.dataset?.mediaTokenRetried !== "1") {
      if (img.dataset) img.dataset.mediaTokenRetried = "1";
      const prevSrc = (typeof img.getAttribute === "function" ? img.getAttribute("src") : "") || img.src || "";
      const errorSeq = img.dataset?.mediaSeq || "";
      invalidateMediaToken(mediaPath);
      mediaUrlAsync(mediaPath)
        .then((freshUrl) => {
          if (
            img.isConnected === false ||
            img.getAttribute("data-media-src") !== mediaPath ||
            (img.dataset?.mediaSeq || "") !== errorSeq
          ) {
            return;
          }
          if (freshUrl && freshUrl !== prevSrc) {
            img.classList?.remove("img-broken");
            if (img.dataset) img.dataset.mediaHydratedPath = mediaPath;
            img.src = freshUrl;
            return;
          }
          if (freshUrl && retryImageWithoutCors(img)) return;
          markImageFallback(img, true);
        })
        .catch(() => {
          if (
            img.isConnected === false ||
            img.getAttribute("data-media-src") !== mediaPath ||
            (img.dataset?.mediaSeq || "") !== errorSeq
          ) {
            return;
          }
          markImageFallback(img, true);
        });
      return;
    }
    if (retryImageWithoutCors(img)) return;
    markImageFallback(img, true);
  }, true);

  document.addEventListener("load", (e) => {
    if (e.target && e.target.tagName === "IMG" && e.target.naturalWidth > 0) {
      markImageFallback(e.target, false);
    }
  }, true);

  function renderTrackListSkeleton(count = 6) {
    const listEl = $("trackList");
    const tracksSec = $("tracksSection");
    if (!listEl || !tracksSec) return;
    tracksSec.style.display = "block";
    $("emptyState").style.display = "none";
    $("featuredShelf").style.display = "none";
    $("tracksSectionLabel").style.display = "none";
    listEl.setAttribute("aria-busy", "true");
    listEl.innerHTML = Array.from({ length: count }, () => `
      <div class="track-skeleton-row" aria-hidden="true">
        <div class="skeleton-box sk-idx"></div>
        <div class="sk-main">
          <div class="skeleton-box sk-thumb"></div>
          <div class="sk-lines">
            <div class="skeleton-box sk-line-title"></div>
            <div class="skeleton-box sk-line-sub"></div>
          </div>
        </div>
        <div class="skeleton-box sk-tag"></div>
        <div class="skeleton-box sk-dur"></div>
      </div>
    `).join("");
  }

  function renderRecommendSkeleton(grid, loadingText, count = 8) {
    if (!grid) return;
    grid.setAttribute("aria-busy", "true");
    const srNote = `<div class="sr-only">${escapeHtml(loadingText || "正在加载推荐内容…")}</div>`;
    const cards = Array.from({ length: count }, () => `
      <div class="rec-skeleton-card" aria-hidden="true">
        <div class="skeleton-box rec-sk-thumb"></div>
        <div class="rec-sk-body">
          <div class="skeleton-box rec-sk-title"></div>
          <div class="skeleton-box rec-sk-title short"></div>
          <div class="rec-sk-foot">
            <div class="skeleton-box rec-sk-meta"></div>
            <div class="skeleton-box rec-sk-meta sm"></div>
          </div>
        </div>
      </div>
    `).join("");
    grid.innerHTML = srNote + cards;
  }

  // ===================== Dynamic Ambient Color Extractor =====================

  function updateAmbientFromImage(imgEl) {
    if (!imgEl || !imgEl.naturalWidth) return;
    try {
      const canvas = $("colorCanvas");
      const ctx = canvas.getContext("2d", { willReadFrequently: true });
      ctx.drawImage(imgEl, 0, 0, 32, 32);
      const data = ctx.getImageData(0, 0, 32, 32).data;
      const buckets = [
        { r: 0, g: 0, b: 0, n: 0 },
        { r: 0, g: 0, b: 0, n: 0 },
        { r: 0, g: 0, b: 0, n: 0 },
      ];
      for (let y = 0; y < 32; y++) {
        for (let x = 0; x < 32; x++) {
          const idx = (y * 32 + x) * 4;
          const r = data[idx], g = data[idx + 1], b = data[idx + 2];
          const max = Math.max(r, g, b), min = Math.min(r, g, b);
          const sat = max === 0 ? 0 : (max - min) / max;
          if (max < 28 || (max > 235 && sat < 0.1)) continue;
          const bi = x < 16 && y < 16 ? 0 : x >= 16 ? 1 : 2;
          const w = 0.4 + sat * 1.8;
          buckets[bi].r += r * w;
          buckets[bi].g += g * w;
          buckets[bi].b += b * w;
          buckets[bi].n += w;
        }
      }
      const defaults = ["#5a38ff", "#e82754", "#146ef5"];
      buckets.forEach((b, i) => {
        let color = defaults[i];
        if (b.n > 2) {
          color = `rgb(${Math.min(255, Math.round(b.r / b.n))}, ${Math.min(255, Math.round(b.g / b.n))}, ${Math.min(255, Math.round(b.b / b.n))})`;
        }
        document.documentElement.style.setProperty(`--orb-${i + 1}`, color);
      });
    } catch (_) {}
  }

  // ===================== Health, Capabilities & Connection Banner (D-02 / W-03) =====================

  function setConnectionError(visible, message = "") {
    state.backendConnected = !visible;
    const banner = $("connectionErrorBanner");
    const textEl = $("connectionErrorText");
    if (!banner) return;
    banner.style.display = visible ? "flex" : "none";
    if (visible && textEl) {
      textEl.textContent = message || "无法连接本地音频服务，请检查后端是否正常运行后点击重新连接。";
    }
    const retryBtn = $("offlineRetryBtn");
    if (retryBtn) retryBtn.style.display = visible ? "inline-flex" : "none";
  }

  function updateOfflineBadge(offline = false) {
    const badge = $("offlineBadge");
    if (!badge) return;
    badge.hidden = !offline;
    badge.style.display = offline ? "inline-flex" : "none";
    const retryBtn = $("offlineRetryBtn");
    if (retryBtn) retryBtn.style.display = (offline || !state.backendConnected) ? "inline-flex" : "none";
  }

  async function retryCurrentStreamInPlace() {
    const track = getCurrentTrack();
    if (!track) return showToast("当前没有正在播放的曲目");
    let idx = state.currentIndex >= 0 && state.queue[state.currentIndex]?.id === track.id
      ? state.currentIndex
      : state.queue.findIndex((t) => t && t.id === track.id);
    if (idx < 0) return;
    await playQueueIndex(idx, { isAutoSkip: false, skipPrevProgressSave: true });
  }

  window.addEventListener("online", () => updateOfflineBadge(false));
  window.addEventListener("offline", () => { updateOfflineBadge(true); showToast("已进入离线模式，将优先尝试本地缓存"); });
  $("offlineRetryBtn").onclick = retryCurrentStreamInPlace;

  function setCorruptLibraryBanner(degraded, backupPath = "") {
    state.degradedFromCorrupt = !!degraded;
    state.corruptBackupPath = backupPath || "";
    const banner = $("corruptLibraryBanner");
    const textEl = $("corruptLibraryText");
    if (!banner) return;
    banner.style.display = degraded ? "flex" : "none";
    if (degraded && textEl) {
      textEl.textContent = backupPath
        ? `检测到曲库文件损坏，已锁定自动保存以防覆盖原数据（已备份至 ${backupPath}）。请先手动恢复备份，或确认以空曲库继续。`
        : "检测到曲库文件损坏，已锁定自动保存以防覆盖原数据。请先手动恢复备份，或确认以空曲库继续。";
    }
  }

  function applyAppVersionLabel(ver) {
    if (!ver) return;
    state.appVersion = ver;
    const label = ver.startsWith("v") ? ver : `v${ver}`;
    const verBadge = $("aboutVersionBadge");
    const sideVer = $("sidebarAboutVer");
    if (verBadge) verBadge.textContent = label;
    if (sideVer) sideVer.textContent = label;
  }

  async function loadBackendHealth() {
    try {
      const health = await fetchBackendHealth();
      state.capabilities = health.capabilities;
      if (health.appVersion) applyAppVersionLabel(health.appVersion);
      updateYtDlpStatusHint();
      return health;
    } catch (_) {
      return null;
    }
  }

  function getPlatformCopy(mac = isMacPlatform()) {
    if (mac) {
      return {
        isMac: true,
        ytDlpTitleHtml: `外部 <code>yt-dlp</code> 路径（可选）`,
        ytDlpPlaceholder: "例如：/opt/homebrew/bin/yt-dlp（留空禁用）",
        ytDlpAriaLabel: "外部 yt-dlp 路径",
        ytDlpHintReadyHtml: `<span class="sb-status-ok">已就绪</span>：外部 <code>yt-dlp</code> 可用，已支持解析 YouTube 等非 B 站链接。`,
        ytDlpHintInvalidHtml: `<span class="sb-status-warn">未生效</span>：当前配置的路径无效或文件不可执行，请检查后重新保存。`,
        ytDlpHintEmptyHtml: `配置本机 <code>yt-dlp</code> 可执行文件路径（如 <code>/opt/homebrew/bin/yt-dlp</code>）后，可解析 YouTube 等非 B 站外部链接（留空表示未启用）。`,
        desktopShortcutsTitle: "全局后台快捷键（Control+Option+Space / ← / →）",
        desktopTrayDesc: "开启后点击关闭按钮将继续在后台播放，点击顶部菜单栏图标或 Dock 图标可恢复主界面。",
        trayFirstTimeFallback: "BiliWave 已最小化到菜单栏继续后台播放，点击顶部菜单栏图标或 Dock 图标可恢复主界面。",
        importShortcutHint: "支持：单曲 / <span class=\"nowrap\">多P</span> / 合集(collectiondetail·lists·favlist) / 多行 BV 批量（多行 ⌘+Enter 解析）",
        emptyPasteHintHtml: `在任意界面直接按 <kbd>⌘+V</kbd> 即可秒导入剪贴板链接，或拖入本地 MP3 / FLAC`,
      };
    }
    return {
      isMac: false,
      ytDlpTitleHtml: `外部 <code>yt-dlp.exe</code> 路径（可选）`,
      ytDlpPlaceholder: "例如：C:\\Tools\\yt-dlp.exe（留空禁用）",
      ytDlpAriaLabel: "外部 yt-dlp.exe 路径",
      ytDlpHintReadyHtml: `<span class="sb-status-ok">已就绪</span>：外部 <code>yt-dlp.exe</code> 可用，已支持解析 YouTube 等非 B 站链接。`,
      ytDlpHintInvalidHtml: `<span class="sb-status-warn">未生效</span>：当前配置的路径无效或非 <code>.exe</code> 可执行文件，请检查后重新保存。`,
      ytDlpHintEmptyHtml: `配置本机 <code>yt-dlp.exe</code> 可执行文件路径后，可解析 YouTube 等非 B 站外部链接（出于安全限制仅支持 <code>.exe</code>，留空表示未启用）。`,
      desktopShortcutsTitle: "全局后台快捷键（Ctrl+Alt+Space / ← / →）",
      desktopTrayDesc: "开启后点击关闭按钮将继续在后台播放，右键右下角托盘图标可彻底退出。",
      trayFirstTimeFallback: "BiliWave 已最小化到系统托盘继续后台播放，点击右下角托盘图标可恢复主界面。",
      importShortcutHint: "支持：单曲 / <span class=\"nowrap\">多P</span> / 合集(collectiondetail·lists·favlist) / 多行 BV 批量（多行 Ctrl+Enter 解析）",
      emptyPasteHintHtml: `在任意界面直接按 <kbd>Ctrl+V</kbd> 即可秒导入剪贴板链接，或拖入本地 MP3 / FLAC`,
    };
  }

  function getUpdateUiCopy({ isMac = isMacPlatform(), isPortable = false } = {}) {
    if (isMac) {
      return {
        packageLabel: isPortable ? "macOS 便携版 (.dmg)" : "macOS 安装镜像 (.dmg)",
        downloadedBtnLabel: isPortable ? "在 Finder 中显示" : "挂载 .dmg 安装更新",
        readyHint: isPortable
          ? "更新镜像已下载并通过校验。点击「在 Finder 中显示」定位 .dmg 文件；挂载后请先退出 BiliWave，再将新版 BiliWave.app 替换当前位置，注意保留同级 portable.flag 与 ./data。"
          : "更新镜像已下载并通过校验。点击「挂载 .dmg 安装更新」将打开 .dmg，请将 BiliWave.app 拖入应用程序目录覆盖更新，曲库与登录态会自动保留。",
        launchToast: isPortable
          ? "已校验并在 Finder 中定位 .dmg，请退出 BiliWave 后将新版 BiliWave.app 替换当前位置并保留 portable.flag 与 ./data"
          : "已校验并挂载 .dmg，请将 BiliWave.app 拖入应用程序目录覆盖更新",
      };
    }
    return {
      packageLabel: isPortable ? "便携版 (.zip)" : "安装版 (.exe)",
      downloadedBtnLabel: isPortable ? "打开所在文件夹" : "立即安装并重启",
      readyHint: isPortable
        ? "便携版压缩包已下载至下载目录。点击「打开所在文件夹」定位文件；请先关闭 BiliWave 再解压覆盖，注意保留 ./data 与 portable.flag。"
        : "安装包已下载并通过校验。点击「立即安装并重启」将启动安装程序并自动退出当前应用，曲库与登录态会自动保留。",
      launchToast: isPortable
        ? "已打开更新包所在文件夹，请关闭程序后解压覆盖并保留 ./data"
        : "正在启动安装程序并退出 BiliWave…",
    };
  }

  function applyPlatformAdaptiveCopy(mac = isMacPlatform()) {
    const copy = getPlatformCopy(mac);
    const ytTitle = $("ytDlpTitle");
    if (ytTitle) ytTitle.innerHTML = copy.ytDlpTitleHtml;
    const ytInput = $("ytDlpPathInput");
    if (ytInput) {
      ytInput.placeholder = copy.ytDlpPlaceholder;
      ytInput.setAttribute("aria-label", copy.ytDlpAriaLabel);
    }
    const scTitle = $("desktopShortcutsTitle");
    if (scTitle) scTitle.textContent = copy.desktopShortcutsTitle;
    const trayDesc = $("desktopTrayDesc");
    if (trayDesc) trayDesc.textContent = copy.desktopTrayDesc;
    const importHint = $("importShortcutHint");
    if (importHint) importHint.innerHTML = copy.importShortcutHint;
    const emptyPasteHint = $("emptyPasteHint");
    if (emptyPasteHint) emptyPasteHint.innerHTML = copy.emptyPasteHintHtml;
    if (mac) {
      document.querySelectorAll("#shortcutModal kbd[data-mac-kbd]").forEach((el) => {
        el.textContent = el.dataset.macKbd;
      });
    }
    updateYtDlpStatusHint();
  }

  function updateYtDlpStatusHint() {
    const hint = $("ytDlpStatusHint");
    if (!hint) return;
    const copy = getPlatformCopy();
    const configuredPath = (state.settings.ytDlpPath || "").trim();
    if (state.capabilities.ytDlpConfigured) {
      hint.innerHTML = copy.ytDlpHintReadyHtml;
    } else if (configuredPath) {
      hint.innerHTML = copy.ytDlpHintInvalidHtml;
    } else {
      hint.innerHTML = copy.ytDlpHintEmptyHtml;
    }
  }

  // ===================== Data & Rendering =====================

  function getTrackById(tid) {
    if (!tid) return null;
    return state.tracks.find((t) => t.id === tid) ||
      state.queue.find((t) => t && t.id === tid) ||
      state.originalQueue.find((t) => t && t.id === tid) ||
      null;
  }

  function getCurrentTrack() {
    return getTrackById(state.currentTrackId);
  }

  function findLibraryTrackForItem(item) {
    if (!item || !item.bvid) return null;
    const cid = Number(item.cid || 0);
    const sameBvid = state.tracks.filter((t) => t && !t.isPreview && t.bvid === item.bvid);
    if (!sameBvid.length) return null;
    if (cid > 0) {
      const exact = sameBvid.find((t) => Number(t.cid || 0) === cid);
      if (exact) return exact;
    }
    return sameBvid[0] || null;
  }

  const multiPartBvids = new Set();

  async function resolveVideo(input) {
    const result = await api("/api/resolve", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ input }),
    });
    const bvid = result.items?.[0]?.bvid;
    if (result.isMultiPart && bvid) {
      multiPartBvids.add(bvid);
      const current = getCurrentTrack();
      if (current?.isPreview && current.bvid === bvid) {
        renderDock();
        renderSheet();
      }
    }
    return result;
  }

  function isCrossBvCollectionTrack(track) {
    return !!(track && String(track.collectionId || "").trim());
  }

  function formatTrackLibrarySubtitle(track, albumHint = "") {
    if (!track) return "";
    const artist = String(track.artist || "");
    const bvid = String(track.bvid || "").trim();
    const showPartPage = !isCrossBvCollectionTrack(track) && Number(track.page) > 1;
    const bvidPart = bvid ? ` · ${bvid}${showPartPage ? ` P${track.page}` : ""}` : "";
    const albumPart = albumHint ? ` · 合集：${albumHint}` : "";
    return `${artist}${bvidPart}${albumPart}`;
  }

  function formatQueueTrackSubtitle(track) {
    if (!track) return "";
    const artist = String(track.artist || "");
    if (isCrossBvCollectionTrack(track)) return artist;
    const page = Number(track.page) || 0;
    const bvid = String(track.bvid || "");
    let sameBvCount = 0;
    try {
      if (typeof state !== "undefined" && state?.tracks) {
        sameBvCount = state.tracks.filter((t) => t && t.bvid === bvid).length;
      }
    } catch (_) {}
    const isMultiPartPart = page > 1 || (page >= 1 && (sameBvCount >= 2 || multiPartBvids.has(bvid)));
    if (isMultiPartPart && page > 0) {
      return artist ? `P${page} · ${artist}` : `P${page}`;
    }
    return artist;
  }

  function playbackSubtitle(track) {
    if (isCrossBvCollectionTrack(track)) return track.artist;
    const multiPart = track.page > 1 || track.isMultiPart || multiPartBvids.has(track.bvid);
    return track.isPreview && track.page > 0 && multiPart
      ? `P${track.page} · ${track.artist}`
      : track.artist;
  }

  function previewTrackFromItem(item) {
    const bvid = item?.bvid || "";
    const cid = Number(item?.cid || 0);
    const cover = item?.cover || "";
    const coverProxy = cover
      ? (cover.startsWith("/api/") ? cover : `/api/img_proxy?url=${encodeURIComponent(cover)}`)
      : "";
    return {
      id: buildPreviewTrackId(bvid, cid),
      source: "bilibili",
      bvid,
      cid,
      page: Number(item?.page ?? 1),
      isMultiPart: item?.isMultiPart === true || item?.pageCount > 1 || item?.pages?.length > 1,
      title: item?.title || "未知曲目",
      artist: item?.artist || "未知歌手",
      album: "",
      cover,
      coverProxy,
      duration: Number(item?.duration || 0),
      sourceUrl: item?.sourceUrl || (bvid ? `https://www.bilibili.com/video/${bvid}` : ""),
      views: item?.views,
      isPreview: true,
      favorite: false,
      cached: false,
      trimStart: 0,
      trimEnd: 0,
      lyricOffset: 0,
      quality: "试听",
      addedAt: 0,
      playCount: 0,
    };
  }

  function resolveDiscoverTrack(item) {
    return findLibraryTrackForItem(item) || previewTrackFromItem(item);
  }

  function isPreviewMatchingTrack(preview, formal) {
    if (!preview || !formal || !preview.isPreview) return false;
    if (!preview.bvid || preview.bvid !== formal.bvid) return false;
    const pcid = Number(preview.cid || 0);
    const fcid = Number(formal.cid || 0);
    return pcid === 0 || fcid === 0 || pcid === fcid;
  }

  /**
   * Replaces preview occurrences in queue/originalQueue with the formal library track while
   * keeping the current audio element and playback position untouched (seamless in-place upgrade).
   */
  function upgradePreviewTrackInPlace(previewOrId, formalTrack) {
    if (!formalTrack) return false;
    const previewId = typeof previewOrId === "string" ? previewOrId : previewOrId?.id;
    const current = getCurrentTrack();
    const currentWasPreview = state.currentTrackId === previewId ||
      (current && current.isPreview && isPreviewMatchingTrack(current, formalTrack));
    let changed = false;
    // 试听期间运行时测得的码率徽章（如 AAC 169k）不在 library.json 里；转正时写回
    // formalTrack 与 state.tracks 的真实条目，否则 getTrackById 会先命中无 quality 的曲库对象。
    let runtimeQuality = formalTrack.quality || "";
    const absorbQuality = (t) => {
      if (t && t.isPreview && t.quality) runtimeQuality = t.quality;
    };
    state.queue.forEach(absorbQuality);
    state.originalQueue.forEach(absorbQuality);
    if (current) absorbQuality(current);
    if (runtimeQuality) {
      const libraryEntry = state.tracks.find((t) => t && t.id === formalTrack.id) || null;
      if (!formalTrack.quality) formalTrack.quality = runtimeQuality;
      if (libraryEntry && !libraryEntry.quality) libraryEntry.quality = formalTrack.quality || runtimeQuality;
    }
    const replace = (list) => list.map((t) => {
      if (!t) return t;
      const hit = (previewId && t.id === previewId) || (t.isPreview && isPreviewMatchingTrack(t, formalTrack));
      if (!hit) return t;
      changed = true;
      return { ...t, ...formalTrack, isPreview: false, quality: formalTrack.quality || t.quality };
    });
    state.queue = replace(state.queue);
    state.originalQueue = replace(state.originalQueue);
    if (currentWasPreview) {
      state.currentTrackId = formalTrack.id;
    }
    return changed || currentWasPreview;
  }

  async function loadLibrary() {
    const data = await api("/api/library");
    state.hasLoadedOnce = true;
    setConnectionError(false);
    setCorruptLibraryBanner(!!data.degradedFromCorrupt, data.corruptBackupPath || "");
    // 保留运行时从音频流实测到的 quality 徽章（library.json 不持久化该字段），
    // 否则重新 loadLibrary 会把当前播放曲目的 AAC 码率重置回「原盘直通」。
    const runtimeQualityById = new Map();
    const captureRuntimeQuality = (t) => {
      if (t && t.id && t.quality) runtimeQualityById.set(t.id, t.quality);
    };
    state.tracks.forEach(captureRuntimeQuality);
    state.queue.forEach(captureRuntimeQuality);
    state.originalQueue.forEach(captureRuntimeQuality);
    state.tracks = data.tracks || [];
    state.tracks.forEach((t) => {
      if (t && !t.quality && runtimeQualityById.has(t.id)) t.quality = runtimeQualityById.get(t.id);
    });
    state.playlists = data.playlists || [];
    const activeModeBeforeLoad = normalizePlayMode(state.settings.playMode);
    if (data.settings) Object.assign(state.settings, data.settings);
    if (!state.settings.hasCookie && (state.favFolders.length || state.favLoading)) resetFavState();
    if (state.favExpired) {
      state.settings.hasCookie = false;
      state.settings.user = null;
    }
    const serverMode = normalizePlayMode(state.settings.playMode);
    state.globalPlayMode = serverMode;
    state.settings.playMode = state.modeOverrideSource ? activeModeBeforeLoad : serverMode;
    if (data.cache) state.cache = data.cache;
    pruneStaleCollectionProgress();

    // Refresh track metadata in active & original queues so renames/cache/fav stay in sync.
    if (state.queue.length || state.originalQueue.length) {
      const trackMap = new Map(state.tracks.map((t) => [t.id, t]));
      state.queue = state.queue.map((qt) => trackMap.get(qt.id) || qt);
      state.originalQueue = state.originalQueue.map((qt) => trackMap.get(qt.id) || qt);
      if (state.queueSource?.type === "playlist") {
        const srcPl = state.playlists.find((p) => p.id === state.queueSource.id);
        if (srcPl) {
          state.queueSource = { type: "playlist", id: srcPl.id, label: `歌单：${srcPl.name}` };
        }
      }
      upgradeQueuePreviewsFromLibrary();
    }

    audio.volume = state.settings.volume;
    $("volumeSlider").value = state.settings.volume;
    $("muteBtn").classList.toggle("active", audio.muted || state.settings.volume === 0);
    updatePlayModeUI();
    updateAudioModeUI();
    updateQnButtonUI();
    syncAudioProcessing(false);
    renderAll();
    updateVisualizerScheduling();
    const cur = getCurrentTrack();
    syncDesktopTrayPlayback(cur?.title || "", cur?.artist || "", state.isPlaying);
    applyThemePreference(state.settings.theme || readUiPref("biliwave_theme", "dark"));
    syncAmbientMotion();
  }

  async function bootstrapApp() {
    updateOfflineBadge(typeof navigator !== "undefined" && navigator.onLine === false);
    // 启动期并行预热 /api/img_proxy 短效 m1. 令牌，覆盖发现页/搜索/收藏夹/头像首屏直出。
    preloadMediaToken("/api/img_proxy").catch(() => {});
    if (!state.hasLoadedOnce) {
      renderTrackListSkeleton(6);
    }
    await loadBackendHealth();
    try {
      await loadLibrary();
      restoreQueueSnapshotFromStorage();
      refreshAuthStatusInBackground();
    } catch (err) {
      const listEl = $("trackList");
      if (listEl) {
        listEl.removeAttribute("aria-busy");
        if (!state.hasLoadedOnce) listEl.innerHTML = "";
      }
      setConnectionError(true, `连接本地音频服务失败：${err?.message || "服务暂不可用"}`);
    }
  }

  $("reconnectBackendBtn").onclick = () =>
    withBusy($("reconnectBackendBtn"), "重连中…", async () => {
      await loadBackendHealth();
      try {
        await loadLibrary();
        showToast("已重新连接本地音频服务");
      } catch (err) {
        setConnectionError(true, `重连失败：${err?.message || "本地服务暂不可用"}`);
        showToast("重连失败，请稍后重试");
      }
    });

  const confirmResetCorruptBtn = $("confirmResetCorruptLibraryBtn");
  if (confirmResetCorruptBtn) {
    confirmResetCorruptBtn.onclick = async () => {
      const backupNote = state.corruptBackupPath
        ? `损坏的原文件已保留备份：${state.corruptBackupPath}`
        : "建议先检查数据目录下的 .corrupt.* 备份文件。";
      const confirmed = await confirmAction({
        title: "确认解锁并重建曲库？",
        message: `解锁后将允许保存当前空曲库并覆盖损坏的 library.json。${backupNote}`,
        confirmText: "确认解锁保存",
        cancelText: "暂不解锁",
        danger: true,
      });
      if (!confirmed) return;
      await withBusy(confirmResetCorruptBtn, "解锁中…", async () => {
        try {
          await api("/api/settings", {
            method: "PATCH",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ acknowledgeCorruptLibrary: true }),
          });
          setCorruptLibraryBanner(false);
          showToast("已解锁曲库保存，原损坏文件备份已保留");
        } catch (err) {
          showToast(`解锁失败：${err?.message || "请稍后重试"}`);
        }
      });
    };
  }

  function renderSettingsAccountRow() {
    const statusEl = $("settingsAccountStatus");
    if (!statusEl) return;
    const user = state.settings.user;
    if (state.settings.hasCookie && user) {
      const uname = user.uname || "B 站用户";
      const vipTag = user.vipStatus === 1 ? " · 大会员" : "";
      statusEl.textContent = `已登录：${uname}${vipTag}`;
    } else if (state.settings.hasCookie) {
      statusEl.textContent = "已登录：B 站账号";
    } else {
      statusEl.textContent = "未登录";
    }
  }

  function updateAudioModeUI() {
    const hasCookie = !!state.settings.hasCookie;
    const user = state.settings.user;
    const isVip = !!(user && user.vipStatus === 1);
    $("hiresDot").classList.toggle("hires", isVip || hasCookie);
    $("audioModeLabel").textContent = "应用设置";
    const audioDetail = isVip
      ? "大会员 Hi-Res 无损 · 原盘直通输出（无重采样）"
      : hasCookie
        ? "已登录 · 原盘直通输出（无重采样）"
        : "原盘直通输出（默认不经重采样）";
    const settingsBtn = $("openSettingsBtn");
    if (settingsBtn) {
      settingsBtn.title = `应用设置 · ${audioDetail}`;
      settingsBtn.setAttribute("aria-label", `应用设置，${audioDetail}`);
    }
    $("toggleVinylBtn").classList.toggle("active", !!state.settings.vinylMode);
    $("toggleVisBtn").classList.toggle("active", !!state.settings.visualizer);
    $("visualizerCard").style.display = state.settings.visualizer ? "block" : "none";
    $("artworkCard").classList.toggle("vinyl", !!state.settings.vinylMode);
    updateQnButtonUI();
    renderAccountCard();
    renderSettingsAccountRow();
  }

  const QN_NAMES = {
    0: "自动（最高）",
    127: "8K 超高清",
    126: "杜比视界",
    125: "HDR 真彩",
    120: "超清 4K",
    116: "1080P 60帧",
    112: "1080P 高码率",
    80: "1080P 高清",
    64: "720P 准高清",
    32: "480P 标清",
    16: "360P 流畅",
  };

  function compactQnLabel(label) {
    const raw = String(label || "");
    return raw.split(/[\s（(]/)[0] || raw;
  }

  function updateQnButtonUI() {
    const track = getCurrentTrack();
    const isLocal = !!(track && track.source === "local");
    const compactQn = typeof window !== "undefined" && window.innerWidth <= 960;
    const qnAnchor = $("qnAnchor");
    if (qnAnchor) {
      qnAnchor.style.display = isLocal ? "none" : "";
      if (isLocal) {
        const pop = $("qnPopover");
        if (pop) pop.style.display = "none";
        const trigger = $("qnTriggerBtn");
        if (trigger) trigger.classList.remove("open");
      }
    }

    const qn = Number(state.settings.preferredQn || 0);
    const btn = $("qnTriggerBtn");
    const lbl = $("qnBtnLabel");
    if (btn && lbl) {
      if (qn === 0) {
        const topMatch = state.currentQualities.find((q) => q.qn === state.currentActiveQn);
        const fullLabel = topMatch ? `${topMatch.label}` : "自动（最高）";
        lbl.textContent = compactQn ? "自动" : fullLabel;
        btn.classList.remove("degraded");
      } else {
        const fullLabel = QN_NAMES[qn] || `${qn}P`;
        lbl.textContent = compactQn ? compactQnLabel(fullLabel) : fullLabel;
        btn.classList.toggle("degraded", qn <= 80);
      }
    }

    // Symmetrical Hi-Res button: visible only when current Bilibili track actually has Hi-Res FLAC
    const hrAnchor = $("hiResAnchor");
    const hrBtn = $("hiResToggleBtn");
    const hrTip = $("hiResTooltipText");
    if (hrAnchor && hrBtn && hrTip) {
      if (state.currentHasFlac && !isLocal) {
        hrAnchor.style.display = "inline-flex";
        const enabled = state.settings.enableHiRes !== false;
        hrBtn.classList.toggle("active", enabled);
        hrTip.textContent = enabled ? "关闭 Hi-Res 无损音质" : "开启 Hi-Res 无损音质";
      } else {
        hrAnchor.style.display = "none";
      }
    }
  }

  async function fetchCurrentTrackQualities(tid, expectedToken = playToken) {
    if (!tid) return;
    const track = getTrackById(tid);
    if (track && track.source === "local") {
      state.currentQualities = [];
      state.currentHasFlac = false;
      updateQnButtonUI();
      return;
    }
    try {
      const url = track && track.isPreview
        ? `/api/tracks/preview/qualities?bvid=${encodeURIComponent(track.bvid || "")}&cid=${Number(track.cid || 0)}`
        : `/api/tracks/${tid}/qualities`;
      const res = await api(url);
      if (state.currentTrackId !== tid || expectedToken !== playToken) return;
      state.currentQualities = res.qualities || [];
      state.currentActiveQn = res.activeQn || 112;
      state.currentHasFlac = !!res.hasFlac;
      if (res.audioQuality) {
        const tr = getTrackById(tid);
        if (tr) tr.quality = res.audioQuality;
        if (!tr?.isPreview) syncTrackRowBadges(tid);
        renderDock();
      }
      updateQnButtonUI();
      renderQnMenu();
    } catch (_) {}
  }

  function renderQnMenu() {
    const listEl = $("qnList");
    const pref = Number(state.settings.preferredQn || 0);
    const items = state.currentQualities.length
      ? state.currentQualities
      : [
          { qn: 120, label: "超清 4K", vip: true },
          { qn: 116, label: "1080P 60帧", vip: true },
          { qn: 112, label: "1080P 高码率", vip: true },
          { qn: 80, label: "1080P 高清", vip: false },
          { qn: 64, label: "720P 准高清", vip: false },
          { qn: 32, label: "480P 标清", vip: false },
          { qn: 16, label: "360P 流畅", vip: false },
        ];

    listEl.innerHTML = "";
    items.forEach((q) => {
      const btn = document.createElement("button");
      btn.className = `qn-item${pref === q.qn ? " active" : ""}`;
      let rightTag = "";
      if (q.vip) rightTag = `<span class="qn-vip-pill">大会员</span>`;
      else if (q.qn <= 80) rightTag = `<span class="qn-sub-hint">可能压音质</span>`;
      btn.innerHTML = `<span>${escapeHtml(q.label)}</span>${rightTag}`;
      btn.onclick = (e) => {
        e.stopPropagation();
        selectVideoQualityQn(q.qn, q.label);
      };
      listEl.appendChild(btn);
    });

    const autoBtn = document.createElement("button");
    autoBtn.className = `qn-item${pref === 0 ? " active" : ""}`;
    autoBtn.innerHTML = `<span>自动</span><span class="qn-sub-hint">优先无损 / 最高</span>`;
    autoBtn.onclick = (e) => {
      e.stopPropagation();
      selectVideoQualityQn(0, "自动（最高）");
    };
    listEl.appendChild(autoBtn);
  }

  async function selectVideoQualityQn(qn, label) {
    $("qnPopover").style.display = "none";
    $("qnTriggerBtn").classList.remove("open");
    await saveSettings({ preferredQn: qn });
    updateQnButtonUI();

    if (qn > 0 && qn <= 80) {
      showToast(`已切至 ${label}（未开高码率/60帧，B站可能压缩音质）`);
    } else {
      showToast(`已切至 ${label}（最高音质直通）`);
    }

    if (state.currentTrackId) {
      hotReloadCurrentStream();
    }
  }

  async function hotReloadCurrentStream() {
    const tid = state.currentTrackId;
    if (!tid) return;
    const track = getCurrentTrack();
    if (!track || track.source === "local") return;

    const myToken = ++playToken;
    creditedPlayToken = myToken;
    clearAutoSkipTimer();
    trimAdvancingToken = -1;
    mvFallbackStage = 0;

    const pos = isFinite(audio.currentTime) ? audio.currentTime : 0;
    const wasPlaying = !audio.paused;
    const qn = Number(state.settings.preferredQn || 0);
    const hr = state.settings.enableHiRes !== false ? 1 : 0;

    state.isLoading = true;
    renderDock();

    const streamUrl = await buildTrackStreamUrlScoped(track, { qn, hires: hr, cacheBust: Date.now() });
    if (myToken !== playToken) return;
    audio.src = streamUrl;
    audio.load();
    audio.playbackRate = state.playbackRate;
    setAudioMetadataOnce(() => {
      if (myToken !== playToken) return;
      const maxPos = isFinite(audio.duration) && audio.duration > 0.2 ? audio.duration - 0.1 : pos;
      if (pos > 0) {
        audio.currentTime = Math.min(pos, maxPos);
      }
      if (wasPlaying) {
        audio.play().catch((err) => {
          if (myToken !== playToken || err?.name === "AbortError") return;
          handlePlaybackFailure(track, myToken, err?.message || "清晰度切换失败");
        });
      } else {
        state.isLoading = false;
        syncPlaybackStateUI();
      }
    });

    if (state.mvMode && state.sheetOpen && !track.isPreview) {
      ensureMvVideoSynced(track, myToken, true);
    }
    setTimeout(() => {
      if (myToken === playToken) fetchCurrentTrackQualities(tid, myToken);
    }, 400);
  }

  $("hiResToggleBtn").onclick = async (e) => {
    e.stopPropagation();
    const next = !(state.settings.enableHiRes !== false);
    await saveSettings({ enableHiRes: next });
    updateQnButtonUI();
    showToast(next ? "已开启 Hi-Res 无损音质" : "已关闭 Hi-Res 无损（切换为标准音质对比）");
    if (state.currentTrackId) hotReloadCurrentStream();
  };

  function renderAccountCard() {
    const user = state.settings.user;
    const cardBtn = $("accountCardBtn");
    const avatarEl = $("accountAvatar");
    const nameEl = $("accountName");
    const subEl = $("accountSub");
    if (user && state.settings.hasCookie) {
      if (cardBtn) cardBtn.title = "查看 B 站账号与登录状态";
      avatarEl.classList.toggle("is-fallback", !user.face);
      if (user.face) {
        const avatarPath = `/api/img_proxy?url=${encodeURIComponent(user.face)}`;
        avatarEl.innerHTML = `${renderScopedImgTag(avatarPath)}<span class="cover-fallback" aria-hidden="true">${USER_AVATAR_FALLBACK_SVG}</span>`;
        if (typeof hydrateScopedMediaImages === "function") hydrateScopedMediaImages(avatarEl);
      } else {
        avatarEl.innerHTML = `<span class="cover-fallback" aria-hidden="true">${escapeHtml((user.uname || "B")[0])}</span>`;
      }
      nameEl.textContent = user.uname || "B 站用户";
      if (user.vipStatus === 1) {
        subEl.textContent = user.vipLabel || "大会员 · Hi-Res 无损已就绪";
        subEl.className = "account-sub vip";
      } else {
        subEl.textContent = `LV.${user.level || 0} · 个性化推荐已接通`;
        subEl.className = "account-sub";
      }
    } else {
      if (cardBtn) cardBtn.title = "扫码登录 B 站账号";
      avatarEl.classList.remove("is-fallback");
      avatarEl.innerHTML = USER_AVATAR_FALLBACK_SVG;
      nameEl.textContent = "登录 B 站账号";
      subEl.textContent = "解锁推荐与收藏";
      subEl.className = "account-sub";
    }
  }

  function getVisibleTracks() {
    let list = [];
    if (state.view === "all") list = state.tracks;
    else if (state.view === "favorites") list = state.tracks.filter((t) => t.favorite);
    else if (state.view === "cached") list = state.tracks.filter((t) => t.cached);
    else if (state.view.startsWith("pl_")) {
      const pl = state.playlists.find((p) => p.id === state.view);
      if (pl) {
        const map = new Map(state.tracks.map((t) => [t.id, t]));
        list = pl.trackIds.map((id) => map.get(id)).filter(Boolean);
      }
    }

    const q = state.search.trim();
    if (q && !looksLikeVideoInput(q)) {
      // Batch C4: 本地搜索补齐 album / collectionTitle，命中合集名时整集保留。
      list = list.filter((t) => trackMatchesLibrarySearch(t, q));
    }
    return sortTracksForView(list, state.sortOrder);
  }

  /** 曲库视图当前生效的合集倒序偏好（持久化在 localStorage）。 */
  function getCollectionReverseKeys() {
    return new Set(Object.keys(state.collectionOrder).filter((key) => state.collectionOrder[key] === "desc"));
  }

  /** 当前视图的展示单元（单曲 / 合集）。歌单视图保持平铺。 */
  function getLibraryUnits() {
    const visible = getVisibleTracks();
    return groupTracksForLibrary(state.tracks, visible, {
      view: state.view,
      order: state.sortOrder,
      search: state.search,
      reverseKeys: getCollectionReverseKeys(),
      showAllKeys: state.collectionShowAll,
      collectionOnly: state.collectionOnly,
      progress: state.collectionProgress,
    });
  }

  /** 当前视图内可见的全部曲目（合集按组内顺序展开，用于播放全部 / 随机 / 全选）。 */
  function getVisibleTracksForPlayback() {
    const units = getLibraryUnits();
    const out = [];
    units.forEach((unit) => {
      if (unit.type === "collection") unit.members.forEach((t) => out.push(t));
      else if (unit.track) out.push(unit.track);
    });
    return out;
  }

  function getCollectionUnitByKey(groupKey) {
    if (!groupKey) return null;
    return getLibraryUnits().find((unit) => unit.type === "collection" && unit.groupKey === groupKey) || null;
  }

  // ===================== Batch C4: Collection Resume Progress (localStorage) =====================

  function loadCollectionProgress() {
    state.collectionProgress = parseCollectionProgress(readUiPref(COLLECTION_PROGRESS_KEY, ""));
  }

  function persistCollectionProgress() {
    writeUiPref(COLLECTION_PROGRESS_KEY, serializeCollectionProgress(state.collectionProgress));
  }

  function clearSoloTrackProgress(trackId) {
    if (!trackId) return;
    const key = `track:${trackId}`;
    if (Object.prototype.hasOwnProperty.call(state.collectionProgress, key)) {
      delete state.collectionProgress[key];
      persistCollectionProgress();
    }
  }

  function pruneStaleCollectionProgress() {
    const keys = Object.keys(state.collectionProgress || {});
    if (!keys.length) return;
    const trackIds = new Set(state.tracks.map((t) => t && t.id).filter(Boolean));
    const groupCounts = new Map();
    state.tracks.forEach((t) => {
      const k = collectionGroupKey(t);
      if (k) groupCounts.set(k, (groupCounts.get(k) || 0) + 1);
    });
    let changed = false;
    keys.forEach((key) => {
      if (key.startsWith("track:")) {
        const tid = key.slice(6);
        if (!trackIds.has(tid)) {
          delete state.collectionProgress[key];
          changed = true;
        }
      } else if ((groupCounts.get(key) || 0) < COLLECTION_MIN_GROUP_SIZE) {
        delete state.collectionProgress[key];
        changed = true;
      }
    });
    if (changed) persistCollectionProgress();
  }

  function loadCollectionOrderPrefs() {
    try {
      const raw = readUiPref("biliwave_collection_order_v1", "");
      const parsed = raw ? JSON.parse(raw) : {};
      state.collectionOrder = parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : {};
    } catch (_) {
      state.collectionOrder = {};
    }
  }

  function persistCollectionOrderPrefs() {
    try {
      writeUiPref("biliwave_collection_order_v1", JSON.stringify(state.collectionOrder));
    } catch (_) {}
  }

  /** 当前播放曲目所属合集键（仅曲库内正式曲目）。 */
  function getCurrentCollectionKey() {
    const track = getCurrentTrack();
    if (!track || track.isPreview) return "";
    const key = collectionGroupKey(track);
    if (!key) return "";
    const members = state.tracks.filter((t) => collectionGroupKey(t) === key);
    return members.length >= COLLECTION_MIN_GROUP_SIZE ? key : "";
  }

  function getTrackProgressSnapshot(track) {
    const range = getTrackClipRange(track, audio.duration);
    if (range.isChapterClip && range.clipDuration > 0) {
      const cur = Math.max(0, Math.min(range.clipDuration, (audio.currentTime || 0) - range.start));
      return { currentTime: cur, duration: range.clipDuration };
    }
    const duration = isFinite(audio.duration) && audio.duration > 0 ? audio.duration : Number(track?.duration) || 0;
    return { currentTime: audio.currentTime || 0, duration };
  }

  /** 记录合集断点；`force` 用于暂停 / 切歌 / 卸载前的立即落盘。 */
  function recordCollectionProgress(force = false, opts = {}) {
    const track = getCurrentTrack();
    if (!track) return false;
    const groupKey = opts.groupKey || getCurrentCollectionKey();
    if (!shouldTrackCollectionProgress(track, groupKey)) return false;
    const now = Date.now();
    if (!force && !shouldSaveCollectionProgress(state.lastCollectionProgressSaveAt, now)) return false;
    const snap = getTrackProgressSnapshot(track);
    const entry = buildCollectionProgressEntry({
      track,
      currentTime: snap.currentTime,
      duration: snap.duration,
      updatedAt: Math.floor(now / 1000),
    });
    if (!entry) return false;
    const key = groupKey || `track:${track.id}`;
    state.collectionProgress[key] = entry;
    state.lastCollectionProgressSaveAt = now;
    persistCollectionProgress();
    return true;
  }

  /** 播到集尾：把断点推进到下一 P 的 0 秒（最后一 P 则定格为已播完）；独立长音频播完则清理断点。 */
  function advanceCollectionProgressForCurrent() {
    const track = getCurrentTrack();
    if (!track) return false;
    const groupKey = getCurrentCollectionKey();
    if (!groupKey) {
      clearSoloTrackProgress(track.id);
      return false;
    }
    const members = sortCollectionMembers(
      state.tracks.filter((t) => collectionGroupKey(t) === groupKey),
      groupKey,
      state.collectionOrder[groupKey] === "desc",
    );
    const snap = getTrackProgressSnapshot(track);
    const entry = state.collectionProgress[groupKey] ||
      buildCollectionProgressEntry({
        track,
        currentTime: snap.duration || snap.currentTime,
        duration: snap.duration,
        updatedAt: Math.floor(Date.now() / 1000),
      });
    const advanced = advanceCollectionProgressAtEnd(entry, members, Math.floor(Date.now() / 1000));
    if (!advanced) return false;
    state.collectionProgress[groupKey] = advanced;
    persistCollectionProgress();
    return true;
  }

  /** 临时顺序覆盖：随机模式下续播合集时自动切 order_once，防止有声书随机跳章。 */
  function applyCollectionPlayModeGuard() {
    const mode = normalizePlayMode(state.settings.playMode);
    if (mode !== "shuffle" && mode !== "single") {
      if (state.modeOverrideSource === "collection") state.modeOverrideSource = null;
      return false;
    }
    state.settings.playMode = "order_once";
    state.modeOverrideSource = "collection";
    updatePlayModeUI();
    renderQueueViews();
    showToast("合集已按集顺序播放");
    return true;
  }

  /** 离开合集队列（切回曲库 / 歌单）时恢复全局播放模式。 */
  function releaseCollectionPlayModeGuard() {
    if (state.modeOverrideSource !== "collection") return false;
    state.modeOverrideSource = null;
    state.settings.playMode = normalizePlayMode(state.globalPlayMode);
    updatePlayModeUI();
    renderQueueViews();
    return true;
  }

  /**
   * 合集续播：把本合集正序分 P 载入播放队列，定位到断点分 P 并 seek 到断点秒数。
   * 队列来源标注 `合集：<合集名>`。
   */
  function playCollection(unit, opts = {}) {
    if (!unit || unit.type !== "collection") return;
    const members = unit.members.slice();
    if (!members.length) return;
    const resume = unit.resume || getCollectionResumeState(state.collectionProgress, unit.groupKey, members);
    const startFromFirst = !!opts.fromFirst;
    const targetIndex = opts.trackId
      ? Math.max(0, members.findIndex((t) => t.id === opts.trackId))
      : (startFromFirst ? 0 : resume.resumeIndex);
    const seekTo = opts.trackId ? 0 : (startFromFirst ? 0 : resume.positionSec);

    applyCollectionPlayModeGuard();
    state.pendingCollectionSeek = seekTo > 0.5
      ? { trackId: members[targetIndex]?.id || "", positionSec: seekTo }
      : null;
    if (!state.pendingCollectionSeek) state.lastCollectionProgressSaveAt = 0;

    playTrackFromList(members, targetIndex, {
      source: { type: "collection", id: unit.groupKey, label: `合集：${unit.title}` },
    });
  }

  /** 播放合集内指定分 P（从 0:00 开始，并刷新断点）。 */
  function playCollectionPart(unit, track) {
    if (!unit || !track) return;
    playCollection(unit, { trackId: track.id });
  }

  /** 在 `loadedmetadata` 后执行待定的续播定位。 */
  function consumePendingCollectionSeek(track) {
    const pending = state.pendingCollectionSeek;
    if (!pending) return false;
    if (pending.trackId && track && track.id !== pending.trackId) return false;
    state.pendingCollectionSeek = null;
    const range = getTrackClipRange(track, audio.duration);
    const relSec = Math.max(0, Number(pending.positionSec) || 0);
    if (range.isChapterClip && range.clipDuration > 0) {
      const target = Math.min(Math.max(range.start, range.end - 0.3), range.start + relSec);
      if (isFinite(audio.duration) && audio.duration > 0) {
        audio.currentTime = Math.min(audio.duration - 0.3, target);
      }
      return true;
    }
    const target = Math.max(range.start, relSec);
    if (isFinite(audio.duration) && audio.duration > 0) {
      const maxPos = range.hasValidEnd ? Math.min(audio.duration - 0.3, range.end - 0.3) : (audio.duration - 0.3);
      audio.currentTime = Math.max(range.start, Math.min(maxPos, target));
    }
    return true;
  }

  function isCollectionRowExpanded(unit) {
    if (!unit || !unit.groupKey) return false;
    return state.expandedCollections.has(unit.groupKey) ||
      (!!unit.autoExpand && !state.collapsedCollections.has(unit.groupKey));
  }

  function toggleCollectionExpanded(groupKey) {
    if (!groupKey) return;
    const unit = getCollectionUnitByKey(groupKey);
    const currentlyExpanded = unit
      ? isCollectionRowExpanded(unit)
      : state.expandedCollections.has(groupKey);
    if (currentlyExpanded) {
      state.expandedCollections.delete(groupKey);
      state.collapsedCollections.add(groupKey);
    } else {
      // 默认单开手风琴：展开新合集时自动收起上一个。
      state.expandedCollections.clear();
      state.collapsedCollections.delete(groupKey);
      state.expandedCollections.add(groupKey);
    }
    renderStage();
  }

  function toggleCollectionOrder(groupKey) {
    if (!groupKey) return;
    const next = state.collectionOrder[groupKey] === "desc" ? "asc" : "desc";
    state.collectionOrder[groupKey] = next;
    persistCollectionOrderPrefs();
    renderStage();
    showToast(next === "desc" ? "合集已切换为倒序" : "合集已切换为正序");
  }

  function locateCurrentCollectionPart() {
    const track = getCurrentTrack();
    if (!track) {
      showToast("当前没有正在播放的曲目");
      return;
    }
    const groupKey = collectionGroupKey(track);
    if (!groupKey) {
      showToast("当前曲目不在合集内");
      return;
    }
    let needsRender = false;
    if (state.search.trim()) { clearLocalSearch(false); needsRender = true; }
    if (state.collectionOnly) { state.collectionOnly = false; needsRender = true; }
    if (state.collectionPartFilter[groupKey]) { delete state.collectionPartFilter[groupKey]; needsRender = true; }
    if (!state.expandedCollections.has(groupKey)) {
      state.expandedCollections.clear();
      state.collapsedCollections.delete(groupKey);
      state.expandedCollections.add(groupKey);
      needsRender = true;
    }
    if (needsRender) renderStage();
    requestAnimationFrame(() => {
      const escaped = window.CSS?.escape ? window.CSS.escape(track.id) : String(track.id).replace(/["\\]/g, "\\$&");
      const el = document.querySelector(`.collection-part-row[data-tid="${escaped}"]`);
      if (!el) {
        showToast("当前分 P 不在本视图中");
        return;
      }
      el.scrollIntoView({ behavior: prefersReducedMotion() ? "auto" : "smooth", block: "center" });
      el.classList.remove("locate-flash");
      void el.offsetWidth;
      el.classList.add("locate-flash");
      setTimeout(() => el.classList.remove("locate-flash"), 1700);
    });
  }

  function formatLibraryHeroSub(list, collectionCount) {
    const totalMins = Math.round(list.reduce((a, t) => a + (t.duration || 0), 0) / 60);
    const collectionMeta = collectionCount > 0 ? ` · ${collectionCount} 个合集` : "";
    return `${list.length} 首曲目${collectionMeta}${totalMins ? ` · ${totalMins} 分钟` : ""} · 离线缓存 ${fmtBytes(state.cache.cachedBytes)}`;
  }

  function updateCachePill(syncHero = true) {
    const pill = $("cachePill");
    if (pill) pill.title = `清理离线缓存（当前 ${fmtBytes(state.cache.cachedBytes)}）`;
    const settingsDesc = $("settingsCacheDesc");
    if (settingsDesc) {
      settingsDesc.textContent = `当前已缓存 ${state.cache.cachedCount} 首（${fmtBytes(state.cache.cachedBytes)}）`;
    }
    if (syncHero && !["recommend", "bili_search", "bili_fav"].includes(state.view)) {
      const heroSub = $("heroSub");
      if (heroSub) {
        const list = getVisibleTracks();
        const units = getLibraryUnits();
        const collectionCount = units.filter((u) => u.type === "collection").length;
        heroSub.textContent = formatLibraryHeroSub(list, collectionCount);
      }
    }
  }

  function renderSidebar() {
    $("countAll").textContent = state.tracks.length;
    $("countFav").textContent = state.tracks.filter((t) => t.favorite).length;
    $("countCached").textContent = state.tracks.filter((t) => t.cached).length;
    updateCachePill(false);

    document.querySelectorAll(".nav-btn[data-view]").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.view === state.view);
    });

    const plBox = $("playlistList");
    plBox.innerHTML = "";
    const playingPlId = state.queue.length > 0 && state.queueSource?.type === "playlist"
      ? state.queueSource.id
      : null;
    state.playlists.forEach((pl) => {
      const isPlayingPl = playingPlId === pl.id;
      const btn = document.createElement("button");
      btn.className = `nav-btn${state.view === pl.id ? " active" : ""}${isPlayingPl ? " is-playing-source" : ""}`;
      btn.innerHTML = `
        <svg viewBox="0 0 20 20" fill="none"><path d="M4 6h12M4 10h9M4 14h7" stroke="currentColor" stroke-width="1.55" stroke-linecap="round"/></svg>
        <span>${escapeHtml(pl.name)}</span>
        ${isPlayingPl ? `<span class="pl-playing-pill">播放中</span>` : ""}
        <em>${pl.trackIds.length}</em>
      `;
      btn.onclick = () => switchView(pl.id);
      btn.oncontextmenu = (e) => {
        e.preventDefault();
        openPlaylistContextMenu(e, pl);
      };
      btn.ondragover = (e) => {
        if (!trackDragPayload || trackDragPayload.type !== "tracks") return;
        e.preventDefault();
        if (e.dataTransfer) e.dataTransfer.dropEffect = "copy";
        btn.classList.add("drop-target");
      };
      btn.ondragleave = () => btn.classList.remove("drop-target");
      btn.ondrop = async (e) => {
        if (!trackDragPayload || trackDragPayload.type !== "tracks") return;
        e.preventDefault();
        btn.classList.remove("drop-target");
        const payload = trackDragPayload;
        trackDragPayload = null;
        await addTrackIdsToPlaylist(pl.id, payload.trackIds);
      };
      plBox.appendChild(btn);
    });
  }

  // Targeted DOM updates avoiding full innerHTML rebuilds on high-frequency state transitions (W-09)
  function syncPlaybackStateUI() {
    syncAmbientMotion();
    const curId = state.currentTrackId;
    const playing = state.isPlaying;

    const listEl = $("trackList");
    if (listEl) {
      listEl.querySelectorAll(".track-row.playing").forEach((row) => {
        if (row.dataset.tid !== curId) {
          row.classList.remove("playing");
          const idxEl = row.querySelector(".tr-idx");
          if (idxEl) {
            const numEl = idxEl.querySelector(".tr-num") || idxEl;
            numEl.textContent = String(Number(row.dataset.idx || 0) + 1);
          }
        }
      });
      if (curId) {
        listEl.querySelectorAll(".track-row").forEach((row) => {
          if (row.dataset.tid !== curId) return;
          row.classList.add("playing");
          const idxEl = row.querySelector(".tr-idx");
          if (idxEl) {
            const numEl = idxEl.querySelector(".tr-num") || idxEl;
            const bars = numEl.querySelector(".eq-bars");
            if (bars) {
              bars.classList.toggle("paused", !playing);
            } else {
              numEl.innerHTML = `<span class="eq-bars${playing ? "" : " paused"}"><i></i><i></i><i></i></span>`;
            }
          }
        });
      }
    }

    const featuredGrid = $("featuredGrid");
    if (featuredGrid) {
      featuredGrid.querySelectorAll(".art-card").forEach((card) => {
        card.classList.toggle("playing", !!curId && card.dataset.tid === curId);
      });
    }

    // 合集行 / 分 P 行的播放高亮与进度条（不重建 DOM，避免打断展开态）。
    if (listEl) {
      const collectionRows = listEl.querySelectorAll(".collection-row");
      let collectionMembersByKey = null;
      if (collectionRows.length) {
        collectionMembersByKey = new Map();
        state.tracks.forEach((t) => {
          const key = collectionGroupKey(t);
          if (!key) return;
          if (!collectionMembersByKey.has(key)) collectionMembersByKey.set(key, []);
          collectionMembersByKey.get(key).push(t);
        });
      }
      collectionRows.forEach((rowEl) => {
        const key = rowEl.dataset.groupKey;
        const members = collectionMembersByKey?.get(key) || [];
        const playingHere = !!curId && members.some((t) => t.id === curId);
        rowEl.classList.toggle("playing", playingHere);
      });
      listEl.querySelectorAll(".collection-part-row").forEach((rowEl) => {
        const isCur = !!curId && rowEl.dataset.tid === curId;
        rowEl.classList.toggle("playing", isCur);
        const bar = rowEl.querySelector(".col-part-progress");
        if (!isCur) return;
        const curTrack = getCurrentTrack();
        const snap = getTrackProgressSnapshot(curTrack);
        const pct = snap.duration > 0
          ? Math.min(100, Math.max(0, (snap.currentTime / snap.duration) * 100))
          : 0;
        if (bar) bar.style.width = `${pct.toFixed(2)}%`;
        else if (pct > 0) {
          const span = document.createElement("span");
          span.className = "col-part-progress";
          span.style.width = `${pct.toFixed(2)}%`;
          rowEl.appendChild(span);
        }
      });
    }

    const artCard = $("artworkCard");
    if (artCard) artCard.classList.toggle("playing", playing);

    renderDock();
    updateQnButtonUI();
    updateVisualizerScheduling();
    if (state.queueDrawerOpen || (state.sheetOpen && state.sheetTab === "queue")) {
      renderQueueViews();
    }

    const cur = getCurrentTrack();
    syncDesktopTrayPlayback(cur?.title || "", cur?.artist || "", playing);
  }

  function syncFavoriteUI(tid, isFav) {
    $("countFav").textContent = state.tracks.filter((t) => t.favorite).length;
    if (state.currentTrackId === tid) {
      $("dockFavBtn").classList.toggle("active", !!isFav);
    }
    const listEl = $("trackList");
    if (listEl) {
      listEl.querySelectorAll(".track-row").forEach((row) => {
        if (row.dataset.tid === tid) {
          const btn = row.querySelector(".fav-btn");
          if (btn) btn.classList.toggle("active", !!isFav);
        }
      });
    }
  }

  function syncTrackRowBadges(tid) {
    const t = state.tracks.find((x) => x.id === tid);
    if (!t) return;
    const listEl = $("trackList");
    if (!listEl) return;
    const hasTrim = (t.trimStart || 0) > 0 || (t.trimEnd || 0) > 0;
    const isHiRes = (t.quality || "").toLowerCase().includes("flac");
    listEl.querySelectorAll(".track-row").forEach((row) => {
      if (row.dataset.tid !== tid) return;
      const badges = row.querySelector(".tr-badges");
      if (badges) {
        badges.innerHTML = `
          ${t.quality ? `<span class="q-tag${isHiRes ? " hires" : ""}">${escapeHtml(t.quality)}</span>` : ""}
          ${t.cached ? `<span class="q-tag offline">离线</span>` : ""}
          ${hasTrim ? `<span class="q-tag trim">掐头去尾</span>` : ""}
        `;
      }
    });
  }

  function refreshTrackDurationDom(tid) {
    if (!tid) return;
    const t = state.tracks.find((x) => x.id === tid);
    if (!t) return;
    const escaped = window.CSS?.escape ? window.CSS.escape(tid) : String(tid).replace(/["\\]/g, "\\$&");
    document.querySelectorAll(`.track-row[data-tid="${escaped}"] .tr-dur`).forEach((el) => {
      el.textContent = t.duration ? fmtTime(t.duration) : "--:--";
    });
  }

  function clearDropIndicators() {
    document.querySelectorAll(".drop-target, .drop-before, .drop-after")
      .forEach((el) => el.classList.remove("drop-target", "drop-before", "drop-after"));
  }

  function clearSelectionState() {
    state.multiSelectMode = false;
    state.selectedTrackIds = new Set();
    state.selectionAnchorId = null;
    updateSelectionUI();
  }

  function getSelectedTracks() {
    const visible = getVisibleTracksForPlayback();
    return visible.filter((t) => state.selectedTrackIds.has(t.id));
  }

  function updateSelectionUI() {
    const selecting = state.multiSelectMode || state.selectedTrackIds.size > 0;
    document.querySelectorAll("#trackList .track-row").forEach((row) => {
      const selected = state.selectedTrackIds.has(row.dataset.tid);
      row.classList.toggle("selectable", selecting);
      row.classList.toggle("selected", selected);
    });
    const unitsByKey = new Map();
    const collectionRows = document.querySelectorAll("#trackList .collection-row");
    if (collectionRows.length) {
      state.tracks.forEach((t) => {
        const key = collectionGroupKey(t);
        if (!key) return;
        if (!unitsByKey.has(key)) unitsByKey.set(key, []);
        unitsByKey.get(key).push(t.id);
      });
    }
    collectionRows.forEach((row) => {
      row.classList.toggle("selectable", selecting);
      const check = row.querySelector(".col-check");
      if (check) {
        const memberIds = unitsByKey.get(row.dataset.groupKey) || [];
        const selState = computeCollectionSelectionState(state.selectedTrackIds, memberIds);
        check.classList.remove("none", "partial", "all");
        check.classList.add(selState);
        check.setAttribute("aria-checked", selState === "all" ? "true" : selState === "partial" ? "mixed" : "false");
      }
    });
    document.querySelectorAll("#trackList .collection-part-row").forEach((row) => {
      const selected = state.selectedTrackIds.has(row.dataset.tid);
      row.classList.toggle("selectable", selecting);
      row.classList.toggle("selected", selected);
      const check = row.querySelector(".col-part-check");
      if (check) check.classList.toggle("on", selected);
    });
    const multiBtn = $("multiSelectBtn");
    if (multiBtn) {
      multiBtn.textContent = state.multiSelectMode ? "完成多选" : "多选";
      multiBtn.classList.toggle("active", state.multiSelectMode);
    }
    const bar = $("batchActionBar");
    if (!bar) return;
    const count = state.selectedTrackIds.size;
    if (!selecting || count === 0) {
      bar.style.display = "none";
      return;
    }
    bar.style.display = "flex";
    const visible = getVisibleTracksForPlayback();
    const allSelected = visible.length > 0 && visible.every((t) => state.selectedTrackIds.has(t.id));
    $("batchSelectedCount").textContent = `已选 ${count} 首`;
    $("batchSelectAllBtn").textContent = allSelected ? "取消全选" : "全选";
    $("batchRemoveBtn").textContent = state.view.startsWith("pl_") ? "移出歌单" : "从曲库删除";
    const hasSelected = getSelectedTracks().length > 0;
    ["batchAddPlaylistBtn", "batchAddQueueBtn", "batchFavoriteBtn", "batchRemoveBtn"].forEach((id) => {
      const btn = $(id);
      if (btn) btn.disabled = !hasSelected;
    });
  }

  function toggleTrackSelectionByClick(track, index, list, event) {
    if (!track) return;
    state.multiSelectMode = true;
    if (event.shiftKey && state.selectionAnchorId) {
      const anchorIdx = list.findIndex((t) => t.id === state.selectionAnchorId);
      if (anchorIdx >= 0) {
        const start = Math.min(anchorIdx, index);
        const end = Math.max(anchorIdx, index);
        const next = (event.ctrlKey || event.metaKey) ? new Set(state.selectedTrackIds) : new Set();
        for (let i = start; i <= end; i += 1) {
          if (list[i]) next.add(list[i].id);
        }
        state.selectedTrackIds = next;
      } else {
        state.selectedTrackIds.add(track.id);
        state.selectionAnchorId = track.id;
      }
    } else {
      if (state.selectedTrackIds.has(track.id)) state.selectedTrackIds.delete(track.id);
      else state.selectedTrackIds.add(track.id);
      state.selectionAnchorId = track.id;
    }
    updateSelectionUI();
  }

  function handleTrackRowDragStart(e, row, track) {
    if (state.renamingTrackId) {
      e.preventDefault();
      return;
    }
    const selectedVisible = getVisibleTracksForPlayback().filter((t) => state.selectedTrackIds.has(t.id));
    const useMulti = (state.multiSelectMode || state.selectedTrackIds.size > 0) &&
      state.selectedTrackIds.has(track.id) && selectedVisible.length > 0;
    const ids = useMulti ? selectedVisible.map((t) => t.id) : [track.id];
    trackDragPayload = { type: "tracks", trackIds: ids, sourceView: state.view };
    if (e.dataTransfer) {
      e.dataTransfer.effectAllowed = "copyMove";
      e.dataTransfer.setData("text/plain", ids.join(","));
    }
    row.classList.add("dragging");
  }

  function handleTrackRowDragEnd(row) {
    row.classList.remove("dragging", "drop-before", "drop-after");
    clearDropIndicators();
    trackDragPayload = null;
  }

  function handleTrackRowDragOver(e, row, track) {
    if (!trackDragPayload || trackDragPayload.type !== "tracks") return;
    if (!state.view.startsWith("pl_") || trackDragPayload.sourceView !== state.view) return;
    e.preventDefault();
    const rect = row.getBoundingClientRect();
    const after = e.clientY > rect.top + rect.height / 2;
    row.classList.toggle("drop-after", after);
    row.classList.toggle("drop-before", !after);
  }

  async function handleTrackRowDrop(e, row, track) {
    if (!trackDragPayload || trackDragPayload.type !== "tracks") return;
    if (!state.view.startsWith("pl_") || trackDragPayload.sourceView !== state.view) return;
    e.preventDefault();
    e.stopPropagation();
    const after = row.classList.contains("drop-after");
    const dragIds = trackDragPayload.trackIds.slice();
    row.classList.remove("drop-before", "drop-after");
    trackDragPayload = null;
    if (dragIds.length === 1 && dragIds[0] === track.id) return;
    const plId = state.view;
    const pl = state.playlists.find((p) => p.id === plId);
    if (!pl) return;
    const nextIds = reorderItemsByDrop(pl.trackIds, dragIds, track.id, after);
    if (nextIds.join("\u0000") === pl.trackIds.join("\u0000")) return;
    try {
      const res = await api(`/api/playlists/${plId}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ trackIds: nextIds }),
      });
      if (res?.playlist) Object.assign(pl, res.playlist);
      else pl.trackIds = nextIds;
      renderStage();
      showToast("已调整歌单曲目顺序");
    } catch (err) {
      showToast(`保存歌单顺序失败：${err.message}`);
    }
  }

  async function removeTrackFromCurrentPlaylist(track) {
    if (!track || !state.view.startsWith("pl_")) return false;
    const pl = state.playlists.find((p) => p.id === state.view);
    if (!pl) return false;
    const nextIds = pl.trackIds.filter((id) => id !== track.id);
    try {
      const res = await api(`/api/playlists/${pl.id}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ trackIds: nextIds }),
      });
      if (res?.playlist) Object.assign(pl, res.playlist);
      else pl.trackIds = nextIds;
      await loadLibrary();
      showToast(`已从歌单「${pl.name}」移出「${track.title}」`);
      return true;
    } catch (err) {
      showToast(`移出歌单失败：${err.message}`);
      return false;
    }
  }

  async function confirmDeleteTrack(track) {
    if (!track) return false;
    const ok = await confirmAction({
      title: "删除曲目",
      message: `确定从曲库永久删除「${track.title}」吗？${track.source === "local" ? "同时会删除已托管的本地音频副本与缓存。" : "如无其他章节共用，关联离线缓存也将一并清理。"}`,
      confirmText: "确认删除",
      danger: true,
    });
    if (!ok) return false;
    try {
      await api(`/api/tracks/${track.id}`, { method: "DELETE" });
      removeTrackFromQueue(track.id);
      clearSoloTrackProgress(track.id);
      await loadLibrary();
      showToast("已删除曲目");
      return true;
    } catch (err) {
      showToast(`删除失败：${err.message}`);
      return false;
    }
  }

  function appendTracksToQueueBatch(tracks, opts = {}) {
    const list = Array.isArray(tracks) ? tracks.filter(Boolean) : [];
    if (!list.length) return 0;
    if (!state.queue.length) {
      playTrackFromList(list, 0, { source: opts.source || getViewQueueSource() });
      return list.length;
    }
    list.forEach((t) => {
      state.queue.push(t);
      if (!state.originalQueue.some((x) => x && x.id === t.id)) {
        state.originalQueue.push(t);
      }
    });
    renderQueueViews();
    return list.length;
  }

  async function batchAddSelectedToPlaylist(pl) {
    const tracks = getSelectedTracks();
    if (!tracks.length || !pl) return;
    const ids = tracks.map((t) => t.id);
    const missing = ids.filter((id) => !pl.trackIds.includes(id));
    if (!missing.length) {
      showToast(`所选曲目已在歌单「${pl.name}」中`);
      return;
    }
    const nextIds = [...pl.trackIds, ...missing];
    try {
      const res = await api(`/api/playlists/${pl.id}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ trackIds: nextIds }),
      });
      if (res?.playlist) Object.assign(pl, res.playlist);
      else pl.trackIds = nextIds;
      clearSelectionState();
      await loadLibrary();
      renderAll();
      showToast(`已将 ${missing.length} 首加入歌单「${pl.name}」`);
    } catch (err) {
      showToast(`加入歌单失败：${err.message}`);
    }
  }

  async function batchFavoriteSelected() {
    const tracks = getSelectedTracks();
    if (!tracks.length) return;
    try {
      const targets = tracks.filter((t) => !t.favorite);
      await Promise.all(targets.map((t) => markTrackFavorite(t.id, true, false)));
      clearSelectionState();
      renderAll();
      showToast(`已收藏 ${tracks.length} 首曲目`);
    } catch (err) {
      showToast(`批量收藏失败：${err.message}`);
    }
  }

  async function batchRemoveSelected() {
    const tracks = getSelectedTracks();
    if (!tracks.length) return;
    if (state.view.startsWith("pl_")) {
      const pl = state.playlists.find((p) => p.id === state.view);
      if (!pl) return;
      const removeSet = new Set(tracks.map((t) => t.id));
      const nextIds = pl.trackIds.filter((id) => !removeSet.has(id));
      try {
        const res = await api(`/api/playlists/${pl.id}`, {
          method: "PATCH",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ trackIds: nextIds }),
        });
        if (res?.playlist) Object.assign(pl, res.playlist);
        else pl.trackIds = nextIds;
        clearSelectionState();
        await loadLibrary();
        renderAll();
        showToast(`已从歌单「${pl.name}」移出 ${tracks.length} 首曲目`);
      } catch (err) {
        showToast(`移出歌单失败：${err.message}`);
      }
      return;
    }
    const ok = await confirmAction({
      title: `删除 ${tracks.length} 首曲目`,
      message: `确定从曲库永久删除已选的 ${tracks.length} 首曲目吗？此操作会同步影响相关歌单。`,
      confirmText: "确认删除",
      danger: true,
    });
    if (!ok) return;
    let deletedCount = 0;
    try {
      for (const t of tracks) {
        await api(`/api/tracks/${t.id}`, { method: "DELETE" });
        removeTrackFromQueue(t.id);
        clearSoloTrackProgress(t.id);
        deletedCount += 1;
      }
      clearSelectionState();
      showToast(`已从曲库删除 ${deletedCount} 首曲目`);
    } catch (err) {
      showToast(deletedCount > 0 ? `已删除 ${deletedCount} 首，部分删除失败：${err.message}` : `批量删除失败：${err.message}`);
    } finally {
      await loadLibrary();
      renderAll();
    }
  }

  // ===================== Batch C4: Collection Row Rendering =====================

  function focusAdjacentLibraryRow(currentEl, direction) {
    const listEl = $("trackList");
    if (!listEl || !currentEl) return;
    const rows = Array.from(listEl.querySelectorAll(".track-row, .collection-head, .collection-part-row"));
    const pos = rows.indexOf(currentEl);
    if (pos < 0) return;
    const next = rows[pos + direction];
    if (next) {
      next.focus();
      next.scrollIntoView({ block: "nearest" });
    }
  }

  function collectionCoverStackHtml(unit) {
    const coverProxy = unit?.coverProxy || "";
    return `
      <div class="col-cover-stack${coverProxy ? "" : " is-fallback"}" aria-hidden="true">
        <span class="col-cover-sheet col-cover-sheet-2"></span>
        <span class="col-cover-sheet col-cover-sheet-1"></span>
        <span class="col-cover-face cover-box${coverProxy ? "" : " is-fallback"}">
          ${coverProxy ? renderScopedImgTag(coverProxy, { loading: "lazy" }) : ""}
          <span class="cover-fallback" aria-hidden="true">${MUSIC_NOTE_FALLBACK_SVG}</span>
        </span>
        <span class="col-cover-badge">${unit.totalCount} 集</span>
      </div>
    `;
  }

  function collectionSubtitleHtml(unit) {
    const resumeLine = formatCollectionResumeLine(unit.resume);
    const parts = [
      escapeHtml(unit.artist || "未知 UP 主"),
      `共 ${unit.totalCount} 集`,
      resumeLine
        ? `<span class="col-resume">${escapeHtml(resumeLine)}</span>`
        : escapeHtml(formatCollectionDuration(unit.aggregate.duration)),
    ];
    if (unit.matchedCount < unit.totalCount) {
      parts.splice(2, 0, `命中 ${unit.matchedCount} / 共 ${unit.totalCount} 集`);
    }
    return parts.join(" · ");
  }

  function collectionPlayLabel(unit) {
    const resume = unit.resume;
    if (resume && resume.hasProgress && !resume.finished && resume.lastPage > 0) {
      return `继续播放 P${resume.lastPage}`;
    }
    return "从 P1 播放";
  }

  function buildCollectionRow(unit, opts = {}) {
    // 搜索命中组内部分分 P 时自动临时展开（允许用户手动折叠覆盖）。
    const expanded = isCollectionRowExpanded(unit);
    const selecting = state.multiSelectMode || state.selectedTrackIds.size > 0;
    const selectionState = computeCollectionSelectionState(
      state.selectedTrackIds,
      unit.members.map((t) => t.id),
    );
    const playingHere = unit.members.some((t) => t.id === state.currentTrackId);
    const wrap = document.createElement("div");
    wrap.className = `collection-row${expanded ? " expanded" : ""}${playingHere ? " playing" : ""}${selecting ? " selectable" : ""}`;
    wrap.dataset.groupKey = unit.groupKey;

    const playLabel = collectionPlayLabel(unit);
    const head = document.createElement("div");
    head.className = "collection-head";
    head.tabIndex = 0;
    head.setAttribute("role", "button");
    head.setAttribute("aria-expanded", String(expanded));
    head.setAttribute("aria-label", `${unit.title}，共 ${unit.totalCount} 集，${expanded ? "收起" : "展开"}`);
    head.innerHTML = `
      <span class="col-check ${selectionState}" role="checkbox" aria-checked="${selectionState === "all" ? "true" : selectionState === "partial" ? "mixed" : "false"}" tabindex="0" aria-label="选择整个合集"></span>
      ${collectionCoverStackHtml(unit)}
      <div class="col-text">
        <div class="col-title-row">
          <span class="col-title" title="${escapeHtml(unit.title)}">${escapeHtml(unit.title)}</span>
          ${unit.partial ? `<span class="col-match-pill">命中 ${unit.matchedCount} 集</span>` : ""}
        </div>
        <div class="col-sub">${collectionSubtitleHtml(unit)}</div>
      </div>
      <div class="col-ops">
        <button class="col-play-btn" type="button" data-colact="resume" title="${escapeHtml(playLabel)}">
          <svg viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><path d="M6.4 4.3a1 1 0 0 1 1.5-.86l8.5 5.2a1 1 0 0 1 0 1.72l-8.5 5.2a1 1 0 0 1-1.5-.86V4.3Z"/></svg>
          <span>${escapeHtml(playLabel)}</span>
        </button>
        <button class="tiny-icon-btn col-toggle-btn" type="button" data-colact="toggle" title="${expanded ? "收起合集" : "展开合集"}" aria-label="${expanded ? "收起合集" : "展开合集"}">
          <svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><path d="m5.5 8 4.5 4.5L14.5 8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/></svg>
        </button>
        <button class="tiny-icon-btn" type="button" data-colact="more" title="更多合集操作" aria-label="更多合集操作">
          <svg viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><circle cx="5" cy="10" r="1.4"/><circle cx="10" cy="10" r="1.4"/><circle cx="15" cy="10" r="1.4"/></svg>
        </button>
      </div>
    `;

    head.onclick = (e) => {
      const act = e.target.closest("[data-colact]");
      if (act) {
        e.stopPropagation();
        const cmd = act.dataset.colact;
        if (cmd === "resume") playCollection(unit);
        else if (cmd === "toggle") toggleCollectionExpanded(unit.groupKey);
        else if (cmd === "more") openCollectionContextMenu(e, unit);
        return;
      }
      if (e.target.closest(".col-check")) {
        e.stopPropagation();
        toggleCollectionSelection(unit);
        return;
      }
      if (state.multiSelectMode || e.ctrlKey || e.metaKey || e.shiftKey) {
        e.preventDefault();
        toggleCollectionSelection(unit);
        return;
      }
      toggleCollectionExpanded(unit.groupKey);
    };
    head.onkeydown = (e) => {
      if (e.target !== head) return;
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault();
        focusAdjacentLibraryRow(head, e.key === "ArrowDown" ? 1 : -1);
        return;
      }
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        toggleCollectionExpanded(unit.groupKey);
      }
    };
    head.oncontextmenu = (e) => {
      e.preventDefault();
      openCollectionContextMenu(e, unit);
    };
    wrap.appendChild(head);

    if (expanded) wrap.appendChild(buildCollectionPanel(unit, opts));
    return wrap;
  }

  function renderCollectionPartRows(panel, unit) {
    const existing = panel.querySelector(".col-part-list, .col-part-empty");
    if (existing) existing.remove();
    const filterLower = (state.collectionPartFilter[unit.groupKey] || "").trim().toLowerCase();
    const visibleMembers = filterLower
      ? unit.members.filter((t) => String(t.title || "").toLowerCase().includes(filterLower))
      : unit.members;
    if (!visibleMembers.length) {
      const empty = document.createElement("div");
      empty.className = "col-part-empty";
      empty.textContent = "没有匹配的分 P";
      panel.appendChild(empty);
      return;
    }
    const list = document.createElement("div");
    list.className = "col-part-list";
    visibleMembers.forEach((track, idx) => {
      list.appendChild(buildCollectionPartRow(unit, track, idx, visibleMembers));
    });
    panel.appendChild(list);
  }

  function buildCollectionPanel(unit, opts = {}) {
    const panel = document.createElement("div");
    panel.className = "collection-panel";
    const resumeLabel = collectionPlayLabel(unit);
    const showPartSearch = unit.members.length >= COLLECTION_PART_SEARCH_MIN;
    const filterText = (state.collectionPartFilter[unit.groupKey] || "").trim();

    const bar = document.createElement("div");
    bar.className = "col-control-bar";
    bar.innerHTML = `
      <button class="col-ctrl primary" type="button" data-colact="resume" title="${escapeHtml(resumeLabel)}">
        <svg viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><path d="M6.4 4.3a1 1 0 0 1 1.5-.86l8.5 5.2a1 1 0 0 1 0 1.72l-8.5 5.2a1 1 0 0 1-1.5-.86V4.3Z"/></svg>
        <span>${escapeHtml(resumeLabel)}</span>
      </button>
      <button class="col-ctrl" type="button" data-colact="order" title="切换合集正序 / 倒序">
        <span>⇅ ${unit.reverse ? "倒序" : "正序"}</span>
      </button>
      <button class="col-ctrl" type="button" data-colact="locate" title="定位当前播放分 P">◎ 定位当前</button>
      ${showPartSearch ? `
        <label class="col-part-search">
          <svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><circle cx="9" cy="9" r="5.2" stroke="currentColor" stroke-width="1.6"/><path d="m13.2 13.2 3 3" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>
          <input type="text" data-colpartfilter value="${escapeHtml(filterText)}" placeholder="搜分 P" aria-label="搜索本合集分 P" />
        </label>
      ` : ""}
      <button class="tiny-icon-btn" type="button" data-colact="more" title="更多合集操作" aria-label="更多合集操作">
        <svg viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><circle cx="5" cy="10" r="1.4"/><circle cx="10" cy="10" r="1.4"/><circle cx="15" cy="10" r="1.4"/></svg>
      </button>
    `;
    bar.onclick = (e) => {
      const act = e.target.closest("[data-colact]");
      if (!act) return;
      e.stopPropagation();
      const cmd = act.dataset.colact;
      if (cmd === "resume") playCollection(unit);
      else if (cmd === "order") toggleCollectionOrder(unit.groupKey);
      else if (cmd === "locate") locateCurrentCollectionPart();
      else if (cmd === "more") openCollectionContextMenu(e, unit);
    };
    const filterInput = bar.querySelector("[data-colpartfilter]");
    if (filterInput) {
      let composing = false;
      filterInput.onclick = (e) => e.stopPropagation();
      filterInput.addEventListener("compositionstart", () => { composing = true; });
      filterInput.addEventListener("compositionend", (e) => {
        composing = false;
        state.collectionPartFilter[unit.groupKey] = e.target.value;
        renderCollectionPartRows(panel, unit);
      });
      filterInput.oninput = (e) => {
        if (composing || e.isComposing) return;
        state.collectionPartFilter[unit.groupKey] = e.target.value;
        renderCollectionPartRows(panel, unit);
      };
    }
    panel.appendChild(bar);

    if (unit.partial) {
      const showAll = document.createElement("button");
      showAll.type = "button";
      showAll.className = "col-show-all";
      showAll.textContent = `显示全部 ${unit.totalCount} 集`;
      showAll.onclick = (e) => {
        e.stopPropagation();
        // 保留搜索上下文，仅让该合集恢复整集展示（再次点击可收回）。
        state.collectionShowAll.add(unit.groupKey);
        renderStage();
      };
      panel.appendChild(showAll);
    }

    renderCollectionPartRows(panel, unit);
    return panel;
  }

  function buildCollectionPartRow(unit, track, idx, visibleMembers) {
    const isCur = track.id === state.currentTrackId;
    const selecting = state.multiSelectMode || state.selectedTrackIds.size > 0;
    const isSelected = state.selectedTrackIds.has(track.id);
    const progress = state.collectionProgress[unit.groupKey];
    let pct = 0;
    if (isCur) {
      const snap = getTrackProgressSnapshot(track);
      if (snap.duration > 0) {
        pct = Math.min(100, Math.max(0, (snap.currentTime / snap.duration) * 100));
      }
    } else if (progress && progress.lastTrackId === track.id && progress.lastDurationSec > 0) {
      pct = Math.min(100, Math.max(0, (progress.lastPositionSec / progress.lastDurationSec) * 100));
    }

    const row = document.createElement("div");
    row.className = `collection-part-row${isCur ? " playing" : ""}${isSelected ? " selected" : ""}${selecting ? " selectable" : ""}`;
    row.dataset.tid = track.id;
    row.dataset.idx = String(idx);
    row.tabIndex = 0;
    row.setAttribute("role", "button");
    row.setAttribute("aria-label", `${formatCollectionPartLabel(track.page)} ${track.title}`);
    row.innerHTML = `
      <span class="col-part-idx">${formatCollectionPartLabel(track.page)}</span>
      <span class="col-part-check ${isSelected ? "on" : ""}" aria-hidden="true"></span>
      <span class="col-part-title" title="${escapeHtml(track.title)}">${escapeHtml(track.title)}</span>
      <span class="col-part-dur">${track.duration ? fmtTime(track.duration) : "--:--"}</span>
      <button class="tiny-icon-btn col-part-more" type="button" data-partact="more" title="更多分 P 操作" aria-label="更多分 P 操作">
        <svg viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><circle cx="5" cy="10" r="1.4"/><circle cx="10" cy="10" r="1.4"/><circle cx="15" cy="10" r="1.4"/></svg>
      </button>
      ${pct > 0 ? `<span class="col-part-progress" style="width:${pct.toFixed(2)}%"></span>` : ""}
    `;
    const memberList = Array.isArray(visibleMembers) ? visibleMembers : unit.members;
    row.onclick = (e) => {
      const act = e.target.closest("[data-partact]");
      if (act) {
        e.stopPropagation();
        openTrackContextMenu(e, track);
        return;
      }
      if (state.multiSelectMode || e.ctrlKey || e.metaKey || e.shiftKey) {
        e.preventDefault();
        toggleTrackSelectionByClick(track, idx, memberList, e);
        return;
      }
      playCollectionPart(unit, track);
    };
    row.onkeydown = (e) => {
      if (e.target !== row) return;
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault();
        focusAdjacentLibraryRow(row, e.key === "ArrowDown" ? 1 : -1);
        return;
      }
      if (e.key === "F2") {
        e.preventDefault();
        startInlineRename(row, track);
        return;
      }
      if (e.key === "Delete") {
        e.preventDefault();
        confirmDeleteTrack(track);
        return;
      }
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        if (state.multiSelectMode || e.ctrlKey || e.metaKey || e.shiftKey) {
          toggleTrackSelectionByClick(track, idx, memberList, e);
        } else {
          playCollectionPart(unit, track);
        }
      }
    };
    row.oncontextmenu = (e) => {
      e.preventDefault();
      openTrackContextMenu(e, track);
    };
    return row;
  }

  function toggleCollectionSelection(unit) {
    if (!unit) return;
    const ids = unit.members.map((t) => t.id);
    const current = computeCollectionSelectionState(state.selectedTrackIds, ids);
    state.multiSelectMode = true;
    if (current === "all") ids.forEach((id) => state.selectedTrackIds.delete(id));
    else ids.forEach((id) => state.selectedTrackIds.add(id));
    updateSelectionUI();
  }

  function renderFeaturedShelf(units) {
    const shelfEl = $("featuredShelf");
    const grid = $("featuredGrid");
    if (!shelfEl || !grid) return;
    const entries = buildFeaturedShelfEntries(units, 4);
    if (!entries.length) {
      shelfEl.style.display = "none";
      return;
    }
    shelfEl.style.display = "block";
    grid.style.display = state.featuredCollapsed ? "none" : "grid";
    grid.innerHTML = "";
    entries.forEach((unit) => {
      const isCollection = unit.type === "collection";
      const track = isCollection ? null : unit.track;
      const title = isCollection ? unit.title : track.title;
      const coverProxy = isCollection ? unit.coverProxy : track.coverProxy;
      const isCur = isCollection
        ? unit.members.some((t) => t.id === state.currentTrackId)
        : track.id === state.currentTrackId;
      const card = document.createElement("div");
      card.className = `art-card${isCur ? " playing" : ""}${isCollection ? " is-collection" : ""}`;
      card.dataset.tid = isCollection ? unit.groupKey : track.id;
      card.tabIndex = 0;
      card.setAttribute("role", "button");
      card.setAttribute("aria-label", isCollection ? `播放合集 ${title}` : `播放 ${title}`);
      const subLeft = isCollection ? (unit.artist || "未知 UP 主") : track.artist;
      const subRight = isCollection
        ? `${unit.totalCount} 集 · ${formatCollectionDuration(unit.aggregate.duration)}`
        : (track.duration ? fmtTime(track.duration) : "");
      card.innerHTML = `
        <div class="art-card-img-wrap cover-box${coverProxy ? "" : " is-fallback"}">
          ${coverProxy ? renderScopedImgTag(coverProxy, { loading: "lazy" }) : ""}
          <span class="cover-fallback" aria-hidden="true">${MUSIC_NOTE_FALLBACK_SVG}</span>
          ${isCollection ? `<span class="art-card-badge">${unit.totalCount} 集</span>` : ""}
          <div class="art-card-play" aria-hidden="true">
            <svg viewBox="0 0 20 20" fill="currentColor"><path d="M6.4 4.3a1 1 0 0 1 1.5-.86l8.5 5.2a1 1 0 0 1 0 1.72l-8.5 5.2a1 1 0 0 1-1.5-.86V4.3Z"/></svg>
          </div>
        </div>
        <div class="art-card-meta">
          <div class="art-card-title">${escapeHtml(title)}</div>
          <div class="art-card-sub">
            <span>${escapeHtml(subLeft)}</span>
            <span>${escapeHtml(subRight)}</span>
          </div>
        </div>
      `;
      card.onclick = () => {
        if (isCollection) {
          playCollection(unit);
          return;
        }
        const visible = getVisibleTracksForPlayback();
        const idx = visible.findIndex((t) => t.id === track.id);
        playTrackFromList(visible, idx >= 0 ? idx : 0);
      };
      card.onkeydown = (e) => {
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          card.click();
        }
      };
      card.oncontextmenu = (e) => {
        e.preventDefault();
        if (isCollection) openCollectionContextMenu(e, unit);
        else openTrackContextMenu(e, track);
      };
      grid.appendChild(card);
    });
    if (typeof hydrateScopedMediaImages === "function") hydrateScopedMediaImages(grid);
  }

  /** 全库合集数量（用于「全部 / 仅合集」筛选入口的显隐）。 */
  function countLibraryCollections(allTracks, progress = {}) {
    const list = (Array.isArray(allTracks) ? allTracks : []).filter(Boolean);
    const counts = new Map();
    list.forEach((track) => {
      const key = collectionGroupKey(track);
      if (!key) return;
      counts.set(key, (counts.get(key) || 0) + 1);
    });
    let total = 0;
    counts.forEach((count) => {
      if (count >= COLLECTION_MIN_GROUP_SIZE) total += 1;
    });
    return total;
  }

  /** 头部减负：空库才显示 `stage-top-actions`；有合集时露出「全部 / 仅合集」轻量筛选。 */
  function syncLibraryViewToolbar(collectionCount) {
    const topActions = document.querySelector(".stage-top-actions");
    if (topActions) {
      const isLibraryView = !state.view.startsWith("pl_") &&
        state.view !== "recommend" && state.view !== "bili_search" && state.view !== "bili_fav";
      const showTopActions = isLibraryView && state.tracks.length === 0;
      topActions.style.display = showTopActions ? "flex" : "none";
    }
    const filterWrap = $("libraryViewFilter");
    if (filterWrap) {
      const hasCollections = collectionCount > 0;
      filterWrap.style.display = hasCollections ? "inline-flex" : "none";
      filterWrap.querySelectorAll("[data-collectionfilter]").forEach((btn) => {
        const onlyCollections = btn.dataset.collectionfilter === "collections";
        btn.classList.toggle("active", onlyCollections === !!state.collectionOnly);
        btn.setAttribute("aria-pressed", String(onlyCollections === !!state.collectionOnly));
      });
    }
  }

  // ===================== Batch C4: Collection Context Menu =====================

  async function renameCollection(unit) {
    if (!unit) return;
    const next = await promptAction({
      title: "重命名合集",
      message: `将批量写入 ${unit.members.length} 个分 P 的专辑名`,
      value: unit.title || "",
      placeholder: "请输入新的合集名称…",
      confirmText: "保存",
    });
    if (next == null) return;
    const name = String(next).trim();
    if (!name) return showToast("合集名称不能为空");
    if (name === unit.title) return;
    let updatedCount = 0;
    try {
      for (const track of unit.members) {
        await api(`/api/tracks/${track.id}`, {
          method: "PATCH",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ album: name }),
        });
        updatedCount += 1;
      }
      showToast(`已重命名合集：${name}`);
    } catch (err) {
      showToast(updatedCount > 0 ? `已更新 ${updatedCount} 集，部分失败：${err.message}` : `重命名合集失败：${err.message}`);
    } finally {
      await loadLibrary();
    }
  }

  async function deleteCollection(unit) {
    if (!unit) return;
    const ok = await confirmAction({
      title: "删除整个合集",
      message: `确定从曲库永久删除合集「${unit.title}」的全部 ${unit.members.length} 个分 P 吗？此操作会同步影响相关歌单，且不可撤销。`,
      confirmText: "确认删除整集",
      danger: true,
    });
    if (!ok) return;
    let deletedCount = 0;
    try {
      for (const track of unit.members) {
        await api(`/api/tracks/${track.id}`, { method: "DELETE" });
        removeTrackFromQueue(track.id);
        clearSoloTrackProgress(track.id);
        deletedCount += 1;
      }
      delete state.collectionProgress[unit.groupKey];
      persistCollectionProgress();
      state.expandedCollections.delete(unit.groupKey);
      state.collapsedCollections.delete(unit.groupKey);
      showToast(`已从曲库删除合集「${unit.title}」`);
    } catch (err) {
      showToast(deletedCount > 0 ? `已删除 ${deletedCount} 集，部分失败：${err.message}` : `删除合集失败：${err.message}`);
    } finally {
      await loadLibrary();
    }
  }

  function addCollectionToQueue(unit) {
    if (!unit) return;
    const count = appendTracksToQueueBatch(unit.members, {
      source: { type: "collection", id: unit.groupKey, label: `合集：${unit.title}` },
    });
    showToast(count > 0 ? `已把合集「${unit.title}」${count} 集加入队列` : "未加入新曲目");
  }

  function openCollectionContextMenu(e, unit) {
    if (!unit) return;
    const menu = $("ctxMenu");
    const plItems = state.playlists
      .map((p) => `<button class="ctx-item" type="button" data-colpl="${escapeHtml(p.id)}">整集加入歌单：${escapeHtml(p.name)}</button>`)
      .join("");
    const bvid = unit.bvid || "";
    menu.innerHTML = `
      <div class="ctx-label">${escapeHtml(unit.title)} · 共 ${unit.totalCount} 集</div>
      <button class="ctx-item" type="button" data-ccmd="resume">继续播放 ${unit.resume?.hasProgress && !unit.resume.finished ? `P${unit.resume.lastPage}` : "（从 P1）"}</button>
      <button class="ctx-item" type="button" data-ccmd="fromFirst">从 P1 播放</button>
      <div class="ctx-sep"></div>
      <button class="ctx-item" type="button" data-ccmd="queue">整集加入队列</button>
      ${plItems ? `<div class="ctx-sep"></div>${plItems}` : ""}
      <div class="ctx-sep"></div>
      ${bvid ? `<button class="ctx-item" type="button" data-ccmd="refill">检查并补齐分 P…</button>` : ""}
      <button class="ctx-item" type="button" data-ccmd="rename">重命名合集…</button>
      <div class="ctx-sep"></div>
      <button class="ctx-item danger" type="button" data-ccmd="delete">从曲库删除整个合集</button>
    `;
    const anchorX = e.clientX;
    const anchorY = e.clientY;
    positionContextMenu(menu, anchorX, anchorY);
    menu.onclick = async (ev) => {
      const btn = ev.target.closest("button[data-ccmd], button[data-colpl]");
      if (!btn) return;
      menu.style.display = "none";
      if (btn.dataset.colpl) {
        await addTrackIdsToPlaylist(btn.dataset.colpl, unit.members.map((t) => t.id));
        return;
      }
      const cmd = btn.dataset.ccmd;
      if (cmd === "resume") playCollection(unit);
      else if (cmd === "fromFirst") playCollection(unit, { fromFirst: true });
      else if (cmd === "queue") addCollectionToQueue(unit);
      else if (cmd === "refill") openImportModal(bvid, { libraryBvid: bvid });
      else if (cmd === "rename") await renameCollection(unit);
      else if (cmd === "delete") await deleteCollection(unit);
    };
  }

  function renderStage() {
    const isRec = state.view === "recommend";
    const isRemoteSearch = state.view === "bili_search";
    const isFav = state.view === "bili_fav";
    const isDiscover = isRec || isRemoteSearch || isFav;
    $("recommendSection").classList.toggle("fav-feed", isFav);
    $("headerControls").style.display = isDiscover ? "none" : "flex";
    $("favControls").style.display = isFav ? "flex" : "none";
    const hasCollectedFavs = state.favFolders.some((f) => !!f.kind);
    if ($("favCategoryBar")) {
      $("favCategoryBar").style.display = isFav && hasCollectedFavs ? "flex" : "none";
    }
    $("favStrip").style.display = isFav && state.favFolders.length ? "flex" : "none";
    $("favBatchBar").style.display = isFav && state.favSelectMode ? "flex" : "none";
    $("recommendControls").style.display = isRec ? "flex" : "none";
    $("searchSortControls").style.display = isRemoteSearch ? "flex" : "none";
    $("upStrip").style.display = (isRec && state.recMode === "ups") ? "flex" : "none";
    $("recommendSection").style.display = isDiscover ? "block" : "none";
    const filterBar = $("filterStatusBar");
    if (filterBar) filterBar.style.display = "none";
    const loadMoreBtn = $("recommendLoadMoreBtn");
    const sortSelect = $("librarySortSelect");
    if (sortSelect) sortSelect.value = state.sortOrder;
    const multiBtn = $("multiSelectBtn");
    if (multiBtn) {
      multiBtn.textContent = state.multiSelectMode ? "完成多选" : "多选";
      multiBtn.classList.toggle("active", state.multiSelectMode);
    }
    updateSelectionUI();

    if (isDiscover) {
      syncLibraryViewToolbar(0);
      $("emptyState").style.display = "none";
      $("featuredShelf").style.display = "none";
      $("tracksSection").style.display = "none";
    }
    if (isFav) return renderFavView();

    if (isRemoteSearch) {
      const orderNames = { totalrank: "综合排序", click: "最多播放", dm: "最多弹幕", stow: "最多收藏" };
      const orderLabel = orderNames[state.searchRemoteOrder] || "综合排序";
      $("heroKicker").textContent = "B 站音乐检索";
      $("heroTitle").textContent = `搜 B 站：${state.searchQueryRemote}`;
      $("heroSub").textContent = state.searchRemoteOrder === "totalrank"
        ? `优先检索精选 UP 主曲库并合并全站音乐分区（${orderLabel} · 共 ${state.searchRemoteItems.length} 首）`
        : `全站音乐分区按「${orderLabel}」精准排序（共 ${state.searchRemoteItems.length} 首）`;
      renderCardsIntoRecommendGrid(state.searchRemoteItems, "正在优先检索精选 UP 与全站音乐…");
      if (loadMoreBtn) {
        loadMoreBtn.style.display = state.searchRemoteItems.length ? "inline-flex" : "none";
        loadMoreBtn.disabled = state.recLoading || !state.searchRemoteHasMore;
        loadMoreBtn.textContent = state.recLoading
          ? "加载中…"
          : (state.searchRemoteHasMore ? "加载更多" : "已加载全部");
      }
      return;
    }

    if (isRec) {
      const modeNames = {
        ups: "精选 UP 音乐聚合",
        for_you: "为你推荐",
        hires: "Hi-Res 无损单曲",
        vocal: "神仙翻唱 · ACG",
        mix: "循环长歌单",
      };
      $("heroKicker").textContent = state.recMode === "ups" ? "精选创作者" : "发现好音乐";
      $("heroTitle").textContent = modeNames[state.recMode] || "精选 UP 音乐聚合";
      $("heroSub").textContent = state.recMode === "ups"
        ? "已聚合 VV音乐局、JLRS-jayfm 等精选 UP · 搜歌时也会自动置顶优先展示"
        : state.recMode === "mix"
          ? "适合挂机循环的精选长歌单 · 导入后可在右键菜单尝试按简介时间轴拆成单曲"
          : "已自动过滤 1 分钟内整活短视频与盘点大杂烩 · 只留纯正音乐";
      if (state.recMode === "ups") renderUpPills();
      renderCardsIntoRecommendGrid(state.recItems, "正在拉取音乐流…");
      if (loadMoreBtn) {
        loadMoreBtn.style.display = state.recItems.length ? "inline-flex" : "none";
        loadMoreBtn.disabled = state.recLoading || !state.recHasMore;
        loadMoreBtn.textContent = state.recLoading
          ? "加载中…"
          : (state.recHasMore ? "加载更多" : "已加载全部");
      }
      return;
    }

    const list = getVisibleTracks();
    const units = getLibraryUnits();
    // 「全部 / 仅合集」筛选入口只看全库是否存在合集，不受当前视图与筛选影响。
    const libraryCollectionCount = isCollectionLibraryView(state.view)
      ? countLibraryCollections(state.tracks, state.collectionProgress)
      : 0;
    const collectionCount = units.filter((u) => u.type === "collection").length;
    const isPlaylist = state.view.startsWith("pl_");
    const pl = isPlaylist ? state.playlists.find((p) => p.id === state.view) : null;
    ["heroPlayAllBtn", "heroShuffleBtn", "multiSelectBtn"].forEach((id) => {
      const btn = $(id);
      if (btn) btn.disabled = list.length === 0;
    });

    let kicker = "我的曲库";
    let title = "全部音乐";
    if (state.view === "favorites") { kicker = "私人收藏"; title = "我喜欢"; }
    else if (state.view === "cached") { kicker = "离线就绪"; title = "离线已缓存"; }
    else if (pl) { kicker = "自定义歌单"; title = pl.name; }

    $("heroKicker").textContent = kicker;
    $("heroTitle").textContent = title;
    $("heroSub").textContent = formatLibraryHeroSub(list, collectionCount);
    // 仅在合集筛选下且已无合集时，自动退回「全部」，避免出现空列表死角。
    if (state.collectionOnly && libraryCollectionCount === 0) state.collectionOnly = false;
    syncLibraryViewToolbar(libraryCollectionCount);
    const plModeWrap = $("heroPlaylistModeWrap");
    const plModeSel = $("heroPlaylistDefaultMode");
    if (plModeWrap && plModeSel) {
      if (isPlaylist && pl) {
        plModeWrap.style.display = "inline-flex";
        plModeSel.value = normalizePlaylistDefaultPlayMode(pl.defaultPlayMode);
      } else {
        plModeWrap.style.display = "none";
      }
    }
    const renameBtn = $("heroRenamePlaylistBtn");
    if (renameBtn) renameBtn.style.display = isPlaylist ? "inline-flex" : "none";
    $("heroDeletePlaylistBtn").style.display = isPlaylist ? "inline-flex" : "none";

    const kw = state.search.trim();
    const isFilterKeyword = !!kw && !looksLikeVideoInput(kw);
    if (filterBar) {
      filterBar.style.display = isFilterKeyword ? "flex" : "none";
      if (isFilterKeyword && $("filterStatusText")) {
        $("filterStatusText").textContent = `当前筛选：「${kw}」 · ${list.length} 首匹配`;
      }
    }

    const emptyEl = $("emptyState");
    const shelfEl = $("featuredShelf");
    const tracksSec = $("tracksSection");

    if (list.length === 0 && !state.search.trim()) {
      const isAllLibrary = state.view === "all";
      const showOnboardingHero = isAllLibrary && state.tracks.length === 0;
      if (showOnboardingHero) {
        emptyEl.style.display = "flex";
        shelfEl.style.display = "none";
        tracksSec.style.display = "none";
        // 空库时恢复顶部导入引导（有曲目后自动隐藏释放空间）。
        syncLibraryViewToolbar(libraryCollectionCount);
        return;
      }
      emptyEl.style.display = "none";
      shelfEl.style.display = "none";
      tracksSec.style.display = "block";
      $("tracksSectionLabel").style.display = "none";
      let emptyTitle = "这里还没有曲目";
      let emptyDesc = "";
      if (isPlaylist && pl) {
        emptyTitle = `歌单「${pl.name}」还没有曲目`;
        emptyDesc = "在曲库中多选曲目后点「加入歌单」，或把歌曲拖到左侧歌单即可加入。";
      } else if (state.view === "favorites") {
        emptyTitle = "还没有喜欢的歌曲";
        emptyDesc = "点击曲目右侧的 ♥ 即可加入「我喜欢」。";
      } else if (state.view === "cached") {
        emptyTitle = "还没有离线缓存的曲目";
        emptyDesc = "播放过的曲目会自动缓存，也可在设置中调整缓存上限。";
      }
      $("trackList").innerHTML = `
        <div class="search-empty-box library-empty-state">
          <div class="library-empty-title">${escapeHtml(emptyTitle)}</div>
          <div class="library-empty-desc">${escapeHtml(emptyDesc)}</div>
        </div>
      `;
      syncLibraryViewToolbar(libraryCollectionCount);
      return;
    }

    emptyEl.style.display = "none";
    tracksSec.style.display = "block";

    // 「仅合集」筛选下没有匹配合集时的轻量空态。
    if (state.collectionOnly && units.length === 0 && !state.search.trim()) {
      shelfEl.style.display = "none";
      $("tracksSectionLabel").style.display = "none";
      $("trackList").innerHTML = `
        <div class="search-empty-box">
          <div>当前视图中没有合集</div>
          <div class="search-empty-actions">
            <button class="pill-action glass pill-sm" id="showAllTracksBtn">查看全部曲目</button>
          </div>
        </div>
      `;
      const showAllBtn = $("showAllTracksBtn");
      if (showAllBtn) {
        showAllBtn.onclick = () => {
          state.collectionOnly = false;
          renderStage();
        };
      }
      return;
    }

    // Empty local filter result feedback
    if (list.length === 0 && state.search.trim()) {
      shelfEl.style.display = "none";
      $("tracksSectionLabel").style.display = "none";
      const listEl = $("trackList");
      const keyword = state.search.trim();
      listEl.innerHTML = `
        <div class="search-empty-box">
          <div>本地曲库中未找到匹配「${escapeHtml(keyword)}」的曲目</div>
          <div class="search-empty-actions">
            <button class="pill-action glass pill-sm" id="clearLocalSearchBtn">清空筛选</button>
            <button class="pill-action primary pill-sm" id="searchRemoteFromEmptyBtn">去 B 站搜索「${escapeHtml(keyword)}」</button>
          </div>
        </div>
      `;
      const clearBtn = $("clearLocalSearchBtn");
      const remoteBtn = $("searchRemoteFromEmptyBtn");
      if (clearBtn) {
        clearBtn.onclick = () => {
          state.search = "";
          $("quickInput").value = "";
          renderStage();
        };
      }
      if (remoteBtn) {
        remoteBtn.onclick = () => searchBilibiliMusic(keyword);
      }
      return;
    }

    // Show 16:9 Featured Art Cards Shelf only in "all" library view, with remembered collapse.
    // Batch C4: 按分组后的展示单元取前 4 项，合集整体只占 1 个位置，消除同封面霸屏。
    const showFeatured = state.view === "all" && state.tracks.length > 2 && units.length > 0 && !state.search.trim();
    const featuredToggle = $("featuredToggleBtn");
    if (featuredToggle) {
      featuredToggle.textContent = state.featuredCollapsed ? "展开" : "收起";
      featuredToggle.setAttribute("aria-expanded", String(!state.featuredCollapsed));
    }
    if (showFeatured) {
      $("tracksSectionLabel").style.display = "block";
      renderFeaturedShelf(units);
    } else {
      shelfEl.style.display = "none";
      $("tracksSectionLabel").style.display = "none";
    }

    // Borderless Track Rows (never wipe DOM while user is actively inline-renaming an in-DOM track)
    if (state.renamingTrackId) {
      const escapedRename = window.CSS?.escape
        ? window.CSS.escape(state.renamingTrackId)
        : String(state.renamingTrackId).replace(/["\\]/g, "\\$&");
      const activeInput = $("trackList")?.querySelector(`.track-row[data-tid="${escapedRename}"] .inline-title-input`);
      if (activeInput) return;
      state.renamingTrackId = null;
    }
    const listEl = $("trackList");
    listEl.removeAttribute("aria-busy");
    listEl.innerHTML = "";
    const frag = document.createDocumentFragment();
    // 合集视图下按「展示单元」渲染：合集折叠为一行，单曲仍是平铺行。
    // 点击单曲行时以「按展示顺序展开后的曲目序列」为播放队列，保证索引一致。
    const playbackList = units.reduce((acc, unit) => {
      if (unit.type === "collection") unit.members.forEach((t) => acc.push(t));
      else if (unit.track) acc.push(unit.track);
      return acc;
    }, []);
    const playbackIndexMap = new Map();
    playbackList.forEach((t, i) => {
      if (t && t.id && !playbackIndexMap.has(t.id)) playbackIndexMap.set(t.id, i);
    });
    const renderUnit = (unit) => {
      if (unit.type === "collection") {
        frag.appendChild(buildCollectionRow(unit));
        return;
      }
      const t = unit.track;
      const idx = playbackIndexMap.has(t.id) ? playbackIndexMap.get(t.id) : -1;
      const isCur = t.id === state.currentTrackId;
      const selecting = state.multiSelectMode || state.selectedTrackIds.size > 0;
      const isSelected = state.selectedTrackIds.has(t.id);
      const hasTrim = (t.trimStart || 0) > 0 || (t.trimEnd || 0) > 0;
      const isHiRes = (t.quality || "").toLowerCase().includes("flac");
      const row = document.createElement("div");
      row.className = `track-row${isCur ? " playing" : ""}${selecting ? " selectable" : ""}${isSelected ? " selected" : ""}`;
      row.dataset.tid = t.id;
      row.dataset.idx = String(idx >= 0 ? idx : 0);
      row.tabIndex = 0;
      row.draggable = true;
      row.setAttribute("role", "button");
      row.setAttribute("aria-label", `播放 ${t.title} - ${t.artist || "未知歌手"}`);
      row.innerHTML = `
        <div class="tr-idx">
          <span class="tr-num">${isCur ? `<span class="eq-bars${state.isPlaying ? "" : " paused"}"><i></i><i></i><i></i></span>` : idx + 1}</span>
          <span class="tr-check" aria-hidden="true"></span>
        </div>
        <div class="tr-main">
          <div class="tr-thumb-wrap cover-box${t.coverProxy ? "" : " is-fallback"}">
            ${t.coverProxy ? renderScopedImgTag(t.coverProxy, { className: "tr-thumb", loading: "lazy" }) : ""}
            <span class="cover-fallback" aria-hidden="true">${MUSIC_NOTE_FALLBACK_SVG}</span>
          </div>
          <div class="tr-text">
            <div class="tr-title-row">
              <span class="tr-title" title="双击或点右侧铅笔重命名">${escapeHtml(t.title)}</span>
              <button class="inline-edit-btn" data-act="rename" title="修改歌名" aria-label="修改歌名">
                <svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><path d="M13.8 3.6a1.8 1.8 0 0 1 2.6 2.6L7.2 15.4l-3.4.8.8-3.4 9.2-9.2Z" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round"/></svg>
              </button>
            </div>
            <div class="tr-artist">${escapeHtml(formatTrackLibrarySubtitle(t, unit.albumHint))}</div>
          </div>
        </div>
        <div class="tr-badges">
          ${t.quality ? `<span class="q-tag${isHiRes ? " hires" : ""}">${escapeHtml(t.quality)}</span>` : ""}
          ${t.cached ? `<span class="q-tag offline">离线</span>` : ""}
          ${hasTrim ? `<span class="q-tag trim">掐头去尾</span>` : ""}
        </div>
        <div class="tr-dur">${t.duration ? fmtTime(t.duration) : "--:--"}</div>
        <div class="tr-ops">
          <button class="tiny-icon-btn fav-btn${t.favorite ? " active" : ""}" data-act="fav" title="喜欢" aria-label="${t.favorite ? "取消喜欢" : "加入我喜欢"}">
            <svg viewBox="0 0 20 20" fill="none" aria-hidden="true"><path d="M10 16.4s-5.8-3.8-5.8-8.2A3.4 3.4 0 0 1 10 5.8a3.4 3.4 0 0 1 5.8 2.4c0 4.4-5.8 8.2-5.8 8.2Z" stroke="currentColor" stroke-width="1.55" stroke-linejoin="round"/></svg>
          </button>
          <button class="tiny-icon-btn" data-act="more" title="更多操作" aria-label="更多曲目操作">
            <svg viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><circle cx="5" cy="10" r="1.4"/><circle cx="10" cy="10" r="1.4"/><circle cx="15" cy="10" r="1.4"/></svg>
          </button>
        </div>
      `;
      const titleEl = row.querySelector(".tr-title");
      titleEl.ondblclick = (e) => {
        e.stopPropagation();
        startInlineRename(row, t);
      };
      row.onclick = (e) => {
        if (e.target.closest(".inline-title-input")) {
          e.stopPropagation();
          return;
        }
        const act = e.target.closest("[data-act]");
        if (act) {
          e.stopPropagation();
          if (act.dataset.act === "fav") toggleFavorite(t.id);
          if (act.dataset.act === "more") openTrackContextMenu(e, t);
          if (act.dataset.act === "rename") startInlineRename(row, t);
          return;
        }
        if (state.multiSelectMode || e.ctrlKey || e.metaKey || e.shiftKey) {
          e.preventDefault();
          toggleTrackSelectionByClick(t, idx, playbackList, e);
          return;
        }
        playTrackFromList(playbackList, idx);
      };
      row.onkeydown = (e) => {
        if (e.target !== row) return;
        if (e.key === "ArrowDown" || e.key === "ArrowUp") {
          e.preventDefault();
          focusAdjacentLibraryRow(row, e.key === "ArrowDown" ? 1 : -1);
          return;
        }
        if (e.key === "F2") {
          e.preventDefault();
          startInlineRename(row, t);
          return;
        }
        if (e.key === "Delete") {
          e.preventDefault();
          if (state.view.startsWith("pl_") && !e.shiftKey) {
            removeTrackFromCurrentPlaylist(t);
            return;
          }
          confirmDeleteTrack(t);
          return;
        }
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          if (state.multiSelectMode || e.ctrlKey || e.metaKey || e.shiftKey) {
            toggleTrackSelectionByClick(t, idx, playbackList, e);
          } else {
            playTrackFromList(playbackList, idx);
          }
        }
      };
      row.oncontextmenu = (e) => { e.preventDefault(); openTrackContextMenu(e, t); };
      row.ondragstart = (e) => handleTrackRowDragStart(e, row, t);
      row.ondragend = () => handleTrackRowDragEnd(row);
      if (state.view.startsWith("pl_")) {
        row.ondragover = (e) => handleTrackRowDragOver(e, row, t);
        row.ondragleave = () => row.classList.remove("drop-before", "drop-after");
        row.ondrop = (e) => handleTrackRowDrop(e, row, t);
      }
      frag.appendChild(row);
    };
    units.forEach(renderUnit);
    listEl.appendChild(frag);
    if (typeof hydrateScopedMediaImages === "function") hydrateScopedMediaImages($("trackList"));
  }

  function setSheetTab(tab) {
    state.sheetTab = tab;
    if (tab !== "lyrics") {
      if ($("lyricSearchBar")) $("lyricSearchBar").style.display = "none";
      if ($("lyricPasteBar")) $("lyricPasteBar").style.display = "none";
    }
    document.querySelectorAll(".seg-btn[data-sheettab]").forEach((b) => {
      b.classList.toggle("active", b.dataset.sheettab === tab);
    });
    renderSheet();
    if (tab === "lyrics") syncLyricsProgress(audio.currentTime || 0, true);
    if (tab === "queue") scrollCurrentQueueItemIntoView($("npQueueList"));
  }

  function getViewQueueSource(view = state.view, search = state.search) {
    const q = (search || "").trim();
    const hasFilter = !!(q && !looksLikeVideoInput(q));
    if (view === "favorites") {
      return { type: "favorites", id: "favorites", label: hasFilter ? `我喜欢 · ${q}` : "我喜欢" };
    }
    if (view === "cached") {
      return { type: "cached", id: "cached", label: hasFilter ? `离线已缓存 · ${q}` : "离线已缓存" };
    }
    if (view && view.startsWith("pl_")) {
      const pl = state.playlists.find((p) => p.id === view);
      const plName = pl ? pl.name : "自建歌单";
      return { type: "playlist", id: view, label: `歌单：${plName}` };
    }
    return { type: "all", id: "all", label: hasFilter ? `全部音乐 · ${q}` : "全部音乐" };
  }

  function scrollCurrentQueueItemIntoView(listEl) {
    if (!listEl) return;
    const activeEl = listEl.querySelector(".sq-item.playing");
    if (activeEl && typeof activeEl.scrollIntoView === "function") {
      activeEl.scrollIntoView({
        behavior: prefersReducedMotion() ? "auto" : "smooth",
        block: "center",
      });
    }
  }

  function renderQueueListInto(containerEl) {
    if (!containerEl) return;
    containerEl.innerHTML = "";
    if (!state.queue.length) {
      containerEl.innerHTML = `
        <div class="queue-empty-tip">
          <div>当前播放队列为空</div>
          <p>曲库装你收藏的所有歌；歌单是你长期整理的分类合集；播放队列是此刻正在排队的歌，怎么插队、清空都不会影响曲库和歌单。</p>
        </div>
      `;
      return;
    }
    const frag = document.createDocumentFragment();
    state.queue.forEach((qt, idx) => {
      const isCur = idx === state.currentIndex && qt.id === state.currentTrackId;
      const item = document.createElement("div");
      item.className = `sq-item${isCur ? " playing" : ""}`;
      item.dataset.qidx = String(idx);
      item.tabIndex = 0;
      item.draggable = true;
      item.setAttribute("role", "button");
      item.setAttribute("aria-label", `播放队列第 ${idx + 1} 首：${qt.title}`);
      item.innerHTML = `
        <div class="sq-idx">
          ${isCur ? `<span class="eq-bars${state.isPlaying ? "" : " paused"}"><i></i><i></i><i></i></span>` : idx + 1}
        </div>
        <div class="sq-thumb-wrap cover-box${qt.coverProxy ? "" : " is-fallback"}">
          ${qt.coverProxy ? renderScopedImgTag(qt.coverProxy, { loading: "lazy" }) : ""}
          <span class="cover-fallback" aria-hidden="true">${MUSIC_NOTE_FALLBACK_SVG}</span>
        </div>
        <div class="sq-meta">
          <div class="sq-t">${escapeHtml(qt.title)}</div>
          <div class="sq-a">${escapeHtml(formatQueueTrackSubtitle(qt))}</div>
        </div>
        <span class="sq-dur">${qt.duration ? fmtTime(qt.duration) : ""}</span>
        <button class="sq-remove-btn" type="button" data-qremove="${idx}" title="从播放队列移出" aria-label="从播放队列移出 ${escapeHtml(qt.title)}">×</button>
      `;
      item.onclick = (e) => {
        const rmBtn = e.target.closest("[data-qremove]");
        if (rmBtn) {
          e.stopPropagation();
          removeQueueIndex(Number(rmBtn.dataset.qremove));
          return;
        }
        playQueueIndex(idx, { isAutoSkip: false });
      };
      item.onkeydown = (e) => {
        if (e.target !== item) return;
        if (e.key === "ArrowDown" || e.key === "ArrowUp") {
          e.preventDefault();
          e.stopPropagation();
          const items = Array.from(containerEl.querySelectorAll(".sq-item"));
          const pos = items.indexOf(item);
          const next = items[pos + (e.key === "ArrowDown" ? 1 : -1)];
          if (next) next.focus();
          return;
        }
        if (e.key === "Delete") {
          e.preventDefault();
          e.stopPropagation();
          removeQueueIndex(idx);
          return;
        }
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          playQueueIndex(idx, { isAutoSkip: false });
        }
      };
      item.ondragstart = (e) => {
        trackDragPayload = { type: "queue", fromIndex: idx, trackId: qt.id };
        if (e.dataTransfer) {
          e.dataTransfer.effectAllowed = "move";
          e.dataTransfer.setData("text/plain", qt.id);
        }
        item.classList.add("dragging");
      };
      item.ondragover = (e) => {
        if (!trackDragPayload || trackDragPayload.type !== "queue") return;
        e.preventDefault();
        const rect = item.getBoundingClientRect();
        const after = e.clientY > rect.top + rect.height / 2;
        containerEl.querySelectorAll(".sq-item").forEach((el) => {
          if (el !== item) el.classList.remove("drop-before", "drop-after");
        });
        item.classList.toggle("drop-after", after);
        item.classList.toggle("drop-before", !after);
      };
      item.ondragleave = () => item.classList.remove("drop-before", "drop-after");
      item.ondrop = (e) => {
        if (!trackDragPayload || trackDragPayload.type !== "queue") return;
        e.preventDefault();
        e.stopPropagation();
        const after = item.classList.contains("drop-after");
        const fromIndex = trackDragPayload.fromIndex;
        trackDragPayload = null;
        clearDropIndicators();
        if (!Number.isInteger(fromIndex) || fromIndex < 0 || fromIndex >= state.queue.length || fromIndex === idx) return;
        const reordered = applyQueueDragReorder({
          originalQueue: state.originalQueue,
          queue: state.queue,
          currentIndex: state.currentIndex,
          mode: state.settings.playMode,
          fromIndex,
          targetIndex: idx,
          placeAfter: after,
        });
        state.queue = reordered.queue;
        state.originalQueue = reordered.originalQueue;
        state.currentIndex = reordered.currentIndex;
        renderQueueViews();
        showToast("已调整播放队列顺序（播放不中断）");
      };
      item.ondragend = () => {
        item.classList.remove("dragging", "drop-before", "drop-after");
        clearDropIndicators();
        trackDragPayload = null;
      };
      frag.appendChild(item);
    });
    containerEl.appendChild(frag);
    if (typeof hydrateScopedMediaImages === "function") hydrateScopedMediaImages(containerEl);
  }

  function renderQueueViews() {
    scheduleQueueSnapshotSave();
    const mode = normalizePlayMode(state.settings.playMode);
    const meta = PLAY_MODE_META[mode] || PLAY_MODE_META.list_loop;
    const countText = `${state.queue.length} 首`;
    const sourceText = state.queue.length && state.queueSource?.label
      ? `来源：${state.queueSource.label}`
      : "暂无播放来源";
    const isSpecialMode = mode !== "list_loop";

    // Immersive sheet queue header & full list
    const npCount = $("npQueueCount");
    const npSource = $("npQueueSource");
    const sqModeIcon = $("sqPlayModeIcon");
    const sqModeLabel = $("sqPlayModeLabel");
    const sqModeBtn = $("sqPlayModeBtn");
    if (npCount) npCount.textContent = countText;
    if (npSource) npSource.textContent = state.queue.length && state.queueSource?.label ? sourceText : "";
    if (sqModeIcon) sqModeIcon.innerHTML = meta.svg;
    if (sqModeLabel) sqModeLabel.textContent = meta.label;
    if (sqModeBtn) {
      sqModeBtn.classList.toggle("is-special", isSpecialMode);
      sqModeBtn.title = `当前：${meta.label}（点击切换）`;
      sqModeBtn.setAttribute("aria-label", `播放模式：${meta.label}，点击切换`);
    }
    renderQueueListInto($("npQueueList"));

    // Slide-over queue drawer header & full list
    const qdCount = $("qdQueueCount");
    const qdSource = $("qdSourceLabel");
    const qdModeIcon = $("qdPlayModeIcon");
    const qdModeLabel = $("qdPlayModeLabel");
    const qdModeBtn = $("qdPlayModeBtn");
    if (qdCount) qdCount.textContent = countText;
    if (qdSource) qdSource.textContent = sourceText;
    if (qdModeIcon) qdModeIcon.innerHTML = meta.svg;
    if (qdModeLabel) qdModeLabel.textContent = meta.label;
    if (qdModeBtn) {
      qdModeBtn.classList.toggle("is-special", isSpecialMode);
      qdModeBtn.title = `当前：${meta.label}（点击切换）`;
      qdModeBtn.setAttribute("aria-label", `播放模式：${meta.label}，点击切换`);
    }
    if (state.queueDrawerOpen) {
      renderQueueListInto($("qdQueueList"));
    }

    const triggerBtn = $("toggleQueueDrawerBtn");
    if (triggerBtn) {
      triggerBtn.classList.toggle("active", state.queueDrawerOpen);
      triggerBtn.setAttribute("aria-expanded", String(state.queueDrawerOpen));
    }
  }

  let queueDrawerOpener = null;
  const QUEUE_DRAWER_FOCUSABLE = 'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

  function queueDrawerFocusables() {
    const drawer = $("queueDrawer");
    if (!drawer) return [];
    return Array.from(drawer.querySelectorAll(QUEUE_DRAWER_FOCUSABLE)).filter((el) =>
      typeof el.getClientRects !== "function" || el.getClientRects().length > 0
    );
  }

  document.addEventListener("keydown", (e) => {
    if (e.key !== "Tab" || !state.queueDrawerOpen) return;
    const list = queueDrawerFocusables();
    if (!list.length) {
      e.preventDefault();
      return;
    }
    const first = list[0];
    const last = list[list.length - 1];
    const active = document.activeElement;
    if (!active || !list.includes(active)) {
      e.preventDefault();
      (e.shiftKey ? last : first).focus();
    } else if (e.shiftKey && active === first) {
      e.preventDefault();
      last.focus();
    } else if (!e.shiftKey && active === last) {
      e.preventDefault();
      first.focus();
    }
  });

  function openQueueDrawer() {
    if (state.queueDrawerOpen) return;
    queueDrawerOpener = document.activeElement;
    state.queueDrawerOpen = true;
    const backdrop = $("queueDrawerBackdrop");
    if (backdrop) {
      backdrop.style.display = "flex";
      backdrop.setAttribute("aria-hidden", "false");
    }
    syncModalBackground();
    renderQueueViews();
    requestAnimationFrame(() => {
      scrollCurrentQueueItemIntoView($("qdQueueList"));
      const first = queueDrawerFocusables()[0];
      if (first) first.focus({ preventScroll: true });
    });
  }

  function closeQueueDrawer() {
    if (!state.queueDrawerOpen) return;
    state.queueDrawerOpen = false;
    const backdrop = $("queueDrawerBackdrop");
    if (backdrop) {
      backdrop.style.display = "none";
      backdrop.setAttribute("aria-hidden", "true");
    }
    const triggerBtn = $("toggleQueueDrawerBtn");
    if (triggerBtn) {
      triggerBtn.classList.remove("active");
      triggerBtn.setAttribute("aria-expanded", "false");
    }
    syncModalBackground();
    if (queueDrawerOpener && typeof queueDrawerOpener.focus === "function" && document.contains(queueDrawerOpener)) {
      try { queueDrawerOpener.focus({ preventScroll: true }); } catch (_) {}
    }
    queueDrawerOpener = null;
  }

  function toggleQueueDrawer() {
    if (state.queueDrawerOpen) closeQueueDrawer();
    else openQueueDrawer();
  }

  function renderSheet() {
    const sheet = $("immersiveSheet");
    sheet.classList.toggle("open", state.sheetOpen);
    document.body.classList.toggle("sheet-open", state.sheetOpen);
    sheet.inert = !state.sheetOpen || isAnyModalOpen();
    sheet.setAttribute("aria-hidden", String(!state.sheetOpen));
    syncModalBackground();

    const card = $("artworkCard");
    const track = getCurrentTrack();
    if (track?.isPreview && state.sheetTab === "trim") {
      state.sheetTab = "lyrics";
    }
    const canMv = !!(track && track.source === "bilibili" && !track.isPreview && state.mvMode);
    card.classList.toggle("playing", state.isPlaying);
    card.classList.toggle("vinyl", !!state.settings.vinylMode && !canMv);
    card.classList.toggle("mv-mode", canMv);
    document.querySelector(".sheet-body").classList.toggle("mv-theater", canMv && state.mvTheater);
    $("toggleMvBtn").classList.toggle("active", !!state.mvMode);
    $("toggleMvBtn").style.display = (!track || (track.source === "bilibili" && !track.isPreview)) ? "inline-flex" : "none";

    if (!canMv) {
      $("npCover").style.display = "block";
      mvVideo.style.display = "none";
      $("mvOverlayBar").style.display = "none";
      if (!state.sheetOpen || !state.mvMode || track?.isPreview) stopMvVideoStream();
    } else {
      $("npCover").style.display = "none";
      mvVideo.style.display = "block";
      $("mvOverlayBar").style.display = "flex";
      if (state.sheetOpen) ensureMvVideoSynced(track, playToken, false);
    }

    if (!track) {
      $("npTitle").textContent = "尚未播放音乐";
      $("npArtist").textContent = "粘贴任意 B 站链接开启聆听";
      $("sheetEditTitleBtn").style.display = "none";
      $("npAddLibraryBtn").style.display = "none";
      $("npCover").dataset.tid = "";
      setScopedImageSrc($("npCover"), "");
      $("npQualityBadge").textContent = "原盘直通";
      $("npQualityBadge").classList.remove("hires");
      $("npCacheBadge").style.display = "none";
      $("npTrimBadge").style.display = "none";
      $("openOriginLink").style.display = "none";
      $("trimStartLabel").textContent = "0:00";
      $("trimEndLabel").textContent = "完整结尾";
    } else {
      $("npTitle").textContent = track.title;
      $("npArtist").textContent = playbackSubtitle(track);
      $("sheetEditTitleBtn").style.display = track.isPreview ? "none" : "grid";
      $("npAddLibraryBtn").style.display = track.isPreview ? "inline-flex" : "none";
      const q = track.quality || (track.source === "local" ? "本地音频" : "原盘直通");
      $("npQualityBadge").textContent = q;
      $("npQualityBadge").classList.toggle("hires", q.toLowerCase().includes("flac"));
      $("npCacheBadge").style.display = track.cached ? "inline-flex" : "none";
      const hasTrim = (track.trimStart || 0) > 0 || (track.trimEnd || 0) > 0;
      $("npTrimBadge").style.display = hasTrim ? "inline-flex" : "none";
      $("trimStartLabel").textContent = fmtTime(track.trimStart || 0);
      $("trimEndLabel").textContent = track.trimEnd > 0 ? fmtTime(track.trimEnd) : "完整结尾";
      if (track.sourceUrl) {
        $("openOriginLink").dataset.url = track.sourceUrl;
        $("openOriginLink").style.display = "inline-flex";
      } else {
        $("openOriginLink").dataset.url = "";
        $("openOriginLink").style.display = "none";
      }
      const npCover = $("npCover");
      if (track.coverProxy) {
        if (npCover.dataset.tid !== track.id || npCover.dataset.mediaSrc !== track.coverProxy) {
          npCover.dataset.tid = track.id;
          setScopedImageSrc(npCover, track.coverProxy, { crossOrigin: "anonymous" });
        }
      } else {
        npCover.dataset.tid = "";
        setScopedImageSrc(npCover, "");
      }
    }

    renderQueueViews();

    // Switch sheet right tab
    document.querySelectorAll(".seg-btn[data-sheettab]").forEach((b) => {
      b.classList.toggle("active", b.dataset.sheettab === state.sheetTab);
    });
    $("sheetLyricsPane").style.display = state.sheetTab === "lyrics" ? "flex" : "none";
    $("sheetQueuePane").style.display = state.sheetTab === "queue" ? "flex" : "none";
    $("sheetTrimPane").style.display = state.sheetTab === "trim" ? "flex" : "none";
    const trimTabBtn = document.querySelector('.seg-btn[data-sheettab="trim"]');
    if (trimTabBtn) trimTabBtn.style.display = (track && !track.isPreview) ? "" : (track ? "none" : "");
    $("lyricTools").style.display = state.sheetTab === "lyrics" ? "flex" : "none";
    if (state.sheetTab !== "lyrics") {
      if ($("lyricSearchBar")) $("lyricSearchBar").style.display = "none";
      if ($("lyricPasteBar")) $("lyricPasteBar").style.display = "none";
    }
    $("lyricOffsetVal").textContent = `${state.lyricOffset >= 0 ? "+" : ""}${state.lyricOffset.toFixed(1)}s`;
    updatePlaybackRateUI();
    updateSleepTimerUI();
    updateVisualizerScheduling();
  }

  function renderDock() {
    const track = getCurrentTrack();
    const box = $("dockCoverBtn");
    const img = $("dockCoverImg");
    if (track) {
      $("dockTitle").textContent = track.title;
      $("dockArtist").textContent = playbackSubtitle(track);
      $("dockFavBtn").classList.toggle("active", !!track.favorite);
      $("dockAddLibraryBtn").style.display = track.isPreview ? "inline-flex" : "none";
      if (track.quality) {
        $("dockQualityChip").textContent = track.quality;
        $("dockQualityChip").style.display = "inline-flex";
      } else {
        $("dockQualityChip").style.display = "none";
      }
      if (track.coverProxy) {
        if (img.dataset.tid !== track.id || img.dataset.mediaSrc !== track.coverProxy) {
          img.dataset.tid = track.id;
          setScopedImageSrc(img, track.coverProxy, { crossOrigin: "anonymous" });
        } else if (!img.classList.contains("img-broken") && img.getAttribute("src")) {
          box.classList.add("has-img");
        }
      } else {
        img.dataset.tid = "";
        setScopedImageSrc(img, "");
      }
    } else {
      $("dockTitle").textContent = "BiliWave";
      $("dockArtist").textContent = "粘贴 B 站链接开始聆听";
      $("dockQualityChip").style.display = "none";
      $("dockAddLibraryBtn").style.display = "none";
      $("dockFavBtn").classList.remove("active");
      img.dataset.tid = "";
      setScopedImageSrc(img, "");
      $("curTimeText").textContent = "0:00";
      $("durTimeText").textContent = "0:00";
      $("progressFill").style.width = "0%";
      $("progressThumb").style.left = "0%";
    }

    $("playSpinner").style.display = state.isLoading ? "block" : "none";
    document.querySelector(".icon-play").style.display = !state.isLoading && !state.isPlaying ? "block" : "none";
    document.querySelector(".icon-pause").style.display = !state.isLoading && state.isPlaying ? "block" : "none";
    updateTrimProgressMarkers();
  }

  function renderAll() {
    renderSidebar();
    renderStage();
    renderSheet();
    renderDock();
    updateQnButtonUI();
    hydrateScopedMediaImages(document);
  }

  function renderCardsIntoRecommendGrid(items, loadingText, options = {}) {
    const { selectionMode, selectedKeys, onToggleSelect, emptyHtml, loading = state.recLoading } = options;
    const grid = $("recommendGrid");
    if (loading && !items.length) {
      renderRecommendSkeleton(grid, loadingText, 8);
      return;
    }
    grid.removeAttribute("aria-busy");
    if (!items.length) {
      grid.innerHTML = emptyHtml || (state.view === "bili_search"
        ? `<div class="rec-empty-tip">暂未找到合适曲目，点击「换一批」或换个关键词试试</div>`
        : `<div class="rec-empty-tip">暂未找到合适曲目，点击「换一批」再试试</div>`);
      return;
    }
    grid.innerHTML = "";
    items.forEach((item, index) => {
      const resolvedTrack = resolveDiscoverTrack(item);
      const inLibrary = !resolvedTrack.isPreview;
      const card = document.createElement("div");
      card.className = "rec-card";
      card.dataset.tid = resolvedTrack.id;
      card.tabIndex = 0;
      card.setAttribute("role", "button");
      card.setAttribute("aria-label", `${selectionMode ? "选择" : "试听"} ${item.title}`);
      const selectionKey = buildPreviewTrackId(item.bvid, item.cid);
      if (selectionMode) card.setAttribute("aria-pressed", String(selectedKeys.has(selectionKey)));
      const imgPath = item.cover ? `/api/img_proxy?url=${encodeURIComponent(item.cover)}` : "";
      card.innerHTML = `
        <div class="rec-thumb-wrap cover-box${imgPath ? "" : " is-fallback"}">
          ${imgPath ? renderScopedImgTag(imgPath, { loading: "lazy" }) : ""}
          <span class="cover-fallback" aria-hidden="true">${MUSIC_NOTE_FALLBACK_SVG}</span>
          ${selectionMode ? '<span class="fav-check" aria-hidden="true"></span>' : ""}
          ${selectionMode && inLibrary ? '<span class="fav-in-library">已在曲库 ✓</span>' : ""}
          ${item.isPriority ? `<span class="rec-priority-badge">精选 UP</span>` : ""}
          <span class="rec-dur">${fmtTime(item.duration)}</span>
          <button class="rec-add-btn${inLibrary ? " is-in-library" : ""}" title="${inLibrary ? "已加入曲库" : "加入曲库"}" aria-label="${inLibrary ? "已加入曲库" : "加入曲库"}">
            ${inLibrary
              ? `<svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="m3.2 8.3 3 3 6.5-6.6" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/></svg>`
              : `<svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M8 3.2v9.6M3.2 8h9.6" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>`}
          </button>
          <div class="rec-play-btn" title="立即试听" aria-hidden="true">
            <svg viewBox="0 0 20 20" fill="currentColor"><path d="M6.4 4.3a1 1 0 0 1 1.5-.86l8.5 5.2a1 1 0 0 1 0 1.72l-8.5 5.2a1 1 0 0 1-1.5-.86V4.3Z"/></svg>
          </div>
        </div>
        <div class="rec-body">
          <div class="rec-title">${escapeHtml(item.title)}</div>
          <div class="rec-foot">
            <span>${escapeHtml(item.artist)}</span>
            <span>${fmtViews(item.views)}</span>
          </div>
        </div>
      `;
      const addBtn = card.querySelector(".rec-add-btn");
      addBtn.onclick = (e) => {
        e.stopPropagation();
        if (inLibrary) {
          showToast(`已在曲库：${item.title}`);
          return;
        }
        withBusy(addBtn, "", async () => {
          try {
            await addItemToLibraryWithMultiPartProbe(item);
            renderAll();
          } catch (err) {
            showToast(`加入曲库失败：${err.message}`);
          }
        });
      };
      const activate = () => {
        if (selectionMode) {
          onToggleSelect(item);
          card.setAttribute("aria-pressed", String(selectedKeys.has(selectionKey)));
        } else {
          playDiscoverFeed(items, index);
        }
      };
      card.onclick = activate;
      card.onkeydown = (e) => {
        if (e.target !== card) return;
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          activate();
        }
      };
      card.oncontextmenu = (e) => {
        e.preventDefault();
        if (!selectionMode) openDiscoverContextMenu(e, item, items, index);
      };
      grid.appendChild(card);
    });
    if (typeof hydrateScopedMediaImages === "function") hydrateScopedMediaImages(grid);
  }

  function mergeDiscoverItems(existing, incoming) {
    const seen = new Set();
    const merged = [];
    [...(existing || []), ...(incoming || [])].forEach((item) => {
      if (!item) return;
      const key = `${item.bvid || ""}_${Number(item.cid || 0)}`;
      if (seen.has(key)) return;
      seen.add(key);
      merged.push(item);
    });
    return merged;
  }

  async function searchBilibiliMusic(q, order = state.searchRemoteOrder || "totalrank", page = 1, append = false) {
    const mySeq = ++searchSeq;
    state.searchQueryRemote = q;
    state.searchRemoteOrder = order;
    if (!append) {
      state.searchRemotePage = 1;
      state.searchRemoteItems = [];
      state.searchRemoteHasMore = true;
      leaveFavView();
      state.view = "bili_search";
      $("stageScroll").scrollTop = 0;
      state.sheetOpen = false;
      clearSelectionState();
    }
    state.recLoading = true;
    document.querySelectorAll(".seg-btn[data-searchorder]").forEach((b) => {
      b.classList.toggle("active", b.dataset.searchorder === order);
    });
    if (append) renderStage();
    else renderAll();
    try {
      const data = await api(`/api/search?q=${encodeURIComponent(q)}&page=${page}&order=${encodeURIComponent(order)}`);
      if (mySeq !== searchSeq) return;
      const incoming = data.items || [];
      state.searchRemotePage = page;
      if (append) {
        const before = state.searchRemoteItems.length;
        state.searchRemoteItems = mergeDiscoverItems(state.searchRemoteItems, incoming);
        state.searchRemoteHasMore = incoming.length > 0 && state.searchRemoteItems.length > before;
      } else {
        state.searchRemoteItems = incoming;
        state.searchRemoteHasMore = incoming.length > 0;
      }
    } catch (err) {
      if (mySeq !== searchSeq) return;
      showToast(err.message);
      if (append) state.searchRemoteHasMore = false;
    } finally {
      if (mySeq === searchSeq) {
        state.recLoading = false;
        if (state.view === "bili_search") renderStage();
      }
    }
  }

  async function fetchRecommendations(nextPage = false, append = false) {
    if (!nextPage && !append) $("stageScroll").scrollTop = 0;
    const mySeq = ++recSeq;
    const targetPage = (nextPage || append) ? state.recPage + 1 : state.recPage;
    state.recLoading = true;
    if (state.view === "recommend" && (!state.recItems.length || append)) renderStage();
    try {
      const q = new URLSearchParams({
        mode: state.recMode,
        page: String(targetPage),
        mid: String(state.recUpMid),
        order: state.recUpOrder,
      });
      const data = await api(`/api/recommend?${q.toString()}`);
      if (mySeq !== recSeq) return;
      const incoming = data.items || [];
      state.recPage = targetPage;
      if (append) {
        const before = state.recItems.length;
        state.recItems = mergeDiscoverItems(state.recItems, incoming);
        state.recHasMore = incoming.length > 0 && state.recItems.length > before;
      } else {
        state.recItems = incoming;
        state.recHasMore = incoming.length > 0;
      }
    } catch (err) {
      if (mySeq !== recSeq) return;
      showToast(err.message);
      if (append) state.recHasMore = false;
    } finally {
      if (mySeq === recSeq) {
        state.recLoading = false;
        if (state.view === "recommend") renderStage();
      }
    }
  }

  function getDiscoverSource() {
    if (state.view === "bili_fav") {
      const folderTitle = currentFavFolder()?.title || "B 站收藏夹";
      return { type: "bili_fav", id: String(state.favSelectedFolderId || ""), label: `收藏夹 · ${folderTitle}` };
    }
    if (state.view === "bili_search") {
      return { type: "search", id: "bili_search", label: `搜索：${state.searchQueryRemote}` };
    }
    const modeNames = {
      ups: "精选 UP 音乐聚合",
      for_you: "为你推荐",
      hires: "Hi-Res 无损单曲",
      vocal: "翻唱 · ACG",
      mix: "循环歌单",
    };
    return {
      type: "recommend",
      id: "recommend",
      label: `发现 · ${modeNames[state.recMode] || "推荐"}`,
    };
  }

  function playDiscoverFeed(items, index) {
    const list = Array.isArray(items) ? items : [];
    if (!list.length) return;
    const tracks = list.map(resolveDiscoverTrack);
    playTrackFromList(tracks, index, { source: getDiscoverSource() });
  }

  function positionContextMenu(menu, x, y) {
    menu.style.display = "flex";
    const menuW = menu.offsetWidth || 210;
    const menuH = menu.offsetHeight || 240;
    menu.style.left = `${Math.max(8, Math.min(window.innerWidth - menuW - 8, x))}px`;
    menu.style.top = `${Math.max(8, Math.min(window.innerHeight - menuH - 8, y))}px`;
  }

  function openPlaylistPickerAt(x, y, onPick, title = "加入歌单…") {
    const menu = $("ctxMenu");
    const options = state.playlists.length
      ? state.playlists.map((pl) => `<button class="ctx-item" type="button" data-pickpl="${escapeHtml(pl.id)}">${escapeHtml(pl.name)} <span class="ctx-muted">(${pl.trackIds.length})</span></button>`).join("")
      : `<div class="ctx-empty">暂无自建歌单，请先从侧栏新建</div>`;
    menu.innerHTML = `<div class="ctx-label">${escapeHtml(title)}</div>${options}`;
    positionContextMenu(menu, x, y);
    menu.onclick = (ev) => {
      const btn = ev.target.closest("button[data-pickpl]");
      if (!btn) return;
      const pl = state.playlists.find((p) => p.id === btn.dataset.pickpl);
      menu.style.display = "none";
      if (pl) onPick(pl);
    };
  }

  function openDiscoverContextMenu(e, item, items, index) {
    const menu = $("ctxMenu");
    const inLibrary = !!findLibraryTrackForItem(item);
    menu.innerHTML = `
      <button class="ctx-item" data-dcmd="play">立即试听</button>
      <button class="ctx-item" data-dcmd="playNext">下一首试听</button>
      <button class="ctx-item" data-dcmd="append">加入队列末尾</button>
      <div class="ctx-sep"></div>
      <button class="ctx-item" data-dcmd="addLibrary" ${inLibrary ? "disabled" : ""}>${inLibrary ? "已在曲库 ✓" : "加入曲库"}</button>
      <button class="ctx-item" data-dcmd="favorite">收藏（自动入库并标星）</button>
      <button class="ctx-item" data-dcmd="addToPlaylist">加入歌单…</button>
      ${(item.sourceUrl || item.bvid) ? `<button class="ctx-item" data-dcmd="openUrl">浏览器打开原视频</button>` : ""}
    `;
    const anchorX = e.clientX;
    const anchorY = e.clientY;
    positionContextMenu(menu, anchorX, anchorY);
    menu.onclick = async (ev) => {
      const btn = ev.target.closest("button[data-dcmd]");
      if (!btn || btn.disabled) return;
      menu.style.display = "none";
      const cmd = btn.dataset.dcmd;
      try {
        if (cmd === "play") {
          playDiscoverFeed(items, index);
        } else if (cmd === "playNext") {
          const track = resolveDiscoverTrack(item);
          if (!state.queue.length) {
            playTrackFromList([track], 0, { source: getDiscoverSource() });
          } else {
            insertTrackNext(track);
          }
        } else if (cmd === "append") {
          appendTrackToQueue(resolveDiscoverTrack(item));
        } else if (cmd === "addLibrary") {
          await addItemToLibraryWithMultiPartProbe(item);
          renderAll();
        } else if (cmd === "favorite") {
          const added = await addItemToLibraryWithMultiPartProbe(item);
          if (added && !added.favorite) {
            await markTrackFavorite(added.id, true, false);
            added.favorite = true;
            showToast(`已收藏：${item.title}`);
          }
          renderAll();
        } else if (cmd === "addToPlaylist") {
          openPlaylistPickerAt(anchorX, anchorY, async (pl) => {
            try {
              await ensureLibraryTrackForItem(item, { playlistId: pl.id });
              showToast(`已加入歌单「${pl.name}」：${item.title}`);
              renderAll();
            } catch (err) {
              showToast(`加入歌单失败：${err.message}`);
            }
          });
        } else if (cmd === "openUrl") {
          openInUserBrowser(item.sourceUrl || `https://www.bilibili.com/video/${item.bvid}`);
        }
      } catch (err) {
        showToast(err.message);
      }
    };
  }

  function renderUpPills() {
    const ups = state.settings.priorityUps || [];
    const box = $("upPills");
    box.innerHTML = "";
    const allBtn = document.createElement("button");
    allBtn.className = `up-pill${state.recUpMid === "all" ? " active" : ""}`;
    allBtn.textContent = `全部聚合 (${ups.length})`;
    allBtn.onclick = () => {
      state.recUpMid = "all";
      state.recPage = 1;
      state.recItems = [];
      fetchRecommendations(false);
    };
    box.appendChild(allBtn);

    ups.forEach((u) => {
      const btn = document.createElement("button");
      btn.className = `up-pill${String(state.recUpMid) === String(u.mid) ? " active" : ""}`;
      btn.innerHTML = `<span>${escapeHtml(u.name || u.mid)}</span><span class="up-del" title="移出聚合">×</span>`;
      btn.onclick = async (e) => {
        if (e.target.closest(".up-del")) {
          e.stopPropagation();
          try {
            const res = await api(`/api/ups/${u.mid}`, { method: "DELETE" });
            state.settings.priorityUps = res.priorityUps || [];
            if (String(state.recUpMid) === String(u.mid)) state.recUpMid = "all";
            state.recPage = 1;
            state.recItems = [];
            fetchRecommendations(false);
          } catch (err) {
            showToast(err.message);
          }
          return;
        }
        state.recUpMid = String(u.mid);
        state.recPage = 1;
        state.recItems = [];
        fetchRecommendations(false);
      };
      box.appendChild(btn);
    });
  }

  async function importPreviewTracks(previewTracks, opts = {}) {
    const unique = [];
    const seen = new Set();
    (previewTracks || []).forEach((t) => {
      if (t && t.isPreview && t.bvid && !seen.has(t.id)) {
        seen.add(t.id);
        unique.push(t);
      }
    });
    if (!unique.length) return [];
    const payload = {
      items: unique.map((t) => ({
        source: "bilibili",
        bvid: t.bvid,
        cid: Number(t.cid || 0),
        page: Number(t.page || 1),
        title: t.title || "Untitled",
        artist: t.artist || "Unknown",
        album: t.album || "",
        cover: t.cover || "",
        duration: Number(t.duration || 0),
        sourceUrl: t.sourceUrl || `https://www.bilibili.com/video/${t.bvid}`,
      })),
    };
    if (opts.playlistId) payload.playlistId = opts.playlistId;
    if (opts.newPlaylistName) payload.newPlaylistName = opts.newPlaylistName;
    const data = await api("/api/tracks/import", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    const added = data.added || [];
    await loadLibrary();
    const formalList = [];
    unique.forEach((preview, index) => {
      let formal = added[index] && added[index].bvid === preview.bvid ? added[index] : null;
      if (!formal) {
        formal = added.find((t) => t && t.bvid === preview.bvid &&
          (Number(preview.cid || 0) === 0 || Number(t.cid || 0) === Number(preview.cid || 0))) ||
          added.find((t) => t && t.bvid === preview.bvid) ||
          findLibraryTrackForItem(preview);
      }
      if (formal) {
        const libFormal = state.tracks.find((t) => t.id === formal.id) || formal;
        upgradePreviewTrackInPlace(preview, libFormal);
        formalList.push(libFormal);
      }
    });
    if (opts.favorite) {
      for (const formal of formalList) {
        if (formal && !formal.favorite) {
          await markTrackFavorite(formal.id, true, false);
          formal.favorite = true;
        }
      }
    }
    return formalList.filter(Boolean);
  }

  function upgradeQueuePreviewsFromLibrary() {
    let changed = false;
    state.queue.slice().forEach((t) => {
      if (t?.isPreview) {
        const formal = findLibraryTrackForItem(t);
        if (formal) changed = upgradePreviewTrackInPlace(t, formal) || changed;
      }
    });
    return changed;
  }

  async function addTrackToPlaylistApi(playlistId, trackId) {
    const res = await api(`/api/playlists/${playlistId}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ addTrackId: trackId }),
    });
    const pl = state.playlists.find((p) => p.id === playlistId);
    if (pl) {
      if (res?.playlist) Object.assign(pl, res.playlist);
      else if (trackId && !pl.trackIds.includes(trackId)) pl.trackIds.push(trackId);
    }
    renderSidebar();
  }

  async function addTrackIdsToPlaylist(playlistId, trackIds) {
    const pl = state.playlists.find((p) => p.id === playlistId);
    if (!pl) return;
    const ids = Array.from(new Set((trackIds || []).filter(Boolean)));
    const missing = ids.filter((id) => !pl.trackIds.includes(id));
    if (!missing.length) {
      showToast(`所选曲目已在歌单「${pl.name}」中`);
      return;
    }
    const nextIds = [...pl.trackIds, ...missing];
    try {
      const res = await api(`/api/playlists/${playlistId}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ trackIds: nextIds }),
      });
      if (res?.playlist) Object.assign(pl, res.playlist);
      else pl.trackIds = nextIds;
      renderSidebar();
      renderStage();
      showToast(`已加入歌单「${pl.name}」：${missing.length} 首`);
    } catch (err) {
      showToast(`加入歌单失败：${err.message}`);
    }
  }

  async function markTrackFavorite(tid, favorite, render = true) {
    await api(`/api/tracks/${tid}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ favorite: !!favorite }),
    });
    const track = state.tracks.find((t) => t.id === tid);
    if (track) track.favorite = !!favorite;
    state.queue.forEach((q) => { if (q && q.id === tid) q.favorite = !!favorite; });
    state.originalQueue.forEach((q) => { if (q && q.id === tid) q.favorite = !!favorite; });
    if (render) {
      if (state.view === "favorites") renderAll();
      else {
        syncFavoriteUI(tid, !!favorite);
        renderStage();
      }
    }
  }

  async function ensureLibraryTrackForItem(item, opts = {}) {
    if (!item) return null;
    const existing = findLibraryTrackForItem(item);
    if (existing) {
      let formal = state.tracks.find((t) => t.id === existing.id) || existing;
      if (opts.playlistId) await addTrackToPlaylistApi(opts.playlistId, formal.id);
      if (opts.favorite && !formal.favorite) {
        await markTrackFavorite(formal.id, true, false);
        formal.favorite = true;
      }
      upgradePreviewTrackInPlace(item, formal);
      return formal;
    }
    const imported = await importPreviewTracks([item], {
      favorite: !!opts.favorite,
      playlistId: opts.playlistId,
      newPlaylistName: opts.newPlaylistName,
    });
    return imported[0] || findLibraryTrackForItem(item) || null;
  }

  /**
   * Batch C4 / D5：发现 / 搜索 / 收藏夹点 `+` 前先探测多 P。
   * 单 P 静默秒入库；多 P 打开导入弹窗让用户确认整集或勾选分 P。
   */
  async function addItemToLibraryWithMultiPartProbe(item, opts = {}) {
    if (!item) return null;
    const bvid = String(item.bvid || "").trim();
    if (!bvid) return ensureLibraryTrackForItem(item, opts);

    let resolved = null;
    try {
      resolved = await resolveVideo(bvid);
    } catch (_) {
      // 探测失败不阻断主流程：回退到原有的单条导入。
      return ensureLibraryTrackForItem(item, opts);
    }

    if (resolved && resolved.isMultiPart === true) {
      const existingParts = getLibraryPartsIndex(bvid);
      const allInLibrary = (resolved.items || []).every((part) =>
        existingParts.has(Number(part.cid) || 0) || existingParts.has(`page:${Number(part.page)}`));
      if (allInLibrary && existingParts.size) {
        showToast(`该合集已在曲库：${resolved.title || item.title}`);
        renderAll();
        return findLibraryTrackForItem(item);
      }
      openImportModal(bvid, { libraryBvid: bvid, fromDiscover: true });
      showToast(`检测到多 P 合集 · 共 ${resolved.items.length} 集，请确认导入范围`);
      return null;
    }

    return ensureLibraryTrackForItem(item, opts);
  }

  async function addCurrentPreviewToLibrary() {
    const track = getCurrentTrack();
    if (!track || !track.isPreview) return;
    try {
      await ensureLibraryTrackForItem(track);
      showToast(`已加入曲库：${track.title}`);
      renderAll();
    } catch (err) {
      showToast(`加入曲库失败：${err.message}`);
    }
  }

  async function importRecommendItem(item, autoPlay = false) {
    try {
      const formal = await ensureLibraryTrackForItem(item);
      if (!formal) return;
      showToast(autoPlay ? `正在播放：${formal.title}` : `已加入曲库：${formal.title}`);
      renderAll();
    } catch (err) {
      showToast(err.message);
    }
  }

  $("openOriginLink").onclick = () => openInUserBrowser($("openOriginLink").dataset.url);

  function switchView(view) {
    state.renamingTrackId = null;
    state.collapsedCollections.clear();
    state.collectionShowAll.clear();
    clearSelectionState();
    clearLocalSearch(false);
    leaveFavView();
    state.view = view;
    $("stageScroll").scrollTop = 0;
    state.sheetOpen = false;
    if (view === "recommend" && !state.recItems.length) {
      fetchRecommendations(false);
    }
    renderAll();
    if (view === "bili_fav") return loadFavFolders();
  }

  function syncQuickInputClearUI() {
    const input = $("quickInput");
    const btn = $("quickInputClearBtn");
    if (input && btn) btn.style.display = input.value.length ? "grid" : "none";
  }

  function clearLocalSearch(render = true) {
    state.renamingTrackId = null;
    state.search = "";
    state.collapsedCollections.clear();
    state.collectionShowAll.clear();
    const input = $("quickInput");
    if (input) input.value = "";
    syncQuickInputClearUI();
    if (render) renderStage();
  }

  function resolveCurrentSourceView() {
    const src = state.queueSource;
    if (src?.type === "playlist" && state.playlists.some((p) => p.id === src.id)) return src.id;
    if (src?.type === "favorites") return "favorites";
    if (src?.type === "cached") return "cached";
    if (src?.type === "bili_fav") return "bili_fav";
    if (src?.type === "recommend") return "recommend";
    if (src?.type === "search") return "bili_search";
    return "all";
  }

  async function locateCurrentTrack() {
    const track = getCurrentTrack();
    if (!track) {
      showToast("当前没有正在播放的曲目");
      return;
    }
    closeQueueDrawer();
    state.sheetOpen = false;
    const targetView = resolveCurrentSourceView();
    if (state.view !== targetView) await switchView(targetView);
    if (state.view !== targetView) return;
    // 清除会把目标曲目隐藏起来的本地筛选条件，确保定位后可见。
    if (state.search.trim()) clearLocalSearch(false);
    if (state.collectionOnly) state.collectionOnly = false;
    if (targetView === "bili_fav") {
      clearLocalSearch(false);
      const folder = state.favFolders.find((entry) => String(entry.id) === state.queueSource?.id);
      if (folder && folder !== currentFavFolder()) await loadFavItems(folder.id);
      while (folder && folder === currentFavFolder() && state.view === targetView && state.settings.hasCookie &&
             state.favHasMore && !state.favLoading && !state.favError && !state.favImporting &&
             !state.favItems.some((item) => item.bvid === track.bvid)) {
        await loadFavItems(folder.id, true);
      }
      if (state.view !== targetView) return;
    }
    if (isCollectionLibraryView(state.view)) {
      const groupKey = collectionGroupKey(track);
      if (groupKey) {
        delete state.collectionPartFilter[groupKey];
        const members = state.tracks.filter((t) => collectionGroupKey(t) === groupKey);
        if (members.length >= COLLECTION_MIN_GROUP_SIZE) {
          state.expandedCollections.clear();
          state.collapsedCollections.delete(groupKey);
          state.expandedCollections.add(groupKey);
        }
      }
    }
    renderAll();
    const run = () => {
      const escaped = window.CSS?.escape ? window.CSS.escape(track.id) : String(track.id).replace(/["\\]/g, "\\$&");
      if (state.view !== targetView) return;
      const el = targetView === "bili_fav"
        ? $("recommendGrid").querySelector(`.rec-card[data-tid="${escaped}"]`)
        : document.querySelector(
            `.track-row[data-tid="${escaped}"], .collection-part-row[data-tid="${escaped}"], .art-card[data-tid="${escaped}"], .rec-card[data-tid="${escaped}"]`
          );
      if (!el) {
        showToast("当前播放曲目不在当前视图中");
        return;
      }
      el.scrollIntoView({
        behavior: prefersReducedMotion() ? "auto" : "smooth",
        block: "center",
      });
      el.classList.remove("locate-flash");
      void el.offsetWidth;
      el.classList.add("locate-flash");
      setTimeout(() => el.classList.remove("locate-flash"), 1700);
    };
    requestAnimationFrame(() => requestAnimationFrame(run));
  }

  // ===================== Trim Bounds & Clip Coordinate Helpers (W-06) =====================

  function buildTrackStreamPath(track, opts = {}) {
    const qn = opts.qn !== undefined ? opts.qn : Number(state.settings.preferredQn || 0);
    const hires = opts.hires !== undefined ? opts.hires : (state.settings.enableHiRes !== false ? 1 : 0);
    if (track.isPreview) {
      const q = new URLSearchParams({
        bvid: track.bvid || "",
        cid: String(Number(track.cid || 0)),
        qn: String(qn),
        hires: String(hires),
      });
      if (opts.retry) q.set("retry", "1");
      if (opts.cacheBust) q.set("t", String(opts.cacheBust));
      return `/api/stream/preview?${q.toString()}`;
    }
    return `/api/stream/${track.id}?qn=${qn}&hires=${hires}${opts.retry ? "&retry=1" : ""}${opts.cacheBust ? `&t=${opts.cacheBust}` : ""}`;
  }

  // 仅保留供非 Tauri 独立浏览器模式回退；桌面端音频播放统一走 buildTrackStreamUrlScoped()。
  function buildTrackStreamUrl(track, opts = {}) {
    if (!track) return "";
    return mediaUrl(buildTrackStreamPath(track, opts));
  }

  // BW-025: 桌面 Tauri 下优先签发短效作用域 m1. 令牌，避免主 SessionToken 泄露到 URL。
  async function buildTrackStreamUrlScoped(track, opts = {}) {
    if (!track) return "";
    const path = buildTrackStreamPath(track, opts);
    if (isDesktopScopedMediaMode()) return mediaUrlAsync(path);
    return mediaUrl(path);
  }

  function renderScopedImgTag(path, opts = {}) {
    if (!path) return "";
    const rawPath = String(path);
    const readyUrl = mediaUrlSyncIfReady(rawPath);
    const attrs = [];
    if (opts.className) attrs.push(`class="${escapeHtml(opts.className)}"`);
    if (readyUrl) attrs.push(`src="${escapeHtml(readyUrl)}"`);
    if (rawPath.startsWith("/api/")) attrs.push(`data-media-src="${escapeHtml(rawPath)}"`);
    if (opts.loading) attrs.push(`loading="${escapeHtml(opts.loading)}"`);
    if (opts.crossOrigin) attrs.push(`crossorigin="${escapeHtml(opts.crossOrigin)}"`);
    attrs.push(`alt="${escapeHtml(opts.alt ?? "")}"`);
    if (opts.extraAttrs) {
      const extra = String(opts.extraAttrs).trim();
      if (extra) attrs.push(extra);
    }
    return `<img ${attrs.join(" ")} />`;
  }

  function setScopedImageSrc(img, path, opts = {}) {
    if (!img) return Promise.resolve("");
    const nextSeq = String((Number(img.dataset?.mediaSeq) || 0) + 1);
    if (img.dataset) {
      img.dataset.mediaSeq = nextSeq;
      delete img.dataset.mediaTokenRetried;
      delete img.dataset.corsRetried;
      delete img.dataset.mediaHydratedPath;
    }
    const rawPath = path ? String(path) : "";
    if (!rawPath) {
      if (typeof img.removeAttribute === "function") {
        img.removeAttribute("data-media-src");
        img.removeAttribute("src");
      } else {
        img.src = "";
      }
      if (img.dataset) delete img.dataset.mediaSrc;
      if (typeof markImageFallback === "function") markImageFallback(img, true);
      else img.classList?.add("img-broken");
      return Promise.resolve("");
    }

    if (img.dataset) img.dataset.mediaSrc = rawPath;
    if (rawPath.startsWith("/api/")) {
      if (typeof img.setAttribute === "function") img.setAttribute("data-media-src", rawPath);
    } else if (typeof img.removeAttribute === "function") {
      img.removeAttribute("data-media-src");
    }

    if (opts.crossOrigin) {
      img.crossOrigin = opts.crossOrigin;
    } else {
      if (typeof img.removeAttribute === "function") img.removeAttribute("crossorigin");
      if (img.crossOrigin != null) img.crossOrigin = null;
    }

    const readyUrl = mediaUrlSyncIfReady(rawPath);
    if (readyUrl) {
      img.classList?.remove("img-broken");
      if (img.dataset && rawPath.startsWith("/api/")) img.dataset.mediaHydratedPath = rawPath;
      img.src = readyUrl;
      if (typeof markImageFallback === "function") markImageFallback(img, false);
      return Promise.resolve(readyUrl);
    }

    if (typeof img.removeAttribute === "function") img.removeAttribute("src");
    else img.src = "";
    if (typeof $ === "function") {
      if (img.id === "dockCoverImg") $("dockCoverBtn")?.classList.remove("has-img");
      if (img.id === "npCover") $("artworkCard")?.classList.add("no-cover");
    }

    return mediaUrlAsync(rawPath)
      .then((url) => {
        if (img.dataset?.mediaSeq !== nextSeq) return "";
        if (url) {
          img.classList?.remove("img-broken");
          if (img.dataset && rawPath.startsWith("/api/")) img.dataset.mediaHydratedPath = rawPath;
          img.src = url;
          if (typeof markImageFallback === "function") markImageFallback(img, false);
          return url;
        }
        if (typeof markImageFallback === "function") markImageFallback(img, true);
        else img.classList?.add("img-broken");
        return "";
      })
      .catch(() => {
        if (img.dataset?.mediaSeq !== nextSeq) return "";
        if (typeof markImageFallback === "function") markImageFallback(img, true);
        else img.classList?.add("img-broken");
        return "";
      });
  }

  function hydrateScopedMediaImages(root = document) {
    if (!isDesktopScopedMediaMode() || !root) return;
    const hasFreshToken = (url) => {
      const match = String(url || "").match(/[?&]token=([^&#]+)/);
      if (!match) return false;
      let token = match[1];
      try { token = decodeURIComponent(token); } catch (_) {}
      const parts = token.split(".");
      if (parts.length < 2 || parts[0] !== "m1") return false;
      const exp = Number(parts[1]);
      return Number.isFinite(exp) && exp > 0 && exp * 1000 > Date.now() + 15000;
    };
    const targets = [];
    const isRootScopedImg = (
      (typeof root.matches === "function" && root.matches("img[data-media-src]")) ||
      (root.tagName === "IMG" && typeof root.getAttribute === "function" && !!root.getAttribute("data-media-src"))
    );
    if (isRootScopedImg) targets.push(root);
    if (typeof root.querySelectorAll === "function") {
      root.querySelectorAll("img[data-media-src]").forEach((el) => {
        if (el && el !== root) targets.push(el);
      });
    }
    targets.forEach((img) => {
      const path = img.getAttribute("data-media-src");
      if (!path) return;
      const isBroken = !!img.classList?.contains("img-broken");
      const currentSrc = (typeof img.getAttribute === "function" ? img.getAttribute("src") : "") || img.src || "";
      const readyUrl = mediaUrlSyncIfReady(path);
      if (
        !isBroken &&
        img.dataset?.mediaHydratedPath === path &&
        ((readyUrl && (currentSrc === readyUrl || img.src === readyUrl)) || hasFreshToken(currentSrc))
      ) {
        return;
      }
      if (img.dataset && img.dataset.mediaHydratedPath !== path) {
        delete img.dataset.mediaTokenRetried;
      }
      if (readyUrl) {
        img.classList?.remove("img-broken");
        if (img.dataset) img.dataset.mediaHydratedPath = path;
        if (isBroken || (currentSrc !== readyUrl && img.src !== readyUrl)) {
          img.src = readyUrl;
        }
        return;
      }
      const startSeq = img.dataset?.mediaSeq || "";
      mediaUrlAsync(path)
        .then((url) => {
          if (
            img.isConnected === false ||
            img.getAttribute("data-media-src") !== path ||
            (img.dataset?.mediaSeq || "") !== startSeq
          ) {
            return;
          }
          if (url) {
            const wasBroken = !!img.classList?.contains("img-broken");
            const curAttrSrc = typeof img.getAttribute === "function" ? (img.getAttribute("src") || "") : (img.src || "");
            img.classList?.remove("img-broken");
            if (img.dataset) img.dataset.mediaHydratedPath = path;
            if (wasBroken || (curAttrSrc !== url && img.src !== url)) {
              img.src = url;
            }
          } else if (typeof markImageFallback === "function") {
            markImageFallback(img, true);
          } else {
            img.classList?.add("img-broken");
          }
        })
        .catch(() => {
          if (
            img.isConnected === false ||
            img.getAttribute("data-media-src") !== path ||
            (img.dataset?.mediaSeq || "") !== startSeq
          ) {
            return;
          }
          if (typeof markImageFallback === "function") markImageFallback(img, true);
          else img.classList?.add("img-broken");
        });
    });
  }

  function clampAudioSeekTarget(targetSec, track = getCurrentTrack()) {
    const editingTrim = state.sheetOpen && state.sheetTab === "trim";
    return clampSeekToClipRange(targetSec, track, audio.duration, editingTrim);
  }

  function recordTrackPlayStart(track, token) {
    if (!track || track.isPreview || token !== playToken || creditedPlayToken === token) return;
    creditedPlayToken = token;
    const libTrack = state.tracks.find((t) => t && t.id === track.id) || track;
    const nextCount = (Number(libTrack.playCount) || 0) + 1;
    libTrack.playCount = nextCount;
    track.playCount = nextCount;
    state.queue.forEach((q) => { if (q && q.id === track.id) q.playCount = nextCount; });
    state.originalQueue.forEach((q) => { if (q && q.id === track.id) q.playCount = nextCount; });
    api(`/api/tracks/${track.id}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ playCount: nextCount }),
    }).catch(() => {});
  }

  // ===================== Bit-Perfect Playback Engine (W-01 / W-04 / W-05 / W-06) =====================

  function stopAndResetPlayback() {
    playToken += 1;
    clearAutoSkipTimer();
    clearRetryWindow();
    trimAdvancingToken = -1;
    audio.pause();
    audio.removeAttribute("src");
    audio.load();
    stopMvVideoStream();
    state.currentTrackId = null;
    state.currentIndex = -1;
    state.isPlaying = false;
    state.isLoading = false;
    state.lyrics = [];
    state.lyricSource = "";
    updateMediaSessionState("none");
    revokeMediaSessionArtwork();
    syncDesktopTrayPlayback("", "", false);
  }

  function applyPlayModeChange(nextMode, opts = {}) {
    const prevMode = normalizePlayMode(state.settings.playMode);
    const normalized = normalizePlayMode(nextMode);
    state.settings.playMode = normalized;
    if (opts.updateGlobal !== false) {
      state.globalPlayMode = normalized;
      state.modeOverrideSource = null;
    }
    if (opts.persist !== false) {
      saveSettings({ playMode: normalized });
    }
    if (!opts.silentQueueRebuild && state.queue.length > 0) {
      const reconciled = reconcileQueueForModeChange({
        originalQueue: state.originalQueue,
        queue: state.queue,
        currentTrackId: state.currentTrackId,
        prevMode,
        nextMode: normalized,
      });
      state.originalQueue = reconciled.originalQueue;
      state.queue = reconciled.queue;
      state.currentIndex = reconciled.currentIndex;
    }
    updatePlayModeUI();
    renderQueueViews();
    if (opts.toast) {
      showToast(opts.toast);
    }
  }

  function cyclePlayMode() {
    const next = nextPlayMode(state.settings.playMode);
    const meta = PLAY_MODE_META[next] || PLAY_MODE_META.list_loop;
    applyPlayModeChange(next, {
      persist: true,
      updateGlobal: true,
      toast: `播放模式：${meta.label}`,
    });
  }

  function playTrackFromList(list, idx, opts = {}) {
    if (!Array.isArray(list) || !list.length) return;
    const safeIdx = Math.max(0, Math.min(list.length - 1, Number(idx) || 0));
    const source = opts.source || getViewQueueSource();
    const playlist = opts.playlist || (source.type === "playlist"
      ? state.playlists.find((p) => p.id === source.id) || null
      : null);
    // 从普通曲库 / 歌单发起播放时，恢复被合集续播临时覆盖的全局播放模式。
    if (source.type !== "collection") releaseCollectionPlayModeGuard();

    if (opts.forceMode) {
      applyPlayModeChange(opts.forceMode, {
        persist: opts.persistMode !== false,
        updateGlobal: opts.updateGlobal !== false,
        silentQueueRebuild: true,
      });
    } else if (playlist) {
      const plDefaultMode = normalizePlaylistDefaultPlayMode(playlist.defaultPlayMode);
      if (plDefaultMode) {
        const changed = normalizePlayMode(state.settings.playMode) !== plDefaultMode;
        state.settings.playMode = plDefaultMode;
        state.modeOverrideSource = "playlist";
        updatePlayModeUI();
        if (changed) {
          const meta = PLAY_MODE_META[plDefaultMode] || PLAY_MODE_META.list_loop;
          showToast(`已按歌单偏好切换为：${meta.label}`);
        }
      } else if (state.modeOverrideSource === "playlist") {
        state.settings.playMode = normalizePlayMode(state.globalPlayMode);
        state.modeOverrideSource = null;
        updatePlayModeUI();
      }
    } else if (state.modeOverrideSource === "playlist" && source.type !== "collection") {
      state.settings.playMode = normalizePlayMode(state.globalPlayMode);
      state.modeOverrideSource = null;
      updatePlayModeUI();
    }

    state.originalQueue = list.slice();
    state.queueSource = source;
    const activeMode = normalizePlayMode(state.settings.playMode);
    if (activeMode === "shuffle") {
      const selected = list[safeIdx];
      const built = buildShuffledQueue(state.originalQueue, selected?.id || null);
      state.queue = built.queue;
      renderSidebar();
      playQueueIndex(built.currentIndex >= 0 ? built.currentIndex : 0, { isAutoSkip: false });
    } else {
      state.queue = list.slice();
      renderSidebar();
      playQueueIndex(safeIdx, { isAutoSkip: false });
    }
  }

  function insertTrackNext(track) {
    if (!track) return;
    if (!state.queue.length) {
      playTrackFromList([track], 0, { source: { type: "custom", id: "custom", label: "临时队列" } });
      return;
    }
    const insertAt = Math.max(0, state.currentIndex + 1);
    state.queue.splice(insertAt, 0, track);
    if (!state.originalQueue.some((t) => t.id === track.id)) {
      const origCurIdx = state.currentTrackId
        ? state.originalQueue.findIndex((t) => t.id === state.currentTrackId)
        : -1;
      state.originalQueue.splice(origCurIdx >= 0 ? origCurIdx + 1 : state.originalQueue.length, 0, track);
    }
    renderQueueViews();
    showToast(`已插入下一首：${track.title}`);
  }

  function appendTrackToQueue(track) {
    if (!track) return;
    if (!state.queue.length) {
      playTrackFromList([track], 0, { source: { type: "custom", id: "custom", label: "临时队列" } });
      return;
    }
    state.queue.push(track);
    if (!state.originalQueue.some((t) => t.id === track.id)) {
      state.originalQueue.push(track);
    }
    renderQueueViews();
    showToast(`已加入队列末尾：${track.title}`);
  }

  function removeQueueIndex(qIdx) {
    if (qIdx < 0 || qIdx >= state.queue.length) return;
    const removed = state.queue[qIdx];
    const wasCurrent = qIdx === state.currentIndex;
    const wasPlaying = state.isPlaying;
    state.queue.splice(qIdx, 1);

    // Sync originalQueue: remove one matching track entry if no longer in active queue (or matching occurrence).
    if (removed) {
      const origIdx = state.originalQueue.findIndex((t) => t.id === removed.id);
      if (origIdx >= 0 && !state.queue.some((t) => t.id === removed.id)) {
        state.originalQueue.splice(origIdx, 1);
      }
    }

    if (!state.queue.length) {
      state.originalQueue = [];
      state.queueSource = null;
      stopAndResetPlayback();
      renderAll();
      return;
    }

    if (wasCurrent) {
      const nextIdx = Math.min(qIdx, state.queue.length - 1);
      if (wasPlaying) {
        playQueueIndex(nextIdx, { isAutoSkip: false });
      } else {
        stopAndResetPlayback();
        state.currentIndex = nextIdx;
        state.currentTrackId = state.queue[nextIdx].id;
        renderAll();
      }
      return;
    }

    if (qIdx < state.currentIndex) {
      state.currentIndex -= 1;
    }
    renderQueueViews();
  }

  async function clearPlayQueue() {
    if (!state.queue.length) {
      showToast("当前播放队列已为空");
      return;
    }
    const ok = await confirmAction({
      title: "清空播放队列",
      message: "确定清空当前播放队列吗？这不会影响曲库和自建歌单。",
      confirmText: "清空队列",
      danger: true,
    });
    if (!ok) return;
    state.queue = [];
    state.originalQueue = [];
    state.queueSource = null;
    stopAndResetPlayback();
    renderAll();
    showToast("已清空播放队列");
  }

  function handlePlaybackFailure(track, token, reason) {
    if (token !== playToken) return;
    if (retryPendingToken === token || handledErrorToken === token) return;
    handledErrorToken = token;

    // Single stream refresh retry before escalating to auto-skip. `retryPendingToken`
    // locks the 280ms window so <audio> error + play().catch() cannot double-callback.
    if (track && (track.source === "bilibili" || track.isPreview) && retriedPlayToken !== token) {
      retriedPlayToken = token;
      retryPendingToken = token;
      handledErrorToken = -1; // Allow final failure handling if retry fails too
      const resumeAt = audio.currentTime;
      const qn = Number(state.settings.preferredQn || 0);
      const hr = state.settings.enableHiRes !== false ? 1 : 0;
      if (retryTimer) clearTimeout(retryTimer);
      retryTimer = setTimeout(async () => {
        retryTimer = null;
        if (token !== playToken) return;
        retryPendingToken = -1;
        const retryUrl = await buildTrackStreamUrlScoped(track, { qn, hires: hr, retry: true, cacheBust: Date.now() });
        if (token !== playToken) return;
        if (Number.isFinite(resumeAt) && resumeAt > 0) {
          setAudioMetadataOnce(() => {
            if (token !== playToken) return;
            const { start, end } = getTrackClipRange(track, audio.duration);
            const target = end > start ? Math.min(resumeAt, end - 0.3) : resumeAt;
            audio.currentTime = Math.max(start, target);
          });
        }
        audio.src = retryUrl;
        audio.load();
        audio.playbackRate = state.playbackRate;
        audio.play().catch((err) => {
          if (token !== playToken || err?.name === "AbortError") return;
          handlePlaybackFailure(track, token, err?.message || reason);
        });
      }, 280);
      return;
    }

    consecutivePlayErrors += 1;
    state.isLoading = false;
    state.isPlaying = false;
    syncPlaybackStateUI();
    updateMediaSessionState("paused");

    const trackLabel = track?.title ? `「${track.title}」` : "当前曲目";
    const errText = reason || "音频流暂不可用";

    if (state.queue.length > 1 && consecutivePlayErrors < MAX_CONSECUTIVE_PLAY_ERRORS) {
      showToast(`播放失败（${trackLabel}：${errText}），即将自动跳下一首 (${consecutivePlayErrors}/${MAX_CONSECUTIVE_PLAY_ERRORS})`);
      clearAutoSkipTimer();
      autoSkipTimer = setTimeout(() => {
        autoSkipTimer = null;
        if (token !== playToken) return;
        playNext(false, { isAutoSkip: true });
      }, 750);
    } else if (state.queue.length > 1) {
      showToast(`连续 ${consecutivePlayErrors} 首曲目播放失败已停止，请检查网络、登录态或曲目有效性`);
    } else {
      showToast(`播放失败（${trackLabel}）：${errText}`);
    }
  }

  async function playQueueIndex(idx, opts = {}) {
    if (!state.queue.length) return;
    if (idx < 0) idx = state.queue.length - 1;
    if (idx >= state.queue.length) idx = 0;

    const myToken = ++playToken;
    clearAutoSkipTimer();
    clearRetryWindow();
    trimAdvancingToken = -1;
    handledErrorToken = -1;
    retriedPlayToken = -1;
    mvFallbackStage = 0;
    if (!opts.isAutoSkip) {
      consecutivePlayErrors = 0;
    }

    state.currentIndex = idx;
    const track = state.queue[idx];
    // 切歌前先把上一首的合集断点立即落盘（含集尾自动推进判定）。
    if (!opts.skipPrevProgressSave && state.currentTrackId && state.currentTrackId !== track.id) {
      recordCollectionProgress(true);
    }
    state.currentTrackId = track.id;
    state.lastCollectionProgressSaveAt = 0;
    scheduleQueueSnapshotSave();
    if (!state.pendingCollectionSeek && !track.isPreview && !getCurrentCollectionKey() && shouldTrackCollectionProgress(track, "")) {
      const soloEntry = state.collectionProgress[`track:${track.id}`];
      if (soloEntry && soloEntry.lastPositionSec > 5 && !isCollectionTailReached(soloEntry.lastPositionSec, soloEntry.lastDurationSec)) {
        state.pendingCollectionSeek = { trackId: track.id, positionSec: soloEntry.lastPositionSec };
      }
    }
    if (track.isPreview && state.mvMode) {
      state.mvMode = false;
      stopMvVideoStream();
    }
    if (track.isPreview && state.sheetTab === "trim") {
      state.sheetTab = "lyrics";
    }
    state.isLoading = true;
    state.isPlaying = false;
    state.currentQualities = [];
    state.currentHasFlac = false;

    syncPlaybackStateUI();
    renderSheet();

    if (state.settings.visualizer || (state.settings.volumeNorm && state.settings.volumeNorm !== "off")) {
      syncAudioProcessing(false);
    }

    const qn = Number(state.settings.preferredQn || 0);
    const hr = state.settings.enableHiRes !== false ? 1 : 0;
    setAudioMetadataOnce(null);
    const streamUrl = await buildTrackStreamUrlScoped(track, { qn, hires: hr });
    if (myToken !== playToken) return;
    audio.src = streamUrl;
    audio.load();
    audio.playbackRate = state.playbackRate;
    fetchCurrentTrackQualities(track.id, myToken);
    loadTrackLyrics(track.id, "", myToken);
    updateSystemMediaSession(track);

    try {
      await audio.play();
      if (myToken !== playToken) return;
      consecutivePlayErrors = 0;
      state.isPlaying = true;
      state.isLoading = false;
      recordTrackPlayStart(track, myToken);
      const range = getTrackClipRange(track, audio.duration);
      if (range.start > 0 && audio.currentTime < range.start - 0.15) {
        audio.currentTime = range.start;
      }
      syncPlaybackStateUI();
      updateMediaSessionState("playing");
      setTimeout(() => {
        if (myToken === playToken) refreshLibraryMeta();
      }, 3500);
    } catch (err) {
      if (myToken !== playToken) return;
      if (err && err.name === "AbortError") return;
      handlePlaybackFailure(track, myToken, err?.message || "音频流暂不可用");
    }
  }

  async function refreshLibraryMeta() {
    try {
      const data = await api("/api/library");
      const map = new Map(state.tracks.map((t) => [t.id, t]));
      const changedIds = [];
      (data.tracks || []).forEach((nt) => {
        const cur = map.get(nt.id);
        if (cur) {
          let dirty = false;
          if (cur.cached !== nt.cached) { cur.cached = nt.cached; dirty = true; }
          if (nt.quality && cur.quality !== nt.quality) { cur.quality = nt.quality; dirty = true; }
          if (dirty) changedIds.push(nt.id);
        }
      });
      if (data.cache) state.cache = data.cache;
      $("countCached").textContent = state.tracks.filter((t) => t.cached).length;
      updateCachePill(true);
      changedIds.forEach(syncTrackRowBadges);
      if (changedIds.length > 0 && state.view === "cached") {
        renderStage();
      }
      renderDock();
      if (state.sheetOpen) renderSheet();
    } catch (_) {}
  }

  function togglePlayPause() {
    if (!state.currentTrackId) {
      const list = getVisibleTracksForPlayback();
      if (list.length) playTrackFromList(list, 0);
      return;
    }
    if (!audio.getAttribute("src") || (audio.paused && audio.readyState === 0 && !state.isLoading)) {
      const idx = state.currentIndex >= 0 && state.currentIndex < state.queue.length
        ? state.currentIndex
        : state.queue.findIndex((t) => t && t.id === state.currentTrackId);
      if (idx >= 0) {
        playQueueIndex(idx, { isAutoSkip: false });
        return;
      }
      const list = getVisibleTracksForPlayback();
      if (list.length) {
        const listIdx = list.findIndex((t) => t && t.id === state.currentTrackId);
        playTrackFromList(list, listIdx >= 0 ? listIdx : 0);
      }
      return;
    }
    if (state.settings.visualizer || (state.settings.volumeNorm && state.settings.volumeNorm !== "off")) {
      syncAudioProcessing(false);
    }
    if (audio.paused) {
      audio.play().catch((err) => {
        if (err?.name === "AbortError") return;
        showToast(`恢复播放失败：${err?.message || "请重试"}`);
      });
    } else {
      audio.pause();
    }
  }

  function playNext(manual = false, opts = {}) {
    if (!state.queue.length) return;
    const step = computeNextQueueStep({
      originalQueue: state.originalQueue,
      queue: state.queue,
      currentIndex: state.currentIndex,
      currentTrackId: state.currentTrackId,
      mode: state.settings.playMode,
      manual,
      isAutoSkip: !!opts.isAutoSkip,
    });
    if (step.action === "replay") {
      const track = getCurrentTrack();
      const range = getTrackClipRange(track, audio.duration);
      trimAdvancingToken = -1;
      audio.currentTime = range.start;
      audio.play().catch(() => {});
      return;
    }
    if (step.action === "stop_end") {
      clearAutoSkipTimer();
      audio.pause();
      state.isPlaying = false;
      state.isLoading = false;
      syncPlaybackStateUI();
      updateMediaSessionState("paused");
      showToast("当前播放队列已播放完毕");
      return;
    }
    if (step.action === "at_end_manual") {
      showToast("已是当前队列最后一首");
      return;
    }
    if (step.action === "play") {
      if (step.nextQueue) {
        state.queue = step.nextQueue;
      }
      playQueueIndex(step.nextIndex, opts);
    }
  }

  function playPrev() {
    if (!state.queue.length) return;
    const track = getCurrentTrack();
    const trimStart = Math.max(0, Number(track?.trimStart || 0));
    const elapsed = (audio.currentTime || 0) - trimStart;
    const step = computePrevQueueStep({
      queue: state.queue,
      currentIndex: state.currentIndex,
      mode: state.settings.playMode,
      elapsedInTrack: elapsed,
    });
    if (step.action === "restart") {
      audio.currentTime = trimStart;
      if (audio.paused && state.currentTrackId) {
        audio.play().catch(() => {});
      }
      return;
    }
    if (step.action === "play") {
      playQueueIndex(step.prevIndex, { isAutoSkip: false });
    }
  }

  function updateTrimProgressMarkers() {
    const track = getCurrentTrack();
    const range = getTrackClipRange(track, audio.duration);
    if (!track || !range.rawDur) {
      $("progressTrimLeft").style.width = "0%";
      $("progressTrimRight").style.width = "0%";
      return;
    }
    if (range.isChapterClip) {
      $("progressTrimLeft").style.width = "0%";
      $("progressTrimRight").style.width = "0%";
      $("durTimeText").textContent = fmtTime(range.clipDuration);
      return;
    }
    const l = Math.min(95, Math.max(0, (range.start / range.rawDur) * 100));
    const r = range.hasValidEnd && range.end < range.rawDur
      ? Math.min(95, Math.max(0, ((range.rawDur - range.end) / range.rawDur) * 100))
      : 0;
    $("progressTrimLeft").style.width = `${l}%`;
    $("progressTrimRight").style.width = `${r}%`;
    $("durTimeText").textContent = fmtTime(range.hasValidEnd ? range.end : range.rawDur);
  }

  function renderProgressBarAt(curSec) {
    const track = getCurrentTrack();
    const range = getTrackClipRange(track, audio.duration);
    if (!range.rawDur) return;

    let pct = 0;
    let displayCur = curSec;
    let displayDur = range.hasValidEnd ? range.end : range.rawDur;

    if (range.isChapterClip && range.clipDuration > 0) {
      const clamped = Math.min(range.end, Math.max(range.start, curSec));
      pct = ((clamped - range.start) / range.clipDuration) * 100;
      displayCur = clamped - range.start;
      displayDur = range.clipDuration;
    } else {
      pct = Math.min(100, Math.max(0, (curSec / range.rawDur) * 100));
      displayCur = curSec;
    }

    $("progressFill").style.width = `${pct}%`;
    $("progressThumb").style.left = `${pct}%`;
    $("curTimeText").textContent = fmtTime(displayCur);
    $("durTimeText").textContent = fmtTime(displayDur);
    const trackEl = $("progressTrack");
    if (trackEl) {
      trackEl.setAttribute("aria-valuenow", String(Math.round(pct)));
      trackEl.setAttribute("aria-valuetext", `${fmtTime(displayCur)} / ${fmtTime(displayDur)}`);
    }
  }

  audio.addEventListener("play", () => {
    state.isPlaying = true;
    state.isLoading = false;
    consecutivePlayErrors = 0;
    if (state.mvMode && state.sheetOpen && mvVideo.src) {
      if (Math.abs((mvVideo.currentTime || 0) - (audio.currentTime || 0)) > 0.25) {
        mvVideo.currentTime = audio.currentTime || 0;
      }
      mvVideo.play().catch(() => {});
    }
    updateMediaSessionState("playing");
    syncPlaybackStateUI();
  });

  audio.addEventListener("pause", () => {
    state.isPlaying = false;
    state.isLoading = false;
    if (!mvVideo.paused) mvVideo.pause();
    // 暂停立即落盘合集断点（不受 5s 节流限制）。
    recordCollectionProgress(true);
    scheduleQueueSnapshotSave();
    updateMediaSessionState("paused");
    syncPlaybackStateUI();
  });

  audio.addEventListener("seeked", () => {
    if (state.mvMode && state.sheetOpen && mvVideo.src && mvVideo.readyState >= 1) {
      mvVideo.currentTime = audio.currentTime || 0;
    }
    const track = getCurrentTrack();
    const range = getTrackClipRange(track, audio.duration);
    if (!range.hasValidEnd || audio.currentTime < range.end - 0.5) {
      trimAdvancingToken = -1;
    }
    updateMediaSessionPosition();
    syncLyricsProgress(audio.currentTime || 0, true);
  });

  audio.addEventListener("waiting", () => {
    state.isLoading = true;
    renderDock();
  });

  audio.addEventListener("playing", () => {
    state.isLoading = false;
    state.isPlaying = true;
    consecutivePlayErrors = 0;
    recordTrackPlayStart(getCurrentTrack(), playToken);
    updateMediaSessionState("playing");
    syncPlaybackStateUI();
  });

  // 缓冲中暂停 / 恢复的收尾：canplay / stalled 同样必须熄灭 loading 转圈。
  audio.addEventListener("canplay", () => {
    state.isLoading = false;
    renderDock();
  });

  audio.addEventListener("stalled", () => {
    state.isLoading = false;
    renderDock();
  });

  function shouldPersistLoadedMetadataDuration(track, rawDur) {
    if (!track || track.isPreview || track.isChapter || !(rawDur > 0)) return false;
    const knownDur = Number(track.duration || 0);
    if (track.source === "local") {
      return !knownDur || Math.abs(knownDur - rawDur) > 2;
    }
    // 非本地曲目（B 站 / 外部流）仅在原时长缺失时回填，绝不用试看/充电预览流覆盖已知完整时长（D-01 / BW-004）。
    if (knownDur > 0 && (knownDur - rawDur) > 15 && rawDur < knownDur * 0.85) {
      return false;
    }
    return !knownDur;
  }

  audio.addEventListener("loadedmetadata", () => {
    audio.playbackRate = state.playbackRate;
    const track = getCurrentTrack();
    const rawDur = isFinite(audio.duration) ? audio.duration : 0;
    if (shouldPersistLoadedMetadataDuration(track, rawDur)) {
      track.duration = Math.round(rawDur);
      refreshTrackDurationDom(track.id);
      api(`/api/tracks/${track.id}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ duration: track.duration }),
      }).catch(() => {});
    }
    const range = getTrackClipRange(track, rawDur);
    if (track && range.start > 0 && audio.currentTime < range.start - 0.15) {
      audio.currentTime = range.start;
    }
    // 合集续播：元数据就绪后定位到上次听到的秒数。
    consumePendingCollectionSeek(track);
    updateTrimProgressMarkers();
    renderProgressBarAt(audio.currentTime || range.start);
    updateMediaSessionPosition();
  });

  audio.addEventListener("error", () => {
    if (!state.currentTrackId || !audio.getAttribute("src")) return;
    const track = getCurrentTrack();
    handlePlaybackFailure(track, playToken, "音频流加载或解码失败");
  });

  let isDraggingProgress = false;
  let pendingSeekTarget = null;

  audio.addEventListener("timeupdate", () => {
    if (!audio.duration || !isFinite(audio.duration)) return;
    const track = getCurrentTrack();
    const range = getTrackClipRange(track, audio.duration);

    if (range.hasValidEnd && audio.currentTime >= range.end - 0.15) {
      if (state.sleepTimerMode === "track") {
        trimAdvancingToken = playToken;
        audio.pause();
        state.isPlaying = false;
        syncPlaybackStateUI();
        clearSleepTimer("已播完本首，定时关闭");
        return;
      }
      if (normalizePlayMode(state.settings.playMode) === "single") {
        audio.currentTime = range.start;
        if (audio.paused) audio.play().catch(() => {});
        return;
      }
      if (trimAdvancingToken !== playToken) {
        trimAdvancingToken = playToken;
        advanceCollectionProgressForCurrent();
        playNext(false, { skipPrevProgressSave: true });
        return;
      }
    }

    if (!isDraggingProgress) {
      renderProgressBarAt(audio.currentTime);
    }
    // 合集断点：每 5s 节流记录一次。
    recordCollectionProgress(false);
    scheduleQueueSnapshotSave();
    syncLyricsProgress(audio.currentTime);
    updateMediaSessionPosition();
    if (state.mvMode && state.sheetOpen && mvVideo.readyState >= 2 && !audio.paused) {
      if (mvVideo.paused) mvVideo.play().catch(() => {});
      const drift = Math.abs(mvVideo.currentTime - audio.currentTime);
      if (drift > 0.35) mvVideo.currentTime = audio.currentTime;
    }
  });

  audio.addEventListener("ended", () => {
    updateMediaSessionState("paused");
    if (state.sleepTimerMode === "track") {
      audio.pause();
      state.isPlaying = false;
      state.isLoading = false;
      syncPlaybackStateUI();
      clearSleepTimer("已播完本首，定时关闭");
      return;
    }
    // 合集断点：自然播完时推进到下一 P 的 0:00（最后一 P 标记已播完）。
    advanceCollectionProgressForCurrent();
    if (trimAdvancingToken !== playToken) {
      trimAdvancingToken = playToken;
      playNext(false, { skipPrevProgressSave: true });
    }
  });

  for (const img of [$("dockCoverImg"), $("npCover")]) {
    img.addEventListener("load", () => {
      if (img.crossOrigin === "anonymous") updateAmbientFromImage(img);
    });
  }

  // Progress Bar Dragging — Preview during drag, single seek commit on release (W-04 / W-06)
  const progressTrack = $("progressTrack");

  function computeScrubPosition(clientX) {
    const rect = progressTrack.getBoundingClientRect();
    const rawRatio = rect.width > 0 ? Math.min(1, Math.max(0, (clientX - rect.left) / rect.width)) : 0;
    const track = getCurrentTrack();
    const range = getTrackClipRange(track, audio.duration);
    if (!range.rawDur) {
      return { ratio: rawRatio, target: 0, displayTime: 0 };
    }
    const editingTrim = state.sheetOpen && state.sheetTab === "trim";
    if (range.isChapterClip && !editingTrim) {
      const target = range.start + rawRatio * range.clipDuration;
      return { ratio: rawRatio, target, displayTime: target - range.start };
    }
    let target = rawRatio * range.rawDur;
    let ratio = rawRatio;
    if (range.hasTrim && !editingTrim) {
      const clamped = Math.min(range.end, Math.max(range.start, target));
      target = clamped;
      ratio = range.rawDur > 0 ? clamped / range.rawDur : rawRatio;
    }
    return { ratio, target, displayTime: target };
  }

  function previewScrubAt(clientX, updateFill = false) {
    const { ratio, target, displayTime } = computeScrubPosition(clientX);
    $("progressTooltip").style.left = `${ratio * 100}%`;
    $("progressTooltip").textContent = fmtTime(displayTime);
    if (updateFill) {
      pendingSeekTarget = target;
      $("progressFill").style.width = `${ratio * 100}%`;
      $("progressThumb").style.left = `${ratio * 100}%`;
      $("curTimeText").textContent = fmtTime(displayTime);
    }
    return target;
  }

  function commitPendingSeek() {
    if (pendingSeekTarget === null) return;
    const target = pendingSeekTarget;
    pendingSeekTarget = null;
    if (audio.duration && isFinite(audio.duration)) {
      audio.currentTime = Math.min(audio.duration, Math.max(0, target));
    }
  }

  progressTrack.addEventListener("pointermove", (e) => {
    previewScrubAt(e.clientX, isDraggingProgress);
  });

  progressTrack.addEventListener("pointerdown", (e) => {
    if (e.button !== 0) return;
    isDraggingProgress = true;
    progressTrack.classList.add("dragging");
    try { progressTrack.setPointerCapture(e.pointerId); } catch (_) {}
    previewScrubAt(e.clientX, true);
  });

  const endScrub = (e) => {
    if (!isDraggingProgress) return;
    if (e && typeof e.clientX === "number") {
      previewScrubAt(e.clientX, true);
    }
    isDraggingProgress = false;
    progressTrack.classList.remove("dragging");
    if (e && typeof e.pointerId === "number") {
      try { progressTrack.releasePointerCapture(e.pointerId); } catch (_) {}
    }
    commitPendingSeek();
  };

  progressTrack.addEventListener("pointerup", endScrub);
  progressTrack.addEventListener("pointercancel", () => {
    isDraggingProgress = false;
    pendingSeekTarget = null;
    progressTrack.classList.remove("dragging");
  });

  progressTrack.addEventListener("keydown", (e) => {
    if (!["ArrowRight", "ArrowLeft", "ArrowUp", "ArrowDown", "Home", "End"].includes(e.key)) return;
    e.preventDefault();
    e.stopPropagation();
    if (!audio.duration || !isFinite(audio.duration)) return;
    const track = getCurrentTrack();
    const editingTrim = state.sheetOpen && state.sheetTab === "trim";
    const range = getTrackClipRange(track, audio.duration);
    const minSec = range.hasTrim && !editingTrim ? range.start : 0;
    const maxSec = range.hasTrim && !editingTrim ? Math.max(minSec, range.end - 0.1) : audio.duration;
    const step = e.shiftKey ? 15 : 5;
    if (e.key === "ArrowRight" || e.key === "ArrowUp") {
      audio.currentTime = clampAudioSeekTarget((audio.currentTime || 0) + step, track);
    } else if (e.key === "ArrowLeft" || e.key === "ArrowDown") {
      audio.currentTime = clampAudioSeekTarget((audio.currentTime || 0) - step, track);
    } else if (e.key === "Home") {
      audio.currentTime = minSec;
    } else if (e.key === "End") {
      audio.currentTime = Math.max(minSec, maxSec - 1);
    }
  });

  // ===================== Inline MV Master-Slave Sync Engine (W-05) =====================

  function stopMvVideoStream() {
    setMvMetadataOnce(null);
    if (mvVideo.dataset.tid || mvVideo.getAttribute("src")) {
      mvVideo.pause();
      mvVideo.removeAttribute("src");
      mvVideo.dataset.tid = "";
      mvVideo.dataset.qn = "";
      mvVideo.load();
    }
  }

  function ensureMvVideoSynced(track, expectedToken = playToken, forceReload = false, overrideQn = null) {
    if (!track || track.isPreview || track.source !== "bilibili" || !state.mvMode || !state.sheetOpen) return;
    const qn = overrideQn !== null ? overrideQn : Number(state.settings.preferredQn || 0);
    if (forceReload || mvVideo.dataset.tid !== track.id || mvVideo.dataset.qn !== String(qn)) {
      mvVideo.dataset.tid = track.id;
      mvVideo.dataset.qn = String(qn);
      mvVideo.muted = true;
      const mvPath = `/api/video_stream/${track.id}?qn=${qn}${forceReload ? `&t=${Date.now()}` : ""}`;
      mediaUrlAsync(mvPath).then((url) => {
        if (expectedToken !== playToken || mvVideo.dataset.tid !== track.id || !url) return;
        mvVideo.src = url;
        mvVideo.load();
        mvVideo.playbackRate = state.playbackRate;
      }).catch(() => {});
      setMvMetadataOnce(() => {
        if (expectedToken !== playToken || !state.mvMode || !state.sheetOpen) return;
        if (audio.currentTime > 0 && audio.currentTime < (mvVideo.duration || 99999)) {
          mvVideo.currentTime = audio.currentTime;
        }
        if (!audio.paused) mvVideo.play().catch(() => {});
      });
    } else if (!audio.paused && mvVideo.paused && mvVideo.readyState >= 2) {
      if (Math.abs(mvVideo.currentTime - audio.currentTime) > 0.3) {
        mvVideo.currentTime = audio.currentTime;
      }
      mvVideo.play().catch(() => {});
    }
  }

  mvVideo.addEventListener("error", () => {
    if (!state.mvMode || !mvVideo.getAttribute("src")) return;
    const track = getCurrentTrack();
    const myToken = playToken;
    if (track && !track.isPreview && track.source === "bilibili" && state.sheetOpen) {
      const curQn = Number(mvVideo.dataset.qn || 0);
      if (mvFallbackStage === 0 && (curQn === 0 || curQn > 80)) {
        mvFallbackStage = 1;
        showToast("当前 MV 高清流解码失败，正在尝试降级至 1080P…");
        ensureMvVideoSynced(track, myToken, true, 80);
        return;
      }
      if (mvFallbackStage <= 1 && curQn !== 64) {
        mvFallbackStage = 2;
        ensureMvVideoSynced(track, myToken, true, 64);
        return;
      }
    }
    state.mvMode = false;
    state.mvTheater = false;
    stopMvVideoStream();
    renderSheet();
    showToast("MV 视频流加载或解码失败，已自动回退为封面音频模式");
  });

  $("toggleMvBtn").onclick = () => {
    const track = getCurrentTrack();
    if (!state.mvMode && track && track.source !== "bilibili") {
      return showToast("本地音频暂无配套 MV");
    }
    state.mvMode = !state.mvMode;
    mvFallbackStage = 0;
    if (!state.mvMode) {
      state.mvTheater = false;
      stopMvVideoStream();
    }
    renderSheet();
    showToast(state.mvMode ? "已开启内置 MV 同步播放" : "已切回封面模式");
  };

  $("mvExpandBtn").onclick = (e) => {
    e.stopPropagation();
    state.mvTheater = !state.mvTheater;
    renderSheet();
  };
  mvVideo.ondblclick = () => {
    if (state.mvMode) {
      state.mvTheater = !state.mvTheater;
      renderSheet();
    }
  };

  // ===================== Synced Lyrics & System MediaSession (W-03 / W-04 / W-07) =====================

  function clearLyricScrollCooldown() {
    lyricManualScrollUntil = 0;
    if (lyricCooldownTimer) {
      clearTimeout(lyricCooldownTimer);
      lyricCooldownTimer = null;
    }
    const btn = $("lyricBackToCurrentBtn");
    if (btn) btn.style.display = "none";
  }

  function triggerLyricScrollCooldown() {
    if (!state.lyrics.length || isPlainTextLyrics(state.lyrics)) return;
    lyricManualScrollUntil = Date.now() + 4000;
    const btn = $("lyricBackToCurrentBtn");
    if (btn) btn.style.display = "inline-flex";
    if (lyricCooldownTimer) clearTimeout(lyricCooldownTimer);
    lyricCooldownTimer = setTimeout(() => {
      lyricCooldownTimer = null;
      if (Date.now() >= lyricManualScrollUntil) {
        const b = $("lyricBackToCurrentBtn");
        if (b) b.style.display = "none";
      }
    }, 4100);
  }

  function isPlainTextLyrics(lines) {
    return Array.isArray(lines) && lines.length > 0 && lines.every((l) => !l.time || Number(l.time) === 0);
  }

  const lyricsScrollEl = $("lyricsScroll");
  if (lyricsScrollEl) {
    ["wheel", "touchstart", "pointerdown"].forEach((evtName) => {
      lyricsScrollEl.addEventListener(evtName, triggerLyricScrollCooldown, { passive: true });
    });
  }
  const lyricBackBtn = $("lyricBackToCurrentBtn");
  if (lyricBackBtn) {
    lyricBackBtn.onclick = () => {
      clearLyricScrollCooldown();
      syncLyricsProgress(audio.currentTime || 0, true);
    };
  }

  async function loadTrackLyrics(tid, customQ = "", expectedToken = playToken) {
    if (!tid) return;
    if ($("lyricSearchBar")) $("lyricSearchBar").style.display = "none";
    if ($("lyricPasteBar")) $("lyricPasteBar").style.display = "none";
    clearLyricScrollCooldown();
    state.lyrics = [];
    state.activeLyricIdx = -1;
    state.lyricSource = "";
    const tr = getTrackById(tid);
    state.lyricOffset = tr?.isPreview ? 0 : Number(tr?.lyricOffset || 0);
    renderLyricsDOM("正在匹配滚动歌词…");

    try {
      let url;
      if (tr?.isPreview) {
        const params = new URLSearchParams({
          bvid: tr.bvid || "",
          cid: String(Number(tr.cid || 0)),
          title: tr.title || "",
          artist: tr.artist || "",
        });
        if (customQ) params.set("q", customQ);
        url = `/api/tracks/preview/lyrics?${params.toString()}`;
      } else {
        url = customQ
          ? `/api/tracks/${tid}/lyrics?q=${encodeURIComponent(customQ)}`
          : `/api/tracks/${tid}/lyrics`;
      }
      const res = await api(url);
      if (state.currentTrackId !== tid || expectedToken !== playToken) return;
      state.lyrics = res.lines || [];
      state.lyricSource = res.source || "";
      if (!customQ && typeof res.offset === "number") state.lyricOffset = res.offset;
      const emptyHint = "暂未找到现成歌词，可点击上方「换词」或「自贴」快速补齐";
      renderLyricsDOM(state.lyrics.length ? "" : emptyHint);
      syncLyricsProgress(audio.currentTime || 0, true);
    } catch (_) {
      if (state.currentTrackId === tid && expectedToken === playToken) {
        renderLyricsDOM("暂未匹配到时间轴歌词");
      }
    }
  }

  function renderLyricsDOM(emptyMsg = "") {
    const box = $("lyricsScroll");
    const srcEl = $("lyricsSource");
    $("lyricOffsetVal").textContent = `${state.lyricOffset >= 0 ? "+" : ""}${state.lyricOffset.toFixed(1)}s`;

    if (!state.lyrics.length) {
      box.classList.remove("plain-mode");
      clearLyricScrollCooldown();
      const tr = getCurrentTrack();
      const showActions = !emptyMsg.includes("正在匹配") && !tr?.isPreview;
      const showAiTranscribe = state.capabilities.whisperTranscribe !== false;
      box.innerHTML = `
        <div class="lyrics-empty">
          <div>${escapeHtml(emptyMsg || "暂无歌词")}</div>
          ${showActions && tr ? `
            <div class="lyrics-empty-actions">
              ${showAiTranscribe ? `<button class="tiny-pill-btn lyric-act-pill" id="emptyAiTranscribeBtn"><svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M8 2.4 9.2 6l3.6 1.2L9.2 8.4 8 12 6.8 8.4 3.2 7.2 6.8 6 8 2.4Z" stroke="currentColor" stroke-width="1.35" stroke-linejoin="round"/></svg><span>本地 AI 听写歌词</span></button>` : ""}
              <button class="tiny-pill-btn lyric-act-pill" id="emptySearchLyricBtn"><svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><circle cx="7.2" cy="7.2" r="4.2" stroke="currentColor" stroke-width="1.4"/><path d="m10.5 10.5 2.7 2.7" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/></svg><span>换词搜原曲</span></button>
              <button class="tiny-pill-btn lyric-act-pill" id="emptyPasteLyricBtn"><svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><rect x="4" y="3.5" width="8" height="10" rx="1.6" stroke="currentColor" stroke-width="1.35"/><path d="M6.2 3.5v-.8a1 1 0 0 1 1-1h1.6a1 1 0 0 1 1 1v.8M6.2 7h3.6M6.2 9.6h2.8" stroke="currentColor" stroke-width="1.3" stroke-linecap="round"/></svg><span>粘贴 / 导入歌词</span></button>
              ${state.mvMode ? `<button class="tiny-pill-btn lyric-act-pill" id="emptyTheaterMvBtn"><svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><rect x="2.2" y="3.5" width="11.6" height="9" rx="1.8" stroke="currentColor" stroke-width="1.35"/><path d="m6.8 6.4 3.2 1.6-3.2 1.6V6.4Z" fill="currentColor"/></svg><span>切大屏纯享 MV</span></button>` : ""}
            </div>
          ` : ""}
        </div>
      `;
      srcEl.textContent = "";
      if (showActions && tr) {
        const aiBtn = $("emptyAiTranscribeBtn");
        const pasteBtn = $("emptyPasteLyricBtn");
        const searchBtn = $("emptySearchLyricBtn");
        const theaterBtn = $("emptyTheaterMvBtn");
        if (aiBtn) aiBtn.onclick = () => transcribeTrackLyrics(tr.id);
        if (pasteBtn) pasteBtn.onclick = () => $("lyricPasteToggleBtn").click();
        if (searchBtn) searchBtn.onclick = () => $("lyricSearchToggleBtn").click();
        if (theaterBtn) theaterBtn.onclick = () => { state.mvTheater = true; renderSheet(); };
      }
      return;
    }

    const plainMode = isPlainTextLyrics(state.lyrics);
    box.classList.toggle("plain-mode", plainMode);
    box.innerHTML = "";
    const frag = document.createDocumentFragment();
    state.lyrics.forEach((line, idx) => {
      const div = document.createElement("div");
      div.className = "lyric-line";
      div.dataset.idx = idx;
      if (!plainMode) {
        div.title = `点击跳唱 ${fmtTime(Math.max(0, line.time - state.lyricOffset))}${state.mvMode ? "（音画同步跳转）" : ""}`;
      }
      div.innerHTML = `
        <div class="lyric-main">${escapeHtml(line.text)}</div>
        ${line.trans ? `<div class="lyric-trans">${escapeHtml(line.trans)}</div>` : ""}
        ${plainMode ? "" : `<span class="lyric-line-ts">${fmtTime(line.time)}</span>`}
      `;
      if (!plainMode) {
        div.onclick = () => {
          if (audio.duration) {
            clearLyricScrollCooldown();
            audio.currentTime = Math.max(0, line.time - state.lyricOffset);
            if (audio.paused) audio.play().catch(() => {});
          }
        };
      }
      frag.appendChild(div);
    });
    box.appendChild(frag);
    srcEl.textContent = state.lyricSource
      ? `词源：${state.lyricSource}${plainMode ? "（纯文本静态歌词）" : ""}`
      : (plainMode ? "纯文本静态歌词" : "");
  }

  async function searchLyricCandidates(tid, q = "") {
    const list = $("lyricCandidates");
    if (!tid || !list) return;
    const tr = getTrackById(tid);
    if (tr?.isPreview) {
      list.innerHTML = `<div class="lyric-paste-hint">试听曲目暂不支持自定义歌词，加入曲库后可保存</div>`;
      return;
    }
    list.setAttribute("aria-busy", "true");
    list.innerHTML = `
      <div class="sr-only">正在搜索网易云、LRCLIB 与 B 站字幕候选…</div>
      ${Array.from({ length: 3 }, () => `
        <div class="cand-skeleton-item" aria-hidden="true">
          <div class="cand-sk-lines">
            <div class="skeleton-box cand-sk-title"></div>
            <div class="skeleton-box cand-sk-sub"></div>
          </div>
          <div class="skeleton-box cand-sk-tag"></div>
        </div>
      `).join("")}
    `;
    try {
      const url = q
        ? `/api/tracks/${tid}/lyrics/search?q=${encodeURIComponent(q)}`
        : `/api/tracks/${tid}/lyrics/search`;
      const res = await api(url);
      if (state.currentTrackId !== tid) return;
      list.removeAttribute("aria-busy");
      const cands = res.candidates || [];
      if (!cands.length) {
        list.innerHTML = `<div class="lyric-paste-hint">没有搜到匹配歌词，试试换个关键词或点右上角「自贴」</div>`;
        return;
      }
      list.innerHTML = "";
      cands.forEach((c) => {
        const item = document.createElement("div");
        item.className = "lyric-cand-item";
        item.tabIndex = 0;
        item.setAttribute("role", "button");
        item.title = "仅切换右侧歌词版本，不影响当前视频/音频播放";
        item.innerHTML = `
          <div class="lyric-cand-main">
            <div class="lyric-cand-title">${escapeHtml(c.title || c.source)} · ${escapeHtml(c.artist || "")}</div>
            <div class="lyric-cand-sub">${escapeHtml(c.preview || "")}</div>
          </div>
          <span class="lyric-cand-tag">${c.hasTrans ? "双语 " : ""}${c.lineCount} 句</span>
        `;
        const applyCand = async () => {
          if (getTrackById(tid)?.isPreview) {
            showToast("试听曲目请先加入曲库后再切换歌词");
            return;
          }
          try {
            const saved = await api(`/api/tracks/${tid}/lyrics`, {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ lines: c.lines, source: c.source, custom: false }),
            });
            if (state.currentTrackId !== tid) return;
            state.lyrics = saved.lines || c.lines;
            state.lyricSource = saved.source || c.source;
            state.activeLyricIdx = -1;
            clearLyricScrollCooldown();
            $("lyricSearchBar").style.display = "none";
            renderLyricsDOM();
            syncLyricsProgress(audio.currentTime || 0, true);
            showToast(`已切换歌词：${state.lyricSource}`);
          } catch (err) {
            showToast(`切换歌词失败：${err.message}`);
          }
        };
        item.onclick = applyCand;
        item.onkeydown = (e) => {
          if (e.key === "Enter" || e.key === " ") {
            e.preventDefault();
            applyCand();
          }
        };
        list.appendChild(item);
      });
    } catch (err) {
      list.removeAttribute("aria-busy");
      list.innerHTML = `<div class="lyric-paste-hint">搜索失败：${escapeHtml(err.message || "网络异常")}</div>`;
    }
  }

  async function transcribeTrackLyrics(tid) {
    if (!tid) return;
    if (getTrackById(tid)?.isPreview) {
      return showToast("试听曲目请先加入曲库后再进行 AI 听写");
    }
    if (state.capabilities.whisperTranscribe === false) {
      return showToast("当前桌面版未内置 Whisper AI 听写，请使用「换词」或「自贴」歌词");
    }
    renderLyricsDOM("正在用本地 Whisper AI 听写音频生成时间轴歌词，请稍候…");
    try {
      const res = await api(`/api/tracks/${tid}/lyrics/transcribe`, { method: "POST" });
      if (state.currentTrackId !== tid) return;
      state.lyrics = res.lines || [];
      state.lyricSource = res.source || "本地 Whisper AI 听写";
      state.activeLyricIdx = -1;
      clearLyricScrollCooldown();
      renderLyricsDOM(state.lyrics.length ? "" : "未识别到人声歌词");
      syncLyricsProgress(audio.currentTime || 0, true);
      showToast(`AI 听写完成，共 ${state.lyrics.length} 句歌词`);
    } catch (err) {
      if (state.currentTrackId === tid) {
        renderLyricsDOM(`AI 听写失败：${err.message || "请重试或手动自贴歌词"}`);
      }
    }
  }

  function syncLyricsProgress(curSec, forceScroll = false) {
    if (!state.lyrics.length || !state.sheetOpen || state.sheetTab !== "lyrics") return;
    if (isPlainTextLyrics(state.lyrics)) return;
    const t = curSec + state.lyricOffset + 0.18;
    let active = -1;
    for (let i = 0; i < state.lyrics.length; i++) {
      if (state.lyrics[i].time <= t) active = i;
      else break;
    }
    if (active === state.activeLyricIdx && !forceScroll) return;
    state.activeLyricIdx = active;
    const nodes = $("lyricsScroll").querySelectorAll(".lyric-line");
    nodes.forEach((el, i) => el.classList.toggle("active", i === active));
    const allowAutoScroll = forceScroll || Date.now() >= lyricManualScrollUntil;
    if (allowAutoScroll && active >= 0 && nodes[active]) {
      nodes[active].scrollIntoView({
        behavior: prefersReducedMotion() ? "auto" : "smooth",
        block: "center",
      });
    }
  }

  let mediaSessionArtworkUrl = "";
  let mediaSessionArtworkSeq = 0;

  function revokeMediaSessionArtwork() {
    if (mediaSessionArtworkUrl) {
      try { URL.revokeObjectURL(mediaSessionArtworkUrl); } catch (_) {}
      mediaSessionArtworkUrl = "";
    }
  }

  async function updateSystemMediaSession(track) {
    if (!("mediaSession" in navigator) || !track) return;
    // 先把封面转成本地 blob: URL 再交给 OS MediaSession，避免带令牌的远程 URL 外泄。
    const seq = ++mediaSessionArtworkSeq;
    revokeMediaSessionArtwork();
    let artwork = [{ src: new URL("/icon.png", window.location.origin).href, sizes: "512x512", type: "image/png" }];
    try {
      if (track.coverProxy) {
        const coverUrl = await mediaUrlAsync(track.coverProxy);
        if (coverUrl) {
          const resp = await fetch(coverUrl);
          if (!resp.ok) throw new Error(`MediaSession cover HTTP ${resp.status}`);
          const blob = await resp.blob();
          if (seq === mediaSessionArtworkSeq) {
            mediaSessionArtworkUrl = URL.createObjectURL(blob);
            artwork = [{ src: mediaSessionArtworkUrl, sizes: "512x512", type: blob.type || "image/jpeg" }];
          }
        }
      }
    } catch (_) {}
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: track.title || "BiliWave",
        artist: track.artist || "B 站音频",
        album: track.album || "BiliWave",
        artwork,
      });
      navigator.mediaSession.setActionHandler("play", () => audio.play().catch(() => {}));
      navigator.mediaSession.setActionHandler("pause", () => audio.pause());
      navigator.mediaSession.setActionHandler("previoustrack", () => playPrev());
      navigator.mediaSession.setActionHandler("nexttrack", () => playNext(true));
      navigator.mediaSession.setActionHandler("seekto", (d) => {
        if (d.seekTime != null && isFinite(d.seekTime)) {
          audio.currentTime = clampAudioSeekTarget(d.seekTime);
        }
      });
      navigator.mediaSession.setActionHandler("seekbackward", (d) => {
        audio.currentTime = clampAudioSeekTarget((audio.currentTime || 0) - (d.seekOffset || 5));
      });
      navigator.mediaSession.setActionHandler("seekforward", (d) => {
        audio.currentTime = clampAudioSeekTarget((audio.currentTime || 0) + (d.seekOffset || 5));
      });
    } catch (_) {}
  }

  function updateMediaSessionState(playbackState) {
    if (!("mediaSession" in navigator)) return;
    try {
      navigator.mediaSession.playbackState = playbackState;
      updateMediaSessionPosition();
    } catch (_) {}
  }

  function updateMediaSessionPosition() {
    if (!("mediaSession" in navigator) || !audio.duration || !isFinite(audio.duration)) return;
    try {
      navigator.mediaSession.playbackState = audio.paused ? "paused" : "playing";
      if (typeof navigator.mediaSession.setPositionState === "function") {
        navigator.mediaSession.setPositionState({
          duration: audio.duration,
          playbackRate: audio.playbackRate || 1,
          position: Math.min(audio.duration, Math.max(0, audio.currentTime || 0)),
        });
      }
    } catch (_) {}
  }

  // ===================== B 站收藏夹 =====================

  function initialFavState() {
    return {
      favFolders: [],
      favCategory: "all",
      favSelectedFolderId: null,
      favSelectedFolderKind: "",
      favItems: [],
      favPage: 0,
      favHasMore: false,
      favLoading: false,
      favError: "",
      favExpired: false,
      favSelectMode: false,
      favSelectedKeys: new Set(),
    };
  }

  function resetFavState(expired = false) {
    ++authRevision;
    ++favSeq;
    Object.assign(state, initialFavState());
    state.favExpired = expired;
    if (typeof batchSubState !== "undefined") {
      batchSubState.selectedKeys.clear();
      batchSubState.filter = "";
    }
    $("favCreatePl").checked = false;
    $("favStrip").replaceChildren();
    if (state.view === "bili_fav") renderStage();
  }

  function currentFavFolder() {
    return state.favFolders.find((folder) =>
      folder.id === state.favSelectedFolderId &&
      (!state.favSelectedFolderKind || (folder.kind || "created") === state.favSelectedFolderKind)
    ) || state.favFolders.find((folder) => folder.id === state.favSelectedFolderId);
  }

  function getVisibleFavItems() {
    const keyword = state.search.trim().toLowerCase();
    if (!keyword) return state.favItems;
    return state.favItems.filter((item) =>
      [item.title, item.artist].some((value) => (value || "").toLowerCase().includes(keyword))
    );
  }

  function setFavSelectMode(enabled) {
    state.favSelectMode = enabled;
    state.favSelectedKeys.clear();
    $("favCreatePl").checked = false;
  }

  function toggleFavSelection(item) {
    if (state.favImporting) return;
    const key = buildPreviewTrackId(item.bvid, item.cid);
    if (!state.favSelectedKeys.delete(key)) state.favSelectedKeys.add(key);
  }

  function selectFavItems(onlyNew) {
    if (state.favImporting) return;
    state.favSelectedKeys.clear();
    for (const item of getVisibleFavItems()) {
      if (!onlyNew || !findLibraryTrackForItem(item)) {
        state.favSelectedKeys.add(buildPreviewTrackId(item.bvid, item.cid));
      }
    }
  }

  function leaveFavView() {
    if (state.view !== "bili_fav") return;
    ++favSeq;
    state.favLoading = false;
    setFavSelectMode(false);
    $("recommendGrid").replaceChildren();
    $("favStrip").replaceChildren();
  }

  function handleFavError(err) {
    state.favLoading = false;
    // core.api 会将后端的 error 文本作为异常消息，可能没有 HTTP 状态码。
    if (err.status === 401 || /\b401\b|未授权的本地会话请求|未登录|请先.*登录|登录.*(失效|过期)|-101|unauthorized/i.test(err.message)) {
      state.settings.hasCookie = false;
      state.settings.user = null;
      resetFavState(true);
      updateAudioModeUI();
      return;
    }
    state.favError = err.message || "网络异常";
    renderStage();
  }

  async function loadFavFolders(force = false) {
    if (!state.settings.hasCookie || state.favExpired || state.favImporting) return;
    if (!force && state.favFolders.length) {
      if (!state.favPage && !state.favLoading) {
        const cur = currentFavFolder();
        return loadFavItems(state.favSelectedFolderId, false, cur?.kind || "");
      }
      return;
    }
    const seq = ++favSeq;
    const previousId = state.favSelectedFolderId;
    const previousKind = state.favSelectedFolderKind;
    setFavSelectMode(false);
    state.favLoading = true;
    state.favError = "";
    state.favItems = [];
    state.favFolders = [];
    state.favPage = 0;
    state.favHasMore = false;
    renderStage();
    try {
      const res = await api("/api/fav/folders?include_collected=1");
      if (seq !== favSeq) return;
      const created = res.folders || [];
      const collected = res.collectedFolders || [];
      state.favFolders = [...created, ...collected];
      if (state.favCategory === "collected" && !collected.length) {
        state.favCategory = "all";
      }
      const folder = state.favFolders.find((f) =>
        f.id === previousId && (!previousKind || (f.kind || "created") === previousKind)
      ) || state.favFolders.find((f) => !f.invalid) || state.favFolders[0];
      if (folder) return loadFavItems(folder.id, false, folder.kind || "");
      state.favSelectedFolderId = null;
      state.favSelectedFolderKind = "";
      state.favLoading = false;
      renderStage();
    } catch (err) {
      if (seq === favSeq) handleFavError(err);
    }
  }

  async function loadFavItems(folderId, append = false, explicitKind = "") {
    if (state.favImporting || !state.settings.hasCookie) return;
    if (append && (state.favLoading || !state.favHasMore)) return;
    const seq = ++favSeq;
    const targetFolder = state.favFolders.find((f) =>
      f.id === folderId && (!explicitKind || (f.kind || "") === explicitKind)
    ) || state.favFolders.find((f) => f.id === folderId);
    if (!append) {
      setFavSelectMode(false);
      state.favSelectedFolderId = folderId;
      state.favSelectedFolderKind = explicitKind || targetFolder?.kind || "";
      state.favItems = [];
      state.favPage = 0;
      state.favHasMore = false;
      $("stageScroll").scrollTop = 0;
    }
    const page = state.favPage + 1;
    state.favLoading = true;
    state.favError = "";
    renderStage();
    try {
      const kindToUse = explicitKind || state.favSelectedFolderKind || targetFolder?.kind || "";
      let reqUrl = `/api/fav/items?media_id=${encodeURIComponent(folderId)}&page=${page}`;
      if (kindToUse === "season") {
        reqUrl += "&kind=season";
        if (targetFolder?.upperMid) {
          reqUrl += `&mid=${encodeURIComponent(targetFolder.upperMid)}`;
        }
      }
      const res = await api(reqUrl);
      if (seq !== favSeq) return;
      const merged = mergeDiscoverItems(state.favItems, res.items);
      state.favHasMore = !!res.hasMore && (!append || merged.length > state.favItems.length);
      state.favItems = merged;
      state.favPage = page;
      state.favLoading = false;
      renderStage();
    } catch (err) {
      if (seq === favSeq) handleFavError(err);
    }
  }

  function syncFavBatchBar() {
    const count = state.favSelectedKeys.size;
    $("favSelectedCount").textContent = `已选 ${count} 首`;
    $("favConfirmBtn").textContent = state.favImporting ? `正在解析并导入 ${count} 首…` : "确认导入";
    $("favBatchBar").querySelectorAll("button, input").forEach((control) => {
      control.disabled = state.favImporting;
    });
    $("favConfirmBtn").disabled = state.favImporting || state.favLoading || !count;
  }

  function favEmptyState() {
    if (state.favExpired) return ["B 站登录态已过期，请重新登录", "重新登录", () => openLoginModal(false)];
    if (!state.settings.hasCookie) return ["登录后即可查看 B 站收藏夹", "扫码 / Cookie 登录", () => openLoginModal(false)];
    if (state.favError) return [`加载失败：${state.favError}`, "重试", () => loadFavFolders(true)];
    if (!state.favFolders.length) return ["当前账号下暂无收藏夹", "刷新", () => loadFavFolders(true)];
    if (!state.favItems.length) return ["当前收藏夹暂无可播放视频", "刷新收藏夹", () => loadFavFolders(true)];
    return ["未找到匹配的曲目", "清除筛选", () => clearLocalSearch()];
  }

  function renderFavView() {
    const folder = currentFavFolder();
    const visible = getVisibleFavItems();
    const busy = state.favLoading || state.favImporting;
    const isSeason = folder?.kind === "season";
    const isCollected = !!folder?.kind;
    $("heroKicker").textContent = isSeason
      ? "我追的 B 站合集"
      : isCollected
        ? "我追的 B 站收藏夹"
        : "B 站个人收藏与订阅合集";
    $("heroTitle").textContent = folder?.title || "B 站收藏夹";
    const upperTag = folder?.upperName ? `UP：${folder.upperName} · ` : "";
    $("heroSub").textContent = !state.settings.hasCookie || state.favExpired
      ? "登录 B 站账号后，可直接试听或批量导入个人收藏夹与「我追的合集/收藏夹」"
      : folder
        ? `${upperTag}已加载 ${state.favItems.length} 首有效视频（共 ${folder.count} 项）· 已在曲库 ${state.favItems.filter(findLibraryTrackForItem).length} 首`
        : state.favLoading ? "正在读取收藏夹与订阅合集…" : "";
    $("favPlayBtn").disabled = busy || !visible.length;
    if ($("favImportWholeBtn")) {
      $("favImportWholeBtn").disabled = busy || !folder || !!folder.invalid || folder.count <= 0;
      $("favImportWholeBtn").textContent = isSeason ? "导入整套合集" : "导入整套";
    }
    if ($("favBatchFoldersBtn")) {
      $("favBatchFoldersBtn").disabled = busy || !state.settings.hasCookie || state.favExpired || !state.favFolders.length;
    }
    const favUnavailable = !state.settings.hasCookie && !state.favFolders.length && !state.favItems.length;
    $("favSelectBtn").disabled = busy || !state.favItems.length || favUnavailable;
    $("favSelectBtn").textContent = state.favSelectMode ? "退出多选" : "多选单曲";
    $("favSelectBtn").setAttribute("aria-pressed", String(state.favSelectMode));
    $("favRefreshBtn").disabled = busy || !state.settings.hasCookie || state.favExpired || favUnavailable;
    if (state.favSelectMode) syncFavBatchBar();

    const createdList = state.favFolders.filter((f) => !f.kind);
    const collectedList = state.favFolders.filter((f) => !!f.kind);
    if (!collectedList.length && state.favCategory === "collected") {
      state.favCategory = "all";
    }
    if ($("favCategoryBar")) {
      $("favCategoryBar").style.display = collectedList.length ? "flex" : "none";
      if ($("favCatCountAll")) $("favCatCountAll").textContent = `(${state.favFolders.length})`;
      if ($("favCatCountCollected")) $("favCatCountCollected").textContent = `(${collectedList.length})`;
      if ($("favCatCountCreated")) $("favCatCountCreated").textContent = `(${createdList.length})`;
      document.querySelectorAll("#favCategoryBar [data-favcat]").forEach((btn) => {
        btn.classList.toggle("active", btn.dataset.favcat === (state.favCategory || "all"));
      });
    }

    const filteredFolders = state.favCategory === "collected"
      ? collectedList
      : state.favCategory === "created"
        ? createdList
        : state.favFolders;

    const strip = $("favStrip");
    const scrollLeft = strip.scrollLeft;
    strip.replaceChildren();
    for (const entry of filteredFolders) {
      const pill = document.createElement("button");
      const active = entry === folder;
      pill.className = `up-pill${active ? " active" : ""}${entry.invalid ? " is-invalid" : ""}`;
      pill.setAttribute("aria-pressed", String(active));
      if (entry.kind === "season") {
        pill.innerHTML = `<span class="fav-pill-badge">合集</span>${escapeHtml(entry.title)} (${entry.count})`;
      } else if (entry.kind === "collected_folder") {
        pill.innerHTML = `<span class="fav-pill-badge">订阅</span>${escapeHtml(entry.title)} (${entry.count})`;
      } else {
        pill.textContent = `${entry.title} (${entry.count})`;
      }
      if (entry.upperName) {
        pill.title = `${entry.title} · UP: ${entry.upperName} (${entry.count})`;
      }
      pill.disabled = state.favImporting;
      pill.onclick = () => loadFavItems(entry.id, false, entry.kind || "");
      strip.appendChild(pill);
    }
    strip.scrollLeft = scrollLeft;

    if (state.search.trim() && folder) {
      $("filterStatusBar").style.display = "flex";
      $("filterStatusText").textContent = `当前列表内筛选：${state.search.trim()} · ${visible.length} 首匹配`;
    }
    const [message, label, action] = favEmptyState();
    renderCardsIntoRecommendGrid(visible, "正在读取收藏夹与合集…", {
      loading: state.favLoading,
      selectionMode: state.favSelectMode,
      selectedKeys: state.favSelectedKeys,
      onToggleSelect(item) {
        toggleFavSelection(item);
        syncFavBatchBar();
      },
      emptyHtml: `<div class="rec-empty-tip fav-empty">${escapeHtml(message)}
        <button class="pill-action primary" id="favEmptyAction">${label}</button></div>`,
    });
    if ($("favEmptyAction")) $("favEmptyAction").onclick = action;
    const more = $("recommendLoadMoreBtn");
    more.style.display = state.favItems.length || state.favHasMore ? "inline-flex" : "none";
    more.disabled = busy || !state.favHasMore;
    more.textContent = state.favLoading ? "加载中…" : !state.favHasMore ? "已加载全部"
      : state.favError ? "加载失败，点击重试" : "加载更多";
  }

  async function importFavSelection() {
    if (state.favImporting || state.favLoading || !state.favSelectMode) return;
    const rawSelected = state.favItems.filter((item) => state.favSelectedKeys.has(buildPreviewTrackId(item.bvid, item.cid)));
    if (!rawSelected.length) return;
    const revision = authRevision;
    const folder = currentFavFolder();
    const folderTitle = folder?.title || "收藏夹";
    const items = folder?.kind === "season"
      ? rawSelected.map((item, idx) => ({
          ...item,
          page: idx + 1,
          album: folderTitle,
          collectionId: `bili_season_${folder.id}`,
          collectionTitle: folderTitle,
        }))
      : rawSelected;
    const createPl = $("favCreatePl").checked;
    let imported = false;
    state.favImporting = true;
    renderStage();
    try {
      const data = await api("/api/tracks/import", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ items, newPlaylistName: createPl ? folderTitle.slice(0, 28) : null }),
      });
      imported = true;
      if (revision === authRevision) setFavSelectMode(false);
      await loadLibrary();
      if (revision !== authRevision) return;
      showToast(`已从${folder?.kind === "season" ? "合集" : "收藏夹"}导入 ${data.added.length} 首曲目${data.playlist ? "并创建歌单" : ""}`);
    } catch (err) {
      if (revision !== authRevision) return;
      const action = imported ? "已导入，曲库刷新失败" : "导入失败";
      showToast(`${action}：${err.message}`);
    } finally {
      state.favImporting = false;
      if (state.view === "bili_fav") {
        renderStage();
        if (revision !== authRevision && !state.favFolders.length) loadFavFolders(true);
      }
    }
  }

  function favFolderCompositeKey(folder) {
    return `${folder.kind || "created"}:${folder.id}`;
  }

  async function fetchAllItemsForFolderEntry(folder) {
    let url = `/api/fav/items?media_id=${encodeURIComponent(folder.id)}&all=1`;
    if (folder.kind === "season") {
      url += "&kind=season";
      if (folder.upperMid) url += `&mid=${encodeURIComponent(folder.upperMid)}`;
    } else if (folder.kind) {
      url += `&kind=${encodeURIComponent(folder.kind)}`;
    }
    const res = await api(url);
    return Array.isArray(res?.items) ? res.items : [];
  }

  async function importWholeCurrentFavFolder() {
    const folder = currentFavFolder();
    if (!folder || state.favImporting || state.favLoading) return;
    if (folder.invalid || folder.count <= 0) {
      return showToast("该合集或收藏夹为空或已失效");
    }
    const revision = authRevision;
    const btn = $("favImportWholeBtn");
    state.favImporting = true;
    renderStage();
    await withBusy(btn, "拉取整套中…", async () => {
      try {
        const allItems = await fetchAllItemsForFolderEntry(folder);
        if (revision !== authRevision) return;
        if (!allItems.length) {
          showToast("未获取到有效音频条目");
          return;
        }
        const colPrefix = folder.kind === "season" ? "bili_season" : "bili_fav";
        const colId = `${colPrefix}_${folder.id}`;
        const colTitle = (folder.title || "B站合集").trim();
        const enriched = allItems.map((item, idx) => ({
          ...item,
          page: idx + 1,
          album: colTitle,
          collectionId: colId,
          collectionTitle: colTitle,
        }));
        const data = await api("/api/tracks/import", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ items: enriched, newPlaylistName: null }),
        });
        if (revision !== authRevision) return;
        await loadLibrary();
        if (revision !== authRevision) return;
        showToast(`已整套导入《${colTitle}》共 ${data.added.length} 首（已收拢为曲库合集）`);
      } catch (err) {
        if (revision !== authRevision) return;
        showToast(`整套导入失败：${err.message}`);
      } finally {
        state.favImporting = false;
        if (state.view === "bili_fav") {
          if (revision === authRevision) {
            renderStage();
          } else if (state.settings.hasCookie && !state.favExpired && !state.favFolders.length) {
            loadFavFolders(true);
          }
        }
      }
    });
  }

  const batchSubState = {
    tab: "collected",
    filter: "",
    selectedKeys: new Set(),
    running: false,
    loadingDirs: false,
  };

  function getBatchSubVisibleFolders() {
    const q = batchSubState.filter.trim().toLowerCase();
    return state.favFolders.filter((folder) => {
      if (batchSubState.tab === "collected" && !folder.kind) return false;
      if (batchSubState.tab === "created" && !!folder.kind) return false;
      if (!q) return true;
      return [folder.title, folder.upperName]
        .some((v) => String(v || "").toLowerCase().includes(q));
    });
  }

  function syncBatchSubSummaryUI() {
    let selectedFolders = 0;
    let totalTracks = 0;
    for (const folder of state.favFolders) {
      if (batchSubState.selectedKeys.has(favFolderCompositeKey(folder)) && !folder.invalid && folder.count > 0) {
        selectedFolders++;
        totalTracks += Number(folder.count || 0);
      }
    }
    if ($("batchSubSummary")) {
      $("batchSubSummary").textContent = `已选 ${selectedFolders} 个 · 约 ${totalTracks} 首`;
    }
    if ($("confirmBatchSubscribedBtn") && !batchSubState.running) {
      $("confirmBatchSubscribedBtn").disabled = selectedFolders === 0 || batchSubState.loadingDirs;
      $("confirmBatchSubscribedBtn").textContent = selectedFolders > 0
        ? `批量导入 (${selectedFolders} 个)`
        : "开始批量导入";
    }
    if ($("closeBatchSubscribedModalBtn")) {
      $("closeBatchSubscribedModalBtn").disabled = !!batchSubState.running;
    }
    if ($("cancelBatchSubscribedBtn")) {
      $("cancelBatchSubscribedBtn").disabled = !!batchSubState.running;
    }
  }

  function renderBatchSubscribedModal() {
    document.querySelectorAll("#batchSubTabGroup [data-bsubtab]").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.bsubtab === batchSubState.tab);
    });
    const listEl = $("batchSubList");
    if (!listEl) return;
    listEl.replaceChildren();

    if (batchSubState.loadingDirs) {
      listEl.innerHTML = `<div class="batch-sub-empty">正在读取你的 B 站收藏夹与「我追的合集/收藏夹」…</div>`;
      syncBatchSubSummaryUI();
      return;
    }

    const visible = getBatchSubVisibleFolders();
    if (!visible.length) {
      const emptyMsg = !state.favFolders.length
        ? "当前账号下暂无收藏夹或订阅合集"
        : batchSubState.tab === "collected"
          ? "暂无订阅的「我追的合集/收藏夹」，可切换到「全部」查看自建收藏夹"
          : "没有匹配的合集或收藏夹";
      listEl.innerHTML = `<div class="batch-sub-empty">${escapeHtml(emptyMsg)}</div>`;
      syncBatchSubSummaryUI();
      return;
    }

    for (const folder of visible) {
      const key = favFolderCompositeKey(folder);
      const disabled = !!folder.invalid || folder.count <= 0 || batchSubState.running;
      const checked = !folder.invalid && folder.count > 0 && batchSubState.selectedKeys.has(key);
      const row = document.createElement("label");
      row.className = `batch-sub-item${checked ? " is-selected" : ""}${disabled ? " is-disabled" : ""}`;
      const badgeClass = folder.kind === "season"
        ? "batch-sub-kind is-season"
        : folder.kind === "collected_folder"
          ? "batch-sub-kind is-collected"
          : "batch-sub-kind";
      const badgeLabel = folder.kind === "season"
        ? "合集"
        : folder.kind === "collected_folder"
          ? "订阅夹"
          : "自建夹";
      const subText = folder.invalid
        ? "该合集已失效"
        : folder.upperName
          ? `UP 主：${folder.upperName}`
          : (folder.kind ? "订阅列表" : "我创建的收藏夹");

      row.innerHTML = `
        <input type="checkbox" class="batch-sub-cb" ${checked ? "checked" : ""} ${disabled ? "disabled" : ""} />
        <span class="${badgeClass}">${badgeLabel}</span>
        <div class="batch-sub-main">
          <div class="batch-sub-title">${escapeHtml(folder.title)}</div>
          <div class="batch-sub-meta">${escapeHtml(subText)}</div>
        </div>
        <span class="batch-sub-count">${folder.count} 首</span>
      `;
      const cb = row.querySelector(".batch-sub-cb");
      cb.onchange = () => {
        if (disabled) return;
        if (cb.checked) batchSubState.selectedKeys.add(key);
        else batchSubState.selectedKeys.delete(key);
        row.classList.toggle("is-selected", cb.checked);
        syncBatchSubSummaryUI();
      };
      listEl.appendChild(row);
    }
    syncBatchSubSummaryUI();
  }

  async function reloadBatchSubscribedFolders() {
    if (batchSubState.running || batchSubState.loadingDirs) return false;
    if (!state.settings.hasCookie || state.favExpired) return false;
    const revision = authRevision;
    batchSubState.loadingDirs = true;
    renderBatchSubscribedModal();
    try {
      const res = await api("/api/fav/folders?include_collected=1");
      if (revision !== authRevision) return false;
      state.favFolders = [...(res.folders || []), ...(res.collectedFolders || [])];
      return true;
    } catch (err) {
      if (revision !== authRevision) return false;
      showToast(`刷新目录失败：${err.message}`);
      return false;
    } finally {
      batchSubState.loadingDirs = false;
      if (revision === authRevision) {
        renderBatchSubscribedModal();
      }
    }
  }

  async function openBatchSubscribedModal() {
    if (!state.settings.hasCookie || state.favExpired) {
      closeModal("importModal");
      openLoginModal(false);
      showToast("请先登录 B 站账号，即可一键读取「我追的合集/收藏夹」");
      return;
    }
    const revision = authRevision;
    closeModal("importModal");
    batchSubState.filter = "";
    if ($("batchSubFilterInput")) $("batchSubFilterInput").value = "";
    if ($("batchSubProgress")) $("batchSubProgress").style.display = "none";
    openModal("batchSubscribedModal");

    if (!state.favFolders.length) {
      await reloadBatchSubscribedFolders();
      if (revision !== authRevision) return;
    }
    const hasCollected = state.favFolders.some((f) => !!f.kind);
    batchSubState.tab = hasCollected ? "collected" : "all";
    renderBatchSubscribedModal();
  }

  async function confirmBatchSubscribedImport() {
    if (batchSubState.running) return;
    const targets = state.favFolders.filter((folder) =>
      !folder.invalid && folder.count > 0 && batchSubState.selectedKeys.has(favFolderCompositeKey(folder))
    );
    if (!targets.length) return showToast("请至少勾选 1 个合集或收藏夹");

    const revision = authRevision;
    const foldAsCollection = !!$("batchSubFoldCollection")?.checked;
    const createPlaylists = !!$("batchSubCreatePlaylists")?.checked;
    const progWrap = $("batchSubProgress");
    const progFill = $("batchSubProgressFill");
    const progText = $("batchSubProgressText");

    batchSubState.running = true;
    if (progWrap) progWrap.style.display = "flex";
    renderBatchSubscribedModal();

    let importedFolders = 0;
    let importedTracks = 0;
    const failedNames = [];
    let abortedByAuth = false;

    await withBusy($("confirmBatchSubscribedBtn"), "批量导入中…", async () => {
      try {
        for (let i = 0; i < targets.length; i++) {
          if (revision !== authRevision) {
            abortedByAuth = true;
            break;
          }
          const folder = targets[i];
          const pct = Math.round((i / targets.length) * 100);
          if (progFill) progFill.style.width = `${pct}%`;
          if (progText) {
            progText.textContent = `正在拉取并导入 (${i + 1} / ${targets.length})：《${folder.title}》（共 ${folder.count} 项）…`;
          }
          try {
            const rawItems = await fetchAllItemsForFolderEntry(folder);
            if (revision !== authRevision) {
              abortedByAuth = true;
              break;
            }
            if (!rawItems.length) {
              failedNames.push(`${folder.title}(空)`);
              continue;
            }
            const colPrefix = folder.kind === "season" ? "bili_season" : "bili_fav";
            const colId = `${colPrefix}_${folder.id}`;
            const colTitle = (folder.title || "B站合集").trim();
            const payloadItems = foldAsCollection
              ? rawItems.map((item, idx) => ({
                  ...item,
                  page: idx + 1,
                  album: colTitle,
                  collectionId: colId,
                  collectionTitle: colTitle,
                }))
              : rawItems;
            const res = await api("/api/tracks/import", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({
                items: payloadItems,
                newPlaylistName: createPlaylists ? colTitle.slice(0, 28) : null,
              }),
            });
            if (revision !== authRevision) {
              abortedByAuth = true;
              break;
            }
            importedFolders++;
            importedTracks += (res?.added?.length || payloadItems.length);
          } catch (err) {
            if (revision !== authRevision) {
              abortedByAuth = true;
              break;
            }
            failedNames.push(folder.title);
          }
        }
        if (abortedByAuth || revision !== authRevision) {
          return;
        }
        if (progFill) progFill.style.width = "100%";
        await loadLibrary();
        if (revision !== authRevision) return;
        batchSubState.selectedKeys.clear();
        batchSubState.running = false;
        closeModal("batchSubscribedModal", { force: true });
        if (importedFolders > 0) {
          const failNote = failedNames.length ? `（${failedNames.length} 个跳过/失败）` : "";
          showToast(`已批量添加 ${importedFolders} 个合集/收藏夹，共 ${importedTracks} 首曲目${failNote}`);
        } else {
          showToast(`批量添加未成功：${failedNames.join("、") || "无有效条目"}`);
        }
      } finally {
        batchSubState.running = false;
        if (progWrap) progWrap.style.display = "none";
        syncBatchSubSummaryUI();
        if (revision !== authRevision) {
          closeModal("batchSubscribedModal", { force: true });
        } else if (state.view === "bili_fav") {
          renderStage();
        }
      }
    });
  }

  // ===================== Track Actions, Trim & Modals =====================

  async function toggleFavorite(tid) {
    const track = getTrackById(tid);
    if (!track) return;
    if (track.isPreview) {
      try {
        await ensureLibraryTrackForItem(track, { favorite: true });
        showToast(`已加入曲库并收藏：${track.title}`);
        renderAll();
      } catch (err) {
        showToast(`收藏失败：${err.message}`);
      }
      return;
    }
    const target = state.tracks.find((t) => t.id === tid) || track;
    target.favorite = !target.favorite;
    const next = target.favorite;
    track.favorite = next;
    state.queue.forEach((q) => { if (q && q.id === tid) q.favorite = next; });
    state.originalQueue.forEach((q) => { if (q && q.id === tid) q.favorite = next; });
    if (state.view === "favorites") {
      renderAll();
    } else {
      syncFavoriteUI(tid, next);
      renderDock();
    }
    try {
      await api(`/api/tracks/${tid}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ favorite: next }),
      });
    } catch (err) {
      target.favorite = !next;
      track.favorite = !next;
      state.queue.forEach((q) => { if (q && q.id === tid) q.favorite = !next; });
      state.originalQueue.forEach((q) => { if (q && q.id === tid) q.favorite = !next; });
      if (state.view === "favorites") renderAll();
      else {
        syncFavoriteUI(tid, !next);
        renderDock();
      }
      showToast(err.message);
    }
  }

  async function updateTrackMeta(tid, patch, skipFullRender = false) {
    const track = state.tracks.find((t) => t.id === tid);
    if (!track) return;
    if (track.isPreview) {
      showToast("试听曲目请先加入曲库后再编辑");
      return;
    }
    Object.assign(track, patch);
    state.queue.forEach((q) => { if (q.id === tid) Object.assign(q, patch); });
    state.originalQueue.forEach((q) => { if (q.id === tid) Object.assign(q, patch); });
    if (!skipFullRender) {
      renderAll();
    }
    await api(`/api/tracks/${tid}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(patch),
    });
  }

  function startInlineRename(row, track) {
    if (track?.isPreview) {
      showToast("试听曲目请先加入曲库后再编辑");
      return;
    }
    const titleRow = row.querySelector(".tr-title-row") || row.querySelector(".col-part-title");
    if (!titleRow || titleRow.querySelector(".inline-title-input")) return;
    state.renamingTrackId = track.id;

    const wrap = document.createElement("div");
    wrap.className = "inline-edit-wrap";

    const input = document.createElement("input");
    input.type = "text";
    input.className = "inline-title-input";
    input.value = track.title || "";

    const okBtn = document.createElement("button");
    okBtn.type = "button";
    okBtn.className = "inline-act-btn ok";
    okBtn.title = "保存 (Enter)";
    okBtn.innerHTML = `<svg viewBox="0 0 16 16" fill="none"><path d="m3.5 8.5 3 3 6-6.5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></svg>`;

    const cancelBtn = document.createElement("button");
    cancelBtn.type = "button";
    cancelBtn.className = "inline-act-btn";
    cancelBtn.title = "取消 (Esc)";
    cancelBtn.innerHTML = `<svg viewBox="0 0 16 16" fill="none"><path d="m4.5 4.5 7 7m0-7-7 7" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/></svg>`;

    wrap.append(input, okBtn, cancelBtn);
    titleRow.innerHTML = "";
    titleRow.appendChild(wrap);
    input.focus();
    input.select();

    let done = false;
    const finish = async (save) => {
      if (done) return;
      done = true;
      state.renamingTrackId = null;
      const nextTitle = input.value.trim();
      if (save && nextTitle && nextTitle !== track.title) {
        try {
          await updateTrackMeta(track.id, { title: nextTitle });
          showToast("已修改曲目名称");
        } catch (err) {
          showToast(err.message);
          renderAll();
        }
      } else {
        renderAll();
      }
    };

    wrap.onclick = (e) => e.stopPropagation();
    wrap.ondblclick = (e) => e.stopPropagation();
    okBtn.onmousedown = (e) => e.preventDefault();
    cancelBtn.onmousedown = (e) => e.preventDefault();
    okBtn.onclick = (e) => { e.stopPropagation(); finish(true); };
    cancelBtn.onclick = (e) => { e.stopPropagation(); finish(false); };
    input.onblur = () => {
      if (!done) finish(false);
    };
    input.onkeydown = (e) => {
      e.stopPropagation();
      if (e.key === "Enter" && !isImeComposing(e)) finish(true);
      if (e.key === "Escape") finish(false);
    };
  }

  let editingTrackId = null;
  function openEditTrackModal(track) {
    if (!track) return;
    if (track.isPreview) {
      showToast("试听曲目请先加入曲库后再编辑");
      return;
    }
    editingTrackId = track.id;
    $("editTrackTitleInput").value = track.title || "";
    $("editTrackArtistInput").value = track.artist || "";
    openModal("editTrackModal");
    setTimeout(() => {
      $("editTrackTitleInput").focus();
      $("editTrackTitleInput").select();
    }, 40);
  }

  async function saveTrackTrim(startSec, endSec) {
    const track = getCurrentTrack();
    if (!track) return showToast("请先播放一首曲目");
    if (track.isPreview) return showToast("试听曲目请先加入曲库后再设置掐头去尾");

    const dur = isFinite(audio.duration) && audio.duration > 0
      ? audio.duration
      : Number(track.duration || 0);
    const start = Math.max(0, Number(Number(startSec || 0).toFixed(1)));
    let end = Math.max(0, Number(Number(endSec || 0).toFixed(1)));

    if (dur > 0 && start >= dur - 0.5) {
      return showToast("片头起点必须小于曲目总时长");
    }
    if (end > 0) {
      if (dur > 0 && end > dur) {
        end = Number(dur.toFixed(1));
      }
      if (end <= start + 1) {
        return showToast("片尾终点必须晚于片头起点（至少保留 1 秒）");
      }
    }

    try {
      track.trimStart = start;
      track.trimEnd = end;
      state.queue.forEach((q) => {
        if (q.id === track.id) {
          q.trimStart = start;
          q.trimEnd = end;
        }
      });
      state.originalQueue.forEach((q) => {
        if (q.id === track.id) {
          q.trimStart = start;
          q.trimEnd = end;
        }
      });
      await api(`/api/tracks/${track.id}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ trimStart: start, trimEnd: end }),
      });
      trimAdvancingToken = -1;
      syncTrackRowBadges(track.id);
      renderSheet();
      renderDock();
      renderProgressBarAt(audio.currentTime || start);
      showToast(start === 0 && end === 0 ? "已重置掐头去尾区间" : "已保存掐头去尾区间");
    } catch (err) {
      showToast(`保存裁剪区间失败：${err.message}`);
    }
  }

  $("setTrimStartNowBtn").onclick = () => {
    const t = getCurrentTrack();
    if (!t) return showToast("请先播放一首曲目");
    const cur = audio.currentTime || 0;
    if (t.trimEnd > 0 && cur >= t.trimEnd - 1) {
      return showToast("片头起点需早于当前片尾终点（至少间隔 1 秒）");
    }
    saveTrackTrim(cur, t.trimEnd || 0);
  };
  $("setTrimEndNowBtn").onclick = () => {
    const t = getCurrentTrack();
    if (!t) return showToast("请先播放一首曲目");
    const cur = audio.currentTime || 0;
    if (cur <= (t.trimStart || 0) + 1) {
      return showToast("片尾终点需晚于片头起点（至少保留 1 秒）");
    }
    saveTrackTrim(t.trimStart || 0, cur);
  };
  $("trimResetBtn").onclick = () => saveTrackTrim(0, 0);

  // Import Flow (L-02 unified img_proxy + W-08 withBusy + Season/Fav/Batch resolve)
  function openImportModal(prefill = "", opts = {}) {
    openModal("importModal");
    $("resolvePreview").style.display = "none";
    $("resolveStatus").style.display = "none";
    if ($("rpSeasonSwitchBar")) $("rpSeasonSwitchBar").style.display = "none";
    $("modalUrlInput").value = prefill;
    state.resolvedBatch = null;
    state.resolvedPrimaryVideo = null;
    state.showingSeasonFromVideo = false;
    // 「检查并补齐分 P」：记录已在库的 bvid，解析后自动标注已入库分 P 并只勾选新增。
    state.importPendingOptions = opts && typeof opts === "object" ? { ...opts } : null;
    const sel = $("rpTargetPlaylist");
    sel.innerHTML = `<option value="">仅加入全部音乐</option>`;
    state.playlists.forEach((p) => {
      const opt = document.createElement("option");
      opt.value = p.id;
      opt.textContent = `加入歌单：${p.name}`;
      sel.appendChild(opt);
    });
    setTimeout(() => $("modalUrlInput").focus(), 40);
    if (opts?.preResolved) {
      state.resolvedPrimaryVideo = opts.preResolved;
      renderResolvedBatchPreview(opts.preResolved);
    } else if (prefill) {
      resolveInputUrl(prefill);
    }
  }

  /** 已入库的同 bvid 分 P 索引（用于导入弹窗标注与增量追更）。 */
  function getLibraryPartsIndex(bvid) {
    const index = new Map();
    if (!bvid) return index;
    state.tracks.forEach((t) => {
      if (t && t.bvid === bvid && !t.isPreview) {
        index.set(Number(t.cid) || 0, t);
        if (Number(t.page) > 0) index.set(`page:${Number(t.page)}`, t);
      }
    });
    return index;
  }

  function matchesCollectionKind(kind) {
    return kind === "season" || kind === "fav" || kind === "series";
  }

  function renderResolvedBatchPreview(res, parentSeasonHolder = null) {
    state.resolvedBatch = res;
    if (parentSeasonHolder) {
      state.resolvedPrimaryVideo = parentSeasonHolder;
    }
    const st = $("resolveStatus");
    if (st) st.style.display = "none";

    // 若单视频携带所属 ugc_season 合集，提供一键切换导入整套合集按钮
    const switchBar = $("rpSeasonSwitchBar");
    const switchText = $("rpSeasonSwitchText");
    const switchBtn = $("rpSeasonSwitchBtn");
    const holderWithSeason = state.resolvedPrimaryVideo?.season ? state.resolvedPrimaryVideo : (res.season ? res : null);
    if (switchBar && switchText && switchBtn && holderWithSeason?.season) {
      const seasonInfo = holderWithSeason.season;
      switchBar.style.display = "flex";
      if (state.showingSeasonFromVideo) {
        switchText.textContent = `当前预览所属合集《${seasonInfo.title}》（共 ${seasonInfo.items.length} 首）`;
        switchBtn.textContent = "切回仅当前视频";
        switchBtn.onclick = () => {
          state.showingSeasonFromVideo = false;
          renderResolvedBatchPreview(holderWithSeason, holderWithSeason);
        };
      } else {
        switchText.textContent = `检测到该视频属于合集《${seasonInfo.title}》（共 ${seasonInfo.items.length} 首）`;
        switchBtn.textContent = "切换为导入整套合集";
        switchBtn.onclick = () => {
          state.showingSeasonFromVideo = true;
          renderResolvedBatchPreview({
            title: seasonInfo.title,
            artist: seasonInfo.artist || holderWithSeason.artist,
            cover: seasonInfo.cover || holderWithSeason.cover,
            isMultiPart: seasonInfo.items.length > 1,
            items: seasonInfo.items,
            collectionId: seasonInfo.collectionId,
            collectionKind: "season",
          }, holderWithSeason);
        };
      }
    } else if (switchBar) {
      switchBar.style.display = "none";
    }

    $("rpTitle").textContent = res.title;
    $("rpArtist").textContent = `${res.artist} · ${res.items.length} 首`;
    const rpImg = $("rpCover");
    if (rpImg) {
      const rpPath = res.cover ? `/api/img_proxy?url=${encodeURIComponent(res.cover)}` : "";
      setScopedImageSrc(rpImg, rpPath);
    }
    $("rpPartsHead").style.display = res.isMultiPart ? "flex" : "none";
    $("rpPartsCount").textContent = res.items.length;
    $("rpSelectAll").checked = true;
    // DEC-3：多 P / 合集导入默认不再自动建同名歌单（用户确有需要可手动勾选）。
    $("rpCreatePlaylist").checked = false;

    const albumRow = $("rpAlbumRow");
    const albumInput = $("rpAlbumInput");
    const multiHint = $("rpMultiHint");
    const isCrossBvCollection = !!res.collectionId || matchesCollectionKind(res.collectionKind);
    const isBatchLinks = res.collectionKind === "batch";
    const resolvedBvid = !isCrossBvCollection && !isBatchLinks ? (res.items[0]?.bvid || "") : "";
    const existingParts = getLibraryPartsIndex(resolvedBvid);
    const isRefill = !!state.importPendingOptions?.libraryBvid && !isCrossBvCollection && !isBatchLinks;

    if (albumRow && albumInput) {
      albumRow.style.display = res.isMultiPart ? "flex" : "none";
      if (isBatchLinks) {
        albumInput.value = "";
        albumInput.placeholder = "可选：填写名称则收拢为 1 个合集，留空则按独立单曲导入";
      } else {
        albumInput.value = res.isMultiPart ? (res.title || "") : "";
        albumInput.placeholder = "默认取合集或原视频标题，可自行修改";
      }
    }
    if (multiHint) {
      if (!res.isMultiPart) {
        multiHint.style.display = "none";
        multiHint.textContent = "";
      } else if (isCrossBvCollection) {
        multiHint.style.display = "block";
        multiHint.textContent = `已解析整套 B 站${res.collectionKind === "fav" ? "收藏夹" : res.collectionKind === "series" ? "系列" : "合集"} · 共 ${res.items.length} 首，将自动归拢为 1 个可展开曲库合集。`;
      } else if (isBatchLinks) {
        multiHint.style.display = "block";
        multiHint.textContent = `已批量解析多条链接 · 共 ${res.items.length} 首曲目；填写上方「合集名称」可收拢为 1 个合集，留空则分别作为独立单曲入库。`;
      } else {
        multiHint.style.display = "block";
        multiHint.innerHTML = isRefill
          ? `检测到多 P 合集 · 共 ${res.items.length} 集 · 已在库 ${existingParts.size ? new Set([...existingParts.values()].map((t) => t.id)).size : 0} 集，默认只勾选新增未入库的分 P。`
          : `检测到多 P 合集 · 共 ${res.items.length} 集，将作为 1 个可展开合集加入曲库。`;
      }
    }

    const listEl = $("rpPartsList");
    listEl.innerHTML = "";
    res.items.forEach((item, i) => {
      const alreadyInLibrary = res.isMultiPart && (
        (isCrossBvCollection || isBatchLinks)
          ? !!findLibraryTrackForItem(item)
          : (existingParts.has(Number(item.cid) || 0) || existingParts.has(`page:${Number(item.page)}`))
      );
      let checked;
      if (!res.isMultiPart) checked = true;
      else if (isRefill) checked = !alreadyInLibrary;
      else checked = !res.requestedPage || item.page === res.requestedPage;
      const prefix = res.isMultiPart
        ? ((isBatchLinks || isCrossBvCollection) ? `${i + 1}. ` : `P${item.page} · `)
        : "";
      const row = document.createElement("label");
      row.className = `rp-part-item${alreadyInLibrary ? " is-in-library" : ""}`;
      row.innerHTML = `
        <input type="checkbox" class="rp-part-cb" data-idx="${i}" ${checked ? "checked" : ""} ${alreadyInLibrary && isRefill ? "disabled" : ""} />
        <span class="p-title">${prefix}${escapeHtml(item.title)}</span>
        ${alreadyInLibrary ? `<span class="p-tag">已入库</span>` : ""}
        <span class="p-dur">${fmtTime(item.duration)}</span>
      `;
      listEl.appendChild(row);
    });
    const enabledCbs = [...listEl.querySelectorAll(".rp-part-cb:not(:disabled)")];
    $("rpSelectAll").checked = enabledCbs.length > 0 && enabledCbs.every((cb) => cb.checked);
    $("resolvePreview").style.display = "flex";
  }

  async function resolveInputUrl(raw) {
    const text = (raw || $("modalUrlInput").value).trim();
    if (!text) return;
    await withBusy($("modalResolveBtn"), "解析中…", async () => {
      const st = $("resolveStatus");
      st.className = "resolve-status";
      st.style.display = "block";
      st.textContent = "正在解析音频与合集列表…";
      $("resolvePreview").style.display = "none";
      if ($("rpSeasonSwitchBar")) $("rpSeasonSwitchBar").style.display = "none";
      try {
        const res = await resolveVideo(text);
        state.resolvedPrimaryVideo = res;
        state.showingSeasonFromVideo = false;
        renderResolvedBatchPreview(res);
      } catch (err) {
        st.className = "resolve-status error";
        st.textContent = err.message;
      }
    });
  }

  async function confirmImportResolved() {
    if (!state.resolvedBatch) return;
    const cbs = [...document.querySelectorAll(".rp-part-cb:checked")];
    if (!cbs.length) return showToast("请至少勾选 1 首曲目");
    await withBusy($("rpConfirmImportBtn"), "导入中…", async () => {
      try {
        const batch = state.resolvedBatch;
        const albumInput = $("rpAlbumInput");
        const albumName = batch.isMultiPart && albumInput
          ? String(albumInput.value || "").trim()
          : "";
        const isBatchLinks = batch.collectionKind === "batch";
        const explicitColId = batch.collectionId
          || (isBatchLinks && albumName ? `bili_batch_${Date.now()}` : "");
        const selected = cbs.map((cb, orderIdx) => {
          const item = batch.items[Number(cb.dataset.idx)];
          if (!item) return item;
          const next = { ...item };
          if (albumName) {
            next.album = albumName;
          }
          if (explicitColId) {
            next.collectionId = explicitColId;
            next.collectionTitle = albumName || batch.title || item.collectionTitle || "";
            if (isBatchLinks) next.page = orderIdx + 1;
          }
          return next;
        });
        const createPl = batch.isMultiPart && $("rpCreatePlaylist").checked;
        const targetPl = $("rpTargetPlaylist").value || null;
        const playlistBaseName = (albumName || batch.title || "导入歌单").slice(0, 32);
        const data = await api("/api/tracks/import", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            items: selected,
            playlistId: createPl ? null : targetPl,
            newPlaylistName: createPl ? playlistBaseName : null,
          }),
        });
        closeModal("importModal");
        state.importPendingOptions = null;
        await loadLibrary();
        const folded = (!!explicitColId || (!isBatchLinks && batch.isMultiPart)) && data.added.length > 1;
        showToast(folded
          ? `已作为 1 个合集导入 ${data.added.length} 首曲目`
          : `已导入 ${data.added.length} 首曲目`);
        if (data.added.length) {
          if (data.playlist) switchView(data.playlist.id);
          let list = getVisibleTracksForPlayback();
          let idx = list.findIndex((t) => t.id === data.added[0].id);
          if (idx < 0) {
            switchView("all");
            list = getVisibleTracksForPlayback();
            idx = list.findIndex((t) => t.id === data.added[0].id);
          }
          if (idx >= 0) {
            playTrackFromList(list, idx);
          } else {
            playTrackFromList(data.added, 0);
          }
        }
      } catch (err) {
        showToast(`导入失败：${err.message}`);
      }
    });
  }

  async function quickResolveAndPlay(raw) {
    try {
      showToast("正在解析链接…");
      const res = await resolveVideo(raw);
      // D-04：多 P 或合集链接打开导入弹窗；单视频即使带 res.season 也保持一键静默入库。
      if (res.isMultiPart && !res.requestedPage) {
        openImportModal(raw, { preResolved: res });
        return;
      }
      const items = res.requestedPage ? res.items.filter((x) => x.page === res.requestedPage) : [res.items[0]];
      const data = await api("/api/tracks/import", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ items: items.length ? items : [res.items[0]] }),
      });
      await loadLibrary();
      const seasonTitle = res.season?.title ? String(res.season.title).trim() : "";
      if (data.added && data.added.length) {
        showToast(seasonTitle
          ? `已添加：${data.added[0].title}（检测到所属合集《${seasonTitle}》，可在导入窗口整套导入）`
          : `已添加：${data.added[0].title}`);
        let list = getVisibleTracksForPlayback();
        let idx = list.findIndex((t) => t.id === data.added[0].id);
        if (idx < 0) {
          switchView("all");
          list = getVisibleTracksForPlayback();
          idx = list.findIndex((t) => t.id === data.added[0].id);
        }
        if (idx >= 0) {
          playTrackFromList(list, idx);
        } else {
          playTrackFromList(data.added, 0);
        }
      } else if (seasonTitle) {
        showToast(`检测到所属合集《${seasonTitle}》，可在导入窗口整套导入`);
      }
    } catch (err) {
      showToast(err.message);
    }
  }

  // Context Menu (W-06 direct trim tab + W-08 confirmation & viewport clamp + W-09 queue cleanup)
  function removeTrackFromQueue(tid) {
    const wasCurrent = state.currentTrackId === tid;
    const prevIdx = state.currentIndex;
    let removedBeforeCurrent = 0;
    const nextQueue = [];
    state.queue.forEach((item, i) => {
      if (item.id === tid) {
        if (i < prevIdx) removedBeforeCurrent += 1;
      } else {
        nextQueue.push(item);
      }
    });
    state.queue = nextQueue;
    state.originalQueue = state.originalQueue.filter((item) => item.id !== tid);
    if (!state.queue.length) {
      state.queueSource = null;
    }
    if (wasCurrent) {
      stopAndResetPlayback();
    } else if (prevIdx >= 0) {
      state.currentIndex = Math.max(-1, prevIdx - removedBeforeCurrent);
    }
    renderQueueViews();
  }

  function openTrackContextMenu(e, track) {
    const menu = $("ctxMenu");
    const plItems = state.playlists.map((p) => `<button class="ctx-item" data-addpl="${escapeHtml(p.id)}">加入歌单：${escapeHtml(p.name)}</button>`).join("");
    const inPl = state.view.startsWith("pl_") ? state.view : null;
    menu.innerHTML = `
      <button class="ctx-item" data-cmd="playNext">下一首播放</button>
      <button class="ctx-item" data-cmd="addToQueue">加入队列末尾</button>
      <button class="ctx-item" data-cmd="rename">编辑歌名 / 歌手</button>
      <button class="ctx-item" data-cmd="trim">设置掐头去尾</button>
      ${track.source === "bilibili" && track.duration > 360 ? `<button class="ctx-item" data-cmd="split">按章节 / 简介拆成多首歌</button>` : ""}
      ${track.sourceUrl ? `<button class="ctx-item" data-cmd="openUrl">浏览器打开原视频</button>` : ""}
      ${plItems ? `<div class="ctx-sep"></div>${plItems}` : ""}
      ${inPl ? `<div class="ctx-sep"></div><button class="ctx-item" data-cmd="removePl">从歌单移出</button>` : ""}
      <div class="ctx-sep"></div>
      <button class="ctx-item danger" data-cmd="delete">从曲库删除</button>
    `;
    menu.style.display = "flex";
    const menuW = menu.offsetWidth || 204;
    const menuH = menu.offsetHeight || 220;
    const clampedLeft = Math.max(8, Math.min(window.innerWidth - menuW - 8, e.clientX));
    const clampedTop = Math.max(8, Math.min(window.innerHeight - menuH - 8, e.clientY));
    menu.style.left = `${clampedLeft}px`;
    menu.style.top = `${clampedTop}px`;

    menu.onclick = async (ev) => {
      const btn = ev.target.closest("button");
      if (!btn) return;
      menu.style.display = "none";
      if (btn.dataset.addpl) {
        try {
          await api(`/api/playlists/${btn.dataset.addpl}`, {
            method: "PATCH",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ addTrackId: track.id }),
          });
          await loadLibrary();
          showToast("已加入歌单");
        } catch (err) {
          showToast(err.message);
        }
        return;
      }
      const cmd = btn.dataset.cmd;
      if (cmd === "playNext") {
        insertTrackNext(track);
      } else if (cmd === "addToQueue") {
        appendTrackToQueue(track);
      } else if (cmd === "rename") {
        openEditTrackModal(track);
      } else if (cmd === "trim") {
        if (state.currentTrackId !== track.id) {
          const list = getVisibleTracksForPlayback();
          const idx = list.findIndex((x) => x.id === track.id);
          await playTrackFromList(list, idx >= 0 ? idx : 0);
        }
        state.sheetOpen = true;
        setSheetTab("trim");
      } else if (cmd === "split") {
        try {
          showToast("正在识别章节与简介时间轴…");
          const res = await api(`/api/tracks/${track.id}/split_chapters`, { method: "POST" });
          await loadLibrary();
          switchView(res.playlist.id);
          showToast(`已成功拆分为 ${res.count} 首独立单曲并建为歌单！`);
        } catch (err) {
          showToast(err.message);
        }
      } else if (cmd === "openUrl") {
        openInUserBrowser(track.sourceUrl);
      } else if (cmd === "removePl" && inPl) {
        try {
          await api(`/api/playlists/${inPl}`, {
            method: "PATCH",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ removeTrackId: track.id }),
          });
          await loadLibrary();
          showToast("已从歌单移出");
        } catch (err) {
          showToast(err.message);
        }
      } else if (cmd === "delete") {
        const ok = await confirmAction({
          title: "删除曲目",
          message: `确定从曲库永久删除「${track.title}」吗？${track.source === "local" ? "同时会删除已托管的本地音频副本与缓存。" : "如无其他章节共用，关联离线缓存也将一并清理。"}`,
          confirmText: "确认删除",
          danger: true,
        });
        if (!ok) return;
        try {
          await api(`/api/tracks/${track.id}`, { method: "DELETE" });
          removeTrackFromQueue(track.id);
          clearSoloTrackProgress(track.id);
          await loadLibrary();
          showToast("已删除曲目");
        } catch (err) {
          showToast(`删除失败：${err.message}`);
        }
      }
    };
  }

  function updatePlaybackRateUI() {
    const btn = $("npSpeedBtn");
    if (!btn) return;
    const label = Number.isInteger(state.playbackRate) ? state.playbackRate.toFixed(1) : String(state.playbackRate);
    btn.textContent = `倍速 ${label}x`;
    document.querySelectorAll("#npSpeedPopover [data-rate]").forEach((b) => {
      b.classList.toggle("active", Number(b.dataset.rate) === state.playbackRate);
    });
  }

  function applyPlaybackRate(rate, opts = {}) {
    const next = PLAYBACK_RATES.includes(Number(rate)) ? Number(rate) : 1;
    state.playbackRate = next;
    if (audio) audio.playbackRate = next;
    if (mvVideo) mvVideo.playbackRate = next;
    writeUiPref("biliwave_playback_rate", String(next));
    updatePlaybackRateUI();
    if (!opts.silent) showToast(`播放倍速：${next}x`);
  }

  function stopSleepTimerTicker() {
    if (sleepTimerTicker) {
      clearInterval(sleepTimerTicker);
      sleepTimerTicker = null;
    }
  }

  function updateSleepTimerUI() {
    const btn = $("npSleepBtn");
    const badge = $("npSleepCountdown");
    if (!btn) return;
    btn.classList.toggle("active", state.sleepTimerMode !== "off");
    if (state.sleepTimerMode === "minutes") {
      const remainSec = Math.max(0, Math.ceil((state.sleepTimerUntil - Date.now()) / 1000));
      const mm = String(Math.floor(remainSec / 60)).padStart(2, "0");
      const ss = String(remainSec % 60).padStart(2, "0");
      if (badge) {
        badge.textContent = `${mm}:${ss}`;
        badge.style.display = "inline-flex";
      }
      btn.title = `定时关闭：剩余 ${mm}:${ss}`;
    } else if (state.sleepTimerMode === "track") {
      if (badge) {
        badge.textContent = "本首";
        badge.style.display = "inline-flex";
      }
      btn.title = "播完本首后停止播放";
    } else {
      if (badge) {
        badge.textContent = "";
        badge.style.display = "none";
      }
      btn.title = "定时关闭";
    }
    document.querySelectorAll("#npSleepPopover [data-sleep]").forEach((b) => {
      const val = b.dataset.sleep;
      const active = val === "off"
        ? state.sleepTimerMode === "off"
        : val === "track"
          ? state.sleepTimerMode === "track"
          : (state.sleepTimerMode === "minutes" && state.sleepTimerMinutes === Number(val));
      b.classList.toggle("active", active);
    });
  }

  function startSleepTimerTicker() {
    if (sleepTimerTicker) return;
    sleepTimerTicker = setInterval(() => {
      if (state.sleepTimerMode !== "minutes") return;
      if (Date.now() >= state.sleepTimerUntil) {
        audio.pause();
        clearSleepTimer("定时关闭：已暂停播放");
      } else {
        updateSleepTimerUI();
      }
    }, 500);
  }

  function clearSleepTimer(message = "") {
    state.sleepTimerMode = "off";
    state.sleepTimerUntil = 0;
    state.sleepTimerMinutes = 0;
    stopSleepTimerTicker();
    updateSleepTimerUI();
    if (message) showToast(message);
  }

  function setSleepTimerOption(value) {
    if (value === "off") {
      clearSleepTimer("已关闭定时关闭");
      return;
    }
    if (value === "track") {
      state.sleepTimerMode = "track";
      state.sleepTimerMinutes = 0;
      state.sleepTimerUntil = 0;
      stopSleepTimerTicker();
      updateSleepTimerUI();
      showToast("播完本首后停止播放");
      return;
    }
    const mins = Number(value);
    if (!Number.isFinite(mins) || mins <= 0) return;
    state.sleepTimerMode = "minutes";
    state.sleepTimerMinutes = mins;
    state.sleepTimerUntil = Date.now() + mins * 60 * 1000;
    startSleepTimerTicker();
    updateSleepTimerUI();
    showToast(`已设置 ${mins} 分钟定时关闭`);
  }

  function openShortcutHelp() {
    openModal("shortcutModal");
  }

  function toggleShortcutHelp() {
    const modal = $("shortcutModal");
    if (!modal) return;
    if (modal.style.display && modal.style.display !== "none") closeModal("shortcutModal");
    else openShortcutHelp();
  }

  function closeAllPopovers() {
    let closed = false;
    const ctx = $("ctxMenu");
    if (ctx && ctx.style.display !== "none") { ctx.style.display = "none"; closed = true; }
    const qn = $("qnPopover");
    if (qn && qn.style.display !== "none") {
      qn.style.display = "none";
      $("qnTriggerBtn").classList.remove("open");
      closed = true;
    }
    const lufs = $("lufsPopover");
    if (lufs && lufs.style.display !== "none") { lufs.style.display = "none"; closed = true; }
    const speedPop = $("npSpeedPopover");
    if (speedPop && speedPop.style.display !== "none") { speedPop.style.display = "none"; closed = true; }
    const sleepPop = $("npSleepPopover");
    if (sleepPop && sleepPop.style.display !== "none") { sleepPop.style.display = "none"; closed = true; }
    const tidyMenu = $("libraryTidyMenu");
    if (tidyMenu && tidyMenu.style.display !== "none") {
      tidyMenu.style.display = "none";
      const tidyBtn = $("libraryTidyBtn");
      if (tidyBtn) tidyBtn.setAttribute("aria-expanded", "false");
      closed = true;
    }
    return closed;
  }

  window.addEventListener("click", (e) => {
    if (!e.target.closest("#ctxMenu")) $("ctxMenu").style.display = "none";
    if (!e.target.closest("#qnAnchor")) {
      $("qnPopover").style.display = "none";
      $("qnTriggerBtn").classList.remove("open");
    }
    if (!e.target.closest("#lufsAnchor")) {
      $("lufsPopover").style.display = "none";
    }
    if (!e.target.closest(".sheet-tool-anchor")) {
      const speedPop = $("npSpeedPopover");
      if (speedPop) speedPop.style.display = "none";
      const sleepPop = $("npSleepPopover");
      if (sleepPop) sleepPop.style.display = "none";
    }
  });

  $("qnPopover").onclick = (e) => e.stopPropagation();
  $("lufsPopover").onclick = (e) => e.stopPropagation();
  $("lufsTriggerBtn").onclick = (e) => {
    e.stopPropagation();
    const pop = $("lufsPopover");
    const open = pop.style.display === "none";
    closeAllPopovers();
    if (open) pop.style.display = "block";
  };
  document.querySelectorAll(".seg-btn[data-lufs]").forEach((btn) => {
    btn.onclick = () => {
      const mode = btn.dataset.lufs;
      saveSettings({ volumeNorm: mode });
      syncAudioProcessing(true);
      showToast(mode === "off" ? "已关闭音量均衡（原盘直通）" : `音量均衡：${btn.textContent}`);
    };
  });

  $("qnTriggerBtn").onclick = (e) => {
    e.stopPropagation();
    const pop = $("qnPopover");
    const open = pop.style.display === "none";
    closeAllPopovers();
    if (open && getCurrentTrack()?.source !== "local") {
      renderQnMenu();
      pop.style.display = "block";
      $("qnTriggerBtn").classList.add("open");
      if (state.currentTrackId) fetchCurrentTrackQualities(state.currentTrackId, playToken);
    }
  };

  // Local File Upload & Drag-Drop
  async function uploadLocalFiles(fileList) {
    const fd = new FormData();
    let count = 0;
    let skipped = 0;
    for (const f of fileList) {
      if (/\.(mp3|wav|flac|m4a|ogg|aac|webm)$/i.test(f.name)) { fd.append("files", f); count++; }
      else skipped++;
    }
    if (!count) return showToast("请拖入 FLAC / WAV / MP3 / M4A / OGG / WEBM 音频文件");
    if (skipped > 0) showToast(`已跳过 ${skipped} 个不支持的文件`);
    try {
      showToast(`正在导入 ${count} 个本地音频…`);
      const data = await api("/api/tracks/upload_local", { method: "POST", body: fd });
      await loadLibrary();
      showToast(`已导入 ${data.added.length} 首本地音乐`);
    } catch (err) {
      showToast(`本地导入失败：${err.message}`);
    }
  }
  $("localFileInput").addEventListener("change", (e) => { if (e.target.files.length) uploadLocalFiles(e.target.files); e.target.value = ""; });

  let dragCounter = 0;
  function resetDropOverlay() {
    dragCounter = 0;
    const overlay = $("dropOverlay");
    if (overlay && overlay.style.display !== "none") {
      overlay.style.display = "none";
      return true;
    }
    return false;
  }
  window.addEventListener("dragenter", (e) => { if (e.dataTransfer?.types?.includes("Files")) { dragCounter++; $("dropOverlay").style.display = "grid"; } });
  window.addEventListener("dragleave", () => { dragCounter = Math.max(0, dragCounter - 1); if (dragCounter === 0) $("dropOverlay").style.display = "none"; });
  window.addEventListener("dragover", (e) => e.preventDefault());
  window.addEventListener("drop", (e) => {
    e.preventDefault(); resetDropOverlay();
    if (e.dataTransfer?.files?.length) uploadLocalFiles(e.dataTransfer.files);
  });
  window.addEventListener("blur", resetDropOverlay);
  $("dropOverlay")?.addEventListener("click", resetDropOverlay);

  // ===================== Settings Modal (D-01 / D-03 / D-04 / W-03 / G-P1-6) =====================

  function renderGlobalShortcutsStatus(status) {
    const desc = $("globalShortcutsStatusDesc");
    const toggle = $("globalShortcutsToggle");
    if (!desc || !toggle || !status) return;
    toggle.checked = !!status.enabled;
    if (!status.enabled) {
      desc.innerHTML = "已关闭全局后台快捷键（窗口聚焦时仍支持页面内快捷键与硬件媒体键）。";
      return;
    }
    const entries = Array.isArray(status.entries) ? status.entries : [];
    const conflicts = entries.filter((e) => !e.registered);
    const okCount = entries.length - conflicts.length;
    if (conflicts.length > 0) {
      const names = conflicts.map((c) => `<code>${escapeHtml(c.accelerator)}</code>`).join("、");
      desc.innerHTML = `<span class="sb-status-warn">部分冲突</span>：${names} 已被其他软件占用（已生效 ${okCount}/${entries.length}）。`;
    } else {
      desc.innerHTML = `<span class="sb-status-ok">已启用</span>（${okCount}/${entries.length} 已注册）：最小化到托盘时控制播放/暂停与切歌。`;
    }
  }

  function openSettingsModal() {
    openModal("settingsModal");
    renderSettingsAccountRow();
    const advDetails = $("settingsAdvancedDetails");
    if (advDetails) advDetails.open = false;
    $("ytDlpPathInput").value = state.settings.ytDlpPath || "";
    updateYtDlpStatusHint();
    $("maxCacheSelect").value = String(state.settings.maxCacheMB ?? 500);
    $("settingsCacheDesc").textContent = `当前已缓存 ${state.cache.cachedCount} 首（${fmtBytes(state.cache.cachedBytes)}）`;

    const tauriInvoke = getTauriInvoke();
    const trayBlock = $("desktopTraySettingBlock");
    const trayToggle = $("closeToTrayToggle");
    const scBlock = $("desktopShortcutsSettingBlock");
    const scToggle = $("globalShortcutsToggle");
    const themeSelect = $("themeSelect");
    if (themeSelect) themeSelect.value = state.settings.theme || readUiPref("biliwave_theme", "dark");
    const dynamicAmbientToggle = $("dynamicAmbientToggle");
    if (dynamicAmbientToggle) dynamicAmbientToggle.checked = state.settings.dynamicAmbient !== false;
    const openDirBlock = $("desktopOpenDirBlock");
    if (openDirBlock) openDirBlock.style.display = tauriInvoke ? "flex" : "none";
    if (tauriInvoke && trayBlock && trayToggle) {
      trayBlock.style.display = "flex";
      trayToggle.checked = state.settings.closeToTray !== false;
      tauriInvoke("get_close_to_tray")
        .then((enabled) => { trayToggle.checked = !!enabled; })
        .catch(() => {});
    }
    if (tauriInvoke && scBlock && scToggle) {
      scBlock.style.display = "flex";
      scToggle.checked = state.settings.globalShortcutsEnabled !== false;
      tauriInvoke("get_global_shortcuts_status")
        .then((status) => renderGlobalShortcutsStatus(status))
        .catch(() => {});
    }
  }

  $("openSettingsBtn").onclick = openSettingsModal;
  const closeSettings = () => closeModal("settingsModal");
  $("closeSettingsModalBtn").onclick = closeSettings;
  $("cancelSettingsBtn").onclick = closeSettings;
  $("settingsManageLoginBtn").onclick = () => {
    closeSettings();
    openLoginModal(false);
  };

  $("saveSettingsBtn").onclick = () =>
    withBusy($("saveSettingsBtn"), "保存中…", async () => {
      const ytDlpPath = $("ytDlpPathInput").value.trim();
      const maxCacheMB = Number($("maxCacheSelect").value);
      const tauriInvoke = getTauriInvoke();
      const trayToggle = $("closeToTrayToggle");
      const scToggle = $("globalShortcutsToggle");
      const themeSelect = $("themeSelect");
      const theme = themeSelect ? themeSelect.value : (state.settings.theme || "dark");
      const dynamicAmbientToggle = $("dynamicAmbientToggle");
      const dynamicAmbient = dynamicAmbientToggle ? !!dynamicAmbientToggle.checked : state.settings.dynamicAmbient !== false;

      const patch = { maxCacheMB, ytDlpPath, theme, dynamicAmbient };
      if (tauriInvoke && trayToggle) {
        patch.closeToTray = !!trayToggle.checked;
      }
      if (tauriInvoke && scToggle) {
        patch.globalShortcutsEnabled = !!scToggle.checked;
      }

      try {
        const res = await api("/api/settings", {
          method: "PATCH",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(patch),
        });
        if (tauriInvoke && trayToggle) {
          await tauriInvoke("set_close_to_tray", { enabled: !!trayToggle.checked }).catch(() => {});
        }
        let scStatus = null;
        if (tauriInvoke && scToggle) {
          scStatus = await tauriInvoke("set_global_shortcuts_enabled", {
            enabled: !!scToggle.checked,
          }).catch(() => null);
          if (scStatus) renderGlobalShortcutsStatus(scStatus);
        }
        state.settings.maxCacheMB = maxCacheMB;
        state.settings.autoCache = maxCacheMB !== 0;
        state.settings.ytDlpPath = ytDlpPath;
        state.settings.theme = theme;
        state.settings.dynamicAmbient = dynamicAmbient;
        writeUiPref("biliwave_theme", theme);
        applyThemePreference(theme);
        syncAmbientMotion();
        if (patch.closeToTray !== undefined) state.settings.closeToTray = patch.closeToTray;
        if (patch.globalShortcutsEnabled !== undefined) {
          state.settings.globalShortcutsEnabled = patch.globalShortcutsEnabled;
        }
        if (res?.cache) state.cache = res.cache;

        await loadBackendHealth();
        await loadLibrary();
        closeSettings();
        if (scStatus?.hasConflicts) {
          showToast("设置已保存，但部分全局快捷键与其他软件存在冲突");
        } else {
          showToast(maxCacheMB === 0 ? "已切为纯在线流式播放（不占本地缓存）" : "已保存应用设置");
        }
      } catch (err) {
        showToast(`保存设置失败：${err.message}`);
      }
    });

  // ===================== Data Backup & Desktop Directories (BW-019 / BW-069) =====================

  function buildSanitizedLibraryExport() {
    const safeSettings = { ...state.settings };
    delete safeSettings.user;
    delete safeSettings.sessdata;
    delete safeSettings.biliJct;
    delete safeSettings.dedeUserId;
    safeSettings.hasCookie = false;
    return {
      version: 1,
      exportedAt: new Date().toISOString(),
      tracks: state.tracks,
      playlists: state.playlists,
      settings: safeSettings,
    };
  }

  function downloadSanitizedLibraryJsonBrowser() {
    const blob = new Blob([JSON.stringify(buildSanitizedLibraryExport(), null, 2)], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = url;
    link.download = "biliwave-library-sanitized.json";
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  async function exportSanitizedLibrary() {
    const invoke = getTauriInvoke();
    if (!invoke) {
      downloadSanitizedLibraryJsonBrowser();
      showToast("已导出脱敏曲库 JSON（浏览器下载）");
      return;
    }
    try {
      const res = await invoke("export_sanitized_library");
      if (res && (res.cancelled || res.canceled)) return;
      showToast(res?.message || "已导出脱敏曲库 JSON");
    } catch (err) {
      showToast(`导出失败：${err?.message || err || "请稍后重试"}`);
    }
  }

  async function importSanitizedLibrary() {
    const invoke = getTauriInvoke();
    if (!invoke) {
      showToast("浏览器模式暂不支持恢复曲库备份，请在桌面端使用");
      return;
    }
    const mode = $("sanitizedImportMode")?.value === "replace" ? "replace" : "merge";
    const ok = await confirmAction({
      title: "恢复曲库备份",
      message: mode === "replace"
        ? "将用备份文件覆盖当前曲库，确认继续吗？"
        : "将把备份文件合并到当前曲库，确认继续吗？",
      confirmText: "确认恢复",
      danger: mode === "replace",
    });
    if (!ok) return;
    try {
      const res = await invoke("import_sanitized_library", { mode });
      if (res && (res.cancelled || res.canceled)) return;
      await loadLibrary();
      showToast(res?.message || "已恢复曲库备份");
    } catch (err) {
      showToast(`恢复失败：${err?.message || err || "请稍后重试"}`);
    }
  }

  $("exportSanitizedLibraryBtn").onclick = () =>
    withBusy($("exportSanitizedLibraryBtn"), "导出中…", exportSanitizedLibrary);
  $("importSanitizedLibraryBtn").onclick = () =>
    withBusy($("importSanitizedLibraryBtn"), "恢复中…", importSanitizedLibrary);

  $("openDataDirBtn").onclick = async () => {
    const invoke = getTauriInvoke();
    if (!invoke) return showToast("仅桌面端支持打开数据目录");
    try { await invoke("open_data_dir"); } catch (err) { showToast(`打开数据目录失败：${err?.message || err}`); }
  };
  $("openCacheDirBtn").onclick = async () => {
    const invoke = getTauriInvoke();
    if (!invoke) return showToast("仅桌面端支持打开缓存目录");
    try { await invoke("open_cache_dir"); } catch (err) { showToast(`打开缓存目录失败：${err?.message || err}`); }
  };

  // ===================== QR Login Modal Flow (W-08 race-safe polling) =====================

  let qrPollTimer = null;
  let qrSessionSeq = 0;
  let qrPollInFlight = false;

  function stopQrPoll() {
    qrSessionSeq += 1;
    qrPollInFlight = false;
    if (qrPollTimer) {
      clearInterval(qrPollTimer);
      qrPollTimer = null;
    }
  }

  let loginActiveTab = "qr";
  function switchLoginTab(tab) {
    loginActiveTab = tab;
    document.querySelectorAll(".seg-btn[data-logintab]").forEach((b) => b.classList.toggle("active", b.dataset.logintab === tab));
    $("loginTabQr").style.display = tab === "qr" ? "block" : "none";
    $("loginTabCookie").style.display = tab === "cookie" ? "block" : "none";
    if (tab === "qr") {
      startQrLogin();
    } else {
      stopQrPoll();
      $("cookieLoginStatus").className = "qr-status-text";
      $("cookieLoginStatus").textContent = "";
      setTimeout(() => $("cookieLoginInput")?.focus(), 40);
    }
  }

  let authRefreshInFlight = false;
  let authRevision = 0;
  function renderLoginProfilePanel(user) {
    const loginAvatar = $("loginProfileAvatar");
    if (loginAvatar) {
      const facePath = user && user.face ? `/api/img_proxy?url=${encodeURIComponent(user.face)}` : "";
      setScopedImageSrc(loginAvatar, facePath);
    }
    if ($("loginProfileName")) $("loginProfileName").textContent = user?.uname || "B 站用户";
    if ($("loginProfileTag")) {
      $("loginProfileTag").textContent = user?.vipStatus === 1
        ? (user.vipLabel || "大会员 · Hi-Res 无损已解锁")
        : `LV.${user?.level || 0} · 已登录`;
    }
  }

  async function refreshAuthStatusInBackground() {
    if (authRefreshInFlight) return null;
    if (!state.settings.hasCookie) return null;
    authRefreshInFlight = true;
    const revision = authRevision;
    try {
      const res = await api("/api/auth/status?refresh=1");
      if (revision !== authRevision) return null;
      const prevHasCookie = !!state.settings.hasCookie;
      const prevUserJson = JSON.stringify(state.settings.user || null);
      const nextLoggedIn = !!res?.loggedIn;
      const nextUser = nextLoggedIn ? (res?.user || null) : null;
      state.settings.hasCookie = nextLoggedIn;
      state.settings.user = nextUser;
      if (!nextLoggedIn) resetFavState(true);
      const changed = prevHasCookie !== nextLoggedIn || prevUserJson !== JSON.stringify(nextUser);
      if (changed) {
        updateAudioModeUI();
      }
      const loginModal = $("loginModal");
      const isLoginOpen = !!(loginModal && loginModal.style.display && loginModal.style.display !== "none");
      if (isLoginOpen) {
        if (!nextLoggedIn && $("loginLoggedPanel")?.style.display !== "none") {
          $("loginLoggedPanel").style.display = "none";
          $("loginQrPanel").style.display = "block";
          switchLoginTab(loginActiveTab || "qr");
          showToast("B 站登录态已过期，请重新登录");
        } else if (nextLoggedIn && nextUser && $("loginLoggedPanel")?.style.display !== "none") {
          renderLoginProfilePanel(nextUser);
        }
      }
      return res;
    } catch (_) {
      return null;
    } finally {
      authRefreshInFlight = false;
    }
  }

  function openLoginModal(forceQr = false) {
    openModal("loginModal");
    const user = state.settings.user;
    if (!forceQr && user && state.settings.hasCookie) {
      $("loginLoggedPanel").style.display = "block";
      $("loginQrPanel").style.display = "none";
      renderLoginProfilePanel(user);
      refreshAuthStatusInBackground();
    } else {
      $("loginLoggedPanel").style.display = "none";
      $("loginQrPanel").style.display = "block";
      switchLoginTab(loginActiveTab || "qr");
    }
  }

  document.querySelectorAll(".seg-btn[data-logintab]").forEach((btn) => {
    btn.onclick = () => switchLoginTab(btn.dataset.logintab);
  });
  $("openBiliWebBtn").onclick = () => openInUserBrowser("https://www.bilibili.com");
  $("cookieLoginSubmitBtn").onclick = () =>
    withBusy($("cookieLoginSubmitBtn"), "验证中…", async () => {
      const raw = $("cookieLoginInput").value.trim();
      const st = $("cookieLoginStatus");
      if (!raw) {
        st.className = "qr-status-text warn";
        st.textContent = "请先粘贴 SESSDATA 或整段 Cookie";
        return;
      }
      st.className = "qr-status-text";
      st.textContent = "正在验证 B 站登录态…";
      try {
        const res = await api("/api/auth/cookie", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ cookie: raw }),
        });
        st.className = "qr-status-text ok";
        st.textContent = `登录成功：${res.user?.uname || "B 站用户"}`;
        $("cookieLoginInput").value = "";
        resetFavState();
        await loadLibrary();
        if (state.view === "bili_fav") loadFavFolders(true);
        setTimeout(() => {
          closeModal("loginModal");
          showToast(`欢迎回来，${res.user?.uname || "B 站用户"}`);
          if (state.view === "recommend") {
            state.recPage = 1;
            fetchRecommendations(false);
          }
        }, 450);
      } catch (err) {
        st.className = "qr-status-text warn";
        st.textContent = err.message || "Cookie 验证失败";
      }
    });
  $("cookieLoginInput").addEventListener("keydown", (e) => {
    if (e.key === "Enter" && !isImeComposing(e) && !e.shiftKey) {
      e.preventDefault();
      $("cookieLoginSubmitBtn").click();
    }
  });

  async function startQrLogin() {
    stopQrPoll();
    const mySeq = qrSessionSeq;
    $("qrBox").innerHTML = `<div class="qr-loading">正在生成二维码…</div>`;
    $("qrStatusText").className = "qr-status-text";
    $("qrStatusText").textContent = "请打开手机 B 站客户端扫一扫";
    try {
      const res = await api("/api/auth/qr/create", { method: "POST" });
      if (mySeq !== qrSessionSeq || $("loginModal").style.display === "none" || loginActiveTab !== "qr") {
        return;
      }
      let svgText = String(res.svg || "").trim();
      if (svgText.startsWith("<svg") && !/\bxmlns=/.test(svgText)) {
        svgText = svgText.replace(/^<svg/, '<svg xmlns="http://www.w3.org/2000/svg"');
      }
      const qrBox = $("qrBox");
      qrBox.textContent = "";
      const qrImg = document.createElement("img");
      qrImg.alt = "B 站扫码登录二维码";
      qrImg.src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svgText)}`;
      qrBox.appendChild(qrImg);

      const qrKey = res.qrcodeKey;
      let consecutiveFailures = 0;
      const MAX_QR_POLL_FAILURES = 5;
      qrPollTimer = setInterval(async () => {
        if (mySeq !== qrSessionSeq || $("loginModal").style.display === "none") {
          stopQrPoll();
          return;
        }
        if (qrPollInFlight) return;
        qrPollInFlight = true;
        try {
          const p = await api(`/api/auth/qr/poll?key=${encodeURIComponent(qrKey)}`);
          if (mySeq !== qrSessionSeq) return;
          consecutiveFailures = 0;
          const st = $("qrStatusText");
          st.textContent = p.message;
          if (p.status === "scanned") {
            st.className = "qr-status-text warn";
          } else if (p.status === "expired" || p.status === "error") {
            st.className = "qr-status-text";
            stopQrPoll();
          } else if (p.status === "success") {
            st.className = "qr-status-text ok";
            stopQrPoll();
            resetFavState();
            await loadLibrary();
            if (state.view === "bili_fav") loadFavFolders(true);
            setTimeout(() => {
              closeModal("loginModal");
              showToast(`欢迎回来，${p.user?.uname || "B 站用户"}`);
              if (state.view === "recommend") {
                state.recPage = 1;
                fetchRecommendations(false);
              }
            }, 600);
          }
        } catch (_) {
          if (mySeq !== qrSessionSeq) return;
          consecutiveFailures += 1;
          const st = $("qrStatusText");
          st.className = "qr-status-text warn";
          if (consecutiveFailures >= MAX_QR_POLL_FAILURES) {
            st.textContent = "扫码状态检查连续失败，请点击「刷新二维码」重试";
            stopQrPoll();
          } else {
            st.textContent = `网络波动，正在重试扫码状态（${consecutiveFailures}/${MAX_QR_POLL_FAILURES}）…`;
          }
        } finally {
          qrPollInFlight = false;
        }
      }, 1800);
    } catch (err) {
      if (mySeq === qrSessionSeq) {
        $("qrStatusText").textContent = err.message;
      }
    }
  }

  $("accountCardBtn").onclick = () => openLoginModal(false);
  $("closeLoginModalBtn").onclick = () => closeModal("loginModal");
  $("refreshQrBtn").onclick = startQrLogin;
  $("switchQrLoginBtn").onclick = () => openLoginModal(true);
  $("logoutBtn").onclick = () =>
    withBusy($("logoutBtn"), "退出中…", async () => {
      try {
        await api("/api/auth/logout", { method: "POST" });
        state.settings.hasCookie = false;
        state.settings.user = null;
        resetFavState();
        closeModal("loginModal");
        await loadLibrary();
        showToast("已退出 B 站账号");
      } catch (err) {
        showToast(`退出失败：${err.message}`);
      }
    });

  // Recommend controls
  document.querySelectorAll(".seg-btn[data-recmode]").forEach((btn) => {
    btn.onclick = () => {
      document.querySelectorAll(".seg-btn[data-recmode]").forEach((b) => b.classList.toggle("active", b === btn));
      state.recMode = btn.dataset.recmode;
      state.recPage = 1;
      state.recItems = [];
      fetchRecommendations(false);
    };
  });
  $("refreshRecommendBtn").onclick = () => {
    if (state.recLoading) return;
    fetchRecommendations(true);
  };

  document.querySelectorAll(".seg-btn[data-uporder]").forEach((btn) => {
    btn.onclick = () => {
      document.querySelectorAll(".seg-btn[data-uporder]").forEach((b) => b.classList.toggle("active", b === btn));
      state.recUpOrder = btn.dataset.uporder;
      state.recPage = 1;
      state.recItems = [];
      fetchRecommendations(false);
    };
  });

  document.querySelectorAll(".seg-btn[data-searchorder]").forEach((btn) => {
    btn.onclick = () => {
      if (!state.searchQueryRemote) return;
      searchBilibiliMusic(state.searchQueryRemote, btn.dataset.searchorder);
    };
  });

  // Add Priority UP Modal
  const closeAddUp = () => closeModal("addUpModal");
  $("addUpBtn").onclick = () => {
    openModal("addUpModal");
    $("addUpInput").value = "";
    if ($("addUpError")) { $("addUpError").style.display = "none"; $("addUpError").textContent = ""; }
    setTimeout(() => $("addUpInput").focus(), 40);
  };
  $("closeAddUpModalBtn").onclick = closeAddUp;
  $("cancelAddUpBtn").onclick = closeAddUp;
  $("confirmAddUpBtn").onclick = () =>
    withBusy($("confirmAddUpBtn"), "添加中…", async () => {
      const input = $("addUpInput").value.trim();
      const errEl = $("addUpError");
      if (errEl) { errEl.style.display = "none"; errEl.textContent = ""; }
      if (!input) {
        if (errEl) { errEl.textContent = "请输入 UP 主主页链接或 UID"; errEl.style.display = "block"; }
        return;
      }
      try {
        const res = await api("/api/ups", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ input }),
        });
        state.settings.priorityUps = res.priorityUps || [];
        closeAddUp();
        state.recPage = 1;
        state.recItems = [];
        fetchRecommendations(false);
        showToast(res.message || "已加入精选 UP 聚合");
      } catch (err) {
        if (errEl) { errEl.textContent = err.message || "添加失败"; errEl.style.display = "block"; }
        showToast(err.message);
      }
    });
  $("addUpInput").addEventListener("keydown", (e) => { if (e.key === "Enter" && !isImeComposing(e)) $("confirmAddUpBtn").click(); });

  $("settingsClearCacheBtn").onclick = () =>
    withBusy($("settingsClearCacheBtn"), "清理中…", async () => {
      const cleared = await clearAllCache();
      if (cleared) {
        $("settingsCacheDesc").textContent = "当前已缓存 0 首（0 MB）";
      }
    });

  async function clearAllCache() {
    if (!state.cache.cachedBytes) {
      showToast("当前暂无离线音频缓存");
      return false;
    }
    const ok = await confirmAction({
      title: "清理离线缓存",
      message: `确定清空全部 ${state.cache.cachedCount} 首离线缓存（共 ${fmtBytes(state.cache.cachedBytes)}）吗？曲库与歌单记录不会受影响。`,
      confirmText: "确认清理",
      danger: true,
    });
    if (!ok) return false;
    try {
      const data = await api("/api/cache/clear", { method: "POST" });
      state.cache = data.cache;
      await loadLibrary();
      showToast("已清理全部离线音频缓存");
      return true;
    } catch (err) {
      showToast(`清理缓存失败：${err.message}`);
      return false;
    }
  }

  function updatePlayModeUI() {
    const btn = $("playModeBtn");
    const mode = normalizePlayMode(state.settings.playMode);
    const meta = PLAY_MODE_META[mode] || PLAY_MODE_META.list_loop;
    if (btn) {
      btn.title = meta.label;
      btn.setAttribute("aria-label", `播放模式：${meta.label}`);
      btn.classList.toggle("active", mode !== "list_loop");
      btn.innerHTML = meta.svg;
    }
    const isSpecial = mode !== "list_loop";
    const sqBtn = $("sqPlayModeBtn");
    if (sqBtn) {
      sqBtn.classList.toggle("is-special", isSpecial);
      sqBtn.title = `当前：${meta.label}（点击切换）`;
      sqBtn.setAttribute("aria-label", `播放模式：${meta.label}，点击切换`);
    }
    const sqIcon = $("sqPlayModeIcon");
    if (sqIcon) sqIcon.innerHTML = meta.svg;
    const sqLabel = $("sqPlayModeLabel");
    if (sqLabel) sqLabel.textContent = meta.label;

    const qdBtn = $("qdPlayModeBtn");
    if (qdBtn) {
      qdBtn.classList.toggle("is-special", isSpecial);
      qdBtn.title = `当前：${meta.label}（点击切换）`;
      qdBtn.setAttribute("aria-label", `播放模式：${meta.label}，点击切换`);
    }
    const qdIcon = $("qdPlayModeIcon");
    if (qdIcon) qdIcon.innerHTML = meta.svg;
    const qdLabel = $("qdPlayModeLabel");
    if (qdLabel) qdLabel.textContent = meta.label;
  }

  async function saveSettings(patch) {
    const prev = {};
    Object.keys(patch).forEach((key) => {
      prev[key] = state.settings[key];
    });
    Object.assign(state.settings, patch);
    try {
      const res = await api("/api/settings", {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(patch),
      });
      if (res?.settings) Object.assign(state.settings, res.settings);
      return true;
    } catch (err) {
      Object.assign(state.settings, prev);
      if ("volume" in prev) {
        audio.volume = state.settings.volume;
        const slider = $("volumeSlider");
        if (slider) slider.value = state.settings.volume;
      }
      if ("playMode" in prev) updatePlayModeUI();
      if ("volumeNorm" in prev) syncAudioProcessing(false);
      if ("vinylMode" in prev || "visualizer" in prev || "preferredQn" in prev || "enableHiRes" in prev) {
        updateAudioModeUI();
      }
      showToast(`保存设置失败：${err?.message || "请重试"}`);
      return false;
    }
  }

  const debouncedSaveVolume = debounce((v) => {
    saveSettings({ volume: v });
  }, 300);

  function applyVolume(rawVol) {
    const v = Math.min(1, Math.max(0, Number(rawVol)));
    audio.volume = v;
    audio.muted = v === 0;
    $("volumeSlider").value = v;
    $("muteBtn").classList.toggle("active", audio.muted);
    state.settings.volume = v;
    debouncedSaveVolume(v);
  }

  let playlistModalMode = "create"; // create | saveQueue | rename
  let playlistRenameTargetId = null;

  function resetPlaylistModalMode() {
    playlistModalMode = "create";
    playlistRenameTargetId = null;
    const titleEl = $("playlistModalTitle");
    const confirmBtn = $("confirmPlaylistBtn");
    if (titleEl) titleEl.textContent = "新建歌单";
    if (confirmBtn) confirmBtn.textContent = "创建";
  }

  function openSaveQueueAsPlaylistModal() {
    if (!state.queue.length) {
      showToast("当前播放队列为空，无法另存为歌单");
      return;
    }
    playlistModalMode = "saveQueue";
    const titleEl = $("playlistModalTitle");
    const confirmBtn = $("confirmPlaylistBtn");
    if (titleEl) titleEl.textContent = "另存队列为歌单";
    if (confirmBtn) confirmBtn.textContent = "保存歌单";
    const rawSource = (state.queueSource?.label || "播放队列").replace(/^歌单：/, "");
    openModal("playlistModal");
    $("newPlaylistNameInput").value = `${rawSource} · 队列`.slice(0, 32);
    setTimeout(() => {
      $("newPlaylistNameInput").focus();
      $("newPlaylistNameInput").select();
    }, 40);
  }

  function getPlaylistTracks(pl) {
    if (!pl) return [];
    const map = new Map(state.tracks.map((t) => [t.id, t]));
    return (pl.trackIds || []).map((id) => map.get(id)).filter(Boolean);
  }

  function playPlaylistFromMenu(pl, forceShuffle = false) {
    const tracks = getPlaylistTracks(pl);
    if (!tracks.length) return showToast("歌单暂无曲目");
    const source = { type: "playlist", id: pl.id, label: `歌单：${pl.name}` };
    if (forceShuffle) {
      playTrackFromList(tracks, Math.floor(Math.random() * tracks.length), {
        source,
        playlist: pl,
        forceMode: "shuffle",
      });
    } else {
      playTrackFromList(tracks, 0, { source, playlist: pl });
    }
  }

  function appendPlaylistToQueue(pl) {
    const tracks = getPlaylistTracks(pl);
    if (!tracks.length) return showToast("歌单暂无曲目");
    const count = appendTracksToQueueBatch(tracks, {
      source: { type: "playlist", id: pl.id, label: `歌单：${pl.name}` },
    });
    showToast(`已追加 ${count} 首到播放队列`);
  }

  async function deletePlaylistWithConfirm(pl) {
    if (!pl) return;
    const ok = await confirmAction({
      title: "删除歌单",
      message: `确定删除歌单「${pl.name}」吗？歌单内的曲目仍会保留在「全部音乐」中。`,
      confirmText: "确认删除",
      danger: true,
    });
    if (!ok) return;
    try {
      const deletedId = pl.id;
      await api(`/api/playlists/${deletedId}`, { method: "DELETE" });
      if (state.queueSource?.type === "playlist" && state.queueSource.id === deletedId) {
        state.queueSource = state.queue.length ? { type: "custom", id: "custom", label: "临时队列" } : null;
      }
      if (state.view === deletedId) {
        state.view = "all";
        $("stageScroll").scrollTop = 0;
        clearSelectionState();
      }
      await loadLibrary();
      showToast("已删除歌单");
    } catch (err) {
      showToast(`删除歌单失败：${err.message}`);
    }
  }

  function openRenamePlaylistModal(pl) {
    if (!pl) return;
    playlistModalMode = "rename";
    playlistRenameTargetId = pl.id;
    $("playlistModalTitle").textContent = "重命名歌单";
    $("confirmPlaylistBtn").textContent = "保存";
    openModal("playlistModal");
    $("newPlaylistNameInput").value = pl.name;
    setTimeout(() => {
      $("newPlaylistNameInput").focus();
      $("newPlaylistNameInput").select();
    }, 40);
  }

  function openPlaylistContextMenu(e, pl) {
    const menu = $("ctxMenu");
    menu.innerHTML = `
      <button class="ctx-item" type="button" data-pcmd="play">顺序播放</button>
      <button class="ctx-item" type="button" data-pcmd="shuffle">随机播放</button>
      <button class="ctx-item" type="button" data-pcmd="append">追加到当前队列</button>
      <div class="ctx-sep"></div>
      <button class="ctx-item" type="button" data-pcmd="rename">重命名歌单</button>
      <div class="ctx-sep"></div>
      <button class="ctx-item danger" type="button" data-pcmd="delete">删除歌单</button>
    `;
    positionContextMenu(menu, e.clientX, e.clientY);
    menu.onclick = async (ev) => {
      const btn = ev.target.closest("button[data-pcmd]");
      if (!btn) return;
      menu.style.display = "none";
      const cmd = btn.dataset.pcmd;
      if (cmd === "play") playPlaylistFromMenu(pl, false);
      else if (cmd === "shuffle") playPlaylistFromMenu(pl, true);
      else if (cmd === "append") appendPlaylistToQueue(pl);
      else if (cmd === "rename") openRenamePlaylistModal(pl);
      else if (cmd === "delete") await deletePlaylistWithConfirm(pl);
    };
  }

  // Register all modals uniformly (backdrop close + Esc stack) (W-08)
  registerModal("importModal");
  registerModal("batchSubscribedModal", {
    canClose: () => !batchSubState.running,
    onClose: () => {
      if (!batchSubState.running) batchSubState.filter = "";
    },
  });
  registerModal("settingsModal");
  registerModal("loginModal", { onClose: stopQrPoll });
  registerModal("editTrackModal", { onClose: () => { editingTrackId = null; } });
  registerModal("addUpModal");
  registerModal("playlistModal", { onClose: resetPlaylistModalMode });
  registerModal("aboutModal");
  registerModal("updateModal", { canClose: () => !updateDownloadActive });
  registerModal("shortcutModal");

  $("closeShortcutModalBtn").onclick = () => closeModal("shortcutModal");
  $("openShortcutHelpFromSettingsBtn").onclick = () => openShortcutHelp();
  $("openShortcutHelpFromAboutBtn").onclick = () => openShortcutHelp();
  document.querySelectorAll(".sheet-tool-popover").forEach((pop) => {
    pop.addEventListener("click", (e) => e.stopPropagation());
  });
  $("npSpeedBtn").onclick = (e) => {
    e.stopPropagation();
    const pop = $("npSpeedPopover");
    const open = pop.style.display === "none";
    closeAllPopovers();
    if (open) pop.style.display = "flex";
  };
  document.querySelectorAll("#npSpeedPopover [data-rate]").forEach((btn) => {
    btn.onclick = () => {
      applyPlaybackRate(Number(btn.dataset.rate));
      $("npSpeedPopover").style.display = "none";
    };
  });
  $("npSleepBtn").onclick = (e) => {
    e.stopPropagation();
    const pop = $("npSleepPopover");
    const open = pop.style.display === "none";
    closeAllPopovers();
    if (open) {
      updateSleepTimerUI();
      pop.style.display = "flex";
    }
  };
  document.querySelectorAll("#npSleepPopover [data-sleep]").forEach((btn) => {
    btn.onclick = () => {
      setSleepTimerOption(btn.dataset.sleep);
      $("npSleepPopover").style.display = "none";
    };
  });
  applyPlaybackRate(state.playbackRate, { silent: true });
  updateSleepTimerUI();

  // Bindings
  document.querySelectorAll(".nav-btn[data-view]").forEach((btn) => { btn.onclick = () => switchView(btn.dataset.view); });
  $("openImportBtn").onclick = () => openImportModal();
  $("closeImportModalBtn").onclick = () => closeModal("importModal");
  $("modalResolveBtn").onclick = () => resolveInputUrl();
  $("modalUrlInput").addEventListener("keydown", (e) => {
    if (e.key === "Enter" && !isImeComposing(e) && !e.shiftKey && !$("modalUrlInput").value.includes("\n")) {
      e.preventDefault();
      resolveInputUrl();
    } else if (e.key === "Enter" && !isImeComposing(e) && (e.metaKey || e.ctrlKey)) {
      e.preventDefault();
      resolveInputUrl();
    }
  });
  if ($("openBatchSubscribedFromImportBtn")) {
    $("openBatchSubscribedFromImportBtn").onclick = () => openBatchSubscribedModal();
  }
  $("rpSelectAll").addEventListener("change", (e) => {
    document.querySelectorAll(".rp-part-cb:not(:disabled)").forEach((cb) => {
      cb.checked = e.target.checked;
    });
  });
  $("rpConfirmImportBtn").onclick = confirmImportResolved;

  const debouncedLocalSearchRender = debounce(() => {
    if (state.view === "bili_fav" ||
        (!looksLikeVideoInput(state.search) && state.view !== "bili_search" && state.view !== "recommend")) {
      renderStage();
    }
  }, 150);

  $("quickInput").addEventListener("input", (e) => {
    state.renamingTrackId = null;
    state.search = e.target.value;
    // 搜索词变化时重置「显示全部」与手动折叠覆盖，避免上一次搜索的展开状态残留。
    state.collectionShowAll.clear();
    state.collapsedCollections.clear();
    syncQuickInputClearUI();
    if (state.selectedTrackIds.size > 0) clearSelectionState();
    debouncedLocalSearchRender();
  });
  $("quickInputClearBtn").onclick = () => clearLocalSearch(true);
  $("filterStatusClearBtn").onclick = () => clearLocalSearch(true);
  syncQuickInputClearUI();

  $("librarySortSelect").addEventListener("change", (e) => {
    state.renamingTrackId = null;
    const value = SORT_ORDER_VALUES.includes(e.target.value) ? e.target.value : "default";
    state.sortOrder = value;
    writeUiPref("biliwave_library_sort", value);
    renderStage();
  });
  $("featuredToggleBtn").onclick = () => {
    state.featuredCollapsed = !state.featuredCollapsed;
    writeUiPref("biliwave_featured_collapsed", state.featuredCollapsed ? "1" : "0");
    renderStage();
  };
  $("multiSelectBtn").onclick = () => {
    if (state.multiSelectMode) {
      clearSelectionState();
    } else {
      state.multiSelectMode = true;
      updateSelectionUI();
    }
  };
  $("batchCancelBtn").onclick = () => clearSelectionState();
  $("batchSelectAllBtn").onclick = () => {
    // 合集视图下「全选」覆盖合集内全部分 P。
    const visible = getVisibleTracksForPlayback();
    if (!visible.length) return;
    const allSelected = visible.every((t) => state.selectedTrackIds.has(t.id));
    state.selectedTrackIds = allSelected ? new Set() : new Set(visible.map((t) => t.id));
    state.selectionAnchorId = allSelected ? null : (visible[0]?.id || null);
    state.multiSelectMode = true;
    updateSelectionUI();
  };
  $("batchAddPlaylistBtn").onclick = (e) => {
    e.stopPropagation();
    const btn = $("batchAddPlaylistBtn");
    const rect = btn.getBoundingClientRect();
    openPlaylistPickerAt(rect.left, Math.max(8, rect.top - 260), async (pl) => {
      await batchAddSelectedToPlaylist(pl);
    });
  };
  $("batchAddQueueBtn").onclick = () => {
    const tracks = getSelectedTracks();
    if (!tracks.length) return;
    const count = appendTracksToQueueBatch(tracks);
    clearSelectionState();
    showToast(count > 0 ? `已加入播放队列：${count} 首` : "未加入新曲目");
  };
  $("batchFavoriteBtn").onclick = () => batchFavoriteSelected();
  $("batchRemoveBtn").onclick = () => batchRemoveSelected();
  $("recommendLoadMoreBtn").onclick = () => {
    if (state.view === "bili_fav") return loadFavItems(state.favSelectedFolderId, true);
    if (state.recLoading) return;
    if (state.view === "bili_search") {
      searchBilibiliMusic(state.searchQueryRemote, state.searchRemoteOrder, state.searchRemotePage + 1, true);
    } else if (state.view === "recommend") {
      fetchRecommendations(true, true);
    }
  };
  $("quickInput").addEventListener("keydown", (e) => {
    if (e.key !== "Enter" || isImeComposing(e)) return;
    const raw = $("quickInput").value.trim();
    if (!raw) return;
    if (looksLikeVideoInput(raw)) {
      $("quickInput").value = "";
      state.search = "";
      syncQuickInputClearUI();
      if (state.view === "bili_fav") renderStage();
      quickResolveAndPlay(raw);
    } else {
      searchBilibiliMusic(raw);
    }
  });

  $("emptyImportBtn").onclick = () =>
    withBusy($("emptyImportBtn"), "解析中…", async () => {
      const val = $("emptyUrlInput").value.trim();
      if (!val) return showToast("请先粘贴一个 B 站链接或 BV 号");
      $("emptyUrlInput").value = "";
      await quickResolveAndPlay(val);
    });
  $("emptyUrlInput").addEventListener("keydown", (e) => { if (e.key === "Enter" && !isImeComposing(e)) $("emptyImportBtn").click(); });

  const toggleSheet = () => {
    state.sheetOpen = !state.sheetOpen;
    renderSheet();
    if (state.sheetOpen && state.sheetTab === "lyrics") {
      syncLyricsProgress(audio.currentTime || 0, true);
    }
  };
  $("toggleNowPlayingBtn").onclick = toggleSheet;
  $("dockExpandBtn").onclick = toggleSheet;
  $("dockExpandBtn").addEventListener("keydown", (e) => {
    if (e.key === "Enter" || e.key === " ") {
      e.preventDefault();
      toggleSheet();
    }
  });
  const localFileUploadLabel = $("localFileUploadLabel");
  if (localFileUploadLabel) {
    localFileUploadLabel.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        $("localFileInput")?.click();
      }
    });
  }
  $("closeSheetBtn").onclick = () => { state.sheetOpen = false; renderSheet(); };

  $("dockFavBtn").onclick = () => { if (state.currentTrackId) toggleFavorite(state.currentTrackId); };
  $("dockAddLibraryBtn").onclick = (e) => {
    e.stopPropagation();
    addCurrentPreviewToLibrary();
  };
  $("npAddLibraryBtn").onclick = addCurrentPreviewToLibrary;
  $("locateCurrentBtn").onclick = locateCurrentTrack;
  $("qdLocateCurrentBtn").onclick = locateCurrentTrack;
  $("sqLocateCurrentBtn").onclick = locateCurrentTrack;
  $("playPauseBtn").onclick = togglePlayPause;
  $("prevBtn").onclick = playPrev;
  $("nextBtn").onclick = () => playNext(true);

  $("toggleQueueDrawerBtn").onclick = toggleQueueDrawer;
  $("closeQueueDrawerBtn").onclick = closeQueueDrawer;
  $("queueDrawerBackdrop").addEventListener("click", (e) => {
    if (e.target === $("queueDrawerBackdrop")) closeQueueDrawer();
  });
  $("qdPlayModeBtn").onclick = cyclePlayMode;
  $("sqPlayModeBtn").onclick = cyclePlayMode;
  $("qdClearQueueBtn").onclick = clearPlayQueue;
  $("sqClearQueueBtn").onclick = clearPlayQueue;
  $("qdSavePlaylistBtn").onclick = openSaveQueueAsPlaylistModal;
  $("sqSavePlaylistBtn").onclick = openSaveQueueAsPlaylistModal;

  $("playModeBtn").onclick = cyclePlayMode;

  $("toggleVinylBtn").onclick = () => { saveSettings({ vinylMode: !state.settings.vinylMode }); updateAudioModeUI(); };
  $("toggleVisBtn").onclick = () => {
    const next = !state.settings.visualizer;
    saveSettings({ visualizer: next });
    syncAudioProcessing(true);
    updateAudioModeUI();
    updateVisualizerScheduling();
    showToast(next ? "已开启 60fps 声波频谱" : "已关闭频谱（已切换回原盘直通旁路）");
  };

  $("volumeSlider").addEventListener("input", (e) => applyVolume(parseFloat(e.target.value)));
  $("muteBtn").onclick = () => {
    audio.muted = !audio.muted;
    $("muteBtn").classList.toggle("active", audio.muted);
  };

  $("heroPlayAllBtn").onclick = () => {
    const l = getVisibleTracksForPlayback();
    if (l.length) playTrackFromList(l, 0);
  };
  $("heroShuffleBtn").onclick = () => {
    const l = getVisibleTracksForPlayback();
    if (!l.length) return;
    playTrackFromList(l, Math.floor(Math.random() * l.length), { forceMode: "shuffle" });
  };
  $("heroPlaylistDefaultMode").addEventListener("change", async (e) => {
    if (!state.view.startsWith("pl_")) return;
    const pl = state.playlists.find((p) => p.id === state.view);
    if (!pl) return;
    const nextVal = normalizePlaylistDefaultPlayMode(e.target.value);
    const prevVal = normalizePlaylistDefaultPlayMode(pl.defaultPlayMode);
    try {
      const res = await api(`/api/playlists/${pl.id}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ defaultPlayMode: nextVal }),
      });
      if (res?.playlist) {
        Object.assign(pl, res.playlist);
      }
      if (nextVal) pl.defaultPlayMode = nextVal;
      else delete pl.defaultPlayMode;
      showToast(nextVal ? `歌单默认模式已设为：${PLAY_MODE_META[nextVal].label}` : "歌单默认模式已设为：跟随全局");
    } catch (err) {
      e.target.value = prevVal;
      showToast(`更新歌单默认模式失败：${err.message}`);
    }
  });
  $("heroDeletePlaylistBtn").onclick = async () => {
    if (!state.view.startsWith("pl_")) return;
    const pl = state.playlists.find((p) => p.id === state.view);
    await deletePlaylistWithConfirm(pl);
  };
  $("heroRenamePlaylistBtn").onclick = () => {
    if (!state.view.startsWith("pl_")) return;
    const pl = state.playlists.find((p) => p.id === state.view);
    if (pl) openRenamePlaylistModal(pl);
  };

  $("newPlaylistBtn").onclick = () => {
    resetPlaylistModalMode();
    openModal("playlistModal");
    $("newPlaylistNameInput").value = "";
    setTimeout(() => $("newPlaylistNameInput").focus(), 40);
  };
  const closePl = () => closeModal("playlistModal");
  $("closePlaylistModalBtn").onclick = closePl;
  $("cancelPlaylistBtn").onclick = closePl;
  $("confirmPlaylistBtn").onclick = () =>
    withBusy($("confirmPlaylistBtn"), playlistModalMode === "create" ? "创建中…" : "保存中…", async () => {
      const name = $("newPlaylistNameInput").value.trim();
      if (!name) return showToast("请输入歌单名称");
      const isSaveQueue = playlistModalMode === "saveQueue";
      const isRename = playlistModalMode === "rename";
      try {
        if (isRename) {
          const target = state.playlists.find((p) => p.id === playlistRenameTargetId);
          if (!target) return;
          const res = await api(`/api/playlists/${target.id}`, {
            method: "PATCH",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ name }),
          });
          if (res?.playlist) Object.assign(target, res.playlist);
          else target.name = name;
          if (state.queueSource?.type === "playlist" && state.queueSource.id === target.id) {
            state.queueSource = { ...state.queueSource, label: `歌单：${name}` };
          }
          closePl();
          await loadLibrary();
          showToast(`已重命名歌单：${name}`);
          return;
        }
        if (isSaveQueue) {
          // Upgrade preview queue entries in one batch import, then create + single PATCH { trackIds }.
          upgradeQueuePreviewsFromLibrary();
          const previews = [];
          const previewSeen = new Set();
          state.queue.forEach((t) => {
            if (t && t.isPreview && t.bvid && !findLibraryTrackForItem(t) && !previewSeen.has(t.id)) {
              previewSeen.add(t.id);
              previews.push(t);
            }
          });
          if (previews.length) {
            await importPreviewTracks(previews);
          }
          upgradeQueuePreviewsFromLibrary();
          const uniqueIds = [];
          const seen = new Set();
          state.queue.forEach((t) => {
            if (t && t.id && !seen.has(t.id)) {
              seen.add(t.id);
              uniqueIds.push(t.id);
            }
          });
          const data = await api("/api/playlists", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ name }),
          });
          const createdPl = data.playlist;
          if (createdPl && uniqueIds.length) {
            await api(`/api/playlists/${createdPl.id}`, {
              method: "PATCH",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ trackIds: uniqueIds }),
            });
          }
          closePl();
          await loadLibrary();
          showToast(`已将 ${uniqueIds.length} 首曲目另存为歌单：${name}`);
          return;
        }
        const data = await api("/api/playlists", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ name }),
        });
        const createdPl = data.playlist;
        closePl();
        await loadLibrary();
        switchView(createdPl.id);
        showToast(`已创建歌单：${name}`);
      } catch (err) {
        showToast(`${isSaveQueue ? "另存为歌单失败" : isRename ? "重命名歌单失败" : "创建歌单失败"}：${err.message}`);
      }
    });
  $("newPlaylistNameInput").addEventListener("keydown", (e) => { if (e.key === "Enter" && !isImeComposing(e)) $("confirmPlaylistBtn").click(); });
  $("cachePill").onclick = () => { clearAllCache(); };

  // Edit Track Modal Bindings
  const closeEditTrackModal = () => closeModal("editTrackModal");
  $("closeEditTrackModalBtn").onclick = closeEditTrackModal;
  $("cancelEditTrackBtn").onclick = closeEditTrackModal;
  $("confirmEditTrackBtn").onclick = () =>
    withBusy($("confirmEditTrackBtn"), "保存中…", async () => {
      if (!editingTrackId) return;
      const title = $("editTrackTitleInput").value.trim();
      const artist = $("editTrackArtistInput").value.trim();
      if (!title) return showToast("歌名不能为空");
      try {
        await updateTrackMeta(editingTrackId, { title, artist: artist || "未知歌手" });
        closeEditTrackModal();
        showToast("已保存曲目信息");
      } catch (err) {
        showToast(`保存失败：${err.message}`);
      }
    });
  $("smartExtractTrackBtn").onclick = () => {
    const raw = $("editTrackTitleInput").value;
    const m = raw.match(/《([^》]{1,48})》/);
    const cleanTitle = m ? m[1].trim() : raw.replace(/【[^】]*】|\[[^\]]*\]/g, "").trim();
    const mSinger = raw.match(/》\s*[\-–—|｜]\s*([^\s\-–—|｜‘'"【(（]{1,28})/);
    if (cleanTitle) $("editTrackTitleInput").value = cleanTitle;
    if (mSinger && mSinger[1]) $("editTrackArtistInput").value = mSinger[1].trim();
  };

  // Sheet Right Tabs & Lyrics Controls
  document.querySelectorAll(".seg-btn[data-sheettab]").forEach((btn) => {
    btn.onclick = () => setSheetTab(btn.dataset.sheettab);
  });

  async function shiftLyricOffset(delta) {
    if (getCurrentTrack()?.isPreview) {
      return showToast("试听曲目请先加入曲库后再调整歌词偏移");
    }
    state.lyricOffset = Number((state.lyricOffset + delta).toFixed(1));
    $("lyricOffsetVal").textContent = `${state.lyricOffset >= 0 ? "+" : ""}${state.lyricOffset.toFixed(1)}s`;
    syncLyricsProgress(audio.currentTime || 0, true);
    if (state.currentTrackId) {
      await updateTrackMeta(state.currentTrackId, { lyricOffset: state.lyricOffset }, true).catch(() => {});
    }
  }
  $("lyricMinusBtn").onclick = () => shiftLyricOffset(-0.5);
  $("lyricPlusBtn").onclick = () => shiftLyricOffset(0.5);
  $("lyricSearchToggleBtn").onclick = () => {
    const bar = $("lyricSearchBar");
    $("lyricPasteBar").style.display = "none";
    const open = bar.style.display === "none";
    bar.style.display = open ? "flex" : "none";
    if (open && state.currentTrackId) {
      $("lyricCustomInput").value = "";
      $("lyricCustomInput").focus();
      searchLyricCandidates(state.currentTrackId, "");
    }
  };
  $("lyricCustomSearchBtn").onclick = () =>
    withBusy($("lyricCustomSearchBtn"), "搜索中…", async () => {
      const q = $("lyricCustomInput").value.trim();
      if (state.currentTrackId) {
        await searchLyricCandidates(state.currentTrackId, q);
      }
    });
  $("lyricCustomInput").addEventListener("keydown", (e) => { if (e.key === "Enter" && !isImeComposing(e)) $("lyricCustomSearchBtn").click(); });

  $("lyricPasteToggleBtn").onclick = () => {
    const p = $("lyricPasteBar");
    $("lyricSearchBar").style.display = "none";
    const open = p.style.display === "none";
    p.style.display = open ? "flex" : "none";
    if (open) {
      $("lyricPasteInput").focus();
    }
  };
  $("lyricPasteCancelBtn").onclick = () => { $("lyricPasteBar").style.display = "none"; };
  $("lyricPasteSaveBtn").onclick = () =>
    withBusy($("lyricPasteSaveBtn"), "保存中…", async () => {
      const rawText = $("lyricPasteInput").value.trim();
      if (!rawText || !state.currentTrackId) return showToast("请先粘贴歌词内容");
      if (getCurrentTrack()?.isPreview) {
        return showToast("试听曲目请先加入曲库后再保存自定义歌词");
      }
      try {
        const res = await api(`/api/tracks/${state.currentTrackId}/lyrics`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ rawText }),
        });
        state.lyrics = res.lines || [];
        state.lyricSource = res.source || "自定义歌词";
        state.activeLyricIdx = -1;
        clearLyricScrollCooldown();
        $("lyricPasteBar").style.display = "none";
        $("lyricPasteInput").value = "";
        renderLyricsDOM();
        syncLyricsProgress(audio.currentTime || 0, true);
        showToast(`已保存 ${state.lyrics.length} 句自定义歌词`);
      } catch (err) {
        showToast(`保存失败：${err.message || "格式无效"}`);
      }
    });

  function lyricsToLrcText() {
    const lines = Array.isArray(state.lyrics) ? state.lyrics : [];
    const stamp = (sec) => {
      const s = Math.max(0, Number(sec) || 0);
      const m = Math.floor(s / 60);
      const rest = (s - m * 60).toFixed(2).padStart(5, "0");
      return `${String(m).padStart(2, "0")}:${rest}`;
    };
    return lines.map((line) => `[${stamp(line.time)}] ${line.text || ""}${line.trans ? ` / ${line.trans}` : ""}`).join("\n");
  }

  $("lyricFileImportBtn").onclick = () => $("lyricFileInput").click();
  $("lyricFileInput").addEventListener("change", async (e) => {
    const file = e.target.files && e.target.files[0];
    e.target.value = "";
    if (!file || !state.currentTrackId) return;
    try {
      const rawText = await file.text();
      if (!rawText.trim()) return showToast("歌词文件内容为空");
      const res = await api(`/api/tracks/${state.currentTrackId}/lyrics`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rawText }),
      });
      state.lyrics = res.lines || [];
      state.lyricSource = res.source || "本地歌词文件";
      state.activeLyricIdx = -1;
      clearLyricScrollCooldown();
      renderLyricsDOM();
      syncLyricsProgress(audio.currentTime || 0, true);
      showToast(`已导入本地歌词文件（${state.lyrics.length} 句）`);
    } catch (err) {
      showToast(`导入歌词文件失败：${err.message || "格式无效"}`);
    }
  });
  $("lyricExportBtn").onclick = () => {
    if (!state.lyrics.length) return showToast("当前没有可导出的歌词");
    const blob = new Blob([lyricsToLrcText()], { type: "text/plain;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    const name = (getCurrentTrack()?.title || "lyrics").replace(/[\\/:*?"<>|]/g, "_");
    link.href = url;
    link.download = `${name}.lrc`;
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    showToast("已导出当前歌词 .lrc 文件");
  };

  $("lyricResetBtn").onclick = () =>
    withBusy($("lyricResetBtn"), "重置中…", async () => {
      const tid = state.currentTrackId;
      if (!tid) return showToast("请先播放一首曲目");
      if (getCurrentTrack()?.isPreview) {
        return showToast("试听曲目暂不支持重置自定义歌词，请先加入曲库");
      }
      try {
        await api(`/api/tracks/${tid}/lyrics`, { method: "DELETE" });
        clearLyricScrollCooldown();
        showToast("已清除当前绑定歌词，正在重新自动匹配…");
        await loadTrackLyrics(tid, "", playToken);
      } catch (err) {
        showToast(`重置歌词失败：${err.message}`);
      }
    });

  $("openFavImportBtn").onclick = () => switchView("bili_fav");
  $("topFavImportBtn").onclick = () => switchView("bili_fav");
  $("topQuickLinkBtn").onclick = () => openImportModal();
  $("favPlayBtn").onclick = () => playDiscoverFeed(getVisibleFavItems(), 0);
  if ($("favImportWholeBtn")) $("favImportWholeBtn").onclick = importWholeCurrentFavFolder;
  if ($("favBatchFoldersBtn")) $("favBatchFoldersBtn").onclick = openBatchSubscribedModal;
  document.querySelectorAll("#favCategoryBar [data-favcat]").forEach((btn) => {
    btn.onclick = () => {
      const nextCat = btn.dataset.favcat || "all";
      if (state.favCategory === nextCat) return;
      state.favCategory = nextCat;
      const cur = currentFavFolder();
      const visibleFolders = nextCat === "collected"
        ? state.favFolders.filter((f) => !!f.kind)
        : nextCat === "created"
          ? state.favFolders.filter((f) => !f.kind)
          : state.favFolders;
      if (!visibleFolders.includes(cur) && visibleFolders.length) {
        const nextFolder = visibleFolders.find((f) => !f.invalid) || visibleFolders[0];
        loadFavItems(nextFolder.id, false, nextFolder.kind || "");
      } else {
        renderStage();
      }
    };
  });
  if ($("closeBatchSubscribedModalBtn")) {
    $("closeBatchSubscribedModalBtn").onclick = () => {
      closeModal("batchSubscribedModal");
    };
  }
  if ($("cancelBatchSubscribedBtn")) {
    $("cancelBatchSubscribedBtn").onclick = () => {
      closeModal("batchSubscribedModal");
    };
  }
  document.querySelectorAll("#batchSubTabGroup [data-bsubtab]").forEach((btn) => {
    btn.onclick = () => {
      if (batchSubState.running) return;
      batchSubState.tab = btn.dataset.bsubtab || "collected";
      renderBatchSubscribedModal();
    };
  });
  if ($("batchSubFilterInput")) {
    $("batchSubFilterInput").addEventListener("input", (e) => {
      batchSubState.filter = e.target.value;
      renderBatchSubscribedModal();
    });
  }
  if ($("batchSubSelectSeasonsBtn")) {
    $("batchSubSelectSeasonsBtn").onclick = () => {
      if (batchSubState.running) return;
      for (const folder of state.favFolders) {
        if (folder.kind === "season" && !folder.invalid && folder.count > 0) {
          batchSubState.selectedKeys.add(favFolderCompositeKey(folder));
        }
      }
      batchSubState.tab = "collected";
      renderBatchSubscribedModal();
    };
  }
  if ($("batchSubSelectVisibleBtn")) {
    $("batchSubSelectVisibleBtn").onclick = () => {
      if (batchSubState.running) return;
      for (const folder of getBatchSubVisibleFolders()) {
        if (!folder.invalid && folder.count > 0) {
          batchSubState.selectedKeys.add(favFolderCompositeKey(folder));
        }
      }
      renderBatchSubscribedModal();
    };
  }
  if ($("batchSubClearBtn")) {
    $("batchSubClearBtn").onclick = () => {
      if (batchSubState.running) return;
      batchSubState.selectedKeys.clear();
      renderBatchSubscribedModal();
    };
  }
  if ($("batchSubReloadBtn")) {
    $("batchSubReloadBtn").onclick = () => reloadBatchSubscribedFolders();
  }
  if ($("confirmBatchSubscribedBtn")) {
    $("confirmBatchSubscribedBtn").onclick = confirmBatchSubscribedImport;
  }
  $("favRefreshBtn").onclick = () => loadFavFolders(true);
  $("favSelectBtn").onclick = () => {
    setFavSelectMode(!state.favSelectMode);
    renderStage();
  };
  $("favCancelBtn").onclick = () => {
    setFavSelectMode(false);
    renderStage();
  };
  $("favSelectNewBtn").onclick = () => {
    selectFavItems(true);
    renderStage();
  };
  $("favSelectAllBtn").onclick = () => {
    selectFavItems(false);
    renderStage();
  };
  $("favConfirmBtn").onclick = importFavSelection;

  async function cleanVisibleTrackNames() {
    const visibleIds = getVisibleTracksForPlayback().map((t) => t.id);
    if (!visibleIds.length) return;
    try {
      const res = await api("/api/tracks/clean_names", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ids: visibleIds }),
      });
      await loadLibrary();
      showToast(res.changed ? `已自动洗净 ${res.changed} 首曲目的歌名与歌手` : "当前列表歌名已经很干净啦");
    } catch (err) {
      showToast(`操作失败：${err.message}`);
    }
  }
  $("editTrackTitleInput").addEventListener("keydown", (e) => { if (e.key === "Enter" && !isImeComposing(e)) $("confirmEditTrackBtn").click(); });
  $("editTrackArtistInput").addEventListener("keydown", (e) => { if (e.key === "Enter" && !isImeComposing(e)) $("confirmEditTrackBtn").click(); });
  $("sheetEditTitleBtn").onclick = () => {
    const track = getCurrentTrack();
    if (track) openEditTrackModal(track);
  };

  // ===================== Unified Keyboard Shortcuts & Global Paste (W-08) =====================

  function isEditableTarget(target) {
    if (!target) return false;
    const tag = (target.tagName || "").toLowerCase();
    return tag === "input" || tag === "textarea" || tag === "select" || !!target.isContentEditable;
  }

  window.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      if (isTopModalCloseBlocked()) { e.preventDefault(); return; }
      if (closeTopModal()) { e.preventDefault(); return; }
      if (resetDropOverlay()) { e.preventDefault(); return; }
      if (state.view === "bili_fav" && state.favSelectMode && !state.favImporting) {
        e.preventDefault();
        setFavSelectMode(false);
        renderStage();
        $("favSelectBtn").focus();
        return;
      }
      if (state.multiSelectMode || state.selectedTrackIds.size > 0) {
        e.preventDefault();
        clearSelectionState();
        return;
      }
      const qi = $("quickInput");
      if (document.activeElement === qi && qi.value) {
        e.preventDefault();
        clearLocalSearch(true);
        qi.blur();
        return;
      }
      if (closeAllPopovers()) { e.preventDefault(); return; }
      if (state.queueDrawerOpen) {
        closeQueueDrawer();
        e.preventDefault();
        return;
      }
      if (state.sheetOpen) {
        state.sheetOpen = false;
        renderSheet();
        e.preventDefault();
      }
      return;
    }

    const keyLower = String(e.key || "").toLowerCase();
    if ((e.ctrlKey || e.metaKey) && keyLower === "f") {
      if (isAnyModalOpen()) return;
      e.preventDefault();
      const input = $("quickInput");
      if (input) {
        input.focus();
        input.select();
      }
      return;
    }
    if (e.key === "?" && !isEditableTarget(e.target)) {
      const modal = $("shortcutModal");
      const isOpen = !!(modal && modal.style.display && modal.style.display !== "none");
      if (isOpen) {
        e.preventDefault();
        closeModal("shortcutModal");
        return;
      }
      if (isAnyModalOpen()) return;
      e.preventDefault();
      openShortcutHelp();
      return;
    }

    if (e.defaultPrevented) return;
    if (isEditableTarget(e.target) || isAnyModalOpen()) return;
    if (e.key === "/" && !e.altKey) {
      e.preventDefault();
      const input = $("quickInput");
      if (input) {
        input.focus();
        input.select();
      }
      return;
    }
    if (e.ctrlKey || e.metaKey) return;

    if (e.code === "ArrowRight" && e.altKey) { e.preventDefault(); playNext(true); return; }
    if (e.code === "ArrowLeft" && e.altKey) { e.preventDefault(); playPrev(); return; }
    if (e.altKey) return;

    if (keyLower === "q") {
      e.preventDefault();
      toggleQueueDrawer();
      return;
    }
    if (keyLower === "l") {
      e.preventDefault();
      if (state.currentTrackId) toggleFavorite(state.currentTrackId);
      return;
    }

    if (e.code === "Space") {
      if (e.target?.closest?.('button, a, summary, [role="button"], [role="slider"], [role="menuitem"]')) return;
      e.preventDefault();
      togglePlayPause();
    }
    else if (e.code === "ArrowRight" && audio.duration) {
      e.preventDefault();
      audio.currentTime = clampAudioSeekTarget((audio.currentTime || 0) + 5);
    }
    else if (e.code === "ArrowLeft" && audio.duration) {
      e.preventDefault();
      audio.currentTime = clampAudioSeekTarget((audio.currentTime || 0) - 5);
    }
    else if (e.code === "ArrowUp") { e.preventDefault(); applyVolume(audio.volume + 0.05); }
    else if (e.code === "ArrowDown") { e.preventDefault(); applyVolume(audio.volume - 0.05); }
    else if (e.key.toLowerCase() === "f") toggleSheet();
    else if (e.key.toLowerCase() === "m") $("muteBtn").click();
  });

  window.addEventListener("paste", (e) => {
    if (isEditableTarget(e.target) || isAnyModalOpen()) return;
    const text = (e.clipboardData || window.clipboardData)?.getData("text") || "";
    if (looksLikeVideoInput(text)) { e.preventDefault(); quickResolveAndPlay(text); }
  });

  // About BiliWave modal (Attribution & MIT License)
  (() => {
    const openBtn = $("openAboutBtn");
    const modal = $("aboutModal");
    const closeBtn = $("closeAboutModalBtn");
    if (!openBtn || !modal) return;

    let versionLoaded = false;
    async function loadAboutVersion() {
      if (versionLoaded && state.appVersion) return;
      versionLoaded = true;
      let ver = state.appVersion || "";
      if (!ver) {
        try {
          if (typeof window.__TAURI__?.app?.getVersion === "function") {
            ver = await window.__TAURI__.app.getVersion();
          }
        } catch (_) {}
      }
      if (!ver) {
        const health = await loadBackendHealth();
        ver = health?.appVersion || "";
      }
      if (ver) applyAppVersionLabel(ver);
    }

    openBtn.addEventListener("click", () => {
      openModal("aboutModal");
      loadAboutVersion();
    });
    if (closeBtn) closeBtn.addEventListener("click", () => closeModal("aboutModal"));
    modal.querySelectorAll("[data-about-url]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const url = btn.dataset.aboutUrl || "";
        if (url) openInUserBrowser(url);
      });
    });
  })();

  // Desktop Application Updater (Tauri Commands -> biliwave-core::update, zero extra HTTP routes)
  (() => {
    const UPDATE_PREF_AUTO = "biliwave.autoCheckUpdate";
    const UPDATE_PREF_LAST_AT = "biliwave.lastUpdateCheckAt";
    const UPDATE_PREF_IGNORED = "biliwave.ignoredUpdateVersion";
    const UPDATE_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000;

    const invoke = getTauriInvoke();
    const aboutUpdateBlock = $("aboutUpdateBlock");
    if (!invoke) {
      if (aboutUpdateBlock) aboutUpdateBlock.style.display = "none";
      return;
    }

    if (aboutUpdateBlock) aboutUpdateBlock.style.display = "flex";

    let desktopRuntimeMode = "installed";
    let latestUpdateResult = null;
    let isDownloadingUpdate = false;
    let updateDownloadCancelled = false;
    let downloadedUpdatePath = "";
    let downloadedUpdateVersion = "";

    function readStorage(key) {
      try { return window.localStorage.getItem(key); } catch (_) { return null; }
    }
    function writeStorage(key, val) {
      try {
        if (val === null || val === undefined) window.localStorage.removeItem(key);
        else window.localStorage.setItem(key, String(val));
      } catch (_) {}
    }

    function getAutoCheckPref() {
      return readStorage(UPDATE_PREF_AUTO) !== "false";
    }
    function getLastCheckAt() {
      const n = Number(readStorage(UPDATE_PREF_LAST_AT) || 0);
      return isFinite(n) && n > 0 ? n : 0;
    }
    function getIgnoredVersion() {
      return (readStorage(UPDATE_PREF_IGNORED) || "").trim();
    }

    function setUpdateDotVisible(visible, latestVer = "") {
      const dot = $("aboutUpdateDot");
      const openBtn = $("openAboutBtn");
      if (dot) dot.style.display = visible ? "inline-block" : "none";
      if (openBtn) {
        openBtn.title = visible && latestVer
          ? `关于 BiliWave（发现新版本 v${latestVer}）`
          : "关于 BiliWave、开源致谢与 MIT 许可";
      }
    }

    async function ensureRuntimeModeLoaded() {
      try {
        const mode = await invoke("get_runtime_mode");
        if (mode === "portable" || mode === "installed") {
          desktopRuntimeMode = mode;
        }
      } catch (_) {}
      return desktopRuntimeMode;
    }

    function syncUpdateModalControls() {
      const result = latestUpdateResult;
      if (!result) return;
      const isPortable = desktopRuntimeMode === "portable";
      const isDownloaded = !!(downloadedUpdatePath && downloadedUpdateVersion === result.latestVersion);
      const canDirectDownload = !!(result.downloadUrl && result.assetName);

      const isMac = isMacPlatform();
      const updateCopy = getUpdateUiCopy({ isMac, isPortable });

      $("updateVersionLine").textContent = `v${result.currentVersion} → v${result.latestVersion}`;
      const metaParts = [updateCopy.packageLabel];
      if (result.assetSizeBytes) metaParts.push(fmtBytes(result.assetSizeBytes));
      if (result.expectedSha256) metaParts.push("SHA-256 校验");
      $("updateMetaLine").textContent = metaParts.join(" · ");

      const notes = (result.releaseNotes || "").trim();
      $("updateReleaseNotes").textContent = notes || "本次发布未附带更新日志，可点击「浏览器下载」前往 GitHub Releases 查看详情。";

      const actionBtn = $("updateActionBtn");
      const readyHint = $("updateReadyHint");
      const progressWrap = $("updateProgressWrap");

      if (isDownloadingUpdate) {
        actionBtn.disabled = true;
        actionBtn.textContent = "下载中…";
        progressWrap.style.display = "flex";
        readyHint.style.display = "none";
      } else if (isDownloaded) {
        actionBtn.disabled = false;
        actionBtn.textContent = updateCopy.downloadedBtnLabel;
        progressWrap.style.display = "flex";
        $("updateProgressBarFill").style.width = "100%";
        $("updateProgressText").textContent = "下载完成，完整性校验通过";
        readyHint.style.display = "block";
        readyHint.textContent = updateCopy.readyHint;
      } else {
        actionBtn.disabled = false;
        actionBtn.textContent = canDirectDownload ? "立即更新" : "浏览器下载";
        progressWrap.style.display = "none";
        readyHint.style.display = "none";
      }
      const cancelDownloadBtn = $("updateCancelDownloadBtn");
      if (cancelDownloadBtn) cancelDownloadBtn.style.display = isDownloadingUpdate ? "inline-flex" : "none";
    }

    function openUpdateModal(result) {
      if (!result) return;
      latestUpdateResult = result;
      syncUpdateModalControls();
      openModal("updateModal");
    }

    async function runUpdateCheck({ manual = false } = {}) {
      try {
        await ensureRuntimeModeLoaded();
        const result = await invoke("check_app_update");
        writeStorage(UPDATE_PREF_LAST_AT, Date.now());
        if (!result) return null;

        const statusEl = $("aboutUpdateStatusText");
        if (result.hasUpdate) {
          latestUpdateResult = result;
          const ver = result.latestVersion || "";
          const ignored = !manual && ver && ver === getIgnoredVersion();
          if (ignored) {
            setUpdateDotVisible(false);
            if (statusEl) statusEl.textContent = `发现新版本 v${ver}（已忽略自动提醒）`;
            return result;
          }
          setUpdateDotVisible(true, ver);
          if (statusEl) statusEl.textContent = `发现新版本 v${ver}（当前 v${result.currentVersion}）`;
          if (manual) {
            closeModal("aboutModal");
            openUpdateModal(result);
          } else if (!isAnyModalOpen()) {
            openUpdateModal(result);
          }
        } else {
          setUpdateDotVisible(false);
          const curVer = result.currentVersion || state.appVersion || "";
          if (statusEl) statusEl.textContent = curVer ? `当前已是最新版本（v${curVer}）` : "当前已是最新版本";
          if (manual) {
            showToast(curVer ? `当前已是最新版本（v${curVer}）` : "当前已是最新版本");
          }
        }
        return result;
      } catch (err) {
        if (manual) {
          const msg = typeof err === "string" ? err : (err?.message || "网络或接口暂不可用");
          const statusEl = $("aboutUpdateStatusText");
          if (statusEl) statusEl.textContent = "检查更新失败，可稍后重试或前往 GitHub Releases 查看";
          showToast(`检查更新失败：${msg}`);
        }
        return null;
      }
    }

    const autoToggle = $("autoCheckUpdateToggle");
    if (autoToggle) {
      autoToggle.checked = getAutoCheckPref();
      autoToggle.addEventListener("change", () => {
        writeStorage(UPDATE_PREF_AUTO, autoToggle.checked ? "true" : "false");
      });
    }

    const checkBtn = $("checkUpdateBtn");
    if (checkBtn) {
      checkBtn.onclick = () =>
        withBusy(checkBtn, "检查中…", () => runUpdateCheck({ manual: true }));
    }

    $("closeUpdateModalBtn").onclick = () => closeModal("updateModal");
    $("updateLaterBtn").onclick = () => closeModal("updateModal");
    $("updateCancelDownloadBtn").onclick = () => {
      if (!isDownloadingUpdate) return;
      updateDownloadCancelled = true;
      isDownloadingUpdate = false;
      updateDownloadActive = false;
      syncUpdateModalControls();
      $("updateProgressText").textContent = "已取消下载";
      showToast("已取消更新下载");
      try { invoke("cancel_app_update_download").catch(() => {}); } catch (_) {}
    };
    $("updateIgnoreBtn").onclick = () => {
      const ver = latestUpdateResult?.latestVersion || "";
      if (ver) {
        writeStorage(UPDATE_PREF_IGNORED, ver);
        setUpdateDotVisible(false);
        showToast(`已忽略 v${ver} 的自动更新提醒`);
      }
      closeModal("updateModal");
    };
    $("updateBrowserDownloadBtn").onclick = () => {
      const url = latestUpdateResult?.releaseUrl || "https://github.com/Dongyurocket/BiliWave/releases";
      openInUserBrowser(url);
    };

    $("updateActionBtn").onclick = async () => {
      const result = latestUpdateResult;
      if (!result || isDownloadingUpdate) return;
      const isPortable = desktopRuntimeMode === "portable";

      if (downloadedUpdatePath && downloadedUpdateVersion === result.latestVersion) {
        try {
          const updateCopy = getUpdateUiCopy({ isMac: isMacPlatform(), isPortable });
          await invoke("launch_windows_update", {
            downloadedPath: downloadedUpdatePath,
            isPortable,
          });
          showToast(updateCopy.launchToast);
        } catch (err) {
          const msg = typeof err === "string" ? err : (err?.message || "启动更新失败");
          showToast(`启动更新失败：${msg}`);
        }
        return;
      }

      if (!result.downloadUrl || !result.assetName) {
        openInUserBrowser(result.releaseUrl || "https://github.com/Dongyurocket/BiliWave/releases");
        return;
      }

      isDownloadingUpdate = true;
      updateDownloadActive = true;
      updateDownloadCancelled = false;
      downloadedUpdatePath = "";
      downloadedUpdateVersion = "";
      $("updateProgressBarFill").style.width = "0%";
      $("updateProgressText").textContent = "正在连接并下载更新包…";
      syncUpdateModalControls();

      try {
        const savedPath = await invoke("download_app_update", {
          downloadUrl: result.downloadUrl,
          assetName: result.assetName,
          expectedSha256: result.expectedSha256 || null,
        });
        if (updateDownloadCancelled) return;
        downloadedUpdatePath = savedPath;
        downloadedUpdateVersion = result.latestVersion;
        isDownloadingUpdate = false;
        updateDownloadActive = false;
        syncUpdateModalControls();
        showToast("更新包下载并校验完成");
      } catch (err) {
        if (updateDownloadCancelled) return;
        isDownloadingUpdate = false;
        updateDownloadActive = false;
        const msg = typeof err === "string" ? err : (err?.message || "下载或校验失败");
        syncUpdateModalControls();
        $("updateProgressWrap").style.display = "flex";
        $("updateProgressText").textContent = `下载失败：${msg}`;
        $("updateActionBtn").textContent = "重试下载";
        showToast(`下载更新失败：${msg}`);
      }
    };

    if (window.__TAURI__?.event?.listen) {
      window.__TAURI__.event.listen("update-download-progress", (event) => {
        const p = event?.payload || {};
        const dl = Number(p.downloadedBytes || 0);
        const total = Number(p.totalBytes || 0);
        const wrap = $("updateProgressWrap");
        if (wrap && isDownloadingUpdate) wrap.style.display = "flex";
        if (total > 0) {
          const pct = Math.min(100, Math.round((dl / total) * 100));
          $("updateProgressBarFill").style.width = `${pct}%`;
          $("updateProgressText").textContent = `正在下载更新包… ${pct}%（${fmtBytes(dl)} / ${fmtBytes(total)}）`;
        } else {
          $("updateProgressText").textContent = `正在下载更新包… ${fmtBytes(dl)}`;
        }
      }).catch(() => {});
    }

    // Delayed silent startup check (4s after launch, throttled to once per 24h).
    if (getAutoCheckPref() && Date.now() - getLastCheckAt() >= UPDATE_CHECK_INTERVAL_MS) {
      setTimeout(() => {
        runUpdateCheck({ manual: false });
      }, 4000);
    }
  })();

  // Desktop Tauri Tray / Global Shortcut / First-Time Minimize Events (D-03)
  if (window.__TAURI__?.event?.listen) {
    window.__TAURI__.event.listen("biliwave://media-action", (event) => {
      const action = event?.payload;
      if (action === "toggle" || action === "play_pause") togglePlayPause();
      else if (action === "prev") playPrev();
      else if (action === "next") playNext(true);
    }).catch(() => {});

    let pendingTrayToastMsg = "";
    const flushPendingTrayToast = () => {
      if (!pendingTrayToastMsg || document.visibilityState !== "visible") return;
      const pending = pendingTrayToastMsg;
      pendingTrayToastMsg = "";
      showToast(pending);
    };
    document.addEventListener("visibilitychange", flushPendingTrayToast);
    window.addEventListener("focus", flushPendingTrayToast);

    window.__TAURI__.event.listen("biliwave://tray-minimized-first-time", (event) => {
      saveSettings({ trayHintShown: true });
      const msg = typeof event?.payload === "string" && event.payload
        ? event.payload
        : getPlatformCopy().trayFirstTimeFallback;
      if (document.visibilityState === "visible") {
        showToast(msg);
      } else {
        pendingTrayToastMsg = msg;
      }
    }).catch(() => {});
  }

  // Apply platform-specific copy (Windows vs macOS) on startup
  applyPlatformAdaptiveCopy();
  window.addEventListener("resize", () => updateQnButtonUI());
  if (window.matchMedia) {
    try {
      window.matchMedia("(prefers-color-scheme: light)").addEventListener("change", () => {
        if ((state.settings.theme || "dark") === "system") applyThemePreference("system");
      });
    } catch (_) {}
  }

  // ===================== Batch C4: Collection Progress Lifecycle =====================

  // 页面卸载 / 隐藏前立即落盘合集断点（不受 5s 节流限制）。
  window.addEventListener("pagehide", () => { recordCollectionProgress(true); writeQueueSnapshotNow(); });
  window.addEventListener("beforeunload", () => { recordCollectionProgress(true); writeQueueSnapshotNow(); });
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) recordCollectionProgress(true);
  });

  // 头部「整理」菜单与「全部 / 仅合集」视图筛选绑定。
  (() => {
    const tidyBtn = $("libraryTidyBtn");
    const tidyMenu = $("libraryTidyMenu");
    if (tidyBtn && tidyMenu) {
      const positionHeaderTidyMenu = () => {
        const rect = tidyBtn.getBoundingClientRect();
        const menuWidth = tidyMenu.offsetWidth || 172;
        const menuHeight = tidyMenu.offsetHeight || 88;
        const left = Math.min(Math.max(8, rect.right - menuWidth), Math.max(8, window.innerWidth - menuWidth - 8));
        const top = Math.min(rect.bottom + 8, Math.max(8, window.innerHeight - menuHeight - 8));
        tidyMenu.style.position = "fixed";
        tidyMenu.style.left = `${left}px`;
        tidyMenu.style.top = `${top}px`;
        tidyMenu.style.right = "auto";
      };
      tidyBtn.onclick = (e) => {
        e.stopPropagation();
        const wasOpen = tidyMenu.style.display === "flex";
        closeAllPopovers();
        if (wasOpen) return;
        positionHeaderTidyMenu();
        tidyMenu.style.display = "flex";
        tidyBtn.setAttribute("aria-expanded", "true");
      };
      tidyMenu.onclick = (e) => {
        const item = e.target.closest("[data-tidycmm]");
        if (!item) return;
        tidyMenu.style.display = "none";
        tidyBtn.setAttribute("aria-expanded", "false");
        const cmd = item.dataset.tidycmm;
        if (cmd === "cleanNames") withBusy(tidyBtn, "", cleanVisibleTrackNames);
        else if (cmd === "multiSelect") $("multiSelectBtn")?.click();
      };
      document.addEventListener("click", (e) => {
        if (e.target.closest("#libraryTidyMenu") || e.target.closest("#libraryTidyBtn")) return;
        tidyMenu.style.display = "none";
        tidyBtn.setAttribute("aria-expanded", "false");
      });
    }
    document.querySelectorAll("[data-collectionfilter]").forEach((btn) => {
      btn.onclick = () => {
        state.renamingTrackId = null;
        state.collectionOnly = btn.dataset.collectionfilter === "collections";
        renderStage();
      };
    });
  })();

  // 初始化本地持久化偏好（合集断点与正倒序）。
  loadCollectionProgress();
  loadCollectionOrderPrefs();

  bootstrapApp();
})();
