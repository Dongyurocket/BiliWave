package com.biliwave.android.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * Serializes every read-modify-write on `library.json` (`L-01`).
 *
 * The previous ViewModel issued `patchTrack` / `updatePlaylist` from independent coroutines after
 * reading a **stale UI snapshot**, so rapid taps could silently drop additions (concurrent RMW).
 * This queue owns an authoritative in-memory [LibrarySnapshot] and implements all mutations as
 * `lock -> read latest authoritative state -> write -> update cache`, which:
 *
 * - guarantees no lost updates under concurrent taps (`Mutex`);
 * - eliminates the `gateway.loadLibrary()` reload after every single-item write;
 * - exposes a monotonic [mutationVersion] so a background full refresh can never overwrite a
 *   newer local mutation with an older snapshot.
 */
class LibraryMutationQueue(
    private val gateway: BiliWaveCoreGateway,
) {
    data class PlaylistMutation(
        val playlist: PlaylistItem,
        val changed: Boolean,
    )

    private val mutex = Mutex()
    private val version = AtomicLong(0L)

    @Volatile
    private var cached: LibrarySnapshot? = null

    private val inFlightImportKeys: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet<String>())

    /** Monotonic write counter used to reject stale background snapshots. */
    val mutationVersion: Long
        get() = version.get()

    /** Last authoritative snapshot known to this queue (may be `null` before the first load). */
    fun cachedSnapshot(): LibrarySnapshot? = cached

    /** Seeds the authoritative snapshot after a cold-start load. */
    suspend fun prime(snapshot: LibrarySnapshot) = mutex.withLock {
        cached = snapshot
        version.incrementAndGet()
        Unit
    }

    /** Forces a full authoritative reload (used after import/backup/partial batch failure). */
    suspend fun reload(): LibrarySnapshot = mutex.withLock {
        val snapshot = gateway.loadLibrary()
        cached = snapshot
        version.incrementAndGet()
        snapshot
    }

    /**
     * Fetch-and-publish a background full refresh, **only** if no local mutation happened since
     * [startVersion] was captured. Returns `null` when the snapshot was discarded as stale.
     */
    suspend fun refreshIfCurrent(startVersion: Long): LibrarySnapshot? {
        val fresh = gateway.loadLibrary()
        return mutex.withLock {
            if (version.get() != startVersion) {
                null
            } else {
                cached = fresh
                fresh
            }
        }
    }

    /** Returns `true` exactly once per in-flight import key, preventing double imports. */
    fun beginImport(key: String): Boolean {
        if (key.isBlank()) return false
        return inFlightImportKeys.add(key)
    }

    fun endImport(key: String) {
        if (key.isNotBlank()) inFlightImportKeys.remove(key)
    }

    fun isImportInFlight(key: String): Boolean = key in inFlightImportKeys

    /** Applies [settings] returned by auth/settings writes without reloading the whole library. */
    suspend fun updateSettings(settings: SettingsViewData) = mutex.withLock {
        val snapshot = cached ?: return@withLock
        cached = snapshot.copy(settings = settings)
        version.incrementAndGet()
    }

    /**
     * Serializes `patchSettings` through the mutation mutex (`BW-010`) so settings updates
     * immediately refresh the authoritative snapshot and bump [mutationVersion].
     */
    suspend fun patchSettings(patch: SettingsPatch): SettingsViewData = mutex.withLock {
        val updated = gateway.patchSettings(patch)
        cached = cached?.copy(settings = updated)
        version.incrementAndGet()
        updated
    }

    /**
     * Synchronizes an out-of-band persisted track update (e.g. `playCountIncremented` from
     * `PlaybackController`) into the authoritative in-memory snapshot (`BW-010`).
     */
    suspend fun applyExternalTrackUpdate(updated: TrackItem) = mutex.withLock {
        val snapshot = cached ?: return@withLock
        if (snapshot.tracks.none { it.id == updated.id }) return@withLock
        cached = snapshot.copy(
            tracks = snapshot.tracks.map { if (it.id == updated.id) updated else it },
        )
        version.incrementAndGet()
    }

    /**
     * Unlocks a corrupt-degraded library inside the mutation mutex (`BW-002`), updating [cached]
     * and bumping [mutationVersion] so subsequent mutations immediately succeed.
     */
    suspend fun acknowledgeCorruptReset(): LibrarySnapshot = mutex.withLock {
        val snapshot = gateway.acknowledgeCorruptReset()
        cached = snapshot
        version.incrementAndGet()
        snapshot
    }

    /**
     * Replaces or merges the library from a sanitized backup JSON inside the mutation mutex (`BW-010`, `BW-019`),
     * atomically updating [cached] and bumping [mutationVersion] so subsequent mutations never
     * see a stale pre-restore snapshot.
     */
    suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot = mutex.withLock {
        val snapshot = gateway.importSanitizedLibraryJson(rawJson)
        cached = snapshot
        version.incrementAndGet()
        snapshot
    }

    suspend fun importSanitizedLibraryJson(
        rawJson: String,
        mode: LibraryImportMode,
    ): LibrarySnapshot = mutex.withLock {
        val snapshot = gateway.importSanitizedLibraryJson(rawJson, mode)
        cached = snapshot
        version.incrementAndGet()
        snapshot
    }

    /** Applies [playlists] returned by an external playlist write. */
    suspend fun updatePlaylists(playlists: List<PlaylistItem>) = mutex.withLock {
        val snapshot = cached ?: return@withLock
        cached = snapshot.copy(playlists = playlists)
        version.incrementAndGet()
    }

    /** Toggles favorite on the authoritative track (`BW-078`). */
    suspend fun toggleFavorite(trackId: String): TrackItem = commit { snapshot ->
        val current = snapshot.tracks.firstOrNull { it.id == trackId }
            ?: throw IllegalArgumentException("未找到曲目：$trackId")
        val updated = gateway.patchTrack(trackId, TrackPatch(favorite = !current.favorite))
        snapshot.copy(
            tracks = snapshot.tracks.map { if (it.id == trackId) updated else it },
        ) to updated
    }

    /** Sets explicit favorite target on the authoritative track (safe under rapid double-taps, `BW-078`). */
    suspend fun setFavorite(trackId: String, favorite: Boolean): TrackItem = commit { snapshot ->
        val current = snapshot.tracks.firstOrNull { it.id == trackId }
            ?: throw IllegalArgumentException("未找到曲目：$trackId")
        if (current.favorite == favorite) {
            snapshot to current
        } else {
            val updated = gateway.patchTrack(trackId, TrackPatch(favorite = favorite))
            snapshot.copy(
                tracks = snapshot.tracks.map { if (it.id == trackId) updated else it },
            ) to updated
        }
    }

    suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem = commit { snapshot ->
        val updated = gateway.patchTrack(trackId, patch)
        snapshot.copy(
            tracks = snapshot.tracks.map { if (it.id == trackId) updated else it },
        ) to updated
    }

    suspend fun favoriteTracks(trackIds: List<String>, favorite: Boolean = true): List<TrackItem> =
        mutex.withLock {
            val snapshot = cached ?: gateway.loadLibrary().also { cached = it }
            var tracks = snapshot.tracks
            val updatedTracks = mutableListOf<TrackItem>()
            try {
                trackIds.distinct().forEach { id ->
                    val updated = gateway.patchTrack(id, TrackPatch(favorite = favorite))
                    updatedTracks += updated
                    tracks = tracks.map { if (it.id == id) updated else it }
                }
                cached = snapshot.copy(tracks = tracks)
                version.incrementAndGet()
                updatedTracks
            } catch (err: Throwable) {
                if (updatedTracks.isNotEmpty()) {
                    cached = snapshot.copy(tracks = tracks)
                    version.incrementAndGet()
                }
                throw err
            }
        }

    suspend fun deleteTracks(trackIds: List<String>) = mutex.withLock {
        val snapshot = cached ?: gateway.loadLibrary().also { cached = it }
        val deletedIds = linkedSetOf<String>()
        try {
            trackIds.distinct().forEach { id ->
                gateway.deleteTrack(id)
                deletedIds += id
            }
            cached = snapshot.copy(
                tracks = snapshot.tracks.filterNot { it.id in deletedIds },
                playlists = snapshot.playlists.map { playlist ->
                    playlist.copy(trackIds = playlist.trackIds.filterNot { it in deletedIds })
                },
            )
            version.incrementAndGet()
        } catch (err: Throwable) {
            if (deletedIds.isNotEmpty()) {
                cached = snapshot.copy(
                    tracks = snapshot.tracks.filterNot { it.id in deletedIds },
                    playlists = snapshot.playlists.map { playlist ->
                        playlist.copy(trackIds = playlist.trackIds.filterNot { it in deletedIds })
                    },
                )
                version.incrementAndGet()
            }
            throw err
        }
    }

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String): PlaylistMutation =
        commit { snapshot ->
            val current = snapshot.playlists.firstOrNull { it.id == playlistId }
                ?: throw IllegalArgumentException("歌单不存在")
            if (trackId in current.trackIds) {
                snapshot to PlaylistMutation(current, changed = false)
            } else {
                val nextIds = (current.trackIds + trackId).distinct()
                val updated = gateway.updatePlaylist(playlistId, trackIds = nextIds)
                snapshot.withPlaylist(updated) to PlaylistMutation(updated, changed = true)
            }
        }

    suspend fun addTracksToPlaylist(playlistId: String, trackIds: List<String>): PlaylistMutation =
        commit { snapshot ->
            val current = snapshot.playlists.firstOrNull { it.id == playlistId }
                ?: throw IllegalArgumentException("歌单不存在")
            val nextIds = (current.trackIds + trackIds).distinct()
            if (nextIds == current.trackIds) {
                snapshot to PlaylistMutation(current, changed = false)
            } else {
                val updated = gateway.updatePlaylist(playlistId, trackIds = nextIds)
                snapshot.withPlaylist(updated) to PlaylistMutation(updated, changed = true)
            }
        }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): PlaylistMutation =
        commit { snapshot ->
            val current = snapshot.playlists.firstOrNull { it.id == playlistId }
                ?: throw IllegalArgumentException("歌单不存在")
            if (trackId !in current.trackIds) {
                snapshot to PlaylistMutation(current, changed = false)
            } else {
                val updated = gateway.updatePlaylist(
                    playlistId,
                    trackIds = current.trackIds.filterNot { it == trackId },
                )
                snapshot.withPlaylist(updated) to PlaylistMutation(updated, changed = true)
            }
        }

    suspend fun removeTracksFromPlaylist(playlistId: String, trackIds: List<String>): PlaylistMutation =
        commit { snapshot ->
            val current = snapshot.playlists.firstOrNull { it.id == playlistId }
                ?: throw IllegalArgumentException("歌单不存在")
            val removed = trackIds.toSet()
            val nextIds = current.trackIds.filterNot { it in removed }
            if (nextIds == current.trackIds) {
                snapshot to PlaylistMutation(current, changed = false)
            } else {
                val updated = gateway.updatePlaylist(playlistId, trackIds = nextIds)
                snapshot.withPlaylist(updated) to PlaylistMutation(updated, changed = true)
            }
        }

    suspend fun updatePlaylistTracks(playlistId: String, trackIds: List<String>): PlaylistMutation =
        commit { snapshot ->
            val current = snapshot.playlists.firstOrNull { it.id == playlistId }
                ?: throw IllegalArgumentException("歌单不存在")
            val updated = gateway.updatePlaylist(playlistId, trackIds = trackIds.distinct())
            snapshot.withPlaylist(updated) to PlaylistMutation(updated, changed = updated != current)
        }

    suspend fun createPlaylist(name: String, trackIds: List<String> = emptyList()): PlaylistItem =
        commit { snapshot ->
            val created = gateway.createPlaylist(name, trackIds)
            val playlists = listOf(created) + snapshot.playlists.filterNot { it.id == created.id }
            snapshot.copy(playlists = playlists) to created
        }

    suspend fun renamePlaylist(playlistId: String, name: String): PlaylistItem = commit { snapshot ->
        val updated = gateway.updatePlaylist(playlistId, name = name)
        snapshot.withPlaylist(updated) to updated
    }

    suspend fun setPlaylistDefaultPlayMode(playlistId: String, mode: PlayMode?): PlaylistItem =
        commit { snapshot ->
            val updated = gateway.updatePlaylist(
                playlistId = playlistId,
                defaultPlayMode = mode?.wireValue,
                updateDefaultPlayMode = true,
            )
            snapshot.withPlaylist(updated) to updated
        }

    suspend fun deletePlaylist(playlistId: String) = commit { snapshot ->
        gateway.deletePlaylist(playlistId)
        snapshot.copy(playlists = snapshot.playlists.filterNot { it.id == playlistId }) to Unit
    }

    /**
     * Imports tracks and refreshes the authoritative cache once (batch import legitimately adds
     * new IDs and may create a playlist, so a single reload is correct here — unlike per-row edits).
     */
    suspend fun importTracks(
        items: List<TrackImportInput>,
        playlistId: String? = null,
        newPlaylistName: String? = null,
    ): List<TrackItem> = mutex.withLock {
        val imported = gateway.importTracks(items, playlistId, newPlaylistName)
        cached = gateway.loadLibrary()
        version.incrementAndGet()
        imported
    }

    private suspend fun <R> commit(
        block: suspend (LibrarySnapshot) -> Pair<LibrarySnapshot, R>,
    ): R = mutex.withLock {
        val snapshot = cached ?: gateway.loadLibrary().also { cached = it }
        val (next, result) = block(snapshot)
        cached = next
        version.incrementAndGet()
        result
    }

    private fun LibrarySnapshot.withPlaylist(updated: PlaylistItem): LibrarySnapshot =
        copy(playlists = playlists.map { if (it.id == updated.id) updated else it })
}
