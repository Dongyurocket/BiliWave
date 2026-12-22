//! System tray icon, Chinese context menu, close-to-tray persistence, and graceful shutdown.

use std::fs;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;

use biliwave_core::{write_file_atomic, LibraryDocument};
use serde_json::{Map, Value};
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, CloseRequestApi, Emitter, Manager, Runtime, Window, Wry};

use crate::bridge::EmbeddedServerState;

pub const MAIN_WINDOW_LABEL: &str = "main";
pub const TRAY_ID: &str = "biliwave-tray";

pub const MENU_NOW_PLAYING: &str = "tray_now_playing";
pub const MENU_TOGGLE_WINDOW: &str = "tray_toggle_window";
pub const MENU_PLAY_PAUSE: &str = "tray_play_pause";
pub const MENU_PREV_TRACK: &str = "tray_prev_track";
pub const MENU_NEXT_TRACK: &str = "tray_next_track";
pub const MENU_QUIT: &str = "tray_quit";

/// Event emitted to the WebView frontend when tray or global shortcuts fire.
pub const EVENT_MEDIA_ACTION: &str = "biliwave://media-action";

/// Event emitted once the first time the main window hides into the system tray.
pub const EVENT_TRAY_MINIMIZED_FIRST_TIME: &str = "biliwave://tray-minimized-first-time";

/// Desktop shell preferences persisted under `library.json` `settings`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DesktopPrefs {
    pub close_to_tray: bool,
    pub tray_hint_shown: bool,
    pub global_shortcuts_enabled: bool,
}

impl Default for DesktopPrefs {
    fn default() -> Self {
        Self {
            close_to_tray: true,
            tray_hint_shown: false,
            global_shortcuts_enabled: true,
        }
    }
}

/// Reads persisted desktop preferences from `library.json`, falling back to safe defaults
/// whenever the file is absent, unreadable, corrupted, or missing specific fields.
pub fn load_desktop_prefs(library_file: &Path) -> DesktopPrefs {
    let Ok(raw) = fs::read_to_string(library_file) else {
        return DesktopPrefs::default();
    };
    let Ok(doc) = serde_json::from_str::<Value>(&raw) else {
        return DesktopPrefs::default();
    };
    let Some(settings) = doc.get("settings").and_then(Value::as_object) else {
        return DesktopPrefs::default();
    };

    DesktopPrefs {
        close_to_tray: settings
            .get("closeToTray")
            .and_then(Value::as_bool)
            .unwrap_or(true),
        tray_hint_shown: settings
            .get("trayHintShown")
            .and_then(Value::as_bool)
            .unwrap_or(false),
        global_shortcuts_enabled: settings
            .get("globalShortcutsEnabled")
            .and_then(Value::as_bool)
            .unwrap_or(true),
    }
}

/// Convenience reader for `settings.closeToTray` (defaults to `true` when missing).
pub fn load_close_to_tray_from_library(library_file: &Path) -> bool {
    load_desktop_prefs(library_file).close_to_tray
}

/// Atomically updates `settings.closeToTray` inside `library.json` while preserving all
/// existing tracks, playlists, and settings fields.
pub fn persist_close_to_tray_to_library(library_file: &Path, enabled: bool) -> Result<(), String> {
    let mut doc: Value = match fs::read_to_string(library_file) {
        Ok(raw) => serde_json::from_str::<Value>(&raw).unwrap_or_else(|_| {
            serde_json::to_value(LibraryDocument::default()).unwrap_or_else(|_| Value::Object(Map::new()))
        }),
        Err(_) => serde_json::to_value(LibraryDocument::default())
            .unwrap_or_else(|_| Value::Object(Map::new())),
    };

    if !doc.is_object() {
        doc = serde_json::to_value(LibraryDocument::default())
            .unwrap_or_else(|_| Value::Object(Map::new()));
    }

    let root = doc.as_object_mut().ok_or_else(|| "invalid library document".to_string())?;
    let settings = root
        .entry("settings".to_string())
        .or_insert_with(|| Value::Object(Map::new()));
    if !settings.is_object() {
        *settings = Value::Object(Map::new());
    }
    if let Some(settings_map) = settings.as_object_mut() {
        settings_map.insert("closeToTray".to_string(), Value::Bool(enabled));
    }

    let serialized = serde_json::to_string_pretty(&doc).map_err(|err| err.to_string())?;
    write_file_atomic(library_file, serialized.as_bytes()).map_err(|err| err.to_string())
}

/// Runtime state governing close-to-tray behavior and first-time tray hint (ADR-004 D3).
pub struct TrayBehaviorState {
    close_to_tray: AtomicBool,
    tray_hint_shown: AtomicBool,
    quitting: AtomicBool,
}

impl TrayBehaviorState {
    pub fn new(close_to_tray: bool) -> Self {
        Self {
            close_to_tray: AtomicBool::new(close_to_tray),
            tray_hint_shown: AtomicBool::new(false),
            quitting: AtomicBool::new(false),
        }
    }

    pub fn apply_prefs(&self, prefs: &DesktopPrefs) {
        self.close_to_tray
            .store(prefs.close_to_tray, Ordering::Release);
        self.tray_hint_shown
            .store(prefs.tray_hint_shown, Ordering::Release);
    }

    pub fn close_to_tray(&self) -> bool {
        self.close_to_tray.load(Ordering::Acquire)
    }

    pub fn set_close_to_tray(&self, enabled: bool) {
        self.close_to_tray.store(enabled, Ordering::Release);
    }

    pub fn tray_hint_shown(&self) -> bool {
        self.tray_hint_shown.load(Ordering::Acquire)
    }

    pub fn set_tray_hint_shown(&self, shown: bool) {
        self.tray_hint_shown.store(shown, Ordering::Release);
    }

    /// Atomically transitions `tray_hint_shown` from `false` to `true`, returning `true`
    /// only on the first call so the tray minimization hint fires at most once.
    pub fn mark_tray_hint_shown_if_needed(&self) -> bool {
        self.tray_hint_shown
            .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
            .is_ok()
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

/// Live handles to dynamic tray menu items so playback state changes update them in place.
struct TrayMenuHandles {
    now_playing_item: MenuItem<Wry>,
    play_pause_item: MenuItem<Wry>,
}

/// Tauri managed holder for dynamic tray menu item handles.
#[derive(Default)]
pub struct TrayMenuState {
    handles: Mutex<Option<TrayMenuHandles>>,
}

impl TrayMenuState {
    fn set_handles(&self, handles: TrayMenuHandles) {
        if let Ok(mut guard) = self.handles.lock() {
            *guard = Some(handles);
        }
    }

    fn update_labels(&self, now_playing_text: &str, play_pause_text: &str) {
        if let Ok(guard) = self.handles.lock() {
            if let Some(handles) = guard.as_ref() {
                let _ = handles.now_playing_item.set_text(now_playing_text);
                let _ = handles.play_pause_item.set_text(play_pause_text);
            }
        }
    }
}

fn truncate_chars(text: &str, max_chars: usize) -> String {
    let trimmed = text.trim();
    if trimmed.chars().count() <= max_chars {
        return trimmed.to_string();
    }
    let keep = max_chars.saturating_sub(1);
    let mut out: String = trimmed.chars().take(keep).collect();
    out.push('…');
    out
}

/// Formats the system tray tooltip text (kept well under Windows' 127-char limit).
pub fn format_tray_tooltip(title: &str, artist: &str, is_playing: bool) -> String {
    let clean_title = title.trim();
    if clean_title.is_empty() {
        return "BiliWave".to_string();
    }
    let short_title = truncate_chars(clean_title, 36);
    let clean_artist = artist.trim();
    let status_prefix = if is_playing { "" } else { "（已暂停）" };
    if clean_artist.is_empty() {
        format!("BiliWave · {short_title}{status_prefix}")
    } else {
        let short_artist = truncate_chars(clean_artist, 22);
        format!("BiliWave · {short_title} - {short_artist}{status_prefix}")
    }
}

/// Formats the disabled header menu item showing the active track and playback state.
pub fn format_now_playing_label(title: &str, artist: &str, is_playing: bool) -> String {
    let clean_title = title.trim();
    if clean_title.is_empty() {
        return "尚未播放音乐".to_string();
    }
    let prefix = if is_playing { "正在播放：" } else { "已暂停：" };
    let short_title = truncate_chars(clean_title, 28);
    let clean_artist = artist.trim();
    if clean_artist.is_empty() {
        format!("{prefix}{short_title}")
    } else {
        let short_artist = truncate_chars(clean_artist, 18);
        format!("{prefix}{short_title} - {short_artist}")
    }
}

/// Formats the dynamic play/pause menu item label.
pub fn format_play_pause_label(is_playing: bool) -> &'static str {
    if is_playing {
        "暂停"
    } else {
        "播放"
    }
}

/// Updates tray tooltip, disabled track header menu item, and play/pause label dynamically.
pub fn update_tray_playback(app: &AppHandle<Wry>, title: &str, artist: &str, is_playing: bool) {
    let tooltip = format_tray_tooltip(title, artist, is_playing);
    let now_playing = format_now_playing_label(title, artist, is_playing);
    let play_pause = format_play_pause_label(is_playing);

    if let Some(menu_state) = app.try_state::<TrayMenuState>() {
        menu_state.update_labels(&now_playing, play_pause);
    }
    if let Some(tray) = app.tray_by_id(TRAY_ID) {
        let _ = tray.set_tooltip(Some(tooltip));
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

/// Initializes the system tray icon and dynamic Chinese context menu.
pub fn setup_tray(app: &AppHandle<Wry>) -> tauri::Result<()> {
    let now_playing_item =
        MenuItem::with_id(app, MENU_NOW_PLAYING, "尚未播放音乐", false, None::<&str>)?;
    let sep_top = PredefinedMenuItem::separator(app)?;
    let toggle_item =
        MenuItem::with_id(app, MENU_TOGGLE_WINDOW, "显示/隐藏主界面", true, None::<&str>)?;
    let play_pause_item =
        MenuItem::with_id(app, MENU_PLAY_PAUSE, "播放", true, None::<&str>)?;
    let prev_item = MenuItem::with_id(app, MENU_PREV_TRACK, "上一首", true, None::<&str>)?;
    let next_item = MenuItem::with_id(app, MENU_NEXT_TRACK, "下一首", true, None::<&str>)?;
    let separator = PredefinedMenuItem::separator(app)?;
    let quit_item = MenuItem::with_id(app, MENU_QUIT, "退出 BiliWave", true, None::<&str>)?;

    let menu = Menu::with_items(
        app,
        &[
            &now_playing_item,
            &sep_top,
            &toggle_item,
            &play_pause_item,
            &prev_item,
            &next_item,
            &separator,
            &quit_item,
        ],
    )?;

    if let Some(menu_state) = app.try_state::<TrayMenuState>() {
        menu_state.set_handles(TrayMenuHandles {
            now_playing_item,
            play_pause_item,
        });
    }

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

    let app = window.app_handle();
    let (should_hide, first_time_hide) = app
        .try_state::<TrayBehaviorState>()
        .map_or((true, false), |state| {
            let hide = state.should_hide_on_close();
            let first = if hide {
                state.mark_tray_hint_shown_if_needed()
            } else {
                false
            };
            (hide, first)
        });

    if should_hide {
        api.prevent_close();
        let _ = window.hide();
        if first_time_hide {
            let _ = app.emit(
                EVENT_TRAY_MINIMIZED_FIRST_TIME,
                "BiliWave 已最小化到系统托盘继续后台播放，点击右下角托盘图标可恢复主界面。",
            );
            if let Some(tray) = app.tray_by_id(TRAY_ID) {
                let _ = tray.set_tooltip(Some("BiliWave · 已最小化到托盘继续后台播放"));
            }
        }
    } else {
        api.prevent_close();
        shutdown_and_exit(app);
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
    use std::path::PathBuf;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_temp_dir(name: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!(
            "biliwave_tray_test_{}_{}_{}",
            name,
            std::process::id(),
            nanos
        ));
        fs::create_dir_all(&dir).expect("create temp dir");
        dir
    }

    #[test]
    fn defaults_to_close_to_tray_enabled() {
        let state = TrayBehaviorState::default();
        assert!(state.close_to_tray());
        assert!(!state.tray_hint_shown());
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

    #[test]
    fn tray_hint_fires_only_once() {
        let state = TrayBehaviorState::default();
        assert!(state.mark_tray_hint_shown_if_needed());
        assert!(state.tray_hint_shown());
        assert!(!state.mark_tray_hint_shown_if_needed());

        let pre_shown = TrayBehaviorState::default();
        pre_shown.apply_prefs(&DesktopPrefs {
            close_to_tray: false,
            tray_hint_shown: true,
            global_shortcuts_enabled: false,
        });
        assert!(!pre_shown.close_to_tray());
        assert!(pre_shown.tray_hint_shown());
        assert!(!pre_shown.mark_tray_hint_shown_if_needed());
    }

    #[test]
    fn load_desktop_prefs_falls_back_when_file_missing_or_corrupt() {
        let dir = unique_temp_dir("fallback");
        let missing = dir.join("library.json");
        assert_eq!(load_desktop_prefs(&missing), DesktopPrefs::default());
        assert!(load_close_to_tray_from_library(&missing));

        fs::write(&missing, "{not valid json").expect("write corrupt file");
        assert_eq!(load_desktop_prefs(&missing), DesktopPrefs::default());

        fs::write(&missing, r#"{"version":1,"settings":{"volume":0.7}}"#).expect("write partial");
        assert!(load_close_to_tray_from_library(&missing));
        assert!(!load_desktop_prefs(&missing).tray_hint_shown);
        assert!(load_desktop_prefs(&missing).global_shortcuts_enabled);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn persist_and_reload_close_to_tray_preserves_existing_library_fields() {
        let dir = unique_temp_dir("persist");
        let lib_file = dir.join("library.json");
        fs::write(
            &lib_file,
            r#"{
              "version": 1,
              "tracks": [{"id": "trk_1", "title": "Song"}],
              "playlists": [],
              "settings": {
                "volume": 0.65,
                "trayHintShown": true,
                "globalShortcutsEnabled": false
              }
            }"#,
        )
        .expect("seed library.json");

        persist_close_to_tray_to_library(&lib_file, false).expect("persist false");
        let prefs = load_desktop_prefs(&lib_file);
        assert!(!prefs.close_to_tray);
        assert!(prefs.tray_hint_shown);
        assert!(!prefs.global_shortcuts_enabled);

        // Verify unrelated fields stayed intact.
        let reloaded: Value =
            serde_json::from_str(&fs::read_to_string(&lib_file).unwrap()).unwrap();
        assert_eq!(reloaded["tracks"][0]["id"], "trk_1");
        assert_eq!(reloaded["settings"]["volume"], 0.65);

        persist_close_to_tray_to_library(&lib_file, true).expect("persist true");
        assert!(load_close_to_tray_from_library(&lib_file));

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn tray_labels_format_cleanly_for_idle_playing_paused_and_long_cjk() {
        assert_eq!(format_tray_tooltip("", "", false), "BiliWave");
        assert_eq!(format_now_playing_label("", "", false), "尚未播放音乐");
        assert_eq!(format_play_pause_label(true), "暂停");
        assert_eq!(format_play_pause_label(false), "播放");

        assert_eq!(
            format_tray_tooltip("夜曲", "周杰伦", true),
            "BiliWave · 夜曲 - 周杰伦"
        );
        assert_eq!(
            format_tray_tooltip("夜曲", "周杰伦", false),
            "BiliWave · 夜曲 - 周杰伦（已暂停）"
        );
        assert_eq!(
            format_now_playing_label("夜曲", "周杰伦", true),
            "正在播放：夜曲 - 周杰伦"
        );
        assert_eq!(
            format_now_playing_label("夜曲", "", false),
            "已暂停：夜曲"
        );

        let long_title =
            "这是一首非常非常非常非常非常非常非常非常非常非常非常非常非常非常非常长的中文测试曲目标题";
        let tooltip = format_tray_tooltip(
            long_title,
            "超长艺术家名称测试测试测试测试测试测试测试测试测试",
            true,
        );
        assert!(tooltip.chars().count() < 100);
        assert!(tooltip.contains('…'));
    }
}
