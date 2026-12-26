/* SPDX-License-Identifier: MIT */
/* BiliWave Core Frontend Utilities, Desktop Bridge & API Client (Zero-Build) */

(function initBiliWaveCore(global) {
  "use strict";

  const $ = (id) => document.getElementById(id);

  function fmtTime(sec) {
    if (!isFinite(sec) || sec < 0) return "0:00";
    const s = Math.floor(sec);
    const minutes = Math.floor(s / 60);
    const seconds = String(s % 60).padStart(2, "0");
    if (s < 3600) return `${minutes}:${seconds}`;
    return `${Math.floor(s / 3600)}:${String(minutes % 60).padStart(2, "0")}:${seconds}`;
  }

  function fmtBytes(bytes) {
    if (!bytes) return "0 MB";
    const mb = bytes / (1024 * 1024);
    if (mb < 1) return `${(bytes / 1024).toFixed(0)} KB`;
    return mb >= 1024 ? `${(mb / 1024).toFixed(2)} GB` : `${mb.toFixed(1)} MB`;
  }

  function fmtViews(n) {
    if (!n) return "";
    if (n >= 10000) return `${(n / 10000).toFixed(1)}万播放`;
    return `${n}播放`;
  }

  function isImeComposing(e) {
    return Boolean(e?.isComposing || e?.keyCode === 229);
  }

  function escapeHtml(str) {
    return String(str ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function looksLikeVideoInput(text) {
    return /(BV1[0-9A-Za-z]{9}|(?:^|[\s/])av\d{4,}|b23\.tv\/|b22\.top\/|bilibili\.com\/(?:video|medialist|list)\/|space\.bilibili\.com\/\d+\/(?:favlist|channel\/(?:collectiondetail|seriesdetail)|lists)|youtu\.be\/|youtube\.com\/watch)/i.test(text);
  }

  function isMacPlatform() {
    const bridgePlatform = String(global.__BILIWAVE_DESKTOP__?.platform || "").trim().toLowerCase();
    if (bridgePlatform) {
      return bridgePlatform === "macos" || bridgePlatform === "darwin";
    }
    const nav = global.navigator || {};
    const raw = String(nav.userAgentData?.platform || nav.platform || nav.userAgent || "");
    return /macintosh|mac os x|macintel|macarm|macos|darwin|^mac\b/i.test(raw);
  }

  function debounce(fn, delayMs) {
    let timer = null;
    return function debounced(...args) {
      if (timer) clearTimeout(timer);
      timer = setTimeout(() => {
        timer = null;
        fn.apply(this, args);
      }, delayMs);
    };
  }

  function showToast(msg) {
    const stack = $("toastStack");
    if (!stack || !msg) return;
    const el = document.createElement("div");
    el.className = "toast";
    el.textContent = msg;
    stack.appendChild(el);
    setTimeout(() => {
      el.style.opacity = "0";
      el.style.transition = "opacity 0.25s ease";
      setTimeout(() => el.remove(), 260);
    }, 2400);
  }

  function getDesktopBridge() {
    const cfg = global.__BILIWAVE_DESKTOP__;
    return cfg && cfg.isDesktop && cfg.serverUrl ? cfg : null;
  }

  function getTauriInvoke() {
    if (global.__TAURI__?.core?.invoke) return global.__TAURI__.core.invoke;
    if (global.__TAURI_INTERNALS__?.invoke) return global.__TAURI_INTERNALS__.invoke;
    return null;
  }

  function isDesktopScopedMediaMode() {
    return Boolean(getDesktopBridge() && getTauriInvoke());
  }

  function apiUrl(path) {
    const bridge = getDesktopBridge();
    if (!bridge || !path || /^https?:\/\//i.test(path)) return path;
    return bridge.serverUrl.replace(/\/+$/, "") + path;
  }

  function appendMediaToken(path, token) {
    const full = apiUrl(path);
    const sep = full.includes("?") ? "&" : "?";
    return `${full}${sep}token=${encodeURIComponent(token)}`;
  }

  function mediaUrl(path) {
    if (!path) return "";
    const bridge = getDesktopBridge();
    if (!bridge) return path;
    const full = apiUrl(path);
    if (!bridge.token || !String(path).startsWith("/api/")) return full;
    return appendMediaToken(path, bridge.token);
  }

  const mediaTokenCache = new Map();
  const mediaTokenInflight = new Map();

  function normalizeMediaTokenPath(path) {
    return String(path || "").split("?")[0];
  }

  function mediaTokenExpiryMs(token) {
    const parts = String(token || "").split(".");
    if (parts.length >= 2 && parts[0] === "m1") {
      const exp = Number(parts[1]);
      if (Number.isFinite(exp) && exp > 0) return exp * 1000;
    }
    return 0;
  }

  function getCachedMediaToken(pathKey) {
    const cleanPath = normalizeMediaTokenPath(pathKey);
    if (!cleanPath) return "";
    const entry = mediaTokenCache.get(cleanPath);
    if (!entry) return "";
    if (entry.expiresAt && Date.now() >= entry.expiresAt - 15000) {
      mediaTokenCache.delete(cleanPath);
      return "";
    }
    return entry.token;
  }

  function invalidateMediaToken(path) {
    const cleanPath = normalizeMediaTokenPath(path);
    if (!cleanPath) return;
    mediaTokenCache.delete(cleanPath);
    mediaTokenInflight.delete(cleanPath);
  }

  async function issueMediaToken(path) {
    const invoke = getTauriInvoke();
    const cleanPath = normalizeMediaTokenPath(path);
    if (!invoke || !cleanPath) return "";
    if (mediaTokenInflight.has(cleanPath)) {
      return mediaTokenInflight.get(cleanPath);
    }
    let settled = false;
    let pending = null;
    pending = (async () => {
      try {
        const res = await invoke("issue_media_token", { path: cleanPath });
        const token = typeof res === "string" ? res : String(res?.token || "");
        if (!token) return "";
        if (mediaTokenInflight.get(cleanPath) === pending) {
          mediaTokenCache.set(cleanPath, { token, expiresAt: mediaTokenExpiryMs(token) });
        }
        return token;
      } catch (_) {
        return "";
      } finally {
        settled = true;
        if (pending && mediaTokenInflight.get(cleanPath) === pending) {
          mediaTokenInflight.delete(cleanPath);
        }
      }
    })();
    if (!settled) {
      mediaTokenInflight.set(cleanPath, pending);
    }
    return pending;
  }

  function mediaUrlSyncIfReady(path) {
    if (!path) return "";
    if (!isDesktopScopedMediaMode()) return mediaUrl(path);
    const rawPath = String(path);
    if (!rawPath.startsWith("/api/")) return apiUrl(rawPath);
    const cleanPath = normalizeMediaTokenPath(rawPath);
    const token = getCachedMediaToken(cleanPath);
    if (!token) return "";
    return appendMediaToken(rawPath, token);
  }

  async function preloadMediaToken(path) {
    if (!path || !isDesktopScopedMediaMode()) return "";
    const cleanPath = normalizeMediaTokenPath(path);
    if (!cleanPath) return "";
    return getCachedMediaToken(cleanPath) || issueMediaToken(cleanPath);
  }

  /**
   * Resolve a media URL preferring a short-lived scoped `m1.` token issued by the
   * Tauri runtime. In desktop scoped mode, `/api/*` paths never fall back to the
   * main SessionToken. Standalone browser mode keeps the legacy mediaUrl() behavior.
   */
  async function mediaUrlAsync(path) {
    if (!path) return "";
    if (!isDesktopScopedMediaMode()) return mediaUrl(path);
    const rawPath = String(path);
    if (!rawPath.startsWith("/api/")) return apiUrl(rawPath);
    const cleanPath = normalizeMediaTokenPath(rawPath);
    let token = getCachedMediaToken(cleanPath);
    if (!token) token = await issueMediaToken(cleanPath);
    if (!token) return "";
    return appendMediaToken(rawPath, token);
  }

  async function api(path, opts = {}) {
    const bridge = getDesktopBridge();
    const reqOpts = { ...opts };
    if (bridge && bridge.token) {
      const headers = new Headers(opts.headers || {});
      headers.set(bridge.tokenHeader || "X-BiliWave-Token", bridge.token);
      reqOpts.headers = headers;
    }
    const res = await fetch(apiUrl(path), reqOpts);
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || `请求失败 (${res.status})`);
    return data;
  }

  async function fetchBackendHealth() {
    const data = await api("/api/health");
    const caps = data?.capabilities || {};
    return {
      ok: !!data?.ok,
      appVersion: data?.appVersion || data?.version || "",
      capabilities: {
        whisperTranscribe: caps.whisperTranscribe !== false,
        ytDlpConfigured: !!caps.ytDlpConfigured,
      },
    };
  }

  async function openInUserBrowser(url) {
    const raw = String(url ?? "").trim();
    if (!raw || /[\u0000-\u001f\u007f]/.test(raw) || !/^https?:\/\//i.test(raw)) return false;
    url = raw;
    const invoke = getTauriInvoke();
    if (invoke) {
      try {
        await invoke("plugin:opener|open_url", { url });
        return;
      } catch (_) {
        // Fallback to local server external opener when plugin call fails.
      }
    }
    try {
      await api("/api/open_external", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ url }),
      });
    } catch (_) {
      global.open(url, "_blank", "noopener,noreferrer");
    }
  }

  let lastTrayKey = "";
  function syncDesktopTrayPlayback(title, artist, isPlaying) {
    const invoke = getTauriInvoke();
    if (!invoke) return;
    const safeTitle = String(title || "");
    const safeArtist = String(artist || "");
    const playing = !!isPlaying;
    const key = `${safeTitle}\u0000${safeArtist}\u0000${playing ? 1 : 0}`;
    if (key === lastTrayKey) return;
    lastTrayKey = key;
    invoke("update_tray_playback", {
      title: safeTitle,
      artist: safeArtist,
      isPlaying: playing,
    }).catch(() => {});
  }

  function prefersReducedMotion() {
    return !!(global.matchMedia && global.matchMedia("(prefers-reduced-motion: reduce)").matches);
  }

  /**
   * Prevents duplicate submission on async buttons by disabling the control and
   * showing a temporary busy label while the operation is in flight.
   */
  async function withBusy(btn, busyLabel, fn) {
    if (!btn) return fn();
    if (btn.dataset.busy === "1") return undefined;
    btn.dataset.busy = "1";
    const prevDisabled = btn.disabled;
    const hasSvg = !!btn.querySelector("svg");
    const labelSpan = hasSvg ? btn.querySelector("span") : null;
    const prevText = labelSpan ? labelSpan.textContent : btn.textContent;
    btn.disabled = true;
    btn.classList.add("is-busy");
    if (busyLabel) {
      if (labelSpan) labelSpan.textContent = busyLabel;
      else if (!hasSvg) btn.textContent = busyLabel;
    }
    try {
      return await fn();
    } finally {
      delete btn.dataset.busy;
      btn.disabled = prevDisabled;
      btn.classList.remove("is-busy");
      if (busyLabel) {
        if (labelSpan) labelSpan.textContent = prevText;
        else if (!hasSvg) btn.textContent = prevText;
      }
    }
  }

  global.BiliWaveCore = Object.freeze({
    $,
    fmtTime,
    fmtBytes,
    fmtViews,
    isImeComposing,
    escapeHtml,
    looksLikeVideoInput,
    isMacPlatform,
    debounce,
    showToast,
    prefersReducedMotion,
    getDesktopBridge,
    getTauriInvoke,
    isDesktopScopedMediaMode,
    apiUrl,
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
  });
})(window);
