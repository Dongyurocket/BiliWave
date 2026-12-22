# BiliWave 安卓轻量提示重塑、双端应用内检查更新与人机友好文档精简方案

- **状态**：方案已确认（`DEC-1` ~ `DEC-4` 全部按推荐方案执行），**Batch U1–U4 及双架构 `.so`/UniFFI 绑定已全部独立验收通过**（改动保留在工作区待维护者审查提交）
- **规划日期**：`2026-12-22`
- **适用范围**：Android 原生端（`android/`）、Windows Tauri v2 桌面端（`desktop/` + `web/`）、共享核心（`crates/biliwave-core`、`crates/biliwave-ffi`）及仓库核心文档（`README.md`、`AGENTS.md`、`doc/README.md`）。
- **契约红线**：遵守 [ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)，保持 `server.py` 只读、`biliwave-server` 38 条路由集合与 `library.json` v1 冻结默认键不变。

---

## 0. 执行摘要

针对新提出的 3 项产品与工程诉求，经源码与发版流水线核查，给出如下总体改造方案：

| 诉求模块 | 现状核心痛点（源码实测） | 改造目标 |
| :--- | :--- | :--- |
| **1. 安卓提示框美化与降噪** | `BiliWaveApp.kt:265` 直接使用未定制的 Material 3 默认 `SnackbarHost`（浅色下为突兀深黑直角横条）；`BiliWaveViewModel.kt` 有 **70+ 处 `postMessage`**，连倍速/定时/播放模式等已有即时视觉变化的交互也弹 4 秒黑框，且排队滞留 | 替换为**液态玻璃圆角悬浮胶囊**（明/暗色双态自适应，彻底消灭黑框）；建立**3 级反馈降噪机制**（自明状态静默 / 短提示 1.6s / 错误 3.2s）；新提示**立即顶替旧提示**，零排队堆积 |
| **2. 客户端手动/自动检查更新与升级** | 双端均无更新检测与升级入口；但 `.github/workflows/release.yml` 已稳定产出统一命名的 `x64-setup.exe`、`x64-portable.zip`、`android-arm64.apk` 及 `SHA256SUMS.txt` | 在 `biliwave-core` 新增共享 GitHub Releases 更新检查与 SHA-256 校验模块；支持**24h 节流自动静默检查 + 手动检查 + 忽略此版本**；Android 应用内下载校验并拉起系统安装器；Windows 安装版拉起新安装包、便携版下载 ZIP 保护 `./data` |
| **3. 精简人机友好文档** | `README.md` 顶部堆叠 4 行战报引用块、重复 3 遍体积数字、缺少普通用户直接下载引导、偏营销文案；`AGENTS.md` 仍要求 AI 通读上千行已完结历史大计划 | 重写精简 `README.md`（去战报/去花哨/去重复，控在 ~80 行内）、收口 `AGENTS.md` 与 `doc/README.md`（区分「现行规范」与「历史归档」），同时适配人类扫读与 AI 低成本精准检索 |

---

## 1. 模块一：Android 提示反馈体系重塑（告别突兀黑框与刷屏）

### 1.1 现状根因定位

1. **视觉违和**：`BiliWaveApp.kt:265-274` 仅声明了 `SnackbarHost(hostState = snackbarHostState)`，未传自定义 `snackbar` 参数。Material 3 默认 `Snackbar` 强制取 `inverseSurface`（浅色主题下渲染为 `#313033` 死黑矩形块，暗色主题下为刺眼白灰块），与 BiliWave 的毛玻璃圆角视觉体系完全格格不入。
2. **弹窗泛滥**：`BiliWaveViewModel.kt` 中共有 **70+ 处 `postMessage(...)`**。大量界面自身已经给出明确即时反馈的操作（例如调整倍速按钮文字立即变 `1.25x`、定时按钮文字变 `15:00`、点击推荐曲目后底部 MiniPlayer 立即切歌、设置页修改缓存上限芯片立即选中）仍然额外弹一条黑框，造成视觉干扰。
3. **排队滞留**：`BiliWaveApp.kt:61-65` 调用 `snackbarHostState.showSnackbar(msg)` 默认持续 4 秒（`SnackbarDuration.Short`），且未取消上一条。连续点击切换模式或操作列表时，黑框会在屏幕底部排队轮播十几秒。

### 1.2 重塑设计方案

#### A. 视觉组件：液态玻璃悬浮胶囊（`BiliWaveToastBanner`）

用独立轻量 `ToastBanner`（支持 `AnimatedVisibility` 淡入微滑动画与自定义毫秒时长，替代默认 4 秒硬编码黑框 `Snackbar`）：

- **造型与尺寸**：自适应内容宽度的药丸形胶囊（`RoundedCornerShape(999.dp)`，最大宽度 `min(screenWidth - 48.dp, 360.dp)`，单行或最多两行省略）。
- **主题自适应配色**（复用 `BiliWaveTheme.colors` 令牌，彻底消灭黑块）：
  - **浅色主题**：半透明柔白玻璃底（`palette.glassFillStrong`）+ 细描边（`palette.glassBorder`）+ 柔和投影 + 深色正文（`colorScheme.onSurface`）。
  - **深色主题**：深海玻璃底（`palette.glassFillStrong`）+ 微亮边框（`palette.glassBorder`）+ 清晰浅字。
- **克制的语义左侧小图标**（不把整块底色涂成刺眼大红/大绿）：
  - `NoticeTone.INFO`：青色小圆点 / 信息图标（`palette.accentCyan`）
  - `NoticeTone.SUCCESS`：绿色勾选微图标（`palette.accentSuccess`）
  - `NoticeTone.ERROR`：错误色感叹微图标 + 柔和错误描边（`colorScheme.error.copy(alpha = 0.45f)`）
- **位置与防遮挡**：位于 MiniPlayer / 底部导航栏上方居中（全屏播放页展开时位于底部控制区上方；或按 `DEC-1` 置顶于状态栏下方），不遮挡任何可点击按钮。

#### B. 三级反馈降噪治理（大幅减少弹窗频次）

| 级别 | 触发场景 | 呈现方式 | 时长与顶替策略 |
| :--- | :--- | :--- | :--- |
| **L0 · 静默（取消弹窗）** | 界面本身已有明确即时视觉变化的操作：<br>• 切换倍速（按钮已显示 `1.25x`）<br>• 切换定时关闭（按钮已显示倒计时/`本首后停`）<br>• 发现页点击直接播放（MiniPlayer 已切换）<br>• 设置页修改缓存上限（行右侧数值已更新）<br>• 队列抽屉内点切播放模式（胶囊文字已更新） | **不弹任何提示框**（仅保留操作本身的即时状态更新；若异步持久化失败则降级到 L2 报错） | 零打扰 |
| **L1 · 轻提示（短胶囊）** | 跨页或无明显局部反馈的成功/边界提示：<br>• 「已设为下一首播放」「已加入队列」「已加入歌单」<br>• 「已清空队列」「已另存为歌单」「已复制链接」<br>• 「已按歌单偏好切换为：播完停止」「当前列表已播放完毕」<br>• 「已清理缓存」「已导入 N 首曲目」「已是最新版本」<br>• 全屏播放页纯图标切模式时的极短回显（如 `列表循环`） | 液态玻璃胶囊（`INFO` / `SUCCESS`） | **1.6 秒**自动消失；新消息到达**立即顶替**当前消息，绝不排队 |
| **L2 · 错误提醒** | 网络失败、解析失败、导入失败、登录过期、更新校验失败等 | 错误态胶囊（左警示图标 + 微红描边） | **3.2 秒**自动消失，支持点击或滑动提前关闭；新消息同样立即顶替 |

---

## 2. 模块二：双端客户端检查更新、版本升级与自动检测提醒

### 2.1 架构设计（共享核心 + 端原生升级执行）

充分利用仓库已有的 `.github/workflows/release.yml` 标准化发布产物与 `crates/biliwave-core` 的 `reqwest`（`rustls-tls`），**零额外后端服务器成本**，双端共用同一套更新检测与完整性校验引擎：

```mermaid
flowchart TB
    GH["GitHub Releases API\nDongyurocket/BiliWave/releases/latest\n+ SHA256SUMS.txt"]

    subgraph CORE["共享核心 crates/biliwave-core::update"]
        CHK["check_latest_release(current_ver, target_platform)"]
        VER["SemVer 严格比较（含 v 前缀与预发布处理）"]
        MATCH["按平台/运行模式匹配对应资产 + 解析 SHA-256"]
        SHA["下载文件 SHA-256 完整性校验"]
    end

    subgraph AND["Android 原生端 (biliwave-ffi + android/)"]
        A_PREF["本地偏好：autoCheckUpdate / lastCheckMs / ignoredVer"]
        A_UI["设置「关于 BiliWave」红点 + 更新弹窗/抽屉"]
        A_DL["应用内下载 APK → cacheDir/updates/ → SHA-256 校验"]
        A_INS["FileProvider + ACTION_VIEW 拉起系统安装器\n（备用：浏览器下载）"]
    end

    subgraph WIN["Windows 桌面端 (desktop/ Tauri Commands + web/)"]
        W_PREF["本地设置：autoCheckUpdate / lastCheckMs / ignoredVer"]
        W_UI["侧栏「关于 BiliWave」红点 + 更新弹窗"]
        W_DL["Tauri Command 后台下载 + 进度事件 + SHA-256 校验"]
        W_INS["Installed: 拉起 x64-setup.exe 并优雅退出\nPortable: 保存 x64-portable.zip 并打开目录（保护 ./data）"]
    end

    GH --> CHK
    CHK --> VER --> MATCH
    CORE --> AND
    CORE --> WIN
    A_UI --> A_DL --> SHA --> A_INS
    W_UI --> W_DL --> SHA --> W_INS
```

### 2.2 资产匹配规则与完整性防篡改

完全对齐 `.github/workflows/release.yml:251-256` 的真实资产命名约定：

| 客户端环境 | 匹配资产文件名规则 | 校验来源 | 升级动作 |
| :--- | :--- | :--- | :--- |
| **Android**（`arm64-v8a`） | `BiliWave_<ver>_android-arm64.apk` | 同 Release 下的 `SHA256SUMS.txt` | 应用内流式下载（带进度条/可取消）→ 校验 SHA-256 → `FileProvider` 拉起系统安装包安装；下次冷启动自动清理 `cacheDir/updates/` 残留 APK |
| **Windows 安装版**（`RuntimeMode::Installed`） | `BiliWave_<ver>_x64-setup.exe` | 同 Release 下的 `SHA256SUMS.txt` | Tauri Command 流式下载至 `%TEMP%\BiliWave-Update\` → 校验 SHA-256 → 启动 NSIS 安装包并优雅关闭 BiliWave 进程（自动保留 `%APPDATA%\BiliWave` 曲库与 DPAPI 凭据） |
| **Windows 便携版**（`RuntimeMode::Portable`） | `BiliWave_<ver>_x64-portable.zip` | 同 Release 下的 `SHA256SUMS.txt` | 下载至用户下载目录或便携包旁临时目录 → 校验 SHA-256 → 在资源管理器高亮该 ZIP，提示关闭程序后解压覆盖（保留 `./data` 与 `portable.flag`），避免自覆盖破坏用户本地数据 |

> **安全边界**：
> - 仅接受 `https://github.com/Dongyurocket/BiliWave/...` 与 `https://objects.githubusercontent.com/...`（GitHub Release 官方下载跳转域）的 HTTPS 下载链接；
> - 若 `SHA256SUMS.txt` 存在但校验值不匹配，立即删除已下载文件并报错拒绝安装；
> - **严格遵守 ADR-002**：Windows 更新能力全部通过 **Tauri Commands**（`desktop/src-tauri` 直接调用 `biliwave-core`）暴露给前端，**不向 `biliwave-server` 增加任何新 HTTP 路由**，38 条冻结契约零变动。

### 2.3 自动检测、防打扰与 UI 入口设计

1. **防打扰自动检查机制**：
   - 应用冷启动 **4 秒后**在后台 IO 线程静默执行一次检查（绝不阻塞冷启动与开屏播歌）。
   - **24 小时节流**：距离上次成功检查不足 24 小时不重复发请求；网络不可用/GitHub 访问超时完全静默失败，不弹报错打扰用户。
   - **三项温和动作**：发现新版本时，弹出清爽的更新抽屉/弹窗（展示 `当前版本 → 新版本`、文件大小、精简更新内容）：
     - 主按钮：**立即更新**（下载并安装 / 打开更新）
     - 次按钮：**稍后提醒**（本次关闭，24h 后若仍未更新再提醒）
     - 弱链接：**忽略此版本**（写入 `ignoredUpdateVersion`，除非发布更新的版本否则不再自动弹窗；用户仍可随时在「关于」中手动检查并更新）
2. **手动检查入口与红点状态**（延续刚完成的设置页极简风格，绝不增加心智负担）：
   - **Android 端**：
     - 设置主页「数据与关于」的 `关于 BiliWave` 行：无更新时显示 `v2.1.0 ›`；有新版本时显示精致小胶囊 `新版本 v2.2.0 ›`；
     - 点开「关于 BiliWave」底部抽屉，顶部增加两项紧凑控件：`检查更新` 按钮（实时显示“检查中… / 已是最新 / 发现 v2.2.0”）+ `自动检查更新` 开关（默认开）。
   - **Windows 桌面端**：
     - 侧栏左下角「关于 BiliWave」按钮在检测到新版时显示小圆点徽标；
     - 「关于 BiliWave」弹窗内增加 `检查更新` 按钮与 `启动时自动检查更新` 开关，复用统一的更新弹窗展示日志、下载进度与安装动作。
3. **Android 权限与配置补充**：
   - `android/app/src/main/AndroidManifest.xml`：新增 `<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />` 与 `androidx.core.content.FileProvider`（限定仅暴露 `cache-path` 下的 `updates/` 子目录）；
   - 安装前检测 `packageManager.canRequestPackageInstalls()`（Android 8.0+），未授权时引导跳转系统本应用的“允许安装未知应用”开关，授权返回后继续安装。
   - 若用户设备无法顺畅直连 GitHub，提供一键「在浏览器打开 Release 页面」兜底入口。

---

## 3. 模块三：文档精简重构方案（去花哨、同时适合人与 AI 阅读）

### 3.1 现状问题诊断

1. **`README.md`（109 行）**：
   - 开头堆了 4 行密集的“开发战报引用块”（含“路线 B”“较 v2.0.1 缩减超 53%”“v1 归档清单”），普通用户一进来就被工程术语劝退；
   - 相同体积数据（2.74 MB / 3.37 MB / 8.27 MB）在全文重复出现 3 次；
   - 「快速开始」直接教用户如何自己编译，却**没有放在最前面的「普通用户直接下载（GitHub Releases）」说明**；
   - 特性介绍篇幅偏长、带营销形容词（“最庞大的宝藏曲库”“花哨 B 站标题”等）。
2. **`AGENTS.md`（52 行）**：
   - 第一行要求 AI 动手前必须通读 `2026-12-21-desktop-exe-plan.md` 与 894 行的 `2026-12-22-architecture-ux-attribution-improvement-plan.md`——这两个计划均已**验收完结**，强迫每次会话都读上千行已完成历史计划会浪费大量上下文窗口。
3. **`doc/README.md`（29 行）**：
   - 未把「现行有效规范」与「已完成历史计划归档」分开，人或 AI 不易一眼分清哪些是当前真理、哪些是历史记录。

### 3.2 重构目标与各文件结构蓝图

遵循 **“面向人：30 秒看懂怎么下、怎么用；面向 AI：零废话、结构化边界与索引、单一真相源”** 原则：

1. **`README.md`（目标精简至 ~70–85 行）**：
   - **1 句话简介**（无营销腔、无大段引用块）+ 仅保留 2–3 个高信息量事实徽章（或纯文本元数据行：版本 / 平台 / MIT）。
   - **核心功能**（精炼 6 条客观短句：B 站音视频与高音质解析、曲库/歌单/播放队列与 4 态真洗牌、多源双语歌词、收藏夹/本地音频与离线缓存、系统级后台/锁屏播控、客户端自动检查更新）。
   - **下载与使用（面向普通用户，放最前）**：直接指向 [GitHub Releases](https://github.com/Dongyurocket/BiliWave/releases)，一张紧凑 3 行表列出 Windows 安装版 / Windows 便携版 / Android APK 的适用场景与数据目录（不重复写历史对比百分比）。
   - **仓库结构（面向开发者与 AI，一张 6 行速查表）**：`crates/biliwave-core`、`crates/biliwave-server`、`crates/biliwave-ffi`、`desktop/`、`web/`、`android/` 一眼定位。
   - **从源码构建与检查**（精简代码块：Windows 打包、Android 打包、常用测试命令；旧版 `server.py` 基线压缩为 1 行说明）。
   - **桌面快捷键**（保留精简表）+ **文档导航**（仅链向 `doc/README.md`、`CHANGELOG.md`、`GLOSSARY.md`、`AGENTS.md`）+ **致谢与 MIT 协议**（严格保留原作者 `sunyiming122-ai` / `极其极其极其Cat` 与维护者 `Dongyurocket` 署名与反馈边界）。
2. **`AGENTS.md`（面向 AI 的高信噪比入口，目标 ~55–65 行）**：
   - 开头改为：动手前必读 **现行规范**（`GLOSSARY.md` + `doc/adr/ADR-001~004.md`）；历史规划按需查阅 `doc/README.md` 索引，不再强迫每次通读已完成长文档。
   - 补充最新架构事实：三列表模型（曲库 / 歌单 / 播放队列 + 4 态模式 + `Playlist.defaultPlayMode`）、更新模块边界（`biliwave-core::update` + 桌面走 Tauri Command 不动 38 路由）、以及改完 `crates/biliwave-ffi` 后必须同步重编 `android/app/src/main/jniLibs/` 双架构 `.so` 的工程提醒！
3. **`doc/README.md`**：
   - 明确分栏：**现行规范（唯一真相源）**（`README.md`、`AGENTS.md`、`GLOSSARY.md`、`CHANGELOG.md`、`doc/adr/`）vs **专题规划与历史归档**（标明「进行中」与「已完成归档」）。
4. **`CHANGELOG.md`**：
   - 在 `## [Unreleased]` 下简明登记本轮已完成及即将实施的用户可见变化，不把过程细节搬进 `README.md`。

---

## 4. 待维护者确认的关键决策清单（DEC）

动手改代码前，请确认以下 **4 项关键取舍**（标注「推荐」为默认方案）：

| 编号 | 决策议题 | 推荐方案（选项 1） | 备选方案 |
| :---: | :--- | :--- | :--- |
| **DEC-1** | **Android 液态玻璃轻提示胶囊位置** | **底部居中悬浮**（贴在 MiniPlayer / 底部导航栏上方，符合操作视线、淡入微滑、1.6s 自动消失且新条立即顶替旧条） | **选项 2：顶部居中悬浮**（紧贴状态栏下方，完全远离底部播放控件） |
| **DEC-2** | **Android 客户端升级方式** | **应用内下载 APK + SHA-256 校验 + 拉起系统安装器**（同时保留「浏览器下载」兜底，体验最连贯） | **选项 2：仅检测提醒 + 跳转浏览器下载 APK**（不申请安装未知应用权限，多跳一步浏览器） |
| **DEC-3** | **Windows 桌面端升级方式** | **应用内下载 + SHA-256 校验**（安装版拉起新 `setup.exe` 并自动退出自升级；便携版下载 ZIP 并打开所在文件夹提示覆盖，复用现有 `release.yml`） | **选项 2：仅检测提醒 + 浏览器打开 Release 页**<br>**选项 3：接入 `tauri-plugin-updater` 静默热更**（需新增 Minisign 签名私钥与 `latest.json`） |
| **DEC-4** | **自动检查更新默认策略** | **默认开启（冷启动 4s 后静默检查、24 小时节流、支持「忽略此版本」与关闭开关）** | **选项 2：默认关闭，仅用户手动点击「检查更新」时联网** |

---

## 5. 分批实施路线与验收门禁（确认后按批执行）

拆分为 **4 个独立可验收小批次**（支持 Swarm 并行推进零文件冲突）：

### Batch U1：Android 提示框液态玻璃重塑与反馈降噪
- **改动范围**：
  - 新增 `android/app/src/main/kotlin/com/biliwave/android/ui/components/ToastBanner.kt`（明/暗色液态玻璃胶囊、3 级语义微图标、淡入动画）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveApp.kt`（替换默认 `SnackbarHost` 为 `BiliWaveToastBanner`，实现立即顶替与 1.6s/3.2s 分级自动消失）
  - `android/app/src/main/kotlin/com/biliwave/android/ui/BiliWaveViewModel.kt`（梳理 70+ `postMessage`：静默自明状态、区分 `NoticeTone.INFO/SUCCESS/ERROR`）
  - 新增 `ToastBannerPolicyTest.kt` 校验分级时长、顶替行为与静默规则。
- **验收门禁**：`cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug` 全绿；源码零残留默认黑色 `SnackbarHost`。

### Batch U2：共享更新核心（`biliwave-core` + `biliwave-ffi` + 双架构 `.so` 重编）
- **改动范围**：
  - 新增 `crates/biliwave-core/src/update.rs`（GitHub Releases API 解析、SemVer 比较、按平台/模式匹配资产、`SHA256SUMS.txt` 解析、流式下载与 SHA-256 校验，全离线 Mock 单测）
  - `crates/biliwave-core/src/lib.rs` 导出 `update` 模块
  - `crates/biliwave-ffi/src/lib.rs` 暴露 `check_update_json(current_version, target)`（含离线单测；视需要同步 Kotlin UniFFI 绑定与重编 `arm64-v8a`/`x86_64` `.so`）
- **验收门禁**：`cargo test --workspace`、`pytest -q tests/contract --target=python|rust` 全绿；`server.py` 与 38 路由快照零变动；离线单测覆盖新版发现、已是最新、预发布忽略、SHA-256 校验通过与篡改拦截。

### Batch U3：Android & Windows 客户端检查更新与升级闭环 UI
- **改动范围**：
  - **Android**：`AndroidManifest.xml`（`REQUEST_INSTALL_PACKAGES` + `FileProvider`）、`res/xml/update_file_paths.xml`、新增 `UpdateManager.kt`（24h 节流、`ignoredVersion`、下载进度、SHA-256 校验、系统安装器拉起、启动清理旧 APK）、`SettingsScreen.kt`（「关于 BiliWave」红点与手动检查/自动开关）及更新弹窗组件 + JVM 单测。
  - **Windows**：`desktop/src-tauri/src/lib.rs`（新增 Tauri Commands：`check_app_update`、`download_app_update`、`launch_windows_update` + 进度事件）、`web/index.html`、`web/app.js`、`web/style.css`（侧栏「关于」红点、关于弹窗检查更新与自动开关、更新进度弹窗）。
- **验收门禁**：`cargo test --manifest-path desktop/src-tauri/Cargo.toml`、`node --check web/app.js`、`cd android; .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`、`.\scripts\check_versions.ps1` 全绿；APK 含最新 `.so` 与 `FileProvider` 配置。

### Batch U4：仓库文档精简重构（人机双友好收口）
- **改动范围**：`README.md`、`AGENTS.md`、`doc/README.md`、`CHANGELOG.md`（`[Unreleased]` 段）。
- **验收门禁**：
  - `README.md` 控制在 85 行内，无重复体积战报、有清晰普通用户下载表 + 开发者/AI 仓库结构表 + 完整 MIT/原作者/维护者署名；
  - `AGENTS.md` 去除对已完结历史大计划的强制必读要求，补齐 `.so` 重编与三列表/更新契约红线；
  - 全仓 Markdown 内部链接零断链。
