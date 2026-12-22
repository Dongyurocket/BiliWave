package com.biliwave.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.DiscoverSubTab
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliCyan
import com.biliwave.android.ui.theme.BiliPink
import com.biliwave.android.ui.theme.GlassCard
import com.biliwave.android.ui.theme.TextPrimary
import com.biliwave.android.ui.theme.TextSecondary

@Composable
fun DiscoverScreen(
    state: BiliWaveUiState,
    onSelectSubTab: (DiscoverSubTab) -> Unit,
    onUpdateSearchQuery: (String) -> Unit,
    onRunSearch: () -> Unit,
    onSelectFavFolder: (Long) -> Unit,
    onImportAndPlay: (DiscoverItem) -> Unit,
    onImportOnly: (DiscoverItem) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text("发现", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Text("优先音乐 UP、个人收藏夹与全站关键词搜索", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Spacer(modifier = Modifier.height(10.dp))

        TabRow(selectedTabIndex = state.discoverSubTab.ordinal) {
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
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = onRunSearch) {
                        Icon(Icons.Rounded.Search, contentDescription = "搜索")
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
            DiscoverSubTab.FAVORITES -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(state.favFolders, key = { it.id }) { folder ->
                        FilterChip(
                            selected = folder.id == state.selectedFavFolderId,
                            onClick = { onSelectFavFolder(folder.id) },
                            label = { Text("${folder.title} (${folder.mediaCount})") },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
            DiscoverSubTab.RECOMMEND -> Unit
        }

        val items = when (state.discoverSubTab) {
            DiscoverSubTab.RECOMMEND -> state.discoverItems
            DiscoverSubTab.FAVORITES -> state.favItems
            DiscoverSubTab.SEARCH -> state.searchResults.ifEmpty { state.discoverItems }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items, key = { "${it.bvid}_${it.cid}" }) { item ->
                DiscoverItemCard(
                    item = item,
                    onPlay = { onImportAndPlay(item) },
                    onAdd = { onImportOnly(item) },
                )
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
            ArtworkThumb(sizeDp = 46)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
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
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onAdd) {
                Icon(Icons.Rounded.Add, contentDescription = "加入曲库", tint = BiliCyan)
            }
            IconButton(onClick = onPlay) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "播放", tint = BiliPink)
            }
        }
    }
}
