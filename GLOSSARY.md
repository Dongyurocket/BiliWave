# BiliWave 领域术语表

本表统一 Windows 桌面端与 Android 端共享的领域语言。定义只描述概念本身，架构取舍见 `doc/adr/`。

## 架构与契约

**BiliWaveCore**：
双端共享的纯 Rust 业务核心，承载 WBI 签名、B 站接口解析、歌词、曲库、缓存与凭据抽象，不依赖平台 GUI。
_所属模块_：`crates/biliwave-core`

**BiliWaveServer**：
Windows 端进程内本地 HTTP 服务，向 `web/` 前端提供兼容 v1 的 `/api/*` 路由与媒体流代理，仅绑定回环地址。
_所属模块_：`crates/biliwave-server`

**ContractBaseline**：
由原 `server.py` 冻结的 v1 行为基线，包含 38 条路由集合、`library.json` v1 默认结构与纯函数行为，用于迁移期 Python 与 Rust 双跑对照。
_所属模块_：`server.py`、`tests/contract/`

## 曲库与播放

**Track**：
曲库中一条可播放的音乐条目，记录来源（B 站或本地）、标题、歌手、封面、时长、来源链接与标识、收藏与裁剪点等元数据。
_所属模块_：`biliwave-core`（曲库领域）、`server.py`

**Playlist**：
由 `id`、`name`、`trackIds` 与 `createdAt` 组成的有序曲目引用集合，不拥有曲目本身。
_所属模块_：`biliwave-core`（曲库领域）、`server.py`

**LibraryStore**：
曲库持久化文档的拥有者，负责曲目、歌单与设置的加载、默认值合并、损坏备份与原子保存。
_所属模块_：`crates/biliwave-core/src/library.rs`（v1 只读基线对照见 `server.py`）

**LibraryV1**：
版本号为 `1` 的 `library.json` 文档契约，顶层由 `version`、`tracks`、`playlists`、`settings` 构成，向前兼容 v1.0.0 用户数据。
_所属模块_：`crates/biliwave-core`（`library`）、`tests/contract/`

**StreamTier**：
针对单一曲目的音视频流质量档位，标识 B 站 DASH 响应中的音频或视频清晰度与编码选择（如 Hi-Res、Dolby、1080P AVC）。
_所属模块_：`crates/biliwave-core`（`bilibili`、`cache`）

## 运行环境与安全

**RuntimeMode**：
应用运行期的数据布局模式：`Portable` 由可执行文件同目录的 `portable.flag` 触发并就地使用 `./data`；`Installed` 使用系统应用数据目录。
_所属模块_：`crates/biliwave-core`（`paths`）

**AppPaths**：
按运行模式与平台目录解析出的目录集合，包含数据目录、缓存目录、本地音频目录与 `library.json` 路径。
_所属模块_：`crates/biliwave-core`（`paths`）

**SessionToken**：
桌面端本地 HTTP 服务启动时生成的一次性会话凭据，前端通过 `X-BiliWave-Token` 请求头携带以证明同源会话身份。
_所属模块_：`crates/biliwave-server`（`token`）

**CredentialStore**：
平台无关的敏感凭据读写接缝；生产实现由各端平台安全存储适配器提供，测试使用进程内实现。
_所属模块_：`crates/biliwave-core`（`credentials`）
