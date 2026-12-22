//! System tray icon, Chinese context menu, close-to-tray flag, and graceful shutdown.

use std::sync::atomic::{AtomicBool, Ordering};

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, CloseRequestApi, Emitter, Manager, Runtime, Window};

use crate::bridge::EmbeddedServerState;

pub const MAIN_WINDOW_LABEL: &str = "main";
pub const TRAY_ID: &str = "biliwave-tray";

pub const MENU_TOGGLE_WINDOW: &str = "tray_toggle_window";
pub const MENU_PLAY_PAUSE: &str = "tray_play_pause";
pub const MENU_PREV_TRACK: &str = "tray_prev_track";
pub const MENU_NEXT_TRACK: &str = "tray_next_track";
pub const MENU_QUIT: &str = "tray_quit";

/// Event emitted to the WebView frontend when tray or global shortcuts fire.
pub const EVENT_MEDIA_ACTION: &str = "biliwave://media-action";

/// Runtime state governing close-to-tray behavior (ADR-004 D3).
pub struct TrayBehaviorState {
    close_to_tray: AtomicBool,
    quitting: AtomicBool,
}

impl TrayBehaviorState {
    pub fn new(close_to_tray: bool) -> Self {
        Self {
            close_to_tray: AtomicBool::new(close_to_tray),
            quitting: AtomicBool::new(false),
        }
    }

    pub fn close_to_tray(&self) -> bool {
        self.close_to_tray.load(Ordering::Acquire)
    }

    pub fn set_close_to_tray(&self, enabled: bool) {
        self.close_to_tray.store(enabled, Ordering::Release);
    }

    pub fn is_quitting(&self) -> bool {
        self.quitting.load(Ordering::Acquire)
    }

    pub fn mark_quitting(&self) {
        self.quitting.store(true, Ordering::Release);
    }

    /// Returns `true` when closing the main window should hide it to the tray
    /// instead of terminating the application.
    pub fn should_hide_on_close(&self) -> bool {
        !self.is_quitting() && self.close_to_tray()
    }
}

impl Default for TrayBehaviorState {
    fn default() -> Self {
        Self::new(true)
    }
}

/// Gracefully flushes and shuts down the embedded `biliwave-server`, then exits.
pub fn shutdown_and_exit<R: Runtime>(app: &AppHandle<R>) {
    if let Some(state) = app.try_state::<TrayBehaviorState>() {
        state.mark_quitting();
    }
    if let Some(server) = app.try_state::<EmbeddedServerState>() {
        server.shutdown_sync();
    }
    app.exit(0);
}

/// Initializes the system tray icon and Chinese context menu.
pub fn setup_tray<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<()> {
    let toggle_item =
        MenuItem::with_id(app, MENU_TOGGLE_WINDOW, "显示/隐藏主界面", true, None::<&str>)?;
    let play_pause_item =
        MenuItem::with_id(app, MENU_PLAY_PAUSE, "播放/暂停", true, None::<&str>)?;
    let prev_item = MenuItem::with_id(app, MENU_PREV_TRACK, "上一首", true, None::<&str>)?;
    let next_item = MenuItem::with_id(app, MENU_NEXT_TRACK, "下一首", true, None::<&str>)?;
    let separator = PredefinedMenuItem::separator(app)?;
    let quit_item = MenuItem::with_id(app, MENU_QUIT, "退出 BiliWave", true, None::<&str>)?;

    let menu = Menu::with_items(
        app,
        &[
            &toggle_item,
            &play_pause_item,
            &prev_item,
            &next_item,
            &separator,
            &quit_item,
        ],
    )?;

    let mut builder = TrayIconBuilder::with_id(TRAY_ID)
        .tooltip("BiliWave")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            MENU_TOGGLE_WINDOW => toggle_main_window(app),
            MENU_PLAY_PAUSE => emit_media_action(app, "toggle"),
            MENU_PREV_TRACK => emit_media_action(app, "prev"),
            MENU_NEXT_TRACK => emit_media_action(app, "next"),
            MENU_QUIT => shutdown_and_exit(app),
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                toggle_main_window(tray.app_handle());
            }
        });

    if let Some(icon) = app.default_window_icon() {
        builder = builder.icon(icon.clone());
    }

    builder.build(app)?;
    Ok(())
}

/// Intercepts window close requests to either hide to tray or flush and exit cleanly.
pub fn handle_window_close_requested<R: Runtime>(window: &Window<R>, api: &CloseRequestApi) {
    if window.label() != MAIN_WINDOW_LABEL {
        return;
    }

    let should_hide = window
        .app_handle()
        .try_state::<TrayBehaviorState>()
        .map_or(true, |state| state.should_hide_on_close());

    if should_hide {
        api.prevent_close();
        let _ = window.hide();
    } else {
        api.prevent_close();
        shutdown_and_exit(window.app_handle());
    }
}

/// Shows, unminimizes, and focuses the main window (used by single-instance wakeup & tray).
pub fn show_and_focus_main_window<R: Runtime>(app: &AppHandle<R>) {
    if let Some(window) = app.get_webview_window(MAIN_WINDOW_LABEL) {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

/// Toggles visibility of the main window from the system tray.
pub fn toggle_main_window<R: Runtime>(app: &AppHandle<R>) {
    if let Some(window) = app.get_webview_window(MAIN_WINDOW_LABEL) {
        let visible = window.is_visible().unwrap_or(false);
        let minimized = window.is_minimized().unwrap_or(false);
        if visible && !minimized {
            let _ = window.hide();
        } else {
            let _ = window.unminimize();
            let _ = window.show();
            let _ = window.set_focus();
        }
    }
}

/// Emits a normalized media action (`toggle`, `prev`, `next`) to the WebView frontend.
pub fn emit_media_action<R: Runtime>(app: &AppHandle<R>, action: &str) {
    let _ = app.emit(EVENT_MEDIA_ACTION, action);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_to_close_to_tray_enabled() {
        let state = TrayBehaviorState::default();
        assert!(state.close_to_tray());
        assert!(!state.is_quitting());
        assert!(state.should_hide_on_close());
    }

    #[test]
    fn disabling_close_to_tray_allows_direct_exit() {
        let state = TrayBehaviorState::new(true);
        state.set_close_to_tray(false);
        assert!(!state.close_to_tray());
        assert!(!state.should_hide_on_close());
    }

    #[test]
    fn mark_quitting_overrides_close_to_tray() {
        let state = TrayBehaviorState::new(true);
        assert!(state.should_hide_on_close());
        state.mark_quitting();
        assert!(state.is_quitting());
        assert!(!state.should_hide_on_close());
    }
}
