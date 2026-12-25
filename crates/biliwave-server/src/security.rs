//! 本地服务安全中间件：会话令牌鉴权与收紧的同源 CORS 白名单（ADR-003）。

use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderMap, HeaderName, HeaderValue, Method, Request, StatusCode};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use axum::Json;
use biliwave_core::hmac_sha256_hex;
use serde_json::json;

use crate::state::AppState;
use crate::token::SessionToken;

/// 作用域媒体流令牌默认有效期（10 分钟，`CD-15`）。
pub const DEFAULT_MEDIA_TOKEN_TTL_SECS: u64 = 600;
const MEDIA_TOKEN_PREFIX: &str = "m1";

/// 会话令牌请求头名（小写匹配，HTTP 头名大小写不敏感）。
pub(crate) const TOKEN_HEADER: &str = "x-biliwave-token";
/// 媒体流同源会话 Cookie 名。
pub(crate) const TOKEN_COOKIE: &str = "biliwave_token";
/// 媒体流令牌查询参数名。
pub(crate) const TOKEN_QUERY: &str = "token";
/// 允许跨域携带的请求头列表。
pub(crate) const CORS_ALLOW_HEADERS: &str = "Content-Type, X-BiliWave-Token, Range";
/// 允许的跨域方法列表。
pub(crate) const CORS_ALLOW_METHODS: &str = "GET, POST, PATCH, DELETE, OPTIONS";

fn json_error(status: StatusCode, message: &str) -> Response {
    (status, Json(json!({ "error": message }))).into_response()
}

/// 全路由安全中间件：处理 CORS 预检、`/api/*` 令牌鉴权与响应 CORS 头。
pub(crate) async fn security_middleware(
    State(state): State<Arc<AppState>>,
    req: Request<Body>,
    next: Next,
) -> Response {
    let path = req.uri().path();
    let is_cover = path == "/api/img_proxy" || path.starts_with("/api/cover/");
    let mut response = handle_request(state, req, next).await;
    // 普通图片与匿名 CORS 请求共用 URL，连无 Origin 的响应也必须分开缓存。
    let headers = response.headers_mut();
    if is_cover || headers.contains_key(header::ACCESS_CONTROL_ALLOW_ORIGIN) {
        headers.append(header::VARY, HeaderValue::from_static("Origin"));
    }
    response
}

async fn handle_request(state: Arc<AppState>, req: Request<Body>, next: Next) -> Response {
    let has_origin_header = req.headers().contains_key(header::ORIGIN);
    let origin = req
        .headers()
        .get(header::ORIGIN)
        .and_then(|value| value.to_str().ok())
        .map(str::to_string);
    let origin_allowed = origin
        .as_deref()
        .map(|candidate| state.allowed_origins.iter().any(|allowed| allowed == candidate))
        .unwrap_or(false);
    let method = req.method().clone();
    let path = req.uri().path().to_string();

    if method == Method::OPTIONS {
        let Some(origin_value) = origin.as_deref() else {
            return StatusCode::NOT_FOUND.into_response();
        };
        if !origin_allowed {
            // 非法外部 Origin 不返回任何 Access-Control-Allow-* 头，预检直接 403。
            return json_error(StatusCode::FORBIDDEN, "非法跨域来源");
        }
        let mut response = StatusCode::NO_CONTENT.into_response();
        apply_cors_headers(response.headers_mut(), origin_value, true);
        return response;
    }

    // 防 CSRF：对写请求（POST/PATCH/PUT/DELETE 等）若携带 Origin 头，仅放行白名单回环/tauri.localhost 源。
    let is_write_method = !matches!(method, Method::GET | Method::HEAD | Method::OPTIONS);
    if is_write_method && has_origin_header && !origin_allowed {
        return json_error(StatusCode::FORBIDDEN, "非法跨域来源");
    }

    let is_api = path == "/api" || path.starts_with("/api/");
    if is_api && state.auth_required {
        let query = req.uri().query();
        if !request_authorized(&state, &method, &path, req.headers(), query) {
            let mut response = json_error(StatusCode::UNAUTHORIZED, "未授权的本地会话请求");
            if origin_allowed {
                apply_cors_headers(
                    response.headers_mut(),
                    origin.as_deref().unwrap_or_default(),
                    false,
                );
            }
            return response;
        }
    }

    let mut response = next.run(req).await;
    if origin_allowed {
        apply_cors_headers(
            response.headers_mut(),
            origin.as_deref().unwrap_or_default(),
            false,
        );
    }
    response
}

fn apply_cors_headers(headers: &mut HeaderMap, origin: &str, preflight: bool) {
    let Ok(origin_value) = HeaderValue::from_str(origin) else {
        return;
    };
    headers.insert(
        HeaderName::from_static("access-control-allow-origin"),
        origin_value,
    );
    headers.insert(
        HeaderName::from_static("access-control-allow-credentials"),
        HeaderValue::from_static("true"),
    );
    headers.insert(
        HeaderName::from_static("access-control-allow-headers"),
        HeaderValue::from_static(CORS_ALLOW_HEADERS),
    );
    headers.insert(
        HeaderName::from_static("access-control-allow-methods"),
        HeaderValue::from_static(CORS_ALLOW_METHODS),
    );
    if preflight {
        headers.insert(
            HeaderName::from_static("access-control-max-age"),
            HeaderValue::from_static("600"),
        );
    }
}

/// 判断指定 `(method, path)` 是否允许通过 `?token=<hex>` 查询参数鉴权（ADR-003 / `C-P1-4`）。
///
/// 仅放行首页与媒体/封面/图片代理的 `GET`/`HEAD` 路由，严禁写接口与普通 JSON 查询路由接受 URL 令牌。
pub(crate) fn query_token_allowed_for_route(method: &Method, path: &str) -> bool {
    if !matches!(*method, Method::GET | Method::HEAD) {
        return false;
    }
    path == "/"
        || path == "/api/img_proxy"
        || path.starts_with("/api/stream/")
        || path.starts_with("/api/video_stream/")
        || path.starts_with("/api/cover/")
}

fn unix_now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn constant_time_str_eq(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for i in 0..ab.len() {
        diff |= ab[i] ^ bb[i];
    }
    diff == 0
}

/// 签发绑定单个媒体路由路径与截止时间戳的短效 HMAC-SHA256 令牌（`CD-15` / ADR-003）。
///
/// 格式：`m1.<exp_unix_secs>.<64-hex-hmac>`，仅可用于指定 `path` 且在 `exp_unix_secs` 前有效。
pub fn issue_media_token_at(token: &SessionToken, path: &str, exp_unix_secs: u64) -> String {
    let payload = format!("media|v1|{path}|{exp_unix_secs}");
    let sig = hmac_sha256_hex(token.as_bytes(), payload.as_bytes());
    format!("{MEDIA_TOKEN_PREFIX}.{exp_unix_secs}.{sig}")
}

/// 签发有效期为 `ttl_secs` 秒的作用域媒体令牌。
pub fn issue_media_token(token: &SessionToken, path: &str, ttl_secs: u64) -> String {
    let exp = unix_now_secs().saturating_add(ttl_secs);
    issue_media_token_at(token, path, exp)
}

/// 校验作用域媒体令牌：校验格式、路径绑定、未过期与常量时间 HMAC 签名。
pub fn verify_media_token_at(
    token: &SessionToken,
    path: &str,
    candidate: &str,
    now_unix_secs: u64,
) -> bool {
    let mut parts = candidate.split('.');
    let Some(prefix) = parts.next() else {
        return false;
    };
    let Some(exp_str) = parts.next() else {
        return false;
    };
    let Some(sig) = parts.next() else {
        return false;
    };
    if parts.next().is_some() || prefix != MEDIA_TOKEN_PREFIX || sig.len() != 64 {
        return false;
    }
    let Ok(exp) = exp_str.parse::<u64>() else {
        return false;
    };
    if exp < now_unix_secs {
        return false;
    }
    let payload = format!("media|v1|{path}|{exp}");
    let expected = hmac_sha256_hex(token.as_bytes(), payload.as_bytes());
    constant_time_str_eq(&sig.to_ascii_lowercase(), &expected)
}

/// 以当前系统时间校验作用域媒体令牌。
pub fn verify_media_token(token: &SessionToken, path: &str, candidate: &str) -> bool {
    verify_media_token_at(token, path, candidate, unix_now_secs())
}

/// 判断请求是否携带合法会话令牌。
///
/// 按以下顺序检查，任一命中即通过：
/// 1. `X-BiliWave-Token` 请求头；
/// 2. 同源 `Cookie` 中的 `biliwave_token=<hex>`；
/// 3. 查询参数 `?token=<scoped_media_token_or_hex>`（**仅限**媒体流/视频流/封面/图片代理/首页 `GET` 路由；
///    支持短效 HMAC 作用域媒体令牌 `m1.<exp>.<hmac>`，同时向后兼容既有主令牌查询参数）。
pub(crate) fn request_authorized(
    state: &AppState,
    method: &Method,
    path: &str,
    headers: &HeaderMap,
    query: Option<&str>,
) -> bool {
    // 1. 会话令牌请求头
    if let Some(value) = headers
        .get(TOKEN_HEADER)
        .and_then(|value| value.to_str().ok())
    {
        if state.session_token.matches_header(Some(value)) {
            return true;
        }
    }

    // 2. 同源 Cookie
    for value in headers.get_all(header::COOKIE).iter() {
        let Ok(text) = value.to_str() else {
            continue;
        };
        for part in text.split(';') {
            if let Some((name, candidate)) = part.trim().split_once('=') {
                if name.trim() == TOKEN_COOKIE
                    && state.session_token.matches_header(Some(candidate.trim()))
                {
                    return true;
                }
            }
        }
    }

    // 3. 查询参数 ?token=...（仅限媒体/封面/图片代理/首页 GET 路由）
    if query_token_allowed_for_route(method, path) {
        if let Some(query) = query {
            if let Some(candidate) = query_param(query, TOKEN_QUERY) {
                let trimmed = candidate.trim();
                if verify_media_token(&state.session_token, path, trimmed) {
                    return true;
                }
                // BW-025：Tauri 生产模式关闭主 SessionToken 的查询参数回退，仅接受 m1. 短效令牌。
                if state.allow_query_session_token && state.session_token.matches_header(Some(trimmed)) {
                    return true;
                }
            }
        }
    }
    false
}

/// 检查查询参数 `token` 是否匹配当前会话令牌（用于首页种 Cookie）。
pub(crate) fn query_token_matches(state: &AppState, query: Option<&str>) -> bool {
    query
        .and_then(|raw| query_param(raw, TOKEN_QUERY))
        .map(|candidate| state.session_token.matches_header(Some(candidate.trim())))
        .unwrap_or(false)
}

/// 构造写入会话 Cookie 的 `Set-Cookie` 头值。
pub(crate) fn session_cookie_header(token_hex: &str) -> String {
    format!("{TOKEN_COOKIE}={token_hex}; HttpOnly; SameSite=Strict; Path=/")
}

/// 从查询串中读取并百分号解码指定键的值。
pub(crate) fn query_param(query: &str, key: &str) -> Option<String> {
    for pair in query.split('&') {
        if pair.is_empty() {
            continue;
        }
        let (name, value) = match pair.split_once('=') {
            Some((name, value)) => (name, value),
            None => (pair, ""),
        };
        if percent_decode(name) == key {
            return Some(percent_decode(value));
        }
    }
    None
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut index = 0;
    while index < bytes.len() {
        match bytes[index] {
            b'+' => {
                out.push(b' ');
                index += 1;
            }
            b'%' if index + 2 < bytes.len() => {
                let high = decode_hex(bytes[index + 1]);
                let low = decode_hex(bytes[index + 2]);
                if let (Some(high), Some(low)) = (high, low) {
                    out.push((high << 4) | low);
                    index += 3;
                } else {
                    out.push(bytes[index]);
                    index += 1;
                }
            }
            byte => {
                out.push(byte);
                index += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn decode_hex(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn cover_responses_vary_by_origin_even_without_origin_header() {
        use crate::{start_server, ServerConfig};

        let dir = std::env::temp_dir().join(format!("biliwave-vary-{}", uuid::Uuid::new_v4()));
        let token = SessionToken::generate().unwrap();
        let config = ServerConfig::new(token.clone())
            .with_app_paths(ServerConfig::portable_app_paths(&dir))
            .with_credential_store(Arc::new(biliwave_core::MemoryCredentialStore::new()));
        let server = start_server(config).await.unwrap();
        let client = reqwest::Client::builder().no_proxy().build().unwrap();
        for path in ["/api/img_proxy", "/api/cover/tr_1"] {
            for with_origin in [false, true] {
                let mut request = client
                    .get(format!("{}{path}", server.base_url()))
                    .header(TOKEN_HEADER, token.to_hex());
                if with_origin {
                    request = request.header(header::ORIGIN, server.base_url());
                }
                let response = request.send().await.unwrap();
                assert_eq!(response.headers()[header::VARY], "Origin", "{path}");
                assert_eq!(
                    response.headers().contains_key(header::ACCESS_CONTROL_ALLOW_ORIGIN),
                    with_origin,
                    "{path}"
                );
            }
        }
        server.shutdown().await.unwrap();
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn query_param_decodes_names_and_values() {
        assert_eq!(
            query_param("q=hello%20world&token=abcdef", "token").as_deref(),
            Some("abcdef")
        );
        assert_eq!(
            query_param("a=1&q=%E6%B5%8B%E8%AF%95", "q").as_deref(),
            Some("测试")
        );
        assert_eq!(query_param("a=1", "missing"), None);
        assert_eq!(query_param("flag", "flag").as_deref(), Some(""));
    }

    #[test]
    fn session_cookie_is_http_only_same_site_strict() {
        let header = session_cookie_header("deadbeef");
        assert_eq!(
            header,
            "biliwave_token=deadbeef; HttpOnly; SameSite=Strict; Path=/"
        );
    }

    #[test]
    fn query_token_only_allowed_for_media_cover_img_proxy_and_index_get() {
        assert!(query_token_allowed_for_route(&Method::GET, "/"));
        assert!(query_token_allowed_for_route(&Method::GET, "/api/img_proxy"));
        assert!(query_token_allowed_for_route(&Method::GET, "/api/stream/tr_1"));
        assert!(query_token_allowed_for_route(&Method::GET, "/api/video_stream/tr_1"));
        assert!(query_token_allowed_for_route(&Method::GET, "/api/cover/tr_1"));

        assert!(!query_token_allowed_for_route(&Method::GET, "/api/health"));
        assert!(!query_token_allowed_for_route(&Method::GET, "/api/library"));
        assert!(!query_token_allowed_for_route(&Method::GET, "/api/auth/status"));
        assert!(!query_token_allowed_for_route(&Method::POST, "/api/open_external"));
        assert!(!query_token_allowed_for_route(&Method::PATCH, "/api/settings"));
        assert!(!query_token_allowed_for_route(&Method::DELETE, "/api/tracks/tr_1"));
        assert!(!query_token_allowed_for_route(&Method::POST, "/api/img_proxy"));
    }

    #[test]
    fn scoped_media_token_enforces_path_expiry_and_signature() {
        let token = SessionToken::from_bytes([0x42; 32]);
        let other_token = SessionToken::from_bytes([0x43; 32]);
        let path = "/api/stream/tr_abc1234567";
        let scoped = issue_media_token_at(&token, path, 2_000_000);

        assert!(verify_media_token_at(&token, path, &scoped, 1_999_999));
        assert!(verify_media_token_at(&token, path, &scoped, 2_000_000));
        // 过期必须拒绝
        assert!(!verify_media_token_at(&token, path, &scoped, 2_000_001));
        // 跨路径重放必须拒绝
        assert!(!verify_media_token_at(
            &token,
            "/api/stream/tr_other",
            &scoped,
            1_999_999
        ));
        // 伪造密钥或篡改签名必须拒绝
        assert!(!verify_media_token_at(&other_token, path, &scoped, 1_999_999));
        let tampered = format!("{}0", &scoped[..scoped.len() - 1]);
        assert!(!verify_media_token_at(&token, path, &tampered, 1_999_999));
    }
}
