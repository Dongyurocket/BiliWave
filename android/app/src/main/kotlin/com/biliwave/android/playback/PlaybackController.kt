package com.biliwave.android.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.PREVIEW_ID_PREFIX
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.playbackLyrics
import com.biliwave.android.core.playbackTitle
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.biliwave_ffi.FfiException
import java.io.File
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
)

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
        appContext.getSharedPreferences(PREFS_PLAYBACK_STATE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_QUEUE_IDS, ids)
            .putString(KEY_LAST_ORIGINAL_QUEUE_IDS, origIds)
            .putInt(KEY_LAST_INDEX, snapshot.currentIndex)
            .putString(KEY_LAST_QUEUE_SOURCE_TYPE, snapshot.sourceType)
            .putString(KEY_LAST_QUEUE_SOURCE_ID, snapshot.sourceId)
            .putString(KEY_LAST_QUEUE_SOURCE_LABEL, snapshot.sourceLabel)
            .putString(KEY_LAST_PLAY_MODE, snapshot.playModeWire)
            .putBoolean(KEY_MODE_OVERRIDE, snapshot.isModeOverride)
            .apply()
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
        )
    }

    companion object {
        private const val MAX_PERSISTED_QUEUE_SIZE = 200
        private const val PREFS_PLAYBACK_STATE = "biliwave_playback_state"
        private const val KEY_LAST_QUEUE_IDS = "last_queue_ids"
        private const val KEY_LAST_ORIGINAL_QUEUE_IDS = "last_original_queue_ids"
        private const val KEY_LAST_INDEX = "last_index"
        private const val KEY_LAST_QUEUE_SOURCE_TYPE = "last_queue_source_type"
        private const val KEY_LAST_QUEUE_SOURCE_ID = "last_queue_source_id"
        private const val KEY_LAST_QUEUE_SOURCE_LABEL = "last_queue_source_label"
        private const val KEY_MODE_OVERRIDE = "is_mode_override"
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
    private val mediaUri: (TrackItem) -> Uri? = ::trackUri,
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

    @Volatile
    private var mediaController: Player? = null
    var isModeOverride: Boolean = false
        private set

    private var pendingSeekUntilNs: Long? = null
    private var replacingCurrent = false
    private var resolving = false
    private var lyricOffsetJob: Job? = null
    private val offsetMutex = Mutex()
    private val pendingOffsets = mutableMapOf<String, Double>()

    @Volatile
    private var connecting: Boolean = false

    private var progressJob: Job? = null
    private var playJob: Job? = null
    private var lyricsJob: Job? = null
    private var recoveryJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var simPlaybackActive: Boolean = false
    private var knownTracksById: Map<String, TrackItem> = emptyMap()
    /** Media3 still reports the legacy preview mediaId after an in-place promotion. */
    private val mediaIdToCanonicalTrackId = mutableMapOf<String, String>()
    private val canonicalTrackIdToMediaId = mutableMapOf<String, String>()
    private var cachedLyricTimesSec: List<Double> = emptyList()

    private val streamResolvedListener = StreamResolutionRegistry.Listener { trackId, stream ->
        scope.launch {
            val current = _state.value.currentTrack ?: return@launch
            val resolvedTrackId = mediaIdToCanonicalTrackId[trackId] ?: trackId
            if (current.id == resolvedTrackId && stream.qualityLabel.isNotBlank()) {
                _state.update { it.copy(qualityLabel = stream.qualityLabel) }
            }
        }
    }

    init {
        StreamResolutionRegistry.addListener(streamResolvedListener)
    }

    private fun PlaybackUiState.clearPlaybackNotice(): PlaybackUiState =
        if (isErrorNotice) this else copy(statusNotice = null)

    private fun acceptsPlayerEvent(): Boolean {
        val track = _state.value.currentTrack ?: return false
        return !simPlaybackActive && !resolving && !replacingCurrent &&
            mediaIdMatchesTrack(mediaController?.currentMediaItem?.mediaId, track.id)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!acceptsPlayerEvent()) return
            _state.update {
                if (isPlaying) it.clearPlaybackNotice().copy(isPlaying = true)
                else it.copy(isPlaying = false)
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
                }
                Player.STATE_ENDED -> {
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
                Player.STATE_IDLE -> _state.update { it.copy(isBuffering = false) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (acceptsPlayerEvent()) handlePlayerError(error)
        }
    }

    internal fun handleMediaItemTransition(rawMediaId: String, reason: Int, random: Random = Random.Default) {
        val mediaId = mediaIdToCanonicalTrackId[rawMediaId] ?: rawMediaId
        val prevTrackId = _state.value.currentTrack?.id

        // AU-01: Track sleep-timer auto-stop so the transition preserves the notice and skips playCount++.
        val automatic = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        val stoppedBySleepTimer = automatic && stopAfterCurrentTrack()
        if (mediaId != prevTrackId) {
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
            activateTrack(syncedQueue, rawMediaId, stoppedBySleepTimer)
        }
    }

    private fun stopAfterCurrentTrack(): Boolean {
        if (_sleepTimerState.value.option != SleepTimerOption.AFTER_CURRENT_TRACK) return false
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

    private fun activateTrack(syncedQueue: PlaybackQueue, rawMediaId: String, stoppedBySleepTimer: Boolean) {
        pendingSeekUntilNs = null
        cachedLyricTimesSec = emptyList()
        val mediaId = syncedQueue.currentTrack?.id ?: return
        recoveryPolicy.reset(mediaId)
        val track = syncedQueue.currentTrack
        val bounds = track?.let { PlaybackQueue.computeTrimBoundsMs(it) } ?: TrimBoundsMs(0L, null)
        val cachedQuality = StreamResolutionRegistry.getValid(mediaId)?.qualityLabel
            ?: StreamResolutionRegistry.getValid(rawMediaId)?.qualityLabel
            ?: track?.quality.orEmpty()
        val estEndMs = track?.let {
            TrimCoordinateMapper.effectiveEndMs(bounds, 0L, it.duration)
        } ?: 0L
        _state.update {
            it.copy(
                queue = syncedQueue,
                lyrics = emptyList(),
                lyricSource = "",
                lyricOffsetSec = track?.lyricOffset ?: 0.0,
                isPlaying = if (stoppedBySleepTimer) false else mediaController?.isPlaying ?: it.isPlaying,
                qualityLabel = cachedQuality,
                statusNotice = if (stoppedBySleepTimer) SLEEP_TIMER_AFTER_TRACK_NOTICE else null,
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
            if (!track.isPreview && !stoppedBySleepTimer) {
                incrementTrackPlayCountAsync(track.id)
            }
            persistLastPlaybackState(syncedQueue)
        }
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
        scope.launch {
            try {
                val token = SessionToken(
                    ctx,
                    ComponentName(ctx, BiliWavePlaybackService::class.java),
                )
                val controller = MediaController.Builder(ctx, token).buildAsync().await()
                attachPlayer(controller)
            } catch (_: Throwable) {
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
        startProgressLoop()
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
        isModeOverride = persisted?.isModeOverride ?: false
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
        isModeOverride = snapshot.isModeOverride
        val activeTrack = restoredQueue.currentTrack
        val bounds = activeTrack?.let { PlaybackQueue.computeTrimBoundsMs(it) } ?: TrimBoundsMs(0L, null)
        val estEndMs = activeTrack?.let {
            TrimCoordinateMapper.effectiveEndMs(bounds, 0L, it.duration)
        } ?: 0L

        simPlaybackActive = false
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
            currentPositionMs = bounds.startMs,
            bufferedPositionMs = bounds.startMs,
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
                controller.replaceMediaItem(idx, mediaItemWithMetadata(controller.getMediaItemAt(idx), track))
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
        knownTracksById = knownTracksById - trackId
        val legacyMediaId = canonicalTrackIdToMediaId.remove(trackId)
        if (legacyMediaId != null) {
            mediaIdToCanonicalTrackId.remove(legacyMediaId)
        }
        val idx = _state.value.queue.items.indexOfFirst { it.id == trackId }
        if (idx >= 0) {
            removeFromQueue(idx)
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
    ) {
        if (tracks.isEmpty()) return
        this.isModeOverride = isModeOverride
        val effectiveMode = playModeOverride ?: _state.value.playMode
        val nextQueue = _state.value.queue.withTracks(
            tracks = tracks,
            startIndex = startIndex,
            source = source,
            playMode = effectiveMode,
            random = random,
        )
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        val track = nextQueue.currentTrack ?: return
        recoveryPolicy.reset(track.id)
        loadAndPlayQueue(nextQueue, track, initialPositionMs = initialPositionMs)
    }

    fun playQueueShuffled(
        tracks: List<TrackItem>,
        source: QueueSource = QueueSource.NONE,
        random: Random = Random.Default,
    ) {
        if (tracks.isEmpty()) return
        isModeOverride = false
        val nextQueue = _state.value.queue.withShuffledTracks(
            tracks = tracks,
            source = source,
            random = random,
        )
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        val track = nextQueue.currentTrack ?: return
        recoveryPolicy.reset(track.id)
        loadAndPlayQueue(nextQueue, track)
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
        return addedCount
    }

    /**
     * Clears the temporary playback queue without touching library tracks or playlists.
     */
    fun clearQueue() {
        resolving = false
        pendingSeekUntilNs = null
        isModeOverride = false
        playJob?.cancel()
        lyricsJob?.cancel()
        recoveryJob?.cancel()
        simPlaybackActive = false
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
        val controller = mediaController
        if (!simPlaybackActive && controller != null && index < controller.mediaItemCount) {
            val targetTrack = currentQueue.items[index]
            recoveryPolicy.reset(targetTrack.id)
            controller.seekTo(index, 0L)
            controller.prepare()
            controller.play()
            return
        }
        val nextQueue = currentQueue.selectIndex(index)
        val track = nextQueue.currentTrack ?: return
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        loadAndPlayQueue(nextQueue, track)
    }

    fun removeFromQueue(index: Int) {
        val currentQueue = _state.value.queue
        if (index !in currentQueue.items.indices) return
        val removingCurrent = index == currentQueue.currentIndex
        val nextQueue = currentQueue.removeAt(index)
        if (nextQueue.isEmpty()) {
            clearQueue()
            return
        }
        val controller = mediaController
        val hasTimeline = !simPlaybackActive && controller != null &&
            controller.mediaItemCount == currentQueue.items.size &&
            mediaIdMatchesTrack(controller.getMediaItemAt(index).mediaId, currentQueue.items[index].id)
        if (!removingCurrent) {
            _state.update { it.copy(queue = nextQueue) }
            if (hasTimeline) controller.removeMediaItem(index)
            persistLastPlaybackState(nextQueue)
            return
        }

        val track = nextQueue.currentTrack ?: return
        val resumePlaying = controller?.isPlaying == true
        playJob?.cancel()
        recoveryJob?.cancel()
        if (!hasTimeline) {
            _state.update { it.copy(queue = nextQueue) }
            recoveryPolicy.reset(track.id)
            loadAndPlayQueue(nextQueue, track)
            return
        }

        // Removing the tail can briefly select index 0 or report ENDED.
        replacingCurrent = true
        try {
            controller.removeMediaItem(index)
            controller.seekTo(nextQueue.currentIndex, 0L)
        } finally {
            replacingCurrent = false
        }
        activateTrack(nextQueue, controller.currentMediaItem?.mediaId ?: track.id, false)
        controller.prepare()
        if (resumePlaying) controller.play()
        _state.update {
            it.copy(isPlaying = controller.isPlaying, isBuffering = controller.playbackState == Player.STATE_BUFFERING)
        }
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
                controller.seekTo(insertPos, 0L)
                controller.prepare()
                controller.play()
                loadLyricsForTrack(track)
            }
            persistLastPlaybackState(nextQueue)
        } else if (wasEmpty || restoreAsCurrent) {
            loadAndPlayQueue(nextQueue, nextQueue.currentTrack ?: track)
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
    }

    fun retryCurrentTrack(forceRefresh: Boolean = true) {
        val current = _state.value
        val track = current.currentTrack ?: return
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
        val offsetSec = _state.value.lyricOffsetSec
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
            _state.update { it.copy(queue = reshuffled, statusNotice = null, isErrorNotice = false) }
            loadAndPlayQueue(reshuffled, track)
            return
        }

        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 1) {
            controller.seekToNext()
            return
        }
        val nextQueue = currentQueue.advanceNext(isAutoAdvance)
        val track = nextQueue.currentTrack ?: return
        _state.update { it.copy(queue = nextQueue, statusNotice = null, isErrorNotice = false) }
        loadAndPlayQueue(nextQueue, track)
    }

    fun skipPrevious() {
        val current = _state.value
        val currentQueue = current.queue
        if (currentQueue.isEmpty()) return
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 0) {
            if (controller.mediaItemCount == 1 ||
                (currentQueue.playMode == PlayMode.ORDER_ONCE && currentQueue.currentIndex <= 0)
            ) {
                seekTo(0L)
                return
            }
            if (controller.mediaItemCount > 1) {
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
        val prevQueue = currentQueue.advancePrevious()
        val prevTrack = prevQueue.currentTrack ?: return
        _state.update { it.copy(queue = prevQueue, statusNotice = null, isErrorNotice = false) }
        loadAndPlayQueue(prevQueue, prevTrack)
    }

    fun cyclePlayMode(random: Random = Random.Default): PlayMode {
        val target = _state.value.playMode.next()
        setPlayMode(target, random)
        return target
    }

    fun setPlayMode(mode: PlayMode, random: Random = Random.Default) {
        isModeOverride = false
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
                val next = SleepTimerState(SleepTimerOption.OFF, 0)
                _sleepTimerState.value = next
                _state.update { it.copy(sleepTimer = next) }
            }
            SleepTimerOption.AFTER_CURRENT_TRACK -> {
                val next = SleepTimerState(SleepTimerOption.AFTER_CURRENT_TRACK, 0)
                _sleepTimerState.value = next
                _state.update { it.copy(sleepTimer = next) }
            }
            else -> {
                val totalSec = (option.durationMinutes ?: 15) * 60
                val initial = SleepTimerState(option, totalSec)
                _sleepTimerState.value = initial
                _state.update { it.copy(sleepTimer = initial) }
                sleepTimerJob = scope.launch {
                    var left = totalSec
                    while (isActive && left > 0) {
                        delay(1_000L)
                        left--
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
                    val updated = try {
                        gateway.patchTrack(id, TrackPatch(lyricOffset = offset))
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (pendingOffsets[id] == offset) {
                        pendingOffsets.remove(id)
                        if (updated != null) onTrackUpdated(updated)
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
        if (doc.source == "custom" && track.lyricOffset != doc.offsetSec) {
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
            val resumeRelativePosMs = mediaController?.currentPosition?.coerceAtLeast(0L)
                ?: run {
                    val bounds = PlaybackQueue.computeTrimBoundsMs(track)
                    TrimCoordinateMapper.absolutePositionToPlayerMs(_progressState.value.currentPositionMs, bounds)
                }
            recoverExpiredStream(
                trackId = track.id,
                httpStatusCode = httpCode,
                isTransientIo = isTransientIo,
                resumeRelativePosMs = resumeRelativePosMs,
                fallbackErrorMessage = error.message ?: error.errorCodeName,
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

    private fun recoverExpiredStream(
        trackId: String,
        httpStatusCode: Int?,
        isTransientIo: Boolean,
        resumeRelativePosMs: Long,
        fallbackErrorMessage: String,
    ): Job {
        recoveryJob?.cancel()
        val decision = recoveryPolicy.evaluate(trackId, httpStatusCode, isTransientIo)
        return scope.launch {
            if (!decision.shouldRetry) {
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        qualityLabel = "",
                        statusNotice = "音频流播放失败：$fallbackErrorMessage",
                        isErrorNotice = true,
                    )
                }
                return@launch
            }

            _state.update {
                it.copy(
                    isBuffering = true,
                    statusNotice = "流地址已过期或波动，正在自动刷新续播（第 ${decision.attemptNumber}/${recoveryPolicy.maxRetriesPerTrack} 次）…",
                    isErrorNotice = false,
                )
            }
            if (decision.delayMs > 0L) {
                delay(decision.delayMs)
            }

            // Clear stale cached URL for both canonical trackId and any promoted legacy preview mediaId (`AU-05`).
            val legacyMediaId = canonicalTrackIdToMediaId[trackId]
            StreamResolutionRegistry.requestForceRefresh(trackId)
            if (legacyMediaId != null) {
                StreamResolutionRegistry.requestForceRefresh(legacyMediaId)
            }
            val preResolveTrack = _state.value.currentTrack
            val refreshed = try {
                if (preResolveTrack != null && preResolveTrack.id == trackId && preResolveTrack.isPreview) {
                    gateway.resolvePreviewAudioStream(
                        bvid = preResolveTrack.bvid,
                        cid = preResolveTrack.cid,
                        forceRefresh = true,
                    )
                } else {
                    gateway.resolveAudioStream(trackId, forceRefresh = true)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                val detail = unwrapErrorDetail(err)
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        qualityLabel = "",
                        statusNotice = "音频流刷新失败：$detail",
                        isErrorNotice = true,
                    )
                }
                return@launch
            }

            StreamResolutionRegistry.put(trackId, refreshed)
            if (legacyMediaId != null) {
                StreamResolutionRegistry.put(legacyMediaId, refreshed)
            }

            val track = _state.value.currentTrack
            if (track == null || track.id != trackId) return@launch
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
                        qualityLabel = refreshed.qualityLabel,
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
                        qualityLabel = refreshed.qualityLabel,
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

    private fun mediaIdMatchesTrack(mediaId: String?, trackId: String): Boolean =
        mediaId != null && (mediaId == trackId ||
            (mediaIdToCanonicalTrackId[mediaId] ?: mediaId) == trackId ||
            canonicalTrackIdToMediaId[trackId] == mediaId)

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
    ) {
        playJob?.cancel()
        recoveryJob?.cancel()
        val targetTrackId = queue.currentTrack?.id ?: return
        resolving = true
        pendingSeekUntilNs = null
        if (!simPlaybackActive) mediaController?.pause()
        simPlaybackActive = false
        cachedLyricTimesSec = emptyList()
        val bounds = PlaybackQueue.computeTrimBoundsMs(activeTrack)
        val fallbackEndMs = TrimCoordinateMapper.effectiveEndMs(bounds, 0L, activeTrack.duration)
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
        _state.update {
            it.copy(
                isBuffering = true,
                isPlaying = false,
                lyrics = emptyList(),
                lyricSource = "",
                lyricOffsetSec = pendingOffsets[activeTrack.id] ?: activeTrack.lyricOffset ?: 0.0,
                qualityLabel = activeTrack.quality.orEmpty(),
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
        loadLyricsForTrack(activeTrack)

        // Wait briefly if MediaController is still connecting on cold start.
        playJob = scope.launch {
            var controller = mediaController
            if (controller == null && connectServiceOnDemand) {
                connect()
                repeat(20) {
                    if (mediaController != null) return@repeat
                    delay(100L)
                }
                controller = mediaController
            }

            // Check if the active track is already cached locally on disk (offline-ready fast path)
            val isLocalOrCached = !activeTrack.isPreview &&
                (!activeTrack.localPath.isNullOrBlank() ||
                    (!forceRefresh && mediaCacheManager?.isTrackCached(activeTrack) == true))

            var resolvedActive: ResolvedStream? = null
            if (!isLocalOrCached || controller == null) {
                resolvedActive = try {
                    if (activeTrack.isPreview) {
                        gateway.resolvePreviewAudioStream(
                            bvid = activeTrack.bvid,
                            cid = activeTrack.cid,
                            forceRefresh = forceRefresh,
                        )
                    } else {
                        gateway.resolveAudioStream(activeTrack.id, forceRefresh = forceRefresh)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (err: Throwable) {
                    if (!isActive) return@launch
                    mediaController?.pause()
                    resolving = false
                    val detail = unwrapErrorDetail(err)
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            qualityLabel = "",
                            statusNotice = "音频流解析失败：$detail",
                            isErrorNotice = true,
                        )
                    }
                    return@launch
                }
                StreamResolutionRegistry.put(activeTrack.id, resolvedActive)
            }

            if (!isActive) return@launch
            resolving = false
            if (!mediaIdMatchesTrack(targetTrackId, _state.value.currentTrack?.id ?: return@launch)) return@launch
            val liveQueue = _state.value.queue

            if (controller == null || (resolvedActive != null && resolvedActive.url.isBlank())) {
                simPlaybackActive = true
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = true,
                        qualityLabel = resolvedActive?.qualityLabel ?: activeTrack.quality.orEmpty(),
                        statusNotice = "音频服务未连接，已切换预览模式",
                        isErrorNotice = false,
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
            controller.play()
            _state.update { it.clearPlaybackNotice().copy(isPlaying = true, isBuffering = false) }

            val effectiveQuality = resolvedActive?.qualityLabel
                ?: activeTrack.quality?.takeIf { it.isNotBlank() }
                ?: if (isLocalOrCached) "已缓存" else ""
            _state.update { it.copy(qualityLabel = effectiveQuality, isErrorNotice = false) }
            persistLastPlaybackState(liveQueue)
            if (!activeTrack.isPreview) {
                incrementTrackPlayCountAsync(activeTrack.id)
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
                    setArtworkUri(Uri.parse(normalizedCover))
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
     * Exposed internal helper for JVM tests verifying A-11 high-frequency progress updates
     * emit ONLY on [progressState] without touching [state].
     */
    internal fun publishProgressForTest(
        positionMs: Long,
        bufferedPositionMs: Long = positionMs,
        durationMs: Long = _progressState.value.durationMs,
    ) {
        val offsetSec = _state.value.lyricOffsetSec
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

    internal fun startProgressLoop() {
        if (progressJob != null) return
        progressJob = scope.launch {
            while (isActive) {
                val st = _state.value
                val track = st.currentTrack
                if (track != null && st.isPlaying) {
                    val bounds = PlaybackQueue.computeTrimBoundsMs(track)
                    if (!simPlaybackActive && mediaController != null) {
                        val ctrl = mediaController!!
                        if (!acceptsPlayerEvent() || pendingSeekUntilNs?.let { nanoTime() < it } == true) {
                            delay(PROGRESS_POLL_INTERVAL_MS)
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
                        val nextAbsMs = (currentProgress.currentPositionMs + PROGRESS_POLL_INTERVAL_MS)
                            .coerceAtMost(currentProgress.durationMs.coerceAtLeast(1L))
                        if (PlaybackQueue.hasReachedTrimEnd(track, nextAbsMs, currentProgress.durationMs) ||
                            (currentProgress.durationMs > 0L && nextAbsMs >= currentProgress.durationMs)
                        ) {
                            if (!stopAfterCurrentTrack()) skipNext(isAutoAdvance = true)
                        } else {
                            val lyricIdx = PlaybackQueue.activeLyricIndex(
                                cachedLyricTimesSec,
                                nextAbsMs,
                                st.lyricOffsetSec,
                            )
                            _progressState.update { current ->
                                current.copy(
                                    currentPositionMs = nextAbsMs,
                                    bufferedPositionMs = current.durationMs,
                                    activeLyricIndex = lyricIdx,
                                )
                            }
                        }
                    }
                }
                delay(PROGRESS_POLL_INTERVAL_MS)
            }
        }
    }

    private fun persistLastPlaybackState(queue: PlaybackQueue) {
        val storage = stateStorage ?: return
        val formalItems = queue.items.filterNot { it.isPreview }.take(200)
        if (formalItems.isEmpty()) {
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
        val formalIds = formalItems.map { it.id }
        val formalOriginalIds = queue.originalItems
            .ifEmpty { queue.items }
            .filterNot { it.isPreview }
            .take(200)
            .map { it.id }
        val current = queue.currentTrack
        val currentFormalIndex = if (current != null && !current.isPreview) {
            formalIds.indexOf(current.id).takeIf { it >= 0 }
        } else {
            null
        } ?: queue.items
            .take(queue.currentIndex.coerceAtLeast(0))
            .count { !it.isPreview }
            .coerceIn(0, formalIds.lastIndex)
        val snapshot = PersistedPlaybackSnapshot(
            queueIds = formalIds,
            originalQueueIds = formalOriginalIds,
            currentIndex = currentFormalIndex,
            sourceType = queue.source.type.wireValue,
            sourceId = queue.source.id,
            sourceLabel = queue.source.label,
            playModeWire = queue.playMode.wireValue,
            isModeOverride = isModeOverride,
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
        is FfiException.Core -> err.detail
        else -> err.message?.removePrefix("detail=")
    }?.ifBlank { "未知错误" } ?: "未知错误"

    fun release() {
        StreamResolutionRegistry.removeListener(streamResolvedListener)
        progressJob?.cancel()
        progressJob = null
        playJob?.cancel()
        lyricsJob?.cancel()
        recoveryJob?.cancel()
        sleepTimerJob?.cancel()
        mediaController?.removeListener(playerListener)
        mediaController?.release()
        mediaController = null
        scope.cancel()
    }

    companion object {
        private const val PROGRESS_POLL_INTERVAL_MS = 500L
        const val ORDER_ONCE_FINISHED_NOTICE = "当前列表已播放完毕"
        const val SLEEP_TIMER_AFTER_TRACK_NOTICE = "定时关闭：本首播放完毕，已自动暂停"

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
            Uri.parse(localPath)
        } else {
            Uri.fromFile(File(localPath))
        }
    } else if (track.isPreview) {
        BiliWaveStreamUri.buildPreviewUri(track.bvid, track.cid)
    } else {
        BiliWaveStreamUri.buildTrackUri(track.id)
    }
}
