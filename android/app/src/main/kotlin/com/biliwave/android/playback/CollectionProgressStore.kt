package com.biliwave.android.playback

import android.content.Context
import androidx.core.content.edit
import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.TrackItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Minimal key-value persistence backend decoupling [CollectionProgressStore] from Android
 * `SharedPreferences` so the store can be 100% tested on the JVM.
 */
interface ProgressKeyValueBackend {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/** Production [ProgressKeyValueBackend] backed by Android `SharedPreferences`. */
class SharedPreferencesProgressBackend(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : ProgressKeyValueBackend {

    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit { putString(key, value) }
    }

    override fun remove(key: String) {
        prefs.edit { remove(key) }
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "biliwave_collection_progress"
    }
}

/** Pure JVM in-memory [ProgressKeyValueBackend] for unit tests. */
class InMemoryProgressBackend : ProgressKeyValueBackend {
    private val store = LinkedHashMap<String, String>()
    var writeCount: Int = 0
        private set

    override fun getString(key: String): String? = store[key]

    override fun putString(key: String, value: String) {
        store[key] = value
        writeCount++
    }

    override fun remove(key: String) {
        store.remove(key)
    }
}

/**
 * Persists resume progress (last episode + playback position) for multi-part/chapter collections
 * and standalone long-form audio tracks (`>= 10` minutes) without causing high-frequency disk
 * churn on `library.json`.
 *
 * Keeps at most [maxEntries] (default 200) most recently updated entries via LRU eviction on
 * `updatedAtEpochMs`, and exposes a reactive [progressMap] `StateFlow` for Compose UI.
 */
class CollectionProgressStore(
    private val backend: ProgressKeyValueBackend,
    private val maxEntries: Int = MAX_ENTRIES,
    private val throttleIntervalMs: Long = DEFAULT_THROTTLE_MS,
    deferInitialLoad: Boolean = false,
) {

    constructor(context: Context) : this(SharedPreferencesProgressBackend(context))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val lock = Any()
    private val lastPersistedMeta = HashMap<String, PersistedThrottleStamp>()

    @Volatile
    private var loaded: Boolean = !deferInitialLoad

    private val _progressMap = MutableStateFlow(if (deferInitialLoad) emptyMap() else loadPersisted())
    val progressMap: StateFlow<Map<String, CollectionProgress>> = _progressMap.asStateFlow()

    /**
     * Loads the persisted JSON once, from a background dispatcher, when constructed with
     * [deferInitialLoad] so Android cold start never blocks the main thread (`F-03`).
     */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            ensureLoadedLocked()
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        _progressMap.value = loadPersisted()
        loaded = true
    }

    /** Returns the persisted [CollectionProgress] for [collectionKey], or `null` if none exists. */
    fun getProgress(collectionKey: String): CollectionProgress? {
        ensureLoaded()
        return _progressMap.value[collectionKey]
    }

    /** Returns `true` if a standalone track's duration qualifies for long-audio resume tracking (`>= 10` min). */
    fun shouldTrackLongAudioProgress(durationSec: Long): Boolean =
        Companion.shouldTrackLongAudioProgress(durationSec)

    /** Returns `true` when playback is within [NEAR_END_THRESHOLD_MS] (5 seconds) of the track end. */
    fun isNearTrackEnd(positionMs: Long, durationMs: Long): Boolean =
        Companion.isNearTrackEnd(positionMs, durationMs)

    /**
     * Records playback progress for [collectionKey] at [track] and [positionMs].
     *
     * - Applies [throttleIntervalMs] (5 seconds) throttling for repeated writes on the same
     *   `(collectionKey, track.id)` unless [force] is `true` (use `force = true` on pause,
     *   track switch, or app backgrounding).
     * - Switching to a different `track.id` within the same collection bypasses throttling so
     *   episode changes are captured immediately.
     * - When [orderedTracks] is supplied and playback is within 5 seconds of the end,
     *   automatically delegates to [advanceOnTrackCompleted].
     */
    fun recordProgress(
        collectionKey: String,
        track: TrackItem,
        positionMs: Long,
        durationMs: Long,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        orderedTracks: List<TrackItem>? = null,
        advanceOnNearEnd: Boolean = true,
    ) {
        val cleanKey = collectionKey.trim()
        if (cleanKey.isEmpty() || track.id.isBlank()) return

        val effectiveDurationMs = when {
            durationMs > 0L -> durationMs
            track.duration > 0L -> track.duration * 1_000L
            else -> 0L
        }
        val clampedPositionMs = if (effectiveDurationMs > 0L) {
            positionMs.coerceIn(0L, effectiveDurationMs)
        } else {
            positionMs.coerceAtLeast(0L)
        }

        if (advanceOnNearEnd && orderedTracks != null && isNearTrackEnd(clampedPositionMs, effectiveDurationMs)) {
            advanceOnTrackCompleted(
                collectionKey = cleanKey,
                completedTrack = track,
                orderedTracks = orderedTracks,
                nowMs = nowMs,
            )
            return
        }

        synchronized(lock) {
            // BW-011: ensure persisted entries are hydrated before any write overwrites the store.
            ensureLoadedLocked()
            if (!force) {
                val stamp = lastPersistedMeta[cleanKey]
                if (stamp != null &&
                    stamp.trackId == track.id &&
                    nowMs >= stamp.savedAtMs &&
                    (nowMs - stamp.savedAtMs) < throttleIntervalMs
                ) {
                    return
                }
            }

            val entry = CollectionProgress(
                collectionKey = cleanKey,
                lastTrackId = track.id,
                lastPage = track.page.coerceAtLeast(1),
                lastPositionMs = clampedPositionMs,
                lastDurationMs = effectiveDurationMs,
                completed = false,
                updatedAtEpochMs = nowMs,
            )
            putAndPersistLocked(cleanKey, entry, nowMs)
        }
    }

    /**
     * Advances resume progress when [completedTrack] finishes naturally (or stops within 5 seconds
     * of the end) inside [orderedTracks]:
     * - If a next part exists in [orderedTracks], points resume progress to that next track at `0L`.
     * - If [completedTrack] is the last part in [orderedTracks], marks the collection `completed = true`.
     */
    fun advanceOnTrackCompleted(
        collectionKey: String,
        completedTrack: TrackItem,
        orderedTracks: List<TrackItem>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cleanKey = collectionKey.trim()
        if (cleanKey.isEmpty() || orderedTracks.isEmpty()) return

        val currentIndex = orderedTracks.indexOfFirst { it.id == completedTrack.id }
        if (currentIndex < 0) return

        val entry = if (currentIndex + 1 < orderedTracks.size) {
            val nextTrack = orderedTracks[currentIndex + 1]
            CollectionProgress(
                collectionKey = cleanKey,
                lastTrackId = nextTrack.id,
                lastPage = nextTrack.page.coerceAtLeast(1),
                lastPositionMs = 0L,
                lastDurationMs = nextTrack.duration.coerceAtLeast(0L) * 1_000L,
                completed = false,
                updatedAtEpochMs = nowMs,
            )
        } else {
            val finalDurMs = completedTrack.duration.coerceAtLeast(0L) * 1_000L
            CollectionProgress(
                collectionKey = cleanKey,
                lastTrackId = completedTrack.id,
                lastPage = completedTrack.page.coerceAtLeast(1),
                lastPositionMs = finalDurMs,
                lastDurationMs = finalDurMs,
                completed = true,
                updatedAtEpochMs = nowMs,
            )
        }

        synchronized(lock) {
            // BW-011: hydrate deferred store before writing so prior entries are never wiped.
            ensureLoadedLocked()
            putAndPersistLocked(cleanKey, entry, nowMs)
        }
    }

    /**
     * Resolves `(trackIndexInOrderedList, seekPositionMs)` for resuming [collection].
     *
     * Returns `(0, 0L)` when no progress is stored, when the collection is already marked
     * `completed`, or when `lastTrackId` no longer exists in `collection.tracks`.
     */
    fun resolveResumeTarget(collection: LibraryCollectionItem): Pair<Int, Long> {
        ensureLoaded()
        if (collection.tracks.isEmpty()) return 0 to 0L
        val progress = _progressMap.value[collection.key] ?: return 0 to 0L
        if (progress.completed) return 0 to 0L

        val index = collection.tracks.indexOfFirst { it.id == progress.lastTrackId }
        if (index < 0) return 0 to 0L

        val trackDurMs = collection.tracks[index].duration.coerceAtLeast(0L) * 1_000L
        val maxDurMs = maxOf(progress.lastDurationMs, trackDurMs)
        val seekMs = if (maxDurMs > 0L) {
            progress.lastPositionMs.coerceIn(0L, maxDurMs)
        } else {
            progress.lastPositionMs.coerceAtLeast(0L)
        }
        return index to seekMs
    }

    /** Removes persisted progress for [collectionKey]. */
    fun clearProgress(collectionKey: String) {
        val cleanKey = collectionKey.trim()
        if (cleanKey.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked()
            lastPersistedMeta.remove(cleanKey)
            val current = _progressMap.value
            if (cleanKey !in current) return
            val next = current.toMutableMap().apply { remove(cleanKey) }
            persistMapLocked(next)
        }
    }

    /** Removes all stored progress entries whose keys are no longer in [validKeys]. */
    fun pruneRemovedCollections(validKeys: Set<String>) {
        synchronized(lock) {
            ensureLoadedLocked()
            val current = _progressMap.value
            val next = current.filterKeys { it in validKeys }
            if (next.size == current.size) return
            lastPersistedMeta.keys.retainAll(validKeys)
            persistMapLocked(next)
        }
    }

    private fun putAndPersistLocked(
        collectionKey: String,
        entry: CollectionProgress,
        nowMs: Long,
    ) {
        val next = _progressMap.value.toMutableMap()
        next[collectionKey] = entry
        val bounded = enforceLimit(next, maxEntries)
        lastPersistedMeta[collectionKey] = PersistedThrottleStamp(
            trackId = entry.lastTrackId,
            savedAtMs = nowMs,
        )
        lastPersistedMeta.keys.retainAll(bounded.keys)
        persistMapLocked(bounded)
    }

    private fun persistMapLocked(map: Map<String, CollectionProgress>) {
        _progressMap.value = map
        val serialized = json.encodeToString(map)
        backend.putString(KEY_PROGRESS_MAP, serialized)
    }

    private fun loadPersisted(): Map<String, CollectionProgress> {
        val raw = backend.getString(KEY_PROGRESS_MAP)?.trim()
        if (raw.isNullOrEmpty()) return emptyMap()
        val decoded = runCatching {
            json.decodeFromString<Map<String, CollectionProgress>>(raw)
        }.getOrDefault(emptyMap())
        val sanitized = decoded.filterKeys { it.isNotBlank() }
        return enforceLimit(sanitized, maxEntries)
    }

    private fun enforceLimit(
        map: Map<String, CollectionProgress>,
        limit: Int,
    ): Map<String, CollectionProgress> {
        val safeLimit = limit.coerceAtLeast(1)
        if (map.size <= safeLimit) return map.toMap()
        val kept = map.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, CollectionProgress>> { it.value.updatedAtEpochMs }
                    .thenBy { it.key },
            )
            .take(safeLimit)
        val result = LinkedHashMap<String, CollectionProgress>(kept.size)
        for ((k, v) in kept) {
            result[k] = v
        }
        return result
    }

    private data class PersistedThrottleStamp(
        val trackId: String,
        val savedAtMs: Long,
    )

    companion object {
        const val KEY_PROGRESS_MAP = "collection_progress_v1"
        const val MAX_ENTRIES = 200
        const val DEFAULT_THROTTLE_MS = 5_000L
        const val NEAR_END_THRESHOLD_MS = 5_000L
        const val LONG_AUDIO_THRESHOLD_SEC = 600L

        /** Returns `true` for long-form audio (`>= 600` seconds / 10 minutes). */
        fun shouldTrackLongAudioProgress(durationSec: Long): Boolean =
            durationSec >= LONG_AUDIO_THRESHOLD_SEC

        /** Returns `true` when playback is within 5 seconds of the track end. */
        fun isNearTrackEnd(positionMs: Long, durationMs: Long): Boolean =
            durationMs > 0L && (durationMs - positionMs.coerceAtLeast(0L)) <= NEAR_END_THRESHOLD_MS
    }
}
