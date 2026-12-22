//! BiliWave Windows Tauri v2 desktop shell library.
//!
//! Launches the in-process `biliwave-server` on `127.0.0.1:0` with a 32-byte
//! `SessionToken` and Windows DPAPI `CredentialStore`, injects the frozen
//! `window.__BILIWAVE_DESKTOP__` bridge into the main WebView2 window, and
//! coordinates system tray, single-instance wakeup, dark title bar, and graceful shutdown.

pub mod bridge;
pub mod dpapi;
pub mod shortcuts;
pub mod single_instance;
pub mod tray;

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use biliwave_core::{AppPaths, PlatformDirs};
use biliwave_server::{ServerConfig, SessionToken};
use tauri::window::Color;
use tauri::{
    AppHandle, Manager, RunEvent, State, Theme, WebviewUrl, WebviewWindow, WebviewWindowBuilder,
    WindowEvent, Wry,
};

use crate::bridge::{EmbeddedServerState, ServerBridgeConfig, ServerBridgeState};
use crate::dpapi::DpapiCredentialStore;
use crate::shortcuts::{GlobalShortcutsState, GlobalShortcutsStatus};
use crate::tray::{
    load_desktop_prefs, TrayBehaviorState, TrayMenuState, MAIN_WINDOW_LABEL,
};

#[tauri::command]
fn get_bridge_config(state: State<'_, ServerBridgeState>) -> ServerBridgeConfig {
    state.snapshot()
}

#[tauri::command]
fn get_close_to_tray(state: State<'_, TrayBehaviorState>) -> bool {
    state.close_to_tray()
}

#[tauri::command]
fn set_close_to_tray(enabled: bool, state: State<'_, TrayBehaviorState>) -> bool {
    state.set_close_to_tray(enabled);
    state.close_to_tray()
}

#[tauri::command]
fn update_tray_playback(title: String, artist: String, is_playing: bool, app: AppHandle<Wry>) {
    tray::update_tray_playback(&app, &title, &artist, is_playing);
}

#[tauri::command]
fn get_global_shortcuts_status(state: State<'_, GlobalShortcutsState>) -> GlobalShortcutsStatus {
    state.snapshot()
}

#[tauri::command]
fn set_global_shortcuts_enabled(
    enabled: bool,
    app: AppHandle<Wry>,
) -> GlobalShortcutsStatus {
    shortcuts::apply_media_shortcuts(&app, enabled)
}

fn resolve_executable_dir() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|exe| exe.parent().map(PathBuf::from))
        .or_else(|| std::env::current_dir().ok())
        .unwrap_or_else(|| PathBuf::from("."))
}

fn resolve_platform_dirs<R: tauri::Runtime>(app: &tauri::App<R>) -> PlatformDirs {
    // Prefer APPDATA / LOCALAPPDATA env vars on Windows so Installed mode follows
    // standard user environment and supports isolated clean-env verification sandboxes.
    let roaming = std::env::var_os("APPDATA")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .or_else(|| app.path().data_dir().ok());
    let local = std::env::var_os("LOCALAPPDATA")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .or_else(|| app.path().local_data_dir().ok());

    PlatformDirs {
        roaming_data_dir: roaming,
        local_cache_dir: local,
    }
}

/// Formats a user-facing Chinese troubleshooting message when desktop startup fails.
pub fn format_startup_error_message(detail: &str) -> String {
    let clean = detail.trim();
    let detail_line = if clean.is_empty() {
        "未知错误"
    } else {
        clean
    };
    format!(
        "BiliWave 启动失败，未能初始化本地音频服务或主窗口。\n\n\
         错误详情：{detail_line}\n\n\
         排查建议：\n\
         1. 若使用便携版（含 portable.flag），请确认程序所在目录具备读写权限，避免放在只读目录或 Program Files；\n\
         2. 请检查防火墙或安全软件是否拦截了本机 127.0.0.1 回环端口；\n\
         3. 请确认系统已安装 Microsoft Edge WebView2 运行时。"
    )
}

#[cfg(target_os = "windows")]
fn show_startup_error_dialog(detail: &str) {
    use std::ffi::OsStr;
    use std::os::windows::ffi::OsStrExt;
    use std::ptr;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        MessageBoxW, MB_ICONERROR, MB_OK, MB_SETFOREGROUND,
    };

    let title: Vec<u16> = OsStr::new("BiliWave 启动失败")
        .encode_wide()
        .chain(Some(0))
        .collect();
    let body_text = format_startup_error_message(detail);
    let body: Vec<u16> = OsStr::new(&body_text)
        .encode_wide()
        .chain(Some(0))
        .collect();

    unsafe {
        MessageBoxW(
            ptr::null_mut(),
            body.as_ptr(),
            title.as_ptr(),
            MB_OK | MB_ICONERROR | MB_SETFOREGROUND,
        );
    }
}

#[cfg(not(target_os = "windows"))]
fn show_startup_error_dialog(detail: &str) {
    eprintln!("{}", format_startup_error_message(detail));
}

#[cfg(target_os = "windows")]
fn apply_windows_dark_title_bar(window: &WebviewWindow<Wry>) {
    use windows_sys::Win32::Graphics::Dwm::{DwmSetWindowAttribute, DWMWA_USE_IMMERSIVE_DARK_MODE};

    // Older Windows 10 builds (1809–1909) used attribute 19 before 20 became official.
    const DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1: u32 = 19;

    let Ok(hwnd) = window.hwnd() else {
        return;
    };
    let use_dark: i32 = 1;
    let hr = unsafe {
        DwmSetWindowAttribute(
            hwnd.0 as _,
            DWMWA_USE_IMMERSIVE_DARK_MODE as u32,
            &use_dark as *const i32 as *const core::ffi::c_void,
            std::mem::size_of::<i32>() as u32,
        )
    };
    if hr != 0 {
        unsafe {
            let _ = DwmSetWindowAttribute(
                hwnd.0 as _,
                DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1,
                &use_dark as *const i32 as *const core::ffi::c_void,
                std::mem::size_of::<i32>() as u32,
            );
        }
    }
}

#[cfg(not(target_os = "windows"))]
fn apply_windows_dark_title_bar(_window: &WebviewWindow<Wry>) {}

fn setup_application(app: &mut tauri::App<Wry>) -> Result<(), Box<dyn std::error::Error>> {
    let exe_dir = resolve_executable_dir();
    let platform_dirs = resolve_platform_dirs(app);
    let app_paths = AppPaths::resolve(&exe_dir, &platform_dirs)?;
    app_paths.ensure_directories()?;

    // Load persisted desktop preferences before starting the embedded server (D-01 / D-03 / D-04).
    let desktop_prefs = load_desktop_prefs(&app_paths.library_file);
    app.state::<TrayBehaviorState>().apply_prefs(&desktop_prefs);

    let credential_store = Arc::new(DpapiCredentialStore::in_data_dir(&app_paths.data_dir)?);
    let session_token = SessionToken::generate()?;

    let mut server_config = ServerConfig::new(session_token)
        .with_auth_required(true)
        .with_app_paths(app_paths)
        .with_credential_store(credential_store);

    // Only attach an external `web/` directory when it actually exists alongside the executable (D-02).
    let candidate_web_dir = exe_dir.join("web");
    if candidate_web_dir.is_dir() {
        server_config = server_config.with_web_dir(candidate_web_dir);
    }

    let server_handle =
        tauri::async_runtime::block_on(biliwave_server::start_server(server_config))?;

    let server_url = server_handle.base_url();
    let token_hex = server_handle.session_token_hex();

    app.state::<ServerBridgeState>()
        .attach_server(server_url, token_hex);
    let bridge_cfg = app.state::<ServerBridgeState>().snapshot();
    let init_script = bridge_cfg.build_init_script();

    app.state::<EmbeddedServerState>().set_handle(server_handle);

    // Create the main window programmatically after the embedded server binds
    // so `window.__BILIWAVE_DESKTOP__` is guaranteed present before `web/app.js` runs.
    let mut win_builder = WebviewWindowBuilder::new(
        app,
        MAIN_WINDOW_LABEL,
        WebviewUrl::App("index.html".into()),
    )
    .title("BiliWave")
    .inner_size(1280.0, 820.0)
    .min_inner_size(960.0, 640.0)
    .center()
    .resizable(true)
    .decorations(true)
    .theme(Some(Theme::Dark))
    .background_color(Color(8, 8, 11, 255))
    .initialization_script(&init_script);

    if let Some(icon) = app.default_window_icon() {
        win_builder = win_builder.icon(icon.clone())?;
    }
    let window = win_builder.build()?;
    apply_windows_dark_title_bar(&window);

    tray::setup_tray(app.handle())?;
    shortcuts::apply_media_shortcuts(app.handle(), desktop_prefs.global_shortcuts_enabled);
    Ok(())
}

/// Runs the BiliWave desktop application.
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let error_dialog_shown = Arc::new(AtomicBool::new(false));
    let setup_dialog_flag = Arc::clone(&error_dialog_shown);

    let app_result = tauri::Builder::default()
        // Register single-instance first so duplicate launches wake the existing window.
        .plugin(single_instance::plugin())
        .plugin(tauri_plugin_window_state::Builder::default().build())
        .plugin(tauri_plugin_opener::init())
        .plugin(shortcuts::plugin())
        .manage(TrayBehaviorState::default())
        .manage(TrayMenuState::default())
        .manage(GlobalShortcutsState::default())
        .manage(ServerBridgeState::placeholder())
        .manage(EmbeddedServerState::new())
        .invoke_handler(tauri::generate_handler![
            get_bridge_config,
            get_close_to_tray,
            set_close_to_tray,
            update_tray_playback,
            get_global_shortcuts_status,
            set_global_shortcuts_enabled
        ])
        .setup(move |app| {
            if let Err(err) = setup_application(app) {
                if !setup_dialog_flag.swap(true, Ordering::AcqRel) {
                    show_startup_error_dialog(&err.to_string());
                }
                return Err(err);
            }
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                tray::handle_window_close_requested(window, api);
            }
        })
        .build(tauri::generate_context!());

    let app = match app_result {
        Ok(app) => app,
        Err(err) => {
            if !error_dialog_shown.swap(true, Ordering::AcqRel) {
                show_startup_error_dialog(&err.to_string());
            }
            std::process::exit(1);
        }
    };

    app.run(|app_handle, event| {
        if let RunEvent::Exit = event {
            if let Some(server) = app_handle.try_state::<EmbeddedServerState>() {
                server.shutdown_sync();
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn startup_error_message_includes_detail_and_troubleshooting_hints() {
        let msg = format_startup_error_message("Permission denied (os error 5)");
        assert!(msg.contains("Permission denied (os error 5)"));
        assert!(msg.contains("portable.flag"));
        assert!(msg.contains("127.0.0.1"));
        assert!(msg.contains("WebView2"));

        let fallback = format_startup_error_message("   ");
        assert!(fallback.contains("未知错误"));
    }
}
