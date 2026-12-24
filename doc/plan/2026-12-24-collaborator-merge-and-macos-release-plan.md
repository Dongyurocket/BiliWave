# BiliWave v3.1.0：合作者成果合并吸收与 macOS 正式版发布计划

- **状态**：代码与自动化流水线（Batch M1–M5 及 M6 文档/ADR 同步）已全部落地并完成 Windows 侧全量离线验收；待 macOS CI / 实机跑通后归档并升版 `v3.1.0` 发版（`D-01`–`D-05` 全选 A）
- **日期**：2026-12-24
- **基线版本**：`v3.0.0`（commit `6007c02`）
- **目标版本**：`v3.1.0`（暂定，发版时通过 `scripts/bump_version.ps1` 统一升级）
- **来源参考**：`合作者文件/BiliWave_workspace/BiliWave`（基于 `6007c02` 的 13 个源码改动文件 + `icon.icns`）
- **关联规范**：[AGENTS.md](../../AGENTS.md)、[GLOSSARY.md](../../GLOSSARY.md)、[ADR-001](../adr/ADR-001-route-b-shared-rust-core.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md)、[ADR-004](../adr/ADR-004-data-dirs-and-packaging-policy.md)

---

## 1. 背景与目标

合作者基于 `v3.0.0`（`6007c02`）完成了两条高价值主线的原型开发：
1. **B 站订阅合集 / 收藏夹 / 系列 / 多行批量链接解析与整套导入**（横跨 `biliwave-core`、`biliwave-server`、`web/`）；
2. **macOS 桌面端初步适配与 `.app` 打包**（`desktop/src-tauri` 与 `icon.icns`）。

本计划的目标是将上述成果**去芜存菁、修补边界隐患、补齐正式发版缺口**后有序合入主干，形成 **Windows + macOS + Android 三端协同发布** 的 `v3.1.0` 正式版本。

### 1.1 纳入范围（In Scope）
- 吸收并加固「我追的合集 / 收藏夹」、空间合集/系列链接解析、单视频所属 `ugc_season` 探测、多行批量解析、收藏夹 `ugc.first_cid` 直取与并发补齐导入。
- 修复合作者实现中已定位的 **6 项逻辑/交互/竞态隐患**。
- 完成 **macOS 桌面端正式级适配**：平台隔离凭据存储、原生应用菜单与 Dock 重开、`portable.flag` 便携支持、平台化 `tauri.macos.conf.json`、`biliwave-core::update` macOS 更新链路、前端 macOS 文案/WKWebView 适配。
- 打通 **macOS 自动化构建、校验、CI 门禁与 GitHub Releases 正式发版流水线**（含 `scripts/build_macos.sh`、`release_checksums.ps1` `.dmg` 支持、`.github/workflows/ci.yml` 与 `release.yml`）。
- 同步修订 `ADR-003`、`ADR-004`、`README.md`、`AGENTS.md`、`CHANGELOG.md`、`doc/README.md`。

### 1.2 明确不纳入本期（Out of Scope）
- **Android FFI 桥接与 Kotlin UI 扩展**：合作者未改动 `crates/biliwave-ffi` 与 `android/`，本期不触碰 FFI 接口，不触发双架构 `.so` 重编红线；新核心能力留在共享 `biliwave-core` 中，留待后续专题接入 Android。
- **不修改只读基线 `server.py` 与 38 路由表**：所有新增后端能力通过既有路由的可选查询参数与可选 JSON 字段向后兼容扩展，不新增 HTTP 路由（严格遵守 `ADR-002`）。
- **不内置 `yt-dlp` / `faster-whisper` 二进制**：延续 `ADR-004` 轻量主包策略，macOS 仅适配外部 `yt-dlp` 路径校验与界面指引。

---

## 2. 总体架构与三端合入全景图

```mermaid
flowchart TB
    subgraph Core["crates/biliwave-core（三端共享纯 Rust 核心，无平台 GUI 依赖）"]
        Bili["bilibili / client.rs\n• 订阅合集/收藏夹目录\n• 合集/系列/收藏夹链接识别\n• ugc_season 探测 & first_cid 直取\n• 批量并发解析（域白名单 + 退避）"]
        Lib["library.rs\n• v1 Schema 保持兼容\n• collectionId/collectionTitle 归组\n• 可选已入库单曲回挂合集"]
        Upd["update.rs\n• UpdateTarget 扩展：\n  MacosArm64 / MacosX64\n• SHA-256 Fail-Closed 校验"]
        CredTrait["CredentialStore Trait\n• 平台无关凭据抽象接缝"]
    end

    subgraph Server["crates/biliwave-server（桌面端进程内本地 HTTP，38 路由冻结）"]
        HExtras["handlers/extras.rs\n• POST /api/resolve 4 级分流\n• GET /api/fav/folders?include_collected=1\n• GET /api/fav/items?kind=season&mid=&all=1"]
        HLib["handlers/library.rs\n• POST /api/tracks/import\n  Semaphore(4) 并发补 cid\n  保护跨 BV 元数据且防错播"]
    end

    subgraph Desktop["desktop/src-tauri（Windows + macOS Tauri v2 轻壳）"]
        Win["Windows 平台模块\n• dpapi.rs (Win32 DPAPI)\n• DWM 深色标题栏\n• NSIS + Portable ZIP\n• explorer / setup 更新拉起"]
        Mac["macOS 平台模块（新增/完善）\n• 凭据存储（D-01 定案）\n• 原生中文菜单栏 + Edit 剪贴板\n• Dock Reopen + .app 便携模式\n• open 挂载 DMG 更新拉起"]
        Conf["Tauri 分层配置\n• tauri.conf.json（通用）\n• tauri.windows.conf.json / 默认 NSIS\n• tauri.macos.conf.json（DMG + icns）"]
    end

    subgraph Web["web/（桌面端零构建前端，WebView2 + WKWebView 双兼容）"]
        FavUI["B 站收藏夹与订阅合集视图\n• 全部/我追的/自建 分类条\n• 一键导入整套 + 批量勾选合集弹窗\n• authRevision 竞态保护 + 运行中防误关"]
        ImpUI["导入弹窗与快捷导入\n• 多行 textarea（Cmd/Ctrl+Enter）\n• ugc_season 一键切换条\n• 平台自适应文案（Cmd / yt-dlp）"]
    end

    subgraph Release["CI / Release 自动化流水线"]
        CI["ci.yml\n• windows-latest：版本/JS/Rust/契约\n• macos-latest：desktop 编译与单测\n• ubuntu-latest：Android 单测/Lint/R8"]
        Rel["release.yml\n• build-windows (NSIS + Portable)\n• build-macos (arm64 + x64 DMG)\n• build-android (Signed APK)\n• 统一 SHA256SUMS.txt（含 .dmg）"]
    end

    Bili --> HExtras
    Lib --> HLib
    CredTrait --> Win
    CredTrait --> Mac
    Upd --> Win
    Upd --> Mac
    HExtras --> FavUI
    HExtras --> ImpUI
    HLib --> FavUI
    HLib --> ImpUI
    Win --> Rel
    Mac --> Rel
    Conf --> Rel
```

---

## 3. 合作者全部改动处置映射表

| 序号 | 合作者文件 | 变动摘要 | 处置策略 | 关键改造说明 |
|---:|---|---|---|---|
| 1 | `crates/biliwave-core/src/bilibili.rs` | 新增 `ResolvedSeason`、`ParsedCollectionRef`、`FavFolder` 扩展字段与链接/批量提取函数 | **改造吸收** | 收紧 `extract_batch_video_inputs` 仅提取 B 站/YouTube 合法域名，避免分享文案含杂链误走批量分支 |
| 2 | `crates/biliwave-core/src/bilibili/client.rs` | 订阅合集目录、`first_cid` 直取、三级回退合集拉取、系列解析、`ugc_season` 探测、批量并发解析 | **改造吸收** | 翻页循环加轻量退避防 `-412`；单条有效批量结果回退单视频路径保留 `season`；跨 BV `page` 与 `ensure_cid` 隔离防错播 |
| 3 | `crates/biliwave-core/src/lib.rs` | 重导出新类型与函数 | **直接吸收** | 同步导出新增更新目标与错误类型 |
| 4 | `crates/biliwave-server/src/handlers/extras.rs` | 扩展 `/api/resolve`、`/api/fav/folders`、`/api/fav/items` | **改造吸收** | 保持 38 路由冻结与无参响应 100% 兼容，补强异常入参与单链回退边界 |
| 5 | `crates/biliwave-server/src/handlers/library.rs` | `/api/tracks/import` `Semaphore(4)` 并发补齐 `cid` 并保留合集元数据 | **改造吸收** | 明确区分「多 P 真实分 P 号」与「跨 BV 合集内序号」，避免 `ensure_cid` 误匹配 |
| 6 | `crates/biliwave-server/tests/crud_and_routes.rs` | 端到端离线测试 | **直接吸收并扩充** | 补齐杂链文案不误走批量、跨 BV 缺 `cid` 补齐不串 P、失效合集跳过等回归用例 |
| 7 | `web/js/core.js` | 扩展 `looksLikeVideoInput` 识别合集/系列/收藏夹/`av`/`b22.top` | **直接吸收** | 补充对应单测 |
| 8 | `web/index.html` | 收藏夹分类条、导入整套/批量合集入口、多行导入弹窗、批量添加合集弹窗 | **改造吸收** | 同步将写死的 `yt-dlp.exe` / `C:\Tools\yt-dlp.exe` 改为按运行平台动态呈现 |
| 9 | `web/app.js` | 订阅合集视图、批量勾选弹窗、`ugc_season` 切换预览、多行导入 | **改造吸收** | 补齐 `authRevision` 竞态校验、运行中禁 Esc/遮罩关闭、修正快捷导入单曲被 `res.season` 强弹窗打断（按 D-04）、跨 BV 副标题不显示伪 `P5` |
| 10 | `web/style.css` | 新增订阅分类条、徽标、多行输入框与批量合集弹窗样式 | **直接吸收** | 核查 macOS WKWebView 下滚动条、毛玻璃与窄窗响应 |
| 11 | `desktop/src-tauri/src/lib.rs` | macOS 菜单栏、Dock Reopen、`.app` 便携目录、缓存目录、非 Windows 告警修复 | **改造吸收并扩展** | 保留全部良好适配，**新增** macOS 更新目标选择、`.dmg` 文件名校验与 `open` 挂载逻辑 |
| 12 | `desktop/src-tauri/src/dpapi.rs` | 非 Windows 自研 HMAC-SHA256 CTR + 明文 `.credential.key` 文件加密 | **替换重写** | 废弃手写密码学原语与真实目录测试污染；改用 `D-01` 规范化跨平台凭据模块 |
| 13 | `desktop/src-tauri/tauri.conf.json` | 直接改 `"targets": ["app", "nsis"]` 并加入 `icon.icns` | **拆分为平台覆盖配置** | 公共 `tauri.conf.json` 保留 `icons/icon.icns` 资源但保持安全默认 target，新增 `tauri.macos.conf.json` 隔离 macOS 专属 bundle 配置 |
| 14 | `desktop/src-tauri/icons/icon.icns` | macOS 应用图标 | **核验后直接吸收** | 核查多分辨率位图完整性与品牌视觉一致性后入库 |
| 15 | `合作者文件/BiliWave_workspace/dist/BiliWave.app`、`.DS_Store`、`__MACOSX` | 预编译二进制与 macOS 归档残留 | **严禁入库** | 仅作对照参考，全部合入验收完成后提示清理 `合作者文件/` |

---

## 4. 已定稿决策清单（D-01–D-05 全部选 A）

以下 5 项设计决策已于 2026-12-24 经维护者确认，统一采纳 **方案 A**：

| 编号 | 决策点 | 可选方案与权衡 | 已定方案 |
|---|---|---|---|
| **D-01** | macOS 凭据存储方案 | **A（已定）**：接入 `aes-gcm` / `chacha20poly1305` 标准 AEAD 加密凭据文件；主密钥优先存放 macOS Keychain（`security-framework`），当检测到未签名/ad-hoc 构建或无 Keychain 权限（含 CI/单测）时优雅回退至 `0600` 权限独立主密钥文件（且测试强制隔离 `tmp_path`）。<br>**B**：强绑定 macOS Keychain，拒绝任何回退。<br>*说明*：开源软件若采用 ad-hoc 签名，每次发新版 `.app` 哈希变化都会触发 macOS Keychain 重复弹窗授权，体验较差；方案 A 既遵守 ADR-003 规范（使用标准 AEAD 而非手写流密码），又在有 Apple 证书时自动享受 Keychain 硬件级保护、无证书时免受频繁弹窗困扰。 | **A（已确认）** |
| **D-02** | macOS 发布架构与分发包形态 | **A（已定）**：按架构拆包发布 `BiliWave_<ver>_macos-aarch64.dmg`（Apple Silicon）+ `BiliWave_<ver>_macos-x64.dmg`（Intel），**方案估值**单包约 **4–7 MB**（对齐 Windows 2.57–3.19 MB 的极致轻量定位）。<br>**B**：发布单个 `universal` 通用 `.dmg`（同时打包 arm64 + x64 双二进制，**方案估值**约 **8–13 MB**）。 | **A（已确认）** |
| **D-03** | macOS 代码签名与公证档位 | **A（已定）**：双档位支持——无 Apple Developer 证书时自动执行 ad-hoc 签名并发布可用 `.dmg`，在 README 与 Release Notes 明确附带 Gatekeeper 放行指引（`xattr -dr com.apple.quarantine /Applications/BiliWave.app`）；同时在 `release.yml` 预留 `APPLE_CERTIFICATE` / `APPLE_ID` 等可选 Secrets 条件分支，未来配齐证书即可零改动开启正式公证。<br>**B**：暂缓发布，等待购买 Apple Developer ID（\$99/年）并完成公证后再发。 | **A（已确认）** |
| **D-04** | 快捷粘贴单视频若属 `ugc_season` 时的交互 | **A（已定）**：顶部快捷输入框粘贴单视频时保持原有一键静默入库（不打断日常单曲收藏节奏），同时在成功 Toast 旁或导入弹窗提供「属于合集《…》，导入整套」入口；显式打开导入弹窗时展示完整的 `ugc_season` 切换条。<br>**B**：维持合作者做法，只要单视频挂在合集下就强行弹出导入弹窗。 | **A（已确认）** |
| **D-05** | 已入库单曲再被「导入整套合集」时是否补挂 `collectionId` | **A（已定）**：在 `library.rs::import_tracks` 命中已存在的普通单曲（`is_chapter != Some(true)` 且原无 `collectionId`）且本次导入携带明确 `collectionId` 时，补写 `collectionId` / `collectionTitle`（不覆盖原播放次数、收藏状态、裁剪与自定义标题），使整套合集在曲库内不残缺。<br>**B**：保持现状，已入库单曲继续散落在合集卡片外部。 | **A（已确认）** |

---

## 5. 详细技术设计与缺口补齐方案

### 5.1 后端核心与本地服务（`biliwave-core` + `biliwave-server`）

#### 1. 链接识别与批量解析防误吞加固
- **`extract_collection_ref_local`**：吸收合作者对 6 类集合链接的解析，补齐单元测试（含带尾标点、大小写参数、`b23.tv` / `b22.top` 短链展开后为合集链接）。
- **`extract_batch_video_inputs`**：将通配 URL 匹配收紧为已知视频/集合主机白名单（`bilibili.com`、`b23.tv`、`b22.top`、`youtu.be`、`youtube.com`）与裸 `BV1...` / `av...`，防止用户在 B 站 App 复制带附加链接的分享文案时被误判为批量输入。
- **`resolve_batch_inputs` 单有效项回退**：若批量输入中仅 1 条有效链接（例如多行混入无效文本），改为保留单视频完整解析结果（含 `requestedPage` 与 `season`），不再生成「批量导入（共 1 首曲目）」。

#### 2. 跨 BV 合集 `page` 语义隔离与 `ensure_cid` 防错播
- 跨 BV 合集（`bili_season_*` / `bili_fav_*` / `bili_series_*` / `bili_batch_*`）导入时：
  - `parse_fav_or_season_medias` 优先提取 `ugc.first_cid` / `cid`，并过滤 `attr == 9` 与 `title == "已失效视频"`。
  - `handlers/library.rs::import_tracks` 使用 `Semaphore(4)` + `JoinSet` 并发补齐仍为 `cid == 0` 的条目并按原顺序重组。
  - **关键修复**：对带有 `collectionId` 的跨 BV 条目，若 `resolve_view` 补齐 `cid` 失败导致落盘仍为 `cid == 0`，在播放期调用 `ensure_cid` 时，若曲目携带跨 BV `collectionId`（与同 BV 多 P 区分），`ensure_cid` 传入 `page = 1` 而非合集序号，彻底杜绝把单视频错播成其原视频第 N 分 P。
- **反风控节流**：`fetch_collected_fav_folders`（上限 10 页）与 `fetch_all_collection_items_with_meta`（上限 50 页）在跨页请求间增加轻量延迟（约 `120ms`，测试环境 Mock 下可通过配置或仅在非 loopback 端点启用，避免拖慢单测）。

#### 3. 38 路由契约与双跑回归保真
- 不新增任何 HTTP 路由；`GET /api/fav/folders` 不带 `include_collected` 时保持原有 JSON 键集合与 `FavFolder` 字段完全一致（`kind` 等全为 `None` 并跳过序列化），确保 `tests/contract` 双跑与 `routes_snapshot.json` 零漂移。

---

### 5.2 前端界面、交互与跨平台兼容（`web/`）

#### 1. 信息架构与视图清单
- **B 站收藏夹一级视图（`bili_fav`）**：
  - 顶栏操作区：`播放全部`、`导入整套`（针对当前选中合集/收藏夹全量拉取并归拢）、`批量添加合集`（打开 `#batchSubscribedModal`）、`多选单曲`（原批量导入勾选单曲）、`刷新`。
  - 二级分组条（`#favCategoryBar`）：当存在订阅合集/收藏夹时显示 `全部 (N)` / `我追的合集/收藏夹 (N)` / `我创建的收藏夹 (N)`。
  - 目录 Pill 条（`#favStrip`）：按 `(id, kind)` 联合定位，展示「合集」「订阅」徽标与失效灰显态，悬浮 Tooltip 显示 UP 主与总曲数。
- **导入弹窗（`#importModal`）**：
  - 多行 `<textarea>`，单行 `Enter` 立即解析，多行 `Cmd/Ctrl + Enter` 解析。
  - 快捷入口直达「从我追的合集/收藏夹批量勾选 →」。
  - 预览区顶部新增 `#rpSeasonSwitchBar`：单视频隶属 `ugc_season` 时可一键来回切换「仅当前视频 ↔ 整套合集」。
- **批量添加合集弹窗（`#batchSubscribedModal`）**：
  - 分类 Tab（我追的 / 自建 / 全部）+ 实时搜索框（匹配标题与 UP 主）+ 快捷勾选（全选我追的合集 / 全选可见 / 清空 / 刷新目录）。
  - 导入选项：① 收拢为曲库独立可展开合集（默认勾选）；② 同时创建同名自建歌单（默认不勾选，遵守 DEC-3 减负原则）。
  - 进度区：逐合集展示 `已完成 / 总数`、当前合集名与百分比进度条。

#### 2. 状态与竞态防线（补齐合作者遗漏）
- **加载 / 空 / 错 / 失效状态**：未登录引导扫码登录；无订阅合集时自动切「全部」并给清晰提示；失效合集禁用勾选与「导入整套」；部分合集拉取失败时不中断整批，结束时汇总「成功 X 个（Y 个跳过/失败）」。
- **`authRevision` 竞态保护**：为 `importWholeCurrentFavFolder`、`confirmBatchSubscribedImport` 及弹窗内刷新目录补齐 `authRevision` 校验；账号登出或切换时立即中止后续循环，不回写脏状态。
- **运行中弹窗防误关**：在 `registerModal("batchSubscribedModal")` 中支持拦截关闭（`canClose: () => !batchSubState.running`），或提供「取消剩余」按钮以安全中止队列。
- **跨 BV 合集副标题修正**：`web/app.js` 曲库/队列条目副标题对携带 `collectionId` 的条目不拼接误导性的 `BV1xxx P5`，仅对真正同 BV 多 P 显示 `P{n}`。

#### 3. macOS 前端与 WKWebView 适配
- **平台检测与文案自适应**：检测 `navigator.platform` / `navigator.userAgent`（或由 Tauri `get_bridge_config` / `get_platform_info` 返回 `platform: "windows" | "macos"`）：
  - 外部 `yt-dlp` 设置区（`web/index.html:725-727`、`web/app.js:1548-1552`）：macOS 下显示 `yt-dlp`（placeholder 如 `/opt/homebrew/bin/yt-dlp`），移除「仅支持 `.exe`」的 Windows 专属表述；Windows 维持原状。
  - 快捷键提示文案：macOS 下将 `Ctrl` 显示为 `⌘` / `Control+Option`，与系统习惯一致。
- **WKWebView 实机兼容核查项**：
  - 音频连续后台切歌（窗口隐藏/失焦/锁屏场景下 `audio.play()` 是否受 Safari/WKWebView 自动播放策略拦截）；
  - `-apple-system, BlinkMacSystemFont, "PingFang SC"` 字体栈与细滚动条表现；
  - `backdrop-filter` 在 macOS Retina 屏上的帧率与滚动流畅度；
  - `Cmd+C / Cmd+V / Cmd+A / Cmd+Z` 在所有 `<input>` / `<textarea>` 中的原生行为（依赖 `setup_macos_app_menu` 的 `Edit` 菜单）。

---

### 5.3 macOS 桌面壳架构升级（`desktop/src-tauri` + `biliwave-core::update`）

#### 1. 平台化凭据存储改造（替换合作者手写加密）
- 将 `desktop/src-tauri/src/dpapi.rs` 职责理顺（保留 `dpapi.rs` 作为 Windows DPAPI 实现，新增 `desktop/src-tauri/src/credentials.rs` 作为跨平台入口，或在 `dpapi.rs` 内严格拆分平台实现并去掉伪 `DpapiError::Win32`）：
  - **Windows**：维持现有 Win32 `CryptProtectData` / `CryptUnprotectData` 零改动。
  - **macOS（按 D-01）**：
    - 使用经过审计的标准 AEAD（`chacha20poly1305` 或 `aes-gcm` + `getrandom`），彻底移除手写 HMAC-CTR 加密；
    - 主密钥存储优先接入 macOS Keychain（`security-framework`），支持检测 ad-hoc / 无 Keychain 访问场景并回退到 `0600` 权限主密钥文件；
    - 错误类型升级为平台中立错误枚举（如 `PlatformCredentialError`）；
    - **测试隔离硬约束**：单元测试强制使用独立临时目录与独立密钥实例，绝不读写开发者真实 `~/Library/Application Support/BiliWave`。

#### 2. Tauri 配置平台隔离
- `desktop/src-tauri/tauri.conf.json`：
  - 将 `icons/icon.icns` 加入 `bundle.icon`；
  - 保持 `"targets": ["nsis"]`（或由各平台脚本显式传参），防止 Windows 直接执行 `npx tauri build` 因 `"app"` 目标失败。
- 新增 **`desktop/src-tauri/tauri.macos.conf.json`**（Tauri v2 自动按平台合并或由 `build_macos.sh` 通过 `--config` 指定）：
  - `bundle.targets`: `["app", "dmg"]`
  - `bundle.macOS.minimumSystemVersion`: `"12.0"`（macOS Monterey 及以上，兼顾 WKWebView 现代特性与常见机型）
  - `bundle.macOS.dmg`: 配置窗口尺寸与 `BiliWave.app` → `/Applications` 拖拽布局
  - 确认 `LICENSE`、`NOTICE` 进入 `BiliWave.app/Contents/Resources/`

#### 3. macOS 桌面集成细节补齐
- **原生菜单栏与 Dock 重开**：吸收合作者 `setup_macos_app_menu`（中文应用菜单 / 编辑菜单 / 窗口菜单、`Cmd+Q` 优雅刷盘退出、`Cmd+0` 唤出主窗口）与 `RunEvent::Reopen`（点击 Dock 恢复隐藏窗口）。
- **数据与便携目录（同步更新 ADR-004）**：
  - 安装模式：数据目录 `~/Library/Application Support/BiliWave`，缓存目录 `~/Library/Caches/BiliWave/cache`（复用合作者 `resolve_platform_dirs` 的 `cache_dir()` 优先逻辑，避免写进 Windows 语义的 `LOCALAPPDATA`）。
  - 便携模式：沿用合作者对 `BiliWave.app/Contents/MacOS` 上溯 3 级检测 `.app` 同级 `portable.flag` 的设计。
- **托盘与快捷键核查**：
  - `tray.rs`：核查 macOS 菜单栏点击交互（macOS 上推荐设 `show_menu_on_left_click(true)` 避免左键同时触发菜单与窗口切换闪烁），使用清晰适配暗/亮菜单栏的图标。
  - `shortcuts.rs`：验证 macOS 下注册冲突与无辅助功能权限时的优雅降级；状态返回中按平台给出可读快捷键标签。

#### 4. 应用内检查更新全链路支持 macOS（补齐重大缺口）
- **`crates/biliwave-core/src/update.rs`**：
  - `UpdateTarget` 新增 `MacosArm64`（`BiliWave_<ver>_macos-aarch64.dmg`）与 `MacosX64`（`BiliWave_<ver>_macos-x64.dmg`）（若 D-02 选 B 则为 `MacosUniversal`）。
  - 同步更新 `UpdateTarget::parse`、`expected_asset_name`、`asset_suffix` 与单测。
- **`desktop/src-tauri/src/lib.rs`**：
  - `update_target_for_runtime_mode` 按 `cfg(target_os = "macos")` + `cfg(target_arch = "aarch64" | "x86_64")` 返回正确 `UpdateTarget`。
  - `sanitize_update_asset_name` 在 macOS 下允许 `.dmg` 扩展名；`resolve_update_download_dir` 在 macOS 下使用受管缓存子目录（不依赖 `LOCALAPPDATA`）。
  - 保留 `launch_windows_update` IPC 命令名兼容（或新增别名 `launch_desktop_update` 保持前端零破坏）：在 macOS 完成磁盘文件二次 SHA-256 校验后，执行 `open <verified_path>` 挂载 `.dmg`（便携模式下 `open -R <verified_path>` 在 Finder 中定位），并提示用户将新版 `BiliWave.app` 拖入「应用程序」覆盖更新。

---

### 5.4 构建脚本、CI 门禁、Release 流水线与文档

#### 1. 新增 macOS 构建与验收脚本
- **`scripts/build_macos.sh`**（Bash，支持 `--target aarch64-apple-darwin | x86_64-apple-darwin`、`--output-dir dist`、`--skip-build`）：
  1. 从根 `Cargo.toml` / `tauri.conf.json` 读取版本号，校验一致；
  2. 执行 `npx tauri build --config src-tauri/tauri.macos.conf.json --target <target> --bundles app,dmg`；
  3. 若未配置 Apple Developer 签名环境变量，对 `.app` 执行 `codesign --force --deep --sign -` ad-hoc 签名并重新打包/校验 `.dmg`；
  4. 校验 `BiliWave.app/Contents/Resources/LICENSE`、`NOTICE` 与 `Info.plist` 中的 `CFBundleShortVersionString`、`NSHumanReadableCopyright`；
  5. 产出标准命名文件 `dist/BiliWave_<ver>_macos-<arch>.dmg`（及 `dist/build-manifest-macos-<arch>.json`）。
- **`scripts/release_checksums.ps1`**：
  - 将 `$AllowedExts` 从 `@(".exe", ".zip", ".apk", ".aab", ".msi")` 扩展为包含 **`.dmg`**。
- **`scripts/check_versions.ps1`**：
  - 校验 `desktop/src-tauri/icons/icon.icns` 存在且非空、校验 `tauri.macos.conf.json` 为合法 JSON 且未与主 `tauri.conf.json` 产生版本冲突。

#### 2. GitHub Actions CI & Release 流水线升级
- **`.github/workflows/ci.yml`**：
  - 新增 `macos-desktop-check` job（`runs-on: macos-latest`）：执行 `cargo check --workspace`、`cargo test --manifest-path desktop/src-tauri/Cargo.toml` 与 `bash -n scripts/build_macos.sh` 语法检查，确保任何 Windows 侧提交不会破坏 macOS 编译与单测。
- **`.github/workflows/release.yml`**：
  - 新增 `build-macos` 矩阵 job：
    - `macos-14` / `macos-latest` 构建 `aarch64-apple-darwin` → `BiliWave_<ver>_macos-aarch64.dmg`
    - `macos-latest`（或 `macos-13` / 交叉编译目标 `x86_64-apple-darwin`）→ `BiliWave_<ver>_macos-x64.dmg`
    - 预留可选 Apple Developer 签名与公证 Secrets 条件步骤（未配置时自动走 ad-hoc 签名）；
    - 上传 `macos-artifacts`。
  - `publish-release` job：
    - `needs` 加入 `build-macos`；
    - 下载 `macos-artifacts` 至 `dist/`；
    - 调用升级后的 `release_checksums.ps1` 生成涵盖 Windows + macOS + Android 的统一 `SHA256SUMS.txt`；
    - `softprops/action-gh-release` 附带两个 macOS `.dmg` 资产。

#### 3. 规范与对外文档同步
- `doc/adr/ADR-003-local-security-and-credential-seam.md`：补充 macOS 凭据接缝决策（D-01）。
- `doc/adr/ADR-004-data-dirs-and-packaging-policy.md`：补充 macOS 数据目录、便携模式、`.dmg` 分发与签名口径（D-02、D-03）。
- `README.md`：补充 macOS 下载入口、最低系统版本（macOS 12.0+）、首次打开 Gatekeeper 放行命令（`xattr -dr com.apple.quarantine`）、本地源码构建步骤及新功能说明（订阅合集/收藏夹/批量解析）。
- `AGENTS.md`：更新「架构定位」中 `desktop/` 为 Windows + macOS Tauri v2 桌面壳，并补充 macOS 常用构建与验证命令。
- `CHANGELOG.md`：补充 `v3.1.0` 变更记录。

---

## 6. 分批实施路线图与验收门禁

严格遵循「小批次串行推进，每批通过行为级验收再进下一批」原则，共拆 **6 个批次（Batch M1 ～ M6）**：

| 批次 | 主题 | 涉及文件 | 依赖 | 行为级验收门禁（必跑） |
|---|---|---|---|---|
| **M1** | **核心解析与后端合入 + 隐患修复**（订阅合集/收藏夹、合集/系列链接、多行批量、并发补 `cid`、杂链防误吞、`ensure_cid` 隔离、按 D-05 回挂合集） | `crates/biliwave-core/src/{bilibili.rs, bilibili/client.rs, library.rs, lib.rs}`<br>`crates/biliwave-server/src/handlers/{extras.rs, library.rs, media.rs}`<br>`crates/biliwave-server/tests/crud_and_routes.rs` | D-05 确认 | 1. `cargo test --workspace` 全绿（含新增端到端与 3 类边界回归测试）<br>2. `pytest -q tests/contract --target=python` 与 `--target=rust` 双跑全绿，38 路由快照零漂移 |
| **M2** | **桌面前端合入 + 竞态与跨平台文案加固**（分类条、导入整套、批量合集弹窗、`ugc_season` 切换、多行输入、`authRevision` 防护、防误关、平台自适应 `yt-dlp` / 快捷键文案） | `web/{index.html, app.js, style.css, js/core.js}`<br>`tests/web/{test_favorites_view.mjs, test_library_collections.mjs, test_queue_and_core.mjs}` | M1 完成、D-04 确认 | 1. `node --check` 全部 `web/**/*.js` 0 错<br>2. `node --test tests/web/*.mjs` 全绿（扩充 `looksLikeVideoInput`、订阅合集分类、`authRevision` 竞态、批量运行防关闭用例）<br>3. Windows 本地启动桌面壳实测收藏夹/合集导入交互与 UI 无遮挡 |
| **M3** | **macOS 桌面壳核心适配与规范凭据存储**（AEAD + Keychain/降级凭据模块、原生菜单栏、Dock Reopen、`.app` 便携与缓存目录、`tray.rs`/`shortcuts.rs` 兼容、引入 `icon.icns`） | `desktop/src-tauri/{Cargo.toml, tauri.conf.json, tauri.macos.conf.json, icons/icon.icns}`<br>`desktop/src-tauri/src/{dpapi.rs, credentials.rs, lib.rs, tray.rs, shortcuts.rs}` | D-01 确认 | 1. `cargo test --manifest-path desktop/src-tauri/Cargo.toml`（Windows 全绿，且凭据测试仅写 `tmp_path`）<br>2. macOS（本地或 CI `macos-latest`）编译 `desktop/src-tauri` 与全量单测全绿 |
| **M4** | **应用内更新全链路支持 macOS**（`UpdateTarget` 扩展 macOS 资产、macOS 受管更新目录、SHA-256 复检后 `open` 挂载 `.dmg` / Finder 定位、前端更新提示适配） | `crates/biliwave-core/src/update.rs`<br>`desktop/src-tauri/src/lib.rs`<br>`web/app.js` | M3 完成、D-02 确认 | 1. `cargo test -p biliwave-core update::` 覆盖 macOS 资产匹配、SHA-256 拒绝无校验和下载与非法域名拦截<br>2. `cargo test --manifest-path desktop/src-tauri/Cargo.toml` 覆盖 `.dmg` 文件名清洗与受管路径校验 |
| **M5** | **macOS 构建脚本、CI 门禁与 Release 流水线**（`build_macos.sh`、`release_checksums.ps1` 支持 `.dmg`、`check_versions.ps1` 校验、`ci.yml` + `release.yml` 接入 macOS） | `scripts/{build_macos.sh, release_checksums.ps1, check_versions.ps1}`<br>`.github/workflows/{ci.yml, release.yml}` | M3–M4 完成、D-02/D-03 确认 | 1. `.\scripts\check_versions.ps1` 全绿<br>2. PowerShell AST 检查与 `bash -n scripts/build_macos.sh` 全绿<br>3. GitHub Actions `ci.yml`（Windows + macOS + Android）全绿；`release.yml` `workflow_dispatch` 干跑产出完整双架构 `.dmg` 与含 `.dmg` 的 `SHA256SUMS.txt` |
| **M6** | **文档/ADR 更新、实机验收与 `v3.1.0` 发版**（同步 ADR-003/004、README、AGENTS、CHANGELOG；macOS 实机验收；升级版本号并打 Tag 发版；清理 `合作者文件/`） | `doc/adr/{ADR-003*, ADR-004*}`<br>`doc/README.md`、`README.md`、`AGENTS.md`、`CHANGELOG.md` | M1–M5 全部通过 | 1. Windows 干净环境 `.\scripts\verify_windows.ps1` 通过<br>2. macOS 实机验收（安装 `.dmg`、Gatekeeper 放行、首次启动/扫码登录重启保活、复制粘贴、托盘/Dock 重开、后台连播、订阅合集整套导入、检查更新）<br>3. 归档本计划至 `doc/README.md`「已完成归档」，确认后清理 `合作者文件/` |

---

## 7. 风险矩阵与未实测项说明

| 风险项 | 等级 | 影响 | 缓解措施 |
|---|---|---|---|
| 未公证 macOS `.dmg` 被 Gatekeeper 拦截 | 高 | 普通 macOS 用户双击可能看到「已损坏 / 无法验证开发者」 | 执行 ad-hoc 签名；在 README、GitHub Release 说明页醒目列出 `xattr -dr com.apple.quarantine` 放行命令；CI 预留正式签名/公证 Secrets 钩子 |
| macOS WKWebView 后台/隐藏窗口音频切歌被系统节流 | 中 | 最小化到托盘后自动切下一首可能暂停 | M6 macOS 实机专项验证切歌与锁屏续航；必要时通过 Tauri 侧状态或 WKWebView 音频会话策略调优 |
| 一次批量勾选数十个大合集触发 B 站 `-412` / `-799` | 中 | 后半程拉取或 `cid` 补齐失败 | M1 翻页加 `120ms` 退避、保留 `Semaphore(4)` 并发上限，前端汇总失败列表并支持仅重试未完成项 |
| Windows 侧开发无本地 macOS 机器验证编译 | 中 | Windows 改动不慎破坏 `#[cfg(target_os = "macos")]` 编译 | M5 在 `ci.yml` 强制启用 `macos-latest` 编译与单测门禁，每次 PR/Push 自动兜底 |
| 方案估值数据待实测 | 低 | 文中 macOS `.dmg` 体积（4–7 MB 方案估值）尚未在 CI 正式编译测得 | M5 `release.yml` 产出首份 `.dmg` 后以实际字节数回填 `ADR-004` 与交付记录 |

---

## 8. 合作者目录清理约定

- 在 M1–M3 完成合入与验收前，保持 `C:\Users\yusen\Downloads\BiliWave\合作者文件\` 只读不动，方便随时对照细节（该目录保持未跟踪状态，绝不 `git add`）。
- 待 M6 验收通过后，由维护者确认并删除 `合作者文件/` 目录，保持工作区干净。
