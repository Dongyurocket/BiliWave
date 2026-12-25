//! 本地服务进程内运行状态、凭据迁移与后台缓存任务管理。
//!
//! 安全约定：
//! - `SESSDATA` / `bili_jct` 只保存在注入的 [`CredentialStore`] 与内存临时 `Settings` 中，
//!   不写入 `LibraryStore`，从而磁盘 `library.json` 始终不含明文 Cookie；
//! - `SessionToken` 通过既有 `Debug` 脱敏，调试输出不打印任何凭据；
//! - 后台缓存任务全部受 [`CancellationToken`] 管理，取消时清理 `.part` 临时文件。

use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use biliwave_core::bilibili::{BiliHeaders, BILI_ORIGIN, BILI_REFERER, BILI_USER_AGENT};
use biliwave_core::{
    build_default_http_client, is_safe_cache_key, replace_file_atomic, BiliClient, BuvidCache,
    CacheManager, CoreError, CredentialStore, EnrichedTrack, LibraryStore, LyricsService, Settings,
    Track, WbiKeyCache, DEFAULT_ORPHAN_PART_MAX_AGE,
};
use futures_util::StreamExt;
use tokio::io::{AsyncWriteExt, BufWriter};
use tokio::sync::{Mutex as AsyncMutex, Semaphore};
use tokio::task::JoinHandle;
use tokio_util::sync::CancellationToken;

use crate::config::{ExternalOpener, ServerConfig};
use crate::handlers::extras::SafeDnsResolver;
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
/// 单个后台缓存文件的硬上限（512 MB，`BW-024`）。
pub(crate) const MAX_SINGLE_CACHE_FILE_BYTES: u64 = 512 * 1024 * 1024;
/// 大会员 `.m4a -> .hires.m4a` 后台升级探测的每曲目冷却（10 分钟，`BW-028`）。
pub(crate) const HIRES_UPGRADE_PROBE_COOLDOWN: Duration = Duration::from_secs(600);
/// yt-dlp 解析直链缓存的 TTL（5 分钟，`BW-031`）。
pub(crate) const YTDLP_STREAM_CACHE_TTL: Duration = Duration::from_secs(300);

/// `yt-dlp` 解析直链缓存条目。
#[derive(Clone)]
pub(crate) struct YtdlpStreamCacheEntry {
    pub(crate) direct_url: String,
    pub(crate) fetched_at: Instant,
}

/// 后台缓存任务状态表。
pub(crate) struct CacheTasks {
    /// 正在后台缓存中的有效缓存键集合（按 `effective_cache_key` 去重，防止拆章合集重复下载）。
    active: Mutex<HashSet<String>>,
    /// 已启动的后台任务句柄（优雅退出时统一等待其清理临时文件）。
    handles: Mutex<Vec<JoinHandle<()>>>,
    /// 限制并发后台下载数量，避免多首切歌/拆章打满带宽与磁盘。
    download_semaphore: Arc<Semaphore>,
    /// 串行化后台缓存容量淘汰、清理与删曲清理，避免并发扫盘竞态（`CD-10`）。
    pub(crate) enforce_lock: Arc<AsyncMutex<()>>,
    /// 后台缓存代际令牌：清缓存或删曲时递增并取消旧代际下载（`CD-10`）。
    generation: AtomicU64,
    /// 当前代际取消令牌（挂在根 `cancel` 下）。
    generation_cancel: Mutex<CancellationToken>,
    /// 每个 `effective_cache_key` 各自的取消令牌（`BW-057`：删单曲只取消自身无共享引用在途下载）。
    key_cancels: Mutex<HashMap<String, CancellationToken>>,
}

impl CacheTasks {
    fn new(root_cancel: &CancellationToken) -> Self {
        Self {
            active: Mutex::new(HashSet::new()),
            handles: Mutex::new(Vec::new()),
            download_semaphore: Arc::new(Semaphore::new(MAX_CONCURRENT_CACHE_DOWNLOADS)),
            enforce_lock: Arc::new(AsyncMutex::new(())),
            generation: AtomicU64::new(0),
            generation_cancel: Mutex::new(root_cancel.child_token()),
            key_cancels: Mutex::new(HashMap::new()),
        }
    }
}

/// RAII 守卫：无论下载任务正常结束、取消还是 panic，都保证从 `cache_tasks.active` 移除键（`CD-10`）。
struct ActiveCacheGuard {
    state: Arc<AppState>,
    key: String,
}

impl Drop for ActiveCacheGuard {
    fn drop(&mut self) {
        lock_unpoison(&self.state.cache_tasks.active).remove(&self.key);
        lock_unpoison(&self.state.cache_tasks.key_cancels).remove(&self.key);
    }
}

/// 进程内本地 HTTP 服务共享状态。
pub(crate) struct AppState {
    pub(crate) session_token: SessionToken,
    pub(crate) auth_required: bool,
    /// 是否允许主 `SessionToken` 的媒体路由 `?token=` 查询参数回退（生产 Tauri 模式关闭，`BW-025`）。
    pub(crate) allow_query_session_token: bool,
    /// 允许携带凭据访问的本机回环 Origin 白名单（精确回显，绝不使用 `*`）。
    pub(crate) allowed_origins: Vec<String>,
    pub(crate) store: Mutex<LibraryStore>,
    pub(crate) cache: CacheManager,
    pub(crate) credentials: Arc<dyn CredentialStore + Send + Sync>,
    pub(crate) bili: BiliClient,
    pub(crate) lyrics: LyricsService,
    /// 用于流代理与后台缓存的 HTTP 客户端（无总时长超时，避免中断长音频流）。
    pub(crate) http: reqwest::Client,
    /// 用于图片代理与封面抓取的受限 HTTP 客户端（15s 超时 + 禁用重定向 + 连接期防 SSRF DNS 解析器，`CD-03`）。
    pub(crate) image_http: reqwest::Client,
    /// 用于 `ytdlp` 外部直链流代理的受限 HTTP 客户端（禁自动重定向 + 连接期防 SSRF DNS 解析器，`CD-03`）。
    pub(crate) external_media_http: reqwest::Client,
    pub(crate) img_proxy_allowed_hosts: Vec<String>,
    pub(crate) img_proxy_allow_insecure_for_tests: bool,
    pub(crate) web_dir: std::path::PathBuf,
    pub(crate) local_audio_dir: std::path::PathBuf,
    pub(crate) yt_dlp_path: Option<std::path::PathBuf>,
    pub(crate) yt_dlp_timeout: Duration,
    pub(crate) external_opener: Arc<dyn ExternalOpener + Send + Sync>,
    pub(crate) cancel: CancellationToken,
    pub(crate) cache_tasks: CacheTasks,
    /// 大会员 `.m4a -> .hires.m4a` 升级后台探测的每曲目冷却表（`BW-028`）。
    pub(crate) hires_upgrade_cooldowns: Mutex<HashMap<String, Instant>>,
    /// `yt-dlp` 解析直链的 5 分钟 TTL 缓存（`BW-031`）。
    pub(crate) ytdlp_stream_cache: Mutex<HashMap<String, YtdlpStreamCacheEntry>>,
    /// `yt-dlp` 解析直链的 in-flight 去重锁表（`BW-031`）。
    pub(crate) ytdlp_stream_inflight: tokio::sync::Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>,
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
        // 由外部 CredentialStore 管理凭据时，落盘序列化强制剥离明文 sessdata/biliJct（CD-12）。
        store.set_strip_plaintext_credentials(true);
        let credentials = config.credential_store.clone();
        let migrated = migrate_legacy_credentials(&mut store, credentials.as_ref())?;
        if migrated && !store.is_degraded_from_corrupt() {
            // 仅当旧版明文凭据被搬移或 dedeUserId 同步发生变化且曲库未损坏时重写，保持 v1 Schema。
            store.save()?;
        }
        let cache = CacheManager::from_paths(&config.app_paths);
        // 启动时清理陈旧孤儿 .part 临时文件（默认超过 1 小时，`C-P1-3`）。
        let _ = cache.cleanup_orphan_parts(DEFAULT_ORPHAN_PART_MAX_AGE);

        // `BiliClient` 与 `LyricsService` 共享同一连接池与 `WbiKeyCache`（`C-P1-2`）。
        let core_http = build_default_http_client()?;
        let wbi_cache = Arc::new(WbiKeyCache::new());
        let buvid_cache = Arc::new(BuvidCache::new());
        let bili = BiliClient::from_shared_with_buvid(
            core_http.clone(),
            config.endpoints.clone(),
            Arc::clone(&wbi_cache),
            Arc::clone(&buvid_cache),
        );
        let lyrics = LyricsService::from_shared_with_buvid(
            config.app_paths.cache_lyric_dir(),
            config.lyrics_endpoints.clone(),
            core_http,
            wbi_cache,
            buvid_cache,
        );
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .read_timeout(Duration::from_secs(30))
            .redirect(reqwest::redirect::Policy::limited(10))
            .build()
            .map_err(|err| CoreError::upstream(format!("创建本地代理 HTTP 客户端失败：{err}")))?;
        let safe_dns = Arc::new(SafeDnsResolver::new(
            config.img_proxy_allowed_hosts.clone(),
            config.img_proxy_allow_insecure_for_tests,
        ));
        let image_http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .timeout(Duration::from_secs(15))
            .redirect(reqwest::redirect::Policy::none())
            .dns_resolver(Arc::clone(&safe_dns))
            .build()
            .map_err(|err| CoreError::upstream(format!("创建图片代理 HTTP 客户端失败：{err}")))?;
        let external_media_http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .read_timeout(Duration::from_secs(30))
            .redirect(reqwest::redirect::Policy::none())
            .dns_resolver(safe_dns)
            .build()
            .map_err(|err| {
                CoreError::upstream(format!("创建外部媒体代理 HTTP 客户端失败：{err}"))
            })?;
        let allowed_origins = origin_whitelist(port);
        let cancel = CancellationToken::new();
        let cache_tasks = CacheTasks::new(&cancel);
        Ok(Self {
            session_token: config.session_token,
            auth_required: config.auth_required,
            allow_query_session_token: config.allow_query_session_token,
            allowed_origins,
            store: Mutex::new(store),
            cache,
            credentials,
            bili,
            lyrics,
            http,
            image_http,
            external_media_http,
            img_proxy_allowed_hosts: config.img_proxy_allowed_hosts,
            img_proxy_allow_insecure_for_tests: config.img_proxy_allow_insecure_for_tests,
            web_dir: config.web_dir,
            local_audio_dir: config.app_paths.local_audio_dir.clone(),
            yt_dlp_path: config.yt_dlp_path,
            yt_dlp_timeout: config.yt_dlp_timeout,
            external_opener: config.external_opener,
            cancel,
            cache_tasks,
            hires_upgrade_cooldowns: Mutex::new(HashMap::new()),
            ytdlp_stream_cache: Mutex::new(HashMap::new()),
            ytdlp_stream_inflight: tokio::sync::Mutex::new(HashMap::new()),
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

    /// 原子替换登录凭据到凭据接缝（`CD-07`）：新会话缺席的 `bili_jct` / `DedeUserID` 显式删除，
    /// 防止切号时残留上一账号旧凭据。
    pub(crate) fn save_login_credentials(
        &self,
        sessdata: &str,
        bili_jct: Option<&str>,
        dede_user_id: Option<&str>,
    ) -> Result<(), CoreError> {
        let sessdata = sessdata.trim();
        if !sessdata.is_empty() {
            self.credentials.save(KEY_SESSDATA, sessdata)?;
        } else {
            self.credentials.delete(KEY_SESSDATA)?;
        }
        match bili_jct.map(str::trim).filter(|value| !value.is_empty()) {
            Some(value) => self.credentials.save(KEY_BILI_JCT, value)?,
            None => self.credentials.delete(KEY_BILI_JCT)?,
        }
        match dede_user_id.map(str::trim).filter(|value| !value.is_empty()) {
            Some(value) => self.credentials.save(KEY_DEDE_USER_ID, value)?,
            None => self.credentials.delete(KEY_DEDE_USER_ID)?,
        }
        Ok(())
    }

    /// 单独补充或更新 `DedeUserID`（不触碰已保存的 `SESSDATA` / `bili_jct`）。
    pub(crate) fn save_dede_user_id(&self, dede_user_id: &str) -> Result<(), CoreError> {
        let trimmed = dede_user_id.trim();
        if !trimmed.is_empty() {
            self.credentials.save(KEY_DEDE_USER_ID, trimmed)?;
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

    /// 尝试占用一次 `.m4a -> .hires.m4a` 后台升级探测的 10 分钟每曲目冷却槽（`BW-028`）。
    pub(crate) fn try_begin_hires_upgrade_probe(&self, cache_key: &str) -> bool {
        let mut guard = lock_unpoison(&self.hires_upgrade_cooldowns);
        let now = Instant::now();
        if let Some(last) = guard.get(cache_key) {
            if now.duration_since(*last) < HIRES_UPGRADE_PROBE_COOLDOWN {
                return false;
            }
        }
        guard.insert(cache_key.to_string(), now);
        true
    }

    /// 读取 `yt-dlp` 直链缓存（5 分钟 TTL，`BW-031`）。
    pub(crate) fn ytdlp_cached_direct_url(&self, source_url: &str) -> Option<String> {
        let guard = lock_unpoison(&self.ytdlp_stream_cache);
        let entry = guard.get(source_url)?;
        if entry.fetched_at.elapsed() >= YTDLP_STREAM_CACHE_TTL {
            return None;
        }
        Some(entry.direct_url.clone())
    }

    /// 写入 `yt-dlp` 直链缓存（`BW-031`）。
    pub(crate) fn ytdlp_store_direct_url(&self, source_url: &str, direct_url: &str) {
        let mut guard = lock_unpoison(&self.ytdlp_stream_cache);
        guard.insert(
            source_url.to_string(),
            YtdlpStreamCacheEntry {
                direct_url: direct_url.to_string(),
                fetched_at: Instant::now(),
            },
        );
    }

    /// 递增后台缓存代际并取消所有当前在途后台下载（清缓存/删曲时调用，`CD-10`）。
    pub(crate) fn invalidate_cache_downloads(&self) {
        self.cache_tasks.generation.fetch_add(1, Ordering::AcqRel);
        let mut guard = lock_unpoison(&self.cache_tasks.generation_cancel);
        let old = std::mem::replace(&mut *guard, self.cancel.child_token());
        old.cancel();
        lock_unpoison(&self.cache_tasks.key_cancels).clear();
    }

    /// 仅取消指定 `effective_cache_key` 的在途后台下载（`BW-057`）。
    ///
    /// 用于删除单曲：只有该缓存键不再被曲库其余曲目引用（非共享）时才调用，绝不波及其他曲目。
    pub(crate) fn cancel_cache_download_for_key(&self, cache_key: &str) {
        let token = lock_unpoison(&self.cache_tasks.key_cancels).remove(cache_key);
        if let Some(token) = token {
            token.cancel();
        }
    }

    /// 在目标缓存文件尚未存在且同一 `effective_cache_key` 未在缓存中时启动后台静默缓存任务。
    ///
    /// 注意：支持 VIP 从 `.m4a` 升级到 `.hires.m4a`（检查精确目标扩展名，不提前删除旧 `.m4a`，`CD-11`）。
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
        let safe_ext = sanitize_cache_ext(&ext);
        let target_path = self.cache.audio_dir().join(format!("{cache_key}{safe_ext}"));
        if std::fs::metadata(&target_path)
            .map(|meta| meta.is_file() && meta.len() > 4096)
            .unwrap_or(false)
        {
            return;
        }
        if safe_ext != ".hires.m4a"
            && self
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
        let start_generation = self.cache_tasks.generation.load(Ordering::Acquire);
        let gen_cancel = lock_unpoison(&self.cache_tasks.generation_cancel).child_token();
        lock_unpoison(&self.cache_tasks.key_cancels).insert(cache_key.clone(), gen_cancel.clone());
        let state = Arc::clone(self);
        let cancel = self.cancel.child_token();
        let handle = tokio::spawn(async move {
            let _active_guard = ActiveCacheGuard {
                state: Arc::clone(&state),
                key: cache_key.clone(),
            };
            download_audio_to_cache(
                Arc::clone(&state),
                track,
                cache_key,
                audio_url,
                safe_ext,
                settings,
                cancel,
                gen_cancel,
                start_generation,
            )
            .await;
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

fn load_credential_or_recover(
    credentials: &(dyn CredentialStore + Send + Sync),
    key: &str,
    recovered_corrupt: &mut bool,
) -> Result<String, CoreError> {
    match credentials.load(key) {
        Ok(value) => Ok(value.unwrap_or_default().trim().to_string()),
        Err(CoreError::Credential(_)) => {
            *recovered_corrupt = true;
            let _ = credentials.delete(key);
            Ok(String::new())
        }
        Err(err) => Err(err),
    }
}

/// 将旧版 `library.json` 中的明文凭据迁移到凭据接缝，并同步已有凭据。
///
/// 若凭据解密失败（`CoreError::Credential`，如便携版跨机/换用户触发 DPAPI `NTE_BAD_KEY_STATE`），
/// 清空不可读凭据与 `settings.user` 并以未登录态正常启动，绝不崩溃（`CD-01`）。
fn migrate_legacy_credentials(
    store: &mut LibraryStore,
    credentials: &(dyn CredentialStore + Send + Sync),
) -> Result<bool, CoreError> {
    let before = store.document().settings.clone();
    let mut settings = before.clone();
    let mut recovered_corrupt = false;

    // SESSDATA：凭据接缝优先；缺失时把旧曲库明文搬入并清除落盘值。
    let stored_sess = load_credential_or_recover(credentials, KEY_SESSDATA, &mut recovered_corrupt)?;
    if stored_sess.is_empty() && !recovered_corrupt {
        let legacy = settings.sessdata.trim();
        if !legacy.is_empty() {
            credentials.save(KEY_SESSDATA, legacy)?;
        }
    }
    settings.sessdata.clear();

    // bili_jct：同上。
    let stored_jct = load_credential_or_recover(credentials, KEY_BILI_JCT, &mut recovered_corrupt)?;
    if stored_jct.is_empty() && !recovered_corrupt {
        let legacy = settings.bili_jct.trim();
        if !legacy.is_empty() {
            credentials.save(KEY_BILI_JCT, legacy)?;
        }
    }
    settings.bili_jct.clear();

    // DedeUserID：同步进内存设置与凭据接缝（保留在 v1 设置字段中供界面展示）。
    let stored_dede =
        load_credential_or_recover(credentials, KEY_DEDE_USER_ID, &mut recovered_corrupt)?;
    if recovered_corrupt {
        let _ = credentials.delete(KEY_SESSDATA);
        let _ = credentials.delete(KEY_BILI_JCT);
        let _ = credentials.delete(KEY_DEDE_USER_ID);
        settings.dede_user_id.clear();
        settings.user = None;
    } else if !stored_dede.is_empty() {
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

fn sanitize_cache_ext(ext: &str) -> String {
    if ext.starts_with('.')
        && ext.len() <= 16
        && ext[1..]
            .chars()
            .all(|ch| ch.is_ascii_alphanumeric() || ch == '.')
    {
        ext.to_string()
    } else {
        ".m4a".to_string()
    }
}

/// 后台静默缓存下载任务：按 `effective_cache_key` 去重与限流（Semaphore=2），
/// 使用 64KB `BufWriter` 写入 `.part`，提交前复检代际与曲目存活并使用 `replace_file_atomic` 落盘；
/// 取消/失败时清理临时文件（`CD-10` / `CD-11`）。
#[allow(clippy::too_many_arguments)]
async fn download_audio_to_cache(
    state: Arc<AppState>,
    track: Track,
    cache_key: String,
    audio_url: String,
    ext: String,
    settings: Settings,
    cancel: CancellationToken,
    gen_cancel: CancellationToken,
    start_generation: u64,
) {
    if !is_safe_cache_key(&cache_key) {
        return;
    }
    let target = state.cache.audio_dir().join(format!("{cache_key}{ext}"));
    if tokio::fs::metadata(&target)
        .await
        .map(|meta| meta.is_file() && meta.len() > 4096)
        .unwrap_or(false)
    {
        return;
    }

    let _permit = tokio::select! {
        _ = cancel.cancelled() => return,
        _ = gen_cancel.cancelled() => return,
        permit = Arc::clone(&state.cache_tasks.download_semaphore).acquire_owned() => {
            match permit {
                Ok(permit) => permit,
                Err(_) => return,
            }
        }
    };

    if cancel.is_cancelled()
        || gen_cancel.is_cancelled()
        || state.cache_tasks.generation.load(Ordering::Acquire) != start_generation
    {
        return;
    }
    if tokio::fs::metadata(&target)
        .await
        .map(|meta| meta.is_file() && meta.len() > 4096)
        .unwrap_or(false)
    {
        return;
    }

    let part = state.cache.audio_dir().join(format!("{cache_key}{ext}.part"));
    if let Some(parent) = part.parent() {
        let _ = tokio::fs::create_dir_all(parent).await;
    }

    let response = if track.source == "bilibili" {
        let headers = state.bili.request_headers_cached(&settings);
        let request = apply_bili_headers(
            state
                .http
                .get(&audio_url)
                .header(reqwest::header::ACCEPT_ENCODING, "identity"),
            &headers,
        );
        tokio::select! {
            _ = cancel.cancelled() => return,
            _ = gen_cancel.cancelled() => return,
            result = request.send() => result,
        }
    } else {
        // BW-024：非 B 站外部音频后台缓存走 SafeDnsResolver + 逐跳 HTTPS/公网 IP 校验链路。
        let headers = base_bili_headers();
        match crate::handlers::media::send_external_media_with_safe_redirects(
            &state,
            &audio_url,
            &headers,
            None,
            &cancel,
        )
        .await
        {
            Ok((_final_url, response)) => Ok(response),
            Err(_) => return,
        }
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
    let mut overflow = false;
    let max_bytes = cache_download_byte_cap(&settings);
    loop {
        tokio::select! {
            _ = cancel.cancelled() => {
                cancelled = true;
                break;
            }
            _ = gen_cancel.cancelled() => {
                cancelled = true;
                break;
            }
            next = stream.next() => {
                match next {
                    Some(Ok(chunk)) => {
                        if total.saturating_add(chunk.len() as u64) > max_bytes {
                            overflow = true;
                            break;
                        }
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

    let generation_changed =
        state.cache_tasks.generation.load(Ordering::Acquire) != start_generation;
    if cancelled
        || failed
        || overflow
        || cancel.is_cancelled()
        || gen_cancel.is_cancelled()
        || generation_changed
    {
        let _ = tokio::fs::remove_file(&part).await;
        return;
    }

    // 提交前复检曲目/共享缓存键仍在曲库中，防止删曲后落盘孤儿缓存文件（CD-10）。
    let still_referenced = {
        let store = lock_unpoison(&state.store);
        store.tracks().iter().any(|item| {
            item.id == track.id || item.effective_cache_key() == cache_key
        })
    };
    if !still_referenced || total <= 4096 {
        let _ = tokio::fs::remove_file(&part).await;
        return;
    }

    let _enforce_guard = state.cache_tasks.enforce_lock.lock().await;
    if state.cache_tasks.generation.load(Ordering::Acquire) != start_generation
        || cancel.is_cancelled()
        || gen_cancel.is_cancelled()
    {
        let _ = tokio::fs::remove_file(&part).await;
        return;
    }

    let part_for_commit = part.clone();
    let target_for_commit = target.clone();
    let committed = tokio::task::spawn_blocking(move || {
        replace_file_atomic(&part_for_commit, &target_for_commit)
    })
    .await
    .map(|res| res.is_ok())
    .unwrap_or(false);
    if !committed {
        let _ = tokio::fs::remove_file(&part).await;
        return;
    }

    // CD-11：仅在 `.hires.m4a` 原子落盘成功后，才清理被替代的低档 `.m4a` 副本。
    if ext == ".hires.m4a" {
        let superseded = state.cache.audio_dir().join(format!("{cache_key}.m4a"));
        let _ = tokio::fs::remove_file(&superseded).await;
    }

    let max_cache_mb = {
        let store = lock_unpoison(&state.store);
        store.settings().max_cache_mb
    };
    let cache = state.cache.clone();
    let _ = tokio::task::spawn_blocking(move || {
        cache.enforce_cache_limit(max_cache_mb);
    })
    .await;
}

/// 单个后台缓存文件的流式写入硬上限：`min(max_cache_mb, 512 MB)`（`BW-024`）。
pub(crate) fn cache_download_byte_cap(settings: &Settings) -> u64 {
    let mb = settings.max_cache_mb.max(0) as u64;
    mb.saturating_mul(1024 * 1024)
        .min(MAX_SINGLE_CACHE_FILE_BYTES)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cache_download_byte_cap_is_min_of_max_cache_mb_and_512mb() {
        let settings = Settings {
            max_cache_mb: 1,
            ..Default::default()
        };
        assert_eq!(cache_download_byte_cap(&settings), 1024 * 1024);
        let huge = Settings {
            max_cache_mb: 10_000,
            ..Default::default()
        };
        assert_eq!(cache_download_byte_cap(&huge), MAX_SINGLE_CACHE_FILE_BYTES);
        let negative = Settings {
            max_cache_mb: -1,
            ..Default::default()
        };
        assert_eq!(cache_download_byte_cap(&negative), 0);
    }
}
