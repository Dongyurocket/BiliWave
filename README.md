# BiliWave

> 把 Bilibili 变成你的专属 Apple Music 液态玻璃跨平台音乐播放器。

![Platform: Windows | Android](https://img.shields.io/badge/Platform-Windows%20%7C%20Android-0078d4.svg)
![Core: Rust](https://img.shields.io/badge/Core-Rust-dea584.svg)
![License: MIT](https://img.shields.io/badge/License-MIT-ff2d55.svg)
![Release: v2.1.0](https://img.shields.io/badge/Release-v2.1.0-0b4fa1.svg)

> **致谢与二次开发说明（v2.1.0 路线 B 跨平台重构）**：本项目基于原作者 **sunyiming122-ai**（B 站：[极其极其极其Cat](https://space.bilibili.com/512412890)）的 **BiliWave v1.0.0** 持续维护与重构，当前由 [@Dongyurocket](https://github.com/Dongyurocket) 在 [Dongyurocket/BiliWave](https://github.com/Dongyurocket/BiliWave) 维护，已完成基于**共享 Rust 核心（`crates/biliwave-core`）**的双端重构与全端新版品牌图标升级：
> - **Windows 独立桌面端**（`desktop/`，Tauri v2 + WebView2 + 进程内 `axum` 服务）：免装 Python、双击 `.exe` 直接运行，支持系统托盘（含动态曲目状态与关闭行为持久化）、单实例唤起、Windows DPAPI 凭据加密、新版品牌应用图标与便携/安装双模式（v2.1.0 实测 NSIS 安装包 **2.74 MB**、绿色便携版 **3.37 MB**）。
> - **Android 原生端**（`android/`，Kotlin + Jetpack Compose + AndroidX Media3 + `crates/biliwave-ffi` UniFFI）：复用同一套 Rust 核心，支持全在线队列后台/锁屏/蓝牙连播、Media3 `SimpleCache` 边播边缓存、高清防盗链封面与锁屏封面、新版自适应与 Android 13+ 单色图标（v2.1.0 正式签名 + R8 压缩 Release APK 实测 **8.27 MB**，较 v2.0.1 的 17.97 MB 缩减超 53%）。
> - **v1 基线归档策略**：根目录保留原 v1.0.0 只读 `server.py` 作为 38 路由与 `library.json` v1 契约对照基线；旧版预编译 `BiliWave.exe` 已移除，其余 v1 遗留脚本（`launcher.cs`、`build_exe.bat`、`run.bat`）已归档至 `legacy/`。详细计划、变更与验收实测见 [规划方案](doc/plan/2026-12-21-desktop-exe-plan.md)、[全端架构与体验改进计划](doc/plan/2026-12-22-architecture-ux-attribution-improvement-plan.md)、[更新日志](CHANGELOG.md) 与 [交付验收记录](doc/changes/2026-12-22-route-b-v2-delivery.md)。

## 为什么做 BiliWave？

B 站其实是全网最庞大的宝藏曲库——术力口、二创翻唱、游戏原声、直播切片、原创 AI 音乐应有尽有。但直接用网页听歌既吃内存又不好建歌单，还经常被片头开场白和片尾「一键三连」打断。

**BiliWave** 专为「用 B 站听音乐」而生：

- **Apple Music 液态玻璃视觉 & 内置无水印 MV 舞台**：全高透明侧栏、16:9 原生艺术卡、底部悬浮玻璃岛与全屏上滑沉浸舞台；支持**一键原地播放原视频 MV**（双流毫秒锁相同步、零弹幕、支持双击展开剧场大屏），以及动态封面极光取色、黑胶模式与全新统一品牌图标。
- **B 站同款 `Hi-Res无损` 开关 & 清晰度/码率菜单**：底部播放栏对称集成 `Hi-Res无损`（仅在存在无损流时点亮）与向上弹出清晰度菜单（支持 `4K / 1080P 60帧 / 1080P 高码率` 切换，标注低清晰度压音质提示）。
- **Apple 风格大字滚动双语歌词**：自动匹配 B 站内嵌 CC 字幕或全网 LRC 歌词（含译文），支持点击歌词跳转、±0.5s 同步微调、手动换词、自贴歌词与词源重置。
- **B 站官方扫码登录 & 一键搬运收藏夹**：扫码后不仅解锁大会员 2980k Hi-Res FLAC 与个性化推荐，还支持一键读取并导入你的 B 站收藏夹为歌单。
- **同步 B 站音乐推荐频道 & 精选 UP 聚合**：内置「精选 UP 聚合」「为你推荐」「Hi-Res」「翻唱」「歌单」纯净发现页，自动过滤短视频整活；支持添加任意音乐 UP 主主页链接并在搜歌时置顶优先展示。
- **智能洗歌名 & 合集拆单曲**：一键从《海屿你》等花哨 B 站标题中提取纯净歌名/歌手；长合集支持按官方章节或简介时间轴一键拆成多首独立单曲；每首歌支持行内改名与「掐头去尾」。
- **系统级媒体键联动**：Windows 接入 SMTC / 全局快捷键，Android 接入 Media3 `MediaSessionService` 前台通知与蓝牙 AVRCP，直接响应键盘多媒体快捷键、耳机按键与锁屏切歌卡片。
- **边播边静默离线缓存**：首次播放流式秒开并支持进度条毫秒拖拽，同时后台静默缓存纯音频到本地；支持拖拽或导入 `.mp3 / .flac / .wav / .m4a / .ogg` 混播。

## 快速开始

### 方式一：Windows 独立桌面应用（v2.1.0，推荐 · 免装 Python）

1. **构建安装包与绿色便携版**（随包附带 `LICENSE` 与 `NOTICE`）：
   ```powershell
   .\scripts\build_windows.ps1
   ```
   构建产物位于 `dist/`：
   - `BiliWave_2.1.0_x64-setup.exe`（NSIS 安装包，实测 **2.74 MB**，数据存入 `%APPDATA%\BiliWave` 与 `%LOCALAPPDATA%\BiliWave\cache`）
   - `BiliWave_2.1.0_x64-portable.zip`（绿色便携版，实测 **3.37 MB**，内置 `portable.flag`，数据就地存入 `./data`，解压即双击 `BiliWave.exe`）
2. **无 Python 干净环境验收**：
   ```powershell
   .\scripts\verify_windows.ps1
   ```

### 方式二：Android 原生客户端（v2.1.0 · 复用 Rust 核心）

> **升级提示**：Android 自 `v2.1.0` 起采用正式 Release Keystore 签名与 R8 混淆压缩（`BiliWave_2.1.0_android-arm64.apk`，实测 **8.27 MB**）。从 `v2.0.x` 升级前，请先在应用「设置」中导出 `library.json` 备份并卸载旧版，安装 `v2.1.0` 后再导入恢复。

使用一键打包脚本（自动交叉编译 `crates/biliwave-ffi` `.so`、执行 JVM 单测与 APK 构建）：

```powershell
.\scripts\build_android.ps1
```

也可分步手动执行：

```powershell
# 1. 交叉编译 Rust UniFFI 核心到 android/app/src/main/jniLibs
cargo ndk --manifest-path crates/biliwave-ffi/Cargo.toml -t arm64-v8a -t x86_64 -o android/app/src/main/jniLibs build --release

# 2. 运行 Android 单元测试、Lint 与构建 APK（正式发布需配置 Release Keystore）
cd android
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon
```

### 方式三：旧版 Python 基线运行（v1.0.0 只读契约对照）

> 根目录 `server.py` 保持只读作为 38 路由契约基线，其余 v1 遗留脚本（`launcher.cs`、`build_exe.bat`、`run.bat`）已归档至 `legacy/`。如需运行旧版基线，可执行 `python server.py`（访问 `http://127.0.0.1:18790`）或使用 `legacy/run.bat`。

## 架构路线与文档

本项目采用 **路线 B（共享 Rust 核心 + 端原生轻壳）**，核心重构与多轮架构/合规/双端体验升级已收口：

- **共享核心与本地服务**：`crates/biliwave-core`（WBI 签名、B 站解析、多源歌词、原子曲库存储、真 LRU 缓存、凭据接缝）、`crates/biliwave-server`（进程内 `axum` 38 路由、令牌鉴权、CORS/SSRF 防护、Range-206 代理）与 `crates/biliwave-ffi`（UniFFI 桥接）均已并入根 Cargo Workspace。
- **Windows 独立桌面端**：`desktop/` Tauri v2 壳集成 DPAPI 凭据加密、动态系统托盘、单实例、全局快捷键与液态玻璃前端，提供 NSIS 安装包（**2.74 MB**）与绿色便携版（**3.37 MB**）。
- **Android 原生端**：`android/` Compose + Media3 原生端实现全在线队列后台/锁屏连播、Media3 `SimpleCache` 离线缓存、Coil 封面加载、Keystore 凭据自愈与 R8 混淆压缩（v2.1.0 正式签名 APK **8.27 MB**）。
- **质量门禁**：全仓版本单一真相源校验（`scripts/check_versions.ps1`）、Python vs Rust 双跑契约回归（`pytest -q tests/contract --target=python|rust`）与 GitHub Actions CI/Release 流水线。

相关文档：
- 文档总览：[doc/README.md](doc/README.md)
- 更新日志：[CHANGELOG.md](CHANGELOG.md)
- 领域术语表：[GLOSSARY.md](GLOSSARY.md)
- 桌面化与安卓端初始规划：[doc/plan/2026-12-21-desktop-exe-plan.md](doc/plan/2026-12-21-desktop-exe-plan.md)
- 全端架构、交互体验与开源合规改进计划：[doc/plan/2026-12-22-architecture-ux-attribution-improvement-plan.md](doc/plan/2026-12-22-architecture-ux-attribution-improvement-plan.md)
- v2 实施与实测交付记录：[doc/changes/2026-12-22-route-b-v2-delivery.md](doc/changes/2026-12-22-route-b-v2-delivery.md)
- 架构决策记录：[ADR-001](doc/adr/ADR-001-route-b-shared-rust-core.md) · [ADR-002](doc/adr/ADR-002-api-and-library-contract-compatibility.md) · [ADR-003](doc/adr/ADR-003-local-security-and-credential-seam.md) · [ADR-004](doc/adr/ADR-004-data-dirs-and-packaging-policy.md)

## 快捷键

| 快捷键 | 功能 |
| :--- | :--- |
| `Space` | 播放 / 暂停 |
| `←` / `→` | 快退 / 快进 5 秒 |
| `Alt + ←` / `Alt + →` | 上一首 / 下一首 |
| `↑` / `↓` | 增大 / 减小音量 |
| `F` | 切换「沉浸播放舞台」 |
| `M` | 静音切换 |
| `Ctrl + V` | 全局粘贴 B 站链接直接导入播放 |

## 致谢与维护说明

- **原作者致谢**：本项目基于 **BiliWave v1.0.0** 进行跨平台二次开发与架构重构，衷心感谢原作者 **sunyiming122-ai**（B 站：[极其极其极其Cat](https://space.bilibili.com/512412890)）创造了出色的 Apple 液态玻璃交互体验与原版前端及解析设计。
- **当前维护者**：v2.0+ 共享 Rust 业务核心（`biliwave-core`）、Windows 独立桌面端（Tauri v2）及 Android 原生客户端（Jetpack Compose + Media3）由 [@Dongyurocket](https://github.com/Dongyurocket) 在 [Dongyurocket/BiliWave](https://github.com/Dongyurocket/BiliWave) 持续维护。
- **问题反馈**：使用 v2.x Windows 或 Android 版本遇到的问题与功能建议，请前往 [GitHub Issues](https://github.com/Dongyurocket/BiliWave/issues) 反馈，请勿就二开重构版本问题打扰原作者。

## 开源协议

本项目严格延续原项目开源授权，基于 [MIT License](LICENSE) 开源（完整版权与致谢声明见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)）。仅供个人学习与本地听歌使用，请尊重音乐创作者与平台版权。
