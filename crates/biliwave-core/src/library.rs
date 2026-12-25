//! 曲库持久化与领域操作（`library.json` v1 兼容）。
//!
//! 覆盖曲目导入、字段修补、智能洗歌名、拆章拆分、歌单 CRUD、设置更新与脱敏备份恢复。
//! 持久化统一使用同目录临时文件加原子替换，并在落盘失败时回滚内存文档与脏标记。

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fmt;
use std::fs;
use std::io;
use std::ops::Deref;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

use regex::Regex;
use serde::de::{self, Deserializer};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use uuid::Uuid;

use crate::bilibili::{clear_login_settings, ChapterTimeline};
use crate::cache::{resolve_managed_local_path, CacheManager, CacheStats};
use crate::error::CoreError;
use crate::util::{python_round_to, write_file_atomic};

/// 损坏曲库进入只读保护模式时的统一错误提示（供 FFI 精确映射 `CorruptLibrary`，`BW-003` / `BW-017`）。
pub const CORRUPT_LIBRARY_READONLY_MSG: &str =
    "曲库文件损坏，已进入只读保护模式以防覆盖原数据，请先恢复备份或在界面确认重建后再保存";

/// 默认优先 UP 列表：VV音乐局、JLRS-jayfm。
pub fn default_priority_ups() -> Vec<PriorityUp> {
    vec![
        PriorityUp {
            mid: 9_666_167,
            name: "VV音乐局".to_string(),
            tag: "Hi-Res 无损".to_string(),
        },
        PriorityUp {
            mid: 3_493_082_817_366_845,
            name: "JLRS-jayfm".to_string(),
            tag: "百万录音棚".to_string(),
        },
    ]
}

/// 优先推荐 UP 主条目。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct PriorityUp {
    /// UP 主 mid。
    pub mid: i64,
    /// UP 主名称。
    pub name: String,
    /// 标签说明。
    pub tag: String,
}

struct Redacted;

impl fmt::Debug for Redacted {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("\"<redacted>\"")
    }
}

/// 曲库设置（完整覆盖 v1.0.0 的 14 个键，并保留未知扩展字段）。
#[derive(Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// 音量（0–1）。
    pub volume: f64,
    /// 播放模式。
    #[serde(rename = "playMode")]
    pub play_mode: String,
    /// 是否显示可视化。
    pub visualizer: bool,
    /// 是否启用黑胶模式。
    #[serde(rename = "vinylMode")]
    pub vinyl_mode: bool,
    /// 是否自动缓存。
    #[serde(rename = "autoCache")]
    pub auto_cache: bool,
    /// 缓存上限（MB），0 表示清空且禁用，负数表示不限制。
    #[serde(rename = "maxCacheMB")]
    pub max_cache_mb: i64,
    /// B 站 SESSDATA（敏感，仅落盘与内部使用）。
    pub sessdata: String,
    /// B 站 bili_jct（敏感，仅落盘与内部使用）。
    #[serde(rename = "biliJct")]
    pub bili_jct: String,
    /// B 站 DedeUserID。
    #[serde(rename = "dedeUserId")]
    pub dede_user_id: String,
    /// 设备指纹（默认 `<uuid4>infoc`）。
    pub buvid3: String,
    /// 登录用户信息（结构与 B 站接口一致）。
    pub user: Option<Value>,
    /// 偏好清晰度 qn。
    #[serde(rename = "preferredQn")]
    pub preferred_qn: i64,
    /// 是否启用 Hi-Res。
    #[serde(rename = "enableHiRes")]
    pub enable_hi_res: bool,
    /// 优先推荐 UP 列表。
    #[serde(
        rename = "priorityUps",
        default = "default_priority_ups",
        deserialize_with = "deserialize_priority_ups"
    )]
    pub priority_ups: Vec<PriorityUp>,
    /// 未知/未来扩展设置字段，原样保留。
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

fn deserialize_priority_ups<'de, D>(deserializer: D) -> Result<Vec<PriorityUp>, D::Error>
where
    D: Deserializer<'de>,
{
    let parsed = Option::<Vec<PriorityUp>>::deserialize(deserializer)?;
    // 仅在缺失或为 null 时回填默认列表，保留用户显式清空后的空列表 `[]`（CD-12）。
    Ok(parsed.unwrap_or_else(default_priority_ups))
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            volume: 0.85,
            play_mode: "sequence".to_string(),
            visualizer: false,
            vinyl_mode: false,
            auto_cache: true,
            max_cache_mb: 500,
            sessdata: String::new(),
            bili_jct: String::new(),
            dede_user_id: String::new(),
            buvid3: format!("{}infoc", Uuid::new_v4()),
            user: None,
            preferred_qn: 0,
            enable_hi_res: true,
            priority_ups: default_priority_ups(),
            extra: BTreeMap::new(),
        }
    }
}

impl fmt::Debug for Settings {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        // 调试输出脱敏 sessdata 与 biliJct，避免凭据进入日志。
        f.debug_struct("Settings")
            .field("volume", &self.volume)
            .field("play_mode", &self.play_mode)
            .field("visualizer", &self.visualizer)
            .field("vinyl_mode", &self.vinyl_mode)
            .field("auto_cache", &self.auto_cache)
            .field("max_cache_mb", &self.max_cache_mb)
            .field("sessdata", &Redacted)
            .field("bili_jct", &Redacted)
            .field("dede_user_id", &self.dede_user_id)
            .field("buvid3", &self.buvid3)
            .field("user", &self.user)
            .field("preferred_qn", &self.preferred_qn)
            .field("enable_hi_res", &self.enable_hi_res)
            .field("priority_ups", &self.priority_ups)
            .field("extra", &self.extra)
            .finish()
    }
}

/// 对外展示的设置视图：移除 `sessdata` 与 `biliJct`，补充 `hasCookie`。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct SettingsView {
    /// 音量（0–1）。
    pub volume: f64,
    /// 播放模式。
    #[serde(rename = "playMode")]
    pub play_mode: String,
    /// 是否显示可视化。
    pub visualizer: bool,
    /// 是否启用黑胶模式。
    #[serde(rename = "vinylMode")]
    pub vinyl_mode: bool,
    /// 是否自动缓存。
    #[serde(rename = "autoCache")]
    pub auto_cache: bool,
    /// 缓存上限（MB）。
    #[serde(rename = "maxCacheMB")]
    pub max_cache_mb: i64,
    /// B 站 DedeUserID。
    #[serde(rename = "dedeUserId")]
    pub dede_user_id: String,
    /// 设备指纹。
    pub buvid3: String,
    /// 登录用户信息。
    pub user: Option<Value>,
    /// 偏好清晰度 qn。
    #[serde(rename = "preferredQn")]
    pub preferred_qn: i64,
    /// 是否启用 Hi-Res。
    #[serde(rename = "enableHiRes")]
    pub enable_hi_res: bool,
    /// 优先推荐 UP 列表。
    #[serde(rename = "priorityUps")]
    pub priority_ups: Vec<PriorityUp>,
    /// 其他扩展设置字段（不含敏感键）。
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
    /// 是否已保存登录 Cookie（`sessdata` 非空白）。
    #[serde(rename = "hasCookie")]
    pub has_cookie: bool,
}

impl Default for SettingsView {
    fn default() -> Self {
        Settings::default().view()
    }
}

impl Settings {
    /// 是否持有非空登录 Cookie。
    pub fn has_cookie(&self) -> bool {
        !self.sessdata.trim().is_empty()
    }

    /// 生成不包含敏感凭据的展示视图。
    pub fn view(&self) -> SettingsView {
        let mut extra = self.extra.clone();
        for key in ["sessdata", "biliJct", "hasCookie"] {
            extra.remove(key);
        }
        SettingsView {
            volume: self.volume,
            play_mode: self.play_mode.clone(),
            visualizer: self.visualizer,
            vinyl_mode: self.vinyl_mode,
            auto_cache: self.auto_cache,
            max_cache_mb: self.max_cache_mb,
            dede_user_id: self.dede_user_id.clone(),
            buvid3: self.buvid3.clone(),
            user: self.user.clone(),
            preferred_qn: self.preferred_qn,
            enable_hi_res: self.enable_hi_res,
            priority_ups: self.priority_ups.clone(),
            extra,
            has_cookie: self.has_cookie(),
        }
    }
}

impl From<&Settings> for SettingsView {
    fn from(settings: &Settings) -> Self {
        settings.view()
    }
}

impl From<Settings> for SettingsView {
    fn from(settings: Settings) -> Self {
        settings.view()
    }
}

/// 曲库中的一条曲目。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Track {
    /// 曲目唯一标识（`tr_<10 hex>`）。
    pub id: String,
    /// 来源（`bilibili`、`local` 等）。
    pub source: String,
    /// B 站 BV 号。
    pub bvid: String,
    /// B 站 cid。
    pub cid: i64,
    /// B 站分 P 序号。
    pub page: i64,
    /// 标题。
    pub title: String,
    /// 歌手/UP 主。
    pub artist: String,
    /// 专辑名。
    pub album: String,
    /// 封面地址。
    pub cover: String,
    /// 时长（秒）。
    pub duration: i64,
    /// 来源页面链接。
    #[serde(rename = "sourceUrl")]
    pub source_url: String,
    /// 是否收藏。
    pub favorite: bool,
    /// 裁剪起点（秒）。
    #[serde(rename = "trimStart")]
    pub trim_start: f64,
    /// 裁剪终点（秒）。
    #[serde(rename = "trimEnd")]
    pub trim_end: f64,
    /// 播放次数。
    #[serde(rename = "playCount")]
    pub play_count: i64,
    /// 加入曲库时间（Unix 秒）。
    #[serde(rename = "addedAt")]
    pub added_at: i64,
    /// 本地音频路径（仅本地导入曲目）。
    #[serde(rename = "local_path", skip_serializing_if = "Option::is_none")]
    pub local_path: Option<String>,
    /// 共享缓存键（章节拆分曲目共用）。
    #[serde(rename = "cacheKey", skip_serializing_if = "Option::is_none")]
    pub cache_key: Option<String>,
    /// 是否为章节拆分曲目。
    #[serde(rename = "isChapter", skip_serializing_if = "Option::is_none")]
    pub is_chapter: Option<bool>,
    /// 歌词时间偏移（秒）。
    #[serde(rename = "lyricOffset", skip_serializing_if = "Option::is_none")]
    pub lyric_offset: Option<f64>,
    /// 当前音质标签。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub quality: Option<String>,
    /// 未知/未来扩展字段，原样保留。
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

impl Default for Track {
    fn default() -> Self {
        Self {
            id: String::new(),
            source: "bilibili".to_string(),
            bvid: String::new(),
            cid: 0,
            page: 1,
            title: "Untitled".to_string(),
            artist: "Unknown".to_string(),
            album: String::new(),
            cover: String::new(),
            duration: 0,
            source_url: String::new(),
            favorite: false,
            trim_start: 0.0,
            trim_end: 0.0,
            play_count: 0,
            added_at: 0,
            local_path: None,
            cache_key: None,
            is_chapter: None,
            lyric_offset: None,
            quality: None,
            extra: BTreeMap::new(),
        }
    }
}

impl Track {
    /// 曲目实际音频缓存键：若设置了非空 `cacheKey`（拆章合集共享）则使用它，否则回退 `id`。
    pub fn effective_cache_key(&self) -> &str {
        self.cache_key
            .as_deref()
            .filter(|key| !key.is_empty())
            .unwrap_or(&self.id)
    }

    /// 曲目封面代理地址；无封面时为空字符串。
    pub fn cover_proxy(&self) -> String {
        if self.cover.is_empty() {
            String::new()
        } else {
            format!("/api/cover/{}", self.id)
        }
    }

    /// 判断曲目当前是否已有可用缓存（本地曲目强制校验受管目录边界，其他检查音频缓存，`CD-12`）。
    pub fn is_cached(&self, cache: &CacheManager) -> bool {
        if self.source == "local" {
            match (self.local_path.as_deref(), cache.local_audio_dir()) {
                (Some(path), Some(managed_dir)) => {
                    crate::cache::resolve_managed_local_path(path, managed_dir).is_some()
                }
                _ => false,
            }
        } else {
            cache
                .get_cached_audio_path(&self.id, self.cache_key.as_deref())
                .is_some()
        }
    }

    /// 生成带缓存状态与封面代理的展示结构。
    pub fn enrich(&self, cache: &CacheManager, caching: bool) -> EnrichedTrack {
        let cached = self.is_cached(cache);
        EnrichedTrack::from_track(self, cached, caching)
    }
}

/// 在 `Track` 基础上附加缓存状态与封面代理的展示条目。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EnrichedTrack {
    /// 原始曲目字段（展平到同一 JSON 对象）。
    #[serde(flatten)]
    pub track: Track,
    /// 是否已有可用缓存。
    #[serde(default)]
    pub cached: bool,
    /// 是否正在后台缓存（由调用方注入进程内任务状态）。
    #[serde(default)]
    pub caching: bool,
    /// 封面代理地址。
    #[serde(rename = "coverProxy", default)]
    pub cover_proxy: String,
}

impl EnrichedTrack {
    /// 由曲目与状态构造展示条目。
    pub fn from_track(track: &Track, cached: bool, caching: bool) -> Self {
        Self {
            cover_proxy: track.cover_proxy(),
            track: track.clone(),
            cached,
            caching,
        }
    }
}

impl Deref for EnrichedTrack {
    type Target = Track;

    fn deref(&self) -> &Self::Target {
        &self.track
    }
}

/// 校验并归一化全局 `settings.playMode`（`CD-12`）：
/// - `"sequence"` 归一化为 `"list_loop"`；
/// - 接受 4 态标准值 `"list_loop"` / `"shuffle"` / `"single"` / `"order_once"`；
/// - 保留历史 v1 契约值 `"loop"` 以兼容旧曲库数据；
/// - 其余非法值返回 `CoreError::InvalidArgument`。
pub fn normalize_global_play_mode(raw: &str) -> Result<&'static str, CoreError> {
    match raw.trim() {
        "sequence" | "list_loop" => Ok("list_loop"),
        "shuffle" => Ok("shuffle"),
        "single" => Ok("single"),
        "order_once" => Ok("order_once"),
        "loop" => Ok("loop"),
        other => Err(CoreError::InvalidArgument(format!(
            "字段 `playMode` 无效：{other}（仅支持 list_loop、shuffle、single、order_once）"
        ))),
    }
}

/// 歌单级默认播放模式扩展键名（仅在非跟随全局时持久化到 `Playlist.extra`）。
pub const PLAYLIST_DEFAULT_PLAY_MODE_KEY: &str = "defaultPlayMode";

/// 校验并归一化歌单级 `defaultPlayMode` 字符串：
/// - `""` 与 `"follow_global"` 返回 `Ok(None)`（清除，恢复跟随全局）；
/// - `"sequence"` 与 `"list_loop"` 归一化为 `Ok(Some("list_loop"))`；
/// - `"shuffle"` / `"single"` / `"order_once"` 原样保留；
/// - 其他值返回 `CoreError::InvalidArgument`。
pub fn normalize_playlist_default_play_mode(raw: &str) -> Result<Option<&'static str>, CoreError> {
    match raw.trim() {
        "" | "follow_global" => Ok(None),
        "sequence" | "list_loop" => Ok(Some("list_loop")),
        "shuffle" => Ok(Some("shuffle")),
        "single" => Ok(Some("single")),
        "order_once" => Ok(Some("order_once")),
        other => Err(CoreError::InvalidArgument(format!(
            "字段 `defaultPlayMode` 无效：{other}（仅支持 list_loop、shuffle、single、order_once、follow_global 或空值）"
        ))),
    }
}

/// 从 JSON 值解析歌单级 `defaultPlayMode`：支持 `null`（清除）或合法模式字符串。
pub fn parse_playlist_default_play_mode_value(
    value: &Value,
) -> Result<Option<&'static str>, CoreError> {
    match value {
        Value::Null => Ok(None),
        Value::String(text) => normalize_playlist_default_play_mode(text),
        _ => Err(CoreError::InvalidArgument(
            "字段 `defaultPlayMode` 必须是字符串或 null".to_string(),
        )),
    }
}

/// 歌单：由 id、名称、曲目引用与创建时间组成。
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Playlist {
    /// 歌单唯一标识（`pl_<10 hex>`）。
    pub id: String,
    /// 歌单名称。
    pub name: String,
    /// 有序曲目 id 列表。
    #[serde(rename = "trackIds")]
    pub track_ids: Vec<String>,
    /// 创建时间（Unix 秒）。
    #[serde(rename = "createdAt")]
    pub created_at: i64,
    /// 未知/未来扩展字段，原样保留。
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

impl Playlist {
    /// 读取歌单级可选默认播放模式（归一化旧值 `"sequence"` → `"list_loop"`；
    /// 未设置或无效时返回 `None`，表示跟随全局播放模式）。
    pub fn default_play_mode(&self) -> Option<&'static str> {
        self.extra
            .get(PLAYLIST_DEFAULT_PLAY_MODE_KEY)
            .and_then(Value::as_str)
            .and_then(|raw| normalize_playlist_default_play_mode(raw).ok().flatten())
    }

    /// 设置或清除歌单级可选默认播放模式：
    /// - 合法模式写入 `extra["defaultPlayMode"]`（`"sequence"` 归一化为 `"list_loop"`）；
    /// - `None`、`Some("")` 或 `Some("follow_global")` 从 `extra` 移除该键以保持 v1 JSON 干净；
    /// - 非法模式字符串返回 `CoreError::InvalidArgument` 且不改动 `extra`。
    pub fn set_default_play_mode(&mut self, mode: Option<&str>) -> Result<(), CoreError> {
        let normalized = match mode {
            None => None,
            Some(raw) => normalize_playlist_default_play_mode(raw)?,
        };
        match normalized {
            Some(canonical) => {
                self.extra.insert(
                    PLAYLIST_DEFAULT_PLAY_MODE_KEY.to_string(),
                    Value::String(canonical.to_string()),
                );
            }
            None => {
                self.extra.remove(PLAYLIST_DEFAULT_PLAY_MODE_KEY);
            }
        }
        Ok(())
    }
}

/// 歌单更新补丁（支持重命名、替换有序曲目列表、单条增删与可选 `defaultPlayMode`）。
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PlaylistPatch {
    /// 新歌单名（去空白后非空才生效）。
    pub name: Option<String>,
    /// 整体替换有序曲目 id 列表（过滤空串并去重，先于 `add_track_id` / `remove_track_id` 应用）。
    pub track_ids: Option<Vec<String>>,
    /// 追加单条曲目 id（若已存在则不重复追加）。
    pub add_track_id: Option<String>,
    /// 移除单条曲目 id。
    pub remove_track_id: Option<String>,
    /// 歌单级默认播放模式更新：`None` 保持不变；`Some(None)` 清除（恢复跟随全局）；
    /// `Some(Some(raw))` 校验并设置（`""` / `"follow_global"` 同样清除）。
    pub default_play_mode: Option<Option<String>>,
}

/// `library.json` v1 文档。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct LibraryDocument {
    /// 文档版本号，固定为 `1`。
    pub version: u32,
    /// 曲目列表。
    pub tracks: Vec<Track>,
    /// 歌单列表。
    pub playlists: Vec<Playlist>,
    /// 设置。
    pub settings: Settings,
    /// 顶层未知扩展字段，原样保留。
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

impl Default for LibraryDocument {
    fn default() -> Self {
        Self {
            version: 1,
            tracks: Vec::new(),
            playlists: Vec::new(),
            settings: Settings::default(),
            extra: BTreeMap::new(),
        }
    }
}

/// 曲目导入项（可由 `serde_json::Value` 宽松反序列化）。
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct TrackImportItem {
    /// 来源，缺省为 `bilibili`。
    pub source: String,
    /// B 站 BV 号。
    pub bvid: String,
    /// B 站 cid。
    pub cid: i64,
    /// 分 P 序号，缺省为 1。
    pub page: i64,
    /// 标题，缺省为 `Untitled`。
    pub title: String,
    /// 歌手，缺省为 `Unknown`。
    pub artist: String,
    /// 专辑名。
    pub album: String,
    /// 封面地址。
    pub cover: String,
    /// 时长（秒）。
    pub duration: i64,
    /// 来源链接。
    #[serde(rename = "sourceUrl")]
    pub source_url: String,
    /// 可选显式合集标识（预留跨 BV 合集 / 本地有声书目录，写入 `Track.extra["collectionId"]`）。
    #[serde(rename = "collectionId", skip_serializing_if = "Option::is_none")]
    pub collection_id: Option<String>,
    /// 可选显式合集标题（写入 `Track.extra["collectionTitle"]`）。
    #[serde(rename = "collectionTitle", skip_serializing_if = "Option::is_none")]
    pub collection_title: Option<String>,
}

impl Default for TrackImportItem {
    fn default() -> Self {
        Self {
            source: "bilibili".to_string(),
            bvid: String::new(),
            cid: 0,
            page: 1,
            title: "Untitled".to_string(),
            artist: "Unknown".to_string(),
            album: String::new(),
            cover: String::new(),
            duration: 0,
            source_url: String::new(),
            collection_id: None,
            collection_title: None,
        }
    }
}

impl<'de> Deserialize<'de> for TrackImportItem {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        let value = Value::deserialize(deserializer)?;
        let object = value
            .as_object()
            .ok_or_else(|| de::Error::custom("曲目导入项必须是 JSON 对象"))?;
        let string_field = |key: &str, fallback: &str| -> String {
            object
                .get(key)
                .and_then(Value::as_str)
                .unwrap_or(fallback)
                .to_string()
        };
        let optional_non_empty_string = |key: &str| -> Option<String> {
            object
                .get(key)
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string)
        };
        let int_field = |key: &str, fallback: i64| -> Result<i64, D::Error> {
            match object.get(key) {
                None => Ok(fallback),
                Some(value) if value.is_null() => Ok(fallback),
                Some(value) => json_value_to_i64(key, value).map_err(de::Error::custom),
            }
        };
        Ok(Self {
            source: string_field("source", "bilibili"),
            bvid: string_field("bvid", ""),
            cid: int_field("cid", 0)?,
            page: int_field("page", 1)?,
            title: string_field("title", "Untitled"),
            artist: string_field("artist", "Unknown"),
            album: string_field("album", ""),
            cover: string_field("cover", ""),
            duration: int_field("duration", 0)?,
            source_url: string_field("sourceUrl", ""),
            collection_id: optional_non_empty_string("collectionId"),
            collection_title: optional_non_empty_string("collectionTitle"),
        })
    }
}

impl TrackImportItem {
    /// 从 JSON 值解析导入项。
    pub fn from_value(value: &Value) -> Result<Self, CoreError> {
        serde_json::from_value(value.clone())
            .map_err(|err| CoreError::parse(format!("曲目导入项解析失败：{err}")))
    }
}

impl From<&Track> for TrackImportItem {
    fn from(track: &Track) -> Self {
        let collection_id = track
            .extra
            .get("collectionId")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let collection_title = track
            .extra
            .get("collectionTitle")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        Self {
            source: track.source.clone(),
            bvid: track.bvid.clone(),
            cid: track.cid,
            page: track.page,
            title: track.title.clone(),
            artist: track.artist.clone(),
            album: track.album.clone(),
            cover: track.cover.clone(),
            duration: track.duration,
            source_url: track.source_url.clone(),
            collection_id,
            collection_title,
        }
    }
}

impl From<Track> for TrackImportItem {
    fn from(track: Track) -> Self {
        Self::from(&track)
    }
}

/// 曲目导入结果：新增或复用的曲目与本次新建的歌单。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ImportResult {
    /// 新增或复用的曲目列表（与请求项一一对应）。
    pub added: Vec<Track>,
    /// 当 `newPlaylistName` 非空时创建的歌单。
    pub playlist: Option<Playlist>,
}

/// 设置更新结果：最新设置与缓存统计。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SettingsPatchResult {
    /// 更新后的完整设置。
    pub settings: Settings,
    /// 更新后的缓存统计。
    pub cache: CacheStats,
}

/// 拆章结果：新建歌单、章节曲目与数量（响应可由服务层补齐缓存状态字段）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ChapterSplitResult {
    /// 创建的章节曲目数量。
    pub count: usize,
    /// 新建的章节歌单。
    pub playlist: Playlist,
    /// 新建的章节曲目（按章节顺序）。
    pub tracks: Vec<Track>,
}

/// 脱敏曲库备份导入模式（`BW-019`）。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum LibraryImportMode {
    /// 覆盖替换当前曲库（保留本机登录画像与 UID，清理孤儿本地音频与移除曲目缓存）。
    Replace,
    /// 增量合并至当前曲库（曲目去重、歌单按 ID 合并曲目列表，不删除现有曲目）。
    Merge,
}

impl LibraryImportMode {
    /// 从字符串解析导入模式（默认接受 `"replace"` / `"merge"`）。
    pub fn parse(raw: &str) -> Result<Self, CoreError> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "" | "replace" => Ok(Self::Replace),
            "merge" => Ok(Self::Merge),
            other => Err(CoreError::InvalidArgument(format!(
                "不支持的备份导入模式：{other}（仅支持 replace 或 merge）"
            ))),
        }
    }
}

/// 脱敏曲库备份导入报告（`BW-019`）。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SanitizedImportReport {
    /// 执行的导入模式。
    pub mode: String,
    /// 导入后生效的曲目数（覆盖模式为总导入曲目数，合并模式为本次新增曲目数）。
    pub imported_tracks: usize,
    /// 因缺失本地音频文件或越界而被过滤的失效 `source == "local"` 曲目数。
    pub skipped_dead_local_tracks: usize,
    /// 导入/合并的歌单数。
    pub imported_playlists: usize,
    /// 检测到不再被任何曲目引用的受管本地音频孤儿文件路径列表。
    pub orphan_local_files: Vec<String>,
    /// 已安全清理的孤儿本地音频文件数量。
    pub cleaned_orphan_local_files: usize,
}

/// 补丁数据来源抽象：支持 JSON 值或字符串键映射及其引用。
pub trait PatchSource {
    /// 将补丁展开为键值对列表。
    fn to_patch_entries(&self) -> Result<Vec<(String, Value)>, CoreError>;
}

impl PatchSource for Value {
    fn to_patch_entries(&self) -> Result<Vec<(String, Value)>, CoreError> {
        let object = self
            .as_object()
            .ok_or_else(|| CoreError::InvalidArgument("补丁必须是 JSON 对象".to_string()))?;
        Ok(object
            .iter()
            .map(|(key, value)| (key.clone(), value.clone()))
            .collect())
    }
}

impl PatchSource for Map<String, Value> {
    fn to_patch_entries(&self) -> Result<Vec<(String, Value)>, CoreError> {
        Ok(self
            .iter()
            .map(|(key, value)| (key.clone(), value.clone()))
            .collect())
    }
}

impl PatchSource for BTreeMap<String, Value> {
    fn to_patch_entries(&self) -> Result<Vec<(String, Value)>, CoreError> {
        Ok(self
            .iter()
            .map(|(key, value)| (key.clone(), value.clone()))
            .collect())
    }
}

impl PatchSource for HashMap<String, Value> {
    fn to_patch_entries(&self) -> Result<Vec<(String, Value)>, CoreError> {
        Ok(self
            .iter()
            .map(|(key, value)| (key.clone(), value.clone()))
            .collect())
    }
}

impl<T: PatchSource + ?Sized> PatchSource for &T {
    fn to_patch_entries(&self) -> Result<Vec<(String, Value)>, CoreError> {
        (*self).to_patch_entries()
    }
}

/// 曲库持久化与领域操作入口。
///
/// 本结构不内置互斥锁；写操作以 `&mut self` 串行化，调用方在多线程服务场景下
/// 应使用 `Mutex`/`RwLock` 包裹实例，避免并发保存互相覆盖。
pub struct LibraryStore {
    library_file: PathBuf,
    document: LibraryDocument,
    dirty: AtomicBool,
    degraded_from_corrupt: AtomicBool,
    corrupt_backup_path: Option<PathBuf>,
    strip_plaintext_credentials_on_save: AtomicBool,
}

impl fmt::Debug for LibraryStore {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("LibraryStore")
            .field("library_file", &self.library_file)
            .field("document", &self.document)
            .field("dirty", &self.is_dirty())
            .field("degraded_from_corrupt", &self.is_degraded_from_corrupt())
            .field("corrupt_backup_path", &self.corrupt_backup_path)
            .finish()
    }
}

impl Clone for LibraryStore {
    fn clone(&self) -> Self {
        Self {
            library_file: self.library_file.clone(),
            document: self.document.clone(),
            dirty: AtomicBool::new(self.is_dirty()),
            degraded_from_corrupt: AtomicBool::new(self.is_degraded_from_corrupt()),
            corrupt_backup_path: self.corrupt_backup_path.clone(),
            strip_plaintext_credentials_on_save: AtomicBool::new(
                self.strip_plaintext_credentials_on_save
                    .load(Ordering::Acquire),
            ),
        }
    }
}

/// 带瞬态 I/O 重试的文件读取（3×50ms，避免杀毒/备份短暂锁文件误判损坏，`CD-05`）。
fn read_library_bytes_with_retry(path: &Path) -> io::Result<Vec<u8>> {
    const MAX_RETRIES: usize = 3;
    for attempt in 0..=MAX_RETRIES {
        match fs::read(path) {
            Ok(bytes) => return Ok(bytes),
            Err(err) if err.kind() == io::ErrorKind::NotFound => return Err(err),
            Err(err) => {
                if attempt < MAX_RETRIES {
                    std::thread::sleep(std::time::Duration::from_millis(50));
                    continue;
                }
                return Err(err);
            }
        }
    }
    unreachable!("loop always returns")
}

impl LibraryStore {
    /// 加载 `library.json`；文件不存在时创建默认文档并原子落盘。
    ///
    /// - 瞬态非 `NotFound` I/O 错误重试 3×50ms；若持续不可读则直接返回错误阻断启动，不静默建空库（`CD-05`）；
    /// - 文件存在但 UTF-8/JSON 损坏时：
    ///   1. 将损坏原文件备份为同目录 `library.json.corrupt.<timestamp>`（不覆盖原文件）；
    ///   2. 标记 `degraded_from_corrupt = true` 且 `dirty = false`；
    ///   3. 锁定 `save()` / `save_if_dirty()` 拒绝静默覆写原文件，直至显式调用 [`LibraryStore::acknowledge_corrupt_reset`]。
    ///
    /// 需要严格报错时使用 [`LibraryStore::load_strict`]。
    pub fn load_or_init(library_file: PathBuf) -> Result<Self, CoreError> {
        match read_library_bytes_with_retry(&library_file) {
            Ok(bytes) => match String::from_utf8(bytes)
                .ok()
                .and_then(|text| parse_library_json(&text).ok())
            {
                Some(document) => Ok(Self {
                    library_file,
                    document,
                    dirty: AtomicBool::new(false),
                    degraded_from_corrupt: AtomicBool::new(false),
                    corrupt_backup_path: None,
                    strip_plaintext_credentials_on_save: AtomicBool::new(false),
                }),
                None => {
                    let backup = backup_corrupt_library_file(&library_file);
                    Ok(Self {
                        library_file,
                        document: LibraryDocument::default(),
                        dirty: AtomicBool::new(false),
                        degraded_from_corrupt: AtomicBool::new(true),
                        corrupt_backup_path: backup,
                        strip_plaintext_credentials_on_save: AtomicBool::new(false),
                    })
                }
            },
            Err(err) if err.kind() == io::ErrorKind::NotFound => {
                let document = LibraryDocument::default();
                write_document_atomic(&library_file, &document, false)?;
                Ok(Self {
                    library_file,
                    document,
                    dirty: AtomicBool::new(false),
                    degraded_from_corrupt: AtomicBool::new(false),
                    corrupt_backup_path: None,
                    strip_plaintext_credentials_on_save: AtomicBool::new(false),
                })
            }
            Err(err) => Err(CoreError::io(&library_file, err)),
        }
    }

    /// 严格加载：文件缺失时初始化默认文档，JSON 损坏或结构非法时返回错误。
    pub fn load_strict(library_file: PathBuf) -> Result<Self, CoreError> {
        match fs::read_to_string(&library_file) {
            Ok(text) => {
                let document = parse_library_json(&text)?;
                Ok(Self {
                    library_file,
                    document,
                    dirty: AtomicBool::new(false),
                    degraded_from_corrupt: AtomicBool::new(false),
                    corrupt_backup_path: None,
                    strip_plaintext_credentials_on_save: AtomicBool::new(false),
                })
            }
            Err(err) if err.kind() == io::ErrorKind::NotFound => {
                let document = LibraryDocument::default();
                write_document_atomic(&library_file, &document, false)?;
                Ok(Self {
                    library_file,
                    document,
                    dirty: AtomicBool::new(false),
                    degraded_from_corrupt: AtomicBool::new(false),
                    corrupt_backup_path: None,
                    strip_plaintext_credentials_on_save: AtomicBool::new(false),
                })
            }
            Err(err) => Err(CoreError::io(&library_file, err)),
        }
    }

    /// 以已有文档构造实例（不自动落盘），用于测试或迁移。
    pub fn new(library_file: PathBuf, document: LibraryDocument) -> Self {
        Self {
            library_file,
            document,
            dirty: AtomicBool::new(false),
            degraded_from_corrupt: AtomicBool::new(false),
            corrupt_backup_path: None,
            strip_plaintext_credentials_on_save: AtomicBool::new(false),
        }
    }

    /// 控制落盘序列化时是否强制剥离明文 `sessdata` / `biliJct`（配合外部 `CredentialStore` 使用，`CD-12`）。
    pub fn set_strip_plaintext_credentials(&self, strip: bool) {
        self.strip_plaintext_credentials_on_save
            .store(strip, Ordering::Release);
    }

    /// 曲库文件路径。
    pub fn library_file(&self) -> &Path {
        &self.library_file
    }

    /// 内存文档是否包含尚未落盘的写变更。
    pub fn is_dirty(&self) -> bool {
        self.dirty.load(Ordering::Acquire)
    }

    /// 显式将文档标记为脏态（供调用方在自定义修改后配合 `save_if_dirty` 使用）。
    pub fn mark_dirty(&self) {
        self.dirty.store(true, Ordering::Release);
    }

    /// 显式设置脏标记（用于写盘回滚恢复原始脏态）。
    pub fn set_dirty(&self, dirty: bool) {
        self.dirty.store(dirty, Ordering::Release);
    }

    /// 本实例是否因 `library.json` 损坏或读取失败而降级为空库启动。
    pub fn is_degraded_from_corrupt(&self) -> bool {
        self.degraded_from_corrupt.load(Ordering::Acquire)
    }

    /// 若加载时因损坏触发了自动备份，返回生成的 `library.json.corrupt.<timestamp>` 路径。
    pub fn corrupt_backup_path(&self) -> Option<&Path> {
        self.corrupt_backup_path.as_deref()
    }

    /// 当前文档引用。
    pub fn document(&self) -> &LibraryDocument {
        &self.document
    }

    /// 当前文档可变引用（自动置脏；修改后可调用 [`LibraryStore::save`] 或 [`LibraryStore::save_if_dirty`] 持久化）。
    pub fn document_mut(&mut self) -> &mut LibraryDocument {
        self.mark_dirty();
        &mut self.document
    }

    /// 收集当前曲库中所有曲目正在使用的音频缓存键（`id` 与非空 `cacheKey`）。
    ///
    /// 供删除曲目时传入 [`CacheManager::cleanup_track_files_with_refcheck`] 保护拆章共享缓存。
    pub fn active_cache_keys(&self) -> HashSet<String> {
        let mut keys = HashSet::with_capacity(self.document.tracks.len() * 2);
        for track in &self.document.tracks {
            if !track.id.is_empty() {
                keys.insert(track.id.clone());
            }
            if let Some(cache_key) = track.cache_key.as_deref() {
                if !cache_key.is_empty() {
                    keys.insert(cache_key.to_string());
                }
            }
        }
        keys
    }

    /// 曲目列表。
    pub fn tracks(&self) -> &[Track] {
        &self.document.tracks
    }

    /// 歌单列表。
    pub fn playlists(&self) -> &[Playlist] {
        &self.document.playlists
    }

    /// 完整设置（包含敏感字段，仅供内部使用）。
    pub fn settings(&self) -> &Settings {
        &self.document.settings
    }

    /// 对外展示的设置视图（已脱敏）。
    pub fn settings_view(&self) -> SettingsView {
        self.document.settings.view()
    }

    /// 按 id 查找曲目。
    pub fn get_track(&self, track_id: &str) -> Option<&Track> {
        self.document
            .tracks
            .iter()
            .find(|track| track.id == track_id)
    }

    /// 按 id 查找歌单。
    pub fn get_playlist(&self, playlist_id: &str) -> Option<&Playlist> {
        self.document
            .playlists
            .iter()
            .find(|playlist| playlist.id == playlist_id)
    }

    /// 生成带缓存状态的曲目展示结构（`caching` 固定为 `false`）。
    pub fn enrich_track(&self, track: &Track, cache: &CacheManager) -> EnrichedTrack {
        track.enrich(cache, false)
    }

    /// 生成带显式后台缓存标志的曲目展示结构。
    pub fn enrich_track_with_caching(
        &self,
        track: &Track,
        cache: &CacheManager,
        caching: bool,
    ) -> EnrichedTrack {
        track.enrich(cache, caching)
    }

    /// 为全部曲目生成展示列表。
    pub fn enriched_tracks(&self, cache: &CacheManager) -> Vec<EnrichedTrack> {
        self.document
            .tracks
            .iter()
            .map(|track| track.enrich(cache, false))
            .collect()
    }

    /// 置脏并原子保存当前文档到 `library.json`（同目录唯一临时文件加原子替换，不残留 `.tmp`）。
    ///
    /// 若实例处于损坏降级只读保护态（`is_degraded_from_corrupt() == true`），拒绝静默覆写原文件，
    /// 须先由用户显式调用 [`LibraryStore::acknowledge_corrupt_reset`] 解锁（`CD-05` / `DEC-4`）。
    pub fn save(&self) -> Result<(), CoreError> {
        if self.is_degraded_from_corrupt() {
            return Err(CoreError::InvalidArgument(
                CORRUPT_LIBRARY_READONLY_MSG.to_string(),
            ));
        }
        self.dirty.store(true, Ordering::Release);
        let strip = self
            .strip_plaintext_credentials_on_save
            .load(Ordering::Acquire);
        write_document_atomic(&self.library_file, &self.document, strip)?;
        self.dirty.store(false, Ordering::Release);
        Ok(())
    }

    /// 统一事务写辅助（`BW-003`）：
    /// 1. 损坏降级只读保护态下立即提前拒绝，绝不改动内存；
    /// 2. 变更前保存 `document` 与 `dirty` 快照；
    /// 3. 若变更闭包或 `save()` 落盘失败，严格回滚内存文档与脏标记，保障内存/磁盘一致。
    pub fn mutate_and_save<T, F>(&mut self, mutate: F) -> Result<T, CoreError>
    where
        F: FnOnce(&mut LibraryDocument) -> Result<T, CoreError>,
    {
        if self.is_degraded_from_corrupt() {
            return Err(CoreError::InvalidArgument(
                CORRUPT_LIBRARY_READONLY_MSG.to_string(),
            ));
        }
        let prev_doc = self.document.clone();
        let was_dirty = self.is_dirty();
        let outcome = match mutate(&mut self.document) {
            Ok(value) => value,
            Err(err) => {
                self.document = prev_doc;
                self.set_dirty(was_dirty);
                return Err(err);
            }
        };
        if let Err(err) = self.save() {
            self.document = prev_doc;
            self.set_dirty(was_dirty);
            return Err(err);
        }
        Ok(outcome)
    }

    /// 用户显式确认放弃损坏的原 `library.json`（保留 `.corrupt.*` 备份），解锁写入并原子落盘当前文档（`CD-05`）。
    pub fn acknowledge_corrupt_reset(&self) -> Result<(), CoreError> {
        let strip = self
            .strip_plaintext_credentials_on_save
            .load(Ordering::Acquire);
        write_document_atomic(&self.library_file, &self.document, strip)?;
        self.degraded_from_corrupt.store(false, Ordering::Release);
        self.dirty.store(false, Ordering::Release);
        Ok(())
    }

    /// 仅当内存文档存在未落盘写变更（`is_dirty() == true`）且未处于损坏只读保护态时才原子落盘。
    ///
    /// 返回 `Ok(true)` 表示执行了落盘，`Ok(false)` 表示未脏或处于损坏保护态而跳过写盘。
    pub fn save_if_dirty(&self) -> Result<bool, CoreError> {
        if !self.is_dirty() || self.is_degraded_from_corrupt() {
            return Ok(false);
        }
        self.save()?;
        Ok(true)
    }

    /// 导入曲目。
    ///
    /// - 空列表返回 `InvalidArgument`；
    /// - `new_playlist_name` 去空白后非空时新建 `pl_<10 hex>` 歌单并以其为准；
    /// - 指定既有 `playlist_id` 但不存在时返回 `NotFound`（`BW-054`）；
    /// - 非章节拆分的同 `(bvid, cid)`（或 `cid == 0` 时同 `(bvid, page)`）B 站曲目复用已有曲目（`BW-054`）；
    /// - 新曲目插入 `tracks` 头部，并追加到指定歌单（不重复追加）；落盘失败时完整回滚（`BW-003`）。
    pub fn import_tracks(
        &mut self,
        items: &[TrackImportItem],
        playlist_id: Option<&str>,
        new_playlist_name: Option<&str>,
    ) -> Result<ImportResult, CoreError> {
        self.import_tracks_with_local_paths(items, playlist_id, new_playlist_name, &[])
    }

    /// 单事务导入曲目并同步写入可选受管 `local_path`（消除 FFI 二次原子写盘，`BW-023`）。
    pub fn import_tracks_with_local_paths(
        &mut self,
        items: &[TrackImportItem],
        playlist_id: Option<&str>,
        new_playlist_name: Option<&str>,
        local_paths: &[Option<String>],
    ) -> Result<ImportResult, CoreError> {
        if items.is_empty() {
            return Err(CoreError::InvalidArgument("没有可导入的曲目".to_string()));
        }

        let trimmed_new_name = new_playlist_name.map(str::trim).unwrap_or("");
        let requested_playlist_id = playlist_id.map(str::trim).filter(|s| !s.is_empty());

        self.mutate_and_save(|doc| {
            let now = now_unix_seconds();
            let mut effective_playlist_id: Option<String> = None;
            let mut created_playlist_id: Option<String> = None;

            if !trimmed_new_name.is_empty() {
                let playlist = Playlist {
                    id: generate_prefixed_id("pl_"),
                    name: trimmed_new_name.to_string(),
                    track_ids: Vec::new(),
                    created_at: now,
                    extra: BTreeMap::new(),
                };
                effective_playlist_id = Some(playlist.id.clone());
                created_playlist_id = Some(playlist.id.clone());
                doc.playlists.push(playlist);
            } else if let Some(pid) = requested_playlist_id {
                if !doc.playlists.iter().any(|pl| pl.id == pid) {
                    return Err(CoreError::not_found("目标歌单不存在"));
                }
                effective_playlist_id = Some(pid.to_string());
            }

            let mut added: Vec<Track> = Vec::with_capacity(items.len());
            let mut new_tracks: Vec<Track> = Vec::new();
            for (idx, raw) in items.iter().enumerate() {
                let raw_local_path = local_paths.get(idx).and_then(|p| p.clone());
                let is_bili_dedup = raw.source == "bilibili" && !raw.bvid.is_empty();
                let matches_track = |track: &Track| -> bool {
                    if !is_bili_dedup || track.is_chapter == Some(true) || track.bvid != raw.bvid {
                        return false;
                    }
                    if raw.cid != 0 {
                        track.cid == raw.cid
                    } else {
                        track.page == raw.page
                    }
                };

                let existing_doc_index = if is_bili_dedup {
                    doc.tracks.iter().position(matches_track)
                } else {
                    None
                };
                let existing = if let Some(index) = existing_doc_index {
                    Some(doc.tracks[index].clone())
                } else if is_bili_dedup {
                    new_tracks.iter().find(|track| matches_track(track)).cloned()
                } else {
                    None
                };

                let mut track = if let Some(found) = existing {
                    found
                } else {
                    let mut extra = BTreeMap::new();
                    if let Some(cid) = raw
                        .collection_id
                        .as_deref()
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                    {
                        extra.insert("collectionId".to_string(), Value::String(cid.to_string()));
                    }
                    if let Some(ctitle) = raw
                        .collection_title
                        .as_deref()
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                    {
                        extra.insert(
                            "collectionTitle".to_string(),
                            Value::String(ctitle.to_string()),
                        );
                    }
                    let track = Track {
                        id: generate_prefixed_id("tr_"),
                        source: raw.source.clone(),
                        bvid: raw.bvid.clone(),
                        cid: raw.cid,
                        page: raw.page,
                        title: raw.title.clone(),
                        artist: raw.artist.clone(),
                        album: raw.album.clone(),
                        cover: raw.cover.clone(),
                        duration: raw.duration,
                        source_url: raw.source_url.clone(),
                        favorite: false,
                        trim_start: 0.0,
                        trim_end: 0.0,
                        play_count: 0,
                        added_at: now,
                        local_path: raw_local_path.clone(),
                        cache_key: None,
                        is_chapter: None,
                        lyric_offset: None,
                        quality: None,
                        extra,
                    };
                    new_tracks.push(track.clone());
                    track
                };

                // D-05 方案 A：已入库的普通单曲再被「导入整套合集」命中时，就地补挂合集归组元数据并更新集序 page（BW-021）；
                // 严禁覆盖播放次数、收藏状态与裁剪等用户数据。
                if let Some(index) = existing_doc_index {
                    let existing_collection_id = track
                        .extra
                        .get("collectionId")
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .filter(|value| !value.is_empty());
                    let incoming_collection_id = raw
                        .collection_id
                        .as_deref()
                        .map(str::trim)
                        .filter(|value| !value.is_empty());
                    let mut modified_existing = false;
                    if track.is_chapter != Some(true) && existing_collection_id.is_none() {
                        if let Some(collection_id) = incoming_collection_id {
                            track.extra.insert(
                                "collectionId".to_string(),
                                Value::String(collection_id.to_string()),
                            );
                            if let Some(collection_title) = raw
                                .collection_title
                                .as_deref()
                                .map(str::trim)
                                .filter(|value| !value.is_empty())
                            {
                                track.extra.insert(
                                    "collectionTitle".to_string(),
                                    Value::String(collection_title.to_string()),
                                );
                            }
                            if track.album.trim().is_empty() && !raw.album.trim().is_empty() {
                                track.album = raw.album.clone();
                            }
                            if raw.page > 0 {
                                track.page = raw.page;
                            }
                            modified_existing = true;
                        }
                    }
                    if let Some(path) = raw_local_path {
                        track.local_path = Some(path);
                        modified_existing = true;
                    }
                    if modified_existing {
                        doc.tracks[index] = track.clone();
                    }
                }

                added.push(track.clone());

                if let Some(playlist_id) = effective_playlist_id.as_deref() {
                    if let Some(playlist) = doc
                        .playlists
                        .iter_mut()
                        .find(|playlist| playlist.id == playlist_id)
                    {
                        if !playlist.track_ids.iter().any(|id| id == &track.id) {
                            playlist.track_ids.push(track.id.clone());
                        }
                    }
                }
            }

            // 批量新建曲目按原顺序整体插入头部（避免多 P 导入 P1..Pn 被倒置为 Pn..P1）。
            if !new_tracks.is_empty() {
                doc.tracks.splice(0..0, new_tracks);
            }

            let created_playlist = created_playlist_id.and_then(|playlist_id| {
                doc.playlists
                    .iter()
                    .find(|playlist| playlist.id == playlist_id)
                    .cloned()
            });

            Ok(ImportResult {
                added,
                playlist: created_playlist,
            })
        })
    }

    /// 按白名单更新曲目字段并落盘（含数值范围校验 `BW-054` 与落盘失败回滚 `BW-003`）。
    ///
    /// 仅接受 `title`、`artist`、`album`、`favorite`、`trimStart`、`trimEnd`、`duration`、
    /// `playCount`、`lyricOffset` 与可选合集扩展字段 `collectionId`、`collectionTitle`；
    /// 其他字段（如 `cover`）被忽略。
    pub fn patch_track<P: PatchSource>(
        &mut self,
        track_id: &str,
        patch: P,
    ) -> Result<Track, CoreError> {
        let entries = patch.to_patch_entries()?;
        self.mutate_and_save(|doc| {
            let index = doc
                .tracks
                .iter()
                .position(|track| track.id == track_id)
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let mut updated = doc.tracks[index].clone();
            let mut touched_trim = false;

            for (key, value) in &entries {
                match key.as_str() {
                    "title" => updated.title = json_value_to_string(key, value)?,
                    "artist" => updated.artist = json_value_to_string(key, value)?,
                    "album" => updated.album = json_value_to_string(key, value)?,
                    "favorite" => updated.favorite = json_value_to_bool(key, value)?,
                    "trimStart" => {
                        let v = json_value_to_finite_f64(key, value)?;
                        if v < 0.0 {
                            return Err(CoreError::InvalidArgument(
                                "字段 `trimStart` 不能为负数".to_string(),
                            ));
                        }
                        updated.trim_start = v;
                        touched_trim = true;
                    }
                    "trimEnd" => {
                        let v = json_value_to_finite_f64(key, value)?;
                        if v < 0.0 {
                            return Err(CoreError::InvalidArgument(
                                "字段 `trimEnd` 不能为负数".to_string(),
                            ));
                        }
                        updated.trim_end = v;
                        touched_trim = true;
                    }
                    "duration" => {
                        let v = json_value_to_i64(key, value)?;
                        if v < 0 {
                            return Err(CoreError::InvalidArgument(
                                "字段 `duration` 不能为负数".to_string(),
                            ));
                        }
                        updated.duration = v;
                    }
                    "playCount" => {
                        let v = json_value_to_i64(key, value)?;
                        if v < 0 {
                            return Err(CoreError::InvalidArgument(
                                "字段 `playCount` 不能为负数".to_string(),
                            ));
                        }
                        updated.play_count = v;
                    }
                    "lyricOffset" => {
                        updated.lyric_offset = Some(json_value_to_finite_f64(key, value)?);
                    }
                    "collectionId" | "collectionTitle" => {
                        if value.is_null() {
                            updated.extra.remove(key);
                        } else {
                            let s = json_value_to_string(key, value)?;
                            let trimmed = s.trim();
                            if trimmed.is_empty() {
                                updated.extra.remove(key);
                            } else {
                                updated
                                    .extra
                                    .insert(key.clone(), Value::String(trimmed.to_string()));
                            }
                        }
                    }
                    _ => {}
                }
            }

            if touched_trim
                && updated.trim_end != 0.0
                && updated.trim_end <= updated.trim_start + 0.5
            {
                return Err(CoreError::InvalidArgument(
                    "字段 `trimEnd` 必须为 0 或大于 `trimStart + 0.5` 秒".to_string(),
                ));
            }

            doc.tracks[index] = updated.clone();
            Ok(updated)
        })
    }

    /// 删除曲目、从所有歌单移除引用、落盘（失败回滚）并清理对应缓存与本地音频文件。
    pub fn delete_track(
        &mut self,
        track_id: &str,
        cache: &CacheManager,
    ) -> Result<CacheStats, CoreError> {
        let track = self.mutate_and_save(|doc| {
            let index = doc
                .tracks
                .iter()
                .position(|track| track.id == track_id)
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let removed = doc.tracks.remove(index);
            for playlist in &mut doc.playlists {
                playlist.track_ids.retain(|id| id != track_id);
            }
            Ok(removed)
        })?;

        // 仅在落盘成功后才清理磁盘文件：仅本地来源曲目删除 local_path，并按剩余引用保护共享 cacheKey。
        let local_path = if track.source == "local" {
            track.local_path.as_deref()
        } else {
            None
        };
        let active_cache_keys = self.active_cache_keys();
        cache.cleanup_track_files_with_refcheck(
            &track.id,
            track.cache_key.as_deref(),
            local_path,
            &active_cache_keys,
        );
        Ok(cache.compute_cache_stats())
    }

    /// 将合集视频曲目按章节时间轴拆分为多个带裁剪点的章节曲目（`BW-003` / `BW-021`）。
    ///
    /// - 原曲目保留并共享 `cacheKey`（缺省取原曲目 id）；
    /// - 对已存在的同 `cacheKey` + 相近起止裁剪点章节自动去重复用，避免重复拆分堆积重复曲目；
    /// - 末章 `end <= start` 时按 `(total_duration - start_s).max(1)` 计算精确时长；
    /// - 新建 `pl_<10 hex>` 歌单，名称取原标题（缺失时取 bvid）前 28 个字符；
    /// - 章节曲目插入 `tracks` 头部并保持章节顺序，落盘失败完整回滚。
    pub fn split_track_into_chapters(
        &mut self,
        track_id: &str,
        timeline: &ChapterTimeline,
    ) -> Result<ChapterSplitResult, CoreError> {
        if timeline.chapters.len() < 2 {
            return Err(CoreError::InvalidArgument(
                "该视频没有官方章节或简介时间戳，无法自动拆分".to_string(),
            ));
        }
        self.mutate_and_save(|doc| {
            let index = doc
                .tracks
                .iter()
                .position(|track| track.id == track_id)
                .ok_or_else(|| CoreError::not_found("曲目不存在"))?;
            let original = doc.tracks[index].clone();
            if original.source != "bilibili" || original.bvid.is_empty() {
                return Err(CoreError::InvalidArgument(
                    "仅支持 B 站视频拆分".to_string(),
                ));
            }
            let bvid = original.bvid.clone();
            let shared_cache_key = original
                .cache_key
                .as_deref()
                .filter(|key| !key.is_empty())
                .map(str::to_string)
                .unwrap_or_else(|| original.id.clone());
            let mut updated_original = original.clone();
            updated_original.cache_key = Some(shared_cache_key.clone());
            doc.tracks[index] = updated_original;

            let now = now_unix_seconds();
            let name_source = if original.title.is_empty() {
                bvid.clone()
            } else {
                original.title.clone()
            };
            let mut playlist = Playlist {
                id: generate_prefixed_id("pl_"),
                name: name_source.chars().take(28).collect(),
                track_ids: Vec::new(),
                created_at: now,
                extra: BTreeMap::new(),
            };
            let mut result_tracks: Vec<Track> = Vec::with_capacity(timeline.chapters.len());
            let mut newly_created: Vec<Track> = Vec::new();
            for chapter in &timeline.chapters {
                let start_s = chapter.start.max(0.0);
                let end_s = chapter.end.max(0.0);
                let rounded_start = python_round_to(start_s, 1);
                let rounded_end = if end_s > start_s + 2.0 {
                    python_round_to(end_s, 1)
                } else {
                    0.0
                };
                // BW-021: 重复拆分去重——复用同 shared_cache_key 下起止点一致的已有章节曲目。
                let existing_chapter = doc.tracks.iter().find(|t| {
                    t.is_chapter == Some(true)
                        && t.effective_cache_key() == shared_cache_key
                        && (t.trim_start - rounded_start).abs() < 0.5
                        && (t.trim_end - rounded_end).abs() < 0.5
                });
                if let Some(existing) = existing_chapter.cloned() {
                    if !playlist.track_ids.iter().any(|id| id == &existing.id) {
                        playlist.track_ids.push(existing.id.clone());
                    }
                    result_tracks.push(existing);
                    continue;
                }

                // BW-021: 末章时长改为 (total_duration - start_s).max(1)，而非整视频总时长。
                let segment_duration = if end_s > start_s {
                    (end_s - start_s) as i64
                } else {
                    (timeline.total_duration - start_s as i64).max(1)
                };
                let track = Track {
                    id: generate_prefixed_id("tr_"),
                    source: "bilibili".to_string(),
                    bvid: bvid.clone(),
                    cid: timeline.cid,
                    page: original.page,
                    title: chapter.title.clone(),
                    artist: original.artist.clone(),
                    album: original.title.clone(),
                    cover: original.cover.clone(),
                    duration: segment_duration.max(1),
                    source_url: format!(
                        "https://www.bilibili.com/video/{bvid}?t={}",
                        start_s as i64
                    ),
                    favorite: false,
                    trim_start: rounded_start,
                    trim_end: rounded_end,
                    play_count: 0,
                    added_at: now,
                    local_path: None,
                    cache_key: Some(shared_cache_key.clone()),
                    is_chapter: Some(true),
                    lyric_offset: None,
                    quality: None,
                    extra: BTreeMap::new(),
                };
                playlist.track_ids.push(track.id.clone());
                newly_created.push(track.clone());
                result_tracks.push(track);
            }
            if !newly_created.is_empty() {
                doc.tracks.splice(0..0, newly_created);
            }
            doc.playlists.push(playlist.clone());
            Ok(ChapterSplitResult {
                count: result_tracks.len(),
                playlist,
                tracks: result_tracks,
            })
        })
    }

    /// 新建歌单；名称去空白后为空时返回 `InvalidArgument`，落盘失败完整回滚。
    pub fn create_playlist(&mut self, name: &str) -> Result<Playlist, CoreError> {
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return Err(CoreError::InvalidArgument("歌单名不能为空".to_string()));
        }
        let name_owned = trimmed.to_string();
        self.mutate_and_save(|doc| {
            let playlist = Playlist {
                id: generate_prefixed_id("pl_"),
                name: name_owned,
                track_ids: Vec::new(),
                created_at: now_unix_seconds(),
                extra: BTreeMap::new(),
            };
            doc.playlists.push(playlist.clone());
            Ok(playlist)
        })
    }

    /// 以类型化补丁原子更新歌单（名称、有序曲目列表、单条增删与可选 `defaultPlayMode`）并落盘。
    ///
    /// 若校验或落盘失败，不会改动内存文档或脏标记。
    pub fn update_playlist(
        &mut self,
        playlist_id: &str,
        patch: &PlaylistPatch,
    ) -> Result<Playlist, CoreError> {
        self.mutate_and_save(|doc| {
            let index = doc
                .playlists
                .iter()
                .position(|playlist| playlist.id == playlist_id)
                .ok_or_else(|| CoreError::not_found("歌单不存在"))?;

            let mut playlist = doc.playlists[index].clone();
            // 固定按 name → trackIds → addTrackId → removeTrackId → defaultPlayMode 顺序应用。
            if let Some(raw_name) = &patch.name {
                let trimmed = raw_name.trim();
                if !trimmed.is_empty() {
                    playlist.name = trimmed.to_string();
                }
            }
            if let Some(new_ids) = &patch.track_ids {
                let mut deduped = Vec::with_capacity(new_ids.len());
                for id in new_ids {
                    if !id.is_empty() && !deduped.contains(id) {
                        deduped.push(id.clone());
                    }
                }
                playlist.track_ids = deduped;
            }
            if let Some(track_id) = &patch.add_track_id {
                let trimmed = track_id.trim();
                if trimmed.is_empty() {
                    return Err(CoreError::InvalidArgument("曲目 ID 不能为空".to_string()));
                }
                if !playlist.track_ids.iter().any(|id| id == trimmed) {
                    playlist.track_ids.push(trimmed.to_string());
                }
            }
            if let Some(track_id) = &patch.remove_track_id {
                playlist.track_ids.retain(|id| id != track_id);
            }
            if let Some(mode_update) = &patch.default_play_mode {
                playlist.set_default_play_mode(mode_update.as_deref())?;
            }

            doc.playlists[index] = playlist.clone();
            Ok(playlist)
        })
    }

    /// 更新歌单：支持重命名、替换 `trackIds`、去重追加 `addTrackId`、移除 `removeTrackId`
    /// 以及可选歌单级 `defaultPlayMode`（传入 `""`、`"follow_global"` 或 `null` 时清除）。
    pub fn patch_playlist<P: PatchSource>(
        &mut self,
        playlist_id: &str,
        patch: P,
    ) -> Result<Playlist, CoreError> {
        // 先校验歌单是否存在，保持缺失歌单固定返回 NotFound 的既有语义。
        if self.get_playlist(playlist_id).is_none() {
            return Err(CoreError::not_found("歌单不存在"));
        }
        let entries = patch.to_patch_entries()?;

        let mut typed = PlaylistPatch::default();
        for (key, value) in entries {
            match key.as_str() {
                "name" => {
                    if !value.is_null() {
                        typed.name = Some(json_value_to_string(&key, &value)?);
                    }
                }
                "trackIds" => {
                    if !value.is_null() {
                        let arr = value.as_array().ok_or_else(|| {
                            CoreError::InvalidArgument("字段 `trackIds` 必须是字符串数组".to_string())
                        })?;
                        let mut ids = Vec::with_capacity(arr.len());
                        for item in arr {
                            ids.push(json_value_to_string("trackIds[]", item)?);
                        }
                        typed.track_ids = Some(ids);
                    }
                }
                "addTrackId" => {
                    if !value.is_null() {
                        typed.add_track_id = Some(json_value_to_string(&key, &value)?);
                    }
                }
                "removeTrackId" => {
                    if !value.is_null() {
                        typed.remove_track_id = Some(json_value_to_string(&key, &value)?);
                    }
                }
                "defaultPlayMode" => {
                    let normalized = parse_playlist_default_play_mode_value(&value)?;
                    typed.default_play_mode = Some(normalized.map(str::to_string));
                }
                _ => {}
            }
        }

        self.update_playlist(playlist_id, &typed)
    }

    /// 幂等删除歌单（不存在也视为成功），落盘失败完整回滚。
    pub fn delete_playlist(&mut self, playlist_id: &str) -> Result<(), CoreError> {
        let target_id = playlist_id.to_string();
        self.mutate_and_save(|doc| {
            doc.playlists.retain(|playlist| playlist.id != target_id);
            Ok(())
        })
    }

    /// 仅更新并持久化设置文档，返回是否变更了 `maxCacheMB`（供异步服务在释放锁后执行磁盘淘汰，`CD-10`）。
    pub fn patch_settings_document<P: PatchSource>(
        &mut self,
        patch_map: P,
    ) -> Result<(Settings, Option<i64>), CoreError> {
        let entries = patch_map.to_patch_entries()?;
        self.mutate_and_save(|doc| {
            let mut updated = doc.settings.clone();
            let mut max_cache_value: Option<Value> = None;

            for (key, value) in entries {
                match key.as_str() {
                    "volume" => {
                        let volume = json_value_to_f64(&key, &value)?;
                        if !volume.is_finite() {
                            return Err(CoreError::InvalidArgument(
                                "字段 `volume` 必须是有限数字".to_string(),
                            ));
                        }
                        updated.volume = volume.clamp(0.0, 1.0);
                    }
                    "playMode" => {
                        let raw = json_value_to_string(&key, &value)?;
                        updated.play_mode = normalize_global_play_mode(&raw)?.to_string();
                    }
                    "visualizer" => updated.visualizer = json_value_to_bool(&key, &value)?,
                    "vinylMode" => updated.vinyl_mode = json_value_to_bool(&key, &value)?,
                    "autoCache" => updated.auto_cache = json_value_to_bool(&key, &value)?,
                    "maxCacheMB" => {
                        // 与其他字段分开处理，确保 autoCache = (mc != 0) 始终生效。
                        max_cache_value = Some(value);
                    }
                    "sessdata" => updated.sessdata = json_value_to_string(&key, &value)?,
                    "biliJct" => updated.bili_jct = json_value_to_string(&key, &value)?,
                    "dedeUserId" => updated.dede_user_id = json_value_to_string(&key, &value)?,
                    "buvid3" => updated.buvid3 = json_value_to_string(&key, &value)?,
                    "user" => updated.user = if value.is_null() { None } else { Some(value) },
                    "preferredQn" => updated.preferred_qn = json_value_to_i64(&key, &value)?,
                    "enableHiRes" => updated.enable_hi_res = json_value_to_bool(&key, &value)?,
                    "priorityUps" => {
                        updated.priority_ups = serde_json::from_value::<Vec<PriorityUp>>(value)
                            .map_err(|err| {
                                CoreError::InvalidArgument(format!(
                                    "字段 `priorityUps` 格式无效：{err}"
                                ))
                            })?;
                    }
                    _ => {
                        updated.extra.insert(key, value);
                    }
                }
            }

            let max_cache_mb = match max_cache_value {
                Some(value) => {
                    let mc = json_value_to_i64("maxCacheMB", &value)?;
                    updated.max_cache_mb = mc;
                    updated.auto_cache = mc != 0;
                    Some(mc)
                }
                None => None,
            };

            doc.settings = updated.clone();
            Ok((updated, max_cache_mb))
        })
    }

    /// 合并设置补丁；包含 `maxCacheMB` 时同步 `autoCache` 并执行缓存限额清理。
    ///
    /// 未知设置键写入 `settings.extra` 以保持向前兼容。
    pub fn patch_settings<P: PatchSource>(
        &mut self,
        patch_map: P,
        cache: &CacheManager,
    ) -> Result<SettingsPatchResult, CoreError> {
        let (settings, max_cache_mb) = self.patch_settings_document(patch_map)?;
        if let Some(mc) = max_cache_mb {
            cache.enforce_cache_limit(mc);
        }

        Ok(SettingsPatchResult {
            settings,
            cache: cache.compute_cache_stats(),
        })
    }

    /// 清洗全部曲目名称，有变更时保存并返回更新条数（落盘失败自动回滚且返回 0）。
    ///
    /// 需要感知写入错误时请使用 [`LibraryStore::try_clean_all_track_names`]。
    pub fn clean_all_track_names(&mut self) -> usize {
        self.try_clean_all_track_names().unwrap_or(0)
    }

    /// 清洗全部曲目名称并在保存失败时回滚并返回错误（`BW-003`）。
    pub fn try_clean_all_track_names(&mut self) -> Result<usize, CoreError> {
        self.try_clean_track_names_by_ids(None)
    }

    /// 按可选曲目 ID 子集清洗曲目名称（`ids == None` 或空切片表示清洗全部曲目，`BW-056`）。
    pub fn try_clean_track_names_by_ids(
        &mut self,
        ids: Option<&[String]>,
    ) -> Result<usize, CoreError> {
        if self.is_degraded_from_corrupt() {
            return Err(CoreError::InvalidArgument(
                CORRUPT_LIBRARY_READONLY_MSG.to_string(),
            ));
        }
        let filter_set: Option<HashSet<&str>> = ids
            .filter(|list| !list.is_empty())
            .map(|list| list.iter().map(String::as_str).collect());
        let prev_doc = self.document.clone();
        let was_dirty = self.is_dirty();
        let changed = self.apply_clean_track_names(filter_set.as_ref());
        if changed > 0 {
            if let Err(err) = self.save() {
                self.document = prev_doc;
                self.set_dirty(was_dirty);
                return Err(err);
            }
        }
        Ok(changed)
    }

    fn apply_clean_track_names(&mut self, filter_ids: Option<&HashSet<&str>>) -> usize {
        let mut changed = 0usize;
        for track in &mut self.document.tracks {
            if let Some(ids) = filter_ids {
                if !ids.contains(track.id.as_str()) {
                    continue;
                }
            }
            let (new_title, new_artist) = smart_clean_meta(&track.title, &track.artist);
            // 新标题为空不更新；标题或非空歌手有变化才计入。
            if !new_title.is_empty()
                && (new_title != track.title
                    || (!new_artist.is_empty() && new_artist != track.artist))
            {
                track.title = new_title;
                if !new_artist.is_empty() {
                    track.artist = new_artist;
                }
                changed += 1;
            }
        }
        changed
    }

    /// 导出完全脱敏的 `library.json` v1 文本（不含任何 `sessdata`/`biliJct`/`dedeUserId`/`user`/`SessionToken`/`cookie`，`BW-019`）。
    pub fn export_sanitized_library(&self) -> Result<String, CoreError> {
        let mut doc = self.document.clone();
        doc.version = 1;
        clear_login_settings(&mut doc.settings);
        let mut value = serde_json::to_value(&doc)
            .map_err(|err| CoreError::parse(format!("导出曲库序列化失败：{err}")))?;
        strip_sensitive_json_keys(&mut value);
        serde_json::to_string_pretty(&value)
            .map_err(|err| CoreError::parse(format!("导出曲库格式化失败：{err}")))
    }

    /// 导入脱敏 `library.json` v1 备份（支持 `Replace` / `Merge` 双模式，`BW-019`）：
    ///
    /// - 强制剥离备份中的任何敏感凭据与越界 `local_path`；
    /// - 自动过滤缺失本地音频文件或不在受管目录内的 `source == "local"` 死曲目并清理歌单悬空引用；
    /// - 严格尊重用户显式清空的 `priorityUps: []`（CD-12）；
    /// - 保留本机当前登录画像与 `dedeUserId`；
    /// - 原子落盘成功后扫描并安全清理受管 `local_audio` 目录中的孤儿本地文件及覆盖模式下不再被引用的缓存。
    pub fn import_sanitized_library(
        &mut self,
        raw_json: &str,
        mode: LibraryImportMode,
        cache: &CacheManager,
    ) -> Result<SanitizedImportReport, CoreError> {
        let mut raw_value: Value = serde_json::from_str(raw_json)
            .map_err(|err| CoreError::parse(format!("备份 JSON 解析失败：{err}")))?;
        strip_sensitive_json_keys(&mut raw_value);
        let mut incoming: LibraryDocument = serde_json::from_value(raw_value)
            .map_err(|err| CoreError::parse(format!("library.json 结构解析失败：{err}")))?;
        if incoming.version != 1 {
            return Err(CoreError::InvalidArgument(format!(
                "不支持的 library.json 版本：{}（仅支持 v1）",
                incoming.version
            )));
        }
        clear_login_settings(&mut incoming.settings);

        // 过滤失效本地曲目并规范化受管路径；非本地曲目强制清空 local_path 防任意文件访问。
        let mut skipped_dead_local_tracks = 0usize;
        let mut dropped_ids: HashSet<String> = HashSet::new();
        let mut sanitized_tracks: Vec<Track> = Vec::with_capacity(incoming.tracks.len());
        for mut track in incoming.tracks {
            if track.source == "local" {
                let valid_local = track
                    .local_path
                    .as_deref()
                    .and_then(|lp| {
                        cache
                            .local_audio_dir()
                            .and_then(|managed| resolve_managed_local_path(lp, managed))
                    })
                    .map(|safe| safe.to_string_lossy().to_string());
                match valid_local {
                    Some(safe_str) => {
                        track.local_path = Some(safe_str);
                        sanitized_tracks.push(track);
                    }
                    None => {
                        skipped_dead_local_tracks += 1;
                        if !track.id.is_empty() {
                            dropped_ids.insert(track.id);
                        }
                    }
                }
            } else {
                track.local_path = None;
                sanitized_tracks.push(track);
            }
        }
        incoming.tracks = sanitized_tracks;
        if !dropped_ids.is_empty() {
            for playlist in &mut incoming.playlists {
                playlist
                    .track_ids
                    .retain(|tid| !dropped_ids.contains(tid));
            }
        }

        let previous_tracks_for_replace = if mode == LibraryImportMode::Replace {
            self.document.tracks.clone()
        } else {
            Vec::new()
        };

        let (imported_tracks, imported_playlists) = self.mutate_and_save(|doc| {
            let current_user = doc.settings.user.clone();
            let current_uid = doc.settings.dede_user_id.clone();

            match mode {
                LibraryImportMode::Replace => {
                    let track_count = incoming.tracks.len();
                    let playlist_count = incoming.playlists.len();
                    incoming.settings.user = current_user;
                    incoming.settings.dede_user_id = current_uid;
                    incoming.settings.sessdata.clear();
                    incoming.settings.bili_jct.clear();
                    *doc = incoming;
                    Ok((track_count, playlist_count))
                }
                LibraryImportMode::Merge => {
                    let mut id_remap: HashMap<String, String> = HashMap::new();
                    let mut added_tracks: Vec<Track> = Vec::new();
                    for mut track in incoming.tracks {
                        let existing_id = doc
                            .tracks
                            .iter()
                            .chain(added_tracks.iter())
                            .find(|existing| {
                                (!track.id.is_empty() && existing.id == track.id)
                                    || (track.source == "bilibili"
                                        && !track.bvid.is_empty()
                                        && track.is_chapter != Some(true)
                                        && existing.is_chapter != Some(true)
                                        && existing.bvid == track.bvid
                                        && if track.cid != 0 {
                                            existing.cid == track.cid
                                        } else {
                                            existing.page == track.page
                                        })
                            })
                            .map(|existing| existing.id.clone());

                        if let Some(found_id) = existing_id {
                            if !track.id.is_empty() && track.id != found_id {
                                id_remap.insert(track.id, found_id);
                            }
                        } else {
                            if track.id.is_empty() {
                                track.id = generate_prefixed_id("tr_");
                            }
                            added_tracks.push(track);
                        }
                    }
                    let added_count = added_tracks.len();
                    if !added_tracks.is_empty() {
                        doc.tracks.splice(0..0, added_tracks);
                    }

                    let valid_track_ids: HashSet<String> =
                        doc.tracks.iter().map(|t| t.id.clone()).collect();
                    let mut merged_playlists = 0usize;
                    for mut pl in incoming.playlists {
                        let mut normalized_ids: Vec<String> = Vec::with_capacity(pl.track_ids.len());
                        for tid in pl.track_ids {
                            let mapped = id_remap.get(&tid).cloned().unwrap_or(tid);
                            if valid_track_ids.contains(&mapped)
                                && !normalized_ids.contains(&mapped)
                            {
                                normalized_ids.push(mapped);
                            }
                        }
                        if let Some(existing) =
                            doc.playlists.iter_mut().find(|p| !pl.id.is_empty() && p.id == pl.id)
                        {
                            for tid in normalized_ids {
                                if !existing.track_ids.contains(&tid) {
                                    existing.track_ids.push(tid);
                                }
                            }
                            merged_playlists += 1;
                        } else {
                            if pl.id.is_empty() {
                                pl.id = generate_prefixed_id("pl_");
                            }
                            pl.track_ids = normalized_ids;
                            doc.playlists.push(pl);
                            merged_playlists += 1;
                        }
                    }

                    // 合并模式补充备份中新增的优先 UP，不覆写用户现有其他设置。
                    for up in incoming.settings.priority_ups {
                        if !doc.settings.priority_ups.iter().any(|e| e.mid == up.mid) {
                            doc.settings.priority_ups.push(up);
                        }
                    }
                    doc.settings.user = current_user;
                    doc.settings.dede_user_id = current_uid;
                    doc.settings.sessdata.clear();
                    doc.settings.bili_jct.clear();

                    Ok((added_count, merged_playlists))
                }
            }
        })?;

        // 落盘成功后清理孤儿本地音频文件（严格限制在受管 local_audio_dir 内）。
        let mut orphan_local_files: Vec<String> = Vec::new();
        let mut cleaned_orphan_local_files = 0usize;
        if let Some(managed_dir) = cache.local_audio_dir() {
            let referenced_canon: HashSet<PathBuf> = self
                .document
                .tracks
                .iter()
                .filter(|t| t.source == "local")
                .filter_map(|t| t.local_path.as_deref())
                .filter_map(|lp| resolve_managed_local_path(lp, managed_dir))
                .collect();
            if let Ok(entries) = fs::read_dir(managed_dir) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    let Some(canon) = path
                        .to_str()
                        .and_then(|s| resolve_managed_local_path(s, managed_dir))
                    else {
                        continue;
                    };
                    if !referenced_canon.contains(&canon) {
                        orphan_local_files.push(canon.to_string_lossy().to_string());
                        if fs::remove_file(&canon).is_ok() {
                            cleaned_orphan_local_files += 1;
                        }
                    }
                }
            }
        }

        // 覆盖模式下清理不再被引用的旧曲目音频/封面/歌词缓存。
        if mode == LibraryImportMode::Replace && !previous_tracks_for_replace.is_empty() {
            let active_keys = self.active_cache_keys();
            for old_track in &previous_tracks_for_replace {
                if !active_keys.contains(&old_track.id) {
                    cache.cleanup_track_files_with_refcheck(
                        &old_track.id,
                        old_track.cache_key.as_deref(),
                        None,
                        &active_keys,
                    );
                }
            }
        }

        Ok(SanitizedImportReport {
            mode: match mode {
                LibraryImportMode::Replace => "replace".to_string(),
                LibraryImportMode::Merge => "merge".to_string(),
            },
            imported_tracks,
            skipped_dead_local_tracks,
            imported_playlists,
            orphan_local_files,
            cleaned_orphan_local_files,
        })
    }
}

fn strip_sensitive_json_keys(value: &mut Value) {
    const SENSITIVE: [&str; 8] = [
        "sessdata",
        "SESSDATA",
        "biliJct",
        "bili_jct",
        "SessionToken",
        "sessionToken",
        "cookie",
        "Cookie",
    ];
    match value {
        Value::Object(map) => {
            for key in SENSITIVE {
                map.remove(key);
            }
            for child in map.values_mut() {
                strip_sensitive_json_keys(child);
            }
        }
        Value::Array(items) => {
            for child in items {
                strip_sensitive_json_keys(child);
            }
        }
        _ => {}
    }
}

/// 严格解析 `library.json` 文本为文档（文件损坏时返回解析错误）。
pub fn parse_library_json(text: &str) -> Result<LibraryDocument, CoreError> {
    serde_json::from_str::<LibraryDocument>(text)
        .map_err(|err| CoreError::parse(format!("library.json 解析失败：{err}")))
}

/// 原子写入文档：先写同目录唯一临时文件并 `sync_all`，再原子替换目标文件。
///
/// 当 `strip_plaintext_credentials` 为真时，序列化副本中的 `sessdata` / `biliJct` 强制置空，
/// 保持 v1 Schema 14 键结构同时杜绝明文凭据落盘（`CD-12`）。
fn write_document_atomic(
    path: &Path,
    document: &LibraryDocument,
    strip_plaintext_credentials: bool,
) -> Result<(), CoreError> {
    let payload = if strip_plaintext_credentials {
        let mut sanitized = document.clone();
        sanitized.settings.sessdata.clear();
        sanitized.settings.bili_jct.clear();
        serde_json::to_string_pretty(&sanitized)
    } else {
        serde_json::to_string_pretty(document)
    }
    .map_err(|err| CoreError::parse(format!("library.json 序列化失败：{err}")))?;
    write_file_atomic(path, payload.as_bytes())
}

/// 将损坏的 `library.json` 非破坏性复制备份为 `library.json.corrupt.<timestamp>`。
fn backup_corrupt_library_file(path: &Path) -> Option<PathBuf> {
    if !path.is_file() {
        return None;
    }
    let file_name = path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("library.json");
    let ts_ms = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis())
        .unwrap_or(0);
    let parent = path.parent();
    for attempt in 0u32..16 {
        let backup_name = if attempt == 0 {
            format!("{file_name}.corrupt.{ts_ms}")
        } else {
            format!("{file_name}.corrupt.{ts_ms}.{attempt}")
        };
        let candidate = match parent {
            Some(dir) if !dir.as_os_str().is_empty() => dir.join(backup_name),
            _ => PathBuf::from(backup_name),
        };
        if !candidate.exists() {
            if fs::copy(path, &candidate).is_ok() {
                return Some(candidate);
            }
            return None;
        }
    }
    None
}

fn now_unix_seconds() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_secs() as i64)
        .unwrap_or(0)
}

fn generate_prefixed_id(prefix: &str) -> String {
    let hex = Uuid::new_v4().simple().to_string();
    format!("{prefix}{}", &hex[..10])
}

fn json_value_to_string(field: &str, value: &Value) -> Result<String, CoreError> {
    value
        .as_str()
        .map(str::to_string)
        .ok_or_else(|| CoreError::InvalidArgument(format!("字段 `{field}` 必须是字符串")))
}

fn json_value_to_bool(field: &str, value: &Value) -> Result<bool, CoreError> {
    value
        .as_bool()
        .ok_or_else(|| CoreError::InvalidArgument(format!("字段 `{field}` 必须是布尔值")))
}

fn json_value_to_f64(field: &str, value: &Value) -> Result<f64, CoreError> {
    value
        .as_f64()
        .ok_or_else(|| CoreError::InvalidArgument(format!("字段 `{field}` 必须是数字")))
}

fn json_value_to_finite_f64(field: &str, value: &Value) -> Result<f64, CoreError> {
    let number = json_value_to_f64(field, value)?;
    if !number.is_finite() {
        return Err(CoreError::InvalidArgument(format!(
            "字段 `{field}` 必须是有限数字"
        )));
    }
    Ok(number)
}

/// 将 JSON 值宽松转换为整数：接受整数、浮点截断、数字字符串与布尔值。
fn json_value_to_i64(field: &str, value: &Value) -> Result<i64, CoreError> {
    if let Some(number) = value.as_i64() {
        return Ok(number);
    }
    if let Some(number) = value.as_u64() {
        return i64::try_from(number)
            .map_err(|_| CoreError::InvalidArgument(format!("字段 `{field}` 超出整数范围")));
    }
    if let Some(number) = value.as_f64() {
        if number.is_finite() {
            let truncated = number.trunc();
            if truncated >= i64::MIN as f64 && truncated <= i64::MAX as f64 {
                return Ok(truncated as i64);
            }
        }
        return Err(CoreError::InvalidArgument(format!(
            "字段 `{field}` 不是有效整数"
        )));
    }
    if let Some(text) = value.as_str() {
        return text
            .trim()
            .parse::<i64>()
            .map_err(|_| CoreError::InvalidArgument(format!("字段 `{field}` 不是有效整数")));
    }
    if let Some(flag) = value.as_bool() {
        return Ok(i64::from(flag));
    }
    Err(CoreError::InvalidArgument(format!(
        "字段 `{field}` 不是有效整数"
    )))
}

fn re_song_bracket() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"《([^》]{1,48})》").expect("书名号正则合法"))
}

fn re_remove_tags() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)【[^】]*】|\[[^\]]*\]|（[^）]*(?:无损|Hi-?Res|音质|歌词|现场|Live|MV|翻唱)[^）]*）",
        )
        .expect("标签移除正则合法")
    })
}

fn re_trim_separators() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[\s\-–—|｜·]+|[\s\-–—|｜·]+$").expect("分隔符正则合法"))
}

fn re_singer_after_bracket() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"》\s*[\-–—|｜]\s*([^\s\-–—|｜‘'"【(（]{1,28})"#)
            .expect("书名号后歌手正则合法")
    })
}

fn re_singer_in_brackets() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"【[^】|｜]{1,36}[|｜]\s*([^】]{1,24})】").expect("方括号歌手正则合法")
    })
}

fn re_tag_word() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)(无损|Hi-?Res|音质|歌词|原唱|翻唱)").expect("标签词正则合法")
    })
}

/// 智能清洗歌曲标题与歌手名（纯函数）。
///
/// 规则：
/// 1. 标题包含 `《歌名》`（1–48 字符）时优先提取歌名，否则移除 `【...】`、`[...]` 与
///    含音质/歌词/现场/Live/MV/翻唱等词的 `（...）`，并去除首尾分隔符；
/// 2. 从 `》- 歌手` 或 `【歌名｜歌手】` 提取歌手，排除无损、原唱、翻唱等标签词。
pub fn smart_clean_meta(raw_title: &str, raw_artist: &str) -> (String, String) {
    let title = raw_title.trim();
    let artist = raw_artist.trim();

    let song = if let Some(captures) = re_song_bracket().captures(title) {
        captures
            .get(1)
            .map(|matched| matched.as_str().trim().to_string())
            .unwrap_or_default()
    } else {
        let without_tags = re_remove_tags().replace_all(title, "");
        let without_separators = re_trim_separators().replace_all(&without_tags, "");
        let cleaned = without_separators.trim();
        if cleaned.is_empty() {
            title.to_string()
        } else {
            cleaned.to_string()
        }
    };

    let mut singer = artist.to_string();
    if let Some(captures) = re_singer_after_bracket().captures(title) {
        if let Some(captured) = captures.get(1) {
            singer = captured.as_str().trim().to_string();
        }
    } else if let Some(captures) = re_singer_in_brackets().captures(title) {
        if let Some(captured) = captures.get(1) {
            let candidate = captured.as_str().trim();
            if !candidate.is_empty() && !re_tag_word().is_match(candidate) {
                singer = candidate.to_string();
            }
        }
    }

    (song, singer)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::bilibili::{Chapter, ChapterTimeline};
    use crate::test_support::TempDir;

    fn new_store(tag: &str) -> (TempDir, crate::paths::AppPaths, CacheManager, LibraryStore) {
        let tmp = TempDir::new(tag);
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        let cache = CacheManager::from_paths(&paths);
        let store = LibraryStore::load_or_init(paths.library_file.clone()).unwrap();
        (tmp, paths, cache, store)
    }

    fn read_json(path: &Path) -> Value {
        serde_json::from_str(&fs::read_to_string(path).unwrap()).unwrap()
    }

    fn sample_track(id: &str) -> Track {
        Track {
            id: id.to_string(),
            source: "bilibili".to_string(),
            bvid: "BV1xx411c7mD".to_string(),
            cid: 12345,
            page: 1,
            title: "示例曲目".to_string(),
            artist: "示例歌手".to_string(),
            album: "示例专辑".to_string(),
            cover: "https://example.invalid/cover.jpg".to_string(),
            duration: 210,
            source_url: "https://www.bilibili.com/video/BV1xx411c7mD".to_string(),
            favorite: false,
            trim_start: 0.0,
            trim_end: 0.0,
            play_count: 0,
            added_at: 1_700_000_000,
            local_path: None,
            cache_key: None,
            is_chapter: None,
            lyric_offset: None,
            quality: None,
            extra: BTreeMap::new(),
        }
    }

    fn write_bytes(path: &Path, len: usize) {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).unwrap();
        }
        fs::write(path, vec![b'x'; len]).unwrap();
    }

    #[test]
    fn default_library_matches_v1_snapshot_contract() {
        let tmp = TempDir::new("library-default");
        let paths = tmp.app_paths();
        let store = LibraryStore::load_or_init(paths.library_file.clone()).unwrap();

        let library_file = paths.library_file.clone();
        assert!(paths.data_dir.is_dir());
        assert!(library_file.is_file());
        assert!(!library_file.with_extension("tmp").exists());

        let raw_text = fs::read_to_string(&library_file).unwrap();
        let disk: Value = serde_json::from_str(&raw_text).unwrap();
        let snapshot: Value = serde_json::from_str(include_str!(
            "../../../crates/biliwave-server/tests/fixtures/routes_snapshot.json"
        ))
        .unwrap();
        let spec = &snapshot["library_v1"];

        // 顶层字段数量与集合（比较排序后的集合）。
        let top_keys = disk.as_object().unwrap();
        let mut actual_keys: Vec<String> = top_keys.keys().cloned().collect();
        let mut expected_keys: Vec<String> = spec["top_level_keys"]
            .as_array()
            .unwrap()
            .iter()
            .map(|value| value.as_str().unwrap().to_string())
            .collect();
        actual_keys.sort();
        expected_keys.sort();
        assert_eq!(actual_keys, expected_keys);
        assert_eq!(disk["version"], 1);
        assert_eq!(disk["tracks"], serde_json::json!([]));
        assert_eq!(disk["playlists"], serde_json::json!([]));

        // 顶层字段顺序：version → tracks → playlists → settings。
        let mut cursor = 0usize;
        for key in ["version", "tracks", "playlists", "settings"] {
            let needle = format!("\"{key}\"");
            let relative = raw_text[cursor..]
                .find(&needle)
                .unwrap_or_else(|| panic!("缺少顶层字段 {key}"));
            cursor += relative + needle.len();
        }

        // settings 键集合、顺序与默认值逐项对齐快照。
        let settings = disk["settings"].as_object().unwrap();
        let settings_keys: Vec<String> = spec["settings_keys"]
            .as_array()
            .unwrap()
            .iter()
            .map(|value| value.as_str().unwrap().to_string())
            .collect();
        let mut actual_settings_keys: Vec<String> = settings.keys().cloned().collect();
        let mut sorted_settings_keys = settings_keys.clone();
        actual_settings_keys.sort();
        sorted_settings_keys.sort();
        assert_eq!(actual_settings_keys, sorted_settings_keys);

        let settings_section = &raw_text[raw_text.find("\"settings\"").unwrap()..];
        let mut settings_cursor = 0usize;
        for key in &settings_keys {
            let needle = format!("\"{key}\"");
            let relative = settings_section[settings_cursor..]
                .find(&needle)
                .unwrap_or_else(|| panic!("缺少设置键 {key}"));
            settings_cursor += relative + needle.len();
        }

        let snapshot_defaults = spec["default_settings"].as_object().unwrap();
        assert_eq!(settings.len(), snapshot_defaults.len());
        for (key, expected) in snapshot_defaults {
            if key == "buvid3" {
                let actual = settings[key].as_str().unwrap();
                assert!(actual.ends_with("infoc"));
                let uuid_part = actual.strip_suffix("infoc").unwrap();
                assert!(!uuid_part.is_empty());
                assert!(Uuid::parse_str(uuid_part).is_ok());
            } else {
                assert_eq!(&settings[key], expected, "默认设置 {key} 不一致");
            }
        }
        assert_eq!(
            settings["priorityUps"], spec["default_priority_ups"],
            "默认优先 UP 列表不一致"
        );

        // 内存文档与磁盘一致。
        assert_eq!(serde_json::to_value(store.document()).unwrap(), disk);
        assert!(store.tracks().is_empty());
        assert!(store.playlists().is_empty());
        assert_eq!(store.settings().volume, 0.85);
        assert_eq!(store.settings().play_mode, "sequence");
        assert!(store.settings().auto_cache);
        assert_eq!(store.settings().max_cache_mb, 500);
        assert!(store.settings().enable_hi_res);
        assert_eq!(store.settings().priority_ups, default_priority_ups());

        // 展示视图移除敏感字段并附加 hasCookie。
        let view = store.settings_view();
        let view_value = serde_json::to_value(&view).unwrap();
        let view_object = view_value.as_object().unwrap();
        assert!(!view_object.contains_key("sessdata"));
        assert!(!view_object.contains_key("biliJct"));
        assert_eq!(view_value["hasCookie"], false);
        assert_eq!(view_value["volume"], 0.85);
        assert_eq!(view_value["playMode"], "sequence");
        assert_eq!(view_value["autoCache"], true);
        assert_eq!(view_value["maxCacheMB"], 500);
        assert_eq!(view_value["enableHiRes"], true);
        assert_eq!(view_value["priorityUps"], spec["default_priority_ups"]);
        assert_eq!(view_object.len(), snapshot_defaults.len() - 1);
    }

    #[test]
    fn legacy_track_optional_and_unknown_fields_round_trip_losslessly() {
        let tmp = TempDir::new("library-legacy");
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();

        let legacy_layout = serde_json::json!({
            "version": 1,
            "tracks": [
                {
                    "id": "tr_legacy0001",
                    "source": "bilibili",
                    "bvid": "BV1xx411c7mD",
                    "cid": 12345,
                    "page": 1,
                    "title": "旧曲目",
                    "artist": "旧歌手",
                    "album": "旧专辑",
                    "cover": "https://example.invalid/legacy.jpg",
                    "duration": 210,
                    "sourceUrl": "https://www.bilibili.com/video/BV1xx411c7mD",
                    "favorite": true,
                    "trimStart": 1.5,
                    "trimEnd": 205.0,
                    "playCount": 3,
                    "addedAt": 1700000000,
                    "local_path": "C:/placeholder/local_audio/tr_legacy0001.mp3",
                    "cacheKey": "shared_cache_key",
                    "isChapter": false,
                    "lyricOffset": -0.5,
                    "quality": "Hi-Res FLAC",
                    "futureField": "keep-me",
                    "customObject": {"nested": [1, 2, 3]}
                },
                {
                    "id": "tr_legacy0002",
                    "source": "bilibili",
                    "bvid": "BV1yy411c7mE",
                    "cid": 67890,
                    "page": 1,
                    "title": "章节曲目",
                    "artist": "旧歌手",
                    "album": "",
                    "cover": "",
                    "duration": 30,
                    "sourceUrl": "https://www.bilibili.com/video/BV1yy411c7mE?t=10",
                    "favorite": false,
                    "trimStart": 10.0,
                    "trimEnd": 40.0,
                    "playCount": 0,
                    "addedAt": 1700000001,
                    "isChapter": true
                }
            ],
            "playlists": [
                {
                    "id": "pl_legacy",
                    "name": "旧歌单",
                    "trackIds": ["tr_legacy0001"],
                    "createdAt": 1699999999,
                    "color": "blue"
                }
            ],
            "settings": {
                "volume": 0.4,
                "playMode": "loop",
                "visualizer": true,
                "vinylMode": true,
                "autoCache": false,
                "maxCacheMB": 123,
                "sessdata": "placeholder-sessdata",
                "biliJct": "placeholder-bili-jct",
                "dedeUserId": "123456",
                "buvid3": "legacy-buvid3",
                "user": {"mid": 123456, "uname": "placeholder"},
                "preferredQn": 30280,
                "enableHiRes": false,
                "priorityUps": [{"mid": 1, "name": "up", "tag": "tag"}],
                "customSetting": {"flag": true},
                "anotherExtra": "x"
            },
            "topLevelExtra": {"keep": true}
        });
        let legacy_text = serde_json::to_string_pretty(&legacy_layout).unwrap();
        fs::write(&paths.library_file, legacy_text).unwrap();

        let store = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(store.tracks().len(), 2);
        assert_eq!(store.tracks()[0].id, "tr_legacy0001");
        assert_eq!(store.tracks()[0].is_chapter, Some(false));
        assert_eq!(
            store.tracks()[0].cache_key.as_deref(),
            Some("shared_cache_key")
        );
        assert_eq!(
            store.tracks()[0].local_path.as_deref(),
            Some("C:/placeholder/local_audio/tr_legacy0001.mp3")
        );
        assert_eq!(store.tracks()[0].lyric_offset, Some(-0.5));
        assert_eq!(store.tracks()[0].quality.as_deref(), Some("Hi-Res FLAC"));
        assert_eq!(
            store.tracks()[0].extra.get("futureField"),
            Some(&serde_json::json!("keep-me"))
        );
        assert_eq!(
            store.tracks()[0].extra.get("customObject"),
            Some(&serde_json::json!({"nested": [1, 2, 3]}))
        );
        assert_eq!(store.tracks()[1].is_chapter, Some(true));
        assert_eq!(
            store.playlists()[0].extra.get("color"),
            Some(&serde_json::json!("blue"))
        );
        assert_eq!(
            store.settings().extra.get("customSetting"),
            Some(&serde_json::json!({"flag": true}))
        );
        assert_eq!(
            store.document().extra.get("topLevelExtra"),
            Some(&serde_json::json!({"keep": true}))
        );

        store.save().unwrap();
        assert!(!paths.library_file.with_extension("tmp").exists());
        let disk = read_json(&paths.library_file);
        assert_eq!(disk["version"], 1);
        assert_eq!(disk["tracks"], legacy_layout["tracks"]);
        assert_eq!(disk["playlists"], legacy_layout["playlists"]);
        assert_eq!(disk["settings"], legacy_layout["settings"]);
        assert_eq!(disk["topLevelExtra"], legacy_layout["topLevelExtra"]);
    }

    #[test]
    fn legacy_settings_fill_missing_defaults_and_backfill_priority_ups() {
        let tmp = TempDir::new("library-settings-defaults");
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        fs::write(
            &paths.library_file,
            r#"{
  "version": 1,
  "tracks": [],
  "playlists": [],
  "settings": {"volume": 0.4, "priorityUps": []}
}"#,
        )
        .unwrap();

        let store = LibraryStore::load_or_init(paths.library_file.clone()).unwrap();
        let settings = store.settings();
        assert_eq!(settings.volume, 0.4);
        assert_eq!(settings.play_mode, "sequence");
        assert!(!settings.visualizer);
        assert!(!settings.vinyl_mode);
        assert!(settings.auto_cache);
        assert_eq!(settings.max_cache_mb, 500);
        assert_eq!(settings.sessdata, "");
        assert_eq!(settings.bili_jct, "");
        assert_eq!(settings.dede_user_id, "");
        assert!(settings.buvid3.ends_with("infoc"));
        assert_eq!(settings.user, None);
        assert_eq!(settings.preferred_qn, 0);
        assert!(settings.enable_hi_res);
        // 显式清空的 `priorityUps: []` 必须被保留，不再重启复活默认 UP（CD-12）。
        assert!(settings.priority_ups.is_empty());

        // 设置整体缺失时同样使用默认设置。
        fs::write(
            &paths.library_file,
            r#"{"version": 1, "tracks": [], "playlists": []}"#,
        )
        .unwrap();
        let store = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(store.settings().volume, 0.85);
        assert_eq!(store.settings().priority_ups, default_priority_ups());
        assert!(store.settings().buvid3.ends_with("infoc"));

        // priorityUps 为 null 时回填默认列表。
        fs::write(
            &paths.library_file,
            r#"{"version": 1, "tracks": [], "playlists": [], "settings": {"priorityUps": null}}"#,
        )
        .unwrap();
        let store = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(store.settings().priority_ups, default_priority_ups());
    }

    #[test]
    fn corrupt_json_falls_back_to_defaults_and_strict_load_reports_error() {
        let tmp = TempDir::new("library-corrupt");
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        fs::write(&paths.library_file, "{broken json").unwrap();

        let store = LibraryStore::load_or_init(paths.library_file.clone()).unwrap();
        assert!(store.tracks().is_empty());
        assert_eq!(store.settings().volume, 0.85);
        assert_eq!(store.settings().priority_ups, default_priority_ups());
        // 损坏文件在显式保存前不被覆盖。
        assert_eq!(
            fs::read_to_string(&paths.library_file).unwrap(),
            "{broken json"
        );

        let err = LibraryStore::load_strict(paths.library_file.clone()).unwrap_err();
        assert!(matches!(err, CoreError::Parse(_)), "got {err:?}");

        fs::write(&paths.library_file, "[]").unwrap();
        let store = LibraryStore::load_or_init(paths.library_file.clone()).unwrap();
        assert!(store.tracks().is_empty());
        let err = LibraryStore::load_strict(paths.library_file.clone()).unwrap_err();
        assert!(matches!(err, CoreError::Parse(_)));

        let missing = paths.data_dir.join("strict_missing.json");
        let strict = LibraryStore::load_strict(missing.clone()).unwrap();
        assert!(missing.is_file());
        assert!(strict.tracks().is_empty());
        assert!(!missing.with_extension("tmp").exists());
    }

    #[test]
    fn settings_debug_and_view_never_leak_credentials() {
        let (_tmp, _paths, cache, mut store) = new_store("library-settings-secrets");
        store
            .patch_settings(
                serde_json::json!({
                    "volume": 0.5,
                    "sessdata": "placeholder-sess-secret",
                    "biliJct": "placeholder-jct-secret",
                    "customSetting": "kept"
                }),
                &cache,
            )
            .unwrap();

        let debug_output = format!("{:?}", store.settings());
        assert!(debug_output.contains("sessdata"));
        assert!(!debug_output.contains("placeholder-sess-secret"));
        assert!(!debug_output.contains("placeholder-jct-secret"));

        let view = store.settings_view();
        assert!(view.has_cookie);
        let view_value = serde_json::to_value(&view).unwrap();
        let object = view_value.as_object().unwrap();
        assert!(!object.contains_key("sessdata"));
        assert!(!object.contains_key("biliJct"));
        assert_eq!(view_value["hasCookie"], true);
        assert_eq!(view_value["customSetting"], "kept");
        let view_text = serde_json::to_string(&view).unwrap();
        assert!(!view_text.contains("placeholder-sess-secret"));
        assert!(!view_text.contains("placeholder-jct-secret"));
        let view_debug = format!("{view:?}");
        assert!(!view_debug.contains("placeholder-sess-secret"));

        // 清空 sessdata 后 hasCookie 变为 false。
        store
            .patch_settings(serde_json::json!({"sessdata": ""}), &cache)
            .unwrap();
        assert!(!store.settings_view().has_cookie);
    }

    #[test]
    fn import_tracks_dedupes_bilibili_items_and_creates_trimmed_playlist() {
        let (_tmp, paths, _cache, mut store) = new_store("library-import");
        let cover = "https://i0.hdslb.com/bfs/archive/baseline.jpg";
        let first = TrackImportItem {
            source: "bilibili".to_string(),
            bvid: "BV1xx411c7mD".to_string(),
            cid: 12345,
            page: 1,
            title: "测试曲目".to_string(),
            artist: "测试歌手".to_string(),
            album: String::new(),
            cover: cover.to_string(),
            duration: 210,
            source_url: "https://www.bilibili.com/video/BV1xx411c7mD".to_string(),
            ..TrackImportItem::default()
        };
        let duplicate = TrackImportItem {
            title: "重复条目".to_string(),
            artist: "忽略".to_string(),
            ..first.clone()
        };

        let result = store
            .import_tracks(&[first.clone(), duplicate], None, Some("  导入歌单  "))
            .unwrap();

        assert_eq!(result.added.len(), 2);
        let track = &result.added[0];
        let track_id = track.id.clone();
        assert!(track_id.starts_with("tr_"));
        assert_eq!(track_id.len(), 13);
        assert_eq!(result.added[1].id, track_id, "同 bvid+cid 应复用已有曲目");
        assert_eq!(track.title, "测试曲目");
        assert_eq!(track.artist, "测试歌手");
        assert_eq!(track.source, "bilibili");
        assert_eq!(track.bvid, "BV1xx411c7mD");
        assert_eq!(track.cid, 12345);
        assert_eq!(track.page, 1);
        assert_eq!(track.album, "");
        assert_eq!(track.cover, cover);
        assert_eq!(track.duration, 210);
        assert_eq!(
            track.source_url,
            "https://www.bilibili.com/video/BV1xx411c7mD"
        );
        assert!(!track.favorite);
        assert_eq!(track.trim_start, 0.0);
        assert_eq!(track.trim_end, 0.0);
        assert_eq!(track.play_count, 0);
        assert!(track.added_at > 0);
        assert_eq!(track.local_path, None);
        assert_eq!(track.cache_key, None);
        assert_eq!(track.is_chapter, None);
        assert_eq!(track.lyric_offset, None);
        assert_eq!(track.quality, None);
        assert!(track.extra.is_empty());

        let playlist = result.playlist.as_ref().unwrap();
        assert!(playlist.id.starts_with("pl_"));
        assert_eq!(playlist.id.len(), 13);
        assert_eq!(playlist.name, "导入歌单");
        assert_eq!(playlist.track_ids, vec![track_id.clone()]);
        assert!(playlist.created_at > 0);
        assert!(playlist.extra.is_empty());

        assert_eq!(store.tracks().len(), 1);
        assert_eq!(store.playlists().len(), 1);
        assert_eq!(store.playlists()[0].track_ids, vec![track_id.clone()]);
        assert!(!paths.library_file.with_extension("tmp").exists());

        // 空列表返回 InvalidArgument，且不创建新歌单。
        let err = store.import_tracks(&[], None, Some("空歌单")).unwrap_err();
        assert!(matches!(err, CoreError::InvalidArgument(_)));
        assert_eq!(store.playlists().len(), 1);

        // 落盘可重新加载且字段保持一致。
        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(reloaded.tracks().len(), 1);
        assert_eq!(reloaded.tracks()[0].id, track_id);
        assert_eq!(reloaded.tracks()[0].title, "测试曲目");
        assert_eq!(reloaded.playlists()[0].name, "导入歌单");
        assert_eq!(reloaded.playlists()[0].track_ids, vec![track_id]);
    }

    #[test]
    fn import_tracks_appends_to_existing_playlist_and_new_playlist_takes_precedence() {
        let (_tmp, paths, _cache, mut store) = new_store("library-import-playlist");
        let existing = store.create_playlist("已有歌单").unwrap();

        let item_a = TrackImportItem {
            bvid: "BV1aa411c7mA".to_string(),
            cid: 111,
            title: "第一首".to_string(),
            artist: "歌手A".to_string(),
            ..TrackImportItem::default()
        };
        let item_b = TrackImportItem {
            bvid: "BV1bb411c7mB".to_string(),
            cid: 222,
            title: "第二首".to_string(),
            artist: "歌手B".to_string(),
            ..TrackImportItem::default()
        };

        // 同一批内重复项也只追加一次歌单引用；批量新曲目按原顺序整体置顶（A 在 B 前）。
        let result = store
            .import_tracks(
                &[item_a.clone(), item_b.clone(), item_a.clone()],
                Some(&existing.id),
                None,
            )
            .unwrap();
        assert!(result.playlist.is_none());
        assert_eq!(result.added.len(), 3);
        assert_eq!(result.added[0].id, result.added[2].id);
        assert_ne!(result.added[0].id, result.added[1].id);
        assert_eq!(store.tracks().len(), 2);
        assert_eq!(store.tracks()[0].id, result.added[0].id);
        assert_eq!(store.tracks()[1].id, result.added[1].id);
        let existing_after = store.get_playlist(&existing.id).unwrap();
        assert_eq!(existing_after.track_ids.len(), 2);
        assert_eq!(existing_after.track_ids[0], result.added[0].id);
        assert_eq!(existing_after.track_ids[1], result.added[1].id);

        // 同时传入 playlistId 与 newPlaylistName 时以新建歌单为准。
        let item_c = TrackImportItem {
            bvid: "BV1cc411c7mC".to_string(),
            cid: 333,
            title: "第三首".to_string(),
            artist: "歌手C".to_string(),
            ..TrackImportItem::default()
        };
        let result = store
            .import_tracks(&[item_c], Some(&existing.id), Some("新歌单"))
            .unwrap();
        let created = result.playlist.as_ref().unwrap();
        assert_eq!(created.name, "新歌单");
        assert_eq!(created.track_ids, vec![result.added[0].id.clone()]);
        let existing_after = store.get_playlist(&existing.id).unwrap();
        assert_eq!(existing_after.track_ids.len(), 2, "旧歌单不应被追加");
        assert_eq!(store.playlists().len(), 2);

        // 空白新歌单名视为未提供，仍追加到 playlistId。
        let item_d = TrackImportItem {
            bvid: "BV1dd411c7mD".to_string(),
            cid: 444,
            title: "第四首".to_string(),
            ..TrackImportItem::default()
        };
        let result = store
            .import_tracks(&[item_d], Some(&existing.id), Some("   "))
            .unwrap();
        assert!(result.playlist.is_none());
        assert_eq!(store.get_playlist(&existing.id).unwrap().track_ids.len(), 3);

        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(reloaded.tracks().len(), 4);
        assert_eq!(reloaded.playlists().len(), 2);
    }

    #[test]
    fn import_tracks_does_not_dedupe_chapter_local_or_zero_cid_tracks() {
        let tmp = TempDir::new("library-import-chapter");
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        let cache = CacheManager::from_paths(&paths);

        let mut chapter = sample_track("tr_chapter1");
        chapter.is_chapter = Some(true);
        let document = LibraryDocument {
            tracks: vec![chapter],
            ..LibraryDocument::default()
        };
        let mut store = LibraryStore::new(paths.library_file.clone(), document);

        let item = TrackImportItem {
            bvid: "BV1xx411c7mD".to_string(),
            cid: 12345,
            title: "非章节导入".to_string(),
            artist: "歌手".to_string(),
            ..TrackImportItem::default()
        };
        let result = store.import_tracks(&[item], None, None).unwrap();
        assert_eq!(result.added.len(), 1);
        assert_ne!(result.added[0].id, "tr_chapter1");
        assert_eq!(store.tracks().len(), 2);
        assert_eq!(store.tracks()[0].id, result.added[0].id);
        assert_eq!(store.tracks()[1].id, "tr_chapter1");
        assert_eq!(result.added[0].is_chapter, None);

        // 本地来源不去重。
        let local = TrackImportItem {
            source: "local".to_string(),
            title: "本地音乐".to_string(),
            artist: "本地音乐".to_string(),
            ..TrackImportItem::default()
        };
        let result = store
            .import_tracks(&[local.clone(), local], None, None)
            .unwrap();
        assert_eq!(result.added.len(), 2);
        assert_ne!(result.added[0].id, result.added[1].id);
        assert_eq!(store.tracks().len(), 4);

        // BW-054: B 站曲目 cid 为 0 时按 (bvid, page, !is_chapter) 兜底去重；不同 page 各自入库。
        let zero_cid = TrackImportItem {
            bvid: "BV1zz411c7mZ".to_string(),
            cid: 0,
            page: 1,
            title: "未解析P1".to_string(),
            ..TrackImportItem::default()
        };
        let zero_cid_p2 = TrackImportItem {
            bvid: "BV1zz411c7mZ".to_string(),
            cid: 0,
            page: 2,
            title: "未解析P2".to_string(),
            ..TrackImportItem::default()
        };
        let result = store
            .import_tracks(&[zero_cid.clone(), zero_cid, zero_cid_p2], None, None)
            .unwrap();
        assert_eq!(result.added.len(), 3);
        assert_eq!(result.added[0].id, result.added[1].id, "同 bvid+page 应去重复用");
        assert_ne!(result.added[0].id, result.added[2].id, "不同 page 应独立入库");
        assert_eq!(store.tracks().len(), 6);

        // 缺省字段使用基线默认值。
        let result = store
            .import_tracks(&[TrackImportItem::default()], None, None)
            .unwrap();
        let track = &result.added[0];
        assert_eq!(track.source, "bilibili");
        assert_eq!(track.bvid, "");
        assert_eq!(track.cid, 0);
        assert_eq!(track.page, 1);
        assert_eq!(track.title, "Untitled");
        assert_eq!(track.artist, "Unknown");
        assert_eq!(track.album, "");
        assert_eq!(track.cover, "");
        assert_eq!(track.duration, 0);
        assert_eq!(track.source_url, "");

        // 宽松反序列化：duration 字符串、cid 浮点数与缺省字段。
        let parsed: TrackImportItem = serde_json::from_value(serde_json::json!({
            "bvid": "BV1pp411c7mP",
            "cid": 123.0,
            "duration": "210",
            "title": "宽松解析"
        }))
        .unwrap();
        assert_eq!(parsed.cid, 123);
        assert_eq!(parsed.duration, 210);
        assert_eq!(parsed.page, 1);
        assert_eq!(parsed.source, "bilibili");
        assert_eq!(parsed.artist, "Unknown");
        assert_eq!(parsed.title, "宽松解析");

        // 供后续使用，确认缓存可变参数未受影响。
        let _ = &cache;
    }

    #[test]
    fn patch_track_only_updates_whitelist_and_reports_not_found() {
        let (_tmp, paths, _cache, mut store) = new_store("library-patch-track");
        let item = TrackImportItem {
            bvid: "BV1xx411c7mD".to_string(),
            cid: 12345,
            title: "测试曲目".to_string(),
            artist: "测试歌手".to_string(),
            cover: "https://i0.hdslb.com/bfs/archive/baseline.jpg".to_string(),
            duration: 210,
            ..TrackImportItem::default()
        };
        let result = store.import_tracks(&[item], None, None).unwrap();
        let track_id = result.added[0].id.clone();
        let cover = result.added[0].cover.clone();

        let updated = store
            .patch_track(
                &track_id,
                serde_json::json!({
                    "title": "改名曲目",
                    "artist": "新歌手",
                    "favorite": true,
                    "trimStart": 1.5,
                    "trimEnd": 205.0,
                    "duration": 211,
                    "playCount": 3,
                    "lyricOffset": -0.5,
                    "cover": "https://example.invalid/ignored.jpg",
                    "cacheKey": "ignored",
                    "isChapter": true,
                    "quality": "伪造",
                    "local_path": "C:/ignored",
                    "unknown": "ignored"
                }),
            )
            .unwrap();

        assert_eq!(updated.title, "改名曲目");
        assert_eq!(updated.artist, "新歌手");
        assert!(updated.favorite);
        assert_eq!(updated.trim_start, 1.5);
        assert_eq!(updated.trim_end, 205.0);
        assert_eq!(updated.duration, 211);
        assert_eq!(updated.play_count, 3);
        assert_eq!(updated.lyric_offset, Some(-0.5));
        assert_eq!(updated.cover, cover, "非白名单字段 cover 不应被修改");
        assert_eq!(updated.cache_key, None);
        assert_eq!(updated.is_chapter, None);
        assert_eq!(updated.quality, None);
        assert_eq!(updated.local_path, None);
        assert!(!updated.extra.contains_key("unknown"));

        assert!(!paths.library_file.with_extension("tmp").exists());
        let disk = read_json(&paths.library_file);
        let stored = &disk["tracks"][0];
        assert_eq!(stored["title"], "改名曲目");
        assert_eq!(stored["favorite"], true);
        assert_eq!(stored["cover"], cover);
        assert_eq!(stored["lyricOffset"], -0.5);
        assert!(stored.get("cacheKey").is_none());
        assert!(stored.get("unknown").is_none());

        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(reloaded.get_track(&track_id).unwrap().title, "改名曲目");
        assert!(reloaded.get_track(&track_id).unwrap().favorite);

        // 只更新部分字段，其他保持不变。
        let partial = store
            .patch_track(&track_id, serde_json::json!({"favorite": false}))
            .unwrap();
        assert!(!partial.favorite);
        assert_eq!(partial.title, "改名曲目");
        assert_eq!(partial.lyric_offset, Some(-0.5));

        // 类型不匹配返回 InvalidArgument，且不修改既有数据。
        let err = store
            .patch_track(&track_id, serde_json::json!({"title": 123}))
            .unwrap_err();
        assert!(matches!(err, CoreError::InvalidArgument(_)));
        assert_eq!(store.get_track(&track_id).unwrap().title, "改名曲目");

        let err = store
            .patch_track("tr_missing", serde_json::json!({"title": "x"}))
            .unwrap_err();
        assert!(matches!(err, CoreError::NotFound(_)));
    }

    #[test]
    fn import_tracks_preserves_batch_order_and_patches_album_and_collection_meta() {
        let (_tmp, paths, _cache, mut store) = new_store("library-batch-order-album");
        let existing = TrackImportItem {
            bvid: "BV1old0000001".to_string(),
            cid: 10,
            page: 1,
            title: "既有单曲".to_string(),
            ..TrackImportItem::default()
        };
        store.import_tracks(&[existing], None, None).unwrap();

        let multi_parts = vec![
            TrackImportItem {
                bvid: "BV1book000001".to_string(),
                cid: 101,
                page: 1,
                title: "第一集".to_string(),
                artist: "有声书UP".to_string(),
                album: "三体全集".to_string(),
                collection_id: Some("bili_season_99".to_string()),
                collection_title: Some("三体官方合集".to_string()),
                ..TrackImportItem::default()
            },
            TrackImportItem {
                bvid: "BV1book000001".to_string(),
                cid: 102,
                page: 2,
                title: "第二集".to_string(),
                artist: "有声书UP".to_string(),
                album: "三体全集".to_string(),
                ..TrackImportItem::default()
            },
            TrackImportItem {
                bvid: "BV1book000001".to_string(),
                cid: 103,
                page: 3,
                title: "第三集".to_string(),
                artist: "有声书UP".to_string(),
                album: "三体全集".to_string(),
                ..TrackImportItem::default()
            },
        ];
        let imported = store.import_tracks(&multi_parts, None, None).unwrap();
        assert_eq!(imported.added.len(), 3);

        // 批量新曲目应按原正序整体置顶（P1, P2, P3, 既有单曲），不得倒置为 P3, P2, P1。
        let titles: Vec<&str> = store.tracks().iter().map(|t| t.title.as_str()).collect();
        assert_eq!(titles, vec!["第一集", "第二集", "第三集", "既有单曲"]);
        assert_eq!(store.tracks()[0].album, "三体全集");
        assert_eq!(
            store.tracks()[0].extra.get("collectionId").and_then(Value::as_str),
            Some("bili_season_99")
        );
        assert_eq!(
            store.tracks()[0].extra.get("collectionTitle").and_then(Value::as_str),
            Some("三体官方合集")
        );
        assert!(store.tracks()[1].extra.is_empty());

        // patch_track 支持更新 album 以及设置/清空可选 collectionId/collectionTitle。
        let first_id = imported.added[0].id.clone();
        let patched = store
            .patch_track(
                &first_id,
                serde_json::json!({
                    "album": "三体（重命名合集）",
                    "collectionId": "",
                    "collectionTitle": null
                }),
            )
            .unwrap();
        assert_eq!(patched.album, "三体（重命名合集）");
        assert!(!patched.extra.contains_key("collectionId"));
        assert!(!patched.extra.contains_key("collectionTitle"));

        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        let reloaded_first = reloaded.get_track(&first_id).unwrap();
        assert_eq!(reloaded_first.album, "三体（重命名合集）");
        assert!(reloaded_first.extra.is_empty());
    }

    #[test]
    fn import_tracks_backfills_collection_meta_for_existing_single_track_and_preserves_user_state() {
        let (_tmp, paths, _cache, mut store) = new_store("library-d05-collection-backfill");
        let first = TrackImportItem {
            bvid: "BV1d05case01".to_string(),
            cid: 88001,
            page: 1,
            title: "我的单曲".to_string(),
            artist: "原唱歌手".to_string(),
            duration: 200,
            ..TrackImportItem::default()
        };
        let imported = store.import_tracks(&[first], None, None).unwrap();
        let track_id = imported.added[0].id.clone();
        let patched = store
            .patch_track(
                &track_id,
                serde_json::json!({
                    "favorite": true,
                    "playCount": 7,
                    "trimStart": 1.25,
                    "trimEnd": 199.0,
                    "title": "我改过的标题",
                    "artist": "我改过的歌手"
                }),
            )
            .unwrap();
        let original_added_at = patched.added_at;

        // 整套合集再次导入：同一 bvid+cid 命中已存在的普通单曲，应就地补挂 collectionId/collectionTitle。
        let from_collection = TrackImportItem {
            bvid: "BV1d05case01".to_string(),
            cid: 88001,
            page: 1,
            title: "合集里的标题".to_string(),
            artist: "合集UP主".to_string(),
            album: "合集专辑名".to_string(),
            collection_id: Some("bili_season_4242".to_string()),
            collection_title: Some("整套合集".to_string()),
            ..TrackImportItem::default()
        };
        let result = store.import_tracks(&[from_collection], None, None).unwrap();
        assert_eq!(result.added.len(), 1);
        let updated = &result.added[0];
        assert_eq!(updated.id, track_id);
        assert_eq!(
            updated.extra.get("collectionId").and_then(Value::as_str),
            Some("bili_season_4242")
        );
        assert_eq!(
            updated.extra.get("collectionTitle").and_then(Value::as_str),
            Some("整套合集")
        );
        assert_eq!(updated.album, "合集专辑名");
        // 用户数据一律不得覆盖。
        assert_eq!(updated.play_count, 7);
        assert!(updated.favorite);
        assert_eq!(updated.trim_start, 1.25);
        assert_eq!(updated.trim_end, 199.0);
        assert_eq!(updated.title, "我改过的标题");
        assert_eq!(updated.artist, "我改过的歌手");
        assert_eq!(updated.added_at, original_added_at);
        assert_eq!(store.tracks().len(), 1, "不得新增重复曲目");

        // 已有非空 collectionId 的曲目不会被其它合集覆盖。
        let other_collection = TrackImportItem {
            bvid: "BV1d05case01".to_string(),
            cid: 88001,
            page: 1,
            collection_id: Some("bili_season_9999".to_string()),
            collection_title: Some("别的合集".to_string()),
            ..TrackImportItem::default()
        };
        let again = store.import_tracks(&[other_collection], None, None).unwrap();
        assert_eq!(
            again.added[0].extra.get("collectionId").and_then(Value::as_str),
            Some("bili_season_4242")
        );

        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        let reloaded_track = reloaded.get_track(&track_id).unwrap();
        assert_eq!(reloaded_track.play_count, 7);
        assert!(reloaded_track.favorite);
        assert_eq!(
            reloaded_track.extra.get("collectionId").and_then(Value::as_str),
            Some("bili_season_4242")
        );
    }

    #[test]
    fn delete_track_cascades_playlists_and_cleans_cache_and_local_file() {
        let tmp = TempDir::new("library-delete-track");
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        let cache = CacheManager::from_paths(&paths);

        let local_file = paths.local_audio_dir.join("tr_del.mp3");
        write_bytes(&local_file, 32);

        let mut track = sample_track("tr_del");
        track.source = "local".to_string();
        track.local_path = Some(local_file.to_string_lossy().to_string());
        track.cache_key = Some("shared_key".to_string());
        let other = sample_track("tr_other");

        // 共享 cacheKey 对应的音频缓存与独立封面缓存。
        let shared_audio = cache.audio_dir().join("shared_key.mp3");
        write_bytes(&shared_audio, 5000);
        let cover = cache.cover_dir().join("tr_del.jpg");
        write_bytes(&cover, 300);
        let keep_audio = cache.audio_dir().join("tr_other.m4a");
        write_bytes(&keep_audio, 6000);
        let part = cache.audio_dir().join("tr_del.m4a.part");
        write_bytes(&part, 16);

        let document = LibraryDocument {
            tracks: vec![track, other.clone()],
            playlists: vec![
                Playlist {
                    id: "pl_one".to_string(),
                    name: "歌单一".to_string(),
                    track_ids: vec!["tr_del".to_string(), "tr_other".to_string()],
                    created_at: 1,
                    extra: BTreeMap::new(),
                },
                Playlist {
                    id: "pl_two".to_string(),
                    name: "歌单二".to_string(),
                    track_ids: vec!["tr_other".to_string()],
                    created_at: 2,
                    extra: BTreeMap::new(),
                },
            ],
            ..LibraryDocument::default()
        };
        let mut store = LibraryStore::new(paths.library_file.clone(), document);
        store.save().unwrap();

        let stats = store.delete_track("tr_del", &cache).unwrap();
        assert_eq!(store.tracks().len(), 1);
        assert_eq!(store.tracks()[0].id, "tr_other");
        assert_eq!(store.playlists()[0].track_ids, vec!["tr_other".to_string()]);
        assert_eq!(store.playlists()[1].track_ids, vec!["tr_other".to_string()]);
        assert!(!shared_audio.exists());
        assert!(!cover.exists());
        assert!(!local_file.exists());
        assert!(keep_audio.exists());
        assert!(part.exists(), ".part 缓存不参与曲目删除清理");
        assert_eq!(
            stats,
            CacheStats {
                cached_count: 1,
                cached_bytes: 6000
            }
        );

        let disk = read_json(&paths.library_file);
        assert_eq!(disk["tracks"].as_array().unwrap().len(), 1);
        assert_eq!(
            disk["playlists"][0]["trackIds"],
            serde_json::json!(["tr_other"])
        );
        assert_eq!(
            disk["playlists"][1]["trackIds"],
            serde_json::json!(["tr_other"])
        );
        assert!(!paths.library_file.with_extension("tmp").exists());

        let err = store.delete_track("tr_del", &cache).unwrap_err();
        assert!(matches!(err, CoreError::NotFound(_)));

        // 非本地来源曲目即使带有 local_path 也不删除该文件。
        let other_local_file = paths.local_audio_dir.join("tr_other.mp3");
        write_bytes(&other_local_file, 10);
        let bili = Track {
            id: "tr_bili".to_string(),
            local_path: Some(other_local_file.to_string_lossy().to_string()),
            ..sample_track("tr_bili")
        };
        let mut store = LibraryStore::new(
            paths.library_file.clone(),
            LibraryDocument {
                tracks: vec![bili],
                ..LibraryDocument::default()
            },
        );
        store.delete_track("tr_bili", &cache).unwrap();
        assert!(other_local_file.exists());
    }

    #[test]
    fn playlist_crud_and_idempotent_delete() {
        let (_tmp, paths, _cache, mut store) = new_store("library-playlists");

        let err = store.create_playlist("   ").unwrap_err();
        assert!(matches!(err, CoreError::InvalidArgument(_)));
        assert!(store.playlists().is_empty());

        let playlist = store.create_playlist("通勤歌单").unwrap();
        let playlist_id = playlist.id.clone();
        assert!(playlist_id.starts_with("pl_"));
        assert_eq!(playlist_id.len(), 13);
        assert_eq!(playlist.name, "通勤歌单");
        assert!(playlist.track_ids.is_empty());
        assert!(playlist.created_at > 0);
        assert!(playlist.extra.is_empty());
        assert_eq!(store.playlists().len(), 1);

        let patched = store
            .patch_playlist(
                &playlist_id,
                serde_json::json!({
                    "name": " 夜跑歌单 ",
                    "addTrackId": "tr_a",
                    "removeTrackId": "tr_missing"
                }),
            )
            .unwrap();
        assert_eq!(patched.name, "夜跑歌单");
        assert_eq!(patched.track_ids, vec!["tr_a".to_string()]);

        let repeated = store
            .patch_playlist(&playlist_id, serde_json::json!({"addTrackId": "tr_a"}))
            .unwrap();
        assert_eq!(repeated.track_ids, vec!["tr_a".to_string()]);

        // 空白名称不覆盖，未提供字段保持不变。
        let unchanged = store
            .patch_playlist(&playlist_id, serde_json::json!({"name": "   "}))
            .unwrap();
        assert_eq!(unchanged.name, "夜跑歌单");
        assert_eq!(unchanged.track_ids, vec!["tr_a".to_string()]);

        let swapped = store
            .patch_playlist(
                &playlist_id,
                serde_json::json!({"addTrackId": "tr_b", "removeTrackId": "tr_a"}),
            )
            .unwrap();
        assert_eq!(swapped.track_ids, vec!["tr_b".to_string()]);

        // 同一补丁同时添加与移除同一曲目时，固定按 add → remove 顺序，结果为空。
        let both = store
            .patch_playlist(
                &playlist_id,
                serde_json::json!({"addTrackId": "tr_c", "removeTrackId": "tr_c"}),
            )
            .unwrap();
        assert_eq!(both.track_ids, vec!["tr_b".to_string()]);

        let err = store
            .patch_playlist("pl_missing", serde_json::json!({"name": "不存在"}))
            .unwrap_err();
        assert!(matches!(err, CoreError::NotFound(_)));

        let disk = read_json(&paths.library_file);
        assert_eq!(disk["playlists"][0]["name"], "夜跑歌单");
        assert_eq!(
            disk["playlists"][0]["trackIds"],
            serde_json::json!(["tr_b"])
        );
        assert!(!paths.library_file.with_extension("tmp").exists());

        store.delete_playlist(&playlist_id).unwrap();
        assert!(store.playlists().is_empty());
        assert!(read_json(&paths.library_file)["playlists"]
            .as_array()
            .unwrap()
            .is_empty());
        // 幂等删除：不存在的歌单再次删除仍返回 Ok。
        store.delete_playlist(&playlist_id).unwrap();
        store.delete_playlist("pl_missing").unwrap();
    }

    #[test]
    fn patch_settings_merges_fields_syncs_auto_cache_and_enforces_limit() {
        let (_tmp, paths, cache, mut store) = new_store("library-settings-patch");
        let audio_file = cache.audio_dir().join("tr_demo.m4a");
        let part_file = cache.audio_dir().join("tr_demo.m4a.part");
        write_bytes(&audio_file, 128);
        write_bytes(&part_file, 16);

        let result = store
            .patch_settings(
                serde_json::json!({
                    "volume": 0.5,
                    "playMode": "loop",
                    "visualizer": true,
                    "enableHiRes": false,
                    "maxCacheMB": 1000,
                    "preferredQn": 30280,
                    "user": {"mid": 123},
                    "customSetting": {"kept": true}
                }),
                &cache,
            )
            .unwrap();

        assert_eq!(result.settings.volume, 0.5);
        assert_eq!(result.settings.play_mode, "loop");
        assert!(result.settings.visualizer);
        assert!(!result.settings.enable_hi_res);
        assert_eq!(result.settings.max_cache_mb, 1000);
        assert!(result.settings.auto_cache);
        assert_eq!(result.settings.preferred_qn, 30280);
        assert_eq!(result.settings.user, Some(serde_json::json!({"mid": 123})));
        assert_eq!(
            result.settings.extra.get("customSetting"),
            Some(&serde_json::json!({"kept": true}))
        );
        assert_eq!(
            result.cache,
            CacheStats {
                cached_count: 1,
                cached_bytes: 128
            }
        );
        assert_eq!(store.settings().volume, 0.5);
        assert!(!paths.library_file.with_extension("tmp").exists());

        let disk = read_json(&paths.library_file);
        assert_eq!(disk["settings"]["volume"], 0.5);
        assert_eq!(disk["settings"]["playMode"], "loop");
        assert_eq!(disk["settings"]["maxCacheMB"], 1000);
        assert_eq!(disk["settings"]["autoCache"], true);
        assert_eq!(disk["settings"]["customSetting"]["kept"], true);

        // maxCacheMB = 0（字符串形式同样接受）：自动关闭 autoCache 并清空非 .part 缓存。
        let result = store
            .patch_settings(serde_json::json!({"maxCacheMB": "0"}), &cache)
            .unwrap();
        assert_eq!(result.settings.max_cache_mb, 0);
        assert!(!result.settings.auto_cache);
        assert_eq!(result.cache, CacheStats::default());
        assert!(!audio_file.exists());
        assert!(part_file.exists());
        let disk = read_json(&paths.library_file);
        assert_eq!(disk["settings"]["maxCacheMB"], 0);
        assert_eq!(disk["settings"]["autoCache"], false);

        // 负值表示不限制：重新开启 autoCache，且不删除缓存。
        let retained = cache.audio_dir().join("tr_retained.m4a");
        write_bytes(&retained, 5000);
        let result = store
            .patch_settings(serde_json::json!({"maxCacheMB": -1}), &cache)
            .unwrap();
        assert_eq!(result.settings.max_cache_mb, -1);
        assert!(result.settings.auto_cache);
        assert!(retained.exists());
        assert_eq!(
            result.cache,
            CacheStats {
                cached_count: 1,
                cached_bytes: 5000
            }
        );

        // 未包含 maxCacheMB 时不触发限额清理，也不覆盖 autoCache 以外的派生逻辑。
        let result = store
            .patch_settings(
                serde_json::json!({"volume": 0.25, "autoCache": false}),
                &cache,
            )
            .unwrap();
        assert_eq!(result.settings.volume, 0.25);
        assert!(!result.settings.auto_cache);
        assert!(retained.exists());
        assert_eq!(result.cache.cached_count, 1);

        // 上限 1 MB 时超出 1.5 倍的单文件被清理。
        let oversize = cache.audio_dir().join("tr_oversize.m4a");
        write_bytes(&oversize, 1_600_000);
        let result = store
            .patch_settings(serde_json::json!({"maxCacheMB": 1}), &cache)
            .unwrap();
        assert_eq!(result.settings.max_cache_mb, 1);
        assert!(result.settings.auto_cache);
        assert!(!oversize.exists());

        // 未知字段与自定义 UP 列表也能合并。
        let result = store
            .patch_settings(
                serde_json::json!({
                    "priorityUps": [{"mid": 123, "name": "UP", "tag": "无损"}],
                    "futureSetting": 42
                }),
                &cache,
            )
            .unwrap();
        assert_eq!(result.settings.priority_ups.len(), 1);
        assert_eq!(result.settings.priority_ups[0].mid, 123);
        assert_eq!(
            result.settings.extra.get("futureSetting"),
            Some(&serde_json::json!(42))
        );

        // 非法数值形态返回 InvalidArgument，且不污染内存设置。
        let before = store.settings().clone();
        let err = store
            .patch_settings(serde_json::json!({"volume": "loud"}), &cache)
            .unwrap_err();
        assert!(matches!(err, CoreError::InvalidArgument(_)));
        assert_eq!(store.settings(), &before);
    }

    #[test]
    fn clean_all_track_names_updates_changed_tracks_and_persists() {
        let (_tmp, paths, _cache, mut store) = new_store("library-clean-names");
        let mut track1 = sample_track("tr_one");
        track1.title = "《晴天》- 周杰伦".to_string();
        track1.artist = "未知歌手".to_string();
        let mut track2 = sample_track("tr_two");
        track2.title = "夜曲".to_string();
        track2.artist = "周杰伦".to_string();
        let mut track3 = sample_track("tr_three");
        track3.title = "【Hi-Res无损】七里香".to_string();
        track3.artist = "周杰伦".to_string();
        let mut track4 = sample_track("tr_four");
        track4.title = "【歌名｜周杰伦】".to_string();
        track4.artist = "未知歌手".to_string();
        let mut track5 = sample_track("tr_five");
        track5.title = "《稻香》 — 周杰伦".to_string();
        track5.artist = "Unknown".to_string();
        let mut track6 = sample_track("tr_six");
        track6.title = String::new();
        track6.artist = "歌手".to_string();

        let document = LibraryDocument {
            tracks: vec![track1, track2, track3, track4, track5, track6],
            ..LibraryDocument::default()
        };
        let mut store2 = LibraryStore::new(paths.library_file.clone(), document);
        let changed = store2.try_clean_all_track_names().unwrap();
        assert_eq!(changed, 4);
        assert_eq!(store2.tracks()[0].title, "晴天");
        assert_eq!(store2.tracks()[0].artist, "周杰伦");
        assert_eq!(store2.tracks()[1].title, "夜曲");
        assert_eq!(store2.tracks()[1].artist, "周杰伦");
        assert_eq!(store2.tracks()[2].title, "七里香");
        assert_eq!(store2.tracks()[3].title, "【歌名｜周杰伦】");
        assert_eq!(store2.tracks()[3].artist, "周杰伦");
        assert_eq!(store2.tracks()[4].title, "稻香");
        assert_eq!(store2.tracks()[4].artist, "周杰伦");
        assert_eq!(store2.tracks()[5].title, "");
        assert_eq!(store2.tracks()[5].artist, "歌手");

        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(reloaded.tracks()[0].title, "晴天");
        assert_eq!(reloaded.tracks()[3].artist, "周杰伦");
        assert!(!paths.library_file.with_extension("tmp").exists());

        assert_eq!(store2.try_clean_all_track_names().unwrap(), 0);
        assert_eq!(store2.clean_all_track_names(), 0);

        // 再准备一份脏数据验证便捷方法的返回条数与落盘。
        let mut dirty = sample_track("tr_dirty");
        dirty.title = "[1080P] 夜曲".to_string();
        dirty.artist = "周杰伦".to_string();
        store.document_mut().tracks.push(dirty);
        assert_eq!(store.clean_all_track_names(), 1);
        assert_eq!(
            LibraryStore::load_strict(paths.library_file.clone())
                .unwrap()
                .tracks()
                .len(),
            1
        );
    }

    #[test]
    fn smart_clean_meta_matches_baseline_rules() {
        let cases: [(&str, &str, &str, &str); 18] = [
            ("《晴天》- 周杰伦", "未知歌手", "晴天", "周杰伦"),
            ("【Hi-Res无损】七里香", "周杰伦", "七里香", "周杰伦"),
            ("[1080P] 夜曲", "周杰伦", "夜曲", "周杰伦"),
            ("（无损音质）稻香", "周杰伦", "稻香", "周杰伦"),
            ("（Live版）夜曲", "周杰伦", "夜曲", "周杰伦"),
            ("[MV] 晴天", "周杰伦", "晴天", "周杰伦"),
            ("（hi-res live）晴天", "周杰伦", "晴天", "周杰伦"),
            ("【歌名｜周杰伦】", "未知歌手", "【歌名｜周杰伦】", "周杰伦"),
            ("【歌名|周杰伦】", "未知歌手", "【歌名|周杰伦】", "周杰伦"),
            ("【歌名｜无损】", "原唱", "【歌名｜无损】", "原唱"),
            (
                "【歌名｜Hi-Res】",
                "未知歌手",
                "【歌名｜Hi-Res】",
                "未知歌手",
            ),
            ("《七里香》｜周杰伦", "x", "七里香", "周杰伦"),
            ("  《稻香》 — 周杰伦  ", "", "稻香", "周杰伦"),
            ("《晴天》", "  周杰伦  ", "晴天", "周杰伦"),
            ("《晴天》- 周杰伦 其他", "", "晴天", "周杰伦"),
            ("-·《夜曲》·-", "周杰伦", "夜曲", "周杰伦"),
            ("", "", "", ""),
            ("  ", "  ", "", ""),
        ];

        for (title, artist, expected_title, expected_artist) in cases {
            assert_eq!(
                smart_clean_meta(title, artist),
                (expected_title.to_string(), expected_artist.to_string()),
                "输入 title={title:?}, artist={artist:?}"
            );
        }

        assert_eq!(
            smart_clean_meta("【无损】A【歌词】B", "歌手"),
            ("AB".to_string(), "歌手".to_string())
        );
        assert_eq!(
            smart_clean_meta(" - [1080P] 夜曲 - ", "周杰伦"),
            ("夜曲".to_string(), "周杰伦".to_string())
        );
        assert_eq!(
            smart_clean_meta("【Hi-Res】《七里香》-周杰伦", ""),
            ("七里香".to_string(), "周杰伦".to_string())
        );
    }

    #[test]
    fn enrich_track_reports_cache_state_and_cover_proxy() {
        let (tmp, paths, cache, store) = new_store("library-enrich");
        let local_file = paths.local_audio_dir.join("local.mp3");
        write_bytes(&local_file, 10);
        let outside_file = tmp.path().join("outside.mp3");
        write_bytes(&outside_file, 10);

        let mut bili = sample_track("tr_bili");
        bili.cache_key = Some("shared_key".to_string());
        write_bytes(&cache.audio_dir().join("shared_key.flac"), 5000);

        let enriched = store.enrich_track(&bili, &cache);
        assert!(enriched.cached);
        assert!(!enriched.caching);
        assert_eq!(enriched.cover_proxy, "/api/cover/tr_bili");
        // Deref 可直接访问 Track 字段。
        assert_eq!(enriched.title, "示例曲目");
        let value = serde_json::to_value(&enriched).unwrap();
        assert_eq!(value["cached"], true);
        assert_eq!(value["caching"], false);
        assert_eq!(value["coverProxy"], "/api/cover/tr_bili");
        assert_eq!(value["title"], "示例曲目");
        assert_eq!(value["sourceUrl"], bili.source_url);

        let with_flag = store.enrich_track_with_caching(&bili, &cache, true);
        assert!(with_flag.caching);
        assert!(with_flag.cached);

        let mut local = sample_track("tr_local");
        local.source = "local".to_string();
        local.local_path = Some(local_file.to_string_lossy().to_string());
        local.cover = String::new();
        let enriched_local = store.enrich_track(&local, &cache);
        assert!(enriched_local.cached);
        assert_eq!(enriched_local.cover_proxy, "");
        let value = serde_json::to_value(&enriched_local).unwrap();
        assert_eq!(value["coverProxy"], "");
        assert_eq!(value["local_path"], local_file.to_string_lossy().as_ref());

        // 越界本地路径不得误报为已缓存（CD-12）。
        let mut outside_local = local.clone();
        outside_local.id = "tr_local_outside".to_string();
        outside_local.local_path = Some(outside_file.to_string_lossy().to_string());
        assert!(!store.enrich_track(&outside_local, &cache).cached);

        let mut missing_local = local.clone();
        missing_local.id = "tr_local_missing".to_string();
        missing_local.local_path =
            Some(tmp.path().join("missing.mp3").to_string_lossy().to_string());
        assert!(!store.enrich_track(&missing_local, &cache).cached);

        let mut uncached_bili = sample_track("tr_uncached");
        uncached_bili.cache_key = None;
        assert!(!store.enrich_track(&uncached_bili, &cache).cached);

        // 批量展示接口与单条一致。
        let document = LibraryDocument {
            tracks: vec![bili, local],
            ..LibraryDocument::default()
        };
        let store = LibraryStore::new(tmp.path().join("enriched.json"), document);
        let list = store.enriched_tracks(&cache);
        assert_eq!(list.len(), 2);
        assert!(list.iter().all(|item| item.cached));
    }

    #[test]
    fn split_track_into_chapters_creates_playlist_and_trimmed_tracks() {
        let (tmp, _paths, _cache, mut store) = new_store("library-split");
        let mut original = sample_track("tr_mix");
        original.title = "很长很长的合集标题用于验证二十八字符截断以及章节拆分功能".to_string();
        original.bvid = "BV1xx411c7mD".to_string();
        original.cid = 555;
        original.cache_key = None;
        store.document_mut().tracks.push(original.clone());
        store.save().unwrap();

        let timeline = ChapterTimeline {
            cid: 555,
            total_duration: 400,
            chapters: vec![
                Chapter { start: 0.0, end: 100.0, title: "第一首".to_string() },
                Chapter { start: 100.0, end: 250.4, title: "第二首".to_string() },
                Chapter { start: 250.4, end: 250.4, title: "尾段".to_string() },
            ],
        };
        let result = store
            .split_track_into_chapters("tr_mix", &timeline)
            .unwrap();
        assert_eq!(result.count, 3);
        assert!(result.playlist.id.starts_with("pl_"));
        assert_eq!(result.playlist.name.chars().count(), 28);
        assert_eq!(
            result.playlist.track_ids,
            result
                .tracks
                .iter()
                .map(|track| track.id.clone())
                .collect::<Vec<_>>()
        );
        assert_eq!(result.tracks.len(), 3);

        let first = &result.tracks[0];
        assert_eq!(first.title, "第一首");
        assert_eq!(first.source, "bilibili");
        assert_eq!(first.bvid, "BV1xx411c7mD");
        assert_eq!(first.cid, 555);
        assert_eq!(first.artist, "示例歌手");
        assert_eq!(first.album, original.title);
        assert_eq!(first.duration, 100);
        assert_eq!(first.trim_start, 0.0);
        assert_eq!(first.trim_end, 100.0);
        assert_eq!(first.is_chapter, Some(true));
        assert_eq!(first.cache_key.as_deref(), Some("tr_mix"));
        assert_eq!(
            first.source_url,
            "https://www.bilibili.com/video/BV1xx411c7mD?t=0"
        );

        let second = &result.tracks[1];
        assert_eq!(second.trim_start, 100.0);
        assert_eq!(second.trim_end, 250.4);
        assert_eq!(second.duration, 150);
        assert_eq!(
            second.source_url,
            "https://www.bilibili.com/video/BV1xx411c7mD?t=100"
        );

        let third = &result.tracks[2];
        assert_eq!(third.trim_start, 250.4);
        assert_eq!(third.trim_end, 0.0);
        // BW-021: 末章时长为 (total_duration - start_s).max(1) = 400 - 250 = 150。
        assert_eq!(third.duration, 150);

        // 章节曲目位于列表头部且保持顺序，原曲目保留并共享 cacheKey。
        let all_ids: Vec<&str> = store.tracks().iter().map(|t| t.id.as_str()).collect();
        assert_eq!(all_ids[0], first.id);
        assert_eq!(all_ids[1], second.id);
        assert_eq!(all_ids[2], third.id);
        assert_eq!(all_ids[3], "tr_mix");
        assert_eq!(
            store.get_track("tr_mix").unwrap().cache_key.as_deref(),
            Some("tr_mix")
        );
        assert_eq!(store.playlists().len(), 1);
        assert_eq!(store.playlists()[0].name, result.playlist.name);

        // 落盘后可重新解析。
        let raw = fs::read_to_string(store.library_file()).unwrap();
        let disk = parse_library_json(&raw).unwrap();
        assert_eq!(disk.tracks.len(), 4);
        assert_eq!(disk.playlists.len(), 1);

        // 缺失曲目、非 B 站曲目与章节不足均报参数/资源错误。
        assert!(matches!(
            store.split_track_into_chapters("tr_missing", &timeline),
            Err(CoreError::NotFound(_))
        ));
        let mut local = sample_track("tr_local_chapter");
        local.source = "local".to_string();
        store.document_mut().tracks.push(local);
        assert!(matches!(
            store.split_track_into_chapters("tr_local_chapter", &timeline),
            Err(CoreError::InvalidArgument(_))
        ));
        let single = ChapterTimeline {
            cid: 555,
            total_duration: 100,
            chapters: vec![Chapter { start: 0.0, end: 100.0, title: "仅一章".to_string() }],
        };
        assert!(matches!(
            store.split_track_into_chapters("tr_mix", &single),
            Err(CoreError::InvalidArgument(_))
        ));
        // 使用并让 tmp 参与生命周期，避免未使用告警。
        assert!(tmp.path().exists());
    }

    #[test]
    fn corrupt_library_creates_backup_stays_clean_and_save_if_dirty_does_not_overwrite() {
        let tmp = TempDir::new("library-corrupt-backup");
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        let corrupt_content = "{broken json with user tracks";
        fs::write(&paths.library_file, corrupt_content).unwrap();

        let mut store = LibraryStore::load_or_init(paths.library_file.clone()).unwrap();
        assert!(store.is_degraded_from_corrupt());
        assert!(!store.is_dirty());
        let backup = store
            .corrupt_backup_path()
            .expect("损坏加载必须生成 .corrupt.* 备份")
            .to_path_buf();
        let backup_name = backup.file_name().unwrap().to_str().unwrap();
        assert!(
            backup_name.starts_with("library.json.corrupt."),
            "备份文件名格式不符合预期：{backup_name}"
        );
        assert_eq!(fs::read_to_string(&backup).unwrap(), corrupt_content);

        // 未发生任何写修改时，save_if_dirty() 不得落盘，原损坏文件完好无损。
        assert!(!store.save_if_dirty().unwrap());
        assert_eq!(
            fs::read_to_string(&paths.library_file).unwrap(),
            corrupt_content
        );

        // 非 UTF-8 损坏文件（触发非 NotFound I/O InvalidData 错误）同样触发备份且不覆盖原文件。
        let bad_utf8_file = paths.data_dir.join("bad_utf8_library.json");
        let bad_bytes = vec![0xFFu8, 0xFE, 0x00, 0x80];
        fs::write(&bad_utf8_file, &bad_bytes).unwrap();
        let bad_store = LibraryStore::load_or_init(bad_utf8_file.clone()).unwrap();
        assert!(bad_store.is_degraded_from_corrupt());
        assert!(!bad_store.is_dirty());
        let utf8_backup = bad_store.corrupt_backup_path().expect("应备份非 UTF-8 损坏文件");
        assert_eq!(fs::read(utf8_backup).unwrap(), bad_bytes);
        assert!(!bad_store.save_if_dirty().unwrap());
        assert_eq!(fs::read(&bad_utf8_file).unwrap(), bad_bytes);

        // 损坏降级只读保护期（CD-05）：即使通过 document_mut 置脏，save() 拒绝覆写且 save_if_dirty() 跳过落盘。
        store.document_mut().tracks.push(sample_track("tr_after_fix"));
        assert!(store.is_dirty());
        assert!(matches!(store.save(), Err(CoreError::InvalidArgument(_))));
        assert!(!store.save_if_dirty().unwrap());
        assert_eq!(
            fs::read_to_string(&paths.library_file).unwrap(),
            corrupt_content
        );

        // 显式确认重建解锁后才原子落盘，并清除降级与脏标记。
        store.acknowledge_corrupt_reset().unwrap();
        assert!(!store.is_dirty());
        assert!(!store.is_degraded_from_corrupt());
        // 二次调用 save_if_dirty() 不再重复写盘。
        assert!(!store.save_if_dirty().unwrap());
        let disk = read_json(&paths.library_file);
        assert_eq!(disk["tracks"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn delete_track_preserves_shared_chapter_cache_until_last_track_deleted() {
        let (_tmp, _paths, cache, mut store) = new_store("library-chapter-delete-cache");
        let original = sample_track("tr_album_mix");
        store.document_mut().tracks.push(original);
        store.save().unwrap();

        let timeline = ChapterTimeline {
            cid: 555,
            total_duration: 300,
            chapters: vec![
                Chapter {
                    start: 0.0,
                    end: 150.0,
                    title: "第一章".to_string(),
                },
                Chapter {
                    start: 150.0,
                    end: 300.0,
                    title: "第二章".to_string(),
                },
            ],
        };
        let split = store
            .split_track_into_chapters("tr_album_mix", &timeline)
            .unwrap();
        let ch1_id = split.tracks[0].id.clone();
        let ch2_id = split.tracks[1].id.clone();
        assert_eq!(split.tracks[0].effective_cache_key(), "tr_album_mix");

        // 写入共享音频缓存（按原曲 id / cacheKey 命名）。
        let shared_audio = cache.audio_dir().join("tr_album_mix.m4a");
        write_bytes(&shared_audio, 8192);

        // 删第 1 章：仍有原曲与第 2 章引用，共享音频缓存必须保留。
        store.delete_track(&ch1_id, &cache).unwrap();
        assert!(shared_audio.exists(), "删单章不得破坏兄弟章节的共享缓存");

        // 删原曲：仍有第 2 章通过 cacheKey 引用，共享音频缓存仍必须保留。
        store.delete_track("tr_album_mix", &cache).unwrap();
        assert!(shared_audio.exists(), "删原曲后仍有章节引用，共享缓存必须保留");

        // 删最后 1 章：无任何引用，共享音频缓存彻底清理。
        let stats = store.delete_track(&ch2_id, &cache).unwrap();
        assert!(!shared_audio.exists(), "删除最后一章后应清理共享缓存");
        assert_eq!(stats.cached_count, 0);
    }

    #[test]
    fn settings_play_mode_keeps_sequence_default_and_accepts_four_state_modes() {
        let (_tmp, paths, cache, mut store) = new_store("library-settings-playmode");
        assert_eq!(Settings::default().play_mode, "sequence");
        assert_eq!(store.settings().play_mode, "sequence");

        for (input, expected) in [
            ("list_loop", "list_loop"),
            ("shuffle", "shuffle"),
            ("single", "single"),
            ("order_once", "order_once"),
            ("sequence", "list_loop"),
        ] {
            let result = store
                .patch_settings(serde_json::json!({ "playMode": input }), &cache)
                .unwrap();
            assert_eq!(result.settings.play_mode, expected);
            assert_eq!(store.settings_view().play_mode, expected);

            let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
            assert_eq!(reloaded.settings().play_mode, expected);
        }

        // 非法播放模式返回参数错误（CD-12）。
        assert!(matches!(
            store.patch_settings(serde_json::json!({ "playMode": "bogus_mode" }), &cache),
            Err(CoreError::InvalidArgument(_))
        ));
    }

    #[test]
    fn playlist_default_play_mode_set_normalize_clear_reject_and_round_trip() {
        let (_tmp, paths, _cache, mut store) = new_store("library-playlist-default-mode");
        let created = store.create_playlist("助眠歌单").unwrap();
        let pid = created.id.clone();

        // 默认歌单不写入 defaultPlayMode，保持干净的 v1 JSON。
        assert_eq!(created.default_play_mode(), None);
        assert!(!created.extra.contains_key(PLAYLIST_DEFAULT_PLAY_MODE_KEY));
        let disk_initial = read_json(&paths.library_file);
        assert!(disk_initial["playlists"][0].get("defaultPlayMode").is_none());

        // 合法 4 态设置与持久化往返。
        for mode in ["list_loop", "shuffle", "single", "order_once"] {
            let updated = store
                .patch_playlist(&pid, serde_json::json!({ "defaultPlayMode": mode }))
                .unwrap();
            assert_eq!(updated.default_play_mode(), Some(mode));
            assert_eq!(
                updated.extra.get(PLAYLIST_DEFAULT_PLAY_MODE_KEY),
                Some(&serde_json::json!(mode))
            );
            let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
            assert_eq!(
                reloaded.get_playlist(&pid).unwrap().default_play_mode(),
                Some(mode)
            );
            let disk = read_json(&paths.library_file);
            assert_eq!(disk["playlists"][0]["defaultPlayMode"], mode);
        }

        // 旧值 "sequence" 归一化为 "list_loop"。
        let normalized = store
            .update_playlist(
                &pid,
                &PlaylistPatch {
                    default_play_mode: Some(Some("sequence".to_string())),
                    ..PlaylistPatch::default()
                },
            )
            .unwrap();
        assert_eq!(normalized.default_play_mode(), Some("list_loop"));
        assert_eq!(
            read_json(&paths.library_file)["playlists"][0]["defaultPlayMode"],
            "list_loop"
        );

        // 未携带 defaultPlayMode 的普通更新不覆盖既有模式。
        let renamed = store
            .patch_playlist(
                &pid,
                serde_json::json!({ "name": "睡前纯音乐", "addTrackId": "tr_001" }),
            )
            .unwrap();
        assert_eq!(renamed.name, "睡前纯音乐");
        assert_eq!(renamed.track_ids, vec!["tr_001".to_string()]);
        assert_eq!(renamed.default_play_mode(), Some("list_loop"));

        // 非法模式字符串或非字符串类型返回 InvalidArgument，且不破坏既有状态。
        let err_str = store
            .patch_playlist(
                &pid,
                serde_json::json!({ "name": "不应生效", "defaultPlayMode": "random_invalid" }),
            )
            .unwrap_err();
        assert!(matches!(err_str, CoreError::InvalidArgument(_)));
        let err_type = store
            .patch_playlist(&pid, serde_json::json!({ "defaultPlayMode": 42 }))
            .unwrap_err();
        assert!(matches!(err_type, CoreError::InvalidArgument(_)));
        let current = store.get_playlist(&pid).unwrap();
        assert_eq!(current.name, "睡前纯音乐");
        assert_eq!(current.default_play_mode(), Some("list_loop"));

        // 通过 ""、"follow_global"、null 均可清除，且从 extra 与磁盘 JSON 中彻底移除键。
        for clear_val in [
            serde_json::json!(""),
            serde_json::json!("follow_global"),
            serde_json::Value::Null,
        ] {
            store
                .patch_playlist(&pid, serde_json::json!({ "defaultPlayMode": "shuffle" }))
                .unwrap();
            assert_eq!(
                store.get_playlist(&pid).unwrap().default_play_mode(),
                Some("shuffle")
            );

            let cleared = store
                .patch_playlist(&pid, serde_json::json!({ "defaultPlayMode": clear_val }))
                .unwrap();
            assert_eq!(cleared.default_play_mode(), None);
            assert!(!cleared.extra.contains_key(PLAYLIST_DEFAULT_PLAY_MODE_KEY));

            let disk = read_json(&paths.library_file);
            assert!(
                disk["playlists"][0].get("defaultPlayMode").is_none(),
                "清除后磁盘 v1 JSON 不应残留 defaultPlayMode 键"
            );
            let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
            assert_eq!(reloaded.get_playlist(&pid).unwrap().default_play_mode(), None);
        }

        // 手工写入旧值 "sequence" 的 library.json 在读取时自动归一化为 "list_loop"。
        let mut disk = read_json(&paths.library_file);
        disk["playlists"][0]["defaultPlayMode"] = serde_json::json!("sequence");
        fs::write(
            &paths.library_file,
            serde_json::to_string_pretty(&disk).unwrap(),
        )
        .unwrap();
        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert_eq!(
            reloaded.get_playlist(&pid).unwrap().default_play_mode(),
            Some("list_loop")
        );
    }

    #[test]
    fn cd12_volume_clamp_empty_add_track_reject_and_strip_plaintext_credentials() {
        let (_tmp, paths, cache, mut store) = new_store("library-cd12");
        store.set_strip_plaintext_credentials(true);

        // volume 越界值被钳位至 0.0..=1.0（CD-17(d)）。
        let high = store
            .patch_settings(serde_json::json!({"volume": 5.0}), &cache)
            .unwrap();
        assert_eq!(high.settings.volume, 1.0);
        let low = store
            .patch_settings(serde_json::json!({"volume": -2.5}), &cache)
            .unwrap();
        assert_eq!(low.settings.volume, 0.0);

        // 启用 strip_plaintext_credentials 后，即使直接 patch sessdata/biliJct 也不会落盘明文（CD-12）。
        store
            .patch_settings(
                serde_json::json!({
                    "sessdata": "placeholder-must-not-write",
                    "biliJct": "placeholder-jct-must-not-write",
                    "priorityUps": []
                }),
                &cache,
            )
            .unwrap();
        let disk_raw = fs::read_to_string(&paths.library_file).unwrap();
        assert!(!disk_raw.contains("placeholder-must-not-write"));
        assert!(!disk_raw.contains("placeholder-jct-must-not-write"));
        let disk = read_json(&paths.library_file);
        assert_eq!(disk["settings"]["sessdata"], "");
        assert_eq!(disk["settings"]["biliJct"], "");
        assert_eq!(disk["settings"]["priorityUps"], serde_json::json!([]));

        // 空 priorityUps 重新加载后不复活默认 UP。
        let reloaded = LibraryStore::load_strict(paths.library_file.clone()).unwrap();
        assert!(reloaded.settings().priority_ups.is_empty());

        // 空 add_track_id 必须被拒绝（CD-12）。
        let pl = store.create_playlist("测试歌单").unwrap();
        assert!(matches!(
            store.patch_playlist(&pl.id, serde_json::json!({"addTrackId": "   "})),
            Err(CoreError::InvalidArgument(_))
        ));
    }

    #[test]
    fn bw003_all_eight_mutators_rollback_document_and_dirty_flag_on_save_failure() {
        let tmp = TempDir::new("library-bw003-rollback");
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        let cache = CacheManager::from_paths(&paths);

        // 1. 损坏只读态下：全部 8 个写方法均提前拒绝且绝不污染内存 document 与 dirty 标志。
        fs::write(&paths.library_file, "{corrupt json").unwrap();
        let mut corrupt_store = LibraryStore::load_or_init(paths.library_file.clone()).unwrap();
        assert!(corrupt_store.is_degraded_from_corrupt());
        let seed_track = Track {
            id: "tr_seed".to_string(),
            title: "【无损】晴天".to_string(),
            ..sample_track("tr_seed")
        };
        let seed_pl = Playlist {
            id: "pl_seed".to_string(),
            name: "原歌单".to_string(),
            track_ids: vec!["tr_seed".to_string()],
            created_at: 1,
            extra: BTreeMap::new(),
        };
        corrupt_store.document.tracks.push(seed_track);
        corrupt_store.document.playlists.push(seed_pl);
        corrupt_store.set_dirty(false);
        let expected_doc = corrupt_store.document().clone();

        let item = TrackImportItem {
            bvid: "BV1NEW0000001".to_string(),
            cid: 111,
            title: "新曲".to_string(),
            ..TrackImportItem::default()
        };
        let timeline = ChapterTimeline {
            cid: 12345,
            total_duration: 300,
            chapters: vec![
                Chapter { start: 0.0, end: 100.0, title: "A".to_string() },
                Chapter { start: 100.0, end: 300.0, title: "B".to_string() },
            ],
        };

        assert!(corrupt_store
            .import_tracks(std::slice::from_ref(&item), None, Some("新单"))
            .is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        assert!(corrupt_store.patch_track("tr_seed", serde_json::json!({"title": "改坏"})).is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        assert!(corrupt_store.delete_track("tr_seed", &cache).is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        assert!(corrupt_store.split_track_into_chapters("tr_seed", &timeline).is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        assert!(corrupt_store.create_playlist("幽灵歌单").is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        assert!(corrupt_store.update_playlist("pl_seed", &PlaylistPatch { name: Some("改名".to_string()), ..PlaylistPatch::default() }).is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        assert!(corrupt_store.delete_playlist("pl_seed").is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        assert!(corrupt_store.try_clean_all_track_names().is_err());
        assert_eq!(corrupt_store.document(), &expected_doc);
        assert!(!corrupt_store.is_dirty());

        // 2. 磁盘保存 I/O 失败（library_file 指向已有目录，replace_file_atomic 必然报错）：同样严格回滚。
        let dir_as_file = tmp.path().join("unwritable_dir_as_file");
        fs::create_dir_all(&dir_as_file).unwrap();
        let mut io_fail_store = LibraryStore::new(dir_as_file, expected_doc.clone());
        assert!(!io_fail_store.is_dirty());
        assert!(io_fail_store.import_tracks(&[item], None, None).is_err());
        assert_eq!(io_fail_store.document(), &expected_doc);
        assert!(!io_fail_store.is_dirty());
        assert!(io_fail_store.delete_track("tr_seed", &cache).is_err());
        assert_eq!(io_fail_store.document(), &expected_doc);
        assert!(!io_fail_store.is_dirty());
        assert!(io_fail_store.try_clean_all_track_names().is_err());
        assert_eq!(io_fail_store.document(), &expected_doc);
        assert!(!io_fail_store.is_dirty());
    }

    #[test]
    fn bw019_export_and_import_sanitized_library_supports_replace_merge_dead_local_and_orphans() {
        let (_tmp, paths, cache, mut store) = new_store("library-bw019-backup");
        store.set_strip_plaintext_credentials(true);

        // 准备两个受管本地文件：一个存活，一个将成为孤儿。
        let alive_local = paths.local_audio_dir.join("alive.mp3");
        let orphan_local = paths.local_audio_dir.join("orphan.mp3");
        write_bytes(&alive_local, 64);
        write_bytes(&orphan_local, 64);

        // 当前设备设置登录信息与已有曲目。
        store.document_mut().settings.user = Some(serde_json::json!({"mid": 999, "uname": "当前设备"}));
        store.document_mut().settings.dede_user_id = "999".to_string();
        store.document_mut().settings.sessdata = "secret-must-strip".to_string();
        store.document_mut().tracks.push(sample_track("tr_existing"));
        store.save().unwrap();

        let exported = store.export_sanitized_library().unwrap();
        assert!(!exported.contains("secret-must-strip"));
        assert!(!exported.contains("当前设备"));

        // 构造含死本地曲目、合法本地曲目、显式空 priorityUps: [] 与残留凭据的外部备份。
        let backup = serde_json::json!({
            "version": 1,
            "tracks": [
                {
                    "id": "tr_bili_imp",
                    "source": "bilibili",
                    "bvid": "BV1IMP000001",
                    "cid": 2001,
                    "page": 1,
                    "title": "导入B站歌",
                    "artist": "歌手"
                },
                {
                    "id": "tr_local_alive",
                    "source": "local",
                    "title": "存活本地歌",
                    "artist": "本地",
                    "local_path": alive_local.to_string_lossy()
                },
                {
                    "id": "tr_local_dead",
                    "source": "local",
                    "title": "死本地歌",
                    "artist": "本地",
                    "local_path": paths.local_audio_dir.join("missing.mp3").to_string_lossy()
                }
            ],
            "playlists": [
                {
                    "id": "pl_imp",
                    "name": "导入歌单",
                    "trackIds": ["tr_bili_imp", "tr_local_alive", "tr_local_dead"],
                    "createdAt": 100
                }
            ],
            "settings": {
                "sessdata": "leaked-cookie",
                "biliJct": "leaked-jct",
                "priorityUps": []
            }
        })
        .to_string();

        // 1. Replace 模式：过滤死本地曲目、保留显式空 priorityUps: []、保留本机 user/uid、清理孤儿 orphan.mp3。
        let rep = store
            .import_sanitized_library(&backup, LibraryImportMode::Replace, &cache)
            .unwrap();
        assert_eq!(rep.mode, "replace");
        assert_eq!(rep.imported_tracks, 2);
        assert_eq!(rep.skipped_dead_local_tracks, 1);
        assert_eq!(rep.cleaned_orphan_local_files, 1);
        assert!(alive_local.exists(), "被引用的本地音频必须保留");
        assert!(!orphan_local.exists(), "孤儿本地音频应安全清理");
        assert!(store.settings().priority_ups.is_empty(), "显式空 priorityUps 必须尊重 CD-12");
        assert_eq!(store.settings().dede_user_id, "999");
        assert!(store.settings().user.is_some());
        assert!(store.settings().sessdata.is_empty());
        assert_eq!(
            store.get_playlist("pl_imp").unwrap().track_ids,
            vec!["tr_bili_imp".to_string(), "tr_local_alive".to_string()]
        );

        // 2. Merge 模式：新增曲目合并入库，不删既有曲目。
        let delta = serde_json::json!({
            "version": 1,
            "tracks": [
                {
                    "id": "tr_bili_imp",
                    "source": "bilibili",
                    "bvid": "BV1IMP000001",
                    "cid": 2001,
                    "page": 1,
                    "title": "重复B站歌",
                    "artist": "歌手"
                },
                {
                    "id": "tr_bili_new2",
                    "source": "bilibili",
                    "bvid": "BV1IMP000002",
                    "cid": 2002,
                    "page": 1,
                    "title": "新增合并歌",
                    "artist": "歌手2"
                }
            ],
            "playlists": [
                {
                    "id": "pl_imp",
                    "name": "导入歌单",
                    "trackIds": ["tr_bili_new2"],
                    "createdAt": 101
                }
            ],
            "settings": { "priorityUps": [] }
        })
        .to_string();
        let merge_rep = store
            .import_sanitized_library(&delta, LibraryImportMode::Merge, &cache)
            .unwrap();
        assert_eq!(merge_rep.mode, "merge");
        assert_eq!(merge_rep.imported_tracks, 1);
        assert_eq!(store.tracks().len(), 3);
        assert!(store
            .get_playlist("pl_imp")
            .unwrap()
            .track_ids
            .contains(&"tr_bili_new2".to_string()));
    }

    #[test]
    fn bw021_bw054_chapter_dedup_d05_page_update_patch_validation_and_playlist_check() {
        let (_tmp, _paths, _cache, mut store) = new_store("library-bw021-bw054");

        // BW-054: 无效 playlist_id 必须报 NotFound。
        let item = TrackImportItem {
            bvid: "BV1VAL0000001".to_string(),
            cid: 500,
            page: 1,
            title: "校验曲目".to_string(),
            ..TrackImportItem::default()
        };
        assert!(matches!(
            store.import_tracks(std::slice::from_ref(&item), Some("pl_nonexistent"), None),
            Err(CoreError::NotFound(_))
        ));

        let imported = store.import_tracks(&[item], None, None).unwrap();
        let tid = imported.added[0].id.clone();

        // BW-021: D-05 单曲补挂 collectionId 时同步更新 page。
        let col_item = TrackImportItem {
            bvid: "BV1VAL0000001".to_string(),
            cid: 500,
            page: 7,
            collection_id: Some("bili_season_77".to_string()),
            collection_title: Some("合集77".to_string()),
            ..TrackImportItem::default()
        };
        let upgraded = store.import_tracks(&[col_item], None, None).unwrap();
        assert_eq!(upgraded.added[0].page, 7);

        // BW-054: patch_track 拒绝负值与无效裁剪区间。
        assert!(store.patch_track(&tid, serde_json::json!({"trimStart": -1.0})).is_err());
        assert!(store.patch_track(&tid, serde_json::json!({"trimStart": 10.0, "trimEnd": 10.2})).is_err());
        assert!(store.patch_track(&tid, serde_json::json!({"duration": -5})).is_err());
        assert!(store.patch_track(&tid, serde_json::json!({"playCount": -1})).is_err());
        assert!(store.patch_track(&tid, serde_json::json!({"trimStart": 10.0, "trimEnd": 0.0})).is_ok());

        // BW-021: 重复拆分同一曲目不得生成重复章节曲目。
        let timeline = ChapterTimeline {
            cid: 500,
            total_duration: 240,
            chapters: vec![
                Chapter { start: 0.0, end: 120.0, title: "第一章".to_string() },
                Chapter { start: 120.0, end: 120.0, title: "第二章".to_string() },
            ],
        };
        let first_split = store.split_track_into_chapters(&tid, &timeline).unwrap();
        assert_eq!(first_split.tracks[1].duration, 120);
        let count_after_first = store.tracks().len();
        let second_split = store.split_track_into_chapters(&tid, &timeline).unwrap();
        assert_eq!(store.tracks().len(), count_after_first, "重复拆章不得新增重复曲目");
        assert_eq!(second_split.tracks[0].id, first_split.tracks[0].id);
    }
}
