package com.biliwave.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import com.biliwave.android.ColdStartSnapshotSlot
import com.biliwave.android.core.BiliWaveCoreException
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.LibraryMutationQueue
import com.biliwave.android.core.LibrarySnapshot
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.QueueModeOverride
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.SettingsPatch
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.toPreviewTrackItem
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.BiliWaveViewModel
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.ExecutionException
import kotlin.random.Random

/**
 * Comprehensive JVM unit test suite for Batch O2 Android audit fixes:
 * - BW-007 (one-shot cold-start snapshot consumption across recreated ViewModels)
 * - BW-008 (circuit breaker not prematurely reset in loadAndPlayQueue)
 * - BW-009 (pauseAtEndOfMediaItems disarm on END_OF_MEDIA_ITEM & sync on late attachPlayer)
 * - BW-010 (backup import, settings writes, and playCount increments routed through LibraryMutationQueue)
 * - BW-012 (DynamicLruCacheEvictor no-progress guard & Long.compareTo comparator)
 * - BW-040 (onPlaybackResumption failed future + relative trimStart mapping)
 * - BW-041 (real-time position snapshot & explicit trackCompleted emission on REASON_AUTO)
 * - BW-045 (per-playlist 300ms debounced reorder with monotonic version token)
 * - BW-046 (persisted queue window centered around currentIndex up to 1000)
 * - BW-047 (promoted preview trim edit replaces preview MediaItem with canonical MediaItem)
 * - BW-048 (restoreQueueSnapshot preserves shuffle order; retry/playQueueIndex reset circuit breaker)
 * - BW-078 (per-track favorite sequence guard prevents stale rollback)
 * - BW-085 (DiscoverLibraryLookup cid==0 candidate matching & invalid share text feedback)
 * - BW-105 (transient stream resolve retries twice & lyric offset error surfaces via operationErrors)
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class BatchO2AndroidAuditFixesTest {

    private fun track(
        id: String,
        bvid: String = "BV1${id.uppercase()}",
        cid: Long = 100L,
        page: Int = 1,
        duration: Long = 180L,
        trimStart: Double = 0.0,
        trimEnd: Double = 0.0,
    ): TrackItem = TrackItem(
        id = id,
        source = "bilibili",
        bvid = bvid,
        cid = cid,
        page = page,
        title = "Track $id",
        artist = "UP",
        duration = duration,
        trimStart = trimStart,
        trimEnd = trimEnd,
        quality = "192K AAC",
    )

    private fun demoBase(): BiliWaveCoreGateway = LocalDemoCoreGateway(
        AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        ),
        seedDemoTracksIfEmpty = false,
    )

    private class InMemoryStorage(var snapshot: PersistedPlaybackSnapshot? = null) : PlaybackStateStorage {
        override fun save(snapshot: PersistedPlaybackSnapshot) {
            this.snapshot = snapshot
        }

        override fun load(): PersistedPlaybackSnapshot? = snapshot
    }

    private class JvmPlaybackException(
        message: String,
        errorCode: Int,
    ) : PlaybackException(message, null, errorCode, android.os.Bundle.EMPTY, /* timestampMs = */ 0L)

    /**
     * Fake Media3 [Player] whose `prepare()` transitions to `STATE_BUFFERING` (configurable)
     * rather than immediately firing `STATE_READY`, accurately simulating real ExoPlayer on CDN streams.
     */
    private class AsyncBufferingPlayer(
        private val readyOnPrepare: Boolean = false,
    ) {
        val items = mutableListOf<MediaItem>()
        val commands = mutableListOf<String>()
        var index = 0
        var position = 0L
        var duration = 180_000L
        var playing = false
        var playWhenReady = false
        var state = Player.STATE_IDLE
        var repeatMode = Player.REPEAT_MODE_ALL
        lateinit var listener: Player.Listener

        val current: MediaItem?
            get() = items.getOrNull(index)

        fun emitReady() {
            state = Player.STATE_READY
            listener.onPlaybackStateChanged(Player.STATE_READY)
            if (playWhenReady && !playing) {
                playing = true
                listener.onIsPlayingChanged(true)
            }
        }

        fun emitError(message: String = "CDN 403", errorCode: Int = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
            playing = false
            state = Player.STATE_IDLE
            listener.onPlayerError(JvmPlaybackException(message, errorCode))
        }

        fun emitEndOfMediaItemPause() {
            playWhenReady = false
            playing = false
            listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        }

        fun emitDiscontinuity(posMs: Long) {
            fun info(p: Long) = Player.PositionInfo(null, index, current, null, index, p, p, -1, -1)
            listener.onPositionDiscontinuity(info(position), info(posMs), Player.DISCONTINUITY_REASON_SEEK)
            position = posMs
        }

        @Suppress("UNCHECKED_CAST")
        val player: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "addListener" -> listener = args[0] as Player.Listener
                "removeListener", "release", "setShuffleModeEnabled", "setPlaybackSpeed" -> Unit
                "setRepeatMode" -> repeatMode = args[0] as Int
                "getRepeatMode" -> repeatMode
                "getCurrentMediaItem" -> current
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "getCurrentMediaItemIndex" -> index
                "getCurrentPosition", "getBufferedPosition" -> position
                "getDuration" -> duration
                "getPlaybackState" -> state
                "isPlaying" -> playing
                "getPlayWhenReady" -> playWhenReady
                "play" -> {
                    commands += "play"
                    playWhenReady = true
                    if (state == Player.STATE_READY) {
                        playing = true
                        listener.onIsPlayingChanged(true)
                    }
                }
                "pause" -> {
                    commands += "pause"
                    playWhenReady = false
                    if (playing) {
                        playing = false
                        listener.onIsPlayingChanged(false)
                    }
                }
                "prepare" -> {
                    commands += "prepare"
                    if (readyOnPrepare) {
                        state = Player.STATE_READY
                        listener.onPlaybackStateChanged(Player.STATE_READY)
                    } else {
                        state = Player.STATE_BUFFERING
                        listener.onPlaybackStateChanged(Player.STATE_BUFFERING)
                    }
                }
                "setMediaItems" -> {
                    items.clear()
                    items.addAll(args[0] as List<MediaItem>)
                    index = args[1] as Int
                    position = args[2] as Long
                }
                "replaceMediaItem" -> {
                    commands += "replaceMediaItem:${args[0]}"
                    items[args[0] as Int] = args[1] as MediaItem
                }
                "removeMediaItems" -> {
                    val from = args[0] as Int
                    val end = args[1] as Int
                    items.subList(from, end).clear()
                    if (index >= end) index -= end - from
                }
                "addMediaItems" -> {
                    val start = args[0] as Int
                    val added = args[1] as List<MediaItem>
                    items.addAll(start, added)
                    if (index >= start) index += added.size
                }
                "seekTo" -> {
                    if (args.size == 2) {
                        index = args[0] as Int
                        position = args[1] as Long
                    } else if (args.size == 1) {
                        position = args[0] as Long
                    }
                    commands += "seek:$index:$position"
                }
                "stop", "clearMediaItems" -> {
                    if (method.name == "clearMediaItems") items.clear()
                    playing = false
                    playWhenReady = false
                    state = Player.STATE_IDLE
                }
                else -> error("Unexpected Player method: ${method.name}")
            }
        } as Player
    }

    private fun TestScope.createController(
        gateway: BiliWaveCoreGateway,
        player: AsyncBufferingPlayer? = null,
        storage: PlaybackStateStorage? = null,
        pauseAtEndLog: MutableList<Boolean>? = null,
    ): PlaybackController = PlaybackController(
        appContext = null,
        gateway = gateway,
        dispatcher = StandardTestDispatcher(testScheduler),
        connectServiceOnDemand = false,
        stateStorage = storage,
        nanoTime = { testScheduler.currentTime * 1_000_000L },
        mediaUri = { null },
        pauseAtEndDispatcher = pauseAtEndLog?.let { log -> { _, enabled -> log += enabled } },
    ).also { ctrl ->
        if (player != null) ctrl.attachPlayer(player.player)
    }

    // --- BW-007 [P0] ---

    @Test
    fun bw007ColdStartSnapshotConsumedOnceAndSecondViewModelLoadsFreshTracks() = runTest {
        val currentTracks = mutableListOf<TrackItem>()
        var loadCalls = 0
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun loadLibrary(): LibrarySnapshot {
                loadCalls++
                return LibrarySnapshot(
                    tracks = currentTracks.toList(),
                    playlists = emptyList(),
                    settings = SettingsViewData(),
                    cacheStats = CacheStatsData(),
                )
            }
        }

        // Cold start loads empty library once and publishes into one-shot ColdStartSnapshotSlot
        val slot = ColdStartSnapshotSlot()
        val coldSnapshot = gateway.loadLibrary()
        assertEquals(1, loadCalls)
        slot.publish(coldSnapshot)

        // First ViewModel consumes cold-start snapshot without hitting gateway.loadLibrary() again
        val vm1Mutations = LibraryMutationQueue(gateway)
        val vm1Loaded = BiliWaveViewModel.loadLibraryForViewModelStart(
            coldStartSnapshot = slot.consume(),
            libraryMutations = vm1Mutations,
        )
        assertNotNull(vm1Loaded)
        assertEquals(0, vm1Loaded!!.tracks.size)
        assertEquals(1, loadCalls)

        // User imports 3 tracks while process stays alive (e.g. playback service running)
        currentTracks += listOf(track("new_1"), track("new_2"), track("new_3"))

        // Activity Back -> recreated second ViewModel consumes null from slot and reloads fresh library.json
        val vm2Mutations = LibraryMutationQueue(gateway)
        val secondSlotValue = slot.consume()
        assertNull("Cold-start snapshot slot must be one-shot", secondSlotValue)
        val vm2Loaded = BiliWaveViewModel.loadLibraryForViewModelStart(
            coldStartSnapshot = secondSlotValue,
            libraryMutations = vm2Mutations,
        )
        assertNotNull(vm2Loaded)
        assertEquals(2, loadCalls)
        assertEquals(listOf("new_1", "new_2", "new_3"), vm2Loaded!!.tracks.map { it.id })
    }

    // --- BW-008 [P0] ---

    @Test
    fun bw008ThreeConsecutiveBufferingErrorsTripCircuitBreakerAcrossLoadAndPlayQueue() = runTest {
        val tracks = (1..4).map { track("cdn_err_$it") }
        val resolveCalls = mutableListOf<String>()
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
                resolveCalls += trackId
                return ResolvedStream(trackId, "https://cdn.example/$trackId.m4s", qualityLabel = "192K")
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }
        val fakePlayer = AsyncBufferingPlayer(readyOnPrepare = false)
        val controller = createController(gateway, player = fakePlayer)
        try {
            controller.playQueue(tracks, startIndex = 0)
            runCurrent()

            // Before STATE_READY, controller must remain buffering and NOT prematurely reset breaker
            assertTrue(controller.state.value.isBuffering)
            assertFalse(controller.state.value.isPlaying)
            assertEquals("cdn_err_1", controller.state.value.currentTrack?.id)

            // Simulate 3 consecutive permanent-like CDN errors across tracks 1 -> 2 -> 3
            fakePlayer.emitError("HTTP 404 已失效")
            advanceUntilIdle()
            assertEquals("cdn_err_2", controller.state.value.currentTrack?.id)
            assertTrue(controller.state.value.isBuffering)

            fakePlayer.emitError("HTTP 404 已失效")
            advanceUntilIdle()
            assertEquals("cdn_err_3", controller.state.value.currentTrack?.id)
            assertTrue(controller.state.value.isBuffering)

            fakePlayer.emitError("HTTP 404 已失效")
            advanceUntilIdle()

            // 3rd consecutive error MUST trip circuit breaker instead of advancing to track 4
            assertEquals("cdn_err_3", controller.state.value.currentTrack?.id)
            assertFalse(controller.state.value.isPlaying)
            assertFalse(controller.state.value.isBuffering)
            assertTrue(controller.state.value.isErrorNotice)
            assertEquals(PlaybackController.CIRCUIT_BREAKER_TRIPPED_NOTICE, controller.state.value.statusNotice)
            assertFalse("Track 4 must never be loaded after breaker trips", resolveCalls.contains("cdn_err_4"))
        } finally {
            controller.release()
        }
    }

    // --- BW-009 [P0] ---

    @Test
    fun bw009AfterCurrentTrackDisarmsOnEndOfMediaItemAndSyncsOnLateAttach() = runTest {
        val tracks = listOf(track("sleep_1"), track("sleep_2"))
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(trackId, "https://cdn.example/$trackId.m4s", qualityLabel = "192K")

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }
        val pauseAtEndDispatches = mutableListOf<Boolean>()
        val fakePlayer = AsyncBufferingPlayer(readyOnPrepare = true)
        // Arm BEFORE attachPlayer to test late service connection sync
        val controller = createController(gateway, player = null, pauseAtEndLog = pauseAtEndDispatches)
        try {
            controller.setSleepTimer(SleepTimerOption.AFTER_CURRENT_TRACK)
            assertTrue("No dispatch before controller connects", pauseAtEndDispatches.isEmpty())

            // Late attachPlayer MUST sync SET_PAUSE_AT_END(true)
            controller.attachPlayer(fakePlayer.player)
            assertEquals(listOf(true), pauseAtEndDispatches)

            controller.playQueue(tracks, startIndex = 0)
            runCurrent()
            assertTrue(controller.state.value.isPlaying)

            // Media3 pauses at end of item via onPlayWhenReadyChanged(false, END_OF_MEDIA_ITEM)
            fakePlayer.emitEndOfMediaItemPause()
            assertFalse(controller.state.value.isPlaying)
            assertEquals(SleepTimerOption.OFF, controller.sleepTimerState.value.option)
            assertEquals(SleepTimerOption.OFF, controller.state.value.sleepTimer.option)
            assertEquals(PlaybackController.SLEEP_TIMER_AFTER_TRACK_NOTICE, controller.state.value.statusNotice)
            assertEquals(
                "Must dispatch SET_PAUSE_AT_END(false) after end-of-item stop",
                listOf(true, false),
                pauseAtEndDispatches,
            )
        } finally {
            controller.release()
        }
    }

    // --- BW-010 [P0] ---

    @Test
    fun bw010BackupImportSettingsAndPlayCountRouteThroughMutationQueue() = runTest {
        val initialTrack = track("old_1")
        val restoredTrack = track("restored_1")
        val restoredPlaylist = PlaylistItem(id = "pl_restored", name = "恢复歌单", trackIds = emptyList())
        var tracksState = mutableListOf(initialTrack)
        var playlistsState = mutableListOf<PlaylistItem>()
        var settingsState = SettingsViewData()

        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun loadLibrary(): LibrarySnapshot = LibrarySnapshot(
                tracks = tracksState.toList(),
                playlists = playlistsState.toList(),
                settings = settingsState,
                cacheStats = CacheStatsData(),
            )

            override suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot {
                tracksState = mutableListOf(restoredTrack)
                playlistsState = mutableListOf(restoredPlaylist)
                settingsState = SettingsViewData(enableHiRes = true, autoCache = true, maxCacheMB = 500L)
                return loadLibrary()
            }

            override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem {
                val idx = tracksState.indexOfFirst { it.id == trackId }
                require(idx >= 0) { "Track not found: $trackId" }
                val updated = tracksState[idx].copy(
                    favorite = patch.favorite ?: tracksState[idx].favorite,
                    playCount = tracksState[idx].playCount + if (patch.incrementPlayCount) 1 else 0,
                )
                tracksState[idx] = updated
                return updated
            }

            override suspend fun updatePlaylist(
                playlistId: String,
                name: String?,
                trackIds: List<String>?,
                defaultPlayMode: String?,
                updateDefaultPlayMode: Boolean,
            ): PlaylistItem {
                val idx = playlistsState.indexOfFirst { it.id == playlistId }
                require(idx >= 0) { "Playlist not found: $playlistId" }
                val updated = playlistsState[idx].copy(trackIds = trackIds ?: playlistsState[idx].trackIds)
                playlistsState[idx] = updated
                return updated
            }

            override suspend fun patchSettings(patch: SettingsPatch): SettingsViewData {
                settingsState = settingsState.copy(
                    enableHiRes = patch.enableHiRes ?: settingsState.enableHiRes,
                    autoCache = patch.autoCache ?: settingsState.autoCache,
                    maxCacheMB = patch.maxCacheMB ?: settingsState.maxCacheMB,
                )
                return settingsState
            }
        }

        val queue = LibraryMutationQueue(gateway)
        queue.prime(gateway.loadLibrary())
        val v0 = queue.mutationVersion

        // 1. Backup import inside LibraryMutationQueue updates cached snapshot & bumps version
        val imported = queue.importSanitizedLibraryJson("""{"version":1,"tracks":[],"playlists":[]}""")
        assertTrue(queue.mutationVersion > v0)
        assertEquals(listOf("restored_1"), imported.tracks.map { it.id })

        // 2. Immediate mutations on restored track & playlist succeed without "not found" tear
        val favUpdated = queue.toggleFavorite("restored_1")
        assertTrue(favUpdated.favorite)
        val plUpdated = queue.addTrackToPlaylist("pl_restored", "restored_1")
        assertEquals(listOf("restored_1"), plUpdated.playlist.trackIds)

        // 3. Settings writes & playCount sync stay authoritative inside cachedSnapshot
        val patchedSettings = queue.patchSettings(SettingsPatch(enableHiRes = false, autoCache = false, maxCacheMB = 300L))
        assertFalse(patchedSettings.enableHiRes)
        assertEquals(300L, queue.cachedSnapshot()?.settings?.maxCacheMB)

        queue.applyExternalTrackUpdate(favUpdated.copy(playCount = 5L))
        assertEquals(5L, queue.cachedSnapshot()?.tracks?.single()?.playCount)
    }

    // --- BW-012 [P0] ---

    @Test
    fun bw012DynamicLruCacheEvictorExitsCleanlyWhenRemoveSpanIsSilentAndHandlesExtremeTimestamps() {
        val evictor = DynamicLruCacheEvictor(initialMaxBytes = 100L)
        var removeSpanCalls = 0
        val silentCache = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "removeSpan" -> {
                    removeSpanCalls++
                    // Deliberately do NOT invoke evictor.onSpanRemoved(...) to simulate stuck span
                    Unit
                }
                else -> error("Unexpected Cache call: ${method.name}")
            }
        } as Cache

        // Extreme timestamps (Long.MIN_VALUE vs Long.MAX_VALUE) must not overflow comparator
        val oldest = CacheSpan("k_min", 0L, 80L, Long.MIN_VALUE, File("a"))
        val newest = CacheSpan("k_max", 0L, 80L, Long.MAX_VALUE, File("b"))

        evictor.onSpanAdded(silentCache, newest)
        evictor.onSpanAdded(silentCache, oldest)
        evictor.enforceLimit(silentCache)

        assertTrue("removeSpan must have been attempted", removeSpanCalls >= 1)
        assertTrue("evictCache must exit bounded instead of spinning forever", removeSpanCalls <= 4)
    }

    // --- BW-040 [P1] ---

    @Test
    fun bw040ResumptionFailsWithUnsupportedOperationExceptionAndUsesRelativeTrimCoordinates() = runTest {
        // 1. Unresumable playback returns a failed ListenableFuture with UnsupportedOperationException
        val executor = MoreExecutors.newDirectExecutorService()
        val future = BiliWavePlaybackService.submitPlaybackResumption(executor) { null }
        try {
            future.get()
            fail("Expected ExecutionException wrapping UnsupportedOperationException")
        } catch (err: ExecutionException) {
            assertTrue(
                "Cause must be UnsupportedOperationException, got ${err.cause}",
                err.cause is UnsupportedOperationException,
            )
        }

        // 2. buildResumptionMediaItems converts absolute progress into ClippingConfiguration-relative ms
        val trimmedTrack = track("tr_trim_resume", duration = 300L, trimStart = 30.0, trimEnd = 240.0)
        val storage = InMemoryStorage(
            PersistedPlaybackSnapshot(
                queueIds = listOf("preview_BV1SKIP_1", trimmedTrack.id),
                currentIndex = 1,
            ),
        )
        val controller = createController(demoBase(), storage = storage)
        try {
            val resumed = controller.buildResumptionMediaItems(listOf(trimmedTrack)) { 90_000L }
            assertNotNull(resumed)
            assertEquals(1, resumed!!.mediaItems.size)
            assertEquals(0, resumed.startIndex)
            assertEquals(
                "Absolute 90s with 30s trimStart must map to 60s relative player position",
                60_000L,
                resumed.startPositionMs,
            )
        } finally {
            controller.release()
        }
    }

    // --- BW-041 [P1] ---

    @Test
    fun bw041RealTimePositionSnapshotAndNaturalAutoTransitionEmitTrackCompleted() = runTest {
        val p1 = track("col_1", bvid = "BV1COL41", cid = 1L, page = 1, duration = 200L)
        val p2 = track("col_2", bvid = "BV1COL41", cid = 2L, page = 2, duration = 200L)
        val p3 = track("col_3", bvid = "BV1COL41", cid = 3L, page = 3, duration = 200L)
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(trackId, "https://cdn.example/$trackId.m4s", qualityLabel = "192K")

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }
        val fakePlayer = AsyncBufferingPlayer(readyOnPrepare = true)
        val controller = createController(gateway, player = fakePlayer)
        val completedTracks = mutableListOf<TrackItem>()
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.trackCompleted.collect { completedTracks += it }
        }
        try {
            controller.playQueue(listOf(p1, p2, p3), startIndex = 0)
            runCurrent()

            // Real-time seek to 85s immediately reflected in lastPositionForTrack
            controller.seekTo(85_000L)
            assertEquals(85_000L, controller.lastPositionForTrack(p1.id)?.positionMs)

            // Manual switch to p2 preserves p1's pre-switch position and does NOT emit trackCompleted
            fakePlayer.index = 1
            controller.handleMediaItemTransition(p2.id, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
            runCurrent()
            assertEquals(85_000L, controller.lastPositionForTrack(p1.id)?.positionMs)
            assertTrue("Manual seek transition must NOT emit trackCompleted", completedTracks.isEmpty())

            // Natural auto-transition p2 -> p3 emits p2 on trackCompleted
            fakePlayer.index = 2
            controller.handleMediaItemTransition(p3.id, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            runCurrent()
            assertEquals(listOf(p2.id), completedTracks.map { it.id })
            assertEquals(p2.id, controller.lastNaturallyCompletedTrackId)

            // REPEAT_ONE (`single`) mode repeat transition must NOT emit trackCompleted
            controller.setPlayMode(PlayMode.REPEAT_ONE)
            controller.handleMediaItemTransition(p3.id, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            runCurrent()
            assertEquals(listOf(p2.id), completedTracks.map { it.id })
        } finally {
            collectJob.cancel()
            controller.release()
        }
    }

    // --- BW-045 [P1] ---

    @Test
    fun bw045PlaylistReorderCoordinatorDebounces300msAndDiscardsStaleResponses() = runTest {
        val base = PlaylistItem(id = "pl_1", name = "排序歌单", trackIds = listOf("a", "b", "c", "d"))
        val commits = mutableListOf<List<String>>()
        val applied = mutableListOf<List<String>>()
        val firstCommitGate = CompletableDeferred<Unit>()
        var callNum = 0

        val coordinator = BiliWaveViewModel.PlaylistReorderCoordinator(
            scope = this,
            commitOrder = { playlistId, ids ->
                commits += ids
                val n = ++callNum
                if (n == 1) firstCommitGate.await()
                PlaylistItem(id = playlistId, name = "排序歌单", trackIds = ids)
            },
            debounceMs = 300L,
        )

        // 1. Rapid burst within 100ms collapses into ONE commit after 300ms
        coordinator.submit("pl_1", base, listOf("b", "a", "c", "d"), { applied += it.trackIds }, { _, _ -> fail() })
        advanceTimeBy(100L)
        coordinator.submit("pl_1", base, listOf("b", "c", "a", "d"), { applied += it.trackIds }, { _, _ -> fail() })
        advanceTimeBy(100L)
        coordinator.submit("pl_1", base, listOf("b", "c", "d", "a"), { applied += it.trackIds }, { _, _ -> fail() })
        advanceTimeBy(299L)
        assertTrue("Must not commit before 300ms quiet period", commits.isEmpty())

        // At 300ms after last step, commit #1 launches with ["b","c","d","a"] and suspends on gate
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(listOf("b", "c", "d", "a")), commits)

        // 2. While commit #1 is in flight, user starts another drag -> commit #2 completes with ["d","c","b","a"]
        coordinator.submit("pl_1", base, listOf("d", "c", "b", "a"), { applied += it.trackIds }, { _, _ -> fail() })
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(listOf(listOf("d", "c", "b", "a")), applied)

        // 3. Stale commit #1 now finishes -> MUST be discarded so order never snaps back!
        firstCommitGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(listOf("d", "c", "b", "a")), applied)
    }

    // --- BW-046 [P1] ---

    @Test
    fun bw046PersistedQueueSnapshotCentersAroundCurrentIndexUpTo1000() = runTest {
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(trackId, "https://cdn.example/$trackId.m4s", qualityLabel = "192K")

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }
        val storage = InMemoryStorage()

        // 1. 350 tracks (> old 200 cap) playing index 280 -> all 350 persisted and index 280 restored accurately
        val tracks350 = (0 until 350).map { i -> track("q_$i") }
        val ctrl1 = createController(gateway, storage = storage)
        try {
            ctrl1.playQueue(tracks350, startIndex = 280)
            advanceUntilIdle()
            assertEquals(350, storage.snapshot?.queueIds?.size)
            assertEquals(280, storage.snapshot?.currentIndex)
            assertEquals("q_280", storage.snapshot?.queueIds?.get(280))
        } finally {
            ctrl1.release()
        }

        // 2. 1500 tracks (> 1000 cap) playing index 1200 -> centered 1000-track window containing index 1200
        val tracks1500 = (0 until 1500).map { i -> track("big_$i") }
        val ctrl2 = createController(gateway, storage = storage)
        try {
            ctrl2.playQueue(tracks1500, startIndex = 1200)
            advanceUntilIdle()
            val snap = storage.snapshot!!
            assertEquals(1_000, snap.queueIds.size)
            assertEquals("big_1200", snap.queueIds[snap.currentIndex])
            assertEquals(snap.queueIds.toSet(), snap.originalQueueIds.toSet())
        } finally {
            ctrl2.release()
        }

        // 3. Cold restore lands cleanly on big_1200
        val ctrl3 = createController(gateway, storage = storage)
        try {
            assertTrue(ctrl3.restorePersistedQueueIfEmpty(tracks1500))
            assertEquals("big_1200", ctrl3.state.value.currentTrack?.id)
        } finally {
            ctrl3.release()
        }
    }

    // --- BW-047 [P1] ---

    @Test
    fun bw047TrimEditOnPromotedPreviewReplacesPreviewMediaItemWithFormalTrack() = runTest {
        val preview = DiscoverItem(bvid = "BV1TRIM47", cid = 77L, title = "Preview", artist = "UP").toPreviewTrackItem()
        val formal = track("tr_formal_47", bvid = "BV1TRIM47", cid = 77L, duration = 200L)
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolvePreviewAudioStream(bvid: String, cid: Long, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(preview.id, "https://cdn.example/preview.m4s", qualityLabel = "192K")

            override suspend fun getPreviewLyrics(bvid: String, cid: Long, title: String, artist: String): LyricDocument =
                LyricDocument(preview.id)

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }
        val fakePlayer = AsyncBufferingPlayer(readyOnPrepare = true)
        val controller = createController(gateway, player = fakePlayer)
        try {
            controller.playQueue(listOf(preview), startIndex = 0)
            runCurrent()
            assertEquals(preview.id, fakePlayer.current?.mediaId)

            controller.promotePreviewTrack(preview.id, formal)
            assertEquals(formal.id, controller.state.value.currentTrack?.id)

            // Edit trim on promoted preview -> MediaItem MUST be replaced with canonical formal mediaId
            controller.onTrackUpdated(formal.copy(trimStart = 10.0, trimEnd = 90.0))
            assertEquals(formal.id, fakePlayer.current?.mediaId)

            // Subsequent player progress events MUST still be accepted (progress bar never freezes)
            fakePlayer.emitDiscontinuity(15_000L)
            assertEquals(25_000L, controller.progressState.value.currentPositionMs)
        } finally {
            controller.release()
        }
    }

    // --- BW-048 [P1] ---

    @Test
    fun bw048RestoreQueueSnapshotPreservesShuffleAndRetryOrPlayQueueIndexResetsBreaker() = runTest {
        val tracks = (1..5).map { track("shuf_$it") }
        var shouldFailResolve = false
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
                if (shouldFailResolve) throw BiliWaveCoreException("请求错误 (-404)")
                return ResolvedStream(trackId, "https://cdn.example/$trackId.m4s", qualityLabel = "192K")
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }
        val controller = createController(gateway)
        StreamResolutionRegistry.clear()
        try {
            controller.playQueue(tracks, startIndex = 0, playModeOverride = PlayMode.LIST_LOOP)
            advanceUntilIdle()
            controller.setPlayMode(PlayMode.SHUFFLE, random = Random(99))
            controller.playQueueIndex(2)
            advanceUntilIdle()

            val savedQueue = controller.state.value.queue
            val savedOrder = savedQueue.items.map { it.id }
            val savedOriginal = savedQueue.originalItems.map { it.id }
            assertEquals(2, savedQueue.currentIndex)

            // Clear queue then restore verbatim via restoreQueueSnapshot
            controller.clearQueue()
            assertTrue(controller.state.value.queue.isEmpty())

            controller.restoreQueueSnapshot(
                queue = savedQueue,
                modeOverride = QueueModeOverride.PlaylistDefault("pl_x"),
                initialPositionMs = 25_000L,
                autoPlay = false,
            )
            advanceUntilIdle()

            val restored = controller.state.value.queue
            assertEquals("Shuffle items must not be re-shuffled on Undo Clear", savedOrder, restored.items.map { it.id })
            assertEquals("Canonical originalItems must survive Undo Clear", savedOriginal, restored.originalItems.map { it.id })
            assertEquals(2, restored.currentIndex)
            assertEquals(PlayMode.SHUFFLE, restored.playMode)
            assertEquals(QueueModeOverride.PlaylistDefault("pl_x"), controller.currentModeOverride)

            // Trip circuit breaker with 3 consecutive permanent failures (clear cached URLs first)
            StreamResolutionRegistry.clear()
            shouldFailResolve = true
            controller.playQueue(tracks, startIndex = 0, playModeOverride = PlayMode.LIST_LOOP)
            advanceUntilIdle()
            assertEquals(PlaybackController.CIRCUIT_BREAKER_TRIPPED_NOTICE, controller.state.value.statusNotice)

            // retryCurrentTrack resets breaker: recovery succeeds cleanly
            val beforeRetryId = controller.state.value.currentTrack?.id
            shouldFailResolve = false
            controller.retryCurrentTrack(forceRefresh = true)
            advanceUntilIdle()
            assertEquals(beforeRetryId, controller.state.value.currentTrack?.id)
            assertTrue(controller.state.value.isPlaying)
            assertFalse(controller.state.value.isErrorNotice)

            // Trip again and verify user-initiated playQueueIndex also resets breaker
            StreamResolutionRegistry.clear()
            shouldFailResolve = true
            controller.playQueue(tracks, startIndex = 0, playModeOverride = PlayMode.LIST_LOOP)
            advanceUntilIdle()
            assertEquals(PlaybackController.CIRCUIT_BREAKER_TRIPPED_NOTICE, controller.state.value.statusNotice)

            shouldFailResolve = false
            controller.playQueueIndex(4)
            advanceUntilIdle()
            assertEquals("shuf_5", controller.state.value.currentTrack?.id)
            assertTrue(controller.state.value.isPlaying)
            assertFalse(controller.state.value.isErrorNotice)
        } finally {
            StreamResolutionRegistry.clear()
            controller.release()
        }
    }

    // --- BW-078 [P2] ---

    @Test
    fun bw078FavoriteSequenceGuardIgnoresStaleResponsesAndFailures() = runTest {
        val baseTrack = track("fav_1")
        val firstPatchGate = CompletableDeferred<Unit>()
        var patchCalls = 0
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun loadLibrary(): LibrarySnapshot = LibrarySnapshot(
                tracks = listOf(baseTrack),
                playlists = emptyList(),
                settings = SettingsViewData(),
                cacheStats = CacheStatsData(),
            )

            override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem {
                val n = ++patchCalls
                if (n == 1) {
                    firstPatchGate.await()
                    throw IllegalStateException("stale write failed")
                }
                return baseTrack.copy(favorite = patch.favorite ?: baseTrack.favorite)
            }
        }
        val mutations = LibraryMutationQueue(gateway)
        mutations.prime(gateway.loadLibrary())
        val coordinator = BiliWaveViewModel.TrackFavoriteCoordinator(mutations)

        val seq1 = coordinator.nextSequence(baseTrack.id)
        val firstAttempt = async { coordinator.commit(baseTrack.id, true, seq1) }
        runCurrent()

        // User rapidly taps again (seq2 -> false) before seq1 finishes
        val seq2 = coordinator.nextSequence(baseTrack.id)
        val secondAttempt = async { coordinator.commit(baseTrack.id, false, seq2) }

        // Release seq1 (which fails!) -> must return Stale so seq2 is never rolled back
        firstPatchGate.complete(Unit)
        assertEquals(BiliWaveViewModel.TrackFavoriteCoordinator.Outcome.Stale, firstAttempt.await())
        val secondOutcome = secondAttempt.await()
        assertTrue(secondOutcome is BiliWaveViewModel.TrackFavoriteCoordinator.Outcome.Applied)
        assertFalse((secondOutcome as BiliWaveViewModel.TrackFavoriteCoordinator.Outcome.Applied).track.favorite)
    }

    // --- BW-085 [P2] ---

    @Test
    fun bw085CandidateLookupCoversCidZeroAndInvalidShareTextIsDetected() {
        val tracks = listOf(
            track("tr_real", bvid = "BV1MATCH01", cid = 555L),
            track("tr_chap", bvid = "BV1CHAP02", cid = 888L).copy(isChapter = true),
        )
        val exactMatch = ResolvedBiliCandidate(bvid = "BV1MATCH01", cid = 555L, page = 1, title = "P1", artist = "UP")
        val cidZeroMatch = ResolvedBiliCandidate(bvid = "BV1MATCH01", cid = 0L, page = 1, title = "P1", artist = "UP")
        val differentCid = ResolvedBiliCandidate(bvid = "BV1MATCH01", cid = 999L, page = 2, title = "P2", artist = "UP")
        val chapterOnly = ResolvedBiliCandidate(bvid = "BV1CHAP02", cid = 888L, page = 1, title = "Orig", artist = "UP")

        assertTrue(BiliWaveViewModel.isCandidateInLibrary(exactMatch, tracks))
        assertTrue("cid == 0L candidate must match existing track by bvid", BiliWaveViewModel.isCandidateInLibrary(cidZeroMatch, tracks))
        assertFalse(BiliWaveViewModel.isCandidateInLibrary(differentCid, tracks))
        assertFalse("Derived chapter slice must not block importing original video", BiliWaveViewModel.isCandidateInLibrary(chapterOnly, tracks))

        val missing = BiliWaveViewModel.findMissingCandidateIndices(
            listOf(exactMatch, cidZeroMatch, differentCid, chapterOnly),
            tracks,
        )
        assertEquals(listOf(2, 3), missing)

        // Incoming share text classification
        assertEquals(BiliWaveViewModel.IncomingShareResolution.Blank, BiliWaveViewModel.resolveIncomingShareText("   "))
        assertEquals(
            BiliWaveViewModel.IncomingShareResolution.Invalid,
            BiliWaveViewModel.resolveIncomingShareText("这是一段不含任何B站链接的普通分享文本"),
        )
        val valid = BiliWaveViewModel.resolveIncomingShareText("推荐好歌 https://www.bilibili.com/video/BV1xx411c7mD")
        assertTrue(valid is BiliWaveViewModel.IncomingShareResolution.Valid)
    }

    // --- BW-105 [P3] ---

    @Test
    fun bw105TransientResolveRetriesTwiceAndLyricOffsetErrorSurfacesWithoutTrippingPlaybackError() = runTest {
        val t = track("tr_retry_2")
        var attempts = 0
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
                attempts++
                if (attempts <= 2) {
                    throw BiliWaveCoreException("网络波动，请稍后重试")
                }
                return ResolvedStream(trackId, "https://cdn.example/recovered.m4s", qualityLabel = "Hi-Res")
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)

            override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem {
                if (patch.lyricOffset != null) {
                    throw IllegalStateException("磁盘已满")
                }
                return t
            }
        }

        val controller = createController(gateway)
        val opErrors = mutableListOf<String>()
        val errJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.operationErrors.collect { opErrors += it }
        }
        try {
            // Initial resolve fails (attempt 1) -> retry 1 fails (attempt 2) -> retry 2 succeeds (attempt 3)!
            controller.playQueue(listOf(t), startIndex = 0)
            advanceUntilIdle()

            assertEquals("Initial resolve + 2 retries = 3 total attempts", 3, attempts)
            assertTrue(controller.state.value.isPlaying)
            assertFalse(controller.state.value.isErrorNotice)
            assertEquals("Hi-Res", controller.state.value.qualityLabel)

            // adjustLyricOffset persistence failure emits on operationErrors without setting playback isErrorNotice
            controller.adjustLyricOffset(0.5)
            advanceTimeBy(350L)
            runCurrent()
            assertEquals(1, opErrors.size)
            assertTrue(opErrors.single().contains("保存歌词偏移失败"))
            assertFalse("Lyric offset error must not flip playback isErrorNotice", controller.state.value.isErrorNotice)
        } finally {
            errJob.cancel()
            controller.release()
        }
    }
}
