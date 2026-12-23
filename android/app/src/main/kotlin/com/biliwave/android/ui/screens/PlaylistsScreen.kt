package com.biliwave.android.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.BiliWaveBatchAction
import com.biliwave.android.ui.components.BiliWaveBatchBar
import com.biliwave.android.ui.components.BiliWaveCircleIconButton
import com.biliwave.android.ui.components.BiliWaveEmptyState
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePlayPillButton
import com.biliwave.android.ui.components.BiliWaveTopBar
import com.biliwave.android.ui.components.DrawerMetaBadge
import com.biliwave.android.ui.components.DrawerQuickActionTile
import com.biliwave.android.ui.components.DrawerSheetActionRow
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.components.playModeIcon
import com.biliwave.android.ui.theme.BiliWaveTheme
import kotlin.math.abs

internal data class PlaylistUiStateSnapshot(
    val expandedPlaylistId: String?,
    val multiSelectPlaylistId: String?,
    val selectedTrackIds: Set<String>,
)

internal fun reconcilePlaylistUiState(
    playlists: List<PlaylistItem>,
    expandedPlaylistId: String?,
    multiSelectPlaylistId: String?,
    selectedTrackIds: Set<String>,
): PlaylistUiStateSnapshot {
    val playlistById = playlists.associateBy { it.id }
    val nextExpanded = expandedPlaylistId?.takeIf { it in playlistById }
    val nextMultiSelect = multiSelectPlaylistId?.takeIf { it in playlistById }
    val nextSelected = if (nextMultiSelect == null) {
        emptySet()
    } else {
        val validTrackIds = playlistById[nextMultiSelect]?.trackIds?.toHashSet().orEmpty()
        selectedTrackIds.filterTo(LinkedHashSet()) { it in validTrackIds }
    }
    return PlaylistUiStateSnapshot(
        expandedPlaylistId = nextExpanded,
        multiSelectPlaylistId = nextMultiSelect,
        selectedTrackIds = nextSelected,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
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
    onToggleFavorite: (TrackItem) -> Unit = {},
    onAddTrackToPlaylist: (playlistId: String, trackId: String) -> Unit = { _, _ -> },
    onCreatePlaylistAndAddTrack: (name: String, trackId: String) -> Unit = { _, _ -> },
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
    var trackPendingAddOtherPlaylist by remember { mutableStateOf<Pair<PlaylistItem, TrackItem>?>(null) }
    var multiSelectPlaylistId by remember { mutableStateOf<String?>(null) }
    var selectedPlaylistTrackIds by remember { mutableStateOf(setOf<String>()) }
    var renameInput by rememberSaveable { mutableStateOf("") }

    val trackById = remember(state.tracks) { state.tracks.associateBy { it.id } }

    val exitPlaylistMultiSelect: () -> Unit = {
        multiSelectPlaylistId = null
        selectedPlaylistTrackIds = emptySet()
    }

    // `BUG-15`: defensively clear stale expanded/multi-select IDs if playlists are deleted/changed.
    LaunchedEffect(state.playlists) {
        val reconciled = reconcilePlaylistUiState(
            playlists = state.playlists,
            expandedPlaylistId = expandedPlaylistId,
            multiSelectPlaylistId = multiSelectPlaylistId,
            selectedTrackIds = selectedPlaylistTrackIds,
        )
        if (reconciled.expandedPlaylistId != expandedPlaylistId) {
            expandedPlaylistId = reconciled.expandedPlaylistId
        }
        if (reconciled.multiSelectPlaylistId != multiSelectPlaylistId) {
            multiSelectPlaylistId = reconciled.multiSelectPlaylistId
        }
        if (reconciled.selectedTrackIds != selectedPlaylistTrackIds) {
            selectedPlaylistTrackIds = reconciled.selectedTrackIds
        }
    }
    LaunchedEffect(multiSelectPlaylistId) {
        onSelectionModeChanged(multiSelectPlaylistId != null)
    }
    DisposableEffect(Unit) {
        onDispose { onSelectionModeChanged(false) }
    }

    val activeMultiSelectPlaylist = remember(state.playlists, multiSelectPlaylistId) {
        multiSelectPlaylistId?.let { id -> state.playlists.firstOrNull { it.id == id } }
    }
    val activeMultiSelectTracks = remember(activeMultiSelectPlaylist, trackById) {
        activeMultiSelectPlaylist?.trackIds?.mapNotNull { trackById[it] }.orEmpty()
    }
    val selectedTracksInActivePlaylist = remember(activeMultiSelectTracks, selectedPlaylistTrackIds) {
        activeMultiSelectTracks.filter { it.id in selectedPlaylistTrackIds }
    }
    val allSelectedInActivePlaylist = activeMultiSelectTracks.isNotEmpty() &&
        activeMultiSelectTracks.all { it.id in selectedPlaylistTrackIds }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        if (multiSelectPlaylistId != null) {
            BiliWaveMultiSelectTopBar(
                selectedCount = selectedTracksInActivePlaylist.size,
                allSelected = allSelectedInActivePlaylist,
                onToggleSelectAll = {
                    selectedPlaylistTrackIds = if (allSelectedInActivePlaylist) {
                        emptySet()
                    } else {
                        activeMultiSelectTracks.map { it.id }.toSet()
                    }
                },
                onDone = { exitPlaylistMultiSelect() },
            )
        } else {
            BiliWaveTopBar(
                title = "歌单",
                countText = state.playlists.size.takeIf { it > 0 }?.toString(),
            ) {
                IconButton(onClick = { showCreateDialog = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "新建歌单",
                        tint = colorScheme.onSurface,
                    )
                }
            }
        }

        if (state.playlists.isEmpty()) {
            BiliWaveEmptyState(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                title = "还没有自建歌单",
                subtitle = "可以把喜欢的曲目分类整理成主题歌单，支持独立默认播放模式",
                primaryActionLabel = "新建歌单",
                primaryActionIcon = Icons.Rounded.Add,
                onPrimaryAction = { showCreateDialog = true },
            )
        } else {
            // A-11: Flatten expanded playlist tracks into top-level LazyColumn items so 500+ track
            // playlists recycle lazily at 60fps+ instead of eagerly rendering inside one item.
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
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
                            if (nextExpanded == null || multiSelectPlaylistId != nextExpanded) {
                                exitPlaylistMultiSelect()
                            }
                        }
                        SoftCardContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            cornerRadius = 16.dp,
                            highlighted = expanded || isPlayingPlaylist,
                            onClick = toggleExpanded,
                            onLongClick = if (multiSelectPlaylistId != null) {
                                null
                            } else {
                                { drawerPlaylist = playlist }
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArtworkThumb(
                                    coverUrl = playlistCover,
                                    sizeDp = 50,
                                    cornerRadiusDp = 11,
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
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isPlayingPlaylist) {
                                            DrawerMetaBadge("播放中", palette.accentPink)
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = buildString {
                                            append("${playlistTracks.size} 首曲目")
                                            if (defaultMode != null) {
                                                append(" · 默认：${defaultMode.labelZh}")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BiliWaveCircleIconButton(
                                    icon = Icons.Rounded.PlayArrow,
                                    contentDescription = "播放歌单",
                                    onClick = { onPlayPlaylist(playlist) },
                                    tint = palette.accentPink,
                                    sizeDp = 38,
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                BiliWaveCircleIconButton(
                                    icon = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (expanded) "收起歌单" else "展开歌单",
                                    onClick = toggleExpanded,
                                    sizeDp = 36,
                                )
                            }
                        }
                    }

                    if (expanded) {
                        val selectionModeForPlaylist = multiSelectPlaylistId == playlist.id
                        if (!selectionModeForPlaylist) {
                            // Lightweight expanded control strip aligned with Library's CollectionExpandedControls.
                            item(
                                key = "playlist_toolbar_${playlist.id}",
                                contentType = "playlist_toolbar",
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    BiliWavePlayPillButton(
                                        text = "顺序播放",
                                        enabled = playlistTracks.isNotEmpty(),
                                        onClick = { onPlayPlaylist(playlist) },
                                    )
                                    BiliWaveCircleIconButton(
                                        icon = Icons.Rounded.Shuffle,
                                        contentDescription = "随机播放",
                                        onClick = { onShufflePlaylist(playlist) },
                                        enabled = playlistTracks.isNotEmpty(),
                                        sizeDp = 32,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    IconButton(
                                        onClick = { onAppendPlaylistToQueue(playlist) },
                                        enabled = playlistTracks.isNotEmpty(),
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                            contentDescription = "加入队列",
                                            tint = if (playlistTracks.isNotEmpty()) {
                                                colorScheme.onSurfaceVariant
                                            } else {
                                                colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    if (defaultMode != null) {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = palette.subtleItemFill,
                                            onClick = { playlistPendingModeConfig = playlist },
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Icon(
                                                    imageVector = playModeIcon(defaultMode),
                                                    contentDescription = "默认播放模式",
                                                    tint = palette.accentCyan,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Text(
                                                    text = defaultMode.labelZh,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.accentCyan,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    } else {
                                        IconButton(
                                            onClick = { playlistPendingModeConfig = playlist },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Tune,
                                                contentDescription = "设置默认播放模式",
                                                tint = colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            multiSelectPlaylistId = playlist.id
                                            selectedPlaylistTrackIds = emptySet()
                                        },
                                        enabled = playlistTracks.isNotEmpty(),
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Checklist,
                                            contentDescription = "多选整理",
                                            tint = if (playlistTracks.isNotEmpty()) {
                                                colorScheme.onSurfaceVariant
                                            } else {
                                                colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { drawerPlaylist = playlist },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreHoriz,
                                            contentDescription = "歌单管理",
                                            tint = colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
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
                                SoftCardContainer(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp),
                                    cornerRadius = 12.dp,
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
                                val highlight = isCurrentTrack || (selectionModeForPlaylist && selected)
                                val isCached = BiliWaveViewModel.isTrackCachedForUi(track, state.cachedTrackKeys)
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
                                        .padding(start = 14.dp),
                                    backgroundContent = {
                                        PlaylistTrackSwipeBackground(dismissState)
                                    },
                                    enableDismissFromStartToEnd = true,
                                    enableDismissFromEndToStart = true,
                                    gesturesEnabled = !selectionModeForPlaylist,
                                ) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .combinedClickable(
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
                                                    {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        drawerTrackItem = playlist to track
                                                    }
                                                },
                                            ),
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (highlight) palette.activeHighlightFill else Color.Transparent,
                                        contentColor = colorScheme.onSurface,
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 6.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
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
                                                Spacer(modifier = Modifier.width(2.dp))
                                            }
                                            ArtworkThumb(
                                                coverUrl = track.cover,
                                                sizeDp = 44,
                                                cornerRadiusDp = 10,
                                                contentDescription = track.title,
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = track.title,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = if (isCurrentTrack) palette.accentPink else colorScheme.onSurface,
                                                    fontWeight = if (isCurrentTrack) FontWeight.SemiBold else FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                ) {
                                                    if (isCached || !track.localPath.isNullOrBlank()) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.DownloadDone,
                                                            contentDescription = "离线可用",
                                                            tint = palette.accentSuccess.copy(alpha = 0.85f),
                                                            modifier = Modifier.size(13.dp),
                                                        )
                                                    }
                                                    val metaText = buildString {
                                                        append(track.artist)
                                                        if (track.duration > 0L) {
                                                            append(" · ")
                                                            append(formatMs(track.duration * 1000L))
                                                        }
                                                    }
                                                    Text(
                                                        text = metaText,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (isCurrentTrack) {
                                                            palette.accentCyan
                                                        } else {
                                                            colorScheme.onSurfaceVariant
                                                        },
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            if (!selectionModeForPlaylist) {
                                                if (track.favorite) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Favorite,
                                                        contentDescription = "已收藏",
                                                        tint = palette.accentPink,
                                                        modifier = Modifier
                                                            .padding(start = 4.dp)
                                                            .size(15.dp),
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { drawerTrackItem = playlist to track },
                                                    modifier = Modifier.size(36.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.MoreVert,
                                                        contentDescription = "曲目操作",
                                                        tint = palette.textMuted,
                                                        modifier = Modifier.size(20.dp),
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

        if (multiSelectPlaylistId != null && activeMultiSelectPlaylist != null) {
            val targetPlaylist = activeMultiSelectPlaylist
            val batchEnabled = selectedTracksInActivePlaylist.isNotEmpty()
            Spacer(modifier = Modifier.height(6.dp))
            BiliWaveBatchBar(
                actions = listOf(
                    BiliWaveBatchAction(
                        label = "加入队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        enabled = batchEnabled,
                        onClick = {
                            onAppendTracksToQueue(selectedTracksInActivePlaylist)
                            exitPlaylistMultiSelect()
                        },
                    ),
                    BiliWaveBatchAction(
                        label = "收藏",
                        icon = Icons.Rounded.FavoriteBorder,
                        enabled = batchEnabled,
                        onClick = {
                            onFavoriteTracks(selectedTracksInActivePlaylist)
                            exitPlaylistMultiSelect()
                        },
                    ),
                    BiliWaveBatchAction(
                        label = "移出歌单",
                        icon = Icons.Rounded.Close,
                        enabled = batchEnabled,
                        isDestructive = true,
                        onClick = {
                            onRemoveTracksFromPlaylist(
                                targetPlaylist.id,
                                selectedTracksInActivePlaylist.map { it.id },
                            )
                            exitPlaylistMultiSelect()
                        },
                    ),
                ),
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // 2-tier playlist bottom sheet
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
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 6.dp),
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
                        if (drawerPlaying || target.resolvedDefaultPlayMode != null) {
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (drawerPlaying) {
                                    DrawerMetaBadge("播放中", palette.accentPink)
                                }
                                target.resolvedDefaultPlayMode?.let { mode ->
                                    DrawerMetaBadge("默认：${mode.labelZh}", palette.accentCyan)
                                }
                            }
                        }
                    }
                }

                // Tier 1: 4-grid high-frequency playlist actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DrawerQuickActionTile(
                        label = "顺序播放",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.accentPink,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayPlaylist(target)
                        drawerPlaylist = null
                    }
                    DrawerQuickActionTile(
                        label = "随机播放",
                        icon = Icons.Rounded.Shuffle,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onShufflePlaylist(target)
                        drawerPlaylist = null
                    }
                    DrawerQuickActionTile(
                        label = "加入队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendPlaylistToQueue(target)
                        drawerPlaylist = null
                    }
                    DrawerQuickActionTile(
                        label = "播放模式",
                        icon = Icons.Rounded.Tune,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        playlistPendingModeConfig = target
                        drawerPlaylist = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.listDividerSubtle,
                )

                // Tier 2: Compact management & destructive actions
                DrawerSheetActionRow(
                    label = "重命名",
                    icon = Icons.Rounded.Edit,
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    playlistPendingRename = target
                    renameInput = target.name
                    drawerPlaylist = null
                }
                if (drawerTracks.isNotEmpty()) {
                    DrawerSheetActionRow(
                        label = "进入多选整理",
                        icon = Icons.Rounded.Check,
                        tint = colorScheme.onSurfaceVariant,
                    ) {
                        expandedPlaylistId = target.id
                        multiSelectPlaylistId = target.id
                        selectedPlaylistTrackIds = emptySet()
                        drawerPlaylist = null
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.listDividerSubtle,
                )
                DrawerSheetActionRow(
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

    // 2-tier playlist track bottom sheet
    drawerTrackItem?.let { (playlist, track) ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isCurrent = activeQueueSourceId == playlist.id && currentTrackId == track.id
        val trackCached = BiliWaveViewModel.isTrackCachedForUi(track, state.cachedTrackKeys)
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
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 6.dp),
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
                            text = buildString {
                                append(track.artist)
                                if (track.duration > 0L) {
                                    append(" · ")
                                    append(formatMs(track.duration * 1000L))
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isCurrent || !track.quality.isNullOrBlank() || !track.localPath.isNullOrBlank() || trackCached) {
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (isCurrent) {
                                    DrawerMetaBadge("播放中", palette.accentPink)
                                }
                                if (!track.quality.isNullOrBlank()) {
                                    DrawerMetaBadge(track.quality, palette.accentCyan)
                                }
                                if (!track.localPath.isNullOrBlank()) {
                                    DrawerMetaBadge("本地", palette.accentSuccess)
                                } else if (trackCached) {
                                    DrawerMetaBadge("已缓存", palette.accentSuccess)
                                }
                            }
                        }
                    }
                }

                // Tier 1: 4-grid high-frequency track actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DrawerQuickActionTile(
                        label = "下一首",
                        icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayNextTrack(track)
                        drawerTrackItem = null
                    }
                    DrawerQuickActionTile(
                        label = "加队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendTrackToQueue(track)
                        drawerTrackItem = null
                    }
                    DrawerQuickActionTile(
                        label = if (track.favorite) "已收藏" else "收藏",
                        icon = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        tint = palette.accentPink,
                        modifier = Modifier.weight(1f),
                    ) {
                        onToggleFavorite(track)
                        drawerTrackItem = null
                    }
                    DrawerQuickActionTile(
                        label = "加其他歌单",
                        icon = Icons.Rounded.LibraryAdd,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        trackPendingAddOtherPlaylist = playlist to track
                        drawerTrackItem = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.listDividerSubtle,
                )

                // Tier 2: Compact secondary actions
                DrawerSheetActionRow(
                    label = "进入多选整理",
                    icon = Icons.Rounded.Check,
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    expandedPlaylistId = playlist.id
                    multiSelectPlaylistId = playlist.id
                    selectedPlaylistTrackIds = setOf(track.id)
                    drawerTrackItem = null
                }
                DrawerSheetActionRow(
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

    trackPendingAddOtherPlaylist?.let { (_, targetTrack) ->
        AddToPlaylistDialog(
            trackTitle = targetTrack.title,
            playlists = state.playlists,
            existingTrackId = targetTrack.id,
            onDismiss = { trackPendingAddOtherPlaylist = null },
            onSelectPlaylist = { targetPlaylist ->
                onAddTrackToPlaylist(targetPlaylist.id, targetTrack.id)
                trackPendingAddOtherPlaylist = null
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAddTrack(name, targetTrack.id)
                trackPendingAddOtherPlaylist = null
            },
        )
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
                    shape = RoundedCornerShape(12.dp),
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
                    enabled = newPlaylistName.isNotBlank(),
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
                                .clip(RoundedCornerShape(10.dp))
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
                    shape = RoundedCornerShape(12.dp),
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
                    enabled = renameInput.isNotBlank(),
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

    // A-09 + BUG-15: Delete playlist confirmation dialog with stale state cleanup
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
                        if (expandedPlaylistId == target.id) {
                            expandedPlaylistId = null
                        }
                        if (multiSelectPlaylistId == target.id) {
                            exitPlaylistMultiSelect()
                        }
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
        SwipeToDismissBoxValue.EndToStart -> palette.accentWarning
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
            .clip(RoundedCornerShape(12.dp))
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
