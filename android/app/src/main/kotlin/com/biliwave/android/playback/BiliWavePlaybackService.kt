package com.biliwave.android.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.biliwave.android.MainActivity

/**
 * Native AndroidX Media3 Foreground Playback Service.
 *
 * Guarantees continuous lockscreen audio playback, system media notification controls,
 * Bluetooth AVRCP media button handling (Play/Pause/Next/Prev even when UI Activity is
 * backgrounded or swiped away), AudioFocus pause/resume, and automatic pause on unplug.
 */
@OptIn(UnstableApi::class)
class BiliWavePlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null

    override fun onCreate() {
        super.onCreate()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val dataSourceFactory = BiliHttpDataSourceFactory(this)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().apply {
                // Default to playlist looping so lockscreen/AVRCP Next & auto-advance stay alive.
                repeatMode = Player.REPEAT_MODE_ALL
            }
        exoPlayer = player

        // ForwardingPlayer keeps Next/Previous queue commands advertised & functional
        // on lockscreen notifications and Bluetooth AVRCP even when Activity is absent.
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun seekToNext() {
                if (hasNextMediaItem()) {
                    super.seekToNext()
                } else if (mediaItemCount > 0) {
                    seekTo(0, C.TIME_UNSET)
                }
            }

            override fun seekToPrevious() {
                if (currentPosition > 3_000L) {
                    seekTo(0L)
                } else if (hasPreviousMediaItem()) {
                    super.seekToPrevious()
                } else if (mediaItemCount > 0) {
                    seekTo(mediaItemCount - 1, C.TIME_UNSET)
                }
            }
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionActivityIntent)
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
        super.onDestroy()
    }
}
