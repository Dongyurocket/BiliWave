package com.biliwave.android.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.biliwave.android.CoreInitState
import com.biliwave.android.core.UpdateCheckInfo
import com.biliwave.android.playback.QueueSourceType
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWaveToastBanner
import com.biliwave.android.ui.components.FullNowPlayingSheet
import com.biliwave.android.ui.components.LocalListSwipeGesturesEnabled
import com.biliwave.android.ui.components.MiniPlayerBar
import com.biliwave.android.ui.components.PlaybackQueueBottomSheet
import com.biliwave.android.ui.components.ToastNoticePolicy
import com.biliwave.android.ui.screens.DiscoverScreen
import com.biliwave.android.ui.screens.ImportBilibiliDialog
import com.biliwave.android.ui.screens.LibraryScreen
import com.biliwave.android.ui.screens.PlaylistsScreen
import com.biliwave.android.ui.screens.SettingsScreen
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.update.UpdateDownloadState
import com.biliwave.android.update.UpdateManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BiliWaveApp(viewModel: BiliWaveViewModel) {
    val initState by viewModel.initState.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // A-11: Only collect low-frequency PlaybackUiState at top level; high-frequency progress ticks
    // flow via `viewModel.playbackProgress` directly into localized progress/lyric sub-composables.
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val themePref by viewModel.themePreference.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val density = LocalDensity.current
    val palette = BiliWaveTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val imeVisible = WindowInsets.isImeVisible

    val libraryListState = rememberLazyListState()
    val discoverListState = rememberLazyListState()
    val discoverFavListState = rememberLazyListState()
    val discoverSearchListState = rememberLazyListState()
    val playlistsListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    val pagerState = rememberPagerState(
        initialPage = state.selectedTab.ordinal,
        pageCount = { MainTab.entries.size },
    )
    val activeRowSwipes = remember { mutableStateMapOf<String, Boolean>() }
    val onSwipeActive: (String, Boolean) -> Unit = { key, active ->
        if (active) activeRowSwipes[key] = true else activeRowSwipes.remove(key)
    }
    var libraryMultiSelecting by remember { mutableStateOf(false) }
    var playlistsMultiSelecting by remember { mutableStateOf(false) }
    var favBatchBarVisible by remember { mutableStateOf(false) }
    val anyBottomBatchBarVisible = (state.selectedTab == MainTab.LIBRARY && libraryMultiSelecting) ||
        (state.selectedTab == MainTab.PLAYLISTS && playlistsMultiSelecting) ||
        (state.selectedTab == MainTab.DISCOVER && favBatchBarVisible)

    // AU-10: Measure actual rendered bottom chrome height dynamically instead of hardcoding 164dp/92dp.
    var bottomChromeHeightPx by remember { mutableIntStateOf(0) }
    val chromeVisibility = remember { MutableTransitionState(!imeVisible) }
    chromeVisibility.targetState = !imeVisible
    val chromeMeasurement = remember { mutableIntStateOf(0) }
    LaunchedEffect(chromeVisibility, imeVisible) {
        if (imeVisible) return@LaunchedEffect
        snapshotFlow {
            if (chromeVisibility.isIdle && chromeVisibility.currentState) chromeMeasurement.intValue else null
        }.collect { height ->
            if (height != null && height > 0) bottomChromeHeightPx = height
        }
    }
    BackHandler(enabled = state.selectedTab != MainTab.LIBRARY && !state.showNowPlayingSheet) {
        viewModel.selectTab(MainTab.LIBRARY)
    }
    var lastTabTapMs by remember { mutableStateOf(0L) }
    var lastTappedTab by remember { mutableStateOf<MainTab?>(null) }

    LaunchedEffect(state.toastNotice?.id) {
        val notice = state.toastNotice ?: return@LaunchedEffect
        val duration = ToastNoticePolicy.durationMs(
            notice.tone,
            hasAction = notice.actionLabel != null,
            messageLength = notice.message.length,
        )
        delay(duration)
        viewModel.dismissToast(notice.id)
    }

    LaunchedEffect(state.selectedTab) {
        val target = state.selectedTab.ordinal
        if (pagerState.currentPage != target || pagerState.isScrollInProgress) {
            pagerState.animateScrollToPage(target)
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val tab = MainTab.entries.getOrNull(page) ?: return@collect
                if (viewModel.uiState.value.selectedTab != tab) {
                    viewModel.selectTab(tab)
                }
                lastTappedTab = null
                lastTabTapMs = 0L
            }
    }

    val scrollToTop: (MainTab) -> Unit = { tab ->
        scope.launch {
            when (tab) {
                MainTab.LIBRARY -> if (libraryListState.layoutInfo.totalItemsCount > 0) {
                    libraryListState.animateScrollToItem(0)
                }
                MainTab.DISCOVER -> {
                    val activeState = when (state.discoverSubTab) {
                        DiscoverSubTab.RECOMMEND -> discoverListState
                        DiscoverSubTab.FAVORITES -> discoverFavListState
                        DiscoverSubTab.SEARCH -> discoverSearchListState
                    }
                    if (activeState.layoutInfo.totalItemsCount > 0) {
                        activeState.animateScrollToItem(0)
                    }
                }
                MainTab.PLAYLISTS -> if (playlistsListState.layoutInfo.totalItemsCount > 0) {
                    playlistsListState.animateScrollToItem(0)
                }
                MainTab.SETTINGS -> if (settingsListState.layoutInfo.totalItemsCount > 0) {
                    settingsListState.animateScrollToItem(0)
                }
            }
        }
    }
    val onTabClick: (MainTab) -> Unit = { tab ->
        val now = System.currentTimeMillis()
        if (state.selectedTab == tab) {
            if (lastTappedTab == tab && now - lastTabTapMs <= 450L) {
                scrollToTop(tab)
                lastTappedTab = null
                lastTabTapMs = 0L
            } else {
                lastTappedTab = tab
                lastTabTapMs = now
            }
        } else {
            viewModel.selectTab(tab)
            lastTappedTab = null
            lastTabTapMs = 0L
        }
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
                    CircularProgressIndicator(color = palette.brandPrimary)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "正在启动 BiliWave 音频核心…",
                        color = palette.textSecondary,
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
                        color = palette.textPrimary,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = coreInit.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.accentError,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = viewModel::retryCoreInit) {
                        Text("重新初始化")
                    }
                }
            }
            is CoreInitState.Ready -> CompositionLocalProvider(
                LocalListSwipeGesturesEnabled provides themePref.listSwipeGesturesEnabled,
            ) {
                Scaffold(
                    containerColor = Color.Transparent,
                    bottomBar = {
                        // AU-10: Auto-hide NavigationBar & MiniPlayerBar smoothly when IME is visible
                        // so search results have full screen space above the keyboard.
                        AnimatedVisibility(
                            visibleState = chromeVisibility,
                            enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onSizeChanged { chromeMeasurement.intValue = it.height },
                            ) {
                                if (playback.currentTrack != null) {
                                    MiniPlayerBar(
                                        playback = playback,
                                        progressStateFlow = viewModel.playbackProgress,
                                        onExpand = { viewModel.openNowPlaying(true) },
                                        onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                                        onRetry = { viewModel.playbackController.retryCurrentTrack(forceRefresh = true) },
                                        onSkipPrevious = { viewModel.playbackController.skipPrevious() },
                                        onSkipNext = { viewModel.playbackController.skipNext() },
                                        onOpenQueue = { viewModel.openQueueSheet(true) },
                                    )
                                }
                                HorizontalDivider(
                                    thickness = 0.75.dp,
                                    color = palette.borderHairline,
                                )
                                NavigationBar(
                                    containerColor = palette.navBarContainer,
                                    tonalElevation = 0.dp,
                                ) {
                                    MainTab.entries.forEach { tab ->
                                        NavigationBarItem(
                                            selected = state.selectedTab == tab,
                                            onClick = { onTabClick(tab) },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = palette.brandPrimary,
                                                selectedTextColor = palette.brandPrimary,
                                                indicatorColor = palette.brandSoftContainer,
                                                unselectedIconColor = palette.textMuted,
                                                unselectedTextColor = palette.textMuted,
                                            ),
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
                                            label = {
                                                Text(
                                                    text = tab.labelZh,
                                                    style = MaterialTheme.typography.labelMedium,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    // AU-11 / DEC-1: Disable pager horizontal swipe so row swipes & horizontal rails
                    // never collide with top-level tab switching.
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        beyondViewportPageCount = 1,
                        userScrollEnabled = false,
                    ) { page ->
                        when (MainTab.entries[page]) {
                            MainTab.LIBRARY -> LibraryScreen(
                                state = state,
                                currentTrackId = playback.currentTrack?.id,
                                isPlaying = playback.isPlaying,
                                onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                                listState = libraryListState,
                                onSwipeActive = onSwipeActive,
                                onPlayTrack = viewModel::playTrack,
                                onPlayAllVisible = { viewModel.playVisibleLibraryTracks(shuffle = false) },
                                onShuffleAllVisible = { viewModel.playVisibleLibraryTracks(shuffle = true) },
                                onPlayNext = viewModel::playNextInQueue,
                                onAppendToQueue = viewModel::appendTrackToQueue,
                                onToggleFavorite = viewModel::toggleFavorite,
                                onDeleteTrack = viewModel::deleteTrack,
                                onAddTrackToPlaylist = viewModel::addTrackToPlaylist,
                                onCreatePlaylistAndAddTrack = viewModel::createPlaylistAndAddTrack,
                                onCleanNames = viewModel::cleanTrackNames,
                                onSelectFilterTab = viewModel::selectLibraryFilterTab,
                                onUpdateLibrarySearch = viewModel::updateLibrarySearchQuery,
                                onImportLocalAudioUris = viewModel::importLocalAudioUris,
                                onOpenImportDialog = { viewModel.openImportDialog() },
                                onAppendTracksToQueue = viewModel::appendTracksToQueue,
                                onFavoriteTracks = { tracks, favorite -> viewModel.favoriteTracks(tracks, favorite) },
                                onDeleteTracks = viewModel::deleteTracks,
                                onAddTracksToPlaylist = viewModel::addTracksToPlaylist,
                                onCreatePlaylistAndAddTracks = viewModel::createPlaylistAndAddTracks,
                                onSelectLibrarySortOrder = viewModel::selectLibrarySortOrder,
                                onUpdateTrackMeta = { id, title, artist ->
                                    viewModel.updateTrackMeta(id, title, artist)
                                },
                                onUpdateTrackTrim = { id, trimStart, trimEnd ->
                                    viewModel.updateTrackTrim(id, trimStart, trimEnd)
                                },
                                onSplitChapters = viewModel::splitTrackChapters,
                                onPlayCollection = viewModel::playCollection,
                                onAppendCollectionToQueue = viewModel::appendCollectionToQueue,
                                onToggleCollectionReverseOrder = viewModel::toggleCollectionReverseOrder,
                                onRenameCollection = viewModel::renameCollection,
                                onDeleteCollection = viewModel::deleteCollection,
                                onSyncCollectionParts = viewModel::checkAndSyncCollectionParts,
                                onSelectionModeChanged = { libraryMultiSelecting = it },
                                progressStateFlow = viewModel.playbackProgress,
                                pendingExpandCollectionKey = state.pendingExpandCollectionKey,
                                onConsumePendingExpandCollectionKey = viewModel::consumePendingExpandCollectionKey,
                            )
                            MainTab.DISCOVER -> DiscoverScreen(
                                state = state,
                                listState = discoverListState,
                                onSwipeActive = onSwipeActive,
                                onSelectSubTab = viewModel::selectDiscoverSubTab,
                                onUpdateSearchQuery = viewModel::updateSearchQuery,
                                onClearSearchQuery = viewModel::clearSearchQuery,
                                onRunSearch = viewModel::runSearch,
                                onRefreshSearch = viewModel::refreshSearch,
                                onLoadMoreSearch = viewModel::loadMoreSearch,
                                onSelectSearchSortOrder = viewModel::selectSearchSortOrder,
                                onSearchHistoryClick = viewModel::searchFromHistory,
                                onRemoveSearchHistory = viewModel::removeSearchHistoryItem,
                                onClearSearchHistory = viewModel::clearSearchHistory,
                                onSelectDiscoverMode = viewModel::selectDiscoverMode,
                                onSelectUpFilter = viewModel::selectUpFilter,
                                onSelectUpSortOrder = viewModel::selectUpSortOrder,
                                onAddPriorityUp = viewModel::addPriorityUp,
                                onDeletePriorityUp = viewModel::deletePriorityUp,
                                onRefreshDiscover = { viewModel.refreshDiscover(silent = false) },
                                onNextDiscoverBatch = viewModel::nextDiscoverBatch,
                                onLoadMoreDiscover = viewModel::loadMoreDiscover,
                                onSelectFavFolder = viewModel::selectFavFolder,
                                onRefreshFavorites = { viewModel.refreshFavorites(silent = false) },
                                onLoadMoreFavItems = viewModel::loadMoreFavItems,
                                onGoToSettingsLogin = { viewModel.selectTab(MainTab.SETTINGS) },
                                onPlayDiscoverItem = { item, list, label ->
                                    viewModel.playDiscoverItem(item, list, label)
                                },
                                onPlayDiscoverAll = { items, label ->
                                    viewModel.playDiscoverAll(items, label)
                                },
                                onAddDiscoverItem = viewModel::addDiscoverItemToLibrary,
                                onToggleDiscoverFavorite = viewModel::toggleDiscoverFavorite,
                                onPlayNextDiscoverItem = viewModel::playNextDiscoverItem,
                                onAppendDiscoverItemToQueue = viewModel::appendDiscoverItemToQueue,
                                onAddDiscoverItemToPlaylist = viewModel::addDiscoverItemToPlaylist,
                                onCreatePlaylistAndAddDiscoverItem = viewModel::createPlaylistAndAddDiscoverItem,
                                onResolveDiscoverSelection = viewModel::openImportResolverFromDiscover,
                                onToggleFavSelectionMode = viewModel::setFavSelectionMode,
                                onToggleFavItemSelected = viewModel::toggleFavItemSelected,
                                onSelectAllFavItemsOnPage = viewModel::selectAllFavItemsOnPage,
                                onClearFavSelection = viewModel::clearFavSelection,
                                onImportSelectedFavItems = viewModel::importSelectedFavItems,
                                recommendListState = discoverListState,
                                favoritesListState = discoverFavListState,
                                searchListState = discoverSearchListState,
                                currentPlayingTrack = playback.currentTrack,
                                onFavBatchBarVisibleChanged = { favBatchBarVisible = it },
                            )
                            MainTab.PLAYLISTS -> PlaylistsScreen(
                                state = state,
                                activeQueueSourceId = playback.queue.source
                                    .takeIf { it.type == QueueSourceType.PLAYLIST }
                                    ?.id,
                                currentTrackId = playback.currentTrack?.id,
                                listState = playlistsListState,
                                onSwipeActive = onSwipeActive,
                                onCreatePlaylist = viewModel::createPlaylist,
                                onRenamePlaylist = viewModel::renamePlaylist,
                                onSetPlaylistDefaultPlayMode = viewModel::setPlaylistDefaultPlayMode,
                                onPlayPlaylist = { pl -> viewModel.playPlaylist(pl, forceShuffle = false) },
                                onShufflePlaylist = { pl -> viewModel.playPlaylist(pl, forceShuffle = true) },
                                onAppendPlaylistToQueue = viewModel::appendPlaylistToQueue,
                                onDeletePlaylist = viewModel::deletePlaylist,
                                onRemoveTrackFromPlaylist = viewModel::removeTrackFromPlaylist,
                                onPlayTrackInPlaylist = viewModel::playTrackInPlaylist,
                                onPlayNextTrack = viewModel::playNextInQueue,
                                onAppendTrackToQueue = viewModel::appendTrackToQueue,
                                onAppendTracksToQueue = viewModel::appendTracksToQueue,
                                onFavoriteTracks = { viewModel.favoriteTracks(it) },
                                onRemoveTracksFromPlaylist = viewModel::removeTracksFromPlaylist,
                                onSelectionModeChanged = { playlistsMultiSelecting = it },
                                onToggleFavorite = viewModel::toggleFavorite,
                                onAddTrackToPlaylist = viewModel::addTrackToPlaylist,
                                onCreatePlaylistAndAddTrack = viewModel::createPlaylistAndAddTrack,
                            )
                            MainTab.SETTINGS -> SettingsScreen(
                                state = state,
                                themePreference = themePref,
                                onSelectThemeMode = viewModel::setThemeMode,
                                onToggleDynamicColor = viewModel::setDynamicColor,
                                onToggleListSwipe = viewModel::setListSwipeGesturesEnabled,
                                onStartQrLogin = viewModel::startQrLogin,
                                onPollQrLogin = viewModel::pollQrLogin,
                                onRetryQrLogin = viewModel::retryQrLogin,
                                onCloseQrDialog = viewModel::closeQrDialog,
                                onOpenQrAuthInBilibiliApp = { viewModel.openCurrentQrAuthInBilibiliApp(context) },
                                onSaveQrToGallery = { viewModel.saveCurrentQrToGallery(context) },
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
                                onConfirmBackup = viewModel::confirmBackupImport,
                                onCancelBackup = viewModel::cancelBackupImport,
                                onExportLibraryToUri = viewModel::exportLibraryToUri,
                                onImportLibraryFromUri = viewModel::importLibraryFromUri,
                                onShowMessage = viewModel::postMessage,
                                onCheckUpdates = viewModel::checkForUpdatesManual,
                                onToggleAutoCheckUpdate = viewModel::setAutoCheckUpdate,
                                onOpenUpdateDialog = viewModel::openUpdateDialog,
                                listState = settingsListState,
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = state.showNowPlayingSheet && playback.currentTrack != null,
                    enter = slideInVertically(initialOffsetY = { it }),
                    exit = slideOutVertically(targetOffsetY = { it }),
                ) {
                    val lyricTrackId = playback.currentTrack?.id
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
                        onCyclePlayMode = { viewModel.cyclePlayMode(silent = false) },
                        onToggleFavorite = { track -> viewModel.toggleFavorite(track) },
                        onOpenQueue = { viewModel.openQueueSheet(true) },
                        onSetPlaybackSpeed = viewModel::setPlaybackSpeed,
                        onSetSleepTimer = viewModel::setSleepTimer,
                        onAdjustLyricOffset = { viewModel.playbackController.adjustLyricOffset(it) },
                        onResetLyricOffset = { viewModel.playbackController.resetLyricOffset() },
                        onSearchLyrics = viewModel::searchLyricsForCurrentTrack,
                        onClearLyricSearchResults = viewModel::clearLyricSearchResults,
                        onApplyLyricCandidate = { viewModel.applyLyricCandidate(it, lyricTrackId) },
                        onSaveCustomLyrics = { viewModel.saveCustomLyricsForCurrentTrack(it, lyricTrackId) },
                        onDeleteAndRefreshLyrics = { viewModel.deleteAndRefreshLyricsForCurrentTrack(lyricTrackId) },
                        playlists = state.playlists,
                        onImportCurrentTrack = viewModel::importTrackToLibrary,
                        onAddToPlaylist = viewModel::addTrackItemToPlaylist,
                        onCreatePlaylistAndAdd = viewModel::createPlaylistWithTrackItem,
                        onUpdateTrackTrim = { track, trimStart, trimEnd ->
                            viewModel.updateTrackTrim(track.id, trimStart, trimEnd)
                        },
                        onRetry = { viewModel.playbackController.retryCurrentTrack(forceRefresh = true) },
                        sleepTimerStateFlow = viewModel.sleepTimerState,
                    )
                }

                if (state.showQueueSheet) {
                    val undo = state.toastNotice?.takeIf { it.id == state.queueUndoId }
                    PlaybackQueueBottomSheet(
                        playback = playback,
                        undoMessage = undo?.message,
                        undoActionLabel = undo?.actionLabel,
                        onUndo = undo?.let { { viewModel.performToastAction(it.id) } },
                        onDismissUndo = undo?.let { { viewModel.dismissToast(it.id) } },
                        onDismiss = { viewModel.openQueueSheet(false) },
                        onCyclePlayMode = { viewModel.cyclePlayMode(silent = true) },
                        onSelectIndex = { idx ->
                            viewModel.playbackController.playQueueIndex(idx)
                            viewModel.openQueueSheet(false)
                        },
                        onRemoveIndex = viewModel::removeQueueItemWithUndo,
                        onMoveIndex = { from, to -> viewModel.playbackController.moveQueueItem(from, to) },
                        onMoveToNext = { index -> viewModel.playbackController.moveQueueItemNext(index) },
                        onClearQueue = viewModel::clearPlaybackQueue,
                        onSaveAsPlaylist = viewModel::saveCurrentQueueAsPlaylist,
                    )
                }

                if (state.showImportDialog) {
                    ImportBilibiliDialog(
                        state = state,
                        onDismiss = viewModel::closeImportDialog,
                        onInputChange = viewModel::updateImportInput,
                        onResolve = { viewModel.resolveImportUrl() },
                        onImport = { selected, playlistName, customAlbum ->
                            viewModel.importResolvedCandidates(
                                selectedCandidates = selected,
                                newPlaylistName = playlistName,
                                customAlbumTitle = customAlbum,
                                autoPlay = state.importAutoPlay,
                            )
                        },
                    )
                }

                val pendingUpdate = state.availableUpdate
                if (state.showUpdateDialog && pendingUpdate != null) {
                    AppUpdateBottomSheet(
                        update = pendingUpdate,
                        downloadState = state.updateDownloadState,
                        onDownloadAndInstall = { viewModel.downloadAndInstallUpdate(pendingUpdate) },
                        onRetryInstall = viewModel::retryInstallDownloadedUpdate,
                        onCancelDownload = viewModel::cancelUpdateDownload,
                        onDismiss = viewModel::dismissUpdateDialog,
                        onIgnoreVersion = { viewModel.ignoreUpdateVersion(pendingUpdate.latestVersion) },
                        onOpenInBrowser = {
                            val targetUrl = pendingUpdate.releaseUrl.ifBlank {
                                "https://github.com/Dongyurocket/BiliWave/releases"
                            }
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }.onFailure {
                                viewModel.postError("无法打开浏览器，请检查浏览器应用")
                            }
                        },
                    )
                }
            }
        }

        // AU-10: Dynamically position the floating toast banner above the measured bottom chrome
        // (or above the keyboard when IME is visible, or above player controls when fullscreen is open).
        val toastModifier = when {
            state.showNowPlayingSheet -> Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 96.dp)
            imeVisible -> Modifier
                .align(Alignment.BottomCenter)
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp)
            bottomChromeHeightPx > 0 -> {
                val measuredBottomDp = with(density) { bottomChromeHeightPx.toDp() }
                val batchOffset = if (anyBottomBatchBarVisible) 72.dp else 0.dp
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp)
                    .padding(bottom = measuredBottomDp + 12.dp + batchOffset)
            }
            else -> {
                val fallback = if (playback.currentTrack != null) 156.dp else 88.dp
                val batchOffset = if (anyBottomBatchBarVisible) 72.dp else 0.dp
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = fallback + batchOffset)
            }
        }
        BiliWaveToastBanner(
            notice = state.toastNotice?.takeUnless { state.showQueueSheet && it.id == state.queueUndoId },
            onDismiss = viewModel::clearToast,
            onAction = viewModel::performToastAction,
            modifier = toastModifier,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppUpdateBottomSheet(
    update: UpdateCheckInfo,
    downloadState: UpdateDownloadState,
    onDownloadAndInstall: () -> Unit,
    onRetryInstall: () -> Unit,
    onCancelDownload: () -> Unit,
    onDismiss: () -> Unit,
    onIgnoreVersion: () -> Unit,
    onOpenInBrowser: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val palette = BiliWaveTheme.colors
    val currentVer = update.currentVersion.removePrefix("v")
    val latestVer = update.latestVersion.removePrefix("v")
    val sizeText = UpdateManager.formatFileSize(update.assetSizeBytes)
    // AU-13 / DEC-2 Fail-Closed: block in-app install when SHA-256 missing or non-arm64 ABI.
    val inAppEligibilityError = remember(update) {
        UpdateManager.validateInAppDownloadEligibility(update)
    }
    val canDirectDownload = inAppEligibilityError == null && UpdateManager.canDownloadInApp(update)
    val busy = downloadState is UpdateDownloadState.Downloading || downloadState is UpdateDownloadState.Verifying

    BiliWaveModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "发现新版本",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                    color = palette.brandSoftContainer,
                ) {
                    Text(
                        text = "v$currentVer → v$latestVer",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.onBrandSoft,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            if (sizeText.isNotEmpty()) {
                Text(
                    text = "安装包大小：$sizeText",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }

            Surface(
                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                color = palette.surfaceSubtle,
                border = BorderStroke(0.75.dp, palette.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    Text(
                        text = update.releaseNotes.trim().ifBlank { "本次更新包含体验优化与问题修复。" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                }
            }

            if (!canDirectDownload && inAppEligibilityError != null) {
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    color = palette.surfaceSubtle,
                    border = BorderStroke(0.75.dp, palette.accentWarning.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = inAppEligibilityError,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentWarning,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            when (downloadState) {
                UpdateDownloadState.Idle -> Unit
                is UpdateDownloadState.Downloading -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val hasTotal = downloadState.totalBytes > 0L
                        val fraction = if (hasTotal) {
                            (downloadState.downloadedBytes.toFloat() / downloadState.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        if (hasTotal) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth(),
                                color = palette.brandPrimary,
                                trackColor = palette.sliderInactiveTrack,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = palette.brandPrimary,
                                trackColor = palette.sliderInactiveTrack,
                            )
                        }
                        val dlText = UpdateManager.formatFileSize(downloadState.downloadedBytes).ifEmpty { "0 KB" }
                        val totalText = UpdateManager.formatFileSize(downloadState.totalBytes)
                        val progressLabel = if (hasTotal && totalText.isNotEmpty()) {
                            "正在下载安装包… $dlText / $totalText（${(fraction * 100).toInt()}%）"
                        } else {
                            "正在下载安装包… $dlText"
                        }
                        Text(
                            text = progressLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }
                UpdateDownloadState.Verifying -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.brandPrimary,
                            trackColor = palette.sliderInactiveTrack,
                        )
                        Text(
                            text = "正在校验安装包完整性…",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }
                is UpdateDownloadState.ReadyToInstall -> {
                    Text(
                        text = "安装包已准备就绪，点击下方按钮立即安装。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentSuccess,
                    )
                }
                is UpdateDownloadState.NeedsInstallPermission -> {
                    Text(
                        text = "请在系统设置中允许 BiliWave 安装应用更新，授权完成后返回点击「继续安装」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.brandPrimary,
                    )
                }
                is UpdateDownloadState.Error -> {
                    Text(
                        text = downloadState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentError,
                    )
                }
            }

            when (downloadState) {
                is UpdateDownloadState.Downloading, UpdateDownloadState.Verifying -> {
                    OutlinedButton(
                        onClick = onCancelDownload,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("取消下载")
                    }
                }
                is UpdateDownloadState.NeedsInstallPermission -> {
                    Button(
                        onClick = onRetryInstall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("继续安装", fontWeight = FontWeight.Medium)
                    }
                }
                is UpdateDownloadState.ReadyToInstall -> {
                    Button(
                        onClick = onRetryInstall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("安装更新", fontWeight = FontWeight.Medium)
                    }
                }
                UpdateDownloadState.Idle, is UpdateDownloadState.Error -> {
                    Button(
                        onClick = if (canDirectDownload) onDownloadAndInstall else onOpenInBrowser,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = if (canDirectDownload) "下载并安装" else "前往 Release 页面手动下载",
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!busy) OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp),
                ) {
                    Text("稍后提醒", maxLines = 1)
                }
                if (canDirectDownload) OutlinedButton(
                    onClick = onOpenInBrowser,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp),
                ) {
                    Text("浏览器下载", maxLines = 1)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                if (!busy) TextButton(onClick = onIgnoreVersion) {
                    Text(
                        text = "忽略此版本",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
        }
    }
}
