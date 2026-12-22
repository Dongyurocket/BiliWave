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
    fun activeLyricIndexRespectsOffset() {
        val times = listOf(0.0, 10.0, 20.0, 30.0)
        assertEquals(1, PlaybackQueue.activeLyricIndex(times, positionMs = 12_000L, offsetSec = 0.0))
        // +8.5s offset pushes effective time from 12.0s to 20.5s -> line 2
        assertEquals(2, PlaybackQueue.activeLyricIndex(times, positionMs = 12_000L, offsetSec = 8.5))
        // -3.0s offset pulls effective time from 12.0s to 9.0s -> line 0
        assertEquals(0, PlaybackQueue.activeLyricIndex(times, positionMs = 12_000L, offsetSec = -3.0))
    }
}
