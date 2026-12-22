package com.biliwave.android.core

import android.content.Context
import android.util.Log
import com.biliwave.android.playback.StreamHeaderRegistry
import com.biliwave.android.security.CredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import uniffi.biliwave_ffi.BiliWaveFfiCore

/**
 * Production [BiliWaveCoreGateway] backed by the real Rust shared core
 * (`crates/biliwave-core` via `crates/biliwave-ffi` UniFFI).
 *
 * Falls back to [LocalDemoCoreGateway] only when running outside Android (e.g., pure JVM tests
 * without Android native `.so` binaries loaded).
 */
class UniffiCoreGateway(
    private val credentialStore: CredentialStore,
    private val fallback: BiliWaveCoreGateway,
) : BiliWaveCoreGateway {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    @Volatile
    private var nativeCore: BiliWaveFfiCore? = null

    @Volatile
    private var nativeBanner: String? = null

    private val qrUrlByKey = java.util.concurrent.ConcurrentHashMap<String, String>()

    override val backendName: String
        get() = nativeBanner ?: "${fallback.backendName} (JVM Fallback)"

    fun isUsingNativeCore(): Boolean = nativeCore != null

    override fun initPaths(dataDir: String, cacheDir: String) {
        val loaded = runCatching {
            val core = BiliWaveFfiCore(dataDir, cacheDir)
            val banner = core.coreVersion()
            val sessdata = credentialStore.load(CredentialStore.KEY_SESSDATA).orEmpty()
            val biliJct = credentialStore.load(CredentialStore.KEY_BILI_JCT).orEmpty()
            val dedeUserId = credentialStore.load(CredentialStore.KEY_DEDE_USER_ID).orEmpty()
            if (sessdata.isNotBlank() || biliJct.isNotBlank() || dedeUserId.isNotBlank()) {
                core.setCredentials(sessdata, biliJct, dedeUserId)
            }
            nativeCore = core
            nativeBanner = banner
            runCatching { Log.i(TAG, "Loaded real Rust UniFFI core: $banner") }
            true
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Native biliwave_ffi unavailable, using fallback: ${err.message}") }
        }.getOrDefault(false)

        if (!loaded) {
            fallback.initPaths(dataDir, cacheDir)
        }
    }

    override suspend fun loadLibrary(): LibrarySnapshot = withNativeOrFallback(
        native = { core ->
            val dto = json.decodeFromString<FfiLibrarySnapshotDto>(core.loadLibraryJson())
            LibrarySnapshot(
                tracks = dto.tracks,
                playlists = dto.playlists,
                settings = dto.settings,
                cacheStats = dto.cacheStats,
            )
        },
        fallbackCall = { fallback.loadLibrary() },
    )

    override suspend fun resolveBilibiliUrl(input: String): List<ResolvedBiliCandidate> = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<List<ResolvedBiliCandidate>>(core.resolveBilibiliUrlJson(input))
        },
        fallbackCall = { fallback.resolveBilibiliUrl(input) },
    )

    override suspend fun importTracks(
        items: List<TrackImportInput>,
        playlistId: String?,
        newPlaylistName: String?,
    ): List<TrackItem> = withNativeOrFallback(
        native = { core ->
            val raw = json.encodeToString(items)
            val resultJson = core.importTracksJson(raw, playlistId, newPlaylistName)
            json.decodeFromString<List<TrackItem>>(resultJson)
        },
        fallbackCall = { fallback.importTracks(items, playlistId, newPlaylistName) },
    )

    override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem = withNativeOrFallback(
        native = { core ->
            val patchObj = buildJsonObject {
                patch.title?.let { put("title", it) }
                patch.artist?.let { put("artist", it) }
                patch.favorite?.let { put("favorite", it) }
                patch.trimStart?.let { put("trimStart", it) }
                patch.trimEnd?.let { put("trimEnd", it) }
                patch.lyricOffset?.let { put("lyricOffset", it) }
                if (patch.incrementPlayCount) put("incrementPlayCount", true)
            }
            val updatedJson = core.patchTrackJson(trackId, json.encodeToString(JsonObject.serializer(), patchObj))
            json.decodeFromString<TrackItem>(updatedJson)
        },
        fallbackCall = { fallback.patchTrack(trackId, patch) },
    )

    override suspend fun deleteTrack(trackId: String) = withNativeOrFallback(
        native = { core ->
            core.deleteTrack(trackId)
            Unit
        },
        fallbackCall = { fallback.deleteTrack(trackId) },
    )

    override suspend fun cleanTrackNames(): Int = withNativeOrFallback(
        native = { core -> core.cleanTrackNames().toInt() },
        fallbackCall = { fallback.cleanTrackNames() },
    )

    override suspend fun createPlaylist(name: String, trackIds: List<String>): PlaylistItem = withNativeOrFallback(
        native = { core ->
            val createdJson = core.createPlaylistJson(name, json.encodeToString(trackIds))
            json.decodeFromString<PlaylistItem>(createdJson)
        },
        fallbackCall = { fallback.createPlaylist(name, trackIds) },
    )

    override suspend fun updatePlaylist(
        playlistId: String,
        name: String?,
        trackIds: List<String>?,
    ): PlaylistItem = withNativeOrFallback(
        native = { core ->
            val idsJson = trackIds?.let { json.encodeToString(it) }
            val updatedJson = core.updatePlaylistJson(playlistId, name, idsJson)
            json.decodeFromString<PlaylistItem>(updatedJson)
        },
        fallbackCall = { fallback.updatePlaylist(playlistId, name, trackIds) },
    )

    override suspend fun deletePlaylist(playlistId: String) = withNativeOrFallback(
        native = { core -> core.deletePlaylist(playlistId) },
        fallbackCall = { fallback.deletePlaylist(playlistId) },
    )

    override suspend fun patchSettings(patch: SettingsPatch): SettingsViewData = withNativeOrFallback(
        native = { core ->
            val patchObj = buildJsonObject {
                patch.volume?.let { put("volume", it) }
                patch.playMode?.let { put("playMode", it) }
                patch.visualizer?.let { put("visualizer", it) }
                patch.vinylMode?.let { put("vinylMode", it) }
                patch.autoCache?.let { put("autoCache", it) }
                patch.maxCacheMB?.let { put("maxCacheMB", it) }
                patch.preferredQn?.let { put("preferredQn", it) }
                patch.enableHiRes?.let { put("enableHiRes", it) }
            }
            val updatedJson = core.patchSettingsJson(json.encodeToString(JsonObject.serializer(), patchObj))
            json.decodeFromString<SettingsViewData>(updatedJson)
        },
        fallbackCall = { fallback.patchSettings(patch) },
    )

    override suspend fun getCacheStats(): CacheStatsData = withNativeOrFallback(
        native = { core -> json.decodeFromString<CacheStatsData>(core.getCacheStatsJson()) },
        fallbackCall = { fallback.getCacheStats() },
    )

    override suspend fun clearCache(): CacheStatsData = withNativeOrFallback(
        native = { core -> json.decodeFromString<CacheStatsData>(core.clearCacheJson()) },
        fallbackCall = { fallback.clearCache() },
    )

    override suspend fun resolveAudioStream(trackId: String): ResolvedStream = withNativeOrFallback(
        native = { core -> json.decodeFromString<ResolvedStream>(core.resolveAudioStreamJson(trackId)) },
        fallbackCall = { fallback.resolveAudioStream(trackId) },
    )

    override suspend fun getLyrics(trackId: String): LyricDocument = withNativeOrFallback(
        native = { core -> json.decodeFromString<LyricDocument>(core.getLyricsJson(trackId, false)) },
        fallbackCall = { fallback.getLyrics(trackId) },
    )

    override suspend fun searchLyrics(trackId: String, query: String): List<LyricSearchResult> = withNativeOrFallback(
        native = { core ->
            val candidates = json.decodeFromString<List<FfiLyricCandidateDto>>(core.searchLyricsJson(trackId, query))
            candidates.map { c ->
                LyricSearchResult(
                    id = c.id,
                    title = c.title,
                    artist = c.artist,
                    source = c.source.ifBlank { c.provider },
                    rawLrc = c.preview.orEmpty(),
                )
            }
        },
        fallbackCall = { fallback.searchLyrics(trackId, query) },
    )

    override suspend fun saveLyrics(
        trackId: String,
        rawLrc: String,
        offsetSec: Double,
    ): LyricDocument = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<LyricDocument>(core.saveLyricsJson(trackId, rawLrc, offsetSec))
        },
        fallbackCall = { fallback.saveLyrics(trackId, rawLrc, offsetSec) },
    )

    override suspend fun createQrLogin(): QrLoginState = withNativeOrFallback(
        native = { core ->
            val created = json.decodeFromString<QrLoginState>(core.createQrLoginJson())
            if (created.qrKey.isNotBlank() && created.qrUrl.isNotBlank()) {
                qrUrlByKey[created.qrKey] = created.qrUrl
            }
            created
        },
        fallbackCall = {
            fallback.createQrLogin().also { created ->
                if (created.qrKey.isNotBlank() && created.qrUrl.isNotBlank()) {
                    qrUrlByKey[created.qrKey] = created.qrUrl
                }
            }
        },
    )

    override suspend fun pollQrLogin(qrKey: String): QrLoginState = withNativeOrFallback(
        native = { core ->
            val dto = json.decodeFromString<FfiQrPollDto>(core.pollQrLoginJson(qrKey))
            if (dto.status == QrLoginStatus.CONFIRMED) {
                dto.sessdata?.takeIf { it.isNotBlank() }?.let {
                    credentialStore.save(CredentialStore.KEY_SESSDATA, it)
                }
                dto.biliJct?.takeIf { it.isNotBlank() }?.let {
                    credentialStore.save(CredentialStore.KEY_BILI_JCT, it)
                }
                dto.dedeUserId?.takeIf { it.isNotBlank() }?.let {
                    credentialStore.save(CredentialStore.KEY_DEDE_USER_ID, it)
                }
            }
            val effectiveKey = dto.qrKey.ifBlank { qrKey }
            val preservedUrl = dto.qrUrl.ifBlank { qrUrlByKey[effectiveKey].orEmpty() }
            if (dto.status == QrLoginStatus.CONFIRMED || dto.status == QrLoginStatus.EXPIRED) {
                qrUrlByKey.remove(effectiveKey)
            }
            QrLoginState(
                status = dto.status,
                qrKey = effectiveKey,
                qrUrl = preservedUrl,
                message = dto.message,
                user = dto.user,
            )
        },
        fallbackCall = {
            val polled = fallback.pollQrLogin(qrKey)
            polled.copy(
                qrKey = polled.qrKey.ifBlank { qrKey },
                qrUrl = polled.qrUrl.ifBlank { qrUrlByKey[qrKey].orEmpty() },
            )
        },
    )

    override suspend fun loginWithCookie(
        sessdata: String,
        biliJct: String,
        dedeUserId: String,
    ): SettingsViewData {
        credentialStore.save(CredentialStore.KEY_SESSDATA, sessdata.trim())
        if (biliJct.isNotBlank()) {
            credentialStore.save(CredentialStore.KEY_BILI_JCT, biliJct.trim())
        }
        if (dedeUserId.isNotBlank()) {
            credentialStore.save(CredentialStore.KEY_DEDE_USER_ID, dedeUserId.trim())
        }
        val combined = buildString {
            append("SESSDATA=").append(sessdata.trim())
            if (biliJct.isNotBlank()) append("; bili_jct=").append(biliJct.trim())
            if (dedeUserId.isNotBlank()) append("; DedeUserID=").append(dedeUserId.trim())
        }
        return withNativeOrFallback(
            native = { core ->
                val resultJson = runCatching {
                    core.loginWithCookieJson(combined, true)
                }.getOrElse {
                    // If offline or unreachable during cookie entry, keep encrypted cookie locally.
                    core.loginWithCookieJson(combined, false)
                }
                json.decodeFromString<SettingsViewData>(resultJson)
            },
            fallbackCall = { fallback.loginWithCookie(sessdata, biliJct, dedeUserId) },
        )
    }

    override suspend fun logout(): SettingsViewData {
        // Immediately purge in-memory stream Cookie headers & Keystore credentials (ADR-003).
        StreamHeaderRegistry.clear()
        credentialStore.clearAll()
        return withNativeOrFallback(
            native = { core -> json.decodeFromString<SettingsViewData>(core.logoutJson()) },
            fallbackCall = { fallback.logout() },
        )
    }

    override suspend fun getDiscoverFeed(category: String): List<DiscoverItem> = withNativeOrFallback(
        native = { core ->
            val items = json.decodeFromString<List<FfiBiliVideoDto>>(core.getDiscoverFeedJson(category, 1L))
            items.map { it.toDiscoverItem() }
        },
        fallbackCall = { fallback.getDiscoverFeed(category) },
    )

    override suspend fun searchBilibili(keyword: String): List<DiscoverItem> = withNativeOrFallback(
        native = { core ->
            val items = json.decodeFromString<List<FfiBiliVideoDto>>(core.searchBilibiliJson(keyword, 1L))
            items.map { it.toDiscoverItem() }
        },
        fallbackCall = { fallback.searchBilibili(keyword) },
    )

    override suspend fun getFavoriteFolders(): List<FavFolderItem> = withNativeOrFallback(
        native = { core ->
            val folders = json.decodeFromString<List<FfiFavFolderDto>>(core.getFavoriteFoldersJson())
            folders.map { f ->
                FavFolderItem(id = f.id, mediaId = f.id, title = f.title, mediaCount = f.count.toInt())
            }
        },
        fallbackCall = { fallback.getFavoriteFolders() },
    )

    override suspend fun getFavoriteItems(folderId: Long): List<DiscoverItem> = withNativeOrFallback(
        native = { core ->
            val items = json.decodeFromString<List<FfiBiliVideoDto>>(core.getFavoriteItemsJson(folderId, 1L))
            items.map { it.toDiscoverItem() }
        },
        fallbackCall = { fallback.getFavoriteItems(folderId) },
    )

    override suspend fun exportSanitizedLibraryJson(): String = withNativeOrFallback(
        native = { core -> core.exportSanitizedLibraryJson() },
        fallbackCall = { fallback.exportSanitizedLibraryJson() },
    )

    override suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot = withNativeOrFallback(
        native = { core ->
            val dto = json.decodeFromString<FfiLibrarySnapshotDto>(core.importSanitizedLibraryJson(rawJson))
            LibrarySnapshot(
                tracks = dto.tracks,
                playlists = dto.playlists,
                settings = dto.settings,
                cacheStats = dto.cacheStats,
            )
        },
        fallbackCall = { fallback.importSanitizedLibraryJson(rawJson) },
    )

    private suspend inline fun <T> withNativeOrFallback(
        crossinline native: (BiliWaveFfiCore) -> T,
        crossinline fallbackCall: suspend () -> T,
    ): T {
        val core = nativeCore ?: return fallbackCall()
        return withContext(Dispatchers.IO) { native(core) }
    }

    @Serializable
    private data class FfiLibrarySnapshotDto(
        val tracks: List<TrackItem> = emptyList(),
        val playlists: List<PlaylistItem> = emptyList(),
        val settings: SettingsViewData = SettingsViewData(),
        val cacheStats: CacheStatsData = CacheStatsData(),
    )

    @Serializable
    private data class FfiBiliVideoDto(
        val bvid: String = "",
        val cid: Long = 0L,
        val title: String = "",
        val artist: String = "",
        val cover: String = "",
        val duration: Long = 0L,
        val views: Long? = null,
        val isPriority: Boolean? = null,
        val sourceUrl: String = "",
    ) {
        fun toDiscoverItem(): DiscoverItem = DiscoverItem(
            bvid = bvid,
            cid = cid,
            title = title,
            artist = artist,
            cover = cover,
            duration = duration,
            playCount = views ?: 0L,
            tag = if (isPriority == true) "优先 UP" else "",
            sourceUrl = sourceUrl,
        )
    }

    @Serializable
    private data class FfiFavFolderDto(
        val id: Long = 0L,
        val title: String = "",
        val count: Long = 0L,
    )

    @Serializable
    private data class FfiLyricCandidateDto(
        val id: String = "",
        val provider: String = "",
        val title: String = "",
        val artist: String = "",
        val source: String = "",
        val preview: String? = null,
    )

    @Serializable
    private data class FfiQrPollDto(
        val status: QrLoginStatus = QrLoginStatus.PENDING,
        val qrKey: String = "",
        val qrUrl: String = "",
        val message: String = "",
        val user: BiliUserInfo? = null,
        val sessdata: String? = null,
        @SerialName("biliJct")
        val biliJct: String? = null,
        val dedeUserId: String? = null,
    )

    companion object {
        private const val TAG = "BiliWaveFFI"

        /**
         * Probes whether `libbiliwave_ffi.so` is loadable on the current platform.
         */
        fun isNativeAvailable(): Boolean = runCatching {
            System.loadLibrary("biliwave_ffi")
            true
        }.getOrDefault(false)
    }
}

/**
 * Factory creating the active [BiliWaveCoreGateway] wired to app data/cache directories.
 */
object BiliWaveCoreFactory {
    fun create(context: Context, credentialStore: CredentialStore): BiliWaveCoreGateway {
        val appContext = context.applicationContext
        val localFallback = LocalDemoCoreGateway(credentialStore = credentialStore)
        val gateway = UniffiCoreGateway(
            credentialStore = credentialStore,
            fallback = localFallback,
        )
        gateway.initPaths(
            dataDir = appContext.filesDir.absolutePath,
            cacheDir = appContext.cacheDir.absolutePath,
        )
        return gateway
    }
}
