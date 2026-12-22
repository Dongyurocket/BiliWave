# BiliWave 设置页心智减负与「曲库 / 歌单 / 播放队列」及循环随机体系优化方案

- **状态**：方案已确认（`DEC-A` ~ `DEC-E` 全部按推荐方案执行），**Batch P1–P4 及 Android `.so` 重编已全部独立验收通过**（改动保留在工作区待维护者审查提交）
- **规划日期**：`2026-12-22`
- **主战场与覆盖范围**：以 **Android 原生端（`android/`）**为主，同步排查并拉齐 **Windows 桌面端（`web/`）** 与 **共享契约层（`crates/biliwave-core`、`GLOSSARY.md`）** 的同类体验问题。
- **契约约束**：严格遵循 [ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)，保持 `server.py` 只读基线不变、`library.json` v1 Schema 100% 向前兼容、MIT 开源署名与许可展示合规不降级。

---

## 0. 执行摘要与优化收益对照

经过对 Android 端（`SettingsScreen.kt`、`LibraryScreen.kt`、`PlaylistsScreen.kt`、`PlayerComponents.kt`、`PlaybackQueue.kt`、`PlaybackController.kt`、`BiliWaveViewModel.kt`）与 Windows 桌面端（`web/index.html`、`web/app.js`）的逐行核查，本次聚焦的两类核心体验痛点及其改造目标如下：

| 维度 | 当前现状（实测源码统计） | 优化目标（方案估值） |
| :--- | :--- | :--- |
| **Android 设置主页复杂度** | 6 张平铺大卡片，首屏到文末共露 **13 个操作按钮 + 3 个开关 + 8 个 Chip + 16 段说明小作文** | 重构为 **1 顶部紧凑账号条 + 3 极简分组列表**；主页收敛至 **3 个开关 + 1 组主题芯片 + 4 行轻量入口**，低频项收进底部抽屉 |
| **Android 设置页技术术语泄露** | 直接暴露 `Android Keystore`、`AES-GCM`、`Media3 SimpleCache`、`DASH`、`LRU`、`library.json v1`、`SESSDATA / biliJct`、`Rust UniFFI`、`Compose` 等工程词汇 | 一级界面 **0 工程实现术语**，统一使用自然简体中文（技术细节仅在“关于/排障”内按需展示） |
| **Windows 设置弹窗减负** | 入口名为 `原盘直通`（名实不符），内含 1 块无交互纯说明书、重复的 `SESSDATA` 输入框、顶置的 `yt-dlp.exe` 极客项 | 入口正名为「设置」，删除纯说明块与重复 Cookie 框，拆分为「常规与缓存」+ 默认折叠的「高级选项」 |
| **三列表概念与术语统一** | 桌面侧栏把歌单叫「播放列表」、沉浸页叫「播放队列」；Android 队列藏在全屏页里且无来源提示、无快捷播放/插队/存为歌单 | 全端停用歧义词「播放列表」，统一 **曲库（总仓库）/ 歌单（持久化合集）/ 播放队列（临时待播表）**；补齐上下文流转闭环 |
| **循环 / 随机播放体系** | ① `sequence` 标“顺序播放”实为列表循环，**双端均缺“播完停止”**；② 桌面随机为无记忆盲抽且“上一首”错乱；③ Android 队列弹窗与洗牌顺序脱节；④ 歌单无法设默认循环/随机；⑤ Android 冷启动未读取已保存的 `last_queue_ids` | ① 升级 **4 态模式**（列表循环 / 随机播放 / 单曲循环 / 顺序播完停止）；② 双端统一 **Fisher-Yates 真洗牌 + 所见即所得队列 + 历史上一首**；③ 支持**歌单级可选默认播放模式**；④ 补齐冷启动队列恢复 |

---

## 1. 问题一：设置页面心智减负与分层重构方案

### 1.1 现状诊断（源码级证据）

#### A. Android 端 `SettingsScreen.kt`（659 行）的 6 大心智负担根因

1. **所有低频与一次性操作全部平铺在一级页面，主次失衡**
   - 当前 `SettingsScreen.kt:144-418` 依次平铺 6 张同等高度和视觉权重的 `GlassCard`：账号、外观与主题、音质与离线缓存、跨端曲库互通、后台与锁屏不断流提示、关于 BiliWave。
   - 用户只是想改个主题或清理缓存，却要在满屏文字里翻越「跨端脱敏 JSON 粘贴」「国产 ROM 电池优化说明」「原作者致谢 + 5 个外链/协议按钮」。
   - 单单「关于 BiliWave」一张卡片（`L373-418`）就堆了 **4 段文字 + 5 个按钮**（`GitHub 仓库`、`问题反馈 (Issues)`、`原作者 B 站主页`、`查看 LICENSE`、`查看 NOTICE`）。
2. **大量底层技术实现词汇直接面向普通听歌用户**
   - `L149`：`哔哩哔哩账号（Android Keystore 加密存储）`
   - `L184`：`敏感 Cookie 经 AES-GCM 加密，不入日志、云备份与导出`
   - `L225`：`支持亮/暗色语义主题与系统栏图标自适应对比度`（开发者验收口径，非用户语言）
   - `L259`：`音质与离线缓存（Media3 SimpleCache）`
   - `L265`：`开启后优先请求最高可用 B 站 DASH 音质`
   - `L276`：`缓存容量上限（LRU 自动淘汰）`
   - `L317/322/335`：`跨端曲库互通（library.json v1）`、`导出与导入均自动脱敏清除 SESSDATA / biliJct`、`查看 / 粘贴脱敏 JSON 文本`
   - `L351`：`BiliWave 使用 AndroidX Media3 前台媒体服务保活`
   - `L378`：`版本：v2.0.1 · Rust UniFFI · Android Media3 + Compose`
3. **控件状态存在语义重叠与无效暴露**
   - `L269-292`：「边播边缓存」开关（`autoCache`）关闭时，下方依然展示整行 `缓存容量上限` 的 5 个 Chip（且 `CACHE_LIMIT_OPTIONS_MB` 里包含 `0 = 不缓存`）。用户需要思考「关闭边播边缓存」和「把上限设为不缓存」有什么区别。
4. **账号区主次操作未按登录态收敛**
   - `L202-214`：无论是否登录，都并列展示「扫码登录」「Cookie 登录」两个大按钮。实际上已登录态核心诉求是确认当前账号/会员状态和退出/切换，而 Cookie 手动粘贴仅属于小众备用登录通道。
5. **交互形式过于“表单化/卡片堆砌”，缺少移动端标准的「分组列表行」范式**
   - 每项设置都配 1~2 行长解释，导致单页滚动高度过长、视觉扫视效率低，无法一眼定位目标项。

#### B. Windows 桌面端（`web/index.html:105-108, 504-570`）同步排查结果

桌面端虽然已经使用弹窗收纳，但同样存在 **4 处明显的心智负担与结构冗余**：

1. **入口文案名实不符**：侧栏左下角设置入口按钮（`web/index.html:105-108`）显示 `原盘直通`，弹窗标题（`L508`）写 `音质与无损设置`，用户想找“最小化到托盘 / 快捷键 / 缓存上限”根本想不到要点「原盘直通」。
2. **首块卡片无任何交互控件**：`L514-517` 的「原盘直通输出（无重采样）」是一整块纯说明文字，白白占据弹窗黄金第一屏。
3. **登录凭据输入框与账号弹窗重复**：点击左下角账号卡已有完整的「手机扫码 / 贴 Cookie 免扫码」（`L573-630`），设置弹窗（`L518-522`）又重复放了一整块「解锁 B 站大会员 Hi-Res 无损 FLAC（可选）」+ `SESSDATA` 密码框 + 技术存储说明（`Windows DPAPI` / `data/library.json`）。
4. **极客高级项顶置**：绝大多数用户用不到的 `外部 yt-dlp.exe 路径`（`L523-527`）排在「离线缓存空间」「系统托盘」「全局快捷键」前面，喧宾夺主。

---

### 1.2 设置页重构四项设计准则

1. **频率分层（80/20 原则）**：一级页面只保留高频、常看、开关即生效的设置；低频操作（备份导入、电池保活、开源致谢与协议、文本粘贴）收进轻量列表行，点击拉起 `ModalBottomSheet`（或子页）。
2. **去工程术语（人话准则）**：一级界面全面移除 `Keystore / AES-GCM / SimpleCache / DASH / LRU / UniFFI / Compose / DPAPI / SESSDATA` 等底层词，改用听歌用户一眼秒懂的表达。
3. **状态联动（消歧义）**：互斥或从属选项按条件展开（例如「边播边缓存」关闭时隐藏容量上限，且将上限选项移除重复的 `0 MB`，仅保留 `300 MB / 500 MB / 1 GB / 不限制`）。
4. **统一文字与控件标尺**：全设置页统一采用 3 级字号（分组标题 `labelMedium` / 列表主标题 `bodyLarge` / 辅助摘要 `bodySmall`）与统一的行高（最小 `52dp` 可点击区域），避免同一卡片内混用多种按钮样式。

### 1.3 Android 设置页重构架构与页面布局

```mermaid
flowchart TB
    ROOT["Android 设置主页 (SettingsScreen)"]

    ROOT --> ACC["顶部：账号摘要卡（单行紧凑）"]
    ROOT --> G1["分组 1：播放与缓存"]
    ROOT --> G2["分组 2：外观"]
    ROOT --> G3["分组 3：数据与关于"]

    ACC -->|"未登录：点击登录"| SHEET_LOGIN["登录抽屉：主推「扫码登录」+ 折叠「其他方式：Cookie 登录」"]
    ACC -->|"已登录：昵称 + 会员徽章 + 切换/退出"| SHEET_LOGIN

    G1 --> R1["高音质优先（开关：有会员时自动选 Hi-Res/无损）"]
    G1 --> R2["边播边缓存（开关）"]
    R2 -->|"仅开启时展开"| R2A["缓存上限（点击切换：300MB / 500MB / 1GB / 不限制）"]
    G1 --> R3["已占用缓存 XX MB · 「清理」文本按钮"]

    G2 --> R4["主题外观（一行紧凑分段：跟随系统 / 浅色 / 深色）"]
    G2 --> R5["跟随壁纸取色（Android 12+ 开关）"]

    G3 --> R6["曲库备份与恢复  ›"]
    G3 --> R7["后台播放保护  ›"]
    G3 --> R8["关于 BiliWave（右侧显示 v2.0.1） ›"]

    R6 --> SHEET_BACKUP["底部抽屉：导出到文件 / 从文件导入 + 折叠区「高级：JSON 文本」"]
    R7 --> SYS_BAT["简洁提示弹窗或直接跳转系统电池优化页"]
    R8 --> SHEET_ABOUT["底部抽屉/子页：版本号、维护者 Dongyurocket、GitHub Issues、原作者致谢、MIT LICENSE / NOTICE 原文"]
```

#### Android 设置页文案前后对照表（去术语化核查）

| 设置项 | 改造前文案（现状） | 改造后文案（建议） | 承载层级 |
| :--- | :--- | :--- | :--- |
| 页面副标题 | `账号安全、外观主题、音质缓存与双端歌单互通` | **移除副标题**（标题「设置」本身足够清晰，减少首屏噪音） | 一级页头 |
| 账号区块 | `哔哩哔哩账号（Android Keystore 加密存储）` + `敏感 Cookie 经 AES-GCM 加密，不入日志、云备份与导出` | 顶卡直接展示头像 + `登录 B 站账号`（副文：`解锁 Hi-Res 音质与个人收藏夹`）或已登录 `昵称 · 大会员`（副文：`本地安全保存，仅用于音频与收藏夹`） | 一级顶卡 |
| 音质开关 | `优先 Hi-Res / Dolby 无损流` / `开启后优先请求最高可用 B 站 DASH 音质` | `优先无损音质` / `自动选择最高可用音质（Hi-Res 需大会员）` | 一级分组 1 |
| 缓存开关 | `边播边缓存` + 常驻 `缓存容量上限（LRU 自动淘汰）`（含 `不缓存`） | `边播边缓存` / `播放过的歌曲自动存本地，断网可听`；**开启后才显示** `缓存上限` 行（右侧显示当前值如 `500 MB >`，点选 `300 MB / 500 MB / 1 GB / 不限制`） | 一级分组 1 |
| 外观主题 | `外观与主题` + `支持亮/暗色语义主题与系统栏图标自适应对比度` + `Material You 动态取色` | `主题模式`（直接一行 3 选分段按钮：`跟随系统` / `浅色` / `深色`，无需废话副标题）；`壁纸动态取色`（仅 Android 12+ 显示） | 一级分组 2 |
| 曲库互通 | `跨端曲库互通（library.json v1）` + 3 个按钮平铺 | 一级仅 1 行：`曲库备份与迁移`（副文：`与桌面端互通歌单，不含账号凭据`）`>`；点开抽屉为「导出备份文件」「导入备份文件」+ 折叠「高级：手动复制/粘贴 JSON」 | 二级抽屉 |
| 后台保活 | 整张卡片 + `BiliWave 使用 AndroidX Media3 前台媒体服务保活...` | 一级仅 1 行：`后台播放保护`（副文：`防止息屏被系统清理中断`）`>`；点击直接打开系统电池优化页（不可用时弹简洁提示） | 一级行直达 |
| 关于页 | 整张大卡片 + 4 段文字 + 5 个大按钮 | 一级仅 1 行：`关于 BiliWave`（右侧 `v2.0.1 >`）；点开抽屉完整保留维护者 `Dongyurocket`、Issues、原作者致谢与 `MIT LICENSE` / `NOTICE` 原文查阅（合规 100% 不打折） | 二级抽屉 |

> **关键效果**：Android 设置主页从「滑 2~3 屏才能看完的 6 张说明书卡片」瘦身为**一屏内基本完整可见的轻量列表**，视觉焦点清晰，且**没有任何一项原有功能或 MIT 合规展示被删减**。

### 1.4 Windows 桌面端设置弹窗同步精简方案（`web/index.html` + `web/app.js`）

1. **侧栏入口正名**：`#openSettingsBtn` 保留左侧音质状态小圆点，但主文案改为 **`应用设置`**（或拆为纯状态胶囊 + 独立齿轮设置按钮），不再让用户对着「原盘直通」猜设置入口在哪里。
2. **弹窗结构瘦身为 2 段 + 1 折叠**：
   - 弹窗标题统一为 **`设置`**。
   - **删除**原第一块无交互的「原盘直通输出（无重采样）」纯文字块（在音质状态小标签 hover/tooltip 中保留一句话说明即可）。
   - **删除**弹窗内重复的 `SESSDATA` 密码输入框；改为一行紧凑的「B 站账号状态」行（显示 `已登录：xxx` 或 `未登录` + 按钮 `管理登录`，点击直接复用现有 `#loginModal` 的扫码/Cookie 登录，消除双入口分裂）。
   - **常规设置区**（核心高频 3 项，一目了然）：
     1. `离线缓存`：当前占用 + 上限下拉框（`不缓存 / 300 MB / 500 MB / 1 GB / 不限制`）+ `清理` 按钮；
     2. `关闭窗口时最小化到托盘`（桌面端专属开关）；
     3. `全局后台快捷键`（桌面端专属开关 + 简明冲突状态徽标）。
   - **高级选项（默认折叠 `<details>`）**：收纳 `外部 yt-dlp.exe 路径`（仅对需要解析 YouTube 等站外链接的进阶用户展示）。

---

## 2. 问题二：「曲库、歌单、播放队列」三者关系与循环 / 随机播放体系优化

### 2.1 现状诊断：为什么现在感觉混乱、不好用？

#### 1. 概念命名撞车 & 职责边界不清
- **桌面端命名自相矛盾**：`web/index.html:70` 把左侧自建歌单区命名为 **`播放列表`**，但旁边的 `+` 按钮提示 **`新建歌单`**，全屏沉浸页里又有一个 **`播放队列`**（`L391`）。用户同时面对「播放列表」「歌单」「播放队列」「全部音乐」四个词，极易混淆。
- **Android 端三者割裂、缺乏上下文反馈**：
  - 点击曲库里某首歌（`BiliWaveViewModel.kt:464-469`）时，后台静默把当前筛选后的曲库列表替换成播放队列；点击歌单里某首歌（`L471-480`）时，静默把该歌单替换成队列；点击发现页「导入并播放」（`L453`）时，又静默把**全曲库**替换成了队列。
  - **界面上从未告诉用户当前队列来自哪里**（全部曲库？仅收藏？离线已缓存？某个歌单？），用户切歌时不知道下一首会从哪冒出来。
  - **播放队列入口过深**：Android 端 `MiniPlayerBar`（`PlayerComponents.kt:112-191`）只有「播放/暂停」和「下一首」，没有队列按钮；用户必须先点开全屏播放页，再点右下角图标，才能打开一个狭窄的 `AlertDialog`（`L797-878`）。
  - **桌面端队列只能看后 11 首**：`web/app.js:1294` 写死 `state.queue.slice(state.currentIndex + 1, state.currentIndex + 12)`，既看不到当前曲目与完整列表，也不能删除队列曲目、清空队列或从 Dock 直接呼出队列。

#### 2. 列表间缺少高频操作流转
- **Android 曲库页（`LibraryScreen.kt`）**：缺少顶部「播放全部」「随机播放」快捷条；单曲行塞了「收藏」「加入歌单」「删除」3 个图标，却**缺少「下一首播放（插队）」「加入播放队列末尾」**。
- **Android 歌单页（`PlaylistsScreen.kt`）**：每个歌单头上有播放/重命名/删除/展开 4 个图标，却**缺少「随机播放歌单」「将歌单追加到当前队列」**，也看不出当前正在播的是哪个歌单。
- **Android 队列弹窗（`PlaybackQueueDialog`）**：仅支持点选切歌和单条移除，**缺少在队列内切换循环/随机模式、清空队列、将当前队列「另存为歌单」**。
- **冷启动队列断链（代码实测缺口）**：`PlaybackController.kt:1117-1130` 每次切歌都会往 `SharedPreferences("biliwave_playback_state")` 写入 `last_queue_ids` 和 `last_index`，但全仓**没有任何地方读取它们**！App 被清理重启后，上次听到一半的队列凭空消失。

#### 3. 循环与随机播放机制的 5 处真实缺陷
1. **`sequence` 名实不符，且双端完全没有“播完列表自动停止”**：
   - Android `Models.kt:34` 显示 `"顺序播放"`，但 `PlaybackController.kt:841-844` 实际设为 `Player.REPEAT_MODE_ALL`（播到最后一首自动回第一首，其实是**列表循环**）；
   - 桌面端 `web/app.js:1648` 写死 `if (idx >= state.queue.length) idx = 0`，同样无法播完自动停止。
2. **缺少“顺序播完停止”这一基础听歌场景**：听一张专辑、一段 50 分钟合集、或睡前歌单时，播完最后一首希望自然停下，现在只能硬配定时关闭或任其无限循环。
3. **桌面端随机播放是“无记忆盲抽”，且点「上一首」错乱**：
   - `web/app.js:1758-1761` 每次随机只保证不等于当前曲目，极易在短时间内反复抽中同一首歌；
   - `web/app.js:1767-1776` 的 `playPrev()` 在随机模式下竟然执行 `currentIndex - 1`，用户刚随机听到一首好歌，想按上一首回听刚才那首，却跳到了顺序表的上一行！
4. **Android 随机模式下“队列弹窗顺序 ≠ 实际播放顺序”**：
   - `PlaybackController.kt:850` 开启了 ExoPlayer 原生 `shuffleModeEnabled = true`，但 `PlaybackQueueDialog` 渲染的是未洗牌的 `playback.queue.items`。用户看着队列里下一首是《A》，点下一首实际放的是《G》，所见与所得割裂。
5. **无法为特定歌单记住循环/随机偏好**：
   - 比如“专注/助眠歌单”希望每次打开都按顺序播完停止，“通勤歌单”希望默认随机播放，目前每次切换歌单都要手动去调全局播放模式。

---

### 2.2 清晰的三者产品关系模型（核心心智统一）

全端统一收敛为以下 **3 个零歧义概念**（彻底废弃「播放列表」这一容易把歌单和队列混为一谈的旧词）：

| 规范中文名 | 英文/领域词 | 角色定位 | 数据性质与生命周期 | 删除/修改的影响边界 |
| :--- | :--- | :--- | :--- | :--- |
| **曲库** | Library（`tracks`） | **总仓库 / 唯一实体源** | 持久化在 `library.json`，存放所有 B 站与本地曲目及其元数据（收藏、缓存、裁剪、歌词偏移） | 在曲库中删除曲目 → **级联**从所有歌单和当前播放队列移除 |
| **歌单** | Playlist（`playlists`） | **持久化主题合集** | 持久化在 `library.json`，仅保存有序 `trackIds` 引用（一首歌可同时在多个歌单中）与可选的 `defaultPlayMode` | 从歌单移除曲目或删除整个歌单 → **绝不删除曲库原曲目** |
| **播放队列** | Play Queue | **当前会话的临时待播排班表** | 会话态（轻量持久化上次队列快照用于冷启动续接），记录「队列来源标签 + 原始序/洗牌序 + 当前位置 + 当前循环/随机模式」 | 在队列中插队、移除、洗牌、清空 → **绝不改动原歌单与曲库**；反过来可一键「另存为歌单」沉淀为持久化歌单 |

```mermaid
flowchart LR
    subgraph LIB["曲库 Library（总仓库 · 实体唯一来源）"]
        ALL["全部曲目"]
        FAV["筛选：我喜欢"]
        CACHE["筛选：离线已缓存"]
        SEARCH["筛选：曲库搜索结果"]
    end

    subgraph PL["歌单 Playlist（持久化引用合集 · 仅存 trackIds）"]
        PL1["自建歌单 A（可配默认模式：如随机）"]
        PL2["自建歌单 B（默认：跟随全局）"]
    end

    subgraph QUEUE["播放队列 Play Queue（当前播放排班表）"]
        QMETA["队列来源徽标 + 播放模式（4态）"]
        QLIST["实际待播序列（顺序 / Fisher-Yates 洗牌序）"]
    end

    LIB -->|"加入歌单（引用，不复制）"| PL
    ALL -->|"播放全部 / 随机播放 / 点曲目"| QUEUE
    FAV -->|"播放全部 / 随机播放"| QUEUE
    CACHE -->|"播放全部 / 随机播放"| QUEUE
    PL1 -->|"播放 / 随机 / 追加到队列"| QUEUE
    ALL -.->|"单曲：下一首播放 / 加到队尾"| QUEUE
    PL1 -.->|"单曲：下一首播放 / 加到队尾"| QUEUE
    QUEUE -->|"一键：另存为新歌单"| PL
```

#### 一句话向用户解释三者关系（可用于空态引导）
> **曲库**装你收藏的所有歌；**歌单**是你长期整理的分类合集；**播放队列**是此刻正在排队的歌，怎么插队、清空都不会影响曲库和歌单。

---

### 2.3 循环与随机播放体系优化方案

#### A. 全局播放模式升级：4 态清晰语义（推荐方案 M1，对比备选 M2）

| 方案 | 模式构成 | 优点 | 缺点 | 适用评估 |
| :--- | :--- | :--- | :--- | :--- |
| **方案 M1（推荐）：4 态单按钮循环** | ① **列表循环**（默认，`list_loop`，兼容旧 `sequence`）<br>② **随机播放**（`shuffle`，真洗牌且整轮循环）<br>③ **单曲循环**（`single`）<br>④ **顺序播完停止**（`order_once`） | 保持播放器控制栏简洁（仅 1 个按钮），覆盖 99% 听歌诉求，彻底消除「顺序播放实为列表循环」的误导，心智负担最低 | 无法表达极小众的「随机播完一遍停止」组合 | **强烈推荐**：兼顾精简与完备，且队列抽屉内用「图标 + 中文名」直接展示当前模式，零猜测成本 |
| **方案 M2（备选）：双开关解耦**（Apple Music / Spotify 模式） | 独立「随机开关（开/关）」× 独立「循环按钮（不循环 / 列表循环 / 单曲循环）」= 6 种组合 | 表达能力最全，支持「随机不循环」与「随机循环」 | 控制栏多占 1 个主按钮位置，手机窄屏播放页与桌面 Dock 需重排运输栏 | 若您非常需要「随机播完一遍就停」，可选此方案（见第 4 章 `DEC-A`） |

**推荐方案 M1 下 4 态行为精确规范（双端完全一致）：**

| 模式枚举（内部 wire 值） | 用户可见中文名 | 播完当前曲目（自动推进） | 用户点「下一首」 | 用户点「上一首」（≤3s 时） | Android ExoPlayer 映射 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `list_loop`（兼容读取旧 `sequence`） | **列表循环** | 下一首；队尾自动回第 1 首 | 下一首（队尾回第 1 首） | 上一首（队首回队尾） | `REPEAT_MODE_ALL` + 顺序队列 |
| `shuffle` | **随机播放** | 洗牌序下一首；一轮播完自动重洗牌并从头循环 | 洗牌序下一首 | **洗牌序上一首（严格回退刚才听过的歌）** | `REPEAT_MODE_ALL` + **显式洗牌队列**（`shuffleModeEnabled = false`，见下节） |
| `single` | **单曲循环** | 重播当前曲目（遵守 `trimStart`） | 切到列表下一首并保持单曲循环 | 切到列表上一首并保持单曲循环 | `REPEAT_MODE_ONE` |
| `order_once` | **播完停止** | 下一首；**队尾播完后自动暂停**并提示“本列表已播放完毕” | 下一首（队尾时提示已是最后一首或停在队尾） | 上一首（队首时重播当前曲目） | `REPEAT_MODE_OFF` + 顺序队列 |

#### B. 关键引擎改造：显式 Fisher-Yates 真洗牌队列（所见即所得）

> **核心架构洞察**：不要把洗牌黑盒交给 ExoPlayer 内部的 `shuffleModeEnabled = true` 或桌面端无记忆 `Math.random()`，而是由 **队列模型层（Android `PlaybackQueue` / 桌面 `queueEngine`）统一维护双层序**：
> - `originalItems: List<TrackItem>`（原始顺序，保留列表原貌）
> - `activeItems: List<TrackItem>`（当前生效播放序；顺序/循环/单曲态下等于 `originalItems`，随机态下为以当前播放曲目固定在首位 `index = 0`、其余曲目经 Fisher-Yates 洗牌生成的确定序列）

这样同步推送 `activeItems` 给 Media3 `ExoPlayer`（保持 `shuffleModeEnabled = false`）和桌面 `state.queue` 后，一次性解决 **5 个老大难问题**：
1. **队列抽屉所见即所得**：随机模式下打开队列，看到排在下面第 1、2、3 首是谁，下一首就确定放谁，还可以直接点选或移除。
2. **真正不重复遍历**：100 首歌听完 100 首才会重洗牌进入下一轮（且新一轮首曲避开上一轮尾曲）。
3. **「上一首」真正回退历史**：点上一首准确回到刚才随机播过的上一首歌，锁屏/蓝牙耳机上一曲也 100% 一致。
4. **随时插队「下一首播放」不穿帮**：在随机模式下对某首歌点「下一首播放」，直接插入 `activeItems[currentIndex + 1]`，下一首必定播它！
5. **切回顺序模式无缝衔接**：关闭随机后用 `originalItems` 还原顺序，并自动定位到当前正在播放曲目的新索引，**不中断当前正在播放的音频流**（Android 可通过 `MediaController` 替换当前曲目前后的 MediaItems 实现无感重排，避免音频卡顿重缓冲！）。

#### C. 歌单级“默认循环/随机偏好”（回答“列表能否单独设置循环/随机”）

建议采用 **「全局播放模式为主 + 歌单级可选覆盖」** 的轻量化设计：
- **默认行为（零负担）**：新建和既有歌单的默认模式均为 **「跟随全局」**，普通用户完全不用操心。
- **按需定制**：在歌单的「更多设置」里，可为该歌单单独指定默认播放模式（`跟随全局` / `列表循环` / `随机播放` / `单曲循环` / `播完停止`）。
- **触发时机与优先级**：
  - 当用户点击该歌单的「顺序播放」或点开歌单内曲目启动播放时：若歌单设置了专属模式（非「跟随全局」），自动切换到该模式并轻提示（如 `已按歌单偏好切换为：播完停止`）；
  - 当用户明确点击该歌单的「随机播放」按钮时：用户显式意图优先，直接以随机洗牌启动；
  - 播放过程中，用户随时可在播放器或队列抽屉里手动切换模式，仅影响当前会话，不会偷偷改写歌单配置。
- **跨端持久化**：存在 `Playlist` 的可选扩展字段 `defaultPlayMode`（仅在非「跟随全局」时写入 `library.json`，利用 `crates/biliwave-core` 已有的 `#[serde(flatten)] extra` 透传），与 `library.json` v1 100% 向前兼容。

---

### 2.4 Android 端与桌面端三列表交互补齐细则

#### A. Android 端具体交互升级

1. **MiniPlayer 直达队列抽屉（`PlayerComponents.kt`）**
   - 在 `MiniPlayerBar` 右侧保留「播放/暂停」，增加「播放队列」图标按钮（`Icons.AutoMirrored.Rounded.QueueMusic`）（若宽度紧凑，可保留「播放/暂停 + 播放队列」，「下一首」保留在全屏页/通知栏或三图标紧凑排布，均满足 `≥44dp` 触控区）。
   - 将原 `PlaybackQueueDialog`（狭小 `AlertDialog`）升级为 **`ModalBottomSheet` 播放队列抽屉**（无论从 MiniPlayer 还是全屏播放页打开，体验完全统一）：
     - **抽屉头部**：左侧显示 **模式切换胶囊**（图标 + 中文模式名，如 `列表循环` / `随机播放` / `播完停止` + 总曲数），下方一行副标显示 **队列来源**（如 `来自歌单：通勤精选` / `来自曲库：仅看收藏`）；右侧提供「另存为歌单」与「清空队列」图标按钮（清空带二次确认）。
     - **抽屉列表**：打开时自动滚动定位到当前播放曲目；当前项高亮显示「正在播放」状态；每行支持点击切歌、右侧 `×` 移出队列。
2. **曲库页（`LibraryScreen.kt`）增加播放工具条与行操作收敛**
   - 在筛选芯片行下方增加一行轻量 **「列表播放条」**：
     - 左侧主操作：`播放全部（N）`、`随机播放`（自动作用于当前筛选态：全部 / 仅收藏 / 离线已缓存 / 搜索结果，启动后给队列打上精确来源标签，如 `来自曲库 · 离线已缓存`）。
   - 曲目行（`TrackRowCard`）右侧操作收敛：
     - 保留高频的「收藏心形」按钮，把其余操作统一收进一个 **`⋮` 更多菜单**（或底部动作面板）：
       - `下一首播放`（插队到 `currentIndex + 1`，若当前无队列则直接播放）
       - `加入播放队列末尾`
       - `加入歌单…`（弹出歌单选择列表，支持快捷新建歌单）
       - `从曲库删除`（危险项红色样式 + 二次确认）
     - 既解放了每行横向空间、让歌名显示更完整，又自然补齐了「曲库 → 队列」的核心衔接！
3. **歌单页（`PlaylistsScreen.kt`）增强播放与来源联动**
   - 歌单卡片新增 **正在播放高亮徽标**（当当前队列来源 `sourceId == playlist.id` 时显示轻柔高亮标签 `播放中`）。
   - 歌单展开后，在曲目列表顶部增加一行轻量 **「歌单操作条」**：`顺序播放`、`随机播放`、`加入队列`、`更多（重命名 / 歌单默认播放模式 / 删除）`。
   - 歌单卡片收起态的右侧图标收敛为「播放」「展开/收起」+「`⋮` 更多」（不再横排 4 个拥挤的小图标），减少误触。
   - 歌单内单曲行点击「`⋮` 更多」支持：`下一首播放`、`加入播放队列末尾`、`移出本歌单`（清晰提示“仅移出歌单，不删曲库”）。
4. **冷启动恢复上次播放队列（补齐现有断链）**
   - 复用 `PlaybackController.kt:1117` 已有的 `PREFS_PLAYBACK_STATE`，补存 `last_queue_source_label`、`last_queue_source_id`、`last_play_mode`；
   - 在 `BiliWaveViewModel.refreshAll()` 首次加载曲库完毕、且 `PlaybackController` 当前队列为空且后台无活服务时，按保存的 `last_queue_ids` 映射回最新 `TrackItem` 静默恢复到**暂停态**（不自动出声惊扰用户，但 MiniPlayer 立即可见，点一下就能接着上次的歌单/队列继续听）。

#### B. Windows 桌面端同步拉齐（`web/index.html` + `web/app.js`）

1. **术语正名**：左侧栏 `web/index.html:70` 将 `播放列表` 改为 **`自建歌单`**，与「全部音乐 / 我喜欢 / 离线已缓存（曲库视图）」和「播放队列」清晰区分。
2. **4 态播放模式 + Fisher-Yates 真洗牌**：
   - 将 `web/app.js:3601` 的 `order` 升级为 `["list_loop", "shuffle", "single", "order_once"]`（兼容读取旧值 `"sequence"` 映射为 `"list_loop"`）；
   - `playPrev()` 在随机模式下真正回退洗牌历史；`order_once` 在队尾播完后停止播放并提示，不再死循环回第 1 首；
   - 更新 `playModeBtn` 图标与悬浮提示文字，支持点击切换 4 态。
3. **队列抽屉升级**：
   - 在底部 Dock 右侧新增「播放队列」按钮（一步滑出/展开队列侧抽屉），并同步升级沉浸页的「播放队列」标签页：
     - 取消仅切片后 11 首的限制，改为展示完整队列（含队列来源标签、当前播放高亮、单条移除、`清空队列`、`另存为歌单`）。
   - 歌单页顶部增加可选「默认播放模式」设置入口（与 Android 共用 `Playlist.defaultPlayMode` 字段）。

---

## 3. 数据契约、兼容性与文档边界核查

| 层次 / 文件 | 涉及变化 | v1 契约兼容性评估 |
| :--- | :--- | :--- |
| `library.json` → `settings.playMode` | 新增标准值 `"list_loop"`、`"order_once"`，沿用 `"single"`、`"shuffle"` | **100% 兼容**：`crates/biliwave-core/src/library.rs:1310` 对 `playMode` 按任意字符串读写，默认新建仍可保持 `"sequence"`（避免破坏 `tests/contract/routes_snapshot.json:65` 基线快照），双端将 `"sequence"` 与 `"list_loop"` 均等价解析为「列表循环」。 |
| `library.json` → `playlists[].defaultPlayMode` | 可选字段（值为 `"list_loop" \| "shuffle" \| "single" \| "order_once"`；跟随全局时不写入或删除该键） | **100% 兼容**：`crates/biliwave-core/src/library.rs:441` 的 `Playlist` 已具备 `#[serde(flatten)] pub extra: BTreeMap<String, Value>`，旧版解析器自动忽略未知键，新版透传保留。`PATCH /api/playlists/{id}`（Rust 端与 FFI `update_playlist_json`）只需扩展可选字段即可，**不新增/修改 38 条路由集合**。 |
| `server.py` 与 `tests/contract/` | **零修改 `server.py`**；双跑契约测试保持全绿 | 严格遵守 `ADR-002` 与 `AGENTS.md` 红线。 |
| `GLOSSARY.md` | 新增 **PlayQueue（播放队列）**、**PlayMode（播放模式）** 词条，并在 **Playlist（歌单）** 中注明全端禁用歧义称呼「播放列表」 | 同步统一双端领域术语。 |

---

## 4. 待维护者拍板的关键决策清单（DEC）

动手改代码前，请您确认以下 **5 项关键取舍**（标注「推荐」为本方案默认选项）：

| 编号 | 决策议题 | 推荐方案（选项 1） | 备选方案（选项 2） |
| :---: | :--- | :--- | :--- |
| **DEC-A** | **全局播放模式形态** | **4 态单按钮循环**：`列表循环 → 随机播放 → 单曲循环 → 播完停止`（最简、不增加主控栏按钮数，队列抽屉内带中文名） | **双开关解耦**（独立「随机开关」+「不循环 / 列表循环 / 单曲循环」3 态，支持「随机播完一遍停」，但控栏多 1 个按钮） |
| **DEC-B** | **歌单级「默认循环/随机偏好」** | **支持（默认“跟随全局”）**：在歌单「更多」中按需配置该歌单的默认播放模式，不打扰普通用户，同时满足特定歌单固定顺序不循环/固定随机的需求 | **不做歌单级覆盖**：仅保留全局播放模式，所有歌单统一跟随全局 |
| **DEC-C** | **Android 设置页二级内容承载方式** | **`ModalBottomSheet` 底部抽屉**：点击「曲库备份与迁移」「关于 BiliWave」拉起半屏/大抽屉，交互轻量顺滑、无需引入新页面路由栈 | **独立二级子页面**（带顶部返回箭头与独立页面切换动画） |
| **DEC-D** | **Windows 桌面端同步改造范围** | **本轮一并拉齐**（放入最终 Batch P4：桌面设置弹窗精简 + 「自建歌单」正名 + 4 态真洗牌 + 完整队列抽屉），保证双端心智一致 | **本轮仅改 Android 端**（Batch P1–P3），Windows 桌面端留作后续独立计划 |
| **DEC-E** | **Android 曲库单曲行操作按钮收敛** | **保留「收藏」心形 + 新增 `⋮` 更多菜单**（菜单内含：下一首播放、加入队列末尾、加入歌单、删除），行内更清爽且防误删 | **保留现有全部展开图标**并额外增加队列插队图标（行内图标达 4 个，窄屏易挤压歌名） |

---

## 5. 分批实施路线与行为级验收门禁（确认后按批执行）

严格遵循「小批次串行、每批独立自闭环验收后再进下一批」原则，拆分为 4 批：

### Batch P1：Android 设置页心智减负重构
- **目标**：把 Android 设置主页从 6 张技术大卡片瘦身为「1 顶卡 + 3 分组列表 + 底部抽屉」，全面消除面向用户的底层技术术语，打通缓存开关与容量上限的条件联动，同时完整保留 MIT 合规展示。
- **预计改动文件**：
  - `android/app/src/main/kotlin/com/biliwave/android/ui/screens/SettingsScreen.kt`
  - `android/app/src/main/kotlin/com/biliwave/android/playback/MediaCacheManager.kt`（分离开关关闭态与容量档位选项，避免 `0 MB` 与 `autoCache=false` 双重语义冲突）
  - 对应单测文件（`android/app/src/test/...`）
- **验收门禁**：
  - `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿；
  - 行为核查：一级设置页无 `Keystore / AES-GCM / SimpleCache / DASH / LRU / UniFFI / Compose / SESSDATA` 文案；关闭「边播边缓存」时容量上限行自动隐藏；「曲库备份与迁移」「关于 BiliWave（含 LICENSE/NOTICE 全文）」抽屉可正常打开与交互。

### Batch P2：4 态播放模式 + Fisher-Yates 真洗牌引擎 + 歌单级默认模式 + 冷启动队列恢复
- **目标**：修复 `sequence` 名实不符与随机播放痛点，建立双层队列（`originalItems` + `activeItems`）与队列来源元数据（`QueueSource`），打通 `Playlist.defaultPlayMode`（Rust 核心 + FFI + Android）及冷启动队列恢复。
- **预计改动文件**：
  - `crates/biliwave-core/src/library.rs`（`Playlist` 辅助读写 `defaultPlayMode` 扩展字段，不破 v1 快照）
  - `crates/biliwave-ffi/src/lib.rs`（`update_playlist_json` 支持可选 `defaultPlayMode`）
  - `android/app/src/main/kotlin/com/biliwave/android/core/Models.kt`、`UniffiCoreGateway.kt`、`LocalDemoCoreGateway.kt`、`BiliWaveCoreGateway.kt`
  - `android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackQueue.kt`、`PlaybackController.kt`
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt`
- **验收门禁**：
  - `cargo test --workspace` 全绿；
  - `pytest -q tests/contract --target=python` 与 `pytest -q tests/contract --target=rust` 双跑全绿（证明未破 v1 契约）；
  - 新增 Android JVM 单测覆盖：4 态转换与旧 `"sequence"` 兼容、`order_once` 队尾停止不回绕、Fisher-Yates 一轮不重复 + 上一首历史精确回退、随机态插队「下一首播放」、切回顺序保持当前曲目不断流、歌单 `defaultPlayMode` 覆盖与“跟随全局”回退、冷启动队列恢复为暂停态。

### Batch P3：Android「曲库 / 歌单 / 播放队列」联动闭环 UI
- **目标**：打通 MiniPlayer 队列抽屉、`QueueSource` 来源展示、曲库/歌单快捷播放条、「下一首播放 / 加到队尾 / 清空 / 另存为歌单」全链路与单曲行 `⋮` 收敛。
- **预计改动文件**：
  - `android/app/src/main/kotlin/com/biliwave/android/ui/components/PlayerComponents.kt`
  - `android/app/src/main/kotlin/com/biliwave/android/ui/screens/LibraryScreen.kt`
  - `android/app/src/main/kotlin/com/biliwave/android/ui/screens/PlaylistsScreen.kt`
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveApp.kt`、`BiliWaveViewModel.kt`
- **验收门禁**：
  - `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿；
  - 行为核查：MiniPlayer 一键拉起队列抽屉并自动滚至当前曲目；队列头部准确显示来源与中文播放模式；曲库页可针对「全部/仅收藏/已缓存/搜索」一键顺序/随机播放；歌单页可设置默认播放模式、一键随机/加入队列、高亮正在播放歌单；「另存为歌单」成功生成持久化歌单且「清空队列」不影响曲库与歌单。

### Batch P4：Windows 桌面端同类对齐与文档收口（视 `DEC-D` 确认执行）
- **目标**：精简桌面端设置弹窗，统一「自建歌单 / 播放队列」术语，拉齐 4 态播放模式、Fisher-Yates 真洗牌、完整队列抽屉与 `GLOSSARY.md`。
- **预计改动文件**：
  - `web/index.html`、`web/app.js`、`web/style.css`
  - `crates/biliwave-server/src/handlers/library.rs`（`PATCH /api/playlists/{id}` 可选透传 `defaultPlayMode`）
  - `GLOSSARY.md`
- **验收门禁**：
  - `cargo test --workspace`、`cargo test --manifest-path desktop/src-tauri/Cargo.toml` 全绿；
  - `pytest -q tests/contract --target=python` 与 `pytest -q tests/contract --target=rust` 双跑全绿；
  - `.\scripts\check_versions.ps1` 全绿；
  - 桌面端实测验证设置弹窗结构、4 态切歌（含 `order_once` 队尾停播与随机态上一首回退）及完整队列抽屉交互。

---

## 6. 潜在风险与防遗漏核查

1. **Android 切歌无感重排风险**：在 `PlaybackController` 切换随机/顺序时，若直接调用 `controller.setMediaItems(...)` 会重置正在播放的当前曲目缓冲导致短暂卡顿。实施时应采用 Media3 的 `removeMediaItems` / `addMediaItems` 仅替换当前曲目前后的待播项（保留正在播放的 `currentMediaItem` 原位不动），做到**切换洗牌零断音**。
2. **多选/大歌单性能风险**：队列抽屉与歌单展开仍坚持 `LazyColumn` + 稳定 `key` 与 `contentType`，且仅在抽屉打开时执行一次 `scrollToItem(currentIndex)`，不引入高频重组。
3. **Android 端 MIT 合规防回退**：把「关于 BiliWave」收进二级抽屉后，需确保 `LICENSE` 与 `NOTICE` 仍可在离线状态一键完整阅读，且保留版本号、维护者 `Dongyurocket` 仓库/Issues 入口与原作者 `sunyiming122-ai`（B 站 `极其极其极其Cat`）致谢。
4. **桌面端双跑契约基线防回归**：`server.py` 的默认 `settings.playMode` 为 `"sequence"`，Rust `Settings::default()` 必须继续保持 `"sequence"` 以通过 `tests/contract/routes_snapshot.json` 冻结快照；前后端将 `"sequence"` 与 `"list_loop"` 视为同义「列表循环」。
