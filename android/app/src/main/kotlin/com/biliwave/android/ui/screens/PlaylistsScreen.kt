package com.biliwave.android.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.playModeIcon
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard

@Composable
fun PlaylistsScreen(
    state: BiliWaveUiState,
    activeQueueSourceId: String?,
    currentTrackId: String?,
    onCreatePlaylist: (String) -> Unit,
    onRenamePlaylist: (playlistId: String, newName: String) -> Unit,
    onSetPlaylistDefaultPlayMode: (playlistId: String, mode: PlayMode?) -> Unit,
    onPlayPlaylist: (PlaylistItem) -> Unit,
    onShufflePlaylist: (PlaylistItem) -> Unit,
    onAppendPlaylistToQueue: (PlaylistItem) -> Unit,
    onDeletePlaylist: (PlaylistItem) -> Unit,
    onRemoveTrackFromPlaylist: (playlistId: String, trackId: String) -> Unit,
    onPlayTrackInPlaylist: (PlaylistItem, TrackItem) -> Unit,
    onPlayNextTrack: (TrackItem) -> Unit,
    onAppendTrackToQueue: (TrackItem) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var expandedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingDelete by remember { mutableStateOf<PlaylistItem?>(null) }
    var playlistPendingRename by remember { mutableStateOf<PlaylistItem?>(null) }
    var playlistPendingModeConfig by remember { mutableStateOf<PlaylistItem?>(null) }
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
                    val isPlayingPlaylist = activeQueueSourceId == playlist.id && currentTrackId != null
                    val defaultMode = playlist.resolvedDefaultPlayMode

                    item(
                        key = "playlist_header_${playlist.id}",
                        contentType = "playlist_header",
                    ) {
                        var showPlaylistMoreMenu by remember(playlist.id) { mutableStateOf(false) }

                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 18.dp,
                            strong = expanded || isPlayingPlaylist,
                            onClick = {
                                expandedPlaylistId = if (expanded) null else playlist.id
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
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
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = playlist.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (isPlayingPlaylist) palette.accentPink else colorScheme.onSurface,
                                            fontWeight = if (isPlayingPlaylist) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isPlayingPlaylist) {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = palette.accentPink.copy(alpha = 0.16f),
                                            ) {
                                                Text(
                                                    text = "播放中",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.accentPink,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = buildString {
                                            append("${playlistTracks.size} 首曲目")
                                            if (defaultMode != null) {
                                                append(" · 默认：${defaultMode.labelZh}")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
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
                                        expandedPlaylistId = if (expanded) null else playlist.id
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = if (expanded) "收起歌单" else "展开歌单",
                                        tint = palette.textMuted,
                                    )
                                }
                                Box {
                                    IconButton(onClick = { showPlaylistMoreMenu = true }) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = "歌单更多操作",
                                            tint = colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showPlaylistMoreMenu,
                                        onDismissRequest = { showPlaylistMoreMenu = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("重命名") },
                                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                            onClick = {
                                                showPlaylistMoreMenu = false
                                                playlistPendingRename = playlist
                                                renameInput = playlist.name
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    "设置默认播放模式" + (defaultMode?.let { "（${it.labelZh}）" } ?: ""),
                                                )
                                            },
                                            leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                                            onClick = {
                                                showPlaylistMoreMenu = false
                                                playlistPendingModeConfig = playlist
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("加入当前队列") },
                                            leadingIcon = {
                                                Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null)
                                            },
                                            onClick = {
                                                showPlaylistMoreMenu = false
                                                onAppendPlaylistToQueue(playlist)
                                            },
                                        )
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text("删除歌单", color = colorScheme.error) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Rounded.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = colorScheme.error,
                                                )
                                            },
                                            onClick = {
                                                showPlaylistMoreMenu = false
                                                playlistPendingDelete = playlist
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (expanded) {
                        // Expanded compact toolbar above tracks
                        item(
                            key = "playlist_toolbar_${playlist.id}",
                            contentType = "playlist_toolbar",
                        ) {
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                item(key = "tb_play_${playlist.id}") {
                                    FilledTonalButton(
                                        onClick = { onPlayPlaylist(playlist) },
                                        enabled = playlistTracks.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("顺序播放")
                                    }
                                }
                                item(key = "tb_shuffle_${playlist.id}") {
                                    OutlinedButton(
                                        onClick = { onShufflePlaylist(playlist) },
                                        enabled = playlistTracks.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("随机播放")
                                    }
                                }
                                item(key = "tb_append_${playlist.id}") {
                                    OutlinedButton(
                                        onClick = { onAppendPlaylistToQueue(playlist) },
                                        enabled = playlistTracks.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.PlaylistAdd,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("加入队列")
                                    }
                                }
                                if (defaultMode != null) {
                                    item(key = "tb_mode_${playlist.id}") {
                                        FilterChip(
                                            selected = true,
                                            onClick = { playlistPendingModeConfig = playlist },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = playModeIcon(defaultMode),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            label = { Text("默认：${defaultMode.labelZh}") },
                                        )
                                    }
                                }
                            }
                        }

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
                                var showTrackMenu by remember(playlist.id, track.id) { mutableStateOf(false) }
                                val isCurrentTrack = isPlayingPlaylist && track.id == currentTrackId

                                // A-09: Clicking a track inside a playlist plays strictly within this playlist queue!
                                GlassCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp),
                                    cornerRadius = 14.dp,
                                    strong = isCurrentTrack,
                                    onClick = { onPlayTrackInPlaylist(playlist, track) },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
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
                                                color = if (isCurrentTrack) palette.accentPink else colorScheme.onSurface,
                                                fontWeight = if (isCurrentTrack) FontWeight.SemiBold else FontWeight.Normal,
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
                                        Box {
                                            IconButton(onClick = { showTrackMenu = true }) {
                                                Icon(
                                                    Icons.Rounded.MoreVert,
                                                    contentDescription = "曲目操作",
                                                    tint = palette.textMuted,
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showTrackMenu,
                                                onDismissRequest = { showTrackMenu = false },
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text("下一首播放") },
                                                    leadingIcon = {
                                                        Icon(
                                                            Icons.AutoMirrored.Rounded.PlaylistPlay,
                                                            contentDescription = null,
                                                        )
                                                    },
                                                    onClick = {
                                                        showTrackMenu = false
                                                        onPlayNextTrack(track)
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("加入播放队列") },
                                                    leadingIcon = {
                                                        Icon(
                                                            Icons.AutoMirrored.Rounded.PlaylistAdd,
                                                            contentDescription = null,
                                                        )
                                                    },
                                                    onClick = {
                                                        showTrackMenu = false
                                                        onAppendTrackToQueue(track)
                                                    },
                                                )
                                                HorizontalDivider()
                                                DropdownMenuItem(
                                                    text = { Text("移出本歌单") },
                                                    leadingIcon = {
                                                        Icon(Icons.Rounded.Close, contentDescription = null)
                                                    },
                                                    onClick = {
                                                        showTrackMenu = false
                                                        onRemoveTrackFromPlaylist(playlist.id, track.id)
                                                    },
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

    // Playlist default play mode selector dialog (DEC-B Option 1)
    playlistPendingModeConfig?.let { target ->
        val currentSelection = target.resolvedDefaultPlayMode
        val options: List<Pair<PlayMode?, String>> = listOf(
            null to "跟随全局",
            PlayMode.LIST_LOOP to PlayMode.LIST_LOOP.labelZh,
            PlayMode.SHUFFLE to PlayMode.SHUFFLE.labelZh,
            PlayMode.REPEAT_ONE to PlayMode.REPEAT_ONE.labelZh,
            PlayMode.ORDER_ONCE to PlayMode.ORDER_ONCE.labelZh,
        )
        AlertDialog(
            onDismissRequest = { playlistPendingModeConfig = null },
            title = { Text("默认播放模式") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "为「${target.name}」指定启动播放时的默认模式（手动点随机播放或切模式仍优先）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    options.forEach { (mode, label) ->
                        val selected = currentSelection == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSetPlaylistDefaultPlayMode(target.id, mode)
                                    playlistPendingModeConfig = null
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    onSetPlaylistDefaultPlayMode(target.id, mode)
                                    playlistPendingModeConfig = null
                                },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (selected) palette.accentPink else colorScheme.onSurface,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { playlistPendingModeConfig = null }) {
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
