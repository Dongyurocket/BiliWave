package com.biliwave.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.biliwave.android.CoreInitState
import com.biliwave.android.ui.components.FullNowPlayingSheet
import com.biliwave.android.ui.components.MiniPlayerBar
import com.biliwave.android.ui.screens.DiscoverScreen
import com.biliwave.android.ui.screens.LibraryScreen
import com.biliwave.android.ui.screens.PlaylistsScreen
import com.biliwave.android.ui.screens.SettingsScreen
import com.biliwave.android.ui.theme.BiliWaveTheme

@Composable
fun BiliWaveApp(viewModel: BiliWaveViewModel) {
    val initState by viewModel.initState.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // A-11: Only collect low-frequency PlaybackUiState at top level; high-frequency progress ticks
    // flow via `viewModel.playbackProgress` directly into localized progress/lyric sub-composables.
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val themePref by viewModel.themePreference.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val palette = BiliWaveTheme.colors
    val colorScheme = MaterialTheme.colorScheme

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(colors = palette.screenGradient)),
    ) {
        when (val coreInit = initState) {
            CoreInitState.Loading -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = colorScheme.primary)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "正在启动 BiliWave 音频核心…",
                        color = colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is CoreInitState.Error -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "启动初始化失败",
                        style = MaterialTheme.typography.titleLarge,
                        color = colorScheme.onBackground,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = coreInit.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.error,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = viewModel::retryCoreInit) {
                        Text("重新初始化")
                    }
                }
            }
            is CoreInitState.Ready -> {
                Scaffold(
                    containerColor = Color.Transparent,
                    bottomBar = {
                        Column {
                            if (playback.currentTrack != null) {
                                MiniPlayerBar(
                                    playback = playback,
                                    progressStateFlow = viewModel.playbackProgress,
                                    onExpand = { viewModel.openNowPlaying(true) },
                                    onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                                    onSkipNext = { viewModel.playbackController.skipNext() },
                                )
                            }
                            NavigationBar(containerColor = palette.navBarContainer) {
                                MainTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = state.selectedTab == tab,
                                        onClick = { viewModel.selectTab(tab) },
                                        icon = {
                                            Icon(
                                                imageVector = when (tab) {
                                                    MainTab.LIBRARY -> Icons.Rounded.LibraryMusic
                                                    MainTab.DISCOVER -> Icons.Rounded.Explore
                                                    MainTab.PLAYLISTS -> Icons.AutoMirrored.Rounded.QueueMusic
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
                                onToggleCachedOnly = viewModel::toggleCachedFilter,
                                onUpdateLibrarySearch = viewModel::updateLibrarySearchQuery,
                                onImportLocalAudioUris = viewModel::importLocalAudioUris,
                                onOpenImportDialog = { viewModel.openImportDialog() },
                                onCloseImportDialog = viewModel::closeImportDialog,
                                onUpdateImportInput = viewModel::updateImportInput,
                                onResolveImportUrl = { viewModel.resolveImportUrl() },
                                onConfirmImport = { selected, playlistName ->
                                    viewModel.importResolvedCandidates(
                                        selectedCandidates = selected,
                                        newPlaylistName = playlistName,
                                        autoPlay = true,
                                    )
                                },
                            )
                            MainTab.DISCOVER -> DiscoverScreen(
                                state = state,
                                onSelectSubTab = viewModel::selectDiscoverSubTab,
                                onUpdateSearchQuery = viewModel::updateSearchQuery,
                                onRunSearch = viewModel::runSearch,
                                onLoadMoreSearch = viewModel::loadMoreSearch,
                                onRefreshDiscover = { viewModel.refreshDiscover(silent = false) },
                                onLoadMoreDiscover = viewModel::loadMoreDiscover,
                                onSelectFavFolder = viewModel::selectFavFolder,
                                onRefreshFavorites = { viewModel.refreshFavorites(silent = false) },
                                onLoadMoreFavItems = viewModel::loadMoreFavItems,
                                onGoToSettingsLogin = { viewModel.selectTab(MainTab.SETTINGS) },
                                onImportAndPlay = { viewModel.importDiscoverItem(it, autoPlay = true) },
                                onImportOnly = { viewModel.importDiscoverItem(it, autoPlay = false) },
                            )
                            MainTab.PLAYLISTS -> PlaylistsScreen(
                                state = state,
                                onCreatePlaylist = viewModel::createPlaylist,
                                onRenamePlaylist = viewModel::renamePlaylist,
                                onPlayPlaylist = viewModel::playPlaylist,
                                onDeletePlaylist = viewModel::deletePlaylist,
                                onRemoveTrackFromPlaylist = viewModel::removeTrackFromPlaylist,
                                onPlayTrackInPlaylist = viewModel::playTrackInPlaylist,
                            )
                            MainTab.SETTINGS -> SettingsScreen(
                                state = state,
                                themePreference = themePref,
                                onSelectThemeMode = viewModel::setThemeMode,
                                onToggleDynamicColor = viewModel::setDynamicColor,
                                onStartQrLogin = viewModel::startQrLogin,
                                onPollQrLogin = viewModel::pollQrLogin,
                                onRetryQrLogin = viewModel::retryQrLogin,
                                onCloseQrDialog = viewModel::closeQrDialog,
                                onOpenCookieDialog = viewModel::openCookieDialog,
                                onSubmitCookieLogin = viewModel::submitCookieLogin,
                                onLogout = viewModel::logout,
                                onToggleHiRes = viewModel::setEnableHiRes,
                                onToggleAutoCache = viewModel::setAutoCache,
                                onSelectMaxCacheMB = viewModel::setMaxCacheMB,
                                onClearCache = viewModel::clearCache,
                                onOpenExportImport = viewModel::openExportImportDialog,
                                onCloseExportImport = viewModel::closeExportImportDialog,
                                onImportSanitizedJson = viewModel::importSanitizedLibraryJson,
                                onExportLibraryToUri = viewModel::exportLibraryToUri,
                                onImportLibraryFromUri = viewModel::importLibraryFromUri,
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
                        progressStateFlow = viewModel.playbackProgress,
                        lyricSearchResults = state.lyricSearchResults,
                        isSearchingLyrics = state.isSearchingLyrics,
                        onDismiss = { viewModel.openNowPlaying(false) },
                        onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                        onSkipPrevious = { viewModel.playbackController.skipPrevious() },
                        onSkipNext = { viewModel.playbackController.skipNext() },
                        onSeekTo = { viewModel.playbackController.seekTo(it) },
                        onCyclePlayMode = viewModel::cyclePlayMode,
                        onToggleFavorite = { track -> viewModel.toggleFavorite(track) },
                        onSelectQueueIndex = { idx -> viewModel.playbackController.playQueueIndex(idx) },
                        onRemoveQueueIndex = { idx -> viewModel.playbackController.removeFromQueue(idx) },
                        onSetPlaybackSpeed = viewModel::setPlaybackSpeed,
                        onSetSleepTimer = viewModel::setSleepTimer,
                        onAdjustLyricOffset = { viewModel.playbackController.adjustLyricOffset(it) },
                        onResetLyricOffset = { viewModel.playbackController.resetLyricOffset() },
                        onSearchLyrics = viewModel::searchLyricsForCurrentTrack,
                        onApplyLyricCandidate = viewModel::applyLyricCandidate,
                        onSaveCustomLyrics = viewModel::saveCustomLyricsForCurrentTrack,
                        onDeleteAndRefreshLyrics = viewModel::deleteAndRefreshLyricsForCurrentTrack,
                        onRetry = { viewModel.playbackController.retryCurrentTrack(forceRefresh = true) },
                    )
                }
            }
        }

        // A-07: Top-level SnackbarHost sits above both BottomNav/MiniPlayer AND FullNowPlayingSheet.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    horizontal = 12.dp,
                    vertical = if (state.showNowPlayingSheet) 16.dp else 96.dp,
                ),
        )
    }
}
