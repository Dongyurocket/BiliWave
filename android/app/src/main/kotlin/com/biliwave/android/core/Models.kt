package com.biliwave.android.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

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
)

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
 * Runtime library state returned to UI layers.
 */
data class LibrarySnapshot(
    val tracks: List<TrackItem>,
    val playlists: List<PlaylistItem>,
    val settings: SettingsViewData,
    val cacheStats: CacheStatsData,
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
    val cid: Long,
    val page: Int = 1,
    val title: String,
    val artist: String,
    val cover: String = "",
    val duration: Long = 0L,
    val sourceUrl: String = "",
)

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

/**
 * Bilibili user favorite folder metadata.
 */
@Serializable
data class FavFolderItem(
    val id: Long,
    val mediaId: Long,
    val title: String,
    val mediaCount: Int = 0,
    val cover: String = "",
)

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
