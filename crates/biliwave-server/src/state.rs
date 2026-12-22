//! 本地服务进程内运行状态、凭据迁移与后台缓存任务管理。
//!
//! 安全约定：
//! - `SESSDATA` / `bili_jct` 只保存在注入的 [`CredentialStore`] 与内存临时 `Settings` 中，
//!   不写入 `LibraryStore`，从而磁盘 `library.json` 始终不含明文 Cookie；
//! - `SessionToken` 通过既有 `Debug` 脱敏，调试输出不打印任何凭据；
//! - 后台缓存任务全部受 [`CancellationToken`] 管理，取消时清理 `.part` 临时文件。

use std::collections::HashSet;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use biliwave_core::bilibili::{BiliHeaders, BILI_ORIGIN, BILI_REFERER, BILI_USER_AGENT};
use biliwave_core::{
    build_default_http_client, build_request_headers, is_safe_cache_key, BiliClient, CacheManager,
    CoreError, CredentialStore, EnrichedTrack, LibraryStore, LyricsService, Settings, Track,
    WbiKeyCache, DEFAULT_ORPHAN_PART_MAX_AGE,
};
use futures_util::StreamExt;
use tokio::io::{AsyncWriteExt, BufWriter};
use tokio::sync::{Mutex as AsyncMutex, Semaphore};
use tokio::task::JoinHandle;
use tokio_util::sync::CancellationToken;

use crate::config::{ExternalOpener, ServerConfig};
use crate::token::SessionToken;

/// 凭据存储中 SESSDATA 的键名。
pub(crate) const KEY_SESSDATA: &str = "SESSDATA";
/// 凭据存储中 bili_jct 的键名。
pub(crate) const KEY_BILI_JCT: &str = "bili_jct";
/// 凭据存储中 DedeUserID 的键名。
pub(crate) const KEY_DEDE_USER_ID: &str = "DedeUserID";

/// 后台音频缓存最大并发下载数（`C-P1-3`）。
pub(crate) const MAX_CONCURRENT_CACHE_DOWNLOADS: usize = 2;
/// 后台音频缓存写盘缓冲大小（64 KB，`C-P2-1`）。
const CACHE_WRITE_BUFFER_BYTES: usize = 64 * 1024;

/// 后台缓存任务状态表。
pub(crate) struct CacheTasks {
    /// 正在后台缓存中的有效缓存键集合（按 `effective_cache_key` 去重，防止拆章合集重复下载）。
    active: Mutex<HashSet<String>>,
    /// 已启动的后台任务句柄（优雅退出时统一等待其清理临时文件）。
    handles: Mutex<Vec<JoinHandle<()>>>,
    /// 限制并发后台下载数量，避免多首切歌/拆章打满带宽与磁盘。
    download_semaphore: Arc<Semaphore>,
    /// 串行化后台缓存容量淘汰，避免并发扫盘竞态。
    enforce_lock: Arc<AsyncMutex<()>>,
}

impl Default for CacheTasks {
    fn default() -> Self {
        Self {
            active: Mutex::new(HashSet::new()),
            handles: Mutex::new(Vec::new()),
            download_semaphore: Arc::new(Semaphore::new(MAX_CONCURRENT_CACHE_DOWNLOADS)),
            enforce_lock: Arc::new(AsyncMutex::new(())),
        }
    }
}

/// 进程内本地 HTTP 服务共享状态。
pub(crate) struct AppState {
    pub(crate) session_token: SessionToken,
    pub(crate) auth_required: bool,
    /// 允许携带凭据访问的本机回环 Origin 白名单（精确回显，绝不使用 `*`）。
    pub(crate) allowed_origins: Vec<String>,
    pub(crate) store: Mutex<LibraryStore>,
    pub(crate) cache: CacheManager,
    pub(crate) credentials: Arc<dyn CredentialStore + Send + Sync>,
    pub(crate) bili: BiliClient,
    pub(crate) lyrics: LyricsService,
    /// 用于流代理与后台缓存的 HTTP 客户端（无总时长超时，避免中断长音频流）。
    pub(crate) http: reqwest::Client,
    /// 用于图片代理与封面抓取的受限 HTTP 客户端（15s 超时 + 禁用重定向，防 SSRF/挂起）。
    pub(crate) image_http: reqwest::Client,
    pub(crate) img_proxy_allowed_hosts: Vec<String>,
    pub(crate) img_proxy_allow_insecure_for_tests: bool,
    pub(crate) web_dir: std::path::PathBuf,
    pub(crate) local_audio_dir: std::path::PathBuf,
    pub(crate) yt_dlp_path: Option<std::path::PathBuf>,
    pub(crate) yt_dlp_timeout: Duration,
    pub(crate) external_opener: Arc<dyn ExternalOpener + Send + Sync>,
    pub(crate) cancel: CancellationToken,
    pub(crate) cache_tasks: CacheTasks,
}

/// 获取互斥锁；锁中毒时继续使用内部数据，避免单个任务 panic 让服务永久不可用。
pub(crate) fn lock_unpoison<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn origin_whitelist(port: u16) -> Vec<String> {
    vec![
        format!("http://127.0.0.1:{port}"),
        format!("http://localhost:{port}"),
        "http://tauri.localhost".to_string(),
        "https://tauri.localhost".to_string(),
        "tauri://localhost".to_string(),
    ]
}

impl AppState {
    /// 由配置加载曲库、迁移旧版明文凭据并构建各服务实例。
    pub(crate) fn initialize(config: ServerConfig, port: u16) -> Result<Self, CoreError> {
        config.app_paths.ensure_directories()?;
        let mut store = LibraryStore::load_or_init(config.app_paths.library_file.clone())?;
        let credentials = config.credential_store.clone();
        let migrated = migrate_legacy_credentials(&mut store, credentials.as_ref())?;
        if migrated {
            // 仅当旧版明文凭据被搬移或 dedeUserId 同步发生变化时重写，保持 v1 Schema。
            store.save()?;
        }
        let cache = CacheManager::from_paths(&config.app_paths);
        // 启动时清理陈旧孤儿 .part 临时文件（默认超过 1 小时，`C-P1-3`）。
        let _ = cache.cleanup_orphan_parts(DEFAULT_ORPHAN_PART_MAX_AGE);

        // `BiliClient` 与 `LyricsService` 共享同一连接池与 `WbiKeyCache`（`C-P1-2`）。
        let core_http = build_default_http_client()?;
        let wbi_cache = Arc::new(WbiKeyCache::new());
        let bili = BiliClient::from_shared(
            core_http.clone(),
            config.endpoints.clone(),
            Arc::clone(&wbi_cache),
        );
        let lyrics = LyricsService::from_shared(
            config.app_paths.cache_lyric_dir(),
            config.lyrics_endpoints.clone(),
            core_http,
            wbi_cache,
        );
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .read_timeout(Duration::from_secs(30))
            .redirect(reqwest::redirect::Policy::limited(10))
            .build()
            .map_err(|err| CoreError::upstream(format!("创建本地代理 HTTP 客户端失败：{err}")))?;
        let image_http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .timeout(Duration::from_secs(15))
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .map_err(|err| CoreError::upstream(format!("创建图片代理 HTTP 客户端失败：{err}")))?;
        let allowed_origins = origin_whitelist(port);
        Ok(Self {
            session_token: config.session_token,
            auth_required: config.auth_required,
            allowed_origins,
            store: Mutex::new(store),
            cache,
            credentials,
            bili,
            lyrics,
            http,
            image_http,
            img_proxy_allowed_hosts: config.img_proxy_allowed_hosts,
            img_proxy_allow_insecure_for_tests: config.img_proxy_allow_insecure_for_tests,
            web_dir: config.web_dir,
            local_audio_dir: config.app_paths.local_audio_dir.clone(),
            yt_dlp_path: config.yt_dlp_path,
            yt_dlp_timeout: config.yt_dlp_timeout,
            external_opener: config.external_opener,
            cancel: CancellationToken::new(),
            cache_tasks: CacheTasks::default(),
        })
    }

    /// 组装供核心客户端与请求头构造使用的有效设置（临时从凭据接缝注入敏感字段）。
    pub(crate) fn effective_settings(&self) -> Settings {
        let mut settings = {
            let store = lock_unpoison(&self.store);
            store.settings().clone()
        };
        if let Ok(Some(sessdata)) = self.credentials.load(KEY_SESSDATA) {
            let trimmed = sessdata.trim();
            if !trimmed.is_empty() {
                settings.sessdata = trimmed.to_string();
            }
        }
        if let Ok(Some(bili_jct)) = self.credentials.load(KEY_BILI_JCT) {
            let trimmed = bili_jct.trim();
            if !trimmed.is_empty() {
                settings.bili_jct = trimmed.to_string();
            }
        }
        if let Ok(Some(dede_user_id)) = self.credentials.load(KEY_DEDE_USER_ID) {
            let trimmed = dede_user_id.trim();
            if !trimmed.is_empty() {
                settings.dede_user_id = trimmed.to_string();
            }
        }
        settings
    }

    /// 对外脱敏设置视图（移除 `sessdata` 与 `biliJct`，附带 `hasCookie`）。
    pub(crate) fn settings_view(&self) -> biliwave_core::SettingsView {
        self.effective_settings().view()
    }

    /// 将内存曲库原子落盘（临时文件 + 替换，不残留 `.tmp`）。
    #[allow(dead_code)]
    pub(crate) fn save_library(&self) -> Result<(), CoreError> {
        let store = lock_unpoison(&self.store);
        store.save()
    }

    /// 仅当内存曲库发生过未落盘写变更时才原子落盘（`C-P0-3`，防止退出覆写损坏原库）。
    pub(crate) fn save_library_if_dirty(&self) -> Result<bool, CoreError> {
        let store = lock_unpoison(&self.store);
        store.save_if_dirty()
    }

    /// 保存登录凭据到凭据接缝（仅保存非空字段；未提供的字段保持原值）。
    pub(crate) fn save_login_credentials(
        &self,
        sessdata: &str,
        bili_jct: Option<&str>,
        dede_user_id: Option<&str>,
    ) -> Result<(), CoreError> {
        let sessdata = sessdata.trim();
        if !sessdata.is_empty() {
            self.credentials.save(KEY_SESSDATA, sessdata)?;
        }
        if let Some(value) = bili_jct {
            let value = value.trim();
            if !value.is_empty() {
                self.credentials.save(KEY_BILI_JCT, value)?;
            }
        }
        if let Some(value) = dede_user_id {
            let value = value.trim();
            if !value.is_empty() {
                self.credentials.save(KEY_DEDE_USER_ID, value)?;
            }
        }
        Ok(())
    }

    /// 删除全部登录凭据（登出）。
    pub(crate) fn clear_login_credentials(&self) -> Result<(), CoreError> {
        self.credentials.delete(KEY_SESSDATA)?;
        self.credentials.delete(KEY_BILI_JCT)?;
        self.credentials.delete(KEY_DEDE_USER_ID)?;
        Ok(())
    }

    /// 生成带当前后台缓存状态的曲目展示结构。
    pub(crate) fn enrich_track(&self, track: &Track) -> EnrichedTrack {
        let cached = track.is_cached(&self.cache);
        let caching = self.is_caching(track.effective_cache_key());
        EnrichedTrack::from_track(track, cached, caching)
    }

    /// 指定缓存键当前是否正在后台缓存。
    pub(crate) fn is_caching(&self, cache_key: &str) -> bool {
        lock_unpoison(&self.cache_tasks.active).contains(cache_key)
    }

    /// 在曲目尚未有缓存且同一 `effective_cache_key` 未在缓存中时启动后台静默缓存任务。
    pub(crate) fn spawn_background_cache(
        self: &Arc<Self>,
        track: Track,
        audio_url: String,
        ext: String,
        settings: Settings,
    ) {
        let cache_key = track.effective_cache_key().to_string();
        if !is_safe_cache_key(&cache_key) {
            return;
        }
        if self
            .cache
            .get_cached_audio_path(&track.id, track.cache_key.as_deref())
            .is_some()
        {
            return;
        }
        {
            let mut active = lock_unpoison(&self.cache_tasks.active);
            if active.contains(&cache_key) {
                return;
            }
            active.insert(cache_key.clone());
        }
        let state = Arc::clone(self);
        let cancel = self.cancel.child_token();
        let handle = tokio::spawn(async move {
            download_audio_to_cache(
                Arc::clone(&state),
                track,
                cache_key.clone(),
                audio_url,
                ext,
                settings,
                cancel,
            )
            .await;
            lock_unpoison(&state.cache_tasks.active).remove(&cache_key);
        });
        let mut handles = lock_unpoison(&self.cache_tasks.handles);
        handles.retain(|handle| !handle.is_finished());
        handles.push(handle);
    }

    /// 取出全部后台任务句柄（优雅退出时等待取消后的清理完成）。
    pub(crate) fn take_background_handles(&self) -> Vec<JoinHandle<()>> {
        std::mem::take(&mut *lock_unpoison(&self.cache_tasks.handles))
    }
}

/// 将旧版 `library.json` 中的明文凭据迁移到凭据接缝，并同步已有凭据。
fn migrate_legacy_credentials(
    store: &mut LibraryStore,
    credentials: &(dyn CredentialStore + Send + Sync),
) -> Result<bool, CoreError> {
    let before = store.document().settings.clone();
    let mut settings = before.clone();

    // SESSDATA：凭据接缝优先；缺失时把旧曲库明文搬入并清除落盘值。
    let stored_sess = credentials
        .load(KEY_SESSDATA)?
        .unwrap_or_default()
        .trim()
        .to_string();
    if stored_sess.is_empty() {
        let legacy = settings.sessdata.trim();
        if !legacy.is_empty() {
            credentials.save(KEY_SESSDATA, legacy)?;
        }
    }
    settings.sessdata.clear();

    // bili_jct：同上。
    let stored_jct = credentials
        .load(KEY_BILI_JCT)?
        .unwrap_or_default()
        .trim()
        .to_string();
    if stored_jct.is_empty() {
        let legacy = settings.bili_jct.trim();
        if !legacy.is_empty() {
            credentials.save(KEY_BILI_JCT, legacy)?;
        }
    }
    settings.bili_jct.clear();

    // DedeUserID：同步进内存设置与凭据接缝（保留在 v1 设置字段中供界面展示）。
    let stored_dede = credentials
        .load(KEY_DEDE_USER_ID)?
        .unwrap_or_default()
        .trim()
        .to_string();
    if !stored_dede.is_empty() {
        settings.dede_user_id = stored_dede;
    } else {
        let legacy = settings.dede_user_id.trim().to_string();
        if !legacy.is_empty() {
            credentials.save(KEY_DEDE_USER_ID, &legacy)?;
            settings.dede_user_id = legacy;
        }
    }

    if settings != before {
        store.document_mut().settings = settings;
        Ok(true)
    } else {
        Ok(false)
    }
}

/// 为 reqwest 请求附加 B 站默认头与 Cookie（仅内存使用，不进入日志）。
pub(crate) fn apply_bili_headers(
    mut request: reqwest::RequestBuilder,
    headers: &BiliHeaders,
) -> reqwest::RequestBuilder {
    request = request
        .header(reqwest::header::USER_AGENT, &headers.user_agent)
        .header(reqwest::header::REFERER, &headers.referer)
        .header(reqwest::header::ORIGIN, &headers.origin);
    if !headers.cookie.is_empty() {
        request = request.header(reqwest::header::COOKIE, &headers.cookie);
    }
    request
}

/// 构造仅含 UA 的默认 B 站请求头（不带任何 Cookie）。
pub(crate) fn base_bili_headers() -> BiliHeaders {
    BiliHeaders {
        user_agent: BILI_USER_AGENT.to_string(),
        referer: BILI_REFERER.to_string(),
        origin: BILI_ORIGIN.to_string(),
        cookie: String::new(),
    }
}

/// 后台静默缓存下载任务：按 `effective_cache_key` 去重与限流（Semaphore=2），
/// 使用 64KB `BufWriter` 写入 `.part`，成功后原子改名；取消/失败时清理临时文件。
async fn download_audio_to_cache(
    state: Arc<AppState>,
    track: Track,
    cache_key: String,
    audio_url: String,
    ext: String,
    settings: Settings,
    cancel: CancellationToken,
) {
    if !is_safe_cache_key(&cache_key) {
        return;
    }
    if state
        .cache
        .get_cached_audio_path(&track.id, track.cache_key.as_deref())
        .is_some()
    {
        return;
    }

    let _permit = tokio::select! {
        _ = cancel.cancelled() => return,
        permit = Arc::clone(&state.cache_tasks.download_semaphore).acquire_owned() => {
            match permit {
                Ok(permit) => permit,
                Err(_) => return,
            }
        }
    };

    if cancel.is_cancelled()
        || state
            .cache
            .get_cached_audio_path(&track.id, track.cache_key.as_deref())
            .is_some()
    {
        return;
    }

    // 扩展名仅允许由点与字母数字组成的白名单形式，避免路径穿越。
    let ext = if ext.starts_with('.')
        && ext.len() <= 16
        && ext[1..].chars().all(|ch| ch.is_ascii_alphanumeric() || ch == '.')
    {
        ext
    } else {
        ".m4a".to_string()
    };
    let target = state.cache.audio_dir().join(format!("{cache_key}{ext}"));
    let part = state.cache.audio_dir().join(format!("{cache_key}{ext}.part"));
    if let Some(parent) = part.parent() {
        let _ = tokio::fs::create_dir_all(parent).await;
    }

    let headers = if track.source == "bilibili" {
        build_request_headers(&settings)
    } else {
        base_bili_headers()
    };
    let request = apply_bili_headers(
        state
            .http
            .get(&audio_url)
            .header(reqwest::header::ACCEPT_ENCODING, "identity"),
        &headers,
    );
    let response = tokio::select! {
        _ = cancel.cancelled() => return,
        result = request.send() => result,
    };
    let Ok(response) = response else {
        return;
    };
    let status = response.status().as_u16();
    if status != 200 && status != 206 {
        return;
    }
    let Ok(file) = tokio::fs::File::create(&part).await else {
        return;
    };
    let mut writer = BufWriter::with_capacity(CACHE_WRITE_BUFFER_BYTES, file);
    let mut stream = response.bytes_stream();
    let mut total: u64 = 0;
    let mut cancelled = false;
    let mut failed = false;
    loop {
        tokio::select! {
            _ = cancel.cancelled() => {
                cancelled = true;
                break;
            }
            next = stream.next() => {
                match next {
                    Some(Ok(chunk)) => {
                        if writer.write_all(&chunk).await.is_err() {
                            failed = true;
                            break;
                        }
                        if total == 0 && !chunk.is_empty() && writer.flush().await.is_err() {
                            failed = true;
                            break;
                        }
                        total = total.saturating_add(chunk.len() as u64);
                    }
                    Some(Err(_)) => {
                        failed = true;
                        break;
                    }
                    None => break,
                }
            }
        }
    }
    let _ = writer.flush().await;
    drop(writer);

    if cancelled || failed || cancel.is_cancelled() {
        let _ = tokio::fs::remove_file(&part).await;
        return;
    }
    if total > 4096 {
        if tokio::fs::try_exists(&target).await.unwrap_or(false) {
            let _ = tokio::fs::remove_file(&target).await;
        }
        if tokio::fs::rename(&part, &target).await.is_err() {
            let _ = tokio::fs::remove_file(&part).await;
            return;
        }
        let max_cache_mb = {
            let store = lock_unpoison(&state.store);
            store.settings().max_cache_mb
        };
        let _enforce_guard = state.cache_tasks.enforce_lock.lock().await;
        let cache = state.cache.clone();
        let _ = tokio::task::spawn_blocking(move || {
            cache.enforce_cache_limit(max_cache_mb);
        })
        .await;
    } else {
        let _ = tokio::fs::remove_file(&part).await;
    }
}
