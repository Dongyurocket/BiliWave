//! 杂项路由处理器：图片代理、外部链接打开、链接解析、收藏夹与优先级 UP。

use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, SocketAddr};
use std::path::{Component, Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;

use axum::extract::{Query, State};
use axum::http::{header, HeaderName, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use biliwave_core::bilibili::{BILI_ORIGIN, BILI_REFERER, BILI_USER_AGENT};
use biliwave_core::CoreError;
use futures_util::StreamExt;
use reqwest::dns::{Addrs, Name, Resolve, Resolving};
use serde_json::{json, Value};
use url::Url;

use crate::config::validate_http_url;
use crate::handlers::{
    core_error_message, core_error_response, error_response, json_response, parse_json_object,
    query_i64, query_string, string_field,
};
use crate::state::{lock_unpoison, AppState};

/// 图片代理与封面抓取单次响应体积上限（10 MB，防 OOM）。
pub(crate) const MAX_IMAGE_PROXY_BYTES: usize = 10 * 1024 * 1024;

/// 外部 `yt-dlp` 解析失败原因。
pub(crate) enum YtdlpError {
    /// 未配置或路径不可用（不存在/不是文件）。
    Unavailable,
    /// 已调用但执行失败或输出无法解析。
    Failed(String),
}

fn host_matches_allowed(host: &str, allowed: &str) -> bool {
    let pattern = allowed.trim().trim_end_matches('.').to_ascii_lowercase();
    if pattern.is_empty() {
        return false;
    }
    if let Some(suffix) = pattern.strip_prefix("*.") {
        host == suffix || host.ends_with(&format!(".{suffix}"))
    } else {
        host == pattern
    }
}

/// 判断 IP 是否属于回环、私网、链路本地（含云元数据 `169.254.169.254`）、保留、NAT64 或组播地址（`CD-03`）。
pub(crate) fn is_forbidden_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            let octets = v4.octets();
            let is_this_network = octets[0] == 0; // 0.0.0.0/8
            let is_cgnat = octets[0] == 100 && (octets[1] & 0b1100_0000) == 64; // 100.64.0.0/10
            let is_ietf_protocol = octets[0] == 192 && octets[1] == 0 && octets[2] == 0; // 192.0.0.0/24
            let is_benchmarking = octets[0] == 198 && (octets[1] & 0xfe) == 18; // 198.18.0.0/15
            let is_reserved_future = octets[0] >= 240; // 240.0.0.0/4 (incl. broadcast)
            v4.is_loopback()
                || v4.is_private()
                || v4.is_link_local()
                || v4.is_unspecified()
                || v4.is_broadcast()
                || v4.is_multicast()
                || v4.is_documentation()
                || is_this_network
                || is_cgnat
                || is_ietf_protocol
                || is_benchmarking
                || is_reserved_future
        }
        IpAddr::V6(v6) => {
            if let Some(mapped) = v6.to_ipv4_mapped() {
                return is_forbidden_ip(IpAddr::V4(mapped));
            }
            let segments = v6.segments();
            // IPv4-compatible ::/96 (also covers :: and ::1)
            let is_ipv4_compat = segments[0..6] == [0, 0, 0, 0, 0, 0];
            // NAT64 well-known prefix 64:ff9b::/96 & local-use 64:ff9b:1::/48
            let is_nat64 = segments[0] == 0x0064
                && segments[1] == 0xff9b
                && ((segments[2..6] == [0, 0, 0, 0]) || segments[2] == 0x0001);
            let is_unique_local = (segments[0] & 0xfe00) == 0xfc00; // fc00::/7
            let is_link_local = (segments[0] & 0xffc0) == 0xfe80; // fe80::/10
            let is_site_local = (segments[0] & 0xffc0) == 0xfec0; // fec0::/10
            let is_documentation = segments[0] == 0x2001 && segments[1] == 0x0db8; // 2001:db8::/32
            v6.is_loopback()
                || v6.is_unspecified()
                || v6.is_multicast()
                || is_ipv4_compat
                || is_nat64
                || is_unique_local
                || is_link_local
                || is_site_local
                || is_documentation
        }
    }
}

/// 连接期强制校验解析结果 IP 的自定义 DNS 解析器，消除 DNS 重绑定 TOCTOU（`CD-03`）。
pub(crate) struct SafeDnsResolver {
    allowed_insecure_hosts: Vec<String>,
    allow_insecure_for_tests: bool,
}

impl SafeDnsResolver {
    pub(crate) fn new(
        allowed_insecure_hosts: Vec<String>,
        allow_insecure_for_tests: bool,
    ) -> Self {
        Self {
            allowed_insecure_hosts,
            allow_insecure_for_tests,
        }
    }

    fn is_test_bypass_host(&self, raw_host: &str) -> bool {
        if !self.allow_insecure_for_tests {
            return false;
        }
        let normalized = raw_host.trim().trim_end_matches('.').to_ascii_lowercase();
        let host_for_ip = normalized
            .strip_prefix('[')
            .and_then(|s| s.strip_suffix(']'))
            .unwrap_or(&normalized);
        self.allowed_insecure_hosts.iter().any(|allowed| {
            host_matches_allowed(&normalized, allowed)
                || host_matches_allowed(host_for_ip, allowed)
        })
    }
}

impl Resolve for SafeDnsResolver {
    fn resolve(&self, name: Name) -> Resolving {
        let host = name.as_str().to_string();
        let bypass = self.is_test_bypass_host(&host);
        Box::pin(async move {
            let normalized = host.trim().trim_end_matches('.').to_ascii_lowercase();
            if !bypass && (normalized == "localhost" || normalized.ends_with(".localhost")) {
                return Err(Box::new(io::Error::new(
                    io::ErrorKind::PermissionDenied,
                    "禁止访问本机或内网地址",
                )) as Box<dyn std::error::Error + Send + Sync>);
            }
            let addrs: Vec<SocketAddr> = tokio::net::lookup_host((host.as_str(), 0))
                .await
                .map_err(|err| Box::new(err) as Box<dyn std::error::Error + Send + Sync>)?
                .collect();
            if addrs.is_empty() {
                return Err(Box::new(io::Error::new(
                    io::ErrorKind::NotFound,
                    "DNS 未返回任何有效地址",
                )) as Box<dyn std::error::Error + Send + Sync>);
            }
            if !bypass && addrs.iter().any(|addr| is_forbidden_ip(addr.ip())) {
                return Err(Box::new(io::Error::new(
                    io::ErrorKind::PermissionDenied,
                    "禁止访问本机或内网地址",
                )) as Box<dyn std::error::Error + Send + Sync>);
            }
            let iter: Addrs = Box::new(addrs.into_iter());
            Ok(iter)
        })
    }
}

fn validate_image_content_type(raw: Option<&str>) -> Option<String> {
    let mime = raw?.split(';').next()?.trim().to_ascii_lowercase();
    if !mime.starts_with("image/") || mime.contains("svg") {
        return None;
    }
    Some(mime)
}

pub(crate) async fn validate_image_target(
    state: &AppState,
    url: &Url,
    require_hdslb_allowlist: bool,
) -> Result<(), Response> {
    let raw_host = url
        .host_str()
        .unwrap_or("")
        .trim_end_matches('.')
        .to_ascii_lowercase();
    let host_for_ip = raw_host
        .strip_prefix('[')
        .and_then(|s| s.strip_suffix(']'))
        .unwrap_or(&raw_host);

    let is_hdslb = raw_host == "hdslb.com" || raw_host.ends_with(".hdslb.com");
    let is_test_allowed = state
        .img_proxy_allowed_hosts
        .iter()
        .any(|allowed| host_matches_allowed(&raw_host, allowed) || host_matches_allowed(host_for_ip, allowed));
    let bypass_for_test = state.img_proxy_allow_insecure_for_tests && is_test_allowed;

    if require_hdslb_allowlist && !is_hdslb && !is_test_allowed {
        return Err(error_response(StatusCode::FORBIDDEN, "不允许代理该图片域名"));
    }

    // 生产环境下 /api/img_proxy、/api/cover/{id} 与外部媒体代理一律强制 HTTPS（CD-03）。
    if url.scheme() != "https" && !bypass_for_test {
        return Err(error_response(
            StatusCode::FORBIDDEN,
            "仅允许 HTTPS 代理链接",
        ));
    }

    if !bypass_for_test {
        if raw_host == "localhost" || raw_host.ends_with(".localhost") {
            return Err(error_response(
                StatusCode::FORBIDDEN,
                "禁止访问本机或内网地址",
            ));
        }
        if let Ok(ip) = host_for_ip.parse::<IpAddr>() {
            if is_forbidden_ip(ip) {
                return Err(error_response(
                    StatusCode::FORBIDDEN,
                    "禁止访问本机或内网地址",
                ));
            }
        } else {
            let port = url.port_or_known_default().unwrap_or(443);
            let addrs = tokio::net::lookup_host((host_for_ip, port))
                .await
                .map_err(|_| StatusCode::BAD_GATEWAY.into_response())?;
            let mut resolved_any = false;
            for addr in addrs {
                resolved_any = true;
                if is_forbidden_ip(addr.ip()) {
                    return Err(error_response(
                        StatusCode::FORBIDDEN,
                        "禁止访问本机或内网地址",
                    ));
                }
            }
            if !resolved_any {
                return Err(StatusCode::BAD_GATEWAY.into_response());
            }
        }
    }
    Ok(())
}

/// 校验外部媒体代理目标（`ytdlp` `directUrl` 与每跳重定向目标）：强制 HTTPS + 非私网 IP（`CD-03`）。
pub(crate) async fn validate_external_media_target(
    state: &AppState,
    url: &Url,
) -> Result<(), Response> {
    validate_image_target(state, url, false).await
}

/// 针对 `HEAD /api/cover/{id}` 的未命中快速探测：不下载正文、不写盘，仅验证目标并透传响应头（`CD-16(b)`）。
pub(crate) async fn head_safe_image(
    state: &AppState,
    url: &Url,
    require_hdslb_allowlist: bool,
) -> Result<(String, Option<String>), Response> {
    validate_image_target(state, url, require_hdslb_allowlist).await?;

    let request = state
        .image_http
        .head(url.as_str())
        .header(reqwest::header::USER_AGENT, BILI_USER_AGENT)
        .header(reqwest::header::REFERER, BILI_REFERER)
        .header(reqwest::header::ORIGIN, BILI_ORIGIN)
        .header(reqwest::header::ACCEPT_ENCODING, "identity");
    let response = request
        .send()
        .await
        .map_err(|_| StatusCode::BAD_GATEWAY.into_response())?;
    let status = response.status();
    if status.is_redirection() {
        return Err(error_response(StatusCode::FORBIDDEN, "禁止图片代理重定向"));
    }
    if status.as_u16() != 200 {
        return Err(StatusCode::from_u16(status.as_u16())
            .map(|code| code.into_response())
            .unwrap_or_else(|_| StatusCode::BAD_GATEWAY.into_response()));
    }

    let raw_content_type = response
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok());
    let Some(content_type) = validate_image_content_type(raw_content_type) else {
        return Err(error_response(
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            "上游响应不是有效的图片类型",
        ));
    };

    let content_length = response
        .headers()
        .get(reqwest::header::CONTENT_LENGTH)
        .and_then(|value| value.to_str().ok())
        .map(|text| text.trim().to_string())
        .filter(|text| !text.is_empty());
    if let Some(len) = content_length.as_deref().and_then(|t| t.parse::<u64>().ok()) {
        if len > MAX_IMAGE_PROXY_BYTES as u64 {
            return Err(error_response(
                StatusCode::PAYLOAD_TOO_LARGE,
                "图片体积超过 10 MB 限制",
            ));
        }
    }

    Ok((content_type, content_length))
}

/// 安全拉取上游图片（防 SSRF、禁重定向、15s 超时、10 MB 上限与 `image/*` 严格校验）。
pub(crate) async fn fetch_safe_image(
    state: &AppState,
    url: &Url,
    require_hdslb_allowlist: bool,
) -> Result<(Vec<u8>, String), Response> {
    validate_image_target(state, url, require_hdslb_allowlist).await?;

    let request = state
        .image_http
        .get(url.as_str())
        .header(reqwest::header::USER_AGENT, BILI_USER_AGENT)
        .header(reqwest::header::REFERER, BILI_REFERER)
        .header(reqwest::header::ORIGIN, BILI_ORIGIN)
        .header(reqwest::header::ACCEPT_ENCODING, "identity");
    let response = request
        .send()
        .await
        .map_err(|_| StatusCode::BAD_GATEWAY.into_response())?;
    let status = response.status();
    if status.is_redirection() {
        return Err(error_response(StatusCode::FORBIDDEN, "禁止图片代理重定向"));
    }
    if status.as_u16() != 200 {
        return Err(StatusCode::from_u16(status.as_u16())
            .map(|code| code.into_response())
            .unwrap_or_else(|_| StatusCode::BAD_GATEWAY.into_response()));
    }

    let raw_content_type = response
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok());
    let Some(content_type) = validate_image_content_type(raw_content_type) else {
        return Err(error_response(
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            "上游响应不是有效的图片类型",
        ));
    };

    if let Some(content_length) = response
        .headers()
        .get(reqwest::header::CONTENT_LENGTH)
        .and_then(|value| value.to_str().ok())
        .and_then(|text| text.trim().parse::<u64>().ok())
    {
        if content_length > MAX_IMAGE_PROXY_BYTES as u64 {
            return Err(error_response(
                StatusCode::PAYLOAD_TOO_LARGE,
                "图片体积超过 10 MB 限制",
            ));
        }
    }

    let mut body = Vec::new();
    let mut stream = response.bytes_stream();
    while let Some(chunk) = stream.next().await {
        let chunk = chunk.map_err(|_| StatusCode::BAD_GATEWAY.into_response())?;
        if body.len().saturating_add(chunk.len()) > MAX_IMAGE_PROXY_BYTES {
            return Err(error_response(
                StatusCode::PAYLOAD_TOO_LARGE,
                "图片体积超过 10 MB 限制",
            ));
        }
        body.extend_from_slice(&chunk);
    }

    Ok((body, content_type))
}

/// `GET /api/img_proxy`：默认仅允许 `https` + `hdslb.com`/`*.hdslb.com`，防 SSRF/XSS/OOM。
pub(crate) async fn img_proxy(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let raw = params
        .get("url")
        .map(|value| value.trim())
        .unwrap_or_default();
    if raw.is_empty() {
        return error_response(StatusCode::BAD_REQUEST, "缺少 url 参数");
    }
    let Some(url) = validate_http_url(raw) else {
        return error_response(StatusCode::BAD_REQUEST, "无效的图片链接");
    };
    let (bytes, content_type) = match fetch_safe_image(&state, &url, true).await {
        Ok(result) => result,
        Err(response) => return response,
    };
    let mut output = Response::new(axum::body::Body::from(bytes));
    let headers = output.headers_mut();
    headers.insert(
        header::CONTENT_TYPE,
        HeaderValue::from_str(&content_type)
            .unwrap_or_else(|_| HeaderValue::from_static("image/jpeg")),
    );
    headers.insert(
        HeaderName::from_static("x-content-type-options"),
        HeaderValue::from_static("nosniff"),
    );
    headers.insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("public, max-age=86400"),
    );
    output
}

/// `POST /api/open_external`：校验 `http`/`https` + 非空 host 后调用打开器。
pub(crate) async fn open_external(
    State(state): State<Arc<AppState>>,
    body: axum::body::Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let url = string_field(&map, "url")
        .unwrap_or_default()
        .trim()
        .to_string();
    if validate_http_url(&url).is_none() {
        return error_response(StatusCode::BAD_REQUEST, "无效的外部链接");
    }
    match state.external_opener.open(&url) {
        Ok(()) => json_response(json!({ "ok": true })),
        Err(err) => error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err)),
    }
}

fn value_to_duration(value: Option<&Value>) -> i64 {
    match value {
        Some(Value::Number(number)) => number.as_f64().map(|v| v.trunc() as i64).unwrap_or(0),
        Some(Value::String(text)) => text.trim().parse::<i64>().unwrap_or(0),
        _ => 0,
    }
}

/// 校验外部 `yt-dlp` 路径（`CD-06` / `DEC-4`）：
/// 仅允许本地非 UNC 绝对路径，拒绝 `.bat`/`.cmd` 与目录穿越，要求主文件名为 `yt-dlp`（忽略大小写；Windows 仅允许 `.exe`）。
pub(crate) fn validate_ytdlp_executable(path: &Path) -> Result<PathBuf, YtdlpError> {
    let raw = path.to_string_lossy();
    if raw.trim().is_empty() || raw.contains('\0') || raw.chars().any(|ch| ch.is_control()) {
        return Err(YtdlpError::Failed("yt-dlp 路径包含非法控制字符".to_string()));
    }
    if raw.starts_with(r"\\") || raw.starts_with("//") {
        return Err(YtdlpError::Failed(
            "安全限制：禁止配置 UNC 或网络共享路径作为 yt-dlp 可执行文件".to_string(),
        ));
    }
    if !path.is_absolute() {
        return Err(YtdlpError::Failed(
            "安全限制：yt-dlp 路径必须是本地绝对路径".to_string(),
        ));
    }
    for component in path.components() {
        match component {
            Component::ParentDir => {
                return Err(YtdlpError::Failed(
                    "安全限制：yt-dlp 路径禁止包含目录穿越片段 `..`".to_string(),
                ));
            }
            #[cfg(windows)]
            Component::Prefix(prefix) => {
                use std::path::Prefix;
                if !matches!(prefix.kind(), Prefix::Disk(_)) {
                    return Err(YtdlpError::Failed(
                        "安全限制：禁止配置 UNC、设备或非本地盘符路径作为 yt-dlp 可执行文件"
                            .to_string(),
                    ));
                }
            }
            _ => {}
        }
    }

    let extension = path
        .extension()
        .and_then(|ext| ext.to_str())
        .map(str::to_ascii_lowercase)
        .unwrap_or_default();
    if matches!(extension.as_str(), "cmd" | "bat") {
        return Err(YtdlpError::Failed(
            "安全限制：禁止通过 cmd 执行 .bat/.cmd 脚本，请配置 yt-dlp 可执行文件".to_string(),
        ));
    }

    #[cfg(target_os = "windows")]
    {
        if extension != "exe" {
            return Err(YtdlpError::Failed(
                "安全限制：Windows 仅允许配置 yt-dlp.exe 可执行文件".to_string(),
            ));
        }
    }

    let stem = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("");
    if !stem.eq_ignore_ascii_case("yt-dlp") {
        return Err(YtdlpError::Failed(
            "安全限制：仅允许配置名为 yt-dlp（Windows 为 yt-dlp.exe）的可执行文件".to_string(),
        ));
    }

    if !path.is_file() {
        return Err(YtdlpError::Unavailable);
    }

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let Ok(meta) = std::fs::metadata(path) else {
            return Err(YtdlpError::Unavailable);
        };
        if (meta.permissions().mode() & 0o111) == 0 {
            return Err(YtdlpError::Failed("配置的路径不具备可执行权限".to_string()));
        }
    }
    Ok(path.to_path_buf())
}

/// 在 `PATCH /api/settings` 写入前校验 `ytDlpPath`（`CD-06`）：
/// 空串视为清除；非空路径必须通过本地绝对路径 + 非 UNC + `yt-dlp` 文件名校验且文件存在。
pub(crate) fn validate_ytdlp_setting_path(raw: &str) -> Result<Option<PathBuf>, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    match validate_ytdlp_executable(Path::new(trimmed)) {
        Ok(valid) => Ok(Some(valid)),
        Err(YtdlpError::Unavailable) => {
            Err("配置的 yt-dlp 可执行文件不存在或不是普通文件".to_string())
        }
        Err(YtdlpError::Failed(message)) => Err(message),
    }
}

/// 解析当前有效的 `yt-dlp` 路径：优先读取 `Settings.extra["ytDlpPath"]`，再回退 `ServerConfig.yt_dlp_path`（`C-P2-3`）。
pub(crate) fn resolve_configured_ytdlp(state: &AppState) -> Result<PathBuf, YtdlpError> {
    let dynamic_path = {
        let store = lock_unpoison(&state.store);
        store
            .settings()
            .extra
            .get("ytDlpPath")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(PathBuf::from)
    };
    if let Some(path) = dynamic_path {
        return validate_ytdlp_executable(&path);
    }
    match state.yt_dlp_path.as_deref() {
        Some(path) => validate_ytdlp_executable(path),
        None => Err(YtdlpError::Unavailable),
    }
}

/// 判断当前是否已配置合法可用的 `yt-dlp` 可执行文件（供 `/api/health` `capabilities.ytDlpConfigured` 使用）。
pub(crate) fn is_ytdlp_configured(state: &AppState) -> bool {
    resolve_configured_ytdlp(state).is_ok()
}

/// 从 `yt-dlp --dump-single-json` 输出中提取音频直链：优先 `url`，回退 `requested_formats[].url`（`BW-031`）。
pub(crate) fn ytdlp_direct_url_from_output(info: &Value) -> String {
    if let Some(url) = info.get("url").and_then(Value::as_str) {
        if !url.trim().is_empty() {
            return url.to_string();
        }
    }
    if let Some(formats) = info.get("requested_formats").and_then(Value::as_array) {
        for format in formats {
            if let Some(url) = format.get("url").and_then(Value::as_str) {
                if !url.trim().is_empty() {
                    return url.to_string();
                }
            }
        }
    }
    String::new()
}

/// 调用外部 `yt-dlp --dump-single-json` 解析非 B 站链接（禁止通过 `cmd /C` 执行 `.bat/.cmd`，
/// 强制 `kill_on_drop(true)` 与超时控制，优先读取动态设置 `Settings.extra["ytDlpPath"]`）。
pub(crate) async fn resolve_via_ytdlp(
    state: &Arc<AppState>,
    url: &str,
) -> Result<Value, YtdlpError> {
    if validate_http_url(url).is_none() {
        return Err(YtdlpError::Failed("无效的外部链接".to_string()));
    }
    let path = resolve_configured_ytdlp(state)?;
    let mut command = tokio::process::Command::new(&path);
    #[cfg(target_os = "windows")]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        command.creation_flags(CREATE_NO_WINDOW);
    }
    command
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(true)
        .args([
            "--dump-single-json",
            "--skip-download",
            "--no-playlist",
            "--no-warnings",
            "-f",
            "bestaudio[ext=m4a]/bestaudio/best",
            "--",
            url,
        ]);
    let child = command
        .spawn()
        .map_err(|err| YtdlpError::Failed(format!("无法启动 yt-dlp：{err}")))?;
    let output = match tokio::time::timeout(state.yt_dlp_timeout, child.wait_with_output()).await {
        Ok(Ok(output)) => output,
        Ok(Err(err)) => return Err(YtdlpError::Failed(format!("等待 yt-dlp 输出失败：{err}"))),
        Err(_) => {
            return Err(YtdlpError::Failed(
                "yt-dlp 执行超时，已自动终止".to_string(),
            ))
        }
    };
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
        let message = if stderr.is_empty() {
            format!("yt-dlp 退出码 {}", output.status)
        } else {
            stderr
        };
        return Err(YtdlpError::Failed(message));
    }
    let stdout = String::from_utf8_lossy(&output.stdout);
    let info: Value = serde_json::from_str(stdout.trim())
        .map_err(|err| YtdlpError::Failed(format!("yt-dlp 输出解析失败：{err}")))?;
    let title = info
        .get("title")
        .and_then(Value::as_str)
        .filter(|value| !value.is_empty())
        .unwrap_or("Untitled Track")
        .to_string();
    let artist = info
        .get("uploader")
        .and_then(Value::as_str)
        .or_else(|| info.get("channel").and_then(Value::as_str))
        .filter(|value| !value.is_empty())
        .unwrap_or("Unknown")
        .to_string();
    let cover = info
        .get("thumbnail")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let duration = value_to_duration(info.get("duration"));
    let direct = ytdlp_direct_url_from_output(&info);
    Ok(json!({
        "title": title,
        "artist": artist,
        "cover": cover,
        "isMultiPart": false,
        "items": [{
            "source": "ytdlp",
            "title": title,
            "artist": artist,
            "cover": cover,
            "duration": duration,
            "sourceUrl": url,
            "directUrl": direct,
        }],
    }))
}

/// 为批量解析中唯一的单视频结果找回原始 token 上的 `?p=` 页码（`requestedPage`）。
async fn requested_page_for_batch_item(
    state: &Arc<AppState>,
    batch_inputs: &[String],
    bvid: &str,
) -> Option<i64> {
    for token in batch_inputs {
        let parsed = state.bili.extract_bvid_and_page(token).await;
        if parsed.bvid.as_deref() == Some(bvid) {
            return parsed.page;
        }
    }
    None
}

/// `POST /api/resolve`：解析 B 站单视频/多 P/合集/收藏夹/系列/批量多链接，非 B 站链接走可选 `yt-dlp`。
pub(crate) async fn resolve(
    State(state): State<Arc<AppState>>,
    body: axum::body::Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let raw = string_field(&map, "input")
        .unwrap_or_default()
        .trim()
        .to_string();
    if raw.is_empty() {
        return error_response(StatusCode::BAD_REQUEST, "请粘贴 B 站视频链接或 BV 号");
    }
    let effective = state.effective_settings();

    // 1. 合集 / 收藏夹 / 系列列表链接（如 space.bilibili.com/.../favlist?fid=...&ctype=21 或 collectiondetail?sid=...）
    if let Some(col_ref) = state.bili.extract_collection_ref(&raw).await {
        return match state.bili.resolve_collection_ref(&col_ref, &effective).await {
            Ok(result) => match serde_json::to_value(result) {
                Ok(mut value) => {
                    if let Value::Object(object) = &mut value {
                        object.insert("requestedPage".to_string(), Value::Null);
                    }
                    json_response(value)
                }
                Err(err) => error_response(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    format!("序列化合集解析结果失败：{err}"),
                ),
            },
            Err(CoreError::InvalidArgument(message)) => {
                error_response(StatusCode::BAD_REQUEST, message)
            }
            Err(err) => error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err)),
        };
    }

    // 2. 批量多行 / 多条视频链接或 BV 号输入
    let batch_inputs = biliwave_core::extract_batch_video_inputs(&raw);
    if batch_inputs.len() >= 2 {
        return match state
            .bili
            .resolve_batch_inputs(&batch_inputs, &effective)
            .await
        {
            Ok(result) => {
                // 多条 token 最终仅成功对应 1 条单视频：回退单视频完整结果（含 requestedPage 与 season），
                // 不能包裹成「批量导入（共 1 首曲目）」。
                if result.items.len() == 1 && result.items[0].collection_id.is_none() {
                    let fallback_item = &result.items[0];
                    let requested_page = requested_page_for_batch_item(
                        &state,
                        &batch_inputs,
                        &fallback_item.bvid,
                    )
                    .await;
                    if let Ok(single) = state
                        .bili
                        .resolve_view(Some(&fallback_item.bvid), None, &effective)
                        .await
                    {
                        return match serde_json::to_value(single) {
                            Ok(mut value) => {
                                if let Value::Object(object) = &mut value {
                                    object.insert(
                                        "requestedPage".to_string(),
                                        requested_page.map(Value::from).unwrap_or(Value::Null),
                                    );
                                }
                                json_response(value)
                            }
                            Err(err) => error_response(
                                StatusCode::INTERNAL_SERVER_ERROR,
                                format!("序列化解析结果失败：{err}"),
                            ),
                        };
                    }
                }
                match serde_json::to_value(result) {
                    Ok(mut value) => {
                        if let Value::Object(object) = &mut value {
                            object.insert("requestedPage".to_string(), Value::Null);
                        }
                        json_response(value)
                    }
                    Err(err) => error_response(
                        StatusCode::INTERNAL_SERVER_ERROR,
                        format!("序列化批量解析结果失败：{err}"),
                    ),
                }
            }
            Err(CoreError::InvalidArgument(message)) => {
                error_response(StatusCode::BAD_REQUEST, message)
            }
            Err(err) => error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err)),
        };
    }

    // 3. 单个 B 站视频 / 多 P 视频（含自动探测所属 ugc_season 合集）
    let parsed = state.bili.extract_bvid_and_page(&raw).await;
    if parsed.bvid.is_some() || parsed.aid.is_some() {
        return match state
            .bili
            .resolve_view(parsed.bvid.as_deref(), parsed.aid, &effective)
            .await
        {
            Ok(result) => match serde_json::to_value(result) {
                Ok(mut value) => {
                    if let Value::Object(object) = &mut value {
                        object.insert(
                            "requestedPage".to_string(),
                            parsed
                                .page
                                .map(Value::from)
                                .unwrap_or(Value::Null),
                        );
                    }
                    json_response(value)
                }
                Err(err) => error_response(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    format!("序列化解析结果失败：{err}"),
                ),
            },
            Err(err) => error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err)),
        };
    }
    if let Some(url) = parsed.url {
        return match resolve_via_ytdlp(&state, &url).await {
            Ok(value) => json_response(value),
            Err(YtdlpError::Unavailable) => error_response(
                StatusCode::BAD_REQUEST,
                "非 B 站链接需要配置外部 yt-dlp 支持",
            ),
            Err(YtdlpError::Failed(message)) => {
                error_response(StatusCode::BAD_REQUEST, format!("解析链接失败：{message}"))
            }
        };
    }
    error_response(
        StatusCode::BAD_REQUEST,
        "未识别到有效的 B 站 BV 号或视频链接",
    )
}

/// `GET /api/fav/folders`：读取登录用户的收藏夹目录；传 `?include_collected=1` 时同步返回「我追的合集/收藏夹」。
pub(crate) async fn fav_folders(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let effective = state.effective_settings();
    let include_collected = params
        .get("include_collected")
        .map(|v| matches!(v.trim(), "1" | "true" | "yes"))
        .unwrap_or(false);

    if !include_collected {
        return match state.bili.fetch_fav_folders(&effective).await {
            Ok(folders) => json_response(json!({ "folders": folders })),
            Err(err) => {
                let status = match &err {
                    CoreError::Unauthorized(_) => StatusCode::UNAUTHORIZED,
                    CoreError::Upstream(_) => StatusCode::BAD_GATEWAY,
                    _ => StatusCode::INTERNAL_SERVER_ERROR,
                };
                error_response(status, core_error_message(&err))
            }
        };
    }

    let (created_res, collected_res) = tokio::join!(
        state.bili.fetch_fav_folders(&effective),
        state.bili.fetch_collected_fav_folders(&effective),
    );
    match created_res {
        Ok(folders) => {
            let collected = collected_res.unwrap_or_default();
            json_response(json!({
                "folders": folders,
                "collectedFolders": collected,
            }))
        }
        Err(err) => {
            // 若自建收藏夹拉取失败但订阅合集成功，仍返回订阅合集而不整体报错。
            if let Ok(collected) = collected_res {
                if !collected.is_empty() {
                    return json_response(json!({
                        "folders": Vec::<biliwave_core::FavFolder>::new(),
                        "collectedFolders": collected,
                    }));
                }
            }
            let status = match &err {
                CoreError::Unauthorized(_) => StatusCode::UNAUTHORIZED,
                CoreError::Upstream(_) => StatusCode::BAD_GATEWAY,
                _ => StatusCode::INTERNAL_SERVER_ERROR,
            };
            error_response(status, core_error_message(&err))
        }
    }
}

/// `GET /api/fav/items`：读取收藏夹或订阅合集内容分页（支持 `kind=season`、`mid` 与 `all=1` 全量拉取）。
pub(crate) async fn fav_items(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let Some(media_id) = query_string(&params, "media_id") else {
        return error_response(StatusCode::BAD_REQUEST, "缺少 media_id");
    };
    let kind = params
        .get("kind")
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .unwrap_or("created");
    let upper_mid = params
        .get("mid")
        .and_then(|s| s.trim().parse::<i64>().ok())
        .filter(|v| *v > 0);
    let fetch_all = params
        .get("all")
        .map(|v| matches!(v.trim(), "1" | "true" | "yes"))
        .unwrap_or(false);
    let page = query_i64(&params, "page", 1).max(1);
    let effective = state.effective_settings();

    let outcome: Result<biliwave_core::CollectionItemsPage, CoreError> = if fetch_all {
        // BW-055：全量拉取透出可选 `truncated` 字段（分页截断/部分失败状态）。
        state
            .bili
            .fetch_all_collection_items_page(media_id, kind, upper_mid, &effective)
            .await
    } else if kind.eq_ignore_ascii_case("season") {
        state
            .bili
            .fetch_season_items(media_id, upper_mid, page, &effective)
            .await
            .map(Into::into)
    } else {
        state
            .bili
            .fetch_fav_items(media_id, page, &effective)
            .await
            .map(Into::into)
    };

    match outcome {
        Ok(result) => match serde_json::to_value(result) {
            Ok(value) => json_response(value),
            Err(err) => error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("序列化收藏夹内容失败：{err}"),
            ),
        },
        Err(CoreError::InvalidArgument(message)) => {
            error_response(StatusCode::BAD_REQUEST, message)
        }
        Err(CoreError::Upstream(message)) => error_response(StatusCode::BAD_GATEWAY, message),
        Err(err) => core_error_response(&err),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn expanded_forbidden_ip_blocks_reserved_nat64_compat_and_allows_public() {
        for forbidden in [
            "0.0.0.0",
            "0.1.2.3",
            "10.0.0.1",
            "100.64.0.1",
            "127.0.0.1",
            "169.254.169.254",
            "172.16.0.1",
            "192.0.0.1",
            "192.168.1.1",
            "198.18.0.1",
            "198.19.255.254",
            "240.0.0.1",
            "255.255.255.255",
            "::",
            "::1",
            "::127.0.0.1",
            "::ffff:127.0.0.1",
            "::ffff:169.254.169.254",
            "64:ff9b::1",
            "64:ff9b::7f00:1",
            "fc00::1",
            "fe80::1",
            "fec0::1",
            "2001:db8::1",
        ] {
            let ip: IpAddr = forbidden.parse().unwrap();
            assert!(is_forbidden_ip(ip), "expected forbidden IP: {forbidden}");
        }

        for allowed in ["1.1.1.1", "8.8.8.8", "93.184.216.34", "2606:4700::1111"] {
            let ip: IpAddr = allowed.parse().unwrap();
            assert!(!is_forbidden_ip(ip), "expected allowed public IP: {allowed}");
        }
    }
}
