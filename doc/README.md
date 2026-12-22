# BiliWave 项目文档导航

本目录用于维护 BiliWave 二次开发（共享 Rust 核心 + 独立 Windows 桌面应用 `.exe` + Android 原生应用 `.apk`）过程中的规划方案、架构决策记录与变更文档。

## 目录结构

- `doc/plan/` — 分阶段规划方案、需求设计、实施路线与验收标准
  - [2026-12-21-desktop-exe-plan.md](plan/2026-12-21-desktop-exe-plan.md)：BiliWave 独立桌面应用（`.exe`）与安卓端跨端二次开发计划方案（v2.0，已确认采用**路线 B**：共享 Rust 核心 `biliwave-core` + Windows Tauri v2 + Android Kotlin/Compose/Media3）
- `doc/adr/`（已完成）— 关键架构决策记录：
  - [ADR-001-route-b-shared-rust-core.md](adr/ADR-001-route-b-shared-rust-core.md)
  - [ADR-002-api-and-library-contract-compatibility.md](adr/ADR-002-api-and-library-contract-compatibility.md)
  - [ADR-003-local-security-and-credential-seam.md](adr/ADR-003-local-security-and-credential-seam.md)
  - [ADR-004-data-dirs-and-packaging-policy.md](adr/ADR-004-data-dirs-and-packaging-policy.md)
- `doc/changes/`（已完成）— 各阶段实施记录、实测体积/内存/启动数据与发版说明：
  - [2026-12-22-route-b-v2-delivery.md](changes/2026-12-22-route-b-v2-delivery.md)：BiliWave v2.0.0（路线 B）Windows `.exe` 与 Android `.apk` 全量实施与验收交付记录

## 维护约定

1. 涉及架构调整、桌面壳/安卓端改造或打包策略变更时，先更新 `doc/plan/` 中的方案并确认后再动代码。
2. 文档中尚未实测的体量、内存或耗时数据须显式标注「方案估值」，待打包实测后再替换为实测值。
3. 新增重要规划或架构文档后，同步更新本导航页与根目录 [README.md](../README.md) 中的文档入口。
