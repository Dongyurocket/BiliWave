package com.biliwave.android.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.biliwave.android.BiliWaveApplication
import com.biliwave.android.MainActivity
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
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
    private var bitmapExecutor: ListeningExecutorService? = null

    override fun onCreate() {
        super.onCreate()

        val app = application as BiliWaveApplication
        app.startInitializationAsync()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val dataSourceFactory = BiliHttpDataSourceFactory(
            context = this,
            gatewayProvider = {
                app.ensureCoreReadyBlocking()
                app.gateway
            },
            cacheManager = app.mediaCacheManager,
        )
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().apply {
                repeatMode = Player.REPEAT_MODE_ALL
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

        // A-06: Anti-hotlink BitmapLoader so lockscreen & notification media cards load *.hdslb.com covers.
        val executor = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))
        bitmapExecutor = executor
        val artworkBitmapLoader = CacheBitmapLoader(
            DataSourceBitmapLoader(
                executor,
                BiliImageHeaders.createArtworkDataSourceFactory(this),
            ),
        )

        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionActivityIntent)
            .setBitmapLoader(artworkBitmapLoader)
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
        bitmapExecutor?.shutdown()
        bitmapExecutor = null
        super.onDestroy()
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
}
