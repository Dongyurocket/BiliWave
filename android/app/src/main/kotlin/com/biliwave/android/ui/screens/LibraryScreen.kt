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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliCyan
import com.biliwave.android.ui.theme.BiliPink
import com.biliwave.android.ui.theme.GlassCard
import com.biliwave.android.ui.theme.TextMuted
import com.biliwave.android.ui.theme.TextPrimary
import com.biliwave.android.ui.theme.TextSecondary

@Composable
fun LibraryScreen(
    state: BiliWaveUiState,
    currentTrackId: String?,
    onPlayTrack: (TrackItem) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onDeleteTrack: (TrackItem) -> Unit,
    onAddTrackToPlaylist: (playlistId: String, trackId: String) -> Unit,
    onCleanNames: () -> Unit,
    onToggleFavoritesOnly: () -> Unit,
    onOpenImportDialog: () -> Unit,
    onCloseImportDialog: () -> Unit,
    onUpdateImportInput: (String) -> Unit,
    onResolveImportUrl: () -> Unit,
    onConfirmImport: () -> Unit,
) {
    val visibleTracks = if (state.favoritesOnly) {
        state.tracks.filter { it.favorite }
    } else {
        state.tracks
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
            Column {
                Text("曲库", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
                Text(
                    "共 ${state.tracks.size} 首 · 支持分享 B 站链接一键导入",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
            }
            FilledTonalButton(onClick = onOpenImportDialog) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("导入链接")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = state.favoritesOnly,
                onClick = onToggleFavoritesOnly,
                label = { Text("仅看收藏") },
            )
            FilterChip(
                selected = false,
                onClick = onCleanNames,
                leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null) },
                label = { Text("智能洗歌名") },
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (visibleTracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (state.favoritesOnly) "暂无收藏曲目" else "曲库为空，点击右上角「导入链接」添加 B 站音频",
                    color = TextMuted,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(visibleTracks, key = { it.id }) { track ->
                    TrackRowCard(
                        track = track,
                        isPlayingCurrent = track.id == currentTrackId,
                        playlists = state.playlists,
                        onPlay = { onPlayTrack(track) },
                        onToggleFavorite = { onToggleFavorite(track) },
                        onDelete = { onDeleteTrack(track) },
                        onAddToPlaylist = { plId -> onAddTrackToPlaylist(plId, track.id) },
                    )
                }
            }
        }
    }

    if (state.showImportDialog) {
        ImportBilibiliDialog(
            state = state,
            onDismiss = onCloseImportDialog,
            onInputChange = onUpdateImportInput,
            onResolve = onResolveImportUrl,
            onImport = onConfirmImport,
        )
    }
}

@Composable
private fun TrackRowCard(
    track: TrackItem,
    isPlayingCurrent: Boolean,
    playlists: List<PlaylistItem>,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
    onAddToPlaylist: (String) -> Unit,
) {
    var showPlaylistMenu by remember { mutableStateOf(false) }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        strong = isPlayingCurrent,
        onClick = onPlay,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkThumb(sizeDp = 46)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isPlayingCurrent) BiliPink else TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = buildString {
                        append(track.artist)
                        if (track.duration > 0L) {
                            append(" · ")
                            append(formatMs(track.duration * 1000L))
                        }
                        if (!track.quality.isNullOrBlank()) {
                            append(" · ")
                            append(track.quality)
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isPlayingCurrent) BiliCyan else TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "收藏",
                    tint = if (track.favorite) BiliPink else TextSecondary,
                )
            }
            Box {
                IconButton(onClick = { showPlaylistMenu = true }) {
                    Icon(Icons.Rounded.PlaylistAdd, contentDescription = "加入歌单", tint = TextSecondary)
                }
                DropdownMenu(
                    expanded = showPlaylistMenu,
                    onDismissRequest = { showPlaylistMenu = false },
                ) {
                    if (playlists.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("暂无歌单，请先在歌单页创建") },
                            onClick = { showPlaylistMenu = false },
                        )
                    } else {
                        playlists.forEach { pl ->
                            DropdownMenuItem(
                                text = { Text("加入「${pl.name}」") },
                                onClick = {
                                    showPlaylistMenu = false
                                    onAddToPlaylist(pl.id)
                                },
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = TextMuted)
            }
        }
    }
}

@Composable
private fun ImportBilibiliDialog(
    state: BiliWaveUiState,
    onDismiss: () -> Unit,
    onInputChange: (String) -> Unit,
    onResolve: () -> Unit,
    onImport: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入 B 站链接") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = state.importInputText,
                    onValueChange = onInputChange,
                    label = { Text("粘贴 B 站视频链接、b23.tv 或 BV 号") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    FilledTonalButton(
                        onClick = onResolve,
                        enabled = !state.isResolving,
                    ) {
                        if (state.isResolving) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.width(16.dp).height(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text("解析链接")
                    }
                }
                if (state.resolvedCandidates.isNotEmpty()) {
                    state.resolvedCandidates.forEach { candidate ->
                        GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 12.dp) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    candidate.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${candidate.artist} · ${candidate.bvid}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onImport,
                enabled = state.resolvedCandidates.isNotEmpty(),
            ) {
                Text("导入并播放")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
