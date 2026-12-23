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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.biliwave.android.ui.BiliWaveApp
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.theme.AppThemeMode
import com.biliwave.android.ui.theme.BiliWaveTheme

class MainActivity : ComponentActivity() {

    private val viewModelDelegate = viewModels<BiliWaveViewModel>()
    private val viewModel: BiliWaveViewModel by viewModelDelegate

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Notification permission result does not block playback; media service degrades gracefully.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        disableNavigationBarContrastScrim()
        requestNotificationsIfNeeded()
        // A-09: Only process launch share Intent on fresh creation (not on rotation / config change).
        if (savedInstanceState == null) {
            dispatchAndConsumeShareIntent(intent)
        }

        setContent {
            val themePref by viewModel.themePreference.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (themePref.mode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
            }

            // A-12 / AU-10: Dynamically sync status & navigation bar icon contrast and prevent
            // Android 10+ from painting a gray translucent scrim over the light navigation bar.
            DisposableEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                disableNavigationBarContrastScrim()
                onDispose {}
            }

            BiliWaveTheme(
                darkTheme = darkTheme,
                dynamicColor = themePref.dynamicColor,
            ) {
                BiliWaveApp(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (viewModelDelegate.isInitialized()) {
            viewModel.onForegroundResumed()
        }
    }

    override fun onStop() {
        super.onStop()
        // AU-06: Flush active playback / collection resume position immediately on backgrounding.
        viewModel.flushPlaybackProgress()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchAndConsumeShareIntent(intent)
    }

    private fun disableNavigationBarContrastScrim() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    private fun dispatchAndConsumeShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            // Consume immediately so future config changes never replay this share intent.
            intent.action = null
            intent.removeExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                viewModel.handleIncomingShareText(sharedText)
            }
        }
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
