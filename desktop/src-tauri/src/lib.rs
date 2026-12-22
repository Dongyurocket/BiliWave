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

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use biliwave_core::update::{
    download_and_verify_update, validate_release_download_url, UpdateCheckResult, UpdateClient,
    UpdateTarget,
};
use biliwave_core::{detect_runtime_mode, AppPaths, PlatformDirs, RuntimeMode};
use biliwave_server::{ServerConfig, SessionToken};
use serde::Serialize;
use tauri::window::Color;
use tauri::{
    AppHandle, Emitter, Manager, RunEvent, State, Theme, WebviewUrl, WebviewWindow,
    WebviewWindowBuilder, WindowEvent, Wry,
};

use crate::bridge::{EmbeddedServerState, ServerBridgeConfig, ServerBridgeState};
use crate::dpapi::DpapiCredentialStore;
use crate::shortcuts::{GlobalShortcutsState, GlobalShortcutsStatus};
use crate::tray::{
    load_desktop_prefs, TrayBehaviorState, TrayMenuState, MAIN_WINDOW_LABEL,
};

/// Event emitted to the WebView while downloading a release update package.
pub const EVENT_UPDATE_DOWNLOAD_PROGRESS: &str = "update-download-progress";

const UPDATE_DIR_NAME: &str = "BiliWave-Update";

/// Managed holder for the active desktop `RuntimeMode` (`Portable` vs `Installed`).
pub struct DesktopRuntimeState {
    mode: Mutex<RuntimeMode>,
}

impl DesktopRuntimeState {
    pub fn new(mode: RuntimeMode) -> Self {
        Self {
            mode: Mutex::new(mode),
        }
    }

    pub fn mode(&self) -> RuntimeMode {
        self.mode
            .lock()
            .map(|guard| *guard)
            .unwrap_or(RuntimeMode::Installed)
    }

    pub fn set_mode(&self, mode: RuntimeMode) {
        if let Ok(mut guard) = self.mode.lock() {
            *guard = mode;
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct UpdateDownloadProgressPayload {
    downloaded_bytes: u64,
    total_bytes: Option<u64>,
}

/// Maps desktop `RuntimeMode` to the matching `biliwave-core` update asset target.
pub fn update_target_for_runtime_mode(mode: RuntimeMode) -> UpdateTarget {
    match mode {
        RuntimeMode::Portable => UpdateTarget::WindowsPortable,
        RuntimeMode::Installed => UpdateTarget::WindowsInstalled,
    }
}

/// Validates and sanitizes an update asset filename against traversal, separators,
/// shell metacharacters, and runtime-mode extension mismatch.
pub fn sanitize_update_asset_name(raw_name: &str, is_portable: bool) -> Result<String, String> {
    let trimmed = raw_name.trim();
    if trimmed.is_empty() || trimmed.len() > 160 {
        return Err("更新包文件名无效".to_string());
    }
    if trimmed.contains("..")
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains('\0')
        || trimmed.chars().any(|ch| ch.is_control())
    {
        return Err("更新包文件名包含非法路径字符".to_string());
    }
    if !trimmed
        .chars()
        .all(|ch| ch.is_ascii_alphanumeric() || matches!(ch, '.' | '_' | '-'))
    {
        return Err("更新包文件名包含不允许的字符".to_string());
    }
    let file_name = Path::new(trimmed)
        .file_name()
        .and_then(|name| name.to_str())
        .ok_or_else(|| "无法解析更新包文件名".to_string())?;
    if file_name != trimmed {
        return Err("更新包文件名不能包含目录前缀".to_string());
    }
    let lower = trimmed.to_ascii_lowercase();
    let expected_ext = if is_portable { ".zip" } else { ".exe" };
    if !lower.ends_with(expected_ext) {
        return Err(format!(
            "更新包扩展名与当前运行模式不匹配（需要 {expected_ext}）"
        ));
    }
    Ok(trimmed.to_string())
}

fn resolve_update_download_dir(app: Option<&AppHandle<Wry>>, is_portable: bool) -> PathBuf {
    if is_portable {
        if let Some(downloads) = app.and_then(|handle| handle.path().download_dir().ok()) {
            return downloads.join(UPDATE_DIR_NAME);
        }
    }
    std::env::temp_dir().join(UPDATE_DIR_NAME)
}

fn allowed_update_dirs(app: Option<&AppHandle<Wry>>, is_portable: bool) -> Vec<PathBuf> {
    let mut dirs = Vec::new();
    let primary = resolve_update_download_dir(app, is_portable);
    dirs.push(primary.clone());
    let temp_dir = std::env::temp_dir().join(UPDATE_DIR_NAME);
    if temp_dir != primary {
        dirs.push(temp_dir);
    }
    dirs
}

/// Strips the Windows `\\?\` extended-length prefix produced by `fs::canonicalize`
/// so native launchers like `explorer.exe /select,` accept the path cleanly.
pub fn strip_windows_verbatim_prefix(path: &Path) -> PathBuf {
    #[cfg(windows)]
    {
        if let Some(raw) = path.to_str() {
            if let Some(stripped) = raw.strip_prefix(r"\\?\") {
                return PathBuf::from(stripped);
            }
        }
    }
    path.to_path_buf()
}

/// Validates that `downloaded_path` is an existing regular file strictly inside one of our
/// managed update download directories and carries the expected extension for the mode.
pub fn validate_managed_update_path(
    downloaded_path: &Path,
    allowed_dirs: &[PathBuf],
    is_portable: bool,
) -> Result<PathBuf, String> {
    if !downloaded_path.is_file() {
        return Err("更新安装包不存在或已被删除，请重新下载".to_string());
    }
    let file_name = downloaded_path
        .file_name()
        .and_then(|name| name.to_str())
        .ok_or_else(|| "无法识别更新包文件名".to_string())?;
    let _ = sanitize_update_asset_name(file_name, is_portable)?;

    let canon_file = fs::canonicalize(downloaded_path)
        .map_err(|err| format!("校验更新包路径失败：{err}"))?;
    let Some(file_parent) = canon_file.parent() else {
        return Err("更新包路径缺少父目录".to_string());
    };

    let within_allowed = allowed_dirs.iter().any(|dir| {
        fs::canonicalize(dir)
            .map(|canon_dir| file_parent == canon_dir.as_path())
            .unwrap_or(false)
    });
    if !within_allowed {
        return Err("已拒绝启动不在受管更新目录内的文件".to_string());
    }

    Ok(strip_windows_verbatim_prefix(&canon_file))
}

#[tauri::command]
fn get_runtime_mode(runtime_state: State<'_, DesktopRuntimeState>) -> String {
    runtime_state.mode().as_str().to_string()
}

#[tauri::command]
async fn check_app_update(
    runtime_state: State<'_, DesktopRuntimeState>,
) -> Result<UpdateCheckResult, String> {
    let target = update_target_for_runtime_mode(runtime_state.mode());
    let client = UpdateClient::new().map_err(|err| err.to_string())?;
    client
        .check_latest_release(env!("CARGO_PKG_VERSION"), target)
        .await
        .map_err(|err| err.to_string())
}

#[tauri::command]
async fn download_app_update(
    app: AppHandle<Wry>,
    runtime_state: State<'_, DesktopRuntimeState>,
    download_url: String,
    asset_name: String,
    expected_sha256: Option<String>,
) -> Result<String, String> {
    validate_release_download_url(&download_url).map_err(|err| err.to_string())?;
    let is_portable = runtime_state.mode() == RuntimeMode::Portable;
    let safe_name = sanitize_update_asset_name(&asset_name, is_portable)?;
    let target_dir = resolve_update_download_dir(Some(&app), is_portable);
    let dest_path = target_dir.join(&safe_name);

    let mut last_emit_at = Instant::now() - Duration::from_secs(1);
    let mut last_emit_bytes: u64 = 0;
    let mut final_downloaded: u64 = 0;
    let mut final_total: Option<u64> = None;

    download_and_verify_update(
        &download_url,
        &dest_path,
        expected_sha256.as_deref(),
        |downloaded_bytes, total_bytes| {
            final_downloaded = downloaded_bytes;
            final_total = total_bytes;
            let reached_end = total_bytes.is_some_and(|total| downloaded_bytes >= total);
            let should_emit = downloaded_bytes == 0
                || reached_end
                || downloaded_bytes.saturating_sub(last_emit_bytes) >= 64 * 1024
                || last_emit_at.elapsed() >= Duration::from_millis(80);
            if should_emit {
                last_emit_at = Instant::now();
                last_emit_bytes = downloaded_bytes;
                let _ = app.emit(
                    EVENT_UPDATE_DOWNLOAD_PROGRESS,
                    UpdateDownloadProgressPayload {
                        downloaded_bytes,
                        total_bytes,
                    },
                );
            }
        },
    )
    .await
    .map_err(|err| err.to_string())?;

    let _ = app.emit(
        EVENT_UPDATE_DOWNLOAD_PROGRESS,
        UpdateDownloadProgressPayload {
            downloaded_bytes: final_downloaded,
            total_bytes: final_total.or(Some(final_downloaded)),
        },
    );

    Ok(strip_windows_verbatim_prefix(&dest_path)
        .to_string_lossy()
        .to_string())
}

#[tauri::command]
fn launch_windows_update(
    app: AppHandle<Wry>,
    runtime_state: State<'_, DesktopRuntimeState>,
    downloaded_path: String,
    is_portable: bool,
) -> Result<(), String> {
    let actual_portable = runtime_state.mode() == RuntimeMode::Portable;
    if is_portable != actual_portable {
        return Err("更新包类型与当前运行模式不匹配".to_string());
    }

    let allowed_dirs = allowed_update_dirs(Some(&app), actual_portable);
    let verified_path =
        validate_managed_update_path(Path::new(&downloaded_path), &allowed_dirs, actual_portable)?;

    if actual_portable {
        #[cfg(target_os = "windows")]
        {
            Command::new("explorer.exe")
                .arg(format!("/select,{}", verified_path.display()))
                .spawn()
                .map_err(|err| format!("打开资源管理器失败：{err}"))?;
        }
        #[cfg(not(target_os = "windows"))]
        {
            let _ = verified_path;
            return Err("仅支持在 Windows 平台执行桌面更新".to_string());
        }
        Ok(())
    } else {
        #[cfg(target_os = "windows")]
        {
            Command::new(&verified_path)
                .spawn()
                .map_err(|err| format!("启动安装程序失败：{err}"))?;
            let app_for_exit = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(180));
                tray::shutdown_and_exit(&app_for_exit);
            });
            Ok(())
        }
        #[cfg(not(target_os = "windows"))]
        {
            let _ = verified_path;
            Err("仅支持在 Windows 平台启动安装程序".to_string())
        }
    }
}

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
    app.state::<DesktopRuntimeState>().set_mode(app_paths.mode);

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
        .manage(DesktopRuntimeState::new(detect_runtime_mode(
            &resolve_executable_dir(),
        )))
        .manage(ServerBridgeState::placeholder())
        .manage(EmbeddedServerState::new())
        .invoke_handler(tauri::generate_handler![
            get_bridge_config,
            get_close_to_tray,
            set_close_to_tray,
            update_tray_playback,
            get_global_shortcuts_status,
            set_global_shortcuts_enabled,
            get_runtime_mode,
            check_app_update,
            download_app_update,
            launch_windows_update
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
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_test_dir(tag: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!(
            "biliwave_desktop_update_test_{}_{}_{}",
            tag,
            std::process::id(),
            nanos
        ));
        fs::create_dir_all(&dir).expect("create test temp dir");
        dir
    }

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

    #[test]
    fn update_target_maps_installed_and_portable_runtime_modes() {
        assert_eq!(
            update_target_for_runtime_mode(RuntimeMode::Installed),
            UpdateTarget::WindowsInstalled
        );
        assert_eq!(
            update_target_for_runtime_mode(RuntimeMode::Portable),
            UpdateTarget::WindowsPortable
        );
    }

    #[test]
    fn sanitize_update_asset_name_enforces_safe_names_and_mode_extensions() {
        assert_eq!(
            sanitize_update_asset_name("BiliWave_2.2.0_x64-setup.exe", false).unwrap(),
            "BiliWave_2.2.0_x64-setup.exe"
        );
        assert_eq!(
            sanitize_update_asset_name("BiliWave_2.2.0_x64-portable.zip", true).unwrap(),
            "BiliWave_2.2.0_x64-portable.zip"
        );

        // Extension mismatch must fail
        assert!(sanitize_update_asset_name("BiliWave_2.2.0_x64-portable.zip", false).is_err());
        assert!(sanitize_update_asset_name("BiliWave_2.2.0_x64-setup.exe", true).is_err());

        // Path traversal, directory separators, and shell metacharacters must fail
        assert!(sanitize_update_asset_name("../evil.exe", false).is_err());
        assert!(sanitize_update_asset_name("sub\\evil.exe", false).is_err());
        assert!(sanitize_update_asset_name("sub/evil.zip", true).is_err());
        assert!(sanitize_update_asset_name("evil&calc.exe", false).is_err());
        assert!(sanitize_update_asset_name("   ", false).is_err());
    }

    #[test]
    fn validate_managed_update_path_enforces_directory_boundary_and_extension() {
        let root = unique_test_dir("boundary");
        let managed_dir = root.join(UPDATE_DIR_NAME);
        let outside_dir = root.join("outside");
        fs::create_dir_all(&managed_dir).unwrap();
        fs::create_dir_all(&outside_dir).unwrap();

        let valid_exe = managed_dir.join("BiliWave_2.2.0_x64-setup.exe");
        let valid_zip = managed_dir.join("BiliWave_2.2.0_x64-portable.zip");
        let outside_exe = outside_dir.join("BiliWave_2.2.0_x64-setup.exe");
        fs::write(&valid_exe, b"fake-nsis").unwrap();
        fs::write(&valid_zip, b"fake-zip").unwrap();
        fs::write(&outside_exe, b"outside-exe").unwrap();

        let allowed = vec![managed_dir.clone()];

        let ok_exe = validate_managed_update_path(&valid_exe, &allowed, false).unwrap();
        assert_eq!(
            ok_exe.file_name().and_then(|n| n.to_str()),
            Some("BiliWave_2.2.0_x64-setup.exe")
        );
        let ok_zip = validate_managed_update_path(&valid_zip, &allowed, true).unwrap();
        assert_eq!(
            ok_zip.file_name().and_then(|n| n.to_str()),
            Some("BiliWave_2.2.0_x64-portable.zip")
        );

        // Outside directory must be rejected
        assert!(validate_managed_update_path(&outside_exe, &allowed, false).is_err());
        // Mode mismatch must be rejected
        assert!(validate_managed_update_path(&valid_zip, &allowed, false).is_err());
        assert!(validate_managed_update_path(&valid_exe, &allowed, true).is_err());
        // Missing file must be rejected
        assert!(validate_managed_update_path(&managed_dir.join("missing.exe"), &allowed, false).is_err());

        let _ = fs::remove_dir_all(&root);
    }
}
