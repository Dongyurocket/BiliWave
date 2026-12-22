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
 * Pure, JVM-testable coordinate mapper between ExoPlayer's `ClippingConfiguration` relative
 * timeline (`0` = `bounds.startMs`) and the track's absolute timeline (matching lyric timestamps).
 *
 * Prevents double-applying `trimStart` (A-04 / A-05) so:
 * - ExoPlayer starts at relative `0L` (which plays from `bounds.startMs` of the underlying audio);
 * - UI & lyric highlighter operate in absolute track ms (`bounds.startMs + playerPosMs`);
 * - User seeks & lyric-line taps convert back to relative ms (`(absoluteMs - bounds.startMs)`).
 */
object TrimCoordinateMapper {
    fun playerPositionToAbsoluteMs(playerRelativePosMs: Long, bounds: TrimBoundsMs): Long {
        val absolute = bounds.startMs + playerRelativePosMs.coerceAtLeast(0L)
        return bounds.endMs?.let { end -> absolute.coerceAtMost(end) } ?: absolute
    }

    fun absolutePositionToPlayerMs(
        absolutePosMs: Long,
        bounds: TrimBoundsMs,
        totalAbsoluteDurationMs: Long = 0L,
    ): Long {
        val maxAbs = bounds.endMs
            ?: totalAbsoluteDurationMs.takeIf { it > bounds.startMs }
            ?: Long.MAX_VALUE
        val clampedAbs = absolutePosMs.coerceIn(bounds.startMs, maxAbs.coerceAtLeast(bounds.startMs))
        return (clampedAbs - bounds.startMs).coerceAtLeast(0L)
    }

    fun effectiveEndMs(
        bounds: TrimBoundsMs,
        reportedPlayerClippedDurationMs: Long,
        trackDurationSec: Long,
    ): Long {
        if (bounds.endMs != null) return bounds.endMs
        if (reportedPlayerClippedDurationMs > 0L) {
            return bounds.startMs + reportedPlayerClippedDurationMs
        }
        val fallback = (trackDurationSec.coerceAtLeast(1L)) * 1000L
        return fallback.coerceAtLeast(bounds.startMs + 1_000L)
    }
}

/**
 * Pure, JVM-testable retry policy for HTTP 403/410 stream URL expiration and transient I/O errors
 * (A-03: including long compilations exceeding Bilibili's 40-minute signed URL TTL).
 */
class StreamRecoveryPolicy(
    val maxRetriesPerTrack: Int = DEFAULT_MAX_RETRIES,
) {
    private val attemptsByTrack = LinkedHashMap<String, Int>()

    data class RetryDecision(
        val shouldRetry: Boolean,
        val attemptNumber: Int,
        val delayMs: Long,
    )

    fun evaluate(trackId: String, httpStatusCode: Int?, isTransientIoError: Boolean): RetryDecision {
        val recoverable = isRecoverableHttpStatus(httpStatusCode) || isTransientIoError
        if (!recoverable || trackId.isBlank()) {
            return RetryDecision(shouldRetry = false, attemptNumber = 0, delayMs = 0L)
        }
        val nextAttempt = (attemptsByTrack[trackId] ?: 0) + 1
        if (nextAttempt > maxRetriesPerTrack) {
            return RetryDecision(shouldRetry = false, attemptNumber = nextAttempt, delayMs = 0L)
        }
        attemptsByTrack[trackId] = nextAttempt
        val delayMs = when (nextAttempt) {
            1 -> 250L
            else -> 900L
        }
        return RetryDecision(shouldRetry = true, attemptNumber = nextAttempt, delayMs = delayMs)
    }

    fun reset(trackId: String) {
        attemptsByTrack.remove(trackId)
    }

    fun clearAll() {
        attemptsByTrack.clear()
    }

    fun attemptCount(trackId: String): Int = attemptsByTrack[trackId] ?: 0

    companion object {
        const val DEFAULT_MAX_RETRIES = 2

        fun isRecoverableHttpStatus(statusCode: Int?): Boolean =
            statusCode == 403 || statusCode == 410 || statusCode == 404 || statusCode == 416
    }
}

/**
 * Sleep timer presets for mobile pure-listening closure (DEC-06 Plan A).
 */
enum class SleepTimerOption(val labelZh: String, val durationMinutes: Int?) {
    OFF("关闭", null),
    MIN_15("15 分钟", 15),
    MIN_30("30 分钟", 30),
    MIN_60("60 分钟", 60),
    AFTER_CURRENT_TRACK("播完本首", 0),
}

data class SleepTimerState(
    val option: SleepTimerOption = SleepTimerOption.OFF,
    val remainingSec: Int = 0,
) {
    val isActive: Boolean
        get() = option != SleepTimerOption.OFF

    fun badgeLabel(): String = when (option) {
        SleepTimerOption.OFF -> "定时"
        SleepTimerOption.AFTER_CURRENT_TRACK -> "本首后停"
        else -> {
            val min = remainingSec / 60
            val sec = remainingSec % 60
            "%02d:%02d".format(min, sec)
        }
    }
}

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

    fun selectIndex(index: Int): PlaybackQueue {
        if (index !in items.indices) return this
        return copy(currentIndex = index)
    }

    fun removeAt(index: Int): PlaybackQueue {
        if (index !in items.indices) return this
        val remaining = items.toMutableList().apply { removeAt(index) }
        if (remaining.isEmpty()) {
            return copy(items = emptyList(), currentIndex = -1)
        }
        val nextIndex = when {
            index < currentIndex -> currentIndex - 1
            index == currentIndex -> currentIndex.coerceAtMost(remaining.lastIndex)
            else -> currentIndex
        }
        return copy(items = remaining, currentIndex = nextIndex)
    }

    fun updateTrack(updated: TrackItem): PlaybackQueue {
        if (items.none { it.id == updated.id }) return this
        return copy(items = items.map { if (it.id == updated.id) updated else it })
    }

    fun syncWithLibrary(tracksById: Map<String, TrackItem>): PlaybackQueue {
        if (items.isEmpty()) return this
        return copy(items = items.map { tracksById[it.id] ?: it })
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
        val PLAYBACK_SPEED_OPTIONS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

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
