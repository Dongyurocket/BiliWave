# ADR-004：数据目录、分发形态与打包策略

- **状态**：已接受（Accepted）
- **日期**：2026-12-22
- **关联**：[桌面与安卓二次开发计划 v2.0](../plan/2026-12-21-desktop-exe-plan.md)

## 背景

v1.0.0 把数据写死在源码目录 `data/`，安装到 `C:\Program Files\` 会因 UAC 无写权限失败，也无法区分安装版与绿色便携版。路线 B 还需明确 Windows 分发形态、关闭窗口行为、可选重依赖处理以及双端外观与最低系统版本，避免迁移中途返工。

## 决策

确认以下 4 项实现细节：

1. **Windows 双形态发布**：同时提供 ① NSIS 安装包（`BiliWave_<ver>_x64-setup.exe`，含桌面/开始菜单快捷方式与卸载项），数据写入 `%APPDATA%\BiliWave`，缓存写入 `%LOCALAPPDATA%\BiliWave\cache`；② 绿色便携版（`BiliWave_<ver>_x64-portable.zip`，内置 `portable.flag`），检测到可执行文件同目录存在 `portable.flag` 时自动进入 `RuntimeMode::Portable`，数据就地存 `./data`，缓存存 `./data/cache`。
2. **默认关闭进托盘**：点击主窗口关闭按钮默认最小化到系统托盘并继续播放；设置面板提供「关闭按钮：最小化到托盘 / 直接退出」选项。
3. **可选重依赖不打入主包**：`yt-dlp` 与 `faster-whisper` 不进入主安装包，确保主包体量控制在轻量区间（实测交付数据：Windows NSIS 安装包 **2.57 MB**、绿色便携版 ZIP **3.19 MB**、单体 EXE **6.91 MB**，Android `arm64-v8a` Release APK **17.74–17.97 MB**，优于早期 5–9 MB 方案估值；明细见 [交付验收记录](../changes/2026-12-22-route-b-v2-delivery.md)）。Windows 端保留外部 `yt-dlp.exe` 路径配置位，未配置时给出清晰中文提示；`faster-whisper` 不进入核心包；Android 首版聚焦 B 站曲库与本地音频，不引入外部 Python 工具。
4. **窗口外观与 Android 基线**：Windows 保留系统原生标题栏或轻量自绘拖拽栏，维持与现有液态玻璃全高侧栏的 visual-parity；Android 目标 `minSdk = 26`（Android 8.0+），首版主包以 `arm64-v8a` 为主控体积。

## 后果

- `AppPaths` 必须从启动时解析 `RuntimeMode` 并注入核心，禁止在业务代码中写死 `data/` 路径。
- 打包脚本需要分别产出 NSIS 安装包与带 `portable.flag` 的便携压缩包，并在无 Python 干净环境分别验收落盘位置。
- 缺失外部工具时功能降级为清晰提示，而不是启动失败或体积膨胀。
- Windows/Android 双端可依据同一数据模型与路径语义实现导入导出互通。
