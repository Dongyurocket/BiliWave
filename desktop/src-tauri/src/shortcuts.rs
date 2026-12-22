//! Global background playback shortcuts (non-conflicting with WebView2 SMTC).
//!
//! Hardware media keys (`MediaPlayPause`, `MediaTrackPrevious`, `MediaTrackNext`)
//! are handled natively by WebView2 `navigator.mediaSession` + Windows SMTC so
//! registering them globally would double-fire or hijack other media apps when idle.
//! Instead, we register `Ctrl+Alt+Space`, `Ctrl+Alt+Left`, and `Ctrl+Alt+Right`
//! as safe background controls when minimized to the system tray.

use tauri::plugin::TauriPlugin;
use tauri::{AppHandle, Runtime};
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Modifiers, Shortcut, ShortcutState};

use crate::tray::emit_media_action;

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

/// Best-effort registration of non-conflicting background playback shortcuts.
///
/// Failures are intentionally non-fatal so another app claiming a hotkey never
/// prevents BiliWave from starting.
pub fn register_default_media_shortcuts<R: Runtime>(app: &AppHandle<R>) {
    let mods = Some(Modifiers::CONTROL | Modifiers::ALT);
    let shortcuts = [
        Shortcut::new(mods, Code::Space),
        Shortcut::new(mods, Code::ArrowLeft),
        Shortcut::new(mods, Code::ArrowRight),
    ];

    for shortcut in shortcuts {
        let _ = app.global_shortcut().register(shortcut);
    }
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
}
