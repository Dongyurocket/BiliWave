# BiliWave 双端发现页重构与交互体验全面优化方案

- **状态**：方案已确认（`DEC-1` ~ `DEC-6` 全部按推荐方案执行），**Batch I1–I6 已全部实现、独立验收通过并随 `v2.3.0` 发布**
- **规划日期**：`2026-12-22`
- **适用范围**：以 **Android 原生端（`android/` + `crates/biliwave-ffi`）** 为核心重点，同步覆盖 **Windows 桌面端（`web/` + `crates/biliwave-server`）** 与 **共享核心（`crates/biliwave-core`）** 的同源交互优化。
- **架构与红线约束**：
  - 严格遵守 [ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)（共享 Rust 核心、平台无关、`rustls-tls`）、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)（`server.py` 只读基线不变、38 路由契约冻结、`library.json` v1 向前兼容）、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md)（凭据脱敏与安全边界）及 [GLOSSARY.md](../../GLOSSARY.md)（「曲库 / 歌单 / 播放队列」三层口径）。
  - 凡改动 `crates/biliwave-ffi`，同一批次内必须同步重编 `android/app/src/main/jniLibs/` 下 `arm64-v8a` 与 `x86_64` 的 `libbiliwave_ffi.so` 及 UniFFI Kotlin 绑定。

---

## 0. 执行摘要与核心痛点全景对照

经逐行核查 Android 端（`BiliWaveApp.kt`、`BiliWaveViewModel.kt`、`DiscoverScreen.kt`、`LibraryScreen.kt`、`PlaylistsScreen.kt`、`PlayerComponents.kt`、`PlaybackController.kt`、`BiliHttpDataSourceFactory.kt`）、桌面端（`web/index.html`、`web/app.js`）以及 Rust 共享层（`crates/biliwave-core/src/bilibili/client.rs`、`crates/biliwave-ffi/src/lib.rs`、`crates/biliwave-server/src/handlers/`），本次梳理出 4 大板块的核心缺陷与优化方向：

| 板块 | 当前现状（源码实测证据） | 根因定位 | 优化目标（方案设计） |
| :--- | :--- | :--- | :--- |
| **一、发现页试听与入库耦合** | Android `DiscoverScreen.kt:488,533` 点击卡片或播放均调 `importDiscoverItem(..., autoPlay=true)` 强制写入 `library.json`；桌面端 `web/app.js:1808,1911` 存在**完全相同问题**；且发现页不能直接收藏、不能加入歌单、无「已在曲库」提示 | 底层 `resolve_audio_stream` 与 `get_lyrics` 强依赖 `LibraryStore` 中的正式 `trackId`，迫使前端“先入库再播放” | 引入**临时试听曲目（Ephemeral Preview）**机制：**点击/播放 = 纯试听不污染曲库**；显式点 `+` 才入库（支持原地无缝升级不中断播放）；发现页与播放页完整补齐「收藏」「加入歌单」「下一首试听」 |
| **二、Android 发现页功能薄弱** | 推荐页硬编码 `category="recommend"`（`BiliWaveViewModel.kt:956`），无 5 档分类、无优先 UP 聚合与增删、搜索写死 `totalrank` 无排序与历史、收藏夹只能逐条点 `+` 不能批量搬歌、卡片不显示播放量与在库状态、底部必须手动点「加载更多」 | **`biliwave-core` 早已完整实现 5 档推荐、UP 聚合与 5 种搜索排序**，但 `biliwave-ffi` 与 Kotlin 网关仅暴露了极简子集；甚至 `split_chapters_json` 已在 FFI 实现却未接入 UI | 全面拉齐桌面端能力并做移动化增强：5 档分类、精选 UP 管理与最热/最新排序、搜索 4 档排序与历史、收藏夹批量导入/建同名歌单、多 P 展开、触底自动分页、章节一键拆分 |
| **三、Android 手势与高频操作偏弱** | `BiliWaveApp.kt:178` 用 `when` 硬切 Tab（不能滑动且丢失滚动位置）；全端零长按、零震动、零滑动操作；缺少曲库排序、多选整理、单曲改名、掐头去尾编辑；全屏歌词自动抢滚且缺「回到当前句」 | 首版聚焦播放稳定与基础闭环，未引入 `HorizontalPager`、`SwipeToDismissBox`、`combinedClickable` 及底部操作抽屉 | 构建一套**无手势冲突**的移动端交互体系：主 Tab 左右滑切换 + 双击底栏回顶、统一长按底部抽屉 + 震动、列表左右滑快捷插队/移出（配可撤销 Toast）、MiniPlayer 滑切与上滑展开、多选整理、曲库排序与单曲编辑/裁剪 |
| **四、桌面端交互逻辑优化** | 除同源的发现页自动入库外，还发现：侧栏歌单**无法重命名**也无右键菜单、无曲目多选与拖拽、搜索结果写死第 1 页无分页、曲库无排序与定位当前播放、另存歌单发 N 次串行 PATCH、缺倍速/定时关闭与部分快捷键 | 桌面端自 v1 延续至今，部分新增后端能力（重命名、批量写入）与现代桌面播放器操作习惯尚未补齐 | 同步解耦发现试听 + 卡片右键与分页；补齐歌单重命名/右键、曲目多选与拖拽入歌单/调序、曲库排序与定位、快捷键盘体系（含 `?` 速查）以及倍速/定时关闭 |

---

## 1. 问题一：发现页「试听与入库解耦」+ 收藏 / 加入歌单完整闭环（双端）

### 1.1 现状根因分析

1. **Android 端**（`DiscoverScreen.kt:368-372,488,530-535`、`BiliWaveViewModel.kt:502-538`）：
   - `DiscoverItemCard` 的整卡点击和右侧 `▶` 按钮都绑定了 `onImportAndPlay(item)`，进入 `importDiscoverItem(item, autoPlay = true)` 后**先调 `gateway.importTracks(...)` 持久化写入 `library.json`**，再把整个曲库替换成播放队列来播放。
   - 用户只是在推荐/搜索/收藏夹里点开听 5 秒看看好不好听，曲库立刻多出一堆不想留的杂歌，且原播放队列被打断替换成全部曲库。
   - 卡片上仅提供 `+` 和 `▶`，没有「已在曲库」反馈，也无法直接「加入歌单」「收藏（我喜欢）」「下一首试听」。
2. **Windows 桌面端**（`web/app.js:1788-1813,1911-1932`）：
   - 同样的问题：`renderCardsIntoRecommendGrid` 点击卡片调用 `importRecommendItem(item, true)` → `POST /api/tracks/import`，强行把试听曲目写进曲库。
3. **底层技术卡点**：
   - Android `BiliWaveFfiCore::resolve_audio_stream_fresh_json(track_id, force_refresh)`（`crates/biliwave-ffi/src/lib.rs:457`）和 `get_lyrics_json(track_id)`（`L606`）都强依赖 `store.get_track(&track_id)`。
   - Desktop `biliwave-server` 的 `GET /api/stream/{id}`（`media.rs:634`）和 `GET /api/tracks/{id}/lyrics`（`lyrics.rs:27`）同样只从 `LibraryStore` 查 `id`。

### 1.2 架构设计：临时试听曲目（Preview Track）与原地无缝升级

```mermaid
flowchart LR
    subgraph DISC["发现页（推荐 / 搜索 / 收藏夹）"]
        ITEM["发现曲目 DiscoverItem"]
    end

    subgraph ACT["用户动作与明确语义"]
        A1["点击卡片 / 点击 ▶"]
        A2["点击 + （加入曲库）"]
        A3["点击 ♡ （收藏 / 我喜欢）"]
        A4["点击 加入歌单…"]
        A5["下一首试听 / 加入队列"]
    end

    subgraph STATE["状态流转（零意外污染）"]
        PREV["临时试听 TrackItem<br/>id = preview_&lt;bvid&gt;_&lt;cid&gt;<br/>不写 library.json · 不写缓存"]
        LIB["正式曲库 TrackItem<br/>持久化至 library.json"]
        PL["持久化歌单 Playlist<br/>引用正式 trackId"]
        QUEUE["当前播放队列 PlayQueue<br/>可混排正式曲目与临时试听曲目"]
    end

    ITEM --> A1
    A1 -->|"若已在曲库：直接复用正式实体"| QUEUE
    A1 -->|"若未入库：构建临时试听条目"| PREV -->|"以当前发现列表建临时试听队列"| QUEUE

    ITEM --> A2 -->|"显式写入 library.json"| LIB
    LIB -.->|"若当前队列中正在播同一 bvid/cid：<br/>原地无缝升级（Promote），不中断播放"| QUEUE

    ITEM --> A3 -->|"未入库则先入库再设 favorite=true<br/>（Toast 明确告知）"| LIB
    ITEM --> A4 -->|"未入库则原子入库 + 加入目标歌单"| LIB --> PL
    ITEM --> A5 -->|"不入库，直接插队/追加试听"| PREV --> QUEUE
```

### 1.3 发现页与播放页交互契约（精确行为表）

| 场景 / 按钮 | 曲目尚未在曲库时 | 曲目已在曲库中时（按 `bvid + cid` 或 `bvid` 匹配） | 视觉与提示反馈 |
| :--- | :--- | :--- | :--- |
| **点击发现曲目卡片 / 点击 `▶`** | **纯试听**：构建当前发现列表的临时试听队列（`QueueSourceType.DISCOVER_PREVIEW`，来源显示「来自发现 · Hi-Res / 搜索：xxx / 收藏夹：xxx」），立即播放，**不写入曲库** | 复用正式曲库实体在发现列表中播放（保留收藏态、本地缓存与裁剪点），不重复创建 | 卡片高亮「试听中 / 播放中」音柱；全屏页与 MiniPlayer 正常展示封面、进度与双语歌词 |
| **点击右侧 `+` 按钮** | 仅加入曲库（写入 `library.json`，不抢播）；若该曲正在试听队列中，自动**原地无缝升级**为正式曲目 | 按钮显示为已入库 `✓`（青/绿色）；点击可提示「已在曲库中」或直接打开「加入歌单」 | 按钮从 `+` 变为 `✓`，轻量 Toast「已加入曲库」 |
| **点击 `♡` 收藏（发现菜单 / 全屏播放页）** | **自动入库并标记 `favorite = true`**（符合听歌直觉：点喜欢即收藏进「我喜欢」与曲库），若正在试听同步原地升级 | 直接切换 `favorite` 布尔状态 | 红心点亮；Toast「已收藏并加入曲库」/「已取消收藏」 |
| **点击「加入歌单…」** | 打开复用歌单选择器（选已有歌单或现场新建），确认后原子执行**入库 + 加入该歌单**，若正在试听同步原地升级 | 直接加入所选歌单（已在该歌单内则给出明确提示） | Toast「已加入歌单「xxx」」 |
| **点击「下一首试听 / 加入播放队列」** | 以临时试听条目插入当前队列 `currentIndex + 1` 或队尾，**不污染曲库** | 以正式曲库条目插入队列 | Toast「已设为下一首试听」/「已加入播放队列」 |
| **在全屏播放页试听未入库曲目时** | 顶部/副操作区显眼展示 **`+ 加入曲库`** 胶囊按钮（以及 `♡` 收藏、`加入歌单` 入口）；一键入库后按钮平滑切换为「已入库」状态，音频零卡顿 | 显示常规「加入歌单」「收藏」「编辑/裁剪」等操作 | 解决“试听到好歌时随时一键留存”的黄金路径 |
| **在播放队列中点击「另存为歌单」** | 若队列内包含未入库试听曲目，弹窗文案明确说明「队列含 N 首试听曲目，保存时将自动导入曲库」，确认后批量导入再创建歌单 | 直接按当前队列 `trackIds` 创建歌单 | 绝不丢曲，也不出现悬空 `preview_*` 引用 |

### 1.4 临时试听曲目的边界护栏（防漏查缺）

1. **禁止写库副作用**：`PlaybackController` 在切歌或播放时，对 `track.isPreview == true`（`id.startsWith("preview_")`）**跳过** `gateway.patchTrack(..., incrementPlayCount = true)`，避免写库报错。
2. **冷启动恢复过滤**：`persistLastPlaybackState` 仅持久化正式曲库 ID（若整个队列均为临时试听，跳过覆盖上次曲库队列快照），避免重启后恢复出失效条目。
3. **离线缓存隔离**：临时试听曲目在 Android `BiliHttpDataSourceFactory` 中走**纯在线流不写入 `SimpleCache` 持久化配额**（Desktop 端 `/api/stream/preview` 同样跳过 `spawn_background_cache`），避免用户试听数十首歌后挤占/淘汰曲库里珍贵的离线缓存。
4. **原地无缝升级（Seamless Promote）**：当用户正在试听 `preview_BV1xx_123` 时点了「加入曲库 / 收藏 / 加入歌单」，得到真实 `track_id` 后，`PlaybackController.promotePreviewTrack(previewId, realTrack)` 在队列对象与 `knownTracksById` 中**原地替换元数据并绑定映射**，无需重新 `setMediaItems` 导致音频重缓冲卡顿；同时在切歌/下一轮播放时自然使用正式 `track_id`。
5. **在库匹配键规范**：构建 `libraryTrackIndexByBvidCid` 与 `libraryTrackByBvid`（由 `state.tracks` 通过 `remember` / 派生状态实时维护），确保单 P 视频（`cid == 0` 的搜索卡片）也能准确识别是否已在曲库，多 P 视频按 `(bvid, cid)` 精确区分各分 P。

### 1.5 技术落点（严守 ADR-002 38 路由冻结）

- **Android Rust FFI（`crates/biliwave-ffi/src/lib.rs`）**：
  - 新增 `resolve_preview_audio_stream_json(bvid: String, cid: i64, force_refresh: bool) -> Result<String, FfiError>`：直接调用 `self.bili.ensure_cid` + `resolve_audio_url_fresh`，返回标准 `ResolvedStream` JSON（`trackId = "preview_<bvid>_<cid>"`），**不读不写 `LibraryStore`**。
  - 新增 `get_preview_lyrics_json(bvid: String, cid: i64, title: String, artist: String) -> Result<String, FfiError>`：构造内存临时 `Track` 调用 `self.lyrics.resolve_lyrics`（仅查 B 站字幕/网易云/LRCLIB，不落盘永久自定义词），让试听曲目也能享受同步双语歌词。
  - `BiliWaveStreamUri` 扩展 `biliwave://preview/{bvid}/{cid}`，由 `BiliHttpDataSourceFactory` 的 `RoutingDataSource` 识别后直连 `ResolvingDataSource`（绕过 `CacheDataSink` 写入），完美支持 ExoPlayer 原生 Timeline 后台/锁屏连续试听！
- **Windows 桌面端服务端（`crates/biliwave-server`）— 零新增路由方案（推荐 `DEC-2`）**：
  - 严格遵守 ADR-002（38 条路由表与 `routes_snapshot.json` 零变动、`server.py` 只读基线不变）：
  - 在既有 `GET /api/stream/{id}`（`media.rs:627`）中识别保留 ID `id == "preview"`（通过 query `?bvid=BV...&cid=...&qn=...&hires=...` 传参）：直接调用 `state.bili.ensure_cid` + `resolve_audio_url` + 现有 403/backup_urls 重试与 `proxy_stream_response` 透传 Range 流，且不触发后台落盘缓存。
  - 在既有 `GET /api/tracks/{id}/lyrics`（`lyrics.rs:27`）中识别 `id == "preview"`（通过 query `?bvid=...&cid=...&title=...&artist=...`）：返回临时双语歌词 JSON，不写库。
  - 既有 `GET /api/tracks/{id}/qualities` 也可同理支持 `id == "preview"`，实现试听期音质切换。

---

## 2. 问题二：Android 发现页功能全面拉齐桌面端并移动化增强

### 2.1 双端发现页能力逐项差距审计（基于实测源码）

`crates/biliwave-core/src/bilibili/client.rs` 已经完整实现了桌面端的全部发现算法（`L1541 fetch_recommend` 与 `L1774 search_music`），Android 端落后的本质是 **FFI 桥接层把参数写死了，且 UI 未暴露入口**：

| 功能模块 | 桌面端现状 | `biliwave-core` 核心支持度 | Android 当前现状 | 本次方案补齐设计 |
| :--- | :--- | :--- | :--- | :--- |
| **推荐 5 档频道** | `精选 UP (ups)` / `为你推荐 (for_you)` / `Hi-Res (hires)` / `翻唱 (vocal)` / `歌单 (mix)` | **100% 已实现**（`client.rs:1550-1670`） | `BiliWaveViewModel.kt:956` 硬编码 `"recommend"`（仅落入 `for_you`） | 发现→推荐子页顶部增加 5 档可横向滑动 `FilterChip`：`精选 UP`（默认）、`为你推荐`、`Hi-Res`、`翻唱`、`歌单` |
| **精选 UP 聚合与管理** | 显示所有优先 UP 胶囊 + 「最热 / 最新」排序 + `+ 添加 UP` + 删除 UP | **100% 已实现**（`Settings.priority_ups` + `wbi_space_videos`） | 完全缺失（模型有字段，无 FFI 无 UI） | 选「精选 UP」时展开二级紧凑条：UP 胶囊（`全部聚合` + 各 UP）+ `最热/最新` 切换 + `+ 管理 UP` 抽屉（粘贴空间链接或 UID 添加、滑动/点击删除） |
| **B 站搜索多维排序** | 4 档排序：`综合排序 (totalrank)` / `最多播放 (click)` / `最多弹幕 (dm)` / `最多收藏 (stow)` | **100% 已实现**（`client.rs:1787`） | `biliwave-ffi:876` 写死 `"totalrank"`，无排序切换 | 搜索子页结果上方展示 4 档排序芯片，切换立即重新按新维度拉取 |
| **搜索辅助体验** | 输入框可自动识别 BV 号/链接直达解析 | `extract_bvid_and_page` 已实现 | 无搜索历史、无清空键、贴 BV 号只能去曲库点「导入」 | ① 搜索框增加一键清空 `×`；② 持久化最近 10 条本地搜索历史胶囊（支持单删/一键清空）；③ 输入 BV 号/链接时显示快捷提示卡「检测到 B 站视频链接 → 立即解析选集」 |
| **B 站收藏夹批量搬歌** | 支持全选/勾选导入并「自动建同名歌单」 | `fetch_fav_items` + `import_tracks(new_playlist_name)` 已实现 | 只能逐首点 `+`，无批量导入、无整夹试听 | 收藏夹切换栏下方增设动作条：**「试听全部」**（纯试听当前收藏夹）+ **「批量导入」**（进入勾选态，全选本页/多选 + 可选「自动建同名歌单」，已入库条目自动标灰防重） |
| **卡片信息密度与操作** | 封面、时长、播放量、`精选 UP` 标、入库与播放 | `BiliVideoItem` 已返回 `views`、`is_priority`、`duration` | 未显示 `playCount` 播放量，无在库状态，无更多菜单 | 显示格式化播放量（如 `12.8万播放`）、`精选 UP` 徽标、时长、**在库状态图标（`+` / `✓`）** + 右侧 `⋮`（及长按）统一操作抽屉 |
| **分页与连续试听** | 顶部「换一批」 | 完整支持 `page` 参数 | 底部必须手动点「加载更多」按钮，无「试听全部」 | ① 滚至距底部 ≤3 条时**自动触发分页加载**（仅失败时展示重试按钮）；② 推荐/收藏夹顶部提供「试听全部」「换一批」 |
| **多 P 展开 & 长歌单拆章节** | 解析多 P 选集；>6 分钟长视频右键按简介/章节拆单曲建歌单 | **`split_chapters_json` 已在 `biliwave-ffi:294` 写完！** | FFI 有函数，Kotlin 网关与 UI **完全未接出** | ① 发现页单曲抽屉提供「解析分 P / 选集导入」（解决多 P 合集视频只能导入 P1 的痛点）；② 曲库/歌单中 >6 分钟 B 站视频操作抽屉直接接通「按章节拆成多首歌」 |

### 2.2 Android 发现页信息架构（重构后）

```mermaid
flowchart TB
    DISC["发现页 DiscoverScreen"]
    DISC --> SUB["顶部 3 子标签：推荐 | 收藏夹 | 搜索"]

    SUB --> T1["子标签 1：推荐"]
    T1 --> C1["频道芯片栏：精选 UP | 为你推荐 | Hi-Res | 翻唱 | 歌单"]
    C1 -->|"选中「精选 UP」时展开"| UPBAR["UP 聚合条：全部(N) / VV音乐局 / JLRS... | 最热⇄最新 | + 管理 UP"]
    T1 --> BAR1["列表操作条：▶ 试听全部 · 换一批"]
    T1 --> LIST1["LazyColumn 曲目卡片（触底自动分页）"]

    SUB --> T2["子标签 2：收藏夹"]
    T2 --> FCHIPS["收藏夹横向芯片栏"]
    T2 --> BAR2["动作条：▶ 试听全部 · 批量导入（可建同名歌单）"]
    T2 --> LIST2["LazyColumn 收藏夹曲目（触底自动分页 + 勾选态）"]

    SUB --> T3["子标签 3：搜索"]
    T3 --> SBOX["搜索输入框（带清空 × + 剪贴板 BV 链接识别条）"]
    T3 --> SHIST["未搜索时：最近搜索历史胶囊（单删 / 清空）"]
    T3 --> SSORT["已搜索时：综合 | 最多播放 | 最多弹幕 | 最多收藏"]
    T3 --> LIST3["LazyColumn 搜索结果（触底自动分页）"]

    LIST1 & LIST2 & LIST3 -->|"单击卡片 / ▶"| PREVPLAY["纯试听播放（不入库）"]
    LIST1 & LIST2 & LIST3 -->|"点击 + / ✓"| ADDLIB["显式入库（原地升级）"]
    LIST1 & LIST2 & LIST3 -->|"长按 / 点击 ⋮"| SHEET["统一底部操作抽屉：<br/>下一首试听 / 加入队列 / 收藏 / 加入歌单 / 解析分P / 打开原视频"]
```

### 2.3 FFI 接口增量扩展清单（保持旧签名 100% 兼容）

为避免破坏既有调用与单测，在 `crates/biliwave-ffi/src/lib.rs` 中保留旧方法并增量暴露：
1. `get_discover_feed_v2_json(mode: String, page: i64, up_mid: String, order: String) -> Result<String, FfiError>`（透传 `mode`、`up_mid`、`order` 给 `bili.fetch_recommend`）。
2. `search_bilibili_v2_json(keyword: String, page: i64, order: String) -> Result<String, FfiError>`（透传 `order` 给 `bili.search_music`）。
3. `add_priority_up_json(input: String) -> Result<String, FfiError>` 与 `delete_priority_up_json(mid: i64) -> Result<String, FfiError>`（与 `biliwave-server/src/handlers/library.rs:78-170` 共享/对齐逻辑，建议把解析 UP mid 与拉取 UP 昵称抽到 `biliwave-core` 中供双端复用）。
4. `resolve_preview_audio_stream_json(bvid: String, cid: i64, force_refresh: bool) -> Result<String, FfiError>`。
5. `get_preview_lyrics_json(bvid: String, cid: i64, title: String, artist: String) -> Result<String, FfiError>`。
6. Kotlin `BiliWaveCoreGateway` 接通已存在的 `split_chapters_json(track_id: String)`。

---

## 3. 问题三：Android 全场景模拟操作与手势 / 微交互深度优化

通过模拟手机单手日常使用场景（通勤切歌、睡前刷发现、整理上百首歌库、管理歌单与队列），规划覆盖 **导航、列表、播放器、批量整理** 四层的手势与微交互升级。

### 3.1 核心手势与微交互全景

#### 1. 主 Tab 流畅滑动切换 + 状态保持 + 双击回顶
- **HorizontalPager 替换 `when` 硬切**（`BiliWaveApp.kt:178`）：
  - 使用 Compose Foundation `HorizontalPager(state = pagerState, beyondViewportPageCount = 1)` 承载 `曲库(0) ↔ 发现(1) ↔ 歌单(2) ↔ 设置(3)`。
  - 底栏 `NavigationBar` 点击与 `pagerState.settledPage` 双向同步（带平滑动画 `animateScrollToPage`），彻底保留各页 `LazyListState` 滚动位置与输入状态。
  - **双击当前已选中的底部 Tab 图标**：触发对应页面的 `LazyColumn.animateScrollToItem(0)` 平滑回到顶部（手机刷了几十首歌后一键回顶，极高频细节）。
  - **动态禁用 Pager 滑动的保护场景**：当处于「多选批量模式」或正在「列表项侧滑操作」时，临时置 `userScrollEnabled = false`，防止误翻页。

#### 2. 列表项滑动操作（Swipe Actions）+ 防误删撤销体系
采用 Material 3 `SwipeToDismissBox`（Compose BOM `2025.02.00` 原生稳定支持），按各页面破坏性程度差异化设计左右滑动作：

| 页面 / 列表 | 右滑（Start → End） | 左滑（End → Start） | 防误删与反馈策略 |
| :--- | :--- | :--- | :--- |
| **播放队列抽屉**（`PlaybackQueueBottomSheet`） | 不启用（防与队列点击混淆） | **从队列移出**（立即移出） | 独立 `ModalBottomSheet` 零 Pager 冲突；立即移出并弹出带 **「撤销」按钮**的轻量 Toast，4 秒内可一键恢复原位 |
| **歌单内曲目**（`PlaylistsScreen`） | **下一首播放**（青色插队底色，松手自动回弹） | **移出本歌单**（橙红色底色） | 移出歌单不删曲库，低破坏性；直接移出 + 带「撤销」按钮的 Toast，一滑即走极度顺手 |
| **曲库列表**（`LibraryScreen`） | **下一首播放**（青色插队底色，松手回弹） | **从曲库删除**（警示红底色） | **破坏性操作强保护**：默认触发确认弹窗（或方案 B：5 秒撤销条延迟物理删盘，见 `DEC-4`），触发震动反馈 |
| **发现页列表**（`DiscoverScreen`） | **下一首试听**（青色底色，松手回弹，不入库） | **加入曲库**（未入库时；已入库时为 **加入歌单**，松手回弹） | 零破坏性，双向松手即回弹并给震动 + Toast |

> **关键工程防坑：HorizontalPager 与 SwipeToDismissBox / LazyRow 手势冲突解决矩阵**
> 1. **发现页子 Tab 严禁嵌套第二层 HorizontalPager**：子 Tab（推荐 / 收藏夹 / 搜索）仅通过顶部 `TabRow` 点击切换，把页面级左右滑动唯一留给一级主 Tab，避免“滑不动或滑错层”。
> 2. **Swipe 阈值与阻尼校准**：列表项侧滑设置明确触发阈值（`positionalThreshold = { it * 0.38f }`），且在 `Library`（第 0 页，无法继续右滑翻页）右滑天然无冲突、`Settings`（第 3 页）无列表侧滑。
> 3. **主 Tab 切换与行侧滑协调（关键决策 `DEC-3`）**：
>    - **方案 G1（推荐：分区解耦）**：一级主 Tab 滑动切换开启（任意空白/标题区/常规横滑顺畅切页）；在曲库/发现/歌单列表行上，**优先保留「左滑触发行动作 / 右滑仅在非翻页方向或改为长按抽屉」**，并在行侧滑 `currentValue != Settled` 时冻结 Pager；同时给用户提供设置项可开关「滑动切换底部标签」或「列表手势」。
>    - **方案 G2（纯 Pager + 队列/歌单左滑）**：主 Tab 全面开启自由左右滑，仅在独立的「播放队列抽屉」（无 Pager 冲突）和「展开后的歌单内曲目」开启左滑移出，曲库/发现单曲主要通过「长按底部抽屉 + 快捷按钮」操作，彻底实现 0% 手势竞争。

#### 3. 长按操作（Long Press + 触觉震动）与统一底部操作抽屉（`ModalBottomSheet`）
升级 `GlassCard`（`Theme.kt:201`）支持可选 `onLongClick`（内部采用 `Modifier.combinedClickable` + `HapticFeedbackType.LongPress`）：
- **以底部操作抽屉替代狭窄的 `DropdownMenu`**：
  - 当前 `LibraryScreen.kt:433` 与 `PlaylistsScreen.kt:245,445` 使用屏幕右侧角落的 `DropdownMenu`，单手拇指够不到且展示项受限。
  - 长按任意曲目卡片（或点击右侧 `⋮`）统一呼出玻璃态底部操作抽屉，顶部展示「封面 + 歌名 + 歌手 + 来源/音质/在库徽标」，下方为大触控热区（≥ 52dp）操作项：
    - **曲库单曲抽屉**：下一首播放 · 加入队列末尾 · 收藏/取消收藏 · 加入歌单… · **编辑歌名 / 歌手**（补齐缺失！） · **设置掐头去尾**（补齐缺失！） · **按章节拆成多首歌**（>6min B 站视频，直接复用已有 FFI `split_chapters_json`！） · 浏览器打开原视频 · **进入多选整理** · 从曲库删除。
    - **发现单曲抽屉**：立即试听 · 下一首试听 · 加入队列末尾 · 加入曲库（或已在曲库） · 收藏（喜欢） · 加入歌单… · **解析分 P / 选集导入** · 复制 BV 号 / 浏览器打开原视频。
    - **歌单头抽屉**：顺序播放 · 随机播放 · 追加到当前队列 · 重命名 · 设置默认播放模式 · 删除歌单。

#### 4. 多选批量管理模式（曲库 & 歌单）
- 入口：长按曲目抽屉内「多选整理」或曲库顶栏「多选」图标。
- 进入多选态后：
  - 顶部替换为批量上下文栏：`已选 N 首` · `全选 / 反选` · `完成`；
  - 点击任意曲目切换勾选态，同时暂停 Pager 滑动与单行侧滑；
  - 底部浮出批量动作条（取代 MiniPlayer 位置）：**加入歌单** · **加入队列** · **收藏** · **删除（或移出歌单）**。

#### 5. MiniPlayer 与全屏播放页手势及细节补完
- **MiniPlayerBar（`PlayerComponents.kt:127`）**：
  - **左右轻扫切歌**：在歌名/封面区域检测水平拖拽，左滑切下一首、右滑切上一首（带轻微跟手偏移与轻触震动），单手拇指无需精准点小按钮；
  - **上滑展开全屏**：向上轻扫 MiniPlayer 直接平滑展开 `FullNowPlayingSheet`，与全屏下滑收起形成对称手势。
- **FullNowPlayingSheet（`PlayerComponents.kt:245`）**：
  - **跟手下拉收起**：顶部栏及封面区支持带实时垂直位移反馈（`offset { IntOffset(0, dragY) }`）的下拉关闭，松手未达阈值平滑回弹；
  - **封面左右滑切歌**：在封面区域左右滑切上一首/下一首；
  - **歌词防抢滚冷却 + 「回到当前句」胶囊**（对齐桌面端 `W-07`）：监听 `listState.isScrollInProgress`，用户手动翻看歌词后暂停自动滚动 4 秒，并在歌词卡片右下角浮出「回到当前句」胶囊按钮，点击立即定位当前高亮句；
  - **试听态与歌单直达**：副操作栏增加「**+ 加入曲库**」（试听未入库时高亮显示）或「**加入歌单**」（已入库时），以及「**掐头去尾**」快捷编辑弹窗（支持「设为当前进度」一键打点起止时间，对齐桌面端 `web/index.html:464-481`）。

#### 6. 曲库排序、队列排序与 Toast 撤销升级
- **曲库排序**：在 `LibraryScreen` 筛选芯片行增加排序芯片（`最近添加` / `最多播放` / `歌名 A-Z` / `时长`），持久化至轻量本地偏好。
- **队列曲目排序**：`PlaybackQueueBottomSheet` 每行增加轻量「置顶为下一首」或「上移 / 下移」（及长按拖拽排序），并同步通过 `syncControllerAroundCurrentItem` 无缝更新 ExoPlayer Timeline，播歌零卡顿。
- **ToastBanner 升级**（`ToastBanner.kt`）：为 `ToastNotice` 增加可选 `actionLabel: String?` 与 `onAction: (() -> Unit)?`，在液态玻璃胶囊右侧渲染高亮「撤销」文字按钮，并适当延长带撤销按钮胶囊的停留时长（如 `4200ms`），支撑低摩擦滑动移除体验。

---

## 4. 桌面版（Windows Tauri / `web/`）交互逻辑审计与优化方案

在逐行排查 `web/index.html` 与 `web/app.js` 后，发现桌面端虽然基础视觉与音频直通已非常成熟，但在**发现试听、列表整理、歌单管理、键盘效率与功能对齐**上仍有 8 项高价值可优化点：

| 编号 | 现状问题（源码证据） | 优化设计方案 | 预期体验收益 |
| :--- | :--- | :--- | :--- |
| **D-01** | **发现/搜索页点击即强制入库 + 无在库态 + 无右键菜单 + 搜索无分页**（`web/app.js:1763-1845,1911-1932`）：点卡片直接 `POST /api/tracks/import` 弄脏曲库；搜索写死 `page=1` 无法翻页；卡片无法右键操作 | ① 点击卡片/播放改为**纯试听模式**（走 `/api/stream/preview?bvid=...&cid=...`，零新增路由，不写库）；② 卡片右上角 `+` 显式入库并实时显示 `✓ 已在曲库`；③ 补齐卡片右键菜单（试听、下一首试听、加入队列、加入曲库、收藏、加入歌单、打开原视频）；④ 推荐页与搜索页底部均补齐「加载更多」分页（并保留顶部「换一批」）；⑤ 试听时 Dock / 沉浸页展示「+ 加入曲库」快捷胶囊 | 彻底消除“试听污染曲库”，桌面端发现与搜索可连续深度探索 |
| **D-02** | **侧栏歌单不能重命名，也无右键菜单**（`web/app.js:1087-1105`）：后端 `PATCH /api/playlists/{id}` 早支持 `name`，但桌面端全界面找不到任何歌单重命名入口，且侧栏只能单击切页 | ① 侧栏歌单支持**右键上下文菜单**（顺序播放 / 随机播放 / 追加到当前队列 / 重命名 / 删除歌单）；② 歌单页顶栏同步补充「重命名」按钮（或双击标题行内重命名） | 补齐歌单基础生命周期闭环 |
| **D-03** | **缺少曲目多选与拖拽整理**（`web/app.js:1364-1439,1480-1535`）：曲目只能单首右键整理；无法拖拽曲目进歌单，也无法调整歌单与播放队列内部顺序 | ① 曲库/歌单支持 `Ctrl+Click`（加选）、`Shift+Click`（连选）及顶部「多选」开关，选定后底端浮出轻量批量工具条（批量加入歌单 / 批量加入队列 / 批量收藏 / 批量移出或删除）；② 支持将曲目行（单首或多选）**直接拖放到侧栏歌单**加入；③ 支持在**自定义歌单**与**播放队列抽屉**内拖拽调整曲目顺序（歌单调序单次 `PATCH { trackIds }` 持久化） | 大曲库与长歌单整理效率提升数倍，贴合原生桌面播放器直觉 |
| **D-04** | **曲库缺少排序、定位当前播放，且「最近加入」Shelf 在歌单页重复展示**（`web/app.js:1052-1075,1312-1356`）：无法按播放次数/歌名/时长排序；歌多时找不到正在播的那一行；自定义歌单顶部也显示「最近加入」并把前 4 首歌重复渲染两遍 | ① 曲库顶栏新增紧凑排序下拉（`默认顺序 / 最近添加 / 最多播放 / 歌名 A-Z / 时长`）；② Dock 歌名/队列区增加「定位当前曲目」能力（点击跳转并平滑滚至高亮行）；③ 「最近加入」16:9 精选卡片墙改为**仅在「全部音乐」展示且支持折叠记忆**，自定义歌单/我喜欢页不再重复占位 | 消除重复冗余视觉，百首以上曲库定位更精准 |
| **D-05** | **搜索框缺清空键与切视图筛选残留**（`web/index.html:40-43`、`web/app.js:1936`）：侧栏 `#quickInput` 无一键 `×` 清空按钮；输入关键词筛选后切去别的歌单，静默过滤容易误以为歌单丢歌 | ① `#quickInput` 右侧在有内容时显示一键 `×` 清空键；② 切换侧栏视图时自动清空本地筛选词（或在顶栏显眼展示「当前已按 `xxx` 筛选 · 清除」胶囊提示） | 消除“切歌单变空”的经典困惑 |
| **D-06** | **「另存队列为歌单」N 次串行 PATCH 性能缺陷**（`web/app.js:4363-4370`）：100 首歌的队列会串行发 100 个 `PATCH` 请求并写 100 次 `library.json`，且无法处理含临时试听曲目的队列 | 改为先批量导入队列中未入库的试听曲目（如有），再单次 `POST /api/playlists` + 单次 `PATCH { trackIds }` 原子写入 | 请求数从 `O(N)` 降至 `O(1)`，秒级完成且兼容试听队列 |
| **D-07** | **快捷键体系补完 + 速查弹窗**（`web/app.js:4569-4605`）：缺少搜索聚焦、队列抽屉、收藏与列表键控，且用户无处查看可用快捷键 | 新增：`Ctrl+F` / `/` 聚焦搜索框、`Q` 开关播放队列抽屉、`L` 收藏/取消收藏当前曲目、列表焦点 `↑/↓` + `F2` 重命名 + `Delete` 删除；新增 `?` 快捷键速查弹窗（并在「关于」或设置底部提供入口） | 键盘党操作闭环，不靠猜 |
| **D-08** | **桌面端补齐倍速播放与定时关闭**（拉齐 Android 端能力）：Android 端 `PlayerComponents.kt:479-550` 已有 `0.75x–2.0x` 倍速与 15/30/60 分钟/播完本首定时关闭，桌面端缺失 | 在 Dock 右侧或沉浸页工具区新增轻量「倍速」与「定时关闭」弹出菜单（复用 `<audio>.playbackRate` 与计时器，保持零重采样原盘直通兼容性） | 双端听歌体验一致，满足练歌/听播客/睡前场景 |

---

## 5. 需要您拍板的关键决策点（`DEC-1` ~ `DEC-6`）

在进入编码前，以下 6 处关键交互与架构取舍请您确认（标 `（推荐）` 为默认建议）：

| 编号 | 决策议题 | 推荐方案 | 备选方案 |
| :--- | :--- | :--- | :--- |
| **`DEC-1`** | **发现页中对「未入库曲目」点击「收藏 `♡`」或「加入歌单」时的语义** | **方案 A（推荐）：显式自动入库 + 完成动作**。点击 `♡` 自动入库并标星（「已加入曲库并收藏」）；点击「加入歌单」自动入库并加入歌单；**仅点击卡片/播放/插队保持纯试听不入库**。保证 `library.json` v1 引用完整性（「我喜欢」和歌单里的歌必然在曲库中可查）。 | 方案 B：先弹出二次确认「该曲尚未在曲库，是否先加入曲库？」再执行。多一步弹窗，略繁琐。 |
| **`DEC-2`** | **桌面端发现页「纯试听不入库」的服务端路由实现方式** | **方案 D1（推荐）：零新增路由**，复用既有 `GET /api/stream/{id}` 与 `GET /api/tracks/{id}/lyrics` 识别保留 ID `preview` + query 传 `bvid/cid/title/artist`。严格保持 ADR-002 的 38 路由表与 `routes_snapshot.json` 零变动。 | 方案 D2：新增 `/api/preview/stream` 等独立路由，需修订 ADR-002 与契约快照。 |
| **`DEC-3`** | **Android 主 Tab 左右滑（`HorizontalPager`）与列表项左右滑（`SwipeToDismissBox`）的防冲突策略** | **方案 G1（推荐）：主 Tab 全开启滑动 + 列表项方向与阈值精调**。一级 4 个 Tab 支持左右滑切换；独立抽屉「播放队列」支持左滑移出；曲库/发现/歌单列表支持右滑「下一首」与左滑「移出/删除/入库」，设置高触发阈值（38%）并在侧滑激活时锁住 Pager 防误翻页（发现页子 Tab 保持点击切换不套双层 Pager）。 | 方案 G2：主 Tab 自由左右滑，但仅在「播放队列抽屉」和「歌单内曲目」启用左滑移出，曲库/发现行操作完全交给长按底部抽屉，做到 0% 手势竞争。 |
| **`DEC-4`** | **Android 曲库左滑「从曲库删除」的防误删方式** | **方案 U1（推荐）：左滑弹出确认弹窗**（曲库删除会级联移出所有歌单并清缓存，属高破坏性操作，保留确认最稳妥）；而**队列左滑移出**和**歌单左滑移出**属低破坏性操作，采用**直接移出 + 4 秒可撤销 Toast**，兼顾安全与爽感。 | 方案 U2：曲库左滑也直接先从 UI 隐藏并弹 5 秒「撤销」Toast，超时后再真正删库清缓存。 |
| **`DEC-5`** | **Android 曲库曲目「长按」的第一响应行为** | **方案 L1（推荐）：长按震动弹出「单手底部操作抽屉」**（覆盖下一首、加歌单、收藏、改名、裁剪、拆章节、删除，且抽屉内含「多选整理」入口），对日常高频单曲操作最快（1 步到位）。 | 方案 L2：长按直接进入「多选勾选模式」，单曲操作仍通过右侧 `⋮` 呼出底部抽屉。 |
| **`DEC-6`** | **桌面端交互优化（`D-01` ~ `D-08`）的推进范围与节奏** | **方案 S1（推荐）：双端同案分批全部推进**（Batch I1–I6，先完成共享核心与 Android I2–I4，再推进桌面端 I5，最后统一全仓验收）。 | 方案 S2：本期仅落地 Android（Batch I1–I4），桌面端 I5 留作下一专题单独立项。 |

---

## 6. 分批次实施路线与行为级验收门禁（Batch I1–I6）

确认决策后，按依赖关系拆分为 6 个独立小批次串行推进，**每批通过行为级验收门禁后再进入下一批**：

### Batch I1：共享核心 + FFI 能力补齐 + 服务端试听通道 + Android `.so` 重编
- **改动范围**：
  - `crates/biliwave-core`：抽取优先 UP 解析/拉取辅助逻辑，确保双端复用；保持无 GUI 依赖与 `rustls-tls`。
  - `crates/biliwave-ffi/src/lib.rs`：新增 `resolve_preview_audio_stream_json`、`get_preview_lyrics_json`、`get_discover_feed_v2_json`、`search_bilibili_v2_json`、`add_priority_up_json`、`delete_priority_up_json`。
  - `crates/biliwave-server/src/handlers/media.rs` & `lyrics.rs`：按 `DEC-2` 在既有路由支持 `id == "preview"` 试听流与试听歌词（不落盘缓存、不写库、38 路由表零变化）。
  - 同步重编 `android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so` 及 UniFFI Kotlin 绑定文件。
- **验收门禁**：
  - `cargo check --workspace` 与 `cargo test --workspace` 全绿（含新增试听流/歌词、推荐 5 档、搜索排序、UP 增删单测）；
  - `pytest -q tests/contract --target=python` 与 `--target=rust` 双跑全绿（验证 38 路由契约零回归）；
  - 校验双 ABI `.so` 与 `biliwave_ffi.kt` 符号签名一致。

### Batch I2：Android 发现页重构（试听解耦 + 桌面能力全拉齐）
- **改动范围**：
  - `Models.kt`、`BiliWaveCoreGateway.kt`、`UniffiCoreGateway.kt`、`LocalDemoCoreGateway.kt`：接入 `isPreview` 标识、试听流/试听歌词、5 档推荐参数、搜索排序、优先 UP 增删、`splitChapters`。
  - `BiliHttpDataSourceFactory.kt`、`PlaybackQueue.kt`、`PlaybackController.kt`：支持 `biliwave://preview/{bvid}/{cid}` 纯在线试听（跳过写缓存与 `playCount` 与冷启动覆盖）、`QueueSourceType.DISCOVER_PREVIEW`、`promotePreviewTrack` 原地无缝升级。
  - `BiliWaveViewModel.kt`、`DiscoverScreen.kt`、`PlayerComponents.kt`：
    - 点击卡片/播放 = 纯试听；显式点 `+` 入库（并实时展示 `✓ 已在曲库`）；
    - 推荐 5 档频道 + 精选 UP 管理抽屉 + 最热/最新切换；
    - 搜索 4 档排序 + 本地搜索历史 + BV 链接快捷解析；
    - 收藏夹「试听全部」+「批量导入 / 自动建同名歌单」；
    - 发现卡片补齐播放量、在库态、底部操作抽屉（含收藏/加入歌单/插队试听/解析分 P/打开原视频）；
    - 列表触底自动分页；全屏播放页试听态展示「+ 加入曲库」。
- **验收门禁**：
  - 新增 JVM 单测覆盖：试听播放不写库、原地升级保留队列与索引、收藏/加歌单自动入库去重、5 档与排序状态流转、队列另存歌单自动导入试听曲目；
  - `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿。

### Batch I3：Android 手势体系与微交互全面升级
- **改动范围**：
  - `BiliWaveApp.kt`：`HorizontalPager` 主 Tab 左右滑切换 + 状态保持 + 双击底栏回顶。
  - `Theme.kt`（`GlassCard`）：支持 `combinedClickable` 长按 + 震动反馈。
  - `ToastBanner.kt`：升级支持可选「撤销」动作按钮。
  - `LibraryScreen.kt`、`DiscoverScreen.kt`、`PlaylistsScreen.kt`、`PlayerComponents.kt`：
    - 统一单手底部操作抽屉替代狭小 `DropdownMenu`；
    - 队列/歌单/曲库/发现列表项左右滑动作（按 `DEC-3` & `DEC-4` 执行防冲突与撤销机制）；
    - MiniPlayer 左右滑切歌 + 上滑展开全屏；
    - FullNowPlayingSheet 跟手下拉收起 + 封面左右滑切歌 + 歌词手动滚动防抢滚冷却与「回到当前句」胶囊。
- **验收门禁**：
  - JVM 单测覆盖撤销回滚逻辑、歌词防抢滚状态机与手势协调逻辑；
  - `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿。

### Batch I4：Android 曲库 / 歌单 / 播放深度管理补完
- **改动范围**：
  - `LibraryScreen.kt`、`PlaylistsScreen.kt`、`PlayerComponents.kt`、`BiliWaveViewModel.kt`：
    - 多选批量管理模式（批量加歌单 / 加队列 / 收藏 / 删除或移出）；
    - 曲库多维排序（最近添加 / 最多播放 / 歌名 / 时长）；
    - 单曲编辑弹窗（歌名 / 歌手 + 智能提取）；
    - 掐头去尾编辑抽屉（起点/终点设为当前进度 + 重置）；
    - 长视频（>6min）一键按章节拆分歌单（接通 `split_chapters_json`）；
    - 播放队列曲目调序（上移 / 下移 / 置顶为下一首，无缝同步 Media3 Timeline）。
- **验收门禁**：
  - JVM 单测覆盖排序、批量操作、裁剪更新、队列重排（含 Shuffle 模式下 WYSIWYG 同步）；
  - `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿。

### Batch I5：Windows 桌面端交互逻辑全面优化（`D-01` ~ `D-08`）
- **改动范围**：
  - `web/index.html`、`web/style.css`、`web/app.js`：
    - 发现/搜索页纯试听解耦 + 在库 `✓` 徽标 + 卡片右键菜单 + 推荐/搜索分页加载更多 + 试听态「+ 加入曲库」；
    - 侧栏歌单右键菜单 + 歌单重命名；
    - 曲目 `Ctrl`/`Shift` 多选与批量工具条 + 拖放进侧栏歌单 + 歌单/队列拖拽调序；
    - 曲库排序 + 定位当前播放 + 「最近加入」Shelf 仅全部音乐展示且可折叠；
    - 搜索框清空按钮与切视图筛选提示；
    - 「另存为歌单」O(1) 批量写入优化（兼容试听曲目）；
    - 快捷键扩展（`Ctrl+F`/`/`、`Q`、`L`、`↑/↓`/`F2`/`Del`）+ `?` 速查弹窗；
    - Dock / 沉浸页倍速播放与定时关闭。
- **验收门禁**：
  - 扩展 `tests/contract/` 与前端队列/逻辑测试，验证试听不污染曲库、批量保存与 4 态播放模式零回归；
  - `cargo test --manifest-path desktop/src-tauri/Cargo.toml` 全绿。

### Batch I6：全仓统一验收与文档/版本同步
- **验收命令全跑**：
  - `.\scripts\check_versions.ps1`
  - `cargo test --workspace`
  - `cargo test --manifest-path desktop/src-tauri/Cargo.toml`
  - `pytest -q tests/contract --target=python` 与 `pytest -q tests/contract --target=rust`
  - `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug`
- 更新 `doc/README.md` 与 `CHANGELOG.md`（若准备发版则按版本策略同步）。
