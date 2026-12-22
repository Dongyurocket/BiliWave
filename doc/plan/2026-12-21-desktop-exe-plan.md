# BiliWave 独立桌面应用（`.exe`）与安卓端跨端二次开发计划方案

- **文档版本**：v2.0（2026-12-22 修订：拍板采用**路线 B —— 共享 Rust 核心 `biliwave-core` + Windows Tauri v2 + Android Kotlin/Compose/Media3**）
- **文档状态**：**Phase 0–5 全部完成并验收通过**（2026-12-22）；详细实测数据与产物校验见 [2026-12-22-route-b-v2-delivery.md](../changes/2026-12-22-route-b-v2-delivery.md)；原 `server.py` 与 `launcher.cs` 保持只读未改
- **适用仓库**：`BiliWave`（基于 `v1.0.0` / commit `f6492fa` 的二次开发分支）
- **核心目标**：
  1. **近期主目标（Windows 桌面版）**：交付**免装 Python、双击 `.exe` 直接运行、体量 <10 MB、生命周期完全闭环**的轻量独立 Windows 桌面应用。
  2. **中长期目标（Android 原生版）**：复用同一套 Rust 业务核心 `biliwave-core`，交付支持**后台不断流、锁屏播控、蓝牙切歌与来电焦点管理**的原生 Android 听歌客户端（`.apk`）。

---

## 1. 现状诊断与核心缺口

基于现有仓库源码（`launcher.cs`、`server.py`、`run.bat`、`web/`）核实的现状与痛点如下：

| 维度 | 当前实现（v1.0.0） | 桌面化与跨端核心缺口 |
| :--- | :--- | :--- |
| **启动与运行形态** | `BiliWave.exe`（73 KB）由 `launcher.cs` 编译，仅负责寻找本机 Python、后台拉起 `server.py` 并调用 `msedge.exe --app=http://127.0.0.1:18790` | **非独立应用**：干净的 Windows 机器无法直接双击运行，必须安装 Python 3.10+ 与 `aiohttp`/`qrcode` 依赖 |
| **进程生命周期** | `launcher.cs` 拉起 `pythonw.exe` 后直接退出；`server.py` 无关闭端点或父进程心跳 | **僵尸进程残留**：关闭窗口后 `pythonw.exe` 仍在后台常驻占用内存与 `18790` 端口 |
| **端口与实例管理** | 固定探测 `127.0.0.1:18790`，端口开放即误判服务已就绪（`launcher.cs:104-140`） | 端口被其他软件占用时直接白屏；缺少单实例唤醒，重复双击多开窗口 |
| **桌面原生体验** | 依赖外置 Edge/Chrome `--app` 壳 | 缺少系统托盘（关闭最小化到托盘保持播放）、托盘播控、全局快捷键、窗口状态记忆 |
| **数据目录与权限** | `server.py:39-46` 写死 `DATA_DIR = BASE_DIR / "data"` | 安装到 `C:\Program Files\` 会因 UAC 无写权限报错；未区分安装模式与便携模式 |
| **本地安全边界** | 监听 `127.0.0.1:18790` 无会话鉴权，多处响应携带 `Access-Control-Allow-Origin: *`；B 站 `sessdata` / `biliJct` 明文存入 `data/library.json` | 本机任意浏览器标签页可跨站访问本地 API；Cookie 明文落盘在同步/分享时存在泄露风险 |
| **跨端能力与测试** | 单体 `server.py`（2,587 行、38 条路由，含 `aiohttp`/`qrcode` 与可选 `yt-dlp`/`faster-whisper`）；全仓库**零自动化测试** | Python Sidecar 无法平滑落地 Android（受 SELinux/W^X 与打包体量限制），且缺乏回归测试安全网 |

**有利条件（支撑路线 B 直接迁移 Rust 核心）**：
1. **前端零耦合**：`web/`（`index.html` 41 KB + `app.js` 102 KB + `style.css` 61 KB）是零框架、零构建的纯静态资源，且零 `localStorage`/`sessionStorage` 依赖，全部状态由后端 REST API 维护——只要 Rust 内嵌服务保持 38 条路由契约兼容，桌面端前端几乎无需重写。
2. **后端边界清晰**：`server.py` 核心逻辑完全是纯 HTTP/JSON、WBI 签名（MD5）、DASH URL 解析、Range 流代理、LRC/SRT 歌词处理与 JSON 持久化，无重度 Python 生态强绑定；原 `server.py` 可直接作为迁移期的**行为对照基线（Reference Oracle）**。

---

## 2. 已拍板技术路线（路线 B）与方案对比

### 2.1 路线对比（体量与内存均为方案估值）

| 路线 | 架构形态 | 代码复用 | 桌面/移动体验 | 体量（方案估值） | 决策状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **路线 B（已选定主方案）** | **共享 Rust 核心 `biliwave-core`**<br>• Windows：Tauri v2（WebView2 + 进程内 `axum` 服务）<br>• Android：Kotlin + Jetpack Compose + AndroidX Media3（UniFFI 调 `biliwave-core`） | 核心业务 **~80–90% 复用**；双端 UI 各自发挥原生优势 | **双端最优**：Windows 无 Sidecar 残留、秒开低误报；Android 真原生锁屏/蓝牙/后台不断流 | **实测值**：Win 安装包 **2.57 MB** / 便携 ZIP **3.19 MB** / 单体 EXE **6.91 MB**，主进程内存 **38.42 MB**（WebView2 135.99 MB），冷启动 **305 ms**；Android Release APK **17.73 MB**（原方案估值：Win 5–9 MB / APK 12–20 MB） | **✅ 已完成验收** |
| 路线 A（已放弃） | Windows 先走 Tauri v2 + Python Sidecar，二期再迁 Rust | 阶段 1 需额外维护 PyInstaller/Nuitka 打包，阶段 2 仍要重写后端 | Windows 存在 Sidecar 进程管理与杀软误报成本 | Win ~18–28 MB（含 Python 运行时） | 放弃 |
| 路线 C（备选参考） | Windows 与 Android 共用 Tauri v2 + 响应式 `web/` + Android Media3 插件 | UI + 逻辑 ~85% 复用 | 手机端交互与手势质感弱于纯 Compose，仍需写 Kotlin Media3 插件 | Win ~5–9 MB / APK ~12–18 MB | 备选 |
| 其他（Electron / pywebview / .NET） | Electron 过重（>90 MB）；pywebview/C# 无法向 Android 复用核心 | 无法覆盖双端共享核心目标 | — | Electron 安装包 ~90–130 MB | 放弃 |

### 2.2 为什么在 Windows 端保留「进程内 `axum` 本地服务」

在路线 B 中，Windows Tauri 应用内部直接运行一个**同进程 Tokio 异步 `axum` HTTP 服务**（监听 `127.0.0.1:0` 动态端口 + 32 字节一次性会话 Token），而不是把所有音频流改写成 Tauri 自定义协议：
1. **前端零重写**：`web/app.js` 现有 38 条 `/api/*` 调用与 `<audio>`/`<video>`/`<img>` URL 几乎原样保留。
2. **Range 拖拽毫秒锁相稳定**：WebView2 对自定义协议的 HTTP 206 Partial Content（大体积 FLAC / 4K MV 双流拖拽）兼容性不如标准回环 HTTP 服务稳定；进程内 `axum` 可完美支持流式 Range 代理与边播边缓存。
3. **绝对零僵尸进程**：服务运行在 `BiliWave.exe` 同一进程内，应用退出即立刻释放端口与内存，彻底消灭 Sidecar 孤儿进程与跨进程通信复杂度。

### 2.3 双端共享核心系统架构

```mermaid
flowchart TB
    subgraph Core["crates/biliwave-core (纯 Rust 跨平台核心，无平台 GUI 依赖)"]
        WBI["wbi (Mixin Key 缓存 + 参数签名)"]
        Bili["bilibili (WBI 搜索/推荐/UP/收藏夹/扫码/DASH 解析/拆章)"]
        Lyrics["lyrics (CC 字幕 / 网易云 / LRCLIB / LRC-SRT 解析)"]
        Store["library (LibraryStore JSON v1 兼容 + 智能洗歌名)"]
        Cache["cache (音视频/封面/歌词缓存 + LRU 容量控制)"]
        CredTrait["CredentialStore Trait (平台凭据加密接缝)"]
    end

    subgraph Win["Windows 桌面端 (desktop/ · Tauri v2)"]
        TauriShell["BiliWave.exe (WebView2 + 系统托盘 + 单实例 + 快捷键)"]
        Axum["crates/biliwave-server (进程内 axum · 127.0.0.1:0 + Token)"]
        WebUI["web/ (现有 Apple 液态玻璃静态前端，薄 Token 适配)"]
        WinCred["Windows DPAPI 凭据实现"]
        TauriShell --> WebUI
        TauriShell --> Axum
        WebUI <-->|"HTTP Range + X-BiliWave-Token"| Axum
        Axum --> Core
        WinCred -.-> CredTrait
    end

    subgraph Android["Android 原生端 (android/ · Kotlin + Compose + Media3)"]
        ComposeUI["Jetpack Compose 移动端界面 (播放页/歌单/发现/歌词)"]
        Media3["AndroidX Media3 (ExoPlayer + MediaSessionService 后台播控)"]
        UniFFI["crates/biliwave-ffi (UniFFI -> .so + Kotlin 绑定)"]
        AndCred["Android Keystore 凭据实现"]
        ComposeUI --> Media3
        ComposeUI --> UniFFI
        Media3 -->|"直连 B 站 DASH 流 (带 Header) / 本地缓存"| UniFFI
        UniFFI --> Core
        AndCred -.-> CredTrait
    end
```

### 2.4 Windows 端进程内启动与退出时序

```mermaid
sequenceDiagram
    participant User as 用户
    participant App as BiliWave.exe (Tauri 主进程)
    participant Server as 进程内 axum 任务 (Tokio)
    participant WV as WebView2 窗口

    User->>App: 双击 BiliWave.exe
    App->>App: 单实例检查（若已运行则唤醒旧窗口并退出）
    App->>App: 识别便携模式 (portable.flag) 或安装模式 (%APPDATA%/%LOCALAPPDATA%)
    App->>App: 生成 32B 随机 Token + 绑定 127.0.0.1:0 获取实际端口
    App->>Server: 在主进程 Tokio Runtime 中启动 axum 服务（兼容加载旧 library.json）
    App->>WV: 打开主窗口，注入服务地址与会话 Token
    User->>WV: 点击右上角关闭按钮
    WV->>App: 拦截 CloseRequested -> 隐藏至系统托盘（播放继续）
    User->>App: 托盘右键「退出」
    App->>Server: 触发 CancellationToken -> 取消后台缓存并原子刷盘
    App->>App: 释放托盘与锁，进程干净退出（零残留子进程）
```

---

## 3. 决策记录与剩余待确认项

### 已确认决策（2026-12-22 全部拍板）
- **D1 架构主路线**：采用**路线 B** —— 以 Rust `biliwave-core` 为双端共享核心；Windows 端采用 Tauri v2 + WebView2 + 进程内 `axum` 服务（彻底免 Python Sidecar）；Android 端采用 Kotlin + Jetpack Compose + AndroidX Media3 + UniFFI 复用同一 Rust 核心。开发节奏为**先高质量交付 Windows `.exe`，再推进 Android `.apk`**。
- **D2 Windows 默认分发形态**：双形态发布 —— ① **NSIS 安装包**（数据落 `%APPDATA%\BiliWave` 与 `%LOCALAPPDATA%\BiliWave\cache`）；② **绿色便携版**（同目录放 `portable.flag`，数据就地存 `./data`）。
- **D3 关闭主窗口默认行为**：默认**最小化到系统托盘**继续播放，设置面板提供「最小化到托盘 / 直接退出」切换。
- **D4 可选重依赖处理**：`yt-dlp` 与 `faster-whisper` **不打入主包**；Windows 保留外部 `yt-dlp.exe` 路径配置位，Android 首版聚焦纯 B 站 + 本地音频。
- **D5 窗口外观与 Android 最低版本**：Windows 保留轻量原生/自绘拖拽栏保证 visual-parity；Android 目标 `minSdk = 26`（Android 8.0+），首版主包以 `arm64-v8a` 为主。

上述决策已沉淀为 `doc/adr/ADR-001~004.md`。

---

## 4. 工程结构设计与核心改造要点

### 4.1 仓库目录布局规划（Cargo Workspace + 多端隔离）

```text
BiliWave/
├── Cargo.toml                  # Rust Workspace 根配置
├── crates/
│   ├── biliwave-core/          # 纯 Rust 跨平台核心（WBI/B站解析/歌词/曲库/缓存/凭据抽象）
│   ├── biliwave-server/        # 本地 axum HTTP 服务（38 路由契约 + Range 代理 + Token 鉴权）
│   └── biliwave-ffi/           # UniFFI 跨语言导出层（供 Android Kotlin 调用，Phase 4 启用）
├── desktop/                    # Windows Tauri v2 桌面壳（src-tauri/、托盘、单实例、打包配置）
├── android/                    # Android 原生工程（Kotlin + Jetpack Compose + Media3，Phase 4–5）
├── web/                        # 现有 Apple 液态玻璃静态前端（仅做最薄 Token/外部链接适配）
├── tests/                      # Python 基线契约测试 + Rust vs Python 一致性对照测试
├── scripts/                    # 构建、契约回归、打包与干净环境验收脚本
├── doc/                        # 规划方案、ADR 与变更记录
│   ├── README.md
│   ├── plan/
│   ├── adr/                    # Phase 0 建立（ADR-001~004）
│   └── changes/
├── server.py                   # 保留原 v1.0.0 Python 后端作为只读行为基线与契约对照
└── README.md
```

### 4.2 关键技术设计要点

1. **`biliwave-core` 跨平台纯净约束（为 Android 扫清障碍）**：
   - HTTP 客户端强制使用 **`reqwest` + `rustls-tls`**（禁用 OpenSSL 动态链接），确保 Windows MSVC 与 Android NDK (`aarch64-linux-android`) 编译零外部 SSL 依赖。
   - 严格区分平台无关逻辑与平台适配器：路径解析（`AppPaths`）、凭据加解密（`CredentialStore` trait：Windows 用 DPAPI、Android 用 EncryptedSharedPreferences/Keystore）、日志输出全部通过清晰接缝注入 `biliwave-core`。
   - `library.json` 与 `v1.0.0` Schema 保持 **100% 向前兼容**（`version: 1`、`tracks`、`playlists`、`settings`），支持直接读取原版用户的旧曲库与歌单；写入采用「临时文件 + 原子替换」防断电损坏。
2. **契约一致性迁移策略（拒绝凭感觉重写 2,587 行）**：
   - 将原 `server.py` 的 38 条路由按领域拆为 5 组契约测试（① 曲库/歌单/设置/洗歌名；② WBI 签名/搜索/推荐/UP/收藏夹；③ 扫码与 Cookie 认证；④ 歌词多源匹配与解析；⑤ DASH 音视频流解析、Range 代理与缓存淘汰）。
   - 每迁完一组 Rust 模块，用同一套测试分别打向 `server.py`（基线）与 `biliwave-server`（Rust）核对字段形状与状态码，确保零行为回退。
3. **本地安全边界加固**：
   - `biliwave-server` 仅监听 `127.0.0.1:0`（随机空闲端口），所有 `/api/*` 写/敏感接口校验一次性 `X-BiliWave-Token`；`<audio>`/`<video>`/`<img>` 媒体流路由使用短时签名查询参数或同源 HttpOnly 会话 Cookie 校验；收紧 CORS 拒绝公网页面跨站访问。
   - 敏感 Cookie 字段（`sessdata`、`biliJct`）落盘走平台安全存储（Windows DPAPI / Android Keystore），日志与导出数据自动脱敏。
4. **Windows 原生桌面能力（Phase 2–3）**：
   - 系统托盘（左键显示/隐藏、右键显示当前曲目与播放控制）、单实例锁（再次双击唤起已有窗口）、窗口尺寸/位置记忆、外部链接安全跳转。
   - 专项验证 WebView2 下 `navigator.mediaSession` 与 Windows SMTC（锁屏/音量弹窗播控卡片）联动；若托盘隐藏后热键受限，补 `tauri-plugin-global-shortcut`。
   - 视频流编解码兜底：针对未安装 HEVC 扩展的 Windows 环境，MV 默认优先 AVC（H.264）流并在解码失败时自动降级。
5. **Android 原生端关键架构（Phase 4–5）**：
   - **播放内核**：AndroidX Media3 `ExoPlayer` + `MediaSessionService`（前台通知栏常驻播控、息屏不断流、蓝牙 AVRCP 切歌、AudioFocus 来电/语音自动暂停与恢复、拔出耳机自动暂停）。
   - **流与缓存策略**：优先由 ExoPlayer 通过自定义 `HttpDataSource` 携带 B 站请求头直连播放，或配合 `biliwave-core` 缓存调度写入应用缓存目录实现边播边缓存。
   - **移动端体验适配**：Jetpack Compose 重构手机端单手交互（底部迷你播放条 + 上滑全屏沉浸页 + 大字滚动双语歌词 + 歌单/收藏夹/扫码登录 + 分享 intent 直接接收 B 站链接一键导入）。
   - **双端数据互通（Phase 5 可选加分项）**：统一使用 `library.json` 导出/导入歌单包（自动脱敏 Cookie），方便 Windows 与 Android 之间迁移歌单。

---

## 5. 分阶段实施路线与验收门禁

遵循“串行小批次推进、每批以行为级实测证据过门禁再进下一批”的纪律：

| 阶段 | 批次目标 | 核心交付物 | 行为级验收标准（Gate） |
| :--- | :--- | :--- | :--- |
| **Phase 0：拍板、基线与工程骨架** | 确认 4 项细节；创建 `AGENTS.md`、`GLOSSARY.md`、`doc/adr/`；初始化 Cargo Workspace 与 `server.py` 契约基线测试 | `Cargo.toml`、`doc/adr/ADR-001~004.md`、`AGENTS.md`、`tests/contract/` | `cargo check` 通过；针对现有 `server.py` 的基线契约测试跑绿并冻结快照 |
| **Phase 1：Rust 共享核心 `biliwave-core` + `biliwave-server`** | 分 4–5 个小批依次迁移：存储与路径 → WBI 与 B 站解析/登录/搜索 → 歌词系统 → Range 流代理与缓存 → 安全鉴权与优雅退出 | `crates/biliwave-core`、`crates/biliwave-server`、全量 Rust 单测 + 契约对照测试 | ① `cargo test` 全绿；② 38 条路由契约回归与基线一致；③ 无 Token 请求被拦截（401/403）；④ 旧版 `data/library.json` 无损读取；⑤ 可直接带 `web/` 完整听歌、看 MV、读歌词 |
| **Phase 2：Windows Tauri v2 桌面壳与系统能力** | 搭建 `desktop/` Tauri v2 壳嵌入 `biliwave-server`；薄适配 `web/` Token 传递；接入托盘、单实例、窗口状态、外部链接与媒体键验证 | `desktop/src-tauri/*`、`web/` 最小改动、视觉一致性核对记录 | ① 直接运行 `BiliWave.exe` 呈现液态玻璃 UI（视觉无回归）；② 重复启动唤醒旧窗口；③ 关闭进托盘音乐不中断；④ 退出后任务管理器确认零残留进程；⑤ 实测 B 站音频/Hi-Res/MV 播放与系统媒体键 |
| **Phase 3：Windows 独立 `.exe` 打包与干净环境验收** | 配置 NSIS 安装包与绿色便携版构建脚本；沉淀 BiliWave 专属自动验收脚本；在**无 Python 环境的干净 Windows**实测交付 | `scripts/build_windows.ps1`、`BiliWave-setup.exe`、`BiliWave-portable.zip`、发版实测报告 | ① 无 Python 干净环境双击直接运行播歌；② 安装版写 `%APPDATA%/%LOCALAPPDATA%`，便携版写 `./data`；③ 实测记录安装包体量、冷启动耗时与常驻内存并核对 SHA-256 |
| **Phase 4：Android 原生骨架与 `biliwave-ffi` 桥接** | 安装 Android SDK/NDK 与 Rust `aarch64-linux-android` 目标；搭建 `crates/biliwave-ffi`（UniFFI）与 `android/` Compose + Media3 最小可播闭环 | `crates/biliwave-ffi`、`android/` 工程、最小可播 `.apk` | ① `cargo-ndk` 成功编译 `arm64-v8a` `.so`；② Android 模拟器/真机通过 `biliwave-ffi` 解析 B 站链接并由 Media3 出声；③ **锁屏 3 分钟不断流**、通知栏切歌与 AudioFocus 暂停实测通过 |
| **Phase 5：Android 完整功能、体验打磨与打包发布** | 补齐扫码登录、收藏夹导入、发现页/搜索、双语滚动歌词、歌单管理、分享意图导入、本地音频与缓存清理；生成签名 Release APK | 完整版 `BiliWave-android-arm64.apk`、双端歌单导入/导出验证 | ① 真机/AVD 全流程回归通过；② 后台播控/蓝牙/低电量场景稳定；③ APK 体积与冷启动实测达标并写入发布说明 |

> **本机环境现状核实（2026-12-22）**：
> - **Windows 阶段（Phase 0–3）已就绪**：`rustc 1.100.1`、`rustup`、`Node v24.22.3`、`Python 3.12.10`（基线对照用），仅需在开工时安装 Tauri CLI（`cargo install tauri-cli` 或局部 devDependency）。
> - **Android 阶段（Phase 4–5）待按需补齐**：当前已装 `java`/`javac`，尚未安装 Android SDK / NDK / ADB 及 Rust `aarch64-linux-android` target；进入 Phase 4 时可通过本机已配的 `android-cli` 技能一键补装 SDK/AVD 并配置 `rustup target add aarch64-linux-android`。

---

## 6. 风险与对策清单

| 风险项 | 影响范围 | 缓解对策 |
| :--- | :--- | :--- |
| **Rust 迁移 2,587 行 `server.py` 细节遗漏** | Phase 1 | 保留 `server.py` 作为只读基线，按领域分批迁移并用同一套 HTTP 契约测试双跑比对；拒绝一次性全量重写 |
| **Windows WebView2 下 HEVC / 4K MV 黑屏** | Phase 2–3 | 视频流选择默认优先 AVC（H.264），并在前端捕获解码错误后自动回退清晰度/编码 |
| **Windows 托盘隐藏后媒体键受限** | Phase 2 | Phase 2 专项实测 `navigator.mediaSession` + SMTC；必要时叠加 Tauri 全局快捷键与托盘播控 |
| **未签名 `.exe` 触发 Defender 误报** | Phase 3 | 路线 B 彻底去除了误报率最高的 PyInstaller 自解压壳，纯 Rust 原生二进制误报率大幅降低；发布时附 SHA-256 与构建说明 |
| **Android 后台保活与国产 ROM 杀后台** | Phase 4–5 | 严格走 AndroidX Media3 `MediaSessionService` 前台通知服务（声明 `FOREGROUND_SERVICE_MEDIA_PLAYBACK`），并在设置页引导关闭电池优化 |
| **Android NDK / TLS 交叉编译踩坑** | Phase 4 | Phase 1 起强制 `reqwest` 使用纯 Rust `rustls-tls`（禁用系统 OpenSSL），从源头消灭交叉编译链接问题 |
| **B 站 WBI 与接口风控变化** | 全周期 | 所有 B 站协议集中在 `crates/biliwave-core/src/bilibili/`，双端只需修一处即可同步修复；`web/` 尽量贴近上游结构便于选择性吸收前端优化 |

---

## 7. `pstack`、Matt Pocock 与本机 Android Skills 适配指南

本机已安装的 **Matt Pocock 系技能**、**`pstack`（poteto 工程栈 v0.15.51）**与 **Android 官方插件技能**在路线 B 中分工清晰、高度互补：

### 7.1 最值得使用的 Matt Pocock 系 Skills

| Skill | 适用阶段 | 在路线 B 中的具体价值 | 推荐度 |
| :--- | :--- | :--- | :--- |
| **`grilling`** | Phase 0（开工前） | 敲定剩余 4 项细节与关键边界，防止迁移中途改设计 | ★★★★★ |
| **`domain-modeling`** | Phase 0–1 | 建立 `GLOSSARY.md` 与 `doc/adr/`（ADR-001 路线 B、ADR-002 契约兼容、ADR-003 凭据接缝、ADR-004 双端目录策略），统一双端领域术语 | ★★★★★ |
| **`codebase-design` + `improve-codebase-architecture`** | Phase 1（设计 `biliwave-core`） | 用“深模块 + 清晰接缝（seam）”约束 `biliwave-core` 边界，确保同一个核心无需条件编译垃圾代码就能优雅服务 Windows `axum` 和 Android `UniFFI` | ★★★★★ |
| **`tdd`** | Phase 1–5（唯一主用测试纪律） | 先写契约/行为测试再迁移每一组 Rust 路由与 UniFFI 接口，替代脆弱的“改完手动点两下” | ★★★★★ |
| **`diagnosing-bugs`** | Phase 2–5（排障） | 排查 Range 拖拽、WebView2 媒体键、NDK 链接、Media3 后台保活问题；内置凭据脱敏纪律，防止排查日志泄露 `SESSDATA` | ★★★★★ |
| **`code-review`** | 每批次合入前 | 从 Standards 与 Spec 双轴独立复核变更，极适合验收 Codex 委派产出的 Rust/Kotlin/Tauri 代码 | ★★★★☆ |
| **`writing-for-agents` + `handoff`** | 贯穿全程 | 编写精简高信噪比的仓库 `AGENTS.md`（写清 Cargo/Tauri/Android 命令与边界）；跨阶段长周期无损交接 | ★★★★☆ |

### 7.2 最值得使用的 `pstack` Skills & Playbooks

| `pstack` 能力 | 适用阶段 | 在路线 B 中的具体价值 | 推荐度 |
| :--- | :--- | :--- | :--- |
| **`poteto-mode`（`multi-phase-plan` / `feature` / `refactoring` / `bug-fix` playbooks）** | 贯穿全程 | 按“最小可验证单元（`sequence-verifiable-units`）+ 证据驱动（`prove-it-works`）”串联 Phase 1–5 串行批次 | ★★★★★ |
| **`create-verification-skill` / `maintain-verification-skill`** | Phase 1–3（**杀手锏**） | 沉淀 BiliWave 专属验收 Skill：一键跑 Python vs Rust 契约对照、验证 `.exe` 无 Python 启动、鉴权拦截、托盘隐藏与退出零残留 | ★★★★★ |
| **`statechart`** | Phase 2 & Phase 4 | 先画清两张关键状态图：① Windows 进程内服务 + 托盘 + 单实例状态机；② Android Media3 播放/焦点/前台服务状态机，提前消灭边界 Bug | ★★★★★ |
| **`blast-radius`** | Phase 1–2 | 修改前端请求封装或调整 `library.json` 字段前摸清全链路影响面 | ★★★★☆ |
| **`visual-parity` playbook** | Phase 2（WebView2 验收） | 对照原版 Edge `--app` 与 Tauri WebView2 渲染效果，核对毛玻璃、16:9 艺术卡、沉浸舞台与剧场 MV 布局 | ★★★★☆ |
| **`interrogate` / `arena`** | 架构定稿 & 安全加固 | 在 `biliwave-core` 公共 API 冻结与本地 Token/DPAPI 安全改造后做对抗审查 | ★★★★☆ |
| **`unslop` + `technical-writing` + `shipping`** | 发版与文档维护 | 清理 README/发版说明套话；强制发版携带干净环境实测证据与 SHA-256 | ★★★★☆ |

### 7.3 Android 阶段专属可用 Skills（本机已安装）

| Skill | 适用阶段 | 具体用途 |
| :--- | :--- | :--- |
| **`android-cli`** | Phase 4–5 | 补装 Android SDK/NDK/AVD、初始化标准 Gradle/Compose 工程、查询官方 AndroidX Media3 文档 |
| **`compose-preview`** | Phase 4–5 | 在侧边栏实时渲染并审阅 Jetpack Compose 播放页、歌词页与歌单列表 `@Preview`，无需每次完整装包 |
| **`android-device-hub`** | Phase 4–5 | 镜像并操作 AVD 模拟器或真机，验证锁屏通知栏播控、后台切歌与音频焦点交互 |

### 7.4 协同分工与明确跳过的部分
- **主副分工**：测试统一用 **Pocock `tdd`**（不与 `pstack/tdd` 混用）；深模块接口与 ADR 用 **Pocock `domain-modeling` + `codebase-design`**；状态机、影响面与自动化验收用 **`pstack` 的 `statechart` + `blast-radius` + `create-verification-skill`**；单批合入审查用 **Pocock `code-review`**。
- **跳过不用的 `pstack` 技能**：`make-bot-ui`、`hillclimb`、`create-formal-verification-skill`、`setup-pstack`、`ketchup-video`（与本客户端应用开发目标不匹配）。
