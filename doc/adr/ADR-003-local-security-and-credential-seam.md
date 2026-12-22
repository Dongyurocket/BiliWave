# ADR-003：本地服务安全边界与平台凭据接缝

- **状态**：已接受（Accepted）
- **日期**：2026-12-22
- **关联**：[桌面与安卓二次开发计划 v2.0](../plan/2026-12-21-desktop-exe-plan.md)

## 背景

v1.0.0 在 `127.0.0.1:18790` 无鉴权监听，响应携带 `Access-Control-Allow-Origin: *`，且 `SESSDATA`、`biliJct` 等 B 站登录凭据明文保存在 `data/library.json`。本机任意浏览器页面都可跨站调用本地 API，曲库文件在同步、备份或分享时也可能泄露凭据。双端共享核心又要求凭据加密能力不能写死在单一平台。

## 决策

1. `biliwave-server` 仅监听 `127.0.0.1:0`（随机空闲端口），每次启动生成 32 字节一次性 `SessionToken`（64 位十六进制文本）。
2. 所有 `/api/*` 写操作与敏感接口校验 `X-BiliWave-Token` 请求头；`<audio>`/`<video>`/`<img>` 媒体流路由使用短时签名查询参数或同源 HttpOnly 会话 Cookie 校验；收紧 CORS，拒绝公网页面跨站访问。
3. 在 `biliwave-core` 定义平台无关的 `CredentialStore` trait 作为凭据接缝：Windows 端实现 DPAPI，Android 端实现 Keystore/EncryptedSharedPreferences；`MemoryCredentialStore` 仅用于单元测试与进程内临时会话，并避免在调试输出中暴露密文。
4. 日志、错误信息、导出数据与测试统一脱敏 `SESSDATA`、`bili_jct`、`DedeUserID` 与 `SessionToken`；`/api/library` 不向列表响应暴露原始 `sessdata` 与 `biliJct`。
5. 读取旧版 `library.json` 时保持兼容，敏感字段按凭据存储迁移策略处理，不因兼容性破坏 v1 文档结构。

## 后果

- 其他本机网页无法在没有会话令牌的情况下读取曲库或修改设置。
- 平台加密实现可独立替换，Rust 核心保持无平台依赖；测试无需真实系统密钥环。
- Phase 1 需补齐鉴权中间件与媒体流短期凭证，并验证旧曲库中明文凭据的安全迁移路径。
