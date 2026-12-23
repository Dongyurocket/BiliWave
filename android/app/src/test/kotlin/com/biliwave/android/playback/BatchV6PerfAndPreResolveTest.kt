package com.biliwave.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import com.biliwave.android.BiliWaveApplication
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * Batch V6 performance engineering unit tests covering:
 * - Audio-tuned `DefaultLoadControl` buffer durations (15s/45s/600ms/1500ms)
 * - Coil 20% memory cache quota & lockscreen WebP bucket URL normalization
 * - Lazy `RoutingDataSource` creation, shared HTTP/2 OkHttp pool, and single-key incremental cache check
 * - Next-track silent pre-resolve selection policy & 3s steady-playback lifecycle
 * - On-demand `setHighPrecisionProgress` (100ms vs 500ms, suspended when paused)
 * - Event-driven `CompletableDeferred` MediaController connection (zero polling)
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class BatchV6PerfAndPreResolveTest {

    private fun track(id: String, localPath: String? = null, duration: Long = 180L): TrackItem = TrackItem(
        id = id,
        bvid = "BV1${id.uppercase()}",
        cid = 100L,
        title = "Track $id",
        artist = "UP",
        duration = duration,
        localPath = localPath,
        quality = "Hi-Res",
    )

    private class FakeTimelinePlayer {
        val items = mutableListOf<MediaItem>()
        var index = 0
        var position = 0L
        var duration = 180_000L
        var playing = false
        var state = Player.STATE_READY
        var repeatMode = Player.REPEAT_MODE_ALL
        lateinit var listener: Player.Listener

        val current: MediaItem?
            get() = items.getOrNull(index)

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
                "isPlaying", "getPlayWhenReady" -> playing
                "play", "pause" -> {
                    playing = method.name == "play"
                    listener.onIsPlayingChanged(playing)
                }
                "prepare" -> {
                    state = Player.STATE_READY
                    listener.onPlaybackStateChanged(state)
                }
                "setMediaItems" -> {
                    items.clear()
                    items.addAll(args[0] as List<MediaItem>)
                    index = args[1] as Int
                    position = args[2] as Long
                }
                "replaceMediaItem" -> items[args[0] as Int] = args[1] as MediaItem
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
                }
                else -> error("Unexpected Player method: ${method.name}")
            }
        } as Player
    }

    private class RecordingGateway(
        private val tracks: List<TrackItem>,
        private val expiresAtEpochSecProvider: () -> Long = { 0L },
    ) : BiliWaveCoreGateway by LocalDemoCoreGateway(
        AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        ),
        seedDemoTracksIfEmpty = false,
    ) {
        val resolvedTrackIds = mutableListOf<String>()

        override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
            resolvedTrackIds += trackId
            return ResolvedStream(
                trackId = trackId,
                url = "https://upos-sz-mirrorcos.bilivideo.com/$trackId.m4s",
                qualityLabel = tracks.firstOrNull { it.id == trackId }?.quality ?: "Hi-Res",
                expiresAtEpochSec = expiresAtEpochSecProvider(),
            )
        }

        override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
            LyricDocument(
                trackId = trackId,
                lines = listOf(
                    LyricLineItem(0.0, "L0"),
                    LyricLineItem(0.2, "L1"),
                    LyricLineItem(0.4, "L2"),
                ),
            )

        override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem =
            tracks.firstOrNull { it.id == trackId } ?: TrackItem(id = trackId, title = trackId)
    }

    private fun TestScope.newController(
        gateway: BiliWaveCoreGateway,
        timeline: FakeTimelinePlayer? = null,
    ): PlaybackController = PlaybackController(
        appContext = null,
        gateway = gateway,
        dispatcher = StandardTestDispatcher(testScheduler),
        connectServiceOnDemand = false,
        stateStorage = null,
        nanoTime = { testScheduler.currentTime * 1_000_000L },
        mediaUri = { null },
    ).also { ctrl ->
        if (timeline != null) ctrl.attachPlayer(timeline.player)
    }

    // 1. Audio-tuned DefaultLoadControl buffer parameters & behavioral start thresholds.
    @Test
    fun audioLoadControlUses600msStartAnd1500msRebufferThresholds() {
        assertEquals(15_000, BiliWavePlaybackService.AUDIO_MIN_BUFFER_MS)
        assertEquals(45_000, BiliWavePlaybackService.AUDIO_MAX_BUFFER_MS)
        assertEquals(600, BiliWavePlaybackService.AUDIO_BUFFER_FOR_PLAYBACK_MS)
        assertEquals(1_500, BiliWavePlaybackService.AUDIO_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)

        val loadControl = BiliWavePlaybackService.createAudioLoadControl()
        loadControl.onPrepared(PlayerId.UNSET)

        fun readLongField(name: String): Long {
            val field = DefaultLoadControl::class.java.getDeclaredField(name)
            field.isAccessible = true
            return field.getLong(loadControl)
        }
        assertEquals(15_000_000L, readLongField("minBufferUs"))
        assertEquals(45_000_000L, readLongField("maxBufferUs"))
        assertEquals(600_000L, readLongField("bufferForPlaybackUs"))
        assertEquals(1_500_000L, readLongField("bufferForPlaybackAfterRebufferUs"))

        fun params(bufferedUs: Long, rebuffering: Boolean) = LoadControl.Parameters(
            PlayerId.UNSET,
            Timeline.EMPTY,
            MediaSource.MediaPeriodId("audio"),
            0L,
            bufferedUs,
            1.0f,
            true,
            rebuffering,
            C.TIME_UNSET,
        )

        assertFalse(loadControl.shouldStartPlayback(params(bufferedUs = 599_000L, rebuffering = false)))
        assertTrue(loadControl.shouldStartPlayback(params(bufferedUs = 600_000L, rebuffering = false)))
        assertFalse(loadControl.shouldStartPlayback(params(bufferedUs = 1_499_000L, rebuffering = true)))
        assertTrue(loadControl.shouldStartPlayback(params(bufferedUs = 1_500_000L, rebuffering = true)))
    }

    // 2. Coil 20% memory quota & lockscreen 512px -> 640px WebP bucket URL normalization.
    @Test
    fun coilMemoryQuotaAndLockscreenArtworkNormalizationMatchBatchV6Spec() {
        assertEquals(0.20, BiliWaveApplication.COIL_MEMORY_CACHE_PERCENT, 0.0001)
        assertEquals(512, BiliWavePlaybackService.CoilMediaBitmapLoader.LOCKSCREEN_ARTWORK_SIZE_PX)
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/cover.jpg@640w_640h_1c.webp",
            BiliWavePlaybackService.CoilMediaBitmapLoader.normalizeLockscreenArtworkUrl(
                "http://i0.hdslb.com/bfs/archive/cover.jpg",
            ),
        )
        assertEquals(
            "https://i1.hdslb.com/bfs/archive/cover.png@640w_640h_1c.webp",
            BiliWavePlaybackService.CoilMediaBitmapLoader.normalizeLockscreenArtworkUrl(
                "//i1.hdslb.com/bfs/archive/cover.png",
            ),
        )
        assertEquals(
            "https://cdn.example.com/custom.jpg",
            BiliWavePlaybackService.CoilMediaBitmapLoader.normalizeLockscreenArtworkUrl(
                "https://cdn.example.com/custom.jpg",
            ),
        )
    }

    // 3. Lazy RoutingDataSource creation, shared OkHttp pool config & single-key incremental cache check.
    @Test
    fun routingDataSourceIsLazyAndIncrementalCacheCheckSkipsSeekScans() {
        var localCreated = 0
        var cachedCreated = 0
        var previewCreated = 0

        fun noopDataSource(): DataSource = Proxy.newProxyInstance(
            DataSource::class.java.classLoader,
            arrayOf(DataSource::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "addTransferListener", "close" -> Unit
                "getUri" -> null
                "getResponseHeaders" -> emptyMap<String, List<String>>()
                "read" -> C.RESULT_END_OF_INPUT
                "open" -> 0L
                else -> null
            }
        } as DataSource

        val routing = BiliHttpDataSourceFactory.RoutingDataSource(
            localSourceFactory = { localCreated++; noopDataSource() },
            cachedOnlineSourceFactory = { cachedCreated++; noopDataSource() },
            previewOnlineSourceFactory = { previewCreated++; noopDataSource() },
            isAutoCacheEnabled = { true },
            onClosedAfterOnlineRead = {},
        )
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }
        routing.addTransferListener(listener)

        assertEquals("Local DataSource must not be eagerly created", 0, localCreated)
        assertEquals("Cached DataSource must not be eagerly created", 0, cachedCreated)
        assertEquals("Preview DataSource must not be eagerly created", 0, previewCreated)

        // Single-key incremental cache predicate:
        var diskChecks = 0
        assertFalse(
            "Already-cached key seek must NOT touch disk or trigger full scan",
            BiliHttpDataSourceFactory.shouldRefreshFullCacheStats(
                cacheKey = "bw_track_t1",
                knownFullyCachedKeys = setOf("bw_track_t1"),
                isKeyFullyCachedOnDisk = { diskChecks++; true },
            ),
        )
        assertEquals(0, diskChecks)

        assertFalse(
            "Partial uncached seek must NOT trigger full directory scan",
            BiliHttpDataSourceFactory.shouldRefreshFullCacheStats(
                cacheKey = "bw_track_t2",
                knownFullyCachedKeys = setOf("bw_track_t1"),
                isKeyFullyCachedOnDisk = { diskChecks++; false },
            ),
        )
        assertEquals(1, diskChecks)

        assertTrue(
            "Newly completed cache key MUST trigger stats refresh",
            BiliHttpDataSourceFactory.shouldRefreshFullCacheStats(
                cacheKey = "bw_track_t2",
                knownFullyCachedKeys = setOf("bw_track_t1"),
                isKeyFullyCachedOnDisk = { diskChecks++; true },
            ),
        )
        assertEquals(2, diskChecks)

        assertFalse(
            BiliHttpDataSourceFactory.shouldRefreshFullCacheStats(
                cacheKey = "   ",
                knownFullyCachedKeys = emptySet(),
                isKeyFullyCachedOnDisk = { true },
            ),
        )

        // Shared HTTP/2 OkHttpClient config sanity check
        val sharedClient = BiliHttpDataSourceFactory.sharedStreamingOkHttpClient
        assertEquals(15_000, sharedClient.connectTimeoutMillis)
        assertEquals(20_000, sharedClient.readTimeoutMillis)
        assertTrue(sharedClient.followRedirects)
        assertTrue(sharedClient.followSslRedirects)
    }

    // 4. Next-track pre-resolve candidate selection rules.
    @Test
    fun preResolveSelectionPolicyCoversRepeatOneOrderOnceWrapCacheAndTtl() {
        val t1 = track("v6_p1")
        val t2 = track("v6_p2")
        val t3 = track("v6_p3")
        val local = track("v6_local", localPath = "/sdcard/music/local.flac")

        StreamResolutionRegistry.clear()
        try {
            // Single-track queue -> never pre-resolve
            val singleQueue = PlaybackQueue().withTracks(listOf(t1), startIndex = 0, playMode = PlayMode.LIST_LOOP)
            assertNull(PlaybackController.selectPreResolveCandidate(singleQueue))

            // REPEAT_ONE (`single`) -> never pre-resolve
            val repeatOneQueue = PlaybackQueue().withTracks(listOf(t1, t2), startIndex = 0, playMode = PlayMode.REPEAT_ONE)
            assertNull(PlaybackController.selectPreResolveCandidate(repeatOneQueue))

            // ORDER_ONCE at tail -> never pre-resolve
            val orderOnceTail = PlaybackQueue().withTracks(listOf(t1, t2), startIndex = 1, playMode = PlayMode.ORDER_ONCE)
            assertNull(PlaybackController.selectPreResolveCandidate(orderOnceTail))

            // ORDER_ONCE before tail -> selects next track
            val orderOnceMid = PlaybackQueue().withTracks(listOf(t1, t2, t3), startIndex = 0, playMode = PlayMode.ORDER_ONCE)
            assertEquals("v6_p2", PlaybackController.selectPreResolveCandidate(orderOnceMid)?.id)

            // LIST_LOOP at tail -> wraps around to index 0
            val listLoopTail = PlaybackQueue().withTracks(listOf(t1, t2, t3), startIndex = 2, playMode = PlayMode.LIST_LOOP)
            assertEquals("v6_p1", PlaybackController.selectPreResolveCandidate(listLoopTail)?.id)

            // Local file next -> skip pre-resolve
            val localNextQueue = PlaybackQueue().withTracks(listOf(t1, local), startIndex = 0, playMode = PlayMode.LIST_LOOP)
            assertNull(PlaybackController.selectPreResolveCandidate(localNextQueue))

            // Already cached next -> skip pre-resolve
            val normalQueue = PlaybackQueue().withTracks(listOf(t1, t2), startIndex = 0, playMode = PlayMode.LIST_LOOP)
            assertNull(
                PlaybackController.selectPreResolveCandidate(
                    queue = normalQueue,
                    isTrackCached = { it.id == "v6_p2" },
                ),
            )

            // Already valid in StreamResolutionRegistry (within TTL) -> skip duplicate pre-resolve
            val futureEpochSec = (System.currentTimeMillis() / 1000L) + 2400L
            StreamResolutionRegistry.put(
                "v6_p2",
                ResolvedStream(
                    trackId = "v6_p2",
                    url = "https://cdn.example/v6_p2.m4s",
                    expiresAtEpochSec = futureEpochSec,
                ),
            )
            assertNull(PlaybackController.selectPreResolveCandidate(normalQueue))

            // Expired entry in StreamResolutionRegistry -> eligible again
            val expiredEpochSec = (System.currentTimeMillis() / 1000L) - 10L
            StreamResolutionRegistry.put(
                "v6_p2",
                ResolvedStream(
                    trackId = "v6_p2",
                    url = "https://cdn.example/v6_p2_old.m4s",
                    expiresAtEpochSec = expiredEpochSec,
                ),
            )
            assertEquals("v6_p2", PlaybackController.selectPreResolveCandidate(normalQueue)?.id)

            // Default 40-minute TTL helper
            val stamped = PlaybackController.ensurePreResolveTtl(
                ResolvedStream(trackId = "v6_p2", url = "https://cdn.example/v6_p2.m4s", expiresAtEpochSec = 0L),
                nowEpochSec = 10_000L,
            )
            assertEquals(10_000L + 2_400L, stamped.expiresAtEpochSec)
        } finally {
            StreamResolutionRegistry.clear()
        }
    }

    // 5. End-to-end silent pre-resolve after 3s steady playback + zero-FFI hit on switch + cancel on pause/switch.
    @Test
    fun preResolveFiresAfter3SecondsAndCancelsOnPauseOrFastSwitch() = runTest {
        val t1 = track("v6_live_1")
        val t2 = track("v6_live_2")
        val t3 = track("v6_live_3")
        val tracks = listOf(t1, t2, t3)
        val gateway = RecordingGateway(tracks)
        val timeline = FakeTimelinePlayer()
        val controller = newController(gateway, timeline)

        StreamResolutionRegistry.clear()
        try {
            controller.playQueue(tracks, startIndex = 0, playModeOverride = PlayMode.LIST_LOOP)
            runCurrent()
            assertEquals(listOf("v6_live_1"), gateway.resolvedTrackIds)

            // Pause at 1.5s -> must cancel pre-resolve even after waiting 5s
            advanceTimeBy(1_500L)
            runCurrent()
            controller.togglePlayPause()
            assertFalse(controller.state.value.isPlaying)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals("Paused playback must never pre-resolve", listOf("v6_live_1"), gateway.resolvedTrackIds)

            // Resume playback -> wait 2,999ms (still not fired), then +1ms -> fires pre-resolve for t2
            controller.togglePlayPause()
            runCurrent()
            advanceTimeBy(2_999L)
            runCurrent()
            assertEquals(listOf("v6_live_1"), gateway.resolvedTrackIds)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf("v6_live_1", "v6_live_2"), gateway.resolvedTrackIds)
            val preResolved = StreamResolutionRegistry.getValid("v6_live_2")
            assertNotNull("Pre-resolved stream must be cached in StreamResolutionRegistry", preResolved)
            assertTrue("Pre-resolved stream must carry 40-min TTL", preResolved!!.expiresAtEpochSec > 0L)

            // Switching to t2 hits StreamResolutionRegistry and skips redundant FFI resolve!
            controller.playQueue(tracks, startIndex = 1, playModeOverride = PlayMode.LIST_LOOP)
            runCurrent()
            assertEquals(
                "Switching to pre-resolved track must reuse cached URL with zero extra FFI call",
                listOf("v6_live_1", "v6_live_2"),
                gateway.resolvedTrackIds,
            )

            // Fast switch to t3 before 3s cancels t3 pre-resolve and arms wrap-around t1 check
            advanceTimeBy(1_000L)
            runCurrent()
            controller.playQueue(tracks, startIndex = 2, playModeOverride = PlayMode.LIST_LOOP)
            runCurrent()
            assertEquals(listOf("v6_live_1", "v6_live_2", "v6_live_3"), gateway.resolvedTrackIds)
        } finally {
            controller.release()
            StreamResolutionRegistry.clear()
        }
    }

    // 6. On-demand 100ms lyric progress sampling vs 500ms default, zero wakeups when paused.
    @Test
    fun highPrecisionProgressToggles100msAnd500msAndSuspendsWhenPaused() = runTest {
        val t1 = track("v6_hp_1", duration = 120L)
        val gateway = RecordingGateway(listOf(t1))
        val timeline = FakeTimelinePlayer()
        val controller = newController(gateway, timeline)

        try {
            assertFalse(controller.isHighPrecisionProgressEnabled)
            assertEquals(500L, controller.currentProgressPollIntervalMs())

            controller.playQueue(listOf(t1), startIndex = 0)
            runCurrent()

            val positions = mutableListOf<Long>()
            val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.progressState.collect { positions += it.currentPositionMs }
            }
            positions.clear()

            // Enable 100ms high-precision mode (full-screen player expanded)
            controller.setHighPrecisionProgress(true)
            runCurrent()
            assertTrue(controller.isHighPrecisionProgressEnabled)
            assertEquals(100L, controller.currentProgressPollIntervalMs())
            positions.clear()

            for (step in 1..4) {
                timeline.position = step * 100L
                advanceTimeBy(100L)
                runCurrent()
            }
            assertEquals(
                "High-precision 100ms loop must emit every 100ms while playing",
                listOf(100L, 200L, 300L, 400L),
                positions,
            )

            // Collapse full-screen player -> revert to 500ms power-saving cadence
            controller.setHighPrecisionProgress(false)
            assertFalse(controller.isHighPrecisionProgressEnabled)
            assertEquals(500L, controller.currentProgressPollIntervalMs())
            // Let the in-flight 100ms sleep finish and transition into the 500ms sleep window
            advanceTimeBy(100L)
            runCurrent()
            positions.clear()

            timeline.position = 700L
            advanceTimeBy(200L)
            runCurrent()
            assertTrue("At 500ms cadence, 200ms elapsed should not yet trigger a tick", positions.isEmpty())
            advanceTimeBy(300L)
            runCurrent()
            assertEquals(listOf(700L), positions)

            // Pause while high-precision is ON -> progress loop must stay fully suspended (0 wakeups)
            controller.setHighPrecisionProgress(true)
            controller.togglePlayPause()
            runCurrent()
            positions.clear()
            timeline.position = 9_999L
            advanceTimeBy(5_000L)
            runCurrent()
            assertTrue("Paused state must emit ZERO progress ticks even with highPrecision=true", positions.isEmpty())

            collectJob.cancel()
        } finally {
            controller.release()
        }
    }

    // 7. Event-driven CompletableDeferred connection resolves immediately on attachPlayer without polling.
    @Test
    fun eventDrivenConnectionCompletesImmediatelyOnAttachWithoutPolling() = runTest {
        val gateway = RecordingGateway(emptyList())
        val timeline = FakeTimelinePlayer()
        val controller = newController(gateway, timeline = null)

        try {
            val waiter = async(StandardTestDispatcher(testScheduler)) {
                controller.awaitConnectedPlayer(timeoutMs = 2_500L, triggerConnect = false)
            }
            runCurrent()
            assertFalse("Waiter must remain suspended before attachPlayer", waiter.isCompleted)

            // Attach at an arbitrary non-100ms timestamp (17ms) to prove zero polling quantization
            advanceTimeBy(17L)
            controller.attachPlayer(timeline.player)
            runCurrent()

            assertTrue("Waiter must resume immediately upon attachPlayer", waiter.isCompleted)
            assertSame(timeline.player, waiter.await())
            assertEquals(17L, testScheduler.currentTime)
        } finally {
            controller.release()
        }
    }
}
