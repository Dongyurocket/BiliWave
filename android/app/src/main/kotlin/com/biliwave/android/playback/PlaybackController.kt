package com.biliwave.android.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * UI-facing playback state shared by MiniPlayer and Fullscreen Now-Playing sheet.
 */
data class PlaybackUiState(
    val queue: PlaybackQueue = PlaybackQueue(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val qualityLabel: String = "",
    val lyrics: List<LyricLineItem> = emptyList(),
    val lyricOffsetSec: Double = 0.0,
    val activeLyricIndex: Int = -1,
    val statusNotice: String? = null,
) {
    val currentTrack: TrackItem?
        get() = queue.currentTrack

    val playMode: PlayMode
        get() = queue.playMode
}

/**
 * Connects Compose UI to [BiliWavePlaybackService] via Media3 [MediaController].
 *
 * Pushes playable queue items directly to the service's ExoPlayer timeline and syncs
 * `repeatMode` / `shuffleModeEnabled` so lockscreen notifications and Bluetooth AVRCP
 * Next/Prev + auto-advance work cleanly even when the Activity is backgrounded.
 */
class PlaybackController(
    context: Context,
    private val gateway: BiliWaveCoreGateway,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var mediaController: MediaController? = null
    private var progressJob: Job? = null
    private var simPlaybackActive: Boolean = false

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!simPlaybackActive) {
                _state.update { it.copy(isPlaying = isPlaying) }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val mediaId = mediaItem?.mediaId ?: return
            if (mediaId != _state.value.currentTrack?.id) {
                val syncedQueue = _state.value.queue.selectTrackById(mediaId)
                _state.update { it.copy(queue = syncedQueue, positionMs = 0L) }
                syncedQueue.currentTrack?.let { loadLyricsForTrack(it) }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> _state.update { it.copy(isBuffering = true) }
                Player.STATE_READY -> {
                    val dur = mediaController?.duration?.takeIf { it > 0L }
                        ?: ((_state.value.currentTrack?.duration ?: 0L) * 1000L)
                    _state.update { it.copy(isBuffering = false, durationMs = dur) }
                }
                Player.STATE_ENDED -> {
                    _state.update { it.copy(isBuffering = false, isPlaying = false) }
                    if (_state.value.queue.items.size > 1 && mediaController?.mediaItemCount == 1) {
                        skipNext(isAutoAdvance = true)
                    }
                }
                Player.STATE_IDLE -> _state.update { it.copy(isBuffering = false) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    statusNotice = "音频流播放失败：${error.message ?: error.errorCodeName}",
                )
            }
        }
    }

    fun connect() {
        if (mediaController != null) return
        scope.launch {
            runCatching {
                val token = SessionToken(
                    appContext,
                    ComponentName(appContext, BiliWavePlaybackService::class.java),
                )
                val controller = MediaController.Builder(appContext, token).buildAsync().await()
                controller.addListener(playerListener)
                applyPlayModeToController(controller, _state.value.playMode)
                mediaController = controller
                startProgressLoop()
            }.onFailure {
                startProgressLoop()
            }
        }
    }

    fun playQueue(tracks: List<TrackItem>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val nextQueue = _state.value.queue.withTracks(tracks, startIndex)
        _state.update { it.copy(queue = nextQueue, statusNotice = null) }
        val track = nextQueue.currentTrack ?: return
        loadAndPlayQueue(nextQueue, track)
    }

    fun playTrack(track: TrackItem, allTracks: List<TrackItem>) {
        val list = if (allTracks.any { it.id == track.id }) allTracks else listOf(track) + allTracks
        val idx = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        playQueue(list, idx)
    }

    fun togglePlayPause() {
        val current = _state.value
        val track = current.currentTrack ?: return
        if (simPlaybackActive) {
            _state.update { it.copy(isPlaying = !it.isPlaying) }
            return
        }
        val controller = mediaController
        if (controller != null && controller.mediaItemCount > 0) {
            if (controller.isPlaying) controller.pause() else controller.play()
        } else {
            loadAndPlayQueue(current.queue, track)
        }
    }

    fun seekTo(positionMs: Long) {
        val track = _state.value.currentTrack ?: return
        val bounds = PlaybackQueue.computeTrimBoundsMs(track, _state.value.durationMs)
        val maxPos = bounds.endMs ?: _state.value.durationMs.coerceAtLeast(1L)
        val clamped = positionMs.coerceIn(bounds.startMs, maxPos.coerceAtLeast(bounds.startMs))
        if (!simPlaybackActive) {
            mediaController?.seekTo(clamped)
        }
        _state.update { st ->
            st.copy(
                positionMs = clamped,
                activeLyricIndex = PlaybackQueue.activeLyricIndex(
                    st.lyrics.map { it.timeSec },
                    clamped,
                    st.lyricOffsetSec,
                ),
            )
        }
    }

    fun skipNext(isAutoAdvance: Boolean = false) {
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 1) {
            controller.seekToNext()
            return
        }
        val nextQueue = _state.value.queue.advanceNext(isAutoAdvance)
        val track = nextQueue.currentTrack ?: return
        _state.update { it.copy(queue = nextQueue) }
        loadAndPlayQueue(nextQueue, track)
    }

    fun skipPrevious() {
        val controller = mediaController
        if (!simPlaybackActive && controller != null && controller.mediaItemCount > 1) {
            controller.seekToPrevious()
            return
        }
        val current = _state.value
        val track = current.currentTrack ?: return
        val bounds = PlaybackQueue.computeTrimBoundsMs(track, current.durationMs)
        if (current.positionMs > bounds.startMs + 3_000L) {
            seekTo(bounds.startMs)
            return
        }
        val prevQueue = current.queue.advancePrevious()
        val prevTrack = prevQueue.currentTrack ?: return
        _state.update { it.copy(queue = prevQueue) }
        loadAndPlayQueue(prevQueue, prevTrack)
    }

    fun cyclePlayMode(): PlayMode {
        val nextQueue = _state.value.queue.nextPlayMode()
        _state.update { it.copy(queue = nextQueue) }
        mediaController?.let { applyPlayModeToController(it, nextQueue.playMode) }
        return nextQueue.playMode
    }

    fun setPlayMode(mode: PlayMode) {
        _state.update { it.copy(queue = it.queue.copy(playMode = mode)) }
        mediaController?.let { applyPlayModeToController(it, mode) }
    }

    fun adjustLyricOffset(deltaSec: Double) {
        val track = _state.value.currentTrack ?: return
        val nextOffset = ((_state.value.lyricOffsetSec + deltaSec) * 10.0).toInt() / 10.0
        _state.update { st ->
            st.copy(
                lyricOffsetSec = nextOffset,
                activeLyricIndex = PlaybackQueue.activeLyricIndex(
                    st.lyrics.map { it.timeSec },
                    st.positionMs,
                    nextOffset,
                ),
            )
        }
        scope.launch {
            runCatching {
                gateway.patchTrack(track.id, TrackPatch(lyricOffset = nextOffset))
            }
        }
    }

    fun resetLyricOffset() {
        val delta = -_state.value.lyricOffsetSec
        if (delta != 0.0) adjustLyricOffset(delta)
    }

    private fun applyPlayModeToController(controller: MediaController, mode: PlayMode) {
        when (mode) {
            PlayMode.SEQUENCE -> {
                controller.shuffleModeEnabled = false
                controller.repeatMode = Player.REPEAT_MODE_ALL
            }
            PlayMode.REPEAT_ONE -> {
                controller.shuffleModeEnabled = false
                controller.repeatMode = Player.REPEAT_MODE_ONE
            }
            PlayMode.SHUFFLE -> {
                controller.shuffleModeEnabled = true
                controller.repeatMode = Player.REPEAT_MODE_ALL
            }
        }
    }

    private fun loadLyricsForTrack(track: TrackItem) {
        scope.launch {
            val lyricDoc = runCatching { gateway.getLyrics(track.id) }.getOrNull()
            val lines = lyricDoc?.lines.orEmpty()
            val offset = lyricDoc?.offsetSec ?: track.lyricOffset ?: 0.0
            _state.update { st ->
                st.copy(
                    lyrics = lines,
                    lyricOffsetSec = offset,
                    activeLyricIndex = PlaybackQueue.activeLyricIndex(
                        lines.map { line -> line.timeSec },
                        st.positionMs,
                        offset,
                    ),
                )
            }
        }
    }

    private fun loadAndPlayQueue(queue: PlaybackQueue, activeTrack: TrackItem) {
        scope.launch {
            val bounds = PlaybackQueue.computeTrimBoundsMs(activeTrack)
            val fallbackDurationMs = (activeTrack.duration.coerceAtLeast(1L)) * 1000L
            _state.update {
                it.copy(
                    isBuffering = true,
                    positionMs = bounds.startMs,
                    durationMs = fallbackDurationMs,
                    qualityLabel = activeTrack.quality ?: "Hi-Res",
                    statusNotice = null,
                )
            }
            loadLyricsForTrack(activeTrack)

            // Wait briefly if MediaController is still connecting on cold start.
            var controller = mediaController
            if (controller == null) {
                connect()
                repeat(20) {
                    if (mediaController != null) return@repeat
                    delay(100L)
                }
                controller = mediaController
            }

            val resolvedActive = runCatching { gateway.resolveAudioStream(activeTrack.id) }.getOrElse { err ->
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        statusNotice = "音频流解析失败：${err.message}",
                    )
                }
                return@launch
            }

            if (resolvedActive.headers.isNotEmpty()) {
                StreamHeaderRegistry.register(resolvedActive.url, resolvedActive.headers)
            }

            if (controller == null || resolvedActive.url.isBlank()) {
                simPlaybackActive = true
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = true,
                        qualityLabel = resolvedActive.qualityLabel,
                        statusNotice = "音频服务未连接，已切换预览模式",
                    )
                }
                return@launch
            }

            // Build service-level MediaItem timeline for all immediately resolvable tracks in queue
            // (local files + active resolved track) so lockscreen Next/Prev works natively in Service.
            val mediaItems = mutableListOf<MediaItem>()
            var activeMediaIndex = 0
            for (item in queue.items) {
                if (item.id == activeTrack.id) {
                    activeMediaIndex = mediaItems.size
                    mediaItems += buildMediaItem(item, resolvedActive.url)
                } else if (!item.localPath.isNullOrBlank()) {
                    val uri = if (item.localPath.startsWith("file://")) item.localPath else "file://${item.localPath}"
                    mediaItems += buildMediaItem(item, uri)
                }
            }
            if (mediaItems.isEmpty()) {
                mediaItems += buildMediaItem(activeTrack, resolvedActive.url)
                activeMediaIndex = 0
            }

            simPlaybackActive = false
            applyPlayModeToController(controller, queue.playMode)
            controller.setMediaItems(mediaItems, activeMediaIndex, bounds.startMs)
            controller.prepare()
            controller.play()

            _state.update { it.copy(qualityLabel = resolvedActive.qualityLabel) }
            runCatching { gateway.patchTrack(activeTrack.id, TrackPatch(incrementPlayCount = true)) }
        }
    }

    private fun buildMediaItem(track: TrackItem, url: String): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .apply {
                if (track.cover.isNotBlank()) {
                    setArtworkUri(Uri.parse(track.cover))
                }
            }
            .build()

        val bounds = PlaybackQueue.computeTrimBoundsMs(track)
        val builder = MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(Uri.parse(url))
            .setMediaMetadata(metadata)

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

    private fun startProgressLoop() {
        if (progressJob != null) return
        progressJob = scope.launch {
            while (isActive) {
                val st = _state.value
                val track = st.currentTrack
                if (track != null && st.isPlaying) {
                    val posMs = if (!simPlaybackActive && mediaController != null) {
                        mediaController!!.currentPosition.coerceAtLeast(0L)
                    } else {
                        (st.positionMs + 250L).coerceAtMost(st.durationMs.coerceAtLeast(1L))
                    }

                    val durMs = if (!simPlaybackActive && mediaController != null && mediaController!!.duration > 0L) {
                        mediaController!!.duration
                    } else {
                        st.durationMs
                    }

                    if (PlaybackQueue.hasReachedTrimEnd(track, posMs, durMs) ||
                        (simPlaybackActive && durMs > 0L && posMs >= durMs)
                    ) {
                        skipNext(isAutoAdvance = true)
                    } else {
                        _state.update { current ->
                            current.copy(
                                positionMs = posMs,
                                durationMs = durMs,
                                activeLyricIndex = PlaybackQueue.activeLyricIndex(
                                    current.lyrics.map { it.timeSec },
                                    posMs,
                                    current.lyricOffsetSec,
                                ),
                            )
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    fun release() {
        progressJob?.cancel()
        progressJob = null
        mediaController?.removeListener(playerListener)
        mediaController?.release()
        mediaController = null
        scope.cancel()
    }
}
