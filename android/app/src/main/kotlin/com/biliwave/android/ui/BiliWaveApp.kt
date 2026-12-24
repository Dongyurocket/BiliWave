package com.biliwave.android.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.biliwave.android.CoreInitState
import com.biliwave.android.core.UpdateCheckInfo
import com.biliwave.android.playback.QueueSourceType
import com.biliwave.android.ui.components.BatchSubscribedCollectionsSheet
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWavePrimaryButton
import com.biliwave.android.ui.components.BiliWaveToastBanner
import com.biliwave.android.ui.components.BiliWaveUndoBanner
import com.biliwave.android.ui.components.FullNowPlayingSheet
import com.biliwave.android.ui.components.LibrarySkeletonList
import com.biliwave.android.ui.components.LocalListSwipeGesturesEnabled
import com.biliwave.android.ui.components.LocalSwipeRowCoordinator
import com.biliwave.android.ui.components.MiniPlayerBar
import com.biliwave.android.ui.components.PlaybackQueueBottomSheet
import com.biliwave.android.ui.components.PlayerOverlayHost
import com.biliwave.android.ui.components.SwipeRowCoordinator
import com.biliwave.android.ui.components.ToastNotice
import com.biliwave.android.ui.components.ToastNoticePolicy
import com.biliwave.android.ui.screens.DiscoverScreen
import com.biliwave.android.ui.screens.ImportMusicBottomSheet
import com.biliwave.android.ui.screens.LibraryScreen
import com.biliwave.android.ui.screens.PlaylistsScreen
import com.biliwave.android.ui.screens.SettingsScreen
import com.biliwave.android.ui.theme.BiliWaveMotion
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.LocalReducedMotion
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import com.biliwave.android.update.UpdateDownloadState
import com.biliwave.android.update.UpdateManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure JVM-testable outcome for single-tapping the currently selected bottom navigation tab
 * (`BiliWave 3.0` §3.1 — replaces the legacy hidden 450ms double-tap).
 */
internal enum class SameTabTapOutcome {
    POP_PLAYLIST_DETAIL,
    POP_COLLECTION_DETAIL,
    SCROLL_TO_TOP,
}

internal fun resolveSameTabTapOutcome(
    tab: MainTab,
    selectedPlaylistId: String?,
    activeCollectionKey: String?,
): SameTabTapOutcome = when {
    tab == MainTab.PLAYLISTS && !selectedPlaylistId.isNullOrBlank() ->
        SameTabTapOutcome.POP_PLAYLIST_DETAIL
    tab == MainTab.LIBRARY && !activeCollectionKey.isNullOrBlank() ->
        SameTabTapOutcome.POP_COLLECTION_DETAIL
    else -> SameTabTapOutcome.SCROLL_TO_TOP
}

/**
 * Pure shell chrome visibility rule: hides the compact navigation bar and MiniPlayer when either
 * the IME is visible or any tab is actively in multi-select batch mode (`V-08` / `U-01`).
 */
internal fun shouldShowBottomShellChrome(
    imeVisible: Boolean,
    anyMultiSelectActive: Boolean,
): Boolean = !imeVisible && !anyMultiSelectActive

/** Cold-start skeleton reveal threshold (`§3.1`: > 250ms replaces blank spinner). */
internal const val COLD_START_SKELETON_DELAY_MS: Long = 250L

internal fun shouldShowColdStartSkeleton(
    elapsedMs: Long,
    thresholdMs: Long = COLD_START_SKELETON_DELAY_MS,
): Boolean = elapsedMs >= thresholdMs

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BiliWaveApp(viewModel: BiliWaveViewModel) {
    val initState by viewModel.initState.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // A-11: Only collect low-frequency PlaybackUiState at top level; high-frequency progress ticks
    // flow via `viewModel.playbackProgress` directly into localized progress/lyric sub-composables.
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val undoBanner by viewModel.undoBannerState.collectAsStateWithLifecycle()
    val downloadState by viewModel.downloadProgressState.collectAsStateWithLifecycle()
    // Independent, monotonic UI feedback stream: repeated identical messages still restart the
    // banner because every event carries a fresh `seq`.
    var uiEventNotice by remember { mutableStateOf<ToastNotice?>(null) }
    val themePref by viewModel.themePreference.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val density = LocalDensity.current
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val scope = rememberCoroutineScope()
    val imeVisible = WindowInsets.isImeVisible
    val navBarSystemBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val saveableStateHolder = rememberSaveableStateHolder()
    val swipeRowCoordinator = remember { SwipeRowCoordinator() }

    val libraryListState = rememberLazyListState()
    val discoverListState = rememberLazyListState()
    val discoverFavListState = rememberLazyListState()
    val discoverSearchListState = rememberLazyListState()
    val playlistsListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()

    // Controlled level-2 detail state hosted by the shell so BackHandler & active-tab tap stay coherent.
    var selectedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var activeCollectionKey by rememberSaveable { mutableStateOf<String?>(null) }

    // Multi-select tracking across Library / Playlists / Discover Favorites.
    var libraryMultiSelecting by remember { mutableStateOf(false) }
    var playlistsMultiSelecting by remember { mutableStateOf(false) }
    var favBatchBarVisible by remember { mutableStateOf(false) }
    val anyMultiSelectActive = (state.selectedTab == MainTab.LIBRARY && libraryMultiSelecting) ||
        (state.selectedTab == MainTab.PLAYLISTS && playlistsMultiSelecting) ||
        (state.selectedTab == MainTab.DISCOVER && favBatchBarVisible)

    val hasTrack = playback.currentTrack != null
    val showBottomChrome = shouldShowBottomShellChrome(
        imeVisible = imeVisible,
        anyMultiSelectActive = anyMultiSelectActive,
    )

    // Measure actual compact nav bar & MiniPlayer heights to size content padding & banner offset cleanly.
    var navBarHeightPx by remember { mutableIntStateOf(0) }
    var miniPlayerHeightPx by remember { mutableIntStateOf(0) }
    val navBarHeightDp = if (navBarHeightPx > 0) {
        with(density) { navBarHeightPx.toDp() }
    } else {
        58.dp + navBarSystemBottomDp
    }
    val miniPlayerHeightDp = if (miniPlayerHeightPx > 0) {
        with(density) { miniPlayerHeightPx.toDp() }
    } else {
        64.dp
    }
    val effectiveBottomChromeDp = navBarHeightDp + if (hasTrack) miniPlayerHeightDp else 0.dp

    // Pre-staged spring entrance for empty-queue -> first-play so MiniPlayer rises cleanly from
    // frame 0 without jump, and never replays when collapsing back from FullNowPlaying.
    val miniEntryShiftPx = with(density) { 48.dp.toPx() }
    val miniEntryOffsetY = remember {
        Animatable(if (hasTrack || reducedMotion) 0f else miniEntryShiftPx)
    }
    LaunchedEffect(hasTrack, reducedMotion, miniEntryShiftPx) {
        if (!hasTrack) {
            miniEntryOffsetY.snapTo(if (reducedMotion) 0f else miniEntryShiftPx)
        } else if (miniEntryOffsetY.value != 0f) {
            if (reducedMotion) {
                miniEntryOffsetY.snapTo(0f)
            } else {
                miniEntryOffsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion = false),
                )
            }
        }
    }

    // Lowest-priority shell BackHandler: returns non-Library root tabs back to Library.
    // Higher-priority handlers (Dialog/Sheet > FullNowPlaying > QueueSheet > MultiSelect > Search >
    // Level-2 Detail > Discover sub-tabs) are registered downstream and intercept first.
    BackHandler(
        enabled = state.selectedTab != MainTab.LIBRARY &&
            !state.showNowPlayingSheet &&
            !state.showQueueSheet,
    ) {
        swipeRowCoordinator.resetAll()
        viewModel.selectTab(MainTab.LIBRARY)
    }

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

    LaunchedEffect(Unit) {
        viewModel.uiEvents.collect { event -> uiEventNotice = event.notice }
    }
    LaunchedEffect(uiEventNotice?.id) {
        val notice = uiEventNotice ?: return@LaunchedEffect
        delay(
            ToastNoticePolicy.durationMs(
                notice.tone,
                hasAction = notice.actionLabel != null,
                messageLength = notice.message.length,
            ),
        )
        if (uiEventNotice?.id == notice.id) {
            uiEventNotice = null
            viewModel.dismissToast(notice.id)
        }
    }

    fun activeListStateFor(tab: MainTab): LazyListState = when (tab) {
        MainTab.LIBRARY -> libraryListState
        MainTab.DISCOVER -> when (state.discoverSubTab) {
            DiscoverSubTab.RECOMMEND -> discoverListState
            DiscoverSubTab.FAVORITES -> discoverFavListState
            DiscoverSubTab.SEARCH -> discoverSearchListState
        }
        MainTab.PLAYLISTS -> playlistsListState
        MainTab.SETTINGS -> settingsListState
    }

    val scrollToTopIfScrolled: (MainTab) -> Boolean = { tab ->
        val targetList = activeListStateFor(tab)
        val isScrolled = targetList.firstVisibleItemIndex > 0 || targetList.firstVisibleItemScrollOffset > 0
        if (isScrolled && targetList.layoutInfo.totalItemsCount > 0) {
            scope.launch { targetList.animateScrollToItem(0) }
            true
        } else {
            false
        }
    }

    val onTabClick: (MainTab) -> Unit = { tab ->
        swipeRowCoordinator.resetAll()
        if (state.selectedTab == tab) {
            when (
                resolveSameTabTapOutcome(
                    tab = tab,
                    selectedPlaylistId = selectedPlaylistId,
                    activeCollectionKey = activeCollectionKey,
                )
            ) {
                SameTabTapOutcome.POP_PLAYLIST_DETAIL -> {
                    haptics.microTick()
                    selectedPlaylistId = null
                }
                SameTabTapOutcome.POP_COLLECTION_DETAIL -> {
                    haptics.microTick()
                    activeCollectionKey = null
                }
                SameTabTapOutcome.SCROLL_TO_TOP -> {
                    if (scrollToTopIfScrolled(tab)) {
                        haptics.microTick()
                    }
                }
            }
        } else {
            haptics.microTick()
            viewModel.selectTab(tab)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(colors = palette.screenGradient)),
    ) {
        when (val coreInit = initState) {
            CoreInitState.Loading -> {
                ColdStartLoadingView()
            }
            is CoreInitState.Error -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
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
                    BiliWavePrimaryButton(
                        text = "重新初始化",
                        onClick = viewModel::retryCoreInit,
                    )
                }
            }
            is CoreInitState.Ready -> CompositionLocalProvider(
                LocalListSwipeGesturesEnabled provides themePref.listSwipeGesturesEnabled,
                LocalSwipeRowCoordinator provides swipeRowCoordinator,
            ) {
                val contentBottomModifier = when {
                    imeVisible -> Modifier.imePadding()
                    anyMultiSelectActive -> Modifier.navigationBarsPadding()
                    else -> Modifier.padding(bottom = effectiveBottomChromeDp)
                }

                PlayerOverlayHost(
                    expanded = state.showNowPlayingSheet && hasTrack,
                    onExpandedChange = { viewModel.setPlayerOverlayExpanded(it) },
                    hasTrack = hasTrack,
                    backgroundContent = { _ ->
                        Box(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .statusBarsPadding()
                                    .then(contentBottomModifier),
                            ) {
                                AnimatedContent(
                                    targetState = state.selectedTab,
                                    transitionSpec = {
                                        BiliWaveMotion.tabEnterTransition(reducedMotion) togetherWith
                                            BiliWaveMotion.tabExitTransition(reducedMotion)
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                    label = "mainTabFadeThrough",
                                ) { tab ->
                                    saveableStateHolder.SaveableStateProvider(tab) {
                                        when (tab) {
                                            MainTab.LIBRARY -> LibraryScreen(
                                                state = state,
                                                currentTrackId = playback.currentTrack?.id,
                                                isPlaying = playback.isPlaying,
                                                isAudioPlaying = playback.isPlaying,
                                                onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                                                listState = libraryListState,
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
                                                collectionProgressFlow = viewModel.collectionProgressMap,
                                                pendingExpandCollectionKey = state.pendingExpandCollectionKey,
                                                onConsumePendingExpandCollectionKey = viewModel::consumePendingExpandCollectionKey,
                                                activeCollectionKey = activeCollectionKey,
                                                onActiveCollectionKeyChange = { activeCollectionKey = it },
                                                onQuickImportClipboardUrl = { url ->
                                                    viewModel.openImportDialog(prefill = url)
                                                    viewModel.resolveImportUrl(url)
                                                },
                                            )
                                            MainTab.DISCOVER -> DiscoverScreen(
                                                state = state,
                                                listState = discoverListState,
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
                                                onSelectFavFolder = { id -> viewModel.selectFavFolder(id) },
                                                onSelectFavFolderItem = { folder -> viewModel.selectFavFolder(folder) },
                                                onSelectFavCategory = viewModel::setFavCategoryFilter,
                                                onOpenBatchSubscribed = viewModel::openBatchSubscribedSheet,
                                                onImportCurrentFavFolderAll = { viewModel.importCurrentFavFolderAll() },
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
                                                isAudioPlaying = playback.isPlaying,
                                                onOpenDirectLogin = {
                                                    viewModel.selectTab(MainTab.SETTINGS)
                                                    viewModel.openQrLogin()
                                                },
                                                onOpenImportLink = {
                                                    viewModel.selectTab(MainTab.LIBRARY)
                                                    viewModel.openImportDialog()
                                                },
                                                onPlayLibraryTrack = { viewModel.playLibraryTrack(it) },
                                            )
                                            MainTab.PLAYLISTS -> PlaylistsScreen(
                                                state = state,
                                                activeQueueSourceId = playback.queue.source
                                                    .takeIf { it.type == QueueSourceType.PLAYLIST }
                                                    ?.id,
                                                currentTrackId = playback.currentTrack?.id,
                                                listState = playlistsListState,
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
                                                onAddTracksToPlaylist = viewModel::addTracksToPlaylist,
                                                onReorderPlaylistTrack = viewModel::reorderPlaylistTrack,
                                                isAudioPlaying = playback.isPlaying,
                                                selectedPlaylistId = selectedPlaylistId,
                                                onSelectPlaylist = { selectedPlaylistId = it },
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
                            }

                            // Compact 58dp NavigationBar: instant hide on IME (zero list relayout),
                            // smooth slide-down in multi-select mode so BatchBar owns the bottom zone.
                            if (!imeVisible) {
                                AnimatedVisibility(
                                    visible = !anyMultiSelectActive,
                                    enter = fadeIn(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
                                        slideInVertically(
                                            animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                                        ) { it },
                                    exit = fadeOut(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
                                        slideOutVertically(
                                            animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                                        ) { it },
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                ) {
                                    BiliWaveCompactNavBar(
                                        selectedTab = state.selectedTab,
                                        onTabClick = onTabClick,
                                        modifier = Modifier.onSizeChanged { size ->
                                            if (size.height > 0) navBarHeightPx = size.height
                                        },
                                    )
                                }
                            }
                        }
                    },
                    miniPlayerContent = { dragMod, _ ->
                        // Instant hide on IME (zero list relayout); smooth collapse on multi-select.
                        if (!imeVisible) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(bottom = navBarHeightDp),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                AnimatedVisibility(
                                    visible = !anyMultiSelectActive,
                                    enter = fadeIn(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
                                        slideInVertically(
                                            animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                                        ) { it },
                                    exit = fadeOut(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
                                        slideOutVertically(
                                            animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                                        ) { it },
                                ) {
                                    MiniPlayerBar(
                                        playback = playback,
                                        progressStateFlow = viewModel.playbackProgress,
                                        onExpand = { viewModel.setPlayerOverlayExpanded(true) },
                                        onTogglePlayPause = { viewModel.playbackController.togglePlayPause() },
                                        onRetry = { viewModel.playbackController.retryCurrentTrack(forceRefresh = true) },
                                        onSkipPrevious = { viewModel.playbackController.skipPrevious() },
                                        onSkipNext = { viewModel.playbackController.skipNext() },
                                        onOpenQueue = { viewModel.openQueueSheet(true) },
                                        modifier = dragMod
                                            .graphicsLayer { translationY = miniEntryOffsetY.value }
                                            .onSizeChanged { size ->
                                                if (size.height > 0) miniPlayerHeightPx = size.height
                                            },
                                    )
                                }
                            }
                        }
                    },
                    fullPlayerContent = { _, onCollapse ->
                        val lyricTrackId = playback.currentTrack?.id
                        FullNowPlayingSheet(
                            playback = playback,
                            progressStateFlow = viewModel.playbackProgress,
                            lyricSearchResults = state.lyricSearchResults,
                            isSearchingLyrics = state.isSearchingLyrics,
                            onDismiss = onCollapse,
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
                    },
                )

                if (state.showQueueSheet) {
                    PlaybackQueueBottomSheet(
                        playback = playback,
                        undoMessage = undoBanner?.message,
                        undoActionLabel = undoBanner?.actionLabel,
                        onUndo = undoBanner?.let { banner -> { viewModel.performUndo(banner.token) } },
                        onDismissUndo = undoBanner?.let { { viewModel.dismissUndo() } },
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
                    ImportMusicBottomSheet(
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
                        onImportWithAutoPlay = { selected, playlistName, customAlbum, autoPlay ->
                            viewModel.importResolvedCandidates(
                                selectedCandidates = selected,
                                newPlaylistName = playlistName,
                                customAlbumTitle = customAlbum,
                                autoPlay = autoPlay,
                            )
                        },
                        onImportLocalAudioUris = { uris ->
                            viewModel.closeImportDialog()
                            viewModel.importLocalAudioUris(uris)
                        },
                        onQuickResolveUrl = { url ->
                            viewModel.updateImportInput(url)
                            viewModel.resolveBilibiliInput(url)
                        },
                        onOpenBatchSubscribed = {
                            viewModel.closeImportDialog()
                            viewModel.openBatchSubscribedSheet()
                        },
                        onToggleSeason = { useSeason ->
                            viewModel.toggleResolvePreviewSeason(useSeason)
                        },
                        onRequestLogin = {
                            viewModel.selectTab(MainTab.SETTINGS)
                            viewModel.openQrLogin()
                        },
                    )
                }

                if (state.batchSubscribed.visible) {
                    BatchSubscribedCollectionsSheet(
                        folders = state.favFolders,
                        state = state.batchSubscribed,
                        onDismiss = viewModel::closeBatchSubscribedSheet,
                        onSelectCategory = viewModel::setBatchSubscribedCategoryFilter,
                        onSearchQueryChange = viewModel::setBatchSubscribedSearchQuery,
                        onToggleSelection = viewModel::toggleBatchSubscribedSelection,
                        onSelectAllVisible = viewModel::selectAllVisibleBatchSubscribed,
                        onClearSelection = viewModel::clearBatchSubscribedSelection,
                        onRefresh = viewModel::refreshBatchSubscribedFolders,
                        onSetGroupAsCollection = viewModel::setBatchSubscribedGroupAsCollection,
                        onSetCreatePlaylist = viewModel::setBatchSubscribedCreatePlaylist,
                        onCancelRemaining = viewModel::requestCancelRemainingBatchSubscribed,
                        onStartImport = viewModel::startBatchSubscribedImport,
                    )
                }

                val pendingUpdate = state.availableUpdate
                if (state.showUpdateDialog && pendingUpdate != null) {
                    AppUpdateBottomSheet(
                        update = pendingUpdate,
                        downloadState = downloadState,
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

        // Dynamic bottom banner stack: independent BiliWaveUndoBanner + BiliWaveToastBanner
        // coexist cleanly without evicting one another (`D-05` / §5.3).
        val bannerModifier = when {
            state.showNowPlayingSheet && hasTrack -> Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 96.dp)
            imeVisible -> Modifier
                .align(Alignment.BottomCenter)
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
            anyMultiSelectActive -> Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 76.dp)
            showBottomChrome -> Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp)
                .padding(bottom = effectiveBottomChromeDp + 12.dp)
            else -> Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        }

        Column(
            modifier = bannerModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BiliWaveToastBanner(
                notice = if (state.showQueueSheet) null else (uiEventNotice ?: state.toastNotice),
                onDismiss = {
                    if (uiEventNotice != null) {
                        val id = uiEventNotice?.id
                        uiEventNotice = null
                        if (id != null) viewModel.dismissToast(id) else viewModel.clearToast()
                    } else {
                        viewModel.clearToast()
                    }
                },
                onAction = { id -> viewModel.performToastAction(id) },
            )
            BiliWaveUndoBanner(
                state = if (state.showQueueSheet) null else undoBanner?.toComponentState(),
                onUndo = viewModel::performUndo,
                onDismiss = viewModel::dismissUndo,
            )
        }
    }
}

/**
 * Edge-to-Edge cold-start placeholder (`§3.1`): stays visually quiet for the first 250ms to
 * avoid spinner flashes on fast startups, then displays [LibrarySkeletonList] if initialization
 * takes longer.
 */
@Composable
private fun ColdStartLoadingView() {
    val palette = BiliWaveTheme.colors
    var showSkeleton by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(COLD_START_SKELETON_DELAY_MS)
        showSkeleton = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal, vertical = 16.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        AnimatedVisibility(
            visible = showSkeleton,
            enter = fadeIn(animationSpec = BiliWaveMotion.effectQuickSpec(LocalReducedMotion.current)),
            exit = fadeOut(animationSpec = BiliWaveMotion.effectQuickSpec(LocalReducedMotion.current)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "曲库",
                    style = MaterialTheme.typography.headlineLarge,
                    color = palette.textPrimary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "正在加载本地曲库与音频核心…",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                Spacer(modifier = Modifier.height(14.dp))
                LibrarySkeletonList()
            }
        }
    }
}

/**
 * Custom compact 58dp bottom navigation bar (`BiliWave 3.0` §3.1 / `D-02 = A` / `V-05` / `V-08`).
 *
 * - Content height `58.dp` + `navigationBarsPadding()` + `0.5dp` hairline top divider.
 * - Uses `palette.surfaceElevated` container and high-contrast `palette.navSelectedContent`
 *   paired with a slim `brandSoftContainer` active indicator pill (`>= 6.67:1` in light mode).
 * - Guarantees `>= 48.dp` vertical touch target per tab.
 */
@Composable
private fun BiliWaveCompactNavBar(
    selectedTab: MainTab,
    onTabClick: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = palette.surfaceElevated,
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = palette.borderHairline,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(58.dp)
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MainTab.entries.forEach { tab ->
                    val isSelected = selectedTab == tab
                    val contentColor = if (isSelected) palette.navSelectedContent else palette.textMuted
                    val interactionSource = remember(tab) { MutableInteractionSource() }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                            .semantics { selected = isSelected }
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onTabClick(tab) },
                            )
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(48.dp)
                                .height(26.dp)
                                .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                .then(
                                    if (isSelected) {
                                        Modifier.background(palette.brandSoftContainer)
                                    } else {
                                        Modifier
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = when (tab) {
                                    MainTab.LIBRARY -> Icons.Rounded.LibraryMusic
                                    MainTab.DISCOVER -> Icons.Rounded.Explore
                                    MainTab.PLAYLISTS -> Icons.AutoMirrored.Rounded.QueueMusic
                                    MainTab.SETTINGS -> Icons.Rounded.Settings
                                },
                                contentDescription = tab.labelZh,
                                tint = contentColor,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = tab.labelZh,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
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
