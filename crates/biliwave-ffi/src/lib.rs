//! UniFFI bridge exposing `biliwave-core` to Android (Kotlin + Jetpack Compose + Media3).
//!
//! Credentials (`SESSDATA`, `bili_jct`, `DedeUserID`) are kept in-memory only inside
//! `BiliWaveFfiCore` (injected from Android Keystore) and are NEVER persisted in plaintext
//! to `library.json` or exported backups.

use std::collections::{BTreeMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{SystemTime, UNIX_EPOCH};

use biliwave_core::{
    apply_cid_backfill, build_default_http_client, clear_login_settings,
    extract_batch_video_inputs, extract_bili_cookie_fields, group_library_tracks,
    parse_priority_up_mid, resolve_managed_local_path, BiliClient, BiliEndpoints, BiliUserProfile,
    BuvidCache, CacheManager, CoreError, FavFolder, LibraryImportMode, LibrarySortOrder,
    LibraryStore, LyricsEndpoints, LyricsService, Playlist, PriorityUp, ResolveResult, Settings,
    Track, TrackImportItem, UpdateClient, UpdateEndpoints, UpdateTarget, WbiKeyCache,
    CORRUPT_LIBRARY_READONLY_MSG, DEFAULT_ORPHAN_PART_MAX_AGE, DEFAULT_PRIORITY_UP_TAG,
};
use serde_json::{json, Map, Value};
use tokio::runtime::Runtime;
use url::Url;

uniffi::setup_scaffolding!();

/// Structured error type exported over UniFFI to Kotlin (`BW-017`).
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiError {
    #[error("{detail}")]
    InvalidArgument { detail: String },
    #[error("{detail}")]
    NotFound { detail: String },
    #[error("{detail}")]
    Unauthorized { detail: String },
    #[error("{detail}")]
    RateLimited { detail: String },
    #[error("{detail}")]
    Network { detail: String },
    #[error("{detail}")]
    Upstream { detail: String },
    #[error("{detail}")]
    Io { detail: String },
    #[error("{detail}")]
    Parse { detail: String },
    #[error("{detail}")]
    CorruptLibrary { detail: String },
    #[error("{detail}")]
    Core { detail: String },
}

fn classify_upstream_error(message: String) -> FfiError {
    let lower = message.to_lowercase();
    if lower.contains("-352")
        || lower.contains("-412")
        || lower.contains("-799")
        || lower.contains("http 412")
        || lower.contains("http 429")
        || lower.contains("v_voucher")
        || message.contains("风控")
        || message.contains("限流")
        || message.contains("过于频繁")
    {
        return FfiError::RateLimited { detail: message };
    }
    if lower.contains("[network timeout")
        || lower.contains("[network connect")
        || lower.contains("[network error")
        || message.contains("请求超时")
        || message.contains("网络连接失败")
    {
        return FfiError::Network { detail: message };
    }
    FfiError::Upstream { detail: message }
}

impl From<CoreError> for FfiError {
    fn from(err: CoreError) -> Self {
        match err {
            CoreError::InvalidArgument(detail) => {
                if detail == CORRUPT_LIBRARY_READONLY_MSG
                    || (detail.contains("曲库文件损坏") && detail.contains("只读保护"))
                {
                    Self::CorruptLibrary { detail }
                } else {
                    Self::InvalidArgument { detail }
                }
            }
            CoreError::NotFound(detail) => Self::NotFound { detail },
            CoreError::Unauthorized(detail) => Self::Unauthorized { detail },
            CoreError::Parse(detail) => Self::Parse { detail },
            CoreError::Io { .. } => Self::Io {
                detail: err.to_string(),
            },
            CoreError::Upstream(detail) => classify_upstream_error(detail),
            CoreError::Credential(detail) => Self::Core { detail },
            CoreError::MissingPlatformDir(_) => Self::Core {
                detail: err.to_string(),
            },
        }
    }
}

impl From<serde_json::Error> for FfiError {
    fn from(err: serde_json::Error) -> Self {
        Self::Parse {
            detail: format!("JSON 序列化/解析失败：{err}"),
        }
    }
}

/// Acquires a mutex guard without permanently failing if a prior holder panicked (`BW-017`).
fn lock_unpoison<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// Sensitive Bilibili credentials held strictly in-memory (persisted only in Android Keystore).
#[derive(Clone, Default)]
struct RuntimeCredentials {
    sessdata: String,
    bili_jct: String,
    dede_user_id: String,
}

impl RuntimeCredentials {
    fn has_cookie(&self) -> bool {
        !self.sessdata.trim().is_empty()
    }

    fn apply_to_settings(&self, settings: &Settings) -> Settings {
        let mut effective = settings.clone();
        effective.sessdata = self.sessdata.clone();
        effective.bili_jct = self.bili_jct.clone();
        if !self.dede_user_id.trim().is_empty() {
            effective.dede_user_id = self.dede_user_id.clone();
        }
        effective
    }
}

/// Main thread-safe UniFFI facade wrapping `biliwave-core`.
#[derive(uniffi::Object)]
pub struct BiliWaveFfiCore {
    runtime: Runtime,
    store: Mutex<LibraryStore>,
    creds: Mutex<RuntimeCredentials>,
    cache: CacheManager,
    bili: BiliClient,
    lyrics: LyricsService,
    updater: UpdateClient,
    local_audio_dir: PathBuf,
}

#[uniffi::export]
impl BiliWaveFfiCore {
    /// Creates a new core instance rooted at Android's private `data_dir` and `cache_dir`.
    #[uniffi::constructor]
    pub fn new(data_dir: String, cache_dir: String) -> Result<Arc<Self>, FfiError> {
        Self::new_with_endpoints(data_dir, cache_dir, BiliEndpoints::default())
    }

    /// Returns core version banner (used to verify native `.so` load in Android logcat/UI).
    pub fn core_version(&self) -> String {
        format!("biliwave-core {} (UniFFI + rustls-tls)", env!("CARGO_PKG_VERSION"))
    }

    /// Injects decrypted credentials from Android Keystore into in-memory state (never saved to library.json).
    pub fn set_credentials(
        &self,
        sessdata: String,
        bili_jct: String,
        dede_user_id: String,
    ) -> Result<String, FfiError> {
        {
            let mut creds = self.lock_creds();
            creds.sessdata = sessdata.trim().to_string();
            creds.bili_jct = bili_jct.trim().to_string();
            creds.dede_user_id = dede_user_id.trim().to_string();
        }
        self.bili.clear_auth_caches();
        let store = self.lock_store();
        let settings = self.effective_settings_locked(&store);
        to_json_string(&settings.view())
    }

    /// Loads enriched tracks, playlists, redacted settings view, cache stats, and corrupt-library status as JSON.
    pub fn load_library_json(&self) -> Result<String, FfiError> {
        let store = self.lock_store();
        self.snapshot_json_locked(&store)
    }

    /// User-confirmed unlock after corrupt `library.json` fallback: preserves `.corrupt.*` backup,
    /// clears read-only degraded lock, persists atomically, and returns updated library snapshot JSON (`BW-002`).
    pub fn acknowledge_corrupt_reset_json(&self) -> Result<String, FfiError> {
        let store = self.lock_store();
        store.acknowledge_corrupt_reset()?;
        self.snapshot_json_locked(&store)
    }

    /// Groups library tracks using shared core `collection_grouper` (`BW-053`).
    pub fn group_library_tracks_json(
        &self,
        sort_order: String,
        search_query: String,
        collections_only: bool,
        reversed_keys_json: String,
    ) -> Result<String, FfiError> {
        let order = match sort_order.trim().to_ascii_lowercase().as_str() {
            "play_count_desc" | "played" => LibrarySortOrder::PlayCountDesc,
            "title_asc" | "title" => LibrarySortOrder::TitleAsc,
            "duration_desc" | "duration" => LibrarySortOrder::DurationDesc,
            _ => LibrarySortOrder::AddedDesc,
        };
        let reversed: HashSet<String> = if reversed_keys_json.trim().is_empty() {
            HashSet::new()
        } else {
            serde_json::from_str::<Vec<String>>(&reversed_keys_json)?
                .into_iter()
                .collect()
        };
        let store = self.lock_store();
        let all = store.tracks();
        let entries = group_library_tracks(all, all, order, &search_query, collections_only, &reversed);
        to_json_string(&entries)
    }

    /// Resolves a Bilibili URL, `b23.tv` short link, or BV/av identifier into candidates JSON.
    pub fn resolve_bilibili_url_json(&self, input: String) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let result = self.runtime.block_on(async {
            let parsed = self.bili.extract_bvid_and_page(&input).await;
            if parsed.bvid.is_none() && parsed.aid.is_none() {
                return Err(CoreError::InvalidArgument(
                    "请输入有效的 B 站视频链接、b23.tv 短链或 BV/av 号".to_string(),
                ));
            }
            self.bili
                .resolve_view(parsed.bvid.as_deref(), parsed.aid, &settings)
                .await
        })?;
        to_json_string(&result.items)
    }

    /// Resolves Bilibili input with the full 4-stage pipeline matching desktop `handlers/extras.rs::resolve`:
    /// 1) Collection / favorite / series link (`extract_collection_ref` -> `resolve_collection_ref`);
    /// 2) Batch multi-line / multi-token links (`extract_batch_video_inputs` len >= 2 -> `resolve_batch_inputs`,
    ///    falling back to `resolve_view` when only 1 non-collection video succeeded so `requestedPage` & `season` are preserved);
    /// 3) Single / multi-part video (`extract_bvid_and_page` -> `resolve_view`, including `ugc_season` probe & `requestedPage`).
    ///
    /// Returns full serialized `ResolveResult` JSON with `"requestedPage"` (`null` or page number).
    pub fn resolve_bilibili_input_v2_json(&self, input: String) -> Result<String, FfiError> {
        let raw = input.trim();
        if raw.is_empty() {
            return Err(CoreError::InvalidArgument(
                "请粘贴 B 站视频链接、合集/收藏夹链接或 BV/av 号".to_string(),
            )
            .into());
        }
        let settings = self.effective_settings();
        let value = self.runtime.block_on(async {
            // 1. Collection / favorite / series link
            if let Some(col_ref) = self.bili.extract_collection_ref(raw).await {
                let result = self.bili.resolve_collection_ref(&col_ref, &settings).await?;
                return serialize_resolve_result(result, None);
            }

            // 2. Batch multi-line / multi-token video links or BV/av identifiers
            let batch_inputs = extract_batch_video_inputs(raw);
            if batch_inputs.len() >= 2 {
                let result = self
                    .bili
                    .resolve_batch_inputs(&batch_inputs, &settings)
                    .await?;
                if result.items.len() == 1 && result.items[0].collection_id.is_none() {
                    let fallback_bvid = result.items[0].bvid.clone();
                    let mut requested_page = None;
                    for token in &batch_inputs {
                        let parsed = self.bili.extract_bvid_and_page(token).await;
                        if parsed.bvid.as_deref() == Some(fallback_bvid.as_str()) {
                            requested_page = parsed.page;
                            break;
                        }
                    }
                    if let Ok(single) = self
                        .bili
                        .resolve_view(Some(&fallback_bvid), None, &settings)
                        .await
                    {
                        return serialize_resolve_result(single, requested_page);
                    }
                }
                return serialize_resolve_result(result, None);
            }

            // 3. Single / multi-part Bilibili video (with ugc_season probe)
            let parsed = self.bili.extract_bvid_and_page(raw).await;
            if parsed.bvid.is_some() || parsed.aid.is_some() {
                let result = self
                    .bili
                    .resolve_view(parsed.bvid.as_deref(), parsed.aid, &settings)
                    .await?;
                return serialize_resolve_result(result, parsed.page);
            }

            // 4. Unrecognized input
            Err(FfiError::from(CoreError::InvalidArgument(
                "未识别到有效的 B 站视频链接、合集/收藏夹链接或 BV/av 号".to_string(),
            )))
        })?;
        to_json_string(&value)
    }

    /// Imports tracks (JSON array of `TrackImportItem`), optionally attaching to a playlist.
    ///
    /// Preserves legacy array return shape `[EnrichedTrack, ...]`; use [`Self::import_tracks_v2_json`]
    /// to also receive the created or target `playlist` object (`BW-056`).
    pub fn import_tracks_json(
        &self,
        items_json: String,
        playlist_id: Option<String>,
        new_playlist_name: Option<String>,
    ) -> Result<String, FfiError> {
        let (enriched, _playlist) =
            self.import_tracks_inner(items_json, playlist_id, new_playlist_name)?;
        to_json_string(&enriched)
    }

    /// Imports tracks in a single atomic transaction and returns `{"added": [...], "playlist": ...}`
    /// (including the newly created or targeted playlist when imported into a playlist, `BW-056` / `BW-023`).
    pub fn import_tracks_v2_json(
        &self,
        items_json: String,
        playlist_id: Option<String>,
        new_playlist_name: Option<String>,
    ) -> Result<String, FfiError> {
        let (enriched, playlist) =
            self.import_tracks_inner(items_json, playlist_id, new_playlist_name)?;
        to_json_string(&json!({
            "added": enriched,
            "playlist": playlist
        }))
    }

    /// Patches a track's editable fields (`title`, `artist`, `album`, `favorite`, `trimStart`, `trimEnd`, `lyricOffset`, `playCount`, `incrementPlayCount`, `collectionId`, `collectionTitle`).
    pub fn patch_track_json(&self, track_id: String, patch_json: String) -> Result<String, FfiError> {
        let mut patch_val: Value = serde_json::from_str(&patch_json)?;
        let mut store = self.lock_store();
        if let Some(obj) = patch_val.as_object_mut() {
            if obj.remove("incrementPlayCount").and_then(|v| v.as_bool()) == Some(true) {
                let current_count = store
                    .get_track(&track_id)
                    .map(|t| t.play_count)
                    .unwrap_or(0);
                obj.insert("playCount".to_string(), Value::from(current_count + 1));
            }
        }
        let updated = store.patch_track(&track_id, &patch_val)?;
        let enriched = store.enrich_track(&updated, &self.cache);
        to_json_string(&enriched)
    }

    /// Deletes a track, removes it from all playlists, cleans cache files (protecting shared chapter
    /// `cache_key` references via `LibraryStore::delete_track` -> `cleanup_track_files_with_refcheck`),
    /// and returns updated cache stats JSON.
    pub fn delete_track(&self, track_id: String) -> Result<String, FfiError> {
        let mut store = self.lock_store();
        let stats = store.delete_track(&track_id, &self.cache)?;
        let _ = self.lyrics.delete_track_lyrics(&track_id);
        to_json_string(&stats)
    }

    /// Runs `smart_clean_meta` across all library tracks and returns the number of cleaned tracks.
    pub fn clean_track_names(&self) -> Result<u32, FfiError> {
        let mut store = self.lock_store();
        let count = store.try_clean_all_track_names()?;
        Ok(count as u32)
    }

    /// Runs `smart_clean_meta` across the specified track ID subset (empty JSON array cleans all tracks)
    /// and returns `{"cleaned": count, "tracks": [EnrichedTrack, ...]}` (`BW-056`).
    pub fn clean_track_names_by_ids_json(&self, track_ids_json: String) -> Result<String, FfiError> {
        let ids: Vec<String> = if track_ids_json.trim().is_empty() {
            Vec::new()
        } else {
            serde_json::from_str(&track_ids_json)?
        };
        let mut store = self.lock_store();
        let cleaned = store.try_clean_track_names_by_ids((!ids.is_empty()).then_some(&ids))?;
        let tracks = store.enriched_tracks(&self.cache);
        to_json_string(&json!({
            "cleaned": cleaned,
            "tracks": tracks
        }))
    }

    /// Splits a Bilibili compilation track into chapter tracks + playlist.
    pub fn split_chapters_json(&self, track_id: String) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store();
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store);
            (track, settings)
        };
        let timeline = self
            .runtime
            .block_on(self.bili.fetch_chapters_for_track(&track, &settings))?;
        let mut store = self.lock_store();
        let split = store.split_track_into_chapters(&track_id, &timeline)?;
        to_json_string(&split)
    }

    /// Creates a playlist with optional initial `track_ids_json` (JSON array of strings)
    /// in a single transaction + single atomic disk write (`C-P1-5`).
    pub fn create_playlist_json(
        &self,
        name: String,
        track_ids_json: String,
    ) -> Result<String, FfiError> {
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return Err(CoreError::InvalidArgument("歌单名不能为空".to_string()).into());
        }
        let raw_track_ids: Vec<String> = if track_ids_json.trim().is_empty() {
            Vec::new()
        } else {
            serde_json::from_str(&track_ids_json)?
        };
        let mut deduped = Vec::with_capacity(raw_track_ids.len());
        for tid in raw_track_ids {
            if !tid.is_empty() && !deduped.contains(&tid) {
                deduped.push(tid);
            }
        }
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        let id = format!("pl_{}", &uuid::Uuid::new_v4().simple().to_string()[..10]);
        let created = Playlist {
            id,
            name: trimmed.to_string(),
            track_ids: deduped,
            created_at: now,
            extra: BTreeMap::new(),
        };
        let mut store = self.lock_store();
        let saved = store.mutate_and_save(|doc| {
            doc.playlists.push(created.clone());
            Ok(created)
        })?;
        to_json_string(&saved)
    }

    /// Updates a playlist's name, ordered track ID list, and/or optional `defaultPlayMode`.
    ///
    /// Preserves the exact UniFFI signature `(playlist_id, name, track_ids_json)` for Android
    /// Kotlin binding compatibility. `track_ids_json` accepts EITHER:
    /// - A legacy JSON array of track IDs: `["tr_1", "tr_2"]`; OR
    /// - A JSON patch object: `{ "name"?: string, "trackIds"?: string[], "addTrackId"?: string,
    ///   "removeTrackId"?: string, "defaultPlayMode"?: "list_loop"|"shuffle"|"single"|"order_once"|"sequence"|"follow_global"|""|null }`.
    ///   Explicit `name` argument takes precedence over `"name"` inside the JSON object.
    ///   Passing `""`, `"follow_global"`, or explicit `null` for `defaultPlayMode` removes the key
    ///   from `Playlist.extra` (follow global); invalid values fail atomically without mutating state.
    pub fn update_playlist_json(
        &self,
        playlist_id: String,
        name: Option<String>,
        track_ids_json: Option<String>,
    ) -> Result<String, FfiError> {
        let mut patch_map = Map::new();
        let mut has_patch = false;

        if let Some(raw) = track_ids_json {
            let parsed: Value = serde_json::from_str(&raw)?;
            match parsed {
                Value::Array(items) => {
                    patch_map.insert("trackIds".to_string(), Value::Array(items));
                    has_patch = true;
                }
                Value::Object(obj) => {
                    for (key, value) in obj {
                        patch_map.insert(key, value);
                    }
                    has_patch = true;
                }
                _ => {
                    return Err(FfiError::InvalidArgument {
                        detail: "track_ids_json 必须是曲目 ID 数组或歌单补丁对象".to_string(),
                    });
                }
            }
        }
        if let Some(new_name) = name {
            patch_map.insert("name".to_string(), Value::String(new_name));
            has_patch = true;
        }

        let mut store = self.lock_store();
        let updated = if has_patch {
            store.patch_playlist(&playlist_id, Value::Object(patch_map))?
        } else {
            store
                .get_playlist(&playlist_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("歌单不存在"))?
        };
        to_json_string(&updated)
    }

    /// Deletes a playlist idempotently.
    pub fn delete_playlist(&self, playlist_id: String) -> Result<(), FfiError> {
        let mut store = self.lock_store();
        store.delete_playlist(&playlist_id)?;
        Ok(())
    }

    /// Patches non-sensitive settings in a single atomic write and returns updated `SettingsView` JSON (`BW-023`).
    pub fn patch_settings_json(&self, patch_json: String) -> Result<String, FfiError> {
        let mut val: Value = serde_json::from_str(&patch_json)?;
        if let Some(obj) = val.as_object_mut() {
            // Credentials must go through Keystore / login APIs, never raw settings patch.
            obj.remove("sessdata");
            obj.remove("biliJct");
        }
        let (view, max_cache_mb) = {
            let mut store = self.lock_store();
            let (_updated, max_cache_mb) = store.patch_settings_document(&val)?;
            let effective = self.effective_settings_locked(&store);
            (effective.view(), max_cache_mb)
        };
        if let Some(mc) = max_cache_mb {
            self.cache.enforce_cache_limit(mc);
        }
        to_json_string(&view)
    }

    /// Returns current cache stats JSON (`{ cachedCount, cachedBytes }`).
    pub fn get_cache_stats_json(&self) -> Result<String, FfiError> {
        let stats = self.cache.compute_cache_stats();
        to_json_string(&stats)
    }

    /// Clears audio cache directory (preserving active `.part` files) and returns updated cache stats JSON.
    pub fn clear_cache_json(&self) -> Result<String, FfiError> {
        let stats = self.cache.clear_audio_cache();
        to_json_string(&stats)
    }

    /// Resolves playable audio stream (local file, cached file, or Bilibili DASH CDN stream + headers).
    ///
    /// Preserves the existing UniFFI signature for Android Kotlin compatibility; delegates to
    /// [`Self::resolve_audio_stream_fresh_json`] with `force_refresh = false`.
    pub fn resolve_audio_stream_json(&self, track_id: String) -> Result<String, FfiError> {
        self.resolve_audio_stream_fresh_json(track_id, false)
    }

    /// Resolves playable audio stream with explicit `force_refresh` control (`C-P1-5`, `BW-004`, `BW-013`, `BW-015`, `BW-018`, `BW-056`):
    /// - Local/cached `file://` URLs are percent-encoded via `Url::from_file_path` (handles spaces/`#`/`%`);
    /// - Exposes enriched metadata (`qualities`, `activeQn`, `hasFlac`, `bitrate`, `codecs`, `isPreview`, `timelengthMs`, accurate `expiresAtEpochSec`);
    /// - Request headers carry shared SPI `buvid3`/`buvid4` fingerprints.
    pub fn resolve_audio_stream_fresh_json(
        &self,
        track_id: String,
        force_refresh: bool,
    ) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store();
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store);
            (track, settings)
        };

        // 1. Local imported audio file (strictly bounded within managed local_audio_dir)
        if let Some(local_path) = track.local_path.as_deref().filter(|p| !p.is_empty()) {
            if let Some(safe_path) = resolve_managed_local_path(local_path, &self.local_audio_dir) {
                let uri = path_to_file_url(&safe_path)?;
                return to_json_string(&json!({
                    "trackId": track.id,
                    "url": uri,
                    "backupUrls": [],
                    "mimeType": guess_mime_from_path(&safe_path),
                    "qualityLabel": track.quality.clone().unwrap_or_else(|| "本地音频".to_string()),
                    "isLocalFile": true,
                    "headers": {},
                    "expiresAtEpochSec": 0,
                    "qualities": [],
                    "activeQn": 0,
                    "hasFlac": false,
                    "bitrate": 0,
                    "codecs": "",
                    "isPreview": false,
                    "timelengthMs": Value::Null
                }));
            }
            if Path::new(local_path).exists() {
                return Err(FfiError::InvalidArgument {
                    detail: "本地音频路径越界，已拒绝读取".to_string(),
                });
            }
        }

        // 2. Cached audio file on disk (only when not force_refresh and quality preference matches cache policy)
        let use_cache = (settings.preferred_qn == 0 || settings.preferred_qn >= 112)
            && settings.enable_hi_res;
        if !force_refresh && use_cache {
            if let Some(cached_path) = self
                .cache
                .record_audio_hit(&track.id, track.cache_key.as_deref())
            {
                let uri = path_to_file_url(&cached_path)?;
                return to_json_string(&json!({
                    "trackId": track.id,
                    "url": uri,
                    "backupUrls": [],
                    "mimeType": guess_mime_from_path(&cached_path),
                    "qualityLabel": track.quality.clone().unwrap_or_else(|| "已缓存".to_string()),
                    "isLocalFile": true,
                    "headers": {},
                    "expiresAtEpochSec": 0,
                    "qualities": [],
                    "activeQn": 0,
                    "hasFlac": false,
                    "bitrate": 0,
                    "codecs": "",
                    "isPreview": false,
                    "timelengthMs": Value::Null
                }));
            }
        }

        // 3. Direct Bilibili DASH audio stream with authenticated + SPI buvid headers
        if track.bvid.is_empty() {
            return Err(FfiError::InvalidArgument {
                detail: "该曲目缺少 BV 号且无本地文件".to_string(),
            });
        }

        // Heal legacy `cid <= 0` tracks (using `ensure_cid_page` so cross-BV collection items
        // resolve P1 instead of treating collection index as video part) and persist back to library.json.
        let mut cid = track.cid;
        let mut cid_healed = false;
        if cid <= 0 {
            cid = self.runtime.block_on(self.bili.ensure_cid(
                &track.bvid,
                track.cid,
                ensure_cid_page(&track),
                &settings,
            ))?;
            cid_healed = cid != track.cid;
        }

        let info_result = self.runtime.block_on(self.bili.resolve_audio_url_fresh(
            &track.bvid,
            cid,
            settings.preferred_qn,
            settings.enable_hi_res,
            &settings,
            force_refresh,
        ));
        let info = match info_result {
            Ok(info) => info,
            Err(err) => {
                if cid_healed {
                    let mut store = self.lock_store();
                    let tid = track.id.clone();
                    let _ = store.mutate_and_save(|doc| {
                        if let Some(stored) = doc.tracks.iter_mut().find(|stored| stored.id == tid) {
                            stored.cid = cid;
                        }
                        Ok(())
                    });
                }
                return Err(err.into());
            }
        };

        let quality_changed = !info.is_preview
            && !info.quality.is_empty()
            && track.quality.as_deref() != Some(info.quality.as_str());
        if cid_healed || quality_changed {
            let mut store = self.lock_store();
            let tid = track.id.clone();
            let next_quality = info.quality.clone();
            let _ = store.mutate_and_save(|doc| {
                if let Some(stored) = doc.tracks.iter_mut().find(|stored| stored.id == tid) {
                    if cid_healed {
                        stored.cid = cid;
                    }
                    if quality_changed {
                        stored.quality = Some(next_quality);
                    }
                }
                Ok(())
            });
        }

        let bili_headers = self
            .runtime
            .block_on(self.bili.request_headers_for(&settings));
        let mut header_map = Map::new();
        for (k, v) in bili_headers.header_pairs() {
            header_map.insert(k.to_string(), Value::String(v.to_string()));
        }

        to_json_string(&json!({
            "trackId": track.id,
            "url": info.url,
            "backupUrls": info.backup_urls,
            "mimeType": info.mime,
            "qualityLabel": info.quality,
            "isLocalFile": false,
            "headers": Value::Object(header_map),
            "expiresAtEpochSec": info.expires_at_epoch_sec,
            "qualities": info.qualities,
            "activeQn": info.active_qn,
            "hasFlac": info.has_flac,
            "bitrate": info.bitrate,
            "codecs": info.codecs,
            "isPreview": info.is_preview,
            "timelengthMs": info.timelength_ms
        }))
    }

    /// 解析发现页临时试听音频流（只读参考用户音质偏好，不写入 `LibraryStore`，不落盘音频缓存，`BW-018`）。
    ///
    /// 直接复用 B 站 DASH 解析链路，返回与 [`Self::resolve_audio_stream_fresh_json`]
    /// 相同字段形状的 `ResolvedStream` JSON，`trackId` 固定为 `preview_{bvid}_{resolved_cid}`。
    pub fn resolve_preview_audio_stream_json(
        &self,
        bvid: String,
        cid: i64,
        force_refresh: bool,
    ) -> Result<String, FfiError> {
        let bvid = bvid.trim().to_string();
        if bvid.is_empty() {
            return Err(CoreError::InvalidArgument("缺少 BV 号".to_string()).into());
        }
        let settings = self.preview_settings();
        let resolved_cid = self
            .runtime
            .block_on(self.bili.ensure_cid(&bvid, cid, 1, &settings))?;
        let info = self
            .runtime
            .block_on(self.bili.resolve_audio_url_fresh(
                &bvid,
                resolved_cid,
                settings.preferred_qn,
                settings.enable_hi_res,
                &settings,
                force_refresh,
            ))?;

        let bili_headers = self
            .runtime
            .block_on(self.bili.request_headers_for(&settings));
        let mut header_map = Map::new();
        for (k, v) in bili_headers.header_pairs() {
            header_map.insert(k.to_string(), Value::String(v.to_string()));
        }

        to_json_string(&json!({
            "trackId": format!("preview_{bvid}_{resolved_cid}"),
            "url": info.url,
            "backupUrls": info.backup_urls,
            "mimeType": info.mime,
            "qualityLabel": info.quality,
            "isLocalFile": false,
            "headers": Value::Object(header_map),
            "expiresAtEpochSec": info.expires_at_epoch_sec,
            "qualities": info.qualities,
            "activeQn": info.active_qn,
            "hasFlac": info.has_flac,
            "bitrate": info.bitrate,
            "codecs": info.codecs,
            "isPreview": info.is_preview,
            "timelengthMs": info.timelength_ms
        }))
    }

    /// Resolves lyrics for a track (cache → Bilibili subtitles → NetEase → LRCLIB), exposing `isCustom` (`BW-016`).
    pub fn get_lyrics_json(&self, track_id: String, refresh: bool) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store();
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store);
            (track, settings)
        };
        let payload = self
            .runtime
            .block_on(self.lyrics.resolve_lyrics(&track, &settings, None, refresh))?;
        let lines: Vec<Value> = payload
            .lines
            .iter()
            .map(|l| json!({ "timeSec": l.time, "text": l.text, "trans": l.trans }))
            .collect();
        to_json_string(&json!({
            "trackId": track.id,
            "source": payload.source,
            "offsetSec": payload.offset,
            "isCustom": payload.is_custom,
            "lines": lines
        }))
    }

    /// 解析发现页临时试听曲目的双语歌词（不修改曲库，不写入自定义歌词文件）。
    pub fn get_preview_lyrics_json(
        &self,
        bvid: String,
        cid: i64,
        title: String,
        artist: String,
    ) -> Result<String, FfiError> {
        let bvid = bvid.trim().to_string();
        if bvid.is_empty() {
            return Err(CoreError::InvalidArgument("缺少 BV 号".to_string()).into());
        }
        let settings = self.preview_settings();
        let resolved_cid = if cid > 0 {
            cid
        } else {
            self.runtime
                .block_on(self.bili.ensure_cid(&bvid, cid, 1, &settings))
                .unwrap_or(cid)
        };
        let track = Track {
            id: format!("preview_{bvid}_{resolved_cid}"),
            source: "bilibili".to_string(),
            bvid,
            cid: resolved_cid,
            page: 1,
            title: title.trim().to_string(),
            artist: artist.trim().to_string(),
            ..Track::default()
        };
        let payload = self.runtime.block_on(self.lyrics.resolve_lyrics(
            &track,
            &settings,
            None,
            false,
        ))?;
        let lines: Vec<Value> = payload
            .lines
            .iter()
            .map(|l| json!({ "timeSec": l.time, "text": l.text, "trans": l.trans }))
            .collect();
        to_json_string(&json!({
            "trackId": track.id,
            "source": payload.source,
            "offsetSec": payload.offset,
            "isCustom": false,
            "lines": lines
        }))
    }

    /// Searches multi-source lyrics candidates for a track.
    pub fn search_lyrics_json(&self, track_id: String, query: String) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store();
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store);
            (track, settings)
        };
        let q = query.trim();
        let resp = self.runtime.block_on(self.lyrics.search_candidates(
            &track,
            &settings,
            if q.is_empty() { None } else { Some(q) },
        ))?;
        to_json_string(&resp.candidates)
    }

    /// Saves custom LRC/SRT/plain lyrics OR multi-source candidate JSON (`lines` with bilingual `trans`)
    /// and offset for a track.
    ///
    /// Validates and persists the lyrics payload FIRST before mutating `track.lyricOffset` in `library.json`,
    /// eliminating partial persistence on invalid input (`C-P1-5`).
    pub fn save_lyrics_json(
        &self,
        track_id: String,
        raw_lrc: String,
        offset_sec: f64,
    ) -> Result<String, FfiError> {
        let mut preview_track = {
            let store = self.lock_store();
            store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?
        };
        preview_track.lyric_offset = Some(offset_sec);

        let body = build_lyrics_save_body(&raw_lrc);
        let payload = self
            .runtime
            .block_on(self.lyrics.save_track_lyrics(&preview_track, &body))?;

        {
            let mut store = self.lock_store();
            store.patch_track(&track_id, json!({ "lyricOffset": offset_sec }))?;
        }

        let lines: Vec<Value> = payload
            .lines
            .iter()
            .map(|l| json!({ "timeSec": l.time, "text": l.text, "trans": l.trans }))
            .collect();
        to_json_string(&json!({
            "trackId": preview_track.id,
            "source": payload.source,
            "offsetSec": offset_sec,
            "isCustom": payload.is_custom,
            "lines": lines
        }))
    }

    /// Deletes cached normal & custom lyrics for a track.
    pub fn delete_lyrics(&self, track_id: String) -> Result<(), FfiError> {
        self.lyrics.delete_track_lyrics(&track_id)?;
        Ok(())
    }

    /// Starts a Bilibili web QR code login session.
    pub fn create_qr_login_json(&self) -> Result<String, FfiError> {
        let qr = self.runtime.block_on(self.bili.create_qr_login())?;
        to_json_string(&json!({
            "status": "PENDING",
            "qrKey": qr.qrcode_key,
            "qrUrl": qr.url,
            "svg": qr.svg,
            "message": "请使用哔哩哔哩 App 扫描二维码"
        }))
    }

    /// Polls QR login status; on success updates in-memory credentials & returns extracted cookies
    /// once so Android stores them in Android Keystore.
    pub fn poll_qr_login_json(&self, qr_key: String) -> Result<String, FfiError> {
        let poll = self.runtime.block_on(self.bili.poll_qr_login(&qr_key))?;
        let mapped_status = match poll.status.as_str() {
            "waiting" => "PENDING",
            "scanned" => "SCANNED",
            "success" => "CONFIRMED",
            "expired" => "EXPIRED",
            _ => "ERROR",
        };
        let mut user_val: Option<Value> = None;
        let mut final_uid: Option<String> = poll
            .dede_user_id
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        if poll.is_success() {
            {
                let mut creds = self.lock_creds();
                creds.sessdata = poll.sessdata.clone().unwrap_or_default();
                creds.bili_jct = poll.bili_jct.clone().unwrap_or_default();
                creds.dede_user_id = final_uid.clone().unwrap_or_default();
            }
            self.bili.clear_auth_caches();
            let effective = self.effective_settings();
            let profile = self
                .runtime
                .block_on(self.bili.fetch_user_profile(&effective))
                .ok()
                .flatten();
            if final_uid.is_none() {
                final_uid = profile.as_ref().and_then(profile_mid_string);
                if let Some(uid) = &final_uid {
                    let mut creds = self.lock_creds();
                    creds.dede_user_id = uid.clone();
                }
            }
            if let Some(profile) = profile {
                user_val = Some(profile.to_value());
            }
            let mut store = self.lock_store();
            let next_uid = final_uid.clone().unwrap_or_default();
            let next_user = user_val.clone();
            store.mutate_and_save(|doc| {
                doc.settings.sessdata.clear();
                doc.settings.bili_jct.clear();
                doc.settings.dede_user_id = next_uid;
                doc.settings.user = next_user;
                Ok(())
            })?;
        }
        to_json_string(&json!({
            "status": mapped_status,
            "qrKey": qr_key,
            "message": poll.message,
            "user": user_val,
            "sessdata": poll.sessdata,
            "biliJct": poll.bili_jct,
            "dedeUserId": final_uid
        }))
    }

    /// Logs in with raw Cookie string or `SESSDATA`. When `verify_remote` is true, validates against
    /// Bilibili nav API; otherwise parses fields locally and stores in memory.
    ///
    /// Returns the updated `SettingsView` JSON enriched with normalized parsed credentials
    /// (`sessdata`, `biliJct`, `dedeUserId`) once so Android can persist exact parsed values in Keystore.
    pub fn login_with_cookie_json(
        &self,
        raw_cookie_input: String,
        verify_remote: bool,
    ) -> Result<String, FfiError> {
        if verify_remote {
            let login = self
                .runtime
                .block_on(self.bili.verify_cookie_login(&raw_cookie_input))?;
            let final_uid = login
                .dede_user_id
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string)
                .or_else(|| profile_mid_string(&login.profile))
                .unwrap_or_default();
            let final_jct = login
                .bili_jct
                .as_deref()
                .map(str::trim)
                .unwrap_or("")
                .to_string();
            let final_sess = login.sessdata.trim().to_string();
            {
                let mut creds = self.lock_creds();
                creds.sessdata = final_sess.clone();
                creds.bili_jct = final_jct.clone();
                creds.dede_user_id = final_uid.clone();
            }
            self.bili.clear_auth_caches();
            let mut store = self.lock_store();
            let user_val = login.profile.to_value();
            let uid_for_save = final_uid.clone();
            store.mutate_and_save(|doc| {
                doc.settings.sessdata.clear();
                doc.settings.bili_jct.clear();
                doc.settings.user = Some(user_val);
                doc.settings.dede_user_id = uid_for_save;
                Ok(())
            })?;
            let effective = self.effective_settings_locked(&store);
            let mut value = serde_json::to_value(effective.view())?;
            if let Some(obj) = value.as_object_mut() {
                obj.insert("sessdata".to_string(), Value::String(final_sess));
                obj.insert("biliJct".to_string(), Value::String(final_jct));
                obj.insert("dedeUserId".to_string(), Value::String(final_uid));
            }
            return to_json_string(&value);
        }

        let fields = extract_bili_cookie_fields(&raw_cookie_input);
        let sessdata = fields
            .get("SESSDATA")
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        if sessdata.is_empty() {
            return Err(CoreError::InvalidArgument(
                "未识别到有效的 SESSDATA，请检查粘贴内容".to_string(),
            )
            .into());
        }
        let bili_jct = fields
            .get("bili_jct")
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        let dede_user_id = fields
            .get("DedeUserID")
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        {
            let mut creds = self.lock_creds();
            creds.sessdata = sessdata.clone();
            creds.bili_jct = bili_jct.clone();
            creds.dede_user_id = dede_user_id.clone();
        }
        self.bili.clear_auth_caches();
        let mut store = self.lock_store();
        let uid_for_save = dede_user_id.clone();
        store.mutate_and_save(|doc| {
            doc.settings.sessdata.clear();
            doc.settings.bili_jct.clear();
            doc.settings.dede_user_id = uid_for_save;
            doc.settings.user = None;
            Ok(())
        })?;
        let effective = self.effective_settings_locked(&store);
        let mut value = serde_json::to_value(effective.view())?;
        if let Some(obj) = value.as_object_mut() {
            obj.insert("sessdata".to_string(), Value::String(sessdata));
            obj.insert("biliJct".to_string(), Value::String(bili_jct));
            obj.insert("dedeUserId".to_string(), Value::String(dede_user_id));
        }
        to_json_string(&value)
    }

    /// Refreshes and returns current Bilibili auth status (`{ loggedIn, hasCookie, user }`),
    /// persisting updated profile metadata and clearing expired in-memory `sessdata`/`bili_jct` (`BW-014`).
    pub fn refresh_auth_status_json(&self, refresh: bool) -> Result<String, FfiError> {
        let mut effective = self.effective_settings();
        let had_cookie = !effective.sessdata.trim().is_empty();
        if !had_cookie {
            effective.user = None;
        }
        let status_value = self
            .runtime
            .block_on(self.bili.auth_status(refresh, &mut effective));
        let cookie_expired = had_cookie && effective.sessdata.trim().is_empty();
        if cookie_expired {
            let mut creds = self.lock_creds();
            creds.sessdata.clear();
            creds.bili_jct.clear();
        }
        let new_user = if had_cookie && !cookie_expired {
            effective.user.clone()
        } else {
            None
        };
        let new_uid = new_user
            .as_ref()
            .and_then(|u| u.get("mid"))
            .and_then(|mid| match mid {
                Value::String(s) if !s.trim().is_empty() => Some(s.trim().to_string()),
                Value::Number(n) => Some(n.to_string()),
                _ => None,
            });
        {
            let mut store = self.lock_store();
            let user_changed = store.document().settings.user != new_user;
            let uid_changed = new_uid
                .as_deref()
                .is_some_and(|uid| store.document().settings.dede_user_id != uid);
            if let Some(uid) = new_uid.as_ref() {
                let mut creds = self.lock_creds();
                if creds.dede_user_id.trim().is_empty() {
                    creds.dede_user_id = uid.clone();
                }
            }
            if user_changed || uid_changed {
                let next_user = new_user;
                let next_uid = new_uid;
                store.mutate_and_save(|doc| {
                    doc.settings.user = next_user;
                    if let Some(uid) = next_uid {
                        doc.settings.dede_user_id = uid;
                    }
                    Ok(())
                })?;
            }
        }
        to_json_string(&status_value)
    }

    /// Clears in-memory credentials, stream URL cache, WBI cache, and user profile metadata.
    pub fn logout_json(&self) -> Result<String, FfiError> {
        {
            let mut creds = self.lock_creds();
            *creds = RuntimeCredentials::default();
        }
        self.bili.clear_auth_caches();
        let mut store = self.lock_store();
        store.mutate_and_save(|doc| {
            clear_login_settings(&mut doc.settings);
            Ok(())
        })?;
        to_json_string(&store.settings_view())
    }

    /// Fetches discover/recommend feed from Bilibili.
    pub fn get_discover_feed_json(&self, mode: String, page: i64) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let mode_str = if mode.trim().is_empty() {
            "recommend"
        } else {
            mode.trim()
        };
        let res = self
            .runtime
            .block_on(self.bili.fetch_recommend(mode_str, page, "", "pubdate", &settings))?;
        to_json_string(&res.items)
    }

    /// 发现页推荐流 v2：透传 5 档 `mode`、`page`、`up_mid`（默认 `all`）与排序 `order`（`click`/`pubdate`）。
    pub fn get_discover_feed_v2_json(
        &self,
        mode: String,
        page: i64,
        up_mid: String,
        order: String,
    ) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let mode_trimmed = mode.trim();
        let mode_str = if mode_trimmed.is_empty() {
            "ups"
        } else {
            mode_trimmed
        };
        let up_trimmed = up_mid.trim();
        let up_mid_str = if up_trimmed.is_empty() {
            "all"
        } else {
            up_trimmed
        };
        let order_str = if order.trim() == "pubdate" {
            "pubdate"
        } else {
            "click"
        };
        let res = self.runtime.block_on(self.bili.fetch_recommend(
            mode_str,
            page,
            up_mid_str,
            order_str,
            &settings,
        ))?;
        to_json_string(&res.items)
    }

    /// Searches Bilibili music videos via WBI search.
    pub fn search_bilibili_json(&self, keyword: String, page: i64) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let res = self
            .runtime
            .block_on(self.bili.search_music(&keyword, page, "totalrank", &settings))?;
        to_json_string(&res.items)
    }

    /// 搜索 B 站音乐 v2：透传 `order`（`totalrank`/`click`/`dm`/`stow`/`pubdate`）。
    pub fn search_bilibili_v2_json(
        &self,
        keyword: String,
        page: i64,
        order: String,
    ) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let trimmed = order.trim();
        let order_str = if trimmed.is_empty() {
            "totalrank"
        } else {
            trimmed
        };
        let res = self.runtime.block_on(self.bili.search_music(
            &keyword,
            page,
            order_str,
            &settings,
        ))?;
        to_json_string(&res.items)
    }

    /// 向优先聚合列表添加 UP 主（解析空间链接/UID，拉取昵称并脱敏原子保存曲库）。
    pub fn add_priority_up_json(&self, input: String) -> Result<String, FfiError> {
        let Some(mid) = parse_priority_up_mid(&input) else {
            return Err(CoreError::InvalidArgument(
                "请粘贴 B 站 UP 主空间链接或数字 UID".to_string(),
            )
            .into());
        };
        let (current_ups, settings) = {
            let store = self.lock_store();
            (
                store.settings().priority_ups.clone(),
                self.effective_settings_locked(&store),
            )
        };
        if current_ups.iter().any(|up| up.mid == mid) {
            return to_json_string(&json!({
                "priorityUps": current_ups,
                "added": false,
                "message": "该 UP 已在聚合列表中"
            }));
        }
        let name = self
            .runtime
            .block_on(self.bili.fetch_up_card_name(mid, &settings));
        let mut store = self.lock_store();
        if store.settings().priority_ups.iter().any(|up| up.mid == mid) {
            let ups = store.settings().priority_ups.clone();
            return to_json_string(&json!({
                "priorityUps": ups,
                "added": false,
                "message": "该 UP 已在聚合列表中"
            }));
        }
        let ups = store.mutate_and_save(|doc| {
            doc.settings.priority_ups.push(PriorityUp {
                mid,
                name,
                tag: DEFAULT_PRIORITY_UP_TAG.to_string(),
            });
            Ok(doc.settings.priority_ups.clone())
        })?;
        to_json_string(&json!({
            "priorityUps": ups,
            "added": true,
            "message": "已加入聚合列表"
        }))
    }

    /// 从优先聚合列表移除指定 UP 主并脱敏原子保存曲库。
    pub fn delete_priority_up_json(&self, mid: i64) -> Result<String, FfiError> {
        let mut store = self.lock_store();
        let ups = store.mutate_and_save(|doc| {
            doc.settings.priority_ups.retain(|up| up.mid != mid);
            Ok(doc.settings.priority_ups.clone())
        })?;
        to_json_string(&json!({ "priorityUps": ups }))
    }

    /// Lists authenticated user's Bilibili favorite folders.
    pub fn get_favorite_folders_json(&self) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let folders = self
            .runtime
            .block_on(self.bili.fetch_fav_folders(&settings))?;
        to_json_string(&folders)
    }

    /// Lists authenticated user's Bilibili favorite folders and optionally subscribed collections/folders
    /// (`{"folders": [...], "collectedFolders": [...]}`), matching desktop `handlers/extras.rs::fav_folders`.
    pub fn get_favorite_folders_v2_json(
        &self,
        include_collected: bool,
    ) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        if !include_collected {
            let folders = self
                .runtime
                .block_on(self.bili.fetch_fav_folders(&settings))?;
            return to_json_string(&json!({
                "folders": folders,
                "collectedFolders": Vec::<FavFolder>::new(),
            }));
        }
        let (created_res, collected_res) = self.runtime.block_on(async {
            tokio::join!(
                self.bili.fetch_fav_folders(&settings),
                self.bili.fetch_collected_fav_folders(&settings),
            )
        });
        match created_res {
            Ok(folders) => {
                let collected = collected_res.unwrap_or_default();
                to_json_string(&json!({
                    "folders": folders,
                    "collectedFolders": collected,
                }))
            }
            Err(err) => {
                if let Ok(collected) = collected_res {
                    if !collected.is_empty() {
                        return to_json_string(&json!({
                            "folders": Vec::<FavFolder>::new(),
                            "collectedFolders": collected,
                        }));
                    }
                }
                Err(err.into())
            }
        }
    }

    /// Lists items inside a Bilibili favorite folder.
    pub fn get_favorite_items_json(&self, folder_id: i64, page: i64) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let media_id = folder_id.to_string();
        let res = self
            .runtime
            .block_on(self.bili.fetch_fav_items(&media_id, page, &settings))?;
        to_json_string(&res.items)
    }

    /// Lists items inside a Bilibili favorite folder with pagination metadata (`{ items, hasMore }`).
    pub fn get_favorite_items_v2_json(
        &self,
        media_id: String,
        page: u32,
    ) -> Result<String, FfiError> {
        let settings = self.effective_settings();
        let trimmed_id = media_id.trim();
        let res = self.runtime.block_on(self.bili.fetch_fav_items(
            trimmed_id,
            i64::from(page.max(1)),
            &settings,
        ))?;
        to_json_string(&res)
    }

    /// Lists items inside a created favorite folder, collected folder, or subscribed season
    /// (`{"items": [...], "hasMore": bool, "truncated"?: bool}`), supporting both single-page pagination and `fetch_all`.
    pub fn get_collection_items_v2_json(
        &self,
        media_id: String,
        kind: String,
        upper_mid: Option<i64>,
        page: u32,
        fetch_all: bool,
    ) -> Result<String, FfiError> {
        let trimmed_id = media_id.trim();
        if trimmed_id.is_empty() {
            return Err(CoreError::InvalidArgument("缺少 media_id".to_string()).into());
        }
        let kind_trimmed = kind.trim();
        let kind_str = if kind_trimmed.is_empty() {
            "created"
        } else {
            kind_trimmed
        };
        let upper_mid = upper_mid.filter(|v| *v > 0);
        let page_i64 = i64::from(page.max(1));
        let settings = self.effective_settings();
        let outcome = self.runtime.block_on(async {
            if fetch_all {
                self.bili
                    .fetch_all_collection_items_page(trimmed_id, kind_str, upper_mid, &settings)
                    .await
            } else if kind_str.eq_ignore_ascii_case("season") {
                self.bili
                    .fetch_season_items(trimmed_id, upper_mid, page_i64, &settings)
                    .await
                    .map(biliwave_core::CollectionItemsPage::from)
            } else {
                self.bili
                    .fetch_fav_items(trimmed_id, page_i64, &settings)
                    .await
                    .map(biliwave_core::CollectionItemsPage::from)
            }
        })?;
        to_json_string(&outcome)
    }

    /// Exports sanitized `library.json` v1 string with ZERO credentials (`BW-019`).
    pub fn export_sanitized_library_json(&self) -> Result<String, FfiError> {
        let store = self.lock_store();
        Ok(store.export_sanitized_library()?)
    }

    /// Imports sanitized `library.json` v1 string in `replace` mode via core `LibraryStore::import_sanitized_library` (`BW-002`, `BW-019`).
    pub fn import_sanitized_library_json(&self, raw_json: String) -> Result<String, FfiError> {
        let mut store = self.lock_store();
        store.set_strip_plaintext_credentials(true);
        let _report =
            store.import_sanitized_library(&raw_json, LibraryImportMode::Replace, &self.cache)?;
        self.snapshot_json_locked(&store)
    }

    /// Imports sanitized `library.json` v1 string with explicit `mode` (`"replace"` or `"merge"`),
    /// returning library snapshot enriched with `"report"` (`BW-019`).
    pub fn import_sanitized_library_v2_json(
        &self,
        raw_json: String,
        mode: String,
    ) -> Result<String, FfiError> {
        let parsed_mode = LibraryImportMode::parse(&mode)?;
        let mut store = self.lock_store();
        store.set_strip_plaintext_credentials(true);
        let report = store.import_sanitized_library(&raw_json, parsed_mode, &self.cache)?;
        let mut snap_val = self.snapshot_value_locked(&store);
        if let Value::Object(map) = &mut snap_val {
            map.insert("report".to_string(), serde_json::to_value(report)?);
        }
        to_json_string(&snap_val)
    }

    /// Checks GitHub Releases for a newer BiliWave version matching `target`
    /// (`"android_arm64"`, `"windows_installed"`, or `"windows_portable"`).
    /// Returns camelCase `UpdateCheckResult` JSON.
    pub fn check_update_json(
        &self,
        current_version: String,
        target: String,
    ) -> Result<String, FfiError> {
        let parsed_target = UpdateTarget::parse(&target)?;
        let result = self
            .runtime
            .block_on(self.updater.check_latest_release(&current_version, parsed_target))?;
        to_json_string(&result)
    }
}

impl BiliWaveFfiCore {
    fn new_with_endpoints(
        data_dir: String,
        cache_dir: String,
        endpoints: BiliEndpoints,
    ) -> Result<Arc<Self>, FfiError> {
        Self::new_with_all_endpoints(
            data_dir,
            cache_dir,
            endpoints,
            LyricsEndpoints::default(),
            UpdateEndpoints::default(),
        )
    }

    fn new_with_all_endpoints(
        data_dir: String,
        cache_dir: String,
        endpoints: BiliEndpoints,
        lyrics_endpoints: LyricsEndpoints,
        update_endpoints: UpdateEndpoints,
    ) -> Result<Arc<Self>, FfiError> {
        let data_path = PathBuf::from(data_dir.trim());
        let cache_path = PathBuf::from(cache_dir.trim());
        if data_path.as_os_str().is_empty() || cache_path.as_os_str().is_empty() {
            return Err(FfiError::InvalidArgument {
                detail: "data_dir 与 cache_dir 不能为空".to_string(),
            });
        }

        let local_audio_dir = data_path.join("local_audio");
        for dir in [
            data_path.clone(),
            local_audio_dir.clone(),
            cache_path.clone(),
            cache_path.join("audio"),
            cache_path.join("covers"),
            cache_path.join("lyrics"),
        ] {
            fs::create_dir_all(&dir).map_err(|err| FfiError::Io {
                detail: format!("创建目录失败 ({}): {err}", dir.display()),
            })?;
        }

        let library_file = data_path.join("library.json");
        let mut store = LibraryStore::load_or_init(library_file)?;
        // BW-002: 始终启用核心层明文凭据剥离，杜绝 SESSDATA/biliJct 落盘到 library.json。
        store.set_strip_plaintext_credentials(true);
        let had_plaintext_cookie =
            !store.settings().sessdata.is_empty() || !store.settings().bili_jct.is_empty();
        if had_plaintext_cookie && !store.is_degraded_from_corrupt() {
            store.mutate_and_save(|doc| {
                doc.settings.sessdata.clear();
                doc.settings.bili_jct.clear();
                Ok(())
            })?;
        }

        let cache = CacheManager::from_cache_dir(&cache_path)
            .with_local_audio_dir(local_audio_dir.clone());
        let _ = cache.cleanup_orphan_parts(DEFAULT_ORPHAN_PART_MAX_AGE);

        // Share a single rustls HTTP pool, `WbiKeyCache`, and SPI `BuvidCache` between `BiliClient` and `LyricsService` (`BW-015`).
        let shared_http = build_default_http_client()?;
        let shared_wbi = Arc::new(WbiKeyCache::new());
        let shared_buvid = Arc::new(BuvidCache::new());
        let bili = BiliClient::from_shared_with_buvid(
            shared_http.clone(),
            endpoints,
            Arc::clone(&shared_wbi),
            Arc::clone(&shared_buvid),
        );
        let lyrics = LyricsService::from_shared_with_buvid(
            cache.lyric_dir(),
            lyrics_endpoints,
            shared_http.clone(),
            shared_wbi,
            shared_buvid,
        );
        let updater = UpdateClient::from_shared(shared_http, update_endpoints);
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .enable_all()
            .build()
            .map_err(|err| FfiError::Core {
                detail: format!("初始化 Tokio 运行时失败：{err}"),
            })?;

        Ok(Arc::new(Self {
            runtime,
            store: Mutex::new(store),
            creds: Mutex::new(RuntimeCredentials::default()),
            cache,
            bili,
            lyrics,
            updater,
            local_audio_dir,
        }))
    }

    fn import_tracks_inner(
        &self,
        items_json: String,
        playlist_id: Option<String>,
        new_playlist_name: Option<String>,
    ) -> Result<(Vec<biliwave_core::EnrichedTrack>, Option<Playlist>), FfiError> {
        let raw_items: Vec<Value> = serde_json::from_str(&items_json)?;
        let effective = self.effective_settings();
        let mut parsed_items = Vec::with_capacity(raw_items.len());
        let mut local_paths: Vec<Option<String>> = Vec::with_capacity(raw_items.len());
        for raw in &raw_items {
            let item = TrackImportItem::from_value(raw)?;
            let local_path = raw
                .get("localPath")
                .or_else(|| raw.get("local_path"))
                .and_then(Value::as_str)
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty());
            let validated_local_path = match local_path {
                Some(path) => {
                    let safe = resolve_managed_local_path(&path, &self.local_audio_dir)
                        .ok_or_else(|| FfiError::InvalidArgument {
                            detail: "本地音频路径不在受管目录内，已拒绝导入".to_string(),
                        })?;
                    Some(safe.to_string_lossy().to_string())
                }
                None => None,
            };
            parsed_items.push(item);
            local_paths.push(validated_local_path);
        }

        // Concurrently backfill missing `cid` via core `apply_cid_backfill` (`BW-053`).
        let needs_cid = parsed_items
            .iter()
            .any(|item| item.source == "bilibili" && !item.bvid.is_empty() && item.cid <= 0);
        let import_items: Vec<TrackImportItem> = if !needs_cid {
            parsed_items
        } else {
            let bili = self.bili.clone();
            let eff = effective.clone();
            self.runtime.block_on(async move {
                let sem = Arc::new(tokio::sync::Semaphore::new(4));
                let mut tasks = tokio::task::JoinSet::new();
                let count = parsed_items.len();
                for (idx, mut item) in parsed_items.into_iter().enumerate() {
                    if item.source == "bilibili" && !item.bvid.is_empty() && item.cid <= 0 {
                        let bili = bili.clone();
                        let eff = eff.clone();
                        let sem_clone = Arc::clone(&sem);
                        tasks.spawn(async move {
                            let _permit = sem_clone.acquire_owned().await;
                            if let Ok(view) = bili.resolve_view(Some(&item.bvid), None, &eff).await {
                                apply_cid_backfill(&mut item, &view.items);
                            }
                            (idx, item)
                        });
                    } else {
                        tasks.spawn(async move { (idx, item) });
                    }
                }
                let mut ordered = Vec::with_capacity(count);
                while let Some(joined) = tasks.join_next().await {
                    if let Ok(pair) = joined {
                        ordered.push(pair);
                    }
                }
                ordered.sort_by_key(|(idx, _)| *idx);
                ordered.into_iter().map(|(_, item)| item).collect()
            })
        };

        let mut store = self.lock_store();
        let result = store.import_tracks_with_local_paths(
            &import_items,
            playlist_id.as_deref(),
            new_playlist_name.as_deref(),
            &local_paths,
        )?;
        let playlist = result.playlist.or_else(|| {
            playlist_id
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .and_then(|pid| store.get_playlist(pid).cloned())
        });
        let enriched: Vec<_> = result
            .added
            .iter()
            .map(|track| store.enrich_track(track, &self.cache))
            .collect();
        Ok((enriched, playlist))
    }

    fn lock_store(&self) -> MutexGuard<'_, LibraryStore> {
        lock_unpoison(&self.store)
    }

    fn lock_creds(&self) -> MutexGuard<'_, RuntimeCredentials> {
        lock_unpoison(&self.creds)
    }

    fn effective_settings(&self) -> Settings {
        let store = self.lock_store();
        self.effective_settings_locked(&store)
    }

    /// 试听通道专用设置：只读拷贝用户 `preferred_qn`/`enable_hi_res`/`buvid3` 并叠加内存凭据，不写入 `LibraryStore`（`BW-018`）。
    fn preview_settings(&self) -> Settings {
        let (preferred_qn, enable_hi_res, buvid3) = {
            let store = self.lock_store();
            let s = store.settings();
            (s.preferred_qn, s.enable_hi_res, s.buvid3.clone())
        };
        let base = Settings {
            preferred_qn,
            enable_hi_res,
            buvid3,
            ..Settings::default()
        };
        let creds = self.lock_creds();
        creds.apply_to_settings(&base)
    }

    fn effective_settings_locked(&self, store: &LibraryStore) -> Settings {
        let creds = self.lock_creds();
        creds.apply_to_settings(store.settings())
    }

    fn snapshot_value_locked(&self, store: &LibraryStore) -> Value {
        let creds = self.lock_creds();
        let effective = creds.apply_to_settings(store.settings());
        let mut view = effective.view();
        view.has_cookie = creds.has_cookie();
        let tracks = store.enriched_tracks(&self.cache);
        let cache_stats = self.cache.compute_cache_stats();
        let corrupt_backup = store
            .corrupt_backup_path()
            .map(|p| p.to_string_lossy().to_string());
        json!({
            "tracks": tracks,
            "playlists": store.playlists(),
            "settings": view,
            "cacheStats": cache_stats,
            "degradedFromCorrupt": store.is_degraded_from_corrupt(),
            "corruptBackupPath": corrupt_backup
        })
    }

    fn snapshot_json_locked(&self, store: &LibraryStore) -> Result<String, FfiError> {
        to_json_string(&self.snapshot_value_locked(store))
    }
}

fn to_json_string<T: serde::Serialize>(value: &T) -> Result<String, FfiError> {
    Ok(serde_json::to_string(value)?)
}

fn serialize_resolve_result(
    result: ResolveResult,
    requested_page: Option<i64>,
) -> Result<Value, FfiError> {
    let mut value = serde_json::to_value(result)?;
    if let Value::Object(object) = &mut value {
        object.insert(
            "requestedPage".to_string(),
            requested_page.map(Value::from).unwrap_or(Value::Null),
        );
    }
    Ok(value)
}

/// Mirrors `biliwave-server/src/handlers/media.rs::ensure_cid_page`:
/// cross-BV collection tracks store their collection index in `page`, so when `cid <= 0`
/// we must resolve P1 of that video rather than treating collection index as video part.
fn ensure_cid_page(track: &Track) -> i64 {
    let has_collection = track
        .extra
        .get("collectionId")
        .and_then(Value::as_str)
        .map(|value| !value.trim().is_empty())
        .unwrap_or(false);
    if track.cid <= 0 && has_collection {
        1
    } else {
        track.page
    }
}

fn profile_mid_string(profile: &BiliUserProfile) -> Option<String> {
    match &profile.mid {
        Value::String(text) if !text.trim().is_empty() => Some(text.trim().to_string()),
        Value::Number(number) => Some(number.to_string()),
        _ => None,
    }
}

/// Converts a local filesystem path into a properly percent-encoded `file://` URL
/// (encoding spaces, `#`, `%`, and non-ASCII segments via `Url::from_file_path`).
fn path_to_file_url(path: &Path) -> Result<String, FfiError> {
    let abs = if path.is_absolute() {
        path.to_path_buf()
    } else {
        fs::canonicalize(path)
            .or_else(|_| std::env::current_dir().map(|cwd| cwd.join(path)))
            .map_err(|err| FfiError::Io {
                detail: format!("解析本地音频绝对路径失败：{err}"),
            })?
    };
    Url::from_file_path(&abs)
        .map(|u| u.to_string())
        .map_err(|_| FfiError::InvalidArgument {
            detail: format!("无法将本地路径转换为 file:// URL：{}", abs.display()),
        })
}

/// Normalizes lyric line JSON objects so both `time` (core/desktop) and `timeSec` (Android DTO)
/// deserialize cleanly into `biliwave_core::LyricLine` while preserving bilingual `trans`.
fn normalize_lyric_lines_array(arr: &[Value]) -> Value {
    let mut normalized = Vec::with_capacity(arr.len());
    for item in arr {
        if let Value::Object(map) = item {
            let mut copy = map.clone();
            if !copy.contains_key("time") {
                if let Some(time_sec) = copy.remove("timeSec") {
                    copy.insert("time".to_string(), time_sec);
                }
            }
            normalized.push(Value::Object(copy));
        } else {
            normalized.push(item.clone());
        }
    }
    Value::Array(normalized)
}

/// Builds a `LyricsService::save_track_lyrics` payload from either:
/// - JSON object containing `"lines": [...]` (multi-source candidate with bilingual `trans`),
/// - JSON array of lyric lines `[{time/timeSec, text, trans}]`, or
/// - plain LRC / SRT / raw text.
fn build_lyrics_save_body(raw_input: &str) -> Value {
    let trimmed = raw_input.trim();
    if (trimmed.starts_with('{') && trimmed.ends_with('}'))
        || (trimmed.starts_with('[') && trimmed.ends_with(']'))
    {
        if let Ok(parsed) = serde_json::from_str::<Value>(trimmed) {
            match parsed {
                Value::Object(mut map) if map.get("lines").is_some_and(Value::is_array) => {
                    if let Some(Value::Array(arr)) = map.get("lines") {
                        let normalized = normalize_lyric_lines_array(arr);
                        map.insert("lines".to_string(), normalized);
                    }
                    return Value::Object(map);
                }
                Value::Array(arr)
                    if arr.is_empty()
                        || arr
                            .first()
                            .and_then(Value::as_object)
                            .is_some_and(|obj| obj.contains_key("text")) =>
                {
                    return json!({
                        "lines": normalize_lyric_lines_array(&arr),
                        "source": "手动选择歌词",
                        "custom": false
                    });
                }
                _ => {}
            }
        }
    }
    json!({ "rawText": raw_input })
}

fn guess_mime_from_path(path: &Path) -> &'static str {
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    match ext.as_str() {
        "wav" => "audio/wav",
        "mp3" => "audio/mpeg",
        "flac" => "audio/flac",
        "ogg" => "audio/ogg",
        "webm" => "audio/webm",
        "aac" => "audio/aac",
        _ => "audio/mp4",
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    struct TestDirs {
        root: PathBuf,
        data: PathBuf,
        cache: PathBuf,
    }

    impl TestDirs {
        fn new(tag: &str) -> Self {
            static SEQ: AtomicU64 = AtomicU64::new(0);
            let id = SEQ.fetch_add(1, Ordering::Relaxed);
            let root = std::env::temp_dir()
                .join(format!("biliwave-ffi-{tag}-{}-{id}", std::process::id()));
            let data = root.join("data");
            let cache = root.join("cache");
            fs::create_dir_all(&data).unwrap();
            fs::create_dir_all(&cache).unwrap();
            Self { root, data, cache }
        }
    }

    impl Drop for TestDirs {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.root);
        }
    }

    #[test]
    fn ffi_core_library_playlists_lyrics_and_sanitized_export_flow() {
        let dirs = TestDirs::new("full");
        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        assert!(core.core_version().contains("rustls-tls"));

        // Import track + create playlist
        let import_json = json!([
            {
                "source": "bilibili",
                "bvid": "BV1GJ411x7h7",
                "cid": 12345,
                "page": 1,
                "title": "【Hi-Res无损】夜航星 - VV音乐局",
                "artist": "VV音乐局",
                "duration": 240,
                "sourceUrl": "https://www.bilibili.com/video/BV1GJ411x7h7"
            }
        ])
        .to_string();
        let added_json = core
            .import_tracks_json(import_json, None, Some("测试歌单".to_string()))
            .unwrap();
        let added: Vec<Value> = serde_json::from_str(&added_json).unwrap();
        assert_eq!(added.len(), 1);
        let track_id = added[0]["id"].as_str().unwrap().to_string();

        // Patch track favorite & trim
        let patched_json = core
            .patch_track_json(
                track_id.clone(),
                json!({ "favorite": true, "trimStart": 3.0, "trimEnd": 220.0, "incrementPlayCount": true }).to_string(),
            )
            .unwrap();
        let patched: Value = serde_json::from_str(&patched_json).unwrap();
        assert_eq!(patched["favorite"], Value::Bool(true));
        assert_eq!(patched["playCount"], Value::from(1));

        // Clean track names
        let cleaned = core.clean_track_names().unwrap();
        assert!(cleaned <= 1);

        // Save and read lyrics
        let saved_lyrics = core
            .save_lyrics_json(
                track_id.clone(),
                "[00:01.00]第一行\n[00:05.00]第二行".to_string(),
                0.5,
            )
            .unwrap();
        let lyrics_val: Value = serde_json::from_str(&saved_lyrics).unwrap();
        assert_eq!(lyrics_val["lines"].as_array().unwrap().len(), 2);
        assert_eq!(lyrics_val["offsetSec"], Value::from(0.5));

        // Inject credentials (in-memory only!)
        let view_json = core
            .set_credentials(
                "placeholder-sessdata-ffi".to_string(),
                "placeholder-jct-ffi".to_string(),
                "999001".to_string(),
            )
            .unwrap();
        let view: Value = serde_json::from_str(&view_json).unwrap();
        assert_eq!(view["hasCookie"], Value::Bool(true));
        assert!(view.get("sessdata").is_none());

        // On-disk library.json and exported JSON must NEVER contain raw cookies
        let disk_text = fs::read_to_string(dirs.data.join("library.json")).unwrap();
        assert!(!disk_text.contains("placeholder-sessdata-ffi"));
        assert!(!disk_text.contains("placeholder-jct-ffi"));

        let exported = core.export_sanitized_library_json().unwrap();
        assert!(!exported.contains("placeholder-sessdata-ffi"));
        assert!(!exported.contains("placeholder-jct-ffi"));
        assert!(!exported.contains("sessdata"));
        assert!(!exported.contains("biliJct"));

        // Local audio stream resolution works offline
        let local_wav = dirs.data.join("local_audio").join("sample.wav");
        fs::write(&local_wav, b"RIFF\x24\x00\x00\x00WAVEfmt ").unwrap();
        let local_added_json = core
            .import_tracks_json(
                json!([
                    {
                        "source": "local",
                        "title": "本地音频",
                        "artist": "Local",
                        "duration": 10,
                        "localPath": local_wav.to_string_lossy().to_string()
                    }
                ])
                .to_string(),
                None,
                None,
            )
            .unwrap();
        let local_added: Vec<Value> = serde_json::from_str(&local_added_json).unwrap();
        let local_id = local_added[0]["id"].as_str().unwrap().to_string();
        let stream_json = core.resolve_audio_stream_json(local_id.clone()).unwrap();
        let stream: Value = serde_json::from_str(&stream_json).unwrap();
        assert_eq!(stream["isLocalFile"], Value::Bool(true));
        assert_eq!(stream["mimeType"], Value::String("audio/wav".to_string()));
        assert!(stream["url"].as_str().unwrap().starts_with("file://"));

        // Logout clears in-memory cookie state
        let after_logout: Value = serde_json::from_str(&core.logout_json().unwrap()).unwrap();
        assert_eq!(after_logout["hasCookie"], Value::Bool(false));

        // Cache stats + clear
        let cached_audio = dirs.cache.join("audio").join("tr_demo.m4a");
        fs::write(&cached_audio, vec![1u8; 8192]).unwrap();
        let stats_before: Value = serde_json::from_str(&core.get_cache_stats_json().unwrap()).unwrap();
        assert_eq!(stats_before["cachedCount"], Value::from(1));
        let stats_after: Value = serde_json::from_str(&core.clear_cache_json().unwrap()).unwrap();
        assert_eq!(stats_after["cachedCount"], Value::from(0));

        // Playlist CRUD
        let pl_val: Value = serde_json::from_str(
            &core
                .create_playlist_json("新歌单".to_string(), json!([track_id.clone()]).to_string())
                .unwrap(),
        )
        .unwrap();
        let pl_id = pl_val["id"].as_str().unwrap().to_string();
        let pl_updated: Value = serde_json::from_str(
            &core
                .update_playlist_json(
                    pl_id.clone(),
                    Some("重命名歌单".to_string()),
                    Some(json!([track_id.clone(), local_id.clone()]).to_string()),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(pl_updated["name"], Value::String("重命名歌单".to_string()));
        assert_eq!(pl_updated["trackIds"].as_array().unwrap().len(), 2);
        core.delete_playlist(pl_id).unwrap();

        // Clean up track and lyrics before replacing library via sanitized import
        core.delete_track(track_id).unwrap();

        // Import sanitized legacy desktop library.json strips cookies
        let legacy = json!({
            "version": 1,
            "tracks": [],
            "playlists": [],
            "settings": {
                "volume": 0.6,
                "sessdata": "placeholder-legacy-cookie",
                "biliJct": "placeholder-legacy-jct"
            }
        })
        .to_string();
        let imported_snap: Value =
            serde_json::from_str(&core.import_sanitized_library_json(legacy).unwrap()).unwrap();
        assert_eq!(imported_snap["settings"]["hasCookie"], Value::Bool(false));
        let disk_after_import = fs::read_to_string(dirs.data.join("library.json")).unwrap();
        assert!(!disk_after_import.contains("placeholder-legacy-cookie"));
    }

    #[test]
    fn ffi_core_rejects_empty_dirs_and_strips_cookies_from_settings_patch() {
        assert!(BiliWaveFfiCore::new("".to_string(), "cache".to_string()).is_err());

        let dirs = TestDirs::new("settings");
        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        let patched: Value = serde_json::from_str(
            &core
                .patch_settings_json(
                    json!({
                        "enableHiRes": false,
                        "volume": 0.65,
                        "sessdata": "placeholder-sneaky-sessdata",
                        "biliJct": "placeholder-sneaky-jct"
                    })
                    .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(patched["enableHiRes"], Value::Bool(false));
        assert_eq!(patched["hasCookie"], Value::Bool(false));
        let disk_text = fs::read_to_string(dirs.data.join("library.json")).unwrap();
        assert!(!disk_text.contains("placeholder-sneaky-sessdata"));
        assert!(!disk_text.contains("placeholder-sneaky-jct"));
    }

    #[test]
    fn ffi_core_cookie_login_offline_and_logout_cycle() {
        let dirs = TestDirs::new("cookie");
        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        let logged_in: Value = serde_json::from_str(
            &core
                .login_with_cookie_json(
                    "SESSDATA=placeholder-cookie-1; bili_jct=placeholder-jct-1; DedeUserID=778899".to_string(),
                    false,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(logged_in["hasCookie"], Value::Bool(true));
        assert_eq!(logged_in["dedeUserId"], Value::String("778899".to_string()));

        let logged_out: Value = serde_json::from_str(&core.logout_json().unwrap()).unwrap();
        assert_eq!(logged_out["hasCookie"], Value::Bool(false));
        assert_eq!(logged_out["dedeUserId"], Value::String(String::new()));
    }

    struct MiniMockRequest {
        path: String,
        query: String,
    }

    impl MiniMockRequest {
        fn query_param(&self, key: &str) -> Option<&str> {
            self.query.split('&').find_map(|pair| {
                let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
                if k == key {
                    Some(v)
                } else {
                    None
                }
            })
        }
    }

    struct MiniMockServer {
        base_url: String,
        requests: Arc<Mutex<Vec<MiniMockRequest>>>,
        _rt: Runtime,
    }

    impl MiniMockServer {
        fn start<F>(handler: F) -> Self
        where
            F: Fn(&MiniMockRequest) -> (u16, String) + Send + Sync + 'static,
        {
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            use tokio::net::TcpListener;

            let rt = tokio::runtime::Builder::new_multi_thread()
                .worker_threads(1)
                .enable_all()
                .build()
                .unwrap();
            let requests = Arc::new(Mutex::new(Vec::new()));
            let requests_clone = requests.clone();
            let handler = Arc::new(handler);

            let addr = rt.block_on(async {
                let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
                let addr = listener.local_addr().unwrap();
                tokio::spawn(async move {
                    loop {
                        let Ok((mut stream, _)) = listener.accept().await else {
                            break;
                        };
                        let requests = requests_clone.clone();
                        let handler = handler.clone();
                        tokio::spawn(async move {
                            let mut buf = [0u8; 8192];
                            let Ok(n) = stream.read(&mut buf).await else {
                                return;
                            };
                            if n == 0 {
                                return;
                            }
                            let req_str = String::from_utf8_lossy(&buf[..n]);
                            let first_line = req_str.lines().next().unwrap_or("");
                            let target = first_line.split_whitespace().nth(1).unwrap_or("/");
                            let (path, query) = match target.split_once('?') {
                                Some((p, q)) => (p.to_string(), q.to_string()),
                                None => (target.to_string(), String::new()),
                            };
                            let req = MiniMockRequest { path, query };
                            let (status, body) = handler(&req);
                            requests.lock().unwrap().push(req);
                            let resp = format!(
                                "HTTP/1.1 {status} OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                                body.len()
                            );
                            let _ = stream.write_all(resp.as_bytes()).await;
                        });
                    }
                });
                addr
            });

            Self {
                base_url: format!("http://{addr}"),
                requests,
                _rt: rt,
            }
        }

        fn requests(&self) -> Vec<(String, String)> {
            self.requests
                .lock()
                .unwrap()
                .iter()
                .map(|r| (r.path.clone(), r.query.clone()))
                .collect()
        }
    }

    fn mock_nav_json() -> String {
        json!({
            "code": 0,
            "data": {
                "isLogin": false,
                "wbi_img": {
                    "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                    "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
                }
            }
        })
        .to_string()
    }

    #[test]
    fn import_tracks_json_backfills_missing_cid_via_mock_view() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/view" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "bvid": "BV1JLRS00001",
                        "title": "《二次元歌曲合集》百万豪装录音棚大声听",
                        "pic": "http://i0.hdslb.com/bfs/archive/jlrs.jpg",
                        "duration": 2972,
                        "owner": {"name": "JLRS-LeoFM"},
                        "cid": 987654321,
                        "pages": [
                            {"page": 1, "cid": 987654321, "part": "合集P1", "duration": 2972}
                        ]
                    }
                })
                .to_string(),
            ),
            _ => (404, json!({"code": -404, "message": "not found"}).to_string()),
        });

        let dirs = TestDirs::new("p0-import-backfill");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // Simulate importing a discover/search/favorites card with cid = 0.
        let card_json = json!([{
            "source": "bilibili",
            "bvid": "BV1JLRS00001",
            "cid": 0,
            "page": 1,
            "title": "原始搜索标题",
            "artist": "JLRS-LeoFM",
            "duration": 2972
        }])
        .to_string();

        let added_first: Vec<Value> =
            serde_json::from_str(&core.import_tracks_json(card_json.clone(), None, None).unwrap())
                .unwrap();
        assert_eq!(added_first.len(), 1);
        assert_eq!(added_first[0]["cid"], Value::from(987654321));
        assert_eq!(
            added_first[0]["title"],
            Value::String("《二次元歌曲合集》百万豪装录音棚大声听".to_string())
        );
        assert_eq!(
            added_first[0]["cover"],
            Value::String("https://i0.hdslb.com/bfs/archive/jlrs.jpg".to_string())
        );
        assert_eq!(
            added_first[0]["sourceUrl"],
            Value::String("https://www.bilibili.com/video/BV1JLRS00001".to_string())
        );

        // On-disk library.json has real non-zero cid persisted.
        let disk: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(disk["tracks"].as_array().unwrap().len(), 1);
        assert_eq!(disk["tracks"][0]["cid"], Value::from(987654321));

        // Importing the same bvid again with cid = 0 deduplicates instead of creating a duplicate track.
        let added_second: Vec<Value> =
            serde_json::from_str(&core.import_tracks_json(card_json, None, None).unwrap())
                .unwrap();
        assert_eq!(added_second.len(), 1);
        assert_eq!(added_second[0]["id"], added_first[0]["id"]);
        let disk_after: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(disk_after["tracks"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn resolve_audio_stream_json_heals_legacy_zero_cid_and_persists_quality() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/nav" => (200, mock_nav_json()),
            "/x/web-interface/view" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "bvid": "BV1LEGACY001",
                        "title": "多P老歌合集",
                        "pic": "https://i0.hdslb.com/bfs/archive/legacy.jpg",
                        "duration": 600,
                        "owner": {"name": "JLRS-LeoFM"},
                        "pages": [
                            {"page": 1, "cid": 111111, "part": "第一首", "duration": 250},
                            {"page": 2, "cid": 222222, "part": "第二首", "duration": 350}
                        ]
                    }
                })
                .to_string(),
            ),
            "/x/player/wbi/playurl" => {
                let cid = req.query_param("cid").unwrap_or("0");
                if cid == "0" {
                    (200, json!({"code": -400, "message": "请求错误"}).to_string())
                } else {
                    (
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "quality": 80,
                                "accept_quality": [80, 64],
                                "accept_description": ["1080P 高清", "720P 准高清"],
                                "dash": {
                                    "audio": [{
                                        "id": 30280,
                                        "bandwidth": 192000,
                                        "baseUrl": "https://cdn.invalid/legacy_p2.m4a"
                                    }]
                                }
                            }
                        })
                        .to_string(),
                    )
                }
            }
            _ => (404, json!({"code": -404, "message": "not found"}).to_string()),
        });

        let dirs = TestDirs::new("p0-heal-legacy");
        // Manually seed a legacy library.json with a cid=0, page=2 track.
        let legacy_doc = json!({
            "version": 1,
            "tracks": [{
                "id": "tr_legacy0001",
                "source": "bilibili",
                "bvid": "BV1LEGACY001",
                "cid": 0,
                "page": 2,
                "title": "第二首",
                "artist": "JLRS-LeoFM",
                "album": "多P老歌合集",
                "cover": "https://i0.hdslb.com/bfs/archive/legacy.jpg",
                "duration": 350,
                "sourceUrl": "https://www.bilibili.com/video/BV1LEGACY001?p=2",
                "favorite": false,
                "trimStart": 0.0,
                "trimEnd": 0.0,
                "playCount": 0,
                "addedAt": 1700000000
            }],
            "playlists": [],
            "settings": {}
        });
        fs::write(
            dirs.data.join("library.json"),
            serde_json::to_string_pretty(&legacy_doc).unwrap(),
        )
        .unwrap();

        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        let stream: Value = serde_json::from_str(
            &core
                .resolve_audio_stream_json("tr_legacy0001".to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(stream["isLocalFile"], Value::Bool(false));
        assert_eq!(
            stream["url"],
            Value::String("https://cdn.invalid/legacy_p2.m4a".to_string())
        );
        assert_eq!(
            stream["qualityLabel"],
            Value::String("AAC 192k".to_string())
        );

        // Assert playurl received page-2 cid (222222), NEVER cid=0.
        let playurl_reqs: Vec<String> = mock
            .requests()
            .into_iter()
            .filter(|(p, _)| p == "/x/player/wbi/playurl")
            .map(|(_, q)| q)
            .collect();
        assert_eq!(playurl_reqs.len(), 1);
        assert!(
            playurl_reqs[0].contains("cid=222222"),
            "expected cid=222222 in query: {}",
            playurl_reqs[0]
        );

        // Assert library.json persisted both healed cid and resolved quality.
        let disk: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(disk["tracks"][0]["cid"], Value::from(222222));
        assert_eq!(
            disk["tracks"][0]["quality"],
            Value::String("AAC 192k".to_string())
        );
    }

    #[test]
    fn ffi_core_rejects_out_of_bounds_local_path_read_and_delete() {
        let dirs = TestDirs::new("p1-local-boundary");
        let outside_file = dirs.root.join("outside_secret.txt");
        fs::write(&outside_file, b"secret-content").unwrap();

        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        // Direct import of out-of-bounds localPath is rejected.
        let bad_import = core.import_tracks_json(
            json!([{
                "source": "local",
                "title": "Evil",
                "artist": "Local",
                "localPath": outside_file.to_string_lossy().to_string()
            }])
            .to_string(),
            None,
            None,
        );
        assert!(bad_import.is_err());

        // BW-019: Sanitized backup import filters dead / out-of-bounds local tracks completely.
        let backup = json!({
            "version": 1,
            "tracks": [{
                "id": "tr_backup_local",
                "source": "local",
                "title": "Backup Evil",
                "artist": "Local",
                "local_path": outside_file.to_string_lossy().to_string()
            }],
            "playlists": [],
            "settings": {}
        })
        .to_string();
        let snap: Value =
            serde_json::from_str(&core.import_sanitized_library_json(backup).unwrap()).unwrap();
        assert!(snap["tracks"].as_array().unwrap().is_empty());
        assert!(matches!(
            core.delete_track("tr_backup_local".to_string()),
            Err(FfiError::NotFound { .. })
        ));
        assert!(outside_file.exists(), "outside file must never be deleted");

        // Pre-existing tampered library.json with out-of-bounds local_path cannot be read or deleted.
        let tampered = json!({
            "version": 1,
            "tracks": [{
                "id": "tr_tampered",
                "source": "local",
                "title": "Tampered",
                "artist": "Local",
                "local_path": outside_file.to_string_lossy().to_string()
            }],
            "playlists": [],
            "settings": {}
        });
        fs::write(
            dirs.data.join("library.json"),
            serde_json::to_string_pretty(&tampered).unwrap(),
        )
        .unwrap();
        let reloaded = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();
        assert!(reloaded
            .resolve_audio_stream_json("tr_tampered".to_string())
            .is_err());
        reloaded.delete_track("tr_tampered".to_string()).unwrap();
        assert!(
            outside_file.exists(),
            "deleting tampered track must never delete file outside local_audio_dir"
        );
    }

    #[test]
    fn create_playlist_json_persists_batch_in_single_transaction_and_deduplicates() {
        let dirs = TestDirs::new("p1-5-batch-playlist");
        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        let ids: Vec<String> = (0..12).map(|i| format!("tr_batch_{i:02}")).collect();
        let mut with_dups = ids.clone();
        with_dups.push("tr_batch_00".to_string());
        with_dups.push(String::new());
        with_dups.push("tr_batch_05".to_string());

        let created_json = core
            .create_playlist_json(
                "  批量歌单  ".to_string(),
                serde_json::to_string(&with_dups).unwrap(),
            )
            .unwrap();
        let created: Value = serde_json::from_str(&created_json).unwrap();
        assert!(created["id"].as_str().unwrap().starts_with("pl_"));
        assert_eq!(created["name"], Value::String("批量歌单".to_string()));
        assert_eq!(created["trackIds"], json!(ids));

        // On-disk library.json has the playlist and no leftover .tmp files.
        let disk: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(disk["playlists"].as_array().unwrap().len(), 1);
        assert_eq!(disk["playlists"][0]["trackIds"], json!(ids));
        for entry in fs::read_dir(&dirs.data).unwrap() {
            let name = entry.unwrap().file_name().to_string_lossy().to_string();
            assert!(!name.ends_with(".tmp"), "unexpected leftover tmp file: {name}");
        }

        // Empty playlist name is rejected.
        assert!(core
            .create_playlist_json("   ".to_string(), "[]".to_string())
            .is_err());
    }

    #[test]
    fn save_lyrics_json_validates_before_mutating_offset_and_preserves_bilingual_lines() {
        let dirs = TestDirs::new("p1-5-lyrics-bilingual");
        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        let added: Vec<Value> = serde_json::from_str(
            &core
                .import_tracks_json(
                    json!([{
                        "source": "bilibili",
                        "bvid": "BV1LYRIC0001",
                        "cid": 55555,
                        "title": "晴天",
                        "artist": "周杰伦",
                        "duration": 240
                    }])
                    .to_string(),
                    None,
                    None,
                )
                .unwrap(),
        )
        .unwrap();
        let track_id = added[0]["id"].as_str().unwrap().to_string();

        // Save initial valid LRC with offset 1.25.
        core.save_lyrics_json(
            track_id.clone(),
            "[00:01.00]第一句\n[00:05.00]第二句".to_string(),
            1.25,
        )
        .unwrap();

        // Invalid/empty lyrics must fail BEFORE modifying track.lyricOffset.
        assert!(core
            .save_lyrics_json(track_id.clone(), "   ".to_string(), 9.5)
            .is_err());
        assert!(core
            .save_lyrics_json(track_id.clone(), "[]".to_string(), 9.5)
            .is_err());
        let disk_after_err: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(
            disk_after_err["tracks"][0]["lyricOffset"],
            Value::from(1.25),
            "invalid lyrics must not partially mutate lyricOffset"
        );

        // Save multi-source candidate JSON with 4 bilingual `trans` lines (normal cache requires >= 4 lines).
        let candidate_payload = json!({
            "source": "网易云 · 晴天",
            "lines": [
                {"timeSec": 1.0, "text": "故事的小黄花", "trans": "The little yellow flower"},
                {"timeSec": 5.0, "text": "从出生那年就飘着", "trans": "Floating since the year I was born"},
                {"timeSec": 9.0, "text": "童年的荡秋千", "trans": "The swing of childhood"},
                {"timeSec": 13.0, "text": "随记忆一直晃到现在", "trans": "Swaying with memory until now"}
            ]
        })
        .to_string();
        let saved: Value = serde_json::from_str(
            &core
                .save_lyrics_json(track_id.clone(), candidate_payload, -0.5)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(saved["source"], Value::String("网易云 · 晴天".to_string()));
        assert_eq!(saved["offsetSec"], Value::from(-0.5));
        assert_eq!(
            saved["lines"][0]["trans"],
            Value::String("The little yellow flower".to_string())
        );

        // Reloading lyrics via get_lyrics_json hits local cache and preserves bilingual translations & offset.
        let loaded: Value = serde_json::from_str(
            &core.get_lyrics_json(track_id.clone(), false).unwrap(),
        )
        .unwrap();
        assert_eq!(loaded["source"], Value::String("网易云 · 晴天".to_string()));
        assert_eq!(loaded["offsetSec"], Value::from(-0.5));
        assert_eq!(loaded["lines"].as_array().unwrap().len(), 4);
        assert_eq!(
            loaded["lines"][1]["trans"],
            Value::String("Floating since the year I was born".to_string())
        );
    }

    #[test]
    fn resolve_audio_stream_fresh_encodes_special_file_urls_checks_quality_and_bypasses_cache() {
        let playurl_hits = Arc::new(AtomicU64::new(0));
        let hits_for_mock = playurl_hits.clone();
        let mock = MiniMockServer::start(move |req| match req.path.as_str() {
            "/x/web-interface/nav" => (200, mock_nav_json()),
            "/x/player/wbi/playurl" => {
                let n = hits_for_mock.fetch_add(1, Ordering::SeqCst) + 1;
                (
                    200,
                    json!({
                        "code": 0,
                        "data": {
                            "quality": 80,
                            "accept_quality": [112, 80, 64],
                            "accept_description": ["1080P+", "1080P", "720P"],
                            "dash": {
                                "audio": [{
                                    "id": 30280,
                                    "bandwidth": 192000,
                                    "baseUrl": format!("https://cdn.invalid/fresh_{n}.m4a"),
                                    "backupUrl": [format!("https://backup.invalid/fresh_{n}.m4a")]
                                }]
                            }
                        }
                    })
                    .to_string(),
                )
            }
            _ => (404, json!({"code": -404, "message": "not found"}).to_string()),
        });

        let dirs = TestDirs::new("p1-5-fresh-and-url");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // 1. Local file with spaces, `#`, and `%` must be properly percent-encoded as a valid `file://` URL.
        let special_file = dirs.data.join("local_audio").join("my song #1 100%.wav");
        fs::write(&special_file, b"RIFF\x24\x00\x00\x00WAVEfmt ").unwrap();
        let local_added: Vec<Value> = serde_json::from_str(
            &core
                .import_tracks_json(
                    json!([{
                        "source": "local",
                        "title": "Special",
                        "artist": "Local",
                        "localPath": special_file.to_string_lossy().to_string()
                    }])
                    .to_string(),
                    None,
                    None,
                )
                .unwrap(),
        )
        .unwrap();
        let local_id = local_added[0]["id"].as_str().unwrap().to_string();
        let local_stream: Value =
            serde_json::from_str(&core.resolve_audio_stream_json(local_id).unwrap()).unwrap();
        let file_url = local_stream["url"].as_str().unwrap();
        assert!(file_url.starts_with("file://"), "url={file_url}");
        assert!(file_url.contains("my%20song%20%231%20100%25.wav"), "url={file_url}");
        let parsed = Url::parse(file_url).expect("must be valid RFC 8089 file URL");
        assert_eq!(
            fs::canonicalize(parsed.to_file_path().unwrap()).unwrap(),
            fs::canonicalize(&special_file).unwrap()
        );

        // 2. Bilibili track with disk cache: hits cache under default settings, bypasses on low-qn/no-hires or force_refresh=true.
        let bili_added: Vec<Value> = serde_json::from_str(
            &core
                .import_tracks_json(
                    json!([{
                        "source": "bilibili",
                        "bvid": "BV1FRESH0001",
                        "cid": 33333,
                        "title": "缓存与强刷测试",
                        "artist": "UP",
                        "duration": 200
                    }])
                    .to_string(),
                    None,
                    None,
                )
                .unwrap(),
        )
        .unwrap();
        let bili_id = bili_added[0]["id"].as_str().unwrap().to_string();
        let cached_file = dirs.cache.join("audio").join(format!("{bili_id}.m4a"));
        fs::write(&cached_file, vec![0x5Au8; 8192]).unwrap();

        // Default preferredQn=0, enableHiRes=true -> hits disk cache, 0 playurl requests.
        let hit: Value = serde_json::from_str(
            &core.resolve_audio_stream_json(bili_id.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(hit["isLocalFile"], Value::Bool(true));
        assert!(hit["url"].as_str().unwrap().starts_with("file://"));
        assert_eq!(playurl_hits.load(Ordering::SeqCst), 0);

        // force_refresh=true bypasses disk cache and fetches online playurl #1 + backupUrls.
        let fresh1: Value = serde_json::from_str(
            &core
                .resolve_audio_stream_fresh_json(bili_id.clone(), true)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(fresh1["isLocalFile"], Value::Bool(false));
        assert_eq!(fresh1["url"], "https://cdn.invalid/fresh_1.m4a");
        assert_eq!(
            fresh1["backupUrls"],
            json!(["https://backup.invalid/fresh_1.m4a"])
        );
        assert_eq!(playurl_hits.load(Ordering::SeqCst), 1);

        // Calling force_refresh=true a second time bypasses in-memory stream URL cache too (hits playurl #2).
        let fresh2: Value = serde_json::from_str(
            &core
                .resolve_audio_stream_fresh_json(bili_id.clone(), true)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(fresh2["url"], "https://cdn.invalid/fresh_2.m4a");
        assert_eq!(playurl_hits.load(Ordering::SeqCst), 2);

        // Disabling enableHiRes bypasses disk cache even with force_refresh=false.
        core.patch_settings_json(json!({"enableHiRes": false}).to_string())
            .unwrap();
        let no_hires: Value = serde_json::from_str(
            &core.resolve_audio_stream_json(bili_id).unwrap(),
        )
        .unwrap();
        assert_eq!(no_hires["isLocalFile"], Value::Bool(false));
        assert_eq!(playurl_hits.load(Ordering::SeqCst), 3);
    }

    #[test]
    fn qr_poll_persists_dede_uid_when_profile_fails_and_cookie_login_backfills_mid() {
        let nav_fail = Arc::new(std::sync::atomic::AtomicBool::new(true));
        let nav_fail_for_mock = nav_fail.clone();
        let mock = MiniMockServer::start(move |req| match req.path.as_str() {
            "/x/passport-login/web/qrcode/poll" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "code": 0,
                        "message": "",
                        "url": "https://passport.biligame.com/crossDomain?SESSDATA=placeholder-qr-s&bili_jct=placeholder-qr-j&DedeUserID=556677"
                    }
                })
                .to_string(),
            ),
            "/x/web-interface/nav" => {
                if nav_fail_for_mock.load(Ordering::SeqCst) {
                    (500, "internal error".to_string())
                } else {
                    (
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "isLogin": true,
                                "mid": 889900,
                                "uname": "测试号",
                                "face": "https://i0.hdslb.com/face.jpg",
                                "vipStatus": 1,
                                "vip_label": {"text": "大会员"},
                                "level_info": {"current_level": 6}
                            }
                        })
                        .to_string(),
                    )
                }
            }
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("p1-5-login-dede");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // 1. QR poll succeeds while /nav fails: dedeUserId must still be persisted to library.json.
        let poll: Value = serde_json::from_str(
            &core.poll_qr_login_json("key_1".to_string()).unwrap(),
        )
        .unwrap();
        assert_eq!(poll["status"], "CONFIRMED");
        assert_eq!(poll["dedeUserId"], "556677");
        assert_eq!(poll["user"], Value::Null);
        let disk: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(disk["settings"]["dedeUserId"], "556677");

        // 2. Cookie login without DedeUserID in input backfills from profile.mid.
        nav_fail.store(false, Ordering::SeqCst);
        let view: Value = serde_json::from_str(
            &core
                .login_with_cookie_json("placeholder-bare-sessdata".to_string(), true)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(view["hasCookie"], true);
        assert_eq!(view["dedeUserId"], "889900");
        let disk2: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(disk2["settings"]["dedeUserId"], "889900");
    }

    #[test]
    fn ffi_delete_track_protects_shared_chapter_cache_until_last_reference_removed() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/nav" => (200, mock_nav_json()),
            "/x/web-interface/view" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "bvid": "BV1CHAP0001",
                        "title": "章节合集",
                        "pic": "https://i0.hdslb.com/pic.jpg",
                        "duration": 240,
                        "desc": "",
                        "owner": {"name": "UP"},
                        "cid": 77777,
                        "pages": [{"page": 1, "cid": 77777, "part": "章节合集", "duration": 240}]
                    }
                })
                .to_string(),
            ),
            "/x/player/wbi/v2" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "view_points": [
                            {"type": 2, "content": "第一章", "from": 0, "to": 120},
                            {"type": 2, "content": "第二章", "from": 120, "to": 240}
                        ]
                    }
                })
                .to_string(),
            ),
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("p1-5-chapter-refcheck");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        let added: Vec<Value> = serde_json::from_str(
            &core
                .import_tracks_json(
                    json!([{
                        "source": "bilibili",
                        "bvid": "BV1CHAP0001",
                        "cid": 77777,
                        "title": "章节合集",
                        "artist": "UP",
                        "duration": 240
                    }])
                    .to_string(),
                    None,
                    None,
                )
                .unwrap(),
        )
        .unwrap();
        let orig_id = added[0]["id"].as_str().unwrap().to_string();

        let split: Value =
            serde_json::from_str(&core.split_chapters_json(orig_id.clone()).unwrap()).unwrap();
        let ch1 = split["tracks"][0]["id"].as_str().unwrap().to_string();
        let ch2 = split["tracks"][1]["id"].as_str().unwrap().to_string();

        let shared_cache = dirs.cache.join("audio").join(format!("{orig_id}.m4a"));
        fs::write(&shared_cache, vec![0x33u8; 8192]).unwrap();

        core.delete_track(ch1).unwrap();
        assert!(shared_cache.is_file(), "deleting chapter 1 must keep shared cache");

        core.delete_track(ch2).unwrap();
        assert!(
            shared_cache.is_file(),
            "deleting chapter 2 must keep shared cache while original track still exists"
        );

        core.delete_track(orig_id).unwrap();
        assert!(
            !shared_cache.exists(),
            "deleting last track referencing shared cache_key must remove cache file"
        );
    }

    #[test]
    fn update_playlist_json_supports_default_play_mode_patch_normalize_clear_and_legacy_array() {
        let dirs = TestDirs::new("p2-playlist-default-mode");
        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        let created: Value = serde_json::from_str(
            &core
                .create_playlist_json("通勤歌单".to_string(), json!(["tr_1"]).to_string())
                .unwrap(),
        )
        .unwrap();
        let pid = created["id"].as_str().unwrap().to_string();
        assert!(created.get("defaultPlayMode").is_none());

        // 1. Set defaultPlayMode via patch object without altering name or trackIds.
        let set_shuffle: Value = serde_json::from_str(
            &core
                .update_playlist_json(
                    pid.clone(),
                    None,
                    Some(json!({ "defaultPlayMode": "shuffle" }).to_string()),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(set_shuffle["name"], "通勤歌单");
        assert_eq!(set_shuffle["trackIds"], json!(["tr_1"]));
        assert_eq!(set_shuffle["defaultPlayMode"], "shuffle");

        // 2. Legacy array argument still replaces trackIds and preserves defaultPlayMode.
        let legacy_arr: Value = serde_json::from_str(
            &core
                .update_playlist_json(
                    pid.clone(),
                    Some("早晚通勤".to_string()),
                    Some(json!(["tr_1", "tr_2", "tr_1"]).to_string()),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(legacy_arr["name"], "早晚通勤");
        assert_eq!(legacy_arr["trackIds"], json!(["tr_1", "tr_2"]));
        assert_eq!(legacy_arr["defaultPlayMode"], "shuffle");

        // 3. Normalize legacy "sequence" -> "list_loop" alongside explicit null optional fields.
        let normalized: Value = serde_json::from_str(
            &core
                .update_playlist_json(
                    pid.clone(),
                    None,
                    Some(
                        json!({
                            "name": null,
                            "trackIds": null,
                            "defaultPlayMode": "sequence"
                        })
                        .to_string(),
                    ),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(normalized["name"], "早晚通勤");
        assert_eq!(normalized["trackIds"], json!(["tr_1", "tr_2"]));
        assert_eq!(normalized["defaultPlayMode"], "list_loop");

        // 4. Combined patch with explicit name arg overriding object name + trackIds + order_once.
        let combined: Value = serde_json::from_str(
            &core
                .update_playlist_json(
                    pid.clone(),
                    Some("睡前专辑".to_string()),
                    Some(
                        json!({
                            "name": "被覆盖名",
                            "trackIds": ["tr_3", "tr_4"],
                            "defaultPlayMode": "order_once"
                        })
                        .to_string(),
                    ),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(combined["name"], "睡前专辑");
        assert_eq!(combined["trackIds"], json!(["tr_3", "tr_4"]));
        assert_eq!(combined["defaultPlayMode"], "order_once");

        // 5. Invalid mode fails atomically without mutating name or trackIds.
        assert!(core
            .update_playlist_json(
                pid.clone(),
                Some("不应改名".to_string()),
                Some(json!({ "trackIds": ["tr_bad"], "defaultPlayMode": "bogus_mode" }).to_string()),
            )
            .is_err());
        let snapshot: Value = serde_json::from_str(&core.load_library_json().unwrap()).unwrap();
        assert_eq!(snapshot["playlists"][0]["name"], "睡前专辑");
        assert_eq!(snapshot["playlists"][0]["trackIds"], json!(["tr_3", "tr_4"]));
        assert_eq!(snapshot["playlists"][0]["defaultPlayMode"], "order_once");

        // 6. Explicit null, empty string, and "follow_global" all clear defaultPlayMode from JSON & disk.
        for clear_payload in [
            json!({ "defaultPlayMode": null }),
            json!({ "defaultPlayMode": "" }),
            json!({ "defaultPlayMode": "follow_global" }),
        ] {
            core.update_playlist_json(
                pid.clone(),
                None,
                Some(json!({ "defaultPlayMode": "single" }).to_string()),
            )
            .unwrap();

            let cleared: Value = serde_json::from_str(
                &core
                    .update_playlist_json(pid.clone(), None, Some(clear_payload.to_string()))
                    .unwrap(),
            )
            .unwrap();
            assert!(
                cleared.get("defaultPlayMode").is_none(),
                "cleared response must omit defaultPlayMode: {cleared}"
            );
            let disk: Value = serde_json::from_str(
                &fs::read_to_string(dirs.data.join("library.json")).unwrap(),
            )
            .unwrap();
            assert!(
                disk["playlists"][0].get("defaultPlayMode").is_none(),
                "cleared disk library.json must omit defaultPlayMode"
            );
        }

        // 7. Reloading from disk preserves persisted defaultPlayMode and keeps v1 clean.
        core.update_playlist_json(
            pid.clone(),
            None,
            Some(json!({ "defaultPlayMode": "order_once" }).to_string()),
        )
        .unwrap();
        let reloaded = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();
        let reloaded_snap: Value =
            serde_json::from_str(&reloaded.load_library_json().unwrap()).unwrap();
        assert_eq!(reloaded_snap["playlists"][0]["defaultPlayMode"], "order_once");
    }

    #[test]
    fn check_update_json_detects_newer_release_parses_sha256_and_rejects_invalid_target() {
        let expected_sha = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
        let sums = format!("{expected_sha}  BiliWave_2.2.0_android-arm64.apk\n");
        let base_slot: Arc<Mutex<String>> = Arc::new(Mutex::new(String::new()));
        let base_for_handler = Arc::clone(&base_slot);
        let sums_for_handler = sums.clone();

        let mock = MiniMockServer::start(move |req| {
            let base = base_for_handler.lock().unwrap().clone();
            match req.path.as_str() {
                "/releases/latest" => (
                    200,
                    json!({
                        "tag_name": "v2.2.0",
                        "html_url": "https://github.com/Dongyurocket/BiliWave/releases/tag/v2.2.0",
                        "body": "- 修复与优化\n- 应用内检查更新",
                        "published_at": "2026-12-22T15:00:00Z",
                        "draft": false,
                        "prerelease": false,
                        "assets": [
                            {
                                "name": "BiliWave_2.2.0_android-arm64.apk",
                                "size": 8_500_000,
                                "browser_download_url": format!("{base}/dl/BiliWave_2.2.0_android-arm64.apk")
                            },
                            {
                                "name": "SHA256SUMS.txt",
                                "size": sums_for_handler.len(),
                                "browser_download_url": format!("{base}/dl/SHA256SUMS.txt")
                            }
                        ]
                    })
                    .to_string(),
                ),
                "/dl/SHA256SUMS.txt" => (200, sums_for_handler.clone()),
                _ => (404, json!({"error": "not found"}).to_string()),
            }
        });
        *base_slot.lock().unwrap() = mock.base_url.clone();

        let dirs = TestDirs::new("u2-check-update");
        let update_endpoints =
            UpdateEndpoints::for_local_mock(format!("{}/releases/latest", mock.base_url));
        let core = BiliWaveFfiCore::new_with_all_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            BiliEndpoints::default(),
            LyricsEndpoints::default(),
            update_endpoints,
        )
        .unwrap();

        let newer: Value = serde_json::from_str(
            &core
                .check_update_json("2.1.0".to_string(), "android_arm64".to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(newer["currentVersion"], "2.1.0");
        assert_eq!(newer["latestVersion"], "2.2.0");
        assert_eq!(newer["tagName"], "v2.2.0");
        assert_eq!(newer["hasUpdate"], true);
        assert_eq!(newer["publishedAt"], "2026-12-22T15:00:00Z");
        assert_eq!(
            newer["releaseUrl"],
            "https://github.com/Dongyurocket/BiliWave/releases/tag/v2.2.0"
        );
        assert_eq!(newer["assetName"], "BiliWave_2.2.0_android-arm64.apk");
        assert_eq!(newer["assetSizeBytes"], 8_500_000);
        assert_eq!(newer["expectedSha256"], expected_sha);

        let same: Value = serde_json::from_str(
            &core
                .check_update_json("2.2.0".to_string(), "android_arm64".to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(same["hasUpdate"], false);

        assert!(core
            .check_update_json("2.1.0".to_string(), "unknown_target".to_string())
            .is_err());
    }

    fn mini_query_param(query: &str, key: &str) -> Option<String> {
        query.split('&').find_map(|pair| {
            let (name, value) = pair.split_once('=').unwrap_or((pair, ""));
            if name == key {
                Some(value.to_string())
            } else {
                None
            }
        })
    }

    #[test]
    fn preview_stream_and_lyrics_do_not_pollute_library_or_audio_cache() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/nav" => (200, mock_nav_json()),
            "/x/web-interface/view" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "bvid": "BV1PREVIEW01",
                        "title": "试听测试视频",
                        "pic": "http://i0.hdslb.com/bfs/archive/preview.jpg",
                        "duration": 240,
                        "owner": {"name": "试听UP"},
                        "cid": 22222,
                        "pages": [
                            {"page": 1, "cid": 22222, "part": "试听P1", "duration": 240}
                        ]
                    }
                })
                .to_string(),
            ),
            "/x/player/wbi/playurl" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [80],
                        "accept_description": ["1080P 高清"],
                        "dash": {
                            "audio": [{
                                "id": 30280,
                                "bandwidth": 132000,
                                "baseUrl": "https://cdn.invalid/preview.m4a",
                                "backupUrl": ["https://backup.invalid/preview_b.m4a"]
                            }]
                        }
                    }
                })
                .to_string(),
            ),
            "/x/player/wbi/v2" => (
                200,
                json!({"code": 0, "data": {"subtitle": {"subtitles": []}}}).to_string(),
            ),
            "/api/search/get/web" => (
                200,
                json!({
                    "result": {
                        "songs": [{
                            "id": 9001,
                            "name": "晴天",
                            "artists": [{"name": "周杰伦"}],
                            "duration": 269000
                        }]
                    }
                })
                .to_string(),
            ),
            "/api/song/lyric" => (
                200,
                json!({
                    "lrc": {
                        "lyric": "[00:01.00]故事的小黄花\n[00:05.00]从出生那年就飘着\n[00:09.00]童年的荡秋千\n[00:13.00]随记忆一直晃到现在"
                    },
                    "tlyric": {
                        "lyric": "[00:01.00]The little yellow flower"
                    }
                })
                .to_string(),
            ),
            "/api/search" => (200, "[]".to_string()),
            _ => (404, json!({"code": -404, "message": "not found"}).to_string()),
        });

        let dirs = TestDirs::new("preview-isolation");
        let bili_endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let lyrics_endpoints = LyricsEndpoints::new(
            mock.base_url.clone(),
            mock.base_url.clone(),
            mock.base_url.clone(),
        );
        let core = BiliWaveFfiCore::new_with_all_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            bili_endpoints,
            lyrics_endpoints,
            UpdateEndpoints::default(),
        )
        .unwrap();

        // 先导入一首正式曲目并注入内存凭据，建立非空曲库基线。
        let imported: Vec<Value> = serde_json::from_str(
            &core
                .import_tracks_json(
                    json!([{
                        "source": "bilibili",
                        "bvid": "BV1REAL00001",
                        "cid": 555,
                        "title": "已入库曲目",
                        "artist": "正式UP",
                        "duration": 200
                    }])
                    .to_string(),
                    None,
                    None,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(imported.len(), 1);
        core.set_credentials(
            "placeholder-preview-sess".to_string(),
            "placeholder-preview-jct".to_string(),
            "123456".to_string(),
        )
        .unwrap();

        let library_path = dirs.data.join("library.json");
        let library_before = fs::read(&library_path).unwrap();

        // cid <= 0 时先经 view 解析 cid，再走 DASH 音频解析，不触碰曲库。
        let stream: Value = serde_json::from_str(
            &core
                .resolve_preview_audio_stream_json("BV1PREVIEW01".to_string(), 0, false)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            stream["trackId"],
            Value::String("preview_BV1PREVIEW01_22222".to_string())
        );
        assert_eq!(
            stream["url"],
            Value::String("https://cdn.invalid/preview.m4a".to_string())
        );
        assert_eq!(
            stream["backupUrls"],
            json!(["https://backup.invalid/preview_b.m4a"])
        );
        assert_eq!(stream["mimeType"], Value::String("audio/mp4".to_string()));
        assert_eq!(
            stream["qualityLabel"],
            Value::String("AAC 132k".to_string())
        );
        assert_eq!(stream["isLocalFile"], Value::Bool(false));
        assert!(stream["headers"].get("User-Agent").is_some());
        assert!(stream["headers"].get("Cookie").is_some());
        assert!(stream["expiresAtEpochSec"].as_i64().unwrap() > 0);

        let requests = mock.requests();
        let view_count = |list: &[(String, String)]| {
            list.iter()
                .filter(|(path, _)| path == "/x/web-interface/view")
                .count()
        };
        let playurl_requests = |list: &[(String, String)]| {
            list.iter()
                .filter(|(path, _)| path == "/x/player/wbi/playurl")
                .map(|(_, query)| query.clone())
                .collect::<Vec<_>>()
        };
        assert_eq!(view_count(&requests), 1);
        let playurls = playurl_requests(&requests);
        assert_eq!(playurls.len(), 1);
        assert_eq!(mini_query_param(&playurls[0], "cid").as_deref(), Some("22222"));

        // force_refresh 绕过进程内流缓存重新请求 playurl，且已有 cid 时不再重复解析 view。
        let refreshed: Value = serde_json::from_str(
            &core
                .resolve_preview_audio_stream_json("BV1PREVIEW01".to_string(), 22222, true)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            refreshed["trackId"],
            Value::String("preview_BV1PREVIEW01_22222".to_string())
        );
        let requests = mock.requests();
        assert_eq!(view_count(&requests), 1);
        assert_eq!(playurl_requests(&requests).len(), 2);

        // 试听歌词：返回与 get_lyrics_json 相同结构，trackId 与试听流一致。
        let preview_lyrics: Value = serde_json::from_str(
            &core
                .get_preview_lyrics_json(
                    "BV1PREVIEW01".to_string(),
                    22222,
                    "晴天".to_string(),
                    "周杰伦".to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            preview_lyrics["trackId"],
            Value::String("preview_BV1PREVIEW01_22222".to_string())
        );
        assert_eq!(
            preview_lyrics["source"],
            Value::String("晴天 · 周杰伦".to_string())
        );
        assert_eq!(preview_lyrics["offsetSec"], Value::from(0.0));
        let lines = preview_lyrics["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 4);
        assert!(lines[0]["timeSec"].is_number());
        assert_eq!(lines[0]["text"], Value::String("故事的小黄花".to_string()));
        assert_eq!(
            lines[0]["trans"],
            Value::String("The little yellow flower".to_string())
        );

        // 试听全程不得改动 library.json、不得落盘音频缓存或自定义歌词。
        assert_eq!(fs::read(&library_path).unwrap(), library_before);
        let library_text = String::from_utf8(library_before).unwrap();
        assert!(!library_text.contains("preview_"));
        assert!(!library_text.contains("BV1PREVIEW01"));
        assert!(!library_text.contains("placeholder-preview-sess"));
        assert!(!library_text.contains("placeholder-preview-jct"));
        let snapshot: Value =
            serde_json::from_str(&core.load_library_json().unwrap()).unwrap();
        assert_eq!(snapshot["tracks"].as_array().unwrap().len(), 1);
        assert_eq!(
            snapshot["tracks"][0]["bvid"],
            Value::String("BV1REAL00001".to_string())
        );
        let audio_cache_files = fs::read_dir(dirs.cache.join("audio"))
            .map(|entries| entries.filter_map(Result::ok).count())
            .unwrap_or(0);
        assert_eq!(audio_cache_files, 0);
        let custom_lyrics_files = fs::read_dir(dirs.cache.join("lyrics"))
            .map(|entries| {
                entries
                    .filter_map(Result::ok)
                    .filter(|entry| {
                        entry
                            .file_name()
                            .to_string_lossy()
                            .ends_with(".custom.json")
                    })
                    .count()
            })
            .unwrap_or(0);
        assert_eq!(custom_lyrics_files, 0);
    }

    #[test]
    fn discover_v2_and_search_v2_forward_mode_mid_and_order_offline() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/nav" => (200, mock_nav_json()),
            "/x/space/wbi/arc/search" => {
                let mid = req.query_param("mid").unwrap_or("");
                let bvid = if mid == "9666167" {
                    "BV1UP00000001"
                } else {
                    "BV1UP00000002"
                };
                (
                    200,
                    json!({
                        "code": 0,
                        "data": {"list": {"vlist": [{
                            "bvid": bvid,
                            "title": "晴天 周杰伦",
                            "author": "UP",
                            "length": "5:00",
                            "play": 100
                        }]}}
                    })
                    .to_string(),
                )
            }
            "/x/web-interface/wbi/search/type" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "result": [{
                            "bvid": "BV1GLOBAL0001",
                            "title": "晴天 周杰伦 无损",
                            "author": "歌手",
                            "duration": "6:00",
                            "play": 9999
                        }]
                    }
                })
                .to_string(),
            ),
            "/x/web-interface/region/feed/rcmd" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "archives": [{
                            "bvid": "BV1FEED00001",
                            "title": "推荐单曲",
                            "duration": 210,
                            "cover": "http://i0.hdslb.com/f.jpg",
                            "author": {"name": "音乐UP"},
                            "stat": {"view": 999},
                            "cid": 88
                        }]
                    }
                })
                .to_string(),
            ),
            _ => (404, json!({"code": -404, "message": "not found"}).to_string()),
        });

        let dirs = TestDirs::new("discover-search-v2");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // 1. 精选 UP：up_mid 精确过滤 + order=pubdate 透传。
        let before = mock.requests().len();
        let ups: Vec<Value> = serde_json::from_str(
            &core
                .get_discover_feed_v2_json(
                    "ups".to_string(),
                    1,
                    "9666167".to_string(),
                    "pubdate".to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(ups.len(), 1);
        assert_eq!(ups[0]["bvid"], Value::String("BV1UP00000001".to_string()));
        assert_eq!(ups[0]["mid"], Value::from(9666167));
        assert_eq!(ups[0]["isPriority"], Value::Bool(true));
        let arc_requests: Vec<(String, String)> = mock.requests()[before..]
            .iter()
            .filter(|(path, _)| path == "/x/space/wbi/arc/search")
            .cloned()
            .collect();
        assert_eq!(arc_requests.len(), 1);
        assert_eq!(
            mini_query_param(&arc_requests[0].1, "mid").as_deref(),
            Some("9666167")
        );
        assert_eq!(
            mini_query_param(&arc_requests[0].1, "order").as_deref(),
            Some("pubdate")
        );

        // 2. 空 up_mid / 空 order 走默认 all / click，聚合全部默认优先 UP。
        let before = mock.requests().len();
        let ups_all: Vec<Value> = serde_json::from_str(
            &core
                .get_discover_feed_v2_json("ups".to_string(), 1, String::new(), String::new())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(ups_all.len(), 2);
        let arc_requests: Vec<(String, String)> = mock.requests()[before..]
            .iter()
            .filter(|(path, _)| path == "/x/space/wbi/arc/search")
            .cloned()
            .collect();
        assert_eq!(arc_requests.len(), 2);
        let mids: Vec<String> = arc_requests
            .iter()
            .filter_map(|(_, query)| mini_query_param(query, "mid"))
            .collect();
        assert!(mids.iter().any(|mid| mid == "9666167"));
        assert!(mids.iter().any(|mid| mid == "3493082817366845"));
        assert!(arc_requests
            .iter()
            .all(|(_, query)| mini_query_param(query, "order").as_deref() == Some("click")));

        // 3. 五档 mode 均透传给 fetch_recommend 并返回条目。
        for mode in ["ups", "for_you", "hires", "vocal", "mix"] {
            let items: Vec<Value> = serde_json::from_str(
                &core
                    .get_discover_feed_v2_json(
                        mode.to_string(),
                        1,
                        "all".to_string(),
                        "click".to_string(),
                    )
                    .unwrap(),
            )
            .unwrap();
            assert!(!items.is_empty(), "mode={mode} 应返回发现条目");
        }

        // 4. 搜索 v2：order=pubdate 透传到全站搜索与 UP 投稿搜索。
        let before = mock.requests().len();
        let results: Vec<Value> = serde_json::from_str(
            &core
                .search_bilibili_v2_json("晴天 周杰伦".to_string(), 1, "pubdate".to_string())
                .unwrap(),
        )
        .unwrap();
        assert!(results
            .iter()
            .any(|item| item["bvid"] == Value::String("BV1GLOBAL0001".to_string())));
        let search_requests: Vec<(String, String)> = mock.requests()[before..]
            .iter()
            .filter(|(path, _)| path == "/x/web-interface/wbi/search/type")
            .cloned()
            .collect();
        assert_eq!(search_requests.len(), 1);
        assert_eq!(
            mini_query_param(&search_requests[0].1, "order").as_deref(),
            Some("pubdate")
        );
        let arc_requests: Vec<(String, String)> = mock.requests()[before..]
            .iter()
            .filter(|(path, _)| path == "/x/space/wbi/arc/search")
            .cloned()
            .collect();
        assert!(!arc_requests.is_empty());
        assert!(arc_requests
            .iter()
            .all(|(_, query)| mini_query_param(query, "order").as_deref() == Some("pubdate")));

        // 5. 空 order 默认回退 totalrank；UP 投稿排序仍用 click。
        let before = mock.requests().len();
        let _: Vec<Value> = serde_json::from_str(
            &core
                .search_bilibili_v2_json("晴天 周杰伦".to_string(), 1, String::new())
                .unwrap(),
        )
        .unwrap();
        let search_requests: Vec<(String, String)> = mock.requests()[before..]
            .iter()
            .filter(|(path, _)| path == "/x/web-interface/wbi/search/type")
            .cloned()
            .collect();
        assert_eq!(search_requests.len(), 1);
        assert_eq!(
            mini_query_param(&search_requests[0].1, "order").as_deref(),
            Some("totalrank")
        );
    }

    #[test]
    fn priority_up_add_delete_validates_dedupes_and_saves_sanitized_library_offline() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/card" => {
                let mid = req.query_param("mid").unwrap_or("");
                if mid == "123456789" {
                    (
                        200,
                        json!({"code": 0, "data": {"card": {"name": "测试UP"}}}).to_string(),
                    )
                } else {
                    (500, "upstream error".to_string())
                }
            }
            _ => (404, json!({"code": -404, "message": "not found"}).to_string()),
        });

        let dirs = TestDirs::new("priority-ups");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();
        core.set_credentials(
            "placeholder-preview-sess".to_string(),
            "placeholder-preview-jct".to_string(),
            "123456".to_string(),
        )
        .unwrap();

        let card_requests = |list: &[(String, String)]| {
            list.iter()
                .filter(|(path, _)| path == "/x/web-interface/card")
                .count()
        };

        // 空间链接添加：解析 mid、拉取昵称、脱敏原子写盘。
        let added: Value = serde_json::from_str(
            &core
                .add_priority_up_json("https://space.bilibili.com/123456789".to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(added["added"], Value::Bool(true));
        assert_eq!(added["message"], Value::String("已加入聚合列表".to_string()));
        let ups = added["priorityUps"].as_array().unwrap();
        assert_eq!(ups.len(), 3);
        assert_eq!(ups[2]["mid"], Value::from(123456789));
        assert_eq!(ups[2]["name"], Value::String("测试UP".to_string()));
        assert_eq!(ups[2]["tag"], Value::String("关注 UP".to_string()));
        assert_eq!(card_requests(&mock.requests()), 1);
        let library_path = dirs.data.join("library.json");
        let disk_text = fs::read_to_string(&library_path).unwrap();
        assert!(!disk_text.contains("placeholder-preview-sess"));
        assert!(!disk_text.contains("placeholder-preview-jct"));
        let disk: Value = serde_json::from_str(&disk_text).unwrap();
        assert_eq!(disk["settings"]["priorityUps"].as_array().unwrap().len(), 3);
        assert_eq!(
            disk["settings"]["priorityUps"][2]["name"],
            Value::String("测试UP".to_string())
        );

        // 重复添加：不再请求 card 接口，返回 added=false 与基线提示。
        let duplicate: Value = serde_json::from_str(
            &core
                .add_priority_up_json("uid:123456789".to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(duplicate["added"], Value::Bool(false));
        assert_eq!(
            duplicate["message"],
            Value::String("该 UP 已在聚合列表中".to_string())
        );
        assert_eq!(duplicate["priorityUps"].as_array().unwrap().len(), 3);
        assert_eq!(card_requests(&mock.requests()), 1);

        // 非法输入（非数字与不足 4 位）直接报错。
        assert!(core.add_priority_up_json("abc".to_string()).is_err());
        assert!(core.add_priority_up_json("123".to_string()).is_err());

        // 昵称拉取失败时回退为 `UP {mid}`，添加仍成功。
        let fallback: Value = serde_json::from_str(
            &core.add_priority_up_json("987654321".to_string()).unwrap(),
        )
        .unwrap();
        assert_eq!(fallback["added"], Value::Bool(true));
        let ups = fallback["priorityUps"].as_array().unwrap();
        assert_eq!(ups.len(), 4);
        assert_eq!(ups[3]["mid"], Value::from(987654321));
        assert_eq!(ups[3]["name"], Value::String("UP 987654321".to_string()));
        assert_eq!(card_requests(&mock.requests()), 2);

        // 删除已存在 mid 并落盘；删除不存在 mid 幂等成功。
        let deleted: Value = serde_json::from_str(
            &core.delete_priority_up_json(123456789).unwrap(),
        )
        .unwrap();
        assert!(deleted.get("added").is_none());
        assert_eq!(deleted["priorityUps"].as_array().unwrap().len(), 3);
        let disk: Value =
            serde_json::from_str(&fs::read_to_string(&library_path).unwrap()).unwrap();
        assert_eq!(disk["settings"]["priorityUps"].as_array().unwrap().len(), 3);
        assert!(ups[3]["mid"] == 987654321);

        let unchanged: Value = serde_json::from_str(
            &core.delete_priority_up_json(111).unwrap(),
        )
        .unwrap();
        assert_eq!(unchanged["priorityUps"].as_array().unwrap().len(), 3);
        let disk_text = fs::read_to_string(&library_path).unwrap();
        assert!(!disk_text.contains("placeholder-preview-sess"));
        assert!(!disk_text.contains("placeholder-preview-jct"));
    }

    #[test]
    fn ffi_import_preserves_multipart_order_album_and_allows_album_patch() {
        let dirs = TestDirs::new("ffi-multipart-album");
        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        let items_json = json!([
            {
                "source": "bilibili",
                "bvid": "BV1audiobook1",
                "cid": 201,
                "page": 1,
                "title": "第一章",
                "artist": "朗读者",
                "album": "三体有声书",
                "duration": 1200,
                "sourceUrl": "https://www.bilibili.com/video/BV1audiobook1?p=1"
            },
            {
                "source": "bilibili",
                "bvid": "BV1audiobook1",
                "cid": 202,
                "page": 2,
                "title": "第二章",
                "artist": "朗读者",
                "album": "三体有声书",
                "duration": 1350,
                "sourceUrl": "https://www.bilibili.com/video/BV1audiobook1?p=2"
            }
        ])
        .to_string();

        let added: Vec<Value> = serde_json::from_str(
            &core.import_tracks_json(items_json, None, None).unwrap(),
        )
        .unwrap();
        assert_eq!(added.len(), 2);
        assert_eq!(added[0]["album"], Value::String("三体有声书".to_string()));
        assert_eq!(added[1]["album"], Value::String("三体有声书".to_string()));

        let snapshot: Value = serde_json::from_str(&core.load_library_json().unwrap()).unwrap();
        let tracks = snapshot["tracks"].as_array().unwrap();
        assert_eq!(tracks.len(), 2);
        assert_eq!(tracks[0]["title"], Value::String("第一章".to_string()));
        assert_eq!(tracks[1]["title"], Value::String("第二章".to_string()));

        let first_id = tracks[0]["id"].as_str().unwrap().to_string();
        let patched: Value = serde_json::from_str(
            &core
                .patch_track_json(first_id, json!({ "album": "三体（修订合集）" }).to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            patched["album"],
            Value::String("三体（修订合集）".to_string())
        );
    }

    #[test]
    fn ffi_refresh_auth_status_and_favorite_items_v2_and_cookie_normalization_offline() {
        use std::sync::atomic::AtomicU8;
        // nav_mode: 0 = valid, 1 = expired (-101), 2 = transient 502
        let nav_mode = Arc::new(AtomicU8::new(0));
        let nav_mode_mock = Arc::clone(&nav_mode);
        let mock = MiniMockServer::start(move |req| match req.path.as_str() {
            "/x/web-interface/nav" => match nav_mode_mock.load(Ordering::SeqCst) {
                0 => (
                    200,
                    json!({
                        "code": 0,
                        "data": {
                            "isLogin": true,
                            "mid": 556677,
                            "uname": "FFI测试用户",
                            "face": "https://i0.hdslb.com/ffi.jpg",
                            "vipStatus": 1,
                            "vip_label": {"text": "大会员"},
                            "level_info": {"current_level": 5}
                        }
                    })
                    .to_string(),
                ),
                1 => (
                    200,
                    json!({"code": -101, "message": "账号未登录", "data": {"isLogin": false}})
                        .to_string(),
                ),
                _ => (502, "bad gateway".to_string()),
            },
            "/x/v3/fav/resource/list" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "has_more": true,
                        "medias": [
                            {"attr": 0, "bvid": "BV1favV200001", "title": "收藏曲1", "cover": "http://i0.hdslb.com/1.jpg", "upper": {"name": "UP1"}, "duration": 210},
                            {"attr": 9, "bvid": "BV1favV200002", "title": "已失效视频"}
                        ]
                    }
                })
                .to_string(),
            ),
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("batch1-ffi-auth-fav");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // 1. 远程校验 Cookie 登录返回规范化解析字段（sessdata/biliJct/dedeUserId）且不落盘明文凭据。
        let remote_login: Value = serde_json::from_str(
            &core
                .login_with_cookie_json(
                    "Cookie: SESSDATA=placeholder-a%2Cb; bili_jct=placeholder-jct-a; DedeUserID=556677; buvid3=ignored"
                        .to_string(),
                    true,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(remote_login["hasCookie"], Value::Bool(true));
        assert_eq!(
            remote_login["sessdata"],
            Value::String("placeholder-a%2Cb".to_string())
        );
        assert_eq!(
            remote_login["biliJct"],
            Value::String("placeholder-jct-a".to_string())
        );
        assert_eq!(
            remote_login["dedeUserId"],
            Value::String("556677".to_string())
        );
        assert_eq!(
            remote_login["user"]["uname"],
            Value::String("FFI测试用户".to_string())
        );
        let disk_text = fs::read_to_string(dirs.data.join("library.json")).unwrap();
        assert!(!disk_text.contains("placeholder-a%2Cb"));
        assert!(!disk_text.contains("placeholder-jct-a"));

        // 2. get_favorite_items_v2_json 返回 { items, hasMore }，保留失效过滤后的真实 hasMore=true。
        let fav_v2: Value = serde_json::from_str(
            &core
                .get_favorite_items_v2_json("10086".to_string(), 1)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(fav_v2["hasMore"], Value::Bool(true));
        let fav_items = fav_v2["items"].as_array().unwrap();
        assert_eq!(fav_items.len(), 1);
        assert_eq!(fav_items[0]["bvid"], Value::String("BV1favV200001".to_string()));

        // 3. refresh_auth_status_json(true) 遇瞬态 502 保留缓存 user。
        nav_mode.store(2, Ordering::SeqCst);
        let transient: Value =
            serde_json::from_str(&core.refresh_auth_status_json(true).unwrap()).unwrap();
        assert_eq!(transient["loggedIn"], Value::Bool(true));
        assert_eq!(
            transient["user"]["uname"],
            Value::String("FFI测试用户".to_string())
        );

        // 4. refresh_auth_status_json(true) 遇过期 -101 清空失效 sessdata/bili_jct 与持久化 settings.user 且仅发 1 次 /nav（BW-014）。
        let nav_before = mock
            .requests()
            .iter()
            .filter(|(p, _)| p == "/x/web-interface/nav")
            .count();
        nav_mode.store(1, Ordering::SeqCst);
        let expired: Value =
            serde_json::from_str(&core.refresh_auth_status_json(true).unwrap()).unwrap();
        let nav_after = mock
            .requests()
            .iter()
            .filter(|(p, _)| p == "/x/web-interface/nav")
            .count();
        assert_eq!(nav_after - nav_before, 1);
        assert_eq!(expired["loggedIn"], Value::Bool(false));
        assert_eq!(expired["hasCookie"], Value::Bool(false));
        assert_eq!(expired["user"], Value::Null);
        let disk_after_expire: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert!(disk_after_expire["settings"]["user"].is_null());

        // 5. 切号离线保存裸 SESSDATA：清除旧 bili_jct / dedeUserId 与旧 user。
        nav_mode.store(0, Ordering::SeqCst);
        let _ = core
            .login_with_cookie_json(
                "SESSDATA=placeholder-relogin; bili_jct=placeholder-jct-relogin; DedeUserID=556677"
                    .to_string(),
                true,
            )
            .unwrap();
        let offline_switch: Value = serde_json::from_str(
            &core
                .login_with_cookie_json("placeholder-offline-only".to_string(), false)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(offline_switch["hasCookie"], Value::Bool(true));
        assert_eq!(
            offline_switch["sessdata"],
            Value::String("placeholder-offline-only".to_string())
        );
        assert_eq!(offline_switch["biliJct"], Value::String(String::new()));
        assert_eq!(offline_switch["dedeUserId"], Value::String(String::new()));
        assert!(offline_switch["user"].is_null());
        let disk_after_offline: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert!(disk_after_offline["settings"]["user"].is_null());
        assert_eq!(
            disk_after_offline["settings"]["dedeUserId"],
            Value::String(String::new())
        );
    }

    #[test]
    fn get_favorite_folders_v2_json_supports_subscribed_and_graceful_degradation() {
        use std::sync::atomic::AtomicBool;
        let fail_created = Arc::new(AtomicBool::new(false));
        let fail_created_mock = Arc::clone(&fail_created);
        let mock = MiniMockServer::start(move |req| match req.path.as_str() {
            "/x/v3/fav/folder/created/list-all" => {
                if fail_created_mock.load(Ordering::SeqCst) {
                    (
                        200,
                        json!({"code": -400, "message": "自建夹暂不可用"}).to_string(),
                    )
                } else {
                    (
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "list": [
                                    {"id": 1001, "title": "我的默认收藏夹", "media_count": 12}
                                ]
                            }
                        })
                        .to_string(),
                    )
                }
            }
            "/x/v3/fav/folder/collected/list" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "has_more": false,
                        "list": [
                            {
                                "id": 1001,
                                "type": 21,
                                "attr": 0,
                                "title": "追更钢琴合集",
                                "media_count": 24,
                                "state": 0,
                                "cover": "http://i0.hdslb.com/season.jpg",
                                "upper": {"name": "钢琴UP", "mid": 88001}
                            },
                            {
                                "id": 2002,
                                "type": 11,
                                "attr": 22,
                                "title": "订阅他人收藏夹",
                                "media_count": 8,
                                "state": 0,
                                "upper": {"name": "歌单君", "mid": 88002}
                            },
                            {
                                "id": 3003,
                                "type": 21,
                                "attr": 0,
                                "title": "该合集已失效",
                                "media_count": 0,
                                "state": 1,
                                "upper": {"name": "失效UP", "mid": 88003}
                            }
                        ]
                    }
                })
                .to_string(),
            ),
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("s1-fav-folders-v2");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();
        core.set_credentials(
            "placeholder-sess-fav-v2".to_string(),
            "placeholder-jct-fav-v2".to_string(),
            "776655".to_string(),
        )
        .unwrap();

        // 1. include_collected = false: only created folders requested, collectedFolders is empty.
        let created_only: Value =
            serde_json::from_str(&core.get_favorite_folders_v2_json(false).unwrap()).unwrap();
        assert_eq!(created_only["folders"].as_array().unwrap().len(), 1);
        assert_eq!(
            created_only["collectedFolders"].as_array().unwrap().len(),
            0
        );
        assert!(
            !mock
                .requests()
                .iter()
                .any(|(p, _)| p == "/x/v3/fav/folder/collected/list"),
            "include_collected=false must not request collected list"
        );

        // 2. include_collected = true: both created and collected folders returned.
        let both: Value =
            serde_json::from_str(&core.get_favorite_folders_v2_json(true).unwrap()).unwrap();
        assert_eq!(both["folders"].as_array().unwrap().len(), 1);
        let collected = both["collectedFolders"].as_array().unwrap();
        assert_eq!(collected.len(), 3);
        assert_eq!(collected[0]["kind"], Value::String("season".to_string()));
        assert_eq!(collected[0]["upperMid"], Value::from(88001));
        assert_eq!(
            collected[1]["kind"],
            Value::String("collected_folder".to_string())
        );
        assert_eq!(collected[2]["invalid"], Value::Bool(true));

        // 3. Graceful degradation: created fails, collected succeeds -> returns collectedFolders.
        fail_created.store(true, Ordering::SeqCst);
        let degraded: Value =
            serde_json::from_str(&core.get_favorite_folders_v2_json(true).unwrap()).unwrap();
        assert_eq!(degraded["folders"].as_array().unwrap().len(), 0);
        assert_eq!(degraded["collectedFolders"].as_array().unwrap().len(), 3);
    }

    #[test]
    fn get_collection_items_v2_json_supports_single_page_season_and_fetch_all() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/v3/fav/resource/list" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "has_more": true,
                        "info": {"title": "自建收藏夹", "upper": {"name": "本人"}},
                        "medias": [
                            {"attr": 0, "bvid": "BV1CREATED001", "title": "收藏曲一", "cover": "http://i0.hdslb.com/c1.jpg", "upper": {"name": "UP_A"}, "duration": 180, "ugc": {"first_cid": 41001}}
                        ]
                    }
                })
                .to_string(),
            ),
            "/x/space/fav/season/list" => {
                let pn = req.query_param("pn").unwrap_or("1");
                if pn == "1" {
                    (
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "has_more": true,
                                "info": {"title": "交响合集", "media_count": 2, "upper": {"name": "交响UP"}},
                                "medias": [
                                    {"attr": 0, "bvid": "BV1SEASON001", "title": "第一乐章", "cover": "http://i0.hdslb.com/s1.jpg", "upper": {"name": "交响UP"}, "duration": 300, "ugc": {"first_cid": 51001}}
                                ]
                            }
                        })
                        .to_string(),
                    )
                } else {
                    (
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "has_more": false,
                                "info": {"title": "交响合集", "media_count": 2, "upper": {"name": "交响UP"}},
                                "medias": [
                                    {"attr": 0, "bvid": "BV1SEASON002", "title": "第二乐章", "cover": "http://i0.hdslb.com/s2.jpg", "upper": {"name": "交响UP"}, "duration": 320, "ugc": {"first_cid": 51002}}
                                ]
                            }
                        })
                        .to_string(),
                    )
                }
            }
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("s1-collection-items-v2");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // 1. Single page created folder
        let fav_page: Value = serde_json::from_str(
            &core
                .get_collection_items_v2_json(
                    "9001".to_string(),
                    "created".to_string(),
                    None,
                    1,
                    false,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(fav_page["hasMore"], Value::Bool(true));
        assert_eq!(fav_page["items"].as_array().unwrap().len(), 1);
        assert_eq!(
            fav_page["items"][0]["bvid"],
            Value::String("BV1CREATED001".to_string())
        );
        assert_eq!(fav_page["items"][0]["cid"], Value::from(41001));

        // 2. Single page season
        let season_page: Value = serde_json::from_str(
            &core
                .get_collection_items_v2_json(
                    "8888".to_string(),
                    "season".to_string(),
                    Some(66001),
                    1,
                    false,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(season_page["hasMore"], Value::Bool(true));
        assert_eq!(season_page["items"].as_array().unwrap().len(), 1);
        assert_eq!(
            season_page["items"][0]["bvid"],
            Value::String("BV1SEASON001".to_string())
        );

        // 3. fetch_all = true across both pages of season
        let season_all: Value = serde_json::from_str(
            &core
                .get_collection_items_v2_json(
                    "8888".to_string(),
                    "season".to_string(),
                    Some(66001),
                    1,
                    true,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(season_all["hasMore"], Value::Bool(false));
        let all_items = season_all["items"].as_array().unwrap();
        assert_eq!(all_items.len(), 2);
        assert_eq!(all_items[0]["bvid"], Value::String("BV1SEASON001".to_string()));
        assert_eq!(all_items[1]["bvid"], Value::String("BV1SEASON002".to_string()));
    }

    #[test]
    fn resolve_bilibili_input_v2_json_covers_collection_batch_fallback_and_ugc_season() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/space/fav/season/list" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "info": {
                            "title": "空间合集精选",
                            "cover": "http://i0.hdslb.com/col_cover.jpg",
                            "media_count": 2,
                            "upper": {"name": "合集UP"}
                        },
                        "medias": [
                            {"attr": 0, "bvid": "BV1COLITEM001", "title": "合集首曲", "cover": "http://i0.hdslb.com/i1.jpg", "upper": {"name": "合集UP"}, "duration": 200, "ugc": {"first_cid": 61001}},
                            {"attr": 0, "bvid": "BV1COLITEM002", "title": "合集次曲", "cover": "http://i0.hdslb.com/i2.jpg", "upper": {"name": "合集UP"}, "duration": 210, "ugc": {"first_cid": 61002}}
                        ]
                    }
                })
                .to_string(),
            ),
            "/x/web-interface/view" => {
                let bvid = req.query_param("bvid").unwrap_or("");
                match bvid {
                    "BV1SINGLE001" => (
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "bvid": "BV1SINGLE001",
                                "title": "带合集单视频",
                                "pic": "http://i0.hdslb.com/single.jpg",
                                "duration": 420,
                                "owner": {"name": "单曲UP"},
                                "pages": [
                                    {"page": 1, "cid": 71001, "part": "第一P", "duration": 200},
                                    {"page": 2, "cid": 71002, "part": "第二P", "duration": 220}
                                ],
                                "ugc_season": {
                                    "id": 9901,
                                    "title": "所属UGC合集",
                                    "cover": "http://i0.hdslb.com/ugc.jpg",
                                    "sections": [{
                                        "episodes": [
                                            {"bvid": "BV1SINGLE001", "cid": 71001, "title": "合集EP1", "arc": {"pic": "http://i0.hdslb.com/e1.jpg", "duration": 200}},
                                            {"bvid": "BV1SINGLE002", "cid": 72001, "title": "合集EP2", "arc": {"pic": "http://i0.hdslb.com/e2.jpg", "duration": 230}}
                                        ]
                                    }]
                                }
                            }
                        })
                        .to_string(),
                    ),
                    "BV1BATCH0002" => (
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "bvid": "BV1BATCH0002",
                                "title": "批量第二首",
                                "pic": "http://i0.hdslb.com/b2.jpg",
                                "duration": 180,
                                "owner": {"name": "批量UP"},
                                "cid": 73001,
                                "pages": [
                                    {"page": 1, "cid": 73001, "part": "P1", "duration": 180}
                                ]
                            }
                        })
                        .to_string(),
                    ),
                    _ => (
                        200,
                        json!({"code": -404, "message": "稿件不存在"}).to_string(),
                    ),
                }
            }
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("s1-resolve-v2");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // 1. Collection link
        let col: Value = serde_json::from_str(
            &core
                .resolve_bilibili_input_v2_json(
                    "https://space.bilibili.com/12345/channel/collectiondetail?sid=8888"
                        .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            col["collectionId"],
            Value::String("bili_season_8888".to_string())
        );
        assert_eq!(
            col["collectionKind"],
            Value::String("season".to_string())
        );
        assert!(col["requestedPage"].is_null());
        assert_eq!(col["items"].as_array().unwrap().len(), 2);

        // 2. Batch input with 2 valid videos
        let batch: Value = serde_json::from_str(
            &core
                .resolve_bilibili_input_v2_json(
                    "https://www.bilibili.com/video/BV1SINGLE001\nhttps://www.bilibili.com/video/BV1BATCH0002"
                        .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            batch["collectionKind"],
            Value::String("batch".to_string())
        );
        assert!(batch["requestedPage"].is_null());
        assert_eq!(batch["items"].as_array().unwrap().len(), 3);

        // 3. Batch input where only 1 valid non-collection video resolves -> falls back to resolve_view,
        // preserving requestedPage and ugc_season!
        let fallback: Value = serde_json::from_str(
            &core
                .resolve_bilibili_input_v2_json(
                    "https://www.bilibili.com/video/BV1SINGLE001?p=2\nBV1INVALID99"
                        .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert!(
            fallback.get("collectionKind").is_none(),
            "single valid batch fallback must not return collectionKind=batch"
        );
        assert_eq!(fallback["requestedPage"], Value::from(2));
        assert_eq!(fallback["items"].as_array().unwrap().len(), 2);
        assert_eq!(fallback["season"]["seasonId"], Value::from(9901));
        assert_eq!(fallback["season"]["items"].as_array().unwrap().len(), 2);

        // 4. Direct single video with ?p=2 and ugc_season
        let single: Value = serde_json::from_str(
            &core
                .resolve_bilibili_input_v2_json(
                    "https://www.bilibili.com/video/BV1SINGLE001?p=2".to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(single["requestedPage"], Value::from(2));
        assert_eq!(single["isMultiPart"], Value::Bool(true));
        assert_eq!(
            single["season"]["collectionId"],
            Value::String("bili_season_9901".to_string())
        );
    }

    #[test]
    fn import_tracks_json_concurrently_fills_cid_preserves_collection_meta_and_d05_reattaches() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/view" => {
                let bvid = req.query_param("bvid").unwrap_or("");
                let idx = bvid
                    .chars()
                    .last()
                    .and_then(|c| c.to_digit(10))
                    .unwrap_or(1) as i64;
                let p1_cid = idx * 1000 + 1;
                let p2_cid = idx * 1000 + 2;
                let p3_cid = idx * 1000 + 3;
                (
                    200,
                    json!({
                        "code": 0,
                        "data": {
                            "bvid": bvid,
                            "title": format!("远端视频标题{idx}"),
                            "pic": format!("http://i0.hdslb.com/remote_{idx}.jpg"),
                            "duration": 200 + idx * 10,
                            "owner": {"name": format!("远端UP{idx}")},
                            "pages": [
                                {"page": 1, "cid": p1_cid, "part": format!("原视频P1_{idx}"), "duration": 200 + idx * 10},
                                {"page": 2, "cid": p2_cid, "part": format!("原视频P2_{idx}"), "duration": 180},
                                {"page": 3, "cid": p3_cid, "part": format!("原视频P3_{idx}"), "duration": 190}
                            ]
                        }
                    })
                    .to_string(),
                )
            }
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("s1-concurrent-import-d05");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // Pre-import BV1CONC00001 as a standalone track (no collectionId) to verify D-05 re-attachment.
        let standalone: Vec<Value> = serde_json::from_str(
            &core
                .import_tracks_json(
                    json!([{
                        "source": "bilibili",
                        "bvid": "BV1CONC00001",
                        "cid": 1001,
                        "page": 1,
                        "title": "先前单曲",
                        "artist": "老UP",
                        "duration": 210,
                        "sourceUrl": "https://www.bilibili.com/video/BV1CONC00001"
                    }])
                    .to_string(),
                    None,
                    None,
                )
                .unwrap(),
        )
        .unwrap();
        let existing_id = standalone[0]["id"].as_str().unwrap().to_string();

        // Concurrently import 5 cross-BV collection tracks (all with cid = 0 and page = 1..=5).
        // Item 3 leaves cover/duration/sourceUrl blank so we verify blank-only backfill.
        let batch_items = json!([
            {
                "source": "bilibili",
                "bvid": "BV1CONC00001",
                "cid": 0,
                "page": 1,
                "title": "合集曲目1",
                "artist": "合集UP1",
                "album": "追更合集Alpha",
                "cover": "https://i0.hdslb.com/caller_1.jpg",
                "duration": 210,
                "sourceUrl": "https://www.bilibili.com/video/BV1CONC00001",
                "collectionId": "bili_season_777",
                "collectionTitle": "追更合集Alpha"
            },
            {
                "source": "bilibili",
                "bvid": "BV1CONC00002",
                "cid": 0,
                "page": 2,
                "title": "合集曲目2",
                "artist": "合集UP2",
                "album": "追更合集Alpha",
                "cover": "https://i0.hdslb.com/caller_2.jpg",
                "duration": 220,
                "sourceUrl": "https://www.bilibili.com/video/BV1CONC00002",
                "collectionId": "bili_season_777",
                "collectionTitle": "追更合集Alpha"
            },
            {
                "source": "bilibili",
                "bvid": "BV1CONC00003",
                "cid": 0,
                "page": 3,
                "title": "合集曲目3",
                "artist": "合集UP3",
                "album": "追更合集Alpha",
                "cover": "",
                "duration": 0,
                "sourceUrl": "",
                "collectionId": "bili_season_777",
                "collectionTitle": "追更合集Alpha"
            },
            {
                "source": "bilibili",
                "bvid": "BV1CONC00004",
                "cid": 0,
                "page": 4,
                "title": "合集曲目4",
                "artist": "合集UP4",
                "album": "追更合集Alpha",
                "cover": "https://i0.hdslb.com/caller_4.jpg",
                "duration": 240,
                "sourceUrl": "https://www.bilibili.com/video/BV1CONC00004",
                "collectionId": "bili_season_777",
                "collectionTitle": "追更合集Alpha"
            },
            {
                "source": "bilibili",
                "bvid": "BV1CONC00005",
                "cid": 0,
                "page": 5,
                "title": "合集曲目5",
                "artist": "合集UP5",
                "album": "追更合集Alpha",
                "cover": "https://i0.hdslb.com/caller_5.jpg",
                "duration": 250,
                "sourceUrl": "https://www.bilibili.com/video/BV1CONC00005",
                "collectionId": "bili_season_777",
                "collectionTitle": "追更合集Alpha"
            }
        ])
        .to_string();

        let imported: Vec<Value> = serde_json::from_str(
            &core.import_tracks_json(batch_items, None, None).unwrap(),
        )
        .unwrap();
        assert_eq!(imported.len(), 5);

        // Input order, P1 CIDs (never P2/P3), collection metadata, and page index preserved.
        for (i, track) in imported.iter().enumerate() {
            let idx = (i + 1) as i64;
            assert_eq!(track["bvid"], Value::String(format!("BV1CONC0000{idx}")));
            assert_eq!(
                track["cid"],
                Value::from(idx * 1000 + 1),
                "cross-BV track must pick P1 cid, not video part {idx}"
            );
            assert_eq!(
                track["collectionId"],
                Value::String("bili_season_777".to_string())
            );
            assert_eq!(
                track["collectionTitle"],
                Value::String("追更合集Alpha".to_string())
            );
            assert_eq!(
                track["album"],
                Value::String("追更合集Alpha".to_string())
            );
        }

        // Non-empty caller metadata preserved; blank metadata on item #3 filled from view.
        assert_eq!(imported[1]["page"], Value::from(2));
        assert_eq!(imported[1]["title"], Value::String("合集曲目2".to_string()));
        assert_eq!(imported[2]["page"], Value::from(3));
        assert_eq!(
            imported[2]["cover"],
            Value::String("https://i0.hdslb.com/remote_3.jpg".to_string())
        );
        assert_eq!(imported[2]["duration"], Value::from(230));
        assert_eq!(
            imported[2]["sourceUrl"],
            Value::String("https://www.bilibili.com/video/BV1CONC00003?p=1".to_string())
        );
        assert_eq!(imported[4]["page"], Value::from(5));

        // D-05: previously standalone track deduplicated and re-attached to collection.
        assert_eq!(imported[0]["id"], Value::String(existing_id.clone()));
        let snapshot: Value = serde_json::from_str(&core.load_library_json().unwrap()).unwrap();
        let tracks = snapshot["tracks"].as_array().unwrap();
        assert_eq!(tracks.len(), 5);
        let reattached = tracks
            .iter()
            .find(|t| t["id"] == Value::String(existing_id.clone()))
            .unwrap();
        assert_eq!(
            reattached["collectionId"],
            Value::String("bili_season_777".to_string())
        );
        assert_eq!(
            reattached["collectionTitle"],
            Value::String("追更合集Alpha".to_string())
        );
    }

    #[test]
    fn resolve_audio_stream_fresh_json_cross_bv_zero_cid_hits_part_one() {
        let mock = MiniMockServer::start(|req| match req.path.as_str() {
            "/x/web-interface/nav" => (200, mock_nav_json()),
            "/x/web-interface/view" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "bvid": "BV1CROSSBV01",
                        "title": "跨BV合集单曲",
                        "pic": "https://i0.hdslb.com/bfs/archive/cross.jpg",
                        "duration": 500,
                        "owner": {"name": "合集UP"},
                        "pages": [
                            {"page": 1, "cid": 111001, "part": "正片P1", "duration": 240},
                            {"page": 5, "cid": 555005, "part": "无关P5", "duration": 260}
                        ]
                    }
                })
                .to_string(),
            ),
            "/x/player/wbi/playurl" => {
                let cid = req.query_param("cid").unwrap_or("0");
                (
                    200,
                    json!({
                        "code": 0,
                        "data": {
                            "quality": 80,
                            "accept_quality": [80],
                            "accept_description": ["1080P 高清"],
                            "dash": {
                                "audio": [{
                                    "id": 30280,
                                    "bandwidth": 192000,
                                    "baseUrl": format!("https://cdn.invalid/cross_{cid}.m4a")
                                }]
                            }
                        }
                    })
                    .to_string(),
                )
            }
            _ => (404, json!({"code": -404}).to_string()),
        });

        let dirs = TestDirs::new("s1-cross-bv-cid-zero");
        let seeded_doc = json!({
            "version": 1,
            "tracks": [{
                "id": "tr_cross_bv_05",
                "source": "bilibili",
                "bvid": "BV1CROSSBV01",
                "cid": 0,
                "page": 5,
                "title": "合集第5首",
                "artist": "合集UP",
                "album": "跨BV合集",
                "cover": "https://i0.hdslb.com/bfs/archive/cross.jpg",
                "duration": 240,
                "sourceUrl": "https://www.bilibili.com/video/BV1CROSSBV01",
                "collectionId": "bili_season_999",
                "collectionTitle": "跨BV合集",
                "favorite": false,
                "trimStart": 0.0,
                "trimEnd": 0.0,
                "playCount": 0,
                "addedAt": 1700000000
            }],
            "playlists": [],
            "settings": {}
        });
        fs::write(
            dirs.data.join("library.json"),
            serde_json::to_string_pretty(&seeded_doc).unwrap(),
        )
        .unwrap();

        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        let stream: Value = serde_json::from_str(
            &core
                .resolve_audio_stream_fresh_json("tr_cross_bv_05".to_string(), false)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            stream["url"],
            Value::String("https://cdn.invalid/cross_111001.m4a".to_string()),
            "cross-BV track with cid=0 and page=5 must resolve P1 (111001), not P5 (555005)"
        );

        let disk: Value =
            serde_json::from_str(&fs::read_to_string(dirs.data.join("library.json")).unwrap())
                .unwrap();
        assert_eq!(disk["tracks"][0]["cid"], Value::from(111001));
    }

    #[test]
    fn bw002_bw017_corrupt_library_degraded_state_unlock_and_structured_ffi_errors() {
        let dirs = TestDirs::new("bw002-corrupt");
        fs::write(dirs.data.join("library.json"), "{corrupt-json").unwrap();

        let core = BiliWaveFfiCore::new(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
        )
        .unwrap();

        // 1. load_library_json exposes degradedFromCorrupt & corruptBackupPath
        let snap: Value = serde_json::from_str(&core.load_library_json().unwrap()).unwrap();
        assert_eq!(snap["degradedFromCorrupt"], Value::Bool(true));
        let backup_path = snap["corruptBackupPath"]
            .as_str()
            .expect("must expose corruptBackupPath");
        assert!(Path::new(backup_path).is_file());

        // 2. Write mutators reject with structured FfiError::CorruptLibrary
        let err = core.create_playlist_json("被拦歌单".to_string(), "[]".to_string()).unwrap_err();
        assert!(matches!(err, FfiError::CorruptLibrary { .. }), "got {err:?}");

        // 3. acknowledge_corrupt_reset_json unlocks writes and preserves .corrupt.* backup
        let unlocked: Value =
            serde_json::from_str(&core.acknowledge_corrupt_reset_json().unwrap()).unwrap();
        assert_eq!(unlocked["degradedFromCorrupt"], Value::Bool(false));
        assert!(Path::new(backup_path).is_file());

        // 4. Subsequent mutations succeed & structured NotFound / InvalidArgument work cleanly
        assert!(core.create_playlist_json("恢复后歌单".to_string(), "[]".to_string()).is_ok());
        assert!(matches!(
            core.delete_track("tr_missing".to_string()),
            Err(FfiError::NotFound { .. })
        ));
        assert!(matches!(
            core.create_playlist_json("   ".to_string(), "[]".to_string()),
            Err(FfiError::InvalidArgument { .. })
        ));
        assert!(matches!(
            FfiError::from(CoreError::unauthorized("请登录")),
            FfiError::Unauthorized { .. }
        ));
        assert!(matches!(
            FfiError::from(CoreError::upstream("风控 (code=-352)")),
            FfiError::RateLimited { .. }
        ));
        assert!(matches!(
            FfiError::from(CoreError::upstream("请求失败 [network timeout]")),
            FfiError::Network { .. }
        ));
    }

    #[test]
    fn bw016_bw018_bw019_bw056_stream_enrichment_preview_prefs_lyrics_is_custom_and_v2_apis() {
        let future_deadline = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_secs() as i64
            + 5400;
        let mock = MiniMockServer::start(move |req| match req.path.as_str() {
            "/x/frontend/finger/spi" => (
                200,
                json!({
                    "code": 0,
                    "data": {"b_3": "SPI_BUVID3_TEST", "b_4": "SPI_BUVID4_TEST"}
                })
                .to_string(),
            ),
            "/x/web-interface/nav" => (
                200,
                json!({
                    "code": 0,
                    "data": {
                        "isLogin": true,
                        "wbi_img": {
                            "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                            "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
                        }
                    }
                })
                .to_string(),
            ),
            "/x/player/wbi/playurl" => {
                let bvid = req.query_param("bvid").unwrap_or("");
                let is_preview = if bvid == "BV1PREVST0001" { 1 } else { 0 };
                (
                    200,
                    json!({
                        "code": 0,
                        "data": {
                            "is_preview": is_preview,
                            "timelength": 180000,
                            "quality": 64,
                            "accept_quality": [80, 64, 32],
                            "dash": {
                                "audio": [
                                    {"id": 30280, "bandwidth": 192000, "codecs": "mp4a.40.2", "baseUrl": format!("https://cdn.invalid/192.m4s?deadline={future_deadline}")},
                                    {"id": 30232, "bandwidth": 132000, "codecs": "mp4a.40.2", "baseUrl": format!("https://cdn.invalid/132.m4s?deadline={future_deadline}")},
                                    {"id": 30216, "bandwidth": 64000, "codecs": "mp4a.40.2", "baseUrl": format!("https://cdn.invalid/64.m4s?deadline={future_deadline}")}
                                ],
                                "flac": {"audio": {"id": 30251, "bandwidth": 900000, "codecs": "fLaC", "baseUrl": format!("https://cdn.invalid/flac.m4s?deadline={future_deadline}")}}
                            }
                        }
                    })
                    .to_string(),
                )
            }
            _ => (404, "not found".to_string()),
        });

        let dirs = TestDirs::new("bw056-rich");
        let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
        let core = BiliWaveFfiCore::new_with_endpoints(
            dirs.data.to_string_lossy().to_string(),
            dirs.cache.to_string_lossy().to_string(),
            endpoints,
        )
        .unwrap();

        // BW-018: 设置 preferredQn = 64 与 enableHiRes = false 后，试听也尊重用户偏好（选 132k 而非 FLAC）且返回真实 deadline=。
        core.patch_settings_json(json!({"preferredQn": 64, "enableHiRes": false}).to_string())
            .unwrap();
        let preview_stream: Value = serde_json::from_str(
            &core
                .resolve_preview_audio_stream_json("BV1PREVST0001".to_string(), 1001, false)
                .unwrap(),
        )
        .unwrap();
        assert_eq!(preview_stream["bitrate"], 132);
        assert_eq!(preview_stream["codecs"], "mp4a.40.2");
        assert_eq!(preview_stream["isPreview"], true);
        assert_eq!(preview_stream["expiresAtEpochSec"], future_deadline);
        assert_eq!(preview_stream["hasFlac"], true);
        assert_eq!(preview_stream["activeQn"], 64);
        assert_eq!(preview_stream["qualities"].as_array().unwrap().len(), 3);
        let cookie_hdr = preview_stream["headers"]["Cookie"].as_str().unwrap_or("");
        assert!(cookie_hdr.contains("buvid3=SPI_BUVID3_TEST"), "SPI buvid3 must propagate: {cookie_hdr}");
        assert!(cookie_hdr.contains("buvid4=SPI_BUVID4_TEST"), "SPI buvid4 must propagate: {cookie_hdr}");

        // BW-056: import_tracks_v2_json returns playlist when imported into new or existing playlist
        let imp: Value = serde_json::from_str(
            &core
                .import_tracks_v2_json(
                    json!([
                        {"bvid": "BV1CLEAN00001", "cid": 701, "title": "【Hi-Res】《稻香》- 周杰伦", "artist": "UP"},
                        {"bvid": "BV1CLEAN00002", "cid": 702, "title": "【无损】《夜曲》- 周杰伦", "artist": "UP"}
                    ])
                    .to_string(),
                    None,
                    Some("新建导入歌单".to_string()),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(imp["added"].as_array().unwrap().len(), 2);
        assert_eq!(imp["playlist"]["name"], "新建导入歌单");
        let first_id = imp["added"][0]["id"].as_str().unwrap().to_string();
        let second_id = imp["added"][1]["id"].as_str().unwrap().to_string();

        // BW-056: clean_track_names_by_ids_json cleans only the requested subset
        let cleaned: Value = serde_json::from_str(
            &core
                .clean_track_names_by_ids_json(json!([first_id]).to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(cleaned["cleaned"], 1);
        let snap: Value = serde_json::from_str(&core.load_library_json().unwrap()).unwrap();
        let tracks = snap["tracks"].as_array().unwrap();
        let t1 = tracks.iter().find(|t| t["id"] == first_id).unwrap();
        let t2 = tracks.iter().find(|t| t["id"] == second_id).unwrap();
        assert_eq!(t1["title"], "稻香");
        assert_eq!(t2["title"], "【无损】《夜曲》- 周杰伦");

        // BW-016: save_lyrics_json and get_lyrics_json expose isCustom: true
        let saved_lrc: Value = serde_json::from_str(
            &core
                .save_lyrics_json(
                    first_id.clone(),
                    "[00:01.00]还记得你说家是唯一的城堡\n[00:04.00]随着稻香河流继续奔跑".to_string(),
                    0.5,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(saved_lrc["isCustom"], true);
        let fetched_lrc: Value =
            serde_json::from_str(&core.get_lyrics_json(first_id, false).unwrap()).unwrap();
        assert_eq!(fetched_lrc["isCustom"], true);

        // BW-019: import_sanitized_library_v2_json supports merge mode & respects empty priorityUps: []
        let merge_payload = json!({
            "version": 1,
            "tracks": [{"id": "tr_merge_extra", "source": "bilibili", "bvid": "BV1MRG0000001", "cid": 808, "title": "合并新歌", "artist": "歌手"}],
            "playlists": [],
            "settings": {"priorityUps": []}
        })
        .to_string();
        let merged: Value = serde_json::from_str(
            &core
                .import_sanitized_library_v2_json(merge_payload, "merge".to_string())
                .unwrap(),
        )
        .unwrap();
        assert_eq!(merged["report"]["mode"], "merge");
        assert_eq!(merged["report"]["importedTracks"], 1);
        assert_eq!(merged["tracks"].as_array().unwrap().len(), 3);
    }
}
