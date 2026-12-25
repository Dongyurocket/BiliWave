//! 本地 HTTP 服务装配、启动入口与优雅退出句柄。

use std::fmt;
use std::future::Future;
use std::net::SocketAddr;
use std::pin::Pin;
use std::sync::{Arc, Mutex};
use std::task::{Context, Poll};
use std::time::Duration;

use axum::extract::DefaultBodyLimit;
use axum::middleware;
use axum::routing::{delete, get, patch, post};
use axum::Router;
use biliwave_core::{CoreError, LibraryImportMode, SanitizedImportReport};
use tokio::task::JoinHandle;
use tokio_util::sync::CancellationToken;

use crate::config::ServerConfig;
use crate::handlers;
use crate::state::{lock_unpoison, AppState};
use crate::token::SessionToken;

/// 上传本地音频路由的请求体上限（200 MB，对齐基线 `client_max_size`）。
const UPLOAD_BODY_LIMIT: usize = 200 * 1024 * 1024;
/// 优雅退出等待在途连接关闭的上限（超时后主动 `abort()`，`C-P2-1`）。
const SHUTDOWN_GRACE_TIMEOUT: Duration = Duration::from_secs(3);

/// 返回与 `crates/biliwave-server/tests/fixtures/routes_snapshot.json` 一致的 38 条 `(method, path)` 路由清单。
///
/// 其中最后一条 `GET /{filename:.*}` 为静态文件通配路由，`axum` 内部注册为
/// `/{*filename}`，但对外契约路径保持快照冻结文本。
pub fn route_manifest() -> Vec<(&'static str, &'static str)> {
    vec![
        ("GET", "/"),
        ("GET", "/api/health"),
        ("GET", "/api/library"),
        ("GET", "/api/auth/status"),
        ("POST", "/api/auth/qr/create"),
        ("GET", "/api/auth/qr/poll"),
        ("POST", "/api/auth/cookie"),
        ("POST", "/api/auth/logout"),
        ("GET", "/api/recommend"),
        ("POST", "/api/ups"),
        ("DELETE", "/api/ups/{mid}"),
        ("GET", "/api/search"),
        ("GET", "/api/img_proxy"),
        ("POST", "/api/open_external"),
        ("POST", "/api/resolve"),
        ("POST", "/api/tracks/import"),
        ("POST", "/api/tracks/upload_local"),
        ("PATCH", "/api/tracks/{id}"),
        ("POST", "/api/tracks/clean_names"),
        ("GET", "/api/tracks/{id}/lyrics"),
        ("GET", "/api/tracks/{id}/lyrics/search"),
        ("POST", "/api/tracks/{id}/lyrics"),
        ("DELETE", "/api/tracks/{id}/lyrics"),
        ("POST", "/api/tracks/{id}/lyrics/transcribe"),
        ("POST", "/api/tracks/{id}/split_chapters"),
        ("GET", "/api/fav/folders"),
        ("GET", "/api/fav/items"),
        ("DELETE", "/api/tracks/{id}"),
        ("POST", "/api/playlists"),
        ("PATCH", "/api/playlists/{id}"),
        ("DELETE", "/api/playlists/{id}"),
        ("PATCH", "/api/settings"),
        ("POST", "/api/cache/clear"),
        ("GET", "/api/cover/{id}"),
        ("GET", "/api/tracks/{id}/qualities"),
        ("GET", "/api/video_stream/{id}"),
        ("GET", "/api/stream/{id}"),
        ("GET", "/{filename:.*}"),
    ]
}

pub(crate) fn build_router(state: Arc<AppState>) -> Router {
    let upload_route = post(handlers::library::upload_local)
        .layer(DefaultBodyLimit::max(UPLOAD_BODY_LIMIT));
    Router::new()
        .route("/", get(handlers::static_files::index))
        .route("/api/health", get(handlers::library::health))
        .route("/api/library", get(handlers::library::get_library))
        .route("/api/auth/status", get(handlers::auth::auth_status))
        .route("/api/auth/qr/create", post(handlers::auth::qr_create))
        .route("/api/auth/qr/poll", get(handlers::auth::qr_poll))
        .route("/api/auth/cookie", post(handlers::auth::auth_cookie))
        .route("/api/auth/logout", post(handlers::auth::auth_logout))
        .route("/api/recommend", get(handlers::library::recommend))
        .route("/api/ups", post(handlers::library::ups_add))
        .route("/api/ups/{mid}", delete(handlers::library::ups_delete))
        .route("/api/search", get(handlers::library::search))
        .route("/api/img_proxy", get(handlers::extras::img_proxy))
        .route(
            "/api/open_external",
            post(handlers::extras::open_external),
        )
        .route("/api/resolve", post(handlers::extras::resolve))
        .route(
            "/api/tracks/import",
            post(handlers::library::import_tracks),
        )
        .route("/api/tracks/upload_local", upload_route)
        .route(
            "/api/tracks/{id}",
            patch(handlers::library::patch_track).delete(handlers::library::delete_track),
        )
        .route(
            "/api/tracks/clean_names",
            post(handlers::library::clean_names),
        )
        .route(
            "/api/tracks/{id}/lyrics",
            get(handlers::lyrics::get_lyrics)
                .post(handlers::lyrics::save_lyrics)
                .delete(handlers::lyrics::delete_lyrics),
        )
        .route(
            "/api/tracks/{id}/lyrics/search",
            get(handlers::lyrics::search_lyrics_candidates),
        )
        .route(
            "/api/tracks/{id}/lyrics/transcribe",
            post(handlers::lyrics::transcribe_lyrics),
        )
        .route(
            "/api/tracks/{id}/split_chapters",
            post(handlers::library::split_chapters),
        )
        .route("/api/fav/folders", get(handlers::extras::fav_folders))
        .route("/api/fav/items", get(handlers::extras::fav_items))
        .route("/api/playlists", post(handlers::library::create_playlist))
        .route(
            "/api/playlists/{id}",
            patch(handlers::library::patch_playlist)
                .delete(handlers::library::delete_playlist),
        )
        .route("/api/settings", patch(handlers::library::patch_settings))
        .route(
            "/api/cache/clear",
            post(handlers::library::cache_clear),
        )
        .route("/api/cover/{id}", get(handlers::media::cover))
        .route(
            "/api/tracks/{id}/qualities",
            get(handlers::media::track_qualities),
        )
        .route(
            "/api/video_stream/{id}",
            get(handlers::media::video_stream),
        )
        .route("/api/stream/{id}", get(handlers::media::stream))
        .route("/{*filename}", get(handlers::static_files::serve_static))
        .with_state(state.clone())
        .layer(middleware::from_fn_with_state(
            state,
            crate::security::security_middleware,
        ))
}

/// 异步启动本地 HTTP 服务：默认校验回环地址、初始化曲库与凭据接缝并返回句柄。
pub async fn start_server(config: ServerConfig) -> Result<ServerHandle, CoreError> {
    let bind_addr = config.bind_addr;
    if !bind_addr.ip().is_loopback() {
        return Err(CoreError::InvalidArgument(format!(
            "安全限制：仅允许绑定本机回环地址，已拒绝 {bind_addr}"
        )));
    }
    let listener = tokio::net::TcpListener::bind(bind_addr)
        .await
        .map_err(|source| CoreError::Io { path: None, source })?;
    let addr = listener
        .local_addr()
        .map_err(|source| CoreError::Io { path: None, source })?;
    let state = Arc::new(AppState::initialize(config, addr.port())?);
    let app = build_router(state.clone());
    let shutdown_cancel = state.cancel.clone();
    let server = axum::serve(listener, app).with_graceful_shutdown(async move {
        shutdown_cancel.cancelled().await;
    });
    let token = state.session_token.clone();
    let cancel = state.cancel.clone();
    let server_task = tokio::spawn(async move {
        let _ = server.await;
    });
    Ok(ServerHandle {
        inner: Arc::new(ServerHandleInner {
            addr,
            token,
            state,
            cancel,
            server_task: Mutex::new(Some(server_task)),
        }),
    })
}

struct ServerHandleInner {
    addr: SocketAddr,
    token: SessionToken,
    state: Arc<AppState>,
    cancel: CancellationToken,
    server_task: Mutex<Option<JoinHandle<()>>>,
}

/// 已启动本地服务的生命周期句柄。
///
/// 提供实际监听地址、访问基址、会话令牌引用与优雅退出能力；
/// 调试输出不暴露会话令牌。丢弃句柄会触发取消并尝试原子保存曲库。
pub struct ServerHandle {
    inner: Arc<ServerHandleInner>,
}

impl fmt::Debug for ServerHandle {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ServerHandle")
            .field("addr", &self.inner.addr)
            .field("session_token", &self.inner.token)
            .finish()
    }
}

impl ServerHandle {
    /// 实际绑定的回环监听地址（含系统分配的随机端口）。
    pub fn addr(&self) -> SocketAddr {
        self.inner.addr
    }

    /// 前端或进程内 WebView 访问的基础地址，如 `http://127.0.0.1:43125`。
    pub fn base_url(&self) -> String {
        format!("http://{}", self.inner.addr)
    }

    /// 当前会话令牌引用（只读，格式化输出自动脱敏）。
    pub fn session_token(&self) -> &SessionToken {
        &self.inner.token
    }

    /// 当前会话令牌的十六进制文本（供宿主注入 WebView；调用方避免写入日志）。
    pub fn session_token_hex(&self) -> String {
        self.inner.token.to_hex()
    }

    /// 将内存曲库中尚未落盘的变更原子刷盘，但**不停止**本地服务（`BW-006`）。
    ///
    /// 供 Windows 更新启动器在 `Command::spawn()` 之前预刷盘：即使随后 UAC 取消导致
    /// `spawn()` 失败，内嵌服务仍保持可响应，用户也不会丢失未刷盘编辑态。
    pub fn flush_library(&self) -> Result<(), CoreError> {
        self.inner.state.save_library_if_dirty().map(|_| ())
    }

    /// 导出完全脱敏的 `library.json` v1 JSON 文本（`BW-019`）。
    pub fn export_sanitized_library(&self) -> Result<String, CoreError> {
        let store = lock_unpoison(&self.inner.state.store);
        store.export_sanitized_library()
    }

    /// 导入脱敏 `library.json` v1 备份（`replace` / `merge`），返回导入报告（`BW-019`）。
    pub fn import_sanitized_library(
        &self,
        raw_json: &str,
        mode: &str,
    ) -> Result<SanitizedImportReport, CoreError> {
        let import_mode = LibraryImportMode::parse(mode)?;
        let mut store = lock_unpoison(&self.inner.state.store);
        store.import_sanitized_library(raw_json, import_mode, &self.inner.state.cache)
    }

    /// 触发优雅退出：停止接收新连接、取消后台缓存与在途代理流，并按脏标记刷盘曲库。
    ///
    /// 调用本方法即刻触发取消信号；返回的 [`ShutdownHandle`] 可 `await`
    /// 以在 3 秒超时门限内等待服务任务与后台缓存清理完成（超时后主动 `abort()`）。
    pub fn shutdown(&self) -> ShutdownHandle {
        self.inner.cancel.cancel();
        // 仅当内存曲库存在未落盘变更时才刷盘，防止覆写启动期损坏/只读的原库（C-P0-3）。
        let _ = self.inner.state.save_library_if_dirty();
        let server_task = self
            .inner
            .server_task
            .lock()
            .ok()
            .and_then(|mut guard| guard.take());
        let background = self.inner.state.take_background_handles();
        let state = self.inner.state.clone();
        let future = async move {
            let deadline = tokio::time::Instant::now() + SHUTDOWN_GRACE_TIMEOUT;
            if let Some(mut task) = server_task {
                if tokio::time::timeout_at(deadline, &mut task).await.is_err() {
                    task.abort();
                    let _ = task.await;
                }
            }
            for mut handle in background {
                if tokio::time::timeout_at(deadline, &mut handle).await.is_err() {
                    handle.abort();
                    let _ = handle.await;
                }
            }
            let _ = state.save_library_if_dirty()?;
            Ok(())
        };
        ShutdownHandle {
            future: Box::pin(future),
        }
    }
}

impl Drop for ServerHandle {
    fn drop(&mut self) {
        // 宿主未显式调用 shutdown 时也触发取消，并仅在存在脏写变更时落盘。
        self.inner.cancel.cancel();
        let _ = self.inner.state.save_library_if_dirty();
    }
}

/// 优雅退出等待句柄；实现了 `Future<Output = Result<(), CoreError>>`。
pub struct ShutdownHandle {
    future: Pin<Box<dyn Future<Output = Result<(), CoreError>> + Send>>,
}

impl fmt::Debug for ShutdownHandle {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("ShutdownHandle")
    }
}

impl Future for ShutdownHandle {
    type Output = Result<(), CoreError>;

    fn poll(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Self::Output> {
        self.future.as_mut().poll(cx)
    }
}
