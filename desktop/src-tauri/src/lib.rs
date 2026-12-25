//! BiliWave Windows & macOS Tauri v2 desktop shell library.
//!
//! Launches the in-process `biliwave-server` on `127.0.0.1:0` with a 32-byte
//! `SessionToken` and platform `CredentialStore` (Windows DPAPI / macOS AEAD + Keychain),
//! injects the frozen `window.__BILIWAVE_DESKTOP__` bridge into the main WebView window,
//! and coordinates system tray, macOS app menu / Dock reopen, single-instance wakeup,
//! dark title bar, in-app updates, and graceful shutdown.

pub mod bridge;
pub mod credentials;
pub mod dpapi;
pub mod shortcuts;
pub mod single_instance;
pub mod tray;

use std::fs;
use std::path::{Path, PathBuf};
#[cfg(any(target_os = "windows", target_os = "macos"))]
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use biliwave_core::update::{
    download_and_verify_update_strict, sha256_file_hex, validate_release_download_url,
    UpdateCheckResult, UpdateClient, UpdateTarget,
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
use crate::credentials::DesktopCredentialStore;
use crate::shortcuts::{GlobalShortcutsState, GlobalShortcutsStatus};
use crate::tray::{
    load_desktop_prefs, TrayBehaviorState, TrayMenuState, MAIN_WINDOW_LABEL,
};

/// Event emitted to the WebView while downloading a release update package.
pub const EVENT_UPDATE_DOWNLOAD_PROGRESS: &str = "update-download-progress";

const UPDATE_SUBDIR_NAME: &str = "updates";
const PORTABLE_WEBVIEW_DIR_NAME: &str = "webview2";
const PORTABLE_WINDOW_STATE_FILE: &str = "window-state.json";

/// Managed holder for the active desktop `RuntimeMode` (`Portable` vs `Installed`)
/// and the per-user/portable managed update download directory (`CD-02`).
pub struct DesktopRuntimeState {
    mode: Mutex<RuntimeMode>,
    update_dir: Mutex<Option<PathBuf>>,
    data_dir: Mutex<Option<PathBuf>>,
    cache_dir: Mutex<Option<PathBuf>>,
}

impl DesktopRuntimeState {
    pub fn new(mode: RuntimeMode) -> Self {
        Self {
            mode: Mutex::new(mode),
            update_dir: Mutex::new(None),
            data_dir: Mutex::new(None),
            cache_dir: Mutex::new(None),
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

    pub fn set_update_dir(&self, dir: PathBuf) {
        if let Ok(mut guard) = self.update_dir.lock() {
            *guard = Some(dir);
        }
    }

    pub fn update_dir(&self) -> Option<PathBuf> {
        self.update_dir
            .lock()
            .ok()
            .and_then(|guard| guard.clone())
    }

    pub fn set_data_dirs(&self, data_dir: PathBuf, cache_dir: PathBuf) {
        if let Ok(mut guard) = self.data_dir.lock() {
            *guard = Some(data_dir);
        }
        if let Ok(mut guard) = self.cache_dir.lock() {
            *guard = Some(cache_dir);
        }
    }

    pub fn data_dir(&self) -> Option<PathBuf> {
        self.data_dir.lock().ok().and_then(|guard| guard.clone())
    }

    pub fn cache_dir(&self) -> Option<PathBuf> {
        self.cache_dir.lock().ok().and_then(|guard| guard.clone())
    }
}

/// Verified downloaded update artifact tracked authoritatively in Rust managed state (`CD-02`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DownloadedUpdateRecord {
    pub path: PathBuf,
    pub expected_sha256: String,
    pub is_portable: bool,
    pub version: String,
}

/// Authoritative Rust-side update check & download state (`CD-02` / `DEC-2`).
///
/// Prevents JS/XSS callers from supplying arbitrary `download_url`, `expected_sha256`,
/// or unverified executable paths to `download_app_update` / `launch_windows_update`.
#[derive(Default)]
pub struct UpdateSessionState {
    last_check: Mutex<Option<UpdateCheckResult>>,
    last_download: Mutex<Option<DownloadedUpdateRecord>>,
}

impl UpdateSessionState {
    pub fn record_check(&self, result: UpdateCheckResult) {
        if let Ok(mut guard) = self.last_check.lock() {
            *guard = Some(result);
        }
        // Clear any stale download record when a fresh check runs.
        if let Ok(mut guard) = self.last_download.lock() {
            *guard = None;
        }
    }

    pub fn last_check(&self) -> Option<UpdateCheckResult> {
        self.last_check.lock().ok().and_then(|guard| guard.clone())
    }

    pub fn record_download(&self, record: DownloadedUpdateRecord) {
        if let Ok(mut guard) = self.last_download.lock() {
            *guard = Some(record);
        }
    }

    pub fn last_download(&self) -> Option<DownloadedUpdateRecord> {
        self.last_download
            .lock()
            .ok()
            .and_then(|guard| guard.clone())
    }
}

/// Cross-command cancellation state for an in-flight update download (`BW-059`).
#[derive(Default)]
pub struct UpdateDownloadCancelState {
    cancelled: AtomicBool,
}

impl UpdateDownloadCancelState {
    /// Resets the flag before a fresh download attempt.
    pub fn reset(&self) {
        self.cancelled.store(false, Ordering::Release);
    }

    /// Marks the current download as cancelled (called by `cancel_app_update_download`).
    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }

    /// Resolves as soon as the cancellation flag flips.
    pub async fn wait_cancelled(&self) {
        while !self.is_cancelled() {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
    }
}

/// Returns the isolated Portable-mode WebView2 user data directory inside `data_dir` (`CD-13`).
pub fn portable_webview_data_dir(data_dir: &Path) -> PathBuf {
    data_dir.join(PORTABLE_WEBVIEW_DIR_NAME)
}

/// Returns the isolated Portable-mode window-state file path inside `data_dir` (`CD-13`).
pub fn portable_window_state_path(data_dir: &Path) -> PathBuf {
    data_dir.join(PORTABLE_WINDOW_STATE_FILE)
}

/// Returns the managed update download directory inside `app_paths.cache_dir` (`CD-02`).
///
/// - Installed mode: `%LOCALAPPDATA%\BiliWave\cache\updates` (user-scoped, NOT shared `%TEMP%`)
/// - Portable mode: `./data/cache/updates` (strictly self-contained inside portable folder)
pub fn managed_update_download_dir(cache_dir: &Path) -> PathBuf {
    cache_dir.join(UPDATE_SUBDIR_NAME)
}

/// Re-verifies the on-disk SHA-256 of a downloaded update package right before execution (`CD-02`).
pub fn verify_downloaded_file_sha256(path: &Path, expected_sha256: &str) -> Result<(), String> {
    let expected = expected_sha256.trim().to_ascii_lowercase();
    if expected.len() != 64 || !expected.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err("缺少有效的官方 SHA-256 校验和，已拒绝启动更新包".to_string());
    }
    let actual = sha256_file_hex(path).map_err(|err| format!("启动前复检更新包 SHA-256 失败：{err}"))?;
    if actual != expected {
        return Err(format!(
            "更新包启动前 SHA-256 复检失败，文件可能已被篡改（期望 {expected}，实际 {actual}）"
        ));
    }
    Ok(())
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct UpdateDownloadProgressPayload {
    downloaded_bytes: u64,
    total_bytes: Option<u64>,
}

/// Maps explicit `(os, arch, mode)` to the matching `biliwave-core` update asset target.
pub fn update_target_for_platform(os: &str, arch: &str, mode: RuntimeMode) -> UpdateTarget {
    if os == "macos" {
        if arch == "aarch64" {
            UpdateTarget::MacosArm64
        } else {
            UpdateTarget::MacosX64
        }
    } else {
        match mode {
            RuntimeMode::Portable => UpdateTarget::WindowsPortable,
            RuntimeMode::Installed => UpdateTarget::WindowsInstalled,
        }
    }
}

/// Maps desktop `RuntimeMode` on the current host platform to the matching `biliwave-core`
/// update asset target.
pub fn update_target_for_runtime_mode(mode: RuntimeMode) -> UpdateTarget {
    update_target_for_platform(std::env::consts::OS, std::env::consts::ARCH, mode)
}

/// Validates and sanitizes an update asset filename for a target platform against traversal,
/// path separators, shell metacharacters, and runtime-mode extension mismatch.
pub fn sanitize_update_asset_name_for_platform(
    raw_name: &str,
    is_portable: bool,
    is_macos: bool,
) -> Result<String, String> {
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
    let expected_ext = if is_macos {
        ".dmg"
    } else if is_portable {
        ".zip"
    } else {
        ".exe"
    };
    if !lower.ends_with(expected_ext) {
        return Err(format!(
            "更新包扩展名与当前运行模式不匹配（需要 {expected_ext}）"
        ));
    }
    Ok(trimmed.to_string())
}

/// Validates and sanitizes an update asset filename for the current host platform.
pub fn sanitize_update_asset_name(raw_name: &str, is_portable: bool) -> Result<String, String> {
    sanitize_update_asset_name_for_platform(raw_name, is_portable, cfg!(target_os = "macos"))
}

fn resolve_update_download_dir(runtime_state: &DesktopRuntimeState) -> Result<PathBuf, String> {
    if let Some(dir) = runtime_state.update_dir() {
        return Ok(dir);
    }
    if let Some(local_app_data) = std::env::var_os("LOCALAPPDATA").filter(|v| !v.is_empty()) {
        return Ok(PathBuf::from(local_app_data)
            .join("BiliWave")
            .join(UPDATE_SUBDIR_NAME));
    }
    #[cfg(target_os = "macos")]
    {
        if let Some(home) = std::env::var_os("HOME").filter(|v| !v.is_empty()) {
            return Ok(PathBuf::from(home)
                .join("Library")
                .join("Caches")
                .join("BiliWave")
                .join("cache")
                .join(UPDATE_SUBDIR_NAME));
        }
    }
    #[cfg(all(not(windows), not(target_os = "macos")))]
    {
        if let Some(home) = std::env::var_os("HOME").filter(|v| !v.is_empty()) {
            return Ok(PathBuf::from(home)
                .join(".cache")
                .join("BiliWave")
                .join(UPDATE_SUBDIR_NAME));
        }
    }
    Err("无法解析受管更新下载目录".to_string())
}

fn allowed_update_dirs(runtime_state: &DesktopRuntimeState) -> Result<Vec<PathBuf>, String> {
    Ok(vec![resolve_update_download_dir(runtime_state)?])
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
/// managed update download directories and carries the expected extension for the target platform.
pub fn validate_managed_update_path_for_platform(
    downloaded_path: &Path,
    allowed_dirs: &[PathBuf],
    is_portable: bool,
    is_macos: bool,
) -> Result<PathBuf, String> {
    if !downloaded_path.is_file() {
        return Err("更新安装包不存在或已被删除，请重新下载".to_string());
    }
    let file_name = downloaded_path
        .file_name()
        .and_then(|name| name.to_str())
        .ok_or_else(|| "无法识别更新包文件名".to_string())?;
    let _ = sanitize_update_asset_name_for_platform(file_name, is_portable, is_macos)?;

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

/// Validates that `downloaded_path` is an existing regular file strictly inside one of our
/// managed update download directories and carries the expected extension for the host platform.
pub fn validate_managed_update_path(
    downloaded_path: &Path,
    allowed_dirs: &[PathBuf],
    is_portable: bool,
) -> Result<PathBuf, String> {
    validate_managed_update_path_for_platform(
        downloaded_path,
        allowed_dirs,
        is_portable,
        cfg!(target_os = "macos"),
    )
}

#[tauri::command]
fn get_runtime_mode(runtime_state: State<'_, DesktopRuntimeState>) -> String {
    runtime_state.mode().as_str().to_string()
}

#[tauri::command]
async fn check_app_update(
    runtime_state: State<'_, DesktopRuntimeState>,
    update_session: State<'_, UpdateSessionState>,
) -> Result<UpdateCheckResult, String> {
    let target = update_target_for_runtime_mode(runtime_state.mode());
    let client = UpdateClient::new().map_err(|err| err.to_string())?;
    let result = client
        .check_latest_release(env!("CARGO_PKG_VERSION"), target)
        .await
        .map_err(|err| err.to_string())?;
    update_session.record_check(result.clone());
    Ok(result)
}

#[tauri::command]
async fn download_app_update(
    app: AppHandle<Wry>,
    runtime_state: State<'_, DesktopRuntimeState>,
    update_session: State<'_, UpdateSessionState>,
    cancel_state: State<'_, UpdateDownloadCancelState>,
    // Retained for IPC signature compatibility with web/app.js; NEVER trusted as authoritative (CD-02).
    #[allow(unused_variables)] download_url: Option<String>,
    #[allow(unused_variables)] asset_name: Option<String>,
    #[allow(unused_variables)] expected_sha256: Option<String>,
) -> Result<String, String> {
    cancel_state.reset();
    let authoritative = update_session
        .last_check()
        .ok_or_else(|| "请先检查更新后再下载安装包".to_string())?;
    if !authoritative.has_update {
        return Err("当前没有可下载的新版本".to_string());
    }
    let auth_url = authoritative
        .download_url
        .as_deref()
        .ok_or_else(|| "当前发布未包含匹配平台的安装包，请前往 GitHub Releases 页面手动下载".to_string())?;
    let auth_asset = authoritative
        .asset_name
        .as_deref()
        .ok_or_else(|| "当前发布缺少安装包文件名".to_string())?;
    // DEC-2 Fail-Closed: refuse in-app download when official SHA-256 checksum is missing.
    let auth_sha256 = authoritative
        .expected_sha256
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && authoritative.sha256_verified)
        .ok_or_else(|| {
            "缺少官方 SHA-256 校验和，已拒绝应用内自动下载，请前往 GitHub Releases 页面手动下载"
                .to_string()
        })?;

    validate_release_download_url(auth_url).map_err(|err| err.to_string())?;
    let is_portable = runtime_state.mode() == RuntimeMode::Portable;
    let safe_name = sanitize_update_asset_name(auth_asset, is_portable)?;
    let target_dir = resolve_update_download_dir(&runtime_state)?;
    let dest_path = target_dir.join(&safe_name);

    let mut last_emit_at = Instant::now() - Duration::from_secs(1);
    let mut last_emit_bytes: u64 = 0;
    let mut final_downloaded: u64 = 0;
    let mut final_total: Option<u64> = None;

    let mut on_progress = |downloaded_bytes: u64, total_bytes: Option<u64>| {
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
        };
    let actual_sha256 = tokio::select! {
        result = download_and_verify_update_strict(
            auth_url,
            &dest_path,
            auth_sha256,
            &mut on_progress,
        ) => result.map_err(|err| err.to_string())?,
        _ = cancel_state.wait_cancelled() => {
            cleanup_update_part_files(&target_dir);
            return Err("已取消更新下载".to_string());
        }
    };

    let _ = app.emit(
        EVENT_UPDATE_DOWNLOAD_PROGRESS,
        UpdateDownloadProgressPayload {
            downloaded_bytes: final_downloaded,
            total_bytes: final_total.or(Some(final_downloaded)),
        },
    );

    let clean_path = strip_windows_verbatim_prefix(&dest_path);
    update_session.record_download(DownloadedUpdateRecord {
        path: clean_path.clone(),
        expected_sha256: actual_sha256,
        is_portable,
        version: authoritative.latest_version,
    });

    Ok(clean_path.to_string_lossy().to_string())
}

#[tauri::command]
fn cancel_app_update_download(cancel_state: State<'_, UpdateDownloadCancelState>) -> bool {
    cancel_state.cancel();
    true
}

/// Removes any in-progress `.part` download temp files from a cancelled update download.
fn cleanup_update_part_files(dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        if entry.file_name().to_string_lossy().ends_with(".part") {
            let _ = fs::remove_file(entry.path());
        }
    }
}

/// Applies the outcome of the Windows installer `Command::spawn()` call (`BW-006`).
///
/// `mark_quitting` and `on_spawned` (server shutdown + `app.exit(0)`) are invoked **only**
/// when `spawn_result` is `Ok`; a failed spawn (e.g. UAC cancel) leaves `quitting == false`
/// and the embedded server responsive.
pub fn finish_windows_update_launch(
    spawn_result: Result<(), String>,
    tray_state: Option<&TrayBehaviorState>,
    on_spawned: impl FnOnce(),
) -> Result<(), String> {
    match spawn_result {
        Ok(()) => {
            if let Some(state) = tray_state {
                state.mark_quitting();
            }
            on_spawned();
            Ok(())
        }
        Err(err) => Err(err),
    }
}

#[tauri::command]
async fn launch_windows_update(
    #[cfg_attr(not(target_os = "windows"), allow(unused_variables))] app: AppHandle<Wry>,
    runtime_state: State<'_, DesktopRuntimeState>,
    update_session: State<'_, UpdateSessionState>,
    downloaded_path: String,
    is_portable: bool,
) -> Result<(), String> {
    let actual_portable = runtime_state.mode() == RuntimeMode::Portable;
    if is_portable != actual_portable {
        return Err("更新包类型与当前运行模式不匹配".to_string());
    }

    let record = update_session
        .last_download()
        .ok_or_else(|| "尚未完成受信任的更新包下载与校验，请重新下载".to_string())?;
    if record.is_portable != actual_portable {
        return Err("已缓存更新包运行模式不匹配".to_string());
    }

    let allowed_dirs = allowed_update_dirs(&runtime_state)?;
    let verified_path =
        validate_managed_update_path(Path::new(&downloaded_path), &allowed_dirs, actual_portable)?;
    let expected_path =
        validate_managed_update_path(&record.path, &allowed_dirs, actual_portable)?;
    if verified_path != expected_path {
        return Err("更新包路径与已校验的下载记录不一致，已拒绝启动".to_string());
    }

    // CD-02：在启动安装器、挂载 DMG 或定位文件前，强制对磁盘文件再次执行 SHA-256 完整性复检。
    verify_downloaded_file_sha256(&verified_path, &record.expected_sha256)?;

    #[cfg(target_os = "windows")]
    {
        if actual_portable {
            Command::new("explorer.exe")
                .arg(format!("/select,{}", verified_path.display()))
                .spawn()
                .map_err(|err| format!("打开资源管理器失败：{err}"))?;
            Ok(())
        } else {
            // BW-006：先只刷盘不关服；只有 Command::spawn() 返回 Ok 后才允许进入退出流程。
            // UAC 取消 / 安全软件拦截导致 spawn 失败时，内嵌服务与窗口必须保持可用。
            if let Some(server) = app.try_state::<EmbeddedServerState>() {
                server
                    .flush_library()
                    .map_err(|err| format!("更新前刷新曲库失败：{err}"))?;
            }
            let spawn_result = Command::new(&verified_path)
                .spawn()
                .map(|_| ())
                .map_err(|err| format!("启动安装程序失败：{err}"));
            let tray_state = app.try_state::<TrayBehaviorState>();
            finish_windows_update_launch(
                spawn_result,
                tray_state.as_deref(),
                || {
                    if let Some(server) = app.try_state::<EmbeddedServerState>() {
                        server.shutdown_sync();
                    }
                    app.exit(0);
                },
            )
        }
    }

    #[cfg(target_os = "macos")]
    {
        if actual_portable {
            Command::new("open")
                .arg("-R")
                .arg(&verified_path)
                .spawn()
                .map_err(|err| format!("在 Finder 中定位更新包失败：{err}"))?;
        } else {
            Command::new("open")
                .arg(&verified_path)
                .spawn()
                .map_err(|err| format!("挂载更新镜像失败：{err}"))?;
        }
        Ok(())
    }

    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    {
        let _ = verified_path;
        Err("当前平台暂不支持自动启动桌面更新".to_string())
    }
}

#[tauri::command]
fn get_bridge_config(state: State<'_, ServerBridgeState>) -> ServerBridgeConfig {
    state.snapshot()
}

/// Returns the set of URL path shapes a scoped `m1.` media token may be issued for (`BW-025`).
fn is_scoped_media_token_path(path: &str) -> bool {
    path == "/"
        || path == "/api/img_proxy"
        || path.starts_with("/api/stream/")
        || path.starts_with("/api/video_stream/")
        || path.starts_with("/api/cover/")
}

/// Issues a short-lived path-scoped `m1.<exp>.<hmac>` media token for the active server token.
pub fn issue_media_token_for_bridge(
    config: &ServerBridgeConfig,
    raw_path: &str,
) -> Result<String, String> {
    let path = raw_path
        .split(['?', '#'])
        .next()
        .unwrap_or("")
        .trim();
    if path.is_empty() || !is_scoped_media_token_path(path) {
        return Err("不支持的媒体令牌路径".to_string());
    }
    let token = SessionToken::parse_hex(&config.session_token).map_err(|err| err.to_string())?;
    Ok(biliwave_server::security::issue_media_token(
        &token,
        path,
        biliwave_server::security::DEFAULT_MEDIA_TOKEN_TTL_SECS,
    ))
}

#[tauri::command]
fn issue_media_token(path: String, state: State<'_, ServerBridgeState>) -> Result<String, String> {
    issue_media_token_for_bridge(&state.snapshot(), &path)
}

#[tauri::command]
fn set_window_theme(theme: String, app: AppHandle<Wry>) -> Result<(), String> {
    let target = parse_window_theme(&theme)?;
    let window = app
        .get_webview_window(MAIN_WINDOW_LABEL)
        .ok_or_else(|| "主窗口不存在".to_string())?;
    window.set_theme(target).map_err(|err| err.to_string())
}

fn parse_window_theme(raw: &str) -> Result<Option<Theme>, String> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "light" => Ok(Some(Theme::Light)),
        "dark" => Ok(Some(Theme::Dark)),
        "system" => Ok(None),
        other => Err(format!("不支持的主题：{other}")),
    }
}

#[tauri::command]
fn open_data_dir(state: State<'_, DesktopRuntimeState>) -> Result<(), String> {
    let dir = state
        .data_dir()
        .ok_or_else(|| "数据目录尚未初始化".to_string())?;
    open_directory_in_shell(&dir)
}

#[tauri::command]
fn open_cache_dir(state: State<'_, DesktopRuntimeState>) -> Result<(), String> {
    let dir = state
        .cache_dir()
        .ok_or_else(|| "缓存目录尚未初始化".to_string())?;
    open_directory_in_shell(&dir)
}

fn open_directory_in_shell(dir: &Path) -> Result<(), String> {
    if !dir.is_dir() {
        fs::create_dir_all(dir).map_err(|err| format!("创建目录失败：{err}"))?;
    }
    #[cfg(target_os = "windows")]
    {
        Command::new("explorer.exe")
            .arg(dir)
            .spawn()
            .map(|_| ())
            .map_err(|err| format!("打开目录失败：{err}"))
    }
    #[cfg(target_os = "macos")]
    {
        Command::new("open")
            .arg(dir)
            .spawn()
            .map(|_| ())
            .map_err(|err| format!("打开目录失败：{err}"))
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        Command::new("xdg-open")
            .arg(dir)
            .spawn()
            .map(|_| ())
            .map_err(|err| format!("打开目录失败：{err}"))
    }
    #[cfg(not(any(target_os = "windows", target_os = "macos", unix)))]
    {
        let _ = dir;
        Err("当前平台不支持打开目录".to_string())
    }
}

#[tauri::command]
fn export_sanitized_library(app: AppHandle<Wry>) -> Result<serde_json::Value, String> {
    let server = app
        .try_state::<EmbeddedServerState>()
        .ok_or_else(|| "内嵌服务尚未启动".to_string())?;
    let json = server.export_sanitized_library()?;
    let Some(path) = pick_save_json_path("biliwave-library-sanitized.json")? else {
        return Ok(serde_json::json!({ "cancelled": true }));
    };
    fs::write(&path, json.as_bytes()).map_err(|err| format!("写入备份文件失败：{err}"))?;
    Ok(serde_json::json!({
        "message": format!("已导出脱敏曲库 JSON：{}", path.display()),
        "path": path.to_string_lossy(),
    }))
}

#[tauri::command]
fn import_sanitized_library(app: AppHandle<Wry>, mode: String) -> Result<serde_json::Value, String> {
    let Some(path) = pick_open_json_path()? else {
        return Ok(serde_json::json!({ "cancelled": true }));
    };
    let raw = fs::read_to_string(&path).map_err(|err| format!("读取备份文件失败：{err}"))?;
    let server = app
        .try_state::<EmbeddedServerState>()
        .ok_or_else(|| "内嵌服务尚未启动".to_string())?;
    let report = server.import_sanitized_library(&raw, &mode)?;
    Ok(serde_json::json!({
        "message": format!("已恢复曲库备份：导入 {} 首曲目", report.imported_tracks),
        "report": report,
    }))
}

#[cfg(target_os = "windows")]
fn pick_save_json_path(default_name: &str) -> Result<Option<PathBuf>, String> {
    let script = format!(
        "Add-Type -AssemblyName System.Windows.Forms; $d = New-Object System.Windows.Forms.SaveFileDialog; $d.Title = '导出脱敏曲库 JSON'; $d.Filter = 'JSON 文件 (*.json)|*.json'; $d.FileName = '{default_name}'; if ($d.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) {{ [Console]::Out.Write($d.FileName) }}"
    );
    let output = Command::new("powershell")
        .args(["-NoProfile", "-STA", "-Command", &script])
        .output()
        .map_err(|err| format!("打开文件选择框失败：{err}"))?;
    let text = String::from_utf8_lossy(&output.stdout).trim().to_string();
    Ok((!text.is_empty()).then(|| PathBuf::from(text)))
}

#[cfg(target_os = "windows")]
fn pick_open_json_path() -> Result<Option<PathBuf>, String> {
    let script = "Add-Type -AssemblyName System.Windows.Forms; $d = New-Object System.Windows.Forms.OpenFileDialog; $d.Title = '选择曲库备份 JSON'; $d.Filter = 'JSON 文件 (*.json)|*.json'; if ($d.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) { [Console]::Out.Write($d.FileName) }";
    let output = Command::new("powershell")
        .args(["-NoProfile", "-STA", "-Command", script])
        .output()
        .map_err(|err| format!("打开文件选择框失败：{err}"))?;
    let text = String::from_utf8_lossy(&output.stdout).trim().to_string();
    Ok((!text.is_empty()).then(|| PathBuf::from(text)))
}

#[cfg(target_os = "macos")]
fn pick_save_json_path(default_name: &str) -> Result<Option<PathBuf>, String> {
    let script = format!(
        "set f to choose file name with prompt \"导出脱敏曲库 JSON\" default name \"{default_name}\"\nPOSIX path of f"
    );
    let output = Command::new("osascript")
        .arg("-e")
        .arg(script)
        .output()
        .map_err(|err| format!("打开文件选择框失败：{err}"))?;
    if !output.status.success() {
        return Ok(None);
    }
    let text = String::from_utf8_lossy(&output.stdout).trim().to_string();
    Ok((!text.is_empty()).then(|| PathBuf::from(text)))
}

#[cfg(target_os = "macos")]
fn pick_open_json_path() -> Result<Option<PathBuf>, String> {
    let script = "POSIX path of (choose file with prompt \"选择曲库备份 JSON\")";
    let output = Command::new("osascript")
        .arg("-e")
        .arg(script)
        .output()
        .map_err(|err| format!("打开文件选择框失败：{err}"))?;
    if !output.status.success() {
        return Ok(None);
    }
    let text = String::from_utf8_lossy(&output.stdout).trim().to_string();
    Ok((!text.is_empty()).then(|| PathBuf::from(text)))
}

#[cfg(not(any(target_os = "windows", target_os = "macos")))]
fn pick_save_json_path(_default_name: &str) -> Result<Option<PathBuf>, String> {
    Err("当前平台不支持文件选择".to_string())
}

#[cfg(not(any(target_os = "windows", target_os = "macos")))]
fn pick_open_json_path() -> Result<Option<PathBuf>, String> {
    Err("当前平台不支持文件选择".to_string())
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

/// Resolves the portable root for a macOS `.app` bundle when `portable.flag` sits next to
/// `BiliWave.app` (`.../BiliWave.app/Contents/MacOS` -> up 3 levels to `...`).
pub fn resolve_macos_bundle_portable_root(raw_dir: &Path) -> PathBuf {
    let contents_macos = Path::new("Contents").join("MacOS");
    if raw_dir.ends_with(&contents_macos) {
        if let Some(bundle_parent) = raw_dir
            .parent()
            .and_then(|contents| contents.parent())
            .and_then(|app_bundle| app_bundle.parent())
        {
            if bundle_parent.join(biliwave_core::PORTABLE_FLAG_FILE).is_file() {
                return bundle_parent.to_path_buf();
            }
        }
    }
    raw_dir.to_path_buf()
}

fn resolve_executable_dir() -> PathBuf {
    let raw_dir = std::env::current_exe()
        .ok()
        .and_then(|exe| exe.parent().map(PathBuf::from))
        .or_else(|| std::env::current_dir().ok())
        .unwrap_or_else(|| PathBuf::from("."));

    #[cfg(target_os = "macos")]
    {
        resolve_macos_bundle_portable_root(&raw_dir)
    }

    #[cfg(not(target_os = "macos"))]
    {
        raw_dir
    }
}

fn resolve_platform_dirs<R: tauri::Runtime>(app: &tauri::App<R>) -> PlatformDirs {
    // Prefer APPDATA / LOCALAPPDATA env vars on Windows so Installed mode follows
    // standard user environment and supports isolated clean-env verification sandboxes.
    let roaming = std::env::var_os("APPDATA")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .or_else(|| app.path().data_dir().ok());
    #[cfg(target_os = "macos")]
    let local = std::env::var_os("LOCALAPPDATA")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .or_else(|| app.path().cache_dir().ok())
        .or_else(|| app.path().local_data_dir().ok());
    #[cfg(not(target_os = "macos"))]
    let local = std::env::var_os("LOCALAPPDATA")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .or_else(|| app.path().local_data_dir().ok());

    PlatformDirs {
        roaming_data_dir: roaming,
        local_cache_dir: local,
    }
}

#[cfg(target_os = "macos")]
fn setup_macos_app_menu(app: &AppHandle<Wry>) -> tauri::Result<()> {
    use tauri::menu::{Menu, MenuItem, PredefinedMenuItem, Submenu};

    let quit_item = MenuItem::with_id(
        app,
        "macos_app_quit",
        "退出 BiliWave",
        true,
        Some("CmdOrCtrl+Q"),
    )?;
    let preferences_item = MenuItem::with_id(
        app,
        "macos_preferences",
        "偏好设置…",
        true,
        Some("CmdOrCtrl+,"),
    )?;
    let app_submenu = Submenu::with_items(
        app,
        "BiliWave",
        true,
        &[
            &PredefinedMenuItem::about(app, Some("关于 BiliWave"), None)?,
            &PredefinedMenuItem::separator(app)?,
            &preferences_item,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::hide(app, Some("隐藏 BiliWave"))?,
            &PredefinedMenuItem::hide_others(app, Some("隐藏其他"))?,
            &PredefinedMenuItem::show_all(app, Some("全部显示"))?,
            &PredefinedMenuItem::separator(app)?,
            &quit_item,
        ],
    )?;

    let play_pause_item = MenuItem::with_id(
        app,
        "macos_play_pause",
        "播放 / 暂停",
        true,
        None::<&str>,
    )?;
    let prev_track_item = MenuItem::with_id(app, "macos_prev_track", "上一首", true, None::<&str>)?;
    let next_track_item = MenuItem::with_id(app, "macos_next_track", "下一首", true, None::<&str>)?;
    let playback_submenu = Submenu::with_items(
        app,
        "播放",
        true,
        &[&play_pause_item, &prev_track_item, &next_track_item],
    )?;

    let edit_submenu = Submenu::with_items(
        app,
        "编辑",
        true,
        &[
            &PredefinedMenuItem::undo(app, Some("撤销"))?,
            &PredefinedMenuItem::redo(app, Some("重做"))?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::cut(app, Some("剪切"))?,
            &PredefinedMenuItem::copy(app, Some("复制"))?,
            &PredefinedMenuItem::paste(app, Some("粘贴"))?,
            &PredefinedMenuItem::select_all(app, Some("全选"))?,
        ],
    )?;

    let show_main_item = MenuItem::with_id(
        app,
        "macos_show_main",
        "显示主窗口",
        true,
        Some("CmdOrCtrl+0"),
    )?;
    let window_submenu = Submenu::with_items(
        app,
        "窗口",
        true,
        &[
            &PredefinedMenuItem::minimize(app, Some("最小化"))?,
            &PredefinedMenuItem::maximize(app, Some("缩放"))?,
            &PredefinedMenuItem::close_window(app, Some("关闭窗口"))?,
            &PredefinedMenuItem::separator(app)?,
            &show_main_item,
        ],
    )?;

    let menu = Menu::with_items(
        app,
        &[&app_submenu, &edit_submenu, &playback_submenu, &window_submenu],
    )?;
    app.set_menu(menu)?;
    app.on_menu_event(|app_handle, event| match event.id().as_ref() {
        "macos_app_quit" => tray::shutdown_and_exit(app_handle),
        "macos_show_main" => tray::show_and_focus_main_window(app_handle),
        "macos_preferences" => {
            // 菜单点击直接触发设置入口，同时发出事件供 WebView 订阅。
            if let Some(window) = app_handle.get_webview_window(MAIN_WINDOW_LABEL) {
                let _ = window.eval("document.getElementById('openSettingsBtn')?.click()");
            }
            let _ = app_handle.emit("biliwave://open-settings", ());
        }
        "macos_play_pause" => tray::emit_media_action(app_handle, "toggle"),
        "macos_prev_track" => tray::emit_media_action(app_handle, "prev"),
        "macos_next_track" => tray::emit_media_action(app_handle, "next"),
        _ => {}
    });
    Ok(())
}

/// Formats a user-facing Chinese troubleshooting message when desktop startup fails.
pub fn format_startup_error_message(detail: &str) -> String {
    format_startup_error_message_for_os(detail, cfg!(target_os = "macos"))
}

/// Platform-specific startup failure copy: macOS does not mention Windows-only WebView2.
pub fn format_startup_error_message_for_os(detail: &str, is_macos: bool) -> String {
    let clean = detail.trim();
    let detail_line = if clean.is_empty() {
        "未知错误"
    } else {
        clean
    };
    if is_macos {
        format!(
            "BiliWave 启动失败，未能初始化本地音频服务或主窗口。\n\n\
             错误详情：{detail_line}\n\n\
             排查建议：\n\
             1. 若使用便携版（含 portable.flag），请确认程序所在目录具备读写权限；\n\
             2. 请检查防火墙或安全软件是否拦截了本机 127.0.0.1 回环端口；\n\
             3. 请打开「系统设置 → 隐私与安全性」，确认允许打开 BiliWave。"
        )
    } else {
        format!(
            "BiliWave 启动失败，未能初始化本地音频服务或主窗口。\n\n\
             错误详情：{detail_line}\n\n\
             排查建议：\n\
             1. 若使用便携版（含 portable.flag），请确认程序所在目录具备读写权限，避免放在只读目录或 Program Files；\n\
             2. 请检查防火墙或安全软件是否拦截了本机 127.0.0.1 回环端口；\n\
             3. 请确认系统已安装 Microsoft Edge WebView2 运行时。"
        )
    }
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

#[cfg(target_os = "macos")]
fn show_startup_error_dialog(detail: &str) {
    let message = format_startup_error_message(detail);
    let escaped = message
        .replace('\\', "\\\\")
        .replace('"', "\\\"")
        .replace('\n', "\\n");
    let script = format!(
        "display dialog \"{escaped}\" with title \"BiliWave 启动失败\" buttons {{\"好\"}} default button \"好\" with icon stop"
    );
    if std::process::Command::new("osascript")
        .arg("-e")
        .arg(script)
        .status()
        .is_err()
    {
        eprintln!("{message}");
    }
}

#[cfg(not(any(target_os = "windows", target_os = "macos")))]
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
    let runtime_mode = app_paths.mode;
    let portable_webview_dir = if runtime_mode == RuntimeMode::Portable {
        let dir = portable_webview_data_dir(&app_paths.data_dir);
        fs::create_dir_all(&dir)?;
        Some(dir)
    } else {
        None
    };
    let update_dir = managed_update_download_dir(&app_paths.cache_dir);
    let runtime_state = app.state::<DesktopRuntimeState>();
    runtime_state.set_mode(runtime_mode);
    runtime_state.set_update_dir(update_dir);
    runtime_state.set_data_dirs(app_paths.data_dir.clone(), app_paths.cache_dir.clone());

    // Load persisted desktop preferences before starting the embedded server (D-01 / D-03 / D-04).
    let desktop_prefs = load_desktop_prefs(&app_paths.library_file);
    app.state::<TrayBehaviorState>().apply_prefs(&desktop_prefs);

    let credential_store = Arc::new(DesktopCredentialStore::in_data_dir(&app_paths.data_dir)?);
    let session_token = SessionToken::generate()?;

    let mut server_config = ServerConfig::new(session_token)
        .with_auth_required(true)
        .with_allow_query_session_token(false)
        .with_app_paths(app_paths)
        .with_credential_store(credential_store);

    // CD-13：内嵌 Tauri 模式禁用 CWD `./web` 回退；仅当可执行文件旁存在 `web/` 时挂载，否则置空禁托管静态文件。
    let candidate_web_dir = exe_dir.join("web");
    if candidate_web_dir.is_dir() {
        server_config = server_config.with_web_dir(candidate_web_dir);
    } else {
        server_config = server_config.with_web_dir(PathBuf::new());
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

    // CD-13：便携模式下将 WebView2 用户数据目录隔离至 `data_dir/webview2`，避免泄漏至 `%LOCALAPPDATA%`。
    if let Some(webview_dir) = portable_webview_dir {
        win_builder = win_builder.data_directory(webview_dir);
    }

    if let Some(icon) = app.default_window_icon() {
        win_builder = win_builder.icon(icon.clone())?;
    }
    let window = win_builder.build()?;
    apply_windows_dark_title_bar(&window);

    #[cfg(target_os = "macos")]
    setup_macos_app_menu(app.handle())?;

    tray::setup_tray(app.handle())?;
    shortcuts::apply_media_shortcuts(app.handle(), desktop_prefs.global_shortcuts_enabled);
    Ok(())
}

/// Runs the BiliWave desktop application.
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let error_dialog_shown = Arc::new(AtomicBool::new(false));
    let setup_dialog_flag = Arc::clone(&error_dialog_shown);

    let exe_dir = resolve_executable_dir();
    let initial_mode = detect_runtime_mode(&exe_dir);
    let window_state_plugin = if initial_mode == RuntimeMode::Portable {
        let portable_data = exe_dir.join("data");
        let _ = fs::create_dir_all(&portable_data);
        let state_file = portable_window_state_path(&portable_data);
        tauri_plugin_window_state::Builder::default()
            .with_filename(state_file.to_string_lossy().into_owned())
            .build()
    } else {
        tauri_plugin_window_state::Builder::default().build()
    };

    let app_result = tauri::Builder::default()
        // Register single-instance first so duplicate launches wake the existing window.
        .plugin(single_instance::plugin())
        .plugin(window_state_plugin)
        .plugin(tauri_plugin_opener::init())
        .plugin(shortcuts::plugin())
        .manage(TrayBehaviorState::default())
        .manage(TrayMenuState::default())
        .manage(GlobalShortcutsState::default())
        .manage(DesktopRuntimeState::new(initial_mode))
        .manage(UpdateSessionState::default())
        .manage(UpdateDownloadCancelState::default())
        .manage(ServerBridgeState::placeholder())
        .manage(EmbeddedServerState::new())
        .invoke_handler(tauri::generate_handler![
            get_bridge_config,
            issue_media_token,
            set_window_theme,
            open_data_dir,
            open_cache_dir,
            export_sanitized_library,
            import_sanitized_library,
            get_close_to_tray,
            set_close_to_tray,
            update_tray_playback,
            get_global_shortcuts_status,
            set_global_shortcuts_enabled,
            get_runtime_mode,
            check_app_update,
            download_app_update,
            cancel_app_update_download,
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

    app.run(|app_handle, event| match event {
        #[cfg(target_os = "macos")]
        RunEvent::Reopen { .. } => {
            tray::show_and_focus_main_window(app_handle);
        }
        RunEvent::Exit => {
            if let Some(server) = app_handle.try_state::<EmbeddedServerState>() {
                server.shutdown_sync();
            }
        }
        _ => {}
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
            update_target_for_platform("windows", "x86_64", RuntimeMode::Installed),
            UpdateTarget::WindowsInstalled
        );
        assert_eq!(
            update_target_for_platform("windows", "x86_64", RuntimeMode::Portable),
            UpdateTarget::WindowsPortable
        );
        assert_eq!(
            update_target_for_platform("macos", "aarch64", RuntimeMode::Installed),
            UpdateTarget::MacosArm64
        );
        assert_eq!(
            update_target_for_platform("macos", "aarch64", RuntimeMode::Portable),
            UpdateTarget::MacosArm64
        );
        assert_eq!(
            update_target_for_platform("macos", "x86_64", RuntimeMode::Installed),
            UpdateTarget::MacosX64
        );
        assert_eq!(
            update_target_for_platform("macos", "x86_64", RuntimeMode::Portable),
            UpdateTarget::MacosX64
        );

        #[cfg(target_os = "windows")]
        {
            assert_eq!(
                update_target_for_runtime_mode(RuntimeMode::Installed),
                UpdateTarget::WindowsInstalled
            );
            assert_eq!(
                update_target_for_runtime_mode(RuntimeMode::Portable),
                UpdateTarget::WindowsPortable
            );
        }
        #[cfg(all(target_os = "macos", target_arch = "aarch64"))]
        {
            assert_eq!(
                update_target_for_runtime_mode(RuntimeMode::Installed),
                UpdateTarget::MacosArm64
            );
        }
        #[cfg(all(target_os = "macos", target_arch = "x86_64"))]
        {
            assert_eq!(
                update_target_for_runtime_mode(RuntimeMode::Installed),
                UpdateTarget::MacosX64
            );
        }
    }

    #[test]
    fn sanitize_update_asset_name_enforces_safe_names_and_mode_extensions() {
        // Windows (.exe / .zip)
        assert_eq!(
            sanitize_update_asset_name_for_platform("BiliWave_2.2.0_x64-setup.exe", false, false)
                .unwrap(),
            "BiliWave_2.2.0_x64-setup.exe"
        );
        assert_eq!(
            sanitize_update_asset_name_for_platform("BiliWave_2.2.0_x64-portable.zip", true, false)
                .unwrap(),
            "BiliWave_2.2.0_x64-portable.zip"
        );
        assert!(sanitize_update_asset_name_for_platform(
            "BiliWave_2.2.0_x64-portable.zip",
            false,
            false
        )
        .is_err());
        assert!(sanitize_update_asset_name_for_platform(
            "BiliWave_2.2.0_x64-setup.exe",
            true,
            false
        )
        .is_err());
        assert!(sanitize_update_asset_name_for_platform(
            "BiliWave_3.1.0_macos-aarch64.dmg",
            false,
            false
        )
        .is_err());

        // macOS (.dmg for both installed and portable modes)
        assert_eq!(
            sanitize_update_asset_name_for_platform(
                "BiliWave_3.1.0_macos-aarch64.dmg",
                false,
                true
            )
            .unwrap(),
            "BiliWave_3.1.0_macos-aarch64.dmg"
        );
        assert_eq!(
            sanitize_update_asset_name_for_platform("BiliWave_3.1.0_macos-x64.dmg", true, true)
                .unwrap(),
            "BiliWave_3.1.0_macos-x64.dmg"
        );
        assert!(sanitize_update_asset_name_for_platform(
            "BiliWave_3.1.0_x64-setup.exe",
            false,
            true
        )
        .is_err());
        assert!(sanitize_update_asset_name_for_platform(
            "BiliWave_3.1.0_x64-portable.zip",
            true,
            true
        )
        .is_err());

        // Path traversal, directory separators, and shell metacharacters must fail on all OSes
        for is_macos in [false, true] {
            let ext = if is_macos { "dmg" } else { "exe" };
            assert!(
                sanitize_update_asset_name_for_platform(&format!("../evil.{ext}"), false, is_macos)
                    .is_err()
            );
            assert!(sanitize_update_asset_name_for_platform(
                &format!("sub\\evil.{ext}"),
                false,
                is_macos
            )
            .is_err());
            assert!(sanitize_update_asset_name_for_platform(
                &format!("sub/evil.{ext}"),
                true,
                is_macos
            )
            .is_err());
            assert!(sanitize_update_asset_name_for_platform(
                &format!("evil&calc.{ext}"),
                false,
                is_macos
            )
            .is_err());
            assert!(sanitize_update_asset_name_for_platform("   ", false, is_macos).is_err());
        }
    }

    #[test]
    fn validate_managed_update_path_enforces_directory_boundary_and_extension() {
        let root = unique_test_dir("boundary");
        let managed_dir = managed_update_download_dir(&root.join("cache"));
        let outside_dir = root.join("outside");
        fs::create_dir_all(&managed_dir).unwrap();
        fs::create_dir_all(&outside_dir).unwrap();

        let valid_exe = managed_dir.join("BiliWave_2.2.0_x64-setup.exe");
        let valid_zip = managed_dir.join("BiliWave_2.2.0_x64-portable.zip");
        let valid_dmg = managed_dir.join("BiliWave_3.1.0_macos-aarch64.dmg");
        let outside_exe = outside_dir.join("BiliWave_2.2.0_x64-setup.exe");
        let outside_dmg = outside_dir.join("BiliWave_3.1.0_macos-aarch64.dmg");
        fs::write(&valid_exe, b"fake-nsis").unwrap();
        fs::write(&valid_zip, b"fake-zip").unwrap();
        fs::write(&valid_dmg, b"fake-dmg").unwrap();
        fs::write(&outside_exe, b"outside-exe").unwrap();
        fs::write(&outside_dmg, b"outside-dmg").unwrap();

        let allowed = vec![managed_dir.clone()];

        let ok_exe =
            validate_managed_update_path_for_platform(&valid_exe, &allowed, false, false).unwrap();
        assert_eq!(
            ok_exe.file_name().and_then(|n| n.to_str()),
            Some("BiliWave_2.2.0_x64-setup.exe")
        );
        let ok_zip =
            validate_managed_update_path_for_platform(&valid_zip, &allowed, true, false).unwrap();
        assert_eq!(
            ok_zip.file_name().and_then(|n| n.to_str()),
            Some("BiliWave_2.2.0_x64-portable.zip")
        );
        let ok_dmg =
            validate_managed_update_path_for_platform(&valid_dmg, &allowed, false, true).unwrap();
        assert_eq!(
            ok_dmg.file_name().and_then(|n| n.to_str()),
            Some("BiliWave_3.1.0_macos-aarch64.dmg")
        );
        let ok_dmg_portable =
            validate_managed_update_path_for_platform(&valid_dmg, &allowed, true, true).unwrap();
        assert_eq!(
            ok_dmg_portable.file_name().and_then(|n| n.to_str()),
            Some("BiliWave_3.1.0_macos-aarch64.dmg")
        );

        // Outside directory must be rejected
        assert!(validate_managed_update_path_for_platform(&outside_exe, &allowed, false, false)
            .is_err());
        assert!(validate_managed_update_path_for_platform(&outside_dmg, &allowed, false, true)
            .is_err());
        // Mode / platform extension mismatch must be rejected
        assert!(
            validate_managed_update_path_for_platform(&valid_zip, &allowed, false, false).is_err()
        );
        assert!(
            validate_managed_update_path_for_platform(&valid_exe, &allowed, true, false).is_err()
        );
        assert!(
            validate_managed_update_path_for_platform(&valid_exe, &allowed, false, true).is_err()
        );
        // Missing file must be rejected
        assert!(validate_managed_update_path_for_platform(
            &managed_dir.join("missing.exe"),
            &allowed,
            false,
            false
        )
        .is_err());
        assert!(validate_managed_update_path_for_platform(
            &managed_dir.join("missing.dmg"),
            &allowed,
            false,
            true
        )
        .is_err());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn macos_bundle_portable_root_detects_sibling_portable_flag() {
        let root = unique_test_dir("macos-portable-root");
        let macos_bin_dir = root.join("BiliWave.app").join("Contents").join("MacOS");
        fs::create_dir_all(&macos_bin_dir).unwrap();

        // Without portable.flag next to BiliWave.app, keeps the raw MacOS dir.
        assert_eq!(
            resolve_macos_bundle_portable_root(&macos_bin_dir),
            macos_bin_dir
        );

        // With portable.flag next to BiliWave.app, resolves to the bundle parent dir.
        fs::write(root.join(biliwave_core::PORTABLE_FLAG_FILE), b"1").unwrap();
        assert_eq!(resolve_macos_bundle_portable_root(&macos_bin_dir), root);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn cd02_and_cd13_update_session_reverify_sha256_and_portable_isolation_paths() {
        let root = unique_test_dir("cd02-cd13");

        // CD-13: Portable paths live strictly inside data_dir.
        let data_dir = root.join("data");
        assert_eq!(
            portable_webview_data_dir(&data_dir),
            data_dir.join("webview2")
        );
        assert_eq!(
            portable_window_state_path(&data_dir),
            data_dir.join("window-state.json")
        );

        // CD-02: Managed update download directory lives inside cache_dir/updates, not %TEMP%.
        let cache_dir = root.join("cache");
        let upd_dir = managed_update_download_dir(&cache_dir);
        assert_eq!(upd_dir, cache_dir.join("updates"));
        fs::create_dir_all(&upd_dir).unwrap();

        // CD-02: Pre-launch SHA-256 re-verification passes valid file and rejects tampered file.
        let installer = upd_dir.join("BiliWave_2.6.0_x64-setup.exe");
        let payload = b"authoritative-nsis-installer-bytes";
        fs::write(&installer, payload).unwrap();
        let valid_sha = biliwave_core::update::sha256_hex(payload);

        assert!(verify_downloaded_file_sha256(&installer, &valid_sha).is_ok());
        assert!(verify_downloaded_file_sha256(&installer, "").is_err());
        assert!(verify_downloaded_file_sha256(&installer, &"0".repeat(64)).is_err());

        // Tamper on disk after download -> pre-launch re-verify MUST reject.
        fs::write(&installer, b"tampered-installer-bytes").unwrap();
        let err = verify_downloaded_file_sha256(&installer, &valid_sha).unwrap_err();
        assert!(err.contains("SHA-256"));

        // Authoritative UpdateSessionState clears stale download when a fresh check is recorded.
        let session = UpdateSessionState::default();
        session.record_download(DownloadedUpdateRecord {
            path: installer.clone(),
            expected_sha256: valid_sha.clone(),
            is_portable: false,
            version: "2.6.0".to_string(),
        });
        assert!(session.last_download().is_some());
        session.record_check(UpdateCheckResult {
            current_version: "2.5.0".to_string(),
            latest_version: "2.6.0".to_string(),
            tag_name: "v2.6.0".to_string(),
            has_update: true,
            published_at: String::new(),
            release_notes: String::new(),
            release_url: "https://github.com/Dongyurocket/BiliWave/releases/tag/v2.6.0".to_string(),
            asset_name: Some("BiliWave_2.6.0_x64-setup.exe".to_string()),
            download_url: Some("https://github.com/Dongyurocket/BiliWave/releases/download/v2.6.0/BiliWave_2.6.0_x64-setup.exe".to_string()),
            asset_size_bytes: Some(payload.len() as u64),
            expected_sha256: Some(valid_sha),
            sha256_verified: true,
        });
        assert!(session.last_download().is_none());
        assert!(session.last_check().unwrap().sha256_verified);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn bw006_spawn_failure_leaves_quitting_false_and_never_runs_shutdown_closure() {
        let tray = TrayBehaviorState::default();
        let mut shutdown_called = false;
        let result = finish_windows_update_launch(Err("模拟 UAC 取消：spawn 失败".to_string()), Some(&tray), || {
            shutdown_called = true;
        });
        assert!(result.is_err());
        assert!(!tray.is_quitting(), "spawn 失败后 quitting 必须保持 false");
        assert!(!shutdown_called, "spawn 失败后绝不能执行 shutdown/exit");

        let tray_ok = TrayBehaviorState::default();
        let mut called = false;
        assert!(finish_windows_update_launch(Ok(()), Some(&tray_ok), || called = true).is_ok());
        assert!(tray_ok.is_quitting());
        assert!(called);
    }

    #[test]
    fn bw006_spawn_failure_keeps_embedded_server_alive() {
        let dir = unique_test_dir("bw006-server-alive");
        let token = biliwave_server::SessionToken::generate().unwrap();
        let config = biliwave_server::ServerConfig::new(token)
            .with_app_paths(biliwave_server::ServerConfig::portable_app_paths(&dir))
            .with_web_dir(dir.join("web"));
        let embedded = EmbeddedServerState::new();
        let addr = tauri::async_runtime::block_on(async {
            let handle = biliwave_server::start_server(config).await.unwrap();
            let addr = handle.addr();
            embedded.set_handle(handle);
            addr
        });
        let tray = TrayBehaviorState::default();
        let result = finish_windows_update_launch(Err("spawn failed".to_string()), Some(&tray), || {
            embedded.shutdown_sync();
        });
        assert!(result.is_err());
        assert!(!tray.is_quitting());
        assert!(
            std::net::TcpStream::connect_timeout(&addr, Duration::from_millis(500)).is_ok(),
            "BW-006: spawn 失败后内嵌服务必须仍可连接"
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn bw025_issue_media_token_for_bridge_signs_scoped_path() {
        let token = SessionToken::from_bytes([0x42; 32]);
        let cfg = ServerBridgeConfig::embedded("http://127.0.0.1:51234", token.to_hex());
        let scoped = issue_media_token_for_bridge(&cfg, "/api/stream/tr_abc?x=1").unwrap();
        assert!(scoped.starts_with("m1."));
        assert!(biliwave_server::security::verify_media_token(
            &token,
            "/api/stream/tr_abc",
            &scoped
        ));
        assert!(issue_media_token_for_bridge(&cfg, "/api/library").is_err());
    }

    #[test]
    fn bw066_parse_window_theme_maps_light_dark_system() {
        assert!(matches!(parse_window_theme("light").unwrap(), Some(Theme::Light)));
        assert!(matches!(parse_window_theme("dark").unwrap(), Some(Theme::Dark)));
        assert!(parse_window_theme("system").unwrap().is_none());
        assert!(parse_window_theme("neon").is_err());
    }

    #[test]
    fn bw067_startup_error_copy_is_platform_specific() {
        let mac = format_startup_error_message_for_os("boom", true);
        assert!(mac.contains("boom"));
        assert!(!mac.contains("WebView2"), "macOS 文案不得提 Windows WebView2");
        assert!(mac.contains("隐私与安全性"));
        let windows = format_startup_error_message_for_os("boom", false);
        assert!(windows.contains("WebView2"));
    }

    #[test]
    fn bw059_update_download_cancel_state_toggles_and_resets() {
        let state = UpdateDownloadCancelState::default();
        assert!(!state.is_cancelled());
        state.cancel();
        assert!(state.is_cancelled());
        state.reset();
        assert!(!state.is_cancelled());
    }
}
