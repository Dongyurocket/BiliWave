package com.biliwave.android.playback

import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
import java.util.Locale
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
            String.format(Locale.US, "%02d:%02d", min, sec)
        }
    }
}

/**
 * Origin classification for the active playback queue so users always know where upcoming tracks come from.
 */
enum class QueueSourceType(val wireValue: String) {
    UNKNOWN("unknown"),
    LIBRARY_ALL("library_all"),
    LIBRARY_FAVORITES("library_favorites"),
    LIBRARY_CACHED("library_cached"),
    LIBRARY_SEARCH("library_search"),
    COLLECTION("collection"),
    PLAYLIST("playlist"),
    IMPORT("import"),
    DISCOVER_PREVIEW("discover_preview");

    companion object {
        fun fromWire(value: String?): QueueSourceType =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

/**
 * Metadata describing which library view or playlist seeded the current [PlaybackQueue].
 */
data class QueueSource(
    val type: QueueSourceType = QueueSourceType.UNKNOWN,
    val id: String = "",
    val label: String = "",
) {
    val isSpecified: Boolean
        get() = label.isNotBlank() || type != QueueSourceType.UNKNOWN

    fun displayOrigin(): String = if (label.isBlank()) "临时队列" else "来自$label"

    companion object {
        val NONE = QueueSource()

        fun libraryAll() = QueueSource(
            type = QueueSourceType.LIBRARY_ALL,
            id = "library_all",
            label = "全部曲库",
        )

        fun libraryFavorites() = QueueSource(
            type = QueueSourceType.LIBRARY_FAVORITES,
            id = "library_favorites",
            label = "我喜欢",
        )

        fun libraryCached() = QueueSource(
            type = QueueSourceType.LIBRARY_CACHED,
            id = "library_cached",
            label = "离线已缓存",
        )

        fun librarySearch(query: String = "") = QueueSource(
            type = QueueSourceType.LIBRARY_SEARCH,
            id = "library_search",
            label = if (query.isBlank()) "曲库搜索" else "曲库搜索：$query",
        )

        fun playlist(playlistId: String, playlistName: String) = QueueSource(
            type = QueueSourceType.PLAYLIST,
            id = playlistId,
            label = "歌单：$playlistName",
        )

        fun collection(collectionKey: String, collectionTitle: String) = QueueSource(
            type = QueueSourceType.COLLECTION,
            id = collectionKey,
            label = "合集：$collectionTitle",
        )

        fun imported(label: String = "导入曲目") = QueueSource(
            type = QueueSourceType.IMPORT,
            id = "import",
            label = label,
        )

        fun discoverPreview(label: String = "发现") = QueueSource(
            type = QueueSourceType.DISCOVER_PREVIEW,
            id = "discover_preview",
            label = label.ifBlank { "发现" },
        )
    }
}

/**
 * Pure, JVM-testable dual-layer playback queue and trim-window state machine.
 *
 * Maintains both [originalItems] (the canonical unshuffled list) and active [items]
 * (identical to [originalItems] in non-shuffle modes, or an explicit Fisher-Yates permutation
 * in [PlayMode.SHUFFLE] with the active track anchored at index `0` when entering shuffle).
 * Because ExoPlayer runs with `shuffleModeEnabled = false` on [items], the queue UI, Next/Prev
 * navigation, lockscreen controls, and `insertNext` are 100% WYSIWYG.
 */
data class PlaybackQueue(
    val items: List<TrackItem> = emptyList(),
    val currentIndex: Int = -1,
    val playMode: PlayMode = PlayMode.LIST_LOOP,
    val originalItems: List<TrackItem> = items,
    val source: QueueSource = QueueSource.NONE,
) {
    val currentTrack: TrackItem?
        get() = items.getOrNull(currentIndex)

    fun isEmpty(): Boolean = items.isEmpty()

    fun withTracks(
        tracks: List<TrackItem>,
        startIndex: Int = 0,
        source: QueueSource = QueueSource.NONE,
        playMode: PlayMode = this.playMode,
        random: Random = Random.Default,
    ): PlaybackQueue {
        if (tracks.isEmpty()) {
            return copy(
                items = emptyList(),
                originalItems = emptyList(),
                currentIndex = -1,
                playMode = playMode,
                source = source,
            )
        }
        val selectedId = tracks[startIndex.coerceIn(0, tracks.lastIndex)].id
        val unique = tracks.distinctBy { it.id }
        val clamped = unique.indexOfFirst { it.id == selectedId }
        if (playMode == PlayMode.SHUFFLE) {
            val anchor = unique[clamped]
            val remaining = unique.filterIndexed { index, _ -> index != clamped }
            val shuffled = listOf(anchor) + fisherYatesShuffled(remaining, random)
            return PlaybackQueue(
                items = shuffled,
                currentIndex = 0,
                playMode = PlayMode.SHUFFLE,
                originalItems = unique,
                source = source,
            )
        }
        return PlaybackQueue(
            items = unique,
            currentIndex = clamped,
            playMode = playMode,
            originalItems = unique,
            source = source,
        )
    }

    /**
     * Starts a fresh [PlayMode.SHUFFLE] queue over [tracks] with a full Fisher-Yates permutation
     * so even the initial track at index `0` is randomly selected.
     */
    fun withShuffledTracks(
        tracks: List<TrackItem>,
        source: QueueSource = QueueSource.NONE,
        random: Random = Random.Default,
    ): PlaybackQueue {
        if (tracks.isEmpty()) {
            return copy(
                items = emptyList(),
                originalItems = emptyList(),
                currentIndex = -1,
                playMode = PlayMode.SHUFFLE,
                source = source,
            )
        }
        val unique = tracks.distinctBy { it.id }
        val shuffled = fisherYatesShuffled(unique, random)
        return PlaybackQueue(
            items = shuffled,
            currentIndex = 0,
            playMode = PlayMode.SHUFFLE,
            originalItems = unique,
            source = source,
        )
    }

    fun selectTrackById(trackId: String): PlaybackQueue {
        val idx = items.indexOfFirst { it.id == trackId }
        return if (idx >= 0) copy(currentIndex = idx) else this
    }

    fun selectIndex(index: Int): PlaybackQueue {
        if (index !in items.indices) return this
        return copy(currentIndex = index)
    }

    /**
     * Inserts [track] immediately after [currentIndex] (`currentIndex + 1`) so it plays next
     * in both normal and [PlayMode.SHUFFLE] modes. If [track] is already elsewhere in the queue,
     * moves it to `currentIndex + 1` without duplicating its ID.
     */
    fun insertNext(track: TrackItem): PlaybackQueue {
        if (items.isEmpty()) {
            return copy(
                items = listOf(track),
                originalItems = listOf(track),
                currentIndex = 0,
            )
        }
        val active = currentTrack
        if (active != null && active.id == track.id) {
            return this
        }

        val mutableActive = items.toMutableList()
        var nextCurrentIndex = currentIndex.coerceIn(0, mutableActive.lastIndex)
        val existingIdx = mutableActive.indexOfFirst { it.id == track.id }
        if (existingIdx >= 0) {
            mutableActive.removeAt(existingIdx)
            if (existingIdx < nextCurrentIndex) {
                nextCurrentIndex -= 1
            }
        }
        val insertPos = (nextCurrentIndex + 1).coerceIn(0, mutableActive.size)
        mutableActive.add(insertPos, track)

        val nextOriginal = if (playMode != PlayMode.SHUFFLE) {
            mutableActive.toList()
        } else {
            val baseOrig = originalItems.ifEmpty { items }.toMutableList()
            if (baseOrig.none { it.id == track.id }) {
                val origCurIdx = active?.let { a -> baseOrig.indexOfFirst { it.id == a.id } } ?: -1
                if (origCurIdx >= 0) {
                    baseOrig.add(origCurIdx + 1, track)
                } else {
                    baseOrig.add(track)
                }
            }
            baseOrig
        }

        return copy(
            items = mutableActive,
            originalItems = nextOriginal,
            currentIndex = nextCurrentIndex,
        )
    }

    /**
     * Inserts [track] at the exact [index] (clamped) without changing the currently playing track
     * logically; when inserted before `currentIndex`, the current index shifts right. If [track]
     * already exists in the queue this is a no-op. Used by queue-removal undo (`DEC-4` U1).
     */
    fun insertAt(index: Int, track: TrackItem): PlaybackQueue {
        if (items.any { it.id == track.id }) return this
        if (items.isEmpty()) {
            return copy(
                items = listOf(track),
                originalItems = listOf(track),
                currentIndex = 0,
            )
        }
        val clamped = index.coerceIn(0, items.size)
        val nextItems = items.toMutableList().apply { add(clamped, track) }
        val nextCurrentIndex = if (clamped <= currentIndex) currentIndex + 1 else currentIndex
        val nextOriginal = if (playMode != PlayMode.SHUFFLE) {
            nextItems.toList()
        } else {
            val baseOrig = originalItems.ifEmpty { items }
            if (baseOrig.any { it.id == track.id }) {
                baseOrig
            } else {
                val activeId = items.getOrNull(currentIndex)?.id
                val origCurrentIdx = activeId?.let { id -> baseOrig.indexOfFirst { it.id == id } } ?: -1
                val insertPos = if (origCurrentIdx >= 0) origCurrentIdx + 1 else baseOrig.size
                baseOrig.toMutableList().apply { add(insertPos.coerceIn(0, size), track) }
            }
        }
        return copy(
            items = nextItems,
            originalItems = nextOriginal,
            currentIndex = nextCurrentIndex.coerceIn(0, nextItems.lastIndex),
        )
    }

    /**
     * Moves the item at [fromIndex] to [toIndex] while keeping the same logical current track.
     *
     * In non-shuffle modes the visible order is the canonical [originalItems] order so toggling
     * shuffle off preserves the user's manual reorder (WYSIWYG). In [PlayMode.SHUFFLE] the
     * canonical [originalItems] list MUST stay untouched: reordering is a session-only operation
     * on the active shuffled list, and leaving shuffle must restore the pre-shuffle canonical
     * order (L-08 / Batch V1).
     */
    fun moveItem(fromIndex: Int, toIndex: Int): PlaybackQueue {
        if (fromIndex !in items.indices || toIndex !in items.indices) return this
        if (fromIndex == toIndex) return this
        val currentId = currentTrack?.id
        val nextItems = items.toMutableList()
        val moved = nextItems.removeAt(fromIndex)
        nextItems.add(toIndex.coerceIn(0, nextItems.size), moved)
        val nextCurrentIndex = currentId
            ?.let { id -> nextItems.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: currentIndex.coerceIn(0, nextItems.lastIndex)
        return copy(
            items = nextItems,
            currentIndex = nextCurrentIndex,
            originalItems = if (playMode == PlayMode.SHUFFLE) originalItems else nextItems.toList(),
        )
    }

    /**
     * Moves the item at [index] immediately after the currently playing track. No-op when
     * [index] is already current or already the next item. Keeps [currentIndex] pinned to the
     * same track. In [PlayMode.SHUFFLE] the canonical [originalItems] list is preserved so
     * "play next" never destroys the pre-shuffle library order.
     */
    fun moveToPlayNext(index: Int): PlaybackQueue {
        if (index !in items.indices) return this
        if (currentIndex !in items.indices) return this
        if (index == currentIndex) return this
        val currentId = items[currentIndex].id
        val nextItems = items.toMutableList()
        val moved = nextItems.removeAt(index)
        val newCurrentIdx = nextItems.indexOfFirst { it.id == currentId }
        if (newCurrentIdx < 0) return this
        val targetIdx = newCurrentIdx + 1
        if (index == targetIdx) return this
        nextItems.add(targetIdx.coerceIn(0, nextItems.size), moved)
        return copy(
            items = nextItems,
            currentIndex = newCurrentIdx,
            originalItems = if (playMode == PlayMode.SHUFFLE) originalItems else nextItems.toList(),
        )
    }

    /**
     * Appends [tracks] to the end of the queue, skipping track IDs already present.
     */
    fun appendToEnd(tracks: List<TrackItem>): PlaybackQueue {
        if (tracks.isEmpty()) return this
        if (items.isEmpty()) {
            val unique = tracks.distinctBy { it.id }
            return copy(
                items = unique,
                originalItems = unique,
                currentIndex = 0,
            )
        }
        val existingIds = items.mapTo(HashSet()) { it.id }
        val fresh = tracks.filter { existingIds.add(it.id) }
        if (fresh.isEmpty()) return this

        val baseOrig = originalItems.ifEmpty { items }
        val origIds = baseOrig.mapTo(HashSet()) { it.id }
        val freshOrig = fresh.filter { origIds.add(it.id) }

        return copy(
            items = items + fresh,
            originalItems = baseOrig + freshOrig,
        )
    }

    fun removeAt(index: Int): PlaybackQueue {
        if (index !in items.indices) return this
        val removed = items[index]
        val remaining = items.toMutableList().apply { removeAt(index) }
        val remainingOriginal = originalItems.filterNot { it.id == removed.id }
        if (remaining.isEmpty()) {
            return copy(
                items = emptyList(),
                originalItems = emptyList(),
                currentIndex = -1,
                source = QueueSource.NONE,
            )
        }
        val nextIndex = when {
            index < currentIndex -> currentIndex - 1
            // L-08: removing the current tail track in list-loop/shuffle wraps to the head of
            // the remaining queue instead of silently stepping BACK to the previous track.
            // ORDER_ONCE keeps the previous item selected; the controller turns that into a
            // clean paused "queue finished" state instead of replaying anything.
            index == currentIndex && index == items.lastIndex && playMode != PlayMode.ORDER_ONCE -> 0
            index == currentIndex -> currentIndex.coerceAtMost(remaining.lastIndex)
            else -> currentIndex
        }
        return copy(
            items = remaining,
            originalItems = if (remainingOriginal.isEmpty()) remaining else remainingOriginal,
            currentIndex = nextIndex,
        )
    }

    fun clear(): PlaybackQueue = copy(
        items = emptyList(),
        originalItems = emptyList(),
        currentIndex = -1,
        source = QueueSource.NONE,
    )

    fun updateTrack(updated: TrackItem): PlaybackQueue {
        val inItems = items.any { it.id == updated.id }
        val inOrig = originalItems.any { it.id == updated.id }
        if (!inItems && !inOrig) return this
        return copy(
            items = items.map { if (it.id == updated.id) updated else it },
            originalItems = originalItems.map { if (it.id == updated.id) updated else it },
        )
    }

    /**
     * Promotes an ephemeral preview track to its formal library track in place, preserving both
     * active and original ordering. Any already-present duplicate of [realTrack] is removed so the
     * queue never contains duplicate IDs, and [currentIndex] keeps pointing at the same logical slot.
     */
    fun promoteTrack(oldId: String, realTrack: TrackItem): PlaybackQueue {
        if (oldId == realTrack.id) return updateTrack(realTrack)
        val oldIdx = items.indexOfFirst { it.id == oldId }
        if (oldIdx < 0) return this

        val activeId = if (currentTrack?.id == oldId) realTrack.id else currentTrack?.id
        fun promote(tracks: List<TrackItem>) = tracks
            .filterNot { it.id == realTrack.id }
            .map { if (it.id == oldId) realTrack else it }
        val nextItems = promote(items)
        val nextCurrentIndex = nextItems.indexOfFirst { it.id == activeId }
        val nextOriginal = promote(originalItems.ifEmpty { items })
        return copy(
            items = nextItems,
            originalItems = nextOriginal,
            currentIndex = if (nextCurrentIndex in nextItems.indices) nextCurrentIndex else 0,
        )
    }

    fun syncWithLibrary(tracksById: Map<String, TrackItem>): PlaybackQueue {
        if (items.isEmpty() && originalItems.isEmpty()) return this
        return copy(
            items = items.map { tracksById[it.id] ?: it },
            originalItems = originalItems.map { tracksById[it.id] ?: it },
        )
    }

    /**
     * Switches playback mode, seamlessly shuffling or restoring [originalItems] while keeping
     * the currently playing track intact.
     */
    fun withPlayMode(targetMode: PlayMode, random: Random = Random.Default): PlaybackQueue {
        if (targetMode == playMode) return this
        if (items.isEmpty()) return copy(playMode = targetMode)

        val activeTrack = currentTrack
        val canonicalBase = originalItems.ifEmpty { items }

        return when {
            targetMode == PlayMode.SHUFFLE -> {
                if (activeTrack != null) {
                    val activeIdx = canonicalBase.indexOfFirst { it.id == activeTrack.id }
                    val rest = if (activeIdx >= 0) {
                        canonicalBase.filterIndexed { idx, _ -> idx != activeIdx }
                    } else {
                        canonicalBase.filter { it.id != activeTrack.id }
                    }
                    val shuffled = listOf(activeTrack) + fisherYatesShuffled(rest, random)
                    copy(
                        items = shuffled,
                        originalItems = canonicalBase,
                        currentIndex = 0,
                        playMode = PlayMode.SHUFFLE,
                    )
                } else {
                    copy(
                        items = fisherYatesShuffled(canonicalBase, random),
                        originalItems = canonicalBase,
                        currentIndex = 0,
                        playMode = PlayMode.SHUFFLE,
                    )
                }
            }

            playMode == PlayMode.SHUFFLE -> {
                val restoredIdx = activeTrack
                    ?.let { active -> canonicalBase.indexOfFirst { it.id == active.id }.takeIf { it >= 0 } }
                    ?: currentIndex.coerceIn(0, canonicalBase.lastIndex)
                copy(
                    items = canonicalBase,
                    originalItems = canonicalBase,
                    currentIndex = restoredIdx,
                    playMode = targetMode,
                )
            }

            else -> copy(playMode = targetMode)
        }
    }

    fun nextPlayMode(random: Random = Random.Default): PlaybackQueue =
        withPlayMode(playMode.next(), random)

    /**
     * Produces a fresh Fisher-Yates permutation for the next shuffled round, avoiding repeating
     * the last played track as the first track of the new round when possible.
     */
    fun reshuffleForNextRound(random: Random = Random.Default): PlaybackQueue {
        if (items.isEmpty()) return this
        if (items.size == 1) return copy(currentIndex = 0)
        val lastPlayedId = items.last().id
        val nextOrder = fisherYatesShuffled(items, random).toMutableList()
        if (nextOrder.first().id == lastPlayedId) {
            val swapCandidates = (1..nextOrder.lastIndex).filter { nextOrder[it].id != lastPlayedId }
            if (swapCandidates.isNotEmpty()) {
                val swapIdx = swapCandidates[random.nextInt(swapCandidates.size)]
                val tmp = nextOrder[0]
                nextOrder[0] = nextOrder[swapIdx]
                nextOrder[swapIdx] = tmp
            }
        }
        return copy(items = nextOrder, currentIndex = 0)
    }

    /**
     * Keeps the current item at index `0` untouched (gapless playback) while reshuffling all
     * following tracks for a fresh shuffle round.
     */
    fun reshuffleTailAfterFirst(random: Random = Random.Default): PlaybackQueue {
        if (items.size <= 2) return this
        val head = items.first()
        val tail = fisherYatesShuffled(items.drop(1), random)
        return copy(items = listOf(head) + tail, currentIndex = 0)
    }

    /**
     * Resolves the next index when moving forward.
     *
     * @param isAutoAdvance `true` when triggered by track end / trimEnd cutoff,
     *   `false` when the user explicitly tapped "Next".
     * @return `null` when the queue is empty or [PlayMode.ORDER_ONCE] has reached the last track.
     */
    fun nextIndex(isAutoAdvance: Boolean): Int? {
        if (items.isEmpty()) return null
        if (currentIndex !in items.indices) return 0

        if (isAutoAdvance && playMode == PlayMode.REPEAT_ONE) {
            return currentIndex
        }

        if (playMode == PlayMode.ORDER_ONCE) {
            return if (currentIndex >= items.lastIndex) null else currentIndex + 1
        }

        return (currentIndex + 1) % items.size
    }

    /**
     * Resolves the previous index.
     *
     * In [PlayMode.SHUFFLE], steps strictly backwards through the explicit shuffled [items] history.
     * In [PlayMode.ORDER_ONCE], clamps at index `0` instead of wrapping to the end.
     */
    fun previousIndex(): Int? {
        if (items.isEmpty()) return null
        if (currentIndex !in items.indices) return 0

        if (playMode == PlayMode.ORDER_ONCE) {
            return if (currentIndex <= 0) 0 else currentIndex - 1
        }

        return if (currentIndex - 1 < 0) items.lastIndex else currentIndex - 1
    }

    fun advanceNext(isAutoAdvance: Boolean, random: Random = Random.Default): PlaybackQueue {
        if (items.isEmpty()) return this
        if (playMode == PlayMode.SHUFFLE && currentIndex == items.lastIndex && items.size > 1) {
            return reshuffleForNextRound(random)
        }
        val target = nextIndex(isAutoAdvance) ?: return this
        return copy(currentIndex = target)
    }

    fun advancePrevious(): PlaybackQueue {
        val target = previousIndex() ?: return this
        return copy(currentIndex = target)
    }

    companion object {
        val PLAYBACK_SPEED_OPTIONS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

        internal fun <T> fisherYatesShuffled(list: List<T>, random: Random = Random.Default): List<T> {
            if (list.size <= 1) return list.toList()
            val result = list.toMutableList()
            for (i in result.lastIndex downTo 1) {
                val j = random.nextInt(i + 1)
                val tmp = result[i]
                result[i] = result[j]
                result[j] = tmp
            }
            return result
        }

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
