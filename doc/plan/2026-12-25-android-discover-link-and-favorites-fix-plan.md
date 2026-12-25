# BiliWave Android 发现页链接入口与收藏夹分类切换修复优化计划

- **状态**：已完成（2026-12-25；定案：D-01=A、D-02=A、D-03=A2、D-04=A；Batch F1–F3 全量落地并验收通过）
- **日期**：2026-12-25
- **基线版本**：`v3.2.0`
- **影响范围**：仅 `android/` 端 UI、ViewModel 与测试；**零 `biliwave-core` 改动、零 `biliwave-ffi` / `.so` 重编、零 `library.json` Schema 变更、零桌面端路由变更**
- **关联规范**：[AGENTS.md](../../AGENTS.md)、[GLOSSARY.md](../../GLOSSARY.md)、[v3.2.0 追更合集与批量导入计划](2026-12-24-android-subscribed-collections-and-batch-import-plan.md)、[Android 3.0 体验重塑总计划](2026-12-23-android-v3-ux-aesthetics-fluidity-master-plan.md)

---

## 1. 问题诊断与结论总览

### 问题 1：发现页右上角「链接」按钮点击后跳转到曲库页面——好不好？是否需要优化？

**结论：不好，必须优化。应当在发现页原地弹出 `ImportMusicBottomSheet`，不再强制切换底栏 Tab 到「曲库」。**

#### 源码核实与缺陷证据
1. **同按钮行为分裂，破坏心智预期**：
   - 发现页顶栏链接按钮（`DiscoverScreen.kt:1214-1226`）触发 `handleQuickPasteImport`（`DiscoverScreen.kt:582-594`）：
     - **分支 A（剪贴板恰好含 B 站链接）**：调用 `onResolveDiscoverSelection(detected)` → `BiliWaveViewModel.openImportResolverFromDiscover`（`BiliWaveViewModel.kt:1864-1869`，注释写明 `without switching tabs`）→ **原地弹窗，不切 Tab**。
     - **分支 B（剪贴板为空或不含链接）**：调用 `onOpenImportLink()` → `BiliWaveApp.kt:517-520` 执行 `viewModel.selectTab(MainTab.LIBRARY); viewModel.openImportDialog()` → **强制跳转到曲库 Tab 再弹窗**。
   - 同一图标按钮仅因剪贴板是否有内容就表现出「原地弹层」与「切页跳转」两种完全相反的导航行为。
2. **打断浏览上下文**：用户在发现页（推荐流或收藏夹）浏览时点链接按钮，预期是临时导入一条链接后继续逛发现页。强制切去曲库后，取消或关掉弹窗仍停留在曲库，必须再次手动切回发现页。
3. **技术上零切页依赖**：`ImportMusicBottomSheet` 已托管在应用根壳 `BiliWaveApp.kt:717-756`（独立于当前 Tab），且 `openImportDialog(...)` 默认 `selectLibrary = false`。切去曲库属于早期把导入弹窗挂在曲库页时的历史残留；桌面端 `web/app.js:8923` 的 `topQuickLinkBtn` 也是原地弹出 `importModal` 而不切页面。
4. **连带发现 2 处同链路缺陷**：
   - **多行批量剪贴板被截断**：`DiscoverScreen.kt:585`（`handleQuickPasteImport`）与 `DiscoverScreen.kt:469`（搜索框 `detectedSearchUrl`）仍调用单链版 `ShareUrlExtractor.extract(...)`，而非 v3.2.0 新增的 `ShareUrlExtractor.extractInputForResolve(...)`，复制多行 BV/短链时只识别第一条，丢失批量导入能力。
   - **不可达死代码残留**：`DiscoverScreen.kt:407-408, 1107-1166` 保留了老式单行 `showPasteImportSheet` 兜底弹层（不支持合集、多行与本地音频），当 `BiliWaveApp` 传入 `onOpenImportLink` 时永远无法触发，应统一收口至根级 `ImportMusicBottomSheet`。

---

### 问题 2：收藏夹无法切换「全部 / 我追的 / 自建」——根因核实与连带缺陷

**结论：已定位到 P0 级接线遗漏根因，并同步排查出 4 项必须一并解决的连带故障、布局挤压与边界状态缺陷。**

#### 根因 1（P0 阻断）：`DiscoverScreen.kt` 两处 `DiscoverFeedList` 调用漏传 4 个回调
`DiscoverScreen.kt` 内存在两处 `DiscoverFeedList(...)` 调用：
- **第 1 处（`DiscoverScreen.kt:706-749`）**：位于 `DiscoverSubTab.SEARCH` 分支（该分支**不渲染**收藏夹分类条与收藏夹列表），v3.2.0 把 4 个新回调全部接到了这里：
  - `onSelectFavFolderItem = onSelectFavFolderItem`
  - `onSelectFavCategory = onSelectFavCategory`
  - `onOpenBatchSubscribed = onOpenBatchSubscribed`
  - `onImportCurrentFavFolderAll = onImportCurrentFavFolderAll`
- **第 2 处（`DiscoverScreen.kt:756-797`）**：位于 `DiscoverSubTab.RECOMMEND, DiscoverSubTab.FAVORITES` 分支（**真正渲染收藏夹 Tab 的分支**），**完全漏传了以上 4 个参数**。
- 因 `DiscoverFeedList` 定义（`DiscoverScreen.kt:1751-1754`）对这 4 个参数写了静默默认值（`null` / `{}`），编译与 Lint 全程零告警，直接引发 **4 个同时发生的线上故障**：

| 序号 | 漏传参数 | 默认值 | 用户可见故障 |
|---|---|---|---|
| 1 | `onSelectFavCategory` | `{}` | 点击「全部 / 我追的 / 自建」只有震动反馈，完全无法切换分类 |
| 2 | `onOpenBatchSubscribed` | `null` | `FavFolderCategoryBar` 内 `if (onOpenBatchSubscribed != null)` 不成立，**「批量导合集」入口直接消失** |
| 3 | `onImportCurrentFavFolderAll` | `{}` | 点击「导入曲库 → 导入当前全部（共 N 首）」毫无反应 |
| 4 | `onSelectFavFolderItem` | `null` | 退化为按数字 `folder.id` 匹配，当自建收藏夹与追更合集共享数字 ID 时会选错文件夹 |

#### 连带缺陷 2（P1 布局）：修复「批量导合集」显示后，窄屏与大字号下分类栏必然挤压截断
核实 `FavFolderCategoryBar`（`DiscoverScreen.kt:2385-2427`）与 `BiliWaveSegmentedControl`（`BiliWavePrimitives.kt:230-325`）：
- 360dp 主流手机宽扣除两侧 `ScreenHorizontal = 16dp × 2` 剩余 `328dp`。
- `TextButton("批量导合集")`（默认左右 `12dp` contentPadding + 5 个汉字 `labelLarge`）占约 `96dp`，加 `4dp` 间距后留给 `BiliWaveSegmentedControl` 仅约 `228dp`。
- 分段条扣除 `3dp × 2` 轨道内边距后，3 等分每格 `74dp`，再扣每格 `8dp × 2` 水平内边距，**单格文本净宽仅 `58dp`**。
- `"我追的 (12)"` 在 1.0x 字体已逼近截断边缘，在 Android 常见的 1.15x–1.3x 系统字体下必然截断为 `"我追…"` / `"全部…"`。

#### 连带缺陷 3（P1 交互边界）：分类切换后的 2 处状态错位
1. **横向文件夹条未复位**：`DiscoverScreen.kt:538-540` 仅对下方曲目 `favoritesListState` 做了切夹滚顶，上方横向文件夹条 `LazyRow`（`DiscoverScreen.kt:1895`）未持有独立 `LazyListState`。在「全部」右滑浏览多个文件夹后再切「我追的」或「自建」，横条不会自动复位到首项或当前选中卡片。
2. **全失效分类残留旧曲目**：`BiliWaveViewModel.setFavCategoryFilter`（`BiliWaveViewModel.kt:3274-3316`）切入某分类后，若该分类下所有合集均为 `invalid == true`，`nextFolder` 命中首个失效合集并调用 `selectFavFolder(nextFolder)`；而 `selectFavFolder`（`BiliWaveViewModel.kt:3337-3340`）遇到 `folder.invalid` 直接弹窗提示并 `return`，**未清空上一个分类遗留的 `selectedFavFolderKey` 与 `favItems`**，导致上方显示「我追的（仅失效合集）」、下方却仍展示「自建夹曲目」的图文错位。

#### 连带缺陷 4（P1 工程防线）：270 项 JVM 单测为何全部绿灯却漏过 P0 接线缺陷
- 现有 `DiscoverFavoritesAndBatchSheetTest.kt` 只测纯 helper 函数，`SubscribedCollectionsAndBatchImportTest.kt` 只测 ViewModel 状态转换；没有任何测试覆盖 `DiscoverScreen(DiscoverSubTab.FAVORITES)` 的真实 Composable 回调接线。
- 且桌面端已核实无同类问题：`web/app.js:8923-8945` 中 `topQuickLinkBtn` 为原地弹窗，`#favCategoryBar [data-favcat]`、`#favImportWholeBtn` 与 `#favBatchFoldersBtn` 均正常绑定。

---

## 2. 已确认的设计决策点（D-01 ~ D-04）

维护者已最终定案：**D-01 = A**、**D-02 = A**、**D-03 = A2**、**D-04 = A**，全批次按以下选定方案实施：

| 编号 | 决策点 | 方案对比 | 选定结论 |
|---|---|---|---|
| **D-01** | 发现页右上角「链接」按钮行为与导入后指引 | **A（已选定）**：原地弹出根级 `ImportMusicBottomSheet`（绝不切 Tab）；剪贴板升级使用 `extractInputForResolve` 支持单链/合集/多行；当用户在**非曲库页**通过该弹窗成功导入后，Toast 附带轻量动作按钮 `去曲库`（或合集场景 `查看合集`，复用现有 `ToastNotice.actionLabel`），由用户自主决定是否跳转。<br>**B**：仅原地弹窗不切 Tab，导入成功后只弹普通文字 Toast，不加跳转动作按钮。 | **已选定 A** |
| **D-02** | 外部 App 通过系统分享（`ACTION_SEND`）拉起 BiliWave 时的 Tab 行为 | **A（已选定）**：保持 `handleIncomingShareText` 维持 `selectLibrary = true`（从外部 B 站分享进来时，用户首要意图是入库并在曲库查看/开播）。<br>**B**：外部系统分享也改为原地弹窗不切 Tab。 | **已选定 A** |
| **D-03** | 收藏夹「分类分段条」与「批量导合集」的窄屏防截断排布 | **A2（已选定）**：① 当存在追更项时，**`BiliWaveSegmentedControl` 独占整行满宽**（360dp 屏单格 ~104dp，1.3x 系统字体也绝不省略）；② 将「批量导合集」保留在收藏夹第一屏一键直达——放置于操作行最右侧（`Spacer(weight(1f))` + 轻量 `TextButton`，空夹/失效夹态亦在文件夹区下方保留入口），既不与分类条抢宽度又不藏进二级菜单；同步将 `BiliWaveSegmentedControl(compact = true)` 水平内边距从 `8.dp` 收紧至 `6.dp`。<br>**B（保持单行）**：保留单行，但将按钮文案压缩为 `批量`、去掉 `TextButton` 多余水平内边距、分段文案去括号改为 `全部 12 / 我追的 8 / 自建 4` 并把 `compact` 格内边距降为 `4.dp`（360dp 1.3x 字体下仍较紧）。 | **已选定 A2** |
| **D-04** | 收藏夹分类切换的边界态处理 | **A（已选定）**：① 切到某分类若全部文件夹均已失效，更新选中分类并清空旧 `favItems`（同时选中该失效夹键但不误播），下方展示「该合集已失效，无法查看内容」专属空态与「刷新收藏夹」按钮，绝不残留上一分类曲目；② 保持仅当存在追更项时显示 3 态分类条（无追更项时界面维持极简「我的收藏夹」）。<br>**B**：即便无追更项也常驻显示「全部 / 我追的 (0) / 自建」分类条。 | **已选定 A** |

> **D-03 方案 A 补充说明**：如果希望「批量导合集」在收藏夹 Tab 第一屏仍保持**一键直达（不藏进菜单）**，可采用 **D-03-A2 变体**：
> - 第 1 行：`BiliWaveSegmentedControl` 满宽独占（`全部 (N)` / `我追的 (N)` / `自建 (N)`）
> - 第 2 行：收藏夹横向卡片条（`LazyRow`）
> - 第 3 行：操作行左侧 `试听全部` + `导入曲库`（2 选 1 轻菜单），**右侧 `Spacer(weight(1f))` + 轻量文字按钮 `批量导合集`**（与操作行同排，左侧 2 颗胶囊约 `188dp`，右侧 `批量导合集` 约 `84dp`，360dp 屏仍有 `56dp` 呼吸余量，兼顾一键可见与零挤压）。

---

## 3. 端到端数据流与架构根治设计

```mermaid
flowchart TB
    subgraph TopBar["发现页顶栏（DiscoverBrowseTopBar）"]
        L1["右上角链接图标（Icons.Rounded.Link）"]
        L2["读取剪贴板 → ShareUrlExtractor.extractInputForResolve()"]
        L3["命中链接/合集/多行 → openImportResolverFromDiscover(input)\n未命中 → openImportDialog(selectLibrary = false)"]
        L4["根级 ImportMusicBottomSheet 原地弹出\n（当前停留在 MainTab.DISCOVER，不切页）"]
        L5["导入成功 → ToastNotice + 可选 actionLabel='去曲库'"]
        L1 --> L2 --> L3 --> L4 --> L5
    end

    subgraph FavFix["发现页收藏夹（DiscoverScreen → 单一 DiscoverFeedList）"]
        F1["消除 DiscoverFeedList 双份重复调用\n将 4 个收藏夹回调改为编译期必填参数"]
        F2["FavFolderCategoryBar 满宽分段条\n全部 (N) | 我追的 (N) | 自建 (N)"]
        F3["BiliWaveViewModel.setFavCategoryFilter()\n• 同步 favFolderRowState 滚动复位\n• 全失效分类清空旧 favItems 防错位"]
        F4["FavFolderCard（复合键 kind:id 选择）\n+ FavContentActionBar（试听全部 / 导入曲库 / 批量导合集）"]
        F1 --> F2 --> F3 --> F4
    end
```

### 3.1 模块级精确改造清单

#### 模块 A：发现页链接导入原地化与链路统一
- **`android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveApp.kt`**（L517-520）：
  - 移除 `onOpenImportLink` 中的 `viewModel.selectTab(MainTab.LIBRARY)`，改为仅调用 `viewModel.openImportDialog(selectLibrary = false)`。
- **`android/app/src/main/kotlin/com/biliwave/android/ui/screens/DiscoverScreen.kt`**：
  - `handleQuickPasteImport`（L582-594）：
    - 将 `ShareUrlExtractor.extract(it)` 升级为 `ShareUrlExtractor.extractInputForResolve(it)`；
    - 剪贴板命中时调用 `onResolveDiscoverSelection(detected)` 原地解析，未命中时调用 `onOpenImportLink()` 原地打开空导入抽屉；
    - 同步将 L469 搜索框 `detectedSearchUrl` 升级为 `ShareUrlExtractor.extractInputForResolve(state.searchQuery)`，使搜索框粘贴合集/多行链接同样直达 V2 解析。
  - 删除不可达死代码 `showPasteImportSheet`、`pasteImportInput` 及 L1107-1166 冗余兜底弹窗，确保发现页唯一导入入口为根级 `ImportMusicBottomSheet`。
- **`android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt`**（若采纳 D-01 A）：
  - 在 `importResolvedCandidates`（L1336-1340）中，当导入成功且当前 `_uiState.value.selectedTab != MainTab.LIBRARY` 时，调用支持 `actionLabel = "去曲库"`（或合集入库时跳转并展开该合集）的 Toast 通知，点击动作后执行 `selectTab(MainTab.LIBRARY)`（并设置 `pendingExpandCollectionKey`）。

#### 模块 B：收藏夹分类切换根治与架构防呆
- **`android/app/src/main/kotlin/com/biliwave/android/ui/screens/DiscoverScreen.kt`**：
  1. **合并重复调用 + 编译期强校验**：
     - 将 `DiscoverFeedList`（L1751-1754）中的 `onSelectFavFolderItem`、`onSelectFavCategory`、`onOpenBatchSubscribed`、`onImportCurrentFavFolderAll` **去掉 `= {}` / `= null` 默认值**，改为必填参数；
     - 消除 `DiscoverScreen.kt` 内 `SEARCH` 与 `RECOMMEND/FAVORITES` 两份几乎完全相同的 `DiscoverFeedList(...)` 长参数调用，合并为单一调用分支（仅按 `subTab == DiscoverSubTab.SEARCH` 切换 `librarySearchMatches` 与 `expandLibrarySearchMatches`），从结构上杜绝漏传。
  2. **分类栏窄屏布局优化（按 D-03 定稿执行）**：
     - 若选 **D-03 A2（推荐）**：`FavFolderCategoryBar` 在 `showControl == true` 时让 `BiliWaveSegmentedControl` 满宽独占；`批量导合集` 放入 `FavContentActionBar` 右侧（或无内容时仍在文件夹区下方展示，确保空夹/未选中态也能一键打开批量抽屉）。
     - 优化 `BiliWaveSegmentedControl` 在 `compact = true` 时的文字水平内边距（`8.dp` → `6.dp`），进一步提升大字号容错。
  3. **横向收藏夹列表状态同步复位**：
     - 为收藏夹 `LazyRow` 增加 `val favFolderRowState = rememberLazyListState()`；
     - 在 `LaunchedEffect(state.favCategoryFilter)` 切分类时平滑滚至当前选中文件夹索引（若未找到则回 `0`）。
- **`android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt`**：
  - 加固 `setFavCategoryFilter`（L3274-3316）：
    - 当 `nextFolder != null && nextFolder.invalid` 时，主动取消在途 `favJob`、递增 `favRequestId`，并把 `selectedFavFolderId = nextFolder.id`、`selectedFavFolderKey = nextFolder.compositeKey`、`favItems = emptyList()`、`hasMoreFav = false`、`isLoadingFav = false`、`favError = null`，避免残留上一分类曲目；
    - 若目标分类包含有效文件夹，保持立即调用 `selectFavFolder(nextFolder)` 加载首屏内容。
  - 在 `DiscoverScreen.kt` 空态分支（L1999-2010）中，对 `state.selectedFavFolder()?.invalid == true` 展示专属提示：「该合集已失效，无法查看内容」（而非误导性的「当前收藏夹暂无可播放视频」）。

#### 模块 C：三层自动化防回归测试
1. **纯函数与 ViewModel JVM 单测**（`android/app/src/test/kotlin/com/biliwave/android/ui/`）：
   - `SubscribedCollectionsAndBatchImportTest.kt`：
     - 新增全失效分类切换测试：从有效自建夹切至全失效追更分类时，`favItems` 被清空且 `selectedFavFolderKey` 指向该失效夹、不残留旧曲目；
     - 新增多行剪贴板经 `ShareUrlExtractor.extractInputForResolve` 保留完整多行的单测；
     - 新增从 `MainTab.DISCOVER` 调用 `openImportDialog()` 后 `selectedTab` 严格保持 `MainTab.DISCOVER`，且导入成功产出带 `actionLabel = "去曲库"` 的 Toast（若选 D-01 A）。
   - `DiscoverFavoritesAndBatchSheetTest.kt`：
     - 补充 `DiscoverScreen` / `FavContentActionBar` 布局与失效空态文案纯函数断言。
2. **源码/接线级防呆测试（JVM）+ 真机/模拟器 Compose UI 回归测试**：
   - 在 `android/app/src/androidTest/kotlin/com/biliwave/android/BiliWaveUiRegressionTest.kt` 新增 2 个端到端 UI 测试：
     - `discoverLinkButtonOpensImportSheetWithoutLeavingDiscover`：在发现页点击「粘贴链接导入」，断言 `ImportMusicBottomSheet` 显示、关闭后仍在「发现」Tab（底栏「发现」保持 `assertIsSelected()`）；
     - `discoverFavoritesCategorySwitchAndBatchEntryWork`：直接渲染包含自建夹 + 追更合集状态的 `DiscoverScreen(DiscoverSubTab.FAVORITES)`，实际点击「我追的」「自建」「全部」验证回调与卡片过滤生效，并验证「批量导合集」与「导入当前全部」按钮真实存在且触发回调。

---

## 4. 分批实施路线与验收门禁

本修复体量精炼，拆为 **3 个小批次** 串行推进，每批独立验收：

| 批次 | 目标 | 改动文件 | 行为级验收门禁 |
|---|---|---|---|
| **Batch F1** | **根治收藏夹分类切换与 4 项漏传回调**（消除重复 `DiscoverFeedList`、必填参数化、补齐分类横条滚动复位与全失效边界态） | `DiscoverScreen.kt`、`BiliWaveViewModel.kt`、`BiliWavePrimitives.kt`（按 D-03） | `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿；0 编译警告 |
| **Batch F2** | **发现页右上角链接按钮原地化与剪贴板批量升级**（去 `selectTab(LIBRARY)`、去死代码、升级 `extractInputForResolve`、导入成功 Toast 加「去曲库」动作） | `BiliWaveApp.kt`、`DiscoverScreen.kt`、`BiliWaveViewModel.kt` | `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿 |
| **Batch F3** | **补齐防回归测试与 AVD 双主题实拍验收**（JVM 单测 + Compose UI 回归测试 + 模拟器安装复测） | `SubscribedCollectionsAndBatchImportTest.kt`、`DiscoverFavoritesAndBatchSheetTest.kt`、`BiliWaveUiRegressionTest.kt` | 1. `:app:testDebugUnitTest :app:lintDebug` 全绿<br>2. `:app:connectedDebugAndroidTest`（或定向单测类）通过<br>3. AVD（360dp / 1080×2400，浅色 + 深色）实拍核验：<br>   - 发现页点右上角链接图标原地弹窗，关窗仍留发现页<br>   - 收藏夹「全部 / 我追的 / 自建」流畅切换、文字无截断<br>   - 「批量导合集」与「导入曲库 → 导入当前全部」正常弹出与执行 |

---

## 5. 风险与边界核查清单

- **不触碰红线**：
  - 不修改 `crates/biliwave-core`、`crates/biliwave-ffi` 与 `android/app/src/main/jniLibs/**/*.so`；
  - 不修改 `crates/biliwave-server/tests/fixtures/routes_snapshot.json` 与 `library.json` v1 Schema；
  - 不修改 `web/` 与 `desktop/`（已核实桌面端无此两项缺陷）；
  - 不执行 `git commit` / `git push` / `git checkout`，改动留工作树供维护者审阅。
- **跨端一致性确认**：
  - 发现页链接按钮原地弹出导入弹层：修复后 Android 与桌面端（`web/app.js:8923`）完全一致；
  - 收藏夹 `全部 / 我追的 / 自建` 分类筛选、`批量导合集` 与「导入整套」：修复后 Android 与桌面端完全对齐。
- **已验证测试与构建基线（2026-12-25 实测，Batch F1–F3 验收通过）**：
  - **改动范围核验**：仅修改 `android/` 与 `doc/` 下 10 份文件（`BiliWaveApp.kt`、`BiliWaveViewModel.kt`、`BiliWavePrimitives.kt`、`DiscoverScreen.kt`、3 份测试文件 + 1 份新增 `DiscoverFavoritesWiringUiTest.kt`、本计划文档与 `doc/README.md`）；零 `crates/`、`web/`、`desktop/`、`jniLibs/` 或 `library.json` Schema 变动。
  - **JVM 单元测试**：`.\gradlew.bat :app:testDebugUnitTest` — **276 项测试 / 35 套件全部通过**（0 failed, 0 errors, 0 skipped；新增全失效分类清空、`openImportDialog` 留驻发现页与系统分享保持跳曲库、非曲库导入 Toast 动作「去曲库 / 查看合集」、`ShareUrlExtractor.extractInputForResolve` 批量/合集保留、D-03-A2 批量入口排布与 D-04-A 失效空态纯函数单测）。
  - **静态检查与构建**：`.\gradlew.bat :app:lintDebug` — **0 errors**（改动行 0 新增告警）；`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest` 全部通过。
  - **真机/模拟器 Compose UI 回归测试（`biliwave_avd`，Android 15）**：`BiliWaveUiRegressionTest`（5/5，含同步修复 v2.7.0 遗留 UI 漂移的 4 项旧回归用例与新增发现页原地链接导入用例）+ `DiscoverFavoritesWiringUiTest`（2/2）全套 **7/7 全部通过**（`launchAndNavigateAllTabs`、`librarySearchSurvivesPopupBackAndClearsOnClose`、`discoverSubTabsWorkOffline`、`discoverLinkButtonOpensImportSheetWithoutLeavingDiscover`、`settingsSectionsAndPersistedTheme`、`discoverFavoritesCategorySwitchAndBatchEntryWork`、`discoverFavoritesInvalidFolderShowsDedicatedEmptyCopyAndKeepsBatchEntryReachable`）。
  - **双主题实拍验收（`biliwave_avd`，浅色 + 深色）**：核验发现页右上角链接按钮原地弹出 `ImportMusicBottomSheet` 且关窗仍留发现页；收藏夹满宽分段条 `全部 (3) | 我追的 (2) | 自建 (1)` 与右对齐 `批量导合集`、`导入曲库` 轻菜单在浅/深双主题下均零截断；实拍验证点击「我追的 (2)」后滑块切至中段、横向卡片条严格过滤为追更项（`[合集] 追更精选合集` + `[订阅] 订阅器乐夹`，无自建夹残留）。
