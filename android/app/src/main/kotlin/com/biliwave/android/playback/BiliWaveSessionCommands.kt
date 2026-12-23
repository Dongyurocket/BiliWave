package com.biliwave.android.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand

/**
 * Custom MediaSession commands bridging the UI-side [androidx.media3.session.MediaController]
 * to the Service-owned [androidx.media3.exoplayer.ExoPlayer] (`L-07`).
 */
object BiliWaveSessionCommands {
    const val ACTION_SET_PAUSE_AT_END = "com.biliwave.android.action.SET_PAUSE_AT_END"
    const val KEY_ENABLED = "enabled"

    val SET_PAUSE_AT_END = SessionCommand(ACTION_SET_PAUSE_AT_END, Bundle.EMPTY)
}
