# BiliWave Android 端全页面风格统一与 UI/逻辑深度审计优化方案

- **状态**：方案已确认（`DEC-1` ~ `DEC-4` 全部按推荐方案执行），**Batch A1–A5（Wave 1–3）已全部实现并通过全量单测（112/112）与 Lint（0 Error）验收，随 `v2.5.0` 发布**。
- **规划日期**：`2026-12-23`
- **适用范围**：Android 原生端（`android/app/src/main/kotlin/com/biliwave/android/` 及对应 JVM 单测）；**零修改** Rust 核心（`crates/`）、FFI `.so`、Windows 桌面端（`web/`、`desktop/`）及 `library.json` v1 Schema。
- **架构与契约红线**：
  - 严守 [ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md) 与 [GLOSSARY.md](../../GLOSSARY.md)（「曲库 / 合集 / 歌单 / 播放队列」口径）。
  - 保留并兼容既有全部 Android JVM 单元测试契约（含 `SettingsUxTest` 一级零工程黑话校验、`DiscoverBatchI2Test`、`GestureInteractionBatchI3Test`、`LibraryCollectionsWiringTest`、`ToastBannerPolicyTest` 等）。

---

## 0. 执行摘要与现状全景评估

基于已完成验收的曲库页美学减负成果（参见 [2026-12-23-library-ux-redesign-and-multipart-collection-plan.md](2026-12-23-library-ux-redesign-and-multipart-collection-plan.md)），本次对 Android 端全部 4 个主页面、播放浮层、通用弹窗以及 `BiliWaveApp` / `BiliWaveViewModel` / `PlaybackController` 进行了逐文件源码级审计，核心结论如下：

| 模块 | 视觉与曲库标杆的差距 | 已定位缺陷数 | 优化核心方向（含方案估值） |
| :--- | :--- | :---: | :--- |
| **发现页（`DiscoverScreen`）** | 差距最大：顶部 4–5 层固定控件堆叠（~250–280dp），列表全套重框 `GlassCard`，右侧 3 图标挤占标题，缺在播高亮，抽屉仍是旧长列表 | **5 项**（含 P0 跨 Tab 误翻页、强制跳 Tab） | 极简顶栏 + 轻胶囊分段 + 筛选条随列表滚动（首屏释放 ~110–130dp，方案估值）；无边框行移除冗余 `▶`；补齐在播高亮；3 子 Tab 独立滚动状态；2 段式抽屉 |
| **歌单页（`PlaylistsScreen`）** | 差距较大：顶部笨重带字按钮，空态仅一行灰字，头卡右侧 3 图标过挤，展开工具条 5 个带框大按钮，曲目全套 `GlassCard`，多选条不在底部 | **4 项**（含空名按钮未禁用、删歌单残态） | 顶栏/头卡/展开条完全对齐曲库合集视觉语言；曲目改无边框通透行并补齐时长/缓存/收藏指示；多选切固定底栏；2 段式抽屉 |
| **设置页（`SettingsScreen`）** | 心智结构已优秀，仅细节微差：`1dp` 较硬描边、已登录昵称整行染绿、顶栏基线偏低、双点 Tab 无法回顶 | **4 项**（含 P0 大 JSON `rememberSaveable` 崩溃隐患与凭据进 Bundle） | 保留全部 3 分组与零黑话文案；对齐 `0.6dp` 柔面片与顶栏基线；取消昵称整行染绿；修复 2 处高危 `rememberSaveable` 缺陷；接入回顶 |
| **播放系统与浮层（`PlayerComponents` / `BiliWaveApp`）** | 歌词卡硬框、窄屏次级工具栏横滚被裁且不可感知、歌词偏移条易挤压、队列行样式与曲库不统一 | **6 项**（含 P0 定时关闭每秒全 App 重组、队列滑出撤销错位、MiniPlayer 微动吞点击、Toast 遮挡多选底栏、收藏夹批量锁死 Pager） | 拆分 `sleepTimer` 独立 Flow 恢复 A-11 性能隔离；5 等分免滚工具栏；队列/播放页去硬框轻量化；修复手势、队列滑动与 Toast 动态避让 |
| **曲库页补齐（`LibraryScreen` / `ViewModel`）** | 视觉已是全端标杆，但深度审计仍揪出 4 处隐蔽逻辑缺口 | **5 项**（含 P0 删合集漏清音频缓存、播全部/单曲与合集排序不一致、搜词自动展开无法手动收起、拆章强跳歌单） | 补齐合集删除缓存清理、队列序列与合集视图对齐、自动展开可手动收起、拆章原地留曲库展开合集、筛选态显示 `已筛选 M / 共 N 集` |

---

## 1. 源码级 UI Bug、显示问题与逻辑缺陷审计报告

以下 18 项问题均已在源码中核实定位，按严重度分为 **P0（功能异常 / 崩溃隐患 / 严重性能回退）**、**P1（显性显示与交互缺陷）** 与 **P2（细节与一致性隐患）**。

### 1.1 P0 级缺陷（7 项，必须优先修复）

| 编号 | 类别 | 源码位置 | 现象与根因分析 | 修复方案 |
| :--- | :--- | :--- | :--- | :--- |
| **BUG-01** | **崩溃 / 安全隐患** | `SettingsScreen.kt:1129`, `SettingsScreen.kt:1066-1068` | ① 导出/导入 JSON 弹窗用 `rememberSaveable(state.exportedLibraryJson)` 保存完整 `library.json` 文本；当曲库达数百首（>250KB）时切后台或旋转屏幕会触发 Android Binder **`TransactionTooLargeException` 直接闪退**。② Cookie 登录弹窗将敏感 `sessdata`/`biliJct` 存入 `rememberSaveable`（写入 Activity `SavedInstanceState` Bundle），违背凭据最小暴露原则。 | 两处全部改为普通 `remember`（不写入 `SavedInstanceState` Bundle）；JSON 文本查看框增加复制一键按钮与大文本提示。 |
| **BUG-02** | **性能回退** | `PlaybackController.kt:1066-1069`, `BiliWaveApp.kt:105` | 开启「定时关闭（15/30/60 分钟）」后，`sleepTimerJob` **每秒**更新一次 `PlaybackUiState.sleepTimer`；而 `BiliWaveApp` 在根部收集 `playbackState`，导致**整个 App（含 Scaffold、4 个 Tab、MiniPlayer、FullNowPlayingSheet）每秒全量重组一次**，直接击穿既有的 A-11 进度隔离优化。 | 将 `sleepTimer` 拆分为独立 `StateFlow<SleepTimerState>`（对齐 `playbackProgress` 模式），仅在全屏播放页定时关闭徽标子组件内局部订阅。 |
| **BUG-03** | **缓存泄漏 Bug** | `BiliWaveViewModel.kt:1367-1384`, `LibraryScreen.kt:1007` | 删除整个合集时，弹窗承诺「并清理关联缓存」，但 `deleteCollection()` 调用 `LibraryBatchOps.deleteTracks` 后**完全未调用 `mediaCacheManager.removeTrackCache(track)`**；删除一部 80P 有声书会留下数百 MB 孤儿缓存文件。同时 `deleteTrack`/`deleteTracks` 未清理 `collectionProgressStore` 中的长音频断点记录。 | `deleteCollection()` 补齐与 `deleteTracks()` 一致的同 `cacheKey` 兄弟检查与 `mediaCacheManager.removeTrackCache(track)` 清理；删除单曲/批量曲目时同步清理对应 `"track:${id}"` 进度键。 |
| **BUG-04** | **主导航锁死 Bug** | `BiliWaveApp.kt:123-127`, `BiliWaveViewModel.kt:341-348` | `pagerScrollEnabled` 判断 `!(state.discoverSubTab == DiscoverSubTab.FAVORITES && state.favSelectionMode)`，未校验当前是否在 `MainTab.DISCOVER`。若用户在「发现 → 收藏夹」开启批量导入后点击底部导航切到其他 Tab，**全 App 左右滑切 Tab 被永久锁死**。 | 条件补齐 `state.selectedTab == MainTab.DISCOVER && ...`，并在 `selectTab()` 离开 `MainTab.DISCOVER` 时自动重置 `favSelectionMode = false` 与 `favSelectedKeys = emptySet()`。 |
| **BUG-05** | **状态与翻页 Bug** | `BiliWaveApp.kt:116`, `DiscoverScreen.kt:591-604` | 「推荐 / 收藏夹 / 搜索」3 个子 Tab 共享同一个 `discoverListState`。从已滚到底部的推荐切到收藏夹时：① 残留的 `layoutInfo` 导致 `shouldLoadMore` **误触发多余的 `onLoadMore()`** 错位翻页；② 切换收藏夹（`selectedFavFolderId`）或排序（`upSortOrder`）不会滚回顶部；③ 切回原 Tab 丢失滚动位置。 | 在 `BiliWaveApp` 为 3 个发现子 Tab 分别维护独立 `LazyListState`（`recommendListState` / `favoritesListState` / `searchListState`），双点底部「发现」Tab 滚动当前激活子 Tab 至顶部；`LaunchedEffect` 补齐 `selectedFavFolderId` 与 `upSortOrder` 监听。 |
| **BUG-06** | **播放队列不一致** | `LibraryScreen.kt:238-255`, `BiliWaveViewModel.kt:1249-1255, 1408-1424, 3148-3172` | 曲库界面按 `LibraryCollectionGrouper.buildEntries(...)` 渲染（合集内强制分 P 正序、合集整体按汇总时长/最新时间排位），但点击「播放全部」「随机播放」或普通单曲时，`ViewModel` 仍调用扁平 `filterLibraryTracks()`，导致按「标题 A-Z / 时长」排序时**播放队列把多 P 合集拆散打乱**，与用户看到的顺序不符。 | 统一在 `BiliWaveViewModel` 通过 `LibraryCollectionGrouper.buildEntries(...)` 展开生成曲库播放序列（单曲与合集均与界面所见严格一致）。 |
| **BUG-07** | **队列撤销/滑动错乱** | `PlayerComponents.kt:1426-1444` | `PlaybackQueueBottomSheet` 的 `SwipeToDismissBox` 在 `confirmValueChange` 返回 `true`（其余页面均返回 `false` 立即弹回），且 `itemsIndexed` 使用 `key = "${idx}_${item.id}"`。左滑移出后若点击 4.2s「撤销」按钮恢复原位，相同 key 复用到已处于 `EndToStart` 滑出态的 `SwipeToDismissBox`，导致恢复行视觉卡在橙色滑出状态；同时上下调序时带 `idx` 的 key 破坏 item 动画身份。 | `confirmValueChange` 改为返回 `false`（由状态移除驱动项消失，撤销时新行自然处于 `Settled` 态）；`itemsIndexed` 改用稳定唯一键 `item.id`（队列已保证 `distinctBy { it.id }`）。 |

### 1.2 P1 级缺陷（7 项，显性显示与交互痛点）

| 编号 | 类别 | 源码位置 | 现象与根因分析 | 修复方案 |
| :--- | :--- | :--- | :--- | :--- |
| **BUG-08** | **交互死锁** | `LibraryScreen.kt:785, 799-815` | `val isExpanded = col.autoExpandedBySearch || expandedCollectionKey == col.key`。当搜索命中合集内分 P 自动展开后，用户点击合集头 `⌃` 收起按钮时，因为 `autoExpandedBySearch` 恒为 `true`，**合集永远无法收起**。 | 新增 `manuallyCollapsedSearchKeys: Set<String>`，当 `autoExpandedBySearch` 为真时允许用户手动折叠，搜索关键词变更时重置该集合。 |
| **BUG-09** | **强行跳 Tab 打断心流** | `BiliWaveViewModel.kt:1221-1232`, `BiliWaveViewModel.kt:1735-1755` | ① 发现页点「解析分 P 选集」调用 `openImportResolverFromDiscover()`，在 `ImportBilibiliDialog` 已提升至根级弹窗的情况下仍硬编码 `selectedTab = MainTab.LIBRARY`，强行踢离发现页。② 曲库点「按章节拆分为合集」成功后强行 `selectedTab = MainTab.PLAYLISTS`，与「拆分为合集」文案预期冲突。 | ① `openImportResolverFromDiscover()` 移除 `selectedTab = MainTab.LIBRARY`，原地弹窗解析导入；② `splitTrackChapters()` 保持在曲库页（并可通过信号自动展开新生成的 `chapter:<bvid>` 合集，由 `DEC-4` 确认）。 |
| **BUG-10** | **手势吞点击** | `PlayerComponents.kt:190-255` | `MiniPlayerBar` 外层 `GlassCard` 响应 `onClick = onExpand`，内层左侧 `Row` 挂了 `detectDragGestures` 并在 `onDrag` 首帧就 `change.consume()`。手指轻点带轻微抖动时被拖拽监听器吃掉，既未达 `32dp/48dp` 触发阈值又取消了外层点击，偶发「点迷你播放器没反应」。 | 改用显式触控阈值判断（累计位移超过 `viewConfiguration.touchSlop` 才锁定轴向并 `consume()`），未达阈值抬手时直接透传或触发 `onExpand()`。 |
| **BUG-11** | **弹窗/浮层遮挡** | `BiliWaveApp.kt:412-417` | `toastBottomPadding` 硬编码为 `96dp / 164dp / 92dp`。曲库或歌单进入多选模式底部出现浮动操作栏（~68dp）时，Toast 胶囊会**直接压在多选操作栏正上方**遮挡按钮。 | 将 `anyBottomBatchBarVisible` 纳入 `toastBottomPadding` 计算（多选底栏激活时额外抬高 `+72.dp`）。 |
| **BUG-12** | **信息缺失 / 重复** | `DiscoverScreen.kt:1239, 1269`, `LibraryScreen.kt:1505-1522` | ① 发现页未接入 `currentTrackId`/当前试听 `bvid`，用户试听发现列表时**完全看不出当前正在播哪一条**；② 发现卡片 `item.tag` 在标题胶囊和副标题重复出现两次；③ 曲库在「收藏 / 已缓存」筛选下，合集副标题仍显示全库总数 `共 N 集` 而未标明 `已筛选 M / 共 N 集`。 | ① 向 `DiscoverScreen` 传入 `currentPlayingTrack` 实现柔粉在播高亮；② 副标题去重不重复拼接已在标题胶囊展示的标签；③ 曲库筛选态合集副标题展示 `已筛选 M / 共 N 集`。 |
| **BUG-13** | **窄屏布局溢出与挤压** | `PlayerComponents.kt:600-620, 641-754`, `DiscoverScreen.kt:1281-1315`, `PlaylistsScreen.kt:269-289` | ① 全屏播放页次级工具栏 5 个 `TextButton` 放进 `horizontalScroll`，360dp 屏最右侧「歌单」被截半且无滚动提示；② 歌词区顶部 `OffsetChip` 三键总宽 144dp 挤压左侧 `"双语歌词（点击跳转）"`；③ 发现行与歌单头卡右侧各自塞了 3 个 `IconButton`（108–144dp），标题仅剩 7–8 个中文字符。 | ① 播放页次级工具栏改为 5 等分图标+微标签紧凑栏；② 歌词区左标题精简为 `"歌词"`，偏移胶囊紧凑排版；③ 发现行移除冗余 `▶`，歌单头卡收敛为 `▶` + `⌄/⌃`（`DEC-1`/`DEC-2`）。 |
| **BUG-14** | **下拉刷新空转** | `DiscoverScreen.kt:200-203, 606-612` | 搜索子 Tab 在 `searchQuery.isBlank()` 时仍启用 `PullToRefreshBox`，下拉无请求触发且刷新指示器无明确语义。 | 搜索空白态禁用下拉刷新（或仅在 `RECOMMEND`/`FAVORITES` 及非空 `SEARCH` 下响应下拉刷新）。 |

### 1.3 P2 级缺陷与一致性隐患（4 项）

| 编号 | 类别 | 源码位置 | 现象与根因分析 | 修复方案 |
| :--- | :--- | :--- | :--- | :--- |
| **BUG-15** | **按钮校验遗漏 & 残态** | `PlaylistsScreen.kt:842, 949, 990-995` | 新建歌单与重命名歌单对话框确认按钮未设置 `enabled = input.isNotBlank()`（空白时高亮可点但无反馈）；删除歌单时未清理 `expandedPlaylistId` 与 `multiSelectPlaylistId`。 | 确认按钮绑定 `enabled = input.isNotBlank()`；删除歌单时若命中当前展开/多选 ID 同步重置。 |
| **BUG-16** | **顶栏基线跳动 & 回顶缺失** | `LibraryScreen.kt:299`, `DiscoverScreen.kt:239`, `PlaylistsScreen.kt:155`, `SettingsScreen.kt:290`, `BiliWaveApp.kt:165` | 4 个主 Tab 顶部间距与标题栏高度不统一，横向滑切 `HorizontalPager` 时大标题上下跳动；`SettingsScreen` 未接 `settingsListState`，双点「设置」Tab 无法滚回顶部。 | 4 页全部接入共享 `BiliWaveTopBar` 统一高度与顶距；`BiliWaveApp` 补充 `settingsListState` 支持 4 个 Tab 全量双击回顶。 |
| **BUG-17** | **硬编码色值未随主题/动态取色** | `PlayerComponents.kt:1592, 1966, 2015`, `PlaylistsScreen.kt:1012`, `SettingsScreen.kt:327` | ① 左滑移除背景硬编码 `Color(0xFFD97706)`；② `ArtworkThumb`/`UserAvatar` 占位渐变硬编码全局常量 `BiliPink/BiliViolet/BiliCyan`，未随壁纸动态取色变化；③ 设置页已登录昵称整行染亮绿。 | 在 `BiliWaveExtendedColors` 新增 `accentWarning`；占位渐变改用 `palette.accent*`；设置页昵称改回 `onSurface` 仅大会员/状态用小徽标点缀。 |
| **BUG-18** | **歌单添加弹窗缺查重提示** | `AddToPlaylistDialog.kt:67-95` | 「加入歌单」弹窗不显示目标曲目是否已在某歌单内，易误重复点击。 | 弹窗新增可选 `existingTrackId: String? = null` 参数，已包含该曲目的歌单右侧展示柔和 `✓ 已在歌单` 标记。 |

---

## 2. 以曲库页为标杆的 Android 统一视觉与交互体系

为了消除各页面重复造轮子和样式漂移，提炼曲库页（Batch C3）已验证成功的 5 条设计法则，并沉淀为一套轻量级共享 UI 原语层 `android/.../ui/components/BiliWavePrimitives.kt`。

### 2.1 五大设计准则（跨页统一标尺）

1. **极简顶栏，基线齐平（`BiliWaveTopBar`）**：所有主 Tab 顶部统一 `10.dp` 顶距 + `min = 48.dp` 单行栏，左侧 `headlineMedium` 大标题 + 可选轻量计数胶囊，右侧最多 2–3 个图标按钮；移除大段解释性副标题与占宽的大号文字胶囊按钮。
2. **去框留白，柔面片分层**：
   - **普通内容行**（单曲、发现视频、歌单内曲目、队列条目、搜词候选）：一律采用**无边框通透行**，仅正在播放或选中态使用 `palette.activeHighlightFill` 柔底色高亮。
   - **容器卡片**（合集头卡、歌单头卡、设置分组卡、迷你播放器、空态卡片）：统一采用柔和轻面片（`collectionCardFill` + `0.6.dp` `collectionCardBorder`），分割线统一用 `palette.listDividerSubtle`，告别沉重的 `1.dp` 全屏硬框。
3. **语义色彩克制**：主标题恒定 `onSurface`，元数据恒定 `onSurfaceVariant` / `textMuted`；取消一切「整行/整昵称染绿」；状态仅以微型图标（12–15dp）或极小圆角微标点缀。
4. **滚动让位，视口优先**：筛选、排序、快速播放条全部改用紧凑胶囊（`RoundedCornerShape(999.dp)`）并放入 `LazyColumn` 顶部随内容滚动让位，把 75%–85% 屏幕空间还给核心内容流（方案估值）。
5. **交互模型一致**：
   - 底部操作抽屉统一为 **2 段式（封面信息头 + 4 宫格高频图标砖 + 紧凑次级列表 + 底部危险操作区）**；
   - 空态/错误态统一使用 **圆底柔色图标 + 简明主副文案 + 主/次操作按钮**；
   - 多选模式统一为 **顶栏多选头 + 底部固定浮动操作栏（`BiliWaveBatchBar`）**，滚动长列表随时可操作。

### 2.2 共享原语与跨页面架构图

```mermaid
flowchart TB
    subgraph THEME["主题令牌层 ui/theme/"]
        T1["Color.kt / Theme.kt<br/>• 柔和面片 surfaceCardFill / surfaceCardBorder (0.6dp)<br/>• listDividerSubtle / activeHighlightFill<br/>• 新增 accentWarning (亮/暗语义警告色)"]
    end

    subgraph PRIMITIVES["新增共享原语层 ui/components/BiliWavePrimitives.kt"]
        P1["BiliWaveTopBar<br/>极简单行顶栏 + 计数胶囊 + 多选顶栏"]
        P2["BiliWavePillChip / PillPlayButton<br/>紧凑轻胶囊筛选与播放按钮"]
        P3["SoftCardContainer<br/>0.6dp 柔边框分组/头卡容器"]
        P4["BiliWaveActionSheet & QuickActionTile<br/>统一 2 段式 4 宫格底部抽屉"]
        P5["BiliWaveEmptyState & BiliWaveBatchBar<br/>统一空态引导 + 底部固定多选操作栏"]
    end

    subgraph SCREENS["五大界面模块统一消费"]
        S1["LibraryScreen<br/>（标杆页：复用共享原语 + 修复 5 项遗留逻辑）"]
        S2["DiscoverScreen<br/>（极简顶栏 + 胶囊分段 + 滚动筛选 + 无边框行 + 在播高亮）"]
        S3["PlaylistsScreen<br/>（对齐合集头卡/控制条 + 无边框曲目行 + 底栏多选）"]
        S4["SettingsScreen<br/>（对齐柔面片与顶栏基线 + 取消昵称染绿 + 零黑话不变）"]
        S5["PlayerComponents<br/>（轻量化 MiniPlayer / 5等分工具栏 / 无框队列 + 性能修复）"]
    end

    THEME --> PRIMITIVES
    PRIMITIVES --> S1 & S2 & S3 & S4 & S5
```

---

## 3. 分页面详细优化方案

### 3.1 发现页（`DiscoverScreen.kt`）—— 对齐曲库标杆，首屏释放 >110dp

#### 改造前后布局对比

```text
【现状：顶部 5 层固定堆叠 ≈ 250–280dp】          【目标：顶栏 + 轻胶囊分段 ≈ 92dp，其余随列表滚动】
┌─────────────────────────────────────────┐       ┌─────────────────────────────────────────┐
│ 发现                                 ↻  │       │ 发现                                 ↻  │ ← 极简顶栏 (~48dp)
│ 优先音乐 UP、个人收藏夹与全站关键词搜索     │       │ ┌─────────┬───────────┬─────────┐         │
├──────────┬──────────┬───────────────────┤       │ │  推荐   │  收藏夹   │  搜索   │         │ ← 轻胶囊分段 (~38dp)
│   推荐   │  收藏夹  │       搜索        │       │ └─────────┴───────────┴─────────┘         │
├──────────┴──────────┴───────────────────┤       ├─────────────────────────────────────────┤
│ [精选UP] [为你推荐] [Hi-Res] [翻唱]      │       │ [精选UP] 为你推荐 Hi-Res 翻唱   ▶ 试听  ↻ │ ← 随列表滚动 (item 0)
│ [全部(2)] [VV音乐局] [JLRS] [+管理UP]    │       │ 全部(2)  VV音乐局  JLRS  +管理     ⇅最热  │ ← 随列表滚动 (item 1)
│ [最热] [最新]                            │       ├─────────────────────────────────────────┤
├─────────────────────────────────────────┤       │ ┌────┐                                  │
│ ╭─────────────────────────────────────╮ │       │ │封面│ 晴天（Hi-Res Live）        +  ⋮ │ ← 通透无边框行
│ │ [封面] 歌名被挤成7个字…     +  ▶  ⋮ │ │       │ └────┘ VV音乐局 · 04:29 · 12.3万         │   (点击即试听，去冗余▶)
│ ╰─────────────────────────────────────╯ │       │ ╭─────────────────────────────────────╮ │
│ ╭─────────────────────────────────────╮ │       │ │♫封面 稻香（试听中）               ✓  ⋮ │ ← 正在试听柔粉高亮
│ │ [封面] 又一个硬框卡片…      +  ▶  ⋮ │ │       │ │      JLRS · 03:43 · 8.1万             │
│ ╰─────────────────────────────────────╯ │       │ ╰─────────────────────────────────────╯ │
└─────────────────────────────────────────┘       └─────────────────────────────────────────┘
```

#### 细项改动清单
1. **顶栏与子 Tab 分段**：
   - 使用 `BiliWaveTopBar(title = "发现")`；右侧仅按子 Tab 放紧凑刷新图标（收藏夹态还可放快捷批量导入图标，搜索态不放无关图标）。
   - 用轻盈圆角分段容器（`Surface` 柔底 + 选中项 `primaryContainer` 药丸）替代传统 48dp 带横线 `TabRow`。
2. **三个子 Tab 各自减负**：
   - **推荐**：频道胶囊行（含右侧紧凑 `▶ 试听` 药丸 + `换一批` 圆图标）和 UP 筛选行（末尾集成紧凑 `⇅ 最热/最新` 单键切换胶囊，省掉一整行 Chip！）全部移入 `LazyColumn` 首部随列表滚动让位。
   - **收藏夹**：文件夹胶囊 + `▶ 试听全部` / `批量导入` 随列表滚动；进入批量导入模式后，顶部切为 `已选 N 首 · 全选本页 · 完成`，底部出现固定 `BiliWaveBatchBar`（内置「建同名歌单」轻开关 +「导入选中」按钮），且切走主 Tab 自动退出防锁 Pager（修复 BUG-04）。
   - **搜索**：采用与曲库一致的 `14dp` 圆角 `OutlinedTextField`（内置清空与搜索图标，去掉外侧多余的 `FilledTonalButton` 块，输入宽度增加 ~60dp）；BV 链接探测条改为 `SoftCardContainer`，点击「解析分 P 选集」**原地弹窗不跳 Tab**（修复 BUG-09）；搜索排序胶囊随列表滚动。
3. **无边框发现条目行（`BorderlessDiscoverRow`）**：
   - 去掉 `GlassCard` 外框；封面 `50dp` 圆角 `10dp`；点击整行即试听，**删除冗余的独立 `▶` 按钮**（`DEC-1`），右侧只保留 `+`/`✓`（`38dp`）与 `⋮`（`38dp`），标题显示宽度提升 ~35%（方案估值）。
   - 接入当前在播曲目判断（比对 `bvid` + `cid`），正在试听的行给 `activeHighlightFill` 柔底色 + 粉红歌名。
   - 副标题去除与标题 `精选 UP` 胶囊重复的 `item.tag` 字符串（修复 BUG-12）。
4. **2 段式发现抽屉 & 统一空态**：
   - 抽屉升级为「封面信息头 + 4 宫格高频砖（`立即试听` / `下一首` / `加入曲库` / `收藏`）+ 次级列表（`加入播放队列` / `加入歌单…` / `解析分 P 选集` / `浏览器打开原视频`）」。
   - 3 个子 Tab 独立 `LazyListState`（修复 BUG-05），空态/未登录/网络失败复用 `BiliWaveEmptyState`。

---

### 3.2 歌单页（`PlaylistsScreen.kt`）—— 与曲库合集无缝同源

```text
【新版歌单页线框示意】
┌─────────────────────────────────────────────┐
│ 歌单  4                                 ＋  │ ← 与曲库页同款极简顶栏
├─────────────────────────────────────────────┤
│ ╭─────────────────────────────────────────╮ │
│ │ [封面]  通勤听歌 · 播放中          ▶  ⌃ │ │ ← SoftCardContainer（0.6dp柔边，去第3个⋮按钮）
│ │         18 首曲目 · 默认：随机播放       │ │
│ ╰─────────────────────────────────────────╯ │
│   [ ▶ 顺序播放 ]  🔀    +队列  模式  ☑  ⋯ │ ← 对齐曲库合集展开控制条（紧凑无框）
│   ┌────┐                                    │
│   │封面│  晴天                            ⋮ │ ← 缩进 14dp 通透无边框曲目行
│   └────┘  ✓ 周杰伦 · 04:29               ♥  │   （补齐离线小勾、时长、收藏小红心）
│   ╭───────────────────────────────────────╮ │
│   │封面  稻香（正在播放）                ⋮ │ │ ← 正在播放柔粉微底色
│   │      ✓ 周杰伦 · 03:43                ♥ │ │
│   ╰───────────────────────────────────────╯ │
├─────────────────────────────────────────────┤
│ ╭─────────────────────────────────────────╮ │
│ │ [封面]  深夜助眠                   ▶  ⌄ │ │ ← 收起态歌单卡
│ │         12 首曲目 · 默认：播完停止       │ │
│ ╰─────────────────────────────────────────╯ │
└─────────────────────────────────────────────┘
```

#### 细项改动清单
1. **顶栏与空态**：接入 `BiliWaveTopBar(title = "歌单", countText = "${state.playlists.size}")` + 右侧 `+` 图标按钮；空态改用 `BiliWaveEmptyState` 并带「新建歌单」主按钮。
2. **歌单头卡对齐曲库合集卡**：使用 `SoftCardContainer`（`0.6dp` 轻边 + `collectionCardFill`）；右侧收敛为 `▶`（38dp）+ `⌄/⌃`（36dp）（`DEC-2`），长按头卡或展开控制条末尾 `⋯` 拉起歌单抽屉。
3. **展开控制条减负**：将 5 个大号带框按钮收敛为 1 行轻胶囊控制条（主按钮 `[▶ 顺序播放]` + 圆形 `🔀` + 轻图标 `加队列` / `默认模式` / `多选` / `⋯ 更多`）。
4. **歌单内曲目无边框通透行**：去掉 `GlassCard` 套框，缩进 `14dp`，展示 `44dp` 圆角封面 + 歌名 + 离线小勾 + `歌手 · 时长` + 收藏小红心 + `⋮`（保留右滑下一首、左滑移出歌单并撤销）。
5. **多选模式切固定底栏**：进入歌单多选时，顶部切为「已选 N 首 · 全选 · 完成」，底部固定展示 `BiliWaveBatchBar`（`加入队列` / `收藏` / `移出歌单`），长歌单滚动勾选不再丢操作栏。
6. **2 段式抽屉 & 校验修复**：
   - 歌单抽屉：4 宫格（`顺序播放` / `随机播放` / `加入队列` / `默认模式`）+ 次级列表（`重命名` / `多选整理` / `删除歌单`）。
   - 歌单内曲目抽屉：4 宫格（`下一首` / `加队列` / `收藏` / `加其他歌单`）+ 次级列表（`进入多选整理` / `移出本歌单`）。
   - 修复新建/重命名确认按钮空校验（`enabled = input.isNotBlank()`）与删歌单清理展开/多选残态（BUG-15）。

---

### 3.3 设置页（`SettingsScreen.kt`）—— 精细质感对齐与高危缺陷修复

1. **零退化红线**：完整保留现有 3 大分组（`播放与缓存` / `外观` / `数据与关于`）与全部 `SettingsCopy` 一级可读中文文案，保证 `SettingsUxTest` 原封不动 100% 通过。
2. **视觉细节对齐曲库标杆**：
   - 顶栏接入 `BiliWaveTopBar(title = SettingsCopy.PAGE_TITLE)`，消除跨 Tab 滑动时的标题基线跳动；传入 `settingsListState` 支持双点底部「设置」Tab 回到顶部（BUG-16）。
   - 账号摘要卡与 3 个分组卡改用 `SoftCardContainer`（`0.6dp` 柔边框）与 `palette.listDividerSubtle` 分割线，统一全 App 卡片质感。
   - **取消已登录用户名整行染绿**（`L327, L504`）：用户名改用 `colorScheme.onSurface`（清晰稳重），在名字旁或副标题处用柔和微型胶囊点缀已登录/大会员状态（如 `大会员`），与曲库页消除整行染绿的审美一致（BUG-17）。
3. **高危隐患修复**：
   - `showExportImportDialog` 中的 `editableJson` 与 `showCookieDialog` 中的 3 个输入框由 `rememberSaveable` 改为 `remember`（修复 BUG-01），并在 JSON 文本弹窗补充「一键复制」辅助按钮。

---

### 3.4 播放系统与通用弹窗（`PlayerComponents.kt` / `BiliWaveApp.kt` / `AddToPlaylistDialog.kt`）

1. **MiniPlayerBar（迷你播放条）**：
   - 容器改用 `0.6dp` 轻边框柔面片（`glassFillStrong` + `collectionCardBorder`），底部 2.5dp 进度条内嵌裁切更利落；
   - 修复轻点微动被拖拽监听器吞掉的手势冲突（BUG-10）；
   - 右侧 3 个按钮收紧至 `40dp`，释放标题空间。
2. **FullNowPlayingSheet（全屏播放页）**：
   - 顶部居中展示「音质胶囊」与可选轻量「队列来源微标」（如 `合集：三体全集` / `歌单：通勤听歌`，点击直达队列）；
   - 歌词容器去除 `1dp` 粗描边，改用柔和通透面片 `collectionCardFill` + `0.5dp` 轻边；顶栏左侧文字精简为 `"歌词"`，右侧偏移三键紧凑排布消除窄屏挤压（BUG-13）；
   - 次级工具栏改为 **5 等分无横向滚动紧凑栏**（倍速 / 定时 / 歌词 / 裁剪 / 歌单，每项垂直排「图标 18dp + 微字 11sp」，360dp 屏全貌可见，试听曲目无裁剪时自然 4 等分）（`DEC-3`）；
   - 统一封装手势方向锁（封面区左右切歌与整页上区下滑收起互不打架，下滑时附加轻微圆角与渐隐反馈）；
   - **性能闭环**：从 `PlaybackController` 拆分独立 `sleepTimerState: StateFlow<SleepTimerState>`，仅在定时关闭徽标内部订阅，根除每秒全 App 重组（BUG-02）；
   - `LyricsManagerDialog` 搜索结果改用无边框轻量行（去掉 `GlassCard` 套框）。
3. **PlaybackQueueBottomSheet（播放队列抽屉）**：
   - 队列行改用无边框通透行（当前播放行给 `activeHighlightFill` 柔粉底色），彻底与曲库风格统一；
   - 修复左滑移出 + 撤销复原卡住 Bug，改用 `confirmValueChange` 返回 `false` 与稳定键 `item.id`（BUG-07）。
4. **通用壳层与弹窗**：
   - `BiliWaveApp` 动态计算 `toastBottomPadding`，多选底栏出现时自动抬升避免遮挡（BUG-11）；
   - `NavigationBar` 顶部增加 `0.5dp` `palette.listDividerSubtle` 极淡分割线，提升浅色模式底栏层次；
   - `AddToPlaylistDialog` 增加已包含状态标记（BUG-18）；
   - `ArtworkThumb` / `UserAvatar` 占位渐变改用 `palette.accent*`，兼容壁纸动态取色（BUG-17）。

---

### 3.5 曲库页遗留逻辑补齐（`LibraryScreen.kt` / `BiliWaveViewModel.kt`）

在保留曲库页全部已验收视觉与功能的前提下，一并补齐本次审计发现的 5 项逻辑缺口：
1. 曲库页复用新抽离的 `BiliWavePrimitives`（消除重复私有组件，代码更瘦身）；
2. 搜索命中自动展开的合集支持手动点击 `⌃` 收起（修复 BUG-08）；
3. 「播放全部 / 随机播放 / 单曲播放」严格对齐 `LibraryCollectionGrouper.buildEntries(...)` 顺序（修复 BUG-06）；
4. `deleteCollection` 补齐关联音频缓存文件清理，删除单曲同步清理长音频断点（修复 BUG-03）；
5. 筛选态（收藏/已缓存）合集副标题精准显示 `已筛选 M / 共 N 集`（修复 BUG-12）；章节拆分完成后留在曲库页并自动展开新章节合集（修复 BUG-09，`DEC-4`）。

---

## 4. 待确认的关键设计决策（DEC-1 ~ DEC-4）

在正式动手改代码前，请确认以下 4 项交互取舍（如无特殊偏好，可直接回复「按推荐方案执行」）：

| 编号 | 决策点 | 推荐方案 | 备选方案 |
| :--- | :--- | :--- | :--- |
| **`DEC-1`** | **发现页顶栏减负与列表行按钮** | **（推荐）极简顶栏 + 轻胶囊分段 + 筛选条随列表滚动 + 移除列表行冗余 `▶` 按钮**（点整行即试听，右侧仅留 `+`/`✓` 与 `⋮`，大幅增加歌名可视宽度与首屏内容量） | 保留传统 `TabRow` 与行内独立 `▶` 按钮，仅去掉卡片边框 |
| **`DEC-2`** | **歌单头卡右侧操作图标** | **（推荐）对齐曲库合集卡，仅保留 `▶` + `⌄/⌃`**（长按头卡或展开控制条 `⋯` 进入歌单管理抽屉），大幅缓解歌单名挤压 | 保留头卡右侧 3 个图标（`▶` + `⌄` + `⋮`） |
| **`DEC-3`** | **全屏播放页次级工具栏形态** | **（推荐）5 等分免横向滚动图标+微标签栏**（倍速 / 定时 / 歌词 / 裁剪 / 歌单在任意屏宽下全部一眼可见） | 保留横向滚动文字按钮行，仅在右侧加渐变遮罩提示可滚动 |
| **`DEC-4`** | **曲库「按章节拆分为合集」完成后的页面停留** | **（推荐）留在曲库页并自动展开新生成的章节合集**（后台依然兼容创建同名歌单，Toast 提示「已拆出 N 集章节合集」），符合按钮文案预期 | 维持旧行为：拆分成功后自动跳转到「歌单」Tab |

---

## 5. 分批实施路线图与行为级验收门禁

方案确认后，拆分为 **5 个独立小批次（Batch A1 ~ A5）** 串行推进；每批实施完毕并通过独立验收门禁后再进入下一批。所有批次均局限于 `android/`，**不触碰 Rust / FFI / Windows 代码**。

### Batch A1：底层 Bug 修复、性能隔离与共享 UI 原语沉淀（无感底座）

- **涉及文件**：
  - `android/.../ui/theme/Color.kt` & `Theme.kt`（新增 `accentWarning`、`surfaceCardFill` / `surfaceCardBorder` 语义别名）
  - 新增 `android/.../ui/components/BiliWavePrimitives.kt`（`BiliWaveTopBar`、`BiliWavePillChip`、`SoftCardContainer`、`BiliWaveActionSheet` / `DrawerQuickActionTile`、`BiliWaveEmptyState`、`BiliWaveBatchBar`）
  - `android/.../playback/PlaybackController.kt`（拆分独立 `sleepTimerState: StateFlow<SleepTimerState>` 修复 BUG-02）
  - `android/.../ui/BiliWaveViewModel.kt`（修复 BUG-03 合集删缓存与断点清理、BUG-04 切 Tab 退出收藏夹多选、BUG-06 曲库队列与合集顺序对齐、BUG-09 发现解析不跳 Tab & 拆章停留曲库）
  - `android/.../ui/screens/LibraryScreen.kt`（复用共享原语、修复 BUG-08 搜索自动展开可收起、BUG-12 筛选态显示 `已筛选 M / 共 N 集`）
- **行为级验收门禁**：
  1. 新增/补充 JVM 单测覆盖：`sleepTimerState` 独立更新不触发 `PlaybackUiState` 发射、`deleteCollection` 触发关联缓存清理、`playVisibleLibraryTracks` 按合集排序顺序一致、切主 Tab 自动重置 `favSelectionMode`、`openImportResolverFromDiscover` 不篡改 `selectedTab`。
  2. `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿 0 错误。

### Batch A2：发现页（`DiscoverScreen`）风格统一与独立滚动重构

- **涉及文件**：
  - `android/.../ui/screens/DiscoverScreen.kt`
  - `android/.../ui/BiliWaveApp.kt`（传入 3 个独立子 Tab `LazyListState`、当前在播曲目 `currentPlayingTrack`、动态多选底栏状态）
- **核心改动**：极简顶栏 + 轻胶囊分段 + 筛选/UP/排序胶囊随列表滚动 + 无边框发现行（去冗余 `▶`、补在播高亮、副标题去重）+ 2 段式抽屉 + 收藏夹固定底栏多选 + 搜索空态禁用无效下拉刷新（修复 BUG-05、BUG-12、BUG-13、BUG-14）。
- **行为级验收门禁**：
  1. 补充 JVM 单测验证发现页在播匹配逻辑与副标题标签去重逻辑；`DiscoverBatchI2Test`、`GestureInteractionBatchI3Test` 全量回归通过。
  2. `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿 0 错误。

### Batch A3：歌单页（`PlaylistsScreen`）与通用「加入歌单」弹窗对齐曲库标杆

- **涉及文件**：
  - `android/.../ui/screens/PlaylistsScreen.kt`
  - `android/.../ui/components/AddToPlaylistDialog.kt`
  - `android/.../ui/BiliWaveApp.kt`（传递 `cachedTrackKeys` / 收藏回调 / 多选底栏避让）
- **核心改动**：极简顶栏 + 统一空态 + `SoftCardContainer` 头卡（精简右侧为 `▶` + `⌄/⌃`）+ 紧凑展开控制条 + 缩进无边框曲目行（补齐时长/缓存/收藏）+ 固定底部多选栏 + 2 段式歌单/曲目抽屉 + 修复空名校验与删歌单残态（BUG-15）+ 弹窗查重提示（BUG-18）。
- **行为级验收门禁**：
  1. 补充 JVM 单测验证歌单删后状态清理与弹窗查重判断；`ManagementBatchI4Test` 全量通过。
  2. `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿 0 错误。

### Batch A4：设置页（`SettingsScreen`）质感微调与高危状态隐患修复

- **涉及文件**：
  - `android/.../ui/screens/SettingsScreen.kt`
  - `android/.../ui/BiliWaveApp.kt`（传入 `settingsListState` 支持双点设置 Tab 回到顶部）
- **核心改动**：顶栏接入 `BiliWaveTopBar` 基线对齐；卡片统一 `SoftCardContainer`（`0.6dp` 柔边）；取消已登录昵称整行染绿改用 `onSurface` + 柔微标；JSON 导出框与 Cookie 输入框由 `rememberSaveable` 改为 `remember`（彻底消除 BUG-01 崩溃与凭据进 Bundle 隐患）。
- **行为级验收门禁**：
  1. `SettingsUxTest` 100% 零修改通过（一级零黑话、MIT 署名与缓存策略红线不动摇）。
  2. `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿 0 错误。

### Batch A5：播放系统（`PlayerComponents`）、壳层导航与全量集成验收

- **涉及文件**：
  - `android/.../ui/components/PlayerComponents.kt`
  - `android/.../ui/BiliWaveApp.kt`
- **核心改动**：
  - `MiniPlayerBar` 柔边框轻量化 + 修复触控阈值防吞点击（BUG-10）；
  - `FullNowPlayingSheet` 接入独立 `sleepTimerState`、5 等分免滚次级工具栏、去硬框歌词区与窄屏偏移条优化、队列来源微标、方向锁手势优化、`LyricsManagerDialog` 轻量化；
  - `PlaybackQueueBottomSheet` 无边框行 + 修复左滑撤销状态错乱（BUG-07）；
  - `BiliWaveApp` 动态 Toast 多选底栏避让（BUG-11）+ `NavigationBar` 极淡顶线 + `ArtworkThumb`/`UserAvatar` 响应动态取色（BUG-17）。
- **行为级验收门禁**：
  1. 新增/回归 `PlaybackControllerTest`、`PlaybackQueueTest`、`BiliImageHeadersAndThemeTest`、`ToastBannerPolicyTest` 全部通过。
  2. 执行完整门禁：`cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` + `.\scripts\check_versions.ps1`。
  3. 视觉核查：如接入 Android 模拟器/真机则逐页截屏核验亮/暗色 + 360dp 窄屏效果；无设备则明确标注渲染待真机实测项。
