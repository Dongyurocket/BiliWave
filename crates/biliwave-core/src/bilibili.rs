//! B 站协议解析、媒体流解析、认证、搜索/推荐/收藏夹与拆章核心。
//!
//! 纯解析函数无网络依赖；网络访问由 [`BiliClient`] 封装，
//! 支持自定义 [`BiliEndpoints`] 指向本地回环桩，实现 100% 离线测试。

use std::collections::BTreeMap;
use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::util::{json_to_f64, json_to_i64, json_truthy};

mod client;

pub use client::{
    build_default_http_client, build_request_headers, clear_login_settings, render_qr_svg,
    BiliClient, BiliCookieLogin, BiliEndpoints, BiliHeaders, BiliUserProfile, BuvidCache,
    QrLoginPoll, QrLoginResponse, SpaceVideosQuery, BILI_ACCEPT, BILI_ACCEPT_LANGUAGE,
    BILI_ORIGIN, BILI_REFERER, BILI_USER_AGENT,
};

/// B 站 DASH 音频清晰度默认优先顺序（Hi-Res FLAC / 192k AAC / 132k AAC / 64k AAC / Dolby E-AC-3，`D-05`）。
pub const AUDIO_QUALITY_PRIORITY: [i64; 5] = [30251, 30280, 30232, 30216, 30250];

/// `accept_quality` 清晰度标签与会员标记映射。
pub const QN_LABEL_MAP: &[(i64, &str, bool)] = &[
    (127, "8K 超高清", true),
    (126, "杜比视界", true),
    (125, "HDR 真彩", true),
    (120, "超清 4K", true),
    (116, "1080P 60帧", true),
    (112, "1080P 高码率", true),
    (80, "1080P 高清", false),
    (64, "720P 准高清", false),
    (32, "480P 标清", false),
    (16, "360P 流畅", false),
];

/// 查询清晰度标签；未知 qn 返回 `None`。
pub fn qn_label(qn: i64) -> Option<(&'static str, bool)> {
    QN_LABEL_MAP
        .iter()
        .find(|(candidate, _, _)| *candidate == qn)
        .map(|(_, label, vip)| (*label, *vip))
}

/// 清晰度选项条目（对齐基线 `qualities` 数组元素）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct QualityOption {
    /// 清晰度编号。
    pub qn: i64,
    /// 展示标签。
    pub label: String,
    /// 是否需要大会员。
    pub vip: bool,
}

/// 解析后的音频流信息（字段与基线 DASH 解析结果对齐）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioStreamInfo {
    /// 音频流主直链。
    pub url: String,
    /// 备用 CDN 音频流直链（主链遇 403/5xx 时降级切换）。
    #[serde(rename = "backupUrls", default, skip_serializing_if = "Vec::is_empty")]
    pub backup_urls: Vec<String>,
    /// 当前音质标签（如 `Hi-Res FLAC · 300k`）。
    pub quality: String,
    /// 码率（kbps）。
    pub bitrate: i64,
    /// 建议缓存扩展名（`.hires.m4a` / `.m4a` 等）。
    pub ext: String,
    /// MIME 类型。
    pub mime: String,
    /// 选中音频流的编码标识（如 `mp4a.40.2`、`fLaC`、`ec-3`）。
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub codecs: String,
    /// 可选清晰度列表。
    pub qualities: Vec<QualityOption>,
    /// 当前清晰度编号。
    #[serde(rename = "activeQn")]
    pub active_qn: i64,
    /// 响应中是否存在 Hi-Res FLAC 流。
    #[serde(rename = "hasFlac")]
    pub has_flac: bool,
    /// 是否为 B 站付费/大会员/充电试看片段（禁止写入永久离线缓存与流地址缓存）。
    #[serde(rename = "isPreview", default)]
    pub is_preview: bool,
    /// B 站 playurl 返回的流实际毫秒时长（`data.timelength`）。
    #[serde(
        rename = "timelengthMs",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub timelength_ms: Option<i64>,
    /// 音频流直链过期时间戳（Unix 秒，优先解析 CDN `deadline=` 参数，回退 `fetched_at + TTL`）。
    #[serde(rename = "expiresAtEpochSec", default)]
    pub expires_at_epoch_sec: i64,
}

impl AudioStreamInfo {
    /// 返回去重后的完整候选流地址列表（主链在前，备用链依次在后）。
    pub fn candidate_urls(&self) -> Vec<&str> {
        let mut urls = Vec::with_capacity(1 + self.backup_urls.len());
        if !self.url.is_empty() {
            urls.push(self.url.as_str());
        }
        for backup in &self.backup_urls {
            if !backup.is_empty() && !urls.contains(&backup.as_str()) {
                urls.push(backup.as_str());
            }
        }
        urls
    }
}

/// 解析后的视频流信息。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct VideoStreamInfo {
    /// 视频流主直链。
    pub url: String,
    /// 备用 CDN 视频流直链（主链遇 403/5xx 时降级切换）。
    #[serde(rename = "backupUrls", default, skip_serializing_if = "Vec::is_empty")]
    pub backup_urls: Vec<String>,
    /// 选中的清晰度编号。
    pub qn: i64,
    /// 选中流的编码标识（如 `avc1.640032`）。
    pub codecs: String,
    /// 是否为 B 站付费/大会员/充电试看片段。
    #[serde(rename = "isPreview", default)]
    pub is_preview: bool,
    /// B 站 playurl 返回的流实际毫秒时长（`data.timelength`）。
    #[serde(
        rename = "timelengthMs",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub timelength_ms: Option<i64>,
}

impl VideoStreamInfo {
    /// 返回去重后的完整候选流地址列表（主链在前，备用链依次在后）。
    pub fn candidate_urls(&self) -> Vec<&str> {
        let mut urls = Vec::with_capacity(1 + self.backup_urls.len());
        if !self.url.is_empty() {
            urls.push(self.url.as_str());
        }
        for backup in &self.backup_urls {
            if !backup.is_empty() && !urls.contains(&backup.as_str()) {
                urls.push(backup.as_str());
            }
        }
        urls
    }
}

/// `extract_bvid_and_page` 的结构化结果。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ParsedVideoRef {
    /// 识别到的 BV 号。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub bvid: Option<String>,
    /// 识别到的 av 号。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub aid: Option<i64>,
    /// 非 B 站泛 URL。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    /// 分 P 序号（`?p=` 参数）。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub page: Option<i64>,
}

/// 解析 `/api/resolve` 返回的单个分 P 条目。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResolvedItem {
    /// 来源，固定为 `bilibili`。
    pub source: String,
    /// BV 号。
    pub bvid: String,
    /// cid。
    pub cid: i64,
    /// 分 P 序号。
    pub page: i64,
    /// 标题。
    pub title: String,
    /// UP 主。
    pub artist: String,
    /// 多 P 视频的合集标题（单 P 不输出该字段）。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub album: Option<String>,
    /// 封面地址。
    pub cover: String,
    /// 时长（秒）。
    pub duration: i64,
    /// 来源链接。
    #[serde(rename = "sourceUrl")]
    pub source_url: String,
    /// 可选跨 BV 合集归组 ID（如 `bili_season_12345`）。
    #[serde(
        rename = "collectionId",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub collection_id: Option<String>,
    /// 可选跨 BV 合集标题。
    #[serde(
        rename = "collectionTitle",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub collection_title: Option<String>,
}

/// 视频所属的跨 BV 合集（`ugc_season`）信息。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResolvedSeason {
    /// 合集 `season_id`。
    #[serde(rename = "seasonId")]
    pub season_id: i64,
    /// 曲库合集归组键（`bili_season_<season_id>`）。
    #[serde(rename = "collectionId")]
    pub collection_id: String,
    /// 合集标题。
    pub title: String,
    /// UP 主名称。
    pub artist: String,
    /// 合集封面。
    pub cover: String,
    /// 合集内全部视频条目。
    pub items: Vec<ResolvedItem>,
}

/// `/api/resolve` 的解析结果。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResolveResult {
    /// 主标题。
    pub title: String,
    /// UP 主。
    pub artist: String,
    /// 封面地址。
    pub cover: String,
    /// 是否多 P 或多曲合集/批量结果。
    #[serde(rename = "isMultiPart")]
    pub is_multi_part: bool,
    /// 分 P 或合集条目列表。
    pub items: Vec<ResolvedItem>,
    /// 可选合集归组标识（直接解析合集/收藏夹/系列链接时填充）。
    #[serde(
        rename = "collectionId",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub collection_id: Option<String>,
    /// 可选集合来源类型：`season` / `fav` / `series` / `batch`。
    #[serde(
        rename = "collectionKind",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub collection_kind: Option<String>,
    /// 单视频所属的 `ugc_season` 合集（供前端一键切换为整套合集导入）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub season: Option<ResolvedSeason>,
    /// 合集/批量解析是否发生分页截断或部分失败。
    #[serde(default, skip_serializing_if = "is_false")]
    pub truncated: bool,
}

/// 搜索/推荐/UP/收藏夹通用的视频卡片条目。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BiliVideoItem {
    /// 来源，固定为 `bilibili`。
    pub source: String,
    /// BV 号。
    pub bvid: String,
    /// cid（搜索与推荐卡片通常为 0，导入时再解析）。
    pub cid: i64,
    /// 分 P 序号。
    pub page: i64,
    /// 标题。
    pub title: String,
    /// UP 主/歌手。
    pub artist: String,
    /// 封面地址。
    pub cover: String,
    /// 时长（秒）。
    pub duration: i64,
    /// 播放量（仅部分接口返回）。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub views: Option<i64>,
    /// UP 主 mid（仅 UP 聚合接口返回）。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mid: Option<i64>,
    /// 是否来自优先 UP（搜索/推荐聚合标记）。
    #[serde(rename = "isPriority", skip_serializing_if = "Option::is_none")]
    pub is_priority: Option<bool>,
    /// 来源页面链接。
    #[serde(rename = "sourceUrl")]
    pub source_url: String,
}

/// `/api/search` 响应。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SearchResult {
    /// 清洗后的搜索关键词。
    pub query: String,
    /// 页码。
    pub page: i64,
    /// 规范化后的排序方式。
    pub order: String,
    /// 合并后的结果列表。
    pub items: Vec<BiliVideoItem>,
}

/// `/api/recommend` 响应。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecommendResult {
    /// 请求的原始 mode 字符串。
    pub mode: String,
    /// 页码。
    pub page: i64,
    /// 是否已携带登录 Cookie。
    #[serde(rename = "loggedIn")]
    pub logged_in: bool,
    /// 推荐条目（最多 18 条）。
    pub items: Vec<BiliVideoItem>,
}

fn is_false(flag: &bool) -> bool {
    !*flag
}

/// 收藏夹 / 订阅合集目录条目。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FavFolder {
    /// 收藏夹 `media_id` 或订阅合集 `season_id`。
    pub id: i64,
    /// 收藏夹或合集标题。
    pub title: String,
    /// 条目数量。
    pub count: i64,
    /// 目录类型：`season`（我追的合集） / `collected_folder`（我追的他人收藏夹）；
    /// 自建收藏夹保持 `None` 以兼容既有冻结响应快照。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub kind: Option<String>,
    /// 创建者 UP 主昵称（订阅列表展示用）。
    #[serde(
        rename = "upperName",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub upper_name: Option<String>,
    /// 创建者 UP 主 `mid`（订阅合集回退拉取用）。
    #[serde(
        rename = "upperMid",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub upper_mid: Option<i64>,
    /// 可选封面图地址。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cover: Option<String>,
    /// 是否已失效（如「该合集已失效」）。
    #[serde(default, skip_serializing_if = "is_false")]
    pub invalid: bool,
}

/// B 站合集 / 收藏夹 / 系列链接类型。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum CollectionLinkKind {
    /// UP 主视频合集（`ugc_season` / `ctype=21` / `collectiondetail` / `lists?type=season`）。
    Season,
    /// 收藏夹（`favlist?fid=...` / `medialist/detail/ml...`）。
    FavFolder,
    /// 订阅列表未显式标注 `ctype`（优先尝试合集或收藏夹自动回退）。
    CollectedAuto,
    /// UP 主视频系列（`seriesdetail` / `lists?type=series`）。
    Series,
}

/// 解析出的 B 站合集 / 收藏夹 / 系列链接引用。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ParsedCollectionRef {
    /// 集合链接类型。
    pub kind: CollectionLinkKind,
    /// `season_id` / `media_id` / `series_id`。
    pub id: i64,
    /// 可选空间 UP 主 `mid`。
    pub mid: Option<i64>,
}

/// 收藏夹内容分页结果。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FavItemsPage {
    /// 视频条目。
    pub items: Vec<BiliVideoItem>,
    /// 是否还有下一页。
    #[serde(rename = "hasMore")]
    pub has_more: bool,
}

/// 收藏夹/合集完整拉取结果（带分页截断/部分失败标记，`BW-055`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CollectionItemsPage {
    /// 视频条目。
    pub items: Vec<BiliVideoItem>,
    /// 是否还有下一页。
    #[serde(rename = "hasMore")]
    pub has_more: bool,
    /// 是否发生分页截断或部分拉取失败。
    #[serde(default, skip_serializing_if = "is_false")]
    pub truncated: bool,
}

impl From<FavItemsPage> for CollectionItemsPage {
    fn from(page: FavItemsPage) -> Self {
        Self {
            items: page.items,
            has_more: page.has_more,
            truncated: false,
        }
    }
}

/// 章节时间轴条目（秒）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Chapter {
    /// 起始秒。
    pub start: f64,
    /// 结束秒。
    pub end: f64,
    /// 章节标题。
    pub title: String,
}

/// 拆章所需的章节时间轴与解析后的 cid/总时长。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ChapterTimeline {
    /// 解析后的 cid。
    pub cid: i64,
    /// 视频总时长（秒）。
    pub total_duration: i64,
    /// 章节列表。
    pub chapters: Vec<Chapter>,
}

/// 同步版链接解析（不展开 `b23.tv` 短链）。
pub fn extract_bvid_and_page_local(raw: &str) -> ParsedVideoRef {
    let text = raw.trim();
    let page = re_page().captures(text).and_then(|captures| {
        captures
            .get(1)
            .and_then(|m| m.as_str().parse::<i64>().ok())
    });
    if let Some(captures) = re_bvid().captures(text) {
        if let Some(matched) = captures.get(1) {
            return ParsedVideoRef {
                bvid: Some(matched.as_str().to_string()),
                page,
                ..ParsedVideoRef::default()
            };
        }
    }
    if let Some(captures) = re_aid().captures(text) {
        if let Some(matched) = captures.get(1) {
            if let Ok(aid) = matched.as_str().parse::<i64>() {
                return ParsedVideoRef {
                    aid: Some(aid),
                    page,
                    ..ParsedVideoRef::default()
                };
            }
        }
    }
    if let Some(matched) = re_any_url().find(text) {
        let cleaned = strip_trailing_url_punctuation(matched.as_str());
        if !cleaned.is_empty() {
            return ParsedVideoRef {
                url: Some(cleaned.to_string()),
                page,
                ..ParsedVideoRef::default()
            };
        }
    }
    ParsedVideoRef::default()
}

pub(crate) fn strip_trailing_url_punctuation(raw: &str) -> &str {
    raw.trim_end_matches(|ch: char| {
        matches!(
            ch,
            ')' | ']' | '}' | ',' | '，' | '。' | '.' | ';' | '；' | '"' | '\''
                | '）' | '】' | '》' | '」' | '”' | '’' | '!' | '！' | '?' | '？'
        )
    })
}

fn parse_space_mid_from_url(url: &url::Url) -> Option<i64> {
    let host = url.host_str()?.to_ascii_lowercase();
    if host == "space.bilibili.com" {
        return url
            .path_segments()?
            .next()
            .and_then(|seg| seg.parse::<i64>().ok())
            .filter(|v| *v > 0);
    }
    None
}

fn query_map(url: &url::Url) -> BTreeMap<String, String> {
    url.query_pairs()
        .map(|(k, v)| (k.to_ascii_lowercase(), v.into_owned()))
        .collect()
}

/// 从粘贴文本中识别 B 站「合集 / 订阅合集 / 收藏夹 / 系列列表」链接。
///
/// 若链接同时携带明确的 `BV1...` 视频号（如播放页附带列表参数），优先留给单视频解析（由 `ugc_season` 提示切换），
/// 仅对纯合集/收藏夹/列表页链接直接按整套集合解析。
pub fn extract_collection_ref_local(raw: &str) -> Option<ParsedCollectionRef> {
    let text = raw.trim();
    if text.is_empty() || re_bvid().is_match(text) || re_aid().is_match(text) {
        return None;
    }
    let url_str = re_any_url().find(text)?.as_str();
    let cleaned = url_str.trim_end_matches(|ch: char| {
        matches!(
            ch,
            ')' | ']' | '}' | ',' | '，' | '。' | '.' | ';' | '；' | '"' | '\''
                | '）' | '】' | '》' | '」' | '”' | '’'
        )
    });
    let parsed = url::Url::parse(cleaned).ok()?;
    let host = parsed.host_str()?.to_ascii_lowercase();
    if host != "bilibili.com" && !host.ends_with(".bilibili.com") {
        return None;
    }
    let path = parsed.path();
    let path_lower = path.to_ascii_lowercase();
    let q = query_map(&parsed);
    let space_mid = parse_space_mid_from_url(&parsed);

    // 1. space.bilibili.com/{mid}/favlist?fid=123456&ftype=collect&ctype=21
    if path_lower.contains("/favlist") {
        if let Some(fid) = q
            .get("fid")
            .or_else(|| q.get("media_id"))
            .and_then(|v| v.parse::<i64>().ok())
            .filter(|v| *v > 0)
        {
            let ftype = q.get("ftype").map(String::as_str).unwrap_or("");
            let ctype = q.get("ctype").map(String::as_str).unwrap_or("");
            let kind = if ctype == "21" {
                CollectionLinkKind::Season
            } else if ctype == "11" {
                CollectionLinkKind::FavFolder
            } else if ftype.eq_ignore_ascii_case("collect") {
                CollectionLinkKind::CollectedAuto
            } else {
                CollectionLinkKind::FavFolder
            };
            return Some(ParsedCollectionRef {
                kind,
                id: fid,
                mid: space_mid,
            });
        }
    }

    // 2. space.bilibili.com/{mid}/channel/collectiondetail?sid=123456
    if path_lower.contains("/channel/collectiondetail") {
        if let Some(sid) = q
            .get("sid")
            .or_else(|| q.get("season_id"))
            .and_then(|v| v.parse::<i64>().ok())
            .filter(|v| *v > 0)
        {
            return Some(ParsedCollectionRef {
                kind: CollectionLinkKind::Season,
                id: sid,
                mid: space_mid,
            });
        }
    }

    // 3. space.bilibili.com/{mid}/channel/seriesdetail?sid=123456
    if path_lower.contains("/channel/seriesdetail") {
        if let Some(sid) = q
            .get("sid")
            .or_else(|| q.get("series_id"))
            .and_then(|v| v.parse::<i64>().ok())
            .filter(|v| *v > 0)
        {
            return Some(ParsedCollectionRef {
                kind: CollectionLinkKind::Series,
                id: sid,
                mid: space_mid,
            });
        }
    }

    // 4. space.bilibili.com/{mid}/lists/{id}?type=season|series 或 ?sid={id}
    if path_lower.contains("/lists") {
        let segs: Vec<&str> = parsed.path_segments()?.collect();
        let list_id = segs
            .iter()
            .position(|s| s.eq_ignore_ascii_case("lists"))
            .and_then(|idx| segs.get(idx + 1))
            .and_then(|s| s.parse::<i64>().ok())
            .or_else(|| q.get("sid").and_then(|v| v.parse::<i64>().ok()))
            .filter(|v| *v > 0);
        if let Some(id) = list_id {
            let ltype = q.get("type").map(String::as_str).unwrap_or("season");
            let kind = if ltype.eq_ignore_ascii_case("series") {
                CollectionLinkKind::Series
            } else {
                CollectionLinkKind::Season
            };
            return Some(ParsedCollectionRef {
                kind,
                id,
                mid: space_mid,
            });
        }
    }

    // 5. www.bilibili.com/medialist/detail/ml123456 或 /list/ml123456
    static RE_ML: OnceLock<Regex> = OnceLock::new();
    let re_ml = RE_ML.get_or_init(|| {
        Regex::new(r"(?i)/(?:medialist/detail|list)/ml(\d+)").expect("ml 正则合法")
    });
    if let Some(caps) = re_ml.captures(path) {
        if let Some(id) = caps.get(1).and_then(|m| m.as_str().parse::<i64>().ok()) {
            return Some(ParsedCollectionRef {
                kind: CollectionLinkKind::FavFolder,
                id,
                mid: space_mid,
            });
        }
    }

    // 6. www.bilibili.com/medialist/play/{mid}?business=space_collection&business_id={id}
    if path_lower.contains("/medialist/play/") || path_lower.starts_with("/list/") {
        let segs: Vec<&str> = parsed.path_segments()?.collect();
        let path_mid = segs
            .last()
            .and_then(|s| s.parse::<i64>().ok())
            .filter(|v| *v > 0)
            .or(space_mid);
        let business = q.get("business").map(String::as_str).unwrap_or("");
        if let Some(bid) = q
            .get("business_id")
            .or_else(|| q.get("sid"))
            .and_then(|v| v.parse::<i64>().ok())
            .filter(|v| *v > 0)
        {
            let kind = if business.eq_ignore_ascii_case("space_series") {
                CollectionLinkKind::Series
            } else {
                CollectionLinkKind::Season
            };
            return Some(ParsedCollectionRef {
                kind,
                id: bid,
                mid: path_mid,
            });
        }
    }

    None
}

/// 判断 URL 主机是否属于 B 站/YouTube 合法视频域名（含子域）。
fn is_batch_video_host(host: &str) -> bool {
    let host = host.trim_end_matches('.').to_ascii_lowercase();
    let matches_domain = |domain: &str| {
        host == domain
            || host
                .strip_suffix(domain)
                .is_some_and(|prefix| prefix.ends_with('.'))
    };
    matches_domain("bilibili.com")
        || matches_domain("b23.tv")
        || matches_domain("b22.top")
        || matches_domain("youtu.be")
        || matches_domain("youtube.com")
}

fn batch_token_dedup_key(token: &str) -> String {
    let parsed = extract_bvid_and_page_local(token);
    if let Some(bvid) = parsed.bvid {
        return match parsed.page {
            Some(p) => format!("bv:{bvid}:p{p}"),
            None => format!("bv:{bvid}"),
        };
    }
    if let Some(aid) = parsed.aid {
        return match parsed.page {
            Some(p) => format!("av:{aid}:p{p}"),
            None => format!("av:{aid}"),
        };
    }
    format!("url:{token}")
}

fn batch_token_overlaps_url(start: usize, end: usize, ranges: &[(usize, usize)]) -> bool {
    ranges
        .iter()
        .any(|(url_start, url_end)| start < *url_end && end > *url_start)
}

/// 从多行或多链接文本中提取批量视频输入项（保持出现顺序并去重）。
///
/// 仅提取 B 站/YouTube 合法视频域名（`bilibili.com` 及其子域、`b23.tv`、`b22.top`、
/// `youtu.be`、`youtube.com`）下的 URL，以及裸 `BV1...` 或 `av12345`；
/// 无关外链/活动页 URL 一律不作为视频 token，避免分享文案被误判为批量输入。
pub fn extract_batch_video_inputs(raw: &str) -> Vec<String> {
    static RE_URL: OnceLock<Regex> = OnceLock::new();
    static RE_BARE_BV: OnceLock<Regex> = OnceLock::new();
    static RE_BARE_AV: OnceLock<Regex> = OnceLock::new();
    let re_url = RE_URL.get_or_init(|| {
        Regex::new(r#"https?://[^\s,，;；"'<>]+"#).expect("批量链接 URL 正则合法")
    });
    let re_bare_bv = RE_BARE_BV.get_or_init(|| {
        Regex::new(r"BV1[0-9A-Za-z]{9}(?:\?p=\d+)?").expect("裸 BV 正则合法")
    });
    let re_bare_av = RE_BARE_AV.get_or_init(|| {
        Regex::new(r"(?i)av(\d+)(?:\?p=\d+)?").expect("裸 av 正则合法")
    });

    let url_ranges: Vec<(usize, usize)> = re_url.find_iter(raw).map(|m| (m.start(), m.end())).collect();
    let mut candidates: Vec<(usize, String)> = Vec::new();

    for mat in re_url.find_iter(raw) {
        let token = mat
            .as_str()
            .trim_end_matches(|ch: char| {
                matches!(
                    ch,
                    ')' | ']' | '}' | ',' | '，' | '。' | ';' | '；' | '"' | '\''
                        | '）' | '】' | '》' | '」' | '”' | '’'
                )
            })
            .to_string();
        let Ok(parsed) = url::Url::parse(&token) else {
            continue;
        };
        let Some(host) = parsed.host_str() else {
            continue;
        };
        if !is_batch_video_host(host) {
            continue;
        }
        candidates.push((mat.start(), token));
    }

    for mat in re_bare_bv.find_iter(raw) {
        if batch_token_overlaps_url(mat.start(), mat.end(), &url_ranges) {
            continue;
        }
        let preceded_by_word = raw[..mat.start()]
            .chars()
            .next_back()
            .is_some_and(|ch| ch.is_ascii_alphanumeric() || ch == '_');
        let followed_by_word = raw[mat.end()..]
            .chars()
            .next()
            .is_some_and(|ch| ch.is_ascii_alphanumeric() || ch == '_');
        if preceded_by_word || followed_by_word {
            continue;
        }
        candidates.push((mat.start(), mat.as_str().to_string()));
    }

    for caps in re_bare_av.captures_iter(raw) {
        let Some(whole) = caps.get(0) else { continue };
        if batch_token_overlaps_url(whole.start(), whole.end(), &url_ranges) {
            continue;
        }
        let preceded_by_word = raw[..whole.start()]
            .chars()
            .next_back()
            .is_some_and(|ch| ch.is_ascii_alphanumeric() || ch == '_');
        if preceded_by_word {
            continue;
        }
        candidates.push((whole.start(), whole.as_str().to_string()));
    }

    candidates.sort_by_key(|(start, _)| *start);
    let mut out: Vec<String> = Vec::new();
    let mut seen_keys: Vec<String> = Vec::new();
    for (_, token) in candidates {
        let dedup_key = batch_token_dedup_key(&token);
        if !seen_keys.contains(&dedup_key) {
            seen_keys.push(dedup_key);
            out.push(token);
        }
    }
    out
}

/// 优先聚合 UP 主新增时的默认标签（对齐桌面端 `/api/ups` 基线）。
pub const DEFAULT_PRIORITY_UP_TAG: &str = "关注 UP";

/// 从 B 站 UP 主空间链接、`uid:`/`uid=` 前缀文本或纯数字 UID 中提取 `mid`。
///
/// 正则与桌面端基线 `/api/ups` 保持一致：允许可选 `space.bilibili.com/` 或 `uid[:=]?`
/// 前缀，捕获 4–18 位数字 UID；无法解析时返回 `None`。
pub fn parse_priority_up_mid(input: &str) -> Option<i64> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| {
        Regex::new(r"(?:space\.bilibili\.com/|uid[:=]?)?(\d{4,18})")
            .expect("UP 主 UID 正则合法")
    });
    re.captures(input.trim())?
        .get(1)?
        .as_str()
        .parse::<i64>()
        .ok()
}

fn re_page() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[?&]p=(\d+)").expect("分 P 正则合法"))
}

fn re_bvid() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(BV1[0-9A-Za-z]{9})").expect("BV 正则合法"))
}

fn re_aid() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)(?:^|[^0-9A-Za-z_])av(\d+)\b").expect("av 正则合法")
    })
}

fn re_any_url() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"https?://[^\s"'<>]+"#).expect("URL 正则合法"))
}

pub(crate) fn re_short_link() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"https?://(?:b23\.tv|b22\.top)/[A-Za-z0-9]+").expect("短链正则合法")
    })
}

/// 从裸 SESSDATA 或完整 Cookie 头文本中提取登录字段。
///
/// 仅识别 `SESSDATA`、`bili_jct`、`DedeUserID`。
pub fn extract_bili_cookie_fields(raw: &str) -> BTreeMap<String, String> {
    let mut txt = raw.trim();
    let is_cookie_prefix = txt
        .get(..7)
        .map(|prefix| prefix.eq_ignore_ascii_case("cookie:"))
        .unwrap_or(false);
    if is_cookie_prefix {
        txt = txt[7..].trim();
    }
    let mut out = BTreeMap::new();
    if !txt.contains('=') && !txt.contains(';') {
        if !txt.is_empty() {
            out.insert("SESSDATA".to_string(), txt.to_string());
        }
        return out;
    }
    for part in txt.split(';') {
        let Some((key, value)) = part.split_once('=') else {
            continue;
        };
        let key = key.trim();
        let value = value.trim();
        if matches!(key, "SESSDATA" | "bili_jct" | "DedeUserID") && !value.is_empty() {
            out.insert(key.to_string(), value.to_string());
        }
    }
    if !out.contains_key("SESSDATA") && !txt.is_empty() && !txt.contains(';') {
        out.insert("SESSDATA".to_string(), txt.to_string());
    }
    out
}

/// 解析 B 站时长字符串/数字为秒（支持整数、`MM:SS` 与 `HH:MM:SS`）。
pub fn parse_duration_str(val: &Value) -> i64 {
    match val {
        Value::Bool(flag) => i64::from(*flag),
        Value::Number(number) => {
            if let Some(v) = number.as_i64() {
                v
            } else if let Some(v) = number.as_u64() {
                i64::try_from(v).unwrap_or(i64::MAX)
            } else {
                number.as_f64().map(|v| v.trunc() as i64).unwrap_or(0)
            }
        }
        Value::String(raw) => {
            let s = raw.trim();
            if s.contains(':') {
                let parts: Vec<&str> = s.split(':').collect();
                let parse_part = |part: &str| part.trim().parse::<i64>().ok();
                if parts.len() == 2 {
                    return match (parse_part(parts[0]), parse_part(parts[1])) {
                        (Some(a), Some(b)) => a.saturating_mul(60).saturating_add(b),
                        _ => 0,
                    };
                }
                if parts.len() == 3 {
                    return match (
                        parse_part(parts[0]),
                        parse_part(parts[1]),
                        parse_part(parts[2]),
                    ) {
                        (Some(a), Some(b), Some(c)) => a
                            .saturating_mul(3600)
                            .saturating_add(b.saturating_mul(60))
                            .saturating_add(c),
                        _ => 0,
                    };
                }
            }
            s.parse::<i64>().unwrap_or(0)
        }
        _ => 0,
    }
}

fn noise_title_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)(盘点|\d+\s*首|合集|串烧|连播|大赏|歌单|歌会|鬼畜|整活|恶搞|reaction|反应|教程|教学|扒谱|乐评|解析|揭秘|新闻|采访|小品|相声|双人对决|宣传片|预告片|开箱|吐槽|搞笑|抽象|编曲时|团建|遇上|遇到高手|阳光彩虹小白马|给我们的组合起个名|猛男版|剑灵|药水哥|向佐)",
        )
        .expect("噪声标题正则合法")
    })
}

/// 判断条目是否为纯音乐（过滤盘点/鬼畜/非音乐短片及默认超长合集）。
pub fn is_pure_music_item(title: &str, duration: i64, allow_long: bool) -> bool {
    if title.is_empty() || noise_title_re().is_match(title) {
        return false;
    }
    if duration > 0 {
        if duration < 80 {
            return false;
        }
        if !allow_long && duration > 540 {
            return false;
        }
    }
    true
}

/// 规范化 B 站媒体地址：`//` 补 `https:`，`http://` 升级为 `https://`。
pub fn normalize_bili_media_url(pic: &str) -> String {
    if pic.starts_with("//") {
        format!("https:{pic}")
    } else if let Some(rest) = pic.strip_prefix("http://") {
        format!("https://{rest}")
    } else {
        pic.to_string()
    }
}

/// 仅将 `http://` 升级为 `https://`（基线部分接口仅做该处理）。
pub fn normalize_bili_http_url(url: &str) -> String {
    if let Some(rest) = url.strip_prefix("http://") {
        format!("https://{rest}")
    } else {
        url.to_string()
    }
}

/// 解析官方播放器 `view_points`（`type == 2` 且包含 content）。
pub fn parse_view_point_chapters(view_points: &[Value]) -> Vec<Chapter> {
    let mut chapters = Vec::new();
    for view_point in view_points {
        let is_chapter_type = matches!(
            view_point.get("type"),
            Some(Value::Number(number)) if number.as_f64() == Some(2.0)
        );
        if !is_chapter_type {
            continue;
        }
        let content = view_point
            .get("content")
            .and_then(Value::as_str)
            .unwrap_or("");
        if content.is_empty() {
            continue;
        }
        let start = json_to_f64(view_point.get("from"));
        let end = json_to_f64(view_point.get("to"));
        chapters.push(Chapter {
            start,
            end,
            title: content.trim().to_string(),
        });
    }
    chapters
}

fn re_desc_timestamp_leading() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^(?:[Pp]?\d+[.、)\s]+)?[\[【(（]?\s*(?:(\d{1,2})\s*[:：]\s*)?(\d{1,2})\s*[:：]\s*(\d{2})\s*[\]】)）]?(?:\s*[-–—~·.:|｜]?\s*)(.+)$",
        )
        .expect("前置简介时间戳正则合法")
    })
}

fn re_desc_timestamp_trailing() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^(.+?)(?:\s*[-–—~·|｜]?\s*)[\[【(（]?\s*(?:(\d{1,2})\s*[:：]\s*)?(\d{1,2})\s*[:：]\s*(\d{2})\s*[\]】)）]?\s*$",
        )
        .expect("后置简介时间戳正则合法")
    })
}

fn re_chapter_title_prefix() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[P\d.\s、]+").expect("章节标题前缀正则合法"))
}

fn re_chapter_title_suffix() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[\s\-–—~·|｜:：]+$").expect("章节标题尾分隔符正则合法"))
}

fn parse_desc_hms(
    hh_cap: Option<regex::Match<'_>>,
    mm_cap: Option<regex::Match<'_>>,
    ss_cap: Option<regex::Match<'_>>,
) -> Option<i64> {
    let has_hh = hh_cap.is_some();
    let hh = hh_cap
        .and_then(|m| m.as_str().parse::<i64>().ok())
        .unwrap_or(0);
    let mm = mm_cap?.as_str().parse::<i64>().ok()?;
    let ss = ss_cap?.as_str().parse::<i64>().ok()?;
    if ss >= 60 || (has_hh && mm >= 60) {
        return None;
    }
    Some(hh * 3600 + mm * 60 + ss)
}

/// 从 UP 主简介时间戳解析章节（支持 `MM:SS`/`HH:MM:SS`、括号/全角冒号与后置时间，并校验 `< total_duration`）。
pub fn parse_description_chapters(description: &str, total_duration: i64) -> Vec<Chapter> {
    let mut parsed_points: Vec<(i64, String)> = Vec::new();
    for raw_line in description.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        let extracted = if let Some(captures) = re_desc_timestamp_leading().captures(line) {
            parse_desc_hms(captures.get(1), captures.get(2), captures.get(3)).map(|sec| {
                let raw_title = captures.get(4).map(|m| m.as_str()).unwrap_or("");
                (sec, raw_title.to_string())
            })
        } else if let Some(captures) = re_desc_timestamp_trailing().captures(line) {
            parse_desc_hms(captures.get(2), captures.get(3), captures.get(4)).map(|sec| {
                let raw_title = captures.get(1).map(|m| m.as_str()).unwrap_or("");
                (sec, raw_title.to_string())
            })
        } else {
            None
        };
        let Some((seconds, raw_title)) = extracted else {
            continue;
        };
        if total_duration > 0 && seconds >= total_duration {
            continue;
        }
        let stripped = re_chapter_title_prefix().replace(&raw_title, "");
        let stripped = re_chapter_title_suffix().replace(&stripped, "");
        let title = stripped.trim();
        if title.is_empty() {
            continue;
        }
        let truncated: String = title.chars().take(80).collect();
        parsed_points.push((seconds, truncated));
    }
    parsed_points.sort_by_key(|(seconds, _)| *seconds);
    let mut clean_points: Vec<(i64, String)> = Vec::new();
    for (seconds, title) in parsed_points {
        if clean_points
            .last()
            .map(|(previous, _)| seconds > *previous + 8)
            .unwrap_or(true)
        {
            clean_points.push((seconds, title));
        }
    }
    let mut chapters = Vec::new();
    for (index, (seconds, title)) in clean_points.iter().enumerate() {
        let end = clean_points
            .get(index + 1)
            .map(|(next, _)| *next as f64)
            .unwrap_or(total_duration as f64);
        chapters.push(Chapter {
            start: *seconds as f64,
            end,
            title: title.clone(),
        });
    }
    chapters
}

/// 章节解析总入口：优先官方 `view_points`，不足 2 章时以简介时间戳替换，并按起始时间升序排列。
pub fn parse_chapters(
    view_points: &[Value],
    description: &str,
    total_duration: i64,
) -> Vec<Chapter> {
    let mut chapters = parse_view_point_chapters(view_points);
    if chapters.len() < 2 && !description.is_empty() {
        let desc_chapters = parse_description_chapters(description, total_duration);
        if !desc_chapters.is_empty() {
            chapters = desc_chapters;
        }
    }
    chapters.sort_by(|a, b| a.start.total_cmp(&b.start));
    chapters
}

/// 校验优先 UP 搜索结果是否实际匹配关键词（对齐 `_matches_search_query`）。
pub fn matches_search_query(q: &str, item: &BiliVideoItem) -> bool {
    let q_norm = crate::util::strip_all_whitespace(&q.to_lowercase());
    if q_norm.is_empty() {
        return true;
    }
    let hay = format!("{} {}", item.title, item.artist).to_lowercase();
    let hay_compact = crate::util::strip_all_whitespace(&hay);
    if hay_compact.contains(&q_norm) {
        return true;
    }
    let tokens: Vec<String> = q
        .trim()
        .split(|ch: char| ch.is_whitespace() || ch == '/')
        .filter(|token| !token.is_empty())
        .map(|token| token.to_lowercase())
        .collect();
    tokens.len() >= 2 && tokens.iter().all(|token| hay.contains(token))
}

pub(crate) fn truthy_string(value: Option<&Value>, fallback: &str) -> String {
    match value {
        Some(Value::String(text)) if !text.is_empty() => text.clone(),
        Some(value) if json_truthy(value) => crate::util::json_to_string(Some(value)),
        _ => fallback.to_string(),
    }
}

pub(crate) fn api_url(base: &str, path: &str) -> String {
    format!("{}/{}", base.trim_end_matches('/'), path.trim_start_matches('/'))
}

/// 将键值对转换为签名接口使用的 `String` 参数列表。
pub(crate) fn string_params(items: &[(&str, String)]) -> Vec<(String, String)> {
    items
        .iter()
        .map(|(key, value)| ((*key).to_string(), value.clone()))
        .collect()
}

/// 按优先规则从 DASH 音频流列表中选择最佳流。
///
/// `target_qn` 为 16/32 取最低码率、64 取次低码率、80 排除 Hi-Res/Dolby 后取最高码率；
/// 其余情况按 [`AUDIO_QUALITY_PRIORITY`] 优先、同优先级取更高带宽。
pub(crate) fn pick_audio_stream(audios: &[Value], target_qn: i64) -> Option<&Value> {
    if audios.is_empty() {
        return None;
    }
    let bandwidth = |value: &Value| json_to_i64(value.get("bandwidth"));
    let audio_id = |value: &Value| json_to_i64(value.get("id"));
    match target_qn {
        16 | 32 => {
            let mut best = &audios[0];
            for candidate in &audios[1..] {
                if bandwidth(candidate) < bandwidth(best) {
                    best = candidate;
                }
            }
            Some(best)
        }
        64 => {
            let mut sorted: Vec<&Value> = audios.iter().collect();
            sorted.sort_by_key(|candidate| bandwidth(candidate));
            let index = 1.min(sorted.len() - 1);
            sorted.get(index).copied()
        }
        80 => {
            let mut standard: Vec<&Value> = audios
                .iter()
                .filter(|candidate| !matches!(audio_id(candidate), 30251 | 30250))
                .collect();
            if standard.is_empty() {
                standard = audios.iter().collect();
            }
            let mut best = standard[0];
            for candidate in &standard[1..] {
                if bandwidth(candidate) > bandwidth(best) {
                    best = candidate;
                }
            }
            Some(best)
        }
        _ => {
            let priority = |id: i64| {
                AUDIO_QUALITY_PRIORITY
                    .iter()
                    .position(|candidate| *candidate == id)
                    .map(|index| index as i64)
                    .unwrap_or(999)
            };
            let mut best = &audios[0];
            for candidate in &audios[1..] {
                let candidate_priority = priority(audio_id(candidate));
                let best_priority = priority(audio_id(best));
                let better = if candidate_priority != best_priority {
                    candidate_priority < best_priority
                } else {
                    bandwidth(candidate) > bandwidth(best)
                };
                if better {
                    best = candidate;
                }
            }
            Some(best)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn extract_bvid_page_local_handles_bv_av_page_and_generic_url() {
        let bv = extract_bvid_and_page_local("BV1xx411c7mD");
        assert_eq!(bv.bvid.as_deref(), Some("BV1xx411c7mD"));
        assert_eq!(bv.page, None);

        let paged =
            extract_bvid_and_page_local("https://www.bilibili.com/video/BV1xx411c7mD?p=2");
        assert_eq!(paged.bvid.as_deref(), Some("BV1xx411c7mD"));
        assert_eq!(paged.page, Some(2));

        let av = extract_bvid_and_page_local("https://www.bilibili.com/video/av12345?p=3");
        assert_eq!(av.aid, Some(12345));
        assert_eq!(av.page, Some(3));
        assert_eq!(
            extract_bvid_and_page_local("https://example.com/watch?v=abc").url.as_deref(),
            Some("https://example.com/watch?v=abc")
        );
        assert_eq!(extract_bvid_and_page_local("not a link"), ParsedVideoRef::default());
    }

    #[test]
    fn parse_priority_up_mid_accepts_space_link_uid_prefix_and_bare_digits() {
        assert_eq!(
            parse_priority_up_mid("https://space.bilibili.com/123456789"),
            Some(123456789)
        );
        assert_eq!(
            parse_priority_up_mid("https://space.bilibili.com/123456789?spm_id_from=333.337"),
            Some(123456789)
        );
        assert_eq!(parse_priority_up_mid("uid:123456789"), Some(123456789));
        assert_eq!(parse_priority_up_mid("uid=123456789"), Some(123456789));
        assert_eq!(parse_priority_up_mid(" 123456789 "), Some(123456789));
        assert_eq!(parse_priority_up_mid("3493082817366845"), Some(3493082817366845));
        assert_eq!(parse_priority_up_mid("abc"), None);
        assert_eq!(parse_priority_up_mid("123"), None);
        assert_eq!(parse_priority_up_mid(""), None);
        assert_eq!(DEFAULT_PRIORITY_UP_TAG, "关注 UP");
    }

    #[test]
    fn extract_bili_cookie_fields_matches_contract_baseline() {
        assert_eq!(
            extract_bili_cookie_fields("raw-sessdata-placeholder"),
            BTreeMap::from([("SESSDATA".to_string(), "raw-sessdata-placeholder".to_string())])
        );
        let full = "Cookie: SESSDATA=placeholder-sess; bili_jct=placeholder-jct; DedeUserID=123456; buvid3=ignored";
        assert_eq!(
            extract_bili_cookie_fields(full),
            BTreeMap::from([
                ("SESSDATA".to_string(), "placeholder-sess".to_string()),
                ("bili_jct".to_string(), "placeholder-jct".to_string()),
                ("DedeUserID".to_string(), "123456".to_string()),
            ])
        );
        assert_eq!(
            extract_bili_cookie_fields("SESSDATA=a; other=x"),
            BTreeMap::from([("SESSDATA".to_string(), "a".to_string())])
        );
        assert!(extract_bili_cookie_fields("buvid3=ignored; foo=bar").is_empty());
        assert!(extract_bili_cookie_fields("").is_empty());
    }

    #[test]
    fn parse_duration_str_matches_contract_baseline() {
        assert_eq!(parse_duration_str(&json!(95)), 95);
        assert_eq!(parse_duration_str(&json!(95.9)), 95);
        assert_eq!(parse_duration_str(&json!("45")), 45);
        assert_eq!(parse_duration_str(&json!("1:23")), 83);
        assert_eq!(parse_duration_str(&json!("1:02:03")), 3723);
        assert_eq!(parse_duration_str(&json!(" 2:05 ")), 125);
        assert_eq!(parse_duration_str(&json!("")), 0);
        assert_eq!(parse_duration_str(&Value::Null), 0);
        assert_eq!(parse_duration_str(&json!("abc")), 0);
        assert_eq!(parse_duration_str(&json!("1:xx")), 0);
    }

    #[test]
    fn is_pure_music_item_matches_contract_baseline() {
        assert!(is_pure_music_item("夜曲", 240, false));
        assert!(is_pure_music_item("夜曲", 0, false));
        assert!(!is_pure_music_item("", 240, false));
        assert!(!is_pure_music_item("【盘点】100首经典歌曲", 240, false));
        assert!(!is_pure_music_item("夜曲", 79, false));
        assert!(is_pure_music_item("夜曲", 80, false));
        assert!(is_pure_music_item("夜曲", 540, false));
        assert!(!is_pure_music_item("夜曲", 541, false));
        assert!(is_pure_music_item("夜曲", 541, true));
        assert!(!is_pure_music_item("盘点经典", 541, true));
    }

    #[test]
    fn chapter_parsing_prefers_official_view_points_and_falls_back_to_description() {
        let view_points = vec![
            json!({"type": 2, "from": 0.0, "to": 65.0, "content": " 开场 "}),
            json!({"type": 1, "from": 0, "to": 10, "content": "忽略"}),
            json!({"type": 2, "from": 65.0, "to": 125.5, "content": "第二首"}),
        ];
        let official = parse_view_point_chapters(&view_points);
        assert_eq!(
            official,
            vec![
                Chapter { start: 0.0, end: 65.0, title: "开场".to_string() },
                Chapter { start: 65.0, end: 125.5, title: "第二首".to_string() },
            ]
        );

        let desc = "P1. 00:10 第一首\n01:30 - 第二首\n1:02:03 第三首\n00:16 间隔太近忽略\n无时间行";
        let fallback = parse_description_chapters(desc, 4000);
        assert_eq!(
            fallback,
            vec![
                Chapter { start: 10.0, end: 90.0, title: "第一首".to_string() },
                Chapter { start: 90.0, end: 3723.0, title: "第二首".to_string() },
                Chapter { start: 3723.0, end: 4000.0, title: "第三首".to_string() },
            ]
        );

        // 官方章节不足 2 个时以简介章节替换（不与单条 view_point 混排），并按起始时间排序。
        let replaced = parse_chapters(&view_points[..1], desc, 4000);
        assert_eq!(replaced.len(), 3);
        assert_eq!(replaced[0].title, "第一首");
        assert_eq!(replaced[1].title, "第二首");
        assert_eq!(replaced[2].title, "第三首");

        // 官方章节充足但乱序时按起始时间升序排列，且不使用简介。
        let unsorted_view_points = vec![
            json!({"type": 2, "from": 65.0, "to": 125.5, "content": "第二首"}),
            json!({"type": 2, "from": 0.0, "to": 65.0, "content": " 开场 "}),
        ];
        let official_only = parse_chapters(&unsorted_view_points, desc, 4000);
        assert_eq!(official_only.len(), 2);
        assert_eq!(official_only[0].title, "开场");
        assert_eq!(official_only[1].title, "第二首");

        // 简介不足章节时由调用方报错，纯函数返回少于 2 条。
        assert!(parse_chapters(&[], "无时间行", 100).is_empty());
    }

    #[test]
    fn search_query_matching_requires_compact_or_all_token_hits() {
        let item = BiliVideoItem {
            source: "bilibili".to_string(),
            bvid: "BV1xx411c7mD".to_string(),
            cid: 0,
            page: 1,
            title: "周杰伦 晴天 高清".to_string(),
            artist: "音乐UP".to_string(),
            cover: String::new(),
            duration: 240,
            views: Some(0),
            mid: None,
            is_priority: None,
            source_url: String::new(),
        };
        assert!(matches_search_query("", &item));
        assert!(matches_search_query("周杰伦晴天", &item));
        assert!(matches_search_query("周杰伦/晴天", &item));
        assert!(matches_search_query("晴天 音乐UP", &item));
        assert!(!matches_search_query("周杰伦 华尔兹", &item));
    }

    #[test]
    fn media_url_normalization_upgrades_http_and_protocol_relative() {
        assert_eq!(
            normalize_bili_media_url("//i0.hdslb.com/a.jpg"),
            "https://i0.hdslb.com/a.jpg"
        );
        assert_eq!(
            normalize_bili_media_url("http://i0.hdslb.com/a.jpg"),
            "https://i0.hdslb.com/a.jpg"
        );
        assert_eq!(
            normalize_bili_http_url("http://i0.hdslb.com/a.jpg"),
            "https://i0.hdslb.com/a.jpg"
        );
        assert_eq!(
            normalize_bili_http_url("//i0.hdslb.com/a.jpg"),
            "//i0.hdslb.com/a.jpg"
        );
    }

    #[test]
    fn extract_collection_ref_local_handles_favlist_season_series_and_medialist() {
        let sub_season = extract_collection_ref_local(
            "https://space.bilibili.com/123456/favlist?fid=889900&ftype=collect&ctype=21",
        )
        .expect("识别订阅合集");
        assert_eq!(sub_season.kind, CollectionLinkKind::Season);
        assert_eq!(sub_season.id, 889900);
        assert_eq!(sub_season.mid, Some(123456));

        let sub_folder = extract_collection_ref_local(
            "https://space.bilibili.com/123456/favlist?fid=776655&ftype=collect&ctype=11",
        )
        .expect("识别订阅收藏夹");
        assert_eq!(sub_folder.kind, CollectionLinkKind::FavFolder);
        assert_eq!(sub_folder.id, 776655);

        let col_detail = extract_collection_ref_local(
            "https://space.bilibili.com/987654/channel/collectiondetail?sid=334455",
        )
        .expect("识别空间合集详情页");
        assert_eq!(col_detail.kind, CollectionLinkKind::Season);
        assert_eq!(col_detail.id, 334455);
        assert_eq!(col_detail.mid, Some(987654));

        let new_lists = extract_collection_ref_local(
            "https://space.bilibili.com/987654/lists/334455?type=season",
        )
        .expect("识别新版 lists 合集");
        assert_eq!(new_lists.kind, CollectionLinkKind::Season);
        assert_eq!(new_lists.id, 334455);

        let series = extract_collection_ref_local(
            "https://space.bilibili.com/987654/lists/112233?type=series",
        )
        .expect("识别系列列表");
        assert_eq!(series.kind, CollectionLinkKind::Series);
        assert_eq!(series.id, 112233);

        let ml = extract_collection_ref_local("https://www.bilibili.com/medialist/detail/ml554433")
            .expect("识别 ml 收藏夹");
        assert_eq!(ml.kind, CollectionLinkKind::FavFolder);
        assert_eq!(ml.id, 554433);

        // 带明确 BV 号的视频链接不应被误识别为纯合集页
        assert!(
            extract_collection_ref_local("https://www.bilibili.com/video/BV1xx411c7mD").is_none()
        );
    }

    #[test]
    fn extract_batch_video_inputs_deduplicates_and_preserves_order() {
        let raw = "
            1. https://www.bilibili.com/video/BV1xx411c7mD?p=1
            2. BV1yy411c7mE，BV1xx411c7mD?p=1
            3. https://b23.tv/abcDEF123
            4. av170001
        ";
        let tokens = extract_batch_video_inputs(raw);
        assert_eq!(
            tokens,
            vec![
                "https://www.bilibili.com/video/BV1xx411c7mD?p=1",
                "BV1yy411c7mE",
                "https://b23.tv/abcDEF123",
                "av170001",
            ]
        );
    }

    #[test]
    fn extract_collection_ref_local_handles_trailing_punctuation_and_uppercase_query() {
        let punctuated = extract_collection_ref_local(
            "（https://space.bilibili.com/123456/favlist?FID=889900&FTYPE=collect&CTYPE=21）",
        )
        .expect("带全角括号与大小写参数的订阅合集链接");
        assert_eq!(punctuated.kind, CollectionLinkKind::Season);
        assert_eq!(punctuated.id, 889900);
        assert_eq!(punctuated.mid, Some(123456));

        let trailing_period = extract_collection_ref_local(
            "https://space.bilibili.com/987654/channel/collectiondetail?SID=334455。",
        )
        .expect("带尾标点的合集详情链接");
        assert_eq!(trailing_period.kind, CollectionLinkKind::Season);
        assert_eq!(trailing_period.id, 334455);
    }

    #[test]
    fn extract_batch_video_inputs_whitelists_only_bilibili_and_youtube_hosts() {
        let raw = "分享 https://www.bilibili.com/video/BV1xx411c7mD?p=1 \
                   无关外链 https://example.com/activity?id=1 \
                   假域名 https://evilbilibili.com/video/BV1yy411c7mE \
                   https://www.youtube.com/watch?v=abc https://youtu.be/xyz https://b22.top/abc";
        let tokens = extract_batch_video_inputs(raw);
        assert_eq!(
            tokens,
            vec![
                "https://www.bilibili.com/video/BV1xx411c7mD?p=1",
                "https://www.youtube.com/watch?v=abc",
                "https://youtu.be/xyz",
                "https://b22.top/abc",
            ]
        );
        assert!(!tokens.iter().any(|token| token.contains("example.com")));
        assert!(!tokens.iter().any(|token| token.contains("evilbilibili.com")));
    }

    #[test]
    fn bw052_aid_word_boundary_cjk_punctuation_and_rich_description_chapters() {
        // 大小写不敏感 + 词边界 av 号解析
        assert_eq!(extract_bvid_and_page_local("Av98765").aid, Some(98765));
        assert_eq!(extract_bvid_and_page_local("推荐看 av12345！").aid, Some(12345));
        assert_eq!(extract_bvid_and_page_local("wav12345 不是视频").aid, None);
        assert_eq!(extract_bvid_and_page_local("nav99999").aid, None);
        assert_eq!(extract_bvid_and_page_local("av12345abc").aid, None);

        // 泛 URL 剥离尾中文标点
        assert_eq!(
            extract_bvid_and_page_local("分享链接（https://example.com/song?id=1）。").url.as_deref(),
            Some("https://example.com/song?id=1")
        );

        // 简介章节支持括号、全角冒号、后置时间戳并过滤超总时长项
        let rich_desc = "\
            [00:10] 开场曲\n\
            （01：25） 第二首\n\
            第三首 - [03:00]\n\
            【05:00】 超出总时长应忽略\n";
        let chapters = parse_description_chapters(rich_desc, 240);
        assert_eq!(chapters.len(), 3);
        assert_eq!(chapters[0].start, 10.0);
        assert_eq!(chapters[0].title, "开场曲");
        assert_eq!(chapters[1].start, 85.0);
        assert_eq!(chapters[1].title, "第二首");
        assert_eq!(chapters[2].start, 180.0);
        assert_eq!(chapters[2].title, "第三首");
        assert_eq!(chapters[2].end, 240.0);
    }

    #[test]
    fn bw013_default_audio_priority_prefers_aac_over_dolby_eac3() {
        assert_eq!(AUDIO_QUALITY_PRIORITY, [30251, 30280, 30232, 30216, 30250]);
        let streams = vec![
            json!({"id": 30250, "bandwidth": 256000, "codecs": "ec-3"}),
            json!({"id": 30280, "bandwidth": 192000, "codecs": "mp4a.40.2"}),
        ];
        let picked = pick_audio_stream(&streams, 0).unwrap();
        assert_eq!(picked["id"], 30280);
    }
}
