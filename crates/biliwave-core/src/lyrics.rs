//! 双语歌词系统：LRC/SRT/纯文本解析、候选评分、磁盘缓存与多源检索。
//!
//! `LyricsService` 支持自定义 B 站/网易云/LRCLIB 基础地址，可完全离线测试。

use std::cmp::Ordering;
use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use tokio::sync::Semaphore;
use tokio::task::JoinSet;
use tokio::time::Instant;

use crate::bilibili::{
    api_url, build_default_http_client, string_params, BiliHeaders, BuvidCache, BILI_USER_AGENT,
};
use crate::cache::is_safe_cache_key;
use crate::error::CoreError;
use crate::library::{default_priority_ups, smart_clean_meta, PriorityUp, Settings, Track};
use crate::paths::AppPaths;
use crate::util::{
    collapse_whitespace, json_get, json_to_f64, json_to_i64, json_truthy, python_quote,
    python_round_int, python_round_to, write_file_atomic,
};
use crate::wbi::{derive_mixin_key, sign_wbi_params, WbiKeyCache};

/// 网易云/LRCLIB 候选检索单次调用默认总时间预算（10 秒）。
pub const DEFAULT_LYRIC_SEARCH_BUDGET: Duration = Duration::from_secs(10);
/// B 站 CC/AI 字幕拉取单次调用默认总时间预算（9 秒，`BW-022`）。
pub const DEFAULT_BILI_SUBTITLE_BUDGET: Duration = Duration::from_secs(9);
/// 歌词候选拉取最大并发度。
const MAX_LYRIC_SEARCH_CONCURRENCY: usize = 4;

/// 单行歌词条目（JSON 字段与基线一致：`time`/`text`/`trans`）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LyricLine {
    /// 时间戳（秒）。
    pub time: f64,
    /// 原文歌词。
    pub text: String,
    /// 译文歌词（无译文为空串）。
    #[serde(default)]
    pub trans: String,
}

/// 曲目歌词结果/磁盘缓存文档。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LyricPayload {
    /// 歌词行列表。
    #[serde(default)]
    pub lines: Vec<LyricLine>,
    /// 来源描述。
    #[serde(default)]
    pub source: String,
    /// 时间偏移（秒）。
    #[serde(default)]
    pub offset: f64,
    /// 是否为用户自定义粘贴或手动选词保存的歌词（`BW-016`）。
    #[serde(rename = "isCustom", default)]
    pub is_custom: bool,
}

impl LyricPayload {
    /// 转换为 JSON 值。
    pub fn to_value(&self) -> Value {
        serde_json::to_value(self).unwrap_or(Value::Null)
    }
}

/// 歌词候选（字段形状对齐基线多源候选列表）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LyricCandidate {
    /// 候选唯一 id（如 `bili:zh-CN`、`netease:123`、`lrclib:456`）。
    pub id: String,
    /// 来源提供者：`bili_ai` / `bili_cc` / `netease` / `lrclib`。
    pub provider: String,
    /// 是否为 B 站 AI 字幕（仅 B 站候选输出该字段）。
    #[serde(rename = "isAi", default, skip_serializing_if = "Option::is_none")]
    pub is_ai: Option<bool>,
    /// 候选标题。
    pub title: String,
    /// 候选歌手/说明。
    pub artist: String,
    /// 时长（秒，整数；仅网易云/LRCLIB 输出）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub duration: Option<i64>,
    /// 歌词行数。
    #[serde(rename = "lineCount")]
    pub line_count: usize,
    /// 是否含译文。
    #[serde(rename = "hasTrans")]
    pub has_trans: bool,
    /// 匹配评分。
    pub score: f64,
    /// 来源展示文案。
    pub source: String,
    /// 歌词行列表。
    pub lines: Vec<LyricLine>,
    /// 前两行预览（仅候选列表接口输出）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preview: Option<String>,
}

/// 候选列表检索响应。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LyricSearchResponse {
    /// 合并后的候选列表（网易云 → LRCLIB → B 站字幕）。
    pub candidates: Vec<LyricCandidate>,
    /// 本次检索使用的关键词列表。
    pub queries: Vec<String>,
}

/// 歌词多源检索基础地址（支持替换为本地回环桩做离线测试）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LyricsEndpoints {
    /// B 站 API 主域（默认 `https://api.bilibili.com`）。
    pub bilibili_api: String,
    /// 网易云音乐域（默认 `https://music.163.com`）。
    pub netease_api: String,
    /// LRCLIB 域（默认 `https://lrclib.net`）。
    pub lrclib_api: String,
}

impl Default for LyricsEndpoints {
    fn default() -> Self {
        Self {
            bilibili_api: "https://api.bilibili.com".to_string(),
            netease_api: "https://music.163.com".to_string(),
            lrclib_api: "https://lrclib.net".to_string(),
        }
    }
}

impl LyricsEndpoints {
    /// 指定三源基础地址。
    pub fn new(
        bilibili_api: impl Into<String>,
        netease_api: impl Into<String>,
        lrclib_api: impl Into<String>,
    ) -> Self {
        Self {
            bilibili_api: bilibili_api.into(),
            netease_api: netease_api.into(),
            lrclib_api: lrclib_api.into(),
        }
    }
}

fn re_lrc_timestamp() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\[(\d{1,3}):(\d{2})(?:[.:](\d+))?\]").expect("LRC 时间戳正则合法")
    })
}

fn re_lrc_offset_tag() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\[offset\s*:\s*([+-]?\d+)\]").expect("LRC offset 正则合法"))
}

fn re_srt_timestamp() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(\d{1,2}):(\d{2}):(\d{2})[,.](\d+)\s*-->").expect("SRT 时间戳正则合法")
    })
}

fn re_lrc_detect() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\[\d{1,3}:\d{2}(?:[.:]\d+)?\]").expect("LRC 检测正则合法")
    })
}

fn re_srt_detect() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\d{1,2}:\d{2}:\d{2}[,.]\d+\s*-->").expect("SRT 检测正则合法")
    })
}

fn parse_fractional_seconds(raw: Option<&str>) -> f64 {
    let Some(digits) = raw.filter(|value| !value.is_empty()) else {
        return 0.0;
    };
    let capped = &digits[..digits.len().min(9)];
    let value = capped.parse::<u64>().unwrap_or(0) as f64;
    value / 10f64.powi(capped.len() as i32)
}

fn parse_lrc_map(text: &str) -> Vec<(f64, String)> {
    let timestamp_re = re_lrc_timestamp();
    let offset_re = re_lrc_offset_tag();
    let mut offset_sec = 0.0f64;
    for line in text.lines() {
        if let Some(caps) = offset_re.captures(line) {
            if let Some(ms) = caps.get(1).and_then(|m| m.as_str().parse::<i64>().ok()) {
                offset_sec = ms as f64 / 1000.0;
            }
        }
    }

    let mut out: Vec<(f64, String)> = Vec::new();
    for line in text.lines() {
        let mut matched = false;
        let mut times: Vec<f64> = Vec::new();
        for captures in timestamp_re.captures_iter(line) {
            matched = true;
            let mm = captures
                .get(1)
                .and_then(|m| m.as_str().parse::<i64>().ok())
                .unwrap_or(0);
            let ss = captures
                .get(2)
                .and_then(|m| m.as_str().parse::<i64>().ok())
                .unwrap_or(0);
            let frac = parse_fractional_seconds(captures.get(3).map(|m| m.as_str()));
            // 按标准 LRC `[offset:ms]` 语义：正值提前显示（时间戳减去 offset），负值延后显示。
            let adjusted = (mm as f64 * 60.0 + ss as f64 + frac - offset_sec).max(0.0);
            let time = python_round_to(adjusted, 3);
            times.push(time);
        }
        if !matched {
            continue;
        }
        let content = timestamp_re.replace_all(line, "").trim().to_string();
        if content.is_empty() {
            continue;
        }
        for time in times {
            out.push((time, content.clone()));
        }
    }
    out.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(Ordering::Equal));
    out
}

/// 解析 LRC 原文与译文（支持 `[offset:ms]`、无译文串时合并同时间戳双语粘贴行、且每条译文仅匹配最近一条原文不复用，`BW-022`）。
pub fn parse_lrc_lines(lrc_text: &str, trans_text: &str) -> Vec<LyricLine> {
    let main_lines = parse_lrc_map(lrc_text);
    let trans_lines = parse_lrc_map(trans_text);

    // 当未提供独立译文文本时，合并同时间戳的连续双语粘贴行，避免丢原文或拆成两行。
    if trans_lines.is_empty() {
        let mut merged: Vec<LyricLine> = Vec::with_capacity(main_lines.len());
        for (time, text) in main_lines {
            if let Some(last) = merged.last_mut() {
                if (last.time - time).abs() < 0.001 {
                    if text == last.text {
                        continue;
                    }
                    if last.trans.is_empty() {
                        last.trans = text;
                    } else if last.trans != text {
                        last.trans.push_str(" / ");
                        last.trans.push_str(&text);
                    }
                    continue;
                }
            }
            merged.push(LyricLine {
                time,
                text,
                trans: String::new(),
            });
        }
        return merged;
    }

    let mut used_trans = vec![false; trans_lines.len()];
    let mut result = Vec::with_capacity(main_lines.len());
    for (main_idx, (time, text)) in main_lines.iter().enumerate() {
        let time = *time;
        let idx = trans_lines.partition_point(|(ts, _)| *ts < time);

        // 向左查找最近的未使用译文（同时间戳时优先最早条目）。
        let mut left_candidate: Option<usize> = None;
        let mut l = idx;
        while l > 0 {
            l -= 1;
            if (time - trans_lines[l].0).abs() >= 0.45 {
                break;
            }
            if !used_trans[l] {
                let target_ts = trans_lines[l].0;
                let mut earliest = l;
                while earliest > 0 && trans_lines[earliest - 1].0 == target_ts {
                    earliest -= 1;
                }
                while earliest <= l && used_trans[earliest] {
                    earliest += 1;
                }
                if earliest <= l {
                    left_candidate = Some(earliest);
                }
                break;
            }
        }

        // 向右查找最近的未使用译文。
        let mut right_candidate: Option<usize> = None;
        let mut r = idx;
        while r < trans_lines.len() {
            if (trans_lines[r].0 - time).abs() >= 0.45 {
                break;
            }
            if !used_trans[r] {
                right_candidate = Some(r);
                break;
            }
            r += 1;
        }

        let best_idx = match (left_candidate, right_candidate) {
            (Some(li), Some(ri)) => {
                if (trans_lines[li].0 - time).abs() <= (trans_lines[ri].0 - time).abs() {
                    Some(li)
                } else {
                    Some(ri)
                }
            }
            (Some(li), None) => Some(li),
            (None, Some(ri)) => Some(ri),
            (None, None) => None,
        };

        let mut trans = String::new();
        if let Some(chosen) = best_idx {
            let chosen_ts = trans_lines[chosen].0;
            let cur_dist = (chosen_ts - time).abs();
            // 若下一条原文严格更接近该译文，则让给下一条原文，避免抢占与重复复用。
            let next_is_closer = main_lines
                .get(main_idx + 1)
                .is_some_and(|(next_time, _)| {
                    let next_dist = (chosen_ts - *next_time).abs();
                    next_dist < 0.45 && next_dist + 1e-6 < cur_dist
                });
            if !next_is_closer {
                used_trans[chosen] = true;
                trans = trans_lines[chosen].1.clone();
            }
        }

        result.push(LyricLine {
            time,
            text: text.clone(),
            trans,
        });
    }
    result
}

fn re_srt_block_split() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\r?\n[ \t]*\r?\n+").expect("SRT 分块正则合法"))
}

/// 解析 SRT 字幕块，多行正文首行原文、其余以空格连接为译文，并按时间戳排序（`CD-14`）。
pub fn parse_srt_lines(srt_text: &str) -> Vec<LyricLine> {
    let trimmed = srt_text.trim();
    if trimmed.is_empty() {
        return Vec::new();
    }
    let timestamp_re = re_srt_timestamp();
    let mut out = Vec::new();
    for block in re_srt_block_split().split(trimmed) {
        let rows: Vec<String> = block
            .lines()
            .map(|row| row.trim().to_string())
            .filter(|row| !row.is_empty())
            .collect();
        if rows.is_empty() {
            continue;
        }
        let mut time: Option<f64> = None;
        let mut text_start = 0usize;
        for (index, row) in rows.iter().take(2).enumerate() {
            if let Some(captures) = timestamp_re.captures(row) {
                let hh = captures
                    .get(1)
                    .and_then(|m| m.as_str().parse::<i64>().ok())
                    .unwrap_or(0);
                let mm = captures
                    .get(2)
                    .and_then(|m| m.as_str().parse::<i64>().ok())
                    .unwrap_or(0);
                let ss = captures
                    .get(3)
                    .and_then(|m| m.as_str().parse::<i64>().ok())
                    .unwrap_or(0);
                let frac = parse_fractional_seconds(captures.get(4).map(|m| m.as_str()));
                time = Some(python_round_to(
                    hh as f64 * 3600.0 + mm as f64 * 60.0 + ss as f64 + frac,
                    3,
                ));
                text_start = index + 1;
                break;
            }
        }
        let Some(time) = time else {
            continue;
        };
        let body = &rows[text_start..];
        if body.is_empty() {
            continue;
        }
        let trans = if body.len() > 1 {
            body[1..].join(" ")
        } else {
            String::new()
        };
        out.push(LyricLine {
            time,
            text: body[0].clone(),
            trans,
        });
    }
    out.sort_by(|a, b| a.time.partial_cmp(&b.time).unwrap_or(Ordering::Equal));
    out
}

/// 解析自定义歌词输入（自动识别 LRC / SRT / 纯文本均匀滚动）。
pub fn parse_custom_lyrics_input(raw_text: &str, duration: f64) -> (Vec<LyricLine>, String) {
    let txt = raw_text.trim();
    if txt.is_empty() {
        return (Vec::new(), "自定义歌词".to_string());
    }
    if re_lrc_detect().is_match(txt) {
        return (
            parse_lrc_lines(txt, ""),
            "自定义 LRC 歌词".to_string(),
        );
    }
    if re_srt_detect().is_match(txt) {
        return (parse_srt_lines(txt), "自定义 SRT 字幕".to_string());
    }
    let raw_rows: Vec<&str> = txt
        .lines()
        .map(str::trim)
        .filter(|row| !row.is_empty())
        .collect();
    if raw_rows.is_empty() {
        return (Vec::new(), "自定义文本歌词".to_string());
    }
    let span = (duration - 6.0)
        .max(raw_rows.len() as f64 * 3.2)
        .max(20.0);
    let step = span / raw_rows.len() as f64;
    let lines = raw_rows
        .iter()
        .enumerate()
        .map(|(index, row)| LyricLine {
            time: python_round_to(2.0 + index as f64 * step, 2),
            text: (*row).to_string(),
            trans: String::new(),
        })
        .collect();
    (
        lines,
        "自定义文本歌词（均匀滚动）".to_string(),
    )
}

fn re_noisy_tag() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"【[^】]*】|\[[^\]]*\]").expect("标签正则合法"))
}

fn re_paren_by() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"（\s*(?:by|BY|By|翻唱|原唱|中字|歌词|无损)[^）]*）")
            .expect("括号 by 正则合法")
    })
}

fn re_paren_credit() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\(\s*(?:feat\.?|ft\.?|cv\.?|ver\.?|by)[^)]*\)")
            .expect("括号 credit 正则合法")
    })
}

fn re_feat_inline() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)(?:feat\.?|ft\.?)\s*[^/\-|｜(（【\[]+")
            .expect("feat 行内正则合法")
    })
}

fn re_parts_split() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[/|｜]|(?:\s+[-–—]\s+)").expect("分隔符正则合法"))
}

fn re_by_artist() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?:by|BY|By)[:：\s]+([^\s（）()【】]+)").expect("by 歌手正则合法")
    })
}

fn trim_candidate_chars(input: &str) -> &str {
    input.trim_matches(|ch: char| " -–—|｜·:：".contains(ch))
}

/// 从杂乱 B 站标题提取最多 6 个去重歌词检索关键词（使用默认优先 UP 过滤集）。
pub fn extract_lyric_queries(raw_title: &str, raw_artist: &str) -> Vec<String> {
    extract_lyric_queries_with_priority_ups(raw_title, raw_artist, &default_priority_ups())
}

/// 从杂乱 B 站标题提取最多 6 个去重歌词检索关键词，动态剥离 `priority_ups` 中的 UP 名（`BW-094`）。
pub fn extract_lyric_queries_with_priority_ups(
    raw_title: &str,
    raw_artist: &str,
    priority_ups: &[PriorityUp],
) -> Vec<String> {
    let (song, singer) = smart_clean_meta(raw_title, raw_artist);
    let singer_lower = singer.to_lowercase();
    let generic_placeholders = ["本地音乐", "b站音乐人", "b站up主"];
    let is_priority_up_name = priority_ups.iter().any(|up| {
        let name = up.name.trim();
        !name.is_empty() && name.to_lowercase() == singer_lower
    });
    let clean_singer = if generic_placeholders.contains(&singer_lower.as_str()) || is_priority_up_name {
        String::new()
    } else {
        singer.clone()
    };

    let stripped = re_noisy_tag().replace_all(raw_title, " ");
    let stripped = re_paren_by().replace_all(&stripped, " ");
    let stripped = re_paren_credit().replace_all(&stripped, " ");
    let stripped = re_feat_inline().replace_all(&stripped, " ");
    let parts: Vec<String> = re_parts_split()
        .split(&stripped)
        .map(trim_candidate_chars)
        .filter(|part| !part.is_empty())
        .map(str::to_string)
        .collect();

    let by_artist = re_by_artist()
        .captures(raw_title)
        .and_then(|captures| captures.get(1))
        .map(|matched| matched.as_str().trim().to_string())
        .unwrap_or_default();

    let noisy_songs = [
        "原唱版", "翻唱版", "完整版", "官方版", "纯享版", "高音质", "现场版", "live", "mv",
    ];
    let is_noisy_song = |value: &str| noisy_songs.contains(&value.to_lowercase().as_str());

    let mut candidates: Vec<String> = Vec::new();
    if !song.is_empty()
        && !is_noisy_song(&song)
        && (!by_artist.is_empty() || !clean_singer.is_empty())
    {
        let second = if !by_artist.is_empty() {
            by_artist.as_str()
        } else {
            clean_singer.as_str()
        };
        candidates.push(format!("{song} {second}").trim().to_string());
    }
    if !song.is_empty() && !is_noisy_song(&song) {
        candidates.push(song.clone());
    }
    for part in &parts {
        if part.chars().count() >= 2 && !is_noisy_song(part) {
            if !by_artist.is_empty() {
                candidates.push(format!("{part} {by_artist}"));
            }
            candidates.push(part.clone());
        }
    }
    if !clean_singer.is_empty()
        && !parts.is_empty()
        && !is_noisy_song(&parts[0])
    {
        candidates.push(format!("{} {}", parts[0], clean_singer));
    }

    let mut seen: HashSet<String> = HashSet::new();
    let mut out = Vec::new();
    for query in candidates {
        let normalized = collapse_whitespace(&query);
        if !normalized.is_empty() && seen.insert(normalized.to_lowercase()) {
            out.push(normalized);
            if out.len() == 6 {
                break;
            }
        }
    }
    out
}

fn re_norm_lyric() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"[\s\-–—_·•.,!?！？。，、/｜|()（）\[\]【】'"`~～:：]+"#)
            .expect("歌词归一化正则合法")
    })
}

fn norm_lyric_text(input: &str) -> String {
    re_norm_lyric()
        .replace_all(&input.to_lowercase(), "")
        .into_owned()
}

fn char_len(input: &str) -> usize {
    input.chars().count()
}

/// 计算候选歌曲名与曲目/检索关键词的相似度评分（0.0–1.0）。
pub fn score_lyric_candidate(
    track_title: &str,
    track_artist: &str,
    queries: &[String],
    cand_name: &str,
    cand_artist: &str,
) -> f64 {
    let cn = norm_lyric_text(cand_name);
    let ca = norm_lyric_text(cand_artist);
    if cn.is_empty() {
        return 0.0;
    }
    let mut refs: Vec<String> = queries.iter().map(|q| norm_lyric_text(q)).collect();
    refs.push(norm_lyric_text(track_title));
    refs.retain(|reference| !reference.is_empty());

    let mut best = 0.0f64;
    for reference in &refs {
        if cn == *reference {
            best = best.max(1.0);
        } else if char_len(&cn) >= 2 && (reference.contains(&cn) || cn.contains(reference)) {
            let min_len = char_len(&cn).min(char_len(reference));
            let max_len = char_len(&cn).max(char_len(reference)).max(1);
            let ratio = min_len as f64 / max_len as f64;
            best = best.max(0.55 + 0.4 * ratio);
        } else {
            let cn_s = cn.replace('愛', "爱");
            let r_s = reference.replace('愛', "爱");
            if cn_s == r_s {
                best = best.max(0.98);
            } else if char_len(&cn_s) >= 2
                && (r_s.contains(&cn_s) || cn_s.contains(&r_s))
            {
                best = best.max(0.72);
            } else {
                let set_c: HashSet<char> = cn_s.chars().collect();
                let set_r: HashSet<char> = r_s.chars().collect();
                let inter = set_c.intersection(&set_r).count();
                if inter >= 2 {
                    best = best.max(0.45 * (inter as f64 / set_c.len().max(1) as f64));
                }
            }
        }
    }
    let ta = norm_lyric_text(track_artist);
    let tt = norm_lyric_text(track_title);
    if !ca.is_empty() && (tt.contains(&ca) || (!ta.is_empty() && ta.contains(&ca))) {
        best = (best + 0.18).min(1.0);
    }
    python_round_to(best, 3)
}

/// 歌词磁盘缓存管理器（`{track_id}.json` 与 `{track_id}.custom.json`）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LyricCache {
    dir: PathBuf,
}

impl LyricCache {
    /// 由歌词缓存目录构造。
    pub fn new(cache_lyric_dir: impl Into<PathBuf>) -> Self {
        Self {
            dir: cache_lyric_dir.into(),
        }
    }

    /// 由应用路径集合构造（使用 `cache_lyric_dir`）。
    pub fn from_paths(paths: &AppPaths) -> Self {
        Self::new(paths.cache_lyric_dir())
    }

    /// 缓存目录。
    pub fn dir(&self) -> &Path {
        &self.dir
    }

    /// 常规歌词缓存文件路径 `{track_id}.json`。
    pub fn normal_file(&self, track_id: &str) -> PathBuf {
        self.dir.join(format!("{track_id}.json"))
    }

    /// 自定义歌词缓存文件路径 `{track_id}.custom.json`。
    pub fn custom_file(&self, track_id: &str) -> PathBuf {
        self.dir.join(format!("{track_id}.custom.json"))
    }

    /// 带路径穿越校验的常规歌词缓存文件路径。
    pub fn try_normal_file(&self, track_id: &str) -> Result<PathBuf, CoreError> {
        ensure_safe_track_id(track_id)?;
        Ok(self.normal_file(track_id))
    }

    /// 带路径穿越校验的自定义歌词缓存文件路径。
    pub fn try_custom_file(&self, track_id: &str) -> Result<PathBuf, CoreError> {
        ensure_safe_track_id(track_id)?;
        Ok(self.custom_file(track_id))
    }

    fn read_payload(&self, path: &Path) -> Option<LyricPayload> {
        let text = fs::read_to_string(path).ok()?;
        serde_json::from_str::<LyricPayload>(&text).ok()
    }

    /// 读取常规歌词缓存（非法 `track_id` 直接返回 `None`）。
    pub fn read_normal(&self, track_id: &str) -> Option<LyricPayload> {
        let path = self.try_normal_file(track_id).ok()?;
        self.read_payload(&path)
    }

    /// 读取自定义歌词缓存（非法 `track_id` 直接返回 `None`；读取结果恒标 `is_custom = true`）。
    pub fn read_custom(&self, track_id: &str) -> Option<LyricPayload> {
        let path = self.try_custom_file(track_id).ok()?;
        let mut payload = self.read_payload(&path)?;
        payload.is_custom = true;
        Some(payload)
    }

    /// 按基线优先级读取缓存：自定义文件优先且不限行数；常规文件需至少 4 行。
    pub fn read_cached(&self, track_id: &str) -> Option<LyricPayload> {
        if !is_safe_cache_key(track_id) {
            return None;
        }
        if let Some(payload) = self.read_custom(track_id) {
            return Some(payload);
        }
        let payload = self.read_normal(track_id)?;
        if payload.lines.len() >= 4 {
            Some(payload)
        } else {
            None
        }
    }

    fn write_payload(&self, path: &Path, payload: &LyricPayload) -> Result<(), CoreError> {
        let text = serde_json::to_string(payload)
            .map_err(|err| CoreError::parse(format!("歌词缓存序列化失败：{err}")))?;
        write_file_atomic(path, text.as_bytes())
    }

    /// 原子写入常规歌词缓存（强制校验 `track_id` 防止路径穿越）。
    pub fn write(&self, track_id: &str, payload: &LyricPayload) -> Result<(), CoreError> {
        let path = self.try_normal_file(track_id)?;
        self.write_payload(&path, payload)
    }

    /// 原子写入自定义歌词缓存（强制校验 `track_id` 防止路径穿越）。
    pub fn write_custom(&self, track_id: &str, payload: &LyricPayload) -> Result<(), CoreError> {
        let path = self.try_custom_file(track_id)?;
        self.write_payload(&path, payload)
    }

    fn remove_if_exists(path: &Path) -> Result<(), CoreError> {
        match fs::remove_file(path) {
            Ok(()) => Ok(()),
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(err) => Err(CoreError::io(path, err)),
        }
    }

    /// 删除自定义歌词缓存（不存在视为成功；非法 `track_id` 返回参数错误）。
    pub fn delete_custom(&self, track_id: &str) -> Result<(), CoreError> {
        let path = self.try_custom_file(track_id)?;
        Self::remove_if_exists(&path)
    }

    /// 删除常规与自定义歌词缓存（不存在视为成功；非法 `track_id` 返回参数错误）。
    pub fn delete(&self, track_id: &str) -> Result<(), CoreError> {
        let normal = self.try_normal_file(track_id)?;
        let custom = self.try_custom_file(track_id)?;
        Self::remove_if_exists(&normal)?;
        Self::remove_if_exists(&custom)
    }
}

fn ensure_safe_track_id(track_id: &str) -> Result<(), CoreError> {
    if is_safe_cache_key(track_id) {
        Ok(())
    } else {
        Err(CoreError::InvalidArgument(
            "非法的曲目 ID（禁止路径分隔符与目录穿越）".to_string(),
        ))
    }
}

/// 读取歌词目录下的缓存（按自定义优先/至少 4 行规则）。
pub fn read_lyric_cache(lyric_dir: &Path, track_id: &str) -> Option<LyricPayload> {
    LyricCache::new(lyric_dir).read_cached(track_id)
}

/// 写入歌词目录下的常规缓存。
pub fn write_lyric_cache(
    lyric_dir: &Path,
    track_id: &str,
    payload: &LyricPayload,
) -> Result<(), CoreError> {
    LyricCache::new(lyric_dir).write(track_id, payload)
}

/// 删除歌词目录下该曲目的常规与自定义缓存（忽略错误）。
pub fn delete_lyric_cache(lyric_dir: &Path, track_id: &str) {
    let _ = LyricCache::new(lyric_dir).delete(track_id);
}

/// 多源歌词检索服务（B 站 CC 字幕 + 网易云 + LRCLIB + 磁盘缓存）。
#[derive(Clone)]
pub struct LyricsService {
    http: reqwest::Client,
    endpoints: LyricsEndpoints,
    wbi_cache: Arc<WbiKeyCache>,
    buvid_cache: Arc<BuvidCache>,
    cache: LyricCache,
}

impl std::fmt::Debug for LyricsService {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("LyricsService")
            .field("endpoints", &self.endpoints)
            .field("wbi_cache", &self.wbi_cache)
            .field("buvid_cache", &self.buvid_cache)
            .field("cache_dir", &self.cache.dir())
            .finish()
    }
}

impl LyricsService {
    /// 使用默认官方地址与指定歌词缓存目录创建服务。
    pub fn new(cache_lyric_dir: impl Into<PathBuf>) -> Result<Self, CoreError> {
        Self::with_endpoints(cache_lyric_dir, LyricsEndpoints::default())
    }

    /// 使用自定义地址创建服务（离线测试指向本地回环桩）。
    pub fn with_endpoints(
        cache_lyric_dir: impl Into<PathBuf>,
        endpoints: LyricsEndpoints,
    ) -> Result<Self, CoreError> {
        let http = build_default_http_client()?;
        Ok(Self::from_shared(
            cache_lyric_dir,
            endpoints,
            http,
            Arc::new(WbiKeyCache::new()),
        ))
    }

    /// 使用共享的 `reqwest::Client` 与 `Arc<WbiKeyCache>` 构造歌词服务（避免与 `BiliClient` 重复建池与重复请求 `/nav`）。
    pub fn from_shared(
        cache_lyric_dir: impl Into<PathBuf>,
        endpoints: LyricsEndpoints,
        http: reqwest::Client,
        wbi_cache: Arc<WbiKeyCache>,
    ) -> Self {
        Self::from_shared_with_buvid(
            cache_lyric_dir,
            endpoints,
            http,
            wbi_cache,
            Arc::new(BuvidCache::new()),
        )
    }

    /// 使用共享的 `reqwest::Client`、`Arc<WbiKeyCache>` 与 `Arc<BuvidCache>` 构造歌词服务（`BW-015`）。
    pub fn from_shared_with_buvid(
        cache_lyric_dir: impl Into<PathBuf>,
        endpoints: LyricsEndpoints,
        http: reqwest::Client,
        wbi_cache: Arc<WbiKeyCache>,
        buvid_cache: Arc<BuvidCache>,
    ) -> Self {
        Self {
            http,
            endpoints,
            wbi_cache,
            buvid_cache,
            cache: LyricCache::new(cache_lyric_dir),
        }
    }

    /// 替换共享的 `Arc<BuvidCache>`（链式构造辅助）。
    pub fn with_buvid_cache(mut self, buvid_cache: Arc<BuvidCache>) -> Self {
        self.buvid_cache = buvid_cache;
        self
    }

    /// 获取共享的 `Arc<BuvidCache>` 句柄。
    pub fn shared_buvid_cache(&self) -> Arc<BuvidCache> {
        Arc::clone(&self.buvid_cache)
    }

    /// 歌词磁盘缓存引用。
    pub fn cache(&self) -> &LyricCache {
        &self.cache
    }

    /// 当前三源端点配置。
    pub fn endpoints(&self) -> &LyricsEndpoints {
        &self.endpoints
    }

    /// 当前 WBI 密钥缓存引用。
    pub fn wbi_cache(&self) -> &WbiKeyCache {
        &self.wbi_cache
    }

    /// 获取可共享的 `Arc<WbiKeyCache>` 句柄。
    pub fn shared_wbi_cache(&self) -> Arc<WbiKeyCache> {
        Arc::clone(&self.wbi_cache)
    }

    fn apply_headers(
        &self,
        request: reqwest::RequestBuilder,
        headers: &BiliHeaders,
    ) -> reqwest::RequestBuilder {
        let mut request = request;
        for (name, value) in headers.header_pairs() {
            request = request.header(name, value);
        }
        request
    }

    async fn send_json(
        &self,
        request: reqwest::RequestBuilder,
    ) -> Result<Value, CoreError> {
        let response = request
            .send()
            .await
            .map_err(|err| CoreError::upstream(format!("歌词请求失败：{err}")))?;
        let status = response.status();
        if !status.is_success() {
            return Err(CoreError::upstream(format!(
                "歌词上游返回异常状态 (HTTP {})",
                status.as_u16()
            )));
        }
        response
            .json::<Value>()
            .await
            .map_err(|err| CoreError::upstream(format!("歌词响应解析失败：{err}")))
    }

    async fn get_json_with_timeout(
        &self,
        url: &str,
        headers: &BiliHeaders,
        timeout: Option<Duration>,
    ) -> Result<Value, CoreError> {
        let mut request = self.apply_headers(self.http.get(url), headers);
        if let Some(timeout) = timeout {
            request = request.timeout(timeout);
        }
        self.send_json(request).await
    }

    async fn bili_request_headers(&self, settings: &Settings) -> BiliHeaders {
        self.buvid_cache
            .request_headers(&self.http, &self.endpoints.bilibili_api, settings)
            .await
    }

    async fn get_wbi_mixin_key(&self, settings: &Settings) -> Result<String, CoreError> {
        let url = api_url(&self.endpoints.bilibili_api, "/x/web-interface/nav");
        let headers = self.bili_request_headers(settings).await;
        self.wbi_cache
            .get_or_refresh(|| async {
                let payload = self.get_json_with_timeout(&url, &headers, None).await?;
                let img_url = json_get(&payload, &["data", "wbi_img", "img_url"])
                    .and_then(Value::as_str)
                    .ok_or_else(|| CoreError::parse("nav 响应缺少 wbi_img.img_url".to_string()))?;
                let sub_url = json_get(&payload, &["data", "wbi_img", "sub_url"])
                    .and_then(Value::as_str)
                    .ok_or_else(|| CoreError::parse("nav 响应缺少 wbi_img.sub_url".to_string()))?;
                derive_mixin_key(img_url, sub_url)
            })
            .await
    }

    /// B 站 CC/AI 字幕候选（有限并发 ≤4 + 9s 总预算，`BW-022`）。
    pub async fn fetch_bili_subtitle_candidates(
        &self,
        track: &Track,
        settings: &Settings,
    ) -> Vec<LyricCandidate> {
        self.fetch_bili_subtitle_candidates_with_budget(
            track,
            settings,
            DEFAULT_BILI_SUBTITLE_BUDGET,
        )
        .await
    }

    /// B 站 CC/AI 字幕候选（可指定总时间预算，便于测试超时约束）。
    pub async fn fetch_bili_subtitle_candidates_with_budget(
        &self,
        track: &Track,
        settings: &Settings,
        budget: Duration,
    ) -> Vec<LyricCandidate> {
        if budget.is_zero() || track.source != "bilibili" || track.bvid.is_empty() || track.cid == 0
        {
            return Vec::new();
        }
        let deadline = Instant::now() + budget;
        let headers = match tokio::time::timeout_at(deadline, self.bili_request_headers(settings)).await {
            Ok(h) => h,
            Err(_) => return Vec::new(),
        };
        let params = string_params(&[
            ("bvid", track.bvid.clone()),
            ("cid", track.cid.to_string()),
        ]);
        let had_cached_wbi = self.wbi_cache.has_valid_key();
        let mut retried = false;
        let payload = loop {
            let Some(remaining) = deadline.checked_duration_since(Instant::now()) else {
                return Vec::new();
            };
            if remaining.is_zero() {
                return Vec::new();
            }
            let Ok(Ok(mixin_key)) =
                tokio::time::timeout(remaining, self.get_wbi_mixin_key(settings)).await
            else {
                return Vec::new();
            };
            let query = sign_wbi_params(&params, &mixin_key);
            let url = format!(
                "{}?{query}",
                api_url(&self.endpoints.bilibili_api, "/x/player/wbi/v2")
            );
            let Some(req_remaining) = deadline.checked_duration_since(Instant::now()) else {
                return Vec::new();
            };
            let Ok(Ok(resp)) = tokio::time::timeout(
                req_remaining,
                self.get_json_with_timeout(&url, &headers, Some(req_remaining)),
            )
            .await
            else {
                return Vec::new();
            };
            let code = resp.get("code").map(|v| json_to_i64(Some(v)));
            if !retried
                && (code == Some(-352)
                    || (had_cached_wbi && matches!(code, Some(-403) | Some(-400))))
            {
                self.wbi_cache.clear_if_matches(&mixin_key);
                retried = true;
                continue;
            }
            break resp;
        };
        let subtitles: Vec<Value> = json_get(&payload, &["data", "subtitle", "subtitles"])
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        if subtitles.is_empty() || Instant::now() >= deadline {
            return Vec::new();
        }

        let sem = Arc::new(Semaphore::new(MAX_LYRIC_SEARCH_CONCURRENCY));
        let mut join_set = JoinSet::new();
        let track_title = track.title.clone();
        for (idx, subtitle) in subtitles.into_iter().enumerate() {
            let mut subtitle_url = subtitle
                .get("subtitle_url")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            if subtitle_url.starts_with("//") {
                subtitle_url = format!("https:{subtitle_url}");
            }
            if subtitle_url.is_empty() {
                continue;
            }
            let service = self.clone();
            let sem = Arc::clone(&sem);
            let title = track_title.clone();
            join_set.spawn(async move {
                let _permit = sem.acquire_owned().await.ok()?;
                let remaining = deadline.checked_duration_since(Instant::now())?;
                if remaining.is_zero() {
                    return None;
                }
                let req_timeout = remaining.min(Duration::from_secs(6));
                let base_headers = BiliHeaders::default_headers();
                let subtitle_json = tokio::time::timeout(
                    req_timeout,
                    service.get_json_with_timeout(&subtitle_url, &base_headers, Some(req_timeout)),
                )
                .await
                .ok()?
                .ok()?;
                let mut lines = Vec::new();
                for row in subtitle_json
                    .get("body")
                    .and_then(Value::as_array)
                    .cloned()
                    .unwrap_or_default()
                {
                    let content = row
                        .get("content")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .trim();
                    if !content.is_empty() {
                        lines.push(LyricLine {
                            time: python_round_to(json_to_f64(row.get("from")), 3),
                            text: content.to_string(),
                            trans: String::new(),
                        });
                    }
                }
                if lines.is_empty() {
                    return None;
                }
                let lan = subtitle
                    .get("lan")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let ai_type = json_to_i64(subtitle.get("ai_type"));
                let is_ai = ai_type == 1 || lan.starts_with("ai-");
                let lan_doc = subtitle
                    .get("lan_doc")
                    .and_then(Value::as_str)
                    .filter(|text| !text.is_empty())
                    .map(str::to_string)
                    .unwrap_or_else(|| {
                        if lan.is_empty() {
                            "CC".to_string()
                        } else {
                            lan.clone()
                        }
                    });
                let line_count = lines.len();
                let score = if is_ai {
                    0.2
                } else if line_count >= 8 {
                    0.95
                } else {
                    0.15
                };
                let provider = if is_ai { "bili_ai" } else { "bili_cc" };
                let artist = if is_ai {
                    format!("B站AI识别字幕 ({lan_doc})")
                } else {
                    format!("B站内嵌字幕 ({lan_doc})")
                };
                let source = if is_ai {
                    format!("B站 AI 字幕 ({lan_doc})")
                } else {
                    format!("B站字幕 ({lan_doc})")
                };
                Some((
                    idx,
                    LyricCandidate {
                        id: format!("bili:{lan}"),
                        provider: provider.to_string(),
                        is_ai: Some(is_ai),
                        title,
                        artist,
                        duration: None,
                        line_count,
                        has_trans: false,
                        score,
                        source,
                        lines,
                        preview: None,
                    },
                ))
            });
        }

        let mut indexed: Vec<(usize, LyricCandidate)> = Vec::new();
        loop {
            match tokio::time::timeout_at(deadline, join_set.join_next()).await {
                Ok(Some(Ok(Some(pair)))) => indexed.push(pair),
                Ok(Some(_)) => {}
                Ok(None) => break,
                Err(_) => {
                    join_set.abort_all();
                    break;
                }
            }
        }
        indexed.sort_by_key(|(idx, _)| *idx);
        indexed.into_iter().map(|(_, cand)| cand).collect()
    }

    fn netease_headers(&self) -> BiliHeaders {
        BiliHeaders {
            user_agent: BILI_USER_AGENT.to_string(),
            referer: "https://music.163.com/".to_string(),
            origin: "https://music.163.com".to_string(),
            cookie: String::new(),
        }
    }

    /// 网易云候选检索与拉词（有限并发 ≤4 + 默认 10s 总时间预算，支持自动与手动两种匹配阈值）。
    pub async fn search_netease_candidates(
        &self,
        queries: &[String],
        track_title: &str,
        track_artist: &str,
        manual: bool,
        limit: usize,
    ) -> Vec<LyricCandidate> {
        self.search_netease_candidates_with_budget(
            queries,
            track_title,
            track_artist,
            manual,
            limit,
            DEFAULT_LYRIC_SEARCH_BUDGET,
        )
        .await
    }

    /// 网易云候选检索与拉词（可指定总时间预算，便于测试超时约束）。
    pub async fn search_netease_candidates_with_budget(
        &self,
        queries: &[String],
        track_title: &str,
        track_artist: &str,
        manual: bool,
        limit: usize,
        budget: Duration,
    ) -> Vec<LyricCandidate> {
        if budget.is_zero() || limit == 0 {
            return Vec::new();
        }
        let deadline = Instant::now() + budget;
        let headers = self.netease_headers();
        let base = self.endpoints.netease_api.trim_end_matches('/').to_string();
        let active_queries: Vec<(usize, String)> = queries
            .iter()
            .filter(|query| !query.is_empty())
            .cloned()
            .enumerate()
            .collect();
        if active_queries.is_empty() {
            return Vec::new();
        }

        // 阶段 1：有限并发（≤4）执行关键词搜索，严格受总时间预算约束。
        let search_sem = Arc::new(Semaphore::new(MAX_LYRIC_SEARCH_CONCURRENCY));
        let mut search_set = JoinSet::new();
        for (idx, query) in &active_queries {
            let service = self.clone();
            let headers = headers.clone();
            let sem = Arc::clone(&search_sem);
            let search_url = format!(
                "{base}/api/search/get/web?type=1&limit=6&s={}",
                python_quote(query)
            );
            let idx = *idx;
            search_set.spawn(async move {
                let _permit = sem.acquire_owned().await.ok()?;
                let remaining = deadline.checked_duration_since(Instant::now())?;
                if remaining.is_zero() {
                    return None;
                }
                let req_timeout = remaining.min(Duration::from_secs(8));
                let search_json = tokio::time::timeout(
                    req_timeout,
                    service.get_json_with_timeout(&search_url, &headers, Some(req_timeout)),
                )
                .await
                .ok()?
                .ok()?;
                let songs: Vec<Value> = search_json
                    .get("result")
                    .and_then(|result| result.get("songs"))
                    .and_then(Value::as_array)
                    .cloned()
                    .unwrap_or_default();
                Some((idx, songs))
            });
        }

        let mut ordered_songs: Vec<Option<Vec<Value>>> = vec![None; active_queries.len()];
        loop {
            match tokio::time::timeout_at(deadline, search_set.join_next()).await {
                Ok(Some(Ok(Some((idx, songs))))) => {
                    if let Some(slot) = ordered_songs.get_mut(idx) {
                        *slot = Some(songs);
                    }
                }
                Ok(Some(_)) => {}
                Ok(None) => break,
                Err(_) => {
                    search_set.abort_all();
                    break;
                }
            }
        }

        // 收集去重后的候选歌曲元数据（按 query 顺序，过滤低于自动阈值的项）。
        struct SongMeta {
            song_id: String,
            name: String,
            artist_names: String,
            score: f64,
            duration: i64,
        }
        let mut seen_ids: HashSet<String> = HashSet::new();
        let mut song_metas: Vec<SongMeta> = Vec::new();
        for songs in ordered_songs.into_iter().flatten() {
            for song in songs {
                let Some(song_id) = truthy_id_string(song.get("id")) else {
                    continue;
                };
                if !seen_ids.insert(song_id.clone()) {
                    continue;
                }
                let name = song
                    .get("name")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let artists: Vec<String> = song
                    .get("artists")
                    .and_then(Value::as_array)
                    .map(|list| {
                        list.iter()
                            .take(2)
                            .map(|artist| {
                                artist
                                    .get("name")
                                    .and_then(Value::as_str)
                                    .unwrap_or("")
                                    .to_string()
                            })
                            .collect()
                    })
                    .unwrap_or_default();
                let artist_names = artists.join("/");
                let score = score_lyric_candidate(
                    track_title,
                    track_artist,
                    queries,
                    &name,
                    &artist_names,
                );
                if !manual && score < 0.34 {
                    continue;
                }
                let duration =
                    python_round_int(json_to_f64(song.get("duration")) / 1000.0);
                song_metas.push(SongMeta {
                    song_id,
                    name,
                    artist_names,
                    score,
                    duration,
                });
            }
        }

        if song_metas.is_empty() || Instant::now() >= deadline {
            return Vec::new();
        }

        // 按相似度降序优先拉取最有可能命中的候选歌词，提升预算命中效率。
        song_metas.sort_by(|a, b| b.score.partial_cmp(&a.score).unwrap_or(Ordering::Equal));

        // 阶段 2：有限并发（≤4）拉取各候选歌词，共享同一总时间预算。
        let lyric_sem = Arc::new(Semaphore::new(MAX_LYRIC_SEARCH_CONCURRENCY));
        let mut lyric_set = JoinSet::new();
        for meta in song_metas {
            let service = self.clone();
            let headers = headers.clone();
            let sem = Arc::clone(&lyric_sem);
            let lyric_url = format!(
                "{base}/api/song/lyric?id={}&lv=1&tv=1",
                python_quote(&meta.song_id)
            );
            lyric_set.spawn(async move {
                let _permit = sem.acquire_owned().await.ok()?;
                let remaining = deadline.checked_duration_since(Instant::now())?;
                if remaining.is_zero() {
                    return None;
                }
                let req_timeout = remaining.min(Duration::from_secs(8));
                let lyric_json = tokio::time::timeout(
                    req_timeout,
                    service.get_json_with_timeout(&lyric_url, &headers, Some(req_timeout)),
                )
                .await
                .ok()?
                .ok()?;
                let raw_lrc = lyric_json
                    .get("lrc")
                    .and_then(|lrc| lrc.get("lyric"))
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let trans_lrc = lyric_json
                    .get("tlyric")
                    .and_then(|lrc| lrc.get("lyric"))
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let parsed = parse_lrc_lines(&raw_lrc, &trans_lrc);
                if parsed.len() < 4 {
                    return None;
                }
                let has_trans = !trans_lrc.trim().is_empty();
                let line_count = parsed.len();
                let SongMeta {
                    song_id,
                    name,
                    artist_names,
                    score,
                    duration,
                } = meta;
                Some(LyricCandidate {
                    id: format!("netease:{song_id}"),
                    provider: "netease".to_string(),
                    is_ai: None,
                    title: name.clone(),
                    artist: if artist_names.is_empty() {
                        "网易云音乐".to_string()
                    } else {
                        artist_names.clone()
                    },
                    duration: Some(duration),
                    line_count,
                    has_trans,
                    score: score + if has_trans { 0.08 } else { 0.0 },
                    source: if artist_names.is_empty() {
                        name
                    } else {
                        format!("{name} · {artist_names}")
                    },
                    lines: parsed,
                    preview: None,
                })
            });
        }

        let mut candidates: Vec<LyricCandidate> = Vec::new();
        loop {
            match tokio::time::timeout_at(deadline, lyric_set.join_next()).await {
                Ok(Some(Ok(Some(candidate)))) => {
                    candidates.push(candidate);
                    if !manual
                        && candidates.len() >= limit
                        && candidates.iter().any(|c| c.score >= 0.75)
                    {
                        lyric_set.abort_all();
                        break;
                    }
                }
                Ok(Some(_)) => {}
                Ok(None) => break,
                Err(_) => {
                    lyric_set.abort_all();
                    break;
                }
            }
        }

        candidates.sort_by(|a, b| {
            b.score
                .partial_cmp(&a.score)
                .unwrap_or(Ordering::Equal)
                .then_with(|| b.has_trans.cmp(&a.has_trans))
                .then_with(|| b.line_count.cmp(&a.line_count))
        });
        candidates.truncate(limit);
        candidates
    }

    /// LRCLIB 候选检索与拉词（有限并发 + 10s 总时间预算）。
    pub async fn search_lrclib_candidates(
        &self,
        queries: &[String],
        track_title: &str,
        track_artist: &str,
        manual: bool,
        limit: usize,
    ) -> Vec<LyricCandidate> {
        let deadline = Instant::now() + DEFAULT_LYRIC_SEARCH_BUDGET;
        let mut headers = BiliHeaders::default_headers();
        headers.user_agent = "BiliWave/1.0".to_string();
        headers.referer = String::new();
        headers.origin = String::new();
        let base = self.endpoints.lrclib_api.trim_end_matches('/').to_string();
        let active_queries: Vec<(usize, String)> = queries
            .iter()
            .take(3)
            .filter(|query| !query.is_empty())
            .cloned()
            .enumerate()
            .collect();
        if active_queries.is_empty() || limit == 0 {
            return Vec::new();
        }

        let sem = Arc::new(Semaphore::new(MAX_LYRIC_SEARCH_CONCURRENCY));
        let mut join_set = JoinSet::new();
        for (idx, query) in &active_queries {
            let service = self.clone();
            let headers = headers.clone();
            let sem = Arc::clone(&sem);
            let url = format!("{base}/api/search?q={}", python_quote(query));
            let idx = *idx;
            join_set.spawn(async move {
                let _permit = sem.acquire_owned().await.ok()?;
                let remaining = deadline.checked_duration_since(Instant::now())?;
                if remaining.is_zero() {
                    return None;
                }
                let req_timeout = remaining.min(Duration::from_secs(8));
                let rows = tokio::time::timeout(
                    req_timeout,
                    service.get_json_with_timeout(&url, &headers, Some(req_timeout)),
                )
                .await
                .ok()?
                .ok()?;
                let Value::Array(items) = rows else {
                    return None;
                };
                Some((idx, items))
            });
        }

        let mut ordered_pages: Vec<Option<Vec<Value>>> = vec![None; active_queries.len()];
        loop {
            match tokio::time::timeout_at(deadline, join_set.join_next()).await {
                Ok(Some(Ok(Some((idx, items))))) => {
                    if let Some(slot) = ordered_pages.get_mut(idx) {
                        *slot = Some(items);
                    }
                }
                Ok(Some(_)) => {}
                Ok(None) => break,
                Err(_) => {
                    join_set.abort_all();
                    break;
                }
            }
        }

        let mut candidates: Vec<LyricCandidate> = Vec::new();
        let mut seen_ids: HashSet<String> = HashSet::new();
        for items in ordered_pages.into_iter().flatten() {
            for item in items.iter().take(8) {
                let Some(record_id) = truthy_id_string(item.get("id")) else {
                    continue;
                };
                if !seen_ids.insert(record_id.clone()) {
                    continue;
                }
                let name = item
                    .get("trackName")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let artist = item
                    .get("artistName")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let score = score_lyric_candidate(
                    track_title,
                    track_artist,
                    queries,
                    &name,
                    &artist,
                );
                if !manual && score < 0.42 {
                    continue;
                }
                let duration = python_round_int(json_to_f64(item.get("duration")));
                let synced = item
                    .get("syncedLyrics")
                    .and_then(Value::as_str)
                    .unwrap_or("");
                let mut used_plain = false;
                let mut parsed = if synced.is_empty() {
                    Vec::new()
                } else {
                    parse_lrc_lines(synced, "")
                };
                // BW-094: syncedLyrics 缺失或不足时回退至 plainLyrics（按时长均匀排布）。
                if parsed.len() < 4 {
                    if let Some(plain) = item
                        .get("plainLyrics")
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                    {
                        let (plain_lines, _) = parse_custom_lyrics_input(plain, duration as f64);
                        if plain_lines.len() >= 4 {
                            parsed = plain_lines;
                            used_plain = true;
                        }
                    }
                }
                if parsed.len() < 4 {
                    continue;
                }
                let line_count = parsed.len();
                let effective_score = if used_plain {
                    python_round_to(score * 0.85, 3)
                } else {
                    score
                };
                let base_source = if artist.is_empty() {
                    format!("LRCLIB · {name}")
                } else {
                    format!("LRCLIB · {name} · {artist}")
                };
                let source = if used_plain {
                    format!("{base_source} (纯文本)")
                } else {
                    base_source
                };
                candidates.push(LyricCandidate {
                    id: format!("lrclib:{record_id}"),
                    provider: "lrclib".to_string(),
                    is_ai: None,
                    title: name.clone(),
                    artist: if artist.is_empty() {
                        "LRCLIB".to_string()
                    } else {
                        artist.clone()
                    },
                    duration: Some(duration),
                    line_count,
                    has_trans: false,
                    score: effective_score,
                    source,
                    lines: parsed,
                    preview: None,
                });
                if candidates.len() >= limit {
                    break;
                }
            }
            if !candidates.is_empty() && !manual {
                break;
            }
        }
        candidates.sort_by(|a, b| {
            b.score
                .partial_cmp(&a.score)
                .unwrap_or(Ordering::Equal)
                .then_with(|| b.line_count.cmp(&a.line_count))
        });
        candidates.truncate(limit);
        candidates
    }

    /// 自动匹配歌词并按优先级缓存（B 站人声字幕 → 网易云 → LRCLIB → B 站 AI 字幕）。
    pub async fn resolve_lyrics(
        &self,
        track: &Track,
        settings: &Settings,
        custom_query: Option<&str>,
        refresh: bool,
    ) -> Result<LyricPayload, CoreError> {
        ensure_safe_track_id(&track.id)?;
        let custom_q = custom_query.map(str::trim).unwrap_or("");
        let is_preview = track.id.starts_with("preview_");
        if custom_q.is_empty() && !refresh && !is_preview {
            if let Some(mut cached) = self.cache.read_cached(&track.id) {
                cached.offset = cached_offset(track, cached.offset);
                return Ok(cached);
            }
        }
        let queries: Vec<String> = if !custom_q.is_empty() {
            vec![custom_q.to_string()]
        } else {
            extract_lyric_queries_with_priority_ups(
                &track.title,
                &track.artist,
                &settings.priority_ups,
            )
        };
        let mut lines: Vec<LyricLine> = Vec::new();
        let mut source_label = String::new();
        let mut bili_subs: Vec<LyricCandidate> = Vec::new();

        if custom_q.is_empty() {
            bili_subs = self.fetch_bili_subtitle_candidates(track, settings).await;
            let mut human_subs: Vec<&LyricCandidate> = bili_subs
                .iter()
                .filter(|candidate| {
                    !candidate.is_ai.unwrap_or(false) && candidate.line_count >= 8
                })
                .collect();
            human_subs.sort_by(|a, b| {
                let a_zh = a.id.contains("zh") || a.source.contains('中');
                let b_zh = b.id.contains("zh") || b.source.contains('中');
                b_zh.cmp(&a_zh)
                    .then_with(|| b.line_count.cmp(&a.line_count))
            });
            if let Some(best) = human_subs.first() {
                lines = best.lines.clone();
                source_label = best.source.clone();
            }
        }

        if lines.is_empty() {
            let candidates = self
                .search_netease_candidates(
                    &queries,
                    &track.title,
                    &track.artist,
                    !custom_q.is_empty(),
                    5,
                )
                .await;
            if let Some(best) = candidates.first() {
                lines = best.lines.clone();
                source_label = best.source.clone();
            }
        }
        if lines.is_empty() {
            let candidates = self
                .search_lrclib_candidates(
                    &queries,
                    &track.title,
                    &track.artist,
                    !custom_q.is_empty(),
                    4,
                )
                .await;
            if let Some(best) = candidates.first() {
                lines = best.lines.clone();
                source_label = best.source.clone();
            }
        }
        if lines.is_empty() && custom_q.is_empty() && !bili_subs.is_empty() {
            let mut fallback_subs: Vec<&LyricCandidate> = bili_subs
                .iter()
                .filter(|candidate| candidate.line_count >= 4)
                .collect();
            fallback_subs.sort_by(|a, b| {
                let a_zh = a.id.contains("zh");
                let b_zh = b.id.contains("zh");
                b_zh.cmp(&a_zh)
                    .then_with(|| b.line_count.cmp(&a.line_count))
            });
            if let Some(best) = fallback_subs.first() {
                lines = best.lines.clone();
                source_label = format!("{} (自动识别)", best.source);
            }
        }

        let payload = LyricPayload {
            lines,
            source: source_label,
            offset: track.lyric_offset.unwrap_or(0.0),
            is_custom: false,
        };
        // 试听曲目与自定义关键词查询不写入磁盘缓存，避免产生孤儿 `preview_*.json` 或污染主缓存（CD-14）。
        if !payload.lines.is_empty() && custom_q.is_empty() && !is_preview {
            let _ = self.cache.write(&track.id, &payload);
        }
        Ok(payload)
    }

    /// 拉取三源候选列表（带前两行预览），不写入磁盘缓存。
    pub async fn search_candidates(
        &self,
        track: &Track,
        settings: &Settings,
        custom_query: Option<&str>,
    ) -> Result<LyricSearchResponse, CoreError> {
        let q = custom_query.map(str::trim).unwrap_or("");
        let queries: Vec<String> = if !q.is_empty() {
            vec![q.to_string()]
        } else {
            extract_lyric_queries_with_priority_ups(
                &track.title,
                &track.artist,
                &settings.priority_ups,
            )
        };
        let netease_fut =
            self.search_netease_candidates(&queries, &track.title, &track.artist, true, 6);
        let lrclib_fut =
            self.search_lrclib_candidates(&queries, &track.title, &track.artist, true, 4);
        let bili_fut = self.fetch_bili_subtitle_candidates(track, settings);
        let (mut netease, mut lrclib, bili) =
            tokio::join!(netease_fut, lrclib_fut, bili_fut);
        let mut all = Vec::new();
        all.append(&mut netease);
        all.append(&mut lrclib);
        all.extend(bili);
        for candidate in &mut all {
            let preview = candidate
                .lines
                .iter()
                .take(2)
                .map(|line| line.text.as_str())
                .collect::<Vec<_>>()
                .join(" / ");
            candidate.preview = Some(preview);
        }
        Ok(LyricSearchResponse {
            candidates: all,
            queries,
        })
    }

    /// 保存手动选择或自定义文本歌词（对齐 `/api/tracks/{id}/lyrics` POST）。
    pub async fn save_track_lyrics(
        &self,
        track: &Track,
        body: &Value,
    ) -> Result<LyricPayload, CoreError> {
        let (lines, source_label, is_custom) = match body.get("lines") {
            Some(Value::Array(_)) => {
                let raw_lines = body
                    .get("lines")
                    .cloned()
                    .ok_or_else(|| CoreError::parse("歌词行解析失败".to_string()))?;
                let lines: Vec<LyricLine> = serde_json::from_value(raw_lines)
                    .map_err(|err| CoreError::parse(format!("歌词行解析失败：{err}")))?;
                let source_label = body
                    .get("source")
                    .and_then(Value::as_str)
                    .filter(|text| !text.is_empty())
                    .unwrap_or("手动选择歌词")
                    .to_string();
                let is_custom = body
                    .get("custom")
                    .map(json_truthy)
                    .unwrap_or(false);
                (lines, source_label, is_custom)
            }
            _ => {
                let raw_text = body
                    .get("rawText")
                    .and_then(Value::as_str)
                    .unwrap_or("");
                let (lines, label) =
                    parse_custom_lyrics_input(raw_text, track.duration as f64);
                (lines, label, true)
            }
        };
        if lines.is_empty() {
            return Err(CoreError::InvalidArgument(
                "未识别到有效歌词内容".to_string(),
            ));
        }
        let payload = LyricPayload {
            lines,
            source: source_label,
            offset: track.lyric_offset.unwrap_or(0.0),
            // 凡用户通过粘贴文本或手动选词保存的歌词，均标记 `is_custom = true`（`BW-016`）。
            is_custom: true,
        };
        self.cache.write(&track.id, &payload)?;
        if is_custom {
            self.cache.write_custom(&track.id, &payload)?;
        } else {
            self.cache.delete_custom(&track.id)?;
        }
        Ok(payload)
    }

    /// 删除该曲目的常规与自定义歌词缓存。
    pub fn delete_track_lyrics(&self, track_id: &str) -> Result<(), CoreError> {
        self.cache.delete(track_id)
    }
}

fn cached_offset(track: &Track, cached_offset_value: f64) -> f64 {
    if let Some(offset) = track.lyric_offset {
        return offset;
    }
    if cached_offset_value != 0.0 {
        cached_offset_value
    } else {
        0.0
    }
}

fn truthy_id_string(value: Option<&Value>) -> Option<String> {
    match value {
        Some(Value::Number(number)) => {
            let number_f64 = number.as_f64().unwrap_or(0.0);
            if number_f64 == 0.0 {
                None
            } else if let Some(integer) = number.as_i64() {
                Some(integer.to_string())
            } else if let Some(unsigned) = number.as_u64() {
                Some(unsigned.to_string())
            } else {
                Some(number.to_string())
            }
        }
        Some(Value::String(text)) if !text.is_empty() => Some(text.clone()),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{MockResponse, MockServer, TempDir};
    use serde_json::json;
    use std::sync::{Arc, OnceLock};

    #[test]
    fn parse_lrc_lines_matches_contract_baseline() {
        let lrc = [
            "[00:01.20]第一句",
            "[00:02.345]第二句",
            "[01:00.00][00:10.00]副歌",
            "[00:05.00]",
            "无时间戳行",
        ]
        .join("\n");
        let trans = [
            "[00:01.30]译文一",
            "[00:03.00]超出容差",
            "[00:10.10]译文副歌",
        ]
        .join("\n");
        assert_eq!(
            parse_lrc_lines(&lrc, &trans),
            vec![
                LyricLine { time: 1.2, text: "第一句".to_string(), trans: "译文一".to_string() },
                LyricLine { time: 2.345, text: "第二句".to_string(), trans: String::new() },
                LyricLine { time: 10.0, text: "副歌".to_string(), trans: "译文副歌".to_string() },
                LyricLine { time: 60.0, text: "副歌".to_string(), trans: String::new() },
            ]
        );
    }

    #[test]
    fn parse_srt_lines_matches_contract_baseline() {
        let srt = "1\n00:00:01,500 --> 00:00:03,000\n你好\n\n\
                   2\n00:01:02.25 --> 00:01:04.00\n第二句\n译文行\n\n\
                   3\n无效块";
        assert_eq!(
            parse_srt_lines(srt),
            vec![
                LyricLine { time: 1.5, text: "你好".to_string(), trans: String::new() },
                LyricLine { time: 62.25, text: "第二句".to_string(), trans: "译文行".to_string() },
            ]
        );
    }

    #[test]
    fn parse_custom_lyrics_input_detects_formats() {
        assert_eq!(parse_custom_lyrics_input("   ", 200.0), (Vec::new(), "自定义歌词".to_string()));

        let (lrc_lines, lrc_label) =
            parse_custom_lyrics_input("[00:01.00]第一句\n[00:02.00]第二句", 200.0);
        assert_eq!(lrc_label, "自定义 LRC 歌词");
        assert_eq!(lrc_lines.len(), 2);

        let (srt_lines, srt_label) = parse_custom_lyrics_input(
            "1\n00:00:01,000 --> 00:00:02,000\n你好",
            200.0,
        );
        assert_eq!(srt_label, "自定义 SRT 字幕");
        assert_eq!(srt_lines.len(), 1);

        let (plain_lines, plain_label) =
            parse_custom_lyrics_input("第一行\n第二行\n第三行", 30.0);
        assert_eq!(plain_label, "自定义文本歌词（均匀滚动）");
        assert_eq!(plain_lines.len(), 3);
        // span = max(24, 9.6, 20) = 24 => step = 8 => times 2, 10, 18
        assert_eq!(plain_lines[0].time, 2.0);
        assert_eq!(plain_lines[1].time, 10.0);
        assert_eq!(plain_lines[2].time, 18.0);
        assert_eq!(plain_lines[0].trans, "");

        // duration 较小但行数较多时按 3.2s/行 展开。
        let (long_lines, _) = parse_custom_lyrics_input("a\nb\nc\nd\ne\nf\ng", 0.0);
        // span = max(-6, 22.4, 20) = 22.4 => step 3.2
        assert_eq!(long_lines[0].time, 2.0);
        assert_eq!(long_lines[6].time, python_round_to(2.0 + 6.0 * 3.2, 2));
    }

    #[test]
    fn extract_lyric_queries_cleans_noisy_titles_and_dedupes() {
        let queries = extract_lyric_queries("【Hi-Res无损】晴天 - 周杰伦", "周杰伦");
        assert!(queries.contains(&"晴天 周杰伦".to_string()));
        assert!(queries.contains(&"晴天".to_string()));
        assert!(queries.contains(&"周杰伦".to_string()));
        assert!(queries.len() <= 6);

        let by = extract_lyric_queries("夜曲 BY 周杰伦 / 翻唱版", "未知");
        assert!(by.iter().any(|q| q.contains("周杰伦")));
        assert!(!by.contains(&"翻唱版".to_string()));

        let noisy = extract_lyric_queries("晴天", "VV音乐局");
        assert_eq!(noisy, vec!["晴天".to_string()]);
    }

    #[test]
    fn score_lyric_candidate_matches_baseline_rules() {
        let queries = vec!["晴天 周杰伦".to_string(), "晴天".to_string()];
        assert_eq!(
            score_lyric_candidate("晴天", "周杰伦", &queries, "晴天", "周杰伦"),
            1.0
        );
        assert_eq!(
            score_lyric_candidate("晴天", "周杰伦", &queries, "", "周杰伦"),
            0.0
        );
        let partial =
            score_lyric_candidate("晴天", "周杰伦", &queries, "晴天 (Live)", "周杰伦");
        assert_eq!(partial, 0.863);
        // 日文汉字/简体变体归一。
        let variant = score_lyric_candidate("爱", "", &queries, "愛", "");
        assert!(variant >= 0.98);
        // 歌手匹配加分（上限 1.0）。
        let artist_bonus = score_lyric_candidate(
            "晴天",
            "周杰伦",
            &queries,
            "晴天",
            "周杰伦",
        );
        assert_eq!(artist_bonus, 1.0);
        assert_eq!(
            score_lyric_candidate("晴天", "周杰伦", &queries, "夜曲", "周杰伦"),
            0.18
        );
        assert_eq!(
            score_lyric_candidate("晴天", "周杰伦", &queries, "周杰伦的晴天", "周杰伦"),
            0.863
        );
    }

    #[test]
    fn lyric_cache_round_trip_priority_and_delete() {
        let tmp = TempDir::new("lyric-cache");
        let cache = LyricCache::new(tmp.path().join("lyrics"));
        let lines: Vec<LyricLine> = (0..4)
            .map(|i| LyricLine {
                time: i as f64,
                text: format!("line {i}"),
                trans: String::new(),
            })
            .collect();
        let payload = LyricPayload {
            lines: lines.clone(),
            source: "test".to_string(),
            offset: 0.5,
            is_custom: false,
        };
        assert!(cache.read_cached("tr_a").is_none());
        cache.write("tr_a", &payload).unwrap();
        assert_eq!(cache.read_normal("tr_a"), Some(payload.clone()));
        assert_eq!(cache.read_cached("tr_a"), Some(payload.clone()));

        // 少于 4 行的常规缓存不会被读取，但自定义缓存可以（且强制 is_custom = true）。
        let short = LyricPayload {
            lines: lines[..2].to_vec(),
            source: "short".to_string(),
            offset: 0.0,
            is_custom: true,
        };
        cache.write("tr_short", &short).unwrap();
        assert!(cache.read_cached("tr_short").is_none());
        cache.write_custom("tr_short", &short).unwrap();
        assert_eq!(cache.read_cached("tr_short"), Some(short));

        cache.delete("tr_a").unwrap();
        assert!(cache.read_normal("tr_a").is_none());
        cache.delete("tr_missing").unwrap();
        cache.delete_custom("tr_short").unwrap();
        assert!(cache.read_custom("tr_short").is_none());

        // 自由函数别名。
        write_lyric_cache(cache.dir(), "tr_fn", &payload).unwrap();
        assert_eq!(read_lyric_cache(cache.dir(), "tr_fn"), Some(payload.clone()));
        delete_lyric_cache(cache.dir(), "tr_fn");
        assert!(read_lyric_cache(cache.dir(), "tr_fn").is_none());
    }

    fn sample_track(bvid: &str, cid: i64, title: &str, artist: &str) -> Track {
        Track {
            id: "tr_lyrics_demo".to_string(),
            source: "bilibili".to_string(),
            bvid: bvid.to_string(),
            cid,
            title: title.to_string(),
            artist: artist.to_string(),
            duration: 240,
            ..Track::default()
        }
    }

    fn nav_payload() -> Value {
        json!({
            "code": 0,
            "data": {"wbi_img": {
                "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
            }}
        })
    }

    fn lrc_body(prefix: &str, count: usize) -> String {
        (0..count)
            .map(|i| format!("[00:{:02}.00]{prefix}第{}句", i, i + 1))
            .collect::<Vec<_>>()
            .join("\n")
    }

    fn subtitle_body(count: usize) -> Value {
        let rows: Vec<Value> = (0..count)
            .map(|i| json!({"from": i as f64, "content": format!("字幕第{}句", i + 1)}))
            .collect();
        json!({"body": rows})
    }

    #[tokio::test]
    async fn service_resolves_human_cc_subtitle_first_and_caches_to_disk() {
        let origin = Arc::new(OnceLock::<String>::new());
        let origin_clone = origin.clone();
        let server = MockServer::start(move |req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/v2" => {
                let base = origin_clone.get().unwrap().clone();
                MockResponse::json(json!({
                    "code": 0,
                    "data": {"subtitle": {"subtitles": [
                        {"lan": "ai-zh", "ai_type": 1, "lan_doc": "中文（AI）", "subtitle_url": format!("{base}/subs/ai.json")},
                        {"lan": "zh-CN", "ai_type": 0, "lan_doc": "中文（自动生成）", "subtitle_url": format!("{base}/subs/zh.json")}
                    ]}}
                }))
            }
            "/subs/zh.json" => MockResponse::json(subtitle_body(8)),
            "/subs/ai.json" => MockResponse::json(subtitle_body(4)),
            "/ne/api/search/get/web" => MockResponse::json(json!({
                "result": {"songs": [{"id": 9001, "name": "晴天", "artists": [{"name": "周杰伦"}], "duration": 269000}]}
            })),
            "/ne/api/song/lyric" => MockResponse::json(json!({
                "lrc": {"lyric": lrc_body("网易云", 5)},
                "tlyric": {"lyric": lrc_body("译文", 5)}
            })),
            "/lrc/api/search" => MockResponse::json(json!([
                {"id": 5001, "trackName": "晴天", "artistName": "周杰伦", "duration": 245.4, "syncedLyrics": lrc_body("LRCLIB", 5)}
            ])),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        origin.set(server.origin()).unwrap();
        let tmp = TempDir::new("lyrics-service-cc");
        let service = LyricsService::with_endpoints(
            tmp.path().join("lyrics"),
            LyricsEndpoints::new(
                server.base_url("/bili"),
                server.base_url("/ne"),
                server.base_url("/lrc"),
            ),
        )
        .unwrap();
        let settings = Settings::default();
        let track = sample_track("BV1xx411c7mD", 12345, "晴天", "周杰伦");

        let payload = service
            .resolve_lyrics(&track, &settings, None, false)
            .await
            .unwrap();
        assert_eq!(payload.source, "B站字幕 (中文（自动生成）)");
        assert_eq!(payload.lines.len(), 8);
        assert_eq!(payload.lines[0].text, "字幕第1句");
        assert_eq!(payload.offset, 0.0);
        // 人工字幕优先，未请求网易云/LRCLIB。
        assert_eq!(server.count_path("/ne/api/search/get/web"), 0);
        assert_eq!(server.count_path("/lrc/api/search"), 0);

        // 已写入磁盘缓存。
        let cache_file = tmp.path().join("lyrics").join("tr_lyrics_demo.json");
        assert!(cache_file.is_file());

        // 缓存命中时设置 lyricOffset 生效，不重新请求。
        let mut cached_track = track.clone();
        cached_track.lyric_offset = Some(-0.5);
        let cached = service
            .resolve_lyrics(&cached_track, &settings, None, false)
            .await
            .unwrap();
        assert_eq!(cached.offset, -0.5);
        assert_eq!(server.count_path("/bili/x/player/wbi/v2"), 1);

        // 候选列表三源聚合与预览字段。
        let response = service
            .search_candidates(&track, &settings, None)
            .await
            .unwrap();
        assert!(!response.queries.is_empty());
        let providers: Vec<&str> = response
            .candidates
            .iter()
            .map(|candidate| candidate.provider.as_str())
            .collect();
        assert_eq!(providers[0], "netease");
        assert!(providers.contains(&"lrclib"));
        assert!(providers.contains(&"bili_cc"));
        let netease = response
            .candidates
            .iter()
            .find(|candidate| candidate.provider == "netease")
            .unwrap();
        assert_eq!(netease.id, "netease:9001");
        assert_eq!(netease.duration, Some(269));
        assert_eq!(netease.artist, "周杰伦");
        assert!(netease.has_trans);
        assert_eq!(
            netease.preview.as_deref(),
            Some("网易云第1句 / 网易云第2句")
        );
        let lrclib = response
            .candidates
            .iter()
            .find(|candidate| candidate.provider == "lrclib")
            .unwrap();
        assert_eq!(lrclib.id, "lrclib:5001");
        assert_eq!(lrclib.duration, Some(245));
        assert_eq!(lrclib.source, "LRCLIB · 晴天 · 周杰伦");
    }

    #[tokio::test]
    async fn service_falls_back_netease_then_lrclib_then_ai_subtitle() {
        let origin = Arc::new(OnceLock::<String>::new());
        let origin_clone = origin.clone();
        let mode = Arc::new(std::sync::Mutex::new(String::new()));
        let mode_clone = mode.clone();
        let server = MockServer::start(move |req| {
            let current = mode_clone
                .lock()
                .map(|guard| guard.clone())
                .unwrap_or_default();
            match req.path_only.as_str() {
                "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
                "/bili/x/player/wbi/v2" => {
                    let base = origin_clone.get().unwrap().clone();
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"subtitle": {"subtitles": [
                            {"lan": "ai-zh", "ai_type": 1, "lan_doc": "中文（AI）", "subtitle_url": format!("{base}/subs/ai.json")}
                        ]}}
                    }))
                }
                "/subs/ai.json" => MockResponse::json(subtitle_body(4)),
                "/ne/api/search/get/web" => {
                    if current == "netease" {
                        MockResponse::json(json!({
                            "result": {"songs": [{"id": 9001, "name": "晴天", "artists": [{"name": "周杰伦"}], "duration": 269000}]}
                        }))
                    } else {
                        MockResponse::json(json!({"result": {"songs": []}}))
                    }
                }
                "/ne/api/song/lyric" => MockResponse::json(json!({
                    "lrc": {"lyric": lrc_body("网易云", 5)},
                    "tlyric": {"lyric": ""}
                })),
                "/lrc/api/search" => {
                    if current == "lrclib" {
                        MockResponse::json(json!([
                            {"id": 5001, "trackName": "晴天", "artistName": "周杰伦", "duration": 245.4, "syncedLyrics": lrc_body("LRCLIB", 5)}
                        ]))
                    } else {
                        MockResponse::json(json!([]))
                    }
                }
                _ => MockResponse::text(404, "not found"),
            }
        })
        .await;
        origin.set(server.origin()).unwrap();
        let tmp = TempDir::new("lyrics-service-fallback");
        let service = LyricsService::with_endpoints(
            tmp.path().join("lyrics"),
            LyricsEndpoints::new(
                server.base_url("/bili"),
                server.base_url("/ne"),
                server.base_url("/lrc"),
            ),
        )
        .unwrap();
        let settings = Settings::default();
        let mut track = sample_track("BV1xx411c7mD", 12345, "晴天", "周杰伦");

        // 1. 网易云命中。
        *mode.lock().unwrap() = "netease".to_string();
        let payload = service
            .resolve_lyrics(&track, &settings, None, true)
            .await
            .unwrap();
        assert_eq!(payload.source, "晴天 · 周杰伦");
        assert_eq!(payload.lines.len(), 5);

        // 2. 网易云无结果 → LRCLIB。
        *mode.lock().unwrap() = "lrclib".to_string();
        track.id = "tr_fallback_lrclib".to_string();
        let payload = service
            .resolve_lyrics(&track, &settings, None, true)
            .await
            .unwrap();
        assert_eq!(payload.source, "LRCLIB · 晴天 · 周杰伦");

        // 3. 两者皆空 → B 站 AI 字幕兜底并加“自动识别”标注。
        *mode.lock().unwrap() = "none".to_string();
        track.id = "tr_fallback_ai".to_string();
        let payload = service
            .resolve_lyrics(&track, &settings, None, true)
            .await
            .unwrap();
        assert_eq!(payload.source, "B站 AI 字幕 (中文（AI）) (自动识别)");
        assert_eq!(payload.lines.len(), 4);

        // 4. 手动关键词强制网易云检索。
        *mode.lock().unwrap() = "netease".to_string();
        track.id = "tr_fallback_manual".to_string();
        let payload = service
            .resolve_lyrics(&track, &settings, Some("晴天"), true)
            .await
            .unwrap();
        assert_eq!(payload.lines.len(), 5);
        let search_requests = server
            .requests()
            .into_iter()
            .filter(|req| req.path_only == "/ne/api/search/get/web")
            .collect::<Vec<_>>();
        assert!(search_requests
            .iter()
            .all(|req| req.path.starts_with("/ne/api/search/get/web?")));
        assert!(search_requests
            .iter()
            .any(|req| req.query_param("s").as_deref() == Some("晴天")));
        // 手动模式下命中候选后仍保留全部歌词。
        assert!(server
            .requests()
            .iter()
            .any(|req| req.method == "GET" && req.header("Referer") == Some("https://music.163.com/")));
    }

    #[tokio::test]
    async fn save_and_delete_track_lyrics_follow_custom_flags() {
        let tmp = TempDir::new("lyrics-save");
        let service = LyricsService::new(tmp.path().join("lyrics")).unwrap();
        let track = sample_track("BV1xx411c7mD", 12345, "晴天", "周杰伦");
        let cache = service.cache().clone();

        // rawText 自动识别 LRC，写入常规与自定义缓存。
        let saved = service
            .save_track_lyrics(
                &track,
                &json!({"rawText": "[00:01.00]第一句\n[00:02.00]第二句\n[00:03.00]第三句\n[00:04.00]第四句"}),
            )
            .await
            .unwrap();
        assert_eq!(saved.source, "自定义 LRC 歌词");
        assert_eq!(saved.lines.len(), 4);
        assert!(cache.normal_file(&track.id).is_file());
        assert!(cache.custom_file(&track.id).is_file());

        // 手动 lines 且 custom=false 时仅保留常规缓存。
        let manual = service
            .save_track_lyrics(
                &track,
                &json!({
                    "lines": [{"time": 1.0, "text": "手动", "trans": ""}],
                    "source": "手动选择歌词",
                    "custom": false
                }),
            )
            .await
            .unwrap();
        assert_eq!(manual.lines.len(), 1);
        assert!(!cache.custom_file(&track.id).exists());
        assert!(cache.normal_file(&track.id).is_file());

        // 空内容返回参数错误。
        assert!(matches!(
            service.save_track_lyrics(&track, &json!({"rawText": ""})).await,
            Err(CoreError::InvalidArgument(_))
        ));

        // 删除两个缓存文件。
        service.delete_track_lyrics(&track.id).unwrap();
        assert!(!cache.normal_file(&track.id).exists());
        assert!(!cache.custom_file(&track.id).exists());
        service.delete_track_lyrics("tr_missing").unwrap();
    }

    #[test]
    fn lyric_cache_rejects_path_traversal_and_writes_atomically() {
        let tmp = TempDir::new("lyric-cache-security");
        let cache = LyricCache::new(tmp.path().join("lyrics"));
        let decoy = tmp.path().join("escape.json");
        fs::write(&decoy, r#"{"lines":[],"source":"keep","offset":0.0}"#).unwrap();

        let payload = LyricPayload {
            lines: (0..4)
                .map(|i| LyricLine {
                    time: i as f64,
                    text: format!("line {i}"),
                    trans: String::new(),
                })
                .collect(),
            source: "atomic-v1".to_string(),
            offset: 0.0,
            is_custom: false,
        };

        for bad in ["../escape", "..\\escape", "sub/id", "sub\\id", "tr\0x", "", ".", ".."] {
            assert!(cache.read_normal(bad).is_none());
            assert!(cache.read_custom(bad).is_none());
            assert!(cache.read_cached(bad).is_none());
            assert!(matches!(
                cache.write(bad, &payload),
                Err(CoreError::InvalidArgument(_))
            ));
            assert!(matches!(
                cache.write_custom(bad, &payload),
                Err(CoreError::InvalidArgument(_))
            ));
            assert!(matches!(
                cache.delete(bad),
                Err(CoreError::InvalidArgument(_))
            ));
            assert!(matches!(
                cache.delete_custom(bad),
                Err(CoreError::InvalidArgument(_))
            ));
        }
        assert!(decoy.exists(), "非法 track_id 绝不能删除或覆盖上级目录文件");

        // 原子写入与覆写：不残留 .tmp 文件且内容完整。
        cache.write("tr_atomic", &payload).unwrap();
        let mut updated = payload.clone();
        updated.source = "atomic-v2".to_string();
        cache.write("tr_atomic", &updated).unwrap();
        assert_eq!(cache.read_cached("tr_atomic"), Some(updated));
        let leftovers: Vec<String> = fs::read_dir(cache.dir())
            .unwrap()
            .flatten()
            .map(|e| e.file_name().to_string_lossy().into_owned())
            .filter(|name| name.ends_with(".tmp"))
            .collect();
        assert!(leftovers.is_empty(), "原子写入不应残留临时文件：{leftovers:?}");
    }

    #[test]
    fn parse_lrc_lines_binary_search_matches_translation_precision_and_ties() {
        let lrc = [
            "[00:01.00]首句前",
            "[00:05.00]等距点",
            "[00:10.00]重复时间戳点",
            "[00:20.00]容差边界内",
            "[00:30.00]容差边界外",
        ]
        .join("\n");
        let trans = [
            "[00:04.80]左等距",
            "[00:05.20]右等距",
            "[00:10.10]第一条重复",
            "[00:10.10]第二条重复",
            "[00:20.44]刚好匹配",
            "[00:30.46]刚好超界",
        ]
        .join("\n");

        let parsed = parse_lrc_lines(&lrc, &trans);
        assert_eq!(parsed.len(), 5);
        assert_eq!(parsed[0].trans, "");
        assert_eq!(parsed[1].trans, "左等距", "等距时优先较早译文");
        assert_eq!(parsed[2].trans, "第一条重复", "重复时间戳时优先较早译文");
        assert_eq!(parsed[3].trans, "刚好匹配", "小于 0.45s 应命中");
        assert_eq!(parsed[4].trans, "", "等于或大于 0.45s 不应命中");
    }

    #[tokio::test]
    async fn search_netease_candidates_enforces_time_budget_and_concurrent_aggregation() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/ne/api/search/get/web" => {
                let q = req.query_param("s").unwrap_or_default();
                let id = match q.as_str() {
                    "q1" => 101,
                    "q2" => 102,
                    "q3" => 103,
                    _ => 104,
                };
                MockResponse::json(json!({
                    "result": {"songs": [{
                        "id": id,
                        "name": format!("晴天-{id}"),
                        "artists": [{"name": "周杰伦"}],
                        "duration": 240000
                    }]}
                }))
            }
            "/ne/api/song/lyric" => MockResponse::json(json!({
                "lrc": {"lyric": lrc_body("并发网易云", 5)},
                "tlyric": {"lyric": lrc_body("译文", 5)}
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let tmp = TempDir::new("lyrics-concurrent");
        let service = LyricsService::with_endpoints(
            tmp.path().join("lyrics"),
            LyricsEndpoints::new(
                server.base_url("/bili"),
                server.base_url("/ne"),
                server.base_url("/lrc"),
            ),
        )
        .unwrap();

        let queries = vec![
            "q1".to_string(),
            "q2".to_string(),
            "q3".to_string(),
            "q4".to_string(),
        ];
        let results = service
            .search_netease_candidates(&queries, "晴天", "周杰伦", true, 6)
            .await;
        assert_eq!(results.len(), 4);

        // 零时间预算立即返回空列表，不发起阻塞等待。
        let empty = service
            .search_netease_candidates_with_budget(
                &queries,
                "晴天",
                "周杰伦",
                true,
                6,
                Duration::ZERO,
            )
            .await;
        assert!(empty.is_empty());
    }

    #[tokio::test]
    async fn cd14_zero_offset_four_digit_lrc_srt_whitespace_sort_and_skip_preview_custom_cache() {
        // 1. 4 位小数 LRC 时间戳正确解析，不再丢行。
        let lrc = "[00:01.1234]四位小数\n[00:02.50000]五位小数";
        let lines = parse_lrc_lines(lrc, "");
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0].time, 1.123);
        assert_eq!(lines[1].time, 2.5);

        // 2. SRT 含空格/Tab 空行正确切分，且乱序字幕按时间排序。
        let srt = "2\n00:00:05,000 --> 00:00:06,000\n第二句\n   \t \n1\n00:00:01,250 --> 00:00:02,000\n第一句\n译文";
        let srt_lines = parse_srt_lines(srt);
        assert_eq!(srt_lines.len(), 2);
        assert_eq!(srt_lines[0].time, 1.25);
        assert_eq!(srt_lines[0].text, "第一句");
        assert_eq!(srt_lines[0].trans, "译文");
        assert_eq!(srt_lines[1].time, 5.0);
        assert_eq!(srt_lines[1].text, "第二句");

        // 3. cached_offset 尊重显式 Some(0.0)，不再被旧缓存非零偏移覆盖。
        let mut t = Track {
            id: "tr_zero_offset".to_string(),
            lyric_offset: Some(0.0),
            ..Track::default()
        };
        assert_eq!(cached_offset(&t, 1.5), 0.0);
        t.lyric_offset = None;
        assert_eq!(cached_offset(&t, 1.5), 1.5);

        // 4. preview_* 试听与自定义 q 查询不写磁盘歌词缓存。
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/ne/api/search/get/web" => MockResponse::json(json!({
                "result": {"songs": [{
                    "id": 999,
                    "name": "晴天",
                    "artists": [{"name": "周杰伦"}],
                    "duration": 240000
                }]}
            })),
            "/ne/api/song/lyric" => MockResponse::json(json!({
                "lrc": {"lyric": lrc_body("歌词行", 5)},
                "tlyric": {"lyric": ""}
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let tmp = TempDir::new("lyrics-cd14-no-cache");
        let lyric_dir = tmp.path().join("lyrics");
        let service = LyricsService::with_endpoints(
            &lyric_dir,
            LyricsEndpoints::new(
                server.base_url("/bili"),
                server.base_url("/ne"),
                server.base_url("/lrc"),
            ),
        )
        .unwrap();
        let settings = Settings::default();

        let preview_track = Track {
            id: "preview_BV1xx411c7mD_123".to_string(),
            title: "晴天".to_string(),
            artist: "周杰伦".to_string(),
            ..Track::default()
        };
        let prev_res = service
            .resolve_lyrics(&preview_track, &settings, None, false)
            .await
            .unwrap();
        assert_eq!(prev_res.lines.len(), 5);
        assert!(!lyric_dir.join("preview_BV1xx411c7mD_123.json").exists());

        let normal_track = Track {
            id: "tr_custom_q".to_string(),
            title: "晴天".to_string(),
            artist: "周杰伦".to_string(),
            ..Track::default()
        };
        let custom_res = service
            .resolve_lyrics(&normal_track, &settings, Some("晴天 周杰伦"), false)
            .await
            .unwrap();
        assert_eq!(custom_res.lines.len(), 5);
        assert!(!lyric_dir.join("tr_custom_q.json").exists());
    }

    #[tokio::test]
    async fn bw016_bw022_bw094_offset_bilingual_merge_no_trans_reuse_http_status_and_plain_lrclib() {
        // 1. BW-022: LRC [offset:ms] 标签生效（+500ms 提前 0.5s）。
        let with_offset = "[offset:500]\n[00:02.00]第一句\n[00:05.00]第二句";
        let offset_lines = parse_lrc_lines(with_offset, "");
        assert_eq!(offset_lines[0].time, 1.5);
        assert_eq!(offset_lines[1].time, 4.5);

        // 2. BW-022: 同时间戳双语粘贴行合并为 text + trans，绝不丢原文。
        let bilingual_paste = "[00:10.00]Hello World\n[00:10.00]你好世界\n[00:20.00]Next";
        let merged = parse_lrc_lines(bilingual_paste, "");
        assert_eq!(merged.len(), 2);
        assert_eq!(merged[0].text, "Hello World");
        assert_eq!(merged[0].trans, "你好世界");
        assert_eq!(merged[1].text, "Next");
        assert_eq!(merged[1].trans, "");

        // 3. BW-022: 译文匹配不跨相邻行重复复用，且优先给更近的原文行。
        let main = "[00:01.00]Line A\n[00:01.30]Line B";
        let trans = "[00:01.25]译文B";
        let matched = parse_lrc_lines(main, trans);
        assert_eq!(matched[0].trans, "", "不应抢占更贴近下一行的译文");
        assert_eq!(matched[1].trans, "译文B");

        // 4. BW-094: extract_lyric_queries_with_priority_ups 动态过滤自定义 priority_ups，无硬编码个人 UP 名。
        let custom_ups = vec![PriorityUp {
            mid: 1,
            name: "我的搬运台".to_string(),
            tag: "测试".to_string(),
        }];
        let q_custom = extract_lyric_queries_with_priority_ups("晴天", "我的搬运台", &custom_ups);
        assert_eq!(q_custom, vec!["晴天".to_string()]);
        let q_unlisted = extract_lyric_queries_with_priority_ups("晴天", "普通歌手A", &custom_ups);
        assert!(q_unlisted.contains(&"晴天 普通歌手A".to_string()));

        // 5. BW-016 + BW-022 + BW-094: HTTP 非 2xx 拒绝解析；LRCLIB 回退 plainLyrics；save_track_lyrics 置 is_custom = true。
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/ne/api/search/get/web" => MockResponse::text(500, r#"{"result":{"songs":[]}}"#),
            "/lrc/api/search" => MockResponse::json(json!([{
                "id": 777,
                "trackName": "晴天",
                "artistName": "周杰伦",
                "duration": 200,
                "syncedLyrics": "",
                "plainLyrics": "故事的小黄花\n从出生那年就飘着\n童年的荡秋千\n随记忆一直晃到现在"
            }])),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let tmp = TempDir::new("lyrics-bw022-bw094");
        let service = LyricsService::with_endpoints(
            tmp.path().join("lyrics"),
            LyricsEndpoints::new(
                server.base_url("/bili"),
                server.base_url("/ne"),
                server.base_url("/lrc"),
            ),
        )
        .unwrap();
        let track = sample_track("BV1PLAIN0001", 0, "晴天", "周杰伦");
        let resolved = service
            .resolve_lyrics(&track, &Settings::default(), None, false)
            .await
            .unwrap();
        assert!(!resolved.is_custom);
        assert!(resolved.source.contains("纯文本"));
        assert_eq!(resolved.lines.len(), 4);

        let saved = service
            .save_track_lyrics(
                &track,
                &json!({
                    "lines": [
                        {"time": 1.0, "text": "手动选词1", "trans": ""},
                        {"time": 2.0, "text": "手动选词2", "trans": ""},
                        {"time": 3.0, "text": "手动选词3", "trans": ""},
                        {"time": 4.0, "text": "手动选词4", "trans": ""}
                    ],
                    "source": "网易云 · 晴天",
                    "custom": false
                }),
            )
            .await
            .unwrap();
        assert!(saved.is_custom, "手动选词保存后 is_custom 必须为 true");
        let reloaded = service
            .resolve_lyrics(&track, &Settings::default(), None, false)
            .await
            .unwrap();
        assert!(reloaded.is_custom, "从缓存读回的手动选词必须保留 is_custom = true");
    }
}
