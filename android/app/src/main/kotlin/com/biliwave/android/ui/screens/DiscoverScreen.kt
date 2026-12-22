package com.biliwave.android.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import com.biliwave.android.core.UpSortOrder
import com.biliwave.android.core.findLibraryTrackFor
import com.biliwave.android.core.identityKey
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.DiscoverSubTab
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard
import java.util.Locale
import kotlin.math.abs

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("发现", style = MaterialTheme.typography.headlineMedium, color = colorScheme.onBackground)
                Text(
                    text = "优先音乐 UP、个人收藏夹与全站关键词搜索",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                )
            }
            when (state.discoverSubTab) {
                DiscoverSubTab.RECOMMEND -> IconButton(
                    onClick = onRefreshDiscover,
                    enabled = !state.isLoadingDiscover,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新推荐", tint = palette.accentCyan)
                }
                DiscoverSubTab.FAVORITES -> IconButton(
                    onClick = onRefreshFavorites,
                    enabled = !state.isLoadingFav,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新收藏夹", tint = palette.accentCyan)
                }
                DiscoverSubTab.SEARCH -> Unit
            }
        }
        Spacer(modifier = Modifier.height(10.dp))

        TabRow(
            selectedTabIndex = state.discoverSubTab.ordinal,
            containerColor = Color.Transparent,
            contentColor = colorScheme.primary,
        ) {
            DiscoverSubTab.entries.forEach { tab ->
                Tab(
                    selected = state.discoverSubTab == tab,
                    onClick = { onSelectSubTab(tab) },
                    text = { Text(tab.labelZh) },
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (state.discoverSubTab) {
            DiscoverSubTab.SEARCH -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onUpdateSearchQuery,
                        label = { Text("搜索 B 站歌曲、UP 主或 BV 号") },
                        singleLine = true,
                        trailingIcon = {
                            if (state.searchQuery.isNotEmpty()) {
                                IconButton(onClick = onClearSearchQuery) {
                                    Icon(Icons.Rounded.Close, contentDescription = "清空搜索词")
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onRunSearch() }),
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = onRunSearch,
                        enabled = !state.isSearching,
                    ) {
                        if (state.isSearching) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Icon(Icons.Rounded.Search, contentDescription = "搜索")
                        }
                    }
                }
                val detected = ShareUrlExtractor.extract(state.searchQuery)
                if (detected != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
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
                    Spacer(modifier = Modifier.height(8.dp))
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(state.searchHistory, key = { "history_$it" }) { term ->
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
                                            .clickable { onSearchHistoryClick(term) }
                                            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                                    )
                                    IconButton(
                                        onClick = { onRemoveSearchHistory(term) },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "删除搜索历史 $term",
                                            tint = palette.textMuted,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (state.hasSearched) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(SearchSortOrder.entries, key = { it.name }) { order ->
                            FilterChip(
                                selected = state.searchSortOrder == order,
                                onClick = { onSelectSearchSortOrder(order) },
                                label = { Text(order.labelZh) },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            DiscoverSubTab.FAVORITES -> {
                if (state.favFolders.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(
                            items = state.favFolders,
                            key = { it.id },
                            contentType = { "fav_folder_chip" },
                        ) { folder ->
                            FilterChip(
                                selected = folder.id == state.selectedFavFolderId,
                                onClick = { onSelectFavFolder(folder.id) },
                                label = { Text("${folder.title} (${folder.mediaCount})") },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
                if (items.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TextButton(onClick = { onPlayDiscoverAll(items, sourceLabel) }) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("试听全部")
                        }
                        TextButton(onClick = { onToggleFavSelectionMode(!state.favSelectionMode) }) {
                            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (state.favSelectionMode) "退出批量" else "批量导入")
                        }
                    }
                    if (state.favSelectionMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            TextButton(onClick = onSelectAllFavItemsOnPage) {
                                Text("全选本页")
                            }
                            FilterChip(
                                selected = autoCreateFavPlaylist,
                                onClick = { autoCreateFavPlaylist = !autoCreateFavPlaylist },
                                label = { Text("自动建同名歌单") },
                            )
                        }
                        FilledTonalButton(
                            onClick = { onImportSelectedFavItems(autoCreateFavPlaylist) },
                            enabled = state.favSelectedKeys.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("导入选中 ${state.favSelectedKeys.size} 首")
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            DiscoverSubTab.RECOMMEND -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(DiscoverRecommendMode.entries, key = { it.name }) { mode ->
                        FilterChip(
                            selected = state.discoverMode == mode,
                            onClick = { onSelectDiscoverMode(mode) },
                            label = { Text(mode.labelZh) },
                        )
                    }
                }
                if (state.discoverMode == DiscoverRecommendMode.UPS) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        item(key = "up_all") {
                            FilterChip(
                                selected = state.selectedUpMid == "all",
                                onClick = { onSelectUpFilter("all") },
                                label = { Text("全部聚合(${state.settings.priorityUps.size})") },
                            )
                        }
                        items(state.settings.priorityUps, key = { "up_${it.mid}" }) { up ->
                            FilterChip(
                                selected = state.selectedUpMid == up.mid.toString(),
                                onClick = { onSelectUpFilter(up.mid.toString()) },
                                label = { Text(up.name.ifBlank { "UP ${up.mid}" }) },
                            )
                        }
                        item(key = "up_manage") {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = palette.subtleItemFill,
                                onClick = { showUpManager = true },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = palette.accentCyan,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "管理 UP",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UpSortOrder.entries.forEach { order ->
                            FilterChip(
                                selected = state.upSortOrder == order,
                                onClick = { onSelectUpSortOrder(order) },
                                label = { Text(order.labelZh) },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        // Automatic pagination: load the next page when the user is within the last 3-4 items.
        val shouldLoadMore by remember {
            derivedStateOf {
                val info = listState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
                info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 4
            }
        }
        LaunchedEffect(state.discoverSubTab, state.discoverMode, state.selectedUpMid, state.searchSortOrder) {
            if (items.isNotEmpty()) listState.scrollToItem(0)
        }
        LaunchedEffect(shouldLoadMore, items.size, isLoading, hasMore, activeError, state.discoverSubTab) {
            if (shouldLoadMore && items.isNotEmpty() && !isLoading && hasMore && activeError == null) {
                onLoadMore()
            }
        }

        PullToRefreshBox(
            isRefreshing = isLoading && items.isNotEmpty(),
            onRefresh = onPullRefresh,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when {
                state.discoverSubTab == DiscoverSubTab.FAVORITES && !state.settings.hasCookie && items.isEmpty() -> {
                    DiscoverStateCardContainer {
                        DiscoverPlaceholderCard(
                            icon = Icons.Rounded.FolderSpecial,
                            iconTint = palette.accentCyan,
                            title = "登录查看个人收藏夹",
                            description = "登录 B 站账号后，即可同步你的收藏夹并一键导入曲库。",
                            actionLabel = "前往设置登录",
                            onAction = onGoToSettingsLogin,
                        )
                    }
                }

                items.isEmpty() && isLoading -> {
                    DiscoverStateCardContainer {
                        val loadingLabel = when (state.discoverSubTab) {
                            DiscoverSubTab.RECOMMEND -> "正在加载精选音乐推荐…"
                            DiscoverSubTab.FAVORITES -> "正在同步 B 站收藏夹…"
                            DiscoverSubTab.SEARCH -> "正在检索 B 站全站音乐…"
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = palette.accentPink)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = loadingLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                items.isEmpty() && activeError != null -> {
                    DiscoverStateCardContainer {
                        DiscoverPlaceholderCard(
                            icon = Icons.Rounded.CloudOff,
                            iconTint = colorScheme.error,
                            title = "网络连接或上游加载失败",
                            description = activeError,
                            actionLabel = "重新加载",
                            onAction = onPullRefresh,
                        )
                    }
                }

                items.isEmpty() -> {
                    DiscoverStateCardContainer {
                        when (state.discoverSubTab) {
                            DiscoverSubTab.SEARCH -> DiscoverPlaceholderCard(
                                icon = Icons.Rounded.Search,
                                iconTint = palette.accentCyan,
                                title = if (state.hasSearched) "未找到匹配结果" else "搜索 B 站音乐",
                                description = if (state.hasSearched) {
                                    "未找到相关 B 站音乐视频，可尝试简化歌名、歌手或直接输入 BV 号。"
                                } else {
                                    "输入歌曲名、歌手、UP 主或 BV 号，按键盘搜索键开始查找。"
                                },
                                actionLabel = if (state.hasSearched && state.searchQuery.isNotBlank()) "重试搜索" else null,
                                onAction = if (state.hasSearched && state.searchQuery.isNotBlank()) onRunSearch else null,
                            )
                            DiscoverSubTab.FAVORITES -> DiscoverPlaceholderCard(
                                icon = Icons.Rounded.FolderSpecial,
                                iconTint = palette.accentCyan,
                                title = "当前收藏夹暂无可播放视频",
                                description = "可以切换其他收藏夹，或下拉页面重新拉取最新内容。",
                                actionLabel = "刷新收藏夹",
                                onAction = onRefreshFavorites,
                            )
                            DiscoverSubTab.RECOMMEND -> DiscoverPlaceholderCard(
                                icon = Icons.Rounded.Explore,
                                iconTint = palette.accentPink,
                                title = "暂无推荐音乐",
                                description = "下拉页面或点击下方按钮重新拉取精选音乐 UP 推荐流。",
                                actionLabel = "刷新推荐",
                                onAction = onRefreshDiscover,
                            )
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (state.discoverSubTab == DiscoverSubTab.RECOMMEND) {
                            item(key = "recommend_actions", contentType = "recommend_actions") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    TextButton(onClick = { onPlayDiscoverAll(items, sourceLabel) }) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("试听全部")
                                    }
                                    OutlinedButton(onClick = onRefreshDiscover) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("换一批")
                                    }
                                }
                            }
                        }

                        if (activeError != null) {
                            item(key = "inline_error_${state.discoverSubTab.name}", contentType = "inline_error") {
                                GlassCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 14.dp,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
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
                        }

                        itemsIndexed(
                            items = items,
                            key = { index, item -> "${state.discoverSubTab.name}_${index}_${item.bvid}_${item.cid}" },
                            contentType = { _, _ -> "discover_item" },
                        ) { _, item ->
                            val existing = state.tracks.findLibraryTrackFor(item)
                            val inLibrary = existing != null
                            val selectionMode = state.discoverSubTab == DiscoverSubTab.FAVORITES &&
                                state.favSelectionMode
                            if (selectionMode) {
                                DiscoverItemCard(
                                    item = item,
                                    inLibrary = inLibrary,
                                    selectionMode = true,
                                    selected = item.identityKey() in state.favSelectedKeys,
                                    onPlay = { onPlayDiscoverItem(item, items, sourceLabel) },
                                    onAdd = { onAddDiscoverItem(item) },
                                    onMore = { drawerItem = item },
                                    onToggleSelect = { onToggleFavItemSelected(item) },
                                    onLongClick = null,
                                )
                            } else {
                                val rowKey = "discover_${state.discoverSubTab.name}_${item.bvid}_${item.cid}"
                                val dismissState = rememberSwipeToDismissBoxState(
                                    confirmValueChange = { target ->
                                        when (target) {
                                            SwipeToDismissBoxValue.StartToEnd -> {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onPlayNextDiscoverItem(item)
                                                false
                                            }
                                            SwipeToDismissBoxValue.EndToStart -> {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                if (inLibrary) {
                                                    pickerItem = item
                                                } else {
                                                    onAddDiscoverItem(item)
                                                }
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
                                    DiscoverItemCard(
                                        item = item,
                                        inLibrary = inLibrary,
                                        selectionMode = false,
                                        selected = false,
                                        onPlay = { onPlayDiscoverItem(item, items, sourceLabel) },
                                        onAdd = { onAddDiscoverItem(item) },
                                        onMore = { drawerItem = item },
                                        onToggleSelect = { onToggleFavItemSelected(item) },
                                        onLongClick = { drawerItem = item },
                                    )
                                }
                            }
                        }

                        item(
                            key = "load_more_footer_${state.discoverSubTab.name}",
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
    }

    val drawer = drawerItem
    if (drawer != null) {
        val existing = state.tracks.findLibraryTrackFor(drawer)
        val inLibrary = existing != null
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
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 8.dp),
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
                        Text(
                            text = drawer.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = drawer.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                DrawerAction("立即试听", Icons.Rounded.PlayArrow, palette.accentPink) {
                    onPlayDiscoverItem(drawer, items, sourceLabel)
                    drawerItem = null
                }
                DrawerAction("下一首试听", Icons.Rounded.SkipNext, palette.accentCyan) {
                    onPlayNextDiscoverItem(drawer)
                    drawerItem = null
                }
                DrawerAction("加入播放队列", Icons.AutoMirrored.Rounded.QueueMusic, palette.accentCyan) {
                    onAppendDiscoverItemToQueue(drawer)
                    drawerItem = null
                }
                DrawerAction(
                    label = if (inLibrary) "已在曲库" else "加入曲库",
                    icon = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                    tint = palette.accentCyan,
                ) {
                    onAddDiscoverItem(drawer)
                    drawerItem = null
                }
                DrawerAction(
                    label = if (existing?.favorite == true) "取消收藏" else "收藏",
                    icon = if (existing?.favorite == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    tint = palette.accentPink,
                ) {
                    onToggleDiscoverFavorite(drawer)
                    drawerItem = null
                }
                DrawerAction("加入歌单…", Icons.AutoMirrored.Rounded.PlaylistAdd, palette.accentCyan) {
                    pickerItem = drawer
                    drawerItem = null
                }
                DrawerAction("解析分 P 选集", Icons.Rounded.Search, palette.accentCyan) {
                    onResolveDiscoverSelection(
                        drawer.sourceUrl.ifBlank { "https://www.bilibili.com/video/${drawer.bvid}" },
                    )
                    drawerItem = null
                }
                DrawerAction("浏览器打开原视频", Icons.Rounded.OpenInBrowser, colorScheme.onSurfaceVariant) {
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
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(state.settings.priorityUps, key = { it.mid }) { up ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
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
                                )
                            }
                            IconButton(onClick = { onDeletePriorityUp(up.mid) }) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription = "移除 UP ${up.name}",
                                    tint = colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerAction(
    label: String,
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = colorScheme.onSurface,
        )
    }
}

@Composable
private fun DiscoverStateCardContainer(
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        content()
    }
}

@Composable
private fun DiscoverPlaceholderCard(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    description: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        cornerRadius = 20.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(2.dp))
                FilledTonalButton(onClick = onAction) {
                    Text(actionLabel)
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
            .clip(RoundedCornerShape(16.dp))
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

@Composable
private fun DiscoverItemCard(
    item: DiscoverItem,
    inLibrary: Boolean,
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
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (selectionMode && inLibrary) 0.55f else 1f),
        cornerRadius = 16.dp,
        onLongClick = onLongClick,
        onClick = {
            if (selectionMode) {
                if (!inLibrary) onToggleSelect()
            } else {
                onPlay()
            }
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { if (!inLibrary) onToggleSelect() },
                    enabled = !inLibrary,
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            ArtworkThumb(
                coverUrl = item.cover,
                sizeDp = 52,
                cornerRadiusDp = 12,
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
                        color = colorScheme.onSurface,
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
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = buildString {
                        append(item.artist)
                        if (item.duration > 0L) {
                            append(" · ")
                            append(formatMs(item.duration * 1000L))
                        }
                        val playCountText = formatPlayCount(item.playCount)
                        if (playCountText.isNotEmpty()) {
                            append(" · ")
                            append(playCountText)
                        }
                        if (item.tag.isNotBlank()) {
                            append(" · ")
                            append(item.tag)
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant,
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
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                        contentDescription = if (inLibrary) "已在曲库" else "加入曲库",
                        tint = if (inLibrary) palette.accentSuccess else palette.accentCyan,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onPlay,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = "试听",
                        tint = palette.accentPink,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onMore,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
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
