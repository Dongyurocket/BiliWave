//! 媒体缓存管理：缓存命中查找、容量统计、LRU 限额淘汰与清理。
//!
//! 行为与只读基线 `server.py` 中 `get_cached_audio_path`、`get_cached_cover_path`、
//! `enforce_cache_limit`、`compute_cache_stats` 与 `handle_cache_clear` 保持一致。
//! 本模块不持有全局锁，调用方（本地服务或未来移动端）负责串行化写操作。

use std::fs;
use std::path::{Path, PathBuf};
use std::time::SystemTime;

use serde::{Deserialize, Serialize};

use crate::paths::AppPaths;

/// 音频缓存文件可接受的扩展名顺序。
pub const AUDIO_CACHE_EXTENSIONS: [&str; 8] = [
    ".hires.m4a",
    ".m4a",
    ".mp3",
    ".flac",
    ".wav",
    ".ogg",
    ".webm",
    ".aac",
];

/// 封面缓存文件可接受的扩展名顺序。
pub const COVER_CACHE_EXTENSIONS: [&str; 4] = [".jpg", ".jpeg", ".png", ".webp"];

/// 音频缓存最小有效文件大小：不大于 4096 字节视为未完成缓存。
const MIN_AUDIO_CACHE_BYTES: u64 = 4096;

/// 封面缓存最小有效文件大小：不大于 256 字节视为无效封面。
const MIN_COVER_CACHE_BYTES: u64 = 256;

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
}

impl CacheManager {
    /// 由应用路径集合构造，使用 `cache_dir/audio`、`cache_dir/covers`、`cache_dir/lyrics`。
    pub fn from_paths(paths: &AppPaths) -> Self {
        Self {
            audio_dir: paths.cache_audio_dir(),
            cover_dir: paths.cache_cover_dir(),
            lyric_dir: paths.cache_lyric_dir(),
        }
    }

    /// 由缓存根目录构造（自动补上 `audio`、`covers`、`lyrics` 子目录）。
    pub fn from_cache_dir(cache_dir: impl Into<PathBuf>) -> Self {
        let root = cache_dir.into();
        Self {
            audio_dir: root.join("audio"),
            cover_dir: root.join("covers"),
            lyric_dir: root.join("lyrics"),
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
        }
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
    /// 大小大于 4096 字节的普通文件。
    pub fn get_cached_audio_path(
        &self,
        track_id: &str,
        cache_key: Option<&str>,
    ) -> Option<PathBuf> {
        let mut keys: Vec<&str> = Vec::with_capacity(2);
        keys.push(track_id);
        if let Some(key) = cache_key {
            if !key.is_empty() {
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

    /// 查找已缓存的封面文件，仅接受大小大于 256 字节的普通文件。
    pub fn get_cached_cover_path(&self, track_id: &str) -> Option<PathBuf> {
        for ext in COVER_CACHE_EXTENSIONS {
            let path = self.cover_dir.join(format!("{track_id}{ext}"));
            if is_regular_file_larger_than(&path, MIN_COVER_CACHE_BYTES) {
                return Some(path);
            }
        }
        None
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

    /// 按容量上限（MB）淘汰音频缓存。
    ///
    /// - `max_cache_mb == 0`：删除音频缓存目录下全部非 `.part` 普通文件；
    /// - `max_cache_mb < 0`：不限制，直接返回；
    /// - `max_cache_mb > 0`：按修改时间从新到旧保留文件，允许单个最新文件
    ///   在不超过上限 1.5 倍时单独保留（与基线保持一致）。
    pub fn enforce_cache_limit(&self, max_cache_mb: i64) {
        if max_cache_mb < 0 {
            return;
        }
        if max_cache_mb == 0 {
            for entry in list_regular_files(&self.audio_dir, false) {
                let _ = fs::remove_file(&entry.path);
            }
            return;
        }

        let limit_bytes = (max_cache_mb as u64).saturating_mul(1024 * 1024);
        let single_file_limit = (limit_bytes as f64 * 1.5) as u64;

        let mut files = list_regular_files(&self.audio_dir, false);
        // 修改时间降序：最新的文件优先保留；时间相同保持目录遍历的稳定顺序。
        files.sort_by(|a, b| b.modified.cmp(&a.modified));

        let mut total: u64 = 0;
        for entry in files {
            let size = entry.size;
            let keep = total.saturating_add(size) <= limit_bytes
                || (total == 0 && size <= single_file_limit);
            if keep {
                total = total.saturating_add(size);
            } else {
                let _ = fs::remove_file(&entry.path);
            }
        }
    }

    /// 清空音频缓存目录下全部普通文件（含 `.part` 临时文件），返回最新统计。
    pub fn clear_audio_cache(&self) -> CacheStats {
        if let Ok(entries) = fs::read_dir(&self.audio_dir) {
            for entry in entries.flatten() {
                let path = entry.path();
                if is_regular_file(&path) {
                    let _ = fs::remove_file(&path);
                }
            }
        }
        self.compute_cache_stats()
    }

    /// 删除某个曲目对应的音频缓存、封面缓存及本地音频文件。
    ///
    /// 音频缓存仍按 `get_cached_audio_path(track_id, cache_key)` 的阈值与顺序定位；
    /// 所有删除操作忽略不存在的文件与删除失败（与基线清理逻辑一致）。
    pub fn cleanup_track_files(
        &self,
        track_id: &str,
        cache_key: Option<&str>,
        local_path: Option<&str>,
    ) {
        if let Some(path) = self.get_cached_audio_path(track_id, cache_key) {
            let _ = fs::remove_file(path);
        }
        if let Some(path) = self.get_cached_cover_path(track_id) {
            let _ = fs::remove_file(path);
        }
        if let Some(local) = local_path {
            if !local.is_empty() {
                let _ = fs::remove_file(local);
            }
        }
    }
}

fn is_regular_file(path: &Path) -> bool {
    fs::metadata(path)
        .map(|meta| meta.is_file())
        .unwrap_or(false)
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
    fn clear_audio_cache_removes_parts_but_keeps_other_dirs() {
        let (_tmp, _paths, cache) = make_cache("cache-clear");
        let audio_file = cache.audio_dir().join("tr_a.m4a");
        let part_file = cache.audio_dir().join("tr_a.m4a.part");
        let nested_file = cache.audio_dir().join("nested").join("keep.m4a");
        let cover_file = cache.cover_dir().join("tr_a.jpg");
        let lyric_file = cache.lyric_dir().join("tr_a.json");
        write_bytes(&audio_file, 128);
        write_bytes(&part_file, 8);
        write_bytes(&nested_file, 128);
        write_bytes(&cover_file, 512);
        write_bytes(&lyric_file, 64);

        let stats = cache.clear_audio_cache();
        assert_eq!(stats, CacheStats::default());
        assert!(!audio_file.exists());
        assert!(!part_file.exists());
        assert!(nested_file.exists(), "非顶层目录文件不应被递归删除");
        assert!(cover_file.exists(), "封面缓存不应被音频清理删除");
        assert!(lyric_file.exists(), "歌词缓存不应被音频清理删除");
    }

    #[test]
    fn cleanup_track_files_removes_audio_cover_and_local_file() {
        let (tmp, _paths, cache) = make_cache("cache-cleanup");
        let audio = cache.audio_dir().join("tr_clean.hires.m4a");
        let cover = cache.cover_dir().join("tr_clean.webp");
        let local = tmp.path().join("local_audio").join("tr_clean.mp3");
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
}
