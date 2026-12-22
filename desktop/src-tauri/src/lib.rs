//! BiliWave Windows Tauri v2 desktop shell library.
//!
//! Launches the in-process `biliwave-server` on `127.0.0.1:0` with a 32-byte
//! `SessionToken` and Windows DPAPI `CredentialStore`, injects the frozen
//! `window.__BILIWAVE_DESKTOP__` bridge into the main WebView2 window, and
//! coordinates system tray, single-instance wakeup, and graceful shutdown.

pub mod bridge;
pub mod dpapi;
pub mod shortcuts;
pub mod single_instance;
pub mod tray;

use std::path::PathBuf;
use std::sync::Arc;

use biliwave_core::{AppPaths, PlatformDirs};
use biliwave_server::{ServerConfig, SessionToken};
use tauri::{Manager, RunEvent, State, WebviewUrl, WebviewWindowBuilder, WindowEvent};

use crate::bridge::{EmbeddedServerState, ServerBridgeConfig, ServerBridgeState};
use crate::dpapi::DpapiCredentialStore;
use crate::tray::{TrayBehaviorState, MAIN_WINDOW_LABEL};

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

/// Runs the BiliWave desktop application.
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let app = tauri::Builder::default()
        // Register single-instance first so duplicate launches wake the existing window.
        .plugin(single_instance::plugin())
        .plugin(tauri_plugin_window_state::Builder::default().build())
        .plugin(tauri_plugin_opener::init())
        .plugin(shortcuts::plugin())
        .manage(TrayBehaviorState::default())
        .manage(ServerBridgeState::placeholder())
        .manage(EmbeddedServerState::new())
        .invoke_handler(tauri::generate_handler![
            get_bridge_config,
            get_close_to_tray,
            set_close_to_tray
        ])
        .setup(|app| {
            let exe_dir = resolve_executable_dir();
            let platform_dirs = resolve_platform_dirs(app);
            let app_paths = AppPaths::resolve(&exe_dir, &platform_dirs)?;
            app_paths.ensure_directories()?;

            let credential_store = Arc::new(DpapiCredentialStore::in_data_dir(&app_paths.data_dir)?);
            let session_token = SessionToken::generate()?;

            let server_config = ServerConfig::new(session_token)
                .with_auth_required(true)
                .with_app_paths(app_paths)
                .with_web_dir(exe_dir.join("web"))
                .with_credential_store(credential_store);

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
            .initialization_script(&init_script);

            if let Some(icon) = app.default_window_icon() {
                win_builder = win_builder.icon(icon.clone())?;
            }
            win_builder.build()?;

            tray::setup_tray(app.handle())?;
            shortcuts::register_default_media_shortcuts(app.handle());
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                tray::handle_window_close_requested(window, api);
            }
        })
        .build(tauri::generate_context!())
        .expect("error while building BiliWave desktop application");

    app.run(|app_handle, event| {
        if let RunEvent::Exit = event {
            if let Some(server) = app_handle.try_state::<EmbeddedServerState>() {
                server.shutdown_sync();
            }
        }
    });
}
