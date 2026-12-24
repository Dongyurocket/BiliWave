package com.biliwave.android.ui.screens

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.LibraryCollectionGrouper
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.LibraryDisplayEntry
import com.biliwave.android.core.LibraryFilterTab
import com.biliwave.android.core.ResolveInputOutcome
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.ShareUrlExtractor
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.LibrarySortOrder
import com.biliwave.android.ui.MainTab
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.BiliWaveBatchAction
import com.biliwave.android.ui.components.BiliWaveBatchBar
import com.biliwave.android.ui.components.BiliWaveCircleIconButton
import com.biliwave.android.ui.components.BiliWaveDestructiveButton
import com.biliwave.android.ui.components.BiliWaveDialog
import com.biliwave.android.ui.components.BiliWaveEmptyState
import com.biliwave.android.ui.components.BiliWaveFilterChip
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePlayPillButton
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
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.SwipeAction
import com.biliwave.android.ui.components.TrimEditorDialog
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Pure rotation-safety decision helper for [ImportMusicBottomSheet] / [ImportBilibiliDialog] (`AU-17`):
 * resets selection & custom album title ONLY when a brand-new resolve session completes
 * (`resolveSessionId != lastAppliedSessionId`), preserving user edits across configuration changes.
 */
internal fun shouldResetImportDialogState(
    resolveSessionId: Long,
    lastAppliedSessionId: Long,
    hasCandidates: Boolean,
): Boolean = hasCandidates && resolveSessionId != lastAppliedSessionId

/**
 * Pure clipboard Bilibili input detector backed by [ShareUrlExtractor.extractInputForResolve]:
 * returns a single video / short link / collection URL, or a clean multi-line batch string
 * when `>= 2` distinct Bilibili entries are present.
 */
internal fun detectClipboardBiliUrl(clipboardText: String?): String? =
    ShareUrlExtractor.extractInputForResolve(clipboardText)

/** Banner headline for the clipboard quick-resolve bar (`S4` / Decision A-02). */
internal fun clipboardBannerLabel(detectedInput: String?): String = when {
    ShareUrlExtractor.isMultiLineBatchInput(detectedInput) -> "检测到多条 B 站链接"
    ShareUrlExtractor.isCollectionUrl(detectedInput) -> "检测到 B 站合集/收藏夹链接"
    else -> "检测到剪贴板 B 站链接"
}

/** Single-line banner subtitle; multi-line batch input collapses to `共 N 条 · <first>`. */
internal fun clipboardBannerPreview(detectedInput: String?): String {
    if (detectedInput.isNullOrBlank()) return ""
    val tokens = ShareUrlExtractor.extractBatchTokens(detectedInput)
    return if (tokens.size >= 2) {
        "共 ${tokens.size} 条 · ${tokens.first()}"
    } else {
        detectedInput.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    }
}

/** Preview mode of [ImportMusicBottomSheet] after a resolve completes (`S4` §4.3 part 3). */
internal enum class ImportPreviewMode {
    /** Single video (optionally belonging to an unswitched `ugc_season`). */
    SINGLE,

    /** Same-BV multi-P video (no `collectionKind`). */
    MULTI_PART,

    /** User switched a single video into its parent `ugc_season` preview. */
    SEASON_SWITCHED,

    /** Direct cross-BV collection / favlist / series URL (`season` / `fav` / `series`). */
    CROSS_BV_COLLECTION,

    /** Multi-line batch input (`collectionKind == "batch"`). */
    BATCH,
}

/** Pure preview-mode detector; tolerates legacy `resolvedCandidates` without an outcome. */
internal fun resolveImportPreviewMode(
    outcome: ResolveInputOutcome?,
    previewUseSeason: Boolean,
    candidateCount: Int,
): ImportPreviewMode = when {
    outcome?.isBatchInput == true -> ImportPreviewMode.BATCH
    outcome?.isCrossBvidCollection == true -> ImportPreviewMode.CROSS_BV_COLLECTION
    previewUseSeason && outcome?.season != null -> ImportPreviewMode.SEASON_SWITCHED
    candidateCount > 1 -> ImportPreviewMode.MULTI_PART
    else -> ImportPreviewMode.SINGLE
}

/** Collection-style modes group the selection into one library collection by default. */
internal val ImportPreviewMode.isCollectionLike: Boolean
    get() = this == ImportPreviewMode.MULTI_PART ||
        this == ImportPreviewMode.SEASON_SWITCHED ||
        this == ImportPreviewMode.CROSS_BV_COLLECTION

/** Explanatory hint shown above the preview list; `null` when no hint is needed. */
internal fun importPreviewHint(mode: ImportPreviewMode, count: Int): String? = when (mode) {
    ImportPreviewMode.MULTI_PART -> "检测到 $count 个分 P，将作为 1 个合集加入曲库"
    ImportPreviewMode.CROSS_BV_COLLECTION ->
        "已解析整套 B 站合集/收藏夹/系列（共 $count 首），将收拢为 1 个曲库合集"
    ImportPreviewMode.BATCH -> "已批量解析 $count 首曲目；填名称可收拢为合集，留空则按单曲入库"
    ImportPreviewMode.SEASON_SWITCHED, ImportPreviewMode.SINGLE -> null
}

/** Row prefix: `P<page> · ` for multi-P, `<n>. ` for collection / batch lists, empty for single. */
internal fun importPreviewRowPrefix(mode: ImportPreviewMode, index: Int, page: Int): String = when (mode) {
    ImportPreviewMode.MULTI_PART -> "P${page.coerceAtLeast(1)} · "
    ImportPreviewMode.SEASON_SWITCHED,
    ImportPreviewMode.CROSS_BV_COLLECTION,
    ImportPreviewMode.BATCH,
    -> "${index + 1}. "
    ImportPreviewMode.SINGLE -> ""
}

/** Default collection name per mode (batch stays empty so tracks import as singles unless named). */
internal fun defaultImportCollectionName(
    mode: ImportPreviewMode,
    outcome: ResolveInputOutcome?,
    candidates: List<ResolvedBiliCandidate>,
): String {
    val fallback = candidates.firstOrNull { it.album.isNotBlank() }?.album
        ?: candidates.firstOrNull()?.title.orEmpty()
    return when (mode) {
        ImportPreviewMode.BATCH -> ""
        ImportPreviewMode.SEASON_SWITCHED -> outcome?.season?.title?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
        ImportPreviewMode.CROSS_BV_COLLECTION -> outcome?.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: candidates.firstNotNullOfOrNull { it.collectionTitle?.trim()?.takeIf { t -> t.isNotEmpty() } }
            ?: fallback
        ImportPreviewMode.MULTI_PART -> outcome?.title?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
        ImportPreviewMode.SINGLE -> fallback
    }
}

/** Multi-P imports require a non-blank collection name (`S4`: 名称必填). */
internal fun isImportCollectionNameRequired(mode: ImportPreviewMode): Boolean =
    mode == ImportPreviewMode.MULTI_PART

/** Value forwarded as `customAlbumTitle` to `importResolvedCandidates`; `null` for single videos. */
internal fun importCollectionNameArg(mode: ImportPreviewMode, name: String): String? =
    if (mode == ImportPreviewMode.SINGLE) null else name.trim().ifBlank { null }

/** Sheet headline per preview mode. */
internal fun importSheetTitle(mode: ImportPreviewMode): String = when (mode) {
    ImportPreviewMode.MULTI_PART -> "导入多 P 合集"
    ImportPreviewMode.SEASON_SWITCHED, ImportPreviewMode.CROSS_BV_COLLECTION -> "导入 B 站合集"
    ImportPreviewMode.BATCH -> "批量导入"
    ImportPreviewMode.SINGLE -> "导入音乐"
}

/** Primary import button label. */
internal fun importPrimaryButtonText(
    mode: ImportPreviewMode,
    autoPlay: Boolean,
    selectedCount: Int,
    collectionName: String,
): String {
    val groups = mode.isCollectionLike || (mode == ImportPreviewMode.BATCH && collectionName.isNotBlank())
    return when {
        groups && autoPlay -> "导入合集并播放 ($selectedCount)"
        groups -> "作为合集导入 ($selectedCount)"
        mode == ImportPreviewMode.BATCH && autoPlay -> "导入并播放 ($selectedCount)"
        mode == ImportPreviewMode.BATCH -> "逐首导入 ($selectedCount)"
        autoPlay -> "导入并播放"
        else -> "导入曲库"
    }
}

/** `ugc_season` switch-card text (Decision A-02, default unswitched). */
internal fun seasonSwitchCardText(seasonTitle: String, count: Int, switched: Boolean): String =
    if (switched) {
        "当前预览合集《$seasonTitle》（共 $count 首）"
    } else {
        "该视频属于合集《$seasonTitle》（共 $count 首）"
    }

/** `ugc_season` switch-card pill label. */
internal fun seasonSwitchPillLabel(switched: Boolean): String = if (switched) "仅当前视频" else "切换整套"

/** Pure visibility predicate for the dismissible clipboard quick-import banner. */
internal fun shouldShowClipboardBanner(
    detectedUrl: String?,
    dismissedUrl: String?,
    multiSelectMode: Boolean,
): Boolean = !multiSelectMode && !detectedUrl.isNullOrBlank() && detectedUrl != dismissedUrl

/**
 * Formats a single-track subtitle with resume progress placed FIRST so long artist names
 * never push or truncate the resume position off-screen.
 */
internal fun buildSingleTrackSubtitle(
    track: TrackItem,
    trackProgress: CollectionProgress?,
): String = buildString {
    if (trackProgress != null && !trackProgress.completed && trackProgress.lastPositionMs > 0L) {
        append("续播 ")
        append(formatMs(trackProgress.lastPositionMs))
        append(" · ")
    }
    append(track.artist)
    if (track.duration > 0L) {
        append(" · ")
        append(formatMs(track.duration * 1000L))
    }
    if (!track.quality.isNullOrBlank() && track.quality.contains("Hi-Res", ignoreCase = true)) {
        append(" · Hi-Res")
    }
}

/**
 * On-demand index lookup for locating the active or resumed episode inside a collection detail
 * sheet (`§6.1` — replaces per-frame `locateIndexMap` allocations in Composition).
 */
internal fun resolveCollectionLocateIndex(
    parts: List<TrackItem>,
    currentTrackId: String?,
    progress: CollectionProgress?,
): Int {
    if (parts.isEmpty()) return -1
    if (!currentTrackId.isNullOrBlank()) {
        val currentIdx = parts.indexOfFirst { it.id == currentTrackId }
        if (currentIdx >= 0) return currentIdx
    }
    val resumedId = progress?.lastTrackId
    if (!resumedId.isNullOrBlank()) {
        val resumedIdx = parts.indexOfFirst { it.id == resumedId }
        if (resumedIdx >= 0) return resumedIdx
    }
    return -1
}

internal data class CleanNamePreviewItem(
    val trackId: String,
    val oldTitle: String,
    val newTitle: String,
    val oldArtist: String,
    val newArtist: String,
)

/** Computes affected tracks and example diffs for the「智能洗歌名」preview dialog. */
internal fun computeCleanNamePreviews(tracks: List<TrackItem>): List<CleanNamePreviewItem> {
    return tracks.mapNotNull { track ->
        val (cleanTitle, cleanArtist) = BiliWaveViewModel.smartExtractMeta(track.title, track.artist)
        val titleChanged = cleanTitle.isNotBlank() && cleanTitle != track.title.trim()
        val artistChanged = cleanArtist.isNotBlank() && cleanArtist != track.artist.trim()
        if (!titleChanged && !artistChanged) {
            null
        } else {
            CleanNamePreviewItem(
                trackId = track.id,
                oldTitle = track.title,
                newTitle = if (titleChanged) cleanTitle else track.title,
                oldArtist = track.artist,
                newArtist = if (artistChanged) cleanArtist else track.artist,
            )
        }
    }
}

private fun readClipboardBiliUrl(context: Context): String? = runCatching {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return@runCatching null
    if (!clipboard.hasPrimaryClip()) return@runCatching null
    val desc = clipboard.primaryClipDescription
    if (desc != null &&
        !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) &&
        !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
    ) {
        return@runCatching null
    }
    val clip = clipboard.primaryClip ?: return@runCatching null
    if (clip.itemCount <= 0) return@runCatching null
    val text = clip.getItemAt(0)?.coerceToText(context)?.toString()
    detectClipboardBiliUrl(text)
}.getOrNull()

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
    collectionProgressFlow: StateFlow<Map<String, CollectionProgress>>? = null,
    pendingExpandCollectionKey: String? = null,
    onConsumePendingExpandCollectionKey: () -> Unit = {},
    isAudioPlaying: Boolean = isPlaying,
    activeCollectionKey: String? = null,
    onActiveCollectionKeyChange: ((String?) -> Unit)? = null,
    onQuickImportClipboardUrl: ((String) -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val swipeCoordinator = LocalSwipeRowCoordinator.current
    val haptics = rememberBiliWaveHaptics()
    val emptyProgressFlow = remember { MutableStateFlow<Map<String, CollectionProgress>>(emptyMap()) }
    val collectionProgressMap by (collectionProgressFlow ?: emptyProgressFlow).collectAsStateWithLifecycle()

    val trackCoverSizePx = with(density) { 48.dp.roundToPx().coerceAtLeast(1) }
    val sheetCoverSizePx = with(density) { 52.dp.roundToPx().coerceAtLeast(1) }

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
        val progress = collectionProgressMap[key] ?: return null
        return chapterNumbers[progress.lastTrackId]?.let { progress.copy(lastPage = it) } ?: progress
    }

    val displayEntries = remember(filteredEntries, members, showAllMatchedCollectionKeys, state.reversedCollectionKeys) {
        filteredEntries.map { entry ->
            if (entry !is LibraryDisplayEntry.Collection || entry.collection.key !in showAllMatchedCollectionKeys) {
                entry
            } else {
                val col = entry.collection
                val full = LibraryCollectionGrouper.sortCollectionTracks(
                    members[col.key] ?: col.tracks,
                    col.kind,
                    reversed = col.key in state.reversedCollectionKeys,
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
    fun resolveCollection(key: String): LibraryCollectionItem? {
        collectionByKey[key]?.let { return it }
        val groupTracks = members[key]?.takeIf { it.size >= 2 } ?: return null
        return LibraryCollectionGrouper.findCollectionForTrack(
            allTracks = state.tracks,
            track = groupTracks.first(),
            reversedCollectionKeys = state.reversedCollectionKeys,
        )
    }

    var searchBarExpanded by rememberSaveable { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showOrganizeMenu by remember { mutableStateOf(false) }
    var showCleanNamesConfirm by rememberSaveable { mutableStateOf(false) }

    // D-04 Option A: independent Collection Detail sheet state (controlled or internal).
    var internalActiveCollectionKey by rememberSaveable { mutableStateOf<String?>(null) }
    val openedCollectionKey = if (onActiveCollectionKeyChange != null) {
        activeCollectionKey
    } else {
        internalActiveCollectionKey
    }
    val setOpenedCollectionKey: (String?) -> Unit = { next ->
        if (onActiveCollectionKeyChange != null) {
            onActiveCollectionKeyChange(next)
        } else {
            internalActiveCollectionKey = next
        }
    }

    // Clipboard quick-import is intentionally read only when the user explicitly opens
    // ImportMusicBottomSheet (avoids triggering Android 12+ "pasted from your clipboard" toast on app launch).
    var detectedClipboardUrl by remember { mutableStateOf<String?>(null) }
    var dismissedClipboardUrl by rememberSaveable { mutableStateOf<String?>(null) }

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

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            swipeCoordinator.resetAll()
        }
    }
    LaunchedEffect(state.selectedTab) {
        if (state.selectedTab != MainTab.LIBRARY) {
            exitMultiSelect()
            if (openedCollectionKey != null) setOpenedCollectionKey(null)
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
            setOpenedCollectionKey(key)
            onConsumePendingExpandCollectionKey()
        }
    }
    LaunchedEffect(openedCollectionKey, state.tracks) {
        val key = openedCollectionKey ?: return@LaunchedEffect
        if (state.tracks.isNotEmpty() && resolveCollection(key) == null) {
            setOpenedCollectionKey(null)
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

    // Layered BackHandler priority: search/filter < collection detail < multi-select.
    BackHandler(
        enabled = state.selectedTab == MainTab.LIBRARY &&
            (searchBarExpanded || state.librarySearchQuery.isNotEmpty()),
    ) {
        onUpdateLibrarySearch("")
        searchBarExpanded = false
    }
    BackHandler(
        enabled = state.selectedTab == MainTab.LIBRARY && openedCollectionKey != null,
    ) {
        setOpenedCollectionKey(null)
    }
    BackHandler(
        enabled = state.selectedTab == MainTab.LIBRARY && multiSelectMode,
    ) {
        exitMultiSelect()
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

                // 3.0 2-step import: '+' directly opens unified ImportMusicBottomSheet (no DropdownMenu).
                IconButton(
                    onClick = {
                        haptics.crispClick()
                        onOpenImportDialog()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "导入音乐",
                        tint = palette.textPrimary,
                    )
                }

                Box {
                    IconButton(
                        onClick = { showOrganizeMenu = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "整理曲库",
                            tint = palette.textSecondary,
                        )
                    }
                    DropdownMenu(
                        expanded = showOrganizeMenu,
                        onDismissRequest = { showOrganizeMenu = false },
                    ) {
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
                                showCleanNamesConfirm = true
                            },
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem(
                            text = { Text("导入手机本地音频") },
                            leadingIcon = {
                                Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                showOrganizeMenu = false
                                localAudioPicker.launch(arrayOf("audio/*"))
                            },
                        )
                    }
                }
            }
        }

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
            val clipboardUrl = detectedClipboardUrl
            if (shouldShowClipboardBanner(clipboardUrl, dismissedClipboardUrl, multiSelectMode)) {
                ClipboardQuickImportBanner(
                    url = clipboardUrl!!,
                    onQuickImport = {
                        dismissedClipboardUrl = clipboardUrl
                        if (onQuickImportClipboardUrl != null) {
                            onQuickImportClipboardUrl(clipboardUrl)
                        } else {
                            onOpenImportDialog()
                        }
                    },
                    onDismiss = { dismissedClipboardUrl = clipboardUrl },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            BiliWaveEmptyState(
                icon = Icons.Rounded.LibraryMusic,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                title = "曲库还是空的",
                subtitle = "粘贴 B 站视频 / 多 P 合集链接，或导入手机本地音频开始聆听",
                primaryActionLabel = "导入 B 站链接",
                primaryActionIcon = Icons.Rounded.Link,
                onPrimaryAction = onOpenImportDialog,
                secondaryActionLabel = "本地音频",
                secondaryActionIcon = Icons.Rounded.AudioFile,
                onSecondaryAction = { localAudioPicker.launch(arrayOf("audio/*")) },
            )
        } else {
            val showClipboard = shouldShowClipboardBanner(
                detectedUrl = detectedClipboardUrl,
                dismissedUrl = dismissedClipboardUrl,
                multiSelectMode = multiSelectMode,
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Layer 1: Full-width single-row filter chips (32dp visual / 44dp touch target).
                item(key = "library_filter_row", contentType = "filter_row") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(
                            items = filterTabs,
                            key = { it.name },
                            contentType = { "filter_chip" },
                        ) { tab ->
                            BiliWaveFilterChip(
                                text = tab.labelZh,
                                selected = effectiveFilterTab == tab,
                                onClick = {
                                    haptics.microTick()
                                    onSelectFilterTab(tab)
                                },
                            )
                        }
                    }
                }

                // Layer 2: Play controls on left, explicit Sort pill on right (zero bare Surface(onClick)).
                item(key = "library_action_sort_row", contentType = "action_sort_row") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (visibleTracks.isNotEmpty() && !multiSelectMode) {
                                BiliWavePlayPillButton(
                                    text = "播放全部",
                                    onClick = {
                                        haptics.crispClick()
                                        onPlayAllVisible()
                                    },
                                )
                                BiliWaveCircleIconButton(
                                    icon = Icons.Rounded.Shuffle,
                                    contentDescription = "随机播放",
                                    onClick = {
                                        haptics.crispClick()
                                        onShuffleAllVisible()
                                    },
                                    sizeDp = 32,
                                )
                            }
                        }

                        Box {
                            CompactSortPill(
                                label = state.librarySortOrder.labelZh,
                                onClick = { showSortMenu = true },
                            )
                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false },
                            ) {
                                LibrarySortOrder.entries.forEach { order ->
                                    val selected = order == state.librarySortOrder
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = order.labelZh,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) palette.brandPrimary else palette.textPrimary,
                                            )
                                        },
                                        trailingIcon = if (selected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = palette.brandPrimary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            showSortMenu = false
                                            haptics.microTick()
                                            onSelectLibrarySortOrder(order)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // Dismissible 1-line clipboard Bilibili link quick-import strip.
                if (showClipboard) {
                    val url = detectedClipboardUrl!!
                    item(key = "library_clipboard_banner", contentType = "clipboard_banner") {
                        ClipboardQuickImportBanner(
                            url = url,
                            onQuickImport = {
                                dismissedClipboardUrl = url
                                if (onQuickImportClipboardUrl != null) {
                                    onQuickImportClipboardUrl(url)
                                } else {
                                    onOpenImportDialog()
                                }
                            },
                            onDismiss = { dismissedClipboardUrl = url },
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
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
                            state.librarySearchQuery.isNotBlank() -> "可尝试搜索合集名称、UP 主或 BV 号"
                            else -> ""
                        }
                        val canClearFilter = effectiveFilterTab != LibraryFilterTab.ALL ||
                            state.librarySearchQuery.isNotBlank()
                        BiliWaveEmptyState(
                            icon = Icons.Rounded.LibraryMusic,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 56.dp),
                            title = emptyTitle,
                            subtitle = emptySub,
                            secondaryActionLabel = if (canClearFilter) "清空筛选" else null,
                            onSecondaryAction = if (canClearFilter) {
                                {
                                    onUpdateLibrarySearch("")
                                    searchBarExpanded = false
                                    onSelectFilterTab(LibraryFilterTab.ALL)
                                }
                            } else {
                                null
                            },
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
                                    val trackProgress = collectionProgressMap["track:${track.id}"]
                                    val metaText = remember(track.artist, track.duration, track.quality, trackProgress) {
                                        buildSingleTrackSubtitle(track, trackProgress)
                                    }
                                    val resizedCover = remember(track.cover, trackCoverSizePx) {
                                        BiliImageHeaders.normalizeImageUrl(
                                            track.cover,
                                            trackCoverSizePx,
                                            trackCoverSizePx,
                                        )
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
                                            coverUrl = resizedCover,
                                            isPlayingCurrent = track.id == currentTrackId,
                                            isAudioPlaying = isAudioPlaying,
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
                                            // 3.0 role division: long-press directly enters multi-select & selects track.
                                            onLongClick = {
                                                selectedTrackIdList = listOf(track.id)
                                                multiSelectMode = true
                                            },
                                            onMoreClick = { drawerTrackId = track.id },
                                        )
                                    }
                                }
                            }

                            is LibraryDisplayEntry.Collection -> {
                                val col = entry.collection
                                val progress = progressFor(col.key)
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

                                item(
                                    key = "col_header_${col.key}",
                                    contentType = "collection_header",
                                ) {
                                    CollectionHeaderCard(
                                        collection = col,
                                        progress = progress,
                                        isActiveDetail = openedCollectionKey == col.key,
                                        isPlayingInside = isPlayingInCollection && isAudioPlaying,
                                        selectionMode = multiSelectMode,
                                        selectionState = selectionState,
                                        onToggleSelectCollection = {
                                            selectedTrackIdList = if (selectionState == ToggleableState.On) {
                                                selectedTrackIdList.filterNot { it in allColTrackIds }
                                            } else {
                                                (selectedTrackIdList + allColTrackIds).distinct()
                                            }
                                        },
                                        onOpenDetail = { setOpenedCollectionKey(col.key) },
                                        onQuickResume = {
                                            haptics.crispClick()
                                            if (isPlayingInCollection) onTogglePlayPause()
                                            else onPlayCollection(col, true, null)
                                        },
                                        onLongPressSelect = {
                                            selectedTrackIdList = allColTrackIds.toList()
                                            multiSelectMode = true
                                        },
                                    )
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

    // --- Independent Full-Height Collection Detail ModalBottomSheet (D-04 = Option A) ---
    openedCollectionKey?.let { resolveCollection(it) }?.let { activeCol ->
        val colProgress = progressFor(activeCol.key)
        val isReversed = activeCol.key in state.reversedCollectionKeys
        val isPlayingInCollection = trackById[currentTrackId]?.let {
            LibraryCollectionGrouper.groupKeyForTrack(it) == activeCol.key
        } == true
        val forceShowAll = activeCol.key in showAllMatchedCollectionKeys

        CollectionDetailBottomSheet(
            collection = activeCol,
            progress = colProgress,
            chapterNumbers = chapterNumbers,
            cachedTrackKeys = state.cachedTrackKeys,
            currentTrackId = currentTrackId,
            isPlayingInside = isPlayingInCollection && isAudioPlaying,
            isPlayingInCollection = isPlayingInCollection,
            isAudioPlaying = isAudioPlaying,
            isReversed = isReversed,
            showingMatchedOnly = activeCol.showingMatchedOnly && !forceShowAll,
            onDismiss = { setOpenedCollectionKey(null) },
            onTogglePlayPause = onTogglePlayPause,
            onPlayCollection = onPlayCollection,
            onToggleReverse = { onToggleCollectionReverseOrder(activeCol.key) },
            onSyncParts = { onSyncCollectionParts(activeCol) },
            onShowAllParts = {
                showAllMatchedCollectionKeys = showAllMatchedCollectionKeys + activeCol.key
            },
            onOpenCollectionMenu = { drawerCollectionKey = activeCol.key },
            onPlayNext = onPlayNext,
            onRequestDeleteTrack = { trackPendingDeleteId = it.id },
            onOpenTrackMenu = { drawerTrackId = it.id },
            onLongPressTrackMultiSelect = { part ->
                setOpenedCollectionKey(null)
                selectedTrackIdList = listOf(part.id)
                multiSelectMode = true
            },
            onSwipeActive = onSwipeActive,
        )
    }

    // --- Dialogs & Bottom Sheets (resolved from rememberSaveable IDs for AU-17 rotation safety) ---

    if (showCleanNamesConfirm) {
        val previews = remember(state.tracks) { computeCleanNamePreviews(state.tracks) }
        CleanTrackNamesConfirmDialog(
            totalTrackCount = state.tracks.size,
            previews = previews,
            onDismiss = { showCleanNamesConfirm = false },
            onConfirm = {
                showCleanNamesConfirm = false
                onCleanNames()
            },
        )
    }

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

    collectionPendingAddPlaylistKey?.let { resolveCollection(it) }?.let { targetCol ->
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

    collectionPendingRenameKey?.let { resolveCollection(it) }?.let { targetCol ->
        CollectionRenameDialog(
            currentTitle = targetCol.title,
            onDismiss = { collectionPendingRenameKey = null },
            onSave = { newName ->
                onRenameCollection(targetCol, newName)
                collectionPendingRenameKey = null
            },
        )
    }

    collectionPendingDeleteKey?.let { resolveCollection(it) }?.let { targetCol ->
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
                BiliWaveDestructiveButton(
                    text = "确认删除",
                    onClick = {
                        onDeleteCollection(targetCol)
                        if (openedCollectionKey == targetCol.key) setOpenedCollectionKey(null)
                        collectionPendingDeleteKey = null
                    },
                )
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
                BiliWaveDestructiveButton(
                    text = "确认删除",
                    onClick = {
                        onDeleteTrack(pending)
                        trackPendingDeleteId = null
                    },
                )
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
                BiliWaveDestructiveButton(
                    text = "确认删除",
                    onClick = {
                        val targets = selectedTracks
                        showBatchDeleteConfirm = false
                        onDeleteTracks(targets)
                        exitMultiSelect()
                    },
                )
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
    drawerCollectionKey?.let { resolveCollection(it) }?.let { targetCol ->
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
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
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
        val resizedTargetCover = remember(target.cover, sheetCoverSizePx) {
            BiliImageHeaders.normalizeImageUrl(target.cover, sheetCoverSizePx, sheetCoverSizePx)
        }
        BiliWaveModalSheet(
            onDismissRequest = { drawerTrackId = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = resizedTargetCover,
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
                    setOpenedCollectionKey(null)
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

/** 44dp touch-target / 32dp visual Sort pill using Modifier.clickable (zero bare Surface(onClick)). */
@Composable
private fun CompactSortPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    Box(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(pillShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(pillShape)
                .background(palette.surfaceRecessed)
                .border(0.75.dp, palette.borderHairline, pillShape)
                .padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SwapVert,
                contentDescription = "切换排序",
                tint = palette.textSecondary,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 44dp touch-target / 32dp visual pill button for inline toolbars (zero bare Surface(onClick)). */
@Composable
private fun CompactToolbarPill(
    text: String,
    icon: ImageVector,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlightContainerColor: Color = BiliWaveTheme.colors.infoSoftContainer,
    highlightContentColor: Color = BiliWaveTheme.colors.onInfoSoft,
) {
    val palette = BiliWaveTheme.colors
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    val bg = if (highlighted) highlightContainerColor else palette.surfaceRecessed
    val fg = if (highlighted) highlightContentColor else palette.textSecondary
    Box(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(pillShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(pillShape)
                .background(bg)
                .border(
                    width = 0.75.dp,
                    color = if (highlighted) fg.copy(alpha = 0.25f) else palette.borderHairline,
                    shape = pillShape,
                )
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

/** Lightweight 1-row dismissible clipboard detection strip at the top of LibraryScreen. */
@Composable
private fun ClipboardQuickImportBanner(
    url: String,
    onQuickImport: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    SoftCardContainer(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = BiliWaveRadius.Md,
        highlighted = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Link,
                contentDescription = null,
                tint = palette.brandPrimary,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "检测到剪贴板 B 站链接",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                    .clip(pillShape)
                    .clickable(role = Role.Button, onClick = onQuickImport),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(pillShape)
                        .background(palette.brandSoftContainer)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "一键导入",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.onBrandSoft,
                        maxLines = 1,
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭剪贴板提示",
                    tint = palette.textMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Independent full-height Collection Detail ModalBottomSheet (`D-04 = Option A`).
 * Keeps the main library clean while offering full playback resume, 44dp sort toggle,
 * on-demand locate (`indexOfFirst`), in-collection search, and missing-parts sync.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CollectionDetailBottomSheet(
    collection: LibraryCollectionItem,
    progress: CollectionProgress?,
    chapterNumbers: Map<String, Int>,
    cachedTrackKeys: Set<String>,
    currentTrackId: String?,
    isPlayingInside: Boolean,
    isPlayingInCollection: Boolean,
    isAudioPlaying: Boolean,
    isReversed: Boolean,
    showingMatchedOnly: Boolean,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPlayCollection: (LibraryCollectionItem, Boolean, TrackItem?) -> Unit,
    onToggleReverse: () -> Unit,
    onSyncParts: () -> Unit,
    onShowAllParts: () -> Unit,
    onOpenCollectionMenu: () -> Unit,
    onPlayNext: (TrackItem) -> Unit,
    onRequestDeleteTrack: (TrackItem) -> Unit,
    onOpenTrackMenu: (TrackItem) -> Unit,
    onLongPressTrackMultiSelect: (TrackItem) -> Unit,
    onSwipeActive: (String, Boolean) -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
    val detailScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val detailListState = rememberLazyListState()
    val swipeCoordinator = LocalSwipeRowCoordinator.current

    var partSearchActive by rememberSaveable(collection.key) { mutableStateOf(false) }
    var partSearchQuery by rememberSaveable(collection.key) { mutableStateOf("") }

    val visibleParts = remember(collection, chapterNumbers, partSearchActive, partSearchQuery) {
        resolveVisiblePartsForCollection(
            collection = collection,
            chapterNumbers = chapterNumbers,
            partQuery = if (partSearchActive) partSearchQuery else "",
        )
    }

    LaunchedEffect(detailListState.isScrollInProgress) {
        if (detailListState.isScrollInProgress) {
            swipeCoordinator.resetAll()
        }
    }

    val currentPartInCol = remember(collection.tracks, currentTrackId) {
        currentTrackId?.let { id -> collection.tracks.firstOrNull { it.id == id } }
    }
    val canLocate = remember(visibleParts, currentTrackId, progress) {
        resolveCollectionLocateIndex(visibleParts, currentTrackId, progress) >= 0
    }

    val playingPage = currentPartInCol?.let { chapterNumbers[it.id] ?: it.page }
    val firstTrack = collection.tracks.firstOrNull()
    val firstNumber = chapterNumbers[firstTrack?.id] ?: firstTrack?.page ?: 1
    val primaryPlayLabel = formatCollectionPrimaryPlayLabel(
        kind = collection.kind,
        isPlayingInside = isPlayingInside,
        playingPage = playingPage,
        progress = progress,
        firstNumber = firstNumber,
        isReversed = isReversed,
    )

    BiliWaveModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = BiliWaveSpacing.SheetHorizontal),
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LayeredCollectionArtwork(
                    coverUrl = collection.cover,
                    count = collection.totalCountInLibrary,
                    contentDescription = collection.title,
                    coverSizeDp = 60,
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
                            color = palette.textPrimary,
                            maxLines = 2,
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
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BiliWaveCircleIconButton(
                    icon = Icons.Rounded.MoreHoriz,
                    contentDescription = "合集管理",
                    onClick = onOpenCollectionMenu,
                    sizeDp = 36,
                )
            }

            // Primary Resume / Play / Pause button (unified play/pause state).
            BiliWavePrimaryButton(
                text = primaryPlayLabel,
                leadingIcon = if (isPlayingInside) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                onClick = {
                    haptics.crispClick()
                    if (isPlayingInCollection) {
                        onTogglePlayPause()
                    } else {
                        onPlayCollection(collection, true, null)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Secondary compact controls: 44dp reverse toggle, locate current, part search, sync parts.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CompactToolbarPill(
                        text = if (isReversed) "倒序" else "正序",
                        icon = Icons.Rounded.SwapVert,
                        highlighted = isReversed,
                        onClick = {
                            haptics.microTick()
                            onToggleReverse()
                        },
                    )
                    if (collection.kind == LibraryCollectionKind.MULTI_PART && collection.bvid.isNotBlank()) {
                        CompactToolbarPill(
                            text = "补齐分 P",
                            icon = Icons.Rounded.Refresh,
                            highlighted = false,
                            onClick = {
                                haptics.crispClick()
                                onSyncParts()
                            },
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (canLocate) {
                        BiliWaveCircleIconButton(
                            icon = Icons.Rounded.MyLocation,
                            contentDescription = "定位当前集",
                            onClick = {
                                // On-demand indexOfFirst (no locateIndexMap allocation in Composition).
                                val targetIdx = resolveCollectionLocateIndex(
                                    parts = visibleParts,
                                    currentTrackId = currentTrackId,
                                    progress = progress,
                                )
                                if (targetIdx >= 0) {
                                    haptics.microTick()
                                    detailScope.launch {
                                        detailListState.animateScrollToItem(targetIdx)
                                    }
                                }
                            },
                            tint = palette.accentInfo,
                            sizeDp = 34,
                        )
                    }
                    BiliWaveCircleIconButton(
                        icon = Icons.Rounded.Search,
                        contentDescription = when (collection.kind) {
                            LibraryCollectionKind.CUSTOM -> "搜索合集曲目"
                            LibraryCollectionKind.CHAPTERS -> "搜索合集章节"
                            LibraryCollectionKind.MULTI_PART -> "搜索合集分 P"
                        },
                        onClick = {
                            if (partSearchActive) {
                                partSearchActive = false
                                partSearchQuery = ""
                            } else {
                                partSearchActive = true
                            }
                        },
                        tint = if (partSearchActive) palette.brandPrimary else palette.textSecondary,
                        sizeDp = 34,
                    )
                }
            }

            AnimatedVisibility(visible = partSearchActive) {
                BiliWaveSearchBar(
                    value = partSearchQuery,
                    onValueChange = { partSearchQuery = it },
                    placeholder = "在「${collection.title}」内搜索集数或标题",
                    onClear = {
                        if (partSearchQuery.isNotEmpty()) {
                            partSearchQuery = ""
                        } else {
                            partSearchActive = false
                        }
                    },
                    modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
                )
            }

            if (showingMatchedOnly) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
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
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 6.dp),
                color = palette.borderSubtle,
            )

            LazyColumn(
                state = detailListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (visibleParts.isEmpty()) {
                    item(key = "detail_empty_parts_${collection.key}", contentType = "empty_parts") {
                        BiliWaveEmptyState(
                            icon = Icons.Rounded.Search,
                            title = if (collection.kind == LibraryCollectionKind.CUSTOM) "未找到匹配曲目" else "未找到匹配分 P",
                            subtitle = if (collection.kind == LibraryCollectionKind.CUSTOM) {
                                "可尝试输入序号（如 第 2 首、2）或关键词"
                            } else {
                                "可尝试输入集数（如 P2）或关键词"
                            },
                            secondaryActionLabel = if (partSearchQuery.isNotBlank()) "清空筛选" else null,
                            onSecondaryAction = if (partSearchQuery.isNotBlank()) {
                                { partSearchQuery = "" }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 40.dp),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = visibleParts,
                        key = { _, part -> "detail_part_${collection.key}_${part.id}" },
                        contentType = { _, _ -> "collection_part" },
                    ) { listIndex, part ->
                        val isCached = BiliWaveViewModel.isTrackCachedForUi(part, cachedTrackKeys)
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
                            rowKey = "detail_part_${collection.key}_${part.id}",
                            enabled = true,
                            onSwipeActive = onSwipeActive,
                            onPlayNext = { onPlayNext(part) },
                            onRequestDelete = { onRequestDeleteTrack(part) },
                        ) {
                            CollectionPartRow(
                                part = part,
                                displayIndex = chapterNumbers[part.id] ?: if (part.page > 0) part.page else listIndex + 1,
                                kind = collection.kind,
                                isPlayingCurrent = part.id == currentTrackId,
                                isAudioPlaying = isAudioPlaying,
                                isCached = isCached,
                                resumeFraction = partProgressFraction,
                                resumePositionMs = if (partProgressFraction != null) progress?.lastPositionMs else null,
                                selectionMode = false,
                                selected = false,
                                onToggleSelect = {},
                                onPlay = { onPlayCollection(collection, false, part) },
                                onLongPress = { onLongPressTrackMultiSelect(part) },
                                onMore = { onOpenTrackMenu(part) },
                            )
                        }
                    }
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
    val compactQ = q.replace(" ", "")
    return base.filter { part ->
        val number = chapterNumbers[part.id] ?: part.page
        part.title.contains(q, ignoreCase = true) ||
            "p$number".contains(q, ignoreCase = true) ||
            (collection.kind == LibraryCollectionKind.CUSTOM && "第${number}首".contains(compactQ, ignoreCase = true)) ||
            number.toString() == q
    }
}

/**
 * Formats a collection item ordinal (`A-03`):
 * - [LibraryCollectionKind.CUSTOM] (cross-BV subscribed season / fav / series / batch): `"第 N 首"`
 * - [LibraryCollectionKind.MULTI_PART] / [LibraryCollectionKind.CHAPTERS]: `"PN"`
 */
internal fun formatCollectionOrdinal(
    kind: LibraryCollectionKind,
    number: Int,
): String {
    val safeNumber = number.coerceAtLeast(1)
    return when (kind) {
        LibraryCollectionKind.CUSTOM -> "第 $safeNumber 首"
        LibraryCollectionKind.MULTI_PART,
        LibraryCollectionKind.CHAPTERS,
        -> "P$safeNumber"
    }
}

/**
 * Formats the resume action label (`A-03`):
 * - [LibraryCollectionKind.CUSTOM]: `"续播 第 N 首"` or `"续播 第 N 首 · mm:ss"`
 * - [LibraryCollectionKind.MULTI_PART] / [LibraryCollectionKind.CHAPTERS]: `"续播 PN"` or `"续播 PN · mm:ss"`
 */
internal fun formatCollectionResumeLabel(
    kind: LibraryCollectionKind,
    lastPage: Int,
    positionText: String = "",
): String {
    val ordinal = formatCollectionOrdinal(kind, lastPage)
    val cleanPosition = positionText.trim()
    return if (cleanPosition.isNotEmpty()) {
        "续播 $ordinal · $cleanPosition"
    } else {
        "续播 $ordinal"
    }
}

/**
 * Formats the resume prefix inside [buildCollectionSubtitle] (`A-03`):
 * - [LibraryCollectionKind.CUSTOM]: `"上次 第 N 首 mm:ss · "`
 * - [LibraryCollectionKind.MULTI_PART] / [LibraryCollectionKind.CHAPTERS]: `"上次 PN mm:ss · "`
 */
internal fun formatCollectionSubtitleResumePrefix(
    kind: LibraryCollectionKind,
    lastPage: Int,
    positionText: String,
): String {
    val ordinal = formatCollectionOrdinal(kind, lastPage)
    val cleanPosition = positionText.trim()
    return if (cleanPosition.isNotEmpty()) {
        "上次 $ordinal $cleanPosition · "
    } else {
        "上次 $ordinal · "
    }
}

/** Formats the primary play/pause/resume button label inside [CollectionDetailBottomSheet]. */
internal fun formatCollectionPrimaryPlayLabel(
    kind: LibraryCollectionKind,
    isPlayingInside: Boolean,
    playingPage: Int?,
    progress: CollectionProgress?,
    firstNumber: Int,
    isReversed: Boolean,
): String = when {
    isPlayingInside -> {
        if (playingPage != null && playingPage > 0) {
            "暂停播放 · ${formatCollectionOrdinal(kind, playingPage)}"
        } else {
            "暂停播放"
        }
    }
    progress != null && !progress.completed && progress.lastPage > 0 -> {
        val positionText = if (progress.lastPositionMs > 0L) formatMs(progress.lastPositionMs) else ""
        formatCollectionResumeLabel(kind, progress.lastPage, positionText)
    }
    else -> {
        val number = firstNumber.coerceAtLeast(1)
        when (kind) {
            LibraryCollectionKind.CUSTOM -> {
                if (isReversed) "从第 $number 首倒序播放" else "从第 $number 首顺序播放"
            }
            LibraryCollectionKind.MULTI_PART,
            LibraryCollectionKind.CHAPTERS,
            -> {
                if (isReversed) "从 P$number 倒序播放" else "从 P$number 顺序播放"
            }
        }
    }
}

/**
 * Formats the compact leading badge inside [CollectionPartRow]'s fixed `44.dp` box (`A-03`) so
 * labels never clip even for 3-digit collections:
 * - [LibraryCollectionKind.CUSTOM]: zero-padded track index (`"01"`, `"02"`, ..., `"100"`),
 *   preferring positive [page] and falling back to 0-based [index] + 1.
 * - [LibraryCollectionKind.CHAPTERS]: zero-padded chapter index (`"01"`, `"02"`).
 * - [LibraryCollectionKind.MULTI_PART]: preserves `"P01"`, `"P02"` multi-part badge.
 */
internal fun formatCollectionItemBadge(
    kind: LibraryCollectionKind,
    page: Int,
    index: Int,
): String = when (kind) {
    LibraryCollectionKind.CHAPTERS -> {
        val number = if (index >= 0) index + 1 else page.coerceAtLeast(1)
        String.format(Locale.US, "%02d", number)
    }
    LibraryCollectionKind.CUSTOM -> {
        val number = if (page > 0) page else (index + 1).coerceAtLeast(1)
        String.format(Locale.US, "%02d", number)
    }
    LibraryCollectionKind.MULTI_PART -> {
        String.format(Locale.US, "P%02d", page.coerceAtLeast(1))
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

internal fun buildCollectionSubtitle(
    collection: LibraryCollectionItem,
    progress: CollectionProgress?,
): String = buildString {
    val resume = progress?.takeIf { !it.completed && it.lastPage > 0 }
    if (resume != null) {
        append(
            formatCollectionSubtitleResumePrefix(
                kind = collection.kind,
                lastPage = resume.lastPage,
                positionText = formatMs(resume.lastPositionMs),
            ),
        )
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

/**
 * Neutral paper-stack collection cover artwork (`§2.4`):
 * replaces the old jarring blue top strip with layered neutral surfaces and semantic badge colors.
 */
@Composable
private fun LayeredCollectionArtwork(
    coverUrl: String,
    count: Int,
    contentDescription: String,
    coverSizeDp: Int = 52,
) {
    val palette = BiliWaveTheme.colors
    val sizePx = with(LocalDensity.current) { coverSizeDp.dp.roundToPx().coerceAtLeast(1) }
    val resizedUrl = remember(coverUrl, sizePx) {
        BiliImageHeaders.normalizeImageUrl(coverUrl, sizePx, sizePx)
    }
    val stackShape = RoundedCornerShape(topStart = BiliWaveRadius.Xxs, topEnd = BiliWaveRadius.Xxs)

    Box(
        modifier = Modifier.size(width = coverSizeDp.dp, height = (coverSizeDp + 7).dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // Backmost neutral paper layer
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(0.72f)
                .height(4.dp)
                .clip(stackShape)
                .background(palette.surfaceRecessed)
                .border(0.5.dp, palette.borderHairline, stackShape),
        )
        // Middle neutral paper layer
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 3.dp)
                .fillMaxWidth(0.86f)
                .height(5.dp)
                .clip(stackShape)
                .background(palette.surfaceElevated)
                .border(0.5.dp, palette.borderHairline, stackShape),
        )
        // Foreground cover with WebP downsampling & semantic count badge
        Box(modifier = Modifier.size(coverSizeDp.dp)) {
            ArtworkThumb(
                coverUrl = resizedUrl,
                sizeDp = coverSizeDp,
                cornerRadiusDp = 12,
                contentDescription = contentDescription,
                modifier = Modifier.border(
                    width = 0.5.dp,
                    color = palette.borderHairline,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                ),
            )
            Surface(
                shape = RoundedCornerShape(topStart = BiliWaveRadius.Xs, bottomEnd = BiliWaveRadius.Sm),
                color = palette.scrimStrong,
                modifier = Modifier.align(Alignment.BottomEnd),
            ) {
                Text(
                    text = "${count}集",
                    style = BiliWaveTextStyles.numericLabelSmall,
                    color = palette.onBrandPrimaryFill,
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
    isActiveDetail: Boolean,
    isPlayingInside: Boolean,
    selectionMode: Boolean,
    selectionState: ToggleableState,
    onToggleSelectCollection: () -> Unit,
    onOpenDetail: () -> Unit,
    onQuickResume: () -> Unit,
    onLongPressSelect: () -> Unit,
) {
    val palette = BiliWaveTheme.colors

    SoftCardContainer(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        cornerRadius = BiliWaveRadius.Md,
        highlighted = isPlayingInside || isActiveDetail,
        onClick = {
            if (selectionMode) onToggleSelectCollection() else onOpenDetail()
        },
        onLongClick = if (selectionMode) null else onLongPressSelect,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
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
                    sizeDp = 36,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "查看合集详情",
                    tint = palette.textMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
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
    isAudioPlaying: Boolean,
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
    val haptics = rememberBiliWaveHaptics()
    val highlight = isPlayingCurrent || (selectionMode && selected)
    val badgeText = formatCollectionItemBadge(
        kind = kind,
        page = part.page,
        index = (displayIndex - 1).coerceAtLeast(0),
    )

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
                        haptics.heavyConfirm()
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
                        .width(44.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Xs))
                        .background(
                            if (isPlayingCurrent) palette.brandPrimaryFill else palette.surfaceRecessed,
                        )
                        .padding(vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeText,
                        style = BiliWaveTextStyles.numericLabelSmall,
                        color = if (isPlayingCurrent) palette.onBrandPrimaryFill else palette.textSecondary,
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = part.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (isPlayingCurrent) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isPlayingCurrent) palette.onBrandSoft else palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isPlayingCurrent) {
                            Surface(
                                shape = RoundedCornerShape(BiliWaveRadius.Full),
                                color = palette.brandPrimaryFill,
                            ) {
                                Text(
                                    text = if (isAudioPlaying) "在播" else "已暂停",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.onBrandPrimaryFill,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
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
                                append("续播 ")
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
                            contentDescription = if (kind == LibraryCollectionKind.CUSTOM) "曲目更多操作" else "分 P 更多操作",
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
            "下一首播放",
            Icons.AutoMirrored.Rounded.PlaylistPlay,
            palette.accentInfo,
            onTrigger = onPlayNext,
        ),
        endToStart = SwipeAction(
            "删除",
            Icons.Rounded.DeleteOutline,
            palette.errorFill,
            destructive = true,
            onTrigger = onRequestDelete,
        ),
    ) {
        content()
    }
}

@Composable
private fun CleanTrackNamesConfirmDialog(
    totalTrackCount: Int,
    previews: List<CleanNamePreviewItem>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("智能洗歌名") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (previews.isEmpty()) {
                    Text(
                        text = "当前曲库中的 $totalTrackCount 首曲目标题已经很规整，无需清洗。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                } else {
                    Text(
                        text = "预计整理 ${previews.size} 首曲目（共 $totalTrackCount 首），移除多余【】/[]标签并提取规范歌名与歌手：",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        previews.take(5).forEach { item ->
                            Surface(
                                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                color = palette.surfaceRecessed,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = item.oldTitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "→ ${item.newTitle}" + if (item.newArtist != item.oldArtist) {
                                            " · ${item.newArtist}"
                                        } else {
                                            ""
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (previews.size > 5) {
                            Text(
                                text = "以及其余 ${previews.size - 5} 首曲目",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (previews.isEmpty()) {
                BiliWaveSecondaryButton(
                    text = "知道了",
                    onClick = onDismiss,
                )
            } else {
                BiliWavePrimaryButton(
                    text = "确认整理 (${previews.size})",
                    onClick = onConfirm,
                )
            }
        },
        dismissButton = if (previews.isNotEmpty()) {
            {
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
            }
        } else {
            null
        },
    )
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
            BiliWavePrimaryButton(
                text = "保存",
                onClick = { onSave(nameInput.trim()) },
                enabled = nameInput.isNotBlank(),
            )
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
            BiliWavePrimaryButton(
                text = "保存",
                onClick = { onSave(titleInput.trim(), artistInput.trim()) },
                enabled = titleInput.isNotBlank(),
            )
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
 * Unified 2-step clipboard-aware import sheet (`BiliWave 3.0` §3.2 / `U-03`).
 *
 * Replaces the old cramped centered dialog with a scrollable [BiliWaveModalSheet] supporting
 * `navigationBarsPadding() + imePadding()`, automatic clipboard Bilibili URL detection,
 * explicit "导入后立即播放" switch, and an integrated local audio shortcut row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportMusicBottomSheet(
    state: BiliWaveUiState,
    onDismiss: () -> Unit,
    onInputChange: (String) -> Unit,
    onResolve: () -> Unit,
    onImport: (
        selected: List<ResolvedBiliCandidate>,
        newPlaylistName: String?,
        customAlbumTitle: String?,
    ) -> Unit,
    onImportWithAutoPlay: ((
        selected: List<ResolvedBiliCandidate>,
        newPlaylistName: String?,
        customAlbumTitle: String?,
        autoPlay: Boolean,
    ) -> Unit)? = null,
    onImportLocalAudio: (() -> Unit)? = null,
    onImportLocalAudioUris: ((List<Uri>) -> Unit)? = null,
    onQuickResolveUrl: ((String) -> Unit)? = null,
    onOpenBatchSubscribed: (() -> Unit)? = null,
    onToggleSeason: ((Boolean) -> Unit)? = null,
    onRequestLogin: (() -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current
    val haptics = rememberBiliWaveHaptics()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var lastAppliedSessionId by rememberSaveable { mutableLongStateOf(-1L) }
    var selectedIndices by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    var customAlbumTitle by rememberSaveable { mutableStateOf("") }
    var alsoCreatePlaylist by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var autoPlayAfterImport by rememberSaveable { mutableStateOf(state.importAutoPlay) }

    var clipboardDetectedUrl by remember { mutableStateOf<String?>(null) }
    var clipboardDismissed by remember { mutableStateOf(false) }
    var showBatchLoginHint by remember { mutableStateOf(false) }

    val previewMode = resolveImportPreviewMode(
        outcome = state.resolveInputOutcome,
        previewUseSeason = state.previewUseSeason,
        candidateCount = state.resolvedCandidates.size,
    )

    LaunchedEffect(Unit) {
        clipboardDetectedUrl = readClipboardBiliUrl(context)
    }

    val sheetLocalAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onDismiss()
            onImportLocalAudioUris?.invoke(uris)
        }
    }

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
            customAlbumTitle = defaultImportCollectionName(
                mode = resolveImportPreviewMode(state.resolveInputOutcome, state.previewUseSeason, candidates.size),
                outcome = state.resolveInputOutcome,
                candidates = candidates,
            )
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

    val hasMultipleCandidates = state.resolvedCandidates.size > 1
    val selectedCandidates = remember(selectedIndices, state.resolvedCandidates) {
        selectedIndices
            .distinct()
            .sorted()
            .mapNotNull { state.resolvedCandidates.getOrNull(it) }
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = importSheetTitle(previewMode),
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )

            // Auto clipboard Bilibili URL detection bar.
            val detectedUrl = clipboardDetectedUrl
            if (
                !detectedUrl.isNullOrBlank() &&
                !clipboardDismissed &&
                detectedUrl != state.importInputText.trim() &&
                state.resolvedCandidates.isEmpty()
            ) {
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Md),
                    color = palette.brandSoftContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = 0.75.dp,
                            color = palette.brandPrimary.copy(alpha = 0.25f),
                            shape = RoundedCornerShape(BiliWaveRadius.Md),
                        ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Link,
                            contentDescription = null,
                            tint = palette.onBrandSoft,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = clipboardBannerLabel(detectedUrl),
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.onBrandSoft,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = clipboardBannerPreview(detectedUrl),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.onBrandSoft.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val fillPillShape = RoundedCornerShape(BiliWaveRadius.Full)
                        Box(
                            modifier = Modifier
                                .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                                .clip(fillPillShape)
                                .clickable(
                                    enabled = !state.isResolving,
                                    role = Role.Button,
                                    onClick = {
                                        haptics.crispClick()
                                        clipboardDismissed = true
                                        if (onQuickResolveUrl != null) {
                                            onQuickResolveUrl(detectedUrl)
                                        } else {
                                            onInputChange(detectedUrl)
                                            onResolve()
                                        }
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .height(32.dp)
                                    .clip(fillPillShape)
                                    .background(palette.brandPrimaryFill)
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "一键解析",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.onBrandPrimaryFill,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = state.importInputText,
                onValueChange = onInputChange,
                label = { Text("粘贴视频、合集/收藏夹链接，或多行 BV 号") },
                singleLine = false,
                maxLines = 4,
                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                trailingIcon = if (state.importInputText.isNotEmpty()) {
                    {
                        IconButton(onClick = { onInputChange("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清空输入",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasMultipleCandidates) {
                    val allSelected = selectedIndices.size == state.resolvedCandidates.size
                    val unit = if (previewMode == ImportPreviewMode.MULTI_PART) "集" else "首"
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
                        Text(if (allSelected) "取消全选" else "全选 (${state.resolvedCandidates.size} $unit)")
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                if (state.resolvedCandidates.isEmpty()) {
                    BiliWavePrimaryButton(
                        text = if (state.isResolving) "解析中…" else "解析链接",
                        onClick = {
                            haptics.crispClick()
                            onResolve()
                        },
                        enabled = !state.isResolving && state.importInputText.isNotBlank(),
                    )
                } else {
                    BiliWaveSecondaryButton(
                        text = if (state.isResolving) "解析中…" else "重新解析",
                        onClick = onResolve,
                        enabled = !state.isResolving && state.importInputText.isNotBlank(),
                    )
                }
            }

            if (onOpenBatchSubscribed != null && state.resolvedCandidates.isEmpty()) {
                TextButton(
                    onClick = {
                        haptics.crispClick()
                        if (state.settings.hasCookie) {
                            showBatchLoginHint = false
                            onDismiss()
                            onOpenBatchSubscribed()
                        } else {
                            showBatchLoginHint = true
                        }
                    },
                    modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) {
                    Text(
                        text = "从「我追的合集 / 收藏夹」批量选择 →",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.brandPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AnimatedVisibility(
                    visible = showBatchLoginHint && !state.settings.hasCookie,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    ImportSoftInfoCard(
                        text = if (onRequestLogin != null) {
                            "登录 B 站账号后，即可批量选择我追的合集 / 收藏夹"
                        } else {
                            "请先在「设置」中扫码登录 B 站账号，再批量选择我追的合集 / 收藏夹"
                        },
                        pillLabel = if (onRequestLogin != null) "去登录" else null,
                        onPillClick = {
                            haptics.crispClick()
                            onDismiss()
                            onRequestLogin?.invoke()
                        },
                    )
                }
            }

            if (state.isResolving) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = palette.brandPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "正在解析 B 站视频与分 P 信息…",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }

            if (state.resolvedCandidates.isNotEmpty()) {
                val outcome = state.resolveInputOutcome
                val season = outcome?.season
                if (outcome?.hasSeasonOption == true && season != null) {
                    ImportSoftInfoCard(
                        text = seasonSwitchCardText(
                            seasonTitle = season.title,
                            count = season.items.size,
                            switched = state.previewUseSeason,
                        ),
                        pillLabel = if (onToggleSeason != null) seasonSwitchPillLabel(state.previewUseSeason) else null,
                        pillEnabled = !state.isResolving,
                        onPillClick = {
                            haptics.crispClick()
                            onToggleSeason?.invoke(!state.previewUseSeason)
                        },
                    )
                }

                val previewHint = importPreviewHint(previewMode, state.resolvedCandidates.size)
                if (previewHint != null) {
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        color = palette.surfaceRecessed,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = previewHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
                if (previewMode != ImportPreviewMode.SINGLE) {
                    val isBatchMode = previewMode == ImportPreviewMode.BATCH
                    val nameMissing = isImportCollectionNameRequired(previewMode) && customAlbumTitle.isBlank()
                    OutlinedTextField(
                        value = customAlbumTitle,
                        onValueChange = { customAlbumTitle = it },
                        label = { Text(if (isBatchMode) "合集名称（可选）" else "合集名称") },
                        placeholder = if (isBatchMode) {
                            { Text("留空则按单曲逐首入库") }
                        } else {
                            null
                        },
                        isError = nameMissing,
                        supportingText = if (nameMissing) {
                            { Text("请填写合集名称") }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(
                        items = state.resolvedCandidates,
                        key = { index, c -> "${index}_${c.bvid}_${c.cid}_${c.page}" },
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
                            color = if (checked) palette.surfaceRecessed else Color.Transparent,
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
                                        text = importPreviewRowPrefix(previewMode, index, candidate.page) + candidate.title,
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

                // Explicit "导入后立即播放" switch.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .clickable {
                            val next = !autoPlayAfterImport
                            haptics.toggle(next)
                            autoPlayAfterImport = next
                        }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "导入后立即播放",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "关闭则静默加入曲库，不打断当前收听",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                    Switch(
                        checked = autoPlayAfterImport,
                        onCheckedChange = { checked ->
                            haptics.toggle(checked)
                            autoPlayAfterImport = checked
                        },
                    )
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BiliWaveSecondaryButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                    BiliWavePrimaryButton(
                        text = importPrimaryButtonText(
                            mode = previewMode,
                            autoPlay = autoPlayAfterImport,
                            selectedCount = selectedCandidates.size,
                            collectionName = customAlbumTitle,
                        ),
                        enabled = selectedCandidates.isNotEmpty() &&
                            !(isImportCollectionNameRequired(previewMode) && customAlbumTitle.isBlank()),
                        onClick = {
                            haptics.crispClick()
                            val playlistArg = if (alsoCreatePlaylist) {
                                newPlaylistName.trim().ifBlank { null }
                            } else {
                                null
                            }
                            val albumArg = importCollectionNameArg(previewMode, customAlbumTitle)
                            if (onImportWithAutoPlay != null) {
                                onImportWithAutoPlay(selectedCandidates, playlistArg, albumArg, autoPlayAfterImport)
                            } else {
                                onImport(selectedCandidates, playlistArg, albumArg)
                            }
                        },
                        modifier = Modifier.weight(1.6f),
                    )
                }
            }

            if (onImportLocalAudio != null || onImportLocalAudioUris != null) {
                HorizontalDivider(
                    modifier = Modifier.padding(top = 4.dp),
                    color = palette.borderSubtle,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .clickable {
                            haptics.crispClick()
                            if (onImportLocalAudio != null) {
                                onDismiss()
                                onImportLocalAudio()
                            } else {
                                sheetLocalAudioPicker.launch(arrayOf("audio/*"))
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AudioFile,
                        contentDescription = null,
                        tint = palette.accentInfo,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "导入手机本地音频",
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "从文件管理器选择 MP3 / FLAC / M4A 等音频文件",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = palette.textMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * Backward-compatible entry point delegating to [ImportMusicBottomSheet].
 * Keeps existing 5-parameter call sites in `BiliWaveApp.kt` 100% source-compatible.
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
    onImportWithAutoPlay: ((
        selected: List<ResolvedBiliCandidate>,
        newPlaylistName: String?,
        customAlbumTitle: String?,
        autoPlay: Boolean,
    ) -> Unit)? = null,
    onImportLocalAudio: (() -> Unit)? = null,
    onImportLocalAudioUris: ((List<Uri>) -> Unit)? = null,
    onQuickResolveUrl: ((String) -> Unit)? = null,
    onOpenBatchSubscribed: (() -> Unit)? = null,
    onToggleSeason: ((Boolean) -> Unit)? = null,
    onRequestLogin: (() -> Unit)? = null,
) {
    ImportMusicBottomSheet(
        state = state,
        onDismiss = onDismiss,
        onInputChange = onInputChange,
        onResolve = onResolve,
        onImport = onImport,
        onImportWithAutoPlay = onImportWithAutoPlay,
        onImportLocalAudio = onImportLocalAudio,
        onImportLocalAudioUris = onImportLocalAudioUris,
        onQuickResolveUrl = onQuickResolveUrl,
        onOpenBatchSubscribed = onOpenBatchSubscribed,
        onToggleSeason = onToggleSeason,
        onRequestLogin = onRequestLogin,
    )
}

/**
 * Soft `brandSoftContainer` info card used by [ImportMusicBottomSheet] for the `ugc_season`
 * switch (Decision A-02) and the batch-subscribed login hint. The optional pill keeps a
 * 44dp touch target while rendering a compact 32dp capsule.
 */
@Composable
private fun ImportSoftInfoCard(
    text: String,
    pillLabel: String?,
    onPillClick: () -> Unit,
    pillEnabled: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val cardShape = RoundedCornerShape(BiliWaveRadius.Md)
    Surface(
        shape = cardShape,
        color = palette.brandSoftContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 0.75.dp,
                color = palette.brandPrimary.copy(alpha = 0.25f),
                shape = cardShape,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = palette.onBrandSoft,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = palette.onBrandSoft,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (pillLabel != null) {
                val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
                Box(
                    modifier = Modifier
                        .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                        .clip(pillShape)
                        .clickable(
                            enabled = pillEnabled,
                            role = Role.Button,
                            onClick = onPillClick,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(pillShape)
                            .background(palette.brandPrimaryFill)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = pillLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.onBrandPrimaryFill,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
