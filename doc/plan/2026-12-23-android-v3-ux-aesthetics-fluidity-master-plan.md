# BiliWave Android 3.0 全面体验重塑总架构与实施计划

> **文档状态**：**已完成实施与真机/模拟器全链路验收（2026-12-23，Batch V1–V6 全量落地，235 项 JVM 单测全绿，随 `v3.0.0` 发布）**
> **目标版本**：BiliWave Android **3.0.0**（承接当前仓库基线 **`v2.7.0`（commit `51ec3d8`）**——对应 `android/app/build.gradle.kts` `versionName = "2.7.0"` / `versionCode = 11`，已包含前序 38 项逻辑/HCI 加固与 `scripts/bench_android_jank.ps1`——在此之上执行体验代际重塑）
> **架构边界（严格遵守路线 B 与 `AGENTS.md` / `GLOSSARY.md`）**：
> - **本计划主交付范围（Batch V1–V6）100% 落在 Android Kotlin / XML / Gradle 层**，**零改动** `server.py`、`crates/biliwave-server`、`crates/biliwave-ffi`（无需重编 `arm64-v8a` / `x86_64` `libbiliwave_ffi.so`）与 `library.json` v1 Schema（`version: 1`、`tracks`、`playlists`、`settings`）。
> - **未来可选跨端 / FFI 增强边界声明**：如在 3.0 稳定后进一步压缩百首级批量编辑写盘耗时（如单事务 `batch_delete_tracks_json` / `batch_patch_tracks_json`）或将 `resolve_audio_stream_fresh_json` 的 `quality_changed` 落盘改为异步，涉及 `crates/biliwave-ffi/src/lib.rs` 变更时，**必须按红线同步重编 `android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so`** 并单独立项补 ADR；本计划正文不将其作为 V1–V6 前置依赖。
> - **领域术语红线**：全篇严格统一「**曲库（Library）/ 歌单（Playlist）/ 播放队列（PlayQueue）**」三层概念与「**合集（Collection）**」定义，全面停用易混淆的旧称「播放列表」；4 态播放模式统一为 `list_loop`（兼容旧 `sequence`）、`shuffle`、`single`、`order_once`，歌单可选默认模式存于 `Playlist.extra.defaultPlayMode`。
> - **数据口径说明**：本方案所有尚未经真机采集的性能、帧率、内存、体积与耗时改善目标均明确标注为「**方案估值**」，落地前须以第六章实测命令先采基线再验收。

---

## 一、全局诊断与根因总图

### 1.1 为什么当前 `v2.7.0`（commit `51ec3d8`）仍未实现「美观、优雅、简洁、易用」的有机统一？

当前 **`v2.7.0`（commit `51ec3d8`）** 承接 *"BiliWave Tactile Depth"* 与前序 38 项逻辑/HCI 专项加固（`A-01~A-12`、`AU-01~AU-22`、`LD-01~LD-13`、`DEC-1~DEC-6` 等），已经清除了早期伪毛玻璃、手势误触、播放裁剪坐标错位与基础对比度漏洞，但整体仍属于**防御性的「局部修补」**，而非以听歌心流为中心的**「审美与架构一体化系统」**。经过视觉设计标杆、全页面 IA、播放器手势动效、状态机逻辑与渲染性能五路源码级联合审计，暴露出 **5 大跨维度耦合的结构性病灶**：

1. **单体状态巨石同时扼杀流畅度与逻辑一致性**：`BiliWaveViewModel.kt:188-274` 将近 60 个冷热混杂字段焊死在单一 `BiliWaveUiState` 并在 `BiliWaveApp.kt:106` 根部收集，叠加 `HorizontalPager(beyondViewportPageCount = 1, userScrollEnabled = false)`（`BiliWaveApp.kt:353-360`）与播放期每 500ms 主线程全库扫描 `findCollectionForTrack` + 每 5s 写盘回灌根状态（`BiliWaveViewModel.kt:455, 724`），既击穿了 `A-11` 进度隔离造成周期性掉帧，又因缺少写串行化与乐观更新造成高频点击迟钝与并发读-改-写丢数据。
2. **防御性组件堆叠吞噬留白，壳层体量与信息密度失衡**：底部固定双层 Chrome（`MiniPlayerBar` + `80dp` `NavigationBar`，多选态甚至叠出 **3 层 ~245–265dp**，见 `BiliWaveApp.kt:283-350`）与发现页 4–5 层筛选顶栏（`DiscoverScreen.kt:1055-1073`）联手把首屏音乐内容压缩至不足半屏；`BiliWaveFilterChip` 将可见药丸直接撑至 `44dp`、`BiliWaveFeaturedMediaCard` 封面四角被按钮徽标填满、暗色危险按钮对比度仅 `2.77:1`、浅色 `surfaceBase == surfaceElevated == #FFFFFF` 层级塌缩。
3. **音乐核心舞台停留在「离散静态模板」而非「连续物理乐器」**：MiniPlayer ↔ 全屏播放页仅靠布尔 `AnimatedVisibility` 硬弹（`BiliWaveApp.kt:520-524`），全屏背景写死静态暗梅红渐变（`PlayerComponents.kt:544`、`Theme.kt:118`），专辑封面播停零缩放反馈，歌词被囚禁在带边框的 `SoftCardContainer` 与实心粉块中，播放队列缺乏直拖手柄排序与 `animateItem()`，触觉反馈把沉重的 `HapticFeedbackType.LongPress` 错配给轻量手势且未接入 `ANIMATOR_DURATION_SCALE` 减少动画降级。
4. **领域闭环断层与任务路径过长**：曲库、歌单与合集交互高度趋同（歌单页直接复用原地手风琴，缺乏独立详情页、歌单内直接加歌与拖拽排序），粘贴导入 B 站链接需 6 步且居中弹窗缺外层滚动，分层返回栈遗漏合集/歌单/发现子页导致按返回误退 App，且存在 7 项 P0 级后台/切歌/自愈/登出逻辑裂缝（批量删曲连环重启、切歌代际竞态、`cacheKey` 错位致 `backupUrls` 失效、`-101` 僵尸登录态复活、Service 冷唤醒无响应、假播死锁）。
5. **冷启动冗余 IO 与音频起播（TTFA）三重串行阻塞**：冷启动串行执行 2× `loadLibrary()` + 3× `SimpleCache` 全盘扫盘（其中 1 次落在主线程 `BiliWaveViewModel.kt:600`）与 5 份同步 `SharedPreferences`/JSON 解析；B 站封面未走 `@w_h_1c.webp` 服务端缩略图且锁屏封面绕过 Coil 缓存重复下原图；ExoPlayer 缺少下一首预解析、音频级 `DefaultLoadControl` 与 Baseline Profile，导致首次起播与切歌明显迟滞。

### 1.2 因果总图：现象 → 底层根因 → 五维协同重塑目标

```mermaid
flowchart TD
    subgraph SYMPTOM["用户可感知体验痛点"]
        S1["视觉噪点多 / 静态暗粉 / 局部对比度不达标"]
        S2["首屏控件挤占半屏 / 歌单不能加歌排序 / 导入6步"]
        S3["上拉不跟手 / 歌词框死 / 边缘返回冲突 / 震动错位"]
        S4["连点丢歌 / 切歌报错串台 / 登录态复活 / 锁屏唤不醒"]
        S5["冷启动慢 / 边播边滑每5s掉帧 / 切歌等1到2秒"]
    end

    subgraph ROOT["五大底层结构性根因"]
        R1["单体 BiliWaveUiState 与无锁并发 RMW"]
        R2["修补式色彩与卡片原语 / 缺少统一视觉宪章"]
        R3["离散布尔转场 / 缺手势仲裁与物理动效基座"]
        R4["切歌自愈无代际锁 / 跨层双源状态分裂"]
        R5["冷启重复扫盘 / 主线程全库扫 / 缺预解析与AOT"]
    end

    subgraph GOAL["BiliWave Android 3.0 五维协同重塑目标"]
        G1["设计系统 3.0: Warm Obsidian x Porcelain + 动态封面氛围"]
        G2["信息架构 3.0: 紧凑单手壳层 + 独立歌单/合集闭环 + 2步导入"]
        G3["播放舞台 3.0: 连续 AnchoredDraggable + 无界歌词 + 5级触觉"]
        G4["状态引擎 3.0: 5层状态切片 + 代际自愈熔断 + 独立Undo"]
        G5["120Hz工程 3.0: 零主线程IO + WebP降采样 + TTFA预解析 + Baseline Profile"]
    end

    S1 --> R2
    S2 --> R2
    S2 --> R4
    S3 --> R3
    S4 --> R1
    S4 --> R4
    S5 --> R1
    S5 --> R5

    R2 --> G1
    R2 --> G2
    R3 --> G3
    R1 --> G4
    R4 --> G4
    R1 --> G5
    R5 --> G5
```

### 1.3 全景问题统计与去重映射表（交叉合并 5 路调研）

经交叉去重（合并同一根因在不同维度下的重复呈现，如单体 State、底栏过厚、动态背景缺失、无界歌词、分段无动画、手势死代码 `activeRowSwipes`、顶部筛选臃肿、精选封面四角遮挡、热区违规、Tab 横扫眩晕等），全量纳入 **53 项独立缺陷**，按五大领域统一编号：

| 领域前缀 | 涵盖范畴 | P0 数量 | P1 数量 | P2 数量 | 小计 | 归属落地主批次 |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **`V-*`** | 视觉美学、色彩对比度、排版与基础设计原语 | 5 | 7 | 4 | **16** | V2（部分舞台项并入 V4） |
| **`U-*`** | 信息架构、导航返回栈、四页任务路径与弹窗/适配规范 | 5 | 5 | 3 | **13** | V3（壳层并入 V2/V3） |
| **`P-*`** | 播放器连续转场、歌词舞台、Scrubbing、队列手势与动效触觉 | 4 | 4 | 2 | **10** | V4 / V5 |
| **`L-*`** | 操作逻辑、并发写一致性、切歌自愈状态机、模式/断点/登录/Undo | 7 | 5 | 3 | **15** | V1（部分体验闭环并入 V3/V4） |
| **`F-*`** | 120Hz 重组隔离、主线程 IO、图片管道、TTFA 预热与 R8/AOT | 5 | 6 | 3 | **14** | V1 / V6 |
| **去重后总计** | *注：跨维共因（如单体 State 归 `L-08`/`F-02`，动态封面归 `V-02`/`P-02`，壳层瘦身归 `V-08`/`U-01`）下表显式标注协同编号，避免重复排期* | **21（去重）** | **21（去重）** | **11（去重）** | **53** | **Batch V1–V6 全覆盖** |

#### 全景 P0 与核心 P1 索引表（含已源码核实的精确 `file:line`）

| 统一编号 | 级别 | 协同源编号 | 精准源码定位（已回查源码核实） | 核心问题摘要 | 目标批次 |
| :--- | :---: | :--- | :--- | :--- | :---: |
| **`V-01`** | **P0** | UI-01 | `Color.kt:71`、`LibraryScreen.kt:1078,1108,1155`、`SettingsScreen.kt:843,1377` | 暗色破坏性确认钮白字叠 `#F87171` 仅 **2.77:1**（远低于 AA 4.5:1） | V2 |
| **`V-02`** | **P0** | UI-02 / PG-02 | `Theme.kt:118,151`、`PlayerComponents.kt:544,721` | 全屏播放页背景与光晕写死静态暗梅红，缺封面动态氛围与播停缩放 | V4 |
| **`V-03`** | **P0** | UI-03 / UX-11 | `BiliWavePrimitives.kt:277`、`DiscoverScreen.kt:1055-1073` | 发现页顶部 4–5 层堆叠（~250–300dp）且 `BiliWaveFilterChip` 视觉体量撑至 `44dp` | V2+V3 |
| **`V-04`** | **P0** | UI-04 / UX-12 | `BiliWavePrimitives.kt:968-1055` | 精选推荐大卡 `16:10` 封面四角全被按钮/徽标遮挡且横滑易误触 | V2+V3 |
| **`V-05`** | **P0** | UI-05 / UI-06 | `Color.kt:22-23`、`Theme.kt:275`、`BiliWaveApp.kt:320-326`、`LibraryScreen.kt:1923`、`SettingsScreen.kt:397,782,920-1028`、`BiliWavePrimitives.kt:1614` | 按钮语义蓝粉精分；浅色 `surfaceBase == surfaceElevated == #FFFFFF` 塌缩；动态取色 `textMuted` 亮于 `textSecondary`；浅色底栏选中态 **4.24:1**；分 P 徽标硬编码 `Color.White` | V2 |
| **`V-06`** | **P1** | UI-07 / PG-03 | `PlayerComponents.kt:891-983,1431,1469` | 歌词被困在硬边 `SoftCardContainer` 与粉底矩形块内，无上下渐隐边与黄金居中 | V4 |
| **`V-07`** | **P1** | UI-08 / UI-13 | `SettingsScreen.kt:410-527,920-1028,1398` | 设置页暗色账号卡与分组 Surface 倒挂；「关于」抽屉 6 枚通栏粉钮墙；多处图标亮青泛滥 | V2+V3 |
| **`V-08`** | **P1** | UI-09 / UX-01 | `BiliWaveApp.kt:283-350`、`PlayerComponents.kt:261-400` | 底部 `MiniPlayerBar` + `80dp` 底栏叠加厚重，多选态更叠出 3 层 ~245–265dp | V2+V3 |
| **`V-09`** | **P1** | UI-10 / UI-11 | `Type.kt:10-70`、`BiliWavePrimitives.kt:205`、`PlayerComponents.kt:580-613` | 排版字阶在 `11–15.5sp` 半点粘连；分段控件重复手写白叠公式且无滑块动画 | V2 |
| **`V-10`** | **P1** | UI-12 / UI-14 / UI-15 | `BiliWavePrimitives.kt:852-945`、`PlayerComponents.kt:2349`、`values/themes.xml:4`、`values-night/themes.xml:4`、`DiscoverScreen.kt:358`、`LibraryScreen.kt:1769`、`PlaylistsScreen.kt:424` | 封面同心圆角违规与占位色分裂；冷启动 `themes.xml` 残余旧底色；局部胶囊 `36dp` 热区违规与空多选顶栏手写 | V2 |
| **`U-01`** | **P0** | UX-02 | `BiliWaveApp.kt:152-154`、`LibraryScreen.kt:333`、`PlaylistsScreen.kt:182`、`DiscoverScreen.kt:239` | 系统返回栈遗漏合集展开、歌单展开与发现子分页，导致误退 App 或跨级跳回曲库 | V3 |
| **`U-02`** | **P0** | UX-06 | `LibraryScreen.kt:662-691` | 曲库筛选胶囊与播控条同行挤出「合集」，且当前排序态完全隐身于顶栏菜单 | V3 |
| **`U-03`** | **P0** | UX-07 | `LibraryScreen.kt:2158-2435` | 导入 B 站链接需 6 步、无剪贴板探测，且居中 `ImportBilibiliDialog` 缺外层滚动致键盘溢出 | V3 |
| **`U-04`** | **P0** | UX-15 / UX-16 | `PlaylistsScreen.kt:276-540,505` | 歌单缺独立二级详情页，完全无法在歌单内「从曲库加歌」与「曲目排序」 | V3 |
| **`U-05`** | **P1** | UX-03 / UX-08 / UX-09 | `BiliWaveApp.kt:214-229`、`LibraryScreen.kt:729-767,771-965` | 单手热区倒挂；回顶须猜 450ms 双击；长按与 `⋮` 重复；长合集原地展开失焦 | V3 |
| **`U-06`** | **P1** | UX-13 / UX-17 / UX-18 / UX-19 / UX-20 | `DiscoverScreen.kt:810,1151,1241`、`AddToPlaylistDialog.kt:50`、`SettingsScreen.kt:215-216,505,618,1322,1369` | 搜索未打通曲库且清空不回历史；加歌单单选居中弹窗；设置页术语泄漏（`library.json`/`local_path`）、退登无确认、缺电池白名单状态；固定 `.height(64.dp)` 等大字号裁切 | V3 |
| **`P-01`** | **P0** | PG-01 | `BiliWaveApp.kt:520-524`、`PlayerComponents.kt:213-256,510-525` | MiniPlayer ↔ FullPlayer 为离散布尔弹窗，上拉无实时跟手、下拉 `tween(180)` 丢速度且无封面共享形变 | V4 |
| **`P-02`** | **P0** | PG-04 | `PlayerComponents.kt:1632,1800-1887` | 播放队列缺直拖手柄排序与 `animateItem()` 让位动画 | V4 |
| **`P-03`** | **P0** | PG-05 | `BiliWaveSwipeActionRow.kt:80-205`、`BiliWaveApp.kt:128-131`、`BiliWavePrimitives.kt:593,1441` | `BiliWaveSwipeActionRow` 未避让左右 28dp 边缘返回区、`activeRowSwipes` 死代码无多行互斥、全仓零 `ANIMATOR_DURATION_SCALE` 减少动画降级 | V5 |
| **`P-04`** | **P1** | PG-06 / PG-07 / PG-08 / PG-09 / PG-10 / PG-11 | `PlayerComponents.kt:238,242,1578,1650,2487`、`PlaybackController.kt:133,153,2102`、`AndroidManifest.xml:21-70`、`BiliWaveApp.kt:169-174` | 缺缓冲轨/三档精细 Scrubbing 与 `H:MM:SS`；缺 `LyricLoadState` 与歌词顶边 `NestedScroll` 接管关闭；触觉滥用 `LongPress` 且主控区静音；缺 `PredictiveBackHandler` 与 Tab 去横扫 | V4+V5 |
| **`L-01`** | **P0** | Logic P0-1 | `BiliWaveViewModel.kt:1261,1414,1881,2260,2278` | 曲库/歌单并发 RMW 静默丢曲目，缺乐观更新致红心/加歌单迟钝，试听入库缺防重入 | V1 |
| **`L-02`** | **P0** | Logic P0-2 | `BiliWaveViewModel.kt:132-180,1649,1675,2006`、`PlaybackController.kt:804,1000` | 批量删曲/删合集逐首重启播放器并发无效请求、暂停态删歌误开播、部分失败不回读 | V1 |
| **`L-03`** | **P0** | Logic P0-3 | `PlaybackController.kt:293,982,1196,1252,1497-1596,1728,2070` | 切歌/流自愈无代际号交叉污染、加载中切歌假死、失效曲目空转无自动跳曲与连续失败熔断 | V1 |
| **`L-04`** | **P0** | Logic P0-4 | `PlaybackController.kt:1909`、`MediaCacheManager.kt:319`、`BiliHttpDataSourceFactory.kt:329,485` | `track.cacheKey != track.id` 时 `PerStreamHeaderHttpDataSource` 键错位，致 `backupUrls` CDN 兜底失效 | V1 |
| **`L-05`** | **P0** | Logic P0-5 | `BiliWaveViewModel.kt:3294`、`crates/biliwave-ffi/src/lib.rs:960` | Cookie `-101` 过期只清 UI 未调 `gateway.logout()`，改设置即触发僵尸登录态复活 | V1 |
| **`L-06`** | **P0** | Logic P0-6 | `BiliWaveApplication.kt:130-152`、`PlaybackController.kt:242,1292`、`BiliWaveViewModel.kt:600` | `ensureCoreReady()` 在 IO 线程跨线程调 `PlaybackController`，与 `refreshAll()` 双重初始化竞态 | V1 |
| **`L-07`** | **P0** | Logic P0-7 | `BiliWavePlaybackService.kt:38`、`PlaybackController.kt:449,480,1125,1728` | Service 独立冷唤醒无队列恢复，且 `connect()` 超时入 `simPlaybackActive` 后永久无声假播死锁 | V1 |
| **`L-08`** | **P1** | Logic P1-1~P1-8 | `BiliWaveViewModel.kt:188-274,580,724,826,1100,1547,1774,1799,2101`、`PlaybackQueue.kt:416,438`、`PlaybackController.kt:823,1317,1467`、`Models.kt:436`、`CollectionProgressStore.kt:114-185` | 巨型 State 拆分；`isModeOverride` 语义打架；随机调序覆写 `originalItems`；试听转正 4 重裂缝；合集倒序/断点/403 进度保护；独立 Undo；定时关闭 `pauseAtEndOfMediaItems` 与 `elapsedRealtime` | V1+V4 |
| **`F-01`** | **P0** | Perf P0-1 | `BiliWaveViewModel.kt:455,724`、`LibraryCollectionGrouper.kt:88-145`、`CollectionProgressStore.kt:114,285` | 播放期每 500ms 主线程全库扫 + 每 5s 同步 JSON 序列化并回灌根状态引发周期掉帧 | V1 |
| **`F-02`** | **P0** | Perf P0-2 / P0-7 | `BiliWaveApp.kt:106,353-360`、`BiliWaveViewModel.kt:188-274`、`BiliWaveSwipeActionRow.kt:80` | 根部收集 60 字段 State + `beyondViewportPageCount = 1` + 缺 `compose_stability.conf` 致 Strong Skipping 失效 | V1+V6 |
| **`F-03`** | **P0** | Perf P0-3 / P0-4 | `BiliWaveApplication.kt:130-149`、`BiliWaveViewModel.kt:600`、`MediaCacheManager.kt:143,153,191`、`ThemePreferences.kt:36-38` | 冷启 2× `loadLibrary` + 3× `SimpleCache` 扫盘（1 次主线程）+ 5 份主线程同步 Prefs/JSON 与 `isTrackCached` 磁盘回退 | V1 |
| **`F-04`** | **P0** | Perf P0-5 | `PlaybackController.kt:1728-1840`、`BiliWavePlaybackService.kt:59`、`BiliHttpDataSourceFactory.kt:300,392` | 起播三重串行等待 + 无下一首预解析 + 视频级 2500ms 缓冲 + 裸 `HttpURLConnection` + Seek 触发全盘缓存扫描 | V6 |
| **`F-05`** | **P0** | Perf P0-6 | `android/settings.gradle.kts:35`、`android/app/proguard-rules.pro:30-60`、`android/app/build.gradle.kts:209` | 零 Baseline Profile + 宽泛 `-keep androidx.media3/coil/Companion` 阉割 R8 裁剪 | V6 |
| **`F-06`** | **P1** | Perf P1-1~P1-9 | `BiliWavePrimitives.kt:593,868,1441`、`BiliImageHeaders.kt:35,66`、`BiliWavePlaybackService.kt:88`、`PlayerComponents.kt:2349,2402`、`PlaylistsScreen.kt:285`、`LibraryScreen.kt:610`、`QrCodeImage.kt:87,117` | Shimmer Composition 每帧重组；暂停态音律柱空跑；未用 B 站 `@w_h_1c.webp` 与 12 并发；锁屏封面绕过 Coil；`imageLoaded` 二次重组与 3 层 Overdraw；主体 O(N) 计算与主线程 ZXing 编码 | V2+V6 |

---

## 二、BiliWave Android 3.0 设计系统（融合 `/qiaomu-ui-learn` 标杆）

> **设计代号**：**BiliWave 3.0 — Editorial Obsidian & Porcelain（静谧黑曜 × 温润瓷白）**
> **设计语言公式**：`Minimalism 极简留白` + `Swiss Style 瑞士网格与排版` + `Liquid Glass 控制层悬浮与同心几何` + `Material Design 3 分层与无障碍` + `Music-Native 动态专辑氛围`。

### 2.1 `/qiaomu-ui-learn` 多轮标杆检索依据与 7 条 Compose 视觉宪章

经对 `qiaomu-ui-learn` 设计知识库（44 种风格、62 项组件词典、13,500+ 图库）6 轮交叉检索，真实命中的核心标杆与可复用准则如下：

| 检索维度 | 真实命中风格 / 词典 / 图库条目 | 落地到 BiliWave 3.0 的核心准则 |
| :--- | :--- | :--- |
| **音频播放器标杆** | 图库：`Audio player`（*Overtone*, *Room of Glass*, *Solen Console*）、`Song & Podcast detail`（*Cadenza*, *Auralis*, *Loopwave*）、`Playlists`（*Amber Hours*, *Liner Notes*, *Motif*） | **封面即主角（Artwork-First）**；低噪声黑/白画布让位专辑色彩；等宽数字（`tnum`）静默排布元信息；底部主控区对称克制 |
| **极简与编辑排版** | 风格：`minimalism`、`swiss-style`、`flat-design` | **留白即材料**（视口保留 40%–60% 呼吸区）；中性画布承担 92% 面积 + 单一品牌主色锚点；靠字号/字重/对齐而非卡片套边框建立层级 |
| **层次与同心几何** | 风格：`liquid-glass`、`glassmorphism`、`material-design`（以及反面教材 `neumorphism`） | **内容层保持干净不透明，仅浮于内容之上的控制层承担悬浮纵深**；严格执行同心圆角 `R_inner = max(0, R_outer - padding)`；警惕灰浊伪毛玻璃与新拟态低对比陷阱 |
| **导航与覆盖层** | 词典：`segmented-control`、`tabs`、`dialog-drawer-sheet`、`sheet`、`scrim`、`toast` | 分段控件须具连贯滑块过渡；覆盖层按任务深度区分（轻量/表单/列表选 Sheet，不可逆破坏才选 Dialog）；统一 3 档 Scrim；Toast 不遮主操作 |
| **微元素与加载态** | 词典：`badge-chip-pill`、`divider`、`skeleton-spinner`、`empty-state`、`truncation` | 区分计数 Badge / 筛选 Chip / 状态 Pill / 分类 Tag，禁止同款高饱和胶囊滥用；可预期列表加载用方向扫光骨架屏；文本柔和淡出遮罩优于硬切 |
| **物理动效与微交互** | 词典：`spring`、`easing`、`slider`、`focus-ring` | 空间位移一律采用物理弹簧（快而无乱晃），透明度/配色用非对称缓动；滑块细瘦精致且拖动跟手；全面响应系统减少动画 |

**BiliWave 3.0 七条可执行 Compose 视觉宪章**：
1. **单主色权威**：中性黑曜/瓷白承担 92% 视觉面积，品牌绯红承担唯一视觉锚点；每屏首屏最多出现 **1 处** `brandPrimaryFill` 实心主按钮，次级青/绿/紫退回低频状态语义，终结「彩虹工具栏」。
2. **控制层与内容层分离**：曲目列表与设置列表去多余嵌套外框，靠留白与 `0.5dp` 细分割建立节奏；仅顶底控制层、浮层与主题卡片组承担表面抬升。
3. **热区与视觉体量解耦**：全端交互热区死守 `≥ 44–48dp`，可见控件（筛选 Chip、图标角标、排序胶囊）保持修长克制（如 `32dp` 可见胶囊内嵌 `44dp` 透明点击框）。
4. **同心圆角几何**：嵌套容器强制遵守 `R_inner = max(0, R_outer - padding)`；卡片顶部通栏封面仅做顶角圆角，消灭底角露缝。
5. **封面即氛围**：全屏播放页由专辑封面实时提取安全 HSL 钳位色驱动动态渐变舞台，歌词去边框去粉框，在渐隐空气感中呈现。
6. **清晰排版拉差**：消灭 `0.5sp` 粘连档位，相邻字阶拉差 `≥ 2sp` 或明确字重/透明度梯度，全量数字采用 `tnum`。
7. **克制弹簧与零硬编码**：统一消费 `BiliWaveMotion` 与主题令牌，业务页面禁止出现散落 `Color(0x...)`、硬编码 `.sp` 或裸 `RoundedCornerShape(N.dp)`。

### 2.2 4 级 Surface 色阶与 WCAG AA/AAA 对比度修复矩阵

#### A. 暗色主题：Warm Obsidian（与桌面端 `#08080B` 同源的纯中性微暖黑曜）

| 层级与角色 | 令牌名 | 3.0 色值 | 替换旧值 / 修复说明 | 实测 WCAG 对比度 |
| :--- | :--- | :--- | :--- | :--- |
| **L0 根画布** | `bgCanvas` | `#09090C` | 替换冷蓝偏 `#0B0C10`，同步对齐 `values-night/themes.xml` & `values-night-v31/themes.xml` | — |
| **L0.5 内凹槽** | `surfaceRecessed` | `#16161D` | 搜索栏、分段滑槽、未选中胶囊、Secondary 按钮底 | — |
| **L1 基础表面** | `surfaceBase` | `#121217` | 合集卡、歌单卡、设置账号卡与分组卡（修复暗色设置页倒挂）、底栏与抽屉 | 与 L0 清晰分阶 |
| **L2 抬升表面** | `surfaceElevated` | `#1B1B22` | 悬浮 `MiniPlayerBar`、弹窗、多选浮动栏、高亮展开卡 | 与 L1 清晰分阶 |
| **L3 悬浮浮层** | `surfaceFloating` / `surfaceActiveThumb` | `#24242E` (96%) / `#282833` | Toast 胶囊、下拉菜单、分段激活滑块（消除 `Color.White.copy(0.14f)` 硬编码） | 零透字高清晰 |
| **发丝边 / 细分割** | `borderHairline` / `borderSubtle` | `#14FFFFFF` (8%) / `#0CFFFFFF` (5%) | 卡片外缘 `0.75dp hairline`，组内细线 `0.5dp subtle` | 隐而不乱 |
| **品牌强调 / 填充** | `brandPrimary` / `brandPrimaryFill` / `onBrandPrimaryFill` | `#FF3B5C` / `#E11D48` / `#FFFFFF` | 图标文字用 `brandPrimary`，实心按钮强制 `brandPrimaryFill` + `onBrandPrimaryFill` | `brandPrimary` 叠 L1 **5.36:1 AA**；白字叠填充 **4.70:1 AA** |
| **品牌柔容器** | `brandSoftContainer` / `onBrandSoft` | `#2A1219` / `#FF7A93` | 在播行底、选中胶囊、活跃徽标（严禁放青字） | **7.05:1 AAA** |
| **危险文字 / 危险实心填充** | `accentError` / **`errorFill`（新增）** | `#F87171` / **`#DC2626`**（配 `#FFFFFF`） | **根治 `V-01`（2.77:1 漏洞）**：文字用 `accentError`，实心确认删除按钮强制用 `errorFill` | 文字 **6.75:1 AA+**；实心钮 **4.83:1 AA** |
| **次级语义（克制）** | `accentInfo` / `accentSuccess` / `accentWarning` | `#5AC8FA` / `#34D399` / `#F59E0B` | 仅用于断点续播/已离线勾/左滑移出，不再染常规抽屉与按钮 | 叠 L1 均 **≥ 8.5:1 AAA** |
| **三档文字阶梯** | `textPrimary` / `textSecondary` / `textMuted` | `#F5F5F7` / `#A1A1AA` / `#8E8E98` | 即使叠加在 L2 `#1B1B22` 上全部稳定过 AA | **15.7:1 / 6.68:1 / 5.28:1** |

#### B. 浅色主题：Porcelain Gallery（修复 L1/L2 塌缩与底栏 4.24:1 漏洞）

| 层级与角色 | 令牌名 | 3.0 色值 | 修复说明 | 实测 WCAG 对比度 |
| :--- | :--- | :--- | :--- | :--- |
| **L0 根画布** | `bgCanvas` | `#F3F4F6` | 替换过白 `#F6F7FA`，同步对齐 `values/themes.xml:4`（消除 `#FFF4F7FC` 冷启闪变） | 与纯白 L1 边界清晰 |
| **L0.5 内凹槽** | `surfaceRecessed` | `#E8E9EE` | 搜索框、分段滑槽、未选中胶囊、Secondary 按钮底 | 与 L0/L1 三级分明 |
| **L1 基础表面** | `surfaceBase` | `#FFFFFF`（+ `0.5dp hairline` + `1dp` 轻影） | 设置分组卡、合集/歌单卡、底部抽屉 | 清晰纸面分层 |
| **L2 抬升表面** | `surfaceElevated` / `surfaceActiveThumb` | `#FFFFFF`（+ `4dp` 柔环境影 + `1dp` 亮边） | `MiniPlayerBar`、弹窗、多选栏、分段激活滑块（彻底终结 `SurfaceBaseLight == SurfaceElevatedLight` 无影塌缩） | 投影与边距拉开层级 |
| **L3 悬浮浮层（反转墨色）** | `surfaceFloating` | `#18181C` (95%，配 `#F5F5F7` 字) | 浅色 Toast 采用反转深墨胶囊，零透字且瞬间聚焦 | **16.26:1 AAA** |
| **品牌主色 & 填充** | `brandPrimary` / `brandPrimaryFill` | `#D41748`（配 `#FFFFFF`） | 主按钮、进度条、在播高亮 | **5.23:1 AA** |
| **品牌柔容器 & 浅色底栏选中态** | `brandSoftContainer` / `onBrandSoft` | `#FDE8EE` / **`#A31039`** | **根治 `V-05`（4.24:1 漏洞）**：浅色 `NavigationBar` 选中图标/文字与柔粉胶囊统一使用 `onBrandSoft` | **6.67:1 AA+** |
| **危险实心填充** | `errorFill` | `#DC2626`（配 `#FFFFFF`） | 危险删除确认按钮统一规范 | **4.83:1 AA** |
| **三档文字阶梯** | `textPrimary` / `textSecondary` / `textMuted` | `#111114` / `#52525B` / `#656572` | 在 `#FFFFFF` 与 `#E8E9EE` 上均通过 AA | **18.8:1 / 7.73:1 / 4.74:1** |

#### C. 动态取色修复与零重依赖封面取色引擎（`ArtworkAmbientExtractor`）

1. **修复 Android 12+ 壁纸动态取色（`Theme.kt:275`）**：
   - 将暗色 `textMuted` 修正为 `lerp(colorScheme.onSurfaceVariant, colorScheme.surface, 0.18f)`（浅色 `0.14f`），并校验与 `surfaceContainerHigh` 对比度 `≥ 4.5:1`，彻底根除 `textMuted` 反向亮于 `textSecondary` 的缺陷。
   - 全仓所有品牌实心填充上的文字/图标（如 `LibraryScreen.kt:1923` 在播分 P 徽标）统一改用 `palette.onBrandPrimaryFill`，禁止硬编码 `Color.White`。
   - `BiliWaveTheme` 中对 `resolveExtendedColors(...)` 加 `remember(colorScheme, darkTheme, useDynamic)` 缓存，避免每次父重组重复 `lerp`。
2. **零重依赖封面动态取色（`ArtworkAmbientExtractor`，供全屏播放页与 MiniPlayer 微光）**：
   - 复用 Coil 已解码的封面 `Bitmap`，在 `Dispatchers.Default` 降采样至 `24 × 24` 像素提取加权主色 `dominant` 与活力色 `vibrant`（跳过极黑 `L < 0.08`、极白 `L > 0.92`、纯灰 `S < 0.12`），耗时 `< 2ms`（方案估值），按 `coverUrl` 做 LRU-32 缓存；黑白灰封面自动回退中性黑曜/瓷白微光。
   - **HSL 安全钳位公式**（保障白字/深字对比度恒 ≥ 7:1）：
     - 暗色模式：顶色钳位至 `S ∈ [0.18, 0.42]`、`L ∈ [0.11, 0.19]`，中段过渡 `L = 0.08`，底段无缝融入 `bgCanvas (#09090C)`；
     - 浅色模式：顶色钳位至 `S ∈ [0.10, 0.24]`、`L ∈ [0.90, 0.95]`，底段融入 `bgCanvas (#F3F4F6)`。
   - 切歌通过 `animateColorAsState(tween(550, FastOutSlowInEasing))` 平滑跨色，禁止生硬闪切。

### 2.3 9+3 排版字阶与标尺规范（Typography / Spacing / Radius / Scrim）

#### A. 9+3 排版阶梯（全面清零 `0.5sp` 粘连与业务层硬编码 `.sp`）

| 槽位 | 字号 / 行高 | 字重 | 字距 | 语义场景 |
| :--- | :--- | :--- | :--- | :--- |
| `headlineLarge`（新增） | `28sp / 34sp` | `Bold (700)` | `-0.6sp` | 4 大主 Tab 顶栏主标题 |
| `titleLarge` | `21sp / 27sp` | `Bold (700)` | `-0.3sp` | 全屏播放页曲名、歌单详情标题、抽屉/弹窗标题 |
| `titleMedium` | `16sp / 22sp` | `SemiBold (600)` | `-0.1sp` | 合集头卡、歌单卡、发现区块标题、精选大卡标题 |
| `titleSmall` | `14.5sp / 20sp` | `Medium (500)` | `0sp` | 全端曲目行主标题（在播升 `SemiBold`） |
| `bodyLarge` | `15sp / 22sp` | `Normal (400)` | `0sp` | 设置主项、抽屉操作行 |
| `bodyMedium` | `13.5sp / 19sp` | `Normal (400)` | `0sp` | 弹窗正文、空态副文案、Toast 文案 |
| `bodySmall` | `12sp / 17sp` | `Normal (400)` | `0.1sp` | 曲目副标题（歌手·时长）、设置说明 |
| `labelLarge` | `13.5sp / 18sp` | `SemiBold (600)` | `0.1sp` | 主按钮、分段控件标签 |
| `labelMedium` | `12sp / 16sp` | `Medium (500)` | `0.15sp` | 筛选胶囊、设置分组小标题、底栏标签 |
| `labelSmall` | `11sp / 14sp` | `Medium (500)` | `0.2sp` | 音质徽标、播放页微标签 |
| **`lyricActive` / `lyricInactive`** | `22sp / 31sp`（基准统一防重排） | `Bold` / `Medium` | `-0.2sp` / `0sp` | 全屏歌词基准排版（放大/淡化走 `graphicsLayer` 零重排） |
| **`numericLabel` / `Small`** | `12sp` / `10.5sp` | `Medium` / `SemiBold` + `tnum` | `0sp` | 时钟、时长、集数徽标、计数 |
| **`monoBody`** | `12sp / 18sp` | `Normal` + `Monospace` | `0sp` | 开源协议与高级备份文本 |

#### B. 五维几何与遮罩标尺
- **Spacing（4dp 网格）**：`ScreenHorizontal = 16.dp`、`SheetHorizontal = 20.dp`、`SectionGap = 20.dp`、`GroupGap = 12.dp`、`ItemGap = 4.dp`、`MinTouchTarget = 44.dp`（主控按钮 `48dp`）。
- **Radius（增补 `Xxs = 6.dp` 收编全仓 7 处野值）**：`Xxs = 6.dp`（微角标/骨架条）、`Xs = 8.dp`（队列/MiniPlayer `40dp` 封面，满足 `16 - 8 = 8dp` 同心）、`Sm = 12.dp`（曲库 `48dp` 封面/在播行/输入框）、`Md = 16.dp`（内容卡片/`MiniPlayerBar`/多选栏）、`Lg = 24.dp`（BottomSheet 顶角/Dialog/全屏大封面）、`Full = 999.dp`（胶囊/FAB/Toast）。
- **Scrim（3 档语义统一替换 5 处散落黑遮罩）**：`scrimLight = Color(0x5C09090C)`（36%）、`scrimMedium = Color(0x9409090C)`（58%）、`scrimStrong = Color(0xCC09090C)`（80%）。

### 2.4 核心组件家族与覆盖层选型铁律

1. **`BiliWaveFilterChip`（热区与视觉解耦）**：外层透明 `Box(heightIn(min = 44.dp))` 承载无障碍热区，内部可见胶囊收紧为 `height = 32.dp`、`padding(horizontal = 12.dp)`，彻底解决发现页 5 频道折行与合集正/倒序/歌单模式胶囊 `36dp` 热区违规（`LibraryScreen.kt:1769`、`PlaylistsScreen.kt:424`）。
2. **`BiliWaveButton` 三层语义按钮家族**（彻底终结 `FilledTonalButton` 随机染蓝/粉精分）：
   - **Primary**：`brandPrimaryFill` + `onBrandPrimaryFill`（全屏每幕最多 1 处）；其中播放器主控圆形播停钮与桌面端 Dock 视觉精调保持跨端体验一致——严格锁定 `1:1` 正圆（绝不因父容器挤压变形）、播放三角形图标做光学视觉居中右移微调（约 `+1.5–2dp`），配合轻量按压缩放反馈。
   - **Secondary**：`surfaceRecessed` + `textPrimary` + `0.75dp borderHairline`（替代默认蓝底 `FilledTonalButton`，用于空态恢复、设置辅助入口、备份导出等）。
   - **Destructive**：`errorFill (#DC2626)` + `Color.White`（实心危险确认）或透明底 + `accentError`（轻文字危险项）。
3. **统一 `BiliWaveSegmentedControl` 与全仓禁用裸 `Surface(onClick)` 嵌套铁律**（根治实机发现的「外胖内瘦、上下悬空 12dp」畸变）：
   - **根因禁令**：Material 3 `Surface(onClick = ...)` 会自动注入 `minimumInteractiveComponentSize()` 将布局框强制撑至 `48dp × 48dp`，而背景仍按文本实际高度（`28–34dp`）绘制；嵌套在有背景色的外层胶囊/搜索栏/工具条中时，会把外层活活撑胖成 `52–54dp` 肥槽，造成内胶囊**左右仅距边 `2–3dp`、上下却悬空 `10–12dp`** 且破坏同心圆角。
   - **全仓受影响清单（Batch V2 统一清零）**：
     1. 全屏播放页「封面 | 歌词」切换器（`PlayerComponents.kt:584-615`）；
     2. 发现页「推荐 | 收藏夹 | 搜索」（`DiscoverScreen.kt:382` → `BiliWavePrimitives.kt:205-265`）；
     3. 设置页「主题模式：跟随系统 | 浅色 | 深色」（`SettingsScreen.kt:488` → `BiliWavePrimitives.kt:205-265`）；
     4. 裁剪/睡眠定时弹窗分段栏（`PlayerComponents.kt:2029` → `BiliWavePrimitives.kt:205-265`）；
     5. 搜索框内「搜索」胶囊钮（`BiliWavePrimitives.kt:443`）；
     6. 紧凑工具条内联小胶囊：全屏试听「加入曲库」（`PlayerComponents.kt:799, 875`）、队列头播放模式胶囊（`PlayerComponents.kt:1708`）、合集正倒序胶囊（`LibraryScreen.kt:1765`）、歌单默认模式胶囊（`PlaylistsScreen.kt:420`）。
   - **统一工程标准**：合并上述分段控件为统一 `BiliWaveSegmentedControl(compact: Boolean)`——外层固定紧凑高度（常规 `38dp` / 紧凑 `34dp`），内层滑块严格 `fillMaxHeight()` 配合四周均等 `3dp` 内边距，使用 `Modifier.clickable` + 外层透明 `44dp` 热区容器（或局部 `CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified)`）彻底解耦视觉框与触控热区，并以 `surfaceActiveThumb` + `SpatialSnappy` 弹簧驱动连续滑动指示块。
   - **MiniPlayer 底部进度条防圆角穿帮**：将 2dp 进度条限制在 `MiniPlayerBar` 卡片圆角内部安全水平边距（`padding(horizontal = Radius.Md)`）或随卡片 `clip(RoundedCornerShape(Radius.Md))` 完整裁切，彻底消除实拍可见的「右端圆角处孤立小红点」穿帮；投影改用轻柔和层级阴影并压缩右侧 3 按钮间距释放歌名可见长度。
4. **封面占位与合集叠层统一**：`ArtworkThumb` 与 `MediaCoverBox` 统一采用低饱和 `surfaceRecessed` 微渐变占位；精选大卡封面仅顶角 `16dp` 圆角（底边平齐过渡至文本区）；合集封面叠层改用中性纸张叠层（`surfaceElevated / borderHairline`），彻底移除突兀的蓝色顶条（`LibraryScreen.kt:1580-1617`）；`CompactTrackTitle` 去除反直觉 `TextAlign.End`（`BiliWavePrimitives.kt:647-673`）。
5. **覆盖层选型铁律（Popup Governance）**：
   - **`BiliWaveDialog`（居中弹窗）**：**仅限**不可逆破坏性二次确认（删除曲目/合集/歌单、清空缓存、清空队列、覆盖导入、退出登录，文案简短且 `≤ 2` 按钮）。
   - **`BiliWaveModalSheet`（贴底抽屉）**：**一切**列表选择、表单输入、多 P 导入解析、加入多歌单、二维码登录、Cookie 高级登录、歌单默认模式切换统一用 BottomSheet，且强制附带 `navigationBarsPadding() + imePadding() + verticalScroll` 与 `heightIn(min = ...)` 大字号安全约束。
   - **全局反馈隔离**：禁止在任何 BottomSheet / Dialog 内消费全局 `toastNotice`（消除 `DiscoverScreen`/`SettingsScreen` `ModalFeedback` 串台）。

---

## 三、全页面信息架构与人机交互重塑（优雅、简洁、易用）

### 3.1 全局壳层、单手热区与分层返回栈闭环

```text
+--------------------------------------------------+
| [StatusBar Transparent · Edge-to-Edge Safe Area] |
+--------------------------------------------------+
|                                                  |
|           主内容视口（TabFadeThrough 切换）        |
|        曲库  /  发现  /  歌单(含详情)  /  设置      |
|                                                  |
|   [独立 UndoBanner / 非破坏性 ToastBanner]        |
+--------------------------------------------------+
|  常规态（总高 ~122–134dp，较现行 ~170–202dp 释出 +50dp）
|  +--------------------------------------------+  |
|  | [40dp封面] 曲名 · 分P       [▶/⏸] [⏭] [≡] |  |  <- 紧凑悬浮 MiniPlayer (54–56dp)
|  | ━━━━━━━━━━━━────────── (2dp 精细进度条)     |  |
|  +--------------------------------------------+  |
|  |  [曲库]     [发现]     [歌单]     [设置]     |  |  <- 紧凑底栏 (58–60dp, 0.5dp细线)
|  +--------------------------------------------+  |
|                                                  |
|  多选态（自动平滑收起 NavigationBar 与 MiniPlayer）|
|  +--------------------------------------------+  |
|  | [加入歌单]   [加入队列]   [收藏]   [删除]    |  |  <- 贴底独占 BatchBar (64dp，杜绝三层叠盖)
|  +--------------------------------------------+  |
+--------------------------------------------------+
```

**五大全局交互升级**：
1. **彻底消除多选三层底栏叠盖（`U-01` / `V-08`）**：进入曲库/歌单/收藏夹多选整理时，`BiliWaveApp` 自动收起 `NavigationBar` 与 `MiniPlayerBar`，由贴底 `BiliWaveBatchBar` 独占底部热区，杜绝 ~250dp 叠高与误触播放器。
2. **严格分层返回栈（根治 `U-01` 误退 App）**：
   `Dialog / ModalBottomSheet` > `FullNowPlayingSheet` > `PlaybackQueueSheet` > `多选整理态` > `页内搜索/筛选态` > `二级详情页（歌单详情 / 合集详情）` > `发现子分页（收藏夹/搜索 → 推荐）` > `非曲库顶层 Tab（回曲库）` > `退出应用`。
3. **底栏单击智能回顶（根治 `U-05` 猜双击）**：取消不可发现的 450ms 双击回顶（`BiliWaveApp.kt:214-229`）。**单击当前已选中 Tab**：若在二级详情页则返回一级总览；若在一级页且已下滚则平滑回顶；若已在顶部则静默无打扰。
4. **顶层 Tab 去横扫眩晕**：将 `HorizontalPager.animateScrollToPage`（`BiliWaveApp.kt:169-174`）替换为轻量 `TabFadeThrough`（`150ms fadeIn + 0.985→1.0 scale`）并保留各 Tab 独立 `LazyListState` 滚动位置，消除从曲库直达设置时高速闪过中间页。
5. **Edge-to-Edge 与冷启骨架屏**：启动加载/错误态补齐 `statusBarsPadding()` + `navigationBarsPadding()`（`BiliWaveApp.kt:238-277`）；冷启超过 `250ms` 展示接入了 `drawBehind` 扫光的 `LibrarySkeletonList` 替代空白大圈转盘。

### 3.2 四大核心页面重构设计（线框对照 + 关键交互细则）

#### 页面 1：曲库页（`LibraryScreen`）
```text
现状痛点: [全部][收藏][已缓存]..被挤裁 | [▶播放][🔀]   (排序深藏顶栏…；长合集原地展200行)
---------------------------------------------------------------------------------
3.0 重构:
+--------------------------------------------------+
| 曲库 [128]                        [🔍] [+] [⋮]   |  <- 顶栏：搜索 / 一步导入Sheet / 整理
+--------------------------------------------------+
| [全部]   [收藏]   [已缓存]   [合集]               |  <- 第1层：占满整行，360dp+1.3x字号零裁切
+--------------------------------------------------+
| [▶ 播放全部]  [🔀]                [⇅ 最近添加 ▾]  |  <- 第2层：左侧播控，右侧外显排序一键切换
+--------------------------------------------------+
| (剪贴板检测到 BV/b23 链接时浮现 1 行可关闭快导条)   |  <- 6步导入压至2步
+--------------------------------------------------+
| [48dp封面] 单曲标题                      ♥   [⋮] |  <- 长按直接进多选，轻点⋮开抽屉，左右滑快操作
|            续播 01:23 · 歌手 · 04:12 · [离线]     |  <- 续播进度置前永不截断
+--------------------------------------------------+
| [纸张叠层 12集] 多 P 合集主标题          [▶/⏸] › |  <- 点击进入独立「合集详情页/Sheet」
|            上次 P3 04:18 · 共 12 个分 P · UP 主   |     （彻底解决主列表迷失与返回键误退）
+--------------------------------------------------+
```
- **筛选与排序彻底解耦（`U-02`）**：4 个筛选标签独占首行，`⇅ 最近添加 ▾` 外显于次行右侧，点击直接切换 4 种排序。
- **一步导入与剪贴板感知（`U-03`）**：顶栏 `+` 直接拉起统一 `ImportMusicBottomSheet`（免除 `DropdownMenu` 中转），探测剪贴板含 B 站链接时顶部展示「一键解析」条，附带 `verticalScroll + imePadding` 防键盘溢出、以及「导入后立即播放」显式开关，底部附「导入手机本地音频」入口。
- **长按分工与合集详情化**：**长按行直接进入多选整理**（不再与右侧 `⋮` 100% 重复）；点击合集进入专属「合集详情页/全高 Sheet」（含断点续播主钮、统一播放/暂停态、`44dp` 正倒序胶囊、定位当前集、分 P 搜索、补齐缺失分 P）；筛选/搜索空态提供「清空筛选」一键恢复按钮；「智能洗歌名」增加受影响曲数预览确认。

#### 页面 2：发现页（`DiscoverScreen`）
```text
现状痛点: 52dp空顶栏 + 40dp三段栏 + 折行2行频道胶囊 + UP栏 = ~300dp；封面4角贴满按钮
---------------------------------------------------------------------------------
3.0 重构:
+--------------------------------------------------+
| 推荐    收藏夹                    [🔍] [🔗导入]  |  <- 顶栏合并导航！省下整行60-90dp首屏高度
+--------------------------------------------------+
| [精选 UP] [为你推荐] [Hi-Res] [翻唱] [歌单]       |  <- 视觉32dp/热区44dp，单行LazyRow绝不折行
+--------------------------------------------------+
| [全部(2)] [UP1] [UP2] [+管理]          [⇅ 最热]  |  <- 仅「精选UP」态展示，紧凑单行
+--------------------------------------------------+
| 精选推荐                        [▶ 试听] [换一批] |
| +---------------------+  +---------------------+ |
| | [  16:10 纯净封面  ] |  | [  16:10 纯净封面  ] | |  <- 仅顶角16dp同心圆角；封面仅留右下时长
| |           [03:45]   |  |  [12P]    [42:10]   | |     与多P角标，彻底取消4角遮挡与滑卡误触
| +---------------------+  +---------------------+ |
| | 两行标题...          |  | 两行标题...          | |
| | UP 主        [+]    |  | UP 主        [✓]    | |  <- +/✓下移文字行右侧；点✓直接加歌单/提示
| +---------------------+  +---------------------+ |
| 更多音乐                                         |
| [76x48封面] 标题 [多P]              [+]   [⋮]    |  <- 点行=试听，点+=静默入库（不打断播放）
|             作者 · 12.3万播放                    |
+--------------------------------------------------+
```
- **首屏内容占比从 ~52% 提至 ≥ 72%（方案估值）**：合并顶栏导航与右上角 `🔍 搜索` / `🔗 链接导入`，单行瘦身频道条禁止折行。
- **全端统一搜索页**：点击 `🔍` 进入纯净搜索页（去掉输入框内占宽度的粉色「搜索」药丸，改用 `ImeAction.Search`）；删除文本立即自动恢复搜索历史与风格直达；输入后**顶部先秒出「曲库中已有 N 首」，下方接「B 站在线结果」**，打通全端找歌心智。
- **试听与入库边界清晰**：点行/卡 = 试听（若替换了原曲库/歌单队列，通过独立 Undo 提示「已切换试听 · 恢复原队列」）；点 `+` = 静默入库（多 P 卡片预标 `12P` 角标心理可预期）；点 `✓` = 唤起「加入歌单」Sheet 告别死点击；收藏夹未登录点按钮**1 步直达扫码登录 Sheet**，卡片改 `heightIn(min = 64.dp)`，全选诚实标注「全选本页 (N)」。

#### 页面 3：歌单页（`PlaylistsScreen`）
```text
一级：歌单总览（2列封面网格 / 列表切换）             二级：独立歌单详情页（按返回退回总览）
+--------------------------------------+          +--------------------------------------+
| 歌单 [6]              [⊞视图] [+新建] |          | [←]                      [🔍] [⋮管理]|
+--------------------------------------+          +--------------------------------------+
| [♥ 柔粉封面] 我喜欢的音乐      42首 › |          | [96x96 2×2拼图] 深夜写代码 BGM        |
+--------------------------------------+          |                 24 首 · 1小时32分     |
| +----------------+ +---------------+ |          |                 [🔀 默认:随机播放 ▾]  |
| | [ 2×2拼图封面 ] | | [ 单曲大封面 ] | |          +--------------------------------------+
| | [🔀]    [▶/⏸] | |        [▶/⏸] | |          | [▶播放全部] [🔀] [+添加] [⇅排序]      |
| +----------------+ +---------------+ |          +--------------------------------------+
| | 深夜写代码 BGM  | | 动漫燃曲精选   | |          | [封面] 曲目一                 ♥  [⋮] |
| | 24 首          | | 18 首         | |          |        歌手 · 03:42 · [离线]          |
| +----------------+ +---------------+ |          | (排序模式下右侧显示拖拽手柄 [≡])       |
+--------------------------------------+          +--------------------------------------+
```
- **彻底打通歌单策划闭环（`U-04`）**：独立二级歌单详情页提供「**+ 从曲库添加曲目**」多选 Sheet（空歌单亦直接提供主按钮）、「**⇅ 编辑排序**」（手柄直拖 + 上下移，直接复用 `updatePlaylist(trackIds = reordered)` 零 Schema 改动）、「**🔍 歌单内搜索**」与实时联动的 `▶/⏸` 播放态；默认模式胶囊热区达 `44dp`。
- **全端共用 `AddToPlaylistSheet`（`U-06`）**：替代居中单选 `AddToPlaylistDialog.kt:50`，顶部首行「+ 新建歌单」，下方支持多选 Checkbox（已入歌单默认勾选，可一次加入/移出多个歌单）。

#### 页面 4：设置页（`SettingsScreen`）
- **统一 L1 表面层级（`V-07`）**：账号卡与 4 大分组卡统一使用 L1 `surfaceBase` + `0.75dp hairline`，解决暗色账号卡反比普通行暗的倒挂；「关于 BiliWave」抽屉仅保留「检查更新」为主按钮，仓库/反馈/致谢/LICENSE/NOTICE 改为干净列表导航行，消灭 6 枚通栏粉色按钮墙（`SettingsScreen.kt:920-1028`）。
- **重整四大心智分组与彻底去术语化（`U-06`）**：
  1. **账号卡片**：未登录点击**1 步直达统一扫码登录 BottomSheet**（二维码 + 跳转 B 站 App + 保存相册 + 折叠网页凭据高级入口，告别 Sheet → Dialog 二次切换）；已登录「退出登录」强制 `BiliWaveDialog` 二次确认并说明「不删除本地曲库与歌单」。
  2. **播放与交互**：优先无损音质 / **全局默认播放模式** / **列表滑动快捷操作**（从「外观」迁回此处）。
  3. **缓存与存储**：边播边缓存 / 缓存上限 / 已占用容量（自动 `MB / GB` 换算 + 容量进度条 + 一键清理）。
  4. **外观**：主题模式 / 壁纸动态取色（Android 12+）。
  5. **数据与系统**：**曲库备份与迁移**（彻底消除 `脱敏 library.json（v1）` 与 `local_path` 开发术语泄漏，`SettingsScreen.kt:1322,1369`）/ **后台播放保护**（通过 `PowerManager.isIgnoringBatteryOptimizations` 在 `ON_RESUME` 实时展示「已开启 / 建议开启」徽章）/ 关于与更新。

### 3.3 核心高频任务路径步数对比表

| 核心高频任务 | 现行路径与步数 | 3.0 重构路径与步数 | 关键体验收益 |
| :--- | :---: | :---: | :--- |
| **复制 B 站链接导入曲库** | 6 步（`+` → 菜单 → 框 → 粘贴 → 解析 → 导入） | **2 步**（剪贴板轻条/点 `+` 自动解析 → 确认导入） | 步数 **-67%**，消除键盘顶爆弹窗 |
| **找歌（不确定是否在曲库）** | 5–6 步（先曲库搜无果 → 切发现 → 切搜索 → 重输） | **2 步**（统一搜索框同步呈现「曲库已有」+「B 站在线」） | 消除双页搜索心智分叉 |
| **新建歌单并加入 5 首歌** | 9 步（建歌单 → 遇空死胡同 → 切曲库 → 多选 → 加歌单） | **4 步**（新建自动进详情 → 点「+ 添加」→ 勾 5 首 → 完成） | 步数 **-56%**，全程在歌单语境闭环 |
| **调整歌单内曲目顺序** | **无法完成**（只能移出重加） | **2 步**（详情页点「⇅ 排序」→ 手柄拖拽 → 完成） | 补齐主题歌单最核心策划能力 |
| **单曲同时加入 2 个歌单** | 6 步（单选弹窗重复进出两次） | **3 步**（贴底多选 Sheet 勾选 A/B → 完成） | 步数 **-50%**，支持可视化移出 |
| **发现收藏夹未登录态登录** | 5 步（跳设置 → 点账号 → 选扫码 → 弹 Dialog） | **1 步**（直接拉起统一扫码登录 Sheet） | 步数 **-80%**，不跳离收藏夹语境 |
| **刷长列表回顶 / 退出合集** | 需猜 450ms 双击；展开合集按返回误退 App | **1 步**（单击当前 Tab 回顶；返回键逐级退出） | 100% 符合 Android 肌肉记忆 |

---

## 四、播放器核心舞台、手势物理与微动效体系

### 4.1 统一播放器四态转场状态机（连续手势驱动）

摒弃 `BiliWaveApp.kt:520-524` 的离散布尔弹窗与 `PlayerComponents.kt:519` 丢弃惯性速度的 `tween(180)`，收敛为统一的 `PlayerOverlayHost`，使用单一 `AnchoredDraggableState<PlayerSheetAnchor>(COLLAPSED, EXPANDED)` 输出归一化连续进度 `expansion ∈ [0f, 1f]`：

```mermaid
stateDiagram-v2
    [*] --> Hidden: "队列为空"
    Hidden --> Mini: "起播曲目 (spring 入场)"
    Mini --> Hidden: "清空播放队列 (spring 退场)"

    state "连续手势驱动域 expansion in 0.0 to 1.0" as ContinuousZone {
        Mini --> FullCover: "点击 MiniPlayer 或 上拉跟手"
        FullCover --> Mini: "点收起 / 预测性返回 / 下拉跟手"
        FullCover --> FullLyrics: "点击封面 / 顶部分段 / 左滑切换"
        FullLyrics --> FullCover: "点小封面 / 分段 / 返回键 / 右滑"
        FullLyrics --> Mini: "顶栏下拉 或 歌词顶边 NestedScroll 接管"
    }

    Mini --> QueueHalf: "点击队列图标 (62% 屏高)"
    FullCover --> QueueHalf: "点击播放队列"
    FullLyrics --> QueueHalf: "点击播放队列"
    QueueHalf --> QueueFull: "上拉扩展 (88% 屏高)"
    QueueFull --> QueueHalf: "列表顶边下拉回半展"
    QueueHalf --> Mini: "关闭队列 (来自 Mini)"
    QueueHalf --> FullCover: "关闭队列 (来自封面)"
    QueueHalf --> FullLyrics: "关闭队列 (来自歌词)"
```

**连续转场与预测性返回关键机制（零 Layout 重排，全部在 `graphicsLayer` 完成）**：
- **底层视差与底栏让位**：`expansion: 0 → 1` 时，底层主页面 `scale = lerp(1f, 0.95f, p)`、`cornerRadius = lerp(0.dp, 20.dp, p)`，黑幕 `alpha = lerp(0f, 0.42f, p)`；底部 `NavigationBar` 下滑退场 `translationY = lerp(0f, navBarHeight, (p * 2.5f).coerceAtMost(1f))`。
- **封面连续形变**：同一封面从 MiniPlayer `40dp (Radius.Xs)` 连续插值到全屏 `coverDp (Radius.Lg)` 与分层投影；MiniPlayer 右侧控件在 `p ∈ [0, 0.25]` 快速淡出，全屏顶栏与播控区在 `p ∈ [0.35, 1.0]` 错峰淡入。
- **Android 14+ 预测性返回**：在 `AndroidManifest.xml:21` `<application>` 开启 `android:enableOnBackInvokedCallback="true"`，全屏播放页接入 `PredictiveBackHandler`，将系统返回进度 `backEvent.progress` 实时映射为下沉位移与轻微缩放，松手自然衔接弹簧退场。
- **消除首播跳变**：从空队列起播时，`MiniPlayerBar` 以 `SpatialSnappy` 弹簧入场，不再瞬现把主列表顶跳 68dp。

### 4.2 全屏沉浸舞台：动态氛围、无界歌词、专业 Scrubbing 与队列拖拽

1. **封面动态氛围、播放态呼吸与双行歌词预览条去框化**：
   - 背景三点渐变与封面背后微光由 `ArtworkAmbientExtractor` 动态驱动（HSL 安全钳位 + 550ms 颜色插值）；
   - 封面尺寸随 `playback.isPlaying` 做 `1.0f ↔ 0.88f` 弹簧缩放（`SpatialSnappy`）并联动投影强弱；封面与 MiniPlayer 横滑切歌改用橡皮筋阻尼 + 方向性过渡动画；
   - **双行歌词预览条去框化（`PlayerComponents.kt:1213`）**：移除当前带圆角描边、酷似置灰表单输入框的灰底方框，改为无边框透明轻呼吸排版（轻点无缝切入全屏歌词）；
   - **底部主控区去多色混杂**：取消底部主控行中「列表循环青蓝色 + 播放钮玫红色 + 播放队列纯黑灰」的三色拼盘，两侧次级按钮统一为高雅 `textPrimary/textSecondary` 单色语义（仅激活单曲/随机态做轻量点缀或角标），让圆形播停主钮成为全屏唯一视觉焦点。
2. **无界渐隐居中歌词舞台（根治 `V-06` / `P-04`）**：
   - **去卡片去粉框**：移除 `SoftCardContainer` 外框与当前句粉色底块；`LazyColumn` 挂 `graphicsLayer(CompositingStrategy.Offscreen) + drawWithContent` 绘制顶部 14% / 底部 16% `BlendMode.DstIn` 渐隐透明边。
   - **真·黄金居中**：设置首尾 `contentPadding(top = 0.36 * H, bottom = 0.44 * H)`，让首句与尾句均可居中偏上停靠。
   - **纯 GPU 景深衰减（零重排）**：所有歌词维持统一基准字号，高亮放大与远距衰减完全在 `graphicsLayer` 按 `dist = |i - activeIndex|` 驱动（`dist=0`: `scale=1.0, alpha=1.0`；`dist=1`: `0.92, 0.52`；`dist=2`: `0.88, 0.34`；`dist>=3`: `0.86, 0.22`，API 31+ 可选 `0.5–1.8dp` 轻模糊；手动滚动时自动去模糊提亮至 `0.72`）。
   - **手动滚动时间瞄准线与状态完备**：手动滚动淡入居中时间戳线 + 跳转 `▶` 按钮；扩展 `LyricLoadState`（`Loading` / `Synced` / `PlainText` / `Instrumental` / `Empty` / `Error`）消除切歌闪烁「暂无歌词」；顶栏轻展示词源标签（如 `网易云 · 双语`），`-0.5s/0.0s/+0.5s` 偏移收进角落图标按需展开。
   - **按需高频跟拍**：仅当全屏播放页展开且处于播放态时，局部歌词同步精度提升至 `100ms`（后台/收起态维持 `500ms` 省电）。
3. **专业级三档 Scrubbing 进度条（`BiliWaveSeekBar`）**：
   - 自定义 `Canvas + pointerInput` 替代粗笨的 Material 3 Expressive 默认 `Slider`（`PlayerComponents.kt:1578`，实拍呈现过粗 `16dp` 红条 + 突兀大竖杠滑块 + 右端多余小红点）：改为 `4dp` 纤细优雅轨道，绘制 `bufferedPositionMs`（`PlaybackController.kt:133`）缓冲层与裁剪区间斜纹标示，彻底移除右端 stop-indicator 小红点；
   - 按压拖动时轨道由 `4dp` 弹簧增粗至 `8dp`，上方浮现 `tnum` 时间气泡，且修复 `formatMs`（`PlayerComponents.kt:2487`）支持 `≥ 60` 分钟格式化为 `H:MM:SS`；
   - **竖向三档精细微调**：依据手指相对轨道中心的竖向偏离 `|dy|` 自动切换 `1.0x 原速`（`≤ 48dp`）、`0.5x 半速`（`48–104dp`）、`0.25x 精细微调`（`> 104dp`），攻克 B 站 1–6 小时合集难以精准定位的痛点。
4. **播放队列面板（`PlaybackQueueBottomSheet`）手势升级**：
   - 取消 `skipPartiallyExpanded = true`（`PlayerComponents.kt:1650`），支持 `62%` 半展 / `88%` 全展两档自适应高度；
   - 行右侧提供 `44dp` 热区 `DragHandle` 直拖重排（含边缘自动滚屏与跨槽微震动），全列表项挂 `Modifier.animateItem()`；
   - 当 `currentIndex` 滚出可见区时浮现「定位当前」胶囊按钮；撤销横幅接入独立 `UndoBannerState` 并用 `AnimatedVisibility` 丝滑显隐；清空队列确认钮采用 `errorFill`。

### 4.3 `BiliWaveSwipeActionRow` 边缘防冲突与全端手势仲裁矩阵

| 冲突场景 | 现行缺陷（源码核实） | 3.0 确定性手势仲裁规则 |
| :--- | :--- | :--- |
| **全面屏边缘返回 vs 列表左右滑** | `BiliWaveSwipeActionRow.kt:127` 未排除边缘热区，侧滑返回常闪红底 | 在 `awaitFirstDown` 检查 `down.position.x`，落入左/右 **`28.dp` 系统边缘排除带**内直接 `return` 不消费，100% 让渡系统返回与预测性返回 |
| **多行并发滑动 / 滚滑并发** | `BiliWaveApp.kt:128-131` `activeRowSwipes` 为死代码，无互斥 | 删除死代码，引入 `LocalSwipeRowCoordinator`（持有 `activeRowKey`）：新行锁定时自动复位其他行，外层 `LazyColumn` `isScrollInProgress` 时全行归位；松手回弹改用 `Animatable` 承接手速 |
| **发现页横滑大卡 vs 下拉刷新** | `DiscoverScreen.kt:980` `FeaturedRailGestures` 放大 `1.8x touchSlop` 致横滑发涩 | 移除 slop 放大，改为首帧方向角锁：`abs(dy) > abs(dx) * 1.15f` 透传竖向给 `PullToRefreshBox`，横向保持原生 `1.0x` 灵敏度 |
| **MiniPlayer 上拉 vs 横滑切歌** | 上拉松手才切布尔，左右 `72dp` 硬截断无阻尼 | 单 `pointerInput` 角度门控：`abs(dx) >= abs(dy) * 1.6f` 进橡皮筋横滑切歌；`dy < -slop && abs(dy) > abs(dx) * 1.25f` 实时驱动 `AnchoredDraggable` 连续展开 |
| **歌词列表竖滑 vs 全屏下拉关闭** | 外层 `pointerInput` 无法在歌词顶边接管下拉 | 歌词页外挂 `NestedScrollConnection`：`onPostScroll` 将顶部未消费向下余量 `available.y > 0` 实时转发给 `AnchoredDraggable` |
| **队列拖拽排序 vs 左滑移出** | 尚未支持拖拽 | 右侧 `48dp` 手柄独占竖向重排并屏蔽同行横滑；行主体保留点击切播 + 左滑移出 |

### 4.4 `BiliWaveMotion` 弹簧参数表、5 级 `BiliWaveHaptics` 与减少动画降级

#### A. 统一物理动效表（`ui/theme/Motion.kt`，全部遵守 `LocalReducedMotion` 门控）

| Token 名 | 核心场景 | Compose Spec 参数 | 减少动画（`ANIMATOR_DURATION_SCALE == 0`）降级策略 |
| :--- | :--- | :--- | :--- |
| **`SpatialExpressive`** | MiniPlayer ↔ FullPlayer、封面共享形变、封面 ↔ 歌词切换 | `spring(dampingRatio = 0.86f, stiffness = 380f)` | `tween(140, LinearEasing)` 纯淡入淡出，取消大位移与缩放 |
| **`SpatialSnappy`** | 分段滑块、列表滑动回弹、封面播停缩放（`1.0f ↔ 0.88f`）、队列 `animateItem()` | `spring(dampingRatio = 0.82f, stiffness = 520f)` | `snap()` 或 `tween(100)` 无缩放直切 |
| **`TactileBounce`** | 收藏爱心点亮、滑动越阈值图标弹出、播放主圆钮按压回弹 | `spring(dampingRatio = 0.58f, stiffness = 620f)` | 取消过冲，改 `tween(120)` 交叉淡变 |
| **`PressMicro`** | 主按钮/胶囊/卡片按压缩放（`0.94f–0.96f`） | 按下 `spring(1.0f, 1400f)`；松开 `spring(0.72f, 600f)` | 禁用缩放，仅保留 Ripple |
| **`ScrubExpand`** | 进度条拖动加粗（`4dp → 8dp`）与气泡弹出 | `spring(dampingRatio = 0.78f, stiffness = 700f)` | `tween(80)` 直接切高度 |
| **`LyricFocus`** | 歌词当前句缩放/景深与时间线显隐 | `spring(0.90f, 320f)` + `tween(260)` | `tween(120)` 纯透明度切换，禁用模糊与缩放 |
| **`TabFadeThrough`** | 4 大主 Tab 切换 | `fadeIn(150ms, delay=30ms) + scaleIn(0.985f)` / `fadeOut(90ms)` | 纯 `fadeIn(80ms) / fadeOut(60ms)` |
| **`AmbientColor`** | 全屏封面动态氛围渐变切色 | `tween(550, FastOutSlowInEasing)` | `tween(250)` 快速平滑切色，停止背景漂移 |
| **`InfiniteIdle`** | `PlayingEqualizerOverlay` 音律柱、骨架屏扫光 | 仅在播/加载可见时运行 | **完全冻结**：音律柱静态三柱，骨架屏静态底色，零持续 GPU 唤醒 |

> **减少动画全局注入机制（与桌面端 `prefers-reduced-motion` 归零策略对齐）**：在 `MainActivity` 监听 `Settings.Global.ANIMATOR_DURATION_SCALE == 0f`（通过 `ContentObserver` 实时同步）注入 `LocalReducedMotion`，所有 `BiliWaveMotion` 工厂、播控钮按压缩放与 `InfiniteTransition` 隐式消费并在减弱动效下归零大位移与持续动画，确保全仓无漏网动画并与桌面端无障碍动效语言保持跨端一致（纯 Android 层落地，不涉及任何 Rust/FFI/契约改动）。

#### B. 5 级触觉反馈规范（`ui/theme/Haptics.kt`，严守系统触觉开关）

| 触觉层级 | 原生常量降级链（API 34 → 30 → 27 → 26） | 严格限定触发场景（宁缺毋滥） |
| :--- | :--- | :--- |
| **Tier 0 · Silent** | 无 | 列表普通滚动、次级筛选、打开普通菜单、歌词自动滚动、普通关闭 |
| **Tier 1 · MicroTick** | `SEGMENT_FREQUENT_TICK` → `TEXT_HANDLE_MOVE` → `CLOCK_TICK` | 精细 Scrubbing 切档/吸附裁剪点；队列拖拽跨过曲目槽位；歌词手滚跨句；主 Tab 与分段切换 |
| **Tier 2 · CrispClick** | `TOGGLE_ON/OFF` / `CONFIRM` → `CONTEXT_CLICK` → `VIRTUAL_KEY` | 播放/暂停主钮；上下首；4 态模式切换；歌词点击跳播；收藏点亮/取消 |
| **Tier 3 · ThresholdSnap** | `GESTURE_THRESHOLD_ACTIVATE/DEACTIVATE` → `TEXT_HANDLE_MOVE` → `KEYBOARD_TAP` | `BiliWaveSwipeActionRow` 越阈值瞬间；MiniPlayer/封面横滑越阈值瞬间（**彻底替换 `PlayerComponents.kt:238,242` 的沉重 `LongPress`**）；下拉刷新/全屏下拉越阈值 |
| **Tier 4 · Confirm / Reject** | 确认 `CONFIRM`/`DRAG_START`；危险/失败 `REJECT` → `LONG_PRESS` | 长按进多选；队列拖拽起手抓起；左滑确认删除 / 清空队列 / 失败拒绝（`REJECT` 双脉冲区分于正向动作） |

---

## 五、操作逻辑、状态分层与播放自愈闭环

### 5.1 `BiliWaveViewModel` 60 字段单体 State 拆分为 5 层架构

将 `BiliWaveViewModel.kt:188-274` 巨型 `BiliWaveUiState` 彻底解耦，根节点 `BiliWaveApp` 仅订阅导航壳极小状态，同步解决 **Compose 重组风暴** 与 **跨页状态耦合**：

```mermaid
flowchart LR
    subgraph CORE["数据与播放引擎层 (Singleton)"]
        GW["BiliWaveCoreGateway + LibraryMutationQueue (Mutex)"]
        PC["PlaybackController (TransitionGen + CircuitBreaker)"]
        CPS["CollectionProgressStore (IO Async)"]
        MCM["MediaCacheManager (Incremental Stats)"]
    end

    subgraph VM["BiliWaveViewModel 五层状态切片"]
        L1["1. AppShellState (Tab与浮层开关)"]
        L2["2. LibraryAndPlaylistState (曲库/歌单/设置 + 乐观层)"]
        L3["3. DiscoverUiState (推荐/搜索/收藏夹独立切片)"]
        L4["4. ModalAndTransientFlows (QR/下载进度/弹窗态)"]
        L5["5. HighFreqAndBus (playbackProgress / collectionProgressMap / uiEvents / undoBanner)"]
    end

    subgraph UI["Compose 界面层 (按需局部订阅)"]
        ROOT["BiliWaveApp 根壳 (仅订 L1 + L5.events/undo)"]
        LIB["LibraryScreen (仅订 L2 + 局部 L5.collectionProgress)"]
        DIS["DiscoverScreen (仅订 L3 + tracksLookup)"]
        PLY["PlaylistsScreen (仅订 L2.playlists + tracksMap)"]
        SET["SettingsScreen (仅订 L2.settings/cache + L4.update/qr)"]
        PLR["PlayerOverlayHost (仅订 playbackState + L5.progress)"]
    end

    GW --> L2
    MCM --> L2
    GW --> L3
    CPS --> L5
    PC --> L5
    L1 --> ROOT
    L2 --> LIB & PLY & SET
    L3 --> DIS
    L4 --> SET & ROOT
    L5 --> ROOT & LIB & PLR
```

### 5.2 彻底根治全部 7 项 P0 逻辑隐患（100% 纯 Kotlin 落地）

1. **根治 `L-01`（并发 RMW 丢曲目与点击迟钝）**：
   - 引入 `LibraryMutationQueue`（基于 `Mutex` + 单调 `mutationVersion: AtomicLong`），所有曲库/歌单 RMW 操作（`toggleFavorite`、`addTrackToPlaylist`、`removeTrackFromPlaylist`、`addDiscoverItemToPlaylist`）在锁内读取最新权威状态提交，并直接以返回对象增量更新内存，**取消单条修改后全量重调 `gateway.loadLibrary()`**；后台全量刷新写入前校验 `startedVersion == currentVersion()` 防旧快照覆盖。
   - 新增 `optimisticFavorites: Map<String, Boolean>` 乐观层实现红心 0ms 瞬时变色，失败精确回滚并报错；将 `toggleDiscoverFavorite` 与 `importTrackToLibrary` 全部纳入统一的 `inFlightImportKeys` 防重入保护。
2. **根治 `L-02`（批量删曲/删合集连环重启播放器与半删脱节）**：
   - 在 `PlaybackController` 新增原子方法 `onTracksDeleted(trackIds: Set<String>)`，一次性从队列与 ExoPlayer Timeline 剔除所有命中曲目；仅当最终剩余非空且**原处于播放态**时才平滑切往目标曲目（暂停态保持暂停，彻底修复 `PlaybackController.kt:1000` 冷启暂停删歌误开播）。
   - `deleteTracks` / `deleteCollection` / `renameCollection` / `favoriteTracks` 的 `onFailure` / `finally` 强制回读 `loadLibrary()` 与 `syncLibraryTracks()`，保证部分失败时 UI 与磁盘严格一致。
3. **根治 `L-03`（切歌代际竞态与流自愈熔断）**：
   - 在 `PlaybackController` 引入单调 `transitionGeneration: AtomicLong`，任何改变目标曲目的路径（`playQueue` / `playQueueIndex` / `skipNext` / `skipPrevious` / `onTracksDeleted` / `onMediaItemTransition`）必须统一取消在途 `playJob` + `recoveryJob` 并递增代际号。
   - `resolving == true` 时，`skipNext` / `skipPrevious` / `playQueueIndex` 直接更新内存 `PlaybackQueue` 并重入 `loadAndPlayQueue`，绝不操作旧 Timeline；所有 `recoverExpiredStream` 与 `loadAndPlayQueue` 的 `try/catch` 分支均须校验 `gen == transitionGeneration.get() && currentTrack?.id == trackId` 与 `mediaIdMatchesTrack`。
   - **错误分级与连续失败熔断器（`ConsecutiveFailureCircuitBreaker`）**：区分 A 类瞬态/403（先 CDN 备用切流，再最多 2 次退避刷新）与 B 类永久失效（`-404`/`62002`/版权受限，跳过无效重试直接判跳）；维护 `consecutiveFailureCount`（任何曲目 `STATE_READY` 归零），队列剩余 > 1 首且非 `single` 非 `order_once` 末曲且 `< 3` 时自动跳下一首并温和提示；**连续失败 `≥ 3` 次立即熔断停播**，防止地铁断网或风控 `-352/-412` 刷爆 API。
4. **根治 `L-04`（`StreamResolutionRegistry` 键错位导致 `backupUrls` 失效）**：
   - 在 `BiliHttpDataSourceFactory.kt:329, 485` 修复 `track.cacheKey != track.id` 时的键失配：通过 `DataSpec.customData` 传递 `ResolvedStreamRef(trackId, backupUrls)` 并在 `StreamResolutionRegistry` 增加 `byCacheKey` 二级索引，使章节切片与共享缓存键曲目在主 CDN 返回 403/404/410 时 100% 恢复毫秒级备用节点无缝切换与 `StreamHeaderRegistry` 兜底。
5. **根治 `L-05`（Cookie `-101` 过期僵尸登录态复活）**：
   - 当 `refreshAuthStatus(refresh = true)`（`BiliWaveViewModel.kt:3294`）确认服务端凭据失效（`status.hasCookie && !status.loggedIn`，排除网络异常）时，在 `authMutex` 内直接调用 `gateway.logout()` 原子清空 Android Keystore、Rust `self.creds`、`StreamHeaderRegistry` 与 `StreamResolutionRegistry`，并通过 `UiEvent.PromptReAuth` 给出一次性温和提醒「B 站登录已过期，请重新登录」。
6. **根治 `L-06`（冷启动 IO 线程跨线程调用 `PlaybackController` 与双重初始化竞态）**：
   - `BiliWaveApplication.ensureCoreReady()`（`BiliWaveApplication.kt:130-152`）仅在 IO 线程产出首份 `LibrarySnapshot` 并随 `CoreInitState.Ready(backendName, initialSnapshot)` 发布；同步 `PlaybackController` 的 `setPlayMode` / `syncLibraryTracks` 严格切回主线程（`Dispatchers.Main.immediate`）执行；`BiliWaveViewModel` 直接消费 `initialSnapshot` 消除二次 `loadLibrary()`，且 `restorePersistedQueueIfEmpty()` 必须等待 `playbackController.awaitInitialConnection()` 握手结束后执行，杜绝与后台活队列闪跳竞态。
7. **根治 `L-07`（Service 冷唤醒失效与 `simPlaybackActive` 假播死锁）**：
   - 在 `BiliWavePlaybackService` 覆写 Media3 `MediaSession.Callback.onPlaybackResumption()`，进程冷启被蓝牙耳机/系统媒体卡片唤醒时，自动确保核心就绪并从 `PersistedPlaybackSnapshot` + `CollectionProgressStore` 还原队列与断点。
   - **生产环境移除 `simPlaybackActive` 静默假播**（仅保留 JVM 单测替身），连接超时展示可重试错误态；若 `attachPlayer` 晚到且存在待播意图，自动接管并真实起播。

### 5.3 核心业务闭环精修（P1 / P2 全覆盖）

- **试听一键转入库无缝续播（4 重裂缝全修）**：
  1. `DiscoverLibraryLookup`（`Models.kt:436`）严格过滤 `track.isChapter != true`，避免章节切片阻塞原视频入库；
  2. `importTracksAndPromote`（`BiliWaveViewModel.kt:1100`）全量扫描队列中所有匹配 `(bvid, cid)`（兼容 `cid == 0`）的 preview 项批量升级；
  3. 统一全屏页 `importTrackToLibrary` 与发现页的多 P 探测及防重入；
  4. 保留当次播放零中断特性，同时在单曲循环 `REASON_REPEAT`、切离再切回、或 403 自愈时自动将遗留 `biliwave://preview/...` MediaItem 懒升级为正式 `biliwave://track/{id}`（带 `customCacheKey`），恢复边播边缓存。
- **4 态模式、双层队列与合集断点一致性**：
  - 用显式 `QueueModeOverride`（`NONE` / `PLAYLIST_DEFAULT(playlistId)` / `COLLECTION_GUARD(collectionKey)`）替代模糊布尔 `isModeOverride`：曲库点「随机全部」不再因后续点单曲意外退回列表循环；合集反随机保护态下切换模式仅作用于当前合集，不篡改全局 `settings.playMode`。
  - 修复 `PlaybackQueue.moveItem` / `moveToPlayNext`（`PlaybackQueue.kt:416,438`）在 `shuffle` 模式下严禁覆写 `originalItems`；修复队尾移除当前曲按 `list_loop` 归零 / `order_once` 停止（`PlaybackQueue.kt:484`）；删除歌单时同步将同源队列 `QueueSource` 降级为 `QueueSource.NONE`。
  - 修复 `recordProgressForTrack`（`BiliWaveViewModel.kt:724`）使用与 `reversedCollectionKeys` 一致的合集顺序且在 `single` 模式下禁用近尾跳集；修复 `flushPlaybackProgress`（`BiliWaveViewModel.kt:580`）去掉 `maxOf` 真实记录回拖进度；冷启恢复队列同步读入 `CollectionProgressStore` 断点；403 自愈时当 `controllerPos == 0L` 优先采用缓存绝对进度续播（`PlaybackController.kt:1467`）。
- **独立 Undo 事务总线与辅助闭环**：
  - 建立独立 `UndoBannerState`（5 秒窗口，永不被普通 Toast 顶掉），覆盖队列删曲（记录 `removedPositionMs` 原位续播）、**新增「清空播放队列」完整快照 Undo**、歌单移出校验存在性。
  - 睡眠定时器改为 `SystemClock.elapsedRealtime()` 截止时刻防休眠漂移，且「播完本首」改用 Media3 原生 `controller.pauseAtEndOfMediaItems = true`，彻底消除偷切下一首与浪费预加载流量。
  - 本地导入仅在 `currentTrack == null` 时自动起播；播放器重复状态提示改用单调 `noticeSeq` 事件流防 `distinctUntilChanged` 吞掉反馈；`ShareUrlExtractor.kt:21` 补齐 `bili2233.cn`、含 `-`/`_` 的 `b23.tv`、`bilibili.com/list/...` 与无效分享提示；`MainActivity.onResume` 触发 `onForegroundResumed()` 使 DeepLink 扫码返回免等 2 秒立刻轮询。

---

## 六、120Hz 渲染流畅度、图片管道与起播性能工程

### 6.1 Compose 重组下沉与 Stability 加固

1. **彻底根治 500ms 主线程全库扫描与每 5s 击穿重组（`F-01`）**：
   - 在 `BiliWaveViewModel` 于 `Dispatchers.Default` 维护预计算索引 `trackId -> CollectionMembership`（仅 `tracks` 变更时刷新一次）。
   - 进度持久化协程改用 `playbackProgress.sample(5_000L)`（曲目切换/暂停立即触发）+ `flowOn(Dispatchers.IO)`，彻底脱离主线程；`collectionProgressMap` 独立暴露，仅由 `LibraryScreen` 内相关合集卡按 `key` 局部 `map { it[key] }.distinctUntilChanged()` 订阅。
2. **消除高频动画 Composition 重组与空转（`F-06`）**：
   - **Shimmer 骨架屏（`BiliWavePrimitives.kt:1441`）**：将 `rememberShimmerAlpha()` 改为返回 `State<Float>`，下沉至 `Modifier.drawBehind { drawRoundRect(color, alpha = alphaProvider(), ...) }`，从 60/120fps 全树重组降至 **0 次 Composition 重组**。
   - **音律柱动画（`BiliWavePrimitives.kt:593`）**：向列表行传入 `isPlaying: Boolean`，仅 `isCurrent && isPlaying` 且页面可见时启动 `InfiniteTransition`，暂停态显示静态三柱图标，零持续 VSync 唤醒。
   - **手势与键盘动画优化**：`SwipeAction` 改为 `@Immutable`；拖拽位移用 `Animatable.snapTo` 消除每帧 `scope.launch` 协程分配（同步修复 `PlayerComponents.kt:510`）；IME 弹起时底栏改用 `graphicsLayer` 滑出/瞬切，避免 `expandVertically` 触发 `LazyColumn` 逐帧重排；`HorizontalPager` 改 `beyondViewportPageCount = 0`（或以 `SaveableStateHolder` 替代）消除首帧双页组合与隐藏页重组。
   - **消除主体 O(N) 计算与主线程杂项 IO**：预计算歌单曲目映射（`PlaylistsScreen.kt:285`）、删除每帧构建的 `locateIndexMap` 改为点击定位时按需计算（`LibraryScreen.kt:610`）、`remember(searchQuery)` 包装 `ShareUrlExtractor.extract`（`DiscoverScreen.kt:810`）、`QrCodeImage.kt:87,117` 改 `produceState + Dispatchers.Default` 与单 `Path` `drawPath`、`LICENSE/NOTICE` 改 `produceState + Dispatchers.IO`、`PlaybackController.startProgressLoop` 暂停时 `collectLatest` 彻底休眠。
3. **Strong Skipping + `compose_stability.conf` + 列表槽位复用**：
   - 新增 `android/app/compose_stability.conf` 标定 `BiliWaveViewModel`、`PlaybackController`、核心只读数据模型与 `StateFlow`/`File`/`Uri`，并在 `build.gradle.kts` `composeCompiler` 块挂载与支持 `-PbiliwaveComposeReports=true` 报告导出；聚合回调封装为 `@Immutable` Actions 对象。
   - 为全仓 `LazyColumn` / `LazyRow` 异构项补齐 `key` 与 `contentType`（涵盖 `LibraryScreen`、`DiscoverScreen`、`PlaylistsScreen`、`AddToPlaylistSheet`）。

### 6.2 Coil 图片管道与零闪屏加载工程

1. **B 站图床服务端 WebP 缩略图降采样**：在 `playback/BiliImageHeaders.kt:35` 扩展 `normalizeImageUrl(raw, widthPx, heightPx)`，对 `*.hdslb.com` 未带 `@` 后缀的原图按分档桶（`160 / 320 / 480 / 640 / 720`，防止缓存碎片）拼接 `@${w}w_${h}h_1c.webp`，单张列表封面体积预计从 150–600KB 压至 **12–45KB（下降 80%–90%，方案估值）**。
2. **提升同域并发与内存配置**：`BiliImageHeaders.createBiliOkHttpClient()`（`:66`）配置 `maxRequests = 64`、`maxRequestsPerHost = 12`（破除 `i0.hdslb.com` 默认 5 并发排队）与 `ConnectionPool(8, 5min)`；`BiliWaveApplication.newImageLoader()`（`:97`）开启 `.allowRgb565(true)` 与 20% 内存缓存配额；为 `UserAvatar`（`PlayerComponents.kt:2402`）补齐 `.size(sizePx)`。
3. **消除二次重组、3 层 Overdraw 与跨尺寸闪屏**：移除 `MediaCoverBox`（`BiliWavePrimitives.kt:868,902`）的 `imageLoaded` 状态切换，改用 Coil 原生占位与 Draw Phase 绘制；`ArtworkThumb`（`PlayerComponents.kt:2349`）接入 `placeholderMemoryCacheKey`（全屏 276dp 大图无缝承接列表/MiniPlayer 内存缓存），图片就绪后停止绘制底层渐变与音符图标。
4. **Media3 锁屏/通知栏封面复用 Coil 缓存**：替换 `BiliWavePlaybackService.kt:88` 的裸 `DataSourceBitmapLoader`，实现基于 Coil `context.imageLoader.execute(size = 512, allowHardware = false)` 的自定义 `BitmapLoader`，切歌锁屏封面毫秒复用缓存、零重复网络下载。

### 6.3 冷启动去重、TTFA 音频起播提速与 R8 / Baseline Profile

1. **冷启动 2× `loadLibrary` + 3× `SimpleCache` 扫盘 → 1× 异步按需（`F-03`）**：
   - `ensureCoreReady()` 读取 1 次 `library.json` 立即发射 `CoreInitState.Ready(backendName, initialSnapshot)` 解锁首帧；`SimpleCache` 初始化、容量清理与统计刷新拆至后台异步任务；`BiliWaveViewModel.init` 的 4 份 `SharedPreferences` 与 `CollectionProgressStore` 加载移入 `Dispatchers.IO`；`MediaCacheManager.isTrackCached()` 主线程仅读内存快照（移除主线程同步扫盘回退，`MediaCacheManager.kt:153`）。
2. **音频 TTFA 三重提速（`F-04`）**：
   - **事件驱动连接**：`PlaybackController.connect()` 暴露 `CompletableDeferred<Player>`，消灭 `repeat(20) { delay(100L) }` 轮询；
   - **音频级 `DefaultLoadControl` + `media3-datasource-okhttp`**：在 `BiliWavePlaybackService.kt:59` 注入音频缓冲参数（`minBufferMs = 15_000`、`maxBufferMs = 45_000`、`bufferForPlaybackMs = 600`、`bufferForPlaybackAfterRebufferMs = 1_500`），将 `DefaultHttpDataSource` 升级为共享 HTTP/2 连接池的 `OkHttpDataSource.Factory`，并改 `RoutingDataSource` 为按需懒创建；
   - **下一首静默预解析 + 增量缓存统计**：当前曲 `STATE_READY` 稳播 3 秒后后台预解析 `queue.nextIndex(isAutoAdvance = true)` 写入 `StreamResolutionRegistry`（TTL 40 分钟）；在线流 `close()` 仅传出具体 `cacheKey` 增量更新单条缓存态，彻底消除每次 Seek 触发全盘扫描（`BiliHttpDataSourceFactory.kt:392`）。
3. **收窄 `proguard-rules.pro` 与 Baseline Profile（`F-05`）**：
   - 删除 `android/app/proguard-rules.pro:52,59-60` 过度宽泛的 `-keep class androidx.media3.**` 与 `-keep class coil.**`（仅保留 `BiliWavePlaybackService` 与自定义 `ImageLoaderFactory`），收窄 `:30,37` 对全包 `Companion` 的无差别保留至 `@Serializable` DTO 类，释放 R8 Full Mode 裁剪能力。
   - 新增 `:baselineprofile` 模块（集成 `androidx.profileinstaller` 与 `androidx.baselineprofile`），覆盖冷启动首屏、曲库 Fling + 合集展开、发现横滑 + 列表 Fling、全屏播放页 + 歌词/队列 4 条核心 CUJ，将 `baseline-prof.txt` / `startup-prof.txt` 打包随 Release 分发。

### 6.4 量化性能验收基准与实测采集门禁表

> 以下目标值与现状估算均为静态审计阶段「**方案估值**」，实施前须先在目标设备采基线（Before），实施后同口径复跑验收（After）。

| 性能指标 | 当前预估（方案估值） | 3.0 验收目标（方案估值） | 可复跑实测采集命令 / 门禁方式 |
| :--- | :--- | :--- | :--- |
| **冷启动 TTID（首帧）** | 650–1100 ms | **≤ 400 ms**（降幅 ≥ 35%） | `adb shell am force-stop com.biliwave.android` 后连跑 5 次取中位数：`adb shell am start-activity -W -n com.biliwave.android/.MainActivity` |
| **冷启动 TTFD（曲库可交互）** | 1100–2200 ms | **≤ 600 ms**（降幅 ≥ 45%） | `LibraryScreen` 接入 `ReportDrawnWhen`，Macrobenchmark `StartupTimingMetric` 采集 `timeToFullDisplayMs` |
| **快速滑动掉帧率（Jank）** | 8%–18% | **≤ 2.0%**（P95 **≤ 12ms** @60Hz / **≤ 8ms** @120Hz） | 直接复用仓库压测脚本执行前后对照：`.\scripts\bench_android_jank.ps1 -MaxJankyPct 2.0`（输出 `results.csv` 汇总多场景 `gfxinfo`）；单场景复测：`adb shell dumpsys gfxinfo com.biliwave.android reset` → 10s 滑动 → `adb shell dumpsys gfxinfo com.biliwave.android framestats` |
| **边播边滑每 5s 周期尖刺** | 每 5s 16–40ms 掉帧 | **0 次周期尖刺**（`BiliWaveApp` 重组 = 0/min） | Layout Inspector Recomposition Counts 观测 60s + Perfetto 抓 Main Thread 500ms/5s slice |
| **首次点播 TTFA（在线未缓存）** | 900–2200 ms | **≤ 500 ms**（Wi-Fi，降幅 ≥ 50%） | `PlaybackController` 埋点 `t_tap -> STATE_READY && isPlaying`，`adb logcat -s BiliWavePerf` 统计 10 首 P50/P90 |
| **切歌 TTFA（预解析命中）** | 600–1400 ms | **≤ 200 ms**（降幅 ≥ 70%） | 同上埋点统计自动连播 / 下一首 10 次 P50/P90 |
| **Compose Skippable 占比** | 存在多个 Unstable Lambda | **≥ 92%**；核心列表行 **100% Skippable** | `.\gradlew.bat :app:assembleRelease -PbiliwaveAllowUnsignedRelease=true -PbiliwaveComposeReports=true` 核查 `app/build/compose_compiler/*` |
| **封面单张体积与内存增量** | 150–600 KB；滑 200 项 +40–80MB | **≤ 45 KB**（WebP）；滑 200 项内存增量 **≤ 25 MB** | `adb shell dumpsys meminfo com.biliwave.android` + OkHttp EventListener 统计 `hdslb.com` 响应字节 |
| **Release DEX 体积** | 含全量 Media3/Coil 冗余类 | 缩减 **1.5–3.0 MB**（且 Release 全功能回归通过） | `apkanalyzer dex packages app-release-unsigned.apk` 对比裁剪前后 |
| **StrictMode 主线程 IO** | 冷启与刷新多处磁盘读违规 | **0 次 `DiskReadViolation` / `DiskWriteViolation`** | Debug 构建在 `BiliWaveApplication.onCreate()` 临时开启 `StrictMode.ThreadPolicy` 查 `adb logcat -s StrictMode` |

---

## 七、交叉核对：维护者已拍板的关键设计决策项（全选 A）

> **拍板记录（2026-12-23）**：维护者已确认 **`D-01`–`D-06` 全部采用方案 A**，后续 Batch V1–V6 严格按各条方案 A 落地。

| 决策编号 | 决策主题 | 方案 A（推荐） | 方案 B（备选） | 利弊权衡与影响面 |
| :---: | :--- | :--- | :--- | :--- |
| **D-01** | **默认主题策略与品牌气质** | **默认跟随系统**（暗色采用 Warm Obsidian `#09090C` 对齐桌面端，浅色采用 Porcelain `#F3F4F6`），保留「深色/浅色/跟随系统」切换 | 首次安装默认强制 **Warm Obsidian 暗色模式**（用户可手动切浅色或跟随系统） | 方案 A 尊重系统习惯且双模式均已过 WCAG AA；方案 B 首次开屏视觉氛围最强、与桌面端默认观感最一致，但对白日户外用户略激进。 |
| **D-02** | **底部 Chrome 视觉形态** | **轻盈悬浮胶囊 `MiniPlayerBar`（`54dp`, `Radius.Md`）+ 紧凑 `NavigationBar`（`58dp`）**，多选态自动收起底栏与 MiniPlayer | **全宽紧贴一体化底栏**（MiniPlayer 无左右外边距直接吸在底栏正上方，零缝隙） | 方案 A 更具 `Liquid Glass` 现代轻盈悬浮感、与连续上拉展开形态最自然衔接；方案 B 视觉最朴素紧凑、极限多省 6–8dp 高度。 |
| **D-03** | **发现页精选大卡 `+`/`✓` 入库按钮落位** | **封面零交互按钮**（仅保留右下时长与多 P 角标），将 `+`/`✓` 移至封面下方标题行右侧，长按开抽屉 | **封面保留右上角单一轻量 `+`/`✓` 圆钮**（取消左上 `⋮` 与左下红播放钮），文字区保持纯文本 | 方案 A 彻底消灭横滑大卡时的大拇指误触，封面 100% 纯净；方案 B 操作辨识度略高，但横滑仍有轻微误触可能。 |
| **D-04** | **歌单与合集的二级承载形态** | **歌单升格为独立二级详情页**（推入沉浸头图+加歌+排序）；**合集统一采用独立全高 Sheet / 二级页**（告别曲库原地展开百行） | **歌单升格为独立二级详情页**；曲库内 **≤ 12 集的小合集保留原地轻展开（加 Sticky Header）**，> 12 集进详情页 | 方案 A 交互模型最统一、返回栈最清晰、列表性能最优；方案 B 照顾到 2–5P 轻合集快速扫一眼的习惯，但存在双态维护成本。 |
| **D-05** | **独立 Undo 安全网与删除保护策略** | 建立**独立 `UndoBannerState`（5 秒窗口）**，覆盖队列删曲、清空队列、歌单移出；**删除曲库本地曲目保留二次确认 Dialog** | 所有删除（含曲库删单曲）均免弹窗改为 5 秒软删 Undo（仅清空/批量删保留 Dialog） | 方案 A 零破坏既有用户对「曲库删歌有确认」的安全预期，同时把高频可逆操作（队列/歌单）做到丝滑无阻；方案 B 更快但易令误触用户焦虑。 |
| **D-06** | **Baseline Profile 模块落地节奏** | 在 **Batch V6 引入 `:baselineprofile` Gradle 模块**，实机/托管模拟器生成并随仓库提交 `baseline-prof.txt` | **3.0 仅先落 `proguard-rules.pro` 精简 + `compose_stability.conf` + `profileinstaller`**，`:baselineprofile` 推迟至 3.1 独立维护 | 方案 A 可拿满首次安装冷启动与首滑 20%–35% AOT 加速红利（方案估值），但需本地连一台 API 33+ root 模拟器或真机生成一次 profile；方案 B 零额外 Gradle 模块维护负担。 |

---

## 八、分批实施路线图（Batch V1–V6）与行为级验收门禁

遵循 `AGENTS.md`「按领域小批次推进、每批过行为级验收门禁再进下一批」纪律，将 3.0 重塑拆为 **6 个低耦合、无循环依赖的独立批次**（全部保持 `biliwave-ffi`/`.so` 与 `library.json` v1 Schema 零变更）：

| 批次 | 定位与前置依赖 | 核心改动范围与涉及文件清单 | 自动化回归与行为级验收门禁 |
| :--- | :--- | :--- | :--- |
| **Batch V1**<br>状态基石、逻辑止血与主线程清零 | **前置：无（最高优先地基）**<br>覆盖：`L-01~L-08`、`F-01~F-03` | • `BiliWaveViewModel.kt`（5 层状态切片、`LibraryMutationQueue`、乐观收藏、独立 `UndoBannerState`、`-101` 真注销、`recordProgressForTrack` 索引+IO 节流、异步 Prefs）<br>• `PlaybackController.kt`（`transitionGeneration` 代际锁、`onTracksDeleted` 原子批量删、熔断器、去生产假播、403 进度保护、`pauseAtEndOfMediaItems` & `elapsedRealtime`）<br>• `BiliHttpDataSourceFactory.kt`（`backupUrls` 键修复）<br>• `BiliWaveApplication.kt` / `MediaCacheManager.kt`（冷启去重与线程修正）<br>• `PlaybackQueue.kt` / `Models.kt` / `CollectionProgressStore.kt` / `BiliWavePlaybackService.kt`（`onPlaybackResumption`） | **自动化**：`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿；**新增 JVM 单测**：① 并发加歌单不丢曲；② 删在播 20P 合集仅 1 次 `clearQueue` 且 0 次调已删 ID；③ 旧自愈失败不污染新曲；④ `cacheKey != trackId` 403 走 `backupUrls`；⑤ `-101` 后改设置不复活 `hasCookie`；⑥ 随机调序保留 `originalItems`；⑦ 连续 3 首失效熔断；⑧ 倒序合集不误标完成。<br>**行为验收**：StrictMode 0 主线程磁盘读违规；边播边滑 60s `BiliWaveApp` 根重组 = 0。 |
| **Batch V2**<br>3.0 设计系统令牌、对比度与基础原语统一 | **前置：V1**<br>覆盖：`V-01,V-03~V-05,V-07~V-10`、`F-06`（部分） | • `ui/theme/Color.kt`、`Theme.kt`、`Type.kt`、`values*/themes.xml`<br>• `ui/theme/Motion.kt`（新建基础骨架）<br>• `ui/components/BiliWavePrimitives.kt`（`BiliWaveFilterChip` 32/44dp 解耦、`BiliWaveButton` 三层家族、统一 `BiliWaveSegmentedControl` 滑块、封面同心圆角与占位统一、Shimmer `drawBehind` 下沉、音律柱 `isPlaying` 门控、3 档 Scrim、`CompactTrackTitle` 修正）<br>• `ui/components/QrCodeImage.kt`（去硬编码 + 异步编码与单 Path 绘制） | **自动化**：新增 `ThemeContrastTest` JVM 单测断言暗/浅/动态三态全部文本/按钮/底栏色对 ≥ 4.5:1（含 `errorFill` 4.83:1、浅色底栏 6.67:1、动态 `textMuted` 对比与亮度序）。<br>**行为验收**：冷启动无蓝/白闪变；暗/浅双模式 360dp 屏验证无 2.77:1 发糊红钮、无蓝粉按钮精分、暂停态音律柱静止。 |
| **Batch V3**<br>全页面 IA、导航壳层与四大核心页面重构 | **前置：V1, V2**<br>覆盖：`U-01~U-06`、`V-03,V-04,V-07,V-08` | • `ui/BiliWaveApp.kt`（紧凑底栏、多选自动收起底栏与 MiniPlayer、分层返回栈、单击 Tab 回顶/退二级、`TabFadeThrough`（替换 `HorizontalPager` 或配合 `beyondViewportPageCount = 0` + `scrollToPage` 瞬切）、Edge-to-Edge 启动态与骨架屏）<br>• `ui/screens/LibraryScreen.kt`（筛选/排序两层解耦、长按进多选、合集详情化、`ImportMusicBottomSheet` 剪贴板识别与滚动修复、续播置前、洗歌名预览）<br>• `ui/screens/DiscoverScreen.kt`（顶栏合并导航、单行频道条、纯净封面卡、全端双区搜索页、收藏夹 1 步扫码）<br>• `ui/screens/PlaylistsScreen.kt` & `AddToPlaylistDialog.kt`（歌单网格总览 + 独立二级详情页 + 从曲库多选加歌 + 拖拽排序 + 贴底多选 `AddToPlaylistSheet`）<br>• `ui/screens/SettingsScreen.kt`（4 大分组重排、去术语化、1 步登录与退登确认、电池白名单实时检测、关于去按钮墙）<br>• `ShareUrlExtractor.kt` / `MainActivity.kt`（链接扩展与 `ON_RESUME` 扫码快轮询） | **自动化**：`:app:testDebugUnitTest :app:lintDebug` 全绿；新增返回栈优先级、剪贴板链接探测、`ShareUrlExtractor` 扩展、歌单排序持久化与多选加歌单测。<br>**行为验收**：360dp 窄屏 + 系统字体 1.3x 缩放全页零裁切、全触控热区 ≥ 44dp；多选态底部仅单层 `BatchBar`；实测导入链接 2 步完成、新建歌单 4 步加歌、展开合集/歌单按返回逐级退回不误退 App。 |
| **Batch V4**<br>播放器连续舞台、动态氛围、无界歌词与队列拖拽 | **前置：V1, V2, V3**<br>覆盖：`V-02,V-06`、`P-01,P-02,P-04` | • 新增 `ui/theme/ArtworkAmbientExtractor.kt`（24×24 降采样 + HSL 安全钳位 + LRU-32）<br>• `ui/components/PlayerComponents.kt` & `BiliWaveApp.kt`（`PlayerOverlayHost` 单 `AnchoredDraggable` 连续展开 + 共享封面形变 + 底层视差 + 封面播停弹簧缩放 + 无界渐隐居中歌词 + `graphicsLayer` 景深 + 手滚中线瞄准尺 + `LyricLoadState` + 100ms 活跃期同步 + `BiliWaveSeekBar` 缓冲/三档精细 Scrubbing/`H:MM:SS` + 播放队列直拖排序/`animateItem`/定位当前/两档高度/独立 Undo）<br>• `AndroidManifest.xml`（`enableOnBackInvokedCallback="true"` + `PredictiveBackHandler`） | **自动化**：新增 `ArtworkAmbientExtractorTest`（极端纯白/纯黑/高饱和封面 HSL 钳位对比度 ≥ 7:1）、`formatMs` `≥ 60m` 格式化、三档 Scrubbing 倍率映射与队列拖拽索引单测。<br>**行为验收**：手指上拉 MiniPlayer 任意停顿 10%–90% 均实时跟手并按惯性速度吸合；暗/浅双模式 + 红/蓝/绿/黑白 4 类封面实机截图验收；40 分钟以上长视频可借助 `0.25x` 精准微调至 ±1s；歌词顶边继续下拉无缝带动全屏关闭。 |
| **Batch V5**<br>手势仲裁、5 级触觉反馈与无障碍减少动画 | **前置：V2, V4**<br>覆盖：`P-03,P-04` | • `ui/theme/Motion.kt`（补全 9 类完整弹簧 Token + `LocalReducedMotion` 监听 `ANIMATOR_DURATION_SCALE`）<br>• `ui/theme/Haptics.kt`（新建 5 级 `BiliWaveHaptics` 分层 API 降级与系统开关遵守）<br>• `ui/components/BiliWaveSwipeActionRow.kt`（28dp 边缘返回排除带、`LocalSwipeRowCoordinator` 真多行互斥、`Animatable` 承接手速回弹、弹簧图标揭示）<br>• `ui/screens/DiscoverScreen.kt`（移除 `1.8x touchSlop` 改定向轴锁）<br>• `ui/components/ToastBanner.kt`（轻甩关闭 + 弹簧出入）<br>• `MainActivity.kt`（注入 `LocalReducedMotion` `ContentObserver`） | **自动化**：`MotionTokens` 减少动画分支单测、`SwipeRow` 28dp 边缘坐标排除单测、`Haptics` API 降级映射单测；`:app:testDebugUnitTest :app:lintDebug` 全绿。<br>**行为验收**：全面屏左右边缘 28dp 侧滑 100% 触发系统返回零红底闪现；双指连滑严格单行互斥；开启系统「移除动画」后全端零持续动画/大位移；播放主控区与越阈值手感清晰克制无沉重 `LongPress` 嗡鸣。 |
| **Batch V6**<br>图片管道、TTFA 预解析、R8 裁剪与 Baseline Profile 全量实测 | **前置：V1–V5**<br>覆盖：`F-02,F-04,F-05,F-06` | • `playback/BiliImageHeaders.kt` & `BiliWaveApplication.kt` & `BiliWavePlaybackService.kt`（B 站 `@w_h_1c.webp` 分档降采样、OkHttp 12 并发、RGB565、`placeholderMemoryCacheKey`、锁屏封面复用 Coil 缓存）<br>• `playback/BiliWavePlaybackService.kt`、`BiliHttpDataSourceFactory.kt`、`PlaybackController.kt`、`gradle/libs.versions.toml`（音频 `DefaultLoadControl`、`media3-datasource-okhttp` 懒创建、`CompletableDeferred` 连接、下一首静默预解析、增量单 Key 缓存统计）<br>• `android/app/compose_stability.conf`、`build.gradle.kts`、`proguard-rules.pro`（稳定性配置 + R8 规则收窄）<br>• `android/settings.gradle.kts` + `:baselineprofile` 模块（按 D-06 拍板结果执行） | **自动化**：`.\scripts\check_versions.ps1`、`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug`、`.\gradlew.bat :app:assembleRelease -PbiliwaveAllowUnsignedRelease=true -PbiliwaveComposeReports=true` 全绿；验证 Compose Skippable ≥ 92% 且列表行 100% Skippable。<br>**真机/模拟器验收**：先基于当前 `v2.7.0`（commit `51ec3d8`）运行 `.\scripts\bench_android_jank.ps1` 录制 Before 基线，再按 6.4 节全部命令与 `.\scripts\bench_android_jank.ps1 -MaxJankyPct 2.0` + Macrobenchmark 采集 After 对比表（TTID/TTFD、Janky Frames、500ms/5s Perfetto、TTFA、Meminfo、DEX 体积），并全走查 Release 包 DASH 播放、扫码登录、备份导入导出与锁屏切歌。 |

### 8.1 历史易遗漏缺口与盲区自查清单（落地前防雷）

1. **只读基线与版本一致性**：全过程严禁修改 `server.py`、`crates/biliwave-server`、`tests/contract/routes_snapshot.json`；若后续升版本号至 `3.0.0`，必须以根 `Cargo.toml` 为单一版本源并通过 `.\scripts\check_versions.ps1` 校验。
2. **R8 精简回归防雷**：收窄 `proguard-rules.pro` 删除 `androidx.media3.**` / `coil.**` 宽泛保留后，**必须**在 Release 构建（启用 `isMinifyEnabled = true`）实测 DASH 音频解码、OkHttp DataSource、UniFFI JNA 回调、Coil WebP 解码与 `kotlinx.serialization` `library.json` 导出导入，防止仅跑 Debug 漏掉反射/混淆崩溃。
3. **动态取色 × 封面动态取色交互边界**：开启系统壁纸动态取色时，主页面（曲库/发现/歌单/设置）跟随壁纸色盘，全屏播放页仍优先呈现当前歌曲封面的动态氛围渐变（保障封面即舞台的音乐本质，文字严格采用固定高对比前景与 HSL 钳位）。
4. **低端机与后台内存边界**：开启 `ArtworkAmbientExtractor` 与下一首静默预解析后，必须验证 3GB–4GB RAM 设备连续切歌 50 首的 `TOTAL PSS` 与 `Graphics` 稳定无泄漏（LRU-32 上限、预解析仅缓 URL 元数据不盲目提前下载整首音频文件）。
5. **Android 8–15 碎片化兼容**：`PredictiveBackHandler`（API 34+）、歌词远距 `Modifier.blur`（API 31+ `RenderEffect`）、`HapticFeedbackConstants` 新常量（API 27/30/34）与 `WindowInsets.isImeVisible` 必须在低版本（API 26–30）具备平滑无异常降级。
6. **凭据与隐私脱敏红线**：新增日志埋点（如 `BiliWavePerf`）与真机验收报告严禁打印 `SESSDATA`、`bili_jct`、`DedeUserID`、完整鉴权 Header 或真实用户 Cookie。
