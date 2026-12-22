package com.biliwave.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.biliwave.android.ui.BiliWaveApp
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.theme.BiliWaveTheme

class MainActivity : ComponentActivity() {

    private val viewModel: BiliWaveViewModel by viewModels()

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Notification permission result does not block playback; media service degrades gracefully.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        requestNotificationsIfNeeded()
        dispatchShareIntent(intent)

        setContent {
            BiliWaveTheme {
                BiliWaveApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchShareIntent(intent)
    }

    private fun dispatchShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> if (intent.type == "text/plain") {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                viewModel.handleIncomingShareText(sharedText)
            }
            ACTION_PLAY_LOCAL_AUDIO -> {
                val path = intent.getStringExtra(EXTRA_FILE_PATH)
                val title = intent.getStringExtra(EXTRA_TITLE)
                if (!path.isNullOrBlank()) {
                    viewModel.importAndPlayLocalAudio(path, title)
                }
            }
        }
    }

    companion object {
        const val ACTION_PLAY_LOCAL_AUDIO = "com.biliwave.android.ACTION_PLAY_LOCAL_AUDIO"
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_TITLE = "title"
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
