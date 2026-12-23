//! 首页与静态资源路由处理器（`GET /` 与 `GET /{filename:.*}`）。

use std::path::{Component, Path as FsPath};
use std::sync::Arc;

use axum::body::Body;
use axum::extract::{OriginalUri, Path, State};
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};

use crate::security::{query_token_matches, session_cookie_header};
use crate::state::AppState;

fn html_response(bytes: Vec<u8>, set_cookie: Option<String>) -> Response {
    let mut response = Response::new(Body::from(bytes));
    let headers = response.headers_mut();
    headers.insert(
        header::CONTENT_TYPE,
        HeaderValue::from_static("text/html; charset=utf-8"),
    );
    if let Some(cookie) = set_cookie {
        if let Ok(value) = HeaderValue::from_str(&cookie) {
            headers.insert(header::SET_COOKIE, value);
        }
    }
    response
}

/// `GET /`：返回 `web_dir/index.html`；合法 `?token=<hex>` 或未开启鉴权时种下会话 Cookie。
pub(crate) async fn index(
    State(state): State<Arc<AppState>>,
    OriginalUri(uri): OriginalUri,
    _headers: HeaderMap,
) -> Response {
    if state.web_dir.as_os_str().is_empty() {
        return (StatusCode::NOT_FOUND, "index.html not found").into_response();
    }
    let set_cookie = if !state.auth_required || query_token_matches(&state, uri.query()) {
        Some(session_cookie_header(&state.session_token.to_hex()))
    } else {
        None
    };
    let index_path = state.web_dir.join("index.html");
    match tokio::fs::read(&index_path).await {
        Ok(bytes) => html_response(bytes, set_cookie),
        Err(_) => (StatusCode::NOT_FOUND, "index.html not found").into_response(),
    }
}

/// `GET /{filename:.*}`：托管 `web_dir` 下的其余静态文件，拒绝路径穿越与越界符号链接。
pub(crate) async fn serve_static(
    State(state): State<Arc<AppState>>,
    Path(filename): Path<String>,
) -> Response {
    if state.web_dir.as_os_str().is_empty() {
        return StatusCode::NOT_FOUND.into_response();
    }
    if filename.is_empty()
        || filename.contains('\0')
        || filename.contains('\\')
        || filename.starts_with('/')
    {
        return StatusCode::NOT_FOUND.into_response();
    }
    let relative = FsPath::new(&filename);
    if relative.is_absolute() {
        return StatusCode::NOT_FOUND.into_response();
    }
    for component in relative.components() {
        if !matches!(component, Component::Normal(_)) {
            return StatusCode::NOT_FOUND.into_response();
        }
    }
    let Ok(web_root) = tokio::fs::canonicalize(&state.web_dir).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let candidate = web_root.join(relative);
    let Ok(canonical) = tokio::fs::canonicalize(&candidate).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    if !canonical.starts_with(&web_root) {
        return StatusCode::NOT_FOUND.into_response();
    }
    let metadata = match tokio::fs::metadata(&canonical).await {
        Ok(metadata) if metadata.is_file() => metadata,
        _ => return StatusCode::NOT_FOUND.into_response(),
    };
    let bytes = match tokio::fs::read(&canonical).await {
        Ok(bytes) => bytes,
        Err(_) => return StatusCode::NOT_FOUND.into_response(),
    };
    let mime = mime_guess::from_path(&canonical)
        .first_raw()
        .unwrap_or("application/octet-stream");
    let content_type = match mime {
        "text/html" | "text/css" | "text/javascript" | "application/javascript"
        | "application/json" | "image/svg+xml" => format!("{mime}; charset=utf-8"),
        other => other.to_string(),
    };
    let mut response = Response::new(Body::from(bytes));
    let headers = response.headers_mut();
    if let Ok(value) = HeaderValue::from_str(&content_type) {
        headers.insert(header::CONTENT_TYPE, value);
    }
    if let Ok(value) = HeaderValue::from_str(&metadata.len().to_string()) {
        headers.insert(header::CONTENT_LENGTH, value);
    }
    response
}
