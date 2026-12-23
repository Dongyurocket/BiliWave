package com.biliwave.android.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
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
import java.lang.reflect.Proxy
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackEngineTest {
    private val first = TrackItem("engine_a", duration = 100, trimStart = 2.0, quality = "A")
    private val second = TrackItem("engine_b", duration = 42, quality = "B")
    private val third = TrackItem("engine_c", duration = 80, quality = "C")
    private val tracks = listOf(first, second, third)
    private val preview = first.copy(id = "preview_engine")

    private class Storage(var snapshot: PersistedPlaybackSnapshot? = null) : PlaybackStateStorage {
        override fun save(snapshot: PersistedPlaybackSnapshot) {
            this.snapshot = snapshot
        }
        override fun load() = snapshot
    }

    private val storage = Storage()
    private val resolves = mutableListOf<String>()
    private val counts = mutableListOf<String>()
    private val offsets = mutableListOf<Pair<String, Double>>()
    private var failId: String? = null
    private val demo = LocalDemoCoreGateway(
        AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        ),
        seedDemoTracksIfEmpty = false,
    )
    private val gateway = object : BiliWaveCoreGateway by demo {
        override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
            resolves += trackId
            if (trackId == failId) {
                delay(800)
                error("offline")
            }
            return ResolvedStream(trackId, "test://audio", qualityLabel = tracks.first { it.id == trackId }.quality.orEmpty())
        }

        override suspend fun getLyrics(trackId: String, refresh: Boolean) =
            LyricDocument(trackId, lines = listOf(LyricLineItem(5.0, trackId)))

        override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem {
            if (patch.incrementPlayCount) counts += trackId
            patch.lyricOffset?.let { offsets += trackId to it }
            return tracks.first { it.id == trackId }.copy(lyricOffset = patch.lyricOffset)
        }
    }

    // Keep the old position until the test explicitly delivers a Media3 discontinuity.
    private class Timeline {
        val items = mutableListOf<MediaItem>()
        val commands = mutableListOf<String>()
        var index = 0
        var position = 0L
        var playing = false
        var state = Player.STATE_READY
        lateinit var listener: Player.Listener
        val current get() = items.getOrNull(index)

        fun discontinuity(ms: Long) {
            fun info(pos: Long) = Player.PositionInfo(null, index, current, null, index, pos, pos, -1, -1)
            listener.onPositionDiscontinuity(info(position), info(ms), Player.DISCONTINUITY_REASON_SEEK)
            position = ms
        }

        @Suppress("UNCHECKED_CAST")
        val player = Proxy.newProxyInstance(
            Player::class.java.classLoader, arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "addListener" -> listener = args[0] as Player.Listener
                "removeListener", "release", "setShuffleModeEnabled", "setRepeatMode", "setPlaybackSpeed" -> Unit
                "getCurrentMediaItem" -> current
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "getCurrentMediaItemIndex" -> index
                "getCurrentPosition", "getBufferedPosition" -> position
                "getDuration" -> 0L
                "getPlaybackState" -> state
                "isPlaying", "getPlayWhenReady" -> playing
                "play", "pause" -> {
                    commands += method.name
                    playing = method.name == "play"
                    listener.onIsPlayingChanged(playing)
                }
                "prepare" -> {
                    commands += "prepare"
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
                "removeMediaItem" -> {
                    items.removeAt(args[0] as Int)
                    if (index >= items.size) index = 0
                    listener.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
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
                    if (args.size == 2) index = args[0] as Int
                    commands += "seek:$index:${args.last()}"
                }
                "seekToPrevious" -> discontinuity(0)
                else -> error("Unexpected player command ${method.name}")
            }
        } as Player
    }

    private fun TestScope.controller(timeline: Timeline? = null) = PlaybackController(
        appContext = null,
        gateway = gateway,
        dispatcher = StandardTestDispatcher(testScheduler),
        connectServiceOnDemand = false,
        stateStorage = storage,
        nanoTime = { testScheduler.currentTime * 1_000_000 },
        mediaUri = { null },
    ).also { if (timeline != null) it.attachPlayer(timeline.player) }

    private fun engine(block: TestScope.(PlaybackController, Timeline) -> Unit) = runTest {
        val timeline = Timeline()
        val controller = controller(timeline)
        try {
            block(controller, timeline)
        } finally {
            controller.release()
        }
    }

    @Test
    fun endedRewindsAndIdlePreparesBeforePlay() = engine { controller, player ->
        controller.playQueue(tracks, 2, playModeOverride = PlayMode.ORDER_ONCE)
        runCurrent()
        player.state = Player.STATE_ENDED
        player.listener.onPlaybackStateChanged(player.state)
        assertEquals(PlaybackController.ORDER_ONCE_FINISHED_NOTICE, controller.state.value.statusNotice)
        controller.togglePlayPause()
        assertEquals(listOf("seek:2:0", "play"), player.commands.takeLast(2))
        assertNull(controller.state.value.statusNotice)
        controller.togglePlayPause()
        player.state = Player.STATE_IDLE
        controller.togglePlayPause()
        assertEquals(listOf("prepare", "play"), player.commands.takeLast(2))
    }

    @Test
    fun switchPausesImmediatelyAndFailureRejectsStaleProgressAndReady() = engine { controller, player ->
        controller.playQueue(tracks)
        runCurrent()
        player.discontinuity(55_000)
        failId = second.id
        controller.playQueue(tracks, 1, initialPositionMs = 1_000)
        assertFalse(player.playing)
        assertFalse(controller.state.value.isPlaying)
        assertEquals(1_000L, controller.progressState.value.currentPositionMs)
        assertEquals(42_000L, controller.progressState.value.durationMs)
        player.playing = true
        player.listener.onIsPlayingChanged(true)
        advanceTimeBy(900)
        assertFalse(player.playing)
        assertTrue(controller.state.value.isErrorNotice)
        player.listener.onPlaybackStateChanged(Player.STATE_READY)
        player.discontinuity(80_000)
        advanceTimeBy(600)
        assertTrue(controller.state.value.isErrorNotice)
        assertEquals(1_000L, controller.progressState.value.currentPositionMs)
        assertEquals(-1, controller.progressState.value.activeLyricIndex)
    }

    @Test
    fun removeCurrentAtTailAndMiddleActivatesExactlyOnce() = engine { controller, player ->
        for (index in listOf(2, 1, 0)) {
            controller.playQueue(tracks, index, playModeOverride = PlayMode.ORDER_ONCE)
            runCurrent()
            counts.clear()
            player.discontinuity(34_000)
            if (index == 2) {
                // L-08: removing the current tail in ORDER_ONCE stops cleanly instead of
                // wrapping backwards and replaying the previous track.
                controller.skipNext()
                controller.removeFromQueue(index)
                assertFalse(controller.state.value.isPlaying)
                assertEquals(PlaybackController.ORDER_ONCE_FINISHED_NOTICE, controller.state.value.statusNotice)
                assertEquals(second.id, controller.state.value.currentTrack?.id)
                assertTrue(counts.isEmpty())
                continue
            }
            controller.removeFromQueue(index)
            runCurrent()
            val expected = if (index == 1) third else second
            // L-02: the queue converges via one atomic setMediaItems + prepare + play.
            assertTrue(player.commands.contains("prepare"))
            assertEquals(listOf("prepare", "play"), player.commands.takeLast(2))
            assertEquals(expected.id, player.current?.mediaId)
            player.listener.onMediaItemTransition(player.current, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
            runCurrent()
            assertEquals(listOf(expected.id), counts)
            assertEquals(expected.id, controller.state.value.lyrics.single().text)
            assertEquals(expected.quality, controller.state.value.qualityLabel)
            assertEquals(0L, controller.progressState.value.currentPositionMs)
            assertEquals(expected.duration * 1000, controller.progressState.value.durationMs)
            assertNull(controller.state.value.statusNotice)
            assertFalse(controller.state.value.isErrorNotice)
        }
    }

    @Test
    fun promotionKeepsActiveIdentityForEveryRelativePosition() {
        for (order in listOf(tracks + preview, listOf(preview, second, first, third))) {
            for (index in order.indices) {
                val queue = PlaybackQueue().withTracks(order, index).promoteTrack(preview.id, first)
                assertEquals(if (order[index] == preview) first else order[index], queue.currentTrack)
                assertEquals(3, queue.items.size)
                assertEquals(queue.items, queue.originalItems)
            }
        }
    }

    @Test
    fun promotionCollapsesTimelineWithoutInterruptingActiveTrack() = engine { controller, player ->
        controller.playQueue(listOf(preview, second, first, third), 2)
        runCurrent()
        player.discontinuity(12_000)
        controller.promotePreviewTrack(preview.id, first)
        assertEquals(tracks.map { it.id }, player.items.map { it.mediaId })
        assertEquals(0, player.index)
        assertEquals(player.index, controller.state.value.queue.currentIndex)
        assertEquals(14_000L, controller.progressState.value.currentPositionMs)
    }

    @Test
    fun duplicateIdsKeepTheRequestedTrackInBothOrders() {
        val order = listOf(first, first, second, third, second)
        for (mode in PlayMode.entries) {
            for (index in order.indices) {
                val queue = PlaybackQueue().withTracks(order, index, playMode = mode)
                assertEquals(order[index], queue.currentTrack)
                assertEquals(tracks, queue.originalItems)
                assertEquals(3, queue.items.size)
                assertEquals(tracks.toSet(), queue.items.toSet())
            }
        }
        assertEquals(3, PlaybackQueue().withShuffledTracks(order).items.size)
    }

    @Test
    fun repeatAndSingleItemAutoStopEvenWhenIdIsUnchanged() = engine { controller, player ->
        for (reason in listOf(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)) {
            controller.playQueue(listOf(first), playModeOverride = PlayMode.REPEAT_ONE)
            runCurrent()
            controller.setSleepTimer(SleepTimerOption.AFTER_CURRENT_TRACK)
            player.listener.onMediaItemTransition(player.current, reason)
            assertFalse(player.playing)
            assertEquals(SleepTimerOption.OFF, controller.sleepTimerState.value.option)
            assertEquals(PlaybackController.SLEEP_TIMER_AFTER_TRACK_NOTICE, controller.state.value.statusNotice)
            controller.togglePlayPause()
            assertNull(controller.state.value.statusNotice)
        }
    }

    @Test
    fun simulationStopsBeforeAdvancing() = runTest {
        val controller = controller()
        try {
            controller.playQueue(tracks)
            runCurrent()
            controller.seekTo(99_900)
            controller.setSleepTimer(SleepTimerOption.AFTER_CURRENT_TRACK)
            controller.startProgressLoop()
            runCurrent()
            assertEquals(listOf(first.id), resolves)
            assertFalse(controller.state.value.isPlaying)
            assertEquals(SleepTimerOption.OFF, controller.sleepTimerState.value.option)
            assertEquals(first.id, controller.state.value.currentTrack?.id)
        } finally {
            controller.release()
        }
    }

    @Test
    fun optimisticSeekSurvivesPollingUntilAcknowledgementOrTimeout() = engine { controller, player ->
        controller.playQueue(tracks)
        runCurrent()
        controller.seekTo(30_000)
        assertEquals("seek:0:28000", player.commands.last())
        advanceTimeBy(550)
        assertEquals(30_000L, controller.progressState.value.currentPositionMs)
        player.discontinuity(28_000)
        player.position = 28_450
        advanceTimeBy(500)
        assertEquals(30_450L, controller.progressState.value.currentPositionMs)
        controller.seekTo(80_000)
        advanceTimeBy(1_000)
        assertEquals(80_000L, controller.progressState.value.currentPositionMs)
        advanceTimeBy(500)
        assertEquals(30_450L, controller.progressState.value.currentPositionMs)
    }

    @Test
    fun pausedExternalSeekAndPreviousSyncAbsoluteLyrics() = engine { controller, player ->
        controller.playQueue(tracks)
        runCurrent()
        controller.togglePlayPause()
        player.discontinuity(10_000)
        assertEquals(12_000L, controller.progressState.value.currentPositionMs)
        assertEquals(0, controller.progressState.value.activeLyricIndex)
        controller.skipPrevious()
        assertEquals(2_000L, controller.progressState.value.currentPositionMs)
        assertEquals(-1, controller.progressState.value.activeLyricIndex)
        assertFalse(player.playing)
    }

    @Test
    fun overrideRoundTripsAndExplicitGlobalModeClearsIt() = runTest {
        val original = controller()
        val restored = controller()
        try {
            assertFalse(PersistedPlaybackSnapshot().isModeOverride)
            original.playQueue(tracks, playModeOverride = PlayMode.ORDER_ONCE, isModeOverride = true)
            runCurrent()
            assertTrue(storage.snapshot!!.isModeOverride)
            assertTrue(restored.restorePersistedQueueIfEmpty(tracks))
            assertTrue(restored.isModeOverride)
            assertEquals(PlayMode.ORDER_ONCE, restored.state.value.playMode)
            restored.setPlayMode(PlayMode.REPEAT_ONE)
            assertFalse(storage.snapshot!!.isModeOverride)
            restored.playQueue(tracks, playModeOverride = PlayMode.LIST_LOOP, isModeOverride = false)
            runCurrent()
            assertFalse(storage.snapshot!!.isModeOverride)
        } finally {
            original.release()
            restored.release()
        }
    }

    @Test
    fun singleTrackSkipsSeekLocallyAndColdSliderSurvivesPlay() = engine { controller, player ->
        storage.snapshot = PersistedPlaybackSnapshot(queueIds = listOf(first.id), currentIndex = 0)
        assertTrue(controller.restorePersistedQueueIfEmpty(tracks))
        assertFalse(controller.isModeOverride)
        controller.seekTo(32_000)
        assertTrue(player.commands.isEmpty())
        controller.togglePlayPause()
        runCurrent()
        assertEquals(30_000L, player.position)
        controller.skipNext()
        controller.skipPrevious()
        runCurrent()
        assertEquals(listOf("seek:0:0", "seek:0:0"), player.commands.takeLast(2))
        assertEquals(listOf(first.id), resolves)
        assertEquals(2_000L, controller.progressState.value.currentPositionMs)
    }

    @Test
    fun offsetBurstsClampAndPersistOncePerTrackAcrossSwitch() = engine { controller, player ->
        controller.playQueue(tracks)
        runCurrent()
        controller.adjustLyricOffset(200.0)
        assertEquals(30.0, controller.state.value.lyricOffsetSec, 0.0)
        controller.adjustLyricOffset(-100.0)
        assertEquals(-30.0, controller.state.value.lyricOffsetSec, 0.0)
        advanceTimeBy(100)
        player.index = 1
        player.listener.onMediaItemTransition(player.current, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        runCurrent()
        repeat(4) { controller.adjustLyricOffset(0.1) }
        advanceTimeBy(250)
        assertTrue(offsets.isEmpty())
        advanceTimeBy(100)
        assertEquals(listOf(first.id to -30.0, second.id to 0.4), offsets)
        assertEquals(-30.0, controller.state.value.queue.items[0].lyricOffset)
        assertEquals(0.4, controller.state.value.currentTrack?.lyricOffset)
        assertEquals(0.4, controller.state.value.queue.originalItems[1].lyricOffset)
    }

    @Test
    fun metadataRefreshPreservesPositionAndReadyClearsBoundaryNotice() = engine { controller, player ->
        controller.playQueue(tracks, 2, playModeOverride = PlayMode.ORDER_ONCE)
        runCurrent()
        controller.skipNext()
        assertEquals("已是当前列表最后一首", controller.state.value.statusNotice)
        player.listener.onPlaybackStateChanged(Player.STATE_READY)
        assertNull(controller.state.value.statusNotice)
        player.discontinuity(12_345)
        val before = player.commands.toList()
        controller.onTrackUpdated(third.copy(title = "Renamed", artist = "Artist", album = "Album"))
        val metadata = player.current!!.mediaMetadata
        assertEquals("Renamed", metadata.title)
        assertEquals("Artist", metadata.artist)
        assertEquals("Album", metadata.albumTitle)
        assertEquals(before, player.commands)
        assertEquals(12_345L, controller.progressState.value.currentPositionMs)
    }

    @Test
    fun externalNextWrapReshufflesTailAndKeepsBothOrdersAligned() = engine { controller, player ->
        controller.playQueue(tracks, playModeOverride = PlayMode.SHUFFLE, random = Random(17))
        runCurrent()
        val before = player.items.map { it.mediaId }
        player.index = 2
        player.listener.onMediaItemTransition(player.current, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        player.index = 0
        controller.handleMediaItemTransition(before.first(), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, Random(1))
        val queue = controller.state.value.queue
        assertEquals(0, queue.currentIndex)
        assertEquals(listOf(before[0], before[2], before[1]), queue.items.map { it.id })
        assertEquals(queue.items.map { it.id }, player.items.map { it.mediaId })
        assertEquals(tracks, queue.originalItems)
    }
    @Test
    fun singleItemTimelineNextAndPreviousSeekWithoutResolvingAgain() = engine { controller, player ->
        controller.playQueue(listOf(first))
        runCurrent()
        controller.skipNext()
        controller.skipPrevious()
        assertEquals(listOf(first.id), resolves)
        assertEquals(listOf("seek:0:0", "seek:0:0"), player.commands.takeLast(2))
    }
}
