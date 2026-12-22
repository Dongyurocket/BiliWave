package com.biliwave.android.playback

import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaybackQueueTest {

    private val tracks = listOf(
        TrackItem(id = "t1", title = "One", duration = 200L),
        TrackItem(id = "t2", title = "Two", duration = 240L, trimStart = 10.0, trimEnd = 180.0),
        TrackItem(id = "t3", title = "Three", duration = 180L),
    )

    @Test
    fun sequenceAndRepeatOneNavigationWorkCorrectly() {
        val seq = PlaybackQueue(items = tracks, currentIndex = 0, playMode = PlayMode.SEQUENCE)
        assertEquals(1, seq.nextIndex(isAutoAdvance = true))
        assertEquals(2, seq.previousIndex())

        val repeatOne = seq.copy(playMode = PlayMode.REPEAT_ONE)
        assertEquals(0, repeatOne.nextIndex(isAutoAdvance = true))
        assertEquals(1, repeatOne.nextIndex(isAutoAdvance = false))
    }

    @Test
    fun shuffleAvoidsImmediateRepeatWhenMultipleTracksExist() {
        val shuffle = PlaybackQueue(items = tracks, currentIndex = 1, playMode = PlayMode.SHUFFLE)
        val rng = Random(42)
        repeat(20) {
            val next = shuffle.nextIndex(isAutoAdvance = true, random = rng)
            assertNotEquals(1, next)
        }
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
        val initial = PlaybackQueue(items = tracks, currentIndex = 1, playMode = PlayMode.SEQUENCE)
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
