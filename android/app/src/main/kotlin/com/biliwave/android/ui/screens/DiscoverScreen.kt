package com.biliwave.android.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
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
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePillChip
import com.biliwave.android.ui.components.BiliWavePlayPillButton
import com.biliwave.android.ui.components.BiliWaveTopBar
import com.biliwave.android.ui.components.DrawerMetaBadge
import com.biliwave.android.ui.components.DrawerQuickActionTile
import com.biliwave.android.ui.components.DrawerSheetActionRow
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveTheme
import java.util.Locale
import kotlin.math.abs

/**
 * BUG-12：判断发现条目是否正是当前播放/试听曲目。
 *
 * 多 P 条目（`cid > 0`）严格匹配 `(bvid, cid)`；单 P 搜索卡片（`cid == 0`）回退为仅匹配 `bvid`，
 * 与 [findLibraryTrackFor] 的匹配口径保持一致。
 */
internal fun isDiscoverItemPlaying(item: DiscoverItem, currentPlayingTrack: TrackItem?): Boolean {
    val track = currentPlayingTrack ?: return false
    if (item.bvid.isBlank() || track.bvid.isBlank() || track.bvid != item.bvid) return false
    if (item.cid <= 0L) return true
    return track.cid == item.cid
}

/**
 * BUG-12：发现条目副标题去重。
 *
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
    onImportSelectedFavItems: (Boolean) -> Unit,
    recommendListState: LazyListState = listState,
    favoritesListState: LazyListState = rememberLazyListState(),
    searchListState: LazyListState = rememberLazyListState(),
    currentPlayingTrack: TrackItem? = null,
    onFavBatchBarVisibleChanged: (Boolean) -> Unit = {},
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    var drawerItem by remember { mutableStateOf<DiscoverItem?>(null) }
    var pickerItem by remember { mutableStateOf<DiscoverItem?>(null) }
    var showUpManager by remember { mutableStateOf(false) }
    var upInput by remember { mutableStateOf("") }
    var autoCreateFavPlaylist by rememberSaveable { mutableStateOf(false) }
    val items = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverItems
        DiscoverSubTab.FAVORITES -> state.favItems
        DiscoverSubTab.SEARCH -> state.searchResults
    }
    val isLoading = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.isLoadingDiscover
        DiscoverSubTab.FAVORITES -> state.isLoadingFav
        DiscoverSubTab.SEARCH -> state.isSearching
    }
    val activeError = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverError
        DiscoverSubTab.FAVORITES -> state.favError
        DiscoverSubTab.SEARCH -> state.searchError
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

    // Tell the app shell when the fixed favorites batch bar is on screen (BUG-11 / BUG-04 hand-off).
    LaunchedEffect(favBatchBarVisible) {
        onFavBatchBarVisibleChanged(favBatchBarVisible)
    }
    DisposableEffect(Unit) {
        onDispose { onFavBatchBarVisibleChanged(false) }
    }

    // BUG-05: each sub tab owns an independent LazyListState, so filter changes scroll only its own list.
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
        activeError,
        state.discoverSubTab,
        activeListState,
    ) {
        if (shouldLoadMore && items.isNotEmpty() && !isLoading && hasMore && activeError == null) {
            onLoadMore()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        if (favBatchBarVisible) {
            val selectableFavItems = items.filter { state.tracks.findLibraryTrackFor(it) == null }
            val allPageSelected = selectableFavItems.isNotEmpty() &&
                selectableFavItems.all { it.identityKey() in state.favSelectedKeys }
            BiliWaveMultiSelectTopBar(
                selectedCount = state.favSelectedKeys.size,
                allSelected = allPageSelected,
                onToggleSelectAll = {
                    if (allPageSelected) {
                        selectableFavItems
                            .filter { it.identityKey() in state.favSelectedKeys }
                            .forEach(onToggleFavItemSelected)
                    } else {
                        onSelectAllFavItemsOnPage()
                    }
                },
                onDone = { onToggleFavSelectionMode(false) },
            )
        } else {
            BiliWaveTopBar(title = "发现") {
                when (state.discoverSubTab) {
                    DiscoverSubTab.RECOMMEND -> IconButton(
                        onClick = onRefreshDiscover,
                        enabled = !state.isLoadingDiscover,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新推荐",
                            tint = palette.accentCyan,
                        )
                    }
                    DiscoverSubTab.FAVORITES -> {
                        IconButton(
                            onClick = onRefreshFavorites,
                            enabled = !state.isLoadingFav,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新收藏夹",
                                tint = palette.accentCyan,
                            )
                        }
                        if (state.favItems.isNotEmpty()) {
                            IconButton(onClick = { onToggleFavSelectionMode(true) }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    contentDescription = "批量导入收藏夹",
                                    tint = palette.accentCyan,
                                )
                            }
                        }
                    }
                    // Search keeps a clean top bar; the search field owns its own actions.
                    DiscoverSubTab.SEARCH -> Unit
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        DiscoverSubTabSwitcher(
            selected = state.discoverSubTab,
            onSelect = onSelectSubTab,
        )
        Spacer(modifier = Modifier.height(8.dp))

        when (state.discoverSubTab) {
            DiscoverSubTab.SEARCH -> {
                SearchQueryHeader(
                    state = state,
                    onUpdateSearchQuery = onUpdateSearchQuery,
                    onClearSearchQuery = onClearSearchQuery,
                    onRunSearch = onRunSearch,
                    onSearchHistoryClick = onSearchHistoryClick,
                    onRemoveSearchHistory = onRemoveSearchHistory,
                    onClearSearchHistory = onClearSearchHistory,
                    onResolveDiscoverSelection = onResolveDiscoverSelection,
                )
                Spacer(modifier = Modifier.height(8.dp))

                if (state.searchQuery.isBlank()) {
                    // BUG-14: a blank search has nothing to refresh, so no empty PullToRefreshBox.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        DiscoverEmptyStateItem(
                            icon = Icons.Rounded.Search,
                            iconTint = palette.accentCyan,
                            title = "搜索 B 站音乐",
                            subtitle = "输入歌曲名、歌手、UP 主或 BV 号，按键盘搜索键开始查找。",
                        )
                    }
                } else {
                    DiscoverFeedList(
                        state = state,
                        items = items,
                        isLoading = isLoading,
                        activeError = activeError,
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
                    activeError = activeError,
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
                cornerRadius = 18.dp,
                highlighted = true,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BiliWavePillChip(
                        text = "建同名歌单",
                        selected = autoCreateFavPlaylist,
                        leadingIcon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        onClick = { autoCreateFavPlaylist = !autoCreateFavPlaylist },
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    FilledTonalButton(
                        onClick = { onImportSelectedFavItems(autoCreateFavPlaylist) },
                        enabled = state.favSelectedKeys.isNotEmpty() && !state.isLoadingFav,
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
        ModalBottomSheet(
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
                // Segment 1: artwork + identity.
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
                                color = colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (drawerPlaying) {
                                DrawerMetaBadge("播放中", palette.accentPink)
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
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Segment 1b: 2x2-ish quick action grid (4 high-frequency actions in one row).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DrawerQuickActionTile(
                        label = "立即试听",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.accentPink,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayDiscoverItem(drawer, items, sourceLabel)
                        drawerItem = null
                    }
                    DrawerQuickActionTile(
                        label = "下一首",
                        icon = Icons.Rounded.SkipNext,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayNextDiscoverItem(drawer)
                        drawerItem = null
                    }
                    DrawerQuickActionTile(
                        label = if (inLibrary) "已在曲库" else "加入曲库",
                        icon = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                        tint = if (inLibrary) palette.accentSuccess else palette.accentCyan,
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
                        tint = palette.accentPink,
                        modifier = Modifier.weight(1f),
                    ) {
                        onToggleDiscoverFavorite(drawer)
                        drawerItem = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = palette.listDividerSubtle,
                )

                // Segment 2: compact secondary actions.
                DrawerSheetActionRow(
                    label = "加入播放队列",
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    tint = palette.accentCyan,
                ) {
                    onAppendDiscoverItemToQueue(drawer)
                    drawerItem = null
                }
                DrawerSheetActionRow(
                    label = "加入歌单…",
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    tint = palette.accentCyan,
                ) {
                    pickerItem = drawer
                    drawerItem = null
                }
                DrawerSheetActionRow(
                    label = "解析分 P 选集",
                    icon = Icons.Rounded.Search,
                    tint = palette.accentCyan,
                ) {
                    onResolveDiscoverSelection(
                        drawer.sourceUrl.ifBlank { "https://www.bilibili.com/video/${drawer.bvid}" },
                    )
                    drawerItem = null
                }
                DrawerSheetActionRow(
                    label = "浏览器打开原视频",
                    icon = Icons.Rounded.OpenInBrowser,
                    tint = colorScheme.onSurfaceVariant,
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
        ModalBottomSheet(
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
                    color = colorScheme.onSurface,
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
                        shape = RoundedCornerShape(14.dp),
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
                            HorizontalDivider(color = palette.listDividerSubtle)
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
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "UID ${up.mid}" + if (up.tag.isNotBlank()) " · ${up.tag}" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BiliWaveCircleIconButton(
                                icon = Icons.Rounded.Delete,
                                contentDescription = "移除 UP ${up.name}",
                                tint = colorScheme.error,
                                onClick = { onDeletePriorityUp(up.mid) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 轻胶囊三段式切换器：柔底容器内 3 个等分药丸，替代 48dp 带底线 TabRow。 */
@Composable
private fun DiscoverSubTabSwitcher(
    selected: DiscoverSubTab,
    onSelect: (DiscoverSubTab) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(999.dp),
        color = palette.subtleItemFill,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            DiscoverSubTab.entries.forEach { tab ->
                val isSelected = tab == selected
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(999.dp),
                    color = if (isSelected) colorScheme.primaryContainer else Color.Transparent,
                    onClick = { if (!isSelected) onSelect(tab) },
                ) {
                    Text(
                        text = tab.labelZh,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) {
                            colorScheme.onPrimaryContainer
                        } else {
                            colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** 搜索框 + BV 链接探测 + 最近搜索（固定於结果列表上方，避免搜索入口被滚走）。 */
@Composable
private fun SearchQueryHeader(
    state: BiliWaveUiState,
    onUpdateSearchQuery: (String) -> Unit,
    onClearSearchQuery: () -> Unit,
    onRunSearch: () -> Unit,
    onSearchHistoryClick: (String) -> Unit,
    onRemoveSearchHistory: (String) -> Unit,
    onClearSearchHistory: () -> Unit,
    onResolveDiscoverSelection: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    OutlinedTextField(
        value = state.searchQuery,
        onValueChange = onUpdateSearchQuery,
        placeholder = {
            Text(
                text = "搜索歌名、歌手、UP 主或 BV 号",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            IconButton(
                onClick = onRunSearch,
                enabled = !state.isSearching,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "搜索",
                    modifier = Modifier.size(18.dp),
                )
            }
        },
        trailingIcon = {
            if (state.searchQuery.isNotEmpty()) {
                IconButton(
                    onClick = onClearSearchQuery,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清空搜索词",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onRunSearch() }),
        modifier = Modifier.fillMaxWidth(),
    )

    val detected = ShareUrlExtractor.extract(state.searchQuery)
    if (detected != null) {
        Spacer(modifier = Modifier.height(8.dp))
        SoftCardContainer(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 14.dp,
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
                        color = palette.accentCyan,
                    )
                    Text(
                        text = detected,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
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

    if (state.searchQuery.isBlank() && state.searchHistory.isNotEmpty()) {
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "最近搜索",
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClearSearchHistory) {
                Text("清空")
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(state.searchHistory, key = { "history_$it" }) { term ->
                SearchHistoryPill(
                    term = term,
                    onClick = { onSearchHistoryClick(term) },
                    onRemove = { onRemoveSearchHistory(term) },
                )
            }
        }
    }
}

/** 与轻胶囊同款的紧凑搜索历史药丸（点击回填，右侧小叉删除）。 */
@Composable
private fun SearchHistoryPill(
    term: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = palette.subtleItemFill,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = term,
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clickable(onClick = onClick)
                    .padding(start = 12.dp, top = 7.dp, bottom = 7.dp),
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "删除搜索历史 $term",
                    tint = palette.textMuted,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

/**
 * 发现结果列表：3 个子 Tab 共用一套无边框行与分页页脚，筛选头随列表滚动让位。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun DiscoverFeedList(
    state: BiliWaveUiState,
    items: List<DiscoverItem>,
    isLoading: Boolean,
    activeError: String?,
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
    onLoadMore: () -> Unit,
    onPlayNext: (DiscoverItem) -> Unit,
    onSwipeEndToStart: (DiscoverItem, Boolean) -> Unit,
    onGoToSettingsLogin: () -> Unit,
    onRunSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val subTab = state.discoverSubTab
    val selectionMode = subTab == DiscoverSubTab.FAVORITES && state.favSelectionMode

    PullToRefreshBox(
        isRefreshing = isLoading && items.isNotEmpty(),
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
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
                            contentPadding = PaddingValues(end = 4.dp),
                        ) {
                            items(DiscoverRecommendMode.entries, key = { it.name }) { mode ->
                                BiliWavePillChip(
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
                        Spacer(modifier = Modifier.width(4.dp))
                        BiliWaveCircleIconButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "换一批",
                            tint = palette.accentCyan,
                            enabled = !isLoading,
                            onClick = onRefresh,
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
                                contentPadding = PaddingValues(end = 4.dp),
                            ) {
                                item(key = "up_all") {
                                    BiliWavePillChip(
                                        text = "全部(${state.settings.priorityUps.size})",
                                        selected = state.selectedUpMid == "all",
                                        onClick = { onSelectUpFilter("all") },
                                    )
                                }
                                items(state.settings.priorityUps, key = { "up_${it.mid}" }) { up ->
                                    BiliWavePillChip(
                                        text = up.name.ifBlank { "UP ${up.mid}" },
                                        selected = state.selectedUpMid == up.mid.toString(),
                                        onClick = { onSelectUpFilter(up.mid.toString()) },
                                    )
                                }
                                item(key = "up_manage") {
                                    BiliWavePillChip(
                                        text = "管理",
                                        selected = false,
                                        leadingIcon = Icons.Rounded.Add,
                                        onClick = onOpenUpManager,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            // Single compact toggle instead of an entire second sort row.
                            BiliWavePillChip(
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
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(state.favFolders, key = { it.id }) { folder ->
                                BiliWavePillChip(
                                    text = "${folder.title} (${folder.mediaCount})",
                                    selected = folder.id == state.selectedFavFolderId,
                                    onClick = { onSelectFavFolder(folder.id) },
                                )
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
                            BiliWavePillChip(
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
                            BiliWavePillChip(
                                text = order.labelZh,
                                selected = state.searchSortOrder == order,
                                onClick = { onSelectSearchSortOrder(order) },
                            )
                        }
                    }
                }
            }

            if (activeError != null && items.isNotEmpty()) {
                item(key = "inline_error_${subTab.name}", contentType = "inline_error") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CloudOff,
                            contentDescription = null,
                            tint = colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "加载失败：$activeError",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onLoadMore) {
                            Text("重试")
                        }
                    }
                }
            }

            when {
                subTab == DiscoverSubTab.FAVORITES &&
                    !state.settings.hasCookie &&
                    items.isEmpty() -> {
                    item(key = "fav_login_state", contentType = "status") {
                        DiscoverEmptyStateItem(
                            icon = Icons.Rounded.FolderSpecial,
                            iconTint = palette.accentCyan,
                            title = "登录查看个人收藏夹",
                            subtitle = "登录 B 站账号后，即可同步你的收藏夹并一键导入曲库。",
                            actionLabel = "前往设置登录",
                            onAction = onGoToSettingsLogin,
                        )
                    }
                }

                items.isEmpty() && isLoading -> {
                    item(key = "loading_state_${subTab.name}", contentType = "status") {
                        DiscoverLoadingItem(
                            label = when (subTab) {
                                DiscoverSubTab.RECOMMEND -> "正在加载精选音乐推荐…"
                                DiscoverSubTab.FAVORITES -> "正在同步 B 站收藏夹…"
                                DiscoverSubTab.SEARCH -> "正在检索 B 站全站音乐…"
                            },
                        )
                    }
                }

                items.isEmpty() && activeError != null -> {
                    item(key = "error_state_${subTab.name}", contentType = "status") {
                        DiscoverEmptyStateItem(
                            icon = Icons.Rounded.CloudOff,
                            iconTint = colorScheme.error,
                            title = "网络连接或上游加载失败",
                            subtitle = activeError,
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
                                iconTint = palette.accentCyan,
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
                                iconTint = palette.accentCyan,
                                title = "当前收藏夹暂无可播放视频",
                                subtitle = "可以切换其他收藏夹，或下拉页面重新拉取最新内容。",
                                actionLabel = "刷新收藏夹",
                                onAction = onRefresh,
                            )
                            DiscoverSubTab.RECOMMEND -> DiscoverEmptyStateItem(
                                icon = Icons.Rounded.Explore,
                                iconTint = palette.accentPink,
                                title = "暂无推荐音乐",
                                subtitle = "下拉页面或点击「换一批」重新拉取精选音乐 UP 推荐流。",
                                actionLabel = "刷新推荐",
                                onAction = onRefresh,
                            )
                        }
                    }
                }

                else -> {
                    itemsIndexed(
                        items = items,
                        key = { index, item -> "${subTab.name}_${index}_${item.bvid}_${item.cid}" },
                        contentType = { _, _ -> "discover_item" },
                    ) { _, item ->
                        val inLibrary = state.tracks.findLibraryTrackFor(item) != null
                        val isPlaying = isDiscoverItemPlaying(item, currentPlayingTrack)
                        if (selectionMode) {
                            BorderlessDiscoverRow(
                                item = item,
                                inLibrary = inLibrary,
                                isPlaying = isPlaying,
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
                                BorderlessDiscoverRow(
                                    item = item,
                                    inLibrary = inLibrary,
                                    isPlaying = isPlaying,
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
                                color = palette.accentCyan,
                                modifier = Modifier.size(24.dp),
                            )
                            activeError != null -> OutlinedButton(onClick = onLoadMore) {
                                Text("加载失败，重试")
                            }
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
private fun DiscoverLoadingItem(label: String) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = palette.accentPink)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * BUG-12 / BUG-13 / DEC-1：无边框通透发现条目行。
 *
 * 去掉 `GlassCard` 硬框与冗余独立 `▶` 按钮：点击整行即试听，右侧只保留
 * `+`/`✓`（加入曲库）与 `⋮`（更多），在播时使用柔粉底色 + 粉红歌名高亮。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BorderlessDiscoverRow(
    item: DiscoverItem,
    inLibrary: Boolean,
    isPlaying: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onPlay: () -> Unit,
    onAdd: () -> Unit,
    onMore: () -> Unit,
    onToggleSelect: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(14.dp)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (selectionMode && inLibrary) 0.55f else 1f)
            .clip(shape)
            .combinedClickable(
                onClick = {
                    if (selectionMode) {
                        if (!inLibrary) onToggleSelect()
                    } else {
                        onPlay()
                    }
                },
                onLongClick = if (selectionMode) {
                    null
                } else {
                    onLongClick?.let { longClick ->
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            longClick()
                        }
                    }
                },
            ),
        shape = shape,
        color = if (isPlaying || (selectionMode && selected)) {
            palette.activeHighlightFill
        } else {
            Color.Transparent
        },
        contentColor = colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { if (!inLibrary) onToggleSelect() },
                    enabled = !inLibrary,
                )
            }
            ArtworkThumb(
                coverUrl = item.cover,
                sizeDp = 50,
                cornerRadiusDp = 10,
                contentDescription = item.title,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isPlaying) palette.accentPink else colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.tag.contains("精选") || item.tag.contains("优先")) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = palette.activeHighlightFill,
                        ) {
                            Text(
                                text = "精选 UP",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.accentCyan,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = formatDiscoverSubtitle(item),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isPlaying) palette.accentCyan else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selectionMode && inLibrary) {
                    Text(
                        text = "已在曲库",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted,
                    )
                }
            }
            if (!selectionMode) {
                IconButton(
                    onClick = onAdd,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                        contentDescription = if (inLibrary) "已在曲库" else "加入曲库",
                        tint = if (inLibrary) palette.accentSuccess else palette.accentCyan,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onMore,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoverSwipeBackground(
    state: SwipeToDismissBoxState,
    inLibrary: Boolean,
) {
    val palette = BiliWaveTheme.colors
    val direction = state.dismissDirection
    val background = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> palette.accentCyan
        SwipeToDismissBoxValue.EndToStart -> if (inLibrary) palette.accentCyan else palette.accentSuccess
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
            .clip(RoundedCornerShape(14.dp))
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
    count >= 100_000_000L -> String.format(Locale.CHINA, "%.1f亿播放", count / 100_000_000.0)
    count >= 10_000L -> String.format(Locale.CHINA, "%.1f万播放", count / 10_000.0)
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
