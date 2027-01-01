# BiliWave 领域术语表

本表统一 Windows、macOS 与 Android 三端共享的领域语言。定义只描述概念本身，架构取舍见 `doc/adr/`。

## 架构与契约

**BiliWaveCore**：
三端共享的纯 Rust 业务核心，承载 WBI 签名、B 站接口解析、歌词、曲库、缓存、凭据抽象与更新校验，不依赖平台 GUI。
_所属模块_：`crates/biliwave-core`

**BiliWaveServer**：
桌面端（Windows / macOS）进程内本地 HTTP 服务，向 `web/` 前端提供冻结的 38 条 `/api/*` 路由与媒体流代理，仅绑定回环地址。
_所属模块_：`crates/biliwave-server`

**ContractBaseline**：
冻结的 API 与曲库契约基线，包含 38 条路由集合、`library.json` v1 默认结构与核心纯函数行为，由 Rust 集成测试持续守护。
_所属模块_：`crates/biliwave-server/tests/fixtures/routes_snapshot.json`、`crates/biliwave-server/tests/`

## 曲库与播放

**Track**：
曲库中一条可播放的音乐条目，记录来源（B 站或本地）、标题、歌手、封面、时长、来源链接与标识、收藏与裁剪点等元数据。
_所属模块_：`biliwave-core`（曲库领域）

**Collection（合集）**：
曲库内对同源多集内容（同一 `bvid` 下 ≥ 2 条多 P 分集、同一视频的拆章切片 `isChapter == true`，或带显式 `collectionId` 的系列条目）的自动视图聚合单元，零新增 `library.json` 顶层字段。在曲库中默认折叠为单张可展开合集卡，内部锁定按集正序排列（支持正/倒序切换与客户端本地断点续播），区别于用户跨曲目手工策划的「歌单（Playlist）」。
_所属模块_：`biliwave-core`（曲库领域）、`biliwave-ffi`、`android/`、`web/`

**Playlist（歌单）**：
持久化保存在 `library.json` 中的主题曲目引用集合，由 `id`、`name`、`trackIds`、`createdAt` 与可选的歌单级默认播放模式 `defaultPlayMode` 组成，不拥有曲目本身（移出曲目或删除歌单绝不删除曲库原曲目）。桌面端（Windows / macOS）与 Android 端统一使用「**曲库 / 歌单 / 播放队列**」三层术语，全面停用易与播放队列混淆的「播放列表」。
_所属模块_：`biliwave-core`（曲库领域）、`biliwave-server`、`biliwave-ffi`、`web/`、`android/`

**PlayQueue（播放队列）**：
当前播放会话的临时待播排班表，记录队列来源（如曲库筛选视图或指定歌单）、原始序列（`originalItems`）、当前生效播放序列（`activeItems`，顺序态与原始序列一致，随机态为显式 Fisher-Yates 洗牌序列）及当前位置。在队列中插队、移除、洗牌或清空绝不改动曲库与歌单；可一键「另存为歌单」沉淀为持久化歌单，并在客户端保留轻量快照用于冷启动续接。
_所属模块_：`android/`（`PlaybackQueue`、`PlaybackController`）、`web/`（前端队列引擎）

**PlayMode（播放模式）**：
控制播放队列推进与循环行为的 4 态枚举：`list_loop`（列表循环，兼容旧 `library.json` 默认与历史值 `sequence`）、`shuffle`（随机播放，基于显式 Fisher-Yates 洗牌整轮不重复遍历并支持历史上一首回退）、`single`（单曲循环）与 `order_once`（顺序播完停止）。全局偏好保存在 `settings.playMode`，单个歌单可通过可选的 `Playlist.defaultPlayMode` 覆盖全局设置（未设置时跟随全局）。
_所属模块_：`crates/biliwave-core`（`library`）、`biliwave-ffi`、`biliwave-server`、`android/`、`web/`

**LibraryStore**：
曲库持久化文档的拥有者，负责曲目、歌单与设置的加载、默认值合并、损坏备份与原子保存。
_所属模块_：`crates/biliwave-core/src/library.rs`

**LibraryV1**：
版本号为 `1` 的 `library.json` 文档契约，顶层由 `version`、`tracks`、`playlists`、`settings` 构成，保持向前兼容。
_所属模块_：`crates/biliwave-core`（`library`）、`crates/biliwave-server/tests/fixtures/routes_snapshot.json`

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
