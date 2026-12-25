package com.biliwave.android.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.PREVIEW_ID_PREFIX
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.QueueModeOverride
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.UniffiCoreGateway
import com.biliwave.android.core.playbackLyrics
import com.biliwave.android.core.playbackTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.biliwave_ffi.FfiException
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Lightweight persisted snapshot used for cold-start paused queue restoration
 * and background Service reconnection (`AU-07`).
 */
data class PersistedPlaybackSnapshot(
    val queueIds: List<String> = emptyList(),
    val originalQueueIds: List<String> = emptyList(),
    val currentIndex: Int = -1,
    val sourceType: String = QueueSourceType.UNKNOWN.wireValue,
    val sourceId: String = "",
    val sourceLabel: String = "",
    val playModeWire: String? = null,
    val isModeOverride: Boolean = false,
    val modeOverrideKind: String? = null,
    val modeOverrideId: String = "",
) {
    /** Rebuilds explicit [QueueModeOverride] provenance, tolerating pre-V1 snapshots. */
    fun queueModeOverride(): QueueModeOverride = when (modeOverrideKind) {
        MODE_OVERRIDE_PLAYLIST -> QueueModeOverride.PlaylistDefault(modeOverrideId)
        MODE_OVERRIDE_COLLECTION -> QueueModeOverride.CollectionGuard(modeOverrideId)
        MODE_OVERRIDE_NONE -> QueueModeOverride.None
        else -> if (isModeOverride) QueueModeOverride.PlaylistDefault("") else QueueModeOverride.None
    }

    companion object {
        const val MODE_OVERRIDE_NONE = "none"
        const val MODE_OVERRIDE_PLAYLIST = "playlist_default"
        const val MODE_OVERRIDE_COLLECTION = "collection_guard"

        fun modeOverrideKindOf(override: QueueModeOverride): String = when (override) {
            QueueModeOverride.None -> MODE_OVERRIDE_NONE
            is QueueModeOverride.PlaylistDefault -> MODE_OVERRIDE_PLAYLIST
            is QueueModeOverride.CollectionGuard -> MODE_OVERRIDE_COLLECTION
        }

        fun modeOverrideIdOf(override: QueueModeOverride): String = when (override) {
            QueueModeOverride.None -> ""
            is QueueModeOverride.PlaylistDefault -> override.playlistId
            is QueueModeOverride.CollectionGuard -> override.collectionKey
        }
    }
}

/**
 * Storage seam for [PersistedPlaybackSnapshot] (SharedPreferences on Android, in-memory in JVM tests).
 */
internal interface PlaybackStateStorage {
    fun save(snapshot: PersistedPlaybackSnapshot)
    fun load(): PersistedPlaybackSnapshot?
}

private class SharedPreferencesPlaybackStateStorage(
    private val appContext: Context,
) : PlaybackStateStorage {
    override fun save(snapshot: PersistedPlaybackSnapshot) {
        val ids = snapshot.queueIds.take(MAX_PERSISTED_QUEUE_SIZE).joinToString(",")
        val origIds = snapshot.originalQueueIds.take(MAX_PERSISTED_QUEUE_SIZE).joinToString(",")
        appContext.getSharedPreferences(PREFS_PLAYBACK_STATE, Context.MODE_PRIVATE).edit {
            putString(KEY_LAST_QUEUE_IDS, ids)
            putString(KEY_LAST_ORIGINAL_QUEUE_IDS, origIds)
            putInt(KEY_LAST_INDEX, snapshot.currentIndex)
            putString(KEY_LAST_QUEUE_SOURCE_TYPE, snapshot.sourceType)
            putString(KEY_LAST_QUEUE_SOURCE_ID, snapshot.sourceId)
            putString(KEY_LAST_QUEUE_SOURCE_LABEL, snapshot.sourceLabel)
            putString(KEY_LAST_PLAY_MODE, snapshot.playModeWire)
            putBoolean(KEY_MODE_OVERRIDE, snapshot.isModeOverride)
            putString(KEY_MODE_OVERRIDE_KIND, snapshot.modeOverrideKind)
            putString(KEY_MODE_OVERRIDE_ID, snapshot.modeOverrideId)
        }
    }

    override fun load(): PersistedPlaybackSnapshot? {
        val prefs = appContext.getSharedPreferences(PREFS_PLAYBACK_STATE, Context.MODE_PRIVATE)
        val rawIds = prefs.getString(KEY_LAST_QUEUE_IDS, null).orEmpty()
        val ids = rawIds.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (ids.isEmpty()) return null
        val rawOrigIds = prefs.getString(KEY_LAST_ORIGINAL_QUEUE_IDS, null).orEmpty()
        val origIds = rawOrigIds.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        return PersistedPlaybackSnapshot(
            queueIds = ids,
            originalQueueIds = origIds,
            currentIndex = prefs.getInt(KEY_LAST_INDEX, 0),
            sourceType = prefs.getString(KEY_LAST_QUEUE_SOURCE_TYPE, QueueSourceType.UNKNOWN.wireValue).orEmpty(),
            sourceId = prefs.getString(KEY_LAST_QUEUE_SOURCE_ID, "").orEmpty(),
            sourceLabel = prefs.getString(KEY_LAST_QUEUE_SOURCE_LABEL, "").orEmpty(),
            isModeOverride = prefs.getBoolean(KEY_MODE_OVERRIDE, false),
            playModeWire = prefs.getString(KEY_LAST_PLAY_MODE, null),
            modeOverrideKind = prefs.getString(KEY_MODE_OVERRIDE_KIND, null),
            modeOverrideId = prefs.getString(KEY_MODE_OVERRIDE_ID, "").orEmpty(),
        )
    }

    companion object {
        private const val MAX_PERSISTED_QUEUE_SIZE = PlaybackController.MAX_PERSISTED_QUEUE_SIZE
        private const val PREFS_PLAYBACK_STATE = "biliwave_playback_state"
        private const val KEY_LAST_QUEUE_IDS = "last_queue_ids"
        private const val KEY_LAST_ORIGINAL_QUEUE_IDS = "last_original_queue_ids"
        private const val KEY_LAST_INDEX = "last_index"
        private const val KEY_LAST_QUEUE_SOURCE_TYPE = "last_queue_source_type"
        private const val KEY_LAST_QUEUE_SOURCE_ID = "last_queue_source_id"
        private const val KEY_LAST_QUEUE_SOURCE_LABEL = "last_queue_source_label"
        private const val KEY_MODE_OVERRIDE = "is_mode_override"
        private const val KEY_MODE_OVERRIDE_KIND = "mode_override_kind"
        private const val KEY_MODE_OVERRIDE_ID = "mode_override_id"
        private const val KEY_LAST_PLAY_MODE = "last_play_mode"
    }
}

/**
 * High-frequency playback progress state (A-11).
 *
 * Emitted independently from [PlaybackUiState] so periodic progress ticks & seeks ONLY recompose
 * localized progress sliders, time labels, MiniPlayer thin progress bar, and active lyric rows.
 */
data class PlaybackProgressState(
    val currentPositionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeLyricIndex: Int = -1,
)

/**
 * Low-frequency UI-facing playback state shared by MiniPlayer and Fullscreen Now-Playing sheet.
 *
 * Only emits on track switches, play/pause/buffering transitions, quality, speed, play mode,
 * sleep timer, lyrics list/offset updates, or notice changes — NEVER on 500ms progress ticks (A-11).
 */
data class PlaybackUiState(
    val queue: PlaybackQueue = PlaybackQueue(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val qualityLabel: String = "",
    val activeCodecs: String = "",
    val isPreviewStream: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val lyrics: List<LyricLineItem> = emptyList(),
    val lyricSource: String = "",
    val lyricOffsetSec: Double = 0.0,
    val statusNotice: String? = null,
    val isErrorNotice: Boolean = false,
) {
    val currentTrack: TrackItem?
        get() = queue.currentTrack

    val playMode: PlayMode
        get() = queue.playMode
}

/**
 * Process-scoped playback controller connecting Compose UI to [BiliWavePlaybackService]
 * via Media3 [MediaController].
 *
 * Key capabilities (Batch 3):
 * - `A-01`: Loads ALL online + local queue tracks into ExoPlayer Timeline (`biliwave://track/{id}`),
 *   so background/lockscreen auto-advance and Bluetooth AVRCP Next/Prev work seamlessly.
 * - `A-02`: Re-hydrates active queue, current track, play/pause state, position, speed, and lyrics
 *   when reconnecting to an already-running background [BiliWavePlaybackService].
 * - `A-03`: Automatically recovers from HTTP 403/410 expired CDN URLs (e.g. >40-min compilations)
 *   via `resolveAudioStream(trackId, forceRefresh = true)` while preserving playback position (max 2 retries).
 * - `A-04`/`A-05`: Consistent [TrimCoordinateMapper] between ExoPlayer `ClippingConfiguration`
 *   (starts at relative `0L`) and absolute UI/lyric timeline.
 * - `A-08`: Cancellable jobs for play/lyrics/recovery preventing fast-switch races.
 * - `DEC-06`: Queue management, playback speed (0.75x–2.0x), and sleep timer (15/30/60m / end of track).
 */
@OptIn(UnstableApi::class)
class PlaybackController internal constructor(
    private val appContext: Context?,
    private val gateway: BiliWaveCoreGateway,
    private val mediaCacheManager: MediaCacheManager? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val connectServiceOnDemand: Boolean = true,
    private val stateStorage: PlaybackStateStorage? = appContext?.let { SharedPreferencesPlaybackStateStorage(it) },
    private val nanoTime: () -> Long = System::nanoTime,
    /**
     * Monotonic clock used by the sleep timer so device deep sleep never stretches the countdown
     * (`L-07`). JVM tests inject a fake clock; production uses [SystemClock.elapsedRealtime].
     */
    private val elapsedRealtime: () -> Long = {
        if (appContext == null) System.nanoTime() / 1_000_000L else SystemClock.elapsedRealtime()
    },
    private val mediaUri: (TrackItem) -> Uri? = ::trackUri,
    private val pauseAtEndDispatcher: ((Player, Boolean) -> Unit)? = null,
) {
    constructor(
        context: Context,
        gateway: BiliWaveCoreGateway,
        mediaCacheManager: MediaCacheManager? = null,
    ) : this(
        appContext = context.applicationContext,
        gateway = gateway,
        mediaCacheManager = mediaCacheManager,
        dispatcher = Dispatchers.Main.immediate,
        connectServiceOnDemand = true,
        stateStorage = SharedPreferencesPlaybackStateStorage(context.applicationContext),
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val recoveryPolicy = StreamRecoveryPolicy(StreamRecoveryPolicy.DEFAULT_MAX_RETRIES)

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private val _progressState = MutableStateFlow(PlaybackProgressState())
    val progressState: StateFlow<PlaybackProgressState> = _progressState.asStateFlow()

    private val _sleepTimerState = MutableStateFlow(SleepTimerState())
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    /** Emits updated [TrackItem] whenever playCount is incremented so ViewModel stays in sync (`AU-07`). */
    private val _playCountIncremented = MutableSharedFlow<TrackItem>(extraBufferCapacity = 16)
    val playCountIncremented: SharedFlow<TrackItem> = _playCountIncremented.asSharedFlow()

    /**
     * Emits the completed [TrackItem] on natural track completion (`MEDIA_ITEM_TRANSITION_REASON_AUTO`,
     * `STATE_ENDED`, or `END_OF_MEDIA_ITEM`) so collection resume progress advances without 5s sample lag (`BW-041`).
     */
    private val _trackCompleted = MutableSharedFlow<TrackItem>(extraBufferCapacity = 16)
    val trackCompleted: SharedFlow<TrackItem> = _trackCompleted.asSharedFlow()

    /**
     * Non-playback operation errors (e.g. lyric offset persistence failure, `BW-105`) surfaced to
     * ViewModel toast feedback without setting playback `isErrorNotice` (which rewires Play/Pause to retry).
     */
    private val _operationErrors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val operationErrors: SharedFlow<String> = _operationErrors.asSharedFlow()

    /** Snapshot of a track's real-time playback position for accurate pause/switch flushes (`BW-041`). */
    data class TrackPositionSnapshot(
        val trackId: String,
        val positionMs: Long,
        val durationMs: Long,
    )

    // Allocation-free real-time active + pre-switch position slots (`BW-041`).
    @Volatile
    private var activePositionTrackId: String? = null
    @Volatile
    private var activePositionMs: Long = 0L
    @Volatile
    private var activeDurationMs: Long = 0L
    @Volatile
    private var previousPositionTrackId: String? = null
    @Volatile
    private var previousPositionMs: Long = 0L
    @Volatile
    private var previousDurationMs: Long = 0L

    @Volatile
    var lastNaturallyCompletedTrackId: String? = null
        private set
    private var completedEmittedForCurrentTrack: Boolean = false

    /**
     * Returns the most recent real-time position recorded for [trackId] (either the active track
     * or the track that was just switched away from), avoiding 5-second sampling lag (`BW-041`).
     */
    fun lastPositionForTrack(trackId: String): TrackPositionSnapshot? {
        val activeId = activePositionTrackId
        if (activeId == trackId) {
            return TrackPositionSnapshot(activeId, activePositionMs, activeDurationMs)
        }
        val prevId = previousPositionTrackId
        if (prevId == trackId) {
            return TrackPositionSnapshot(prevId, previousPositionMs, previousDurationMs)
        }
        return null
    }

    private fun recordLastTrackPosition(trackId: String?, positionMs: Long, durationMs: Long) {
        if (trackId.isNullOrBlank()) return
        val prevActiveId = activePositionTrackId
        if (prevActiveId != null && prevActiveId != trackId) {
            previousPositionTrackId = prevActiveId
            previousPositionMs = activePositionMs
            previousDurationMs = activeDurationMs
        }
        activePositionTrackId = trackId
        activePositionMs = positionMs.coerceAtLeast(0L)
        activeDurationMs = durationMs.coerceAtLeast(0L)
    }

    private fun emitTrackCompletedIfNeeded(track: TrackItem?) {
        if (track == null || track.isPreview) return
        if (completedEmittedForCurrentTrack) return
        completedEmittedForCurrentTrack = true
        lastNaturallyCompletedTrackId = track.id
        _trackCompleted.tryEmit(track)
    }

    @Volatile
    private var mediaController: Player? = null

    /**
     * Explicit queue-mode provenance (`L-08`) replacing the ambiguous boolean flag so a
     * playlist default or a collection anti-shuffle guard can never be confused with each other.
     */
    private var modeOverride: QueueModeOverride = QueueModeOverride.None

    val currentModeOverride: QueueModeOverride
        get() = modeOverride

    val isModeOverride: Boolean
        get() = modeOverride.isActive

    /**
     * Monotonic transition generation (`L-03`). Every path that changes the target track bumps it
     * and cancels in-flight play/recovery jobs, so a slow 403 heal for the previous track can
     * never overwrite the new track's state or resume audio against the user's intent.
     */
    private val transitionGeneration = AtomicLong(0L)

    private val failureBreaker = ConsecutiveFailureCircuitBreaker()

    @Volatile
    private var connectionDeferred: CompletableDeferred<Player?> = CompletableDeferred()

    private val _highPrecisionProgress = MutableStateFlow(false)

    val isHighPrecisionProgressEnabled: Boolean
        get() = _highPrecisionProgress.value

    /**
     * Enables/disables 100ms lyric-sync progress sampling (`Batch V6 §4.2 / §6.3`).
     *
     * Expanded full-screen Now-Playing turns this on for responsive lyric follow-along; collapsed
     * or background states turn it off to revert to the 500ms power-saving cadence. Paused state
     * stays fully suspended with zero wakeups regardless of this flag.
     */
    fun setHighPrecisionProgress(enabled: Boolean) {
        _highPrecisionProgress.value = enabled
    }

    internal fun currentProgressPollIntervalMs(): Long =
        if (_highPrecisionProgress.value) HIGH_PRECISION_PROGRESS_POLL_INTERVAL_MS else PROGRESS_POLL_INTERVAL_MS

    private data class PendingPlaybackIntent(
        val queue: PlaybackQueue,
        val initialPositionMs: Long,
        val autoPlay: Boolean,
    )

    private var pendingPlaybackIntent: PendingPlaybackIntent? = null

    /**
     * In-process playback is a pure JVM test double. Production (`appContext != null`) NEVER
     * fakes "playing" audio: a missing MediaController surfaces a retryable error instead (`L-07`).
     */
    private val allowsInProcessFallback: Boolean = appContext == null

    private var pendingSeekUntilNs: Long? = null
    private var replacingCurrent = false
    private var resolving = false
    /** True while a track failure is retrying/exhausted: player events must not clear the error. */
    private var streamFailurePending = false
    private var lyricOffsetJob: Job? = null
    private val offsetMutex = Mutex()
    private val pendingOffsets = mutableMapOf<String, Double>()

    @Volatile
    private var connecting: Boolean = false

    private var progressJob: Job? = null
    private var playJob: Job? = null
    private var lyricsJob: Job? = null
    private var recoveryJob: Job? = null
    private var preResolveJob: Job? = null
    private var preResolveGeneration: Long = -1L
    private var preResolveTargetId: String? = null
    private var sleepTimerJob: Job? = null
    private var simPlaybackActive: Boolean = false
    private var knownTracksById: Map<String, TrackItem> = emptyMap()
    private val controllerResolvedIds = mutableSetOf<String>()
    /** Media3 still reports the legacy preview mediaId after an in-place promotion. */
    private val mediaIdToCanonicalTrackId = mutableMapOf<String, String>()
    private val canonicalTrackIdToMediaId = mutableMapOf<String, String>()
    private var cachedLyricTimesSec: List<Double> = emptyList()

    private val streamResolvedListener = StreamResolutionRegistry.Listener { trackId, stream ->
        scope.launch {
            val current = _state.value.currentTrack ?: return@launch
            val resolvedTrackId = mediaIdToCanonicalTrackId[trackId] ?: trackId
            if (current.id == resolvedTrackId) {
                _state.update { st ->
                    val nextQuality = stream.qualityLabel.ifBlank { st.qualityLabel }
                    val nextNotice = if (stream.isPreview) PREVIEW_STREAM_NOTICE else st.statusNotice
                    val nextError = if (stream.isPreview) false else st.isErrorNotice
                    st.copy(
                        qualityLabel = nextQuality,
                        activeCodecs = stream.codecs.ifBlank { st.activeCodecs },
                        isPreviewStream = stream.isPreview,
                        statusNotice = nextNotice,
                        isErrorNotice = nextError,
                    )
                }
            }
        }
    }

    init {
        StreamResolutionRegistry.addListener(streamResolvedListener)
    }

    private fun PlaybackUiState.clearPlaybackNotice(): PlaybackUiState =
        if (isErrorNotice || (isPreviewStream && statusNotice == PREVIEW_STREAM_NOTICE)) {
            this
        } else {
            copy(statusNotice = null)
        }

    private fun acceptsPlayerEvent(): Boolean {
        val track = _state.value.currentTrack ?: return false
        return !simPlaybackActive && !resolving && !replacingCurrent && !streamFailurePending &&
            mediaIdMatchesTrack(mediaController?.currentMediaItem?.mediaId, track.id)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!acceptsPlayerEvent()) return
            _state.update {
                if (isPlaying) it.clearPlaybackNotice().copy(isPlaying = true)
                else it.copy(isPlaying = false)
            }
            if (isPlaying) {
                scheduleNextTrackPreResolveIfReady()
            } else {
                cancelPreResolve()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!acceptsPlayerEvent()) return
            // BW-009: Media3 pauseAtEndOfMediaItems triggers onPlayWhenReadyChanged(false, END_OF_MEDIA_ITEM)
            // rather than onMediaItemTransition or STATE_ENDED; clear the sleep timer and disarm the flag.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                val finishedTrack = _state.value.currentTrack
                if (finishedTrack != null && _state.value.playMode != PlayMode.REPEAT_ONE) {
                    emitTrackCompletedIfNeeded(finishedTrack)
                }
                if (!stopAfterCurrentTrack()) {
                    applyPauseAtEndOfMediaItems(false)
                }
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (!acceptsPlayerEvent()) return
            val track = _state.value.currentTrack ?: return
            if (!mediaIdMatchesTrack(newPosition.mediaItem?.mediaId, track.id)) return
            pendingSeekUntilNs = null
            val bounds = PlaybackQueue.computeTrimBoundsMs(track)
            updatePosition(TrimCoordinateMapper.playerPositionToAbsoluteMs(newPosition.positionMs, bounds))
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (replacingCurrent || resolving || simPlaybackActive) return
            val rawMediaId = mediaItem?.mediaId ?: return
            if (mediaController?.currentMediaItem?.mediaId != rawMediaId) return
            handleMediaItemTransition(rawMediaId, reason)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!acceptsPlayerEvent()) return
            when (playbackState) {
                Player.STATE_BUFFERING -> _state.update { it.copy(isBuffering = true) }
                Player.STATE_READY -> {
                    val track = _state.value.currentTrack
                    track?.let { recoveryPolicy.reset(it.id) }
                    // L-03: any actually playable track heals the consecutive-failure breaker.
                    failureBreaker.onTrackReady()
                    pendingPlaybackIntent = null
                    val bounds = track?.let { PlaybackQueue.computeTrimBoundsMs(it) } ?: TrimBoundsMs(0L, null)
                    val playerDur = mediaController?.duration?.takeIf { it > 0L } ?: 0L
                    val effEndMs = if (track != null) {
                        TrimCoordinateMapper.effectiveEndMs(bounds, playerDur, track.duration)
                    } else {
                        playerDur
                    }
                    _state.update {
                        it.clearPlaybackNotice().copy(isBuffering = false)
                    }
                    _progressState.update {
                        it.copy(
                            trimStartMs = bounds.startMs,
                            durationMs = effEndMs,
                        )
                    }
                    if (mediaController?.isPlaying == true || _state.value.isPlaying) {
                        scheduleNextTrackPreResolveIfReady()
                    }
                }
                Player.STATE_ENDED -> {
                    cancelPreResolve()
                    val endedTrack = _state.value.currentTrack
                    if (endedTrack != null && _state.value.playMode != PlayMode.REPEAT_ONE) {
                        emitTrackCompletedIfNeeded(endedTrack)
                    }
                    if (stopAfterCurrentTrack()) return
                    if (_state.value.playMode == PlayMode.ORDER_ONCE) {
                        mediaController?.pause()
                        _state.update {
                            it.copy(
                                isBuffering = false,
                                isPlaying = false,
                                statusNotice = ORDER_ONCE_FINISHED_NOTICE,
                                isErrorNotice = false,
                            )
                        }
                    } else {
                        _state.update { it.copy(isBuffering = false, isPlaying = false) }
                    }
                }
                Player.STATE_IDLE -> {
                    cancelPreResolve()
                    _state.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (acceptsPlayerEvent()) handlePlayerError(error)
        }
    }

    internal fun handleMediaItemTransition(rawMediaId: String, reason: Int, random: Random = Random.Default) {
        val mediaId = mediaIdToCanonicalTrackId[rawMediaId] ?: rawMediaId
        val prevTrack = _state.value.currentTrack
        val prevTrackId = prevTrack?.id
        // Lazy promotion on single-track repeat: a still-preview item that has since been
        // imported upgrades to the formal library identity without interrupting audio.
        prevTrack?.takeIf { it.isPreview }?.let { preview ->
            knownTracksById.values.firstOrNull { candidate ->
                !candidate.isPreview &&
                    candidate.bvid == preview.bvid &&
                    (preview.cid == 0L || candidate.cid == 0L || candidate.cid == preview.cid)
            }?.let { real -> promotePreviewTrack(preview.id, real) }
        }

        // BW-041: emit explicit track completion on natural auto-transition (`REASON_AUTO`),
        // never on `REASON_REPEAT` (`single` mode) or manual skips.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
            prevTrack != null &&
            !prevTrack.isPreview &&
            _state.value.playMode != PlayMode.REPEAT_ONE
        ) {
            emitTrackCompletedIfNeeded(prevTrack)
        }

        // AU-01: Track sleep-timer auto-stop so the transition preserves the notice and skips playCount++.
        val automatic = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        val stoppedBySleepTimer = automatic && stopAfterCurrentTrack()
        if (mediaId != prevTrackId) {
            // L-03: a real track change supersedes every in-flight recovery/load/pre-resolve generation,
            // so a late 403 heal for the old track can never resume old audio or overwrite new state.
            recoveryJob?.cancel()
            recoveryJob = null
            cancelPreResolve()
            transitionGeneration.incrementAndGet()
            resolving = false
            pendingPlaybackIntent = null
            val currentQueue = _state.value.queue
            val prevIdx = currentQueue.currentIndex
            var syncedQueue = if (currentQueue.items.any { it.id == mediaId }) {
                currentQueue.selectTrackById(mediaId)
            } else {
                mediaController?.let {
                    buildQueueFromController(it, currentQueue.playMode, currentQueue.source)
                } ?: currentQueue
            }
            // On SHUFFLE auto-wraparound from the last track back to index 0, reshuffle the tail
            // gaplessly behind the already-playing index 0 track so the next round has a fresh order.
            if (syncedQueue.playMode == PlayMode.SHUFFLE &&
                (automatic || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) &&
                prevIdx == currentQueue.items.lastIndex &&
                syncedQueue.currentIndex == 0 &&
                syncedQueue.items.size > 2
            ) {
                syncedQueue = syncedQueue.reshuffleTailAfterFirst(random)
                mediaController?.let { syncControllerAroundCurrentItem(it, syncedQueue) }
            }
            activateTrack(
                syncedQueue,
                rawMediaId,
                stoppedBySleepTimer,
                countPlay = reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            )
        }
    }

    private fun stopAfterCurrentTrack(): Boolean {
        if (_sleepTimerState.value.option != SleepTimerOption.AFTER_CURRENT_TRACK) return false
        cancelPreResolve()
        if (!simPlaybackActive) mediaController?.pause()
        clearSleepTimerInternal()
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                statusNotice = SLEEP_TIMER_AFTER_TRACK_NOTICE,
                isErrorNotice = false,
            )
        }
        return true
    }

    private fun activateTrack(
        syncedQueue: PlaybackQueue,
        rawMediaId: String,
        stoppedBySleepTimer: Boolean,
        countPlay: Boolean = true,
    ) {
        var effectiveQueue = syncedQueue
        val pendingPreview = effectiveQueue.currentTrack?.takeIf { it.isPreview }
        if (pendingPreview != null) {
            // Lazy promotion on auto-advance / switch-back: a preview that is now in the library
            // upgrades in place to `biliwave://track/{id}` so caching and seek keep working.
            knownTracksById.values.firstOrNull { candidate ->
                !candidate.isPreview &&
                    candidate.bvid == pendingPreview.bvid &&
                    (pendingPreview.cid == 0L || candidate.cid == 0L || candidate.cid == pendingPreview.cid)
            }?.let { real ->
                promotePreviewTrack(pendingPreview.id, real)
                effectiveQueue = _state.value.queue
            }
        }
        pendingSeekUntilNs = null
        completedEmittedForCurrentTrack = false
        cachedLyricTimesSec = emptyList()
        val mediaId = effectiveQueue.currentTrack?.id ?: return
        if (lastNaturallyCompletedTrackId == mediaId) {
            lastNaturallyCompletedTrackId = null
        }
        recoveryPolicy.reset(mediaId)
        val track = effectiveQueue.currentTrack
        val bounds = track?.let { PlaybackQueue.computeTrimBoundsMs(it) } ?: TrimBoundsMs(0L, null)
        val resolvedCached = StreamResolutionRegistry.getValid(mediaId)
            ?: StreamResolutionRegistry.getValid(rawMediaId)
        val cachedQuality = resolvedCached?.qualityLabel
            ?: track?.quality.orEmpty()
        val isPreviewStream = resolvedCached?.isPreview == true
        val estEndMs = track?.let {
            TrimCoordinateMapper.effectiveEndMs(bounds, 0L, it.duration)
        } ?: 0L
        recordLastTrackPosition(mediaId, bounds.startMs, estEndMs)
        _state.update {
            it.copy(
                queue = effectiveQueue,
                lyrics = emptyList(),
                lyricSource = "",
                lyricOffsetSec = track?.lyricOffset ?: 0.0,
                isPlaying = if (stoppedBySleepTimer) false else mediaController?.isPlaying ?: it.isPlaying,
                qualityLabel = cachedQuality,
                activeCodecs = resolvedCached?.codecs.orEmpty(),
                isPreviewStream = isPreviewStream,
                statusNotice = when {
                    stoppedBySleepTimer -> SLEEP_TIMER_AFTER_TRACK_NOTICE
                    isPreviewStream -> PREVIEW_STREAM_NOTICE
                    else -> null
                },
                isErrorNotice = false,
            )
        }
        _progressState.value = PlaybackProgressState(
            currentPositionMs = bounds.startMs,
            bufferedPositionMs = bounds.startMs,
            trimStartMs = bounds.startMs,
            durationMs = estEndMs,
            activeLyricIndex = -1,
        )
        if (track != null) {
            loadLyricsForTrack(track)
            if (!track.isPreview && !stoppedBySleepTimer && countPlay) {
                incrementTrackPlayCountAsync(track.id)
            }
            persistLastPlaybackState(effectiveQueue)
            if (!stoppedBySleepTimer) {
                scheduleNextTrackPreResolveIfReady()
            }
        }
    }

    /**
     * Selects [track] in a **paused** queue after a removal/edit: updates metadata, lyrics and
     * progress bounds without ever auto-playing or incrementing `playCount` (`L-02`).
     */
    private fun applyPausedQueueSelection(queue: PlaybackQueue, track: TrackItem) {
        val bounds = PlaybackQueue.computeTrimBoundsMs(track)
        val endMs = TrimCoordinateMapper.effectiveEndMs(bounds, 0L, track.duration)
        _state.update {
            it.copy(
                queue = queue,
                isPlaying = false,
                isBuffering = false,
                qualityLabel = track.quality.orEmpty(),
                activeCodecs = "",
                isPreviewStream = false,
                lyrics = emptyList(),
                lyricSource = "",
                lyricOffsetSec = pendingOffsets[track.id] ?: track.lyricOffset ?: 0.0,
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        _progressState.value = PlaybackProgressState(
            currentPositionMs = bounds.startMs,
            bufferedPositionMs = bounds.startMs,
            trimStartMs = bounds.startMs,
            durationMs = endMs,
            activeLyricIndex = -1,
        )
        loadLyricsForTrack(track)
    }

    private fun incrementTrackPlayCountAsync(trackId: String) {
        scope.launch {
            runCatching { gateway.patchTrack(trackId, TrackPatch(incrementPlayCount = true)) }
                .onSuccess { updated ->
                    val track = updated.withPreviousCollectionTitle()
                    applyTrackUpdate(track)
                    _playCountIncremented.tryEmit(track)
                }
        }
    }

    fun connect() {
        val ctx = appContext ?: return
        if (mediaController != null || connecting) return
        connecting = true
        val activeDeferred = if (connectionDeferred.isCompleted) {
            CompletableDeferred<Player?>().also { connectionDeferred = it }
        } else {
            connectionDeferred
        }
        scope.launch {
            try {
                val token = SessionToken(
                    ctx,
                    ComponentName(ctx, BiliWavePlaybackService::class.java),
                )
                val controller = MediaController.Builder(ctx, token).buildAsync().await()
                attachPlayer(controller)
            } catch (_: Throwable) {
                // L-07: cold-wake / service-not-yet-alive is a retryable error, never silent fake
                // playback. A later attachPlayer automatically takes over the pending intent.
                pendingPlaybackIntent?.let { intent ->
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            statusNotice = CONNECTION_RETRY_NOTICE,
                            isErrorNotice = true,
                        )
                    }
                    persistLastPlaybackState(intent.queue)
                }
                if (!activeDeferred.isCompleted) activeDeferred.complete(null)
                startProgressLoop()
            } finally {
                connecting = false
            }
        }
    }

    internal fun attachPlayer(controller: Player) {
        mediaController = controller
        controller.addListener(playerListener)
        if (resolving) controller.pause() else rehydrateFromController(controller)
        // BW-009: sync current AFTER_CURRENT_TRACK sleep timer state on late service connection.
        applyPauseAtEndOfMediaItems(_sleepTimerState.value.option == SleepTimerOption.AFTER_CURRENT_TRACK)
        if (!connectionDeferred.isCompleted) {
            connectionDeferred.complete(controller)
        } else {
            connectionDeferred = CompletableDeferred(controller)
        }
        // Late-arriving service: resume the playback intent requested before the connection timed out.
        val pending = pendingPlaybackIntent
        if (pending != null && controller.mediaItemCount == 0) {
            pendingPlaybackIntent = null
            val track = pending.queue.currentTrack
            if (track != null) {
                _state.update { it.copy(queue = pending.queue) }
                loadAndPlayQueue(
                    pending.queue,
                    track,
                    initialPositionMs = pending.initialPositionMs,
                    autoPlay = pending.autoPlay,
                )
            }
        }
        startProgressLoop()
    }

    /**
     * Event-driven connection awaiter (`Batch V6 §6.3`) replacing polling loops: suspends on
     * [connectionDeferred] and resumes immediately when [attachPlayer] completes it.
     */
    internal suspend fun awaitConnectedPlayer(
        timeoutMs: Long = CONNECTION_HANDSHAKE_TIMEOUT_MS,
        triggerConnect: Boolean = connectServiceOnDemand,
    ): Player? {
        mediaController?.let { return it }
        if (triggerConnect && appContext != null) {
            connect()
        }
        val deferred = connectionDeferred
        if (!connecting && mediaController == null && !deferred.isCompleted && appContext != null && triggerConnect) {
            deferred.complete(null)
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: mediaController
    }

    /**
     * Suspends until the Media3 service handshake resolves (`L-06`). Cold-start queue restoration
     * must wait for this so it never races a live background session and "jumps" the user's queue.
     *
     * JVM tests (`appContext == null`) return immediately.
     */
    suspend fun awaitInitialConnection(): Player? {
        mediaController?.let { return it }
        if (appContext == null) return null
        return awaitConnectedPlayer(timeoutMs = CONNECTION_HANDSHAKE_TIMEOUT_MS, triggerConnect = true)
    }

    /**
     * Re-hydrates [PlaybackUiState] from a live background [MediaController] (A-02)
     * so returning from lockscreen/notification after Activity destruction restores full UI state.
     */
    private fun rehydrateFromController(controller: Player) {
        if (controller.mediaItemCount <= 0) {
            applyPlayModeToController(controller, _state.value.playMode)
            return
        }
        val persisted = runCatching { stateStorage?.load() }.getOrNull()
        modeOverride = persisted?.queueModeOverride() ?: QueueModeOverride.None
        val playMode = when (controller.repeatMode) {
            Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
            Player.REPEAT_MODE_OFF -> PlayMode.ORDER_ONCE
            else -> {
                val remembered = _state.value.playMode.takeIf { it == PlayMode.SHUFFLE }
                    ?: persisted?.playModeWire?.let { PlayMode.fromWire(it) }?.takeIf { it == PlayMode.SHUFFLE }
                remembered ?: PlayMode.LIST_LOOP
            }
        }
        val preservedSource = _state.value.queue.source.takeIf { it.isSpecified }
            ?: persisted?.let {
                QueueSource(
                    type = QueueSourceType.fromWire(it.sourceType),
                    id = it.sourceId,
                    label = it.sourceLabel,
                )
            }
            ?: QueueSource.NONE
        val restoredQueue = buildQueueFromController(
            controller = controller,
            playMode = playMode,
            source = preservedSource,
            persistedOriginalIds = persisted?.originalQueueIds.orEmpty(),
        )
        val activeTrack = restoredQueue.currentTrack
        val bounds = activeTrack?.let { PlaybackQueue.computeTrimBoundsMs(it) } ?: TrimBoundsMs(0L, null)
        val playerPosMs = controller.currentPosition.coerceAtLeast(0L)
        val absPosMs = TrimCoordinateMapper.playerPositionToAbsoluteMs(playerPosMs, bounds)
        val playerBufferedMs = controller.bufferedPosition.coerceAtLeast(0L)
        val absBufferedMs = TrimCoordinateMapper.playerPositionToAbsoluteMs(playerBufferedMs, bounds)
        val playerDurMs = controller.duration.takeIf { it > 0L } ?: 0L
        val effEndMs = activeTrack?.let {
            TrimCoordinateMapper.effectiveEndMs(bounds, playerDurMs, it.duration)
        } ?: playerDurMs
        val cachedQuality = activeTrack?.let {
            StreamResolutionRegistry.getValid(it.id)?.qualityLabel ?: it.quality.orEmpty()
        }.orEmpty()

        simPlaybackActive = false
        recordLastTrackPosition(activeTrack?.id, absPosMs, effEndMs)
        _state.update { st ->
            st.copy(
                queue = restoredQueue,
                isPlaying = controller.isPlaying,
                isBuffering = controller.playbackState == Player.STATE_BUFFERING,
                qualityLabel = cachedQuality,
                playbackSpeed = controller.playbackParameters.speed,
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        _progressState.value = PlaybackProgressState(
            currentPositionMs = absPosMs,
            bufferedPositionMs = absBufferedMs,
            trimStartMs = bounds.startMs,
            durationMs = effEndMs,
            activeLyricIndex = PlaybackQueue.activeLyricIndex(
                cachedLyricTimesSec,
                absPosMs,
                _state.value.lyricOffsetSec,
            ),
        )
        if (activeTrack != null) {
            loadLyricsForTrack(activeTrack)
        }
    }

    private fun buildQueueFromController(
        controller: Player,
        playMode: PlayMode,
        source: QueueSource = _state.value.queue.source,
        persistedOriginalIds: List<String> = emptyList(),
    ): PlaybackQueue {
        val existingById = _state.value.queue.items.associateBy { it.id }
        val items = mutableListOf<TrackItem>()
        for (i in 0 until controller.mediaItemCount) {
            val mediaItem = controller.getMediaItemAt(i)
            val rawId = mediaItem.mediaId.ifBlank { "media_$i" }
            val id = mediaIdToCanonicalTrackId[rawId] ?: rawId
            val resolvedTrack = knownTracksById[id]
                ?: existingById[id]
                ?: TrackItem(
                    id = id,
                    title = mediaItem.mediaMetadata.title?.toString().orEmpty().ifBlank { "正在播放" },
                    artist = mediaItem.mediaMetadata.artist?.toString().orEmpty(),
                    album = mediaItem.mediaMetadata.albumTitle?.toString().orEmpty(),
                    cover = mediaItem.mediaMetadata.artworkUri?.toString().orEmpty(),
                )
            items += resolvedTrack
        }
        val currentIdx = controller.currentMediaItemIndex.coerceIn(0, (items.lastIndex).coerceAtLeast(0))
        val existingOriginal = _state.value.queue.originalItems
        val itemIdsSet = items.mapTo(HashSet()) { it.id }
        val original = when {
            existingOriginal.size == items.size &&
                existingOriginal.mapTo(HashSet()) { it.id } == itemIdsSet -> existingOriginal
            persistedOriginalIds.isNotEmpty() -> {
                val itemById = items.associateBy { it.id }
                val fromPersisted = persistedOriginalIds.mapNotNull { itemById[it] }.distinctBy { it.id }
                if (fromPersisted.size == items.size) {
                    fromPersisted
                } else {
                    val seen = fromPersisted.mapTo(HashSet()) { it.id }
                    fromPersisted + items.filter { it.id !in seen }
                }
            }
            else -> items
        }
        return PlaybackQueue(
            items = items,
            currentIndex = if (items.isEmpty()) -1 else currentIdx,
            playMode = playMode,
            originalItems = original,
            source = source,
        )
    }

    /**
     * Restores the previously persisted playback queue on cold start into a **paused** state
     * so the MiniPlayer is immediately ready without auto-playing audio unexpectedly.
     *
     * No-ops if a live queue is already loaded or a background [MediaController] is active.
     */
    fun restorePersistedQueueIfEmpty(
        tracks: List<TrackItem>,
        fallbackPlayMode: PlayMode = PlayMode.LIST_LOOP,
        initialPositionMsFor: (TrackItem) -> Long = { 0L },
    ): Boolean {
        val trackById = tracks.associateBy { it.id }
        knownTracksById = trackById
        if (!_state.value.queue.isEmpty()) return false
        val liveController = mediaController
        if (liveController != null && (liveController.mediaItemCount > 0 || liveController.isPlaying)) {
            return false
        }
        if (tracks.isEmpty()) return false

        val snapshot = runCatching { stateStorage?.load() }.getOrNull() ?: return false
        if (snapshot.queueIds.isEmpty()) return false

        val formalQueueIds = snapshot.queueIds.filterNot { it.startsWith(PREVIEW_ID_PREFIX) }
        if (formalQueueIds.isEmpty()) return false
        val savedCurrentId = snapshot.queueIds
            .getOrNull(snapshot.currentIndex)
            ?.takeIf { !it.startsWith(PREVIEW_ID_PREFIX) }
        val restoredTracks = formalQueueIds.distinct().mapNotNull { trackById[it] }
        if (restoredTracks.isEmpty()) return false

        val restoredIndex = savedCurrentId
            ?.let { id -> restoredTracks.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: formalQueueIds
                .take(snapshot.currentIndex.coerceAtLeast(0))
                .count { id -> restoredTracks.any { it.id == id } }
                .coerceIn(0, restoredTracks.lastIndex)

        val effectiveMode = snapshot.playModeWire
            ?.takeIf { it.isNotBlank() }
            ?.let { PlayMode.fromWire(it) }
            ?: fallbackPlayMode
        val restoredSource = QueueSource(
            type = QueueSourceType.fromWire(snapshot.sourceType),
            id = snapshot.sourceId,
            label = snapshot.sourceLabel,
        )

        val restoredOriginalTracks = if (snapshot.originalQueueIds.isNotEmpty()) {
            val restoredById = restoredTracks.associateBy { it.id }
            val orderedOrig = snapshot.originalQueueIds
                .filterNot { it.startsWith(PREVIEW_ID_PREFIX) }
                .mapNotNull { restoredById[it] }
                .distinctBy { it.id }
            val seen = orderedOrig.mapTo(HashSet()) { it.id }
            orderedOrig + restoredTracks.filter { it.id !in seen }
        } else {
            restoredTracks
        }

        val restoredQueue = PlaybackQueue(
            items = restoredTracks,
            currentIndex = restoredIndex,
            playMode = effectiveMode,
            originalItems = restoredOriginalTracks,
            source = restoredSource,
        )
        modeOverride = snapshot.queueModeOverride()
        val activeTrack = restoredQueue.currentTrack
        val bounds = activeTrack?.let { PlaybackQueue.computeTrimBoundsMs(it) } ?: TrimBoundsMs(0L, null)
        val estEndMs = activeTrack?.let {
            TrimCoordinateMapper.effectiveEndMs(bounds, 0L, it.duration)
        } ?: 0L
        // L-08: cold start resumes the collection/episode breakpoint, not just the last index.
        val resumeAbsMs = activeTrack?.let { track ->
            initialPositionMsFor(track).coerceIn(
                bounds.startMs,
                (bounds.endMs ?: estEndMs).coerceAtLeast(bounds.startMs),
            )
        } ?: 0L

        simPlaybackActive = false
        recordLastTrackPosition(activeTrack?.id, resumeAbsMs, estEndMs)
        _state.update { st ->
            st.copy(
                queue = restoredQueue,
                isPlaying = false,
                isBuffering = false,
                qualityLabel = activeTrack?.quality.orEmpty(),
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        _progressState.value = PlaybackProgressState(
            currentPositionMs = resumeAbsMs,
            bufferedPositionMs = resumeAbsMs,
            trimStartMs = bounds.startMs,
            durationMs = estEndMs,
            activeLyricIndex = -1,
        )
        if (activeTrack != null) {
            loadLyricsForTrack(activeTrack)
        }
        return true
    }

    /**
     * Synchronizes updated library metadata (favorites, cleaned titles, trim bounds) into
     * the live playback queue without interrupting audio playback.
     */
    fun syncLibraryTracks(tracks: List<TrackItem>) {
        val byId = tracks.associateBy { it.id }
        knownTracksById = byId
        _state.value.queue.items.forEach { current ->
            byId[current.id]?.let(::applyTrackUpdate)
        }
    }

    private fun TrackItem.withPreviousCollectionTitle(): TrackItem {
        val previous = knownTracksById[id] ?: _state.value.queue.items.firstOrNull { it.id == id }
        if (collectionTitle.isNullOrBlank() && !previous?.collectionTitle.isNullOrBlank() &&
            previous.collectionTitle == previous.album
        ) {
            return copy(collectionTitle = album)
        }
        return this
    }

    fun onTrackUpdated(track: TrackItem) {
        applyTrackUpdate(track.withPreviousCollectionTitle())
    }

    private fun applyTrackUpdate(track: TrackItem) {
        knownTracksById = knownTracksById + (track.id to track)
        val prevQueue = _state.value.queue
        val idx = prevQueue.items.indexOfFirst { it.id == track.id }
        val prevTrack = prevQueue.items.getOrNull(idx)
        val trimChanged = prevTrack != null &&
            (prevTrack.trimStart != track.trimStart || prevTrack.trimEnd != track.trimEnd)

        _state.update { st ->
            if (st.queue.items.none { it.id == track.id }) st
            else st.copy(queue = st.queue.updateTrack(track))
        }

        // AU-04: Live-sync ExoPlayer ClippingConfiguration and progress timeline when trim bounds change.
        if (!trimChanged && prevTrack != null && (prevTrack.playbackTitle != track.playbackTitle ||
                prevTrack.artist != track.artist || prevTrack.album != track.album || prevTrack.cover != track.cover)
        ) {
            val controller = mediaController ?: return
            if (simPlaybackActive || idx >= controller.mediaItemCount) return
            val item = controller.getMediaItemAt(idx)
            if (mediaIdMatchesTrack(item.mediaId, track.id)) {
                controller.replaceMediaItem(idx, mediaItemWithMetadata(item, track))
            }
        }
        if (trimChanged && idx >= 0) {
            val isActive = idx == prevQueue.currentIndex
            val newBounds = PlaybackQueue.computeTrimBoundsMs(track)
            val prevProgress = _progressState.value
            val controller = mediaController
            val effEndMs = TrimCoordinateMapper.effectiveEndMs(
                bounds = newBounds,
                reportedPlayerClippedDurationMs = 0L,
                trackDurationSec = track.duration,
            )
            val clampedAbsMs = prevProgress.currentPositionMs.coerceIn(
                newBounds.startMs,
                (newBounds.endMs ?: effEndMs).coerceAtLeast(newBounds.startMs),
            )
            val newRelativePosMs = TrimCoordinateMapper.absolutePositionToPlayerMs(
                absolutePosMs = clampedAbsMs,
                bounds = newBounds,
                totalAbsoluteDurationMs = effEndMs,
            )

            if (isActive) {
                val offsetSec = _state.value.lyricOffsetSec
                _progressState.update { p ->
                    p.copy(
                        currentPositionMs = clampedAbsMs,
                        trimStartMs = newBounds.startMs,
                        durationMs = effEndMs,
                        activeLyricIndex = PlaybackQueue.activeLyricIndex(
                            cachedLyricTimesSec,
                            clampedAbsMs,
                            offsetSec,
                        ),
                    )
                }
            }

            if (!simPlaybackActive && controller != null && idx < controller.mediaItemCount) {
                val wasPlaying = controller.isPlaying || controller.playWhenReady
                val legacyMediaId = canonicalTrackIdToMediaId.remove(track.id)
                if (legacyMediaId != null) {
                    mediaIdToCanonicalTrackId.remove(legacyMediaId)
                }
                // BW-047: if replacing a promoted preview MediaItem whose mediaId is still `preview_*`,
                // build a formal `buildMediaItem(track)` so `mediaIdMatchesTrack()` remains true.
                val existingItem = controller.getMediaItemAt(idx)
                val replacementItem = if (legacyMediaId != null || existingItem.mediaId != track.id) {
                    buildMediaItem(track)
                } else {
                    mediaItemWithMetadata(existingItem, track)
                }
                controller.replaceMediaItem(idx, replacementItem)
                if (isActive) {
                    controller.seekTo(idx, newRelativePosMs)
                    controller.prepare()
                    if (wasPlaying) {
                        controller.play()
                    }
                }
            }
        }
    }

    fun onTrackDeleted(trackId: String) {
        onTracksDeleted(setOf(trackId))
    }

    /**
     * Atomically removes every [trackIds] hit from the queue and the ExoPlayer Timeline with ONE
     * convergence (`L-02`), instead of repeatedly `onTrackDeleted` -> index shift -> play/pause.
     *
     * - The queue keeps its relative order; the currently playing track survives when untouched.
     * - When the removed track was playing, playback continues ONLY if it was already playing
     *   (paused queues stay paused, fixing the "delete in paused state starts audio" bug).
     * - A deleted ID is never re-resolved or play-counted.
     */
    fun onTracksDeleted(trackIds: Set<String>) {
        val ids = trackIds.filter { it.isNotBlank() }.toSet()
        if (ids.isEmpty()) return

        ids.forEach { id ->
            knownTracksById = knownTracksById - id
            val legacyMediaId = canonicalTrackIdToMediaId.remove(id)
            if (legacyMediaId != null) mediaIdToCanonicalTrackId.remove(legacyMediaId)
        }

        val before = _state.value
        val currentQueue = before.queue
        if (currentQueue.items.none { it.id in ids }) {
            // Only non-queue tracks were deleted: keep the live timeline untouched.
            persistLastPlaybackState(currentQueue)
            return
        }
        val wasPlaying = before.isPlaying
        val currentId = currentQueue.currentTrack?.id
        val removedCurrent = currentId != null && currentId in ids
        val oldIndex = currentQueue.currentIndex
        val remaining = currentQueue.items.filterNot { it.id in ids }
        if (remaining.isEmpty()) {
            clearQueue()
            return
        }

        val target = if (!removedCurrent) {
            remaining.first { it.id == currentId }
        } else {
            currentQueue.items
                .drop(oldIndex.coerceAtLeast(0))
                .firstOrNull { it.id !in ids }
                ?: currentQueue.items.lastOrNull { it.id !in ids }
                ?: remaining.first()
        }
        val targetIndex = remaining.indexOfFirst { it.id == target.id }.coerceAtLeast(0)
        val nextOriginal = currentQueue.originalItems
            .filterNot { it.id in ids }
            .ifEmpty { remaining }
        val nextQueue = currentQueue.copy(
            items = remaining,
            currentIndex = targetIndex,
            originalItems = nextOriginal,
        )

        beginTransition()
        _state.update {
            it.copy(
                queue = nextQueue,
                isBuffering = false,
                isPlaying = if (removedCurrent) false else wasPlaying,
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        persistLastPlaybackState(nextQueue)

        if (removedCurrent) {
            when {
                wasPlaying -> loadAndPlayQueue(nextQueue, target)
                else -> {
                    // Stay paused, but converge the Timeline exactly once.
                    withLiveTimeline { controller, gen ->
                        if (!generationStillCurrent(gen, target.id)) return@withLiveTimeline
                        controller.setMediaItems(nextQueue.toMediaItems(), targetIndex, 0L)
                        controller.prepare()
                        controller.pause()
                    }
                    _progressState.value = PlaybackProgressState(
                        trimStartMs = PlaybackQueue.computeTrimBoundsMs(target).startMs,
                    )
                    loadLyricsForTrack(target)
                }
            }
        } else {
            withLiveTimeline { controller, gen ->
                if (!generationStillCurrent(gen, target.id)) return@withLiveTimeline
                syncControllerAroundCurrentItem(controller, nextQueue)
            }
        }
    }

    /**
     * Upgrades an ephemeral discover-preview track to its formal library track in place.
     *
     * The live ExoPlayer Timeline is deliberately NOT restarted or rebuilt: the queue, known
     * track metadata and legacy mediaId mapping are updated in memory so audio keeps playing
     * with zero buffering gap (`DEC-1`).
     */
    fun promotePreviewTrack(previewId: String, realTrack: TrackItem) {
        if (previewId == realTrack.id) {
            onTrackUpdated(realTrack)
            return
        }
        val queue = _state.value.queue
        val containedInQueue = queue.items.any { it.id == previewId }
        val controller = mediaController
        val mediaUsesPreview = controller != null &&
            (0 until controller.mediaItemCount).any { controller.getMediaItemAt(it).mediaId == previewId }
        knownTracksById = (knownTracksById - previewId) + (realTrack.id to realTrack)
        if (containedInQueue || mediaUsesPreview) {
            mediaIdToCanonicalTrackId[previewId] = realTrack.id
            canonicalTrackIdToMediaId[realTrack.id] = previewId
        }
        if (!containedInQueue) return
        val nextQueue = queue.promoteTrack(previewId, realTrack)
        _state.update { st ->
            if (st.queue.items.none { it.id == previewId }) st else st.copy(queue = nextQueue)
        }
        if (nextQueue.items.size < queue.items.size && controller != null && !simPlaybackActive) {
            syncControllerAroundCurrentItem(controller, nextQueue)
        }
        persistLastPlaybackState(nextQueue)
    }

    fun playQueue(
        tracks: List<TrackItem>,
        startIndex: Int = 0,
        source: QueueSource = QueueSource.NONE,
        playModeOverride: PlayMode? = null,
        initialPositionMs: Long = 0L,
        random: Random = Random.Default,
        isModeOverride: Boolean = false,
        modeOverride: QueueModeOverride? = null,
        startPaused: Boolean = false,
    ) {
        if (tracks.isEmpty()) return
        this.modeOverride = modeOverride
            ?: if (isModeOverride) QueueModeOverride.PlaylistDefault("") else QueueModeOverride.None
        val effectiveMode = playModeOverride ?: _state.value.playMode
        val nextQueue = _state.value.queue.withTracks(
            tracks = tracks,
            startIndex = startIndex,
            source = source,
            playMode = effectiveMode,
            random = random,
        )
        beginTransition()
        failureBreaker.reset()
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        val track = nextQueue.currentTrack ?: return
        recoveryPolicy.reset(track.id)
        loadAndPlayQueue(
            nextQueue,
            track,
            initialPositionMs = initialPositionMs,
            autoPlay = !startPaused,
        )
    }

    fun playQueueShuffled(
        tracks: List<TrackItem>,
        source: QueueSource = QueueSource.NONE,
        random: Random = Random.Default,
    ) {
        if (tracks.isEmpty()) return
        modeOverride = QueueModeOverride.None
        val nextQueue = _state.value.queue.withShuffledTracks(
            tracks = tracks,
            source = source,
            random = random,
        )
        beginTransition()
        failureBreaker.reset()
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        val track = nextQueue.currentTrack ?: return
        recoveryPolicy.reset(track.id)
        loadAndPlayQueue(nextQueue, track)
    }

    /**
     * Restores a saved [PlaybackQueue] snapshot verbatim (`BW-048`), preserving exact shuffled
     * `items`, canonical `originalItems`, `currentIndex`, `source`, and [modeOverride] without
     * re-shuffling. Used by Undo Clear Queue and single-item Undo Remove.
     */
    fun restoreQueueSnapshot(
        queue: PlaybackQueue,
        modeOverride: QueueModeOverride = QueueModeOverride.None,
        initialPositionMs: Long = 0L,
        autoPlay: Boolean = false,
    ) {
        if (queue.isEmpty()) return
        val restoredQueue = queue.copy(
            currentIndex = queue.currentIndex.coerceIn(0, queue.items.lastIndex),
            originalItems = queue.originalItems.ifEmpty { queue.items },
        )
        val track = restoredQueue.currentTrack ?: return
        this.modeOverride = modeOverride
        beginTransition()
        failureBreaker.reset()
        _state.update {
            it.copy(
                queue = restoredQueue,
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        recoveryPolicy.reset(track.id)
        loadAndPlayQueue(
            queue = restoredQueue,
            activeTrack = track,
            initialPositionMs = initialPositionMs,
            autoPlay = autoPlay,
        )
    }

    fun playTrack(
        track: TrackItem,
        allTracks: List<TrackItem>,
        source: QueueSource = QueueSource.NONE,
        playModeOverride: PlayMode? = null,
    ) {
        val list = if (allTracks.any { it.id == track.id }) allTracks else listOf(track) + allTracks
        val idx = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        playQueue(list, idx, source = source, playModeOverride = playModeOverride)
    }

    /**
     * Inserts [track] as the next track to play (`currentIndex + 1`). If the queue is empty,
     * starts playing [track] immediately. Updates Media3 gaplessly without interrupting playback.
     */
    fun insertNext(track: TrackItem) {
        val currentQueue = _state.value.queue
        if (currentQueue.isEmpty()) {
            playQueue(listOf(track), startIndex = 0, source = QueueSource.NONE)
            return
        }
        if (currentQueue.currentTrack?.id == track.id) return
        val nextQueue = currentQueue.insertNext(track)
        _state.update { it.copy(queue = nextQueue) }
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
            syncControllerAroundCurrentItem(controller, nextQueue)
        }
        persistLastPlaybackState(nextQueue)
        scheduleNextTrackPreResolveIfReady()
    }

    /**
     * Appends [tracks] to the end of the queue (deduplicating existing track IDs).
     * Returns the number of tracks actually added. If the queue is empty, starts playing [tracks].
     */
    fun appendToQueue(
        tracks: List<TrackItem>,
        sourceIfEmpty: QueueSource = QueueSource.NONE,
    ): Int {
        if (tracks.isEmpty()) return 0
        val currentQueue = _state.value.queue
        if (currentQueue.isEmpty()) {
            val unique = tracks.distinctBy { it.id }
            playQueue(unique, startIndex = 0, source = sourceIfEmpty)
            return unique.size
        }
        val nextQueue = currentQueue.appendToEnd(tracks)
        val addedCount = nextQueue.items.size - currentQueue.items.size
        if (addedCount <= 0) return 0
        _state.update { it.copy(queue = nextQueue) }
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
            val newlyAdded = nextQueue.items.takeLast(addedCount)
            controller.addMediaItems(newlyAdded.map(::buildMediaItem))
        }
        persistLastPlaybackState(nextQueue)
        scheduleNextTrackPreResolveIfReady()
        return addedCount
    }

    /**
     * Clears the temporary playback queue without touching library tracks or playlists.
     */
    fun clearQueue() {
        beginTransition()
        resolving = false
        streamFailurePending = false
        pendingSeekUntilNs = null
        modeOverride = QueueModeOverride.None
        failureBreaker.reset()
        pendingPlaybackIntent = null
        lyricsJob?.cancel()
        simPlaybackActive = false
        applyPauseAtEndOfMediaItems(false)
        mediaController?.stop()
        mediaController?.clearMediaItems()
        cachedLyricTimesSec = emptyList()
        val clearedQueue = _state.value.queue.clear()
        _state.update {
            it.copy(
                queue = clearedQueue,
                isPlaying = false,
                isBuffering = false,
                qualityLabel = "",
                activeCodecs = "",
                isPreviewStream = false,
                lyrics = emptyList(),
                lyricSource = "",
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        _progressState.value = PlaybackProgressState()
        persistLastPlaybackState(clearedQueue)
    }

    fun playQueueIndex(index: Int) {
        val currentQueue = _state.value.queue
        if (index !in currentQueue.items.indices) return
        // BW-048: explicit user track selection resets any previously tripped circuit breaker.
        failureBreaker.reset()
        val controller = mediaController
        // L-03: while the target is still resolving, never touch the stale Timeline; update the
        // in-memory queue and re-enter the load path under a new transition generation.
        if (resolving) {
            val nextQueue = currentQueue.selectIndex(index)
            val track = nextQueue.currentTrack ?: return
            beginTransition()
            _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
            recoveryPolicy.reset(track.id)
            loadAndPlayQueue(nextQueue, track)
            return
        }
        if (!simPlaybackActive && controller != null && index < controller.mediaItemCount) {
            val targetTrack = currentQueue.items[index]
            beginTransition()
            recoveryPolicy.reset(targetTrack.id)
            controller.seekTo(index, 0L)
            controller.prepare()
            controller.play()
            return
        }
        val nextQueue = currentQueue.selectIndex(index)
        val track = nextQueue.currentTrack ?: return
        beginTransition()
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        recoveryPolicy.reset(track.id)
        loadAndPlayQueue(nextQueue, track)
    }

    fun removeFromQueue(index: Int) {
        val currentQueue = _state.value.queue
        if (index !in currentQueue.items.indices) return
        val removingCurrent = index == currentQueue.currentIndex
        val removingTailCurrent = removingCurrent && index == currentQueue.items.lastIndex
        val wasPlaying = _state.value.isPlaying
        val removedTrackId = currentQueue.items[index].id
        val nextQueue = currentQueue.removeAt(index)
        if (nextQueue.isEmpty()) {
            clearQueue()
            return
        }
        beginTransition()
        if (!removingCurrent) {
            _state.update { it.copy(queue = nextQueue) }
            withLiveTimeline { controller, gen ->
                val activeId = nextQueue.currentTrack?.id.orEmpty()
                if (!generationStillCurrent(gen, activeId)) return@withLiveTimeline
                if (index < controller.mediaItemCount &&
                    mediaIdMatchesTrack(controller.getMediaItemAt(index).mediaId, removedTrackId)
                ) {
                    controller.removeMediaItem(index)
                } else {
                    syncControllerAroundCurrentItem(controller, nextQueue)
                }
            }
            persistLastPlaybackState(nextQueue)
            scheduleNextTrackPreResolveIfReady()
            return
        }

        val track = nextQueue.currentTrack ?: return
        recoveryPolicy.reset(track.id)
        _state.update {
            it.copy(
                queue = nextQueue,
                isBuffering = false,
                isPlaying = false,
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        persistLastPlaybackState(nextQueue)

        // L-02: removing the current tail in ORDER_ONCE must stop cleanly (queue finished),
        // never wrap and replay the remaining head.
        if (removingTailCurrent && currentQueue.playMode == PlayMode.ORDER_ONCE) {
            withLiveTimeline { controller, gen ->
                if (!generationStillCurrent(gen, track.id)) return@withLiveTimeline
                controller.setMediaItems(nextQueue.toMediaItems(), nextQueue.currentIndex, 0L)
                controller.prepare()
                controller.pause()
            }
            applyPausedQueueSelection(nextQueue, track)
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    statusNotice = ORDER_ONCE_FINISHED_NOTICE,
                    isErrorNotice = false,
                )
            }
            return
        }

        if (!wasPlaying) {
            // Paused queue: converge the Timeline but NEVER auto-start audio.
            withLiveTimeline { controller, gen ->
                if (!generationStillCurrent(gen, track.id)) return@withLiveTimeline
                controller.setMediaItems(nextQueue.toMediaItems(), nextQueue.currentIndex, 0L)
                controller.prepare()
                controller.pause()
            }
            applyPausedQueueSelection(nextQueue, track)
            return
        }

        loadAndPlayQueue(nextQueue, track)
    }

    /**
     * Restores a removed track at its original [index] for queue-removal undo (`DEC-4` U1).
     *
     * When Media3 is live, the restored item is inserted into the existing Timeline with
     * [MediaController.addMediaItems] so the current playback position is preserved. If
     * [restoreAsCurrent] is true (the removed item was playing), playback seeks to and resumes it.
     */
    fun restoreQueueTrackAt(
        index: Int,
        track: TrackItem,
        restoreAsCurrent: Boolean = false,
        resumePositionMs: Long = 0L,
        resumePlaying: Boolean = true,
    ) {
        val currentQueue = _state.value.queue
        var nextQueue = currentQueue.insertAt(index, track)
        if (nextQueue === currentQueue) return
        val insertedIndex = nextQueue.items.indexOfFirst { it.id == track.id }
        if (restoreAsCurrent) {
            nextQueue = nextQueue.selectIndex(insertedIndex)
        }
        _state.update { it.copy(queue = nextQueue) }
        val wasEmpty = currentQueue.isEmpty()
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
            val insertPos = insertedIndex.coerceIn(0, controller.mediaItemCount)
            controller.addMediaItems(insertPos, listOf(buildMediaItem(track)))
            if (restoreAsCurrent) {
                val bounds = PlaybackQueue.computeTrimBoundsMs(track)
                val relativePosMs = TrimCoordinateMapper.absolutePositionToPlayerMs(
                    absolutePosMs = resumePositionMs.coerceAtLeast(bounds.startMs),
                    bounds = bounds,
                    totalAbsoluteDurationMs = TrimCoordinateMapper.effectiveEndMs(bounds, 0L, track.duration),
                )
                controller.seekTo(insertPos, relativePosMs)
                controller.prepare()
                if (resumePlaying) controller.play() else controller.pause()
                loadLyricsForTrack(track)
                if (resumePositionMs > 0L) {
                    _progressState.update { it.copy(currentPositionMs = resumePositionMs) }
                }
            }
            persistLastPlaybackState(nextQueue)
        } else if (wasEmpty || restoreAsCurrent) {
            loadAndPlayQueue(
                nextQueue,
                nextQueue.currentTrack ?: track,
                initialPositionMs = resumePositionMs,
                autoPlay = resumePlaying,
            )
        } else {
            persistLastPlaybackState(nextQueue)
        }
    }

    /**
     * Reorders a queue row without interrupting playback. Media3's Timeline is synchronized
     * around the untouched current item so moving non-current tracks is gapless.
     */
    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val currentQueue = _state.value.queue
        val nextQueue = currentQueue.moveItem(fromIndex, toIndex)
        if (nextQueue === currentQueue) return
        _state.update { it.copy(queue = nextQueue) }
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
            syncControllerAroundCurrentItem(controller, nextQueue)
        }
        persistLastPlaybackState(nextQueue)
        scheduleNextTrackPreResolveIfReady()
    }

    /** Moves queue row [index] to immediately after the currently playing track. */
    fun moveQueueItemNext(index: Int) {
        val currentQueue = _state.value.queue
        val nextQueue = currentQueue.moveToPlayNext(index)
        if (nextQueue === currentQueue) return
        _state.update { it.copy(queue = nextQueue) }
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
            syncControllerAroundCurrentItem(controller, nextQueue)
        }
        persistLastPlaybackState(nextQueue)
        scheduleNextTrackPreResolveIfReady()
    }

    fun retryCurrentTrack(forceRefresh: Boolean = true) {
        val current = _state.value
        val track = current.currentTrack ?: return
        // BW-048: manual retry clears any tripped circuit breaker and bumps transition generation.
        beginTransition()
        failureBreaker.reset()
        recoveryPolicy.reset(track.id)
        if (forceRefresh) {
            StreamResolutionRegistry.requestForceRefresh(track.id)
        }
        loadAndPlayQueue(current.queue, track, forceRefresh = forceRefresh)
    }

    fun togglePlayPause() {
        val current = _state.value
        val track = current.currentTrack ?: return
        if (current.isErrorNotice) {
            retryCurrentTrack(forceRefresh = true)
            return
        }
        if (simPlaybackActive) {
            _state.update {
                if (it.isPlaying) it.copy(isPlaying = false)
                else it.clearPlaybackNotice().copy(isPlaying = true)
            }
            return
        }
        val controller = mediaController
        if (controller == null || controller.mediaItemCount == 0 ||
            !mediaIdMatchesTrack(controller.currentMediaItem?.mediaId, track.id)
        ) {
            loadAndPlayQueue(current.queue, track, initialPositionMs = _progressState.value.currentPositionMs)
            return
        }
        if (controller.isPlaying) {
            controller.pause()
            return
        }
        when (controller.playbackState) {
            Player.STATE_ENDED -> {
                _state.update { it.clearPlaybackNotice() }
                seekTo(0L)
            }
            Player.STATE_IDLE -> controller.prepare()
            Player.STATE_BUFFERING,
            Player.STATE_READY,
            -> Unit
            else -> Unit
        }
        controller.play()
    }

    /**
     * Seeks using absolute track coordinates (matching UI slider and lyric line timestamps).
     * Automatically converts to relative coordinates when Media3 `ClippingConfiguration` is active.
     */
    fun seekTo(absolutePositionMs: Long) {
        val track = _state.value.currentTrack ?: return
        val progress = _progressState.value
        val bounds = PlaybackQueue.computeTrimBoundsMs(track, progress.durationMs)
        val maxAbs = bounds.endMs ?: progress.durationMs.coerceAtLeast(bounds.startMs + 1L)
        val clampedAbs = absolutePositionMs.coerceIn(bounds.startMs, maxAbs.coerceAtLeast(bounds.startMs))
        val playerRelativeMs = TrimCoordinateMapper.absolutePositionToPlayerMs(
            absolutePosMs = clampedAbs,
            bounds = bounds,
            totalAbsoluteDurationMs = maxAbs,
        )
        updatePosition(clampedAbs)
        if (acceptsPlayerEvent()) {
            pendingSeekUntilNs = nanoTime() + 1_200_000_000L
            mediaController?.seekTo(playerRelativeMs)
        }
    }

    private fun updatePosition(clampedAbs: Long) {
        val track = _state.value.currentTrack
        val offsetSec = _state.value.lyricOffsetSec
        val currentDurMs = _progressState.value.durationMs.takeIf { it > 0L }
            ?: track?.duration?.times(1_000L)
            ?: 0L
        recordLastTrackPosition(track?.id, clampedAbs, currentDurMs)
        _progressState.update { p ->
            p.copy(
                currentPositionMs = clampedAbs,
                activeLyricIndex = PlaybackQueue.activeLyricIndex(
                    cachedLyricTimesSec,
                    clampedAbs,
                    offsetSec,
                ),
            )
        }
    }

    fun skipNext(isAutoAdvance: Boolean = false) {
        val currentQueue = _state.value.queue
        if (currentQueue.isEmpty()) return

        // L-03: a new target while the previous one is still resolving must only update the
        // in-memory queue and re-enter loading; the old Timeline is never touched.
        if (resolving) {
            moveToAdjacentQueueTrack(currentQueue, forward = true, isAutoAdvance = isAutoAdvance)
            return
        }
        if (!isAutoAdvance && currentQueue.items.size == 1 && mediaController?.mediaItemCount == 1 &&
            acceptsPlayerEvent()
        ) {
            seekTo(0L)
            return
        }
        if (currentQueue.playMode == PlayMode.ORDER_ONCE && currentQueue.currentIndex >= currentQueue.items.lastIndex) {
            if (isAutoAdvance) {
                if (!simPlaybackActive) {
                    mediaController?.pause()
                }
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        statusNotice = ORDER_ONCE_FINISHED_NOTICE,
                        isErrorNotice = false,
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        statusNotice = "已是当前列表最后一首",
                        isErrorNotice = false,
                    )
                }
            }
            return
        }

        if (currentQueue.playMode == PlayMode.SHUFFLE &&
            currentQueue.currentIndex >= currentQueue.items.lastIndex &&
            currentQueue.items.size > 1
        ) {
            val reshuffled = currentQueue.reshuffleForNextRound()
            val track = reshuffled.currentTrack ?: return
            beginTransition()
            recoveryPolicy.reset(track.id)
            _state.update { it.copy(queue = reshuffled, statusNotice = null, isErrorNotice = false) }
            loadAndPlayQueue(reshuffled, track)
            return
        }

        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 1) {
            beginTransition()
            controller.seekToNext()
            return
        }
        moveToAdjacentQueueTrack(currentQueue, forward = true, isAutoAdvance = isAutoAdvance)
    }

    fun skipPrevious() {
        val current = _state.value
        val currentQueue = current.queue
        if (currentQueue.isEmpty()) return
        if (resolving) {
            moveToAdjacentQueueTrack(currentQueue, forward = false, isAutoAdvance = false)
            return
        }
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
            if (controller.mediaItemCount == 1 ||
                (currentQueue.playMode == PlayMode.ORDER_ONCE && currentQueue.currentIndex <= 0)
            ) {
                seekTo(0L)
                return
            }
            if (controller.mediaItemCount > 1) {
                beginTransition()
                controller.seekToPrevious()
                return
            }
        }
        val progress = _progressState.value
        val track = current.currentTrack ?: return
        val bounds = PlaybackQueue.computeTrimBoundsMs(track, progress.durationMs)
        if (progress.currentPositionMs > bounds.startMs + 3_000L) {
            seekTo(bounds.startMs)
            return
        }
        if (currentQueue.playMode == PlayMode.ORDER_ONCE && currentQueue.currentIndex <= 0) {
            seekTo(bounds.startMs)
            return
        }
        moveToAdjacentQueueTrack(currentQueue, forward = false, isAutoAdvance = false)
    }

    /**
     * Shared generation-safe queue navigation used when Media3 cannot be asked directly
     * (no controller, or a previous target is still resolving) (`L-03`).
     */
    private fun moveToAdjacentQueueTrack(
        currentQueue: PlaybackQueue,
        forward: Boolean,
        isAutoAdvance: Boolean,
    ) {
        if (forward && currentQueue.playMode == PlayMode.ORDER_ONCE &&
            currentQueue.currentIndex >= currentQueue.items.lastIndex
        ) {
            _state.update {
                it.copy(isPlaying = false, isBuffering = false, statusNotice = ORDER_ONCE_FINISHED_NOTICE, isErrorNotice = false)
            }
            return
        }
        val nextQueue = when {
            forward && currentQueue.playMode == PlayMode.SHUFFLE &&
                currentQueue.currentIndex >= currentQueue.items.lastIndex &&
                currentQueue.items.size > 1 -> currentQueue.reshuffleForNextRound()
            forward -> currentQueue.advanceNext(isAutoAdvance)
            else -> currentQueue.advancePrevious()
        }
        val track = nextQueue.currentTrack ?: return
        if (nextQueue.currentIndex == currentQueue.currentIndex && !forward) {
            seekTo(PlaybackQueue.computeTrimBoundsMs(track).startMs)
            return
        }
        beginTransition()
        recoveryPolicy.reset(track.id)
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        loadAndPlayQueue(nextQueue, track)
    }

    fun cyclePlayMode(random: Random = Random.Default): PlayMode {
        val target = _state.value.playMode.next()
        setPlayMode(target, random)
        return target
    }

    fun setPlayMode(mode: PlayMode, random: Random = Random.Default) {
        // User explicitly changes the mode: any playlist/collection override is superseded.
        modeOverride = QueueModeOverride.None
        val prevQueue = _state.value.queue
        val nextQueue = prevQueue.withPlayMode(mode, random)
        _state.update { it.copy(queue = nextQueue) }
        val controller = mediaController
        if (controller != null) {
            if (!simPlaybackActive && controller.mediaItemCount > 0 && !nextQueue.isEmpty()) {
                syncControllerAroundCurrentItem(controller, nextQueue)
            }
            applyPlayModeToController(controller, nextQueue.playMode)
        }
        if (!nextQueue.isEmpty()) {
            persistLastPlaybackState(nextQueue)
        }
        scheduleNextTrackPreResolveIfReady()
    }

    /**
     * Deleting a playlist downgrades a queue seeded from that same playlist to an unspecified
     * temporary queue and drops its mode override (`L-08` / §5.3).
     */
    fun onPlaylistDeleted(playlistId: String) {
        if (playlistId.isBlank()) return
        if (modeOverride is QueueModeOverride.PlaylistDefault &&
            (modeOverride as QueueModeOverride.PlaylistDefault).playlistId == playlistId
        ) {
            modeOverride = QueueModeOverride.None
        }
        val queue = _state.value.queue
        if (queue.source.type != QueueSourceType.PLAYLIST || queue.source.id != playlistId) return
        val nextQueue = queue.copy(source = QueueSource.NONE)
        _state.update { it.copy(queue = nextQueue) }
        if (!nextQueue.isEmpty()) persistLastPlaybackState(nextQueue)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        if (!simPlaybackActive) {
            mediaController?.setPlaybackSpeed(clamped)
        }
        _state.update { it.copy(playbackSpeed = clamped) }
    }

    fun setSleepTimer(option: SleepTimerOption) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        when (option) {
            SleepTimerOption.OFF -> {
                applyPauseAtEndOfMediaItems(false)
                val next = SleepTimerState(SleepTimerOption.OFF, 0)
                _sleepTimerState.value = next
                _state.update { it.copy(sleepTimer = next) }
            }
            SleepTimerOption.AFTER_CURRENT_TRACK -> {
                // L-07: native Media3 pauseAtEndOfMediaItems stops exactly at the current item end
                // without pre-fetching / briefly playing the next track.
                applyPauseAtEndOfMediaItems(true)
                val next = SleepTimerState(SleepTimerOption.AFTER_CURRENT_TRACK, 0)
                _sleepTimerState.value = next
                _state.update { it.copy(sleepTimer = next) }
            }
            else -> {
                applyPauseAtEndOfMediaItems(false)
                val totalSec = (option.durationMinutes ?: 15) * 60
                val initial = SleepTimerState(option, totalSec)
                _sleepTimerState.value = initial
                _state.update { it.copy(sleepTimer = initial) }
                sleepTimerJob = scope.launch {
                    var left = totalSec
                    // Monotonic deadline prevents device deep-sleep from stretching the countdown.
                    val deadlineMs = elapsedRealtime() + totalSec * 1_000L
                    while (isActive && left > 0) {
                        delay(1_000L)
                        left--
                        val clockLeftSec = ((deadlineMs - elapsedRealtime() + 999L) / 1_000L)
                            .toInt()
                            .coerceAtLeast(0)
                        if (clockLeftSec < left) left = clockLeftSec
                        if (left > 0) {
                            _sleepTimerState.value = SleepTimerState(option, left)
                        }
                    }
                    if (isActive) {
                        if (!simPlaybackActive) {
                            mediaController?.pause()
                        }
                        val offState = SleepTimerState(SleepTimerOption.OFF, 0)
                        _sleepTimerState.value = offState
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                sleepTimer = offState,
                                statusNotice = "定时关闭已触发，已暂停播放",
                                isErrorNotice = false,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun clearSleepTimerInternal() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        applyPauseAtEndOfMediaItems(false)
        val offState = SleepTimerState(SleepTimerOption.OFF, 0)
        _sleepTimerState.value = offState
        _state.update { it.copy(sleepTimer = offState) }
    }

    fun adjustLyricOffset(deltaSec: Double) {
        val track = _state.value.currentTrack ?: return
        if (!deltaSec.isFinite()) return
        val nextOffset = roundOffsetToTenth((_state.value.lyricOffsetSec + deltaSec).coerceIn(-30.0, 30.0))
        _state.update { st ->
            st.copy(lyricOffsetSec = nextOffset)
        }
        _progressState.update { p ->
            p.copy(
                activeLyricIndex = PlaybackQueue.activeLyricIndex(
                    cachedLyricTimesSec,
                    p.currentPositionMs,
                    nextOffset,
                ),
            )
        }
        if (track.isPreview) return
        pendingOffsets[track.id] = nextOffset
        lyricOffsetJob?.cancel()
        lyricOffsetJob = scope.launch {
            delay(300L)
            offsetMutex.withLock {
                for ((id, offset) in pendingOffsets.toMap()) {
                    val result = try {
                        Result.success(gateway.patchTrack(id, TrackPatch(lyricOffset = offset)))
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (err: Exception) {
                        Result.failure(err)
                    }
                    if (pendingOffsets[id] == offset) {
                        pendingOffsets.remove(id)
                        val updated = result.getOrNull()
                        if (updated != null) {
                            onTrackUpdated(updated)
                        } else {
                            // BW-105: surface persistence error without tripping playback isErrorNotice.
                            val detail = unwrapErrorDetail(result.exceptionOrNull()!!)
                            _operationErrors.tryEmit("保存歌词偏移失败：$detail")
                        }
                    }
                }
            }
        }
    }

    fun resetLyricOffset() {
        val delta = -_state.value.lyricOffsetSec
        if (delta != 0.0) adjustLyricOffset(delta)
    }

    fun reloadCurrentLyrics(refresh: Boolean = false) {
        val track = _state.value.currentTrack ?: return
        loadLyricsForTrack(track, refresh = refresh)
    }

    fun applySavedLyrics(doc: LyricDocument) {
        val track = _state.value.currentTrack ?: return
        if (track.id != doc.trackId) return
        lyricsJob?.cancel()
        if ((doc.isCustom || doc.source == "custom") && track.lyricOffset != doc.offsetSec) {
            onTrackUpdated(track.copy(lyricOffset = doc.offsetSec))
        }
        cachedLyricTimesSec = doc.lines.map { it.timeSec }
        _state.update { st ->
            st.copy(
                lyrics = doc.lines,
                lyricSource = doc.source,
                lyricOffsetSec = doc.offsetSec,
            )
        }
        _progressState.update { p ->
            p.copy(
                activeLyricIndex = PlaybackQueue.activeLyricIndex(
                    cachedLyricTimesSec,
                    p.currentPositionMs,
                    doc.offsetSec,
                ),
            )
        }
    }

    /**
     * Exposed internal helper for JVM tests verifying 403/410 stream expiration recovery (A-03).
     */
    internal fun triggerStreamRecoveryForTest(
        trackId: String,
        httpStatusCode: Int?,
        resumeAbsolutePosMs: Long,
    ): Job = recoverExpiredStream(
        trackId = trackId,
        httpStatusCode = httpStatusCode,
        isTransientIo = httpStatusCode == null,
        resumeRelativePosMs = run {
            val track = _state.value.currentTrack
            val bounds = track?.let { PlaybackQueue.computeTrimBoundsMs(it) } ?: TrimBoundsMs(0L, null)
            TrimCoordinateMapper.absolutePositionToPlayerMs(resumeAbsolutePosMs, bounds)
        },
        fallbackErrorMessage = "HTTP ${httpStatusCode ?: 0}",
    )

    private fun handlePlayerError(error: PlaybackException) {
        val track = _state.value.currentTrack
        val httpCode = extractHttpStatusCode(error)
        val isTransientIo = isTransientIoError(error)
        if (track != null) {
            val activeCodecs = StreamResolutionRegistry.getValid(track.id)?.codecs
                ?.takeIf { it.isNotBlank() }
                ?: _state.value.activeCodecs
            if (isDecoderUnsupportedError(error)) {
                runCatching {
                    Log.w(
                        TAG,
                        "Audio decoder unsupported (code=${error.errorCodeName}, codecs='$activeCodecs', trackId=${track.id})",
                        error,
                    )
                }
                val decoderMsg = formatDecoderUnsupportedMessage(activeCodecs, error)
                handleTrackFailure(
                    trackId = track.id,
                    httpStatusCode = null,
                    isTransientIo = false,
                    detail = decoderMsg,
                    resumeRelativePosMs = 0L,
                    failurePrefix = "音频解码不支持",
                )
                return
            }
            val bounds = PlaybackQueue.computeTrimBoundsMs(track)
            val controllerPosMs = mediaController?.currentPosition?.coerceAtLeast(0L) ?: 0L
            // L-07: when Media3 reset its position to 0 during an error, resume from the cached
            // absolute progress instead of restarting the track from the beginning.
            val resumeRelativePosMs = if (controllerPosMs > 0L) {
                controllerPosMs
            } else {
                TrimCoordinateMapper.absolutePositionToPlayerMs(
                    absolutePosMs = _progressState.value.currentPositionMs,
                    bounds = bounds,
                )
            }
            handleTrackFailure(
                trackId = track.id,
                httpStatusCode = httpCode,
                isTransientIo = isTransientIo,
                detail = error.message ?: error.errorCodeName,
                resumeRelativePosMs = resumeRelativePosMs,
            )
            return
        }
        _state.update {
            it.copy(
                isBuffering = false,
                isPlaying = false,
                qualityLabel = "",
                statusNotice = "音频流播放失败：${error.message ?: error.errorCodeName}",
                isErrorNotice = true,
            )
        }
    }

    /**
     * Single entry point for any track-level stream failure (`L-03`), distinguishing permanent
     * media loss from transient/expired CDN URLs before burning retries.
     */
    private fun handleTrackFailure(
        trackId: String,
        httpStatusCode: Int?,
        isTransientIo: Boolean,
        detail: String,
        resumeRelativePosMs: Long,
        failurePrefix: String = "音频流刷新失败",
    ) {
        if (_state.value.currentTrack?.id != trackId) return
        streamFailurePending = true
        if (!simPlaybackActive) mediaController?.pause()
        val kind = BiliStreamFailureClassifier.classify(httpStatusCode, isTransientIo, detail)
        if (kind == StreamFailureKind.PERMANENT) {
            terminateTrackFailure(trackId, detail, kind, failurePrefix)
            return
        }
        val failedTitle = _state.value.currentTrack?.title ?: "曲目"
        _state.update {
            it.copy(
                isBuffering = true,
                qualityLabel = "",
                statusNotice = "「$failedTitle」音频流异常，正在自动重试…",
                isErrorNotice = true,
            )
        }
        recoverExpiredStream(
            trackId = trackId,
            httpStatusCode = httpStatusCode,
            isTransientIo = isTransientIo,
            resumeRelativePosMs = resumeRelativePosMs,
            fallbackErrorMessage = detail,
            failurePrefix = failurePrefix,
        )
    }

    /**
     * Exhausted-retry / permanently-dead track handling with the consecutive-failure breaker.
     * Below the threshold the queue advances automatically; the third consecutive failure stops
     * playback with a retryable error instead of looping forever over dead tracks.
     */
    private fun terminateTrackFailure(
        trackId: String,
        detail: String,
        kind: StreamFailureKind,
        failurePrefix: String = "音频流刷新失败",
    ) {
        if (_state.value.currentTrack?.id != trackId) return
        val decision = failureBreaker.onFailure()
        val failedTitle = _state.value.currentTrack?.title ?: "曲目"
        if (decision == ConsecutiveFailureCircuitBreaker.Decision.TRIP) {
            if (!simPlaybackActive) mediaController?.pause()
            _state.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    qualityLabel = "",
                    statusNotice = CIRCUIT_BREAKER_TRIPPED_NOTICE,
                    isErrorNotice = true,
                )
            }
            return
        }
        if (canAdvanceAfterFailure()) {
            _state.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    qualityLabel = "",
                    statusNotice = "「$failedTitle」播放失败，已跳到下一首",
                    isErrorNotice = false,
                )
            }
            scheduleAdvanceAfterFailure(trackId)
            return
        }
        if (!simPlaybackActive) mediaController?.pause()
        val prefix = if (kind == StreamFailureKind.PERMANENT) "曲目已失效" else failurePrefix
        _state.update {
            it.copy(
                isBuffering = false,
                isPlaying = false,
                qualityLabel = "",
                statusNotice = "$prefix：$detail",
                isErrorNotice = true,
            )
        }
    }

    private fun canAdvanceAfterFailure(): Boolean {
        val queue = _state.value.queue
        if (queue.items.size <= 1) return false
        if (queue.playMode == PlayMode.REPEAT_ONE) return false
        if (queue.playMode == PlayMode.ORDER_ONCE && queue.currentIndex >= queue.items.lastIndex) return false
        return true
    }

    /**
     * Runs in a fresh coroutine because [beginTransition] cancels the job that detected the
     * failure (play or recovery), and that cancellation must not eat the auto-advance.
     */
    private fun scheduleAdvanceAfterFailure(failedTrackId: String) {
        scope.launch {
            val queue = _state.value.queue
            if (queue.currentTrack?.id != failedTrackId) return@launch
            val nextQueue = queue.advanceNext(isAutoAdvance = true)
            if (nextQueue.currentIndex == queue.currentIndex) return@launch
            val track = nextQueue.currentTrack ?: return@launch
            beginTransition()
            recoveryPolicy.reset(track.id)
            _state.update { it.copy(queue = nextQueue) }
            loadAndPlayQueue(nextQueue, track, forceRefresh = true)
        }
    }

    private fun recoverExpiredStream(
        trackId: String,
        httpStatusCode: Int?,
        isTransientIo: Boolean,
        resumeRelativePosMs: Long,
        fallbackErrorMessage: String,
        failurePrefix: String = "音频流刷新失败",
    ): Job {
        recoveryJob?.cancel()
        val generation = transitionGeneration.get()
        val failureKind = BiliStreamFailureClassifier.classify(httpStatusCode, isTransientIo, fallbackErrorMessage)
        var decision = if (failureKind == StreamFailureKind.PERMANENT) {
            StreamRecoveryPolicy.RetryDecision(shouldRetry = false, attemptNumber = 0, delayMs = 0L)
        } else {
            recoveryPolicy.evaluate(trackId, httpStatusCode, isTransientIo)
        }
        return scope.launch {
            if (!decision.shouldRetry) {
                if (generationStillCurrent(generation, trackId)) {
                    terminateTrackFailure(trackId, fallbackErrorMessage, failureKind, failurePrefix)
                }
                return@launch
            }

            // BW-105: align stream-resolve retry attempts with StreamRecoveryPolicy (up to 2 retries)
            // instead of aborting after retry 1 on transient resolve failures.
            val legacyMediaId = canonicalTrackIdToMediaId[trackId]
            var refreshed: ResolvedStream? = null
            var lastDetail = fallbackErrorMessage
            var lastKind = failureKind

            while (decision.shouldRetry) {
                _state.update {
                    it.copy(
                        isBuffering = true,
                        statusNotice = "流地址已过期或波动，正在自动刷新续播（第 ${decision.attemptNumber}/${recoveryPolicy.maxRetriesPerTrack} 次）…",
                        isErrorNotice = true,
                    )
                }
                if (decision.delayMs > 0L) {
                    delay(decision.delayMs)
                }
                if (!generationStillCurrent(generation, trackId)) return@launch

                // Clear stale cached URL for both canonical trackId and any promoted legacy preview mediaId (`AU-05`).
                StreamResolutionRegistry.requestForceRefresh(trackId)
                if (legacyMediaId != null) {
                    StreamResolutionRegistry.requestForceRefresh(legacyMediaId)
                }
                val preResolveTrack = _state.value.currentTrack
                val attemptResult = try {
                    val resolved = if (preResolveTrack != null && preResolveTrack.id == trackId && preResolveTrack.isPreview) {
                        gateway.resolvePreviewAudioStream(
                            bvid = preResolveTrack.bvid,
                            cid = preResolveTrack.cid,
                            forceRefresh = true,
                        )
                    } else {
                        gateway.resolveAudioStream(trackId, forceRefresh = true)
                    }
                    Result.success(resolved)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (err: Throwable) {
                    Result.failure(err)
                }

                if (!generationStillCurrent(generation, trackId)) return@launch
                val succeeded = attemptResult.getOrNull()
                if (succeeded != null) {
                    refreshed = succeeded
                    break
                }
                val detail = unwrapErrorDetail(attemptResult.exceptionOrNull()!!)
                val kind = BiliStreamFailureClassifier.classify(null, isTransientIo, detail)
                lastDetail = detail
                lastKind = kind
                if (kind == StreamFailureKind.PERMANENT) {
                    break
                }
                decision = recoveryPolicy.evaluate(trackId, null, isTransientIo)
            }

            val resolvedStream = refreshed
            if (resolvedStream == null) {
                if (generationStillCurrent(generation, trackId)) {
                    terminateTrackFailure(trackId, lastDetail, lastKind, failurePrefix)
                }
                return@launch
            }

            if (!generationStillCurrent(generation, trackId)) return@launch
            streamFailurePending = false
            controllerResolvedIds += trackId
            StreamResolutionRegistry.put(trackId, resolvedStream)
            if (legacyMediaId != null) {
                controllerResolvedIds += legacyMediaId
                StreamResolutionRegistry.put(legacyMediaId, resolvedStream)
            }

            val track = _state.value.currentTrack
            if (track == null || track.id != trackId || generation != transitionGeneration.get()) return@launch
            val bounds = PlaybackQueue.computeTrimBoundsMs(track)
            val resumeAbsMs = TrimCoordinateMapper.playerPositionToAbsoluteMs(resumeRelativePosMs, bounds)

            val controller = mediaController
            if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
                val targetIdx = controller.currentMediaItemIndex.coerceIn(0, controller.mediaItemCount - 1)
                if (legacyMediaId != null) {
                    // Upgrade legacy preview MediaItem to canonical `biliwave://track/{id}` so future seeks/caching work cleanly.
                    canonicalTrackIdToMediaId.remove(trackId)
                    mediaIdToCanonicalTrackId.remove(legacyMediaId)
                    controller.replaceMediaItem(targetIdx, buildMediaItem(track))
                }
                controller.seekTo(targetIdx, resumeRelativePosMs)
                controller.prepare()
                controller.play()
                _state.update {
                    it.copy(
                        isBuffering = true,
                        qualityLabel = resolvedStream.qualityLabel,
                        statusNotice = null,
                        isErrorNotice = false,
                    )
                }
                _progressState.update { p ->
                    p.copy(
                        currentPositionMs = resumeAbsMs,
                        activeLyricIndex = PlaybackQueue.activeLyricIndex(
                            cachedLyricTimesSec,
                            resumeAbsMs,
                            _state.value.lyricOffsetSec,
                        ),
                    )
                }
            } else {
                // Pure JVM / preview fallback mode
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = true,
                        qualityLabel = resolvedStream.qualityLabel,
                        statusNotice = null,
                        isErrorNotice = false,
                    )
                }
                _progressState.update { p ->
                    p.copy(
                        currentPositionMs = resumeAbsMs,
                        activeLyricIndex = PlaybackQueue.activeLyricIndex(
                            cachedLyricTimesSec,
                            resumeAbsMs,
                            _state.value.lyricOffsetSec,
                        ),
                    )
                }
            }
        }.also { recoveryJob = it }
    }

    private fun applyPlayModeToController(controller: Player, mode: PlayMode) {
        // Always disable ExoPlayer's black-box shuffle; PlaybackQueue owns the explicit Fisher-Yates
        // order in `queue.items` so ExoPlayer, lockscreen controls, and Queue UI stay 100% WYSIWYG.
        controller.shuffleModeEnabled = false
        controller.repeatMode = when (mode) {
            PlayMode.LIST_LOOP -> Player.REPEAT_MODE_ALL
            PlayMode.SHUFFLE -> Player.REPEAT_MODE_ALL
            PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            PlayMode.ORDER_ONCE -> Player.REPEAT_MODE_OFF
        }
    }

    /**
     * `pauseAtEndOfMediaItems` lives on [ExoPlayer]; the UI holds a [MediaController]. When the
     * controller already is a local ExoPlayer (JVM test double / same process) we set it directly,
     * otherwise the intent is forwarded to the Service ExoPlayer via a custom session command.
     */
    private fun applyPauseAtEndOfMediaItems(enabled: Boolean) {
        val controller = mediaController ?: return
        pauseAtEndDispatcher?.let { dispatcher ->
            dispatcher(controller, enabled)
            return
        }
        if (controller is ExoPlayer) {
            controller.pauseAtEndOfMediaItems = enabled
            return
        }
        if (controller is MediaController) {
            runCatching {
                controller.sendCustomCommand(
                    BiliWaveSessionCommands.SET_PAUSE_AT_END,
                    Bundle().apply { putBoolean(BiliWaveSessionCommands.KEY_ENABLED, enabled) },
                )
            }
        }
    }

    private fun mediaIdMatchesTrack(mediaId: String?, trackId: String): Boolean =
        mediaId != null && (mediaId == trackId ||
            (mediaIdToCanonicalTrackId[mediaId] ?: mediaId) == trackId ||
            canonicalTrackIdToMediaId[trackId] == mediaId)

    /**
     * Bumps the transition generation and cancels every in-flight target-changing job (`L-03`).
     * Callers that are themselves running inside [playJob]/[recoveryJob] must schedule follow-up
     * work in a fresh coroutine (`scope.launch`) so cancellation cannot eat the transition.
     */
    private fun beginTransition(): Long {
        val generation = transitionGeneration.incrementAndGet()
        playJob?.cancel()
        playJob = null
        recoveryJob?.cancel()
        recoveryJob = null
        cancelPreResolve()
        resolving = false
        streamFailurePending = false
        pendingSeekUntilNs = null
        return generation
    }

    private fun cancelPreResolve() {
        preResolveJob?.cancel()
        preResolveJob = null
        preResolveGeneration = -1L
        preResolveTargetId = null
    }

    /**
     * Silently resolves the next online track (`queue.nextIndex(isAutoAdvance = true)`) after
     * [PRE_RESOLVE_STABLE_PLAYBACK_DELAY_MS] (3s) of steady `STATE_READY && isPlaying` playback
     * (`Batch V6 §6.3`), caching only the signed stream URL & headers in [StreamResolutionRegistry]
     * (40-min TTL) without pre-downloading audio bytes.
     */
    private fun scheduleNextTrackPreResolveIfReady() {
        if (simPlaybackActive) return
        val controller = mediaController ?: return
        if (controller.playbackState != Player.STATE_READY || !controller.isPlaying) {
            cancelPreResolve()
            return
        }
        if (resolving || replacingCurrent || streamFailurePending) return
        val queue = _state.value.queue
        val currentTrackId = queue.currentTrack?.id ?: return
        val candidate = selectPreResolveCandidate(
            queue = queue,
            isTrackCached = { mediaCacheManager?.isTrackCached(it) == true },
            hasValidResolvedStream = { StreamResolutionRegistry.getValid(it) != null },
        ) ?: run {
            cancelPreResolve()
            return
        }
        val generation = transitionGeneration.get()
        if (preResolveJob?.isActive == true &&
            preResolveGeneration == generation &&
            preResolveTargetId == candidate.id
        ) {
            return
        }
        cancelPreResolve()
        preResolveGeneration = generation
        preResolveTargetId = candidate.id
        preResolveJob = scope.launch {
            delay(PRE_RESOLVE_STABLE_PLAYBACK_DELAY_MS)
            if (!isActive || !generationStillCurrent(generation, currentTrackId)) return@launch
            val liveController = mediaController ?: return@launch
            if (liveController.playbackState != Player.STATE_READY || !liveController.isPlaying) return@launch
            val latestCandidate = selectPreResolveCandidate(
                queue = _state.value.queue,
                isTrackCached = { mediaCacheManager?.isTrackCached(it) == true },
                hasValidResolvedStream = { StreamResolutionRegistry.getValid(it) != null },
            ) ?: return@launch
            val resolved = try {
                if (latestCandidate.isPreview) {
                    gateway.resolvePreviewAudioStream(
                        bvid = latestCandidate.bvid,
                        cid = latestCandidate.cid,
                        forceRefresh = false,
                    )
                } else {
                    gateway.resolveAudioStream(latestCandidate.id, forceRefresh = false)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                // Silent prefetch: never interrupt active playback or trip the failure breaker.
                return@launch
            }
            if (!isActive || resolved.url.isBlank()) return@launch
            val cachedStream = ensurePreResolveTtl(resolved)
            val cacheKey = if (latestCandidate.isPreview) {
                MediaCacheManager.cacheKeyForTrackId(latestCandidate.id)
            } else {
                MediaCacheManager.cacheKeyForTrack(latestCandidate)
            }
            controllerResolvedIds += latestCandidate.id
            StreamResolutionRegistry.put(latestCandidate.id, cachedStream, cacheKey = cacheKey)
        }
    }

    /** True only while [generation] is still the live transition and [trackId] is still current. */
    private fun generationStillCurrent(generation: Long, trackId: String): Boolean =
        generation == transitionGeneration.get() && _state.value.currentTrack?.id == trackId

    /**
     * Runs [block] against a live Media3 controller only when no in-process test double is active.
     * Production with a not-yet-connected service simply skips the timeline write.
     */
    private inline fun withLiveTimeline(block: (Player, Long) -> Unit) {
        if (simPlaybackActive) return
        val controller = mediaController ?: return
        block(controller, transitionGeneration.get())
    }

    private fun PlaybackQueue.toMediaItems(): List<MediaItem> = items.map(::buildMediaItem)

    /**
     * Gaplessly synchronizes ExoPlayer's MediaItems BEFORE and AFTER `currentMediaItemIndex`
     * using `removeMediaItems` / `addMediaItems`, leaving the currently playing MediaItem
     * untouched so audio never stutters or re-buffers when toggling shuffle/order or inserting next.
     */
    private fun syncControllerAroundCurrentItem(
        controller: Player,
        nextQueue: PlaybackQueue,
    ) {
        val activeTrack = nextQueue.currentTrack ?: return
        val targetIdx = nextQueue.currentIndex
        if (targetIdx !in nextQueue.items.indices) return
        val curIdx = controller.currentMediaItemIndex
        if (curIdx !in 0 until controller.mediaItemCount) return
        if (!mediaIdMatchesTrack(controller.getMediaItemAt(curIdx).mediaId, activeTrack.id)) return

        // Skip mutation when ExoPlayer's timeline already matches `nextQueue.items` identically.
        if (controller.mediaItemCount == nextQueue.items.size && curIdx == targetIdx) {
            var identical = true
            for (i in nextQueue.items.indices) {
                if (!mediaIdMatchesTrack(controller.getMediaItemAt(i).mediaId, nextQueue.items[i].id)) {
                    identical = false
                    break
                }
            }
            if (identical) return
        }

        // Remove items strictly AFTER current item, then strictly BEFORE current item.
        if (curIdx + 1 < controller.mediaItemCount) {
            controller.removeMediaItems(curIdx + 1, controller.mediaItemCount)
        }
        if (curIdx > 0) {
            controller.removeMediaItems(0, curIdx)
        }
        // Now the untouched active item sits at index 0. Re-insert neighbors before and after it.
        if (targetIdx > 0) {
            val beforeItems = nextQueue.items.subList(0, targetIdx).map(::buildMediaItem)
            controller.addMediaItems(0, beforeItems)
        }
        if (targetIdx + 1 < nextQueue.items.size) {
            val afterItems = nextQueue.items.subList(targetIdx + 1, nextQueue.items.size).map(::buildMediaItem)
            controller.addMediaItems(targetIdx + 1, afterItems)
        }
    }

    private fun loadLyricsForTrack(track: TrackItem, refresh: Boolean = false) {
        lyricsJob?.cancel()
        val expectedTrackId = track.id
        lyricsJob = scope.launch {
            val lyricDoc = try {
                gateway.playbackLyrics(track, refresh)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                null
            }
            if (_state.value.currentTrack?.id != expectedTrackId) return@launch
            val lines = lyricDoc?.lines.orEmpty()
            val offset = pendingOffsets[track.id] ?: lyricDoc?.offsetSec ?: track.lyricOffset ?: 0.0
            val lineTimes = lines.map { line -> line.timeSec }
            cachedLyricTimesSec = lineTimes
            _state.update { st ->
                if (st.currentTrack?.id != expectedTrackId) return@update st
                st.copy(
                    lyrics = lines,
                    lyricSource = lyricDoc?.source.orEmpty(),
                    lyricOffsetSec = offset,
                )
            }
            _progressState.update { p ->
                p.copy(
                    activeLyricIndex = PlaybackQueue.activeLyricIndex(
                        lineTimes,
                        p.currentPositionMs,
                        offset,
                    ),
                )
            }
        }
    }

    private fun loadAndPlayQueue(
        queue: PlaybackQueue,
        activeTrack: TrackItem,
        forceRefresh: Boolean = false,
        initialPositionMs: Long = 0L,
        autoPlay: Boolean = true,
    ) {
        playJob?.cancel()
        recoveryJob?.cancel()
        var effectiveQueue = queue
        var track = activeTrack
        if (track.isPreview) {
            // Lazy promotion on switch-back: if the preview was imported in the meantime, play
            // the formal track (and keep caching) instead of the ephemeral preview URI.
            knownTracksById.values.firstOrNull { candidate ->
                !candidate.isPreview &&
                    candidate.bvid == track.bvid &&
                    (track.cid == 0L || candidate.cid == 0L || candidate.cid == track.cid)
            }?.let { real ->
                promotePreviewTrack(track.id, real)
                effectiveQueue = _state.value.queue
                track = real
            }
        }
        val targetTrackId = effectiveQueue.currentTrack?.id ?: return
        val generation = transitionGeneration.get()
        resolving = true
        streamFailurePending = false
        pendingSeekUntilNs = null
        completedEmittedForCurrentTrack = false
        if (lastNaturallyCompletedTrackId == targetTrackId) {
            lastNaturallyCompletedTrackId = null
        }
        if (!simPlaybackActive) mediaController?.pause()
        simPlaybackActive = false
        cachedLyricTimesSec = emptyList()
        val bounds = PlaybackQueue.computeTrimBoundsMs(track)
        val fallbackEndMs = TrimCoordinateMapper.effectiveEndMs(bounds, 0L, track.duration)
        val startAbsMs = if (initialPositionMs > bounds.startMs) {
            initialPositionMs.coerceAtMost((fallbackEndMs - 1_000L).coerceAtLeast(bounds.startMs))
        } else {
            bounds.startMs
        }
        val startRelativeMs = TrimCoordinateMapper.absolutePositionToPlayerMs(
            absolutePosMs = startAbsMs,
            bounds = bounds,
            totalAbsoluteDurationMs = fallbackEndMs,
        )
        recordLastTrackPosition(targetTrackId, startAbsMs, fallbackEndMs)
        _state.update {
            it.copy(
                isBuffering = true,
                isPlaying = false,
                lyrics = emptyList(),
                lyricSource = "",
                lyricOffsetSec = pendingOffsets[track.id] ?: track.lyricOffset ?: 0.0,
                qualityLabel = track.quality.orEmpty(),
                activeCodecs = "",
                isPreviewStream = false,
                statusNotice = null,
                isErrorNotice = false,
            )
        }
        _progressState.value = PlaybackProgressState(
            currentPositionMs = startAbsMs,
            bufferedPositionMs = startAbsMs,
            trimStartMs = bounds.startMs,
            durationMs = fallbackEndMs,
            activeLyricIndex = -1,
        )
        loadLyricsForTrack(track)

        // Wait for the event-driven Media3 service handshake instead of polling.
        playJob = scope.launch {
            var controller = mediaController
            if (controller == null && connectServiceOnDemand) {
                controller = awaitConnectedPlayer(
                    timeoutMs = CONNECTION_HANDSHAKE_TIMEOUT_MS,
                    triggerConnect = true,
                )
            }
            if (transitionGeneration.get() != generation) return@launch

            // Check if the active track is already cached locally on disk (offline-ready fast path)
            val isLocalOrCached = !track.isPreview &&
                (!track.localPath.isNullOrBlank() ||
                    (!forceRefresh && mediaCacheManager?.isTrackCached(track) == true))

            var resolvedActive: ResolvedStream? = null
            if (!isLocalOrCached || controller == null) {
                val cachedResolved = if (!forceRefresh) {
                    StreamResolutionRegistry.getValid(track.id)?.takeIf { it.url.isNotBlank() }
                } else {
                    null
                }
                resolvedActive = cachedResolved ?: try {
                    if (track.isPreview) {
                        gateway.resolvePreviewAudioStream(
                            bvid = track.bvid,
                            cid = track.cid,
                            forceRefresh = forceRefresh,
                        )
                    } else {
                        gateway.resolveAudioStream(track.id, forceRefresh = forceRefresh)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (err: Throwable) {
                    if (!isActive || transitionGeneration.get() != generation) return@launch
                    resolving = false
                    handleTrackFailure(
                        trackId = track.id,
                        httpStatusCode = null,
                        isTransientIo = true,
                        detail = unwrapErrorDetail(err),
                        resumeRelativePosMs = startRelativeMs,
                        failurePrefix = "音频流解析失败",
                    )
                    return@launch
                }
                if (cachedResolved == null) {
                    val cacheKey = if (track.isPreview) {
                        MediaCacheManager.cacheKeyForTrackId(track.id)
                    } else {
                        MediaCacheManager.cacheKeyForTrack(track)
                    }
                    controllerResolvedIds += track.id
                    StreamResolutionRegistry.put(track.id, resolvedActive, cacheKey = cacheKey)
                }
            }

            if (!isActive || transitionGeneration.get() != generation) return@launch
            resolving = false
            if (_state.value.queue.currentTrack?.id != targetTrackId) return@launch
            val liveQueue = _state.value.queue

            if (controller == null || (resolvedActive != null && resolvedActive.url.isBlank())) {
                if (allowsInProcessFallback) {
                    // Pure JVM test double ONLY (never production, `L-07`).
                    simPlaybackActive = true
                    failureBreaker.onTrackReady()
                    val previewFlag = resolvedActive?.isPreview == true
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            isPlaying = autoPlay,
                            qualityLabel = resolvedActive?.qualityLabel ?: track.quality.orEmpty(),
                            activeCodecs = resolvedActive?.codecs.orEmpty(),
                            isPreviewStream = previewFlag,
                            statusNotice = if (previewFlag) PREVIEW_STREAM_NOTICE else null,
                            isErrorNotice = false,
                        )
                    }
                    persistLastPlaybackState(liveQueue)
                    return@launch
                }
                // Production: retryable error state; a late attachPlayer takes over this intent.
                pendingPlaybackIntent = PendingPlaybackIntent(liveQueue, startAbsMs, autoPlay)
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        qualityLabel = "",
                        statusNotice = CONNECTION_RETRY_NOTICE,
                        isErrorNotice = true,
                    )
                }
                persistLastPlaybackState(liveQueue)
                return@launch
            }

            // Push ALL tracks in the queue into ExoPlayer's native Timeline (A-01).
            // Online Bilibili tracks use `biliwave://track/{trackId}` + deterministic `customCacheKey`,
            // resolved lazily by `BiliHttpDataSourceFactory` (`CacheDataSource` -> `ResolvingDataSource`).
            val mediaItems = liveQueue.items.map { item -> buildMediaItem(item) }
            val activeMediaIndex = liveQueue.currentIndex

            simPlaybackActive = false
            applyPlayModeToController(controller, liveQueue.playMode)
            controller.setPlaybackSpeed(_state.value.playbackSpeed)
            // IMPORTANT (A-04 / A-05): Pass relative position because `ClippingConfiguration` already shifts
            // the start of the media item to `bounds.startMs`.
            controller.setMediaItems(mediaItems, activeMediaIndex, startRelativeMs)
            controller.prepare()
            if (autoPlay) controller.play() else controller.pause()
            // BW-008: NEVER call `failureBreaker.onTrackReady()` here before Media3 actually reaches
            // `Player.STATE_READY`; let `onPlaybackStateChanged` & `onIsPlayingChanged` drive authoritative state.
            pendingPlaybackIntent = null
            val alreadyReady = controller.playbackState == Player.STATE_READY
            val effectiveQuality = resolvedActive?.qualityLabel
                ?: track.quality?.takeIf { it.isNotBlank() }
                ?: if (isLocalOrCached) "已缓存" else ""
            val isTrialPreview = resolvedActive?.isPreview == true
            val effectiveCodecs = resolvedActive?.codecs.orEmpty()
            _state.update {
                val base = it.copy(
                    isPlaying = autoPlay && controller.isPlaying,
                    isBuffering = autoPlay && !alreadyReady,
                    qualityLabel = effectiveQuality,
                    activeCodecs = effectiveCodecs,
                    isPreviewStream = isTrialPreview,
                    statusNotice = if (isTrialPreview) PREVIEW_STREAM_NOTICE else null,
                    isErrorNotice = false,
                )
                base
            }
            persistLastPlaybackState(liveQueue)
            if (!track.isPreview) {
                incrementTrackPlayCountAsync(track.id)
            }
        }
    }

    private fun buildMetadata(track: TrackItem): MediaMetadata =
        MediaMetadata.Builder()
            .setTitle(track.playbackTitle)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .apply {
                val normalizedCover = BiliImageHeaders.normalizeImageUrl(track.cover)
                if (!normalizedCover.isNullOrBlank()) {
                    setArtworkUri(normalizedCover.toUri())
                }
            }
            .build()


    private fun mediaItemWithMetadata(item: MediaItem, track: TrackItem): MediaItem {
        val builder = item.buildUpon().setMediaMetadata(buildMetadata(track))
        val bounds = PlaybackQueue.computeTrimBoundsMs(track)
        if (bounds.startMs > 0L || bounds.endMs != null) {
            val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(bounds.startMs)
            if (bounds.endMs != null) clipping.setEndPositionMs(bounds.endMs)
            builder.setClippingConfiguration(clipping.build())
        } else {
            builder.setClippingConfiguration(MediaItem.ClippingConfiguration.UNSET)
        }
        return builder.build()
    }

    private fun buildMediaItem(track: TrackItem): MediaItem {
        val metadata = buildMetadata(track)
        val bounds = PlaybackQueue.computeTrimBoundsMs(track)
        val localPath = track.localPath?.takeIf { it.isNotBlank() }
        val builder = MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(mediaUri(track))
            .setMediaMetadata(metadata)

        if (localPath == null && !track.isPreview) {
            builder.setCustomCacheKey(MediaCacheManager.cacheKeyForTrack(track))
        }

        if (bounds.startMs > 0L || bounds.endMs != null) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(bounds.startMs)
            if (bounds.endMs != null) {
                clipBuilder.setEndPositionMs(bounds.endMs)
            }
            builder.setClippingConfiguration(clipBuilder.build())
        }
        return builder.build()
    }

    /**
     * Builds the Media3 resumption payload for `MediaSession.Callback.onPlaybackResumption`
     * (`L-07`): restores the persisted queue plus the last collection/episode position so a
     * Bluetooth/system cold wake resumes exactly where the user left off.
     */
    fun buildResumptionMediaItems(
        libraryTracks: List<TrackItem>,
        resolveStartPositionMs: (TrackItem) -> Long = { 0L },
    ): MediaSession.MediaItemsWithStartPosition? {
        val snapshot = runCatching { stateStorage?.load() }.getOrNull() ?: return null
        val formalQueueIds = snapshot.queueIds.filterNot { it.startsWith(PREVIEW_ID_PREFIX) }
        if (formalQueueIds.isEmpty()) return null
        val byId = libraryTracks.associateBy { it.id }
        val restoredTracks = formalQueueIds.mapNotNull { byId[it] }.distinctBy { it.id }
        if (restoredTracks.isEmpty()) return null
        val savedCurrentId = snapshot.queueIds
            .getOrNull(snapshot.currentIndex)
            ?.takeIf { !it.startsWith(PREVIEW_ID_PREFIX) }
        val startIndex = savedCurrentId
            ?.let { id -> restoredTracks.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: snapshot.currentIndex.coerceIn(0, restoredTracks.lastIndex)
        val active = restoredTracks[startIndex]
        val startAbsoluteMs = runCatching { resolveStartPositionMs(active) }.getOrDefault(0L)
            .coerceAtLeast(0L)
        // BW-040: `buildMediaItem` attaches `ClippingConfiguration(startPositionMs = bounds.startMs)`,
        // so pass relative player coordinates to avoid double-applying `trimStart`.
        val bounds = PlaybackQueue.computeTrimBoundsMs(active)
        val fallbackEndMs = TrimCoordinateMapper.effectiveEndMs(bounds, 0L, active.duration)
        val startRelativeMs = TrimCoordinateMapper.absolutePositionToPlayerMs(
            absolutePosMs = startAbsoluteMs,
            bounds = bounds,
            totalAbsoluteDurationMs = fallbackEndMs,
        )
        return MediaSession.MediaItemsWithStartPosition(
            restoredTracks.map(::buildMediaItem),
            startIndex,
            startRelativeMs,
        )
    }

    /**
     * Exposed internal helper for JVM tests verifying A-11 high-frequency progress updates
     * emit ONLY on [progressState] without touching [state].
     */
    internal fun publishProgressForTest(
        positionMs: Long,
        bufferedPositionMs: Long = positionMs,
        durationMs: Long = _progressState.value.durationMs,
    ) {
        val track = _state.value.currentTrack
        val offsetSec = _state.value.lyricOffsetSec
        recordLastTrackPosition(track?.id, positionMs, durationMs)
        _progressState.update { current ->
            current.copy(
                currentPositionMs = positionMs,
                bufferedPositionMs = bufferedPositionMs,
                durationMs = durationMs,
                activeLyricIndex = PlaybackQueue.activeLyricIndex(
                    cachedLyricTimesSec,
                    positionMs,
                    offsetSec,
                ),
            )
        }
    }

    private suspend fun awaitProgressTick(intervalMs: Long) {
        if (intervalMs <= HIGH_PRECISION_PROGRESS_POLL_INTERVAL_MS) {
            delay(intervalMs)
            return
        }
        // Wake immediately if full-screen high-precision lyric sync turns on during a 500ms sleep.
        withTimeoutOrNull(intervalMs) {
            _highPrecisionProgress.first { it }
        }
    }

    internal fun startProgressLoop() {
        if (progressJob != null) return
        progressJob = scope.launch {
            while (isActive) {
                val st = _state.value
                val track = st.currentTrack
                // L-07 / F-01: fully suspend (no wakeups) whenever nothing is playing.
                if (track == null || !st.isPlaying) {
                    _state.first { it.currentTrack != null && it.isPlaying }
                    continue
                }
                val intervalMs = currentProgressPollIntervalMs()
                val bounds = PlaybackQueue.computeTrimBoundsMs(track)
                if (!simPlaybackActive && mediaController != null) {
                    val ctrl = mediaController!!
                    if (!acceptsPlayerEvent() || pendingSeekUntilNs?.let { nanoTime() < it } == true) {
                        awaitProgressTick(intervalMs)
                        continue
                    }
                    val playerPosMs = ctrl.currentPosition.coerceAtLeast(0L)
                    val playerBufferedMs = ctrl.bufferedPosition.coerceAtLeast(0L)
                    val playerDurMs = ctrl.duration.takeIf { it > 0L } ?: 0L
                    val absPosMs = TrimCoordinateMapper.playerPositionToAbsoluteMs(playerPosMs, bounds)
                    val absBufferedMs = TrimCoordinateMapper.playerPositionToAbsoluteMs(playerBufferedMs, bounds)
                    val effEndMs = TrimCoordinateMapper.effectiveEndMs(bounds, playerDurMs, track.duration)
                    val lyricIdx = PlaybackQueue.activeLyricIndex(
                        cachedLyricTimesSec,
                        absPosMs,
                        st.lyricOffsetSec,
                    )
                    recordLastTrackPosition(track.id, absPosMs, effEndMs)
                    _progressState.update { current ->
                        current.copy(
                            currentPositionMs = absPosMs,
                            bufferedPositionMs = absBufferedMs,
                            trimStartMs = bounds.startMs,
                            durationMs = effEndMs,
                            activeLyricIndex = lyricIdx,
                        )
                    }
                } else {
                    val currentProgress = _progressState.value
                    val nextAbsMs = (currentProgress.currentPositionMs + intervalMs)
                        .coerceAtMost(currentProgress.durationMs.coerceAtLeast(1L))
                    if (PlaybackQueue.hasReachedTrimEnd(track, nextAbsMs, currentProgress.durationMs) ||
                        (currentProgress.durationMs > 0L && nextAbsMs >= currentProgress.durationMs)
                    ) {
                        if (st.playMode != PlayMode.REPEAT_ONE) {
                            emitTrackCompletedIfNeeded(track)
                        }
                        if (!stopAfterCurrentTrack()) skipNext(isAutoAdvance = true)
                    } else {
                        val lyricIdx = PlaybackQueue.activeLyricIndex(
                            cachedLyricTimesSec,
                            nextAbsMs,
                            st.lyricOffsetSec,
                        )
                        recordLastTrackPosition(track.id, nextAbsMs, currentProgress.durationMs)
                        _progressState.update { current ->
                            current.copy(
                                currentPositionMs = nextAbsMs,
                                bufferedPositionMs = current.durationMs,
                                activeLyricIndex = lyricIdx,
                            )
                        }
                    }
                }
                awaitProgressTick(intervalMs)
            }
        }
    }

    private fun persistLastPlaybackState(queue: PlaybackQueue) {
        val storage = stateStorage ?: return
        val allFormalItems = queue.items.filterNot { it.isPreview }
        if (allFormalItems.isEmpty()) {
            if (queue.items.isNotEmpty()) {
                // Never overwrite the last formal library snapshot with an all-preview queue.
                return
            }
            storage.save(
                PersistedPlaybackSnapshot(
                    queueIds = emptyList(),
                    currentIndex = 0,
                    sourceType = queue.source.type.wireValue,
                    sourceId = queue.source.id,
                    sourceLabel = queue.source.label,
                    playModeWire = queue.playMode.wireValue,
                ),
            )
            return
        }
        val current = queue.currentTrack
        val rawCurrentFormalIndex = if (current != null && !current.isPreview) {
            allFormalItems.indexOfFirst { it.id == current.id }.takeIf { it >= 0 }
        } else {
            null
        } ?: queue.items
            .take(queue.currentIndex.coerceAtLeast(0))
            .count { !it.isPreview }
            .coerceIn(0, allFormalItems.lastIndex)
        // BW-046: center the persisted window around `currentIndex` (up to 1000 lightweight IDs)
        // so queues exceeding 200 tracks always restore accurately on the active track.
        val (windowedFormalItems, currentFormalIndex) = sliceWindowAroundIndex(
            items = allFormalItems,
            currentIndex = rawCurrentFormalIndex,
            maxSize = MAX_PERSISTED_QUEUE_SIZE,
        )
        val formalIds = windowedFormalItems.map { it.id }
        val formalIdSet = formalIds.toHashSet()
        val formalOriginalIds = queue.originalItems
            .ifEmpty { queue.items }
            .filterNot { it.isPreview }
            .map { it.id }
            .filter { it in formalIdSet }
            .distinct()
        val snapshot = PersistedPlaybackSnapshot(
            queueIds = formalIds,
            originalQueueIds = formalOriginalIds,
            currentIndex = currentFormalIndex,
            sourceType = queue.source.type.wireValue,
            sourceId = queue.source.id,
            sourceLabel = queue.source.label,
            playModeWire = queue.playMode.wireValue,
            isModeOverride = isModeOverride,
            modeOverrideKind = PersistedPlaybackSnapshot.modeOverrideKindOf(modeOverride),
            modeOverrideId = PersistedPlaybackSnapshot.modeOverrideIdOf(modeOverride),
        )
        // SharedPreferences.apply schedules disk IO and preserves the order of edits.
        runCatching { storage.save(snapshot) }
    }

    private fun extractHttpStatusCode(error: PlaybackException): Int? {
        var cur: Throwable? = error.cause
        while (cur != null) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
        }
        return null
    }

    private fun isTransientIoError(error: PlaybackException): Boolean {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            -> true
            else -> false
        }
    }

    private fun unwrapErrorDetail(err: Throwable): String = when (err) {
        is FfiException -> UniffiCoreGateway.extractFfiDetail(err)
        else -> err.message?.removePrefix("detail=")
    }?.ifBlank { "未知错误" } ?: "未知错误"

    fun release() {
        StreamResolutionRegistry.removeListener(streamResolvedListener)
        if (!connectionDeferred.isCompleted) connectionDeferred.complete(null)
        progressJob?.cancel()
        progressJob = null
        playJob?.cancel()
        lyricsJob?.cancel()
        recoveryJob?.cancel()
        cancelPreResolve()
        sleepTimerJob?.cancel()
        controllerResolvedIds.forEach { StreamResolutionRegistry.invalidate(it) }
        controllerResolvedIds.clear()
        mediaController?.removeListener(playerListener)
        mediaController?.release()
        mediaController = null
        scope.cancel()
    }

    companion object {
        internal const val MAX_PERSISTED_QUEUE_SIZE = 1_000
        internal const val PROGRESS_POLL_INTERVAL_MS = 500L
        internal const val HIGH_PRECISION_PROGRESS_POLL_INTERVAL_MS = 100L
        internal const val PRE_RESOLVE_STABLE_PLAYBACK_DELAY_MS = 3_000L
        internal const val PRE_RESOLVE_DEFAULT_TTL_SEC = 40L * 60L
        private const val CONNECTION_HANDSHAKE_TIMEOUT_MS = 2_500L
        const val ORDER_ONCE_FINISHED_NOTICE = "当前列表已播放完毕"
        const val SLEEP_TIMER_AFTER_TRACK_NOTICE = "定时关闭：本首播放完毕，已自动暂停"
        const val CONNECTION_RETRY_NOTICE = "音频服务连接超时，点击重试"
        const val CIRCUIT_BREAKER_TRIPPED_NOTICE = "连续 3 首音频流失效，已暂停播放"
        const val PREVIEW_STREAM_NOTICE = "试看片段（需大会员/充电权限，未写入离线缓存）"
        private const val TAG = "BiliWavePlayback"

        /** Detects Media3 audio decoder/format capability errors (`BW-013`). */
        internal fun isDecoderUnsupportedError(error: PlaybackException): Boolean =
            error.errorCode in setOf(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            )

        /** Detects Dolby Digital / E-AC-3 codec identifiers (`BW-013`). */
        internal fun isDolbyEac3Codec(codecs: String): Boolean {
            val lower = codecs.trim().lowercase()
            if (lower.isEmpty()) return false
            return lower.contains("ec-3") ||
                lower.contains("eac3") ||
                lower.contains("ac-3") ||
                lower.contains("ac3") ||
                lower.contains("dolby")
        }

        /** Formats a clean user-facing error for unsupported audio codecs (especially Dolby E-AC-3, `BW-013`). */
        internal fun formatDecoderUnsupportedMessage(codecs: String, error: PlaybackException): String {
            val cleanCodecs = codecs.trim()
            return if (isDolbyEac3Codec(cleanCodecs)) {
                "当前设备不支持杜比音效（$cleanCodecs）解码，请在设置中切换标准音质后重试"
            } else {
                val label = cleanCodecs.ifBlank { error.errorCodeName }
                "当前设备不支持该音频编码（$label）解码"
            }
        }

        /**
         * Centers a bounded snapshot window around [currentIndex] (`BW-046`) so queues larger than
         * [maxSize] always preserve the currently playing track and its surrounding neighbors.
         */
        internal fun <T> sliceWindowAroundIndex(
            items: List<T>,
            currentIndex: Int,
            maxSize: Int = MAX_PERSISTED_QUEUE_SIZE,
        ): Pair<List<T>, Int> {
            if (items.isEmpty()) return emptyList<T>() to 0
            val clampedCurrent = currentIndex.coerceIn(0, items.lastIndex)
            val safeMax = maxSize.coerceAtLeast(1)
            if (items.size <= safeMax) return items to clampedCurrent
            val halfBefore = safeMax / 2
            val maxStart = (items.size - safeMax).coerceAtLeast(0)
            val windowStart = (clampedCurrent - halfBefore).coerceIn(0, maxStart)
            val windowEnd = (windowStart + safeMax).coerceAtMost(items.size)
            return items.subList(windowStart, windowEnd) to (clampedCurrent - windowStart)
        }

        /**
         * Pure selection policy for next-track silent pre-resolve (`Batch V6 §6.3`):
         * - Skips single-track queues and `REPEAT_ONE` (`single`) mode.
         * - Skips the tail track in `ORDER_ONCE` mode (`nextIndex(true) == null`).
         * - Wraps around to index `0` at the tail in `LIST_LOOP` / `SHUFFLE`.
         * - Skips local files, already-cached library tracks, and tracks with a valid non-expired
         *   entry in [StreamResolutionRegistry].
         */
        internal fun selectPreResolveCandidate(
            queue: PlaybackQueue,
            isTrackCached: (TrackItem) -> Boolean = { false },
            hasValidResolvedStream: (String) -> Boolean = { StreamResolutionRegistry.getValid(it) != null },
        ): TrackItem? {
            if (queue.items.size <= 1) return null
            if (queue.playMode == PlayMode.REPEAT_ONE) return null
            val nextIdx = queue.nextIndex(isAutoAdvance = true) ?: return null
            if (nextIdx == queue.currentIndex) return null
            val nextTrack = queue.items.getOrNull(nextIdx) ?: return null
            if (nextTrack.id == queue.currentTrack?.id) return null
            if (!nextTrack.localPath.isNullOrBlank()) return null
            if (!nextTrack.isPreview && isTrackCached(nextTrack)) return null
            if (hasValidResolvedStream(nextTrack.id)) return null
            return nextTrack
        }

        /**
         * Ensures a pre-resolved stream carries an explicit expiration timestamp (defaulting to
         * 40 minutes when the upstream resolver omitted `expiresAtEpochSec`).
         */
        internal fun ensurePreResolveTtl(
            stream: ResolvedStream,
            nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        ): ResolvedStream {
            if (stream.isLocalFile || stream.expiresAtEpochSec > 0L) return stream
            return stream.copy(expiresAtEpochSec = nowEpochSec + PRE_RESOLVE_DEFAULT_TTL_SEC)
        }

        /** Rounds lyric offset to nearest 0.1s (`AU-22`), normalizing `-0.0` to `0.0`. */
        internal fun roundOffsetToTenth(value: Double): Double {
            val rounded = (value * 10.0).roundToInt() / 10.0
            return if (rounded == 0.0) 0.0 else rounded
        }
    }
}

private fun trackUri(track: TrackItem): Uri {
    val localPath = track.localPath?.takeIf { it.isNotBlank() }
    return if (localPath != null) {
        if (localPath.startsWith("file://") || localPath.startsWith("content://")) {
            localPath.toUri()
        } else {
            Uri.fromFile(File(localPath))
        }
    } else if (track.isPreview) {
        BiliWaveStreamUri.buildPreviewUri(track.bvid, track.cid)
    } else {
        BiliWaveStreamUri.buildTrackUri(track.id)
    }
}
