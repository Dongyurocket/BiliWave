//! 歌词路由处理器：`/api/tracks/{id}/lyrics*`。
//!
//! ADR-004：桌面轻量化版不打包 `faster-whisper`，转写接口固定返回 501 中文提示。

use std::collections::HashMap;
use std::sync::Arc;

use axum::body::Bytes;
use axum::extract::{Path, Query, State};
use axum::http::StatusCode;
use axum::response::Response;
use biliwave_core::{CoreError, Track};
use serde_json::{json, Value};

use crate::handlers::{
    core_error_response, error_response, is_safe_track_id, json_response, parse_json_object,
    query_string,
};
use crate::state::{lock_unpoison, AppState};

fn find_track(state: &Arc<AppState>, track_id: &str) -> Option<Track> {
    let store = lock_unpoison(&state.store);
    store.get_track(track_id).cloned()
}

/// `GET /api/tracks/{id}/lyrics`：读取缓存或在线匹配歌词。
pub(crate) async fn get_lyrics(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    if id == "preview" {
        return get_preview_lyrics(state, params).await;
    }
    let Some(track) = find_track(&state, &id) else {
        return error_response(StatusCode::NOT_FOUND, "曲目不存在");
    };
    let custom_query = query_string(&params, "q");
    let refresh = params
        .get("refresh")
        .map(|value| value.trim() == "1")
        .unwrap_or(false);
    let effective = state.effective_settings();
    match state
        .lyrics
        .resolve_lyrics(&track, &effective, custom_query, refresh)
        .await
    {
        Ok(payload) => {
            state.cache.enforce_aux_cache_limits();
            json_response(payload.to_value())
        }
        Err(err) => core_error_response(&err),
    }
}

/// 保留 ID `preview` 试听歌词：`GET /api/tracks/preview/lyrics?bvid=...&cid=...&title=...&artist=...`。
///
/// 构造临时内存曲目参与多源歌词匹配，不读写 `LibraryStore`，也不落盘自定义歌词文件。
async fn get_preview_lyrics(
    state: Arc<AppState>,
    params: HashMap<String, String>,
) -> Response {
    let Some(bvid) = params
        .get("bvid")
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty())
    else {
        return error_response(StatusCode::BAD_REQUEST, "缺少 bvid 参数");
    };
    if !is_safe_track_id(&bvid) {
        return error_response(StatusCode::BAD_REQUEST, "无效的 bvid 参数");
    }
    let requested_cid = params
        .get("cid")
        .map(|value| value.trim().parse::<i64>().unwrap_or(0))
        .unwrap_or(0);
    let effective = state.effective_settings();
    let cid = if requested_cid > 0 {
        requested_cid
    } else {
        state
            .bili
            .ensure_cid(&bvid, requested_cid, 1, &effective)
            .await
            .unwrap_or(requested_cid)
    };
    let track = Track {
        id: format!("preview_{bvid}_{cid}"),
        source: "bilibili".to_string(),
        bvid,
        cid,
        page: 1,
        title: query_string(&params, "title").unwrap_or("").to_string(),
        artist: query_string(&params, "artist").unwrap_or("").to_string(),
        ..Track::default()
    };
    let custom_query = query_string(&params, "q");
    let refresh = params
        .get("refresh")
        .map(|value| value.trim() == "1")
        .unwrap_or(false);
    match state
        .lyrics
        .resolve_lyrics(&track, &effective, custom_query, refresh)
        .await
    {
        Ok(payload) => {
            state.cache.enforce_aux_cache_limits();
            json_response(payload.to_value())
        }
        Err(err) => core_error_response(&err),
    }
}

/// `GET /api/tracks/{id}/lyrics/search`：拉取多源歌词候选列表。
pub(crate) async fn search_lyrics_candidates(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let Some(track) = find_track(&state, &id) else {
        return error_response(StatusCode::NOT_FOUND, "曲目不存在");
    };
    let custom_query = query_string(&params, "q");
    let effective = state.effective_settings();
    match state
        .lyrics
        .search_candidates(&track, &effective, custom_query)
        .await
    {
        Ok(response) => match serde_json::to_value(response) {
            Ok(value) => json_response(value),
            Err(err) => error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("序列化歌词候选失败：{err}"),
            ),
        },
        Err(err) => core_error_response(&err),
    }
}

/// `POST /api/tracks/{id}/lyrics`：保存手动选择或自定义文本歌词。
pub(crate) async fn save_lyrics(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    body: Bytes,
) -> Response {
    let Some(track) = find_track(&state, &id) else {
        return error_response(StatusCode::NOT_FOUND, "曲目不存在");
    };
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let body_value = Value::Object(map);
    match state
        .lyrics
        .save_track_lyrics(&track, &body_value)
        .await
    {
        Ok(payload) => {
            state.cache.enforce_aux_cache_limits();
            json_response(payload.to_value())
        }
        Err(CoreError::InvalidArgument(message)) => {
            error_response(StatusCode::BAD_REQUEST, message)
        }
        Err(CoreError::Parse(message)) => error_response(StatusCode::BAD_REQUEST, message),
        Err(err) => core_error_response(&err),
    }
}

/// `DELETE /api/tracks/{id}/lyrics`：删除常规与自定义歌词缓存。
pub(crate) async fn delete_lyrics(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> Response {
    if !is_safe_track_id(&id) {
        return error_response(StatusCode::BAD_REQUEST, "无效的曲目 id");
    }
    if let Err(err) = state.lyrics.delete_track_lyrics(&id) {
        return core_error_response(&err);
    }
    json_response(json!({ "ok": true }))
}

/// `POST /api/tracks/{id}/lyrics/transcribe`：ADR-004 固定 501 降级提示（与曲目是否存在无关）。
pub(crate) async fn transcribe_lyrics(
    State(_state): State<Arc<AppState>>,
    Path(_id): Path<String>,
) -> Response {
    error_response(
        StatusCode::NOT_IMPLEMENTED,
        "桌面轻量化版未内置本地 AI 语音转写（faster-whisper）",
    )
}
