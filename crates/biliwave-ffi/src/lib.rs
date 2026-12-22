//! UniFFI bridge exposing `biliwave-core` to Android (Kotlin + Jetpack Compose + Media3).
//!
//! Credentials (`SESSDATA`, `bili_jct`, `DedeUserID`) are kept in-memory only inside
//! `BiliWaveFfiCore` (injected from Android Keystore) and are NEVER persisted in plaintext
//! to `library.json` or exported backups.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{SystemTime, UNIX_EPOCH};

use biliwave_core::{
    build_request_headers, clear_login_settings, default_priority_ups,
    extract_bili_cookie_fields, parse_library_json, BiliClient, CacheManager, CoreError,
    LibraryStore, LyricsService, Settings, TrackImportItem,
};
use serde_json::{json, Map, Value};
use tokio::runtime::Runtime;

uniffi::setup_scaffolding!();

/// Error type exported over UniFFI to Kotlin.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiError {
    #[error("{detail}")]
    Core { detail: String },
}

impl From<CoreError> for FfiError {
    fn from(err: CoreError) -> Self {
        Self::Core {
            detail: err.to_string(),
        }
    }
}

impl From<serde_json::Error> for FfiError {
    fn from(err: serde_json::Error) -> Self {
        Self::Core {
            detail: format!("JSON 序列化/解析失败：{err}"),
        }
    }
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
        if !self.sessdata.trim().is_empty() {
            effective.sessdata = self.sessdata.clone();
        }
        if !self.bili_jct.trim().is_empty() {
            effective.bili_jct = self.bili_jct.clone();
        }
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
    library_file: PathBuf,
}

#[uniffi::export]
impl BiliWaveFfiCore {
    /// Creates a new core instance rooted at Android's private `data_dir` and `cache_dir`.
    #[uniffi::constructor]
    pub fn new(data_dir: String, cache_dir: String) -> Result<Arc<Self>, FfiError> {
        let data_path = PathBuf::from(data_dir.trim());
        let cache_path = PathBuf::from(cache_dir.trim());
        if data_path.as_os_str().is_empty() || cache_path.as_os_str().is_empty() {
            return Err(FfiError::Core {
                detail: "data_dir 与 cache_dir 不能为空".to_string(),
            });
        }

        for dir in [
            data_path.clone(),
            data_path.join("local_audio"),
            cache_path.clone(),
            cache_path.join("audio"),
            cache_path.join("covers"),
            cache_path.join("lyrics"),
        ] {
            fs::create_dir_all(&dir).map_err(|err| FfiError::Core {
                detail: format!("创建目录失败 ({}): {err}", dir.display()),
            })?;
        }

        let library_file = data_path.join("library.json");
        let mut store = LibraryStore::load_or_init(library_file.clone())?;
        // Ensure on-disk library.json never retains plaintext cookies on Android.
        let mut had_plaintext_cookie = false;
        if !store.settings().sessdata.is_empty() || !store.settings().bili_jct.is_empty() {
            had_plaintext_cookie = true;
            store.document_mut().settings.sessdata.clear();
            store.document_mut().settings.bili_jct.clear();
        }
        if had_plaintext_cookie {
            store.save()?;
        }

        let cache = CacheManager::from_cache_dir(&cache_path);
        let bili = BiliClient::new()?;
        let lyrics = LyricsService::new(cache.lyric_dir())?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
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
            library_file,
        }))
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
            let mut creds = self.lock_creds()?;
            creds.sessdata = sessdata.trim().to_string();
            creds.bili_jct = bili_jct.trim().to_string();
            creds.dede_user_id = dede_user_id.trim().to_string();
        }
        self.bili.clear_stream_url_cache();
        let store = self.lock_store()?;
        let settings = self.effective_settings_locked(&store)?;
        to_json_string(&settings.view())
    }

    /// Loads enriched tracks, playlists, redacted settings view, and cache stats as JSON.
    pub fn load_library_json(&self) -> Result<String, FfiError> {
        let store = self.lock_store()?;
        self.snapshot_json_locked(&store)
    }

    /// Resolves a Bilibili URL, `b23.tv` short link, or BV/av identifier into candidates JSON.
    pub fn resolve_bilibili_url_json(&self, input: String) -> Result<String, FfiError> {
        let settings = self.effective_settings()?;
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

    /// Imports tracks (JSON array of `TrackImportItem`), optionally attaching to a playlist.
    pub fn import_tracks_json(
        &self,
        items_json: String,
        playlist_id: Option<String>,
        new_playlist_name: Option<String>,
    ) -> Result<String, FfiError> {
        let raw_items: Vec<Value> = serde_json::from_str(&items_json)?;
        let mut import_items = Vec::with_capacity(raw_items.len());
        let mut local_paths: Vec<Option<String>> = Vec::with_capacity(raw_items.len());
        for raw in &raw_items {
            let item = TrackImportItem::from_value(raw)?;
            let local_path = raw
                .get("localPath")
                .or_else(|| raw.get("local_path"))
                .and_then(Value::as_str)
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty());
            import_items.push(item);
            local_paths.push(local_path);
        }

        let mut store = self.lock_store()?;
        let mut result = store.import_tracks(
            &import_items,
            playlist_id.as_deref(),
            new_playlist_name.as_deref(),
        )?;

        // Apply optional local_path for local audio tracks.
        let mut touched_local = false;
        for (added, local_path) in result.added.iter_mut().zip(local_paths.into_iter()) {
            if let Some(path) = local_path {
                added.local_path = Some(path.clone());
                if let Some(stored) = store
                    .document_mut()
                    .tracks
                    .iter_mut()
                    .find(|t| t.id == added.id)
                {
                    stored.local_path = Some(path);
                    touched_local = true;
                }
            }
        }
        if touched_local {
            self.save_sanitized_locked(&mut store)?;
        }

        let enriched: Vec<_> = result
            .added
            .iter()
            .map(|track| store.enrich_track(track, &self.cache))
            .collect();
        to_json_string(&enriched)
    }

    /// Patches a track's editable fields (`title`, `artist`, `favorite`, `trimStart`, `trimEnd`, `lyricOffset`, `playCount`, `incrementPlayCount`).
    pub fn patch_track_json(&self, track_id: String, patch_json: String) -> Result<String, FfiError> {
        let mut patch_val: Value = serde_json::from_str(&patch_json)?;
        let mut store = self.lock_store()?;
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

    /// Deletes a track, removes it from all playlists, cleans cache files, and returns updated cache stats JSON.
    pub fn delete_track(&self, track_id: String) -> Result<String, FfiError> {
        let mut store = self.lock_store()?;
        let stats = store.delete_track(&track_id, &self.cache)?;
        let _ = self.lyrics.delete_track_lyrics(&track_id);
        to_json_string(&stats)
    }

    /// Runs `smart_clean_meta` across all library tracks and returns the number of cleaned tracks.
    pub fn clean_track_names(&self) -> Result<u32, FfiError> {
        let mut store = self.lock_store()?;
        let count = store.try_clean_all_track_names()?;
        Ok(count as u32)
    }

    /// Splits a Bilibili compilation track into chapter tracks + playlist.
    pub fn split_chapters_json(&self, track_id: String) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store()?;
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store)?;
            (track, settings)
        };
        let timeline = self
            .runtime
            .block_on(self.bili.fetch_chapters_for_track(&track, &settings))?;
        let mut store = self.lock_store()?;
        let split = store.split_track_into_chapters(&track_id, &timeline)?;
        to_json_string(&split)
    }

    /// Creates a playlist with optional initial `track_ids_json` (JSON array of strings).
    pub fn create_playlist_json(
        &self,
        name: String,
        track_ids_json: String,
    ) -> Result<String, FfiError> {
        let track_ids: Vec<String> = if track_ids_json.trim().is_empty() {
            Vec::new()
        } else {
            serde_json::from_str(&track_ids_json)?
        };
        let mut store = self.lock_store()?;
        let mut created = store.create_playlist(&name)?;
        if !track_ids.is_empty() {
            for tid in track_ids {
                created = store.patch_playlist(&created.id, json!({ "addTrackId": tid }))?;
            }
        }
        to_json_string(&created)
    }

    /// Updates a playlist's name and/or replaces its ordered track ID list.
    pub fn update_playlist_json(
        &self,
        playlist_id: String,
        name: Option<String>,
        track_ids_json: Option<String>,
    ) -> Result<String, FfiError> {
        let mut store = self.lock_store()?;
        if let Some(new_name) = name {
            store.patch_playlist(&playlist_id, json!({ "name": new_name }))?;
        }
        if let Some(ids_raw) = track_ids_json {
            let new_ids: Vec<String> = serde_json::from_str(&ids_raw)?;
            let idx = store
                .document()
                .playlists
                .iter()
                .position(|p| p.id == playlist_id)
                .ok_or_else(|| CoreError::not_found("歌单不存在"))?;
            let mut deduped = Vec::with_capacity(new_ids.len());
            for id in new_ids {
                if !deduped.contains(&id) {
                    deduped.push(id);
                }
            }
            store.document_mut().playlists[idx].track_ids = deduped;
            self.save_sanitized_locked(&mut store)?;
        }
        let updated = store
            .get_playlist(&playlist_id)
            .cloned()
            .ok_or_else(|| CoreError::not_found("歌单不存在"))?;
        to_json_string(&updated)
    }

    /// Deletes a playlist idempotently.
    pub fn delete_playlist(&self, playlist_id: String) -> Result<(), FfiError> {
        let mut store = self.lock_store()?;
        store.delete_playlist(&playlist_id)?;
        Ok(())
    }

    /// Patches non-sensitive settings and returns updated `SettingsView` JSON.
    pub fn patch_settings_json(&self, patch_json: String) -> Result<String, FfiError> {
        let mut val: Value = serde_json::from_str(&patch_json)?;
        if let Some(obj) = val.as_object_mut() {
            // Credentials must go through Keystore / login APIs, never raw settings patch.
            obj.remove("sessdata");
            obj.remove("biliJct");
        }
        let mut store = self.lock_store()?;
        store.patch_settings(&val, &self.cache)?;
        self.save_sanitized_locked(&mut store)?;
        let effective = self.effective_settings_locked(&store)?;
        to_json_string(&effective.view())
    }

    /// Returns current cache stats JSON (`{ cachedCount, cachedBytes }`).
    pub fn get_cache_stats_json(&self) -> Result<String, FfiError> {
        let stats = self.cache.compute_cache_stats();
        to_json_string(&stats)
    }

    /// Clears audio cache directory and returns updated cache stats JSON.
    pub fn clear_cache_json(&self) -> Result<String, FfiError> {
        let stats = self.cache.clear_audio_cache();
        to_json_string(&stats)
    }

    /// Resolves playable audio stream (local file, cached file, or Bilibili DASH CDN stream + headers).
    pub fn resolve_audio_stream_json(&self, track_id: String) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store()?;
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store)?;
            (track, settings)
        };

        // 1. Local imported audio file
        if let Some(local_path) = track.local_path.as_deref().filter(|p| !p.is_empty()) {
            let path = Path::new(local_path);
            if path.is_file() {
                let uri = format!("file://{}", path.to_string_lossy());
                return to_json_string(&json!({
                    "trackId": track.id,
                    "url": uri,
                    "mimeType": guess_mime_from_path(path),
                    "qualityLabel": track.quality.clone().unwrap_or_else(|| "本地音频".to_string()),
                    "isLocalFile": true,
                    "headers": {},
                    "expiresAtEpochSec": 0
                }));
            }
        }

        // 2. Cached audio file on disk
        if let Some(cached_path) = self
            .cache
            .get_cached_audio_path(&track.id, track.cache_key.as_deref())
        {
            let uri = format!("file://{}", cached_path.to_string_lossy());
            return to_json_string(&json!({
                "trackId": track.id,
                "url": uri,
                "mimeType": guess_mime_from_path(&cached_path),
                "qualityLabel": track.quality.clone().unwrap_or_else(|| "已缓存".to_string()),
                "isLocalFile": true,
                "headers": {},
                "expiresAtEpochSec": 0
            }));
        }

        // 3. Direct Bilibili DASH audio stream with authenticated headers
        if track.bvid.is_empty() {
            return Err(FfiError::Core {
                detail: "该曲目缺少 BV 号且无本地文件".to_string(),
            });
        }

        let info = self.runtime.block_on(self.bili.resolve_audio_url(
            &track.bvid,
            track.cid,
            settings.preferred_qn,
            settings.enable_hi_res,
            &settings,
        ))?;
        let bili_headers = build_request_headers(&settings);
        let mut header_map = Map::new();
        for (k, v) in bili_headers.header_pairs() {
            header_map.insert(k.to_string(), Value::String(v.to_string()));
        }

        let expires = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs() as i64 + 2400)
            .unwrap_or(0);

        to_json_string(&json!({
            "trackId": track.id,
            "url": info.url,
            "mimeType": info.mime,
            "qualityLabel": info.quality,
            "isLocalFile": false,
            "headers": Value::Object(header_map),
            "expiresAtEpochSec": expires
        }))
    }

    /// Resolves lyrics for a track (cache → Bilibili subtitles → NetEase → LRCLIB).
    pub fn get_lyrics_json(&self, track_id: String, refresh: bool) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store()?;
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store)?;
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
            "lines": lines
        }))
    }

    /// Searches multi-source lyrics candidates for a track.
    pub fn search_lyrics_json(&self, track_id: String, query: String) -> Result<String, FfiError> {
        let (track, settings) = {
            let store = self.lock_store()?;
            let track = store
                .get_track(&track_id)
                .cloned()
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let settings = self.effective_settings_locked(&store)?;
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

    /// Saves custom LRC/SRT/plain lyrics and offset for a track.
    pub fn save_lyrics_json(
        &self,
        track_id: String,
        raw_lrc: String,
        offset_sec: f64,
    ) -> Result<String, FfiError> {
        let track = {
            let mut store = self.lock_store()?;
            store.patch_track(&track_id, json!({ "lyricOffset": offset_sec }))?
        };
        let payload = self.runtime.block_on(
            self.lyrics
                .save_track_lyrics(&track, &json!({ "rawText": raw_lrc })),
        )?;
        let lines: Vec<Value> = payload
            .lines
            .iter()
            .map(|l| json!({ "timeSec": l.time, "text": l.text, "trans": l.trans }))
            .collect();
        to_json_string(&json!({
            "trackId": track.id,
            "source": payload.source,
            "offsetSec": offset_sec,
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
        if poll.is_success() {
            {
                let mut creds = self.lock_creds()?;
                if let Some(s) = &poll.sessdata {
                    creds.sessdata = s.clone();
                }
                if let Some(j) = &poll.bili_jct {
                    creds.bili_jct = j.clone();
                }
                if let Some(u) = &poll.dede_user_id {
                    creds.dede_user_id = u.clone();
                }
            }
            self.bili.clear_stream_url_cache();
            let effective = self.effective_settings()?;
            if let Ok(Some(profile)) = self
                .runtime
                .block_on(self.bili.fetch_user_profile(&effective))
            {
                let v = profile.to_value();
                let mut store = self.lock_store()?;
                store.document_mut().settings.user = Some(v.clone());
                if let Some(uid) = &poll.dede_user_id {
                    store.document_mut().settings.dede_user_id = uid.clone();
                }
                self.save_sanitized_locked(&mut store)?;
                user_val = Some(v);
            }
        }
        to_json_string(&json!({
            "status": mapped_status,
            "qrKey": qr_key,
            "message": poll.message,
            "user": user_val,
            "sessdata": poll.sessdata,
            "biliJct": poll.bili_jct,
            "dedeUserId": poll.dede_user_id
        }))
    }

    /// Logs in with raw Cookie string or `SESSDATA`. When `verify_remote` is true, validates against
    /// Bilibili nav API; otherwise parses fields locally and stores in memory.
    pub fn login_with_cookie_json(
        &self,
        raw_cookie_input: String,
        verify_remote: bool,
    ) -> Result<String, FfiError> {
        if verify_remote {
            let login = self
                .runtime
                .block_on(self.bili.verify_cookie_login(&raw_cookie_input))?;
            {
                let mut creds = self.lock_creds()?;
                creds.sessdata = login.sessdata.clone();
                creds.bili_jct = login.bili_jct.clone().unwrap_or_default();
                creds.dede_user_id = login.dede_user_id.clone().unwrap_or_default();
            }
            self.bili.clear_stream_url_cache();
            let mut store = self.lock_store()?;
            store.document_mut().settings.user = Some(login.profile.to_value());
            if let Some(uid) = &login.dede_user_id {
                store.document_mut().settings.dede_user_id = uid.clone();
            }
            self.save_sanitized_locked(&mut store)?;
            let effective = self.effective_settings_locked(&store)?;
            return to_json_string(&effective.view());
        }

        let fields = extract_bili_cookie_fields(&raw_cookie_input);
        let sessdata = fields
            .get("SESSDATA")
            .cloned()
            .unwrap_or_else(|| raw_cookie_input.trim().to_string());
        if sessdata.trim().is_empty() {
            return Err(FfiError::Core {
                detail: "SESSDATA 不能为空".to_string(),
            });
        }
        let bili_jct = fields.get("bili_jct").cloned().unwrap_or_default();
        let dede_user_id = fields.get("DedeUserID").cloned().unwrap_or_default();
        {
            let mut creds = self.lock_creds()?;
            creds.sessdata = sessdata;
            creds.bili_jct = bili_jct;
            creds.dede_user_id = dede_user_id.clone();
        }
        self.bili.clear_stream_url_cache();
        let mut store = self.lock_store()?;
        store.document_mut().settings.dede_user_id = dede_user_id;
        self.save_sanitized_locked(&mut store)?;
        let effective = self.effective_settings_locked(&store)?;
        to_json_string(&effective.view())
    }

    /// Clears in-memory credentials, stream URL cache, and user profile metadata.
    pub fn logout_json(&self) -> Result<String, FfiError> {
        {
            let mut creds = self.lock_creds()?;
            *creds = RuntimeCredentials::default();
        }
        self.bili.clear_stream_url_cache();
        let mut store = self.lock_store()?;
        clear_login_settings(&mut store.document_mut().settings);
        self.save_sanitized_locked(&mut store)?;
        to_json_string(&store.settings_view())
    }

    /// Fetches discover/recommend feed from Bilibili.
    pub fn get_discover_feed_json(&self, mode: String, page: i64) -> Result<String, FfiError> {
        let settings = self.effective_settings()?;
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

    /// Searches Bilibili music videos via WBI search.
    pub fn search_bilibili_json(&self, keyword: String, page: i64) -> Result<String, FfiError> {
        let settings = self.effective_settings()?;
        let res = self
            .runtime
            .block_on(self.bili.search_music(&keyword, page, "totalrank", &settings))?;
        to_json_string(&res.items)
    }

    /// Lists authenticated user's Bilibili favorite folders.
    pub fn get_favorite_folders_json(&self) -> Result<String, FfiError> {
        let settings = self.effective_settings()?;
        let folders = self
            .runtime
            .block_on(self.bili.fetch_fav_folders(&settings))?;
        to_json_string(&folders)
    }

    /// Lists items inside a Bilibili favorite folder.
    pub fn get_favorite_items_json(&self, folder_id: i64, page: i64) -> Result<String, FfiError> {
        let settings = self.effective_settings()?;
        let media_id = folder_id.to_string();
        let res = self
            .runtime
            .block_on(self.bili.fetch_fav_items(&media_id, page, &settings))?;
        to_json_string(&res.items)
    }

    /// Exports sanitized `library.json` v1 string with ZERO credentials (`sessdata`/`biliJct`/`dedeUserId`/`user`).
    pub fn export_sanitized_library_json(&self) -> Result<String, FfiError> {
        let store = self.lock_store()?;
        let mut doc = store.document().clone();
        doc.version = 1;
        clear_login_settings(&mut doc.settings);
        let mut value = serde_json::to_value(&doc)?;
        strip_sensitive_json_keys(&mut value);
        Ok(serde_json::to_string_pretty(&value)?)
    }

    /// Imports sanitized `library.json` v1 string (stripping any legacy cookies) and persists atomically.
    pub fn import_sanitized_library_json(&self, raw_json: String) -> Result<String, FfiError> {
        let mut doc = parse_library_json(&raw_json)?;
        if doc.version != 1 {
            return Err(FfiError::Core {
                detail: format!("不支持的 library.json 版本：{}（仅支持 v1）", doc.version),
            });
        }
        clear_login_settings(&mut doc.settings);
        if doc.settings.priority_ups.is_empty() {
            doc.settings.priority_ups = default_priority_ups();
        }

        let mut store = self.lock_store()?;
        let current_user = store.settings().user.clone();
        let current_uid = store.settings().dede_user_id.clone();
        doc.settings.user = current_user;
        doc.settings.dede_user_id = current_uid;
        *store = LibraryStore::new(self.library_file.clone(), doc);
        self.save_sanitized_locked(&mut store)?;
        self.snapshot_json_locked(&store)
    }
}

impl BiliWaveFfiCore {
    fn lock_store(&self) -> Result<MutexGuard<'_, LibraryStore>, FfiError> {
        self.store.lock().map_err(|_| FfiError::Core {
            detail: "曲库锁不可用".to_string(),
        })
    }

    fn lock_creds(&self) -> Result<MutexGuard<'_, RuntimeCredentials>, FfiError> {
        self.creds.lock().map_err(|_| FfiError::Core {
            detail: "凭据锁不可用".to_string(),
        })
    }

    fn effective_settings(&self) -> Result<Settings, FfiError> {
        let store = self.lock_store()?;
        self.effective_settings_locked(&store)
    }

    fn effective_settings_locked(&self, store: &LibraryStore) -> Result<Settings, FfiError> {
        let creds = self.lock_creds()?;
        Ok(creds.apply_to_settings(store.settings()))
    }

    fn save_sanitized_locked(&self, store: &mut LibraryStore) -> Result<(), FfiError> {
        store.document_mut().settings.sessdata.clear();
        store.document_mut().settings.bili_jct.clear();
        store.save()?;
        Ok(())
    }

    fn snapshot_json_locked(&self, store: &LibraryStore) -> Result<String, FfiError> {
        let creds = self.lock_creds()?;
        let effective = creds.apply_to_settings(store.settings());
        let mut view = effective.view();
        view.has_cookie = creds.has_cookie();
        let tracks = store.enriched_tracks(&self.cache);
        let cache_stats = self.cache.compute_cache_stats();
        to_json_string(&json!({
            "tracks": tracks,
            "playlists": store.playlists(),
            "settings": view,
            "cacheStats": cache_stats
        }))
    }
}

fn to_json_string<T: serde::Serialize>(value: &T) -> Result<String, FfiError> {
    Ok(serde_json::to_string(value)?)
}

fn strip_sensitive_json_keys(value: &mut Value) {
    const SENSITIVE: [&str; 8] = [
        "sessdata",
        "SESSDATA",
        "biliJct",
        "bili_jct",
        "SessionToken",
        "sessionToken",
        "cookie",
        "Cookie",
    ];
    if let Value::Object(map) = value {
        for key in SENSITIVE {
            map.remove(key);
        }
        for child in map.values_mut() {
            strip_sensitive_json_keys(child);
        }
    } else if let Value::Array(items) = value {
        for item in items {
            strip_sensitive_json_keys(item);
        }
    }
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
}
