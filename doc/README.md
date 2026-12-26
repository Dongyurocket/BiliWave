# BiliWave 项目文档导航

本索引区分**现行规范**、**架构决策与交付记录**以及**专题规划（进行中 / 已完成归档）**，便于开发者与 AI 协作者按需检索。

## 现行规范（唯一真相源）

- [README.md](../README.md) — 面向普通用户的下载指南、核心特性、仓库结构、构建命令与开源归属
- [AGENTS.md](../AGENTS.md) — 面向 AI 协作者的架构边界、红线约束与全量验证命令
- [GLOSSARY.md](../GLOSSARY.md) — Windows / macOS / Android 跨端共享领域术语表（含三列表与 4 态播放模式定义）
- [CHANGELOG.md](../CHANGELOG.md) — 标准版本演进记录（`v1.0.0` → `v3.3.2` → `[Unreleased]`）

## 架构决策（ADR）与交付记录

- `doc/adr/` — 长期生效的关键架构决策：
  - [ADR-001-route-b-shared-rust-core.md](adr/ADR-001-route-b-shared-rust-core.md) — 路线 B 共享 Rust 核心与端原生轻壳
  - [ADR-002-api-and-library-contract-compatibility.md](adr/ADR-002-api-and-library-contract-compatibility.md) — 38 路由冻结与 `library.json` v1 兼容契约
  - [ADR-003-local-security-and-credential-seam.md](adr/ADR-003-local-security-and-credential-seam.md) — 本地服务安全边界与凭据抽象接缝
  - [ADR-004-data-dirs-and-packaging-policy.md](adr/ADR-004-data-dirs-and-packaging-policy.md) — 数据目录布局、官方发布范围（Windows / Android）与 macOS 用户自建打包/签名策略
- `doc/changes/` — 里程碑交付与实测数据：
  - [2026-12-22-route-b-v2-delivery.md](changes/2026-12-22-route-b-v2-delivery.md) — BiliWave v2.0.0（路线 B）双端实施与实测验收记录

## 专题规划（进行中 / 已完成归档）

### 进行中

（当前无进行中的专题规划）

### 已完成归档（按需追溯，日常开发无需通读）

- [2026-12-26-desktop-cover-loading-failure-fix-plan.md](plan/2026-12-26-desktop-cover-loading-failure-fix-plan.md) — BiliWave 桌面端封面加载失败根因诊断与系统修复计划（已完成并随 `v3.3.2` 发布：定案 `D-01 = A`、`D-02 = A`、`D-03 = A`，Batch C0–C3 全量落地，Web 离线单测 101 项 + 离线浏览器 CDP E2E 8 场景 57 断言 + Rust 全仓 250 项 + 桌面壳 38 项全绿）

- [2026-12-24-collaborator-merge-and-macos-release-plan.md](plan/2026-12-24-collaborator-merge-and-macos-release-plan.md) — BiliWave v3.1.0 合作者成果合并吸收与 macOS 桌面适配计划（Batch M1–M6 代码与本地自建脚本已随 `v3.1.0` 合入；按 `ADR-004` 2026-12-26 修订，macOS 不纳入官方 Release 资产，仅保留用户自行构建指引并归档）

- [2026-12-25-cross-platform-deep-audit-and-optimization-plan.md](plan/2026-12-25-cross-platform-deep-audit-and-optimization-plan.md) — BiliWave v3.2.1 跨平台全栈深度审计与系统性优化总计划（已完成并随 `v3.3.0` 发布：定案 `D-01`–`D-08` 全选推荐方案 A，Batch O1–O6 107 项问题全量落地，704 项自动化测试 + 39 项离线浏览器 E2E 全绿、0 Clippy / 0 未纳管 Lint 警告，双端未登录 90 张 + 已登录 85 张回归实拍闭环通过）

- [2026-12-25-android-discover-link-and-favorites-fix-plan.md](plan/2026-12-25-android-discover-link-and-favorites-fix-plan.md) — BiliWave Android 发现页链接入口原地化与收藏夹分类切换（全部 / 我追的 / 自建）根因修复优化计划（已完成 2026-12-25：定案 D-01=A、D-02=A、D-03=A2、D-04=A，Batch F1–F3 全量落地，276 项 JVM 单测 + 0 Lint errors + 7/7 全套 Compose UI 回归测试 + AVD 浅/深双主题含切换「我追的」实拍验收通过）

- [2026-12-24-android-subscribed-collections-and-batch-import-plan.md](plan/2026-12-24-android-subscribed-collections-and-batch-import-plan.md) — BiliWave v3.2.0 计划：Android 追更合集/批量导入移植与 v1 残留彻底清理（已完成 `v3.2.0`：`A-01` 选极简 2 键版 A1、`A-02`–`A-04` 全选 A，Batch S1–S6 全量落地、Android 270 项 JVM 单测 + 0 Lint + R8 构建 + AVD 双主题实拍验收通过，彻底退役 `server.py`/`legacy/`/`tests/contract/` 实现零 Python 依赖）

- [2026-12-23-android-v3-ux-aesthetics-fluidity-master-plan.md](plan/2026-12-23-android-v3-ux-aesthetics-fluidity-master-plan.md) — BiliWave Android 3.0 全面体验重塑总架构与实施计划（`D-01–D-06` 全选 A，Batch V1–V6 全量实施、235 项 JVM 单测全绿、模拟器多级界面前后对照与 `bench_android_jank.ps1` 压测验收通过，随 `v3.0.0` 发布）

- [2026-12-23-desktop-favorites-and-android-full-audit-plan.md](plan/2026-12-23-desktop-favorites-and-android-full-audit-plan.md) — BiliWave 全端体验升级、Android 18 项压测 + 38 项逻辑与交互深度审计、自动化测试体系与桌面端「B 站收藏夹」总计划方案（Batch M1–M6 全量合入、自动化门禁与模拟器前后复测验收全部通过）

- [2026-12-23-live-ui-gesture-logic-audit-plan.md](plan/2026-12-23-live-ui-gesture-logic-audit-plan.md) — 双端实机/模拟器 UI、手势与播放逻辑深度审计及 22 项缺陷分批整改方案（Batch R1–R4 及双端实拍验收全部通过，随 `v2.6.1` 发布）

- [2026-12-23-full-audit-login-discover-ui-remediation-plan.md](plan/2026-12-23-full-audit-login-discover-ui-remediation-plan.md) — 全端深度审计（84 条已核验缺陷）、安卓登录/发现页根治、安卓全端 UI 统一重塑（"BiliWave Tactile Depth"）与双端安全/稳定性/CI 分批修复规划（Batch 1–6 及双架构 `.so`/APK 已完成离线验收，随 `v2.6.0` 发布）

- [2026-12-23-android-ui-unification-and-audit-plan.md](plan/2026-12-23-android-ui-unification-and-audit-plan.md) — Android 端全页面风格统一（对齐曲库标杆）与 UI/逻辑深度审计优化方案（Batch A1–A5 已验收，随 `v2.5.0` 发布）

- [2026-12-23-library-ux-redesign-and-multipart-collection-plan.md](plan/2026-12-23-library-ux-redesign-and-multipart-collection-plan.md) — 曲库界面美学减负与多 P / 有声书合集体系优化方案（Batch C1–C4 及 `.so` 重编已验收）

- [2026-12-22-android-desktop-discover-and-interaction-plan.md](plan/2026-12-22-android-desktop-discover-and-interaction-plan.md) — 双端发现页试听与入库解耦、Android 发现能力拉齐与手势体系、Windows 桌面端交互优化方案（Batch I1–I6 已验收，随 `v2.3.0` 发布）

- [2026-12-22-toast-updater-and-docs-plan.md](plan/2026-12-22-toast-updater-and-docs-plan.md) — Android 轻量提示胶囊重塑、双端应用内检查更新与人机友好文档精简方案（Batch U1–U4 已验收）

- [2026-12-22-settings-ux-and-queue-playback-model-plan.md](plan/2026-12-22-settings-ux-and-queue-playback-model-plan.md) — 设置页心智减负与「曲库 / 歌单 / 播放队列」及 4 态循环随机体系优化方案（Batch P1–P4 已验收）
- [2026-12-22-architecture-ux-attribution-improvement-plan.md](plan/2026-12-22-architecture-ux-attribution-improvement-plan.md) — 全端架构、单端交互体验、视觉外观与开源署名合规改进计划（Batch 0–5 及品牌图标已验收）
- [2026-12-21-desktop-exe-plan.md](plan/2026-12-21-desktop-exe-plan.md) — 独立桌面应用（`.exe`）与 Android 端跨平台重构计划（路线 B Phase 0–5 已验收）

## 维护约定

1. 涉及架构调整、桌面壳/安卓端改造或打包策略变更时，先更新 `doc/plan/` 并在必要时补充 ADR。
2. 未实测的体积、内存或耗时数据须标注「方案估值」，待实测后再更新。
3. 新增或归档重要文档后，同步更新本索引页。
