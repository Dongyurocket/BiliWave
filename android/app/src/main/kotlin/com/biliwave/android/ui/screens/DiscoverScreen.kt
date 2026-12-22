package com.biliwave.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.DiscoverSubTab
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    state: BiliWaveUiState,
    onSelectSubTab: (DiscoverSubTab) -> Unit,
    onUpdateSearchQuery: (String) -> Unit,
    onRunSearch: () -> Unit,
    onLoadMoreSearch: () -> Unit,
    onRefreshDiscover: () -> Unit,
    onLoadMoreDiscover: () -> Unit,
    onSelectFavFolder: (Long) -> Unit,
    onRefreshFavorites: () -> Unit,
    onLoadMoreFavItems: () -> Unit,
    onGoToSettingsLogin: () -> Unit,
    onImportAndPlay: (DiscoverItem) -> Unit,
    onImportOnly: (DiscoverItem) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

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

        // A-12: Transparent TabRow blends cleanly with both light & dark glass surfaces.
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
                Spacer(modifier = Modifier.height(10.dp))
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
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }
            DiscoverSubTab.RECOMMEND -> Unit
        }

        val items = when (state.discoverSubTab) {
            DiscoverSubTab.RECOMMEND -> state.discoverItems
            DiscoverSubTab.FAVORITES -> state.favItems
            // A-09: Never fall back to discoverItems when search returns empty!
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
                {
                    if (state.searchQuery.isNotBlank()) {
                        onRunSearch()
                    }
                }
            }
        }

        // A-12: PullToRefreshBox across Recommend, Favorites & Search with clear loading, empty & error retry cards.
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
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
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
                                            text = "刷新失败：$activeError",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colorScheme.error,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(onClick = onPullRefresh) {
                                            Text("重试")
                                        }
                                    }
                                }
                            }
                        }

                        // A-08: Composite index-safe key prevents IllegalArgumentException when duplicate bvid has cid == 0
                        itemsIndexed(
                            items = items,
                            key = { index, item -> "${state.discoverSubTab.name}_${index}_${item.bvid}_${item.cid}" },
                            contentType = { _, _ -> "discover_item" },
                        ) { _, item ->
                            DiscoverItemCard(
                                item = item,
                                onPlay = { onImportAndPlay(item) },
                                onAdd = { onImportOnly(item) },
                            )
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
                                    hasMore -> OutlinedButton(onClick = onLoadMore) {
                                        Text("加载更多")
                                    }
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
}

@Composable
private fun DiscoverStateCardContainer(
    content: @Composable () -> Unit,
) {
    // Scrollable container guarantees PullToRefreshBox drag gesture works even when list is empty/errored.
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
private fun DiscoverItemCard(
    item: DiscoverItem,
    onPlay: () -> Unit,
    onAdd: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        onClick = onPlay,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkThumb(
                coverUrl = item.cover,
                sizeDp = 52,
                cornerRadiusDp = 12,
                contentDescription = item.title,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = buildString {
                        append(item.artist)
                        if (item.duration > 0L) {
                            append(" · ")
                            append(formatMs(item.duration * 1000L))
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
            }
            IconButton(onClick = onAdd) {
                Icon(Icons.Rounded.Add, contentDescription = "加入曲库", tint = palette.accentCyan)
            }
            IconButton(onClick = onPlay) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "播放", tint = palette.accentPink)
            }
        }
    }
}
