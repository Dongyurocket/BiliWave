# Changelog

本更新日志遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 规范，版本号遵循 [语义化版本（SemVer）](https://semver.org/lang/zh-CN/)。

## [Unreleased]

### Fixed
- **修复每周定时 CI 中 Android 模拟器仪器回归测试（`android-instrumentation-regression`）失败**：
  - 将 `reactivecircus/android-emulator-runner@v2` 的多行 `script` 收口为单行 `cd android && chmod +x gradlew && ./gradlew :app:connectedDebugAndroidTest --no-daemon`，避免按行拆分 `sh -c` 导致 `cd android` 失效、找不到 `gradlew`。
  - 在启动模拟器前补充 `x86_64-linux-android` 目标的 `cargo ndk` 交叉编译步骤，产出 `android/app/src/main/jniLibs/x86_64/libbiliwave_ffi.so`，避免因 `jniLibs/` 未入库且 Android 运行时禁降级导致冷启动报错。

### Changed
- **脱离 fork 后的项目描述与文档清理**：清理 `README.md`、`NOTICE`（含 Android 资产同步）、桌面端与 Android 端「关于 BiliWave」面板、便携版打包说明、`GLOSSARY.md`、`doc/` 及包清单中的 fork / 二次开发表述，完整保留 MIT License 版权声明、维护署名与早期项目致谢。
- **彻底移除 GitHub Actions 上的 macOS Runner 任务并固化 Release Note 自建指引（`ADR-004` 2026-12-28 修订）**：
  - 从 `.github/workflows/ci.yml` 与 `.github/workflows/release.yml` 彻底移除 macOS 构建/检查 Job 与相关输入参数，仅在常规脚本检查中保留 `bash -n scripts/build_macos.sh` 静态语法校验。
  - 在 `.github/workflows/release.yml` 的自动发布正文中固化 Windows/Android 发行包说明、macOS 本地自行构建步骤及 Issue/PR 反馈指引，并同步更新 `README.md`、`AGENTS.md` 与 `ADR-004`。
  - 升级 CI 与 Release 工作流中的 GitHub Actions（`checkout@v6`、`setup-node@v6`、`setup-java@v5`、`setup-gradle@v6` + `cache-cleanup: on-success`、`upload-artifact@v6`、`download-artifact@v7`、`action-gh-release@v3`）至 Node 24 原生版本，消除平台弃用警告。

---

## [3.3.3] - 2026-12-26

### Fixed
- **修复桌面端浅色主题下音量均衡与同类浮层黑底黑字、对比度不足问题**：
  - 在 `web/style.css` 将音量均衡浮层（`.lufs-popover`）、码率/音质浮层（`.qn-popover`）、沉浸舞台倍速/定时关闭浮层（`.sheet-tool-popover`）、曲库整理菜单（`.header-tidy-menu`）与 Hi-Res 提示气泡（`.hires-tooltip`）统一纳入浅色磨砂卡片底（`rgba(250, 250, 253, 0.98)`）与高对比度深色文本规则，消除浅色界面下深色字叠黑底看不清的问题。
  - 优化浅色主题下音量均衡三档分段选中态（白底 + `#0e7490` 深青色高亮字与细描边）、浮层菜单项悬停/激活态、码率顶部提示条及下拉 `<option>` 配色。
  - 在 `tests/web/test_web_audit_fixes.mjs` 与 `tests/web/e2e_desktop_smoke.mjs` 补充浅色浮层背景与文本对比度回归断言（Web 离线单测 101 项全绿）。

### Changed
- **更新项目文档与发布策略说明（`ADR-004` 2026-12-26 修订）**：明确官方 GitHub Releases 仅发布 Windows 与 Android 产物，macOS 仅保留用户本地自行构建说明（同步更新 `README.md`、`AGENTS.md`、`doc/README.md` 与 `ADR-004`）。

---

## [3.3.2] - 2026-12-26

基于 [BiliWave 桌面端封面加载失败根因诊断与系统修复计划](doc/plan/2026-12-26-desktop-cover-loading-failure-fix-plan.md)（`D-01 = A`、`D-02 = A`、`D-03 = A`），完成 Batch C0–C3 桌面端短效媒体令牌水合修复、上游协议相对 URL 规范化补齐与离线回归防线升级：

### Fixed
- **修复桌面端发现页与多页面封面大面积加载失败（`Batch C1`，`D-01 = A`）**：
  - 在 `web/js/core.js` 新增并导出 `isDesktopScopedMediaMode`、`mediaUrlSyncIfReady`、`invalidateMediaToken`、`preloadMediaToken`，为 `issueMediaToken` 增加按归一化路径的 `mediaTokenInflight` 并发去重（18 张卡片冷启动收敛为 1 次 IPC），且桌面 Tauri 模式下冷缓存或 IPC 失败绝不回落泄露 64 位主 `SessionToken`（独立浏览器模式保持兼容）。
  - 在 `web/app.js` 封装 `renderScopedImgTag` 与 `setScopedImageSrc`（带单调 `mediaSeq` 防切歌/切弹窗竞态），加固 `hydrateScopedMediaImages`（赋值 `src` 前先移除 `.img-broken` 根除 `display: none` + `loading="lazy"` 锁死，并守卫 `isConnected` 与 `data-media-src`），全量收口发现/搜索/收藏夹网格、精选架、曲库单曲、多 P 合集堆叠封面、播放队列、侧栏头像、导入解析预览 `#rpCover`、登录弹窗头像 `#loginProfileAvatar`、`#npCover`、`#dockCoverImg` 与 `updateSystemMediaSession`（补充 `resp.ok` 守卫）全部 11 处位点。
  - 在 `bootstrapApp()` 启动阶段并行预热 `/api/img_proxy` 令牌实现零闪烁首屏直出，并在全局图片 `error` 监听器中增加一次性过期 `m1.` 令牌自动续签（与单次 `corsRetried` 严格隔离防死循环）。
- **统一上游协议相对媒体 URL 规范化（`Batch C2`，`D-03 = A`）**：
  - `crates/biliwave-core/src/bilibili/client.rs` 中 `resolve_view` 与 `parse_nav_profile` 统一改用 `normalize_bili_media_url`，兼容 `//i0.hdslb.com/...` 协议相对链接并补充离线单测；维持 `crates/biliwave-server/src/handlers/extras.rs` 防 SSRF 基线不变（`D-02 = A`）。

### Changed
- **补齐桌面端严格短效令牌自动化回归防线（`Batch C3`）**：
  - `tests/web/test_queue_and_core.mjs` 与 `tests/web/test_web_audit_fixes.mjs` 新增 11 项单测与源码静态守卫（Web 离线单测增至 **101 项全绿**）。
  - `tests/web/e2e_desktop_smoke.mjs` 新增跨源严格鉴权场景 `tauri-strict-scoped-media`（离线模拟 `allow_query_session_token = false` 与 `__TAURI__.core.invoke`，实测全站封面 `naturalWidth > 0`、零 `401`、零主令牌泄露及过期单次自动恢复，共 **8 场景 57 断言全绿**）。

---

## [3.3.1] - 2026-12-25

### Fixed
- **修复桌面端媒体流中断重试后从头播放的问题**（感谢 [@Rothchildd](https://github.com/Rothchildd) 在 [#1](https://github.com/Dongyurocket/BiliWave/pull/1) 中的贡献）：
  - 在 `handlePlaybackFailure` 触发流刷新重试前记录当前绝对播放位置 `audio.currentTime`，于异步签发作用域流地址并通过 `playToken` 校验后，复用 `setAudioMetadataOnce` 在 `loadedmetadata` 就绪时按 `getTrackClipRange` 一次性恢复播放位置（章节不重复叠加起点，并在区间末尾保留 `0.3s` 余量避开裁剪提前切歌阈值），保留倍速、280ms 防重入窗口与既有重试/自动切歌策略。
  - 在 `tests/web/test_queue_and_core.mjs` 新增 3 项离线单测覆盖绝对秒数与倍速恢复、章节区间边界及切歌/异步等待竞态隔离（Web 离线测试增至 91 项全绿）。

---

## [3.3.0] - 2026-12-25

基于 [BiliWave v3.2.1 跨平台全栈深度审计与系统性优化总计划](doc/plan/2026-12-25-cross-platform-deep-audit-and-optimization-plan.md)（`D-01`–`D-08` 全选推荐方案 A），完成 Batch O1–O6 全部 **107 项问题**治理、双端未登录+已登录态 175 张实机/模拟器高清复拍验收及全仓自动化门禁升级：

### Added
- **桌面端浅色 / 跟随系统主题与跨端能力对齐**：
  - 桌面端新增完整浅色（`light`）与跟随系统（`system`）主题令牌，支持原生窗口标题栏同步（Tauri `set_window_theme`）并全面修复登录态弹窗、收藏夹、追更批量导入与窄窗底栏的高对比度呈现。
  - 将脱敏 `library.json` 导出/恢复（支持「合并 / 覆盖」双模式、自动过滤死本地曲目、尊重空 `priorityUps` 与清理孤儿文件）下沉 `biliwave-core`，桌面端通过 Tauri Commands（零新增 HTTP 路由）补齐设置页备份入口，Android 端同步开放合并/覆盖模式切换。
  - 桌面端新增播放队列冷启动轻量快照持久化（`localStorage` 就绪暂停态恢复）、打开数据/缓存目录 Tauri Commands、离线重试与本地 `.lrc`/`.srt` 导入导出，以及空闲态暂停背景大光球低功耗优化。
- **Android 端能力对齐、损坏自愈与无障碍升级**：
  - 暴露 `degradedFromCorrupt` 状态与 `acknowledge_corrupt_reset_json`，新增曲库损坏告警横幅与二次确认解锁重建流程。
  - 设置页开放 `preferredQn` 4 档音频偏好（含 64K 省流档），发现搜索补齐 `最新发布（pubdate）` 排序；补齐 TalkBack 5 项核心无障碍语义（进度滑轨、Toast `liveRegion`、精选栏嵌套滚动、开关合并焦点与滑动 `customActions`）及单色通知栏品牌图标 `ic_stat_biliwave`。
- **共享核心与工程防线升级**：
  - 新增 `biliwave-core::collections` 纯函数合集归组模块统一双端排序/标题/分集前缀口径；新增零依赖 Web 静态卫生测试（`tests/web/test_static_hygiene.mjs`）与零 npm 依赖离线 Chromium CDP 浏览器级 E2E 套件（`tests/web/e2e_desktop_smoke.mjs`，7 场景 39 断言）。
  - `.github/workflows/ci.yml` 与 `release.yml` 接入严格 `cargo clippy -- -D warnings`、PR 阶段 `uniffi-bindgen` 新鲜度校验、macOS `cargo test --workspace` 与 Windows `verify_windows.ps1` 验收门禁。

### Fixed
- **跨端共享核心与 FFI 关键修复（`Batch O1` + 登录态热修）**：
  - **修复 WBI 空格编码 P0**：`wbi.rs` 切换为 RFC 3986 `%20` 编码并显式识别 `v_voucher` 风控，根治三端 `Hi-Res` / `翻唱` / `歌单` 推荐频道与全部含空格搜索词返回空态。
  - **修复付费/大会员/充电专属试看流污染缓存 P0**：识别 `is_preview`、`vhead`、`is_upower_preview` 及单段 `durl`/`dash` 时长截断试看流（如 2 小时充电专属视频返 5 分钟 `.mp4` 试看），双端跳过离线缓存写入、前端禁止覆写原时长、Android 展示清晰试看提示；同步将 `.mp4` 纳入 `AUDIO_CACHE_EXTENSIONS`。
  - **修复 `LibraryStore` 写失败无回滚 P0**：8 个核心写方法及 `handlers/auth.rs` 统一走 `mutate_and_save` 事务回滚；FFI 强制启用明文凭据剥离，升级 10 变体结构化 `FfiError` 与 `lock_unpoison`，精确对齐 `expiresAtEpochSec`（CDN `deadline=`），歌词暴露 `isCustom` 并修复 `[offset:]`/双语粘贴/字幕超时预算；杜比 `30250` 降级至 192k AAC 之后防无硬解静音；全链路共享 SPI `buvid3`/`buvid4`；多 P 拆章精确取分 P 时长与 `chapter:<cacheKey>`；活跃 `.part` 免误删并补齐封面/歌词 LRU 上限；更新检查补逐跳重定向白名单与异步写盘。
- **Android 端 6 项 P0、120Hz 流畅度与多级 UI 修复（`Batch O2` / `O4` / `O5`）**：
  - 根治返回键退回桌面（进程保活）重开后复用过期冷启快照致曲库示空、起播误重置熔断器致 CDN 故障无限切歌、「播完本首」定时永不解除、恢复备份绕过 `LibraryMutationQueue` 快照撕裂、`CollectionProgressStore` 延迟加载早写清空续播断点、以及 `DynamicLruCacheEvictor` 无进展自旋死锁。
  - 修复冷唤醒 `onPlaybackResumption`、5 秒进度滞后、5xx/429/超时 CDN 备链与 `activeCall.cancel()`、歌单重排防抖、队列 1000 首居中窗口、Keystore `ProviderException` 原子批写入与 `TrackTitles` 误杀 2–4 字短歌名。
  - `PlayerOverlayHost` 收口单状态机手势并消除上滑卸载中断、修复 `LiveLyricTeaser` 缩词越界崩溃、补全抽屉内联红框报错、队列 72% 展开保证 Undo 可见、60 项批量导入抽屉键盘态防裁切、状态栏避让与深色图标反白、1.3x 字体适配及 120Hz 四大重组热点治理（`DiscoverScreen` 13 MB JIT 尖峰归零）。
- **桌面端 2 项 P0、安全纵深与多档窗口 UI 修复（`Batch O3` / `O4`）**：
  - 修复损坏曲库解锁误调不存在的 `BiliWaveModals.confirm` 绕过确认，以及 Windows 更新在 `Command::spawn()` 前提前关服致取消 UAC 变砖。
  - 加固外部缓存 `SafeDnsResolver` 与容量上限、启用短效路径绑定媒体令牌 `m1.` 与 `blob:` 封面、macOS 凭据存储 Keychain 迁移防误删与 `0600` 原子写、收窄 `opener` 权限；解耦画质与离线缓存、VIP 本地缓存零阻塞秒播、支持 `?retry=1`、修复合集自然播完断点回退、歌单 `Delete` 仅移出歌单、10 处中文 IME 守卫、沉浸舞台切标签隐藏歌词抽屉、试听转正保留码率及 `860×680` 窄窗底栏布局。

### Changed
- **静态分析清零与测试扩展（`Batch O6`）**：全仓自动化测试增至 **704 项全绿**（Rust 248 + Tauri 38 + Web 88 + Android JVM 316 + Android Compose 仪器 14）+ **39 项离线浏览器 E2E 断言**；Rust 双 Workspace `clippy -- -D warnings` 清零至 **0 警告**；Android Lint 清零至 **0 错误 / 0 未纳管警告**（28 条外部依赖提示纳管于 `lint-baseline.xml`）。

---

## [3.2.1] - 2026-12-25

基于 [Android 发现页链接入口原地化与收藏夹分类切换修复优化计划](doc/plan/2026-12-25-android-discover-link-and-favorites-fix-plan.md)（`D-01=A`、`D-02=A`、`D-03=A2`、`D-04=A`）完成 Batch F1–F3 修复、全套 UI 回归用例同步与 AVD 双主题实拍验收：

### Fixed
- **修复 Android 发现页「收藏夹」分类切换与 4 项回调漏传（`Batch F1`）**：
  - 合并 `DiscoverScreen.kt` 内重复的 `DiscoverFeedList` 调用并移除 `onSelectFavFolderItem`、`onSelectFavCategory`、`onOpenBatchSubscribed`、`onImportCurrentFavFolderAll` 的静默空默认值，恢复「全部 / 我追的 / 自建」分类切换、「批量导合集」入口、「导入当前全部」与 `(kind, id)` 复合键定位，并从编译期杜绝同类漏接。
  - 修复切入全失效合集分类时残留上一分类曲目列表的状态错位（`setFavCategoryFilter` / `refreshFavorites` 主动取消在途加载并清空旧 `favItems`），补充专属失效空态文案，同时为收藏夹横向卡片条新增独立滚动复位。
- **修复 Android 发现页右上角链接按钮误跳转曲库（`Batch F2`，Decision `D-01 A` / `D-02 A`）**：
  - 移除 `BiliWaveApp.kt` 中发现页 `onOpenImportLink` 的 `viewModel.selectTab(MainTab.LIBRARY)`，改为原地弹出根级 `ImportMusicBottomSheet` 保持浏览上下文（对齐桌面端行为；外部系统分享 `ACTION_SEND` 维持进入曲库）。
  - 发现页剪贴板与搜索框链接识别升级为 `ShareUrlExtractor.extractInputForResolve(...)` 以保留多行批量与合集链接，清理不可达旧兜底弹窗代码；非曲库页导入成功时 Toast 附带 `去曲库` / `查看合集` 快捷跳转动作。

### Changed
- **优化收藏夹窄屏排版（`Batch F1`，Decision `D-03 A2`）**：分类分段条（`全部 / 我追的 / 自建`）满宽独占零截断（`BiliWaveSegmentedControl` 紧凑态水平内边距收紧至 `6.dp`），「批量导合集」移至下方操作行最右侧并在空夹/失效态仍保持一键可达。
- **补齐测试防线与修复既有 UI 回归用例（`Batch F3`）**：Android JVM 单元测试扩充至 **276 项全绿**（Lint 0 errors）；新增 `DiscoverFavoritesWiringUiTest` 实测点击切换与回调接线，并同步修复 `BiliWaveUiRegressionTest` 中 4 项源自 v2.7.0 的 UI 漂移旧用例（`biliwave_avd` 全套 Instrumentation 回归测试 **7/7 PASS**）。

---

## [3.2.0] - 2026-12-24

基于 [Android 追更合集/批量导入移植与 v1 残留彻底清理计划](doc/plan/2026-12-24-android-subscribed-collections-and-batch-import-plan.md)（`A-01` 采纳极简 2 键版 **A1**，`A-02`–`A-04` 全选 **A**）完成 Batch S1–S6 全量落地、AVD 双主题实拍验收与仓库零 Python 化收口：

### Added
- **FFI V2 桥接与 Android 追更合集 / 多源解析能力（`Batch S1` / `Batch S2`）**：
  - `crates/biliwave-ffi` 向后兼容新增 `get_favorite_folders_v2_json`（并发拉取自建收藏夹与我追的合集/收藏夹，支持单边降级）、`get_collection_items_v2_json`（支持 `created`/`season`/`collected_folder` 单页与 `fetch_all` 全量拉取）及 `resolve_bilibili_input_v2_json`（完整复刻 4 级分流、单有效项回退与 `ugc_season` / `requestedPage` 输出），并同步重编 `arm64-v8a` 与 `x86_64` 双架构 `libbiliwave_ffi.so` 及 UniFFI Kotlin 绑定。
  - Android 数据层扩展 `FavFolderKind`、`FavCategoryFilter`、`FavFolderItem.compositeKey`（`kind:id` 复合键防 ID 碰撞）、`FavFoldersBundle`、`ResolvedSeasonData`、`ResolveInputOutcome` 及 `BiliWaveCoreGateway` / `UniffiCoreGateway` / `LocalDemoCoreGateway` V2 接口；`ShareUrlExtractor` 扩展识别 6 类空间合集/收藏夹/系列链接、`medialist`、`b22.top` 短链及多行批量输入（`extractInputForResolve`）。
- **发现页「收藏夹」极简 2 键升级与「批量添加合集」抽屉（`Batch S3`，Decision `A-01 A1` / `A-04`）**：
  - 发现页「收藏夹」条件展示 `34dp` 紧凑分段条（`全部 / 我追的 / 自建`，无追更项时收拢为轻标题「我的收藏夹」），右侧提供「批量导合集」轻入口；文件夹横条切换复合键并展示 `合集` / `订阅` 语义角标、`UP 主 · N 首` 及失效合集半透明提示；内容层精简为「试听全部」+「导入曲库」（弹出 2 选 1 轻菜单：「导入当前全部（共 N 首）」与「挑几首导入」）。
  - 新增 `BatchSubscribedCollectionsSheet` 原生底部抽屉：支持分类分段、实时搜索、全选/清空/刷新、统计 `已选 N 个 · 约 M 首`、失效/空合集禁选、「收拢为曲库合集（默认开）」/「同时创建同名歌单（默认关）」、逐合集进度条与「取消剩余」，运行期拦截下拉手势、遮罩点击与系统返回，单合集失败/为空自动跳过并汇总名单，结合 `authGeneration` 防登出/切号竞态。
- **「导入音乐」抽屉三态预览与 `ugc_season` 一键切换（`Batch S4`，Decision `A-02`）**：
  - `ImportMusicBottomSheet` 升级 4 行多行输入框、剪贴板合集/多条链接分类识别与「从『我追的合集 / 收藏夹』批量选择 →」快捷入口（未登录态内联提示并可直达登录）。
  - 单视频隶属 B 站合集时默认仅预览当前单曲，并在顶部展示柔和卡片一键切换整套 `ugc_season`；清晰区分同 BV 多 P（`P1 · `）、跨 BV 合集/收藏夹/系列（`1. `，自动归组 `collectionId`）与多行批量（`bili_batch_<ts>` 可选收拢）三种预览态。
- **跨 BV 合集「第 N 首」展示与离线测试扩充（`Batch S2`–`S5`）**：
  - 按 `A-03` 区分曲库跨 BV 合集（`LibraryCollectionKind.CUSTOM`）为 `01`–`NN` 序号与「续播 第 N 首」，避免与同 BV 多 P 的 `P1` 混淆；Android JVM 单元测试扩充至 **270 项全绿**，并完成本机 `biliwave_avd` 暗/亮双主题实拍验收（0 崩溃、0 裁切）。

### Changed
- **彻底清理 v1 Python 残留、CI 精简与文档/ADR 收口（`Batch S6`）**：删除 `server.py`、`requirements.txt`、`legacy/` 与 `tests/contract/`，38 路由与 `library.json` v1 契约快照迁至 `crates/biliwave-server/tests/fixtures/routes_snapshot.json` 并由 `cargo test --workspace` 持续守护；`.github/workflows/ci.yml` 移除 Python 双跑 `contract-tests` Job 并新增 v1 残留反向防回归检查；`ADR-002` 追加 v3.2.0 退役修订，`AGENTS.md`、`README.md` 清理过时 Python 指引。
- **macOS CI / Release 机池弹性配置**：`.github/workflows/ci.yml` 的 `macos-desktop-check` 切换至 `macos-14`；`.github/workflows/release.yml` 在 `workflow_dispatch.inputs` 新增可选 `macos_runner`（默认 `macos-14`），支持在 GitHub 托管 macOS 机池波动时按需切换重试。

### Fixed
- **FFI 并发导入、跨 BV 防错播与状态机加固（`Batch S1` / `Batch S2`）**：
  - `crates/biliwave-ffi` 的 `import_tracks_json` 升级 `Semaphore(4)` + `JoinSet` 保序并发补齐 `cid` 并保护跨 BV 合集元数据与 D-05 单曲回挂；`resolve_audio_stream_fresh_json` 补齐 `ensure_cid_page`（跨 BV `cid <= 0` 固定传 `page = 1`），根除错播原视频第 N 分 P。
  - 修复非合集批量导入误传合集序号为 `page`、部分勾选追更合集曲目序号未保留原位，以及整套/批量导入回调未包裹 `runCatchingNonCancellation` 的异常逃逸风险。

---

## [3.1.0] - 2026-12-24

基于 [合作者成果合并吸收与 macOS 正式版发布计划](doc/plan/2026-12-24-collaborator-merge-and-macos-release-plan.md)（`D-01`–`D-05` 全选 A）完成 Batch M1–M6 全量合入与三端正式版发布：

### Added
- **B 站订阅合集 / 收藏夹整套导入与多源批量解析（`Batch M1` / `Batch M2`）**：
  - `biliwave-core` 与 `biliwave-server` 新增「我追的合集 / 收藏夹」目录拉取（`GET /api/fav/folders?include_collected=1`）、合集/系列/收藏夹/短链（`b22.top`、`av`）链接解析、单视频所属 `ugc_season` 探测、多行批量并发解析（`POST /api/resolve` 四级分流）、收藏夹 `ugc.first_cid` 直取与 `/api/tracks/import` `Semaphore(4)` 并发补齐 `cid`，严格保持 38 条路由冻结与无参响应 100% 向后兼容。
  - 桌面端「B 站收藏夹」视图新增 `全部 / 我追的合集·收藏夹 / 我创建的收藏夹` 分类条、`(id, kind)` 联合定位徽标与失效态提示、一键「导入整套」与「批量添加合集」弹窗（支持分类 Tab、实时搜索、收拢独立合集 / 可选创建同名歌单与逐合集进度条）；导入弹窗升级多行 `<textarea>`（`Cmd/Ctrl + Enter` 解析）与 `#rpSeasonSwitchBar` 所属合集一键切换。
- **macOS 桌面端正式适配与应用内更新全链路（`Batch M3` / `Batch M4`）**：
  - 引入品牌图标 `desktop/src-tauri/icons/icon.icns` 与平台隔离打包配置 `desktop/src-tauri/tauri.macos.conf.json`（`targets: ["app", "dmg"]`、`minimumSystemVersion: "12.0"`、`LICENSE`/`NOTICE` 随包打入，不破坏 Windows 默认 `nsis` 配置）。
  - 桌面壳新增 macOS 原生中文菜单栏（应用/编辑剪贴板/窗口菜单、`Cmd+Q` 优雅刷盘退出、`Cmd+0` 唤出主窗）、Dock 点击重开（`RunEvent::Reopen`）、`BiliWave.app` 同级 `portable.flag` 便携目录识别、`~/Library/Caches/BiliWave/cache` 缓存路径，以及 macOS 菜单栏托盘与全局快捷键提示适配。
  - `crates/biliwave-core::update` 扩展 `MacosArm64`（`BiliWave_<ver>_macos-aarch64.dmg`）与 `MacosX64`（`BiliWave_<ver>_macos-x64.dmg`）更新目标；桌面壳支持 `.dmg` 文件名与受管路径校验，经二次 SHA-256 复检后安装模式执行 `open` 自动挂载 `.dmg`（便携模式 `open -R` 在 Finder 定位）；前端补齐 macOS 平台自适应文案（`yt-dlp` 路径引导、`⌘` / `Option` 快捷键与 `.dmg` 更新提示）。
- **macOS 自动化构建、校验与 CI / Release 流水线（`Batch M5`）**：
  - 新增 `scripts/build_macos.sh`（支持 `--target aarch64-apple-darwin | x86_64-apple-darwin`、`--output-dir`、`--skip-build`，校验版本一致性、`LICENSE`/`NOTICE`/`Info.plist` 与 Mach-O 架构，实现 D-03 双档位 Developer ID 签名公证 / ad-hoc 签名并产出规范 `.dmg` 与 `build-manifest-macos-<arch>.json`）。
  - 扩展 `scripts/release_checksums.ps1` 支持 `.dmg`（统一覆盖 Windows + macOS + Android），扩展 `scripts/check_versions.ps1` 校验 `icon.icns` 非空与 `tauri.macos.conf.json` JSON/版本合法性。
  - `.github/workflows/ci.yml` 新增 `macos-desktop-check`（`macos-latest` 校验 `build_macos.sh` 语法、`cargo check --workspace` 与桌面壳单测）；`.github/workflows/release.yml` 新增 `build-macos` 双架构矩阵并汇入统一 `SHA256SUMS.txt` 与 GitHub Release 资产。

### Changed
- **跨平台凭据存储架构升级（`D-01`）**：新增 `desktop/src-tauri/src/credentials.rs` 与平台中立错误枚举 `PlatformCredentialError`；Windows 保持 Win32 DPAPI 零改动；非 Windows 彻底替换手写 HMAC-CTR，改用标准 `chacha20poly1305` AEAD（`getrandom` 12 字节随机 nonce + `DEFAULT_ENTROPY` AAD、`0600` 原子落盘与损坏备份）；macOS 在正式 Developer ID 签名构建时优先接入原生 Keychain（`security-framework`），ad-hoc / 未签名或测试环境优雅回退 `0600` 独立主密钥文件，单测严格隔离临时目录。
- **导入交互与合集归组优化（`D-04` / `D-05`）**：顶部快捷粘贴单视频若归属 `ugc_season`，保持一键静默入库不强弹窗打断并通过 Toast 提示可于导入窗整套导入；`library::import_tracks` 命中既有普通单曲且本次携带明确 `collectionId` 时自动补挂 `collectionId`/`collectionTitle`（保留原播放次数、收藏状态、裁剪点与自定义标题）。
- **文档与 ADR 同步（`Batch M6`）**：更新 `ADR-003`、`ADR-004`、`README.md`、`AGENTS.md` 与 `doc/README.md`，补齐 macOS 凭据接缝、数据目录、Gatekeeper 放行指引与构建命令。

### Fixed
- **修复合作者原型 6 项逻辑、竞态与边界隐患（`Batch M1` / `Batch M2`）**：
  - 收紧 `extract_batch_video_inputs` 仅提取 B 站 / YouTube 合法主机域名，防止分享文案混入杂链误走批量分支；批量输入仅 1 条有效链接时回退单视频路径保留 `requestedPage` 与 `season`。
  - 隔离跨 BV 合集序号与同 BV 多 P 分 P 号语义，在 `ensure_cid_page` 对缺失 `cid` 的跨 BV 合集条目固定使用 `page = 1`，根除播放错播原视频第 N 分 P 的隐患。
  - 订阅合集与合集全量翻页对非回环端点增加 `120ms` 轻量退避防 B 站 `-412` 风控（不拖慢离线单测）。
  - 前端为整套导入、批量添加合集与目录刷新补齐 `authRevision` 竞态校验（登出/切号立即中止并防脏写），批量任务运行中拦截遮罩/Esc/关闭按钮防误关，并修正跨 BV 合集条目副标题不再显示误导性 `P{n}`。

---

## [3.0.0] - 2026-12-23

基于 [BiliWave Android 3.0 全面体验重塑总架构与实施计划](doc/plan/2026-12-23-android-v3-ux-aesthetics-fluidity-master-plan.md)（Batch V1–V6 全量落地 + 模拟器一/二/三级界面与前后对照全链路审阅验收）完成 Android 端视觉美学、人机交互、播放舞台、状态机逻辑与流畅度的代际跃迁，并同步纳入 Windows 桌面端底部播放 Dock 精调：

### Added
- **BiliWave Android 3.0 视觉设计系统与物理动效基座（`Batch V2` / `Batch V5`）**：
  - 建立 **Warm Obsidian（`#09090C`）× Porcelain（`#F3F4F6`）** 四级 Surface 色阶、`9+3` 排版字阶、三档语义 Scrim 与三层语义按钮家族（`BiliWavePrimaryButton` / `SecondaryButton` / `DestructiveButton`）。
  - 新增 `Motion.kt`（9 类弹簧 Token 与 `LocalReducedMotion` 监听 `ANIMATOR_DURATION_SCALE` 无障碍降级）、`Haptics.kt`（5 级 `BiliWaveHaptics` 原生分层触觉）与 `ArtworkAmbientExtractor.kt`（零重依赖 24×24 降采样 + HSL AA/AAA 安全钳位 + LRU-32 动态封面氛围引擎）。
  - 新增独立 5 秒安全网 `BiliWaveUndoBanner`（覆盖队列删曲原位续播、清空队列完整快照撤销、歌单移出）、歌单独立二级详情页、从曲库多选加歌抽屉、歌单曲目拖拽排序与 2 步剪贴板感知 `ImportMusicBottomSheet`。
- **播放器连续舞台与专业级交互（`Batch V4`）**：
  - 新增 `PlayerOverlayHost`（单 `AnchoredDraggable` 连续跟手展开/下拉 + 底层视差缩放/圆角 + Android 14+ `PredictiveBackHandler`）。
  - 新增自定义纤细三档 Scrubbing 进度条 `BiliWaveSeekBar`（`4dp→8dp` 弹簧扩轨、缓冲进度层、裁剪斜纹、竖向 `1.0x / 0.5x / 0.25x` 精细微调与 `≥ 60` 分钟 `H:MM:SS` 格式化）。
  - 新增 `BatchV1StateAndLogicTest`、`DesignSystemV3Test`、`AppShellAndPlaylistOpsTest`、`BatchV6PerfAndPreResolveTest` 等离线 JVM 测试套件（Android JVM 单测由 180 项扩充至 **235 项全绿**）。

### Changed
- **全端壳层与四大核心页面交互重塑（`Batch V3`）**：
  - **彻底根治全仓 `Surface(onClick)` 48dp 隐形撑胖畸变**：重写统一 `BiliWaveSegmentedControl`（涵盖播放页「封面/歌词」、发现页、设置页主题与裁剪弹窗）与全仓筛选/工具胶囊，实现 `32dp` 紧凑视觉与 `44dp` 无障碍热区解耦。
  - 底部 Chrome 瘦身为 `58dp` 紧凑自定义导航栏 + `56dp` 悬浮 `MiniPlayerBar`（消除进度条圆角红点穿帮），多选态自动收起底栏与 MiniPlayer 彻底消除三层叠盖；以 `TabFadeThrough` 替代 `HorizontalPager` 消除跨页横扫与隐藏页重组；升级单击当前 Tab 智能退二级/回顶与完整分层返回栈。
  - **曲库**：筛选与排序两层解耦、长按单曲直入多选、多 P 合集改中性纸张叠层并进入独立全高详情 Sheet、智能洗歌名增加前后预览确认。
  - **发现**：顶栏合并 `推荐 | 收藏夹` + 搜索/导入释放首屏空间、单行频道条、纯净封面精选大卡（移除封面四角遮挡按钮）、双区搜索（本地曲库+在线结果）、移除 `1.8x touchSlop` 改定向轴锁。
  - **歌单**：升级 2 列四宫格封面网格 + 独立二级详情页 + 贴底多选 `AddToPlaylistSheet`；**设置**：4 大心智分组重排、1 步整合扫码+折叠 Cookie 登录抽屉、退出登录二次确认、后台播放保护实时检测电池白名单、拆掉关于抽屉 6 枚粉色按钮墙、清零内部字段术语。
- **播放器无界歌词与队列升级**：全屏背景与光晕随封面动态渐变、播停封面弹簧缩放、双行歌词预览去框透明化、底部主控去三色拼盘与圆形主钮光学右移居中；歌词舞台去卡片粉框并接入 `DstIn` 上下渐隐、`graphicsLayer` 景深衰减与手滚时间瞄准尺；队列抽屉支持动态高度、右侧手柄直拖排序、`animateItem()` 与「定位当前」浮钮。
- **120Hz 渲染流畅度、图片管道与 TTFA 音频起播工程（`Batch V6`）**：
  - B 站图床封面接入 `@w_h_1c.webp` 分档缩略图降采样与 OkHttp 12 并发连接池；Coil 开启 `RGB565` 与 20% 内存配额；锁屏/通知栏接入 `CoilMediaBitmapLoader` 复用本地缓存；`ExoPlayer` 注入音频级 `DefaultLoadControl`（`600ms` 首播起播缓冲）、共享 HTTP/2 `OkHttpStreamDataSource`、下一首 3 秒稳播静默预解析、单 Key 增量缓存刷新与按需 `100ms` 歌词同步；引入 `compose_stability.conf` 并安全收窄 `proguard-rules.pro`。
  - 模拟器 `bench_android_jank.ps1` 同口径前后实测：冷启动 `2487ms → 1753ms`（`-29.5%`）、主题切换掉帧 `7.53% → 2.08%`（`-72%`）、在播空转 `0.52% → 0.00%`、发现页滚动 `1.18% → 0.48%`。
- **Windows 桌面端底部播放 Dock 视觉精调**：圆形播放/暂停主钮锁定 `1:1` 防变形、播放三角光学右移微调、高光微质感阴影、中窄屏响应式断点折叠优化与 `prefers-reduced-motion` 动效归零。

### Fixed
- **根治 Android 7 项 P0 状态机与并发逻辑隐患（`Batch V1`）**：
  - 引入 `LibraryMutationQueue`（Mutex + 单调版本号）串行化曲库/歌单 RMW 并提供乐观收藏与防重入，杜绝连点丢曲；消除播放期每 500ms 主线程全库扫描与每 5s 写盘击穿根重组；冷启动 2× `loadLibrary` / 3× `SimpleCache` 扫盘压至 1× 异步按需。
  - `PlaybackController` 落地 `onTracksDeleted` 原子批量删曲防连环重启与暂停误开播、`transitionGeneration` 切歌代际锁与连续 3 次失败熔断器、修复 `StreamResolutionRegistry` `byCacheKey` 索引恢复章节切片 `backupUrls` 备用 CDN 切换、移除生产静默假播死锁；`AuthSessionCoordinator` 确认 Cookie `-101` 失效后真注销防僵尸复活；`BiliWavePlaybackService` 覆写 `onPlaybackResumption` 支持后台/蓝牙冷唤醒恢复队列。
  - 修复暗色危险钮 `2.77:1`、浅色底栏 `4.24:1` 与动态取色 `textMuted` 亮度反转对比度问题；`BiliWaveSwipeActionRow` 增设左右 `28dp` 系统边缘返回排除带与真实多行互斥；扩展 `ShareUrlExtractor` 支持 `bili2233.cn` 与 `bilibili.com/list/...`。

---

## [2.7.0] - 2026-12-23

基于 [全端体验升级、Android 18 项压测 + 38 项逻辑与交互深度审计及桌面端「B 站收藏夹」总方案](doc/plan/2026-12-23-desktop-favorites-and-android-full-audit-plan.md) 完成 Windows 桌面端「B 站收藏夹」一级视图、Android 播放器手势与全端渲染流畅度根治、38 项操作逻辑与人机交互修复及长效自动化测试体系建设：

### Added
- **Windows 桌面端「B 站收藏夹」一级视图（`Batch M6`）**：
  - 侧栏主导航「音乐推荐」下方新增独立一级项「B 站收藏夹」（与本地「我喜欢」清晰区分），支持收藏夹横向切换、封面卡片浏览、点击直连试听、整夹「播放全部」、单曲 `+` 多 P 自动探测入库、右键菜单、夹内标题/UP 主实时筛选与分页去重加载。
  - 支持多选批量导入（「全选未入库 / 全选本页」、自动建同名歌单、串行补 `cid` 防重入锁定）、扫码/Cookie 登录自动拉夹、登出/过期立即清缓存防隐私残留与「定位当前播放」回跳；移除冗余旧搬歌弹窗 `#favImportModal`，原入口统一跳转至一级视图。
- **双端自动化回归与帧率基准体系（`Batch M5`）**：
  - 新增 18 项端到端 Android 硬件帧率基准脚本 `scripts/bench_android_jank.ps1`（输出 `results.csv`、`report.md` 与播放器下滑录屏）。
  - 首次落盘 Android Compose Instrumented UI 回归套件 `BiliWaveUiRegressionTest.kt`（覆盖 4 Tab 导航、`BackHandler` 返回栈、搜索/筛选/主题持久化及全屏播放器下滑逐帧 Y 坐标单调性与零回跳断言）。
  - 新增桌面端 `tests/web/test_favorites_view.mjs`（9 项离线单测）及 Android `PlaybackEngineTest`（16 项）、`PlayerComponentPolicyTest`（4 项）、`AndroidAuditTest`（9 项）JVM 单测。

### Changed
- **Android 播放器手势与全端渲染流畅度根治（`PERF-01` ~ `PERF-08`）**：
  - **根治全屏播放器下滑抖动与松手闪跳**：将竖向手势监听移至 `.graphicsLayer { translationY = ... }` 之前的静止外层容器，消除局部坐标反馈环与组合期高频重组；移除整页半透 Overdraw；接入 `VelocityTracker`，达距离/速度阈值后从当前位置顺滑滑出屏幕再关闭。
  - 封面横滑与迷你播放条滑动改用 `graphicsLayer` 绘制层位移；`PlayingEqualizerOverlay` 改写为单 `Canvas` 绘制（播放中静止空载 `slowUI = 0`）；发现页曲库状态判定预建 `HashSet` 实现 `O(1)` 查找；缩略图按目标像素显式降采样并取消小图列表淡入；隔离输入法动画期间 `bottomChromeHeightPx` 根级回写与行滑组合期高频 `offset`；拆细设置页巨型分组 Item 并使用初始索引定位队列弹层。
  - 同口径模拟器复测：`T15` 发现页快滑掉帧 `14.04% → 4.31%`、`T10` 封面滑切歌 P99 `400ms → 101ms`、`T11` 封面/歌词切换 `11.26% → 3.59%`、`T17` 设置页滚动 `22.46% → 8.86%`、`T13` 队列弹层 P99 `300ms → 81ms`。
- **Android 对比度、布局与设置体验统一（`HCI-24` ~ `HCI-27`、`HCI-36`、`HCI-38`）**：
  - 补齐动态取色 `onBrandPrimaryFill` 与 `SwipeAction` 自适应 AA 对比度前景色，强化深色分段控制器选中态；修复 360dp–390dp 歌单工具栏、合集控制栏与裁剪调整行溢出；缓存「清理」增加二次确认与空态禁用，将「列表滑动快捷操作」归位至外观组；歌词顶栏保留多 P 后缀并收紧省略间距。

### Fixed
- **Android P0 播控状态机、数据安全与模态反馈（`HCI-01` ~ `HCI-06`）**：
  - 解决所有 `ModalBottomSheet` / `AlertDialog` 遮挡底层 Toast 的问题：队列弹层内置可见可点的「撤销」条，Cookie/JSON/关于/二维码/精选 UP 弹窗改用内联状态与报错反馈。
  - 备份导入增加破坏性二次确认（展示曲目/歌单数并提示本地路径剥离）、分离 JSON 导出复制与粘贴导入、导入后同步缓存/播放模式与流注册表。
  - 修复 `Player.STATE_ENDED` 后播放键失灵、切歌或解析失败时上一首继续出声并串写进度与歌词、移出当前曲目导致 ExoPlayer 时间线错位、以及 `promoteTrack()` 存在重复正式曲目时损坏 `currentIndex` 与 ExoPlayer 计数的问题。
- **Android 全端返回栈、搜索、账号与曲库/合集/歌词修复（`HCI-07` ~ `HCI-23`、`HCI-28` ~ `HCI-37`）**：
  - 补齐曲库搜索/多选、歌单多选、发现收藏夹多选/搜索及主 Tab 的按页门控 `BackHandler`，切 Tab 自动退出多选；搜索提交与点历史/氛围词自动收起软键盘。
  - 发现页搜索新增 `committedSearchQuery` 消除改字翻页串词；登出/过期/切号取消在途收藏夹请求并清理状态；修复收藏夹重复页无限分页死循环、刷新/加载更多报错混淆与多处异步防重入锁；补齐 Android 8–9 保存二维码权限兼容。
  - 修复「播完本首」定时在单曲循环/1 首队列永不停止、`MiniPlayerBar` 隐藏播放报错、空队列未复位全屏态、换词结果跨曲残留与弹窗未锁目标曲目、歌词滚动长拖 4 秒强拉回、进度条松手回跳竞态与暂停/外部 seek 冻结、临时播放模式跨重启泄漏、曲库多选计数失步、`renameCollection` 漏同步 `collectionTitle`、合集搜分 P 截断队列与拆章章号错乱、重复加歌单误报成功及旋转丢状态等问题。

---

## [2.6.1] - 2026-12-23

基于 [双端实测 UI、手势与逻辑深度审计及整改方案](doc/plan/2026-12-23-live-ui-gesture-logic-audit-plan.md) 完成双端实机与模拟器全链路巡检中定位的 22 项 UI、手势与播放逻辑修复：

### Added
- **Android 列表滑动手势开关**：在「设置 → 播放与缓存」新增持久化开关「列表滑动快捷操作」（默认开启），方便按个人习惯自由启停列表行左/右滑快捷操作。
- **回归测试补强**：新增 `biliwave-server` 图片代理 `Vary: Origin` 单元测试，以及 Android `SwipeAndDiscoverTest`、`TrackTitlesTest` 9 项手势阈值与多 P 标题/歌词回归测试（Android JVM 单测升至 150 项）。

### Changed
- **Android 手势体系重构与发现页刷新统一（`A-01` ~ `A-03`）**：
  - 全面以自定义 `BiliWaveSwipeActionRow` 替换发现、曲库、歌单、队列 4 处过度敏感的 Material 3 `SwipeToDismissBox`：采用严格横向轴锁（`|dx| >= 1.8 * |dy|`）与纯位移门限（取消 `125.dp/s` 低速甩动穿透触发），松手达标后才触发并配以触觉反馈；`MiniPlayerBar` 切歌阈值提升至 `72dp`。
  - 发现页「推荐」下拉刷新与 `换一批` 统一推进下一批内容，修复顶部「精选推荐」横向大卡吞噬竖向手势的问题，并**彻底移除界面与提示中的「第 N 批」冗余文案**。
- **Android 发现页、收藏夹与视觉精修（`A-07` ~ `A-11`）**：
  - 发现页 `试听` 与 `换一批` 移至「精选推荐」区块标题栏，完整释放 5 个频道（`精选 UP / 为你推荐 / Hi-Res / 翻唱 / 歌单`）同排可见；UP 栏「+ 管理」与「⇅ 最热」补齐间距；「精选推荐」大卡右上角新增快捷 `+` / `✓` 入库角标。
  - 收藏夹移除顶部重复「批量导入」图标，中英文收藏夹卡片统一为 `64dp` 等高。
  - 全屏播放页底栏左右按钮等宽对齐使暂停键严格居中；提升深色模式顶部「封面 | 歌词」选中胶囊对比度、统一深色 `MiniPlayerBar` 底色与队列封面占位图标；补充 `values-night-v31` 深色冷启动闪屏主题；精简「关于 BiliWave」主版本展示为 `v2.6.1` 并统一按钮配色。

### Fixed
- **Windows 桌面端试听封面、底栏与弹层根治（`D-01` ~ `D-11`）**：
  - 修复 WebView2 下普通 `<img>` 与 `crossOrigin="anonymous"` 共用 `/api/img_proxy` / `/api/cover/{id}` 引发的 CORS 缓存污染（服务端固定附加 `Vary: Origin`，前端增加匿名加载失败无 CORS 降级重试），彻底消除试听曲目在底栏与沉浸舞台的封面空白。
  - 修复底栏 `+ 加入曲库` 垂直偏移走形、左栏过窄导致曲名/歌手被压成 1–3 字、沉浸舞台右上角 `+ 加入曲库` 被压成竖排单字溢出胶囊、展开态 `0:21` 压盖封面左上角与重复按钮重叠等问题（`#npAddLibraryBtn` 迁入徽章行、沉浸态隐藏底栏重复按钮并增加顶部净空）。
  - 修复 `1080P 高清` 与 `音量均衡` 弹层互不互斥叠盖、打开设置未收起队列抽屉、弹窗背景焦点穿透、隐藏沉浸舞台向无障碍树泄漏控件、黑胶无封面中心轴孔露出音符毛刺、展开按钮箭头未翻转、切换发现分类不回顶及超 60 分钟视频显示 `419:38`（现规范为 `H:MM:SS`）。
  - 优化侧栏搜索占位符长度、高级设置 `yt-dlp.exe` 输入框高度、收藏夹搬歌复选框配色与默认不自动全选、单曲曲库隐藏冗余「最近加入」区块。
- **Android 全屏封面横滑与多 P 合集修复（`A-02`、`A-04` ~ `A-06`）**：
  - 修复全屏播放页封面横滑把 `coverDragX` 硬截断在 `±120px` 导致 420dpi+ 高分屏永远无法触发切歌的数学级缺陷（改用 `dp` 标尺 `68dp` 阈值 / `108dp` 上限）。
  - 修复从发现页导入多 P 合集强行打断当前播放的问题（`importAutoPlay` 按来源与播放态自动决策）；短/通用分 P 名（如 `SDR`/`HDR`/`P1`）在迷你播放器、全屏页、队列与通知栏保留合集主标题上下文，自动歌词匹配优先采用清洗后的主歌名避免跑偏。
  - 修复曲库展开合集 `继续播放 P1 · mm:ss` 与折叠态 `上次 P1 mm:ss` 被错误截断、播放中合集按钮未同步暂停态、以及展开分 P 进度条圆角溢出与配色不统一问题。

---

## [2.6.0] - 2026-12-23

基于 [全端深度审计、安卓登录/发现页根治与 UI 体验重塑方案](doc/plan/2026-12-23-full-audit-login-discover-ui-remediation-plan.md) 完成 Batch 1–6 全量缺陷治理、Android 全端 UI 统一重塑与双端安全/稳定性/CI 加固：

### Added
- **Android 同机扫码保底链路与完整 Cookie 解析**：支持通过 `bilibili://` 应用深链唤起哔哩哔哩 App 授权（补齐 `<queries>` 声明）与一键「保存二维码到相册」扫一扫登录；Cookie 登录支持直接粘贴浏览器完整 `Cookie:` / `SESSDATA=...` 字符串并规范化提取三字段，附带明文切换；新增 `refresh_auth_status_json` 启动会话校验与 `get_favorite_items_v2_json` 真实 `hasMore` 分页。
- **Android 共享 "BiliWave Tactile Depth" 设计体系与骨架屏**：新增 Shimmer 骨架屏（`DiscoverSkeletonList` / `LibrarySkeletonList`）、统一分段控制器 `BiliWaveSegmentedControl`、搜索条 `BiliWaveSearchBar`、标准曲目行 `BiliWaveTrackRow`、发现页 `16:10` 精选横滑卡与 `76×48dp` 媒体行、统一底部抽屉/弹窗原语及搜索情绪快捷词。
- **桌面端损坏曲库保护横幅与 Web 自动化测试**：`library.json` 损坏降级进入空库时在顶部展示醒目恢复横幅并锁定自动保存，直至用户明确确认或还原 `.corrupt.*` 备份；新增 `tests/web/test_queue_and_core.mjs` 并在 CI 中自动执行全部 `tests/web/*.mjs` 单测。

### Changed
- **Android 全端 UI 统一重塑（"BiliWave Tactile Depth"）**：
  - 全面淘汰无模糊伪毛玻璃，升级为暗色黑曜炭 / 浅色温润瓷白不透明色阶分层、`0.75dp` 发丝边与 WCAG AA（≥ 4.5:1）语义对比度；Android 12+ 壁纸动态取色同步派生背景渐变与容器底色；补齐 11 档 `BiliWaveTypography` + 等宽数字 `tnum`；删除废弃 `GlassCard`。
  - 曲库、歌单与播放队列统一曲目行规格、4 档圆角体系及 `44–48dp` 触控热区；全屏播放页重构为「封面优先 + 歌词双视图」并补齐 TalkBack 语义隔离；`MiniPlayerBar` 水平缩进底边进度条；软键盘弹起自动隐藏底栏与迷你播放条并动态避让 Toast；主导航 `HorizontalPager` 禁用横向滑动消除手势打架；API 29+ 关闭浅色导航栏强制对比遮罩；完整保留设置页一级零工程黑话文案与 3 分组结构。
- **Android 15+ 16KB 页对齐与构建/发布流水线升级**：
  - 升级 `net.java.dev.jna:jna` 至 `5.16.0`，消除 Android Lint 全部 `Aligned16KB` 警告；同步重编 `arm64-v8a` / `x86_64` 双架构 `libbiliwave_ffi.so`（嵌入 `biliwave-core 2.6.0 (UniFFI + rustls-tls)`）并与 `biliwave_ffi.kt` 保持零漂移。
  - 升级 `scripts/build_android.ps1`（Debug 默认双 ABI、校验 `.so` 新鲜度/版本串与 `uniffi-bindgen` 漂移）、`scripts/check_versions.ps1`（扩展至 14 项全量门禁，含双 `.so` 嵌入版本与 `#aboutVersionBadge`）、`scripts/bump_version.ps1`、`scripts/build_windows.ps1`/`verify_windows.ps1`（支持 `CARGO_TARGET_DIR` 与 `npm ci`）及 `.github/workflows/{ci,release}.yml`（接入 Web JS 单测、修复 `workflow_dispatch` 发版跳过、缺失 `apksigner` 硬失败）。

### Fixed
- **Android 登录与发现页阻断根治（`LD-01` ~ `LD-16`）**：
  - 修复扫码轮询用 URL 解码后的 `data.url` 覆写 `Set-Cookie` 破坏 `%2C`/`+`、建码/轮询并发竞态与关闭弹窗报错、切号残留旧 `bili_jct`/`DedeUserID`、Cookie 登录后不刷新发现页、Keystore 异常静默降级 Demo 模式及异步 `.apply()` 丢凭据、Release R8 混淆 `QrLoginStatus`。
  - `BiliClient` 懒加载 `/x/frontend/finger/spi` 真实 `buvid3`/`buvid4` 并补齐标准 `Accept`/`Accept-Language` 请求头与 `/x/space/wbi/arc/search` 的 `dm_*` 参数（保持 `wbi.rs` 与 `server.py` 契约冻结一致）；修复核心静默吞掉 `-352`/`-412`/429 与网络异常返回空数组的问题；缩短「为你推荐」单轮超时并首轮风控早停；修复 Kotlin `runCatching` 吞 `CancellationException` 覆写新请求并引入代际门控；区分「换一批」递增翻页与刷新、修复空态下拉刷新弹回与切频道残留旧列表。
- **Android 播放、缓存与更新修复（`AU-01` ~ `AU-23`）**：
  - 修复「播完本首」定时关闭误清提示与误增下一首 `playCount`；分离完整离线缓存 `_cachedKeys` 与磁盘占用统计防止播 2 秒误标已缓存；修复 `order_once` 锁屏/蓝牙上下曲回绕、在播热改掐头去尾实时生效、试听转正后 403/410 恢复与 `backupUrls` 切换、暂停/`ON_STOP` 强制落盘断点、`playCount` 实时同步与 `originalQueueIds` 快照持久化、发现试听禁用无效正式歌词保存、合集倒序起播、`+` 入库加载锁、收藏夹批量取消全选、屏幕旋转保态与歌词偏移舍入精度。
  - Android 更新器校验 `arm64-v8a` ABI，缺失 SHA-256 严格 Fail-Closed 导流发布页，并正确管理抽屉关闭时的在途下载任务。
- **共享 Rust Core、桌面本地服务与 Tauri 壳安全/稳定性加固（`CD-01` ~ `CD-17`）**：
  - 修复 `credentials.dpapi.json` 损坏或换机导致桌面端启动崩溃的问题（自动备份 `.corrupt.*` 并以未登录态启动），凭据写盘改为事务暂存 + 原子替换；更新器改为 Rust 侧权威会话缓存、严格 Fail-Closed SHA-256、移入应用缓存目录、启动前复检哈希并先 `shutdown_sync()` 再拉起安装器；便携版隔离 WebView2 数据与窗口状态并禁用发布包 CWD `./web` 回退。
  - 接入连接时 `SafeDnsResolver` 封堵 `/api/cover/{id}` 与 `ytdlp` 直链 SSRF/DNS 重绑定；收紧 `is_safe_cache_key` 阻断 Windows 盘符与保留设备名路径逃逸；收紧 `ytDlpPath` 仅允许本地非 UNC `yt-dlp` 并补 `--`；新增短效路径级 HMAC 媒体令牌并移除 CSP `'unsafe-inline'`；修复缓存清理与后台下载竞态、Hi-Res 升级提前删旧缓存、歌词偏移 `0.0` 归零/4 位小数 LRC/试听歌词写盘泄漏、全局 `playMode` 归一化、空 `priorityUps` 复活、短链展开与 `upload_local` 保序。
- **桌面 Web 前端修复（`WA-01` ~ `WA-28`）**：
  - 修复行内重命名切视图冻结曲库列表、暂停移除当前曲目无法再播、含合集视图多选/连选/全选/倒序与章节续播、发现/搜索/收藏夹旧请求覆写、合集护航模式被重置、模板 HTML 注入转义与扫码 SVG 改为 `<img>` 渲染、桌面端「最多播放」`playCount` 递增、WebView2 排序下拉框暗色配色、多选底栏层级遮挡与响应式偏移、合集定位与手动折叠、大合集筛选中文输入法打断、首次进托盘延迟提示及模态框 Tab 焦点循环。

---

## [2.5.0] - 2026-12-23

### Added
- **Android 共享轻量化 UI 原语体系（`BiliWavePrimitives.kt`）**：沉淀 `BiliWaveTopBar`、`BiliWaveMultiSelectTopBar`、`BiliWavePillChip`、`BiliWavePlayPillButton`、`BiliWaveCircleIconButton`、`SoftCardContainer`、`DrawerQuickActionTile`、`DrawerSheetActionRow`、`DrawerMetaBadge`、`BiliWaveEmptyState` 与 `BiliWaveBatchBar`，统一曲库、发现、歌单、设置与播放页视觉语言与交互标尺。
- **发现页在播高亮与跨页查重提示**：发现/收藏夹/搜索列表支持实时高亮当前正在试听的条目；「加入歌单」弹窗新增 `✓ 已在歌单` 查重标记，避免重复添加。

### Changed
- **Android 全页面风格对齐曲库标杆**（详见 [Android 端全页面风格统一与 UI/逻辑深度审计优化方案](doc/plan/2026-12-23-android-ui-unification-and-audit-plan.md)）：
  - **发现页**：顶部由 5 层固定堆叠收敛为极简顶栏 + 轻胶囊分段（`推荐 / 收藏夹 / 搜索`），筛选/UP/排序/试听条移入列表首部随滚动让位；列表改无边框通透行并移除冗余独立 `▶` 按钮（点整行即试听），释放歌名显示宽度与首屏视口；升级 2 段式 4 宫格底部抽屉、收藏夹固定底部批量栏与统一空态。
  - **歌单页**：顶栏、空态、头卡（`0.6dp` 柔边框，右侧收敛为 `▶` + `⌄/⌃`）与展开控制条全面对齐曲库合集视觉语言；歌单内曲目改为缩进无边框通透行（补齐时长、离线缓存小勾与收藏红心）；多选模式升级为底部固定浮动操作栏，歌单与曲目抽屉升级为 2 段式布局。
  - **设置页**：完整保留 3 分组与一级零工程黑话文案，对齐 `0.6dp` 柔面片卡片、分割线与顶栏基线；取消已登录账号昵称整行染绿，改以中性主色配极简状态圆点；接入双击底栏「设置」回顶。
  - **全屏播放页、迷你播放条与播放队列**：全屏播放页次级工具栏升级为 5 等分免横向滚动「图标 + 微标签」栏，顶部补齐轻量队列来源微标，歌词区去硬描边并优化 360dp 窄屏偏移控制条；迷你播放条轻量化并紧缩右侧按钮释放标题宽度；播放队列改无边框通透行；无封面/头像占位渐变响应壁纸动态取色。

### Fixed
- **高危状态与凭据隔离修复（BUG-01）**：设置页导出 JSON 文本框与 Cookie 输入框由 `rememberSaveable` 改为 `remember`，消除大曲库切后台触发 `TransactionTooLargeException` 崩溃与敏感凭据写入 `SavedInstanceState` Bundle 的隐患。
- **定时关闭每秒全 App 重组性能回退修复（BUG-02）**：`PlaybackController` 拆出独立 `sleepTimerState: StateFlow<SleepTimerState>`，定时关闭倒计时仅触发局部徽标重组，恢复 A-11 渲染性能隔离。
- **删除合集缓存泄漏与断点清理修复（BUG-03）**：`deleteCollection()` 补齐无兄弟 `cacheKey` 时的本地音频缓存文件清理，删除单曲/批量/合集同步清理关联长音频断点记录。
- **导航与手势逻辑修复（BUG-04 ~ BUG-15）**：
  - 修复收藏夹批量导入态切换主 Tab 锁死 `HorizontalPager` 左右滑动的问题；
  - 发现页 3 个子 Tab 改用独立 `LazyListState`，根除切换子 Tab 误触发翻页与滚动位置丢失；搜索空白态禁用无效下拉刷新；
  - 修复曲库「播放全部 / 随机播放 / 点击单曲」队列顺序与合集分组视图不一致的问题；
  - 修复播放队列左滑移出后点击「撤销」复原卡在滑出态的问题；
  - 修复曲库搜索自动展开合集无法手动收起、筛选态未显示 `已筛选 M / 共 N 集` 的问题；
  - 修复发现页解析分 P 强跳曲库 Tab、曲库按章节拆合集强跳歌单 Tab（现留在曲库原地并自动展开新章节合集）；
  - 修复迷你播放条轻点微动被拖拽手势吞掉、多选底栏被 Toast 胶囊遮挡、以及歌单新建/重命名空名按钮未禁用与删歌单残态问题。

---

## [2.4.0] - 2026-12-23

### Added
- **双端多 P / 章节合集体系与有声书断点续播**（详见 [曲库界面美学减负与多 P / 有声书合集体系优化方案](doc/plan/2026-12-23-library-ux-redesign-and-multipart-collection-plan.md)）：
  - **智能合集自动折叠与原位展开**：曲库中同一 `bvid` ≥ 2 条多 P 分集或同视频拆章切片自动折叠为单张叠层合集卡（拆章与原视频严格分桶隔离，单条不强行包裹，存量老数据零迁移自动归组）；点击原位手风琴展开查看正序分 P，支持 200P+ 懒加载流畅滚动、单合集正/倒序切换、定位当前集及 ≥15 集内联搜索分 P。
  - **有声书断点续播与防打乱章节保护**：客户端本地节流持久化合集（及 ≥10 分钟长音频）听到的集数与播放秒数，集尾自动推进至下一 P，合集卡支持一键「继续播放 Pxx · mm:ss」秒级续听；全局处于随机模式时播放合集自动临时切为顺序播完停止（`order_once`），切回普通曲库后恢复全局模式。
  - **合集全链路管理与多 P 探测**：支持合集整集加入队列/歌单、检查并补齐更新分 P（自动标注已入库分 P 并仅预选新增集）、重命名合集（批量同步 `album`）、删除整个合集及多选三态复选框；发现/搜索/收藏夹点击 `+` 加入曲库前自动探测多 P，单 P 秒入库、多 P 弹出确认面板引导整集归入合集；多 P 导入默认归入曲库合集，不再默认塞进「自建歌单」。
- **共享核心与 FFI 底座补齐**：`biliwave-core::library::import_tracks` 改为头部批量正序插入（修复多 P 导入 P1..Pn 倒置问题）；`patch_track` 白名单扩展支持 `album` 及可选 `collectionId`/`collectionTitle`（保持 `library.json` v1 兼容与 38 路由冻结零新增路由）；Android `ResolvedBiliCandidate` 补齐 `album` 透传并同步重编 `arm64-v8a`/`x86_64` `libbiliwave_ffi.so`。

### Changed
- **Android 曲库界面美学重塑与心智减负**：
  - 顶部由 4 层固定堆叠收敛为 1 行极简标题与三图标栏（`🔍` 按需展开搜索、`＋` 导入来源菜单、`⋯` 排序/多选/智能洗歌名）+ 1 行随列表滚动的轻量筛选/播放条，大幅释放首屏空间且零功能阉割。
  - 普通单曲改用无边框通透列表行，取消「已缓存整行副标题染绿」的视觉噪音，改为中性灰元数据配极简离线小勾；单曲与合集底部操作抽屉重构为「顶部高频 4 宫格 + 精简次级列表」2 段式布局。
- **Windows 桌面端曲库同步减负与去重**：
  - 「最近加入（`featuredShelf`）」改为按单曲/合集单元去重，消除多 P 有声书同封面霸屏问题；本地搜索补齐 `album` 匹配，仅命中部分分 P 时自动展开合集并高亮命中集；精简顶栏重复导入条（仅空库显示）并将低频整理动作收敛至 `⋯` 菜单。

---

## [2.3.0] - 2026-12-22

### Added
- **双端发现页「试听与入库解耦」**（详见 [双端发现页重构与交互体验全面优化方案](doc/plan/2026-12-22-android-desktop-discover-and-interaction-plan.md)）：
  - 点击发现/推荐/搜索/收藏夹曲目或点击播放改为纯在线试听（临时 `preview_*` 曲目），不再自动写入 `library.json` 也不挤占离线缓存；仅显式点击 `+` 时入库并实时显示 `✓` 在库状态。
  - 正在试听的曲目点击 `+ 加入曲库`、收藏 `♡` 或「加入歌单…」时支持原地无缝升级（Promote），不中断当前播放；队列「另存为歌单」自动批量导入其中的试听曲目。
  - 服务端在既有 `/api/stream/{id}`、`/api/tracks/{id}/qualities`、`/api/tracks/{id}/lyrics` 识别保留 ID `preview`，零新增路由，严格保持 ADR-002 38 路由冻结。
- **Android 发现页功能全拉齐桌面端**：补齐 5 档推荐频道（精选 UP / 为你推荐 / Hi-Res / 翻唱 / 歌单）、精选 UP 聚合筛选与增删管理（最热/最新切换）、搜索 4 档排序与本地历史记录（支持 BV 链接直达选集解析）、B 站收藏夹「试听全部 + 批量导入并自动建同名歌单」、卡片播放量与在库状态、列表触底自动分页。
- **Android 手势与深度管理体系**：
  - 一级主 Tab 支持 `HorizontalPager` 左右滑动切换并保留滚动位置，支持双击底栏回顶；列表侧滑与多选态自动锁定 Pager 防误翻页。
  - 新增 `GlassCard` 长按震动与统一单手底部操作抽屉；支持播放队列/歌单左滑移出配 4.2 秒可撤销 Toast、曲库左滑删曲确认与右滑下一首播放、发现页左右滑快捷操作；MiniPlayer 支持左右滑切歌与上滑展开；全屏播放页支持跟手下拉收起、封面左右滑切歌及歌词 4 秒防抢滚冷却与「回到当前句」。
  - 补齐曲库/歌单多选批量整理、曲库 4 维排序、单曲歌名/歌手编辑（含智能提取）、掐头去尾编辑、>6 分钟长视频一键按章节拆歌单及播放队列曲目调序。
- **Windows 桌面端 8 项交互升级（`D-01`–`D-08`）**：
  - 发现/搜索页同步纯试听解耦、在库 `✓` 标识、卡片右键菜单及推荐/搜索分页「加载更多」。
  - 新增侧栏歌单右键菜单与歌单重命名、曲目 `Ctrl`/`Shift` 多选与浮动批量栏、曲目拖拽入侧栏歌单、歌单与播放队列拖拽调序。
  - 新增曲库 5 维排序、定位当前播放、「最近加入」Shelf 仅全部音乐展示且可折叠、搜索框清空按钮、队列另存为歌单 `O(1)` 批量写入优化、`Ctrl+F`/`/`/`Q`/`L`/`↑↓`/`F2`/`Del`/`?` 快捷键体系与速查弹窗，以及倍速播放（0.75x–2.0x）与定时关闭。

---

## [2.2.0] - 2026-12-22

### Added
- **4 态播放模式与真洗牌播放队列**（详见 [设置与播放队列优化方案](doc/plan/2026-12-22-settings-ux-and-queue-playback-model-plan.md)）：双端升级 `list_loop`（列表循环，兼容旧 `sequence`）、`shuffle`（Fisher-Yates 真洗牌与历史上一首回退）、`single`（单曲循环）与 `order_once`（顺序播完停止），新增歌单级默认播放模式（`Playlist.extra.defaultPlayMode`）、队列另存为歌单与冷启动队列恢复。
- **应用内检查更新与校验闭环**（详见 [轻提示、检查更新与文档精简方案](doc/plan/2026-12-22-toast-updater-and-docs-plan.md)）：在 `crates/biliwave-core::update` 新增 GitHub Releases 版本检测与 SHA-256 校验核心，支持 24 小时节流自动静默检查、手动检查与忽略版本；Android 支持应用内下载并拉起系统安装器，Windows 通过 Tauri Commands 支持安装版自升级与便携版数据保护下载。

### Changed
- **设置页心智减负与三列表术语统一**：全端停用歧义词「播放列表」，统一「曲库 / 歌单 / 播放队列」三层模型；Android 设置主页收拢为顶部账号条与 3 组极简列表（低频备份与关于项移入底部抽屉，一级界面移除底层工程术语）；Windows 桌面设置入口正名为「设置」并分离常规项与折叠高级项。
- **Android 轻量提示重塑**：以主题自适应液态玻璃悬浮胶囊替代默认深色 Snackbar，建立静默自明状态 / 1.6s 轻提示 / 3.2s 错误提醒三级反馈降噪并支持新消息即时顶替。
- **人机友好文档精简**：重写精简 `README.md`（前置普通用户下载引导与仓库结构速查表，移除重复体积战报），收口 `AGENTS.md` 与 `doc/README.md` 分离现行规范与历史归档并补充三列表、更新模块及 FFI `.so` 重编红线。

---

## [2.1.0] - 2026-12-22

基于 [全端架构、单端交互体验、视觉外观与开源署名合规改进计划](doc/plan/2026-12-22-architecture-ux-attribution-improvement-plan.md) 完成 Batch 0–5 全量架构治理、合规落地、双端交互与视觉升级：

> **Android 升级提示（正式 Release 签名切换）**：自 `v2.1.0`（`versionCode = 4`）起，Android Release APK 正式启用独立发布 Keystore 签名与 R8 混淆压缩，不再使用调试签名。若你正在使用 `v2.0.0` / `v2.0.1`，由于签名证书变更系统不允许直接覆盖安装，**请先在应用「设置」中导出 `library.json` 备份曲库，再卸载旧版并安装 `v2.1.0` 后导入恢复**。

### Added
- **开源合规与署名体系（Batch 0）**：
  - 根目录新增 `NOTICE` 文件，补全早期项目（`sunyiming122-ai` / B 站 `极其极其极其Cat`）致谢、维护署名（`Dongyurocket`）及核心开源依赖声明；在 `LICENSE` 保留原版权行与 MIT 全文的基础上追加 `Dongyurocket` 版权行。
  - Windows NSIS 安装包、绿色便携 ZIP 与 Android APK 均自动随包打入 `LICENSE` 与 `NOTICE`，并完善 PE 版权/发行商元信息。
  - Web 桌面端与 Android 设置页统一上线「关于 BiliWave」面板与离线 MIT 许可/致谢展示。
- **新版品牌应用图标（Batch 4）**：全端统一替换新版 BiliWave 品牌视觉图标，覆盖 Windows 桌面端（`.ico` / 多尺寸 `.png` / 系统托盘）、Web 前端（`web/icon.png` 与侧栏品牌标）及 Android 自适应启动图标（含 Android 13+ `monochrome` 单色图标）。
- **Android 端核心能力补齐（Batch 3 & 4）**：
  - 引入进程级 `BiliWaveApplication` 统一持有核心网关与播放控制器，并支持从后台通知栏重进时与 `MediaController` 反向同步播放状态。
  - 引入 `ResolvingDataSource` 实现纯 B 站全在线队列后台/锁屏/蓝牙连播与 403/过期流自动重拉续播。
  - 接入 Media3 `SimpleCache` 落地真实「边播边缓存」与缓存上限设置，以及曲库离线筛选与本地搜索。
  - 接入 Coil 实现全端高清封面/头像及锁屏防盗链 `BitmapLoader`；补齐队列弹窗、全屏收藏、定时关闭、倍速播放、手搜换词/自贴歌词/词源重置、推荐分页与下拉刷新、多 P 勾选建歌单、SAF 本地导入导出与亮/暗及封面动态主题。
- **工程化与质量门禁（Batch 5）**：
  - 新增统一版本号治理与构建发布脚本（`scripts/bump_version.ps1`、`scripts/check_versions.ps1`、`scripts/build_android.ps1`、`scripts/release_checksums.ps1`）及 GitHub Actions `ci.yml` / `release.yml` 流水线。
  - `tests/contract/` 上线 `--target=python|rust` 双跑契约回归测试，自动对齐验证 `server.py` 与真实运行的 `biliwave-server` HTTP 实例。
  - 新增本 `CHANGELOG.md` 并在 `doc/README.md` 建立全仓文档索引。

### Changed
- **核心与服务端架构加固（Batch 1）**：
  - `crates/biliwave-ffi` 并入根 Cargo Workspace（`cargo test --workspace` 自动覆测），升级结构化 `FfiError`、`force_refresh`、批量歌单保存与双语候选歌词保存。
  - `LibraryStore` 损坏自动生成 `.corrupt.*` 备份并引入脏标记按需刷盘与 Windows 真原子替换，防止启动异常退出覆写原曲库。
  - `CacheManager` 修复拆章共享 `cacheKey` 复用与引用计数删除，升级真 LRU 淘汰、并发下载限流与孤儿 `.part` 清理；`BiliClient` 支持 WBI 失效自愈、CDN `backupUrl` 切换与多 UP/搜索有限并发聚合。
  - `GET /api/health` 保留 `version: "1.0.0"` 兼容冻结契约，同时扩展 `appVersion` 与 `capabilities` 对象；优化 `HEAD` 流请求、64 KB 读写缓冲与 3 秒确定性优雅停机。
- **Windows 桌面壳与 Web 前端升级（Batch 2 & 4）**：
  - 持久化 `closeToTray` 设置、补齐启动异常原生中文提示、动态托盘曲目状态、首次进托盘引导、`yt-dlp.exe` 动态路径配置、深色标题栏与全局快捷键状态开关。
  - 修复快切歌/清晰度热切/MV 同步竞态与失败自动跳曲、`<audio crossorigin="anonymous">` 修复跨源频谱/均衡静音、按能力位隐藏 501 AI 听写并修正 DPAPI 加密说明、拖拽防高频 Seek、SMTC 状态同步、掐头去尾修复、歌词滚动冷却与词源重置、删除二次确认与局部 DOM 渲染。
  - 优化 `960×640` 及 150% DPI 响应式布局、WCAG AA 对比度、键盘 `:focus-visible` 焦点环、GPU 模糊开销与骨架屏/裂图占位。
- **仓库卫生与 v1 归档（Batch 5）**：移除根目录旧版预编译 `BiliWave.exe`，将 v1 遗留启动脚本（`launcher.cs`、`build_exe.bat`、`run.bat`）归档至 `legacy/`，保留根目录只读 `server.py` 支撑契约回归；配置 Android Release 正式 Keystore 签名加载与 R8 混淆压缩；同步收口 `README.md`、`AGENTS.md`、`GLOSSARY.md`、`ADR-004` 与规划文档。

### Fixed
- **Android 真机播歌阻断热修（`P0-0` / Batch 0）**：在 Core 与 `biliwave-ffi` 导入期及播前双防线自动回填发现/搜索/收藏夹条目的缺失 `cid`（支持多 P 匹配）并持久化真实音质，解包 `FfiException.Core.detail` 消除全 App `detail=` 原始异常泄露，移除解析失败时的虚假 `Hi-Res` 徽章。
- **高危安全修复（Batch 0）**：移除 Windows 外链打开的 `cmd /C start` 改为 Win32 `ShellExecuteW` + Tauri Opener；恢复 `/api/img_proxy` 默认 `*.hdslb.com` HTTPS 白名单与防 SSRF/XSS/OOM 限制；强制 `local_path` 位于受管目录内；收窄 `?token=` 仅限媒体/封面/首页 `GET` 路由并拒绝非法 `Origin` 写请求。
- **Android 交互与安全修复（Batch 3）**：统一 `ClippingConfiguration` 裁剪与歌词坐标系消除双重偏移；修复全屏播放页返回拦截/Insets/进度条抖动/Snackbar 遮挡、发现页重复 Key 崩溃、旋屏重复分享导入，补齐 Android Keystore 密钥失效自愈与 `data_extraction_rules.xml` 凭据排除。

---

## [2.0.1] - 2026-12-22

### Fixed
- 修复 Android 端 B 站扫码登录二维码渲染与扫码链路（采用 ZXing 矢量二维码生成，确保真机清晰识别）。
- 同步双端构建产物版本至 `2.0.1`（Windows NSIS 安装包 2.57 MB / 便携版 ZIP 3.19 MB；Android `arm64-v8a` Release APK 17.97 MB）。

---

## [2.0.0] - 2026-12-22

### Added
- 完成**路线 B 跨平台架构重构**（详见 [v2.0.0 交付验收记录](doc/changes/2026-12-22-route-b-v2-delivery.md)）：
  - `crates/biliwave-core`：Windows 与 Android 共享的纯 Rust 业务核心（WBI 签名、B 站解析、多源歌词、v1 兼容曲库、`rustls-tls` 零 OpenSSL）。
  - `crates/biliwave-server`：进程内 `tokio` + `axum` 本地 HTTP 服务，完整兼容 v1 38 条路由契约，引入随机端口、`SessionToken` 鉴权与 Range-206 代理缓存。
  - `desktop/`：免装 Python 的 Windows Tauri v2 独立桌面应用，支持安装/便携双模式、Windows DPAPI 凭据加密、系统托盘与单实例（NSIS 2.57 MB / 便携版 3.19 MB / 冷启动 305 ms）。
  - `crates/biliwave-ffi` 与 `android/`：通过 UniFFI 复用同一 Rust 核心的 Kotlin + Jetpack Compose + AndroidX Media3 原生 Android 客户端（Release APK 17.74 MB，通过 Android 15 模拟器息屏保活与锁屏播控验收）。
  - 沉淀 `AGENTS.md`、`GLOSSARY.md`、`doc/adr/ADR-001~004.md` 与 `tests/contract/` 38 路由契约基线测试。

---

## [1.0.0] - 2026-12-18

### Added
- 早期初始开源版本（致谢 `sunyiming122-ai` / B 站：`极其极其极其Cat`，MIT License）：
  - Python `aiohttp` 本地服务（`server.py`，38 条路由、`library.json` v1 曲库结构、WBI 签名与音视频流代理）。
  - Apple Music 液态玻璃风格零构建 Web 前端（`web/`，支持内置无水印 MV 舞台、双语滚动歌词、扫码登录、收藏夹导入与合集拆章）。
  - Windows 轻量启动器（`launcher.cs` / `run.bat`）。
