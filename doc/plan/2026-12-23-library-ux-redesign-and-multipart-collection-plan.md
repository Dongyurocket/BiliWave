# BiliWave 曲库界面美学减负与多 P / 有声书合集体系优化方案

- **状态**：方案已确认（`DEC-1` ~ `DEC-4` 全部按推荐方案执行），**Batch C1–C4 及 Android `.so` 重编已全部实现并独立验收通过**（改动保留在工作区待维护者审查提交；可选 `Batch C5` `ugc_season` 留作后续独立扩展）
- **规划日期**：`2026-12-23`
- **适用范围**：以 **Android 原生端（`android/`）** 曲库重构与合集体验为核心重点，同步解决 **Windows 桌面端（`web/`）** 同类问题，并补齐 **共享核心层（`crates/biliwave-core`、`crates/biliwave-ffi`、`crates/biliwave-server`）** 的多 P 数据底座缺陷。
- **架构与契约红线**：
  - 严守 [ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)（共享 Rust 核心、平台无关、`rustls-tls`）、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)（`server.py` 只读基线不变、**零新增 HTTP 路由**、38 路由冻结、`library.json` v1 Schema 100% 向前兼容）、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md)（凭据脱敏）与 [GLOSSARY.md](../../GLOSSARY.md)（「曲库 / 歌单 / 播放队列」口径）。
  - 凡改动 `crates/biliwave-ffi`，同一批次必须同步重编 `android/app/src/main/jniLibs/` 下 `arm64-v8a` 与 `x86_64` 的 `libbiliwave_ffi.so` 及 UniFFI Kotlin 绑定。

---

## 0. 执行摘要与痛点全景对照

经逐行审计 Android 端（`LibraryScreen.kt`、`BiliWaveViewModel.kt`、`Models.kt`、`DiscoverScreen.kt`、`PlaylistsScreen.kt`、`SettingsScreen.kt`、`Theme.kt`）、Windows 桌面端（`web/index.html`、`web/app.js`）以及 Rust 核心/服务端/FFI（`crates/biliwave-core/src/library.rs`、`bilibili/client.rs`、`crates/biliwave-ffi/src/lib.rs`、`crates/biliwave-server/src/handlers/library.rs`），本次 4 项诉求对应的源码级现状与优化目标如下：

| 维度 | 当前现状（源码实测证据） | 核心根因 | 优化目标（含方案估值） |
| :--- | :--- | :--- | :--- |
| **一、Android 曲库界面冗杂与心智负担重** | `LibraryScreen.kt:215-343` 顶部固定堆叠 **4 层控件**（标题+3 大按钮 / 常驻 56dp 搜索框 / 4 个语义混杂 Chip / 2 个大号播放按钮），占去约 **245–270dp（~42–46% 有效视口，方案估值）**；每行套独立 `1dp` 边框 `GlassCard`，已缓存整行副标题染亮绿（`L999`）；`智能洗歌名` 误伪装成 `FilterChip`（`L281`）；单曲抽屉纵排 10 项无分组 | 历次迭代以「累加按钮」方式往首屏塞功能，缺少信息层级、滚动让位与视觉克制；与已完成减负的 `SettingsScreen.kt` 气质割裂 | 顶部收敛为 **1 行极简标题图标栏 + 1 行轻量筛选/播放条**（总高降至 **~96–104dp，降幅 >55%，方案估值**）；搜索按需展开；曲目改用**无边框通透行**；低频工具入 `⋯` 菜单；抽屉改「4 宫格高频快捷栏 + 精简次级列表」 |
| **二、多 P 分集「一窝蜂平铺」与有声书不便** | ① 双端曲库纯扁平渲染，导入 80P 有声书直接刷屏 80 条；② Android `Models.kt:355` 的 `ResolvedBiliCandidate` **丢失 `album` 字段**，多 P 入库后合集名全空；③ `library.rs:1079` 循环 `insert(0)` 导致批量导入 P1..P50 变成 **P50..P1 倒序**；④ 发现/搜索/收藏夹点 `+` 静默只取 P1 丢弃其余分 P；⑤ 缺合集折叠展开与断点续听 | 缺乏曲库内「合集（Collection）」分组模型，数据导入与渲染链路按“独立单曲”假设硬编码 | 建立**零 Schema 破坏的智能合集体系**：同 `bvid` ≥ 2 条（多 P / 拆章）自动折叠为 1 张叠层合集卡，点击平滑展开查看**正序分 P**；补齐 `album` 透传、批量正序入库、发现页多 P 探测、**有声书断点续播（记住上次听到 P 几 · 几分几秒）**与合集整组管理 |
| **三、Windows 桌面端同类问题** | ① `web/app.js:1825` 同样平铺全部分 P；② `featuredShelf`（最近加入）直接 `list.slice(0, 4)`（`L1760`），导入多 P 后 4 张 16:9 大卡全变成同封面 P50/P49/P48/P47；③ 本地搜索漏掉 `album`（`L1249`）；④ 顶栏重复放置 `stage-top-actions` 且 `header-controls` 横排 6–9 个控件偏杂乱；⑤ 发现页点 `+` 同样静默丢 P2..Pn | 桌面端与移动端共享同一套扁平渲染思路和服务端 `first()` 回填逻辑 | 双端拉齐：桌面曲库同步引入**合集折叠/展开 + 断点续播**；「最近加入」按单曲/合集单元去重；搜索匹配 `album` 并高亮命中分 P；精简顶部重复入口与低频按钮 |
| **四、Android 美观性 × 功能性 × 易用性平衡** | 现有组件边框密度过高、强调色滥用（缓存整行染绿）、文字与按钮密度在不同 Tab 间不统一 | 缺少跨页面统一的「视觉减法标尺」与分层交互约定 | 确立 Android 界面 4 项统一美学准则（减法不减能、去框留白、状态色克制、拇指友好），以曲库页为标杆落地，并沉淀可复用轻量化列表原语供歌单/发现页后续对齐 |

---

## 1. 问题一：Android 曲库界面美学重塑与心智减负

### 1.1 源码级根因诊断

逐行核查 `android/app/src/main/kotlin/com/biliwave/android/ui/screens/LibraryScreen.kt` 后，定位到 5 处直接导致「不好看、太冗杂、心智负担重」的具体缺陷：

1. **顶部 4 层固定堆叠，严重压缩主内容区（`L215-343`）**：
   - 第 1 层（Header）：标题 `曲库` + 副标题 `共 N 首 · 当前显示 M 首`，右侧并排塞了 3 个大胶囊按钮：`OutlinedButton("本地")`、`OutlinedButton("多选")`、`FilledTonalButton("导入")`，小屏设备标题区被挤压。
   - 第 2 层（常驻高大搜索框）：`OutlinedTextField` 常年占据 ~56dp 高度，即使不做搜索也无法收起。
   - 第 3 层（语义错乱的 Chip 栏）：把「筛选开关」（`仅看收藏`、`离线已缓存`）、「会修改全库数据的破坏性动作」（`智能洗歌名`，`L281-288`）和「排序下拉」（`排序：最近添加`）混在同一条 `LazyRow` 里，用户需要辨认哪些是筛选、哪些点了会改数据。
   - 第 4 层（双宽按钮行）：又另起一行放 `FilledTonalButton("播放全部 (N)")` 与 `OutlinedButton("随机播放")`。
   - **后果**：这 4 层全部固定在 `LazyColumn` 上方、**不随列表滚动收起**；扣除状态栏、底部 `NavigationBar` 和 `MiniPlayerBar` 后，首屏留给音乐列表的空间仅剩一半左右（约 3~4 首歌）。
2. **满屏「玻璃框套框」，视觉噪音极高（`L940-1025`、`Theme.kt:211`）**：
   - 每首曲目都被包在带 `1dp` 全周描边（`GlassBorderDark = 0x30FFFFFF`）、`16dp` 圆角、`10dp` 纵向间隙的 `GlassCard` 里。
   - 再叠加顶部的 3 按钮边框 + 搜索框边框 + 4 Chip 边框 + 2 播放按钮边框，一屏之内同时存在 **15~20 个矩形圆角描边框**，视觉沉重、缺乏主次与呼吸感。
3. **副标题信息过载且整行染绿（`L978-1006`）**：
   - 副标题一口气拼接了 4~5 段文本：`歌手 · 时长 · Hi-Res FLAC · 已缓存`。
   - 更突兀的是 `L999`：`isCached -> palette.accentSuccess`，只要歌曲已缓存，**整条副标题（包括歌手名和时长）都会被染成亮绿色**，满屏绿字非常刺眼。
4. **单行右侧双图标抢占标题宽度（`L1009-1024`）**：
   - 每行右侧常驻 2 个 `48dp` 的 `IconButton`（`♡` 收藏 + `⋮` 更多），合计占 `96dp`，再加上左侧 `48dp` 封面与间距，中文长歌名往往只显示 8~10 个字就被省略。
5. **单曲底部抽屉纵排 10 项无分组（`L660-800`）**：
   - 点 `⋮` 或长按拉起 `ModalBottomSheet`，平铺 10 条等高文字行，高频的「下一首 / 加入队列 / 收藏 / 加入歌单」和低频的「编辑 / 掐头去尾 / 拆章节 / 多选 / 浏览器打开 / 删除」混在一起，扫视成本高。

### 1.2 美观性 × 功能性 × 易用性四项平衡准则

为避免「为了好看阉割功能」或「为了功能堆满按钮」，确立以下 4 条统一准则（对齐已完成重构的 `SettingsScreen.kt` 风格）：

1. **减法不减能（80/20 两层收纳）**：一级视图只留最高频的 3 件事——**浏览/展开曲库、筛选切换、立即播放**；搜索框按需展开；「多选」「排序」「智能洗歌名」「导入来源选择」收进顶部轻入口，**全部功能 100% 保留且最多 2 步可达**。
2. **去框留白（Borderless + 柔面片高亮）**：普通单曲行去掉四周描边边框，改用清爽通透的无边框列表行（封面 52dp 圆角 10dp + 适度留白）；只对 **合集卡片（轻柔底色+极淡 0.5dp 边线）**、**正在播放行（柔粉微底色）**、**多选选中行** 赋予面片容器，视觉噪音降低 70%+（方案估值）。
3. **色彩克制（语义聚焦）**：取消「已缓存整行染绿」；常规元数据（歌手、时长）恒定用中性 `onSurfaceVariant`；仅在状态需要被一眼看见时使用极小面积点缀（如 `12dp` 已缓存小勾、正在播放粉红标题+跳动音柱、已收藏小红心指示）。
4. **滚动优先 & 拇指热区友好**：筛选与快捷播放条作为 `LazyColumn` 的顶部项随列表上滑让位，把 80%+ 屏幕面积交还给曲目与合集；高频单曲操作置入底部抽屉顶部的 4 宫格图标栏，单手拇指无需上探即可触达。

### 1.3 重构前后界面结构对比

```mermaid
flowchart TB
    subgraph BEFORE["现状（顶部 4 层固定堆叠 ≈ 245–270dp）"]
        B1["Header: 曲库 + 副标题 + [本地] [多选] [导入]"]
        B2["常驻 OutlinedTextField 搜索框 (56dp)"]
        B3["Chip栏: [仅看收藏] [离线已缓存] [智能洗歌名!] [排序:最近添加]"]
        B4["按钮行: [▶ 播放全部(N)] [🔀 随机播放]"]
        B5["满屏带框 GlassCard 单曲（分P一窝蜂平铺，缓存整行亮绿）"]
        B1 --> B2 --> B3 --> B4 --> B5
    end

    subgraph AFTER["目标（顶部 1 行极简栏 ≈ 52dp + 滚动内轻条 ≈ 44dp）"]
        A1["极简顶栏: 曲库 42          [🔍] [＋] [⋯]"]
        A1 -.->|"点 🔍 平滑展开"| A1S["内联搜索胶囊（带清空与收起）"]
        A1 -.->|"点 ＋ 轻菜单"| A1I["粘贴 B 站链接 / 导入本地音频"]
        A1 -.->|"点 ⋯ 轻菜单"| A1M["排序方式 / 进入多选 / 智能洗歌名"]
        A2["随列表滚动轻条: [全部 | 收藏 | 已缓存 | 合集]   [▶] [🔀]"]
        A3["通透内容流: 合集叠层卡（可展开正序分P+续播） + 无边框单曲行"]
        A1 --> A2 --> A3
    end
```

#### Android 新版曲库布局线框示意

```text
┌─────────────────────────────────────────────┐
│ 曲库  42                         🔍  ＋  ⋯ │  ← 极简顶栏（~52dp，零文字按钮挤压）
├─────────────────────────────────────────────┤
│ [全部]  收藏  已缓存  合集        ▶ 播放  🔀 │  ← 随列表滚动的轻胶囊条（~44dp）
├─────────────────────────────────────────────┤
│ ╭─────────────────────────────────────────╮ │
│ │ ▤ [封面]  三体全集有声书 (86集)     ▶ ⌄ │ │  ← 合集卡（微叠层+轻底色，一眼区分单曲）
│ │   86集    喜马搬运工 · 上次听到 P23 14:32│ │
│ ╰─────────────────────────────────────────╯ │
│ ┌────┐                                      │
│ │封面│  晴天（Live 版）                 ♡ ⋮ │  ← 通透无边框单曲行（仅已收藏亮小红心）
│ └────┘  周杰伦 · 04:29 · ✓ Hi-Res           │     中性灰副标题 + 12dp 小缓存勾（不染绿）
│                                             │
│ ╭─────────────────────────────────────────╮ │
│ │ ♫ 封面  稻香（正在播放）              ♥ ⋮ │ │  ← 仅正在播放行给柔和粉红微底色
│ │         周杰伦 · 03:43 · ✓                │ │
│ ╰─────────────────────────────────────────╯ │
└─────────────────────────────────────────────┘
```

#### 单曲底部操作抽屉重构（从 10 项扁平长表 → 2 段式高频优先）

```text
┌─────────────────────────────────────────────┐
│ [封面 52dp]  曲目标题（最多2行）              │
│              歌手 · 时长 · Hi-Res · 已缓存    │
├─────────────────────────────────────────────┤
│  ┌──────┐  ┌──────┐  ┌──────┐  ┌────────┐  │  ← 高频 4 宫格图标按钮（一步直达）
│  │下一首│  │加队列│  │ 收藏 │  │加歌单  │  │
│  └──────┘  └──────┘  └──────┘  └────────┘  │
├─────────────────────────────────────────────┤
│  ✎  编辑歌名 / 歌手                         │  ← 次级管理区（紧凑列表）
│  ✂  掐头去尾                                │
│  ▤  按章节拆为合集（仅 B 站长视频 >6分钟）   │
│  ☑  进入多选整理                            │
│  ↗  浏览器打开原视频                        │
│  ─────────────────────────────────────────  │
│  🗑 从曲库删除（红色警告）                   │
└─────────────────────────────────────────────┘
```

### 1.4 Android 全局美观与协调性检查（跨页对齐说明）

为保证整机体验和谐统一（回应诉求 4），本次将顺带统一以下基础规范，但不做失焦的整 App 重写：

- **统一视觉令牌**：在 `Theme.kt` 中补充 `collectionCardFill`（柔和合集底色）与 `listRowDivider`（极淡分割线，可选），避免在各个 Screen 中硬编码透明度。
- **统一空态组件**：将曲库空态升级为轻量化「图标 + 一句自然引导 + 主次操作按钮（导入 B 站链接 / 导入本地音频）」，而非居中一行干巴巴的灰字（`LibraryScreen.kt:348-365`）。
- **多选模式底栏同步精简**：多选模式开启时，顶部切为「已选 N 项 · 全选 · 完成」，合集卡支持一键全选/反选整集合集，底部浮动操作栏清晰标注「加入歌单 / 加入队列 / 收藏 / 删除」。
- **顺带观察记录（不挤占本次主线，留作下一轮可选微调）**：`DiscoverScreen.kt` 在「推荐 → 精选 UP」模式下顶部存在 4 层 Chip 堆叠（`TabRow` + 推荐模式 + UP 列表 + 最热/最新），待本次曲库范式验收满意后，可复用同一套紧凑轻条设计顺手优化发现页顶栏。

---

## 2. 问题二：多 P / 章节合集体系与有声书友好体验

### 2.1 源码级根因审计（5 大真实断层）

| 编号 | 源码位置 | 实测问题 | 对有声书 / 多 P 用户的直接伤害 |
| :--- | :--- | :--- | :--- |
| **G1** | `LibraryScreen.kt:369`、`web/app.js:1825` | 双端曲库列表直接遍历 `visibleTracks` 逐条渲染，**无任何合集分组逻辑** | 导入 80P 有声书 → 曲库瞬间刷出 80 行，普通单曲彻底被淹没 |
| **G2** | `android/.../Models.kt:355`、`BiliWaveViewModel.kt:548-558` | Rust `bilibili/client.rs:763` 已给多 P 填入 `album = Some(main_title)`，但 Android `ResolvedBiliCandidate` **遗漏了 `album` 字段**，导入时未透传 | Android 导入的多 P 曲目在 `library.json` 中 `album` 永远是 `""`，丢失原视频合集名 |
| **G3** | `crates/biliwave-core/src/library.rs:1079` | `import_tracks` 循环中逐条执行 `self.document.tracks.insert(0, track)` | 批量导入 `[P1, P2, ..., P50]` 后，落库变成 **`[P50, P49, ..., P1]` 倒序**，连播和浏览全反 |
| **G4** | `handlers/library.rs:230-245`、`biliwave-ffi/src/lib.rs:152-186` | 发现/搜索/收藏夹条目（`cid == 0`）导入时调用 `resolve_view` 仅取 `items.first()` | 在发现/搜索/收藏夹点 `+` 收藏多 P 有声书时，**静默丢弃 P2..Pn**，用户浑然不觉 |
| **G5** | 双端全链路 | 缺少「合集内分 P 正序锁定」「断点续播记忆（P 几 + 秒数）」「防随机打乱章节保护」 | 听有声书第二天打开找不到上次听到哪一集、几分几秒；全局随机开启时直接乱序跳章 |

### 2.2 领域概念边界（严格对齐 `GLOSSARY.md`）

在保留「曲库 / 歌单 / 播放队列」三层骨架的前提下，将 **合集（Collection）** 明确定义为**曲库内的同源内容聚合单元**，避免与「自建歌单」职责混淆：

```mermaid
flowchart LR
    subgraph LIB["曲库（总仓库：library.json tracks）"]
        SINGLE["单曲 Track<br/>（单P视频 / 本地单文件）"]
        COL["合集 Collection（视图聚合）<br/>• 多P视频（同 bvid ≥ 2）<br/>• 拆章合集（同 bvid 章节切片）<br/>• 预留：显式 collectionId（跨BV合集/本地有声书）"]
        COL -->|"展开查看正序分P"| PARTS["P1 → P2 → ... → Pn"]
    end

    subgraph PL["歌单 Playlist（用户策划的主题集合）"]
        PITEM["如「通勤听歌」「睡前放松」<br/>（跨来源自由混编，不再被多P有声书塞满）"]
    end

    subgraph Q["播放队列 PlayQueue（临时待播表）"]
        QITEM["来源可为：曲库 / 合集:《三体》 / 歌单 / 发现试听"]
    end

    SINGLE -->|"可选加入"| PITEM
    COL -->|"整集或单P可选加入"| PITEM
    COL -->|"点击续播/选集：仅本合集入队<br/>自动恢复 P23·14:32，默认顺序连播"| QITEM
    SINGLE --> QITEM
    PITEM --> QITEM
```

### 2.3 零破坏数据模型与分组规则（100% 兼容 `library.json` v1）

严格遵守 `ADR-002`（不改变 `library.json` 顶层 4 键 `version / tracks / playlists / settings`、不新增 HTTP 路由、向前兼容所有旧版用户数据）：

#### 1. 智能归组算法（双端共享统一纯函数规范：`LibraryCollectionGrouper`）

对当前筛选后的曲目集合（或全库曲目，按视图语义决定），按以下优先级计算归组键 `groupKey`：

1. **显式合集键（架构预留）**：若 `track.extra["collectionId"]` 非空 → `col:<collectionId>`（供后续 B 站 `ugc_season` 跨 BV 合集或本地有声书目录复用）。
2. **拆章合集键**：若 `track.isChapter == true` 且 `track.bvid` 非空 → `chapter:<bvid>`（将同一长视频拆出的多个章节收拢为一个独立合集，不与原未拆分整视频混杂）。
3. **多 P 视频合集键**：若 `track.source == "bilibili"` 且 `track.bvid` 非空且 `track.isChapter != true` → 候选键 `bvid:<bvid>`。
4. **成组门槛（防过度包裹）**：
   - 同 `groupKey` 在**当前曲库全量 `tracks`** 中条目数 **≥ 2** → 渲染为**合集节点（`CollectionNode`）**；
   - 条目数 **== 1**（例如普通单 P 视频，或用户从多 P 中仅挑选了 1 首单曲导入）→ 直接渲染为**普通单曲行（`SingleTrackNode`）**；当用户日后再补导同 `bvid` 的其他分 P 时，自动升格为合集！
   - **存量老数据零迁移立即可用**：即使老版本导入的多 P `album` 为空，由于同 `bvid` 且数量 ≥ 2，升级后曲库会立刻自动归拢成正序合集。

#### 2. 合集元数据推导规则

- **合集标题**：优先取 `collectionTitle`（若有） → 组内首个非空 `album` → 组内标题最长公共前缀（去除末尾分隔符，且长度 ≥ 4 字符） → P1 清洗标题 → `bvid`。
- **合集内分 P 排序**：
  - 多 P 合集：默认严格按 `(page ASC, addedAt ASC)` 排列（P1 → P2 → … → Pn）；
  - 拆章合集：默认严格按 `(trimStart ASC, page ASC)` 排列；
  - 支持单合集内一键切换「正序 / 倒序」（客户端记住该 `groupKey` 的偏好），**不受外层曲库「最近添加 / 最多播放 / 时长」排序打乱**。
- **合集外层参与排序的聚合值**：
  - 最近添加：`max(member.addedAt)`（整集按最新入库时间排位）；
  - 最多播放：`sum(member.playCount)`；
  - 标题 A-Z：按合集标题排序；
  - 时长：`sum(member.duration)`（整部有声书总时长）。
- **合集封面与作者**：取 `page` 最小（或首条有封面）成员的 `cover` 与 `artist`。

#### 3. 曲库筛选与搜索时的合集行为

- **本地搜索（匹配 `title` / `artist` / `album` / `bvid`）**：
  - 若关键词命中**合集标题（`album` / `collectionTitle`）**或**UP 主 / `bvid`**：保留整个合集（方便搜书名直接打开全书）；
  - 若关键词仅命中合集内的**部分分 P 标题**（如搜「第 23 章」）：展示该合集并**自动临时展开**，仅显示命中的分 P（附带「显示全部 N 集」按钮可一键切回完整列表）。
- **「仅看收藏」/「已缓存」筛选**：
  - 组内有 ≥ 2 首满足筛选条件 → 保持合集节点，显示 `已筛选 M / 共 N 集`；
  - 组内仅 1 首满足筛选条件 → 若用户在「收藏」视图只藏了合集里的某 1 首，可直接以轻量单曲行展示（副标题带合集名提示），减少无意义的 1 条折叠层。
- **「合集」快捷筛选页签**：仅当曲库中存在至少 1 个合集时在筛选条展示 `合集` 选项，一键只看全部有声书/多 P 专辑，纯单曲用户完全零干扰。

#### 4. `biliwave-core` / `biliwave-ffi` / `biliwave-server` 底座修复

1. **修复批量导入倒序（`crates/biliwave-core/src/library.rs:1079`）**：
   - 改为收集本批新建的 `new_tracks`，循环结束后一次性 `self.document.tracks.splice(0..0, new_tracks)` 头部批量插入，既保持「最新导入在最前」，又**严格保留批内 `[P1, P2, ..., Pn]` 正序**！
2. **补齐 `album` 透传与编辑能力**：
   - Android `ResolvedBiliCandidate` 新增 `val album: String = ""`，`importResolvedCandidates` 将 `c.album` 正确写入 `TrackImportInput.album`。
   - `biliwave-core::library::patch_track` 白名单增加 `"album"`（兼容 `test_server_baseline.py` 冻结用例，零新增 HTTP 路由），用于支持**重命名合集**（批量更新同组曲目的 `album`）。
   - `TrackImportItem` 可选保留 `collectionId` / `collectionTitle`（写入 `Track.extra`，缺省时不输出键，保持 `library.json` 干净）。
3. **补齐发现/搜索/收藏夹的多 P 探测（堵住 G4 漏口）**：
   - 点击发现/搜索/收藏夹卡片上的 `+`（加入曲库）时，先通过已有的解析接口（Android `resolveBilibiliUrl(bvid)` / Desktop `POST /api/resolve`）判断 `items.size > 1`：
     - **单 P（`items.size == 1`）**：保持原样直接一键秒入库，零弹窗打扰；
     - **多 P（`items.size > 1`）**：弹出简洁确认面板（Android 底部抽屉 / Desktop 复用精简 `importModal`），默认全选分 P 并展示合集名，一键「作为合集加入曲库（N 集）」或勾选部分分 P 导入！

### 2.4 有声书专属加分设计：断点续播 & 防打乱章节

对于有声书、播客、课程与长专辑，仅能「折叠/展开」还不够，以下 3 项细节决定是否真正好用：

1. **合集断点续播（Resume Progress）**：
   - 数据结构（客户端本地持久化，避免高频写盘冲击 `library.json`）：
     ```json
     {
       "bvid:BV1xxxxxxxxx": {
         "lastTrackId": "tr_1a2b3c4d5e",
         "lastPage": 23,
         "lastPositionMs": 872000,
         "lastDurationMs": 1845000,
         "updatedAt": 1766450000
       }
     }
     ```
   - **记录时机**：播放合集内任意分 P（或时长 ≥ 10 分钟的长音频）时，每 5 秒节流写入一次进度，暂停 / 切歌 / 退出前台时立即落盘；若播放至距离结尾 ≤ 5 秒或自然播放完毕，自动将断点推进到下一 P 的 `0:00`（若已是最后一 P 则标记「已播完」）。
   - **续播交互**：
     - 合集折叠卡副标题直接显示 `上次听到 P23 · 14:32`；
     - 点击合集卡右侧 `▶`（或展开条中的「继续播放 P23」），自动把**本合集全部正序分 P** 设为播放队列（队列来源标识 `合集：三体全集`），跳转到 `P23` 并自动 `seekTo(14:32)` 开始续听！
     - 点击展开列表中的任意其他分 P（如 P25），以本合集队列从 P25 的 `0:00` 开始播放并刷新断点。
2. **合集播放防随机打乱保护**：
   - 当用户全局播放模式处于 `shuffle`（随机播放）时，点击「继续播放 / 播放合集」**默认自动切为临时顺序连播（`order_once` 播完停止，不修改全局 `settings.playMode`）**，并弹出一句轻量提示「合集已按集顺序播放」，彻底避免有声书随机跳章！
   - 切回普通音乐曲库或歌单时，自动恢复用户的全局播放模式（沿用现有 `playlistModeOverrideActive` 的成熟临时覆盖机制，零心智负担）。
3. **展开态交互（同时照顾 3P 专辑与 200P 超长有声书）**：
   - 点击合集卡主体 → **原位平滑展开**（默认单开手风琴，展开新合集时自动收起上一个，避免超长页面迷路；Android 端用扁平 `LazyColumn` items 渲染，200P 仍保持 60fps）。
   - 展开后顶部附带一条紧凑合集控制条：
     - 主按钮：`▶ 继续播放 P23`（未听过则显示 `▶ 从 P1 播放`）
     - 轻图标：`⇅ 正序/倒序`、`◎ 定位当前集`、`🔍 搜分P`（分 P ≥ 15 时才显示，短合集不露脸）、`⋯ 更多`（整集加入歌单 / 整集加入队列 / 补齐缺失分 P / 重命名合集 / 删除整个合集）。
   - 每个分 P 行轻量化缩进呈现：左侧 `P01` 等宽序号 + 中间单集标题与时长（若有播放进度则在底部配极细 `2dp` 柔和进度条）+ 右侧轻量 `⋮` 菜单；不再重复显示完全相同的合集大封面，信息密度与扫视效率提升 2 倍以上！

```text
展开后的合集视图示意（Android & Desktop 视觉逻辑一致）：
┌─────────────────────────────────────────────┐
│ ▤ [封面]  三体全集有声书               ⋯ ⌃ │  ← 合集头卡（点击收起）
│           喜马搬运工 · 共 86 集 · 42小时     │
│  [ ▶ 继续播放 P23 · 14:32 ]   ⇅  ◎  🔍      │  ← 紧凑合集控制条（搜分P仅≥15集出现）
├─────────────────────────────────────────────┤
│   P21  第二十一章 红岸基地             28:14 │  ← 缩进极简分P行（不重复画相同封面）
│   P22  第二十二章 发射                 31:05 │
│ ╭─────────────────────────────────────────╮ │
│ │ P23  第二十三章 三体世界       14:32/30:45│ │  ← 当前续播/在播高亮 + 底部微进度条
│ │ ━━━━━━━━━━━━━────────────────────────── │ │
│ ╰─────────────────────────────────────────╯ │
│   P24  第二十四章 智子                 29:50 │
└─────────────────────────────────────────────┘
```

#### 导入弹窗体验升级（双端同步）

- 当解析到多 P 视频（`items.len() > 1`）时：
  - 显示「检测到多 P 合集 · 共 N 集」，支持直接编辑**合集名称**（默认取主标题，写入 `album`）；
  - 底部提供清晰的默认提示：「将作为 1 个可展开合集加入曲库」；
  - 将原来默认勾选的「同时创建同名歌单」改为**默认不勾选**（减少多 P 有声书把「自建歌单」列表塞满的困扰，用户确有需要时仍可手动勾选）。

---

## 3. 问题三：Windows 桌面端同类问题同步解决

经排查 `web/index.html`、`web/app.js` 与 `web/style.css`，桌面端存在 5 处与 Android 完全同源的问题，本次一并拉齐：

| 序号 | 桌面端现状（源码定位） | 改造方案 |
| :--- | :--- | :--- |
| **D1** | **曲库平铺全部分 P**（`web/app.js:1825-1900`） | 引入与 Android 规则完全一致的 JS 分组引擎 `groupTracksForLibrary(list)`：默认折叠同 `bvid` ≥ 2 的多 P / 拆章为可展开合集行（支持点击展开/收起、合集头控制条：续播 Pxx / 正倒序 / 搜分 P / 定位当前集 / 合集右键菜单）。在普通自建歌单视图（`pl_*`）保留用户手工拖拽排序的平铺视图，只在「全部音乐 / 我喜欢 / 离线已缓存」曲库视图启用合集折叠 |
| **D2** | **「最近加入」被多 P 同封面霸屏**（`web/app.js:1760` `list.slice(0, 4)`） | 改为从分组后的展示单元（单曲或合集）取前 4 项渲染 `featuredShelf`：合集卡片右上角显示 `N 集` 徽标，点击直接续播或展开，彻底杜绝 4 张一模一样封面占屏 |
| **D3** | **本地搜索搜不到合集名**（`web/app.js:1249-1255`） | `getVisibleTracks()` 补齐 `(t.album || "").toLowerCase().includes(q)` 及 `collectionTitle` 匹配；命中单集时自动展开所属合集并高亮命中分 P |
| **D4** | **曲库顶栏入口重复 & 控件拥挤**（`web/index.html:126-178`） | ① `stage-top-actions`（一键搬运收藏夹 + 粘贴链接导入）与侧栏顶部 `+` 及收藏夹图标重复，改为**仅在曲库为空时作为引导展示**，有曲目后释放顶部空间；② `header-controls` 中低频的 `洗净歌名` 收敛至头部右侧轻量 `⋯` 整理菜单；增加轻量视图切换 `全部 / 仅看合集`（仅存在合集时显示） |
| **D5** | **发现/搜索/收藏夹点 `+` 丢多 P + 缺断点续播**（`web/app.js:2813`、`handlers/library.rs:230`） | ① 发现/搜索/收藏夹点击 `+` 加入曲库前调用 `/api/resolve` 探测多 P，单 P 秒入库、多 P 打开导入弹窗确认整集入库；② 在 `localStorage` 实现与 Android 同结构的 `biliwave_collection_progress_v1` 断点续播，无缝衔接桌面端已有的倍速（`0.75x–2.0x`）与定时关闭功能 |

---

## 4. 全栈架构视图与边界风险核查（查漏补缺）

### 4.1 跨端数据与交互架构图

```mermaid
flowchart TB
    subgraph CORE["共享核心 crates/biliwave-core（零破坏 v1 Schema）"]
        C1["bilibili/client.rs<br/>resolve_view 输出 album = 主标题"]
        C2["library.rs<br/>• import_tracks 头部批量正序插入<br/>• patch_track 白名单新增 album<br/>• extra 预留 collectionId / collectionTitle"]
    end

    subgraph BRIDGE["平台适配层（严守 38 路由冻结）"]
        FFI["crates/biliwave-ffi<br/>• 透传 album 字段<br/>• 重编 arm64-v8a + x86_64 .so"]
        SRV["crates/biliwave-server<br/>• 零新增 HTTP 路由<br/>• /api/resolve 复用多P探测<br/>• PATCH /api/tracks/{id} 支持 album"]
    end

    subgraph ANDROID["Android 原生端（Jetpack Compose + Media3）"]
        AG["LibraryCollectionGrouper<br/>（纯函数分组 + 正序锁定 + 搜索展开）"]
        AP["CollectionProgressStore<br/>（SharedPreferences 断点续播）"]
        AU["新版 LibraryScreen<br/>极简顶栏 + 通透行 + 合集折叠展开 + 2段式抽屉"]
    end

    subgraph DESKTOP["Windows 桌面端（web/ 零构建前端）"]
        DG["groupTracksForLibrary<br/>（同口径分组 + 最近加入去重）"]
        DP["localStorage 断点续播<br/>（5s 节流 + 暂停/切歌落盘）"]
        DU["新版 Stage 曲库视图<br/>头部减负 + 合集行展开 + 发现多P探测"]
    end

    C1 --> FFI & SRV
    C2 --> FFI & SRV
    FFI --> AG --> AU
    AP --> AU
    SRV --> DG --> DU
    DP --> DU
```

### 4.2 主动查漏补缺：6 项关键边界场景与防护方案

1. **同一 `bvid` 同时存在「原长视频」与「拆章切片（`isChapter == true`）」**：
   - **风险**：若仅按 `bvid` 归组，原 2 小时整视频会和拆出的 15 个章节混在同一合集里，导致播完原视频又重播一遍章节。
   - **防护**：归组键区分 `bvid:<bvid>`（非拆章多 P）与 `chapter:<bvid>`（拆章切片）；两者互不串组。
2. **多 P 视频只导入了 1 个分 P（例如单曲截取 P3）**：
   - **风险**：如果只因为 `album` 非空或 `page > 1` 就强行套一层合集，用户点进曲库还要多点一次才能播一首歌。
   - **防护**：严格以**曲库内同组条目数 ≥ 2** 作为折叠成合集的门槛；单条保持普通单曲行，后续再补导该 BV 其他分 P 时自动升格为合集。
3. **合集内删除部分分 P 后仅剩 1 条**：
   - **防护**：由纯函数实时派生分组，当合集删到只剩 1 条时自然退化为普通单曲行，无需维护易脏的冗余索引表。
4. **多选模式与合集折叠的联动**：
   - **防护**：进入多选模式时，合集卡左侧显示三态复选框（未选 / 部分选中 / 全选）；点击合集卡复选框一键勾选/取消全部分 P，展开后可对单个分 P 精细微调；批量「删除 / 加入歌单 / 加入队列 / 收藏」全部沿用现有批量接口无缝工作。
5. **补齐更新分 P（连载有声书追更场景）**：
   - **痛点**：有声书 UP 主今天发了 50P，下周更新到 60P；用户之前已经导入了 50P。
   - **防护**：在合集 `⋯` 菜单提供**「检查 / 补齐分 P」**动作——直接用合集 `bvid` 调起解析弹窗并自动标注哪些分 P 已在曲库、默认勾选新增未入库的 P51–P60，一键增量追更，绝不重复导入！
6. **B 站「视频合集（`ugc_season`，不同 `bvid` 组成连载）」**：
   - **现状确认**：B 站大量有声书分为两种形式——① **单视频多 P**（同 `bvid`，`data.pages` 数组，现有 `resolve_view` 已支持）；② **UP 主视频合集**（不同 `bvid`，`data.ugc_season.sections[].episodes[]`，目前 `resolve_view` 尚未解析）。
   - **防护与预留**：本次先在分组引擎与 `Track.extra` 中预留 `collectionId` / `collectionTitle` 扩展位；是否在本次同步接入 `ugc_season` 解析作为 `DEC-4` 交由用户拍板。

---

## 5. 待确认的关键设计决策（DEC-1 ~ DEC-4）

在正式启动代码实施前，请确认以下 4 项关键取舍（如无特殊偏好，可直接回复「按推荐方案执行」）：

| 编号 | 决策点 | 推荐方案 | 备选方案 |
| :--- | :--- | :--- | :--- |
| **`DEC-1`** | **Android 曲库顶栏与搜索布局** | **（推荐）极简单行顶栏 + 按需展开搜索**：平时仅露 `曲库 计数` + `🔍 ＋ ⋯` 三图标，下方 1 行随列表滚动的轻量筛选/播放条；低频工具（排序/多选/智能洗歌名）入 `⋯` 菜单 | 保留常驻迷你搜索条（~40dp），仅把右侧 3 按钮与 Chip 栏收敛 |
| **`DEC-2`** | **合集展开查看分 P 的交互形式** | **（推荐）原位手风琴展开 + 紧凑合集控制条**：点合集卡直接原位展开正序分 P（单开模式 + 懒加载 60fps；≥15 集时出现「搜分 P / 定位当前」），兼顾快捷预览与长有声书浏览，桌面端同款交互 | 点击合集卡进入独立二级详情页（Android）或右侧抽屉（Desktop），完全隔离主列表 |
| **`DEC-3`** | **有声书续播与多 P 入库默认行为** | **（推荐）开启断点续播 + 防随机打乱 + 默认不自动建歌单**：客户端本地记录合集听到的 `P 几 · 分:秒`，点击合集「续播」临时按集顺序连播（不改动全局播放模式）；多 P 导入默认仅作为曲库合集，不再默认勾「同时建同名歌单」 | 多 P 导入仍默认自动新建同名歌单（保留旧习惯，但歌单页仍会被多 P 塞满） |
| **`DEC-4`** | **B 站跨 BV 视频合集（`ugc_season`）范围** | **（推荐）先预留 `collectionId` 字段，优先把多 P 分集 + 拆章合集 + 双端曲库美学做到极致**；`ugc_season` 作为后续独立增强批次 | 本次一并作为 Batch C5 接入 B 站 `ugc_season` 跨 BV 合集解析与导入 |

---

## 6. 分批实施计划与行为级验收门禁

方案确认后，按依赖关系拆分为 **4 个核心批次（+ 1 个可选扩展批次）** 串行推进；每批实施完毕并通过独立验收门禁后再进入下一批。

### Batch C1：共享核心底座、FFI 透传与术语更新

- **涉及文件**：
  - `crates/biliwave-core/src/library.rs`（`import_tracks` 保持批量头部正序插入；`patch_track` 白名单增加 `album`；可选保留 `collectionId`/`collectionTitle`）
  - `crates/biliwave-ffi/src/lib.rs`（确认 `resolve_bilibili_url_json` 完整透传 `album`，同步重编 `android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so`）
  - `GLOSSARY.md`（补充 `Collection（合集）` 术语定义及与 `Playlist`、`PlayQueue` 的清晰边界）
- **行为级验收门禁**：
  1. `cargo test --workspace` 全绿，新增单测验证：批量导入 `[P1, P2, P3]` 后 `store.tracks()` 头部顺序严格为 `[P1, P2, P3]`；`patch_track` 更新 `album` 持久落盘；`library.json` 默认结构与现有契约不变。
  2. `pytest -q tests/contract --target=python` 与 `pytest -q tests/contract --target=rust` 双跑 100% 通过（38 路由冻结零偏差）。
  3. 核验 `arm64-v8a` 与 `x86_64` 两份 `libbiliwave_ffi.so` 时间戳与符号更新。

### Batch C2：Android 合集分组引擎、断点续播存储与多 P 导入全链路

- **涉及文件**：
  - `android/app/src/main/kotlin/com/biliwave/android/core/Models.kt`（`ResolvedBiliCandidate` 补齐 `album: String = ""`；新增 `LibraryEntry` / `LibraryCollection` / `CollectionProgress` 领域模型）
  - 新增 `android/app/src/main/kotlin/com/biliwave/android/core/LibraryCollectionGrouper.kt`（纯函数分组、标题推导、组内正/倒序、搜索命中自动展开、筛选退化）
  - 新增 `android/app/src/main/kotlin/com/biliwave/android/playback/CollectionProgressStore.kt`（节流断点存储与自动推进下一集）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt` & `PlaybackController.kt`（透传 `album`、合集续播/选集入队 + 防随机临时顺序覆盖、发现/收藏夹 `+` 多 P 探测弹窗、补齐缺失分 P、合集重命名与整集删除）
- **行为级验收门禁**：
  1. 新增纯 JVM 单元测试覆盖：同 `bvid` ≥ 2 自动成组、单 P 不成组、拆章与原视频分桶隔离、组内默认 `page ASC` 正序、旧库无 `album` 标题兜底、搜索命中书名与单集行为、断点续播保存/读回/集尾自动推进、全局 `shuffle` 下合集续播临时顺序播放并在切回音乐库后恢复全局模式。
  2. `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 0 错误通过。

### Batch C3：Android 曲库界面美学重构与合集展开交互

- **涉及文件**：
  - `android/app/src/main/kotlin/com/biliwave/android/ui/theme/Theme.kt` & `Color.kt`（新增柔和合集面片与轻分割视觉令牌，亮/暗色同步校准对比度）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/screens/LibraryScreen.kt`（极简单行顶栏、可展开内联搜索、滚动轻筛选/播放条、无边框通透单曲行、取消缓存整行染绿、叠层合集卡 + 原位扁平懒加载展开分 P、合集控制条与抽屉、2 段式单曲底部抽屉、多选合集三态复选框、新版多 P 导入弹窗与空态）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveApp.kt`（接入新回调与合集交互）
- **行为级验收门禁**：
  1. `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿。
  2. 静态与布局核查：顶栏固定区无多按钮挤压、单曲行无冗余边框与亮绿污染、200P 合集采用扁平 `LazyColumn` items 无嵌套滚动冲突、亮/暗双主题文字对比度合格。
  3. 构建 Debug APK（如有真机/模拟器则实装截屏视觉核验；无设备则标注为待真机渲染核验项）。

### Batch C4：Windows 桌面端曲库同步减负、合集折叠与断点续播

- **涉及文件**：
  - `web/index.html`、`web/app.js`、`web/style.css`
- **具体改造**：
  - 实现 JS 版 `groupTracksForLibrary`（与 Android 口径完全一致）及原位合集展开行、合集控制条与合集右键菜单；
  - `featuredShelf`（最近加入）改为按单曲/合集单元去重，消除同封面刷屏；
  - `getVisibleTracks()` 补齐 `album` 搜索与命中分 P 自动展开；
  - 精简 `stage-top-actions`（仅空库显示）与 `header-controls`（低频整理入 `⋯` 菜单）；
  - 发现/搜索/收藏夹点 `+` 探测多 P 并引导整集入库；接入 `localStorage` 合集断点续播与防随机保护。
- **行为级验收门禁**：
  1. `node --check web/app.js` 语法检查通过，并补充 JS 队列/合集分组纯函数离线自动化测试（Node 运行断言）。
  2. `cargo test --workspace`、`cargo test --manifest-path desktop/src-tauri/Cargo.toml`、`pytest -q tests/contract --target=python`、`pytest -q tests/contract --target=rust`、`.\scripts\check_versions.ps1` 全量通过。
  3. 在桌面界面核查空态、单曲、多 P 合集折叠/展开、最近加入去重、搜索命中与断点续播渲染效果。

### Batch C5（可选，取决于 `DEC-4`）：B 站跨 BV 视频合集（`ugc_season`）支持

- 若维护者拍板 `DEC-4` 纳入本轮，则扩展 `biliwave-core::bilibili::client::resolve_view` 可选识别 `ugc_season`，写入 `collectionId = "bili_season_<season_id>"` 与 `collectionTitle`，由 Batch C2/C4 已建好的分组引擎零额外 UI 成本直接承接。
