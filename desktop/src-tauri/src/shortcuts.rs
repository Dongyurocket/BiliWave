//! Global background playback shortcuts (non-conflicting with WebView2 SMTC).
//!
//! Hardware media keys (`MediaPlayPause`, `MediaTrackPrevious`, `MediaTrackNext`)
//! are handled natively by WebView2 `navigator.mediaSession` + Windows SMTC so
//! registering them globally would double-fire or hijack other media apps when idle.
//! Instead, we register `Ctrl+Alt+Space`, `Ctrl+Alt+Left`, and `Ctrl+Alt+Right`
//! as safe background controls when minimized to the system tray, and surface
//! registration/conflict status plus an enable/disable toggle to the Settings UI.

use std::sync::Mutex;

use serde::{Deserialize, Serialize};
use tauri::plugin::TauriPlugin;
use tauri::{AppHandle, Manager, Runtime};
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Modifiers, Shortcut, ShortcutState};

use crate::tray::emit_media_action;

/// Per-shortcut registration status exposed to the Settings modal.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShortcutEntryStatus {
    pub action: String,
    pub label: String,
    pub accelerator: String,
    pub registered: bool,
    pub error: Option<String>,
}

/// Aggregated status of all BiliWave background global shortcuts.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GlobalShortcutsStatus {
    pub enabled: bool,
    pub entries: Vec<ShortcutEntryStatus>,
    pub has_conflicts: bool,
}

impl Default for GlobalShortcutsStatus {
    fn default() -> Self {
        Self::disabled()
    }
}

impl GlobalShortcutsStatus {
    pub fn disabled() -> Self {
        let entries = default_shortcut_specs()
            .into_iter()
            .map(|spec| ShortcutEntryStatus {
                action: spec.action.to_string(),
                label: spec.label.to_string(),
                accelerator: spec.accelerator.to_string(),
                registered: false,
                error: None,
            })
            .collect();
        Self {
            enabled: false,
            entries,
            has_conflicts: false,
        }
    }

    pub fn from_entries(enabled: bool, entries: Vec<ShortcutEntryStatus>) -> Self {
        let has_conflicts = enabled && entries.iter().any(|entry| !entry.registered);
        Self {
            enabled,
            entries,
            has_conflicts,
        }
    }
}

/// Tauri managed state caching the latest global shortcut registration snapshot.
#[derive(Default)]
pub struct GlobalShortcutsState {
    inner: Mutex<GlobalShortcutsStatus>,
}

impl GlobalShortcutsState {
    pub fn snapshot(&self) -> GlobalShortcutsStatus {
        self.inner
            .lock()
            .map(|guard| guard.clone())
            .unwrap_or_default()
    }

    pub fn update(&self, status: GlobalShortcutsStatus) {
        if let Ok(mut guard) = self.inner.lock() {
            *guard = status;
        }
    }
}

#[derive(Debug, Clone, Copy)]
struct ShortcutSpec {
    action: &'static str,
    label: &'static str,
    accelerator: &'static str,
    key: Code,
}

fn default_shortcut_specs_for_platform(is_macos: bool) -> [ShortcutSpec; 3] {
    if is_macos {
        [
            ShortcutSpec {
                action: "toggle",
                label: "播放 / 暂停",
                accelerator: "Control+Option+Space",
                key: Code::Space,
            },
            ShortcutSpec {
                action: "prev",
                label: "上一首",
                accelerator: "Control+Option+Left",
                key: Code::ArrowLeft,
            },
            ShortcutSpec {
                action: "next",
                label: "下一首",
                accelerator: "Control+Option+Right",
                key: Code::ArrowRight,
            },
        ]
    } else {
        [
            ShortcutSpec {
                action: "toggle",
                label: "播放 / 暂停",
                accelerator: "Ctrl+Alt+Space",
                key: Code::Space,
            },
            ShortcutSpec {
                action: "prev",
                label: "上一首",
                accelerator: "Ctrl+Alt+Left",
                key: Code::ArrowLeft,
            },
            ShortcutSpec {
                action: "next",
                label: "下一首",
                accelerator: "Ctrl+Alt+Right",
                key: Code::ArrowRight,
            },
        ]
    }
}

fn default_shortcut_specs() -> [ShortcutSpec; 3] {
    default_shortcut_specs_for_platform(cfg!(target_os = "macos"))
}

fn format_shortcut_registration_error(err: &str, is_macos: bool) -> String {
    let trimmed = err.trim();
    if is_macos {
        if trimmed.is_empty() {
            "全局快捷键注册失败（可能被其他应用占用或缺少辅助功能权限）".to_string()
        } else {
            format!("{trimmed}（若在 macOS 下无法响应，请检查是否与其他快捷键冲突或在「系统设置 → 隐私与安全性 → 辅助功能」中授权）")
        }
    } else {
        trimmed.to_string()
    }
}

fn build_shortcut(key: Code) -> Shortcut {
    Shortcut::new(Some(Modifiers::CONTROL | Modifiers::ALT), key)
}

/// Builds the global shortcut plugin with a background media-action dispatcher.
pub fn plugin<R: Runtime>() -> TauriPlugin<R> {
    tauri_plugin_global_shortcut::Builder::new()
        .with_handler(|app, shortcut, event| {
            if event.state() != ShortcutState::Pressed {
                return;
            }
            if let Some(action) = action_for_shortcut(shortcut) {
                emit_media_action(app, action);
            }
        })
        .build()
}

/// Registers or unregisters BiliWave's background shortcuts and returns the live status.
///
/// Failures are intentionally non-fatal so another app claiming a hotkey never
/// prevents BiliWave from starting; conflicts are surfaced via [`GlobalShortcutsStatus`].
pub fn apply_media_shortcuts<R: Runtime>(
    app: &AppHandle<R>,
    enabled: bool,
) -> GlobalShortcutsStatus {
    let manager = app.global_shortcut();
    let specs = default_shortcut_specs();

    if !enabled {
        for spec in specs {
            let shortcut = build_shortcut(spec.key);
            if manager.is_registered(shortcut) {
                let _ = manager.unregister(shortcut);
            }
        }
        let status = GlobalShortcutsStatus::disabled();
        if let Some(state) = app.try_state::<GlobalShortcutsState>() {
            state.update(status.clone());
        }
        return status;
    }

    let mut entries = Vec::with_capacity(specs.len());
    for spec in specs {
        let shortcut = build_shortcut(spec.key);
        let outcome = if manager.is_registered(shortcut) {
            Ok(())
        } else {
            manager.register(shortcut)
        };
        match outcome {
            Ok(()) => entries.push(ShortcutEntryStatus {
                action: spec.action.to_string(),
                label: spec.label.to_string(),
                accelerator: spec.accelerator.to_string(),
                registered: true,
                error: None,
            }),
            Err(err) => entries.push(ShortcutEntryStatus {
                action: spec.action.to_string(),
                label: spec.label.to_string(),
                accelerator: spec.accelerator.to_string(),
                registered: false,
                error: Some(format_shortcut_registration_error(
                    &err.to_string(),
                    cfg!(target_os = "macos"),
                )),
            }),
        }
    }

    let status = GlobalShortcutsStatus::from_entries(true, entries);
    if let Some(state) = app.try_state::<GlobalShortcutsState>() {
        state.update(status.clone());
    }
    status
}

/// Best-effort registration of non-conflicting background playback shortcuts.
pub fn register_default_media_shortcuts<R: Runtime>(app: &AppHandle<R>) -> GlobalShortcutsStatus {
    apply_media_shortcuts(app, true)
}

pub fn action_for_shortcut(shortcut: &Shortcut) -> Option<&'static str> {
    let expected_mods = Modifiers::CONTROL | Modifiers::ALT;
    if shortcut.mods != expected_mods {
        return None;
    }
    match shortcut.key {
        Code::Space => Some("toggle"),
        Code::ArrowLeft => Some("prev"),
        Code::ArrowRight => Some("next"),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_ctrl_alt_shortcuts_without_hijacking_raw_media_keys() {
        let mods = Some(Modifiers::CONTROL | Modifiers::ALT);
        assert_eq!(
            action_for_shortcut(&Shortcut::new(mods, Code::Space)),
            Some("toggle")
        );
        assert_eq!(
            action_for_shortcut(&Shortcut::new(mods, Code::ArrowLeft)),
            Some("prev")
        );
        assert_eq!(
            action_for_shortcut(&Shortcut::new(mods, Code::ArrowRight)),
            Some("next")
        );
        assert_eq!(
            action_for_shortcut(&Shortcut::new(None, Code::MediaPlayPause)),
            None
        );
        assert_eq!(
            action_for_shortcut(&Shortcut::new(None, Code::Space)),
            None
        );
    }

    #[test]
    fn status_tracks_conflicts_only_when_enabled() {
        let disabled = GlobalShortcutsStatus::disabled();
        assert!(!disabled.enabled);
        assert!(!disabled.has_conflicts);
        assert_eq!(disabled.entries.len(), 3);
        assert!(disabled.entries.iter().all(|e| !e.registered));

        let with_conflict = GlobalShortcutsStatus::from_entries(
            true,
            vec![
                ShortcutEntryStatus {
                    action: "toggle".into(),
                    label: "播放 / 暂停".into(),
                    accelerator: "Ctrl+Alt+Space".into(),
                    registered: false,
                    error: Some("hotkey already in use".into()),
                },
                ShortcutEntryStatus {
                    action: "prev".into(),
                    label: "上一首".into(),
                    accelerator: "Ctrl+Alt+Left".into(),
                    registered: true,
                    error: None,
                },
            ],
        );
        assert!(with_conflict.enabled);
        assert!(with_conflict.has_conflicts);

        let state = GlobalShortcutsState::default();
        state.update(with_conflict.clone());
        assert_eq!(state.snapshot(), with_conflict);
    }

    #[test]
    fn shortcut_labels_and_errors_adapt_to_macos_and_windows() {
        let mac_specs = default_shortcut_specs_for_platform(true);
        assert_eq!(mac_specs[0].accelerator, "Control+Option+Space");
        assert_eq!(mac_specs[1].accelerator, "Control+Option+Left");
        assert_eq!(mac_specs[2].accelerator, "Control+Option+Right");

        let win_specs = default_shortcut_specs_for_platform(false);
        assert_eq!(win_specs[0].accelerator, "Ctrl+Alt+Space");
        assert_eq!(win_specs[1].accelerator, "Ctrl+Alt+Left");
        assert_eq!(win_specs[2].accelerator, "Ctrl+Alt+Right");

        let mac_err = format_shortcut_registration_error("already registered", true);
        assert!(mac_err.contains("already registered"));
        assert!(mac_err.contains("辅助功能"));
        assert_eq!(
            format_shortcut_registration_error("hotkey in use", false),
            "hotkey in use"
        );
    }
}
