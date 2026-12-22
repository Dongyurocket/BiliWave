package com.biliwave.android.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.LibrarySortOrder
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.TrimEditorDialog
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard
import kotlin.math.abs
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: BiliWaveUiState,
    currentTrackId: String?,
    listState: LazyListState = rememberLazyListState(),
    onSwipeActive: (String, Boolean) -> Unit = { _, _ -> },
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
    onAppendTracksToQueue: (List<TrackItem>) -> Unit = {},
    onFavoriteTracks: (List<TrackItem>) -> Unit = {},
    onDeleteTracks: (List<TrackItem>) -> Unit = {},
    onAddTracksToPlaylist: (String, List<String>) -> Unit = { _, _ -> },
    onCreatePlaylistAndAddTracks: (String, List<String>) -> Unit = { _, _ -> },
    onSelectLibrarySortOrder: (LibrarySortOrder) -> Unit = {},
    onUpdateTrackMeta: (String, String, String) -> Unit = { _, _, _ -> },
    onUpdateTrackTrim: (String, Double, Double) -> Unit = { _, _, _ -> },
    onSplitChapters: (TrackItem) -> Unit = {},
    onSelectionModeChanged: (Boolean) -> Unit = {},
    progressStateFlow: StateFlow<PlaybackProgressState>? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val visibleTracks = remember(
        state.tracks,
        state.favoritesOnly,
        state.cachedOnly,
        state.librarySearchQuery,
        state.librarySortOrder,
        state.cachedTrackKeys,
    ) {
        BiliWaveViewModel.filterLibraryTracks(state)
    }

    var trackPendingDelete by remember { mutableStateOf<TrackItem?>(null) }
    var trackPendingAddPlaylist by remember { mutableStateOf<TrackItem?>(null) }
    var drawerTrack by remember { mutableStateOf<TrackItem?>(null) }
    var editTrack by remember { mutableStateOf<TrackItem?>(null) }
    var trimTrack by remember { mutableStateOf<TrackItem?>(null) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf(setOf<String>()) }
    var showBatchPlaylistPicker by remember { mutableStateOf(false) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    val selectedTracks = remember(visibleTracks, selectedTrackIds) {
        visibleTracks.filter { it.id in selectedTrackIds }
    }
    val allVisibleSelected = visibleTracks.isNotEmpty() &&
        visibleTracks.all { it.id in selectedTrackIds }
    val exitMultiSelect: () -> Unit = {
        multiSelectMode = false
        selectedTrackIds = emptySet()
    }

    LaunchedEffect(state.tracks) {
        val validIds = state.tracks.mapTo(HashSet()) { it.id }
        if (selectedTrackIds.any { it !in validIds }) {
            selectedTrackIds = selectedTrackIds.filter { it in validIds }.toSet()
        }
    }
    LaunchedEffect(multiSelectMode) { onSelectionModeChanged(multiSelectMode) }
    DisposableEffect(Unit) {
        onDispose { onSelectionModeChanged(false) }
    }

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
        if (multiSelectMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "已选 ${selectedTrackIds.size} 首",
                    style = MaterialTheme.typography.titleMedium,
                    color = colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        selectedTrackIds = if (allVisibleSelected) {
                            emptySet()
                        } else {
                            visibleTracks.map { it.id }.toSet()
                        }
                    },
                ) {
                    Text(if (allVisibleSelected) "取消全选" else "全选")
                }
                TextButton(onClick = { exitMultiSelect() }) {
                    Text("完成")
                }
            }
        } else {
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
                    OutlinedButton(
                        onClick = {
                            selectedTrackIds = emptySet()
                            multiSelectMode = true
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("多选")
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
            item(key = "chip_sort", contentType = "filter_chip") {
                var showSortMenu by remember { mutableStateOf(false) }
                Box {
                    FilterChip(
                        selected = state.librarySortOrder != LibrarySortOrder.ADDED_DESC,
                        onClick = { showSortMenu = true },
                        leadingIcon = {
                            Icon(
                                Icons.AutoMirrored.Rounded.Sort,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("排序：${state.librarySortOrder.labelZh}") },
                    )
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                    ) {
                        LibrarySortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        order.labelZh + if (order == state.librarySortOrder) " ✓" else "",
                                    )
                                },
                                onClick = {
                                    showSortMenu = false
                                    onSelectLibrarySortOrder(order)
                                },
                            )
                        }
                    }
                }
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
                state = listState,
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
                    val rowKey = "library_${track.id}"
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { target ->
                            when (target) {
                                SwipeToDismissBoxValue.StartToEnd -> {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onPlayNext(track)
                                    false
                                }
                                SwipeToDismissBoxValue.EndToStart -> {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    trackPendingDelete = track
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
                            LibrarySwipeBackground(
                                state = dismissState,
                                startLabel = "下一首播放",
                                endLabel = "删除",
                            )
                        },
                        enableDismissFromStartToEnd = true,
                        enableDismissFromEndToStart = true,
                        gesturesEnabled = !multiSelectMode,
                    ) {
                        TrackRowCard(
                            track = track,
                            isPlayingCurrent = track.id == currentTrackId,
                            isCached = isCached,
                            onPlay = { onPlayTrack(track) },
                            onToggleFavorite = { onToggleFavorite(track) },
                            onLongPress = { drawerTrack = track },
                            onMore = { drawerTrack = track },
                            selectionMode = multiSelectMode,
                            selected = track.id in selectedTrackIds,
                            onToggleSelect = {
                                selectedTrackIds = if (track.id in selectedTrackIds) {
                                    selectedTrackIds - track.id
                                } else {
                                    selectedTrackIds + track.id
                                }
                            },
                        )
                    }
                }
            }
        }

        if (multiSelectMode) {
            Spacer(modifier = Modifier.height(8.dp))
            LibraryBatchBar(
                selectedCount = selectedTrackIds.size,
                onAddToPlaylist = { showBatchPlaylistPicker = true },
                onAddToQueue = {
                    onAppendTracksToQueue(selectedTracks)
                    exitMultiSelect()
                },
                onFavorite = {
                    onFavoriteTracks(selectedTracks)
                    exitMultiSelect()
                },
                onDelete = { showBatchDeleteConfirm = true },
            )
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

    if (showBatchPlaylistPicker) {
        AddToPlaylistDialog(
            trackTitle = "已选 ${selectedTrackIds.size} 首曲目",
            playlists = state.playlists,
            onDismiss = { showBatchPlaylistPicker = false },
            onSelectPlaylist = { playlist ->
                onAddTracksToPlaylist(playlist.id, selectedTracks.map { it.id })
                showBatchPlaylistPicker = false
                exitMultiSelect()
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAddTracks(name, selectedTracks.map { it.id })
                showBatchPlaylistPicker = false
                exitMultiSelect()
            },
        )
    }

    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text("确认删除 ${selectedTrackIds.size} 首曲目？") },
            text = {
                Text(
                    text = "将从曲库及所有歌单中移除所选曲目，并清理其关联缓存。",
                    color = colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targets = selectedTracks
                        showBatchDeleteConfirm = false
                        onDeleteTracks(targets)
                        exitMultiSelect()
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text("取消")
                }
            },
        )
    }

    editTrack?.let { target ->
        TrackMetadataEditDialog(
            track = target,
            onDismiss = { editTrack = null },
            onSave = { title, artist ->
                editTrack = null
                onUpdateTrackMeta(target.id, title, artist)
            },
        )
    }

    trimTrack?.let { target ->
        TrimEditorDialog(
            track = target,
            isCurrentTrack = target.id == currentTrackId,
            progressStateFlow = if (target.id == currentTrackId) progressStateFlow else null,
            onDismiss = { trimTrack = null },
            onSave = { trimStart, trimEnd ->
                trimTrack = null
                onUpdateTrackTrim(target.id, trimStart, trimEnd)
            },
        )
    }

    drawerTrack?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val targetCached = BiliWaveViewModel.isTrackCachedForUi(target, state.cachedTrackKeys)
        ModalBottomSheet(
            onDismissRequest = { drawerTrack = null },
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
                        coverUrl = target.cover,
                        sizeDp = 56,
                        cornerRadiusDp = 14,
                        contentDescription = target.title,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = target.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = target.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (target.id == currentTrackId) {
                                LibraryDrawerBadge("播放中", palette.accentPink)
                            }
                            if (!target.quality.isNullOrBlank()) {
                                LibraryDrawerBadge(target.quality, palette.accentCyan)
                            }
                            if (!target.localPath.isNullOrBlank()) {
                                LibraryDrawerBadge("本地", palette.accentSuccess)
                            } else if (targetCached) {
                                LibraryDrawerBadge("已缓存", palette.accentSuccess)
                            }
                            if (target.favorite) {
                                LibraryDrawerBadge("已收藏", palette.accentPink)
                            }
                        }
                    }
                }

                LibraryDrawerAction(
                    label = "下一首播放",
                    icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    tint = palette.accentCyan,
                ) {
                    onPlayNext(target)
                    drawerTrack = null
                }
                LibraryDrawerAction(
                    label = "加入播放队列",
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    tint = palette.accentCyan,
                ) {
                    onAppendToQueue(target)
                    drawerTrack = null
                }
                LibraryDrawerAction(
                    label = if (target.favorite) "取消收藏" else "收藏",
                    icon = if (target.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    tint = palette.accentPink,
                ) {
                    onToggleFavorite(target)
                    drawerTrack = null
                }
                LibraryDrawerAction(
                    label = "加入歌单…",
                    icon = Icons.Rounded.LibraryAdd,
                    tint = palette.accentCyan,
                ) {
                    trackPendingAddPlaylist = target
                    drawerTrack = null
                }
                LibraryDrawerAction(
                    label = "编辑歌名 / 歌手",
                    icon = Icons.Rounded.Edit,
                    tint = palette.accentCyan,
                ) {
                    editTrack = target
                    drawerTrack = null
                }
                LibraryDrawerAction(
                    label = "掐头去尾",
                    icon = Icons.Rounded.Tune,
                    tint = palette.accentCyan,
                ) {
                    trimTrack = target
                    drawerTrack = null
                }
                if (target.source == "bilibili" && target.duration > 360L) {
                    LibraryDrawerAction(
                        label = "按章节拆成多首歌",
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        tint = palette.accentCyan,
                    ) {
                        onSplitChapters(target)
                        drawerTrack = null
                    }
                }
                LibraryDrawerAction(
                    label = "进入多选整理",
                    icon = Icons.Rounded.Check,
                    tint = palette.accentCyan,
                ) {
                    selectedTrackIds = setOf(target.id)
                    multiSelectMode = true
                    drawerTrack = null
                }
                LibraryDrawerAction(
                    label = "浏览器打开原视频",
                    icon = Icons.Rounded.OpenInBrowser,
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    openExternalUrl(
                        context,
                        target.sourceUrl.ifBlank {
                            if (target.bvid.isNotBlank()) {
                                "https://www.bilibili.com/video/${target.bvid}"
                            } else {
                                ""
                            }
                        },
                    )
                    drawerTrack = null
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.subtleItemFill,
                )
                LibraryDrawerAction(
                    label = "从曲库删除",
                    icon = Icons.Rounded.DeleteOutline,
                    tint = colorScheme.error,
                    labelColor = colorScheme.error,
                ) {
                    trackPendingDelete = target
                    drawerTrack = null
                }
            }
        }
    }
}

@Composable
private fun LibraryBatchBar(
    selectedCount: Int,
    onAddToPlaylist: () -> Unit,
    onAddToQueue: () -> Unit,
    onFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val enabled = selectedCount > 0
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        strong = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibraryBatchActionButton(
                label = "加入歌单",
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                enabled = enabled,
                onClick = onAddToPlaylist,
            )
            LibraryBatchActionButton(
                label = "加入队列",
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                enabled = enabled,
                onClick = onAddToQueue,
            )
            LibraryBatchActionButton(
                label = "收藏",
                icon = Icons.Rounded.FavoriteBorder,
                enabled = enabled,
                onClick = onFavorite,
            )
            LibraryBatchActionButton(
                label = "删除",
                icon = Icons.Rounded.DeleteOutline,
                enabled = enabled,
                tint = colorScheme.error,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun LibraryBatchActionButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val activeTint = if (enabled) tint else tint.copy(alpha = 0.35f)
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = activeTint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = activeTint,
            maxLines = 1,
        )
    }
}

@Composable
private fun TrackMetadataEditDialog(
    track: TrackItem,
    onDismiss: () -> Unit,
    onSave: (title: String, artist: String) -> Unit,
) {
    var titleInput by remember(track.id) { mutableStateOf(track.title) }
    var artistInput by remember(track.id) { mutableStateOf(track.artist) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑歌名 / 歌手") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("歌名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = artistInput,
                    onValueChange = { artistInput = it },
                    label = { Text("歌手") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = {
                        val (cleanTitle, cleanArtist) = BiliWaveViewModel.smartExtractMeta(
                            titleInput,
                            artistInput,
                        )
                        titleInput = cleanTitle
                        artistInput = cleanArtist
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Icon(
                        Icons.Rounded.AutoFixHigh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("智能提取")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(titleInput.trim(), artistInput.trim()) },
                enabled = titleInput.isNotBlank(),
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun TrackRowCard(
    track: TrackItem,
    isPlayingCurrent: Boolean,
    isCached: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onLongPress: () -> Unit,
    onMore: () -> Unit,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        strong = isPlayingCurrent || (selectionMode && selected),
        onClick = { if (selectionMode) onToggleSelect() else onPlay() },
        onLongClick = if (selectionMode) null else onLongPress,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() },
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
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
            if (!selectionMode) {
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (track.favorite) "取消收藏" else "收藏",
                        tint = if (track.favorite) palette.accentPink else colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onMore) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun LibrarySwipeBackground(
    state: SwipeToDismissBoxState,
    startLabel: String,
    endLabel: String,
) {
    val palette = BiliWaveTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val direction = state.dismissDirection
    val background = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> palette.accentCyan
        SwipeToDismissBoxValue.EndToStart -> colorScheme.error
        else -> Color.Transparent
    }
    val alignment = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
        SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
        else -> Alignment.Center
    }
    val label = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> startLabel
        SwipeToDismissBoxValue.EndToStart -> endLabel
        else -> null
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
                    imageVector = if (direction == SwipeToDismissBoxValue.StartToEnd) {
                        Icons.AutoMirrored.Rounded.PlaylistPlay
                    } else {
                        Icons.Rounded.DeleteOutline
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
private fun LibraryDrawerBadge(text: String, tint: Color) {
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
private fun LibraryDrawerAction(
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

private fun openExternalUrl(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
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
