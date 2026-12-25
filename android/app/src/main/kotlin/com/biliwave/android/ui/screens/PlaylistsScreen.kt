package com.biliwave.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.MainTab
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.BiliWaveBatchAction
import com.biliwave.android.ui.components.BiliWaveBatchBar
import com.biliwave.android.ui.components.BiliWaveDestructiveButton
import com.biliwave.android.ui.components.BiliWaveDialog
import com.biliwave.android.ui.components.BiliWaveEmptyState
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePlayIconOpticalOffsetX
import com.biliwave.android.ui.components.BiliWavePrimaryButton
import com.biliwave.android.ui.components.BiliWaveSearchBar
import com.biliwave.android.ui.components.BiliWaveSecondaryButton
import com.biliwave.android.ui.components.BiliWaveSwipeActionRow
import com.biliwave.android.ui.components.BiliWaveTopBar
import com.biliwave.android.ui.components.BiliWaveTrackRow
import com.biliwave.android.ui.components.DrawerMetaBadge
import com.biliwave.android.ui.components.DrawerQuickActionTile
import com.biliwave.android.ui.components.DrawerSheetActionRow
import com.biliwave.android.ui.components.LocalSwipeRowCoordinator
import com.biliwave.android.ui.components.PlayingEqualizerOverlay
import com.biliwave.android.ui.components.SwipeAction
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.components.playModeIcon
import com.biliwave.android.ui.theme.BiliWaveMotion
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.LocalReducedMotion
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import kotlinx.coroutines.delay

internal data class PlaylistUiStateSnapshot(
    val expandedPlaylistId: String?,
    val multiSelectPlaylistId: String?,
    val selectedTrackIds: Set<String>,
)

@Immutable
internal data class ResolvedPlaylistMeta(
    val playlist: PlaylistItem,
    val tracks: List<TrackItem>,
    val collageCovers: List<String>,
    val totalDurationSec: Long,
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

internal fun buildResolvedPlaylistMetaMap(
    playlists: List<PlaylistItem>,
    trackById: Map<String, TrackItem>,
): Map<String, ResolvedPlaylistMeta> = playlists.associate { playlist ->
    val tracks = playlist.trackIds.mapNotNull { trackById[it] }.distinctBy { it.id }
    val nonBlankCovers = tracks.mapNotNull { it.cover.trim().takeIf(String::isNotEmpty) }
    val distinctCovers = nonBlankCovers.distinct()
    val collageCovers = when {
        tracks.size >= 4 && distinctCovers.size >= 4 -> distinctCovers.take(4)
        tracks.size >= 4 && nonBlankCovers.size >= 4 && distinctCovers.size >= 2 -> nonBlankCovers.take(4)
        distinctCovers.isNotEmpty() -> listOf(distinctCovers.first())
        else -> emptyList()
    }
    val totalDurationSec = tracks.sumOf { it.duration.coerceAtLeast(0L) }
    playlist.id to ResolvedPlaylistMeta(
        playlist = playlist,
        tracks = tracks,
        collageCovers = collageCovers,
        totalDurationSec = totalDurationSec,
    )
}

internal fun filterPlaylistTracks(
    tracks: List<TrackItem>,
    query: String,
): List<TrackItem> {
    val clean = query.trim()
    if (clean.isEmpty()) return tracks
    return tracks.filter { track ->
        track.title.contains(clean, ignoreCase = true) ||
            track.artist.contains(clean, ignoreCase = true) ||
            track.album.contains(clean, ignoreCase = true)
    }
}

internal fun <T> moveListItem(
    items: List<T>,
    fromIndex: Int,
    toIndex: Int,
): List<T> {
    if (fromIndex == toIndex || fromIndex !in items.indices || toIndex !in items.indices) {
        return items
    }
    val mutable = items.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    return mutable
}

internal fun formatPlaylistTotalDuration(totalSec: Long): String {
    if (totalSec <= 0L) return ""
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return when {
        hours > 0L -> if (mins > 0L) "${hours}小时${mins}分" else "${hours}小时"
        mins > 0L -> if (secs > 0L) "${mins}分${secs}秒" else "${mins}分钟"
        else -> "${secs}秒"
    }
}

internal fun computePlaylistReorderStepPx(
    neighborHeightPx: Float,
    itemSpacingPx: Float,
): Float = neighborHeightPx.coerceAtLeast(32f) + itemSpacingPx.coerceAtLeast(0f)

/**
 * Immutable callback container for [PlaylistsScreen] (`BW-050`), cutting composable parameter
 * slots and JIT compilation allocation spikes.
 */
@Immutable
data class PlaylistsScreenActions(
    val onSwipeActive: (String, Boolean) -> Unit = { _, _ -> },
    val onCreatePlaylist: (String) -> Unit,
    val onRenamePlaylist: (playlistId: String, newName: String) -> Unit,
    val onSetPlaylistDefaultPlayMode: (playlistId: String, mode: PlayMode?) -> Unit,
    val onPlayPlaylist: (PlaylistItem) -> Unit,
    val onShufflePlaylist: (PlaylistItem) -> Unit,
    val onAppendPlaylistToQueue: (PlaylistItem) -> Unit,
    val onDeletePlaylist: (PlaylistItem) -> Unit,
    val onRemoveTrackFromPlaylist: (playlistId: String, trackId: String) -> Unit,
    val onPlayTrackInPlaylist: (PlaylistItem, TrackItem) -> Unit,
    val onPlayNextTrack: (TrackItem) -> Unit,
    val onAppendTrackToQueue: (TrackItem) -> Unit,
    val onAppendTracksToQueue: (List<TrackItem>) -> Unit = {},
    val onFavoriteTracks: (List<TrackItem>) -> Unit = {},
    val onRemoveTracksFromPlaylist: (String, List<String>) -> Unit = { _, _ -> },
    val onSelectionModeChanged: (Boolean) -> Unit = {},
    val onToggleFavorite: (TrackItem) -> Unit = {},
    val onAddTrackToPlaylist: (playlistId: String, trackId: String) -> Unit = { _, _ -> },
    val onCreatePlaylistAndAddTrack: (name: String, trackId: String) -> Unit = { _, _ -> },
    val onAddTracksToPlaylist: ((playlistId: String, trackIds: List<String>) -> Unit)? = null,
    val onReorderPlaylistTrack: ((playlistId: String, fromIndex: Int, toIndex: Int) -> Unit)? = null,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlaylistsScreen(
    state: BiliWaveUiState,
    activeQueueSourceId: String?,
    currentTrackId: String?,
    actions: PlaylistsScreenActions,
    listState: LazyListState = rememberLazyListState(),
    gridState: LazyGridState = rememberLazyGridState(),
    isAudioPlaying: Boolean = true,
    selectedPlaylistId: String? = null,
    onSelectPlaylist: ((String?) -> Unit)? = null,
) {
    PlaylistsScreenContent(
        state = state,
        activeQueueSourceId = activeQueueSourceId,
        currentTrackId = currentTrackId,
        actions = actions,
        listState = listState,
        gridState = gridState,
        isAudioPlaying = isAudioPlaying,
        selectedPlaylistId = selectedPlaylistId,
        onSelectPlaylist = onSelectPlaylist,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlaylistsScreen(
    state: BiliWaveUiState,
    activeQueueSourceId: String?,
    currentTrackId: String?,
    listState: LazyListState = rememberLazyListState(),
    gridState: LazyGridState = rememberLazyGridState(),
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
    onAddTracksToPlaylist: ((playlistId: String, trackIds: List<String>) -> Unit)? = null,
    onReorderPlaylistTrack: ((playlistId: String, fromIndex: Int, toIndex: Int) -> Unit)? = null,
    isAudioPlaying: Boolean = true,
    selectedPlaylistId: String? = null,
    onSelectPlaylist: ((String?) -> Unit)? = null,
) {
    val actions = PlaylistsScreenActions(
        onSwipeActive = onSwipeActive,
        onCreatePlaylist = onCreatePlaylist,
        onRenamePlaylist = onRenamePlaylist,
        onSetPlaylistDefaultPlayMode = onSetPlaylistDefaultPlayMode,
        onPlayPlaylist = onPlayPlaylist,
        onShufflePlaylist = onShufflePlaylist,
        onAppendPlaylistToQueue = onAppendPlaylistToQueue,
        onDeletePlaylist = onDeletePlaylist,
        onRemoveTrackFromPlaylist = onRemoveTrackFromPlaylist,
        onPlayTrackInPlaylist = onPlayTrackInPlaylist,
        onPlayNextTrack = onPlayNextTrack,
        onAppendTrackToQueue = onAppendTrackToQueue,
        onAppendTracksToQueue = onAppendTracksToQueue,
        onFavoriteTracks = onFavoriteTracks,
        onRemoveTracksFromPlaylist = onRemoveTracksFromPlaylist,
        onSelectionModeChanged = onSelectionModeChanged,
        onToggleFavorite = onToggleFavorite,
        onAddTrackToPlaylist = onAddTrackToPlaylist,
        onCreatePlaylistAndAddTrack = onCreatePlaylistAndAddTrack,
        onAddTracksToPlaylist = onAddTracksToPlaylist,
        onReorderPlaylistTrack = onReorderPlaylistTrack,
    )
    PlaylistsScreenContent(
        state = state,
        activeQueueSourceId = activeQueueSourceId,
        currentTrackId = currentTrackId,
        actions = actions,
        listState = listState,
        gridState = gridState,
        isAudioPlaying = isAudioPlaying,
        selectedPlaylistId = selectedPlaylistId,
        onSelectPlaylist = onSelectPlaylist,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun PlaylistsScreenContent(
    state: BiliWaveUiState,
    activeQueueSourceId: String?,
    currentTrackId: String?,
    actions: PlaylistsScreenActions,
    listState: LazyListState,
    gridState: LazyGridState,
    isAudioPlaying: Boolean,
    selectedPlaylistId: String?,
    onSelectPlaylist: ((String?) -> Unit)?,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val onSwipeActive = actions.onSwipeActive
    val onCreatePlaylist = actions.onCreatePlaylist
    val onRenamePlaylist = actions.onRenamePlaylist
    val onSetPlaylistDefaultPlayMode = actions.onSetPlaylistDefaultPlayMode
    val onPlayPlaylist = actions.onPlayPlaylist
    val onShufflePlaylist = actions.onShufflePlaylist
    val onAppendPlaylistToQueue = actions.onAppendPlaylistToQueue
    val onDeletePlaylist = actions.onDeletePlaylist
    val onRemoveTrackFromPlaylist = actions.onRemoveTrackFromPlaylist
    val onPlayTrackInPlaylist = actions.onPlayTrackInPlaylist
    val onPlayNextTrack = actions.onPlayNextTrack
    val onAppendTrackToQueue = actions.onAppendTrackToQueue
    val onAppendTracksToQueue = actions.onAppendTracksToQueue
    val onFavoriteTracks = actions.onFavoriteTracks
    val onRemoveTracksFromPlaylist = actions.onRemoveTracksFromPlaylist
    val onSelectionModeChanged = actions.onSelectionModeChanged
    val onToggleFavorite = actions.onToggleFavorite
    val onAddTrackToPlaylist = actions.onAddTrackToPlaylist
    val onCreatePlaylistAndAddTrack = actions.onCreatePlaylistAndAddTrack
    val onAddTracksToPlaylist = actions.onAddTracksToPlaylist
    val onReorderPlaylistTrack = actions.onReorderPlaylistTrack

    // Precompute O(1) maps once per tracks/playlists change to eliminate O(N) work during recomposition.
    val trackById = remember(state.tracks) { state.tracks.associateBy { it.id } }
    val playlistById = remember(state.playlists) { state.playlists.associateBy { it.id } }
    val resolvedPlaylistMap = remember(state.playlists, trackById) {
        buildResolvedPlaylistMetaMap(state.playlists, trackById)
    }

    // Controlled vs uncontrolled detail-page navigation (D-04 = Option A).
    val isControlledSelection = onSelectPlaylist != null
    var internalSelectedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    val activePlaylistId = if (isControlledSelection) selectedPlaylistId else internalSelectedPlaylistId
    val setActivePlaylistId: (String?) -> Unit = { nextId ->
        if (onSelectPlaylist != null) {
            onSelectPlaylist(nextId)
        } else {
            internalSelectedPlaylistId = nextId
        }
    }

    // AU-17: Use rememberSaveable for dialog/sheet target IDs so overlays survive configuration changes.
    var showCreateSheet by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var playlistPendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingRenameId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistPendingModeConfigId by rememberSaveable { mutableStateOf<String?>(null) }
    var showAddTracksSheetForPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerTrackPairIds by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    var trackPendingAddOtherPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourcePlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var multiSelectPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlaylistTrackIdList by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val selectedPlaylistTrackIds = remember(selectedPlaylistTrackIdList) { selectedPlaylistTrackIdList.toSet() }
    var renameInput by rememberSaveable { mutableStateOf("") }
    var detailSearchVisible by rememberSaveable { mutableStateOf(false) }
    var detailSearchQuery by rememberSaveable { mutableStateOf("") }
    var isReorderMode by rememberSaveable { mutableStateOf(false) }

    val exitPlaylistMultiSelect: () -> Unit = {
        multiSelectPlaylistId = null
        selectedPlaylistTrackIdList = emptyList()
    }

    // Layered BackHandler priority inside Playlists tab:
    // multi-select > reorder mode > in-playlist search > detail page -> overview grid.
    val inPlaylistsTab = state.selectedTab == MainTab.PLAYLISTS
    BackHandler(enabled = inPlaylistsTab && multiSelectPlaylistId != null) {
        exitPlaylistMultiSelect()
    }
    BackHandler(enabled = inPlaylistsTab && multiSelectPlaylistId == null && isReorderMode) {
        isReorderMode = false
    }
    BackHandler(
        enabled = inPlaylistsTab &&
            multiSelectPlaylistId == null &&
            !isReorderMode &&
            (detailSearchVisible || detailSearchQuery.isNotEmpty()),
    ) {
        detailSearchQuery = ""
        detailSearchVisible = false
    }
    BackHandler(
        enabled = inPlaylistsTab &&
            multiSelectPlaylistId == null &&
            !isReorderMode &&
            !detailSearchVisible &&
            detailSearchQuery.isEmpty() &&
            activePlaylistId != null,
    ) {
        setActivePlaylistId(null)
    }

    LaunchedEffect(state.selectedTab) {
        if (state.selectedTab != MainTab.PLAYLISTS) {
            exitPlaylistMultiSelect()
            isReorderMode = false
        }
    }

    LaunchedEffect(activePlaylistId) {
        detailSearchQuery = ""
        detailSearchVisible = false
        isReorderMode = false
        if (multiSelectPlaylistId != null && multiSelectPlaylistId != activePlaylistId) {
            exitPlaylistMultiSelect()
        }
    }

    // Defensively reconcile deleted playlists & stale selections.
    LaunchedEffect(state.playlists, activePlaylistId) {
        val reconciled = reconcilePlaylistUiState(
            playlists = state.playlists,
            expandedPlaylistId = activePlaylistId,
            multiSelectPlaylistId = multiSelectPlaylistId,
            selectedTrackIds = selectedPlaylistTrackIds,
        )
        if (reconciled.expandedPlaylistId != activePlaylistId) {
            setActivePlaylistId(reconciled.expandedPlaylistId)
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

    val activePlaylist = activePlaylistId?.let { playlistById[it] }

    AnimatedContent(
        targetState = activePlaylist?.id,
        transitionSpec = {
            fadeIn(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) togetherWith
                fadeOut(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion))
        },
        modifier = Modifier.fillMaxSize(),
        label = "playlistsOverviewDetailTransition",
    ) { targetDetailId ->
        val detailPlaylist = targetDetailId?.let { playlistById[it] }
        val detailMeta = targetDetailId?.let { resolvedPlaylistMap[it] }

        if (detailPlaylist == null || detailMeta == null) {
            PlaylistOverviewGrid(
                playlists = state.playlists,
                resolvedPlaylistMap = resolvedPlaylistMap,
                activeQueueSourceId = activeQueueSourceId,
                currentTrackId = currentTrackId,
                isAudioPlaying = isAudioPlaying,
                gridState = gridState,
                onCreateClick = { showCreateSheet = true },
                onOpenPlaylist = { playlist ->
                    haptics.microTick()
                    setActivePlaylistId(playlist.id)
                },
                onLongClickPlaylist = { playlist ->
                    drawerPlaylistId = playlist.id
                },
                onQuickPlayPlaylist = { playlist ->
                    haptics.crispClick()
                    onPlayPlaylist(playlist)
                },
            )
        } else {
            val selectionModeForPlaylist = multiSelectPlaylistId == detailPlaylist.id
            PlaylistDetailView(
                playlist = detailPlaylist,
                meta = detailMeta,
                cachedTrackKeys = state.cachedTrackKeys,
                activeQueueSourceId = activeQueueSourceId,
                currentTrackId = currentTrackId,
                isAudioPlaying = isAudioPlaying,
                listState = listState,
                selectionMode = selectionModeForPlaylist,
                selectedTrackIds = selectedPlaylistTrackIds,
                isReorderMode = isReorderMode,
                searchVisible = detailSearchVisible,
                searchQuery = detailSearchQuery,
                onBack = { setActivePlaylistId(null) },
                onToggleSearch = {
                    if (detailSearchVisible) {
                        detailSearchQuery = ""
                        detailSearchVisible = false
                    } else {
                        isReorderMode = false
                        detailSearchVisible = true
                    }
                },
                onSearchQueryChange = { detailSearchQuery = it },
                onToggleReorderMode = {
                    if (isReorderMode) {
                        isReorderMode = false
                    } else {
                        detailSearchQuery = ""
                        detailSearchVisible = false
                        exitPlaylistMultiSelect()
                        isReorderMode = true
                    }
                },
                onOpenAddTracks = {
                    showAddTracksSheetForPlaylistId = detailPlaylist.id
                },
                onOpenModeConfig = {
                    playlistPendingModeConfigId = detailPlaylist.id
                },
                onOpenRename = {
                    renameInput = detailPlaylist.name
                    playlistPendingRenameId = detailPlaylist.id
                },
                onOpenDelete = {
                    playlistPendingDeleteId = detailPlaylist.id
                },
                onEnterMultiSelect = { initialTrackId ->
                    isReorderMode = false
                    multiSelectPlaylistId = detailPlaylist.id
                    selectedPlaylistTrackIdList = if (initialTrackId != null) {
                        listOf(initialTrackId)
                    } else {
                        emptyList()
                    }
                },
                onToggleTrackSelect = { trackId ->
                    selectedPlaylistTrackIdList = if (trackId in selectedPlaylistTrackIds) {
                        selectedPlaylistTrackIdList - trackId
                    } else {
                        selectedPlaylistTrackIdList + trackId
                    }
                },
                onToggleSelectAll = {
                    val allIds = detailMeta.tracks.map { it.id }.distinct()
                    val allSelected = allIds.isNotEmpty() && allIds.all { it in selectedPlaylistTrackIds }
                    selectedPlaylistTrackIdList = if (allSelected) emptyList() else allIds
                },
                onExitMultiSelect = exitPlaylistMultiSelect,
                onPlayPlaylist = { onPlayPlaylist(detailPlaylist) },
                onShufflePlaylist = { onShufflePlaylist(detailPlaylist) },
                onAppendPlaylistToQueue = { onAppendPlaylistToQueue(detailPlaylist) },
                onPlayTrack = { track -> onPlayTrackInPlaylist(detailPlaylist, track) },
                onPlayNextTrack = onPlayNextTrack,
                onRemoveTrack = { trackId -> onRemoveTrackFromPlaylist(detailPlaylist.id, trackId) },
                onOpenTrackDrawer = { track -> drawerTrackPairIds = detailPlaylist.id to track.id },
                onSwipeActive = onSwipeActive,
                onAppendTracksToQueue = onAppendTracksToQueue,
                onFavoriteTracks = onFavoriteTracks,
                onRemoveTracksFromPlaylist = { trackIds ->
                    onRemoveTracksFromPlaylist(detailPlaylist.id, trackIds)
                },
                onReorderTrack = { from, to ->
                    onReorderPlaylistTrack?.invoke(detailPlaylist.id, from, to)
                },
            )
        }
    }

    // --- Overlays & Bottom Sheets ---

    // 1. Add tracks directly from library into the playlist (multi-select BottomSheet).
    showAddTracksSheetForPlaylistId?.let { playlistById[it] }?.let { targetPlaylist ->
        AddLibraryTracksToPlaylistSheet(
            playlist = targetPlaylist,
            allTracks = state.tracks,
            onDismiss = { showAddTracksSheetForPlaylistId = null },
            onConfirmAdd = { selectedIds ->
                if (onAddTracksToPlaylist != null) {
                    onAddTracksToPlaylist(targetPlaylist.id, selectedIds)
                } else {
                    selectedIds.forEach { trackId ->
                        onAddTrackToPlaylist(targetPlaylist.id, trackId)
                    }
                }
                showAddTracksSheetForPlaylistId = null
            },
        )
    }

    // 2. Playlist management bottom sheet (long-press on overview grid card).
    drawerPlaylistId?.let { playlistById[it] }?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val drawerMeta = resolvedPlaylistMap[target.id]
        val drawerTracks = drawerMeta?.tracks.orEmpty()
        val drawerCovers = drawerMeta?.collageCovers.orEmpty()
        val drawerPlaying = activeQueueSourceId == target.id && currentTrackId != null
        BiliWaveModalSheet(
            onDismissRequest = { drawerPlaylistId = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlaylistArtworkCollage(
                        covers = drawerCovers,
                        cornerRadius = BiliWaveRadius.Sm,
                        contentDescription = target.name,
                        modifier = Modifier.size(56.dp),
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
                            style = BiliWaveTextStyles.numericLabel,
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
                        label = "播放全部",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.brandPrimary,
                        enabled = drawerTracks.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayPlaylist(target)
                        drawerPlaylistId = null
                    }
                    DrawerQuickActionTile(
                        label = "随机播放",
                        icon = Icons.Rounded.Shuffle,
                        tint = palette.textPrimary,
                        enabled = drawerTracks.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        onShufflePlaylist(target)
                        drawerPlaylistId = null
                    }
                    DrawerQuickActionTile(
                        label = "添加曲目",
                        icon = Icons.Rounded.Add,
                        tint = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        showAddTracksSheetForPlaylistId = target.id
                        drawerPlaylistId = null
                    }
                    DrawerQuickActionTile(
                        label = "播放模式",
                        icon = Icons.Rounded.Tune,
                        tint = palette.textPrimary,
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

                if (drawerTracks.isNotEmpty()) {
                    DrawerSheetActionRow(
                        label = "加入播放队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.textSecondary,
                    ) {
                        onAppendPlaylistToQueue(target)
                        drawerPlaylistId = null
                    }
                }
                DrawerSheetActionRow(
                    label = "重命名歌单",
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
                        icon = Icons.Rounded.Checklist,
                        tint = palette.textSecondary,
                    ) {
                        setActivePlaylistId(target.id)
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

    // 3. Playlist track action bottom sheet.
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
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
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
                        tint = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayNextTrack(track)
                        drawerTrackPairIds = null
                    }
                    DrawerQuickActionTile(
                        label = "加队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.textPrimary,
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
                        tint = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        sourcePlaylistId = playlist.id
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
                    icon = Icons.Rounded.Checklist,
                    tint = palette.textSecondary,
                ) {
                    isReorderMode = false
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

    // 4. Add track to other playlists (upgraded multi-select ModalBottomSheet).
    trackPendingAddOtherPlaylistId?.let { trackById[it] }?.let { targetTrack ->
        AddToPlaylistDialog(
            trackTitle = targetTrack.title,
            playlists = state.playlists.filterNot { it.id == sourcePlaylistId },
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
            onConfirmPlaylists = { targetPlaylistIds ->
                targetPlaylistIds.forEach { targetId ->
                    onAddTrackToPlaylist(targetId, targetTrack.id)
                }
                trackPendingAddOtherPlaylistId = null
            },
        )
    }

    // 5. Create playlist bottom sheet (form input follows §2.4 Popup Governance).
    if (showCreateSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val cancelCreate = {
            newPlaylistName = ""
            showCreateSheet = false
        }
        val confirmCreate = {
            val clean = newPlaylistName.trim()
            if (clean.isNotEmpty()) {
                haptics.crispClick()
                onCreatePlaylist(clean)
                newPlaylistName = ""
                showCreateSheet = false
            }
        }
        BiliWaveModalSheet(
            onDismissRequest = cancelCreate,
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "新建歌单",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("歌单名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { confirmCreate() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BiliWaveSecondaryButton(
                        text = "取消",
                        onClick = cancelCreate,
                    )
                    BiliWavePrimaryButton(
                        text = "创建",
                        enabled = newPlaylistName.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        onClick = confirmCreate,
                    )
                }
            }
        }
    }

    // 6. Playlist default play mode picker bottom sheet (§2.4 Popup Governance).
    playlistPendingModeConfigId?.let { playlistById[it] }?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val currentSelection = target.resolvedDefaultPlayMode
        val options: List<Pair<PlayMode?, String>> = listOf(
            null to "跟随全局",
            PlayMode.LIST_LOOP to PlayMode.LIST_LOOP.labelZh,
            PlayMode.SHUFFLE to PlayMode.SHUFFLE.labelZh,
            PlayMode.REPEAT_ONE to PlayMode.REPEAT_ONE.labelZh,
            PlayMode.ORDER_ONCE to PlayMode.ORDER_ONCE.labelZh,
        )
        BiliWaveModalSheet(
            onDismissRequest = { playlistPendingModeConfigId = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "默认播放模式",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = "为「${target.name}」指定启动播放时的默认模式（手动点随机播放或切模式仍优先）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                options.forEach { (mode, label) ->
                    val selected = currentSelection == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                            .background(if (selected) palette.brandSoftContainer else Color.Transparent)
                            .clickable(role = Role.RadioButton) {
                                haptics.microTick()
                                onSetPlaylistDefaultPlayMode(target.id, mode)
                                playlistPendingModeConfigId = null
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = mode?.let { playModeIcon(it) } ?: Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = if (selected) palette.onBrandSoft else palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) palette.onBrandSoft else palette.textPrimary,
                        )
                    }
                }
            }
        }
    }

    // 7. Rename playlist bottom sheet.
    playlistPendingRenameId?.let { playlistById[it] }?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val confirmRename = {
            val clean = renameInput.trim()
            if (clean.isNotEmpty()) {
                haptics.crispClick()
                onRenamePlaylist(target.id, clean)
                playlistPendingRenameId = null
            }
        }
        BiliWaveModalSheet(
            onDismissRequest = { playlistPendingRenameId = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "重命名歌单",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("新歌单名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { confirmRename() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BiliWaveSecondaryButton(
                        text = "取消",
                        onClick = { playlistPendingRenameId = null },
                    )
                    BiliWavePrimaryButton(
                        text = "保存",
                        enabled = renameInput.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        onClick = confirmRename,
                    )
                }
            }
        }
    }

    // 8. Delete playlist confirmation dialog (centered AlertDialog + BiliWaveDestructiveButton).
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
                BiliWaveDestructiveButton(
                    text = "确认删除",
                    filled = true,
                    onClick = {
                        haptics.errorReject()
                        if (activePlaylistId == target.id) {
                            setActivePlaylistId(null)
                        }
                        if (multiSelectPlaylistId == target.id) {
                            exitPlaylistMultiSelect()
                        }
                        onDeletePlaylist(target)
                        playlistPendingDeleteId = null
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { playlistPendingDeleteId = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistOverviewGrid(
    playlists: List<PlaylistItem>,
    resolvedPlaylistMap: Map<String, ResolvedPlaylistMeta>,
    activeQueueSourceId: String?,
    currentTrackId: String?,
    isAudioPlaying: Boolean,
    gridState: LazyGridState,
    onCreateClick: () -> Unit,
    onOpenPlaylist: (PlaylistItem) -> Unit,
    onLongClickPlaylist: (PlaylistItem) -> Unit,
    onQuickPlayPlaylist: (PlaylistItem) -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        BiliWaveTopBar(
            title = "歌单",
            countText = playlists.size.takeIf { it > 0 }?.toString(),
        ) {
            // BW-107: avoid duplicate 「新建歌单」 CTA when empty-state card already displays it.
            if (playlists.isNotEmpty()) {
                PlaylistCompactActionPill(
                    label = "新建歌单",
                    icon = Icons.Rounded.Add,
                    containerColor = palette.brandSoftContainer,
                    contentColor = palette.onBrandSoft,
                    borderColor = palette.brandPrimary.copy(alpha = 0.22f),
                    onClick = onCreateClick,
                )
            }
        }

        if (playlists.isEmpty()) {
            BiliWaveEmptyState(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                title = "还没有自建歌单",
                subtitle = "可以把喜欢的曲目分类整理成主题歌单，支持独立默认播放模式与自由排序",
                primaryActionLabel = "新建歌单",
                primaryActionIcon = Icons.Rounded.Add,
                onPrimaryAction = onCreateClick,
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = gridState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(
                    items = playlists,
                    key = { playlist -> "playlist_card_${playlist.id}" },
                    contentType = { "playlist_card" },
                ) { playlist ->
                    val meta = resolvedPlaylistMap[playlist.id]
                    val trackCount = meta?.tracks?.size ?: 0
                    val covers = meta?.collageCovers.orEmpty()
                    val isPlayingPlaylist = activeQueueSourceId == playlist.id && currentTrackId != null
                    val itemModifier = if (reducedMotion) Modifier else Modifier.animateItem()

                    PlaylistGridCard(
                        playlist = playlist,
                        trackCount = trackCount,
                        covers = covers,
                        isPlayingPlaylist = isPlayingPlaylist,
                        isAudioPlaying = isAudioPlaying,
                        onClick = { onOpenPlaylist(playlist) },
                        onLongClick = { onLongClickPlaylist(playlist) },
                        onQuickPlay = { onQuickPlayPlaylist(playlist) },
                        modifier = itemModifier,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistGridCard(
    playlist: PlaylistItem,
    trackCount: Int,
    covers: List<String>,
    isPlayingPlaylist: Boolean,
    isAudioPlaying: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onQuickPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
    val cardShape = RoundedCornerShape(BiliWaveRadius.Md)
    val defaultMode = playlist.resolvedDefaultPlayMode

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.heavyConfirm()
                    onLongClick()
                },
            ),
        shape = cardShape,
        color = if (isPlayingPlaylist) palette.surfaceElevated else palette.surfaceBase,
        border = BorderStroke(
            width = 0.75.dp,
            color = if (isPlayingPlaylist) palette.brandPrimary.copy(alpha = 0.40f) else palette.borderHairline,
        ),
        shadowElevation = if (isPlayingPlaylist) palette.elevatedCardShadow else palette.cardElevation,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
            ) {
                PlaylistArtworkCollage(
                    covers = covers,
                    cornerRadius = BiliWaveRadius.Md,
                    topCornersOnly = true,
                    contentDescription = playlist.name,
                    modifier = Modifier.fillMaxSize(),
                )

                if (trackCount > 0) {
                    // Subtle bottom scrim for clean contrast under the floating quick-play button.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, palette.scrimMedium),
                                ),
                            ),
                    )
                }

                if (isPlayingPlaylist) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(BiliWaveRadius.Full))
                            .background(palette.brandPrimaryFill)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (isAudioPlaying) "播放中" else "已暂停",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.onBrandPrimaryFill,
                            maxLines = 1,
                        )
                    }
                }

                // Lightweight bottom-right quick-play button (only shown when playlist has tracks).
                if (trackCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .size(BiliWaveSpacing.MinTouchTarget)
                            .clip(CircleShape)
                            .clickable(
                                enabled = true,
                                role = Role.Button,
                                onClick = onQuickPlay,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val btnFill = if (isPlayingPlaylist) palette.brandPrimaryFill else palette.scrimStrong
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(btnFill)
                                .border(
                                    width = 0.75.dp,
                                    color = Color.White.copy(alpha = 0.22f),
                                    shape = CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isPlayingPlaylist && isAudioPlaying) {
                                PlayingEqualizerOverlay(
                                    cornerRadius = BiliWaveRadius.Full,
                                    isPlaying = true,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "播放歌单「${playlist.name}」",
                                    tint = Color.White,
                                    modifier = Modifier
                                        .size(19.dp)
                                        .offset(x = BiliWavePlayIconOpticalOffsetX),
                                )
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isPlayingPlaylist) palette.brandPrimary else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "$trackCount 首",
                        style = BiliWaveTextStyles.numericLabel,
                        color = palette.textSecondary,
                        maxLines = 1,
                    )
                    if (defaultMode != null) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                .background(palette.infoSoftContainer)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = playModeIcon(defaultMode),
                                contentDescription = null,
                                tint = palette.onInfoSoft,
                                modifier = Modifier.size(11.dp),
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
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun PlaylistDetailView(
    playlist: PlaylistItem,
    meta: ResolvedPlaylistMeta,
    cachedTrackKeys: Set<String>,
    activeQueueSourceId: String?,
    currentTrackId: String?,
    isAudioPlaying: Boolean,
    listState: LazyListState,
    selectionMode: Boolean,
    selectedTrackIds: Set<String>,
    isReorderMode: Boolean,
    searchVisible: Boolean,
    searchQuery: String,
    onBack: () -> Unit,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleReorderMode: () -> Unit,
    onOpenAddTracks: () -> Unit,
    onOpenModeConfig: () -> Unit,
    onOpenRename: () -> Unit,
    onOpenDelete: () -> Unit,
    onEnterMultiSelect: (initialTrackId: String?) -> Unit,
    onToggleTrackSelect: (String) -> Unit,
    onToggleSelectAll: () -> Unit,
    onExitMultiSelect: () -> Unit,
    onPlayPlaylist: () -> Unit,
    onShufflePlaylist: () -> Unit,
    onAppendPlaylistToQueue: () -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onPlayNextTrack: (TrackItem) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onOpenTrackDrawer: (TrackItem) -> Unit,
    onSwipeActive: (String, Boolean) -> Unit,
    onAppendTracksToQueue: (List<TrackItem>) -> Unit,
    onFavoriteTracks: (List<TrackItem>) -> Unit,
    onRemoveTracksFromPlaylist: (List<String>) -> Unit,
    onReorderTrack: (fromIndex: Int, toIndex: Int) -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val density = LocalDensity.current
    val swipeCoordinator = LocalSwipeRowCoordinator.current

    // BW-080: collapse open swipe rows when PlaylistDetailView scrolls.
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            swipeCoordinator.resetAll()
        }
    }

    val playlistTracks = meta.tracks
    val isPlayingPlaylist = activeQueueSourceId == playlist.id && currentTrackId != null
    val defaultMode = playlist.resolvedDefaultPlayMode
    val totalDurationText = remember(meta.totalDurationSec) {
        formatPlaylistTotalDuration(meta.totalDurationSec)
    }

    val displayedTracks = remember(playlistTracks, searchQuery) {
        filterPlaylistTracks(playlistTracks, searchQuery)
    }
    val selectedTracks = remember(playlistTracks, selectedTrackIds) {
        playlistTracks.filter { it.id in selectedTrackIds }
    }
    val allSelected = playlistTracks.isNotEmpty() &&
        playlistTracks.all { it.id in selectedTrackIds }

    val showCompactHeaderTitle by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 }
    }
    var moreMenuExpanded by remember { mutableStateOf(false) }

    // Smooth local reorder state for direct handle dragging + nudge controls.
    var localOrder by remember(playlist.id) { mutableStateOf(playlistTracks) }
    var draggingTrackId by remember(playlist.id) { mutableStateOf<String?>(null) }
    var dragOriginIndex by remember(playlist.id) { mutableIntStateOf(-1) }
    var dragCurrentIndex by remember(playlist.id) { mutableIntStateOf(-1) }
    var dragOffsetY by remember(playlist.id) { mutableFloatStateOf(0f) }
    val rowHeightsPx = remember(playlist.id) { mutableStateMapOf<String, Int>() }

    LaunchedEffect(playlistTracks) {
        if (draggingTrackId == null) {
            localOrder = playlistTracks
        }
    }

    val latestPlaylistTracks by rememberUpdatedState(playlistTracks)
    val latestOrder by rememberUpdatedState(localOrder)
    val latestOnReorder by rememberUpdatedState(onReorderTrack)
    val defaultRowHeightPx = with(density) { 64.dp.toPx() }
    val reorderItemSpacingPx = with(density) { 4.dp.toPx() }

    fun advancePlaylistDrag(deltaY: Float) {
        if (draggingTrackId == null || deltaY == 0f) return
        dragOffsetY += deltaY
        var idx = dragCurrentIndex
        var working = latestOrder
        while (idx in 0 until working.lastIndex) {
            val neighbor = working[idx + 1]
            val stepH = computePlaylistReorderStepPx(
                neighborHeightPx = rowHeightsPx[neighbor.id]?.toFloat() ?: defaultRowHeightPx,
                itemSpacingPx = reorderItemSpacingPx,
            )
            if (dragOffsetY > stepH * 0.55f) {
                working = moveListItem(working, idx, idx + 1)
                idx += 1
                dragOffsetY -= stepH
                localOrder = working
                dragCurrentIndex = idx
                haptics.microTick()
            } else {
                break
            }
        }
        while (idx > 0 && idx < working.size) {
            val neighbor = working[idx - 1]
            val stepH = computePlaylistReorderStepPx(
                neighborHeightPx = rowHeightsPx[neighbor.id]?.toFloat() ?: defaultRowHeightPx,
                itemSpacingPx = reorderItemSpacingPx,
            )
            if (dragOffsetY < -stepH * 0.55f) {
                working = moveListItem(working, idx, idx - 1)
                idx -= 1
                dragOffsetY += stepH
                localOrder = working
                dragCurrentIndex = idx
                haptics.microTick()
            } else {
                break
            }
        }
    }

    // BW-045: edge auto-scrolling during playlist drag-to-reorder with 4.dp spacing compensation.
    LaunchedEffect(draggingTrackId) {
        if (draggingTrackId == null) return@LaunchedEffect
        while (draggingTrackId != null) {
            val info = listState.layoutInfo
            val activeItem = info.visibleItemsInfo.firstOrNull { it.index == dragCurrentIndex }
            if (activeItem != null) {
                val itemCenter = activeItem.offset + activeItem.size * 0.5f + dragOffsetY
                val edgeBand = 120f
                val scrollDelta = when {
                    itemCenter < info.viewportStartOffset + edgeBand -> -14f
                    itemCenter > info.viewportEndOffset - edgeBand -> 14f
                    else -> 0f
                }
                if (scrollDelta != 0f) {
                    val consumed = listState.scrollBy(scrollDelta)
                    if (consumed != 0f) {
                        advancePlaylistDrag(consumed)
                    }
                }
            }
            delay(16L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        // Top bar (Multi-select / Reorder / Standard detail navigation)
        when {
            selectionMode -> {
                BiliWaveMultiSelectTopBar(
                    selectedCount = selectedTracks.size,
                    allSelected = allSelected,
                    onToggleSelectAll = onToggleSelectAll,
                    onDone = onExitMultiSelect,
                )
            }
            isReorderMode -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "调整曲目顺序",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                        )
                        Text(
                            text = "拖动右侧手柄或点击上下箭头调整",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                        )
                    }
                    TextButton(
                        onClick = onToggleReorderMode,
                        modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Text(
                            text = "完成",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.brandPrimary,
                        )
                    }
                }
            }
            else -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回歌单总览",
                            tint = palette.textPrimary,
                        )
                    }
                    Text(
                        text = if (showCompactHeaderTitle) playlist.name else "歌单详情",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                    )
                    IconButton(
                        onClick = onToggleSearch,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (searchVisible) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = if (searchVisible) "关闭搜索" else "搜索歌单曲目",
                            tint = if (searchVisible) palette.brandPrimary else palette.textPrimary,
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { moreMenuExpanded = true },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "更多歌单操作",
                                tint = palette.textPrimary,
                            )
                        }
                        DropdownMenu(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false },
                            containerColor = palette.surfaceElevated,
                        ) {
                            DropdownMenuItem(
                                text = { Text("重命名歌单", color = palette.textPrimary) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.Edit,
                                        contentDescription = null,
                                        tint = palette.textSecondary,
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onOpenRename()
                                },
                            )
                            if (playlistTracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("加入播放队列", color = palette.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.PlaylistAdd,
                                            contentDescription = null,
                                            tint = palette.textSecondary,
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onAppendPlaylistToQueue()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("多选整理", color = palette.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Checklist,
                                            contentDescription = null,
                                            tint = palette.textSecondary,
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onEnterMultiSelect(null)
                                    },
                                )
                            }
                            HorizontalDivider(color = palette.borderSubtle)
                            DropdownMenuItem(
                                text = { Text("删除歌单", color = palette.accentError) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = palette.accentError,
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onOpenDelete()
                                },
                            )
                        }
                    }
                }
            }
        }

        // In-playlist search bar
        AnimatedVisibility(visible = searchVisible && !selectionMode && !isReorderMode) {
            Column {
                Spacer(modifier = Modifier.height(6.dp))
                BiliWaveSearchBar(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = "搜索本歌单曲目或歌手…",
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
        }

        // Main detail list
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Immersive header section (hidden during reorder mode so tracks get full viewport)
            if (!isReorderMode) {
                item(
                    key = "playlist_detail_header_${playlist.id}",
                    contentType = "playlist_detail_header",
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlaylistArtworkCollage(
                                covers = meta.collageCovers,
                                cornerRadius = BiliWaveRadius.Md,
                                contentDescription = playlist.name,
                                modifier = Modifier
                                    .size(96.dp)
                                    .border(
                                        width = 0.75.dp,
                                        color = palette.borderHairline,
                                        shape = RoundedCornerShape(BiliWaveRadius.Md),
                                    ),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = playlist.name,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = palette.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = buildString {
                                        append("${playlistTracks.size} 首曲目")
                                        if (totalDurationText.isNotEmpty()) {
                                            append(" · ")
                                            append(totalDurationText)
                                        }
                                    },
                                    style = BiliWaveTextStyles.numericLabel,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                // Default play mode selector capsule: 44dp touch target wrapping 32dp visual pill (zero Surface(onClick)).
                                PlaylistCompactActionPill(
                                    label = "默认：${defaultMode?.labelZh ?: "跟随全局"}",
                                    icon = defaultMode?.let { playModeIcon(it) } ?: Icons.Rounded.Tune,
                                    trailingIcon = Icons.Rounded.KeyboardArrowDown,
                                    containerColor = if (defaultMode != null) {
                                        palette.infoSoftContainer
                                    } else {
                                        palette.surfaceRecessed
                                    },
                                    contentColor = if (defaultMode != null) {
                                        palette.onInfoSoft
                                    } else {
                                        palette.textSecondary
                                    },
                                    borderColor = if (defaultMode != null) null else palette.borderHairline,
                                    onClick = onOpenModeConfig,
                                )
                            }
                        }

                        if (!selectionMode) {
                            // Primary & secondary playback buttons (only 1 Primary CTA per screen).
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BiliWavePrimaryButton(
                                    text = "播放全部",
                                    leadingIcon = Icons.Rounded.PlayArrow,
                                    enabled = playlistTracks.isNotEmpty(),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        haptics.crispClick()
                                        onPlayPlaylist()
                                    },
                                )
                                BiliWaveSecondaryButton(
                                    text = "随机播放",
                                    leadingIcon = Icons.Rounded.Shuffle,
                                    enabled = playlistTracks.isNotEmpty(),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        haptics.crispClick()
                                        onShufflePlaylist()
                                    },
                                )
                            }

                            // Utility pills row: + 添加曲目 / ⇅ 排序 / ☑ 多选 (each >= 44dp touch target).
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                PlaylistCompactActionPill(
                                    label = "添加曲目",
                                    icon = Icons.Rounded.Add,
                                    containerColor = palette.surfaceRecessed,
                                    contentColor = palette.textPrimary,
                                    borderColor = palette.borderHairline,
                                    onClick = {
                                        haptics.microTick()
                                        onOpenAddTracks()
                                    },
                                )
                                PlaylistCompactActionPill(
                                    label = "排序",
                                    icon = Icons.Rounded.SwapVert,
                                    enabled = playlistTracks.size > 1,
                                    containerColor = palette.surfaceRecessed,
                                    contentColor = palette.textPrimary,
                                    borderColor = palette.borderHairline,
                                    onClick = {
                                        haptics.microTick()
                                        onToggleReorderMode()
                                    },
                                )
                                PlaylistCompactActionPill(
                                    label = "多选",
                                    icon = Icons.Rounded.Checklist,
                                    enabled = playlistTracks.isNotEmpty(),
                                    containerColor = palette.surfaceRecessed,
                                    contentColor = palette.textPrimary,
                                    borderColor = palette.borderHairline,
                                    onClick = {
                                        haptics.microTick()
                                        onEnterMultiSelect(null)
                                    },
                                )
                            }
                        }

                        HorizontalDivider(color = palette.borderSubtle)
                    }
                }
            }

            // Track list or empty states
            when {
                playlistTracks.isEmpty() -> {
                    item(
                        key = "playlist_detail_empty_${playlist.id}",
                        contentType = "playlist_detail_empty",
                    ) {
                        BiliWaveEmptyState(
                            icon = Icons.Rounded.MusicNote,
                            title = "歌单还没有曲目",
                            subtitle = "直接从曲库勾选喜欢的音乐加入本歌单",
                            primaryActionLabel = "添加曲目",
                            primaryActionIcon = Icons.Rounded.Add,
                            onPrimaryAction = onOpenAddTracks,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp),
                        )
                    }
                }
                !isReorderMode && displayedTracks.isEmpty() -> {
                    item(
                        key = "playlist_search_empty_${playlist.id}",
                        contentType = "playlist_search_empty",
                    ) {
                        BiliWaveEmptyState(
                            icon = Icons.Rounded.SearchOff,
                            title = "未找到匹配曲目",
                            subtitle = "尝试更换关键词，或清空搜索查看全部曲目",
                            secondaryActionLabel = "清空搜索",
                            onSecondaryAction = { onSearchQueryChange("") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                        )
                    }
                }
                isReorderMode -> {
                    itemsIndexed(
                        items = localOrder,
                        key = { _, track -> "playlist_${playlist.id}_track_${track.id}" },
                        contentType = { _, _ -> "playlist_track_reorder" },
                    ) { index, track ->
                        val isDragging = draggingTrackId == track.id
                        val isCurrentTrack = isPlayingPlaylist && track.id == currentTrackId
                        val isCached = BiliWaveViewModel.isTrackCachedForUi(track, cachedTrackKeys)
                        val metaText = buildTrackSubtitle(track)
                        val placementModifier = if (!reducedMotion && !isDragging) {
                            Modifier.animateItem()
                        } else {
                            Modifier
                        }

                        Box(
                            modifier = placementModifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 1f else 0f)
                                .onSizeChanged { rowHeightsPx[track.id] = it.height }
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    val s = if (isDragging && !reducedMotion) 1.02f else 1f
                                    scaleX = s
                                    scaleY = s
                                }
                                .then(
                                    if (isDragging) {
                                        Modifier
                                            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                                            .background(palette.surfaceElevated)
                                            .border(
                                                0.75.dp,
                                                palette.brandPrimary.copy(alpha = 0.45f),
                                                RoundedCornerShape(BiliWaveRadius.Sm),
                                            )
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            BiliWaveTrackRow(
                                title = track.title,
                                subtitle = metaText,
                                coverUrl = track.cover,
                                isPlayingCurrent = isCurrentTrack,
                                isAudioPlaying = isAudioPlaying,
                                isCached = isCached || !track.localPath.isNullOrBlank(),
                                isFavorite = false,
                                onClick = {},
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                                    ) {
                                        IconButton(
                                            onClick = {
                                                if (index > 0) {
                                                    haptics.microTick()
                                                    localOrder = moveListItem(localOrder, index, index - 1)
                                                    onReorderTrack(index, index - 1)
                                                }
                                            },
                                            enabled = index > 0,
                                            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.KeyboardArrowUp,
                                                contentDescription = "上移曲目",
                                                tint = if (index > 0) {
                                                    palette.textSecondary
                                                } else {
                                                    palette.textMuted.copy(alpha = 0.35f)
                                                },
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                if (index < localOrder.lastIndex) {
                                                    haptics.microTick()
                                                    localOrder = moveListItem(localOrder, index, index + 1)
                                                    onReorderTrack(index, index + 1)
                                                }
                                            },
                                            enabled = index < localOrder.lastIndex,
                                            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                                contentDescription = "下移曲目",
                                                tint = if (index < localOrder.lastIndex) {
                                                    palette.textSecondary
                                                } else {
                                                    palette.textMuted.copy(alpha = 0.35f)
                                                },
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .pointerInput(playlist.id, track.id) {
                                                    detectVerticalDragGestures(
                                                        onDragStart = {
                                                            val startIdx = latestOrder.indexOfFirst { it.id == track.id }
                                                            if (startIdx >= 0) {
                                                                draggingTrackId = track.id
                                                                dragOriginIndex = startIdx
                                                                dragCurrentIndex = startIdx
                                                                dragOffsetY = 0f
                                                                haptics.dragStart()
                                                            }
                                                        },
                                                        onVerticalDrag = { change, dragAmount ->
                                                            change.consume()
                                                            if (draggingTrackId != track.id) {
                                                                return@detectVerticalDragGestures
                                                            }
                                                            advancePlaylistDrag(dragAmount)
                                                        },
                                                        onDragEnd = {
                                                            val from = dragOriginIndex
                                                            val to = dragCurrentIndex
                                                            draggingTrackId = null
                                                            dragOriginIndex = -1
                                                            dragCurrentIndex = -1
                                                            dragOffsetY = 0f
                                                            if (from >= 0 && to >= 0 && from != to) {
                                                                latestOnReorder(from, to)
                                                            }
                                                        },
                                                        onDragCancel = {
                                                            draggingTrackId = null
                                                            dragOriginIndex = -1
                                                            dragCurrentIndex = -1
                                                            dragOffsetY = 0f
                                                            localOrder = latestPlaylistTracks
                                                        },
                                                    )
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DragHandle,
                                                contentDescription = "拖动调整顺序",
                                                tint = if (isDragging) palette.brandPrimary else palette.textMuted,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
                else -> {
                    items(
                        items = displayedTracks,
                        key = { track -> "playlist_${playlist.id}_track_${track.id}" },
                        contentType = { "playlist_track" },
                    ) { track ->
                        val isCurrentTrack = isPlayingPlaylist && track.id == currentTrackId
                        val selected = track.id in selectedTrackIds
                        val isCached = BiliWaveViewModel.isTrackCachedForUi(track, cachedTrackKeys)
                        val rowKey = "playlist_${playlist.id}_${track.id}"
                        val metaText = buildTrackSubtitle(track)
                        val itemAnimModifier = if (reducedMotion) Modifier else Modifier.animateItem()

                        BiliWaveSwipeActionRow(
                            rowKey = rowKey,
                            modifier = itemAnimModifier,
                            enabled = !selectionMode,
                            onSwipeActive = onSwipeActive,
                            startToEnd = SwipeAction(
                                label = "下一首播放",
                                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                                color = palette.accentInfo,
                            ) { onPlayNextTrack(track) },
                            endToStart = SwipeAction(
                                label = "移出本歌单",
                                icon = Icons.Rounded.Close,
                                color = palette.accentWarning,
                                destructive = true,
                            ) { onRemoveTrack(track.id) },
                        ) {
                            BiliWaveTrackRow(
                                title = track.title,
                                subtitle = metaText,
                                coverUrl = track.cover,
                                isPlayingCurrent = isCurrentTrack,
                                isAudioPlaying = isAudioPlaying,
                                isCached = isCached || !track.localPath.isNullOrBlank(),
                                isFavorite = track.favorite,
                                selectionMode = selectionMode,
                                selected = selected,
                                onToggleSelect = { onToggleTrackSelect(track.id) },
                                onClick = { onPlayTrack(track) },
                                onLongClick = { onEnterMultiSelect(track.id) },
                                onMoreClick = { onOpenTrackDrawer(track) },
                            )
                        }
                    }
                }
            }
        }

        // Bottom multi-select batch bar
        if (selectionMode) {
            val batchEnabled = selectedTracks.isNotEmpty()
            Spacer(modifier = Modifier.height(6.dp))
            BiliWaveBatchBar(
                actions = listOf(
                    BiliWaveBatchAction(
                        label = "加入队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        enabled = batchEnabled,
                        onClick = {
                            onAppendTracksToQueue(selectedTracks)
                            onExitMultiSelect()
                        },
                    ),
                    BiliWaveBatchAction(
                        label = "收藏",
                        icon = Icons.Rounded.FavoriteBorder,
                        enabled = batchEnabled,
                        onClick = {
                            onFavoriteTracks(selectedTracks)
                            onExitMultiSelect()
                        },
                    ),
                    BiliWaveBatchAction(
                        label = "移出歌单",
                        icon = Icons.Rounded.Close,
                        enabled = batchEnabled,
                        isDestructive = true,
                        onClick = {
                            onRemoveTracksFromPlaylist(selectedTracks.map { it.id })
                            onExitMultiSelect()
                        },
                    ),
                ),
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddLibraryTracksToPlaylistSheet(
    playlist: PlaylistItem,
    allTracks: List<TrackItem>,
    onDismiss: () -> Unit,
    onConfirmAdd: (List<String>) -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val existingTrackIdSet = remember(playlist.trackIds) { playlist.trackIds.toHashSet() }
    var searchQuery by rememberSaveable(playlist.id) { mutableStateOf("") }
    var selectedTrackIdList by rememberSaveable(playlist.id) { mutableStateOf(emptyList<String>()) }
    val selectedTrackIdSet = remember(selectedTrackIdList) { selectedTrackIdList.toSet() }

    val filteredTracks = remember(allTracks, searchQuery) {
        filterPlaylistTracks(allTracks, searchQuery)
    }

    LaunchedEffect(playlist.trackIds, allTracks) {
        val validIds = allTracks
            .filterNot { it.id in existingTrackIdSet }
            .mapTo(HashSet()) { it.id }
        val pruned = selectedTrackIdList.filter { it in validIds }
        if (pruned != selectedTrackIdList) {
            selectedTrackIdList = pruned
        }
    }

    BiliWaveModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "添加曲目",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = "从曲库挑选曲目加入「${playlist.name}」",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (allTracks.isEmpty()) {
                BiliWaveEmptyState(
                    icon = Icons.Rounded.MusicNote,
                    title = "曲库暂无曲目",
                    subtitle = "请先在曲库或发现页导入音乐后再添加到歌单",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                )
                BiliWaveSecondaryButton(
                    text = "关闭",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                BiliWaveSearchBar(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = "搜索曲库标题或歌手…",
                )

                val selectableFilteredIds = remember(filteredTracks, existingTrackIdSet) {
                    filteredTracks
                        .filterNot { it.id in existingTrackIdSet }
                        .map { it.id }
                }
                val allFilteredSelected = selectableFilteredIds.isNotEmpty() &&
                    selectableFilteredIds.all { it in selectedTrackIdSet }
                if (selectableFilteredIds.isNotEmpty() || selectedTrackIdList.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selectableFilteredIds.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    haptics.microTick()
                                    selectedTrackIdList = if (allFilteredSelected) {
                                        val removeSet = selectableFilteredIds.toHashSet()
                                        selectedTrackIdList.filterNot { it in removeSet }
                                    } else {
                                        (selectedTrackIdList + selectableFilteredIds).distinct()
                                    }
                                },
                                modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                            ) {
                                val label = when {
                                    allFilteredSelected -> "取消全选"
                                    searchQuery.isNotBlank() -> "全选搜索结果 (${selectableFilteredIds.size})"
                                    else -> "全选可选 (${selectableFilteredIds.size})"
                                }
                                Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                        }
                        if (selectedTrackIdList.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    haptics.microTick()
                                    selectedTrackIdList = emptyList()
                                },
                                modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                            ) {
                                Text("清空", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        if (selectedTrackIdList.isNotEmpty()) {
                            Text(
                                text = "已选 ${selectedTrackIdList.size} 首",
                                style = BiliWaveTextStyles.numericLabel,
                                color = palette.textSecondary,
                            )
                        }
                    }
                }

                if (filteredTracks.isEmpty()) {
                    BiliWaveEmptyState(
                        icon = Icons.Rounded.SearchOff,
                        title = "未找到匹配曲目",
                        subtitle = "尝试更换关键词或清空搜索",
                        secondaryActionLabel = "清空搜索",
                        onSecondaryAction = { searchQuery = "" },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(
                            items = filteredTracks,
                            key = { track -> "pick_lib_track_${track.id}" },
                            contentType = { "pick_lib_track" },
                        ) { track ->
                            val alreadyInPlaylist = track.id in existingTrackIdSet
                            val isSelected = track.id in selectedTrackIdSet
                            val rowBg = when {
                                isSelected -> palette.brandSoftContainer
                                alreadyInPlaylist -> palette.surfaceRecessed.copy(alpha = 0.6f)
                                else -> Color.Transparent
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                                    .background(rowBg)
                                    .clickable(
                                        enabled = !alreadyInPlaylist,
                                        role = Role.Checkbox,
                                        onClick = {
                                            haptics.microTick()
                                            selectedTrackIdList = if (isSelected) {
                                                selectedTrackIdList.filterNot { it == track.id }
                                            } else {
                                                selectedTrackIdList + track.id
                                            }
                                        },
                                    )
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = alreadyInPlaylist || isSelected,
                                    onCheckedChange = null,
                                    enabled = !alreadyInPlaylist,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = palette.brandPrimaryFill,
                                        checkmarkColor = palette.onBrandPrimaryFill,
                                        disabledCheckedColor = palette.textMuted.copy(alpha = 0.45f),
                                        disabledUncheckedColor = palette.textMuted.copy(alpha = 0.35f),
                                    ),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                ArtworkThumb(
                                    coverUrl = track.cover,
                                    sizeDp = 40,
                                    cornerRadiusDp = 8,
                                    contentDescription = track.title,
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = when {
                                            alreadyInPlaylist -> palette.textMuted
                                            isSelected -> palette.onBrandSoft
                                            else -> palette.textPrimary
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = buildTrackSubtitle(track),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isSelected) {
                                            palette.onBrandSoft.copy(alpha = 0.8f)
                                        } else {
                                            palette.textMuted
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (alreadyInPlaylist) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                                        color = palette.surfaceRecessed,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = palette.textMuted,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                text = "已在歌单",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = palette.textMuted,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = palette.borderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BiliWaveSecondaryButton(
                        text = "取消",
                        onClick = onDismiss,
                    )
                    BiliWavePrimaryButton(
                        text = if (selectedTrackIdList.isNotEmpty()) {
                            "添加 ${selectedTrackIdList.size} 首"
                        } else {
                            "添加曲目"
                        },
                        enabled = selectedTrackIdList.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (selectedTrackIdList.isNotEmpty()) {
                                haptics.crispClick()
                                onConfirmAdd(selectedTrackIdList)
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * Compact 32dp visual capsule wrapped in an invisible 44dp minimum accessibility touch box.
 * Strictly avoids bare `Surface(onClick)` vertical bloat (§2.4).
 */
@Composable
private fun PlaylistCompactActionPill(
    label: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
    borderColor: Color? = null,
    enabled: Boolean = true,
) {
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    val alpha = if (enabled) 1f else 0.42f
    Box(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(pillShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(pillShape)
                .background(containerColor.copy(alpha = containerColor.alpha * alpha))
                .then(
                    if (borderColor != null) {
                        Modifier.border(0.75.dp, borderColor.copy(alpha = borderColor.alpha * alpha), pillShape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor.copy(alpha = contentColor.alpha * alpha),
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = contentColor.copy(alpha = contentColor.alpha * alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = contentColor.alpha * alpha),
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/**
 * Adaptive playlist artwork supporting:
 * - 2x2 quad collage when `covers.size >= 4`,
 * - Single hero cover when `covers.size in 1..3`,
 * - Refined brand-tinted music note placeholder when `covers.isEmpty()`.
 */
@Composable
private fun PlaylistArtworkCollage(
    covers: List<String>,
    cornerRadius: Dp,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    topCornersOnly: Boolean = false,
) {
    val palette = BiliWaveTheme.colors
    val shape = if (topCornersOnly) {
        RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
    } else {
        RoundedCornerShape(cornerRadius)
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        palette.surfaceRecessed,
                        palette.brandSoftContainer.copy(alpha = if (palette.isDark) 0.65f else 0.50f),
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        when {
            covers.size >= 4 -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        CollageTileImage(
                            coverUrl = covers[0],
                            sizeDp = 120,
                            contentDescription = null,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        CollageTileImage(
                            coverUrl = covers[1],
                            sizeDp = 120,
                            contentDescription = null,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        CollageTileImage(
                            coverUrl = covers[2],
                            sizeDp = 120,
                            contentDescription = null,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        CollageTileImage(
                            coverUrl = covers[3],
                            sizeDp = 120,
                            contentDescription = null,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                }
            }
            covers.isNotEmpty() -> {
                CollageTileImage(
                    coverUrl = covers.first(),
                    sizeDp = 220,
                    contentDescription = contentDescription,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(palette.brandSoftContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = contentDescription,
                        tint = palette.onBrandSoft,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CollageTileImage(
    coverUrl: String,
    sizeDp: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = BiliWaveTheme.colors
    val sizePx = with(LocalDensity.current) { sizeDp.dp.roundToPx().coerceAtLeast(1) }
    val normalizedUrl = remember(coverUrl, sizePx) {
        BiliImageHeaders.normalizeImageUrl(coverUrl, sizePx, sizePx)
    }

    Box(
        modifier = modifier.background(palette.surfaceRecessed),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = palette.textMuted.copy(alpha = 0.45f),
            modifier = Modifier.size(18.dp),
        )
        if (normalizedUrl != null) {
            val request = remember(context, normalizedUrl, sizePx) {
                ImageRequest.Builder(context)
                    .data(normalizedUrl)
                    .size(sizePx)
                    .crossfade(0)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun buildTrackSubtitle(track: TrackItem): String = buildString {
    append(track.artist)
    if (track.duration > 0L) {
        append(" · ")
        append(formatMs(track.duration * 1000L))
    }
}
