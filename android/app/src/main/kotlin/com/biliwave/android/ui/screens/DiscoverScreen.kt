package com.biliwave.android.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.DiscoverRecommendMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.SearchSortOrder
import com.biliwave.android.core.ShareUrlExtractor
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.UpSortOrder
import com.biliwave.android.core.findLibraryTrackFor
import com.biliwave.android.core.identityKey
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.DiscoverSubTab
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.BiliWaveCircleIconButton
import com.biliwave.android.ui.components.BiliWaveEmptyState
import com.biliwave.android.ui.components.BiliWaveFeaturedMediaCard
import com.biliwave.android.ui.components.BiliWaveFilterChip
import com.biliwave.android.ui.components.BiliWaveMediaRow
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePlayPillButton
import com.biliwave.android.ui.components.BiliWaveSearchBar
import com.biliwave.android.ui.components.BiliWaveSegmentedControl
import com.biliwave.android.ui.components.BiliWaveTopBar
import com.biliwave.android.ui.components.DiscoverSkeletonList
import com.biliwave.android.ui.components.DrawerMetaBadge
import com.biliwave.android.ui.components.DrawerQuickActionTile
import com.biliwave.android.ui.components.DrawerSheetActionRow
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import java.util.Locale
import kotlin.math.abs

private val SEARCH_QUICK_MOOD_CHIPS = listOf(
    "Hi-Res 现场",
    "钢琴纯音乐",
    "二次元燃曲",
    "国风翻唱",
    "爵士助眠",
)

/**
 * BUG-12：判断发现条目是否正是当前播放/试听曲目。
 */
internal fun isDiscoverItemPlaying(item: DiscoverItem, currentPlayingTrack: TrackItem?): Boolean {
    val track = currentPlayingTrack ?: return false
    if (item.bvid.isBlank() || track.bvid.isBlank() || track.bvid != item.bvid) return false
    if (item.cid <= 0L) return true
    return track.cid == item.cid
}

/**
 * BUG-12：发现条目副标题去重。
 * 标题旁已展示「精选 UP」胶囊时（`tag` 含「精选」或「优先」），副标题末尾不再重复拼接 `tag`。
 */
internal fun formatDiscoverSubtitle(item: DiscoverItem): String {
    val segments = mutableListOf<String>()
    if (item.artist.isNotBlank()) segments += item.artist
    if (item.duration > 0L) segments += formatMs(item.duration * 1000L)
    val playCountText = formatPlayCount(item.playCount)
    if (playCountText.isNotEmpty()) segments += playCountText
    if (item.tag.isNotBlank() && !item.tag.contains("精选") && !item.tag.contains("优先")) {
        segments += item.tag
    }
    return segments.joinToString(" · ")
}

private fun formatDiscoverRowMeta(item: DiscoverItem): String {
    val segments = mutableListOf<String>()
    if (item.artist.isNotBlank()) segments += item.artist
    val playCountText = formatPlayCount(item.playCount)
    if (playCountText.isNotEmpty()) segments += playCountText
    if (item.tag.isNotBlank() && !item.tag.contains("精选") && !item.tag.contains("优先")) {
        segments += item.tag
    }
    return segments.joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    state: BiliWaveUiState,
    listState: LazyListState = rememberLazyListState(),
    onSwipeActive: (String, Boolean) -> Unit = { _, _ -> },
    onSelectSubTab: (DiscoverSubTab) -> Unit,
    onUpdateSearchQuery: (String) -> Unit,
    onClearSearchQuery: () -> Unit,
    onRunSearch: () -> Unit,
    onLoadMoreSearch: () -> Unit,
    onSelectSearchSortOrder: (SearchSortOrder) -> Unit,
    onSearchHistoryClick: (String) -> Unit,
    onRemoveSearchHistory: (String) -> Unit,
    onClearSearchHistory: () -> Unit,
    onSelectDiscoverMode: (DiscoverRecommendMode) -> Unit,
    onSelectUpFilter: (String) -> Unit,
    onSelectUpSortOrder: (UpSortOrder) -> Unit,
    onAddPriorityUp: (String) -> Unit,
    onDeletePriorityUp: (Long) -> Unit,
    onRefreshDiscover: () -> Unit,
    onNextDiscoverBatch: () -> Unit = onRefreshDiscover,
    onLoadMoreDiscover: () -> Unit,
    onSelectFavFolder: (Long) -> Unit,
    onRefreshFavorites: () -> Unit,
    onLoadMoreFavItems: () -> Unit,
    onGoToSettingsLogin: () -> Unit,
    onPlayDiscoverItem: (DiscoverItem, List<DiscoverItem>, String) -> Unit,
    onPlayDiscoverAll: (List<DiscoverItem>, String) -> Unit,
    onAddDiscoverItem: (DiscoverItem) -> Unit,
    onToggleDiscoverFavorite: (DiscoverItem) -> Unit,
    onPlayNextDiscoverItem: (DiscoverItem) -> Unit,
    onAppendDiscoverItemToQueue: (DiscoverItem) -> Unit,
    onAddDiscoverItemToPlaylist: (DiscoverItem, PlaylistItem) -> Unit,
    onCreatePlaylistAndAddDiscoverItem: (DiscoverItem, String) -> Unit,
    onResolveDiscoverSelection: (String) -> Unit,
    onToggleFavSelectionMode: (Boolean) -> Unit,
    onToggleFavItemSelected: (DiscoverItem) -> Unit,
    onSelectAllFavItemsOnPage: () -> Unit,
    onClearFavSelection: () -> Unit = {},
    onImportSelectedFavItems: (Boolean) -> Unit,
    recommendListState: LazyListState = listState,
    favoritesListState: LazyListState = rememberLazyListState(),
    searchListState: LazyListState = rememberLazyListState(),
    currentPlayingTrack: TrackItem? = null,
    onFavBatchBarVisibleChanged: (Boolean) -> Unit = {},
) {
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current

    var drawerItem by remember { mutableStateOf<DiscoverItem?>(null) }
    var pickerItem by remember { mutableStateOf<DiscoverItem?>(null) }
    var showUpManager by rememberSaveable { mutableStateOf(false) }
    var upInput by rememberSaveable { mutableStateOf("") }
    var autoCreateFavPlaylist by rememberSaveable { mutableStateOf(false) }

    val rawItems = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverItems
        DiscoverSubTab.FAVORITES -> state.favItems
        DiscoverSubTab.SEARCH -> state.searchResults
    }
    // AU-11: Deduplicate by stable (bvid, cid) so LazyColumn keys need no positional index.
    val items = remember(rawItems) {
        rawItems.distinctBy { it.identityKey() }
    }
    val isLoading = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.isLoadingDiscover
        DiscoverSubTab.FAVORITES -> state.isLoadingFav
        DiscoverSubTab.SEARCH -> state.isSearching
    }
    val pageError = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverError
        DiscoverSubTab.FAVORITES -> if (state.favItems.isEmpty()) state.favError else null
        DiscoverSubTab.SEARCH -> if (state.searchResults.isEmpty()) state.searchError else null
    }
    val loadMoreError = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverLoadMoreError
        DiscoverSubTab.FAVORITES -> if (state.favItems.isNotEmpty()) state.favError else null
        DiscoverSubTab.SEARCH -> if (state.searchResults.isNotEmpty()) state.searchError else null
    }
    val hasMore = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.hasMoreDiscover
        DiscoverSubTab.FAVORITES -> state.hasMoreFav
        DiscoverSubTab.SEARCH -> state.hasMoreSearch
    }
    val onLoadMore: () -> Unit = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> onLoadMoreDiscover
        DiscoverSubTab.FAVORITES -> onLoadMoreFavItems
        DiscoverSubTab.SEARCH -> onLoadMoreSearch
    }
    val onPullRefresh: () -> Unit = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> onRefreshDiscover
        DiscoverSubTab.FAVORITES -> onRefreshFavorites
        DiscoverSubTab.SEARCH -> {
            { if (state.searchQuery.isNotBlank()) onRunSearch() }
        }
    }
    val sourceLabel = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> {
            val mode = state.discoverMode
            val upName = if (mode == DiscoverRecommendMode.UPS) {
                state.settings.priorityUps
                    .firstOrNull { it.mid.toString() == state.selectedUpMid }
                    ?.name
            } else {
                null
            }
            if (upName != null) "发现 · ${mode.labelZh} · $upName" else "发现 · ${mode.labelZh}"
        }
        DiscoverSubTab.FAVORITES -> {
            val folder = state.favFolders
                .firstOrNull { it.id == state.selectedFavFolderId }
                ?.title
                ?.takeIf { it.isNotBlank() }
            "收藏夹：${folder ?: "收藏夹"}"
        }
        DiscoverSubTab.SEARCH -> "搜索：${state.searchQuery.trim()}"
    }

    val activeListState = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> recommendListState
        DiscoverSubTab.FAVORITES -> favoritesListState
        DiscoverSubTab.SEARCH -> searchListState
    }
    val favBatchBarVisible = state.discoverSubTab == DiscoverSubTab.FAVORITES && state.favSelectionMode

    LaunchedEffect(favBatchBarVisible) {
        onFavBatchBarVisibleChanged(favBatchBarVisible)
    }
    DisposableEffect(Unit) {
        onDispose { onFavBatchBarVisibleChanged(false) }
    }

    LaunchedEffect(state.discoverMode, state.selectedUpMid, state.upSortOrder) {
        if (recommendListState.layoutInfo.totalItemsCount > 0) recommendListState.scrollToItem(0)
    }
    LaunchedEffect(state.selectedFavFolderId) {
        if (favoritesListState.layoutInfo.totalItemsCount > 0) favoritesListState.scrollToItem(0)
    }
    LaunchedEffect(state.searchSortOrder) {
        if (searchListState.layoutInfo.totalItemsCount > 0) searchListState.scrollToItem(0)
    }

    // Automatic pagination: load the next page when the user is within the last 3-4 items.
    val shouldLoadMore by remember(activeListState) {
        derivedStateOf {
            val info = activeListState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(
        shouldLoadMore,
        items.size,
        isLoading,
        hasMore,
        pageError,
        loadMoreError,
        state.discoverSubTab,
        activeListState,
    ) {
        if (
            shouldLoadMore &&
            items.isNotEmpty() &&
            !isLoading &&
            hasMore &&
            pageError == null &&
            loadMoreError == null
        ) {
            onLoadMore()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        if (favBatchBarVisible) {
            val selectableFavItems = items.filter { state.tracks.findLibraryTrackFor(it) == null }
            val allPageSelected = selectableFavItems.isNotEmpty() &&
                selectableFavItems.all { it.identityKey() in state.favSelectedKeys }
            BiliWaveMultiSelectTopBar(
                selectedCount = state.favSelectedKeys.size,
                allSelected = allPageSelected,
                onToggleSelectAll = {
                    if (allPageSelected) {
                        // AU-16: Direct single-shot clearFavSelection instead of N-loop toggles.
                        onClearFavSelection()
                    } else {
                        onSelectAllFavItemsOnPage()
                    }
                },
                onDone = { onToggleFavSelectionMode(false) },
            )
        } else {
            // Clean single contextual action on Favorites; no redundant top-bar refresh buttons.
            BiliWaveTopBar(title = "发现") {
                if (state.discoverSubTab == DiscoverSubTab.FAVORITES && state.favItems.isNotEmpty()) {
                    IconButton(
                        onClick = { onToggleFavSelectionMode(true) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = "批量导入收藏夹",
                            tint = palette.accentInfo,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        BiliWaveSegmentedControl(
            options = DiscoverSubTab.entries.map { it.labelZh },
            selectedIndex = state.discoverSubTab.ordinal,
            onSelect = { idx -> onSelectSubTab(DiscoverSubTab.entries[idx]) },
        )
        Spacer(modifier = Modifier.height(10.dp))

        when (state.discoverSubTab) {
            DiscoverSubTab.SEARCH -> {
                SearchQueryHeader(
                    state = state,
                    onUpdateSearchQuery = onUpdateSearchQuery,
                    onClearSearchQuery = onClearSearchQuery,
                    onRunSearch = onRunSearch,
                    onResolveDiscoverSelection = onResolveDiscoverSelection,
                )
                Spacer(modifier = Modifier.height(8.dp))

                if (state.searchQuery.isBlank()) {
                    SearchBlankDiscoveryPanel(
                        history = state.searchHistory,
                        onSelectTerm = onSearchHistoryClick,
                        onRemoveHistory = onRemoveSearchHistory,
                        onClearHistory = onClearSearchHistory,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                } else {
                    DiscoverFeedList(
                        state = state,
                        items = items,
                        isLoading = isLoading,
                        pageError = pageError,
                        loadMoreError = loadMoreError,
                        hasMore = hasMore,
                        sourceLabel = sourceLabel,
                        listState = activeListState,
                        currentPlayingTrack = currentPlayingTrack,
                        onSwipeActive = onSwipeActive,
                        onPlayItem = onPlayDiscoverItem,
                        onPlayAll = onPlayDiscoverAll,
                        onAddItem = onAddDiscoverItem,
                        onOpenDrawer = { drawerItem = it },
                        onSelectRecommendMode = onSelectDiscoverMode,
                        onSelectUpFilter = onSelectUpFilter,
                        onSelectUpSortOrder = onSelectUpSortOrder,
                        onOpenUpManager = { showUpManager = true },
                        onSelectFavFolder = onSelectFavFolder,
                        onToggleFavSelectionMode = onToggleFavSelectionMode,
                        onSelectSearchSortOrder = onSelectSearchSortOrder,
                        onToggleFavItemSelected = onToggleFavItemSelected,
                        onRefresh = onPullRefresh,
                        onNextBatch = onNextDiscoverBatch,
                        onLoadMore = onLoadMore,
                        onPlayNext = onPlayNextDiscoverItem,
                        onSwipeEndToStart = { item, inLibrary ->
                            if (inLibrary) pickerItem = item else onAddDiscoverItem(item)
                        },
                        onGoToSettingsLogin = onGoToSettingsLogin,
                        onRunSearch = onRunSearch,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            DiscoverSubTab.RECOMMEND, DiscoverSubTab.FAVORITES -> {
                DiscoverFeedList(
                    state = state,
                    items = items,
                    isLoading = isLoading,
                    pageError = pageError,
                    loadMoreError = loadMoreError,
                    hasMore = hasMore,
                    sourceLabel = sourceLabel,
                    listState = activeListState,
                    currentPlayingTrack = currentPlayingTrack,
                    onSwipeActive = onSwipeActive,
                    onPlayItem = onPlayDiscoverItem,
                    onPlayAll = onPlayDiscoverAll,
                    onAddItem = onAddDiscoverItem,
                    onOpenDrawer = { drawerItem = it },
                    onSelectRecommendMode = onSelectDiscoverMode,
                    onSelectUpFilter = onSelectUpFilter,
                    onSelectUpSortOrder = onSelectUpSortOrder,
                    onOpenUpManager = { showUpManager = true },
                    onSelectFavFolder = onSelectFavFolder,
                    onToggleFavSelectionMode = onToggleFavSelectionMode,
                    onSelectSearchSortOrder = onSelectSearchSortOrder,
                    onToggleFavItemSelected = onToggleFavItemSelected,
                    onRefresh = onPullRefresh,
                    onNextBatch = onNextDiscoverBatch,
                    onLoadMore = onLoadMore,
                    onPlayNext = onPlayNextDiscoverItem,
                    onSwipeEndToStart = { item, inLibrary ->
                        if (inLibrary) pickerItem = item else onAddDiscoverItem(item)
                    },
                    onGoToSettingsLogin = onGoToSettingsLogin,
                    onRunSearch = onRunSearch,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (favBatchBarVisible) {
            Spacer(modifier = Modifier.height(8.dp))
            SoftCardContainer(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = BiliWaveRadius.Md,
                highlighted = true,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BiliWaveFilterChip(
                        text = "建同名歌单",
                        selected = autoCreateFavPlaylist,
                        leadingIcon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        onClick = { autoCreateFavPlaylist = !autoCreateFavPlaylist },
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Button(
                        onClick = { onImportSelectedFavItems(autoCreateFavPlaylist) },
                        enabled = state.favSelectedKeys.isNotEmpty() && !state.isLoadingFav,
                        modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Text("导入选中 (${state.favSelectedKeys.size})")
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }

    val drawer = drawerItem
    if (drawer != null) {
        val existing = state.tracks.findLibraryTrackFor(drawer)
        val inLibrary = existing != null
        val drawerPlaying = isDiscoverItemPlaying(drawer, currentPlayingTrack)
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        BiliWaveModalSheet(
            onDismissRequest = { drawerItem = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = drawer.cover,
                        sizeDp = 52,
                        cornerRadiusDp = 12,
                        contentDescription = drawer.title,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = drawer.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (drawerPlaying) {
                                DrawerMetaBadge("播放中", palette.brandPrimary)
                            }
                        }
                        Text(
                            text = buildString {
                                append(drawer.artist)
                                if (drawer.duration > 0L) {
                                    if (isNotEmpty()) append(" · ")
                                    append(formatMs(drawer.duration * 1000L))
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DrawerQuickActionTile(
                        label = "立即试听",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayDiscoverItem(drawer, items, sourceLabel)
                        drawerItem = null
                    }
                    DrawerQuickActionTile(
                        label = "下一首",
                        icon = Icons.Rounded.SkipNext,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayNextDiscoverItem(drawer)
                        drawerItem = null
                    }
                    DrawerQuickActionTile(
                        label = if (inLibrary) "已在曲库" else "加入曲库",
                        icon = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                        tint = if (inLibrary) palette.accentSuccess else palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAddDiscoverItem(drawer)
                        drawerItem = null
                    }
                    DrawerQuickActionTile(
                        label = if (existing?.favorite == true) "已收藏" else "收藏",
                        icon = if (existing?.favorite == true) {
                            Icons.Rounded.Favorite
                        } else {
                            Icons.Rounded.FavoriteBorder
                        },
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        onToggleDiscoverFavorite(drawer)
                        drawerItem = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = palette.borderSubtle,
                )

                DrawerSheetActionRow(
                    label = "加入播放队列",
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    tint = palette.accentInfo,
                ) {
                    onAppendDiscoverItemToQueue(drawer)
                    drawerItem = null
                }
                DrawerSheetActionRow(
                    label = "加入歌单…",
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    tint = palette.accentInfo,
                ) {
                    pickerItem = drawer
                    drawerItem = null
                }
                DrawerSheetActionRow(
                    label = "解析分 P 选集",
                    icon = Icons.Rounded.Search,
                    tint = palette.accentInfo,
                ) {
                    onResolveDiscoverSelection(
                        drawer.sourceUrl.ifBlank { "https://www.bilibili.com/video/${drawer.bvid}" },
                    )
                    drawerItem = null
                }
                DrawerSheetActionRow(
                    label = "浏览器打开原视频",
                    icon = Icons.Rounded.OpenInBrowser,
                    tint = palette.textSecondary,
                ) {
                    openExternalUrl(
                        context,
                        drawer.sourceUrl.ifBlank { "https://www.bilibili.com/video/${drawer.bvid}" },
                    )
                    drawerItem = null
                }
            }
        }
    }

    pickerItem?.let { item ->
        AddToPlaylistDialog(
            trackTitle = item.title,
            playlists = state.playlists,
            existingTrackId = state.tracks.findLibraryTrackFor(item)?.id,
            onDismiss = { pickerItem = null },
            onSelectPlaylist = { playlist ->
                onAddDiscoverItemToPlaylist(item, playlist)
                pickerItem = null
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAddDiscoverItem(item, name)
                pickerItem = null
            },
        )
    }

    if (showUpManager) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        BiliWaveModalSheet(
            onDismissRequest = { showUpManager = false },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "管理优先 UP",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = upInput,
                        onValueChange = { upInput = it },
                        label = { Text("粘贴空间链接或数字 UID") },
                        singleLine = true,
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val clean = upInput.trim()
                            if (clean.isNotEmpty()) {
                                onAddPriorityUp(clean)
                                upInput = ""
                            }
                        },
                        enabled = upInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("添加")
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(state.settings.priorityUps, key = { _, up -> up.mid }) { index, up ->
                        if (index > 0) {
                            HorizontalDivider(color = palette.borderSubtle)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = up.name.ifBlank { "UP ${up.mid}" },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "UID ${up.mid}" + if (up.tag.isNotBlank()) " · ${up.tag}" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BiliWaveCircleIconButton(
                                icon = Icons.Rounded.Delete,
                                contentDescription = "移除 UP ${up.name}",
                                tint = palette.accentError,
                                onClick = { onDeletePriorityUp(up.mid) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 搜索栏 + BV 链接探测卡片。 */
@Composable
private fun SearchQueryHeader(
    state: BiliWaveUiState,
    onUpdateSearchQuery: (String) -> Unit,
    onClearSearchQuery: () -> Unit,
    onRunSearch: () -> Unit,
    onResolveDiscoverSelection: (String) -> Unit,
) {
    val palette = BiliWaveTheme.colors

    BiliWaveSearchBar(
        value = state.searchQuery,
        onValueChange = onUpdateSearchQuery,
        placeholder = "搜索歌名、歌手、UP 主或 BV 号",
        onSearch = onRunSearch,
        onClear = onClearSearchQuery,
        showSearchActionButton = true,
        searchEnabled = !state.isSearching,
    )

    val detected = ShareUrlExtractor.extract(state.searchQuery)
    if (detected != null) {
        Spacer(modifier = Modifier.height(8.dp))
        SoftCardContainer(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = BiliWaveRadius.Sm,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "检测到 B 站视频链接",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accentInfo,
                    )
                    Text(
                        text = detected,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = { onResolveDiscoverSelection(detected) }) {
                    Text("解析分 P 选集")
                }
            }
        }
    }
}

/** 搜索空白态：最近搜索历史胶囊 + 快捷音乐风格/情绪标签。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchBlankDiscoveryPanel(
    history: List<String>,
    onSelectTerm: (String) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (history.isNotEmpty()) {
            item(key = "search_history_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "最近搜索",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onClearHistory) {
                            Text("清空")
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        history.forEach { term ->
                            SearchHistoryPill(
                                term = term,
                                onClick = { onSelectTerm(term) },
                                onRemove = { onRemoveHistory(term) },
                            )
                        }
                    }
                }
            }
        }

        item(key = "search_mood_section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "音乐氛围与风格直达",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SEARCH_QUICK_MOOD_CHIPS.forEach { mood ->
                        BiliWaveFilterChip(
                            text = mood,
                            selected = false,
                            leadingIcon = Icons.Rounded.Search,
                            onClick = { onSelectTerm(mood) },
                        )
                    }
                }
            }
        }
    }
}

/** 紧凑搜索历史药丸（40dp 高度 + 36dp/44dp 舒适删除热区）。 */
@Composable
private fun SearchHistoryPill(
    term: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Surface(
        shape = RoundedCornerShape(BiliWaveRadius.Full),
        color = palette.surfaceSubtle,
        border = BorderStroke(0.5.dp, palette.borderSubtle),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 38.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = term,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clickable(onClick = onClick)
                    .padding(start = 12.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "删除搜索历史 $term",
                    tint = palette.textMuted,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/**
 * 发现结果列表：支持 16:10 精选横滑卡、76×48dp 媒体行、Shimmer 骨架屏、独立首屏/翻页错误重试与防手势冲突。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun DiscoverFeedList(
    state: BiliWaveUiState,
    items: List<DiscoverItem>,
    isLoading: Boolean,
    pageError: String?,
    loadMoreError: String?,
    hasMore: Boolean,
    sourceLabel: String,
    listState: LazyListState,
    currentPlayingTrack: TrackItem?,
    onSwipeActive: (String, Boolean) -> Unit,
    onPlayItem: (DiscoverItem, List<DiscoverItem>, String) -> Unit,
    onPlayAll: (List<DiscoverItem>, String) -> Unit,
    onAddItem: (DiscoverItem) -> Unit,
    onOpenDrawer: (DiscoverItem) -> Unit,
    onSelectRecommendMode: (DiscoverRecommendMode) -> Unit,
    onSelectUpFilter: (String) -> Unit,
    onSelectUpSortOrder: (UpSortOrder) -> Unit,
    onOpenUpManager: () -> Unit,
    onSelectFavFolder: (Long) -> Unit,
    onToggleFavSelectionMode: (Boolean) -> Unit,
    onSelectSearchSortOrder: (SearchSortOrder) -> Unit,
    onToggleFavItemSelected: (DiscoverItem) -> Unit,
    onRefresh: () -> Unit,
    onNextBatch: () -> Unit,
    onLoadMore: () -> Unit,
    onPlayNext: (DiscoverItem) -> Unit,
    onSwipeEndToStart: (DiscoverItem, Boolean) -> Unit,
    onGoToSettingsLogin: () -> Unit,
    onRunSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val subTab = state.discoverSubTab
    val selectionMode = subTab == DiscoverSubTab.FAVORITES && state.favSelectionMode

    // Featured horizontal rail for the top 5 items on Recommend sub-tab when enough items exist.
    val showFeaturedRail = subTab == DiscoverSubTab.RECOMMEND && items.size >= 3
    val featuredItems = remember(items, showFeaturedRail) {
        if (showFeaturedRail) items.take(5) else emptyList()
    }
    val listItems = remember(items, showFeaturedRail) {
        if (showFeaturedRail) items.drop(featuredItems.size) else items
    }

    // LD-11: isRefreshing = isLoading (never gate on items.isNotEmpty() so empty/error pull-to-refresh works!).
    PullToRefreshBox(
        isRefreshing = isLoading,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (subTab == DiscoverSubTab.RECOMMEND) {
                item(key = "recommend_channel_bar", contentType = "recommend_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = PaddingValues(end = 6.dp),
                        ) {
                            items(DiscoverRecommendMode.entries, key = { it.name }) { mode ->
                                BiliWaveFilterChip(
                                    text = mode.labelZh,
                                    selected = state.discoverMode == mode,
                                    onClick = { onSelectRecommendMode(mode) },
                                )
                            }
                        }
                        BiliWavePlayPillButton(
                            text = "试听",
                            enabled = items.isNotEmpty(),
                            onClick = { onPlayAll(items, sourceLabel) },
                        )
                        // LD-11: "换一批" explicitly advances discoverPage via nextDiscoverBatch().
                        BiliWaveCircleIconButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "换一批",
                            tint = palette.accentInfo,
                            enabled = !isLoading,
                            sizeDp = 34,
                            onClick = onNextBatch,
                        )
                    }
                }

                if (state.discoverMode == DiscoverRecommendMode.UPS) {
                    item(key = "recommend_up_bar", contentType = "recommend_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                contentPadding = PaddingValues(end = 6.dp),
                            ) {
                                item(key = "up_all") {
                                    BiliWaveFilterChip(
                                        text = "全部(${state.settings.priorityUps.size})",
                                        selected = state.selectedUpMid == "all",
                                        onClick = { onSelectUpFilter("all") },
                                    )
                                }
                                items(state.settings.priorityUps, key = { "up_${it.mid}" }) { up ->
                                    BiliWaveFilterChip(
                                        text = up.name.ifBlank { "UP ${up.mid}" },
                                        selected = state.selectedUpMid == up.mid.toString(),
                                        onClick = { onSelectUpFilter(up.mid.toString()) },
                                    )
                                }
                                item(key = "up_manage") {
                                    BiliWaveFilterChip(
                                        text = "管理",
                                        selected = false,
                                        leadingIcon = Icons.Rounded.Add,
                                        onClick = onOpenUpManager,
                                    )
                                }
                            }
                            BiliWaveFilterChip(
                                text = state.upSortOrder.labelZh,
                                selected = false,
                                leadingIcon = Icons.Rounded.SwapVert,
                                onClick = {
                                    onSelectUpSortOrder(
                                        if (state.upSortOrder == UpSortOrder.CLICK) {
                                            UpSortOrder.PUBDATE
                                        } else {
                                            UpSortOrder.CLICK
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }

            if (subTab == DiscoverSubTab.FAVORITES) {
                if (state.favFolders.isNotEmpty()) {
                    item(key = "fav_folder_bar", contentType = "fav_header") {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(state.favFolders, key = { it.id }) { folder ->
                                val selected = folder.id == state.selectedFavFolderId
                                Surface(
                                    shape = RoundedCornerShape(BiliWaveRadius.Md),
                                    color = if (selected) palette.brandSoftContainer else palette.surfaceBase,
                                    border = BorderStroke(
                                        width = if (selected) 1.dp else 0.75.dp,
                                        color = if (selected) palette.brandPrimary else palette.borderHairline,
                                    ),
                                    shadowElevation = if (selected) 0.dp else palette.cardElevation,
                                    onClick = { onSelectFavFolder(folder.id) },
                                    modifier = Modifier.widthIn(min = 112.dp, max = 180.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = folder.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (selected) palette.onBrandSoft else palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${folder.mediaCount} 个内容",
                                            style = BiliWaveTextStyles.numericLabel,
                                            color = if (selected) {
                                                palette.onBrandSoft.copy(alpha = 0.82f)
                                            } else {
                                                palette.textSecondary
                                            },
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (items.isNotEmpty() && !state.favSelectionMode) {
                    item(key = "fav_action_bar", contentType = "fav_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BiliWavePlayPillButton(
                                text = "试听全部",
                                onClick = { onPlayAll(items, sourceLabel) },
                            )
                            BiliWaveFilterChip(
                                text = "批量导入",
                                selected = false,
                                leadingIcon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                onClick = { onToggleFavSelectionMode(true) },
                            )
                        }
                    }
                }
            }

            if (subTab == DiscoverSubTab.SEARCH && state.hasSearched) {
                item(key = "search_sort_bar", contentType = "search_header") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(SearchSortOrder.entries, key = { it.name }) { order ->
                            BiliWaveFilterChip(
                                text = order.labelZh,
                                selected = state.searchSortOrder == order,
                                onClick = { onSelectSearchSortOrder(order) },
                            )
                        }
                    }
                }
            }

            // LD-12: Separate page-1 refresh error (retry -> onRefresh) from pagination error (retry -> onLoadMore).
            if (pageError != null && items.isNotEmpty()) {
                item(key = "inline_page_error_${subTab.name}", contentType = "inline_error") {
                    InlineDiscoverErrorRow(
                        message = "刷新失败：$pageError",
                        onRetry = onRefresh,
                    )
                }
            }

            when {
                subTab == DiscoverSubTab.FAVORITES &&
                    !state.settings.hasCookie &&
                    items.isEmpty() -> {
                    item(key = "fav_login_state", contentType = "status") {
                        DiscoverEmptyStateItem(
                            icon = Icons.Rounded.FolderSpecial,
                            iconTint = palette.accentInfo,
                            title = "登录查看个人收藏夹",
                            subtitle = "登录 B 站账号后，即可同步你的收藏夹并一键导入曲库。",
                            actionLabel = "前往设置登录",
                            onAction = onGoToSettingsLogin,
                        )
                    }
                }

                items.isEmpty() && isLoading -> {
                    item(key = "skeleton_state_${subTab.name}", contentType = "skeleton") {
                        DiscoverSkeletonList(showFeaturedRail = subTab == DiscoverSubTab.RECOMMEND)
                    }
                }

                items.isEmpty() && pageError != null -> {
                    item(key = "error_state_${subTab.name}", contentType = "status") {
                        DiscoverEmptyStateItem(
                            icon = Icons.Rounded.CloudOff,
                            iconTint = palette.accentError,
                            title = "网络连接或上游加载失败",
                            subtitle = pageError,
                            actionLabel = "重新加载",
                            onAction = onRefresh,
                        )
                    }
                }

                items.isEmpty() -> {
                    item(key = "empty_state_${subTab.name}", contentType = "status") {
                        when (subTab) {
                            DiscoverSubTab.SEARCH -> DiscoverEmptyStateItem(
                                icon = Icons.Rounded.Search,
                                iconTint = palette.accentInfo,
                                title = if (state.hasSearched) "未找到匹配结果" else "搜索 B 站音乐",
                                subtitle = if (state.hasSearched) {
                                    "未找到相关 B 站音乐视频，可尝试简化歌名、歌手或直接输入 BV 号。"
                                } else {
                                    "输入歌曲名、歌手、UP 主或 BV 号，按键盘搜索键开始查找。"
                                },
                                actionLabel = if (state.hasSearched && state.searchQuery.isNotBlank()) {
                                    "重试搜索"
                                } else {
                                    null
                                },
                                onAction = if (state.hasSearched && state.searchQuery.isNotBlank()) {
                                    onRunSearch
                                } else {
                                    null
                                },
                            )
                            DiscoverSubTab.FAVORITES -> DiscoverEmptyStateItem(
                                icon = Icons.Rounded.FolderSpecial,
                                iconTint = palette.accentInfo,
                                title = "当前收藏夹暂无可播放视频",
                                subtitle = "可以切换其他收藏夹，或下拉页面重新拉取最新内容。",
                                actionLabel = "刷新收藏夹",
                                onAction = onRefresh,
                            )
                            DiscoverSubTab.RECOMMEND -> DiscoverEmptyStateItem(
                                icon = Icons.Rounded.Explore,
                                iconTint = palette.brandPrimary,
                                title = "暂无推荐音乐",
                                subtitle = "下拉页面或点击「换一批」重新拉取精选音乐 UP 推荐流。",
                                actionLabel = "刷新推荐",
                                onAction = onRefresh,
                            )
                        }
                    }
                }

                else -> {
                    if (showFeaturedRail && featuredItems.isNotEmpty()) {
                        item(key = "recommend_featured_rail", contentType = "featured_rail") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "精选推荐",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = "第 ${state.discoverPage} 批",
                                        style = BiliWaveTextStyles.numericLabel,
                                        color = palette.textMuted,
                                    )
                                }
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(
                                        items = featuredItems,
                                        key = { "featured_${it.bvid}_${it.cid}" },
                                    ) { item ->
                                        BiliWaveFeaturedMediaCard(
                                            title = item.title,
                                            subtitle = formatDiscoverRowMeta(item).ifBlank { item.artist },
                                            coverUrl = item.cover,
                                            durationLabel = item.duration.takeIf { it > 0L }
                                                ?.let { formatMs(it * 1000L) },
                                            isPlaying = isDiscoverItemPlaying(item, currentPlayingTrack),
                                            onClick = { onPlayItem(item, items, sourceLabel) },
                                            onLongClick = { onOpenDrawer(item) },
                                        )
                                    }
                                }
                                if (listItems.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "更多音乐",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = palette.textPrimary,
                                    )
                                }
                            }
                        }
                    }

                    // AU-11: Stable key without positional index.
                    items(
                        items = listItems,
                        key = { item -> "${subTab.name}_${item.bvid}_${item.cid}" },
                        contentType = { "discover_item" },
                    ) { item ->
                        val inLibrary = state.tracks.findLibraryTrackFor(item) != null
                        val isPlaying = isDiscoverItemPlaying(item, currentPlayingTrack)
                        val isImporting = item.identityKey() in state.importingDiscoverKeys
                        val durationLabel = item.duration.takeIf { it > 0L }?.let { formatMs(it * 1000L) }
                        val showUpBadge = item.tag.contains("精选") || item.tag.contains("优先")

                        if (selectionMode) {
                            BiliWaveMediaRow(
                                title = item.title,
                                subtitle = formatDiscoverRowMeta(item),
                                coverUrl = item.cover,
                                durationLabel = durationLabel,
                                inLibrary = inLibrary,
                                isPlaying = isPlaying,
                                isImporting = isImporting,
                                showSelectedUpBadge = showUpBadge,
                                selectionMode = true,
                                selected = item.identityKey() in state.favSelectedKeys,
                                onPlay = {},
                                onAdd = {},
                                onMore = {},
                                onToggleSelect = { onToggleFavItemSelected(item) },
                                onLongClick = null,
                            )
                        } else {
                            val rowKey = "discover_${subTab.name}_${item.bvid}_${item.cid}"
                            val dismissState = rememberSwipeToDismissBoxState(
                                confirmValueChange = { target ->
                                    when (target) {
                                        SwipeToDismissBoxValue.StartToEnd -> {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onPlayNext(item)
                                            false
                                        }
                                        SwipeToDismissBoxValue.EndToStart -> {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onSwipeEndToStart(item, inLibrary)
                                            false
                                        }
                                        SwipeToDismissBoxValue.Settled -> true
                                    }
                                },
                                positionalThreshold = { it * 0.38f },
                            )
                            val swiping by remember(dismissState) {
                                derivedStateOf {
                                    dismissState.currentValue != SwipeToDismissBoxValue.Settled ||
                                        dismissState.targetValue != SwipeToDismissBoxValue.Settled ||
                                        abs(dismissState.progress) > 0.001f
                                }
                            }
                            LaunchedEffect(swiping) { onSwipeActive(rowKey, swiping) }
                            DisposableEffect(rowKey) {
                                onDispose { onSwipeActive(rowKey, false) }
                            }
                            SwipeToDismissBox(
                                state = dismissState,
                                backgroundContent = {
                                    DiscoverSwipeBackground(
                                        state = dismissState,
                                        inLibrary = inLibrary,
                                    )
                                },
                                enableDismissFromStartToEnd = true,
                                enableDismissFromEndToStart = true,
                            ) {
                                BiliWaveMediaRow(
                                    title = item.title,
                                    subtitle = formatDiscoverRowMeta(item),
                                    coverUrl = item.cover,
                                    durationLabel = durationLabel,
                                    inLibrary = inLibrary,
                                    isPlaying = isPlaying,
                                    isImporting = isImporting,
                                    showSelectedUpBadge = showUpBadge,
                                    selectionMode = false,
                                    selected = false,
                                    onPlay = { onPlayItem(item, items, sourceLabel) },
                                    onAdd = { onAddItem(item) },
                                    onMore = { onOpenDrawer(item) },
                                    onToggleSelect = {},
                                    onLongClick = { onOpenDrawer(item) },
                                )
                            }
                        }
                    }
                }
            }

            if (items.isNotEmpty()) {
                item(
                    key = "load_more_footer_${subTab.name}",
                    contentType = "load_more_footer",
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            isLoading -> CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = palette.accentInfo,
                                modifier = Modifier.size(24.dp),
                            )
                            loadMoreError != null -> InlineDiscoverErrorRow(
                                message = "加载更多失败：$loadMoreError",
                                onRetry = onLoadMore,
                            )
                            hasMore -> Text(
                                text = "继续上滑自动加载更多",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textMuted,
                            )
                            else -> Text(
                                text = "已到底部",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineDiscoverErrorRow(
    message: String,
    onRetry: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Surface(
        shape = RoundedCornerShape(BiliWaveRadius.Sm),
        color = palette.surfaceBase,
        border = BorderStroke(0.75.dp, palette.accentError.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = palette.accentError,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = palette.accentError,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
            ) {
                Text("重试")
            }
        }
    }
}

/** 统一空态包装：复用共享 [BiliWaveEmptyState] 并给列表项留出呼吸空间。 */
@Composable
private fun DiscoverEmptyStateItem(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    BiliWaveEmptyState(
        icon = icon,
        iconTint = iconTint,
        title = title,
        subtitle = subtitle,
        primaryActionLabel = actionLabel,
        onPrimaryAction = onAction,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp),
    )
}

@Composable
private fun DiscoverSwipeBackground(
    state: SwipeToDismissBoxState,
    inLibrary: Boolean,
) {
    val palette = BiliWaveTheme.colors
    val direction = state.dismissDirection
    val background = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> palette.accentInfo
        SwipeToDismissBoxValue.EndToStart -> if (inLibrary) palette.accentInfo else palette.accentSuccess
        else -> Color.Transparent
    }
    val alignment = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
        SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
        else -> Alignment.Center
    }
    val label = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> "下一首试听"
        SwipeToDismissBoxValue.EndToStart -> if (inLibrary) "加入歌单" else "加入曲库"
        else -> null
    }
    val icon = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Icons.Rounded.SkipNext
        SwipeToDismissBoxValue.EndToStart -> if (inLibrary) {
            Icons.AutoMirrored.Rounded.PlaylistAdd
        } else {
            Icons.Rounded.Add
        }
        else -> Icons.Rounded.Add
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .background(background)
            .padding(horizontal = 16.dp),
        contentAlignment = alignment,
    ) {
        if (label != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = label,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun formatPlayCount(count: Long): String = when {
    count <= 0L -> ""
    count >= 100_000_000L -> String.format(Locale.US, "%.1f亿播放", count / 100_000_000.0)
    count >= 10_000L -> String.format(Locale.US, "%.1f万播放", count / 10_000.0)
    else -> "${count}播放"
}

private fun openExternalUrl(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
