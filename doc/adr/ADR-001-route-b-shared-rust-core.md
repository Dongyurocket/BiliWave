# ADR-001：采用路线 B——共享 Rust 核心的双端架构

- **状态**：已接受（Accepted）
- **日期**：2026-12-22
- **关联**：[桌面与安卓跨平台架构计划 v2.0](../plan/2026-12-21-desktop-exe-plan.md)

## 背景

现有 BiliWave v1.0.0 由 `launcher.cs` 启动本机 Python 进程运行单体 `server.py`，并借 Edge/Chrome `--app` 展示 `web/` 前端。该形态依赖本机 Python，关闭窗口后易残留僵尸进程，也无法复用到 Android 端；而 `web/` 是零构建纯静态前端，后端逻辑以 HTTP/JSON、WBI 签名、DASH 解析、Range 代理、歌词解析与 JSON 持久化为主，具备迁移到 Rust 的条件。

## 决策

采用**路线 B**：

1. 建立共享纯 Rust 核心 `crates/biliwave-core`，承载 WBI 签名、B 站接口解析、歌词、曲库、缓存与凭据抽象，不引入平台 GUI 依赖。
2. Windows 端采用 Tauri v2（WebView2），在应用进程内通过 `crates/biliwave-server` 运行 `tokio` + `axum` 本地 HTTP 服务，复用现有 `web/` 前端，彻底去除 Python Sidecar。
3. Android 端采用 Kotlin + Jetpack Compose + AndroidX Media3，通过 UniFFI 桥接（`crates/biliwave-ffi`）复用同一核心。
4. 实施节奏为先高质量交付 Windows `.exe`（Phase 0–3），再推进 Android `.apk`（Phase 4–5）。

未采用的替代方案：路线 A（Tauri + Python Sidecar，仍携带 Python 运行时且二期重写后端）、路线 C（Windows 与 Android 共用 Tauri 响应式前端，移动端交互与 Media3 集成弱）、Electron/pywebview/.NET（体量过大或无法复用核心）。

## 后果

- 核心业务逻辑双端复用，Bug 与 B 站协议变更只需在一处修复。
- 进程内 `axum` 服务保证 Windows 端退出即释放端口与内存，且保留标准 HTTP Range 语义供 WebView2 流媒体拖拽。
- 必须维护跨平台纯净约束：`biliwave-core` 不依赖平台 GUI；HTTP 客户端强制 `rustls-tls` 以支持 Windows MSVC 与 Android NDK 交叉编译。
- Phase 0–1 需要维护 `server.py` 只读基线与契约测试，迁移成本前置到测试安全网建设。
