//! BiliWave 进程内本地 HTTP 服务。
//!
//! 本 crate 基于 `tokio` + `axum` 实现与只读基线 `server.py` 兼容的 38 条路由，
//! 仅监听本机回环地址；提供会话令牌鉴权、收紧 CORS、凭据接缝、
//! Range 流代理（本地/缓存/在线）与受取消令牌管理的后台静默缓存。

// 除 Windows 外链调用 Win32 `ShellExecuteW` 的最小 FFI 封装外，禁止任何 unsafe 代码。
#![deny(unsafe_code)]

pub mod config;
pub mod security;
pub mod server;
pub mod state;
pub mod token;
mod handlers;

pub use config::{
    ExternalOpener, NoopExternalOpener, ServerConfig, SystemExternalOpener, DEFAULT_BIND_HOST,
    DEFAULT_PORT,
};
pub use server::{route_manifest, start_server, ServerHandle, ShutdownHandle};
pub use token::SessionToken;
