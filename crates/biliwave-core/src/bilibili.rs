//! B 站协议解析、媒体流解析、认证、搜索/推荐/收藏夹与拆章核心。
//!
//! 纯解析函数严格对齐只读基线 `server.py`；网络访问由 [`BiliClient`] 封装，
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
    BiliClient, BiliCookieLogin, BiliEndpoints, BiliHeaders, BiliUserProfile, QrLoginPoll,
    QrLoginResponse, BILI_ACCEPT, BILI_ACCEPT_LANGUAGE, BILI_ORIGIN, BILI_REFERER,
    BILI_USER_AGENT,
};

/// B 站 DASH 音频清晰度优先顺序（Hi-Res / Dolby / 192k / 132k / 64k）。
pub const AUDIO_QUALITY_PRIORITY: [i64; 5] = [30251, 30250, 30280, 30232, 30216];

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
    /// 可选清晰度列表。
    pub qualities: Vec<QualityOption>,
    /// 当前清晰度编号。
    #[serde(rename = "activeQn")]
    pub active_qn: i64,
    /// 响应中是否存在 Hi-Res FLAC 流。
    #[serde(rename = "hasFlac")]
    pub has_flac: bool,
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
    /// 是否多 P。
    #[serde(rename = "isMultiPart")]
    pub is_multi_part: bool,
    /// 分 P 条目列表。
    pub items: Vec<ResolvedItem>,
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

/// 收藏夹目录条目。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FavFolder {
    /// 收藏夹 media_id。
    pub id: i64,
    /// 收藏夹标题。
    pub title: String,
    /// 条目数量。
    pub count: i64,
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
        return ParsedVideoRef {
            url: Some(matched.as_str().to_string()),
            ..ParsedVideoRef::default()
        };
    }
    ParsedVideoRef::default()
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
    RE.get_or_init(|| Regex::new(r"(?:^|/|video/)(?:av|AV)(\d+)").expect("av 正则合法"))
}

fn re_any_url() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"https?://[^\s]+").expect("URL 正则合法"))
}

pub(crate) fn re_short_link() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"https?://(?:b23\.tv|b22\.top)/[A-Za-z0-9]+").expect("短链正则合法")
    })
}

/// 从裸 SESSDATA 或完整 Cookie 头文本中提取登录字段。
///
/// 仅识别 `SESSDATA`、`bili_jct`、`DedeUserID`，完全对齐 `server.py:770-790`。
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

/// 解析 B 站时长字符串/数字为秒（对齐 `server.py::parse_duration_str`）。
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

/// 判断条目是否为纯音乐（对齐 `server.py::is_pure_music_item`）。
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

fn re_desc_timestamp() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?:^|\s)(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?:\s*[-–—~·.:|]?\s*)(.+)$")
            .expect("简介时间戳正则合法")
    })
}

fn re_chapter_title_prefix() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[P\d.\s、]+").expect("章节标题前缀正则合法"))
}

/// 从 UP 主简介时间戳解析章节（支持 `MM:SS` 与 `HH:MM:SS`）。
pub fn parse_description_chapters(description: &str, total_duration: i64) -> Vec<Chapter> {
    let mut parsed_points: Vec<(i64, String)> = Vec::new();
    for raw_line in description.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        let Some(captures) = re_desc_timestamp().captures(line) else {
            continue;
        };
        let hh = captures
            .get(1)
            .and_then(|m| m.as_str().parse::<i64>().ok())
            .unwrap_or(0);
        let Some(mm) = captures
            .get(2)
            .and_then(|m| m.as_str().parse::<i64>().ok())
        else {
            continue;
        };
        let Some(ss) = captures
            .get(3)
            .and_then(|m| m.as_str().parse::<i64>().ok())
        else {
            continue;
        };
        let seconds = hh * 3600 + mm * 60 + ss;
        let raw_title = captures.get(4).map(|m| m.as_str()).unwrap_or("");
        let stripped = re_chapter_title_prefix().replace(raw_title, "");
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

/// 按基线规则从 DASH 音频流列表中选择最佳流。
///
/// `target_qn` 为 16/32 取最低码率、64 取次低码率、80 排除 Hi-Res/Dolby 后取最高码率；
/// 其余情况按 [`AUDIO_QUALITY_PRIORITY`] 优先、同优先级取更高带宽。
pub(crate) fn pick_audio_stream<'a>(audios: &'a [Value], target_qn: i64) -> Option<&'a Value> {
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
}
