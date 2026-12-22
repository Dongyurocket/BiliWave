//! 杂项路由处理器：图片代理、外部链接打开、链接解析、收藏夹与优先级 UP。

use std::collections::HashMap;
use std::sync::Arc;

use axum::extract::{Query, State};
use axum::http::{header, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use biliwave_core::bilibili::{BILI_ORIGIN, BILI_REFERER, BILI_USER_AGENT};
use biliwave_core::CoreError;
use serde_json::{json, Value};
use url::Url;

use crate::handlers::{
    core_error_message, core_error_response, error_response, json_response, parse_json_object,
    query_i64, query_string, string_field,
};
use crate::state::AppState;

/// 外部 `yt-dlp` 解析失败原因。
pub(crate) enum YtdlpError {
    /// 未配置或路径不可用（不存在/不是文件）。
    Unavailable,
    /// 已调用但执行失败或输出无法解析。
    Failed(String),
}

fn validate_http_url(raw: &str) -> Option<Url> {
    let parsed = Url::parse(raw).ok()?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return None;
    }
    match parsed.host_str() {
        Some(host) if !host.is_empty() => Some(parsed),
        _ => None,
    }
}

/// `GET /api/img_proxy`：仅允许 `http`/`https`，附带 B 站 Referer 转发图片。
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
    let request = state
        .http
        .get(url.as_str())
        .header(reqwest::header::USER_AGENT, BILI_USER_AGENT)
        .header(reqwest::header::REFERER, BILI_REFERER)
        .header(reqwest::header::ORIGIN, BILI_ORIGIN);
    let response = match request.send().await {
        Ok(response) => response,
        Err(_) => return StatusCode::BAD_GATEWAY.into_response(),
    };
    let status = response.status();
    if status.as_u16() != 200 {
        return StatusCode::from_u16(status.as_u16())
            .map(|code| code.into_response())
            .unwrap_or_else(|_| StatusCode::BAD_GATEWAY.into_response());
    }
    let content_type = response
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .unwrap_or("image/jpeg")
        .split(';')
        .next()
        .unwrap_or("image/jpeg")
        .trim()
        .to_string();
    let bytes = match response.bytes().await {
        Ok(bytes) => bytes,
        Err(_) => return StatusCode::BAD_GATEWAY.into_response(),
    };
    let mut output = Response::new(axum::body::Body::from(bytes));
    let headers = output.headers_mut();
    headers.insert(
        header::CONTENT_TYPE,
        HeaderValue::from_str(&content_type)
            .unwrap_or_else(|_| HeaderValue::from_static("image/jpeg")),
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

/// 调用外部 `yt-dlp --dump-single-json` 解析非 B 站链接。
pub(crate) async fn resolve_via_ytdlp(
    state: &Arc<AppState>,
    url: &str,
) -> Result<Value, YtdlpError> {
    let path = match state.yt_dlp_path.as_deref() {
        Some(path) if path.is_file() => path,
        _ => return Err(YtdlpError::Unavailable),
    };
    let mut command;
    let extension = path
        .extension()
        .and_then(|ext| ext.to_str())
        .map(str::to_lowercase)
        .unwrap_or_default();
    #[cfg(target_os = "windows")]
    if extension == "cmd" || extension == "bat" {
        command = tokio::process::Command::new("cmd");
        command.arg("/C").arg(path);
    } else {
        command = tokio::process::Command::new(path);
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = &extension;
        command = tokio::process::Command::new(path);
    }
    command.args([
        "--dump-single-json",
        "--skip-download",
        "--no-playlist",
        "--no-warnings",
        url,
    ]);
    let output = command
        .output()
        .await
        .map_err(|err| YtdlpError::Failed(format!("无法启动 yt-dlp：{err}")))?;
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
    let direct = info
        .get("url")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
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

/// `POST /api/resolve`：解析 B 站链接/av 号，非 B 站链接走可选 `yt-dlp`。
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
    let parsed = state.bili.extract_bvid_and_page(&raw).await;
    let effective = state.effective_settings();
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

/// `GET /api/fav/folders`：读取登录用户的收藏夹目录。
pub(crate) async fn fav_folders(State(state): State<Arc<AppState>>) -> Response {
    let effective = state.effective_settings();
    match state.bili.fetch_fav_folders(&effective).await {
        Ok(folders) => json_response(json!({ "folders": folders })),
        Err(err) => {
            let status = match &err {
                CoreError::Unauthorized(_) => StatusCode::UNAUTHORIZED,
                CoreError::Upstream(_) => StatusCode::BAD_GATEWAY,
                _ => StatusCode::INTERNAL_SERVER_ERROR,
            };
            error_response(status, core_error_message(&err))
        }
    }
}

/// `GET /api/fav/items`：读取收藏夹内容分页。
pub(crate) async fn fav_items(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let Some(media_id) = query_string(&params, "media_id") else {
        return error_response(StatusCode::BAD_REQUEST, "缺少 media_id");
    };
    let page = query_i64(&params, "page", 1).max(1);
    let effective = state.effective_settings();
    match state
        .bili
        .fetch_fav_items(media_id, page, &effective)
        .await
    {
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
