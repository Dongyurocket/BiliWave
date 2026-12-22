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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard

@Composable
fun PlaylistsScreen(
    state: BiliWaveUiState,
    onCreatePlaylist: (String) -> Unit,
    onRenamePlaylist: (playlistId: String, newName: String) -> Unit,
    onPlayPlaylist: (PlaylistItem) -> Unit,
    onDeletePlaylist: (PlaylistItem) -> Unit,
    onRemoveTrackFromPlaylist: (playlistId: String, trackId: String) -> Unit,
    onPlayTrackInPlaylist: (PlaylistItem, TrackItem) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var expandedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingDelete by remember { mutableStateOf<PlaylistItem?>(null) }
    var playlistPendingRename by remember { mutableStateOf<PlaylistItem?>(null) }
    var renameInput by rememberSaveable { mutableStateOf("") }

    val trackById = remember(state.tracks) { state.tracks.associateBy { it.id } }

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
                Text("歌单", style = MaterialTheme.typography.headlineMedium, color = colorScheme.onBackground)
                Text(
                    text = "共 ${state.playlists.size} 个自建歌单",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = { showCreateDialog = true }) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("新建歌单")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (state.playlists.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text("还没有歌单，点击右上角创建一个吧", color = palette.textMuted)
            }
        } else {
            // A-11: Flatten expanded playlist tracks into top-level LazyColumn items so 500+ track
            // playlists recycle lazily at 60fps+ instead of eagerly rendering inside one item.
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.playlists.forEach { playlist ->
                    val expanded = expandedPlaylistId == playlist.id
                    val playlistTracks = playlist.trackIds.mapNotNull { trackById[it] }
                    val playlistCover = playlistTracks.firstOrNull { it.cover.isNotBlank() }?.cover

                    item(
                        key = "playlist_header_${playlist.id}",
                        contentType = "playlist_header",
                    ) {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 18.dp,
                            strong = expanded,
                            onClick = {
                                expandedPlaylistId = if (expanded) null else playlist.id
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArtworkThumb(
                                    coverUrl = playlistCover,
                                    sizeDp = 48,
                                    cornerRadiusDp = 12,
                                    contentDescription = playlist.name,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${playlistTracks.size} 首曲目",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { onPlayPlaylist(playlist) }) {
                                    Icon(
                                        Icons.Rounded.PlayArrow,
                                        contentDescription = "播放歌单",
                                        tint = palette.accentPink,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        playlistPendingRename = playlist
                                        renameInput = playlist.name
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.Edit,
                                        contentDescription = "重命名歌单",
                                        tint = colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { playlistPendingDelete = playlist }) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除歌单",
                                        tint = palette.textMuted,
                                    )
                                }
                                Icon(
                                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (expanded) "收起歌单" else "展开歌单",
                                    tint = palette.textMuted,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    if (expanded) {
                        if (playlistTracks.isEmpty()) {
                            item(
                                key = "playlist_empty_${playlist.id}",
                                contentType = "playlist_empty",
                            ) {
                                GlassCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp),
                                    cornerRadius = 14.dp,
                                ) {
                                    Text(
                                        text = "歌单暂无曲目，可在曲库点击「加入歌单」添加",
                                        color = palette.textMuted,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(14.dp),
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = playlistTracks,
                                key = { idx, track -> "playlist_${playlist.id}_track_${idx}_${track.id}" },
                                contentType = { _, _ -> "playlist_track" },
                            ) { _, track ->
                                // A-09: Clicking a track inside a playlist plays strictly within this playlist queue!
                                GlassCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp),
                                    cornerRadius = 14.dp,
                                    onClick = { onPlayTrackInPlaylist(playlist, track) },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ArtworkThumb(
                                            coverUrl = track.cover,
                                            sizeDp = 38,
                                            cornerRadiusDp = 10,
                                            contentDescription = track.title,
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = track.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = track.artist,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        IconButton(onClick = { onRemoveTrackFromPlaylist(playlist.id, track.id) }) {
                                            Icon(
                                                Icons.Rounded.Close,
                                                contentDescription = "移出歌单",
                                                tint = palette.textMuted,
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
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("新建歌单") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("歌单名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newPlaylistName.isNotBlank()) {
                            onCreatePlaylist(newPlaylistName.trim())
                            newPlaylistName = ""
                            showCreateDialog = false
                        }
                    },
                ) {
                    Text("创建")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    // DEC-06: Playlist rename dialog
    playlistPendingRename?.let { target ->
        AlertDialog(
            onDismissRequest = { playlistPendingRename = null },
            title = { Text("重命名歌单") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("新歌单名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameInput.isNotBlank()) {
                            onRenamePlaylist(target.id, renameInput.trim())
                            playlistPendingRename = null
                        }
                    },
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistPendingRename = null }) {
                    Text("取消")
                }
            },
        )
    }

    // A-09: Delete playlist confirmation dialog
    playlistPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { playlistPendingDelete = null },
            title = { Text("确认删除歌单？") },
            text = {
                Text(
                    text = "将删除歌单「${target.name}」（曲库中的曲目不会被删除）。",
                    color = colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeletePlaylist(target)
                        playlistPendingDelete = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistPendingDelete = null }) {
                    Text("取消")
                }
            },
        )
    }
}
