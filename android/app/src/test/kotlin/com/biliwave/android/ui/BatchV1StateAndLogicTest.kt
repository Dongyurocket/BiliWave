package com.biliwave.android.ui

import com.biliwave.android.core.AuthSessionCoordinator
import com.biliwave.android.core.AuthStatusData
import com.biliwave.android.core.BiliWaveCoreException
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.LibraryMutationQueue
import com.biliwave.android.core.LibrarySnapshot
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.SettingsPatch
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.playback.BiliHttpDataSourceFactory
import com.biliwave.android.playback.CollectionProgressStore
import com.biliwave.android.playback.InMemoryProgressBackend
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.playback.PlaybackQueue
import com.biliwave.android.playback.PlaybackStateStorage
import com.biliwave.android.playback.PersistedPlaybackSnapshot
import com.biliwave.android.playback.StreamResolutionRegistry
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

/**
 * Batch V1 behavior-level acceptance suite (8 gates from the Android 3.0 master plan §8).
 *
 * These tests encode user-visible invariants (lost taps, deleted-track audio, stale recovery,
 * backup-CDN fallback, zombie logins, shuffle canonical order, failure storms, reversed resume).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BatchV1StateAndLogicTest {

    private fun track(id: String, duration: Long = 180L, page: Int = 1): TrackItem = TrackItem(
        id = id,
        bvid = "BV1${id.uppercase()}",
        cid = page.toLong(),
        page = page,
        title = id,
        artist = "UP",
        duration = duration,
    )

    private fun demoBase(): BiliWaveCoreGateway = LocalDemoCoreGateway(
        AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        ),
        seedDemoTracksIfEmpty = false,
    )

    /** In-memory authoritative library used by the mutation queue. */
    private class InMemoryLibraryGateway(
        initialTracks: List<TrackItem>,
        initialPlaylists: List<PlaylistItem>,
    ) : BiliWaveCoreGateway by demoBaseStatic() {
        var tracks: MutableList<TrackItem> = initialTracks.toMutableList()
        var playlists: MutableList<PlaylistItem> = initialPlaylists.toMutableList()
        var settings: SettingsViewData = SettingsViewData()

        override suspend fun loadLibrary(): LibrarySnapshot = LibrarySnapshot(
            tracks = tracks.toList(),
            playlists = playlists.toList(),
            settings = settings,
            cacheStats = CacheStatsData(),
        )

        override suspend fun updatePlaylist(
            playlistId: String,
            name: String?,
            trackIds: List<String>?,
            defaultPlayMode: String?,
            updateDefaultPlayMode: Boolean,
        ): PlaylistItem {
            val index = playlists.indexOfFirst { it.id == playlistId }
            require(index >= 0) { "歌单不存在" }
            val updated = playlists[index].copy(
                name = name ?: playlists[index].name,
                trackIds = trackIds ?: playlists[index].trackIds,
                defaultPlayMode = if (updateDefaultPlayMode) defaultPlayMode else playlists[index].defaultPlayMode,
            )
            playlists[index] = updated
            return updated
        }
    }

    /** Controller gateway that records resolution and play-count side effects. */
    private class RecordingGateway(
        private val tracks: List<TrackItem>,
        private val failOnResolve: (String) -> Throwable? = { null },
    ) : BiliWaveCoreGateway by demoBaseStatic() {
        val resolveCalls = mutableListOf<String>()
        val playCountCalls = mutableListOf<String>()

        override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
            resolveCalls += trackId
            failOnResolve(trackId)?.let { throw it }
            return ResolvedStream(
                trackId = trackId,
                url = "https://cdn.example/$trackId.m4s",
                qualityLabel = tracks.firstOrNull { it.id == trackId }?.quality ?: "192K",
                expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 2400L,
            )
        }

        override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
            LyricDocument(trackId = trackId)

        override suspend fun getPreviewLyrics(
            bvid: String,
            cid: Long,
            title: String,
            artist: String,
        ): LyricDocument = LyricDocument(trackId = "preview_${bvid}_$cid")

        override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem {
            if (patch.incrementPlayCount) playCountCalls += trackId
            val base = tracks.firstOrNull { it.id == trackId } ?: TrackItem(id = trackId, title = trackId)
            return base.copy(
                playCount = base.playCount + if (patch.incrementPlayCount) 1 else 0,
                favorite = patch.favorite ?: base.favorite,
            )
        }
    }

    private class CountingStorage : PlaybackStateStorage {
        val saves = mutableListOf<PersistedPlaybackSnapshot>()
        private var latest: PersistedPlaybackSnapshot? = null

        override fun save(snapshot: PersistedPlaybackSnapshot) {
            saves += snapshot
            latest = snapshot
        }

        override fun load(): PersistedPlaybackSnapshot? = latest
    }

    private fun TestScope.controller(
        gateway: BiliWaveCoreGateway,
        storage: PlaybackStateStorage = CountingStorage(),
    ): PlaybackController = PlaybackController(
        appContext = null,
        gateway = gateway,
        dispatcher = StandardTestDispatcher(testScheduler),
        connectServiceOnDemand = false,
        stateStorage = storage,
    )

    // ① Concurrent playlist taps must not drop additions or duplicate/reorder existing rows.
    @Test
    fun concurrentAddTrackToPlaylistKeepsEveryTrackAndAppendOrder() = runBlocking {
        val seed = listOf(track("seed_1"), track("seed_2"))
        val playlist = PlaylistItem(id = "pl_1", name = "并发", trackIds = seed.map { it.id })
        val gateway = InMemoryLibraryGateway(seed, listOf(playlist))
        val queue = LibraryMutationQueue(gateway)
        queue.prime(gateway.loadLibrary())

        val newIds = (1..20).map { "new_$it" }
        coroutineScope {
            newIds.map { id ->
                async(Dispatchers.Default) { queue.addTrackToPlaylist(playlist.id, id) }
            }.awaitAll()
        }

        val result = gateway.playlists.single()
        assertEquals(0, result.trackIds.size - result.trackIds.distinct().size)
        assertEquals(newIds.toSet() + seed.map { it.id }, result.trackIds.toSet())
        assertEquals(seed.map { it.id }, result.trackIds.take(seed.size))
        assertEquals(22, result.trackIds.size)
    }

    // ② Deleting the playing 20P collection converges the queue exactly once with zero stale work.
    @Test
    fun deletingPlayingCollectionConvergesOnceAndNeverReplaysDeletedIds() = runTest {
        val collection = (1..20).map { track("col_p$it", page = it) }
        val gateway = RecordingGateway(collection)
        val storage = CountingStorage()
        val controller = controller(gateway, storage)
        try {
            controller.playQueue(collection, startIndex = 0)
            runCurrent()
            gateway.resolveCalls.clear()
            gateway.playCountCalls.clear()
            storage.saves.clear()

            controller.onTracksDeleted(collection.map { it.id }.toSet())
            runCurrent()

            assertTrue(controller.state.value.queue.isEmpty())
            assertFalse(controller.state.value.isPlaying)
            assertEquals("exactly one empty queue snapshot must be persisted", 1, storage.saves.size)
            assertTrue(
                "deleted IDs must never be resolved again: ${gateway.resolveCalls}",
                gateway.resolveCalls.none { it in collection.map { c -> c.id } },
            )
            assertTrue(
                "deleted IDs must never receive playCount++: ${gateway.playCountCalls}",
                gateway.playCountCalls.none { it in collection.map { c -> c.id } },
            )
        } finally {
            controller.release()
        }
    }

    @Test
    fun deletingCurrentTrackWhilePausedStaysPausedWithoutStartingAudio() = runTest {
        val tracks = listOf(track("pause_a"), track("pause_b"), track("pause_c"))
        val gateway = RecordingGateway(tracks)
        val controller = controller(gateway)
        try {
            controller.playQueue(tracks, startIndex = 1)
            runCurrent()
            controller.togglePlayPause()
            assertFalse(controller.state.value.isPlaying)
            gateway.resolveCalls.clear()
            gateway.playCountCalls.clear()

            controller.onTracksDeleted(setOf("pause_b"))
            runCurrent()

            assertFalse("paused queue must stay paused after deleting the current track", controller.state.value.isPlaying)
            assertEquals(listOf("pause_a", "pause_c"), controller.state.value.queue.items.map { it.id })
            assertTrue(gateway.resolveCalls.isEmpty())
            assertTrue(gateway.playCountCalls.isEmpty())
        } finally {
            controller.release()
        }
    }

    // ③ A slow 403 heal for the old track must never overwrite the newly selected track.
    @Test
    fun stale403RecoveryCannotPolluteNewTrackState() = runTest {
        val old = track("old_track")
        val new = track("new_track")
        val gateway = RecordingGateway(listOf(old, new)) { id ->
            if (id == old.id) BiliWaveCoreException("请求错误 (-404)") else null
        }
        val controller = controller(gateway)
        try {
            controller.playQueue(listOf(old), startIndex = 0)
            runCurrent()
            controller.triggerStreamRecoveryForTest(old.id, httpStatusCode = 403, resumeAbsolutePosMs = 30_000L)

            controller.playQueue(listOf(new), startIndex = 0)
            advanceTimeBy(1_500L)
            runCurrent()

            assertEquals(new.id, controller.state.value.currentTrack?.id)
            assertFalse(controller.state.value.isErrorNotice)
            assertNull(controller.state.value.statusNotice)
            assertTrue(controller.state.value.qualityLabel.isNotBlank())
            assertEquals(1, gateway.resolveCalls.count { it == new.id })
        } finally {
            controller.release()
        }
    }

    // ④ cacheKey != trackId must still resolve backup CDN URLs and switch on 403.
    @Test
    fun cacheKeyDifferentFromTrackIdHitsBackupUrlsOn403() {
        StreamResolutionRegistry.clear()
        try {
            val trackId = "tr_chapter_9"
            val sharedKey = "bw_track_shared_chapter_cache"
            val stream = ResolvedStream(
                trackId = trackId,
                url = "https://primary.example/audio.m4s",
                backupUrls = listOf("https://backup.example/audio.m4s"),
                qualityLabel = "Hi-Res",
            )
            StreamResolutionRegistry.put(trackId, stream, cacheKey = sharedKey)

            assertEquals(trackId, StreamResolutionRegistry.resolveTrackIdForKey(sharedKey))
            assertEquals(listOf("https://backup.example/audio.m4s"), StreamResolutionRegistry.getBackupUrlsForKey(sharedKey))

            val opened = mutableListOf<String>()
            val payload = BiliHttpDataSourceFactory.openWithBackupFallback(
                primaryUrl = "https://primary.example/audio.m4s",
                backupUrls = StreamResolutionRegistry.getBackupUrlsForKey(sharedKey),
                statusCodeExtractor = { 403 },
                opener = { url ->
                    opened += url
                    if (url.contains("primary")) throw IOException("HTTP 403") else "backup-ok"
                },
            )
            assertEquals("backup-ok", payload)
            assertEquals(
                listOf("https://primary.example/audio.m4s", "https://backup.example/audio.m4s"),
                opened,
            )
        } finally {
            StreamResolutionRegistry.clear()
        }
    }

    // ⑤ A confirmed -101 logout must not let the next patchSettings resurrect hasCookie.
    @Test
    fun expiredCookieLogoutIsNotResurrectedByPatchSettings() = runBlocking {
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            var cookie = true
            override suspend fun refreshAuthStatus(refresh: Boolean): AuthStatusData =
                AuthStatusData(loggedIn = false, hasCookie = cookie, user = null)

            override suspend fun logout(): SettingsViewData {
                cookie = false
                return SettingsViewData(hasCookie = false)
            }

            override suspend fun patchSettings(patch: SettingsPatch): SettingsViewData =
                SettingsViewData(autoCache = patch.autoCache ?: true, hasCookie = cookie)
        }
        val coordinator = AuthSessionCoordinator(gateway)

        val outcome = coordinator.refresh(refresh = true)
        assertTrue(outcome.expired)
        assertFalse(outcome.loggedOutSettings!!.hasCookie)
        val afterPatch = gateway.patchSettings(SettingsPatch(autoCache = false))
        assertFalse("patchSettings must not resurrect a -101 zombie login", afterPatch.hasCookie)
        assertFalse(
            AuthSessionCoordinator.isCredentialExpiry(
                AuthStatusData(hasCookie = false, loggedIn = false),
                refresh = true,
            ),
        )
    }

    // ⑥ Shuffle reorders must never rewrite the canonical originalItems list.
    @Test
    fun shuffleMoveItemAndMoveToNextPreserveCanonicalOriginalItems() {
        val tracks = listOf(track("a"), track("b"), track("c"), track("d"))
        val shuffled = PlaybackQueue().withTracks(
            tracks = tracks,
            startIndex = 1,
            playMode = PlayMode.SHUFFLE,
            random = Random(7),
        )
        val canonical = shuffled.originalItems.map { it.id }
        assertEquals(listOf("a", "b", "c", "d"), canonical)

        val moved = shuffled.moveItem(2, 0)
        assertEquals(canonical, moved.originalItems.map { it.id })
        assertEquals(shuffled.currentTrack?.id, moved.currentTrack?.id)

        val target = moved.items.indices.first { it != moved.currentIndex && it != moved.currentIndex + 1 }
        val playNext = moved.moveToPlayNext(target)
        assertEquals(canonical, playNext.originalItems.map { it.id })
        assertEquals(canonical, playNext.withPlayMode(PlayMode.LIST_LOOP, Random(7)).items.map { it.id })
    }

    // ⑦ Three consecutive permanently-dead tracks must trip the breaker and stop playback.
    @Test
    fun threeConsecutivePermanentFailuresTripBreakerWithoutSpin() = runTest {
        val tracks = (1..4).map { track("dead_$it") }
        val gateway = RecordingGateway(tracks) { BiliWaveCoreException("请求错误 (-404)") }
        val controller = controller(gateway)
        try {
            controller.playQueue(tracks, startIndex = 0)
            runCurrent()
            repeat(8) { runCurrent() }

            assertEquals(3, gateway.resolveCalls.size)
            assertFalse(controller.state.value.isPlaying)
            assertTrue(controller.state.value.isErrorNotice)
            assertEquals(PlaybackController.CIRCUIT_BREAKER_TRIPPED_NOTICE, controller.state.value.statusNotice)
            assertFalse(controller.state.value.queue.isEmpty())
        } finally {
            controller.release()
        }
    }

    // ⑧ Reversed collections resume in reversed order and single-mode near-end never auto-advances.
    @Test
    fun reversedCollectionResumeAndSingleModeNearEndDoNotAdvanceOrComplete() {
        val p1 = track("rev_p1", duration = 100L, page = 1).copy(bvid = "BV1REV", cid = 1L)
        val p2 = track("rev_p2", duration = 100L, page = 2).copy(bvid = "BV1REV", cid = 2L)
        val p3 = track("rev_p3", duration = 100L, page = 3).copy(bvid = "BV1REV", cid = 3L)
        val reversed = listOf(p3, p2, p1)
        val membership = BiliWaveViewModel.buildCollectionMembershipIndex(
            tracks = listOf(p1, p2, p3),
            reversedCollectionKeys = setOf("bvid:BV1REV"),
        )
        assertEquals(reversed.map { it.id }, membership.getValue(p1.id).orderedTracks.map { it.id })
        assertEquals("bvid:BV1REV", membership.getValue(p3.id).collectionKey)

        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend)
        val collection = LibraryCollectionItem(
            key = "bvid:BV1REV",
            kind = LibraryCollectionKind.MULTI_PART,
            bvid = "BV1REV",
            title = "倒序合集",
            artist = "UP",
            cover = "",
            tracks = reversed,
            totalCountInLibrary = 3,
            totalDurationSec = 300L,
            latestAddedAt = 1L,
            totalPlayCount = 0L,
        )

        // single mode: near the end but advanceOnNearEnd=false -> keep p3 position, not completed.
        store.recordProgress(
            collectionKey = collection.key,
            track = p3,
            positionMs = 99_000L,
            durationMs = 100_000L,
            force = true,
            orderedTracks = reversed,
            advanceOnNearEnd = false,
        )
        val saved = store.getProgress(collection.key)!!
        assertEquals(p3.id, saved.lastTrackId)
        assertFalse(saved.completed)
        val (resumeIndex, resumePos) = store.resolveResumeTarget(collection)
        assertEquals(0, resumeIndex)
        assertEquals(99_000L, resumePos)

        // list-loop: near-end advances to the NEXT item in reversed order (p2), not p1.
        store.recordProgress(
            collectionKey = collection.key,
            track = p3,
            positionMs = 99_000L,
            durationMs = 100_000L,
            force = true,
            orderedTracks = reversed,
            advanceOnNearEnd = true,
        )
        assertEquals(p2.id, store.getProgress(collection.key)!!.lastTrackId)
        assertFalse(store.getProgress(collection.key)!!.completed)

        // Last reversed item finished -> completed, resume resets to (0, 0).
        store.recordProgress(
            collectionKey = collection.key,
            track = p1,
            positionMs = 99_000L,
            durationMs = 100_000L,
            force = true,
            orderedTracks = reversed,
            advanceOnNearEnd = true,
        )
        assertTrue(store.getProgress(collection.key)!!.completed)
        val completedResume = store.resolveResumeTarget(collection)
        assertEquals(0, completedResume.first)
        assertEquals(0L, completedResume.second)
        assertEquals(0L, CollectionProgress(collectionKey = collection.key, lastTrackId = p1.id).lastPositionMs)
    }

    private companion object {
        fun demoBaseStatic(): BiliWaveCoreGateway = LocalDemoCoreGateway(
            AndroidKeystoreCredentialStore(
                storage = InMemoryEncryptedStorage(),
                cipher = InMemoryAesGcmCipherBackend(),
            ),
            seedDemoTracksIfEmpty = false,
        )
    }
}
