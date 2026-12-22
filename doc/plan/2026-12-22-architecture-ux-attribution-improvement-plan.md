# BiliWave 全端架构、单端交互体验、视觉外观与开源署名合规改进计划

- **状态**：方案已确认（DEC-01~DEC-07 全部按推荐方案执行），**Batch 0–Batch 5 及方案 A 全端品牌图标已全部验收通过**（改动保留在工作区待维护者审查提交）
- **审阅日期**：`2026-12-22`
- **基准提交**：`740d3d4`（对照初始开源基线 `f6492fa` / `v1.0.0`）
- **适用仓库**：[`Dongyurocket/BiliWave`](https://github.com/Dongyurocket/BiliWave)（路线 B 跨平台重构：共享 Rust 核心 `biliwave-core` + Windows Tauri v2 桌面端 + Android 原生客户端）
- **审阅范围与核心诉求**：
  1. **架构与功能全面诊断**：深度审阅 `crates/biliwave-core`、`crates/biliwave-server`、`crates/biliwave-ffi`、`server.py` 契约基线、`desktop/`、`web/`、`android/` 及构建/测试/文档体系。
  2. **开源许可证与署名合规**：严格延续原项目 **MIT License**，明确致谢原作者（`sunyiming122-ai` / B 站 `极其极其极其Cat`），并规范补充当前维护者 GitHub 署名（`Dongyurocket` / `https://github.com/Dongyurocket/BiliWave`）与各端分发合规载体。
  3. **各版本单端内部深度审阅**：聚焦每个版本自身的交互能力、交互逻辑、代码架构、视觉外观、响应式与系统级原生体验（不涉及多端跨设备通信或同步）。

---

## 1. 全局总览与架构诊断视图

### 1.1 执行摘要

BiliWave v2.0/v2.0.1 采用**路线 B**（共享纯 Rust 业务核心 + Windows Tauri v2 + Android Kotlin/Compose/Media3）已完成全端可用原型交付，整体技术方向扎实：
- `biliwave-core` 保持平台无关，核心依赖纯用 `rustls-tls`（零 OpenSSL / `native-tls`）；
- `SessionToken` 常量时间比对与脱敏、`LibraryStore` 未知字段 `#[serde(flatten)]` 兼容、`biliwave-ffi` 真机 `.so` 链路、Android Keystore AES-GCM 与 ZXing 矢量扫码均已跑通；
- 仓库全部内部 Markdown 链接零断链，v1 只读基线 `server.py` 保持完整。

但经过代码级只读深审，项目从「可运行重构原型」迈向「可长期公开发布的高品质独立双端音乐软件」，仍有五大核心问题集群需要系统治理：

1. **开源合规与权属缺口（P0 法律/社区风险）**：NSIS 安装包、便携 ZIP、Android APK 均未随附 `LICENSE` 文本（违反 MIT 携带通知条款）；Windows 产物 PE 版权/发行商属性缺失；Web 侧栏仍 100% 硬编码原作者联系方式且未署名 `Dongyurocket`，易将 v2 故障反馈误导至原作者；Android 端完全缺少「关于 BiliWave」与协议展示。
2. **安全边界与数据丢失隐患（P0 阻断）**：Windows 外链打开使用 `cmd /C start` 存在命令注入与 `&` 截断；`/api/img_proxy` 移除 `.hdslb.com` 白名单导致 SSRF / OOM / 同源 XSS；`LibraryStore::load_or_init` 静默回退空库叠加退出无条件落盘，存在永久清空用户曲库风险；拆章共享 `cacheKey` 存在“删单章毁共享缓存 + 后台重复下载 N 份”双向缺陷；`local_path` 缺乏目录边界校验。
3. **Windows 桌面壳与 Web 前端交互/跨源缺陷（P0–P1）**：托盘最小化设置未持久化；动态开启「声波频谱/音量均衡」在 `tauri.localhost` → `127.0.0.1` 跨源场景触发 Web Audio 静音；无歌词态主推必报 501 的 AI 听写按钮；快切歌/清晰度热切/MV 同步竞态；2,600 行单文件巨石架构伴随高频全量 DOM 重建与 60fps 永久空转 rAF；`960×640` 最小窗口下底部 Dock 与沉浸页溢出遮挡。
4. **Android 原生端核心断层与实测阻断故障（P0–P1）**：**真机实测 `P0-0` 阻断故障**（搜索/发现/收藏夹导入的 `cid == 0` 曲目直接播歌必报 `音频流解析失败：detail=上游请求失败：请求错误`，并伴随虚假 `Hi-Res` 徽章与全 App `detail=` 原始异常泄露）；此外仅将当前单曲推入 ExoPlayer 且 `repeatMode = REPEAT_MODE_ALL`，导致纯 B 站在线队列播完单曲循环、锁屏/蓝牙切歌失效；`BiliWaveFfiCore` 归属 `ViewModel` 引发主线程冷启动阻塞、Rust Runtime 泄漏与重进状态割裂；流 URL 过期无自动刷新；「边播边缓存」为空壳；裁剪坐标双重叠加；全端无封面/头像加载、无返回手势拦截、缺多项桌面端已具备的单端闭环能力。
5. **工程发布与质量门禁短板（P0–P1）**：Android Release APK 仍用 `debug` 签名且未启用 R8；全仓版本号在 `1.0.0` / `2.0.0` / `2.0.1` 间漂移（本地 `.so` 仍停留 `2.0.0`）；根目录仍被 Git 跟踪旧版依赖 Python 的 `BiliWave.exe`；缺少 Android 自动化打包脚本、GitHub Actions CI/CD 与 Python vs Rust 双跑契约回归测试。

### 1.2 各版本 / 模块 × P0 / P1 / P2 问题统计矩阵

下表严格对应本文第 1.5 节与第 2–6 章逐条编号收录的全部问题项（共 **57 条分模块/专项发现**，其中交叉重叠与上下游联动部分已在 §1.4 归并为 **9 组跨模块共性根因**，避免重复施工）：

| 模块 / 审阅维度 | 编号前缀 | P0（阻断/高危） | P1（重要缺陷） | P2（优化打磨） | 合计 | 主要对应章节 |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| 用户真机实测阻断故障（跨 Core/FFI/Android） | `P0-0` | 1 | 0 | 0 | **1** | §1.5、§3.2、§5.2 |
| 共享核心、本地服务、FFI 与契约基线 | `C-*` | 4 | 6 | 4 | **14** | 第 3 章、§6.2 |
| Windows Tauri v2 桌面壳 | `D-*` | 1 | 2 | 1 | **4** | §4.1 |
| Web 前端交互逻辑与代码架构 | `W-*` | 3 | 5 | 1 | **9** | §4.2 |
| Web UI 外观、响应式与无障碍 | `U-*` | 0 | 2 | 1 | **3** | §4.3 |
| v1 Python 基线与 v2 并存治理 | `L-*` | 0 | 1 | 1 | **2** | §4.4 |
| Android 原生端（Compose + Media3） | `A-*` | 3 | 7 | 2 | **12** | 第 5 章 |
| 开源合规、工程发布与文档体系 | `G-*` | 2 | 6 | 4 | **12** | 第 2 章、第 6 章 |
| **合计（分模块及专项条目）** | — | **14** | **29** | **14** | **57** | — |

> **计数说明**：`P0-0` 为 Android 真机现场复现的跨层阻断诊断卡（直接实证 `C-P1-5` `cid == 0` 断层、`UniffiCoreGateway` `detail=` 泄露与 `PlaybackController` 虚假 `Hi-Res` 徽章，实施时提升至 Batch 0 紧急热修）；`G-P1-6`（`web/index.html:514` DPAPI 文案）与 `W-03` 子项、`G-P1-2`（旧版 `BiliWave.exe`）与 `L-01` 子项、`G-P1-1`（版本号漂移）与 `C-P1-6` / `L-01` 子项均在 §1.4 与各章内部双向交叉引用，确保验收不漏项、实施不重复改同一文件。

### 1.3 架构现状与问题分布总图

```mermaid
flowchart TB
    subgraph GOV["开源合规、工程发布与文档体系 (G-P0×2 / G-P1×6 / G-P2×4)"]
        G1["MIT 分发与署名缺口 (G-P0-1): LICENSE/NOTICE 未随包, PE 版权空"]
        G2["Release 签名与 CI 缺失 (G-P0-2 / G-P1-3): Android debug 签名, 无 CI"]
        G3["版本号漂移与旧版残留 (G-P1-1 / G-P1-2): 1.0.0/2.0.0/2.0.1 混杂, 根目录旧 exe"]
        G4["文档滞后与卫生 (G-P1-4~6 / G-P2-1~4): README/AGENTS/GLOSSARY 未收口"]
    end

    subgraph CORE["共享 Rust 业务核心 crates/biliwave-core (C-P0-3~4 / C-P1-1~3 / C-P2-2)"]
        C_LIB["LibraryStore (C-P0-3 / C-P1-1): 损坏静默空库 + local_path 越界"]
        C_CACHE["CacheManager (C-P0-4 / C-P1-3): 拆章 cacheKey 缺陷 + FIFO 非 LRU"]
        C_NET["BiliClient & Lyrics (C-P1-2 / C-P2-2): WBI/403 无自愈 + 串行聚合 + 搜词阻塞"]
    end

    subgraph WIN["Windows 桌面端 (desktop/ + web/)"]
        SRV["biliwave-server (C-P0-1~2 / C-P1-4,6 / C-P2-1,3): cmd 注入, img_proxy SSRF, 锁内 fsync"]
        SHELL["Tauri v2 桌面壳 (D-01~04): 托盘配置不落盘, 静默闪退, 无 yt-dlp 配置位"]
        WEB["Web 前端与 UI (W-01~09 / U-01~03 / L-01~02): 切歌竞态, 跨源静音, 2600行巨石, 960x640 溢出"]
    end

    subgraph AND["Android 原生端 (crates/biliwave-ffi + android/)"]
        FFI["biliwave-ffi (P0-0 / C-P1-5): cid==0 实测必败, detail= 泄露, 同步 block_on, 单一 FfiError"]
        PLAY["Media3 播放与缓存 (A-01,03,04,05): 单曲循环/锁屏失效, 403 不刷新, 裁剪偏移, 缓存空壳"]
        APPUI["Lifecycle & Compose UI (A-02,06~12): VM 持有 Core 泄漏, 无封面, 无返回拦截, 无关于页"]
    end

    CORE --> SRV
    CORE --> FFI
    SRV --> SHELL
    SHELL --> WEB
    FFI --> PLAY
    PLAY --> APPUI
    GOV -.->|"合规/版本/构建门禁"| WIN
    GOV -.->|"合规/签名/版本门禁"| AND
    GOV -.->|"契约双跑测试 (C-P2-4)"| SRV
```

### 1.4 跨模块共性根因整合表

以下 9 组问题同时跨越多个端或代码层，实施时应以「单一根因、全链路协同修复」为原则推进：

| 根因序号 | 共性根因 | 关联条目 | 影响面 | 协同治理策略 |
| :---: | :--- | :--- | :--- | :--- |
| **R-01** | **Windows 外链与子进程走 `cmd /C`** | `C-P0-1`、`L-02`、`C-P2-3` | 桌面端外链 `&` 截断与命令注入；`.bat`/`.cmd` `yt-dlp` 注入与挂起 | 后端移除 `cmd /C start` 改 Win32 `ShellExecuteW`；桌面壳优先调用已授权的 `tauri-plugin-opener`；`yt-dlp` 仅直接执行 `.exe` 并加超时与 `kill_on_drop` |
| **R-02** | **MIT 协议携带与多端署名/关于页缺失** | `G-P0-1`、`U-01`、`A-12`、第 2 章 | 违反 MIT 必备告知条款；v2 反馈误导至原作者；挤压 Web 侧栏高度 | 统一更新 `LICENSE` + 新增 `NOTICE`；三端打包均附带许可文件；Web 收敛侧栏常驻 3 行为「关于 BiliWave」弹窗；Android 设置页补齐「关于 BiliWave」与内置 MIT 全文 |
| **R-03** | **Android 播歌链路 `cid == 0`（实测 `P0-0`）与 FFI 能力断层** | `P0-0`、`C-P1-5`、`A-01`、`A-03`、`A-05`、`A-08` | 发现/搜索/收藏夹导入后播歌 100% 报 `-400 请求错误`、去重失效、B 站字幕跳过、`detail=` 泄露与虚假 `Hi-Res`；无法 403 强刷流与协程取消 | Core 增 `ensure_cid`、FFI 在导入与播前双防线补齐 `cid` 并回写 `quality`、Android 统一解包 `FfiException.Core.detail` 与去假 `Hi-Res`；升级结构化 `FfiError`/`async`/`force_refresh` |
| **R-04** | **全仓库版本号漂移与多 Workspace 割裂** | `G-P1-1`、`G-P2-1`、`C-P1-5`、`C-P1-6`、`L-01` | `1.0.0` / `2.0.0` / `2.0.1` 混杂；本地 `.so` 滞后；`cargo test --workspace` 漏测 FFI 与桌面壳 | 落地 `scripts/bump_version.ps1` 与 `check_versions.ps1` 单一版本源；通过 ADR-002 拍板 `/api/health` 版本字段；CI 强制全跑 3 个 Cargo Workspace + Gradle + pytest |
| **R-05** | **跨源安全边界、`img_proxy` 与 Web Audio 静音** | `C-P0-2`、`C-P1-4`、`W-02`、`L-02` | SSRF/XSS 隐患；桌面 `tauri.localhost` 动态启频谱/均衡静音；v1 预览封面 403 裂图 | 恢复 `img_proxy` 默认 `*.hdslb.com` 白名单与 10MB/15s/MIME 限制；收窄 `?token=` 仅限媒体路由并拒绝非法 `Origin`；`<audio>` 初始即设 `crossorigin="anonymous"` 并确保 200/206 流带精确 CORS 头 |
| **R-06** | **离线缓存闭环与流 URL 403/410 失效恢复** | `C-P0-4`、`C-P1-2`、`C-P1-3`、`A-03`、`A-05` | 桌面拆章误删共享缓存与重复下载、FIFO 淘汰；Android 边播边缓存为空壳、流过期停播 | 统一 `cache_key` 查重/引用计数清理与真 LRU；保留 `backupUrl` 并支持 403 失效重拉；明确 Android 端缓存归属并打通闭环 |
| **R-07** | **桌面配置持久化、能力探测与 DPAPI 文案不一致** | `D-01`、`D-03`、`W-03`、`C-P2-3`、`G-P1-6` | 托盘配置重启丢失；点击 501 听写按钮报错；缺失 `yt-dlp` 设置项；凭据路径文案过时 | 扩展 `settings.closeToTray` 与 `settings.ytDlpPath` 持久化；`/api/health` 暴露能力位控制前端显隐；修正 `web/index.html:514` DPAPI 加密说明 |
| **R-08** | **v1 遗留二进制 `BiliWave.exe` 同名冲突** | `L-01`、`G-P1-2` | 用户误双击根目录 73 KB 旧启动器触发 Python 依赖失败与僵尸进程 | 移除 Git 跟踪的旧版 `BiliWave.exe`；保留只读 `server.py` 作契约基线，其余 v1 脚本归档至 `legacy/` 并在 README 说明 |
| **R-09** | **Android Release 签名、自动化打包与双跑测试缺失** | `G-P0-2`、`G-P1-3`、`C-P2-4` | 公开安装无法覆盖升级；手工构建漏编 `.so` 与覆盖 `SHA256SUMS.txt`；契约偏差无门禁拦截 | 接入 Release Keystore 环境变量与 R8 混淆规则；补齐 `build_android.ps1`、统一校验和脚本、GitHub Actions CI/CD 与 Python/Rust 双跑契约测试 |

### 1.5 用户实测故障复现与根因剖析（`[P0-0]` 线上真机阻断级）

针对 Android 真机现场实测报错「`音频流解析失败：detail=上游请求失败：请求错误`」（复现曲目：《二次元歌曲合集》百万豪装录音棚大声听，UP 主 `JLRS-LeoFM`，时长 `49:32`），全链路只读排查已 **100% 锁定根因**。本节作为最高优先级热修诊断卡纳入 Batch 0。

#### 1.5.1 真机复现现场与现象对照

| 现场现象 | 对应源码证据与成因 |
| :--- | :--- |
| 蓝色报错文案：`音频流解析失败：detail=上游请求失败：请求错误` | B 站 `playurl` 收到 `cid=0` 返回 `code=-400, message="请求错误"`，经 Rust/UniFFI 透传后在 `PlaybackController.kt:322` 拼接，于 `PlayerComponents.kt:218-225` 以 `BiliCyan` 蓝色渲染 |
| 顶部虚假显示 `Hi-Res` 徽章 | `PlaybackController.kt:300` 在解析流前乐观赋值 `qualityLabel = activeTrack.quality ?: "Hi-Res"`，且 `PlayerComponents.kt:173` 默认回退 `"Hi-Res"`；失败提前 `return@launch`（`L325`）未清态 |
| 封面为渐变蓝色音符占位图 | `PlayerComponents.kt:189,388-406` 的 `ArtworkThumb` 为纯静态渐变 + `Icons.Rounded.MusicNote`，未接入图片加载，未读取 `track.cover`（关联 `A-06`） |
| 进度条停在 `00:00 / 49:32` 无法起播 | `PlaybackController.kt:294,298-299` 先用 `activeTrack.duration * 1000L`（2972s）填充 `durationMs`，随后 `resolveAudioStream` 报错提前返回，从未调用 `controller.setMediaItems/prepare/play` |

#### 1.5.2 报错文案完整拼接调用链（6 跳逐行核实）

1. **B 站上游 `/x/player/wbi/playurl`** 收到 `cid=0`，返回 `{"code": -400, "message": "请求错误"}`。
2. **`crates/biliwave-core/src/bilibili/client.rs:688-711`**：`BiliClient::resolve_audio_url` 直接将 `cid`（`0`）签入 WBI query，遇到 `code != Some(0)` 时提取 `payload["message"]` 返回 `Err(CoreError::upstream("请求错误"))`。
3. **`crates/biliwave-core/src/error.rs:66-83`（`L80`）**：`Display for CoreError` 将 `CoreError::Upstream(msg)` 格式化为 `"上游请求失败：请求错误"`。
4. **`crates/biliwave-ffi/src/lib.rs:23-35,445-451`**：`From<CoreError> for FfiError` 将 `err.to_string()` 装入 `FfiError::Core { detail: "上游请求失败：请求错误" }`，由 `resolve_audio_stream_json` 抛出。
5. **`android/app/src/main/java/uniffi/biliwave_ffi/biliwave_ffi.kt:2282-2290`**：UniFFI 为 struct-like 枚举变体生成的 Kotlin `FfiException.Core` 覆写了 `override val message get() = "detail=${ `detail` }"`，拼出 **`detail=上游请求失败：请求错误`**；`UniffiCoreGateway.kt:189-192,372-378` 未解包 `.detail` 直接透传异常。
6. **`android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt:317-326`** → **`PlayerComponents.kt:218-225`**：捕获后拼接 `"音频流解析失败：${err.message}"` 并写入 `statusNotice`，全屏页以 `BiliCyan` 渲染。

#### 1.5.3 三条嫌疑路径核查结论

- **路径 A（直接主根因，100% 必现）：`cid == 0` 在 Android「列表 → 导入 → 播放」三层全链路均未回填**
  1. **列表源头均为 `cid = 0`**：`JLRS-LeoFM`（mid `3_493_082_817_366_845`，默认名 `JLRS-jayfm`）在 `default_priority_ups()` 中（`crates/biliwave-core/src/library.rs:28-41`、`Models.kt:144`）。在 `crates/biliwave-core/src/bilibili/client.rs` 中：全站搜索 `wbi_search_music`（`L1240`）、UP 投稿 `wbi_space_videos`（`L1310`）、收藏夹 `fetch_fav_items`（`L1786`）均硬编码 **`cid: 0`**；推荐流 `fetch_recommend` 默认分支（`L1508-1511,1534-1549`）在缺失 `cid` 或走搜索兜底时同样返回 `cid: 0`（`bilibili.rs:160` 注释亦明确写明“搜索与推荐卡片通常为 0，导入时再解析”）。另因 `is_pure_music_item`（`bilibili.rs:403,410-422`）会过滤含“合集”且 `duration > 540s` 的视频，该 49:32 合集必来自「发现→搜索」或「发现→收藏夹」入口。
  2. **第一道防线缺失（导入期）**：Android `DiscoverScreen.kt:126-131` → `BiliWaveViewModel.kt:279-306`（`importDiscoverItem`）将 `cid = 0L` 直接传入 `UniffiCoreGateway.importTracks`（`L92-103`）→ `BiliWaveFfiCore::import_tracks_json`（`crates/biliwave-ffi/src/lib.rs:194-248`）。对照桌面端 `server.py:1340-1347` 与 `crates/biliwave-server/src/handlers/library.rs:278-297` 在 `cid == 0` 时会先调用 `resolve_view` 补齐 `cid`/元数据，**`biliwave-ffi` 完全漏掉了这一步**，导致 `cid: 0` 直接落盘 `library.json`。
  3. **第二道防线缺失（播前解析期）**：桌面端 `server.py:2475-2479` 与 `crates/biliwave-server/src/handlers/media.rs:388-401,438-451,589-603` 在 `stream`/`track_qualities`/`video_stream` 发现 `track.cid == 0` 时均会自动 `resolve_view` 补齐并 `update_track_cid` 持久化；而 **`crates/biliwave-ffi/src/lib.rs:439-451` 仅判空 `track.bvid`，直接把 `track.cid == 0` 传给 `resolve_audio_url`**。
  4. **核心层未防呆**：`crates/biliwave-core/src/bilibili/client.rs:668-711` 未在 `cid <= 0` 时拦截或自动 `resolve_view`，直接请求 B 站触发 `-400 请求错误`。
- **路径 B（排除为主因，存在防御性加固点）：`playurl` 参数 / WBI 签名 / Cookie**
  - `crates/biliwave-core/src/wbi.rs:13-97` 与 `util.rs:10-37` 签名实现与 `server.py` 完全对齐；`playurl` 发送的 `bvid/cid/qn/fnval=4048/fnver=0/fourk=1` 与 `server.py:410` 一致，未登录态在 `bvid`+`cid` 合法时正常返回 `code=0`。
  - **次要隐患**：① `resolve_audio_url`（`client.rs:703-711`）未在 WBI 密钥跨日失效触发 `-403/-400` 时清 `wbi_cache` 重试一次；② `CoreError::upstream` 丢弃了上游 `code` 与 `bvid/cid` 诊断上下文，不利于日志定位。
- **路径 C（排除为 `-400` 诱因，暴露长合集与 UI 次生问题）：合集 / 多 P / `enableHiRes` 交互**
  - `enable_hires`（`client.rs:729-738`）仅影响响应后音流排序，**不改变 `playurl` HTTP 请求参数**，不会触发 `-400`。
  - **多 P 匹配缺口**：桌面端回填 `cid` 时只取 `view.items.first()`（`media.rs:596`）；若曲目记录 `page > 1`，补齐 `cid` 应按 `item.page == track.page` 优先匹配再回退首项。
  - **超长合集（49:32 > 40min）联动风险**：`lib.rs:458-461` 标注的流过期时间为 2400s（40 分钟），49:32 合集播至后段或暂停续播极易撞上 CDN URL 过期，需与 `A-03`「403/过期流强刷重试」方案协同。

#### 1.5.4 连带次生缺陷（同一根因触发的连锁问题）

1. **`detail=` 原始 FFI 异常暴露波及全 App**：`UniffiCoreGateway.kt:372-378` 未统一捕获 `FfiException.Core` 解包 `.detail`，导致 `PlaybackController.kt:322` 与 `BiliWaveViewModel.kt:114,161,235,274,303,372,439,493,557,583,608,633` 全部把 `detail=` 原样展示给用户。
2. **重复导入去重失效**：`crates/biliwave-core/src/library.rs:842` 要求 `raw.cid != 0` 才做 `(bvid, cid)` 去重；发现/搜索/收藏夹曲目因 `cid=0` 每次点击都会在曲库产生重复脏条目。
3. **B 站内嵌/AI 字幕静默跳过**：`crates/biliwave-core/src/lyrics.rs:797` 在 `track.cid == 0` 时直接返回空列表，导致所有从发现/搜索/收藏夹导入的曲目永远无法获取 B 站字幕。
4. **FFI 播放成功后未持久化 `track.quality`**：对比 `media.rs:618-630`，`lib.rs:463-471` 未回写实际解析音质标签。

#### 1.5.5 四层闭环修复方案

1. **Core 层防御兜底（`crates/biliwave-core/src/bilibili/client.rs`）**：
   - 在 `BiliClient` 增加共享辅助方法 `ensure_cid(&self, bvid: &str, cid: i64, page: i64, settings: &Settings) -> Result<i64, CoreError>`：当 `cid <= 0` 时调用 `resolve_view(Some(bvid), None, settings)`，按 `page` 匹配（找不到回退 `items.first()`），若仍 `<= 0` 返回 `CoreError::InvalidArgument("无法解析视频分 P 信息 (cid)")`。
   - `resolve_audio_url` / `resolve_video_url` 入口校验 `cid <= 0`，并在遇到上游 `-403`/`-400` 且命中缓存 WBI key 时清理 `wbi_cache` 重试 1 次；日志/内部错误携带 `code`（用户文案保持简洁中文）。
2. **FFI 层双防线对齐桌面端（`crates/biliwave-ffi/src/lib.rs`）**：
   - **`import_tracks_json`（`L194-248`）**：对齐 `biliwave-server/src/handlers/library.rs:278-297`，导入前对 `source == "bilibili" && !bvid.is_empty() && cid <= 0` 的项调用 `resolve_view` 回填 `cid/page/title/artist/cover/duration/sourceUrl`，从源头恢复去重与字幕能力。
   - **`resolve_audio_stream_json`（`L393-472`）**：对齐 `biliwave-server/src/handlers/media.rs:589-630`，对历史已落盘的 `cid <= 0` 存量曲目自动 `resolve_view` 补齐 `cid`（优先匹配 `track.page`），并将 `cid` 与解析后的 `info.quality` 一并原子写回 `library.json`（走 `save_sanitized_locked`）。
3. **Android 异常拆包与错误文案规范（`UniffiCoreGateway.kt` + `PlaybackController.kt` + `PlayerComponents.kt`）**：
   - 在 `UniffiCoreGateway.withNativeOrFallback`（`L372-378`）统一 `catch (e: FfiException.Core)`，转换为 `BiliWaveCoreException(e.detail, e)`（`message = e.detail`），彻底消除全 App 的 `detail=` 泄露。
   - `PlaybackController.kt:300` 解析前将 `qualityLabel` 置为 `activeTrack.quality.orEmpty()`（未解析时不伪造 `"Hi-Res"`），`PlayerComponents.kt:173` 在空值时隐藏徽章或显示 `"解析中"`/`"标准音质"`；`statusNotice` 错误态改用 `MaterialTheme.colorScheme.error`（而非正常提示用的 `BiliCyan`），并提供「重试」按钮。
4. **存量脏数据自愈**：已导入用户设备 `library.json` 中的 `cid == 0` 曲目，借助第 2 步 `resolve_audio_stream_json` 按需回填 + 持久化自动修复，无需用户删歌重导。

#### 1.5.6 `P0-0` 专项回归测试用例设计

| 层级 | 用例名与覆盖场景 | 断言验收标准 |
| :--- | :--- | :--- |
| Rust FFI (`crates/biliwave-ffi`) | `import_tracks_json_backfills_missing_cid_via_mock_view` | 导入 `cid=0` 的 B 站条目（模拟发现/搜索/收藏夹）后，返回及落盘 `library.json` 中 `cid > 0`，再次导入同 `bvid` 命中去重不产生重复曲目 |
| Rust FFI (`crates/biliwave-ffi`) | `resolve_audio_stream_json_heals_legacy_zero_cid_and_persists_quality` | 手工写入 `cid=0` 存量曲目（含 `page=2` 多 P 场景）后调用 `resolve_audio_stream_json`，Mock 断言发往 `/x/player/wbi/playurl` 的 `cid` 为 `view` 返回的真实非零 `cid`（非 `0`），且 `library.json` 自动回写 `cid` 与 `quality` |
| Rust Core (`crates/biliwave-core`) | `resolve_audio_url_retries_once_on_stale_wbi_key` | 预置过期 WBI key 模拟首请求 `-400/-403`，清缓存刷新 `/nav` 后第二次请求 `code=0` 成功 |
| Android JVM (`android/app/src/test`) | `uniffiGatewayUnwrapsFfiExceptionDetailWithoutPrefix` | 模拟 `FfiException.Core("上游请求失败：请求错误")`，断言上层收到的 `err.message` 不含 `"detail="` |
| Android JVM (`android/app/src/test`) | `playbackControllerDoesNotShowFakeHiResOnResolveFailure` | `resolveAudioStream` 抛错时，断言 `PlaybackUiState.qualityLabel` 不为 `"Hi-Res"`、`isPlaying == false`、`statusNotice` 展示干净中文提示 |
| 真机端到端手工验收 | 搜索 `JLRS-LeoFM`《二次元歌曲合集》→ 点击直接播放 | 自动补齐真实 `cid`、正常出声、进度条走动、顶部显示真实解析音质（如 `AAC 192k` 或 `Hi-Res FLAC`）、曲库不出现重复条目 |

---

## 2. 开源许可证与署名归属改造方案（重点专章）

### 2.1 权属与许可证事实核查基线

| 核查项 | 仓库实测事实与证据 |
| :--- | :--- |
| **原项目开源协议** | **MIT License**（`LICENSE:1-21`）。自初始提交 `f6492fa` 至今 `git diff f6492fa..HEAD -- LICENSE` 为空，全文一字未改。 |
| **原作者标识** | Git 初始提交 `f6492fa`（2026-12-18，`feat: initial open-source release of BiliWave v1.0.0`）：`sunyiming122-ai`；`LICENSE:3` 为 `Copyright (c) 2026 BiliWave Contributors`；`web/index.html:86-103` 为 B 站 **`极其极其极其Cat`**（主页 `https://space.bilibili.com/512412890`）、原 QQ 交流群与个人邮箱。 |
| **当前维护者标识** | `git remote -v` 指向 **`https://github.com/Dongyurocket/BiliWave.git`**（GitHub 账号 **`Dongyurocket`**）。提交 `23ccf82` 与 `740d3d4` 独立完成了 v2.0.0 / v2.0.1 路线 B 全量跨平台重构（`biliwave-core`、`biliwave-server`、`biliwave-ffi`、`desktop/`、`android/`）。 |
| **版权法律边界** | MIT 协议允许自由修改、重构、闭源或再分发衍生作品，维护者可在保留原作者版权声明的前提下，为自身新增代码追加版权行并继续按 MIT License 开源。 |

### 2.2 MIT 合规强制义务与当前缺口（对应 `G-P0-1`）

MIT License 原文第 12–13 行规定了唯一强制义务：
> *"The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software."*

无论源码仓库还是二进制分发物（安装包、绿色便携包、Android APK），都**必须携带原版权声明与 MIT 许可全文**。当前存在 4 处显著合规与体验缺口：
1. **Windows 便携 ZIP 缺失许可文件**：`scripts/build_windows.ps1:134-162` 生成的 `dist/BiliWave_2.0.1_x64-portable.zip` 仅含 `BiliWave.exe`、`portable.flag`、`README-portable.txt`，未携带 `LICENSE` 与 `NOTICE`。
2. **Windows NSIS 安装包与 PE 属性缺失**：`desktop/src-tauri/tauri.conf.json:16-36` 未配置 `bundle.licenseFile`、`bundle.license`、`bundle.copyright`、`bundle.publisher` 与 `bundle.resources`；实测 `biliwave-desktop.exe` 及安装包 PE 属性 `LegalCopyright` 为空、`CompanyName` 为空或回退为 `biliwave`。
3. **Android APK 无许可资产与关于页**：`android/app/build.gradle.kts` 未打入 `LICENSE`/`NOTICE`，`SettingsScreen.kt:195-204` 仅展示一行底层引擎字符串，既无版本号、无维护者与原作者致谢，也无法查看 MIT 协议。
4. **Web 侧栏署名失衡且误导反馈渠道**：`web/index.html:84-107` 仍常驻硬编码原作者个人邮箱与 QQ 群，完全未提及 `Dongyurocket` 及本仓库 Issues，既未体现维护归属，也会把 v2 故障反馈引向原作者；`README.md:1-14,89-91` 顶部仅写“二次开发说明”，既未致谢原作者也未给出维护者 GitHub 链接。

### 2.3 逐文件署名与许可证改造对照表

| 序号 | 文件:行号 | 现状 | 建议改动 | 合规 / 工程依据 |
| :---: | :--- | :--- | :--- | :--- |
| 1 | `LICENSE:1-21` | 第 3 行仅 `Copyright (c) 2026 BiliWave Contributors`，无 `Dongyurocket` 署名 | **逐字保留第 3 行原版权行与第 5–21 行 MIT 全文**，在第 3 行下追加第 4 行：`Copyright (c) 2026 Dongyurocket` | MIT 强制要求保留原版权行与许可正文，允许衍生维护者追加版权行 |
| 2 | `NOTICE`（新增） | 仓库无 `NOTICE` 文件 | 根目录新建 `NOTICE`，写明原作者致谢（`sunyiming122-ai` / B 站 `极其极其极其Cat`）、当前维护者（`Dongyurocket`）及核心第三方开源组件（Tauri、Axum、Rustls、UniFFI、Media3、ZXing 等），并随双端打包 | 清晰界定 v1 原作与 v2 重构权属，减少署名争议并满足开源致谢惯例 |
| 3 | `README.md:1-14,89-91` | 顶部仅提“二次开发说明”，未致谢原作者也未放 `Dongyurocket` 仓库链接；文末“开源协议”仅 1 行 | ① 新增 `## 致谢与维护说明`（致谢原作者 + 注明 `Dongyurocket` 仓库与 Issues）；② 更新顶部说明与徽章；③ 完善 `## 开源协议` 引用 `LICENSE` 与 `NOTICE` | 全面回应用户诉求，防止社区误解项目来源与反馈入口 |
| 4 | `Cargo.toml:8-11` | `[workspace.package]` 有 `version`/`edition`/`license = "MIT"`，缺 `authors` / `repository` / `homepage` | 增加 `authors = ["BiliWave Contributors", "Dongyurocket"]`、`repository = "https://github.com/Dongyurocket/BiliWave"`、`homepage = "https://github.com/Dongyurocket/BiliWave"` | Cargo Workspace 元数据标准，供核心 crate 统一继承 |
| 5 | `crates/biliwave-core/Cargo.toml:1-6` | 仅继承 `version`/`edition`/`license` | 补充 `authors.workspace = true`、`repository.workspace = true`、`homepage.workspace = true` | 与根 Workspace 元数据一致 |
| 6 | `crates/biliwave-server/Cargo.toml:1-6` | 同上，且第 6 行描述仍含旧阶段前缀 `Phase 1：` | 补充 `authors/repository/homepage.workspace = true`，移除描述中的 `Phase 1：` | 统一元数据并清除施工期文案 |
| 7 | `crates/biliwave-ffi/Cargo.toml:3-8` | 独立 workspace，仅有 `license = "MIT"` | 补充 `authors = ["Dongyurocket", "BiliWave Contributors"]`、`repository` 与 `homepage` | UniFFI 桥接层归属与 MIT 元数据完整化 |
| 8 | `desktop/src-tauri/Cargo.toml:1-7` | `authors = ["BiliWave Contributors"]`，缺 `license`、`repository`、`homepage` | 改为 `authors = ["Dongyurocket", "BiliWave Contributors"]`，补齐 `license = "MIT"`、`repository`、`homepage` | Tauri 打包读取 `Cargo.toml` 作为默认元信息回退值 |
| 9 | `desktop/src-tauri/tauri.conf.json:1-37` | `bundle` 下缺失 `publisher`、`copyright`、`homepage`、`license`、`licenseFile`、`resources`；PE 版权为空 | 在 `bundle` 下增补（符合 `@tauri-apps/cli` v2 schema）：`publisher: "Dongyurocket"`、`copyright: "Copyright (c) 2026 BiliWave Contributors & Dongyurocket"`、`homepage`、`license: "MIT"`、`licenseFile: "../../LICENSE"`、`resources: { "../../LICENSE": "LICENSE", "../../NOTICE": "NOTICE" }` | **P0 合规**：让 NSIS 安装向导展示并释放 `LICENSE`/`NOTICE`，同时修正 EXE 文件属性 |
| 10 | `desktop/package.json:1-15` | 缺 `license`、`author`、`repository`、`homepage` | 补齐 `"license": "MIT"`、`"author": "Dongyurocket"`、`"homepage"` 与 `"repository"` | Node / Tauri 构建清单规范 |
| 11 | `scripts/build_windows.ps1:134-162` | 便携 ZIP 漏打 `LICENSE` 与 `NOTICE`；`README-portable.txt` 无维护者与协议说明 | 将根目录 `LICENSE`、`NOTICE` 复制到 `$StageDir` 一起压缩；在 `README-portable.txt` 末尾补充维护者、原作者致谢与 MIT 声明 | **P0 合规**：满足 MIT 对所有发行压缩包携带许可全文的强制要求 |
| 12 | `web/index.html:84-107` 及 `web/app.js:2549-2588` | 侧栏左下角常驻 3 行原作者联系信息，无 `Dongyurocket`、版本号与 MIT 协议 | 收敛侧栏常驻区为轻量「关于 BiliWave」入口（释放 `640px` 高度下歌单区空间），点击弹出「关于与开源致谢」弹窗，统一展示维护者 + 原作者致谢 + 版本号 + MIT 协议全文；移除或明确标注仅限 v1 原版的原作者私信/群号 | 合规展示双署名、引导 v2 反馈至 GitHub Issues，并同步修复 `U-01` 侧栏高度挤压 |
| 13 | `web/app.js:1` & `web/style.css:1` | 首行保留原版注释 `/* BiliWave V2.0 — ... */` | 保留原注释，可按需追加 `SPDX-License-Identifier: MIT`（不删除原作者注释） | 保持代码溯源清晰 |
| 14 | `android/app/build.gradle.kts:9-21` | `applicationId = "com.biliwave.android"`，未内置 `LICENSE`/`NOTICE` 文本资产 | 通过 Gradle `preBuild` 任务或静态资源将根目录 `LICENSE`、`NOTICE` 同步至 `android/app/src/main/assets/` 打入 APK（`applicationId` 保持/变更见 §2.5 与第 8 章 `DEC-01`） | **P0 合规**：确保 Android APK 发行副本内含 MIT 许可与版权声明 |
| 15 | `android/app/src/main/res/values/strings.xml:1-3` | 仅含 `app_name = BiliWave` | 补充关于页、版权、仓库 URL、原作者致谢、开源许可等字符串资源 | 规范 Android 多语言/文案管理 |
| 16 | `android/app/src/main/kotlin/com/biliwave/android/ui/screens/SettingsScreen.kt:195-204` | 设置页底部仅 1 行内部引擎文案，无关于页/版本号/署名/MIT 展示 | 新增「关于 BiliWave」卡片：展示 `v${BuildConfig.VERSION_NAME}`、维护者 `Dongyurocket`（仓库与 Issues 链接）、致谢原作者（B 站主页链接）及「查看开源许可（MIT）」弹窗读取 `assets/LICENSE` + `NOTICE` | **P0 合规**：使 Android 端完整履行 MIT 告知义务 |
| 17 | `server.py:1-11` & `launcher.cs:1-10` | 原 v1.0.0 代码，无文件头版权行 | 按 `AGENTS.md` 与 `ADR-002` **保持只读基线不动**；未来归档 `legacy/` 时保持原貌 | 遵守仓库基线冻结纪律 |
| 18 | `doc/plan/2026-12-21-desktop-exe-plan.md:5` & `doc/changes/2026-12-22-route-b-v2-delivery.md:1-6` | 仅写“基于 `v1.0.0` / commit `f6492fa`”，未显式写原作者与维护者 | 在文档元信息行补充原作者致谢（`sunyiming122-ai` / `极其极其极其Cat`）与维护仓库（`Dongyurocket/BiliWave`） | 保持项目文档体系署名一致 |

### 2.4 可直接复制使用的标准文本模板

#### 模板 A：`LICENSE`（保留原第 3 行与第 5–21 行一字不改，仅追加第 4 行）

```text
MIT License

Copyright (c) 2026 BiliWave Contributors
Copyright (c) 2026 Dongyurocket

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

#### 模板 B：`NOTICE`（新增于仓库根目录，随 Windows / Android 打包分发）

```text
BiliWave
Copyright (c) 2026 BiliWave Contributors
Copyright (c) 2026 Dongyurocket

Original Project Attribution:
This project is a cross-platform rewrite and derivative work based on BiliWave v1.0.0,
originally created by sunyiming122-ai (Bilibili: 极其极其极其Cat, https://space.bilibili.com/512412890),
distributed under the MIT License.

Current Maintainer (v2.0+ Shared Rust Core, Windows Tauri Desktop & Android Native Client):
Dongyurocket — https://github.com/Dongyurocket/BiliWave

Key Open-Source Components:
- Rust Core & Local Server: tokio, axum, reqwest, rustls, uniffi
- Windows Desktop Shell: Tauri v2 (WebView2)
- Android Native Client: Jetpack Compose, AndroidX Media3 (ExoPlayer), ZXing, Kotlinx Serialization

License:
This software continues to be distributed under the MIT License. See LICENSE for the full text.
```

#### 模板 C：`README.md`「致谢与维护说明」与「开源协议」章节

```markdown
## 致谢与维护说明

- **原作者致谢**：本项目基于 **BiliWave v1.0.0** 进行跨平台二次开发与架构重构，衷心感谢原作者 **sunyiming122-ai**（B 站：[极其极其极其Cat](https://space.bilibili.com/512412890)）创造了出色的 Apple 液态玻璃交互体验与原版前端及解析设计。
- **当前维护者**：v2.0+ 共享 Rust 业务核心（`biliwave-core`）、Windows 独立桌面端（Tauri v2）及 Android 原生客户端（Jetpack Compose + Media3）由 [@Dongyurocket](https://github.com/Dongyurocket) 在 [Dongyurocket/BiliWave](https://github.com/Dongyurocket/BiliWave) 持续维护。
- **问题反馈**：使用 v2.x Windows 或 Android 版本遇到的问题与功能建议，请前往 [GitHub Issues](https://github.com/Dongyurocket/BiliWave/issues) 反馈，请勿就二开重构版本问题打扰原作者。

## 开源协议

本项目严格延续原项目开源授权，基于 [MIT License](LICENSE) 开源（完整版权与致谢声明见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)）。仅供个人学习与本地听歌使用，请尊重音乐创作者与平台版权。
```

#### 模板 D：桌面 / Web 与 Android「关于 BiliWave」统一信息架构

两端采用一致的 4 段式结构，避免不同版本口径割裂：
1. **应用与版本**：`BiliWave v2.x.x`（桌面端来自 `/api/health` 的 `appVersion` 或 Tauri `getVersion()`；Android 来自 `BuildConfig.VERSION_NAME` + 核心版本号）。
2. **当前维护者（v2.x 跨平台版）**：`维护者：Dongyurocket` → 点击跳转 `https://github.com/Dongyurocket/BiliWave`；反馈入口：`提交问题与建议（GitHub Issues）` → `https://github.com/Dongyurocket/BiliWave/issues`。
3. **原作者致谢（v1.0.0 原作）**：`基于 BiliWave v1.0.0 重构，致谢原作者 sunyiming122-ai（B 站：极其极其极其Cat）` → 点击跳转 `https://space.bilibili.com/512412890`。
4. **开源许可**：`本软件遵循 MIT License 开源` → 提供「查看开源许可与致谢（LICENSE / NOTICE）」折叠区或弹窗，离线直接展示完整文本。

### 2.5 包标识（`identifier` / `applicationId`）与 Git 提交身份建议

- **包标识合规评估**：当前 `desktop/src-tauri/tauri.conf.json:5`（`com.biliwave.desktop`）与 `android/app/build.gradle.kts:10,14`（`com.biliwave.android`）采用中性项目名反域名，未冒用原作者个人域名，合规上完全可用。若改为 `io.github.dongyurocket.biliwave.*`，需权衡 Android 变更 `applicationId` 会破坏已安装设备覆盖升级、Windows 变更 Tauri `identifier` 会改变 NSIS 卸载注册表项与 WebView2 数据目录（注：曲库与凭据由 `crates/biliwave-core/src/paths.rs:8` 独立存放在 `BiliWave` 目录，不受影响）。若保留 `com.biliwave.*`，务必配置 `tauri.conf.json` 的 `bundle.publisher = "Dongyurocket"`（见第 8 章 `DEC-01`）。
- **Git 提交身份卫生**：当前 v2 两笔本地提交的 Git 作者身份与 GitHub 账号 `Dongyurocket` 名称不同；建议核实提交邮箱已绑定至 `Dongyurocket` 账号，或后续切用 GitHub `noreply` 邮箱以保护隐私并确保提交贡献图正确归属。

---

## 3. 共享核心、本地服务端与 UniFFI 架构改进计划

本章覆盖 `crates/biliwave-core/`、`crates/biliwave-server/`、`crates/biliwave-ffi/` 与 `server.py` 契约基线的全部 **14 项问题（P0 × 4、P1 × 6、P2 × 4）**。

### 3.1 P0 阻断级问题（安全漏洞 / 不可逆数据丢失 / 缓存破坏）

#### `[C-P0-1]` Windows `open_external` 使用 `cmd /C start` 存在命令注入与含 `&` 链接截断
- **模块与证据**：`crates/biliwave-server/src/config.rs:46-55`、`crates/biliwave-server/src/handlers/extras.rs:28-37,99-118,144-161`（对照基线 `server.py:1259`）
- **现状与根因**：`validate_http_url` 仅校验 `http`/`https` 与非空 host，合法 URL 可包含 `&`、`|`、`^`、`%VAR%`（如 B 站多参数链接 `?p=1&t=30` 或恶意参数 `&calc.exe`）。`SystemExternalOpener::open` 在 Windows 下调用 `Command::new("cmd").args(["/C", "start", "", url])`，`cmd.exe` 会按 shell 元字符拆分 `url`，既截断正常外链又构成任意命令执行；而 `server.py:1259` 使用的是直接走 Win32 `ShellExecuteW` 的 `os.startfile(url)`。同类 `.cmd/.bat` `yt-dlp` 调用路径 `extras.rs:144-161` 亦有命令注入风险且未设 `CREATE_NO_WINDOW`。
- **改造方案**：
  - Windows 端移除 `cmd /C start`，改为直接调用 Win32 `ShellExecuteW`（或 `open::that_detached`），同时由桌面壳向 `ServerConfig` 注入基于 `tauri-plugin-opener` 的 `ExternalOpener`；
  - `validate_http_url` 显式拒绝控制字符（`< 0x20` / `0x7F`）与换行符；
  - `yt-dlp` 仅允许直接 `Command::new(exe)` 执行 `.exe` 可执行文件（加 `CREATE_NO_WINDOW`），禁止通过 `cmd /C` 执行 `.bat/.cmd`。
- **验收标准**：含 `&` / `|` / `%COMSPEC%` 的 URL 原样传递且不触发子命令执行；多参数 B 站链接（如 `?p=2&t=30`）在浏览器中完整打开；新增单测覆盖恶意元字符拦截与安全传递。

#### `[C-P0-2]` `/api/img_proxy` 删除 `.hdslb.com` 域名白名单导致 SSRF、无上限 OOM 与同源 XSS 风险
- **模块与证据**：`crates/biliwave-server/src/handlers/extras.rs:40-96`、`crates/biliwave-server/src/handlers/media.rs:297-356`、`crates/biliwave-server/src/state.rs:95-99`（对照 `server.py:1225-1248` 与 `crates/biliwave-server/tests/media_and_shutdown.rs:255-279`）
- **现状与根因**：`server.py:1233` 严格限定 `https` 且 host 为 `*.hdslb.com` / `hdslb.com`（否则 403）。Rust 版为迁就测试 mock（`media_and_shutdown.rs:255` 直传 `http://127.0.0.1:<port>`）删除了域名白名单，使 `/api/img_proxy` 成为开放 SSRF 代理（可访问回环/内网/云元数据地址且自动跟随 10 次重定向）。同时 `state.http` 无总超时、`response.bytes().await` 无大小上限、原样透传上游 `Content-Type`（若上游返回 `text/html` 在带同源 Cookie 本地源下构成 XSS）。`/api/cover/{id}`（`media.rs:305-355`）对外部可控 `track.cover` 同样缺少大小/类型/超时校验。
- **改造方案**：
  - 恢复 `img_proxy` 默认仅允许 `https` + `*.hdslb.com`/`hdslb.com`（违规返 403，对齐 `server.py`），通过 `ServerConfig` 注入测试专用域名白名单替代放开生产校验；
  - 禁用自动重定向或逐跳校验目标 host 与解析后 IP（拦截回环、私网、链路本地与云元数据网段）；
  - 对 `/api/img_proxy` 与 `/api/cover/{id}` 强制上游响应 `Content-Type` 以 `image/` 开头、返回 `X-Content-Type-Options: nosniff`、设 15s 超时与 10 MB 体积上限（流式读取计数截断）。
- **验收标准**：非 `.hdslb.com` URL 返回 403；内网/回环地址与 302 跳转内网被拦截；返回 `text/html` 或超过 10 MB 的响应被拒绝并返回 415/413/502；全部现有与新增单测通过。

#### `[C-P0-3]` `LibraryStore::load_or_init` 静默回退空库 + 退出无条件落盘，存在永久清空用户曲库风险；Windows 原子替换存在删除窗口
- **模块与证据**：`crates/biliwave-core/src/library.rs:672-694,1277-1315`、`crates/biliwave-server/src/server.rs:241,257,270`
- **现状与根因**：
  1. `load_or_init` 遇到非 `NotFound` 的 I/O 错误（如杀毒软件短暂锁文件，`library.rs:689`）或 JSON 解析失败（`library.rs:675`）时，不做损坏备份也不标记降级，直接返回空 `LibraryDocument::default()`。
  2. `ServerHandle::shutdown()`（`server.rs:241,257`）与 `Drop`（`server.rs:270`）无条件调用 `state.save_library()`。一旦启动瞬间发生临时文件锁或损坏，退出即用空文档永久覆写原 `library.json`。
  3. `write_document_atomic`（`library.rs:1285-1313`）使用固定临时文件名 `library.tmp`（并发写互相覆写），且 Windows 下 `fs::rename` 失败后先 `fs::remove_file(path)` 再 `fs::rename`，存在崩溃/占锁丢文件窗口。
- **改造方案**：
  - `load_or_init` 遇非 `NotFound` I/O 错误直接返回 `Err(CoreError::Io)` 阻止带病启动；遇 JSON 损坏先备份为 `library.json.corrupt.<timestamp>.bak` 并标记 `loaded_degraded = true`；
  - `LibraryStore` 引入 `dirty: bool` 脏标记，仅在业务变更成功后置 `true`，`shutdown()`/`Drop` 仅当 `dirty == true` 时落盘；
  - 临时文件改用唯一命名 `library.<pid>.<uuid>.tmp`，Windows 原子替换使用 Win32 `MoveFileExW(MOVEFILE_REPLACE_EXISTING)` / `ReplaceFileW`（或 `tempfile::NamedTempFile::persist`）。
- **验收标准**：单测验证损坏/占锁的 `library.json` 启动后再 `shutdown()` 不会用空库覆写原文件，损坏场景保留 `.corrupt.*.bak` 备份；高并发反复保存下无文件消失或半截 JSON。

#### `[C-P0-4]` 拆章曲目共享 `cacheKey` 存在双向一致性缺陷：删单章毁共享缓存、后台缓存忽略 `cacheKey` 重复下载 N 份
- **模块与证据**：`crates/biliwave-core/src/library.rs:953-979`、`crates/biliwave-core/src/cache.rs:208-225`、`crates/biliwave-server/src/state.rs:205-238,340-354`、`crates/biliwave-server/src/handlers/library.rs:586-601`（对照 `server.py:2225`）
- **现状与根因**：
  1. **误删共享缓存**：`library.rs:977` 调用 `cache.cleanup_track_files(&track.id, track.cache_key.as_deref(), local_path)` 时未校验曲库中是否还有其他兄弟章节引用同一 `cache_key`，删除 20 章合集中的 1 章即删除其余 19 章共用缓存（对照 `server.py:2225` 仅传 `tid`）。
  2. **后台缓存忽略 `cacheKey`**：`state.rs:340-354` 的 `download_audio_to_cache` 始终以 `track.id` 查重并保存为 `{track.id}{ext}`，播放合集第 2、3 章时无法复用而重复下载 N 份。
  3. **清理不彻底且双端不一致**：`cleanup_track_files` 仅删命中的首个扩展名（若并存 `.hires.m4a`/`.m4a`/`.part` 会残留）；`biliwave-server` 删曲目时未清理歌词缓存（而 `biliwave-ffi/src/lib.rs:272` 已清理）。
- **改造方案**：
  - 后台缓存查重、并发去重键（`cache_tasks.active`）与目标缓存文件名统一取 `effective_cache_key = track.cache_key.filter(!empty).unwrap_or(&track.id)`；
  - `delete_track` 先统计剩余曲目对同一 `cache_key` 的引用计数，仅在引用计数归零时删除共享音频文件，并遍历清除全部扩展名变体、关联 `.part` 与歌词缓存。
- **验收标准**：新增端到端测试覆盖「拆章 → 播第 2 章写入缓存 → 播第 3 章命中 HIT → 删第 2 章后第 3 章仍 HIT → 删完全部引用后缓存清空且无残留文件」。

### 3.2 P1 重要架构、安全与 FFI 缺陷

#### `[C-P1-1]` `local_path` 缺乏目录边界校验，外部导入可致任意文件读取与任意文件删除
- **模块与证据**：`crates/biliwave-core/src/library.rs:971-977`、`crates/biliwave-core/src/cache.rs:220-224`、`crates/biliwave-server/src/handlers/media.rs:515-528`、`crates/biliwave-ffi/src/lib.rs:205-239,405-419,740-760`
- **现状与根因**：`media.rs:523-527` 直接按 `track.local_path` 读取流，`cache.rs:220-224` 删曲目直接 `fs::remove_file(local)`，均未校验路径位于受管 `local_audio_dir` 内；`biliwave-ffi` 的 `import_tracks_json` 直接信任 JSON 内 `localPath`，`import_sanitized_library_json`（`lib.rs:740-760`）仅清理 Cookie 而未清洗 `local_path`。导入恶意歌单包可触发任意文件读取与删除。
- **改造方案**：读取与删除 `local_path` 前必须 `canonicalize` 并验证位于 `local_audio_dir` 子树内（越界拒绝读取且绝不删除）；外部 `library.json` 导入统一剥离 `local_path`；Android 若支持外部 SAF 引用则引入 `managed_local: bool` 字段，非托管文件删曲目绝不删物理文件。
- **验收标准**：越界 `local_path` 读取返回 403/404，删除越界曲目不触碰受管目录外的任何文件；新增安全负向单测覆盖。

#### `[C-P1-2]` `biliwave-core` 网络层缺少 WBI 失效自愈、风控/限流重试、连接池共享与搜索/推荐并发聚合
- **模块与证据**：`crates/biliwave-core/src/bilibili/client.rs:363-368,445-520,668-821,1369-1381,1593-1609,1924-1942`、`crates/biliwave-core/src/lyrics.rs:683-688,773-789`、`crates/biliwave-server/src/state.rs:51-54`（对照 `server.py:1045,1178`）
- **现状与根因**：
  1. 登录/登出/Cookie 变更未清理 `wbi_cache`；B 站返回 `-352`/`-403`/`-412` 风控或 WBI 提前轮换时无失效重签重试；冷启动并发 miss 无请求合并（thundering herd）。
  2. `get_json` / `send_json` 未检查 HTTP 状态码，412/429 风控页被误报为 JSON 解析失败，无瞬态 5xx 退避重试。
  3. `pick_stream_url`（`client.rs:1924`）丢弃了 `backupUrl` 列表，且 `stream_url_cache`（40 分钟 TTL、无容量上限）遇代理上游 403/410 不失效重拉。
  4. `search_music` / `fetch_recommend("ups")`（`client.rs:1369,1593`）将 `server.py:1045,1178` 的 `asyncio.gather` 并发退化为串行 `for ... .await`，延迟放大 N 倍。
  5. `AppState` 维护了 3 个独立 `reqwest::Client` 与 2 份独立 `WbiKeyCache`（`BiliClient` 与 `LyricsService` 各自维护）。
- **改造方案**：共享 `Arc<WbiKeyCache>` 与 `reqwest::Client` 注入 `LyricsService`；登录态变更同步清 `wbi_cache`；在 `AudioStreamInfo`/`VideoStreamInfo` 保留 `backup_urls` 并暴露 `invalidate_stream_cache(key)`，代理层遇 403/410 自动切换备用流或失效重解析一次；为 `stream_url_cache` 增加容量上限（如 256）与惰性淘汰；多 UP 推荐与搜索改用 `Semaphore(4)` + `join_all` 有限并发；`get_json` 区分 412/429 并对 `-352/-403` 自动刷新 WBI 重试一次。
- **验收标准**：多 UP 推荐/搜索 P95 延迟降低 ≥60%；MockServer 回归覆盖 `-352` 重签、CDN 403 切 `backupUrl`/重拉、缓存容量上限与并发聚合。

#### `[C-P1-3]` 音频缓存退化为 FIFO、后台下载无并发限流且在异步线程同步扫盘、孤儿 `.part` 与封面/歌词无上限
- **模块与证据**：`crates/biliwave-core/src/cache.rs:154-202,247-273`、`crates/biliwave-server/src/handlers/media.rs:575-584`、`crates/biliwave-server/src/state.rs:205-238,420-435`、`crates/biliwave-ffi/src/lib.rs:422-436`
- **现状与根因**：`enforce_cache_limit` 按 `mtime` 淘汰，但桌面与 FFI 命中缓存时均未刷新 `mtime`，实际退化为 FIFO（常听老歌先被淘汰）；`spawn_background_cache` 无并发上限且在 Tokio worker 上直接调用同步扫盘 `enforce_cache_limit`（无互斥锁）；崩溃残留的 `.part` 文件永不清理；`cache/covers` 与 `cache/lyrics` 无容量上限与清理策略。
- **改造方案**：缓存命中时限频（如距上次 `mtime` > 5 分钟）异步更新 `mtime` 实现真 LRU；后台缓存加 `Semaphore(2)` 并发限流，并将 `enforce_cache_limit` 放入 `spawn_blocking` + 串行锁；服务启动时清理超过 1 小时的孤儿 `.part`；为封面/歌词缓存设置合理上限或纳入清理接口。
- **验收标准**：单测验证命中缓存后最久未播放文件被优先淘汰、启动自动清除陈旧 `.part`、并发后台下载数不超过 2。

#### `[C-P1-4]` `biliwave-server` 安全中间件与上传/落盘存在越界与锁阻塞风险
- **模块与证据**：`crates/biliwave-server/src/security.rs:48-86,126-166`、`crates/biliwave-server/src/handlers/library.rs:327-450,673-744`、`crates/biliwave-server/src/handlers/auth.rs:20-50`、`crates/biliwave-server/src/handlers/media.rs:346-355,548-572`
- **现状与根因**：
  1. `security.rs:64,158` 允许任意写接口（如 `POST /api/open_external`、`PATCH /api/settings`、`DELETE`）用 `?token=` 放行（违背 ADR-003 仅限媒体流原则）；携带非法 `Origin` 的非 `OPTIONS` 请求仍继续执行 handler。
  2. `AppState.store` 为 `std::sync::Mutex<LibraryStore>`，各 handler 在持锁期间直接执行同步 `store.save()`（含 `sync_all()`）阻塞 Tokio 线程；`handlers/auth.rs:31-48` 拆成两次加锁存在竞态；`patch_settings`（`handlers/library.rs:684-741`）先改 `CredentialStore` 后校验补丁，失败时凭据已脏写未回滚。
  3. `upload_local`（`handlers/library.rs:327-450`）不校验空文件与魔数，多文件上传中途失败后已落盘文件成为孤儿；`cover`（`media.rs:350`）非原子 `fs::write`；VIP 升级删旧缓存（`media.rs:566`）未与在途读取协调。
- **改造方案**：对 `/api/*` 非白名单 `Origin` 直接返 403；将 `?token=` 收窄为仅限媒体流/封面/首页路由；`patch_settings` 先校验完整补丁再原子提交；`auth_status` 合并单次锁；`store.save()` 改用快照 + `spawn_blocking` 串行写盘；`upload_local` 拒绝 0 字节文件并在失败时回滚已落盘文件；`cover` 改为 `.part` + 原子重命名。
- **验收标准**：非法 `Origin` 的 `POST` 返回 403；写接口仅传 `?token=` 返回 401；多文件上传第 2 个失败时第 1 个已写入文件被自动清理；非法 `patch_settings` 不污染凭据存储。

#### `[C-P1-5]` `biliwave-ffi`（UniFFI 桥接）存在 `cid == 0` 断层、同步阻塞、错误退化与能力缺口
- **模块与证据**：`crates/biliwave-ffi/Cargo.toml:1-29`、`crates/biliwave-ffi/src/lib.rs:23-43,127-134,177-248,303-321,393-472,522-547,569-645,687-707`
- **现状与根因**：
  1. **`cid == 0` 未自动补齐（已获真机实测验证为 `P0-0` 阻断故障，详见 §1.5）**：`get_discover_feed_json` / `search_bilibili_json` / `get_favorite_items_json` 返回条目的 `cid` 均为 `0`（`client.rs:1240,1310,1786`），但 `import_tracks_json`（`lib.rs:194`）和 `resolve_audio_stream_json`（`lib.rs:445`）未像 `biliwave-server` 一样自动调用 `resolve_view` 回填 `cid`，导致 Android 直接导入并播放上述来源曲目 100% 触发 B 站 `-400 请求错误`，并连带导致重复导入去重失效（`library.rs:842`）、B 站字幕静默跳过（`lyrics.rs:797`）与未持久化 `track.quality`（`lib.rs:463-471`）。
  2. **同步 `runtime.block_on` 阻塞且不可取消**：全部网络方法在 2 线程 Tokio 池同步阻塞（最坏 30s），Kotlin 协程取消无法中止底层请求，快切歌易占满线程池。
  3. **错误类型退化**：`FfiError` 仅单一 `Core { detail: String }`（`lib.rs:23-27`），丢失 `CoreError` 8 种结构化分类（Android 无法区分登录失效与网络错误）。
  4. **性能与接口短板**：`create_playlist_json`（`lib.rs:315-319`）循环调用 `patch_playlist` 导致 N+1 次全量写盘与 `fsync`；`save_lyrics_json`（`lib.rs:522`）仅收 `rawText` 丢弃多源候选双语 `lines` 且先改曲目后验歌词；`resolve_audio_stream_json`（`lib.rs:422`）缓存命中未校 `preferred_qn`/`enable_hi_res` 且 `file://` URL 未编码空格/`#`/`%`；缺失 `force_refresh`、可用音质列表、视频流、UP 主管理、搜索排序、静默音频缓存下载等导出；扫码/Cookie 登录在部分路径漏存 `dedeUserId`。
  5. **Workspace 与字段割裂**：独立 `[workspace]` + `Cargo.lock` 被根 `cargo test --workspace` 跳过；未通过 UniFFI callback 接入 `CredentialStore`；JSON 字段名与桌面端多处不统一（`cacheStats` vs `cache`、`timeSec`/`offsetSec` vs `time`/`offset`、`qrKey`/`qrUrl` vs `qrcodeKey`/`url`、`CONFIRMED` vs `success`）。
- **改造方案**：
  - 优先在 `resolve_audio_stream_json` 与 `import_tracks_json` 补齐 `cid == 0` 自动解析与落盘，增加 `force_refresh: bool` 参数、校验 `preferred_qn`/`enable_hi_res` 并用 `Url::from_file_path` 编码本地路径；
  - 拆分 `FfiError` 为 `InvalidArgument` / `NotFound` / `Unauthorized` / `Upstream` / `Storage` / `Cancelled`；
  - 启用 UniFFI `async` 导出（映射到 Kotlin `suspend` 支持协程取消），扩大 Tokio 线程池；`create_playlist_json` 改为单次批量保存；补齐候选歌词（含 `lines`）保存、清晰度查询、UP 主增删、排序推荐流与缓存下载导出；修复 `dedeUserId` 回填；统一纳入根 CI 测试门禁。
- **验收标准**：MockServer 闭环测试覆盖 `cid == 0` 导入→播歌成功、结构化 `FfiError` 映射、`force_refresh` 绕过缓存、候选双语歌词保存、`create_playlist_json` 批量仅写盘 1 次与本地特殊字符路径编码。

#### `[C-P1-6]` `biliwave-server` 相对 `server.py` 契约基线的行为偏差
- **模块与证据**：`crates/biliwave-server/src/handlers/auth.rs:20-50`、`crates/biliwave-core/src/bilibili/client.rs:1164-1190`、`crates/biliwave-server/src/handlers/extras.rs:261,269`、`crates/biliwave-server/src/handlers/library.rs:42`（对照 `server.py:637-640,1233,1309,1315`）
- **现状与根因**：
  1. `GET /api/auth/status` 无 Cookie 时，`server.py:637-640` 会清空残留 `settings["user"]`，Rust 版 `client.rs:1164-1190` 保留了旧 `user`；`PATCH /api/settings` 传空 `sessdata` 删除凭据后也未清 `settings.user`。
  2. `GET /api/img_proxy` 状态码与域名白名单偏离（详见 `C-P0-2`）。
  3. `GET /api/health` 硬编码 `"version": "1.0.0"`（`handlers/library.rs:42`），与工作区 `2.0.1` 不一致。
  4. `POST /api/resolve` 上游报错返回 `500`（`extras.rs:261`），其余 B 站接口返回 `502`（沿袭 `server.py:1315`，需 ADR 明确口径）。
- **改造方案**：无 Cookie 或清空 `sessdata` 时同步清空 `settings.user`；按第 8 章 `DEC-02` 通过 ADR-002 明确 `/api/health` 版本字段策略（推荐保留 `"version": "1.0.0"` 兼容旧快照并新增 `"appVersion": env!("CARGO_PKG_VERSION")` 与 `"capabilities": { ... }`）；纳入 Python vs Rust 双跑契约回归锁定。
- **验收标准**：登出或清空 `sessdata` 后 `/api/auth/status` 返回 `user: null`；双跑契约测试全部通过。

### 3.3 P2 性能、资源管理与测试盲区优化

#### `[C-P2-1]` Range 流代理与优雅停机的性能及边界隐患
- **模块与证据**：`crates/biliwave-server/src/handlers/media.rs:171,466-487,695-724`、`crates/biliwave-server/src/state.rs:95-99,385-413`、`crates/biliwave-server/src/server.rs:169-176,238-263`
- **现状与根因**：Axum 自动将 `HEAD` 路由执行完整 `GET` handler 后丢弃 Body，导致 `HEAD /api/stream/{id}` 触发 `resolve_audio_url`、`spawn_background_cache` 与完整拉流；`ReaderStream::new` 默认 4 KB 缓冲过小，`download_audio_to_cache` 无 `BufWriter`；`state.http` 无 `read_timeout`；`shutdown()` 在有活跃长连接流时无超时兜底且代理流不感知 `state.cancel`；`start_server` 未强校验 `bind_addr.ip().is_loopback()`。
- **改造方案**：显式处理 `Method::HEAD`（仅返元数据头不触发后台缓存）；读流与写盘缓冲提升至 64 KB（`ReaderStream::with_capacity` + `BufWriter::with_capacity`）；`state.http` 增加 `.read_timeout(Duration::from_secs(30))`；代理流监听 `CancellationToken`，`shutdown()` 设 3s 超时后 `abort()`；默认拒绝非回环监听地址。
- **验收标准**：活跃长流下 `shutdown()` ≤ 3s 确定性返回；`HEAD /api/stream/{id}` 不触发后台缓存任务；非回环绑定被默认拒绝。

#### `[C-P2-2]` 歌词检索最坏阻塞 288 秒、歌词缓存非原子写、核心层缺少 `track_id` 路径穿越纵深防御
- **模块与证据**：`crates/biliwave-core/src/lyrics.rs:220-243,587-594,624-631,941-1060,1088-1181`、`crates/biliwave-core/src/cache.rs:110-142`、`crates/biliwave-ffi/src/lib.rs:550-553`
- **现状与根因**：`search_netease_candidates`（`lyrics.rs:941-1060`）对最多 6 query × 6 首歌串行请求（单次超时 8s，最坏 288s）；`LyricCache::write_payload`（`lyrics.rs:624-631`）使用非原子 `fs::write`；`parse_lrc_lines`（`lyrics.rs:224-241`）用 O(N×M) 线性匹配译文；`is_safe_track_id` 仅在 `biliwave-server/src/handlers/mod.rs:137` 校验，未下沉到 `CacheManager` / `LyricCache`，导致 `biliwave-ffi::delete_lyrics` 等路径缺乏纵深防御。
- **改造方案**：多源候选拉词改为有限并发（4）+ 总时间预算（10s）；`LyricCache::write_payload` 改用同目录临时文件原子替换；译文时间戳匹配改二分查找；在 `CacheManager` 与 `LyricCache` 统一拒绝含 `/`、`\`、`..`、`\0` 的 `track_id` / `cache_key`。
- **验收标准**：手动搜词耗时受 10s 预算约束；非法 `track_id`（如 `../x`）在 `CacheManager`、`LyricCache`、`biliwave-ffi` 全入口均被拒绝。

#### `[C-P2-3]` 外部 `yt-dlp` 调用无超时与 `kill_on_drop`，且缺少运行期配置路径入口
- **模块与证据**：`crates/biliwave-server/src/handlers/extras.rs:129-174`、`crates/biliwave-server/src/config.rs:79,140`
- **现状与根因**：`resolve_via_ytdlp` 的 `command.output().await` 无超时且未设 `kill_on_drop(true)`，外部进程卡死会残留僵尸进程；`yt_dlp_path` 仅能启动时静态传入，无法通过 `PATCH /api/settings` 动态生效（偏离 ADR-004 预留配置位承诺）。
- **改造方案**：增加 `kill_on_drop(true)` 与 20s 超时控制；支持从 `Settings.extra["ytDlpPath"]`（校验存在且为 `.exe`）动态读取并回退 `ServerConfig.yt_dlp_path`。
- **验收标准**：超时模拟下外部进程自动终止无残留；在设置修改 `ytDlpPath` 后无需重启即可解析非 B 站链接。

#### `[C-P2-4]` 自动化测试盲区：缺乏 Python vs Rust 双跑契约对照与 FFI/故障负向覆盖
- **模块与证据**：`tests/contract/test_server_baseline.py`、`crates/biliwave-server/tests/*.rs`、`crates/biliwave-ffi/src/lib.rs:855-1108`、`Cargo.toml:1-6`
- **现状与根因**：契约测试仅跑 `server.py`（15 用例），未参数化双跑 `biliwave-server`；`biliwave-ffi` 独立 workspace 仅 3 个离线测试，零网络/MockServer/`cid == 0` 覆盖；缺失 9 类关键故障与安全负向用例。
- **改造方案**：详见 **§6.2 自动化测试体系升级**。
- **验收标准**：同一套参数化契约套件双跑通过 Python 与 Rust；`biliwave-ffi` 与 9 类安全/故障负向回归测试全部纳入 CI。

---

## 4. Windows 桌面端（Tauri v2 + Web 前端）与 v1 基线改进计划

本章聚焦 Windows 单端内部体验与代码质量，共覆盖 **18 项问题（P0 × 4、P1 × 10、P2 × 4）**。

### 4.1 Windows 桌面壳原生交互（`desktop/`）

#### `[D-01]` [P0] 「关闭主窗口最小化到托盘」设置未持久化，重启后强制恢复开启
- **版本/模块与证据**：v2 Tauri 壳；`desktop/src-tauri/src/lib.rs:30-39,76`、`desktop/src-tauri/src/tray.rs:24-64`、`web/app.js:2003-2031`
- **现状与根因**：`TrayBehaviorState` 仅在内存保存 `AtomicBool`（默认 `true`），`set_close_to_tray` 命令不落盘；启动时 `lib.rs:76` 固定 `TrayBehaviorState::default()`。用户取消勾选并保存后，重启点击主窗口 `×` 仍缩进托盘，违背 ADR-004 D3。
- **改造方案**：在 `library.json` 的 `settings.closeToTray`（复用 `crates/biliwave-core/src/library.rs:105` 的 `extra` 或显式可选字段）持久化该布尔项；`lib.rs` 启动加载曲库后即初始化 `TrayBehaviorState`；前端 `saveSettingsBtn` 同步写入 `/api/settings` 与调用 `set_close_to_tray`。
- **验收标准**：取消勾选「最小化到托盘」→ 保存 → 彻底退出并重启 `BiliWave.exe` → 打开设置确认仍为关闭，点击 `×` 直接退出且任务管理器零残留进程。

#### `[D-02]` [P1] 桌面启动异常静默闪退、残留死路径与前端首次连接失败无重试
- **版本/模块与证据**：v2 Tauri 壳 + Web；`desktop/src-tauri/src/main.rs:2`、`desktop/src-tauri/src/lib.rs:84-135`、`web/app.js:2600`
- **现状与根因**：① Release 启用 `windows_subsystem = "windows"` 无控制台，`setup` 闭包若因便携版放只读目录、DPAPI 异常或端口绑定失败返回 `Err`，进程直接静默闪退；② `lib.rs:96` 固定传 `.with_web_dir(exe_dir.join("web"))`，打包后安装/便携目录并无 `web/` 死路径；③ `web/app.js:2600` 的 `loadLibrary().then(() => startVisualizerLoop())` 无 `.catch()`，本地服务异常时卡空白无重试入口。
- **改造方案**：在 `lib.rs` 捕获 `setup` 失败并弹出原生 Win32 `MessageBoxW` 中文排查指引（含目录权限说明）；仅当 `exe_dir.join("web").is_dir()` 时挂载 `web_dir`；前端补齐 `loadLibrary()` 错误态 Banner + 「重新连接」按钮及周期 `/api/health` 探测。
- **验收标准**：在只读目录放 `portable.flag` 启动弹出明确中文权限提示而非静默闪退；模拟 `/api/library` 500 时页面展示错误条与可用的重试按钮。

#### `[D-03]` [P1] 系统托盘菜单与桌面原生交互缺口（无曲目状态同步、无首次进托盘引导、缺 `yt-dlp.exe` 配置位）
- **版本/模块与证据**：v2 Tauri 壳 + Web；`desktop/src-tauri/src/tray.rs:78-129,132-149`、`desktop/src-tauri/src/lib.rs:93-97`、`scripts/build_windows.ps1:155`、`web/index.html:499-548`
- **现状与根因**：① 托盘 tooltip 固定 `"BiliWave"`、右键菜单静态 5 项，不显示当前播放曲名/歌手与动态「播放/暂停」态；② 首次点关闭缩进托盘无提示，用户易误以为卡死/闪退；③ ADR-004 与便携版 `README-portable.txt`（`build_windows.ps1:155`）承诺提供外部 `yt-dlp.exe` 路径配置，但 `lib.rs:93-97` 未传入且设置弹窗无对应输入项。
- **改造方案**：新增 Tauri 命令 `update_tray_playback(title, artist, is_playing)` 动态更新托盘 tooltip 与菜单首行曲目/播控文案；首次缩进托盘弹一次性引导提示（记入 `settings.trayHintShown`）；设置面板增补可选「外部 `yt-dlp.exe` 路径」字段（联动 `C-P2-3`）。
- **验收标准**：播歌时悬停托盘图标与右键首行展示当前歌名及状态；首次关窗进托盘有引导提示；填入有效 `yt-dlp.exe` 路径后可解析非 B 站链接。

#### `[D-04]` [P2] 全局快捷键无冲突提示/开关，且浅色系统下原生白色标题栏与深色液态玻璃 UI 割裂
- **版本/模块与证据**：v2 Tauri 壳；`desktop/src-tauri/src/shortcuts.rs:33-57`、`desktop/src-tauri/src/lib.rs:114-130`、`README.md:77-88`
- **现状与根因**：`shortcuts.rs:42` 静默吞掉 `Ctrl+Alt+Space/Left/Right` 注册失败错误且无开关/说明；`lib.rs:124` 仅设 `.decorations(true)` 而未指定 `.theme(Some(tauri::Theme::Dark))` 与深色 `.background_color(...)`，Windows 浅色主题下出现刺眼白色标题栏及冷启动白屏闪烁。
- **改造方案**：暴露全局快捷键注册状态与开关至设置页（说明冲突快捷键）；窗口构建显式指定 `.theme(Some(tauri::Theme::Dark))` 与 `#08080b` 背景色，消除标题栏色差与首帧白闪。
- **验收标准**：Windows 浅色系统主题下标题栏保持深色、冷启动无白闪；设置页可见全局快捷键状态并支持开关。

### 4.2 Web 前端交互逻辑与代码架构（`web/`）

#### `[W-01]` [P0] 切歌、音质热切与 MV 同步存在竞态与事件监听泄漏，且播歌失败无重试/自动跳过
- **版本/模块与证据**：v1/v2 共用 `web/app.js:469-484,1063-1100,1282-1304`
- **现状与根因**：
  1. `playQueueIndex` 无递增序号校验：快切 A→B 时 A 的 `audio.play()` 抛 `AbortError` 落入 `catch`（L1094-1099），错误把正在加载的 B 置为 `isLoading=false; isPlaying=false` 并弹误报 Toast。
  2. `hotReloadCurrentStream`（L478-482）和 `ensureMvVideoSynced`（L1291-1297）用局部变量挂载 `loadedmetadata` 监听未清理，连续切清晰度/切歌导致旧监听把进度拉回旧时间点。
  3. 播歌失败仅 Toast 即停播，遇下架/风控视频无法重试或跳下一首。
- **改造方案**：引入单调递增 `playToken` 校验并忽略过期回调/中断 `AbortError`；改用可取消的单一监听器槽位（或 `AbortController`）；注册 `audio` `error` 处理：先刷新流重试 1 次，失败计数后自动跳下一首（队列全败则停止防死循环）。
- **验收标准**：1 秒内连切 5 首无误报 Toast、无串音；连切 3 次清晰度进度不回跳；遇到失效曲目重试 1 次后自动平滑跳下一首。

#### `[W-02]` [P0] 动态开启「声波频谱 / 音量均衡」在桌面跨源场景触发 Web Audio 静音，且关闭后未真正旁路
- **版本/模块与证据**：v2 桌面端；`web/app.js:66-115,74,1079,2329-2335`、`web/index.html:708`
- **现状与根因**：Tauri 运行在 `http://tauri.localhost`，流在 `http://127.0.0.1:<port>`（跨源）。`<audio>` 初始未设 `crossOrigin="anonymous"`，播放中途于 `syncAudioProcessing()`（L74）才动态设置并建 `MediaElementAudioSourceNode`，WebView2 不会重发 CORS 请求，节点受污染直接输出**静音**直到下次切歌；且一旦创建 `mediaSource`，同时关闭频谱和均衡后仍永久经过 `normComp -> normGain -> analyser`，与“原盘直通”文案不符。
- **改造方案**：在 `web/index.html:708` 初始即设 `<audio crossorigin="anonymous">`（并确保 `biliwave-server` 对 `/api/stream/{id}`、`/api/cover/{id}` 的 200/206 响应在 `Origin: http://tauri.localhost` 下稳定返回精确 CORS 头，同时兼顾 `updateAmbientFromImage` 封面 Canvas 取色）；若需运行期补救则无缝 `hotReloadCurrentStream()`；两者均关闭时将 `mediaSource` 直连 `audioCtx.destination` 旁路压缩/增益节点并修正说明文案。
- **验收标准**：桌面端播歌中途反复开关「声波频谱」与「音量均衡（标准/高动态/关闭）」，全程不断流、不静音，频谱波形正常跳动。

#### `[W-03]` [P0] 桌面端无歌词空态主推必败的「本地 AI 听写歌词（501）」，且凭据说明与 DPAPI 现状矛盾
- **版本/模块与证据**：v2 桌面端；`web/app.js:1374,1388,1467-1484`、`crates/biliwave-server/src/handlers/lyrics.rs:120-129`、`web/index.html:514`（交叉引用 `G-P1-6`）
- **现状与根因**：ADR-004 决定桌面轻量化版不内置 `faster-whisper`，后端固定返回 501，但无歌词空态仍将「本地 AI 听写歌词」放首位诱导点击；同时 `web/index.html:514` 仍写 `SESSDATA` “仅存本地 `data/library.json`”，与 v2 使用 Windows DPAPI 存 `credentials.dpapi.json`（安装版在 `%APPDATA%\BiliWave`）矛盾。
- **改造方案**：`/api/health` 返回 `capabilities.whisperTranscribe`（桌面端 `false`），前端据此隐藏/禁用 AI 听写入口，优先引导「换词搜原曲 / 粘贴歌词 / 剧场 MV」；按运行形态更新 `web/index.html:514` 文案准确说明 Windows DPAPI 本地加密机制。
- **验收标准**：桌面端无歌词态不再出现必报 501 的无效按钮；设置弹窗文案与实际存储加密方式一致。

#### `[W-04]` [P1] 播放引擎与交互状态机多处缺陷：拖拽高频 Seek、SMTC 暂停滞后、MV 无降级、掐头去尾 3 处 Bug
- **版本/模块与证据**：v1/v2 共用 `web/app.js:1148-1156,1174-1194,1214-1268,1282-1304,1531-1541,1892-1900`
- **现状与根因**：
  1. 进度条拖拽 `mousemove`（L1256,L1262）逐帧写 `audio.currentTime`，单次拖动触发数十次网络 Range 请求；
  2. `navigator.mediaSession.playbackState` 仅在 `timeupdate` 更新（L1228），`pause`/`ended` 未同步，导致 Windows SMTC 卡片暂停后仍显播放态；
  3. `mvVideo` 未绑定 `error` 监听，HEVC 解码失败或流失效时黑屏却仍显示「MV 同步中」；
  4. **掐头去尾 3 处 Bug**：右键「设置掐头去尾」（L1892-1900）打开沉浸页未切至 `trim` Tab；`playPrev()`（L1150）未扣 `track.trimStart`，片头 >4s 时永远无法切上一首；`timeupdate` 触发 `trimEnd`（L1219）无防重入锁导致连跳两首。
- **改造方案**：拖拽改 Pointer Events + `setPointerCapture`，拖动仅预览、`pointerup` 提交 1 次 Seek；在 `play`/`pause`/`ended` 同步更新 `mediaSession.playbackState`；为 `mvVideo` 增 `error` 降级（先降清 80/64 重试一次，再回退封面模式并 Toast）；修复右键直达 `trim` Tab、`playPrev()` 减 `trimStart` 与 `trimAdvancingTrackId` 防连跳锁。
- **验收标准**：拖拽松手仅发 1 次 Range 请求；暂停后系统媒体卡片立即切暂停态；右键「设置掐头去尾」直达裁剪面板；片头 20s 时在 21s 点上一首可切前曲；到片尾裁剪点只跳 1 首。

#### `[W-05]` [P1] 歌词手动滚动与自动居中冲突、缺无时间戳降级与重置词源入口
- **版本/模块与证据**：v1/v2 共用 `web/app.js:1396-1416,1486-1501`、`crates/biliwave-server/src/server.rs:112`
- **现状与根因**：`syncLyricsProgress`（L1499）每次切行无条件 `scrollIntoView` 打断用户手动翻词；无时间戳歌词（全 `time === 0`）点击误跳回 `0:00`；后端已有 `DELETE /api/tracks/{id}/lyrics`，前端无入口清除误绑歌词。
- **改造方案**：监听 `#lyricsScroll` 的 `wheel`/`touchstart`/`pointerdown` 设置 4 秒冷却窗并悬浮「回到当前句」按钮；全 `time === 0` 切换纯文本静态模式；歌词工具栏新增「重置词源」按钮调用 `DELETE /api/tracks/{id}/lyrics` 并重载。
- **验收标准**：手动翻词 4 秒内不被强拉回；纯文本歌词不显 `0:00` 且点击不回跳；重置词源可恢复自动匹配。

#### `[W-06]` [P1] 单文件巨石架构（2,600 行）、高频全量 DOM 重建与 60fps 永久空转 rAF
- **版本/模块与证据**：`web/app.js:142-191,684-746,880-885,1174-1189,2287-2290,2418-2425`
- **现状与根因**：播放/暂停、收藏、歌词偏移等轻量操作均调 `renderAll()` → `listEl.innerHTML = ""` 全量销毁重建曲目行，大曲库掉帧闪烁；`quickInput` 无防抖；`startVisualizerLoop()`（L142-191）启动后永久 60fps 空转 rAF，即使关频谱或缩进托盘也不停；全部逻辑堆砌在单文件 2,600 行 `app.js`。
- **改造方案**：拆分细粒度局部 DOM 更新（播/停仅改受影响行与 Dock；收藏仅改心形与计数；偏移仅改歌词区）；`quickInput` 加 150ms 防抖；超 200 首曲库引入轻量虚拟滚动（按 62px 行高）；rAF 改为仅在 `visualizer && sheetOpen && !document.hidden` 时调度；按零构建原生 ES Module（`<script type="module">`）拆分为 `api.js`、`store.js`、`player.js`、`lyrics.js`、`views/`、`modals/`。
- **验收标准**：1,000 首曲库播放/暂停帧耗 <8ms 且不重建无关行；关闭频谱或最小化至托盘后 DevTools 无持续 rAF 回调。

#### `[W-07]` [P1] 曲库/歌单管理缺口，且高危/异步操作缺二次确认、进度反馈与防重提交
- **版本/模块与证据**：`web/index.html:160-171,614-625`、`web/app.js:996-1005,1582-1612,1801-1826,1920-1925,1971-1982,2353-2381,2489-2518`
- **现状与根因**：缺列表排序、多选批量操作、歌单重命名（后端 `PATCH /api/playlists/{id}` 已就绪）与歌单曲目拖拽排序；删除歌单（L2353）与删除曲目（L1920，同步删本地文件与缓存）无二次确认；批量导入/清理/上传/登出等按钮无禁用态与 `try/catch`，收藏夹导入耗时 10–30s 极易重复提交；`loadFavFolderItems` 点击「加载更多」（L1595-1608）覆盖先前取消勾选状态；切视图不清空搜索词且空过滤结果区域全空白（L637）。
- **改造方案**：封装统一异步执行器 `withBusy(btn, loadingText, fn)`；删除曲目/歌单加二次确认弹窗；补齐排序、歌单重命名、多选批量栏、收藏夹翻页 `Set` 保持勾选；无搜索匹配展示空态与「清空筛选 / 回车搜 B 站」快捷操作。
- **验收标准**：批量导入期间按钮禁用且双击不重复入库；收藏夹加载更多保留取消勾选状态；删歌/删歌单有确认框；空搜索有明确空态引导。

#### `[W-08]` [P1] 快捷键修饰键冲突、弹窗 `Esc`/遮罩关闭不一致、扫码轮询竞态与右键菜单越界
- **版本/模块与证据**：`web/app.js:1854-1872,2014-2016,2129-2167,2366-2368,2527-2540`
- **现状与根因**：① `keydown`（L2527-2540）未排除 `e.ctrlKey || e.metaKey`、`select` 及弹窗态，按 `Ctrl+F` 误弹沉浸页、`Ctrl+M` 误静音；② `Esc` 不关闭 7 个 Modal、右键菜单与浮层，且 `settingsModal`/`playlistModal` 漏配点遮罩关闭；③ `startQrLogin()`（L2129-2167）在请求返回前切 Tab/关窗仍会遗留孤立 `setInterval` 且轮询无并发锁；④ 右键菜单（L1870-1871）无下界钳制与最大高度滚动，歌单多时冲出视口顶部。
- **改造方案**：统一 Modal/浮层栈管理（`Esc` 关闭最顶层、任意弹窗打开时暂停单键热键、统一遮罩关闭）；`keydown` 忽略修饰键与表单控件；扫码增加 `qrSessionSeq` + `pollingInFlight` 防重入；右键菜单加 `max-height: calc(100vh - 24px); overflow-y: auto;` 与 `Math.max(8, ...)` 钳制。
- **验收标准**：所有 Modal/浮层均支持 `Esc` 与点外部关闭；`Ctrl+F` 不再误触沉浸页；20 个歌单下屏幕底部右键菜单完整可见且可滚；快切扫码/Cookie Tab 零残留轮询。

#### `[W-09]` [P2] 删除曲目残留队列、音量拖动高频写盘与本地曲目误显清晰度菜单
- **版本/模块与证据**：`web/app.js:410-448,1920-1925,2337-2343,2536-2537`
- **现状与根因**：删曲目未同步清理 `state.queue`（后续切歌报 404）且删当前曲未停播/停 MV；拖动音量与按 `↑`/`↓` 每次无防抖触发 `PATCH /api/settings` 原子写盘，调大音量未解除 `audio.muted` 与同步 `#muteBtn.active`；播本地音频时 `#qnTriggerBtn` 仍显示 B 站 4K/1080P 菜单。
- **改造方案**：删曲目同步剔除队列并修正 `currentIndex`（删当前曲则重置播控）；音量持久化加 300ms 防抖并双向同步静音态；非 B 站曲目隐藏/禁用清晰度切换菜单。
- **验收标准**：拖动音量松手后仅发 1 次 `PATCH /api/settings`；静音后拉大音量自动恢复出声；删除队列曲目不再播到 404。

### 4.3 Web UI 外观、视觉、响应式与无障碍（`web/`）

#### `[U-01]` [P1] 窄窗口（含最小窗口 `960×640`）与高 DPI 下 Dock 溢出、沉浸页遮挡及侧栏/顶栏挤压
- **版本/模块与证据**：`desktop/src-tauri/src/lib.rs:121`、`web/style.css:434-456,986-988,1445-1449,1612,1735-1740,1927-1932`
- **现状与根因**：
  1. `dock-inner` 在 `>960px` 固定 `225px 1fr 236px`，在 `961~1120px` 宽度中栏被挤压重叠；`<=960px`（L1930）右列缩至 `135px` 但 `.dock-right` 实际宽 ~236px 直接裁切溢出；
  2. 沉浸页 `.lyrics-viewport`（L1737）与 `.sheet-queue`（L1612）写死 `height: 310px`，在 `640px` 最小高度或 150% DPI 下总高 >660px，歌词底部与换词抽屉被 Dock 遮挡；
  3. `.stage-header` 无 `flex-wrap: wrap`，推荐页 5 项分段器在 `960~1100px` 挤压标题；
  4. 侧栏常驻 3 行署名卡片叠加搜索/导航/登录卡占 ~540px，导致 `640px` 高度下 `playlist-scroll` 可视区不足 2 行。
- **改造方案**：`dock-inner` 改为弹性 `minmax(160px, 225px) minmax(280px, 1fr) auto` 并在窄宽收敛均衡文字/收窄音量条；沉浸页 `.sheet-info-col` 改为 flex 自适应剩余高度（`flex: 1; min-height: 160px; height: auto;`）；`.stage-header` 增加 `flex-wrap: wrap`；结合第 2 章将侧栏 3 行常驻署名收敛为轻量「关于」按钮，大幅释放歌单可视高度。
- **验收标准**：在 `960×640`、`1280×820`、`1920×1080 @ 150% DPI` 三档视口下核验主界面、推荐页、沉浸页（含频谱与换词抽屉），均无横向溢出、无按钮重叠、无内容被 Dock 遮挡。

#### `[U-02]` [P1] 次级文字对比度不足、键盘焦点环缺失与多层大半径模糊 GPU 合成开销过高
- **版本/模块与证据**：`web/style.css:7,39-77,90-96,157,979-982,1385-1387,1759-1760`
- **现状与根因**：`--text-3: rgba(255,255,255,0.36)` 对比度不足 2.5:1（远低于 WCAG AA 4.5:1）；全站缺少 `:focus-visible` 且输入框写死 `outline: none`；背景 3 个最大 `62vw` 光球同时 `filter: blur(135px)` + `will-change` + 无限动画，前景叠加 3 层大面积 `backdrop-filter: blur(46px~70px)`，轻薄本核显 GPU 占用高且未响应 `prefers-reduced-motion`。
- **改造方案**：提升 `--text-3` 至 `rgba(255,255,255,0.54)`、`--text-2` 至 `0.72`；全站补充统一 `:focus-visible` 焦点环；用径向渐变替代 `filter: blur(135px)` 巨型光球，窗口不可见时暂停背景动画并支持 `@media (prefers-reduced-motion: reduce)`。
- **验收标准**：正文/辅助文字对比度 ≥ 4.5:1；Tab 导航全程可见焦点环；开启系统减少动画自动降级；空闲播歌 GPU 占用显著下降。

#### `[U-03]` [P2] 骨架屏/裂图占位缺失、控件风格混杂与文案中英混杂/浏览器假设
- **版本/模块与证据**：`web/index.html:169,226,294,317,514,539,591,648`、`web/app.js:130,792,890,1374-1377,2395`、`web/style.css:1197,1219,1242,1348`
- **现状与根因**：推荐/搜索加载仅显示纯文字（`app.js:890`）无骨架屏；封面无 `onerror` 降级；Dock 混用 Apple 红 `#fa2d48`、B 站蓝 `#00aeec` 与粉红 `#fb7299`，托盘开关用原生 `<input type="checkbox">`（`index.html:539`），按钮混用彩色 Emoji 与线性 SVG；文案残留全英文 kicker、`LOCAL AUDIO`、`Unknown`、写死“电脑 **Edge** 里”（`index.html:591`）及首屏 `均衡:关`→`音量均衡` 跳字。
- **改造方案**：增补脉冲骨架卡片与封面 `onerror` 音符占位；托盘开关升级为液态玻璃 Switch，彩色 Emoji 替换为统一线性 SVG；收敛强调色层级；全面中文化并对齐首屏文案、移除 Edge 限定假设。
- **验收标准**：首屏与切页无跳字、无裂图框；全站表单/图标风格统一为液态玻璃视觉体系。

### 4.4 v1 Python 基线与 v2 并存治理

#### `[L-01]` [P1] 根目录遗留 v1 `BiliWave.exe` 同名冲突，且 v1 启动链路存在白屏与僵尸进程风险
- **版本/模块与证据**：`BiliWave.exe`（根目录 73 KB）、`launcher.cs:104-163`、`run.bat:24-31`、`build_exe.bat:9`、`desktop/src-tauri/tauri.conf.json:4`、`crates/biliwave-server/src/handlers/library.rs:42`（交叉引用 `G-P1-1` / `G-P1-2`）
- **现状与根因**：根目录 Git 跟踪旧版 73 KB C# 启动器 `BiliWave.exe`（依赖 Python + Edge `--app`），与 v2 独立安装包/便携版产物同名；`run.bat:24-26` 优先拉旧 `BiliWave.exe`，否则先开浏览器再起 `server.py`（必闪连接失败页）；`launcher.cs:104-128` 仅测 18790 端口开放不检 `/api/health` 且关窗后 `pythonw.exe` 永久残留；多处版本号在 `1.0.0`/`2.0.0`/`2.0.1` 间漂移。
- **改造方案**：移除根目录 Git 跟踪的预编译 `BiliWave.exe`，保留只读 `server.py` 作为契约基线，将 `launcher.cs`/`build_exe.bat`/`run.bat` 归档至 `legacy/`（若保留开发脚本则改为先轮询 `/api/health` 再开浏览器）；统一全仓版本号。
- **验收标准**：仓库根目录无旧版 `BiliWave.exe` 二进制误导用户；开发文档清晰区分 v1 只读对照基线与 v2 产物。

#### `[L-02]` [P2] 前端存在 v1/v2 无谓分叉、已授权 `tauri-plugin-opener` 未接入与过时注释
- **版本/模块与证据**：`web/app.js:312,1033-1044,1774-1776`、`desktop/src-tauri/Cargo.toml:24`、`desktop/src-tauri/capabilities/default.json:8`
- **现状与根因**：① `app.js:1774-1776` 仅桌面版对解析预览封面走 `/api/img_proxy`，v1 Web 版直连 `res.cover` 易 403 裂图；② Tauri 壳已引入并授权 `tauri-plugin-opener`（`Cargo.toml:24`、`capabilities/default.json:8`），但 `openInUserBrowser`（`app.js:1033-1044`）仍全走后端 `/api/open_external`；③ `app.js:312` 残留失效注释 `dsp.js`。
- **改造方案**：v1/v2 解析预览封面统一走 `mediaUrl("/api/img_proxy?url=...")`；桌面端 `openInUserBrowser` 优先调用 `window.__TAURI__.opener.openUrl(url)` 并配合 `C-P0-1` 消除外链安全隐患；清理过时注释。
- **验收标准**：v1 与 v2 解析预览封面均无裂图；桌面端外链由 Tauri Opener 安全拉起默认浏览器。

---

## 5. Android 原生端（Compose + Media3 + FFI）改进计划

Android 端已打通 UniFFI `.so`、AndroidKeyStore AES-GCM、ZXing 扫码与 Media3 前台服务骨架，但目前仍停留在“单曲可播原型”。本章完整覆盖 **12 项问题（P0 × 3、P1 × 7、P2 × 2）**、桌面端单端能力对齐矩阵与 FFI 协作清单。

### 5.1 客户端架构、生命周期与凭据安全

#### `[A-02]` [P0] 核心与播放控制器归属 `ViewModel`，引发主线程冷启动阻塞、Rust Runtime 泄漏与重进状态割裂
- **模块与证据**：`android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt:83-88,638-642`、`android/app/src/main/kotlin/com/biliwave/android/core/UniffiCoreGateway.kt:49-70`、`android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt:119-136`
- **现状与根因**：
  1. `BiliWaveViewModel` 在主线程构造函数同步执行 `BiliWaveCoreFactory.create()` → `UniffiCoreGateway.initPaths()`，在主线程加载 `.so`、读 `library.json`、创建 Tokio Runtime 并执行 Keystore 解密与 `setCredentials()`，拖慢冷启动并有 ANR 风险。
  2. `onCleared()` 未释放 `nativeCore`（Rust `BiliWaveFfiCore` 与 Tokio Runtime 永久泄漏）；退出 Activity 再从通知栏重进会新建第二个 `BiliWaveFfiCore`，两份 `LibraryStore` 并发覆写同一 `library.json`。
  3. `PlaybackController.connect()`（L119-136）连上仍在后台播放的 `BiliWavePlaybackService` 后，未反向同步 `currentMediaItem`、`isPlaying`、`currentPosition`、`duration` 与队列，导致重进后 MiniPlayer 消失、前台显未播而后台仍在出声。
- **改造方案**：
  - 新增进程级 `BiliWaveApplication`（或轻量单实例容器）统一持有 `CredentialStore`、`BiliWaveCoreGateway` 与 `PlaybackController`；`initPaths` 下沉至 `Dispatchers.IO` 异步初始化并向 UI 暴露 `Loading / Ready / Error` 状态；
  - `PlaybackController.connect()` 连接 `MediaController` 成功后立即按 `currentMediaItem?.mediaId` 与时间线回填 `PlaybackUiState` 及歌词；轻量化持久化最近队列/索引/进度（DataStore/SharedPreferences）以支持进程被杀后冷启恢复。
- **验收标准**：播歌时退出 Activity 或系统回收 Activity 后从通知栏点回，MiniPlayer 与进度条即时与后台一致；全进程仅存在 1 个 `BiliWaveFfiCore` 实例；StrictMode 检测主线程零磁盘/Keystore IO。

#### `[A-08]` [P1] 协程并发竞态、异常静默吞没与主线程凭据/文件 IO
- **模块与证据**：`PlaybackController.kt:272-289,291-372`、`BiliWaveViewModel.kt:118-131,136-138,319-358,377-409,444-482,588-596`、`UniffiCoreGateway.kt:284-290,298-303,313`、`LocalDemoCoreGateway.kt:44-485`
- **现状与根因**：① `loadAndPlayQueue` 与 `loadLyricsForTrack` 未取消前一个 `Job`，快切 A→B 时 A 的慢网络结果覆写 B 的流与歌词；② ViewModel 中 12+ 处 `runCatching` 无 `.onFailure`，错误静默吞没；`UniffiCoreGateway.loginWithCookie`（L298-303）在远程校验失败（含无效 Cookie）时静默回退本地保存并提示成功；③ `loginWithCookie/logout` 切 IO 前在主线程调 Keystore，`importAndPlayLocalAudio` 在主线程调 `File.exists()`，`LocalDemoCoreGateway` 全量文件 IO 在主线程执行。
- **改造方案**：为播放、歌词、搜索、收藏夹分别维护可取消 `Job`（新请求先 `cancel()`）；补齐全部 `.onFailure` 错误提示与错误态；`loginWithCookie` 明确区分「网络不可达」与「Cookie 无效（-101）拒绝保存」；所有 Keystore 与文件读写统一包裹在 `withContext(Dispatchers.IO)`。
- **验收标准**：快切 10 首在线曲目后最终播放流与歌词严格归属最后点击曲目；填入无效 `SESSDATA` 明确提示校验失败而非假成功。

#### `[A-10]` [P1] Keystore 凭据异常无自愈且未在 Android 12+ 设备迁移规则中显式排除
- **模块与证据**：`android/app/src/main/kotlin/com/biliwave/android/security/AndroidKeystoreCredentialStore.kt:58-75,180-198`、`android/app/src/main/res/xml/data_extraction_rules.xml:1-19`
- **现状与根因**：`save()` 未捕获 `KeyPermanentlyInvalidatedException`/`UnrecoverableKeyException` 等密钥损坏异常（系统升级后可能导致永久无法登录）；`load()` 解密失败不清理坏密文；`data_extraction_rules.xml` 仍为注释模板，未在 `<device-transfer>` 排除 `biliwave_secure_credentials.xml`（Android 12+ 换机传输不受 `allowBackup="false"` 约束）。
- **改造方案**：捕获不可恢复 Keystore 异常时删除旧别名重建密钥并清空坏密文，引导用户重新登录；在 `data_extraction_rules.xml` 的 `<cloud-backup>` 与 `<device-transfer>` 均显式 `<exclude domain="sharedpref" path="biliwave_secure_credentials.xml" />`。
- **验收标准**：单测覆盖坏密文与密钥失效自愈重建；`data_extraction_rules.xml` 通过 Android Lint 校验。

### 5.2 Media3 播放引擎与系统级媒体交互

> **关联实测故障**：Android 真机实测的「发现/搜索/收藏夹曲目 `cid == 0` 播歌必报 `-400 请求错误`、`detail=` 泄露与虚假 `Hi-Res` 徽章」详见 **§1.5（`[P0-0]`）**，将在 Batch 0 优先热修；本节聚焦 Media3 队列、长合集流过期恢复、裁剪坐标与离线缓存闭环。

#### `[A-01]` [P0] 后台/锁屏队列断层：仅当前在线曲目推入 ExoPlayer，导致播完单曲循环、锁屏/蓝牙切歌失效
- **模块与证据**：`android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt:98-103,187-197,255-269,345-361`、`android/app/src/main/kotlin/com/biliwave/android/playback/BiliWavePlaybackService.kt:48,54-72`
- **现状与根因**：
  1. `loadAndPlayQueue`（L349-357）仅将「当前曲目 + 有 `localPath` 的本地曲目」推入 `ExoPlayer` `mediaItems`，其余 B 站在线曲目全被跳过，纯 B 站曲库下 `mediaItemCount == 1`。
  2. `BiliWavePlaybackService.kt:48` 与 `PlaybackController.kt:259` 在 `SEQUENCE` / `SHUFFLE` 模式下均设 `repeatMode = Player.REPEAT_MODE_ALL`，导致 `mediaItemCount == 1` 时永远不触发 `STATE_ENDED` 而死循环单曲（L98-103 自动切歌成为死代码）。
  3. 锁屏/蓝牙 AVRCP 点击下一首/上一首时，`ForwardingPlayer`（L55-71）见 `mediaItemCount == 1` 直接重播当前曲；混排 ≥2 首本地歌时 `skipNext()`（L189-191）直接跳过所有在线曲目。
- **改造方案**：
  - 将 `BiliWaveCoreGateway` 升为进程级单例，在 `BiliWavePlaybackService` 引入 Media3 `ResolvingDataSource.Factory`：队列全部曲目均以自定义占位 URI（如 `biliwave://track/{trackId}`）载入 `ExoPlayer` Timeline；当 ExoPlayer 准备或切换至某曲目时，在 `resolveDataSpec` 中按需调 `gateway.resolveAudioStream(trackId)` 解析真实 CDN URL 并注入请求头；
  - `ForwardingPlayer` 重写 `getAvailableCommands()`，保证队列 >1 首时始终向系统广播 `COMMAND_SEEK_TO_NEXT` / `COMMAND_SEEK_TO_PREVIOUS`。
- **验收标准**：纯 B 站 5 首曲目队列锁屏静置，第 1 首播完自动切第 2 首；锁屏通知栏与蓝牙耳机可连续切全部在线/本地混排曲目；划掉 Activity 后后台仍可持续连播。

#### `[A-03]` [P0] 音频流过期 URL 无自动刷新与错误恢复，且 `StreamHeaderRegistry` 内存无限增长
- **模块与证据**：`android/app/src/main/kotlin/com/biliwave/android/core/Models.kt:239`、`android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt:108-116`、`android/app/src/main/kotlin/com/biliwave/android/playback/BiliHttpDataSourceFactory.kt:21-38,77-86`
- **现状与根因**：`ResolvedStream.expiresAtEpochSec`（40 分钟过期）从未被 Android 侧检查（如 `P0-0` 实测的 49:32 长合集在后段播放或暂停续播即极易撞上过期）；`onPlayerError`（L108-116）遇 CDN 403/410 签名过期或弱网断流仅报错停播；`StreamHeaderRegistry.headersByUri` 无上限淘汰，长期累积含敏感 `Cookie` 的映射且 302 跳转后可能匹配不到原 URL 头。
- **改造方案**：在 `ResolvingDataSource` 基于 `expiresAtEpochSec` 提前刷新；`onPlayerError` 捕获 403/410 或瞬态网络异常时记录 `lastPositionMs`，调用 `resolveAudioStream(trackId, forceRefresh = true)`（联动 `C-P1-5`）并有限次数（最多 2 次退避）执行 `prepare + seekTo(lastPositionMs) + play`；`StreamHeaderRegistry` 改为按 `trackId` 的有界 LRU（容量 32），仅向可信 B 站域名附带凭据。
- **验收标准**：暂停超 40 分钟或模拟 403 后点击播放自动重拉有效流并断点续播；连续切歌 100 次后 `StreamHeaderRegistry` 大小不超过上限。

#### `[A-04]` [P1] `trimStart`/`trimEnd` 与 ExoPlayer `ClippingConfiguration` 双重叠加，致开播偏移、拖动错乱与歌词全篇错位
- **模块与证据**：`android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt:167-174,365,392-399,422,431`
- **现状与根因**：`buildMediaItem`（L392-399）启用 `ClippingConfiguration(startPositionMs, endPositionMs)` 后，ExoPlayer 暴露的 `currentPosition`/`duration` 已变为以 `bounds.startMs` 为 0 的**相对坐标**；但 `setMediaItems(..., bounds.startMs)`（L365）又传了一次 `bounds.startMs` 使起播点成 `2 * trimStart`，`seekTo()`（L171）传入绝对坐标，进度轮询 `hasReachedTrimEnd`（L422）与歌词同步 `activeLyricIndex`（L431）均误用相对坐标对比原曲绝对轴，整首歌词慢 `trimStart` 秒。
- **改造方案**：统一坐标系——保留 `ClippingConfiguration` 时初始位置传 `0L`，UI 展示/Seek/歌词同步统一换算 `absolutePosMs = bounds.startMs + playerPosMs`，移除冗余 `hasReachedTrimEnd` 二次截断。
- **验收标准**：`trimStart=15s, trimEnd=60s` 曲目准确从 15s 起播、60s 自动切下一首，进度条与歌词零偏差对齐。

#### `[A-05]` [P1] 「边播边缓存」开关在 Android 端完全未落地（空壳功能）
- **模块与证据**：`android/app/src/main/kotlin/com/biliwave/android/ui/screens/SettingsScreen.kt:126-146`、`android/app/src/main/kotlin/com/biliwave/android/playback/BiliHttpDataSourceFactory.kt:48-63`、`crates/biliwave-ffi/src/lib.rs:393-472`
- **现状与根因**：设置页有「边播边缓存」开关与缓存统计，但 `ExoPlayer` 直接走 `DefaultHttpDataSource`，既未接 Media3 `SimpleCache` + `CacheDataSource.Factory`，`biliwave-ffi` 也未写 `cache/audio/`，导致缓存恒为 0、无法离线播放，且缺 `maxCacheMB` 上限选择与离线筛选。
- **改造方案**：按第 8 章 `DEC-03` 二选一落地真实缓存闭环（**推荐**：在 `BiliWavePlaybackService` 用 Media3 `SimpleCache` + `LeastRecentlyUsedCacheEvictor(maxCacheMB)` 包装 `CacheDataSource.Factory`，并对齐设置页统计与清理；或由 `biliwave-ffi` 暴露静默缓存下载写 `cache/audio/`）；同步补齐上限档位选择（0/300MB/500MB/1GB/不限）与曲库页「离线已缓存」筛选/角标。
- **验收标准**：开启「边播边缓存」完整播放 1 首 B 站歌后缓存统计 >0 MB；飞行模式下可流畅重播；清理缓存后磁盘与统计归零。

### 5.3 单端核心功能闭环、交互纠偏与桌面端能力对齐矩阵

#### `[A-07]` [P1] 全屏播放页缺返回键拦截、底部导航栏 Insets 避让、点穿拦截，进度条拖拽剧烈抖动、Snackbar 被遮盖
- **模块与证据**：`android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveApp.kt:61-63,156-172`、`android/app/src/main/kotlin/com/biliwave/android/ui/components/PlayerComponents.kt:64-120,143-153,311-321`
- **现状与根因**：① `FullNowPlayingSheet` 未注册 `BackHandler`，按返回键/侧滑直接退 App，无下拉手势且外层 `Box` 未消费点击；② L151 仅有 `.statusBarsPadding()` 缺 `.navigationBarsPadding()`，底部播控被系统导航栏遮挡；③ `Slider`（L313-321）在 `onValueChange` 逐帧直接 `seekTo`，与 250ms 轮询竞争导致滑块抖动爆音；④ `SnackbarHost` 在下层 `Scaffold` 内被全屏播放页完全挡住；播控按钮未展示 `isBuffering` 加载态。
- **改造方案**：补充 `BackHandler`、垂直下拉关闭手势、外层无波纹点击拦截与 `.navigationBarsPadding()`；将 `SnackbarHost` 提升至 `BiliWaveApp` 最顶层 `Box`；`Slider` 引入本地 `draggingPos` 仅在 `onValueChangeFinished` 提交 `onSeekTo`；`isBuffering` 时显示 `CircularProgressIndicator`。
- **验收标准**：全屏播放页按返回/下拉流畅收起不退 App；三键/手势栏底部播控完整可点；拖拽进度条顺滑无回跳；全屏页内 Snackbar 正常可见。

#### `[A-09]` [P1] 发现/搜索页重复 Key 崩溃、交互逻辑错乱及配置变更重复触发分享导入
- **模块与证据**：`DiscoverScreen.kt:84-94,97-126`、`MainActivity.kt:35,50-65`、`AndroidManifest.xml:20-23`、`LibraryScreen.kt:258,301-320`、`PlaylistsScreen.kt:138,156`、`SettingsScreen.kt:356-390`、`BiliWaveViewModel.kt:576-597`
- **现状与根因**：
  1. `DiscoverScreen.kt:126` 用 `key = { "${it.bvid}_${it.cid}" }`，搜索结果 `cid = 0` 时同 BV 重复项直接抛 `IllegalArgumentException` 闪退；
  2. `DiscoverScreen.kt:118` 搜索无结果回退展示 `discoverItems`；搜索框无 `ImeAction.Search`；未登录收藏夹无引导；退出登录（`ViewModel:588-597`）未清 `favFolders/favItems`，Cookie 登录（L576-586）未刷新收藏夹；
  3. `MainActivity.kt:35` 未判 `savedInstanceState == null` 且未消费 `intent`，分享进 App 后旋屏反复触发解析；`ACTION_PLAY_LOCAL_AUDIO`（L57-63）暴露在 `exported="true"` Activity 无来源校验；`intent.type == "text/plain"`（L53）不兼容带 `charset` 的 MIME；
  4. 删歌（`LibraryScreen:258`）与删歌单（`PlaylistsScreen:138`）无二次确认；歌单内点单曲（`PlaylistsScreen:156`）误把队列切回全曲库；多 P 解析弹窗（`LibraryScreen:301-320`）不可滚动且无法勾选/建歌单；`library.json` 导入导出塞在 `OutlinedTextField` 而非系统 SAF 文件选择器。
- **改造方案**：`DiscoverScreen` 改 `itemsIndexed` 唯一复合 key，区分未搜索/加载中/无结果态并配 `ImeAction.Search`；`MainActivity` 仅冷启或 `onNewIntent` 处理并消费分享 intent、MIME 改 `startsWith("text/")`、移除生产 `ACTION_PLAY_LOCAL_AUDIO` 改为 SAF `OpenDocument` 导入本地音频（配合 `MediaMetadataRetriever` 读时长/标签）；补齐删歌/删歌单确认框、歌单内按当前歌单播放、多 P 可滚动勾选与建歌单、SAF 导入导出 `library.json` 与登录态联动刷新。
- **验收标准**：搜索空结果或重复 BV 不崩溃；分享链接导入后旋屏不再重复弹窗；歌单点第 3 首后队列严格为该歌单并从第 3 首起播。

#### 桌面端 vs Android 端单端能力对齐矩阵与 FFI 协作需求

| 能力域 | 桌面端已具备 | Android 端现状与缺口 | 优先落地建议 |
| :--- | :--- | :--- | :--- |
| **视觉与封面** | 封面/头像完整展示、封面极光取色、黑胶模式 | **缺失**：全端静态音符占位，无封面/头像与锁屏防盗链封面 | **P1 必补**（`A-06` 引入 Coil 3 + `BitmapLoader`） |
| **播放控制** | 队列面板、音质切换（`preferredQn`）、掐头去尾编辑、MV 同步、音量均衡 | **缺口大**：无队列查看/排序、全屏页无收藏按钮、无裁剪起终点编辑、无音质切换、缺移动端刚需「定时关闭」与「倍速播放」 | **P1 必补**：队列弹窗、全屏收藏、定时关闭、倍速、音质切换；**P2**：裁剪编辑 |
| **歌词闭环** | 自动匹配、点击跳唱、±0.5s 偏移、手搜换词、自贴 LRC/SRT、删除重刷 | **半成品**：仅展示与 ±0.5s 偏移；Gateway 已有 `searchLyrics`/`saveLyrics` 但未接 UI，缺换词/自贴/重刷 | **P1 必补**：接线手搜换词、自贴歌词与 `delete_lyrics` 重刷 |
| **发现与导入** | 5 大推荐频道、优先 UP 管理、换一批/分页、收藏夹一键批量建歌单、多 P 勾选、本地文件导入 | **缺口大**：推荐仅单一 feed 无分页；无优先 UP 管理；收藏夹不能批量建歌单；多 P 不可勾选；缺本地音频选择器 UI | **P1 必补**：推荐分页/下拉刷新、多 P 勾选建歌单、SAF 本地导入；**P2**：频道/UP 管理 |
| **曲库与歌单** | 曲库搜索、离线已缓存视图、行内改名/歌手、合集章节拆单曲、歌单重命名 | **缺口大**：无曲库本地搜索/排序、无曲目编辑、无拆章节 UI、无歌单重命名、无离线筛选 | **P1 必补**：曲库本地搜索、离线筛选、歌单重命名；**P2**：拆章 UI（FFI 已有 `split_chapters_json`）与改名 |
| **离线缓存** | 边播边静默缓存、容量上限选择、单曲缓存状态 | **空壳**：开关无效、实际未缓存、无容量档位选择 | **P1 必补**（`A-05` 落地真缓存闭环） |

> **需 `crates/biliwave-ffi` 同步配合的接口项**：① `resolve_audio_stream_json` 增加 `force_refresh: bool` 并自动补齐 `cid == 0`（`C-P1-5`）；② 在 Kotlin `BiliWaveCoreGateway` 暴露 FFI 已有但未接线的 `split_chapters_json`（`lib.rs:284`）、`delete_lyrics`（`lib.rs:550`）、`get_lyrics_json(refresh=true)`（`lib.rs:475`）及分页参数 `page`；③ 若补齐音质切换、优先 UP 管理或由 Rust 承接缓存，需在 FFI 新增可用音质查询、按 `order`/`up_mid` 拉推荐流、增删 `priority_ups` 与静默缓存下载接口。

### 5.4 Jetpack Compose 性能、封面加载与 Material 3 视觉外观

#### `[A-06]` [P1] 全 App 无真实封面与头像加载，且锁屏通知栏封面缺少 B 站防盗链 Header
- **模块与证据**：`android/gradle/libs.versions.toml`、`PlayerComponents.kt:86,189,389-406`、`LibraryScreen.kt:196`、`DiscoverScreen.kt:154`、`SettingsScreen.kt:89-97`、`BiliWavePlaybackService.kt:84-86`、`PlaybackController.kt:380-382`
- **现状与根因**：未引入 Coil/Glide，`ArtworkThumb` 不接收 `coverUrl`，曲库/发现/MiniPlayer/全屏页/账号卡全为静态音符占位；`MediaSession` 默认 `BitmapLoader` 直连 `hdslb.com` 缺 `Referer: https://www.bilibili.com/` 易触发防盗链导致锁屏封面空白。
- **改造方案**：引入 Coil 3（`coil-compose` + `coil-network-okhttp`），全局 `ImageLoader` 拦截器为 `*.hdslb.com`/`*.bilibili.com` 注入 `Referer` 与 `User-Agent` 并启用内存+磁盘缓存；升级 `ArtworkThumb(coverUrl, sizeDp)` 支持异步加载与渐变兜底；为 `MediaSession.Builder` 配置自定义防盗链 `BitmapLoader`。
- **验收标准**：曲库、发现页、MiniPlayer、全屏页、账号头像及锁屏通知栏均正确展示高清封面，二次滑动零重复网络请求。

#### `[A-11]` [P2] 顶层高频重组与列表/表单性能隐患
- **模块与证据**：`BiliWaveApp.kt:43`、`PlaybackController.kt:405-441`、`LibraryScreen.kt:73-77,146`、`PlaylistsScreen.kt:59-61,104,148-171`、`PlayerComponents.kt:272,409-418`
- **现状与根因**：`BiliWaveApp` 顶层收集全量 `playbackState`，每 250ms 随 `positionMs` 变化与新建 `lyrics.map { it.timeSec }` 触发整棵导航树与当前页面重组；`PlaylistsScreen` 展开歌单在单个 `LazyColumn` item 中 `forEach` 全量渲染；`LibraryScreen.visibleTracks` 未 `remember`；列表缺 `contentType` 与稳定 key；弹窗输入状态用 `remember` 旋屏丢失；`OffsetChip`（`PlayerComponents.kt:414`）高 `28.dp` 低于 M3 最小触控热区 `48.dp`。
- **改造方案**：拆分高频进度流（`PlaybackProgressState`）仅由进度条与歌词局部订阅；缓存歌词时间戳数组；歌单详情改为二级页面或独立 `LazyColumn`；补 `contentType` 与稳定 key；表单输入改 `rememberSaveable`；触控热区放大至 ≥ `48.dp`。
- **验收标准**：Layout Inspector 中播放期间 `LibraryScreen` 重组次数降为 0；500 首歌曲歌单滚动稳定 60fps+。

#### `[A-12]` [P2] Material 3 主题硬编码、默认绿色机器人图标、缺加载态/下拉刷新/关于页
- **模块与证据**：`Theme.kt:14-36`、`Color.kt:5-20`、`MainActivity.kt:30-33`、`res/values/themes.xml:3-7`、`res/drawable/ic_launcher_foreground.xml`、`ic_launcher_background.xml`、`DiscoverScreen.kt:65`、`SettingsScreen.kt:196-203`
- **现状与根因**：① 仅支持硬编码深色且多处绕过 `MaterialTheme.colorScheme` 直接用内联色值，`DiscoverScreen` 实色 `TabRow` 与玻璃质感割裂；② 启动图标仍为 **Android Studio 默认绿色网格 + 白色小机器人**；③ 发现/搜索/收藏夹/冷启无 Loading 态、下拉刷新与错误重试卡片；④ `SettingsScreen.kt:198` 缺少规范的「关于 BiliWave」与开源许可分区。
- **改造方案**：统一 `MaterialTheme.colorScheme` 语义 Token，补齐亮/暗色与可选封面动态取色，`enableEdgeToEdge` 随主题切换系统栏深浅样式；用 BiliWave 品牌图标替换自适应 `ic_launcher`（含 Android 13+ `monochrome` 单色图标）；为发现/搜索/收藏夹加 `PullToRefreshBox`、Loading 骨架与错误重试卡片；按第 2 章补齐「关于 BiliWave」卡片。
- **验收标准**：桌面显示 BiliWave 品牌图标；切换系统亮/暗主题界面与状态栏图标对比度清晰；断网进发现页展示明确错误卡片与重试按钮。

---

## 6. 工程发布、版本号治理、自动化测试与文档体系改进计划

### 6.1 构建发布、签名、版本号统一与 Git 卫生

> 注：合规 P0 项 **`[G-P0-1]`（二进制发布包未携带 `LICENSE` 及 PE 版权属性为空）** 已在第 2 章给出逐文件清单与文本模板，并在 Batch 0 最高优落地。

#### `[G-P0-2]` [P0] Android Release APK 沿用 `debug` 密钥签名且未启用 R8 代码/资源压缩
- **证据**：`android/app/build.gradle.kts:30-39`（`isMinifyEnabled = false`、`signingConfig = signingConfigs.getByName("debug")`）
- **风险**：不同构建机 `debug.keystore` 不同，公开渠道用户无法平滑覆盖升级；未开 R8 压缩导致 Release APK 体积偏大（v2.0.1 实测 `17.97 MB`）。
- **改造方案**：改造 `build.gradle.kts` 从环境变量或 `.gitignore` 忽略的 `keystore.properties` 加载正式 Release Keystore（未配置时拒绝静默回退 debug 签名或明确区分 `releaseUnsigned` 任务）；启用 R8 混淆与资源压缩，在 `proguard-rules.pro` 补齐 UniFFI / JNA、`kotlinx.serialization` 与 Media3 保留规则并做真机回归。
- **验收标准**：Release APK 由独立发布密钥签名（`apksigner verify` 通过）；开启 R8 后 APK 功能正常且体积缩减。

#### `[G-P1-1]` [P1] 全仓库版本号漂移严重（`1.0.0` / `2.0.0` / `2.0.1` 混杂），且缺乏单一版本源
- **证据**：
  - `2.0.1`：`Cargo.toml:9`、`crates/biliwave-ffi/Cargo.toml:5`、`desktop/src-tauri/Cargo.toml:3`、`desktop/src-tauri/tauri.conf.json:4`、`desktop/package.json:3`、`android/app/build.gradle.kts:18`（`versionCode = 3`）；
  - 滞留 `2.0.0`：`desktop/package-lock.json:3,9`、`README.md:10,32,39,40,46`、`scripts/verify_windows.ps1:269`、`doc/changes/2026-12-22-route-b-v2-delivery.md:1,17-18,33,36`，以及本地已编 `android/app/src/main/jniLibs/*/libbiliwave_ffi.so`（运行时仍输出 `biliwave-core 2.0.0`）；
  - 硬编码 `1.0.0`：`crates/biliwave-server/src/handlers/library.rs:42`（对应 `server.py:35` 契约）。
- **改造方案**：新增 `scripts/bump_version.ps1` 与 `scripts/check_versions.ps1`，以根 `Cargo.toml` 为单一版本源，一键同步/校验全部清单与 `package-lock.json`；升版构建流程强制重编 `.so`；通过 ADR-002 明确 `/api/health` 的 `version`/`appVersion` 策略。
- **验收标准**：`scripts/check_versions.ps1` 在 CI 中零告警通过；实测双端运行时与打包清单版本号 100% 一致。

#### `[G-P1-2]` [P1] v1 预编译二进制 `BiliWave.exe` 仍被 Git 跟踪在根目录
- **证据**：根目录 `BiliWave.exe`（73,728 B，PE VersionInfo 全空 `0.0.0.0`，来自 `f6492fa`）及 `run.bat`、`build_exe.bat`、`launcher.cs` 与 v2 发布产物同名（联动 `L-01`）。
- **改造方案**：通过 `ADR-005` 明确 v1 基线生命周期——移除 Git 跟踪的旧版 `BiliWave.exe` 二进制，保留只读 `server.py` 支撑 `tests/contract`，将 `launcher.cs`、`build_exe.bat`、`run.bat` 归档至 `legacy/`。
- **验收标准**：仓库根目录不再追踪旧版 `BiliWave.exe`；`pytest -q tests/contract` 仍稳定通过。

#### `[G-P1-3]` [P1] 缺少 Android 自动化打包脚本与 GitHub Actions CI/CD；`SHA256SUMS.txt` 易被覆盖
- **证据**：`scripts/` 仅含 Windows 脚本，无 `build_android.ps1`（手工分步导致 v2.0.1 漏重编 `.so`）；`scripts/build_windows.ps1:206-207` 直接覆写 `dist/SHA256SUMS.txt` 抹掉 Android 校验行，导致本地 `dist/` 混存 `2.0.0`/`2.0.1` 与冗余 `SHA256SUMS_2.0.1.txt`；仓库无 `.github/workflows/`。
- **改造方案**：
  - 新增 `scripts/build_android.ps1`（串联 `cargo ndk` → `gradlew.bat testDebugUnitTest assembleRelease` → 输出 `dist/BiliWave_<ver>_android-arm64.apk`）；
  - 新增 `scripts/release_checksums.ps1` 按指定版本汇总生成唯一 `dist/SHA256SUMS.txt`；
  - 搭建 `.github/workflows/ci.yml`（PR 触发：三 Cargo Workspace 测试 + pytest 契约 + Android JVM 单测 + 版本一致性校验）与 `release.yml`（Tag `v*` 触发：自动构建双端、断言内含 `LICENSE`/`NOTICE`、输出统一 `SHA256SUMS.txt` 并创建 GitHub Release）。
- **验收标准**：一条脚本命令产出最新 `.so` + Release APK；PR 触发 CI 绿灯；Tag 发版自动生成双端产物与单一校验和文件。

#### `[G-P2-1]` [P2] 三个独立 Cargo Workspace 带来维护摩擦与 20.5 GB 本地构建膨胀
- **证据**：`Cargo.toml:1`、`crates/biliwave-ffi/Cargo.toml:1`、`desktop/src-tauri/Cargo.toml:42` 三处独立 `[workspace]` 与 3 份 `Cargo.lock`（215 KB），本机 3 个 `target/` 合计占用 **20.55 GB**。
- **改造方案**：在根 `Cargo.toml` 显式声明 `exclude = ["crates/biliwave-ffi", "desktop/src-tauri"]`（或按第 8 章 `DEC-07` 评估是否并入 `biliwave-ffi`），并在开发文档说明配置共享 `CARGO_TARGET_DIR` 以削减磁盘冗余。
- **验收标准**：Workspace 边界显式化且所有 CI/开发文档均覆盖全部 3 个 Cargo 目录。

#### `[G-P2-2]` [P2] 仓库卫生细节：`.gitignore` 重复项、缺失 `.gitattributes`、`build-manifest.json` 泄露本机路径
- **证据**：`android/.gitignore:3-4,16-17` 重复声明 `local.properties` 与 `app/src/main/jniLibs/`；仓库无 `.gitattributes` 致 CRLF/LF 混用；`scripts/build_windows.ps1:214` 写入 `dist/build-manifest.json:6` 的 `sourcePath` 为本机绝对路径（含本地用户名与目录结构）。
- **改造方案**：清理 `android/.gitignore` 重复行；新增 `.gitattributes`（`* text=auto eol=lf`，`*.bat`/`*.ps1` 设 `eol=crlf`）；`build-manifest.json` 的 `sourcePath` 改为仓库相对路径。
- **验收标准**：`build-manifest.json` 零绝对盘符路径；新提交行尾符符合 `.gitattributes` 规范。

### 6.2 自动化测试体系升级（对应 `C-P2-4`）

为建立可持续回归的安全网，在现有 `cargo test` 与 `pytest` 基础上补齐 4 层闭环测试：

1. **Python vs Rust 双跑契约回归（`tests/contract/`）**：参数化 `tests/contract/test_server_baseline.py` 支持 `--target=python|rust`，针对同一套输入断言 `server.py` 与 `biliwave-server` 的 38 条路由状态码、核心字段与错误语义一致，永久锁死契约偏移。
2. **`biliwave-ffi` MockServer 网络闭环测试（含 `P0-0` 专项回归）**：在 `crates/biliwave-ffi` 引入本地 Mock HTTP Server 集成测试，覆盖 `P0-0` 全部 6 项回归用例（§1.5.6：`cid == 0` 导入回填与去重、`page=2` 多 P 存量曲目自愈与 `quality` 持久化、过期 WBI 重试、`detail=` 解包与去假 `Hi-Res` 断言），以及 `force_refresh`、结构化 `FfiError`、`create_playlist_json` 单次写盘、双语候选歌词保存、`local_path` 越界拒绝与非法 `track_id` 拦截。
3. **9 类故障与安全负向回归测试**：
   - `open_external` 含 `&`/`|`/`%COMSPEC%` 不触发子命令；
   - `img_proxy` 非 `.hdslb.com` 返 403、内网/重定向拦截、非图片 MIME 与超大体拦截；
   - `library.json` 损坏/锁冲突启动再 `shutdown` 不覆写原库并生成 `.corrupt.*.bak`；
   - 拆章共享 `cacheKey` 引用计数删除与缓存复用；
   - 越界 `local_path` 读取拒绝与删曲目不删外部文件；
   - CDN 403 自动切 `backupUrl` / 重解析；
   - WBI `-352` 自动失效重签；
   - 多文件上传中途失败回滚零孤儿文件；
   - 长连接活跃流下 `shutdown()` ≤ 3s 结束及 `HEAD /api/stream/{id}` 不触发后台缓存。
4. **打包合规与客户端单测**：在 `scripts/verify_windows.ps1` 与 Android Gradle 任务加入自动化断言——验证安装包/便携 ZIP/APK 均包含非空 `LICENSE` 与 `NOTICE` 且 PE 版本号与 `Cargo.toml` 一致；补齐 Android `AndroidKeystoreCredentialStore` 自愈、队列裁剪坐标换算与 `ResolvingDataSource` 403 重试 JVM 单测。

### 6.3 文档体系收口清单

| 编号 | 级别 | 证据位置 | 现状问题 | 收口动作 |
| :---: | :---: | :--- | :--- | :--- |
| **`G-P1-4`** | P1 | `README.md:6-12,32,39-40,46` | 顶部徽章仍写 `Platform: Windows`、`Python: 3.10+`、`Roadmap`；正文停在 `v2.0.0`；APK 体积 `17.73 MB` 与变更记录 `17.74 MB`、实测 `17.97 MB` 不一致 | 更新徽章为 `Windows \| Android`、`Core: Rust`、`MIT`、`v2.0.1`；同步版本号/实测数据；加入 §2.4 致谢与维护章节 |
| **`G-P1-5`** | P1 | `AGENTS.md:8-10,22-26` | 仍用“Phase 1/2/4 起落地”未完工语态；常用检查命令漏掉 `desktop/src-tauri`、`crates/biliwave-ffi`、`android/` 与 `verify_windows.ps1` | 改为现时态，补全 3 个 Rust Workspace + Android Gradle + Windows 验收全量命令 |
| **`G-P1-6`** | P1 | `web/index.html:514` | 仍提示 `SESSDATA` 存 `data/library.json`（与 `W-03` 联动） | 改为说明桌面端经 Windows DPAPI 加密存本地，绝不上传 |
| **`G-P2-3`** | P2 | `GLOSSARY.md:31`、`doc/adr/ADR-004-data-dirs-and-packaging-policy.md:17`、`doc/plan/2026-12-21-desktop-exe-plan.md:187-189`、`doc/changes/` | `LibraryStore` 仍写规划中；ADR-004 仍留“方案估值”；旧计划仍写未装 Android SDK/NDK；缺 `v2.0.1` 变更记录与根 `CHANGELOG.md` | 收口 3 处过时句段；根目录新增 `CHANGELOG.md`（`v1.0.0` → `v2.0.0` → `v2.0.1`）并在 `doc/README.md` 建索引 |
| **`G-P2-4`** | P2 | `doc/plan/2026-12-21-desktop-exe-plan.md:207-245` | 公开方案第 7 节混入维护者本机个人 AI Agent/Skills 工具链评估表 | 移出或删减该节，保持公开仓库文档专业度与高信噪比 |

---

## 7. 分批次实施路线图与验收门禁

> **工程执行进度**：DEC-01~DEC-07 已全部按推荐方案确认并落地执行。截至当前，**Batch 0–4 均已通过各自验收门禁**，**Batch 5（工程发版、Release 签名与 R8、CI/CD、Python vs Rust 双跑契约回归与文档收口）处于最终验收阶段**。

| 批次 | 主题 | 当前状态 | 验收要点 |
| :---: | :--- | :---: | :--- |
| **Batch 0** | 开源合规、署名落地、高危安全止血与 Android `P0-0` 播歌热修 | ✅ **已验收通过** | `LICENSE`/`NOTICE`/关于页全端落地；`cmd /C`、SSRF、`local_path` 与 `P0-0` 四层热修全绿 |
| **Batch 1** | 核心数据安全、缓存一致性与 UniFFI 筑基 | ✅ **已验收通过** | `LibraryStore` 损坏备份与原子写、`cacheKey` 引用计数与真 LRU、WBI/403 自愈、FFI 并入根 Workspace 与协议升级全绿 |
| **Batch 2** | Windows 桌面壳与 Web 前端交互体验升级 | ✅ **已验收通过** | 托盘持久化与动态状态、跨源音频修复、能力探测、切歌竞态/掐头去尾/歌词冷却/局部渲染全绿 |
| **Batch 3** | Android 播放队列重构、生命周期修复与功能闭环 | ✅ **已验收通过** | 进程级单例、`ResolvingDataSource` 全队列后台/锁屏连播、Media3 `SimpleCache`、裁剪对齐与高频单端功能闭环全绿 |
| **Batch 4** | 双端 UI 视觉打磨、封面加载、性能治理与新版品牌图标 | ✅ **已验收通过** | Web 响应式/WCAG/GPU 降负、Android Coil 防盗链封面/零顶层重组/主题与全端新版品牌图标替换全绿 |
| **Batch 5** | 工程发版、Release 签名、CI/CD、双跑契约与文档收口 | 🔄 **收口验收中** | Android R8/正式签名、版本治理与打包脚本、CI/CD、`legacy/` 归档、`--target=python\|rust` 双跑契约与全仓文档收口 |

```mermaid
flowchart LR
    B0["Batch 0: 开源合规、高危安全与 P0-0 播歌热修"] --> B1["Batch 1: 核心数据安全与 FFI 筑基"]
    B1 --> B2["Batch 2: Windows 桌面与 Web 体验升级"]
    B1 --> B3["Batch 3: Android 播放队列与功能闭环"]
    B2 --> B4["Batch 4: 双端视觉打磨与性能治理"]
    B3 --> B4
    B4 --> B5["Batch 5: 签名/CI/双跑契约与文档收口"]
```

### Batch 0：开源合规、署名落地、高危安全止血与 Android `P0-0` 真机播歌热修（✅ 已验收通过）
- **前置依赖**：维护者拍板第 8 章 `DEC-01`、`DEC-05`。
- **涵盖编号**：`P0-0`（§1.5 四层热修）、`G-P0-1`（第 2 章全套 18 文件清单）、`C-P0-1`、`C-P0-2`、`C-P1-1`、`C-P1-4`（安全中间件部分）、`L-02`（桌面 Opener 接入）。
- **改动范围**：
  - **`P0-0` 紧急热修**：Core 层增 `ensure_cid` 与过期 WBI 单次重试；`biliwave-ffi` 在 `import_tracks_json` 与 `resolve_audio_stream_json` 补齐 `cid == 0`（优先匹配 `page`）及 `quality` 持久化；Android `UniffiCoreGateway` 解包 `FfiException.Core.detail` 消除 `detail=` 泄露，`PlaybackController`/`PlayerComponents` 移除虚假 `Hi-Res` 回退并规范错误态；
  - 修订 `LICENSE`、新增 `NOTICE`、更新 `README.md` 致谢与维护章节、补齐 Cargo/Tauri/package.json 元数据；
  - NSIS / 便携 ZIP / Android APK 均随包打入 `LICENSE` 与 `NOTICE`；Web 侧栏与 Android 设置页上线「关于 BiliWave」；
  - 消除 `cmd /C start` 注入与 `.bat` `yt-dlp` 风险；恢复 `/api/img_proxy` `.hdslb.com` 白名单与防 SSRF/XSS/OOM；`local_path` 强制受管目录校验；收窄 `?token=` 并拒绝非法 `Origin` 写请求。
- **验收命令与门禁**：
  ```powershell
  cargo test --workspace
  cargo test --manifest-path desktop/src-tauri/Cargo.toml
  cargo test --manifest-path crates/biliwave-ffi/Cargo.toml
  pytest -q tests/contract
  cargo ndk --manifest-path crates/biliwave-ffi/Cargo.toml -t arm64-v8a -o android/app/src/main/jniLibs build --release
  cd android; .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
  ```
  - 门禁：`P0-0` 6 项回归测试（重编最新 `libbiliwave_ffi.so` 后真机搜 `JLRS-LeoFM`《二次元歌曲合集》直接出声）与全部安全负向测试绿灯；实测便携 ZIP、NSIS 安装目录、Android APK 均含完整 `LICENSE` + `NOTICE` 且 EXE PE `LegalCopyright`/`CompanyName` 正确。

### Batch 1：核心数据安全、缓存一致性与 UniFFI 筑基（✅ 已验收通过）
- **前置依赖**：Batch 0 通过；拍板第 8 章 `DEC-02`、`DEC-03`。
- **涵盖编号**：`C-P0-3`、`C-P0-4`、`C-P1-2`、`C-P1-3`、`C-P1-4`（并发写盘/上传回滚）、`C-P1-5`（承接 Batch 0 `P0-0` 之后的协议升级项）、`C-P1-6`、`C-P2-1`、`C-P2-2`、`C-P2-3`。
- **改动范围**：
  - `LibraryStore` 损坏备份 + 脏标记刷盘 + Windows 真原子替换；
  - 拆章共享 `cacheKey` 复用与引用计数清理、真 LRU、后台缓存限流、孤儿 `.part` 清理；
  - `BiliClient` WBI 自愈、CDN `backupUrl` + 403 重解析、多 UP/搜索并发聚合、共享 `reqwest::Client`/`WbiKeyCache`；
  - `biliwave-ffi`（在 Batch 0 已补齐 `cid == 0` 与 `quality` 回写的基础上）升级结构化 `FfiError`、`async` 导出、`force_refresh`、批量保存歌单、候选歌词 `lines` 保存与本地 `file://` URL 编码；
  - Range 流 `HEAD` 处理、64 KB 缓冲、3s 确定性优雅停机、歌词搜索 10s 预算与核心层 `track_id` 校验。
- **验收命令与门禁**：
  ```powershell
  cargo test --workspace
  cargo test --manifest-path crates/biliwave-ffi/Cargo.toml
  ```
  - 门禁：新增数据损坏保护、拆章缓存端到端、403/WBI 自愈、FFI 结构化错误/`force_refresh`/候选歌词保存与 3s 停机测试全部 100% 通过。

### Batch 2：Windows 桌面壳与 Web 前端交互体验升级（✅ 已验收通过）
- **前置依赖**：Batch 1 通过。
- **涵盖编号**：`D-01`、`D-02`、`D-03`、`D-04`、`W-01` ~ `W-09`、`L-02`（其余项）、`G-P1-6`。
- **改动范围**：
  - Tauri 壳：`closeToTray` 持久化、启动失败原生弹窗、`update_tray_playback` 动态托盘、首次进托盘提示、`yt-dlp.exe` 动态路径配置、暗色标题栏与快捷键状态开关；
  - Web 前端：切歌 `playToken` 与错误自动跳过、`<audio crossorigin="anonymous">` 修复跨源静音、按 `/api/health` 能力位隐藏 501 AI 听写与修正 DPAPI 说明、拖拽防高频 Seek、SMTC 状态同步、MV 解码降级、掐头去尾 3 处 Bug 修复、歌词滚动冷却与重置词源、删除确认与防重提交、统一 Modal/快捷键管理；
  - `web/app.js` 局部渲染重构、按需启停 rAF 与 ES Module 模块化拆分。
- **验收命令与门禁**：
  ```powershell
  cargo test --manifest-path desktop/src-tauri/Cargo.toml
  .\scripts\build_windows.ps1
  .\scripts\verify_windows.ps1
  ```
  - 门禁：干净目录验证安装/便携双模式启动、关闭托盘持久化、快切歌/跨源开频谱静音回归、掐头去尾与 1,000 首曲库帧率均达标。

### Batch 3：Android 播放队列重构、生命周期修复与功能闭环（✅ 已验收通过）
- **前置依赖**：Batch 1 通过；拍板第 8 章 `DEC-03`、`DEC-06`。
- **涵盖编号**：`A-01`、`A-02`、`A-03`、`A-04`、`A-05`、`A-07`、`A-08`、`A-09`、`A-10` + §5.3 单端高优功能缺口（队列面板、全屏收藏、定时关闭、倍速、搜词换词/自贴/重刷、推荐分页、多 P 勾选建歌单、SAF 本地导入/备份、曲库本地搜索与离线筛选）。
- **改动范围**：
  - `BiliWaveApplication` 进程级单例 + IO 异步初始化 + `MediaController` 反向状态回填；
  - `ResolvingDataSource.Factory` 打通全在线队列后台/锁屏/蓝牙连播与 403 断点续播；
  - 统一 `ClippingConfiguration` 裁剪与歌词坐标系；
  - 落地真实「边播边缓存」与容量上限；
  - 修复全屏返回拦截/Insets/Slider 抖动/Snackbar 层级、Discover 重复 Key 崩溃、旋屏重复分享导入、Keystore 自愈与 `data_extraction_rules.xml`。
- **验收命令与门禁**：
  ```powershell
  cargo ndk --manifest-path crates/biliwave-ffi/Cargo.toml -t arm64-v8a -o android/app/src/main/jniLibs build --release
  cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
  ```
  - 门禁：最新 `.so` 编入 APK、JVM 单测与 Android Lint 零阻塞错误；真机/模拟器实测锁屏 5 首在线连播、蓝牙切歌、退 Activity 重进无缝同步、离线断网重播与 403 恢复全通过。

### Batch 4：双端 UI 视觉打磨、封面加载与性能治理（✅ 已验收通过）
- **前置依赖**：Batch 2 与 Batch 3 通过。
- **涵盖编号**：`U-01`、`U-02`、`U-03`、`A-06`、`A-11`、`A-12`。
- **改动范围**：
  - Windows Web：`960×640` / 150% DPI 下 Dock、沉浸页与侧栏响应式改造；对比度达标 WCAG AA 与 `:focus-visible`；径向渐变降 GPU 负荷与 `prefers-reduced-motion`；骨架屏、裂图占位、Switch 美化与中文化收口；
  - Android：接入 Coil 3 + 防盗链 `ImageLoader` / 锁屏 `BitmapLoader` 实现全端高清封面与头像；拆分高频进度状态消除顶层重组；替换 BiliWave 品牌自适应图标（含 `monochrome`）；支持亮/暗与封面动态取色主题、下拉刷新与加载/错误重试卡片；
  - **新版 BiliWave 品牌应用图标全端替换**：统一设计并生成新版 BiliWave 品牌视觉图标，全量替换 Windows 桌面端（`desktop/src-tauri/icons/` 含 `.ico`/多尺寸 `.png`、NSIS 安装器与系统托盘图标）、Web 前端（`web/icon.png` 与侧栏品牌标）及 Android 原生端（自适应启动图标前景/背景层与 Android 13+ `monochrome` 单色图标）。
- **验收命令与门禁**：
  - Windows 三档分辨率（`960×640`、`1280×820`、`1920×1080 @ 150%`）截图走查无溢出/遮挡；Android Layout Inspector 播歌期曲库零重组、亮/暗主题与锁屏封面正常。

### Batch 5：工程发版、Release 签名、CI/CD、双跑契约与文档收口（🔄 收口验收中）
- **前置依赖**：Batch 4 通过；拍板第 8 章 `DEC-04`、`DEC-07`。
- **涵盖编号**：`G-P0-2`、`G-P1-1`、`G-P1-2`、`G-P1-3`、`G-P1-4`、`G-P1-5`、`G-P2-1`、`G-P2-2`、`G-P2-3`、`G-P2-4`、`L-01`、`C-P2-4`。
- **改动范围**：
  - Android Release 正式 Keystore 配置与 R8 验证；
  - 落地 `bump_version.ps1`、`check_versions.ps1`、`build_android.ps1`、`release_checksums.ps1` 与 `.github/workflows/{ci,release}.yml`；
  - 移除根目录旧版 `BiliWave.exe` 并归档 v1 脚本至 `legacy/`；补 `.gitattributes`、修 `android/.gitignore` 与 `build-manifest.json` 相对路径；
  - 上线 Python vs Rust 双跑契约回归测试；
  - 收口 `README.md`、`AGENTS.md`、`GLOSSARY.md`、`ADR-004`、`doc/plan/` 与新增 `CHANGELOG.md`。
- **验收命令与门禁**：
  ```powershell
  .\scripts\check_versions.ps1
  cargo test --workspace
  cargo test --manifest-path desktop/src-tauri/Cargo.toml
  cargo test --manifest-path crates/biliwave-ffi/Cargo.toml
  pytest -q tests/contract --target=python
  pytest -q tests/contract --target=rust
  cd android; .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease
  ```
  - 门禁：全套测试与版本校验绿灯，GitHub Actions CI/Release 流水线端到端跑通。

---

## 8. 待维护者确认的关键决策项

在启动 Batch 0 改代码前，建议由维护者拍板以下 **7 个关键取舍点**：

| 编号 | 决策主题 | 备选方案与利弊 | 推荐方案 |
| :---: | :--- | :--- | :--- |
| **DEC-01** | **双端包标识（`identifier` / `applicationId`）** | • **方案 A**：保持 `com.biliwave.desktop` / `com.biliwave.android`，仅在 Tauri 补全 `publisher: "Dongyurocket"`（不破坏现有设备覆盖升级与 NSIS 卸载项）。<br>• **方案 B**：改为 `io.github.dongyurocket.biliwave.*`（强绑定个人 GitHub 命名空间，但已装 v2.0.x 安卓设备需卸载重装）。 | **方案 A**（若尚未大规模分发且非常看重命名空间归属，可在下个大版本前一次性选方案 B） |
| **DEC-02** | **`GET /api/health` 版本字段策略** | • **方案 A**：保持 `"version": "1.0.0"` 兼容冻结契约快照，新增 `"appVersion": env!("CARGO_PKG_VERSION")` 与 `"capabilities"` 对象。<br>• **方案 B**：经 ADR-002 更新契约快照，将 `"version"` 直接改为 `CARGO_PKG_VERSION`。 | **方案 A**（零破坏兼容 v1 契约与既有测试，又能准确传递 v2 版本与桌面能力位） |
| **DEC-03** | **Android 端「边播边缓存」架构归属** | • **方案 A**：由 Android Media3 `SimpleCache` + `CacheDataSource.Factory` 承接（边播边写原生断点续传、零二次流量，统计与清理对接设置页）。<br>• **方案 B**：由 `biliwave-ffi` 新增后台静默下载写入 `cache/audio/`（与桌面目录结构 100% 一致，但首次播歌需走独立下载流消耗双倍流量）。 | **方案 A**（移动端省流量且与 ExoPlayer 无缝契合；如选方案 A 需让设置页统计读取 `SimpleCache` 目录） |
| **DEC-04** | **根目录 v1 预编译 `BiliWave.exe` 与遗留脚本处置** | • **方案 A**：移出 Git 跟踪的旧版 `BiliWave.exe`，保留根目录只读 `server.py` 支撑契约测试，将 `launcher.cs`/`build_exe.bat`/`run.bat` 移入 `legacy/`。<br>• **方案 B**：全部原地保留仅在 README 警告勿双击。 | **方案 A**（彻底杜绝同名误触与二进制入库污染，同时保持 `tests/contract` 零变动） |
| **DEC-05** | **桌面 Web「关于」中原作者个人邮箱与 QQ 群展示** | • **方案 A**：保留原作者署名（`sunyiming122-ai` / B 站 `极其极其极其Cat`）与 B 站主页链接致谢，移除个人邮箱与 QQ 群，全部 v2 反馈统一指向 `Dongyurocket/BiliWave` Issues。<br>• **方案 B**：在「关于」弹窗折叠区保留原作者邮箱/群号并醒目标注“仅限 v1 原版”。 | **方案 A**（既充分公开致谢原作者，又彻底避免 v2 用户打扰原作者私人渠道） |
| **DEC-06** | **Android 单端功能对齐范围** | • **方案 A（务实闭环）**：Batch 3/4 优先补齐封面/头像、全在线队列、真离线缓存、播放队列弹窗、全屏收藏、定时关闭、倍速、手搜换词/自贴/重刷、推荐分页、多 P 勾选、SAF 导入导出与曲库本地搜索；MV 播放/音质均衡/章节拆分放后续迭代。<br>• **方案 B（全量对齐）**：同期在 Android 补齐 MV 视频流、5 频道/UP 管理与章节拆分。 | **方案 A**（聚焦手机端最高频纯听歌核心体验，控制改动半径与发版节奏） |
| **DEC-07** | **多 Cargo Workspace 组织策略** | • **方案 A**：保持 3 个独立 Workspace，在根 `Cargo.toml` 显式 `exclude`，由 CI 与开发文档强制全跑（无 NDK/Tauri 环境下 `cargo check --workspace` 仍可秒过）。<br>• **方案 B**：将 `crates/biliwave-ffi` 并入根 Workspace（`cargo test --workspace` 自动覆测 FFI，合并 1 份 `Cargo.lock`）。 | **方案 B**（`biliwave-ffi` 纯 Rust 无需 NDK 即可在宿主跑单测，并入根 Workspace 可根除漏测；`desktop/src-tauri` 保持独立 `exclude`） |

---

*本计划文档由代码级只读审阅综合编制，所有问题编号均附精确文件与行号证据。待维护者确认第 8 章决策项后，按第 7 章批次门禁有序实施。*
