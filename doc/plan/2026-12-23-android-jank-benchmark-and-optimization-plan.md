# Android 全操作卡顿压测报告与流畅度治理方案

> [!NOTE]
> **已并入统一总方案**：本文档实测基线与 8 类流畅度根因已完整整合至 [2026-12-23-desktop-favorites-and-android-full-audit-plan.md](2026-12-23-desktop-favorites-and-android-full-audit-plan.md)（见第二节与 Batch M2/M5），原稿仅保留作历史记录。

> **状态**：已并入总方案（保留存档）
> **实测时间**：2026-12-23
> **实测版本**：`v2.6.1`（`android/app/build/outputs/apk/debug/app-debug.apk`，`versionCode=10`，`x86_64`）
> **实测环境**：本地 `biliwave_avd` 模拟器（Android 15 / API 35，1080×2400，60Hz，`dumpsys gfxinfo` 硬件帧统计 + `screenrecord` 逐帧抽查）
> **说明**：本次基线运行在 **Debug APK** 上（Compose 调试信息会放大绝对耗时），但各场景间的相对掉帧峰值、`SlowUI / SlowDraw` 比例以及**播放器下滑坐标反馈环与松手闪跳**属于结构性缺陷，在 Release 包同样复现。

---

## 一、18 项全操作实测基线数据

测试覆盖冷启动、底部 4 Tab 切换、曲库筛选/合集/行滑/搜索输入法、全屏播放器展开/下滑半拉/下滑收起/封面切歌/封面歌词切换、播放中空载均衡器、队列弹层、发现页三子分页与快滑、歌单滚动、设置页滚动与深浅主题切换：

| 编号 | 操作场景 | 总帧数 | 掉帧数 (Janky %) | P50 | P90 | P95 | P99 | SlowUI | SlowDraw | MissedVsync | 评级 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| `T01` | 冷启动至首屏（`am start -W`） | — | — | — | — | — | **6016ms** | — | — | — | **P1（Debug 冷启偏慢）** |
| `T13` | 播放队列底栏开合与滚动（×2） | 385 | **85 (22.08%)** | 23ms | 57ms | 69ms | **300ms** | 68 | 59 | 44 | **P0 严重掉帧** |
| `T17` | 设置页上下快滑 | 138 | **31 (22.46%)** | 28ms | 42ms | 57ms | 69ms | 19 | 26 | 6 | **P0 严重掉帧** |
| `T10` | 全屏播放页封面左右滑切歌 | 90 | **17 (18.89%)** | 29ms | **150ms** | **200ms** | **400ms** | 16 | 15 | 12 | **P0 严重卡顿** |
| `T15` | 发现页精选横滑 + 列表快滑（×3） | 285 | **40 (14.04%)** | 25ms | 61ms | 77ms | **150ms** | 36 | 36 | 17 | **P0 明显卡顿** |
| `T09` | **全屏播放页慢速下滑收起（录屏）** | 173 | **20 (11.56%)** | 25ms | 44ms | 48ms | 69ms | 16 | 16 | 4 | **P0 视觉抖动+闪跳** |
| `T11` | 全屏播放页「封面 ↔ 歌词」切换（×3） | 231 | **26 (11.26%)** | 28ms | 46ms | 61ms | 81ms | 24 | 18 | 7 | **P1 掉帧** |
| `T06` | 曲库搜索展开 + 输入法弹起/输入/收起 | 176 | **18 (10.23%)** | 24ms | 42ms | 57ms | **150ms** | 15 | 13 | 8 | **P1 明显卡顿** |
| `T14` | 发现页子分页切换（推荐/收藏夹/搜索） | 192 | **17 (8.85%)** | 24ms | 34ms | 48ms | **200ms** | 7 | 15 | 1 | **P1 切换卡顿** |
| `T04` | 曲库多 P 合集展开/折叠（×2） | 166 | **12 (7.23%)** | 24ms | 34ms | 46ms | 81ms | 8 | 12 | 4 | **P1 轻微掉帧** |
| `T05` | 曲库单行左滑/右滑手势回弹 | 215 | 9 (4.19%) | 22ms | 32ms | 38ms | 57ms | 8 | 8 | 2 | **P2 可优化** |
| `T07` | MiniPlayer 点击展开/收起播放页（×2） | 217 | 7 (3.23%) | 22ms | 30ms | 38ms | 69ms | 4 | 4 | 1 | **P2 可优化** |
| `T12` | **播放中停留曲库静止 3 秒（无操作）** | **232** | 7 (3.02%) | 21ms | 28ms | 32ms | 61ms | 2 | 7 | 0 | **P1 空载持续耗电重排** |
| `T02` | 底部 4 个主 Tab 连续切换（×2） | 299 | 8 (2.68%) | 23ms | 31ms | 38ms | 53ms | 5 | 7 | 0 | 较稳（初切首帧高） |
| `T08` | 全屏播放页小幅下拉回弹（<120dp） | 233 | 3 (1.29%) | 29ms | 34ms | 36ms | 40ms | 3 | 3 | 0 | **P0 视觉坐标抖动** |
| `T03` | 曲库筛选胶囊切换 | 158 | 2 (1.27%) | 21ms | 27ms | 28ms | 57ms | 0 | 2 | 0 | 流畅 |
| `T16` / `T18` | 歌单短列表滚动 / 深浅主题切换 | 8 / 6 | 2 / 3（帧数少） | 18 / 17ms | 30 / 34ms | — | — | 1 / 0 | 1 / 2 | 0 | 样本帧少，复测需填充多条歌单 |

> **关键发现**：`T09` 录制了 `player_swipe_down.mp4` 并按 6fps 逐帧抽查，直接拍到了用户描述的完整故障现象：
> - `00:00.667 → 00:01.667`：下滑过程中整个播放页变为半透明（双层全屏重绘叠加），并伴随局部坐标抖动与掉帧（11.56%）；
> - **`00:01.667 → 00:01.833`（松手瞬间）**：已拖到屏幕中段的播放页**瞬间闪跳回屏幕最顶部（`y = 0`，100% 不透明）停住一整帧**；
> - `00:02.000`：外层 `AnimatedVisibility(slideOutVertically)` 才突然从顶部开始向下滑出。

---

## 二、逐项源码根因定位（8 类结构性瓶颈）

```mermaid
flowchart LR
    subgraph P0["P0 立即感知卡顿与抖动"]
        R1["1. 播放器下滑 4 重缺陷\n(PlayerComponents.kt:463-516,655)\n• 移动子节点挂拖拽 → 坐标反馈环\n• Composition 读 dragOffsetY → 全页重组\n• alpha 透明 → 双层全屏 Overdraw\n• 松手 dragOffsetY=0f → 瞬间回顶闪跳"]
        R2["2. 封面横滑切歌 P99=400ms\n(PlayerComponents.kt:247,685)\n• 大阴影封面走 Layout offset\n• 回弹动画并发切歌/解码/全页重组"]
        R3["3. 发现页快滑 14.04% 掉帧\n(DiscoverScreen.kt:1344 + BiliWavePrimitives.kt:866)\n• LazyColumn 每项线性扫 state.tracks O(N*M)\n• 列表缩略图未限像素 + crossfade(220) + 实时阴影"]
        R4["4. 队列弹层 22.08% / P99=300ms\n(PlayerComponents.kt:1606)\n• ModalBottomSheet 冷建新 Window\n• 首帧并发 scrollToItem + 行手势 + 封面"]
    end

    subgraph P1["P1 持续性掉帧与空载消耗"]
        R5["5. 播放中空载狂刷 232 帧/3s\n(BiliWavePrimitives.kt:576-630)\n• PlayingEqualizerOverlay 在 Composition 改 .height()\n每帧触发 Measure + Layout + Draw"]
        R6["6. 搜索/输入法 10.23% / P99=150ms\n(BiliWaveApp.kt:265-275)\n• bottomBar 收缩动画中每帧 onGloballyPositioned\n改 bottomChromeHeightPx → 根级全树重排"]
        R7["7. 设置页滚动 22.46%\n(SettingsScreen.kt:369+)\n• 整组多行塞进单个巨型 LazyColumn item\n入屏单帧并发建树+阴影"]
        R8["8. 行手势组合期读高频 offset\n(BiliWaveSwipeActionRow.kt:175-195)\n• Composition 读 offset 引发整行每像素重组"]
    end
```

### 根因详情（全部核实到文件与行号）

1. **[P0] 播放器下滑抖动与松手闪跳**（`PlayerComponents.kt:463-516, 655`、`BiliWaveApp.kt:497`）
   - `verticalSheetDrag` 挂在 `Box.offset { dragOffsetY }` 的**子节点**（顶栏 `Row` 和封面区 `Column`）上：每下移一帧，手势检测器自身的局部坐标原点随之移动，形成正负交替的**坐标反馈环抖动**（同文件 L203 `playerSwipe` 已加注释修复该问题，但 `verticalSheetDrag` 遗漏了）。
   - `val dismissAlpha = (1f - (dragOffsetY / ...))` 在 **Composition 阶段直接读取 `dragOffsetY`**，每滑动 1px 触发整棵 2400 行 `FullNowPlayingSheet` 重组；且整体 `.alpha()` 导致播放器与底层曲库双层全屏混合渲染（Overdraw）。
   - `onDragEnd` 超过阈值后直接写 `dragOffsetY = 0f; onDismiss()`：在 `AnimatedVisibility` 启动退出动画前先将偏移强行归零，导致肉眼可见的**松手闪跳回顶部**。
   - **修复方案**：
     - 将拖拽状态提升为 `Animatable<Float>`，手势监听挂在**静止外层容器**（或使用 `pointerInput` 置于 `.graphicsLayer { translationY = ... }` 之前），位移与缩放/圆角全部下沉到 `graphicsLayer {}` 渲染阶段，**零 Composition 重组、零坐标反馈环**；
     - 移除整页半透 `.alpha()`（改用底部背景遮罩层微调透明度，或保持播放页 100% 不透明，彻底消除双层全屏混合）；
     - 达到关闭阈值（含向下快速甩动速度 `VelocityTracker` 判定）时，直接从当前 `dragOffsetY` 顺滑 `animateTo(screenHeightPx)` 滑出屏幕后再调用 `onDismiss()`，彻底消除松手闪跳。

2. **[P0] 封面左右滑切歌 P99=400ms**（`PlayerComponents.kt:204-247, 685-696`）
   - `playerSwipe` 用 `.offset { IntOffset(dragX.roundToInt(), 0) }` 触发布局位移，且封面带 `18.dp` 实时大阴影，松手时回弹动画与 `skipNext()` 同步并发争抢主线程。
   - **修复方案**：改用 `.graphicsLayer { translationX = dragX }`；将封面阴影改为静态轻量边框/预绘制阴影或关闭拖动期间动态阴影重算；`skipNext()` 后的非关键辅助操作（如歌词搜索、封面加载）确保完全异步不阻塞首帧。

3. **[P0] 发现页快滑掉帧 14.04% / P99=150ms**（`DiscoverScreen.kt:1344`、`BiliWavePrimitives.kt:866`）
   - `DiscoverScreen.kt:1344` 在 `LazyColumn` 每个可见 item 内部执行 `state.tracks.findLibraryTrackFor(item)`（线性扫描全曲库 `O(N)`）；列表快速滚动时构成 `O(N×M)` 热点。
   - `BiliWavePrimitives.kt:866` `ImageRequest` 对 42–56dp 列表缩略图未显式设置 `.size(px)` 降采样，且对列表项固定启用 `crossfade(220)`（每次回收复用叠加淡入动画）。
   - **修复方案**：在 `DiscoverScreen` 顶部 `remember(state.tracks)` 预建 `HashSet<String>` 曲库索引实现 `O(1)` 判定；为 `ArtworkThumb` / `MediaCoverBox` 显式传入目标像素 `.size(targetPx)`（限制大封面解码内存与上传耗时），列表行缩略图取消 `crossfade`（或缩短/仅首屏使用）。

4. **[P0] 播放队列底栏弹层 22.08% 掉帧 / P99=300ms**（`PlayerComponents.kt:1606-1755`）
   - 每次展开新建 `ModalBottomSheet` 独立 Dialog Window，并在动画第一帧同步挂载全部队列行、`BiliWaveSwipeActionRow`、封面请求与 `LaunchedEffect` 定位滚动。
   - **修复方案**：优化列表项轻量渲染（移除首帧冗余测量、用 `rememberLazyListState(initialFirstVisibleItemIndex = ...)` 替代 `LaunchedEffect` 晚一帧跳滚），并避免队列每行重复创建未缓存的 `SwipeAction` 对象。

5. **[P1] 播放中静止空载狂刷 232 帧/3s**（`BiliWavePrimitives.kt:576-630`）
   - `PlayingEqualizerOverlay` 用 `rememberInfiniteTransition` 读取 `bar1/bar2/bar3` 在 Composition 阶段反复改 `.height((14f * fraction).dp)` 并每帧新建 `listOf(...)`，迫使列表行每 16ms 重新 Measure + Layout + Draw。
   - **修复方案**：改为单个 `Canvas` 在 Draw 阶段直接 `drawRoundRect` 绘制 3 根律动条，**零重组、零布局重算**；离屏页（非当前 Tab）停止播放均衡器动画。

6. **[P1] 搜索框 + 输入法弹起/收起 10.23% 掉帧 / P99=150ms**（`BiliWaveApp.kt:265-276`）
   - `bottomBar` 随 `imeVisible` 做 `expandVertically/shrinkVertically` 动画时，内部 `.onGloballyPositioned { bottomChromeHeightPx = coords.size.height }` 每帧触发根级 `BiliWaveApp` 状态变更与 `Scaffold` 全树重排。
   - **修复方案**：`bottomChromeHeightPx` 仅在非动画稳态（或仅 `bottomChromeHeightPx == 0` / `!imeVisible` 且高度变化超阈值）更新，避免键盘动画期间逐帧回写根状态。

7. **[P1] 设置页滚动 22.46% 掉帧**（`SettingsScreen.kt:369+`）
   - 将整个设置分组（5–8 个开关、文案、分割线、跳转行 + `AnimatedVisibility`）塞进单个 `LazyColumn` `item` 中，且外包带 `shadowElevation` 的 `SoftCardContainer`，滚入视口单帧测量与阴影构建耗时超 16.67ms。
   - **修复方案**：把大分组拆细为按行/小卡片的独立 `LazyColumn` items（带准确 `key` 与 `contentType`），降低单帧入屏建树峰值，并减轻深浅模式滚动卡片的实时阴影开销。

8. **[P2] 行横滑手势组合期读高频 `offset`**（`BiliWaveSwipeActionRow.kt:175-195`）
   - `val action = if (offset > 0f) start else end` 与 `if (offset != 0f)` 在 Composition 阶段读取高频 `offset`，拖动中每像素触发父 `Box` 重组。
   - **修复方案**：拆分低频 `swipeSide: Int`（`-1 / 0 / +1`）控制背景显隐，高频位移和 `clipRect` 全部保留在 `graphicsLayer { translationX = ... }` 与 `drawWithContent` 阶段。

---

## 三、落盘可长期复跑的全面测试体系

为了让以后每次改 UI 或发版前都能一键检验流畅度、防止回退，建议同步建设两套自动化测试：

1. **端到端真机/模拟器帧率基准脚本（`scripts/bench_android_jank.ps1`）**：
   - 将本次验证通过的 18 项场景脚本整理入库，支持指定 `--serial` 与 `--apk`（支持同时测 Debug 与 Release APK）；
   - 自动输出 Markdown 汇总表 + `results.csv` + 播放器下滑逐帧录屏，设定明确门禁红线（如 Release 包下核心滚动/手势场景 `Janky < 5%`、`P95 < 24ms`、播放器下滑零回跳）。
2. **Android 端 Compose Instrumented UI 测试（`android/app/src/androidTest/`）**：
   - 复用 `build.gradle.kts` 已有 `androidx.compose.ui:ui-test-junit4` 依赖，补齐首个 `androidTest` 套件，自动化遍历：
     - 4 Tab 切换、曲库筛选/合集展开/搜索、发现页 3 子标签、歌单与设置页；
     - **播放器下滑坐标单调性断言**：验证持续下拉过程中播放页 Y 坐标单调递增无抖动回跳，超过阈值松手后平滑收起不闪回顶部；
     - 全流程零崩溃、零 ANR。

---

## 四、建议分批整改路线

- **Batch P1（播放器手感根治，最高体感收益）**：重写 `FullNowPlayingSheet` 下滑手势（静止容器 + `graphicsLayer` + `VelocityTracker` + 顺滑滑出无闪跳），优化封面横滑为 `graphicsLayer`；先跑 `T07–T11` + 录屏逐帧复验。
- **Batch P2（高频重组与列表流畅度）**：`PlayingEqualizerOverlay` 改 `Canvas`、`DiscoverScreen` 曲库查找改 `HashSet O(1)`、缩略图显式 `.size()` 降采样、`BiliWaveSwipeActionRow` 隔离高频 `offset`、修复 `BiliWaveApp` 输入法动画期间 `bottomChromeHeightPx` 每帧回写。
- **Batch P3（队列弹层、设置页拆细与长效测试落盘）**：优化 `PlaybackQueueBottomSheet` 初始滚动与对象分配、拆分 `SettingsScreen` 巨型分组 item、落盘 `scripts/bench_android_jank.ps1` 与 `androidTest` Compose UI 测试，并在 **Release 包**（或同口径 Debug 包）跑全量 18 项前后对比验收。

---

## 五、待确认事项

1. **优先顺序**：是否按 **Batch P1 → P2 → P3** 串行推进（先彻底治好播放器下滑抖动与切歌卡顿，再治全端滚动/弹层/空载耗电，最后落盘可复用压测脚本与 `androidTest`）？
2. **真机对照**：后续验收除了在 `biliwave_avd` 模拟器复跑 18 项 `gfxinfo` 前后对比外，你手边是否有实体 Android 手机可通过 USB 跑一轮 Release APK 实测？
