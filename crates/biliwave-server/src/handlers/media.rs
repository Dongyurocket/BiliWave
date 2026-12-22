//! 媒体相关路由处理器：封面、清晰度、视频流代理与音频流（本地/缓存/在线 Range）。

use std::collections::HashMap;
use std::path::Path as FsPath;
use std::sync::Arc;

use axum::body::{Body, Bytes};
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, HeaderName, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use biliwave_core::{build_request_headers, Track};
use tokio::io::{AsyncReadExt, AsyncSeekExt, SeekFrom};
use tokio_util::io::ReaderStream;
use url::Url;

use crate::handlers::extras::{resolve_via_ytdlp, YtdlpError};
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

/// 解析单个 `Range: bytes=...` 区间（多段请求仅取第一段）。
fn parse_range_header(value: Option<&str>, size: u64) -> RangeOutcome {
    let Some(value) = value else {
        return RangeOutcome::Full;
    };
    let value = value.trim();
    if value.is_empty() {
        return RangeOutcome::Full;
    }
    let Some(spec) = value.strip_prefix("bytes=") else {
        // 非 bytes 单位按规范忽略 Range，返回完整内容。
        return RangeOutcome::Full;
    };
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

/// 以流式方式返回文件内容并支持单段 HTTP Range（200/206/416）。
async fn file_response(
    path: &FsPath,
    range: Option<&str>,
    content_type: Option<String>,
    extra_headers: Vec<(&'static str, String)>,
) -> Response {
    let metadata = match tokio::fs::metadata(path).await {
        Ok(metadata) if metadata.is_file() => metadata,
        _ => return StatusCode::NOT_FOUND.into_response(),
    };
    let size = metadata.len();
    let content_type = content_type.unwrap_or_else(|| mime_guess::from_path(path).first_or_octet_stream().to_string());
    let outcome = parse_range_header(range, size);

    let (status, start, length, content_range) = match outcome {
        RangeOutcome::Unsatisfiable => {
            let mut response = StatusCode::RANGE_NOT_SATISFIABLE.into_response();
            insert_str_header(response.headers_mut(), "content-range", format!("bytes */{size}"));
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

    let mut file = match tokio::fs::File::open(path).await {
        Ok(file) => file,
        Err(_) => return StatusCode::NOT_FOUND.into_response(),
    };
    if start != 0 && file.seek(SeekFrom::Start(start)).await.is_err() {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    }
    let reader = file.take(length);
    let stream = ReaderStream::new(reader);
    let mut response = Response::new(Body::from_stream(stream));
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

/// 构造透传上游状态码与流式响应的代理响应（不落盘）。
fn proxy_stream_response(
    upstream: reqwest::Response,
    extra_headers: Vec<(&'static str, String)>,
    force_content_type: Option<String>,
    default_mime: Option<String>,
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
            upstream_content_type
                .filter(|value| {
                    let lowered = value.to_lowercase();
                    !value.is_empty() && !lowered.contains("octet-stream")
                })
        })
        .or(default_mime);

    let mut response = Response::new(Body::from_stream(upstream.bytes_stream()));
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

/// 更新曲目 cid 并保存（忽略保存失败，与基线一致）。
fn update_track_cid(state: &Arc<AppState>, id: &str, cid: i64) {
    let mut store = lock_unpoison(&state.store);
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

/// `GET /api/cover/{id}`：优先命中本地封面缓存，未命中则代理拉取并落盘。
pub(crate) async fn cover(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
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
            vec![("cache-control", "public, max-age=86400".to_string())],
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
    let Ok(parsed) = Url::parse(&cover_url) else {
        return StatusCode::BAD_GATEWAY.into_response();
    };
    if (parsed.scheme() != "http" && parsed.scheme() != "https")
        || parsed.host_str().map(str::is_empty).unwrap_or(true)
    {
        return StatusCode::BAD_GATEWAY.into_response();
    }
    let request = apply_bili_headers(
        state
            .http
            .get(parsed.as_str())
            .header(reqwest::header::ACCEPT_ENCODING, "identity"),
        &base_bili_headers(),
    );
    let upstream = match request.send().await {
        Ok(response) => response,
        Err(_) => return StatusCode::BAD_GATEWAY.into_response(),
    };
    let status = upstream.status();
    if status.as_u16() != 200 {
        return StatusCode::from_u16(status.as_u16())
            .map(|code| code.into_response())
            .unwrap_or_else(|_| StatusCode::BAD_GATEWAY.into_response());
    }
    let raw_content_type = upstream
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .unwrap_or("image/jpeg")
        .to_string();
    let content_type = raw_content_type
        .split(';')
        .next()
        .unwrap_or("image/jpeg")
        .trim()
        .to_string();
    let lowered = content_type.to_lowercase();
    let extension = if lowered.contains("png") {
        ".png"
    } else if lowered.contains("webp") {
        ".webp"
    } else {
        ".jpg"
    };
    let bytes: Bytes = match upstream.bytes().await {
        Ok(bytes) => bytes,
        Err(_) => return StatusCode::BAD_GATEWAY.into_response(),
    };
    let out_path = state.cache.cover_dir().join(format!("{id}{extension}"));
    if let Some(parent) = out_path.parent() {
        let _ = tokio::fs::create_dir_all(parent).await;
    }
    if let Err(err) = tokio::fs::write(&out_path, &bytes).await {
        return error_response(
            StatusCode::INTERNAL_SERVER_ERROR,
            format!("写入封面缓存失败：{err}"),
        );
    }
    let mut response = Response::new(Body::from(bytes));
    let headers = response.headers_mut();
    if let Ok(value) = HeaderValue::from_str(&content_type) {
        headers.insert(header::CONTENT_TYPE, value);
    }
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
) -> Response {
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
    if cid == 0 && !track.bvid.is_empty() {
        if let Ok(view) = state
            .bili
            .resolve_view(Some(&track.bvid), None, &effective)
            .await
        {
            if let Some(first) = view.items.first() {
                cid = first.cid;
                if cid != track.cid {
                    update_track_cid(&state, &id, cid);
                }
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

/// `GET /api/video_stream/{id}`：Range 透传的 MV 视频流代理（不落盘）。
pub(crate) async fn video_stream(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    headers: HeaderMap,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let Some(track) = get_track(&state, &id) else {
        return (StatusCode::NOT_FOUND, "MV not available for this track").into_response();
    };
    if track.source != "bilibili" || track.bvid.is_empty() {
        return (StatusCode::NOT_FOUND, "MV not available for this track").into_response();
    }
    let effective = state.effective_settings();
    let target_qn = match params.get("qn").map(|value| value.trim()) {
        Some(value) if !value.is_empty() => value.parse::<i64>().unwrap_or(0),
        _ => effective.preferred_qn,
    };
    let mut cid = track.cid;
    if cid == 0 {
        if let Ok(view) = state
            .bili
            .resolve_view(Some(&track.bvid), None, &effective)
            .await
        {
            if let Some(first) = view.items.first() {
                cid = first.cid;
                if cid != track.cid {
                    update_track_cid(&state, &id, cid);
                }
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
    let mut request = apply_bili_headers(
        state
            .http
            .get(&info.url)
            .header(reqwest::header::ACCEPT_ENCODING, "identity"),
        &build_request_headers(&effective),
    );
    if let Some(range) = header_string(&headers, header::RANGE) {
        request = request.header(reqwest::header::RANGE, range);
    }
    let upstream = match request.send().await {
        Ok(response) => response,
        Err(err) => {
            return (
                StatusCode::BAD_GATEWAY,
                format!("Video stream error: {err}"),
            )
                .into_response()
        }
    };
    proxy_stream_response(upstream, Vec::new(), Some("video/mp4".to_string()), None)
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

/// `GET /api/stream/{id}`：本地曲目、本地缓存 HIT 与在线代理 MISS（Range 200/206）。
pub(crate) async fn stream(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    headers: HeaderMap,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let Some(track) = get_track(&state, &id) else {
        return (StatusCode::NOT_FOUND, "Track not found").into_response();
    };
    let range_header = header_string(&headers, header::RANGE);

    // 1. 本地导入音频
    if track.source == "local" {
        let Some(local_path) = track
            .local_path
            .as_deref()
            .filter(|path| !path.is_empty())
        else {
            return (StatusCode::NOT_FOUND, "Local file missing").into_response();
        };
        let path = FsPath::new(local_path);
        if !path.is_file() {
            return (StatusCode::NOT_FOUND, "Local file missing").into_response();
        }
        return file_response(path, range_header.as_deref(), None, Vec::new()).await;
    }

    let effective = state.effective_settings();
    let target_qn = match params.get("qn").map(|value| value.trim()) {
        Some(value) if !value.is_empty() => value.parse::<i64>().unwrap_or(0),
        _ => effective.preferred_qn,
    };
    let en_hires = match params.get("hires") {
        Some(value) => value.trim() == "1",
        None => effective.enable_hi_res,
    };
    let use_cache = (target_qn == 0 || target_qn >= 112) && en_hires;
    let mut cached_audio = if use_cache {
        state
            .cache
            .get_cached_audio_path(&id, track.cache_key.as_deref())
    } else {
        None
    };

    // 大会员缓存升级检查：已有非 hires 缓存时尝试升级为 Hi-Res FLAC。
    if let Some(cached_path) = cached_audio.clone() {
        if track.source == "bilibili"
            && !track.bvid.is_empty()
            && track.cid != 0
            && user_is_vip(&effective)
        {
            let is_hires = cached_path
                .file_name()
                .map(|name| name.to_string_lossy().ends_with(".hires.m4a"))
                .unwrap_or(false);
            if !is_hires {
                if let Ok(info) = state
                    .bili
                    .resolve_audio_url(&track.bvid, track.cid, target_qn, en_hires, &effective)
                    .await
                {
                    if info.ext == ".hires.m4a" {
                        let _ = tokio::fs::remove_file(&cached_path).await;
                        cached_audio = None;
                    }
                }
            }
        }
    }

    // 2. 本地缓存命中
    if let Some(path) = cached_audio {
        let content_type = guess_audio_mime(&path);
        return file_response(
            &path,
            range_header.as_deref(),
            Some(content_type),
            vec![("x-biliwave-cache", "HIT".to_string())],
        )
        .await;
    }

    // 3. 在线代理（Range 透传 + 后台静默缓存）
    let (audio_url, default_mime, cache_ext, up_headers, quality_label) =
        if track.source == "bilibili" {
            let mut cid = track.cid;
            if cid == 0 && !track.bvid.is_empty() {
                if let Ok(view) = state
                    .bili
                    .resolve_view(Some(&track.bvid), None, &effective)
                    .await
                {
                    if let Some(first) = view.items.first() {
                        cid = first.cid;
                        if cid != track.cid {
                            update_track_cid(&state, &id, cid);
                        }
                    }
                }
            }
            let info = match state
                .bili
                .resolve_audio_url(&track.bvid, cid, target_qn, en_hires, &effective)
                .await
            {
                Ok(info) => info,
                Err(err) => {
                    return (
                        StatusCode::BAD_GATEWAY,
                        format!("Stream error: {}", core_error_message(&err)),
                    )
                        .into_response()
                }
            };
            if !info.quality.is_empty() && track.quality.as_deref() != Some(info.quality.as_str())
            {
                let mut store = lock_unpoison(&state.store);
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
            let quality_label = if !info.quality.is_empty() {
                info.quality.clone()
            } else {
                track.quality.clone().unwrap_or_else(|| "AAC".to_string())
            };
            (
                info.url,
                info.mime,
                info.ext,
                build_request_headers(&effective),
                quality_label,
            )
        } else {
            match resolve_via_ytdlp(&state, &track.source_url).await {
                Ok(value) => {
                    let direct = value
                        .get("items")
                        .and_then(serde_json::Value::as_array)
                        .and_then(|items| items.first())
                        .and_then(|item| item.get("directUrl"))
                        .and_then(serde_json::Value::as_str)
                        .unwrap_or("")
                        .to_string();
                    if direct.is_empty() {
                        return (
                            StatusCode::BAD_GATEWAY,
                            "Stream error: 未获取到外部直链".to_string(),
                        )
                            .into_response();
                    }
                    (
                        direct,
                        "audio/mp4".to_string(),
                        ".m4a".to_string(),
                        base_bili_headers(),
                        track.quality.clone().unwrap_or_else(|| "AAC".to_string()),
                    )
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
            }
        };

    if use_cache && effective.auto_cache {
        state.spawn_background_cache(
            track.clone(),
            audio_url.clone(),
            cache_ext,
            effective.clone(),
        );
    }

    let mut request = apply_bili_headers(
        state
            .http
            .get(&audio_url)
            .header(reqwest::header::ACCEPT_ENCODING, "identity"),
        &up_headers,
    );
    if let Some(range) = range_header.as_deref() {
        request = request.header(reqwest::header::RANGE, range);
    }
    let upstream = match request.send().await {
        Ok(response) => response,
        Err(err) => {
            return (
                StatusCode::BAD_GATEWAY,
                format!("Stream error: {err}"),
            )
                .into_response()
        }
    };
    proxy_stream_response(
        upstream,
        vec![
            ("x-biliwave-cache", "MISS".to_string()),
            ("x-biliwave-quality", quality_label),
        ],
        None,
        Some(default_mime),
    )
}
