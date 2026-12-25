//! BiliWave 双端共享核心。
//!
//! 本 crate 保持纯 Rust 与平台无关：不依赖平台 GUI、不绑定系统 OpenSSL，
//! 通过路径解析与凭据存储等接缝由 Windows 与 Android 宿主注入平台能力。

#![deny(unsafe_code)]

pub mod bilibili;
pub mod cache;
pub mod collections;
pub mod credentials;
pub mod error;
pub mod library;
pub mod lyrics;
pub mod paths;
pub mod update;
mod util;
pub mod wbi;
#[cfg(test)]
mod test_support;

pub use cache::{
    is_safe_cache_key, resolve_managed_local_path, CacheManager, CacheStats,
    DEFAULT_ACTIVE_PART_PROTECT_AGE, DEFAULT_LRU_TOUCH_INTERVAL, DEFAULT_MAX_COVER_CACHE_MB,
    DEFAULT_MAX_LYRIC_CACHE_MB, DEFAULT_ORPHAN_PART_MAX_AGE,
};
pub use collections::{
    apply_cid_backfill, clean_collection_fallback_title, collection_group_key,
    collection_kind_for_key, derive_collection_title, group_library_tracks,
    sort_collection_members, LibraryCollectionItem, LibraryCollectionKind, LibraryDisplayEntry,
    LibrarySortOrder,
};
pub use credentials::{CredentialStore, MemoryCredentialStore};
pub use error::CoreError;
pub use library::{
    default_priority_ups, normalize_global_play_mode, parse_library_json, smart_clean_meta,
    ChapterSplitResult, EnrichedTrack, ImportResult, LibraryDocument, LibraryImportMode,
    LibraryStore, PatchSource, Playlist, PriorityUp, SanitizedImportReport, Settings,
    SettingsPatchResult, SettingsView, Track, TrackImportItem, CORRUPT_LIBRARY_READONLY_MSG,
};
pub use paths::{
    detect_runtime_mode, AppPaths, PlatformDirs, RuntimeMode, APP_DIR_NAME, PORTABLE_FLAG_FILE,
};
pub use wbi::{
    derive_mixin_key, sign_wbi_params, sign_wbi_params_at, WbiKeyCache, WBI_KEY_TTL,
    WBI_MIXIN_KEY_ENC_TAB,
};
pub use bilibili::{
    build_default_http_client, build_request_headers, clear_login_settings,
    extract_batch_video_inputs, extract_bili_cookie_fields, extract_bvid_and_page_local,
    extract_collection_ref_local, is_pure_music_item, matches_search_query,
    normalize_bili_media_url, parse_chapters, parse_description_chapters, parse_duration_str,
    parse_priority_up_mid, parse_view_point_chapters, render_qr_svg, AudioStreamInfo, BiliClient,
    BiliCookieLogin, BiliEndpoints, BiliHeaders, BiliUserProfile, BiliVideoItem, BuvidCache,
    Chapter, ChapterTimeline, CollectionItemsPage, CollectionLinkKind, FavFolder, FavItemsPage,
    ParsedCollectionRef,
    QrLoginPoll, QrLoginResponse, RecommendResult, ResolveResult, ResolvedItem, ResolvedSeason,
    SearchResult, SpaceVideosQuery, VideoStreamInfo, DEFAULT_PRIORITY_UP_TAG,
};
pub use util::{hmac_sha256_hex, replace_file_atomic, write_file_atomic};
pub use lyrics::{
    delete_lyric_cache, extract_lyric_queries, extract_lyric_queries_with_priority_ups,
    parse_custom_lyrics_input, parse_lrc_lines, parse_srt_lines, read_lyric_cache,
    score_lyric_candidate, write_lyric_cache, LyricCache, LyricCandidate, LyricLine, LyricPayload,
    LyricSearchResponse, LyricsEndpoints, LyricsService, DEFAULT_BILI_SUBTITLE_BUDGET,
};
pub use update::{
    check_latest_release, check_latest_release_with_endpoints, download_and_verify_update,
    download_and_verify_update_strict, download_and_verify_update_strict_with_endpoints,
    download_and_verify_update_with_endpoints, is_newer_version, lookup_sha256_for_asset,
    parse_semver, parse_sha256sums, sha256_file_hex, sha256_hex, validate_release_download_url,
    validate_release_download_url_with_hosts, SemVer, UpdateCheckResult, UpdateClient,
    UpdateEndpoints, UpdateTarget, ALLOWED_UPDATE_HOSTS, DEFAULT_GITHUB_OWNER, DEFAULT_GITHUB_REPO,
    DEFAULT_RELEASES_LATEST_URL, DEFAULT_RELEASES_PAGE_URL, MAX_UPDATE_DOWNLOAD_BYTES,
};
