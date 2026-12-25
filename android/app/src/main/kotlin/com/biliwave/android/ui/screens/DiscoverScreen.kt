package com.biliwave.android.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.DiscoverLibraryLookup
import com.biliwave.android.core.DiscoverRecommendMode
import com.biliwave.android.core.FavCategoryFilter
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.SearchSortOrder
import com.biliwave.android.core.ShareUrlExtractor
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.UpSortOrder
import com.biliwave.android.core.identityKey
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.DiscoverSubTab
import com.biliwave.android.ui.MainTab
import com.biliwave.android.ui.selectedFavFolder
import com.biliwave.android.ui.visibleFavFolders
import com.biliwave.android.ui.components.AddToPlaylistDialog
import com.biliwave.android.ui.components.ArtworkThumb
import com.biliwave.android.ui.components.BiliWaveCircleIconButton
import com.biliwave.android.ui.components.BiliWaveEmptyState
import com.biliwave.android.ui.components.BiliWaveFeaturedMediaCard
import com.biliwave.android.ui.components.BiliWaveFilterChip
import com.biliwave.android.ui.components.BiliWaveInlineErrorBanner
import com.biliwave.android.ui.components.BiliWaveMediaRow
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWaveMultiSelectTopBar
import com.biliwave.android.ui.components.BiliWavePlayPillButton
import com.biliwave.android.ui.components.BiliWavePrimaryButton
import com.biliwave.android.ui.components.BiliWaveSearchBar
import com.biliwave.android.ui.components.BiliWaveSegmentedControl
import com.biliwave.android.ui.components.BiliWaveSwipeActionRow
import com.biliwave.android.ui.components.BiliWaveTrackRow
import com.biliwave.android.ui.components.DiscoverSkeletonList
import com.biliwave.android.ui.components.DrawerMetaBadge
import com.biliwave.android.ui.components.DrawerQuickActionTile
import com.biliwave.android.ui.components.DrawerSheetActionRow
import com.biliwave.android.ui.components.FolderKindBadge
import com.biliwave.android.ui.components.LocalSwipeRowCoordinator
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.SwipeAction
import com.biliwave.android.ui.components.favFolderSubtitle
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import java.util.Locale
import kotlin.math.abs

private val SEARCH_QUICK_MOOD_CHIPS = listOf(
    "Hi-Res 现场",
    "钢琴纯音乐",
    "二次元燃曲",
    "国风翻唱",
    "爵士助眠",
)

private val MULTI_PART_COUNT_REGEX = Regex("(\\d+)\\s*[Pp集]")
private const val LIBRARY_SEARCH_PREVIEW_LIMIT = 3

// --- Discover 「收藏夹」 Tab pure helpers (A-01 A1) ---

/** Category segmented control only appears when at least one subscribed season/folder exists. */
internal fun shouldShowFavCategoryControl(folders: List<FavFolderItem>): Boolean =
    folders.any { it.isCollected }

/** `全部 (N)` / `我追的 (N)` / `自建 (N)` segments in plan order. */
internal fun favCategoryOptions(folders: List<FavFolderItem>): List<Pair<FavCategoryFilter, String>> {
    val collected = folders.count { it.isCollected }
    val created = folders.size - collected
    return listOf(
        FavCategoryFilter.ALL to "${FavCategoryFilter.ALL.labelZh} (${folders.size})",
        FavCategoryFilter.COLLECTED to "${FavCategoryFilter.COLLECTED.labelZh} ($collected)",
        FavCategoryFilter.CREATED to "${FavCategoryFilter.CREATED.labelZh} ($created)",
    )
}

/** Collision-free LazyRow key (`kind:id`) so a created folder and a season sharing an id never crash. */
internal fun favFolderLazyKey(folder: FavFolderItem): String = "fav_folder_${folder.compositeKey}"

internal fun isFavFolderSelected(folder: FavFolderItem, state: BiliWaveUiState): Boolean {
    val key = state.selectedFavFolderKey
    return if (!key.isNullOrBlank()) key == folder.compositeKey else folder.id == state.selectedFavFolderId
}

/** Total count shown in 「导入当前全部（共 N 首）」: folder metadata count, never less than what is loaded. */
internal fun favImportAllCount(state: BiliWaveUiState): Int {
    val folder = state.selectedFavFolder()
    return maxOf(folder?.mediaCount ?: 0, state.favItems.size)
}

internal fun favImportAllMenuLabel(state: BiliWaveUiState): String =
    "导入当前全部（共 ${favImportAllCount(state)} 首）"

internal fun canImportCurrentFavFolderAll(state: BiliWaveUiState): Boolean {
    val folder = state.selectedFavFolder() ?: return false
    return state.settings.hasCookie &&
        !folder.invalid &&
        favImportAllCount(state) > 0 &&
        !state.importingFavCollection &&
        !state.isImportingFavBatch
}

/**
 * D-03=A2: Determines where the 「批量导合集」 entry renders in Discover Favorites
 * so it never squeezes [BiliWaveSegmentedControl], never duplicates, and stays reachable
 * even when the selected folder is empty or invalid.
 */
internal enum class FavBatchEntryPlacement {
    NONE,
    CONTENT_ACTION_BAR,
    CATEGORY_HEADER_TRAILING,
    EMPTY_FALLBACK_ROW,
}

internal fun resolveFavBatchEntryPlacement(
    hasFolders: Boolean,
    hasSubscribedFolders: Boolean,
    hasItems: Boolean,
    selectionMode: Boolean,
    hasBatchAction: Boolean,
): FavBatchEntryPlacement {
    if (!hasFolders || selectionMode || !hasBatchAction) return FavBatchEntryPlacement.NONE
    return when {
        hasItems -> FavBatchEntryPlacement.CONTENT_ACTION_BAR
        hasSubscribedFolders -> FavBatchEntryPlacement.EMPTY_FALLBACK_ROW
        else -> FavBatchEntryPlacement.CATEGORY_HEADER_TRAILING
    }
}

/** Target index for resetting the horizontal favorites folder rail on category switch. */
internal fun favFolderScrollTargetIndex(
    visibleFolders: List<FavFolderItem>,
    state: BiliWaveUiState,
): Int {
    if (visibleFolders.isEmpty()) return 0
    return visibleFolders.indexOfFirst { isFavFolderSelected(it, state) }.coerceAtLeast(0)
}

internal data class FavEmptyStateCopy(
    val title: String,
    val subtitle: String,
    val primaryActionLabel: String,
)

/** D-04=A: Distinguishes an invalidated subscribed collection from an empty valid folder. */
internal fun favEmptyStateCopy(state: BiliWaveUiState): FavEmptyStateCopy =
    if (state.selectedFavFolder()?.invalid == true) {
        FavEmptyStateCopy(
            title = "该合集已失效，无法查看内容",
            subtitle = "该追更合集或收藏夹可能已被 UP 主删除或设为私密，可切换其他分类或下拉刷新。",
            primaryActionLabel = "刷新收藏夹",
        )
    } else {
        FavEmptyStateCopy(
            title = "当前收藏夹暂无可播放视频",
            subtitle = "可以切换其他收藏夹，或下拉页面重新拉取最新内容。",
            primaryActionLabel = "刷新收藏夹",
        )
    }

internal enum class FeaturedRailAxisDecision {
    UNDECIDED,
    LOCK_HORIZONTAL,
    YIELD_VERTICAL,
}

/**
 * Clean first-frame directional axis lock for the Discover featured horizontal rail (BiliWave 3.0 §4.3).
 *
 * Replaces the legacy 1.8x touchSlop inflation so horizontal drags respond at native 1.0x touchSlop
 * while predominantly vertical drags (`|dy| > |dx| * 1.15`) yield cleanly to the outer LazyColumn
 * and PullToRefreshBox.
 */
internal object FeaturedRailAxisLock {
    const val VERTICAL_YIELD_RATIO = 1.15f

    fun decide(dx: Float, dy: Float, touchSlop: Float): FeaturedRailAxisDecision {
        val slop = touchSlop.coerceAtLeast(1f)
        val ax = abs(dx)
        val ay = abs(dy)
        if (ay > slop && ay > ax * VERTICAL_YIELD_RATIO) {
            return FeaturedRailAxisDecision.YIELD_VERTICAL
        }
        if (ax > slop && ay <= ax * VERTICAL_YIELD_RATIO) {
            return FeaturedRailAxisDecision.LOCK_HORIZONTAL
        }
        return FeaturedRailAxisDecision.UNDECIDED
    }
}

internal enum class DiscoverBackAction {
    NONE,
    EXIT_FAV_SELECTION,
    CLEAR_SEARCH_QUERY,
    EXIT_SEARCH_TO_BROWSE,
    RETURN_TO_RECOMMEND,
}

internal fun resolveDiscoverBackAction(
    selectedTab: MainTab,
    discoverSubTab: DiscoverSubTab,
    favSelectionMode: Boolean,
    searchQuery: String,
): DiscoverBackAction {
    if (selectedTab != MainTab.DISCOVER) return DiscoverBackAction.NONE
    return when {
        favSelectionMode -> DiscoverBackAction.EXIT_FAV_SELECTION
        discoverSubTab == DiscoverSubTab.SEARCH && searchQuery.isNotEmpty() ->
            DiscoverBackAction.CLEAR_SEARCH_QUERY
        discoverSubTab == DiscoverSubTab.SEARCH -> DiscoverBackAction.EXIT_SEARCH_TO_BROWSE
        discoverSubTab == DiscoverSubTab.FAVORITES -> DiscoverBackAction.RETURN_TO_RECOMMEND
        else -> DiscoverBackAction.NONE
    }
}

internal fun filterLibraryTracksForDiscoverSearch(
    tracks: List<TrackItem>,
    query: String,
): List<TrackItem> {
    val clean = query.trim()
    if (clean.isEmpty()) return emptyList()
    return tracks.filter { track ->
        !track.isPreview && (
            track.title.contains(clean, ignoreCase = true) ||
                track.artist.contains(clean, ignoreCase = true) ||
                track.album.contains(clean, ignoreCase = true) ||
                track.bvid.contains(clean, ignoreCase = true)
            )
    }
}

internal fun extractMultiPartBadge(item: DiscoverItem): String? {
    val tag = item.tag.trim()
    if (tag.isEmpty()) return null
    val match = MULTI_PART_COUNT_REGEX.find(tag)
    if (match != null) {
        val count = match.groupValues[1].toIntOrNull() ?: 0
        if (count > 1) return "${count}P"
    }
    if (tag.contains("多P", ignoreCase = true) || tag.contains("多 P", ignoreCase = true)) {
        return "多P"
    }
    return null
}

internal fun isDiscoverItemPlaying(item: DiscoverItem, currentPlayingTrack: TrackItem?): Boolean {
    val track = currentPlayingTrack ?: return false
    if (item.bvid.isBlank() || track.bvid.isBlank() || track.bvid != item.bvid) return false
    if (item.cid <= 0L) return true
    return track.cid == item.cid
}

/**
 * BUG-12：发现条目副标题去重。
 * 标题旁已展示「精选 UP」胶囊时（`tag` 含「精选」或「优先」），副标题末尾不再重复拼接 `tag`。
 */
internal fun formatDiscoverSubtitle(item: DiscoverItem): String {
    val segments = mutableListOf<String>()
    if (item.artist.isNotBlank()) segments += item.artist
    if (item.duration > 0L) segments += formatMs(item.duration * 1000L)
    val playCountText = formatPlayCount(item.playCount)
    if (playCountText.isNotEmpty()) segments += playCountText
    if (item.tag.isNotBlank() && !item.tag.contains("精选") && !item.tag.contains("优先")) {
        segments += item.tag
    }
    return segments.joinToString(" · ")
}

private fun formatDiscoverRowMeta(item: DiscoverItem): String {
    val segments = mutableListOf<String>()
    if (item.artist.isNotBlank()) segments += item.artist
    val playCountText = formatPlayCount(item.playCount)
    if (playCountText.isNotEmpty()) segments += playCountText
    if (item.tag.isNotBlank() && !item.tag.contains("精选") && !item.tag.contains("优先")) {
        segments += item.tag
    }
    return segments.joinToString(" · ")
}

private fun formatLibraryTrackSubtitle(track: TrackItem): String {
    val segments = mutableListOf<String>()
    if (track.artist.isNotBlank()) segments += track.artist
    if (track.duration > 0L) segments += formatMs(track.duration * 1000L)
    return segments.joinToString(" · ")
}

internal data class RecommendEmptyStateCopy(
    val title: String,
    val subtitle: String,
)

/**
 * Mode-specific empty-state copy matching each [DiscoverRecommendMode] (`BW-001` & `BW-107`):
 * avoids misleading hardcoded 「精选音乐 UP 推荐流」 and awkward single-char trailing wraps.
 */
internal fun recommendEmptyStateCopy(mode: DiscoverRecommendMode): RecommendEmptyStateCopy = when (mode) {
    DiscoverRecommendMode.FOR_YOU -> RecommendEmptyStateCopy(
        title = "暂无为你推荐内容",
        subtitle = "下拉刷新或点击「换一批」获取最新音乐推荐",
    )
    DiscoverRecommendMode.HIRES -> RecommendEmptyStateCopy(
        title = "暂无 Hi-Res 无损推荐",
        subtitle = "下拉刷新或点击「换一批」探索无损音质音乐",
    )
    DiscoverRecommendMode.VOCAL -> RecommendEmptyStateCopy(
        title = "暂无翻唱推荐",
        subtitle = "下拉刷新或点击「换一批」浏览精选音乐翻唱",
    )
    DiscoverRecommendMode.MIX -> RecommendEmptyStateCopy(
        title = "暂无歌单推荐",
        subtitle = "下拉刷新或点击「换一批」发现精选循环歌单",
    )
    DiscoverRecommendMode.UPS -> RecommendEmptyStateCopy(
        title = "暂无优先 UP 主更新",
        subtitle = "下拉刷新，或点击「管理」添加关注的音乐 UP 主",
    )
}

/**
 * Immutable callback container for [DiscoverScreen] (`BW-050`), reducing the screen & feed
 * composable parameter counts from 50+ down to ~9 to eliminate 13 MB JIT allocation spikes.
 */
@Immutable
data class DiscoverScreenActions(
    val onSwipeActive: (String, Boolean) -> Unit = { _, _ -> },
    val onSelectSubTab: (DiscoverSubTab) -> Unit,
    val onUpdateSearchQuery: (String) -> Unit,
    val onClearSearchQuery: () -> Unit,
    val onRunSearch: () -> Unit,
    val onRefreshSearch: () -> Unit = onRunSearch,
    val onLoadMoreSearch: () -> Unit,
    val onSelectSearchSortOrder: (SearchSortOrder) -> Unit,
    val onSearchHistoryClick: (String) -> Unit,
    val onRemoveSearchHistory: (String) -> Unit,
    val onClearSearchHistory: () -> Unit,
    val onSelectDiscoverMode: (DiscoverRecommendMode) -> Unit,
    val onSelectUpFilter: (String) -> Unit,
    val onSelectUpSortOrder: (UpSortOrder) -> Unit,
    val onAddPriorityUp: (String) -> Unit,
    val onDeletePriorityUp: (Long) -> Unit,
    val onClearPriorityUpError: () -> Unit = {},
    val onRefreshDiscover: () -> Unit,
    val onNextDiscoverBatch: () -> Unit = onRefreshDiscover,
    val onLoadMoreDiscover: () -> Unit,
    val onSelectFavFolder: (Long) -> Unit,
    val onSelectFavFolderItem: ((FavFolderItem) -> Unit)? = null,
    val onSelectFavCategory: (FavCategoryFilter) -> Unit = {},
    val onOpenBatchSubscribed: (() -> Unit)? = null,
    val onImportCurrentFavFolderAll: () -> Unit = {},
    val onRefreshFavorites: () -> Unit,
    val onLoadMoreFavItems: () -> Unit,
    val onGoToSettingsLogin: () -> Unit,
    val onPlayDiscoverItem: (DiscoverItem, List<DiscoverItem>, String) -> Unit,
    val onPlayDiscoverAll: (List<DiscoverItem>, String) -> Unit,
    val onAddDiscoverItem: (DiscoverItem) -> Unit,
    val onToggleDiscoverFavorite: (DiscoverItem) -> Unit,
    val onPlayNextDiscoverItem: (DiscoverItem) -> Unit,
    val onAppendDiscoverItemToQueue: (DiscoverItem) -> Unit,
    val onAddDiscoverItemToPlaylist: (DiscoverItem, PlaylistItem) -> Unit,
    val onCreatePlaylistAndAddDiscoverItem: (DiscoverItem, String) -> Unit,
    val onResolveDiscoverSelection: (String) -> Unit,
    val onToggleFavSelectionMode: (Boolean) -> Unit,
    val onToggleFavItemSelected: (DiscoverItem) -> Unit,
    val onSelectAllFavItemsOnPage: () -> Unit,
    val onClearFavSelection: () -> Unit = {},
    val onImportSelectedFavItems: (Boolean) -> Unit,
    val onFavBatchBarVisibleChanged: (Boolean) -> Unit = {},
    val onOpenDirectLogin: (() -> Unit)? = null,
    val onOpenImportLink: (() -> Unit)? = null,
    val onPlayLibraryTrack: ((TrackItem) -> Unit)? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    state: BiliWaveUiState,
    actions: DiscoverScreenActions,
    recommendListState: LazyListState = rememberLazyListState(),
    favoritesListState: LazyListState = rememberLazyListState(),
    searchListState: LazyListState = rememberLazyListState(),
    currentPlayingTrack: TrackItem? = null,
    isAudioPlaying: Boolean = true,
) {
    DiscoverScreenContent(
        state = state,
        actions = actions,
        recommendListState = recommendListState,
        favoritesListState = favoritesListState,
        searchListState = searchListState,
        currentPlayingTrack = currentPlayingTrack,
        isAudioPlaying = isAudioPlaying,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    state: BiliWaveUiState,
    listState: LazyListState = rememberLazyListState(),
    onSwipeActive: (String, Boolean) -> Unit = { _, _ -> },
    onSelectSubTab: (DiscoverSubTab) -> Unit,
    onUpdateSearchQuery: (String) -> Unit,
    onClearSearchQuery: () -> Unit,
    onRunSearch: () -> Unit,
    onRefreshSearch: () -> Unit = onRunSearch,
    onLoadMoreSearch: () -> Unit,
    onSelectSearchSortOrder: (SearchSortOrder) -> Unit,
    onSearchHistoryClick: (String) -> Unit,
    onRemoveSearchHistory: (String) -> Unit,
    onClearSearchHistory: () -> Unit,
    onSelectDiscoverMode: (DiscoverRecommendMode) -> Unit,
    onSelectUpFilter: (String) -> Unit,
    onSelectUpSortOrder: (UpSortOrder) -> Unit,
    onAddPriorityUp: (String) -> Unit,
    onDeletePriorityUp: (Long) -> Unit,
    onRefreshDiscover: () -> Unit,
    onNextDiscoverBatch: () -> Unit = onRefreshDiscover,
    onLoadMoreDiscover: () -> Unit,
    onSelectFavFolder: (Long) -> Unit,
    onRefreshFavorites: () -> Unit,
    onLoadMoreFavItems: () -> Unit,
    onGoToSettingsLogin: () -> Unit,
    onPlayDiscoverItem: (DiscoverItem, List<DiscoverItem>, String) -> Unit,
    onPlayDiscoverAll: (List<DiscoverItem>, String) -> Unit,
    onAddDiscoverItem: (DiscoverItem) -> Unit,
    onToggleDiscoverFavorite: (DiscoverItem) -> Unit,
    onPlayNextDiscoverItem: (DiscoverItem) -> Unit,
    onAppendDiscoverItemToQueue: (DiscoverItem) -> Unit,
    onAddDiscoverItemToPlaylist: (DiscoverItem, PlaylistItem) -> Unit,
    onCreatePlaylistAndAddDiscoverItem: (DiscoverItem, String) -> Unit,
    onResolveDiscoverSelection: (String) -> Unit,
    onToggleFavSelectionMode: (Boolean) -> Unit,
    onToggleFavItemSelected: (DiscoverItem) -> Unit,
    onSelectAllFavItemsOnPage: () -> Unit,
    onClearFavSelection: () -> Unit = {},
    onImportSelectedFavItems: (Boolean) -> Unit,
    recommendListState: LazyListState = listState,
    favoritesListState: LazyListState = rememberLazyListState(),
    searchListState: LazyListState = rememberLazyListState(),
    currentPlayingTrack: TrackItem? = null,
    onFavBatchBarVisibleChanged: (Boolean) -> Unit = {},
    isAudioPlaying: Boolean = true,
    onOpenDirectLogin: (() -> Unit)? = null,
    onOpenImportLink: (() -> Unit)? = null,
    onPlayLibraryTrack: ((TrackItem) -> Unit)? = null,
    onSelectFavFolderItem: ((FavFolderItem) -> Unit)? = null,
    onSelectFavCategory: (FavCategoryFilter) -> Unit = {},
    onOpenBatchSubscribed: (() -> Unit)? = null,
    onImportCurrentFavFolderAll: () -> Unit = {},
) {
    val actions = DiscoverScreenActions(
        onSwipeActive = onSwipeActive,
        onSelectSubTab = onSelectSubTab,
        onUpdateSearchQuery = onUpdateSearchQuery,
        onClearSearchQuery = onClearSearchQuery,
        onRunSearch = onRunSearch,
        onRefreshSearch = onRefreshSearch,
        onLoadMoreSearch = onLoadMoreSearch,
        onSelectSearchSortOrder = onSelectSearchSortOrder,
        onSearchHistoryClick = onSearchHistoryClick,
        onRemoveSearchHistory = onRemoveSearchHistory,
        onClearSearchHistory = onClearSearchHistory,
        onSelectDiscoverMode = onSelectDiscoverMode,
        onSelectUpFilter = onSelectUpFilter,
        onSelectUpSortOrder = onSelectUpSortOrder,
        onAddPriorityUp = onAddPriorityUp,
        onDeletePriorityUp = onDeletePriorityUp,
        onRefreshDiscover = onRefreshDiscover,
        onNextDiscoverBatch = onNextDiscoverBatch,
        onLoadMoreDiscover = onLoadMoreDiscover,
        onSelectFavFolder = onSelectFavFolder,
        onSelectFavFolderItem = onSelectFavFolderItem,
        onSelectFavCategory = onSelectFavCategory,
        onOpenBatchSubscribed = onOpenBatchSubscribed,
        onImportCurrentFavFolderAll = onImportCurrentFavFolderAll,
        onRefreshFavorites = onRefreshFavorites,
        onLoadMoreFavItems = onLoadMoreFavItems,
        onGoToSettingsLogin = onGoToSettingsLogin,
        onPlayDiscoverItem = onPlayDiscoverItem,
        onPlayDiscoverAll = onPlayDiscoverAll,
        onAddDiscoverItem = onAddDiscoverItem,
        onToggleDiscoverFavorite = onToggleDiscoverFavorite,
        onPlayNextDiscoverItem = onPlayNextDiscoverItem,
        onAppendDiscoverItemToQueue = onAppendDiscoverItemToQueue,
        onAddDiscoverItemToPlaylist = onAddDiscoverItemToPlaylist,
        onCreatePlaylistAndAddDiscoverItem = onCreatePlaylistAndAddDiscoverItem,
        onResolveDiscoverSelection = onResolveDiscoverSelection,
        onToggleFavSelectionMode = onToggleFavSelectionMode,
        onToggleFavItemSelected = onToggleFavItemSelected,
        onSelectAllFavItemsOnPage = onSelectAllFavItemsOnPage,
        onClearFavSelection = onClearFavSelection,
        onImportSelectedFavItems = onImportSelectedFavItems,
        onFavBatchBarVisibleChanged = onFavBatchBarVisibleChanged,
        onOpenDirectLogin = onOpenDirectLogin,
        onOpenImportLink = onOpenImportLink,
        onPlayLibraryTrack = onPlayLibraryTrack,
    )
    DiscoverScreenContent(
        state = state,
        actions = actions,
        recommendListState = recommendListState,
        favoritesListState = favoritesListState,
        searchListState = searchListState,
        currentPlayingTrack = currentPlayingTrack,
        isAudioPlaying = isAudioPlaying,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscoverScreenContent(
    state: BiliWaveUiState,
    actions: DiscoverScreenActions,
    recommendListState: LazyListState,
    favoritesListState: LazyListState,
    searchListState: LazyListState,
    currentPlayingTrack: TrackItem?,
    isAudioPlaying: Boolean,
) {
    val palette = BiliWaveTheme.colors
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptics = rememberBiliWaveHaptics()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current

    val libraryLookup = remember(state.tracks) { DiscoverLibraryLookup(state.tracks) }
    val searchFocusRequester = remember { FocusRequester() }
    var lastBrowseSubTab by rememberSaveable { mutableStateOf(DiscoverSubTab.RECOMMEND) }
    var drawerKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pickerKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showUpManager by rememberSaveable { mutableStateOf(false) }
    var upInput by rememberSaveable { mutableStateOf("") }
    var autoCreateFavPlaylist by rememberSaveable { mutableStateOf(false) }
    var expandLibrarySearchMatches by rememberSaveable(state.searchQuery) { mutableStateOf(false) }
    var lastAddedCount by rememberSaveable { mutableStateOf(state.priorityUpAddedCount) }

    LaunchedEffect(state.discoverSubTab) {
        if (state.discoverSubTab != DiscoverSubTab.SEARCH) {
            lastBrowseSubTab = state.discoverSubTab
        } else if (!state.hasSearched) {
            runCatching {
                searchFocusRequester.requestFocus()
                keyboard?.show()
            }
        }
    }

    LaunchedEffect(state.priorityUpAddedCount) {
        if (lastAddedCount != state.priorityUpAddedCount) {
            upInput = ""
            lastAddedCount = state.priorityUpAddedCount
        }
    }

    val backAction = resolveDiscoverBackAction(
        selectedTab = state.selectedTab,
        discoverSubTab = state.discoverSubTab,
        favSelectionMode = state.favSelectionMode,
        searchQuery = state.searchQuery,
    )
    BackHandler(backAction != DiscoverBackAction.NONE) {
        when (backAction) {
            DiscoverBackAction.EXIT_FAV_SELECTION -> actions.onToggleFavSelectionMode(false)
            DiscoverBackAction.CLEAR_SEARCH_QUERY -> actions.onClearSearchQuery()
            DiscoverBackAction.EXIT_SEARCH_TO_BROWSE -> {
                keyboard?.hide()
                focus.clearFocus()
                actions.onSelectSubTab(lastBrowseSubTab)
            }
            DiscoverBackAction.RETURN_TO_RECOMMEND -> actions.onSelectSubTab(DiscoverSubTab.RECOMMEND)
            DiscoverBackAction.NONE -> Unit
        }
    }

    val rawItems = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverItems
        DiscoverSubTab.FAVORITES -> state.favItems
        DiscoverSubTab.SEARCH -> state.searchResults
    }
    // AU-11: Deduplicate by stable (bvid, cid) so LazyColumn keys need no positional index.
    val items = remember(rawItems) {
        rawItems.distinctBy { it.identityKey() }
    }
    val librarySearchMatches = remember(state.tracks, state.searchQuery, state.discoverSubTab) {
        if (state.discoverSubTab == DiscoverSubTab.SEARCH) {
            filterLibraryTracksForDiscoverSearch(state.tracks, state.searchQuery)
        } else {
            emptyList()
        }
    }
    val detectedSearchUrl = remember(state.searchQuery) {
        ShareUrlExtractor.extractInputForResolve(state.searchQuery)
    }

    val isRefreshing = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.isLoadingDiscover
        DiscoverSubTab.FAVORITES -> state.isLoadingFav
        DiscoverSubTab.SEARCH -> state.isSearching
    }
    val loadingMore = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.isLoadingMoreDiscover
        DiscoverSubTab.FAVORITES -> state.isLoadingMoreFav
        DiscoverSubTab.SEARCH -> state.isLoadingMoreSearch
    }
    val pageError = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverError
        DiscoverSubTab.FAVORITES -> state.favError
        DiscoverSubTab.SEARCH -> state.searchError
    }
    val loadMoreError = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.discoverLoadMoreError
        DiscoverSubTab.FAVORITES -> state.favLoadMoreError
        DiscoverSubTab.SEARCH -> state.searchLoadMoreError
    }
    val hasMore = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> state.hasMoreDiscover
        DiscoverSubTab.FAVORITES -> state.hasMoreFav
        DiscoverSubTab.SEARCH -> state.hasMoreSearch
    }
    val onLoadMore: () -> Unit = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> actions.onLoadMoreDiscover
        DiscoverSubTab.FAVORITES -> actions.onLoadMoreFavItems
        DiscoverSubTab.SEARCH -> actions.onLoadMoreSearch
    }
    val onReloadFirstPage: () -> Unit = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> actions.onRefreshDiscover
        DiscoverSubTab.FAVORITES -> actions.onRefreshFavorites
        DiscoverSubTab.SEARCH -> actions.onRefreshSearch
    }
    val sourceLabel = BiliWaveViewModel.resolveDiscoverSourceLabel(state)

    val activeListState = when (state.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> recommendListState
        DiscoverSubTab.FAVORITES -> favoritesListState
        DiscoverSubTab.SEARCH -> searchListState
    }
    val favBatchBarVisible = state.discoverSubTab == DiscoverSubTab.FAVORITES && state.favSelectionMode

    LaunchedEffect(favBatchBarVisible) {
        actions.onFavBatchBarVisibleChanged(favBatchBarVisible)
    }
    DisposableEffect(Unit) {
        onDispose { actions.onFavBatchBarVisibleChanged(false) }
    }

    LaunchedEffect(state.discoverMode, state.selectedUpMid, state.upSortOrder) {
        if (recommendListState.layoutInfo.totalItemsCount > 0) recommendListState.scrollToItem(0)
    }
    LaunchedEffect(state.selectedFavFolderKey, state.selectedFavFolderId) {
        if (favoritesListState.layoutInfo.totalItemsCount > 0) favoritesListState.scrollToItem(0)
    }
    // P3: switching Favorites category tabs (全部 / 我追的 / 自建) reuses the same list state;
    // always restart the category's list from item 0 instead of an inherited scroll offset.
    LaunchedEffect(state.favCategoryFilter) {
        if (favoritesListState.layoutInfo.totalItemsCount > 0) favoritesListState.scrollToItem(0)
    }
    LaunchedEffect(state.committedSearchQuery, state.searchSortOrder) {
        if (searchListState.layoutInfo.totalItemsCount > 0) searchListState.scrollToItem(0)
    }

    // Automatic pagination: load the next page when the user is within the last 3-4 items.
    val shouldLoadMore by remember(activeListState) {
        derivedStateOf {
            val info = activeListState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(
        shouldLoadMore,
        items.size,
        isRefreshing,
        loadingMore,
        hasMore,
        pageError,
        loadMoreError,
        state.discoverSubTab,
        activeListState,
    ) {
        if (
            shouldLoadMore &&
            items.isNotEmpty() &&
            !isRefreshing &&
            !loadingMore &&
            hasMore &&
            pageError == null &&
            loadMoreError == null
        ) {
            onLoadMore()
        }
    }

    val handlePlayMatchedLibraryTrack: (TrackItem) -> Unit = { track ->
        if (actions.onPlayLibraryTrack != null) {
            actions.onPlayLibraryTrack.invoke(track)
        } else if (track.bvid.isNotBlank()) {
            val asDiscover = DiscoverItem(
                bvid = track.bvid,
                cid = track.cid,
                title = track.title,
                artist = track.artist,
                cover = track.cover,
                duration = track.duration,
                sourceUrl = track.sourceUrl,
            )
            actions.onPlayDiscoverItem(asDiscover, listOf(asDiscover), "曲库搜索")
        }
    }

    val handleQuickPasteImport: () -> Unit = {
        haptics.microTick()
        val clipText = readClipboardText(context)
        val detected = clipText?.let { ShareUrlExtractor.extractInputForResolve(it) }
        if (detected != null) {
            actions.onResolveDiscoverSelection(detected)
        } else {
            actions.onOpenImportLink?.invoke()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        when {
            favBatchBarVisible -> {
                val selectableFavItems = remember(items, libraryLookup) {
                    items.filter { libraryLookup[it] == null }
                }
                val allPageSelected = selectableFavItems.isNotEmpty() &&
                    selectableFavItems.all { it.identityKey() in state.favSelectedKeys }
                BiliWaveMultiSelectTopBar(
                    selectedCount = state.favSelectedKeys.size,
                    allSelected = allPageSelected,
                    onToggleSelectAll = {
                        if (selectableFavItems.isEmpty()) return@BiliWaveMultiSelectTopBar
                        if (allPageSelected) {
                            actions.onClearFavSelection()
                        } else {
                            actions.onSelectAllFavItemsOnPage()
                        }
                    },
                    onDone = { actions.onToggleFavSelectionMode(false) },
                    selectAllLabel = if (selectableFavItems.isEmpty()) {
                        "本页已全在曲库"
                    } else {
                        "全选本页 (${selectableFavItems.size})"
                    },
                )
            }

            state.discoverSubTab == DiscoverSubTab.SEARCH -> {
                DiscoverSearchTopBar(
                    query = state.searchQuery,
                    isSearching = state.isSearching,
                    focusRequester = searchFocusRequester,
                    onBack = {
                        keyboard?.hide()
                        focus.clearFocus()
                        actions.onSelectSubTab(lastBrowseSubTab)
                    },
                    onUpdateSearchQuery = actions.onUpdateSearchQuery,
                    onClearSearchQuery = actions.onClearSearchQuery,
                    onRunSearch = actions.onRunSearch,
                )
                if (detectedSearchUrl != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    DetectedBiliUrlBanner(
                        detectedUrl = detectedSearchUrl,
                        onResolve = { actions.onResolveDiscoverSelection(detectedSearchUrl) },
                    )
                }
            }

            else -> {
                DiscoverBrowseTopBar(
                    selectedSubTab = state.discoverSubTab,
                    onSelectSubTab = { tab ->
                        if (tab != state.discoverSubTab) {
                            haptics.microTick()
                            actions.onSelectSubTab(tab)
                        }
                    },
                    onOpenSearch = {
                        haptics.microTick()
                        lastBrowseSubTab = state.discoverSubTab
                        actions.onSelectSubTab(DiscoverSubTab.SEARCH)
                    },
                    onPasteImport = handleQuickPasteImport,
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (state.discoverSubTab == DiscoverSubTab.SEARCH && !state.hasSearched && !state.isSearching) {
            SearchBlankDiscoveryPanel(
                query = state.searchQuery,
                history = state.searchHistory,
                libraryMatches = librarySearchMatches,
                expandLibraryMatches = expandLibrarySearchMatches,
                onToggleExpandLibraryMatches = {
                    expandLibrarySearchMatches = !expandLibrarySearchMatches
                },
                cachedTrackKeys = state.cachedTrackKeys,
                currentPlayingTrack = currentPlayingTrack,
                isAudioPlaying = isAudioPlaying,
                onPlayLibraryTrack = handlePlayMatchedLibraryTrack,
                onRunOnlineSearch = {
                    keyboard?.hide()
                    focus.clearFocus()
                    actions.onRunSearch()
                },
                onSelectTerm = { term ->
                    keyboard?.hide()
                    focus.clearFocus()
                    actions.onSearchHistoryClick(term)
                },
                onRemoveHistory = actions.onRemoveSearchHistory,
                onClearHistory = actions.onClearSearchHistory,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        } else {
            val isSearchTab = state.discoverSubTab == DiscoverSubTab.SEARCH
            DiscoverFeedList(
                state = state,
                actions = actions,
                items = items,
                librarySearchMatches = if (isSearchTab) librarySearchMatches else emptyList(),
                expandLibrarySearchMatches = if (isSearchTab) expandLibrarySearchMatches else false,
                onToggleExpandLibrarySearchMatches = if (isSearchTab) {
                    { expandLibrarySearchMatches = !expandLibrarySearchMatches }
                } else {
                    {}
                },
                onPlayLibraryTrack = handlePlayMatchedLibraryTrack,
                isRefreshing = isRefreshing,
                libraryLookup = libraryLookup,
                loadingMore = loadingMore,
                pageError = pageError,
                loadMoreError = loadMoreError,
                hasMore = hasMore,
                sourceLabel = sourceLabel,
                listState = activeListState,
                currentPlayingTrack = currentPlayingTrack,
                isAudioPlaying = isAudioPlaying,
                onOpenDrawer = { drawerKey = it.identityKey() },
                onOpenUpManager = {
                    actions.onClearPriorityUpError()
                    showUpManager = true
                },
                onRefresh = onReloadFirstPage,
                onLoadMore = onLoadMore,
                onSwipeEndToStart = { item, inLibrary ->
                    if (inLibrary) pickerKey = item.identityKey() else actions.onAddDiscoverItem(item)
                },
                modifier = Modifier.weight(1f),
            )
        }

        if (favBatchBarVisible) {
            Spacer(modifier = Modifier.height(8.dp))
            SoftCardContainer(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = BiliWaveRadius.Md,
                highlighted = true,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BiliWaveFilterChip(
                        text = "建同名歌单",
                        selected = autoCreateFavPlaylist,
                        leadingIcon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        onClick = { autoCreateFavPlaylist = !autoCreateFavPlaylist },
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    BiliWavePrimaryButton(
                        text = if (state.isImportingFavBatch) {
                            "导入中…"
                        } else {
                            "导入选中 (${state.favSelectedKeys.size})"
                        },
                        enabled = state.favSelectedKeys.isNotEmpty() &&
                            !state.isLoadingFav &&
                            !state.isImportingFavBatch,
                        onClick = { actions.onImportSelectedFavItems(autoCreateFavPlaylist) },
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }

    val drawerThumbPx = with(density) { 52.dp.roundToPx() }
    val drawer = drawerKey?.let { key -> items.firstOrNull { it.identityKey() == key } }
    if (drawer != null) {
        val existing = libraryLookup[drawer]
        val inLibrary = existing != null
        val drawerPlaying = isDiscoverItemPlaying(drawer, currentPlayingTrack)
        val drawerCoverUrl = remember(drawer.cover, drawerThumbPx) {
            BiliImageHeaders.normalizeImageUrl(drawer.cover, drawerThumbPx, drawerThumbPx)
        }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        BiliWaveModalSheet(
            onDismissRequest = { drawerKey = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 20.dp),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = drawerCoverUrl,
                        sizeDp = 52,
                        cornerRadiusDp = 12,
                        contentDescription = drawer.title,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = drawer.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (drawerPlaying) {
                                DrawerMetaBadge("播放中", palette.brandPrimary)
                            }
                        }
                        Text(
                            text = buildString {
                                append(drawer.artist)
                                if (drawer.duration > 0L) {
                                    if (isNotEmpty()) append(" · ")
                                    append(formatMs(drawer.duration * 1000L))
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DrawerQuickActionTile(
                        label = "立即试听",
                        icon = Icons.Rounded.PlayArrow,
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        actions.onPlayDiscoverItem(drawer, items, sourceLabel)
                        drawerKey = null
                    }
                    DrawerQuickActionTile(
                        label = "下一首",
                        icon = Icons.Rounded.SkipNext,
                        tint = palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        actions.onPlayNextDiscoverItem(drawer)
                        drawerKey = null
                    }
                    DrawerQuickActionTile(
                        label = if (inLibrary) "已在曲库" else "加入曲库",
                        icon = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                        tint = if (inLibrary) palette.accentSuccess else palette.accentInfo,
                        modifier = Modifier.weight(1f),
                    ) {
                        actions.onAddDiscoverItem(drawer)
                        drawerKey = null
                    }
                    DrawerQuickActionTile(
                        label = if (existing?.favorite == true) "已收藏" else "收藏",
                        icon = if (existing?.favorite == true) {
                            Icons.Rounded.Favorite
                        } else {
                            Icons.Rounded.FavoriteBorder
                        },
                        tint = palette.brandPrimary,
                        modifier = Modifier.weight(1f),
                    ) {
                        actions.onToggleDiscoverFavorite(drawer)
                        drawerKey = null
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = palette.borderSubtle,
                )

                DrawerSheetActionRow(
                    label = "加入播放队列",
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    tint = palette.accentInfo,
                ) {
                    actions.onAppendDiscoverItemToQueue(drawer)
                    drawerKey = null
                }
                DrawerSheetActionRow(
                    label = "加入歌单…",
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    tint = palette.accentInfo,
                ) {
                    pickerKey = drawer.identityKey()
                    drawerKey = null
                }
                DrawerSheetActionRow(
                    label = "解析分 P 选集",
                    icon = Icons.Rounded.Search,
                    tint = palette.accentInfo,
                ) {
                    actions.onResolveDiscoverSelection(
                        drawer.sourceUrl.ifBlank { "https://www.bilibili.com/video/${drawer.bvid}" },
                    )
                    drawerKey = null
                }
                DrawerSheetActionRow(
                    label = "浏览器打开原视频",
                    icon = Icons.Rounded.OpenInBrowser,
                    tint = palette.textSecondary,
                ) {
                    openExternalUrl(
                        context,
                        drawer.sourceUrl.ifBlank { "https://www.bilibili.com/video/${drawer.bvid}" },
                    )
                    drawerKey = null
                }
            }
        }
    }

    pickerKey?.let { key -> items.firstOrNull { it.identityKey() == key } }?.let { item ->
        AddToPlaylistDialog(
            trackTitle = item.title,
            playlists = state.playlists,
            existingTrackId = libraryLookup[item]?.id,
            onDismiss = { pickerKey = null },
            onSelectPlaylist = { playlist ->
                actions.onAddDiscoverItemToPlaylist(item, playlist)
                pickerKey = null
            },
            onCreateAndAdd = { name ->
                actions.onCreatePlaylistAndAddDiscoverItem(item, name)
                pickerKey = null
            },
        )
    }

    if (showUpManager) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        BiliWaveModalSheet(
            onDismissRequest = {
                actions.onClearPriorityUpError()
                showUpManager = false
            },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "管理优先 UP",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        enabled = !state.isAddingPriorityUp,
                        value = upInput,
                        onValueChange = {
                            upInput = it
                            actions.onClearPriorityUpError()
                        },
                        label = { Text("粘贴空间链接或数字 UID") },
                        singleLine = true,
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        modifier = Modifier.weight(1f),
                    )
                    BiliWavePrimaryButton(
                        text = if (state.isAddingPriorityUp) "添加中…" else "添加",
                        enabled = upInput.isNotBlank() && !state.isAddingPriorityUp,
                        onClick = {
                            val clean = upInput.trim()
                            if (clean.isNotEmpty()) {
                                actions.onAddPriorityUp(clean)
                            }
                        },
                    )
                }
                BiliWaveInlineErrorBanner(message = state.priorityUpError)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(
                        items = state.settings.priorityUps,
                        key = { _, up -> "manage_up_${up.mid}" },
                        contentType = { _, _ -> "priority_up_row" },
                    ) { index, up ->
                        if (index > 0) {
                            HorizontalDivider(color = palette.borderSubtle)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = up.name.ifBlank { "UP ${up.mid}" },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "UID ${up.mid}" + if (up.tag.isNotBlank()) " · ${up.tag}" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BiliWaveCircleIconButton(
                                icon = Icons.Rounded.Delete,
                                contentDescription = "移除 UP ${up.name}",
                                tint = palette.accentError,
                                onClick = { actions.onDeletePriorityUp(up.mid) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 合并单行发现页顶栏：左侧「推荐 / 收藏夹」轻量大标题切换 + 右侧搜索与粘贴导入快捷按钮。 */
@Composable
private fun DiscoverBrowseTopBar(
    selectedSubTab: DiscoverSubTab,
    onSelectSubTab: (DiscoverSubTab) -> Unit,
    onOpenSearch: () -> Unit,
    onPasteImport: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DiscoverHeaderNavItem(
                label = DiscoverSubTab.RECOMMEND.labelZh,
                selected = selectedSubTab == DiscoverSubTab.RECOMMEND,
                onClick = { onSelectSubTab(DiscoverSubTab.RECOMMEND) },
            )
            DiscoverHeaderNavItem(
                label = DiscoverSubTab.FAVORITES.labelZh,
                selected = selectedSubTab == DiscoverSubTab.FAVORITES,
                onClick = { onSelectSubTab(DiscoverSubTab.FAVORITES) },
            )
        }
        IconButton(
            onClick = onOpenSearch,
            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "搜索音乐",
                tint = palette.textPrimary,
                modifier = Modifier.size(22.dp),
            )
        }
        IconButton(
            onClick = onPasteImport,
            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
        ) {
            Icon(
                imageVector = Icons.Rounded.Link,
                contentDescription = "粘贴链接导入",
                tint = palette.textPrimary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun DiscoverHeaderNavItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) palette.textPrimary else palette.textMuted,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .width(20.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(BiliWaveRadius.Full))
                    .background(if (selected) palette.brandPrimary else Color.Transparent),
            )
        }
    }
}

/** 沉浸式搜索态单行顶栏：返回箭头 + 自动聚焦搜索栏（去除占宽粉药丸，改用 ImeAction.Search）。 */
@Composable
private fun DiscoverSearchTopBar(
    query: String,
    isSearching: Boolean,
    focusRequester: FocusRequester,
    onBack: () -> Unit,
    onUpdateSearchQuery: (String) -> Unit,
    onClearSearchQuery: () -> Unit,
    onRunSearch: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "退出搜索",
                tint = palette.textPrimary,
                modifier = Modifier.size(22.dp),
            )
        }
        BiliWaveSearchBar(
            value = query,
            onValueChange = onUpdateSearchQuery,
            placeholder = "搜索曲库、B 站歌曲、UP 主或 BV 号",
            onSearch = onRunSearch,
            onClear = onClearSearchQuery,
            showSearchActionButton = false,
            searchEnabled = !isSearching,
            focusRequester = focusRequester,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DetectedBiliUrlBanner(
    detectedUrl: String,
    onResolve: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    SoftCardContainer(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = BiliWaveRadius.Sm,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "检测到 B 站视频链接",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accentInfo,
                )
                Text(
                    text = detectedUrl,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onResolve,
                modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
            ) {
                Text("解析分 P 选集")
            }
        }
    }
}

/** 搜索未提交态：曲库实时匹配区 + 在线搜索直达 + 最近搜索历史胶囊 + 风格情绪标签。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchBlankDiscoveryPanel(
    query: String,
    history: List<String>,
    libraryMatches: List<TrackItem>,
    expandLibraryMatches: Boolean,
    onToggleExpandLibraryMatches: () -> Unit,
    cachedTrackKeys: Set<String>,
    currentPlayingTrack: TrackItem?,
    isAudioPlaying: Boolean,
    onPlayLibraryTrack: (TrackItem) -> Unit,
    onRunOnlineSearch: () -> Unit,
    onSelectTerm: (String) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val density = LocalDensity.current
    val trackThumbPx = with(density) { 48.dp.roundToPx() }
    val cleanQuery = query.trim()
    val visibleLibraryMatches = remember(libraryMatches, expandLibraryMatches) {
        if (expandLibraryMatches) libraryMatches else libraryMatches.take(LIBRARY_SEARCH_PREVIEW_LIMIT)
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (libraryMatches.isNotEmpty()) {
            item(key = "blank_library_header", contentType = "section_header") {
                LibraryMatchesSectionHeader(
                    totalCount = libraryMatches.size,
                    expanded = expandLibraryMatches,
                    onToggleExpand = onToggleExpandLibraryMatches,
                )
            }
            items(
                items = visibleLibraryMatches,
                key = { track -> "blank_lib_${track.id}" },
                contentType = { "library_track_row" },
            ) { track ->
                val coverUrl = remember(track.cover, trackThumbPx) {
                    BiliImageHeaders.normalizeImageUrl(track.cover, trackThumbPx, trackThumbPx)
                }
                BiliWaveTrackRow(
                    title = track.title,
                    subtitle = formatLibraryTrackSubtitle(track),
                    coverUrl = coverUrl,
                    isPlayingCurrent = currentPlayingTrack?.id == track.id,
                    isAudioPlaying = isAudioPlaying,
                    isCached = BiliWaveViewModel.isTrackCachedForUi(track, cachedTrackKeys),
                    isFavorite = track.favorite,
                    onClick = { onPlayLibraryTrack(track) },
                )
            }
        }

        if (cleanQuery.isNotEmpty()) {
            item(key = "blank_online_search_cta", contentType = "search_prompt") {
                SoftCardContainer(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = BiliWaveRadius.Sm,
                    onClick = onRunOnlineSearch,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = palette.brandPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "在 B 站搜索「$cleanQuery」",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        if (history.isNotEmpty()) {
            item(key = "search_history_section", contentType = "search_history") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "最近搜索",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onClearHistory,
                            modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                        ) {
                            Text("清空")
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        history.forEach { term ->
                            SearchHistoryPill(
                                term = term,
                                onClick = { onSelectTerm(term) },
                                onRemove = { onRemoveHistory(term) },
                            )
                        }
                    }
                }
            }
        }

        item(key = "search_mood_section", contentType = "search_moods") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "音乐氛围与风格直达",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SEARCH_QUICK_MOOD_CHIPS.forEach { mood ->
                        BiliWaveFilterChip(
                            text = mood,
                            selected = false,
                            leadingIcon = Icons.Rounded.Search,
                            onClick = { onSelectTerm(mood) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryMatchesSectionHeader(
    totalCount: Int,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "曲库中已有 $totalCount 首",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (totalCount > LIBRARY_SEARCH_PREVIEW_LIMIT) {
            TextButton(
                onClick = onToggleExpand,
                modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
            ) {
                Text(if (expanded) "收起" else "展开全部")
            }
        }
    }
}

/** 搜索历史药丸：外层 44dp 热区 + 内部 32dp 紧凑胶囊（热区与视觉解耦）。 */
@Composable
private fun SearchHistoryPill(
    term: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    Box(
        modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = pillShape,
            color = palette.surfaceRecessed,
            border = BorderStroke(0.5.dp, palette.borderSubtle),
        ) {
            Row(
                modifier = Modifier.height(32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                        .clickable(role = Role.Button, onClick = onClick)
                        .padding(start = 12.dp, end = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = term,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = BiliWaveSpacing.MinTouchTarget)
                        .clickable(role = Role.Button, onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "删除搜索历史 $term",
                        tint = palette.textMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RecommendActions(
    items: List<DiscoverItem>,
    sourceLabel: String,
    loading: Boolean,
    onPlayAll: (List<DiscoverItem>, String) -> Unit,
    onNextBatch: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        BiliWavePlayPillButton(
            text = "试听",
            enabled = items.isNotEmpty(),
            onClick = { onPlayAll(items, sourceLabel) },
        )
        TextButton(
            enabled = !loading,
            onClick = onNextBatch,
            modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
        ) {
            Text("换一批")
        }
    }
}

/**
 * Accessible horizontal-rail [NestedScrollConnection] (`BW-051`):
 * preserves native `userScrollEnabled = true` on [LazyRow] (full TalkBack `horizontalScrollAxisRange`
 * & `scrollBy` support) while resetting any open [BiliWaveSwipeActionRow] when horizontally scrolled.
 */
@Composable
private fun rememberFeaturedRailNestedScrollConnection(): NestedScrollConnection {
    val swipeCoordinator = LocalSwipeRowCoordinator.current
    return remember(swipeCoordinator) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && abs(available.x) > 0.5f) {
                    swipeCoordinator.resetAll()
                }
                return Offset.Zero
            }
        }
    }
}

/**
 * 发现结果列表：支持纯净封面 16:10 精选横滑卡、单行频道条、双区搜索结果、WebP 精准降采样、
 * Shimmer 骨架屏、独立首屏/翻页错误重试与确定性手势仲裁。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun DiscoverFeedList(
    state: BiliWaveUiState,
    actions: DiscoverScreenActions,
    items: List<DiscoverItem>,
    librarySearchMatches: List<TrackItem>,
    expandLibrarySearchMatches: Boolean,
    onToggleExpandLibrarySearchMatches: () -> Unit,
    onPlayLibraryTrack: (TrackItem) -> Unit,
    isRefreshing: Boolean,
    loadingMore: Boolean,
    libraryLookup: DiscoverLibraryLookup,
    pageError: String?,
    loadMoreError: String?,
    hasMore: Boolean,
    sourceLabel: String,
    listState: LazyListState,
    currentPlayingTrack: TrackItem?,
    isAudioPlaying: Boolean,
    onOpenDrawer: (DiscoverItem) -> Unit,
    onOpenUpManager: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onSwipeEndToStart: (DiscoverItem, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val density = LocalDensity.current
    val swipeCoordinator = LocalSwipeRowCoordinator.current
    val subTab = state.discoverSubTab
    val selectionMode = subTab == DiscoverSubTab.FAVORITES && state.favSelectionMode
    val visibleFavFolders = remember(state.favFolders, state.favCategoryFilter) {
        state.visibleFavFolders()
    }

    val featuredCoverWidthPx = with(density) { 210.dp.roundToPx() }
    val featuredCoverHeightPx = with(density) { 132.dp.roundToPx() }
    val rowCoverWidthPx = with(density) { 76.dp.roundToPx() }
    val rowCoverHeightPx = with(density) { 48.dp.roundToPx() }
    val trackThumbPx = with(density) { 48.dp.roundToPx() }

    val featuredRailState = rememberLazyListState()
    val favFolderRowState = rememberLazyListState()

    LaunchedEffect(state.favCategoryFilter) {
        if (visibleFavFolders.isNotEmpty()) {
            val targetIndex = favFolderScrollTargetIndex(visibleFavFolders, state)
            favFolderRowState.scrollToItem(targetIndex)
        }
    }

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            swipeCoordinator.resetAll()
        }
    }

    // Featured horizontal rail for the top 5 items on Recommend sub-tab when enough items exist.
    val showFeaturedRail = subTab == DiscoverSubTab.RECOMMEND && items.size >= 3
    val featuredItems = remember(items, showFeaturedRail) {
        if (showFeaturedRail) items.take(5) else emptyList()
    }
    val listItems = remember(items, showFeaturedRail) {
        if (showFeaturedRail) items.drop(featuredItems.size) else items
    }
    val visibleLibrarySearchMatches = remember(librarySearchMatches, expandLibrarySearchMatches) {
        if (expandLibrarySearchMatches) {
            librarySearchMatches
        } else {
            librarySearchMatches.take(LIBRARY_SEARCH_PREVIEW_LIMIT)
        }
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = if (subTab == DiscoverSubTab.RECOMMEND && items.isNotEmpty() && pageError == null) {
            actions.onNextDiscoverBatch
        } else {
            onRefresh
        },
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (subTab == DiscoverSubTab.RECOMMEND) {
                // Single-row compact channel LazyRow (32dp visual / 44dp touch target, never wraps).
                item(key = "recommend_channel_bar", contentType = "recommend_channel_bar") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = DiscoverRecommendMode.entries,
                            key = { mode -> "channel_${mode.name}" },
                            contentType = { "channel_chip" },
                        ) { mode ->
                            BiliWaveFilterChip(
                                text = mode.labelZh,
                                selected = state.discoverMode == mode,
                                onClick = { actions.onSelectDiscoverMode(mode) },
                            )
                        }
                    }
                }

                if (state.discoverMode == DiscoverRecommendMode.UPS) {
                    item(key = "recommend_up_bar", contentType = "recommend_up_bar") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                contentPadding = PaddingValues(end = 6.dp),
                            ) {
                                item(key = "up_all", contentType = "up_chip") {
                                    BiliWaveFilterChip(
                                        text = "全部(${state.settings.priorityUps.size})",
                                        selected = state.selectedUpMid == "all",
                                        horizontalPadding = 10.dp,
                                        onClick = { actions.onSelectUpFilter("all") },
                                    )
                                }
                                items(
                                    items = state.settings.priorityUps,
                                    key = { "up_${it.mid}" },
                                    contentType = { "up_chip" },
                                ) { up ->
                                    BiliWaveFilterChip(
                                        text = up.name.ifBlank { "UP ${up.mid}" },
                                        selected = state.selectedUpMid == up.mid.toString(),
                                        horizontalPadding = 10.dp,
                                        onClick = { actions.onSelectUpFilter(up.mid.toString()) },
                                    )
                                }
                                item(key = "up_manage", contentType = "up_action_chip") {
                                    BiliWaveFilterChip(
                                        text = "管理",
                                        selected = false,
                                        leadingIcon = Icons.Rounded.Add,
                                        horizontalPadding = 10.dp,
                                        onClick = onOpenUpManager,
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            BiliWaveFilterChip(
                                text = state.upSortOrder.labelZh,
                                selected = false,
                                leadingIcon = Icons.Rounded.SwapVert,
                                horizontalPadding = 10.dp,
                                onClick = {
                                    actions.onSelectUpSortOrder(
                                        if (state.upSortOrder == UpSortOrder.CLICK) {
                                            UpSortOrder.PUBDATE
                                        } else {
                                            UpSortOrder.CLICK
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
                // BW-091: hide the floating 「试听/换一批」 bar when items are empty or in error state.
                if (!showFeaturedRail && items.isNotEmpty()) {
                    item(key = "recommend_actions", contentType = "recommend_actions") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            RecommendActions(
                                items = items,
                                sourceLabel = sourceLabel,
                                loading = isRefreshing,
                                onPlayAll = actions.onPlayDiscoverAll,
                                onNextBatch = actions.onNextDiscoverBatch,
                            )
                        }
                    }
                }
            }

            if (subTab == DiscoverSubTab.FAVORITES) {
                val showCategoryControl = shouldShowFavCategoryControl(state.favFolders)
                val batchEntryPlacement = resolveFavBatchEntryPlacement(
                    hasFolders = state.favFolders.isNotEmpty(),
                    hasSubscribedFolders = showCategoryControl,
                    hasItems = items.isNotEmpty(),
                    selectionMode = state.favSelectionMode,
                    hasBatchAction = actions.onOpenBatchSubscribed != null,
                )
                if (state.favFolders.isNotEmpty()) {
                    item(key = "fav_category_bar", contentType = "fav_category_bar") {
                        FavFolderCategoryBar(
                            state = state,
                            onSelectCategory = actions.onSelectFavCategory,
                            onOpenBatchSubscribed = if (batchEntryPlacement == FavBatchEntryPlacement.CATEGORY_HEADER_TRAILING) {
                                actions.onOpenBatchSubscribed
                            } else {
                                null
                            },
                        )
                    }
                    if (visibleFavFolders.isEmpty()) {
                        item(key = "fav_category_empty", contentType = "fav_category_empty") {
                            FavCategoryEmptyRow(onShowAll = { actions.onSelectFavCategory(FavCategoryFilter.ALL) })
                        }
                    } else {
                        item(key = "fav_folder_bar", contentType = "fav_folder_bar") {
                            LazyRow(
                                state = favFolderRowState,
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(
                                    items = visibleFavFolders,
                                    key = { folder -> favFolderLazyKey(folder) },
                                    contentType = { "fav_folder_card" },
                                ) { folder ->
                                    FavFolderCard(
                                        folder = folder,
                                        selected = isFavFolderSelected(folder, state),
                                        enabled = !state.importingFavCollection,
                                        onClick = {
                                            if (actions.onSelectFavFolderItem != null) {
                                                actions.onSelectFavFolderItem.invoke(folder)
                                            } else {
                                                actions.onSelectFavFolder(folder.id)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (items.isNotEmpty() && !state.favSelectionMode) {
                    item(key = "fav_action_bar", contentType = "fav_action_bar") {
                        FavContentActionBar(
                            state = state,
                            onPlayAll = { actions.onPlayDiscoverAll(items, sourceLabel) },
                            onImportAll = actions.onImportCurrentFavFolderAll,
                            onPickSome = { actions.onToggleFavSelectionMode(true) },
                            onOpenBatchSubscribed = if (batchEntryPlacement == FavBatchEntryPlacement.CONTENT_ACTION_BAR) {
                                actions.onOpenBatchSubscribed
                            } else {
                                null
                            },
                        )
                    }
                } else if (
                    batchEntryPlacement == FavBatchEntryPlacement.EMPTY_FALLBACK_ROW &&
                    actions.onOpenBatchSubscribed != null
                ) {
                    item(key = "fav_batch_fallback_bar", contentType = "fav_batch_fallback_bar") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FavBatchImportTextButton(
                                enabled = !state.importingFavCollection,
                                onClick = actions.onOpenBatchSubscribed,
                            )
                        }
                    }
                }
            }

            if (subTab == DiscoverSubTab.SEARCH && state.hasSearched) {
                if (librarySearchMatches.isNotEmpty()) {
                    item(key = "search_library_header", contentType = "section_header") {
                        LibraryMatchesSectionHeader(
                            totalCount = librarySearchMatches.size,
                            expanded = expandLibrarySearchMatches,
                            onToggleExpand = onToggleExpandLibrarySearchMatches,
                        )
                    }
                    items(
                        items = visibleLibrarySearchMatches,
                        key = { track -> "search_lib_${track.id}" },
                        contentType = { "library_track_row" },
                    ) { track ->
                        val coverUrl = remember(track.cover, trackThumbPx) {
                            BiliImageHeaders.normalizeImageUrl(track.cover, trackThumbPx, trackThumbPx)
                        }
                        BiliWaveTrackRow(
                            title = track.title,
                            subtitle = formatLibraryTrackSubtitle(track),
                            coverUrl = coverUrl,
                            isPlayingCurrent = currentPlayingTrack?.id == track.id,
                            isAudioPlaying = isAudioPlaying,
                            isCached = BiliWaveViewModel.isTrackCachedForUi(track, state.cachedTrackKeys),
                            isFavorite = track.favorite,
                            onClick = { onPlayLibraryTrack(track) },
                        )
                    }
                    item(key = "search_online_header", contentType = "section_header") {
                        Text(
                            text = "B 站在线结果",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }

                item(key = "search_sort_bar", contentType = "search_sort_bar") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(
                            items = SearchSortOrder.entries,
                            key = { order -> "sort_${order.name}" },
                            contentType = { "sort_chip" },
                        ) { order ->
                            BiliWaveFilterChip(
                                text = order.labelZh,
                                selected = state.searchSortOrder == order,
                                onClick = { actions.onSelectSearchSortOrder(order) },
                            )
                        }
                    }
                }
            }

            // LD-12: Separate page-1 refresh error (retry -> onRefresh) from pagination error (retry -> onLoadMore).
            if (pageError != null && items.isNotEmpty()) {
                item(key = "inline_page_error_${subTab.name}", contentType = "inline_error") {
                    InlineDiscoverErrorRow(
                        message = BiliWaveViewModel.formatUserError("刷新失败", pageError),
                        onRetry = onRefresh,
                    )
                }
            }

            when {
                subTab == DiscoverSubTab.FAVORITES &&
                    !state.settings.hasCookie &&
                    items.isEmpty() -> {
                    item(key = "fav_login_state", contentType = "empty_state") {
                        DiscoverEmptyStateItem(
                            icon = Icons.Rounded.FolderSpecial,
                            iconTint = palette.accentInfo,
                            title = "登录查看个人收藏夹",
                            subtitle = "登录 B 站账号，试听或整套导入个人收藏夹与我追的合集",
                            primaryActionLabel = if (actions.onOpenDirectLogin != null) "扫码登录 B 站" else "前往设置登录",
                            onPrimaryAction = actions.onOpenDirectLogin ?: actions.onGoToSettingsLogin,
                            secondaryActionLabel = if (actions.onOpenDirectLogin != null) "前往设置" else null,
                            onSecondaryAction = if (actions.onOpenDirectLogin != null) actions.onGoToSettingsLogin else null,
                        )
                    }
                }

                items.isEmpty() && isRefreshing -> {
                    item(key = "skeleton_state_${subTab.name}", contentType = "skeleton") {
                        DiscoverSkeletonList(showFeaturedRail = subTab == DiscoverSubTab.RECOMMEND)
                    }
                }

                items.isEmpty() && pageError != null -> {
                    item(key = "error_state_${subTab.name}", contentType = "empty_state") {
                        DiscoverEmptyStateItem(
                            icon = Icons.Rounded.CloudOff,
                            iconTint = palette.accentError,
                            title = "网络连接或上游加载失败",
                            subtitle = pageError,
                            primaryActionLabel = "重新加载",
                            onPrimaryAction = onRefresh,
                        )
                    }
                }

                items.isEmpty() -> {
                    item(key = "empty_state_${subTab.name}", contentType = "empty_state") {
                        when (subTab) {
                            DiscoverSubTab.SEARCH -> DiscoverEmptyStateItem(
                                icon = Icons.Rounded.Search,
                                iconTint = palette.accentInfo,
                                title = if (state.hasSearched) "未找到匹配结果" else "搜索 B 站音乐",
                                subtitle = if (state.hasSearched) {
                                    "未找到相关 B 站音乐视频，可尝试简化歌名、歌手或直接输入 BV 号。"
                                } else {
                                    "输入歌曲名、歌手、UP 主或 BV 号，按键盘搜索键开始查找。"
                                },
                                primaryActionLabel = if (state.hasSearched && state.committedSearchQuery.isNotBlank()) {
                                    "重试搜索"
                                } else {
                                    null
                                },
                                onPrimaryAction = if (state.hasSearched && state.committedSearchQuery.isNotBlank()) {
                                    onRefresh
                                } else {
                                    null
                                },
                            )
                            DiscoverSubTab.FAVORITES -> {
                                val favEmpty = favEmptyStateCopy(state)
                                DiscoverEmptyStateItem(
                                    icon = Icons.Rounded.FolderSpecial,
                                    iconTint = palette.accentInfo,
                                    title = favEmpty.title,
                                    subtitle = favEmpty.subtitle,
                                    primaryActionLabel = favEmpty.primaryActionLabel,
                                    onPrimaryAction = onRefresh,
                                )
                            }
                            DiscoverSubTab.RECOMMEND -> {
                                val recEmpty = recommendEmptyStateCopy(state.discoverMode)
                                DiscoverEmptyStateItem(
                                    icon = Icons.Rounded.Explore,
                                    iconTint = palette.brandPrimary,
                                    title = recEmpty.title,
                                    subtitle = recEmpty.subtitle,
                                    primaryActionLabel = "刷新推荐",
                                    onPrimaryAction = onRefresh,
                                )
                            }
                        }
                    }
                }

                else -> {
                    if (showFeaturedRail && featuredItems.isNotEmpty()) {
                        item(key = "recommend_featured_rail", contentType = "featured_rail") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "精选推荐",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = palette.textPrimary,
                                    )
                                    RecommendActions(
                                        items = items,
                                        sourceLabel = sourceLabel,
                                        loading = isRefreshing,
                                        onPlayAll = actions.onPlayDiscoverAll,
                                        onNextBatch = actions.onNextDiscoverBatch,
                                    )
                                }
                                val featuredRailConnection = rememberFeaturedRailNestedScrollConnection()
                                LazyRow(
                                    state = featuredRailState,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .nestedScroll(featuredRailConnection),
                                ) {
                                    items(
                                        items = featuredItems,
                                        key = { "featured_${it.bvid}_${it.cid}" },
                                        contentType = { "featured_card" },
                                    ) { item ->
                                        val inLibrary = libraryLookup[item] != null
                                        val featuredCoverUrl = remember(
                                            item.cover,
                                            featuredCoverWidthPx,
                                            featuredCoverHeightPx,
                                        ) {
                                            BiliImageHeaders.normalizeImageUrl(
                                                item.cover,
                                                featuredCoverWidthPx,
                                                featuredCoverHeightPx,
                                            )
                                        }
                                        // D-03 = Option A: pure cover + bottom-right duration/multi-P badge,
                                        // +/✓ below cover invokes the exact same onAddItem semantics as list rows.
                                        BiliWaveFeaturedMediaCard(
                                            inLibrary = inLibrary,
                                            isImporting = item.identityKey() in state.importingDiscoverKeys,
                                            onMore = null,
                                            onAdd = { actions.onAddDiscoverItem(item) },
                                            title = item.title,
                                            subtitle = formatDiscoverRowMeta(item).ifBlank { item.artist },
                                            coverUrl = featuredCoverUrl,
                                            durationLabel = item.duration.takeIf { it > 0L }
                                                ?.let { formatMs(it * 1000L) },
                                            multiPartLabel = extractMultiPartBadge(item),
                                            isPlaying = isDiscoverItemPlaying(item, currentPlayingTrack),
                                            isAudioPlaying = isAudioPlaying,
                                            onClick = { actions.onPlayDiscoverItem(item, items, sourceLabel) },
                                            onLongClick = { onOpenDrawer(item) },
                                        )
                                    }
                                }
                                if (listItems.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "更多音乐",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = palette.textPrimary,
                                    )
                                }
                            }
                        }
                    }

                    // AU-11: Stable key without positional index.
                    items(
                        items = listItems,
                        key = { item -> "${subTab.name}_${item.bvid}_${item.cid}" },
                        contentType = { if (selectionMode) "discover_item_select" else "discover_item" },
                    ) { item ->
                        val inLibrary = libraryLookup[item] != null
                        val isPlaying = isDiscoverItemPlaying(item, currentPlayingTrack)
                        val isImporting = item.identityKey() in state.importingDiscoverKeys
                        val durationLabel = item.duration.takeIf { it > 0L }?.let { formatMs(it * 1000L) }
                        val showUpBadge = item.tag.contains("精选") || item.tag.contains("优先")
                        val rowCoverUrl = remember(item.cover, rowCoverWidthPx, rowCoverHeightPx) {
                            BiliImageHeaders.normalizeImageUrl(
                                item.cover,
                                rowCoverWidthPx,
                                rowCoverHeightPx,
                            )
                        }

                        if (selectionMode) {
                            BiliWaveMediaRow(
                                title = item.title,
                                subtitle = formatDiscoverRowMeta(item),
                                coverUrl = rowCoverUrl,
                                durationLabel = durationLabel,
                                inLibrary = inLibrary,
                                isPlaying = isPlaying,
                                isAudioPlaying = isAudioPlaying,
                                isImporting = isImporting,
                                showSelectedUpBadge = showUpBadge,
                                selectionMode = true,
                                selected = item.identityKey() in state.favSelectedKeys,
                                onPlay = {},
                                onAdd = {},
                                onMore = {},
                                onToggleSelect = { actions.onToggleFavItemSelected(item) },
                                onLongClick = null,
                            )
                        } else {
                            val rowKey = "discover_${subTab.name}_${item.bvid}_${item.cid}"
                            BiliWaveSwipeActionRow(
                                rowKey = rowKey,
                                onSwipeActive = actions.onSwipeActive,
                                startToEnd = SwipeAction(
                                    "下一首试听", Icons.Rounded.SkipNext, palette.accentInfo,
                                ) { actions.onPlayNextDiscoverItem(item) },
                                endToStart = SwipeAction(
                                    if (inLibrary) "加入歌单" else "加入曲库",
                                    if (inLibrary) Icons.AutoMirrored.Rounded.PlaylistAdd else Icons.Rounded.Add,
                                    if (inLibrary) palette.accentInfo else palette.accentSuccess,
                                ) { onSwipeEndToStart(item, inLibrary) },
                            ) {
                                BiliWaveMediaRow(
                                    title = item.title,
                                    subtitle = formatDiscoverRowMeta(item),
                                    coverUrl = rowCoverUrl,
                                    durationLabel = durationLabel,
                                    inLibrary = inLibrary,
                                    isPlaying = isPlaying,
                                    isAudioPlaying = isAudioPlaying,
                                    isImporting = isImporting,
                                    showSelectedUpBadge = showUpBadge,
                                    selectionMode = false,
                                    selected = false,
                                    onPlay = { actions.onPlayDiscoverItem(item, items, sourceLabel) },
                                    onAdd = { actions.onAddDiscoverItem(item) },
                                    onMore = { onOpenDrawer(item) },
                                    onToggleSelect = {},
                                    onLongClick = { onOpenDrawer(item) },
                                )
                            }
                        }
                    }
                }
            }

            if (items.isNotEmpty()) {
                item(
                    key = "load_more_footer_${subTab.name}",
                    contentType = "load_more_footer",
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            loadingMore -> CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = palette.accentInfo,
                                modifier = Modifier.size(24.dp),
                            )
                            loadMoreError != null -> InlineDiscoverErrorRow(
                                message = "加载更多失败：$loadMoreError",
                                onRetry = onLoadMore,
                            )
                            hasMore -> Text(
                                text = "继续上滑自动加载更多",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textMuted,
                            )
                            else -> Text(
                                text = "已到底部",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineDiscoverErrorRow(
    message: String,
    onRetry: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Surface(
        shape = RoundedCornerShape(BiliWaveRadius.Sm),
        color = palette.surfaceBase,
        border = BorderStroke(0.75.dp, palette.accentError.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = palette.accentError,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = palette.accentError,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
            ) {
                Text("重试")
            }
        }
    }
}

/** 统一空态包装：复用共享 [BiliWaveEmptyState]（内部使用 BiliWavePrimaryButton / BiliWaveSecondaryButton）。 */
@Composable
private fun DiscoverEmptyStateItem(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    BiliWaveEmptyState(
        icon = icon,
        iconTint = iconTint,
        title = title,
        subtitle = subtitle,
        primaryActionLabel = primaryActionLabel,
        onPrimaryAction = onPrimaryAction,
        secondaryActionLabel = secondaryActionLabel,
        onSecondaryAction = onSecondaryAction,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 52.dp),
    )
}

private fun formatPlayCount(count: Long): String = when {
    count <= 0L -> ""
    count >= 100_000_000L -> String.format(Locale.US, "%.1f亿播放", count / 100_000_000.0)
    count >= 10_000L -> String.format(Locale.US, "%.1f万播放", count / 10_000.0)
    else -> "${count}播放"
}

private fun readClipboardText(context: Context): String? = runCatching {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
}.getOrNull()

private fun openExternalUrl(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/**
 * 收藏夹 Tab 的「文件夹/分类」控制行（D-03=A2）：
 * - 存在追更项时，[BiliWaveSegmentedControl] 满宽独占，零同排按钮挤压；
 * - 无追更项时显示轻标题「我的收藏夹」，仅当下方操作行不展示时在右侧承接「批量导合集」。
 */
@Composable
private fun FavFolderCategoryBar(
    state: BiliWaveUiState,
    onSelectCategory: (FavCategoryFilter) -> Unit,
    onOpenBatchSubscribed: (() -> Unit)?,
) {
    val palette = BiliWaveTheme.colors
    val showControl = shouldShowFavCategoryControl(state.favFolders)
    val options = remember(state.favFolders) { favCategoryOptions(state.favFolders) }
    if (showControl) {
        BiliWaveSegmentedControl(
            options = options.map { it.second },
            selectedIndex = options.indexOfFirst { it.first == state.favCategoryFilter }.coerceAtLeast(0),
            onSelect = { idx -> onSelectCategory(options[idx].first) },
            compact = true,
            enabled = !state.importingFavCollection,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "我的收藏夹",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (onOpenBatchSubscribed != null) {
                Spacer(modifier = Modifier.width(4.dp))
                FavBatchImportTextButton(
                    enabled = !state.importingFavCollection,
                    onClick = onOpenBatchSubscribed,
                )
            }
        }
    }
}

@Composable
private fun FavBatchImportTextButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
    ) {
        Text(
            text = "批量导合集",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun FavCategoryEmptyRow(onShowAll: () -> Unit) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "该分类下暂无收藏夹或合集",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textMuted,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onShowAll,
            modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
        ) {
            Text("查看全部", maxLines = 1)
        }
    }
}

/** 复合键文件夹卡片：合集/订阅角标 + 标题；次行 `UP 主 · N 首` 或「已失效」（整卡 alpha 0.5）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavFolderCard(
    folder: FavFolderItem,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Surface(
        shape = RoundedCornerShape(BiliWaveRadius.Md),
        color = if (selected) palette.brandSoftContainer else palette.surfaceBase,
        border = BorderStroke(
            width = if (selected) 1.dp else 0.75.dp,
            color = if (selected) palette.brandPrimary else palette.borderHairline,
        ),
        shadowElevation = if (selected) 0.dp else palette.cardElevation,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .alpha(if (folder.invalid) 0.5f else 1f)
            .widthIn(min = 112.dp, max = 180.dp)
            .heightIn(min = 64.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FolderKindBadge(folder = folder)
                Text(
                    text = folder.title.ifBlank { "未命名收藏夹" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) palette.onBrandSoft else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = favFolderSubtitle(folder),
                style = BiliWaveTextStyles.numericLabel,
                color = if (selected) palette.onBrandSoft.copy(alpha = 0.82f) else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 当前歌单内容层（D-03=A2）：左侧「试听全部」+「导入曲库」（2 选 1 轻菜单：
 * 「导入当前全部（共 N 首）」/「挑几首导入」），右侧轻文字入口「批量导合集」。
 */
@Composable
private fun FavContentActionBar(
    state: BiliWaveUiState,
    onPlayAll: () -> Unit,
    onImportAll: () -> Unit,
    onPickSome: () -> Unit,
    onOpenBatchSubscribed: (() -> Unit)?,
) {
    val palette = BiliWaveTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }
    val busy = state.importingFavCollection || state.isImportingFavBatch
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BiliWavePlayPillButton(
            text = "试听全部",
            onClick = onPlayAll,
            enabled = !state.importingFavCollection,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box {
            BiliWaveFilterChip(
                text = if (state.importingFavCollection) "整套导入中…" else "导入曲库",
                selected = false,
                leadingIcon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                enabled = !busy,
                onClick = { menuExpanded = true },
            )
            DropdownMenu(
                expanded = menuExpanded && !busy,
                onDismissRequest = { menuExpanded = false },
                shape = RoundedCornerShape(BiliWaveRadius.Md),
                containerColor = palette.surfaceElevated,
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = favImportAllMenuLabel(state),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                    },
                    enabled = canImportCurrentFavFolderAll(state),
                    onClick = {
                        menuExpanded = false
                        onImportAll()
                    },
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "挑几首导入",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onPickSome()
                    },
                )
            }
        }
        if (state.importingFavCollection) {
            Spacer(modifier = Modifier.width(6.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = palette.brandPrimary,
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        if (onOpenBatchSubscribed != null) {
            FavBatchImportTextButton(
                enabled = !state.importingFavCollection,
                onClick = onOpenBatchSubscribed,
            )
        }
    }
}
