# AGENTS.md

BiliWave 桌面端与 Android 端跨平台仓库。动手改代码前，先读 [GLOSSARY.md](GLOSSARY.md)、[doc/adr/](doc/adr/) 中的 ADR-001~004、[doc/plan/2026-12-21-desktop-exe-plan.md](doc/plan/2026-12-21-desktop-exe-plan.md) 以及 [doc/plan/2026-12-22-architecture-ux-attribution-improvement-plan.md](doc/plan/2026-12-22-architecture-ux-attribution-improvement-plan.md)。

## 架构定位（路线 B）

- `crates/biliwave-core`：Windows 与 Android 共享的纯 Rust 业务核心（WBI 签名、B 站解析、多源歌词、曲库存储、LRU 缓存、凭据抽象）。
- `crates/biliwave-server`：Windows 端进程内本地 HTTP 服务（基于 `tokio` + `axum`），对 `web/` 保持 38 条路由契约兼容，并提供会话令牌鉴权、同源 CORS 与防 SSRF 保护。
- `crates/biliwave-ffi`：UniFFI 跨语言桥接层，已并入根 Cargo Workspace（无需 NDK 即可在宿主机运行单元测试），供 Android Kotlin 复用 `biliwave-core`。
- `desktop/`：Windows Tauri v2 桌面壳（独立 Cargo Workspace，集成 WebView2、DPAPI 凭据加密、动态系统托盘、单实例、全局快捷键与安装包/便携版分发）。
- `android/`：Kotlin + Jetpack Compose + AndroidX Media3 原生客户端，通过 `biliwave-ffi` 复用 Rust 核心，支持全在线队列后台/锁屏连播、Media3 `SimpleCache` 缓存与 Android Keystore 凭据存储。

## 关键边界

- 根目录 `server.py` 是只读行为基线与 38 路由契约对照源，严禁修改其业务源码；其余 v1 遗留脚本已归档在 `legacy/`。
- `biliwave-core` 保持平台无关：不引入 Tauri、Android 或 Windows 专用 GUI 依赖；HTTP 客户端强制使用 `rustls-tls`，禁用系统 OpenSSL。
- `library.json` 保持 v1 Schema 兼容（`version: 1`、`tracks`、`playlists`、`settings`），写入使用唯一临时文件加原子替换，损坏时保留 `.corrupt.*` 备份并按脏标记刷盘。
- 契约测试（`tests/contract/`）支持 `--target=python` 与 `--target=rust` 双跑回归；所有测试将数据目录重定向到 `tmp_path`，使用离线桩，不读写仓库 `data/`，不访问公网。
- 凭据与令牌（`SESSDATA`、`bili_jct`、`DedeUserID`、`SessionToken`）只使用占位值进入日志、测试、文档与导出文件；严禁将正式 Keystore 密钥文件提交到仓库。
- 本地多 Workspace 开发可按需配置共享 `CARGO_TARGET_DIR` 环境变量以减少磁盘重复构建产物。

## 常用检查命令

```powershell
# 1. 全仓版本号一致性校验（以根 Cargo.toml 为单一版本源）
.\scripts\check_versions.ps1

# 2. 根 Rust Workspace（含 biliwave-core、biliwave-server、biliwave-ffi）
cargo check --workspace
cargo test --workspace

# 3. Windows Tauri 桌面壳（独立 Workspace）
cargo test --manifest-path desktop/src-tauri/Cargo.toml

# 4. Python vs Rust 双跑契约回归测试
pytest -q tests/contract --target=python
pytest -q tests/contract --target=rust

# 5. Android JVM 单元测试与 Lint
cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug

# 6. Windows 无 Python 干净环境打包验收（需先构建 dist/ 产物）
.\scripts\verify_windows.ps1
```

## 工程纪律

- 术语以 `GLOSSARY.md` 为准；架构、契约或打包策略变更先更新 `doc/plan/` 并补 ADR。
- 不执行 `git commit`、`git push`、`git checkout` 等写操作或切换分支，改动交由维护者审查后提交。
- 按领域小批次推进，每批以行为级测试通过验收门禁后再进入下一批。
- `tests/contract/routes_snapshot.json` 冻结 `server.py` 的 38 条路由与 `library.json` v1 默认结构；契约变化必须有明确的 ADR 与快照更新。
