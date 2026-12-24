# AGENTS.md

BiliWave 桌面端与 Android 端跨平台仓库。动手改代码前，先读现行规范：[GLOSSARY.md](GLOSSARY.md) 与 [ADR-001](doc/adr/ADR-001-route-b-shared-rust-core.md)、[ADR-002](doc/adr/ADR-002-api-and-library-contract-compatibility.md)、[ADR-003](doc/adr/ADR-003-local-security-and-credential-seam.md)、[ADR-004](doc/adr/ADR-004-data-dirs-and-packaging-policy.md)；专题规划与已完成历史方案按需从 [doc/README.md](doc/README.md) 索引查阅，无需每次通读。

## 架构定位（路线 B）

- `crates/biliwave-core`：三端（Windows / macOS / Android）共享纯 Rust 核心（WBI 签名、B 站解析、多源歌词、曲库存储、LRU 缓存、凭据抽象、`update` 更新校验）。
- `crates/biliwave-server`：桌面端（Windows / macOS）进程内本地 HTTP 服务（`tokio` + `axum`），兼容 `web/` 的 38 条路由契约，含会话令牌鉴权、同源 CORS 与防 SSRF 保护。
- `crates/biliwave-ffi`：UniFFI 跨语言桥接层，已并入根 Cargo Workspace（无需 NDK 即可在宿主机运行单测），供 Android Kotlin 复用 `biliwave-core`。
- `desktop/`：Windows 与 macOS Tauri v2 桌面壳（独立 Cargo Workspace，集成 WebView2 / WKWebView、Windows DPAPI 与 macOS AEAD+Keychain 凭据加密、动态系统托盘、macOS 原生菜单与 Dock 重开、单实例、全局快捷键与更新 Commands；macOS 专属打包覆盖配置见 `desktop/src-tauri/tauri.macos.conf.json`）。
- `web/`：桌面端零构建 Web 前端界面与播放队列引擎（兼容 WebView2 与 WKWebView），通过 `biliwave-server` 与 Tauri Commands 通信。
- `android/`：Kotlin + Jetpack Compose + Media3 原生客户端，复用 `biliwave-ffi`，支持全在线队列后台/锁屏连播、Media3 `SimpleCache` 与 Android Keystore 凭据存储。

## 关键边界

- **只读基线**：根目录 `server.py` 是 38 路由契约只读对照源，严禁修改；v1 遗留脚本归档在 `legacy/`。
- **核心平台无关**：`biliwave-core` 不引入 Tauri、Android 或 Windows GUI 依赖；HTTP 强制 `rustls-tls`，禁用系统 OpenSSL。
- **曲库契约**：`library.json` 保持 v1 Schema 兼容（`version: 1`、`tracks`、`playlists`、`settings`），写入采用唯一临时文件原子替换、损坏保留 `.corrupt.*` 备份并按脏标记刷盘。
- **三列表与播放模式口径**：全端统一「曲库 / 歌单 / 播放队列」（禁用歧义词「播放列表」）；4 态播放模式为 `list_loop`（兼容旧 `sequence`）、`shuffle`、`single`、`order_once`，歌单可选默认模式存于 `Playlist.extra.defaultPlayMode`。
- **更新模块边界**：更新检查统一在 `biliwave-core::update`，桌面端（Windows / macOS）仅通过 Tauri Commands 暴露，严禁向 `biliwave-server` 新增 HTTP 路由。
- **FFI `.so` 重编红线**：凡改动 `crates/biliwave-ffi`，必须同步重编 `android/app/src/main/jniLibs/` 下 `arm64-v8a` 与 `x86_64` 的 `libbiliwave_ffi.so`。
- **测试隔离**：`tests/contract/` 支持 `--target=python` 与 `--target=rust` 双跑；所有测试将数据目录重定向到 `tmp_path`，使用离线桩，不读写仓库 `data/`、不访问公网。
- **凭据脱敏**：`SESSDATA`、`bili_jct`、`DedeUserID`、`SessionToken` 只使用占位值进入日志、测试、文档与导出文件；严禁将正式 Keystore 密钥文件提交到仓库。
- 本地多 Workspace 开发可配置共享 `CARGO_TARGET_DIR` 环境变量减少重复构建产物。

## 常用检查命令

```powershell
# 1. 全仓版本号一致性校验（以根 Cargo.toml 为单一版本源）
.\scripts\check_versions.ps1

# 2. 根 Rust Workspace（含 biliwave-core、biliwave-server、biliwave-ffi）
cargo check --workspace
cargo test --workspace

# 3. 桌面端 Tauri 壳（Windows / macOS，独立 Workspace）
cargo test --manifest-path desktop/src-tauri/Cargo.toml

# 4. Python vs Rust 双跑契约回归测试
pytest -q tests/contract --target=python
pytest -q tests/contract --target=rust

# 5. Android JVM 单元测试与 Lint
cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug

# 6. Windows 无 Python 干净环境打包验收（需先构建 dist/ 产物）
.\scripts\verify_windows.ps1
```

```bash
# 7. macOS 桌面端打包与校验（需在 macOS 宿主机或 CI macos-latest 运行，使用 desktop/src-tauri/tauri.macos.conf.json）
./scripts/build_macos.sh --target aarch64-apple-darwin   # 或 x86_64-apple-darwin
bash -n scripts/build_macos.sh
```

## 工程纪律

- 术语以 [GLOSSARY.md](GLOSSARY.md) 为准；架构、契约或打包策略变更先更新 `doc/plan/` 并补 ADR。
- 不执行 `git commit`、`git push`、`git checkout` 等写操作或切换分支，改动交由维护者审查后提交。
- 按领域小批次推进，每批通过行为级验收门禁后再进入下一批。
- `tests/contract/routes_snapshot.json` 冻结 `server.py` 的 38 条路由与 `library.json` v1 默认结构；契约变更须有明确 ADR 与快照更新。
