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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.theme.BiliCyan
import com.biliwave.android.ui.theme.BiliPink
import com.biliwave.android.ui.theme.GlassCard
import com.biliwave.android.ui.theme.TextMuted
import com.biliwave.android.ui.theme.TextPrimary
import com.biliwave.android.ui.theme.TextSecondary

@Composable
fun PlaylistsScreen(
    state: BiliWaveUiState,
    onCreatePlaylist: (String) -> Unit,
    onPlayPlaylist: (PlaylistItem) -> Unit,
    onDeletePlaylist: (PlaylistItem) -> Unit,
    onRemoveTrackFromPlaylist: (playlistId: String, trackId: String) -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var expandedPlaylistId by remember { mutableStateOf<String?>(null) }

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
                Text("歌单", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
                Text("共 ${state.playlists.size} 个自建歌单", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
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
                Text("还没有歌单，点击右上角创建一个吧", color = TextMuted)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.playlists, key = { it.id }) { playlist ->
                    val expanded = expandedPlaylistId == playlist.id
                    val playlistTracks = playlist.trackIds.mapNotNull { trackById[it] }
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 18.dp,
                        onClick = {
                            expandedPlaylistId = if (expanded) null else playlist.id
                        },
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.QueueMusic, contentDescription = null, tint = BiliCyan)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${playlistTracks.size} 首曲目",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = TextSecondary,
                                    )
                                }
                                IconButton(onClick = { onPlayPlaylist(playlist) }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "播放歌单", tint = BiliPink)
                                }
                                IconButton(onClick = { onDeletePlaylist(playlist) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除歌单", tint = TextMuted)
                                }
                            }

                            if (expanded) {
                                Spacer(modifier = Modifier.height(8.dp))
                                if (playlistTracks.isEmpty()) {
                                    Text("歌单暂无曲目，可在曲库点击「加入歌单」添加", color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                                } else {
                                    playlistTracks.forEach { track ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            TextButton(
                                                onClick = { onPlayTrack(track) },
                                                modifier = Modifier.weight(1f),
                                            ) {
                                                Text(
                                                    text = "${track.title} - ${track.artist}",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    color = TextPrimary,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                            IconButton(onClick = { onRemoveTrackFromPlaylist(playlist.id, track.id) }) {
                                                Icon(Icons.Rounded.Close, contentDescription = "移出歌单", tint = TextMuted)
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
}
