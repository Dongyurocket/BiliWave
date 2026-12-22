//! 曲库、曲目、歌单、设置与缓存清理路由处理器。

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path as FsPath, PathBuf};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use axum::body::Bytes;
use axum::extract::{Multipart, Path, Query, State};
use axum::http::StatusCode;
use axum::response::Response;
use biliwave_core::{
    build_request_headers, smart_clean_meta, CoreError, EnrichedTrack, PriorityUp, Track,
    TrackImportItem,
};
use regex::Regex;
use serde_json::{json, Map, Value};

use crate::handlers::{
    core_error_message, core_error_response, core_error_status, error_response, generate_prefixed_id,
    json_response, parse_json_object, query_i64, string_field, unix_now,
};
use crate::state::{
    apply_bili_headers, lock_unpoison, AppState, KEY_BILI_JCT, KEY_DEDE_USER_ID, KEY_SESSDATA,
};

const ALLOWED_LOCAL_EXTENSIONS: [&str; 7] = [
    ".mp3", ".wav", ".flac", ".m4a", ".ogg", ".aac", ".webm",
];

const DEFAULT_PRIORITY_UP_TAG: &str = "关注 UP";

/// `GET /api/health`：服务健康检查（`DEC-02`：保留 `version: "1.0.0"` 兼容冻结契约，新增 `appVersion` 与 `capabilities`）。
pub(crate) async fn health(State(state): State<Arc<AppState>>) -> Response {
    let tracks = {
        let store = lock_unpoison(&state.store);
        store.tracks().len()
    };
    let yt_dlp_configured = crate::handlers::extras::is_ytdlp_configured(&state);
    json_response(json!({
        "ok": true,
        "app": "BiliWave",
        "version": "1.0.0",
        "appVersion": env!("CARGO_PKG_VERSION"),
        "tracks": tracks,
        "capabilities": {
            "whisperTranscribe": false,
            "ytDlpConfigured": yt_dlp_configured,
        },
    }))
}

/// `GET /api/library`：返回脱敏设置、曲目（带缓存状态）与歌单。
pub(crate) async fn get_library(State(state): State<Arc<AppState>>) -> Response {
    let (tracks, playlists) = {
        let store = lock_unpoison(&state.store);
        (store.tracks().to_vec(), store.playlists().to_vec())
    };
    let enriched: Vec<EnrichedTrack> = tracks.iter().map(|track| state.enrich_track(track)).collect();
    let settings = state.settings_view();
    let cache = state.cache.compute_cache_stats();
    json_response(json!({
        "tracks": enriched,
        "playlists": playlists,
        "settings": settings,
        "cache": cache,
    }))
}

fn regex_up_mid() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?:space\.bilibili\.com/|uid[:=]?)?(\d{4,18})").expect("UP 主 UID 正则合法")
    })
}

/// `POST /api/ups`：向优先聚合列表追加 UP 主（可选拉取昵称）。
pub(crate) async fn ups_add(State(state): State<Arc<AppState>>, body: Bytes) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let raw = string_field(&map, "input").unwrap_or_default();
    let Some(captures) = regex_up_mid().captures(raw.trim()) else {
        return error_response(
            StatusCode::BAD_REQUEST,
            "请粘贴 B 站 UP 主空间链接或数字 UID",
        );
    };
    let mid = match captures
        .get(1)
        .and_then(|matched| matched.as_str().parse::<i64>().ok())
    {
        Some(mid) => mid,
        None => {
            return error_response(
                StatusCode::BAD_REQUEST,
                "请粘贴 B 站 UP 主空间链接或数字 UID",
            )
        }
    };

    let current_ups = {
        let store = lock_unpoison(&state.store);
        store.settings().priority_ups.clone()
    };
    if current_ups.iter().any(|up| up.mid == mid) {
        return json_response(json!({
            "priorityUps": current_ups,
            "message": "该 UP 已在聚合列表中",
        }));
    }

    let effective = state.effective_settings();
    let mut name = format!("UP {mid}");
    let base = state.bili.endpoints().api_base.trim_end_matches('/').to_string();
    let url = format!("{base}/x/web-interface/card?mid={mid}");
    let request = apply_bili_headers(state.http.get(&url), &build_request_headers(&effective))
        .timeout(Duration::from_secs(10));
    if let Ok(response) = request.send().await {
        if let Ok(payload) = response.json::<Value>().await {
            if let Some(candidate) = payload
                .get("data")
                .and_then(|data| data.get("card"))
                .and_then(|card| card.get("name"))
                .and_then(Value::as_str)
                .filter(|text| !text.trim().is_empty())
            {
                name = candidate.trim().to_string();
            }
        }
    }

    let ups = {
        let mut store = lock_unpoison(&state.store);
        let settings = &mut store.document_mut().settings;
        settings.priority_ups.push(PriorityUp {
            mid,
            name,
            tag: DEFAULT_PRIORITY_UP_TAG.to_string(),
        });
        let ups = settings.priority_ups.clone();
        if let Err(err) = store.save() {
            return core_error_response(&err);
        }
        ups
    };
    json_response(json!({ "priorityUps": ups }))
}

/// `DELETE /api/ups/{mid}`：从优先聚合列表移除指定 mid。
pub(crate) async fn ups_delete(
    State(state): State<Arc<AppState>>,
    Path(mid_raw): Path<String>,
) -> Response {
    let Ok(mid) = mid_raw.trim().parse::<i64>() else {
        return error_response(StatusCode::BAD_REQUEST, "无效的 UP 主 mid");
    };
    let ups = {
        let mut store = lock_unpoison(&state.store);
        let settings = &mut store.document_mut().settings;
        settings.priority_ups.retain(|up| up.mid != mid);
        let ups = settings.priority_ups.clone();
        if let Err(err) = store.save() {
            return core_error_response(&err);
        }
        ups
    };
    json_response(json!({ "priorityUps": ups }))
}

/// `GET /api/recommend`：聚合推荐流。
pub(crate) async fn recommend(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let mode = params
        .get("mode")
        .cloned()
        .unwrap_or_else(|| "ups".to_string());
    let page = query_i64(&params, "page", 1).max(1);
    let mid = params
        .get("mid")
        .cloned()
        .unwrap_or_else(|| "all".to_string());
    let order = params
        .get("order")
        .cloned()
        .unwrap_or_else(|| "click".to_string());
    let effective = state.effective_settings();
    match state
        .bili
        .fetch_recommend(&mode, page, &mid, &order, &effective)
        .await
    {
        Ok(result) => match serde_json::to_value(result) {
            Ok(value) => json_response(value),
            Err(err) => error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("序列化推荐结果失败：{err}"),
            ),
        },
        Err(err) => error_response(
            StatusCode::BAD_GATEWAY,
            format!("拉取音乐推荐失败：{}", core_error_message(&err)),
        ),
    }
}

/// `GET /api/search`：优先 UP 聚合 + 全站搜索。
pub(crate) async fn search(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let q = params
        .get("q")
        .map(|value| value.trim().to_string())
        .unwrap_or_default();
    if q.is_empty() {
        return error_response(StatusCode::BAD_REQUEST, "请输入搜索关键词");
    }
    let page = query_i64(&params, "page", 1).max(1);
    let mut order = params
        .get("order")
        .map(|value| value.trim().to_string())
        .unwrap_or_default();
    if order.is_empty() {
        order = "totalrank".to_string();
    }
    if !matches!(
        order.as_str(),
        "totalrank" | "click" | "dm" | "stow" | "pubdate"
    ) {
        order = "totalrank".to_string();
    }
    let effective = state.effective_settings();
    match state.bili.search_music(&q, page, &order, &effective).await {
        Ok(result) => match serde_json::to_value(result) {
            Ok(value) => json_response(value),
            Err(err) => error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("序列化搜索结果失败：{err}"),
            ),
        },
        Err(CoreError::InvalidArgument(message)) => {
            error_response(StatusCode::BAD_REQUEST, message)
        }
        Err(err) => error_response(
            StatusCode::BAD_GATEWAY,
            format!("搜索 B 站音乐失败：{}", core_error_message(&err)),
        ),
    }
}

/// `POST /api/tracks/import`：补齐缺失 cid 后导入曲目并可新建歌单。
pub(crate) async fn import_tracks(
    State(state): State<Arc<AppState>>,
    body: Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let raw_items = map
        .get("items")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    if raw_items.is_empty() {
        return error_response(StatusCode::BAD_REQUEST, "没有可导入的曲目");
    }
    let playlist_id = string_field(&map, "playlistId").filter(|value| !value.is_empty());
    let new_playlist_name = string_field(&map, "newPlaylistName")
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty());

    let effective = state.effective_settings();
    let mut items: Vec<TrackImportItem> = Vec::with_capacity(raw_items.len());
    for raw in &raw_items {
        let mut item = match TrackImportItem::from_value(raw) {
            Ok(item) => item,
            Err(err) => return error_response(StatusCode::BAD_REQUEST, core_error_message(&err)),
        };
        if item.source == "bilibili" && !item.bvid.is_empty() && item.cid == 0 {
            if let Ok(view) = state
                .bili
                .resolve_view(Some(&item.bvid), None, &effective)
                .await
            {
                if let Some(first) = view.items.into_iter().next() {
                    item.source = first.source;
                    item.bvid = first.bvid;
                    item.cid = first.cid;
                    item.page = first.page;
                    item.title = first.title;
                    item.artist = first.artist;
                    item.album = first.album.unwrap_or_default();
                    item.cover = first.cover;
                    item.duration = first.duration;
                    item.source_url = first.source_url;
                }
            }
        }
        items.push(item);
    }

    let result = {
        let mut store = lock_unpoison(&state.store);
        match store.import_tracks(
            &items,
            playlist_id.as_deref(),
            new_playlist_name.as_deref(),
        ) {
            Ok(result) => result,
            Err(CoreError::InvalidArgument(message)) => {
                return error_response(StatusCode::BAD_REQUEST, message)
            }
            Err(err) => return core_error_response(&err),
        }
    };
    let added: Vec<EnrichedTrack> = result
        .added
        .iter()
        .map(|track| state.enrich_track(track))
        .collect();
    json_response(json!({
        "added": added,
        "playlist": result.playlist,
    }))
}

async fn rollback_uploaded_files(paths: &[PathBuf]) {
    for path in paths {
        let _ = tokio::fs::remove_file(path).await;
    }
}

/// `POST /api/tracks/upload_local`：接收 `files` 表单字段并流式保存本地音频。
///
/// 校验非空文件，任一文件读取/写盘/落库失败时自动回滚本批次已写入的全部文件（`C-P1-4`）。
pub(crate) async fn upload_local(
    State(state): State<Arc<AppState>>,
    mut multipart: Multipart,
) -> Response {
    let mut pending_tracks: Vec<Track> = Vec::new();
    let mut written_paths: Vec<PathBuf> = Vec::new();
    loop {
        let mut field = match multipart.next_field().await {
            Ok(Some(field)) => field,
            Ok(None) => break,
            Err(_) => {
                rollback_uploaded_files(&written_paths).await;
                return error_response(StatusCode::BAD_REQUEST, "解析上传表单失败");
            }
        };
        if field.name() != Some("files") {
            continue;
        }
        let filename = field
            .file_name()
            .filter(|name| !name.is_empty())
            .map(str::to_string)
            .unwrap_or_else(|| {
                format!(
                    "audio_{}.mp3",
                    &uuid::Uuid::new_v4().simple().to_string()[..6]
                )
            });
        let ext = FsPath::new(&filename)
            .extension()
            .map(|ext| format!(".{}", ext.to_string_lossy().to_lowercase()))
            .filter(|ext| ext.len() > 1)
            .unwrap_or_else(|| ".mp3".to_string());
        if !ALLOWED_LOCAL_EXTENSIONS.contains(&ext.as_str()) {
            continue;
        }
        let tid = generate_prefixed_id("tr_");
        let dest = state.local_audio_dir.join(format!("{tid}{ext}"));
        if let Some(parent) = dest.parent() {
            if let Err(err) = tokio::fs::create_dir_all(parent).await {
                rollback_uploaded_files(&written_paths).await;
                return error_response(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    format!("创建本地音频目录失败：{err}"),
                );
            }
        }
        let mut file = match tokio::fs::File::create(&dest).await {
            Ok(file) => file,
            Err(err) => {
                rollback_uploaded_files(&written_paths).await;
                return error_response(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    format!("创建本地音频文件失败：{err}"),
                );
            }
        };
        written_paths.push(dest.clone());
        use tokio::io::AsyncWriteExt;
        let mut bytes_written: u64 = 0;
        loop {
            match field.chunk().await {
                Ok(Some(chunk)) => {
                    if let Err(err) = file.write_all(&chunk).await {
                        drop(file);
                        rollback_uploaded_files(&written_paths).await;
                        return error_response(
                            StatusCode::INTERNAL_SERVER_ERROR,
                            format!("写入本地音频失败：{err}"),
                        );
                    }
                    bytes_written = bytes_written.saturating_add(chunk.len() as u64);
                }
                Ok(None) => break,
                Err(_) => {
                    drop(file);
                    rollback_uploaded_files(&written_paths).await;
                    return error_response(StatusCode::BAD_REQUEST, "读取上传音频分片失败");
                }
            }
        }
        if let Err(err) = file.flush().await {
            drop(file);
            rollback_uploaded_files(&written_paths).await;
            return error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("刷新本地音频失败：{err}"),
            );
        }
        drop(file);
        if bytes_written == 0 {
            rollback_uploaded_files(&written_paths).await;
            return error_response(StatusCode::BAD_REQUEST, "上传的音频文件不能为空");
        }

        let stem = FsPath::new(&filename)
            .file_stem()
            .map(|stem| stem.to_string_lossy().to_string())
            .unwrap_or_else(|| filename.clone());
        let mut track = Track::default();
        track.id = tid;
        track.source = "local".to_string();
        track.bvid = String::new();
        track.cid = 0;
        track.page = 1;
        track.title = stem;
        track.artist = "本地音乐".to_string();
        track.album = String::new();
        track.cover = String::new();
        track.duration = 0;
        track.source_url = String::new();
        track.favorite = false;
        track.trim_start = 0.0;
        track.trim_end = 0.0;
        track.play_count = 0;
        track.added_at = unix_now();
        track.local_path = Some(dest.to_string_lossy().to_string());
        track.cache_key = None;
        track.is_chapter = None;
        track.lyric_offset = None;
        track.quality = None;
        track.extra = BTreeMap::new();
        pending_tracks.push(track);
    }

    if !pending_tracks.is_empty() {
        let save_result = {
            let mut store = lock_unpoison(&state.store);
            let added_ids: HashSet<String> =
                pending_tracks.iter().map(|track| track.id.clone()).collect();
            for track in &pending_tracks {
                store.document_mut().tracks.insert(0, track.clone());
            }
            match store.save() {
                Ok(()) => Ok(()),
                Err(err) => {
                    store
                        .document_mut()
                        .tracks
                        .retain(|track| !added_ids.contains(&track.id));
                    Err(err)
                }
            }
        };
        if let Err(err) = save_result {
            rollback_uploaded_files(&written_paths).await;
            return core_error_response(&err);
        }
    }
    let added: Vec<EnrichedTrack> = pending_tracks
        .iter()
        .map(|track| state.enrich_track(track))
        .collect();
    json_response(json!({ "added": added }))
}

/// `PATCH /api/tracks/{id}`：按白名单更新曲目字段。
pub(crate) async fn patch_track(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    body: Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let track = {
        let mut store = lock_unpoison(&state.store);
        match store.patch_track(&id, Value::Object(map)) {
            Ok(track) => track,
            Err(CoreError::NotFound(_)) => {
                return error_response(StatusCode::NOT_FOUND, "曲目不存在")
            }
            Err(err) => return core_error_response(&err),
        }
    };
    let enriched = state.enrich_track(&track);
    json_response(json!({ "track": enriched }))
}

/// `POST /api/tracks/clean_names`：清洗全部或指定 id 曲目的标题与歌手。
pub(crate) async fn clean_names(
    State(state): State<Arc<AppState>>,
    body: Bytes,
) -> Response {
    let map = if body.is_empty() {
        Map::new()
    } else {
        match parse_json_object(&body) {
            Ok(map) => map,
            Err(response) => return response,
        }
    };
    let ids: Option<HashSet<String>> = match map.get("ids") {
        Some(Value::Array(items)) => {
            let set: HashSet<String> = items
                .iter()
                .filter_map(|item| item.as_str().map(str::to_string))
                .collect();
            if set.is_empty() {
                None
            } else {
                Some(set)
            }
        }
        _ => None,
    };

    let changed = {
        let mut store = lock_unpoison(&state.store);
        if let Some(ids) = &ids {
            let mut changed = 0usize;
            for track in store.document_mut().tracks.iter_mut() {
                if !ids.contains(&track.id) {
                    continue;
                }
                let (new_title, new_artist) = smart_clean_meta(&track.title, &track.artist);
                if !new_title.is_empty()
                    && (new_title != track.title
                        || (!new_artist.is_empty() && new_artist != track.artist))
                {
                    track.title = new_title;
                    if !new_artist.is_empty() {
                        track.artist = new_artist;
                    }
                    changed += 1;
                }
            }
            if changed > 0 {
                if let Err(err) = store.save() {
                    return core_error_response(&err);
                }
            }
            changed
        } else {
            match store.try_clean_all_track_names() {
                Ok(count) => count,
                Err(err) => return core_error_response(&err),
            }
        }
    };
    json_response(json!({ "changed": changed }))
}

/// `POST /api/tracks/{id}/split_chapters`：按官方章节/简介时间戳拆分为章节曲目。
pub(crate) async fn split_chapters(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> Response {
    let track = {
        let store = lock_unpoison(&state.store);
        store.get_track(&id).cloned()
    };
    let Some(track) = track else {
        return error_response(StatusCode::BAD_REQUEST, "仅支持 B 站视频拆分");
    };
    if track.source != "bilibili" || track.bvid.is_empty() {
        return error_response(StatusCode::BAD_REQUEST, "仅支持 B 站视频拆分");
    }
    let effective = state.effective_settings();
    let timeline = match state.bili.fetch_chapters_for_track(&track, &effective).await {
        Ok(timeline) => timeline,
        Err(err) => {
            let status = match &err {
                CoreError::InvalidArgument(_) => StatusCode::BAD_REQUEST,
                _ => core_error_status(&err),
            };
            return error_response(status, core_error_message(&err));
        }
    };
    let result = {
        let mut store = lock_unpoison(&state.store);
        match store.split_track_into_chapters(&id, &timeline) {
            Ok(result) => result,
            Err(err) => return core_error_response(&err),
        }
    };
    let enriched: Vec<EnrichedTrack> = result
        .tracks
        .iter()
        .map(|track| state.enrich_track(track))
        .collect();
    json_response(json!({
        "count": result.count,
        "playlist": result.playlist,
        "tracks": enriched,
    }))
}

/// `DELETE /api/tracks/{id}`：删除曲目、清理歌单引用与缓存/本地文件。
pub(crate) async fn delete_track(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> Response {
    let stats = {
        let mut store = lock_unpoison(&state.store);
        // 双重防线（C-P1-1）：若本地曲目的 local_path 经 canonicalize 后不在受管 local_audio_dir 内，
        // 先剥离该路径再删除曲目，确保绝不触碰受管目录外的任何文件。
        if let Some(track) = store
            .document_mut()
            .tracks
            .iter_mut()
            .find(|track| track.id == id)
        {
            if let Some(local) = track.local_path.as_deref() {
                if biliwave_core::resolve_managed_local_path(local, &state.local_audio_dir)
                    .is_none()
                {
                    track.local_path = None;
                }
            }
        }
        match store.delete_track(&id, &state.cache) {
            Ok(stats) => stats,
            Err(CoreError::NotFound(_)) => {
                return error_response(StatusCode::NOT_FOUND, "曲目不存在")
            }
            Err(err) => return core_error_response(&err),
        }
    };
    json_response(json!({ "ok": true, "cache": stats }))
}

/// `POST /api/playlists`：新建歌单。
pub(crate) async fn create_playlist(
    State(state): State<Arc<AppState>>,
    body: Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let name = string_field(&map, "name").unwrap_or_default();
    if name.trim().is_empty() {
        return error_response(StatusCode::BAD_REQUEST, "歌单名不能为空");
    }
    let playlist = {
        let mut store = lock_unpoison(&state.store);
        match store.create_playlist(&name) {
            Ok(playlist) => playlist,
            Err(err) => return core_error_response(&err),
        }
    };
    json_response(json!({ "playlist": playlist }))
}

/// `PATCH /api/playlists/{id}`：重命名、增删曲目引用或设置歌单级可选 `defaultPlayMode`
/// （支持 `list_loop` / `shuffle` / `single` / `order_once`、`sequence` 归一化为 `list_loop`，
/// 传入 `""` / `"follow_global"` / `null` 清除该字段；非法值返回 400）。
pub(crate) async fn patch_playlist(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    body: Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let playlist = {
        let mut store = lock_unpoison(&state.store);
        match store.patch_playlist(&id, Value::Object(map)) {
            Ok(playlist) => playlist,
            Err(CoreError::NotFound(_)) => {
                return error_response(StatusCode::NOT_FOUND, "歌单不存在")
            }
            Err(err) => return core_error_response(&err),
        }
    };
    json_response(json!({ "playlist": playlist }))
}

/// `DELETE /api/playlists/{id}`：幂等删除歌单。
pub(crate) async fn delete_playlist(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> Response {
    let result = {
        let mut store = lock_unpoison(&state.store);
        store.delete_playlist(&id)
    };
    if let Err(err) = result {
        return core_error_response(&err);
    }
    json_response(json!({ "ok": true }))
}

fn credential_value_as_string(value: &Value) -> String {
    match value {
        Value::String(text) => text.clone(),
        Value::Null => String::new(),
        other => other.to_string(),
    }
}

fn apply_credential_update(
    state: &AppState,
    key: &str,
    value: Option<&str>,
) -> Result<(), CoreError> {
    match value {
        Some(trimmed) if !trimmed.is_empty() => state.credentials.save(key, trimmed),
        _ => state.credentials.delete(key),
    }
}

/// `PATCH /api/settings`：先校验并提交设置补丁，再原子同步凭据存储，避免非法补丁脏写凭据（`C-P1-4`）；
/// 传入空 `sessdata` 时同步清空 `settings.user` 并失效认证缓存（`C-P1-6`）。
pub(crate) async fn patch_settings(
    State(state): State<Arc<AppState>>,
    body: Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let mut patch_map = map;

    let sessdata_patch = patch_map.remove("sessdata").map(|value| {
        let text = credential_value_as_string(&value);
        text.trim().to_string()
    });
    let bili_jct_patch = patch_map.remove("biliJct").map(|value| {
        let text = credential_value_as_string(&value);
        text.trim().to_string()
    });
    let dede_user_id_patch = patch_map.get("dedeUserId").map(|value| {
        let text = credential_value_as_string(value);
        text.trim().to_string()
    });
    let credentials_changed = sessdata_patch.is_some() || bili_jct_patch.is_some();

    // 传空 sessdata 时同步清理 settings.user（对齐 server.py 契约 C-P1-6）。
    if matches!(sessdata_patch.as_deref(), Some("")) && !patch_map.contains_key("user") {
        patch_map.insert("user".to_string(), Value::Null);
    }

    // 先快照当前设置并校验/应用非敏感补丁，失败时凭据存储零副作用。
    let (prev_settings, cache) = {
        let mut store = lock_unpoison(&state.store);
        let prev_settings = store.settings().clone();
        match store.patch_settings(Value::Object(patch_map), &state.cache) {
            Ok(result) => (prev_settings, result.cache),
            Err(err) => return core_error_response(&err),
        }
    };

    let prev_sess = if sessdata_patch.is_some() {
        state.credentials.load(KEY_SESSDATA).ok().flatten()
    } else {
        None
    };
    let prev_jct = if bili_jct_patch.is_some() {
        state.credentials.load(KEY_BILI_JCT).ok().flatten()
    } else {
        None
    };
    let prev_dede = if dede_user_id_patch.is_some() {
        state.credentials.load(KEY_DEDE_USER_ID).ok().flatten()
    } else {
        None
    };

    let cred_result = (|| -> Result<(), CoreError> {
        if let Some(trimmed) = sessdata_patch.as_deref() {
            apply_credential_update(&state, KEY_SESSDATA, Some(trimmed))?;
        }
        if let Some(trimmed) = bili_jct_patch.as_deref() {
            apply_credential_update(&state, KEY_BILI_JCT, Some(trimmed))?;
        }
        if let Some(trimmed) = dede_user_id_patch.as_deref() {
            apply_credential_update(&state, KEY_DEDE_USER_ID, Some(trimmed))?;
        }
        Ok(())
    })();

    if let Err(err) = cred_result {
        if sessdata_patch.is_some() {
            let _ = apply_credential_update(&state, KEY_SESSDATA, prev_sess.as_deref());
        }
        if bili_jct_patch.is_some() {
            let _ = apply_credential_update(&state, KEY_BILI_JCT, prev_jct.as_deref());
        }
        if dede_user_id_patch.is_some() {
            let _ = apply_credential_update(&state, KEY_DEDE_USER_ID, prev_dede.as_deref());
        }
        let mut store = lock_unpoison(&state.store);
        store.document_mut().settings = prev_settings;
        let _ = store.save();
        return error_response(
            StatusCode::INTERNAL_SERVER_ERROR,
            core_error_message(&err),
        );
    }

    if credentials_changed {
        state.bili.clear_auth_caches();
    }

    let settings = state.settings_view();
    json_response(json!({ "settings": settings, "cache": cache }))
}

/// `POST /api/cache/clear`：清空音频缓存（含 `.part`）。
pub(crate) async fn cache_clear(State(state): State<Arc<AppState>>) -> Response {
    let cache = state.cache.clear_audio_cache();
    json_response(json!({ "ok": true, "cache": cache }))
}
