//! Bridge between the Tauri desktop shell and the in-process `biliwave-server`.
//!
//! Exposes `window.__BILIWAVE_DESKTOP__ = Object.freeze({ serverUrl, token, tokenHeader, isDesktop: true, mode })`
//! via WebView2 initialization script and Tauri managed state so `web/app.js` can
//! authenticate against the loopback `127.0.0.1:<port>` server (ADR-003).

use std::fmt;
use std::sync::{Mutex, RwLock};

use biliwave_server::ServerHandle;
use serde::{Deserialize, Serialize};

/// HTTP request header carrying the per-launch session token (ADR-003).
pub const SESSION_TOKEN_HEADER: &str = "X-BiliWave-Token";

/// Indicates whether the bridge is in placeholder mode or attached to a live
/// in-process `biliwave-server`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum BridgeMode {
    Placeholder,
    EmbeddedServer,
}

/// Connection details injected into the WebView2 window for API authentication.
#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ServerBridgeConfig {
    pub server_url: String,
    #[serde(rename = "token")]
    pub session_token: String,
    pub token_header: String,
    pub is_desktop: bool,
    pub mode: BridgeMode,
    /// 当前宿主平台标识（`windows` / `macos` …），供 WebView 区分 macOS 菜单栏与 Windows 托盘文案（`BW-067`）。
    pub platform: String,
}

impl fmt::Debug for ServerBridgeConfig {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ServerBridgeConfig")
            .field("server_url", &self.server_url)
            .field("token", &"[REDACTED]")
            .field("token_header", &self.token_header)
            .field("is_desktop", &self.is_desktop)
            .field("mode", &self.mode)
            .field("platform", &self.platform)
            .finish()
    }
}

/// 当前宿主平台的标准小写名称（供 `ServerBridgeConfig.platform` 注入）。
pub fn current_platform_name() -> String {
    std::env::consts::OS.to_ascii_lowercase()
}

impl ServerBridgeConfig {
    /// Creates a placeholder bridge configuration (no live server bound).
    pub fn placeholder() -> Self {
        Self {
            server_url: String::new(),
            session_token: String::new(),
            token_header: SESSION_TOKEN_HEADER.to_string(),
            is_desktop: true,
            mode: BridgeMode::Placeholder,
            platform: current_platform_name(),
        }
    }

    /// Creates a bridge configuration targeting a live loopback `biliwave-server`.
    pub fn embedded(server_url: impl Into<String>, session_token: impl Into<String>) -> Self {
        Self {
            server_url: server_url.into(),
            session_token: session_token.into(),
            token_header: SESSION_TOKEN_HEADER.to_string(),
            is_desktop: true,
            mode: BridgeMode::EmbeddedServer,
            platform: current_platform_name(),
        }
    }

    /// Builds a WebView2 initialization script exposing `window.__BILIWAVE_DESKTOP__`
    /// as a frozen, read-only configuration object before `web/app.js` loads.
    pub fn build_init_script(&self) -> String {
        let payload = serde_json::to_string(self).unwrap_or_else(|_| "{}".to_string());
        format!(
            "(function(){{\
                var cfg = Object.freeze({payload});\
                if (!Object.prototype.hasOwnProperty.call(window, '__BILIWAVE_DESKTOP__')) {{\
                    Object.defineProperty(window, '__BILIWAVE_DESKTOP__', {{\
                        value: cfg,\
                        writable: false,\
                        configurable: false,\
                        enumerable: false\
                    }});\
                }}\
            }})();"
        )
    }
}

/// Thread-safe Tauri managed state holding the current [`ServerBridgeConfig`].
pub struct ServerBridgeState {
    inner: RwLock<ServerBridgeConfig>,
}

impl ServerBridgeState {
    pub fn placeholder() -> Self {
        Self {
            inner: RwLock::new(ServerBridgeConfig::placeholder()),
        }
    }

    pub fn with_server(server_url: impl Into<String>, session_token: impl Into<String>) -> Self {
        Self {
            inner: RwLock::new(ServerBridgeConfig::embedded(server_url, session_token)),
        }
    }

    /// Replaces the config once `biliwave-server` binds a loopback port.
    pub fn attach_server(&self, server_url: impl Into<String>, session_token: impl Into<String>) {
        if let Ok(mut guard) = self.inner.write() {
            *guard = ServerBridgeConfig::embedded(server_url, session_token);
        }
    }

    pub fn snapshot(&self) -> ServerBridgeConfig {
        self.inner
            .read()
            .map(|guard| guard.clone())
            .unwrap_or_else(|_| ServerBridgeConfig::placeholder())
    }
}

impl Default for ServerBridgeState {
    fn default() -> Self {
        Self::placeholder()
    }
}

/// Tauri managed holder for the live in-process [`ServerHandle`].
///
/// Allows idempotent graceful shutdown (`handle.shutdown().await`) from tray quit,
/// direct window close, or app exit.
#[derive(Default)]
pub struct EmbeddedServerState {
    handle: Mutex<Option<ServerHandle>>,
}

impl EmbeddedServerState {
    pub fn new() -> Self {
        Self {
            handle: Mutex::new(None),
        }
    }

    pub fn set_handle(&self, handle: ServerHandle) {
        if let Ok(mut guard) = self.handle.lock() {
            *guard = Some(handle);
        }
    }

    pub fn take_handle(&self) -> Option<ServerHandle> {
        self.handle.lock().ok().and_then(|mut guard| guard.take())
    }

    /// 仅将内存曲库的脏变更原子刷盘，不关闭内嵌服务（`BW-006`）。
    ///
    /// 供 Windows 更新启动器在 `Command::spawn()` 之前调用：`spawn()` 失败（如 UAC 取消）
    /// 时服务仍然存活，不会把应用实例变成“服务已死但窗口还在”的砖块。
    pub fn flush_library(&self) -> Result<(), String> {
        let guard = self
            .handle
            .lock()
            .map_err(|_| "内嵌服务锁不可用".to_string())?;
        match guard.as_ref() {
            Some(handle) => handle.flush_library().map_err(|err| err.to_string()),
            None => Ok(()),
        }
    }

    /// 导出脱敏 `library.json` v1 文本（`BW-019`）。
    pub fn export_sanitized_library(&self) -> Result<String, String> {
        let guard = self
            .handle
            .lock()
            .map_err(|_| "内嵌服务锁不可用".to_string())?;
        match guard.as_ref() {
            Some(handle) => handle
                .export_sanitized_library()
                .map_err(|err| err.to_string()),
            None => Err("内嵌服务尚未启动".to_string()),
        }
    }

    /// 导入脱敏 `library.json` v1 备份并返回报告（`BW-019`）。
    pub fn import_sanitized_library(
        &self,
        raw_json: &str,
        mode: &str,
    ) -> Result<biliwave_core::SanitizedImportReport, String> {
        let guard = self
            .handle
            .lock()
            .map_err(|_| "内嵌服务锁不可用".to_string())?;
        match guard.as_ref() {
            Some(handle) => handle
                .import_sanitized_library(raw_json, mode)
                .map_err(|err| err.to_string()),
            None => Err("内嵌服务尚未启动".to_string()),
        }
    }

    /// Gracefully shuts down the embedded server (flushes `library.json` and cancels
    /// background caching tasks) if still running. Safe to call multiple times.
    pub fn shutdown_sync(&self) {
        if let Some(handle) = self.take_handle() {
            let _ = tauri::async_runtime::block_on(handle.shutdown());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn debug_output_redacts_session_token() {
        let token = "placeholder_64_hex_session_token_for_redaction_test_000000000000";
        let cfg = ServerBridgeConfig::embedded("http://127.0.0.1:49152", token);
        let debug_text = format!("{cfg:?}");

        assert!(debug_text.contains("[REDACTED]"));
        assert!(
            !debug_text.contains(token),
            "Debug formatting must never expose SessionToken"
        );
    }

    #[test]
    fn placeholder_transitions_to_embedded_server() {
        let state = ServerBridgeState::placeholder();
        let initial = state.snapshot();
        assert_eq!(initial.mode, BridgeMode::Placeholder);
        assert_eq!(initial.token_header, SESSION_TOKEN_HEADER);
        assert!(initial.is_desktop);
        assert!(initial.server_url.is_empty());

        state.attach_server("http://127.0.0.1:51234", "placeholder_token_value");
        let attached = state.snapshot();
        assert_eq!(attached.mode, BridgeMode::EmbeddedServer);
        assert_eq!(attached.server_url, "http://127.0.0.1:51234");
        assert_eq!(attached.session_token, "placeholder_token_value");
        assert!(attached.is_desktop);
    }

    #[test]
    fn init_script_injects_frozen_bridge_object() {
        let cfg = ServerBridgeConfig::embedded("http://127.0.0.1:51234", "placeholder_token");
        let script = cfg.build_init_script();

        assert!(script.contains("__BILIWAVE_DESKTOP__"));
        assert!(script.contains("Object.freeze("));
        assert!(script.contains("\"tokenHeader\":\"X-BiliWave-Token\""));
        assert!(script.contains("\"serverUrl\":\"http://127.0.0.1:51234\""));
        assert!(script.contains("\"token\":\"placeholder_token\""));
        assert!(script.contains("\"isDesktop\":true"));
        assert!(script.contains("\"mode\":\"embeddedServer\""));
        assert!(script.contains("\"platform\":\""));
        assert_eq!(cfg.platform, current_platform_name());
    }

    #[test]
    fn platform_field_reflects_host_os_for_webview_bridge() {
        let cfg = ServerBridgeConfig::placeholder();
        assert_eq!(cfg.platform, std::env::consts::OS.to_ascii_lowercase());
        assert!(cfg.build_init_script().contains("\"platform\""));
    }
}
