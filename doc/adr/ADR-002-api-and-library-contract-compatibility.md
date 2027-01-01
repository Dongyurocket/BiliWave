# ADR-002：API 与曲库契约兼容优先

- **状态**：已接受（Accepted）
- **日期**：2026-12-22
- **关联**：[桌面与安卓跨平台架构计划 v2.0](../plan/2026-12-21-desktop-exe-plan.md)

## 背景

`web/` 前端直接依赖 `server.py` 的 38 条路由与 `library.json` v1 文档结构。一次性重写 2,587 行 Python 后端容易遗漏字段形状、状态码与边界行为；现有用户已有 `data/library.json`、歌单与设置数据，升级桌面版时不能丢失。

## 决策

1. `server.py` 作为迁移期**只读行为基线（Reference Oracle）**，不修改业务源码。
2. Phase 0 用 `tests/contract/routes_snapshot.json` 冻结 `create_app()` 的 38 条路由（method + path）及 `library.json` v1 默认顶层结构、`settings` 键名与默认 `priorityUps`。
3. 用 `tests/contract/test_server_baseline.py` 覆盖健康检查、曲库读写、歌单、设置、缓存清理、非法外链拦截与纯函数行为；测试使用独立 `tmp_path` 与离线桩，不触碰仓库 `data/` 或公网。
4. `library.json` 保持 v1 Schema 100% 向前兼容（`version: 1`、`tracks`、`playlists`、`settings`），写入采用「临时文件 + 原子替换」。
5. Phase 1 按领域分批迁移路由，每批用同一套契约测试分别验证 Python 基线与 `biliwave-server`，确认字段形状与状态码一致后再进入下一批。

## 后果

- 前端与旧曲库可在迁移期保持零改动兼容，降低桌面化回归风险。
- 契约变更必须先更新快照与 ADR，禁止 Rust 实现凭感觉偏离基线。
- 基线与新实现会短暂并存，需要双跑对照测试投入；这是避免大规模重写遗漏的必要成本。

---

## v3.2.0 退役修订

- **日期**：2026-12-24
- **状态**：已生效（Accepted）

截至 `v3.1.0`，路线 B 迁移已全面收口并稳定发布多个版本，`server.py` 与 Python 双跑完成历史使命并正式退役：仓库移除 `server.py`、`requirements.txt`、`legacy/` 与 `tests/contract/`，实现零 Python 依赖。

38 条路由契约与 `library.json` v1 默认结构改由 `crates/biliwave-server/tests/fixtures/routes_snapshot.json` 冻结，并由 `cargo test --workspace` 持续守护；`library.json` v1 Schema 100% 向前兼容的承诺保持不变。
