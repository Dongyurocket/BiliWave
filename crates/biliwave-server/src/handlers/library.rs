//! 曲库、曲目、歌单、设置与缓存清理路由处理器。

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path as FsPath, PathBuf};
use std::sync::Arc;

use axum::body::Bytes;
use axum::extract::{Multipart, Path, Query, State};
use axum::http::StatusCode;
use axum::response::Response;
use biliwave_core::{
    parse_priority_up_mid, smart_clean_meta, CoreError, EnrichedTrack, PriorityUp, Track,
    TrackImportItem, DEFAULT_PRIORITY_UP_TAG,
};
use serde_json::{json, Map, Value};

use crate::handlers::{
    core_error_message, core_error_response, core_error_status, error_response,
    generate_prefixed_id, json_response, parse_json_object, query_i64, string_field, unix_now,
};
use crate::state::{lock_unpoison, AppState, KEY_BILI_JCT, KEY_DEDE_USER_ID, KEY_SESSDATA};

const ALLOWED_LOCAL_EXTENSIONS: [&str; 7] = [
    ".mp3", ".wav", ".flac", ".m4a", ".ogg", ".aac", ".webm",
];

/// `GET /api/health`：服务健康检查（`DEC-02`：保留 `version: "1.0.0"` 兼容冻结契约，新增 `appVersion`、`capabilities` 与损坏降级状态 `CD-05`）。
pub(crate) async fn health(State(state): State<Arc<AppState>>) -> Response {
    let (tracks, degraded_from_corrupt, corrupt_backup_path) = {
        let store = lock_unpoison(&state.store);
        (
            store.tracks().len(),
            store.is_degraded_from_corrupt(),
            store
                .corrupt_backup_path()
                .map(|path| path.to_string_lossy().to_string()),
        )
    };
    let yt_dlp_configured = crate::handlers::extras::is_ytdlp_configured(&state);
    json_response(json!({
        "ok": true,
        "app": "BiliWave",
        "version": "1.0.0",
        "appVersion": env!("CARGO_PKG_VERSION"),
        "tracks": tracks,
        "degradedFromCorrupt": degraded_from_corrupt,
        "corruptBackupPath": corrupt_backup_path,
        "capabilities": {
            "whisperTranscribe": false,
            "ytDlpConfigured": yt_dlp_configured,
        },
    }))
}

/// 以单次 `read_dir` 生成文件名集合，替代每曲目多次同步 `stat`（`BW-062`）。
fn cached_audio_names_from_dir(dir: &FsPath) -> HashSet<String> {
    let mut names = HashSet::new();
    let Ok(entries) = std::fs::read_dir(dir) else {
        return names;
    };
    for entry in entries.flatten() {
        let Ok(meta) = entry.metadata() else {
            continue;
        };
        if meta.is_file() && meta.len() > 4096 {
            names.insert(entry.file_name().to_string_lossy().to_string());
        }
    }
    names
}

fn cached_audio_name_matches(names: &HashSet<String>, track: &Track) -> bool {
    let mut keys = [track.id.as_str(), track.cache_key.as_deref().unwrap_or("")];
    for key in keys.iter_mut() {
        if key.is_empty() {
            continue;
        }
        for ext in biliwave_core::cache::AUDIO_CACHE_EXTENSIONS {
            if names.contains(&format!("{key}{ext}")) {
                return true;
            }
        }
    }
    false
}

/// `GET /api/library`：返回脱敏设置、曲目（带缓存状态）、歌单与损坏降级保护状态（`CD-05`）。
pub(crate) async fn get_library(State(state): State<Arc<AppState>>) -> Response {
    let (tracks, playlists, degraded_from_corrupt, corrupt_backup_path) = {
        let store = lock_unpoison(&state.store);
        (
            store.tracks().to_vec(),
            store.playlists().to_vec(),
            store.is_degraded_from_corrupt(),
            store
                .corrupt_backup_path()
                .map(|path| path.to_string_lossy().to_string()),
        )
    };
    // BW-062：单次 read_dir 在 spawn_blocking 中建立文件名 HashSet，消除 8N 次 Tokio 线程同步 stat。
    let cache_for_names = state.cache.clone();
    let cached_audio_names = tokio::task::spawn_blocking(move || {
        cached_audio_names_from_dir(cache_for_names.audio_dir())
    })
    .await
    .unwrap_or_default();
    let enriched: Vec<EnrichedTrack> = tracks
        .iter()
        .map(|track| {
            let cached = if track.source == "local" {
                track.is_cached(&state.cache)
            } else {
                cached_audio_name_matches(&cached_audio_names, track)
            };
            EnrichedTrack::from_track(track, cached, state.is_caching(track.effective_cache_key()))
        })
        .collect();
    let settings = state.settings_view();
    let cache = state.cache.compute_cache_stats();
    json_response(json!({
        "tracks": enriched,
        "playlists": playlists,
        "settings": settings,
        "cache": cache,
        "degradedFromCorrupt": degraded_from_corrupt,
        "corruptBackupPath": corrupt_backup_path,
    }))
}

/// `POST /api/ups`：向优先聚合列表追加 UP 主（可选拉取昵称）。
pub(crate) async fn ups_add(State(state): State<Arc<AppState>>, body: Bytes) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let raw = string_field(&map, "input").unwrap_or_default();
    let Some(mid) = parse_priority_up_mid(&raw) else {
        return error_response(
            StatusCode::BAD_REQUEST,
            "请粘贴 B 站 UP 主空间链接或数字 UID",
        );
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
    let name = state.bili.fetch_up_card_name(mid, &effective).await;

    let ups = {
        let mut store = lock_unpoison(&state.store);
        // BW-096：上锁后二次去重，防止并发 POST /api/ups 穿透释放锁前的预检。
        if store.settings().priority_ups.iter().any(|up| up.mid == mid) {
            return json_response(json!({
                "priorityUps": store.settings().priority_ups.clone(),
                "message": "该 UP 已在聚合列表中",
            }));
        }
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
    let mut parsed_items: Vec<TrackImportItem> = Vec::with_capacity(raw_items.len());
    for raw in &raw_items {
        let item = match TrackImportItem::from_value(raw) {
            Ok(item) => item,
            Err(err) => return error_response(StatusCode::BAD_REQUEST, core_error_message(&err)),
        };
        parsed_items.push(item);
    }

    // 针对缺失 cid 的 B 站条目做受限并发补齐（Semaphore=4），同时完整保留调用方传入的合集归组元数据与序号。
    let needs_cid = parsed_items
        .iter()
        .any(|item| item.source == "bilibili" && !item.bvid.is_empty() && item.cid == 0);
    let items: Vec<TrackImportItem> = if !needs_cid {
        parsed_items
    } else {
        let sem = Arc::new(tokio::sync::Semaphore::new(4));
        let mut tasks = tokio::task::JoinSet::new();
        for (idx, mut item) in parsed_items.into_iter().enumerate() {
            if item.source == "bilibili" && !item.bvid.is_empty() && item.cid == 0 {
                let bili = state.bili.clone();
                let eff = effective.clone();
                let sem_clone = Arc::clone(&sem);
                tasks.spawn(async move {
                    let _permit = sem_clone.acquire_owned().await;
                    if let Ok(view) = bili.resolve_view(Some(&item.bvid), None, &eff).await {
                        // BW-053：与 FFI 共用核心统一 `cid` 补齐逻辑（按 `item.page` 精确匹配分 P）。
                        let _ = biliwave_core::apply_cid_backfill(&mut item, &view.items);
                    }
                    (idx, item)
                });
            } else {
                tasks.spawn(async move { (idx, item) });
            }
        }
        let mut ordered = Vec::with_capacity(raw_items.len());
        while let Some(joined) = tasks.join_next().await {
            if let Ok(pair) = joined {
                ordered.push(pair);
            }
        }
        ordered.sort_by_key(|(idx, _)| *idx);
        ordered.into_iter().map(|(_, item)| item).collect()
    };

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
    let mut duplicate_files: Vec<String> = Vec::new();
    // BW-068：现有本地音频的内容哈希，用于重复本地导入检测（同内容重复导入给出明确提示）。
    let mut existing_local_hashes: HashSet<String> = HashSet::new();
    {
        let store = lock_unpoison(&state.store);
        for existing in store.tracks() {
            if existing.source != "local" {
                continue;
            }
            if let Some(local_path) = existing.local_path.as_deref() {
                if let Ok(hash) = biliwave_core::update::sha256_file_hex(FsPath::new(local_path)) {
                    existing_local_hashes.insert(hash);
                }
            }
        }
    }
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
        let uploaded_hash = biliwave_core::update::sha256_file_hex(&dest).unwrap_or_default();
        if !uploaded_hash.is_empty() && existing_local_hashes.contains(&uploaded_hash) {
            duplicate_files.push(filename.clone());
            let _ = tokio::fs::remove_file(&dest).await;
            written_paths.pop();
            continue;
        }
        if !uploaded_hash.is_empty() {
            existing_local_hashes.insert(uploaded_hash);
        }

        let stem = FsPath::new(&filename)
            .file_stem()
            .map(|stem| stem.to_string_lossy().to_string())
            .unwrap_or_else(|| filename.clone());
        let track = Track {
            id: tid,
            source: "local".to_string(),
            bvid: String::new(),
            cid: 0,
            page: 1,
            title: stem,
            artist: "本地音乐".to_string(),
            album: String::new(),
            cover: String::new(),
            duration: 0,
            source_url: String::new(),
            favorite: false,
            trim_start: 0.0,
            trim_end: 0.0,
            play_count: 0,
            added_at: unix_now(),
            local_path: Some(dest.to_string_lossy().to_string()),
            cache_key: None,
            is_chapter: None,
            lyric_offset: None,
            quality: None,
            extra: BTreeMap::new(),
        };
        pending_tracks.push(track);
    }

    if !pending_tracks.is_empty() {
        let save_result = {
            let mut store = lock_unpoison(&state.store);
            let was_dirty = store.is_dirty();
            let added_ids: HashSet<String> =
                pending_tracks.iter().map(|track| track.id.clone()).collect();
            // 使用 splice(0..0, ..) 保持多文件上传原顺序 [A, B, C]，并在落盘失败回滚时恢复原始脏标记（CD-15）。
            store
                .document_mut()
                .tracks
                .splice(0..0, pending_tracks.iter().cloned());
            match store.save() {
                Ok(()) => Ok(()),
                Err(err) => {
                    store
                        .document_mut()
                        .tracks
                        .retain(|track| !added_ids.contains(&track.id));
                    store.set_dirty(was_dirty);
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
    json_response(json!({
        "added": added,
        "duplicateCount": duplicate_files.len(),
        "duplicates": duplicate_files,
    }))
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
            // 先只读计算需要修改的条目，确认有真实变更后再调 document_mut()，避免无变更置脏（CD-05）。
            let updates: Vec<(usize, String, Option<String>)> = store
                .tracks()
                .iter()
                .enumerate()
                .filter_map(|(idx, track)| {
                    if !ids.contains(&track.id) {
                        return None;
                    }
                    let (new_title, new_artist) = smart_clean_meta(&track.title, &track.artist);
                    if !new_title.is_empty()
                        && (new_title != track.title
                            || (!new_artist.is_empty() && new_artist != track.artist))
                    {
                        let artist_update = if !new_artist.is_empty() {
                            Some(new_artist)
                        } else {
                            None
                        };
                        Some((idx, new_title, artist_update))
                    } else {
                        None
                    }
                })
                .collect();
            let changed = updates.len();
            if changed > 0 {
                let tracks_mut = &mut store.document_mut().tracks;
                for (idx, new_title, new_artist) in updates {
                    tracks_mut[idx].title = new_title;
                    if let Some(artist) = new_artist {
                        tracks_mut[idx].artist = artist;
                    }
                }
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
///
/// - 确认曲目存在前绝不调用 `document_mut()`（`CD-05`）；
/// - 取消在途后台下载并在 `LibraryStore` 锁外于 `spawn_blocking` + `enforce_lock` 下清理文件（`CD-10`）。
pub(crate) async fn delete_track(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> Response {
    let (removed_track, active_cache_keys) = {
        let mut store = lock_unpoison(&state.store);
        let Some(index) = store.tracks().iter().position(|track| track.id == id) else {
            return error_response(StatusCode::NOT_FOUND, "曲目不存在");
        };
        if store.is_degraded_from_corrupt() {
            return core_error_response(&CoreError::InvalidArgument(
                "曲库文件损坏，已进入只读保护模式以防覆盖原数据，请先恢复备份或在界面确认重建后再保存"
                    .to_string(),
            ));
        }
        let prev_doc = store.document().clone();
        let was_dirty = store.is_dirty();
        let doc = store.document_mut();
        let track = doc.tracks.remove(index);
        for playlist in &mut doc.playlists {
            playlist.track_ids.retain(|tid| tid != &id);
        }
        if let Err(err) = store.save() {
            *store.document_mut() = prev_doc;
            store.set_dirty(was_dirty);
            return core_error_response(&err);
        }
        let active_keys = store.active_cache_keys();
        (track, active_keys)
    };

    // BW-057：只取消该曲目自己的、无其他曲目共享的在途后台下载，绝不误杀其他曲目缓存。
    let removed_cache_key = removed_track.effective_cache_key().to_string();
    if !active_cache_keys.contains(&removed_cache_key) {
        state.cancel_cache_download_for_key(&removed_cache_key);
    }

    let local_path = if removed_track.source == "local" {
        removed_track
            .local_path
            .as_deref()
            .filter(|local| {
                biliwave_core::resolve_managed_local_path(local, &state.local_audio_dir).is_some()
            })
            .map(str::to_string)
    } else {
        None
    };

    let _enforce_guard = state.cache_tasks.enforce_lock.lock().await;
    let cache = state.cache.clone();
    let track_id = removed_track.id;
    let cache_key = removed_track.cache_key;
    let stats = tokio::task::spawn_blocking(move || {
        cache.cleanup_track_files_with_refcheck(
            &track_id,
            cache_key.as_deref(),
            local_path.as_deref(),
            &active_cache_keys,
        );
        cache.compute_cache_stats()
    })
    .await
    .unwrap_or_else(|_| state.cache.compute_cache_stats());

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

/// `PATCH /api/settings`：
/// - 校验 `ytDlpPath`（本地非 UNC 绝对路径 + `yt-dlp` 文件名，`CD-06`）；
/// - 支持 `acknowledgeCorruptLibrary: true` 显式解锁损坏降级保护态（`CD-05` / `DEC-4`，不新增 HTTP 路由）；
/// - 仅在 `Mutex<LibraryStore>` 内提交设置文档，缓存限额淘汰在释放锁后于 `spawn_blocking` + `enforce_lock` 下执行（`CD-10`）；
/// - 传入空 `sessdata` 时同步清空 `settings.user` 并失效认证缓存（`C-P1-6`）。
pub(crate) async fn patch_settings(
    State(state): State<Arc<AppState>>,
    body: Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let mut patch_map = map;

    // 特殊一次性确认标志：用户确认从损坏降级态以空曲库继续并解锁保存（不写入 settings.extra）。
    let acknowledge_corrupt = match patch_map.remove("acknowledgeCorruptLibrary") {
        Some(Value::Bool(flag)) => flag,
        Some(_) => {
            return error_response(
                StatusCode::BAD_REQUEST,
                "字段 `acknowledgeCorruptLibrary` 必须是布尔值",
            )
        }
        None => false,
    };

    // CD-06：校验 ytDlpPath（空串或 null 视为清除，否则强制本地非 UNC 绝对路径 + yt-dlp 文件名）。
    let mut clear_ytdlp_path = false;
    if let Some(ytdlp_val) = patch_map.get("ytDlpPath").cloned() {
        match ytdlp_val {
            Value::Null => {
                patch_map.remove("ytDlpPath");
                clear_ytdlp_path = true;
            }
            Value::String(raw) => {
                match crate::handlers::extras::validate_ytdlp_setting_path(&raw) {
                    Ok(None) => {
                        patch_map.remove("ytDlpPath");
                        clear_ytdlp_path = true;
                    }
                    Ok(Some(valid)) => {
                        patch_map.insert(
                            "ytDlpPath".to_string(),
                            Value::String(valid.to_string_lossy().to_string()),
                        );
                    }
                    Err(message) => {
                        return error_response(StatusCode::BAD_REQUEST, message);
                    }
                }
            }
            _ => {
                return error_response(
                    StatusCode::BAD_REQUEST,
                    "字段 `ytDlpPath` 必须是字符串或 null",
                );
            }
        }
    }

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
    let (prev_settings, max_cache_mb, degraded_from_corrupt) = {
        let mut store = lock_unpoison(&state.store);
        if acknowledge_corrupt {
            if let Err(err) = store.acknowledge_corrupt_reset() {
                return core_error_response(&err);
            }
        }
        let was_dirty = store.is_dirty();
        let prev_settings = store.settings().clone();
        if clear_ytdlp_path && store.settings().extra.contains_key("ytDlpPath") {
            store.document_mut().settings.extra.remove("ytDlpPath");
        }
        let max_cache_mb = if !patch_map.is_empty() || clear_ytdlp_path {
            match store.patch_settings_document(Value::Object(patch_map)) {
                Ok((_, mc)) => mc,
                Err(err) => {
                    if clear_ytdlp_path {
                        store.document_mut().settings = prev_settings;
                        // BW-058：恢复 document_mut 置上的脏标记，避免回滚后仍被当作脏数据刷盘。
                        store.set_dirty(was_dirty);
                    }
                    return core_error_response(&err);
                }
            }
        } else {
            None
        };
        (prev_settings, max_cache_mb, store.is_degraded_from_corrupt())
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

    // CD-10：在释放 LibraryStore 锁后，经 enforce_lock + spawn_blocking 执行磁盘缓存淘汰与统计。
    let cache = if let Some(mc) = max_cache_mb {
        if mc == 0 {
            state.invalidate_cache_downloads();
        }
        let _enforce_guard = state.cache_tasks.enforce_lock.lock().await;
        let cache_mgr = state.cache.clone();
        tokio::task::spawn_blocking(move || {
            cache_mgr.enforce_cache_limit(mc);
            cache_mgr.compute_cache_stats()
        })
        .await
        .unwrap_or_else(|_| state.cache.compute_cache_stats())
    } else {
        let cache_mgr = state.cache.clone();
        tokio::task::spawn_blocking(move || cache_mgr.compute_cache_stats())
            .await
            .unwrap_or_else(|_| state.cache.compute_cache_stats())
    };

    let settings = state.settings_view();
    json_response(json!({
        "settings": settings,
        "cache": cache,
        "degradedFromCorrupt": degraded_from_corrupt,
    }))
}

/// `POST /api/cache/clear`：取消在途下载后在 `spawn_blocking` + `enforce_lock` 下清空音频缓存（`CD-10`）。
pub(crate) async fn cache_clear(State(state): State<Arc<AppState>>) -> Response {
    state.invalidate_cache_downloads();
    let _enforce_guard = state.cache_tasks.enforce_lock.lock().await;
    let cache_mgr = state.cache.clone();
    let cache = tokio::task::spawn_blocking(move || cache_mgr.clear_audio_cache())
        .await
        .unwrap_or_else(|_| state.cache.compute_cache_stats());
    json_response(json!({ "ok": true, "cache": cache }))
}
