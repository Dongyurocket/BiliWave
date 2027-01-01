# ADR-004：数据目录、分发形态与打包策略

- **状态**：已接受（Accepted）
- **日期**：2026-12-22（2026-12-24 修订：补充 macOS 数据目录、双架构分发与签名策略 D-02/D-03）
- **关联**：[桌面与安卓跨平台架构计划 v2.0](../plan/2026-12-21-desktop-exe-plan.md)、[合作者成果合并吸收与 macOS 正式版发布计划](../plan/2026-12-24-collaborator-merge-and-macos-release-plan.md)

## 背景

v1.0.0 把数据写死在源码目录 `data/`，安装到 `C:\Program Files\` 会因 UAC 无写权限失败，也无法区分安装版与绿色便携版。路线 B 还需明确 Windows 分发形态、关闭窗口行为、可选重依赖处理以及双端外观与最低系统版本，避免迁移中途返工。

## 决策

确认以下 4 项实现细节：

1. **Windows 双形态发布**：同时提供 ① NSIS 安装包（`BiliWave_<ver>_x64-setup.exe`，含桌面/开始菜单快捷方式与卸载项），数据写入 `%APPDATA%\BiliWave`，缓存写入 `%LOCALAPPDATA%\BiliWave\cache`；② 绿色便携版（`BiliWave_<ver>_x64-portable.zip`，内置 `portable.flag`），检测到可执行文件同目录存在 `portable.flag` 时自动进入 `RuntimeMode::Portable`，数据就地存 `./data`，缓存存 `./data/cache`。
2. **默认关闭进托盘**：点击主窗口关闭按钮默认最小化到系统托盘并继续播放；设置面板提供「关闭按钮：最小化到托盘 / 直接退出」选项。
3. **可选重依赖不打入主包**：`yt-dlp` 与 `faster-whisper` 不进入主安装包，确保主包体量控制在轻量区间（实测交付数据：Windows NSIS 安装包 **2.57 MB**、绿色便携版 ZIP **3.19 MB**、单体 EXE **6.91 MB**，Android `arm64-v8a` Release APK **17.74–17.97 MB**，优于早期 5–9 MB 方案估值；明细见 [交付验收记录](../changes/2026-12-22-route-b-v2-delivery.md)）。Windows 端保留外部 `yt-dlp.exe` 路径配置位、macOS 端保留外部 `yt-dlp` 路径配置位，未配置时给出清晰中文提示；`faster-whisper` 不进入核心包；Android 首版聚焦 B 站曲库与本地音频，不引入外部 Python 工具。
4. **窗口外观与 Android 基线**：Windows 与 macOS 保留原生/轻量系统窗口交互，维持与现有液态玻璃全高侧栏的 visual-parity；macOS 最低系统版本为 `macOS 12.0+`；Android 目标 `minSdk = 26`（Android 8.0+），首版主包以 `arm64-v8a` 为主控体积。
5. **macOS 双架构分发与数据目录（D-02）**：
   - 通过独立平台配置 `desktop/src-tauri/tauri.macos.conf.json` 与构建脚本 `scripts/build_macos.sh` 产出按架构拆分的 `.dmg` 镜像：`BiliWave_<ver>_macos-aarch64.dmg`（Apple Silicon）与 `BiliWave_<ver>_macos-x64.dmg`（Intel），随包打入 `LICENSE` 与 `NOTICE`；单包体积**方案估值约 4–7 MB**（待 macOS CI 首次正式产出后以实际字节数回填）。
   - 安装模式数据写入 `~/Library/Application Support/BiliWave`，缓存写入 `~/Library/Caches/BiliWave/cache`；便携模式由 `BiliWave.app` 同级目录（从 `BiliWave.app/Contents/MacOS` 上溯 3 级）存在 `portable.flag` 触发，数据就地存 `./data`、缓存存 `./data/cache`。
   - `scripts/release_checksums.ps1` 统一将 Windows（`.exe` / `.zip`）、macOS（`.dmg`）与 Android（`.apk`）产物汇总写入 `SHA256SUMS.txt`。
6. **macOS 代码签名与公证双档位（D-03）**：
   - 默认无 Apple Developer 证书时，自动对 `BiliWave.app` 执行 ad-hoc 签名（`codesign --force --deep --sign -`）并重封、校验 `.dmg`，同时在文档与 Release Notes 提供 Gatekeeper 放行命令（`xattr -dr com.apple.quarantine /Applications/BiliWave.app`）。
   - `scripts/build_macos.sh` 与 `.github/workflows/release.yml` 预留可选 Secrets（`APPLE_CERTIFICATE`、`APPLE_CERTIFICATE_PASSWORD`、`APPLE_SIGNING_IDENTITY`、`APPLE_ID`、`APPLE_PASSWORD`、`APPLE_TEAM_ID`），未来配齐证书即可零改动切换为 Developer ID 正式签名与 `xcrun notarytool` 公证 + `stapler` 装订。

## 后果

- `AppPaths` 必须从启动时解析 `RuntimeMode` 并注入核心，禁止在业务代码中写死 `data/` 路径。
- 打包脚本分别产出 Windows NSIS / 便携 ZIP（在无 Python 干净环境验收落盘位置）与 Android 签名 APK，并保留 macOS 自建脚本供用户按需本地打包校验。
- 缺失外部工具时功能降级为清晰提示，而不是启动失败或体积膨胀。
- Windows / macOS / Android 三端可依据同一数据模型与路径语义实现导入导出互通。

---

## 2026-12-26 / 2026-12-28 发布与 CI 范围修订（macOS 彻底转为仅用户本地自行构建）

- **日期**：2026-12-26（2026-12-28 补充：同步彻底移除 GitHub Actions macOS CI 任务）
- **状态**：已生效（Accepted）

自 `v3.3.2` 起，官方 GitHub Releases 发行范围收敛为 **Windows（`x64-setup.exe` 安装版 + `x64-portable.zip` 便携版）**与 **Android（`android-arm64.apk` 正式签名版）**，并汇总生成对应 `SHA256SUMS.txt` 与 `build-manifest.json`：

1. **永久停止 macOS 官方发布与 GitHub Actions macOS 任务**：官方发布流程不再构建、触发或上传 macOS `.dmg` 资产；`.github/workflows/ci.yml` 与 `.github/workflows/release.yml` 均彻底移除 macOS Runner 任务（避免托管 macOS arm64 队列长期拥堵超时），仅在常规脚本校验中执行 `bash -n scripts/build_macos.sh` 静态语法检查。
2. **保留用户自行构建能力与社区反馈渠道**：仓库继续保留 `desktop/src-tauri/tauri.macos.conf.json`、`scripts/build_macos.sh` 及上述 macOS 数据目录、ad-hoc / Developer ID 双档位签名与 Gatekeeper 放行说明，并在 `README.md` 与 GitHub Release Notes 固定标注本地自建步骤；如 macOS 构建或使用中发现问题，欢迎用户通过 GitHub Issue 或 Pull Request 反馈与协作修复。
