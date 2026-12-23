package com.biliwave.android.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.LibraryCollectionGrouper
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.LibraryDisplayEntry
import com.biliwave.android.core.LibraryFilterTab
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.PlaybackProgressState
import androidx.activity.compose.BackHandler
import androidx.compose.material3.ButtonDefaults
import com.biliwave.android.ui.MainTab
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.LibrarySortOrder
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.BiliWaveBatchAction
import com.biliwave.android.ui.components.BiliWaveBatchBar
import com.biliwave.android.ui.components.BiliWaveCircleIconButton
import com.biliwave.android.ui.components.BiliWaveDialog
import com.biliwave.android.ui.components.BiliWaveEmptyState
import com.biliwave.android.ui.components.BiliWaveFilterChip
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePlayPillButton
import com.biliwave.android.ui.components.BiliWaveSearchBar
import com.biliwave.android.ui.components.BiliWaveSwipeActionRow
import com.biliwave.android.ui.components.BiliWaveTopBar
import com.biliwave.android.ui.components.BiliWaveTrackRow
import com.biliwave.android.ui.components.DrawerMetaBadge
import com.biliwave.android.ui.components.DrawerQuickActionTile
import com.biliwave.android.ui.components.DrawerSheetActionRow
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.SwipeAction
import com.biliwave.android.ui.components.TrimEditorDialog
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Pure rotation-safety decision helper for [ImportBilibiliDialog] (`AU-17`):
 * resets selection & custom album title ONLY when a brand-new resolve session completes
 * (`resolveSessionId != lastAppliedSessionId`), preserving user edits across configuration changes.
 */
internal fun shouldResetImportDialogState(
    resolveSessionId: Long,
    lastAppliedSessionId: Long,
    hasCandidates: Boolean,
): Boolean = hasCandidates && resolveSessionId != lastAppliedSessionId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: BiliWaveUiState,
    currentTrackId: String?,
    isPlaying: Boolean,
    onTogglePlayPause: () -> Unit,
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
    onSelectFilterTab: (LibraryFilterTab) -> Unit,
    onUpdateLibrarySearch: (String) -> Unit,
    onImportLocalAudioUris: (List<Uri>) -> Unit,
    onOpenImportDialog: () -> Unit,
    onAppendTracksToQueue: (List<TrackItem>) -> Unit = {},
    onFavoriteTracks: (List<TrackItem>, Boolean) -> Unit = { _, _ -> },
    onDeleteTracks: (List<TrackItem>) -> Unit = {},
    onAddTracksToPlaylist: (String, List<String>) -> Unit = { _, _ -> },
    onCreatePlaylistAndAddTracks: (String, List<String>) -> Unit = { _, _ -> },
    onSelectLibrarySortOrder: (LibrarySortOrder) -> Unit = {},
    onUpdateTrackMeta: (String, String, String) -> Unit = { _, _, _ -> },
    onUpdateTrackTrim: (String, Double, Double) -> Unit = { _, _, _ -> },
    onSplitChapters: (TrackItem) -> Unit = {},
    onPlayCollection: (collection: LibraryCollectionItem, resumeFromProgress: Boolean, startTrack: TrackItem?) -> Unit = { _, _, _ -> },
    onAppendCollectionToQueue: (LibraryCollectionItem) -> Unit = {},
    onToggleCollectionReverseOrder: (String) -> Unit = {},
    onRenameCollection: (LibraryCollectionItem, String) -> Unit = { _, _ -> },
    onDeleteCollection: (LibraryCollectionItem) -> Unit = {},
    onSyncCollectionParts: (LibraryCollectionItem) -> Unit = {},
    onSelectionModeChanged: (Boolean) -> Unit = {},
    progressStateFlow: StateFlow<PlaybackProgressState>? = null,
    pendingExpandCollectionKey: String? = null,
    onConsumePendingExpandCollectionKey: () -> Unit = {},
) {
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val hasAnyCollections = remember(state.tracks) {
        LibraryCollectionGrouper.hasAnyCollections(state.tracks)
    }

    val effectiveFilterTab = remember(state.libraryFilterTab, hasAnyCollections) {
        if (state.libraryFilterTab == LibraryFilterTab.COLLECTIONS && !hasAnyCollections) {
            LibraryFilterTab.ALL
        } else {
            state.libraryFilterTab
        }
    }

    val filteredEntries = remember(
        state.tracks,
        effectiveFilterTab,
        state.librarySearchQuery,
        state.librarySortOrder,
        state.cachedTrackKeys,
        state.reversedCollectionKeys,
    ) {
        LibraryCollectionGrouper.buildEntries(
            allTracks = state.tracks,
            sortOrder = state.librarySortOrder,
            filterTab = effectiveFilterTab,
            cachedTrackKeys = state.cachedTrackKeys,
            searchQuery = state.librarySearchQuery,
            reversedCollectionKeys = state.reversedCollectionKeys,
        )
    }

    var manuallyCollapsedSearchKeys by rememberSaveable(state.librarySearchQuery) {
        mutableStateOf(emptyList<String>())
    }
    var showAllMatchedCollectionKeys by rememberSaveable(state.librarySearchQuery) {
        mutableStateOf(emptyList<String>())
    }
    val members = remember(state.tracks) {
        state.tracks.groupBy { LibraryCollectionGrouper.groupKeyForTrack(it) }
    }
    val chapterNumbers = remember(members) {
        buildMap {
            for ((key, tracks) in members) {
                if (key != null && LibraryCollectionGrouper.kindForGroupKey(key) == LibraryCollectionKind.CHAPTERS) {
                    putAll(canonicalChapterNumbers(tracks))
                }
            }
        }
    }
    fun progressFor(key: String): CollectionProgress? {
        val progress = state.collectionProgressMap[key] ?: return null
        return chapterNumbers[progress.lastTrackId]?.let { progress.copy(lastPage = it) } ?: progress
    }
    val displayEntries = remember(filteredEntries, members, showAllMatchedCollectionKeys, state.reversedCollectionKeys) {
        filteredEntries.map { entry ->
            if (entry !is LibraryDisplayEntry.Collection || entry.collection.key !in showAllMatchedCollectionKeys) {
                entry
            } else {
                val col = entry.collection
                val full = LibraryCollectionGrouper.sortCollectionTracks(
                    members[col.key] ?: col.tracks, col.kind, reversed = col.key in state.reversedCollectionKeys,
                )
                LibraryDisplayEntry.Collection(col.copy(tracks = full, showingMatchedOnly = false))
            }
        }
    }
    val visibleTracks = remember(displayEntries) {
        displayEntries.flatMap { entry ->
            when (entry) {
                is LibraryDisplayEntry.SingleTrack -> listOf(entry.track)
                is LibraryDisplayEntry.Collection -> entry.collection.tracks
            }
        }
    }
    val trackById = remember(state.tracks) { state.tracks.associateBy { it.id } }
    val collectionByKey = remember(displayEntries) {
        displayEntries.filterIsInstance<LibraryDisplayEntry.Collection>()
            .associate { it.collection.key to it.collection }
    }

    var searchBarExpanded by rememberSaveable { mutableStateOf(false) }
    var showImportMenu by remember { mutableStateOf(false) }
    var showOrganizeMenu by remember { mutableStateOf(false) }

    // Single-open accordion state (`DEC-2`); search auto-expansion overrides cleanly.
    var expandedCollectionKey by rememberSaveable { mutableStateOf<String?>(null) }
    var partSearchActiveForKey by rememberSaveable { mutableStateOf<String?>(null) }
    var partSearchQuery by rememberSaveable { mutableStateOf("") }

    // AU-17: Persist dialog target IDs via rememberSaveable so dialogs survive rotation cleanly.
    var trackPendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var trackPendingAddPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var editTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var trimTrackId by rememberSaveable { mutableStateOf<String?>(null) }

    var drawerCollectionKey by rememberSaveable { mutableStateOf<String?>(null) }
    var collectionPendingRenameKey by rememberSaveable { mutableStateOf<String?>(null) }
    var collectionPendingDeleteKey by rememberSaveable { mutableStateOf<String?>(null) }
    var collectionPendingAddPlaylistKey by rememberSaveable { mutableStateOf<String?>(null) }

    var multiSelectMode by rememberSaveable { mutableStateOf(false) }
    var selectedTrackIdList by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val selectedTrackIds = remember(selectedTrackIdList) { selectedTrackIdList.toSet() }
    var showBatchPlaylistPicker by rememberSaveable { mutableStateOf(false) }
    var showBatchDeleteConfirm by rememberSaveable { mutableStateOf(false) }

    val selectedTracks = remember(visibleTracks, selectedTrackIds) {
        visibleTracks.filter { it.id in selectedTrackIds }
    }
    val allVisibleSelected = visibleTracks.isNotEmpty() &&
        visibleTracks.all { it.id in selectedTrackIds }
    val exitMultiSelect: () -> Unit = {
        multiSelectMode = false
        selectedTrackIdList = emptyList()
        showBatchPlaylistPicker = false
        showBatchDeleteConfirm = false
    }

    LaunchedEffect(state.selectedTab) {
        if (state.selectedTab != MainTab.LIBRARY) exitMultiSelect()
    }
    BackHandler(
        state.selectedTab == MainTab.LIBRARY &&
            (multiSelectMode || partSearchActiveForKey != null || searchBarExpanded || state.librarySearchQuery.isNotEmpty()),
    ) {
        when {
            multiSelectMode -> exitMultiSelect()
            partSearchActiveForKey != null -> {
                partSearchActiveForKey = null
                partSearchQuery = ""
            }
            else -> {
                onUpdateLibrarySearch("")
                searchBarExpanded = false
            }
        }
    }
    LaunchedEffect(state.librarySearchQuery) {
        if (state.librarySearchQuery.isNotBlank()) {
            searchBarExpanded = true
        }
    }
    LaunchedEffect(pendingExpandCollectionKey) {
        val key = pendingExpandCollectionKey
        if (!key.isNullOrBlank()) {
            expandedCollectionKey = key
            manuallyCollapsedSearchKeys = manuallyCollapsedSearchKeys - key
            onConsumePendingExpandCollectionKey()
        }
    }
    LaunchedEffect(visibleTracks) {
        val validIds = visibleTracks.mapTo(HashSet()) { it.id }
        if (selectedTrackIdList.any { it !in validIds }) {
            selectedTrackIdList = selectedTrackIdList.filter { it in validIds }
            if (selectedTrackIdList.isEmpty()) {
                showBatchDeleteConfirm = false
                showBatchPlaylistPicker = false
            }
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

    val filterTabs = remember(hasAnyCollections) {
        if (hasAnyCollections) {
            listOf(
                LibraryFilterTab.ALL,
                LibraryFilterTab.FAVORITES,
                LibraryFilterTab.CACHED,
                LibraryFilterTab.COLLECTIONS,
            )
        } else {
            listOf(
                LibraryFilterTab.ALL,
                LibraryFilterTab.FAVORITES,
                LibraryFilterTab.CACHED,
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        if (multiSelectMode) {
            BiliWaveMultiSelectTopBar(
                selectedCount = selectedTracks.size,
                allSelected = allVisibleSelected,
                onToggleSelectAll = {
                    selectedTrackIdList = if (allVisibleSelected) {
                        emptyList()
                    } else {
                        visibleTracks.map { it.id }.distinct()
                    }
                },
                onDone = { exitMultiSelect() },
            )
        } else {
            val countText = if (state.tracks.isNotEmpty()) {
                if (
                    effectiveFilterTab != LibraryFilterTab.ALL ||
                    state.librarySearchQuery.isNotBlank()
                ) {
                    "${visibleTracks.size} / ${state.tracks.size}"
                } else {
                    "${state.tracks.size}"
                }
            } else {
                null
            }
            BiliWaveTopBar(
                title = "曲库",
                countText = countText,
            ) {
                IconButton(
                    onClick = {
                        if (searchBarExpanded && state.librarySearchQuery.isEmpty()) {
                            searchBarExpanded = false
                        } else if (searchBarExpanded) {
                            onUpdateLibrarySearch("")
                            searchBarExpanded = false
                        } else {
                            searchBarExpanded = true
                        }
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索曲库",
                        tint = if (searchBarExpanded || state.librarySearchQuery.isNotBlank()) {
                            palette.brandPrimary
                        } else {
                            palette.textSecondary
                        },
                    )
                }

                Box {
                    IconButton(
                        onClick = { showImportMenu = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "导入音乐",
                            tint = palette.textPrimary,
                        )
                    }
                    DropdownMenu(
                        expanded = showImportMenu,
                        onDismissRequest = { showImportMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("粘贴 B 站链接 / 多 P 合集") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                showImportMenu = false
                                onOpenImportDialog()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("导入本地音频文件") },
                            leadingIcon = {
                                Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                showImportMenu = false
                                localAudioPicker.launch(arrayOf("audio/*"))
                            },
                        )
                    }
                }

                Box {
                    IconButton(
                        onClick = { showOrganizeMenu = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = "排序与整理",
                            tint = palette.textSecondary,
                        )
                    }
                    DropdownMenu(
                        expanded = showOrganizeMenu,
                        onDismissRequest = { showOrganizeMenu = false },
                    ) {
                        LibrarySortOrder.entries.forEach { order ->
                            val selected = order == state.librarySortOrder
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "排序 · ${order.labelZh}",
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) palette.brandPrimary else palette.textPrimary,
                                    )
                                },
                                trailingIcon = if (selected) {
                                    {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = palette.brandPrimary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    showOrganizeMenu = false
                                    onSelectLibrarySortOrder(order)
                                },
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem(
                            text = { Text("多选整理") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            enabled = visibleTracks.isNotEmpty(),
                            onClick = {
                                showOrganizeMenu = false
                                selectedTrackIdList = emptyList()
                                multiSelectMode = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("智能洗歌名") },
                            leadingIcon = {
                                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            enabled = state.tracks.isNotEmpty(),
                            onClick = {
                                showOrganizeMenu = false
                                onCleanNames()
                            },
                        )
                    }
                }
            }
        }

        // Collapsible unified BiliWaveSearchBar
        AnimatedVisibility(
            visible = searchBarExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            BiliWaveSearchBar(
                value = state.librarySearchQuery,
                onValueChange = onUpdateLibrarySearch,
                placeholder = "搜索歌名、合集、歌手或 BV 号",
                onClear = {
                    if (state.librarySearchQuery.isNotEmpty()) {
                        onUpdateLibrarySearch("")
                    } else {
                        searchBarExpanded = false
                    }
                },
                modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
            )
        }

        if (state.tracks.isEmpty()) {
            BiliWaveEmptyState(
                icon = Icons.Rounded.LibraryMusic,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                title = "曲库还是空的",
                subtitle = "粘贴 B 站视频 / 多 P 有声书链接，或导入本地音频开始聆听",
                primaryActionLabel = "导入 B 站链接",
                primaryActionIcon = Icons.Rounded.Link,
                onPrimaryAction = onOpenImportDialog,
                secondaryActionLabel = "本地音频",
                secondaryActionIcon = Icons.Rounded.AudioFile,
                onSecondaryAction = { localAudioPicker.launch(arrayOf("audio/*")) },
            )
        } else {
            val locateIndexMap = remember(
                displayEntries,
                expandedCollectionKey,
                manuallyCollapsedSearchKeys,
                partSearchActiveForKey,
                partSearchQuery,
                showAllMatchedCollectionKeys,
                state.tracks,
                state.reversedCollectionKeys,
            ) {
                val map = HashMap<String, Int>()
                var cursor = 1
                displayEntries.forEach { entry ->
                    when (entry) {
                        is LibraryDisplayEntry.SingleTrack -> {
                            map[entry.track.id] = cursor
                            cursor += 1
                        }
                        is LibraryDisplayEntry.Collection -> {
                            val col = entry.collection
                            map[col.key] = cursor
                            cursor += 1
                            val isExpanded = (col.autoExpandedBySearch &&
                                col.key !in manuallyCollapsedSearchKeys) ||
                                expandedCollectionKey == col.key
                            if (isExpanded) {
                                cursor += 1
                                val effectiveParts = resolveVisiblePartsForCollection(
                                    collection = col,
                                    chapterNumbers = chapterNumbers,
                                    partQuery = if (partSearchActiveForKey == col.key) partSearchQuery else "",
                                )
                                if (effectiveParts.isEmpty()) cursor += 1
                                effectiveParts.forEach { part ->
                                    map["${col.key}::${part.id}"] = cursor
                                    cursor += 1
                                }
                            }
                        }
                    }
                }
                map
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(key = "library_filter_play_strip", contentType = "filter_strip") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items(filterTabs, key = { it.name }) { tab ->
                                BiliWaveFilterChip(
                                    text = tab.labelZh,
                                    selected = effectiveFilterTab == tab,
                                    onClick = { onSelectFilterTab(tab) },
                                )
                            }
                        }

                        if (visibleTracks.isNotEmpty() && !multiSelectMode) {
                            BiliWavePlayPillButton(onClick = onPlayAllVisible)
                            BiliWaveCircleIconButton(
                                icon = Icons.Rounded.Shuffle,
                                contentDescription = "随机播放",
                                onClick = onShuffleAllVisible,
                                sizeDp = 34,
                            )
                        }
                    }
                }

                if (displayEntries.isEmpty()) {
                    item(key = "library_filtered_empty", contentType = "empty") {
                        val emptyTitle = when {
                            state.librarySearchQuery.isNotBlank() -> "未找到匹配「${state.librarySearchQuery}」的曲目或合集"
                            effectiveFilterTab == LibraryFilterTab.CACHED -> "暂无离线已缓存曲目"
                            effectiveFilterTab == LibraryFilterTab.FAVORITES -> "暂无收藏曲目"
                            effectiveFilterTab == LibraryFilterTab.COLLECTIONS -> "暂无多 P 或章节合集"
                            else -> "当前筛选下暂无曲目"
                        }
                        val emptySub = when {
                            effectiveFilterTab == LibraryFilterTab.CACHED -> "开启「边播边缓存」后，播放过的曲目将自动支持离线收听"
                            state.librarySearchQuery.isNotBlank() -> "可尝试搜索合集书名、UP 主或 BV 号"
                            else -> ""
                        }
                        BiliWaveEmptyState(
                            icon = Icons.Rounded.LibraryMusic,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 64.dp),
                            title = emptyTitle,
                            subtitle = emptySub,
                        )
                    }
                } else {
                    displayEntries.forEach { entry ->
                        when (entry) {
                            is LibraryDisplayEntry.SingleTrack -> {
                                val track = entry.track
                                item(
                                    key = entry.key,
                                    contentType = "single_track",
                                ) {
                                    val isCached = BiliWaveViewModel.isTrackCachedForUi(track, state.cachedTrackKeys)
                                    val trackProgress = state.collectionProgressMap["track:${track.id}"]
                                    val metaText = buildString {
                                        append(track.artist)
                                        if (track.duration > 0L) {
                                            append(" · ")
                                            append(formatMs(track.duration * 1000L))
                                        }
                                        if (trackProgress != null && !trackProgress.completed && trackProgress.lastPositionMs > 0L) {
                                            append(" · 续播 ")
                                            append(formatMs(trackProgress.lastPositionMs))
                                        }
                                        if (!track.quality.isNullOrBlank() && track.quality.contains("Hi-Res", ignoreCase = true)) {
                                            append(" · Hi-Res")
                                        }
                                    }
                                    SwipeableLibraryTrackItem(
                                        rowKey = "library_${track.id}",
                                        enabled = !multiSelectMode,
                                        onSwipeActive = onSwipeActive,
                                        onPlayNext = { onPlayNext(track) },
                                        onRequestDelete = { trackPendingDeleteId = track.id },
                                    ) {
                                        BiliWaveTrackRow(
                                            title = track.title,
                                            subtitle = metaText,
                                            coverUrl = track.cover,
                                            isPlayingCurrent = track.id == currentTrackId,
                                            isCached = isCached || !track.localPath.isNullOrBlank(),
                                            isFavorite = track.favorite,
                                            selectionMode = multiSelectMode,
                                            selected = track.id in selectedTrackIds,
                                            onToggleSelect = {
                                                selectedTrackIdList = if (track.id in selectedTrackIds) {
                                                    selectedTrackIdList - track.id
                                                } else {
                                                    selectedTrackIdList + track.id
                                                }
                                            },
                                            onClick = { onPlayTrack(track) },
                                            onLongClick = { drawerTrackId = track.id },
                                            onMoreClick = { drawerTrackId = track.id },
                                        )
                                    }
                                }
                            }

                            is LibraryDisplayEntry.Collection -> {
                                val col = entry.collection
                                val progress = progressFor(col.key)
                                val isReversed = col.key in state.reversedCollectionKeys
                                val isExpanded = (col.autoExpandedBySearch &&
                                    col.key !in manuallyCollapsedSearchKeys) ||
                                    expandedCollectionKey == col.key
                                val isPlayingInCollection = trackById[currentTrackId]?.let {
                                    LibraryCollectionGrouper.groupKeyForTrack(it) == col.key
                                } == true

                                val allColTrackIds = col.tracks.map { it.id }.toSet()
                                val selectedInCol = allColTrackIds.count { it in selectedTrackIds }
                                val selectionState = when {
                                    selectedInCol == 0 -> ToggleableState.Off
                                    selectedInCol == allColTrackIds.size -> ToggleableState.On
                                    else -> ToggleableState.Indeterminate
                                }

                                val toggleExpand: () -> Unit = {
                                    if (isExpanded) {
                                        if (col.autoExpandedBySearch) {
                                            manuallyCollapsedSearchKeys =
                                                manuallyCollapsedSearchKeys + col.key
                                        }
                                        if (expandedCollectionKey == col.key) {
                                            expandedCollectionKey = null
                                        }
                                        if (partSearchActiveForKey == col.key) {
                                            partSearchActiveForKey = null
                                            partSearchQuery = ""
                                        }
                                    } else {
                                        manuallyCollapsedSearchKeys =
                                            manuallyCollapsedSearchKeys - col.key
                                        expandedCollectionKey = col.key
                                        if (partSearchActiveForKey != col.key) {
                                            partSearchActiveForKey = null
                                            partSearchQuery = ""
                                        }
                                    }
                                }

                                item(
                                    key = "col_header_${col.key}",
                                    contentType = "collection_header",
                                ) {
                                    CollectionHeaderCard(
                                        collection = col,
                                        progress = progress,
                                        expanded = isExpanded,
                                        isPlayingInside = isPlayingInCollection && isPlaying,
                                        selectionMode = multiSelectMode,
                                        selectionState = selectionState,
                                        onToggleSelectCollection = {
                                            selectedTrackIdList = if (selectionState == ToggleableState.On) {
                                                selectedTrackIdList.filterNot { it in allColTrackIds }
                                            } else {
                                                (selectedTrackIdList + allColTrackIds).distinct()
                                            }
                                        },
                                        onToggleExpand = toggleExpand,
                                        onQuickResume = {
                                            if (isPlayingInCollection) onTogglePlayPause()
                                            else onPlayCollection(col, true, null)
                                        },
                                        onMore = { drawerCollectionKey = col.key },
                                    )
                                }

                                if (isExpanded) {
                                    val forceShowAll = col.key in showAllMatchedCollectionKeys
                                    val activePartQuery = if (partSearchActiveForKey == col.key) partSearchQuery else ""
                                    val visibleParts = resolveVisiblePartsForCollection(
                                        collection = col,
                                        chapterNumbers = chapterNumbers,
                                        partQuery = activePartQuery,
                                    )
                                    val locateTargetId = currentTrackId?.takeIf { id ->
                                        visibleParts.any { it.id == id }
                                    } ?: progress?.lastTrackId?.takeIf { id ->
                                        visibleParts.any { it.id == id }
                                    }

                                    item(
                                        key = "col_controls_${col.key}",
                                        contentType = "collection_controls",
                                    ) {
                                        CollectionExpandedControls(
                                            collection = col,
                                            progress = progress,
                                            chapterNumbers = chapterNumbers,
                                            isReversed = isReversed,
                                            showPartSearchToggle = col.totalCountInLibrary >= 15 || col.tracks.size >= 15,
                                            partSearchActive = partSearchActiveForKey == col.key,
                                            partSearchQuery = activePartQuery,
                                            showingMatchedOnly = col.showingMatchedOnly && !forceShowAll,
                                            canLocate = locateTargetId != null,
                                            onResumeOrPlay = { onPlayCollection(col, true, null) },
                                            onToggleReverse = { onToggleCollectionReverseOrder(col.key) },
                                            onLocate = {
                                                val targetIdx = locateTargetId?.let { locateIndexMap["${col.key}::$it"] }
                                                if (targetIdx != null) {
                                                    scope.launch {
                                                        listState.animateScrollToItem(
                                                            index = (targetIdx - 1).coerceAtLeast(0),
                                                        )
                                                    }
                                                }
                                            },
                                            onTogglePartSearch = {
                                                if (partSearchActiveForKey == col.key) {
                                                    partSearchActiveForKey = null
                                                    partSearchQuery = ""
                                                } else {
                                                    partSearchActiveForKey = col.key
                                                    partSearchQuery = ""
                                                }
                                            },
                                            onPartSearchChange = { partSearchQuery = it },
                                            onShowAllParts = {
                                                showAllMatchedCollectionKeys = showAllMatchedCollectionKeys + col.key
                                            },
                                            onMore = { drawerCollectionKey = col.key },
                                        )
                                    }

                                    if (visibleParts.isEmpty()) {
                                        item(key = "empty_parts_${col.key}", contentType = "empty_parts") {
                                            Text("未找到匹配分 P", Modifier.padding(16.dp), color = palette.textSecondary)
                                        }
                                    }
                                    itemsIndexed(
                                        items = visibleParts,
                                        key = { _, part -> "col_part_${col.key}_${part.id}" },
                                        contentType = { _, _ -> "collection_part" },
                                    ) { _, part ->
                                        val isCached = BiliWaveViewModel.isTrackCachedForUi(part, state.cachedTrackKeys)
                                        val partProgressFraction = if (
                                            progress != null &&
                                            !progress.completed &&
                                            progress.lastTrackId == part.id &&
                                            progress.lastPositionMs > 0L
                                        ) {
                                            val dur = progress.lastDurationMs.takeIf { it > 0L }
                                                ?: (part.duration * 1000L).coerceAtLeast(1L)
                                            (progress.lastPositionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                                        } else {
                                            null
                                        }
                                        SwipeableLibraryTrackItem(
                                            rowKey = "library_part_${col.key}_${part.id}",
                                            enabled = !multiSelectMode,
                                            onSwipeActive = onSwipeActive,
                                            onPlayNext = { onPlayNext(part) },
                                            onRequestDelete = { trackPendingDeleteId = part.id },
                                            modifier = Modifier.padding(start = 12.dp),
                                        ) {
                                            CollectionPartRow(
                                                part = part,
                                                displayIndex = chapterNumbers[part.id] ?: part.page,
                                                kind = col.kind,
                                                isPlayingCurrent = part.id == currentTrackId,
                                                isCached = isCached,
                                                resumeFraction = partProgressFraction,
                                                resumePositionMs = if (partProgressFraction != null) progress?.lastPositionMs else null,
                                                selectionMode = multiSelectMode,
                                                selected = part.id in selectedTrackIds,
                                                onToggleSelect = {
                                                    selectedTrackIdList = if (part.id in selectedTrackIds) {
                                                        selectedTrackIdList - part.id
                                                    } else {
                                                        selectedTrackIdList + part.id
                                                    }
                                                },
                                                onPlay = {
                                                    onPlayCollection(
                                                        col,
                                                        false,
                                                        part,
                                                    )
                                                },
                                                onLongPress = { drawerTrackId = part.id },
                                                onMore = { drawerTrackId = part.id },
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

        if (multiSelectMode) {
            val batchEnabled = selectedTracks.isNotEmpty()
            Spacer(modifier = Modifier.height(6.dp))
            BiliWaveBatchBar(
                actions = listOf(
                    BiliWaveBatchAction(
                        label = "加入歌单",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        enabled = batchEnabled,
                        onClick = { showBatchPlaylistPicker = true },
                    ),
                    BiliWaveBatchAction(
                        label = "加入队列",
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        enabled = batchEnabled,
                        onClick = {
                            onAppendTracksToQueue(selectedTracks)
                            exitMultiSelect()
                        },
                    ),
                    BiliWaveBatchAction(
                        label = if (effectiveFilterTab == LibraryFilterTab.FAVORITES) "取消收藏" else "收藏",
                        icon = Icons.Rounded.FavoriteBorder,
                        enabled = batchEnabled,
                        onClick = {
                            onFavoriteTracks(selectedTracks, effectiveFilterTab != LibraryFilterTab.FAVORITES)
                            exitMultiSelect()
                        },
                    ),
                    BiliWaveBatchAction(
                        label = "删除",
                        icon = Icons.Rounded.DeleteOutline,
                        enabled = batchEnabled,
                        isDestructive = true,
                        onClick = { showBatchDeleteConfirm = true },
                    ),
                ),
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // --- Dialogs & Bottom Sheets (resolved from rememberSaveable IDs for AU-17 rotation safety) ---

    trackPendingAddPlaylistId?.let { trackById[it] }?.let { targetTrack ->
        AddToPlaylistDialog(
            trackTitle = targetTrack.title,
            playlists = state.playlists,
            existingTrackId = targetTrack.id,
            onDismiss = { trackPendingAddPlaylistId = null },
            onSelectPlaylist = { pl ->
                onAddTrackToPlaylist(pl.id, targetTrack.id)
                trackPendingAddPlaylistId = null
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAddTrack(name, targetTrack.id)
                trackPendingAddPlaylistId = null
            },
        )
    }

    collectionPendingAddPlaylistKey?.let { collectionByKey[it] }?.let { targetCol ->
        AddToPlaylistDialog(
            trackTitle = "合集「${targetCol.title}」（${targetCol.tracks.size} 集）",
            playlists = state.playlists,
            onDismiss = { collectionPendingAddPlaylistKey = null },
            onSelectPlaylist = { pl ->
                val ordered = LibraryCollectionGrouper.sortCollectionTracks(
                    targetCol.tracks,
                    targetCol.kind,
                    reversed = false,
                )
                onAddTracksToPlaylist(pl.id, ordered.map { it.id })
                collectionPendingAddPlaylistKey = null
            },
            onCreateAndAdd = { name ->
                val ordered = LibraryCollectionGrouper.sortCollectionTracks(
                    targetCol.tracks,
                    targetCol.kind,
                    reversed = false,
                )
                onCreatePlaylistAndAddTracks(name, ordered.map { it.id })
                collectionPendingAddPlaylistKey = null
            },
        )
    }

    collectionPendingRenameKey?.let { collectionByKey[it] }?.let { targetCol ->
        CollectionRenameDialog(
            currentTitle = targetCol.title,
            onDismiss = { collectionPendingRenameKey = null },
            onSave = { newName ->
                onRenameCollection(targetCol, newName)
                collectionPendingRenameKey = null
            },
        )
    }

    collectionPendingDeleteKey?.let { collectionByKey[it] }?.let { targetCol ->
        BiliWaveDialog(
            onDismissRequest = { collectionPendingDeleteKey = null },
            title = { Text("删除整个合集？") },
            text = {
                Text(
                    text = "将从曲库及所有歌单中移除「${targetCol.title}」的全部 ${targetCol.totalCountInLibrary} ${targetCol.countUnit()}，并清理关联缓存。",
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentError),
                    onClick = {
                        onDeleteCollection(targetCol)
                        if (expandedCollectionKey == targetCol.key) expandedCollectionKey = null
                        collectionPendingDeleteKey = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { collectionPendingDeleteKey = null }) {
                    Text("取消")
                }
            },
        )
    }

    trackPendingDeleteId?.let { trackById[it] }?.let { pending ->
        BiliWaveDialog(
            onDismissRequest = { trackPendingDeleteId = null },
            title = { Text("确认删除曲目？") },
            text = {
                Text(
                    text = "将从曲库及所有歌单中移除「${pending.title}」，并清理其关联缓存。",
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentError),
                    onClick = {
                        onDeleteTrack(pending)
                        trackPendingDeleteId = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { trackPendingDeleteId = null }) {
                    Text("取消")
                }
            },
        )
    }

    if (showBatchPlaylistPicker) {
        AddToPlaylistDialog(
            trackTitle = "已选 ${selectedTracks.size} 首曲目",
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
        BiliWaveDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text("确认删除 ${selectedTracks.size} 首曲目？") },
            text = {
                Text(
                    text = "将从曲库及所有歌单中移除所选曲目，并清理其关联缓存。",
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentError),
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

    editTrackId?.let { trackById[it] }?.let { target ->
        TrackMetadataEditDialog(
            track = target,
            onDismiss = { editTrackId = null },
            onSave = { title, artist ->
                editTrackId = null
                onUpdateTrackMeta(target.id, title, artist)
            },
        )
    }

    trimTrackId?.let { trackById[it] }?.let { target ->
        TrimEditorDialog(
            track = target,
            isCurrentTrack = target.id == currentTrackId,
            progressStateFlow = if (target.id == currentTrackId) progressStateFlow else null,
            onDismiss = { trimTrackId = null },
            onSave = { trimStart, trimEnd ->
                trimTrackId = null
                onUpdateTrackTrim(target.id, trimStart, trimEnd)
            },
        )
    }

    // Collection actions bottom sheet
    drawerCollectionKey?.let { collectionByKey[it] }?.let { targetCol ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val colProgress = progressFor(targetCol.key)
        val colReversed = targetCol.key in state.reversedCollectionKeys
        BiliWaveModalSheet(
            onDismissRequest = { drawerCollectionKey = null },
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
                    LayeredCollectionArtwork(
                        coverUrl = targetCol.cover,
                        count = targetCol.totalCountInLibrary,
                        contentDescription = targetCol.title,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = targetCol.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildCollectionSubtitle(targetCol, colProgress),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DrawerQuickActionTile(
                        label = if (colProgress != null && !colProgress.completed) "继续播放" else if (colReversed) "倒序播放" else "顺序播放",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayCollection(targetCol, true, null)
                        drawerCollectionKey = null
                    }
                    DrawerQuickActionTile(
                        label = "从头播放",
                        icon = Icons.Rounded.Refresh,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayCollection(targetCol, false, null)
                        drawerCollectionKey = null
                    }
                    DrawerQuickActionTile(
                        label = "加入队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendCollectionToQueue(targetCol)
                        drawerCollectionKey = null
                    }
                    DrawerQuickActionTile(
                        label = "加入歌单",
                        icon = Icons.Rounded.LibraryAdd,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        collectionPendingAddPlaylistKey = targetCol.key
                        drawerCollectionKey = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.borderSubtle,
                )

                DrawerSheetActionRow(
                    label = if (colReversed) "切换为正序（P1 → Pn）" else "切换为倒序（Pn → P1）",
                    icon = Icons.Rounded.SwapVert,
                    tint = palette.textSecondary,
                ) {
                    onToggleCollectionReverseOrder(targetCol.key)
                    drawerCollectionKey = null
                }
                if (targetCol.kind == LibraryCollectionKind.MULTI_PART && targetCol.bvid.isNotBlank()) {
                    DrawerSheetActionRow(
                        label = "检查 / 补齐缺失分 P",
                        icon = Icons.Rounded.Add,
                        tint = palette.accentInfo,
                    ) {
                        onSyncCollectionParts(targetCol)
                        drawerCollectionKey = null
                    }
                }
                DrawerSheetActionRow(
                    label = "重命名合集",
                    icon = Icons.Rounded.Edit,
                    tint = palette.textSecondary,
                ) {
                    collectionPendingRenameKey = targetCol.key
                    drawerCollectionKey = null
                }
                if (targetCol.bvid.isNotBlank()) {
                    DrawerSheetActionRow(
                        label = "浏览器打开原视频",
                        icon = Icons.Rounded.OpenInBrowser,
                        tint = palette.textSecondary,
                    ) {
                        openExternalUrl(context, "https://www.bilibili.com/video/${targetCol.bvid}")
                        drawerCollectionKey = null
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.borderSubtle,
                )
                DrawerSheetActionRow(
                    label = "删除整个合集（${targetCol.totalCountInLibrary} ${targetCol.countUnit()}）",
                    icon = Icons.Rounded.DeleteOutline,
                    tint = palette.accentError,
                    labelColor = palette.accentError,
                ) {
                    collectionPendingDeleteKey = targetCol.key
                    drawerCollectionKey = null
                }
            }
        }
    }

    // Single-track bottom sheet
    drawerTrackId?.let { trackById[it] }?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val targetCached = BiliWaveViewModel.isTrackCachedForUi(target, state.cachedTrackKeys)
        BiliWaveModalSheet(
            onDismissRequest = { drawerTrackId = null },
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
                        coverUrl = target.cover,
                        sizeDp = 52,
                        cornerRadiusDp = 12,
                        contentDescription = target.title,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = target.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildString {
                                append(target.artist)
                                if (target.duration > 0L) {
                                    append(" · ")
                                    append(formatMs(target.duration * 1000L))
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (target.id == currentTrackId) {
                                DrawerMetaBadge("播放中", palette.brandPrimary)
                            }
                            if (!target.quality.isNullOrBlank()) {
                                DrawerMetaBadge(target.quality, palette.accentInfo)
                            }
                            if (!target.localPath.isNullOrBlank()) {
                                DrawerMetaBadge("本地", palette.accentSuccess)
                            } else if (targetCached) {
                                DrawerMetaBadge("已缓存", palette.accentSuccess)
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
                        onPlayNext(target)
                        drawerTrackId = null
                    }
                    DrawerQuickActionTile(
                        label = "加队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendToQueue(target)
                        drawerTrackId = null
                    }
                    DrawerQuickActionTile(
                        label = if (target.favorite) "已收藏" else "收藏",
                        icon = if (target.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        onToggleFavorite(target)
                        drawerTrackId = null
                    }
                    DrawerQuickActionTile(
                        label = "加歌单",
                        icon = Icons.Rounded.LibraryAdd,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        trackPendingAddPlaylistId = target.id
                        drawerTrackId = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.borderSubtle,
                )

                DrawerSheetActionRow(
                    label = "编辑歌名 / 歌手",
                    icon = Icons.Rounded.Edit,
                    tint = palette.textSecondary,
                ) {
                    editTrackId = target.id
                    drawerTrackId = null
                }
                DrawerSheetActionRow(
                    label = "掐头去尾",
                    icon = Icons.Rounded.Tune,
                    tint = palette.textSecondary,
                ) {
                    trimTrackId = target.id
                    drawerTrackId = null
                }
                if (target.source == "bilibili" && target.duration > 360L && target.isChapter != true) {
                    DrawerSheetActionRow(
                        label = "按章节拆分为合集",
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        tint = palette.accentInfo,
                    ) {
                        onSplitChapters(target)
                        drawerTrackId = null
                    }
                }
                DrawerSheetActionRow(
                    label = "进入多选整理",
                    icon = Icons.Rounded.Check,
                    tint = palette.textSecondary,
                ) {
                    selectedTrackIdList = listOf(target.id)
                    multiSelectMode = true
                    drawerTrackId = null
                }
                if (target.sourceUrl.isNotBlank() || target.bvid.isNotBlank()) {
                    DrawerSheetActionRow(
                        label = "浏览器打开原视频",
                        icon = Icons.Rounded.OpenInBrowser,
                        tint = palette.textSecondary,
                    ) {
                        openExternalUrl(
                            context,
                            target.sourceUrl.ifBlank { "https://www.bilibili.com/video/${target.bvid}" },
                        )
                        drawerTrackId = null
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.borderSubtle,
                )
                DrawerSheetActionRow(
                    label = "从曲库删除",
                    icon = Icons.Rounded.DeleteOutline,
                    tint = palette.accentError,
                    labelColor = palette.accentError,
                ) {
                    trackPendingDeleteId = target.id
                    drawerTrackId = null
                }
            }
        }
    }
}

private fun LibraryCollectionItem.countUnit() = when (kind) {
    LibraryCollectionKind.CHAPTERS -> "章"
    LibraryCollectionKind.CUSTOM -> "首"
    LibraryCollectionKind.MULTI_PART -> "个分 P"
}

internal fun canonicalChapterNumbers(tracks: List<TrackItem>): Map<String, Int> =
    LibraryCollectionGrouper.sortCollectionTracks(tracks, LibraryCollectionKind.CHAPTERS, reversed = false)
        .mapIndexed { index, track -> track.id to index + 1 }.toMap()

internal fun resolveVisiblePartsForCollection(
    collection: LibraryCollectionItem,
    chapterNumbers: Map<String, Int>,
    partQuery: String,
): List<TrackItem> {
    val base = collection.tracks
    val q = partQuery.trim()
    if (q.isEmpty()) return base
    return base.filter { part ->
        val number = chapterNumbers[part.id] ?: part.page
        part.title.contains(q, ignoreCase = true) ||
            "p$number".contains(q, ignoreCase = true) ||
            number.toString() == q
    }
}

private fun formatCollectionDuration(totalSec: Long): String {
    if (totalSec <= 0L) return ""
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    return when {
        hours >= 1L -> if (mins > 0L) "${hours}小时${mins}分" else "${hours}小时"
        mins >= 1L -> "${mins}分钟"
        else -> "${totalSec}秒"
    }
}

private fun buildCollectionSubtitle(
    collection: LibraryCollectionItem,
    progress: CollectionProgress?,
): String = buildString {
    val resume = progress?.takeIf { !it.completed && it.lastPage > 0 }
    if (resume != null) {
        append("上次 P${resume.lastPage} ${formatMs(resume.lastPositionMs)} · ")
    }
    if (collection.tracks.size < collection.totalCountInLibrary) {
        append("已筛选 ${collection.tracks.size} / ")
    }
    append("共 ${collection.totalCountInLibrary} ${collection.countUnit()}")
    if (collection.artist.isNotBlank()) append(" · ${collection.artist}")
    if (resume == null) {
        val duration = formatCollectionDuration(collection.totalDurationSec)
        if (duration.isNotEmpty()) append(" · $duration")
    }
}

@Composable
private fun LayeredCollectionArtwork(
    coverUrl: String,
    count: Int,
    contentDescription: String,
) {
    val palette = BiliWaveTheme.colors
    Box(
        modifier = Modifier.size(width = 52.dp, height = 56.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(0.82f)
                .height(6.dp)
                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                .background(palette.accentInfo.copy(alpha = 0.28f)),
        )
        Box(modifier = Modifier.size(52.dp)) {
            ArtworkThumb(
                coverUrl = coverUrl,
                sizeDp = 52,
                cornerRadiusDp = 12,
                contentDescription = contentDescription,
            )
            Surface(
                shape = RoundedCornerShape(topStart = 8.dp, bottomEnd = 12.dp),
                color = Color(0xCC0B0C10),
                modifier = Modifier.align(Alignment.BottomEnd),
            ) {
                Text(
                    text = "${count}集",
                    style = BiliWaveTextStyles.numericLabelSmall.copy(fontSize = 10.sp),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun CollectionHeaderCard(
    collection: LibraryCollectionItem,
    progress: CollectionProgress?,
    expanded: Boolean,
    isPlayingInside: Boolean,
    selectionMode: Boolean,
    selectionState: ToggleableState,
    onToggleSelectCollection: () -> Unit,
    onToggleExpand: () -> Unit,
    onQuickResume: () -> Unit,
    onMore: () -> Unit,
) {
    val palette = BiliWaveTheme.colors

    SoftCardContainer(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        cornerRadius = BiliWaveRadius.Md,
        highlighted = isPlayingInside || expanded,
        onClick = {
            if (selectionMode) onToggleSelectCollection() else onToggleExpand()
        },
        onLongClick = if (selectionMode) null else onMore,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                TriStateCheckbox(
                    state = selectionState,
                    onClick = onToggleSelectCollection,
                )
            }
            LayeredCollectionArtwork(
                coverUrl = collection.cover,
                count = collection.totalCountInLibrary,
                contentDescription = collection.title,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = collection.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isPlayingInside) palette.brandPrimary else palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (collection.kind == LibraryCollectionKind.CHAPTERS) {
                        DrawerMetaBadge("章节", palette.accentViolet)
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                val hasResume = progress != null && !progress.completed && progress.lastPage > 0
                Text(
                    text = buildCollectionSubtitle(collection, progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasResume) palette.accentInfo else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!selectionMode) {
                BiliWaveCircleIconButton(
                    icon = if (isPlayingInside) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlayingInside) "暂停合集" else "继续播放合集",
                    onClick = onQuickResume,
                    tint = palette.onBrandSoft,
                    containerColor = palette.brandSoftContainer,
                    sizeDp = 38,
                )
                BiliWaveCircleIconButton(
                    icon = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "收起分 P" else "展开分 P",
                    onClick = onToggleExpand,
                    sizeDp = 36,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionExpandedControls(
    collection: LibraryCollectionItem,
    progress: CollectionProgress?,
    isReversed: Boolean,
    chapterNumbers: Map<String, Int>,
    showPartSearchToggle: Boolean,
    partSearchActive: Boolean,
    partSearchQuery: String,
    showingMatchedOnly: Boolean,
    canLocate: Boolean,
    onResumeOrPlay: () -> Unit,
    onToggleReverse: () -> Unit,
    onLocate: () -> Unit,
    onTogglePartSearch: () -> Unit,
    onPartSearchChange: (String) -> Unit,
    onShowAllParts: () -> Unit,
    onMore: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val resumeLabel = if (progress != null && !progress.completed && progress.lastPage > 0) {
        if (progress.lastPositionMs > 0L) {
            "继续播放 P${progress.lastPage} · ${formatMs(progress.lastPositionMs)}"
        } else {
            "继续播放 P${progress.lastPage}"
        }
    } else {
        val first = collection.tracks.firstOrNull()
        val number = chapterNumbers[first?.id] ?: first?.page ?: 1
        if (isReversed) "从 P$number 倒序播放" else "从 P$number 顺序播放"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BiliWavePlayPillButton(
                onClick = onResumeOrPlay,
                text = resumeLabel,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                    color = if (isReversed) palette.infoSoftContainer else palette.surfaceSubtle,
                    onClick = onToggleReverse,
                    modifier = Modifier.heightIn(min = 36.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapVert,
                            contentDescription = "切换正倒序",
                            tint = if (isReversed) palette.onInfoSoft else palette.textSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (isReversed) "倒序" else "正序",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isReversed) palette.onInfoSoft else palette.textSecondary,
                        )
                    }
                }
                if (canLocate) {
                    BiliWaveCircleIconButton(
                        icon = Icons.Rounded.MyLocation,
                        contentDescription = "定位当前集",
                        onClick = onLocate,
                        tint = palette.accentInfo,
                        sizeDp = 34,
                    )
                }
                if (showPartSearchToggle) {
                    BiliWaveCircleIconButton(
                        icon = Icons.Rounded.Search,
                        contentDescription = "搜索合集分 P",
                        onClick = onTogglePartSearch,
                        tint = if (partSearchActive) palette.brandPrimary else palette.textSecondary,
                        sizeDp = 34,
                    )
                }
                BiliWaveCircleIconButton(
                    icon = Icons.Rounded.MoreHoriz,
                    contentDescription = "合集管理",
                    onClick = onMore,
                    tint = palette.textSecondary,
                    sizeDp = 34,
                )
            }
        }

        if (showingMatchedOnly) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "仅显示匹配的 ${collection.tracks.size} 集",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted,
                )
                TextButton(
                    onClick = onShowAllParts,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "展开全部 ${collection.totalCountInLibrary} 集",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }

        AnimatedVisibility(visible = partSearchActive) {
            BiliWaveSearchBar(
                value = partSearchQuery,
                onValueChange = onPartSearchChange,
                placeholder = "在「${collection.title}」内搜索集数或标题",
                onClear = { onPartSearchChange("") },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollectionPartRow(
    part: TrackItem,
    displayIndex: Int,
    kind: LibraryCollectionKind,
    isPlayingCurrent: Boolean,
    isCached: Boolean,
    resumeFraction: Float?,
    resumePositionMs: Long?,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onPlay: () -> Unit,
    onLongPress: () -> Unit,
    onMore: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val highlight = isPlayingCurrent || (selectionMode && selected)
    val badgeText = if (kind == LibraryCollectionKind.CHAPTERS) {
        String.format(Locale.US, "%02d", displayIndex)
    } else {
        String.format(Locale.US, "P%02d", part.page.coerceAtLeast(1))
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() else onPlay() },
                onLongClick = if (selectionMode) {
                    null
                } else {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongPress()
                    }
                },
            ),
        shape = RoundedCornerShape(BiliWaveRadius.Sm),
        color = if (highlight) palette.brandSoftContainer else Color.Transparent,
        contentColor = palette.textPrimary,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(start = 8.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggleSelect() },
                    )
                }
                Box(
                    modifier = Modifier
                        .width(42.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Xs))
                        .background(
                            if (isPlayingCurrent) palette.brandPrimaryFill else palette.surfaceSubtle,
                        )
                        .padding(vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeText,
                        style = BiliWaveTextStyles.numericLabelSmall,
                        color = if (isPlayingCurrent) Color.White else palette.textSecondary,
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = part.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isPlayingCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isPlayingCurrent) palette.onBrandSoft else palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (isCached) {
                            Icon(
                                imageVector = Icons.Rounded.DownloadDone,
                                contentDescription = "已缓存",
                                tint = palette.accentSuccess,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        val durLabel = buildString {
                            if (resumePositionMs != null && resumePositionMs > 0L) {
                                append("已听 ")
                                append(formatMs(resumePositionMs))
                                if (part.duration > 0L) {
                                    append(" / ")
                                    append(formatMs(part.duration * 1000L))
                                }
                            } else if (part.duration > 0L) {
                                append(formatMs(part.duration * 1000L))
                            }
                        }
                        if (durLabel.isNotEmpty()) {
                            Text(
                                text = durLabel,
                                style = BiliWaveTextStyles.numericLabel,
                                color = when {
                                    highlight -> palette.onBrandSoft.copy(alpha = 0.85f)
                                    resumePositionMs != null -> palette.accentInfo
                                    else -> palette.textMuted
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (!selectionMode) {
                    if (part.favorite) {
                        Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = "已收藏",
                            tint = palette.brandPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    IconButton(
                        onClick = onMore,
                        modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "分 P 更多操作",
                            tint = if (highlight) palette.onBrandSoft else palette.textMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (resumeFraction != null && resumeFraction > 0.01f) {
                LinearProgressIndicator(
                    progress = { resumeFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Full)),
                    color = palette.brandPrimary,
                    trackColor = palette.sliderInactiveTrack,
                )
            }
        }
    }
}

@Composable
private fun SwipeableLibraryTrackItem(
    rowKey: String,
    enabled: Boolean,
    onSwipeActive: (String, Boolean) -> Unit,
    onPlayNext: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    BiliWaveSwipeActionRow(
        rowKey = rowKey,
        modifier = modifier,
        enabled = enabled,
        onSwipeActive = onSwipeActive,
        startToEnd = SwipeAction(
            "下一首播放", Icons.AutoMirrored.Rounded.PlaylistPlay, palette.accentInfo, onTrigger = onPlayNext,
        ),
        endToStart = SwipeAction(
            "删除", Icons.Rounded.DeleteOutline, palette.accentError, destructive = true, onTrigger = onRequestDelete,
        ),
    ) {
        content()
    }
}

@Composable
private fun CollectionRenameDialog(
    currentTitle: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var nameInput by rememberSaveable(currentTitle) { mutableStateOf(currentTitle) }
    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名合集") },
        text = {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("合集名称") },
                singleLine = true,
                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onSave(nameInput.trim()) },
                enabled = nameInput.isNotBlank(),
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
private fun TrackMetadataEditDialog(
    track: TrackItem,
    onDismiss: () -> Unit,
    onSave: (title: String, artist: String) -> Unit,
) {
    var titleInput by rememberSaveable(track.id) { mutableStateOf(track.title) }
    var artistInput by rememberSaveable(track.id) { mutableStateOf(track.artist) }
    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑歌名 / 歌手") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("歌名") },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = artistInput,
                    onValueChange = { artistInput = it },
                    label = { Text("歌手") },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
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

private fun openExternalUrl(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/**
 * Shared Bilibili link / multi-P collection import dialog.
 * AU-17: Keyed on `state.resolveSessionId` + `rememberSaveable` selections so screen rotation
 * never wipes custom album title or part checkboxes.
 */
@Composable
fun ImportBilibiliDialog(
    state: BiliWaveUiState,
    onDismiss: () -> Unit,
    onInputChange: (String) -> Unit,
    onResolve: () -> Unit,
    onImport: (
        selected: List<ResolvedBiliCandidate>,
        newPlaylistName: String?,
        customAlbumTitle: String?,
    ) -> Unit,
) {
    val palette = BiliWaveTheme.colors
    var lastAppliedSessionId by rememberSaveable { mutableLongStateOf(-1L) }
    var selectedIndices by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    var customAlbumTitle by rememberSaveable { mutableStateOf("") }
    var alsoCreatePlaylist by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }

    val existingBvidCidSet = remember(state.tracks) {
        state.tracks
            .filter { it.source == "bilibili" && it.bvid.isNotBlank() && it.cid > 0L && it.isChapter != true }
            .mapTo(HashSet()) { "${it.bvid}_${it.cid}" }
    }

    LaunchedEffect(state.resolveSessionId, state.resolvedCandidates) {
        val candidates = state.resolvedCandidates
        if (candidates.isEmpty()) {
            selectedIndices = emptyList()
            lastAppliedSessionId = -1L
            return@LaunchedEffect
        }
        if (shouldResetImportDialogState(state.resolveSessionId, lastAppliedSessionId, hasCandidates = true)) {
            val defaultAlbum = candidates.firstOrNull { it.album.isNotBlank() }?.album
                ?: candidates.firstOrNull()?.title.orEmpty()
            customAlbumTitle = defaultAlbum
            alsoCreatePlaylist = false
            newPlaylistName = ""
            val missingIndices = candidates.indices.filter { idx ->
                val c = candidates[idx]
                "${c.bvid}_${c.cid}" !in existingBvidCidSet
            }
            selectedIndices = if (missingIndices.isNotEmpty()) {
                missingIndices
            } else {
                candidates.indices.toList()
            }
            lastAppliedSessionId = state.resolveSessionId
        }
    }

    val isMultiPart = state.resolvedCandidates.size > 1

    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (isMultiPart) "导入多 P 合集" else "导入 B 站链接")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = state.importInputText,
                    onValueChange = onInputChange,
                    label = { Text("粘贴 B 站链接、b23.tv 或 BV 号") },
                    singleLine = false,
                    maxLines = 2,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isMultiPart) {
                        val allSelected = selectedIndices.size == state.resolvedCandidates.size
                        TextButton(
                            onClick = {
                                selectedIndices = if (allSelected) {
                                    emptyList()
                                } else {
                                    state.resolvedCandidates.indices.toList()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp),
                        ) {
                            Text(if (allSelected) "取消全选" else "全选 (${state.resolvedCandidates.size} 集)")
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
                    if (isMultiPart) {
                        Surface(
                            shape = RoundedCornerShape(BiliWaveRadius.Sm),
                            color = palette.surfaceSubtle,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "检测到 ${state.resolvedCandidates.size} 个分 P，将作为 1 个可展开合集加入曲库，不刷屏单曲列表。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                        OutlinedTextField(
                            value = customAlbumTitle,
                            onValueChange = { customAlbumTitle = it },
                            label = { Text("合集名称") },
                            singleLine = true,
                            shape = RoundedCornerShape(BiliWaveRadius.Sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 210.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(
                            items = state.resolvedCandidates,
                            key = { _, c -> "${c.bvid}_${c.cid}_${c.page}" },
                            contentType = { _, _ -> "resolved_candidate" },
                        ) { index, candidate ->
                            val checked = index in selectedIndices
                            val alreadyInLibrary = "${candidate.bvid}_${candidate.cid}" in existingBvidCidSet
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                                    .clickable {
                                        selectedIndices = if (checked) {
                                            selectedIndices - index
                                        } else {
                                            selectedIndices + index
                                        }
                                    },
                                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                color = if (checked) palette.surfaceSubtle else Color.Transparent,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            selectedIndices = if (isChecked) {
                                                (selectedIndices + index).distinct()
                                            } else {
                                                selectedIndices - index
                                            }
                                        },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isMultiPart) {
                                                "P${candidate.page} · ${candidate.title}"
                                            } else {
                                                candidate.title
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = palette.textPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = buildString {
                                                    append(candidate.artist)
                                                    if (candidate.duration > 0L) {
                                                        append(" · ")
                                                        append(formatMs(candidate.duration * 1000L))
                                                    }
                                                },
                                                style = BiliWaveTextStyles.numericLabel,
                                                color = palette.textSecondary,
                                            )
                                            if (alreadyInLibrary) {
                                                DrawerMetaBadge("已在曲库", palette.accentSuccess)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(BiliWaveRadius.Xs))
                            .clickable {
                                alsoCreatePlaylist = !alsoCreatePlaylist
                                if (alsoCreatePlaylist && newPlaylistName.isBlank()) {
                                    newPlaylistName = customAlbumTitle.take(32)
                                }
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = alsoCreatePlaylist,
                            onCheckedChange = { checked ->
                                alsoCreatePlaylist = checked
                                if (checked && newPlaylistName.isBlank()) {
                                    newPlaylistName = customAlbumTitle.take(32)
                                }
                            },
                        )
                        Text(
                            text = "同时创建自建歌单（可选）",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                    if (alsoCreatePlaylist) {
                        OutlinedTextField(
                            value = newPlaylistName,
                            onValueChange = { newPlaylistName = it },
                            label = { Text("歌单名称") },
                            singleLine = true,
                            shape = RoundedCornerShape(BiliWaveRadius.Sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            val selected = selectedIndices
                .distinct()
                .sorted()
                .mapNotNull { state.resolvedCandidates.getOrNull(it) }
            Button(
                onClick = {
                    val playlistArg = if (alsoCreatePlaylist) {
                        newPlaylistName.trim().ifBlank { null }
                    } else {
                        null
                    }
                    val albumArg = if (isMultiPart) customAlbumTitle.trim().ifBlank { null } else null
                    onImport(selected, playlistArg, albumArg)
                },
                enabled = selected.isNotEmpty(),
            ) {
                Text(
                    when {
                        isMultiPart -> "作为合集导入 (${selected.size})"
                        state.importAutoPlay -> "导入并播放"
                        else -> "导入曲库"
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
