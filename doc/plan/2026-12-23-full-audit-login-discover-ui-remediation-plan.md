# BiliWave 全端深度审计、安卓登录/发现页根治与 UI 体验重塑方案

- **状态**：`已完成实施与离线验收（v2.6.0，待真机/公网联调与提交）` — 已按推荐决策（`DEC-1`–`DEC-5`）完成 Batch 1–6 全量实施、版本升级至 `v2.6.0`（Android `versionCode = 9`）、双架构 `.so` 重编与离线自动化门禁验收。
- **审计基线**：`HEAD = 8977f89`，应用版本 `v2.5.0`，Android `versionCode = 8`（工作区干净）。
- **目标版本**：建议 `v2.6.0`（Android `versionCode = 9`；或按 `DEC-5` 拆分为 `v2.5.1` 热修复 + `v2.6.0` 完整版）。
- **规划日期**：`2026-12-23`
- **遵循规范**：[AGENTS.md](../../AGENTS.md)、[GLOSSARY.md](../../GLOSSARY.md)、[ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md)、[ADR-004](../adr/ADR-004-data-dirs-and-packaging-policy.md)。
- **口径与红线声明**：
  - 全端严格统一「**曲库 / 歌单 / 播放队列**」三列表术语及「**合集（`Collection`）**」定义，禁用歧义旧称「播放列表」；4 态 `PlayMode` 统一为 `list_loop`（兼容历史 `sequence`）、`shuffle`、`single`、`order_once`。
  - 根目录 `server.py` 为 38 路由契约只读对照源，严禁修改；`library.json` 保持 v1 Schema 兼容；`biliwave-core` 保持纯 Rust + `rustls-tls` 平台无关；更新检查仅通过 Tauri Commands / FFI 暴露，严禁向 `biliwave-server` 新增 HTTP 路由；凡改动 `crates/biliwave-ffi` 或共享核心协议，必须同步重编 `android/app/src/main/jniLibs/` 下 `arm64-v8a` 与 `x86_64` 双架构 `libbiliwave_ffi.so` 并核验 Kotlin 绑定一致。

---

## 一、审计总览与实测基线

### 1.1 只读健康基线实测记录

本次审计在未改动任何代码、未读写仓库 `data/` 且全程离线的条件下，执行了全仓基线实测与产物二进制核验：

| 检查项 | 命令 / 对象 | 实测结果 | 备注与发现 |
| :--- | :--- | :--- | :--- |
| **版本号一致性** | `.\scripts\check_versions.ps1` | **PASS（11/11）** | 11 处清单均对齐 `2.5.0`（Android `versionCode = 8`）；但脚本未覆盖 `jniLibs/*.so` 与 `web/index.html:868` |
| **Git 工作区状态** | `git status --short` | **干净** | `HEAD = 8977f89`（`v2.5.0`） |
| **根 Rust Workspace** | `cargo test --workspace` | **148 passed, 0 failed** | `biliwave-core`: 94；`biliwave-ffi`: 17；`biliwave-server`: 51（单测 14 + `contract_and_security` 7 + `crud_and_routes` 14 + `media_and_shutdown` 15 + `preview_channel` 1）；存在 3 条 `cargo::redundant_homepage` 清单警告 |
| **Windows Tauri 桌面壳** | `cargo test --manifest-path desktop/src-tauri/Cargo.toml` | **23 passed, 0 failed** | 独立 Cargo Workspace |
| **契约回归（Rust 后端）** | `pytest -q tests/contract --target=rust` | **11 passed, 9 deselected, 0 failed** | 耗时 `0.60s`；仅 7/38 路由有 HTTP 行为级用例 |
| **契约回归（Python 基线）** | `pytest -q tests/contract --target=python` | **16 passed, 4 deselected, 0 failed** | 耗时 `0.16s` |
| **桌面 Web 合集引擎单测** | `node --test tests/web/test_library_collections.mjs` | **37/37 passed** | 耗时 `66.6ms`；但当前 `.github/workflows/ci.yml` **未运行该测试**（`WA-13`） |
| **Android JVM 单测与 Lint** | `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` | **112 passed, 0 failed**（19 测试类）；Lint **0 errors, 61 warnings** | 关键 Lint 警告：`Aligned16KB` ×3（`jna:5.15.0` 内 `x86_64/libjnidispatch.so` 不满足 Android 15+ 16KB 页对齐）、`ChromeOsAbiSupport` ×1（`build.gradle.kts:100`）、`OldTargetApi` ×1（`build.gradle.kts:63`）、`ExportedService` ×1（`AndroidManifest.xml:41`），其余为 `UseKtx` 24 / `GradleDependency` 16 / `NewerVersionAvailable` 9 / `ObsoleteSdkInt` 3 / `AndroidGradlePluginVersion` 2 / `UseTomlInstead` 1 |
| **Android FFI `.so` 与绑定核验** | `android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so` & `biliwave_ffi.kt` | **发现版本漂移（`LD-16`）** | `arm64-v8a`（`4,892,008 B`，`2026-12-23 09:22:57`）与 `x86_64`（`5,492,912 B`，`2026-12-23 09:23:14`）内部嵌入字符串实测仍为 **`biliwave-core 2.4.0 (UniFFI + rustls-tls)`**；`biliwave-ffi/src/lib.rs` 38 个导出方法 + `new` 构造器与 `biliwave_ffi.kt`（`105,290 B`）目前 1:1 匹配；现有 `app-release.apk`（`9.03 MB`）内 `arm64-v8a/libbiliwave_ffi.so`（`4,892,000 B`）满足 16KB `0x4000` ELF 对齐且仅依赖 `libc/libdl/libm` |
| **陈旧构建错误日志核查** | `android/.kotlin/errors/errors-1797994974838.log` | **非运行时缺陷** | 实测为历史中断增量编译遗留的 Kotlin `2.3.20` 守护进程崩溃日志（`JvmInlineClassLowering` 处理 `BiliWaveApp.kt` 时找不到 `BiliWaveExtendedColors.class`），当前构建完全干净 |
| **领域术语与 DOM 完整性** | 全仓静态扫描 | **PASS** | `android/` 与 `web/` 中禁用词「播放列表」均出现 0 次；`web/app.js` 与 `web/index.html` 无缺失 DOM ID |

### 1.2 全端问题分级汇总与去重说明

本次 4 路并行源码审计共定位 **84 条原始核验缺陷**，经独立验证逐条定位源码行号确认 **0 误报**（校正 2 处细微行号偏差并标明 1 项 WBI 契约冻结注意项）。其中存在 **7 组跨端/跨模块同源重叠**（详见第四章 4.5 节），按独立根因合并去重后约 **76 项独立问题**；所有 **10 项 P0 级问题** 均为独立成立的阻断级缺陷。

| 审计域 | 编号范围 | P0（阻断/崩溃/高危安全） | P1（高优功能/UX/安全/CI） | P2（体验/边界/稳定性） | P3（细节/清理） | 原始合计 |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| **安卓登录、发现与 FFI/Core 协议** | `LD-01` ~ `LD-16` | **6**（`LD-01/02/03/08/09/10`） | 6（`LD-04/05/06/07/11/12`） | 4（`LD-13`~`LD-16`） | 0 | **16** |
| **安卓播放、缓存、更新与 UI/生命周期** | `AU-01` ~ `AU-23` | **2**（`AU-01/02`） | 11（`AU-03`~`AU-13`） | 8（`AU-14`~`AU-21`） | 2（`AU-22/23`） | **23** |
| **共享 Rust Core、桌面本地服务与 Tauri 壳** | `CD-01` ~ `CD-17` | **2**（`CD-01/02`） | 8（`CD-03`~`CD-10`） | 6（`CD-11`~`CD-16`） | 1（`CD-17`） | **17** |
| **桌面 Web 前端、构建脚本与 CI/发版** | `WA-01` ~ `WA-28` | **0** | 13（`WA-01`~`WA-13`） | 13（`WA-14`~`WA-26`） | 2（`WA-27/28`） | **28** |
| **全端总计** | — | **10** | **38** | **31** | **5** | **84** |

### 1.3 跨端根因级联关系图

```mermaid
flowchart TD
    R1["共享 Rust Core 风控与协议缺失\nLD-08 假UUID buvid3 缺SPI与dm参数\nLD-03 扫码覆盖Set-Cookie破坏%2C与+"]
    R2["共享 Rust Core 吞错返回空数组\nLD-09 未校验code!=0 + .ok?/.unwrap_or_default"]
    R3["安卓双路径登录全面阻断\nLD-01 同机扫码H5拒登\nLD-02 Cookie强拼SESSDATA=与丢字段\nLD-04~07 竞态/断网误判/静默降级Demo"]
    R4["安卓发现页无法获取与刷新\n无登录态叠加风控返回-352/-412\n前端仅见空态 暂无推荐音乐"]
    R5["安卓协程取消与刷新状态缺陷\nLD-10 runCatching吞CancellationException覆写新请求\nLD-11/12 刷新死锁page=1 + 重试误调onLoadMore"]
    R6["安卓UI质感与交互割裂\nAU-10~12 无模糊伪毛玻璃/IME挤占/手势打架\nAU-18~21 16:9缩方图/字体缺尺/全屏播放封面过小"]
    R7["跨端安全、持久化与打包断链\nCD-01 DPAPI崩启动 / CD-02+AU-13 更新器fail-open\nCD-03~06 SSRF/盘符逃逸/库覆写/yt-dlp执行\nWA-07+CD-15 CSP unsafe-inline / LD-16+WA-11 .so版本漂移"]

    R1 --> R2
    R1 --> R3
    R3 -->|"无有效登录态放大风控拒登"| R4
    R2 -->|"静默吞错掩盖真实故障"| R4
    R4 --> R5
    R5 -->|"发现页长期卡死与错位"| R6
    R1 -->|"改动Core/FFI必触双端打包链路"| R7
    R7 -->|"Release发布跳过/旧2.4.0 .so残留"| R4
```

---

## 二、用户反馈核心问题深度根因分析

### 2.1 安卓版无法正常登录（`LD-01` ~ `LD-07`）

Android 端两条登录路径（扫码登录 + Cookie 登录）与后续态维护被 7 个叠加缺陷同时击穿：

1. **同机扫码在手机端结构性不可用（`LD-01`，P0）**：
   - `SettingsScreen.kt:999-1047`、`AndroidManifest.xml:1-62`：手机用户无法直接扫描自己屏幕上的二维码，只能点击「打开授权链接」。该按钮直接向系统发出 `Intent(ACTION_VIEW, Uri.parse(qr.qrUrl))`，目标为 `https://passport.bilibili.com/h5-app/passport/login/scan?...`，系统默认打开外部浏览器，而 B 站该 H5 页面明确拒绝浏览器确认授权。
   - 清单文件缺少对 `tv.danmaku.bili` / `com.bilibili.app.in` 及 `bilibili://` 的 `<queries>` 声明；界面既未尝试唤起 `bilibili://browser/?url=<encoded>` 深链，也未提供「保存二维码到相册」供用户在哔哩哔哩 App 扫一扫相册识别的保底路径。
2. **Cookie 粘贴登录破坏标准完整 Cookie 与 `SESSDATA=...` 格式（`LD-02`，P0）**：
   - `UniffiCoreGateway.kt:361-394`、`SettingsScreen.kt:1099-1148`：`loginWithCookie()` 无条件执行 `append("SESSDATA=").append(cleanSess)`。只要用户按常规习惯从浏览器复制 `SESSDATA=xxx` 或 `Cookie: SESSDATA=xxx; bili_jct=yyy; DedeUserID=zzz`（桌面端支持），拼接结果就会变成 `SESSDATA=SESSDATA=xxx` 或 `SESSDATA=Cookie: SESSDATA=...`，导致上游 100% 返回「Cookie 无效或已过期」。
   - 即便凑巧包含 `buvid3=...; SESSDATA=xxx` 通过校验，第 385 行仍把**未解析的整段原始字符串**写入 `KEY_SESSDATA`，且丢弃提取出的 `bili_jct` 与 `DedeUserID`；同时输入框套了 `PasswordVisualTransformation()`（`L1113`），把前缀错误完全遮挡，用户无从排查。
3. **扫码轮询用 URL 解码后的 `data.url` 覆写 `Set-Cookie`，破坏 `%2C` 与 `+`（`LD-03`，P0，双端共享）**：
   - `crates/biliwave-core/src/bilibili/client.rs:1222-1244, 1147-1166`：`poll_qr_login` 先从权威的 `Set-Cookie` 响应头提取带 `%2C` 编码的 `SESSDATA`，随后**无条件**使用 `url::Url::parse(login_url).query_pairs()` 覆写同名键值——该 API 会把 `%2C` 解码为 `,`、把 `+` 解码为空格，导致部分账号登录即拿到损坏凭据；同时该方法既未发送 `buvid3`，也未在 `.json()` 前校验 HTTP 状态码（遇到 412/429/5xx 直接报 JSON 解析错）。
4. **扫码创建无反馈、手点刷新与自动轮询并发竞态、关闭弹窗吞取消异常（`LD-04`，P1）**：
   - `BiliWaveViewModel.kt:2654-2730`、`SettingsScreen.kt:612-620`：点击「扫码登录」后无 `qrCreateJob` 追踪与加载指示器，账户面板直接关闭无反馈；手动点「刷新状态」(`pollQrLogin`) 与 2 秒自动轮询 (`startQrAutoPolling`) 之间缺少互斥锁，并发请求 B 站一次性 `qrcode_key` 会直接导致第二次命中 `86038 EXPIRED`；`pollQrOnce` (`L2696`) 使用 `runCatching` 吞掉 `CancellationException`，关闭弹窗或重试时写入「网络波动...Job was cancelled」。
5. **Cookie 校验缺 `buvid3`/状态码且离线检测在真实 Rust 错误上失效（`LD-05`，P1，Core + Android）**：
   - `client.rs:1289-1315`、`UniffiCoreGateway.kt:374-383, 645-655`：`verify_cookie_login` 未带 `buvid3` 且未校验 HTTP 状态码，412 HTML 页直接变晦涩 JSON 错误；Rust `reqwest::Error` 的 `Display` 字符串形如 `"error sending request for url (...)"`，不包含 `"dns"/"connect"/"timeout"/"network"` 关键字，导致 `UniffiCoreGateway.isNetworkUnreachableMessage` 对真实离线场景几乎恒为 `false`。
6. **登录后不刷新发现页、切换账号残留旧凭据、缺少启动态会话校验 FFI（`LD-06`，P1，Android + FFI）**：
   - `BiliWaveViewModel.kt:2745-2756`、`UniffiCoreGateway.kt:323-393`、`crates/biliwave-ffi/src/lib.rs:886-950`：
     - (a) `submitCookieLogin` 成功后只刷新了收藏夹，**未刷新发现页**，此前因未登录风控而空屏的发现页继续卡死；
     - (b) 切号登录时若新会话不含 `bili_jct`/`DedeUserID`，不会删除 Android Keystore 中的旧账号键值（与桌面 `CD-07` 同源），且离线保存 Cookie 分支未清除旧 `settings.user`；
     - (c) FFI 未暴露 `refresh_auth_status_json(refresh: bool)`（对比桌面 `/api/auth/status?refresh=1`），Cookie 过期后客户端永久显示「已登录」且头像/昵称无法自愈（与 `CD-08` / `WA-18` 同源）。
7. **初始化或 Keystore 异常静默降级为演示模式，且凭据写入异步丢持久化（`LD-07`，P1）**：
   - `UniffiCoreGateway.kt:64-84`、`AndroidKeystoreCredentialStore.kt:162-172`：`initPaths` 将 `BiliWaveFfiCore(...)` 构造、`credentialStore.load(...)` 与 `setCredentials(...)` 包在同一个 `runCatching` 内，一旦 Keystore 读取异常便**静默回退到 `LocalDemoCoreGateway`**（提供假扫码与 4 首写死演示发现数据！）并泄漏已创建的原生 Tokio Runtime；此外 `SharedPreferencesEncryptedStorage` 使用异步 `.apply()` 而非 `.commit()`，登录后立杀进程易丢凭据。

### 2.2 安卓版发现页无法正常使用、无法刷新、无法正常获取（`LD-08` ~ `LD-14`）

发现页瘫痪是由 **底层 B 站风控拒收 → 共享 Core 静默吞错 → 安卓协程取消覆写 → 刷新/重试语义错乱** 四层叠加造成：

1. **伪造 UUID `buvid3` 与缺失风控指纹/请求头触发 `-352` / `-412`（`LD-08`，P0，双端共享）**：
   - `crates/biliwave-core/src/bilibili/client.rs:142-167, 1374-1409, 1433-1472`：发现页默认打开「精选 UP」（调 `/x/space/wbi/arc/search`），而 `Hi-Res` / `翻唱` / `歌单` / `搜索` 调 `/x/web-interface/wbi/search/type`。
   - 当前 `build_request_headers` 仅在本地随机拼装假 `buvid3=<uuid4>infoc`，**从未**通过 `GET /x/frontend/finger/spi` 拉取 B 站真实颁发的 `buvid3` (`b_3`) 与 `buvid4` (`b_4`)（或 `b_nut`）；`/x/space/wbi/arc/search` 缺失必须的 `dm_img_list` / `dm_img_str` / `dm_cover_img_str` / `dm_img_inter` / `platform=web` / `web_location` 参数；请求头也缺少标准 `Accept` / `Accept-Language`。在 Android 登录失败的无 Cookie 状态下，上述接口高频触发 `-352`（风控校验失败）或 `-412`（请求被拦截）。
   - **Verifier 契约冻结注意项（务必严守）**：初审曾提及 `crates/biliwave-core/src/wbi.rs:58-82` 使用 `python_quote_plus`（将空格编码为 `+` 而非 JS 端常见的 `%20`）。经独立核验，单测 `wbi::tests::sign_wbi_params_matches_contract_baseline_exactly` 已明确冻结与 `server.py:234-262` 的 100% 字节级一致。**严禁在未立 ADR 的情况下盲目修改 `wbi.rs` 的 `+` 编码逻辑**；应先落 SPI 真 `buvid3`/`buvid4` + 标准请求头 + `dm_*` 参数，若真机联调证实带空格关键词搜索仍因 `+` 触发 `-352`，再专门提交 ADR 并同步更新契约基线。
2. **Rust Core 全面吞错，将 `-352` / `-412` / 429 / 断网伪装成空列表 `Ok([])`（`LD-09`，P0，双端共享）**：
   - `client.rs:1405-1409, 1463-1469, 1522-1526, 1676-1682, 1825-1828`：`wbi_space_videos`、`wbi_search_music` 与 `for_you`（`/x/web-interface/region/feed/rcmd`）均**未检查 `payload["code"] != 0`**，风控报错体不含列表字段时直接回落 `vec![]`。
   - 更严重的是 `fetch_up_batches_concurrent` 使用 `.ok()?`、`search_music` 使用 `.unwrap_or_default()`，把 HTTP 412/429 与网络异常全部静默丢弃。Android 端收到合法的 `Ok([])`，界面只冷冰冰显示「暂无推荐音乐」或「未找到匹配结果」，没有任何错误原因或登录引导。
3. **Kotlin `runCatching` 系统性吞掉 `CancellationException`，取消旧请求反过来覆写新请求（`LD-10`，P0）**：
   - `BiliWaveViewModel.kt:2142-2207, 2240-2332, 2348-2454, 692-702, 1833-1848`：`refreshDiscover`、`loadMoreDiscover`、`runSearchFor`、`loadMoreSearch`、`refreshFavorites`、`selectFavFolder`、`loadMoreFavItems` 全部采用 `job?.cancel()` + `runCatching { gateway... }` 模式。
   - 因 Rust FFI 在 `Dispatchers.IO` 阻塞于 `runtime.block_on`，旧协程被取消后在恢复点抛出 `JobCancellationException`，被 `runCatching` 捕获，紧接着把 `isLoading* = false` 和 `discoverError = "StandaloneCoroutine was cancelled"` 写进 `_uiState`，**直接覆写刚启动的新请求状态**。冷启动 `refreshDiscover(silent = true)` 尚未返回时只要用户切频道或点刷新，页面立即报错/卡死。
4. **刷新 /「换一批」/ 下拉刷新全硬编码 `page = 1`，空态下拉指示器立即弹回（`LD-11`，P1）**：
   - `BiliWaveViewModel.kt:2142-2172`、`DiscoverScreen.kt:345, 1033-1036, 1071`：与桌面端（`web/app.js:3844` 点击「换一批」递增 `recPage + 1`）不同，Android 顶栏刷新、频道栏「换一批」与 `PullToRefreshBox` 三者全部调用硬编码 `page = 1` 的 `refreshDiscover()`，导致无论怎么点都永远返回同一页内容；同时 `PullToRefreshBox(isRefreshing = isLoading && items.isNotEmpty())` 在列表为空或错误态强行令 `isRefreshing = false`，下拉后刷新圈瞬间弹回，用户体感为「无法下拉刷新」。
5. **切换频道失败残留旧列表，且内联「重试」误调 `onLoadMore`（`LD-12`，P1）**：
   - `BiliWaveViewModel.kt:2123-2140, 388-395`、`DiscoverScreen.kt:1191-1215`：`selectDiscoverMode` / `selectUpFilter` / `selectUpSortOrder` 切换时不清空旧 `discoverItems`，新频道首屏失败时屏幕上残留上一频道的旧条目，而底部的错误条「重试」按钮却绑定了 `onLoadMore`（去拉新频道第 2 页并拼在旧频道条目后面！）；且冷启动静默拉取失败后，用户切到「发现」Tab 时不会自动触发重试。
6. **收藏夹分页丢弃 `has_more`（`LD-13`，P2）与「为你推荐」150s 串行阻塞（`LD-14`，P2）**：
   - `biliwave-ffi/src/lib.rs:1111-1118` 丢弃了 `FavItemsPage.has_more`，Android 仅靠 `size >= 20` 猜测是否还有下一页，只要某页含 ≥1 个失效视频（`attr == 9`）被过滤成 19 条，翻页立即提前截断。
   - `client.rs:1673-1735` 的 `for_you` 模式最多串行执行 4 轮 30s 超时的 `region/feed/rcmd` + 1 次 WBI 回退（最坏阻塞约 150s），由于 Kotlin 无法中断 Rust `runtime.block_on`，同时锁死刷新按钮并占满 `BiliWaveFfiCore` 仅有的 4 个 Tokio Worker 线程之一。

### 2.3 安卓版 UI 为何在 v2.5.0 后仍显得不好看、不统一（6 大代码实证症结）

v2.5.0（参见 [2026-12-23-android-ui-unification-and-audit-plan.md](2026-12-23-android-ui-unification-and-audit-plan.md)）修复了 18 项技术 Bug 并抽离了 `BiliWavePrimitives.kt`，但界面在质感与一致性上依然明显落后于桌面端，代码层面存在 **6 大结构性症结**：

1. **无真实模糊的「伪毛玻璃」导致暗色发灰浑浊、浅色缺乏层次（`AU-12`）**：
   - 桌面端 `web/style.css:131` 依托浏览器原生 `backdrop-filter: blur(28px) saturate(165%)` 叠加 `#08080b` 黑曜石画布与 `#fa2d48` 亮绯红强调色实现高级感。
   - Android 端（`Color.kt:11-26`）在 Compose 缺乏低成本全局高斯模糊的前提下，照搬低透明白底（如 `GlassFillStrongDark = 0x2EFFFFFF`、`CollectionFillDark = 0x14FFFFFF`、`CollectionFillLight = 0xB8FFFFFF`）铺在冷海军蓝（`#0D111C`）和淡蓝（`#F3F7FD`）背景上：暗色模式 `BiliWaveToastBanner` 82% 透明导致底层滚动文字/封面直接透出，彻底不可读；浅色模式卡片与画布融在一起，只能靠生硬描边勉强区分，缺乏层次。
2. **发现页像密集表格而非音乐发现流**：
   - `DiscoverScreen.kt:1536` 把 B 站 **16:9 视频封面** 硬生生裁切为 `50dp × 50dp` 的小方块，与曲库单曲行完全雷同，裁掉了封面文字和视觉重心。
   - 打开首页仍连叠 **4 层控制条**（顶栏 → 3 项分段 → 频道胶囊 + 试听 + 换一批 → UP 胶囊 + 排序），并存 **3 个冗余刷新入口**（顶栏刷新、频道栏换一批、下拉刷新），加载中仅显示孤立转圈而非骨架屏（`DiscoverLoadingItem:1443`）。
3. **4 个核心列表存在 4 套互不兼容的曲目行规格**：
   - 曲库（`LibraryScreen:1545`）：`50dp` 封面 + `titleMedium` + `bodySmall` + `MoreVert(40dp)`；
   - 发现（`DiscoverScreen:1536`）：`50dp` 封面 + `titleMedium` + `bodyMedium` + `Add(38dp)` + `MoreVert(38dp)`；
   - 歌单（`PlaylistsScreen:548`）：`44dp` 封面 + `bodyLarge` + `bodySmall` + `MoreVert(36dp)`；
   - 播放队列（`PlayerComponents:1557`）：`38dp` 封面 + `bodyMedium` + `labelMedium` + `MoreVert(32dp)` + `Close(36dp)`；
   - 同时圆角值在 `8/10/11/12/14/16/18/20dp` 间随意漂移，原生 `AlertDialog` 混用 `Button` 与 `TextButton`，`ModalBottomSheet` 样式各自为政。
4. **底部导航与悬浮壳层过重、全屏播放页主次倒置（`AU-10`、`AU-21`）**：
   - 浮动 `MiniPlayerBar`（`RoundedCornerShape(18.dp)` 且底边进度条左右各 18dp 被圆角裁切）叠加 80dp `NavigationBar` 常驻占去约 150dp 高度；搜索弹出软键盘时二者还被 `adjustResize` 顶在输入法上方，结果区被压扁至约 180dp。
   - `FullNowPlayingSheet`（`PlayerComponents:790`）为了给歌词卡腾地，把专辑封面缩成左侧 `82dp` 缩略图——即便歌曲「暂无歌词」，屏幕 55% 区域仍是一块巨大的空白卡片。
5. **语义配色混搭且多处未达 WCAG AA 对比度（`AU-12`）**：
   - 粉底 `activeHighlightFill` 上直接放亮青字 `accentCyan`（出现在 `DiscoverScreen:1580`、`PlayerComponents:859, 1239` 的「精选 UP / 加入曲库 / 回到当前句」等处），色彩冲撞；
   - 浅色模式下 `BiliPinkLightMode` 叠 `activeHighlightFill`（4.1:1）、`LightTextMuted` 叠 `FrostSurfaceVariant`（4.0:1）、白图标叠 `BiliPink`（`#FB7299`，2.85:1）均低于 WCAG AA 4.5:1 标准。
6. **排版标尺残缺与壁纸动态取色半成品（`AU-18`、`AU-19`）**：
   - `Type.kt:8-39` 仅配置了 6/15 个 Material 3 字体槽位，其余 9 档回退默认未校准尺寸，各页散落大量硬编码 `fontSize = 10/11/12/18.sp`，且时间与计数未开启等宽数字 `tnum` 导致秒数跳动；
   - `Theme.kt:188-216` 开启「壁纸动态取色」时仅替换了 3 个强调色，`screenGradient`、`playerGradient`、`navBarContainer` 依然写死粉紫背景（`#FDF5F8` / `#1D132B`），与绿色/琥珀色壁纸按钮格格不入。

---

## 三、安卓全端 UI 统一与体验重塑设计规范（"BiliWave Tactile Depth"）

**品牌对齐方向**：与桌面端黑曜石深色画布 + 温暖珊瑚绯红（`#FA2D48` / `#E11D48`）品牌气质同源，但遵循 Android Material 3 原生 **Tonal Layering（不透明/高不透明色阶分层 + `0.75dp` 极细发丝边 + 克制微投影）**，彻底淘汰无模糊伪毛玻璃。

### 3.1 色彩令牌体系与实测对比度（WCAG AA ≥ 4.5:1）

| 令牌名 | 暗色模式（Obsidian Neutral） | 浅色模式（Porcelain Crisp） | 角色定义与实测对比度 |
| :--- | :--- | :--- | :--- |
| `bgCanvas` | `#0B0C10` | `#F6F7FA` | 应用根画布（中性黑曜炭 / 温润瓷白，告别冷海军蓝） |
| `surfaceBase` | `#13151C` | `#FFFFFF` | 主卡片（合集卡、歌单卡、设置分组卡）、底部抽屉底面 |
| `surfaceElevated` | `#1C1F29` | `#FFFFFF`（+ `2dp` 柔和投影） | 悬浮壳层（MiniPlayer、多选底栏、弹窗、搜索栏） |
| `surfaceFloating` | `#232734`（96% alpha） | `#181A20`（94% alpha）或 `#FFFFFF`（+ `8dp` 投影） | Toast 提示胶囊（高对比近不透明，杜绝底文透字） |
| `surfaceSubtle` | `#1A1D26` | `#EDF0F6` | 未选中筛选胶囊、搜索框填充、图标按钮底槽 |
| `borderHairline` | `rgba(255,255,255, 0.08)` | `rgba(15,23,42, 0.08)` | `0.75dp` 卡片发丝边与模块顶线 |
| `borderSubtle` | `rgba(255,255,255, 0.05)` | `rgba(15,23,42, 0.05)` | 列表项细分割线 |
| `brandPrimary` | `#FF4D6D` | `#D81B52` | 主强调色、激活 Tab、在播标题（`#FFFFFF` 叠 `#D81B52` = **5.4:1 AA**） |
| `brandPrimaryFill` | `#E11D48` | `#D81B52` | 实心主按钮 / 播放 FAB（配 `#FFFFFF` 图标 = **4.7:1 / 5.4:1 AA**） |
| `brandSoftContainer` | `#2D141E`（实心色阶） | `#FCE7EE` | 选中胶囊、在播行高亮底、品牌微标（`#FF6B86` 叠 `#2D141E` = **6.1:1**；`#A8123F` 叠 `#FCE7EE` = **7.1:1**） |
| `onBrandSoft` | `#FF7590` | `#A8123F` | `brandSoftContainer` 内部文字与图标（**严禁在此容器内放青色文字**） |
| `accentInfo` | `#38BDF8` | `#0369A1` | 次级信息 / 断点续播强调（`#38BDF8` 叠 `#13151C` = **9.3:1**；`#0369A1` 叠 `#FFFFFF` = **5.9:1**） |
| `infoSoftContainer` | `#0F2736` | `#E0F2FE` | 「精选 UP」/ 信息徽标 / 续播胶囊（`#56CCF2` 叠 `#0F2736` = **8.1:1**；`#075985` 叠 `#E0F2FE` = **6.6:1**） |
| `accentSuccess` | `#34D399` | `#047857` | 已离线缓存对勾、在线状态点（`#047857` 叠 `#FFFFFF` = **5.5:1**） |
| `accentWarning` | `#F59E0B` | `#B45309` | 队列/歌单左滑移出背景与警告提示 |
| `accentError` | `#F87171` | `#DC2626` | 危险操作与错误边框 |
| `textPrimary` | `#F4F6FA` | `#111827` | 页面标题、曲目名（暗色 **16.8:1** / 浅色 **17.7:1**） |
| `textSecondary` | `#A1AABF` | `#4B5563` | 歌手、时长、说明文案（暗色 **7.8:1** / 浅色 **7.5:1**） |
| `textMuted` | `#7A8499` | `#64748B` | 辅助角标、分组标题（叠 `#13151C` = **5.0:1** / 叠 `#FFFFFF` = **4.7:1**，均达 AA） |

- **Android 12+ 壁纸动态取色（Dynamic Color）推导规则**：当用户启用动态取色时，统一映射 `bgCanvas = colorScheme.surface`、`surfaceBase = colorScheme.surfaceContainerLow`、`surfaceElevated = colorScheme.surfaceContainerHigh`、`brandPrimary = colorScheme.primary`、`brandSoftContainer = colorScheme.primaryContainer`、`onBrandSoft = colorScheme.onPrimaryContainer`，并由 `colorScheme.background`/`surfaceContainer*`/`primary` 动态推导 `screenGradient`、`playerGradient` 与 `navBarContainer`，彻底清除硬编码粉紫底色。

### 3.2 完整排版标尺（11 档 `BiliWaveTypography` + `tnum`）

| 槽位 | 字号 / 行高 | 字重 | 字距 | 适用场景 |
| :--- | :--- | :--- | :--- | :--- |
| `headlineMedium` | `26sp / 32sp` | `Bold (700)` | `-0.4sp` | 4 个主 Tab 页大标题（发现 / 曲库 / 歌单 / 设置） |
| `titleLarge` | `20sp / 26sp` | `SemiBold (600)` | `-0.2sp` | 全屏播放页曲目标题、弹窗与抽屉主标题 |
| `titleMedium` | `15.5sp / 21sp` | `SemiBold (600)` | `0sp` | 合集头卡、歌单头卡、发现精选横滑卡标题 |
| `titleSmall` | `14.5sp / 20sp` | `Medium (500)` | `0sp` | **全端统一曲目行标题**（曲库 / 发现 / 歌单 / 播放队列） |
| `bodyLarge` | `15sp / 22sp` | `Normal (400)` | `0sp` | 设置项主标题、抽屉操作行、歌词临近句 |
| `bodyMedium` | `13.5sp / 19sp` | `Normal (400)` | `0sp` | 空态说明、弹窗正文 |
| `bodySmall` | `12.5sp / 17sp` | `Normal (400)` | `0sp` | **全端统一曲目行元数据**（`歌手 · 03:45`）、设置副标题 |
| `labelLarge` | `13.5sp / 18sp` | `SemiBold (600)` | `0.1sp` | 分段切换标签、主按钮文案、Toast 操作按钮 |
| `labelMedium` | `12sp / 16sp` | `Medium (500)` | `0.1sp` | 筛选胶囊、分组小标题、数量微标 |
| `labelSmall` | `11sp / 14sp` | `Medium (500)` | `0.2sp` | 微型角标（`Hi-Res`、`P01`、`播放中`）、播放工具栏标签 |
| `numericLabel`（工具样式） | `12sp / 16sp` | `Medium` + `fontFeatureSettings = "tnum"` | `0sp` | 播放进度时间、时长、定时倒计时、播放量与计数 |

### 3.3 间距网格、圆角标尺、光影与触控底线

- **严格 4dp 网格**：全部 4 个主页面与底部抽屉统一采用 `16.dp` 水平安全边距。
- **4 档圆角 + 全圆（禁用散落的 `10/11/14/18/20dp`）**：
  - `Radius.Xs = 8.dp`：微角标、`P01` 标签、播放队列紧凑封面（`40dp`）。
  - `Radius.Sm = 12.dp`：标准曲目行封面（`48dp`）、发现页 16:10 缩略图（`76 × 48dp`）、在播行高亮底、文本输入框。
  - `Radius.Md = 16.dp`：容器卡片（`CollectionCard`、`PlaylistCard`、`SettingsGroup`、`MiniPlayerBar`、`BatchBar`、`HeroMediaCard`）。
  - `Radius.Lg = 24.dp`：`ModalBottomSheet` 顶角、`AlertDialog`、全屏播放页大封面（`260–300dp`）。
  - `Radius.Full = 999.dp`：筛选胶囊、分段切换器、播放 FAB、Toast 胶囊。
- **光影层次**：
  - **暗色模式**：以中性色阶步进（`#0B0C10` → `#13151C` → `#1C1F29`）+ `0.75.dp` `borderHairline` 建立层次，普通卡片 `0dp` 投影，仅悬浮 `Toast` / `MiniPlayer` 给 `6dp` 投影。
  - **浅色模式**：`#FFFFFF` 卡片铺于 `#F6F7FA` 画布 + `0.75.dp` `borderHairline` + 柔和 `1.5.dp` 环境投影（`spotColor = #140F172A`）。
- **触控底线**：所有可点图标与胶囊（含搜索历史关闭叉、队列调序键、歌单展开工具键、歌词偏移键）必须保证 `≥ 44.dp`（优先 `48.dp`）点击热区，即便视觉图标仅为 `18–20.dp`。

### 3.4 11 类统一组件规范（`BiliWaveComponents`）

1. **`BiliWaveTopBar`**：`12.dp` 顶距、`52.dp` 单行高度，`headlineMedium` 粗体大标题 + 可选轻量计数胶囊 + 右侧最多 2–3 个 `48dp` 图标按钮；禁止多行解释副标题。
2. **`BiliWaveSegmentedControl`**：`40.dp` 胶囊滑槽（`surfaceSubtle`，内边距 `3.dp`）+ 选中滑块（浅色 `surfaceBase` 配轻投影 / 暗色 `surfaceElevated`），同时用于「发现子分页」与「设置外观主题」切换，外观 100% 统一。
3. **`BiliWaveFilterChip`**：`34.dp` 全圆胶囊，选中态 `brandSoftContainer` + `onBrandSoft`（主筛选可用 `brandPrimaryFill` + 白字），未选态 `surfaceSubtle` + `textSecondary`。
4. **`BiliWaveSearchBar`**：`46.dp` 填充搜索条（`Radius.Md`、`surfaceSubtle`，常态无框、聚焦 `1.5dp brandPrimary` 描边），含前置搜索图标、清除键及非空态快捷「搜索」胶囊。
5. **`BiliWaveTrackRow`（唯一标准曲目行，覆盖曲库 / 歌单 / 播放队列）**：
   - 行高 `64.dp`，`Radius.Sm` 容器（在播或选中为 `brandSoftContainer`，常态透明），内边距 `horizontal = 8.dp, vertical = 8.dp`。
   - 左侧 `48.dp` 方形 `ArtworkThumb(Radius.Sm)`（`0.5dp` 内发丝边，在播态叠动态音律柱）；播放队列用 `40.dp`（`Radius.Xs`）紧凑变体。
   - 中间主标题（`titleSmall` 单行，在播态 `brandPrimary`）+ 元数据行（`bodySmall` + `tnum` 时长 + `13dp` 绿勾已缓存标识）。
   - 右侧可选 `16dp` 收藏心标 + `44dp` `MoreVert` 按钮。
6. **`BiliWaveMediaCard`（发现页专属 16:10 视觉体系）**：
   - **精选横滑卡（Featured Horizontal Rail）**：宽 `210.dp`，`16:10` 封面配底部暗角渐变 + 右下角时长胶囊（`04:29`）+ 悬浮圆播放键，下方 2 行 `titleSmall` 标题 + 1 行 `bodySmall` UP 主与播放量。
   - **发现列表行（`BiliWaveMediaRow`）**：采用 **`76.dp × 48.dp`（`16:10`）** 缩略图（`Radius.Sm`）配右下角半透明时长微标，彻底取代被裁坏的 50dp 方图；2 行 `titleSmall` 标题 + 1 行元数据 + 可选 `infoSoftContainer` 标签 + 右侧 `44dp` `+`/`✓`/局部 `16dp` 加载圈 + `44dp` `⋮`。
7. **`BiliWaveCollectionCard` / `PlaylistCard`**：`surfaceBase`（`Radius.Md` + `0.75dp borderHairline`），叠层封面（`52dp`）+ 集数/曲数角标 + `titleMedium` + 1 行元数据（含断点细进度条）+ 右侧 `40dp` 圆形播放键与 `40dp` 展开箭头。
8. **`BiliWaveBottomChrome`（统一底部播放条与导航栏）**：
   - `MiniPlayerBar`：`58.dp` 高、`surfaceElevated` 不透明悬浮卡（`Radius.Md`、`horizontal = 12.dp`、`bottom = 6.dp`、`4dp` 投影），底边 `2.dp` 进度条内缩 `padding(horizontal = 14.dp)`，绝不再被圆角裁切；保留防误触点击/左右切歌/上滑展开手势。
   - `NavigationBar`：`64.dp` 内容高 + `navigationBarsPadding`，`surfaceBase` 98% 不透明 + 顶部 `0.75dp` 发丝线，选中图标 `brandPrimary` 配 `brandSoftContainer` 胶囊指示器。
   - **软键盘联动**：监听 `WindowInsets.isImeVisible`，输入法弹出时平滑隐藏 `NavigationBar`（并收起/隐藏 `MiniPlayerBar`），将完整视口还给搜索结果；API 29+ 关闭 `window.isNavigationBarContrastEnforced`。
9. **`BiliWaveFullPlayer`（封面优先 + 歌词双视图全屏播放器）**：
   - 背景为基于当前封面主色（回退 `brandPrimary`）的柔光径向渐变，暗色叠加 `#0B0C10`、浅色叠加瓷白柔 tint。
   - 顶栏：收起箭头 + 居中队列来源胶囊 + 收藏心标。
   - **双视图切换（轻点封面或顶部分段）**：
     - **默认「封面」视图**：居中 `260–300.dp` 大封面（`Radius.Lg` + 柔光阴影，支持左右滑切歌）+ `titleLarge` 歌名 / 歌手 / 音质徽标 + **2 行实时滚动歌词预览条**（点击直达歌词视图）。
     - **「歌词」视图**：顶部 `52dp` 紧凑迷你头（封面/歌名/歌手）+ 全高平滑滚动双语歌词 + 紧凑 `-0.5s / 0.0s / +0.5s` 偏移胶囊 +「回到当前句」按钮（使用 `infoSoftContainer` 而非粉底）。
   - 进度条配 `tnum` 时间戳；主控区为「播放模式 / 上一首 / `64dp` `brandPrimaryFill` 实心播停 FAB / 下一首 / 播放队列」；底部为 5 等分免滚工具条（`倍速 / 定时 / 换词 / 裁剪 / 歌单`）；试听曲目隐藏/禁点无效自定义保存歌词项（`AU-09`）；加入语义边界防止 TalkBack 穿透底层主界面（`AU-21`）。
10. **`BiliWaveModalSheet` 与 `BiliWaveDialog`**：统一 `ModalBottomSheet`（`surfaceBase`、顶角 `24.dp`、居中 `36 × 4dp` 拖拽条）与 `AlertDialog`（`surfaceElevated`、`24.dp` 圆角、主操作恒用 `Button`、次操作恒用 `TextButton`）。
11. **`BiliWaveEmptyState` / `ErrorState` / `SkeletonLoader`**：新增呼吸态 Shimmer 骨架屏 `DiscoverSkeletonList`（横滑卡 + 5 条 `76 × 48dp` 占位行）与 `LibrarySkeletonList`，取代首屏干等转圈；统一错误态（明确展示原因 + 一键重试 / 去登录引导）。

### 3.5 五大页面逐页布局与交互蓝图

1. **发现页（`DiscoverScreen`）—— 从杂乱表格转向音乐杂志发现流**：
   - 顶栏 `BiliWaveTopBar("发现")`（右侧仅按子分页呈现单一情境操作：收藏夹显示「批量导入」，推荐/搜索保持干净，消除 3 重冗余刷新按钮）+ `BiliWaveSegmentedControl`（`推荐 | 收藏夹 | 搜索`）。
   - **推荐子页**：随列表滚动的单一紧凑频道行（`精选 UP / 为你推荐 / Hi-Res / 翻唱 / 歌单` + 紧凑 `▶ 试听` + 明确前进页码的 `换一批`）；在「精选 UP」下展示单行 UP 胶囊 + 行内 `管理` + `⇅ 最热/最新`；第 1 页首屏展示 **前 5 条 16:10 精选横滑卡（Featured Horizontal Rail）**，其下为 `76 × 48dp` `BiliWaveMediaRow` 列表（带在播音律指示与单条 `+` 加载态）；首屏加载展示 Shimmer 骨架屏，翻页错误展示内联重试脚标。
   - **收藏夹子页**：横滑文件夹卡片（名称 + 曲数 + 品牌激活边）+ 操作条（`▶ 试听全部` + `批量导入`）+ `16:10` 媒体行；批量模式贴底挂载 `BiliWaveBatchBar`（含「建同名歌单」开关与「导入选中 (N)」）并直接接线 `clearFavSelection()`（`AU-16`）。
   - **搜索子页**：统一 `BiliWaveSearchBar`（弹软键盘自动隐藏底栏）；空白态展示「最近搜索历史胶囊 + 快捷音乐风格/情绪标签」（如 `Hi-Res 现场`、`钢琴纯音乐`、`二次元燃曲`、`国风翻唱`、`爵士助眠`）；搜索结果态展示排序胶囊 + BV 链接探测卡 + `16:10` 媒体行。
2. **曲库页（`LibraryScreen`）—— 稳固标杆、统一原语与修补交互**：
   - 保留 `BiliWaveTopBar("曲库", count)`（`搜索 / + / ⋯`）+ 可折叠 `BiliWaveSearchBar` + 滚动筛选胶囊条（`全部 / 收藏 / 已缓存 / 合集` + `▶ 播放` + `🔀`）。
   - 曲目行升级为标准 `BiliWaveTrackRow`（`48dp` 封面、`titleSmall`、`bodySmall`、在播音律动效、`44dp` `MoreVert`）。
   - 合集头卡升级为 `BiliWaveCollectionCard`，修复倒序播放被忽略（`AU-14`），保留清晰断点细进度条。
3. **歌单页（`PlaylistsScreen`）—— 与曲库合集 100% 视觉同构**：
   - `BiliWaveTopBar("歌单", count)` + `+` 图标。
   - `PlaylistCard` 与 `BiliWaveCollectionCard` 共享几何尺寸、内边距、字体及右侧 `40dp` 播放 + 展开键。
   - 展开曲目行采用同一套 `BiliWaveTrackRow`（左侧缩进 `12.dp`），消除既有 `44dp`/`bodyLarge` 错位；列表键改用稳定 `track.id`（`AU-11`），展开工具条补齐 `44dp` 触控热区（`AU-20`）。
4. **设置页（`SettingsScreen`）—— 严守零黑话红线，质感拉齐**：
   - **100% 保留 `SettingsCopy` 一级零工程黑话文案与 3 分组心智结构（`播放与缓存 / 外观 / 数据与关于`）**，确保既有 `SettingsUxTest` 全量零修改通过。
   - 账号卡与分组容器升级为 `surfaceBase`（`Radius.Md` + `0.75dp` 发丝边 + 浅色微投影）；主题模式选择器由原生 `SingleChoiceSegmentedButtonRow` 替换为 `BiliWaveSegmentedControl`（`跟随系统 | 浅色 | 深色`），与发现页分段器完全一致。
   - 全部 4 个底部抽屉（`Account / CacheLimit / Backup / About`）统一接入 `BiliWaveModalSheet`。
5. **播放系统（`MiniPlayerBar`、`FullNowPlayingSheet`、`PlaybackQueueBottomSheet`）**：
   - `MiniPlayerBar`：高不透明 `surfaceElevated` 卡片 + 水平缩进 `2dp` 进度条 + 可靠点击/滑动手势。
   - `FullNowPlayingSheet`：默认封面优先（`280dp` 封面 + 2 行实时歌词预览）一键切换全屏歌词视图 + 试听歌词防护 + 语义焦点隔离。
   - `PlaybackQueueBottomSheet`：标准 `BiliWaveTrackRow`（`40dp` 紧凑版）+ `44dp` 排序/移除触控热区 + `BiliWaveModalSheet`。

---

## 四、全端历史遗留与隐藏缺陷总账（含安卓端与桌面端）

本总账完整覆盖全部 4 路审计的 **84 条已核验缺陷**，行号均经独立核验确认（已应用 `AU-04` 与 `CD-08` 两处校正行号）。

### 4.1 安卓登录、发现与 FFI/Core 协议层（`LD-01` ~ `LD-16`，共 16 条）

| ID | 级别 | 范围 | 精确源码位置 | 触发场景与现象 | 根因 | 修复方案 |
| :--- | :---: | :--- | :--- | :--- | :--- | :--- |
| **LD-01** | **P0** | Android | `SettingsScreen.kt:999-1047`; `AndroidManifest.xml:1-62` | 手机本机点扫码登录 →「打开授权链接」后跳浏览器被 B 站 H5 拒绝授权 | 直接发 `https://passport.bilibili.com/...` `ACTION_VIEW`；无 `bilibili://` 深链尝试、缺 `<queries>` 包可见性声明、缺「保存二维码到相册」 | 清单添加 `tv.danmaku.bili`/`com.bilibili.app.in`/`bilibili` `<queries>`；优先尝试 `bilibili://browser/?url=<encoded>` 回退浏览器；新增 `MediaStore` 保存二维码 PNG 到相册及引导文案 |
| **LD-02** | **P0** | Android | `UniffiCoreGateway.kt:361-394`; `SettingsScreen.kt:1099-1148` | 粘贴完整 `Cookie:` 或 `SESSDATA=...` 100% 报无效/过期；通过时也存坏串并丢字段 | `loginWithCookie` 无条件前置 `"SESSDATA="` 产生 `"SESSDATA=SESSDATA=..."`；`L385` 存原始 `cleanSess` 且未存提取的 `bili_jct`/`DedeUserID`；密码掩码隐藏前缀错误 | 解析并规范化完整 Cookie / `SESSDATA=...` 输入（复用 Rust 提取结果回传规范字段），仅持久化干净的 3 字段；UI 支持单框粘贴完整 Cookie 与明文切换 |
| **LD-03** | **P0** | Core 共享 | `crates/biliwave-core/src/bilibili/client.rs:1222-1244, 1147-1166` | 扫码确认后部分账号 `SESSDATA` 损坏或上游异常报晦涩 JSON 错 | `poll_qr_login` 先读 `Set-Cookie` 又用 URL 解码后的 `data.url` `query_pairs()` 无条件覆写（`%2C`→`,`、`+`→空格）；未查 HTTP 状态码且缺 `buvid3` | 以 `Set-Cookie` 为权威源，仅用 `data.url` 补缺（`.entry(k).or_insert(...)` 并保留原始编码）；补 HTTP 状态码校验与 `buvid3` |
| **LD-04** | **P1** | Android | `BiliWaveViewModel.kt:2654-2730`; `SettingsScreen.kt:612-620` | 连点「扫码登录」无反馈；手点「刷新状态」与自动轮询并发导致 `86038 EXPIRED`；关弹窗报错 | 缺 `qrCreateJob` 与创建加载态；`pollQrLogin` 与 `startQrAutoPolling` 无并发锁竞态一次性 `qrcode_key`；`pollQrOnce` 用 `runCatching` 吞 `CancellationException` | 追踪 `qrCreateJob` + `isCreatingQr`；加原子/布尔 `qrPollInFlight` 互斥锁；`CancellationException` 显式重抛 |
| **LD-05** | **P1** | Core / Android | `crates/biliwave-core/src/bilibili/client.rs:1289-1315`; `UniffiCoreGateway.kt:374-383, 645-655` | 遇 412 风控或断网时 Cookie 登录错误分类完全失效 | `verify_cookie_login` 缺 `buvid3` 且未查 HTTP 状态码；`reqwest::Error` `Display` 仅含 `"error sending request for url"`，不命中 `isNetworkUnreachableMessage` | 补 `buvid3` 与 HTTP 状态码处理；在 `CoreError::upstream` 中按 `err.is_timeout()`/`err.is_connect()` 输出结构化网络标签供 Kotlin 准确识别 |
| **LD-06** | **P1** | Android / FFI | `BiliWaveViewModel.kt:2745-2756`; `UniffiCoreGateway.kt:323-393`; `crates/biliwave-ffi/src/lib.rs:886-950` | (a) Cookie 登录后发现页不刷新；(b) 切号残留旧 Keystore 字段/旧用户；(c) Cookie 过期重启永不自愈 | (a) `submitCookieLogin` 未调 `refreshDiscover`；(b) 缺失字段未从 Keystore 删除且离线分支未清 `settings.user`；(c) FFI 缺 `refresh_auth_status_json` | 登录后触发 `refreshDiscover(silent = true)`；登录时清理缺席旧键与离线旧 `user`；新增 `refresh_auth_status_json(refresh: bool)` 并重编双 `.so` 与绑定 |
| **LD-07** | **P1** | Android | `UniffiCoreGateway.kt:64-84`; `AndroidKeystoreCredentialStore.kt:162-172` | Keystore 或原生初始化异常时静默变成假数据 Demo App；登录后立杀进程丢凭据 | `initPaths` 将原生构造与凭据加载合在一个 `runCatching` 中，报错即回退 `LocalDemoCoreGateway` 并泄漏 Tokio Runtime；持久化用异步 `.apply()` | 拆离原生库构造与凭据加载（Keystore 报错绝不降级 Demo）；生产环境 `.so` 失败显式进 `CoreInitState.Error`（保留 Demo 仅限 JVM 单测）；凭据写改 `.commit()` |
| **LD-08** | **P0** | Core 共享 | `crates/biliwave-core/src/bilibili/client.rs:142-167, 1374-1409, 1433-1472`; `wbi.rs:58-82` | 发现页（精选 UP / Hi-Res / 翻唱 / 歌单）与搜索频繁遭 B 站 `-352`/`-412` 拒收 | 假造本地 UUID `buvid3`，从未拉取 `/x/frontend/finger/spi` 的真实 `buvid3`/`buvid4`；`/x/space/wbi/arc/search` 缺 `dm_img_*`/`platform=web`/`web_location`；缺 `Accept`/`Accept-Language` 头 | 在 `BiliClient` 增加懒加载缓存 `/x/frontend/finger/spi` 的真实 `buvid3`/`buvid4` 并注入 Cookie；补齐标准请求头与 `dm_*` 参数；**保留 `wbi.rs` `python_quote_plus` 契约不动**（详见 2.2 节注意项） |
| **LD-09** | **P0** | Core 共享 | `crates/biliwave-core/src/bilibili/client.rs:1405-1409, 1463-1469, 1522-1526, 1676-1682, 1825-1828` | B 站返回 `-352`/`-412`/`-799`/429 或网络失败时，发现页和搜索静默显示空态 | `wbi_space_videos`、`wbi_search_music`、`region/feed/rcmd` 均未检 `payload["code"] != 0`；`fetch_up_batches_concurrent` 用 `.ok()?`、`search_music` 用 `.unwrap_or_default()` 吞光异常 | 显式校验 `code != 0` 返回带错误码与登录建议的 `CoreError::upstream`；并发聚合全部失败且结果为空时向上传播首错而非 `Ok([])` |
| **LD-10** | **P0** | Android | `BiliWaveViewModel.kt:2142-2207, 2240-2332, 2348-2454, 692-702, 1833-1848` | 在请求进行中刷新、切发现频道、切排序或输入新搜索词立即闪报错「StandaloneCoroutine was cancelled」并卡死 | `job?.cancel()` 后 `runCatching` 捕获阻塞 FFI 抛出的 `JobCancellationException`，把旧请求的错误和 `isLoading=false` 覆写到新请求状态 | 封装 `runCatchingNonCancellation` 重抛 `CancellationException`，并引入单调递增代际号（`discoverRequestId` / `searchRequestId` / `favRequestId`）丢弃过期回包 |
| **LD-11** | **P1** | Android | `BiliWaveViewModel.kt:2142-2172`; `DiscoverScreen.kt:345, 1033-1036, 1071` | 点「换一批」或下拉刷新永远返回同一批内容；空态下拉刷新圈瞬间弹回 | 三处刷新入口全调硬编码 `page = 1` 的 `refreshDiscover()`；`PullToRefreshBox` 的 `isRefreshing = isLoading && items.isNotEmpty()` 在空态恒为 `false` | 区分「换一批」（递增 `discoverPage + 1`，空页回绕）与「刷新」（重置 `page = 1` 或推进批次）；修正空态 `isRefreshing = isLoading` 并允许中断重拉 |
| **LD-12** | **P1** | Android | `BiliWaveViewModel.kt:2123-2140, 388-395`; `DiscoverScreen.kt:1191-1215` | 切频道/UP 失败后残留旧列表，点「重试」反而把新频道第 2 页拼到旧列表下；切回发现 Tab 不自愈 | 切换模式未清 `discoverItems`；内联错误条「重试」误绑 `onLoadMore`；`selectTab(DISCOVER)` 在空态报错时不自动重试 | 切频道/UP/排序即清空列表并归零 `discoverPage = 1`；区分首屏错（重试调 `onRefresh`）与翻页错（调 `onLoadMore`）；切回空态发现 Tab 自动重试 |
| **LD-13** | **P2** | FFI / Android | `crates/biliwave-ffi/src/lib.rs:1111-1118`; `BiliWaveViewModel.kt:2367, 2408, 2441` | 收藏夹单页含失效视频（`attr == 9`）被过滤至 <20 条时分页提前终止 | `get_favorite_items_json` 丢弃 `FavItemsPage.has_more`，Android 靠 `size >= 20` 盲猜 | 新增 `get_favorite_items_v2_json` 返回 `{ items, hasMore }`（或扩展结构）并在 Android 消费真实 `hasMore` |
| **LD-14** | **P2** | Core / FFI | `crates/biliwave-core/src/bilibili/client.rs:1673-1735`; `crates/biliwave-ffi/src/lib.rs:1199-1205` | 弱网下「为你推荐」最多阻塞 150s，锁死刷新与 Tokio 线程池 | `for_you` 串行执行最多 4 轮 30s `get_json` + 1 轮 WBI 回退，Kotlin 取消无法终止 `runtime.block_on` | 缩短 `region/feed/rcmd` 单轮超时至 10s，首轮遇风控/错误即早停；配合 ViewModel 代际门控避免重复并发 |
| **LD-15** | **P2** | Android / 打包 | `Models.kt:330-336`; `android/app/proguard-rules.pro:26-46` | Release R8 混淆将 `QrLoginStatus` 改名为 `l0`，存在序列化脆弱风险 | `QrLoginStatus` 未标 `@Serializable` 且未在 ProGuard 显式保留 | 添加 `@Serializable` 注解并在 `proguard-rules.pro` 增补 `-keep enum com.biliwave.android.core.QrLoginStatus { *; }` |
| **LD-16** | **P2** | FFI / 打包 | `android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libbiliwave_ffi.so`; `Cargo.toml:12` | v2.5.0 APK 关于页后端版本仍显示 `biliwave-core 2.4.0` | 双架构 `.so` 停留在 v2.4.0 编译产物，版本升级与脚本未校验 `.so` 新鲜度 | 每次改动 Core/FFI 或升版必同步重编双架构 `.so`，并在 `check_versions.ps1` / `build_android.ps1` 加入版本串核验 |

### 4.2 安卓播放、缓存、更新与 UI/生命周期（`AU-01` ~ `AU-23`，共 23 条）

| ID | 级别 | 领域 | 精确源码位置 | 现象 | 根因 | 修复方案 |
| :--- | :---: | :--- | :--- | :--- | :--- | :--- |
| **AU-01** | **P0** | 播放 / 定时 | `PlaybackController.kt:225-294`（L234-245 vs L274-289） | 「播完本首」定时关闭先切到下一首再暂停，随即清掉自己的提示且误增未播下一首的 `playCount` | `onMediaItemTransition` 设置 `statusNotice` 后继续落入 `if (mediaId != prevTrackId)` 分支，覆写 `statusNotice = null` 并调用 `patchTrack(incrementPlayCount = true)` | 引入 `val stoppedBySleepTimer` 标记；为真时保留定时关闭提示并跳过 `incrementPlayCount` |
| **AU-02** | **P0** | 播放 / 缓存 | `MediaCacheManager.kt:153-157, 171-190, 211-220`; `PlaybackController.kt:1528-1536` | 只播 2 秒就切歌的曲目被标为 100%「离线已缓存」（`✓`），离线播放中途失败 | `computeStats()` 将任意 `keyBytes > 0L` 加入 `_cachedKeys`，`isTrackCached()` 直接短路命中，绕过了 `isKeyCachedOnDisk()` 的 `cachedBytes >= contentLength` 完整校验 | 将 `_cachedKeys`（仅收 `contentLength > 0 && keyBytes >= contentLength`）与磁盘占用统计 `cachedBytes`/`cachedCount` 分离 |
| **AU-03** | **P1** | 播放 / 服务 | `BiliWavePlaybackService.kt:153-198` | `order_once`（`REPEAT_MODE_OFF`）下在锁屏/蓝牙点下一首/上一首仍循环回绕 | `QueueAwareForwardingPlayer` 的 `seekToNextMediaItem`/`seekToPreviousMediaItem` 未检查 `repeatMode != Player.REPEAT_MODE_OFF` | `REPEAT_MODE_OFF` 下末首「下一首」保持停止/空操作、首曲「上一首」归零 `0L`，同步更新 `getAvailableCommands`/`isCommandAvailable` |
| **AU-04** | **P1** | 播放 / 裁剪 | `PlaybackController.kt:604-610` *(核验校正)*, `1625-1633, 1677`; `BiliWaveViewModel.kt:1728-1748` | 在播曲目编辑「掐头去尾」后进度条与歌词整体偏移且新 `trimEnd` 不生效 | `onTrackUpdated()` 仅改内存 `queue`，未更新 ExoPlayer 运行中的 `MediaItem.ClippingConfiguration` | `onTrackUpdated()` 检测到 `trimStart`/`trimEnd` 变化时调用 `controller.replaceMediaItem(idx, buildMediaItem(track))` 并对当前曲无缝重定位 |
| **AU-05** | **P1** | 播放 / 恢复 | `PlaybackController.kt:1203-1330`; `BiliHttpDataSourceFactory.kt:225-336` | 发现页试听转正入库后遇 CDN 403/410 无法恢复，且从未尝试 `ResolvedStream.backupUrls` | `promotePreviewTrack()` 后 ExoPlayer 仍持 `biliwave://preview/{bvid}/{cid}`，恢复逻辑却按规范 `trackId` 写注册表；数据源未遍历 `backupUrls` | 恢复时同步刷新/映射 `canonicalTrackIdToMediaId[trackId]`（或替换为 `biliwave://track/{id}`），并在报致命错前顺序尝试 `backupUrls` |
| **AU-06** | **P1** | 播放 / 断点 | `BiliWaveViewModel.kt:290-313`; `PlaybackController.kt:1671-1676` | 暂停有声书/合集/长音频时最后 ≤5s 进度从未强制落盘 | `startProgressLoop()` 仅在 `st.isPlaying == true` 时发射 `_progressState`，导致 ViewModel 内 `pausedNow` 成为死代码 | 独立收集 `state.map { it.currentTrack?.id to it.isPlaying }.distinctUntilChanged()`，在暂停、切歌与 `ProcessLifecycleOwner` `ON_STOP` 时强制 `force = true` 刷盘 |
| **AU-07** | **P1** | 播放 / 状态 | `PlaybackController.kt:287-291, 381-420, 1586-1589` | (a)「最多播放」排序需重启才更新；(b) 随机模式下重连后台服务后关随机无法还原原队列顺序 | (a) `PlaybackController` 调 `gateway.patchTrack` 增 `playCount` 未通知 `ViewModel` 更新内存列表；(b) `PersistedPlaybackSnapshot` 未持久化 `originalItems` | 向 ViewModel 发送 `playCount` 增量事件实时同步；在 `PersistedPlaybackSnapshot` 持久化 `originalQueueIds` |
| **AU-08** | **P1** | 播放 / 性能 | `BiliHttpDataSourceFactory.kt:234-237, 276-330, 357-360, 394-420` | 每次关闭数据源（含发现试听）均在加载线程同步全盘扫描缓存；快速切歌易被 `runBlocking` 卡住 | `openedOnline = !isDirectLocal` 含试听且在 `close()` 同步调 `refreshStats()`；`resolveDataSpec()` 内 `runBlocking` 无超时与取消映射 | 改为 `!isDirectLocal && !isPreview && cacheManager.isAutoCacheEnabled()` 并在 IO 线程防抖刷统计；加 `withTimeout(15_000L)` 并将取消映射为 `InterruptedIOException` |
| **AU-09** | **P1** | 歌词 / 试听 | `PlayerComponents.kt:837-844, 1750`; `BiliWaveViewModel.kt:1805-1869` | 试听发现曲目时「换词/保存/刷新」失败或写下孤儿 `preview_*` 歌词文件 | 歌词编辑方法直接把 `preview_*` ID 传给正式曲目 FFI 接口，未校验 `track.isPreview` | 全屏播放页对试听曲目隐藏/禁用自定义保存（或提示先入库）；刷新路由到 `gateway.getPreviewLyrics()` |
| **AU-10** | **P1** | UI / 软键盘 | `BiliWaveApp.kt:238-289, 412-417`; `MainActivity.kt:35, 51-67`; `AndroidManifest.xml:26` | 搜词弹键盘把底栏+MiniPlayer 顶到输入法上方压扁结果；API 29+ 浅色导航栏发灰；大字号下 Toast 压 MiniPlayer | `adjustResize` 下 `bottomBar` 未随 IME 隐藏；缺 `isNavigationBarContrastEnforced = false`；Toast 偏移硬编码 | `WindowInsets.isImeVisible` 为真时隐藏底栏与 MiniPlayer；API 29+ 关闭导航栏强制对比遮罩；按实测底栏高度动态算 Toast 避让 |
| **AU-11** | **P1** | UI / 手势 | `BiliWaveApp.kt:123-128, 282-289`; `DiscoverScreen.kt:991-1110, 1245-1275`; `PlaylistsScreen.kt:480` | 列表左滑、横滑胶囊与 `HorizontalPager` 三方手势冲突；增删项后滑出态错位 | `HorizontalPager(userScrollEnabled = true)` 与子组件抢横向手势；`LazyColumn` 键含 `index` | 设为 `HorizontalPager(userScrollEnabled = false)`（与主流音乐 App 一致，由底部导航切换）；移除列表键中的 `index` |
| **AU-12** | **P1** | UI / 对比度 | `Color.kt:11-46`; `Theme.kt:46-95`; `ToastBanner.kt:211-213`; `PlayerComponents.kt:200, 914` | 暗色 Toast 82% 透明底文透字不可读；浅色多处低于 AA 4.5:1；粉底配青字冲撞 | 无模糊低透明叠加与误用 `activeHighlightFill` 承载青色文案 | 落地第三章 "BiliWave Tactile Depth" 高不透明分层色阶、独立 `brandSoftContainer`/`infoSoftContainer` 与 AA 达标配色 |
| **AU-13** | **P1** | 更新 / 安全 | `UpdateManager.kt:132-141, 329-333`; `BiliWaveViewModel.kt:2830-2879`; `BiliWaveApp.kt:398-406` | (a) x86_64/32位设备硬下 arm64 APK 装不上；(b) 缺 SHA-256 静默跳过校验（同 `CD-02`）；(c) 关弹窗后后台偷下并突弹安装器 | 硬编码 `TARGET_ANDROID_ARM64`；`if (expectedSha.isNotEmpty())` 放行空校验；关闭抽屉未管理在途下载任务 | 校验 `"arm64-v8a" in Build.SUPPORTED_ABIS`（否则导流浏览器发布页）；缺失 SHA-256 Fail-Closed；关闭抽屉时取消任务或显式展示后台进度 |
| **AU-14** | **P2** | UI / 合集 | `LibraryScreen.kt:701, 732`; `BiliWaveViewModel.kt:1290-1296` | 合集切为「倒序」后点卡片快捷播放或「继续播放」仍按 P1→Pn 播放 | `playCollection()` 在 `startTrack == null` 时硬编码 `reversed = false` | 读取 `collection.key in _uiState.value.reversedCollectionKeys` 决定新起播顺序 |
| **AU-15** | **P2** | UI / 发现 | `DiscoverScreen.kt:1592-1600`; `BiliWaveViewModel.kt:907-958` | 发现行点 `+` 无加载反馈，连点触发重复解析弹窗 | 缺单条在途状态 `importingDiscoverKeys` 与按钮 loading 态 | 记录 `importingDiscoverKeys`，按钮展示 `16dp` 进度圈并忽略重复点击 |
| **AU-16** | **P2** | UI / 批量 | `DiscoverScreen.kt:412-415`; `BiliWaveViewModel.kt:2477` | 收藏夹批量模式「取消全选」循环发 N 次状态更新，`clearFavSelection()` 成死代码 | 回调循环调 `onToggleFavItemSelected` | 直接绑定 `viewModel::clearFavSelection` |
| **AU-17** | **P2** | UI / 旋转态 | `LibraryScreen.kt:241-258, 2341-2361`; `PlaylistsScreen.kt:162-177`; `DiscoverScreen.kt:238-241`; `PlayerComponents.kt:648` | 旋转屏幕导致导入弹窗重置自定义标题/勾选；重命名/裁剪等弹窗状态不一致关闭 | `LaunchedEffect(state.resolvedCandidates)` 旋转重触发；弹窗显隐与输入值混用 `remember`/`rememberSaveable` | 用单调 `resolveSessionId` 触发重置、`selectedIndices` 可保存；统一弹窗目标 ID 为 `rememberSaveable` |
| **AU-18** | **P2** | UI / 动态色 | `Theme.kt:188-216` | 开启壁纸动态取色后背景渐变/导航栏仍呈固定粉紫 | `BiliWaveTheme` 仅覆写 3 个强调色，未同步派生渐变与容器底色 | 按 3.1 节规则由 `colorScheme` 派生全部背景、渐变与表面容器 |
| **AU-19** | **P2** | UI / 排版 | `Type.kt:8-39`; `PlayerComponents.kt:1012, 1194, 2064`; `LibraryScreen.kt:1666` | 9/15 个 M3 字阶未校准、散落硬编码字号、进度时间横向抖动 | `BiliWaveTypography` 定义不全且缺 `tnum` | 落地 3.2 节 11 档完整 `BiliWaveTypography` + `numericLabel`（`tnum`） |
| **AU-20** | **P2** | UI / 触控 | `BiliWavePrimitives.kt:207`; `DiscoverScreen.kt:956`; `PlaylistsScreen.kt:412-468`; `PlayerComponents.kt:1621, 2053` | 多处按钮热区仅 `28–36dp`，低于 48dp 无障碍触控底线 | 视觉尺寸与点击容器尺寸直接耦合 | 统一施加 `44–48dp` 最小交互热区包裹视觉图标 |
| **AU-21** | **P2** | UI / 播放器 | `PlayerComponents.kt:190-204, 323-336, 698-790, 914` | MiniPlayer 进度条两端被圆角裁切；全屏播放封面缩成 `82dp` 空荡荡；TalkBack 可穿透全屏浮层 | 进度条贴全宽底边；缺少封面/歌词双视图；浮层缺语义隔离 | 进度条左右缩进 `14–16dp`；全屏播放改封面优先 + 歌词双视图；浮层加 `semantics { isTraversalGroup = true }` 与模态阻断 |
| **AU-22** | **P3** | 播放 / 精度 | `PlaybackController.kt:1165` | 调整歌词偏移因浮点截断出现 `0.1999999 → 0.1` 跳变 | `((offset + delta) * 10.0).toInt() / 10.0` 向零截断 | 改为 `.roundToInt() / 10.0` |
| **AU-23** | **P3** | UI / 清理 | `Theme.kt:225-269`; `UpdateManager.kt:329-333`; `SettingsScreen.kt:200`; `PlayerComponents.kt:2076` | 残留废弃 `GlassCard`；欧区语言环境下 `String.format` 输出逗号小数 | v2.5.0 重构遗留与未指定 `Locale.US` | 删除死代码 `GlassCard`；数字格式化统一传 `Locale.US` |

### 4.3 共享 Rust Core、桌面本地服务与 Tauri 壳层（`CD-01` ~ `CD-17`，共 17 条）

| ID | 级别 | 模块 | 精确源码位置 | 触发场景与影响 | 根因 | 修复方案 |
| :--- | :---: | :--- | :--- | :--- | :--- | :--- |
| **CD-01** | **P0** | Tauri + Server | `crates/biliwave-server/src/state.rs:116, 288-323`; `desktop/src-tauri/src/dpapi.rs:125-146, 198-215` | 便携版拷到另一台电脑/用户，或 `credentials.dpapi.json` 单条损坏 → **桌面端永久启动崩溃打不开** | `DpapiCredentialStore::open` 未预检解密；`migrate_legacy_credentials` 调 `credentials.load()?` 遇 `NTE_BAD_KEY_STATE` 直接冒泡到 `setup_application` 导致 `process::exit(1)` | 捕获 `CoreError::Credential(_)`：将 `credentials.dpapi.json` 备份为 `.corrupt.<ts>`，清空不可解密键与 `settings.user`，以未登录态正常启动 |
| **CD-02** | **P0** | Core + Tauri | `crates/biliwave-core/src/update.rs:446-485, 505-520, 656-678`; `desktop/src-tauri/src/lib.rs:124-291` | (a) `SHA256SUMS.txt` 拉取失败即**跳过校验直接安装**；(b) XSS 可调 IPC 执行 `%TEMP%\BiliWave-Update\` 内任意 `.exe`；(c) 下载无读超时与非原子改名；(d) 未校验 `release.html_url` | `check_latest_release` 吞掉校验和错误回 `None`；`download_app_update` 轻信前端传入 URL/hash；`launch_windows_update` 启动前不复检 SHA-256；下载端缺 `read_timeout` 且先删后改名 | Rust 侧缓存权威 `UpdateCheckResult`；可执行更新强制 SHA-256（Fail-Closed）；下载目录移至 `%LOCALAPPDATA%\BiliWave\updates`；`spawn()` 前复检 SHA-256；校验 `release.html_url`；加 `read_timeout(30s)` 与 `replace_file_atomic` |
| **CD-03** | **P1** | Server | `crates/biliwave-server/src/handlers/extras.rs:48-175`; `crates/biliwave-server/src/handlers/media.rs:394-406, 906-945`; `state.rs:138-149` | `/api/cover/{id}` 触发任意域名 HTTP SSRF 与 DNS 重绑定 TOCTOU；`ytdlp` `directUrl` 可直连 `127.0.0.1`/`169.254.169.254` | `/api/cover/{id}` 传 `require_hdslb_allowlist = false`；先 `lookup_host` 再由 `reqwest` 二次解析（TOCTOU）；`is_forbidden_ip` 漏 `0.0.0.0/8`、`192.0.0.0/24`、`198.18.0.0/15`、`240.0.0.0/4` 及 IPv6 NAT64/兼容/保留段；`ytdlp` 直链零校验 | 接入自定义 `reqwest::dns::Resolve` 在连接时锁死并校验完整禁连 IP 段（消除 TOCTOU）；`/api/cover/{id}` 与 `ytdlp` `directUrl` 强制 HTTPS + 逐跳重定向校验 |
| **CD-04** | **P1** | Core | `crates/biliwave-core/src/cache.rs:47-55, 147-168, 225-235, 342-370`; `lyrics.rs:584-592`; `handlers/lyrics.rs:60-85` | Windows 下含冒号 `:` 的 `track_id`/`cache_key`/`bvid`（如 `C:evil`、`foo:ads`）逃逸缓存目录读写任意文件 | `is_safe_cache_key` 未禁 `:`，Windows `Path::join("C:evil.m4a")` 会被 `Component::Prefix` 替换为盘符路径并允许 NTFS ADS | 收紧 `is_safe_cache_key` 仅允许 ASCII `[A-Za-z0-9_.-]`，拒绝 `:`、Windows 保留设备名（`CON`/`NUL` 等）、尾点/空格，并断言单一 `Component::Normal` |
| **CD-05** | **P1** | Core + Server | `crates/biliwave-core/src/library.rs:829-872, 929-943`; `handlers/library.rs:595-605, 655-668`; `handlers/media.rs:881-893` | 杀毒/备份短暂锁文件或损坏 `library.json` 静默启动空曲库，任何只读/无变更接口随即**用空曲库覆写磁盘原文件** | `load_or_init` 将非 `NotFound` I/O 错一律判损坏；`is_degraded_from_corrupt()` 未透出；`delete_track`/`clean_names`/`stream` 在确认变更前就调 `document_mut()` 置脏 | 瞬态 I/O 错重试（失败则阻断启动不进空库）；在 `/api/health` 与 `/api/library` 暴露 `degradedFromCorrupt` 并禁止静默空文档覆写；确认有变更后再调 `document_mut()` |
| **CD-06** | **P1** | Server | `crates/biliwave-server/src/handlers/library.rs:715-750`; `handlers/extras.rs:297-370` | `PATCH /api/settings` 可设 `ytDlpPath` 为任意 `.exe`（含 `\\attacker\share\evil.exe`），调 `/api/resolve` 即执行 | `PATCH /api/settings` 未校验 `ytDlpPath`；`validate_ytdlp_executable` 仅查 `.exe` 后缀未禁 UNC 与非 `yt-dlp` 文件名；`resolve_via_ytdlp` URL 前缺 `--` | 写入与执行双重校验：仅允许本地非 UNC 绝对路径且主文件名为 `yt-dlp`（或仅经原生文件选择器设置）；参数 URL 前补 `"--"` |
| **CD-07** | **P1** | Server + Core | `crates/biliwave-server/src/state.rs:224-247`; `handlers/auth.rs:84-90, 175-182`; `client.rs:228-246, 307-323` | 切换 B 站账号时若新凭据不含 `bili_jct`/`DedeUserID`，混入上一账号残留字段（同 `LD-06(b)`） | `save_login_credentials` 与 `apply_to_settings` 仅在非空时覆写，未删除旧键 | 每次登录原子替换全套 3 字段，新会话缺席的 `bili_jct`/`DedeUserID` 显式删除置空 |
| **CD-08** | **P1** | Core + Server | `crates/biliwave-core/src/bilibili/client.rs:1344-1369` *(核验校正)*; `handlers/auth.rs:22-46` | Cookie 过期时 `GET /api/auth/status?refresh=1` 连发 2 次 `/nav` 请求且不清除 `settings.user`，下次又误报已登录 | `refresh && has_cookie` 得 `Ok(None)` 后 `user` 仍为 `None`，紧接着的 `if has_cookie && user.is_none()` 再打一次 `/nav`；`settings.user` 从未置 `None` | 合并为单一 `if has_cookie && (refresh || user.is_none())`；`/nav` 返回 `Ok(None)` 时立即清空 `settings.user`（仅瞬态 `Err` 保留缓存） |
| **CD-09** | **P1** | Tauri | `desktop/src-tauri/src/dpapi.rs:151-189, 217-238` | 磁盘满/只读导致凭据写盘失败后内存与磁盘永久分叉；临时文件名缺 UUID | `save()`/`delete()` 先原地修改 `guard` 再写盘；`persist_atomic` 用 `.{pid}.tmp` + 普通 `fs::rename` 缺 `MOVEFILE_WRITE_THROUGH` | 克隆 `BTreeMap` 暂存变更，经 `biliwave_core::write_file_atomic` 落盘成功后再提交 `*guard = staged` |
| **CD-10** | **P1** | Server | `crates/biliwave-server/src/handlers/library.rs:739-747, 801-804`; `state.rs:404-537` | 清缓存/改上限/删曲目与后台下载竞态触发 Windows 删除挂起锁、阻塞 Tokio 线程或遗留孤儿 `.m4a` | `cache_clear` 在异步线程同步删文件且不取消下载；`patch_settings` 持 `LibraryStore` 锁跑磁盘淘汰且缺 `enforce_lock`；下载完改名前不复检曲目存在且缺 RAII Drop 保护 | 引入可取消下载代际令牌；`clear_audio_cache`/`enforce_cache_limit` 放 `spawn_blocking` + `enforce_lock` 且置于 `LibraryStore` 锁外；提交前复检曲目存在并改用 `replace_file_atomic` + RAII 清理 `active` |
| **CD-11** | **P2** | Server | `crates/biliwave-server/src/handlers/media.rs:740-762` | 大会员播已缓存 `.m4a` 时提前删旧缓存，上游失败报 502 且原缓存丢失 | 尚未拉通 `.hires.m4a` 就无条件 `remove_file(&cached_path)` | 保留旧 `.m4a` 直至 `.hires.m4a` 原子落盘后再清理低档副本 |
| **CD-12** | **P2** | Core | `crates/biliwave-core/src/library.rs:107-118, 313-322, 1353-1356, 1538-1580` | (a) 清空 `priorityUps` 重启复活默认 2 位 UP；(b) `patch_settings` 未规范 `playMode` 且直写明文凭据；(c) `addTrackId: ""` 进歌单；(d) 越界本地路径误报已缓存 | `deserialize_priority_ups` 把显式 `[]` 当空；未调 `playMode` 归一化；未校验非空 ID；`is_cached` 未经 `resolve_managed_local_path` | 仅字段缺失/`null` 时回填默认 UP；统一归一化 `playMode`；拒空 `add_track_id`；`is_cached` 走托管路径校验；序列化时剥离凭据 |
| **CD-13** | **P2** | Tauri | `desktop/src-tauri/src/lib.rs:403-475` | 便携版（`portable.flag`）把 WebView2 数据漏写 `%LOCALAPPDATA%`、窗口状态漏写 `%APPDATA%`；发布包回退 CWD `./web` | 便携模式未设 `WebviewWindowBuilder::data_directory(...)` 与定向 `window-state`；内嵌模式留有 CWD 回退 | 便携模式定向 `data_dir/webview2` 与窗口状态路径；内嵌 Tauri 模式禁用 CWD `./web` 回退 |
| **CD-14** | **P2** | Core + Server | `crates/biliwave-core/src/lyrics.rs:148-151, 183-196, 240-296, 1419-1482, 1647-1657`; `handlers/lyrics.rs:60-95` | (a) 歌词偏移归零 `0.0` 不生效；(b) 4 位小数 LRC 丢行；(c) 含空格空行 SRT 粘连错序；(d) 试听歌词在磁盘无限泄漏 `preview_*.json` | `cached_offset` 误判 `offset != 0.0`；正则限 `\d{1,3}`；SRT 未容空白行与排序；`get_preview_lyrics` 写盘无淘汰 | `Some(offset)` 直接返回；LRC 小数正则扩至 `\d+`；SRT 按 `\r?\n[ \t]*\r?\n+` 切分并排序；试听与自定义查询跳过歌词写盘 |
| **CD-15** | **P2** | Server + Tauri | `crates/biliwave-server/src/security.rs:130-189`; `desktop/src-tauri/tauri.conf.json:12`; `handlers/media.rs:694-712`; `handlers/library.rs:541-552` | (a) 媒体 URL `?token=` 暴露主 `SessionToken`（偏离 ADR-003）；(b) CSP 允许 `'unsafe-inline'`（同 `WA-07`）；(c) 本地文件存在性探测（404 vs 403）；(d) 多文件上传倒序且回滚留脏 | 接受主令牌作查询参数；CSP 过宽；先 `is_file()` 后越界检查；`tracks.insert(0, ...)` 循环倒序 | 改短效 HMAC 作用域媒体令牌（或仅 HttpOnly Cookie）；移去 `'unsafe-inline'`；先验 `resolve_managed_local_path` 再查存在；`upload_local` 用 `splice(0..0, ...)` 并在失败时复位 `dirty` |
| **CD-16** | **P2** | Server + Core | `handlers/media.rs:187-190, 381-443, 881-893`; `client.rs:649-655, 1138-1174, 1219-1228`; `util.rs:248-280`; `bilibili.rs:631-638` | 主 CDN 404 不切备链；`HEAD /api/cover` 下载全量图；临时清晰度覆写默认 `track.quality`；短链展开下载整页 HTML；登录接口未检 HTTP 状态码；Windows 原子改名无共享冲突重试；1 条 `view_point` 与简介章节混排乱序 | 状态白名单漏 `404`；未区分 HEAD；未判显式 query 参数；未用 `Policy::none()`；未检状态码；缺 `ERROR_SHARING_VIOLATION` 重试；用 `extend` 而非替换 | 补 `404` 切备链；`HEAD` 仅回元数据；显式画质参数不写回曲库；短链改 `Policy::none()` 读 `Location`；检 HTTP 状态码；Windows 原子改名加 3×25ms 重试；章节回退改为替换并排序 |
| **CD-17** | **P3** | Tauri + Core + Server | `desktop/src-tauri/src/tray.rs:86-112, 267-276, 384-409`; `lib.rs:277-286`; `client.rs:142-164`; `library.rs:1543`; `media.rs:50` | 废弃 `persist_close_to_tray_to_library` 绕锁写库；更新器先拉起 NSIS 再关闭主进程（潜在文件锁）；Cookie 含 CR/LF 破坏请求头；`volume` 未限幅；大写 `Range: BYTES=` 被忽略 | 遗留辅助函数未删；`launch_windows_update` 先 `spawn` 后 `shutdown_sync()`；未剥离控制字符；缺 clamp；大小写敏感前缀 | 删除直写辅助函数；先完成 `shutdown_sync()` 再拉起安装器；剥离 Cookie 控制字符；`volume` 限幅 `0.0..=1.0`；`bytes=` 忽略大小写匹配 |

### 4.4 桌面 Web 前端、构建脚本与 CI/发版流水线（`WA-01` ~ `WA-28`，共 28 条）

| ID | 级别 | 领域 | 精确源码位置 | 触发场景与现象 | 根因 | 修复方案 |
| :--- | :---: | :--- | :--- | :--- | :--- | :--- |
| **WA-01** | **P1** | Web 逻辑 | `web/app.js:3197, 5680-5738` | 行内重命名曲目未按 Enter/Esc 就切换侧边栏视图/歌单/排序，整个 `#trackList` 永久冻结直至刷新 | `switchView` 未清 `state.renamingTrackId` 且输入框无失焦取消；`renderStage` 命中 `if (state.renamingTrackId) return` | `switchView` 与输入框 `blur` 自动取消重命名，或在目标行脱离 DOM 时清空 `renamingTrackId` |
| **WA-02** | **P1** | Web 逻辑 | `web/app.js:4501-4536, 4706-4723` | 暂停状态下从播放队列移除当前曲目再点播放，报 `"The element has no supported sources"` | `removeQueueIndex` 清空 `audio.src` 后仅赋 `currentTrackId` 未加载流；`togglePlayPause` 直接调 `audio.play()` | `togglePlayPause` 检测 `!audio.getAttribute("src")` 或 `readyState === 0` 时委托 `playQueueIndex(state.currentIndex)` |
| **WA-03** | **P1** | Web 逻辑 | `web/app.js:2269-2314, 2572, 2745, 2762, 7027-7045` | 含合集的视图中多选、Shift 连选、「仅合集」全选/取消勾选框不显示或错位 | `updateSelectionUI` 忽略 `.collection-row`/`.collection-part-row`；按钮未触发合集重渲染；分集筛选传错未筛选列表；全选未对齐 `getVisibleTracksForPlayback()` | 同步更新 `.col-check` 三态与分集勾选状态，使用 CSS `.selectable` 控制显隐；传 `visibleMembers` 给连选；对齐 `getVisibleTracksForPlayback()` |
| **WA-04** | **P1** | Web 逻辑 | `web/app.js:1916-1959, 4927-4940` | 章节合集（`isChapter: true`）或倒序多 P 合集播完自动切集与断点续播失效 | `advanceCollectionProgressForCurrent` 仅按 `page` 排序；`trimEnd` 自动切集未调推进函数；进度按整段视频时长算而非章节裁剪区间 | 使用 `sortCollectionMembers(..., reverse)`；`trimEnd` 切集前调用推进函数；章节进度按 `getTrackClipRange` 计算 |
| **WA-05** | **P1** | Web 逻辑 | `web/app.js:3806-3867, 5559-5610, 6674` | 快速切换发现分页/UP、连点「换一批」、切搜索排序或切收藏夹发生旧响应覆写新界面或跳过页码 | 缺少单调请求序号与 `recLoading` 防重入；请求失败后页码已永久自增 | 增加 `recSeq`/`searchSeq`/`favSeq` 丢弃过期回包，加 `recLoading` 守卫，仅成功后提交新页码 |
| **WA-06** | **P1** | Web 逻辑 | `web/app.js:1504` | 全局为随机/单曲循环时播合集（自动护航为 `order_once`），中途收藏/删/导任一曲目把播放模式重置回随机 | `loadLibrary` 仅保留 `playlistModeOverrideActive`，漏判 `collectionModeOverrideActive` | 改为判断 `state.playlistModeOverrideActive || state.collectionModeOverrideActive` |
| **WA-07** | **P1** | Web 安全 | `web/app.js:3246, 6604, 1804, 2521, 2824, 3236, 3400, 3737`; `web/js/core.js:31`; `desktop/src-tauri/tauri.conf.json:12` | 导入畸形 `bvid`/`coverProxy` 或受污染扫码 SVG 在 Tauri WebView2 下触发 DOM XSS 并通过 `withGlobalTauri` 提权 | 多处 `innerHTML` 未转义 `t.bvid`/`mediaUrl(...)`、`res.svg` 直接塞入 `innerHTML`、`escapeHtml` 未转义单引号 `'`、CSP 允许 `script-src 'self' 'unsafe-inline'` | 全量补齐 `escapeHtml()` 并转义 `'` 为 `&#39;`；扫码 SVG 改用 `<img src="data:image/svg+xml;...">` 或 `DOMParser` 清洗；CSP 移除 `'unsafe-inline'` |
| **WA-08** | **P1** | Web 逻辑 | `web/app.js:337, 737`; `crates/biliwave-server/src/handlers/media.rs` | 桌面端选择「最多播放」排序永远无效果 | 桌面前端与本地服务均从未递增 `playCount`，所有曲目恒为 `0` | 曲目开播成功时通过 `PATCH /api/tracks/{id}`（或服务端首次 `0-` Range 命中）递增一次 `playCount` |
| **WA-09** | **P1** | Web UI | `web/style.css:4, 2076, 3054` | Windows WebView2 打开曲库排序下拉框 `#librarySortSelect` 呈现浅灰底白字看不清 | `.sort-select` 覆写半透明底色且缺失 `color-scheme: dark` 与 `select option` 深色背景 | `:root` 增加 `color-scheme: dark;`，显式声明 `select.glass-select option { background: #1c1c26; color: #fff; }` |
| **WA-10** | **P1** | Web UI | `web/style.css:990, 1245, 1344, 1420, 3098, 3349` | 多选底栏 `.batch-action-bar`（`z:45`）压在沉浸播放页（`z:30`）、底栏浮层（`z:40`）之上；`<=1040px` 宽时盖住侧边栏 | 层叠上下文 `z-index` 越级且 `max-width: 1040px` 误设 `left: 0`（侧边栏仍宽 `204px`） | `body.sheet-open` 时隐藏多选栏（或降 `z-index: 25`）；`<=1040px` 设 `left: 204px`（`<=960px` 设 `194px`） |
| **WA-11** | **P1** | 脚本 / CI | `scripts/build_android.ps1:19-23, 79-111`; `.github/workflows/release.yml:153-159` | Debug 构建默认仅编 `arm64-v8a` 却打包双 ABI，导致模拟器吃旧 `x86_64` `.so`；全程不校验/重生成 `biliwave_ffi.kt` | `$Abis` 默认单架构且脚本/流水线无 `uniffi-bindgen` 校验 | Debug 默认 `@("arm64-v8a", "x86_64")`；核验所有打包 ABI 为最新产物并加入 UniFFI 绑定漂移校验 |
| **WA-12** | **P1** | 脚本 / CI | `.github/workflows/release.yml:5-14, 242-256` | 手动 `workflow_dispatch` 传 `inputs.tag` 发版时「Publish GitHub Release」**永远被跳过**；缺 `apksigner` 静默放行 | `push.tags` 已注释仅剩手动触发（在 `refs/heads/main`），而发布步骤条件写死 `startsWith(github.ref, 'refs/tags/v')` | 发布条件改为 `startsWith(github.ref, 'refs/tags/v') || inputs.tag != ''`（或显式 `publish` 开关）；缺失 `apksigner` 直接失败阻断 |
| **WA-13** | **P1** | 脚本 / CI | `.github/workflows/ci.yml:15-70` | 破坏桌面合集逻辑的 PR 能全绿通过 CI | `ci.yml` 仅跑 `node --check` 语法检查，从未执行 `tests/web/test_library_collections.mjs` | 在 `hygiene-and-versions` 作业中加入 `node --test tests/web/test_library_collections.mjs`（及后续队列/弹窗单测） |
| **WA-14** | **P2** | Web 逻辑 | `web/app.js:4277-4310` | 播放合集内曲目时点「定位当前播放」误报「不在当前视图中」 | `locateCurrentTrack()` 未查 `.collection-part-row` 也未展开折叠父合集 | 自动展开所属父合集并补齐 `.collection-part-row[data-tid="..."]` 选择器 |
| **WA-15** | **P2** | Web 逻辑 | `web/app.js:3452-3465` | 随机模式拖拽播放队列调序永久覆写 `originalQueue`；队列有重复曲目时一次拖走多条 | Drop 回调无条件覆写 `originalQueue`；`reorderItemsByDrop` 按 `track.id` 而非队列下标定位 | 仅非 `shuffle` 同步 `originalQueue`；改为按 `fromIndex`/`toIndex` 调序 |
| **WA-16** | **P2** | Web 逻辑 | `web/app.js:2554` | 搜词命中自动展开的合集无法手动点箭头折叠 | `expanded = ... || !!unit.autoExpand` 恒真 | 新增 `collapsedCollections` 手动折叠覆写集，搜词变化时清空 |
| **WA-17** | **P2** | Web 逻辑 | `web/app.js:2679-2690` | 大合集（≥15P）内部筛选框输入中文/日文拼音组合被打断 | `oninput` 每次击键整页 `renderStage()` 重建 `<input>` | 仅局部刷新 `.col-part-list`（或等待 `compositionend`） |
| **WA-18** | **P2** | Web 逻辑 | `web/app.js:6510-6530, 6592-6640` | Cookie 过期后桌面端仍显示旧用户信息；扫码轮询网络出错静默吞掉无提示 | 从未调 `GET /api/auth/status?refresh=1`；`startQrLogin` 空 `catch` 吞错 | 启动后/打开登录框后台调 `auth/status?refresh=1`；累计连续轮询失败次数并给出状态反馈 |
| **WA-19** | **P2** | Web 逻辑 | `web/app.js:5958-5995, 6004-6030, 6995` | 「补齐分 P」点全选勾选已禁用项；在「收藏/已缓存」视图导入新歌起播错歌 | `rpSelectAll` 未过滤 `:not(:disabled)`；导入后当前视图查不到新歌落回 `list[0]` | 过滤 `:not(:disabled)`；新歌不在当前视图时切至 `all` 或直接播放 `data.added` |
| **WA-20** | **P2** | Web 逻辑 | `web/app.js:2493, 2904, 2911, 2931` | 重命名/删除大合集发 N 条并发写盘请求且重命名用阻塞式 `window.prompt()` | `Promise.all` 并发打爆原子写且异常未统一刷新；原生 `prompt` 破坏暗色体验 | 改用 `BiliWaveModals` 异步输入弹窗；串行/分批执行并在 `finally` 调 `loadLibrary()` |
| **WA-21** | **P2** | Web 逻辑 | `web/app.js:1931` | 单曲 ≥600s 每 5s 写 `localStorage` `track:${id}` 却从未读取续播也不随删除清理 | 死写无读无清导致 `localStorage` 无限膨胀 | 要么接入单曲续播与删曲清理，要么限定仅合集记录断点 |
| **WA-22** | **P2** | Web 逻辑 | `web/app.js:2613, 2764, 5063-5078, 5481-5489, 7571-7572` | 方向键/MediaSession 快进越出裁剪区间；在合集行按上下方向键误调音量 | 缺 `e.preventDefault()`；跳转未钳位 `getTrackClipRange`；合集行未接方向键导航 | 补 `preventDefault()`、全部跳转钳位裁剪边界并统一 `.collection-head`/`.collection-part-row` 键盘导航 |
| **WA-23** | **P2** | Web 逻辑 | `web/app.js:2849, 4573, 4706-4710, 6098, 6790-6797` | 空队列起播顺序与合集视图不符；断流重试丢倍速；保存设置失败静默吞错 | 多处误用 `getVisibleTracks()`；重试漏设 `playbackRate`；`saveSettings` 空 `.catch` | 统一 `getVisibleTracksForPlayback()`；重试与 `loadedmetadata` 恢复倍速；保存失败回滚并提示 |
| **WA-24** | **P2** | Web UI | `web/app.js:7904-7910`; `desktop/src-tauri/src/tray.rs:412-423` | 首次关闭窗口缩入托盘的提示 Toast 用户永远看不到 | `tray.rs` 先隐藏窗口再发事件，2.4s Toast 播在不可见 WebView 中 | 改由 Rust 发原生托盘气球通知，或延迟至窗口再次可见时补显 |
| **WA-25** | **P2** | Web UI | `web/app.js:6295-6315, 6367-6375, 7924-7944`; `web/js/modals.js:35-66` | Esc 关不掉整理菜单；拖入文件窗外取消遮罩卡死；弹窗内 Tab 焦点逸出背景 | `closeAllPopovers` 漏 `#libraryTidyMenu`；`dragCounter` 失同步；`BiliWaveModals` 缺焦点陷阱 | 纳入 `#libraryTidyMenu`；`window.blur`/Esc/点击遮罩复位 `dragCounter`；弹窗加 Tab 焦点循环 |
| **WA-26** | **P2** | 脚本 / CI | `scripts/build_windows.ps1:82, 101-120`; `scripts/verify_windows.ps1:435-440` | 按 `AGENTS.md` 配共享 `CARGO_TARGET_DIR` 后打包/验收脚本找不到产物或打进旧包 | 脚本仅查默认 `target/release` 未读 `$env:CARGO_TARGET_DIR`；用 `npm install` 而非 `npm ci` | 优先检索 `$env:CARGO_TARGET_DIR\release`（及 `\bundle\nsis`）；构建改 `npm ci` |
| **WA-27** | **P3** | Web UI | `web/index.html:868`; `scripts/bump_version.ps1`; `scripts/check_versions.ps1` | 后端未就绪时打开关于弹窗显示过时的 `v2.0.1` | HTML 硬编码旧版本号且未纳入版本脚本校验 | 占位改 `--` 或纳入 `bump_version.ps1`/`check_versions.ps1` |
| **WA-28** | **P3** | Web 逻辑 | `web/app.js:6998-7003`; `web/js/core.js:124` | 在发现页敲快捷搜索框无效重绘整页；`window.__TAURI__.opener.openUrl` 在零构建前端恒为 `undefined` | `debouncedLocalSearchRender` 未排除 `recommend`；缺 guest JS 绑定 | 排除 `state.view === "recommend"`；改用 `getTauriInvoke()("plugin:opener|open_url", ...)` 或简化回退路径 |

- **桌面 IPC 与测试覆盖补充核查**：
  - `desktop/src-tauri/src/lib.rs` 全部 10 个 Tauri Command 与 3 个试听 HTTP 路由参数字段已核验 `camelCase` 对齐；差异集中在 `biliwave://tray-minimized-first-time`（`WA-24`）、`GET /api/auth/status` 未调用（`WA-18`）、`playCount` 零递增（`WA-08`）与 `opener.openUrl` 不可用（`WA-28`）。
  - 测试缺口：① `ci.yml` 未跑 `tests/web/test_library_collections.mjs`（`WA-13`）；② 已暴露的纯函数引擎 `__BILIWAVE_QUEUE_ENGINE__`、`BiliWaveModals`、`BiliWaveCore` 尚无单测；③ `tests/contract/test_server_baseline.py` 仅覆盖 7/38 路由的 HTTP 行为，缺失歌单 `defaultPlayMode`/试听 3 路由/本地上传/章节拆分/歌词与认证路由契约用例。

### 4.5 跨端重复问题映射表、ADR 合规差距与 16KB 页对齐提醒

#### A. 跨端/跨审计重叠映射表（7 组）

| 序号 | 关联缺陷 ID | 同源根因说明 | 统一收口批次 |
| :---: | :--- | :--- | :---: |
| 1 | `CD-02` ↔ `AU-13(b)` | 更新器在 `SHA256SUMS.txt` 缺失/拉取失败时 fail-open 跳过校验（覆盖 Core、Tauri 与 Android） | Batch 3 + Batch 5 |
| 2 | `CD-07` ↔ `LD-06(b)` | 切换 B 站账号时旧会话残留 `bili_jct` / `DedeUserID`（Server/Core 与 FFI/Android） | Batch 1 + Batch 2 |
| 3 | `CD-08` ↔ `LD-06(c)` ↔ `WA-18(a)` | Cookie 过期后的 `auth_status(refresh=true)` 刷新与失效用户清理链路断裂（Core/Server、FFI/Android 与 Web） | Batch 1 + Batch 2 + Batch 6 |
| 4 | `LD-03` / `LD-05` ↔ `CD-16(e)` | `poll_qr_login` 与 `verify_cookie_login` 未在 `.json()` 前校验非 2xx HTTP 状态码 | Batch 1 |
| 5 | `WA-07` ↔ `CD-15(b)` | `tauri.conf.json` 的 `script-src 'self' 'unsafe-inline'` 叠加 `withGlobalTauri: true` 放大 DOM XSS 风险 | Batch 5 + Batch 6 |
| 6 | `LD-16` ↔ `WA-11` | Android 双架构 `.so` 停留在 `2.4.0` 与 `build_android.ps1` ABI/UniFFI 绑定漂移 | Batch 1 + Batch 6 |
| 7 | `CD-14(d)` ↔ `AU-09` | 试听曲目 `preview_*` 歌词无限写盘泄漏与非法正式歌词写操作 | Batch 3 + Batch 5 |

#### B. 契约与 ADR 合规差距汇总

- **ADR-002（38 路由与 `library.json` v1 契约）**：`route_manifest()` 与 `tests/contract/routes_snapshot.json` 38 条路由 1:1 匹配；差距为全局 `Settings.playMode` 漏做 `sequence` → `list_loop` 归一化（`CD-12`），且 `degraded_from_corrupt` 损坏保护因提前 `document_mut()` 被击穿（`CD-05`）。
- **ADR-003（本地安全与凭据接缝）**：`LibraryStore::patch_settings` 直接调用时仍会序列化明文 `sessdata`/`biliJct`（`CD-12`）；媒体路由 `?token=` 暴露主 `SessionToken` 而非短效作用域签名（`CD-15`）；SSRF 存在 DNS 重绑定 TOCTOU 且漏查 `/api/cover/{id}` 与 `ytdlp` 直链（`CD-03`）；DPAPI 启动解密失败直接崩溃而非优雅恢复（`CD-01`）。
- **ADR-004（数据目录与便携隔离）**：便携版将 WebView2 `EBWebView` 漏写 `%LOCALAPPDATA%`、窗口状态漏写 `%APPDATA%`（`CD-13`）；更新包落于共享 `%TEMP%\BiliWave-Update` 且启动前未复检 SHA-256（`CD-02`）。
- **Android 15+ 16KB 内存页对齐提醒**：当前 `libbiliwave_ffi.so` 本身已满足 `0x4000`（16KB）ELF 对齐，但 Lint 报出 3 条 `Aligned16KB` 警告指向依赖 `net.java.dev.jna:jna:5.15.0` 中的 `x86_64/libjnidispatch.so`；建议在本次升级窗口将 JNA 升至 `5.16.0+`（详见 `DEC-5`）。

---

## 五、分批实施路线与行为级验收门禁（Batch 1 – Batch 6）

严格按依赖顺序分 6 个小批次推进；**每批必须全部通过本批自动化门禁与回归测试，方可进入下一批**。

### Batch 1：共享 Rust Core 认证、发现风控与错误传播根治（`biliwave-core` + `biliwave-ffi`）

- **① 覆盖缺陷 ID**：`LD-03`、`LD-05`（Core）、`LD-06(c)`、`LD-08`、`LD-09`、`LD-13`、`LD-14`、`LD-16`、`CD-07`、`CD-08`、`CD-16(e)`。
- **② 精确修改文件范围**：
  - `crates/biliwave-core/src/bilibili/client.rs`（SPI `buvid3`/`buvid4` 懒加载缓存、标准请求头、`dm_*`/`platform`/`web_location` 参数、`code != 0` 校验与并发错传播、`Set-Cookie` 优先、HTTP 状态码校验、`CoreError` 网络分类、`for_you` 单轮超时与早停、`apply_to_settings` 原子清旧字段、`auth_status` 单次 `/nav` 与过期清空 `settings.user`）
  - `crates/biliwave-server/src/state.rs` & `handlers/auth.rs`（配合 `CD-07` / `CD-08`）
  - `crates/biliwave-ffi/src/lib.rs`（新增 `refresh_auth_status_json(refresh: bool)`、`get_favorite_items_v2_json` 返回 `hasMore`、登录凭据规范化返回与离线清旧 `user`）
  - `android/app/src/main/java/uniffi/biliwave_ffi/biliwave_ffi.kt`（重新生成绑定）
  - `android/app/src/main/jniLibs/arm64-v8a/libbiliwave_ffi.so` & `x86_64/libbiliwave_ffi.so`（同步重编）
- **③ 关键实现约束与防回归红线**：
  - **严禁修改 `server.py` 与 `wbi.rs` 的 `python_quote_plus` 空格编码**（保持 `sign_wbi_params_matches_contract_baseline_exactly` 原样通过）。
  - 严禁向 `biliwave-server` 新增 HTTP 路由；`biliwave-core` 保持纯 Rust + `rustls-tls`。
  - 凡改 `crates/biliwave-ffi` 或 `biliwave-core`，本批结束前**必须**同步重编 `arm64-v8a` 与 `x86_64` 双架构 `.so` 并校验嵌入版本号与工作区版本一致。
- **④ 必补自动化测试用例清单**：
  - 离线 Mock HTTP 测试：`/x/frontend/finger/spi` 注入真实 `buvid3`/`buvid4`、`/x/space/wbi/arc/search` 携带 `dm_*` 参数与标准头；`-352`/`-412`/HTTP 412/429 错误向上传播而非返回 `Ok([])`；扫码 `Set-Cookie` 含 `%2C`/`+` 不被 `data.url` 破坏；`auth_status(refresh=true)` 遇过期仅打 1 次 `/nav` 并清 `settings.user`；切号清除旧 `bili_jct`/`DedeUserID`；`for_you` 首轮风控早停；FFI `refresh_auth_status_json` 与 `get_favorite_items_v2_json` 单测。
- **⑤ 行为级验收命令与通过标准**：
  - `cargo check --workspace` 与 `cargo test --workspace` 全绿 0 失败；
  - `pytest -q tests/contract --target=python` 与 `--target=rust` 双跑全绿；
  - 校验双架构 `.so` 二进制内嵌版本号等于目标版本且与 `biliwave_ffi.kt` 符号 1:1 匹配。
- **⑥ 真机 / 桌面人工冒烟检查项**：
  - 桌面端未登录态打开发现页「精选 UP / 为你推荐 / Hi-Res / 翻唱 / 歌单」与搜索，确认不再无故空屏，遇风控明确提示原因。

---

### Batch 2：安卓登录与发现页端到端可靠性闭环（Android Core / ViewModel / Manifest）

- **① 覆盖缺陷 ID**：`LD-01`、`LD-02`、`LD-04`、`LD-05`（Android）、`LD-06(a)(b)`、`LD-07`、`LD-10`、`LD-11`、`LD-12`、`LD-15`。
- **② 精确修改文件范围**：
  - `android/app/src/main/AndroidManifest.xml`（增加 B 站包名与 `bilibili` `<queries>`）
  - `android/app/src/main/kotlin/com/biliwave/android/core/UniffiCoreGateway.kt`（规范 Cookie 解析与持久化、拆离原生构造与 Keystore 异常避免误降级 Demo、网络错误识别、对接 `refresh_auth_status_json` 与 `get_favorite_items_v2_json`）
  - `android/app/src/main/kotlin/com/biliwave/android/security/AndroidKeystoreCredentialStore.kt`（凭据写入改 `.commit()`、支持显式删旧键）
  - `android/app/src/main/kotlin/com/biliwave/android/core/Models.kt` & `android/app/proguard-rules.pro`（`QrLoginStatus` 加 `@Serializable` 与 ProGuard keep）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt`（`runCatchingNonCancellation` + 代际号、QR 建码/轮询互斥锁、Cookie 登录后刷新发现、区分「换一批」与刷新、切换频道清旧列表与区分首屏/翻页重试、切回发现空态自愈、启动刷新会话态）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/screens/SettingsScreen.kt`（`bilibili://` 深链唤起 + 保存二维码到相册、Cookie 完整粘贴与明文切换、创建二维码加载态）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/screens/DiscoverScreen.kt`（空态 `PullToRefreshBox`、`换一批` vs 刷新、首屏/翻页错误重试分流）
- **③ 关键实现约束与防回归红线**：
  - 保持 `SettingsCopy` 一级无黑话文案与 `SettingsUxTest` 零回退；敏感 Cookie 值绝不写入 `SavedInstanceState` Bundle 或明文日志；`LocalDemoCoreGateway` 仅用于 JVM 单测，严禁生产静默降级。
- **④ 必补自动化测试用例清单**：
  - Cookie 解析单测（裸 `SESSDATA`、`SESSDATA=...`、完整 `Cookie: SESSDATA=...; bili_jct=...; DedeUserID=...`）；`runCatchingNonCancellation` + 并发取消/代际号不覆写新状态单测；QR 并发轮询互斥单测；切频道失败清旧列表与重试路由单测；「换一批」页码递增与收藏夹 `hasMore` 消费单测；Keystore 读取异常不降级 Demo 单测。
- **⑤ 行为级验收命令与通过标准**：
  - `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 全绿 0 错误。
- **⑥ 真机人工冒烟检查项**：
  - 同机扫码测试 `bilibili://` 唤起与「保存二维码到相册 → B 站扫一扫相册」登录成功；直接粘贴浏览器完整 `Cookie:` 登录成功；登录后发现页自动刷新，反复下拉刷新/点「换一批」/高速连切 5 个频道无取消报错、无旧列表残留；断网状态下可见明确离线提示。

---

### Batch 3：安卓播放引擎、缓存与更新正确性闭环

- **① 覆盖缺陷 ID**：`AU-01`、`AU-02`、`AU-03`、`AU-04`、`AU-05`、`AU-06`、`AU-07`、`AU-08`、`AU-09`、`AU-13`（含 `CD-02` Android 侧）。
- **② 精确修改文件范围**：
  - `android/app/src/main/kotlin/com/biliwave/android/playback/PlaybackController.kt`（`stoppedBySleepTimer`、`onTrackUpdated` 实时替换裁剪 `MediaItem`、转正试听 403/410 恢复、`playCount` 回传 ViewModel、`originalQueueIds` 快照）
  - `android/app/src/main/kotlin/com/biliwave/android/playback/BiliWavePlaybackService.kt`（`REPEAT_MODE_OFF` 锁屏/蓝牙上下曲边界钳位与 `getAvailableCommands`）
  - `android/app/src/main/kotlin/com/biliwave/android/playback/MediaCacheManager.kt`（分离完整缓存 `_cachedKeys` 与字节统计）
  - `android/app/src/main/kotlin/com/biliwave/android/playback/BiliHttpDataSourceFactory.kt`（`backupUrls` 回退、`!isPreview` + IO 防抖刷统计、`withTimeout(15_000L)` 与取消异常映射）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt` & `PlayerComponents.kt`（独立暂停/切歌/`ON_STOP` 断点刷盘、试听歌词写保护、`playCount` 内存同步、下载弹窗关闭任务管理）
  - `android/app/src/main/kotlin/com/biliwave/android/update/UpdateManager.kt`（`Build.SUPPORTED_ABIS` 校验、缺 SHA-256 Fail-Closed）
- **③ 关键实现约束与防回归红线**：
  - 保持既有 `PlaybackControllerTest`、`PlaybackQueueTest` 与 A-11 `sleepTimer`/`progressState` 性能隔离不回退；不改动 `library.json` Schema。
- **④ 必补自动化测试用例清单**：
  - 「播完本首」定时关闭保留提示且不递增下一首 `playCount`；部分缓存（`keyBytes < contentLength`）不进入 `_cachedKeys`；`ORDER_ONCE` 锁屏上下曲不回绕；热改 `trimStart`/`trimEnd` 同步替换 `MediaItem`；暂停触发 `CollectionProgressStore` 强刷；试听曲目阻止正式歌词写入；`UpdateManager` 非 arm64 ABI 回退浏览器与空 SHA-256 拒绝安装。
- **⑤ 行为级验收命令与通过标准**：
  - `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿 0 错误。
- **⑥ 真机人工冒烟检查项**：
  - 播 2 秒切歌确认不亮已缓存绿勾；「播完本首」停在正确位置且提示可见；听有声书暂停立杀 App 重开验证最后 5 秒进度已保留；在播裁剪立即生效；蓝牙/锁屏在 `order_once` 末首不再绕回首曲。

---

### Batch 4：安卓全端 UI 统一与体验重塑（"BiliWave Tactile Depth"）

- **① 覆盖缺陷 ID**：`AU-10`、`AU-11`、`AU-12`、`AU-14`、`AU-15`、`AU-16`、`AU-17`、`AU-18`、`AU-19`、`AU-20`、`AU-21`、`AU-22`、`AU-23`。
- **② 精确修改文件范围**：
  - `android/app/src/main/kotlin/com/biliwave/android/ui/theme/Color.kt`、`Theme.kt`、`Type.kt`（全套色阶令牌、Android 12+ 动态取色推导、11 档 `BiliWaveTypography` + `tnum`、删死代码 `GlassCard`）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/components/BiliWavePrimitives.kt`、`ToastBanner.kt`、`PlayerComponents.kt`（11 类统一组件、Shimmer 骨架屏、不透明高对比 Toast、缩进进度条 `MiniPlayerBar`、封面优先/歌词双视图 `FullNowPlayingSheet` + 语义隔离、44–48dp 触控热区）
  - `android/app/src/main/kotlin/com/biliwave/android/MainActivity.kt` & `ui/BiliWaveApp.kt`（`isNavigationBarContrastEnforced = false`、IME 自动隐藏底栏、动态 Toast 偏移、`HorizontalPager(userScrollEnabled = false)`）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/screens/DiscoverScreen.kt`、`LibraryScreen.kt`、`PlaylistsScreen.kt`、`SettingsScreen.kt`（16:10 精选横滑卡与 `76×48dp` 发现行、搜索情绪快捷词、4 页曲目行与头卡 100% 统一、`BiliWaveSegmentedControl`、合集倒序起播、`+` 加载锁、`clearFavSelection`、旋转安全弹窗、`Locale.US` 与 `.roundToInt()`）
- **③ 关键实现约束与防回归红线**：
  - `SettingsUxTest` 一级零黑话、3 分组结构与 MIT 署名 100% 不动摇；全量文本对比度满足 WCAG AA ≥ 4.5:1；`android/` 零出现禁用词「播放列表」。
- **④ 必补自动化测试用例清单**：
  - 色彩对比度/主题动态推导单测；合集倒序起播单测；`adjustLyricOffset` 舍入单测；`ImportBilibiliDialog` `resolveSessionId` 旋转保态单测；既有 `SettingsUxTest`、`DiscoverBatchI2Test`、`GestureInteractionBatchI3Test`、`LibraryCollectionsWiringTest`、`ToastBannerPolicyTest` 全绿。
- **⑤ 行为级验收命令与通过标准**：
  - `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease` 全绿 0 错误。
- **⑥ 真机人工冒烟检查项**：
  - 在 360dp 窄屏与常规屏分别检查深色/浅色/壁纸动态取色三种主题下的 5 大界面：Toast 叠文字清晰无透字、搜索弹软键盘底栏自动收起不挤占结果、发现页 16:10 精选横滑与列表视觉统一、列表左滑不再误切主 Tab、全屏播放器封面/歌词双视图流畅切换、旋转屏幕不丢导入弹窗选项。

---

### Batch 5：共享 Rust Core、桌面本地服务与 Tauri 壳安全/稳定性加固

- **① 覆盖缺陷 ID**：`CD-01`、`CD-02`（Core/Tauri）、`CD-03`、`CD-04`、`CD-05`、`CD-06`、`CD-09`、`CD-10`、`CD-11`、`CD-12`、`CD-13`、`CD-14`、`CD-15`、`CD-16`（除 `e`）、`CD-17`。
- **② 精确修改文件范围**：
  - `crates/biliwave-core/src/update.rs`、`cache.rs`、`library.rs`、`lyrics.rs`、`util.rs`、`bilibili.rs`、`bilibili/client.rs`
  - `crates/biliwave-server/src/state.rs`、`security.rs`、`handlers/extras.rs`、`handlers/media.rs`、`handlers/library.rs`、`handlers/lyrics.rs`
  - `desktop/src-tauri/src/dpapi.rs`、`lib.rs`、`tray.rs`、`tauri.conf.json`
  - **注意**：本批改动了 `crates/biliwave-core`（含 `update.rs`/`cache.rs`/`library.rs`/`lyrics.rs`/`util.rs`），完成前必须同步重编 Android 双架构 `libbiliwave_ffi.so`！
- **③ 关键实现约束与防回归红线**：
  - 严禁修改 `server.py`；保持 38 条路由契约与 `tests/contract/routes_snapshot.json` 冻结一致；严禁向 `biliwave-server` 新增更新路由；`library.json` 保持 v1 Schema 兼容；测试全部重定向 `tmp_path` 且零公网调用。
- **④ 必补自动化测试用例清单**：
  - DPAPI 损坏/换机启动优雅降级未登录态；更新器缺失 SHA-256 Fail-Closed、非法 URL 拒绝、启动前复检篡改文件失败；自定义 DNS 解析器阻断全量私网/保留 IP 与 `ytdlp` 直链 SSRF；`is_safe_cache_key` 拦截 `C:evil` / `foo:ads` / `CON`；`library.json` 损坏降级不因只读/404 请求覆写原文件；`ytDlpPath` 拦截 UNC 与非 `yt-dlp` 可执行文件；`DpapiCredentialStore` 写盘失败内存回滚；`cache_clear` 取消在途下载与 `upload_local` 保序；歌词 `0.0` 归零、4 位 LRC、试听不写盘；`playMode` 全局归一化与空 `priorityUps` 不复活；便携版目录隔离断言。
- **⑤ 行为级验收命令与通过标准**：
  - `cargo test --workspace` 全绿；
  - `cargo test --manifest-path desktop/src-tauri/Cargo.toml` 全绿；
  - `pytest -q tests/contract --target=python` 与 `--target=rust` 双跑全绿；
  - 重编并核验 Android 双架构 `.so`。
- **⑥ 桌面人工冒烟检查项**：
  - 模拟损坏 `credentials.dpapi.json` 启动桌面端确认生成 `.corrupt.*` 备份并正常进入界面；便携版（`portable.flag`）运行后核查 `%LOCALAPPDATA%` 与 `%APPDATA%` 无新增 BiliWave 目录；触发应用内检查更新校验新目录与关闭顺序。

---

### Batch 6：桌面 Web 前端缺陷修复、构建脚本与 CI/发版流水线加固

- **① 覆盖缺陷 ID**：`WA-01` ~ `WA-28`（全部 28 条，含 `WA-11`/`WA-12`/`WA-13`/`WA-26` 构建与流水线修复）。
- **② 精确修改文件范围**：
  - `web/app.js`、`web/js/core.js`、`web/js/modals.js`、`web/style.css`、`web/index.html`
  - `scripts/build_android.ps1`、`scripts/build_windows.ps1`、`scripts/verify_windows.ps1`、`scripts/check_versions.ps1`、`scripts/bump_version.ps1`
  - `.github/workflows/ci.yml`、`.github/workflows/release.yml`
  - `tests/web/`（补充队列引擎与弹窗纯函数单测）与 `tests/contract/test_server_baseline.py`（补齐关键路由契约测试）
- **③ 关键实现约束与防回归红线**：
  - 保持零构建纯原生前端架构，不引入打包器；移除 CSP `'unsafe-inline'` 后确保 `web/index.html` 与全部 JS 零内联脚本报错；遵守 `GLOSSARY.md` 术语（零「播放列表」）；版本统一以根 `Cargo.toml` 为单一源。
- **④ 必补自动化测试用例清单**：
  - `tests/web/test_library_collections.mjs` 回归 + 新增 `__BILIWAVE_QUEUE_ENGINE__`（随机调序不破坏 `originalQueue`、模式切换、裁剪区间推进）与 `BiliWaveCore.escapeHtml`（含单引号）单测；
  - `tests/contract/test_server_baseline.py` 补齐歌单 `defaultPlayMode`、试听 3 路由、`upload_local` 保序、`playCount` 递增与 `/api/auth/status` 用例。
- **⑤ 行为级验收命令与通过标准**：
  - `.\scripts\check_versions.ps1` PASS（含新增的 `.so` 版本与 `web/index.html` 核验）；
  - `node --test tests/web/*.mjs` 全绿；
  - `cargo test --workspace`、`cargo test --manifest-path desktop/src-tauri/Cargo.toml`、`pytest -q tests/contract --target=python` & `--target=rust` 全绿；
  - `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿；
  - Windows 打包后执行 `.\scripts\verify_windows.ps1` 在无 Python 干净环境全绿。
- **⑥ 桌面人工冒烟检查项**：
  - 行内重命名中途切歌单不冻结列表；暂停移出当前曲目再点播放正常起播；含合集视图多选/全选/倒序/章节续播无误；打开排序下拉框文字清晰可读；多选栏不压沉浸页/浮层/侧边栏；首次关闭到托盘可见提示；大合集内部筛选框中文输入法打字不断字；控制台零 CSP 报错。

---

## 六、开工前待确认决策清单（DEC-1 ~ DEC-5）

在动手修改任何代码前，请确认以下 5 项决策（若无特殊意见，可直接回复「按推荐方案执行」）：

| 编号 | 决策点 | 推荐方案 | 备选方案 |
| :--- | :--- | :--- | :--- |
| **`DEC-1`** | **安卓端 UI 重塑幅度与主导航手势** | **（推荐）完整落地第三章 "BiliWave Tactile Depth" 规范**：中性黑曜/瓷白不透明分层色阶、发现页 `16:10` 精选横滑卡 + `76×48dp` 媒体行 + Shimmer 骨架屏、封面优先/歌词双视图全屏播放器、IME 弹起自动隐藏底栏，并将主 Tab 设为 `HorizontalPager(userScrollEnabled = false)` 彻底根治列表左滑手势打架（对齐主流音乐 App）。 | 仅做最小对比度修补与 IME 避让，保留当前全方图发现列表、小封面全屏播放器及左右滑切主 Tab。 |
| **`DEC-2`** | **应用内更新缺少 SHA-256 校验和时的策略（`CD-02` / `AU-13`）** | **（推荐）严格 Fail-Closed**：当 `SHA256SUMS.txt` 拉取失败、超时或不含目标包哈希时，禁止应用内自动下载与静默拉起安装器，仅提供「前往 GitHub Release 页面手动下载」入口，彻底封堵降级/篡改风险。 | 允许在缺失校验和时弹出高危二次确认弹窗，由用户手动点击「仍要继续」放行。 |
| **`DEC-3`** | **`wbi.rs` 空格编码（`+` vs `%20`）与风控推进节奏（`LD-08`）** | **（推荐）先守契约、分步验证**：Batch 1 优先实施 `/x/frontend/finger/spi` 真 `buvid3`/`buvid4`、`Accept`/`Accept-Language` 标准头与 `/x/space/wbi/arc/search` 的 `dm_*` 参数，保持 `wbi.rs` 与 `server.py` 契约冻结不变；仅在真机联调确认带空格关键词仍触发 `-352` 时，再补立 ADR 变更 WBI 编码。 | 直接在本轮同步修改 `wbi.rs` 空格为 `%20`，并新增 ADR 同步放宽 `wbi` 契约基线单测。 |
| **`DEC-4`** | **桌面端 `ytDlpPath` 安全边界与 `library.json` 损坏降级策略（`CD-05` / `CD-06`）** | **（推荐）安全收紧 + 防误覆写**：`ytDlpPath` 仅接受本地非 UNC 绝对路径且主文件名为 `yt-dlp`（禁用任意 `.exe` 执行）；`library.json` 因损坏降级进入空库时，在 UI 顶部显示醒目恢复警示横幅并锁定自动保存，直至用户确认新建或手动还原 `.corrupt.*` 备份。 | 仅在 `ytDlpPath` 执行参数前补 `"--"` 保留自定义改名 `.exe` 能力；`library.json` 损坏仅弹一次 Toast 不锁保存。 |
| **`DEC-5`** | **目标版本切分与 `jna` 16KB 页对齐升级时机** | **（推荐）整批规划为 `v2.6.0`（Android `versionCode = 9`）**，按 Batch 1–6 顺序验收后一次性发版，并在 Batch 2/4 同步将 `net.java.dev.jna:jna` 从 `5.15.0` 升级至 `5.16.0+` 以消除 Android 15+ `Aligned16KB` Lint 警告。 | 先将 Batch 1 + Batch 2 打包发布 `v2.5.1` 热修复优先解决安卓登录与发现页，再将 Batch 3–6 合并为 `v2.6.0` 发布；`jna` 维持 `5.15.0`。 |

---

## 七、实施与实测验收记录

本方案已按全部 5 项推荐决策（`DEC-1`–`DEC-5`）完成 **Batch 1 – Batch 6** 全量实施并切至 **`v2.6.0`（Android `versionCode = 9`）**，严守只读基线（`server.py`、`tests/contract/routes_snapshot.json`、`crates/biliwave-core/src/wbi.rs` 与 `data/` 零改动）。

### 7.1 离线自动化测试与门禁实测结果

| 验收门禁 | 命令 / 对象 | 实测结果 | 说明 |
| :--- | :--- | :--- | :--- |
| **全仓版本与 `.so` 一致性** | `.\scripts\check_versions.ps1` | **PASS（14/14）** | 全部文本清单、双架构 `.so` 内嵌版本串与 `web/index.html` `#aboutVersionBadge = --` 均对齐 `2.6.0`（`versionCode = 9`） |
| **根 Rust Workspace** | `cargo check --workspace` & `cargo test --workspace` | **184 passed, 0 failed** | `biliwave-core`: 105；`biliwave-ffi`: 18；`biliwave-server`: 61（单测 16 + `contract_and_security` 7 + `crud_and_routes` 18 + `media_and_shutdown` 19 + `preview_channel` 1） |
| **Windows Tauri 桌面壳** | `cargo test --manifest-path desktop/src-tauri/Cargo.toml` | **25 passed, 0 failed** | 覆盖 DPAPI 损坏恢复与事务原子写、更新器 Fail-Closed 与权威会话校验、便携目录隔离 |
| **双端契约回归测试** | `pytest -q tests/contract --target=python` / `--target=rust` | **Python 17 passed（6 deselected） / Rust 14 passed（9 deselected）** | 0 failed；38 条冻结路由与 `library.json` v1 契约零漂移 |
| **桌面 Web 语法与单测** | `node --check web/{app,js/core,js/modals}.js` & `node --test tests/web/*.mjs` | **PASS（0 syntax errors；`node --test` 11/11：`test_library_collections` 37/37 + `test_queue_and_core` 10/10）** | `web/index.html` 0 内联 `<script>` / 0 `on*=` 处理器；CSP 移除 `'unsafe-inline'` |
| **Android JVM 单测与 Lint** | `cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` | **141 passed, 0 failed（22 测试类）；Lint 0 errors（`Aligned16KB = 0`）** | `jna` 升至 `5.16.0` 彻底清零 `Aligned16KB` 警告；`GlassCard` 残留 0 处 |
| **脚本与 CI 配置校验** | PowerShell AST 解析（6 份脚本）& YAML 解析（`ci.yml`/`release.yml`） | **6/6 脚本 OK；2/2 YAML OK** | 术语扫描确认 `android/app/src` 与 `web/` 中「播放列表」均 0 命中 |

### 7.2 最终 Android 原生 `.so`、UniFFI 绑定与 APK 产物实测

| 产物 | 路径 | 实测大小 | 核验摘要 |
| :--- | :--- | :---: | :--- |
| **`arm64-v8a` `.so`** | `android/app/src/main/jniLibs/arm64-v8a/libbiliwave_ffi.so` | `4,934,760 B` | 含 Batch 1 + Batch 5 全量 `biliwave-core` 修复，嵌入 `biliwave-core 2.6.0 (UniFFI + rustls-tls)` |
| **`x86_64` `.so`** | `android/app/src/main/jniLibs/x86_64/libbiliwave_ffi.so` | `5,556,560 B` | 含 Batch 1 + Batch 5 全量 `biliwave-core` 修复，嵌入 `biliwave-core 2.6.0 (UniFFI + rustls-tls)` |
| **UniFFI Kotlin 绑定** | `android/app/src/main/java/uniffi/biliwave_ffi/biliwave_ffi.kt` | `108,510 B` | `uniffi-bindgen` 复核 **0 漂移**，导出 `refreshAuthStatusJson`、`getFavoriteItemsV2Json` 等 |
| **Android Debug APK** | `android/app/build/outputs/apk/debug/app-debug.apk` | `33,851,049 B`（`32.28 MB`） | 含 `assets/LICENSE`（`1,132 B`）、`assets/NOTICE`（`842 B`）及双 ABI `.so`（SHA-256: `6d61de6df83bb61cabf80bdff4758428cf2d4d2c3fe5cd9795f1d1fa4758d9eb`） |
| **Android Release APK** | `android/app/build/outputs/apk/release/app-release.apk` | `9,110,407 B`（`8.69 MB`） | 正式 Keystore 签名 + R8 混淆压缩；含 `LICENSE`/`NOTICE` 与 `arm64-v8a` `2.6.0` `.so`（SHA-256: `fe1afecadb625a81a4b966fc6d2442717d82e679b4c2de7b96e418b0b7e43057`） |

### 7.3 待真机与公网环境人工冒烟项

1. **Android 真机登录与发现页公网联调**：验证同机扫码 `bilibili://` 唤起与「保存二维码到相册」授权、粘贴完整浏览器 `Cookie:` 登录、登录后发现页自动刷新、「换一批」递增翻页、高频切频道无取消报错及断网提示，以及带空格关键词搜索在真实 B 站风控下的表现（确认是否需针对 `DEC-3` 另立 WBI ADR）。
2. **Android 真机播放与 "BiliWave Tactile Depth" 视觉验收**：验证 360dp 窄屏与常规屏在浅色/暗色/Android 12+ 壁纸动态取色下的 5 页呈现、Toast 可读性、搜索弹软键盘自动收起底栏、全屏封面/歌词双视图切换、播 2 秒不误标已缓存、「播完本首」定时关闭提示、暂停杀进程续听断点及 `order_once` 蓝牙/锁屏边界。
3. **Windows 桌面端打包与真机联调**：如需产出 `dist/` 正式安装包，运行 `.\scripts\build_windows.ps1`、`.\scripts\build_android.ps1 -BuildType release -SkipRust -SkipBindgen` 与 `.\scripts\verify_windows.ps1`；验证 DPAPI 损坏自愈、便携版目录隔离、WebView2 排序下拉框、大合集中文输入法筛选、无 CSP 控制台报错与首次进托盘提示。
