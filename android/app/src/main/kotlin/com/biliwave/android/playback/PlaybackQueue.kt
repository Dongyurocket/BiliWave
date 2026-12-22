package com.biliwave.android.playback

import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
import kotlin.random.Random

/**
 * Effective millisecond start/end bounds computed from a track's `trimStart` and `trimEnd`.
 */
data class TrimBoundsMs(
    val startMs: Long,
    val endMs: Long?,
)

/**
 * Pure, JVM-testable playback queue and trim-window state machine.
 */
data class PlaybackQueue(
    val items: List<TrackItem> = emptyList(),
    val currentIndex: Int = -1,
    val playMode: PlayMode = PlayMode.SEQUENCE,
) {
    val currentTrack: TrackItem?
        get() = items.getOrNull(currentIndex)

    fun isEmpty(): Boolean = items.isEmpty()

    fun withTracks(tracks: List<TrackItem>, startIndex: Int = 0): PlaybackQueue {
        if (tracks.isEmpty()) return copy(items = emptyList(), currentIndex = -1)
        val clamped = startIndex.coerceIn(0, tracks.lastIndex)
        return copy(items = tracks, currentIndex = clamped)
    }

    fun selectTrackById(trackId: String): PlaybackQueue {
        val idx = items.indexOfFirst { it.id == trackId }
        return if (idx >= 0) copy(currentIndex = idx) else this
    }

    fun nextPlayMode(): PlaybackQueue {
        val next = when (playMode) {
            PlayMode.SEQUENCE -> PlayMode.REPEAT_ONE
            PlayMode.REPEAT_ONE -> PlayMode.SHUFFLE
            PlayMode.SHUFFLE -> PlayMode.SEQUENCE
        }
        return copy(playMode = next)
    }

    /**
     * Resolves the next index when moving forward.
     *
     * @param isAutoAdvance `true` when triggered by track end / trimEnd cutoff,
     *   `false` when the user explicitly tapped "Next".
     */
    fun nextIndex(isAutoAdvance: Boolean, random: Random = Random.Default): Int? {
        if (items.isEmpty()) return null
        if (currentIndex !in items.indices) return 0

        if (isAutoAdvance && playMode == PlayMode.REPEAT_ONE) {
            return currentIndex
        }

        if (playMode == PlayMode.SHUFFLE) {
            if (items.size == 1) return 0
            val candidates = items.indices.filter { it != currentIndex }
            return candidates[random.nextInt(candidates.size)]
        }

        return (currentIndex + 1) % items.size
    }

    fun previousIndex(random: Random = Random.Default): Int? {
        if (items.isEmpty()) return null
        if (currentIndex !in items.indices) return 0

        if (playMode == PlayMode.SHUFFLE && items.size > 1) {
            val candidates = items.indices.filter { it != currentIndex }
            return candidates[random.nextInt(candidates.size)]
        }

        return if (currentIndex - 1 < 0) items.lastIndex else currentIndex - 1
    }

    fun advanceNext(isAutoAdvance: Boolean, random: Random = Random.Default): PlaybackQueue {
        val target = nextIndex(isAutoAdvance, random) ?: return this
        return copy(currentIndex = target)
    }

    fun advancePrevious(random: Random = Random.Default): PlaybackQueue {
        val target = previousIndex(random) ?: return this
        return copy(currentIndex = target)
    }

    companion object {
        /**
         * Computes valid millisecond trim boundaries for [track] against [reportedDurationMs].
         *
         * - `trimStart <= 0` defaults to `0L`.
         * - `trimEnd <= 0` or `trimEnd <= trimStart` disables early cutoff (`endMs = null`).
         * - If `reportedDurationMs > 0`, both bounds are clamped to `[0, reportedDurationMs]`.
         */
        fun computeTrimBoundsMs(track: TrackItem, reportedDurationMs: Long = 0L): TrimBoundsMs {
            val fallbackDurationMs = if (reportedDurationMs > 0L) {
                reportedDurationMs
            } else {
                (track.duration.coerceAtLeast(0L) * 1000L)
            }
            val rawStartMs = (track.trimStart.coerceAtLeast(0.0) * 1000.0).toLong()
            val startMs = if (fallbackDurationMs > 0L) {
                rawStartMs.coerceAtMost((fallbackDurationMs - 1000L).coerceAtLeast(0L))
            } else {
                rawStartMs
            }

            val rawEndMs = (track.trimEnd.coerceAtLeast(0.0) * 1000.0).toLong()
            val endMs = when {
                rawEndMs <= 0L -> null
                rawEndMs <= startMs + 500L -> null
                fallbackDurationMs > 0L && rawEndMs > fallbackDurationMs -> fallbackDurationMs
                else -> rawEndMs
            }
            return TrimBoundsMs(startMs = startMs, endMs = endMs)
        }

        /**
         * Returns `true` when [positionMs] has reached or passed the track's `trimEnd` cutoff.
         */
        fun hasReachedTrimEnd(
            track: TrackItem,
            positionMs: Long,
            reportedDurationMs: Long = 0L,
        ): Boolean {
            val bounds = computeTrimBoundsMs(track, reportedDurationMs)
            val endMs = bounds.endMs ?: return false
            return positionMs >= endMs
        }

        /**
         * Finds the index of the currently active bilingual lyric line at [positionMs] with [offsetSec].
         */
        fun activeLyricIndex(
            lineTimesSec: List<Double>,
            positionMs: Long,
            offsetSec: Double = 0.0,
        ): Int {
            if (lineTimesSec.isEmpty()) return -1
            val effectiveSec = (positionMs / 1000.0) + offsetSec
            var active = -1
            for (i in lineTimesSec.indices) {
                if (effectiveSec >= lineTimesSec[i]) {
                    active = i
                } else {
                    break
                }
            }
            return active
        }
    }
}
