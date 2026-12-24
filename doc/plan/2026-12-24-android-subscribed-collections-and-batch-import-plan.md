# BiliWave v3.2.0 计划：Android 追更合集/批量导入移植与 v1 残留彻底清理

- **状态**：已完成（v3.2.0，2026-12-24；`A-01` 采纳极简 2 键版 **A1**，`A-02`–`A-04` 全选 **A**，Batch S1–S6 全量落地并通过实测与模拟器双主题验收）
- **日期**：2026-12-24
- **基线版本**：`v3.1.0`（commit `f3e66d5`；桌面端已完整落地，共享核心 `crates/biliwave-core` 已具备全部底层能力）
- **目标版本**：`v3.2.0`（已收口）
- **关联规范**：[AGENTS.md](../../AGENTS.md)、[GLOSSARY.md](../../GLOSSARY.md)、[ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[v3.1.0 桌面端与 macOS 计划](2026-12-24-collaborator-merge-and-macos-release-plan.md)、[Android 3.0 体验重塑总计划](2026-12-23-android-v3-ux-aesthetics-fluidity-master-plan.md)

---

## 1. 背景、现状核查与目标

`v3.1.0` 已在 `crates/biliwave-core` 中沉淀了完整的 B 站「我追的合集 / 收藏夹」、空间合集/系列/收藏夹链接解析、单视频 `ugc_season` 探测、多行批量解析、`ugc.first_cid` 直取、失效视频过滤、非回环 `120ms` 退避及 D-05 已入库单曲回挂能力，但 `v3.1.0` 仅通过 `biliwave-server` + `web/` 暴露给了桌面端，尚未通过 `crates/biliwave-ffi` 暴露给 Android 客户端。

### 1.1 代码级现状缺口核查（已核实）
1. **`crates/biliwave-ffi/src/lib.rs`**：
   - `get_favorite_folders_json`（L1163）仅调用 `fetch_fav_folders`，未拉取「我追的合集 / 收藏夹」；
   - `get_favorite_items_v2_json`（L1182）仅调用 `fetch_fav_items`，不支持 `kind=season`、`upper_mid` 与 `fetch_all` 全量拉取；
   - `resolve_bilibili_url_json`（L127）仅调用单视频 `extract_bvid_and_page` + `resolve_view` 并只返回 `result.items` 数组，丢失了合集/系列/收藏夹链接分流、多行批量解析与 `ugc_season` 探测信息；
   - `import_tracks_json`（L144）仍采用单线程串行 `for` 循环补齐缺失 `cid`，且在 `cid <= 0` 补齐时会覆写跨 BV 合集的 `page`/`album` 元数据；
   - `resolve_audio_stream_fresh_json`（L522）对 `cid <= 0` 曲目直接传 `track.page` 给 `ensure_cid`，若未来引入跨 BV 合集（`page` 为合集内序号），存在错播原视频第 N 分 P 的风险。
2. **Android 端现有基础设施优势与缺口**：
   - **已具备的底座**：`LibraryCollectionGrouper.kt` 已原生支持 `collectionId`（`PREFIX_CUSTOM = "col:"`）与 `collectionTitle` 跨 BV 归组、`CollectionProgressStore` 支持合集断点续播、`LibraryMutationQueue` 支持串行曲库写入、`ImportMusicBottomSheet` 已具备 2 步剪贴板感知结构、`DiscoverScreen` 已具备 `推荐 | 收藏夹` 一级分段。
   - **待补齐的缺口**：
     - `DiscoverScreen.kt:1841` 的收藏夹横条 `key = "fav_folder_${folder.id}"` 仅按 `id` 索引，引入追更合集后必须升级为复合键 `(kind, id)` 防止 LazyRow 键冲突崩溃；
     - 收藏夹视图缺少分类筛选条（全部 / 我追的 / 自建）、徽标区分、失效合集灰显、「导入整套」与「批量选合集」抽屉；
     - `ShareUrlExtractor.kt` 仅识别 `video|audio|festival|list` 与 `b23.tv`/`bili2233.cn`，尚未识别空间合集/收藏夹/系列链接（`space.bilibili.com/.../favlist|collectiondetail|seriesdetail|lists`、`medialist/detail/ml*`、`b22.top`）及多行批量文本；
     - `ImportMusicBottomSheet` 尚未支持 `ugc_season` 切换条、跨 BV 合集/批量链接预览态及「从我追的合集/收藏夹批量导入」入口；
     - `LibraryScreen.kt:1893, 2222` 续播提示与分集角标当前统一写 `P${lastPage}`，对跨 BV 合集（`LibraryCollectionKind.CUSTOM`）应区分显示 `第 N 首` 避免与原视频分 P 混淆。

### 1.2 本期目标与非目标
- **目标**：
  1. 把桌面端 `v3.1.0` 新增的全部高价值能力按 **Android 3.0（Warm Obsidian × Porcelain + Tactile Depth + 低心智负担）** 原生体验完整移植到 Android 端，双端能力完全对齐；
  2. **彻底清除 v1 历史残留**（退役 `server.py`、`requirements.txt`、`legacy/` 与 Python 契约测试壳，将 `routes_snapshot.json` 与未覆盖的契约断言完整迁入 `crates/biliwave-server/tests/`），使仓库实现 **零 Python 依赖**、CI 精简提速。
- **非目标**：不触碰桌面端业务功能与 `desktop/`（除非清理 `web/js/core.js:129` 遗留 v1 兼容分支），**保留 `library.json` v1 数据格式（`version: 1`）100% 向前兼容**，老用户曲库数据零迁移损失。

---

## 2. 端到端数据流与架构总览

```mermaid
flowchart TB
    subgraph Core["crates/biliwave-core（已就绪，零重复造轮子）"]
        C1["fetch_fav_folders + fetch_collected_fav_folders\nfetch_season_items / fetch_all_collection_items"]
        C2["extract_collection_ref + extract_batch_video_inputs\nresolve_collection_ref + resolve_batch_inputs + parse_ugc_season"]
        C3["library::import_tracks（含 D-05 单曲回挂）\nensure_cid（配合跨 BV page=1 保护）"]
    end

    subgraph FFI["crates/biliwave-ffi（向后兼容新增 V2 接口 + 必须重编双架构 .so）"]
        F1["get_favorite_folders_v2_json(include_collected)"]
        F2["get_collection_items_v2_json(media_id, kind, upper_mid, page, fetch_all)"]
        F3["resolve_bilibili_input_v2_json(input) — 4 级分流完整 ResolveResult"]
        F4["import_tracks_json — Semaphore(4) 并发补 cid + 保护跨 BV 元数据\nresolve_audio_stream_fresh_json — ensure_cid_page 防错播"]
    end

    subgraph AndroidCore["android/.../core（Gateway + Models + 提取器）"]
        G1["BiliWaveCoreGateway / UniffiCoreGateway / LocalDemoCoreGateway"]
        G2["Models.kt（FavFolderItem 复合键 + ResolveInputOutcome + ResolvedSeasonData）"]
        G3["ShareUrlExtractor.kt（合集/收藏夹/系列/b22.top/多行识别）"]
        G4["LibraryCollectionGrouper.kt（CUSTOM 跨 BV 归组与文案区分）"]
    end

    subgraph AndroidUI["android/.../ui（遵循 Android 3.0 低心智负担视觉体系）"]
        U1["DiscoverScreen「收藏夹」Tab\n• 文件夹层：条件显隐 32dp 分段条 + 右侧「批量导合集」轻入口\n• 复合键文件夹横条（合集/订阅徽标 + 失效态）\n• 内容层仅留 2 键：试听全部 + 导入曲库（弹 2 选 1 轻菜单）"]
        U2["BatchSubscribedCollectionsSheet（新原生底部抽屉）\n• 分类分段 + 实时筛选 + 快捷勾选\n• 收拢为曲库合集（默认开）/ 建同名歌单（默认关）\n• 逐合集进度条 + 取消剩余 + 运行期防误关 + 登出竞态保护"]
        U3["ImportMusicBottomSheet（升级现有 2 步导入抽屉）\n• 多行输入框 + 扩展剪贴板识别 + 追更合集快捷入口\n• 所属 ugc_season 一键切换条\n• 区分多 P / 跨 BV 合集 / 多行批量三种预览态"]
        U4["LibraryScreen（合集详情与断点续播）\n• CUSTOM 合集角标与续播提示显示「第 N 首」而非伪「P5」"]
    end

    C1 --> F1
    C1 --> F2
    C2 --> F3
    C3 --> F4
    F1 --> G1
    F2 --> G1
    F3 --> G1
    F4 --> G1
    G1 --> U1
    G1 --> U2
    G1 --> U3
    G2 --> U1
    G2 --> U2
    G2 --> U3
    G3 --> U3
    G4 --> U4
```

---

## 3. 已定稿的 Android 专属设计决策（A-01 选 A1，A-02～A-04 选 A）

以下 4 项设计决策已于 2026-12-24 经维护者确认定稿：

| 编号 | 决策点 | 方案对比与权衡 | 已定方案 |
|---|---|---|---|
| **A-01** | 发现页「收藏夹」操作栏排版（按层级拆解、零心智负担） | **A1（已定）**：按对象层级拆分——① 上方「文件夹/分类」层右侧放 1 个轻量文字入口 **`批量导合集`**（跨多个收藏夹/合集一次勾选导入）；② 下方「当前歌单内容」层仅保留 **2 个主按钮**：**`试听全部`** + **`导入曲库`**（点击弹出 2 选 1 轻菜单：`导入当前全部 N 首（收为合集）` / `挑几首导入`）。<br>**A2**：下面内容层直接并排 3 键（`试听全部` / `导入全部` / `挑几首`）。 | **A1（已确认）** |
| **A-02** | 系统分享（`ACTION_SEND`）与剪贴板检测到合集 / 属合集单曲时的行为 | **A（已定）**：系统分享或剪贴板为合集/收藏夹/系列链接或多行 BV 时，拉起 `ImportMusicBottomSheet` 自动解析整套预览；为单视频且隶属 B 站合集时，默认只预览并勾选当前单曲，在顶部以柔和卡片提示「属于合集《…》（共 N 首）· 切换整套」，不擅自替用户勾选整套。<br>**B**：单视频挂合集时自动切为整套合集预览。 | **A（已确认）** |
| **A-03** | 跨 BV 合集（追更合集/收藏夹/系列/批量）在曲库内的序号与续播文案 | **A（已定）**：`LibraryCollectionKind.CUSTOM` 统一展示 `第 N 首` / `续播 第 5 首 · 01:23`（列表前导编号用 `1.` / `01`），仅同 BV 多 P 显示 `P1` / `续播 P5`，彻底避免用户误以为是原视频的第 5 分 P。<br>**B**：全部沿用 `P1` / `P5`。 | **A（已确认）** |
| **A-04** | 批量导入多个追更合集时的中断、失败与落盘策略 | **A（已定）**：逐合集推进，抽屉内展示进度条与「取消剩余」按钮（运行中锁定手势下拉与系统返回防误关）；单合集失败或为空时跳过并汇总失败名单，不中断后续；每批写入经 `LibraryMutationQueue` 串行提交并校验账号会话代际（登出/切号立即中止）。<br>**B**：合并成一个超大请求一次性提交（易超时且无法中途取消）。 | **A（已确认）** |

---

## 4. 模块级详细设计

### 4.1 FFI 层升级与双架构 `.so` 同步（`crates/biliwave-ffi`）

1. **新增 3 个 V2 方法（旧方法全部保留，零破坏现有调用）**：
   - `get_favorite_folders_v2_json(&self, include_collected: bool) -> Result<String, FfiError>`
     - `include_collected == false` 时仅拉自建夹，返回 `{"folders": [...], "collectedFolders": []}`；
     - `include_collected == true` 时在 Tokio runtime 内 `tokio::join!` 并发拉取 `fetch_fav_folders` 与 `fetch_collected_fav_folders`（自建失败而订阅成功时同样降级返回订阅夹，与 `biliwave-server/src/handlers/extras.rs` 口径完全一致）。
   - `get_collection_items_v2_json(&self, media_id: String, kind: String, upper_mid: Option<i64>, page: u32, fetch_all: bool) -> Result<String, FfiError>`
     - 当 `fetch_all == true` 时调用 `fetch_all_collection_items` 返回 `{ "items": [...], "hasMore": false }`；
     - 否则按 `kind == "season"` 调用 `fetch_season_items` 或 `fetch_fav_items` 返回单页 `{ "items": [...], "hasMore": bool }`。
   - `resolve_bilibili_input_v2_json(&self, input: String) -> Result<String, FfiError>`
     - 严格复刻桌面端 `handlers/extras.rs::resolve` 的 4 级分流与加固逻辑：
       1. `extract_collection_ref(&raw)` → `resolve_collection_ref`；
       2. `extract_batch_video_inputs(&raw)`（`len >= 2`）→ `resolve_batch_inputs`（若最终仅对应 1 条无 `collection_id` 单视频，回退 `resolve_view` 保留 `requestedPage` 与 `season`）；
       3. `extract_bvid_and_page(&raw)` → `resolve_view`（附带 `ugc_season` 探测与 `requestedPage`）；
     - 序列化完整 `ResolveResult` + `requestedPage` JSON 返回给 Kotlin。
2. **加固现有 2 个 FFI 方法**：
   - `import_tracks_json`：
     - 缺失 `cid` 的 B 站条目改用 `tokio::sync::Semaphore(4)` + `JoinSet` 保序并发补齐（消除 50 首合集串行阻塞数十秒问题）；
     - 当 `item.collection_id.is_some()` 时，对 `resolve_view` 结果固定取第一项（避免把合集序号当原视频分 P），并保留调用方传入的 `collection_id`、`collection_title`、`album`、`page`（仅在空缺时用远端值补齐）；
     - 底层 `store.import_tracks` 自动复用 `v3.1.0` 已落地的 **D-05** 已入库单曲回挂合集逻辑。
   - `resolve_audio_stream_fresh_json`：
     - 补齐与 `biliwave-server/src/handlers/media.rs` 相同的 `ensure_cid_page(&track)`：当 `track.extra.get("collectionId")` 非空且 `track.cid <= 0` 时传 `page = 1` 给 `ensure_cid`，根除跨 BV 错播。
3. **FFI 交付红线**：
   - 使用 `.\scripts\build_android.ps1 -BuildType debug` 或 `-BuildType release -IncludeX86_64` 重新生成 `android/app/src/main/java/uniffi/biliwave_ffi/biliwave_ffi.kt`，并同步重编 `android/app/src/main/jniLibs/arm64-v8a/libbiliwave_ffi.so` 与 `x86_64/libbiliwave_ffi.so`。

---

### 4.2 Android 数据层与链接识别（`android/.../core/`）

1. **`Models.kt`**：
   - 新增枚举 `FavFolderKind`（`CREATED("created")`、`SEASON("season")`、`COLLECTED_FOLDER("collected_folder")`）与 `FavCategoryFilter`（`ALL`、`COLLECTED`、`CREATED`）。
   - 扩展 `FavFolderItem`：
     - 保留 `id: Long`、`title: String`、`mediaCount: Int`（反序列化兼容 `count` / `mediaCount`）；
     - 新增 `kind: String? = null`、`upperName: String? = null`、`upperMid: Long? = null`、`cover: String? = null`、`invalid: Boolean = false`；
     - 新增只读属性 `resolvedKind: FavFolderKind`、`isCollected: Boolean`、`compositeKey: String`（`"${resolvedKind.wireValue}:$id"`）。
   - 新增 `FavFoldersBundle(val folders: List<FavFolderItem>, val collectedFolders: List<FavFolderItem>)`。
   - 扩展 `ResolvedBiliCandidate`：新增 `collectionId: String? = null`、`collectionTitle: String? = null`。
   - 新增 `ResolvedSeasonData`（`seasonId`、`collectionId`、`title`、`artist`、`cover`、`items`）与 `ResolveInputOutcome`（`title`、`artist`、`cover`、`isMultiPart`、`requestedPage`、`collectionId`、`collectionKind`、`season`、`items`）。
2. **`ShareUrlExtractor.kt`**：
   - 扩展 `BILI_URL_REGEX` 覆盖：
     - `space.bilibili.com/\d+/(?:favlist|channel/(?:collectiondetail|seriesdetail)|lists(?:/\d+)?)`
     - `(?:www|m)\.bilibili\.com/(?:video|audio|festival|list|medialist/detail|medialist/play)/...`
     - `b23.tv/...`、`b22.top/...`、`bili2233.cn/...`
   - 新增 `extractInputForResolve(rawText: String?): String?`：
     - 若检测到 `>= 2` 条 B 站视频/短链/BV/av，保留多行原始文本（清理无关前后缀）交给核心批量解析；
     - 否则按单条合集链接或单视频链接返回规范文本，供剪贴板检测条与 `ACTION_SEND` 分享直接使用。
3. **Gateway 契约与实现**：
   - `BiliWaveCoreGateway` 新增默认回退方法 `getFavoriteFoldersV2(includeCollected: Boolean = true)`、`getCollectionItemsV2(...)`、`resolveBilibiliInputV2(input: String)`（老测试桩实现零破坏）。
   - `UniffiCoreGateway` 绑定新 UniFFI 方法并做严格 JSON 解码。
   - `LocalDemoCoreGateway` 补齐 2 个模拟自建夹 + 2 个模拟追更合集/订阅夹 + 1 个失效合集，以及模拟 `ugc_season` 与多行批量解析，确保离线 JVM 测试和无网 Demo 模式可完整演练。

---

### 4.3 Android UI/UX 详细设计（低心智负担、严格遵循 Android 3.0 规范）

#### 1. 发现页「收藏夹」Tab（`DiscoverScreen.kt`）
- **视觉层次（从上到下，信息密度克制）**：
  1. **顶栏分段**：维持现有 `推荐 | 收藏夹` + 搜索/导入图标，零新增顶层 Tab。
  2. **文件夹/分类控制行**：
     - 左侧（条件展示）：仅当 `state.favFolders.any { it.isCollected }` 时显示紧凑 32dp `BiliWaveSegmentedControl`：`全部 (N)` / `我追的 (N)` / `自建 (N)`；无追更合集时仅保留轻标题「我的收藏夹」；
     - 右侧（固定轻入口，按 A-01 A1）：放置 1 个轻量文字按钮 **`批量导合集`**（点击拉起 `BatchSubscribedCollectionsSheet`，跨多个合集/收藏夹一次勾选导入，明确与当前夹操作解耦）。
  3. **文件夹横向卡片条（`LazyRow`）**：
     - `key = { "fav_folder_${it.compositeKey}" }`（杜绝同 ID 崩溃）；
     - 选中态使用 `palette.brandSoftContainer` + `1dp brandPrimary` 边框；
     - 卡片首行：微型语义角标（`合集` 用 `accentInfo` / `订阅` 用 `brandPrimary` 柔底，自建无角标省空间）+ 标题（`maxLines = 1`）；
     - 卡片次行：`UP 主 · N 首` 或失效态 `已失效`（`invalid == true` 时整卡 `alpha = 0.5f` 且点击给出轻量 Toast 提示）。
  4. **当前歌单操作栏（极简 2 键，按 A-01 A1）**：
     - 非多选态：**仅保留 2 个清晰按钮**——`试听全部`（`BiliWavePlayPillButton`）+ `导入曲库`（`BiliWaveFilterChip`，拉取整套中显示加载态）；点击 **`导入曲库`** 弹出 2 选 1 轻菜单（`ModalBottomSheet` 迷你操作菜单或轻量 `DropdownMenu`）：
       - **导入当前全部（共 N 首）**：自动翻完所有分页整套入库并收拢为 1 个曲库合集（失效或空夹时置灰禁用）；
       - **挑几首导入**：进入当前列表单曲多选勾选态。
     - 多选态：复用现有「已选 N 首 · 确认导入（支持合集归组）· 取消」贴底操作栏，自动收起底栏与 MiniPlayer 避免叠盖；从追更合集（`kind == "season"`）多选导入单曲时同样附带 `collectionId = "bili_season_<id>"` 与 `collectionTitle`。
- **空 / 错 / 加载 / 失效状态全覆盖**：
  - 未登录：复用现有引导卡片，文案升级为「登录 B 站账号，试听或整套导入个人收藏夹与我追的合集」。
  - 分类下无匹配（如用户暂无追更合集）：自动不显示分类条；若手动切到空分组展示简洁空态与「查看全部」按钮。
  - 整套导入进行中：禁用切换收藏夹、多选与重复点击，防并发竞态。

#### 2. 新增「批量添加我追的合集 / 收藏夹」底部抽屉（`BatchSubscribedCollectionsSheet`）
- 承载组件：`BiliWaveModalSheet`（统一圆角、遮罩、系统导航栏与键盘安全区）。
- **结构（从上到下，清晰 4 段）**：
  1. **标题栏**：`批量添加合集` + 简短副标题「自动翻页拉取全部曲目，按需收拢为曲库合集」+ 右上角关闭按钮（运行中禁用）。
  2. **筛选与快捷行**：
     - 紧凑 32dp 分段：`我追的` / `自建` / `全部`（若无追更项自动默认 `全部`）；
     - 轻量搜索框：`搜索合集名或 UP 主…`；
     - 快捷操作行：`全选合集` / `清空` / `刷新`（左）+ 统计数字 `已选 N 个 · 约 M 首`（右，`numericLabel` 等宽数字）。
  3. **可勾选合集列表（`LazyColumn`，限高 `300.dp` 保证底部操作始终可见）**：
     - 每行 56dp 舒适触控高度：复选框 + 语义徽标（`合集` / `订阅` / `自建`）+ 标题 & `UP 主`（或「该合集已失效」）+ 右侧 `N 首`；
     - 失效或空合集置灰不可勾选。
  4. **底部导入选项、进度与主按钮**：
     - 2 条精简勾选行：`收拢为曲库合集（推荐，不刷屏）`（默认开）、`同时创建同名歌单`（默认关）；
     - 运行中展开进度卡片：线性进度条 + `正在拉取并导入 (i / N)：《合集名》…` + 右侧次按钮「取消剩余」；
     - 底部按钮：`取消`（次按钮，运行中禁用）+ `批量导入 (N 个)`（主按钮）。
- **防误关与竞态守卫**：
  - `running == true` 时 `BiliWaveModalSheet` 拦截手势滑动关闭、点击外部遮罩与系统 `BackHandler`，仅允许点「取消剩余」把取消标志置位并在当前项完成后优雅收尾；
  - 进入每个合集循环前校验 `authGeneration` 与 `hasCookie`，若途中登出立即中止并清理状态。

#### 3. 导入音乐抽屉升级（`ImportMusicBottomSheet`）
- **输入框与剪贴板感知**：
  - `OutlinedTextField` 支持 `maxLines = 4`，标签更新为「粘贴视频、合集/收藏夹链接，或多行 BV 号」；
  - 剪贴板检测条基于新 `ShareUrlExtractor.extractInputForResolve`，对合集链接展示「检测到 B 站合集/收藏夹链接」，对多行文本展示「检测到多条 B 站链接」；
  - 紧邻操作行增加 1 个轻文字按钮：`从「我追的合集 / 收藏夹」批量选择 →`（已登录时关闭当前导入窗并直达 `BatchSubscribedCollectionsSheet`，未登录时引导登录）。
- **所属 `ugc_season` 切换条**：
  - 当单视频 `ResolveInputOutcome.season != null` 时，预览区顶部展示柔和卡片（`brandSoftContainer`）：
    - 未切换态：`该视频属于合集《${season.title}》（共 ${season.items.size} 首）` + 胶囊按钮 `切换整套`；
    - 已切换态：`当前预览合集《${season.title}》（共 ${season.items.size} 首）` + 胶囊按钮 `仅当前视频`。
- **3 种多曲预览模式精准区分**：
  - **多 P 视频**（无 `collectionKind`）：提示「检测到 N 个分 P，将作为 1 个合集加入曲库」，序号前缀 `P1 · `，名称必填默认取原视频标题；
  - **跨 BV 合集 / 收藏夹 / 系列**（`collectionKind` 为 `season` / `fav` / `series`）：提示「已解析整套 B 站合集/收藏夹/系列（共 N 首），将收拢为 1 个曲库合集」，序号前缀 `1. `，默认填入合集名并写入 `collectionId` / `collectionTitle`；
  - **多行批量链接**（`collectionKind == "batch"`）：提示「已批量解析 N 首曲目；填名称可收拢为合集，留空则按单曲入库」，名称框默认留空、placeholder 说明可选收拢；填入名称时生成 `bili_batch_<timestamp>` 作为 `collectionId`。

#### 4. 曲库合集角标与断点续播文案修正（`LibraryScreen.kt`）
- 按 **A-03**：对 `LibraryCollectionKind.CUSTOM`（所有跨 BV 合集）：
  - 续播提示由 `续播 P${progress.lastPage}` 改为 `续播 第 ${progress.lastPage} 首`；
  - 合集详情 Sheet 内曲目序号由 `P${track.page}` 改为 `第 ${track.page} 首`（或紧凑序号 `01`、`02`），与同 BV 多 P（`P1`、`P2`）清晰区分。

---

### 4.4 彻底清理 v1 历史残留与零 Python 化改造（Batch S6）

`server.py` 与 `legacy/` 在 `ADR-002` 中定位于「路线 B 迁移期只读对照源」；截至 `v3.1.0` 迁移已完全收口且稳定发布多版，现将其彻底退役并实现仓库零 Python 依赖：

1. **契约守护无缝迁移至 Rust（先迁后删，覆盖率只增不减）**：
   - 将 `tests/contract/routes_snapshot.json` 迁移至 `crates/biliwave-server/tests/fixtures/routes_snapshot.json`（并将快照内 `"source"` 字段从 `"server.py::create_app"` 更新为 `"biliwave-server::router"`）；
   - 更新 `crates/biliwave-server/tests/contract_and_security.rs:13` 的快照路径指向新 fixture；
   - 逐条核对 `tests/contract/test_server_baseline.py` 中 14 条非 `python_only` 用例（路由快照、`/api/health` 字段、v1 曲库默认结构、曲目 CRUD 与原子写盘、歌单 CRUD、设置与缓存清理、外链危险协议/控制字符拦截、图片代理白名单与私网 SSRF 拦截、会话令牌鉴权），凡 `crates/biliwave-server/tests/` 尚未完全覆盖的断言一律补全进 `contract_and_security.rs`。
2. **删除 v1 遗留文件与 Python 测试壳**：
   - 删除根目录 `server.py`、`requirements.txt`；
   - 删除 `legacy/` 目录（`build_exe.bat`、`launcher.cs`、`run.bat`）；
   - 删除 `tests/contract/` 目录（`conftest.py`、`test_server_baseline.py`、旧 `routes_snapshot.json`）及本地 `.pytest_cache/`；
   - 清理 `web/js/core.js:129` 仅面向 v1 `server.py` 缺失 `capabilities` 的历史注释与回退分支（经 `node --test tests/web/*.mjs` 验证无回退）。
3. **CI 流水线精简提速（`.github/workflows/ci.yml`）**：
   - `hygiene-and-versions`：第 78 行必备文件列表从 `@("LICENSE", "NOTICE", "server.py")` 收敛为 `@("LICENSE", "NOTICE")`，并新增反向防回归断言——确认 `server.py` 与 `legacy/` 不再存在于仓库；
   - 移除 `contract-tests`（Python `setup-python` + `pip install` + `pytest`）Job，所有 38 路由与安全契约测试统一由 `rust-workspace-and-desktop` 的 `cargo test --workspace` 守护。
4. **规范与 ADR 正式退役说明**：
   - 更新 `doc/adr/ADR-002-api-and-library-contract-compatibility.md`（追加「v3.2.0 退役修订」：记录 `server.py` 与 Python 双跑完成历史使命并移除，38 路由契约与 `library.json` v1 结构由 `crates/biliwave-server/tests/fixtures/routes_snapshot.json` 与 `cargo test --workspace` 持续守护）；
   - 更新 `AGENTS.md` 与 `README.md`（移除 `server.py`、`legacy/`、`requirements.txt` 与 `pytest --target=python/rust` 过时指引，突出纯 Rust + Kotlin + Web 零 Python 依赖仓库结构）。

---

## 5. 分批实施路线图与行为级验收门禁（Batch S1 ～ S6）

严格串行小批次推进，每批通过实测门禁后再进入下一批：

| 批次 | 主题 | 改动文件范围 | 依赖 | 行为级验收门禁（必跑） |
|---|---|---|---|---|
| **S1** | **FFI 桥接扩展、并发导入与防错播加固 + 双架构 `.so` 与 Kotlin 绑定重编** | `crates/biliwave-ffi/src/lib.rs`<br>`android/app/src/main/java/uniffi/biliwave_ffi/biliwave_ffi.kt`<br>`android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so` | A-01–A-04 确认 | 1. `cargo test -p biliwave-ffi` 全绿（新增 5 项离线单测：V2 订阅夹、V2 全量/分页合集、V2 4 级解析含单有效项回退与 `ugc_season`、`import_tracks_json` 并发补 `cid` 保元数据与 D-05 回挂、`resolve_audio_stream_fresh_json` 跨 BV `cid=0` 命中 P1）<br>2. `.\scripts\build_android.ps1 -BuildType debug -SkipTests` 重编双架构 `.so` 与 Kotlin 绑定<br>3. `.\scripts\check_versions.ps1` 全绿 |
| **S2** | **Android 数据模型、Gateway、链接提取与 ViewModel 状态机** | `android/.../core/{Models.kt, ShareUrlExtractor.kt, BiliWaveCoreGateway.kt, UniffiCoreGateway.kt, LocalDemoCoreGateway.kt}`<br>`android/.../ui/BiliWaveViewModel.kt`<br>`android/app/src/test/...` | S1 完成 | 1. 扩充 JVM 单测覆盖：`ShareUrlExtractor`（6 类空间合集/系列/收藏夹、`b22.top`、多行批量）、`FavFolderItem.compositeKey` 防碰撞、订阅分类筛选、整套导入、`BatchSubscribed` 逐项进度与「取消剩余」、账号登出 `authGeneration` 竞态中断、`ResolveInputOutcome` 与 `ugc_season` 切换<br>2. `.\gradlew.bat :app:testDebugUnitTest` 全绿（含既有 235 项 + 新增用例） |
| **S3** | **发现页「收藏夹」Tab 升级与 `BatchSubscribedCollectionsSheet` 抽屉** | `android/.../ui/screens/DiscoverScreen.kt`<br>`android/.../ui/components/BatchSubscribedCollectionsSheet.kt`（新增）<br>`android/.../ui/BiliWaveApp.kt` | S2 完成、A-01(A1)/A-04 确认 | 1. `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿（0 Lint Error）<br>2. 核查暗/亮双主题对比度、32dp/44dp 触控热区、小屏（360dp 宽）无折行裁切、2 键 + 轻菜单与运行期防误关 |
| **S4** | **`ImportMusicBottomSheet` 升级与曲库跨 BV 合集文案修正** | `android/.../ui/screens/LibraryScreen.kt`<br>`android/.../ui/BiliWaveApp.kt`<br>`android/.../MainActivity.kt`（若需微调 `ACTION_SEND` 入口） | S2 完成、A-02/A-03 确认 | 1. `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PbiliwaveAllowUnsignedRelease=true` 全绿（含 R8 混淆规则无缺失）<br>2. 补齐 `ImportMusicBottomSheet` 状态切换与 `CUSTOM` 合集「第 N 首」文案单测 |
| **S5** | **本机 AVD 模拟器逐屏实拍验收** | 无业务源码大改（仅修实测发现的视觉/交互微调） | S1–S4 全部通过 | 1. 模拟器实测并逐屏截图审阅（暗/亮主题）：发现页收藏夹分类条与追更合集徽标、「导入曲库」2 选 1 轻菜单、「批量导合集」抽屉勾选与进度、导入抽屉多行输入与合集切换条、曲库内跨 BV 合集展开与「第 N 首」续播<br>2. 零崩溃、零裁切、手势与防误关全部符合预期 |
| **S6** | **彻底清理 v1 Python 残留、CI 精简与文档/ADR 收口** | 迁入 `crates/biliwave-server/tests/fixtures/routes_snapshot.json`<br>更新 `crates/biliwave-server/tests/contract_and_security.rs`、`web/js/core.js`、`.github/workflows/ci.yml`<br>删除 `server.py`、`requirements.txt`、`legacy/`、`tests/contract/`<br>更新 `doc/adr/ADR-002*`、`AGENTS.md`、`README.md`、`CHANGELOG.md`、`doc/README.md` | S1–S5 全部通过（亦可前置独立执行） | 1. `cargo test --workspace` 全绿（含迁移后的 38 路由快照与完整契约断言）<br>2. `cargo test --manifest-path desktop/src-tauri/Cargo.toml` 全绿<br>3. `node --test tests/web/*.mjs` 全绿<br>4. `.\scripts\check_versions.ps1` 与 `.github/workflows/ci.yml` YAML 校验全绿<br>5. 确认仓库根目录零 `server.py`/`requirements.txt`/`legacy/`/`tests/contract/` 残留 |

---

## 6. 风险与防护措施

| 风险项 | 等级 | 影响 | 缓解措施 |
|---|---|---|---|
| `crates/biliwave-ffi` 改签名后未同步重编双架构 `.so` 或 Kotlin 绑定 | 高 | Android 运行期 `UnsatisfiedLinkError` 或 CI `Verify UniFFI Kotlin bindings freshness` 失败 | S1 严格运行 `scripts/build_android.ps1` 同步更新 `biliwave_ffi.kt` 与 `arm64-v8a`/`x86_64` 两份 `.so`，并以 `check_versions.ps1` 强制校验 |
| 自建夹与追更合集 `id` 数值偶发重复导致 Compose `LazyRow` 崩溃 | 高 | 打开收藏夹页直接抛 `IllegalArgumentException: Key was already used` | S2/S3 全链路以 `FavFolderItem.compositeKey`（`kind:id`）替代裸 `id` 作为选中标识与 Compose `key` |
| 手机端批量导入十几个大合集耗时长、用户误滑关抽屉或中途切号 | 中 | 后台任务失控或脏数据写入新账号视图 | S2/S3 复用核心 `120ms` 翻页退避与 `Semaphore(4)` 并发补 `cid`；抽屉运行中禁下拉/遮罩/返回，仅暴露「取消剩余」，并逐合集校验 `authGeneration` |
| Compose UI 按钮过多破坏 Android 3.0 简洁美学与心智减负原则 | 中 | 发现页首屏被工具栏塞满、观感杂乱 | 严格按 A-01（A1）按层级拆分入口：内容层仅保留「试听全部」「导入曲库」2 键 + 2 选 1 轻菜单，跨夹「批量导合集」置于文件夹控制行右侧，全部复用现有 `BiliWaveSegmentedControl` 与 `BiliWaveModalSheet` 组件家族 |
| R8 Release 混淆裁掉新增 `@Serializable` DTO 字段 | 中 | Debug 正常、Release 反序列化崩溃 | S4 强制运行 `:app:assembleRelease` 并在 JVM 单测中显式覆盖新 DTO 序列化往返，核对 `proguard-rules.pro` 注解保留规则 |
| 删除 `tests/contract/` 时漏迁 `routes_snapshot.json` 或契约断言 | 高 | `contract_and_security.rs` 编译/运行找不到快照，或安全回归覆盖度倒退 | S6 严格遵循「先迁入 `crates/biliwave-server/tests/fixtures/routes_snapshot.json` 并补全 14 条 Rust 断言 → 跑通 `cargo test --workspace` → 再删除 `server.py`/`legacy/`/`tests/contract/`」顺序 |

---

## 7. 验收结果记录（2026-12-24）

- **Batch S1（FFI V2 + 双架构 `.so`）**：`cargo test -p biliwave-ffi` 23/23 通过；`arm64-v8a` 与 `x86_64` `libbiliwave_ffi.so` 及 `biliwave_ffi.kt` 已同步重编并通过版本校验。
- **Batch S2–S4（Android 数据层、发现页收藏夹、批量导合集抽屉、导入抽屉与 A-03 跨 BV 文案）**：`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PbiliwaveAllowUnsignedRelease=true --no-daemon` 全绿——JVM 单测 **270/270 通过**、`:app:lintDebug` 与 `:app:lintVitalRelease` **0 Error**、R8 Release 构建通过。
- **Batch S5（本机 `biliwave_avd` 暗/亮双主题实拍验收）**：在真实 Rust UniFFI 核心上安装运行 Debug APK，完成 9 张双主题核心界面截图审阅（曲库多 P vs 跨 BV 合集卡、跨 BV 详情与「第 2 首」续播、发现页收藏夹登录引导、导入抽屉多行输入与实时 V2 批量解析预览），`AndroidRuntime:E` 0 崩溃、无文本裁切或按钮叠盖。
- **Batch S6（v1 Python 彻底清理与 CI 精简）**：`server.py`、`requirements.txt`、`legacy/`、`tests/contract/` 已移除，`routes_snapshot.json` 迁入 `crates/biliwave-server/tests/fixtures/`；`cargo test --workspace` **213/213 通过**、`desktop/src-tauri` **31/31 通过**、`node --test tests/web/*.mjs` **28/28 通过**。
