package com.biliwave.android.core

import android.content.Context
import android.util.Log
import com.biliwave.android.playback.StreamHeaderRegistry
import com.biliwave.android.playback.StreamResolutionRegistry
import com.biliwave.android.security.CredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import uniffi.biliwave_ffi.BiliWaveFfiCore
import uniffi.biliwave_ffi.FfiException
import java.io.IOException

/**
 * Clean user-facing exception unwrapped from UniFFI [FfiException.Core],
 * stripping the generated `"detail="` prefix so UI error messages remain clean.
 */
class BiliWaveCoreException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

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
        if (nativeCore != null) return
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
            val updatedJson = core.patchTrackJson(trackId, buildPatchTrackPayloadJson(patch))
            json.decodeFromString<TrackItem>(updatedJson)
        },
        fallbackCall = { fallback.patchTrack(trackId, patch) },
    )

    override suspend fun deleteTrack(trackId: String) = withNativeOrFallback(
        native = { core ->
            core.deleteTrack(trackId)
            StreamResolutionRegistry.invalidate(trackId)
            Unit
        },
        fallbackCall = {
            StreamResolutionRegistry.invalidate(trackId)
            fallback.deleteTrack(trackId)
        },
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
        defaultPlayMode: String?,
        updateDefaultPlayMode: Boolean,
    ): PlaylistItem = withNativeOrFallback(
        native = { core ->
            val payloadJson = buildUpdatePlaylistPayloadJson(
                trackIds = trackIds,
                defaultPlayMode = defaultPlayMode,
                updateDefaultPlayMode = updateDefaultPlayMode,
            )
            val updatedJson = core.updatePlaylistJson(playlistId, name, payloadJson)
            json.decodeFromString<PlaylistItem>(updatedJson)
        },
        fallbackCall = {
            fallback.updatePlaylist(
                playlistId = playlistId,
                name = name,
                trackIds = trackIds,
                defaultPlayMode = defaultPlayMode,
                updateDefaultPlayMode = updateDefaultPlayMode,
            )
        },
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

    override suspend fun resolveAudioStream(
        trackId: String,
        forceRefresh: Boolean,
    ): ResolvedStream = withNativeOrFallback(
        native = { core ->
            val raw = core.resolveAudioStreamFreshJson(trackId, forceRefresh)
            json.decodeFromString<ResolvedStream>(raw)
        },
        fallbackCall = { fallback.resolveAudioStream(trackId, forceRefresh) },
    )

    override suspend fun resolvePreviewAudioStream(
        bvid: String,
        cid: Long,
        forceRefresh: Boolean,
    ): ResolvedStream = withNativeOrFallback(
        native = { core ->
            val raw = core.resolvePreviewAudioStreamJson(bvid, cid, forceRefresh)
            json.decodeFromString<ResolvedStream>(raw)
        },
        fallbackCall = { fallback.resolvePreviewAudioStream(bvid, cid, forceRefresh) },
    )

    override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument = withNativeOrFallback(
        native = { core -> json.decodeFromString<LyricDocument>(core.getLyricsJson(trackId, refresh)) },
        fallbackCall = { fallback.getLyrics(trackId, refresh) },
    )

    override suspend fun getPreviewLyrics(
        bvid: String,
        cid: Long,
        title: String,
        artist: String,
    ): LyricDocument = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<LyricDocument>(
                core.getPreviewLyricsJson(bvid, cid, title, artist),
            )
        },
        fallbackCall = { fallback.getPreviewLyrics(bvid, cid, title, artist) },
    )

    override suspend fun searchLyrics(trackId: String, query: String): List<LyricSearchResult> = withNativeOrFallback(
        native = { core ->
            val candidates = json.decodeFromString<List<FfiLyricCandidateDto>>(core.searchLyricsJson(trackId, query))
            candidates.map { c ->
                val convertedLines = c.lines.map { line ->
                    LyricLineItem(
                        timeSec = line.time,
                        text = line.text,
                        trans = line.trans,
                    )
                }
                LyricSearchResult(
                    id = c.id,
                    title = c.title,
                    artist = c.artist,
                    source = c.source.ifBlank { c.provider },
                    rawLrc = c.preview.orEmpty(),
                    preview = c.preview.orEmpty(),
                    lineCount = if (c.lineCount > 0) c.lineCount else convertedLines.size,
                    hasTrans = c.hasTrans || convertedLines.any { it.trans.isNotBlank() },
                    lines = convertedLines,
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

    override suspend fun deleteLyrics(trackId: String) = withNativeOrFallback(
        native = { core -> core.deleteLyrics(trackId) },
        fallbackCall = { fallback.deleteLyrics(trackId) },
    )

    override suspend fun splitChapters(trackId: String): ChapterSplitOutcome = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<ChapterSplitOutcome>(core.splitChaptersJson(trackId))
        },
        fallbackCall = { fallback.splitChapters(trackId) },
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
                StreamHeaderRegistry.clear()
                StreamResolutionRegistry.clear()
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
        val cleanSess = sessdata.trim()
        val cleanJct = biliJct.trim()
        val cleanUid = dedeUserId.trim()
        if (cleanSess.isEmpty()) {
            throw BiliWaveCoreException("SESSDATA 不能为空")
        }
        val combined = buildString {
            append("SESSDATA=").append(cleanSess)
            if (cleanJct.isNotBlank()) append("; bili_jct=").append(cleanJct)
            if (cleanUid.isNotBlank()) append("; DedeUserID=").append(cleanUid)
        }
        return withNativeOrFallback(
            native = { core ->
                val resultJson = try {
                    core.loginWithCookieJson(combined, true)
                } catch (err: FfiException.Core) {
                    // Reject invalid / expired cookies (-101 / 未登录 / 无效) instead of silently saving.
                    if (isAuthRejectionMessage(err.detail)) {
                        throw BiliWaveCoreException(err.detail, err)
                    }
                    // Allow offline local save only when the network itself is unreachable.
                    if (isNetworkUnreachableMessage(err.detail)) {
                        core.loginWithCookieJson(combined, false)
                    } else {
                        throw BiliWaveCoreException(err.detail, err)
                    }
                }
                val settings = json.decodeFromString<SettingsViewData>(resultJson)
                // Persist into Keystore on IO thread ONLY after validation succeeds.
                credentialStore.save(CredentialStore.KEY_SESSDATA, cleanSess)
                if (cleanJct.isNotBlank()) {
                    credentialStore.save(CredentialStore.KEY_BILI_JCT, cleanJct)
                }
                val effectiveUid = settings.dedeUserId.ifBlank { cleanUid }
                if (effectiveUid.isNotBlank()) {
                    credentialStore.save(CredentialStore.KEY_DEDE_USER_ID, effectiveUid)
                }
                StreamHeaderRegistry.clear()
                StreamResolutionRegistry.clear()
                settings
            },
            fallbackCall = {
                withContext(Dispatchers.IO) {
                    fallback.loginWithCookie(cleanSess, cleanJct, cleanUid)
                }
            },
        )
    }

    override suspend fun logout(): SettingsViewData {
        return withNativeOrFallback(
            native = { core ->
                StreamHeaderRegistry.clear()
                StreamResolutionRegistry.clear()
                credentialStore.clearAll()
                json.decodeFromString<SettingsViewData>(core.logoutJson())
            },
            fallbackCall = {
                withContext(Dispatchers.IO) {
                    StreamHeaderRegistry.clear()
                    StreamResolutionRegistry.clear()
                    credentialStore.clearAll()
                    fallback.logout()
                }
            },
        )
    }

    override suspend fun getDiscoverFeed(
        category: String,
        page: Int,
        upMid: String,
        order: String,
    ): List<DiscoverItem> = withNativeOrFallback(
        native = { core ->
            val items = json.decodeFromString<List<FfiBiliVideoDto>>(
                core.getDiscoverFeedV2Json(
                    category,
                    page.coerceAtLeast(1).toLong(),
                    upMid,
                    order,
                ),
            )
            items.map { it.toDiscoverItem() }
        },
        fallbackCall = { fallback.getDiscoverFeed(category, page, upMid, order) },
    )

    override suspend fun searchBilibili(
        keyword: String,
        page: Int,
        order: String,
    ): List<DiscoverItem> = withNativeOrFallback(
        native = { core ->
            val items = json.decodeFromString<List<FfiBiliVideoDto>>(
                core.searchBilibiliV2Json(
                    keyword,
                    page.coerceAtLeast(1).toLong(),
                    order,
                ),
            )
            items.map { it.toDiscoverItem() }
        },
        fallbackCall = { fallback.searchBilibili(keyword, page, order) },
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

    override suspend fun getFavoriteItems(folderId: Long, page: Int): List<DiscoverItem> = withNativeOrFallback(
        native = { core ->
            val items = json.decodeFromString<List<FfiBiliVideoDto>>(
                core.getFavoriteItemsJson(folderId, page.coerceAtLeast(1).toLong()),
            )
            items.map { it.toDiscoverItem() }
        },
        fallbackCall = { fallback.getFavoriteItems(folderId, page) },
    )

    override suspend fun addPriorityUp(input: String): PriorityUpMutationResult = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<PriorityUpMutationResult>(core.addPriorityUpJson(input))
        },
        fallbackCall = { fallback.addPriorityUp(input) },
    )

    override suspend fun deletePriorityUp(mid: Long): List<PriorityUpItem> = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<PriorityUpListPayload>(core.deletePriorityUpJson(mid)).priorityUps
        },
        fallbackCall = { fallback.deletePriorityUp(mid) },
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

    override suspend fun checkUpdate(
        currentVersion: String,
        target: String,
    ): UpdateCheckInfo = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<UpdateCheckInfo>(core.checkUpdateJson(currentVersion, target))
        },
        fallbackCall = { fallback.checkUpdate(currentVersion, target) },
    )

    private suspend inline fun <T> withNativeOrFallback(
        crossinline native: (BiliWaveFfiCore) -> T,
        crossinline fallbackCall: suspend () -> T,
    ): T {
        val core = nativeCore ?: return runUnwrappedSuspend { fallbackCall() }
        return withContext(Dispatchers.IO) {
            runUnwrapped { native(core) }
        }
    }

    internal inline fun <T> runUnwrapped(block: () -> T): T =
        try {
            block()
        } catch (e: FfiException.Core) {
            throw BiliWaveCoreException(e.detail, e)
        }

    internal suspend inline fun <T> runUnwrappedSuspend(crossinline block: suspend () -> T): T =
        try {
            block()
        } catch (e: FfiException.Core) {
            throw BiliWaveCoreException(e.detail, e)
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
            tag = if (isPriority == true) "精选 UP" else "",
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
    private data class FfiLyricLineDto(
        val time: Double = 0.0,
        val text: String = "",
        val trans: String = "",
    )

    @Serializable
    private data class FfiLyricCandidateDto(
        val id: String = "",
        val provider: String = "",
        val title: String = "",
        val artist: String = "",
        val source: String = "",
        val lineCount: Int = 0,
        val hasTrans: Boolean = false,
        val lines: List<FfiLyricLineDto> = emptyList(),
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

        internal fun isAuthRejectionMessage(detail: String): Boolean {
            val lower = detail.lowercase()
            return lower.contains("-101") ||
                lower.contains("未登录") ||
                lower.contains("无效") ||
                lower.contains("失效") ||
                lower.contains("过期") ||
                lower.contains("unauthorized") ||
                lower.contains("cookie")
        }

        internal fun isNetworkUnreachableMessage(detail: String): Boolean {
            val lower = detail.lowercase()
            return lower.contains("dns") ||
                lower.contains("connect") ||
                lower.contains("timeout") ||
                lower.contains("timed out") ||
                lower.contains("network") ||
                lower.contains("连接失败") ||
                lower.contains("超时")
        }

        /**
         * Probes whether `libbiliwave_ffi.so` is loadable on the current platform.
         */
        fun isNativeAvailable(): Boolean = runCatching {
            System.loadLibrary("biliwave_ffi")
            true
        }.getOrDefault(false)

        internal fun buildPatchTrackPayloadJson(patch: TrackPatch): String {
            val patchObj = buildJsonObject {
                patch.title?.let { put("title", it) }
                patch.artist?.let { put("artist", it) }
                patch.album?.let { put("album", it) }
                patch.favorite?.let { put("favorite", it) }
                patch.trimStart?.let { put("trimStart", it) }
                patch.trimEnd?.let { put("trimEnd", it) }
                patch.lyricOffset?.let { put("lyricOffset", it) }
                if (patch.incrementPlayCount) put("incrementPlayCount", true)
            }
            return Json.encodeToString(JsonObject.serializer(), patchObj)
        }

        /**
         * Builds the `track_ids_json` argument for Rust FFI `update_playlist_json(playlist_id, name, track_ids_json)`.
         *
         * - When `defaultPlayMode` is NOT being updated, keeps the legacy JSON array format (`["tr_1", ...]`) or `null`.
         * - When `defaultPlayMode` IS being updated (set or explicitly cleared to follow global), emits the FFI patch
         *   object `{ "trackIds"?: [...], "defaultPlayMode": "shuffle" | null }`.
         */
        internal fun buildUpdatePlaylistPayloadJson(
            trackIds: List<String>?,
            defaultPlayMode: String?,
            updateDefaultPlayMode: Boolean,
        ): String? {
            val shouldUpdateMode = updateDefaultPlayMode || defaultPlayMode != null
            if (!shouldUpdateMode) {
                return trackIds?.let { Json.encodeToString(it) }
            }
            val normalizedMode = PlayMode.normalizePlaylistDefaultWire(defaultPlayMode)
            val patchObj = buildJsonObject {
                trackIds?.let { ids ->
                    putJsonArray("trackIds") {
                        ids.forEach { add(JsonPrimitive(it)) }
                    }
                }
                if (normalizedMode == null) {
                    put("defaultPlayMode", JsonNull)
                } else {
                    put("defaultPlayMode", normalizedMode)
                }
            }
            return Json.encodeToString(JsonObject.serializer(), patchObj)
        }

        /**
         * Serializes a multi-source [LyricSearchResult] into the JSON payload accepted by
         * `BiliWaveFfiCore::save_lyrics_json` so bilingual `lines` + `trans` are preserved losslessly.
         */
        fun buildCandidateSavePayload(candidate: LyricSearchResult): String {
            if (candidate.lines.isEmpty()) {
                return candidate.rawLrc
            }
            val payload = CandidateSavePayload(
                lines = candidate.lines.map {
                    CandidateSaveLine(time = it.timeSec, text = it.text, trans = it.trans)
                },
                source = candidate.source.ifBlank { "手动选择歌词" },
                custom = false,
            )
            return Json.encodeToString(payload)
        }

        @Serializable
        private data class CandidateSaveLine(
            val time: Double,
            val text: String,
            val trans: String = "",
        )

        @Serializable
        private data class CandidateSavePayload(
            val lines: List<CandidateSaveLine>,
            val source: String,
            val custom: Boolean = false,
        )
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
