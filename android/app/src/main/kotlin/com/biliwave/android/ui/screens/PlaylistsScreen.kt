package com.biliwave.android.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.biliwave.android.ui.components.BiliWaveDialog
import com.biliwave.android.ui.components.BiliWaveEmptyState
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePlayPillButton
import com.biliwave.android.ui.components.BiliWaveTopBar
import com.biliwave.android.ui.components.BiliWaveTrackRow
import com.biliwave.android.ui.components.DrawerMetaBadge
import com.biliwave.android.ui.components.DrawerQuickActionTile
import com.biliwave.android.ui.components.DrawerSheetActionRow
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.components.playModeIcon
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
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
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current

    val trackById = remember(state.tracks) { state.tracks.associateBy { it.id } }
    val playlistById = remember(state.playlists) { state.playlists.associateBy { it.id } }

    // AU-17: Use rememberSaveable for dialog target IDs so dialogs survive rotation cleanly.
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var expandedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingRenameId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingModeConfigId by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerTrackPairIds by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    var trackPendingAddOtherPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var multiSelectPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlaylistTrackIdList by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val selectedPlaylistTrackIds = remember(selectedPlaylistTrackIdList) { selectedPlaylistTrackIdList.toSet() }
    var renameInput by rememberSaveable { mutableStateOf("") }

    val exitPlaylistMultiSelect: () -> Unit = {
        multiSelectPlaylistId = null
        selectedPlaylistTrackIdList = emptyList()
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
            selectedPlaylistTrackIdList = reconciled.selectedTrackIds.toList()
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
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        if (multiSelectPlaylistId != null) {
            BiliWaveMultiSelectTopBar(
                selectedCount = selectedTracksInActivePlaylist.size,
                allSelected = allSelectedInActivePlaylist,
                onToggleSelectAll = {
                    selectedPlaylistTrackIdList = if (allSelectedInActivePlaylist) {
                        emptyList()
                    } else {
                        activeMultiSelectTracks.map { it.id }.distinct()
                    }
                },
                onDone = { exitPlaylistMultiSelect() },
            )
        } else {
            BiliWaveTopBar(
                title = "歌单",
                countText = state.playlists.size.takeIf { it > 0 }?.toString(),
            ) {
                IconButton(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "新建歌单",
                        tint = palette.textPrimary,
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
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                state.playlists.forEach { playlist ->
                    val expanded = expandedPlaylistId == playlist.id
                    val playlistTracks = playlist.trackIds.mapNotNull { trackById[it] }.distinctBy { it.id }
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
                            cornerRadius = BiliWaveRadius.Md,
                            highlighted = expanded || isPlayingPlaylist,
                            onClick = toggleExpanded,
                            onLongClick = if (multiSelectPlaylistId != null) {
                                null
                            } else {
                                { drawerPlaylistId = playlist.id }
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArtworkThumb(
                                    coverUrl = playlistCover,
                                    sizeDp = 52,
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
                                            color = if (isPlayingPlaylist) palette.brandPrimary else palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isPlayingPlaylist) {
                                            DrawerMetaBadge("播放中", palette.brandPrimary)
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
                                        color = palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BiliWaveCircleIconButton(
                                    icon = Icons.Rounded.PlayArrow,
                                    contentDescription = "播放歌单",
                                    onClick = { onPlayPlaylist(playlist) },
                                    tint = palette.onBrandSoft,
                                    containerColor = palette.brandSoftContainer,
                                    sizeDp = 38,
                                )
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
                            // AU-20: Enforce >= 44dp touch targets across all expanded playlist controls.
                            item(
                                key = "playlist_toolbar_${playlist.id}",
                                contentType = "playlist_toolbar",
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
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
                                        sizeDp = 34,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    IconButton(
                                        onClick = { onAppendPlaylistToQueue(playlist) },
                                        enabled = playlistTracks.isNotEmpty(),
                                        modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                            contentDescription = "加入队列",
                                            tint = if (playlistTracks.isNotEmpty()) {
                                                palette.textSecondary
                                            } else {
                                                palette.textMuted.copy(alpha = 0.4f)
                                            },
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                    if (defaultMode != null) {
                                        Surface(
                                            shape = RoundedCornerShape(BiliWaveRadius.Full),
                                            color = palette.infoSoftContainer,
                                            onClick = { playlistPendingModeConfigId = playlist.id },
                                            modifier = Modifier.heightIn(min = 36.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Icon(
                                                    imageVector = playModeIcon(defaultMode),
                                                    contentDescription = "默认播放模式",
                                                    tint = palette.onInfoSoft,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Text(
                                                    text = defaultMode.labelZh,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.onInfoSoft,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    } else {
                                        IconButton(
                                            onClick = { playlistPendingModeConfigId = playlist.id },
                                            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Tune,
                                                contentDescription = "设置默认播放模式",
                                                tint = palette.textSecondary,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            multiSelectPlaylistId = playlist.id
                                            selectedPlaylistTrackIdList = emptyList()
                                        },
                                        enabled = playlistTracks.isNotEmpty(),
                                        modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Checklist,
                                            contentDescription = "多选整理",
                                            tint = if (playlistTracks.isNotEmpty()) {
                                                palette.textSecondary
                                            } else {
                                                palette.textMuted.copy(alpha = 0.4f)
                                            },
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { drawerPlaylistId = playlist.id },
                                        modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreHoriz,
                                            contentDescription = "歌单管理",
                                            tint = palette.textSecondary,
                                            modifier = Modifier.size(19.dp),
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
                                        .padding(start = 12.dp),
                                    cornerRadius = BiliWaveRadius.Sm,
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
                            // AU-11: Stable track key without positional index.
                            items(
                                items = playlistTracks,
                                key = { track -> "playlist_${playlist.id}_track_${track.id}" },
                                contentType = { "playlist_track" },
                            ) { track ->
                                val isCurrentTrack = isPlayingPlaylist && track.id == currentTrackId
                                val selected = track.id in selectedPlaylistTrackIds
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

                                val metaText = buildString {
                                    append(track.artist)
                                    if (track.duration > 0L) {
                                        append(" · ")
                                        append(formatMs(track.duration * 1000L))
                                    }
                                }

                                SwipeToDismissBox(
                                    state = dismissState,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp),
                                    backgroundContent = {
                                        PlaylistTrackSwipeBackground(dismissState)
                                    },
                                    enableDismissFromStartToEnd = true,
                                    enableDismissFromEndToStart = true,
                                    gesturesEnabled = !selectionModeForPlaylist,
                                ) {
                                    // Canonical BiliWaveTrackRow (100% visual parity with LibraryScreen).
                                    BiliWaveTrackRow(
                                        title = track.title,
                                        subtitle = metaText,
                                        coverUrl = track.cover,
                                        isPlayingCurrent = isCurrentTrack,
                                        isCached = isCached || !track.localPath.isNullOrBlank(),
                                        isFavorite = track.favorite,
                                        selectionMode = selectionModeForPlaylist,
                                        selected = selected,
                                        onToggleSelect = {
                                            selectedPlaylistTrackIdList = if (selected) {
                                                selectedPlaylistTrackIdList - track.id
                                            } else {
                                                selectedPlaylistTrackIdList + track.id
                                            }
                                        },
                                        onClick = { onPlayTrackInPlaylist(playlist, track) },
                                        onLongClick = { drawerTrackPairIds = playlist.id to track.id },
                                        onMoreClick = { drawerTrackPairIds = playlist.id to track.id },
                                    )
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

    // Playlist bottom sheet
    drawerPlaylistId?.let { playlistById[it] }?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val drawerTracks = target.trackIds.mapNotNull { trackById[it] }
        val drawerCover = drawerTracks.firstOrNull { it.cover.isNotBlank() }?.cover
        val drawerPlaying = activeQueueSourceId == target.id && currentTrackId != null
        BiliWaveModalSheet(
            onDismissRequest = { drawerPlaylistId = null },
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
                        cornerRadiusDp = 12,
                        contentDescription = target.name,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = target.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${drawerTracks.size} 首曲目",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        if (drawerPlaying || target.resolvedDefaultPlayMode != null) {
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (drawerPlaying) {
                                    DrawerMetaBadge("播放中", palette.brandPrimary)
                                }
                                target.resolvedDefaultPlayMode?.let { mode ->
                                    DrawerMetaBadge("默认：${mode.labelZh}", palette.accentInfo)
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DrawerQuickActionTile(
                        label = "顺序播放",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayPlaylist(target)
                        drawerPlaylistId = null
                    }
                    DrawerQuickActionTile(
                        label = "随机播放",
                        icon = Icons.Rounded.Shuffle,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onShufflePlaylist(target)
                        drawerPlaylistId = null
                    }
                    DrawerQuickActionTile(
                        label = "加入队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendPlaylistToQueue(target)
                        drawerPlaylistId = null
                    }
                    DrawerQuickActionTile(
                        label = "播放模式",
                        icon = Icons.Rounded.Tune,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        playlistPendingModeConfigId = target.id
                        drawerPlaylistId = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.borderSubtle,
                )

                DrawerSheetActionRow(
                    label = "重命名",
                    icon = Icons.Rounded.Edit,
                    tint = palette.textSecondary,
                ) {
                    playlistPendingRenameId = target.id
                    renameInput = target.name
                    drawerPlaylistId = null
                }
                if (drawerTracks.isNotEmpty()) {
                    DrawerSheetActionRow(
                        label = "进入多选整理",
                        icon = Icons.Rounded.Check,
                        tint = palette.textSecondary,
                    ) {
                        expandedPlaylistId = target.id
                        multiSelectPlaylistId = target.id
                        selectedPlaylistTrackIdList = emptyList()
                        drawerPlaylistId = null
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.borderSubtle,
                )
                DrawerSheetActionRow(
                    label = "删除歌单",
                    icon = Icons.Rounded.DeleteOutline,
                    tint = palette.accentError,
                    labelColor = palette.accentError,
                ) {
                    playlistPendingDeleteId = target.id
                    drawerPlaylistId = null
                }
            }
        }
    }

    // Playlist track bottom sheet
    drawerTrackPairIds?.let { (plId, trId) ->
        val pl = playlistById[plId]
        val tr = trackById[trId]
        if (pl != null && tr != null) pl to tr else null
    }?.let { (playlist, track) ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isCurrent = activeQueueSourceId == playlist.id && currentTrackId == track.id
        val trackCached = BiliWaveViewModel.isTrackCachedForUi(track, state.cachedTrackKeys)
        BiliWaveModalSheet(
            onDismissRequest = { drawerTrackPairIds = null },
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
                            color = palette.textPrimary,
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
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isCurrent || !track.quality.isNullOrBlank() || !track.localPath.isNullOrBlank() || trackCached) {
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (isCurrent) {
                                    DrawerMetaBadge("播放中", palette.brandPrimary)
                                }
                                if (!track.quality.isNullOrBlank()) {
                                    DrawerMetaBadge(track.quality, palette.accentInfo)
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DrawerQuickActionTile(
                        label = "下一首",
                        icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayNextTrack(track)
                        drawerTrackPairIds = null
                    }
                    DrawerQuickActionTile(
                        label = "加队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendTrackToQueue(track)
                        drawerTrackPairIds = null
                    }
                    DrawerQuickActionTile(
                        label = if (track.favorite) "已收藏" else "收藏",
                        icon = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        onToggleFavorite(track)
                        drawerTrackPairIds = null
                    }
                    DrawerQuickActionTile(
                        label = "加其他歌单",
                        icon = Icons.Rounded.LibraryAdd,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        trackPendingAddOtherPlaylistId = track.id
                        drawerTrackPairIds = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.borderSubtle,
                )

                DrawerSheetActionRow(
                    label = "进入多选整理",
                    icon = Icons.Rounded.Check,
                    tint = palette.textSecondary,
                ) {
                    expandedPlaylistId = playlist.id
                    multiSelectPlaylistId = playlist.id
                    selectedPlaylistTrackIdList = listOf(track.id)
                    drawerTrackPairIds = null
                }
                DrawerSheetActionRow(
                    label = "移出本歌单",
                    icon = Icons.Rounded.Close,
                    tint = palette.accentError,
                    labelColor = palette.accentError,
                ) {
                    onRemoveTrackFromPlaylist(playlist.id, track.id)
                    drawerTrackPairIds = null
                }
            }
        }
    }

    trackPendingAddOtherPlaylistId?.let { trackById[it] }?.let { targetTrack ->
        AddToPlaylistDialog(
            trackTitle = targetTrack.title,
            playlists = state.playlists,
            existingTrackId = targetTrack.id,
            onDismiss = { trackPendingAddOtherPlaylistId = null },
            onSelectPlaylist = { targetPlaylist ->
                onAddTrackToPlaylist(targetPlaylist.id, targetTrack.id)
                trackPendingAddOtherPlaylistId = null
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAddTrack(name, targetTrack.id)
                trackPendingAddOtherPlaylistId = null
            },
        )
    }

    if (showCreateDialog) {
        BiliWaveDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("新建歌单") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("歌单名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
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

    playlistPendingModeConfigId?.let { playlistById[it] }?.let { target ->
        val currentSelection = target.resolvedDefaultPlayMode
        val options: List<Pair<PlayMode?, String>> = listOf(
            null to "跟随全局",
            PlayMode.LIST_LOOP to PlayMode.LIST_LOOP.labelZh,
            PlayMode.SHUFFLE to PlayMode.SHUFFLE.labelZh,
            PlayMode.REPEAT_ONE to PlayMode.REPEAT_ONE.labelZh,
            PlayMode.ORDER_ONCE to PlayMode.ORDER_ONCE.labelZh,
        )
        BiliWaveDialog(
            onDismissRequest = { playlistPendingModeConfigId = null },
            title = { Text("默认播放模式") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "为「${target.name}」指定启动播放时的默认模式（手动点随机播放或切模式仍优先）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    options.forEach { (mode, label) ->
                        val selected = currentSelection == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                                .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                                .clickable {
                                    onSetPlaylistDefaultPlayMode(target.id, mode)
                                    playlistPendingModeConfigId = null
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    onSetPlaylistDefaultPlayMode(target.id, mode)
                                    playlistPendingModeConfigId = null
                                },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (selected) palette.brandPrimary else palette.textPrimary,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { playlistPendingModeConfigId = null }) {
                    Text("取消")
                }
            },
        )
    }

    playlistPendingRenameId?.let { playlistById[it] }?.let { target ->
        BiliWaveDialog(
            onDismissRequest = { playlistPendingRenameId = null },
            title = { Text("重命名歌单") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("新歌单名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameInput.isNotBlank()) {
                            onRenamePlaylist(target.id, renameInput.trim())
                            playlistPendingRenameId = null
                        }
                    },
                    enabled = renameInput.isNotBlank(),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistPendingRenameId = null }) {
                    Text("取消")
                }
            },
        )
    }

    playlistPendingDeleteId?.let { playlistById[it] }?.let { target ->
        BiliWaveDialog(
            onDismissRequest = { playlistPendingDeleteId = null },
            title = { Text("确认删除歌单？") },
            text = {
                Text(
                    text = "将删除歌单「${target.name}」（曲库中的曲目不会被删除）。",
                    color = palette.textSecondary,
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
                        playlistPendingDeleteId = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistPendingDeleteId = null }) {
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
        SwipeToDismissBoxValue.StartToEnd -> palette.accentInfo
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
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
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
