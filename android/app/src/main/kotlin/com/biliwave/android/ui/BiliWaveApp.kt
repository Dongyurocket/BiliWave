package com.biliwave.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.biliwave.android.ui.components.FullNowPlayingSheet
import com.biliwave.android.ui.components.MiniPlayerBar
import com.biliwave.android.ui.screens.DiscoverScreen
import com.biliwave.android.ui.screens.LibraryScreen
import com.biliwave.android.ui.screens.PlaylistsScreen
import com.biliwave.android.ui.screens.SettingsScreen
import com.biliwave.android.ui.theme.ObsidianBase
import com.biliwave.android.ui.theme.ObsidianDeep

@Composable
fun BiliWaveApp(viewModel: BiliWaveViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF141828), ObsidianBase, ObsidianDeep),
                ),
            ),
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                Column {
                    if (playback.currentTrack != null) {
                        MiniPlayerBar(
                            playback = playback,
                            onExpand = { viewModel.openNowPlaying(true) },
                            onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                            onSkipNext = { viewModel.playbackController.skipNext() },
                        )
                    }
                    NavigationBar(containerColor = Color(0xCC0C101B)) {
                        MainTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = state.selectedTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = when (tab) {
                                            MainTab.LIBRARY -> Icons.Rounded.LibraryMusic
                                            MainTab.DISCOVER -> Icons.Rounded.Explore
                                            MainTab.PLAYLISTS -> Icons.Rounded.QueueMusic
                                            MainTab.SETTINGS -> Icons.Rounded.Settings
                                        },
                                        contentDescription = tab.labelZh,
                                    )
                                },
                                label = { Text(tab.labelZh) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (state.selectedTab) {
                    MainTab.LIBRARY -> LibraryScreen(
                        state = state,
                        currentTrackId = playback.currentTrack?.id,
                        onPlayTrack = viewModel::playTrack,
                        onToggleFavorite = viewModel::toggleFavorite,
                        onDeleteTrack = viewModel::deleteTrack,
                        onAddTrackToPlaylist = viewModel::addTrackToPlaylist,
                        onCleanNames = viewModel::cleanTrackNames,
                        onToggleFavoritesOnly = viewModel::toggleFavoritesFilter,
                        onOpenImportDialog = { viewModel.openImportDialog() },
                        onCloseImportDialog = viewModel::closeImportDialog,
                        onUpdateImportInput = viewModel::updateImportInput,
                        onResolveImportUrl = { viewModel.resolveImportUrl() },
                        onConfirmImport = { viewModel.importResolvedCandidates(autoPlay = true) },
                    )
                    MainTab.DISCOVER -> DiscoverScreen(
                        state = state,
                        onSelectSubTab = viewModel::selectDiscoverSubTab,
                        onUpdateSearchQuery = viewModel::updateSearchQuery,
                        onRunSearch = viewModel::runSearch,
                        onSelectFavFolder = viewModel::selectFavFolder,
                        onImportAndPlay = { viewModel.importDiscoverItem(it, autoPlay = true) },
                        onImportOnly = { viewModel.importDiscoverItem(it, autoPlay = false) },
                    )
                    MainTab.PLAYLISTS -> PlaylistsScreen(
                        state = state,
                        onCreatePlaylist = viewModel::createPlaylist,
                        onPlayPlaylist = viewModel::playPlaylist,
                        onDeletePlaylist = viewModel::deletePlaylist,
                        onRemoveTrackFromPlaylist = viewModel::removeTrackFromPlaylist,
                        onPlayTrack = viewModel::playTrack,
                    )
                    MainTab.SETTINGS -> SettingsScreen(
                        state = state,
                        onStartQrLogin = viewModel::startQrLogin,
                        onPollQrLogin = viewModel::pollQrLogin,
                        onRetryQrLogin = viewModel::retryQrLogin,
                        onCloseQrDialog = viewModel::closeQrDialog,
                        onOpenCookieDialog = viewModel::openCookieDialog,
                        onSubmitCookieLogin = viewModel::submitCookieLogin,
                        onLogout = viewModel::logout,
                        onToggleHiRes = viewModel::setEnableHiRes,
                        onToggleAutoCache = viewModel::setAutoCache,
                        onClearCache = viewModel::clearCache,
                        onOpenExportImport = viewModel::openExportImportDialog,
                        onCloseExportImport = viewModel::closeExportImportDialog,
                        onImportSanitizedJson = viewModel::importSanitizedLibraryJson,
                        onShowMessage = viewModel::postMessage,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = state.showNowPlayingSheet && playback.currentTrack != null,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it }),
        ) {
            FullNowPlayingSheet(
                playback = playback,
                onDismiss = { viewModel.openNowPlaying(false) },
                onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                onSkipPrevious = { viewModel.playbackController.skipPrevious() },
                onSkipNext = { viewModel.playbackController.skipNext() },
                onSeekTo = { viewModel.playbackController.seekTo(it) },
                onCyclePlayMode = viewModel::cyclePlayMode,
                onAdjustLyricOffset = { viewModel.playbackController.adjustLyricOffset(it) },
                onResetLyricOffset = { viewModel.playbackController.resetLyricOffset() },
            )
        }
    }
}
