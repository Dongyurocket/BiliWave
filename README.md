# BiliWave

面向 Windows、macOS 与 Android 的跨平台 Bilibili 音乐播放器，基于共享 Rust 核心与端原生外壳构建。

平台：Windows / macOS / Android · 核心：Rust · 协议：[MIT](LICENSE) · 下载：[GitHub Releases](https://github.com/Dongyurocket/BiliWave/releases)

## 下载与使用

前往 [GitHub Releases](https://github.com/Dongyurocket/BiliWave/releases) 下载对应平台的最新版本：

| 发行包 | 适用场景 | 数据目录 |
| :--- | :--- | :--- |
| Windows 安装版（`x64-setup.exe`） | 日常桌面使用，免装 Python | `%APPDATA%\BiliWave`（缓存位于 `%LOCALAPPDATA%\BiliWave\cache`） |
| Windows 便携版（`x64-portable.zip`） | 解压即用，内置 `portable.flag` | 程序同级 `./data` |
| macOS Apple Silicon（`macos-aarch64.dmg`） | Apple Silicon（M 系列芯片），macOS 12.0+ | `~/Library/Application Support/BiliWave`（缓存位于 `~/Library/Caches/BiliWave/cache`；`.app` 同级放置 `portable.flag` 启用 `./data` 便携模式） |
| macOS Intel（`macos-x64.dmg`） | Intel Mac，macOS 12.0+ | 同上 |
| Android 客户端（`android-arm64.apk`） | Android `arm64-v8a` 设备 | 应用私有目录（支持导入/导出 `library.json`） |

> macOS 首次打开提示（Gatekeeper）：开源版本默认采用 ad-hoc 签名（未经过 Apple 公证）。将 `BiliWave.app` 拖入「应用程序」后，如首次打开提示「已损坏」或「无法验证开发者」，请在终端执行一次放行命令即可正常启动：
> ```bash
> xattr -dr com.apple.quarantine /Applications/BiliWave.app
> ```

> Android 升级提示：自 `v2.1.0` 起启用正式 Release Keystore 签名；从 `v2.0.x` 升级前请先在设置中导出 `library.json` 备份，卸载旧版并安装新版后导入恢复。

## 核心特性

- **B 站高音质音视频与 MV**：支持大会员 Hi-Res 无损音频、清晰度与码率切换，以及内置无水印原视频 MV 同屏播放。
- **曲库 / 歌单 / 播放队列与 4 态真洗牌**：清晰分离三层列表，支持列表循环、Fisher-Yates 真洗牌、单曲循环、顺序播完停止与歌单默认模式。
- **多源双语歌词**：自动匹配 B 站 CC 字幕与 LRC 歌词，支持点击跳转、±0.5s 偏移微调、手动换词与自定义粘贴。
- **订阅合集 / 收藏夹整套导入与批量解析**：支持官方扫码登录、「我追的合集 / 收藏夹」分类筛选与一键整套导入、批量勾选多合集导入、空间合集 / 系列与多行链接批量解析、单视频所属 `ugc_season` 合集一键切换、合集章节拆单曲、本地音频混播与边播边缓存。
- **系统级后台与锁屏播控**：Windows 集成 SMTC、系统托盘与全局快捷键；macOS 提供原生中文应用菜单、Dock 重开与菜单栏托盘；Android 集成 Media3 前台通知与蓝牙媒体控制。
- **客户端检查更新**：支持自动静默检查与手动检测 GitHub Releases 新版本，下载经 SHA-256 校验后引导升级（Windows 拉起安装器 / 便携目录，macOS 自动挂载 `.dmg` 或 Finder 定位，Android 拉起系统安装器）。

## 项目结构

| 目录 | 职责 |
| :--- | :--- |
| `crates/biliwave-core` | 三端共享的纯 Rust 核心（WBI 签名、B 站解析、歌词、曲库、缓存、凭据抽象、更新校验） |
| `crates/biliwave-server` | 桌面端（Windows / macOS）进程内本地 HTTP 服务（`axum`，兼容 v1 38 条路由、令牌鉴权与 CORS/SSRF 防护） |
| `crates/biliwave-ffi` | UniFFI 跨语言桥接层，供 Android Kotlin 复用 `biliwave-core` |
| `desktop/` | Windows 与 macOS Tauri v2 桌面壳（独立 Cargo Workspace，DPAPI / macOS AEAD+Keychain 加密、原生菜单、系统托盘、单实例、更新命令） |
| `web/` | 桌面端 Web 前端界面与播放队列引擎（兼容 WebView2 与 WKWebView） |
| `android/` | Kotlin + Jetpack Compose + Media3 原生 Android 客户端 |

## 从源码构建与检查

```powershell
# Windows / 通用检查（PowerShell）
.\scripts\build_windows.ps1   # 构建 Windows 安装包与便携版至 dist/
.\scripts\build_android.ps1   # 交叉编译 FFI .so、运行单测并构建 Android APK
cargo test --workspace        # 运行 Rust 根 Workspace 单元测试
.\scripts\check_versions.ps1  # 校验全仓版本号一致性
```

```bash
# macOS（需 macOS 12.0+、Xcode Command Line Tools、Rust 与 Node.js 20）
./scripts/build_macos.sh                              # 自动按本机架构构建 .app 与 .dmg 至 dist/
./scripts/build_macos.sh --target aarch64-apple-darwin # 指定构建 Apple Silicon DMG
./scripts/build_macos.sh --target x86_64-apple-darwin  # 指定构建 Intel DMG
```

> 仓库为纯 Rust + Kotlin + Web 结构，零 Python 依赖；38 条路由契约与 `library.json` v1 默认结构由 `crates/biliwave-server/tests/fixtures/routes_snapshot.json` 与 `cargo test --workspace` 持续守护。

## 桌面快捷键

| 快捷键 | 功能 |
| :--- | :--- |
| `Space` | 播放 / 暂停 |
| `←` / `→` | 快退 / 快进 5 秒 |
| `Alt + ←` / `Alt + →`（macOS：`Option + ← / →`） | 上一首 / 下一首 |
| `↑` / `↓` | 增大 / 减小音量 |
| `F` | 切换沉浸播放舞台 |
| `M` | 静音切换 |
| `Ctrl + V`（macOS：`⌘ + V`） | 全局粘贴 B 站链接直接导入播放 |

## 文档导航

- [doc/README.md](doc/README.md) — 现行规范、架构决策（ADR）与规划文档索引
- [CHANGELOG.md](CHANGELOG.md) — 版本变更记录
- [GLOSSARY.md](GLOSSARY.md) — 领域术语表
- [AGENTS.md](AGENTS.md) — 面向 AI 协作者的仓库边界与检查命令

## 致谢与开源协议

- **原作者**：本项目基于 **sunyiming122-ai**（B 站：[极其极其极其Cat](https://space.bilibili.com/512412890)）的 BiliWave v1.0.0 重构与演进。
- **当前维护者**：v2.0+ 跨平台版本由 [@Dongyurocket](https://github.com/Dongyurocket) 在 [Dongyurocket/BiliWave](https://github.com/Dongyurocket/BiliWave) 维护；问题反馈与功能建议请提交至 [GitHub Issues](https://github.com/Dongyurocket/BiliWave/issues)。
- **社区贡献者**：感谢 [@Rothchildd](https://github.com/Rothchildd)（[#1](https://github.com/Dongyurocket/BiliWave/pull/1)）修复桌面端媒体流中断重试后播放位置重置回起点的问题，并补充离线自动化回归测试。
- **开源协议**：基于 [MIT License](LICENSE) 开源，完整版权与第三方声明见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。仅供个人学习与本地听歌使用，请尊重创作者版权。
