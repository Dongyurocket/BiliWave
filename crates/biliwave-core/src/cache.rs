//! 媒体缓存管理：缓存命中查找、容量统计、LRU 限额淘汰与清理。
//!
//! 本模块不持有全局锁，调用方（本地服务或移动端）负责串行化写操作。

use std::collections::HashSet;
use std::fs;
use std::path::{Component, Path, PathBuf};
use std::time::{Duration, SystemTime};

use serde::{Deserialize, Serialize};

use crate::paths::AppPaths;

/// 音频缓存文件可接受的扩展名顺序。
pub const AUDIO_CACHE_EXTENSIONS: [&str; 9] = [
    ".hires.m4a",
    ".m4a",
    ".mp3",
    ".flac",
    ".wav",
    ".ogg",
    ".webm",
    ".aac",
    ".mp4",
];

/// 封面缓存文件可接受的扩展名顺序。
pub const COVER_CACHE_EXTENSIONS: [&str; 4] = [".jpg", ".jpeg", ".png", ".webp"];

/// 音频缓存最小有效文件大小：不大于 4096 字节视为未完成缓存。
const MIN_AUDIO_CACHE_BYTES: u64 = 4096;

/// 封面缓存最小有效文件大小：不大于 256 字节视为无效封面。
const MIN_COVER_CACHE_BYTES: u64 = 256;

/// 真 LRU 命中刷新 `mtime` 的默认限频间隔：5 分钟（避免高频写元数据）。
pub const DEFAULT_LRU_TOUCH_INTERVAL: Duration = Duration::from_secs(300);

/// 启动清理孤儿 `.part` 临时文件的默认陈旧阈值：1 小时。
pub const DEFAULT_ORPHAN_PART_MAX_AGE: Duration = Duration::from_secs(3600);

/// 手动清空音频缓存时保护活跃在途 `.part` 下载文件的默认窗口：5 分钟（`BW-023`）。
pub const DEFAULT_ACTIVE_PART_PROTECT_AGE: Duration = Duration::from_secs(300);

/// 封面缓存默认 LRU 容量上限：100 MB（`BW-023`）。
pub const DEFAULT_MAX_COVER_CACHE_MB: i64 = 100;

/// 歌词缓存默认 LRU 容量上限：20 MB（`BW-023`，保护 `*.custom.json` 不被淘汰）。
pub const DEFAULT_MAX_LYRIC_CACHE_MB: i64 = 20;

/// 校验 `track_id` 或 `cache_key` 是否为安全的文件名主干（核心层路径穿越纵深防御，`CD-04`）。
///
/// 仅允许 1..=128 字节的 ASCII `[A-Za-z0-9_.-]`，拒绝 `.`、`..`、包含 `..`、冒号 `:`（Windows 盘符/ADS）、
/// 尾随点或空格、Windows 保留设备名（`CON`/`PRN`/`AUX`/`NUL`/`COM1..9`/`LPT1..9`），
/// 并断言 `Path::new(key)` 仅包含单一 `Component::Normal`。
pub fn is_safe_cache_key(key: &str) -> bool {
    if key.is_empty() || key.len() > 128 || key == "." || key == ".." {
        return false;
    }
    if key.contains("..") || key.ends_with('.') || key.ends_with(' ') {
        return false;
    }
    if !key
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.'))
    {
        return false;
    }
    let stem = key.split('.').next().unwrap_or("");
    if is_windows_reserved_device_name(stem) {
        return false;
    }
    let mut components = Path::new(key).components();
    matches!(components.next(), Some(Component::Normal(_))) && components.next().is_none()
}

fn is_windows_reserved_device_name(stem: &str) -> bool {
    let upper = stem.to_ascii_uppercase();
    matches!(
        upper.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    )
}

/// 缓存统计，JSON 字段为 `cachedCount` 与 `cachedBytes`。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct CacheStats {
    /// 非 `.part` 音频缓存文件数量。
    #[serde(rename = "cachedCount")]
    pub cached_count: usize,
    /// 非 `.part` 音频缓存文件字节总和。
    #[serde(rename = "cachedBytes")]
    pub cached_bytes: u64,
}

/// 缓存目录管理器。
///
/// 只持有三个缓存子目录路径，不做进程内状态缓存；所有判断均以文件系统为准。
/// 并发写入或清理时应由调用方以互斥锁串行化，避免与下载任务竞争同一文件。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CacheManager {
    audio_dir: PathBuf,
    cover_dir: PathBuf,
    lyric_dir: PathBuf,
    local_audio_dir: Option<PathBuf>,
}

impl CacheManager {
    /// 由应用路径集合构造，使用 `cache_dir/audio`、`cache_dir/covers`、`cache_dir/lyrics`
    /// 以及受管的 `local_audio_dir`。
    pub fn from_paths(paths: &AppPaths) -> Self {
        Self {
            audio_dir: paths.cache_audio_dir(),
            cover_dir: paths.cache_cover_dir(),
            lyric_dir: paths.cache_lyric_dir(),
            local_audio_dir: Some(paths.local_audio_dir.clone()),
        }
    }

    /// 由缓存根目录构造（自动补上 `audio`、`covers`、`lyrics` 子目录）。
    pub fn from_cache_dir(cache_dir: impl Into<PathBuf>) -> Self {
        let root = cache_dir.into();
        Self {
            audio_dir: root.join("audio"),
            cover_dir: root.join("covers"),
            lyric_dir: root.join("lyrics"),
            local_audio_dir: None,
        }
    }

    /// 由三个显式目录构造。
    pub fn new(
        audio_dir: impl Into<PathBuf>,
        cover_dir: impl Into<PathBuf>,
        lyric_dir: impl Into<PathBuf>,
    ) -> Self {
        Self {
            audio_dir: audio_dir.into(),
            cover_dir: cover_dir.into(),
            lyric_dir: lyric_dir.into(),
            local_audio_dir: None,
        }
    }

    /// 显式绑定受管的本地音频目录（用于安全校验与清理边界）。
    pub fn with_local_audio_dir(mut self, local_audio_dir: impl Into<PathBuf>) -> Self {
        self.local_audio_dir = Some(local_audio_dir.into());
        self
    }

    /// 受管本地音频目录（若已绑定）。
    pub fn local_audio_dir(&self) -> Option<&Path> {
        self.local_audio_dir.as_deref()
    }

    /// 音频缓存目录。
    pub fn audio_dir(&self) -> &Path {
        &self.audio_dir
    }

    /// 封面缓存目录。
    pub fn cover_dir(&self) -> &Path {
        &self.cover_dir
    }

    /// 歌词缓存目录。
    pub fn lyric_dir(&self) -> &Path {
        &self.lyric_dir
    }

    /// 查找已缓存的音频文件。
    ///
    /// 按 `[track_id, cache_key]` 顺序、再按扩展名顺序查找，仅接受
    /// 大小大于 4096 字节的普通文件；非法路径穿越 `track_id`/`cache_key` 直接拒绝。
    pub fn get_cached_audio_path(
        &self,
        track_id: &str,
        cache_key: Option<&str>,
    ) -> Option<PathBuf> {
        if !is_safe_cache_key(track_id) {
            return None;
        }
        let mut keys: Vec<&str> = Vec::with_capacity(2);
        keys.push(track_id);
        if let Some(key) = cache_key {
            if !key.is_empty() && key != track_id && is_safe_cache_key(key) {
                keys.push(key);
            }
        }
        for key in keys {
            for ext in AUDIO_CACHE_EXTENSIONS {
                let path = self.audio_dir.join(format!("{key}{ext}"));
                if is_regular_file_larger_than(&path, MIN_AUDIO_CACHE_BYTES) {
                    return Some(path);
                }
            }
        }
        None
    }

    /// 命中播放时查找音频缓存并按默认限频（5 分钟）刷新 `mtime`，维持真 LRU 顺序。
    pub fn record_audio_hit(
        &self,
        track_id: &str,
        cache_key: Option<&str>,
    ) -> Option<PathBuf> {
        self.record_audio_hit_with_interval(track_id, cache_key, DEFAULT_LRU_TOUCH_INTERVAL)
    }

    /// 命中播放时查找音频缓存并按自定义限频间隔刷新 `mtime`。
    pub fn record_audio_hit_with_interval(
        &self,
        track_id: &str,
        cache_key: Option<&str>,
        min_interval: Duration,
    ) -> Option<PathBuf> {
        let path = self.get_cached_audio_path(track_id, cache_key)?;
        let _ = self.touch_cached_file(&path, min_interval);
        Some(path)
    }

    /// 以默认限频间隔（5 分钟）刷新缓存音频文件的 `mtime` 以实现真 LRU 淘汰。
    ///
    /// 返回是否实际写入了新的修改时间。
    pub fn touch_audio_cache(&self, path: &Path) -> bool {
        self.touch_cached_file(path, DEFAULT_LRU_TOUCH_INTERVAL)
    }

    /// 当文件距上次修改时间不少于 `min_interval` 时刷新 `mtime`（`min_interval == 0` 总是刷新）。
    pub fn touch_cached_file(&self, path: &Path, min_interval: Duration) -> bool {
        let Ok(meta) = fs::metadata(path) else {
            return false;
        };
        if !meta.is_file() {
            return false;
        }
        let now = SystemTime::now();
        if !min_interval.is_zero() {
            if let Ok(modified) = meta.modified() {
                if now.duration_since(modified).unwrap_or(Duration::ZERO) < min_interval {
                    return false;
                }
            }
        }
        match fs::OpenOptions::new().write(true).open(path) {
            Ok(file) => file.set_modified(now).is_ok(),
            Err(_) => false,
        }
    }

    /// 查找已缓存的封面文件，仅接受大小大于 256 字节的普通文件；非法 `track_id` 直接返回 `None`。
    pub fn get_cached_cover_path(&self, track_id: &str) -> Option<PathBuf> {
        if !is_safe_cache_key(track_id) {
            return None;
        }
        for ext in COVER_CACHE_EXTENSIONS {
            let path = self.cover_dir.join(format!("{track_id}{ext}"));
            if is_regular_file_larger_than(&path, MIN_COVER_CACHE_BYTES) {
                return Some(path);
            }
        }
        None
    }

    /// 清理音频/封面/歌词缓存目录中残留时间达到或超过 `max_age` 的孤儿 `.part` 临时文件。
    ///
    /// 返回删除的文件总数。服务/应用启动时调用，避免异常崩溃遗留半截临时文件占用磁盘。
    pub fn cleanup_orphan_parts(&self, max_age: Duration) -> usize {
        let now = SystemTime::now();
        let mut removed = 0usize;
        for dir in [&self.audio_dir, &self.cover_dir, &self.lyric_dir] {
            let Ok(entries) = fs::read_dir(dir) else {
                continue;
            };
            for entry in entries.flatten() {
                let name = entry.file_name();
                if !name.to_string_lossy().ends_with(".part") {
                    continue;
                }
                let path = entry.path();
                let Ok(meta) = fs::metadata(&path) else {
                    continue;
                };
                if !meta.is_file() {
                    continue;
                }
                let stale = if max_age.is_zero() {
                    true
                } else {
                    meta.modified()
                        .ok()
                        .and_then(|modified| now.duration_since(modified).ok())
                        .map(|age| age >= max_age)
                        .unwrap_or(false)
                };
                if stale && fs::remove_file(&path).is_ok() {
                    removed += 1;
                }
            }
        }
        removed
    }

    /// 统计音频缓存目录下非 `.part` 普通文件的数量与字节总和。
    pub fn compute_cache_stats(&self) -> CacheStats {
        let mut stats = CacheStats::default();
        for entry in list_regular_files(&self.audio_dir, false) {
            stats.cached_count += 1;
            stats.cached_bytes = stats.cached_bytes.saturating_add(entry.size);
        }
        stats
    }

    /// 按容量上限（MB）淘汰音频缓存，并顺带将封面（100 MB）与歌词（20 MB）纳入 LRU 治理。
    ///
    /// - `max_cache_mb == 0`：删除音频缓存目录下全部非 `.part` 普通文件；
    /// - `max_cache_mb < 0`：不限制音频缓存，直接返回；
    /// - `max_cache_mb > 0`：按修改时间从新到旧保留文件，允许单个最新文件
    ///   在不超过上限 1.5 倍时单独保留。
    pub fn enforce_cache_limit(&self, max_cache_mb: i64) {
        if max_cache_mb < 0 {
            return;
        }
        enforce_dir_lru_limit(&self.audio_dir, max_cache_mb, true, |_| false);
        self.enforce_aux_cache_limits();
    }

    /// 按容量上限（MB）执行封面缓存目录 LRU 淘汰（默认 100 MB，跳过 `.part`）。
    pub fn enforce_cover_cache_limit(&self, max_cover_mb: i64) {
        if max_cover_mb < 0 {
            return;
        }
        enforce_dir_lru_limit(&self.cover_dir, max_cover_mb, false, |_| false);
    }

    /// 按容量上限（MB）执行歌词缓存目录 LRU 淘汰（默认 20 MB，跳过 `.part` 且保护 `*.custom.json` 用户自定义歌词）。
    pub fn enforce_lyric_cache_limit(&self, max_lyric_mb: i64) {
        if max_lyric_mb < 0 {
            return;
        }
        enforce_dir_lru_limit(&self.lyric_dir, max_lyric_mb, false, |path| {
            path.file_name()
                .and_then(|name| name.to_str())
                .is_some_and(|name| name.ends_with(".custom.json"))
        });
    }

    /// 执行封面（100 MB）与歌词（20 MB）辅助缓存的默认容量上限淘汰。
    pub fn enforce_aux_cache_limits(&self) {
        self.enforce_cover_cache_limit(DEFAULT_MAX_COVER_CACHE_MB);
        self.enforce_lyric_cache_limit(DEFAULT_MAX_LYRIC_CACHE_MB);
    }

    /// 清空音频缓存目录下普通文件，保护近 5 分钟内活跃写入的 `.part` 临时文件（`BW-023`），返回最新统计。
    pub fn clear_audio_cache(&self) -> CacheStats {
        self.clear_audio_cache_with_part_protect_age(DEFAULT_ACTIVE_PART_PROTECT_AGE)
    }

    /// 清空音频缓存目录，跳过修改时间在 `active_part_protect_age` 之内的活跃 `.part` 文件。
    pub fn clear_audio_cache_with_part_protect_age(
        &self,
        active_part_protect_age: Duration,
    ) -> CacheStats {
        let now = SystemTime::now();
        if let Ok(entries) = fs::read_dir(&self.audio_dir) {
            for entry in entries.flatten() {
                let path = entry.path();
                let Ok(meta) = fs::metadata(&path) else {
                    continue;
                };
                if !meta.is_file() {
                    continue;
                }
                let is_part = entry.file_name().to_string_lossy().ends_with(".part");
                if is_part && !active_part_protect_age.is_zero() {
                    let is_active = meta
                        .modified()
                        .ok()
                        .and_then(|modified| now.duration_since(modified).ok())
                        .map(|age| age < active_part_protect_age)
                        .unwrap_or(true);
                    if is_active {
                        continue;
                    }
                }
                let _ = fs::remove_file(&path);
            }
        }
        self.compute_cache_stats()
    }

    /// 删除某个曲目对应的音频缓存、封面缓存、歌词缓存及本地音频文件（无共享引用保护版本）。
    ///
    /// 若需避免误删拆章曲目共享的 `cache_key` 音频缓存，请使用 [`Self::cleanup_track_files_with_refcheck`]。
    pub fn cleanup_track_files(
        &self,
        track_id: &str,
        cache_key: Option<&str>,
        local_path: Option<&str>,
    ) {
        let empty = HashSet::new();
        self.cleanup_track_files_with_refcheck(track_id, cache_key, local_path, &empty);
    }

    /// 按剩余活跃缓存键集合保护共享音频缓存，并彻底清理不再被引用的曲目文件（`C-P0-4`）。
    ///
    /// - `active_cache_keys` 为删除该曲目后曲库中**其余曲目**仍引用的 `track_id` 与 `cache_key` 集合；
    /// - 若某个音频键仍在 `active_cache_keys` 中，则绝不删除其音频缓存；
    /// - 对不再被引用的音频键，删除全部 [`AUDIO_CACHE_EXTENSIONS`] 变体（不删在途 `.part`，陈旧 `.part` 由 [`Self::cleanup_orphan_parts`] 清理）；
    /// - 清理该 `track_id` 对应的全部封面缓存变体及歌词缓存（`.json` / `.custom.json`）；
    /// - `local_path` 仅在通过 [`resolve_managed_local_path`] 校验后删除。
    pub fn cleanup_track_files_with_refcheck(
        &self,
        track_id: &str,
        cache_key: Option<&str>,
        local_path: Option<&str>,
        active_cache_keys: &HashSet<String>,
    ) {
        if is_safe_cache_key(track_id) {
            if !active_cache_keys.contains(track_id) {
                self.remove_audio_variants(track_id);
            }
            for ext in COVER_CACHE_EXTENSIONS {
                let _ = fs::remove_file(self.cover_dir.join(format!("{track_id}{ext}")));
            }
            let _ = fs::remove_file(self.lyric_dir.join(format!("{track_id}.json")));
            let _ = fs::remove_file(self.lyric_dir.join(format!("{track_id}.custom.json")));
        }

        if let Some(key) = cache_key {
            if !key.is_empty()
                && key != track_id
                && is_safe_cache_key(key)
                && !active_cache_keys.contains(key)
            {
                self.remove_audio_variants(key);
            }
        }

        if let (Some(local), Some(managed_dir)) = (local_path, self.local_audio_dir.as_deref()) {
            if let Some(safe_path) = resolve_managed_local_path(local, managed_dir) {
                let _ = fs::remove_file(safe_path);
            }
        }
    }

    fn remove_audio_variants(&self, key: &str) {
        for ext in AUDIO_CACHE_EXTENSIONS {
            let _ = fs::remove_file(self.audio_dir.join(format!("{key}{ext}")));
        }
    }
}

/// 校验 `local_path` 经 `canonicalize` 后位于受管的 `managed_dir` 内且为普通文件。
///
/// 任何空路径、不存在路径、目录或通过相对路径/符号链接逃逸到 `managed_dir` 外的路径
/// 均返回 `None`，防止任意文件读取与任意文件删除（`C-P1-1`）。
pub fn resolve_managed_local_path(local_path: &str, managed_dir: &Path) -> Option<PathBuf> {
    let trimmed = local_path.trim();
    if trimmed.is_empty() || trimmed.contains('\0') {
        return None;
    }
    let canonical_dir = fs::canonicalize(managed_dir).ok()?;
    let canonical_file = fs::canonicalize(Path::new(trimmed)).ok()?;
    if !canonical_file.starts_with(&canonical_dir) {
        return None;
    }
    let meta = fs::metadata(&canonical_file).ok()?;
    if !meta.is_file() {
        return None;
    }
    Some(canonical_file)
}

fn enforce_dir_lru_limit<F>(dir: &Path, max_mb: i64, allow_single_oversize: bool, is_protected: F)
where
    F: Fn(&Path) -> bool,
{
    if max_mb == 0 {
        for entry in list_regular_files(dir, false) {
            if !is_protected(&entry.path) {
                let _ = fs::remove_file(&entry.path);
            }
        }
        return;
    }

    let limit_bytes = (max_mb as u64).saturating_mul(1024 * 1024);
    let single_file_limit = if allow_single_oversize {
        (limit_bytes as f64 * 1.5) as u64
    } else {
        limit_bytes
    };

    let mut files = list_regular_files(dir, false);
    // 修改时间降序：最新的文件优先保留；时间相同保持目录遍历的稳定顺序。
    files.sort_by_key(|entry| std::cmp::Reverse(entry.modified));

    let mut total: u64 = 0;
    for entry in files {
        if is_protected(&entry.path) {
            continue;
        }
        let size = entry.size;
        let keep = total.saturating_add(size) <= limit_bytes
            || (allow_single_oversize && total == 0 && size <= single_file_limit);
        if keep {
            total = total.saturating_add(size);
        } else {
            let _ = fs::remove_file(&entry.path);
        }
    }
}

fn is_regular_file_larger_than(path: &Path, threshold: u64) -> bool {
    fs::metadata(path)
        .map(|meta| meta.is_file() && meta.len() > threshold)
        .unwrap_or(false)
}

struct CacheFileEntry {
    path: PathBuf,
    size: u64,
    modified: SystemTime,
}

/// 列出目录下的普通文件（不递归）；`include_parts` 为 `false` 时忽略 `.part`。
fn list_regular_files(dir: &Path, include_parts: bool) -> Vec<CacheFileEntry> {
    let mut files = Vec::new();
    let Ok(entries) = fs::read_dir(dir) else {
        return files;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if !include_parts {
            let name = entry.file_name();
            if name.to_string_lossy().ends_with(".part") {
                continue;
            }
        }
        let Ok(meta) = fs::metadata(&path) else {
            continue;
        };
        if !meta.is_file() {
            continue;
        }
        files.push(CacheFileEntry {
            path,
            size: meta.len(),
            modified: meta.modified().unwrap_or(SystemTime::UNIX_EPOCH),
        });
    }
    files
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::TempDir;
    use std::time::Duration;

    fn write_bytes(path: &Path, len: usize) {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).unwrap();
        }
        fs::write(path, vec![b'x'; len]).unwrap();
    }

    fn set_mtime(path: &Path, secs: u64) {
        let file = fs::OpenOptions::new().write(true).open(path).unwrap();
        file.set_modified(SystemTime::UNIX_EPOCH + Duration::from_secs(secs))
            .unwrap();
    }

    fn make_cache(tag: &str) -> (TempDir, AppPaths, CacheManager) {
        let tmp = TempDir::new(tag);
        let paths = tmp.app_paths();
        paths.ensure_directories().unwrap();
        let cache = CacheManager::from_paths(&paths);
        (tmp, paths, cache)
    }

    #[test]
    fn audio_cache_lookup_respects_size_key_order_and_extension_order() {
        let (_tmp, _paths, cache) = make_cache("cache-audio-lookup");

        // 阈值边界：4096 不算命中，4097 才命中。
        let exact = cache.audio_dir().join("tr_exact.m4a");
        write_bytes(&exact, 4096);
        assert_eq!(cache.get_cached_audio_path("tr_exact", None), None);
        write_bytes(&exact, 4097);
        assert_eq!(
            cache.get_cached_audio_path("tr_exact", None),
            Some(exact.clone())
        );

        // 扩展名顺序：.hires.m4a 优先于 .m4a。
        let hires = cache.audio_dir().join("tr_order.hires.m4a");
        let m4a = cache.audio_dir().join("tr_order.m4a");
        write_bytes(&m4a, 5000);
        assert_eq!(cache.get_cached_audio_path("tr_order", None), Some(m4a));
        write_bytes(&hires, 5000);
        assert_eq!(cache.get_cached_audio_path("tr_order", None), Some(hires));

        // 曲目 id 优先于 cache_key；cache_key 为空字符串时忽略。
        let key_file = cache.audio_dir().join("shared_key.mp3");
        write_bytes(&key_file, 6000);
        assert_eq!(
            cache.get_cached_audio_path("tr_missing", Some("shared_key")),
            Some(key_file)
        );
        assert_eq!(cache.get_cached_audio_path("tr_missing", Some("")), None);
        let track_file = cache.audio_dir().join("tr_priority.aac");
        write_bytes(&track_file, 5000);
        assert_eq!(
            cache.get_cached_audio_path("tr_priority", Some("shared_key")),
            Some(track_file)
        );
    }

    #[test]
    fn cover_cache_lookup_respects_size_and_extension_order() {
        let (_tmp, _paths, cache) = make_cache("cache-cover-lookup");

        let jpg = cache.cover_dir().join("tr_cover.jpg");
        write_bytes(&jpg, 256);
        assert_eq!(cache.get_cached_cover_path("tr_cover"), None);
        write_bytes(&jpg, 257);
        assert_eq!(cache.get_cached_cover_path("tr_cover"), Some(jpg.clone()));

        let png = cache.cover_dir().join("tr_cover.png");
        write_bytes(&png, 300);
        assert_eq!(cache.get_cached_cover_path("tr_cover"), Some(jpg));

        let webp_only = cache.cover_dir().join("tr_webp.webp");
        write_bytes(&webp_only, 300);
        assert_eq!(cache.get_cached_cover_path("tr_webp"), Some(webp_only));
        assert_eq!(cache.get_cached_cover_path("tr_missing"), None);
    }

    #[test]
    fn cache_stats_ignore_parts_and_directories() {
        let (_tmp, _paths, cache) = make_cache("cache-stats");
        write_bytes(&cache.audio_dir().join("tr_a.m4a"), 128);
        write_bytes(&cache.audio_dir().join("tr_b.m4a"), 5000);
        write_bytes(&cache.audio_dir().join("tr_a.m4a.part"), 16);
        fs::create_dir_all(cache.audio_dir().join("nested")).unwrap();
        write_bytes(&cache.audio_dir().join("nested").join("inner.m4a"), 9000);
        write_bytes(&cache.cover_dir().join("tr_a.jpg"), 512);

        let stats = cache.compute_cache_stats();
        assert_eq!(
            stats,
            CacheStats {
                cached_count: 2,
                cached_bytes: 5128
            }
        );
        assert_eq!(
            serde_json::to_value(&stats).unwrap(),
            serde_json::json!({"cachedCount": 2, "cachedBytes": 5128})
        );
        assert_eq!(
            serde_json::from_value::<CacheStats>(
                serde_json::json!({"cachedCount": 2, "cachedBytes": 5128})
            )
            .unwrap(),
            stats
        );
    }

    #[test]
    fn enforce_limit_zero_removes_non_part_files_and_negative_is_unlimited() {
        let (_tmp, _paths, cache) = make_cache("cache-limit-zero");
        let audio_file = cache.audio_dir().join("tr_a.m4a");
        let part_file = cache.audio_dir().join("tr_a.m4a.part");
        let nested_dir = cache.audio_dir().join("nested");
        write_bytes(&audio_file, 128);
        write_bytes(&part_file, 16);
        fs::create_dir_all(&nested_dir).unwrap();

        cache.enforce_cache_limit(0);
        assert!(!audio_file.exists());
        assert!(part_file.exists(), ".part 文件不应被容量清理删除");
        assert!(nested_dir.is_dir());
        assert_eq!(cache.compute_cache_stats().cached_count, 0);

        let kept = cache.audio_dir().join("tr_kept.m4a");
        write_bytes(&kept, 4096);
        cache.enforce_cache_limit(-1);
        assert!(kept.exists(), "负值表示不限制缓存容量");
    }

    #[test]
    fn enforce_limit_evicts_lru_and_allows_single_oversize_file() {
        let (_tmp, _paths, cache) = make_cache("cache-limit-lru");
        let base = 1_700_000_000u64;
        // 1 MB 上限。最新文件超过上限但在 1.5 倍以内时允许单独保留。
        let giant = cache.audio_dir().join("giant.m4a");
        let huge = cache.audio_dir().join("huge.m4a");
        let small = cache.audio_dir().join("small.m4a");
        write_bytes(&giant, 1_600_000);
        set_mtime(&giant, base + 300);
        write_bytes(&huge, 1_200_000);
        set_mtime(&huge, base + 200);
        write_bytes(&small, 1000);
        set_mtime(&small, base + 100);
        let part = cache.audio_dir().join("stale.m4a.part");
        write_bytes(&part, 2_000_000);
        set_mtime(&part, base + 400);

        cache.enforce_cache_limit(1);

        assert!(!giant.exists(), "超过 1.5 倍上限的最新文件应被删除");
        assert!(huge.exists(), "首个不超过 1.5 倍上限的文件应被保留");
        assert!(!small.exists(), "后续超出限额的旧文件应被删除");
        assert!(part.exists(), ".part 文件不参与淘汰");
        assert_eq!(
            cache.compute_cache_stats(),
            CacheStats {
                cached_count: 1,
                cached_bytes: 1_200_000
            }
        );

        // 普通 LRU：清理后重新建立三档文件，旧文件因累计超限被淘汰。
        let _ = cache.clear_audio_cache();
        let old = cache.audio_dir().join("old.m4a");
        let mid = cache.audio_dir().join("mid.m4a");
        let new = cache.audio_dir().join("new.m4a");
        write_bytes(&old, 600_000);
        set_mtime(&old, base + 100);
        write_bytes(&mid, 300_000);
        set_mtime(&mid, base + 200);
        write_bytes(&new, 300_000);
        set_mtime(&new, base + 300);

        cache.enforce_cache_limit(1);

        assert!(!old.exists());
        assert!(mid.exists());
        assert!(new.exists());
        assert_eq!(
            cache.compute_cache_stats(),
            CacheStats {
                cached_count: 2,
                cached_bytes: 600_000
            }
        );
    }

    #[test]
    fn clear_audio_cache_protects_active_parts_removes_stale_parts_and_keeps_other_dirs() {
        let (_tmp, _paths, cache) = make_cache("cache-clear");
        let now_secs = SystemTime::now()
            .duration_since(SystemTime::UNIX_EPOCH)
            .unwrap()
            .as_secs();
        let audio_file = cache.audio_dir().join("tr_a.m4a");
        let active_part = cache.audio_dir().join("tr_active.m4a.part");
        let stale_part = cache.audio_dir().join("tr_stale.m4a.part");
        let nested_file = cache.audio_dir().join("nested").join("keep.m4a");
        let cover_file = cache.cover_dir().join("tr_a.jpg");
        let lyric_file = cache.lyric_dir().join("tr_a.json");
        write_bytes(&audio_file, 128);
        write_bytes(&active_part, 8);
        write_bytes(&stale_part, 8);
        set_mtime(&stale_part, now_secs.saturating_sub(600));
        write_bytes(&nested_file, 128);
        write_bytes(&cover_file, 512);
        write_bytes(&lyric_file, 64);

        let stats = cache.clear_audio_cache();
        assert_eq!(stats, CacheStats::default());
        assert!(!audio_file.exists());
        assert!(active_part.exists(), "5 分钟内活跃 .part 不应被清缓存误删");
        assert!(!stale_part.exists(), "超过 5 分钟陈旧 .part 应被清理");
        assert!(nested_file.exists(), "非顶层目录文件不应被递归删除");
        assert!(cover_file.exists(), "封面缓存不应被音频清理删除");
        assert!(lyric_file.exists(), "歌词缓存不应被音频清理删除");
    }

    #[test]
    fn bw023_cover_and_lyric_lru_caps_evict_oldest_and_protect_custom_lyrics() {
        let (_tmp, _paths, cache) = make_cache("cache-aux-lru");
        let base = 1_700_000_000u64;

        let old_cover = cache.cover_dir().join("old.jpg");
        let new_cover = cache.cover_dir().join("new.jpg");
        write_bytes(&old_cover, 700_000);
        set_mtime(&old_cover, base + 100);
        write_bytes(&new_cover, 600_000);
        set_mtime(&new_cover, base + 200);
        cache.enforce_cover_cache_limit(1);
        assert!(!old_cover.exists(), "超 1MB 时最旧封面应被淘汰");
        assert!(new_cover.exists(), "最新封面应被保留");

        let old_lyric = cache.lyric_dir().join("old.json");
        let new_lyric = cache.lyric_dir().join("new.json");
        let custom_lyric = cache.lyric_dir().join("mine.custom.json");
        write_bytes(&old_lyric, 700_000);
        set_mtime(&old_lyric, base + 100);
        write_bytes(&custom_lyric, 700_000);
        set_mtime(&custom_lyric, base + 50);
        write_bytes(&new_lyric, 600_000);
        set_mtime(&new_lyric, base + 200);
        cache.enforce_lyric_cache_limit(1);
        assert!(!old_lyric.exists(), "超限时旧自动歌词应被淘汰");
        assert!(new_lyric.exists(), "最新自动歌词应被保留");
        assert!(custom_lyric.exists(), "用户自定义 .custom.json 歌词不得被 LRU 淘汰");
    }

    #[test]
    fn cleanup_track_files_removes_audio_cover_and_local_file() {
        let (_tmp, paths, cache) = make_cache("cache-cleanup");
        let audio = cache.audio_dir().join("tr_clean.hires.m4a");
        let cover = cache.cover_dir().join("tr_clean.webp");
        let local = paths.local_audio_dir.join("tr_clean.mp3");
        write_bytes(&audio, 4097);
        write_bytes(&cover, 257);
        write_bytes(&local, 12);

        cache.cleanup_track_files("tr_clean", None, Some(local.to_str().unwrap()));

        assert!(!audio.exists());
        assert!(!cover.exists());
        assert!(!local.exists());

        // 曲目 id 无缓存时回退到共享 cacheKey，并忽略不存在的文件。
        let shared = cache.audio_dir().join("shared_key.mp3");
        write_bytes(&shared, 5000);
        cache.cleanup_track_files("tr_chapter", Some("shared_key"), None);
        assert!(!shared.exists());
        cache.cleanup_track_files("tr_missing", Some("missing_key"), None);
    }

    #[test]
    fn cleanup_track_files_refuses_to_delete_files_outside_managed_local_audio_dir() {
        let (tmp, paths, cache) = make_cache("cache-cleanup-boundary");
        let outside = tmp.path().join("secret.txt");
        write_bytes(&outside, 64);

        // 直接越界路径不得被删除。
        cache.cleanup_track_files("tr_evil", None, Some(outside.to_str().unwrap()));
        assert!(outside.exists(), "受管目录外的绝不能被删除");

        // 通过 .. 穿越路径也不得被删除。
        let traversal = paths.local_audio_dir.join("..").join("secret.txt");
        cache.cleanup_track_files("tr_evil2", None, Some(traversal.to_str().unwrap()));
        assert!(outside.exists(), "相对路径穿越目标绝不能被删除");

        // 未绑定 local_audio_dir 时 fail-closed 不删本地文件。
        let unbound = CacheManager::from_cache_dir(tmp.path().join("cache"));
        let inside = paths.local_audio_dir.join("inside.mp3");
        write_bytes(&inside, 32);
        unbound.cleanup_track_files("tr_unbound", None, Some(inside.to_str().unwrap()));
        assert!(inside.exists());

        // 合法受管目录内文件可正常校验与删除。
        assert!(resolve_managed_local_path(inside.to_str().unwrap(), &paths.local_audio_dir).is_some());
        assert!(resolve_managed_local_path(outside.to_str().unwrap(), &paths.local_audio_dir).is_none());
        cache.cleanup_track_files("tr_ok", None, Some(inside.to_str().unwrap()));
        assert!(!inside.exists());
    }

    #[test]
    fn cleanup_with_refcheck_preserves_shared_chapter_cache_until_last_reference() {
        let (_tmp, _paths, cache) = make_cache("cache-refcheck");
        let shared_hires = cache.audio_dir().join("shared_mix.hires.m4a");
        let shared_aac = cache.audio_dir().join("shared_mix.m4a");
        let shared_part = cache.audio_dir().join("shared_mix.m4a.part");
        let ch1_cover = cache.cover_dir().join("tr_ch1.jpg");
        let ch1_lyric = cache.lyric_dir().join("tr_ch1.json");
        let ch2_lyric = cache.lyric_dir().join("tr_ch2.json");

        write_bytes(&shared_hires, 5000);
        write_bytes(&shared_aac, 5000);
        write_bytes(&shared_part, 512);
        write_bytes(&ch1_cover, 300);
        write_bytes(&ch1_lyric, 64);
        write_bytes(&ch2_lyric, 64);

        // 还有兄弟章节引用 shared_mix：删单章仅删本曲封面/歌词，绝不删共享音频缓存。
        let active: HashSet<String> = ["tr_ch2".to_string(), "shared_mix".to_string()]
            .into_iter()
            .collect();
        cache.cleanup_track_files_with_refcheck("tr_ch1", Some("shared_mix"), None, &active);
        assert!(shared_hires.exists(), "共享 Hi-Res 音频缓存必须保留");
        assert!(shared_aac.exists(), "共享 AAC 音频缓存必须保留");
        assert!(shared_part.exists(), "共享 .part 必须保留");
        assert!(!ch1_cover.exists(), "已删章节的封面缓存应清理");
        assert!(!ch1_lyric.exists(), "已删章节的歌词缓存应清理");
        assert!(ch2_lyric.exists(), "其他章节的歌词缓存不应受影响");

        // 删除最后一章（active 为空）：彻底清理全部音频扩展名变体与歌词缓存；在途 .part 交由孤儿清理管理。
        let empty = HashSet::new();
        cache.cleanup_track_files_with_refcheck("tr_ch2", Some("shared_mix"), None, &empty);
        assert!(!shared_hires.exists());
        assert!(!shared_aac.exists());
        assert!(shared_part.exists());
        assert!(!ch2_lyric.exists());
    }

    #[test]
    fn record_audio_hit_updates_mtime_for_true_lru_eviction() {
        let (_tmp, _paths, cache) = make_cache("cache-true-lru");
        let now_secs = SystemTime::now()
            .duration_since(SystemTime::UNIX_EPOCH)
            .unwrap()
            .as_secs();

        let old = cache.audio_dir().join("tr_old.m4a");
        let mid = cache.audio_dir().join("tr_mid.m4a");
        let new = cache.audio_dir().join("tr_new.m4a");
        write_bytes(&old, 600_000);
        set_mtime(&old, now_secs.saturating_sub(3600));
        write_bytes(&mid, 300_000);
        set_mtime(&mid, now_secs.saturating_sub(1800));
        write_bytes(&new, 300_000);
        set_mtime(&new, now_secs.saturating_sub(600));

        // 命中播放最老的 tr_old：mtime 被刷新为当前时间，跃升为最新使用。
        let hit = cache.record_audio_hit("tr_old", None);
        assert_eq!(hit, Some(old.clone()));
        // 限频保护：短时间内再次 touch 不会重复写磁盘元数据。
        assert!(!cache.touch_audio_cache(&old));

        // 1 MB 上限：优先保留 tr_old (600KB) + tr_new (300KB)，淘汰最久未播的 tr_mid。
        cache.enforce_cache_limit(1);
        assert!(old.exists(), "刚命中播放的旧文件应按真 LRU 保留");
        assert!(new.exists(), "次新文件应保留");
        assert!(!mid.exists(), "最久未播文件应被 LRU 淘汰");
    }

    #[test]
    fn cleanup_orphan_parts_removes_stale_and_preserves_fresh_parts() {
        let (_tmp, _paths, cache) = make_cache("cache-orphan-parts");
        let now_secs = SystemTime::now()
            .duration_since(SystemTime::UNIX_EPOCH)
            .unwrap()
            .as_secs();

        let stale_audio = cache.audio_dir().join("tr_stale.m4a.part");
        let fresh_audio = cache.audio_dir().join("tr_fresh.m4a.part");
        let completed_audio = cache.audio_dir().join("tr_done.m4a");
        let stale_cover = cache.cover_dir().join("tr_stale.jpg.part");

        write_bytes(&stale_audio, 5000);
        set_mtime(&stale_audio, now_secs.saturating_sub(7200));
        write_bytes(&fresh_audio, 5000);
        set_mtime(&fresh_audio, now_secs.saturating_sub(60));
        write_bytes(&completed_audio, 5000);
        set_mtime(&completed_audio, now_secs.saturating_sub(7200));
        write_bytes(&stale_cover, 500);
        set_mtime(&stale_cover, now_secs.saturating_sub(7200));

        let removed = cache.cleanup_orphan_parts(DEFAULT_ORPHAN_PART_MAX_AGE);
        assert_eq!(removed, 2);
        assert!(!stale_audio.exists());
        assert!(!stale_cover.exists());
        assert!(fresh_audio.exists(), "正在下载中的新 .part 不应被误删");
        assert!(completed_audio.exists(), "完整缓存文件不应被孤儿清理删除");
    }

    #[test]
    fn cache_manager_rejects_path_traversal_keys() {
        let (_tmp, _paths, cache) = make_cache("cache-traversal");
        // 在缓存根目录放一个诱饵文件，模拟 `../escape.m4a` 穿越目标。
        let parent_dir = cache.audio_dir().parent().unwrap();
        let decoy_audio = parent_dir.join("escape.m4a");
        let decoy_cover = parent_dir.join("escape.jpg");
        let decoy_lyric = parent_dir.join("escape.json");
        write_bytes(&decoy_audio, 8000);
        write_bytes(&decoy_cover, 1024);
        write_bytes(&decoy_lyric, 128);

        for bad in [
            "../escape",
            "..\\escape",
            "a/b",
            "a\\b",
            "tr\0evil",
            "",
            ".",
            "..",
            "C:evil",
            "foo:ads",
            "CON",
            "con.m4a",
            "PRN",
            "AUX",
            "NUL",
            "nul.jpg",
            "COM1",
            "LPT9.json",
            "trailing.",
            "trailing ",
            "中文键",
        ] {
            assert!(!is_safe_cache_key(bad), "应拒绝非法键 {bad:?}");
            assert_eq!(cache.get_cached_audio_path(bad, None), None);
            assert_eq!(cache.get_cached_audio_path("tr_ok", Some(bad)), None);
            assert_eq!(cache.get_cached_cover_path(bad), None);
            cache.cleanup_track_files(bad, Some(bad), None);
        }
        assert!(!is_safe_cache_key(&"a".repeat(129)));
        assert!(is_safe_cache_key("tr_0123456789"));
        assert!(is_safe_cache_key("preview_BV1xx411c7mD_12345"));

        assert!(decoy_audio.exists(), "路径穿越绝不得删除上级目录音频");
        assert!(decoy_cover.exists(), "路径穿越绝不得删除上级目录封面");
        assert!(decoy_lyric.exists(), "路径穿越绝不得删除上级目录歌词");
    }

    #[test]
    fn d01_mp4_audio_cache_variant_is_discovered_removed_and_cleared() {
        let (_tmp, _paths, cache) = make_cache("cache-mp4-ext");
        assert!(AUDIO_CACHE_EXTENSIONS.contains(&".mp4"));

        let mp4 = cache.audio_dir().join("tr_durl.mp4");
        write_bytes(&mp4, 8192);
        assert_eq!(
            cache.get_cached_audio_path("tr_durl", None),
            Some(mp4.clone()),
            ".mp4 回退缓存必须可被 get_cached_audio_path 命中"
        );
        assert_eq!(cache.compute_cache_stats().cached_count, 1);

        // 纯音频 .m4a 存在时优先于 .mp4。
        let m4a = cache.audio_dir().join("tr_durl.m4a");
        write_bytes(&m4a, 8192);
        assert_eq!(cache.get_cached_audio_path("tr_durl", None), Some(m4a.clone()));

        // 删除曲目时 remove_audio_variants 同步清理 .mp4 与 .m4a。
        cache.cleanup_track_files("tr_durl", None, None);
        assert!(!mp4.exists(), "cleanup_track_files 必须清理 .mp4 缓存文件");
        assert!(!m4a.exists());

        // 清空音频缓存同样清理 .mp4。
        let mp4_clear = cache.audio_dir().join("tr_durl2.mp4");
        write_bytes(&mp4_clear, 8192);
        let stats = cache.clear_audio_cache();
        assert!(!mp4_clear.exists());
        assert_eq!(stats.cached_count, 0);
    }
}
