package com.biliwave.android.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/** Reserved ID prefix for ephemeral discover-preview tracks that never enter `library.json`. */
const val PREVIEW_ID_PREFIX = "preview_"

/** Builds the deterministic ephemeral preview track ID `preview_{bvid}_{cid}`. */
fun previewTrackId(bvid: String, cid: Long): String = "$PREVIEW_ID_PREFIX${bvid}_$cid"

/**
 * Priority recommended UP creator entry matching `LibraryV1.settings.priorityUps`.
 */
@Serializable
data class PriorityUpItem(
    val mid: Long,
    val name: String,
    val tag: String = "",
)

/**
 * Logged-in Bilibili account summary (non-sensitive display fields only).
 */
@Serializable
data class BiliUserInfo(
    val mid: Long = 0L,
    val uname: String = "",
    val face: String = "",
    @SerialName("vipStatus")
    val vipType: Int = 0,
    val vipLabel: String = "",
    val level: Int = 0,
)

/**
 * 4-mode playback enumeration matching `LibraryV1.settings.playMode` & `Playlist.defaultPlayMode`.
 *
 * Legacy `"sequence"` wire values normalize seamlessly to [LIST_LOOP] for v1 compatibility.
 */
enum class PlayMode(val wireValue: String, val labelZh: String) {
    LIST_LOOP("list_loop", "列表循环"),
    SHUFFLE("shuffle", "随机播放"),
    REPEAT_ONE("single", "单曲循环"),
    ORDER_ONCE("order_once", "播完停止");

    fun next(): PlayMode = when (this) {
        LIST_LOOP -> SHUFFLE
        SHUFFLE -> REPEAT_ONE
        REPEAT_ONE -> ORDER_ONCE
        ORDER_ONCE -> LIST_LOOP
    }

    companion object {
        fun fromWire(value: String?): PlayMode = when (value?.trim()?.lowercase()) {
            "shuffle", "random" -> SHUFFLE
            "single", "repeat_one", "one" -> REPEAT_ONE
            "order_once", "order", "once", "no_loop" -> ORDER_ONCE
            "list_loop", "sequence", "loop", "all", null, "" -> LIST_LOOP
            else -> LIST_LOOP
        }

        /**
         * Parses an optional playlist-level `defaultPlayMode` wire value.
         * Returns `null` when absent, blank, `"follow_global"`, or unrecognized.
         */
        fun fromOptionalWire(value: String?): PlayMode? {
            val clean = value?.trim()?.lowercase()
            if (clean.isNullOrEmpty() || clean == "follow_global") return null
            return when (clean) {
                "list_loop", "sequence" -> LIST_LOOP
                "shuffle", "random" -> SHUFFLE
                "single", "repeat_one", "one" -> REPEAT_ONE
                "order_once" -> ORDER_ONCE
                else -> null
            }
        }

        /**
         * Normalizes a playlist `defaultPlayMode` patch input into canonical wire string or `null` (clear).
         * Throws [IllegalArgumentException] on unknown non-empty values (matching Rust core validation).
         */
        fun normalizePlaylistDefaultWire(value: String?): String? {
            val clean = value?.trim()?.lowercase()
            if (clean.isNullOrEmpty() || clean == "follow_global") return null
            return when (clean) {
                "list_loop", "sequence" -> LIST_LOOP.wireValue
                "shuffle" -> SHUFFLE.wireValue
                "single" -> REPEAT_ONE.wireValue
                "order_once" -> ORDER_ONCE.wireValue
                else -> throw IllegalArgumentException("不支持的歌单默认播放模式：$value")
            }
        }
    }
}

/**
 * Track model matching `biliwave-core::library::Track` (`LibraryV1`).
 */
@Serializable
data class TrackItem(
    val id: String,
    val source: String = "bilibili",
    val bvid: String = "",
    val cid: Long = 0L,
    val page: Int = 1,
    val title: String = "Untitled",
    val artist: String = "Unknown",
    val album: String = "",
    val cover: String = "",
    val duration: Long = 0L,
    val sourceUrl: String = "",
    val favorite: Boolean = false,
    val trimStart: Double = 0.0,
    val trimEnd: Double = 0.0,
    val playCount: Long = 0L,
    val addedAt: Long = 0L,
    @SerialName("local_path")
    val localPath: String? = null,
    val cacheKey: String? = null,
    val isChapter: Boolean? = null,
    val lyricOffset: Double? = null,
    val quality: String? = null,
    val cached: Boolean = false,
    val collectionId: String? = null,
    val collectionTitle: String? = null,
) {
    /** True for ephemeral discover-preview tracks; never serialized into `library.json`. */
    val isPreview: Boolean
        get() = id.startsWith(PREVIEW_ID_PREFIX)
}

/**
 * Input payload for importing tracks into the library.
 */
@Serializable
data class TrackImportInput(
    val source: String = "bilibili",
    val bvid: String = "",
    val cid: Long = 0L,
    val page: Int = 1,
    val title: String = "Untitled",
    val artist: String = "Unknown",
    val album: String = "",
    val cover: String = "",
    val duration: Long = 0L,
    val sourceUrl: String = "",
    val localPath: String? = null,
    val collectionId: String? = null,
    val collectionTitle: String? = null,
)

/**
 * Partial update patch for an existing track.
 */
@Serializable
data class TrackPatch(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val favorite: Boolean? = null,
    val trimStart: Double? = null,
    val trimEnd: Double? = null,
    val lyricOffset: Double? = null,
    val incrementPlayCount: Boolean = false,
    val collectionTitle: String? = null,
)

/**
 * Playlist model matching `biliwave-core::library::Playlist` (`LibraryV1`).
 */
@Serializable
data class PlaylistItem(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val defaultPlayMode: String? = null,
) {
    val resolvedDefaultPlayMode: PlayMode?
        get() = PlayMode.fromOptionalWire(defaultPlayMode)
}

/**
 * Sanitized settings view matching `biliwave-core::library::SettingsView`.
 * Never holds raw `sessdata` or `biliJct`; those live strictly in [com.biliwave.android.security.CredentialStore].
 */
@Serializable
data class SettingsViewData(
    val volume: Double = 0.85,
    val playMode: String = PlayMode.LIST_LOOP.wireValue,
    val visualizer: Boolean = false,
    val vinylMode: Boolean = false,
    val autoCache: Boolean = true,
    val maxCacheMB: Long = 500L,
    val dedeUserId: String = "",
    val buvid3: String = "",
    val user: BiliUserInfo? = null,
    val preferredQn: Int = 0,
    val enableHiRes: Boolean = true,
    val priorityUps: List<PriorityUpItem> = defaultPriorityUps(),
    val hasCookie: Boolean = false,
) {
    companion object {
        fun defaultPriorityUps(): List<PriorityUpItem> = listOf(
            PriorityUpItem(mid = 9_666_167L, name = "VV音乐局", tag = "Hi-Res 无损"),
            PriorityUpItem(mid = 3_493_082_817_366_845L, name = "JLRS-jayfm", tag = "百万录音棚"),
        )
    }
}

/**
 * Partial update patch for user settings.
 */
@Serializable
data class SettingsPatch(
    val volume: Double? = null,
    val playMode: String? = null,
    val visualizer: Boolean? = null,
    val vinylMode: Boolean? = null,
    val autoCache: Boolean? = null,
    val maxCacheMB: Long? = null,
    val preferredQn: Int? = null,
    val enableHiRes: Boolean? = null,
)

/**
 * Cache usage snapshot matching `biliwave-core::cache::CacheStats`.
 */
@Serializable
data class CacheStatsData(
    val cachedCount: Int = 0,
    val cachedBytes: Long = 0L,
)

/**
 * Top-level `library.json` v1 document schema (sanitized, cross-platform compatible with Windows).
 */
@Serializable
data class LibraryDocumentV1(
    val version: Int = 1,
    val tracks: List<TrackItem> = emptyList(),
    val playlists: List<PlaylistItem> = emptyList(),
    val settings: SettingsViewData = SettingsViewData(),
)

/**
 * Audio quality preference tier matching `biliwave-core::bilibili::pick_audio_stream` (`BW-056`).
 *
 * `preferredQn` values map directly to Bilibili DASH audio selection in Rust core:
 * - `0`: auto-highest (Hi-Res FLAC when `enableHiRes` is on, otherwise highest AAC)
 * - `80`: high quality (192K AAC, skipping Hi-Res/Dolby)
 * - `64`: standard quality (132K AAC, balanced for mobile networks)
 * - `32`: data-saver quality (64K AAC, minimal cellular data usage)
 */
enum class AudioQualityPreference(
    val qn: Int,
    val labelZh: String,
    val descriptionZh: String,
) {
    AUTO(0, "自动最高", "优先无损或最高可用音质"),
    HIGH(80, "高音质（192K）", "优先 192K 高码率，跳过无损流"),
    STANDARD(64, "标准音质（132K）", "均衡 132K 码率，适合移动网络"),
    SAVER(32, "省流音质（64K）", "64K 低流量模式，节省蜂窝流量");

    companion object {
        fun fromQn(qn: Int): AudioQualityPreference = when {
            qn <= 0 || qn >= 112 -> AUTO
            qn >= 80 -> HIGH
            qn >= 64 -> STANDARD
            else -> SAVER
        }
    }
}

/**
 * Backup restore mode matching `biliwave-core::library::LibraryImportMode` (`BW-019`).
 */
enum class LibraryImportMode(val wireValue: String, val labelZh: String) {
    REPLACE("replace", "覆盖恢复"),
    MERGE("merge", "合并导入");

    companion object {
        fun fromWire(value: String?): LibraryImportMode = when (value?.trim()?.lowercase()) {
            "merge" -> MERGE
            else -> REPLACE
        }
    }
}

/**
 * Sanitized backup import summary matching `biliwave-core::library::SanitizedImportReport` (`BW-019`).
 */
@Serializable
data class SanitizedImportReport(
    val mode: String = LibraryImportMode.REPLACE.wireValue,
    val importedTracks: Int = 0,
    val skippedDeadLocalTracks: Int = 0,
    val importedPlaylists: Int = 0,
    val orphanLocalFiles: List<String> = emptyList(),
    val cleanedOrphanLocalFiles: Int = 0,
)

/**
 * Result of `importTracksV2` including the newly created or targeted playlist (`BW-056`).
 */
@Serializable
data class TrackImportOutcome(
    val added: List<TrackItem> = emptyList(),
    val playlist: PlaylistItem? = null,
)

/**
 * Result of `cleanTrackNamesByIds` (`BW-056`).
 */
@Serializable
data class CleanTrackNamesOutcome(
    val cleaned: Int = 0,
    val tracks: List<TrackItem> = emptyList(),
)

/**
 * Runtime library state returned to UI layers.
 */
data class LibrarySnapshot(
    val tracks: List<TrackItem>,
    val playlists: List<PlaylistItem>,
    val settings: SettingsViewData,
    val cacheStats: CacheStatsData,
    val degradedFromCorrupt: Boolean = false,
    val corruptBackupPath: String? = null,
    val importReport: SanitizedImportReport? = null,
)

/**
 * Bilingual synchronized lyric line.
 */
@Serializable
data class LyricLineItem(
    val timeSec: Double,
    val text: String,
    val trans: String = "",
)

/**
 * Parsed lyrics payload for a track.
 */
@Serializable
data class LyricDocument(
    val trackId: String,
    val source: String = "none",
    val offsetSec: Double = 0.0,
    val lines: List<LyricLineItem> = emptyList(),
    val isCustom: Boolean = false,
)

/**
 * Search candidate returned by lyric search providers.
 */
@Serializable
data class LyricSearchResult(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val source: String = "netease",
    val rawLrc: String = "",
    val preview: String = "",
    val lineCount: Int = 0,
    val hasTrans: Boolean = false,
    val lines: List<LyricLineItem> = emptyList(),
)

/**
 * Stream quality option matching `biliwave-core::bilibili::QualityOption` (`BW-056`).
 */
@Serializable
data class QualityOptionData(
    val qn: Int = 0,
    val label: String = "",
    val vip: Boolean = false,
)

/**
 * Audio stream descriptor handed directly to AndroidX Media3 `ExoPlayer`.
 */
@Serializable
data class ResolvedStream(
    val trackId: String,
    val url: String,
    val backupUrls: List<String> = emptyList(),
    val mimeType: String = "audio/mp4",
    val qualityLabel: String = "标准音质",
    val isLocalFile: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val expiresAtEpochSec: Long = 0L,
    val qualities: List<QualityOptionData> = emptyList(),
    val activeQn: Int = 0,
    val hasFlac: Boolean = false,
    val bitrate: Long = 0L,
    val codecs: String = "",
    val isPreview: Boolean = false,
    val timelengthMs: Long? = null,
) {
    fun isExpired(nowEpochSec: Long = System.currentTimeMillis() / 1000L, safetyMarginSec: Long = 120L): Boolean {
        if (isLocalFile || expiresAtEpochSec <= 0L) return false
        return nowEpochSec + safetyMarginSec >= expiresAtEpochSec
    }
}

/**
 * Resolved Bilibili video/audio candidate returned before importing to library.
 */
@Serializable
data class ResolvedBiliCandidate(
    val bvid: String,
    val cid: Long = 0L,
    val page: Int = 1,
    val title: String,
    val artist: String,
    val cover: String = "",
    val duration: Long = 0L,
    val sourceUrl: String = "",
    val album: String = "",
    val collectionId: String? = null,
    val collectionTitle: String? = null,
)

/**
 * Cross-BV Bilibili `ugc_season` collection attached to a single resolved video
 * (matches `biliwave-core::bilibili::ResolvedSeason`).
 */
@Serializable
data class ResolvedSeasonData(
    val seasonId: Long = 0L,
    val collectionId: String = "",
    val title: String = "",
    val artist: String = "",
    val cover: String = "",
    val items: List<ResolvedBiliCandidate> = emptyList(),
)

/**
 * Full V2 resolution payload matching `biliwave-core::bilibili::ResolveResult` + `requestedPage`.
 *
 * Covers single/multi-P videos (with optional `ugc_season`), direct collection/favlist/series links
 * (`collectionKind` in `season` / `fav` / `series`), and multi-line batch input (`collectionKind == "batch"`).
 */
@Serializable
data class ResolveInputOutcome(
    val title: String = "",
    val artist: String = "",
    val cover: String = "",
    val isMultiPart: Boolean = false,
    val requestedPage: Int? = null,
    val collectionId: String? = null,
    val collectionKind: String? = null,
    val season: ResolvedSeasonData? = null,
    val items: List<ResolvedBiliCandidate> = emptyList(),
) {
    /** True when input directly resolved a Bilibili cross-BV collection/favlist/series link. */
    val isCrossBvidCollection: Boolean
        get() = collectionKind in setOf("season", "fav", "series")

    /** True when input resolved multiple independent links/BV tokens as a batch. */
    val isBatchInput: Boolean
        get() = collectionKind == "batch"

    /** True when a single video belongs to a Bilibili `ugc_season` that the user can opt to switch into. */
    val hasSeasonOption: Boolean
        get() = season != null && season.items.isNotEmpty() && collectionKind == null
}

@Serializable
enum class QrLoginStatus(val labelZh: String) {
    PENDING("等待扫码"),
    SCANNED("已扫码，请在手机上确认"),
    CONFIRMED("登录成功"),
    EXPIRED("二维码已过期"),
    ERROR("登录出错"),
}

/**
 * QR code login session state.
 */
@Serializable
data class QrLoginState(
    val status: QrLoginStatus,
    val qrKey: String = "",
    val qrUrl: String = "",
    val message: String = "",
    val user: BiliUserInfo? = null,
) {
    val isPollingActive: Boolean
        get() = status == QrLoginStatus.PENDING || status == QrLoginStatus.SCANNED

    val isRetryableFailure: Boolean
        get() = status == QrLoginStatus.EXPIRED || status == QrLoginStatus.ERROR

    /**
     * Merges a poll response into the current QR session without losing `qrUrl` or `qrKey`.
     */
    fun mergePollResult(polled: QrLoginState): QrLoginState = copy(
        status = polled.status,
        qrKey = polled.qrKey.ifBlank { this.qrKey },
        qrUrl = polled.qrUrl.ifBlank { this.qrUrl },
        message = polled.message.ifBlank { polled.status.labelZh },
        user = polled.user ?: this.user,
    )
}

/**
 * Item displayed in Discover / Search / Favorite folder lists.
 */
@Serializable
data class DiscoverItem(
    val bvid: String,
    val cid: Long = 0L,
    val title: String,
    val artist: String,
    val cover: String = "",
    val duration: Long = 0L,
    val playCount: Long = 0L,
    val tag: String = "",
    val sourceUrl: String = "",
)

/** Stable in-memory identity key for a discover item (`bvid_cid`). */
fun DiscoverItem.identityKey(): String = "${bvid}_${cid}"

/** Builds an ephemeral in-memory preview track that is never written to `library.json`. */
fun DiscoverItem.toPreviewTrackItem(): TrackItem = TrackItem(
    id = previewTrackId(bvid, cid),
    source = "bilibili",
    bvid = bvid,
    cid = cid,
    page = 1,
    title = title.ifBlank { "Untitled" },
    artist = artist.ifBlank { "Unknown" },
    cover = cover,
    duration = duration.coerceAtLeast(0L),
    sourceUrl = sourceUrl.ifBlank {
        if (bvid.isNotBlank()) "https://www.bilibili.com/video/$bvid" else ""
    },
    favorite = false,
    quality = null,
)

/** Builds a `library.json` import payload from a discover card. */
fun DiscoverItem.toImportInput(): TrackImportInput = TrackImportInput(
    source = "bilibili",
    bvid = bvid,
    cid = cid,
    page = 1,
    title = title,
    artist = artist,
    cover = cover,
    duration = duration,
    sourceUrl = sourceUrl,
)

/** Builds a `library.json` import payload from a track (used when promoting preview tracks). */
fun TrackItem.toImportInput(): TrackImportInput = TrackImportInput(
    source = source.ifBlank { "bilibili" },
    bvid = bvid,
    cid = cid,
    page = page.coerceAtLeast(1),
    title = title,
    artist = artist,
    album = album,
    cover = cover,
    duration = duration,
    sourceUrl = sourceUrl,
    localPath = localPath,
    collectionId = collectionId,
    collectionTitle = collectionTitle,
)

internal class DiscoverLibraryLookup(tracks: List<TrackItem>) {
    private val byVideo = HashMap<String, TrackItem>()
    private val byPart = HashMap<String, TrackItem>()

    init {
        for (track in tracks) {
            // L-06: chapter slices (`isChapter == true`) are derived edits of one source video and
            // must never satisfy a discover card lookup, otherwise importing the original video
            // would be blocked by an unrelated chapter track sharing the same bvid.
            if (track.source != "bilibili" || track.isPreview || track.isChapter == true || track.bvid.isBlank()) continue
            byVideo.putIfAbsent(track.bvid, track)
            byPart.putIfAbsent("${track.bvid}_${track.cid}", track)
        }
    }

    operator fun get(item: DiscoverItem): TrackItem? =
        if (item.cid == 0L) byVideo[item.bvid] else byPart[item.identityKey()]
}

/**
 * Matches a discover card against formal library tracks.
 *
 * Multi-part cards (`cid > 0`) match precisely on `(bvid, cid)`; single-part search cards
 * (`cid == 0`) fall back to matching by `bvid` so they still show the in-library check.
 */
fun List<TrackItem>.findLibraryTrackFor(item: DiscoverItem): TrackItem? {
    if (item.bvid.isBlank()) return null
    return firstOrNull { track ->
        track.source == "bilibili" &&
            !track.isPreview &&
            track.isChapter != true &&
            track.bvid == item.bvid &&
            (item.cid == 0L || track.cid == item.cid)
    }
}

/**
 * Explicit queue-mode provenance replacing the ambiguous boolean `isModeOverride` (`L-08`).
 *
 * - [None]: the queue follows `settings.playMode`.
 * - [PlaylistDefault]: a playlist-level `defaultPlayMode` temporarily overrides the global mode.
 * - [CollectionGuard]: a collection is guarded against `shuffle` without mutating global settings.
 */
sealed interface QueueModeOverride {
    val isActive: Boolean
        get() = this !is None

    data object None : QueueModeOverride

    data class PlaylistDefault(val playlistId: String) : QueueModeOverride

    data class CollectionGuard(val collectionKey: String) : QueueModeOverride
}

/** Discover recommendation channel modes matching `biliwave-core::bilibili::fetch_recommend`. */
enum class DiscoverRecommendMode(val wireValue: String, val labelZh: String) {
    UPS("ups", "精选 UP"),
    FOR_YOU("for_you", "为你推荐"),
    HIRES("hires", "Hi-Res"),
    VOCAL("vocal", "翻唱"),
    MIX("mix", "歌单");

    companion object {
        fun fromWire(value: String?): DiscoverRecommendMode =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: UPS
    }
}

/** Sort order for the priority-UP aggregation feed. */
enum class UpSortOrder(val wireValue: String, val labelZh: String) {
    CLICK("click", "最热"),
    PUBDATE("pubdate", "最新"),
}

/** Sort order for Bilibili music search. */
enum class SearchSortOrder(val wireValue: String, val labelZh: String) {
    TOTALRANK("totalrank", "综合"),
    CLICK("click", "最多播放"),
    PUBDATE("pubdate", "最新发布"),
    DM("dm", "最多弹幕"),
    STOW("stow", "最多收藏"),
}

/** Result of adding a priority UP via FFI (`add_priority_up_json`). */
@Serializable
data class PriorityUpMutationResult(
    val priorityUps: List<PriorityUpItem> = emptyList(),
    val added: Boolean = false,
    val message: String = "",
)

/** Wrapper for `delete_priority_up_json` response `{ "priorityUps": [...] }`. */
@Serializable
data class PriorityUpListPayload(
    val priorityUps: List<PriorityUpItem> = emptyList(),
)

/** Result of splitting a compilation track into chapter tracks and a playlist. */
@Serializable
data class ChapterSplitOutcome(
    val count: Int = 0,
    val playlist: PlaylistItem = PlaylistItem(id = "", name = ""),
    val tracks: List<TrackItem> = emptyList(),
)

/**
 * Refreshed Bilibili authentication status returned by `refreshAuthStatusJson` (`LD-06(c)`).
 */
@Serializable
data class AuthStatusData(
    val loggedIn: Boolean = false,
    val hasCookie: Boolean = false,
    val user: BiliUserInfo? = null,
)

/**
 * Paginated favorite folder response matching `biliwave-core::bilibili::FavItemsPage` / `CollectionItemsPage` (`LD-13`, `BW-055`).
 */
@Serializable
data class FavItemsPage(
    val items: List<DiscoverItem> = emptyList(),
    val hasMore: Boolean = false,
    val truncated: Boolean = false,
)

/**
 * Folder / collection kind matching `biliwave-core::bilibili::FavFolder::kind`.
 */
@Serializable
enum class FavFolderKind(val wireValue: String, val labelZh: String) {
    @SerialName("created")
    CREATED("created", "自建"),

    @SerialName("season")
    SEASON("season", "合集"),

    @SerialName("collected_folder")
    COLLECTED_FOLDER("collected_folder", "订阅");

    val isCollected: Boolean
        get() = this != CREATED

    companion object {
        fun fromWire(value: String?): FavFolderKind = when (value?.trim()?.lowercase()) {
            "season" -> SEASON
            "collected_folder", "collected", "subscribed" -> COLLECTED_FOLDER
            else -> CREATED
        }
    }
}

/**
 * Category filter for Discover Favorites and Batch Subscribed Collections sheet.
 */
enum class FavCategoryFilter(val labelZh: String) {
    ALL("全部"),
    COLLECTED("我追的"),
    CREATED("自建"),
}

/**
 * Bilibili user favorite folder or subscribed season/collection metadata
 * (matches `biliwave-core::bilibili::FavFolder` and accepts both `count` and `mediaCount` JSON keys).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FavFolderItem(
    val id: Long,
    val mediaId: Long = id,
    val title: String,
    @JsonNames("count")
    val mediaCount: Int = 0,
    val kind: String? = null,
    val upperName: String? = null,
    val upperMid: Long? = null,
    val cover: String? = null,
    val invalid: Boolean = false,
) {
    val resolvedKind: FavFolderKind
        get() = FavFolderKind.fromWire(kind)

    val isCollected: Boolean
        get() = resolvedKind.isCollected

    /** Stable composite key (`"${resolvedKind.wireValue}:$id"`) preventing ID collisions across kinds. */
    val compositeKey: String
        get() = "${resolvedKind.wireValue}:$id"

    /** Effective media/season numeric ID used for upstream queries. */
    val effectiveMediaId: Long
        get() = if (mediaId > 0L) mediaId else id

    /** Canonical library `collectionId` matching `biliwave-core` (`bili_season_<id>` / `bili_fav_<id>`). */
    val collectionId: String
        get() = if (resolvedKind == FavFolderKind.SEASON) "bili_season_$id" else "bili_fav_$id"
}

/**
 * Bundle of user-created favorite folders and subscribed collections/folders
 * returned by `getFavoriteFoldersV2`.
 */
@Serializable
data class FavFoldersBundle(
    val folders: List<FavFolderItem> = emptyList(),
    val collectedFolders: List<FavFolderItem> = emptyList(),
) {
    /** Merges created and collected folders while deduplicating by [FavFolderItem.compositeKey]. */
    fun merged(): List<FavFolderItem> =
        (folders + collectedFolders).distinctBy { it.compositeKey }
}

/**
 * Application update check result matching `biliwave-core::update::UpdateCheckResult`.
 */
@Serializable
data class UpdateCheckInfo(
    val currentVersion: String = "",
    val latestVersion: String = "",
    val tagName: String = "",
    val hasUpdate: Boolean = false,
    val publishedAt: String = "",
    val releaseNotes: String = "",
    val releaseUrl: String = "",
    val assetName: String? = null,
    val downloadUrl: String? = null,
    val assetSizeBytes: Long? = null,
    val expectedSha256: String? = null,
)

/** Kind of grouped collection derived inside the Library view. */
enum class LibraryCollectionKind {
    MULTI_PART,
    CHAPTERS,
    CUSTOM,
}

/** Top-level filter tab inside the redesigned Library screen. */
enum class LibraryFilterTab(val labelZh: String) {
    ALL("全部"),
    FAVORITES("收藏"),
    CACHED("已缓存"),
    COLLECTIONS("合集"),
}

/**
 * Aggregated collection node in the Library view (multi-part Bilibili video, chapter split,
 * or explicit custom collection via `collectionId`).
 */
data class LibraryCollectionItem(
    val key: String,
    val kind: LibraryCollectionKind,
    val bvid: String,
    val title: String,
    val artist: String,
    val cover: String,
    val tracks: List<TrackItem>,
    val totalCountInLibrary: Int,
    val totalDurationSec: Long,
    val latestAddedAt: Long,
    val totalPlayCount: Long,
    val autoExpandedBySearch: Boolean = false,
    val showingMatchedOnly: Boolean = false,
)

/** Unified display entry rendered by the Library list (either a standalone track or a collection). */
sealed interface LibraryDisplayEntry {
    val key: String

    data class SingleTrack(val track: TrackItem) : LibraryDisplayEntry {
        override val key: String get() = "track:${track.id}"
    }

    data class Collection(val collection: LibraryCollectionItem) : LibraryDisplayEntry {
        override val key: String get() = collection.key
    }
}

/**
 * Persisted resume progress for an audiobook/multi-part collection or long audio track.
 */
@Serializable
data class CollectionProgress(
    val collectionKey: String,
    val lastTrackId: String,
    val lastPage: Int = 1,
    val lastPositionMs: Long = 0L,
    val lastDurationMs: Long = 0L,
    val completed: Boolean = false,
    val updatedAtEpochMs: Long = 0L,
)
