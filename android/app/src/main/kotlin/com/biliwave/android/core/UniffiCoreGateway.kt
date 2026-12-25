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
import uniffi.biliwave_ffi.BiliWaveFfiCoreInterface
import uniffi.biliwave_ffi.FfiException

/**
 * Structured error category mapped 1:1 from UniFFI's 10-variant [FfiException] (`BW-017`).
 */
enum class CoreErrorKind {
    INVALID_ARGUMENT,
    NOT_FOUND,
    UNAUTHORIZED,
    RATE_LIMITED,
    NETWORK,
    UPSTREAM,
    IO,
    PARSE,
    CORRUPT_LIBRARY,
    CORE,
}

/**
 * Clean user-facing exception unwrapped from all 10 structured UniFFI [FfiException] variants
 * (`BW-017`), stripping the generated `"detail="` prefix so UI error messages remain clean.
 */
class BiliWaveCoreException(
    message: String,
    cause: Throwable? = null,
    val kind: CoreErrorKind = CoreErrorKind.CORE,
) : RuntimeException(message, cause)

/**
 * Production [BiliWaveCoreGateway] backed by the real Rust shared core
 * (`crates/biliwave-core` via `crates/biliwave-ffi` UniFFI).
 *
 * Falls back to [LocalDemoCoreGateway] only when running outside Android (e.g., pure JVM tests
 * without Android native `.so` binaries loaded).
 */
class UniffiCoreGateway internal constructor(
    private val credentialStore: CredentialStore,
    private val fallback: BiliWaveCoreGateway,
    private val allowFallbackOnNativeFailure: Boolean,
    private val nativeCoreFactory: (dataDir: String, cacheDir: String) -> BiliWaveFfiCoreInterface,
) : BiliWaveCoreGateway {

    constructor(
        credentialStore: CredentialStore,
        fallback: BiliWaveCoreGateway,
    ) : this(
        credentialStore = credentialStore,
        fallback = fallback,
        allowFallbackOnNativeFailure = !isAndroidRuntime(),
        nativeCoreFactory = { dataDir, cacheDir -> BiliWaveFfiCore(dataDir, cacheDir) },
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    @Volatile
    private var nativeCore: BiliWaveFfiCoreInterface? = null

    @Volatile
    private var nativeBanner: String? = null

    private val qrUrlByKey = java.util.concurrent.ConcurrentHashMap<String, String>()

    override val backendName: String
        get() = nativeBanner ?: "${fallback.backendName} (JVM Fallback)"

    fun isUsingNativeCore(): Boolean = nativeCore != null

    override fun initPaths(dataDir: String, cacheDir: String) {
        if (nativeCore != null) return

        // Step 1 (`LD-07`): Construct native Rust core independently of Keystore reads.
        // A Keystore failure must NEVER tear down the native core or silently downgrade to demo mode.
        val (core, banner) = try {
            val created = nativeCoreFactory(dataDir, cacheDir)
            val versionBanner = created.coreVersion()
            created to versionBanner
        } catch (err: Throwable) {
            if (allowFallbackOnNativeFailure) {
                runCatching {
                    Log.w(TAG, "Native biliwave_ffi unavailable on JVM, using fallback: ${err.message}")
                }
                fallback.initPaths(dataDir, cacheDir)
                return
            }
            runCatching {
                Log.e(TAG, "Failed to initialize native biliwave_ffi core: ${err.message}", err)
            }
            val detail = (err as? FfiException)?.let(::extractFfiDetail)
                ?: err.message?.removePrefix("detail=")
                ?: "原生音频引擎加载失败"
            val kind = (err as? FfiException)?.let(::classifyFfiErrorKind) ?: CoreErrorKind.CORE
            throw BiliWaveCoreException("核心引擎初始化失败：$detail", err, kind)
        }

        nativeCore = core
        nativeBanner = banner
        runCatching { Log.i(TAG, "Loaded real Rust UniFFI core: $banner") }

        // Step 2 (`LD-07`): Best-effort credential restoration; failures keep native core active unauthenticated.
        runCatching {
            val sessdata = credentialStore.load(CredentialStore.KEY_SESSDATA).orEmpty().trim()
            val biliJct = credentialStore.load(CredentialStore.KEY_BILI_JCT).orEmpty().trim()
            val dedeUserId = credentialStore.load(CredentialStore.KEY_DEDE_USER_ID).orEmpty().trim()
            if (sessdata.isNotBlank() || biliJct.isNotBlank() || dedeUserId.isNotBlank()) {
                core.setCredentials(sessdata, biliJct, dedeUserId)
            }
        }.onFailure { err ->
            runCatching {
                Log.w(TAG, "Credential restore skipped after Keystore error: ${err.message}")
            }
        }
    }

    override suspend fun loadLibrary(): LibrarySnapshot = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<FfiLibrarySnapshotDto>(core.loadLibraryJson()).toSnapshot()
        },
        fallbackCall = { fallback.loadLibrary() },
    )

    override suspend fun acknowledgeCorruptReset(): LibrarySnapshot = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<FfiLibrarySnapshotDto>(core.acknowledgeCorruptResetJson()).toSnapshot()
        },
        fallbackCall = { fallback.acknowledgeCorruptReset() },
    )

    override suspend fun resolveBilibiliUrl(input: String): List<ResolvedBiliCandidate> = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<List<ResolvedBiliCandidate>>(core.resolveBilibiliUrlJson(input))
        },
        fallbackCall = { fallback.resolveBilibiliUrl(input) },
    )

    /**
     * Full 4-stage resolution (collection link / multi-line batch / single video with `ugc_season`)
     * backed by `resolve_bilibili_input_v2_json`; decodes the complete `ResolveResult` + `requestedPage`.
     */
    override suspend fun resolveBilibiliInputV2(input: String): ResolveInputOutcome = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<ResolveInputOutcome>(core.resolveBilibiliInputV2Json(input))
        },
        fallbackCall = { fallback.resolveBilibiliInputV2(input) },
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

    override suspend fun importTracksV2(
        items: List<TrackImportInput>,
        playlistId: String?,
        newPlaylistName: String?,
    ): TrackImportOutcome = withNativeOrFallback(
        native = { core ->
            val raw = json.encodeToString(items)
            val resultJson = core.importTracksV2Json(raw, playlistId, newPlaylistName)
            json.decodeFromString<TrackImportOutcome>(resultJson)
        },
        fallbackCall = { fallback.importTracksV2(items, playlistId, newPlaylistName) },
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

    override suspend fun cleanTrackNamesByIds(trackIds: List<String>): CleanTrackNamesOutcome = withNativeOrFallback(
        native = { core ->
            val raw = core.cleanTrackNamesByIdsJson(json.encodeToString(trackIds))
            json.decodeFromString<CleanTrackNamesOutcome>(raw)
        },
        fallbackCall = { fallback.cleanTrackNamesByIds(trackIds) },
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
                val normSess = dto.sessdata.orEmpty().trim()
                val normJct = dto.biliJct.orEmpty().trim()
                val normUid = dto.dedeUserId.orEmpty().trim()
                    .ifBlank { dto.user?.mid?.takeIf { it > 0L }?.toString().orEmpty() }
                // Atomic credential replacement (`LD-06(b)`): delete absent bili_jct/DedeUserID on account switch.
                credentialStore.replaceBilibiliCredentials(
                    sessdata = normSess,
                    biliJct = normJct,
                    dedeUserId = normUid,
                )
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
        val parsed = parseCookieLoginInput(
            sessdataInput = sessdata,
            biliJctInput = biliJct,
            dedeUserIdInput = dedeUserId,
        )
        return withNativeOrFallback(
            native = { core ->
                val resultJson = try {
                    core.loginWithCookieJson(parsed.rawCookieHeader, true)
                } catch (err: FfiException) {
                    // BW-017: Typed exception routing eliminates string-matching misclassifications
                    // (e.g. InvalidArgument("参数无效：...") is never treated as Unauthorized, and
                    // RateLimited / Unauthorized / CorruptLibrary never fall back to offline save).
                    if (isAuthRejection(err)) {
                        throw err.toCoreException()
                    }
                    if (isNetworkUnreachable(err)) {
                        core.loginWithCookieJson(parsed.rawCookieHeader, false)
                    } else {
                        throw err.toCoreException()
                    }
                }
                val settings = json.decodeFromString<SettingsViewData>(resultJson)
                val normalized = json.decodeFromString<FfiNormalizedCookieDto>(resultJson)
                // Persist ONLY normalized credentials returned by Rust (`LD-02`) and delete absent keys (`LD-06(b)`).
                val finalSess = normalized.sessdata?.trim().orEmpty().ifBlank { parsed.sessdata }
                val finalJct = normalized.biliJct?.trim().orEmpty()
                val finalUid = normalized.dedeUserId?.trim().orEmpty()
                    .ifBlank { settings.dedeUserId.trim() }
                    .ifBlank { settings.user?.mid?.takeIf { it > 0L }?.toString().orEmpty() }
                credentialStore.replaceBilibiliCredentials(
                    sessdata = finalSess,
                    biliJct = finalJct,
                    dedeUserId = finalUid,
                )
                StreamHeaderRegistry.clear()
                StreamResolutionRegistry.clear()
                settings
            },
            fallbackCall = {
                withContext(Dispatchers.IO) {
                    fallback.loginWithCookie(parsed.sessdata, parsed.biliJct, parsed.dedeUserId)
                }
            },
        )
    }

    override suspend fun refreshAuthStatus(refresh: Boolean): AuthStatusData = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<AuthStatusData>(core.refreshAuthStatusJson(refresh))
        },
        fallbackCall = { fallback.refreshAuthStatus(refresh) },
    )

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

    override suspend fun getFavoriteItemsV2(folderId: Long, page: Int): FavItemsPage = withNativeOrFallback(
        native = { core ->
            val dto = json.decodeFromString<FfiFavItemsPageDto>(
                core.getFavoriteItemsV2Json(folderId.toString(), page.coerceAtLeast(1).toUInt()),
            )
            FavItemsPage(
                items = dto.items.map { it.toDiscoverItem() },
                hasMore = dto.hasMore,
            )
        },
        fallbackCall = { fallback.getFavoriteItemsV2(folderId, page) },
    )

    /**
     * Created favorite folders plus (optionally) subscribed seasons / collected folders via
     * `get_favorite_folders_v2_json` (`{"folders": [...], "collectedFolders": [...]}`).
     */
    override suspend fun getFavoriteFoldersV2(includeCollected: Boolean): FavFoldersBundle = withNativeOrFallback(
        native = { core ->
            val dto = json.decodeFromString<FfiFavFoldersBundleDto>(
                core.getFavoriteFoldersV2Json(includeCollected),
            )
            FavFoldersBundle(
                folders = dto.folders.map { it.toFavFolderItem() },
                collectedFolders = dto.collectedFolders.map { it.toFavFolderItem() },
            )
        },
        fallbackCall = { fallback.getFavoriteFoldersV2(includeCollected) },
    )

    /**
     * Single page or full (`fetchAll`) item list of a created folder, collected folder, or subscribed season
     * via `get_collection_items_v2_json` (`{"items": [...], "hasMore": bool}`).
     */
    override suspend fun getCollectionItemsV2(
        mediaId: Long,
        kind: FavFolderKind,
        upperMid: Long?,
        page: Int,
        fetchAll: Boolean,
    ): FavItemsPage = withNativeOrFallback(
        native = { core ->
            val dto = json.decodeFromString<FfiFavItemsPageDto>(
                core.getCollectionItemsV2Json(
                    mediaId.toString(),
                    kind.wireValue,
                    upperMid?.takeIf { it > 0L },
                    page.coerceAtLeast(1).toUInt(),
                    fetchAll,
                ),
            )
            FavItemsPage(
                items = dto.items.map { it.toDiscoverItem() },
                hasMore = if (fetchAll) false else dto.hasMore,
                truncated = dto.truncated,
            )
        },
        fallbackCall = { fallback.getCollectionItemsV2(mediaId, kind, upperMid, page, fetchAll) },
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

    override suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot =
        importSanitizedLibraryJson(rawJson, LibraryImportMode.REPLACE)

    override suspend fun importSanitizedLibraryJson(
        rawJson: String,
        mode: LibraryImportMode,
    ): LibrarySnapshot = withNativeOrFallback(
        native = { core ->
            json.decodeFromString<FfiLibrarySnapshotDto>(
                core.importSanitizedLibraryV2Json(rawJson, mode.wireValue),
            ).toSnapshot()
        },
        fallbackCall = { fallback.importSanitizedLibraryJson(rawJson, mode) },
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
        crossinline native: (BiliWaveFfiCoreInterface) -> T,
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
        } catch (e: FfiException) {
            throw e.toCoreException()
        }

    internal suspend inline fun <T> runUnwrappedSuspend(crossinline block: suspend () -> T): T =
        try {
            block()
        } catch (e: FfiException) {
            throw e.toCoreException()
        }

    @Serializable
    private data class FfiLibrarySnapshotDto(
        val tracks: List<TrackItem> = emptyList(),
        val playlists: List<PlaylistItem> = emptyList(),
        val settings: SettingsViewData = SettingsViewData(),
        val cacheStats: CacheStatsData = CacheStatsData(),
        val degradedFromCorrupt: Boolean = false,
        val corruptBackupPath: String? = null,
        val report: SanitizedImportReport? = null,
    ) {
        fun toSnapshot(): LibrarySnapshot = LibrarySnapshot(
            tracks = tracks.withMultiPartTitles(),
            playlists = playlists,
            settings = settings,
            cacheStats = cacheStats,
            degradedFromCorrupt = degradedFromCorrupt,
            corruptBackupPath = corruptBackupPath?.trim()?.takeIf { it.isNotEmpty() },
            importReport = report,
        )
    }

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
        val kind: String? = null,
        val upperName: String? = null,
        val upperMid: Long? = null,
        val cover: String? = null,
        val invalid: Boolean = false,
    ) {
        fun toFavFolderItem(): FavFolderItem = FavFolderItem(
            id = id,
            mediaId = id,
            title = title,
            mediaCount = count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            kind = kind?.trim()?.takeIf { it.isNotEmpty() },
            upperName = upperName?.trim()?.takeIf { it.isNotEmpty() },
            upperMid = upperMid?.takeIf { it > 0L },
            cover = cover?.trim()?.takeIf { it.isNotEmpty() },
            invalid = invalid,
        )
    }

    @Serializable
    private data class FfiFavFoldersBundleDto(
        val folders: List<FfiFavFolderDto> = emptyList(),
        val collectedFolders: List<FfiFavFolderDto> = emptyList(),
    )

    @Serializable
    private data class FfiFavItemsPageDto(
        val items: List<FfiBiliVideoDto> = emptyList(),
        val hasMore: Boolean = false,
        val truncated: Boolean = false,
    )

    @Serializable
    private data class FfiNormalizedCookieDto(
        val sessdata: String? = null,
        @SerialName("biliJct")
        val biliJct: String? = null,
        val dedeUserId: String? = null,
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

        private val COOKIE_HEADER_PREFIX_REGEX = Regex("""^(?i)cookie\s*:\s*""")
        private val KNOWN_COOKIE_PAIR_REGEX = Regex(
            """(?i)(?:^|[;\r\n]\s*)(?:SESSDATA|bili_jct|DedeUserID|DedeUserID__ckMd5|buvid3|buvid4|b_nut|sid|rpdid)\s*=""",
        )
        private val HTTP_RATE_OR_RISK_REGEX = Regex(
            """(?i)\b(?:http\s*(?:412|429|403|401)|status\s*(?:412|429|403|401)|-352|-412|-799)\b""",
        )

        data class ParsedCookieInput(
            val rawCookieHeader: String,
            val sessdata: String,
            val biliJct: String,
            val dedeUserId: String,
        )

        /**
         * Normalizes raw `SESSDATA`, `SESSDATA=...`, or full `Cookie: SESSDATA=...; bili_jct=...; DedeUserID=...`
         * inputs (`LD-02`) without double-prefixing `"SESSDATA="` or leaking raw header syntax into Keystore.
         */
        fun parseCookieLoginInput(
            sessdataInput: String,
            biliJctInput: String = "",
            dedeUserIdInput: String = "",
        ): ParsedCookieInput {
            val cleanedRaw = stripWrappingQuotes(
                COOKIE_HEADER_PREFIX_REGEX.replace(sessdataInput.trim(), "").trim(),
            )
            if (cleanedRaw.isEmpty()) {
                throw BiliWaveCoreException("SESSDATA 不能为空")
            }

            var parsedSess = ""
            var parsedJct = ""
            var parsedUid = ""

            val treatAsCookieHeader = cleanedRaw.contains(';') ||
                cleanedRaw.contains('\n') ||
                KNOWN_COOKIE_PAIR_REGEX.containsMatchIn(cleanedRaw)

            if (treatAsCookieHeader) {
                cleanedRaw.split(';', '\n', '\r').forEach { segment ->
                    val trimmedSeg = segment.trim()
                    if (trimmedSeg.isEmpty()) return@forEach
                    val eqIdx = trimmedSeg.indexOf('=')
                    if (eqIdx <= 0) return@forEach
                    val key = trimmedSeg.substring(0, eqIdx).trim()
                    val value = stripWrappingQuotes(trimmedSeg.substring(eqIdx + 1).trim())
                        .replace("\r", "")
                        .replace("\n", "")
                    if (value.isEmpty()) return@forEach
                    when (key.lowercase()) {
                        "sessdata" -> parsedSess = value
                        "bili_jct" -> parsedJct = value
                        "dedeuserid" -> parsedUid = value
                    }
                }
                if (parsedSess.isEmpty()) {
                    throw BiliWaveCoreException("未识别到有效的 SESSDATA，请检查粘贴内容")
                }
            } else {
                parsedSess = cleanedRaw.replace("\r", "").replace("\n", "").trim()
            }

            val explicitJct = extractNamedOrRawCookieValue(biliJctInput, "bili_jct")
            val explicitUid = extractNamedOrRawCookieValue(dedeUserIdInput, "dedeuserid")

            val finalJct = explicitJct.ifBlank { parsedJct }
            val finalUid = explicitUid.ifBlank { parsedUid }

            val combined = buildString {
                append("SESSDATA=").append(parsedSess)
                if (finalJct.isNotBlank()) append("; bili_jct=").append(finalJct)
                if (finalUid.isNotBlank()) append("; DedeUserID=").append(finalUid)
            }
            return ParsedCookieInput(
                rawCookieHeader = combined,
                sessdata = parsedSess,
                biliJct = finalJct,
                dedeUserId = finalUid,
            )
        }

        private fun stripWrappingQuotes(value: String): String {
            if (value.length >= 2 &&
                ((value.startsWith("\"") && value.endsWith("\"")) ||
                    (value.startsWith("'") && value.endsWith("'")))
            ) {
                return value.substring(1, value.length - 1).trim()
            }
            return value
        }

        private fun extractNamedOrRawCookieValue(raw: String, keyLower: String): String {
            val cleaned = stripWrappingQuotes(
                COOKIE_HEADER_PREFIX_REGEX.replace(raw.trim(), "").trim(),
            ).replace("\r", "").replace("\n", "")
            if (cleaned.isEmpty()) return ""
            val eqIdx = cleaned.indexOf('=')
            if (eqIdx > 0) {
                val maybeKey = cleaned.substring(0, eqIdx).trim().lowercase()
                if (maybeKey == keyLower) {
                    return stripWrappingQuotes(cleaned.substring(eqIdx + 1).substringBefore(';').trim())
                }
            }
            return cleaned.substringBefore(';').trim()
        }

        internal fun isAndroidRuntime(): Boolean {
            val vmName = System.getProperty("java.vm.name").orEmpty()
            val runtimeName = System.getProperty("java.runtime.name").orEmpty()
            val vendor = System.getProperty("java.vendor").orEmpty()
            return vmName.contains("Dalvik", ignoreCase = true) ||
                runtimeName.contains("Android", ignoreCase = true) ||
                vendor.contains("Android", ignoreCase = true)
        }

        /** Extracts the clean detail message from any of the 10 structured [FfiException] variants (`BW-017`). */
        internal fun extractFfiDetail(err: FfiException): String = when (err) {
            is FfiException.InvalidArgument -> err.detail
            is FfiException.NotFound -> err.detail
            is FfiException.Unauthorized -> err.detail
            is FfiException.RateLimited -> err.detail
            is FfiException.Network -> err.detail
            is FfiException.Upstream -> err.detail
            is FfiException.Io -> err.detail
            is FfiException.Parse -> err.detail
            is FfiException.CorruptLibrary -> err.detail
            is FfiException.Core -> err.detail
        }

        /** Maps any of the 10 structured [FfiException] variants to [CoreErrorKind] (`BW-017`). */
        internal fun classifyFfiErrorKind(err: FfiException): CoreErrorKind = when (err) {
            is FfiException.InvalidArgument -> CoreErrorKind.INVALID_ARGUMENT
            is FfiException.NotFound -> CoreErrorKind.NOT_FOUND
            is FfiException.Unauthorized -> CoreErrorKind.UNAUTHORIZED
            is FfiException.RateLimited -> CoreErrorKind.RATE_LIMITED
            is FfiException.Network -> CoreErrorKind.NETWORK
            is FfiException.Upstream -> CoreErrorKind.UPSTREAM
            is FfiException.Io -> CoreErrorKind.IO
            is FfiException.Parse -> CoreErrorKind.PARSE
            is FfiException.CorruptLibrary -> CoreErrorKind.CORRUPT_LIBRARY
            is FfiException.Core -> CoreErrorKind.CORE
        }

        internal fun FfiException.toCoreException(): BiliWaveCoreException =
            BiliWaveCoreException(
                message = extractFfiDetail(this),
                cause = this,
                kind = classifyFfiErrorKind(this),
            )

        /**
         * Typed authentication rejection check (`BW-017`): ONLY [FfiException.Unauthorized] counts as
         * auth rejection so `InvalidArgument("参数无效：...")` is never misclassified.
         */
        internal fun isAuthRejection(err: FfiException): Boolean = err is FfiException.Unauthorized

        /**
         * Typed network reachability check (`BW-017` / `LD-05`): treats [FfiException.Network] as
         * unreachable and keeps message-marker fallback only for generic `Upstream`/`Core` errors
         * (never for `Unauthorized`, `RateLimited`, `InvalidArgument`, or `CorruptLibrary`).
         */
        internal fun isNetworkUnreachable(err: FfiException): Boolean = when (err) {
            is FfiException.Network -> true
            is FfiException.Upstream,
            is FfiException.Core,
            -> isNetworkUnreachableMessage(extractFfiDetail(err))
            else -> false
        }

        internal fun isNetworkUnreachableMessage(detail: String): Boolean {
            val lower = detail.lowercase()
            // Wave 1 structured markers from `biliwave-core::format_reqwest_error` (`LD-05`)
            if (lower.contains("[network timeout") ||
                lower.contains("[network connect") ||
                lower.contains("[network error")
            ) {
                return true
            }
            // Never misclassify upstream HTTP risk-control / rate-limit rejections as offline.
            if (HTTP_RATE_OR_RISK_REGEX.containsMatchIn(lower) || lower.contains("风控")) {
                return false
            }
            return lower.contains("dns") ||
                lower.contains("connect") ||
                lower.contains("timeout") ||
                lower.contains("timed out") ||
                lower.contains("network") ||
                lower.contains("unable to resolve host") ||
                lower.contains("failed to lookup") ||
                lower.contains("connection reset") ||
                lower.contains("connection refused") ||
                lower.contains("连接失败") ||
                lower.contains("超时") ||
                lower.contains("网络不可达")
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
            patch.collectionTitle?.let { put("collectionTitle", it) }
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
                custom = true,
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
            val custom: Boolean = true,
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
