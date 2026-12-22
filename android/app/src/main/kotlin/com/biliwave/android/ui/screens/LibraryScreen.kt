package com.biliwave.android.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard

@Composable
fun LibraryScreen(
    state: BiliWaveUiState,
    currentTrackId: String?,
    onPlayTrack: (TrackItem) -> Unit,
    onPlayAllVisible: () -> Unit,
    onShuffleAllVisible: () -> Unit,
    onPlayNext: (TrackItem) -> Unit,
    onAppendToQueue: (TrackItem) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onDeleteTrack: (TrackItem) -> Unit,
    onAddTrackToPlaylist: (playlistId: String, trackId: String) -> Unit,
    onCreatePlaylistAndAddTrack: (name: String, trackId: String) -> Unit,
    onCleanNames: () -> Unit,
    onToggleFavoritesOnly: () -> Unit,
    onToggleCachedOnly: () -> Unit,
    onUpdateLibrarySearch: (String) -> Unit,
    onImportLocalAudioUris: (List<Uri>) -> Unit,
    onOpenImportDialog: () -> Unit,
    onCloseImportDialog: () -> Unit,
    onUpdateImportInput: (String) -> Unit,
    onResolveImportUrl: () -> Unit,
    onConfirmImport: (selected: List<ResolvedBiliCandidate>, newPlaylistName: String?) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    val visibleTracks = remember(
        state.tracks,
        state.favoritesOnly,
        state.cachedOnly,
        state.librarySearchQuery,
        state.cachedTrackKeys,
    ) {
        BiliWaveViewModel.filterLibraryTracks(state)
    }

    var trackPendingDelete by remember { mutableStateOf<TrackItem?>(null) }
    var trackPendingAddPlaylist by remember { mutableStateOf<TrackItem?>(null) }

    val localAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onImportLocalAudioUris(uris)
        }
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
                Text("曲库", style = MaterialTheme.typography.headlineMedium, color = colorScheme.onBackground)
                Text(
                    "共 ${state.tracks.size} 首 · 当前显示 ${visibleTracks.size} 首",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { localAudioPicker.launch(arrayOf("audio/*")) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("本地")
                }
                FilledTonalButton(
                    onClick = onOpenImportDialog,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("导入")
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Local library search bar (DEC-06 Plan A)
        OutlinedTextField(
            value = state.librarySearchQuery,
            onValueChange = onUpdateLibrarySearch,
            placeholder = { Text("搜索曲库歌名、歌手或 BV 号") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (state.librarySearchQuery.isNotEmpty()) {
                    IconButton(onClick = { onUpdateLibrarySearch("") }) {
                        Icon(Icons.Rounded.Clear, contentDescription = "清空搜索")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(8.dp))

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = "chip_favorites", contentType = "filter_chip") {
                FilterChip(
                    selected = state.favoritesOnly,
                    onClick = onToggleFavoritesOnly,
                    label = { Text("仅看收藏") },
                )
            }
            item(key = "chip_cached", contentType = "filter_chip") {
                FilterChip(
                    selected = state.cachedOnly,
                    onClick = onToggleCachedOnly,
                    leadingIcon = { Icon(Icons.Rounded.DownloadDone, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("离线已缓存") },
                )
            }
            item(key = "chip_clean_names", contentType = "filter_chip") {
                FilterChip(
                    selected = false,
                    onClick = onCleanNames,
                    leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("智能洗歌名") },
                )
            }
        }

        if (visibleTracks.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = onPlayAllVisible,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("播放全部 (${visibleTracks.size})")
                }
                OutlinedButton(
                    onClick = onShuffleAllVisible,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("随机播放")
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (visibleTracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                val emptyText = when {
                    state.librarySearchQuery.isNotBlank() -> "未在曲库中找到匹配「${state.librarySearchQuery}」的曲目"
                    state.cachedOnly -> "暂无已缓存或本地音频，开启边播边缓存并播歌后将自动离线可用"
                    state.favoritesOnly -> "暂无收藏曲目"
                    else -> "曲库为空，点击右上角「导入」添加 B 站链接或选择「本地」音频"
                }
                Text(
                    text = emptyText,
                    color = palette.textMuted,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(
                    items = visibleTracks,
                    key = { it.id },
                    contentType = { "library_track" },
                ) { track ->
                    val isCached = BiliWaveViewModel.isTrackCachedForUi(track, state.cachedTrackKeys)
                    TrackRowCard(
                        track = track,
                        isPlayingCurrent = track.id == currentTrackId,
                        isCached = isCached,
                        onPlay = { onPlayTrack(track) },
                        onToggleFavorite = { onToggleFavorite(track) },
                        onPlayNext = { onPlayNext(track) },
                        onAppendToQueue = { onAppendToQueue(track) },
                        onRequestAddToPlaylist = { trackPendingAddPlaylist = track },
                        onRequestDelete = { trackPendingDelete = track },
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

    trackPendingAddPlaylist?.let { targetTrack ->
        AddTrackToPlaylistDialog(
            track = targetTrack,
            playlists = state.playlists,
            onDismiss = { trackPendingAddPlaylist = null },
            onSelectPlaylist = { plId ->
                onAddTrackToPlaylist(plId, targetTrack.id)
                trackPendingAddPlaylist = null
            },
            onCreatePlaylistAndAdd = { name ->
                onCreatePlaylistAndAddTrack(name, targetTrack.id)
                trackPendingAddPlaylist = null
            },
        )
    }

    // A-09: Delete track confirmation dialog
    trackPendingDelete?.let { pending ->
        AlertDialog(
            onDismissRequest = { trackPendingDelete = null },
            title = { Text("确认删除曲目？") },
            text = {
                Text(
                    text = "将从曲库及所有歌单中移除「${pending.title}」，并清理其关联缓存。",
                    color = colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteTrack(pending)
                        trackPendingDelete = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { trackPendingDelete = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun TrackRowCard(
    track: TrackItem,
    isPlayingCurrent: Boolean,
    isCached: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    onAppendToQueue: () -> Unit,
    onRequestAddToPlaylist: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    var showMoreMenu by remember { mutableStateOf(false) }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        strong = isPlayingCurrent,
        onClick = onPlay,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkThumb(
                coverUrl = track.cover,
                sizeDp = 48,
                cornerRadiusDp = 12,
                contentDescription = track.title,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isPlayingCurrent) palette.accentPink else colorScheme.onSurface,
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
                        if (!track.localPath.isNullOrBlank()) {
                            append(" · 本地")
                        } else if (isCached) {
                            append(" · 已缓存")
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = when {
                        isPlayingCurrent -> palette.accentCyan
                        isCached -> palette.accentSuccess
                        else -> colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (track.favorite) "取消收藏" else "收藏",
                    tint = if (track.favorite) palette.accentPink else colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { showMoreMenu = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = showMoreMenu,
                    onDismissRequest = { showMoreMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("下一首播放") },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, contentDescription = null)
                        },
                        onClick = {
                            showMoreMenu = false
                            onPlayNext()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("加入播放队列") },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null)
                        },
                        onClick = {
                            showMoreMenu = false
                            onAppendToQueue()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("加入歌单…") },
                        leadingIcon = {
                            Icon(Icons.Rounded.LibraryAdd, contentDescription = null)
                        },
                        onClick = {
                            showMoreMenu = false
                            onRequestAddToPlaylist()
                        },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("从曲库删除", color = colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = colorScheme.error,
                            )
                        },
                        onClick = {
                            showMoreMenu = false
                            onRequestDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AddTrackToPlaylistDialog(
    track: TrackItem,
    playlists: List<PlaylistItem>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (String) -> Unit,
    onCreatePlaylistAndAdd: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    var newName by rememberSaveable(track.id) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("加入歌单") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (playlists.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(
                            items = playlists,
                            key = { it.id },
                        ) { pl ->
                            val alreadyIn = pl.trackIds.contains(track.id)
                            GlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 12.dp,
                                onClick = { onSelectPlaylist(pl.id) },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = pl.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (alreadyIn) "已在歌单" else "${pl.trackIds.size} 首",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (alreadyIn) palette.accentCyan else colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = "暂无歌单，可在下方直接新建并加入",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("新建歌单并加入") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val clean = newName.trim()
                            if (clean.isNotEmpty()) {
                                onCreatePlaylistAndAdd(clean)
                            }
                        },
                        enabled = newName.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text("创建")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun ImportBilibiliDialog(
    state: BiliWaveUiState,
    onDismiss: () -> Unit,
    onInputChange: (String) -> Unit,
    onResolve: () -> Unit,
    onImport: (selected: List<ResolvedBiliCandidate>, newPlaylistName: String?) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val selectedIndices = remember { mutableStateListOf<Int>() }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(state.resolvedCandidates) {
        selectedIndices.clear()
        selectedIndices.addAll(state.resolvedCandidates.indices)
    }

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
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.resolvedCandidates.size > 1) {
                        val allSelected = selectedIndices.size == state.resolvedCandidates.size
                        TextButton(
                            onClick = {
                                selectedIndices.clear()
                                if (!allSelected) {
                                    selectedIndices.addAll(state.resolvedCandidates.indices)
                                }
                            },
                        ) {
                            Text(if (allSelected) "取消全选" else "全选 (${state.resolvedCandidates.size}P)")
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }
                    FilledTonalButton(
                        onClick = onResolve,
                        enabled = !state.isResolving,
                    ) {
                        if (state.isResolving) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text("解析链接")
                    }
                }
                if (state.resolvedCandidates.isNotEmpty()) {
                    // A-09 & DEC-06: Scrollable multi-P selection list + optional new playlist
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(
                            items = state.resolvedCandidates,
                            key = { idx, c -> "${idx}_${c.bvid}_${c.cid}_${c.page}" },
                            contentType = { _, _ -> "resolved_candidate" },
                        ) { index, candidate ->
                            val checked = selectedIndices.contains(index)
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (checked) selectedIndices.remove(index) else selectedIndices.add(index)
                                    },
                                cornerRadius = 12.dp,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            if (isChecked) {
                                                if (!selectedIndices.contains(index)) selectedIndices.add(index)
                                            } else {
                                                selectedIndices.remove(index)
                                            }
                                        },
                                    )
                                    ArtworkThumb(
                                        coverUrl = candidate.cover,
                                        sizeDp = 40,
                                        cornerRadiusDp = 10,
                                        contentDescription = candidate.title,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (state.resolvedCandidates.size > 1) {
                                                "P${candidate.page} · ${candidate.title}"
                                            } else {
                                                candidate.title
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colorScheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = buildString {
                                                append(candidate.artist)
                                                append(" · ")
                                                append(candidate.bvid)
                                                if (candidate.duration > 0L) {
                                                    append(" · ")
                                                    append(formatMs(candidate.duration * 1000L))
                                                }
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        label = { Text("可选：同时创建新歌单名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            val selected = selectedIndices
                .sorted()
                .mapNotNull { state.resolvedCandidates.getOrNull(it) }
            Button(
                onClick = { onImport(selected, newPlaylistName.trim().ifBlank { null }) },
                enabled = selected.isNotEmpty(),
            ) {
                Text("导入并播放 (${selected.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
