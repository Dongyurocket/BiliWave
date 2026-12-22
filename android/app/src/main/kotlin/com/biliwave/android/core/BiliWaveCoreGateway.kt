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
    suspend fun resolveBilibiliUrl(input: String): List<ResolvedBiliCandidate>
    suspend fun importTracks(
        items: List<TrackImportInput>,
        playlistId: String? = null,
        newPlaylistName: String? = null,
    ): List<TrackItem>
    suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem
    suspend fun deleteTrack(trackId: String)
    suspend fun cleanTrackNames(): Int

    // Playlists
    suspend fun createPlaylist(name: String, trackIds: List<String> = emptyList()): PlaylistItem
    suspend fun updatePlaylist(
        playlistId: String,
        name: String? = null,
        trackIds: List<String>? = null,
    ): PlaylistItem
    suspend fun deletePlaylist(playlistId: String)

    // Settings & Cache
    suspend fun patchSettings(patch: SettingsPatch): SettingsViewData
    suspend fun getCacheStats(): CacheStatsData
    suspend fun clearCache(): CacheStatsData

    // Playback Stream & Lyrics
    suspend fun resolveAudioStream(trackId: String): ResolvedStream
    suspend fun getLyrics(trackId: String): LyricDocument
    suspend fun searchLyrics(trackId: String, query: String): List<LyricSearchResult>
    suspend fun saveLyrics(trackId: String, rawLrc: String, offsetSec: Double = 0.0): LyricDocument

    // Bilibili Authentication
    suspend fun createQrLogin(): QrLoginState
    suspend fun pollQrLogin(qrKey: String): QrLoginState
    suspend fun loginWithCookie(
        sessdata: String,
        biliJct: String,
        dedeUserId: String,
    ): SettingsViewData
    suspend fun logout(): SettingsViewData

    // Discover, Search & Favorites
    suspend fun getDiscoverFeed(category: String = "recommend"): List<DiscoverItem>
    suspend fun searchBilibili(keyword: String): List<DiscoverItem>
    suspend fun getFavoriteFolders(): List<FavFolderItem>
    suspend fun getFavoriteItems(folderId: Long): List<DiscoverItem>

    // Cross-platform sanitized library.json v1 export/import (ADR-002 & ADR-003)
    suspend fun exportSanitizedLibraryJson(): String
    suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot
}
