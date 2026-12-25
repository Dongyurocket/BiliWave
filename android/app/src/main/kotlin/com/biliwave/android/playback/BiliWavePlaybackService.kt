package com.biliwave.android.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import coil.Coil
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.biliwave.android.BiliWaveApplication
import com.biliwave.android.CoreInitState
import com.biliwave.android.MainActivity
import com.biliwave.android.core.LibraryCollectionGrouper
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Native AndroidX Media3 Foreground Playback Service.
 *
 * Guarantees continuous lockscreen audio playback across full online + local queues,
 * system media notification controls, Bluetooth AVRCP media button handling (Play/Pause/Next/Prev
 * even when UI Activity is backgrounded or swiped away), AudioFocus pause/resume, automatic pause
 * on unplug, and real Media3 `SimpleCache` stream-through caching (DEC-03 Plan A).
 */
@OptIn(UnstableApi::class)
class BiliWavePlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private var dataSourceFactory: BiliHttpDataSourceFactory? = null
    private var bitmapExecutor: ListeningExecutorService? = null
    private var coilBitmapLoader: CoilMediaBitmapLoader? = null
    private var resumptionExecutor: ListeningExecutorService? = null

    override fun onCreate() {
        super.onCreate()

        val app = application as BiliWaveApplication
        app.startInitializationAsync()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val factory = BiliHttpDataSourceFactory(
            context = this,
            gatewayProvider = {
                app.ensureCoreReadyBlocking()
                app.gateway
            },
            cacheManager = app.mediaCacheManager,
        )
        dataSourceFactory = factory
        val mediaSourceFactory = DefaultMediaSourceFactory(factory)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(createAudioLoadControl())
            .setAudioAttributes(audioAttributes, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().apply {
                repeatMode = Player.REPEAT_MODE_ALL
                // BW-009: auto-disarm pauseAtEndOfMediaItems once Media3 pauses at end of item,
                // guaranteeing subsequent tracks never remain permanently stuck pausing at track end.
                addListener(object : Player.Listener {
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (!playWhenReady &&
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                            pauseAtEndOfMediaItems
                        ) {
                            pauseAtEndOfMediaItems = false
                        }
                    }
                })
            }
        exoPlayer = player

        // ForwardingPlayer exposes Next/Previous queue commands to lockscreen notifications
        // and Bluetooth AVRCP whenever the queue has items, and handles explicit Next/Prev
        // cleanly even while in REPEAT_MODE_ONE.
        val sessionPlayer = QueueAwareForwardingPlayer(player)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // Batch V6: Reuse Coil RAM + disk cache (and WebP bucket downsampling) for lockscreen &
        // notification artwork instead of re-downloading full-size covers via raw DataSourceBitmapLoader.
        val executor = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))
        bitmapExecutor = executor
        val coilLoader = CoilMediaBitmapLoader(this, executor)
        coilBitmapLoader = coilLoader
        val artworkBitmapLoader = CacheBitmapLoader(coilLoader)

        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionActivityIntent)
            .setBitmapLoader(artworkBitmapLoader)
            .setCallback(PlaybackResumptionCallback())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = exoPlayer
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        exoPlayer?.release()
        exoPlayer = null
        dataSourceFactory?.release()
        dataSourceFactory = null
        coilBitmapLoader?.release()
        coilBitmapLoader = null
        bitmapExecutor?.shutdown()
        bitmapExecutor = null
        resumptionExecutor?.shutdown()
        resumptionExecutor = null
        super.onDestroy()
    }

    /**
     * `L-07`: cold wake from Bluetooth/system media UI.
     *
     * Without this override a cold process starts the Service with an empty player, so the
     * lockscreen "play" command does nothing forever. Returning the persisted queue (plus the
     * collection/episode resume position) lets MediaSession set up and prepare the player, while
     * the executor keeps the Rust-core cold init off the binder/main thread.
     */
    private inner class PlaybackResumptionCallback : MediaSession.Callback {
        override fun onConnect(
            mediaSession: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                .buildUpon()
                .add(BiliWaveSessionCommands.SET_PAUSE_AT_END)
                .build()
            return MediaSession.ConnectionResult.accept(
                sessionCommands,
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )
        }

        override fun onCustomCommand(
            mediaSession: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: android.os.Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == BiliWaveSessionCommands.ACTION_SET_PAUSE_AT_END) {
                exoPlayer?.setPauseAtEndOfMediaItems(
                    args.getBoolean(BiliWaveSessionCommands.KEY_ENABLED, false),
                )
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(mediaSession, controllerInfo, customCommand, args)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val app = application as BiliWaveApplication
            val executor = resumptionExecutor ?: MoreExecutors.listeningDecorator(
                Executors.newSingleThreadExecutor(),
            ).also { resumptionExecutor = it }
            return submitPlaybackResumption(executor) {
                app.ensureCoreReadyBlocking()
                if (app.initState.value !is CoreInitState.Ready) return@submitPlaybackResumption null
                // BW-040: load fresh library tracks rather than any stale cold-start snapshot.
                val tracks = runCatching { runBlocking { app.gateway.loadLibrary() }.tracks }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return@submitPlaybackResumption null
                val progressStore = app.collectionProgressStore
                progressStore.ensureLoaded()
                app.playbackController.buildResumptionMediaItems(tracks) { track ->
                    val collectionKey = LibraryCollectionGrouper.groupKeyForTrack(track)
                    val progress = collectionKey?.let { progressStore.getProgress(it) }
                        ?: progressStore.getProgress("track:${track.id}")
                    if (progress != null && progress.lastTrackId == track.id && !progress.completed) {
                        progress.lastPositionMs
                    } else {
                        0L
                    }
                }
            }
        }
    }

    internal class QueueAwareForwardingPlayer(
        player: Player,
    ) : ForwardingPlayer(player) {

        private fun canSkipToNextItem(): Boolean {
            if (mediaItemCount <= 0) return false
            return if (repeatMode == Player.REPEAT_MODE_OFF) {
                hasNextMediaItem()
            } else {
                mediaItemCount > 1
            }
        }

        override fun getAvailableCommands(): Player.Commands {
            val base = super.getAvailableCommands()
            if (mediaItemCount <= 0) return base
            val builder = base.buildUpon()
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
            if (repeatMode != Player.REPEAT_MODE_OFF || hasPreviousMediaItem()) {
                builder.add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            } else {
                builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            }
            if (canSkipToNextItem()) {
                builder
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            } else {
                builder
                    .remove(Player.COMMAND_SEEK_TO_NEXT)
                    .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
            return builder.build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            return when (command) {
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                -> canSkipToNextItem()

                Player.COMMAND_SEEK_TO_PREVIOUS -> mediaItemCount > 0

                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                    mediaItemCount > 0 && (repeatMode != Player.REPEAT_MODE_OFF || hasPreviousMediaItem())

                else -> super.isCommandAvailable(command)
            }
        }

        override fun seekToNext() {
            seekToNextMediaItem()
        }

        override fun seekToNextMediaItem() {
            if (mediaItemCount <= 0) return
            // AU-03: In ORDER_ONCE (`REPEAT_MODE_OFF`), Next on the last track must NOT wrap around.
            if (repeatMode == Player.REPEAT_MODE_OFF) {
                if (hasNextMediaItem()) {
                    super.seekToNextMediaItem()
                }
                return
            }
            if (repeatMode == Player.REPEAT_MODE_ONE && mediaItemCount > 1) {
                val nextIndex = (currentMediaItemIndex + 1) % mediaItemCount
                seekTo(nextIndex, 0L)
                return
            }
            if (hasNextMediaItem()) {
                super.seekToNextMediaItem()
            } else if (mediaItemCount > 1) {
                seekTo(0, 0L)
            } else {
                seekTo(0L)
            }
        }

        override fun seekToPrevious() {
            if (mediaItemCount <= 0) return
            if (currentPosition > 3_000L) {
                seekTo(0L)
                return
            }
            seekToPreviousMediaItem()
        }

        override fun seekToPreviousMediaItem() {
            if (mediaItemCount <= 0) return
            // AU-03: In ORDER_ONCE (`REPEAT_MODE_OFF`), Prev on index 0 restarts track at 0L without wrapping.
            if (repeatMode == Player.REPEAT_MODE_OFF) {
                if (hasPreviousMediaItem()) {
                    super.seekToPreviousMediaItem()
                } else {
                    seekTo(0L)
                }
                return
            }
            if (repeatMode == Player.REPEAT_MODE_ONE && mediaItemCount > 1) {
                val prevIndex = if (currentMediaItemIndex - 1 < 0) mediaItemCount - 1 else currentMediaItemIndex - 1
                seekTo(prevIndex, 0L)
                return
            }
            if (hasPreviousMediaItem()) {
                super.seekToPreviousMediaItem()
            } else if (mediaItemCount > 1) {
                seekTo(mediaItemCount - 1, 0L)
            } else {
                seekTo(0L)
            }
        }
    }

    /**
     * Media3 [BitmapLoader] backed by the app-wide Coil [coil.ImageLoader] (`Batch V6 §6.2`).
     *
     * Reuses Coil's RAM and disk cache (including Bilibili BFS WebP bucket downsampling at 512px
     * and anti-hotlink headers) so track switches update lockscreen & notification artwork without
     * re-downloading full-resolution covers, while keeping software `BitmapFactory` decoding for
     * embedded metadata bytes.
     */
    internal class CoilMediaBitmapLoader(
        context: Context,
        private val decodeExecutor: ListeningExecutorService =
            MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor()),
    ) : BitmapLoader {

        private val appContext = context.applicationContext
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        override fun supportsMimeType(mimeType: String): Boolean =
            Util.isBitmapFactorySupportedMimeType(mimeType)

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
            return decodeExecutor.submit(Callable {
                BitmapFactory.decodeByteArray(data, 0, data.size)
                    ?: throw IOException("无法解码锁屏嵌入式封面")
            })
        }

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            return scope.future {
                val requestData = resolveArtworkRequestData(uri)
                val request = ImageRequest.Builder(appContext)
                    .data(requestData)
                    .size(LOCKSCREEN_ARTWORK_SIZE_PX)
                    .allowHardware(false)
                    .build()
                when (val result = Coil.imageLoader(appContext).execute(request)) {
                    is SuccessResult -> extractSoftwareBitmap(result.drawable)
                    is ErrorResult -> throw IOException("锁屏封面加载失败：$uri", result.throwable)
                }
            }
        }

        fun release() {
            scope.cancel()
        }

        companion object {
            const val LOCKSCREEN_ARTWORK_SIZE_PX = 512

            internal fun normalizeLockscreenArtworkUrl(rawUri: String): String {
                return BiliImageHeaders.normalizeImageUrl(
                    raw = rawUri,
                    widthPx = LOCKSCREEN_ARTWORK_SIZE_PX,
                    heightPx = LOCKSCREEN_ARTWORK_SIZE_PX,
                ) ?: rawUri
            }

            internal fun resolveArtworkRequestData(uri: Uri): Any {
                val scheme = uri.scheme?.lowercase()
                val raw = uri.toString()
                return if (scheme == "http" || scheme == "https" || raw.startsWith("//")) {
                    normalizeLockscreenArtworkUrl(raw)
                } else {
                    uri
                }
            }

            private fun extractSoftwareBitmap(drawable: Drawable): Bitmap {
                val existing = (drawable as? BitmapDrawable)?.bitmap
                if (existing != null && !existing.isRecycled) {
                    return existing
                }
                val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: LOCKSCREEN_ARTWORK_SIZE_PX
                val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: LOCKSCREEN_ARTWORK_SIZE_PX
                return drawable.toBitmap(
                    width = width.coerceAtMost(LOCKSCREEN_ARTWORK_SIZE_PX),
                    height = height.coerceAtMost(LOCKSCREEN_ARTWORK_SIZE_PX),
                    config = Bitmap.Config.ARGB_8888,
                )
            }
        }
    }

    companion object {
        // Batch V6 §6.3: audio-tuned LoadControl cuts initial playback buffer threshold from
        // ExoPlayer's video default (2500ms / 5000ms) down to 600ms / 1500ms for faster TTFA.
        internal const val AUDIO_MIN_BUFFER_MS = 15_000
        internal const val AUDIO_MAX_BUFFER_MS = 45_000
        internal const val AUDIO_BUFFER_FOR_PLAYBACK_MS = 600
        internal const val AUDIO_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_500

        internal fun createAudioLoadControl(): DefaultLoadControl =
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    AUDIO_MIN_BUFFER_MS,
                    AUDIO_MAX_BUFFER_MS,
                    AUDIO_BUFFER_FOR_PLAYBACK_MS,
                    AUDIO_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                )
                .build()

        /**
         * Submits a Media3 playback-resumption lookup and fails the returned [ListenableFuture]
         * with [UnsupportedOperationException] whenever nothing can be resumed (`BW-040`),
         * avoiding unsafe `null` casts into `MediaItemsWithStartPosition`.
         */
        internal fun submitPlaybackResumption(
            executor: ListeningExecutorService,
            loader: () -> MediaSession.MediaItemsWithStartPosition?,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            executor.submit(Callable {
                loader() ?: throw UnsupportedOperationException("暂无可恢复的播放队列")
            })
    }
}
