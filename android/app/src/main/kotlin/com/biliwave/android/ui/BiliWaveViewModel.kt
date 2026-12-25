package com.biliwave.android.ui

import android.app.Application
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.biliwave.android.BiliWaveApplication
import com.biliwave.android.BuildConfig
import com.biliwave.android.CoreInitState
import com.biliwave.android.core.BiliAuthDeepLinkHelper
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.AuthSessionCoordinator
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.DiscoverRecommendMode
import com.biliwave.android.core.FavCategoryFilter
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.FavFolderKind
import com.biliwave.android.core.LibraryCollectionGrouper
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryDisplayEntry
import com.biliwave.android.core.LibraryFilterTab
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.LibraryImportMode
import com.biliwave.android.core.LibraryMutationQueue
import com.biliwave.android.core.LyricSearchResult
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.QrLoginState
import com.biliwave.android.core.QrLoginStatus
import com.biliwave.android.core.ResolveInputOutcome
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.ResolvedSeasonData
import com.biliwave.android.core.SettingsPatch
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.core.ShareUrlExtractor
import com.biliwave.android.core.SearchSortOrder
import com.biliwave.android.core.TrackImportInput
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.UniffiCoreGateway
import com.biliwave.android.core.UpdateCheckInfo
import com.biliwave.android.core.UpSortOrder
import com.biliwave.android.core.QueueModeOverride
import com.biliwave.android.core.cleanSongTitle
import com.biliwave.android.core.DiscoverLibraryLookup
import com.biliwave.android.core.LibrarySanitizer
import com.biliwave.android.core.LibrarySnapshot
import com.biliwave.android.core.findLibraryTrackFor
import com.biliwave.android.core.lyricsTitle
import com.biliwave.android.core.playbackLyrics
import com.biliwave.android.core.identityKey
import com.biliwave.android.core.previewTrackId
import com.biliwave.android.core.toImportInput
import com.biliwave.android.core.toPreviewTrackItem
import com.biliwave.android.playback.CollectionProgressStore
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.playback.QueueSource
import com.biliwave.android.playback.QueueSourceType
import com.biliwave.android.playback.SleepTimerOption
import com.biliwave.android.playback.SleepTimerState
import com.biliwave.android.playback.StreamHeaderRegistry
import com.biliwave.android.playback.StreamResolutionRegistry
import com.biliwave.android.ui.components.NoticeTone
import com.biliwave.android.ui.components.ToastNotice
import com.biliwave.android.ui.components.ToastNoticePolicy
import com.biliwave.android.ui.theme.AppThemeMode
import com.biliwave.android.ui.theme.ThemePreferenceState
import com.biliwave.android.update.UpdateDownloadResult
import com.biliwave.android.update.UpdateDownloadState
import com.biliwave.android.update.UpdateInstallLaunchResult
import com.biliwave.android.update.UpdateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class MainTab(val labelZh: String) {
    LIBRARY("曲库"),
    DISCOVER("发现"),
    PLAYLISTS("歌单"),
    SETTINGS("设置"),
}

enum class DiscoverSubTab(val labelZh: String) {
    RECOMMEND("推荐"),
    FAVORITES("收藏夹"),
    SEARCH("搜索"),
}

enum class LibrarySortOrder(val labelZh: String) {
    ADDED_DESC("最近添加"),
    PLAY_COUNT_DESC("最多播放"),
    TITLE_ASC("歌名 A-Z"),
    DURATION_DESC("时长从长到短");

    companion object {
        fun fromName(name: String?): LibrarySortOrder =
            entries.firstOrNull { it.name == name } ?: ADDED_DESC
    }
}

/** Validates trim range seconds; 0 (or negative) `trimEnd` means play to the full ending. */
fun isValidTrimRange(trimStart: Double, trimEnd: Double): Boolean =
    trimStart.isFinite() &&
        trimEnd.isFinite() &&
        trimStart >= 0.0 &&
        (trimEnd <= 0.0 || trimEnd > trimStart + 0.5)

/**
 * Testable batch library operations shared by Library and Playlists multi-select mode.
 * UI/ViewModel layers handle snapshots, queue sync and user feedback around these calls.
 */
object LibraryBatchOps {
    suspend fun addTracksToPlaylist(
        gateway: BiliWaveCoreGateway,
        playlistId: String,
        trackIds: List<String>,
    ) {
        if (trackIds.isEmpty()) return
        val snapshot = gateway.loadLibrary()
        val playlist = snapshot.playlists.firstOrNull { it.id == playlistId }
            ?: throw IllegalArgumentException("歌单不存在")
        val nextIds = BiliWaveViewModel.playlistTrackIdsAfterBatchAdd(playlist.trackIds, trackIds)
        gateway.updatePlaylist(playlistId, trackIds = nextIds)
    }

    suspend fun createPlaylistWithTracks(
        gateway: BiliWaveCoreGateway,
        name: String,
        trackIds: List<String>,
    ) {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "歌单名称不能为空" }
        if (trackIds.isEmpty()) return
        gateway.createPlaylist(clean, trackIds.distinct())
    }

    suspend fun favoriteTracks(
        gateway: BiliWaveCoreGateway,
        trackIds: List<String>,
        favorite: Boolean = true,
    ) {
        trackIds.distinct().forEach { id ->
            gateway.patchTrack(id, TrackPatch(favorite = favorite))
        }
    }

    suspend fun deleteTracks(
        gateway: BiliWaveCoreGateway,
        trackIds: List<String>,
    ) {
        trackIds.distinct().forEach { id -> gateway.deleteTrack(id) }
    }

    suspend fun removeTracksFromPlaylist(
        gateway: BiliWaveCoreGateway,
        playlistId: String,
        trackIds: List<String>,
    ) {
        if (trackIds.isEmpty()) return
        val snapshot = gateway.loadLibrary()
        val playlist = snapshot.playlists.firstOrNull { it.id == playlistId }
            ?: throw IllegalArgumentException("歌单不存在")
        val nextIds = BiliWaveViewModel.playlistTrackIdsAfterBatchRemove(playlist.trackIds, trackIds.toSet())
        gateway.updatePlaylist(playlistId, trackIds = nextIds)
    }

    suspend fun reorderPlaylistTrack(
        gateway: BiliWaveCoreGateway,
        playlistId: String,
        fromIndex: Int,
        toIndex: Int,
    ): PlaylistItem {
        val snapshot = gateway.loadLibrary()
        val playlist = snapshot.playlists.firstOrNull { it.id == playlistId }
            ?: throw IllegalArgumentException("歌单不存在")
        val nextIds = BiliWaveViewModel.reorderPlaylistTrackIds(playlist.trackIds, fromIndex, toIndex)
        if (nextIds == playlist.trackIds) return playlist
        return gateway.updatePlaylist(playlistId, trackIds = nextIds)
    }
}

/**
 * State for the "Batch Import Subscribed Collections / Favorite Folders" bottom sheet (Decision A-04).
 */
data class BatchSubscribedUiState(
    val visible: Boolean = false,
    val isLoadingFolders: Boolean = false,
    val categoryFilter: FavCategoryFilter = FavCategoryFilter.COLLECTED,
    val searchQuery: String = "",
    val selectedKeys: Set<String> = emptySet(),
    val groupAsCollection: Boolean = true,
    val createPlaylist: Boolean = false,
    val running: Boolean = false,
    val cancelRequested: Boolean = false,
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val currentTitle: String = "",
    val importedTracksCount: Int = 0,
    val skippedOrFailedNames: List<String> = emptyList(),
    val summaryMessage: String? = null,
)

data class BiliWaveUiState(
    val selectedTab: MainTab = MainTab.LIBRARY,
    val tracks: List<TrackItem> = emptyList(),
    val playlists: List<PlaylistItem> = emptyList(),
    val settings: SettingsViewData = SettingsViewData(),
    val cacheStats: CacheStatsData = CacheStatsData(),
    val cachedTrackKeys: Set<String> = emptySet(),
    val backendName: String = "",
    val degradedFromCorrupt: Boolean = false,
    val corruptBackupPath: String? = null,
    val favoritesOnly: Boolean = false,
    val cachedOnly: Boolean = false,
    val libraryFilterTab: LibraryFilterTab = LibraryFilterTab.ALL,
    val librarySearchQuery: String = "",
    val librarySortOrder: LibrarySortOrder = LibrarySortOrder.ADDED_DESC,
    val reversedCollectionKeys: Set<String> = emptySet(),
    val pendingExpandCollectionKey: String? = null,
    // Discover / Search / Favorites with pagination, loading & error states (A-12)
    val discoverSubTab: DiscoverSubTab = DiscoverSubTab.RECOMMEND,
    val discoverItems: List<DiscoverItem> = emptyList(),
    val discoverPage: Int = 1,
    val isLoadingDiscover: Boolean = false,
    val isLoadingMoreDiscover: Boolean = false,
    val isAddingPriorityUp: Boolean = false,
    val priorityUpAddedCount: Long = 0,
    val priorityUpError: String? = null,
    val hasMoreDiscover: Boolean = true,
    val discoverError: String? = null,
    val discoverLoadMoreError: String? = null,
    val importingDiscoverKeys: Set<String> = emptySet(),
    val discoverMode: DiscoverRecommendMode = DiscoverRecommendMode.UPS,
    val selectedUpMid: String = "all",
    val upSortOrder: UpSortOrder = UpSortOrder.CLICK,
    val searchQuery: String = "",
    val committedSearchQuery: String = "",
    val searchResults: List<DiscoverItem> = emptyList(),
    val searchPage: Int = 1,
    val hasSearched: Boolean = false,
    val isSearching: Boolean = false,
    val isLoadingMoreSearch: Boolean = false,
    val searchLoadMoreError: String? = null,
    val hasMoreSearch: Boolean = false,
    val searchError: String? = null,
    val searchSortOrder: SearchSortOrder = SearchSortOrder.TOTALRANK,
    val searchHistory: List<String> = emptyList(),
    val favFolders: List<FavFolderItem> = emptyList(),
    val selectedFavFolderId: Long? = null,
    val selectedFavFolderKey: String? = null,
    val favCategoryFilter: FavCategoryFilter = FavCategoryFilter.ALL,
    val favItems: List<DiscoverItem> = emptyList(),
    val favPage: Int = 1,
    val isLoadingFav: Boolean = false,
    val isLoadingMoreFav: Boolean = false,
    val favLoadMoreError: String? = null,
    val isImportingFavBatch: Boolean = false,
    val importingFavCollection: Boolean = false,
    val hasMoreFav: Boolean = false,
    val favError: String? = null,
    val favSelectionMode: Boolean = false,
    val favSelectedKeys: Set<String> = emptySet(),
    val batchSubscribed: BatchSubscribedUiState = BatchSubscribedUiState(),
    // Import dialog (manual or via ACTION_SEND share intent)
    val showImportDialog: Boolean = false,
    val importAutoPlay: Boolean = false,
    val importInputText: String = "",
    val resolvedCandidates: List<ResolvedBiliCandidate> = emptyList(),
    val resolveInputOutcome: ResolveInputOutcome? = null,
    val previewUseSeason: Boolean = false,
    val resolveSessionId: Long = 0L,
    val isResolving: Boolean = false,
    val importErrorMessage: String? = null,
    // Lyrics search & custom editor
    val lyricSearchResults: List<LyricSearchResult> = emptyList(),
    val isSearchingLyrics: Boolean = false,
    // Auth modals
    val qrLoginState: QrLoginState? = null,
    val isCreatingQr: Boolean = false,
    val showQrDialog: Boolean = false,
    val showCookieDialog: Boolean = false,
    val isSubmittingCookie: Boolean = false,
    val cookieLoginError: String? = null,
    // Library JSON export/import modal
    val showExportImportDialog: Boolean = false,
    val exportedLibraryJson: String = "",
    val pendingBackup: BackupPreview? = null,
    val isImportingBackup: Boolean = false,
    val backupImportError: String? = null,
    // Fullscreen player & shared queue sheet
    val showNowPlayingSheet: Boolean = false,
    val showQueueSheet: Boolean = false,
    // In-app update check & APK download state (Batch U3)
    val autoCheckUpdate: Boolean = true,
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateCheckInfo? = null,
    val showUpdateDialog: Boolean = false,
)

/**
 * One-shot UI event carrying a strictly monotonic [seq] (`§5.1` L5) so two identical notices are
 * never swallowed by `distinctUntilChanged` and can each restart the auto-dismiss timer.
 */
data class UiEvent(
    val seq: Long,
    val notice: ToastNotice,
)

/**
 * Independent 5-second undo banner (`D-05`, `L-08`): never displaced by a normal toast, and
 * backed by an explicit snapshot closure so queue deletion / queue clear / playlist removal can
 * restore the exact original state.
 */
data class UndoBannerState(
    val token: Long,
    val message: String,
    val actionLabel: String = "撤销",
    val expiresAtMs: Long = System.currentTimeMillis() + UNDO_BANNER_WINDOW_MS,
) {
    companion object {
        const val UNDO_BANNER_WINDOW_MS = 5_000L
    }
}

/** Maps ViewModel's [UndoBannerState] into the UI component's independent undo banner model. */
fun UndoBannerState.toComponentState(): com.biliwave.android.ui.components.UndoBannerState =
    com.biliwave.android.ui.components.UndoBannerState(
        id = token,
        message = message,
        actionLabel = actionLabel,
        durationMs = UndoBannerState.UNDO_BANNER_WINDOW_MS,
    )

/** Precomputed `trackId -> collection membership` used by progress persistence without scans. */
data class CollectionMembership(
    val collectionKey: String,
    val orderedTracks: List<TrackItem>,
)

class BackupPreview private constructor(val json: String, val tracks: Int, val playlists: Int) {
    companion object {
        fun parse(raw: String): BackupPreview {
            val root = LibrarySanitizer.json.parseToJsonElement(raw).jsonObject
            val tracks = root["tracks"] as? JsonArray ?: error("缺少曲目列表")
            require(root["playlists"] is JsonArray)
            val stripped = JsonArray(tracks.map { JsonObject(it.jsonObject - "local_path") })
            val json = JsonObject(root + ("tracks" to stripped)).toString()
            val document = LibrarySanitizer.parseSanitizedImport(json)
            return BackupPreview(json, document.tracks.size, document.playlists.size)
        }
    }
}

internal fun BiliWaveUiState.clearedSearch() = copy(
    searchQuery = "",
    committedSearchQuery = "",
    isLoadingMoreSearch = false,
    searchLoadMoreError = null,
    searchResults = emptyList(),
    searchPage = 1,
    hasSearched = false,
    isSearching = false,
    hasMoreSearch = false,
    searchError = null,
)

internal fun BiliWaveUiState.withTracks(next: List<TrackItem>): BiliWaveUiState =
    if (libraryFilterTab == LibraryFilterTab.COLLECTIONS && !LibraryCollectionGrouper.hasAnyCollections(next)) {
        copy(tracks = next, libraryFilterTab = LibraryFilterTab.ALL)
    } else {
        copy(tracks = next)
    }

internal fun BiliWaveUiState.selectedFavFolder(): FavFolderItem? {
    val key = selectedFavFolderKey
    if (!key.isNullOrBlank()) {
        favFolders.firstOrNull { it.compositeKey == key }?.let { return it }
    }
    val id = selectedFavFolderId ?: return null
    return favFolders.firstOrNull { it.id == id }
}

fun BiliWaveUiState.visibleFavFolders(): List<FavFolderItem> =
    BiliWaveViewModel.filterFavFolders(favFolders, favCategoryFilter)

fun BiliWaveUiState.visibleBatchSubscribedFolders(): List<FavFolderItem> =
    BiliWaveViewModel.filterFavFolders(
        folders = favFolders,
        category = batchSubscribed.categoryFilter,
        searchQuery = batchSubscribed.searchQuery,
    )

internal fun BiliWaveUiState.resetAccountContent() = copy(
    favFolders = emptyList(),
    selectedFavFolderId = null,
    selectedFavFolderKey = null,
    favCategoryFilter = FavCategoryFilter.ALL,
    favItems = emptyList(),
    favPage = 1,
    hasMoreFav = false,
    favError = null,
    favLoadMoreError = null,
    favSelectedKeys = emptySet(),
    favSelectionMode = false,
    isLoadingFav = false,
    isSubmittingCookie = false,
    isLoadingMoreFav = false,
    isImportingFavBatch = false,
    importingFavCollection = false,
    batchSubscribed = BatchSubscribedUiState(),
    showQrDialog = false,
    qrLoginState = null,
    isCreatingQr = false,
    discoverItems = emptyList(),
    discoverPage = 1,
    hasMoreDiscover = false,
    discoverError = null,
    discoverLoadMoreError = null,
    isLoadingDiscover = false,
    isLoadingMoreDiscover = false,
)

internal fun BiliWaveUiState.appendFavoritePage(
    folderId: Long,
    items: List<DiscoverItem>,
    page: Int,
    hasMore: Boolean,
): BiliWaveUiState {
    if (folderId != selectedFavFolderId || page != favPage + 1) return this
    val keys = favItems.mapTo(hashSetOf()) { it.identityKey() }
    val fresh = items.filter { keys.add(it.identityKey()) }
    return copy(
        favItems = favItems + fresh,
        favPage = page,
        isLoadingMoreFav = false,
        hasMoreFav = hasMore && fresh.isNotEmpty(),
        favLoadMoreError = null,
    )
}

internal fun BiliWaveUiState.appendFavoritePageByKey(
    folderKey: String,
    items: List<DiscoverItem>,
    page: Int,
    hasMore: Boolean,
): BiliWaveUiState {
    if (folderKey != selectedFavFolderKey || page != favPage + 1) return this
    val keys = favItems.mapTo(hashSetOf()) { it.identityKey() }
    val fresh = items.filter { keys.add(it.identityKey()) }
    return copy(
        favItems = favItems + fresh,
        favPage = page,
        isLoadingMoreFav = false,
        hasMoreFav = hasMore && fresh.isNotEmpty(),
        favLoadMoreError = null,
    )
}

internal fun TrackItem.collectionRenamePatch(clean: String) =
    TrackPatch(album = clean, collectionTitle = collectionTitle?.let { clean })

internal fun PlaylistItem.duplicateMessage(trackId: String): String? =
    if (trackId in trackIds) "已在歌单「$name」中" else null

/** Incrementally replaces one playlist row without reloading `library.json` (`L-01`). */
internal fun List<PlaylistItem>.withPlaylistMutation(updated: PlaylistItem): List<PlaylistItem> =
    if (none { it.id == updated.id }) this else map { if (it.id == updated.id) updated else it }

internal suspend fun LibrarySnapshot.syncImportedSettings(
    updateCache: suspend (Boolean, Long) -> Unit,
    syncTracks: (List<TrackItem>) -> Unit,
    setMode: (PlayMode) -> Unit,
) {
    StreamResolutionRegistry.clear()
    updateCache(settings.autoCache, settings.maxCacheMB)
    syncTracks(tracks)
    setMode(PlayMode.fromWire(settings.playMode))
}

internal fun BiliWaveUiState.withLibrarySnapshot(
    snapshot: LibrarySnapshot,
    cacheStats: CacheStatsData = snapshot.cacheStats,
    backendName: String = this.backendName,
): BiliWaveUiState =
    withTracks(snapshot.tracks).copy(
        playlists = snapshot.playlists,
        settings = snapshot.settings,
        cacheStats = cacheStats,
        backendName = backendName,
        degradedFromCorrupt = snapshot.degradedFromCorrupt,
        corruptBackupPath = snapshot.corruptBackupPath,
    )

internal fun BiliWaveUiState.afterBackupImport(snapshot: LibrarySnapshot) =
    withTracks(snapshot.tracks).copy(
        playlists = snapshot.playlists,
        settings = snapshot.settings,
        degradedFromCorrupt = snapshot.degradedFromCorrupt,
        corruptBackupPath = snapshot.corruptBackupPath,
        showExportImportDialog = false,
        pendingBackup = null,
        exportedLibraryJson = "",
        isImportingBackup = false,
        backupImportError = null,
    )

@OptIn(FlowPreview::class)
class BiliWaveViewModel(application: Application) : AndroidViewModel(application) {

    private val app: BiliWaveApplication = application as BiliWaveApplication
    val gateway: BiliWaveCoreGateway get() = app.gateway
    val playbackController: PlaybackController get() = app.playbackController
    private val mediaCacheManager: MediaCacheManager get() = app.mediaCacheManager
    private val updateManager: UpdateManager by lazy { UpdateManager(app) }
    private val collectionProgressStore: CollectionProgressStore get() = app.collectionProgressStore
    private val libraryMutations: LibraryMutationQueue by lazy { LibraryMutationQueue(gateway) }
    private val authSession: AuthSessionCoordinator by lazy {
        AuthSessionCoordinator(
            gateway = gateway,
            clearCredentials = { runCatching { app.credentialStore.clearAll() } },
            authMutex = authMutex,
        )
    }
    private val discoverPrefs by lazy {
        app.getSharedPreferences("biliwave_discover_prefs", Context.MODE_PRIVATE)
    }
    @Volatile
    private var collectionMembershipByTrackId: Map<String, CollectionMembership> = emptyMap()

    private val _collectionProgressMap = MutableStateFlow<Map<String, CollectionProgress>>(emptyMap())
    val collectionProgressMap: StateFlow<Map<String, CollectionProgress>> = _collectionProgressMap.asStateFlow()

    private val _undoBannerState = MutableStateFlow<UndoBannerState?>(null)
    val undoBannerState: StateFlow<UndoBannerState?> = _undoBannerState.asStateFlow()

    /** In-app update download progress isolated from the shell UI state (`§5.1` L4). */
    private val _downloadProgressState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadProgressState: StateFlow<UpdateDownloadState> = _downloadProgressState.asStateFlow()

    /** Monotonic UI feedback stream so identical notices still emit (`noticeSeq`). */
    private val _uiEvents = MutableSharedFlow<UiEvent>(extraBufferCapacity = 64)
    val uiEvents: SharedFlow<UiEvent> = _uiEvents.asSharedFlow()
    private val noticeSeq = AtomicLong(0L)

    private val undoActions = LinkedHashMap<Long, () -> Unit>()
    private var undoDismissJob: Job? = null
    private val playlistReorderCoordinator by lazy {
        PlaylistReorderCoordinator(
            scope = viewModelScope,
            commitOrder = { playlistId, trackIds ->
                libraryMutations.updatePlaylistTracks(playlistId, trackIds).playlist
            },
        )
    }
    private val trackFavoriteCoordinator by lazy {
        TrackFavoriteCoordinator(libraryMutations)
    }

    val initState: StateFlow<CoreInitState> = app.initState
    val playbackState: StateFlow<PlaybackUiState> get() = playbackController.state
    val playbackProgress: StateFlow<PlaybackProgressState> get() = playbackController.progressState
    val sleepTimerState: StateFlow<SleepTimerState> get() = playbackController.sleepTimerState
    val themePreference: StateFlow<ThemePreferenceState> get() = app.themePreferences.state

    fun setThemeMode(mode: AppThemeMode) {
        app.themePreferences.setThemeMode(mode)
    }

    fun setListSwipeGesturesEnabled(enabled: Boolean) {
        app.themePreferences.setListSwipeGesturesEnabled(enabled)
    }

    fun setDynamicColor(enabled: Boolean) {
        app.themePreferences.setDynamicColor(enabled)
    }

    private val _uiState = MutableStateFlow(BiliWaveUiState())
    val uiState: StateFlow<BiliWaveUiState> = _uiState.asStateFlow()

    private var qrCreateJob: Job? = null
    private var qrPollJob: Job? = null
    private val qrPollInFlight = AtomicBoolean(false)
    private var discoverJob: Job? = null
    private val discoverRequestId = AtomicLong(0L)
    private var searchJob: Job? = null
    private val searchRequestId = AtomicLong(0L)
    private var favJob: Job? = null
    private val favRequestId = AtomicLong(0L)
    private var resolveJob: Job? = null
    private val resolveRequestId = AtomicLong(0L)
    private var lyricSearchJob: Job? = null
    private val lyricSearchRequestId = AtomicLong(0L)
    private var autoUpdateJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var pendingShareText: String? = null
    private var hasLoadedInitialData = false
    private var authJob: Job? = null
    private var favBatchJob: Job? = null
    private var favCollectionImportJob: Job? = null
    private var batchSubscribedJob: Job? = null
    private var backupReadJob: Job? = null
    private val authMutex = Mutex()
    private var cookieJob: Job? = null
    private var accountGeneration = 0L
    val authGeneration: Long get() = accountGeneration
    private val toastActionByNoticeId = LinkedHashMap<Long, () -> Unit>()
    private var lastToastNotice: ToastNotice? = null

    init {
        // F-03 / L-06 / BW-085: every SharedPreferences/JSON cold-start read happens on Dispatchers.IO.
        viewModelScope.launch(Dispatchers.IO) {
            val autoCheckUpdate = updateManager.isAutoCheckEnabled()
            val searchHistory = loadSearchHistory()
            val sortOrder = loadLibrarySortOrder()
            val reversedKeys = loadReversedCollectionKeys()
            collectionProgressStore.ensureLoaded()
            withContext(Dispatchers.Main.immediate) {
                _uiState.update {
                    it.copy(
                        autoCheckUpdate = autoCheckUpdate,
                        searchHistory = searchHistory,
                        librarySortOrder = sortOrder,
                        reversedCollectionKeys = reversedKeys,
                    )
                }
            }
            collectionProgressStore.progressMap.collect { progressMap ->
                _collectionProgressMap.value = progressMap
            }
        }
        // F-01: precompute the collection membership index off the main thread whenever tracks or
        // reverse-order preferences change; progress persistence then never scans the library.
        viewModelScope.launch {
            _uiState
                .map { it.tracks to it.reversedCollectionKeys }
                .distinctUntilChanged()
                .collectLatest { (tracks, reversedKeys) ->
                    if (tracks.isEmpty()) {
                        collectionMembershipByTrackId = emptyMap()
                        return@collectLatest
                    }
                    collectionMembershipByTrackId = withContext(Dispatchers.Default) {
                        buildCollectionMembershipIndex(tracks, reversedKeys)
                    }
                }
        }
        // F-01: 5s sampled, I/O-confined periodic progress persistence (never re-seeds root UI state).
        viewModelScope.launch {
            playbackController.progressState
                .sample(5_000L)
                .flowOn(Dispatchers.Default)
                .collect { progress ->
                    val pbState = playbackController.state.value
                    val track = pbState.currentTrack
                    if (track == null || track.isPreview) return@collect
                    val durMs = progress.durationMs.takeIf { it > 0L } ?: (track.duration * 1000L)
                    recordProgressForTrack(
                        track = track,
                        positionMs = progress.currentPositionMs,
                        durationMs = durMs,
                        force = false,
                    )
                }
        }
        // BW-041: explicit natural track completion advances collection progress immediately without 5s lag.
        viewModelScope.launch {
            playbackController.trackCompleted.collect { completedTrack ->
                onTrackCompleted(completedTrack)
            }
        }
        // BW-105: surface non-playback operation errors (e.g. lyric offset save failure) via toast.
        viewModelScope.launch {
            playbackController.operationErrors.collect { errorMsg ->
                postError(errorMsg)
            }
        }
        viewModelScope.launch {
            playbackController.state
                .map { it.statusNotice to it.isErrorNotice }
                .distinctUntilChanged()
                .collect { (notice, error) ->
                    if (!notice.isNullOrBlank() && !_uiState.value.showNowPlayingSheet) {
                        postMessage(notice, if (error) NoticeTone.ERROR else NoticeTone.INFO)
                    }
                }
        }
        // AU-06 / BW-041: Independent play/pause & track-switch collector flushing from real-time
        // progress state (never stale 5s sample caches) and skipping tracks already advanced via `trackCompleted`.
        viewModelScope.launch {
            var prevTrack: TrackItem? = null
            var prevIsPlaying = false
            playbackController.state
                .map { it.currentTrack to it.isPlaying }
                .distinctUntilChanged { old, new ->
                    old.first?.id == new.first?.id && old.second == new.second
                }
                .collect { (curTrack, curIsPlaying) ->
                    if (curTrack == null) _uiState.update { it.copy(showNowPlayingSheet = false) }
                    if (prevTrack?.id != curTrack?.id) clearLyricSearchResults()
                    val prev = prevTrack
                    if (prev != null && !prev.isPreview) {
                        val trackChanged = prev.id != curTrack?.id
                        val pausedNow = prevIsPlaying && !curIsPlaying && curTrack?.id == prev.id
                        val naturallyCompleted = playbackController.lastNaturallyCompletedTrackId == prev.id
                        if ((trackChanged || pausedNow) && !naturallyCompleted) {
                            val (flushPosMs, flushDurMs) = if (pausedNow) {
                                val live = playbackController.progressState.value
                                val dur = live.durationMs.takeIf { it > 0L } ?: (prev.duration * 1000L)
                                live.currentPositionMs to dur
                            } else {
                                val snap = playbackController.lastPositionForTrack(prev.id)
                                if (snap != null) {
                                    snap.positionMs to (snap.durationMs.takeIf { it > 0L } ?: (prev.duration * 1000L))
                                } else {
                                    0L to (prev.duration * 1000L)
                                }
                            }
                            recordProgressForTrack(
                                track = prev,
                                positionMs = flushPosMs,
                                durationMs = flushDurMs,
                                force = true,
                            )
                        }
                    }
                    prevTrack = curTrack
                    prevIsPlaying = curIsPlaying
                }
        }
        // AU-07 / BW-010: Sync live playCount increments through `libraryMutations` and into `uiState.tracks`.
        viewModelScope.launch {
            playbackController.playCountIncremented.collect { updated ->
                libraryMutations.applyExternalTrackUpdate(updated)
                _uiState.update { st ->
                    if (st.tracks.none { it.id == updated.id }) st
                    else st.copy(tracks = st.tracks.map { if (it.id == updated.id) updated else it })
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { updateManager.cleanupStaleApks() }
        }
        viewModelScope.launch {
            mediaCacheManager.stats.collect { stats ->
                _uiState.update { it.copy(cacheStats = stats) }
            }
        }
        viewModelScope.launch {
            mediaCacheManager.cachedKeys.collect { keys ->
                _uiState.update { it.copy(cachedTrackKeys = keys) }
            }
        }
        viewModelScope.launch {
            app.initState.collect { state ->
                if (state is CoreInitState.Ready && !hasLoadedInitialData) {
                    hasLoadedInitialData = true
                    _uiState.update { it.copy(backendName = state.backendName) }
                    playbackController.connect()
                    // BW-007: consume the one-shot cold-start snapshot so recreated ViewModels
                    // (after Activity Back while playback service keeps process alive) reload fresh library.json.
                    val coldSnapshot = app.consumeColdStartSnapshot()
                    refreshAll(initialSnapshot = coldSnapshot)
                    scheduleAutoUpdateCheck()
                    pendingShareText?.let { pending ->
                        pendingShareText = null
                        handleIncomingShareText(pending)
                    }
                }
            }
        }
    }

    fun retryCoreInit() {
        hasLoadedInitialData = false
        app.retryInitialization()
    }

    /**
     * Advances collection/long-audio resume progress immediately on natural track completion (`BW-041`),
     * independent of the 5-second progress sampling interval.
     */
    fun onTrackCompleted(track: TrackItem) {
        if (track.isPreview) return
        if (playbackController.state.value.playMode == PlayMode.REPEAT_ONE) return
        val membership = collectionMembershipByTrackId[track.id]
        if (membership != null) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    collectionProgressStore.advanceOnTrackCompleted(
                        collectionKey = membership.collectionKey,
                        completedTrack = track,
                        orderedTracks = membership.orderedTracks,
                    )
                }
            }
        } else if (CollectionProgressStore.shouldTrackLongAudioProgress(track.duration)) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    collectionProgressStore.advanceOnTrackCompleted(
                        collectionKey = "track:${track.id}",
                        completedTrack = track,
                        orderedTracks = listOf(track),
                    )
                }
            }
        }
    }

    /**
     * Lifecycle hook (`ON_STOP` / app backgrounding, `AU-06`) that immediately persists the
     * active track's playback progress with `force = true`.
     */
    fun flushPlaybackProgress() {
        val track = playbackController.state.value.currentTrack ?: return
        if (track.isPreview) return
        if (playbackController.lastNaturallyCompletedTrackId == track.id) return
        val progress = playbackController.progressState.value
        // Real current position (including a user drag backwards); never `maxOf` the last tick.
        val posMs = progress.currentPositionMs
        val durMs = progress.durationMs.takeIf { it > 0L }
            ?: playbackController.lastPositionForTrack(track.id)?.durationMs?.takeIf { it > 0L }
            ?: (track.duration * 1000L)
        recordProgressForTrack(
            track = track,
            positionMs = posMs,
            durationMs = durMs,
            force = true,
        )
    }

    fun refreshAll(initialSnapshot: LibrarySnapshot? = null) {
        viewModelScope.launch {
            val generation = accountGeneration
            val startVersion = libraryMutations.mutationVersion
            var hasStoredCookie = false
            runCatchingNonCancellation {
                val snapshot = loadLibraryForViewModelStart(
                    coldStartSnapshot = initialSnapshot,
                    libraryMutations = libraryMutations,
                    startVersion = startVersion,
                ) ?: return@launch
                hasStoredCookie = snapshot.settings.hasCookie
                withContext(Dispatchers.IO) {
                    mediaCacheManager.updateSettings(
                        autoCache = snapshot.settings.autoCache,
                        maxCacheMB = snapshot.settings.maxCacheMB,
                    )
                }
                val realCacheStats = withContext(Dispatchers.IO) { mediaCacheManager.refreshStats() }
                if (generation != accountGeneration) return@launch
                val globalPlayMode = PlayMode.fromWire(snapshot.settings.playMode)
                // L-06: never race a live background MediaSession when restoring the cold queue.
                playbackController.awaitInitialConnection()
                if (playbackController.state.value.queue.isEmpty()) {
                    val restored = playbackController.restorePersistedQueueIfEmpty(
                        tracks = snapshot.tracks,
                        fallbackPlayMode = globalPlayMode,
                        initialPositionMsFor = { track ->
                            val key = collectionMembershipByTrackId[track.id]?.collectionKey
                                ?: LibraryCollectionGrouper.groupKeyForTrack(track)
                                ?: "track:${track.id}"
                            val progress = _collectionProgressMap.value[key]
                            if (progress != null &&
                                progress.lastTrackId == track.id &&
                                !progress.completed
                            ) {
                                progress.lastPositionMs
                            } else {
                                0L
                            }
                        },
                    )
                    if (!restored) {
                        playbackController.setPlayMode(globalPlayMode)
                    }
                }
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update {
                    it.withLibrarySnapshot(
                        snapshot = snapshot,
                        cacheStats = realCacheStats,
                        backendName = gateway.backendName,
                    )
                }
                libraryMutations.updateSettings(snapshot.settings)
            }.onFailure { err ->
                postError("加载曲库失败：${err.message ?: "未知错误"}")
            }

            if (generation != accountGeneration) return@launch
            if (hasStoredCookie) {
                refreshAuthStatus(refresh = true, silent = true)
            }
            refreshDiscover(silent = true)
            if (hasStoredCookie && _uiState.value.settings.hasCookie) refreshFavorites(silent = true)
        }
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { stateAfterSelectTab(it, tab) }
        if (tab == MainTab.DISCOVER && shouldAutoRetryDiscoverOnTabSelect(_uiState.value)) {
            refreshDiscover(silent = true)
        }
        if (tab == MainTab.SETTINGS) {
            viewModelScope.launch(Dispatchers.IO) {
                mediaCacheManager.refreshStats()
            }
            if (_uiState.value.settings.hasCookie) {
                refreshAuthStatus(refresh = true, silent = true)
            }
        }
    }

    fun consumePendingExpandCollectionKey() {
        if (_uiState.value.pendingExpandCollectionKey != null) {
            _uiState.update { it.copy(pendingExpandCollectionKey = null) }
        }
    }

    fun selectLibraryFilterTab(tab: LibraryFilterTab) {
        _uiState.update {
            it.copy(
                libraryFilterTab = tab,
                favoritesOnly = tab == LibraryFilterTab.FAVORITES,
                cachedOnly = tab == LibraryFilterTab.CACHED,
            )
        }
    }

    fun toggleFavoritesFilter() {
        _uiState.update { st ->
            val nextFav = !st.favoritesOnly
            val nextTab = when {
                nextFav -> LibraryFilterTab.FAVORITES
                st.cachedOnly -> LibraryFilterTab.CACHED
                else -> LibraryFilterTab.ALL
            }
            st.copy(favoritesOnly = nextFav, libraryFilterTab = nextTab)
        }
    }

    fun toggleCachedFilter() {
        _uiState.update { st ->
            val nextCached = !st.cachedOnly
            val nextTab = when {
                nextCached -> LibraryFilterTab.CACHED
                st.favoritesOnly -> LibraryFilterTab.FAVORITES
                else -> LibraryFilterTab.ALL
            }
            st.copy(cachedOnly = nextCached, libraryFilterTab = nextTab)
        }
    }

    fun toggleCollectionReverseOrder(collectionKey: String) {
        if (collectionKey.isBlank()) return
        _uiState.update { st ->
            val next = if (collectionKey in st.reversedCollectionKeys) {
                st.reversedCollectionKeys - collectionKey
            } else {
                st.reversedCollectionKeys + collectionKey
            }
            saveReversedCollectionKeys(next)
            st.copy(reversedCollectionKeys = next)
        }
    }

    private fun loadReversedCollectionKeys(): Set<String> =
        runCatching {
            discoverPrefs.getStringSet(KEY_REVERSED_COLLECTIONS, emptySet()).orEmpty().toSet()
        }.getOrDefault(emptySet())

    private fun saveReversedCollectionKeys(keys: Set<String>) {
        runCatching {
            discoverPrefs.edit { putStringSet(KEY_REVERSED_COLLECTIONS, keys.toSet()) }
        }
    }

    private fun recordProgressForTrack(
        track: TrackItem,
        positionMs: Long,
        durationMs: Long,
        force: Boolean,
    ) {
        // F-01: O(1) lookup in the off-main precomputed index (never scan the whole library).
        val membership = collectionMembershipByTrackId[track.id]
        val key = membership?.collectionKey ?: if (CollectionProgressStore.shouldTrackLongAudioProgress(track.duration)) {
            "track:${track.id}"
        } else {
            return
        }
        val orderedTracks = membership?.orderedTracks
        // L-08: `single` mode must never auto-advance the collection's resume point near the end.
        val advanceOnNearEnd = playbackController.state.value.playMode != PlayMode.REPEAT_ONE
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                collectionProgressStore.recordProgress(
                    collectionKey = key,
                    track = track,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    force = force,
                    orderedTracks = orderedTracks,
                    advanceOnNearEnd = advanceOnNearEnd,
                )
            }
        }
    }

    /**
     * `L-02`: force a read-back of the authoritative library after a destructive/batch write so a
     * partial failure cannot leave the UI or the ExoPlayer queue ahead of `library.json`.
     */
    private suspend fun reconcileLibraryFromDisk() {
        runCatchingNonCancellation {
            val snapshot = libraryMutations.reload()
            playbackController.syncLibraryTracks(snapshot.tracks)
            _uiState.update {
                it.withTracks(snapshot.tracks).copy(
                    playlists = snapshot.playlists,
                    settings = snapshot.settings,
                )
            }
        }.onFailure { err ->
            postError("同步曲库失败：${err.message ?: "未知错误"}")
        }
    }

    fun updateLibrarySearchQuery(query: String) {
        _uiState.update { it.copy(librarySearchQuery = query) }
    }

    fun selectLibrarySortOrder(order: LibrarySortOrder) {
        if (_uiState.value.librarySortOrder == order) return
        _uiState.update { it.copy(librarySortOrder = order) }
        saveLibrarySortOrder(order)
    }

    private fun loadLibrarySortOrder(): LibrarySortOrder =
        LibrarySortOrder.fromName(
            runCatching { discoverPrefs.getString(KEY_LIBRARY_SORT, null) }.getOrNull(),
        )

    private fun saveLibrarySortOrder(order: LibrarySortOrder) {
        runCatching {
            discoverPrefs.edit { putString(KEY_LIBRARY_SORT, order.name) }
        }
    }

    fun openNowPlaying(open: Boolean) {
        _uiState.update { it.copy(showNowPlayingSheet = open && playbackState.value.currentTrack != null) }
    }

    /** Synchronizes the continuous [PlayerOverlayHost] expanded state with shell state. */
    fun setPlayerOverlayExpanded(expanded: Boolean) {
        openNowPlaying(expanded)
        playbackController.setHighPrecisionProgress(expanded)
    }

    fun openQueueSheet(open: Boolean) {
        _uiState.update { it.copy(showQueueSheet = open) }
    }

    fun clearToast() {
        val currentId = lastToastNotice?.id
        lastToastNotice = null
        if (currentId != null) {
            toastActionByNoticeId.remove(currentId)
        }
    }

    fun dismissToast(noticeId: Long) {
        toastActionByNoticeId.remove(noticeId)
        if (lastToastNotice?.id == noticeId) lastToastNotice = null
    }

    fun postMessage(message: String) {
        postMessage(message, ToastNoticePolicy.inferTone(message))
    }

    fun postMessage(message: String, tone: NoticeTone) {
        postMessageInternal(message = message, tone = tone, actionLabel = null, action = null)
    }

    /** Posts a toast with a highlighted action (e.g. 撤销) and a notice-id-bound callback. */
    fun postActionMessage(
        message: String,
        actionLabel: String = "撤销",
        tone: NoticeTone = ToastNoticePolicy.inferTone(message),
        action: () -> Unit,
    ) {
        postMessageInternal(
            message = message,
            tone = tone,
            actionLabel = actionLabel,
            action = action,
        )
    }

    /** Executes the action associated with the active notice, then collapses the pill. */
    fun performToastAction(noticeId: Long) {
        val action = toastActionByNoticeId.remove(noticeId)
        if (lastToastNotice?.id == noticeId) lastToastNotice = null
        action?.invoke()
    }

    /** Port of `performToastAction` for the independent undo banner (`D-05`). */
    fun performUndo(token: Long) {
        val action = synchronized(undoActions) { undoActions.remove(token) }
        if (_undoBannerState.value?.token == token) {
            undoDismissJob?.cancel()
            _undoBannerState.value = null
        }
        action?.invoke()
    }

    fun dismissUndo() {
        val token = _undoBannerState.value?.token ?: return
        undoDismissJob?.cancel()
        synchronized(undoActions) { undoActions.remove(token) }
        _undoBannerState.value = null
    }

    /**
     * Shows the self-contained 5s undo pill. It has its own flow/state so a normal toast can
     * never displace a pending destructive-action recovery (`D-05` / §5.3).
     */
    private fun postUndoBanner(message: String, action: () -> Unit) {
        val token = noticeSeq.incrementAndGet()
        val banner = UndoBannerState(token = token, message = message)
        synchronized(undoActions) {
            undoActions.clear()
            undoActions[token] = action
        }
        _undoBannerState.value = banner
        undoDismissJob?.cancel()
        undoDismissJob = viewModelScope.launch {
            delay(UndoBannerState.UNDO_BANNER_WINDOW_MS)
            if (_undoBannerState.value?.token == token) {
                _undoBannerState.value = null
                synchronized(undoActions) { undoActions.remove(token) }
            }
        }
    }

    /** Shared `inFlightImportKeys` guard for discover favorites & preview imports (`L-01`). */
    private fun beginImportKey(key: String): Boolean = libraryMutations.beginImport(key)

    private fun endImportKey(key: String) = libraryMutations.endImport(key)

    private fun postMessageInternal(
        message: String,
        tone: NoticeTone,
        actionLabel: String?,
        action: (() -> Unit)?,
    ) {
        val previous = lastToastNotice
        val replacement = ToastNoticePolicy.createReplacement(
            previous = previous,
            message = message,
            tone = tone,
            actionLabel = actionLabel,
        ) ?: return
        val previousId = previous?.id
        if (previousId != null && previousId != replacement.id) {
            toastActionByNoticeId.remove(previousId)
        }
        if (action != null && replacement.actionLabel != null) {
            toastActionByNoticeId[replacement.id] = action
        } else {
            toastActionByNoticeId.remove(replacement.id)
        }
        lastToastNotice = replacement
        // Single monotonic uiEvents stream (BW-084): avoids mutating BiliWaveUiState on every toast.
        _uiEvents.tryEmit(UiEvent(seq = noticeSeq.incrementAndGet(), notice = replacement))
    }

    fun postSuccess(message: String) = postMessage(message, NoticeTone.SUCCESS)

    fun postError(message: String) = postMessage(message, NoticeTone.ERROR)

    // --- Share Intent & Bilibili URL Import ---

    fun handleIncomingShareText(sharedText: String?) {
        when (val resolution = resolveIncomingShareText(sharedText)) {
            IncomingShareResolution.Blank -> return
            IncomingShareResolution.Invalid -> {
                // BW-085: surface explicit feedback when shared text contains no Bilibili link/BV.
                postError(INVALID_SHARE_TEXT_MESSAGE)
                return
            }
            is IncomingShareResolution.Valid -> {
                val extracted = resolution.extractedInput
                if (app.initState.value !is CoreInitState.Ready) {
                    pendingShareText = extracted
                    return
                }
                openImportDialog(prefill = extracted, selectLibrary = true)
                resolveBilibiliInput(extracted)
            }
        }
    }

    fun openImportDialog(
        prefill: String = "",
        selectLibrary: Boolean = false,
        autoPlay: Boolean = playbackController.state.value.currentTrack == null,
        candidates: List<ResolvedBiliCandidate> = emptyList(),
    ) {
        resolveJob?.cancel()
        resolveRequestId.incrementAndGet()
        _uiState.update {
            stateAfterOpenImportDialog(
                current = it,
                prefill = prefill,
                selectLibrary = selectLibrary,
                autoPlay = autoPlay,
                candidates = candidates,
            )
        }
    }

    fun closeImportDialog() {
        resolveJob?.cancel()
        resolveRequestId.incrementAndGet()
        _uiState.update {
            it.copy(
                showImportDialog = false,
                resolvedCandidates = emptyList(),
                resolveInputOutcome = null,
                previewUseSeason = false,
                isResolving = false,
                importErrorMessage = null,
            )
        }
    }

    fun updateImportInput(text: String) {
        _uiState.update { it.copy(importInputText = text, importErrorMessage = null) }
    }

    /**
     * Resolves single video (with optional `ugc_season`), multi-P video, direct collection/favlist/series URL,
     * or multi-line batch input via `gateway.resolveBilibiliInputV2` (Decision A-02).
     */
    fun resolveBilibiliInput(rawInput: String = _uiState.value.importInputText) {
        val query = rawInput.trim()
        if (query.isEmpty()) {
            val msg = "请粘贴 B 站视频链接、合集链接或 BV 号"
            _uiState.update { it.copy(importErrorMessage = msg) }
            postError(msg)
            return
        }
        resolveJob?.cancel()
        val reqId = resolveRequestId.incrementAndGet()
        resolveJob = viewModelScope.launch {
            _uiState.update { it.copy(isResolving = true, importErrorMessage = null) }
            runCatchingNonCancellation { gateway.resolveBilibiliInputV2(query) }
                .onSuccess { outcome ->
                    if (resolveRequestId.get() != reqId) return@launch
                    _uiState.update {
                        it.copy(
                            isResolving = false,
                            importErrorMessage = null,
                            resolveInputOutcome = outcome,
                            previewUseSeason = false,
                            resolvedCandidates = outcome.items,
                            resolveSessionId = it.resolveSessionId + 1L,
                        )
                    }
                }
                .onFailure { err ->
                    if (resolveRequestId.get() != reqId) return@launch
                    val msg = formatUserError("解析失败", err.message, "未知错误")
                    _uiState.update { it.copy(isResolving = false, importErrorMessage = msg) }
                    if (!_uiState.value.showImportDialog) {
                        postError(msg)
                    }
                }
        }
    }

    /** Backward-compatible entry point delegating to [resolveBilibiliInput]. */
    fun resolveImportUrl(rawInput: String = _uiState.value.importInputText) {
        resolveBilibiliInput(rawInput)
    }

    /**
     * Toggles `ImportMusicBottomSheet` between single-video preview and its parent `ugc_season`
     * collection preview (Decision A-02: defaults to `false`, user-initiated switch only).
     */
    fun toggleResolvePreviewSeason(useSeason: Boolean? = null) {
        _uiState.update { stateAfterToggleResolvePreviewSeason(it, useSeason) }
    }

    fun importResolvedCandidates(
        selectedCandidates: List<ResolvedBiliCandidate> = _uiState.value.resolvedCandidates,
        newPlaylistName: String? = null,
        customAlbumTitle: String? = null,
        autoPlay: Boolean = _uiState.value.importAutoPlay,
        customCollectionTitle: String? = null,
    ) {
        if (selectedCandidates.isEmpty()) {
            postError("请至少勾选 1 首曲目")
            return
        }
        val snapshotOutcome = _uiState.value.resolveInputOutcome
        val snapshotUseSeason = _uiState.value.previewUseSeason
        viewModelScope.launch {
            runCatching {
                val inputs = buildResolvedTrackImportInputs(
                    selectedCandidates = selectedCandidates,
                    outcome = snapshotOutcome,
                    previewUseSeason = snapshotUseSeason,
                    customAlbumTitle = customAlbumTitle,
                    customCollectionTitle = customCollectionTitle,
                )
                val cleanPlaylistName = newPlaylistName?.trim()?.takeIf { it.isNotEmpty() }
                val added = libraryMutations.importTracks(inputs, newPlaylistName = cleanPlaylistName)
                val importedLookup = DiscoverLibraryLookup(added)
                playbackState.value.queue.items.filter { it.isPreview }.forEach { preview ->
                    val item = DiscoverItem(preview.bvid, preview.cid, preview.title, preview.artist)
                    importedLookup[item]?.let { playbackController.promotePreviewTrack(preview.id, it) }
                }
                val snapshot = libraryMutations.cachedSnapshot() ?: libraryMutations.reload()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update {
                    it.withTracks(snapshot.tracks).copy(
                        playlists = snapshot.playlists,
                        showImportDialog = false,
                        importInputText = "",
                        resolvedCandidates = emptyList(),
                        resolveInputOutcome = null,
                        previewUseSeason = false,
                        importErrorMessage = null,
                    )
                }
                if (autoPlay && added.isNotEmpty() && playbackController.state.value.currentTrack == null) {
                    val createdPl = cleanPlaylistName?.let { name ->
                        snapshot.playlists.firstOrNull { it.name == name }
                    }
                    val importedCollection = if (added.size > 1 && createdPl == null) {
                        LibraryCollectionGrouper.findCollectionForTrack(snapshot.tracks, added.first())
                    } else {
                        null
                    }
                    if (importedCollection != null) {
                        playCollection(
                            collection = importedCollection,
                            resumeFromProgress = false,
                            startTrack = added.first(),
                        )
                    } else {
                        val source = createdPl?.let { QueueSource.playlist(it.id, it.name) }
                            ?: QueueSource.imported()
                        val mode = queueStartMode()
                        val byId = snapshot.tracks.associateBy { it.id }
                        val imported = added.map { byId[it.id] ?: it }
                        playbackController.playQueue(
                            imported, 0, source = source,
                            playModeOverride = mode.playModeOverride,
                            modeOverride = mode.modeOverride,
                        )
                    }
                }
                val toastSpec = resolveImportSuccessToastSpec(
                    selectedTab = _uiState.value.selectedTab,
                    inputs = inputs,
                    added = added,
                    allTracks = snapshot.tracks,
                    cleanPlaylistName = cleanPlaylistName,
                )
                if (toastSpec.actionLabel != null) {
                    postActionMessage(
                        message = toastSpec.message,
                        actionLabel = toastSpec.actionLabel,
                        tone = NoticeTone.SUCCESS,
                    ) {
                        val targetCollectionKey = toastSpec.targetCollectionKey
                        if (targetCollectionKey != null) {
                            _uiState.update {
                                stateAfterNavigateToLibrary(it, expandCollectionKey = targetCollectionKey)
                            }
                        } else {
                            selectTab(MainTab.LIBRARY)
                        }
                    }
                } else {
                    postSuccess(toastSpec.message)
                }
            }.onFailure { err ->
                val msg = formatUserError("导入失败", err.message, "未知错误")
                _uiState.update { it.copy(importErrorMessage = msg) }
                if (!_uiState.value.showImportDialog) {
                    postError(msg)
                }
            }
        }
    }

    /**
     * Imports user-selected local audio files via Android SAF (`OpenDocument`) into the app's
     * managed `filesDir/local_audio/` directory, extracting real metadata via [MediaMetadataRetriever].
     */
    fun importLocalAudioUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val importedInputs = withContext(Dispatchers.IO) {
                    val localDir = File(app.filesDir, "local_audio").apply { mkdirs() }
                    val cr = app.contentResolver
                    val inputs = mutableListOf<TrackImportInput>()
                    for (uri in uris) {
                        val displayName = queryDisplayName(uri) ?: "local_audio_${System.currentTimeMillis()}.mp3"
                        val safeBase = displayName.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
                            .ifBlank { "audio.mp3" }
                        val targetFile = File(localDir, "${UUID.randomUUID().toString().take(8)}_$safeBase")
                        cr.openInputStream(uri)?.use { input ->
                            targetFile.outputStream().use { output -> input.copyTo(output) }
                        } ?: continue

                        var title = targetFile.nameWithoutExtension.substringAfter("_", targetFile.nameWithoutExtension)
                        var artist = "本地音频"
                        var album = ""
                        var durationSec = 0L

                        val retriever = MediaMetadataRetriever()
                        runCatching {
                            retriever.setDataSource(targetFile.absolutePath)
                            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                                ?.trim()?.takeIf { it.isNotEmpty() }?.let { title = it }
                            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                                ?.trim()?.takeIf { it.isNotEmpty() }?.let { artist = it }
                            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                                ?.trim()?.takeIf { it.isNotEmpty() }?.let { album = it }
                            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull()?.let { ms -> durationSec = (ms / 1000L).coerceAtLeast(0L) }
                        }
                        runCatching { retriever.release() }

                        inputs += TrackImportInput(
                            source = "local",
                            title = title,
                            artist = artist,
                            album = album,
                            duration = durationSec,
                            localPath = targetFile.absolutePath,
                        )
                    }
                    inputs
                }
                if (importedInputs.isEmpty()) {
                    postError("未读取到有效的本地音频文件")
                    return@runCatching
                }
                val added = libraryMutations.importTracks(importedInputs)
                val snapshot = libraryMutations.cachedSnapshot() ?: libraryMutations.reload()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.withTracks(snapshot.tracks).copy(playlists = snapshot.playlists) }
                // L-08: local import only auto-starts when nothing is playing; otherwise silent add.
                if (added.isNotEmpty() && playbackController.state.value.currentTrack == null) {
                    val mode = queueStartMode()
                    playbackController.playTrack(
                        added.first(),
                        snapshot.tracks,
                        source = QueueSource.libraryAll(),
                        playModeOverride = mode.playModeOverride,
                    )
                }
                postSuccess("已导入 ${added.size} 首本地音频")
            }.onFailure { err ->
                postError("导入本地音频失败：${err.message ?: "未知错误"}")
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private suspend fun importTracksAndPromote(
        inputs: List<TrackImportInput>,
        previewRefs: List<Triple<String, String, Long>>,
        playlistId: String? = null,
        newPlaylistName: String? = null,
        favorite: Boolean = false,
    ): List<TrackItem> {
        if (inputs.isEmpty()) return emptyList()
        var imported = libraryMutations.importTracks(
            inputs,
            playlistId = playlistId,
            newPlaylistName = newPlaylistName,
        )
        if (favorite) {
            imported = imported.map { track ->
                if (track.favorite) {
                    track
                } else {
                    runCatching {
                        libraryMutations.patchTrack(track.id, TrackPatch(favorite = true))
                    }.getOrDefault(track.copy(favorite = true))
                }
            }
        }
        // L-06: upgrade EVERY matching preview in the live queue (not just the clicked card), so
        // switching back to a queued preview never replays the ephemeral `biliwave://preview` URI.
        val snapshot = libraryMutations.cachedSnapshot() ?: libraryMutations.reload()
        val candidates = (imported + snapshot.tracks).filterNot { it.isPreview }
        playbackController.state.value.queue.items
            .filter { it.isPreview }
            .forEach { preview ->
                val real = candidates.firstOrNull {
                    it.bvid == preview.bvid &&
                        (preview.cid == 0L || it.cid == 0L || it.cid == preview.cid)
                }
                if (real != null) {
                    playbackController.promotePreviewTrack(preview.id, real)
                }
            }
        previewRefs.forEach { (previewId, bvid, cid) ->
            val real = candidates.firstOrNull {
                it.bvid == bvid && (cid == 0L || it.cid == 0L || it.cid == cid)
            }
            if (real != null) playbackController.promotePreviewTrack(previewId, real)
        }
        playbackController.syncLibraryTracks(snapshot.tracks)
        _uiState.update {
            it.withTracks(snapshot.tracks).copy(
                playlists = snapshot.playlists,
                settings = snapshot.settings,
            )
        }
        return imported
    }

    private suspend fun importDiscoverItems(
        items: List<DiscoverItem>,
        playlistId: String? = null,
        newPlaylistName: String? = null,
        favorite: Boolean = false,
    ): List<TrackItem> {
        if (items.isEmpty()) return emptyList()
        return importTracksAndPromote(
            inputs = items.map { it.toImportInput() },
            previewRefs = items.map { Triple(previewTrackId(it.bvid, it.cid), it.bvid, it.cid) },
            playlistId = playlistId,
            newPlaylistName = newPlaylistName,
            favorite = favorite,
        )
    }

    private suspend fun importPreviewTrackItems(
        tracks: List<TrackItem>,
        playlistId: String? = null,
        newPlaylistName: String? = null,
        favorite: Boolean = false,
    ): List<TrackItem> {
        if (tracks.isEmpty()) return emptyList()
        return importTracksAndPromote(
            inputs = tracks.map { it.toImportInput() },
            previewRefs = tracks.map { Triple(it.id, it.bvid, it.cid) },
            playlistId = playlistId,
            newPlaylistName = newPlaylistName,
            favorite = favorite,
        )
    }

    fun importDiscoverItem(item: DiscoverItem, autoPlay: Boolean) {
        viewModelScope.launch {
            runCatching {
                val existing = _uiState.value.tracks.findLibraryTrackFor(item)
                val added = if (existing != null) {
                    playbackController.promotePreviewTrack(previewTrackId(item.bvid, item.cid), existing)
                    listOf(existing)
                } else {
                    importDiscoverItems(listOf(item))
                }
                if (autoPlay && added.isNotEmpty()) {
                    val mode = queueStartMode()
                    playbackController.playTrack(
                        added.first(),
                        _uiState.value.tracks,
                        source = QueueSource.libraryAll(),
                        playModeOverride = mode.playModeOverride,
                    )
                }
                if (ToastNoticePolicy.shouldEmitForDiscoverImport(autoPlay)) {
                    postSuccess("已加入曲库：${item.title}")
                }
            }.onFailure { err ->
                postError("操作失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun addDiscoverItemToLibrary(item: DiscoverItem) {
        val itemKey = item.identityKey()
        if (itemKey in _uiState.value.importingDiscoverKeys) return
        _uiState.update { it.copy(importingDiscoverKeys = it.importingDiscoverKeys + itemKey) }
        viewModelScope.launch {
            try {
                runCatchingNonCancellation {
                    val existing = _uiState.value.tracks.findLibraryTrackFor(item)
                    if (existing != null) {
                        playbackController.promotePreviewTrack(previewTrackId(item.bvid, item.cid), existing)
                        postMessage("已在曲库中", NoticeTone.INFO)
                        return@runCatchingNonCancellation
                    }
                    // Probe multi-P before blindly importing only P1 (plan §2.3 G4).
                    val resolved = if (item.bvid.isNotBlank()) {
                        runCatchingNonCancellation { gateway.resolveBilibiliUrl(item.bvid) }.getOrNull()
                    } else {
                        null
                    }
                    if (resolved != null && resolved.size > 1) {
                        openImportDialog(prefill = item.bvid, autoPlay = false, candidates = resolved)
                        return@runCatchingNonCancellation
                    }
                    if (resolved != null && resolved.size == 1) {
                        val single = resolved.first()
                        val added = importTracksAndPromote(
                            inputs = listOf(
                                TrackImportInput(
                                    source = "bilibili",
                                    bvid = single.bvid,
                                    cid = single.cid,
                                    page = single.page,
                                    title = single.title,
                                    artist = single.artist,
                                    album = single.album,
                                    cover = single.cover,
                                    duration = single.duration,
                                    sourceUrl = single.sourceUrl,
                                ),
                            ),
                            previewRefs = listOf(Triple(previewTrackId(item.bvid, item.cid), item.bvid, item.cid)),
                        )
                        if (added.isNotEmpty()) {
                            postSuccess("已加入曲库")
                            return@runCatchingNonCancellation
                        }
                    }
                    importDiscoverItems(listOf(item))
                    postSuccess("已加入曲库")
                }.onFailure { err ->
                    postError("加入曲库失败：${err.message ?: "未知错误"}")
                }
            } finally {
                _uiState.update { it.copy(importingDiscoverKeys = it.importingDiscoverKeys - itemKey) }
            }
        }
    }

    /** DEC-1: Favoriting a not-yet-imported discover item auto-imports it and promotes previews. */
    fun toggleDiscoverFavorite(item: DiscoverItem) {
        val importKey = "discover_favorite:${item.identityKey()}"
        viewModelScope.launch {
            if (!beginImportKey(importKey)) return@launch
            try {
                runCatching {
                    val existing = _uiState.value.tracks.findLibraryTrackFor(item)
                    if (existing != null) {
                        val optimisticFavorite = !existing.favorite
                        val optimisticTrack = existing.copy(favorite = optimisticFavorite)
                        val seq = trackFavoriteCoordinator.nextSequence(existing.id)
                        playbackController.onTrackUpdated(optimisticTrack)
                        _uiState.update { st ->
                            st.copy(tracks = st.tracks.map { if (it.id == existing.id) optimisticTrack else it })
                        }
                        when (val outcome = trackFavoriteCoordinator.commit(existing.id, optimisticFavorite, seq)) {
                            is TrackFavoriteCoordinator.Outcome.Applied -> {
                                val updated = outcome.track
                                playbackController.onTrackUpdated(updated)
                                playbackController.promotePreviewTrack(previewTrackId(item.bvid, item.cid), updated)
                                _uiState.update { st ->
                                    st.copy(tracks = st.tracks.map { if (it.id == updated.id) updated else it })
                                }
                                postSuccess(if (updated.favorite) "已收藏" else "已取消收藏")
                            }
                            TrackFavoriteCoordinator.Outcome.Stale -> Unit
                            is TrackFavoriteCoordinator.Outcome.Failed -> {
                                val rollback = outcome.authoritativeTrack ?: existing
                                playbackController.onTrackUpdated(rollback)
                                _uiState.update { st ->
                                    st.copy(tracks = st.tracks.map { if (it.id == existing.id) rollback else it })
                                }
                                postError("收藏失败：${outcome.error.message ?: "未知错误"}")
                            }
                        }
                    } else {
                        importDiscoverItems(listOf(item), favorite = true)
                        postSuccess("已加入曲库并收藏")
                    }
                }.onFailure { err ->
                    reconcileLibraryFromDisk()
                    postError("收藏失败：${err.message ?: "未知错误"}")
                }
            } finally {
                endImportKey(importKey)
            }
        }
    }

    /** DEC-1 / BW-085: Adding an unimported discover item to a playlist auto-imports it with double-tap guard. */
    fun addDiscoverItemToPlaylist(item: DiscoverItem, playlist: PlaylistItem) {
        val importKey = "discover_playlist:${playlist.id}:${item.identityKey()}"
        viewModelScope.launch {
            if (!beginImportKey(importKey)) return@launch
            try {
                runCatching {
                    val existing = _uiState.value.tracks.findLibraryTrackFor(item)
                    if (existing != null) {
                        playlistReorderCoordinator.invalidate(playlist.id)
                        val currentPlaylist = _uiState.value.playlists.firstOrNull { it.id == playlist.id } ?: playlist
                        val alreadyInPlaylist = existing.id in currentPlaylist.trackIds
                        val mutation = libraryMutations.addTrackToPlaylist(currentPlaylist.id, existing.id)
                        playbackController.promotePreviewTrack(previewTrackId(item.bvid, item.cid), existing)
                        _uiState.update { st ->
                            st.copy(playlists = st.playlists.withPlaylistMutation(mutation.playlist))
                        }
                        if (alreadyInPlaylist) {
                            postMessage("已在歌单「${playlist.name}」中", NoticeTone.INFO)
                        } else {
                            postSuccess("已加入歌单「${playlist.name}」")
                        }
                    } else {
                        importDiscoverItems(listOf(item), playlistId = playlist.id)
                        postSuccess("已加入曲库并添加到歌单「${playlist.name}」")
                    }
                }.onFailure { err ->
                    postError("加入歌单失败：${err.message ?: "未知错误"}")
                }
            } finally {
                endImportKey(importKey)
            }
        }
    }

    fun createPlaylistAndAddDiscoverItem(item: DiscoverItem, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        val importKey = "discover_new_playlist:$clean:${item.identityKey()}"
        viewModelScope.launch {
            if (!beginImportKey(importKey)) return@launch
            try {
                runCatching {
                    val existing = _uiState.value.tracks.findLibraryTrackFor(item)
                    if (existing != null) {
                        val created = libraryMutations.createPlaylist(clean, listOf(existing.id))
                        playbackController.promotePreviewTrack(previewTrackId(item.bvid, item.cid), existing)
                        _uiState.update { it.copy(playlists = listOf(created) + it.playlists) }
                        postSuccess("已加入歌单「$clean」")
                    } else {
                        importDiscoverItems(listOf(item), newPlaylistName = clean)
                        postSuccess("已加入曲库并添加到歌单「$clean」")
                    }
                }.onFailure { err ->
                    postError("创建歌单失败：${err.message ?: "未知错误"}")
                }
            } finally {
                endImportKey(importKey)
            }
        }
    }

    private fun resolveDiscoverTrack(item: DiscoverItem): TrackItem =
        _uiState.value.tracks.findLibraryTrackFor(item) ?: item.toPreviewTrackItem()

    private fun currentDiscoverList(): List<DiscoverItem> = when (_uiState.value.discoverSubTab) {
        DiscoverSubTab.RECOMMEND -> _uiState.value.discoverItems
        DiscoverSubTab.FAVORITES -> _uiState.value.favItems
        DiscoverSubTab.SEARCH -> _uiState.value.searchResults
    }

    /**
     * Pure audition entry: clicking a discover card or play button builds a preview queue from
     * the current list, reusing formal library tracks when they already exist, and NEVER writes
     * `library.json`.
     */
    fun playDiscoverItem(
        item: DiscoverItem,
        currentList: List<DiscoverItem> = emptyList(),
        sourceLabel: String = resolveDiscoverSourceLabel(_uiState.value),
    ) {
        val list = currentList.ifEmpty { currentDiscoverList() }.ifEmpty { listOf(item) }
        val lookup = DiscoverLibraryLookup(_uiState.value.tracks)
        val queueTracks = list.map { lookup[it] ?: it.toPreviewTrackItem() }.distinctBy { it.id }
        if (queueTracks.isEmpty()) return
        val target = lookup[item] ?: item.toPreviewTrackItem()
        val startIndex = queueTracks.indexOfFirst { it.id == target.id }.coerceAtLeast(0)
        val mode = queueStartMode()
        playbackController.playQueue(
            tracks = queueTracks,
            startIndex = startIndex,
            source = QueueSource.discoverPreview(sourceLabel),
            playModeOverride = mode.playModeOverride,
        )
    }

    fun playDiscoverAll(
        items: List<DiscoverItem>,
        sourceLabel: String = resolveDiscoverSourceLabel(_uiState.value),
    ) {
        if (items.isEmpty()) {
            postMessage("当前没有可试听的曲目", NoticeTone.INFO)
            return
        }
        playDiscoverItem(items.first(), items, sourceLabel)
    }

    fun playNextDiscoverItem(item: DiscoverItem) {
        val track = resolveDiscoverTrack(item)
        if (playbackController.state.value.currentTrack?.id == track.id) {
            postMessage("「${track.title}」正在播放中", NoticeTone.INFO)
            return
        }
        insertNext(track, QueueSource.discoverPreview(resolveDiscoverSourceLabel(_uiState.value)))
        postSuccess(if (track.isPreview) "已设为下一首试听" else "已设为下一首播放")
    }

    fun appendDiscoverItemToQueue(item: DiscoverItem) {
        val track = resolveDiscoverTrack(item)
        val added = appendOrStart(
            tracks = listOf(track),
            sourceIfEmpty = QueueSource.discoverPreview(resolveDiscoverSourceLabel(_uiState.value)),
        )
        if (added > 0) {
            postSuccess("已加入播放队列")
        } else {
            postMessage("已在当前播放队列中", NoticeTone.INFO)
        }
    }

    /** Imports a currently playing ephemeral preview track and upgrades the queue in place. */
    fun importTrackToLibrary(track: TrackItem) {
        if (!track.isPreview) {
            postMessage("该曲目已在曲库中", NoticeTone.INFO)
            return
        }
        val importKey = "preview_import:${track.id}"
        viewModelScope.launch {
            if (!beginImportKey(importKey)) return@launch
            try {
                runCatching {
                    val existing = _uiState.value.tracks.firstOrNull {
                        it.source == "bilibili" &&
                            !it.isPreview &&
                            it.bvid == track.bvid &&
                            (track.cid == 0L || it.cid == track.cid)
                    }
                    if (existing != null) {
                        playbackController.promotePreviewTrack(track.id, existing)
                        postMessage("已在曲库中", NoticeTone.INFO)
                    } else {
                        importPreviewTrackItems(listOf(track))
                        postSuccess("已加入曲库")
                    }
                }.onFailure { err ->
                    postError("加入曲库失败：${err.message ?: "未知错误"}")
                }
            } finally {
                endImportKey(importKey)
            }
        }
    }

    /** Adds a formal or preview track to an existing playlist, auto-importing previews first. */
    fun addTrackItemToPlaylist(track: TrackItem, playlist: PlaylistItem) {
        viewModelScope.launch {
            runCatching {
                if (track.isPreview) {
                    val existing = _uiState.value.tracks.firstOrNull {
                        it.source == "bilibili" &&
                            !it.isPreview &&
                            it.bvid == track.bvid &&
                            (track.cid == 0L || it.cid == track.cid)
                    }
                    if (existing != null) {
                        playbackController.promotePreviewTrack(track.id, existing)
                        addTrackToPlaylist(playlist.id, existing.id)
                    } else {
                        importPreviewTrackItems(listOf(track), playlistId = playlist.id)
                        postSuccess("已加入曲库并添加到歌单「${playlist.name}」")
                    }
                } else {
                    addTrackToPlaylist(playlist.id, track.id)
                }
            }.onFailure { err ->
                postError("加入歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun createPlaylistWithTrackItem(track: TrackItem, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        viewModelScope.launch {
            runCatching {
                if (track.isPreview) {
                    val existing = _uiState.value.tracks.firstOrNull {
                        it.source == "bilibili" &&
                            !it.isPreview &&
                            it.bvid == track.bvid &&
                            (track.cid == 0L || it.cid == track.cid)
                    }
                    if (existing != null) {
                        val created = libraryMutations.createPlaylist(clean, listOf(existing.id))
                        playbackController.promotePreviewTrack(track.id, existing)
                        _uiState.update { it.copy(playlists = listOf(created) + it.playlists) }
                        postSuccess("已加入歌单「$clean」")
                    } else {
                        importPreviewTrackItems(listOf(track), newPlaylistName = clean)
                        postSuccess("已加入曲库并添加到歌单「$clean」")
                    }
                } else {
                    val created = libraryMutations.createPlaylist(clean, listOf(track.id))
                    _uiState.update { it.copy(playlists = listOf(created) + it.playlists) }
                    postSuccess("已加入歌单「$clean」")
                }
            }.onFailure { err ->
                postError("创建歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    /** Opens the root import dialog in place to resolve all parts of a shared BV/link without switching tabs. */
    fun openImportResolverFromDiscover(input: String) {
        val clean = input.trim()
        if (clean.isEmpty()) return
        openImportDialog(prefill = clean, autoPlay = false)
        resolveImportUrl(clean)
    }

    // --- Track & Queue Actions ---

    private fun queueStartMode(
        playlistDefaultMode: PlayMode? = null,
        playlistId: String = "",
    ): QueueModeResolution =
        resolveEffectiveModeForQueueStart(
            playlistDefaultMode = playlistDefaultMode,
            globalPlayMode = PlayMode.fromWire(_uiState.value.settings.playMode),
            wasOverrideActive = playbackController.isModeOverride || playbackState.value.queue.isEmpty(),
            playlistId = playlistId,
        )

    private fun appendOrStart(
        tracks: List<TrackItem>,
        sourceIfEmpty: QueueSource,
        playlistMode: PlayMode? = null,
        playlistId: String = "",
    ): Int {
        if (!playbackState.value.queue.isEmpty()) {
            return playbackController.appendToQueue(tracks, sourceIfEmpty)
        }
        val unique = tracks.distinctBy { it.id }
        val mode = queueStartMode(playlistMode, playlistId)
        playbackController.playQueue(
            unique, source = sourceIfEmpty,
            playModeOverride = mode.playModeOverride,
            modeOverride = mode.modeOverride,
        )
        return unique.size
    }

    private fun insertNext(track: TrackItem, source: QueueSource) {
        if (playbackState.value.queue.isEmpty()) appendOrStart(listOf(track), source)
        else playbackController.insertNext(track)
    }

    private fun startShuffled(tracks: List<TrackItem>, source: QueueSource) {
        playbackController.playQueue(
            tracks, startIndex = tracks.indices.random(), source = source,
            // L-08: "shuffle all" is an explicit user intent, not a playlist/collection override,
            // so a later single-track tap never silently reverts to list-loop.
            playModeOverride = PlayMode.SHUFFLE,
            modeOverride = QueueModeOverride.None,
        )
    }

    fun playLibraryTrack(track: TrackItem) = playTrack(track)

    fun playTrack(track: TrackItem) {
        val current = _uiState.value
        val list = visibleLibraryTracksForPlayback(current)
        val inFiltered = list.any { it.id == track.id }
        val queueList = if (inFiltered) list else current.tracks
        val source = if (inFiltered) resolveLibraryQueueSource(current) else QueueSource.libraryAll()
        val mode = queueStartMode()
        val resumeMs = if (CollectionProgressStore.shouldTrackLongAudioProgress(track.duration)) {
            val saved = collectionProgressStore.getProgress("track:${track.id}")
            if (saved != null && !saved.completed && saved.lastTrackId == track.id) saved.lastPositionMs else 0L
        } else {
            0L
        }
        playbackController.playQueue(
            tracks = queueList,
            startIndex = queueList.indexOfFirst { it.id == track.id }.coerceAtLeast(0),
            source = source,
            playModeOverride = mode.playModeOverride,
            initialPositionMs = resumeMs,
        )
    }

    /**
     * Plays an audiobook/multi-P collection using strictly the collection's tracks as the queue.
     *
     * - When [resumeFromProgress] is true and [startTrack] is null, automatically resumes from the
     *   saved episode and timestamp in [collectionProgressStore].
     * - Applies anti-shuffle protection (`DEC-3`): when global or current mode is [PlayMode.SHUFFLE],
     *   temporarily switches to [PlayMode.ORDER_ONCE] without mutating user's global setting.
     */
    fun playCollection(
        collection: LibraryCollectionItem,
        resumeFromProgress: Boolean = true,
        startTrack: TrackItem? = null,
    ) {
        val orderedTracks = resolveCollectionPlaybackOrder(
            collection = collection,
            startTrack = startTrack,
            reversedCollectionKeys = _uiState.value.reversedCollectionKeys,
        )
        if (orderedTracks.isEmpty()) return

        val (startIdx, resumePosMs) = if (startTrack != null) {
            orderedTracks.indexOfFirst { it.id == startTrack.id }.coerceAtLeast(0) to 0L
        } else if (resumeFromProgress) {
            val canonicalCol = collection.copy(tracks = orderedTracks)
            collectionProgressStore.resolveResumeTarget(canonicalCol)
        } else {
            0 to 0L
        }

        val globalMode = PlayMode.fromWire(_uiState.value.settings.playMode)
        val queue = playbackState.value.queue
        val currentMode = if (queue.isEmpty()) globalMode else queue.playMode
        val resolution = resolveCollectionModeOverride(
            globalPlayMode = globalMode,
            currentActiveMode = currentMode,
            wasOverrideActive = playbackController.isModeOverride || queue.isEmpty(),
            collectionKey = collection.key,
        )

        playbackController.playQueue(
            tracks = orderedTracks,
            startIndex = startIdx,
            source = QueueSource.collection(collection.key, collection.title),
            playModeOverride = resolution.playModeOverride,
            modeOverride = resolution.modeOverride,
            initialPositionMs = resumePosMs,
        )
        if (resolution.playModeOverride == PlayMode.ORDER_ONCE) {
            postMessage("合集已按集顺序播放", NoticeTone.INFO)
        }
    }

    fun appendCollectionToQueue(collection: LibraryCollectionItem) {
        if (playbackState.value.queue.isEmpty()) {
            playCollection(collection, resumeFromProgress = false)
            return
        }
        val ordered = LibraryCollectionGrouper.sortCollectionTracks(
            collection.tracks,
            collection.kind,
            reversed = false,
        )
        if (ordered.isEmpty()) return
        val added = playbackController.appendToQueue(
            tracks = ordered,
            sourceIfEmpty = QueueSource.collection(collection.key, collection.title),
        )
        if (added > 0) {
            postSuccess("已将合集 $added 个分 P 加入队列")
        } else {
            postMessage("该合集分 P 已在播放队列中", NoticeTone.INFO)
        }
    }

    fun renameCollection(collection: LibraryCollectionItem, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) {
            postError("合集名称不能为空")
            return
        }
        val allMembers = _uiState.value.tracks.filter {
            LibraryCollectionGrouper.groupKeyForTrack(it) == collection.key
        }.ifEmpty { collection.tracks }
        if (allMembers.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                allMembers.forEach { member ->
                    runCatching {
                        val updated = libraryMutations.patchTrack(member.id, member.collectionRenamePatch(clean))
                        playbackController.onTrackUpdated(updated)
                    }.onFailure { throw it }
                }
                postSuccess("已重命名合集为「$clean」")
            }.onFailure { err ->
                postError("重命名合集失败：${err.message ?: "未知错误"}")
            }.also {
                // L-02: partial multi-row writes always reconcile UI + queue with disk.
                reconcileLibraryFromDisk()
            }
        }
    }

    fun deleteCollection(collection: LibraryCollectionItem) {
        val allTracksBeforeDelete = _uiState.value.tracks
        val allMembers = allTracksBeforeDelete.filter {
            LibraryCollectionGrouper.groupKeyForTrack(it) == collection.key
        }.ifEmpty { collection.tracks }
        if (allMembers.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                libraryMutations.deleteTracks(allMembers.map { it.id })
                // L-02: one atomic queue convergence for the whole collection.
                playbackController.onTracksDeleted(allMembers.mapTo(hashSetOf()) { it.id })
                withContext(Dispatchers.IO) {
                    cleanupDeletedTrackResources(
                        deletedTracks = allMembers,
                        allTracksBeforeDelete = allTracksBeforeDelete,
                        collectionKey = collection.key,
                        clearProgress = collectionProgressStore::clearProgress,
                        removeTrackCache = mediaCacheManager::removeTrackCache,
                    )
                }
                postSuccess("已从曲库删除合集「${collection.title}」（${allMembers.size} 集）")
            }.onFailure { err ->
                postError("删除合集失败：${err.message ?: "未知错误"}")
            }.also {
                reconcileLibraryFromDisk()
            }
        }
    }

    fun checkAndSyncCollectionParts(collection: LibraryCollectionItem) {
        if (collection.bvid.isBlank()) {
            postMessage("仅 B 站多 P 合集支持检查并补齐分 P", NoticeTone.INFO)
            return
        }
        openImportDialog(prefill = collection.bvid, autoPlay = false)
        resolveImportUrl(collection.bvid)
    }

    fun playVisibleLibraryTracks(shuffle: Boolean = false) {
        val current = _uiState.value
        val list = visibleLibraryTracksForPlayback(current)
        if (list.isEmpty()) {
            postMessage("当前筛选下暂无可播放曲目", NoticeTone.INFO)
            return
        }
        val source = resolveLibraryQueueSource(current)
        if (shuffle) {
            startShuffled(list, source = source)
        } else {
            val mode = queueStartMode()
            playbackController.playQueue(
                list, startIndex = 0, source = source,
                playModeOverride = mode.playModeOverride,
                modeOverride = mode.modeOverride,
            )
        }
    }

    fun playNextInQueue(track: TrackItem) {
        if (playbackController.state.value.currentTrack?.id == track.id) {
            postMessage("「${track.title}」正在播放中", NoticeTone.INFO)
            return
        }
        insertNext(track, resolveLibraryQueueSource(_uiState.value))
        postSuccess("已设为下一首播放")
    }

    fun appendTrackToQueue(track: TrackItem) {
        val added = appendOrStart(
            tracks = listOf(track),
            sourceIfEmpty = resolveLibraryQueueSource(_uiState.value),
        )
        if (added > 0) {
            postSuccess("已加入播放队列")
        } else {
            postMessage("已在当前播放队列中", NoticeTone.INFO)
        }
    }

    fun appendPlaylistToQueue(playlist: PlaylistItem) {
        val trackMap = _uiState.value.tracks.associateBy { it.id }
        val ordered = playlist.trackIds.mapNotNull { trackMap[it] }
        if (ordered.isEmpty()) {
            postMessage("歌单暂无可播放曲目", NoticeTone.INFO)
            return
        }
        val added = appendOrStart(
            tracks = ordered,
            sourceIfEmpty = QueueSource.playlist(playlist.id, playlist.name),
            playlistMode = playlist.resolvedDefaultPlayMode,
            playlistId = playlist.id,
        )
        if (added > 0) {
            postSuccess("已将 $added 首曲目加入队列")
        } else {
            postMessage("歌单曲目已在播放队列中", NoticeTone.INFO)
        }
    }

    /** Removes a queue row with a 5s undo restoring the exact slot and playback position. */
    fun removeQueueItemWithUndo(index: Int) {
        val playback = playbackController.state.value
        val queue = playback.queue
        val removed = queue.items.getOrNull(index) ?: return
        val wasCurrent = index == queue.currentIndex
        val wasPlaying = playback.isPlaying
        val removedPositionMs = if (wasCurrent) playbackController.progressState.value.currentPositionMs else 0L
        val savedOverride = playbackController.currentModeOverride
        playbackController.removeFromQueue(index)
        postUndoBanner(
            message = "已移出播放队列：${removed.title}",
        ) {
            if (queue.items.size == 1 && playbackState.value.queue.isEmpty()) {
                playbackController.restoreQueueSnapshot(
                    queue = queue,
                    modeOverride = savedOverride,
                    initialPositionMs = removedPositionMs,
                    autoPlay = wasPlaying,
                )
            } else {
                playbackController.restoreQueueTrackAt(
                    index = index,
                    track = removed,
                    restoreAsCurrent = wasCurrent,
                    resumePositionMs = removedPositionMs,
                    resumePlaying = wasPlaying,
                )
            }
        }
    }

    fun clearPlaybackQueue() {
        val playback = playbackController.state.value
        val queue = playback.queue
        if (queue.isEmpty()) {
            postMessage("当前播放队列为空", NoticeTone.INFO)
            return
        }
        val savedPositionMs = playbackController.progressState.value.currentPositionMs
        val savedOverride = playbackController.currentModeOverride
        val wasPlaying = playback.isPlaying
        playbackController.clearQueue()
        playbackController.setPlayMode(PlayMode.fromWire(_uiState.value.settings.playMode))
        _uiState.update { it.copy(showQueueSheet = false, showNowPlayingSheet = false) }
        // D-05 / BW-048: full queue snapshot undo restoring exact shuffled items/originalItems/currentIndex.
        postUndoBanner(message = "已清空播放队列（${queue.items.size} 首）") {
            playbackController.restoreQueueSnapshot(
                queue = queue,
                modeOverride = savedOverride,
                initialPositionMs = savedPositionMs,
                autoPlay = wasPlaying,
            )
        }
    }

    fun saveCurrentQueueAsPlaylist(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        val queueItems = playbackController.state.value.queue.items
        if (queueItems.isEmpty()) {
            postMessage("当前播放队列为空", NoticeTone.INFO)
            return
        }
        viewModelScope.launch {
            runCatching {
                val previews = queueItems.filter { it.isPreview }.distinctBy { it.id }
                var importedByPreviewId: Map<String, TrackItem> = emptyMap()
                if (previews.isNotEmpty()) {
                    // BW-085: route preview track imports through `libraryMutations` instead of bypassing it.
                    val imported = libraryMutations.importTracks(previews.map { it.toImportInput() })
                    val mapping = mutableMapOf<String, TrackItem>()
                    previews.forEachIndexed { index, preview ->
                        val real = imported.getOrNull(index) ?: imported.firstOrNull {
                            it.bvid == preview.bvid && (preview.cid == 0L || it.cid == preview.cid)
                        }
                        if (real != null) {
                            mapping[preview.id] = real
                            playbackController.promotePreviewTrack(preview.id, real)
                        }
                    }
                    importedByPreviewId = mapping
                    val snapshot = libraryMutations.cachedSnapshot() ?: libraryMutations.reload()
                    playbackController.syncLibraryTracks(snapshot.tracks)
                    _uiState.update {
                        it.withTracks(snapshot.tracks).copy(playlists = snapshot.playlists)
                    }
                }
                val trackIds = buildQueuePlaylistTrackIds(queueItems, importedByPreviewId)
                if (trackIds.isEmpty()) {
                    postError("当前队列没有可保存的曲目")
                    return@runCatching
                }
                val created = libraryMutations.createPlaylist(clean, trackIds)
                _uiState.update { it.copy(playlists = listOf(created) + it.playlists) }
                val prefix = if (previews.isNotEmpty()) {
                    "（已自动导入 ${previews.size} 首试听曲目）"
                } else {
                    ""
                }
                postSuccess("已另存为歌单「$clean」$prefix")
            }.onFailure { err ->
                postError("保存歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun playTrackInPlaylist(playlist: PlaylistItem, track: TrackItem) {
        val trackMap = _uiState.value.tracks.associateBy { it.id }
        val ordered = playlist.trackIds.mapNotNull { trackMap[it] }
        if (ordered.isEmpty()) {
            postMessage("歌单暂无可播放曲目", NoticeTone.INFO)
            return
        }
        val idx = ordered.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        val source = QueueSource.playlist(playlist.id, playlist.name)
        val preferredMode = playlist.resolvedDefaultPlayMode
        val mode = queueStartMode(playlistDefaultMode = preferredMode)
        playbackController.playQueue(
            ordered, idx, source = source,
            playModeOverride = mode.playModeOverride,
            modeOverride = mode.modeOverride,
        )
        if (preferredMode != null) {
            postMessage("已按歌单偏好切换为：${preferredMode.labelZh}", NoticeTone.INFO)
        }
    }

    fun toggleFavorite(track: TrackItem) {
        if (track.isPreview) {
            viewModelScope.launch {
                runCatching {
                    importPreviewTrackItems(listOf(track), favorite = true)
                    postSuccess("已加入曲库并收藏")
                }.onFailure { err ->
                    postError("收藏失败：${err.message ?: "未知错误"}")
                }
            }
            return
        }
        // L-01 / BW-078: flip heart optimistically in BOTH library UI and active playbackController,
        // guarded by a per-track monotonic sequence token so rapid taps never bounce back on stale results.
        val currentTrack = _uiState.value.tracks.firstOrNull { it.id == track.id } ?: track
        val optimisticFavorite = !currentTrack.favorite
        val optimisticTrack = currentTrack.copy(favorite = optimisticFavorite)
        val seq = trackFavoriteCoordinator.nextSequence(currentTrack.id)
        playbackController.onTrackUpdated(optimisticTrack)
        _uiState.update { st ->
            st.copy(tracks = st.tracks.map { if (it.id == currentTrack.id) optimisticTrack else it })
        }
        viewModelScope.launch {
            when (val outcome = trackFavoriteCoordinator.commit(currentTrack.id, optimisticFavorite, seq)) {
                is TrackFavoriteCoordinator.Outcome.Applied -> {
                    playbackController.onTrackUpdated(outcome.track)
                    _uiState.update { st ->
                        st.copy(tracks = st.tracks.map { if (it.id == outcome.track.id) outcome.track else it })
                    }
                }
                TrackFavoriteCoordinator.Outcome.Stale -> Unit
                is TrackFavoriteCoordinator.Outcome.Failed -> {
                    val rollback = outcome.authoritativeTrack ?: currentTrack
                    playbackController.onTrackUpdated(rollback)
                    _uiState.update { st ->
                        st.copy(tracks = st.tracks.map { if (it.id == currentTrack.id) rollback else it })
                    }
                    postError("更新收藏状态失败：${outcome.error.message ?: "未知错误"}")
                }
            }
        }
    }

    fun deleteTrack(track: TrackItem) {
        viewModelScope.launch {
            runCatching {
                val allTracksBeforeDelete = _uiState.value.tracks
                libraryMutations.deleteTracks(listOf(track.id))
                playbackController.onTracksDeleted(setOf(track.id))
                withContext(Dispatchers.IO) {
                    cleanupDeletedTrackResources(
                        deletedTracks = listOf(track),
                        allTracksBeforeDelete = allTracksBeforeDelete,
                        clearProgress = collectionProgressStore::clearProgress,
                        removeTrackCache = mediaCacheManager::removeTrackCache,
                    )
                }
                postSuccess("已删除：${track.title}")
            }.onFailure { err ->
                postError("删除失败：${err.message ?: "未知错误"}")
            }.also {
                reconcileLibraryFromDisk()
            }
        }
    }

    fun cleanTrackNames() {
        viewModelScope.launch {
            runCatching {
                val count = gateway.cleanTrackNames()
                val snapshot = libraryMutations.reload()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.withTracks(snapshot.tracks) }
                postSuccess(if (count > 0) "已整理 $count 首曲目标题" else "曲目标题已很干净")
            }.onFailure { err ->
                postError("整理歌名失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun favoriteTracks(tracks: List<TrackItem>, favorite: Boolean = true) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.favoriteTracks(tracks.map { it.id }, favorite)
                val byId = updated.associateBy { it.id }
                _uiState.update { st ->
                    st.copy(tracks = st.tracks.map { byId[it.id] ?: it })
                }
                playbackController.syncLibraryTracks(_uiState.value.tracks)
                postSuccess(if (favorite) "已收藏 ${tracks.size} 首曲目" else "已取消收藏 ${tracks.size} 首曲目")
            }.onFailure { err ->
                postError("批量收藏失败：${err.message ?: "未知错误"}")
            }.also {
                // L-01/L-02: batch patch is not atomic; reconcile UI + queue with disk afterwards.
                reconcileLibraryFromDisk()
            }
        }
    }

    fun appendTracksToQueue(tracks: List<TrackItem>) {
        if (tracks.isEmpty()) return
        val added = appendOrStart(
            tracks = tracks,
            sourceIfEmpty = resolveLibraryQueueSource(_uiState.value),
        )
        if (added > 0) {
            postSuccess("已将 $added 首曲目加入队列")
        } else {
            postMessage("所选曲目已在播放队列中", NoticeTone.INFO)
        }
    }

    fun addTracksToPlaylist(playlistId: String, trackIds: List<String>) {
        val cleanIds = trackIds.filter { it.isNotBlank() }.distinct()
        if (playlistId.isBlank() || cleanIds.isEmpty()) return
        playlistReorderCoordinator.invalidate(playlistId)
        val beforeCount = _uiState.value.playlists
            .firstOrNull { it.id == playlistId }
            ?.trackIds
            ?.size
            ?: 0
        viewModelScope.launch {
            runCatching {
                val mutation = libraryMutations.addTracksToPlaylist(playlistId, cleanIds)
                _uiState.update { it.copy(playlists = it.playlists.withPlaylistMutation(mutation.playlist)) }
                val name = mutation.playlist.name.ifBlank { "歌单" }
                if (!mutation.changed) {
                    postMessage("所选曲目已在歌单「$name」中", NoticeTone.INFO)
                } else {
                    val addedCount = (mutation.playlist.trackIds.size - beforeCount).coerceAtLeast(1)
                    if (addedCount > 1) {
                        postSuccess("已添加 $addedCount 首到歌单「$name」")
                    } else {
                        postSuccess("已加入歌单「$name」")
                    }
                }
            }.onFailure { err ->
                postError("加入歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    /**
     * Serializes & debounces (300ms) per-playlist track reordering through [PlaylistReorderCoordinator]
     * with a monotonic version token so stale persistence responses can never snap the list back (`BW-045`).
     */
    fun reorderPlaylistTrack(playlistId: String, fromIndex: Int, toIndex: Int) {
        if (playlistId.isBlank() || fromIndex == toIndex) return
        val previousPlaylist = _uiState.value.playlists.firstOrNull { it.id == playlistId } ?: return
        val nextIds = reorderPlaylistTrackIds(previousPlaylist.trackIds, fromIndex, toIndex)
        if (nextIds == previousPlaylist.trackIds) return
        val optimistic = previousPlaylist.copy(trackIds = nextIds)
        _uiState.update { st ->
            st.copy(playlists = st.playlists.withPlaylistMutation(optimistic))
        }
        playlistReorderCoordinator.submit(
            playlistId = playlistId,
            baselinePlaylist = previousPlaylist,
            nextTrackIds = nextIds,
            onCommitted = { committed ->
                _uiState.update { st ->
                    st.copy(playlists = st.playlists.withPlaylistMutation(committed))
                }
            },
            onFailed = { rollback, err ->
                _uiState.update { st ->
                    st.copy(playlists = st.playlists.withPlaylistMutation(rollback))
                }
                postError("调整歌单顺序失败：${err.message ?: "未知错误"}")
            },
        )
    }

    fun createPlaylistAndAddTracks(name: String, trackIds: List<String>) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val created = libraryMutations.createPlaylist(clean, trackIds)
                _uiState.update { it.copy(playlists = listOf(created) + it.playlists) }
                postSuccess("已创建并加入歌单「$clean」")
            }.onFailure { err ->
                postError("创建歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun deleteTracks(tracks: List<TrackItem>) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val allTracksBeforeDelete = _uiState.value.tracks
                libraryMutations.deleteTracks(tracks.map { it.id })
                // L-02: remove every deleted track from the queue with exactly ONE convergence.
                playbackController.onTracksDeleted(tracks.mapTo(hashSetOf()) { it.id })
                withContext(Dispatchers.IO) {
                    cleanupDeletedTrackResources(
                        deletedTracks = tracks,
                        allTracksBeforeDelete = allTracksBeforeDelete,
                        clearProgress = collectionProgressStore::clearProgress,
                        removeTrackCache = mediaCacheManager::removeTrackCache,
                    )
                }
                postSuccess("已删除 ${tracks.size} 首曲目")
            }.onFailure { err ->
                postError("批量删除失败：${err.message ?: "未知错误"}")
            }.also {
                reconcileLibraryFromDisk()
            }
        }
    }

    fun updateTrackMeta(trackId: String, title: String, artist: String) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty()) {
            postError("歌名不能为空")
            return
        }
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.patchTrack(
                    trackId,
                    TrackPatch(title = cleanTitle, artist = cleanArtist),
                )
                playbackController.onTrackUpdated(updated)
                _uiState.update { st ->
                    st.copy(tracks = st.tracks.map { if (it.id == updated.id) updated else it })
                }
                postSuccess("已保存曲目信息")
            }.onFailure { err ->
                postError("保存曲目信息失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun updateTrackTrim(trackId: String, trimStart: Double, trimEnd: Double) {
        if (!isValidTrimRange(trimStart, trimEnd)) {
            postError("裁剪区间无效：终点需大于起点 0.5 秒以上")
            return
        }
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.patchTrack(
                    trackId,
                    TrackPatch(trimStart = trimStart, trimEnd = trimEnd),
                )
                playbackController.onTrackUpdated(updated)
                _uiState.update { st ->
                    st.copy(tracks = st.tracks.map { if (it.id == updated.id) updated else it })
                }
                postSuccess("已保存裁剪区间")
            }.onFailure { err ->
                postError("保存裁剪区间失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun splitTrackChapters(track: TrackItem) {
        if (track.source != "bilibili" || track.duration <= 360L) {
            postMessage("仅支持时长超过 6 分钟的 B 站视频", NoticeTone.INFO)
            return
        }
        viewModelScope.launch {
            runCatching { gateway.splitChapters(track.id) }
                .onSuccess { result ->
                    val snapshot = libraryMutations.reload()
                    playbackController.syncLibraryTracks(snapshot.tracks)
                    val chapterKey = track.bvid.trim().takeIf { it.isNotEmpty() }?.let { "chapter:$it" }
                    _uiState.update {
                        it.withTracks(snapshot.tracks).copy(
                            playlists = snapshot.playlists,
                            settings = snapshot.settings,
                            pendingExpandCollectionKey = chapterKey,
                        )
                    }
                    postSuccess("已拆出 ${result.count} 集章节合集（并同步创建歌单「${result.playlist.name}」）")
                }
                .onFailure { err ->
                    postError("章节拆分失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun cyclePlayMode(silent: Boolean = false) {
        val mode = playbackController.cyclePlayMode()
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.patchSettings(SettingsPatch(playMode = mode.wireValue))
                _uiState.update { it.copy(settings = updated) }
            }.onFailure { err ->
                postError("保存播放模式失败：${err.message ?: "未知错误"}")
            }
        }
        if (ToastNoticePolicy.shouldEmitForPlayModeCycle(silent)) {
            postMessage(mode.labelZh, NoticeTone.INFO)
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackController.setPlaybackSpeed(speed)
    }

    fun setSleepTimer(option: SleepTimerOption) {
        playbackController.setSleepTimer(option)
    }

    // --- Lyrics Closure (Search / Apply / Paste / Delete+Refresh) ---

    fun clearLyricSearchResults() {
        lyricSearchJob?.cancel()
        lyricSearchRequestId.incrementAndGet()
        _uiState.update { it.copy(isSearchingLyrics = false, lyricSearchResults = emptyList()) }
    }

    fun searchLyricsForCurrentTrack(query: String) {
        val track = playbackController.state.value.currentTrack ?: return
        if (!canMutateLyricsForTrack(track)) {
            postMessage("试听曲目请先加入曲库后再搜索替换歌词", NoticeTone.INFO)
            return
        }
        val q = query.trim().ifEmpty { track.lyricsTitle }
        lyricSearchJob?.cancel()
        val reqId = lyricSearchRequestId.incrementAndGet()
        lyricSearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearchingLyrics = true) }
            runCatchingNonCancellation { gateway.searchLyrics(track.id, q) }
                .onSuccess { results ->
                    if (lyricSearchRequestId.get() != reqId) return@launch
                    _uiState.update { it.copy(isSearchingLyrics = false, lyricSearchResults = results) }
                    if (results.isEmpty()) {
                        postMessage("未找到匹配歌词，可尝试简化关键词", NoticeTone.INFO)
                    }
                }
                .onFailure { err ->
                    if (lyricSearchRequestId.get() != reqId) return@launch
                    _uiState.update { it.copy(isSearchingLyrics = false) }
                    postError("搜索歌词失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun applyLyricCandidate(candidate: LyricSearchResult, trackId: String?) {
        val track = playbackController.state.value.currentTrack ?: return
        if (track.id != trackId) return
        if (!canMutateLyricsForTrack(track)) {
            postMessage("试听曲目请先加入曲库后再保存歌词", NoticeTone.INFO)
            return
        }
        val offset = playbackController.state.value.lyricOffsetSec
        val payload = UniffiCoreGateway.buildCandidateSavePayload(candidate)
        viewModelScope.launch {
            runCatchingNonCancellation { gateway.saveLyrics(track.id, payload, offset) }
                .onSuccess { doc ->
                    if (playbackController.state.value.currentTrack?.id != track.id) return@onSuccess
                    playbackController.applySavedLyrics(doc)
                    postSuccess("已切换歌词")
                }
                .onFailure { err ->
                    postError("应用歌词失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun saveCustomLyricsForCurrentTrack(rawText: String, trackId: String?) {
        val track = playbackController.state.value.currentTrack ?: return
        if (track.id != trackId) return
        if (!canMutateLyricsForTrack(track)) {
            postMessage("试听曲目请先加入曲库后再保存自定义歌词", NoticeTone.INFO)
            return
        }
        val clean = rawText.trim()
        if (clean.isEmpty()) {
            postError("歌词内容不能为空")
            return
        }
        val offset = playbackController.state.value.lyricOffsetSec
        viewModelScope.launch {
            runCatchingNonCancellation { gateway.saveLyrics(track.id, clean, offset) }
                .onSuccess { doc ->
                    if (playbackController.state.value.currentTrack?.id != track.id) return@onSuccess
                    playbackController.applySavedLyrics(doc)
                    postSuccess("已保存自定义歌词（${doc.lines.size} 行）")
                }
                .onFailure { err ->
                    postError("保存歌词失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun deleteAndRefreshLyricsForCurrentTrack(trackId: String?) {
        val track = playbackController.state.value.currentTrack ?: return
        if (track.id != trackId) return
        viewModelScope.launch {
            runCatchingNonCancellation {
                if (!track.isPreview) gateway.deleteLyrics(track.id)
                val fresh = gateway.playbackLyrics(track, refresh = true)
                if (playbackState.value.currentTrack?.id != track.id) return@launch
                playbackController.applySavedLyrics(fresh)
                if (track.isPreview) {
                    postSuccess(if (fresh.lines.isNotEmpty()) "已重新获取试听歌词" else "暂无匹配歌词")
                } else {
                    postSuccess(if (fresh.lines.isNotEmpty()) "已重新匹配歌词" else "已清除自定义歌词")
                }
            }.onFailure { err ->
                postError("重刷歌词失败：${err.message ?: "未知错误"}")
            }
        }
    }

    // --- Playlists ---

    fun createPlaylist(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        viewModelScope.launch {
            runCatching {
                val created = libraryMutations.createPlaylist(clean)
                _uiState.update { it.copy(playlists = listOf(created) + it.playlists) }
                postSuccess("已创建歌单「$clean」")
            }.onFailure { err ->
                postError("创建歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        playlistReorderCoordinator.invalidate(playlistId)
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.renamePlaylist(playlistId, clean)
                _uiState.update { it.copy(playlists = it.playlists.withPlaylistMutation(updated)) }
                postSuccess("已重命名为「$clean」")
            }.onFailure { err ->
                postError("重命名失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun addTrackToPlaylist(playlistId: String, trackId: String) {
        playlistReorderCoordinator.invalidate(playlistId)
        viewModelScope.launch {
            runCatching {
                val mutation = libraryMutations.addTrackToPlaylist(playlistId, trackId)
                _uiState.update { it.copy(playlists = it.playlists.withPlaylistMutation(mutation.playlist)) }
                if (mutation.changed) {
                    postSuccess("已加入歌单「${mutation.playlist.name}」")
                } else {
                    postMessage("已在歌单「${mutation.playlist.name}」中", NoticeTone.INFO)
                }
            }.onFailure { err ->
                postError("添加到歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        playlistReorderCoordinator.invalidate(playlistId)
        viewModelScope.launch {
            val playlist = _uiState.value.playlists.firstOrNull { it.id == playlistId } ?: return@launch
            val removedIndex = playlist.trackIds.indexOf(trackId)
            if (removedIndex < 0) return@launch
            runCatching {
                val mutation = libraryMutations.removeTrackFromPlaylist(playlistId, trackId)
                _uiState.update { it.copy(playlists = it.playlists.withPlaylistMutation(mutation.playlist)) }
                val title = _uiState.value.tracks.firstOrNull { it.id == trackId }?.title ?: "曲目"
                postUndoBanner(
                    message = "已移出歌单「${playlist.name}」：$title",
                ) {
                    viewModelScope.launch {
                        val current = _uiState.value.playlists
                            .firstOrNull { it.id == playlistId } ?: playlist
                        runCatching {
                            val restored = libraryMutations.updatePlaylistTracks(
                                playlistId = playlistId,
                                trackIds = insertTrackIdAt(current.trackIds, trackId, removedIndex),
                            )
                            _uiState.update { it.copy(playlists = it.playlists.withPlaylistMutation(restored.playlist)) }
                        }.onFailure { err ->
                            postError("恢复曲目失败：${err.message ?: "未知错误"}")
                        }
                    }
                }
            }.onFailure { err ->
                postError("移出歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun removeTracksFromPlaylist(playlistId: String, trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        playlistReorderCoordinator.invalidate(playlistId)
        viewModelScope.launch {
            val playlist = _uiState.value.playlists.firstOrNull { it.id == playlistId } ?: return@launch
            val removeSet = trackIds.toSet()
            val removedIds = playlist.trackIds.filter { it in removeSet }
            if (removedIds.isEmpty()) return@launch
            runCatching {
                val mutation = libraryMutations.removeTracksFromPlaylist(playlistId, removedIds)
                _uiState.update { it.copy(playlists = it.playlists.withPlaylistMutation(mutation.playlist)) }
                val label = if (removedIds.size == 1) {
                    val title = _uiState.value.tracks.firstOrNull { it.id == removedIds.first() }?.title ?: "曲目"
                    "已移出歌单「${playlist.name}」：$title"
                } else {
                    "已从歌单「${playlist.name}」移出 ${removedIds.size} 首曲目"
                }
                postUndoBanner(message = label) {
                    viewModelScope.launch {
                        val current = _uiState.value.playlists
                            .firstOrNull { it.id == playlistId } ?: playlist
                        val restored = restoreTrackIdsAtOriginalPositions(
                            currentIds = current.trackIds,
                            removedIds = removedIds,
                            originalIds = playlist.trackIds,
                        )
                        runCatching {
                            val restoredMutation = libraryMutations.updatePlaylistTracks(playlistId, restored)
                            _uiState.update {
                                it.copy(playlists = it.playlists.withPlaylistMutation(restoredMutation.playlist))
                            }
                        }.onFailure { err ->
                            postError("恢复曲目失败：${err.message ?: "未知错误"}")
                        }
                    }
                }
            }.onFailure { err ->
                postError("移出歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun deletePlaylist(playlist: PlaylistItem) {
        playlistReorderCoordinator.invalidate(playlist.id)
        viewModelScope.launch {
            runCatching {
                libraryMutations.deletePlaylist(playlist.id)
                playbackController.onPlaylistDeleted(playlist.id)
                _uiState.update {
                    it.copy(playlists = it.playlists.filterNot { row -> row.id == playlist.id })
                }
                postSuccess("已删除歌单「${playlist.name}」")
            }.onFailure { err ->
                postError("删除歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun createPlaylistAndAddTrack(name: String, trackId: String) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        viewModelScope.launch {
            runCatching {
                val created = libraryMutations.createPlaylist(clean, listOf(trackId))
                _uiState.update { it.copy(playlists = listOf(created) + it.playlists) }
                postSuccess("已创建并加入歌单「$clean」")
            }.onFailure { err ->
                postError("创建歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun setPlaylistDefaultPlayMode(playlistId: String, mode: PlayMode?) {
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.setPlaylistDefaultPlayMode(playlistId, mode)
                _uiState.update { it.copy(playlists = it.playlists.withPlaylistMutation(updated)) }
                postSuccess(
                    if (mode == null) "歌单默认模式：跟随全局" else "歌单默认模式：${mode.labelZh}",
                )
            }.onFailure { err ->
                postError("更新歌单默认播放模式失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun playPlaylist(playlist: PlaylistItem, forceShuffle: Boolean = false) {
        val trackMap = _uiState.value.tracks.associateBy { it.id }
        val ordered = playlist.trackIds.mapNotNull { trackMap[it] }
        if (ordered.isEmpty()) {
            postMessage("歌单暂无可播放曲目", NoticeTone.INFO)
            return
        }
        val source = QueueSource.playlist(playlist.id, playlist.name)
        if (forceShuffle) {
            startShuffled(ordered, source = source)
            return
        }
        val preferredMode = playlist.resolvedDefaultPlayMode
        val mode = queueStartMode(playlistDefaultMode = preferredMode)
        playbackController.playQueue(
            ordered, 0, source = source,
            playModeOverride = mode.playModeOverride,
            modeOverride = mode.modeOverride,
        )
        if (preferredMode != null) {
            postMessage("已按歌单偏好切换为：${preferredMode.labelZh}", NoticeTone.INFO)
        }
    }

    // --- Discover / Search / Favorites (with Refresh & Pagination) ---

    fun selectDiscoverSubTab(tab: DiscoverSubTab) {
        _uiState.update {
            it.copy(
                discoverSubTab = tab,
                favSelectionMode = false,
                favSelectedKeys = emptySet(),
            )
        }
        if (tab == DiscoverSubTab.FAVORITES && _uiState.value.favFolders.isEmpty() && _uiState.value.settings.hasCookie) {
            refreshFavorites(silent = false)
        }
    }

    fun selectDiscoverMode(mode: DiscoverRecommendMode) {
        if (_uiState.value.discoverMode == mode) return
        _uiState.update { stateAfterDiscoverChannelChange(it, discoverMode = mode) }
        refreshDiscover()
    }

    fun selectUpFilter(upMid: String) {
        val clean = upMid.trim().ifBlank { "all" }
        if (_uiState.value.selectedUpMid == clean) return
        val isUpsMode = _uiState.value.discoverMode == DiscoverRecommendMode.UPS
        _uiState.update {
            if (isUpsMode) stateAfterDiscoverChannelChange(it, selectedUpMid = clean)
            else it.copy(selectedUpMid = clean)
        }
        if (isUpsMode) refreshDiscover()
    }

    fun selectUpSortOrder(order: UpSortOrder) {
        if (_uiState.value.upSortOrder == order) return
        val isUpsMode = _uiState.value.discoverMode == DiscoverRecommendMode.UPS
        _uiState.update {
            if (isUpsMode) stateAfterDiscoverChannelChange(it, upSortOrder = order)
            else it.copy(upSortOrder = order)
        }
        if (isUpsMode) refreshDiscover()
    }

    fun refreshDiscover(silent: Boolean = false) {
        discoverJob?.cancel()
        val reqId = discoverRequestId.incrementAndGet()
        val request = resolveDiscoverFeedRequest(_uiState.value, page = 1)
        discoverJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingDiscover = true,
                    isLoadingMoreDiscover = false,
                    discoverError = null,
                    discoverLoadMoreError = null,
                )
            }
            runCatchingNonCancellation {
                gateway.getDiscoverFeed(
                    category = request.mode.wireValue,
                    page = request.page,
                    upMid = request.upMid,
                    order = request.order.wireValue,
                )
            }
                .onSuccess { list ->
                    if (discoverRequestId.get() != reqId) return@launch
                    _uiState.update {
                        it.copy(
                            discoverItems = list,
                            discoverPage = 1,
                            isLoadingDiscover = false,
                            hasMoreDiscover = list.isNotEmpty(),
                            discoverError = null,
                            discoverLoadMoreError = null,
                        )
                    }
                }
                .onFailure { err ->
                    if (discoverRequestId.get() != reqId) return@launch
                    val detail = normalizeErrorDetail(err.message, "网络连接失败，请稍后重试")
                    val hadItems = _uiState.value.discoverItems.isNotEmpty()
                    _uiState.update {
                        it.copy(
                            isLoadingDiscover = false,
                            discoverError = detail,
                            discoverLoadMoreError = null,
                        )
                    }
                    // BW-091: suppress duplicate global Toast when full-screen error card is already shown on empty list.
                    if (!silent && hadItems) {
                        postError(formatUserError("刷新推荐失败", detail, "网络连接失败，请稍后重试"))
                    }
                }
        }
    }

    /**
     * Advances Discover recommendations to the next batch (`discoverPage + 1`), automatically
     * wrapping back to `page = 1` when the next page is empty (matching desktop `web/app.js`, `LD-11`).
     */
    fun nextDiscoverBatch() {
        discoverJob?.cancel()
        val reqId = discoverRequestId.incrementAndGet()
        val targetPage = _uiState.value.discoverPage.coerceAtLeast(1) + 1
        val request = resolveDiscoverFeedRequest(_uiState.value, page = targetPage)
        discoverJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingDiscover = true,
                    isLoadingMoreDiscover = false,
                    discoverError = null,
                    discoverLoadMoreError = null,
                )
            }
            runCatchingNonCancellation {
                loadDiscoverBatch(targetPage) { page ->
                    gateway.getDiscoverFeed(
                        category = request.mode.wireValue,
                        page = page,
                        upMid = request.upMid,
                        order = request.order.wireValue,
                    )
                }
            }
                .onSuccess { (effectivePage, list) ->
                    if (discoverRequestId.get() != reqId) return@launch
                    val hasNewItems = hasNewRecommendations(_uiState.value.discoverItems, list)
                    _uiState.update {
                        it.copy(
                            discoverItems = list.ifEmpty { it.discoverItems },
                            discoverPage = effectivePage,
                            isLoadingDiscover = false,
                            hasMoreDiscover = list.isNotEmpty(),
                            discoverError = null,
                            discoverLoadMoreError = null,
                        )
                    }
                    if (!hasNewItems) postMessage("暂无更多新推荐")
                }
                .onFailure { err ->
                    if (discoverRequestId.get() != reqId) return@launch
                    val detail = normalizeErrorDetail(err.message, "换一批失败，请稍后重试")
                    val hadItems = _uiState.value.discoverItems.isNotEmpty()
                    _uiState.update { st ->
                        st.copy(
                            isLoadingDiscover = false,
                            discoverError = if (st.discoverItems.isEmpty()) detail else st.discoverError,
                        )
                    }
                    if (hadItems) {
                        postError(formatUserError("换一批失败", detail, "请稍后重试"))
                    }
                }
        }
    }

    fun loadMoreDiscover() {
        val st = _uiState.value
        if (st.isLoadingDiscover || st.isLoadingMoreDiscover || !st.hasMoreDiscover) return
        val request = resolveDiscoverFeedRequest(st, page = st.discoverPage + 1)
        discoverJob?.cancel()
        val reqId = discoverRequestId.incrementAndGet()
        discoverJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreDiscover = true, discoverLoadMoreError = null) }
            runCatchingNonCancellation {
                gateway.getDiscoverFeed(
                    category = request.mode.wireValue,
                    page = request.page,
                    upMid = request.upMid,
                    order = request.order.wireValue,
                )
            }
                .onSuccess { more ->
                    if (discoverRequestId.get() != reqId) return@launch
                    _uiState.update { current ->
                        val existingKeys = current.discoverItems.map { it.identityKey() }.toHashSet()
                        val fresh = more.filter { existingKeys.add(it.identityKey()) }
                        current.copy(
                            discoverItems = current.discoverItems + fresh,
                            discoverPage = request.page,
                            isLoadingMoreDiscover = false,
                            hasMoreDiscover = fresh.isNotEmpty(),
                            discoverLoadMoreError = null,
                        )
                    }
                }
                .onFailure { err ->
                    if (discoverRequestId.get() != reqId) return@launch
                    val detail = err.message ?: "加载更多推荐失败"
                    _uiState.update {
                        it.copy(
                            isLoadingMoreDiscover = false,
                            discoverLoadMoreError = detail,
                        )
                    }
                    postError("加载更多推荐失败：$detail")
                }
        }
    }

    fun updateSearchQuery(query: String) {
        if (query.isBlank()) return clearSearchQuery()
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun clearSearchQuery() {
        searchJob?.cancel()
        searchRequestId.incrementAndGet()
        _uiState.update { it.clearedSearch() }
    }

    fun searchFromHistory(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        _uiState.update { it.copy(searchQuery = clean) }
        runSearchFor(clean)
    }

    fun runSearch() {
        runSearchFor(_uiState.value.searchQuery.trim())
    }

    fun refreshSearch() {
        val committed = _uiState.value.committedSearchQuery
        if (committed.isNotBlank()) runSearchFor(committed)
    }

    private fun runSearchFor(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            postError("请输入搜索关键词")
            return
        }
        recordSearchHistory(q)
        val request = resolveSearchRequest(_uiState.value.copy(committedSearchQuery = q), page = 1)
        searchJob?.cancel()
        val reqId = searchRequestId.incrementAndGet()
        searchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    committedSearchQuery = q,
                    searchResults = emptyList(),
                    hasMoreSearch = false,
                    isLoadingMoreSearch = false,
                    searchLoadMoreError = null,
                    isSearching = true,
                    hasSearched = true,
                    searchPage = 1,
                    searchError = null,
                )
            }
            runCatchingNonCancellation {
                gateway.searchBilibili(
                    keyword = request.keyword,
                    page = request.page,
                    order = request.order.wireValue,
                )
            }
                .onSuccess { results ->
                    if (searchRequestId.get() != reqId) return@launch
                    _uiState.update {
                        it.copy(
                            searchResults = results,
                            searchPage = 1,
                            isSearching = false,
                            hasMoreSearch = results.isNotEmpty(),
                            searchError = null,
                        )
                    }
                }
                .onFailure { err ->
                    if (searchRequestId.get() != reqId) return@launch
                    val detail = normalizeErrorDetail(err.message, "网络请求失败，请检查网络后重试")
                    _uiState.update {
                        it.copy(
                            isSearching = false,
                            searchResults = emptyList(),
                            hasMoreSearch = false,
                            searchError = detail,
                        )
                    }
                }
        }
    }

    fun selectSearchSortOrder(order: SearchSortOrder) {
        if (_uiState.value.searchSortOrder == order) return
        _uiState.update { it.copy(searchSortOrder = order) }
        if (_uiState.value.hasSearched) refreshSearch()
    }

    fun loadMoreSearch() {
        val st = _uiState.value
        val q = st.committedSearchQuery.trim()
        if (q.isEmpty() || st.isSearching || st.isLoadingMoreSearch || !st.hasMoreSearch) return
        val request = resolveSearchRequest(st, page = st.searchPage + 1)
        searchJob?.cancel()
        val reqId = searchRequestId.incrementAndGet()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreSearch = true, searchLoadMoreError = null) }
            runCatchingNonCancellation {
                gateway.searchBilibili(
                    keyword = request.keyword,
                    page = request.page,
                    order = request.order.wireValue,
                )
            }
                .onSuccess { more ->
                    if (searchRequestId.get() != reqId) return@launch
                    _uiState.update { current ->
                        val existingKeys = current.searchResults.map { it.identityKey() }.toHashSet()
                        val fresh = more.filter { existingKeys.add(it.identityKey()) }
                        current.copy(
                            searchResults = current.searchResults + fresh,
                            searchPage = request.page,
                            isLoadingMoreSearch = false,
                            hasMoreSearch = fresh.isNotEmpty(),
                            searchLoadMoreError = null,
                        )
                    }
                }
                .onFailure { err ->
                    if (searchRequestId.get() != reqId) return@launch
                    val detail = err.message ?: "加载更多搜索结果失败"
                    _uiState.update { it.copy(isLoadingMoreSearch = false, searchLoadMoreError = detail) }
                    postError("加载更多搜索结果失败：$detail")
                }
        }
    }

    fun removeSearchHistoryItem(query: String) {
        val next = _uiState.value.searchHistory.filterNot { it == query }
        saveSearchHistory(next)
        _uiState.update { it.copy(searchHistory = next) }
    }

    fun clearSearchHistory() {
        saveSearchHistory(emptyList())
        _uiState.update { it.copy(searchHistory = emptyList()) }
    }

    fun refreshFavorites(silent: Boolean = false) {
        if (!_uiState.value.settings.hasCookie) return
        favJob?.cancel()
        val reqId = favRequestId.incrementAndGet()
        val generation = accountGeneration
        favJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingFav = true, isLoadingMoreFav = false, favLoadMoreError = null, favError = null) }
            runCatchingNonCancellation { gateway.getFavoriteFoldersV2(includeCollected = true) }
                .onSuccess { bundle ->
                    if (favRequestId.get() != reqId || generation != accountGeneration) return@launch
                    val folders = bundle.merged()
                    val currentState = _uiState.value
                    val nextCategory = resolveFavCategoryForRefresh(
                        currentFilter = currentState.favCategoryFilter,
                        folders = folders,
                    )
                    val visible = filterFavFolders(folders, nextCategory)
                    val targetFolder = resolveFavTargetFolderForRefresh(
                        visibleFolders = visible,
                        preferredKey = currentState.selectedFavFolderKey,
                        preferredId = currentState.selectedFavFolderId,
                    )
                    var itemsErr: String? = null
                    val favPageResult = targetFolder?.takeUnless { it.invalid }?.let { folder ->
                        runCatchingNonCancellation {
                            gateway.getCollectionItemsV2(
                                mediaId = folder.effectiveMediaId,
                                kind = folder.resolvedKind,
                                upperMid = folder.upperMid,
                                page = 1,
                                fetchAll = false,
                            )
                        }.onFailure { e -> itemsErr = e.message ?: "加载收藏夹内容失败" }
                            .getOrNull()
                    }
                    if (favRequestId.get() != reqId || generation != accountGeneration) return@launch
                    val favItems = favPageResult?.items.orEmpty()
                    val hasMore = favPageResult?.hasMore == true && favItems.isNotEmpty()
                    _uiState.update {
                        it.copy(
                            favFolders = folders,
                            favCategoryFilter = nextCategory,
                            selectedFavFolderId = targetFolder?.id,
                            selectedFavFolderKey = targetFolder?.compositeKey,
                            favItems = favItems,
                            favPage = 1,
                            isLoadingFav = false,
                            isLoadingMoreFav = false,
                            hasMoreFav = hasMore,
                            favError = itemsErr,
                            favLoadMoreError = null,
                            favSelectionMode = false,
                            favSelectedKeys = emptySet(),
                        )
                    }
                }
                .onFailure { err ->
                    if (favRequestId.get() != reqId || generation != accountGeneration) return@launch
                    val detail = normalizeErrorDetail(err.message, "网络连接失败，请稍后重试")
                    val hadItems = _uiState.value.favItems.isNotEmpty()
                    _uiState.update { it.copy(isLoadingFav = false, favError = if (silent && !it.settings.hasCookie) null else detail) }
                    if (!silent && hadItems) {
                        postError(formatUserError("加载收藏夹失败", detail, "网络连接失败，请稍后重试"))
                    }
                }
        }
    }

    fun setFavCategoryFilter(filter: FavCategoryFilter) {
        val initial = resolveFavCategoryFilterTransition(_uiState.value, filter)
        if (initial.cancelInFlightLoad) {
            favJob?.cancel()
            favRequestId.incrementAndGet()
        }
        var folderToLoad: FavFolderItem? = null
        var needCancelAfter = false
        _uiState.update { current ->
            val transition = resolveFavCategoryFilterTransition(current, filter)
            folderToLoad = transition.folderToLoad
            needCancelAfter = transition.cancelInFlightLoad && !initial.cancelInFlightLoad
            transition.nextState
        }
        if (needCancelAfter) {
            favJob?.cancel()
            favRequestId.incrementAndGet()
        }
        folderToLoad?.let { selectFavFolder(it) }
    }

    /** Backward-compatible selection by numeric folder ID; prefers [selectFavFolder(FavFolderItem)] or [selectFavFolderByKey]. */
    fun selectFavFolder(folderId: Long) {
        val matched = _uiState.value.favFolders.firstOrNull { it.id == folderId }
        if (matched != null) {
            selectFavFolder(matched)
        } else {
            selectFavFolder(
                FavFolderItem(
                    id = folderId,
                    mediaId = folderId,
                    title = "",
                    kind = FavFolderKind.CREATED.wireValue,
                ),
            )
        }
    }

    fun selectFavFolderByKey(compositeKey: String) {
        val folder = _uiState.value.favFolders.firstOrNull { it.compositeKey == compositeKey } ?: return
        selectFavFolder(folder)
    }

    fun selectFavFolder(folder: FavFolderItem) {
        if (!_uiState.value.settings.hasCookie) return
        if (_uiState.value.importingFavCollection) return
        if (folder.invalid) {
            postMessage("该合集已失效，无法查看内容", NoticeTone.INFO)
            return
        }
        favJob?.cancel()
        val reqId = favRequestId.incrementAndGet()
        val generation = accountGeneration
        favJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedFavFolderId = folder.id,
                    selectedFavFolderKey = folder.compositeKey,
                    isLoadingFav = true,
                    isLoadingMoreFav = false,
                    favLoadMoreError = null,
                    favSelectionMode = false,
                    favItems = emptyList(),
                    favPage = 1,
                    hasMoreFav = false,
                    favError = null,
                    favSelectedKeys = emptySet(),
                )
            }
            runCatchingNonCancellation {
                gateway.getCollectionItemsV2(
                    mediaId = folder.effectiveMediaId,
                    kind = folder.resolvedKind,
                    upperMid = folder.upperMid,
                    page = 1,
                    fetchAll = false,
                )
            }.onSuccess { pageResult ->
                if (favRequestId.get() != reqId || generation != accountGeneration) return@launch
                _uiState.update {
                    it.copy(
                        favItems = pageResult.items,
                        favPage = 1,
                        isLoadingFav = false,
                        hasMoreFav = pageResult.hasMore && pageResult.items.isNotEmpty(),
                        favError = null,
                    )
                }
            }.onFailure { err ->
                if (favRequestId.get() != reqId || generation != accountGeneration) return@launch
                val detail = err.message ?: "加载收藏夹内容失败"
                _uiState.update { it.copy(isLoadingFav = false, favItems = emptyList(), hasMoreFav = false, favError = detail) }
                postError("加载收藏夹内容失败：$detail")
            }
        }
    }

    fun loadMoreFavItems() {
        val st = _uiState.value
        val folder = st.selectedFavFolder() ?: return
        if (folder.invalid || st.isLoadingFav || st.isLoadingMoreFav || !st.hasMoreFav) return
        val nextPage = st.favPage + 1
        favJob?.cancel()
        val reqId = favRequestId.incrementAndGet()
        val generation = accountGeneration
        favJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreFav = true, favLoadMoreError = null) }
            runCatchingNonCancellation {
                gateway.getCollectionItemsV2(
                    mediaId = folder.effectiveMediaId,
                    kind = folder.resolvedKind,
                    upperMid = folder.upperMid,
                    page = nextPage,
                    fetchAll = false,
                )
            }.onSuccess { pageResult ->
                if (favRequestId.get() != reqId || generation != accountGeneration) return@launch
                _uiState.update { current ->
                    current.appendFavoritePageByKey(
                        folderKey = folder.compositeKey,
                        items = pageResult.items,
                        page = nextPage,
                        hasMore = pageResult.hasMore,
                    )
                }
            }.onFailure { err ->
                if (favRequestId.get() != reqId || generation != accountGeneration) return@launch
                val detail = err.message ?: "加载更多收藏失败"
                _uiState.update { it.copy(isLoadingMoreFav = false, favLoadMoreError = detail) }
                postError("加载更多收藏失败：$detail")
            }
        }
    }

    fun setFavSelectionMode(enabled: Boolean) {
        if (enabled && _uiState.value.importingFavCollection) return
        _uiState.update {
            it.copy(
                favSelectionMode = enabled,
                favSelectedKeys = if (enabled) it.favSelectedKeys else emptySet(),
            )
        }
    }

    fun toggleFavItemSelected(item: DiscoverItem) {
        val st = _uiState.value
        if (!st.favSelectionMode) return
        if (st.tracks.findLibraryTrackFor(item) != null) return
        val key = item.identityKey()
        val next = if (key in st.favSelectedKeys) {
            st.favSelectedKeys - key
        } else {
            st.favSelectedKeys + key
        }
        _uiState.update { it.copy(favSelectedKeys = next) }
    }

    fun selectAllFavItemsOnPage() {
        val st = _uiState.value
        if (!st.favSelectionMode) return
        val lookup = DiscoverLibraryLookup(st.tracks)
        val selectable = st.favItems
            .filter { lookup[it] == null }
            .map { it.identityKey() }
            .toSet()
        _uiState.update { it.copy(favSelectedKeys = it.favSelectedKeys + selectable) }
    }

    fun clearFavSelection() {
        _uiState.update { it.copy(favSelectedKeys = emptySet()) }
    }

    fun importSelectedFavItems(autoCreateSameNamePlaylist: Boolean = false) {
        val st = _uiState.value
        if (st.isImportingFavBatch || st.importingFavCollection) return
        val lookup = DiscoverLibraryLookup(st.tracks)
        val selected = st.favItems.filter { it.identityKey() in st.favSelectedKeys && lookup[it] == null }
            .distinctBy { it.identityKey() }
        if (selected.isEmpty()) {
            postError("请至少勾选 1 首曲目")
            return
        }
        val selectedFolder = st.selectedFavFolder()
        val folderKey = selectedFolder?.compositeKey
        val folderName = selectedFolder?.title?.trim().orEmpty().ifBlank { "收藏夹" }
        val playlistName = if (autoCreateSameNamePlaylist) folderName else null
        val generation = accountGeneration
        _uiState.update { it.copy(isImportingFavBatch = true) }
        favBatchJob = viewModelScope.launch {
            try {
                runCatchingNonCancellation {
                    val positions = st.favItems
                        .mapIndexed { i, item -> item.identityKey() to i + 1 }
                        .toMap()
                    val inputs = buildSelectedFavImportInputs(selectedFolder, selected, positions)
                    val previewRefs = selected.map { Triple(previewTrackId(it.bvid, it.cid), it.bvid, it.cid) }
                    val imported = importTracksAndPromote(
                        inputs = inputs,
                        previewRefs = previewRefs,
                        newPlaylistName = playlistName,
                    )
                    if (generation != accountGeneration) return@launch
                    _uiState.update {
                        if (it.selectedFavFolderKey != folderKey) it
                        else it.copy(favSelectionMode = false, favSelectedKeys = emptySet())
                    }
                    val suffix = playlistName?.let { " 并创建歌单「$it」" }.orEmpty()
                    postSuccess("已导入 ${imported.size} 首收藏夹曲目$suffix")
                }.onFailure { err ->
                    if (generation == accountGeneration) {
                        postError("批量导入失败：${err.message ?: "未知错误"}")
                    }
                }
            } finally {
                if (generation == accountGeneration) {
                    _uiState.update { it.copy(isImportingFavBatch = false) }
                }
            }
        }
    }

    /**
     * Fetches all pages of the currently selected favorite folder or subscribed season and imports
     * them as a single Library collection (`collectionId` + `collectionTitle`).
     */
    fun importCurrentFavFolderAll(createSameNamePlaylist: Boolean = false) {
        val st = _uiState.value
        if (!st.settings.hasCookie) {
            postError("请先登录 B 站账号")
            return
        }
        if (st.importingFavCollection || st.isImportingFavBatch) return
        val folder = st.selectedFavFolder()
        if (folder == null || folder.invalid) {
            postError("当前合集或收藏夹不可导入")
            return
        }
        val generation = accountGeneration
        _uiState.update {
            it.copy(
                importingFavCollection = true,
                favSelectionMode = false,
                favSelectedKeys = emptySet(),
            )
        }
        favCollectionImportJob?.cancel()
        favCollectionImportJob = viewModelScope.launch {
            try {
                val result = runCurrentFavFolderFullImport(
                    gateway = gateway,
                    libraryMutations = libraryMutations,
                    folder = folder,
                    createSameNamePlaylist = createSameNamePlaylist,
                    isAuthValid = { generation == accountGeneration && _uiState.value.settings.hasCookie },
                )
                if (generation != accountGeneration) return@launch
                result.onSuccess { outcome ->
                    if (outcome.abortedForAuth) return@onSuccess
                    runCatchingNonCancellation {
                        val snapshot = libraryMutations.cachedSnapshot() ?: libraryMutations.reload()
                        promoteQueuedPreviewsFrom(outcome.importedTracks, snapshot.tracks)
                        playbackController.syncLibraryTracks(snapshot.tracks)
                        _uiState.update {
                            it.withTracks(snapshot.tracks).copy(
                                playlists = snapshot.playlists,
                                settings = snapshot.settings,
                            )
                        }
                    }.onFailure { err ->
                        postError("刷新曲库失败：${err.message ?: "未知错误"}")
                    }
                    if (outcome.importedTracks.isEmpty()) {
                        postMessage("「${folder.title}」暂无可导入曲目", NoticeTone.INFO)
                    } else {
                        val plSuffix = if (createSameNamePlaylist) "并创建同名歌单" else ""
                        postSuccess("已整套导入「${folder.title}」（共 ${outcome.importedTracks.size} 首）$plSuffix")
                    }
                }.onFailure { err ->
                    postError("整套导入失败：${err.message ?: "未知错误"}")
                }
            } finally {
                if (generation == accountGeneration) {
                    _uiState.update { it.copy(importingFavCollection = false) }
                }
            }
        }
    }

    // --- Batch Subscribed Collections / Favorite Folders Sheet (Decision A-04) ---

    fun openBatchSubscribedSheet() {
        val st = _uiState.value
        if (!st.settings.hasCookie) {
            postError("请先登录 B 站账号")
            return
        }
        val defaultCategory = if (st.favFolders.any { it.isCollected }) {
            FavCategoryFilter.COLLECTED
        } else {
            FavCategoryFilter.ALL
        }
        _uiState.update {
            it.copy(
                batchSubscribed = BatchSubscribedUiState(
                    visible = true,
                    categoryFilter = defaultCategory,
                ),
            )
        }
        if (st.favFolders.isEmpty()) {
            refreshBatchSubscribedFolders()
        }
    }

    fun closeBatchSubscribedSheet() {
        _uiState.update { stateAfterCloseBatchSubscribed(it) }
    }

    fun setBatchSubscribedCategoryFilter(filter: FavCategoryFilter) {
        _uiState.update { st ->
            if (st.batchSubscribed.running) st
            else st.copy(batchSubscribed = st.batchSubscribed.copy(categoryFilter = filter))
        }
    }

    fun setBatchSubscribedSearchQuery(query: String) {
        _uiState.update { st ->
            if (st.batchSubscribed.running) st
            else st.copy(batchSubscribed = st.batchSubscribed.copy(searchQuery = query))
        }
    }

    fun toggleBatchSubscribedSelection(compositeKey: String) {
        _uiState.update { st ->
            if (st.batchSubscribed.running) return@update st
            val folder = st.favFolders.firstOrNull { it.compositeKey == compositeKey } ?: return@update st
            if (folder.invalid || folder.mediaCount <= 0) return@update st
            val next = if (compositeKey in st.batchSubscribed.selectedKeys) {
                st.batchSubscribed.selectedKeys - compositeKey
            } else {
                st.batchSubscribed.selectedKeys + compositeKey
            }
            st.copy(batchSubscribed = st.batchSubscribed.copy(selectedKeys = next, summaryMessage = null))
        }
    }

    fun selectAllVisibleBatchSubscribed() {
        _uiState.update { st ->
            if (st.batchSubscribed.running) return@update st
            val selectable = st.visibleBatchSubscribedFolders()
                .filter { !it.invalid && it.mediaCount > 0 }
                .map { it.compositeKey }
                .toSet()
            st.copy(
                batchSubscribed = st.batchSubscribed.copy(
                    selectedKeys = st.batchSubscribed.selectedKeys + selectable,
                    summaryMessage = null,
                ),
            )
        }
    }

    fun clearBatchSubscribedSelection() {
        _uiState.update { st ->
            if (st.batchSubscribed.running) st
            else st.copy(batchSubscribed = st.batchSubscribed.copy(selectedKeys = emptySet(), summaryMessage = null))
        }
    }

    fun refreshBatchSubscribedFolders() {
        val st = _uiState.value
        if (st.batchSubscribed.running || st.batchSubscribed.isLoadingFolders || !st.settings.hasCookie) return
        val generation = accountGeneration
        _uiState.update { current ->
            current.copy(batchSubscribed = current.batchSubscribed.copy(isLoadingFolders = true))
        }
        viewModelScope.launch {
            runCatchingNonCancellation { gateway.getFavoriteFoldersV2(includeCollected = true) }
                .onSuccess { bundle ->
                    if (generation != accountGeneration) return@launch
                    val merged = bundle.merged()
                    val validKeys = merged
                        .filter { !it.invalid && it.mediaCount > 0 }
                        .map { it.compositeKey }
                        .toSet()
                    _uiState.update { current ->
                        val bs = current.batchSubscribed
                        val nextCategory = if (
                            bs.categoryFilter == FavCategoryFilter.COLLECTED &&
                            merged.none { it.isCollected }
                        ) {
                            FavCategoryFilter.ALL
                        } else {
                            bs.categoryFilter
                        }
                        current.copy(
                            favFolders = merged,
                            batchSubscribed = bs.copy(
                                isLoadingFolders = false,
                                categoryFilter = nextCategory,
                                selectedKeys = bs.selectedKeys.intersect(validKeys),
                            ),
                        )
                    }
                }
                .onFailure { err ->
                    if (generation == accountGeneration) {
                        _uiState.update { current ->
                            current.copy(
                                batchSubscribed = current.batchSubscribed.copy(isLoadingFolders = false),
                            )
                        }
                        postError(formatUserError("刷新合集目录失败", err.message, "未知错误"))
                    }
                }
        }
    }

    fun setBatchSubscribedGroupAsCollection(enabled: Boolean) {
        _uiState.update { st ->
            if (st.batchSubscribed.running) st
            else st.copy(batchSubscribed = st.batchSubscribed.copy(groupAsCollection = enabled))
        }
    }

    fun setBatchSubscribedCreatePlaylist(enabled: Boolean) {
        _uiState.update { st ->
            if (st.batchSubscribed.running) st
            else st.copy(batchSubscribed = st.batchSubscribed.copy(createPlaylist = enabled))
        }
    }

    fun requestCancelRemainingBatchSubscribed() {
        _uiState.update { st ->
            if (!st.batchSubscribed.running) st
            else st.copy(batchSubscribed = st.batchSubscribed.copy(cancelRequested = true))
        }
    }

    fun startBatchSubscribedImport() {
        val st = _uiState.value
        if (!st.settings.hasCookie) {
            postError("请先登录 B 站账号")
            return
        }
        val bs = st.batchSubscribed
        if (bs.running) return
        val targets = st.favFolders.filter {
            it.compositeKey in bs.selectedKeys && !it.invalid && it.mediaCount > 0
        }
        if (targets.isEmpty()) {
            postError("请至少勾选 1 个有效的合集或收藏夹")
            return
        }
        val generation = accountGeneration
        batchSubscribedJob?.cancel()
        batchSubscribedJob = viewModelScope.launch {
            val outcome = runCatchingNonCancellation {
                runBatchSubscribedImport(
                gateway = gateway,
                libraryMutations = libraryMutations,
                targets = targets,
                groupAsCollection = bs.groupAsCollection,
                createPlaylist = bs.createPlaylist,
                isAuthValid = { generation == accountGeneration && _uiState.value.settings.hasCookie },
                isCancelRequested = { _uiState.value.batchSubscribed.cancelRequested },
                onStateUpdate = { transform ->
                    if (generation == accountGeneration) {
                        _uiState.update { current ->
                            current.copy(batchSubscribed = transform(current.batchSubscribed))
                        }
                    }
                },
                onBatchCommitted = { imported, snapshot ->
                    if (generation == accountGeneration) {
                        promoteQueuedPreviewsFrom(imported, snapshot.tracks)
                        playbackController.syncLibraryTracks(snapshot.tracks)
                        _uiState.update { current ->
                            current.withTracks(snapshot.tracks).copy(
                                playlists = snapshot.playlists,
                                settings = snapshot.settings,
                            )
                        }
                    }
                },
                )
            }.getOrElse { err ->
                if (generation == accountGeneration) {
                    _uiState.update { current ->
                        current.copy(
                            batchSubscribed = current.batchSubscribed.copy(
                                running = false,
                                cancelRequested = false,
                                currentTitle = "",
                                summaryMessage = "批量导入异常中止：${err.message ?: "未知错误"}",
                            ),
                        )
                    }
                    postError("批量导入失败：${err.message ?: "未知错误"}")
                }
                return@launch
            }
            if (generation != accountGeneration || outcome.abortedForAuth) return@launch
            if (outcome.importedTracksCount > 0) {
                postSuccess(outcome.summaryMessage)
            } else {
                postMessage(outcome.summaryMessage, NoticeTone.INFO)
            }
        }
    }

    private fun promoteQueuedPreviewsFrom(
        imported: List<TrackItem>,
        allLibraryTracks: List<TrackItem>,
    ) {
        if (imported.isEmpty()) return
        val candidates = (imported + allLibraryTracks).filterNot { it.isPreview }
        playbackController.state.value.queue.items
            .filter { it.isPreview }
            .forEach { preview ->
                val real = candidates.firstOrNull {
                    it.bvid == preview.bvid &&
                        (preview.cid == 0L || it.cid == 0L || it.cid == preview.cid)
                }
                if (real != null) {
                    playbackController.promotePreviewTrack(preview.id, real)
                }
            }
    }

    fun clearPriorityUpError() {
        if (_uiState.value.priorityUpError != null) {
            _uiState.update { it.copy(priorityUpError = null) }
        }
    }

    fun addPriorityUp(input: String) {
        val clean = input.trim()
        if (clean.isEmpty()) {
            _uiState.update { it.copy(priorityUpError = "请粘贴 B 站 UP 主空间链接或数字 UID") }
            return
        }
        if (_uiState.value.isAddingPriorityUp) return
        _uiState.update { it.copy(isAddingPriorityUp = true, priorityUpError = null) }
        viewModelScope.launch {
            runCatchingNonCancellation {
                val result = gateway.addPriorityUp(clean)
                result to libraryMutations.reload()
            }.onSuccess { (result, snapshot) ->
                _uiState.update {
                    it.withTracks(snapshot.tracks).copy(
                        priorityUpAddedCount = it.priorityUpAddedCount + if (result.added) 1 else 0,
                        priorityUpError = null,
                        settings = snapshot.settings,
                        playlists = snapshot.playlists,
                    )
                }
                if (result.added) {
                    postSuccess(result.message.ifBlank { "已加入聚合列表" })
                } else {
                    postMessage(result.message.ifBlank { "该 UP 已在聚合列表中" }, NoticeTone.INFO)
                }
                if (_uiState.value.discoverMode == DiscoverRecommendMode.UPS) {
                    refreshDiscover()
                }
            }.onFailure { err ->
                val msg = formatUserError("添加 UP 失败", err.message, "未知错误")
                _uiState.update { it.copy(priorityUpError = msg) }
            }
            _uiState.update { it.copy(isAddingPriorityUp = false) }
        }
    }

    fun deletePriorityUp(mid: Long) {
        _uiState.update { it.copy(priorityUpError = null) }
        viewModelScope.launch {
            runCatchingNonCancellation { gateway.deletePriorityUp(mid) }
                .onSuccess {
                    val snapshot = libraryMutations.reload()
                    _uiState.update { st ->
                        st.withTracks(snapshot.tracks).copy(
                            settings = snapshot.settings,
                            playlists = snapshot.playlists,
                            selectedUpMid = if (st.selectedUpMid == mid.toString()) {
                                "all"
                            } else {
                                st.selectedUpMid
                            },
                        )
                    }
                    postSuccess("已移除 UP 主")
                    if (_uiState.value.discoverMode == DiscoverRecommendMode.UPS) {
                        refreshDiscover()
                    }
                }
                .onFailure { err ->
                    val msg = formatUserError("移除 UP 失败", err.message, "未知错误")
                    _uiState.update { it.copy(priorityUpError = msg) }
                }
        }
    }

    private fun loadSearchHistory(): List<String> {
        val raw = runCatching { discoverPrefs.getString(KEY_SEARCH_HISTORY, null) }.getOrNull()
            ?: return emptyList()
        return runCatching { Json.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_SEARCH_HISTORY)
    }

    private fun saveSearchHistory(history: List<String>) {
        runCatching {
            discoverPrefs.edit { putString(KEY_SEARCH_HISTORY, Json.encodeToString(history)) }
        }
    }

    private fun recordSearchHistory(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val next = mergeSearchHistory(_uiState.value.searchHistory, clean)
        saveSearchHistory(next)
        _uiState.update { it.copy(searchHistory = next) }
    }

    /**
     * User-confirmed unlock after corrupt `library.json` read-only fallback (`BW-002`).
     * Preserves the `.corrupt.*` backup on disk, clears degraded protection, and primes the mutation queue.
     */
    fun acknowledgeCorruptReset() {
        viewModelScope.launch {
            runCatchingNonCancellation {
                val snapshot = libraryMutations.acknowledgeCorruptReset()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.withLibrarySnapshot(snapshot = snapshot) }
                postSuccess("已解锁曲库保存，原损坏文件备份已保留")
            }.onFailure { err ->
                postError(formatUserError("解锁曲库保存失败", err.message, "请重试"))
            }
        }
    }

    // --- Settings, Cache, Auth & SAF Backup Export/Import ---

    fun setEnableHiRes(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.patchSettings(SettingsPatch(enableHiRes = enabled))
                StreamResolutionRegistry.clear()
                _uiState.update { it.copy(settings = updated) }
            }.onFailure { err ->
                postError("更新音质设置失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun setPreferredQn(qn: Int) {
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.patchSettings(SettingsPatch(preferredQn = qn))
                StreamResolutionRegistry.clear()
                _uiState.update { it.copy(settings = updated) }
            }.onFailure { err ->
                postError("更新音质档位失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun setAutoCache(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.patchSettings(SettingsPatch(autoCache = enabled))
                withContext(Dispatchers.IO) {
                    mediaCacheManager.updateSettings(autoCache = updated.autoCache, maxCacheMB = updated.maxCacheMB)
                }
                _uiState.update { it.copy(settings = updated) }
            }.onFailure { err ->
                postError("更新缓存开关失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun setMaxCacheMB(limitMb: Long) {
        viewModelScope.launch {
            runCatching {
                val updated = libraryMutations.patchSettings(SettingsPatch(maxCacheMB = limitMb))
                val stats = withContext(Dispatchers.IO) {
                    mediaCacheManager.updateSettings(autoCache = updated.autoCache, maxCacheMB = updated.maxCacheMB)
                    mediaCacheManager.refreshStats()
                }
                _uiState.update { it.copy(settings = updated, cacheStats = stats) }
            }.onFailure { err ->
                postError("更新缓存上限失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            runCatching {
                val stats = withContext(Dispatchers.IO) {
                    gateway.clearCache()
                    mediaCacheManager.clearAll()
                }
                _uiState.update { it.copy(cacheStats = stats, cachedTrackKeys = emptySet()) }
                postSuccess("已清理本地音频缓存")
            }.onFailure { err ->
                postError("清理缓存失败：${err.message ?: "未知错误"}")
            }
        }
    }

    private fun resetAccountContent() {
        accountGeneration++
        authJob?.cancel()
        cookieJob?.cancel()
        favRequestId.incrementAndGet()
        favJob?.cancel()
        favBatchJob?.cancel()
        favCollectionImportJob?.cancel()
        batchSubscribedJob?.cancel()
        discoverRequestId.incrementAndGet()
        discoverJob?.cancel()
        closeQrDialog()
        StreamHeaderRegistry.clear()
        StreamResolutionRegistry.clear()
        _uiState.update { it.resetAccountContent() }
    }

    fun openQrLogin() = startQrLogin()

    fun startQrLogin() {
        qrCreateJob?.cancel()
        stopQrAutoPolling()
        qrPollInFlight.set(false)
        _uiState.update { it.copy(isCreatingQr = true) }
        qrCreateJob = viewModelScope.launch {
            runCatchingNonCancellation { gateway.createQrLogin() }
                .onSuccess { state ->
                    if (!isActive) return@launch
                    _uiState.update {
                        it.copy(
                            isCreatingQr = false,
                            showQrDialog = true,
                            qrLoginState = state,
                        )
                    }
                    startQrAutoPolling()
                }
                .onFailure { err ->
                    if (!isActive) return@launch
                    _uiState.update {
                        it.copy(
                            isCreatingQr = false,
                            showQrDialog = true,
                            qrLoginState = QrLoginState(QrLoginStatus.ERROR, message = "创建二维码失败，请重试"),
                        )
                    }
                    postError("创建二维码失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun retryQrLogin() {
        startQrLogin()
    }

    fun pollQrLogin() {
        val current = _uiState.value.qrLoginState ?: return
        if (current.qrKey.isBlank()) return
        viewModelScope.launch {
            pollQrOnce(current.qrKey)
        }
    }

    /**
     * Lifecycle hook (`ON_RESUME`, `§5.3`): if QR login polling is active when the user returns
     * from the Bilibili app, immediately trigger a one-shot status poll instead of waiting up to 2s.
     */
    fun onForegroundResumed() {
        val ui = _uiState.value
        val qr = ui.qrLoginState ?: return
        if (!ui.showQrDialog || !qr.isPollingActive || qr.qrKey.isBlank()) return
        viewModelScope.launch {
            pollQrOnce(qr.qrKey)
        }
    }

    /**
     * Convenience hook (`LD-01`) launching the current QR authorization URL inside the installed
     * Bilibili app (`bilibili://browser/?url=...`), falling back to browser when unavailable.
     */
    fun openCurrentQrAuthInBilibiliApp(context: Context): BiliAuthDeepLinkHelper.AuthLaunchResult {
        val qrUrl = _uiState.value.qrLoginState?.qrUrl.orEmpty()
        val result = BiliAuthDeepLinkHelper.openAuthUrl(context, qrUrl)
        when (result) {
            BiliAuthDeepLinkHelper.AuthLaunchResult.OPENED_IN_BILI_APP ->
                postMessage("已调起哔哩哔哩客户端，请在 App 中确认登录", NoticeTone.INFO)
            BiliAuthDeepLinkHelper.AuthLaunchResult.OPENED_IN_BROWSER ->
                postMessage("未检测到哔哩哔哩客户端，可保存二维码后在 App 扫一扫相册登录", NoticeTone.INFO)
            BiliAuthDeepLinkHelper.AuthLaunchResult.FAILED ->
                postError("无法打开授权链接，请保存二维码到相册后扫码")
        }
        return result
    }

    /**
     * Convenience hook (`LD-01`) exporting the current login QR code as a PNG into Gallery
     * (`Pictures/BiliWave`) via `MediaStore`.
     */
    fun saveCurrentQrToGallery(context: Context = app) {
        val qrUrl = _uiState.value.qrLoginState?.qrUrl.orEmpty()
        if (qrUrl.isBlank()) {
            postError("二维码尚未生成，请稍候重试")
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                BiliAuthDeepLinkHelper.saveQrUrlToGallery(context, qrUrl)
            }
            saved.onSuccess {
                postSuccess("二维码已保存到相册，请在哔哩哔哩「扫一扫 → 相册」确认登录")
            }.onFailure { err ->
                postError("保存二维码失败：${err.message ?: "未知错误"}")
            }
        }
    }

    private fun startQrAutoPolling() {
        stopQrAutoPolling()
        qrPollJob = viewModelScope.launch {
            while (isActive) {
                delay(QR_POLL_INTERVAL_MS)
                val ui = _uiState.value
                val qr = ui.qrLoginState
                if (!ui.showQrDialog || qr == null || !qr.isPollingActive || qr.qrKey.isBlank()) {
                    break
                }
                pollQrOnce(qr.qrKey)
            }
        }
    }

    private suspend fun pollQrOnce(qrKey: String) {
        // LD-04: Prevent manual refresh and 2s auto-poll from racing on one-time qrcode_key.
        if (!qrPollInFlight.compareAndSet(false, true)) return
        try {
            val generation = accountGeneration
            runCatchingNonCancellation { authMutex.withLock { gateway.pollQrLogin(qrKey) } }
                .onSuccess { polled ->
                    if (generation != accountGeneration) return@onSuccess
                    var mergedState: QrLoginState? = null
                    _uiState.update { ui ->
                        val current = ui.qrLoginState
                        if (current == null || (current.qrKey.isNotBlank() && current.qrKey != qrKey)) {
                            ui
                        } else {
                            val merged = current.mergePollResult(polled)
                            mergedState = merged
                            ui.copy(qrLoginState = merged)
                        }
                    }
                    val resolved = mergedState ?: return@onSuccess
                    when (resolved.status) {
                        QrLoginStatus.CONFIRMED -> {
                        resetAccountContent()
                            refreshAll()
                            postSuccess("B 站扫码登录成功")
                        }
                        QrLoginStatus.EXPIRED, QrLoginStatus.ERROR -> {
                            stopQrAutoPolling()
                        }
                        else -> Unit
                    }
                }
                .onFailure { err ->
                    if (generation != accountGeneration) return@onFailure
                    _uiState.update { ui ->
                        val current = ui.qrLoginState ?: return@update ui
                        if (current.qrKey != qrKey) return@update ui
                        ui.copy(qrLoginState = current.copy(message = "网络波动，将继续自动检测：${err.message ?: ""}"))
                    }
                }
        } finally {
            qrPollInFlight.set(false)
        }
    }

    private fun stopQrAutoPolling() {
        qrPollJob?.cancel()
        qrPollJob = null
    }

    fun closeQrDialog() {
        qrCreateJob?.cancel()
        qrCreateJob = null
        stopQrAutoPolling()
        qrPollInFlight.set(false)
        _uiState.update { it.copy(isCreatingQr = false, showQrDialog = false, qrLoginState = null) }
    }

    fun openCookieDialog(open: Boolean) {
        _uiState.update { it.copy(showCookieDialog = open, cookieLoginError = null) }
    }

    fun clearCookieLoginError() {
        if (_uiState.value.cookieLoginError != null) {
            _uiState.update { it.copy(cookieLoginError = null) }
        }
    }

    fun submitCookieLogin(sessdata: String, biliJct: String, dedeUserId: String) {
        if (_uiState.value.isSubmittingCookie) return
        _uiState.update { it.copy(isSubmittingCookie = true, cookieLoginError = null) }
        authJob?.cancel()
        val generation = accountGeneration
        cookieJob = viewModelScope.launch {
            runCatchingNonCancellation {
                val updated = authMutex.withLock { gateway.loginWithCookie(sessdata, biliJct, dedeUserId) }
                if (generation != accountGeneration) return@launch
                resetAccountContent()
                _uiState.update { it.copy(settings = updated, showCookieDialog = false, cookieLoginError = null) }
                libraryMutations.updateSettings(updated)
                // LD-06(a): Refresh both favorites and discover after login so risk-blocked feeds recover.
                refreshFavorites(silent = true)
                refreshDiscover(silent = true)
                postSuccess("登录成功")
            }.onFailure { err ->
                val msg = formatUserError("登录失败", err.message, "Cookie 无效或已过期")
                _uiState.update { it.copy(cookieLoginError = msg) }
                if (!_uiState.value.showCookieDialog) {
                    postError(msg)
                }
            }
            _uiState.update { it.copy(isSubmittingCookie = false) }
        }
    }

    /**
     * Refreshes Bilibili session validity against `/x/web-interface/nav` (`LD-06(c)`),
     * clearing stale `settings.user` when cookies expire (`-101`) or healing missing profile info.
     */
    fun refreshAuthStatus(refresh: Boolean = true, silent: Boolean = true) {
        authJob?.cancel()
        val generation = accountGeneration
        authJob = viewModelScope.launch {
            runCatchingNonCancellation { authSession.refresh(refresh) }
                .onSuccess { outcome ->
                    if (generation != accountGeneration) return@launch
                    if (outcome.expired) {
                        // L-05: authoritative `-101` -> Keystore/Rust creds cleared, so the next
                        // `patchSettings` can never resurrect `hasCookie = true`.
                        resetAccountContent()
                        val loggedOut = outcome.loggedOutSettings
                            ?: _uiState.value.settings.copy(hasCookie = false, user = null, dedeUserId = "")
                        libraryMutations.updateSettings(loggedOut)
                        _uiState.update { it.copy(settings = loggedOut) }
                        postMessage("B 站登录已过期，请重新登录", NoticeTone.INFO)
                        refreshDiscover(silent = true)
                        return@launch
                    }
                    val status = outcome.status
                    val previous = _uiState.value.settings
                    val switched = status.user?.mid?.takeIf { it > 0 }?.let {
                        it.toString() != previous.dedeUserId
                    } == true
                    val expired = !status.hasCookie
                    val changed = expired || switched
                    if (changed) resetAccountContent()
                    _uiState.update { st ->
                        val nextUid = status.user?.mid?.takeUnless { expired }?.takeIf { it > 0L }?.toString()
                            ?: if (!expired) st.settings.dedeUserId else ""
                        st.copy(
                            settings = st.settings.copy(
                                hasCookie = !expired,
                                user = status.user.takeUnless { expired },
                                dedeUserId = nextUid,
                            ),
                        )
                    }
                    libraryMutations.updateSettings(_uiState.value.settings)
                    if (changed) {
                        refreshDiscover(silent = true)
                        if (!expired) refreshFavorites(silent = true)
                    }
                }
                .onFailure { err ->
                    if (!silent) {
                        postError("刷新账号状态失败：${err.message ?: "请检查网络后重试"}")
                    }
                }
        }
    }

    fun logout() {
        resetAccountContent()
        _uiState.update {
            it.copy(settings = it.settings.copy(hasCookie = false, user = null, dedeUserId = ""))
        }
        val generation = accountGeneration
        viewModelScope.launch {
            runCatchingNonCancellation {
                val updated = authSession.logout()
                if (generation != accountGeneration) return@launch
                libraryMutations.updateSettings(updated)
                _uiState.update { it.copy(settings = updated) }
                refreshDiscover(silent = true)
                postSuccess("已退出登录")
            }.onFailure { err ->
                refreshAll()
                postError("退出登录失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun openExportImportDialog() {
        viewModelScope.launch {
            runCatching { gateway.exportSanitizedLibraryJson() }
                .onSuccess { json ->
                    _uiState.update {
                        it.copy(
                            showExportImportDialog = true,
                            exportedLibraryJson = json,
                            backupImportError = null,
                        )
                    }
                }
                .onFailure { err ->
                    postError(formatUserError("导出失败", err.message, "未知错误"))
                }
        }
    }

    fun closeExportImportDialog() {
        if (_uiState.value.isImportingBackup) return
        backupReadJob?.cancel()
        _uiState.update {
            it.copy(
                showExportImportDialog = false,
                exportedLibraryJson = "",
                pendingBackup = null,
                backupImportError = null,
            )
        }
    }

    fun clearBackupImportError() {
        if (_uiState.value.backupImportError != null) {
            _uiState.update { it.copy(backupImportError = null) }
        }
    }

    fun importSanitizedLibraryJson(rawJson: String) = prepareBackup { rawJson }

    private fun prepareBackup(read: () -> String) {
        if (_uiState.value.isImportingBackup) return
        backupReadJob?.cancel()
        _uiState.update { it.copy(backupImportError = null) }
        backupReadJob = viewModelScope.launch {
            runCatchingNonCancellation { withContext(Dispatchers.IO) { BackupPreview.parse(read()) } }
                .onSuccess { preview -> _uiState.update { it.copy(pendingBackup = preview, backupImportError = null) } }
                .onFailure {
                    val msg = "无法读取备份，请检查文件和曲库格式"
                    _uiState.update { it.copy(backupImportError = msg) }
                    if (!_uiState.value.showExportImportDialog) {
                        postError(msg)
                    }
                }
        }
    }

    fun cancelBackupImport() {
        if (!_uiState.value.isImportingBackup) {
            _uiState.update { it.copy(pendingBackup = null, backupImportError = null) }
        }
    }

    fun confirmBackupImport(mode: LibraryImportMode = LibraryImportMode.REPLACE) {
        val preview = _uiState.value.pendingBackup ?: return
        if (_uiState.value.isImportingBackup) return
        _uiState.update { it.copy(isImportingBackup = true, backupImportError = null) }
        playlistReorderCoordinator.cancelAll()
        viewModelScope.launch {
            runCatchingNonCancellation {
                // BW-010 / BW-019: route v2 backup import (replace or merge) through `libraryMutations`
                // inside its Mutex so `cached` & `mutationVersion` stay authoritative.
                val snapshot = libraryMutations.importSanitizedLibraryJson(preview.json, mode)
                snapshot.syncImportedSettings(
                    updateCache = { autoCache, maxCacheMB ->
                        withContext(Dispatchers.IO) { mediaCacheManager.updateSettings(autoCache, maxCacheMB) }
                    },
                    syncTracks = playbackController::syncLibraryTracks,
                    setMode = { playbackController.setPlayMode(it) },
                )
                _uiState.update { it.afterBackupImport(snapshot) }
                postSuccess(formatBackupImportSummary(snapshot, mode))
            }.onFailure {
                val msg = "导入失败，请检查备份和存储空间"
                _uiState.update { it.copy(isImportingBackup = false, backupImportError = msg) }
                if (!_uiState.value.showExportImportDialog) {
                    postError(msg)
                }
            }
        }
    }

    fun exportLibraryToUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val json = gateway.exportSanitizedLibraryJson()
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("无法写入所选文件")
                }
                postSuccess("已导出曲库备份文件")
            }.onFailure { err ->
                postError("导出文件失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun importLibraryFromUri(uri: Uri) = prepareBackup {
        app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("无法读取所选文件")
    }

    // --- In-App Update Check, Download & Install (Batch U3) ---

    private fun scheduleAutoUpdateCheck() {
        autoUpdateJob?.cancel()
        autoUpdateJob = viewModelScope.launch {
            delay(UpdateManager.AUTO_CHECK_STARTUP_DELAY_MS)
            val nowMs = System.currentTimeMillis()
            if (!UpdateManager.shouldAutoCheck(
                    autoEnabled = updateManager.isAutoCheckEnabled(),
                    lastCheckMs = updateManager.lastCheckEpochMs(),
                    nowMs = nowMs,
                )
            ) {
                return@launch
            }
            runCatchingNonCancellation {
                gateway.checkUpdate(
                    currentVersion = BuildConfig.VERSION_NAME,
                    target = UpdateManager.TARGET_ANDROID_ARM64,
                )
            }.onSuccess { info ->
                updateManager.recordLastCheckEpochMs(System.currentTimeMillis())
                if (info.hasUpdate) {
                    val shouldPrompt = UpdateManager.shouldPromptUpdate(
                        info = info,
                        ignoredVersion = updateManager.ignoredVersion(),
                        isManual = false,
                    )
                    _uiState.update { st ->
                        st.copy(
                            availableUpdate = info,
                            showUpdateDialog = st.showUpdateDialog || shouldPrompt,
                        )
                    }
                } else {
                    _uiState.update { it.copy(availableUpdate = null) }
                }
            }
            // Silent on network/check error during automatic startup check (zero toast).
        }
    }

    fun checkForUpdatesManual() {
        if (_uiState.value.isCheckingUpdate) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingUpdate = true) }
            runCatchingNonCancellation {
                gateway.checkUpdate(
                    currentVersion = BuildConfig.VERSION_NAME,
                    target = UpdateManager.TARGET_ANDROID_ARM64,
                )
            }.onSuccess { info ->
                updateManager.recordLastCheckEpochMs(System.currentTimeMillis())
                val shouldPrompt = UpdateManager.shouldPromptUpdate(
                    info = info,
                    ignoredVersion = updateManager.ignoredVersion(),
                    isManual = true,
                )
                if (shouldPrompt) {
                    _downloadProgressState.value = UpdateDownloadState.Idle
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = info,
                            showUpdateDialog = true,
                        )
                    }
                } else {
                    _uiState.update { it.copy(isCheckingUpdate = false, availableUpdate = null) }
                    postSuccess("已是最新版本 v${BuildConfig.VERSION_NAME}")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isCheckingUpdate = false) }
                postError("检查更新失败：${err.message ?: "请检查网络后重试"}")
            }
        }
    }

    fun setAutoCheckUpdate(enabled: Boolean) {
        updateManager.setAutoCheckEnabled(enabled)
        _uiState.update { it.copy(autoCheckUpdate = enabled) }
    }

    fun openUpdateDialog() {
        if (_uiState.value.availableUpdate != null) {
            _uiState.update { it.copy(showUpdateDialog = true) }
        }
    }

    fun dismissUpdateDialog() {
        // AU-13(c): Cancel any in-flight APK download when the sheet is dismissed so it never
        // keeps downloading silently and pops up the system installer unexpectedly later.
        if (updateDownloadJob?.isActive == true) {
            updateDownloadJob?.cancel()
            updateDownloadJob = null
        }
        if (_downloadProgressState.value is UpdateDownloadState.Downloading ||
            _downloadProgressState.value is UpdateDownloadState.Verifying
        ) {
            _downloadProgressState.value = UpdateDownloadState.Idle
        }
        _uiState.update { it.copy(showUpdateDialog = false) }
    }

    fun ignoreUpdateVersion(version: String) {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        updateManager.setIgnoredVersion(version)
        _downloadProgressState.value = UpdateDownloadState.Idle
        _uiState.update { it.copy(showUpdateDialog = false) }
        val clean = UpdateManager.normalizeVersion(version)
        if (clean.isNotEmpty()) {
            postMessage("已忽略版本 v$clean", NoticeTone.INFO)
        }
    }

    fun downloadAndInstallUpdate(info: UpdateCheckInfo) {
        // AU-13 / DEC-2: Enforce arm64-v8a ABI + allowlisted URL + Fail-Closed SHA-256 before downloading.
        val eligibilityError = UpdateManager.validateInAppDownloadEligibility(info)
        if (eligibilityError != null) {
            _downloadProgressState.value = UpdateDownloadState.Error(eligibilityError)
            postError(eligibilityError)
            return
        }

        val currentState = _downloadProgressState.value
        if (currentState is UpdateDownloadState.ReadyToInstall && currentState.apkFile.exists()) {
            launchInstallerForApk(currentState.apkFile)
            return
        }
        if (currentState is UpdateDownloadState.NeedsInstallPermission && currentState.apkFile.exists()) {
            launchInstallerForApk(currentState.apkFile)
            return
        }

        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            _downloadProgressState.value = UpdateDownloadState.Downloading(
                downloadedBytes = 0L,
                totalBytes = info.assetSizeBytes ?: -1L,
            )
            when (
                val result = updateManager.downloadApk(
                    info = info,
                    onProgress = { downloaded, total ->
                        _downloadProgressState.value = UpdateDownloadState.Downloading(downloaded, total)
                    },
                    onVerifying = {
                        _downloadProgressState.value = UpdateDownloadState.Verifying
                    },
                )
            ) {
                is UpdateDownloadResult.ReadyToInstall -> {
                    launchInstallerForApk(result.apkFile)
                }
                is UpdateDownloadResult.Failed -> {
                    _downloadProgressState.value = UpdateDownloadState.Error(result.message)
                    postError(result.message)
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        _downloadProgressState.value = UpdateDownloadState.Idle
    }

    fun retryInstallDownloadedUpdate() {
        val apkFile = when (val st = _downloadProgressState.value) {
            is UpdateDownloadState.ReadyToInstall -> st.apkFile
            is UpdateDownloadState.NeedsInstallPermission -> st.apkFile
            else -> null
        } ?: return
        launchInstallerForApk(apkFile)
    }

    private fun launchInstallerForApk(apkFile: File) {
        when (val result = updateManager.launchApkInstaller(app, apkFile)) {
            UpdateInstallLaunchResult.Launched -> {
                _downloadProgressState.value = UpdateDownloadState.ReadyToInstall(apkFile)
            }
            UpdateInstallLaunchResult.PermissionRequired -> {
                _downloadProgressState.value = UpdateDownloadState.NeedsInstallPermission(apkFile)
                val opened = updateManager.openUnknownAppSourcesSettings(app)
                if (opened) {
                    postMessage("请开启「允许安装未知应用」后返回继续安装", NoticeTone.INFO)
                } else {
                    postError("请在系统设置中允许 BiliWave 安装应用更新")
                }
            }
            is UpdateInstallLaunchResult.Failed -> {
                _downloadProgressState.value = UpdateDownloadState.Error(result.message)
                postError(result.message)
            }
        }
    }

    override fun onCleared() {
        qrCreateJob?.cancel()
        stopQrAutoPolling()
        discoverJob?.cancel()
        searchJob?.cancel()
        favJob?.cancel()
        resolveJob?.cancel()
        lyricSearchJob?.cancel()
        autoUpdateJob?.cancel()
        updateDownloadJob?.cancel()
        undoDismissJob?.cancel()
        playlistReorderCoordinator.cancelAll()
        // NOTE (A-02): Do NOT release `playbackController` here — it is process-scoped in BiliWaveApplication!
        super.onCleared()
    }

    data class QueueModeResolution(
        val playModeOverride: PlayMode?,
        val nextOverrideActive: Boolean,
        val modeOverride: QueueModeOverride = QueueModeOverride.None,
    )

    data class DiscoverFeedRequest(
        val mode: DiscoverRecommendMode,
        val page: Int,
        val upMid: String,
        val order: UpSortOrder,
    )

    data class SearchRequest(
        val keyword: String,
        val page: Int,
        val order: SearchSortOrder,
    )

    sealed interface IncomingShareResolution {
        data object Blank : IncomingShareResolution
        data object Invalid : IncomingShareResolution
        data class Valid(val extractedInput: String) : IncomingShareResolution
    }

    /**
     * Per-playlist debounced (300ms) reorder coordinator with monotonic version tokens (`BW-045`)
     * so rapid drag steps collapse into one write and stale responses never snap order backward.
     */
    internal class PlaylistReorderCoordinator(
        private val scope: CoroutineScope,
        private val commitOrder: suspend (playlistId: String, trackIds: List<String>) -> PlaylistItem,
        private val debounceMs: Long = REORDER_DEBOUNCE_MS,
    ) {
        private data class Slot(
            var version: Long = 0L,
            var job: Job? = null,
            var baseline: PlaylistItem? = null,
        )

        private val slots = HashMap<String, Slot>()

        fun submit(
            playlistId: String,
            baselinePlaylist: PlaylistItem,
            nextTrackIds: List<String>,
            onCommitted: (PlaylistItem) -> Unit,
            onFailed: (rollbackPlaylist: PlaylistItem, error: Throwable) -> Unit,
        ) {
            val slot = slots.getOrPut(playlistId) { Slot() }
            if (slot.baseline == null) {
                slot.baseline = baselinePlaylist
            }
            val expectedVersion = ++slot.version
            slot.job?.cancel()
            slot.job = scope.launch {
                if (debounceMs > 0L) delay(debounceMs)
                if (slots[playlistId]?.version != expectedVersion) return@launch
                val result = runCatchingNonCancellation {
                    commitOrder(playlistId, nextTrackIds)
                }
                val liveSlot = slots[playlistId]
                if (liveSlot == null || liveSlot.version != expectedVersion) return@launch
                val rollback = liveSlot.baseline ?: baselinePlaylist
                liveSlot.baseline = null
                result.onSuccess { committed ->
                    onCommitted(committed)
                }.onFailure { err ->
                    onFailed(rollback, err)
                }
            }
        }

        fun invalidate(playlistId: String) {
            val slot = slots[playlistId] ?: return
            slot.version++
            slot.job?.cancel()
            slot.job = null
            slot.baseline = null
        }

        fun cancelAll() {
            slots.values.forEach { slot ->
                slot.version++
                slot.job?.cancel()
                slot.job = null
                slot.baseline = null
            }
            slots.clear()
        }

        companion object {
            const val REORDER_DEBOUNCE_MS = 300L
        }
    }

    /**
     * Per-track sequence guard for optimistic favorite toggles (`BW-078`) preventing stale
     * responses or failures from rolling back a newer user tap.
     */
    internal class TrackFavoriteCoordinator(
        private val libraryMutations: LibraryMutationQueue,
    ) {
        sealed interface Outcome {
            data class Applied(val track: TrackItem) : Outcome
            data object Stale : Outcome
            data class Failed(val error: Throwable, val authoritativeTrack: TrackItem?) : Outcome
        }

        private val sequenceByTrack = HashMap<String, Long>()
        private val lock = Any()

        fun nextSequence(trackId: String): Long = synchronized(lock) {
            val next = (sequenceByTrack[trackId] ?: 0L) + 1L
            sequenceByTrack[trackId] = next
            next
        }

        fun currentSequence(trackId: String): Long = synchronized(lock) {
            sequenceByTrack[trackId] ?: 0L
        }

        suspend fun commit(trackId: String, targetFavorite: Boolean, seq: Long): Outcome {
            val result = runCatchingNonCancellation {
                libraryMutations.setFavorite(trackId, targetFavorite)
            }
            if (currentSequence(trackId) != seq) {
                return Outcome.Stale
            }
            return result.fold(
                onSuccess = { Outcome.Applied(it) },
                onFailure = { err ->
                    val authoritative = libraryMutations.cachedSnapshot()
                        ?.tracks
                        ?.firstOrNull { it.id == trackId }
                    Outcome.Failed(err, authoritative)
                },
            )
        }
    }

    companion object {
        private const val QR_POLL_INTERVAL_MS = 2_000L
        private const val KEY_SEARCH_HISTORY = "discover_search_history"
        private const val KEY_LIBRARY_SORT = "library_sort_order"
        private const val KEY_REVERSED_COLLECTIONS = "reversed_collection_keys"
        private const val MAX_SEARCH_HISTORY = 10
        internal const val INVALID_SHARE_TEXT_MESSAGE = "未在分享内容中识别到有效的 B 站链接或 BV 号"

        /**
         * Formats the user-facing toast summary for v2 sanitized backup restore (`BW-019`),
         * surfacing filtered dead local tracks and cleaned orphan local audio counts when present.
         */
        internal fun formatBackupImportSummary(
            snapshot: LibrarySnapshot,
            mode: LibraryImportMode,
        ): String {
            val report = snapshot.importReport
            return buildString {
                if (mode == LibraryImportMode.MERGE) {
                    val added = report?.importedTracks ?: snapshot.tracks.size
                    append("已合并导入 $added 首新曲目")
                    val playlists = report?.importedPlaylists ?: 0
                    if (playlists > 0) append("、$playlists 个歌单")
                    append("（当前共 ${snapshot.tracks.size} 首）")
                } else {
                    append("已覆盖恢复曲库（共 ${report?.importedTracks ?: snapshot.tracks.size} 首）")
                }
                val skippedDead = report?.skippedDeadLocalTracks ?: 0
                if (skippedDead > 0) {
                    append("，已过滤 $skippedDead 首失效本地曲目")
                }
                val cleanedOrphans = report?.cleanedOrphanLocalFiles ?: 0
                if (cleanedOrphans > 0) {
                    append("，已清理 $cleanedOrphans 个孤儿本地音频")
                }
            }
        }

        /**
         * Loads the library for a ViewModel startup (`BW-007`): consumes [coldStartSnapshot] once
         * on cold start, and always queries `libraryMutations.refreshIfCurrent` (calling fresh
         * `gateway.loadLibrary()`) when [coldStartSnapshot] is `null` on Activity/ViewModel recreation.
         */
        internal suspend fun loadLibraryForViewModelStart(
            coldStartSnapshot: LibrarySnapshot?,
            libraryMutations: LibraryMutationQueue,
            startVersion: Long = libraryMutations.mutationVersion,
        ): LibrarySnapshot? {
            if (coldStartSnapshot != null) {
                libraryMutations.prime(coldStartSnapshot)
                return coldStartSnapshot
            }
            return libraryMutations.refreshIfCurrent(startVersion)
        }

        /** Classifies incoming `ACTION_SEND` shared text (`BW-085`). */
        fun resolveIncomingShareText(sharedText: String?): IncomingShareResolution {
            val raw = sharedText?.trim().orEmpty()
            if (raw.isEmpty()) return IncomingShareResolution.Blank
            val extracted = ShareUrlExtractor.extractInputForResolve(raw)
                ?: return IncomingShareResolution.Invalid
            return IncomingShareResolution.Valid(extracted)
        }

        /**
         * Checks whether a resolved candidate is already present in [tracks] via [DiscoverLibraryLookup],
         * covering both exact `(bvid, cid)` multi-P entries and wildcard `cid == 0L` matches (`BW-085`).
         */
        fun isCandidateInLibrary(
            candidate: ResolvedBiliCandidate,
            tracks: List<TrackItem>,
        ): Boolean = isCandidateInLibrary(candidate, DiscoverLibraryLookup(tracks))

        internal fun isCandidateInLibrary(
            candidate: ResolvedBiliCandidate,
            lookup: DiscoverLibraryLookup,
        ): Boolean = lookup[
            DiscoverItem(
                bvid = candidate.bvid,
                cid = candidate.cid,
                title = candidate.title,
                artist = candidate.artist,
            ),
        ] != null

        /**
         * Returns candidate indices not yet present in [tracks] via [DiscoverLibraryLookup],
         * covering `cid == 0L` wildcard entries (`BW-085`, ready for Wave 2 `LibraryScreen`).
         */
        fun findMissingCandidateIndices(
            candidates: List<ResolvedBiliCandidate>,
            tracks: List<TrackItem>,
        ): List<Int> {
            val lookup = DiscoverLibraryLookup(tracks)
            return candidates.indices.filter { idx -> !isCandidateInLibrary(candidates[idx], lookup) }
        }

        /**
         * Precomputes `trackId -> collection membership` (`F-01`) so playback progress persistence
         * is O(1) instead of scanning the whole library on every 500ms tick.
         *
         * The ordered list respects the collection's canonical order and the user's
         * `reversedCollectionKeys` preference, matching what `playCollection` feeds the queue.
         */
        fun buildCollectionMembershipIndex(
            tracks: List<TrackItem>,
            reversedCollectionKeys: Set<String> = emptySet(),
        ): Map<String, CollectionMembership> {
            if (tracks.isEmpty()) return emptyMap()
            val result = HashMap<String, CollectionMembership>(tracks.size)
            val groups = tracks.groupBy { LibraryCollectionGrouper.groupKeyForTrack(it) }
            for ((key, members) in groups) {
                if (key == null || members.size < 2) continue
                val kind = LibraryCollectionGrouper.kindForGroupKey(key)
                val ordered = LibraryCollectionGrouper.sortCollectionTracks(
                    tracks = members,
                    kind = kind,
                    reversed = key in reversedCollectionKeys,
                )
                val membership = CollectionMembership(collectionKey = key, orderedTracks = ordered)
                ordered.forEach { result[it.id] = membership }
            }
            return result
        }

        /**
         * Runs [block] like `runCatching`, except [CancellationException] is ALWAYS rethrown (`LD-10`)
         * so cancelled requests can never surface "Job was cancelled" or overwrite newer state.
         */
        internal inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> {
            return try {
                Result.success(block())
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                Result.failure(err)
            }
        }

        /**
         * Returns `true` only for formal library tracks; preview tracks (`preview_*`) must never
         * invoke formal lyric save/search/delete APIs (`AU-09`).
         */
        fun canMutateLyricsForTrack(track: TrackItem?): Boolean =
            track != null && !track.isPreview

        /**
         * Resolves collection playback track ordering (`AU-14`), respecting `reversedCollectionKeys`
         * when starting a collection from its card play/resume button (`startTrack == null`).
         */
        fun resolveCollectionPlaybackOrder(
            collection: LibraryCollectionItem,
            startTrack: TrackItem?,
            reversedCollectionKeys: Set<String>,
        ): List<TrackItem> {
            if (startTrack != null) return collection.tracks
            val reversed = collection.key in reversedCollectionKeys
            return LibraryCollectionGrouper.sortCollectionTracks(
                collection.tracks,
                collection.kind,
                reversed = reversed,
            )
        }

        internal suspend fun loadDiscoverBatch(
            targetPage: Int,
            fetch: suspend (Int) -> List<DiscoverItem>,
        ): Pair<Int, List<DiscoverItem>> {
            val next = fetch(targetPage)
            return if (next.isEmpty()) 1 to fetch(1) else targetPage to next
        }

        internal fun hasNewRecommendations(current: List<DiscoverItem>, incoming: List<DiscoverItem>): Boolean {
            val known = current.mapTo(hashSetOf()) { it.identityKey() }
            return incoming.any { it.identityKey() !in known }
        }

        /**
         * Clears stale Discover list items and resets pagination on channel/UP/sort switch (`LD-12`)
         * so old items never linger if the new channel request fails.
         */
        internal fun stateAfterDiscoverChannelChange(
            current: BiliWaveUiState,
            discoverMode: DiscoverRecommendMode = current.discoverMode,
            selectedUpMid: String = current.selectedUpMid,
            upSortOrder: UpSortOrder = current.upSortOrder,
        ): BiliWaveUiState = current.copy(
            discoverMode = discoverMode,
            selectedUpMid = selectedUpMid,
            upSortOrder = upSortOrder,
            discoverItems = emptyList(),
            discoverPage = 1,
            hasMoreDiscover = true,
            discoverError = null,
            discoverLoadMoreError = null,
        )

        /**
         * Returns `true` when navigating to the Discover tab should automatically retry a failed
         * cold-start load (`LD-12`).
         */
        internal fun shouldAutoRetryDiscoverOnTabSelect(state: BiliWaveUiState): Boolean =
            state.discoverItems.isEmpty() && state.discoverError != null && !state.isLoadingDiscover

        private val SINGER_AFTER_BRACKET_REGEX = Regex(
            """》\s*[\-–—|｜]\s*([^\s\-–—|｜‘'"【(（]{1,28})""",
        )
        private val SINGER_IN_BRACKETS_REGEX = Regex(
            """【[^】|｜]{1,36}[|｜]\s*([^】]{1,24})】""",
        )
        private val TAG_WORD_REGEX = Regex("(?i)(无损|Hi-?Res|音质|歌词|原唱|翻唱)")

        /**
         * Resolves the effective [PlayMode] override when starting a queue from a Playlist or Library.
         *
         * - If the target playlist specifies a `defaultPlayMode`, applies it and marks temporary override active.
         * - If a temporary override was active and the user switches to a follow-global playlist or Library view,
         *   reverts cleanly back to [globalPlayMode] and clears the temporary override flag.
         * - Otherwise leaves the current active mode unchanged (`playModeOverride = null`).
         */
        fun resolveEffectiveModeForQueueStart(
            playlistDefaultMode: PlayMode?,
            globalPlayMode: PlayMode,
            wasOverrideActive: Boolean,
            playlistId: String = "",
        ): QueueModeResolution = when {
            playlistDefaultMode != null -> QueueModeResolution(
                playModeOverride = playlistDefaultMode,
                nextOverrideActive = true,
                modeOverride = QueueModeOverride.PlaylistDefault(playlistId),
            )
            wasOverrideActive -> QueueModeResolution(
                playModeOverride = globalPlayMode,
                nextOverrideActive = false,
                modeOverride = QueueModeOverride.None,
            )
            else -> QueueModeResolution(
                playModeOverride = null,
                nextOverrideActive = false,
                modeOverride = QueueModeOverride.None,
            )
        }

        /**
         * Anti-shuffle guard for audiobook/multi-P collections (`DEC-3`):
         * If global or active playback mode is [PlayMode.SHUFFLE], temporarily switches to
         * [PlayMode.ORDER_ONCE] without changing `settings.playMode`.
         */
        fun resolveCollectionModeOverride(
            globalPlayMode: PlayMode,
            currentActiveMode: PlayMode,
            wasOverrideActive: Boolean,
            collectionKey: String = "",
        ): QueueModeResolution = when {
            globalPlayMode == PlayMode.SHUFFLE || currentActiveMode == PlayMode.SHUFFLE -> QueueModeResolution(
                playModeOverride = PlayMode.ORDER_ONCE,
                nextOverrideActive = true,
                modeOverride = QueueModeOverride.CollectionGuard(collectionKey),
            )
            wasOverrideActive -> QueueModeResolution(
                playModeOverride = globalPlayMode,
                nextOverrideActive = false,
                modeOverride = QueueModeOverride.None,
            )
            else -> QueueModeResolution(
                playModeOverride = null,
                nextOverrideActive = false,
                modeOverride = QueueModeOverride.None,
            )
        }

        fun isTrackCachedForUi(track: TrackItem, cachedTrackKeys: Set<String>): Boolean {
            if (!track.localPath.isNullOrBlank()) return true
            if (track.cached) return true
            return cachedTrackKeys.contains(MediaCacheManager.cacheKeyForTrack(track))
        }

        fun resolveLibraryQueueSource(state: BiliWaveUiState): QueueSource {
            val query = state.librarySearchQuery.trim()
            return when {
                query.isNotEmpty() -> QueueSource.librarySearch(query)
                state.libraryFilterTab == LibraryFilterTab.COLLECTIONS && LibraryCollectionGrouper.hasAnyCollections(state.tracks) -> QueueSource(
                    type = QueueSourceType.LIBRARY_ALL,
                    id = "library_collections",
                    label = "曲库合集",
                )
                state.favoritesOnly && state.cachedOnly -> QueueSource(
                    type = QueueSourceType.LIBRARY_FAVORITES,
                    id = "library_favorites_cached",
                    label = "我喜欢 · 离线已缓存",
                )
                state.favoritesOnly -> QueueSource.libraryFavorites()
                state.cachedOnly -> QueueSource.libraryCached()
                else -> QueueSource.libraryAll()
            }
        }

        internal fun stateAfterSelectTab(current: BiliWaveUiState, tab: MainTab): BiliWaveUiState =
            if (tab != MainTab.DISCOVER) {
                current.copy(
                    selectedTab = tab,
                    favSelectionMode = false,
                    favSelectedKeys = emptySet(),
                )
            } else {
                current.copy(selectedTab = tab)
            }

        /**
         * Strips duplicated nested upstream error prefixes such as
         * `上游请求失败：上游请求失败：...` or repeated `刷新推荐失败：...` (`BW-091`).
         */
        fun normalizeErrorDetail(raw: String?, fallback: String = "网络连接失败，请稍后重试"): String {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return fallback
            val segments = cleaned
                .split('：', ':')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (segments.size <= 1) return cleaned
            val deduped = ArrayList<String>(segments.size)
            for (seg in segments) {
                if (deduped.lastOrNull() != seg) {
                    deduped.add(seg)
                }
            }
            return deduped.joinToString("：").ifBlank { fallback }
        }

        fun formatUserError(prefix: String, rawDetail: String?, fallback: String = "未知错误"): String {
            val cleanPrefix = prefix.trim().trimEnd('：', ':')
            val detail = normalizeErrorDetail(rawDetail, fallback)
            if (cleanPrefix.isEmpty()) return detail
            if (detail == cleanPrefix || detail.startsWith("$cleanPrefix：") || detail.startsWith("$cleanPrefix:")) {
                return detail
            }
            return "$cleanPrefix：$detail"
        }

        /** Pure state transition opening the root import dialog (`D-01=A`, `D-02=A`). */
        internal fun stateAfterOpenImportDialog(
            current: BiliWaveUiState,
            prefill: String = "",
            selectLibrary: Boolean = false,
            autoPlay: Boolean = false,
            candidates: List<ResolvedBiliCandidate> = emptyList(),
        ): BiliWaveUiState {
            val base = if (selectLibrary) stateAfterSelectTab(current, MainTab.LIBRARY) else current
            return base.copy(
                showImportDialog = true,
                importAutoPlay = autoPlay,
                importInputText = prefill,
                resolvedCandidates = candidates,
                resolveInputOutcome = null,
                previewUseSeason = false,
                isResolving = false,
                importErrorMessage = null,
                resolveSessionId = current.resolveSessionId + 1L,
            )
        }

        /** Navigates to [MainTab.LIBRARY] and optionally requests expanding a target collection card. */
        internal fun stateAfterNavigateToLibrary(
            current: BiliWaveUiState,
            expandCollectionKey: String? = null,
        ): BiliWaveUiState {
            val base = stateAfterSelectTab(current, MainTab.LIBRARY)
            return if (!expandCollectionKey.isNullOrBlank()) {
                base.copy(pendingExpandCollectionKey = expandCollectionKey)
            } else {
                base
            }
        }

        internal data class ImportSuccessToastSpec(
            val message: String,
            val actionLabel: String? = null,
            val targetCollectionKey: String? = null,
        )

        /**
         * Resolves post-import success toast copy and optional non-Library jump action (`D-01=A`):
         * - Already on [MainTab.LIBRARY] or nothing added -> plain success toast (`actionLabel == null`).
         * - Off Library + grouped collection without playlist -> `"查看合集"` expanding that collection.
         * - Off Library otherwise -> `"去曲库"` switching to [MainTab.LIBRARY].
         */
        internal fun resolveImportSuccessToastSpec(
            selectedTab: MainTab,
            inputs: List<TrackImportInput>,
            added: List<TrackItem>,
            allTracks: List<TrackItem>,
            cleanPlaylistName: String?,
        ): ImportSuccessToastSpec {
            val groupedAsCollection = inputs.size > 1 && (
                inputs.firstOrNull()?.collectionId != null ||
                    inputs.map { it.bvid }.distinct().size == 1
                )
            val plSuffix = cleanPlaylistName?.let { "并创建歌单「$it」" }.orEmpty()
            val colSuffix = if (groupedAsCollection && cleanPlaylistName == null) "，已归入曲库合集" else ""
            val message = "已导入 ${added.size} 首曲目$plSuffix$colSuffix"
            if (added.isEmpty() || selectedTab == MainTab.LIBRARY) {
                return ImportSuccessToastSpec(message = message)
            }
            val collectionKey = if (groupedAsCollection && cleanPlaylistName == null) {
                LibraryCollectionGrouper.findCollectionForTrack(allTracks, added.first())?.key
            } else {
                null
            }
            return if (collectionKey != null) {
                ImportSuccessToastSpec(
                    message = message,
                    actionLabel = "查看合集",
                    targetCollectionKey = collectionKey,
                )
            } else {
                ImportSuccessToastSpec(
                    message = message,
                    actionLabel = "去曲库",
                    targetCollectionKey = null,
                )
            }
        }

        /**
         * Returns the subset of [deletedTracks] that have no remaining sibling in
         * [allTracksBeforeDelete] sharing the same non-blank `cacheKey`.
         */
        fun tracksWithoutRemainingCacheSibling(
            deletedTracks: List<TrackItem>,
            allTracksBeforeDelete: List<TrackItem>,
        ): List<TrackItem> {
            if (deletedTracks.isEmpty()) return emptyList()
            val deleteIds = deletedTracks.mapTo(HashSet()) { it.id }
            val remainingTracks = allTracksBeforeDelete.filterNot { it.id in deleteIds }
            return deletedTracks.filter { track ->
                val key = track.cacheKey
                key.isNullOrBlank() || remainingTracks.none { it.cacheKey == key }
            }
        }

        /**
         * Post-delete cleanup shared by [deleteTrack], [deleteTracks], and [deleteCollection]:
         * clears collection progress (when provided), each deleted track's long-audio progress key,
         * and evicts audio cache only for tracks with no remaining sibling sharing `cacheKey`.
         */
        internal fun cleanupDeletedTrackResources(
            deletedTracks: List<TrackItem>,
            allTracksBeforeDelete: List<TrackItem>,
            collectionKey: String? = null,
            clearProgress: (String) -> Unit,
            removeTrackCache: (TrackItem) -> Unit,
        ) {
            if (!collectionKey.isNullOrBlank()) {
                clearProgress(collectionKey)
            }
            deletedTracks.forEach { track ->
                clearProgress("track:${track.id}")
            }
            tracksWithoutRemainingCacheSibling(deletedTracks, allTracksBeforeDelete)
                .forEach(removeTrackCache)
        }

        /**
         * Flattens grouped Library entries into the exact playback order shown by `LibraryScreen`,
         * preserving intra-collection episode ordering under every sort order.
         */
        fun visibleLibraryTracksForPlayback(state: BiliWaveUiState): List<TrackItem> {
            val effectiveFilterTab =
                if (state.libraryFilterTab == LibraryFilterTab.COLLECTIONS &&
                    !LibraryCollectionGrouper.hasAnyCollections(state.tracks)
                ) {
                    LibraryFilterTab.ALL
                } else {
                    state.libraryFilterTab
                }
            return LibraryCollectionGrouper.buildEntries(
                allTracks = state.tracks,
                sortOrder = state.librarySortOrder,
                filterTab = effectiveFilterTab,
                cachedTrackKeys = state.cachedTrackKeys,
                searchQuery = state.librarySearchQuery,
                reversedCollectionKeys = state.reversedCollectionKeys,
            ).flatMap { entry ->
                when (entry) {
                    is LibraryDisplayEntry.SingleTrack -> listOf(entry.track)
                    is LibraryDisplayEntry.Collection -> entry.collection.tracks
                }
            }
        }

        fun filterLibraryTracks(state: BiliWaveUiState): List<TrackItem> {
            val q = state.librarySearchQuery.trim()
            val collectionGroupCounts = if (state.libraryFilterTab == LibraryFilterTab.COLLECTIONS) {
                state.tracks.mapNotNull { LibraryCollectionGrouper.groupKeyForTrack(it) }
                    .groupingBy { it }
                    .eachCount()
            } else {
                emptyMap()
            }
            val filtered = state.tracks.filter { track ->
                val matchesFav = !state.favoritesOnly || track.favorite
                val matchesCached = !state.cachedOnly || isTrackCachedForUi(track, state.cachedTrackKeys)
                val matchesCollections = state.libraryFilterTab != LibraryFilterTab.COLLECTIONS ||
                    LibraryCollectionGrouper.groupKeyForTrack(track)?.let { (collectionGroupCounts[it] ?: 0) >= 2 } == true
                val matchesQuery = q.isEmpty() ||
                    track.title.contains(q, ignoreCase = true) ||
                    track.artist.contains(q, ignoreCase = true) ||
                    track.album.contains(q, ignoreCase = true) ||
                    (track.collectionTitle?.contains(q, ignoreCase = true) == true) ||
                    track.bvid.contains(q, ignoreCase = true)
                matchesFav && matchesCached && matchesCollections && matchesQuery
            }
            return sortLibraryTracks(filtered, state.librarySortOrder)
        }

        /** Pure 4-way library sort; Kotlin's stable sort preserves insertion order on ties. */
        fun sortLibraryTracks(tracks: List<TrackItem>, order: LibrarySortOrder): List<TrackItem> =
            when (order) {
                LibrarySortOrder.ADDED_DESC -> tracks.sortedByDescending { it.addedAt }
                LibrarySortOrder.PLAY_COUNT_DESC -> tracks.sortedByDescending { it.playCount }
                LibrarySortOrder.TITLE_ASC -> tracks.sortedBy { it.title.lowercase() }
                LibrarySortOrder.DURATION_DESC -> tracks.sortedByDescending { it.duration }
            }

        /**
         * Smart title/artist extraction matching desktop/Rust `smart_clean_meta` rules:
         * prefer `《歌名》`, strip `【...】` / `[...]` / quality parentheses tags, and extract
         * the singer from `》- 歌手` or `【歌名｜歌手】` while excluding tag words.
         */
        fun smartExtractMeta(rawTitle: String, rawArtist: String): Pair<String, String> {
            val title = rawTitle.trim()
            val artist = rawArtist.trim()
            val song = cleanSongTitle(title)
            var singer = artist
            val afterBracket = SINGER_AFTER_BRACKET_REGEX.find(title)?.groupValues?.getOrNull(1)?.trim()
            if (!afterBracket.isNullOrEmpty()) {
                singer = afterBracket
            } else {
                val inBrackets = SINGER_IN_BRACKETS_REGEX.find(title)?.groupValues?.getOrNull(1)?.trim()
                if (!inBrackets.isNullOrEmpty() && !TAG_WORD_REGEX.containsMatchIn(inBrackets)) {
                    singer = inBrackets
                }
            }
            return song to singer
        }

        fun resolveDiscoverFeedRequest(state: BiliWaveUiState, page: Int): DiscoverFeedRequest {
            val mode = state.discoverMode
            return DiscoverFeedRequest(
                mode = mode,
                page = page.coerceAtLeast(1),
                upMid = if (mode == DiscoverRecommendMode.UPS) {
                    state.selectedUpMid.trim().ifBlank { "all" }
                } else {
                    "all"
                },
                order = state.upSortOrder,
            )
        }

        fun resolveSearchRequest(state: BiliWaveUiState, page: Int): SearchRequest = SearchRequest(
            keyword = state.committedSearchQuery.ifBlank { state.searchQuery }.trim(),
            page = page.coerceAtLeast(1),
            order = state.searchSortOrder,
        )

        fun resolveDiscoverSourceLabel(state: BiliWaveUiState): String = when (state.discoverSubTab) {
            DiscoverSubTab.RECOMMEND -> {
                val mode = state.discoverMode
                val upName = if (mode == DiscoverRecommendMode.UPS) {
                    state.settings.priorityUps
                        .firstOrNull { it.mid.toString() == state.selectedUpMid }
                        ?.name
                } else {
                    null
                }
                if (upName != null) "发现 · ${mode.labelZh} · $upName" else "发现 · ${mode.labelZh}"
            }
            DiscoverSubTab.FAVORITES -> {
                val folderTitle = state.selectedFavFolder()
                    ?.title
                    ?.takeIf { it.isNotBlank() }
                "收藏夹：${folderTitle ?: "收藏夹"}"
            }
            DiscoverSubTab.SEARCH -> "搜索：${state.committedSearchQuery.ifBlank { state.searchQuery }.trim()}"
        }

        fun buildQueuePlaylistTrackIds(
            queueItems: List<TrackItem>,
            importedByPreviewId: Map<String, TrackItem>,
        ): List<String> = queueItems.mapNotNull { item ->
            if (item.isPreview) {
                importedByPreviewId[item.id]?.id
            } else {
                item.id
            }
        }.distinct()

        /** Restores [trackId] to the exact original [index] in playlist trackIds, deduplicating. */
        fun insertTrackIdAt(trackIds: List<String>, trackId: String, index: Int): List<String> {
            if (trackId.isBlank() || trackId in trackIds) return trackIds
            val next = trackIds.toMutableList()
            next.add(index.coerceIn(0, next.size), trackId)
            return next
        }

        fun playlistTrackIdsAfterBatchAdd(
            currentIds: List<String>,
            addIds: List<String>,
        ): List<String> = (currentIds + addIds.filter { it.isNotBlank() }).distinct()

        /**
         * Pure bounds-safe reordering of playlist track IDs (`U-04`).
         * Returns [currentIds] unchanged when indexes are identical or out of bounds.
         */
        fun reorderPlaylistTrackIds(
            currentIds: List<String>,
            fromIndex: Int,
            toIndex: Int,
        ): List<String> {
            if (fromIndex == toIndex || fromIndex !in currentIds.indices || toIndex !in currentIds.indices) {
                return currentIds
            }
            val next = currentIds.toMutableList()
            val moved = next.removeAt(fromIndex)
            next.add(toIndex, moved)
            return next.distinct()
        }

        fun playlistTrackIdsAfterBatchRemove(
            currentIds: List<String>,
            removeIds: Collection<String>,
        ): List<String> {
            val removed = removeIds.toSet()
            return currentIds.filterNot { it in removed }
        }

        /** Re-inserts batch-removed IDs at their original indexes (used for undo). */
        fun restoreTrackIdsAtOriginalPositions(
            currentIds: List<String>,
            removedIds: List<String>,
            originalIds: List<String>,
        ): List<String> {
            val result = currentIds.toMutableList()
            removedIds.forEach { removedId ->
                if (removedId !in result) {
                    val originalIndex = originalIds.indexOf(removedId)
                    val insertAt = if (originalIndex >= 0) {
                        originalIndex.coerceIn(0, result.size)
                    } else {
                        result.size
                    }
                    result.add(insertAt, removedId)
                }
            }
            return result
        }

        fun mergeSearchHistory(
            history: List<String>,
            query: String,
            maxHistory: Int = MAX_SEARCH_HISTORY,
        ): List<String> {
            val clean = query.trim()
            val base = history.map { it.trim() }.filter { it.isNotEmpty() }
            val merged = if (clean.isEmpty()) base else listOf(clean) + base
            return merged.distinct().take(maxHistory.coerceAtLeast(0))
        }

        /** Filters favorite folders / subscribed collections by category and optional search query. */
        fun filterFavFolders(
            folders: List<FavFolderItem>,
            category: FavCategoryFilter,
            searchQuery: String = "",
        ): List<FavFolderItem> {
            val q = searchQuery.trim()
            return folders.filter { folder ->
                val matchesCategory = when (category) {
                    FavCategoryFilter.ALL -> true
                    FavCategoryFilter.COLLECTED -> folder.isCollected
                    FavCategoryFilter.CREATED -> !folder.isCollected
                }
                val matchesQuery = q.isEmpty() ||
                    folder.title.contains(q, ignoreCase = true) ||
                    (folder.upperName?.contains(q, ignoreCase = true) == true)
                matchesCategory && matchesQuery
            }
        }

        internal data class FavCategoryFilterTransition(
            val nextState: BiliWaveUiState,
            val folderToLoad: FavFolderItem? = null,
            val cancelInFlightLoad: Boolean = false,
        )

        /**
         * Pure state transition for [setFavCategoryFilter] (`D-04=A`):
         * - Preserves current selection when it is valid and still visible in [filter].
         * - When the target category has no folders or only `invalid == true` folders, cancels in-flight
         *   loads, selects the invalid folder (or null) and clears stale `favItems` from the previous category.
         * - Otherwise returns the first valid visible folder to load page 1.
         */
        internal fun resolveFavCategoryFilterTransition(
            current: BiliWaveUiState,
            filter: FavCategoryFilter,
        ): FavCategoryFilterTransition {
            if (current.importingFavCollection || current.favCategoryFilter == filter) {
                return FavCategoryFilterTransition(nextState = current)
            }
            val visible = filterFavFolders(current.favFolders, filter)
            val currentSelected = current.selectedFavFolder()
            val keepsSelection = currentSelected != null &&
                !currentSelected.invalid &&
                visible.any { it.compositeKey == currentSelected.compositeKey }
            if (keepsSelection) {
                return FavCategoryFilterTransition(
                    nextState = current.copy(favCategoryFilter = filter),
                )
            }
            val nextFolder = visible.firstOrNull { !it.invalid } ?: visible.firstOrNull()
            val base = current.copy(
                favCategoryFilter = filter,
                favSelectionMode = false,
                favSelectedKeys = emptySet(),
            )
            return if (nextFolder == null || nextFolder.invalid) {
                FavCategoryFilterTransition(
                    nextState = base.copy(
                        selectedFavFolderId = nextFolder?.id,
                        selectedFavFolderKey = nextFolder?.compositeKey,
                        favItems = emptyList(),
                        favPage = 1,
                        hasMoreFav = false,
                        isLoadingFav = false,
                        isLoadingMoreFav = false,
                        favError = null,
                        favLoadMoreError = null,
                    ),
                    folderToLoad = null,
                    cancelInFlightLoad = true,
                )
            } else {
                FavCategoryFilterTransition(
                    nextState = base,
                    folderToLoad = nextFolder,
                    cancelInFlightLoad = false,
                )
            }
        }

        /** Keeps active favorite category on refresh unless that category no longer has any folders. */
        internal fun resolveFavCategoryForRefresh(
            currentFilter: FavCategoryFilter,
            folders: List<FavFolderItem>,
        ): FavCategoryFilter = when (currentFilter) {
            FavCategoryFilter.ALL -> FavCategoryFilter.ALL
            FavCategoryFilter.COLLECTED ->
                if (folders.none { it.isCollected }) FavCategoryFilter.ALL else FavCategoryFilter.COLLECTED
            FavCategoryFilter.CREATED ->
                if (folders.none { !it.isCollected }) FavCategoryFilter.ALL else FavCategoryFilter.CREATED
        }

        /**
         * Chooses the folder to display after [refreshFavorites] strictly within [visibleFolders]
         * (`D-04=A`), preventing fallback to a folder outside the active category when all visible
         * folders are invalid.
         */
        internal fun resolveFavTargetFolderForRefresh(
            visibleFolders: List<FavFolderItem>,
            preferredKey: String?,
            preferredId: Long?,
        ): FavFolderItem? {
            val byKey = preferredKey?.let { key -> visibleFolders.firstOrNull { it.compositeKey == key } }
            if (byKey != null && !byKey.invalid) return byKey
            val byId = preferredId?.let { id -> visibleFolders.firstOrNull { it.id == id } }
            if (byId != null && !byId.invalid) return byId
            return visibleFolders.firstOrNull { !it.invalid }
                ?: byKey
                ?: byId
                ?: visibleFolders.firstOrNull()
        }

        /**
         * Builds [TrackImportInput] entries for a full favorite folder / subscribed season import.
         * Attaches canonical `collectionId` (`bili_season_<id>` / `bili_fav_<id>`) & `collectionTitle`
         * when [groupAsCollection] is true.
         */
        fun buildFolderCollectionImportInputs(
            folder: FavFolderItem,
            items: List<DiscoverItem>,
            groupAsCollection: Boolean = true,
        ): List<TrackImportInput> {
            val colId = if (groupAsCollection) folder.collectionId else null
            val colTitle = if (groupAsCollection) folder.title.trim().takeIf { it.isNotEmpty() } else null
            return items.mapIndexed { idx, item ->
                item.toImportInput().copy(
                    // Only cross-BV collections use the in-collection ordinal as `page`; standalone
                    // imports keep `page = 1` so FFI cid backfill never picks P<idx> of a multi-P video.
                    page = if (colId != null) idx + 1 else 1,
                    album = colTitle ?: "",
                    collectionId = colId,
                    collectionTitle = colTitle,
                )
            }
        }

        /**
         * Builds [TrackImportInput] entries for multi-selected items inside Discover Favorites.
         * Items selected from a subscribed season folder preserve `collectionId = bili_season_<id>`
         * and `collectionTitle` so they group cleanly in the Library.
         */
        fun buildSelectedFavImportInputs(
            folder: FavFolderItem?,
            items: List<DiscoverItem>,
            positionInCollection: Map<String, Int> = emptyMap(),
        ): List<TrackImportInput> {
            val attachSeason = folder != null && folder.resolvedKind == FavFolderKind.SEASON
            val colId = if (attachSeason) "bili_season_${folder.id}" else null
            val colTitle = if (attachSeason) folder.title.trim().takeIf { it.isNotEmpty() } else null
            return items.mapIndexed { idx, item ->
                item.toImportInput().copy(
                    // Season picks keep their real 1-based position in the collection so 「第 N 首」
                    // stays correct and never collides with earlier imports into the same collection.
                    page = if (attachSeason) {
                        positionInCollection[item.identityKey()]?.takeIf { it > 0 } ?: (idx + 1)
                    } else {
                        1
                    },
                    album = colTitle ?: "",
                    collectionId = colId,
                    collectionTitle = colTitle,
                )
            }
        }

        /**
         * Pure state transition toggling `ImportMusicBottomSheet` between single-video preview and
         * its parent `ugc_season` collection preview (Decision A-02).
         */
        fun stateAfterToggleResolvePreviewSeason(
            current: BiliWaveUiState,
            useSeason: Boolean? = null,
        ): BiliWaveUiState {
            val outcome = current.resolveInputOutcome ?: return current
            val season = outcome.season ?: return current
            val next = useSeason ?: !current.previewUseSeason
            val candidates = if (next) season.items else outcome.items
            return current.copy(
                previewUseSeason = next,
                resolvedCandidates = candidates,
                resolveSessionId = current.resolveSessionId + 1L,
            )
        }

        /**
         * Pure state transition closing the batch subscribed collections sheet.
         * Blocked while `running == true` (Decision A-04).
         */
        fun stateAfterCloseBatchSubscribed(current: BiliWaveUiState): BiliWaveUiState {
            if (current.batchSubscribed.running) return current
            return current.copy(batchSubscribed = BatchSubscribedUiState(visible = false))
        }

        /**
         * Converts resolved candidates into [TrackImportInput] entries across all 4 preview modes:
         * 1. Active `ugc_season` preview (`previewUseSeason == true`) -> `bili_season_<id>` collection.
         * 2. Direct cross-BV collection (`season` / `fav` / `series`) -> preserves collectionId/title.
         * 3. Multi-line `batch` input -> optional `bili_batch_<timestamp>` grouping only when title provided.
         * 4. Single video / same-BV multi-P -> preserves `page` and optional custom album title.
         */
        fun buildResolvedTrackImportInputs(
            selectedCandidates: List<ResolvedBiliCandidate>,
            outcome: ResolveInputOutcome?,
            previewUseSeason: Boolean,
            customAlbumTitle: String? = null,
            customCollectionTitle: String? = null,
            nowEpochMs: Long = System.currentTimeMillis(),
        ): List<TrackImportInput> {
            val cleanCustomTitle = (customCollectionTitle ?: customAlbumTitle)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

            if (previewUseSeason && outcome?.season != null) {
                val season = outcome.season
                val colId = season.collectionId.ifBlank { "bili_season_${season.seasonId}" }
                val colTitle = cleanCustomTitle ?: season.title.trim().takeIf { it.isNotEmpty() }
                return selectedCandidates.mapIndexed { idx, c ->
                    TrackImportInput(
                        source = "bilibili",
                        bvid = c.bvid,
                        cid = c.cid,
                        page = idx + 1,
                        title = c.title,
                        artist = c.artist,
                        album = colTitle ?: c.album,
                        cover = c.cover,
                        duration = c.duration,
                        sourceUrl = c.sourceUrl,
                        collectionId = c.collectionId?.takeIf { it.isNotBlank() } ?: colId,
                        collectionTitle = colTitle ?: c.collectionTitle,
                    )
                }
            }

            if (outcome?.isCrossBvidCollection == true) {
                val colId = outcome.collectionId?.takeIf { it.isNotBlank() }
                    ?: selectedCandidates.firstNotNullOfOrNull { it.collectionId?.takeIf { id -> id.isNotBlank() } }
                val colTitle = cleanCustomTitle
                    ?: outcome.title.trim().takeIf { it.isNotEmpty() }
                    ?: selectedCandidates.firstNotNullOfOrNull { it.collectionTitle?.takeIf { t -> t.isNotBlank() } }
                return selectedCandidates.mapIndexed { idx, c ->
                    TrackImportInput(
                        source = "bilibili",
                        bvid = c.bvid,
                        cid = c.cid,
                        page = idx + 1,
                        title = c.title,
                        artist = c.artist,
                        album = colTitle ?: c.album,
                        cover = c.cover,
                        duration = c.duration,
                        sourceUrl = c.sourceUrl,
                        collectionId = c.collectionId?.takeIf { it.isNotBlank() } ?: colId,
                        collectionTitle = colTitle ?: c.collectionTitle,
                    )
                }
            }

            if (outcome?.isBatchInput == true) {
                val batchCollectionId = if (cleanCustomTitle != null) "bili_batch_$nowEpochMs" else null
                return selectedCandidates.mapIndexed { idx, c ->
                    TrackImportInput(
                        source = "bilibili",
                        bvid = c.bvid,
                        cid = c.cid,
                        page = if (batchCollectionId != null) idx + 1 else c.page.coerceAtLeast(1),
                        title = c.title,
                        artist = c.artist,
                        album = cleanCustomTitle ?: c.album,
                        cover = c.cover,
                        duration = c.duration,
                        sourceUrl = c.sourceUrl,
                        collectionId = batchCollectionId,
                        collectionTitle = cleanCustomTitle,
                    )
                }
            }

            return selectedCandidates.map { c ->
                TrackImportInput(
                    source = "bilibili",
                    bvid = c.bvid,
                    cid = c.cid,
                    page = c.page.coerceAtLeast(1),
                    title = c.title,
                    artist = c.artist,
                    album = cleanCustomTitle ?: c.album,
                    cover = c.cover,
                    duration = c.duration,
                    sourceUrl = c.sourceUrl,
                    collectionId = c.collectionId?.trim()?.takeIf { it.isNotEmpty() },
                    collectionTitle = (cleanCustomTitle ?: c.collectionTitle)?.takeIf {
                        !c.collectionId.isNullOrBlank()
                    },
                )
            }
        }

        internal data class FullFolderImportOutcome(
            val importedTracks: List<TrackItem> = emptyList(),
            val abortedForAuth: Boolean = false,
        )

        internal suspend fun runCurrentFavFolderFullImport(
            gateway: BiliWaveCoreGateway,
            libraryMutations: LibraryMutationQueue,
            folder: FavFolderItem,
            createSameNamePlaylist: Boolean,
            isAuthValid: () -> Boolean,
        ): Result<FullFolderImportOutcome> = runCatchingNonCancellation {
            if (!isAuthValid()) return@runCatchingNonCancellation FullFolderImportOutcome(abortedForAuth = true)
            val page = gateway.getCollectionItemsV2(
                mediaId = folder.effectiveMediaId,
                kind = folder.resolvedKind,
                upperMid = folder.upperMid,
                page = 1,
                fetchAll = true,
            )
            if (!isAuthValid()) return@runCatchingNonCancellation FullFolderImportOutcome(abortedForAuth = true)
            if (page.items.isEmpty()) {
                return@runCatchingNonCancellation FullFolderImportOutcome(importedTracks = emptyList())
            }
            val inputs = buildFolderCollectionImportInputs(folder, page.items, groupAsCollection = true)
            val playlistName = if (createSameNamePlaylist) {
                folder.title.trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val imported = libraryMutations.importTracks(inputs, newPlaylistName = playlistName)
            FullFolderImportOutcome(importedTracks = imported)
        }

        internal data class BatchSubscribedImportOutcome(
            val importedTracksCount: Int,
            val succeededCollections: Int,
            val skippedOrFailedNames: List<String>,
            val cancelled: Boolean,
            val abortedForAuth: Boolean,
            val summaryMessage: String,
        )

        /**
         * Sequential per-collection batch import engine enforcing Decision A-04:
         * - Fetches each selected folder with `fetchAll = true` and commits via [LibraryMutationQueue].
         * - Skips empty/failed folders without aborting subsequent ones and records their names.
         * - Honors [isCancelRequested] cleanly between collections.
         * - Immediately aborts without writing if [isAuthValid] becomes false (logout/account switch).
         */
        internal suspend fun runBatchSubscribedImport(
            gateway: BiliWaveCoreGateway,
            libraryMutations: LibraryMutationQueue,
            targets: List<FavFolderItem>,
            groupAsCollection: Boolean,
            createPlaylist: Boolean,
            isAuthValid: () -> Boolean,
            isCancelRequested: () -> Boolean,
            onStateUpdate: ((BatchSubscribedUiState) -> BatchSubscribedUiState) -> Unit,
            onBatchCommitted: suspend (List<TrackItem>, LibrarySnapshot) -> Unit = { _, _ -> },
        ): BatchSubscribedImportOutcome {
            val total = targets.size
            var importedTracksCount = 0
            var succeededCollections = 0
            val skippedOrFailed = mutableListOf<String>()
            var cancelled = false
            var abortedForAuth = false

            onStateUpdate {
                it.copy(
                    running = true,
                    cancelRequested = false,
                    currentIndex = 0,
                    totalCount = total,
                    currentTitle = "",
                    importedTracksCount = 0,
                    skippedOrFailedNames = emptyList(),
                    summaryMessage = null,
                )
            }

            try {
                for ((idx, folder) in targets.withIndex()) {
                    if (!isAuthValid()) {
                        abortedForAuth = true
                        break
                    }
                    if (isCancelRequested()) {
                        cancelled = true
                        break
                    }
                    onStateUpdate {
                        it.copy(
                            currentIndex = idx + 1,
                            currentTitle = folder.title,
                        )
                    }
                    if (folder.invalid) {
                        skippedOrFailed += folder.title
                        onStateUpdate { it.copy(skippedOrFailedNames = skippedOrFailed.toList()) }
                        continue
                    }

                    val fetched = runCatchingNonCancellation {
                        gateway.getCollectionItemsV2(
                            mediaId = folder.effectiveMediaId,
                            kind = folder.resolvedKind,
                            upperMid = folder.upperMid,
                            page = 1,
                            fetchAll = true,
                        )
                    }.getOrNull()

                    if (!isAuthValid()) {
                        abortedForAuth = true
                        break
                    }

                    val items = fetched?.items.orEmpty()
                    if (items.isEmpty()) {
                        skippedOrFailed += folder.title
                        onStateUpdate { it.copy(skippedOrFailedNames = skippedOrFailed.toList()) }
                        continue
                    }

                    val inputs = buildFolderCollectionImportInputs(
                        folder = folder,
                        items = items,
                        groupAsCollection = groupAsCollection,
                    )
                    val playlistName = if (createPlaylist) {
                        folder.title.trim().takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }

                    val imported = runCatchingNonCancellation {
                        libraryMutations.importTracks(inputs, newPlaylistName = playlistName)
                    }.getOrNull()

                    if (!isAuthValid()) {
                        abortedForAuth = true
                        break
                    }

                    if (imported == null) {
                        skippedOrFailed += folder.title
                        onStateUpdate { it.copy(skippedOrFailedNames = skippedOrFailed.toList()) }
                        continue
                    }

                    succeededCollections++
                    importedTracksCount += imported.size
                    runCatchingNonCancellation {
                        val snapshot = libraryMutations.cachedSnapshot() ?: libraryMutations.reload()
                        onBatchCommitted(imported, snapshot)
                    }
                    onStateUpdate {
                        it.copy(
                            importedTracksCount = importedTracksCount,
                            selectedKeys = it.selectedKeys - folder.compositeKey,
                        )
                    }
                }
            } finally {
                if (!abortedForAuth && !isAuthValid()) {
                    abortedForAuth = true
                }
                val summary = when {
                    abortedForAuth -> "账号状态已变更，批量导入已中止"
                    cancelled -> buildString {
                        append("已取消剩余导入：成功 $succeededCollections 个合集（共 $importedTracksCount 首）")
                        if (skippedOrFailed.isNotEmpty()) {
                            append("，跳过/失败 ${skippedOrFailed.size} 个")
                        }
                    }
                    skippedOrFailed.isNotEmpty() ->
                        "已导入 $succeededCollections 个合集（共 $importedTracksCount 首），跳过/失败 ${skippedOrFailed.size} 个：${skippedOrFailed.joinToString("、")}"
                    else ->
                        "已批量导入 $succeededCollections 个合集（共 $importedTracksCount 首）"
                }
                if (!abortedForAuth) {
                    onStateUpdate {
                        it.copy(
                            running = false,
                            cancelRequested = false,
                            currentTitle = "",
                            importedTracksCount = importedTracksCount,
                            skippedOrFailedNames = skippedOrFailed.toList(),
                            summaryMessage = summary,
                        )
                    }
                }
            }

            val finalSummary = when {
                abortedForAuth -> "账号状态已变更，批量导入已中止"
                cancelled -> buildString {
                    append("已取消剩余导入：成功 $succeededCollections 个合集（共 $importedTracksCount 首）")
                    if (skippedOrFailed.isNotEmpty()) {
                        append("，跳过/失败 ${skippedOrFailed.size} 个")
                    }
                }
                skippedOrFailed.isNotEmpty() ->
                    "已导入 $succeededCollections 个合集（共 $importedTracksCount 首），跳过/失败 ${skippedOrFailed.size} 个：${skippedOrFailed.joinToString("、")}"
                else ->
                    "已批量导入 $succeededCollections 个合集（共 $importedTracksCount 首）"
            }
            return BatchSubscribedImportOutcome(
                importedTracksCount = importedTracksCount,
                succeededCollections = succeededCollections,
                skippedOrFailedNames = skippedOrFailed.toList(),
                cancelled = cancelled,
                abortedForAuth = abortedForAuth,
                summaryMessage = finalSummary,
            )
        }
    }
}
