# BiliWave v2.6.0 双端实测 UI、手势与逻辑深度审计及整改方案

> **状态**：已完成（Batch R1–R4 全量代码合入、自动化回归与双端实机截图验收全部通过）
> **实测时间**：2026-12-23
> **实测版本**：`v2.6.0`（commit `3120010`）
> **实测环境**：
> - **Windows 桌面端**：实机运行 `biliwave-desktop.exe`（v2.6.0，WebView2 + 进程内 `biliwave-server`，已登录 B 站 Lv.6 账号），通过 `cua-driver` 接管窗口完成视觉截图、控件树与全交互路径实测。
> - **Android 客户端**：`biliwave_avd` 模拟器（`emulator-5554`，1080×2400 / 420dpi，`app-debug.apk`，已登录 B 站 Lv.6 账号），通过 `adb` + `android layout` + `android screen capture` + `logcat` 完成浅色/深色模式、在线播放、手势滑动、下拉刷新、多 P 合集导入与导航全流程实测。

---

## 一、总体诊断视图

本次实测覆盖双端全部核心视图、弹层、手势与播放链路，共定位并完成源码级验证的真实缺陷 **22 项**（桌面端 11 项、Android 端 11 项；其中 **P0 阻断/强破坏体验 6 项**、**P1 明显功能/排版缺陷 9 项**、**P2 视觉与细节打磨 7 项**）。

```mermaid
flowchart LR
    subgraph Desktop["Windows 桌面端 (11项)"]
        D0["P0 (3项)\n1. CORS缓存污染致试听封面空白\n2. 沉浸舞台+加入曲库压成竖排单字\n3. 底栏+加入曲库走形/重叠/0:21压封面"]
        D1["P1 (4项)\n4. 音质与均衡弹层不互斥叠盖\n5. 黑胶轴孔毛刺/箭头未翻转/无障碍泄漏\n6. 切发现分类不回顶/超60分显示419:38\n7. 弹窗打开未收起队列且背景可穿透"]
        D2["P2 (4项)\n8. 侧栏搜索占位符截断\n9. 设置yt-dlp输入框高度过扁\n10. 收藏夹复选框配色不一且默认全选\n11. 长合集试听未标明当前分P"]
    end

    subgraph Android["Android 客户端 (11项)"]
        A0["P0 (3项)\n1. SwipeToDismissBox低速甩动过敏感误触\n2. 封面横滑120px硬截断致高分屏永不触发\n3. 下拉刷新被横滑吞噬且与↻按钮语义冲突"]
        A1["P1 (5项)\n4. 多P导入强行打断当前播放\n5. 多P仅用裸分P名(SDR)致歌词匹配跑偏\n6. 展开合集继续播放与断点文案异常截断\n7. 发现页3层胶囊占35%屏/歌单被挤出\n8. 收藏夹批量导入重复且卡片高度不齐"]
        A2["P2 (3项)\n9. 全屏播控底栏左右不对称(暂停键偏右11px)\n10. 深色态封面/歌词胶囊低对比与MiniPlayer色差\n11. 深色冷启动闪屏与关于页技术栈术语"]
    end

    D0 --> Plan["分批整改路线\nBatch R1: 桌面端底栏/封面/弹层P0-P1\nBatch R2: 安卓手势体系与刷新机制重构P0\nBatch R3: 安卓多P/合集/发现页布局P1\nBatch R4: 双端视觉精修与自动化验收P2"]
    A0 --> Plan
    D1 --> Plan
    A1 --> Plan
    D2 --> Plan
    A2 --> Plan
```

> **实测排除的误判项（已二次验证确认正常）**：
> 1. 桌面端左侧头像显示黑底并非加载失败，原账号 B 站头像即为黑底新月图案（安卓登录后已交叉印证）。
> 2. Android 全屏播放页系统返回键（`KEYCODE_BACK`）独立复测 `OPEN=1 → AFTER_BACK=0` 可正常收起；首次未收起源于前序手势未落地。
> 3. Android Media3 在线流播放及多 P 自动连播（P1→P2 切换）在 `logcat` 中无崩溃、无 ANR。

---

## 二、Windows 桌面端实测缺陷与解决方案（11 项）

### [D-01 | P0] 发现页试听曲目在底栏与沉浸舞台封面永久空白（CORS 缓存污染）
- **实测现象**：发现页卡片和播放队列中《【听歌向 第500期】…》封面均正常显示，但点击试听后，底栏左下角封面缩略图与沉浸舞台左侧封面/黑胶均显示空白音符占位。
- **源码根因**：
  1. 发现页卡片与队列使用普通 `<img src="/api/img_proxy?url=...">`（不携带 `Origin` 头），先将图片写入 WebView2 HTTP 缓存；
  2. `crates/biliwave-server/src/security.rs:91-120` 仅在请求携带 `Origin` 头时返回 `Access-Control-Allow-Origin`，且未返回 `Vary: Origin`；
  3. 随后 `web/app.js:3944`（`#npCover`）与 `web/app.js:3991`（`#dockCoverImg`）以 `img.crossOrigin = "anonymous"` 请求完全相同的 `/api/img_proxy?url=...`，WebView2 命中无 CORS 头的缓存条目并直接触发 CORS 校验失败 → `onerror` → `markImageFallback(..., true)`（`web/app.js:1314-1339`），最终隐藏真实封面。
- **解决方案**：
  1. 在 `crates/biliwave-server/src/security.rs` 中，对所有可能跨源访问的代理接口（至少 `/api/img_proxy`、`/api/cover/{id}`）固定附加响应头 `Vary: Origin`，确保普通请求与 CORS 请求在 Chromium/WebView2 缓存中按 Origin 分桶；
  2. 在 `web/app.js` 封面加载逻辑中增加降级兜底：当带 `crossOrigin = "anonymous"` 的封面触发 `onerror` 时，先重试一次无 `crossOrigin` 加载（仅跳过 Canvas 取色，绝不丢弃封面显示），避免封面变空白。

### [D-02 | P0] 沉浸舞台右上角 `+ 加入曲库` 按钮被挤成竖排单字并溢出胶囊
- **实测现象**：沉浸舞台播放长标题试听曲目时，标题右侧的红色 `+ 加入曲库` 按钮被压缩至 1 个字符宽，文字呈 `+ / 加 / 入 / 曲 / 库` 竖向堆叠并完全溢出红色圆胶囊。
- **源码根因**：`web/style.css:1626`（`.sheet-title-row`）为横向 Flex 布局，`web/index.html:468` 的 `#npAddLibraryBtn`（`.pill-action.primary.pill-sm`）与 `web/style.css:468` 的 `.pill-action` 均未约束 `flex-shrink: 0; white-space: nowrap;`。同时沉浸态展开后，标题区与底栏同时出现两个 `+ 加入曲库` 按钮。
- **解决方案**：
  1. 为 `.pill-action` 及 `#npAddLibraryBtn` 增加 `flex-shrink: 0; white-space: nowrap; display: inline-flex; align-items: center; justify-content: center;`；
  2. 将 `#npAddLibraryBtn` 调整至 `.sheet-badges` 徽章行或作者行右侧，避免与最多 3 行的超大标题竞争横向空间，且沉浸态展开时隐藏底栏重复的 `#dockAddLibraryBtn`。

### [D-03 | P0] 底栏 `+ 加入曲库` 样式严重走形、文字顶偏、与播放模式键重叠且 `0:21` 压住封面（含用户截图反馈）
- **实测现象**：
  1. 常规态底栏左栏曲名仅剩 3 字（`【听歌向 ...`），歌手仅剩 1 字（`无`）；
  2. `+ 加入曲库` 胶囊垂直比例怪异、文字贴在胶囊上半部、下半部大片留白；
  3. 展开沉浸舞台时，`+ 加入曲库` 直接压盖在中央 `playModeBtn`（循环图标）上；
  4. 沉浸态左上角时间 `0:21` 紧贴并压住封面圆角框左上边缘。
- **源码根因**：
  1. `web/style.css:3266`（`.dock-add-library-btn`）被 `web/app.js:3979` 动态设为 `display: inline-flex`，但 CSS 缺失 `align-items: center; justify-content: center; line-height: 1;`，导致按钮内部文本顶偏、高度失衡；
  2. `web/style.css:1007`（`.dock-inner`）左侧列宽硬性封顶 `minmax(160px, 225px)`，扣除 48px 封面 + 间隙 + 90px 按钮后，歌名区不足 70px；
  3. `web/style.css:1074-1086` 中 `body.sheet-open #curTimeText { position: absolute; top: 10px; left: 28px; }` 与 `.dock-left` 的水平起点和顶部空间直接冲突，同时 `.dock-left` 最大宽度 `340px` 在居中控栏两侧缺乏溢出约束。
- **解决方案**：
  1. 重写 `.dock-add-library-btn`：`display: inline-flex; align-items: center; justify-content: center; height: 28px; padding: 0 11px; line-height: 1; box-sizing: border-box;`；
  2. 将常规态 `.dock-inner` 左列放宽为 `minmax(220px, 310px)`（并在常规态优先把试听入库按钮做成紧凑 `+` 图标胶囊或 `padding: 0 9px` 紧凑标签，保障歌名至少可见 10+ 汉字）；
  3. 沉浸态 `body.sheet-open .dock-inner` 提高 `height: 84px; padding: 14px 28px 4px;`，让 `#curTimeText` / `#durTimeText` 固定于进度条正下方（`top: 4px`）与下方内容行保持 ≥ 8px 净空；同时沉浸态隐藏 `#dockAddLibraryBtn`（由舞台内入口承载），彻底消除与 `playModeBtn` 重叠。

### [D-04 | P1] `1080P 高清` 与 `音量均衡` 弹层互不互斥导致重叠；打开设置未收起队列抽屉
- **实测现象**：打开 `1080P 高清` 菜单后点击 `音量均衡`，两张浮层同时显示并互相遮挡；右侧队列抽屉打开时点「应用设置」，抽屉仍留在背景。
- **源码根因**：`web/app.js:6731-6758` 中 `lufsTriggerBtn.onclick` 与 `qnTriggerBtn.onclick` 均执行 `e.stopPropagation()`（阻断了 `window` 点击关闭监听），且打开前未关闭兄弟弹层；`openModal()` 未调用 `closeQueueDrawer()`。
- **解决方案**：
  1. 在 `qnTriggerBtn`、`lufsTriggerBtn`、`npSpeedBtn`、`npSleepBtn` 打开前统一调用 `closeAllPopovers()`；
  2. 在 `openModal()` 内自动调用 `closeAllPopovers()` 与 `if (state.queueDrawerOpen) closeQueueDrawer()`。

### [D-05 | P1] 黑胶模式无封面中心轴孔毛刺 + 沉浸展开箭头方向未翻转 + 隐藏舞台仍暴露于无障碍树
- **实测现象**：黑胶中心圆孔右上方露出一小截灰线；沉浸舞台展开后底栏右下角箭头仍指向上方 `^`；沉浸舞台收起时其内部数十个控件仍暴露在系统无障碍树与键盘 Tab 焦点流中。
- **源码根因**：`web/style.css:1516-1601` 在 `.sheet-art-wrap.vinyl.no-cover` 下仍显示 56×56 居中音符 SVG，边缘超出 44×44 的 `.vinyl-hole`；`#immersiveSheet` 收起态未设 `visibility: hidden` / `inert`。
- **解决方案**：
  1. `.sheet-art-wrap.vinyl .sheet-art-empty svg { display: none; }`，改以纯 CSS 唱片同心纹路作为黑胶无封面底纹；
  2. `body.sheet-open #toggleNowPlayingBtn svg { transform: rotate(180deg); }`；
  3. 切换 `state.sheetOpen` 时同步设置 `#immersiveSheet` 的 `inert = !state.sheetOpen`、`aria-hidden` 与 CSS `visibility`。

### [D-06 | P1] 发现页切换分类不重置滚动位置 + 超 60 分钟视频时长显示 `419:38`
- **实测现象**：滚动「歌单」后再切「精选 UP」，视图停留在列表中部，用户看不到顶部标题与 UP 筛选栏；所有长歌单时长均显示 `419:38`、`380:06` 等非直观分钟数。
- **源码根因**：`web/js/core.js:9-13` `fmtTime(sec)` 仅计算 `Math.floor(s / 60)` 未拆分小时；发现页分类/UP 切换未复位主内容区 `scrollTop = 0`。
- **解决方案**：`fmtTime(sec)` 在 `s >= 3600` 时格式化为 `H:MM:SS`（如 `6:59:38`）；切换侧栏视图及发现页分类/UP 筛选时将 `.main-scroll` 滚回顶部。

### [D-07 | P1] 弹窗打开时焦点与背景交互可穿透（`importModal` 实测）
- **实测现象**：打开「导入 B 站音乐」弹窗后，背景侧栏 `#quickInput` 仍可接收输入并把后台曲库筛成 0 首匹配，且焦点不在弹窗内时按 `Escape` 未能收起弹窗。
- **源码根因**：`openModal()` 未对后台 `.app-shell` / `.floating-dock` 设置 `inert`，导致键盘/辅助工具焦点可越过遮罩落入底层控件。
- **解决方案**：`openModal()` / `closeModal()` 维护背景容器 `inert` 状态，打开弹窗时强制把焦点移入弹窗首控件（如 `#modalUrlInput`），关闭时还原焦点。

### [D-08 ~ D-11 | P2] 桌面端其余视觉与交互细节
| 编号 | 实测问题 | 位置 | 修复方案 |
|---|---|---|---|
| **D-08** | 侧栏搜索框占位符截断为 `搜歌名（回车搜 B 站）或贴` | `web/index.html` `#quickInput` | 精简为 `搜歌名 / 粘贴 BV 号` |
| **D-09** | 设置弹窗「高级选项」中 `yt-dlp.exe` 输入框高度过扁、文字贴边 | `web/index.html:708` / `web/style.css` `.full-input` | 统一设为 `height: 36px; padding: 0 12px; line-height: 36px;` |
| **D-10** | 收藏夹搬歌弹窗复选框配色割裂（顶部粉、列表行默认蓝），且打开「默认收藏夹」即默认全选 20 条非音乐视频 + 自动建同名歌单 | `web/app.js` / `web/style.css` | 列表行复选框统一 `accent-color: var(--accent)`；默认不自动全选，改为显式勾选或提供「全选本页」按钮，且「自动建同名歌单」在默认收藏夹下默认不勾选 |
| **D-11** | 发现页试听多 P 长合集时（100P 合集显示 `3:51`），底栏与沉浸舞台未标明当前为 `P1 / N` 及分 P 名称；另外「全部音乐」仅 1 首歌时「最近加入」大卡与「全部曲目」行完全重复 | `web/app.js` | 试听多 P 时在副标题显示 `P1` 标识；曲库总数 `<= 2` 时自动折叠或隐藏「最近加入」区 |

---

## 三、Android 客户端实测缺陷与解决方案（11 项）

### [A-01 | P0] 列表左右滑手势过于敏感、极易误触（全端 `SwipeToDismissBox` 通病）
- **实测现象**：在「发现」页仅向左轻滑 `150px`（约 `55dp`，不足屏幕宽度 14%）即立刻触发「加入曲库」；稍作滑动便直接弹出全屏「导入多 P 合集」弹窗。在单手拇指竖向刷列表时，略带弧度的滑屏极易误触发入库、插队、移出歌单或删队列。
- **源码根因**：
  - `DiscoverScreen.kt:1371-1405`、`LibraryScreen.kt:1963-1995`、`PlaylistsScreen.kt:522-565`、`PlayerComponents.kt:1828-1848` 全部采用 Material 3 `SwipeToDismissBox`；
  - Material 3 `SwipeToDismissBox` 内部 `AnchoredDraggable` 带有极低的硬编码速度阈值（`125.dp/s`），哪怕仅滑动 `40–60dp`，只要手指离开瞬间速度 > `125.dp/s` 就会直接绕过 `positionalThreshold = 0.38f` 并触发 `confirmValueChange` 中的副作用，再返回 `false` 弹回；
  - `MiniPlayerBar`（`PlayerComponents.kt:186`）横滑切歌阈值仅 `48.dp`，轻触误滑易误切歌。
- **解决方案（参考 Apple Music / Spotify / YouTube Music 稳健手势范式）**：
  1. **封装统一的 `BiliWaveSwipeActionRow` 替代四处 `SwipeToDismissBox`**：
     - 使用自定义 `pointerInput` + **严格方向锁**（需满足 `|dx| > touchSlop * 1.5f` 且 `|dx| > |dy| * 1.8f` 才接管水平手势，否则立即放行给外层 `LazyColumn` 竖滑）；
     - **完全取消低速 fling 穿透触发**：仅当实际拖动位移超过明确阈值（如 `>= 96.dp` 或行宽 `>= 32%`）且松手时仍处于阈值之外才执行动作，越过阈值瞬间给一次清晰震动反馈与背景图标放大提示（未达阈值松手弹性复位不触发）；
     - 对破坏性/弹窗类动作（发现页多 P 弹窗、曲库删除）改为更高触发阈值（`>= 42%` 行宽）或采用「滑出动作按钮再点击（Swipe-to-Reveal）」模式；
  2. 在「设置 → 播放与交互」新增**「列表滑动快捷操作」开关**（方便不习惯滑动手势的用户一键关闭）；
  3. `MiniPlayerBar` 横滑切歌阈值提升至 `72.dp` 并加 `|dx| > |dy| * 1.6f` 方向锁。

### [A-02 | P0] 全屏播放页封面横滑切歌在主流高分屏手机上「数学级永久失效」
- **实测现象**：在全屏播放页封面区域横向滑动 220px，封面几乎不动且完全无法切换上一首/下一首。
- **源码根因**：
  - `PlayerComponents.kt:426`：`val coverSwipeThresholdPx = with(density) { 48.dp.toPx() }` → 在 420dpi（`density = 2.625`）手机上为 **`126px`**，在 480dpi（`density = 3.0`）手机上为 **`144px`**；
  - `PlayerComponents.kt:730`：`coverDragX = totalX.coerceIn(-120f, 120f)` → **强行按原始像素截断在 `±120px`**；
  - `PlayerComponents.kt:737`：`if (coverDragX <= -coverSwipeThresholdPx)` → `-120f <= -126f` **恒为 `false`**！导致几乎所有现代高分屏 Android 手机（≥ 400dpi）永远无法触发封面横滑切歌。
- **解决方案**：
  1. 将视觉位移上限改为 `dp` 单位（`val maxCoverDragPx = with(density) { 108.dp.toPx() }`），切歌阈值设为 `68.dp.toPx()`，并用未截断的 `totalX`（辅以 `|dx| > |dy| * 1.6f` 方向锁）判断触发，松手时加弹簧复位动画；
  2. 同步补一条单元测试/常量断言确保 `maxCoverDragPx > coverSwipeThresholdPx`。

### [A-03 | P0] 发现页「下拉刷新」与 `↻` 按钮存在手势吞噬与语义冲突
- **实测现象**：
  1. 从「精选推荐」横向大卡区域下拉 750px，完全不触发下拉刷新（无反应）；
  2. 从「精选推荐」标题处下拉虽触发加载，但页码固定停在 `第 1 批`（在「精选 UP」频道下返回完全相同的顶部数据，用户体感为“刷新了等于没刷新”）；
  3. 右上角圆形按钮使用了标准的刷新图标 `Icons.Rounded.Refresh`，实际执行的却是 `nextDiscoverBatch()`（跳至 `第 2 批`），与下拉刷新职责割裂且图标表意相反。
- **源码根因**：
  - `DiscoverScreen.kt:1013` 的 `PullToRefreshBox` 绑定 `onRefresh = viewModel::refreshDiscover`（`BiliWaveViewModel.kt:2296` 写死 `page = 1`），而 `DiscoverScreen.kt:1049` 的 `Icons.Rounded.Refresh` 按钮绑定 `onClick = viewModel::nextDiscoverBatch`（`BiliWaveViewModel.kt:2348` 递增 `discoverPage + 1`）；
  - 顶部「精选推荐」`LazyRow` 占首屏中上核心区域，在横向容器上起手略带偏移下拉时易被子滚动消费，导致外层 `PullToRefreshBox` 无响应。
- **解决方案（已确认方案 A，且彻底移除「第 N 批」显示）**：
  1. **统一刷新与换批语义**：推荐页下拉刷新与「换一批」均执行 `nextDiscoverBatch()`，彻底移除界面右上角与 Toast 中所有「第 N 批 / 第 1 批」文案（毫无意义且破坏简洁感）；将「精选推荐」标题右侧原批次标签替换为简洁的 `试听` + `换一批` 控件；刷新完成后若数据无变化给轻量反馈（如「暂无更多新推荐」）。
  2. **修复首屏下拉被 `LazyRow` 吞噬**：为顶部「精选推荐」`LazyRow` 显式配置仅横向消费的 `NestedScrollConnection`（不拦截垂直下拉分量），确保在首屏任意位置下拉均可顺滑唤起 `PullToRefreshBox`。

### [A-04 | P1] 多 P 合集导入强行打断当前播放
- **实测现象**：正在听《海屿你》时，导入《【莲之空3DMV】ユメワズライ》（2P），确认导入后当前播放立刻被中断并强制切播新导入的 P1。
- **源码根因**：`BiliWaveApp.kt:556` 对 `ImportBilibiliDialog` 的 `onImport` 回调硬编码 `autoPlay = true`（`BiliWaveViewModel.kt:779` 默认亦为 `true`），无论是否从「发现页入库」触发或用户当前是否正在听歌。
- **解决方案**：在 `ImportDialogState` 中记录触发来源 `autoPlayOnImport: Boolean`：从发现页 `+` / 左滑触发的多 P 导入固定为 `false`（仅入库并提示「已导入 2 集，归入曲库合集」），手动粘贴链接导入时仅在当前无活跃播放曲目时自动播放（或提供弹窗内可选勾选项「导入后立即播放」）。

### [A-05 | P1] 多 P 合集单集仅保留裸分 P 名（如 `SDR`），导致标题无意义且歌词匹配彻底跑偏
- **实测现象**：2P 视频《【莲之空3DMV】ユメワズライ》导入后，P1 曲名仅为 `SDR`、P2 仅为 `HDR`；迷你播放器与全屏播放页只显示大字 `SDR`，且歌词引擎拿 `"SDR"` 去检索，匹配到完全无关的 `S・D・R......` 歌词。
- **源码根因**：`BiliWaveViewModel.kt:785-797` 导入多 P 时直接采用 B 站分 P 名 `c.title` 写入 `track.title`；歌词检索仅用 `track.title` 未结合 `collectionTitle` / `album`。
- **解决方案**：
  1. 当分 P 名过短（如 ≤ 4 字符或属于 `SDR/HDR/P1/01/纯享版/完整版` 等通用标记）时，自动拼接或展示为 `{collectionTitle} · {partTitle}`（或保留分 P 短名用于合集内子列表，但在底栏/全屏/锁屏统一展示 `合集主标题 · 分 P 名`）；
  2. 歌词自动匹配逻辑在 `track.collectionTitle` 非空且 `track.title` 过短/命中率低时，自动拼接 `collectionTitle` 清洗后的主歌名作为主查询词。

### [A-06 | P1] 曲库合集卡片展开后 `继续播放...` 与 `上次听到 P...` 截断 + 播放态未同步 + 进度条圆角溢出
- **实测现象**：
  1. 展开合集工具条左侧 `▶ 继续播放...` 被强行截断（右侧却有半屏空白）；
  2. 折叠态 `艾丝蒂尔舒华泽 · 共 2 集 · 上次听到 P...` 恰好把最核心的集数与时间截掉；
  3. 合集正在播放中时，合集头部的粉色按钮仍显示 `▶` 而非 `⏸`；
  4. 展开的 P01 卡片底部蓝色进度条与整体粉色高亮风格冲突，且右下角圆角处有像素溢出。
- **源码根因**：`LibraryScreen.kt:1693-1699` 在同一 `Row` 中同时放置 `BiliWavePlayPillButton(Modifier.weight(1f, fill = false))` 与 `Spacer(Modifier.weight(1f))`，Compose 按 1:1 把剩余宽度对半分给空白 Spacer，活生生压扁了左侧按钮！
- **解决方案**：
  1. 移除多余的 `Spacer(Modifier.weight(1f))`，让 `BiliWavePlayPillButton` 独占 `Modifier.weight(1f, fill = false)` 并通过 `Arrangement.SpaceBetween` 把右侧图标推齐；
  2. 折叠态副标题拆分为两段或缩短展示为 `上次 P1 00:42 · 共 2 集 · 艾丝蒂尔舒华泽`（优先保留断点信息）；
  3. 判断当前播放曲目归属该合集且 `playback.isPlaying` 时，卡片主按钮切为暂停图标；
  4. 展开分 P 进度条改用 `palette.brandPrimary`，并增加水平 `padding` 与 `clip(RoundedCornerShape(...))` 防止圆角溢出。

### [A-07 | P1] 发现页顶栏 3 层胶囊过载、「歌单」分类被挤出视口、大卡缺入库入口
- **实测现象**：
  1. 「推荐」页顶部连排 3 层胶囊（`推荐/收藏夹/搜索` + `精选 UP/为你推荐/Hi-Res/翻唱/▶试听/↻` + `全部(2)/UP列表/+管理/⇅最热`），首屏 35% 高度被筛选栏占据；
  2. 第 2 层把动作按钮 `▶ 试听`（粉色）与当前选中频道 `精选 UP`（粉色）并排放在同一行，视觉层次混淆，且把 `歌单` 频道挤出屏幕右边界；
  3. 第 3 层 `+ 管理` 与 `⇅ 最热` 之间无间距、近乎贴合；
  4. 顶部「精选推荐」横向大卡缺少快捷 `+ 加入曲库` 入口（下方「更多音乐」行有，顶部大卡没有）。
- **解决方案**：
  1. 将 `▶ 试听` 与 `换一批` 移至「精选推荐」区块标题右侧（取代纯静态 `第 1 批` 占满右角），释放第 2 层整行宽度，让 `精选 UP / 为你推荐 / Hi-Res / 翻唱 / 歌单` 完整一屏可见；
  2. 为第 3 层 UP 栏右侧 `⇅ 最热` 增加 `6.dp` 间距；
  3. 在「精选推荐」大卡封面右上角提供半透明圆形 `+` / `✓` 快捷入库角标。

### [A-08 | P1] 收藏夹页「批量导入」双入口重复 + 中英文收藏夹卡片高度不齐
- **实测现象**：`发现 → 收藏夹` 页面右上角 `≡+` 图标与下方 `≡+ 批量导入` 胶囊功能重复；英文收藏夹卡片 `openvsp` 高度 `146px`，比相邻中文卡片 `默认收藏夹` / `音乐1`（`157px`）矮了 `11px`，底边参差不齐。
- **源码根因**：收藏夹卡片未设定统一最小高度，依赖字体实际行高撑开（拉丁字母行高低于中文字体）。
- **解决方案**：保留下方操作栏的 `批量导入`（与 `试听全部` 成组），移除右上角重复图标（或改为「刷新收藏夹」）；收藏夹卡片设置固定 `height(60.dp)` 并居中对齐内部文字。

### [A-09 ~ A-11 | P2] Android 端视觉与细节打磨
| 编号 | 实测问题 | 位置 | 修复方案 |
|---|---|---|---|
| **A-09** | 全屏播放页底部控制栏左右不对称（左侧「列表循环」含底部文字宽 `147px`，右侧「播放队列」无文字宽 `126px`），导致中央红色暂停大圆整体向右偏移 `11px` | `PlayerComponents.kt` `FullNowPlayingSheet` 底部控栏 | 左右两端按钮统一固定等宽（如 `56.dp`）并均带小字标签（`列表循环` / `播放队列`），确保播放大圆严格居中 |
| **A-10** | 深色模式全屏播放页顶部 `封面 \| 歌词` 选中胶囊对比度过低，难以一眼分辨选中项；深色模式 `MiniPlayerBar` 左侧信息区与右侧按钮区存在视觉底色过渡感；播放队列封面加载占位不统一（部分纯渐变无音符图标） | `PlayerComponents.kt` / `BiliWavePrimitives.kt` | 深色模式分段选中胶囊提高表面色阶差与 1dp 高亮描边；核查 `MiniPlayerBar` 内部容器背景透明一致性；统一所有封面占位组件 |
| **A-11** | 深色模式下冷启动系统 Splash 仍偏白闪；「关于 BiliWave」版本行向普通用户暴露 `(UniFFI + rustls-tls)` 技术栈字样，按钮配色蓝/粉混搭不统一 | `res/values-night-v31/themes.xml` / `SettingsScreen.kt` | 新增夜间主题 `windowSplashScreenBackground` 深色配置；关于页版本号精简为 `v2.6.0`，技术栈信息下沉至底部开源说明或折叠区，统一按钮语义色阶 |

---

## 四、分批整改路线（已确认，串行推进）

遵循小批次、行为级验收原则，拆分为 **4 个独立批次** 串行推进（上一批通过编译/单测/Diff 审查后进入下一批）：

| 批次 | 目标范围 | 涵盖缺陷 | 核心验收门禁 |
|---|---|---|---|
| **Batch R1** | Windows 桌面端全项修复（P0+P1+P2） | `D-01` ~ `D-11` | `cargo test --workspace`、`pytest -q tests/contract --target=rust`、桌面端重编与 `cua-driver` 实机截图复验 |
| **Batch R2** | Android 手势体系与发现页刷新重构（P0，含去「第 N 批」） | `A-01` ~ `A-03` | `./gradlew :app:testDebugUnitTest :app:lintDebug` + 模拟器实测：150px 轻滑不误触、高分屏封面横滑稳定切歌、首屏大卡区下拉刷新正常且无「第 N 批」 |
| **Batch R3** | Android 多 P / 合集 / 发现页 / 收藏夹与 P2 精修 | `A-04` ~ `A-11` | `./gradlew :app:testDebugUnitTest :app:lintDebug` + 模拟器浅/深色全页面截图复验 |
| **Batch R4** | 双端产物重编与实机全链路验收 | 全量回归 | Windows 桌面端 + Android 模拟器实机视觉与交互全过关 |

---

## 五、已拍板交互决策

1. **Android 列表左/右滑手势形态（`A-01`）**：**已选 A** —— 采用严格轴锁 + 纯位移门限（彻底取消低速 fling 自动触发），并在设置页提供「列表滑动快捷操作」开关。
2. **Android 发现页下拉刷新 vs 换一批语义（`A-03`）**：**已选 A** —— 推荐页下拉刷新与 `换一批` 均推进下一批，修复首屏大卡区下拉透传，并**彻底删除所有「第 N 批」字样**。
