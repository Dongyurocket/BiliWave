use std::fmt;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use biliwave_core::{
    AppPaths, BiliEndpoints, CoreError, CredentialStore, LyricsEndpoints, MemoryCredentialStore,
    PlatformDirs, RuntimeMode,
};

use crate::token::SessionToken;

/// 默认监听地址：仅回环 IPv4，避免暴露给局域网。
pub const DEFAULT_BIND_HOST: Ipv4Addr = Ipv4Addr::LOCALHOST;

/// 默认端口：0 表示由操作系统分配空闲端口。
pub const DEFAULT_PORT: u16 = 0;

/// 外部 `yt-dlp` 解析默认超时（20 秒，`C-P2-3`）。
pub const DEFAULT_YTDLP_TIMEOUT: Duration = Duration::from_secs(20);

/// 外部链接打开器接缝。
///
/// 生产环境由系统默认浏览器打开；离线测试可注入 [`NoopExternalOpener`]，
/// 避免单元测试真正弹出浏览器或访问网络。
pub trait ExternalOpener: Send + Sync {
    /// 打开已经过 `http`/`https` 与非空 host 校验的外部链接。
    fn open(&self, url: &str) -> Result<(), CoreError>;
}

/// 测试用外部链接打开器：只校验而不产生任何系统副作用。
#[derive(Debug, Default, Clone, Copy)]
pub struct NoopExternalOpener;

impl ExternalOpener for NoopExternalOpener {
    fn open(&self, _url: &str) -> Result<(), CoreError> {
        Ok(())
    }
}

/// 校验外部或代理 HTTP/HTTPS 链接：拒绝控制字符（`< 0x20` / `0x7F`）、非 `http`/`https` 协议及空 host。
pub fn validate_http_url(raw: &str) -> Option<url::Url> {
    if raw.is_empty() || raw.bytes().any(|b| b < 0x20 || b == 0x7f) {
        return None;
    }
    let parsed = url::Url::parse(raw).ok()?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return None;
    }
    match parsed.host_str() {
        Some(host) if !host.is_empty() => Some(parsed),
        _ => None,
    }
}

#[cfg(target_os = "windows")]
#[allow(unsafe_code)]
fn open_url_windows(url: &str) -> Result<(), CoreError> {
    use std::ffi::OsStr;
    use std::os::windows::ffi::OsStrExt;
    use std::ptr;

    #[link(name = "shell32")]
    extern "system" {
        fn ShellExecuteW(
            hwnd: isize,
            lp_operation: *const u16,
            lp_file: *const u16,
            lp_parameters: *const u16,
            lp_directory: *const u16,
            n_show_cmd: i32,
        ) -> isize;
    }

    const SW_SHOWNORMAL: i32 = 1;

    let operation: Vec<u16> = OsStr::new("open").encode_wide().chain(Some(0)).collect();
    let target: Vec<u16> = OsStr::new(url).encode_wide().chain(Some(0)).collect();
    // SAFETY: `operation` and `target` are NUL-terminated UTF-16 buffers alive for the duration of
    // the call; null pointers are permitted by Win32 `ShellExecuteW` documentation.
    let result = unsafe {
        ShellExecuteW(
            0,
            operation.as_ptr(),
            target.as_ptr(),
            ptr::null(),
            ptr::null(),
            SW_SHOWNORMAL,
        )
    };
    if result > 32 {
        Ok(())
    } else {
        Err(CoreError::Io {
            path: None,
            source: std::io::Error::other(format!("ShellExecuteW failed with code {result}")),
        })
    }
}

/// 使用操作系统默认浏览器打开外部链接的实现。
#[derive(Debug, Default, Clone, Copy)]
pub struct SystemExternalOpener;

impl ExternalOpener for SystemExternalOpener {
    fn open(&self, url: &str) -> Result<(), CoreError> {
        if validate_http_url(url).is_none() {
            return Err(CoreError::InvalidArgument("无效的外部链接".to_string()));
        }

        #[cfg(target_os = "windows")]
        {
            open_url_windows(url)
        }
        #[cfg(target_os = "macos")]
        {
            std::process::Command::new("open")
                .arg(url)
                .spawn()
                .map(|_| ())
                .map_err(|source| CoreError::Io { path: None, source })
        }
        #[cfg(all(unix, not(target_os = "macos")))]
        {
            std::process::Command::new("xdg-open")
                .arg(url)
                .spawn()
                .map(|_| ())
                .map_err(|source| CoreError::Io { path: None, source })
        }
    }
}

/// 本地 HTTP 服务启动配置。
#[derive(Clone)]
pub struct ServerConfig {
    /// 监听地址，默认 `127.0.0.1:0`。
    pub bind_addr: SocketAddr,
    /// 当前启动实例的一次性会话令牌。
    pub session_token: SessionToken,
    /// 是否要求 `/api/*` 请求携带会话令牌（生产默认 `true`，供桌面模式强制鉴权）。
    pub auth_required: bool,
    /// 是否允许媒体/封面路由的 `?token=<主 SessionToken>` 查询参数回退（兼容模式默认 `true`）。
    ///
    /// 桌面 Tauri 生产模式经 `with_allow_query_session_token(false)` 关闭该回退，媒体请求
    /// 只能使用短效 `m1.<exp>.<hmac>` 作用域令牌或请求头/Cookie（`BW-025` / D-04）。
    pub allow_query_session_token: bool,
    /// 按运行模式解析出的数据、缓存与本地音频目录。
    pub app_paths: AppPaths,
    /// 静态前端目录（`web/`）。
    pub web_dir: PathBuf,
    /// 可选外部 `yt-dlp` 可执行文件路径（ADR-004：不打包进主包）。
    pub yt_dlp_path: Option<PathBuf>,
    /// 外部 `yt-dlp` 执行超时时长（默认 20 秒）。
    pub yt_dlp_timeout: Duration,
    /// B 站 API 与 Passport 端点（离线测试可指向本地回环桩）。
    pub endpoints: BiliEndpoints,
    /// 歌词多源检索端点（离线测试可指向本地回环桩）。
    pub lyrics_endpoints: LyricsEndpoints,
    /// 平台凭据存储接缝（Windows Phase 2 注入 DPAPI 实现，测试/默认用内存实现）。
    pub credential_store: Arc<dyn CredentialStore + Send + Sync>,
    /// 外部链接打开器（测试可注入 no-op 实现）。
    pub external_opener: Arc<dyn ExternalOpener + Send + Sync>,
    /// `/api/img_proxy` 与封面代理追加允许的主机白名单（生产默认空，仅允许 `hdslb.com`/`*.hdslb.com`）。
    pub img_proxy_allowed_hosts: Vec<String>,
    /// 是否为测试注入的白名单主机放宽 `https` 与回环/私网校验（生产默认 `false`）。
    pub img_proxy_allow_insecure_for_tests: bool,
}

impl ServerConfig {
    /// 使用给定令牌创建默认配置（监听 `127.0.0.1:0`，便携模式相对 `./data` 与 `./web`）。
    pub fn new(session_token: SessionToken) -> Self {
        let data_dir = PathBuf::from("data");
        let app_paths = AppPaths {
            mode: RuntimeMode::Portable,
            cache_dir: data_dir.join("cache"),
            local_audio_dir: data_dir.join("local_audio"),
            library_file: data_dir.join("library.json"),
            data_dir,
        };
        Self {
            bind_addr: SocketAddr::new(IpAddr::V4(DEFAULT_BIND_HOST), DEFAULT_PORT),
            session_token,
            auth_required: true,
            allow_query_session_token: true,
            app_paths,
            web_dir: PathBuf::from("web"),
            yt_dlp_path: None,
            yt_dlp_timeout: DEFAULT_YTDLP_TIMEOUT,
            endpoints: BiliEndpoints::default(),
            lyrics_endpoints: LyricsEndpoints::default(),
            credential_store: Arc::new(MemoryCredentialStore::new()),
            external_opener: Arc::new(SystemExternalOpener),
            img_proxy_allowed_hosts: Vec::new(),
            img_proxy_allow_insecure_for_tests: false,
        }
    }

    /// 覆盖监听地址。
    pub fn with_bind_addr(mut self, bind_addr: SocketAddr) -> Self {
        self.bind_addr = bind_addr;
        self
    }

    /// 覆盖是否强制会话令牌鉴权。
    pub fn with_auth_required(mut self, auth_required: bool) -> Self {
        self.auth_required = auth_required;
        self
    }

    /// 覆盖是否允许主 `SessionToken` 走媒体路由 `?token=` 查询参数回退（`BW-025`）。
    pub fn with_allow_query_session_token(mut self, allow: bool) -> Self {
        self.allow_query_session_token = allow;
        self
    }

    /// 覆盖应用数据与缓存目录。
    pub fn with_app_paths(mut self, app_paths: AppPaths) -> Self {
        self.app_paths = app_paths;
        self
    }

    /// 覆盖静态前端目录。
    pub fn with_web_dir(mut self, web_dir: impl Into<PathBuf>) -> Self {
        self.web_dir = web_dir.into();
        self
    }

    /// 覆盖可选外部 `yt-dlp` 路径。
    pub fn with_yt_dlp_path(mut self, yt_dlp_path: Option<PathBuf>) -> Self {
        self.yt_dlp_path = yt_dlp_path;
        self
    }

    /// 覆盖外部 `yt-dlp` 超时时长（默认 20 秒，便于离线测试验证超时终止）。
    pub fn with_yt_dlp_timeout(mut self, timeout: Duration) -> Self {
        self.yt_dlp_timeout = timeout;
        self
    }

    /// 覆盖 B 站端点配置。
    pub fn with_endpoints(mut self, endpoints: BiliEndpoints) -> Self {
        self.endpoints = endpoints;
        self
    }

    /// 覆盖歌词多源端点配置。
    pub fn with_lyrics_endpoints(mut self, lyrics_endpoints: LyricsEndpoints) -> Self {
        self.lyrics_endpoints = lyrics_endpoints;
        self
    }

    /// 注入平台凭据存储实现。
    pub fn with_credential_store(
        mut self,
        credential_store: Arc<dyn CredentialStore + Send + Sync>,
    ) -> Self {
        self.credential_store = credential_store;
        self
    }

    /// 注入外部链接打开器实现。
    pub fn with_external_opener(
        mut self,
        external_opener: Arc<dyn ExternalOpener + Send + Sync>,
    ) -> Self {
        self.external_opener = external_opener;
        self
    }

    /// 使用无副作用的 no-op 外部链接打开器（供离线集成测试）。
    pub fn with_noop_external_opener(mut self) -> Self {
        self.external_opener = Arc::new(NoopExternalOpener);
        self
    }

    /// 追加 `/api/img_proxy` 与封面代理允许的主机白名单（离线测试专用）。
    pub fn with_img_proxy_allowed_hosts(mut self, hosts: Vec<String>) -> Self {
        self.img_proxy_allowed_hosts = hosts;
        self
    }

    /// 离线测试专用：允许白名单主机使用 `http://` 及回环地址（生产必须保持 `false`）。
    pub fn with_img_proxy_allow_insecure_for_tests(mut self, allow: bool) -> Self {
        self.img_proxy_allow_insecure_for_tests = allow;
        self
    }

    /// 返回监听地址。
    pub fn bind_addr(&self) -> SocketAddr {
        self.bind_addr
    }

    /// 返回会话令牌引用。
    pub fn session_token(&self) -> &SessionToken {
        &self.session_token
    }

    /// 校验请求携带的 `X-BiliWave-Token` 请求头值。
    pub fn is_authorized(&self, token_header: Option<&str>) -> bool {
        self.session_token.matches_header(token_header)
    }

    /// 按给定的数据根目录与运行模式构造便携/安装路径（便于独立冒烟与测试）。
    pub fn portable_app_paths(data_dir: impl Into<PathBuf>) -> AppPaths {
        let data_dir = data_dir.into();
        AppPaths {
            mode: RuntimeMode::Portable,
            cache_dir: data_dir.join("cache"),
            local_audio_dir: data_dir.join("local_audio"),
            library_file: data_dir.join("library.json"),
            data_dir,
        }
    }

    /// 从可执行文件目录解析平台路径（打包后使用；便携模式依赖 `portable.flag`）。
    pub fn resolve_app_paths(executable_dir: &Path, platform: &PlatformDirs) -> Result<AppPaths, CoreError> {
        AppPaths::resolve(executable_dir, platform)
    }
}

impl fmt::Debug for ServerConfig {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ServerConfig")
            .field("bind_addr", &self.bind_addr)
            .field("session_token", &self.session_token)
            .field("auth_required", &self.auth_required)
            .field("allow_query_session_token", &self.allow_query_session_token)
            .field("app_paths", &self.app_paths)
            .field("web_dir", &self.web_dir)
            .field("yt_dlp_path", &self.yt_dlp_path)
            .field("yt_dlp_timeout", &self.yt_dlp_timeout)
            .field("endpoints", &self.endpoints)
            .field("lyrics_endpoints", &self.lyrics_endpoints)
            .field("credential_store", &"<redacted>")
            .field("external_opener", &"<redacted>")
            .field("img_proxy_allowed_hosts", &self.img_proxy_allowed_hosts)
            .field(
                "img_proxy_allow_insecure_for_tests",
                &self.img_proxy_allow_insecure_for_tests,
            )
            .finish()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_config_binds_loopback_dynamic_port() {
        let token = SessionToken::from_bytes([0x5a; 32]);
        let config = ServerConfig::new(token);

        assert_eq!(config.bind_addr().ip(), IpAddr::V4(DEFAULT_BIND_HOST));
        assert_eq!(config.bind_addr().port(), 0);
        assert_eq!(config.bind_addr(), "127.0.0.1:0".parse().unwrap());
        assert!(config.auth_required);
        assert_eq!(config.app_paths.mode, RuntimeMode::Portable);
        assert_eq!(config.web_dir, PathBuf::from("web"));
        assert!(config.yt_dlp_path.is_none());
    }

    #[test]
    fn authorization_accepts_only_exact_token() {
        let token = SessionToken::from_bytes([0x5a; 32]);
        let expected = token.to_hex();
        let config = ServerConfig::new(token);

        assert!(config.is_authorized(Some(&expected)));
        assert!(!config.is_authorized(None));
        assert!(!config.is_authorized(Some("")));
        assert!(!config.is_authorized(Some(&expected[..63])));
        assert!(!config.is_authorized(Some(&format!("{expected}0"))));

        let wrong = SessionToken::from_bytes([0x5b; 32]).to_hex();
        assert!(!config.is_authorized(Some(&wrong)));
    }

    #[test]
    fn debug_config_does_not_expose_token() {
        let token = SessionToken::from_bytes([0xcd; 32]);
        let hex = token.to_hex();
        let rendered = format!("{:?}", ServerConfig::new(token));
        assert!(rendered.contains("<redacted>"));
        assert!(!rendered.contains(&hex));
    }

    #[test]
    fn builders_override_fields_without_leaking_secrets() {
        let token = SessionToken::from_bytes([0x11; 32]);
        let other_token = SessionToken::from_bytes([0x22; 32]);
        let paths = ServerConfig::portable_app_paths("custom-data");
        let config = ServerConfig::new(token.clone())
            .with_bind_addr("127.0.0.1:12345".parse().unwrap())
            .with_auth_required(false)
            .with_app_paths(paths.clone())
            .with_web_dir("custom-web")
            .with_noop_external_opener()
            .with_credential_store(Arc::new(MemoryCredentialStore::new()));

        assert_eq!(config.bind_addr().port(), 12345);
        assert!(!config.auth_required);
        assert_eq!(config.app_paths, paths);
        assert_eq!(config.app_paths.library_file, PathBuf::from("custom-data/library.json"));
        assert_eq!(config.web_dir, PathBuf::from("custom-web"));
        let debug = format!("{config:?}");
        assert!(!debug.contains(&other_token.to_hex()));
    }

    #[test]
    fn noop_external_opener_is_noop() {
        assert!(NoopExternalOpener.open("https://example.com").is_ok());
    }

    #[test]
    fn validate_http_url_rejects_control_chars_and_preserves_query_metachars() {
        assert!(validate_http_url("https://www.bilibili.com/video/BV1xx411c7mD?p=2&t=30").is_some());
        assert!(validate_http_url("https://example.com/path?a=1&b=2|c=%COMSPEC%").is_some());
        assert!(validate_http_url("https://example.com/a\nb").is_none());
        assert!(validate_http_url("https://example.com/a\rb").is_none());
        assert!(validate_http_url("https://example.com/a\0b").is_none());
        assert!(validate_http_url("https://example.com/a\tb").is_none());
        assert!(validate_http_url("https://example.com/a\x7fb").is_none());
        assert!(validate_http_url("file:///C:/Windows/win.ini").is_none());
        assert!(SystemExternalOpener
            .open("https://example.com/a\r\nb")
            .is_err());
    }
}
