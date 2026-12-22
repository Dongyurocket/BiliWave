/* SPDX-License-Identifier: MIT */
/* BiliWave Unified Modal Stack & Destructive Confirmation Helper (Zero-Build) */

(function initBiliWaveModals(global) {
  "use strict";

  const registry = new Map();
  const openStack = [];

  function isElementVisible(el) {
    return !!(el && el.style.display && el.style.display !== "none");
  }

  function registerModal(id, opts = {}) {
    const el = document.getElementById(id);
    if (!el) return null;
    const entry = {
      id,
      el,
      openerEl: null,
      onClose: typeof opts.onClose === "function" ? opts.onClose : null,
    };
    registry.set(id, entry);

    if (opts.closeOnBackdrop !== false && !el.dataset.modalBackdropBound) {
      el.dataset.modalBackdropBound = "1";
      el.addEventListener("click", (e) => {
        if (e.target === el) {
          closeModal(id);
        }
      });
    }
    return entry;
  }

  function openModal(id) {
    let entry = registry.get(id);
    if (!entry) entry = registerModal(id);
    if (!entry) return;
    if (!isElementVisible(entry.el)) {
      const active = document.activeElement;
      entry.openerEl = active && active !== document.body && !entry.el.contains(active) ? active : null;
    }
    entry.el.style.display = "grid";
    const existingIdx = openStack.indexOf(id);
    if (existingIdx >= 0) openStack.splice(existingIdx, 1);
    openStack.push(id);
  }

  function closeModal(id) {
    const entry = registry.get(id);
    const el = entry ? entry.el : document.getElementById(id);
    if (!el) return;
    const wasVisible = isElementVisible(el);
    el.style.display = "none";
    const idx = openStack.indexOf(id);
    if (idx >= 0) openStack.splice(idx, 1);
    if (wasVisible && entry && entry.onClose) {
      entry.onClose();
    }
    if (wasVisible && entry && entry.openerEl && typeof entry.openerEl.focus === "function" && document.contains(entry.openerEl)) {
      const opener = entry.openerEl;
      entry.openerEl = null;
      try { opener.focus({ preventScroll: true }); } catch (_) {}
    }
  }

  function isAnyModalOpen() {
    for (const entry of registry.values()) {
      if (isElementVisible(entry.el)) return true;
    }
    const allBackdrops = document.querySelectorAll(".modal-backdrop");
    for (const node of allBackdrops) {
      if (isElementVisible(node)) return true;
    }
    return false;
  }

  function closeTopModal() {
    // Prefer tracked stack order (most recently opened first).
    while (openStack.length > 0) {
      const topId = openStack[openStack.length - 1];
      const entry = registry.get(topId);
      if (entry && isElementVisible(entry.el)) {
        closeModal(topId);
        return true;
      }
      openStack.pop();
    }
    // Fallback: close any visible registered or unregistered modal backdrop.
    const entries = Array.from(registry.values()).reverse();
    for (const entry of entries) {
      if (isElementVisible(entry.el)) {
        closeModal(entry.id);
        return true;
      }
    }
    const visible = Array.from(document.querySelectorAll(".modal-backdrop")).filter(isElementVisible);
    if (visible.length > 0) {
      const last = visible[visible.length - 1];
      last.style.display = "none";
      return true;
    }
    return false;
  }

  let confirmResolver = null;
  let confirmInitialized = false;

  function ensureConfirmModalBound() {
    if (confirmInitialized) return;
    confirmInitialized = true;

    const finish = (accepted) => {
      const resolve = confirmResolver;
      confirmResolver = null;
      closeModal("confirmModal");
      if (resolve) resolve(!!accepted);
    };

    registerModal("confirmModal", {
      closeOnBackdrop: true,
      onClose: () => {
        if (confirmResolver) {
          const resolve = confirmResolver;
          confirmResolver = null;
          resolve(false);
        }
      },
    });

    const closeBtn = document.getElementById("closeConfirmModalBtn");
    const cancelBtn = document.getElementById("cancelConfirmBtn");
    const okBtn = document.getElementById("okConfirmBtn");
    if (closeBtn) closeBtn.addEventListener("click", () => finish(false));
    if (cancelBtn) cancelBtn.addEventListener("click", () => finish(false));
    if (okBtn) okBtn.addEventListener("click", () => finish(true));
  }

  function confirmAction(opts = {}) {
    ensureConfirmModalBound();
    const modal = document.getElementById("confirmModal");
    const titleEl = document.getElementById("confirmModalTitle");
    const msgEl = document.getElementById("confirmModalMsg");
    const okBtn = document.getElementById("okConfirmBtn");
    const cancelBtn = document.getElementById("cancelConfirmBtn");

    if (!modal || !titleEl || !msgEl || !okBtn) {
      return Promise.resolve(global.confirm(opts.message || opts.title || "确认执行此操作？"));
    }

    // Cancel any previous pending confirmation cleanly.
    if (confirmResolver) {
      const prev = confirmResolver;
      confirmResolver = null;
      prev(false);
    }

    titleEl.textContent = opts.title || "确认操作";
    msgEl.textContent = opts.message || "";
    okBtn.textContent = opts.confirmText || "确认";
    if (cancelBtn) cancelBtn.textContent = opts.cancelText || "取消";
    okBtn.classList.toggle("danger", opts.danger !== false);
    okBtn.classList.toggle("primary", opts.danger === false);

    openModal("confirmModal");
    setTimeout(() => okBtn.focus(), 30);

    return new Promise((resolve) => {
      confirmResolver = resolve;
    });
  }

  global.BiliWaveModals = Object.freeze({
    registerModal,
    openModal,
    closeModal,
    closeTopModal,
    isAnyModalOpen,
    confirmAction,
  });
})(window);
