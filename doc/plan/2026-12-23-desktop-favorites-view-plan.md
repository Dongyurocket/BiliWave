# Windows 桌面端「B 站收藏夹」一级视图改造方案

> [!NOTE]
> **已并入统一总方案**：本文档内容已完整整合至 [2026-12-23-desktop-favorites-and-android-full-audit-plan.md](2026-12-23-desktop-favorites-and-android-full-audit-plan.md)（见第四节与 Batch M6），原稿仅保留作历史记录。

> **状态**：已并入总方案（保留存档）
> **日期**：2026-12-23
> **适用范围**：Windows 桌面端前端（`web/index.html`、`web/app.js`、`web/style.css`）及前端离线单测（`tests/web/`）
> **关联规范**：[GLOSSARY.md](../../GLOSSARY.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[AGENTS.md](../../AGENTS.md)

---

## 一、背景与现状诊断

### 1.1 现状核实
1. **核心层与本地服务已就绪（零后端阻塞）**：
   - `crates/biliwave-core/src/bilibili/client.rs`（L2253–L2388）已实现 `fetch_fav_folders`（`/x/v3/fav/folder/created/list-all`）与 `fetch_fav_items`（`/x/v3/fav/resource/list`，每页 20 条，自动过滤 `attr == 9` 失效视频）。
   - `crates/biliwave-server/src/handlers/extras.rs`（L735–L780）已在 38 条冻结契约路由中暴露 `GET /api/fav/folders` 与 `GET /api/fav/items`（见 `tests/contract/routes_snapshot.json` L28–L29）。
2. **桌面端现存体验缺口**：
   - **入口隐蔽**：顶部显眼的「一键搬运 B 站收藏夹」按钮（`#topFavImportBtn`）在 `syncLibraryViewToolbar`（`web/app.js` L3250–L3257）中被约束为仅空曲库显示（`state.tracks.length === 0`）；一旦曲库非空即自动隐藏，只剩侧栏「自建歌单」标题右侧一个无文字小星图标（`#openFavImportBtn`，`web/index.html` L73）。
   - **能力受限**：点开 `#favImportModal` 后仅是纯文字复选框列表，**无封面展示、不支持直接在线试听、不支持整夹连播、不支持右键菜单与单曲多 P 探测入库**。
   - **跨端割裂**：Android 端已在 `DiscoverScreen.kt`（L1122–L1395）将收藏夹做成发现页一级子标签（`推荐 | 收藏夹 | 搜索`），支持文件夹横向切换、带封面列表、直接试听、整夹播放与多选批量导入。

### 1.2 设计目标与约束
- **目标**：将桌面端「B 站收藏夹」升级为与「音乐推荐」视觉同源的一级浏览与试听视图，实现**登录即看即听、喜欢再入库、整夹可连播、多选可搬歌/建歌单**，拉齐双端体验。
- **硬性边界**：
  - 一期 **不新增或修改任何 `/api/*` 路由**，保持 `tests/contract/routes_snapshot.json` 38 条路由零变更；
  - 一期 **不修改 `library.json` v1 Schema**，不触碰 `crates/biliwave-core`、`crates/biliwave-server`、`crates/biliwave-ffi` 与 `android/`；
  - 术语严格遵循 `GLOSSARY.md`：「曲库 / 歌单 / 播放队列」三层分离，且在文案上明确区分 **「B 站收藏夹」**（云端账号收藏）与 **「我喜欢」**（本地曲库标星筛选视图 `favorites`）。

---

## 二、总体架构与交互流

```mermaid
flowchart TB
    subgraph Sidebar["左侧导航"]
        NavRec["音乐推荐 (recommend)"]
        NavFav["B 站收藏夹 (bili_fav) 【新增】"]
        NavAll["全部音乐 / 我喜欢 / 离线已缓存"]
        OldEntry["侧栏小星 #openFavImportBtn & 空库引导 #topFavImportBtn"]
    end

    subgraph State["前端状态与数据层 (web/app.js)"]
        AuthCheck{"已登录?\nstate.settings.hasCookie"}
        FavSeq["favSeq 竞态序号保护"]
        FavAPI["GET /api/fav/folders\nGET /api/fav/items?media_id=&page="]
        FavState["state.favFolders / favSelectedFolderId\nstate.favItems / favPage / favHasMore\nstate.favSelectMode / favSelectedKeys"]
    end

    subgraph Stage["主舞台视图 (bili_fav)"]
        LoginGate["未登录 / 登录过期引导卡\n→ openLoginModal(false)"]
        Header["Editorial Header + #favControls\n播放全部(试听) | 批量导入 | 刷新"]
        FolderStrip["收藏夹胶囊条 #favStrip\n（名称 + 计数，横向滚动）"]
        BatchBar["批量导入浮条 #favBatchBar\n全选 / 已选计数 / 建同名歌单 / 确认导入"]
        Grid["复用 #recommendGrid (renderCardsIntoRecommendGrid)\n• 常规态：点击试听 / + 多P探测入库 / 右键菜单\n• 多选态：点击切换勾选 / 显示已入库状态"]
        LoadMore["复用 #recommendLoadMoreBtn\n分页追加 + mergeDiscoverItems 去重"]
    end

    subgraph PlaybackAndImport["播放队列 & 入库闭环"]
        Preview["playDiscoverFeed(items, idx)\nsource = { type: 'bili_fav', id, label }"]
        SingleAdd["addItemToLibraryWithMultiPartProbe(item)"]
        BatchImport["POST /api/tracks/import\n(服务端自动补 cid + bvid/cid 去重 + 可选建歌单)"]
    end

    NavFav --> AuthCheck
    OldEntry -.->|"跳转 / 统一收口"| NavFav
    AuthCheck -->|否| LoginGate
    AuthCheck -->|是| FavSeq --> FavAPI --> FavState
    FavState --> Header
    FavState --> FolderStrip
    FavState --> BatchBar
    FavState --> Grid
    FavState --> LoadMore
    Grid --> Preview
    Grid --> SingleAdd
    BatchBar --> BatchImport -->|"loadLibrary() 刷新已入库态"| Grid
```

---

## 三、详细界面与交互设计

### 3.1 导航与入口布局
1. **侧栏主导航新增一级项**（`web/index.html` 紧邻 `data-view="recommend"` 下方）：
   - `button.nav-btn[data-view="bili_fav"]`，图标采用收藏夹星标（与「我喜欢」爱心图标清晰区分），文案为 **「B 站收藏夹」**。
2. **顶部 Editorial Header（`state.view === "bili_fav"`）**：
   - `heroKicker`：`B 站个人收藏`
   - `heroTitle`：当前选中收藏夹标题（未登录或无收藏夹时显示 `B 站收藏夹`）
   - `heroSub`：
     - 未登录：`登录 B 站账号后，可直接试听个人收藏夹或批量导入曲库`
     - 已加载：`已加载 ${loaded} 首有效视频（收藏夹共 ${folderCount} 项）· 已在曲库 ${inLibCount} 首`（自然兼容失效视频被过滤导致的展示数略小于角标数）
3. **顶部控制栏 `#favControls`**（与 `#recommendControls`、`#searchSortControls` 并列互斥显隐）：
   - **播放全部**：主按钮（`.pill-action.primary`），从当前夹已加载曲目第 1 首开始整夹在线试听（`playDiscoverFeed(visibleItems, 0)`）；空列表或加载中时禁用。
   - **批量导入 / 退出多选**：次按钮（`.pill-action.glass`），切换 `state.favSelectMode`；进入多选态时高亮并露出批量操作条。
   - **刷新**：次按钮（`.pill-action.glass`），重新拉取收藏夹目录与当前夹第 1 页（绕开本地内存缓存）。

### 3.2 收藏夹切换条（`#favStrip`）
- 复用 `.up-strip` 视觉语言（水平胶囊流 + 横向滚动），放置在 `#upStrip` 同级位置，仅在 `state.view === "bili_fav" && state.favFolders.length > 0` 时展示。
- 每个胶囊显示 `${folder.title} (${folder.count})`，点击切换 `state.favSelectedFolderId`，重置 `favPage = 1`、清空多选态、回顶 `#stageScroll` 并展示卡片骨架屏。
- 保留轻量目录缓存：切去「全部音乐」再切回「B 站收藏夹」时直接恢复上次浏览的收藏夹与已加载列表，避免每次切页重复发网络请求（仅首次进入、手动点「刷新」或账号登录态变更时重新拉取）。

### 3.3 卡片网格与双模式交互
直接复用 `#recommendSection` / `#recommendGrid` 与 `renderCardsIntoRecommendGrid(items, loadingText, options)`：
- **常规浏览态（`selectionMode: false`）**：
  - 点击卡片：立即以试听流播放该条目，并把当前收藏夹已加载列表装入播放队列（来源 `收藏夹 · <夹名>`），不写入 `library.json`。
  - 点击右上角 `+`：调用现有 `addItemToLibraryWithMultiPartProbe(item)`（单 P 秒入库，多 P 自动弹窗选集）；已在曲库时显示 `✓`。
  - 右键卡片：复用 `openDiscoverContextMenu`（立即试听、下一首试听、加入队列末尾、加入曲库、收藏标星、加入歌单、在浏览器打开原视频）。
  - 底部元信息：展示 UP 主名（`item.artist`）；`fmtViews(item.views)` 已核实在 `web/js/core.js:25` 对 `null/undefined` 返回空串，不会出现异常占位。
- **批量导入态（`selectionMode: true`）**：
  - 卡片左上角显示复选框徽标，整张卡片点击变为切换勾选（不再触发试听），右上角 `+` 隐藏避免误触；已入库曲目保留「已在曲库」角标提示。
  - 顶部或底部浮条 `#favBatchBar` 提供：
    - 「全选未入库」与「全选本页」切换（避免用户无意重复勾选大量已在曲库曲目，同时仍允许勾选已有曲目以一并归入新建歌单）；
    - 已选计数：`已选 N 首`；
    - 复选框：`同时建同名歌单`（默认不勾选或按上次偏好，名称取当前收藏夹名截断至 28 字）；
    - 「确认导入」按钮（调用 `POST /api/tracks/import`）与「取消」按钮。

### 3.4 状态全覆盖（空态 / 未登录 / 登录过期 / 网络失败）
| 状态 | 展示与引导 |
| --- | --- |
| 未登录（`!state.settings.hasCookie`） | 居中状态卡：图标 + 说明「登录 B 站账号查看个人收藏夹」+ 主按钮「扫码 / Cookie 登录」（直接调用 `openLoginModal(false)`） |
| 登录态失效（后端返回 `401`） | 清空旧收藏夹缓存，展示「B 站登录态已过期，请重新登录」+ 主按钮「重新登录」 |
| 账号下无任何收藏夹 | 展示「当前账号下暂无创建的收藏夹」+「刷新」按钮 |
| 收藏夹为空 / 全部为已失效视频 | 展示「当前收藏夹暂无可播放视频」+「刷新收藏夹」按钮 |
| 上游限流或网络异常 | 展示后端原始错误信息（脱敏后）+「重试」按钮；分页「加载更多」失败时保留已加载列表并 Toast 提示，不清空页面 |

---

## 四、主动查漏补缺：实现前必须守住的 10 个细节

1. **竞态保护（`favSeq` 隔离）**：
   - 使用独立递增序号 `favSeq`（区别于 `recSeq`、`searchSeq`），在切文件夹、分页加载、切离视图或触发刷新时丢弃过期响应，杜绝慢请求覆盖当前夹。
2. **登录成功 / 退出登录 / 后台鉴权过期的状态联动**：
   - `cookieLoginSubmitBtn`（`web/app.js:7117`）与 `startQrLogin`（`web/app.js:7184`）目前仅在 `state.view === "recommend"` 时自动刷新；需补充 `else if (state.view === "bili_fav") loadFavFolders(true)`，实现“未登录态点登录 → 扫码完成自动出收藏夹”。
   - `logoutBtn`（`web/app.js:7216`）和 `refreshAuthStatusInBackground`（`web/app.js:7038`）检测到登出或失效时，必须立即重置 `state.favFolders = []`、`state.favItems = []`、`state.favSelectedFolderId = null`、`state.favSelectMode = false`，防止切换账号或退出后残留上一账号的私密收藏夹内容。
3. **播放来源与「定位当前播放」闭环**：
   - `getDiscoverSource()`（`web/app.js:4282`）补充 `state.view === "bili_fav"` 分支，返回 `{ type: "bili_fav", id: String(state.favSelectedFolderId || ""), label: \`收藏夹 · \${folderTitle}\` }`。
   - `resolveCurrentSourceView()`（`web/app.js:4679`）补充 `if (src?.type === "bili_fav") return "bili_fav"`，保证从播放队列或沉浸舞台点“定位当前曲目”能正确回到收藏夹视图并滚动高亮对应卡片。
4. **头部减负与视图判断遗漏点**：
   - `syncLibraryViewToolbar()`（`web/app.js:3253`）中 `isLibraryView` 需追加 `&& state.view !== "bili_fav"`，否则空曲库用户进入收藏夹页会多出一条曲库导入引导条。
   - `renderStage()`（`web/app.js:3382`）统一管控 `#headerControls`、`#recommendControls`、`#searchSortControls`、`#favControls`、`#upStrip`、`#favStrip`、`#favBatchBar` 的互斥显隐，确保切去任意视图无残留 DOM。
5. **批量导入的串行 `resolve_view` 耗时与去重语义**（已源码核实）：
   - `crates/biliwave-server/src/handlers/library.rs`（L259–L276）在收到 `cid == 0` 的收藏夹条目时会逐条调用 `resolve_view` 补齐 `cid`，随后 `store.import_tracks`（`crates/biliwave-core/src/library.rs` L1163–L1176）按 `(bvid, cid)` 去重并仍将已有曲目关联到新建歌单。
   - 因此前端批量导入一次勾选 20 首时可能耗时 3–8 秒（方案估值），前端必须：锁定确认按钮并显示「正在解析并导入 N 首…」，防止重复提交；导入完成后调用 `loadLibrary()` 刷新曲库与卡片的「已在曲库 ✓」标记，并在新建歌单时按需提示「已导入 X 首并创建歌单」+ 可选跳转链接（不强制打断用户继续逛收藏夹，或在 Toast 中明确告知）。
6. **夹内本地快捷筛选与左侧搜索框分工**：
   - 左侧 `#quickInput` 在 `debouncedLocalSearchRender`（`web/app.js:7592`）中：输入关键词时可对当前收藏夹**已加载条目**做实时标题/UP 主过滤（显示 `#filterStatusBar`「收藏夹内筛选：xxx」），按 `Enter` 仍按原约定跳转 B 站全站搜索或解析 BV 链接，兼顾夹内找歌与全局搜歌。
7. **键盘与无障碍体验**：
   - `Escape` 键在 `state.favSelectMode` 开启时优先退出多选态；卡片在多选态下 `Enter`/`Space` 切换勾选，`aria-pressed` / `aria-selected` 实时同步。
8. **分页去重与边界**：
   - `#recommendLoadMoreBtn` 补充 `state.view === "bili_fav"` 分支；追加分页时统一经过 `mergeDiscoverItems` 按 `bvid + cid` 去重；若追加后有效条目未增长或后端返回 `hasMore: false`，立即禁用按钮显示「已加载全部」。
9. **封面防空白兜底**：
   - 沿用 `mediaUrl("/api/img_proxy?url=...")` 与 `v2.6.1` 已修复的 `Vary: Origin` + 无 CORS 重试逻辑，不另起图片加载路径。
10. **深浅色主题一致性**：
    - `#favStrip`、`#favBatchBar`、勾选框与选中高亮边框统一复用 `web/style.css` 既有 Design Tokens（`--accent`、`--surface-*`、`--border-*`、`--text-*`），不在亮色模式下硬编码纯白文字。

---

## 五、分批实施计划与验收门禁

按小批次推进，每批独立过门禁后再进入下一批：

### Batch F1：核心浏览、试听与登录态闭环
- **改动文件**：`web/index.html`、`web/app.js`、`web/style.css`
- **交付内容**：
  1. 新增侧栏一级入口 `data-view="bili_fav"`（「B 站收藏夹」）、顶部 `#favControls` 与文件夹胶囊条 `#favStrip`。
  2. 实现 `loadFavFolders` / `loadFavItems`（含 `favSeq` 竞态保护、内存缓存、分页 `loadMore`、未登录/401/空夹/错误态渲染）。
  3. 接通点击试听、整夹「播放全部」、单曲 `+` 多 P 探测入库、右键菜单、`getDiscoverSource` 与 `resolveCurrentSourceView`。
  4. 接通扫码登录、Cookie 登录、退出登录与后台刷新鉴权的自动联动。
- **验收门禁**：
  - 未登录、已登录切换多个收藏夹、分页加载、单曲试听、整夹试听、定位当前播放、单曲入库、退出登录清空缓存全部行为验证通过；
  - 既有单测 `node --test tests/web/*.mjs` 全绿。

### Batch F2：批量多选导入、夹内筛选、旧入口收口与自动化验收
- **改动文件**：`web/index.html`、`web/app.js`、`web/style.css`、`tests/web/test_favorites_view.mjs`（新增）
- **交付内容**：
  1. 扩展 `renderCardsIntoRecommendGrid` 支持 `selectionMode` 勾选与「已在曲库」标识，实现 `#favBatchBar`（全选未入库 / 全选本页 / 建同名歌单 / 确认导入防重入）。
  2. 支持左侧 `#quickInput` 在收藏夹页实时筛选已加载条目。
  3. 按用户确认的决策收口 `#openFavImportBtn`、`#topFavImportBtn` 与旧 `#favImportModal`。
  4. 新增离线单元测试 `tests/web/test_favorites_view.mjs`，覆盖：状态机切换、竞态丢弃、登录/登出状态重置、已入库去重勾选、来源定位映射与筛选过滤。
- **全量验收门禁**：
  ```powershell
  node --test tests/web/test_queue_and_core.mjs tests/web/test_library_collections.mjs tests/web/test_favorites_view.mjs
  cargo test --workspace
  pytest -q tests/contract --target=rust
  .\scripts\check_versions.ps1
  ```
  - 桌面端实机（浅色 + 深色主题）视觉与交互验收：确认无文字裁切、无胶囊挤压、无未登录残留与多选态错位。

---

## 六、可选二期路线（暂不纳入本次一期）

若后续希望进一步补强 B 站收藏夹能力，可单独立项二期（涉及共享核心与双端协同）：
1. **支持“我收藏/订阅的他人收藏夹与合集”**：
   - 在 `biliwave-core` 接入 `/x/v3/fav/folder/collected/list`（含 `season` 合集与他人公开收藏夹），并明确区分「我创建的」与「我订阅的」分组；
   - 若仅扩展 `/api/fav/folders` 响应结构（保留现有 `folders` 字段并新增可选 `collectedFolders`）可维持 38 路由不变，但仍须同步更新 `ADR-002`、契约测试与 `biliwave-ffi` / Android `.so`。
2. **收藏夹远端关键词搜索**：
   - `/x/v3/fav/resource/list` 本身支持 `keyword` 参数，对于包含数百首视频的大收藏夹可避免翻多页才能搜到目标曲目。

---

## 七、开工前待确认的 3 个决策点

1. **导航位置**：推荐放在左侧主导航 **「音乐推荐」正下方** 作为独立一级项「B 站收藏夹」（点击路径最短、与本地「我喜欢」分清）；备选是折叠进「音乐推荐」页顶部做子切换。
2. **旧入口与旧弹窗去留**：推荐让 `#topFavImportBtn`（空库引导）和侧栏小星 `#openFavImportBtn` 直接跳转到新「B 站收藏夹」视图，并移除冗余的旧 `#favImportModal`（避免两套收藏夹状态与维护成本）；备选是保留旧弹窗作为纯文字快速搬歌入口。
3. **范围拍板**：确认本次只做 **一期（纯桌面前端，零后端与契约变更，覆盖“我创建的收藏夹”）**，还是希望把 **二期（订阅的他人收藏夹/合集，需改动 `biliwave-core` 并同步重编 Android `.so`）** 一并纳入？
