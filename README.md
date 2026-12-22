# BiliWave

> 把 Bilibili 变成你的专属 Apple Music 液态玻璃桌面音乐播放器。

![License: MIT](https://img.shields.io/badge/License-MIT-ff2d55.svg)
![Platform: Windows](https://img.shields.io/badge/Platform-Windows-0078d4.svg)
![Python: 3.10+](https://img.shields.io/badge/Python-3.10%2B-3776ab.svg)
![Roadmap: Windows EXE + Android](https://img.shields.io/badge/Roadmap-Windows%20EXE%20%2B%20Android-0b4fa1.svg)

> **二次开发说明（v2.0.0 路线 B 已落地）**：本仓库已完成基于**共享 Rust 核心（`crates/biliwave-core`）**的双端重构：
> - **Windows 独立桌面端**（`desktop/`，Tauri v2 + WebView2 + 进程内 `axum` 服务）：免装 Python、双击 `.exe` 直接运行，支持系统托盘、单实例唤起、Windows DPAPI 凭据加密与便携/安装双模式（实测 NSIS 安装包 **2.57 MB**、绿色便携版 **3.19 MB**、冷启动 **305 ms**）。
> - **Android 原生端**（`android/`，Kotlin + Jetpack Compose + AndroidX Media3 + `crates/biliwave-ffi` UniFFI）：复用同一套 Rust 核心，支持前台服务息屏保活与锁屏播控（Release APK 实测 **17.73 MB**，已通过 Android 15 模拟器验收）。
> - 原 v1.0.0 `server.py` 与 `launcher.cs` 仍保留作为只读基线；详细计划与验收实测见 [规划方案](doc/plan/2026-12-21-desktop-exe-plan.md) 与 [交付验收记录](doc/changes/2026-12-22-route-b-v2-delivery.md)。

## 为什么做 BiliWave？

B 站其实是全网最庞大的宝藏曲库——术力口、二创翻唱、游戏原声、直播切片、原创 AI 音乐应有尽有。但直接用网页听歌既吃内存又不好建歌单，还经常被片头开场白和片尾「一键三连」打断。

**BiliWave** 专为「用 B 站听音乐」而生：

- **Apple Music 液态玻璃视觉 & 内置无水印 MV 舞台**：全高透明侧栏、16:9 原生艺术卡、底部悬浮玻璃岛与全屏上滑沉浸舞台；支持**一键原地播放原视频 MV**（双流毫秒锁相同步、零弹幕、支持双击展开剧场大屏），以及动态封面极光取色与黑胶模式。
- **B 站同款 `Hi-Res无损` 开关 & 清晰度/码率菜单**：底部播放栏对称集成 `Hi-Res无损`（仅在存在无损流时点亮）与向上弹出清晰度菜单（支持 `4K / 1080P 60帧 / 1080P 高码率` 切换，标注低清晰度压音质提示）。
- **Apple 风格大字滚动双语歌词**：自动匹配 B 站内嵌 CC 字幕或全网 LRC 歌词（含译文），支持点击歌词跳转、±0.5s 同步微调与手动换词。
- **B 站官方扫码登录 & 一键搬运收藏夹**：扫码后不仅解锁大会员 2980k Hi-Res FLAC 与个性化推荐，还支持一键读取并导入你的 B 站收藏夹为歌单。
- **同步 B 站音乐推荐频道 & 精选 UP 聚合**：内置「精选 UP 聚合」「为你推荐」「Hi-Res」「翻唱」「歌单」纯净发现页，自动过滤短视频整活；支持添加任意音乐 UP 主主页链接并在搜歌时置顶优先展示。
- **智能洗歌名 & 合集拆单曲**：一键从《海屿你》等花哨 B 站标题中提取纯净歌名/歌手；长合集支持按官方章节或简介时间轴一键拆成多首独立单曲；每首歌支持行内改名与「掐头去尾」。
- **系统级媒体键联动**：接入 Windows Media Session，直接响应键盘多媒体快捷键、耳机按键与系统锁屏切歌卡片。
- **边播边静默离线缓存**：首次播放流式秒开并支持进度条毫秒拖拽，同时后台静默缓存纯音频到本地；支持拖拽 `.mp3 / .flac / .wav / .m4a / .ogg` 混播。

## 快速开始

### 方式一：Windows 独立桌面应用（v2.0.0，推荐 · 免装 Python）

1. **构建安装包与绿色便携版**：
   ```powershell
   .\scripts\build_windows.ps1
   ```
   构建产物位于 `dist/`：
   - `BiliWave_2.0.0_x64-setup.exe`（NSIS 安装包，数据存入 `%APPDATA%\BiliWave` 与 `%LOCALAPPDATA%\BiliWave\cache`）
   - `BiliWave_2.0.0_x64-portable.zip`（绿色便携版，内置 `portable.flag`，数据就地存入 `./data`，解压即双击 `BiliWave.exe`）
2. **无 Python 干净环境验收**：
   ```powershell
   .\scripts\verify_windows.ps1
   ```

### 方式二：Android 原生客户端（v2.0.0 · 复用 Rust 核心）

```powershell
# 1. 交叉编译 Rust UniFFI 核心到 android/app/src/main/jniLibs
cd crates/biliwave-ffi
cargo ndk -t arm64-v8a -t x86_64 -o ..\..\android\app\src\main\jniLibs build --release

# 2. 运行 Android 单元测试并构建 APK
cd ..\..\android
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease --no-daemon
```

### 方式三：旧版 Python 基线运行（v1.0.0 兼容参考）

> 原 `server.py` 与 `launcher.cs` 保持只读兼容，仍可通过 `run.bat` 或 `python server.py`（访问 `http://127.0.0.1:18790`）运行。

## 二次开发路线与文档

本分支采用 **路线 B（共享 Rust 核心 + 端原生轻壳）**，现已全部完成验收：

- **Phase 0（已完成）**：确认全部架构决策，落地 `AGENTS.md`、`GLOSSARY.md`、`doc/adr/ADR-001~004.md`、Cargo Workspace 与 `server.py` 38 路由契约基线测试
- **Phase 1（已完成）**：完成 `crates/biliwave-core`（69 单测）与 `crates/biliwave-server`（34 测，38 路由契约、令牌鉴权、CORS 收紧、Range-206 代理与静默缓存、优雅关闭）
- **Phase 2–3（已完成）**：完成 Windows Tauri v2 桌面壳集成（DPAPI 凭据加密、系统托盘、单实例、无 Python 干净环境双模式验收，NSIS **2.57 MB** / 便携版 **3.19 MB**）
- **Phase 4–5（已完成）**：完成 `crates/biliwave-ffi`（UniFFI）交叉编译与 Android Compose + Media3 原生端（Release APK **17.73 MB**，Android 15 模拟器息屏保活与锁屏播控验收通过）

相关文档：
- 文档总览：[doc/README.md](doc/README.md)
- 桌面化与安卓端详细计划方案：[doc/plan/2026-12-21-desktop-exe-plan.md](doc/plan/2026-12-21-desktop-exe-plan.md)
- 实施与实测交付记录：[doc/changes/2026-12-22-route-b-v2-delivery.md](doc/changes/2026-12-22-route-b-v2-delivery.md)
- 架构决策记录：[doc/adr/ADR-001~004](doc/adr/ADR-001-route-b-shared-rust-core.md)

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

## 开源协议

本项目基于 [MIT License](LICENSE) 开源，仅供个人学习与本地听歌使用，请尊重创作者与平台版权。
