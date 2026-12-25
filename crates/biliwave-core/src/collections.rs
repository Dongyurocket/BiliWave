//! 曲库合集归组、排序、标题推导与 `cid` 补齐的跨端纯函数单一真源（`BW-053`）。
//!
//! 统一桌面端（Web）与 Android 端的合集视图聚合行为，消除 5 处历史分叉：
//! 1. 拆章合集键统一采用 `chapter:<cacheKey>`（缺省回退 `bvid`），避免同 BV 多 P 拆章混排（`BW-021`）；
//! 2. 合集标题与聚合元数据始终基于**正序成员**推导，倒序展示绝不改变合集标题；
//! 3. 统一最长公共前缀（按 Unicode 字符数 `>= 4`）与分集编号/括号标签/尾分隔符清洗；
//! 4. 统一外层排序键与搜索命中模式（合集元命中保留全集 vs 单集命中仅显匹配集）；
//! 5. 统一 `cid` 补齐逻辑（跨 BV 合集保留合集集序 `page`，普通多 P 按 `page` 匹配分集）。

use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::bilibili::ResolvedItem;
use crate::library::{Track, TrackImportItem};

const PREFIX_CUSTOM: &str = "col:";
const PREFIX_CHAPTER: &str = "chapter:";
const PREFIX_MULTI_PART: &str = "bvid:";
const MIN_COLLECTION_GROUP_SIZE: usize = 2;
const MIN_COMMON_PREFIX_CHARS: usize = 4;

/// 合集类别。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LibraryCollectionKind {
    /// 显式 `collectionId`（跨 BV 合集、收藏夹或系列）。
    Custom,
    /// 视频拆章切片（`isChapter == true`）。
    Chapters,
    /// 同 `bvid` 多 P 分集。
    MultiPart,
}

/// 曲库外层排序方式。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LibrarySortOrder {
    /// 按最新加入时间降序。
    #[default]
    AddedDesc,
    /// 按播放次数降序。
    PlayCountDesc,
    /// 按标题升序（不区分大小写）。
    TitleAsc,
    /// 按时长降序。
    DurationDesc,
}

/// 聚合后的曲库合集卡片条目。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LibraryCollectionItem {
    /// 稳定合集归组键（`col:...` / `chapter:...` / `bvid:...`）。
    pub key: String,
    /// 合集类别。
    pub kind: LibraryCollectionKind,
    /// 首个正序成员的 `bvid`（若有）。
    pub bvid: String,
    /// 基于正序成员推导出的稳定合集标题。
    pub title: String,
    /// 基于正序成员推导出的主作者。
    pub artist: String,
    /// 首个正序成员的封面地址。
    pub cover: String,
    /// 当前视图展示成员（受倒序与搜索过滤影响）。
    pub tracks: Vec<Track>,
    /// 全曲库内该合集总成员数。
    pub total_count_in_library: usize,
    /// 当前展示成员总时长（秒）。
    pub total_duration_sec: i64,
    /// 当前展示成员最大加入时间戳。
    pub latest_added_at: i64,
    /// 当前展示成员播放次数总和。
    pub total_play_count: i64,
    /// 是否因分集关键词命中而自动展开。
    pub auto_expanded_by_search: bool,
    /// 是否仅展示搜索命中的部分分集。
    pub showing_matched_only: bool,
}

/// 曲库展示单元：单曲或折叠合集卡。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum LibraryDisplayEntry {
    /// 独立单曲。
    SingleTrack { track: Track },
    /// 聚合合集卡。
    Collection { collection: LibraryCollectionItem },
}

fn non_empty_extra_str<'a>(track: &'a Track, key: &str) -> Option<&'a str> {
    track
        .extra
        .get(key)
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
}

/// 计算曲目的合集归组键；不属于任何合集类别时返回 `None`。
///
/// 优先级：
/// 1. 显式非空 `collectionId` → `col:<collectionId>`
/// 2. 拆章曲目（`isChapter == true`）→ `chapter:<cacheKey>`（缺 `cacheKey` 时回退 `bvid`）
/// 3. B 站非拆章曲目（非空 `bvid`）→ `bvid:<bvid>`
pub fn collection_group_key(track: &Track) -> Option<String> {
    if let Some(custom_id) = non_empty_extra_str(track, "collectionId") {
        return Some(format!("{PREFIX_CUSTOM}{custom_id}"));
    }
    let bvid = track.bvid.trim();
    if track.is_chapter == Some(true) {
        let chapter_key = track
            .cache_key
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .or_else(|| (!bvid.is_empty()).then_some(bvid))?;
        return Some(format!("{PREFIX_CHAPTER}{chapter_key}"));
    }
    if track.source == "bilibili" && !bvid.is_empty() {
        return Some(format!("{PREFIX_MULTI_PART}{bvid}"));
    }
    None
}

/// 由归组键推导合集类别。
pub fn collection_kind_for_key(group_key: &str) -> LibraryCollectionKind {
    if group_key.starts_with(PREFIX_CUSTOM) {
        LibraryCollectionKind::Custom
    } else if group_key.starts_with(PREFIX_CHAPTER) {
        LibraryCollectionKind::Chapters
    } else {
        LibraryCollectionKind::MultiPart
    }
}

/// 对合集内成员按规范顺序排序（支持正/倒序切换）。
///
/// - `Chapters`：`(trimStart ASC, page ASC, addedAt ASC, id ASC)`
/// - `MultiPart` / `Custom`：`(page ASC, addedAt ASC, trimStart ASC, id ASC)`
pub fn sort_collection_members(
    members: &[Track],
    kind: LibraryCollectionKind,
    reverse: bool,
) -> Vec<Track> {
    let mut ordered = members.to_vec();
    ordered.sort_by(|a, b| match kind {
        LibraryCollectionKind::Chapters => a
            .trim_start
            .total_cmp(&b.trim_start)
            .then_with(|| a.page.cmp(&b.page))
            .then_with(|| a.added_at.cmp(&b.added_at))
            .then_with(|| a.id.cmp(&b.id)),
        LibraryCollectionKind::MultiPart | LibraryCollectionKind::Custom => a
            .page
            .cmp(&b.page)
            .then_with(|| a.added_at.cmp(&b.added_at))
            .then_with(|| a.trim_start.total_cmp(&b.trim_start))
            .then_with(|| a.id.cmp(&b.id)),
    });
    if reverse {
        ordered.reverse();
    }
    ordered
}

fn re_trailing_episode_marker() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"[\s\-–—_·/|｜：:（(\[【,，、.。~～]+(?:第\d*|[Pp]\d*|[Ee][Pp]\.?\d*|\d+)$")
            .expect("尾部分集标记正则合法")
    })
}

fn re_trailing_episode_word() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"[\s·:：\-–—_|｜/、,，.。~～]*[第集期章话节Pp]\s*$")
            .expect("尾部分集字正则合法")
    })
}

fn re_trailing_separators() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"[\s\-–—_·/|｜：:（(\[【,，、.。~～]+$").expect("尾分隔符正则合法")
    })
}

fn re_leading_part_noise() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^(?:\s*[Pp]\s*\d{1,4}\s*[·:：\-–—_|｜.．、]?\s*|\s*第\s*\d{1,4}\s*[集期章话节]\s*[·:：\-–—_|｜.．、]?\s*)+",
        )
        .expect("前导分集噪声正则合法")
    })
}

fn re_bracket_tags() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)【[^】]*】|\[[^\]]*\]").expect("括号标签正则合法"))
}

fn re_edge_separators() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^[\s\-–—_·/|｜：:]+|[\s\-–—_·/|｜：:]+$").expect("首尾分隔符正则合法")
    })
}

fn longest_common_prefix_title(titles: &[&str]) -> Option<String> {
    if titles.len() < 2 {
        return None;
    }
    let char_lists: Vec<Vec<char>> = titles.iter().map(|s| s.chars().collect()).collect();
    let mut prefix_len = char_lists[0].len();
    for other in &char_lists[1..] {
        let limit = prefix_len.min(other.len());
        let mut matched = 0usize;
        while matched < limit && char_lists[0][matched] == other[matched] {
            matched += 1;
        }
        prefix_len = matched;
        if prefix_len == 0 {
            return None;
        }
    }
    let mut prefix: String = char_lists[0][..prefix_len].iter().collect();

    // 若公共前缀截断在数字中间（如 "Book_01" vs "Book_02" -> "Book_0"），回退掉残余数字。
    if prefix.chars().last().is_some_and(|ch| ch.is_ascii_digit())
        && char_lists
            .iter()
            .any(|chars| chars.get(prefix_len).is_some_and(|ch| ch.is_ascii_digit()))
    {
        while prefix.chars().last().is_some_and(|ch| ch.is_ascii_digit()) {
            prefix.pop();
        }
    }

    let cleaned = re_trailing_episode_marker().replace(&prefix, "");
    let cleaned = re_trailing_separators().replace(&cleaned, "");
    let cleaned = if re_trailing_episode_word().is_match(&cleaned) {
        re_trailing_episode_word()
            .replace(&cleaned, "")
            .into_owned()
    } else {
        cleaned.into_owned()
    };
    let final_title = re_trailing_separators()
        .replace(&cleaned, "")
        .trim()
        .to_string();

    (final_title.chars().count() >= MIN_COMMON_PREFIX_CHARS).then_some(final_title)
}

/// 清洗单曲标题以作为合集标题兜底：移除前导 `P12`/`第12集`、括号标签与首尾分隔符。
pub fn clean_collection_fallback_title(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let without_part = re_leading_part_noise().replace(trimmed, "");
    let without_tags = re_bracket_tags().replace_all(&without_part, "");
    let cleaned = re_edge_separators().replace_all(&without_tags, "");
    let result = cleaned.trim();
    if result.is_empty() {
        trimmed.to_string()
    } else {
        result.to_string()
    }
}

/// 从**正序排列**的合集成员推导合集标题。
///
/// 优先级：
/// 1. 首个非空 `collectionTitle`
/// 2. 首个非空 `album`
/// 3. 成员标题的最长公共前缀（清洗尾部分集标记与分隔符后字符数 `>= 4`）
/// 4. 首条正序成员清洗后的标题
/// 5. `fallback_bvid`（仍为空时回退 `"未命名合集"`）
pub fn derive_collection_title(forward_members: &[Track], fallback_bvid: &str) -> String {
    if let Some(explicit) = forward_members
        .iter()
        .find_map(|t| non_empty_extra_str(t, "collectionTitle"))
    {
        return explicit.to_string();
    }
    if let Some(album) = forward_members
        .iter()
        .map(|t| t.album.trim())
        .find(|s| !s.is_empty())
    {
        return album.to_string();
    }
    let non_blank_titles: Vec<&str> = forward_members
        .iter()
        .map(|t| t.title.trim())
        .filter(|s| !s.is_empty())
        .collect();
    if non_blank_titles.len() >= 2 {
        if let Some(lcp) = longest_common_prefix_title(&non_blank_titles) {
            return lcp;
        }
    }
    if let Some(first_title) = non_blank_titles.first() {
        let cleaned = clean_collection_fallback_title(first_title);
        if !cleaned.is_empty() {
            return cleaned;
        }
    }
    let fallback = fallback_bvid.trim();
    if !fallback.is_empty() {
        fallback.to_string()
    } else {
        "未命名合集".to_string()
    }
}

fn derive_collection_artist(forward_members: &[Track]) -> String {
    if let Some(preferred) = forward_members.iter().find_map(|t| {
        let trimmed = t.artist.trim();
        (!trimmed.is_empty() && !trimmed.eq_ignore_ascii_case("unknown")).then_some(trimmed)
    }) {
        return preferred.to_string();
    }
    forward_members
        .first()
        .map(|t| t.artist.trim().to_string())
        .unwrap_or_default()
}

fn contains_ignore_case(haystack: &str, needle_lower: &str) -> bool {
    haystack.to_lowercase().contains(needle_lower)
}

fn track_matches_query(track: &Track, query_lower: &str) -> bool {
    contains_ignore_case(&track.title, query_lower)
        || contains_ignore_case(&track.artist, query_lower)
        || contains_ignore_case(&track.album, query_lower)
        || contains_ignore_case(&track.bvid, query_lower)
        || non_empty_extra_str(track, "collectionTitle")
            .is_some_and(|ct| contains_ignore_case(ct, query_lower))
}

struct CollectionItemMeta {
    key: String,
    kind: LibraryCollectionKind,
    title: String,
    artist: String,
    bvid: String,
}

fn build_collection_item(
    meta: CollectionItemMeta,
    all_forward: &[Track],
    display_tracks: Vec<Track>,
    auto_expanded_by_search: bool,
    showing_matched_only: bool,
) -> LibraryCollectionItem {
    let cover = all_forward
        .iter()
        .map(|t| t.cover.trim())
        .find(|s| !s.is_empty())
        .unwrap_or("")
        .to_string();
    let total_duration_sec = display_tracks
        .iter()
        .map(|t| t.duration.max(0))
        .fold(0i64, i64::saturating_add);
    let latest_added_at = display_tracks
        .iter()
        .map(|t| t.added_at)
        .max()
        .unwrap_or(0);
    let total_play_count = display_tracks
        .iter()
        .map(|t| t.play_count.max(0))
        .fold(0i64, i64::saturating_add);
    LibraryCollectionItem {
        key: meta.key,
        kind: meta.kind,
        bvid: meta.bvid,
        title: meta.title,
        artist: meta.artist,
        cover,
        tracks: display_tracks,
        total_count_in_library: all_forward.len(),
        total_duration_sec,
        latest_added_at,
        total_play_count,
        auto_expanded_by_search,
        showing_matched_only,
    }
}

/// 将曲库曲目聚合为单曲与合集卡展示列表并按统一规则排序（纯函数，`BW-053`）。
pub fn group_library_tracks(
    all_tracks: &[Track],
    filtered_tracks: &[Track],
    sort_order: LibrarySortOrder,
    search_query: &str,
    collections_only: bool,
    reversed_collection_keys: &HashSet<String>,
) -> Vec<LibraryDisplayEntry> {
    if all_tracks.is_empty() || filtered_tracks.is_empty() {
        return Vec::new();
    }

    // 1. 全量曲库建立合集门槛（>= 2 首）与稳定正序元数据。
    let mut all_by_key: HashMap<String, Vec<Track>> = HashMap::new();
    let mut key_order: Vec<String> = Vec::new();
    for track in all_tracks {
        let Some(key) = collection_group_key(track) else {
            continue;
        };
        if !all_by_key.contains_key(&key) {
            key_order.push(key.clone());
        }
        all_by_key.entry(key).or_default().push(track.clone());
    }
    let collection_keys: HashSet<String> = all_by_key
        .iter()
        .filter(|(_, members)| members.len() >= MIN_COLLECTION_GROUP_SIZE)
        .map(|(k, _)| k.clone())
        .collect();

    // 2. 将上游已筛选曲目分桶为合集与单曲。
    let mut filtered_by_key: HashMap<String, Vec<Track>> = HashMap::new();
    let mut filtered_key_order: Vec<String> = Vec::new();
    let mut standalone: Vec<Track> = Vec::new();
    for track in filtered_tracks {
        if let Some(key) = collection_group_key(track) {
            if collection_keys.contains(&key) {
                if !filtered_by_key.contains_key(&key) {
                    filtered_key_order.push(key.clone());
                }
                filtered_by_key.entry(key).or_default().push(track.clone());
                continue;
            }
        }
        standalone.push(track.clone());
    }
    let _ = key_order;

    let query_lower = search_query.trim().to_lowercase();
    let mut entries: Vec<LibraryDisplayEntry> = Vec::new();

    // 3. 处理独立单曲。
    if !collections_only {
        for track in standalone {
            if query_lower.is_empty() || track_matches_query(&track, &query_lower) {
                entries.push(LibraryDisplayEntry::SingleTrack { track });
            }
        }
    }

    // 4. 处理合集桶（标题/作者/封面严格基于正序成员推导）。
    for key in filtered_key_order {
        let Some(eligible_raw) = filtered_by_key.remove(&key) else {
            continue;
        };
        if eligible_raw.is_empty() {
            continue;
        }
        let kind = collection_kind_for_key(&key);
        let all_members = all_by_key.get(&key).map(Vec::as_slice).unwrap_or(&[]);
        let all_forward = sort_collection_members(all_members, kind, false);
        let reversed = reversed_collection_keys.contains(&key);
        let eligible_ordered = sort_collection_members(&eligible_raw, kind, reversed);

        let fallback_bvid = all_forward
            .iter()
            .map(|t| t.bvid.trim())
            .find(|s| !s.is_empty())
            .unwrap_or("")
            .to_string();
        let title = derive_collection_title(&all_forward, &fallback_bvid);
        let artist = derive_collection_artist(&all_forward);

        if query_lower.is_empty() {
            if !collections_only && eligible_ordered.len() == 1 {
                entries.push(LibraryDisplayEntry::SingleTrack {
                    track: eligible_ordered.into_iter().next().unwrap(),
                });
            } else {
                entries.push(LibraryDisplayEntry::Collection {
                    collection: build_collection_item(
                        CollectionItemMeta {
                            key,
                            kind,
                            title,
                            artist,
                            bvid: fallback_bvid,
                        },
                        &all_forward,
                        eligible_ordered,
                        false,
                        false,
                    ),
                });
            }
        } else {
            let matches_meta = contains_ignore_case(&title, &query_lower)
                || contains_ignore_case(&artist, &query_lower)
                || (!fallback_bvid.is_empty()
                    && contains_ignore_case(&fallback_bvid, &query_lower));
            if matches_meta {
                entries.push(LibraryDisplayEntry::Collection {
                    collection: build_collection_item(
                        CollectionItemMeta {
                            key,
                            kind,
                            title,
                            artist,
                            bvid: fallback_bvid,
                        },
                        &all_forward,
                        eligible_ordered,
                        false,
                        false,
                    ),
                });
            } else {
                let matched_parts: Vec<Track> = eligible_ordered
                    .into_iter()
                    .filter(|t| track_matches_query(t, &query_lower))
                    .collect();
                if !matched_parts.is_empty() {
                    let showing_matched_only = matched_parts.len() < all_forward.len();
                    entries.push(LibraryDisplayEntry::Collection {
                        collection: build_collection_item(
                            CollectionItemMeta {
                                key,
                                kind,
                                title,
                                artist,
                                bvid: fallback_bvid,
                            },
                            &all_forward,
                            matched_parts,
                            true,
                            showing_matched_only,
                        ),
                    });
                }
            }
        }
    }

    // 5. 统一外层排序。
    match sort_order {
        LibrarySortOrder::AddedDesc => entries.sort_by(|a, b| {
            let av = match a {
                LibraryDisplayEntry::SingleTrack { track } => track.added_at,
                LibraryDisplayEntry::Collection { collection } => collection.latest_added_at,
            };
            let bv = match b {
                LibraryDisplayEntry::SingleTrack { track } => track.added_at,
                LibraryDisplayEntry::Collection { collection } => collection.latest_added_at,
            };
            bv.cmp(&av)
        }),
        LibrarySortOrder::PlayCountDesc => entries.sort_by(|a, b| {
            let av = match a {
                LibraryDisplayEntry::SingleTrack { track } => track.play_count,
                LibraryDisplayEntry::Collection { collection } => collection.total_play_count,
            };
            let bv = match b {
                LibraryDisplayEntry::SingleTrack { track } => track.play_count,
                LibraryDisplayEntry::Collection { collection } => collection.total_play_count,
            };
            bv.cmp(&av)
        }),
        LibrarySortOrder::TitleAsc => entries.sort_by(|a, b| {
            let av = match a {
                LibraryDisplayEntry::SingleTrack { track } => track.title.to_lowercase(),
                LibraryDisplayEntry::Collection { collection } => collection.title.to_lowercase(),
            };
            let bv = match b {
                LibraryDisplayEntry::SingleTrack { track } => track.title.to_lowercase(),
                LibraryDisplayEntry::Collection { collection } => collection.title.to_lowercase(),
            };
            av.cmp(&bv)
        }),
        LibrarySortOrder::DurationDesc => entries.sort_by(|a, b| {
            let av = match a {
                LibraryDisplayEntry::SingleTrack { track } => track.duration,
                LibraryDisplayEntry::Collection { collection } => collection.total_duration_sec,
            };
            let bv = match b {
                LibraryDisplayEntry::SingleTrack { track } => track.duration,
                LibraryDisplayEntry::Collection { collection } => collection.total_duration_sec,
            };
            bv.cmp(&av)
        }),
    }

    entries
}

/// 统一 `cid` 补齐逻辑（供桌面 `handlers/library.rs` 与 Android `biliwave-ffi` 共用，`BW-053`）：
///
/// - 跨 BV 合集条目（`collection_id.is_some()`）：`item.page` 表示合集集序，默认取解析结果首项（P1）补齐 `cid`，
///   并仅回填缺失的标题/歌手/专辑/封面/时长/来源链接，不覆盖合集原有集序与自定义标题；
/// - 普通多 P / 单曲条目（`collection_id.is_none()`）：按 `item.page` 精确匹配对应分 P（找不到回退首项）补齐 `cid` 与元数据。
pub fn apply_cid_backfill(item: &mut TrackImportItem, resolved_items: &[ResolvedItem]) -> bool {
    let is_collection_item = item
        .collection_id
        .as_deref()
        .is_some_and(|s| !s.trim().is_empty());
    let chosen = if is_collection_item {
        resolved_items.first()
    } else if item.page > 0 {
        resolved_items
            .iter()
            .find(|candidate| candidate.page == item.page)
            .or_else(|| resolved_items.first())
    } else {
        resolved_items.first()
    };
    let Some(resolved) = chosen else {
        return false;
    };

    item.source = resolved.source.clone();
    item.bvid = resolved.bvid.clone();
    item.cid = resolved.cid;

    if is_collection_item {
        if item.page <= 0 {
            item.page = resolved.page;
        }
        if (item.title.trim().is_empty() || item.title == "Untitled") && !resolved.title.is_empty()
        {
            item.title = resolved.title.clone();
        }
        if (item.artist.trim().is_empty() || item.artist == "Unknown")
            && !resolved.artist.is_empty()
        {
            item.artist = resolved.artist.clone();
        }
        if item.album.trim().is_empty() {
            if let Some(album) = &resolved.album {
                item.album = album.clone();
            }
        }
        if item.cover.trim().is_empty() && !resolved.cover.is_empty() {
            item.cover = resolved.cover.clone();
        }
        if item.duration <= 0 && resolved.duration > 0 {
            item.duration = resolved.duration;
        }
        if item.source_url.trim().is_empty() && !resolved.source_url.is_empty() {
            item.source_url = resolved.source_url.clone();
        }
    } else {
        item.page = resolved.page;
        if !resolved.title.is_empty() {
            item.title = resolved.title.clone();
        }
        if !resolved.artist.is_empty() {
            item.artist = resolved.artist.clone();
        }
        if item.album.trim().is_empty() {
            if let Some(album) = &resolved.album {
                item.album = album.clone();
            }
        }
        if !resolved.cover.is_empty() {
            item.cover = resolved.cover.clone();
        }
        if resolved.duration > 0 {
            item.duration = resolved.duration;
        }
        if !resolved.source_url.is_empty() {
            item.source_url = resolved.source_url.clone();
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeMap;

    fn mk_track(id: &str, bvid: &str, page: i64, title: &str) -> Track {
        Track {
            id: id.to_string(),
            source: "bilibili".to_string(),
            bvid: bvid.to_string(),
            cid: page * 100,
            page,
            title: title.to_string(),
            artist: "音乐UP".to_string(),
            duration: 200,
            added_at: 1000 + page,
            ..Track::default()
        }
    }

    #[test]
    fn bw021_bw053_chapter_group_key_uses_cache_key_to_separate_multipart_chapters() {
        let mut p1_ch1 = mk_track("tr_p1_c1", "BV1MULTI0001", 1, "P1第一章");
        p1_ch1.is_chapter = Some(true);
        p1_ch1.cache_key = Some("tr_parent_p1".to_string());

        let mut p2_ch1 = mk_track("tr_p2_c1", "BV1MULTI0001", 2, "P2第一章");
        p2_ch1.is_chapter = Some(true);
        p2_ch1.cache_key = Some("tr_parent_p2".to_string());

        assert_eq!(
            collection_group_key(&p1_ch1).as_deref(),
            Some("chapter:tr_parent_p1")
        );
        assert_eq!(
            collection_group_key(&p2_ch1).as_deref(),
            Some("chapter:tr_parent_p2")
        );

        // 缺少 cache_key 时兼容旧数据回退至 chapter:<bvid>。
        let mut legacy_ch = mk_track("tr_legacy", "BV1OLD000001", 1, "旧章节");
        legacy_ch.is_chapter = Some(true);
        legacy_ch.cache_key = None;
        assert_eq!(
            collection_group_key(&legacy_ch).as_deref(),
            Some("chapter:BV1OLD000001")
        );
    }

    #[test]
    fn bw053_reverse_order_never_changes_derived_title_and_lcp_strips_episode_markers() {
        let t1 = mk_track("tr_1", "BV1BOOK00001", 1, "三体广播剧 - 第01集");
        let t2 = mk_track("tr_2", "BV1BOOK00001", 2, "三体广播剧 - 第02集");
        let all = vec![t2.clone(), t1.clone()];

        let forward = group_library_tracks(
            &all,
            &all,
            LibrarySortOrder::AddedDesc,
            "",
            false,
            &HashSet::new(),
        );
        let reversed_set: HashSet<String> = ["bvid:BV1BOOK00001".to_string()].into_iter().collect();
        let reversed = group_library_tracks(
            &all,
            &all,
            LibrarySortOrder::AddedDesc,
            "",
            false,
            &reversed_set,
        );

        let (LibraryDisplayEntry::Collection { collection: f }, LibraryDisplayEntry::Collection { collection: r }) =
            (&forward[0], &reversed[0])
        else {
            panic!("应归组为合集卡");
        };
        assert_eq!(f.title, "三体广播剧");
        assert_eq!(r.title, "三体广播剧", "倒序展示不得改变合集标题");
        assert_eq!(f.tracks[0].id, "tr_1");
        assert_eq!(r.tracks[0].id, "tr_2");

        // 数字截断回退测试："History_01" vs "History_02" -> "History"
        let n1 = mk_track("tr_n1", "BV1NUM000001", 1, "History_01");
        let n2 = mk_track("tr_n2", "BV1NUM000001", 2, "History_02");
        assert_eq!(derive_collection_title(&[n1, n2], "BV1NUM000001"), "History");
    }

    #[test]
    fn bw053_search_distinguishes_collection_meta_hit_vs_part_only_hit() {
        let mut p1 = mk_track("tr_1", "BV1ALBUM0001", 1, "晴天");
        p1.album = "叶惠美精选".to_string();
        let mut p2 = mk_track("tr_2", "BV1ALBUM0001", 2, "东风破");
        p2.album = "叶惠美精选".to_string();
        let all = vec![p1, p2];

        // 命中合集名：保留全部分集且不自动展开。
        let meta_hit = group_library_tracks(
            &all,
            &all,
            LibrarySortOrder::AddedDesc,
            "叶惠美",
            false,
            &HashSet::new(),
        );
        let LibraryDisplayEntry::Collection { collection } = &meta_hit[0] else {
            panic!("期望合集命中");
        };
        assert_eq!(collection.tracks.len(), 2);
        assert!(!collection.auto_expanded_by_search);
        assert!(!collection.showing_matched_only);

        // 仅命中单集名：仅展示匹配集且 auto_expanded_by_search = true。
        let part_hit = group_library_tracks(
            &all,
            &all,
            LibrarySortOrder::AddedDesc,
            "东风破",
            false,
            &HashSet::new(),
        );
        let LibraryDisplayEntry::Collection { collection } = &part_hit[0] else {
            panic!("期望分集命中");
        };
        assert_eq!(collection.tracks.len(), 1);
        assert_eq!(collection.tracks[0].title, "东风破");
        assert!(collection.auto_expanded_by_search);
        assert!(collection.showing_matched_only);
    }

    #[test]
    fn bw053_apply_cid_backfill_matches_multipart_page_and_preserves_collection_index() {
        let resolved = vec![
            ResolvedItem {
                source: "bilibili".to_string(),
                bvid: "BV1MP0000001".to_string(),
                cid: 111,
                page: 1,
                title: "第一P".to_string(),
                artist: "UP主".to_string(),
                album: Some("合集名".to_string()),
                cover: "https://i0.hdslb.com/c.jpg".to_string(),
                duration: 180,
                source_url: "https://www.bilibili.com/video/BV1MP0000001?p=1".to_string(),
                collection_id: None,
                collection_title: None,
            },
            ResolvedItem {
                source: "bilibili".to_string(),
                bvid: "BV1MP0000001".to_string(),
                cid: 222,
                page: 2,
                title: "第二P".to_string(),
                artist: "UP主".to_string(),
                album: Some("合集名".to_string()),
                cover: "https://i0.hdslb.com/c.jpg".to_string(),
                duration: 240,
                source_url: "https://www.bilibili.com/video/BV1MP0000001?p=2".to_string(),
                collection_id: None,
                collection_title: None,
            },
        ];

        // 多 P 条目按 page=2 精准补齐 cid=222。
        let mut mp_item = TrackImportItem {
            bvid: "BV1MP0000001".to_string(),
            cid: 0,
            page: 2,
            ..TrackImportItem::default()
        };
        assert!(apply_cid_backfill(&mut mp_item, &resolved));
        assert_eq!(mp_item.cid, 222);
        assert_eq!(mp_item.page, 2);
        assert_eq!(mp_item.title, "第二P");

        // 跨 BV 合集条目 page=5 为合集序号，应取 P1 cid=111 且保留 page=5 与原自定义标题。
        let mut col_item = TrackImportItem {
            bvid: "BV1MP0000001".to_string(),
            cid: 0,
            page: 5,
            title: "合集第5集".to_string(),
            collection_id: Some("bili_season_10".to_string()),
            collection_title: Some("官方合集".to_string()),
            ..TrackImportItem::default()
        };
        assert!(apply_cid_backfill(&mut col_item, &resolved));
        assert_eq!(col_item.cid, 111);
        assert_eq!(col_item.page, 5);
        assert_eq!(col_item.title, "合集第5集");

        // 显式 collectionId 优先归组为 Custom。
        let mut custom = mk_track("tr_c1", "BV1X", 1, "单集");
        let mut extra = BTreeMap::new();
        extra.insert("collectionId".to_string(), Value::String("season_1".to_string()));
        custom.extra = extra;
        assert_eq!(
            collection_group_key(&custom).as_deref(),
            Some("col:season_1")
        );
        assert_eq!(
            collection_kind_for_key("col:season_1"),
            LibraryCollectionKind::Custom
        );
    }
}
