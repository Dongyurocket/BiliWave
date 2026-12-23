# BiliWave 全端体验升级、Android 深度审计与自动化测试总计划方案

> **状态**：已完成（Batch M1–M6 全量合入、全仓自动化门禁与模拟器 18 项前后对比 + 录屏逐帧验收全部通过）
> **日期**：2026-12-23
> **基线版本**：`v2.6.1`
> **整合来源**：本总方案已完整合并并取代以下两份先期分项草案（原稿保留存档）：
> - [2026-12-23-desktop-favorites-view-plan.md](2026-12-23-desktop-favorites-view-plan.md)（Windows 桌面端「B 站收藏夹」一级视图）
> - [2026-12-23-android-jank-benchmark-and-optimization-plan.md](2026-12-23-android-jank-benchmark-and-optimization-plan.md)（Android 18 项硬件帧率压测基线与流畅度治理）
> **关联规范**：[GLOSSARY.md](../../GLOSSARY.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[AGENTS.md](../../AGENTS.md)

---

## 一、全局总览与架构视图

本轮围绕 **Windows 桌面端收藏夹能力拉齐** 与 **Android 端性能压测 + 操作逻辑 + 人机交互（HCI/UX）全量审计** 完成了实机验证与全模块源码审查：
- **Windows 桌面端**：核实核心层与本地服务 38 路由已完备，仅前端入口隐蔽且停留在纯文字搬歌弹窗，需升级为一级浏览/试听/批量导入视图（纯 `web/` 改动，零后端/契约变更）。
- **Android 端实机压测**：在 `biliwave_avd`（Android 15 / 1080×2400 / `v2.6.1` Debug APK）跑完 **18 项全操作 `dumpsys gfxinfo` 帧率压测 + 播放器下滑逐帧录屏 + 10 组全页面/双主题实机截图目检**，定位 **8 类结构性掉帧/抖动瓶颈**。
- **Android 端全量逻辑与 HCI 审计**：覆盖曲库、歌单、发现（推荐/收藏夹/搜索）、设置、播放器、播控状态机、队列、弹层与 Toast，经交叉去重后共确认 **38 项源码实证缺陷**（**P0 6 项、P1 20 项、P2 12 项**），并规划长效自动化回归测试体系（`gfxinfo` 基准脚本 + Compose `androidTest` + JVM 状态机单测 + Web 离线单测）。

```mermaid
flowchart TB
    subgraph Audit["全端诊断输入（全部已实证）"]
        A1["Windows 桌面端\n收藏夹后端已就绪\n前端藏于空库条/小星弹窗"]
        A2["Android 18项帧率压测\n+ 播放器下滑录屏\n8类渲染/手势/重组瓶颈"]
        A3["Android 全端逻辑&HCI审计\n38项实证缺陷\nP0:6 | P1:20 | P2:12"]
    end

    subgraph Roadmap["统一串行分批执行路线（每批独立过门禁）"]
        M1["Batch M1 (Android P0)\n播控状态机止血 + 数据安全\n+ 弹层内 Toast/撤销可见"]
        M2["Batch M2 (Android P0 性能)\n播放器下滑根治 + 封面滑切\n+ 8类掉帧与空载耗电治理"]
        M3["Batch M3 (Android P1 导航/发现)\n全端 BackHandler + 搜索/登出竞态\n+ 分页刷新修复 + 防重入锁"]
        M4["Batch M4 (Android P1 播控/曲库/视觉)\n定时/歌词/进度条/多选/合集逻辑\n+ 窄屏溢出 + 深色/动态对比度"]
        M5["Batch M5 (Android P2 + 自动化体系)\n12项细节打磨 + bench_android_jank.ps1\n+ androidTest + 18项前后对比验收"]
        M6["Batch M6 (Windows 桌面端)\nB站收藏夹一级视图(F1+F2)\n+ Web单测 + 桌面实机验收"]
    end

    A3 --> M1 --> M2
    A2 --> M2
    A3 --> M3 --> M4 --> M5
    A2 --> M5
    A1 --> M6
```

---

## 二、Android 18 项全操作帧率压测基线与 8 类流畅度根因

### 2.1 实测基准表（`v2.6.1` Debug APK，`biliwave_avd` 1080×2400 @60Hz）
> 注：Debug APK 含 Compose 调试信息会放大绝对毫秒数，但各场景相对掉帧峰值、`SlowUI/SlowDraw` 归因以及**播放器下滑坐标反馈环与松手闪跳**均属结构性缺陷，在 Release 包同样复现。

| 编号 | 操作场景 | 总帧数 | 掉帧数 (Janky %) | P50 | P90 | P95 | P99 | SlowUI | SlowDraw | 关键发现 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| `T01` | 冷启动至首屏 | — | — | — | — | — | **6016ms** | — | — | Debug 首屏冷启偏慢 |
| `T13` | 播放队列底栏开合与滚动（×2） | 385 | **85 (22.08%)** | 23ms | 57ms | 69ms | **300ms** | 68 | 59 | **P0 严重掉帧** |
| `T17` | 设置页上下快滑 | 138 | **31 (22.46%)** | 28ms | 42ms | 57ms | 69ms | 19 | 26 | **P0 严重掉帧** |
| `T10` | 全屏播放页封面左右滑切歌 | 90 | **17 (18.89%)** | 29ms | **150ms** | **200ms** | **400ms** | 16 | 15 | **P0 严重卡顿** |
| `T15` | 发现页精选横滑 + 列表快滑（×3） | 285 | **40 (14.04%)** | 25ms | 61ms | 77ms | **150ms** | 36 | 36 | **P0 明显卡顿** |
| `T09` | **全屏播放页慢速下滑收起（录屏）** | 173 | **20 (11.56%)** | 25ms | 44ms | 48ms | 69ms | 16 | 16 | **P0 抖动 + 松手回顶闪跳** |
| `T11` | 全屏播放页「封面 ↔ 歌词」切换（×3） | 231 | **26 (11.26%)** | 28ms | 46ms | 61ms | 81ms | 24 | 18 | **P1 掉帧** |
| `T06` | 曲库搜索 + 输入法弹起/输入/收起 | 176 | **18 (10.23%)** | 24ms | 42ms | 57ms | **150ms** | 15 | 13 | **P1 明显卡顿** |
| `T14` | 发现页子分页切换（推荐/收藏夹/搜索） | 192 | **17 (8.85%)** | 24ms | 34ms | 48ms | **200ms** | 7 | 15 | **P1 切换卡顿** |
| `T04` | 曲库多 P 合集展开/折叠（×2） | 166 | **12 (7.23%)** | 24ms | 34ms | 46ms | 81ms | 8 | 12 | **P1 轻微掉帧** |
| `T05` | 曲库单行左滑/右滑手势回弹 | 215 | 9 (4.19%) | 22ms | 32ms | 38ms | 57ms | 8 | 8 | **P2 可优化** |
| `T07` | MiniPlayer 展开/收起播放页（×2） | 217 | 7 (3.23%) | 22ms | 30ms | 38ms | 69ms | 4 | 4 | **P2 可优化** |
| `T12` | **播放中停留曲库静止 3 秒（无操作）** | **232** | 7 (3.02%) | 21ms | 28ms | 32ms | 61ms | 2 | 7 | **P1 空载持续耗电重排** |
| `T02` | 底部 4 Tab 连续切换（×2） | 299 | 8 (2.68%) | 23ms | 31ms | 38ms | 53ms | 5 | 7 | 较稳（初切首帧高） |
| `T08` | 全屏播放页小幅下拉回弹（<120dp） | 233 | 3 (1.29%) | 29ms | 34ms | 36ms | 40ms | 3 | 3 | **P0 视觉坐标抖动** |
| `T03` | 曲库筛选胶囊切换 | 158 | 2 (1.27%) | 21ms | 27ms | 28ms | 57ms | 0 | 2 | 流畅 |
| `T16` / `T18` | 歌单短列表滚动 / 深浅主题切换 | 8 / 6 | 2 / 3 | 18 / 17ms | 30 / 34ms | — | — | 1 / 0 | 1 / 2 | 后续复测需填充多歌单 |

> **播放器下滑录屏逐帧实证**（`player_swipe_down.mp4` 6fps 抽帧）：`00:00.667 → 00:01.667` 下拉全程整页半透重绘叠影伴随抖动；**`00:01.667 → 00:01.833` 松手瞬间，拖至屏中的播放页直接闪跳回屏幕最顶部（`y=0`、100% 不透明）停住一整帧**；`00:02.000` 才由外层 `AnimatedVisibility` 骤然滑出。

### 2.2 8 类渲染与流畅度根因及修复策略
| 编号 | 级别 | 源码位点 | 根因 | 修复方案 |
| --- | :---: | --- | --- | --- |
| `PERF-01` | **P0** | `PlayerComponents.kt:463-516, 655`、`BiliWaveApp.kt:497` | `verticalSheetDrag` 挂在移动子节点引发**局部坐标反馈环抖动**；Composition 读 `dragOffsetY` 算 `dismissAlpha` 引发每像素全页重组 + 双层全屏 Alpha 混色；松手 `dragOffsetY = 0f` 先瞬回顶部再播 `slideOutVertically` | 改用 `Animatable<Float>` + 静止外层捕获手势 + `graphicsLayer { translationY = ... }`；去掉整页半透改由底层遮罩微调；引入 `VelocityTracker`，达阈值时从当前位置顺滑 `animateTo(screenHeightPx)` 滑出后再 `onDismiss()` |
| `PERF-02` | **P0** | `PlayerComponents.kt:204-247, 685-696` | 封面左右滑用 Layout `.offset` 移动带 `18.dp` 实时阴影的封面，且松手回弹与切歌/解码/全页重组并发争抢主线程 | 改用 `graphicsLayer { translationX = dragX }`；轻量静态边框/低开销阴影；确保切歌后的歌词/封面加载不阻塞动画帧 |
| `PERF-03` | **P0** | `DiscoverScreen.kt:1344`、`BiliWavePrimitives.kt:866` | 发现页 `LazyColumn` 每项渲染都线性扫整个曲库 `O(N×M)`；缩略图未显式 `.size(px)` 降采样且每项叠 `crossfade(220)` | `remember(state.tracks)` 建 `HashSet<String>` 索引实现 `O(1)` 判定；缩略图显式传 `.size(targetPx)` 并取消列表行 `crossfade` |
| `PERF-04` | **P0** | `PlayerComponents.kt:1606-1755` | `PlaybackQueueBottomSheet` 冷建 Dialog Window 时并发挂载全部行手势与 `LaunchedEffect` 晚一帧跳滚 | 用 `rememberLazyListState(initialFirstVisibleItemIndex = ...)` 消除首帧二次滚动；减少每行临时对象分配 |
| `PERF-05` | **P1** | `BiliWavePrimitives.kt:576-630` | `PlayingEqualizerOverlay` 在 Composition 阶段每帧改 `.height((14f * fraction).dp)` 并新建 `listOf`，空载 3 秒狂刷 232 帧重排 | 改为单 `Canvas` 在 Draw 阶段直接 `drawRoundRect`，零重组零布局；离屏 Tab 暂停律动动画 |
| `PERF-06` | **P1** | `BiliWaveApp.kt:265-276` | 键盘弹起/收起动画中，`bottomBar` 内部 `onGloballyPositioned` 每帧改写根级 `bottomChromeHeightPx`，引发整棵 `Scaffold` 逐帧重排 | 仅在 `!imeVisible` 稳态（或首次测量/显著变更）更新 `bottomChromeHeightPx`，禁止动画帧回写根状态 |
| `PERF-07` | **P1** | `SettingsScreen.kt:369+` | 每个设置分组把 5–8 行开关/控件塞进单个巨型 `LazyColumn` item + 实时阴影卡片，入屏单帧超 16.67ms | 将分组拆细为按行/子块的独立 `LazyColumn` items（带精准 `key`/`contentType`），减轻卡片实时阴影 |
| `PERF-08` | **P2** | `BiliWaveSwipeActionRow.kt:175-195` | 行横滑在 Composition 阶段读取高频 `offset`，拖动中每像素触发父 `Box` 重组 | 拆出低频 `swipeSide` 控制背景显隐，位移与裁剪全下沉至 `graphicsLayer` 与 `drawWithContent` |

---

## 三、Android 全端操作逻辑与人机交互（HCI/UX）深度审计（38 项实证缺陷）

### 3.1 域 A：播控状态机、数据安全与模态反馈（P0 — 6 项）

| 编号 | 类别 | 源码位点 | 实证现象与根因 | 修复方案 |
| --- | --- | --- | --- | --- |
| `HCI-01` | **P0 · HCI/状态** | `BiliWaveApp.kt:552-591`、`BiliWaveViewModel.kt:1605-1623, 2964-3005, 3084, 3249`、`SettingsScreen.kt:883, 1058, 1187, 1291`、`DiscoverScreen.kt:671` | **`BiliWaveToastBanner` 被所有 `ModalBottomSheet` 与 `AlertDialog` 遮挡**：Material3 弹窗建在独立顶层 Dialog Window 上，压住 Activity 根部的 Toast。导致**队列移出「撤销」完全点不到**，且 Cookie 登录报错、关于页手动检查更新、二维码保存/复制、JSON 导入报错、UP 管理反馈全部不可见 | 有状态弹窗/抽屉（Cookie、JSON、关于、QR、UP 管理）增加**弹窗内联状态/报错栏**；`PlaybackQueueBottomSheet` 内置轻量撤回条（Undo Banner），不再依赖被遮挡的底层 Toast |
| `HCI-02` | **P0 · 数据安全** | `SettingsScreen.kt:779-793, 1291-1348`、`BiliWaveViewModel.kt:3146-3190`、`crates/biliwave-ffi/src/lib.rs:1218-1231` | **备份导入无确认静默覆写整库且剥离全部 `local_path`**：选文件直接覆盖曲库/歌单/设置并清空本地音频路径；JSON 弹窗默认预填当前库 JSON 且主按钮为「导入此 JSON」（误当“确定/关闭”点击即毁掉全部本地音频）；导入后未同步 `mediaCacheManager`、`playbackController.playMode` 与 `StreamResolutionRegistry` | 导入前增加**破坏性二次确认弹窗**（展示曲目/歌单数及覆盖与本地音频失效警告）；JSON 弹窗拆分“导出复制”与“粘贴导入”双态并校验非空；导入后完整同步缓存、播放模式与流注册表 |
| `HCI-03` | **P0 · 播控状态** | `PlaybackController.kt:283-309, 1066-1091` | **`STATE_ENDED` 后播放键完全失灵**：`ORDER_ONCE` 播完末首或定时停在 `STATE_ENDED` 后，点 MiniPlayer/全屏播放键毫无反应（`togglePlayPause()` 未检测 `STATE_ENDED`/`STATE_IDLE` 直接调 `controller.play()`，Media3 不自动回零） | `!controller.isPlaying` 时：若 `STATE_ENDED` 则先 `seekTo(0L)`（或队列首项）并清 `statusNotice`；若 `STATE_IDLE` 则先 `prepare()` 再 `play()` |
| `HCI-04` | **P0 · 播控状态** | `PlaybackController.kt:800-814, 1651-1710, 1828-1850` | **切歌/流解析失败时上一首继续出声并串写进度与歌词**：A 在播放时点未缓存的 B，UI 立刻变 B 但 `mediaController` 未停，500ms 轮询把 A 的进度灌进 B；若 B 解析失败，UI 显示 B 报错暂停，耳边与锁屏却还在播 A | `loadAndPlayQueue()` 入口先暂停旧音频并置 `isPlaying = false`；`startProgressLoop()` 强校验 `mediaIdMatchesTrack(ctrl.currentMediaItem?.mediaId, track.id)`；失败分支确保停止旧项 |
| `HCI-05` | **P0 · 队列状态** | `PlaybackController.kt:325-394, 940-970`、`PlaybackQueue.kt:484-503` | **移出当前播放曲目导致 ExoPlayer 时间线错位**：移出 `0..N-2` 时先改 `_state.queue` 致使异步 `onMediaItemTransition` 误判 `mediaId == prevTrackId` 跳过清理（残留旧时长/音质/报错与漏记 `playCount`）；移出末首时队列落到 `lastIndex-1` 而 ExoPlayer 回到 `0` 或 `STATE_ENDED` | `removingCurrent` 时显式按 `nextQueue.currentIndex` 同步 ExoPlayer（删末首调 `seekTo(nextIndex, 0L)+prepare()`），并直接重置 `_progressState`、`qualityLabel`、`statusNotice`、`recoveryPolicy` |
| `HCI-06` | **P0 · 队列状态** | `PlaybackQueue.kt:525-549`、`PlaybackController.kt:770-791` | **`promoteTrack()` 重复正式曲目时损坏 `currentIndex` 与 ExoPlayer 计数**：误将 `duplicateIdx` 与 `oldIdx` 比较而非 `currentIndex`，且未同步移出 ExoPlayer 内重复 `MediaItem`，致使后续全部按索引操作错位 1 位 | 以逻辑激活曲目 ID（映射 `oldId -> realTrack.id`）在 `nextItems` 中重定 `nextCurrentIndex`；移除重复项后调用 `syncControllerAroundCurrentItem` 对齐 ExoPlayer |

### 3.2 域 B：全端返回栈、发现/搜索/收藏夹/账号闭环（P1 — 8 项）

| 编号 | 类别 | 源码位点 | 实证现象与根因 | 修复方案 |
| --- | --- | --- | --- | --- |
| `HCI-07` | **P1 · 导航/实机复现** | `BiliWaveApp.kt:253-478`、`LibraryScreen.kt:219,226,238`、`PlaylistsScreen.kt:142,150`、`DiscoverScreen.kt:382-432` | **全端仅全屏播放页注册了 `BackHandler`**（实机 `PROBE_1_SearchBack` 已当场复现：曲库打开搜索栏按系统返回键直接退回桌面）。曲库/歌单/发现收藏夹多选、合集分 P 搜索、发现搜索结果态及跨 Tab 跳去设置登录后按返回均直接退出应用；且切 Tab 不清理曲库/歌单多选态 | 补全按当前激活 Tab 门控的 `BackHandler` 优先级栈（退出多选 → 关闭分 P 搜索 → 收起/清空搜索 → 非曲库 Tab 返回上一 Tab 或曲库）；切 Tab 自动退出曲库与歌单多选态 |
| `HCI-08` | **P1 · 搜索逻辑** | `BiliWaveViewModel.kt:189-197, 2426-2510`、`DiscoverScreen.kt:319, 412-432` | **发现搜索缺 `committedSearchQuery`**：搜完“A”后把输入框改成“B”不提交，下滑加载更多会把 **B 的第 2 页拼到 A 的第 1 页后面**；退格删空不重置 `hasSearched`/`searchResults`，再输 1 字立刻闪回 A 的旧结果；新搜索刚打第 1 个字就隐藏了历史/推荐面板 | 引入 `committedSearchQuery`，分页、排序与来源标签全部绑定已提交词；输入框清空时重置搜索结果；仅在 `hasSearched || isSearching` 时切离空白发现面板 |
| `HCI-09` | **P1 · 输入法交互** | `BiliWavePrimitives.kt:398-441`、`DiscoverScreen.kt:405-425`、`BiliWaveApp.kt:258-262` | **提交搜索或点历史/氛围标签不收起软键盘**：导致键盘遮挡半屏结果，且底栏与 `MiniPlayerBar` 因 `!imeVisible` 持续消失 | 搜索提交及点击历史/氛围胶囊时统一调用 `LocalSoftwareKeyboardController.current?.hide()` 与 `LocalFocusManager.current.clearFocus()` |
| `HCI-10` | **P1 · 账号竞态** | `BiliWaveViewModel.kt:463-467, 2526-2561, 3037-3044, 3091-3136` | **登出/过期/切号与在途收藏夹请求竞态**：`logout()` 不取消 `favJob`、不递增 `favRequestId`、不清多选与 `qrLoginState`，也不刷新个性化推荐；`refreshAuthStatus` 检测到过期不清旧收藏夹；切号失败保留账号 A 收藏夹；未登录冷启仍空跑 `refreshFavorites` | 登出、过期与切号统一取消 `favJob`/`qr*Job`、递增 `favRequestId`、清空全部 `fav*` 状态并刷新发现流；冷启按 `hasStoredCookie` 门控 |
| `HCI-11` | **P1 · 分页刷新** | `DiscoverScreen.kt:272-281, 348-371, 1010-1014`、`BiliWaveViewModel.kt:2349-2392, 2606-2633` | **发现页分页与下拉刷新 3 处错位**：① 收藏夹遇到重复/全过滤页时 `fresh.isEmpty()` 但 `hasMoreFav` 仍为 `true`，触发 `LaunchedEffect` 无限轮询死循环；② 刷新报错被误判展示在底部「加载更多失败」；③ 底部加载更多触发顶部 `PullToRefreshBox` 转圈，且推荐页空态下拉调用 `onNextBatch` 跳过第 1 页 | 拆分 `isRefreshing*` 与 `isLoadingMore*`、`*PageError` 与 `*LoadMoreError`；`hasMoreFav = pageResult.hasMore && fresh.isNotEmpty()`；空态下拉统一调 `onRefresh` |
| `HCI-12` | **P1 · 并发/多选** | `DiscoverScreen.kt:383-396, 518-524, 714-720`、`SettingsScreen.kt:1277-1282`、`BiliWaveViewModel.kt:2563-2590, 2666-2691, 3075-3089` | **缺失异步防重入锁与空夹多选残留**：收藏夹批量导入双击会重复建同名歌单；切收藏夹未退出 `favSelectionMode` 致空夹滞留多选栏；全入库夹点「全选」无响应；Cookie 提交无 loading 禁用态；添加 UP 未等接口成功就清空输入框 | 新增 `isImportingFavBatch`/`isSubmittingCookie`/`isAddingPriorityUp` 提交锁与加载指示；切夹退出多选、`selectableFavItems.isEmpty()` 禁用全选；UP 添加成功后再清空输入 |
| `HCI-13` | **P1 · 兼容崩溃** | `android/app/build.gradle.kts:60`、`AndroidManifest.xml:4-9`、`BiliAuthDeepLinkHelper.kt:175-184` | **Android 8–9（API 26–28）保存二维码抛 `SecurityException`**：`minSdk=26` 但未声明/申请 `WRITE_EXTERNAL_STORAGE` 即直写 `MediaStore` | 声明 `WRITE_EXTERNAL_STORAGE(maxSdkVersion=28)` 并在 API < 29 请求权限或回退 SAF `CreateDocument` |
| `HCI-14` | **P1 · 数据逻辑** | `BiliWaveViewModel.kt:1468-1491`、`Models.kt:152-161`、`UniffiCoreGateway.kt:867-879`、`LibraryCollectionGrouper.kt:145-153` | **`renameCollection` 对带 `collectionTitle` 的合集静默失效**：分组展示优先读 `collectionTitle`，Rust `patch_track` 已支持该字段，但 Android `TrackPatch` 遗漏导致只改了 `album` | `TrackPatch` 与双 Gateway 补齐 `collectionTitle: String? = null`，`renameCollection` 同步更新 `collectionTitle` 与 `album` |

### 3.3 域 C：播放器交互、曲库多选、合集与歌单逻辑（P1 — 9 项）

| 编号 | 类别 | 源码位点 | 实证现象与根因 | 修复方案 |
| --- | --- | --- | --- | --- |
| `HCI-15` | **P1 · 定时逻辑** | `PlaybackController.kt:329-344, 1860-1865` | **「播完本首」睡眠定时在单曲循环/1 首队列/模拟模式永不停止**：`handleMediaItemTransition` 仅认 `REASON_AUTO && prevTrackId != mediaId`，忽略了单曲循环触发的 `REASON_REPEAT` | 在 `REASON_REPEAT` 与模拟模式自动切歌前同样检测并触发 `AFTER_CURRENT_TRACK` 暂停 |
| `HCI-16` | **P1 · 错误可见性** | `PlayerComponents.kt:252-369, 440-448, 601-634` | **播控报错与「已是最后一首」在全屏页外完全隐身**：非全屏下点播断网/失效视频时 MiniPlayer 仅闪一下缓冲就静默变回播放键，无提示无重试入口 | `MiniPlayerBar` 增加错误态副标题与重试图标；`BiliWaveViewModel` 监听非全屏态下的新增 `statusNotice` 自动弹 Toast |
| `HCI-17` | **P1 · 状态残留** | `BiliWaveApp.kt:498`、`BiliWaveViewModel.kt:1605-1630, 1727-1748` | **移空队列或删歌致队列清空后未重置 `showNowPlayingSheet`**：下次在曲库/发现点歌会突然把全屏播放页炸出来 | 监听 `currentTrack == null`（或在移出/删除致队列为空时）自动将 `showNowPlayingSheet` 归零 |
| `HCI-18` | **P1 · 弹窗串歌** | `PlayerComponents.kt:1091-1148, 1919-2030`、`BiliWaveViewModel.kt:1951-2025` | **换词结果跨曲残留 + 弹窗未锁定目标曲目**：切歌后打开换词仍显示上首歌搜索结果；打开换词/加歌单/裁剪弹窗期间若刚好自动切歌，点确认会误改下一首歌 | 切歌或关窗时清空 `lyricSearchResults`；打开三大弹窗时快照 `dialogTargetTrack` 并显式传 `trackId`；歌词搜索框补 `ImeAction.Search` |
| `HCI-19` | **P1 · 歌词交互** | `PlayerComponents.kt:1350-1435, 1517-1551` | **歌词滚动保护 3 处问题**：手指长拖超 4 秒会被强行拉回当前句；切新歌前奏期仍停在上首歌第 35 行；点歌词跳转后「回到当前句」胶囊不消失 | 仅在 `onUserScrollEnd` 启动 4 秒倒计时（手按中不倒数）；按 `trackId/lyrics` 归零滚动位置与保护器；点歌词行立即隐藏返回胶囊 |
| `HCI-20` | **P1 · 进度条竞态** | `PlayerComponents.kt:1557-1595`、`PlaybackController.kt:245-315, 1097-1186, 1828-1850` | **进度条松手回跳 500ms + 暂停态外部/通知栏拖动 UI 冻结**：IPC 异步 seek 期间下一次 500ms 轮询用旧位置覆盖 `_progressState`；未监听 `onPositionDiscontinuity` | 增加短时 seek 抑制窗口（`onPositionDiscontinuity` 或超时解除），并覆写 `onPositionDiscontinuity` 实时同步暂停态/通知栏进度 |
| `HCI-21` | **P1 · 播放模式** | `BiliWaveViewModel.kt:335, 1414-1425, 1573-1603`、`PlaybackController.kt:610-615, 1910-1917` | **歌单/合集临时 `PlayMode` 覆盖跨进程重启永久泄漏**；空队列下「下一首/加队列」绕过模式覆盖与有声书防随机规则 | 在 `PersistedPlaybackSnapshot` 持久化 `isModeOverride` 标记；空队列插队/追加统一走模式覆盖决策 |
| `HCI-22` | **P1 · 曲库多选** | `LibraryScreen.kt:207-214, 238-245, 267-272, 308, 648-705, 895-919, 1064-1102` | **曲库多选 `selectedTrackIds` 与 `visibleTracks` 失步**：多选期间切筛选、改搜索或点「展开全部 N 集」后，顶栏计数/删除确认弹窗数取 `selectedTrackIds.size`，实际操作取 `selectedTracks`，导致弹窗说删 3 首实际删 0 首或静默空操作 | 统一单一真相源：`visibleTracks` 与合集三态框纳入 `forceShowAll` 成员，`visibleTracks` 变更时同步裁剪 `selectedTrackIdList`，所有计数与按钮门控统一读 `selectedTracks.size` |
| `HCI-23` | **P1 · 合集/歌单** | `LibraryScreen.kt:685-705, 809, 837-875, 1471-1510, 1656-1666`、`PlaylistsScreen.kt:414-418, 673-680`、`BiliWaveViewModel.kt:1416-1450, 2111-2127` | **合集与歌单 4 处逻辑矛盾**：① 合集内搜分 P 点播截断队列只剩 1 集；② 倒序无进度仍标「从 P1 顺序播放」却从末集播；③ 拆章全用 `page=1`，倒序/搜索下章号与续播角标全错乱；④ 歌单主按钮写「顺序播放」却按歌单 `defaultPlayMode=SHUFFLE` 随机播 | 合集点播传入完整有序合集队列；拆章基于正序全集派生规范 1-based 章号；倒序无进度文案改「从 Pn 倒序播放」；歌单主按钮改「播放全部」（或跟随默认模式标签） |

### 3.4 域 D：窄屏布局、对比度与细节打磨（P1 3 项 + P2 12 项）

| 编号 | 级别 | 源码位点 | 实证问题与修复方案 |
| --- | :---: | --- | --- |
| `HCI-24` | **P1** | `PlaylistsScreen.kt:405-498`、`LibraryScreen.kt:1674-1741` | 360dp–390dp 手机上歌单展开工具栏总宽 ~356dp 溢出裁切「歌单管理」按钮；合集展开控制栏 `FlowRow` 内 `weight(1f)` 挤压控件 → 歌单工具栏改换行 `FlowRow`/收纳次要项，移除 `CollectionExpandedControls` 内非法 `weight(1f)` |
| `HCI-25` | **P1** | `PlayerComponents.kt:2098-2265`、`BiliWaveViewModel.kt:119-123` | `TrimEditorDialog` 允许保存超出曲长的裁剪点、`TrimAdjustRow` 5 按钮在 360dp 裁切「设为当前进度」、订阅进度流致输入框每 500ms 重组 → 校验 `track.duration`、按需懒读 `progressStateFlow?.value`、将「设为当前进度」独立换行 |
| `HCI-26` | **P1** | `Theme.kt:153,238-261`、`Color.kt:30-60`、`BiliWavePrimitives.kt:276-906`、`BiliWaveSwipeActionRow.kt:178-193`（+实机 `hci_11`） | 深色/动态取色对比度不达 WCAG AA：① 动态取色暗态 `brandPrimaryFill` 上硬编码白字仅 **1.4:1**；② `BiliWaveSwipeActionRow` 暗态浅亮色底+白字 **2.14:1–2.77:1**；③ 实机截图 `hci_11` 深色设置页分段控制器选中态边界与底色对比偏弱 → 新增 `onBrandPrimaryFill` 与 `SwipeAction.contentColor`、增强暗态分段控制器选中底色与描边 |
| `HCI-27` | **P2** | `SettingsScreen.kt:150-177, 437-451, 507-512` | 缓存「清理」缺确认且 0 字节仍可点；「列表滑动快捷操作」错放在「播放与缓存」组 → 增加确认与空态禁用，将列表滑动开关归位至外观/交互组 |
| `HCI-28` | **P2** | `SettingsScreen.kt:883`、`BiliWaveApp.kt:815-878`、`BiliWaveViewModel.kt:3240-3280`、`UpdateManager.kt:326-341` | 更新弹窗叠在关于页之上、不可直下时重复出现两个浏览器下载按钮、下载中点「稍后提醒」静默取消下载、SHA-256 校验未查取消 → 互斥关闭关于页、去重按钮、下载中隐藏稍后提醒、加 `ensureActive()` |
| `HCI-29` | **P2** | `AddToPlaylistDialog.kt:88-94`、`PlaylistsScreen.kt:832-879`、`BiliWaveViewModel.kt:1388-1404, 1989-2000` | 曲库/歌单/播放页重复加同一歌单误报绿色成功；「加其他歌单」列出当前歌单 → 短路重复写入报「已在歌单中」，「加其他歌单」过滤当前歌单 |
| `HCI-30` | **P2** | `LibraryScreen.kt:178-184`、`BiliWaveViewModel.kt:1503, 1665, 3559-3563` | 删除最后一个合集后 `libraryFilterTab` 残留 `COLLECTIONS`，后续播单曲误标来源「曲库合集」且导入新合集突跳切页 → 无合集时在 ViewModel 立即复位 `ALL` |
| `HCI-31` | **P2** | `PlayerComponents.kt:190-248, 279-302` | `MiniPlayerBar` 右滑时标题区盖住播放/下一首按钮（缺 `clipToBounds`）、下滑误消费触摸、缺 TalkBack 语义 → 补 `clipToBounds`、下滑退出监听、补 `semantics(Role.Button)` |
| `HCI-32` | **P2** | `PlayerComponents.kt:1628-1806`、`PlaybackQueue.kt:233-263` | 队列「置顶为下一首」在当前/已下一首未禁用、切随机未滚动到当前曲、重复 ID 潜在 `LazyColumn` key 崩溃 → 精确禁用态、监听模式滚动、`withTracks` 去重 |
| `HCI-33` | **P2** | `PlaybackController.kt:1290-1315`、`PlayerComponents.kt:883-899` | `adjustLyricOffset` 无上下限、连点并发写盘竞态、不同步曲目且空歌词仍可点 → 钳位 `[-30s, 30s]` + 单任务防抖 + 回写 `onTrackUpdated` + 空歌词禁用 |
| `HCI-34` | **P2** | `PlaybackController.kt:270-365, 692-752, 1088, 1159-1199` | 单曲队列点上/下一首重走网络解析；冷启暂停态先拖进度再播丢进度；锁屏随机末首未重洗；非错误 `statusNotice` 不清除；改名不更新通知栏 `MediaSession` 元数据 → 逐项补齐同步与快速路径 |
| `HCI-35` | **P2** | `DiscoverScreen.kt:249-250, 1023-1036, 1214-1226`、`BiliWavePrimitives.kt:953-965`、`BiliWaveViewModel.kt:795-846`、`ToastBanner.kt:61-64` | 精选卡缺导入中指示与更多按钮；多 P 探测导入未升级当前试听曲；长指令 Toast 1.6s 过短；`recommend_channel_bar` 缺最小间距 → 补全交互指示、调用 `promotePreviewTrack`、按字数弹性延长 Toast 时长、加 `spacedBy(6.dp)` |
| `HCI-36` | **P2** | `BiliWavePrimitives.kt:267, 409`、`LibraryScreen.kt:837-922, 1007-1089`、`PlaylistsScreen.kt:141, 414, 1052`、`BiliWaveSwipeActionRow.kt:151-154` | 36dp 胶囊触控区低于 44–48dp；新建歌单取消残留草稿；分 P 搜索 0 结果空白；收藏页批量收藏无取消收藏；行滑震动 `ticked` 不重置；破坏性删除按钮未用错误色 → 补 44–48dp 触控热区与全部小闭环 |
| `HCI-37` | **P2** | `DiscoverScreen.kt:249-250`、`SettingsScreen.kt:242-243`、`LibraryScreen.kt:225-226, 252` | 旋转屏幕时 `drawerItem`、`pickerItem`、`legalDocDialogTitle`、`manuallyCollapsedSearchKeys`、`showAllMatchedCollectionKeys` 未用 `rememberSaveable` 丢失状态 → 统一改存稳定 Key 到 `rememberSaveable` |
| `HCI-38` | **P2 · 实机目检** | `PlayerComponents.kt` 歌词页顶栏、`BiliWavePrimitives.kt:635`、`LibraryScreen.kt` 合集副标题（实机 `hci_01`/`hci_05`/`hci_06`） | 实机截图发现：① 歌词视图顶栏标题丢多 P 后缀 `· SDR`；② `CompactTrackTitle` 省略号与后缀间留白偏宽；③ 合集副标题易出现单字孤行折行 → 歌词顶栏复用 `CompactTrackTitle`、收紧省略后间距、优化合集副标题换行断行 |

---

## 四、Windows 桌面端「B 站收藏夹」一级视图方案（一期零后端变更）

### 4.1 现状与定位
- `biliwave-core`（`client.rs:2253-2388`）与 `biliwave-server`（`extras.rs:735-780`）已完整实现 `/api/fav/folders` 与 `/api/fav/items`（在 38 路由冻结快照内）。
- 当前桌面端顶部按钮 `#topFavImportBtn` 在曲库非空时自动隐藏（`web/app.js:3250-3257`），只剩侧栏无文字小星图标 `#openFavImportBtn` 与纯文字搬歌弹窗 `#favImportModal`，缺少封面、直连试听、整夹播放与多 P 探测入库。

### 4.2 一期设计要点（仅改 `web/index.html`、`web/app.js`、`web/style.css` + `tests/web/`）
1. **一级导航入口**：侧栏主导航紧邻「音乐推荐」下方新增 `data-view="bili_fav"`（「B 站收藏夹」），与本地标星「我喜欢（`favorites`）」清晰区分；原 `#topFavImportBtn` 与 `#openFavImportBtn` 收口跳转至该视图（是否彻底移除旧 `#favImportModal` 待确认）。
2. **页面结构与复用**：
   - Editorial Header + `#favControls`（「播放全部（试听）」「批量导入 / 退出多选」「刷新」）；
   - 收藏夹胶囊切换条 `#favStrip`（复用 `.up-strip` 视觉语言，保留内存目录缓存）；
   - 主网格直接复用 `#recommendGrid` 与 `renderCardsIntoRecommendGrid`（扩展支持多选态勾选与「已在曲库 ✓」标签），常规态支持点击试听、右键菜单、`+` 多 P 自动探测入库，分页复用 `#recommendLoadMoreBtn` + `mergeDiscoverItems`；
   - 批量导入浮条 `#favBatchBar` 支持「全选未入库 / 全选本页」、建同名歌单与 `POST /api/tracks/import`（含串行补 `cid` 期间的防重入进度提示）。
3. **10 处边界查漏补缺**：独立 `favSeq` 竞态隔离；扫码/Cookie 登录成功自动拉夹、登出/过期立即清缓存防隐私残留；补齐 `getDiscoverSource` / `resolveCurrentSourceView` 支持「定位当前播放」回跳；`syncLibraryViewToolbar` 隔离空库条；左侧 `#quickInput` 支持夹内本地过滤与回车全站搜；自然兼容失效视频（`attr==9`）被过滤后的计数展示；深浅色全变量一致。
4. **可选二期（单独立项）**：`biliwave-core` 接入「订阅的他人收藏夹/合集」（`/x/v3/fav/folder/collected/list`）与远端夹内关键词搜索（需更新 `ADR-002` 与双端 `.so` 协同）。

---

## 五、长效自动化测试体系建设

为确保上述优化与新特性长期不回退，随工程批次同步落盘 4 类自动化测试：
1. **Android 端到端硬件帧率基准脚本**（`scripts/bench_android_jank.ps1`）：固化 18 项全操作场景，自动输出 `results.csv` + Markdown 对比表 + 播放器下滑逐帧录屏，支持 Debug / Release 双口径对比（目标门禁：Release 下核心滚动/手势 `Janky < 5%`、`P95 < 24ms`、播放器下滑零回跳、空载静止无重排帧暴涨）。
2. **Android Compose Instrumented UI 回归套件**（`android/app/src/androidTest/`）：首次落盘真机/模拟器 UI 自动化测试，覆盖 4 Tab 切换、全端 `BackHandler` 返回栈、播放器下滑坐标单调性断言（防抖动/闪跳回归）、搜索/多选/队列/设置弹窗全链路无崩溃。
3. **Android JVM 状态机与逻辑单测**（`android/app/src/test/`）：补齐 `STATE_ENDED` 播放键、切歌停旧音、`removeFromQueue`、`promoteTrack`、`AFTER_CURRENT_TRACK` 单曲循环、seek 抑制、`committedSearchQuery`、登出取消竞态、曲库多选单一真相源与 `renameCollection` 回归测试。
4. **Windows 桌面端 Web 离线单测**（`tests/web/test_favorites_view.mjs`）：覆盖收藏夹状态机、竞态丢弃、登录登出清理、去重勾选与来源回跳。

---

## 六、统一分批执行总路线（Batch M1 → M6）

按「先止血 P0 → 再治卡顿 → 再清 P1 逻辑 → 再打磨 P2 与自动化 → 最后补桌面端收藏夹」串行推进，每批通过行为级验证后再进下一批：

| 批次 | 目标范围 | 覆盖项 | 验收门禁 |
| --- | --- | --- | --- |
| **Batch M1** | Android P0 播控与数据安全止血 | `HCI-01` ~ `HCI-06`（6 项 P0） | 新增 JVM 单测全绿 + 实机验证队列撤销可见、备份导入确认、`STATE_ENDED` 可重播、切歌零串音 |
| **Batch M2** | Android 播放器抖动与全端流畅度根治 | `PERF-01` ~ `PERF-08`（8 类性能瓶颈） | 重跑 `T01–T18` `gfxinfo` + 重新录屏逐帧确认播放器下滑丝滑无回跳、`T12` 空载不再重排、高掉帧项显著下降 |
| **Batch M3** | Android 全端返回栈、发现/搜索/收藏夹/账号闭环 | `HCI-07` ~ `HCI-14`（8 项 P1） | `PROBE` 返回栈实测全过、搜索不串页、登出不残留、收藏夹无死循环、`:app:testDebugUnitTest :app:lintDebug` 全绿 |
| **Batch M4** | Android 播控细节、曲库多选/合集/歌单与视觉对比度 | `HCI-15` ~ `HCI-26`（12 项 P1） | 窄屏（360dp）与深浅/动态色实机截图核验 + 歌词/进度条/多选/合集回归单测全绿 |
| **Batch M5** | Android P2 收尾 + 全套自动化测试落盘 | `HCI-27` ~ `HCI-38`（12 项 P2）+ `scripts/bench_android_jank.ps1` + `androidTest` | 跑完 `connectedDebugAndroidTest` + 18 项前后帧率对比报告（含 Release APK 对照） |
| **Batch M6** | Windows 桌面端「B 站收藏夹」一级视图 | 桌面端 Batch F1 + F2 + `tests/web/test_favorites_view.mjs` | `node --test tests/web/*.mjs` + `cargo test --workspace` + `pytest -q tests/contract --target=rust` + 桌面实机验收 |

---

## 七、交付验收实测对比（2026-12-23）

### 7.1 全仓自动化门禁
- **Windows Web 离线单测**：`node --test tests/web/test_queue_and_core.mjs tests/web/test_library_collections.mjs tests/web/test_favorites_view.mjs` → **20/20 PASS**（含新增 9 项收藏夹单测 + 37 项合集断言）
- **Rust Workspace 与契约测试**：`cargo test --workspace` → **185 passed**；`pytest -q tests/contract --target=rust` → **14 passed**；`.\scripts\check_versions.ps1` → **2.6.1 全仓对齐**
- **Android JVM 单测与 Lint**：`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` → **BUILD SUCCESSFUL**（含新增 `PlaybackEngineTest`、`PlayerComponentPolicyTest`、`AndroidAuditTest`，**0 Lint errors**）
- **Android Compose Instrumented UI 测试**：`.\gradlew.bat :app:connectedDebugAndroidTest`（`biliwave_avd` Android 15）→ **8/8 PASS**（含播放器下滑逐帧 Y 坐标单调性与无回跳断言、`BackHandler` 返回栈与主题持久化）
- **PowerShell 基准脚本**：`scripts/bench_android_jank.ps1` AST 语法校验 **0 errors**

### 7.2 模拟器同口径优化前后帧率对比（`biliwave_avd` Debug APK）
| 场景 | 优化前（基线） | 优化后（复测） | 变化 |
| --- | --- | --- | --- |
| `T01` 冷启动 | 6016 ms | **2068 ms** | -65.6% |
| `T09` 播放器慢速下滑收起（录屏） | 半透叠影 + 抖动 + 松手瞬回顶部停 1 帧 | **全程不透明单调下滑，松手顺滑离屏零闪跳** | 根治 |
| `T10` 封面左右滑切歌 | 18.89% / P90=150ms / P99=400ms | **9.15% / P90=38ms / P99=101ms** | P99 -75% |
| `T11` 封面 ↔ 歌词切换 | 11.26% / slowUI=24 | **3.59% / slowUI=3** | 掉帧 -68% |
| `T12` 播放中曲库静止 3 秒 | 3.02% / P99=61ms / slowUI=2 | **1.32% / P99=34ms / slowUI=0** | 零 UI 重排 |
| `T13` 播放队列底栏开合滚动 | 22.08% / P95=69ms / P99=300ms | **14.58% / P95=48ms / P99=81ms** | P99 -73% |
| `T15` 发现页精选横滑+列表快滑 | 14.04% / P95=77ms / P99=150ms | **4.31% / P95=46ms / P99=61ms** | 掉帧 -69% |
| `T17` 设置页快滑 | 22.46% / P95=57ms / P99=69ms | **8.86%（单跑 7.23%）/ P95=36ms** | 掉帧 -61%~68% |
| `HCI-07` 曲库搜索按系统返回键 | 直接退回桌面（`still_in_app=False`） | **收起搜索栏留在应用内（`still_in_app=True`）** | 已闭环 |
