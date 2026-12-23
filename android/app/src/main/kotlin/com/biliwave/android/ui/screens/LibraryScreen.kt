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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.LibraryCollectionGrouper
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.LibraryDisplayEntry
import com.biliwave.android.core.LibraryFilterTab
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
import kotlinx.coroutines.launch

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
    onSelectFilterTab: (LibraryFilterTab) -> Unit,
    onUpdateLibrarySearch: (String) -> Unit,
    onImportLocalAudioUris: (List<Uri>) -> Unit,
    onOpenImportDialog: () -> Unit,
    onAppendTracksToQueue: (List<TrackItem>) -> Unit = {},
    onFavoriteTracks: (List<TrackItem>) -> Unit = {},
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
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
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

    val displayEntries = remember(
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

    val visibleTracks = remember(displayEntries) {
        displayEntries.flatMap { entry ->
            when (entry) {
                is LibraryDisplayEntry.SingleTrack -> listOf(entry.track)
                is LibraryDisplayEntry.Collection -> entry.collection.tracks
            }
        }
    }

    var searchBarExpanded by rememberSaveable { mutableStateOf(false) }
    var showImportMenu by remember { mutableStateOf(false) }
    var showOrganizeMenu by remember { mutableStateOf(false) }

    // Single-open accordion state (`DEC-2`); search auto-expansion overrides cleanly.
    var expandedCollectionKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showAllMatchedCollectionKeys by remember { mutableStateOf(setOf<String>()) }
    var partSearchActiveForKey by remember { mutableStateOf<String?>(null) }
    var partSearchQuery by remember { mutableStateOf("") }

    var trackPendingDelete by remember { mutableStateOf<TrackItem?>(null) }
    var trackPendingAddPlaylist by remember { mutableStateOf<TrackItem?>(null) }
    var drawerTrack by remember { mutableStateOf<TrackItem?>(null) }
    var editTrack by remember { mutableStateOf<TrackItem?>(null) }
    var trimTrack by remember { mutableStateOf<TrackItem?>(null) }

    var drawerCollection by remember { mutableStateOf<LibraryCollectionItem?>(null) }
    var collectionPendingRename by remember { mutableStateOf<LibraryCollectionItem?>(null) }
    var collectionPendingDelete by remember { mutableStateOf<LibraryCollectionItem?>(null) }
    var collectionPendingAddPlaylist by remember { mutableStateOf<LibraryCollectionItem?>(null) }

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

    LaunchedEffect(state.librarySearchQuery) {
        if (state.librarySearchQuery.isNotBlank()) {
            searchBarExpanded = true
        } else {
            showAllMatchedCollectionKeys = emptySet()
        }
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
            .padding(horizontal = 16.dp),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        // Level-1 Compact Top Bar (~52dp): Title + Count pill + 3 clean icon actions (`DEC-1`)
        if (multiSelectMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "已选 ${selectedTrackIds.size} 首",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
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
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "曲库",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colorScheme.onBackground,
                    )
                    if (state.tracks.isNotEmpty()) {
                        val countLabel = if (
                            effectiveFilterTab != LibraryFilterTab.ALL ||
                            state.librarySearchQuery.isNotBlank()
                        ) {
                            "${visibleTracks.size} / ${state.tracks.size}"
                        } else {
                            "${state.tracks.size}"
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = palette.subtleItemFill,
                        ) {
                            Text(
                                text = countLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                // Search toggle icon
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
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索曲库",
                        tint = if (searchBarExpanded || state.librarySearchQuery.isNotBlank()) {
                            palette.accentPink
                        } else {
                            colorScheme.onSurfaceVariant
                        },
                    )
                }

                // Import menu icon (`+`)
                Box {
                    IconButton(onClick = { showImportMenu = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "导入音乐",
                            tint = colorScheme.onSurface,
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

                // Organize menu icon (`⋯`): Sort + Multi-select + Smart clean names
                Box {
                    IconButton(onClick = { showOrganizeMenu = true }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = "排序与整理",
                            tint = colorScheme.onSurfaceVariant,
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
                                        color = if (selected) palette.accentPink else colorScheme.onSurface,
                                    )
                                },
                                trailingIcon = if (selected) {
                                    {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = palette.accentPink,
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
                                selectedTrackIds = emptySet()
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

        // Collapsible inline search field (hidden at rest to maximize browsing area)
        AnimatedVisibility(
            visible = searchBarExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            OutlinedTextField(
                value = state.librarySearchQuery,
                onValueChange = onUpdateLibrarySearch,
                placeholder = { Text("搜索歌名、合集、歌手或 BV 号", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    IconButton(
                        onClick = {
                            if (state.librarySearchQuery.isNotEmpty()) {
                                onUpdateLibrarySearch("")
                            } else {
                                searchBarExpanded = false
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.Clear, contentDescription = "关闭搜索", modifier = Modifier.size(18.dp))
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp),
            )
        }

        if (state.tracks.isEmpty()) {
            LibraryEmptyState(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                title = "曲库还是空的",
                subtitle = "粘贴 B 站视频 / 多 P 有声书链接，或导入本地音频开始聆听",
                showActions = true,
                onImportBili = onOpenImportDialog,
                onImportLocal = { localAudioPicker.launch(arrayOf("audio/*")) },
            )
        } else {
            // Compute flattened lazy item indexes so "locate current part" scrolls accurately
            val locateIndexMap = remember(
                displayEntries,
                expandedCollectionKey,
                partSearchActiveForKey,
                partSearchQuery,
                showAllMatchedCollectionKeys,
                state.tracks,
                state.reversedCollectionKeys,
            ) {
                val map = HashMap<String, Int>()
                var cursor = 1 // index 0 is the scrollable filter + quick-play strip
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
                            val isExpanded = col.autoExpandedBySearch || expandedCollectionKey == col.key
                            if (isExpanded) {
                                cursor += 1 // expanded controls bar
                                val effectiveParts = resolveVisiblePartsForCollection(
                                    collection = col,
                                    allTracks = state.tracks,
                                    forceShowAll = col.key in showAllMatchedCollectionKeys,
                                    reversed = col.key in state.reversedCollectionKeys,
                                    partQuery = if (partSearchActiveForKey == col.key) partSearchQuery else "",
                                )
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
                // Item 0: Scrollable lightweight filter & quick-play strip (~42dp, yields screen on scroll)
                item(key = "library_filter_play_strip", contentType = "filter_strip") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items(filterTabs, key = { it.name }) { tab ->
                                val selected = effectiveFilterTab == tab
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (selected) {
                                        colorScheme.primaryContainer
                                    } else {
                                        palette.subtleItemFill
                                    },
                                    onClick = { onSelectFilterTab(tab) },
                                ) {
                                    Text(
                                        text = tab.labelZh,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) {
                                            colorScheme.onPrimaryContainer
                                        } else {
                                            colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }

                        if (visibleTracks.isNotEmpty() && !multiSelectMode) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = palette.accentPink.copy(alpha = 0.16f),
                                onClick = onPlayAllVisible,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "播放全部",
                                        tint = palette.accentPink,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "播放",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.accentPink,
                                    )
                                }
                            }
                            Surface(
                                shape = CircleShape,
                                color = palette.subtleItemFill,
                                onClick = onShuffleAllVisible,
                            ) {
                                Box(
                                    modifier = Modifier.size(32.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Shuffle,
                                        contentDescription = "随机播放",
                                        tint = colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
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
                        LibraryEmptyState(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 64.dp),
                            title = emptyTitle,
                            subtitle = emptySub,
                            showActions = false,
                            onImportBili = onOpenImportDialog,
                            onImportLocal = { localAudioPicker.launch(arrayOf("audio/*")) },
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
                                    SwipeableLibraryTrackItem(
                                        rowKey = "library_${track.id}",
                                        enabled = !multiSelectMode,
                                        onSwipeActive = onSwipeActive,
                                        onPlayNext = { onPlayNext(track) },
                                        onRequestDelete = { trackPendingDelete = track },
                                    ) {
                                        BorderlessTrackRow(
                                            track = track,
                                            isPlayingCurrent = track.id == currentTrackId,
                                            isCached = isCached,
                                            longAudioProgress = trackProgress,
                                            onPlay = { onPlayTrack(track) },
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

                            is LibraryDisplayEntry.Collection -> {
                                val col = entry.collection
                                val progress = state.collectionProgressMap[col.key]
                                val isReversed = col.key in state.reversedCollectionKeys
                                val isExpanded = col.autoExpandedBySearch || expandedCollectionKey == col.key
                                val isPlayingInCollection = currentTrackId != null &&
                                    col.tracks.any { it.id == currentTrackId }

                                val allColTrackIds = col.tracks.map { it.id }.toSet()
                                val selectedInCol = allColTrackIds.count { it in selectedTrackIds }
                                val selectionState = when {
                                    selectedInCol == 0 -> ToggleableState.Off
                                    selectedInCol == allColTrackIds.size -> ToggleableState.On
                                    else -> ToggleableState.Indeterminate
                                }

                                val toggleExpand: () -> Unit = {
                                    if (expandedCollectionKey == col.key) {
                                        expandedCollectionKey = null
                                        if (partSearchActiveForKey == col.key) {
                                            partSearchActiveForKey = null
                                            partSearchQuery = ""
                                        }
                                    } else {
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
                                        isPlayingInside = isPlayingInCollection,
                                        selectionMode = multiSelectMode,
                                        selectionState = selectionState,
                                        onToggleSelectCollection = {
                                            selectedTrackIds = if (selectionState == ToggleableState.On) {
                                                selectedTrackIds - allColTrackIds
                                            } else {
                                                selectedTrackIds + allColTrackIds
                                            }
                                        },
                                        onToggleExpand = toggleExpand,
                                        onQuickResume = { onPlayCollection(col, true, null) },
                                        onMore = { drawerCollection = col },
                                    )
                                }

                                if (isExpanded) {
                                    val forceShowAll = col.key in showAllMatchedCollectionKeys
                                    val activePartQuery = if (partSearchActiveForKey == col.key) partSearchQuery else ""
                                    val visibleParts = resolveVisiblePartsForCollection(
                                        collection = col,
                                        allTracks = state.tracks,
                                        forceShowAll = forceShowAll,
                                        reversed = isReversed,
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
                                            onMore = { drawerCollection = col },
                                        )
                                    }

                                    itemsIndexed(
                                        items = visibleParts,
                                        key = { _, part -> "col_part_${col.key}_${part.id}" },
                                        contentType = { _, _ -> "collection_part" },
                                    ) { idx, part ->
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
                                            onRequestDelete = { trackPendingDelete = part },
                                            modifier = Modifier.padding(start = 14.dp),
                                        ) {
                                            CollectionPartRow(
                                                part = part,
                                                displayIndex = idx + 1,
                                                kind = col.kind,
                                                isPlayingCurrent = part.id == currentTrackId,
                                                isCached = isCached,
                                                resumeFraction = partProgressFraction,
                                                resumePositionMs = if (partProgressFraction != null) progress?.lastPositionMs else null,
                                                selectionMode = multiSelectMode,
                                                selected = part.id in selectedTrackIds,
                                                onToggleSelect = {
                                                    selectedTrackIds = if (part.id in selectedTrackIds) {
                                                        selectedTrackIds - part.id
                                                    } else {
                                                        selectedTrackIds + part.id
                                                    }
                                                },
                                                onPlay = {
                                                    onPlayCollection(
                                                        col.copy(tracks = visibleParts),
                                                        false,
                                                        part,
                                                    )
                                                },
                                                onLongPress = { drawerTrack = part },
                                                onMore = { drawerTrack = part },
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
            Spacer(modifier = Modifier.height(6.dp))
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
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // --- Dialogs & Bottom Sheets ---

    trackPendingAddPlaylist?.let { targetTrack ->
        AddToPlaylistDialog(
            trackTitle = targetTrack.title,
            playlists = state.playlists,
            onDismiss = { trackPendingAddPlaylist = null },
            onSelectPlaylist = { pl ->
                onAddTrackToPlaylist(pl.id, targetTrack.id)
                trackPendingAddPlaylist = null
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAddTrack(name, targetTrack.id)
                trackPendingAddPlaylist = null
            },
        )
    }

    collectionPendingAddPlaylist?.let { targetCol ->
        AddToPlaylistDialog(
            trackTitle = "合集「${targetCol.title}」（${targetCol.tracks.size} 集）",
            playlists = state.playlists,
            onDismiss = { collectionPendingAddPlaylist = null },
            onSelectPlaylist = { pl ->
                val ordered = LibraryCollectionGrouper.sortCollectionTracks(
                    targetCol.tracks,
                    targetCol.kind,
                    reversed = false,
                )
                onAddTracksToPlaylist(pl.id, ordered.map { it.id })
                collectionPendingAddPlaylist = null
            },
            onCreateAndAdd = { name ->
                val ordered = LibraryCollectionGrouper.sortCollectionTracks(
                    targetCol.tracks,
                    targetCol.kind,
                    reversed = false,
                )
                onCreatePlaylistAndAddTracks(name, ordered.map { it.id })
                collectionPendingAddPlaylist = null
            },
        )
    }

    collectionPendingRename?.let { targetCol ->
        CollectionRenameDialog(
            currentTitle = targetCol.title,
            onDismiss = { collectionPendingRename = null },
            onSave = { newName ->
                onRenameCollection(targetCol, newName)
                collectionPendingRename = null
            },
        )
    }

    collectionPendingDelete?.let { targetCol ->
        AlertDialog(
            onDismissRequest = { collectionPendingDelete = null },
            title = { Text("删除整个合集？") },
            text = {
                Text(
                    text = "将从曲库及所有歌单中移除「${targetCol.title}」的全部 ${targetCol.totalCountInLibrary} 个分 P，并清理关联缓存。",
                    color = colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteCollection(targetCol)
                        if (expandedCollectionKey == targetCol.key) expandedCollectionKey = null
                        collectionPendingDelete = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { collectionPendingDelete = null }) {
                    Text("取消")
                }
            },
        )
    }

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

    // Collection actions bottom sheet
    drawerCollection?.let { targetCol ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val colProgress = state.collectionProgressMap[targetCol.key]
        val colReversed = targetCol.key in state.reversedCollectionKeys
        ModalBottomSheet(
            onDismissRequest = { drawerCollection = null },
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
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildCollectionSubtitle(targetCol, colProgress),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 4-tile quick action strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DrawerQuickActionTile(
                        label = if (colProgress != null && !colProgress.completed) "继续播放" else "顺序播放",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.accentPink,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayCollection(targetCol, true, null)
                        drawerCollection = null
                    }
                    DrawerQuickActionTile(
                        label = "从头播放",
                        icon = Icons.Rounded.Refresh,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onPlayCollection(targetCol, false, null)
                        drawerCollection = null
                    }
                    DrawerQuickActionTile(
                        label = "加入队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendCollectionToQueue(targetCol)
                        drawerCollection = null
                    }
                    DrawerQuickActionTile(
                        label = "加入歌单",
                        icon = Icons.Rounded.LibraryAdd,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        collectionPendingAddPlaylist = targetCol
                        drawerCollection = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.listDividerSubtle,
                )

                LibraryDrawerAction(
                    label = if (colReversed) "切换为正序（P1 → Pn）" else "切换为倒序（Pn → P1）",
                    icon = Icons.Rounded.SwapVert,
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    onToggleCollectionReverseOrder(targetCol.key)
                    drawerCollection = null
                }
                if (targetCol.kind == LibraryCollectionKind.MULTI_PART && targetCol.bvid.isNotBlank()) {
                    LibraryDrawerAction(
                        label = "检查 / 补齐缺失分 P",
                        icon = Icons.Rounded.Add,
                        tint = palette.accentCyan,
                    ) {
                        onSyncCollectionParts(targetCol)
                        drawerCollection = null
                    }
                }
                LibraryDrawerAction(
                    label = "重命名合集",
                    icon = Icons.Rounded.Edit,
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    collectionPendingRename = targetCol
                    drawerCollection = null
                }
                if (targetCol.bvid.isNotBlank()) {
                    LibraryDrawerAction(
                        label = "浏览器打开原视频",
                        icon = Icons.Rounded.OpenInBrowser,
                        tint = colorScheme.onSurfaceVariant,
                    ) {
                        openExternalUrl(context, "https://www.bilibili.com/video/${targetCol.bvid}")
                        drawerCollection = null
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.listDividerSubtle,
                )
                LibraryDrawerAction(
                    label = "删除整个合集（${targetCol.totalCountInLibrary} 集）",
                    icon = Icons.Rounded.DeleteOutline,
                    tint = colorScheme.error,
                    labelColor = colorScheme.error,
                ) {
                    collectionPendingDelete = targetCol
                    drawerCollection = null
                }
            }
        }
    }

    // 2-tier single-track bottom sheet: 4-grid high-frequency actions + compact secondary list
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
                            color = colorScheme.onSurface,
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
                        }
                    }
                }

                // Tier 1: 4-grid thumb-friendly high-frequency actions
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
                        onPlayNext(target)
                        drawerTrack = null
                    }
                    DrawerQuickActionTile(
                        label = "加队列",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        onAppendToQueue(target)
                        drawerTrack = null
                    }
                    DrawerQuickActionTile(
                        label = if (target.favorite) "已收藏" else "收藏",
                        icon = if (target.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        tint = palette.accentPink,
                        modifier = Modifier.weight(1f),
                    ) {
                        onToggleFavorite(target)
                        drawerTrack = null
                    }
                    DrawerQuickActionTile(
                        label = "加歌单",
                        icon = Icons.Rounded.LibraryAdd,
                        tint = palette.accentCyan,
                        modifier = Modifier.weight(1f),
                    ) {
                        trackPendingAddPlaylist = target
                        drawerTrack = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.listDividerSubtle,
                )

                // Tier 2: Compact secondary actions
                LibraryDrawerAction(
                    label = "编辑歌名 / 歌手",
                    icon = Icons.Rounded.Edit,
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    editTrack = target
                    drawerTrack = null
                }
                LibraryDrawerAction(
                    label = "掐头去尾",
                    icon = Icons.Rounded.Tune,
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    trimTrack = target
                    drawerTrack = null
                }
                if (target.source == "bilibili" && target.duration > 360L && target.isChapter != true) {
                    LibraryDrawerAction(
                        label = "按章节拆分为合集",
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
                    tint = colorScheme.onSurfaceVariant,
                ) {
                    selectedTrackIds = setOf(target.id)
                    multiSelectMode = true
                    drawerTrack = null
                }
                if (target.sourceUrl.isNotBlank() || target.bvid.isNotBlank()) {
                    LibraryDrawerAction(
                        label = "浏览器打开原视频",
                        icon = Icons.Rounded.OpenInBrowser,
                        tint = colorScheme.onSurfaceVariant,
                    ) {
                        openExternalUrl(
                            context,
                            target.sourceUrl.ifBlank { "https://www.bilibili.com/video/${target.bvid}" },
                        )
                        drawerTrack = null
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = palette.listDividerSubtle,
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

private fun resolveVisiblePartsForCollection(
    collection: LibraryCollectionItem,
    allTracks: List<TrackItem>,
    forceShowAll: Boolean,
    reversed: Boolean,
    partQuery: String,
): List<TrackItem> {
    val base = if (forceShowAll && collection.showingMatchedOnly) {
        val fullMembers = allTracks.filter {
            LibraryCollectionGrouper.groupKeyForTrack(it) == collection.key
        }
        LibraryCollectionGrouper.sortCollectionTracks(
            if (fullMembers.isNotEmpty()) fullMembers else collection.tracks,
            collection.kind,
            reversed = reversed,
        )
    } else {
        collection.tracks
    }
    val q = partQuery.trim()
    if (q.isEmpty()) return base
    return base.filter { part ->
        part.title.contains(q, ignoreCase = true) ||
            "p${part.page}".contains(q, ignoreCase = true) ||
            part.page.toString() == q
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
    append(collection.artist)
    append(" · 共 ")
    append(collection.totalCountInLibrary)
    append(" 集")
    if (progress != null && !progress.completed && progress.lastPage > 0) {
        append(" · 上次听到 P")
        append(progress.lastPage)
        if (progress.lastPositionMs > 0L) {
            append(" ")
            append(formatMs(progress.lastPositionMs))
        }
    } else {
        val dur = formatCollectionDuration(collection.totalDurationSec)
        if (dur.isNotEmpty()) {
            append(" · ")
            append(dur)
        }
    }
}

@Composable
private fun LibraryEmptyState(
    modifier: Modifier,
    title: String,
    subtitle: String,
    showActions: Boolean,
    onImportBili: () -> Unit,
    onImportLocal: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = palette.subtleItemFill,
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.LibraryMusic,
                    contentDescription = null,
                    tint = palette.accentPink.copy(alpha = 0.85f),
                    modifier = Modifier.size(30.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textMuted,
                textAlign = TextAlign.Center,
            )
        }
        if (showActions) {
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = onImportBili) {
                    Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("导入 B 站链接")
                }
                OutlinedButton(onClick = onImportLocal) {
                    Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("本地音频")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BorderlessTrackRow(
    track: TrackItem,
    isPlayingCurrent: Boolean,
    isCached: Boolean,
    longAudioProgress: CollectionProgress?,
    onPlay: () -> Unit,
    onLongPress: () -> Unit,
    onMore: () -> Unit,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val highlight = isPlayingCurrent || (selectionMode && selected)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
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
        shape = RoundedCornerShape(14.dp),
        color = if (highlight) palette.activeHighlightFill else Color.Transparent,
        contentColor = colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() },
                )
            }
            ArtworkThumb(
                coverUrl = track.cover,
                sizeDp = 50,
                cornerRadiusDp = 10,
                contentDescription = track.title,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (isPlayingCurrent) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isPlayingCurrent) palette.accentPink else colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(3.dp))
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
                        if (longAudioProgress != null && !longAudioProgress.completed && longAudioProgress.lastPositionMs > 0L) {
                            append(" · 续播 ")
                            append(formatMs(longAudioProgress.lastPositionMs))
                        }
                        if (!track.quality.isNullOrBlank() && track.quality.contains("Hi-Res", ignoreCase = true)) {
                            append(" · Hi-Res")
                        }
                    }
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isPlayingCurrent) palette.accentCyan else colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!selectionMode) {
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
                    onClick = onMore,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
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
        // Subtle stacked card peek on top to visually signify a collection
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(0.82f)
                .height(6.dp)
                .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                .background(palette.accentCyan.copy(alpha = 0.28f)),
        )
        Box(modifier = Modifier.size(52.dp)) {
            ArtworkThumb(
                coverUrl = coverUrl,
                sizeDp = 52,
                cornerRadiusDp = 11,
                contentDescription = contentDescription,
            )
            Surface(
                shape = RoundedCornerShape(topStart = 7.dp, bottomEnd = 10.dp),
                color = Color(0xCC0D111C),
                modifier = Modifier.align(Alignment.BottomEnd),
            ) {
                Text(
                    text = "${count}集",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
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
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val fill = when {
        isPlayingInside || expanded -> palette.collectionCardExpandedFill
        else -> palette.collectionCardFill
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = {
                    if (selectionMode) onToggleSelectCollection() else onToggleExpand()
                },
                onLongClick = if (selectionMode) {
                    null
                } else {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onMore()
                    }
                },
            ),
        shape = RoundedCornerShape(16.dp),
        color = fill,
        border = BorderStroke(0.6.dp, palette.collectionCardBorder),
        contentColor = colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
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
                        fontWeight = FontWeight.SemiBold,
                        color = if (isPlayingInside) palette.accentPink else colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (collection.kind == LibraryCollectionKind.CHAPTERS) {
                        LibraryDrawerBadge("章节", palette.accentViolet)
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                val hasResume = progress != null && !progress.completed && progress.lastPage > 0
                Text(
                    text = buildCollectionSubtitle(collection, progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasResume) palette.accentCyan else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!selectionMode) {
                IconButton(
                    onClick = onQuickResume,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "继续播放合集",
                        tint = palette.accentPink,
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "收起分 P" else "展开分 P",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CollectionExpandedControls(
    collection: LibraryCollectionItem,
    progress: CollectionProgress?,
    isReversed: Boolean,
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
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val resumeLabel = if (progress != null && !progress.completed && progress.lastPage > 0) {
        if (progress.lastPositionMs > 0L) {
            "继续播放 P${progress.lastPage} · ${formatMs(progress.lastPositionMs)}"
        } else {
            "继续播放 P${progress.lastPage}"
        }
    } else {
        "从 P1 顺序播放"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.accentPink.copy(alpha = 0.16f),
                onClick = onResumeOrPlay,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = palette.accentPink,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = resumeLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.accentPink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.subtleItemFill,
                onClick = onToggleReverse,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapVert,
                        contentDescription = "切换正倒序",
                        tint = if (isReversed) palette.accentCyan else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = if (isReversed) "倒序" else "正序",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isReversed) palette.accentCyan else colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (canLocate) {
                IconButton(
                    onClick = onLocate,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = "定位当前集",
                        tint = palette.accentCyan,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            if (showPartSearchToggle) {
                IconButton(
                    onClick = onTogglePartSearch,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索合集分 P",
                        tint = if (partSearchActive) palette.accentPink else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            IconButton(
                onClick = onMore,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = "合集管理",
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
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
            OutlinedTextField(
                value = partSearchQuery,
                onValueChange = onPartSearchChange,
                placeholder = { Text("在「${collection.title}」内搜索集数或标题", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                trailingIcon = {
                    if (partSearchQuery.isNotEmpty()) {
                        IconButton(onClick = { onPartSearchChange("") }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "清空", modifier = Modifier.size(16.dp))
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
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
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val highlight = isPlayingCurrent || (selectionMode && selected)
    val badgeText = if (kind == LibraryCollectionKind.CHAPTERS) {
        "%02d".format(displayIndex)
    } else {
        "P%02d".format(part.page.coerceAtLeast(1))
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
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
        shape = RoundedCornerShape(12.dp),
        color = if (highlight) palette.activeHighlightFill else Color.Transparent,
        contentColor = colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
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
                        .width(40.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (isPlayingCurrent) {
                                palette.accentPink.copy(alpha = 0.18f)
                            } else {
                                palette.subtleItemFill
                            },
                        )
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold,
                        color = if (isPlayingCurrent) palette.accentPink else colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = part.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isPlayingCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isPlayingCurrent) palette.accentPink else colorScheme.onSurface,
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
                                tint = palette.accentSuccess.copy(alpha = 0.85f),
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
                                style = MaterialTheme.typography.labelSmall,
                                color = if (resumePositionMs != null) palette.accentCyan else palette.textMuted,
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
                            tint = palette.accentPink,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    IconButton(
                        onClick = onMore,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "分 P 更多操作",
                            tint = colorScheme.onSurfaceVariant,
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
                        .padding(horizontal = 8.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = palette.accentCyan,
                    trackColor = palette.sliderInactiveTrack,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    val haptic = LocalHapticFeedback.current
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            when (target) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onPlayNext()
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onRequestDelete()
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
        modifier = modifier.fillMaxWidth(),
        backgroundContent = {
            LibrarySwipeBackground(
                state = dismissState,
                startLabel = "下一首播放",
                endLabel = "删除",
            )
        },
        enableDismissFromStartToEnd = true,
        enableDismissFromEndToStart = true,
        gesturesEnabled = enabled,
    ) {
        content()
    }
}

@Composable
private fun DrawerQuickActionTile(
    label: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = palette.subtleItemFill,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 11.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
private fun CollectionRenameDialog(
    currentTitle: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var nameInput by remember(currentTitle) { mutableStateOf(currentTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名合集") },
        text = {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("合集名称") },
                singleLine = true,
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
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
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

/**
 * Shared Bilibili link / multi-P collection import dialog.
 * Hoisted to [com.biliwave.android.ui.BiliWaveApp] so both Library and Discover multi-P `+`
 * flows can open it seamlessly without jarring tab jumps (`DEC-3`).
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
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val selectedIndices = remember { mutableStateListOf<Int>() }
    var customAlbumTitle by rememberSaveable { mutableStateOf("") }
    var alsoCreatePlaylist by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }

    val existingBvidCidSet = remember(state.tracks) {
        state.tracks
            .filter { it.source == "bilibili" && it.bvid.isNotBlank() && it.cid > 0L && it.isChapter != true }
            .mapTo(HashSet()) { "${it.bvid}_${it.cid}" }
    }

    LaunchedEffect(state.resolvedCandidates) {
        selectedIndices.clear()
        val candidates = state.resolvedCandidates
        val defaultAlbum = candidates.firstOrNull { it.album.isNotBlank() }?.album
            ?: candidates.firstOrNull()?.title.orEmpty()
        customAlbumTitle = defaultAlbum
        alsoCreatePlaylist = false
        newPlaylistName = ""
        if (candidates.isNotEmpty()) {
            // If syncing an already-partially-imported collection, pre-select only missing/new parts;
            // otherwise pre-select all parts so importing a brand-new audiobook is 1 tap.
            val missingIndices = candidates.indices.filter { idx ->
                val c = candidates[idx]
                "${c.bvid}_${c.cid}" !in existingBvidCidSet
            }
            if (missingIndices.isNotEmpty()) {
                selectedIndices.addAll(missingIndices)
            } else {
                selectedIndices.addAll(candidates.indices)
            }
        }
    }

    val isMultiPart = state.resolvedCandidates.size > 1

    AlertDialog(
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
                                selectedIndices.clear()
                                if (!allSelected) {
                                    selectedIndices.addAll(state.resolvedCandidates.indices)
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
                            shape = RoundedCornerShape(10.dp),
                            color = palette.subtleItemFill,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "检测到 ${state.resolvedCandidates.size} 个分 P，将作为 1 个可展开合集加入曲库，不刷屏单曲列表。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                        OutlinedTextField(
                            value = customAlbumTitle,
                            onValueChange = { customAlbumTitle = it },
                            label = { Text("合集名称") },
                            singleLine = true,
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
                            key = { idx, c -> "${idx}_${c.bvid}_${c.cid}_${c.page}" },
                            contentType = { _, _ -> "resolved_candidate" },
                        ) { index, candidate ->
                            val checked = selectedIndices.contains(index)
                            val alreadyInLibrary = "${candidate.bvid}_${candidate.cid}" in existingBvidCidSet
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        if (checked) selectedIndices.remove(index) else selectedIndices.add(index)
                                    },
                                shape = RoundedCornerShape(10.dp),
                                color = if (checked) palette.subtleItemFill else Color.Transparent,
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
                                            if (isChecked) {
                                                if (!selectedIndices.contains(index)) selectedIndices.add(index)
                                            } else {
                                                selectedIndices.remove(index)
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
                                            color = colorScheme.onSurface,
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
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colorScheme.onSurfaceVariant,
                                            )
                                            if (alreadyInLibrary) {
                                                LibraryDrawerBadge("已在曲库", palette.accentSuccess)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Optional playlist creation — OFF by default (`DEC-3`)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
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
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                    if (alsoCreatePlaylist) {
                        OutlinedTextField(
                            value = newPlaylistName,
                            onValueChange = { newPlaylistName = it },
                            label = { Text("歌单名称") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            val selected = selectedIndices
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
                    if (isMultiPart) "作为合集导入 (${selected.size})" else "导入并播放",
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
