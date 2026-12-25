# BiliWave v3.2.1 跨平台全栈深度审计与系统性优化总计划

> **状态**：已完成并随 `v3.3.0`（Android `versionCode = 16`）发布归档（决策点 `D-01`–`D-08` 全部采纳推荐方案 A，Batch O1–O6 107 项问题与双端未登录/已登录态实机联测热修全量落地并通过自动化与视觉门禁）
> **日期**：2026-12-25
> **基线版本**：`v3.2.1`（`HEAD 87ebf4009898ae9fa0e16781609e312a09a422b7`，Android `versionCode = 15`，纯 Rust + Kotlin + Web 零 Python 架构）
> **决策定案**：`D-01`–`D-08` 全部采纳推荐方案 A（详见第二节定案说明与第十一节实施验收记录）
> **审计性质**：全仓深度静态代码审查 + 双端真实运行环境多级界面交互与视觉审计 + 独立核验交叉仲裁 + Batch O1–O6 全量实施与双端验收（全程未读写宿主用户数据）
> **关联规范**：[GLOSSARY.md](../../GLOSSARY.md)、[AGENTS.md](../../AGENTS.md)、[ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md)、[ADR-004](../adr/ADR-004-data-dirs-and-packaging-policy.md)

---

## 一、审计概览与实测基线

### 1.1 审计范围与核验机制

本轮针对 BiliWave `v3.2.1` 执行覆盖**共享核心、本地服务、桌面壳、Web 前端、Android 客户端与工程 CI 基线**的全栈盘点，由 5 条独立审计线并行产出原始发现，再由独立核验环节逐条回查源码行号、高清复审高危截图、执行去重合并与矛盾仲裁：

- **代码审计覆盖**：
  - 共享核心与跨语言桥接：`crates/biliwave-core`、`crates/biliwave-ffi`（含 UniFFI 边界与三端行为对齐）。
  - 桌面端全栈：`web/`（`index.html` 1,163 行、`style.css` 4,310 行、`app.js` 9,517 行、`js/core.js`、`js/modals.js`）、`desktop/src-tauri/src/`（Windows DPAPI / macOS AEAD+Keychain / 托盘 / 快捷键 / 单实例 / 更新命令）及 `crates/biliwave-server/src/`（38 条冻结 HTTP 路由与安全边界）。
  - Android 端全量：`android/app/src/main/kotlin/com/biliwave/android/` 全部 46 个 Kotlin 源文件（约 3.4 万行）、`AndroidManifest.xml`、`res/**`、`build.gradle.kts` 与 `compose_stability.conf`。
- **实机与模拟器覆盖（合计 175 张 PNG，100% 逐张高清目检）**：
  - **桌面端 Live QA（67 张）**：独立编译 `biliwave-server` 绑定临时端口与隔离数据目录，经与 WebView2 同源内核的 Microsoft Edge `--app` 在常规 `1360×860`、紧凑 `1024×720`、窄窗 `860×680` 三档窗口尺寸下覆盖空库、发现、搜索、导入、曲库合集/多选、歌单、沉浸舞台、MV、歌词、队列、设置与关于全层级界面。
  - **Android 模拟器 Live QA（108 张）**：干净重编含 `x86_64` `libbiliwave_ffi.so` 的 Debug APK，在 `biliwave_avd`（Android 15 / API 35 / `1080×2400` / `420 dpi`）清空数据首启，全链路覆盖 4 大主 Tab、深/浅双主题、`font_scale = 1.3` 大字体、软键盘弹出、系统通知栏媒体卡片、手势左/右滑、多级底部抽屉、`logcat` 与 `dumpsys gfxinfo` 帧率压测。
  - **独立二次视觉复审**：核验环节对 **33 张高危缺陷截图**（桌面 18 张 + Android 15 张）执行独立高清复审与源码根因对照，原始报告零假阳性。

### 1.2 自动化基线健康状态（`v3.2.1` `HEAD 87ebf40`）

| 检查域 | 执行命令 / 范围 | 结果 | 量化基线 | 警告与缺口概况 |
| --- | --- | :---: | --- | --- |
| 版本与 `.so` 一致性 | `.\scripts\check_versions.ps1` | **PASS** | 16/16 清单项对齐 `3.2.1` | 含 `arm64-v8a` / `x86_64` `.so` 嵌入版本标记，0 警告 |
| 根 Rust Workspace | `cargo test --workspace` | **PASS** | **213 passed / 0 failed** | `core` 114、`ffi` 23、`server` 76；`cargo clippy --all-targets` 报 **41 条唯一警告**（3 manifest + 13 lib + 25 test） |
| 桌面 Tauri 壳 | `cargo test --manifest-path desktop/src-tauri/Cargo.toml` | **PASS** | **31 passed / 0 failed** | Windows 宿主 0 代码 clippy 警告（2 条传递 manifest 警告）；macOS 条件编译未在 Windows 宿主机运行 |
| Android JVM 单测 | `.\gradlew.bat :app:testDebugUnitTest --rerun` | **PASS** | **35 suites / 276 passed / 0 failed** | 另有 2 套 Compose UI 仪器回归测试未接入 CI |
| Android Lint | `.\gradlew.bat :app:lintDebug` | **PASS** | **0 errors / 79 warnings** | 覆盖 12 类规则（含 `Haptics.kt` 12 处 `InlinedApi`、`SwitchIntDef`、`ExportedService`） |
| Web 语法与离线单测 | `node --check` + `node --test tests/web/*.mjs` | **PASS** | **65 条断言全绿** | 零真实浏览器 E2E、零 ESLint / Stylelint；`test_library_collections.mjs` 未接入 `node:test` 用例粒度 |
| ADR-001 依赖纯净 | `cargo tree -i openssl-sys` | **PASS** | 0 个 `openssl-sys` | 严格 `rustls-tls`，`biliwave-core` 无平台 GUI 依赖 |
| **自动化单测总计** | 全仓 4 大测试套件 | **PASS** | **585 / 585（100% 全绿）** | 基线健康可构建，但静态警告累积与 Web/CI 防线存在缺口 |

### 1.3 问题分布与跨报告仲裁结论

- **去重统计**：原始 6 份输入共计 **115 条**发现（Core/FFI 22 + Android 代码 27 + 桌面代码 32 + 桌面实机 18 + Android 实机 14 + 基线健康 2），经交叉归并去重后形成 **107 条规范问题项（`BW-001`–`BW-107`）**，真阳性率 100%：
  - **P0（阻断 / 核心失效 / 数据损坏）**：**12 项**（`BW-001`–`BW-012`）
  - **P1（高危安全 / 播控 / 交互 / 跨端 / 性能 / 无障碍）**：**39 项**（`BW-013`–`BW-051`）
  - **P2（中危稳定性 / 实拍 UI / 交互 / 性能 / 工程基线）**：**42 项**（`BW-052`–`BW-093`）
  - **P3（细节打磨 / 文案 / 增量演进 / 代码卫生）**：**14 项**（`BW-094`–`BW-107`）
- **端别分布**：Cross-Platform 7 项、Core/FFI 系 17 项（纯 Core/FFI 12 + Core/FFI + Android 4 + Core/FFI + Desktop 1）、Desktop 44 项、Android 37 项、工程基线 2 项（合计 107 项）。
- **独立核验三项跨报告矛盾最终仲裁**：
  1. **WBI 空格编码严重度升级为全端 P0（`BW-001`）**：桌面与 Android 双端实机均证实 `wbi.rs:76-84` 将空格编码为 `+` 直接导致 `Hi-Res` / `翻唱` / `歌单` 三大发现频道及所有含空格搜索词 100% 返回空态，由静态审查原判 P1 升格为跨三端 P0（SPI `buvid3/4` 共享子项保持 P1，单列 `BW-015`）。
  2. **桌面端脱敏备份与 LUFS 响度均衡口径**：经核验源码，桌面端**确实缺失**脱敏 `library.json` 导出/恢复入口（`BW-019`），且桌面端**确实已具备**基于 `DynamicsCompressorNode` 的 3 档 LUFS 响度均衡（`web/app.js:1206-1298`）。
  3. **桌面端播放队列冷启动快照口径**：经检索 `web/app.js` 全部 `localStorage` 读写，桌面端**确实未持久化**播放队列冷启快照（`BW-035`），与 `GLOSSARY.md` 定义存在缺口。

> [!NOTE]
> **测试边界声明**：为严格遵守凭据安全红线，本轮双端实机与模拟器测试均**未注入真实 B 站账号登录态**（`SESSDATA` / `bili_jct` / 扫码登录）。因此，登录态下的「B 站收藏夹列表正文」及「我追的合集/收藏夹批量勾选列表正文」以源码静态审计 + 未登录态实拍（含登录引导卡、二维码实时生成与 Cookie 表单页）+ 既有 JVM/UI 自动化单测交叉覆盖；合入整改后须在验收阶段补充已登录账号的真机端到端手测。

```mermaid
flowchart TB
    subgraph Inputs["v3.2.1 全栈审计输入（115 原始 -> 107 去重规范项）"]
        I1["Core & FFI 源码审计\n核心协议/曲库/歌词/缓存/更新"]
        I2["Desktop 全栈审计 + 67 张实拍\nWeb UI / Tauri Win&macOS / Server"]
        I3["Android 全量审计 + 108 张实拍\nCompose / Media3 / 120Hz / gfxinfo"]
        I4["工程基线检查\n585 单测 / 41 Clippy / 79 Lint / CI"]
    end

    subgraph Roadmap["6 批串行/解耦实施路线（每批独立验收门禁）"]
        O1["Batch O1 · 14 项（需重编双 ABI .so）\n跨端 P0 止血 + 共享核心与 FFI 加固"]
        O2["Batch O2 · 19 项（纯 Kotlin）\nAndroid 6 项 P0 + 播控状态机/缓存/安全"]
        O3["Batch O3 · 21 项（零新增 HTTP 路由）\n桌面 2 项 P0 + 安全纵深/缓存/Tauri 壳"]
        O4["Batch O4 · 34 项（双端实拍清零）\n桌面+Android 实拍 UI/弹层/手势/大字体/主题"]
        O5["Batch O5 · 14 项（需重编双 ABI .so）\n双端能力对齐 + 120Hz 性能 + TalkBack 无障碍"]
        O6["Batch O6 · 5 项（工程防线升级）\nClippy/Lint 治理 + Web E2E + CI 门禁"]
    end

    I1 --> O1 --> O5
    I3 --> O2 --> O4 --> O5
    I2 --> O3 --> O4
    I4 --> O6
    O5 --> O6
```

---

## 二、关键架构与产品决策点（`D-01`–`D-08`）

> [!IMPORTANT]
> **决策定案（2026-12-25）**：`D-01`–`D-08` **全部采纳推荐方案 A**，并已随 Batch O1–O6 全量落地（验收数据见第十一节）。

以下 8 项涉及架构边界、安全取舍或跨端体验统一，保留原对比方案以供回溯：

| 决策 ID | 议题与关联项 | 推荐方案 A | 备选方案 B | 影响面与 ADR 约束 |
| :---: | --- | --- | --- | --- |
| **D-01** | **WBI 空格编码与发现推荐容错**<br>（`BW-001`, `BW-014`, `BW-015`） | 将 `wbi.rs` 空格编码由 `+` 改为 RFC 3986 `%20` 并同步更新单测向量；抽离共享 `Arc<BuvidCache>`；在 `client.rs` 显式识别 `v_voucher`、`-101`（`Unauthorized`）、`-352/-412/-799` 返回可操作错误，取消空列表静默吞错。 | 保留 `python_quote_plus`，仅将内置发现关键词改写为无空格词。 | **强烈建议 A**：方案 B 无法修复用户输入含空格搜索词（如 `周杰伦 晴天`、`One Last Kiss`）的 P0 失效。需同步重编双 ABI `.so`。 |
| **D-02** | **桌面端脱敏 `library.json` 备份导出/恢复实现路径**<br>（`BW-019`） | 将脱敏导出/导入与孤儿本地文件清理下沉至 `biliwave-core::library`（支持「合并 / 覆盖」双模式，过滤死 `local` 曲目并尊重空 `priorityUps`）；桌面端通过 **Tauri Commands**（`export_sanitized_library` / `import_sanitized_library`）调用系统文件对话框，前端挂接设置入口。 | 纯前端复用既有 `GET /api/library` 导出，导入时拆成多次 `POST /api/tracks/import` 与 `POST /api/playlists`。 | **强烈建议 A**：严格遵守 ADR-002（零新增 HTTP 路由），支持整库原子替换与跨端一致校验；方案 B 仅可作为纯浏览器调试态回退。 |
| **D-03** | **Android 损坏曲库解锁与 UniFFI 错误/异步契约演进**<br>（`BW-002`, `BW-016`, `BW-017`） | 在 Batch O1 一次收口高优 FFI 变更：开启 `set_strip_plaintext_credentials(true)`，暴露 `degradedFromCorrupt`/`corruptBackupPath`/`acknowledge_corrupt_reset_json`、歌词 `isCustom`、结构化 `FfiError` 与 `lock_unpoison`；长耗时网络接口分步迁移至 UniFFI 0.28 `async fn` 取消支持。 | 保持 `FfiError::Core { detail }` 字符串与全同步 `block_on`，仅新增 1 个损坏解锁导出函数。 | **推荐 A**：一次 `.so` 重编周期内消除 Kotlin 错误字符串正则误判（`InvalidArgument` 撞 `"无效"`）与锁中毒死锁，显著降低后续 FFI 返工。 |
| **D-04** | **桌面端短效作用域媒体令牌替换主 `SessionToken`**<br>（`BW-025`） | 新增 Tauri Command `issue_media_token(path)`（或在桌面桥接中注入独立 `mediaSigningKey` 经 WebCrypto 派生短效 `m1.` 令牌），将 `MediaSession.artwork` 改为 `blob:` URL，在桌面生产态关闭主 Token 查询参数回退。 | 引入同源 `HttpOnly` 会话 Cookie 鉴权媒体请求。 | **推荐 A**：零新增 HTTP 路由，复用 `security.rs` 已有 `m1.<exp>.<hmac>` 实现，避免 WebView2/WKWebView 对 `127.0.0.1` 随机端口 Cookie 与 `MediaSession` 的跨进程兼容问题。 |
| **D-05** | **杜比全景声 `30250` (E-AC-3) 选流优先级与降级策略**<br>（`BW-013`） | 默认 `AUDIO_QUALITY_PRIORITY` 改为 `[30251, 30280, 30232, 30216, 30250]`，仅当用户显式开启杜比或客户端探测支持 `audio/eac3` 时优先选 `30250`，且记录 `codecs` 支持解码失败自动降级至 `30280`。 | 全端彻底屏蔽 `30250` 音轨，仅允许 FLAC 与 AAC。 | **推荐 A**：立刻解决 Windows WebView2 / 无硬解 Android 静音问题，同时为具备杜比解码能力的 macOS/旗舰安卓保留可选通路。 |
| **D-06** | **桌面端冷启队列快照与浅色/跟随系统主题边界**<br>（`BW-035`, `BW-066`） | 队列快照走客户端 `localStorage`（`biliwave_queue_snapshot_v1`，零路由/Schema 变更）节流保存并冷启恢复就绪暂停态；桌面 UI 抽出语义化 CSS Token，补充 `[data-theme="light"]` + `跟随系统` 及 Tauri `set_window_theme` 原生标题栏同步。 | 落地队列快照，但桌面端保持纯深色单主题，仅修复未定义 CSS 变量与重复选择器。 | **推荐 A（可分步）**：若 Batch O4 工期紧张，可先合入 CSS Token 收敛与实拍缺陷修复，将完整浅色套色拆分到 O4b/O5 交付。 |
| **D-07** | **Android 播放页单状态机手势重构与队列抽屉高度策略**<br>（`BW-039`, `BW-044`） | 彻底收口播放页手势：移除 `MiniPlayerBar` 垂直消费与 `FullNowPlayingSheet` 独立 `sheetOffsetY` / 重复 `PredictiveBackHandler`，统一接入 `PlayerOverlayHost` 单一 `anchoredDraggable`；`PlaybackQueueBottomSheet` 改为 `skipPartiallyExpanded = true` + `0.72f` 固定高度。 | 保留 `PlaybackQueueBottomSheet` 默认半展开态，仅将 `UndoBanner` 与「定位当前」提升至抽屉外层浮层。 | **推荐 A**：单状态机根治展开卡顿与收起黑幕滞留；队列直接 72% 展开既根治 `UndoBanner` 落出屏外，又提升单手浏览与拖拽空间。 |
| **D-08** | **双端差异化能力对齐范围与 ADR-004 轻量边界**<br>（`BW-053`, `BW-056`, `BW-069`, `BW-104`） | 强制对齐核心体验（`BW-019` 脱敏备份、`BW-035` 桌面队列快照、`BW-053` 合集归组下沉核心、`BW-056` Android `preferredQn` 与 `pubdate` 排序）；平台增强项（桌面打开目录/离线感知/A-B 循环/迷你窗、Android 批量预缓存/响度均衡/`ACTION_VIEW`）列为可选增量；恪守 ADR-004 不在 Android 引入 `yt-dlp` / `faster-whisper`，Android MV 暂缓。 | 追求双端 100% 功能像素级镜像（含在 Android 引入 MV、黑胶与频谱）。 | **推荐 A**：贴合桌面与移动端原生使用场景，守住 Android Release APK 轻量体积与维护成本边界。 |

---

## 三、12 项 P0 阻断级缺陷深度剖析与修复设计（`BW-001`–`BW-012`）

### BW-001 · WBI 签名空格编码为 `+` 导致三端 3 个发现频道与全部含空格搜索 100% 返回空态
- **原映射**：`CF-06(WBI)` + `DL-01` + `AL-04` ｜ **端别**：Cross-Platform（Win / macOS / Android）
- **精确源码**：`crates/biliwave-core/src/wbi.rs:76-84`、`crates/biliwave-core/src/bilibili/client.rs:1951-1999`、`android/app/src/main/kotlin/com/biliwave/android/ui/screens/DiscoverScreen.kt:2005+`
- **实拍证据**：桌面 `06_discover_hires.png`、`08_discover_vocal.png`、`09_discover_mix.png`；Android `13_discover_cat_hires_light.png`、`14_discover_cat_cover_light.png`、`15_discover_cat_playlist_light.png`、`22b_search_results_jay_light.png`
- **根因**：`wbi.rs:76-84` 沿用历史 `python_quote_plus` 将空格编码为 `+`，而 B 站 Web 端 WBI 签名规范要求 RFC 3986 `%20`。`client.rs:1951-1999` 中 `hires`（`"Hi-Res 无损 音乐"`）、`vocal`（`"神仙翻唱 完整版"`）、`mix`（`"循环歌单 网易云热歌"`）全部 11 条内置关键词均含空格，且任意多词/英文歌手搜索均含空格，导致 WBI 签名校验失败被静默返回空列表；Android 推荐空态副标题又硬编码「精选音乐 UP 推荐流」，进一步误导用户。
- **复现路径**：打开桌面端或 Android 端「音乐推荐 / 发现」切至 `Hi-Res`/`翻唱`/`歌单`，或搜索 `周杰伦 晴天` / `One Last Kiss` / `Taylor Swift`，均返回 0 首（对照无空格 `周杰伦` / `钢琴纯音乐` 正常返回 24–36 首）。
- **用户影响**：发现页 3/5 核心频道完全不可用，全端所有多词与欧美歌手搜索集体失效。
- **ADR 合规修复**：
  1. 在 `wbi.rs` 将参数编码切换为标准 RFC 3986 `%20` 百分号编码（保留 `A-Za-z0-9-_.~`），确保签名串与最终发出的 URL 查询串完全一致；同步更新 `wbi::tests` 单测向量并新增含空格参数用例。
  2. 在 `client.rs` 检测上游 `v_voucher` / 异常空包并返回明确错误态，避免静默渲染空列表；同步修复 Android `DiscoverScreen.kt` 按 `DiscoverRecommendMode` 匹配空态文案，以及桌面端非搜索空态移除「换个关键词试试」。
  3. 同步重编 Android `arm64-v8a` 与 `x86_64` `libbiliwave_ffi.so`。
- **回归测试要点**：Rust 离线 WBI 含空格编码单测 + 双端实网复测 `Hi-Res`/`翻唱`/`歌单` 与 `周杰伦 晴天` / `One Last Kiss` 返回非空结果。

### BW-002 · Android `biliwave-ffi` 未暴露损坏曲库降级状态与解锁接口，损坏后永久锁死只读
- **原映射**：`CF-01` ｜ **端别**：Core/FFI + Android
- **精确源码**：`crates/biliwave-core/src/library.rs:890-899, 960, 1089-1114`、`crates/biliwave-ffi/src/lib.rs:1524-1625`、`android/app/src/main/kotlin/com/biliwave/android/core/UniffiCoreGateway.kt:667-673`
- **根因**：`LibraryStore` 在 `library.json` 损坏时备份 `.corrupt.*` 并置 `degraded_from_corrupt = true` 拒绝所有 `save()`。桌面端已完整接入横幅提示与 `acknowledgeCorruptLibrary` 解锁，但 `biliwave-ffi` 全文件 0 处输出 `degradedFromCorrupt`/`corruptBackupPath`，也未导出 `acknowledge_corrupt_reset`，且未启用 `store.set_strip_plaintext_credentials(true)` 核心防线。
- **复现路径**：向 Android 私有目录写入损坏 JSON 启动应用，所有导入、收藏、建歌单、改设置、登录操作均报错失败且无任何 UI 告警或解锁入口。
- **用户影响**：一旦发生断电/坏块致 `library.json` 损坏，Android 客户端永久陷入无提示只读僵死，除非清除应用数据重装。
- **ADR 合规修复**：
  1. 在 `BiliWaveFfiCore::new_with_all_endpoints` 与 `import_sanitized_library_json` 强制调用 `store.set_strip_plaintext_credentials(true)`。
  2. `snapshot_json_locked` 增补可选字段 `degradedFromCorrupt` 与 `corruptBackupPath`；新增 UniFFI 方法 `acknowledge_corrupt_reset_json(&self) -> Result<String, FfiError>`，重编双 ABI `.so` 与 `biliwave_ffi.kt`。
  3. Android `LibraryScreen` 顶部增加与桌面端语义一致的损坏提示横幅与二次确认解锁重建流程。
- **回归测试要点**：FFI 损坏 JSON 启动单测（验证读出降级标志 → 写被拒 → 调用解锁后恢复写入并保留 `.corrupt.*` 备份）+ Android ViewModel 集成单测。

### BW-003 · `LibraryStore` 8 个核心写方法落盘失败无内存回滚，破坏内存/磁盘一致性
- **原映射**：`CF-02` ｜ **端别**：Core/FFI（含桌面 `handlers/auth.rs`）
- **精确源码**：`crates/biliwave-core/src/library.rs:1132-1765`（`import_tracks`、`patch_track`、`delete_track`、`split_track_into_chapters`、`create_playlist`、`update_playlist`、`delete_playlist`、`try_clean_all_track_names`）、`crates/biliwave-server/src/handlers/auth.rs:41-47`
- **根因**：上述 8 个写方法（以及服务端登录写 `settings.user`）均先修改 `self.document` 再调 `self.save()?`，失败后未恢复 `prev_document` 与 `dirty` 标志。尤为致命的是，当 `degraded_from_corrupt == true` 时被拒绝落盘的写操作依然篡改了内存 `self.document`，后续用户解锁保存时会被静默刷盘。
- **复现路径**：曲库处于损坏只读保护态（或只读目录/磁盘满）下尝试删歌、建歌单或编辑曲目，接口报错，但随后读取内存快照已呈现已修改/已删状态。
- **用户影响**：UI 出现“幽灵歌单/曲目”或已报失败的删除操作从视图消失，解锁恢复后产生意外数据覆盖。
- **ADR 合规修复**：在 `LibraryStore` 抽离统一的事务辅助方法 `mutate_and_save`：入口先检 `is_degraded_from_corrupt()` 提前拒绝，修改前克隆或暂存变更前快照与 `was_dirty`，`self.save()` 失败时严格回滚 `self.document` 与 `self.dirty`；同步为 `handlers/auth.rs:41-47` 补齐回滚。零契约与 Schema 改动。
- **回归测试要点**：为全部 8 个写方法补充“模拟只读/损坏态写入失败后 `store.document()` 与 `store.is_dirty()` 完全不变”的 Rust 单元测试。

### BW-004 · 未识别 B 站付费/大会员试看流（`is_preview`），30–60 秒截断音频永久污染离线缓存
- **原映射**：`CF-03` ｜ **端别**：Cross-Platform
- **精确源码**：`crates/biliwave-core/src/bilibili/client.rs:1138-1255`、`crates/biliwave-server/src/handlers/media.rs:898-921, 1150-1157`、`android/app/src/main/kotlin/com/biliwave/android/playback/MediaCacheManager.kt:267-269`
- **根因**：B 站大会员/充电专属视频在无权限时 `/playurl` 仍返回 `code == 0`，仅以 `data.is_preview == 1` 标记试看片段。核心完全未读取该字段，将其写入 40 分钟 `stream_url_cache`；桌面端收到 200/206 即落盘永久 `.m4a`（登录 VIP 后仅在目标为 `.hires.m4a` 时才绕过）；Android `SimpleCache` 按 `cachedBytes >= contentLength` 直接标为「已完整离线缓存」。
- **复现路径**：未登录态播放大会员专属音乐视频，系统将其 30–60s 试看流缓存；随后登录大会员再播同一曲目，仍持续播放截断版。
- **用户影响**：离线缓存被静默污染且登录大会员后无法自愈，需全清缓存才能恢复。
- **ADR 合规修复**：
  1. `AudioStreamInfo` / `VideoStreamInfo` 增加向后兼容可选字段 `is_preview: bool` 与 `timelength_ms: Option<i64>`，解析 `data.is_preview == 1` 或 `data.vhead` 标志。
  2. `is_preview == true` 时：跳过写入 40 分钟 `stream_url_cache`；桌面 `media.rs` 禁止触发 `spawn_background_cache` 并回传 `X-BiliWave-Preview: 1`；Android `BiliHttpDataSourceFactory` 跳过写入 `SimpleCache`（`CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR` / 绕过写入）并提示「试看片段（需大会员/充电权限）」。
- **回归测试要点**：离线桩模拟 `data.is_preview = 1` 验证核心标记、桌面不生成 `.m4a`、Android 不写入 `SimpleCache`。

### BW-005 · 桌面端损坏曲库解锁确认调用不存在的方法名，危险覆写确认被静默绕过
- **原映射**：`DC-01` ｜ **端别**：Desktop
- **精确源码**：`web/app.js:1917`、`web/js/modals.js:317-325`
- **根因**：`confirmResetCorruptLibraryBtn.onclick` 判断 `window.BiliWaveModals?.confirm ? ... : true`，但 `modals.js` 冻结导出的是 `confirmAction` 而非 `confirm`，导致表达式恒定回退为 `true`，绕过二次确认直接发起 `PATCH /api/settings { acknowledgeCorruptLibrary: true }`。
- **复现路径**：构造损坏 `library.json` 触发 `#corruptLibraryBanner`，单击一次「确认新建并解锁保存」，无任何弹窗确认即直接解锁并覆盖空库。
- **用户影响**：误触一次按钮即覆写曲库文件，丧失数据保护的最后一道防线。
- **ADR 合规修复**：改调 `web/app.js:119` 封装的 `confirmAction({ title, message, confirmText: "确认解锁保存", cancelText: "暂不解锁", danger: true })`（同时享受 `inert` 与焦点归还），零路由改动。
- **回归测试要点**：在 `tests/web/` 新增单测校验 `confirmResetCorruptLibraryBtn` 必走 `confirmAction` 且取消时不发起 `PATCH /api/settings`。

### BW-006 · Windows 更新启动器在 `Command::spawn()` 前关闭内嵌服务，UAC 取消致应用永久变砖
- **原映射**：`DC-02` ｜ **端别**：Desktop（Windows Tauri）
- **精确源码**：`desktop/src-tauri/src/lib.rs:512-523`、`desktop/src-tauri/src/bridge.rs:148-153`
- **根因**：`launch_windows_update` 在执行 `Command::new(&verified_path).spawn()?` 之前即调用 `tray_state.mark_quitting()` 与 `server.shutdown_sync()` 销毁 `ServerHandle`。一旦用户取消 UAC 弹窗或安全软件拦截，`spawn()` 返回 `Err` 提前退出函数，主窗口保持打开但内嵌本地服务已永久死亡且无法重启。
- **复现路径**：Windows 安装版下载更新后点击「立即安装并重启」→ UAC 弹窗点「否」→ 后续所有接口调用均网络失败，点窗口关闭按钮因 `quitting=true` 直接强退。
- **用户影响**：一次误拒 UAC 导致整实例变砖必须手动重开，且可能丢失未刷盘编辑态。
- **ADR 合规修复**：为 `biliwave-server::ServerHandle` 增加仅刷盘不关机的 `flush_library()`；在 `launch_windows_update`（改为 `async fn` 避开同步 `block_on`）中先 `flush_library()` 再 `Command::spawn()`，**仅当 `spawn()` 返回 `Ok` 后**才 `mark_quitting()`、`shutdown_sync()` 与 `app.exit(0)`。
- **回归测试要点**：Tauri 单测模拟 `spawn` 失败分支断言 `quitting` 保持 `false` 且内嵌服务保持可响应。

### BW-007 · Android 返回键退出 Activity（进程保活）后重开，复用过期冷启快照致曲库永久显示为空
- **原映射**：`AL-01` ｜ **端别**：Android（实机独有致命发现）
- **精确源码**：`android/app/src/main/kotlin/com/biliwave/android/BiliWaveApplication.kt:158-177`、`android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt:757-766, 806`
- **实拍证据**：Android `48b_p0_library_stuck_empty_after_relaunch.png`（曲库示「曲库还是空的」，同时底部 MiniPlayer 正在播曲库内 `AAC 207k` 曲目）、对照 `48c_after_cold_relaunch_library_restored_light.png`
- **根因**：`BiliWaveApplication` 将进程冷启首次读取的 `snapshot` 永久保存在 `CoreInitState.Ready(..., initialSnapshot = snapshot)`。当用户导入新曲/编辑歌单后按 Back 键销毁 `MainActivity`（后台播放服务保活进程），再次打开 App 重建 `BiliWaveViewModel` 时直接消费过期的 `state.initialSnapshot` 调用 `libraryMutations.prime(initialSnapshot)` 并跳过 `gateway.loadLibrary()`。
- **复现路径**：空库冷启 → 导入 12 首歌曲并播放 → 曲库 Tab 按返回键退回桌面 → 点击图标重开 App → 曲库永久示空，切换 Tab 无法恢复，仅 `am force-stop` 强杀重开恢复（非空启动同样会“时空倒流”丢失当次会话全部新增/编辑）。
- **用户影响**：用户极易误以为整库和歌单全部丢失，严重打击数据信任度。
- **ADR 合规修复**：将 `initialSnapshot` 改为 `BiliWaveApplication` 上的一次性原子消费槽（`AtomicReference<LibrarySnapshot?>` + `consumeColdStartSnapshot()`），仅首个 ViewModel 消费冷启快照，后续 Activity 重建必经 `gateway.loadLibrary()` 拉取 Rust `LibraryStore` 最新真相（同步联动修复 `BW-040` 中 `BiliWavePlaybackService` 读过期快照）。
- **回归测试要点**：JVM 单测模拟 `Application` 存活期间两次构造 ViewModel（中间写入新曲目），断言第二个 ViewModel 加载最新曲库；模拟器实测 Back 退出重开验证 12 曲目完整留存。

### BW-008 · Android `loadAndPlayQueue` 过早重置熔断器，CDN 故障退化为无限切歌死循环
- **原映射**：`AC-01` ｜ **端别**：Android
- **精确源码**：`android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt:424, 2679-2685`
- **根因**：`ConsecutiveFailureCircuitBreaker` 仅应在 ExoPlayer 进入 `Player.STATE_READY`（L424）后重置。但 `loadAndPlayQueue()` 在调用 `controller.prepare(); controller.play()` 后于 L2683 立即无条件调用 `failureBreaker.onTrackReady()` 并写 `isBuffering = false`，导致连续播放失败的计数永远停留在 `0 -> 1 -> 0 -> 1`。
- **复现路径**：断网或 CDN 节点全面 403/500（但 API 仍返直链或队列存在）下起播，播放器不会在连续 3 首失败后熔断停止，而是无限自动切歌循环。
- **用户影响**：弱网/风控场景下高速空转切歌耗电、刷爆风控频次，且正常起播产生缓冲转圈瞬闪抖动。
- **ADR 合规修复**：删除 `PlaybackController.kt:2683` 的 `failureBreaker.onTrackReady()`，保持 `isBuffering = autoPlay`，完全交由 `onPlaybackStateChanged(STATE_READY / STATE_BUFFERING)` 与 `onIsPlayingChanged` 驱动权威状态。
- **回归测试要点**：JVM 单测模拟 3 首连续 `STATE_BUFFERING -> onPlayerError`（中间经历 `loadAndPlayQueue`），断言第 3 首失败后精确触发熔断停播。

### BW-009 · Android「播完本首」定时开启 `pauseAtEndOfMediaItems` 后永不解除，后续每首强制暂停
- **原映射**：`AC-02` ｜ **端别**：Android
- **精确源码**：`android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt:405-475, 689-714, 1835-1842`、`android/app/src/main/kotlin/com/biliwave/android/playback/BiliWavePlaybackService.kt:178-184`
- **根因**：Media3 开启 `pauseAtEndOfMediaItems = true` 后，曲末暂停触发的是 `onPlayWhenReadyChanged(false, PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)`，而非 `onMediaItemTransition` 或 `STATE_ENDED`。`PlaybackController.playerListener` 未覆写 `onPlayWhenReadyChanged`，且 `attachPlayer()` 未在服务晚连接时补发 `SET_PAUSE_AT_END`。
- **复现路径**：在列表循环/随机/单曲循环下开启「定时关闭 → 播完本首」，首曲播完暂停后定时图标永不消失，再手动继续播放，此后**每一首歌播完均强制暂停**。
- **用户影响**：使用一次「播完本首」即破坏后续整次会话的后台连播能力。
- **ADR 合规修复**：在 `playerListener` 覆写 `onPlayWhenReadyChanged`，命中 `!playWhenReady && reason == PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM` 时调用 `stopAfterCurrentTrack()` 并下发 `SET_PAUSE_AT_END(false)`；`attachPlayer()` 结尾按当前定时状态补发同步命令。
- **回归测试要点**：JVM 单测覆盖 `onPlayWhenReadyChanged(false, END_OF_MEDIA_ITEM)` 触发定时清除与 `SET_PAUSE_AT_END(false)`，以及延迟 `attachPlayer` 补发同步。

### BW-010 · Android 备份恢复绕过 `LibraryMutationQueue.prime()`，恢复后全部编辑报错
- **原映射**：`AC-03` ｜ **端别**：Android
- **精确源码**：`android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt:732-737, 3893-3937, 4278-4299`、`android/app/src/main/kotlin/com/biliwave/android/core/LibraryMutationQueue.kt:275-280`
- **根因**：`confirmBackupImport()` 调 `gateway.importSanitizedLibraryJson` 后仅更新 `_uiState`，未同步调用 `libraryMutations.prime(snapshot)`；`setEnableHiRes`/`setAutoCache`/`setMaxCacheMB` 与 `playCountIncremented` 也存在同类旁路写。后续编辑操作都在旧 `cached` 快照中检索新曲目/新歌单 ID 并抛出未找到异常。
- **复现路径**：设置 → 数据备份与恢复 → 导入一份含新曲目/歌单的备份 → 立即收藏或加歌单，全部报错失败，直至强杀重启。
- **用户影响**：恢复备份后曲库进入半不可编辑状态。
- **ADR 合规修复**：在 `LibraryMutationQueue` 封装 `importSanitizedLibraryJson`（单 `Mutex` 内原子导入并更新 `cached` 与 `mutationVersion`），并将全部 `patchSettings` 与 `playCount` 回写统一收口至 `libraryMutations`。
- **回归测试要点**：JVM 单测覆盖「恢复备份 → 立即收藏/加入恢复歌单/改设置」全流程零异常且快照一致。

### BW-011 · Android `CollectionProgressStore` 延迟加载前 4 个写方法未调 `ensureLoaded()`，早写清空历史断点
- **原映射**：`AC-04` ｜ **端别**：Android
- **精确源码**：`android/app/src/main/kotlin/com/biliwave/android/playback/CollectionProgressStore.kt:92-295`、`android/app/src/main/kotlin/com/biliwave/android/BiliWaveApplication.kt:80-85`
- **根因**：`BiliWaveApplication` 以 `deferInitialLoad = true` 构造 `CollectionProgressStore`，`_progressMap` 初始为空；读方法调用了 `ensureLoaded()`，但 `recordProgress`/`advanceOnTrackCompleted`/`clearProgress`/`pruneRemovedCollections` 均未在锁内先调 `ensureLoadedLocked()` 即整量覆写 `SharedPreferences`。
- **复现路径**：冷启动瞬间收到后台服务进度回调、用户快速点播或切后台触发 `onStop -> flushPlaybackProgress`，空 Map + 1 条新记录直接覆盖磁盘，永久擦除其余最多 199 条历史续播断点。
- **用户影响**：长篇有声书与多 P 课程的历史听书断点静默丢失。
- **ADR 合规修复**：所有 4 个写方法在 `synchronized(lock)` 首行强制调用 `ensureLoadedLocked()`；将 `collectionProgressStore.ensureLoaded()` 纳入 `BiliWaveApplication.ensureCoreReady()` IO 阶段，同时消除 `playTrack`/`playCollection` 的主线程读盘竞态。
- **回归测试要点**：JVM 单测以 `deferInitialLoad = true` 构造已有 10 条磁盘记录的 Store，不先读直接调用 `recordProgress` 1 条，断言磁盘保留全部 11 条记录。

### BW-012 · Android `DynamicLruCacheEvictor.evictCache` 缺少无进展退出保护，存在 `SimpleCache` 锁内自旋死锁
- **原映射**：`AC-05` ｜ **端别**：Android
- **精确源码**：`android/app/src/main/kotlin/com/biliwave/android/playback/MediaCacheManager.kt:34-37, 81-98`
- **根因**：`evictCache()` 在 `while (true)` 中持续对 `leastRecentlyUsed.first()` 调 `cache.removeSpan(candidate)`，仅在抛异常时从集合剔除。若 `SimpleCache.removeSpan` 因索引失步或已锁 span 静默返回而不回调 `onSpanRemoved()`，循环在 `SimpleCache` `synchronized` 锁内无限空转；另 L34–37 `TreeSet` 比较器使用 `lhs.lastTouchTimestamp - rhs.lastTouchTimestamp` 存在减法溢出隐患。
- **复现路径**：调低缓存上限或满额边播边写时遇到未触发 `onSpanRemoved` 的 span，音频缓冲与设置页缓存统计永久冻结。
- **用户影响**：播放与设置页无响应，需强杀应用。
- **ADR 合规修复**：循环内检测 `cache.removeSpan(candidate)` 调用后 `leastRecentlyUsed.firstOrNull() === candidate`（或维护尝试上限/跳过集），无进展时剔除该异常 span 并安全退出循环；比较器改用 `Long.compareTo`。
- **回归测试要点**：JVM 单测注入“静默不回调 `onSpanRemoved` 的 Mock `Cache`”，断言 `evictCache` 在有界步数内终止且不卡死。

---

## 四、桌面端（Web UI / Tauri 壳 / 本地服务）深度优化方案

本节覆盖桌面端全部非 P0 缺陷（联动 P0 `BW-005`、`BW-006` 及跨端 `BW-001`、`BW-004`、`BW-019`），全部修复设计严格遵循 **38 条 HTTP 路由零新增** 与 **`library.json` v1 兼容** 红线。

### 4.1 核心 Bug 与状态竞态（14 项）

- **离线缓存读写与 VIP 秒播链路重塑（`BW-027`, `BW-028`, `BW-057`）**：
  - `BW-027`（`handlers/media.rs:894`、`web/app.js:2103-2117, 2159-2166`）：解耦 `use_cache` 与画质档位。关闭 `enableHiRes` 时仅跳过 `.hires.m4a` 扩展名，照常命中/写入普通 `.m4a`；`preferredQn <= 80`（1080P/720P）不再禁用全库离线缓存。
  - `BW-028`（`handlers/media.rs:901-925`）：本地缓存命中时**零阻塞立即返回本地文件（`HIT`）**保障断网秒播与无延迟拖拽；大会员 `.m4a -> .hires.m4a` 升级改为带 10 分钟每曲目冷却的后台异步探测任务。
  - `BW-057`（`handlers/library.rs:710`、`state.rs:310-316`）：将 `CacheTasks` 改为按 `effective_cache_key` 粒度的 `CancellationToken` Map；删单曲仅取消自身无其余章节引用的缓存下载，不再误杀其他在途 Hi-Res 缓存。
- **播放状态机与重试/断点/转正一致性（`BW-029`, `BW-030`, `BW-032`, `BW-038`, `BW-060`, `BW-061`）**：
  - `BW-029`（`web/app.js:4937-4951, 5184-5229, 5305-5309, 5559-5564`、`handlers/media.rs`）：引入独立 `retryPendingToken` 与 `retryTimer` 句柄锁定 280ms 重试窗口，屏蔽 `<audio>` `error` 与 `play().catch()` 双回调竞态导致的误切歌；服务端 `stream()` / `preview_stream()` 解析 `?retry=1` 触发 `resolve_audio_url_fresh(..., true)` 强刷直链。
  - `BW-030`（`web/app.js:2364-2390, 5248-5250, 5595, 5619`）：`ended` / `trimEnd` 调用 `advanceCollectionProgressForCurrent()` 后向 `playNext`/`playQueueIndex` 透传 `{ skipPrevProgressSave: true }`，防止旧曲目末尾进度覆写已推进的新分 P 断点。
  - `BW-032`（`web/app.js:5500-5507, 5521-5525`）：`pause`、`canplay` 与 `stalled` 恢复监听器同步重置 `state.isLoading = false`，解除缓冲中暂停按钮卡死转圈。
  - `BW-038`（`web/app.js:1811-1831`，实拍 `13` → `14b`）：`upgradePreviewTrackInPlace` 合并对象时保留 `quality: formalTrack.quality || t.quality`，避免试听转正后 `AAC 319k` 退化为 `原盘直通`。
  - `BW-060`（`web/app.js:2496-2524, 4880-4938`）：`locateCurrentTrack()` / `locateCurrentCollectionPart()` 在目标曲目被本地搜索、`collectionOnly` 或合集分 P 筛选隐藏时自动清除冲突筛选条件后再定位高亮。
  - `BW-061`（`web/app.js:1849-1852, 2393-2416, 4987-5018`）：收口互斥字段 `state.modeOverrideSource: null | "playlist" | "collection"`，手动切模式统一清零。
- **外部工具、本地导入与弹窗/回滚边角（`BW-031`, `BW-058`, `BW-059`, `BW-068`, `BW-099`）**：
  - `BW-031`（`handlers/extras.rs:596-643`、`handlers/media.rs:1095-1148`）：`yt-dlp` 补 `-f bestaudio[ext=m4a]/bestaudio/best` 并兼容 `requested_formats` 回退；`AppState` 为 `ytdlp` 直链增加 5 分钟 TTL + in-flight 去重缓存避免每次 Range 重复 `spawn`。
  - `BW-058`（`handlers/library.rs:914-927`）：`PATCH /api/settings` 清除 `ytDlpPath` 失败回滚时恢复 `was_dirty`，或收拢进 `patch_settings_document` 原子执行。
  - `BW-059`（`web/app.js:39-58, 8431, 9379-9445`）：`isTopModalCloseBlocked()` 仅检查 `openStack` 栈顶；`updateModal` 下载期防误关并支持 `CancellationToken` 取消下载。
  - `BW-068`（`web/index.html:117`、`web/app.js:5550-5564, 7710-7725`、`handlers/library.rs:23-25, 398-401, 475`）：前端补齐 `.webm` 接受类型、明确提示跳过的不支持文件、`loadedmetadata` 更新本地曲目时长后定向刷新 `.tr-dur` DOM、服务端增加重复本地音频检测提示。
  - `BW-099`（`web/app.js:1489-1499, 3278-3300, 3972-3988`）：队列 `.sq-item` 补 `↑`/`↓` 焦点切换与 `Delete` 移出（阻止冒泡误调音量）；合集分 P 行补 `F2` 重命名；删除死函数 `renderPartListSkeleton`。

### 4.2 安全与凭据边界（4 项）

- **`BW-024`（P1 · 外部音频后台缓存 SSRF 补洞）**：`crates/biliwave-server/src/state.rs:156-163, 560-625`、`handlers/media.rs:1150-1157` — 对 `track.source != "bilibili"` 后台缓存复用挂载 `SafeDnsResolver` 且逐跳验核 HTTPS/公网 IP 的 `send_external_media_with_safe_redirects`，并增加流式写入字节硬上限（受 `max_cache_mb` 与单文件 512 MB 双重约束，超限中止并删 `.part`）。
- **`BW-025`（P1 · 启用短效作用域媒体令牌）**：`web/js/core.js:96-105`、`web/app.js:6120-6132`、`crates/biliwave-server/src/security.rs:179-276` — 按决策 `D-04` 启用 `m1.<exp>.<hmac>` 短效路径绑定媒体令牌替换 64 位主 `SessionToken` 查询参数；`MediaSession.metadata.artwork` 改为本地 `blob:` URL；桌面生产态关闭主 Token 查询参数回退。
- **`BW-026`（P1 · macOS 凭据存储防误删与权限原子性）**：`desktop/src-tauri/src/credentials.rs:395-436, 485-496, 572-645` — 信封区分 `keychain` / `file` 来源，签名升级检测到旧 `.credential.key` 时先迁入 Keychain 再删旧文件，Keychain 临时报错/拒绝授权时返回可恢复错误绝不清空有效凭据；Unix 使用 `OpenOptionsExt::mode(0o600)` 原子创建文件消除 `0644 -> 0600` TOCTOU 窗口。
- **`BW-100`（P3 · 收窄 Tauri `opener` 权限）**：`desktop/src-tauri/capabilities/default.json:7-11`、`web/js/core.js:130-149` — 前端 `openInUserBrowser` 校验 `/^https?:\/\//i` 并拒绝控制字符；Capability 收窄 `opener:allow-open-url` 仅放行 `http(s)://**`。

### 4.3 UI 视觉与多档窗口实拍整改（16 项）

| 规范 ID | 级别 | 实拍截图编号 | 源码位置 | 整改方案 |
| :---: | :---: | --- | --- | --- |
| **BW-037** | P1 | `12`, `12b`, `22`, `03` | `web/style.css:2505-2533`; `web/app.js:4227-4236` | 重分配 `.dock-inner` 三列比例，试听 `+ 加入曲库` 移至右侧动作区或紧凑图标，质量徽章与歌手分层；`<= 960px` 对 `#qnBtnLabel` 缩写为 `自动`/`720P`/`480P` 消除截断 |
| **BW-065** | P2 | —（960px 审查） | `web/style.css:1516, 2048, 3591-3608` | `modals.js` 按 `openStack` 深度动态赋 `z-index`；`.header-tidy-menu` 改 `position: fixed` 视口边界夹紧；`.sheet-pills` 加 `flex-wrap: wrap` |
| **BW-066** | P2 | `01` | `web/style.css:4-21, 1990-2004, 4073, 4150`; `desktop/src-tauri/src/lib.rs:768-799, 865-878` | 补齐未定义变量 `--border-subtle`/`--surface-input`，合并重复选择器与媒体查询，`#favBatchBar`/`.fav-empty` 统一毛玻璃底；按 `D-06` 落地浅色/跟随系统主题与原生标题栏同步 |
| **BW-070** | P2 | `14b`, `19`, `50` | `web/app.js:4213` | `.seg-control` 与 `.seg-btn` 统一 `inline-flex; align-items: center`，移除 `trimTabBtn.style.display = "inline-flex"` 引发的 3–4px 基线错位 |
| **BW-071** | P2 | `15`, `21`, `36b` | `web/style.css:2242` | `.toast-stack` 改顶部水平居中（`top: 16px; left: 50%; transform: translateX(-50%)`），避让沉浸顶栏与歌单右上角按钮 |
| **BW-072** | P2 | `16b` | `web/style.css:1658-1666` | `.sheet-info-col` 改 `justify-content: safe center` 并约束 `.lyric-candidates` 最大高度，杜绝音质徽章向上溢出裁切 |
| **BW-073** | P2 | `15`, `16`, `16b` | `web/style.css:1645-1655` | `.vinyl-hole` 增设 `z-index: 2; pointer-events: none`，修复旋转合成层遮挡黑胶轴孔 |
| **BW-074** | P2 | `13`, `14b` | `web/app.js:5905` | 修正空歌词提示为「可点击上方『换词』或『自贴』快速补齐」 |
| **BW-075** | P2 | `01`, `34a`, `48` | `web/app.js` 空态渲染 | 按视图分化空态文案（仅「全部音乐」0 首展示新手 Hero），0 曲目视图将顶栏播放/随机/多选置为 `disabled` |
| **BW-076** | P2 | `29`, `29b` | `web/style.css` / `web/app.js` | 统一合集行与单曲行多选框圆角尺寸并严格对齐左侧列网格 |
| **BW-077** | P2 | `22` | `web/app.js` 收藏夹顶栏 | 未登录且无收藏夹数据时同步禁用 `#favSelectBtn` 与 `#favRefreshBtn` |
| **BW-097** | P3 | Desktop `45`, `46`；Android `72b` | `web/index.html:957, 980-981`; `web/app.js:5395`; `SettingsScreen.kt` | 双端关于正文统一更新至 `v3.x` 并补齐 macOS；桌面 `order_once` 尾句统一为「当前播放队列已播放完毕」 |
| **BW-098** | P3 | `04`, `27`, `28` | `web/style.css:9, 643-654, 1817-1828` | 提亮 `--text-3` 满足 WCAG AA；发现卡片 `+` 常态保留 `opacity: 0.72`；低 DPI 屏去除非焦点行歌词 `blur`；合集展开时去重相邻两个「继续播放 Pn」按钮 |
| **BW-101** | P3 | `41`, `50` | `web/app.js:1742-1749`（L1745） | 属于同 `bvid` 多 P 合集（`count >= 2`）的 `page === 1` 曲目在队列副标题同样补齐 `P1 ·` 前缀 |
| **BW-102** | P3 | `25` | `web/style.css` `.rp-parts-list` | 分集复选框统一 `accent-color: var(--accent)` 消除红蓝混色 |
| **BW-103** | P3 | `02`, `07b`, `12b`, `25b`, `34a`, `45` | `web/index.html`; `web/style.css` | 行内 `code` 加 `white-space: nowrap`、`多P` 防拆行、登录弹窗标题泛化为「登录 B 站账号」、`addUpModal` 增内联红色报错位、收紧窄窗账号副标题与关于页孤行 |

### 4.4 交互、快捷键与 IME 体验（5 项）

- **`BW-033`（P1 · 歌单视图 `Delete` 键语义纠偏）**：`web/app.js:3867-3870` — 歌单视图按 `Delete` 执行「从当前歌单移出」（遵循 `GLOSSARY.md` 歌单不拥有曲目原则），仅 `Shift+Delete` 或曲库视图触发永久删曲。
- **`BW-034`（P1 · 全端 10 处输入框补齐中文 IME 守卫）**：`web/js/modals.js:266`、`web/app.js:6983, 8012, 8178, 8478, 8596, 8799, 8865, 9040-9041` — 在 `core.js` 抽离 `isImeComposing(e)`（`e.isComposing || e.keyCode === 229`）并全面接入 10 处回车提交监听器。
- **`BW-036`（P1 · 沉浸舞台切标签关闭歌词抽屉）**：`web/app.js:4209-4215`（实拍 `19`, `20`, `21`）— `setSheetTab()` 与 `renderSheet()` 在 `state.sheetTab !== "lyrics"` 时强制隐藏 `#lyricSearchBar` 与 `#lyricPasteBar`。
- **`BW-064`（P2 · 焦点陷阱、`inert` 隔离与 `Esc` 退出多选）**：`web/index.html:200, 599-606`、`web/app.js:4096-4119, 9056-9096, 9520-9543` — 将 `#queueDrawer` 纳入焦点陷阱与焦点归还，`sheetOpen`/`queueDrawerOpen` 时同步底层 `inert`；全局 `Esc` 链补 `state.multiSelectMode` 退出；移除隐藏 `#heroCleanNamesBtn` 并在 `#libraryTidyBtn` 显示忙碌态、打开前调 `closeAllPopovers()`。
- **`BW-067`（P2 · macOS 原生打磨 6 项）**：`desktop/src-tauri/src/lib.rs:645-765`、`tray.rs:373-380`、`bridge.rs:27-35`、`web/index.html:314` — macOS 启动失败弹窗（`osascript`/`NSAlert`）与去 WebView2 误导文案；`ServerBridgeConfig` 补 `platform` 字段；补齐原生菜单 `偏好设置… (Cmd+,)` 与播放控制项、空态 `⌘+V`；菜单栏 Tooltip 区分「菜单栏 / 系统托盘」并恢复在播曲目提示。

### 4.5 功能缺口与性能（4 项 + 联动 `BW-019`）

- **`BW-035`（P1 · 播放队列冷启动轻量快照）**：按 `D-06` 在 `localStorage`（`biliwave_queue_snapshot_v1`）节流持久化 `{ queueIds, originalIds, currentTrackId, positionSec, queueSource, savedAt }`，冷启 `loadLibrary()` 后过滤还原并呈现就绪暂停态。
- **`BW-062`（P2 · 大曲库前后端性能瓶颈治理）**：`handlers/library.rs:68-70` 改单次 `read_dir` 建缓存文件名 `HashSet` + `tokio::task::spawn_blocking` 消除 $8N$ 次异步线程阻塞 `stat`；前端 `renderStage` 建 `playbackIndexMap` 消除 $O(N^2)$ `findIndex`，`syncPlaybackStateUI` 与 `updateSelectionUI` 复用当前合集 Key 与渲染缓存。
- **`BW-063`（P2 · 空闲态低功耗背景优化）**：`web/style.css:79-125, 134, 949, 1502` — `!state.isPlaying` 时附加 `.ambient-idle` 暂停 3 个全屏大光球 60fps 合成，并在设置高级项提供「动态流光背景」开关。
- **`BW-069`（P2 · 桌面高价值能力按需演进）**：零新增 HTTP 路由前提下，优先落地「打开数据/缓存目录」（Tauri Command）、「离线状态徽章与原地刷新直链重试」、「本地 `.lrc`/`.srt` 导入与导出」；A-B 区间循环、10 段 Web Audio EQ、最近播放历史与独立置顶桌面歌词/迷你窗作为后续迭代项。

---

## 五、Android 端（Compose UI / 播控状态机 / 120Hz 流畅度 / 无障碍）深度优化方案

本节覆盖 Android 端全部非 P0 缺陷（联动 6 项 P0 `BW-007`–`BW-012` 及跨端 `BW-001`、`BW-002`、`BW-004`、`BW-016`、`BW-017`、`BW-018`、`BW-019`）。

### 5.1 播控状态机与生命周期 Bug（13 项）

- **播放恢复、采样、CDN 与裁剪核心（`BW-040`, `BW-041`, `BW-042`, `BW-046`, `BW-047`, `BW-048`）**：
  - `BW-040`（`BiliWavePlaybackService.kt:194-219`、`PlaybackController.kt:2754-2777`）：蓝牙/锁屏冷唤醒不可恢复时抛 `UnsupportedOperationException` 规范失败而非强转 `null`；改为读取最新曲库而非过期启动快照；通过 `TrimCoordinateMapper.absolutePositionToPlayerMs` 消除与 `ClippingConfiguration` 叠加的双重 `trimStart` 偏移。
  - `BW-041`（`BiliWaveViewModel.kt:658-735`）：暂停强刷直接读实时 `progressState.value.currentPositionMs`；`PlaybackController` 维护零分配内存字段 `lastTrackPositionSnapshot` 并在自然播完（`REASON_AUTO`）显式发射 `trackCompleted` 推进合集下一集，彻底解除 5 秒采样滞后污染。
  - `BW-042`（`BiliHttpDataSourceFactory.kt:682-686, 810-816, 855, 924-953`）：`openWithBackupFallback` 将 HTTP `500..599`、`429` 及连接/超时 `IOException` 纳入备用 CDN 切换；`OkHttpStreamDataSource` 持 `@Volatile activeCall` 在 `close()` 立即 `call.cancel()` 释放快速切歌阻塞。
  - `BW-046`（`PlaybackController.kt:2879-2911`）：队列持久化由硬截断前 200 首改为围绕 `currentIndex` 居中截取窗口（或放宽轻量 ID 上限至 1000 条），杜绝大曲库冷启动错位恢复。
  - `BW-047`（`PlaybackController.kt:1066-1071, 2712-2723`）：转正试听曲目编辑裁剪区间触发 `replaceMediaItem` 时，以正规 `buildMediaItem(track)` 替换旧 `preview_` `MediaItem`，防止 `mediaIdMatchesTrack()` 永久为假导致进度条冻住。
  - `BW-048`（`BiliWaveViewModel.kt:2191-2216`、`PlaybackController.kt:1365-1390, 1560-1567`）：新增 `restoreQueueSnapshot(...)` 原样保留随机 `items`/`originalItems`/`currentIndex` 恢复撤销；`retryCurrentTrack()` 与用户 `playQueueIndex()` 入口调用 `failureBreaker.reset()`。
- **凭据、并发写库与状态边角（`BW-045`, `BW-049`, `BW-078`, `BW-079`, `BW-081`, `BW-084`, `BW-085`）**：
  - `BW-045`（`BiliWaveViewModel.kt:2429-2455`、`PlaylistsScreen.kt:1945-2010`）：歌单重排按单歌单串行化或 300ms 去抖提交并附版本号丢弃旧回包；`PlaylistDetailView` 补边缘自动滚动与 `4.dp.toPx()` 间距补偿。
  - `BW-049`（`AndroidKeystoreCredentialStore.kt:164-296`、`CredentialStore.kt:21-33`）：异常检测补 `java.security.ProviderException`；覆写 `replaceBilibiliCredentials` 在单锁内全量加密并单次 `prefs.edit()` 批量提交，杜绝中途 `storage.clear()` 抹掉刚写入的 `SESSDATA`。
  - `BW-078`（`LibraryMutationQueue.kt:40-41, 114-166`、`BiliWaveViewModel.kt:2292-2325`）：移除死流 `_optimisticFavorites`，`toggleFavorite` 同步乐观更新 `playbackController.onTrackUpdated` 并按单曲序号防旧回包回弹。
  - `BW-079`（`PlayerComponents.kt:2498-2650`）：合并歌词切入双 `LaunchedEffect`（`initialFirstVisibleItemIndex` + `collectIsDraggedAsState()` 精准辨别手滑）；将 `BlurEffect` 按离散档位在 `remember(density)` 中预建缓存。
  - `BW-081`（`PlayerComponents.kt:2905-2982`）：`BiliWaveSeekBar` 将 `trackId` 纳入 `pointerInput` key，仅在正常抬手且未切歌时提交 `latestOnSeekTo`，取消手势不误 Seek 新歌。
  - `BW-084`（`BiliWaveApp.kt:182, 265-287, 838`、`LibraryScreen.kt:1220, 2143`）：收口为单一 `uiEvents` Toast 流（移除 `BiliWaveUiState.toastNotice` 同步减重组）；合集详情触发「补齐分 P」/「合集管理」时先收起底层抽屉避免双层 `ModalBottomSheet` 叠加。
  - `BW-085`（8 项边角）：`BiliHttpDataSourceFactory.statsScope` 暴露 `release()` 于 `Service.onDestroy()` 取消；`UpdateManager.downloadApk` 绑定协程取消主动 `connection.disconnect()`；`isAutoCheckEnabled`/`ThemePreferences` 移出主线程初始化；`existingBvidCidSet` 复用 `DiscoverLibraryLookup` 覆盖 `cid == 0L`；`saveCurrentQueueAsPlaylist` 走 `libraryMutations`；`createPlaylist` 校验空白；无效分享文本弹提示；`addDiscoverItemToPlaylist` 加 `beginImportKey` 防双击重导。

### 5.2 手势、弹窗与交互体验（5 项）

- **`BW-039`（P1 · 播放页单状态机手势重构）**：`PlayerComponents.kt:437-630, 680-740, 822-831, 1078-1315` — 按 `D-07` 移除 `MiniPlayerBar` 的 `expandOnSwipeUp = true`（`playerSwipe` 仅处理水平轴），删除 `FullNowPlayingSheet` 独立 `sheetOffsetY` 与重复 `PredictiveBackHandler`，全部垂直拖拽与预测性返回统一由 `PlayerOverlayHost` 单一 `anchoredDraggable` 驱动。
- **`BW-043`（P1 · 模态抽屉内联报错与顶层反馈可见）**：`BiliWaveApp.kt:837-854`、`SettingsScreen.kt:1769`、`LibraryScreen.kt:3100-3460`（实拍 `27`, `27b`）— 为 `ImportMusicBottomSheet`、Cookie 登录、文本备份导入与优先 UP 管理抽屉新增内联 `errorMessage` 展示位（替换 `SettingsScreen.kt:1769` 空桩 `ModalFeedback`），并为 `BiliWaveModalSheet` 注入顶层浮层反馈槽确保队列另存歌单与合集内滑删反馈不被遮挡。
- **`BW-044`（P1 · 播放队列抽屉 Undo 与定位可见性）**：`PlayerComponents.kt:3147, 3229-3234, 3562-3569`（实拍 `45b`）— 按 `D-07` 将 `PlaybackQueueBottomSheet` 切为 `skipPartiallyExpanded = true` 与固定合理高度（`0.72f * screenHeightDp`），保证底部 `BiliWaveUndoBanner` 与「定位当前」按钮始终贴合可视底边。
- **`BW-080`（P2 · 队列自滚换位、歌单回顶与滑动行复位）**：`PlayerComponents.kt:3160-3185, 3430-3446`、`PlaylistsScreen.kt:295, 1068`、`BiliWaveApp.kt:290-318` — 队列边缘自滚同步累算 `scrollDelta` 驱动换位并用 `2.dp.toPx()`；提升 `playlistsGridState` 至 `BiliWaveApp` 恢复歌单总览底栏单击回顶；`PlaylistDetailView` 滚动时调用 `swipeCoordinator.resetAll()`。
- **`BW-089`（P2 · 合集正/倒序切换自动回顶）**：`LibraryScreen.kt:2130-2220`（实拍 `50`, `51`）— 合集详情抽屉增补 `LaunchedEffect(isReversed) { listState.scrollToItem(0) }`，消除切序后顶部首集半裁切。

### 5.3 多级界面视觉、深浅色与字体缩放实拍整改（8 项 + 联动 `BW-097`）

| 规范 ID | 级别 | 实拍截图编号 | 源码位置 | 整改方案 |
| :---: | :---: | --- | --- | --- |
| **BW-082** | P2 | `76a`, `76b` | `BiliWaveApp.kt:935`; `PlayerComponents.kt:641, 808`; `BatchSubscribedCollectionsSheet.kt:154-205`; `BiliWavePrimitives.kt:635-705` | `MiniPlayerBar` 改 `.heightIn(min = 54.dp)`、`BiliWaveCompactNavBar` 改 `.heightIn(min = 58.dp)`、`TransportAction` 改 `.widthIn(min = 64.dp)` 适配 1.3x–2.0x 字体；`BatchSubscribedCollectionsSheet` 补 `.imePadding()`；`BiliWaveSearchBar` 向输入框与清空钮透传 `enabled = searchEnabled` |
| **BW-083** | P2 | —（代码审计） | `BiliWavePrimitives.kt:1219, 1295`; `DiscoverScreen.kt:2143, 2168`; `PlayerComponents.kt:4066`; `BiliWaveApp.kt:1004-1260` | `MediaCoverBox` 增加 `isAudioPlaying` 暂停态停律动柱并内部按 `sizePx` 降采样；移除 `ArtworkThumb` 二次重组 `imageReady`；3 处 `LinearProgressIndicator` 补 `drawStopIndicator = {}`；统一 `AppUpdateBottomSheet` 按钮原语并锁定下载期误滑关闭 |
| **BW-086** | P2 | `30`, `68b` | `BiliWavePrimitives.kt:1632-1662` | `BiliWaveModalSheet` 施加 `Modifier.statusBarsPadding()`，防止全高抽屉拖拽手柄侵入系统状态栏 |
| **BW-087** | P2 | `75d` | `BiliWavePrimitives.kt:1638` | 通过 `DialogWindowProvider` 获取抽屉 Window 并以 `WindowInsetsControllerCompat` 同步 `isAppearanceLightStatusBars = !palette.isDark`，根治浅色系统+App 深色下状态栏图标变黑不可见 |
| **BW-088** | P2 | `43` | `BiliWaveApp.kt:805-809` | 全屏播放页展开态将 `BiliWaveToastBanner` 定位改至顶部安全区下方（或全屏切模式静默），避免压住进度滑轨正中 |
| **BW-091** | P2 | `13`, `14`, `15`, `16` | `DiscoverScreen.kt:1842-1848` | 空态/错误态条件补 `&& items.isNotEmpty()` 隐藏悬空失效试听条；空列表展示全屏错误卡时抑制重复全局 Toast；规范错误包装去除 `刷新推荐失败：上游请求失败：上游...` 三重前缀 |
| **BW-106** | P3 | `72b` | `SettingsScreen.kt` 法律文档抽屉 | 法律文档滚动容器补足 `navigationBarsPadding()` + `24.dp` 底留白，避免 MIT 正文直撞手势条 |
| **BW-107** | P3 | `04`, `06`, `13`, `20`, `38`, `47c`, `61` | `SettingsScreen.kt`; `PlaylistsScreen.kt`; `DiscoverScreen.kt`; `LibraryScreen.kt` | 5 项打磨：去重设置页双 `v3.2.1`、去重空歌单双 `+ 新建歌单` 并置灰 0 曲长按播放磁贴、修复发现空态居中与孤字换行、替换 Media3 通知栏小图标为单色品牌 Logo、曲库搜索展开自动请求焦点唤起键盘 |

### 5.4 120Hz 重组性能与 TalkBack 无障碍（2 项 P1）

- **`BW-050`（P1 · 120Hz 四大重组热点 + `gfxinfo` 19.13% 掉帧与 13MB JIT 治理）**：
  - **实测证据**：发现页快速滑屏 `dumpsys gfxinfo` 录得 `115` 帧中 **22 帧卡顿（19.13%）**，`P50 = 24ms`、`P90 = 57ms`、`P95 = 69ms`、`P99 = 85ms`（`Slow UI thread = 21`，`Slow issue draw commands = 16`，GPU 仅 `P50 = 3ms`，确认为纯 UI 线程重组/布局瓶颈）；同时 `logcat` 捕获超大 Composable JIT 分配：`DiscoverScreen`（50+ 参数）**13 MB**、`PlaylistsScreen` **8.2 MB**、`SettingsScreen` **5.3 MB**。
  - **四路根治**：
    1. `PlayerOverlayHost`（`PlayerComponents.kt:515-610`）将 `draggableState.offset` 读操作下沉至 `graphicsLayer {}` / `drawBehind {}` 阶段，移除向 `BiliWaveApp` 透传后被丢弃的逐帧参数，实现展开动画 0 次业务树重组。
    2. `BiliWaveSwipeActionRow.kt:164` 移除 Composition 阶段的 `coordinator.activeRowKey` 读取，改为 `LaunchedEffect` 内 `snapshotFlow` 订阅，消除单行滑动触发全屏 10–15 行广播重组。
    3. 为 `BiliWaveUiState`、`BatchSubscribedUiState`、`ResolveInputOutcome`、`FavFoldersBundle` 补齐 `compose_stability.conf` 稳定声明，将 3 大页面的 50+ 回调参数收敛为 `@Immutable` Actions 容器（显著降低 JIT 内存与 Compose 参数槽检查成本），并规划 Release Baseline Profile。
    4. `LibraryScreen.kt:1066-1135` 将 `displayEntries.forEach { item {} }` 改为单一 `items(items = displayEntries, key = ..., contentType = ...)`，将合集 `allColTrackIds` 移入卡片内部 `remember`。
- **`BW-051`（P1 · TalkBack 无障碍 5 处核心补全）**：
  1. `BiliWaveSeekBar`（`PlayerComponents.kt:2825-2960`）补 `semantics(mergeDescendants = true)`、`contentDescription`、`stateDescription`、`progressBarRangeInfo` 与 `setProgress`。
  2. `BiliWaveToastBanner` / `BiliWaveUndoBanner`（`ToastBanner.kt`）补 `liveRegion`（错误 `Assertive`，其余 `Polite`）。
  3. `DiscoverScreen.kt:2104` 精选横滑栏用 `NestedScrollConnection` 替代 `userScrollEnabled = false`（或显式补 `horizontalScrollAxisRange` + `scrollBy`）。
  4. `SettingSwitchRow`（`SettingsScreen.kt:1810-1828`）及导入抽屉开关改为外层 `Modifier.toggleable(role = Role.Switch)` + 内层 `Switch(onCheckedChange = null)` 消除双焦点。
  5. `BiliWaveSwipeActionRow` 注册 `customActions` 暴露滑动快捷操作。

### 5.5 功能补齐与架构债（3 项 + 联动 `BW-016`/`BW-056`）

- **`BW-090`（P2 · 破除多 P 短歌名歌词错配恶性链路）**：`android/.../core/TrackTitles.kt:21-24`（实拍 `75b`, `75c`）— 删除 `part.length <= 4` 粗粒度规则（误杀几乎全部 2–4 字中文与短外文歌名，叠加 `BW-016` 导致既配错词又存不住手选词），仅对明确命中序号/画质/版本标签正则（`^\d+$`、`^P\s*\d+$`、`^第?\d+[集话期]$`、`PART_TAGS`）的分 P 才回退 `collectionTitle`。
- **`BW-104`（P3 · 移动端能力增量评估）**：按 `D-08` 优先在 O5 落实 `BW-056`（`preferredQn` 音质选档含蜂窝 64K/132K 省流、`pubdate` 搜索排序）及 `trimEnd == 0` 时 `-5s` 自动从 `track.duration - 5s` 算起、`BatchSubscribedUiState` 加载态、歌单加歌「全选搜索结果」；批量离线预缓存、单曲清缓存、基于 `LoudnessEnhancer` 的跨视频响度均衡及本地音频 `ACTION_VIEW` 作为下一阶段产品演进项。
- **`BW-105`（P3 · 架构卫生与死代码清理）**：移除常驻内存的无用 `cachedInitialSnapshot`（`BiliWaveViewModel.kt:619`）、死字段 `stateIndexScope` / `importGuardMutex` / `inFlightImportKeys` / `detectedClipboardUrl`；新增浅色模式 `res/values-v31/themes.xml` 消除冷启 Splash 闪烁；收拢 `ToastBanner.kt:259, 387` 硬编码色值入 `BiliWaveExtendedColors`；对齐流解析重试次数为 2 次并补 `adjustLyricOffset` 落盘失败提示。

---

## 六、共享核心（`biliwave-core`）、UniFFI 桥接与双端能力对齐矩阵

### 6.1 共享核心与 UniFFI 非 P0 缺陷整改方案（19 项，联动 P0 `BW-001`–`BW-004`）

#### B 站协议、解析与选流（`BW-013`, `BW-014`, `BW-015`, `BW-052`, `BW-055`）
- **`BW-013`（P1 · 杜比 `30250` 降级与 `durl` 兜底）**：`crates/biliwave-core/src/bilibili.rs:24, 1077-1125`、`bilibili/client.rs:1158-1231` — 按 `D-05` 将默认 `AUDIO_QUALITY_PRIORITY` 调为 `[30251, 30280, 30232, 30216, 30250]`，透出 `codecs` 供客户端按解码能力选流并支持降级 `30280`；`durl` 非 DASH 回退检查 `data.format`，对 FLV 或多段切片返回准确 MIME 或明确不支持提示。
- **`BW-014`（P1 · 错误码统一分级与过期 Cookie 清理）**：`bilibili/client.rs:913-921, 1084-1097, 1638-1666, 2310-2518, 3428-3447` — 全量接口收口增强版 `check_bili_api_code`：`-101` → `CoreError::Unauthorized`、`-404`/`62002`/`62004` → `CoreError::NotFound`、`-10403` → 明确地区/大会员/版权说明、`-352`/`-412`/`-799` → 风控退避指引；`auth_status` 检测到登录失效时同步清理/标记失效 `sessdata` 避免继续发送。
- **`BW-015`（P1 · SPI `buvid3`/`buvid4` 全链路共享与 `url_file_stem` 修复）**：`wbi.rs:47-54`、`bilibili/client.rs:629-684`、`lyrics.rs:841, 861`、`handlers/media.rs:758, 1003, 1254`、`ffi/lib.rs:724, 782` — 抽离 `Arc<BuvidCache>` 并由 `BiliClient::request_headers` 统一向 `LyricsService`、桌面 CDN 代理与 Android Media3 拉流头复用真实设备指纹；`url_file_stem` 先剥离 `?` 与 `#`。
- **`BW-052`（P2 · 短链多跳白名单展开与正则增强）**：`bilibili/client.rs:841-871`、`bilibili.rs:451-475, 664, 712-783, 941-989` — `expand_short_link` 支持最多 3 跳重定向（每跳强制白名单 `b23.tv`/`b22.top`/`bilibili.com` 防 SSRF）并先提取原 URL 已含 BV 与 `?p=`；统一大小写不敏感加词边界的 `re_aid`、`re_any_url` 剥尾中文标点、`parse_description_chapters` 兼容括号/全角冒号/后置时间并校验 `seconds < total_duration`。
- **`BW-055`（P2 · 大规模合集防重复拉取与限频退避）**：`bilibili/client.rs:2362-2390, 2613-2633, 2784-2816, 2945-2995` — `fetch_season_items_with_meta` 增加 `accept_all: bool`，全量拉取一次返回 `medias.len() > 20` 时直接完结消除 N 倍重复请求；为 `resolve_series_items` 补 `COLLECTION_PAGE_DELAY` 退避；在返回模型层暴露分页截断或部分失败状态。

#### 曲库、拆章、合集、歌词、缓存与更新核心（`BW-019`–`BW-023`, `BW-053`, `BW-054`, `BW-094`–`BW-096`）
- **`BW-019`（P1 · 跨端脱敏备份核心下沉与三端互通）**：`SettingsScreen.kt:211`、`server.rs:34-75`、`desktop/src-tauri/src/lib.rs:921-932`、`crates/biliwave-ffi/src/lib.rs:1437-1465` — 按 `D-02` 将脱敏导出/导入下沉 `biliwave-core::library`：过滤缺失本地文件的 `source == "local"` 死条目、尊重用户显式清空的 `priorityUps: []`（遵循 CD-12）、替换后按引用差集清理孤儿本地音频与缓存、强制 `set_strip_plaintext_credentials(true)`；桌面端通过 Tauri Commands 补齐导入/导出 UI（零新增 HTTP 路由）。
- **`BW-020`（P1 · 更新检查重定向白名单与异步写盘）**：`update.rs:69-102, 435-497, 647-686`、`UpdateManager.kt:79-158` — `check_latest_release` 强制逐跳 `endpoints.validate_url` 重定向策略，对 `SHA256SUMS.txt` 瞬态网络错显式重试/报错；下载循环迁至 `tokio::fs::File` 异步写盘并增设 256 MB 体积上限；允许预发布 `current` 升级至稳定版 `latest`。
- **`BW-021`（P1 · 多 P 拆章边界与 D-05 集序修复）**：`client.rs:3120-3166`、`library.rs:1244-1277, 1474-1542`、`web/app.js:544`、`LibraryCollectionGrouper.kt:55-57` — `fetch_chapters_for_track` 校验 `code == 0` 并按 `track.cid`/`page` 取当前分 P 精确时长与 `cid`；`split_track_into_chapters` 增重复拆分防重、末章时长改 `(total_duration - start_s).max(1)`；章节合集键升级为 `chapter:<cacheKey>`；D-05 单曲补挂 `collectionId` 时同步更新 `page`。
- **`BW-022`（P1 · LRC `[offset:]`、双语粘贴合并与 B 站字幕超时预算）**：`lyrics.rs:188-262, 812-824, 852-925, 1464-1547` — 解析 LRC `[offset:ms]`；无独立译文时合并同时间戳双语粘贴行并防止译文二分重复匹配；`send_json` 校验 HTTP 2xx；为 B 站字幕拉取补并发度 4 + 8–10s 总预算，三源总体设统一预算。
- **`BW-023`（P1 · 活跃 `.part` 保护、封面/歌词上限与消除 FFI 双写）**：`cache.rs:316-374`、`ffi/lib.rs:360-386, 557-583` — `clear_audio_cache` 跳过近 5 分钟活跃 `.part`；将封面（如 100 MB）与歌词（如 20 MB）纳入 LRU 容量治理；`ffi::patch_settings_json` 改调 `patch_settings_document` 与 `import_tracks_json` 消除双次原子落盘，理清 FFI 与 Android `MediaCacheManager` 职责边界。
- **`BW-053`（P2 · 合集归组与 `cid` 补齐核心下沉消除 5 处双端漂移）**：`web/app.js:538-670, 934-990`、`LibraryCollectionGrouper.kt:46-466`、`handlers/library.rs:265-272` — 将纯函数版合集归组/排序/标题推导下沉 `biliwave-core`（含统一黄金测试夹具，消除倒序影响标题、前后缀清洗、排序键与空兜底分叉），立即修复桌面 `handlers/library.rs:265` 对齐 FFI 按 `item.page` 补齐 `cid`。
- **`BW-054`（P2 · `patch_track` 范围校验与 `cid == 0` 去重）**：`library.rs:1166-1186, 1280-1289, 1384-1424` — 校验有限浮点、`trimStart >= 0`、`trimEnd == 0 || trimEnd > trimStart + 0.5`、`duration >= 0`、`playCount >= 0`；`cid == 0` 按 `(bvid, page, !is_chapter)` 兜底去重；校验无效 `playlist_id`。
- **`BW-094` / `BW-095` / `BW-096`（P3 · 噪声过滤、更新签名收紧与代码卫生）**：`extract_lyric_queries` 动态过滤 `settings.priority_ups` 且以 LRCLIB `plainLyrics` 兜底（`BW-094`）；`download_and_verify_update` 参数收紧为必填 `&str` 并规整 Windows `\` 路径（`BW-095`）；桌面 `POST /api/ups` 补锁内二次 `mid` 去重并清理核心过时 `server.py` 行号注释（`BW-096`）。

#### UniFFI 跨语言契约加固（`BW-016`, `BW-017`, `BW-018`, `BW-056`）
- **`BW-016`（P1 · 歌词 `isCustom` 契约对齐）**：`BiliWaveCoreGateway.kt:138-161`、`lyrics.rs:321-355, 1601-1628`、`ffi/lib.rs:911-931` — `get_lyrics_json` 透出布尔字段 `isCustom`，Android `playbackLyrics` 改判 `saved.isCustom`（移除 `saved.source == "custom"` 错配与 `lyricOffset != null` 前置条件），同步修正 `LocalDemoCoreGateway` 文案，与 `BW-090` 彻底解开多 P 短歌名歌词错配死结。
- **`BW-017`（P1 · 结构化 `FfiError`、`lock_unpoison` 与协程取消）**：`ffi/lib.rs:28-40, 1580-1590`、`core/src/error.rs:68`、`UniffiCoreGateway.kt:882-896` — 按 `D-03` 将 `FfiError` 升级为结构化变体（`InvalidArgument`/`NotFound`/`Unauthorized`/`RateLimited`/`Network`/`Upstream`/`Io`/`Parse`/`CorruptLibrary`），删除 Kotlin `isAuthRejectionMessage` 脆弱子串正则；`lock_store`/`lock_creds` 对齐 `lock_unpoison`；长耗时网络 FFI 逐步迁至 UniFFI 0.28 `async fn` 响应 Kotlin 协程取消。
- **`BW-018`（P1 · Android 试听流偏好尊重与真实过期时间戳）**：`ffi/lib.rs:731-734, 789-791, 1597-1600` — `preview_settings()` 只读拷贝用户 `preferred_qn`/`enable_hi_res`/`buvid3` 叠加内存凭据；`AudioStreamInfo` 增 `expires_at_epoch_sec`（优先解析 CDN `deadline=` 回退 `fetched_at + TTL`），消除固定 `now + 2400` 漂移。
- **`BW-056`（P2 · 补齐 Android 清晰度/排序暴露与精简冗余 V1）**：`ffi/lib.rs:390-394, 425-429, 736-745`、`Models.kt:538` — `resolve_audio_stream_fresh_json` 向后兼容增补 `qualities`/`activeQn`/`hasFlac`/`bitrate`，Android 设置与播放页开放 `preferredQn` 选档（含蜂窝 64K/132K 省流）并在 `SearchSortOrder` 补齐 `pubdate`；`import_tracks_json` 补返 `playlist`、`clean_track_names` 支持子集 `ids`；分阶段清理 7 个冗余 V1 导出并重编双 ABI `.so`。

---

### 6.2 10 大领域双端能力对齐矩阵（按 `audit-verifier` 仲裁终版口径）

> **图例**：`✅ 完整` · `🟡 部分/有缺陷` · `❌ 缺失` · `🚫 按 ADR 刻意不实现`

| 领域 | 功能 / 行为 | `biliwave-core` | Desktop（Win / macOS） | Android（Kotlin + FFI） | 核验仲裁现状与差距 | 目标统一策略与批次 |
| :--- | :--- | :---: | :---: | :---: | :--- | :--- |
| **1. 曲库** | `library.json` v1 读写与原子事务 | 🟡 | 🟡 | 🟡 | 8 写方法落盘失败无内存回滚（`BW-003`）；FFI 未启凭据剥离（`BW-002`） | 核心统一事务回滚（O1） |
| | 损坏曲库备份与二次确认解锁 | ✅ | 🟡 | ❌ | 桌面解锁绕过二次确认（`BW-005`）；Android 无状态暴露与解锁入口（`BW-002`） | 双端强制对齐（O1 + O3） |
| | 曲目编辑、筛选、多选与智能洗歌名 | ✅ | ✅ | 🟡 | FFI 仅支持全量洗歌名（`BW-056`）；`patch_track` 缺范围校验（`BW-054`） | 核心补校验、FFI 补按 `ids`（O5） |
| | 拆章拆分（`view_points` + 简介时间戳） | 🟡 | 🟡 | 🟡 | 多 P 拆章取总时长与 P1 `cid`、无防重、`chapter:<bvid>` 混排（`BW-021`） | 核心统一修复（O1） |
| **2. 合集** | 合集归组、排序、标题推导与 `cid` 补齐 | ❌（未下沉） | 🟡（JS） | 🟡（Kotlin） | 双端独立实现存在 5 处分叉；桌面 `cid` 补齐丢 `page`（`BW-053`） | 下沉纯函数核心统一（O5） |
| | 正/倒序切换与合集断点续播 | ❌（本地态） | 🟡（`BW-030`） | 🟡（`BW-011`/`041`/`089`） | 桌面播完覆写旧集断点；Android 冷启早写清零 + 5s 采样漏推集 + 切序半裁切 | 双端同步根治（O2 + O3 + O4） |
| **3. 歌单** | 歌单 CRUD、拖拽排序、默认模式、队列另存 | ✅ | 🟡（`BW-033`） | 🟡（`BW-045`） | 全端术语统一；桌面歌单 `Delete` 误删曲库；Android 重排并发回弹缺自滚 | 语义与并发修复（O2 + O3） |
| **4. 播放队列** | 4 态播放模式与合集防随机保护 | ✅ | 🟡（`BW-061`） | 🟡（`BW-048`） | 桌面手动切模式残留合集覆盖态；Android 随机清空撤销重洗破原序 | 状态机修复（O2 + O3） |
| | **冷启动播放队列轻量快照**（仲裁） | ❌（客户端） | **❌（`BW-035`）** | 🟡（`BW-046` 截 200） | **仲裁确认桌面未持久化队列快照**；Android 硬截断前 200 首 | 桌面补 `localStorage` 快照（O5）；Android 改滑动窗口（O2） |
| **5. 播控/音视频** | DASH 解析、试看拦截、杜比降级与 CDN 备链 | 🟡 | 🟡 | 🟡 | 试看流污染双端缓存（`BW-004`）；Dolby `30250` 静音（`BW-013`）；Android 超时/5xx 不切备链（`BW-042`） | 核心+端侧协同修复（O1 + O2） |
| | 试听隔离与清晰度选档（`preferredQn`） | ✅ | 🟡（`BW-027`/`038`） | 🟡（`BW-018`/`056`） | 桌面切 1080P/关 Hi-Res 禁缓存；Android 试听忽略偏好且无 `preferredQn` UI | 修复缓存解耦与补齐选档（O1 + O3 + O5） |
| | 边播边离线缓存与 LRU 淘汰 | 🟡 | 🟡（`BW-028`/`057`） | 🟡（`BW-012`/`023`） | 桌面 VIP 播缓存阻塞公网；Android LRU 驱逐潜在自旋死锁；封面/歌词无上限 | 缓存安全与性能重构（O1 + O2 + O3） |
| | **LUFS 响度均衡 / 频谱 / 黑胶 / MV**（仲裁） | 🟡 | **✅（含 3 档 LUFS）** | ❌（仅字段兼容） | **仲裁确认桌面已有 3 档 LUFS（`web/app.js:1206-1298`）**、频谱、黑胶与 MV | 桌面修黑胶圆孔与频谱溢出（O4）；Android 按 `D-08` 评估 |
| **6. 歌词** | 多源匹配、双语显示、手动换词/粘贴与偏移 | 🟡 | 🟡 | 🟡 | 核心忽略 `[offset:]`/双语拆行/字幕无预算（`BW-022`）；Android 短歌名错配 + 自定义歌词被吞（`BW-016`/`090`） | 核心与 Android 联动根治（O1 + O2） |
| | AI 本地语音转写（`faster-whisper`） | 🚫 | 🚫 | 🚫 | 严格遵循 ADR-004 轻量主包边界 | 保持现状 |
| **7. 发现与社区** | 5 档推荐频道与全站/UP 聚合搜索 | 🟡（`BW-001`） | 🟡（`BW-001`） | 🟡（`BW-001`/`056`） | WBI 空格 `+` 致三端 3 档推荐与含空格搜索全空；Android 缺 `pubdate` 排序 | P0 修复 WBI（O1）+ 补 `pubdate`（O5） |
| | 自建 + 我追的收藏夹/合集浏览与批量导入 | ✅ | 🟡（`BW-077`） | ✅ | 均已覆盖全量拉取与批量勾选；桌面未登录按钮未全禁用；核心需防 `season/list` 重复拉取（`BW-055`） | UI 禁用修复（O4）+ 核心防重拉（O5） |
| **8. 导入与备份** | 链接解析（单曲/多 P/合集/批量）与本地音频 | 🟡 | 🟡（`BW-068`） | 🟡（`BW-085`） | 均受 `b23.tv` 1 跳/正则影响（`BW-052`）；桌面本地导入漏 `.webm` 与时长未刷 | 补强解析与本地导入（O3 + O5） |
| | 外部 `yt-dlp` 解析非 B 站外链 | 🚫 | 🟡（`BW-024`/`031`） | 🚫（ADR-004） | 桌面缺 `-f bestaudio`/TTL 缓存且后台缓存绕过 SSRF | 桌面加固与修可用性（O3） |
| | **脱敏 `library.json` 备份导出/恢复**（仲裁） | ❌ | **❌（`BW-019`）** | 🟡（`BW-010`/`019`） | **仲裁确认桌面端无备份入口**；Android 恢复后快照撕裂且留死本地曲目/孤儿文件 | 下沉核心 + 桌面 Tauri Command 补齐（O2 + O5） |
| **9. 认证与安全** | 扫码/Cookie 登录、凭据加密与本地防线 | 🟡 | 🟡（`BW-025`/`026`） | 🟡（`BW-049`） | `-101` 未转 `Unauthorized`（`BW-014`）；桌面主 Token 暴露媒体 URL；macOS 凭据风险；Android Keystore 漏 `ProviderException` | 三端纵深安全加固（O1 + O2 + O3） |
| **10. 设置与集成** | 应用内检查更新（Fail-Closed SHA-256） | 🟡（`BW-020`） | 🟡（`BW-006`/`059`） | 🟡（`BW-083`/`085`） | 核心检查缺重定向白名单；Windows 更新前关服变砖；Android 下载取消慢 | 核心与双端加固（O1 + O2 + O3） |
| | 主题外观、无障碍与系统原生集成 | N/A | 🟡（`BW-066`/`067`） | 🟡（`BW-050`/`051`/`087`） | 桌面仅深色主题且 macOS 缺 6 处打磨；Android 缺 TalkBack 5 项与深色抽屉状态栏适配 | 双端体验与无障碍齐升（O3 + O4 + O5） |

---

## 七、工程质量、静态检查与 CI / 自动化测试补强（`BW-092`, `BW-093`）

### 7.1 `BW-092` — 静态分析警告清零与基线管控（Rust 41 项 + Android Lint 79 项）

1. **Rust Cargo Manifest 与 Clippy 警告（41 条唯一警告）**：
   - **Cargo Manifest 冗余字段（3 条）**：根 `Cargo.toml:16-17` 同时定义相同的 `homepage` 与 `repository`，在 Rust 1.100 触发 `cargo::redundant_homepage` → 移除冗余 `homepage` 键。
   - **业务库代码（13 条）**：
     - `biliwave-core`（6 条）：`bilibili/client.rs:1733`（`too_many_arguments` 收敛参数结构体）、`bilibili.rs:1077`（`needless_lifetimes`）、`cache.rs:349`（`unnecessary_sort_by`）、`library.rs:1257`（`unnecessary_unwrap`）、`util.rs:98-102, 119-123`（2 处 `if_same_then_else` 合并银行家舍入条件）。
     - `biliwave-ffi`（2 条）：`lib.rs:149`（`doc_lazy_continuation`）、`lib.rs:370`（`useless_conversion`）。
     - `biliwave-server`（5 条）：`config.rs:97-100`（`io_other_error`）、`token.rs:38`（`chunks_exact_to_as_chunks`）、`handlers/library.rs:289-298`（2 处 `if_same_then_else` 合并为 `|| item.collection_id.is_none()` 明确覆写意图）、`handlers/library.rs:464-465`（`field_reassign_with_default`）。
   - **测试代码（25 条）**：`biliwave-core` 23 条（`bool_assert_comparison` ×18、`field_reassign_with_default` ×4、`len_zero` ×1）、`biliwave-ffi` 1 条（`cmp_owned`）、`biliwave-server` 1 条（`single_match`）。全部清理至 `cargo clippy --workspace --all-targets -- -D warnings` 0 警告。

2. **Android Lint 治理（0 errors / 79 warnings，分 3 级处置）**：
   - **安全与逻辑核查项（优先处置）**：
     - `PlaybackController.kt:1595`（`SwitchIntDef` ×1）：补全 `STATE_BUFFERING` / `STATE_READY` / `else` 显式分支，明确播放态切换语义。
     - `AndroidManifest.xml:52-59`（`ExportedService` ×1）：复核 `BiliWavePlaybackService.onGetSession()` 对外部控制器连接权限策略（Media3 必需 `exported="true"` 响应系统通知/蓝牙/车机，确认仅放行合法控制器命令后加定向注释或 Lint 基准说明）。
   - **代码清理与注解降噪项**：
     - `Haptics.kt:63-109`（`InlinedApi` ×12）：代码已按 `sdkInt` 参数分级兜底（便于单测），添加 `@SuppressLint("InlinedApi")` 消除假阳性噪音。
     - `ObsoleteSdkInt` ×4（`ArtworkAmbientExtractor.kt:166`、`UpdateManager.kt:162, 191`、`res/mipmap-anydpi-v26`）：`minSdk = 26` 下清理恒真/死分支。
     - `UseKtx` ×30 与 `UseTomlInstead` ×1（`build.gradle.kts:239` JNA 依赖纳入 `libs.versions.toml`）：逐步清理并将剩余预期警告（如 `ChromeOsAbiSupport`、`GradleDependency` ×16、`NewerVersionAvailable` ×9、`AndroidGradlePluginVersion` ×2、`OldTargetApi`、`UnusedAttribute`）纳入 `lint-baseline.xml` 管控，禁止新增未审计警告。

### 7.2 `BW-093` — Web 自动化测试与 CI/Release 门禁升级

1. **Web 前端（9,517 行 JS + 4,310 行 CSS）防线补强**：
   - 统一测试框架：将 `tests/web/test_library_collections.mjs`（38 条自定义断言）迁入标准 `node:test` 用例粒度，确保单测失败逐条报告。
   - 接入零构建静态检查：新增轻量 ESLint（捕获未声明符号如 `BiliWaveModals.confirm` 缺陷、未 await 异步、死函数）与 Stylelint（捕获未定义 CSS 变量 `--border-subtle`/`--surface-input` 与重复规则块），不引入前端打包器保持零构建架构。
   - 新增离线 Playwright 浏览器级 E2E 套件（挂接临时 `biliwave-server --no-auth` + 离线桩，零公网访问）：覆盖空库/多窗口宽度（1360/1024/860）、损坏曲库解锁二次确认、沉浸舞台切标签关闭歌词抽屉、试听转正保留码率、多选与歌单 `Delete` 语义、中文 IME 组词回车不误提交与冷启队列快照恢复。
2. **`.github/workflows/ci.yml` 与 `release.yml` 门禁补强**：
   - **PR 阶段前置检查**：启用 `cargo clippy --workspace --all-targets -- -D warnings`、`cargo fmt --check`；将 `uniffi-bindgen` 生成 `biliwave_ffi.kt` 的 `git diff` 新鲜度校验从 `release.yml` 前移至 `ci.yml`（改动 `crates/biliwave-ffi` 立即门禁）。
   - **跨平台测试对称**：`macos-desktop-check` 补跑 `cargo test --workspace`（不只跑 `cargo check`），覆盖 macOS 路径解析与 `0600` 原子文件权限单测；Windows 发布流水线纳入 `verify_windows.ps1` 便携/安装双模式落盘验收。
   - **Android 回归与覆盖率**：在 CI 接入 Gradle Managed Device 或模拟器任务执行仓内已有 Compose 仪器回归（`BiliWaveUiRegressionTest.kt` + `DiscoverFavoritesWiringUiTest.kt`），并补充 `cargo-llvm-cov` / JaCoCo 覆盖率采集追踪核心大文件（`PlaybackController.kt`、`BiliWaveViewModel.kt`、`web/app.js`）。

---

## 八、全量 107 项问题主索引总表（`BW-001`–`BW-107`）

> 本表完整收录经 `audit-verifier` 交叉核验并去重后的全部 **107 条规范问题项**（12 P0 / 39 P1 / 42 P2 / 14 P3），与第九章 Batch O1–O6 一一映射，零省略、零隐藏。

### 8.1 P0 阻断级（12 项：`BW-001`–`BW-012`）

| ID | 原报告映射 | 级别 | 端别 | 类别 | 核心问题摘要 | 核验源码定位 | 实拍截图 | 目标批次 |
| --- | --- | :---: | --- | :---: | --- | --- | --- | :---: |
| **BW-001** | `CF-06(WBI)`+`DL-01`+`AL-04` | **P0** | Cross-Platform | Bug | WBI 空格编为 `+` 非 `%20` 致三端 `Hi-Res`/`翻唱`/`歌单` 与含空格搜索 100% 为空；Android 空态硬编码「精选音乐 UP」 | `crates/biliwave-core/src/wbi.rs:76-84`; `bilibili/client.rs:1951-1999`; `DiscoverScreen.kt:2005+` | Desktop `06/08/09`; Android `13/14/15/22b` | **O1** |
| **BW-002** | `CF-01` | **P0** | Core/FFI + Android | Bug | `biliwave-ffi` 未暴露 `degradedFromCorrupt` 与 `acknowledge_corrupt_reset` 且未启凭据剥离，损坏 `library.json` 致 Android 永久锁死只读 | `crates/biliwave-core/src/library.rs:890-899, 960, 1089-1114`; `crates/biliwave-ffi/src/lib.rs:1524-1625`; `UniffiCoreGateway.kt:667-673` | — | **O1** |
| **BW-003** | `CF-02` | **P0** | Core/FFI | Bug | `LibraryStore` 8 个写方法及 `handlers/auth.rs:41-47` 在 `save()?` 失败后无内存回滚，破坏内存/磁盘一致性 | `crates/biliwave-core/src/library.rs:1132-1765`; `crates/biliwave-server/src/handlers/auth.rs:41-47` | — | **O1** |
| **BW-004** | `CF-03` | **P0** | Cross-Platform | Bug | 未识别 `data.is_preview`，将 30–60s 试看流写入 40 分钟流缓存与双端永久离线缓存，登录大会员无法自愈 | `bilibili/client.rs:1138-1255`; `handlers/media.rs:898-921, 1150-1157`; `MediaCacheManager.kt:267-269` | — | **O1** |
| **BW-005** | `DC-01` | **P0** | Desktop | Bug | 损坏曲库解锁调用不存在的 `BiliWaveModals.confirm`（实为 `confirmAction`），三元回退 `: true` 静默绕过危险覆写确认 | `web/app.js:1917`; `web/js/modals.js:317-325` | — | **O3** |
| **BW-006** | `DC-02` | **P0** | Desktop | Bug | Windows `launch_windows_update` 在 `Command::spawn()` 前关闭内嵌 `biliwave-server` 并置 `quitting=true`，UAC 取消致永久变砖 | `desktop/src-tauri/src/lib.rs:512-523`; `desktop/src-tauri/src/bridge.rs:148-153` | — | **O3** |
| **BW-007** | `AL-01` | **P0** | Android | Bug | 返回键退出 `MainActivity`（进程保活）重开复用永久缓存冷启 `initialSnapshot` 跳过 `loadLibrary()`，曲库永久示空 | `BiliWaveApplication.kt:158-177`; `BiliWaveViewModel.kt:757-766, 806` | Android `48b` | **O2** |
| **BW-008** | `AC-01` | **P0** | Android | Bug | `loadAndPlayQueue` 调 `prepare()/play()` 后立即调 `failureBreaker.onTrackReady()`，破坏 3 连失败熔断致 CDN 故障无限切歌死循环 | `PlaybackController.kt:424, 2679-2685` | — | **O2** |
| **BW-009** | `AC-02` | **P0** | Android | Bug | 「播完本首」开启 `pauseAtEndOfMediaItems=true` 后未覆写 `onPlayWhenReadyChanged`，定时永不解除致后续每首播完强制暂停 | `PlaybackController.kt:405-475, 689-714, 1835-1842`; `BiliWavePlaybackService.kt:178-184` | — | **O2** |
| **BW-010** | `AC-03` | **P0** | Android | Bug | `confirmBackupImport`（及设置/播放计数回写）绕过 `LibraryMutationQueue.prime()`，恢复备份后所有曲库/歌单编辑因快照撕裂报错 | `BiliWaveViewModel.kt:732-737, 3893-3937, 4278-4299`; `LibraryMutationQueue.kt:275-280` | — | **O2** |
| **BW-011** | `AC-04` | **P0** | Android | Bug | `CollectionProgressStore` 延迟加载前 4 个写方法未调 `ensureLoaded()`，早写用空 Map 覆写磁盘清空全部合集续播断点 | `CollectionProgressStore.kt:92-295`; `BiliWaveApplication.kt:80-85` | — | **O2** |
| **BW-012** | `AC-05` | **P0** | Android | Bug | `DynamicLruCacheEvictor.evictCache` 缺无进展哨兵，遇未触发 `onSpanRemoved` 的 span 在 `SimpleCache` 锁内无限自旋死锁 | `MediaCacheManager.kt:34-37, 81-98` | — | **O2** |

### 8.2 P1 高危级（39 项：`BW-013`–`BW-051`）

| ID | 原报告映射 | 级别 | 端别 | 类别 | 核心问题摘要 | 核验源码定位 | 实拍截图 | 目标批次 |
| --- | --- | :---: | --- | :---: | --- | --- | --- | :---: |
| **BW-013** | `CF-04` | P1 | Core/FFI | Bug | Dolby `30250` (E-AC-3) 排在 192k AAC `30280` 前且硬标 `audio/mp4` 致无硬解设备静音；`durl` 回退截断多段 | `crates/biliwave-core/src/bilibili.rs:24, 1077-1125`; `bilibili/client.rs:1158-1231` | — | **O1** |
| **BW-014** | `CF-05` | P1 | Core/FFI | Bug | `playurl`/view/收藏夹绕过 `check_bili_api_code` 未将 `-101` 映为 `Unauthorized`；`auth_status` 过期不清失效 `sessdata` | `bilibili/client.rs:913-921, 1084-1097, 1638-1666, 2310-2518, 3428-3447` | — | **O1** |
| **BW-015** | `CF-06(SPI)` | P1 | Core/FFI | Bug | `LyricsService` 与双端 CDN 拉流头未复用 SPI `buvid3`/`buvid4`；`wbi.rs` `url_file_stem` 未剥 `?`/`#` | `wbi.rs:47-54`; `client.rs:629-684`; `lyrics.rs:841, 861`; `media.rs:758, 1003, 1254`; `ffi/lib.rs:724, 782` | — | **O1** |
| **BW-016** | `CF-07` | P1 | Core/FFI + Android | Bug | Android `playbackLyrics` 判定 `saved.source == "custom"` 与核心中文标签不匹配，多 P 短/通用标题自定义歌词永久被吞 | `BiliWaveCoreGateway.kt:138-161`; `lyrics.rs:321-355, 1601-1628`; `ffi/lib.rs:911-931` | — | **O1** |
| **BW-017** | `CF-08` | P1 | Core/FFI + Android | Bug | `FfiError` 单一字符串引发 `isAuthRejectionMessage` 误判 `InvalidArgument`；全同步 `block_on` 不可取消；锁中毒不可恢复 | `ffi/lib.rs:28-40, 1580-1590`; `core/src/error.rs:68`; `UniffiCoreGateway.kt:882-896` | — | **O1** |
| **BW-018** | `CF-09` | P1 | Core/FFI + Android | Bug | Android `preview_settings()` 忽略用户 `preferredQn`/`enableHiRes`/`buvid3`；`expiresAtEpochSec` 恒 `now+2400` 忽略缓存驻留时长 | `crates/biliwave-ffi/src/lib.rs:731-734, 789-791, 1597-1600` | — | **O1** |
| **BW-019** | `CF-10`+`DC-15`+`DL-18(备份)` | P1 | Cross-Platform | 功能 | 桌面端缺脱敏 `library.json` 导出/恢复入口；Android 导入遗留死 `local` 曲目、违背 CD-12 空 UP 语义并留孤儿文件 | `SettingsScreen.kt:211`; `server.rs:34-75`; `desktop/src-tauri/src/lib.rs:921-932`; `ffi/lib.rs:1437-1465` | Desktop `43/44` | **O5** |
| **BW-020** | `CF-11` | P1 | Core/FFI | 安全 | `update.rs` `check_latest_release` 无逐跳重定向白名单且吞 `SHA256SUMS.txt` 瞬态错；下载同步写盘无上限；Android 重复实现下载器 | `crates/biliwave-core/src/update.rs:69-102, 435-497, 647-686`; `UpdateManager.kt:79-158` | — | **O1** |
| **BW-021** | `CF-12` | P1 | Cross-Platform | Bug | 多 P 拆章取全视频总时长与 P1 `cid`、无防重、末章时长错、`chapter:<bvid>` 跨分 P 混排；D-05 单曲升合集未更新 `page` | `client.rs:3120-3166`; `library.rs:1244-1277, 1474-1542`; `web/app.js:544`; `LibraryCollectionGrouper.kt:55-57` | — | **O1** |
| **BW-022** | `CF-13` | P1 | Core/FFI | Bug | LRC `[offset:]` 被忽略、双语同时间戳粘贴拆行吞原文、译文二分可重用；B 站字幕无超时预算且 `send_json` 不查 HTTP 状态 | `crates/biliwave-core/src/lyrics.rs:188-262, 812-824, 852-925, 1464-1547` | — | **O1** |
| **BW-023** | `CF-14` | P1 | Core/FFI | Bug | `clear_audio_cache` 误删在途 `.part`；封面/歌词缓存无上限；FFI `patch_settings`/`import_tracks` 双次落盘且与 `SimpleCache` 割裂 | `crates/biliwave-core/src/cache.rs:316-374`; `crates/biliwave-ffi/src/lib.rs:360-386, 557-583` | — | **O1** |
| **BW-024** | `DC-03` | P1 | Desktop | 安全 | `ytdlp` 外部音频后台缓存使用无 `SafeDnsResolver`、允许 10 跳自动重定向且无单文件上限的 `state.http`，绕过 `CD-03` SSRF 防线 | `crates/biliwave-server/src/state.rs:156-163, 560-625`; `handlers/media.rs:1150-1157` | — | **O3** |
| **BW-025** | `DC-04` | P1 | Desktop | 安全 | 64 位主 `SessionToken` 暴露于全部媒体 `?token=` URL 及跨进程 OS `MediaSession.artwork`，`issue_media_token` 成死代码 | `web/js/core.js:96-105`; `web/app.js:6120-6132`; `crates/biliwave-server/src/security.rs:179-276` | — | **O3** |
| **BW-026** | `DC-05` | P1 | Desktop | 安全 | macOS 凭据存储 Keychain 临时不可用或升级 Developer ID 签名时静默删库；落盘存在 `0644->0600` 权限 TOCTOU 窗口 | `desktop/src-tauri/src/credentials.rs:395-436, 485-496, 572-645` | — | **O3** |
| **BW-027** | `DC-06` | P1 | Desktop | Bug | 桌面切 `1080P/720P`（`preferredQn <= 80`）或关 Hi-Res 使 `use_cache = false`，彻底禁用全库离线音频缓存读写 | `crates/biliwave-server/src/handlers/media.rs:894`; `web/app.js:2103-2117, 2159-2166` | — | **O3** |
| **BW-028** | `DC-07` | P1 | Desktop | Bug | 桌面大会员播已缓存 `.m4a` 每次 `GET`（含 Range 拖拽）同步阻塞上游 `resolve_audio_url`，断网无法秒播 | `crates/biliwave-server/src/handlers/media.rs:901-925` | — | **O3** |
| **BW-029** | `DC-08` | P1 | Desktop | Bug | `handlePlaybackFailure` 提前重置 `handledErrorToken = -1`，双回调竞态跳过 280ms 重试误切歌；后端忽略 `?retry=1` | `web/app.js:4937-4951, 5184-5229, 5305-5309, 5559-5564`; `handlers/media.rs` | — | **O3** |
| **BW-030** | `DC-09` | P1 | Desktop | Bug | 桌面合集/多 P 自然播完推进断点后，立刻被 `playQueueIndex` 中 `recordCollectionProgress(true)` 覆写回上一 P 末尾 | `web/app.js:2364-2390, 5248-5250, 5595, 5619` | — | **O3** |
| **BW-031** | `DC-10` | P1 | Desktop | Bug | `yt-dlp` 缺 `-f bestaudio/best` 致 DASH 站点空直链，且每次 Range 请求重复 `spawn` 外部进程无 TTL 缓存 | `crates/biliwave-server/src/handlers/extras.rs:596-643`; `handlers/media.rs:1095-1148` | — | **O3** |
| **BW-032** | `DC-11` | P1 | Desktop | Bug | 桌面音频缓冲（`waiting`）期间点暂停未重置 `state.isLoading = false`，主播放按钮卡死在加载转圈 | `web/app.js:5500-5507, 5521-5525` | — | **O3** |
| **BW-033** | `DC-12` | P1 | Desktop | 交互 | 桌面歌单视图聚焦曲目按 `Delete` 直接从曲库永久删除，与 `GLOSSARY.md` 歌单语义及多选工具栏冲突 | `web/app.js:3867-3870` | — | **O3** |
| **BW-034** | `DC-13` | P1 | Desktop | 交互 | 桌面全前端 10 处文本输入框 `Enter` 提交均缺失中文 IME `e.isComposing` 守卫 | `web/js/modals.js:266`; `web/app.js:6983, 8012, 8178, 8478, 8596, 8799, 8865, 9040-9041` | — | **O3** |
| **BW-035** | `DC-14` | P1 | Desktop | 功能 | 桌面端缺失 `GLOSSARY.md` 规定的播放队列冷启动轻量快照持久化 | `GLOSSARY.md:34-37`; `web/app.js` `readUiPref/writeUiPref` | — | **O5** |
| **BW-036** | `DL-02` | P1 | Desktop | 交互 | 桌面沉浸舞台切「掐头去尾」/「播放队列」未关闭 `#lyricSearchBar`/`#lyricPasteBar`，抽屉跨标签泄露压队列仅剩 3 行 | `web/app.js:4209-4215` | Desktop `19/20/21` | **O4** |
| **BW-037** | `DL-03`+`DC-24(Dock)` | P1 | Desktop | UI | 桌面试听底栏 `+ 加入曲库` 严重挤压 `.dock-info`（1360px 歌手仅 1 字、860px 歌手消失且清晰度截断 `720P 准...`） | `web/style.css:2505-2533`; `web/app.js:4227-4236` | Desktop `03/12/12b/22` | **O4** |
| **BW-038** | `DL-04` | P1 | Desktop | Bug | 桌面沉浸舞台试听转正入库后 `upgradePreviewTrackInPlace` 覆写丢失实时码率徽章（`AAC 319k` → `原盘直通`） | `web/app.js:1811-1831`（L1823） | Desktop `13` → `14b` | **O4** |
| **BW-039** | `AC-06` | P1 | Android | 交互 | 播放页双套手势冲突：MiniPlayer `playerSwipe` 吞垂直事件无法跟手拖出，全屏独立 `sheetOffsetY` + 重复 `PredictiveBackHandler` | `PlayerComponents.kt:437-630, 680-740, 822-831, 1078-1315` | — | **O4** |
| **BW-040** | `AC-07` | P1 | Android | Bug | 蓝牙/锁屏冷唤醒 `onPlaybackResumption` 强转 `null` Future、读冻结启动快照且与 `ClippingConfiguration` 双重叠加 `trimStart` | `BiliWavePlaybackService.kt:194-219`; `PlaybackController.kt:2754-2777` | — | **O2** |
| **BW-041** | `AC-08` | P1 | Android | Bug | `progressState.sample(5_000L)` 滞后缓存污染暂停/切歌强刷，致拖进度暂停倒退与合集自然播完漏推至下一集 | `BiliWaveViewModel.kt:658-735` | — | **O2** |
| **BW-042** | `AC-09` | P1 | Android | Bug | `BiliHttpDataSourceFactory` 仅对 403/404/410 切换备用 CDN（遗漏超时/断连/5xx），且 `close()` 未 `call.cancel()` | `BiliHttpDataSourceFactory.kt:682-686, 810-816, 855, 924-953` | — | **O2** |
| **BW-043** | `AC-10`+`AL-02` | P1 | Android | 交互 | `ModalBottomSheet` 独立 Window 遮挡根 `ToastBanner`/`UndoBanner`，导入无效链接/Cookie/文本恢复/优先 UP/另存歌单反馈不可见 | `BiliWaveApp.kt:837-854`; `SettingsScreen.kt:1769`; `LibraryScreen.kt:3100-3460` | Android `27/27b` | **O4** |
| **BW-044** | `AL-03` | P1 | Android | 交互 | `PlaybackQueueBottomSheet` 默认半展开但按 `0.86f` 屏高测量，底部 `UndoBanner` 与「定位当前」落屏外致左滑移出无法撤销 | `PlayerComponents.kt:3147, 3229-3234, 3562-3569` | Android `45b` | **O4** |
| **BW-045** | `AC-11` | P1 | Android | Bug | 歌单重排并发写竞态致顺序回弹/丢改动，且重排拖拽缺边缘自动滚动与 `4.dp` 间距补偿 | `BiliWaveViewModel.kt:2429-2455`; `PlaylistsScreen.kt:1945-2010` | — | **O2** |
| **BW-046** | `AC-12` | P1 | Android | Bug | 播放队列持久化硬截断前 200 首，大曲库播放 200+ 曲目后冷启错恢复为第 200 首 | `PlaybackController.kt:2879-2911` | — | **O2** |
| **BW-047** | `AC-13` | P1 | Android | Bug | 转正试听曲编辑裁剪后删除 `mediaId` 映射却保留旧 `preview_` `MediaItem`，致进度条与播放态失联 | `PlaybackController.kt:1066-1071, 2712-2723` | — | **O2** |
| **BW-048** | `AC-14` | P1 | Android | Bug | 随机队列清空撤销重洗破坏原序；熔断跳闸后 `retryCurrentTrack`/`playQueueIndex` 未重置 `failureBreaker` | `BiliWaveViewModel.kt:2191-2216`; `PlaybackController.kt:1365-1390, 1560-1567` | — | **O2** |
| **BW-049** | `AC-15` | P1 | Android | Bug | `AndroidKeystoreCredentialStore` 遗漏 OEM `ProviderException`，分步保存触发 `storage.clear()` 误删刚写入 `SESSDATA` | `AndroidKeystoreCredentialStore.kt:164-296`; `CredentialStore.kt:21-33` | — | **O2** |
| **BW-050** | `AC-16`+`AL-14` | P1 | Android | 性能 | Android 120Hz 四大重组热点（`PlayerOverlayHost`/`SwipeActionRow`/`BiliWaveUiState`/曲库 N Interval）+ 实机 19.13% Janky & 13MB JIT | `PlayerComponents.kt:515-610`; `BiliWaveSwipeActionRow.kt:164`; `compose_stability.conf`; `LibraryScreen.kt:1066-1135` | `gfxinfo` + `logcat` | **O5** |
| **BW-051** | `AC-17` | P1 | Android | UI | 核心控件 TalkBack 无障碍缺失（`BiliWaveSeekBar` 零语义、Toast 缺 `liveRegion`、精选栏禁滑、`SettingSwitchRow` 双焦点、滑动行缺 `customActions`） | `PlayerComponents.kt:2825-2960`; `ToastBanner.kt`; `DiscoverScreen.kt:2104`; `SettingsScreen.kt:1810-1828` | — | **O5** |

### 8.3 P2 中危级（42 项：`BW-052`–`BW-093`）

| ID | 原报告映射 | 级别 | 端别 | 类别 | 核心问题摘要 | 核验源码定位 | 实拍截图 | 目标批次 |
| --- | --- | :---: | --- | :---: | --- | --- | --- | :---: |
| **BW-052** | `CF-15` | P2 | Core/FFI | Bug | `b23.tv` 短链仅展开 1 跳且丢 `?p=`；单条/批量 `av` 号、尾标点与简介时间戳正则边界缺陷 | `bilibili/client.rs:841-871`; `bilibili.rs:451-475, 664, 712-783, 941-989` | — | **O5** |
| **BW-053** | `CF-16` | P2 | Cross-Platform | 架构 | 合集归组、排序、标题推导与 `cid` 补齐未下沉核心，Web/Android/Server 存在 5 处行为漂移 | `web/app.js:538-670, 934-990`; `LibraryCollectionGrouper.kt:46-466`; `handlers/library.rs:265-272` | — | **O5** |
| **BW-054** | `CF-17` | P2 | Core/FFI | Bug | `LibraryStore::patch_track` 缺裁剪与数值范围校验；`import_tracks` 对 `cid==0` 跳过去重且静默忽略无效 `playlist_id` | `crates/biliwave-core/src/library.rs:1166-1186, 1280-1289, 1384-1424` | — | **O5** |
| **BW-055** | `CF-18` | P2 | Core/FFI | 性能 | 全量合集拉取对一次返全量 `season/list` 重复发 N 次请求；多处分页静默硬截断与缺限频退避 | `bilibili/client.rs:2362-2390, 2613-2633, 2784-2816, 2945-2995` | — | **O5** |
| **BW-056** | `CF-19`+`AC-26(部分)` | P2 | Cross-Platform | 功能 | FFI 丢弃单曲清晰度 `qualities`/MV 流/核心更新下载器且留 7 个冗余 V1；Android 缺 `preferredQn` UI 与 `pubdate` 排序 | `crates/biliwave-ffi/src/lib.rs:390-394, 425-429, 736-745`; `Models.kt:538` | — | **O5** |
| **BW-057** | `DC-16` | P2 | Desktop | Bug | 删除单曲调全局 `invalidate_cache_downloads()` 误杀其他曲目在途后台缓存 | `handlers/library.rs:710`; `state.rs:310-316` | — | **O3** |
| **BW-058** | `DC-17` | P2 | Desktop | Bug | `PATCH /api/settings` 清除 `ytDlpPath` 失败回滚未恢复 `LibraryStore` 脏标记 | `crates/biliwave-server/src/handlers/library.rs:914-927` | — | **O3** |
| **BW-059** | `DC-18` | P2 | Desktop | Bug | 多弹窗叠加 `isTopModalCloseBlocked()` 误锁顶层弹窗，且 `updateModal` 下载期无防误关与取消 | `web/app.js:39-58, 8431, 9379-9445` | — | **O3** |
| **BW-060** | `DC-19` | P2 | Desktop | Bug | 「定位当前播放」未清理当前视图本地搜索词、`collectionOnly` 与合集分 P 筛选词 | `web/app.js:2496-2524, 4880-4938` | — | **O3** |
| **BW-061** | `DC-20` | P2 | Desktop | Bug | 手动切播放模式未清零 `collectionModeOverrideActive` 致覆盖状态残留 | `web/app.js:1849-1852, 2393-2416, 4987-5018` | — | **O3** |
| **BW-062** | `DC-21` | P2 | Desktop | 性能 | 大曲库瓶颈：`get_library` 在 Tokio 线程同步扫盘 + 前端渲染 $O(N^2)$ 与高频全量重算 | `handlers/library.rs:68-70`; `web/app.js:2624-2630, 2734-2739, 3781` | — | **O5** |
| **BW-063** | `DC-22` | P2 | Desktop | 性能 | 3 个全屏大光球在多层 `backdrop-filter` 后空闲态持续 60fps 合成耗电 | `web/style.css:79-125, 134, 949, 1502` | — | **O5** |
| **BW-064** | `DC-23` | P2 | Desktop | 交互 | 队列抽屉与沉浸舞台缺焦点陷阱/`inert` 隔离；曲库多选不支持 `Esc` 退出；「整理」菜单交互不一致 | `web/index.html:200, 599-606`; `web/app.js:4096-4119, 9056-9096, 9520-9543` | — | **O4** |
| **BW-065** | `DC-24(非Dock)` | P2 | Desktop | UI | 模态框共用 `z-index: 60` 依赖 DOM 顺序；窄窗整理菜单向左越界裁切与沉浸顶栏无换行 | `web/style.css:1516, 2048, 3591-3608` | — | **O4** |
| **BW-066** | `DC-25`+`DL-18(主题)` | P2 | Desktop | UI | 桌面端纯深色硬编码缺浅色/跟随系统主题与原生标题栏同步；CSS 存在未定义变量与重复规则块、局部黑底割裂 | `web/style.css:4-21, 1990-2004, 4073, 4150`; `desktop/src-tauri/src/lib.rs:768-799, 865-878` | Desktop `01` | **O4** |
| **BW-067** | `DC-26` | P2 | Desktop | 交互 | macOS 原生打磨 6 处遗漏（启动报错无弹窗/提 WebView2、托盘文案、空态 `Ctrl+V`、原生菜单缺项、Bridge 缺 `platform`） | `desktop/src-tauri/src/lib.rs:645-765`; `tray.rs:373-380`; `bridge.rs:27-35`; `web/index.html:314` | — | **O3** |
| **BW-068** | `DC-27` | P2 | Desktop | Bug | 本地音频导入链路前后端不一致（漏 `.webm`、静默跳过格式、无重复去重、首播测得时长未刷新行 DOM） | `web/index.html:117`; `web/app.js:5550-5564, 7710-7725`; `handlers/library.rs:23-25, 398-401, 475` | — | **O3** |
| **BW-069** | `DC-28` | P2 | Desktop | 功能 | 桌面端高价值功能缺口（打开数据/缓存目录、离线感知与原地重试、`.lrc` 导入导出、A-B 循环/EQ、最近播放、迷你悬浮窗） | `web/app.js`; `desktop/src-tauri/src/lib.rs` | — | **O5** |
| **BW-070** | `DL-05` | P2 | Desktop | UI | 桌面沉浸分段控制器「掐头去尾」标签因单独设 `inline-flex` 垂直错位上移 3–4px | `web/app.js:4213` | Desktop `14b/19/50` | **O4** |
| **BW-071** | `DL-06` | P2 | Desktop | UI | 桌面右上角 Toast 持续遮挡沉浸顶栏胶囊与歌单重命名/删除按钮 | `web/style.css:2242` | Desktop `15/21/36b` | **O4** |
| **BW-072** | `DL-07` | P2 | Desktop | UI | 桌面沉浸舞台同开声波频谱与换词候选列表时，`.sheet-info-col` 居中溢出裁切顶部音质徽章 | `web/style.css:1658-1666` | Desktop `16b` | **O4** |
| **BW-073** | `DL-08` | P2 | Desktop | UI | 桌面沉浸黑胶模式旋转时封面合成层遮盖未设 `z-index` 的中心圆孔 `.vinyl-hole` | `web/style.css:1645-1655` | Desktop `15/16/16b` | **O4** |
| **BW-074** | `DL-09` | P2 | Desktop | UI | 桌面沉浸空歌词提示文案方位（「下方」实为上方）与按钮名（「换词搜原曲/粘贴」实为「换词/自贴」）双错 | `web/app.js:5905` | Desktop `13/14b` | **O4** |
| **BW-075** | `DL-10` | P2 | Desktop | UI | 桌面空歌单与空「我喜欢」误展示首次上手空曲库大面板，且 0 曲目视图顶栏播放/随机/多选未置灰 | `web/app.js` 空态渲染 | Desktop `01/34a/48` | **O4** |
| **BW-076** | `DL-11` | P2 | Desktop | UI | 桌面曲库多选模式下合集方形勾选框偏左、单曲圆形勾选框偏右，形态与列网格不统一 | `web/style.css` / `web/app.js` | Desktop `29/29b` | **O4** |
| **BW-077** | `DL-12` | P2 | Desktop | UI | 桌面「B 站收藏夹」未登录态下「多选单曲」与「刷新」按钮未同步禁用 | `web/app.js` 收藏夹顶栏状态 | Desktop `22` | **O4** |
| **BW-078** | `AC-18` | P2 | Android | Bug | `LibraryMutationQueue` 批量写非原子、死流 `_optimisticFavorites` 竞态与播放页收藏非乐观更新 | `LibraryMutationQueue.kt:40-41, 114-166`; `BiliWaveViewModel.kt:2292-2325` | — | **O2** |
| **BW-079** | `AC-19` | P2 | Android | Bug | 歌词页切入双 `LaunchedEffect` 定位竞态与每帧重复创建 `BlurEffect` GPU 开销 | `PlayerComponents.kt:2498-2650` | — | **O4** |
| **BW-080** | `AC-20` | P2 | Android | 交互 | 队列拖拽自动滚动不触发换位、歌单总览底栏单击回顶失效、歌单详情滚动未复位滑动行 | `PlayerComponents.kt:3160-3185, 3430-3446`; `PlaylistsScreen.kt:295, 1068`; `BiliWaveApp.kt:290-318` | — | **O4** |
| **BW-081** | `AC-21` | P2 | Android | Bug | `BiliWaveSeekBar` 手势取消或拖拽中切歌时 `finally` 误 Seek 新曲目 | `PlayerComponents.kt:2905-2982` | — | **O2** |
| **BW-082** | `AC-22`+`AL-07` | P2 | Android | UI | 大字体下底栏（`58.dp`）/`MiniPlayerBar`（`54.dp`）/播控文字硬裁切；批量导合集抽屉缺 `imePadding`；`BiliWaveSearchBar` 未禁编辑 | `BiliWaveApp.kt:935`; `PlayerComponents.kt:641, 808`; `BatchSubscribedCollectionsSheet.kt:154-205`; `BiliWavePrimitives.kt:635-705` | Android `76a/76b` | **O4** |
| **BW-083** | `AC-23` | P2 | Android | UI | 发现页暂停态音律柱空转、`MediaCoverBox` 漏降采样、`ArtworkThumb` 二次重组、`LinearProgressIndicator` 尾点与更新抽屉不统一 | `BiliWavePrimitives.kt:1219, 1295`; `DiscoverScreen.kt:2143, 2168`; `PlayerComponents.kt:4066`; `BiliWaveApp.kt:1004-1260` | — | **O4** |
| **BW-084** | `AC-24` | P2 | Android | Bug | `BiliWaveApp` 双轨 Toast 互盖与合集详情内双层 `ModalBottomSheet` 叠加 | `BiliWaveApp.kt:182, 265-287, 838`; `LibraryScreen.kt:1220, 2143` | — | **O2** |
| **BW-085** | `AC-25` | P2 | Android | Bug | 生命周期/取消/校验 8 项边角（`statsScope` 泄漏、更新取消慢、主线程读 Prefs、`cid==0` 漏去重、旁路写库、空歌单名、分享吞错、双击重导） | `BiliHttpDataSourceFactory.kt:343`; `UpdateManager.kt:103-130`; `BiliWaveViewModel.kt:622, 1116, 1658, 2228, 2696`; `LibraryScreen.kt:3160` | — | **O2** |
| **BW-086** | `AL-05` | P2 | Android | UI | 全高 `BiliWaveModalSheet` 缺少 `statusBarsPadding()`，拖拽手柄侵入系统状态栏 | `BiliWavePrimitives.kt:1632-1662` | Android `30/68b` | **O4** |
| **BW-087** | `AL-06` | P2 | Android | UI | 浅色系统 + App 深色主题下 `ModalBottomSheet` 状态栏图标变黑不可见 | `BiliWavePrimitives.kt:1638` | Android `75d` | **O4** |
| **BW-088** | `AL-08` | P2 | Android | UI | Android 全屏播放页切换播放模式时全局 Toast 压在进度滑轨正中 | `BiliWaveApp.kt:805-809` | Android `43` | **O4** |
| **BW-089** | `AL-09` | P2 | Android | 交互 | Android 合集详情页切换正/倒序未复位滚动位置致首条分 P 半裁切 | `LibraryScreen.kt:2130-2220` | Android `50/51` | **O4** |
| **BW-090** | `AL-10` | P2 | Android | 功能 | `TrackTitles.kt:21` `part.length <= 4` 误判 2–4 字短歌名为通用分 P 标题，致歌词错配与搜词填成合集名（联动 `BW-016`） | `android/app/src/main/kotlin/com/biliwave/android/core/TrackTitles.kt:21-24` | Android `75b/75c` | **O2** |
| **BW-091** | `AL-11` | P2 | Android | UI | 发现页空态/412 错误态悬空失效「试听/换一批」条，且全屏错误与 Toast 双重叠加叠词前缀 | `DiscoverScreen.kt:1842-1848` | Android `13/14/15/16` | **O4** |
| **BW-092** | `BH-01` | P2 | 工程基线 | 架构 | 静态分析警告累积（Rust 41 条 clippy/manifest 警告 + Android Lint 79 条警告，含 `SwitchIntDef`/`ExportedService`/`InlinedApi`）缺基线管控 | `Cargo.toml:16-17`; `handlers/library.rs:289-298`; `PlaybackController.kt:1595`; `AndroidManifest.xml:52`; `Haptics.kt:63-109` | — | **O6** |
| **BW-093** | `BH-02` | P2 | 工程基线 | 架构 | 测试与 CI 覆盖缺口（Web 9,517 JS + 4,310 CSS 零浏览器 E2E/Lint；`ci.yml` 缺 `uniffi-bindgen` diff、macOS workspace 单测、Android UI 回归与覆盖率） | `.github/workflows/ci.yml`; `tests/web/test_library_collections.mjs` | — | **O6** |

### 8.4 P3 低危与演进级（14 项：`BW-094`–`BW-107`）

| ID | 原报告映射 | 级别 | 端别 | 类别 | 核心问题摘要 | 核验源码定位 | 实拍截图 | 目标批次 |
| --- | --- | :---: | --- | :---: | --- | --- | --- | :---: |
| **BW-094** | `CF-20` | P3 | Core/FFI | 功能 | `extract_lyric_queries`/`noise_title_re` 硬编码特定 UP 名，LRCLIB 忽略 `plainLyrics` 兜底 | `crates/biliwave-core/src/lyrics.rs:394-410, 1414-1425`; `bilibili.rs:869-875` | — | **O5** |
| **BW-095** | `CF-21` | P3 | Core/FFI | 架构 | `download_and_verify_update` 参数 `Option<&str>` 却拒绝 `None`；`parse_sha256sums` 未剥 Windows 反斜杠 | `crates/biliwave-core/src/update.rs:285-289, 607-624` | — | **O6** |
| **BW-096** | `CF-22` | P3 | Core/FFI + Desktop | Bug | 桌面 `POST /api/ups` 释放锁后缺并发二次去重；核心多文件头注释残留已退役 `server.py` 行号 | `handlers/library.rs:88-119`; `biliwave-core/src/{wbi,library,lyrics,cache,bilibili}.rs:3` | — | **O6** |
| **BW-097** | `DC-29`+`DL-13`+Android 核验 | P3 | Cross-Platform | UI | 桌面与 Android 关于弹窗文案仍写 `v2.x` 且桌面漏 macOS；桌面 `order_once` 尾句术语轻微不统一（`"当前列表已播放完毕"`） | `web/index.html:957, 980-981`; `web/app.js:5395`; `SettingsScreen.kt` 关于文案 | Desktop `45/46`; Android `72b` | **O4** |
| **BW-098** | `DC-30`+`DL-16` | P3 | Desktop | UI | `--text-3` 对比度偏低、发现卡片 `+` 常态不可见、非当前行歌词低 DPI 发糊、展开合集卡重复两个「继续播放」按钮 | `web/style.css:9, 643-654, 1817-1828` | Desktop `04/27/28` | **O4** |
| **BW-099** | `DC-31` | P3 | Desktop | Bug | 队列项键盘导航缺失、合集分 P 行缺 `F2` 重命名、死函数 `renderPartListSkeleton` 残留 | `web/app.js:1489-1499, 3278-3300, 3972-3988` | — | **O4** |
| **BW-100** | `DC-32` | P3 | Desktop | 安全 | Tauri `opener:default` 权限偏宽且前端直调 `plugin:opener\|open_url` 未校验 `http(s)` 协议 | `desktop/src-tauri/capabilities/default.json:7-11`; `web/js/core.js:130-149` | — | **O3** |
| **BW-101** | `DL-14` | P3 | Desktop | UI | 桌面播放队列中多 P 合集的 P1 曲目遗漏 `P1 ·` 分集前缀 | `web/app.js:1742-1749`（L1745） | Desktop `41/50` | **O4** |
| **BW-102** | `DL-15` | P3 | Desktop | UI | 桌面多 P 导入弹窗内「全选分 P」红复选框与分集默认蓝复选框混色 | `web/style.css` `.rp-parts-list` | Desktop `25` | **O4** |
| **BW-103** | `DL-17` | P3 | Desktop | UI | 桌面端中文/行内 `code` 断行、窄窗账号副标题截断与登录 Cookie 标签标题未更新等排版细节 | `web/index.html`; `web/style.css` | Desktop `02/07b/12b/25b/34a/45` | **O4** |
| **BW-104** | `AC-26(其余)` | P3 | Android | 功能 | Android 跨端功能增量评估（批量离线预缓存/单曲删缓存、响度均衡、`ACTION_VIEW` 本地音频打开、裁剪 `-5s` 优化等） | `android/` 规划项 | — | **O5** |
| **BW-105** | `AC-27` | P3 | Android | 架构 | Android 架构卫生与死代码清理（`cachedInitialSnapshot` 常驻、死字段、缺浅色 `values-v31` Splash、硬编码色值、解析重试与偏移报错） | `BiliWaveViewModel.kt:544, 600, 619`; `PlaybackController.kt:2039-2245`; `ToastBanner.kt:259` | — | **O6** |
| **BW-106** | `AL-12` | P3 | Android | UI | MIT 开源许可证抽屉底部文字与系统手势导航条重叠 | `SettingsScreen.kt` 法律文档抽屉 | Android `72b` | **O4** |
| **BW-107** | `AL-13` | P3 | Android | UI | Android 5 项细节打磨（设置双 `v3.2.1`、空歌单双按钮 & 0 曲磁贴未置灰、发现空态孤字、媒体通知小图标、曲库搜索未自动聚焦） | `SettingsScreen.kt`; `PlaylistsScreen.kt`; `DiscoverScreen.kt`; `LibraryScreen.kt` | Android `04/06/13/20/38/47c/61` | **O4** |

---

## 九、分批实施路线图与验收门禁（Batch O1–O6）

全量 107 项按依赖关系与风险隔离划分为 **6 个可独立合入的批次**（每批通过自动化与实拍双门禁后再进入下一批）：

| 批次 | 定位与主题 | 纳入项数 | 纳入 `BW-*` IDs | `.so` 重编红线 | 38 路由零新增 | `library.json` v1 兼容 |
| :---: | --- | :---: | --- | :---: | :---: | :---: |
| **Batch O1** | 跨端 P0 紧急止血与共享核心 / FFI 加固 | **14** | `BW-001`–`BW-004`, `BW-013`–`BW-018`, `BW-020`–`BW-023` | **是（双 ABI）** | 是 | 是 |
| **Batch O2** | Android 6 项 P0 与播控/生命周期/安全根治 | **19** | `BW-007`–`BW-012`, `BW-040`–`BW-042`, `BW-045`–`BW-049`, `BW-078`, `BW-081`, `BW-084`, `BW-085`, `BW-090` | 否（纯 Kotlin） | 是 | 是 |
| **Batch O3** | 桌面端 2 项 P0、安全纵深、缓存/播放与 Tauri 壳加固 | **21** | `BW-005`–`BW-006`, `BW-024`–`BW-034`, `BW-057`–`BW-061`, `BW-067`–`BW-068`, `BW-100` | 否 | 是（Tauri Command） | 是 |
| **Batch O4** | 双端实拍 UI、多级弹层、深浅色、大字体与手势精修 | **34** | `BW-036`–`BW-039`, `BW-043`–`BW-044`, `BW-064`–`BW-066`, `BW-070`–`BW-077`, `BW-079`–`BW-080`, `BW-082`–`BW-083`, `BW-086`–`BW-089`, `BW-091`, `BW-097`–`BW-099`, `BW-101`–`BW-103`, `BW-106`–`BW-107` | 否 | 是 | 是 |
| **Batch O5** | 双端能力对齐、120Hz 性能、TalkBack 无障碍与核心下沉 | **14** | `BW-019`, `BW-035`, `BW-050`–`BW-056`, `BW-062`–`BW-063`, `BW-069`, `BW-094`, `BW-104` | **是（双 ABI）** | 是（Tauri Command） | 是 |
| **Batch O6** | 工程债务、Clippy/Lint 清零与 Web E2E / CI 门禁升级 | **5** | `BW-092`, `BW-093`, `BW-095`, `BW-096`, `BW-105` | 否 | 是 | 是 |
| **合计** | **全仓闭环** | **107** | **100% 覆盖 `BW-001`–`BW-107`** | — | — | — |

### 9.1 各批次改动范围与可执行验收门禁

1. **Batch O1（跨端 P0 紧急止血与共享核心/FFI 加固，14 项）**
   - **改动范围**：`crates/biliwave-core/src/{wbi,library,lyrics,cache,update,bilibili,bilibili/client}.rs`、`crates/biliwave-ffi/src/lib.rs`、`crates/biliwave-server/src/handlers/{auth,media}.rs`、`android/.../core/{BiliWaveCoreGateway,UniffiCoreGateway}.kt`、`LibraryScreen.kt`（损坏横幅）及重编 `android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so` 与 `biliwave_ffi.kt`。
   - **必过命令**：`cargo test --workspace`、`.\scripts\build_android.ps1`、`.\scripts\check_versions.ps1`、`cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug`。
   - **实拍复测清单**：双端实网切 `Hi-Res`/`翻唱`/`歌单` 与含空格搜索（`周杰伦 晴天` / `One Last Kiss`）全部非空；模拟损坏 `library.json` 验证 Android 告警解锁恢复。

2. **Batch O2（Android 6 项 P0 与播控/生命周期/安全根治，19 项）**
   - **改动范围**：`BiliWaveApplication.kt`、`BiliWaveViewModel.kt`、`PlaybackController.kt`、`BiliWavePlaybackService.kt`、`CollectionProgressStore.kt`、`MediaCacheManager.kt`、`BiliHttpDataSourceFactory.kt`、`LibraryMutationQueue.kt`、`AndroidKeystoreCredentialStore.kt`、`TrackTitles.kt`、`UpdateManager.kt`、`PlaylistsScreen.kt`。
   - **必过命令**：`cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`。
   - **实拍复测清单**：模拟器空库导入 12 首 → Back 键退出重开验证曲库完整保留；开启「播完本首」验证次首恢复正常连播；恢复备份后立即收藏/加歌单零报错；多 P 短歌名（`Хоп`）换词预填单曲名且歌词不串歌。

3. **Batch O3（桌面端 2 项 P0、安全纵深、缓存/播放与 Tauri 壳加固，21 项）**
   - **改动范围**：`crates/biliwave-server/src/{state,security,handlers/{media,library,extras}}.rs`、`desktop/src-tauri/src/{lib,bridge,credentials,tray}.rs`、`desktop/src-tauri/capabilities/default.json`、`web/js/{core,modals}.js`、`web/app.js`、`web/index.html`。
   - **必过命令**：`cargo test --workspace`、`cargo test --manifest-path desktop/src-tauri/Cargo.toml`、`node --check web/app.js web/js/core.js web/js/modals.js`、`node --test tests/web/*.mjs`、`.\scripts\verify_windows.ps1`（macOS 分支在 CI `macos-latest` 复测 `bash -n scripts/build_macos.sh`）。
   - **实拍复测清单**：损坏曲库点解锁必弹二次确认；Windows UAC 取消更新后本地服务继续响应；切 1080P/关 Hi-Res 后断网仍可秒播本地缓存；歌单按 `Delete` 仅移出歌单不删曲库；中文 IME 回车上屏不误提交。

4. **Batch O4（双端实拍 UI、多级弹层、深浅色、大字体与手势精修，34 项）**
   - **改动范围**：桌面 `web/style.css`、`web/app.js`、`web/index.html`、`desktop/src-tauri/src/lib.rs`（窗口主题）；Android `PlayerComponents.kt`、`BiliWavePrimitives.kt`、`BiliWaveApp.kt`、`LibraryScreen.kt`、`PlaylistsScreen.kt`、`DiscoverScreen.kt`、`SettingsScreen.kt`、`BatchSubscribedCollectionsSheet.kt`。
   - **必过命令**：全仓 4 套自动化单测全绿 + Android Compose UI 仪器回归（`:app:connectedDebugAndroidTest`）。
   - **实拍复测清单**：
     - 桌面复拍 `06/12b/14b/15/16b/21/22/29b/34a/41/45` 全部缺陷位清零（含 1360/1024/860 三档窗口与浅/深主题对比）。
     - Android 复拍 `13/16/27/30/43/45b/50/68b/72b/75c/75d/76a/76b` 全部缺陷位清零（含 1.3x 字体、浅色系统+深色 App 状态栏、队列左滑 Undo 可见、MiniPlayer 连续跟手拖出）。

5. **Batch O5（双端能力对齐、120Hz 性能、TalkBack 无障碍与核心下沉，14 项）**
   - **改动范围**：`crates/biliwave-core/src/{library,bilibili,lyrics}.rs`、`crates/biliwave-ffi/src/lib.rs` + 重编双 ABI `.so`、`desktop/src-tauri/src/lib.rs`（脱敏备份与打开目录 Commands）、`web/app.js`（队列冷启快照 + 渲染索引 + 低功耗光球）、Android `PlayerComponents.kt`/`BiliWaveSwipeActionRow.kt`/`LibraryScreen.kt`/`DiscoverScreen.kt`/`SettingsScreen.kt`/`compose_stability.conf`。
   - **必过命令**：`cargo test --workspace`、`cargo test --manifest-path desktop/src-tauri/Cargo.toml`、`.\scripts\check_versions.ps1`、`cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug`、`node --test tests/web/*.mjs`。
   - **实拍与压测复测清单**：桌面导出脱敏 JSON → Android 导入无缝互通（零僵尸本地曲目、尊重空 UP）；桌面重启自动还原上次队列；Android `dumpsys gfxinfo` 滑屏 Janky % 显著低于 19.13% 基线、`DiscoverScreen` JIT 内存下降；开启 TalkBack 完成进度条拖拽、开关切换与滑动操作验证。

6. **Batch O6（工程债务、Clippy/Lint 清零与 Web E2E / CI 门禁升级，5 项）**
   - **改动范围**：根 `Cargo.toml` 及各 crate Clippy 清理、`android/` Lint 清理与 `lint-baseline.xml`、`res/values-v31/themes.xml`、`tests/web/`（统一 `node:test` + ESLint/Stylelint + Playwright 离线 E2E）、`.github/workflows/ci.yml` & `release.yml`。
   - **必过命令**：`cargo clippy --workspace --all-targets -- -D warnings`、`cargo clippy --manifest-path desktop/src-tauri/Cargo.toml --all-targets -- -D warnings`、`.\scripts\check_versions.ps1`、Android Lint 0 errors + 0 新增未纳管警告、Web ESLint/Stylelint/E2E 全绿。

---

## 十、实机与模拟器全量截图审阅覆盖摘要（175 张全检）

> 全量实拍截图均归档于独立审计运行目录，不提交至 Git 仓库；代表性 25 张精选对比图（桌面 12 张 + Android 13 张）另附于可视化视觉证据图库中供评审审阅。

### 10.1 双端全量截图层级覆盖矩阵（67 + 108 = 175 张）

| 端别 | 模块 / 界面层级 | 截图数量 | 覆盖尺寸 / 主题 / 边界状态 | 核验状态 |
| --- | --- | :---: | --- | --- |
| **Desktop**（67 张） | A. 空曲库多档响应式 | 3 | `1360×860` / `1024×720` / `860×680`（深色单主题） | 100% 目检，检出 `BW-037`/`075`/`103` |
| | B. 音乐推荐、搜索、收藏夹与导入弹窗 | 16 | 5 档推荐、UP 弹窗异常校验、多/单 P 解析、未登录收藏夹与扫码/Cookie 弹窗 | 100% 目检，实锤 P0 `BW-001` 与 `BW-077`/`098`/`102`/`103` |
| | C. 曲库合集、多选、右键与编辑弹窗 | 15 | 折叠/展开/倒序/仅合集/多选/编辑/智能提取/洗歌名/删曲/我喜欢/已缓存 | 100% 目检，检出 `BW-075`/`076`/`098` |
| | D. 歌单 CRUD、默认模式与紧凑宽屏 | 7 | 新建/空态/填充/1024 折行/改名/默认随机/移出/删单确认 | 100% 目检，检出 `BW-071`/`075` |
| | E. 试听底栏、沉浸舞台、MV、歌词与队列 | 20 | 试听转正/黑胶/频谱/换词/自贴/倍速/定时/掐头去尾/MV/队列抽屉/860 沉浸 | 100% 目检，检出 `BW-036`/`037`/`038`/`070`–`074`/`101` |
| | F. 设置、高级选项、快捷键、清缓存与关于 | 6 | 设置/高级 `yt-dlp`/快捷键嵌套 `Esc`/清缓存/关于 + MIT 展开 | 100% 目检，检出 `BW-019`/`097`/`103` |
| **Android**（108 张） | A. 首启权限与 4 大主 Tab（空态 & 填充） | 16 | Light / Dark 实时切换、曲库/发现/歌单/设置完整链路 | 100% 目检，检出 `BW-107` |
| | B. 发现页 5 档频道、搜索、收藏夹与原地导入 | 29 | 含 v3.2.1 原地导入 PASS、10P 解析、试听与 `+` 入库、412 错误、IME 弹起 | 100% 目检，实锤 P0 `BW-001` 与 `BW-043`/`086`/`091` |
| | C. 曲库排序/搜索、多 P 合集与左/右滑手势 | 22 | 返回退出重开复现、强杀恢复、合集正/倒序、左滑删确认、右滑插队、裁剪/编辑/洗歌名 | 100% 目检，实锤 P0 `BW-007` 与 `BW-089` |
| | D. 歌单总览/详情、默认模式、滑删撤销与重排 | 13 | 新建/长按/批量加歌/2×2 拼图/5 态默认模式/左滑 Undo 实测/重排模式 | 100% 目检，检出 `BW-107` |
| | E. 全屏播放器、双语歌词、队列抽屉与媒体通知 | 17 | Light/Dark 封面与歌词、Android 15 媒体通知、偏移/倍速/定时/裁剪/队列左滑/下滑收起 | 100% 目检，检出 `BW-044`/`087`/`088`/`090` |
| | F. 设置多级抽屉、协议页与 1.3x 字体缩放 | 11 | 扫码/Cookie 登录、缓存上限/清缓存、文件/文本备份、更新、关于/MIT、`font_scale=1.3` | 100% 目检，检出 `BW-082`/`086`/`097`/`106` |

### 10.2 全部视觉实锤缺陷与代表截图速查表（33 张高危截图全部经独立二次复审）

| 规范 ID | 级别 | 端别 | 代表性证据截图文件名 | 核心实拍现象 |
| --- | :---: | --- | --- | --- |
| **BW-001** | **P0** | 双端 | Desktop `06_discover_hires.png`、`08`、`09`；Android `13_discover_cat_hires_light.png`、`14`、`15`、`22b` | Hi-Res / 翻唱 / 歌单与含空格搜索 100% 返回空态 |
| **BW-007** | **P0** | Android | `48b_p0_library_stuck_empty_after_relaunch.png`（对照 `48c`） | 返回键退回桌面再开，曲库永久示空同时 MiniPlayer 仍在播 `AAC 207k` |
| **BW-036** | P1 | Desktop | `19_immersive_trim_tab.png`、`20`、`21_immersive_queue_tab.png` | 切至掐头去尾/播放队列时歌词搜索抽屉泄露未关，队列压剩 3 行 |
| **BW-037** | P1 | Desktop | `12_preview_playback_dock.png`、`12b_preview_playback_dock_860x680.png`、`22`、`03` | 试听底栏 1360px 歌手仅 1 字、860px 歌手消失且清晰度截断 `720P 准...` |
| **BW-038** | P1 | Desktop | `13_preview_immersive_stage.png` → `14b_check_immersive_state.png` | 试听转正入库后 `AAC 319k` 丢失退化为 `原盘直通` |
| **BW-043** | P1 | Android | `27_discover_import_invalid_link_light.png` → `27b_discover_import_invalid_toast_behind_sheet.png` | 导入抽屉无效链接零反馈，关抽屉瞬间露出背后被遮挡错误 Toast |
| **BW-044** | P1 | Android | `44_player_queue_sheet_light.png` → `45b_player_queue_undo_light.png` | 队列默认半展开左滑减至 15 首，底部 Undo 与定位按钮落屏外 |
| **BW-070** | P2 | Desktop | `14b_check_immersive_state.png`、`19`、`50` | 沉浸分段「掐头去尾」标签上移 3–4px 基线错位 |
| **BW-071** | P2 | Desktop | `15_immersive_vinyl_vis.png`、`21`、`36b_playlist_renamed_shuffle_mode.png` | 右上角 Toast 持续遮挡沉浸顶栏胶囊与歌单重命名/删除按钮 |
| **BW-072** | P2 | Desktop | `16b_immersive_lyrics_candidates.png` | 频谱与换词候选同开向上溢出，顶部 `原盘直通` 徽章被裁剩 2px |
| **BW-073** | P2 | Desktop | `15_immersive_vinyl_vis.png`、`16`、`16b` | 黑胶旋转合成层遮挡中心轴孔 `.vinyl-hole` |
| **BW-074** | P2 | Desktop | `13_preview_immersive_stage.png`、`14b` | 空歌词文案误写「点下方『换词搜原曲』/『粘贴』」与实际 UI 不符 |
| **BW-075** | P2 | Desktop | `01_empty_library_1360x860.png`、`34a_playlist_empty_view.png`、`48_favorites_view.png` | 空歌单与空「我喜欢」误展示首次上手大面板，0 曲按钮未置灰 |
| **BW-076** | P2 | Desktop | `29_library_multiselect_batchbar.png`、`29b_library_multiselect_selected.png` | 多选模式合集方形框偏左、单曲圆形框偏右，列对齐割裂 |
| **BW-077** | P2 | Desktop | `22_bili_fav_unlogged.png` | 未登录收藏夹「多选单曲」与「刷新」按钮未同步禁用 |
| **BW-082** | P2 | Android | `76a_font_scale_130_library_dark.png`、`76b_font_scale_130_settings_dark.png` | `font_scale = 1.3` 下 `MiniPlayerBar` 副标题下半截硬裁切 |
| **BW-086** | P2 | Android | `30_discover_import_multip_bv_resolved_light.png`、`68b_settings_cookie_login_expanded_light.png` | 全高 `BiliWaveModalSheet` 手柄与白底直接侵入系统状态栏 |
| **BW-087** | P2 | Android | `75d_player_queue_dark.png` | 浅色系统 + App 深色下队列抽屉顶部状态栏 `4:40` 与图标变黑消失 |
| **BW-088** | P2 | Android | `43_player_playmode_order_once_light.png` | 全屏播放页切模式全局 Toast 压在进度滑轨正中 |
| **BW-089** | P2 | Android | `50_library_collection_reversed_light.png`、`51_library_collection_resume_badge_light.png` | 合集详情切正/倒序未回顶，首条分 P 半裁切仅露时长 |
| **BW-090** | P2 | Android | `75b_player_fullscreen_lyrics_dark.png`、`75c_player_library_lyric_search_dark.png` | 多 P 短歌名 `Хоп` 错配 `Mrazish`、换词搜索预填整套合集名 |
| **BW-091** | P2 | Android | `13_discover_cat_hires_light.png`、`16_discover_up_filter_sort_light.png` | 空态/412 错误态悬空置灰试听条 + 全屏/Toast 双错与三重前缀 |
| **BW-097**–**107** | P3 | 双端 | Desktop `02`/`04`/`07b`/`25`/`25b`/`27`/`41`/`45`；Android `04`/`06`/`20`/`38`/`47c`/`61`/`72b` | 双端 `v2.x` 过期文案、MIT 正文撞手势条、队列 P1 漏前缀、复选框混色、孤字与微打磨项 |

---

## 十一、实施与验收记录（2026-12-25，Batch O1–O6）

> **结论摘要**：`D-01`–`D-08` 全部采纳推荐方案 A，Batch O1–O6 覆盖的 **107 / 107** 项规范问题（`BW-001`–`BW-107`）已完成实施。全仓跨平台自动化门禁 **100% 通过**（Rust 245 + Tauri 38 + Android JVM 316 + Web 85 = **684 项单元/集成测试**，另加 **14/14** Android Compose 仪器回归测试与 **7/7** 场景 / **39 断言**离线桌面浏览器 E2E），双端未登录态实机/模拟器视觉复测闭环通过；待维护者补充已登录态真机抽检后即可提交并发布。

### 11.1 Batch O1–O6 实施闭环摘要

| 批次 | 覆盖范围 | 关键交付与架构边界确认 |
| :---: | --- | --- |
| **Batch O1** | 14 项（跨端 P0 + 核心/FFI） | WBI 改 RFC 3986 `%20` 编码并显式识别 `v_voucher`（`BW-001`）；`LibraryStore::mutate_and_save` 8 写方法与 `auth.rs` 失败回滚（`BW-003`）；`is_preview` 试看流拦截免写双端离线缓存（`BW-004`）；`FfiError` 10 变体结构化错误、`degradedFromCorrupt`/`acknowledge_corrupt_reset_json` 与强制凭据剥离（`BW-002`/`017`）；Dolby `30250` 降级与 `codecs` 暴露（`BW-013`）；`-101` 映为 `Unauthorized` 及失效凭据清理（`BW-014`）；共享 `Arc<BuvidCache>`（`BW-015`）；歌词 `isCustom`/`[offset:]`/双语粘贴/字幕预算（`BW-016`/`022`）；`expiresAtEpochSec` 对齐 CDN `deadline=`（`BW-018`）；更新重定向白名单与异步写盘（`BW-020`）；多 P 拆章 `chapter:<cacheKey>`（`BW-021`）；活跃 `.part` 保护与封面/歌词 LRU 上限（`BW-023`）。同步重编双 ABI `.so` 与 `biliwave_ffi.kt`。 |
| **Batch O2** | 19 项（Android 6 P0 + 播控/安全） | 一次性 `ColdStartSnapshotSlot` 根治返回重开曲库示空（`BW-007`）；移除 `loadAndPlayQueue` 过早熔断重置（`BW-008`）；`onPlayWhenReadyChanged` 解除「播完本首」粘滞（`BW-009`）；`LibraryMutationQueue` 收口备份/设置/播放计数（`BW-010`）；`CollectionProgressStore` 4 写方法 `ensureLoadedLocked()`（`BW-011`）；`DynamicLruCacheEvictor` 无进展退出与 `Long.compareTo`（`BW-012`）；冷唤醒恢复、无滞后进度与 `trackCompleted`、CDN 5xx/429/超时回退与 `activeCall.cancel()`、歌单重排防抖、队列 1000 首居中窗口、试听转正裁剪替换、随机撤销原序还原、Keystore `ProviderException` 原子批提交、`TrackTitles` 取消 `length <= 4` 误杀（`BW-040`–`042`/`045`–`049`/`078`/`081`/`084`–`085`/`090`）。 |
| **Batch O3** | 21 项（桌面 2 P0 + 安全/壳） | 损坏曲库解锁改走 `confirmAction` 二次确认（`BW-005`）；Windows 更新先 `flush_library()` 且仅在 `Command::spawn()` 成功后关服（`BW-006`）；外部缓存接入 `SafeDnsResolver` 与容量上限（`BW-024`）；短效路径绑定媒体令牌 `m1.` 与 `blob:` 封面（`BW-025`）；macOS Keychain 防误删与 `0600` 原子建档（`BW-026`）；画质与缓存解耦、VIP 缓存命中零阻塞秒播、按曲目取消下载（`BW-027`/`028`/`057`）；重试窗口与 `?retry=1` 强刷、合集断点防覆写、`yt-dlp` 选流与 TTL 缓存、暂停清转圈（`BW-029`–`032`）；歌单 `Delete` 仅移出歌单、10 处中文 IME 守卫、macOS 原生体验 6 项与 `opener` 权限收窄（`BW-033`–`034`/`058`–`061`/`067`–`068`/`100`）。**全程 0 新增 HTTP 路由**，`library.json` v1 完全兼容。 |
| **Batch O4** | 34 项（双端实拍 UI/手势/主题） | 桌面浅/深/跟随系统主题与原生标题栏同步（`BW-066`）、三档窗口含 `860×680` 试听底栏与侧栏精修（`BW-037`/`103`）、试听转正保留码率（`BW-038`）、沉浸切标签关闭歌词抽屉/基线对齐/Toast 避让/黑胶轴孔/频谱防裁/多选网格与未登录禁用（`BW-036`/`064`–`065`/`070`–`077`/`097`–`099`/`101`–`102`）；Android `PlayerOverlayHost` 单状态机手势重构（`BW-039`）、模态抽屉内联报错与顶层浮层反馈（`BW-043`）、72% 队列抽屉 Undo 可见（`BW-044`）、全高抽屉 `statusBarsPadding()` 与深色状态栏图标同步（`BW-086`/`087`）、全屏 Toast 顶移（`BW-088`）、合集切序回顶（`BW-089`）、1.3x 字体适配（`BW-082`）、单色通知图标 `ic_stat_biliwave` 与细节收口（`BW-079`–`080`/`083`/`091`/`106`–`107`）。 |
| **Batch O5** | 14 项（双端对齐/性能/无障碍） | 脱敏 `library.json` 导出/导入（合并/覆盖 + 死本地条目过滤与孤儿清理）下沉 `biliwave-core` 并补齐桌面 Tauri Command 入口与 Android 模式切换（`BW-019`）；桌面 `localStorage` 队列冷启快照（`BW-035`）、单次 `read_dir` + 渲染索引与空闲流光暂停（`BW-062`/`063`）、打开目录与 `.lrc` 能力增强（`BW-069`）；合集归组 `biliwave-core::collections` 下沉（`BW-053`）、短链 3 跳/正则/`patch_track` 校验/合集单次拉取与动态噪声过滤（`BW-052`/`054`–`055`/`094`）；Android `preferredQn` 选档与 `pubdate` 排序（`BW-056`/`104`）、120Hz 四大重组热点治理 + `@Immutable` Actions + `compose_stability.conf`（`BW-050`）及 TalkBack 5 处无障碍补全（`BW-051`）。 |
| **Batch O6** | 5 项（工程债务与 CI 防线） | 移除根 `Cargo.toml` 冗余 `homepage`，清理全部 41 条 Rust Clippy 警告至 `-D warnings` 0 告警，补齐更新严格签名与过时注释清理（`BW-092`/`095`–`096`）；Android Lint 清理至 **0 errors / 0 未纳管 warnings** 并建立便携相对路径 `android/app/lint-baseline.xml` 与浅色 `values-v31` Splash（`BW-092`/`105`）；Web 零构建静态卫生门禁 `tests/web/test_static_hygiene.mjs`、统一 `node:test` 85 用例与零 npm 依赖 Headless CDP E2E `tests/web/e2e_desktop_smoke.mjs`，并将 Clippy、UniFFI bindgen 新鲜度、macOS workspace 单测、Web E2E、受控 Android 仪器回归及 `verify_windows.ps1` 纳入 `.github/workflows/{ci,release}.yml`（`BW-093`）。 |

### 11.2 最终全仓自动化门禁实测结果

| 门禁项 | 执行命令 / 范围 | 审计基线（`v3.2.1`） | 最终实测结果 | 状态 |
| --- | --- | --- | --- | :---: |
| 版本与 `.so` 一致性 | `.\scripts\check_versions.ps1` | 16/16 对齐 `3.2.1` | 16/16 清单项与双 ABI `.so` 对齐 `3.2.1`（`versionCode = 15`） | **PASS** |
| 根 Rust Workspace 单测 | `cargo test --workspace` | 213 passed | **245 passed / 0 failed**（`core` 129、`ffi` 25、`server` 91） | **PASS** |
| 根 Rust Clippy 门禁 | `cargo clippy --workspace --all-targets -- -D warnings` | 41 warnings | **0 warnings** | **PASS** |
| 桌面 Tauri 壳单测 | `cargo test --manifest-path desktop/src-tauri/Cargo.toml` | 31 passed | **38 passed / 0 failed** | **PASS** |
| 桌面 Tauri Clippy 门禁 | `cargo clippy --manifest-path desktop/src-tauri/Cargo.toml --all-targets -- -D warnings` | 2 manifest warnings | **0 warnings** | **PASS** |
| ADR-001 零 OpenSSL | `cargo tree -i openssl-sys` | 0 occurrences | **0 occurrences**（严格 `rustls-tls`） | **PASS** |
| Web 语法与离线单测 | `node --check` + `node --test tests/web/*.mjs` | 65 assertions | **85 passed / 0 failed**（含静态卫生与审计回归用例） | **PASS** |
| Web 离线浏览器 E2E | `node tests/web/e2e_desktop_smoke.mjs` | 无（0 覆盖） | **7 / 7 场景、39 项断言全绿**（零 console/page error） | **PASS** |
| Android JVM 单测 | `.\gradlew.bat :app:testDebugUnitTest` | 276 passed | **316 passed / 0 failed** | **PASS** |
| Android Compose 仪器测试 | `.\gradlew.bat :app:connectedDebugAndroidTest` | 未接入门禁 | **14 / 14 passed**（含 `PlayerOverlayHost` 上滑展开与返回回归） | **PASS** |
| Android Lint 门禁 | `.\gradlew.bat :app:lintDebug` | 0 errors / 79 warnings | **0 errors / 0 未纳管 warnings**（28 项预期提示纳管于 `lint-baseline.xml`） | **PASS** |
| UniFFI 绑定与双 ABI `.so` | `uniffi-bindgen` 同步校验 + APK 校验 | — | `biliwave_ffi.kt` 0 漂移；`arm64-v8a` 5,270,184 B / `x86_64` 5,985,280 B；APK 含 `LICENSE`/`NOTICE` 与双 `.so` | **PASS** |
| 补丁卫生与术语红线 | `git diff --check` + 禁用词全量扫描 | — | 除 `uniffi-bindgen --no-format` 自动生成文件外 0 空白告警；生产源码与文档 0 处禁用歧义词 | **PASS** |

### 11.3 双端实机 / 模拟器视觉与交互复测摘要（未登录态）

- **桌面端 Live QA 复测（累计 45 张高清实拍 PNG，3 轮闭环）**：在独立 `biliwave-server` + Edge `--app`（`1360×860`、`1024×720`、`860×680`，深/浅双主题）逐项复测全部 **24 / 24 项追踪 `BW-*` 缺陷 100% PASS**。包含：`BW-001` 发现页 `Hi-Res`/`翻唱`/`歌单` 与含空格搜索正常出结果、`BW-005` 损坏解锁必弹危险确认、`BW-019` 设置页备份区清晰排布、`BW-036`/`037`/`038` 沉浸舞台切标签隐藏歌词栏、`860×680` 试听底栏与侧栏零截断且试听转正保留实时码率、`BW-066` 浅色主题全部 4 大视图零白底白字、`BW-070`–`077` 与 `BW-097`–`103` 全清。
- **Android 模拟器 Live QA 复测（累计 45 张高清实拍 PNG：首轮 41 张 + 二轮 4 张）**：
  - 首轮在 `biliwave_avd`（Android 15 / API 35）实拍验证 `BW-001`/`002`/`007`/`016`/`019`/`043`/`044`/`056`/`082`/`086`/`087`/`088`/`089`/`090`/`091`/`097`/`106`/`107` 全部通过（含损坏曲库解锁重建、Back 退出进程保活重开完整保留曲库、队列左滑 Undo 与定位可见、`font_scale = 1.3` 无裁切、浅色系统 + 深色 App 抽屉状态栏白色图标、多 P 短歌名歌词与搜词预填等）。
  - 首轮同时拦截 3 处回归并当即修复：**R-1** `LiveLyricTeaser` 缩词时动画旧槽越界崩溃（改为快照安全读取）、**R-2** `MiniPlayerBar` 上滑展开中途卸载致 Back 误退桌面（手势/沉降期间保持挂载）、**R-3** `FullNowPlayingSheetRegressionTest` 适配 `PlayerOverlayHost` 并新增上滑展开与返回回归用例，`:app:connectedDebugAndroidTest` 升至 **14 / 14 PASS**；二轮 `biliwave_avd` 实拍已确认 **R-1**（30+ 行歌词中途覆盖 1 行自定义 LRC，同进程存活 0 崩溃）与 **R-2**（真手指上滑展开全屏后按 Back 稳定收起回曲库）**全部 PASS**，模拟器已优雅关闭。
  - `BW-050` 性能实测：滑屏压测窗 0 崩溃、0 ANR、0 条 `DiscoverScreen` JIT 日志（审计基线 13 MB JIT），Compose `Measure+Layout+Draw P50 = 1.68ms`（`DrawOnly P50 = 0.76ms`）；因 Windows 宿主机模拟器 `gfxstream` 存在共享 GPU fence 抖动，建议发布前在真机 Release APK 上补充一轮 `gfxinfo` 基线复测。

### 11.4 双端已登录态实机联测记录（非大会员真号，85 张高清实拍）

2026-12-25 晚间在维护者配合扫码登录（隔离桌面临时目录与 `biliwave_avd` 模拟器，测试结束后均已清空登录态与临时目录，全程零凭据记录）下完成双端登录态端到端验收：

- **桌面端登录态实测（累计 41 张高清 PNG）**：
  - 登录态侧栏用户卡与设置页、B 站收藏夹「全部（74）/ 自建（14）/ 我追的（60）」逐项切换、夹内搜索、分页加载与多选导入、追更合集 60+ 项批量导入、已登录 5 档推荐流（0 次 412）、`F5` 刷新 5 曲队列恢复、以及非大会员 `1080P (qn=80)` 正常写入 `.m4a` 离线缓存（`BW-027`）全部实机通过。
  - 实测中精准捕获并热修 1 项真实充电专属试看逃逸缺陷（**`D-01` / `BW-004` 深化**：2 小时充电专属视频 `BV1pmYS6FENt` 返回无 `is_preview` 标志、仅 5 分钟单段 `durl` 的 `.mp4` 流，已补齐 `durl` 时长截断识别、`AUDIO_CACHE_EXTENSIONS` 补 `.mp4` 及前端禁止试看覆写原时长）与登录页浅色对比度细节（`D-02`–`D-05`）。二轮复拍确认 `BV1pmYS6FENt` 返回 `X-BiliWave-Preview: 1`、`X-BiliWave-Cache: MISS`，零 `.mp4`/`.part` 落盘且原时长 `2:00:53` 跨刷新保持完整。
- **Android 模拟器登录态实测（累计 44 张高清 PNG）**：
  - `am force-stop` 强杀冷重启后登录态与主题完整持久化（`BW-049` PASS）；发现页收藏夹「全部（74）/ 我追的（60）/ 自建（14）」逐项切换与回顶、已登录 5 档推荐（0 次 412）、`preferredQn` 切 `64K` 省流实测立降 `AAC 66k`（`BW-056` PASS）、追更合集批量导入落库全部通过。
  - 首轮实拍拦截 1 项真实 60 项大列表+键盘态缺陷（`BatchSubscribedCollectionsSheet` `LazyColumn` 缺 `.weight(1f, fill = false)` 致键盘弹起时底部按钮落出屏外），热修并同步重编双 ABI `.so` 升级 APK 后二轮复拍确认：浅/深双主题 60 项列表在 Gboard 键盘态下完整露出细分隔线、选项与 `取消/批量导入` 底部栏；实机播放 `BV1pmYS6FENt` 立即展示 `试看片段（需大会员/充电权限，未写入离线缓存）`，原时长 `2:00:53` 完整保留，设置页 `已占用缓存` 稳守 `0 首 · 0.00 MB`；累计 31,036 行 `logcat` 扫描 **0 崩溃、0 ANR、0 凭据泄漏**。
- **发布前剩余常规项**：
  1. 大会员（VIP）账号 Hi-Res 缓存命中秒播（当前测试账号无大会员，已由离线桩单测覆盖 `BW-028`）。
  2. 正式打包与跨平台验证：Windows `.\scripts\verify_windows.ps1`、macOS/CI `./scripts/build_macos.sh` 与签名 Android Release APK 真机 `gfxinfo` 抽检，通过后提交发版并将本计划归档。
