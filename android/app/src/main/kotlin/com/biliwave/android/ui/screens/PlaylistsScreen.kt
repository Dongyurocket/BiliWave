package com.biliwave.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalHapticFeedback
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
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsScreen(
    state: BiliWaveUiState,
    activeQueueSourceId: String?,
    currentTrackId: String?,
    listState: LazyListState = rememberLazyListState(),
    onSwipeActive: (String, Boolean) -> Unit = { _, _ -> },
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
    onAppendTracksToQueue: (List<TrackItem>) -> Unit = {},
    onFavoriteTracks: (List<TrackItem>) -> Unit = {},
    onRemoveTracksFromPlaylist: (String, List<String>) -> Unit = { _, _ -> },
    onSelectionModeChanged: (Boolean) -> Unit = {},
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current

    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var expandedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingDelete by remember { mutableStateOf<PlaylistItem?>(null) }
    var playlistPendingRename by remember { mutableStateOf<PlaylistItem?>(null) }
    var playlistPendingModeConfig by remember { mutableStateOf<PlaylistItem?>(null) }
    var drawerPlaylist by remember { mutableStateOf<PlaylistItem?>(null) }
    var drawerTrackItem by remember { mutableStateOf<Pair<PlaylistItem, TrackItem>?>(null) }
    var multiSelectPlaylistId by remember { mutableStateOf<String?>(null) }
    var selectedPlaylistTrackIds by remember { mutableStateOf(setOf<String>()) }
    var renameInput by rememberSaveable { mutableStateOf("") }

    val trackById = remember(state.tracks) { state.tracks.associateBy { it.id } }

    val exitPlaylistMultiSelect: () -> Unit = {
        multiSelectPlaylistId = null
        selectedPlaylistTrackIds = emptySet()
    }
    LaunchedEffect(multiSelectPlaylistId) {
        onSelectionModeChanged(multiSelectPlaylistId != null)
    }
    DisposableEffect(Unit) {
        onDispose { onSelectionModeChanged(false) }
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
                state = listState,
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
                        val toggleExpanded: () -> Unit = {
                            val nextExpanded = if (expanded) null else playlist.id
                            expandedPlaylistId = nextExpanded
                            if (nextExpanded == null || multiSelectPlaylistId != playlist.id) {
                                exitPlaylistMultiSelect()
                            }
                        }
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 18.dp,
                            strong = expanded || isPlayingPlaylist,
                            onLongClick = { drawerPlaylist = playlist },
                            onClick = toggleExpanded,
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
                                    onClick = toggleExpanded,
                                ) {
                                    Icon(
                                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = if (expanded) "收起歌单" else "展开歌单",
                                        tint = palette.textMuted,
                                    )
                                }
                                IconButton(onClick = { drawerPlaylist = playlist }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = "歌单更多操作",
                                        tint = colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    if (expanded) {
                        val selectionModeForPlaylist = multiSelectPlaylistId == playlist.id
                        if (selectionModeForPlaylist) {
                            item(
                                key = "playlist_selection_${playlist.id}",
                                contentType = "playlist_selection",
                            ) {
                                val selectedTracks = playlistTracks.filter {
                                    it.id in selectedPlaylistTrackIds
                                }
                                val allSelected = playlistTracks.isNotEmpty() &&
                                    playlistTracks.all { it.id in selectedPlaylistTrackIds }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "已选 ${selectedPlaylistTrackIds.size} 首",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colorScheme.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = {
                                                selectedPlaylistTrackIds = if (allSelected) {
                                                    emptySet()
                                                } else {
                                                    playlistTracks.map { it.id }.toSet()
                                                }
                                            },
                                        ) {
                                            Text(if (allSelected) "取消全选" else "全选")
                                        }
                                        TextButton(onClick = { exitPlaylistMultiSelect() }) {
                                            Text("完成")
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        FilledTonalButton(
                                            onClick = {
                                                onAppendTracksToQueue(selectedTracks)
                                                exitPlaylistMultiSelect()
                                            },
                                            enabled = selectedTracks.isNotEmpty(),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text("加入队列")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                onFavoriteTracks(selectedTracks)
                                                exitPlaylistMultiSelect()
                                            },
                                            enabled = selectedTracks.isNotEmpty(),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text("收藏")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                onRemoveTracksFromPlaylist(
                                                    playlist.id,
                                                    selectedPlaylistTrackIds.toList(),
                                                )
                                                exitPlaylistMultiSelect()
                                            },
                                            enabled = selectedTracks.isNotEmpty(),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text("移出歌单")
                                        }
                                    }
                                }
                            }
                        } else {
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
                                    item(key = "tb_multiselect_${playlist.id}") {
                                        OutlinedButton(
                                            onClick = {
                                                multiSelectPlaylistId = playlist.id
                                                selectedPlaylistTrackIds = emptySet()
                                            },
                                            enabled = playlistTracks.isNotEmpty(),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Text("多选管理")
                                        }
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
                                val isCurrentTrack = isPlayingPlaylist && track.id == currentTrackId
                                val selected = track.id in selectedPlaylistTrackIds
                                val rowKey = "playlist_${playlist.id}_${track.id}"
                                val dismissState = rememberSwipeToDismissBoxState(
                                    confirmValueChange = { target ->
                                        when (target) {
                                            SwipeToDismissBoxValue.StartToEnd -> {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onPlayNextTrack(track)
                                                false
                                            }
                                            SwipeToDismissBoxValue.EndToStart -> {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onRemoveTrackFromPlaylist(playlist.id, track.id)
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

                                // A-09: Clicking a track inside a playlist plays strictly within this playlist queue!
                                SwipeToDismissBox(
                                    state = dismissState,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp),
                                    backgroundContent = {
                                        PlaylistTrackSwipeBackground(dismissState)
                                    },
                                    enableDismissFromStartToEnd = true,
                                    enableDismissFromEndToStart = true,
                                    gesturesEnabled = !selectionModeForPlaylist,
                                ) {
                                    GlassCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        cornerRadius = 14.dp,
                                        strong = isCurrentTrack || (selectionModeForPlaylist && selected),
                                        onClick = {
                                            if (selectionModeForPlaylist) {
                                                selectedPlaylistTrackIds = if (selected) {
                                                    selectedPlaylistTrackIds - track.id
                                                } else {
                                                    selectedPlaylistTrackIds + track.id
                                                }
                                            } else {
                                                onPlayTrackInPlaylist(playlist, track)
                                            }
                                        },
                                        onLongClick = if (selectionModeForPlaylist) {
                                            null
                                        } else {
                                            { drawerTrackItem = playlist to track }
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (selectionModeForPlaylist) {
                                                Checkbox(
                                                    checked = selected,
                                                    onCheckedChange = {
                                                        selectedPlaylistTrackIds = if (selected) {
                                                            selectedPlaylistTrackIds - track.id
                                                        } else {
                                                            selectedPlaylistTrackIds + track.id
                                                        }
                                                    },
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                            }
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
                                            if (!selectionModeForPlaylist) {
                                                IconButton(onClick = { drawerTrackItem = playlist to track }) {
                                                    Icon(
                                                        Icons.Rounded.MoreVert,
                                                        contentDescription = "曲目操作",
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
        }
    }

    drawerPlaylist?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val drawerTracks = target.trackIds.mapNotNull { trackById[it] }
        val drawerCover = drawerTracks.firstOrNull { it.cover.isNotBlank() }?.cover
        val drawerPlaying = activeQueueSourceId == target.id && currentTrackId != null
        ModalBottomSheet(
            onDismissRequest = { drawerPlaylist = null },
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
                    modifier = Modifier.padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = drawerCover,
                        sizeDp = 56,
                        cornerRadiusDp = 14,
                        contentDescription = target.name,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = target.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${drawerTracks.size} 首曲目",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (drawerPlaying) {
                                PlaylistDrawerBadge("播放中", palette.accentPink)
                            }
                            target.resolvedDefaultPlayMode?.let { mode ->
                                PlaylistDrawerBadge("默认：${mode.labelZh}", palette.accentCyan)
                            }
                        }
                    }
                }
                PlaylistDrawerAction(
                    label = "顺序播放",
                    icon = Icons.Rounded.PlayArrow,
                    tint = palette.accentPink,
                ) {
                    onPlayPlaylist(target)
                    drawerPlaylist = null
                }
                PlaylistDrawerAction(
                    label = "随机播放",
                    icon = Icons.Rounded.Shuffle,
                    tint = palette.accentCyan,
                ) {
                    onShufflePlaylist(target)
                    drawerPlaylist = null
                }
                PlaylistDrawerAction(
                    label = "追加到当前队列",
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    tint = palette.accentCyan,
                ) {
                    onAppendPlaylistToQueue(target)
                    drawerPlaylist = null
                }
                PlaylistDrawerAction(
                    label = "重命名",
                    icon = Icons.Rounded.Edit,
                    tint = palette.accentCyan,
                ) {
                    playlistPendingRename = target
                    renameInput = target.name
                    drawerPlaylist = null
                }
                PlaylistDrawerAction(
                    label = "设置默认播放模式",
                    icon = Icons.Rounded.Tune,
                    tint = palette.accentCyan,
                ) {
                    playlistPendingModeConfig = target
                    drawerPlaylist = null
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.subtleItemFill,
                )
                PlaylistDrawerAction(
                    label = "删除歌单",
                    icon = Icons.Rounded.DeleteOutline,
                    tint = colorScheme.error,
                    labelColor = colorScheme.error,
                ) {
                    playlistPendingDelete = target
                    drawerPlaylist = null
                }
            }
        }
    }

    drawerTrackItem?.let { (playlist, track) ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isCurrent = activeQueueSourceId == playlist.id && currentTrackId == track.id
        ModalBottomSheet(
            onDismissRequest = { drawerTrackItem = null },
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
                    modifier = Modifier.padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = track.cover,
                        sizeDp = 52,
                        cornerRadiusDp = 12,
                        contentDescription = track.title,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (isCurrent) {
                                PlaylistDrawerBadge("播放中", palette.accentPink)
                            }
                            if (!track.quality.isNullOrBlank()) {
                                PlaylistDrawerBadge(track.quality, palette.accentCyan)
                            }
                        }
                    }
                }
                PlaylistDrawerAction(
                    label = "下一首播放",
                    icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    tint = palette.accentCyan,
                ) {
                    onPlayNextTrack(track)
                    drawerTrackItem = null
                }
                PlaylistDrawerAction(
                    label = "加入播放队列",
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    tint = palette.accentCyan,
                ) {
                    onAppendTrackToQueue(track)
                    drawerTrackItem = null
                }
                PlaylistDrawerAction(
                    label = "多选管理",
                    icon = Icons.Rounded.Check,
                    tint = palette.accentCyan,
                ) {
                    expandedPlaylistId = playlist.id
                    multiSelectPlaylistId = playlist.id
                    selectedPlaylistTrackIds = setOf(track.id)
                    drawerTrackItem = null
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.subtleItemFill,
                )
                PlaylistDrawerAction(
                    label = "移出本歌单",
                    icon = Icons.Rounded.Close,
                    tint = colorScheme.error,
                    labelColor = colorScheme.error,
                ) {
                    onRemoveTrackFromPlaylist(playlist.id, track.id)
                    drawerTrackItem = null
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

@Composable
private fun PlaylistTrackSwipeBackground(state: SwipeToDismissBoxState) {
    val palette = BiliWaveTheme.colors
    val direction = state.dismissDirection
    val background = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> palette.accentCyan
        SwipeToDismissBoxValue.EndToStart -> Color(0xFFD97706)
        else -> Color.Transparent
    }
    val alignment = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
        SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
        else -> Alignment.Center
    }
    val label = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> "下一首播放"
        SwipeToDismissBoxValue.EndToStart -> "移出本歌单"
        else -> null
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
                    imageVector = if (direction == SwipeToDismissBoxValue.StartToEnd) {
                        Icons.AutoMirrored.Rounded.PlaylistPlay
                    } else {
                        Icons.Rounded.Close
                    },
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
private fun PlaylistDrawerBadge(text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = tint.copy(alpha = 0.16f),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun PlaylistDrawerAction(
    label: String,
    icon: ImageVector,
    tint: Color,
    labelColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = labelColor,
        )
    }
}
