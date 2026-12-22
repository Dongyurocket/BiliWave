package com.biliwave.android.playback

import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

class PlaybackQueueTest {

    private val tracks = listOf(
        TrackItem(id = "t1", title = "One", duration = 200L),
        TrackItem(id = "t2", title = "Two", duration = 240L, trimStart = 10.0, trimEnd = 180.0),
        TrackItem(id = "t3", title = "Three", duration = 180L),
    )

    @Test
    fun fourModeCycleAndLegacySequenceCompatibilityWork() {
        assertEquals(PlayMode.LIST_LOOP, PlayMode.fromWire("sequence"))
        assertEquals(PlayMode.LIST_LOOP, PlayMode.fromWire("list_loop"))
        assertEquals(PlayMode.LIST_LOOP, PlayMode.fromWire(null))
        assertEquals(PlayMode.LIST_LOOP, PlayMode.fromWire("unknown_future_mode"))
        assertEquals(PlayMode.SHUFFLE, PlayMode.fromWire("shuffle"))
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.fromWire("single"))
        assertEquals(PlayMode.ORDER_ONCE, PlayMode.fromWire("order_once"))

        // Cycle order: LIST_LOOP -> SHUFFLE -> REPEAT_ONE -> ORDER_ONCE -> LIST_LOOP
        assertEquals(PlayMode.SHUFFLE, PlayMode.LIST_LOOP.next())
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.SHUFFLE.next())
        assertEquals(PlayMode.ORDER_ONCE, PlayMode.REPEAT_ONE.next())
        assertEquals(PlayMode.LIST_LOOP, PlayMode.ORDER_ONCE.next())

        // Playlist defaultPlayMode wire normalization
        assertEquals("list_loop", PlayMode.normalizePlaylistDefaultWire("sequence"))
        assertEquals("order_once", PlayMode.normalizePlaylistDefaultWire("order_once"))
        assertNull(PlayMode.normalizePlaylistDefaultWire(null))
        assertNull(PlayMode.normalizePlaylistDefaultWire(""))
        assertNull(PlayMode.normalizePlaylistDefaultWire("follow_global"))
        try {
            PlayMode.normalizePlaylistDefaultWire("bogus_mode")
            fail("Expected IllegalArgumentException for invalid playlist defaultPlayMode")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test
    fun listLoopRepeatOneAndOrderOnceNavigationWorkCorrectly() {
        val loop = PlaybackQueue(items = tracks, currentIndex = 0, playMode = PlayMode.LIST_LOOP)
        assertEquals(1, loop.nextIndex(isAutoAdvance = true))
        assertEquals(2, loop.previousIndex())
        assertEquals(0, loop.selectIndex(2).nextIndex(isAutoAdvance = true))

        val repeatOne = loop.withPlayMode(PlayMode.REPEAT_ONE)
        assertEquals(0, repeatOne.nextIndex(isAutoAdvance = true))
        assertEquals(1, repeatOne.nextIndex(isAutoAdvance = false))

        // ORDER_ONCE stops at the end instead of wrapping, and clamps at start for previousIndex
        val orderOnce = loop.withPlayMode(PlayMode.ORDER_ONCE)
        assertEquals(0, orderOnce.previousIndex())
        assertEquals(1, orderOnce.nextIndex(isAutoAdvance = true))
        val atEnd = orderOnce.selectIndex(2)
        assertNull("ORDER_ONCE must return null at end on auto-advance", atEnd.nextIndex(isAutoAdvance = true))
        assertNull("ORDER_ONCE must return null at end on manual next", atEnd.nextIndex(isAutoAdvance = false))
        assertEquals(1, atEnd.previousIndex())
    }

    @Test
    fun fisherYatesShuffleVisitsAllWithoutRepeatsPreservesHistoryAndReshufflesCleanly() {
        val sixTracks = (1..6).map { i -> TrackItem(id = "t$i", title = "Track $i", duration = 180L) }
        val rng = Random(12345)

        val initial = PlaybackQueue(items = sixTracks, currentIndex = 2, playMode = PlayMode.LIST_LOOP)
        val shuffled = initial.withPlayMode(PlayMode.SHUFFLE, random = rng)

        // Anchors active track (t3) at index 0 and permutes all 6 tracks without duplicates
        assertEquals(PlayMode.SHUFFLE, shuffled.playMode)
        assertEquals(0, shuffled.currentIndex)
        assertEquals("t3", shuffled.currentTrack?.id)
        assertEquals(sixTracks.map { it.id }, shuffled.originalItems.map { it.id })
        assertEquals(sixTracks.map { it.id }.toSet(), shuffled.items.map { it.id }.toSet())
        assertEquals(6, shuffled.items.size)

        // Walking forward through a full round visits every track exactly once
        val round1Visited = mutableListOf(shuffled.currentTrack!!.id)
        var cursor = shuffled
        repeat(5) {
            cursor = cursor.advanceNext(isAutoAdvance = true, random = rng)
            round1Visited += cursor.currentTrack!!.id
        }
        assertEquals(6, round1Visited.toSet().size)
        assertEquals(5, cursor.currentIndex)

        // Stepping backwards walks exact shuffled history (true history, not random!)
        val prevFrom5 = cursor.advancePrevious()
        assertEquals(4, prevFrom5.currentIndex)
        assertEquals(round1Visited[4], prevFrom5.currentTrack?.id)
        val prevFrom4 = prevFrom5.advancePrevious()
        assertEquals(3, prevFrom4.currentIndex)
        assertEquals(round1Visited[3], prevFrom4.currentTrack?.id)

        // Finishing the full shuffled round reshuffles and avoids repeating the last track as first
        val lastOfRound1 = cursor.currentTrack!!.id
        repeat(10) {
            val nextRound = cursor.advanceNext(isAutoAdvance = true, random = Random(it + 99))
            assertEquals(0, nextRound.currentIndex)
            assertNotEquals(
                "New shuffled round must not immediately repeat last track of previous round",
                lastOfRound1,
                nextRound.currentTrack?.id,
            )
            assertEquals(sixTracks.map { t -> t.id }.toSet(), nextRound.items.map { t -> t.id }.toSet())
        }
    }

    @Test
    fun togglingShuffleBackToOriginalRestoresOrderAndCurrentTrackIndex() {
        val sixTracks = (1..6).map { i -> TrackItem(id = "t$i", title = "Track $i", duration = 180L) }
        val shuffled = PlaybackQueue(items = sixTracks, currentIndex = 0, playMode = PlayMode.LIST_LOOP)
            .withPlayMode(PlayMode.SHUFFLE, random = Random(77))
            .selectIndex(3)

        val activeId = shuffled.currentTrack!!.id
        val restored = shuffled.withPlayMode(PlayMode.LIST_LOOP)

        assertEquals(PlayMode.LIST_LOOP, restored.playMode)
        assertEquals(sixTracks.map { it.id }, restored.items.map { it.id })
        assertEquals(activeId, restored.currentTrack?.id)
        assertEquals(sixTracks.indexOfFirst { it.id == activeId }, restored.currentIndex)
    }

    @Test
    fun insertNextAppendToEndAndClearBehaveCorrectlyInNormalAndShuffleModes() {
        val extra = TrackItem(id = "t4", title = "Four", duration = 190L)
        val extra2 = TrackItem(id = "t5", title = "Five", duration = 210L)

        // Normal mode insertNext + moving existing track from before currentIndex
        val normal = PlaybackQueue(items = tracks, currentIndex = 1, playMode = PlayMode.LIST_LOOP)
        val afterInsert = normal.insertNext(extra)
        assertEquals(listOf("t1", "t2", "t4", "t3"), afterInsert.items.map { it.id })
        assertEquals(1, afterInsert.currentIndex)
        assertEquals("t2", afterInsert.currentTrack?.id)

        val movedT1Next = afterInsert.insertNext(tracks[0])
        assertEquals(listOf("t2", "t1", "t4", "t3"), movedT1Next.items.map { it.id })
        assertEquals(0, movedT1Next.currentIndex)
        assertEquals("t2", movedT1Next.currentTrack?.id)

        // Shuffle mode insertNext places track strictly at currentIndex + 1
        val shuffled = PlaybackQueue(items = tracks, currentIndex = 0, playMode = PlayMode.LIST_LOOP)
            .withPlayMode(PlayMode.SHUFFLE, random = Random(5))
        val shuffleInserted = shuffled.insertNext(extra)
        assertEquals(0, shuffleInserted.currentIndex)
        assertEquals("t4", shuffleInserted.items[1].id)
        assertTrue(shuffleInserted.originalItems.any { it.id == "t4" })

        // appendToEnd deduplicates already-present tracks
        val appended = normal.appendToEnd(listOf(tracks[0], extra, extra2))
        assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), appended.items.map { it.id })
        assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), appended.originalItems.map { it.id })

        // clear empties items & source while preserving playMode
        val cleared = appended.copy(source = QueueSource.playlist("pl_1", "夜听")).clear()
        assertTrue(cleared.isEmpty())
        assertTrue(cleared.originalItems.isEmpty())
        assertEquals(-1, cleared.currentIndex)
        assertEquals(QueueSource.NONE, cleared.source)
        assertEquals(PlayMode.LIST_LOOP, cleared.playMode)
    }

    @Test
    fun libraryQueueSourceTagsActiveFilterAccurately() {
        assertEquals("全部曲库", BiliWaveViewModel.resolveLibraryQueueSource(BiliWaveUiState()).label)
        assertEquals("我喜欢", BiliWaveViewModel.resolveLibraryQueueSource(BiliWaveUiState(favoritesOnly = true)).label)
        assertEquals("离线已缓存", BiliWaveViewModel.resolveLibraryQueueSource(BiliWaveUiState(cachedOnly = true)).label)
        assertEquals(
            "曲库搜索：夜航星",
            BiliWaveViewModel.resolveLibraryQueueSource(BiliWaveUiState(librarySearchQuery = "夜航星")).label,
        )
    }

    @Test
    fun trimBoundsAndCutoffLogicBehaveAccurately() {
        val trimmed = tracks[1] // duration 240s, trimStart=10s, trimEnd=180s
        val bounds = PlaybackQueue.computeTrimBoundsMs(trimmed, reportedDurationMs = 240_000L)
        assertEquals(10_000L, bounds.startMs)
        assertEquals(180_000L, bounds.endMs)

        assertFalse(PlaybackQueue.hasReachedTrimEnd(trimmed, positionMs = 179_500L, reportedDurationMs = 240_000L))
        assertTrue(PlaybackQueue.hasReachedTrimEnd(trimmed, positionMs = 180_000L, reportedDurationMs = 240_000L))

        // Invalid trimEnd <= trimStart disables early cutoff
        val invalidTrim = trimmed.copy(trimStart = 50.0, trimEnd = 40.0)
        val invalidBounds = PlaybackQueue.computeTrimBoundsMs(invalidTrim, reportedDurationMs = 240_000L)
        assertEquals(50_000L, invalidBounds.startMs)
        assertNull(invalidBounds.endMs)
        assertFalse(PlaybackQueue.hasReachedTrimEnd(invalidTrim, positionMs = 100_000L, reportedDurationMs = 240_000L))
    }

    @Test
    fun trimCoordinateMapperPreventsDoubleOffsetAndAlignsLyrics() {
        val track = TrackItem(id = "t_trim", title = "Trimmed", duration = 120L, trimStart = 15.0, trimEnd = 60.0)
        val bounds = PlaybackQueue.computeTrimBoundsMs(track)
        assertEquals(15_000L, bounds.startMs)
        assertEquals(60_000L, bounds.endMs)

        // ExoPlayer starts at relative 0ms -> absolute 15s (NOT 30s!)
        assertEquals(15_000L, TrimCoordinateMapper.playerPositionToAbsoluteMs(0L, bounds))
        // After 10s of playback -> relative 10s = absolute 25s
        assertEquals(25_000L, TrimCoordinateMapper.playerPositionToAbsoluteMs(10_000L, bounds))
        // Clamped at trimEnd 60s
        assertEquals(60_000L, TrimCoordinateMapper.playerPositionToAbsoluteMs(50_000L, bounds))

        // Seeking UI/lyric at 25s maps back to ExoPlayer relative 10s
        assertEquals(10_000L, TrimCoordinateMapper.absolutePositionToPlayerMs(25_000L, bounds, 60_000L))
        // Seeking before trimStart clamps to relative 0ms
        assertEquals(0L, TrimCoordinateMapper.absolutePositionToPlayerMs(5_000L, bounds, 60_000L))
        // Seeking past trimEnd clamps to 45_000ms (60s - 15s)
        assertEquals(45_000L, TrimCoordinateMapper.absolutePositionToPlayerMs(90_000L, bounds, 60_000L))

        // Lyric alignment at relative 10s (absolute 25s) matches the 24.0s lyric line, NOT the 10.0s line
        val lyricTimes = listOf(0.0, 10.0, 15.0, 24.0, 35.0)
        val absPos = TrimCoordinateMapper.playerPositionToAbsoluteMs(10_000L, bounds)
        assertEquals(3, PlaybackQueue.activeLyricIndex(lyricTimes, absPos, offsetSec = 0.0))

        // Effective end matches trimEnd (60s)
        assertEquals(60_000L, TrimCoordinateMapper.effectiveEndMs(bounds, reportedPlayerClippedDurationMs = 45_000L, trackDurationSec = 120L))
    }

    @Test
    fun streamRecoveryPolicyAllowsMaxTwoRetriesFor403And410() {
        val policy = StreamRecoveryPolicy(maxRetriesPerTrack = 2)

        val first = policy.evaluate("tr_long", httpStatusCode = 403, isTransientIoError = false)
        assertTrue(first.shouldRetry)
        assertEquals(1, first.attemptNumber)

        val second = policy.evaluate("tr_long", httpStatusCode = 410, isTransientIoError = false)
        assertTrue(second.shouldRetry)
        assertEquals(2, second.attemptNumber)

        val third = policy.evaluate("tr_long", httpStatusCode = 403, isTransientIoError = false)
        assertFalse("Must stop after 2 retries", third.shouldRetry)

        // Reset restores retry budget
        policy.reset("tr_long")
        val afterReset = policy.evaluate("tr_long", httpStatusCode = 403, isTransientIoError = false)
        assertTrue(afterReset.shouldRetry)
        assertEquals(1, afterReset.attemptNumber)

        // Non-recoverable 400 must not retry
        val badRequest = policy.evaluate("tr_bad", httpStatusCode = 400, isTransientIoError = false)
        assertFalse(badRequest.shouldRetry)
    }

    @Test
    fun queueRemovalAdjustsCurrentIndexCleanly() {
        val initial = PlaybackQueue(items = tracks, currentIndex = 1, playMode = PlayMode.LIST_LOOP)
        // Removing item before current shifts currentIndex left
        val afterRemove0 = initial.removeAt(0)
        assertEquals(2, afterRemove0.items.size)
        assertEquals(0, afterRemove0.currentIndex)
        assertEquals("t2", afterRemove0.currentTrack?.id)

        // Removing current item keeps valid clamped index
        val afterRemoveCurrent = afterRemove0.removeAt(0)
        assertEquals(1, afterRemoveCurrent.items.size)
        assertEquals(0, afterRemoveCurrent.currentIndex)
        assertEquals("t3", afterRemoveCurrent.currentTrack?.id)

        // Removing last item empties queue
        val empty = afterRemoveCurrent.removeAt(0)
        assertTrue(empty.isEmpty())
        assertEquals(-1, empty.currentIndex)
        assertNull(empty.currentTrack)
    }

    @Test
    fun streamHeaderRegistryIsBoundedLruAndGuardsCookiesByHost() {
        StreamHeaderRegistry.clear()
        try {
            repeat(100) { i ->
                StreamHeaderRegistry.register(
                    url = "https://upos-sz-mirrorcos.bilivideo.com/track_$i.m4s",
                    headers = mapOf(
                        BiliHeaderConstants.HEADER_COOKIE to "SESSDATA=placeholder_$i",
                        BiliHeaderConstants.HEADER_REFERER to BiliHeaderConstants.DEFAULT_REFERER,
                    ),
                )
            }
            assertTrue(
                "Registry must stay bounded <= ${StreamHeaderRegistry.MAX_ENTRIES}",
                StreamHeaderRegistry.size() <= StreamHeaderRegistry.MAX_ENTRIES,
            )

            // Trusted Bilibili host receives Cookie header
            val trustedUrl = "https://upos-sz-mirrorcos.bilivideo.com/audio.m4s"
            StreamHeaderRegistry.register(
                url = trustedUrl,
                headers = mapOf(BiliHeaderConstants.HEADER_COOKIE to "SESSDATA=placeholder_secret"),
            )
            val trustedHeaders = StreamHeaderRegistry.resolveForUrl(trustedUrl)
            assertEquals("SESSDATA=placeholder_secret", trustedHeaders[BiliHeaderConstants.HEADER_COOKIE])

            // Untrusted third-party host MUST NOT receive Cookie header
            val untrustedUrl = "https://evil.example.com/audio.m4s"
            StreamHeaderRegistry.register(
                url = untrustedUrl,
                headers = mapOf(BiliHeaderConstants.HEADER_COOKIE to "SESSDATA=placeholder_secret"),
            )
            val untrustedHeaders = StreamHeaderRegistry.resolveForUrl(untrustedUrl)
            assertNull(untrustedHeaders[BiliHeaderConstants.HEADER_COOKIE])
        } finally {
            StreamHeaderRegistry.clear()
        }
    }

    @Test
    fun biliWaveStreamUriRoundTripsTrackId() {
        val raw = BiliWaveStreamUri.buildTrackUriString("tr_abc1234567")
        assertEquals("biliwave://track/tr_abc1234567", raw)
        assertEquals("tr_abc1234567", BiliWaveStreamUri.extractTrackIdFromString(raw))
        assertNull(BiliWaveStreamUri.extractTrackIdFromString("https://example.com/foo"))
    }

    @Test
    fun activeLyricIndexRespectsOffset() {
        val times = listOf(0.0, 10.0, 20.0, 30.0)
        assertEquals(1, PlaybackQueue.activeLyricIndex(times, positionMs = 12_000L, offsetSec = 0.0))
        assertEquals(2, PlaybackQueue.activeLyricIndex(times, positionMs = 12_000L, offsetSec = 8.5))
        assertEquals(0, PlaybackQueue.activeLyricIndex(times, positionMs = 12_000L, offsetSec = -3.0))
    }
}
