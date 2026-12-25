//! 媒体相关路由处理器：封面、清晰度、视频流代理与音频流（本地/缓存/在线 Range）。

use std::collections::HashMap;
use std::path::{Component, Path as FsPath, PathBuf};
use std::sync::Arc;

use axum::body::Body;
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, HeaderName, HeaderValue, Method, StatusCode};
use axum::response::{IntoResponse, Response};
use biliwave_core::bilibili::BiliHeaders;
use biliwave_core::{resolve_managed_local_path, write_file_atomic, Track};
use futures_util::{stream, StreamExt};
use tokio::io::{AsyncReadExt, AsyncSeekExt, SeekFrom};
use tokio_util::io::ReaderStream;
use tokio_util::sync::CancellationToken;

/// 本地/缓存文件流读取缓冲大小（64 KB，`C-P2-1`）。
const FILE_STREAM_BUFFER_BYTES: usize = 64 * 1024;

use crate::config::validate_http_url;
use crate::handlers::extras::{
    fetch_safe_image, head_safe_image, resolve_via_ytdlp, validate_external_media_target,
    YtdlpError,
};
use crate::handlers::{
    core_error_message, error_response, is_safe_track_id, json_response,
};
use crate::state::{apply_bili_headers, base_bili_headers, lock_unpoison, AppState};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum RangeOutcome {
    Full,
    Partial(u64, u64),
    Unsatisfiable,
}

/// 解析单个 `Range: bytes=...` 区间（多段请求仅取第一段，单位大小写不敏感，`CD-17(d)`）。
fn parse_range_header(value: Option<&str>, size: u64) -> RangeOutcome {
    let Some(value) = value else {
        return RangeOutcome::Full;
    };
    let value = value.trim();
    if value.is_empty() {
        return RangeOutcome::Full;
    }
    let Some((unit, spec)) = value.split_once('=') else {
        // 非 bytes 单位按规范忽略 Range，返回完整内容。
        return RangeOutcome::Full;
    };
    if !unit.trim().eq_ignore_ascii_case("bytes") {
        return RangeOutcome::Full;
    }
    let first = spec.split(',').next().unwrap_or("").trim();
    if first.is_empty() {
        return RangeOutcome::Unsatisfiable;
    }
    if let Some(suffix) = first.strip_prefix('-') {
        let Ok(length) = suffix.trim().parse::<u64>() else {
            return RangeOutcome::Unsatisfiable;
        };
        if length == 0 || size == 0 {
            return RangeOutcome::Unsatisfiable;
        }
        let length = length.min(size);
        return RangeOutcome::Partial(size - length, size - 1);
    }
    let Some((start_raw, end_raw)) = first.split_once('-') else {
        return RangeOutcome::Unsatisfiable;
    };
    let Ok(start) = start_raw.trim().parse::<u64>() else {
        return RangeOutcome::Unsatisfiable;
    };
    if start >= size {
        return RangeOutcome::Unsatisfiable;
    }
    let end = match end_raw.trim() {
        "" => size - 1,
        raw => match raw.parse::<u64>() {
            Ok(value) => value.min(size - 1),
            Err(_) => return RangeOutcome::Unsatisfiable,
        },
    };
    if end < start {
        return RangeOutcome::Unsatisfiable;
    }
    RangeOutcome::Partial(start, end)
}

fn guess_audio_mime(path: &FsPath) -> String {
    let extension = path
        .extension()
        .and_then(|ext| ext.to_str())
        .map(str::to_lowercase)
        .unwrap_or_default();
    match extension.as_str() {
        "mp3" => "audio/mpeg",
        "m4a" => "audio/mp4",
        "mp4" => "video/mp4",
        "flac" => "audio/flac",
        "wav" => "audio/wav",
        "ogg" => "audio/ogg",
        "aac" => "audio/aac",
        "webm" => "audio/webm",
        _ => "application/octet-stream",
    }
    .to_string()
}

fn guess_cover_mime(path: &FsPath) -> String {
    let extension = path
        .extension()
        .and_then(|ext| ext.to_str())
        .map(str::to_lowercase)
        .unwrap_or_default();
    match extension.as_str() {
        "png" => "image/png",
        "webp" => "image/webp",
        "jpeg" | "jpg" => "image/jpeg",
        _ => mime_guess::from_path(path)
            .first_raw()
            .unwrap_or("image/jpeg"),
    }
    .to_string()
}

fn header_string(headers: &HeaderMap, name: header::HeaderName) -> Option<String> {
    headers
        .get(name)
        .and_then(|value| value.to_str().ok())
        .map(str::to_string)
}

fn insert_str_header(headers: &mut HeaderMap, name: &'static str, value: impl AsRef<str>) {
    if let Ok(header_value) = HeaderValue::from_str(value.as_ref()) {
        headers.insert(HeaderName::from_static(name), header_value);
    }
}

/// 返回 `ensure_cid` 应使用的 page：跨 BV 合集条目的 `page` 是合集内序号而非原视频分 P 号，
/// 当 `cid == 0` 时必须按 P1 解析，避免把单视频错播成原视频第 N 分 P。
fn ensure_cid_page(track: &Track) -> i64 {
    let has_collection = track
        .extra
        .get("collectionId")
        .and_then(|value| value.as_str())
        .map(|value| !value.trim().is_empty())
        .unwrap_or(false);
    if track.cid == 0 && has_collection {
        1
    } else {
        track.page
    }
}

/// 以流式方式返回文件内容并支持单段 HTTP Range（200/206/416）及 `HEAD` 仅返回元数据头。
async fn file_response(
    path: &FsPath,
    range: Option<&str>,
    content_type: Option<String>,
    extra_headers: Vec<(&'static str, String)>,
    head_only: bool,
) -> Response {
    let metadata = match tokio::fs::metadata(path).await {
        Ok(metadata) if metadata.is_file() => metadata,
        _ => return StatusCode::NOT_FOUND.into_response(),
    };
    let size = metadata.len();
    let content_type = content_type
        .unwrap_or_else(|| mime_guess::from_path(path).first_or_octet_stream().to_string());
    let outcome = parse_range_header(range, size);

    let (status, start, length, content_range) = match outcome {
        RangeOutcome::Unsatisfiable => {
            let mut response = StatusCode::RANGE_NOT_SATISFIABLE.into_response();
            insert_str_header(
                response.headers_mut(),
                "content-range",
                format!("bytes */{size}"),
            );
            for (name, value) in extra_headers {
                insert_str_header(response.headers_mut(), name, value);
            }
            return response;
        }
        RangeOutcome::Partial(start, end) => {
            let length = end - start + 1;
            (
                StatusCode::PARTIAL_CONTENT,
                start,
                length,
                Some(format!("bytes {start}-{end}/{size}")),
            )
        }
        RangeOutcome::Full => (StatusCode::OK, 0, size, None),
    };

    let body = if head_only {
        Body::empty()
    } else {
        let mut file = match tokio::fs::File::open(path).await {
            Ok(file) => file,
            Err(_) => return StatusCode::NOT_FOUND.into_response(),
        };
        if start != 0 && file.seek(SeekFrom::Start(start)).await.is_err() {
            return StatusCode::INTERNAL_SERVER_ERROR.into_response();
        }
        let reader = file.take(length);
        let stream = ReaderStream::with_capacity(reader, FILE_STREAM_BUFFER_BYTES);
        Body::from_stream(stream)
    };
    let mut response = Response::new(body);
    *response.status_mut() = status;
    let headers = response.headers_mut();
    if let Ok(value) = HeaderValue::from_str(&content_type) {
        headers.insert(header::CONTENT_TYPE, value);
    }
    headers.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    if let Ok(value) = HeaderValue::from_str(&length.to_string()) {
        headers.insert(header::CONTENT_LENGTH, value);
    }
    if let Some(content_range) = content_range {
        if let Ok(value) = HeaderValue::from_str(&content_range) {
            headers.insert(header::CONTENT_RANGE, value);
        }
    }
    for (name, value) in extra_headers {
        insert_str_header(headers, name, value);
    }
    response
}

fn is_retryable_upstream_status(status: reqwest::StatusCode) -> bool {
    matches!(status.as_u16(), 403 | 404 | 410) || status.is_server_error()
}

/// 安全拉取 `ytdlp` 外部直链流：每跳强制校验 HTTPS + 非私网 IP + 自定义防重绑定 DNS 解析器（`CD-03`）。
pub(crate) async fn send_external_media_with_safe_redirects(
    state: &AppState,
    initial_url: &str,
    headers: &BiliHeaders,
    range: Option<&str>,
    cancel: &CancellationToken,
) -> Result<(String, reqwest::Response), Response> {
    const MAX_HOPS: usize = 5;
    let mut current = validate_http_url(initial_url)
        .ok_or_else(|| error_response(StatusCode::FORBIDDEN, "无效的外部媒体直链"))?;
    for hop in 0..=MAX_HOPS {
        if cancel.is_cancelled() {
            return Err((StatusCode::BAD_GATEWAY, "Stream error: 服务正在关闭").into_response());
        }
        validate_external_media_target(state, &current).await?;
        let mut request = apply_bili_headers(
            state
                .external_media_http
                .get(current.as_str())
                .header(reqwest::header::ACCEPT_ENCODING, "identity"),
            headers,
        );
        if let Some(range) = range {
            request = request.header(reqwest::header::RANGE, range);
        }
        let response = tokio::select! {
            biased;
            _ = cancel.cancelled() => {
                return Err((StatusCode::BAD_GATEWAY, "Stream error: 服务正在关闭").into_response());
            }
            result = request.send() => result.map_err(|err| {
                (StatusCode::BAD_GATEWAY, format!("Stream error: {err}")).into_response()
            })?,
        };
        if response.status().is_redirection() {
            if hop >= MAX_HOPS {
                return Err(error_response(StatusCode::FORBIDDEN, "外部媒体重定向次数过多"));
            }
            let Some(location) = response
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|value| value.to_str().ok())
                .map(str::trim)
                .filter(|value| !value.is_empty())
            else {
                return Err(error_response(
                    StatusCode::BAD_GATEWAY,
                    "外部媒体重定向缺少 Location",
                ));
            };
            let next = current
                .join(location)
                .ok()
                .and_then(|u| validate_http_url(u.as_str()))
                .ok_or_else(|| error_response(StatusCode::FORBIDDEN, "外部媒体重定向目标无效"))?;
            current = next;
            continue;
        }
        return Ok((current.to_string(), response));
    }
    Err(error_response(StatusCode::FORBIDDEN, "外部媒体重定向次数过多"))
}

/// 纯词法校验 `candidate` 是否位于受管目录内（不探测目标文件是否存在，消除存在性侧信道，`CD-15`）。
fn is_lexically_within_dir(candidate: &FsPath, managed_dir: &FsPath) -> bool {
    let Ok(canon_dir) = std::fs::canonicalize(managed_dir) else {
        return false;
    };
    let base = if candidate.is_absolute() {
        candidate.to_path_buf()
    } else {
        match std::env::current_dir() {
            Ok(cwd) => cwd.join(candidate),
            Err(_) => return false,
        }
    };
    let mut normalized = PathBuf::new();
    for comp in base.components() {
        match comp {
            Component::ParentDir => {
                if !normalized.pop() {
                    return false;
                }
            }
            Component::CurDir => {}
            other => normalized.push(other.as_os_str()),
        }
    }
    let dir_str = canon_dir.to_string_lossy();
    let clean_dir = dir_str.strip_prefix(r"\\?\").unwrap_or(&dir_str);
    let norm_str = normalized.to_string_lossy();
    let clean_norm = norm_str.strip_prefix(r"\\?\").unwrap_or(&norm_str);
    #[cfg(windows)]
    {
        let d = clean_dir.to_ascii_lowercase();
        let n = clean_norm.to_ascii_lowercase();
        n == d || n.starts_with(&format!("{d}\\")) || n.starts_with(&format!("{d}/"))
    }
    #[cfg(not(windows))]
    {
        FsPath::new(clean_norm).starts_with(FsPath::new(clean_dir))
    }
}

/// 依次尝试主链接与 `backup_urls`；遇网络错误或 403/410/5xx 自动切换下一候选，响应 `cancel` 立即中止。
async fn send_upstream_candidates(
    state: &AppState,
    urls: &[&str],
    headers: &BiliHeaders,
    range: Option<&str>,
    cancel: &CancellationToken,
) -> Result<(String, reqwest::Response), String> {
    let mut last_error = "上游流地址为空".to_string();
    for url in urls {
        if cancel.is_cancelled() {
            return Err("服务正在关闭".to_string());
        }
        let mut request = apply_bili_headers(
            state
                .http
                .get(*url)
                .header(reqwest::header::ACCEPT_ENCODING, "identity"),
            headers,
        );
        if let Some(range) = range {
            request = request.header(reqwest::header::RANGE, range);
        }
        let sent = tokio::select! {
            biased;
            _ = cancel.cancelled() => return Err("服务正在关闭".to_string()),
            result = request.send() => result,
        };
        match sent {
            Ok(response) => {
                if is_retryable_upstream_status(response.status()) {
                    last_error = format!("上游返回状态码 {}", response.status().as_u16());
                    continue;
                }
                return Ok(((*url).to_string(), response));
            }
            Err(err) => {
                last_error = err.to_string();
            }
        }
    }
    Err(last_error)
}

/// 构造透传上游状态码与流式响应的代理响应（不落盘），并在停机 `cancel` 时主动断开在途流（`C-P2-1`）。
fn proxy_stream_response(
    upstream: reqwest::Response,
    extra_headers: Vec<(&'static str, String)>,
    force_content_type: Option<String>,
    default_mime: Option<String>,
    cancel: CancellationToken,
) -> Response {
    let status =
        StatusCode::from_u16(upstream.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);
    let upstream_content_type = upstream
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .map(str::to_string);
    let content_length = upstream
        .headers()
        .get(reqwest::header::CONTENT_LENGTH)
        .and_then(|value| value.to_str().ok())
        .map(str::to_string);
    let content_range = upstream
        .headers()
        .get(reqwest::header::CONTENT_RANGE)
        .and_then(|value| value.to_str().ok())
        .map(str::to_string);

    let content_type = force_content_type
        .or_else(|| {
            upstream_content_type.filter(|value| {
                let lowered = value.to_lowercase();
                !value.is_empty() && !lowered.contains("octet-stream")
            })
        })
        .or(default_mime);

    let cancellable_stream = stream::unfold(
        (upstream.bytes_stream(), cancel),
        |(mut inner, cancel)| async move {
            tokio::select! {
                biased;
                _ = cancel.cancelled() => None,
                next = inner.next() => next.map(|item| (item, (inner, cancel))),
            }
        },
    );
    let mut response = Response::new(Body::from_stream(cancellable_stream));
    *response.status_mut() = status;
    let headers = response.headers_mut();
    if let Some(value) = content_type {
        if let Ok(header_value) = HeaderValue::from_str(&value) {
            headers.insert(header::CONTENT_TYPE, header_value);
        }
    }
    if let Some(value) = content_length {
        if let Ok(header_value) = HeaderValue::from_str(&value) {
            headers.insert(header::CONTENT_LENGTH, header_value);
        }
    }
    if let Some(value) = content_range {
        if let Ok(header_value) = HeaderValue::from_str(&value) {
            headers.insert(header::CONTENT_RANGE, header_value);
        }
    }
    headers.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    for (name, value) in extra_headers {
        insert_str_header(headers, name, value);
    }
    response
}

fn get_track(state: &Arc<AppState>, id: &str) -> Option<Track> {
    let store = lock_unpoison(&state.store);
    store.get_track(id).cloned()
}

/// 更新曲目 cid 并保存（先只读确认变更再调 `document_mut()`，避免无变更置脏，`CD-05`）。
fn update_track_cid(state: &Arc<AppState>, id: &str, cid: i64) {
    let mut store = lock_unpoison(&state.store);
    let needs_update = store
        .get_track(id)
        .map(|track| track.cid != cid)
        .unwrap_or(false);
    if !needs_update {
        return;
    }
    if let Some(track) = store
        .document_mut()
        .tracks
        .iter_mut()
        .find(|track| track.id == id)
    {
        track.cid = cid;
        let _ = store.save();
    }
}

/// `GET/HEAD /api/cover/{id}`：优先命中本地封面缓存，未命中则代理拉取并原子落盘；
/// `HEAD` 未命中时不下载正文、不落盘，仅校验目标并透传响应头（`CD-16(b)`）。
pub(crate) async fn cover(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    method: Method,
) -> Response {
    if !is_safe_track_id(&id) {
        return StatusCode::NOT_FOUND.into_response();
    }
    if let Some(path) = state.cache.get_cached_cover_path(&id) {
        let content_type = guess_cover_mime(&path);
        return file_response(
            &path,
            None,
            Some(content_type),
            vec![
                ("cache-control", "public, max-age=86400".to_string()),
                ("x-content-type-options", "nosniff".to_string()),
            ],
            method == Method::HEAD,
        )
        .await;
    }
    let Some(track) = get_track(&state, &id) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let cover_url = track.cover.trim().to_string();
    if cover_url.is_empty() {
        return StatusCode::NOT_FOUND.into_response();
    }
    let Some(parsed) = validate_http_url(&cover_url) else {
        return StatusCode::BAD_GATEWAY.into_response();
    };
    if method == Method::HEAD {
        let (content_type, content_length) = match head_safe_image(&state, &parsed, false).await {
            Ok(result) => result,
            Err(response) => return response,
        };
        let mut response = Response::new(Body::empty());
        let headers = response.headers_mut();
        if let Ok(value) = HeaderValue::from_str(&content_type) {
            headers.insert(header::CONTENT_TYPE, value);
        }
        if let Some(len) = content_length {
            if let Ok(value) = HeaderValue::from_str(&len) {
                headers.insert(header::CONTENT_LENGTH, value);
            }
        }
        headers.insert(
            HeaderName::from_static("x-content-type-options"),
            HeaderValue::from_static("nosniff"),
        );
        headers.insert(
            header::CACHE_CONTROL,
            HeaderValue::from_static("public, max-age=86400"),
        );
        return response;
    }
    let (bytes, content_type) = match fetch_safe_image(&state, &parsed, false).await {
        Ok(result) => result,
        Err(response) => return response,
    };
    let extension = if content_type.contains("png") {
        ".png"
    } else if content_type.contains("webp") {
        ".webp"
    } else {
        ".jpg"
    };
    let out_path = state.cache.cover_dir().join(format!("{id}{extension}"));
    let write_path = out_path.clone();
    let write_bytes = bytes.clone();
    let write_result = tokio::task::spawn_blocking(move || write_file_atomic(&write_path, &write_bytes))
        .await;
    match write_result {
        Ok(Ok(())) => {
            // BW-023：封面写入后触发 100 MB 封面缓存上限淘汰（与歌词 20 MB 共用 aux 治理）。
            let cache = state.cache.clone();
            let _ = tokio::task::spawn_blocking(move || cache.enforce_aux_cache_limits()).await;
        }
        Ok(Err(err)) => {
            return error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("写入封面缓存失败：{}", core_error_message(&err)),
            );
        }
        Err(err) => {
            return error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("写入封面缓存任务失败：{err}"),
            );
        }
    }
    let body = if method == Method::HEAD {
        Body::empty()
    } else {
        Body::from(bytes)
    };
    let mut response = Response::new(body);
    let headers = response.headers_mut();
    if let Ok(value) = HeaderValue::from_str(&content_type) {
        headers.insert(header::CONTENT_TYPE, value);
    }
    headers.insert(
        HeaderName::from_static("x-content-type-options"),
        HeaderValue::from_static("nosniff"),
    );
    headers.insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("public, max-age=86400"),
    );
    response
}

/// `GET /api/tracks/{id}/qualities`：B 站清晰度列表；本地曲目返回降级说明。
pub(crate) async fn track_qualities(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    if id == "preview" {
        return preview_qualities(&state, &params).await;
    }
    let Some(track) = get_track(&state, &id) else {
        return error_response(StatusCode::NOT_FOUND, "曲目不存在");
    };
    if track.source != "bilibili" {
        return json_response(serde_json::json!({
            "qualities": [],
            "preferredQn": 0,
            "audioQuality": "本地无损",
            "hasFlac": false,
        }));
    }
    let effective = state.effective_settings();
    let preferred_qn = effective.preferred_qn;
    let enable_hires = effective.enable_hi_res;
    let mut cid = track.cid;
    if cid <= 0 && !track.bvid.is_empty() {
        if let Ok(resolved_cid) = state
            .bili
            .ensure_cid(&track.bvid, track.cid, ensure_cid_page(&track), &effective)
            .await
        {
            cid = resolved_cid;
            if cid != track.cid {
                update_track_cid(&state, &id, cid);
            }
        }
    }
    match state
        .bili
        .resolve_audio_url(&track.bvid, cid, preferred_qn, enable_hires, &effective)
        .await
    {
        Ok(info) => json_response(serde_json::json!({
            "qualities": info.qualities,
            "activeQn": info.active_qn,
            "preferredQn": preferred_qn,
            "enableHiRes": enable_hires,
            "audioQuality": info.quality,
            "hasFlac": info.has_flac,
        })),
        Err(err) => error_response(StatusCode::BAD_GATEWAY, core_error_message(&err)),
    }
}

async fn preview_qualities(
    state: &Arc<AppState>,
    params: &HashMap<String, String>,
) -> Response {
    let Some(bvid) = params
        .get("bvid")
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty())
    else {
        return error_response(StatusCode::BAD_REQUEST, "缺少 bvid 参数");
    };
    let requested_cid = params
        .get("cid")
        .map(|value| value.trim().parse::<i64>().unwrap_or(0))
        .unwrap_or(0);
    let effective = state.effective_settings();
    let preferred_qn = effective.preferred_qn;
    let enable_hires = effective.enable_hi_res;
    let cid = if requested_cid > 0 {
        requested_cid
    } else {
        match state
            .bili
            .ensure_cid(&bvid, requested_cid, 1, &effective)
            .await
        {
            Ok(resolved) => resolved,
            Err(err) => {
                return error_response(StatusCode::BAD_GATEWAY, core_error_message(&err))
            }
        }
    };
    match state
        .bili
        .resolve_audio_url(&bvid, cid, preferred_qn, enable_hires, &effective)
        .await
    {
        Ok(info) => json_response(serde_json::json!({
            "qualities": info.qualities,
            "activeQn": info.active_qn,
            "preferredQn": preferred_qn,
            "enableHiRes": enable_hires,
            "audioQuality": info.quality,
            "hasFlac": info.has_flac,
        })),
        Err(err) => error_response(StatusCode::BAD_GATEWAY, core_error_message(&err)),
    }
}

/// `GET/HEAD /api/video_stream/{id}`：Range 透传的 MV 视频流代理（不落盘）。
///
/// - `HEAD` 仅校验曲目可用性并返回元数据头，不触发上游解析与拉流（`C-P2-1`）；
/// - 上游返回 403/410/5xx 时先切换 `backup_urls`，全部失败后再强制重解析一次 URL（`C-P1-2`）。
pub(crate) async fn video_stream(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    method: Method,
    headers: HeaderMap,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let Some(track) = get_track(&state, &id) else {
        return (StatusCode::NOT_FOUND, "MV not available for this track").into_response();
    };
    if track.source != "bilibili" || track.bvid.is_empty() {
        return (StatusCode::NOT_FOUND, "MV not available for this track").into_response();
    }
    if method == Method::HEAD {
        let mut response = Response::new(Body::empty());
        *response.status_mut() = StatusCode::OK;
        response.headers_mut().insert(
            header::CONTENT_TYPE,
            HeaderValue::from_static("video/mp4"),
        );
        response.headers_mut().insert(
            header::ACCEPT_RANGES,
            HeaderValue::from_static("bytes"),
        );
        return response;
    }
    let effective = state.effective_settings();
    let target_qn = match params.get("qn").map(|value| value.trim()) {
        Some(value) if !value.is_empty() => value.parse::<i64>().unwrap_or(0),
        _ => effective.preferred_qn,
    };
    let mut cid = track.cid;
    if cid <= 0 {
        if let Ok(resolved_cid) = state
            .bili
            .ensure_cid(&track.bvid, track.cid, ensure_cid_page(&track), &effective)
            .await
        {
            cid = resolved_cid;
            if cid != track.cid {
                update_track_cid(&state, &id, cid);
            }
        }
    }
    let info = match state
        .bili
        .resolve_video_url(&track.bvid, cid, target_qn, &effective)
        .await
    {
        Ok(info) => info,
        Err(err) => {
            return (
                StatusCode::BAD_GATEWAY,
                format!("Video stream error: {}", core_error_message(&err)),
            )
                .into_response()
        }
    };
    let mut is_preview = info.is_preview;
    let up_headers = state.bili.request_headers_cached(&effective);
    let range_header = header_string(&headers, header::RANGE);
    let cancel = state.cancel.child_token();

    let first_attempt = send_upstream_candidates(
        &state,
        &info.candidate_urls(),
        &up_headers,
        range_header.as_deref(),
        &cancel,
    )
    .await;
    let upstream = match first_attempt {
        Ok((_url, response)) => response,
        Err(first_err) => {
            if cancel.is_cancelled() {
                return (
                    StatusCode::BAD_GATEWAY,
                    format!("Video stream error: {first_err}"),
                )
                    .into_response();
            }
            match state
                .bili
                .resolve_video_url_fresh(&track.bvid, cid, target_qn, &effective, true)
                .await
            {
                Ok(refreshed) => {
                    is_preview = refreshed.is_preview;
                    match send_upstream_candidates(
                        &state,
                        &refreshed.candidate_urls(),
                        &up_headers,
                        range_header.as_deref(),
                        &cancel,
                    )
                    .await
                    {
                        Ok((_url, response)) => response,
                        Err(err) => {
                            return (
                                StatusCode::BAD_GATEWAY,
                                format!("Video stream error: {err}"),
                            )
                                .into_response()
                        }
                    }
                }
                Err(err) => {
                    return (
                        StatusCode::BAD_GATEWAY,
                        format!("Video stream error: {}", core_error_message(&err)),
                    )
                        .into_response()
                }
            }
        }
    };
    let mut extra_headers = vec![(
        "access-control-expose-headers",
        "X-BiliWave-Preview".to_string(),
    )];
    if is_preview {
        extra_headers.push(("x-biliwave-preview", "1".to_string()));
    }
    proxy_stream_response(
        upstream,
        extra_headers,
        Some("video/mp4".to_string()),
        None,
        cancel,
    )
}

fn user_is_vip(effective: &biliwave_core::Settings) -> bool {
    let Some(user) = effective.user.as_ref() else {
        return false;
    };
    match user.get("vipStatus") {
        Some(serde_json::Value::Number(number)) => {
            number.as_i64() == Some(1) || number.as_f64() == Some(1.0)
        }
        Some(serde_json::Value::Bool(flag)) => *flag,
        _ => false,
    }
}

/// 查找本地音频缓存：`allow_hires == false` 时只接受非 `.hires.m4a` 的普通缓存（`BW-027`）。
fn find_cached_audio_path(state: &AppState, track: &Track, allow_hires: bool) -> Option<PathBuf> {
    if allow_hires {
        return state
            .cache
            .get_cached_audio_path(&track.id, track.cache_key.as_deref());
    }
    let mut keys: Vec<&str> = vec![track.id.as_str()];
    if let Some(key) = track.cache_key.as_deref() {
        if !key.is_empty() && key != track.id {
            keys.push(key);
        }
    }
    for key in keys {
        for ext in biliwave_core::cache::AUDIO_CACHE_EXTENSIONS {
            if ext == ".hires.m4a" {
                continue;
            }
            let path = state.cache.audio_dir().join(format!("{key}{ext}"));
            if std::fs::metadata(&path)
                .map(|meta| meta.is_file() && meta.len() > 4096)
                .unwrap_or(false)
            {
                return Some(path);
            }
        }
    }
    None
}

/// 在后台异步发起大会员 `.m4a -> .hires.m4a` 升级探测（10 分钟每曲目冷却，`BW-028`）。
fn maybe_spawn_hires_upgrade_probe(
    state: &Arc<AppState>,
    track: &Track,
    cached_path: &FsPath,
    target_qn: i64,
    en_hires: bool,
    effective: &biliwave_core::Settings,
) {
    if !en_hires
        || track.source != "bilibili"
        || track.bvid.is_empty()
        || track.cid == 0
        || !user_is_vip(effective)
    {
        return;
    }
    let is_hires = cached_path
        .file_name()
        .map(|name| name.to_string_lossy().ends_with(".hires.m4a"))
        .unwrap_or(false);
    if is_hires {
        return;
    }
    let cache_key = track.effective_cache_key().to_string();
    if !state.try_begin_hires_upgrade_probe(&cache_key) {
        return;
    }
    let probe_state = Arc::clone(state);
    let probe_track = track.clone();
    let probe_settings = effective.clone();
    tokio::spawn(async move {
        if let Ok(info) = probe_state
            .bili
            .resolve_audio_url(
                &probe_track.bvid,
                probe_track.cid,
                target_qn,
                en_hires,
                &probe_settings,
            )
            .await
        {
            if !info.is_preview && info.ext == ".hires.m4a" {
                probe_state.spawn_background_cache(
                    probe_track,
                    info.url,
                    info.ext,
                    probe_settings,
                );
            }
        }
    });
}

/// 带 5 分钟 TTL + in-flight 去重的 `yt-dlp` 直链解析（`BW-031`）：Range 重试不再重复 spawn 外部进程。
async fn resolve_ytdlp_direct_url_cached(
    state: &Arc<AppState>,
    source_url: &str,
) -> Result<String, YtdlpError> {
    if let Some(cached) = state.ytdlp_cached_direct_url(source_url) {
        return Ok(cached);
    }
    let gate = {
        let mut map = state.ytdlp_stream_inflight.lock().await;
        Arc::clone(
            map.entry(source_url.to_string())
                .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(()))),
        )
    };
    let _gate_guard = gate.lock().await;
    if let Some(cached) = state.ytdlp_cached_direct_url(source_url) {
        return Ok(cached);
    }
    let value = resolve_via_ytdlp(state, source_url).await?;
    let direct = value
        .get("items")
        .and_then(serde_json::Value::as_array)
        .and_then(|items| items.first())
        .and_then(|item| item.get("directUrl"))
        .and_then(serde_json::Value::as_str)
        .unwrap_or("")
        .to_string();
    if direct.is_empty() {
        return Err(YtdlpError::Failed("未获取到外部直链".to_string()));
    }
    state.ytdlp_store_direct_url(source_url, &direct);
    let mut inflight = state.ytdlp_stream_inflight.lock().await;
    if let Some(existing) = inflight.get(source_url) {
        if Arc::ptr_eq(existing, &gate) {
            inflight.remove(source_url);
        }
    }
    Ok(direct)
}

/// `GET/HEAD /api/stream/{id}`：本地曲目、本地缓存 HIT 与在线代理 MISS（Range 200/206）。
///
/// - `HEAD` 显式仅返回元数据头，不触发上游拉流与后台缓存（`C-P2-1`）；
/// - 缓存命中限频刷新 `mtime` 维持真 LRU（`C-P1-3`）；
/// - 在线代理遇 403/410/5xx 先切换 `backup_urls` 再强制重解析一次 URL（`C-P1-2`）。
pub(crate) async fn stream(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    method: Method,
    headers: HeaderMap,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    if id == "preview" {
        return preview_stream(state, method, headers, params).await;
    }
    let Some(track) = get_track(&state, &id) else {
        return (StatusCode::NOT_FOUND, "Track not found").into_response();
    };
    let head_only = method == Method::HEAD;
    let range_header = header_string(&headers, header::RANGE);

    // 1. 本地导入音频（先验受管目录边界再决定 403/404，消除受管目录外文件存在性探测，`CD-15`）
    if track.source == "local" {
        let Some(local_path) = track
            .local_path
            .as_deref()
            .filter(|path| !path.is_empty())
        else {
            return (StatusCode::NOT_FOUND, "Local file missing").into_response();
        };
        let Some(safe_path) = resolve_managed_local_path(local_path, &state.local_audio_dir) else {
            if is_lexically_within_dir(FsPath::new(local_path), &state.local_audio_dir) {
                return (StatusCode::NOT_FOUND, "Local file missing").into_response();
            }
            return error_response(StatusCode::FORBIDDEN, "本地音频路径越界，已拒绝读取");
        };
        return file_response(
            &safe_path,
            range_header.as_deref(),
            None,
            Vec::new(),
            head_only,
        )
        .await;
    }

    let effective = state.effective_settings();
    let has_explicit_qn = params
        .get("qn")
        .map(|value| !value.trim().is_empty())
        .unwrap_or(false);
    let target_qn = match params.get("qn").map(|value| value.trim()) {
        Some(value) if !value.is_empty() => value.parse::<i64>().unwrap_or(0),
        _ => effective.preferred_qn,
    };
    let en_hires = match params.get("hires") {
        Some(value) => value.trim() == "1",
        None => effective.enable_hi_res,
    };
    let retry = params
        .get("retry")
        .map(|value| value.trim() == "1")
        .unwrap_or(false);
    // BW-027：是否使用本地缓存与画质档位 / Hi-Res 开关无关（`enableHiRes=false` 只跳过
    // `.hires.m4a`，仍照常读写普通 `.m4a` 缓存；1080P/720P 也不得禁用全库离线缓存）。
    let use_cache = true;
    let cached_audio = find_cached_audio_path(&state, &track, en_hires);

    // 2. 本地缓存命中：零阻塞立即返回本地文件（HIT，BW-028）。
    // 大会员 `.m4a -> .hires.m4a` 升级探测改为后台异步 + 10 分钟每曲目冷却（不再阻塞）。
    if let Some(path) = cached_audio {
        if !head_only {
            let touch_path = path.clone();
            let cache = state.cache.clone();
            tokio::task::spawn_blocking(move || {
                let _ = cache.touch_audio_cache(&touch_path);
            });
            maybe_spawn_hires_upgrade_probe(&state, &track, &path, target_qn, en_hires, &effective);
        }
        let content_type = guess_audio_mime(&path);
        return file_response(
            &path,
            range_header.as_deref(),
            Some(content_type),
            vec![("x-biliwave-cache", "HIT".to_string())],
            head_only,
        )
        .await;
    }

    // HEAD 未命中本地缓存时仅返回元数据头，绝不触发上游拉流与后台缓存（C-P2-1）。
    if head_only {
        let quality_label = track
            .quality
            .clone()
            .filter(|q| !q.is_empty())
            .unwrap_or_else(|| "AAC".to_string());
        let mut response = Response::new(Body::empty());
        *response.status_mut() = StatusCode::OK;
        let out_headers = response.headers_mut();
        out_headers.insert(
            header::CONTENT_TYPE,
            HeaderValue::from_static("audio/mp4"),
        );
        out_headers.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
        insert_str_header(out_headers, "x-biliwave-cache", "MISS");
        insert_str_header(out_headers, "x-biliwave-quality", quality_label);
        return response;
    }

    let cancel = state.cancel.child_token();

    // 3. 在线代理（Range 透传 + 403/5xx 切 backup_urls 与强制重解析 + 后台静默缓存）
    let mut is_preview = false;
    let (winning_url, default_mime, cache_ext, quality_label, upstream) =
        if track.source == "bilibili" {
            let mut cid = track.cid;
            if cid <= 0 && !track.bvid.is_empty() {
                if let Ok(resolved_cid) = state
                    .bili
                    .ensure_cid(&track.bvid, track.cid, ensure_cid_page(&track), &effective)
                    .await
                {
                    cid = resolved_cid;
                    if cid != track.cid {
                        update_track_cid(&state, &id, cid);
                    }
                }
            }
            let first_resolve = if retry {
                state
                    .bili
                    .resolve_audio_url_fresh(
                        &track.bvid,
                        cid,
                        target_qn,
                        en_hires,
                        &effective,
                        true,
                    )
                    .await
            } else {
                state
                    .bili
                    .resolve_audio_url(&track.bvid, cid, target_qn, en_hires, &effective)
                    .await
            };
            let mut info = match first_resolve {
                Ok(info) => info,
                Err(err) => {
                    return (
                        StatusCode::BAD_GATEWAY,
                        format!("Stream error: {}", core_error_message(&err)),
                    )
                        .into_response()
                }
            };
            let up_headers = state.bili.request_headers_cached(&effective);
            let first_attempt = send_upstream_candidates(
                &state,
                &info.candidate_urls(),
                &up_headers,
                range_header.as_deref(),
                &cancel,
            )
            .await;
            let (winning_url, upstream) = match first_attempt {
                Ok(result) => result,
                Err(first_err) => {
                    if cancel.is_cancelled() {
                        return (
                            StatusCode::BAD_GATEWAY,
                            format!("Stream error: {first_err}"),
                        )
                            .into_response();
                    }
                    match state
                        .bili
                        .resolve_audio_url_fresh(
                            &track.bvid,
                            cid,
                            target_qn,
                            en_hires,
                            &effective,
                            true,
                        )
                        .await
                    {
                        Ok(refreshed) => {
                            info = refreshed;
                            match send_upstream_candidates(
                                &state,
                                &info.candidate_urls(),
                                &up_headers,
                                range_header.as_deref(),
                                &cancel,
                            )
                            .await
                            {
                                Ok(result) => result,
                                Err(err) => {
                                    return (
                                        StatusCode::BAD_GATEWAY,
                                        format!("Stream error: {err}"),
                                    )
                                        .into_response()
                                }
                            }
                        }
                        Err(err) => {
                            return (
                                StatusCode::BAD_GATEWAY,
                                format!("Stream error: {}", core_error_message(&err)),
                            )
                                .into_response()
                        }
                    }
                }
            };
            is_preview = info.is_preview;

            // CD-16(c) & CD-05：仅默认画质播放（非临时 `?qn=` 覆写且非试看流）且确认有变更时才写回 `track.quality`。
            if !is_preview
                && !has_explicit_qn
                && !info.quality.is_empty()
                && track.quality.as_deref() != Some(info.quality.as_str())
            {
                let mut store = lock_unpoison(&state.store);
                let needs_update = store
                    .get_track(&id)
                    .map(|stored| stored.quality.as_deref() != Some(info.quality.as_str()))
                    .unwrap_or(false);
                if needs_update && !store.is_degraded_from_corrupt() {
                    if let Some(stored) = store
                        .document_mut()
                        .tracks
                        .iter_mut()
                        .find(|stored| stored.id == id)
                    {
                        stored.quality = Some(info.quality.clone());
                    }
                    let _ = store.save();
                }
            }
            let quality_label = if !info.quality.is_empty() {
                info.quality.clone()
            } else {
                track.quality.clone().unwrap_or_else(|| "AAC".to_string())
            };
            (winning_url, info.mime, info.ext, quality_label, upstream)
        } else {
            let direct = match resolve_ytdlp_direct_url_cached(&state, &track.source_url).await {
                Ok(direct) => {
                    if direct.is_empty() {
                        return (
                            StatusCode::BAD_GATEWAY,
                            "Stream error: 未获取到外部直链".to_string(),
                        )
                            .into_response();
                    }
                    direct
                }
                Err(YtdlpError::Unavailable) => {
                    return (
                        StatusCode::BAD_GATEWAY,
                        "Stream error: 非 B 站链接需要配置外部 yt-dlp 支持".to_string(),
                    )
                        .into_response()
                }
                Err(YtdlpError::Failed(message)) => {
                    return (
                        StatusCode::BAD_GATEWAY,
                        format!("Stream error: {message}"),
                    )
                        .into_response()
                }
            };
            let up_headers = base_bili_headers();
            let (winning_url, upstream) = match send_external_media_with_safe_redirects(
                &state,
                &direct,
                &up_headers,
                range_header.as_deref(),
                &cancel,
            )
            .await
            {
                Ok(result) => result,
                Err(response) => return response,
            };
            (
                winning_url,
                "audio/mp4".to_string(),
                ".m4a".to_string(),
                track.quality.clone().unwrap_or_else(|| "AAC".to_string()),
                upstream,
            )
        };

    let upstream_status = upstream.status().as_u16();
    if use_cache
        && effective.auto_cache
        && !is_preview
        && (upstream_status == 200 || upstream_status == 206)
    {
        state.spawn_background_cache(
            track.clone(),
            winning_url,
            cache_ext,
            effective.clone(),
        );
    }

    let mut extra_headers = vec![
        ("x-biliwave-cache", "MISS".to_string()),
        ("x-biliwave-quality", quality_label),
        (
            "access-control-expose-headers",
            "X-BiliWave-Preview, X-BiliWave-Quality, X-BiliWave-Cache".to_string(),
        ),
    ];
    if is_preview {
        extra_headers.push(("x-biliwave-preview", "1".to_string()));
    }
    proxy_stream_response(upstream, extra_headers, None, Some(default_mime), cancel)
}

/// 保留 ID `preview` 试听流：`GET/HEAD /api/stream/preview?bvid=...&cid=...&qn=...&hires=...`。
///
/// 与正式曲目流完全隔离：不读写 `LibraryStore`、不落盘音频缓存、不触发后台缓存任务；
/// `HEAD` 仅返回元数据头且不触发任何上游请求。在线代理沿用 403/5xx 切 `backupUrls`
/// 与强制重解析一次的容错链路。
async fn preview_stream(
    state: Arc<AppState>,
    method: Method,
    headers: HeaderMap,
    params: HashMap<String, String>,
) -> Response {
    let Some(bvid) = params
        .get("bvid")
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty())
    else {
        return error_response(StatusCode::BAD_REQUEST, "缺少 bvid 参数");
    };
    let head_only = method == Method::HEAD;
    if head_only {
        let mut response = Response::new(Body::empty());
        *response.status_mut() = StatusCode::OK;
        let out_headers = response.headers_mut();
        out_headers.insert(
            header::CONTENT_TYPE,
            HeaderValue::from_static("audio/mp4"),
        );
        out_headers.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
        insert_str_header(out_headers, "x-biliwave-cache", "MISS");
        insert_str_header(out_headers, "x-biliwave-quality", "AAC");
        return response;
    }

    let range_header = header_string(&headers, header::RANGE);
    let effective = state.effective_settings();
    let target_qn = match params.get("qn").map(|value| value.trim()) {
        Some(value) if !value.is_empty() => value.parse::<i64>().unwrap_or(0),
        _ => effective.preferred_qn,
    };
    let en_hires = match params.get("hires") {
        Some(value) => value.trim() == "1",
        None => effective.enable_hi_res,
    };
    let retry = params
        .get("retry")
        .map(|value| value.trim() == "1")
        .unwrap_or(false);
    let requested_cid = params
        .get("cid")
        .map(|value| value.trim().parse::<i64>().unwrap_or(0))
        .unwrap_or(0);
    let cid = if requested_cid > 0 {
        requested_cid
    } else {
        match state
            .bili
            .ensure_cid(&bvid, requested_cid, 1, &effective)
            .await
        {
            Ok(resolved) => resolved,
            Err(err) => {
                return (
                    StatusCode::BAD_GATEWAY,
                    format!("Stream error: {}", core_error_message(&err)),
                )
                    .into_response()
            }
        }
    };

    let first_resolve = if retry {
        state
            .bili
            .resolve_audio_url_fresh(&bvid, cid, target_qn, en_hires, &effective, true)
            .await
    } else {
        state
            .bili
            .resolve_audio_url(&bvid, cid, target_qn, en_hires, &effective)
            .await
    };
    let info = match first_resolve {
        Ok(info) => info,
        Err(err) => {
            return (
                StatusCode::BAD_GATEWAY,
                format!("Stream error: {}", core_error_message(&err)),
            )
                .into_response()
        }
    };

    let up_headers = state.bili.request_headers_cached(&effective);
    let cancel = state.cancel.child_token();
    let first_attempt = send_upstream_candidates(
        &state,
        &info.candidate_urls(),
        &up_headers,
        range_header.as_deref(),
        &cancel,
    )
    .await;
    let (final_info, upstream) = match first_attempt {
        Ok((_url, response)) => (info, response),
        Err(first_err) => {
            if cancel.is_cancelled() {
                return (
                    StatusCode::BAD_GATEWAY,
                    format!("Stream error: {first_err}"),
                )
                    .into_response();
            }
            match state
                .bili
                .resolve_audio_url_fresh(&bvid, cid, target_qn, en_hires, &effective, true)
                .await
            {
                Ok(refreshed) => match send_upstream_candidates(
                    &state,
                    &refreshed.candidate_urls(),
                    &up_headers,
                    range_header.as_deref(),
                    &cancel,
                )
                .await
                {
                    Ok((_url, response)) => (refreshed, response),
                    Err(err) => {
                        return (
                            StatusCode::BAD_GATEWAY,
                            format!("Stream error: {err}"),
                        )
                            .into_response()
                    }
                },
                Err(err) => {
                    return (
                        StatusCode::BAD_GATEWAY,
                        format!("Stream error: {}", core_error_message(&err)),
                    )
                        .into_response()
                }
            }
        }
    };

    let quality_label = if final_info.quality.is_empty() {
        "AAC".to_string()
    } else {
        final_info.quality.clone()
    };
    let mut extra_headers = vec![
        ("x-biliwave-cache", "MISS".to_string()),
        ("x-biliwave-quality", quality_label),
        (
            "access-control-expose-headers",
            "X-BiliWave-Preview, X-BiliWave-Quality, X-BiliWave-Cache".to_string(),
        ),
    ];
    if final_info.is_preview {
        extra_headers.push(("x-biliwave-preview", "1".to_string()));
    }
    proxy_stream_response(
        upstream,
        extra_headers,
        None,
        Some(final_info.mime.clone()),
        cancel,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn collection_track(cid: i64, page: i64, collection_id: Option<&str>) -> Track {
        let mut track = Track {
            cid,
            page,
            ..Track::default()
        };
        if let Some(collection_id) = collection_id {
            track.extra.insert(
                "collectionId".to_string(),
                serde_json::Value::String(collection_id.to_string()),
            );
        }
        track
    }

    #[test]
    fn ensure_cid_page_uses_page_one_for_cross_bv_collection_track_with_zero_cid() {
        assert_eq!(ensure_cid_page(&collection_track(0, 5, Some("bili_season_1"))), 1);
        // 同 BV 多 P 的真实分 P 号保持原样。
        assert_eq!(ensure_cid_page(&collection_track(0, 5, None)), 5);
        // cid 已有效时无需走 ensure_cid，page 原样。
        assert_eq!(ensure_cid_page(&collection_track(123, 5, Some("bili_season_1"))), 5);
        assert_eq!(ensure_cid_page(&collection_track(0, 5, Some("   "))), 5);
    }

    #[test]
    fn guess_audio_mime_recognizes_mp4_fallback() {
        assert_eq!(guess_audio_mime(FsPath::new("tr_1.mp4")), "video/mp4");
        assert_eq!(guess_audio_mime(FsPath::new("tr_1.m4a")), "audio/mp4");
    }
}
