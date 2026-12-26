# BiliWave 桌面端封面加载失败根因诊断与系统修复计划

- **状态**：已完成（2026-12-26，随 `v3.3.2` 发布；定案：`D-01 = A`、`D-02 = A`、`D-03 = A`；Batch C0–C3 全量落地并通过全部自动化与打包验收）
- **日期**：2026-12-26
- **基线版本**：`v3.3.1`（当前 `HEAD`：`f33ab4a`；问题代码引入点：`v3.3.0` / `8e908b5` 的 `BW-025`）
- **影响范围**：定稿涉及 `web/js/core.js`、`web/app.js`、`crates/biliwave-core/src/bilibili/client.rs` 与 `tests/web/`；维持 `crates/biliwave-server/src/handlers/extras.rs` 的 `is_forbidden_ip()` 生产默认防 SSRF 基线不变（若 Batch C0 实机证实存在 Fake-IP `403`，另行单列评估）。**全程零新增 HTTP 路由、不改动 `routes_snapshot.json`、不改动 `library.json` v1 Schema、不改动 `crates/biliwave-ffi` 与 `android/`**。
- **关联规范**：[AGENTS.md](../../AGENTS.md)、[GLOSSARY.md](../../GLOSSARY.md)、[ADR-002](../adr/ADR-002-api-and-library-contract-compatibility.md)、[ADR-003](../adr/ADR-003-local-security-and-credential-seam.md)、[v3.3.0 跨平台深度审计总计划](2026-12-25-cross-platform-deep-audit-and-optimization-plan.md)

---

## 1. 复现的问题与具体表现

### 1.1 用户现场表现（桌面端）

在 BiliWave 桌面端（Windows / macOS Tauri v2 壳加载 `web/`）进入 **发现 → 精选 UP**（示例为「VV音乐局」，单 UP 首屏 18 张卡片）时：

- **元数据与交互控件均正常**：所有卡片的标题、UP 主名称、播放量、时长角标、「精选 UP」标签、已入库绿色对勾（✓）与「+」加入曲库按钮、底部「加载更多」按钮均正常渲染。
- **全部封面加载失败**：18 张卡片的封面区域全部落入统一的暗色渐变 + 音符图标占位态（`.rec-thumb-wrap.cover-box.is-fallback` 展示 `MUSIC_NOTE_FALLBACK_SVG`），无一张真实封面显示。

### 1.2 受影响范围判断（基于代码全量排查）

该故障并非仅局限于「精选 UP」，在 `v3.3.0` / `v3.3.1` 桌面端 Tauri 运行态下，会按同一机制波及以下视图：

1. **100% 必现裂图（无任何机会完成 `m1.` 令牌水合）**：
   - 发现页（精选 UP、为你推荐、Hi-Res 无损单曲、神仙翻唱、循环长歌单）首次拉取、切换分类、切换 UP 胶囊与点击「加载更多」；
   - 搜 B 站结果网格与「加载更多」；
   - B 站收藏夹与追更合集曲目网格；
   - 曲库中的**多 P 合集（Collection）堆叠封面**；
   - 侧栏底部的**已登录 B 站账号头像**；
   - 「链接导入 / 批量解析」预览弹窗的**解析封面**；
   - 「账号与登录」弹窗的**用户头像**。
2. **局部刷新后必现裂图或竞态锁死**：
   - 曲库单曲缩略图与精选架卡片：在筛选、搜索、排序、折叠/展开合集等仅调用 `renderStage()` 的交互后失去水合；即使初始走 `renderAll()`，也存在「同步 `401` 竞态触发 `display: none` 锁死 `loading="lazy"`」风险；
   - 播放队列（沉浸舞台队列页签与队列抽屉）缩略图：在单独调用 `renderQueueViews()` / `renderSheet()` 时无水合。

---

## 2. 根本原因分析（区分代码缺陷与环境诱因）

本问题由**一项已在源码中证实、在 `v3.3.0+` 桌面端 100% 必现的代码缺陷**主导，同时代码中还存在**一项与代理 TUN Fake-IP 相关的潜在环境诱因**（在特定网络环境下会呈现“文字正常、封面全挂”的近似表象）。二者对应的 HTTP 状态码完全不同，必须明确区分。

### 2.1 代码缺陷（已由代码证据证实，主因）

#### 根因 C1（P0 阻断）：桌面端关闭主 `SessionToken` URL 回退后，局部渲染入口漏调 `hydrateScopedMediaImages()`

1. **服务端严格限制查询令牌格式**：
   - `v3.3.0` 落地 `BW-025`（决策 `D-04`）时，桌面端启动内嵌 `BiliWaveServer` 显式调用了 `.with_allow_query_session_token(false)`（`desktop/src-tauri/src/lib.rs:1210-1215`）。
   - 桌面 WebView 页面的 Origin 为 `http://tauri.localhost` / `https://tauri.localhost` / `tauri://localhost`，与本地服务 `http://127.0.0.1:<port>` 跨源，因此 `<img>` 请求既不能附带 `X-BiliWave-Token` 请求头，也不会自动携带 `127.0.0.1` 的 `SameSite=Strict` 会话 Cookie，只能通过 URL 查询参数 `?token=...` 鉴权。
   - 在 `crates/biliwave-server/src/security.rs:266-280` 的 `request_authorized()` 中，当 `state.allow_query_session_token == false` 时，服务端**仅放行路径绑定短效 HMAC 令牌 `m1.<exp>.<hmac>`**，任何携带 64 位主 `SessionToken` 的 `/api/img_proxy` 或 `/api/cover/{id}` 请求都会立即返回 **`401 Unauthorized`**。
2. **发现页与局部刷新路径未执行 `m1.` 令牌水合**：
   - `renderCardsIntoRecommendGrid()`（`web/app.js:4734-4738`）生成的图片模板为：
     - `src` 使用同步 `mediaUrl('/api/img_proxy?url=...')`（`web/js/core.js:100-108`），拼接的是**主 `SessionToken`**；
     - `data-media-src` 保存原始相对路径 `/api/img_proxy?url=...`，期望事后由 `hydrateScopedMediaImages()`（`web/app.js:5403-5411`）遍历并经 `mediaUrlAsync()` 调用 Tauri Command `issue_media_token` 替换为 `m1.` 令牌。
   - 然而，全仓只有 `renderAll()` 末尾一处调用了 `hydrateScopedMediaImages(document)`（`web/app.js:4700-4706`）。
   - `fetchRecommendations()`（`web/app.js:4864, 4891`）、`searchBilibiliMusic()`（`web/app.js:4832, 4854`）、收藏夹与合集视图刷新（`web/app.js:6738-7110`）以及曲库局部筛选/排序/折叠等 30 余处交互，均**只调用 `renderStage()`**，从未调用 `hydrateScopedMediaImages()`。
   - 最终链路：渲染 `<img src="...&token=<主SessionToken>">` → 服务端返回 **`401`** → 全局 `error` 捕获监听器调用 `markImageFallback(img, true)`（`web/app.js:1566-1595`）为容器加上 `.is-fallback`、为图片加上 `.img-broken` → 所有卡片永久停留在音符占位图。

#### 根因 C2（P0 同源漏网）：4 处 `<img>` 完全未接入 `data-media-src` 或 `mediaUrlAsync()`

即便页面触发了 `renderAll()`，以下 4 处因为根本没有挂 `data-media-src` 或异步换签，在桌面端同样 100% 收到 `401`：

- 曲库多 P 合集堆叠封面：`collectionCoverStackHtml()`（`web/app.js:3322-3331`）
- 侧栏账号头像：`renderAccountCard()`（`web/app.js:2407-2429`）
- 导入解析预览弹窗封面：`rpCover`（`web/app.js:7709-7715`）
- 登录弹窗用户头像：`loginProfileAvatar`（`web/app.js:8540-8549`）

另有一处「有属性但缺水合调用」：播放队列列表 `renderQueueListInto()`（`web/app.js:4314-4316`）挂了 `data-media-src`，但 `renderQueueViews()` / `renderSheet()` 被单独调用（11 处）时不会触发 `hydrateScopedMediaImages()`。

#### 根因 C3（P1 竞态与安全/寿命次生缺陷）

1. **`.img-broken`（`display: none !important`）与 `loading="lazy"` 叠加导致水合竞态锁死**：
   - `web/style.css:2299-2301` 将 `img.img-broken` 设为 `display: none !important`。
   - `hydrateScopedMediaImages()`（`web/app.js:5403-5411`）在 `mediaUrlAsync(path).then((url) => { if (url) img.src = url; })` 赋新 `src` 前**未移除 `img-broken`**。
   - 即使在调用 `renderAll()` 的曲库/精选架场景，只要同步主令牌请求在回环 `127.0.0.1` 上的 `401` 响应先于异步 Tauri IPC `issue_media_token` 返回，`<img>` 就会先被加上 `img-broken` 并被隐藏；按浏览器懒加载规范，处于 `display: none` 态的 `<img loading="lazy">` 不参与视口相交检测、不会发起新 `src` 加载，导致 `load` 事件永不触发、封面永久隐藏。
2. **先填主令牌再异步覆写，违背 `BW-025` 安全目标且制造无效 `401` 风暴**：
   - 包括 `npCover`（`web/app.js:4612-4615`）与 `dockCoverImg`（`web/app.js:4666-4669`）在内，桌面端都先同步把 64 位主 `SessionToken` 写入了 `img.src`，既触发整屏 `401` 控制台报错与占位闪烁，又使主令牌再次进入图片 URL；
   - 且 `npCover` / `dockCoverImg` 带有 `crossOrigin="anonymous"`，首次 `401` 会触发 `error` 监听器 `web/app.js:1588-1593` 的去 `crossorigin` 重试逻辑，对同一个无效主令牌 URL 再发第二次 `401` 请求。
3. **`issueMediaToken()` 无并发去重（IPC 惊群）**：
   - `web/js/core.js:121-165` 中 `mediaUrlAsync()` 仅按 `cleanPath`（例如 `/api/img_proxy`）做结果缓存，没有 in-flight Promise 去重；首屏 18 张推荐卡冷启动时会并发触发 18 次相同的 `invoke("issue_media_token", { path: "/api/img_proxy" })`。
4. **`m1.` 令牌 10 分钟过期后，屏幕外 `loading="lazy"` 图片无自动续签**：
   - `DEFAULT_MEDIA_TOKEN_TTL_SECS = 600`（`crates/biliwave-server/src/security.rs:19`）。桌面播放器常驻超过 10 分钟后，用户向下滚动才首次进入视口的懒加载图片会携带渲染时写入的过期 `m1.` 令牌请求并得到 `401`，当前全局 `error` 监听器直接判定损坏，没有任何一次性刷新重试机制。
5. **上游协议相对链接 `//` 规范化存在 2 处小缺口（P2）**：
   - `fetch_video_info`（`crates/biliwave-core/src/bilibili/client.rs:1066`）使用 `normalize_bili_http_url`、`parse_nav_user`（`crates/biliwave-core/src/bilibili/client.rs:4028-4033`）仅做 `strip_prefix("http://")`，均未处理 `//i0.hdslb.com/...` 协议相对 URL（而推荐流与搜索均使用 `normalize_bili_media_url` 兼容了 `//`）。若上游返回 `//...`，`validate_http_url` 会拒判为无效链接。

#### 根因 C4（工程盲区）：为何 `v3.3.0` 全套测试全绿却未能拦住该缺陷

- 离线浏览器 E2E 脚本 `tests/web/e2e_desktop_smoke.mjs:7-8` 以 `--no-auth` 启动 `biliwave-server` 并由浏览器直连 `127.0.0.1`（既未开启鉴权、也未关闭 `allow_query_session_token`、且页面无 `__TAURI__` / `__BILIWAVE_DESKTOP__` 桥接对象）；
- Rust 集成测试 `crates/biliwave-server/tests/audit_round2_fixes.rs:643-669` 仅验证了后端单个路由拒绝主令牌、放行 `m1.` 令牌；
- Tauri 单测 `desktop/src-tauri/src/lib.rs:1750-1760` 仅验证了 `issue_media_token_for_bridge` 签发函数本身；
- `tests/web/` 尚无任何单测或 E2E 场景模拟「`__BILIWAVE_DESKTOP__` + `__TAURI__` + 服务端 `allow_query_session_token = false`」下的封面渲染、局部刷新与过期续签。

---

### 2.2 可能的环境诱因（已确认代码触发机制，是否命中当前用户机器需实机核验）

#### 诱因 E1：系统代理 TUN Fake-IP（`198.18.0.0/15` / `fc00::/7`）触发防 SSRF 校验拒绝

- **源码证实的拦截链路**：
  1. `crates/biliwave-server/src/handlers/extras.rs:51-94` 中 `is_forbidden_ip()` 明确拒绝 `198.18.0.0/15`（RFC 2544 benchmarking，行 58：`octets[0] == 198 && (octets[1] & 0xfe) == 18`，并由单测 `extras.rs:985` 锁定）与 IPv6 ULA `fc00::/7`（行 83），而 Clash / Mihomo / sing-box / Surge 等常见代理工具的 TUN Fake-IP 默认网段正是 `198.18.0.0/15`（IPv6 为 `fc00::/18`）。
  2. `/api/img_proxy`（`extras.rs:384`）与 `/api/cover/{id}`（`media.rs:484`）均先执行 `validate_image_target()`（`extras.rs:176-245`）做预解析 DNS 检查，命中禁网段直接返回 **`403 Forbidden`（`"禁止访问本机或内网地址"`）**；随后通过挂载 `SafeDnsResolver`（`extras.rs:97-166`）的 `state.image_http`（`state.rs:194-202`）发请求，连接期二次拦截并映射为 **`502 Bad Gateway`**。
  3. **关键非对称性**：拉取 B 站推荐列表、UP 投稿和视频详情的 `state.bili` 使用 `build_default_http_client()`（`crates/biliwave-core/src/bilibili/client.rs:66-74`），**并未经过 `validate_image_target()` 和 `SafeDnsResolver`**。因此当本机 TUN 将 `*.hdslb.com` 解析为 `198.18.x.x` 时，会出现与本次截图完全一致的表象——**列表文字与播放量全正常、唯独全部封面加载失败**。
- **代理特性补充核实**：
  - `crates/biliwave-core/Cargo.toml:14` 与 `crates/biliwave-server/Cargo.toml:17` 的 `reqwest` 均配置 `default-features = false`，**未启用 `system-proxy` 特性**（不会自动读取 Windows 注册表系统代理），但 `reqwest` 默认仍读取 `HTTP_PROXY` / `HTTPS_PROXY` 环境变量。若环境变量指向本地代理且未直连 `*.hdslb.com`，而 `validate_image_target()` 仍在请求前执行本机 DNS 预解析，也可能出现 DNS 阶段返回 Fake-IP 或不可解析导致 `403` / `502`。

#### 诱因 E2：其他上游响应异常（低概率，可通过状态码一次性排除）

- 上游图片返回 3xx 重定向：`image_http` 禁重定向且 `fetch_safe_image` 返回 `403 "禁止图片代理重定向"`（`extras.rs:333-335`）；
- 上游图片域名不在 `hdslb.com` / `*.hdslb.com` 白名单：`/api/img_proxy` 返回 `403 "不允许代理该图片域名"`（`extras.rs:198-200`）；
- 上游超时（15s）或返回非 `image/*`（或含 `svg`）：返回 `502` 或 `415`。

---

## 3. 证据边界矩阵（已证实 vs 待进一步验证）

| 序号 | 判断项 | 结论状态 | 依据 / 待验证方法 |
|---|---|---|---|
| **V-01** | `v3.3.0+` Tauri 桌面端已关闭主 `SessionToken` 的 `?token=` 回退，仅接受 `m1.<exp>.<hmac>` | **已由代码证实** | `desktop/src-tauri/src/lib.rs:1212` + `crates/biliwave-server/src/security.rs:266-280` + 单测 `audit_round2_fixes.rs:643-669` |
| **V-02** | 发现页、搜 B 站、收藏夹拉取后仅调 `renderStage()`，漏调 `hydrateScopedMediaImages()`，初始 `src` 带主令牌必返回 `401` | **已由代码证实** | `web/app.js:4705, 4734-4738, 4832-4895, 6738-7110, 5403-5411` |
| **V-03** | 合集堆叠封面、侧栏头像、导入预览图、登录弹窗头像 4 处漏接 `data-media-src` / `mediaUrlAsync`，桌面端必 `401` | **已由代码证实** | `web/app.js:3322-3331, 2417, 7712, 8546` |
| **V-04** | 播放队列单独调 `renderQueueViews()` / `renderSheet()` 不水合；`npCover` / `dockCoverImg` 先发主令牌引发冗余 `401` 与去 `crossorigin` 重试 | **已由代码证实** | `web/app.js:1588-1593, 4315, 4612-4615, 4666-4669` |
| **V-05** | `mediaUrlAsync()` 缺少并发去重、懒加载图片缺少 10 分钟令牌过期重签、`hydrateScopedMediaImages()` 覆盖 `src` 前未清除 `.img-broken` | **已由代码证实** | `web/js/core.js:121-165` + `web/app.js:5403-5411` + `web/style.css:2299-2301` |
| **V-06** | 离线 E2E 冒烟未覆盖 Tauri 鉴权模式与 `allow_query_session_token = false` | **已由代码证实** | `tests/web/e2e_desktop_smoke.mjs:7-8` |
| **V-07** | `is_forbidden_ip()` 拦截 `198.18.0.0/15` 且仅作用于图片/外部媒体代理而不作用于 B 站 API 客户端 | **已由代码证实** | `crates/biliwave-server/src/handlers/extras.rs:58, 176-245, 985` + `state.rs:171, 194-202` |
| **V-08** | 用户当前截图复现时 `/api/img_proxy` 实际返回的精确 HTTP 状态码（纯 `401`，或 `401` + Fake-IP `403` 叠加） | **待实机验证** | 需在复现桌面端按 F12 打开 WebView2 DevTools → Network 查看 `/api/img_proxy` 的响应码、响应体与请求 `?token=` 前缀（`m1.` 还是 64 位 hex） |
| **V-09** | 用户本机 DNS 对 `i0.hdslb.com` / `i1.hdslb.com` / `i2.hdslb.com` 是否解析到 `198.18.0.0/15` 或 `fc00::/7` | **待环境验证** | 在复现机器执行 `Resolve-DnsName i0.hdslb.com`（PowerShell）核实是否命中 TUN Fake-IP（注意用户个人偏好虽为国内域名直连，但需以实机解析为准） |
| **V-10** | 在调用 `renderAll()` 的曲库页中，同步 `401` 触发 `.img-broken` 导致 WebView2 锁死 `loading="lazy"` 的实际复现频率 | **待运行态验证** | 逻辑竞态由源码与 HTML 规范确认，需在真实 WebView2 / Headless Edge CDP 下对比修复前后确认触发情况 |
| **V-11** | `VV音乐局` 当前返回的实际封面 URL 是否存在非 `*.hdslb.com` 域名或 3xx 重定向 | **待实机验证** | 在 DevTools Network 检查 `/api/recommend?mode=ups` 响应 JSON 中的 `items[*].cover` 实际域名与直访状态码 |

---

## 4. 涉及模块、文件、函数与调用链

### 4.1 端到端故障调用链

```mermaid
flowchart TD
    A["用户进入 发现 -> 精选 UP（或点击加载更多 / 搜索 / 收藏夹）"] --> B["fetchRecommendations() / searchBilibiliMusic() / loadFavItems()"]
    B --> C["api('/api/recommend') 带 X-BiliWave-Token 头 -> 200 OK 返回文字与 cover URL"]
    C --> D["仅调用 renderStage()（未调用 renderAll()）"]
    D --> E["renderCardsIntoRecommendGrid() 生成 img 标签"]
    E --> F["src 使用同步 mediaUrl('/api/img_proxy?url=...') 拼接 64 位主 SessionToken"]
    F --> G["WebView2 发起 GET http://127.0.0.1:port/api/img_proxy?url=...&token=main_token"]
    G --> H["biliwave-server security_middleware -> request_authorized()"]
    H --> I{"allow_query_session_token == false (Tauri 生产模式)"}
    I -->|"非 m1. 令牌直接拒绝"| J["返回 401 Unauthorized"]
    J --> K["全局 error 事件 -> markImageFallback(img, true)"]
    K --> L["添加 .is-fallback 与 .img-broken (display: none) -> 永久显示音符占位"]
    I -->|"若已修复并持有 m1. 令牌"| M["img_proxy() -> validate_image_target() + image_http (SafeDnsResolver)"]
    M --> N{"本机 DNS 解析 *.hdslb.com"}
    N -->|"公网 IP + HTTPS + 200 image/*"| O["返回图片字节 -> load 事件移除占位并显示封面"]
    N -->|"若命中 TUN Fake-IP 198.18.0.0/15"| P["is_forbidden_ip() 拦截 -> 返回 403 / 502"]
```

### 4.2 涉及文件与关键函数清单

| 层级 | 文件 | 关键函数 / 行号 | 当前职责与问题点 |
|---|---|---|---|
| 桌面壳 | [desktop/src-tauri/src/lib.rs](../../desktop/src-tauri/src/lib.rs) | `setup` (`L1210-L1215`)、`issue_media_token` (`L661-L694`) | 关闭 `allow_query_session_token`，提供 `issue_media_token` IPC 命令（后端实现本身符合 `ADR-003`，无需回退） |
| 桌面安全配置 | [desktop/src-tauri/tauri.conf.json](../../desktop/src-tauri/tauri.conf.json) | `app.security.csp` (`L13`) | `img-src` 已允许 `http://127.0.0.1:*`、`blob:`、`data:`，无 CSP 拦截问题 |
| 本地服务鉴权 | [crates/biliwave-server/src/security.rs](../../crates/biliwave-server/src/security.rs) | `request_authorized` (`L230-L282`)、`issue_media_token` (`L179-L190`) | 正确强制 `m1.<exp>.<hmac>`（TTL 600s），带 `Vary: Origin` 防止 WebView2 CORS 缓存污染 |
| 本地图片代理 | [crates/biliwave-server/src/handlers/extras.rs](../../crates/biliwave-server/src/handlers/extras.rs) | `is_forbidden_ip` (`L51-L94`)、`SafeDnsResolver` (`L97-L166`)、`validate_image_target` (`L176-L245`)、`fetch_safe_image` (`L314-L380`)、`img_proxy` (`L384-L420`) | 防 SSRF 校验拦截 `198.18.0.0/15`（潜在 Fake-IP 诱因） |
| 曲库封面代理 | [crates/biliwave-server/src/handlers/media.rs](../../crates/biliwave-server/src/handlers/media.rs) | `cover` (`L484-L590`) | 本地缓存命中直出，未命中同样走 `fetch_safe_image` |
| 服务客户端构造 | [crates/biliwave-server/src/state.rs](../../crates/biliwave-server/src/state.rs) | `AppState::initialize` (`L169-L210`) | `core_http` 无 `SafeDnsResolver`，`image_http` 挂载 `SafeDnsResolver` |
| 核心 URL 规范化 | [crates/biliwave-core/src/bilibili/client.rs](../../crates/biliwave-core/src/bilibili/client.rs) | `fetch_video_info` (`L1066`)、`parse_nav_user` (`L4028-L4033`) | 仅处理 `http://`，未统一用 `normalize_bili_media_url` 兼容 `//` |
| 前端核心工具 | [web/js/core.js](../../web/js/core.js) | `mediaUrl` (`L100-L108`)、`issueMediaToken` (`L131-L143`)、`mediaUrlAsync` (`L149-L165`) | 缺桌面态同步不发主令牌辅助函数、缺并发 IPC 去重、缺令牌失效与预热接口 |
| 前端页面渲染 | [web/app.js](../../web/app.js) | `markImageFallback` / `error` / `load` (`L1566-L1601`)、`bootstrapApp` (`L2094-L2113`)、`renderAccountCard` (`L2407-L2432`)、`collectionCoverStackHtml` (`L3322-L3334`)、`renderFeaturedShelf` (`L3634-L3690`)、`renderStage` (`L3853-L4180`)、`renderQueueListInto` (`L4288-L4330`)、`renderSheet` (`L4539-L4643`)、`renderDock` (`L4645-L4698`)、`renderAll` (`L4700-L4706`)、`renderCardsIntoRecommendGrid` (`L4708-L4795`)、`hydrateScopedMediaImages` (`L5403-L5411`)、`rpCover` (`L7709-L7715`)、`renderLoginProfilePanel` (`L8540-L8556`) | 核心缺陷集中处：漏调水合、漏挂属性、先填主令牌、覆盖前未清 `img-broken`、过期无续签 |
| 样式表 | [web/style.css](../../web/style.css) | `img.img-broken` / `.cover-box` / `.cover-fallback` (`L2299-L2321`) | `img.img-broken` 使用 `display: none !important`，叠加 `loading="lazy"` 形成竞态陷阱 |
| Web 自动化测试 | [tests/web/test_web_audit_fixes.mjs](../../tests/web/test_web_audit_fixes.mjs)、[tests/web/test_queue_and_core.mjs](../../tests/web/test_queue_and_core.mjs)、[tests/web/e2e_desktop_smoke.mjs](../../tests/web/e2e_desktop_smoke.mjs) | 离线单测与 CDP E2E | 需补充 Tauri 严格令牌模式下的前端行为单测与带鉴权 E2E 场景 |

---

## 5. 已确认的设计决策点（D-01 ~ D-03）

维护者已于 2026-12-26 最终定案：**`D-01 = A`、`D-02 = A`、`D-03 = A`**，后续实施统一按以下选定方案推进：

| 编号 | 决策点 | 方案对比 | 选定结论 |
|---|---|---|---|
| **D-01** | **桌面 Tauri 模式下同步渲染阶段的 `<img src>` 策略** | **A（已选定）**：桌面 Tauri 模式下，`mediaTokenCache` 命中未过期 `m1.` 令牌时直接同步写入 `src`；未命中时**不把主 `SessionToken` 拼进 `src`**，仅挂 `data-media-src` 由水合阶段填充（同时在 `bootstrapApp()` 启动期并发预热 `/api/img_proxy` 的 `m1.` 令牌，覆盖发现页/搜索页/收藏夹/头像）。独立浏览器模式保持原 `mediaUrl()` 行为不变。<br>**B**：保留同步 `src="${mediaUrl(...)}"`，仅在各渲染入口补调 `hydrateScopedMediaImages()` 并清除 `.img-broken`。 | **已选定 A**：彻底消除无效 `401` 风暴、占位闪烁与主 `SessionToken` 暴露到图片 URL，真正兑现 `BW-025` / `ADR-003` 安全目标。 |
| **D-02** | **Fake-IP（`198.18.0.0/15`）触发 `is_forbidden_ip()` 的处置策略** | **A（已选定 · 分阶段）**：维持 `is_forbidden_ip()` 生产默认安全基线不变；先落地前端令牌修复并实机复测 Network 状态码。若实机确认不存在 Fake-IP `403`，则维持 `extras.rs` 不动；若确实存在 TUN Fake-IP `403` 场景，再作为独立子项评估「仅在 `*.hdslb.com` 严格域名白名单 + HTTPS（依赖 rustls 证书校验目标身份）下通过显式设置项/诊断提示引导直连分流或受控兼容」，绝不对 `external_media_http` 放开 `198.18.0.0/15`。<br>**B**：现在就直接对 `/api/img_proxy` 与 `/api/cover/{id}` 的 `*.hdslb.com` + HTTPS 白名单豁免 `198.18.0.0/15`（需同步更新 `ADR-003` 与 `extras.rs` 单测）。 | **已选定 A**：严守 `CD-03` 防 SSRF 边界，不凭未实测的环境猜测放松安全拦截；优先根治 100% 证实的前端 `401` 缺陷。 |
| **D-03** | **是否顺带补齐 `biliwave-core` 两处 `//` 协议相对 URL 规范化** | **A（已选定）**：将 `fetch_video_info`（`client.rs:1066`）与 `parse_nav_user`（`client.rs:4028-4033`）统一改用 `normalize_bili_media_url`，同时补单测；改动极小且无架构/契约影响。<br>**B**：暂不触及 `crates/biliwave-core`，仅改 `web/` 与 `tests/web/`。 | **已选定 A**：纯增量加固，消除 `//i0.hdslb.com/...` 潜在 `400` 边界。 |

---

## 6. 完整解决方案设计

### 6.1 `web/js/core.js`：补齐桌面短效令牌的同步缓存读、并发去重、失效与预热能力

在 `BiliWaveCore` 中增量扩展以下 4 个最小原语（不破坏现有 `mediaUrl` / `mediaUrlAsync` 签名，独立浏览器模式完全兼容）：

1. **`isDesktopScopedMediaMode()`**：返回 `Boolean(getDesktopBridge() && getTauriInvoke())`，统一判定是否处于必须使用 `m1.` 短效令牌的桌面 Tauri 运行态。
2. **`issueMediaToken(path)` 增加 in-flight 去重**：
   - 新增模块级 `mediaTokenInflight = new Map()`；
   - 按 `cleanPath`（去掉 `?query` 后的路径，如 `/api/img_proxy`、`/api/cover/tr_xxx`）去重，复用在途 Promise，结束于 `finally` 删除。
   - 效果：发现页 18 张卡片或曲库批量刷新同时请求 `/api/img_proxy` 令牌时，18 次并发调用收敛为 **1 次 IPC**。
3. **`mediaUrlSyncIfReady(path)`**：
   - 非桌面 Tauri 模式：直接返回 `mediaUrl(path)`（保持独立浏览器/离线开发模式向后兼容）；
   - 桌面 Tauri 模式：仅在 `getCachedMediaToken(cleanPath)` 命中未过期 `m1.` 令牌时拼装并返回带 `?token=m1...` 的完整 URL；未命中时返回空字符串 `""`，**严禁回落到主 `SessionToken`**。
4. **`invalidateMediaToken(path)` 与 `preloadMediaToken(path)`**：
   - `invalidateMediaToken(path)` 删除指定 `cleanPath` 的缓存条目，供 10 分钟过期后的自动续签使用；
   - `preloadMediaToken(path)` 预签发并缓存指定路径令牌（在 `bootstrapApp()` 启动阶段预热 `/api/img_proxy`）。

### 6.2 `web/app.js`：统一图片绑定、收口水合入口、消除竞态与过期失活

1. **模板型 `<img>` 统一封装 `renderScopedImgTag(path, opts)`**（覆盖发现页、精选架、曲库单曲、合集堆叠、播放队列、侧栏头像）：
   - 对 `path` 先调 `mediaUrlSyncIfReady(path)`：
     - 命中（已预热或独立浏览器模式）：输出 `<img src="..." data-media-src="..." ... />`；
     - 未命中（桌面 Tauri 冷缓存）：输出 `<img data-media-src="..." ... />`（不写 `src`，避免立即发主令牌 `401` 请求，同时 `.cover-fallback` 在 `z-index: 0` 平滑托底，不会出现破图图标）。
2. **命令式 `<img>` 统一封装 `setScopedImageSrc(img, path, opts)`**（覆盖 `npCover`、`dockCoverImg`、`rpCover`、`loginProfileAvatar`）：
   - 维护单调递增 `img.dataset.mediaSeq`（防快速切歌/切弹窗时旧异步回调覆写新图）；
   - 记录 `img.dataset.mediaSrc = path`，清除 `img.dataset.mediaTokenRetried`；
   - 若 `mediaUrlSyncIfReady(path)` 命中则直接清除 `.img-broken` / 设置 `crossOrigin`（按 `opts.crossOrigin`）并赋值 `img.src`；
   - 未命中则先移除旧 `src`（不写主令牌），待 `mediaUrlAsync(path)` 返回且 `mediaSeq` 仍匹配时，先 `img.classList.remove("img-broken")` 再赋值 `img.src = url`。
3. **加固 `hydrateScopedMediaImages(root = document)`**：
   - 仅在 `isDesktopScopedMediaMode()` 为真时执行；
   - 遍历 `root.querySelectorAll("img[data-media-src]")`：
     - 若 `img.dataset.mediaHydratedPath === path` 且当前 `src` 已含未过期的 `m1.` 令牌且未处于 `img-broken`，跳过避免重复赋值；
     - 先尝试 `mediaUrlSyncIfReady(path)`，命中则同步清除 `img-broken` 并赋值 `img.src`；
     - 否则异步调用 `mediaUrlAsync(path)`，回调中校验 `img.isConnected && img.getAttribute("data-media-src") === path` 后，**先移除 `img.classList.remove("img-broken")` 再设置 `img.src = url`**，彻底根除 `.img-broken`（`display: none`）锁死 `loading="lazy"` 的竞态。
4. **收口全部局部渲染入口（不依赖 `renderAll()`）**：
   - `renderCardsIntoRecommendGrid()` 末尾调用 `hydrateScopedMediaImages(grid)`；
   - `renderFeaturedShelf()` 末尾调用 `hydrateScopedMediaImages(grid)`；
   - `renderStage()` 的曲库/列表渲染出口调用 `hydrateScopedMediaImages($("trackList"))`（覆盖单曲行与合集堆叠封面）；
   - `renderQueueListInto(containerEl)` 末尾调用 `hydrateScopedMediaImages(containerEl)`（一次性覆盖所有 11 处 `renderQueueViews()` / `renderSheet()` 路径）；
   - `renderAccountCard()` 末尾调用 `hydrateScopedMediaImages(avatarEl)`；
   - `renderAll()` 末尾保留 `hydrateScopedMediaImages(document)` 作为全局兜底。
5. **启动期预热 `/api/img_proxy` 令牌**：
   - 在 `bootstrapApp()` 启动阶段（与 `loadBackendHealth()` / `loadLibrary()` 并行，不阻塞启动）执行 `preloadMediaToken("/api/img_proxy").catch(() => {})`；
   - 因整个发现页、搜 B 站、收藏夹、头像共享同一路径 `/api/img_proxy`，一次预热即可令后续 10 分钟内所有代理封面**同步直出零闪烁**。
6. **全局 `error` 监听器增加一次性 `m1.` 令牌过期续签**：
   - 当桌面 Tauri 模式下 `<img data-media-src="...">` 触发 `error`，且 `img.dataset.mediaTokenRetried !== "1"` 时：
     - 标记 `img.dataset.mediaTokenRetried = "1"`；
     - 调用 `invalidateMediaToken(path)` 并重新 `mediaUrlAsync(path)`；
     - 若新 URL 与失败前的 `img.src` 不同（或旧令牌已过期），先移除 `.img-broken` 再赋新 `src` 重试一次；
     - 若仍失败（例如真实 `403` / `404` / `502`），不再重试，直接调用 `markImageFallback(img, true)` 展示音符占位，杜绝死循环。
   - 同时保留 `#dockCoverImg` / `#npCover` 在真实 CORS 问题时的去 `crossorigin` 单次重试（通过 `dataset.corsRetried` 严格限定最多 1 次，避免与令牌刷新互相干扰）。
7. **顺带清理无调用孤立函数与边界保护**：
   - 核对 `updateSystemMediaSession()`（`web/app.js:6651-6655`）：增加 `if (resp.ok)` 守卫，防止代理返回非 200 错误 JSON 时被误当封面 `blob:` 传入 OS `MediaSession`；
   - 核对 `buildTrackStreamUrl()`（`web/app.js:5390`）：确认已无调用者，保留兼容或加注释标明仅非 Tauri 回退使用。

### 6.3 已发现同类漏网点全量处置对照表

以下覆盖 `web/` 全部 11 处图片与媒体 URL 位点（经全量检索 `<img` 与 `.src =` 确认无遗漏）：

| # | 位点 | 文件与行号 | 现状缺陷 | 修复后处置 |
|---|---|---|---|---|
| 1 | 发现页 / 搜 B 站 / 收藏夹卡片封面 | `web/app.js:4734-4738` | `renderStage()` 漏调水合 + 初始主令牌 401 + 懒加载竞态 | 改用 `renderScopedImgTag` + `renderCardsIntoRecommendGrid` 末尾水合 + 启动预热 |
| 2 | 曲库精选架卡片封面 | `web/app.js:3666` | 局部 `renderStage()` 漏调水合 + 初始主令牌 401 + 懒加载竞态 | 改用 `renderScopedImgTag` + `renderFeaturedShelf` 末尾水合 |
| 3 | 曲库单曲行缩略图 | `web/app.js:4149` | 局部 `renderStage()` 漏调水合 + 初始主令牌 401 + 懒加载竞态 | 改用 `renderScopedImgTag` + `renderStage` 曲库出口水合 |
| 4 | **曲库多 P 合集堆叠封面（漏网点）** | `web/app.js:3322-3331` | **漏挂 `data-media-src`**，桌面端 100% 401 | `collectionCoverStackHtml` 改用 `renderScopedImgTag`，随 `trackList` 统一水合 |
| 5 | 播放队列缩略图（舞台/抽屉） | `web/app.js:4315` | 11 处单独调 `renderQueueViews()` / `renderSheet()` 漏调水合 | 改用 `renderScopedImgTag` + `renderQueueListInto` 末尾水合 |
| 6 | **侧栏账号头像（漏网点）** | `web/app.js:2417` | **漏挂 `data-media-src`** 且单独调用 `renderAccountCard()` 无水合，100% 401 | 改用 `renderScopedImgTag` + `renderAccountCard` 末尾水合 |
| 7 | **导入解析预览封面（漏网点）** | `web/app.js:7712` | **同步赋 `mediaUrl(...)`**，未走 `mediaUrlAsync`，100% 401 | 改用 `setScopedImageSrc(rpImg, path)` |
| 8 | **登录弹窗头像（漏网点）** | `web/app.js:8546` | **同步赋 `mediaUrl(...)`**，未走 `mediaUrlAsync`，100% 401 | 改用 `setScopedImageSrc(loginAvatar, path)` |
| 9 | 沉浸舞台大封面 `#npCover` | `web/app.js:4612-4615` | 先填主令牌引发 401 + 去 `crossorigin` 冗余重试 | 改用 `setScopedImageSrc($("npCover"), track.coverProxy, { crossOrigin: "anonymous" })` |
| 10 | 底栏封面 `#dockCoverImg` | `web/app.js:4666-4669` | 先填主令牌引发 401 + 去 `crossorigin` 冗余重试 | 改用 `setScopedImageSrc(img, track.coverProxy, { crossOrigin: "anonymous" })` |
| 11 | 系统 `MediaSession` 封面 | `web/app.js:6651-6655` | 已正确走 `mediaUrlAsync` + `blob:`；仅缺 `if (resp.ok)` 守卫 | 补充 `if (!resp.ok) throw ...` 防非图片响应污染 `artwork` |

### 6.4 `crates/biliwave-core`：统一 `//` 协议相对图片 URL 规范化（`D-03 = A`）

- 将 `fetch_video_info`（`crates/biliwave-core/src/bilibili/client.rs:1066`）中的 `normalize_bili_http_url(&pic)` 替换为 `normalize_bili_media_url(&pic)`；
- 将 `parse_nav_user`（`crates/biliwave-core/src/bilibili/client.rs:4028-4033`）中手写的 `strip_prefix("http://")` 替换为 `normalize_bili_media_url(face_raw)`；
- 补充针对 `//i0.hdslb.com/...` 输入的离线单测，确保视频详情封面与登录用户头像与推荐流/搜索流采用一致的 `https://` 规范化规则。

### 6.5 `crates/biliwave-server`：防 SSRF 基线守恒与 Fake-IP 隔离策略（`D-02 = A`）

- 本轮实施**不修改** `crates/biliwave-server/src/handlers/extras.rs` 的 `is_forbidden_ip()`、`validate_image_target()` 与 `SafeDnsResolver`，保留 `198.18.0.0/15` 及内网/回环防 SSRF 拦截与既有单测；
- 通过 Batch C0 及修复后实机验证的 Network 状态码 + `Resolve-DnsName i0.hdslb.com` 结果确认是否存在 Fake-IP `403`：
  - 若不存在 `403`，则无需对防 SSRF 链路做任何放宽；
  - 若确实复现了 TUN Fake-IP `403`，再单独立项并补充 `ADR-003` 修订，仅面向 `*.hdslb.com` + HTTPS 白名单评估受控配置或用户分流诊断提示，绝不放宽 `external_media_http`。

---

## 7. 分批实施步骤与严格改动范围

遵循 `AGENTS.md`「按领域小批次推进、每批通过行为级验收门禁后再进入下一批」的工程纪律，按已定案的 `D-01 = A`、`D-02 = A`、`D-03 = A` 拆分为 4 个步骤（Batch C0–C3）：

### 前置实机留证（Batch C0 · 零代码改动，2 分钟）

1. 在复现问题的桌面端按 `F12` 打开 DevTools → Network，刷新「发现 → 精选 UP」：
   - 记录 `/api/img_proxy` 的 HTTP 状态码（区分 `401` 与 `403` / `502`）、响应 JSON 与 `?token=` 前缀，用于闭合 `V-08`；
   - 检查 `/api/recommend?mode=ups` 中 `items[*].cover` 的真实域名格式，用于闭合 `V-11`。
2. 在同一机器 PowerShell 执行 `Resolve-DnsName i0.hdslb.com`，核实是否解析为 `198.18.0.0/15` Fake-IP，用于闭合 `V-09`（作为 `D-02 = A` 是否需要后续单列 Fake-IP 子项的判据）。

### Batch C1：前端短效媒体令牌原语与全站图片水合收口（落实 `D-01 = A`）

- **涉及文件**：
  - [web/js/core.js](../../web/js/core.js)
  - [web/app.js](../../web/app.js)
- **实施内容**：
  - 在 `web/js/core.js` 实现 `isDesktopScopedMediaMode`、`mediaTokenInflight` 并发去重、`mediaUrlSyncIfReady`、`invalidateMediaToken`、`preloadMediaToken` 并导出至 `BiliWaveCore`；
  - 在 `web/app.js` 落地 `renderScopedImgTag`、`setScopedImageSrc`、加固后的 `hydrateScopedMediaImages`（含 `isConnected` 守卫与清除 `.img-broken`）、全部局部渲染入口收口、全部 4 处漏网点修复、启动期预热 `/api/img_proxy`、全局 `error` 监听器一次性令牌过期刷新及 `MediaSession` 的 `resp.ok` 检查。
- **本批门禁**：既有 `tests/web/*.mjs` 全绿，静态卫生检查 `test_static_hygiene.mjs` 通过。

### Batch C2：上游 URL 规范化补齐（落实 `D-03 = A`）与防 SSRF 守恒核验（落实 `D-02 = A`）

- **涉及文件**：
  - [crates/biliwave-core/src/bilibili/client.rs](../../crates/biliwave-core/src/bilibili/client.rs)
- **实施内容**：
  - 将 `fetch_video_info`（`L1066`）与 `parse_nav_user`（`L4028-L4033`）统一改用 `normalize_bili_media_url`，并补充针对 `//i0.hdslb.com/...` 的离线单测；
  - 按 `D-02 = A` 维持 `crates/biliwave-server/src/handlers/extras.rs` 不变（仅当 C0 实机证实存在 Fake-IP `403` 时，另起独立子项与 `ADR-003` 评估）。
- **本批门禁**：`cargo check --workspace`、`cargo test --workspace`、`cargo test --manifest-path desktop/src-tauri/Cargo.toml` 全绿。

### Batch C3：自动化回归防线补齐与实机验收

- **涉及文件**：
  - [tests/web/test_queue_and_core.mjs](../../tests/web/test_queue_and_core.mjs)
  - [tests/web/test_web_audit_fixes.mjs](../../tests/web/test_web_audit_fixes.mjs)
  - [tests/web/e2e_desktop_smoke.mjs](../../tests/web/e2e_desktop_smoke.mjs)
- **实施内容**：
  - 补充 `core.js` 的桌面模式单元测试（同步不泄露主 `SessionToken`、并发 18 次只发 1 次 IPC、`invalidateMediaToken` 失效重签、独立浏览器模式兼容）；
  - 补充 `app.js` 的渲染与水合单元测试（覆盖全部 10 处图片位点、局部 `renderStage()` / `renderQueueListInto()` / `renderAccountCard()` 水合、`.img-broken` 清除防懒加载锁死、令牌过期一次性重签且不死循环、源码静态防回归断言禁止新写裸 `mediaUrl("/api/img_proxy...")`）；
  - 在 `e2e_desktop_smoke.mjs` 增加**模拟 Tauri 桌面严格鉴权场景**（启动带 `--auth` 且 `allow_query_session_token=false` 或等效力拦截的本地桩，注入 `__BILIWAVE_DESKTOP__` 与 mock `__TAURI__.core.invoke("issue_media_token")`，验证发现页、合集、侧栏头像、导入预览、播放队列封面全部 `naturalWidth > 0` 且零 `401` 请求）。

---

## 8. 预期结果与验证方案

### 8.1 预期结果

1. **视觉与交互**：
   - 发现页（精选 UP、为你推荐、Hi-Res、翻唱、歌单）、搜 B 站、收藏夹及「加载更多」的所有有效封面正常展示，不再大面积回落音符占位；
   - 曲库单曲、多 P 合集堆叠封面、精选架、播放队列、侧栏头像、导入解析预览图、登录弹窗头像、底栏与沉浸舞台大封面全部正常展示；
   - 桌面端常驻播放超过 10 分钟后继续滚动懒加载列表，过期令牌自动一次性无感续签，封面正常加载。
2. **安全与网络表现**：
   - 桌面 Tauri 模式下 DevTools Network 中对 `/api/img_proxy` 与 `/api/cover/{id}` **零 `401` 请求**，URL 中**绝不出现 64 位主 `SessionToken`**，全部携带短效 `m1.<exp>.<hmac>`；
   - 首屏渲染 18 张推荐卡片仅产生 **1 次** `issue_media_token("/api/img_proxy")` IPC（启动预热后首屏渲染期 **0 次**额外 IPC）；
   - 独立浏览器模式（非 Tauri）向后兼容不受影响。

### 8.2 分层验证清单

1. **Web 离线单测**（全量必跑）：
   ```powershell
   node --test tests/web/test_queue_and_core.mjs tests/web/test_web_audit_fixes.mjs tests/web/test_library_collections.mjs tests/web/test_favorites_view.mjs tests/web/test_static_hygiene.mjs
   ```
2. **离线浏览器 CDP E2E（含新增 Tauri 严格令牌模式场景）**：
   ```powershell
   node tests/web/e2e_desktop_smoke.mjs
   ```
3. **Rust 全仓与桌面壳门禁**（遵守 `AGENTS.md`）：
   ```powershell
   .\scripts\check_versions.ps1
   cargo check --workspace
   cargo test --workspace
   cargo test --manifest-path desktop/src-tauri/Cargo.toml
   ```
4. **桌面端真实二进制验收（Windows / macOS Tauri WebView 实测）**：
   - 在真实桌面端依次验证：① 发现 → 精选 UP（含「全部聚合」与单选「VV音乐局」+ 点击「加载更多」）；② 搜 B 站并加载更多；③ B 站收藏夹与追更合集切换；④ 曲库单曲、多 P 合集折叠封面、精选架及筛选/排序切换；⑤ 播放队列（沉浸舞台与侧边抽屉）；⑥ 已登录侧栏头像与登录弹窗头像；⑦ 链接解析预览弹窗封面；⑧ 切歌时底栏 `#dockCoverImg`、沉浸舞台 `#npCover` 与系统媒体控件封面；
   - 打开 DevTools Network 确认上述全部操作对 `/api/img_proxy` 与 `/api/cover/*` 均为 `200 OK`、零 `401`、所有 `?token=` 均以 `m1.` 开头；
   - 若复现环境启用了代理 TUN，额外记录 `Resolve-DnsName i0.hdslb.com` 与响应码以闭合 `V-08` / `V-09`。
