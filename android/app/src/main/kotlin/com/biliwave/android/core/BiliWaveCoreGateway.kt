package com.biliwave.android.core

/**
 * Primary Core Bridge Seam between the Android native app (Compose + Media3)
 * and the Rust shared core (`crates/biliwave-core` via `crates/biliwave-ffi` UniFFI).
 *
 * Implementations:
 * - [UniffiCoreGateway]: binds to `uniffi.biliwave_ffi.*` once `.so` + Kotlin bindings land.
 * - [LocalDemoCoreGateway]: local `library.json` v1 fallback so the app builds, launches on AVD,
 *   and passes JVM tests immediately before UniFFI lands.
 */
interface BiliWaveCoreGateway {
    val backendName: String

    fun initPaths(dataDir: String, cacheDir: String)

    // Library & Tracks
    suspend fun loadLibrary(): LibrarySnapshot
    suspend fun acknowledgeCorruptReset(): LibrarySnapshot = loadLibrary()
    suspend fun resolveBilibiliUrl(input: String): List<ResolvedBiliCandidate>
    suspend fun resolveBilibiliInputV2(input: String): ResolveInputOutcome {
        val items = resolveBilibiliUrl(input)
        val first = items.firstOrNull()
        return ResolveInputOutcome(
            title = first?.album?.takeIf { it.isNotBlank() } ?: first?.title.orEmpty(),
            artist = first?.artist.orEmpty(),
            cover = first?.cover.orEmpty(),
            isMultiPart = items.size > 1,
            items = items,
        )
    }
    suspend fun importTracks(
        items: List<TrackImportInput>,
        playlistId: String? = null,
        newPlaylistName: String? = null,
    ): List<TrackItem>
    suspend fun importTracksV2(
        items: List<TrackImportInput>,
        playlistId: String? = null,
        newPlaylistName: String? = null,
    ): TrackImportOutcome = TrackImportOutcome(
        added = importTracks(items, playlistId, newPlaylistName),
        playlist = null,
    )
    suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem
    suspend fun deleteTrack(trackId: String)
    suspend fun cleanTrackNames(): Int
    suspend fun cleanTrackNamesByIds(trackIds: List<String> = emptyList()): CleanTrackNamesOutcome =
        CleanTrackNamesOutcome(cleaned = cleanTrackNames())

    // Playlists
    suspend fun createPlaylist(name: String, trackIds: List<String> = emptyList()): PlaylistItem
    suspend fun updatePlaylist(
        playlistId: String,
        name: String? = null,
        trackIds: List<String>? = null,
        defaultPlayMode: String? = null,
        updateDefaultPlayMode: Boolean = false,
    ): PlaylistItem
    suspend fun deletePlaylist(playlistId: String)

    // Settings & Cache
    suspend fun patchSettings(patch: SettingsPatch): SettingsViewData
    suspend fun getCacheStats(): CacheStatsData
    suspend fun clearCache(): CacheStatsData

    // Playback Stream & Lyrics
    suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean = false): ResolvedStream
    suspend fun resolvePreviewAudioStream(
        bvid: String,
        cid: Long,
        forceRefresh: Boolean = false,
    ): ResolvedStream
    suspend fun getLyrics(trackId: String, refresh: Boolean = false): LyricDocument
    suspend fun getPreviewLyrics(
        bvid: String,
        cid: Long,
        title: String,
        artist: String,
    ): LyricDocument
    suspend fun searchLyrics(trackId: String, query: String): List<LyricSearchResult>
    suspend fun saveLyrics(trackId: String, rawLrc: String, offsetSec: Double = 0.0): LyricDocument
    suspend fun deleteLyrics(trackId: String)
    suspend fun splitChapters(trackId: String): ChapterSplitOutcome

    // Bilibili Authentication
    suspend fun createQrLogin(): QrLoginState
    suspend fun pollQrLogin(qrKey: String): QrLoginState
    suspend fun loginWithCookie(
        sessdata: String,
        biliJct: String,
        dedeUserId: String,
    ): SettingsViewData
    suspend fun refreshAuthStatus(refresh: Boolean = true): AuthStatusData {
        val settings = loadLibrary().settings
        return AuthStatusData(
            loggedIn = settings.hasCookie && settings.user != null,
            hasCookie = settings.hasCookie,
            user = settings.user,
        )
    }
    suspend fun logout(): SettingsViewData

    // Discover, Search & Favorites (with pagination)
    suspend fun getDiscoverFeed(
        category: String = DiscoverRecommendMode.UPS.wireValue,
        page: Int = 1,
        upMid: String = "all",
        order: String = UpSortOrder.CLICK.wireValue,
    ): List<DiscoverItem>
    suspend fun searchBilibili(
        keyword: String,
        page: Int = 1,
        order: String = SearchSortOrder.TOTALRANK.wireValue,
    ): List<DiscoverItem>
    suspend fun getFavoriteFolders(): List<FavFolderItem>
    suspend fun getFavoriteFoldersV2(includeCollected: Boolean = true): FavFoldersBundle {
        return FavFoldersBundle(folders = getFavoriteFolders(), collectedFolders = emptyList())
    }
    suspend fun getFavoriteItems(folderId: Long, page: Int = 1): List<DiscoverItem>
    suspend fun getFavoriteItemsV2(folderId: Long, page: Int = 1): FavItemsPage {
        val items = getFavoriteItems(folderId, page)
        return FavItemsPage(items = items, hasMore = items.size >= 20)
    }
    suspend fun getCollectionItemsV2(
        mediaId: Long,
        kind: FavFolderKind = FavFolderKind.CREATED,
        upperMid: Long? = null,
        page: Int = 1,
        fetchAll: Boolean = false,
    ): FavItemsPage {
        return getFavoriteItemsV2(mediaId, page)
    }
    suspend fun addPriorityUp(input: String): PriorityUpMutationResult
    suspend fun deletePriorityUp(mid: Long): List<PriorityUpItem>

    // Cross-platform sanitized library.json v1 export/import (ADR-002 & ADR-003)
    suspend fun exportSanitizedLibraryJson(): String
    suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot
    suspend fun importSanitizedLibraryJson(
        rawJson: String,
        mode: LibraryImportMode,
    ): LibrarySnapshot = importSanitizedLibraryJson(rawJson)

    // Application update check (GitHub Releases via biliwave-core::update)
    suspend fun checkUpdate(
        currentVersion: String,
        target: String = "android_arm64",
    ): UpdateCheckInfo
}

/** Use title-aware matching for generic parts while retaining manually supplied lyrics (`BW-016`). */
internal suspend fun BiliWaveCoreGateway.playbackLyrics(track: TrackItem, refresh: Boolean): LyricDocument {
    if (track.isPreview) {
        return getPreviewLyrics(track.bvid, track.cid, track.lyricsTitle, track.artist)
    }
    if (!track.hasGenericPartTitle()) return getLyrics(track.id, refresh)

    // BW-016: Trust core's explicit `isCustom` flag (removing broken `source == "custom"` string match
    // and `lyricOffset != null` gate) so user-pasted / user-selected lyrics are never dropped.
    if (!refresh) {
        val saved = getLyrics(track.id, refresh = false)
        if (saved.isCustom) return saved
    }
    val offset = track.lyricOffset ?: 0.0
    if (track.bvid.isNotBlank()) {
        return getPreviewLyrics(track.bvid, track.cid, track.lyricsTitle, track.artist)
            .copy(trackId = track.id, offsetSec = offset)
    }
    val match = searchLyrics(track.id, track.lyricsTitle).firstOrNull { it.lines.isNotEmpty() }
    return LyricDocument(
        trackId = track.id,
        source = match?.source ?: "none",
        offsetSec = offset,
        lines = match?.lines.orEmpty(),
    )
}
