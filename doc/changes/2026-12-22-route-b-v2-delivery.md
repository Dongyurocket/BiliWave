# BiliWave v2.0.0（路线 B）跨平台实施与验收交付记录

- **交付日期**：2026-12-22
- **对应方案**：[2026-12-21-desktop-exe-plan.md](../plan/2026-12-21-desktop-exe-plan.md)（路线 B：共享 Rust 核心 `biliwave-core` + Windows Tauri v2 + Android Kotlin/Compose/Media3）
- **决策依据**：[ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md)、[ADR-004](../adr/ADR-004-data-dirs-and-packaging-policy.md)
- **只读基线保护**：原 `server.py`、`launcher.cs` 均保持 100% 未修改；`data/` 目录无残留。

---

## 1. 交付产物与实测指标

### 1.1 Windows 独立桌面端（免 Python 环境）

| 产物 | 路径 | 实测体量 | SHA-256 |
| :--- | :--- | :--- | :--- |
| 单体可执行文件 | `desktop/src-tauri/target/release/biliwave-desktop.exe`（打包为 `BiliWave.exe`） | **6.91 MB**（7,241,728 B） | `c25625d4334bd4bbaac2b3be23dcf4087c511c2e82a9d5ecc7b58378877a860f` |
| NSIS 安装包 | `dist/BiliWave_2.0.0_x64-setup.exe` | **2.57 MB**（2,699,790 B） | `24cff54c2691a9099c74748022eba8a1d4fadc528a50f1579accfd34a7753600` |
| 绿色便携版 | `dist/BiliWave_2.0.0_x64-portable.zip`（含 `BiliWave.exe` + 0B `portable.flag` + `README-portable.txt`） | **3.19 MB**（3,346,374 B） | `a41718e60e92323b9f2e6ae63df60f411d3e99b2a4e407a2f139257f69f7294d` |

- **实测运行指标（`scripts/verify_windows.ps1`，无 Python 干净 `PATH`）**：
  - 冷启动：`library.json` 初始化 **304 ms**，主窗口可见 **305 ms**。
  - 常驻内存：`BiliWave.exe` 主进程 **38.42 MB**（WebView2 子进程 135.99 MB）。
  - 双模式隔离：便携模式仅写 `./data/library.json`；安装模式仅写 `%APPDATA%\BiliWave\library.json` 与 `%LOCALAPPDATA%\BiliWave\cache` 且不建 `./data`。
  - 生命周期与安全：`pythonChildrenDetected = 0`、`closeToTrayObserved = true`、退出后残留进程 `lingeringProcesses = 0`、`noPlaintextSecrets = true`、全局 `Cargo.lock` 零 OpenSSL/native-tls/schannel 依赖。

### 1.2 Android 原生端（Kotlin + Jetpack Compose + Media3 + UniFFI）

| 产物 | 路径 | 实测体量 | 嵌入原生库 |
| :--- | :--- | :--- | :--- |
| Rust FFI (`arm64-v8a`) | `android/app/src/main/jniLibs/arm64-v8a/libbiliwave_ffi.so` | **4.46 MB**（4,675,640 B） | 纯 Rust `rustls-tls`，零 OpenSSL |
| Rust FFI (`x86_64`) | `android/app/src/main/jniLibs/x86_64/libbiliwave_ffi.so` | **4.99 MB**（5,237,336 B） | 供模拟器测试 |
| Debug APK | `android/app/build/outputs/apk/debug/app-debug.apk` | **29.24 MB**（30,657,871 B） | `arm64-v8a` + `x86_64` |
| Release APK（测试签名，可直接安装） | `dist/BiliWave_2.0.0_android-arm64.apk` | **17.74 MB**（18,600,453 B），SHA-256 `ba6a2d67e00095ef03f4fdbdd90f94c7b141e568dc6ae1adfac2ab30775d2ec2` | 仅 `arm64-v8a`（落入 12–20 MB 目标） |

- **模拟器实测（`biliwave_avd`，Android 15 / API 35 / `x86_64`）**：
  - `logcat` 确认真实加载 `libbiliwave_ffi.so`（`Loaded real Rust UniFFI core: biliwave-core 2.0.0 (UniFFI + rustls-tls)`），零 `UnsatisfiedLinkError` / 崩溃，Rust 核心正常落盘 `files/library.json`。
  - `dumpsys activity services` 确认 `BiliWavePlaybackService` 前台服务 `isForeground=true`、`types=0x00000002`（`mediaPlayback`）。
  - `KEYCODE_SLEEP` 锁屏 >20 秒后，`dumpsys media_session` 确认 `active=true`、`state=PLAYING(3)`，播放进度持续推进（`0 -> 18347 -> 27370 -> 42146 ms`）；锁屏状态下 `pause`/`play` 命令实测正常切换 `PLAYING(3) -> PAUSED(2) -> PLAYING(3)`。

---

## 2. 自动化测试汇总

| 测试套件 | 命令 | 实测结果 |
| :--- | :--- | :--- |
| Rust 核心与服务 | `cargo test --workspace` | **103 passed / 0 failed**（`biliwave-core` 69 + `biliwave-server` 34，覆盖 38 路由、令牌鉴权、CORS、Range 206、静默缓存与优雅关闭） |
| Windows Tauri 桌面壳 | `cargo test`（`desktop/src-tauri`） | **14 passed / 0 failed**（含本机 Windows DPAPI 加密/清零/持久化、托盘关闭状态、快捷键与 Token 脱敏） |
| Android UniFFI 桥接 | `cargo test`（`crates/biliwave-ffi`） | **3 passed / 0 failed**（含凭据内存隔离与导出脱敏） |
| Android JVM 单测 | `.\gradlew.bat :app:testDebugUnitTest --no-daemon` | **15 passed / 0 failed**（曲库脱敏、分享链接解析、队列/裁剪、Keystore AES-GCM） |
| Python 基线契约 | `pytest -q tests/contract` | **15 passed / 0 failed**（38 路由快照与 `library.json` v1 兼容） |
| 前端语法检查 | `node --check web/app.js` | 退出码 0 |
| Windows 干净环境门禁 | `.\scripts\verify_windows.ps1` | **PASS**（便携 + 安装双模式、无 Python、零残留进程） |

---

## 3. 已知限制与后续项

1. Android Release APK 当前使用测试签名（可直接侧载安装测试）；正式对外上架渠道前需配置独立发布 Keystore 签名。
2. Windows `.exe` / NSIS 安装包尚未配置商业代码签名证书，首次在陌生机器运行可能触发 SmartScreen 提示（已附 `dist/SHA256SUMS.txt` 供校验）。
3. 本轮未进行物理安卓真机实测（按维护者要求以 `biliwave_avd` 模拟器完成全链路验收）。
