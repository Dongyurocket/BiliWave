package com.biliwave.android.ui

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.biliwave.android.BiliWaveApplication
import com.biliwave.android.BuildConfig
import com.biliwave.android.CoreInitState
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.LyricSearchResult
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.QrLoginState
import com.biliwave.android.core.QrLoginStatus
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.SettingsPatch
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.core.ShareUrlExtractor
import com.biliwave.android.core.TrackImportInput
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.UniffiCoreGateway
import com.biliwave.android.core.UpdateCheckInfo
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.playback.QueueSource
import com.biliwave.android.playback.QueueSourceType
import com.biliwave.android.playback.SleepTimerOption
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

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

data class BiliWaveUiState(
    val selectedTab: MainTab = MainTab.LIBRARY,
    val tracks: List<TrackItem> = emptyList(),
    val playlists: List<PlaylistItem> = emptyList(),
    val settings: SettingsViewData = SettingsViewData(),
    val cacheStats: CacheStatsData = CacheStatsData(),
    val cachedTrackKeys: Set<String> = emptySet(),
    val backendName: String = "",
    val favoritesOnly: Boolean = false,
    val cachedOnly: Boolean = false,
    val librarySearchQuery: String = "",
    // Discover / Search / Favorites with pagination, loading & error states (A-12)
    val discoverSubTab: DiscoverSubTab = DiscoverSubTab.RECOMMEND,
    val discoverItems: List<DiscoverItem> = emptyList(),
    val discoverPage: Int = 1,
    val isLoadingDiscover: Boolean = false,
    val hasMoreDiscover: Boolean = true,
    val discoverError: String? = null,
    val searchQuery: String = "",
    val searchResults: List<DiscoverItem> = emptyList(),
    val searchPage: Int = 1,
    val hasSearched: Boolean = false,
    val isSearching: Boolean = false,
    val hasMoreSearch: Boolean = false,
    val searchError: String? = null,
    val favFolders: List<FavFolderItem> = emptyList(),
    val selectedFavFolderId: Long? = null,
    val favItems: List<DiscoverItem> = emptyList(),
    val favPage: Int = 1,
    val isLoadingFav: Boolean = false,
    val hasMoreFav: Boolean = false,
    val favError: String? = null,
    // Import dialog (manual or via ACTION_SEND share intent)
    val showImportDialog: Boolean = false,
    val importInputText: String = "",
    val resolvedCandidates: List<ResolvedBiliCandidate> = emptyList(),
    val isResolving: Boolean = false,
    // Lyrics search & custom editor
    val lyricSearchResults: List<LyricSearchResult> = emptyList(),
    val isSearchingLyrics: Boolean = false,
    // Auth modals
    val qrLoginState: QrLoginState? = null,
    val showQrDialog: Boolean = false,
    val showCookieDialog: Boolean = false,
    // Library JSON export/import modal
    val showExportImportDialog: Boolean = false,
    val exportedLibraryJson: String = "",
    // Fullscreen player & shared queue sheet
    val showNowPlayingSheet: Boolean = false,
    val showQueueSheet: Boolean = false,
    // In-app update check & APK download state (Batch U3)
    val autoCheckUpdate: Boolean = true,
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateCheckInfo? = null,
    val showUpdateDialog: Boolean = false,
    val updateDownloadState: UpdateDownloadState = UpdateDownloadState.Idle,
    // Tiered liquid-glass toast feedback (replaces default dark Material 3 Snackbar)
    val toastNotice: ToastNotice? = null,
)

class BiliWaveViewModel(application: Application) : AndroidViewModel(application) {

    private val app: BiliWaveApplication = application as BiliWaveApplication
    val gateway: BiliWaveCoreGateway get() = app.gateway
    val playbackController: PlaybackController get() = app.playbackController
    private val mediaCacheManager: MediaCacheManager get() = app.mediaCacheManager
    private val updateManager: UpdateManager by lazy { UpdateManager(app) }

    val initState: StateFlow<CoreInitState> = app.initState
    val playbackState: StateFlow<PlaybackUiState> get() = playbackController.state
    val playbackProgress: StateFlow<PlaybackProgressState> get() = playbackController.progressState
    val themePreference: StateFlow<ThemePreferenceState> get() = app.themePreferences.state

    fun setThemeMode(mode: AppThemeMode) {
        app.themePreferences.setThemeMode(mode)
    }

    fun setDynamicColor(enabled: Boolean) {
        app.themePreferences.setDynamicColor(enabled)
    }

    private val _uiState = MutableStateFlow(BiliWaveUiState())
    val uiState: StateFlow<BiliWaveUiState> = _uiState.asStateFlow()

    private var qrPollJob: Job? = null
    private var discoverJob: Job? = null
    private var searchJob: Job? = null
    private var favJob: Job? = null
    private var resolveJob: Job? = null
    private var lyricSearchJob: Job? = null
    private var autoUpdateJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var pendingShareText: String? = null
    private var hasLoadedInitialData = false
    private var playlistModeOverrideActive = false

    init {
        _uiState.update { it.copy(autoCheckUpdate = updateManager.isAutoCheckEnabled()) }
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
                    refreshAll()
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

    fun refreshAll() {
        viewModelScope.launch {
            runCatching {
                val snapshot = gateway.loadLibrary()
                mediaCacheManager.updateSettings(
                    autoCache = snapshot.settings.autoCache,
                    maxCacheMB = snapshot.settings.maxCacheMB,
                )
                val realCacheStats = withContext(Dispatchers.IO) { mediaCacheManager.refreshStats() }
                val globalPlayMode = PlayMode.fromWire(snapshot.settings.playMode)
                if (playbackController.state.value.queue.isEmpty()) {
                    val restored = playbackController.restorePersistedQueueIfEmpty(
                        tracks = snapshot.tracks,
                        fallbackPlayMode = globalPlayMode,
                    )
                    if (!restored) {
                        playbackController.setPlayMode(globalPlayMode)
                    }
                }
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update {
                    it.copy(
                        tracks = snapshot.tracks,
                        playlists = snapshot.playlists,
                        settings = snapshot.settings,
                        cacheStats = realCacheStats,
                        backendName = gateway.backendName,
                    )
                }
            }.onFailure { err ->
                postError("加载曲库失败：${err.message ?: "未知错误"}")
            }

            refreshDiscover(silent = true)
            refreshFavorites(silent = true)
        }
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(selectedTab = tab) }
        if (tab == MainTab.SETTINGS) {
            viewModelScope.launch(Dispatchers.IO) {
                mediaCacheManager.refreshStats()
            }
        }
    }

    fun toggleFavoritesFilter() {
        _uiState.update { it.copy(favoritesOnly = !it.favoritesOnly) }
    }

    fun toggleCachedFilter() {
        _uiState.update { it.copy(cachedOnly = !it.cachedOnly) }
    }

    fun updateLibrarySearchQuery(query: String) {
        _uiState.update { it.copy(librarySearchQuery = query) }
    }

    fun openNowPlaying(open: Boolean) {
        _uiState.update { it.copy(showNowPlayingSheet = open) }
    }

    fun openQueueSheet(open: Boolean) {
        _uiState.update { it.copy(showQueueSheet = open) }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastNotice = null) }
    }

    fun dismissToast(noticeId: Long) {
        _uiState.update { st ->
            if (st.toastNotice?.id == noticeId) st.copy(toastNotice = null) else st
        }
    }

    fun postMessage(message: String) {
        postMessage(message, ToastNoticePolicy.inferTone(message))
    }

    fun postMessage(message: String, tone: NoticeTone) {
        _uiState.update { st ->
            val replacement = ToastNoticePolicy.createReplacement(st.toastNotice, message, tone)
                ?: return@update st
            st.copy(toastNotice = replacement)
        }
    }

    fun postSuccess(message: String) = postMessage(message, NoticeTone.SUCCESS)

    fun postError(message: String) = postMessage(message, NoticeTone.ERROR)

    // --- Share Intent & Bilibili URL Import ---

    fun handleIncomingShareText(sharedText: String?) {
        val extracted = ShareUrlExtractor.extract(sharedText) ?: return
        if (app.initState.value !is CoreInitState.Ready) {
            pendingShareText = extracted
            return
        }
        _uiState.update {
            it.copy(
                selectedTab = MainTab.LIBRARY,
                showImportDialog = true,
                importInputText = extracted,
                resolvedCandidates = emptyList(),
            )
        }
        resolveImportUrl(extracted)
    }

    fun openImportDialog(prefill: String = "") {
        _uiState.update {
            it.copy(
                showImportDialog = true,
                importInputText = prefill,
                resolvedCandidates = emptyList(),
            )
        }
    }

    fun closeImportDialog() {
        resolveJob?.cancel()
        _uiState.update {
            it.copy(showImportDialog = false, resolvedCandidates = emptyList(), isResolving = false)
        }
    }

    fun updateImportInput(text: String) {
        _uiState.update { it.copy(importInputText = text) }
    }

    fun resolveImportUrl(rawInput: String = _uiState.value.importInputText) {
        val query = rawInput.trim()
        if (query.isEmpty()) {
            postError("请粘贴 B 站视频链接或 BV 号")
            return
        }
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            _uiState.update { it.copy(isResolving = true) }
            runCatching { gateway.resolveBilibiliUrl(query) }
                .onSuccess { list ->
                    _uiState.update { it.copy(isResolving = false, resolvedCandidates = list) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isResolving = false) }
                    postError("解析失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun importResolvedCandidates(
        selectedCandidates: List<ResolvedBiliCandidate> = _uiState.value.resolvedCandidates,
        newPlaylistName: String? = null,
        autoPlay: Boolean = true,
    ) {
        if (selectedCandidates.isEmpty()) {
            postError("请至少勾选 1 首曲目")
            return
        }
        viewModelScope.launch {
            runCatching {
                val inputs = selectedCandidates.map { c ->
                    TrackImportInput(
                        source = "bilibili",
                        bvid = c.bvid,
                        cid = c.cid,
                        page = c.page,
                        title = c.title,
                        artist = c.artist,
                        cover = c.cover,
                        duration = c.duration,
                        sourceUrl = c.sourceUrl,
                    )
                }
                val cleanPlaylistName = newPlaylistName?.trim()?.takeIf { it.isNotEmpty() }
                val added = gateway.importTracks(inputs, newPlaylistName = cleanPlaylistName)
                val snapshot = gateway.loadLibrary()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update {
                    it.copy(
                        tracks = snapshot.tracks,
                        playlists = snapshot.playlists,
                        showImportDialog = false,
                        importInputText = "",
                        resolvedCandidates = emptyList(),
                    )
                }
                if (autoPlay && added.isNotEmpty()) {
                    val createdPl = cleanPlaylistName?.let { name ->
                        snapshot.playlists.firstOrNull { it.name == name }
                    }
                    val source = createdPl?.let { QueueSource.playlist(it.id, it.name) }
                        ?: QueueSource.imported()
                    val modeOverride = consumeQueueStartModeOverride(playlistDefaultMode = null)
                    playbackController.playQueue(added, 0, source = source, playModeOverride = modeOverride)
                }
                val plSuffix = cleanPlaylistName?.let { "并创建歌单「$it」" }.orEmpty()
                postSuccess("已导入 ${added.size} 首曲目$plSuffix")
            }.onFailure { err ->
                postError("导入失败：${err.message ?: "未知错误"}")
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
                val added = gateway.importTracks(importedInputs)
                val snapshot = gateway.loadLibrary()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.copy(tracks = snapshot.tracks, playlists = snapshot.playlists) }
                if (added.isNotEmpty()) {
                    val modeOverride = consumeQueueStartModeOverride(playlistDefaultMode = null)
                    playbackController.playTrack(
                        added.first(),
                        snapshot.tracks,
                        source = QueueSource.libraryAll(),
                        playModeOverride = modeOverride,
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

    fun importDiscoverItem(item: DiscoverItem, autoPlay: Boolean) {
        viewModelScope.launch {
            runCatching {
                val added = gateway.importTracks(
                    listOf(
                        TrackImportInput(
                            source = "bilibili",
                            bvid = item.bvid,
                            cid = item.cid,
                            title = item.title,
                            artist = item.artist,
                            cover = item.cover,
                            duration = item.duration,
                            sourceUrl = item.sourceUrl,
                        ),
                    ),
                )
                val snapshot = gateway.loadLibrary()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.copy(tracks = snapshot.tracks, playlists = snapshot.playlists) }
                if (autoPlay && added.isNotEmpty()) {
                    val modeOverride = consumeQueueStartModeOverride(playlistDefaultMode = null)
                    playbackController.playTrack(
                        added.first(),
                        snapshot.tracks,
                        source = QueueSource.libraryAll(),
                        playModeOverride = modeOverride,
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

    // --- Track & Queue Actions ---

    private fun consumeQueueStartModeOverride(playlistDefaultMode: PlayMode?): PlayMode? {
        val globalMode = PlayMode.fromWire(_uiState.value.settings.playMode)
        val resolution = resolveEffectiveModeForQueueStart(
            playlistDefaultMode = playlistDefaultMode,
            globalPlayMode = globalMode,
            wasOverrideActive = playlistModeOverrideActive,
        )
        playlistModeOverrideActive = resolution.nextOverrideActive
        return resolution.playModeOverride
    }

    fun playTrack(track: TrackItem) {
        val current = _uiState.value
        val list = filterLibraryTracks(current)
        val inFiltered = list.any { it.id == track.id }
        val queueList = if (inFiltered) list else current.tracks
        val source = if (inFiltered) resolveLibraryQueueSource(current) else QueueSource.libraryAll()
        val modeOverride = consumeQueueStartModeOverride(playlistDefaultMode = null)
        playbackController.playTrack(track, queueList, source = source, playModeOverride = modeOverride)
    }

    fun playVisibleLibraryTracks(shuffle: Boolean = false) {
        val current = _uiState.value
        val list = filterLibraryTracks(current)
        if (list.isEmpty()) {
            postMessage("当前筛选下暂无可播放曲目", NoticeTone.INFO)
            return
        }
        val source = resolveLibraryQueueSource(current)
        if (shuffle) {
            playlistModeOverrideActive = true
            playbackController.playQueueShuffled(list, source = source)
        } else {
            val modeOverride = consumeQueueStartModeOverride(playlistDefaultMode = null)
            playbackController.playQueue(list, startIndex = 0, source = source, playModeOverride = modeOverride)
        }
    }

    fun playNextInQueue(track: TrackItem) {
        if (playbackController.state.value.currentTrack?.id == track.id) {
            postMessage("「${track.title}」正在播放中", NoticeTone.INFO)
            return
        }
        playbackController.insertNext(track)
        postSuccess("已设为下一首播放")
    }

    fun appendTrackToQueue(track: TrackItem) {
        val added = playbackController.appendToQueue(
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
        val added = playbackController.appendToQueue(
            tracks = ordered,
            sourceIfEmpty = QueueSource.playlist(playlist.id, playlist.name),
        )
        if (added > 0) {
            postSuccess("已将 $added 首曲目加入队列")
        } else {
            postMessage("歌单曲目已在播放队列中", NoticeTone.INFO)
        }
    }

    fun clearPlaybackQueue() {
        playlistModeOverrideActive = false
        playbackController.clearQueue()
        _uiState.update { it.copy(showQueueSheet = false, showNowPlayingSheet = false) }
        postSuccess("已清空播放队列")
    }

    fun saveCurrentQueueAsPlaylist(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            postError("歌单名称不能为空")
            return
        }
        val queueTrackIds = playbackController.state.value.queue.items.map { it.id }.distinct()
        if (queueTrackIds.isEmpty()) {
            postMessage("当前播放队列为空", NoticeTone.INFO)
            return
        }
        viewModelScope.launch {
            runCatching {
                gateway.createPlaylist(clean, queueTrackIds)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
                postSuccess("已另存为歌单「$clean」")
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
        val modeOverride = consumeQueueStartModeOverride(playlistDefaultMode = preferredMode)
        playbackController.playQueue(ordered, idx, source = source, playModeOverride = modeOverride)
        if (preferredMode != null) {
            postMessage("已按歌单偏好切换为：${preferredMode.labelZh}", NoticeTone.INFO)
        }
    }

    fun toggleFavorite(track: TrackItem) {
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchTrack(track.id, TrackPatch(favorite = !track.favorite))
                playbackController.onTrackUpdated(updated)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(tracks = snapshot.tracks) }
            }.onFailure { err ->
                postError("更新收藏状态失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun deleteTrack(track: TrackItem) {
        viewModelScope.launch {
            runCatching {
                gateway.deleteTrack(track.id)
                playbackController.onTrackDeleted(track.id)
                withContext(Dispatchers.IO) {
                    val hasSibling = _uiState.value.tracks.any {
                        it.id != track.id && !track.cacheKey.isNullOrBlank() && it.cacheKey == track.cacheKey
                    }
                    if (!hasSibling) {
                        mediaCacheManager.removeTrackCache(track)
                    }
                }
                val snapshot = gateway.loadLibrary()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.copy(tracks = snapshot.tracks, playlists = snapshot.playlists) }
                postSuccess("已删除：${track.title}")
            }.onFailure { err ->
                postError("删除失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun cleanTrackNames() {
        viewModelScope.launch {
            runCatching {
                val count = gateway.cleanTrackNames()
                val snapshot = gateway.loadLibrary()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.copy(tracks = snapshot.tracks) }
                postSuccess(if (count > 0) "已整理 $count 首曲目标题" else "曲目标题已很干净")
            }.onFailure { err ->
                postError("整理歌名失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun cyclePlayMode(silent: Boolean = false) {
        playlistModeOverrideActive = false
        val mode = playbackController.cyclePlayMode()
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchSettings(SettingsPatch(playMode = mode.wireValue))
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

    fun searchLyricsForCurrentTrack(query: String) {
        val track = playbackController.state.value.currentTrack ?: return
        val q = query.trim().ifEmpty { track.title }
        lyricSearchJob?.cancel()
        lyricSearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearchingLyrics = true) }
            runCatching { gateway.searchLyrics(track.id, q) }
                .onSuccess { results ->
                    _uiState.update { it.copy(isSearchingLyrics = false, lyricSearchResults = results) }
                    if (results.isEmpty()) {
                        postMessage("未找到匹配歌词，可尝试简化关键词", NoticeTone.INFO)
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSearchingLyrics = false) }
                    postError("搜索歌词失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun applyLyricCandidate(candidate: LyricSearchResult) {
        val track = playbackController.state.value.currentTrack ?: return
        val offset = playbackController.state.value.lyricOffsetSec
        val payload = UniffiCoreGateway.buildCandidateSavePayload(candidate)
        viewModelScope.launch {
            runCatching { gateway.saveLyrics(track.id, payload, offset) }
                .onSuccess { doc ->
                    playbackController.applySavedLyrics(doc)
                    postSuccess("已切换歌词")
                }
                .onFailure { err ->
                    postError("应用歌词失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun saveCustomLyricsForCurrentTrack(rawText: String) {
        val track = playbackController.state.value.currentTrack ?: return
        val clean = rawText.trim()
        if (clean.isEmpty()) {
            postError("歌词内容不能为空")
            return
        }
        val offset = playbackController.state.value.lyricOffsetSec
        viewModelScope.launch {
            runCatching { gateway.saveLyrics(track.id, clean, offset) }
                .onSuccess { doc ->
                    playbackController.applySavedLyrics(doc)
                    postSuccess("已保存自定义歌词（${doc.lines.size} 行）")
                }
                .onFailure { err ->
                    postError("保存歌词失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun deleteAndRefreshLyricsForCurrentTrack() {
        val track = playbackController.state.value.currentTrack ?: return
        viewModelScope.launch {
            runCatching {
                gateway.deleteLyrics(track.id)
                val fresh = gateway.getLyrics(track.id, refresh = true)
                playbackController.applySavedLyrics(fresh)
                postSuccess(if (fresh.lines.isNotEmpty()) "已重新匹配歌词" else "已清除自定义歌词")
            }.onFailure { err ->
                postError("重刷歌词失败：${err.message ?: "未知错误"}")
            }
        }
    }

    // --- Playlists ---

    fun createPlaylist(name: String) {
        viewModelScope.launch {
            runCatching {
                gateway.createPlaylist(name)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
                postSuccess("已创建歌单「$name」")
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
        viewModelScope.launch {
            runCatching {
                gateway.updatePlaylist(playlistId, name = clean)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
                postSuccess("已重命名为「$clean」")
            }.onFailure { err ->
                postError("重命名失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun addTrackToPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch {
            val playlist = _uiState.value.playlists.firstOrNull { it.id == playlistId } ?: return@launch
            runCatching {
                gateway.updatePlaylist(playlistId, trackIds = (playlist.trackIds + trackId).distinct())
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
                postSuccess("已加入歌单「${playlist.name}」")
            }.onFailure { err ->
                postError("添加到歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch {
            val playlist = _uiState.value.playlists.firstOrNull { it.id == playlistId } ?: return@launch
            runCatching {
                gateway.updatePlaylist(playlistId, trackIds = playlist.trackIds.filterNot { it == trackId })
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
            }.onFailure { err ->
                postError("移出歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun deletePlaylist(playlist: PlaylistItem) {
        viewModelScope.launch {
            runCatching {
                gateway.deletePlaylist(playlist.id)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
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
                gateway.createPlaylist(clean, listOf(trackId))
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
                postSuccess("已创建并加入歌单「$clean」")
            }.onFailure { err ->
                postError("创建歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun setPlaylistDefaultPlayMode(playlistId: String, mode: PlayMode?) {
        viewModelScope.launch {
            runCatching {
                gateway.updatePlaylist(
                    playlistId = playlistId,
                    defaultPlayMode = mode?.wireValue,
                    updateDefaultPlayMode = true,
                )
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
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
            playlistModeOverrideActive = true
            playbackController.playQueueShuffled(ordered, source = source)
            return
        }
        val preferredMode = playlist.resolvedDefaultPlayMode
        val modeOverride = consumeQueueStartModeOverride(playlistDefaultMode = preferredMode)
        playbackController.playQueue(ordered, 0, source = source, playModeOverride = modeOverride)
        if (preferredMode != null) {
            postMessage("已按歌单偏好切换为：${preferredMode.labelZh}", NoticeTone.INFO)
        }
    }

    // --- Discover / Search / Favorites (with Refresh & Pagination) ---

    fun selectDiscoverSubTab(tab: DiscoverSubTab) {
        _uiState.update { it.copy(discoverSubTab = tab) }
        if (tab == DiscoverSubTab.FAVORITES && _uiState.value.favFolders.isEmpty() && _uiState.value.settings.hasCookie) {
            refreshFavorites(silent = false)
        }
    }

    fun refreshDiscover(silent: Boolean = false) {
        discoverJob?.cancel()
        discoverJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDiscover = true, discoverError = null) }
            runCatching { gateway.getDiscoverFeed(category = "recommend", page = 1) }
                .onSuccess { list ->
                    _uiState.update {
                        it.copy(
                            discoverItems = list,
                            discoverPage = 1,
                            isLoadingDiscover = false,
                            hasMoreDiscover = list.isNotEmpty(),
                            discoverError = null,
                        )
                    }
                }
                .onFailure { err ->
                    val detail = err.message ?: "网络连接失败，请稍后重试"
                    _uiState.update { it.copy(isLoadingDiscover = false, discoverError = detail) }
                    if (!silent) postError("刷新推荐失败：$detail")
                }
        }
    }

    fun loadMoreDiscover() {
        val st = _uiState.value
        if (st.isLoadingDiscover || !st.hasMoreDiscover) return
        val nextPage = st.discoverPage + 1
        discoverJob?.cancel()
        discoverJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDiscover = true) }
            runCatching { gateway.getDiscoverFeed(category = "recommend", page = nextPage) }
                .onSuccess { more ->
                    _uiState.update { current ->
                        val existingKeys = current.discoverItems.map { "${it.bvid}_${it.cid}" }.toHashSet()
                        val fresh = more.filter { existingKeys.add("${it.bvid}_${it.cid}") }
                        current.copy(
                            discoverItems = current.discoverItems + fresh,
                            discoverPage = nextPage,
                            isLoadingDiscover = false,
                            hasMoreDiscover = fresh.isNotEmpty(),
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoadingDiscover = false) }
                    postError("加载更多推荐失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun runSearch() {
        val q = _uiState.value.searchQuery.trim()
        if (q.isEmpty()) {
            postError("请输入搜索关键词")
            return
        }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true, hasSearched = true, searchPage = 1, searchError = null) }
            runCatching { gateway.searchBilibili(q, page = 1) }
                .onSuccess { results ->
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
                    val detail = err.message ?: "网络请求失败，请检查网络后重试"
                    _uiState.update {
                        it.copy(
                            isSearching = false,
                            searchResults = emptyList(),
                            hasMoreSearch = false,
                            searchError = detail,
                        )
                    }
                    postError("搜索失败：$detail")
                }
        }
    }

    fun loadMoreSearch() {
        val st = _uiState.value
        val q = st.searchQuery.trim()
        if (q.isEmpty() || st.isSearching || !st.hasMoreSearch) return
        val nextPage = st.searchPage + 1
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true) }
            runCatching { gateway.searchBilibili(q, page = nextPage) }
                .onSuccess { more ->
                    _uiState.update { current ->
                        val existingKeys = current.searchResults.map { "${it.bvid}_${it.cid}" }.toHashSet()
                        val fresh = more.filter { existingKeys.add("${it.bvid}_${it.cid}") }
                        current.copy(
                            searchResults = current.searchResults + fresh,
                            searchPage = nextPage,
                            isSearching = false,
                            hasMoreSearch = fresh.isNotEmpty(),
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSearching = false) }
                    postError("加载更多搜索结果失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun refreshFavorites(silent: Boolean = false) {
        favJob?.cancel()
        favJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingFav = true, favError = null) }
            runCatching { gateway.getFavoriteFolders() }
                .onSuccess { folders ->
                    val targetFolderId = _uiState.value.selectedFavFolderId
                        ?.takeIf { id -> folders.any { it.id == id } }
                        ?: folders.firstOrNull()?.id
                    var itemsErr: String? = null
                    val favItems = targetFolderId?.let {
                        runCatching { gateway.getFavoriteItems(it, page = 1) }
                            .onFailure { e -> itemsErr = e.message ?: "加载收藏夹内容失败" }
                            .getOrDefault(emptyList())
                    }.orEmpty()
                    _uiState.update {
                        it.copy(
                            favFolders = folders,
                            selectedFavFolderId = targetFolderId,
                            favItems = favItems,
                            favPage = 1,
                            isLoadingFav = false,
                            hasMoreFav = favItems.size >= 20,
                            favError = itemsErr,
                        )
                    }
                }
                .onFailure { err ->
                    val detail = err.message ?: "网络连接失败，请稍后重试"
                    _uiState.update { it.copy(isLoadingFav = false, favError = if (silent && !it.settings.hasCookie) null else detail) }
                    if (!silent) postError("加载收藏夹失败：$detail")
                }
        }
    }

    fun selectFavFolder(folderId: Long) {
        favJob?.cancel()
        favJob = viewModelScope.launch {
            _uiState.update { it.copy(selectedFavFolderId = folderId, isLoadingFav = true, favPage = 1, favError = null) }
            runCatching { gateway.getFavoriteItems(folderId, page = 1) }
                .onSuccess { items ->
                    _uiState.update {
                        it.copy(
                            favItems = items,
                            favPage = 1,
                            isLoadingFav = false,
                            hasMoreFav = items.size >= 20,
                            favError = null,
                        )
                    }
                }
                .onFailure { err ->
                    val detail = err.message ?: "加载收藏夹内容失败"
                    _uiState.update { it.copy(isLoadingFav = false, favItems = emptyList(), hasMoreFav = false, favError = detail) }
                    postError("加载收藏夹内容失败：$detail")
                }
        }
    }

    fun loadMoreFavItems() {
        val st = _uiState.value
        val folderId = st.selectedFavFolderId ?: return
        if (st.isLoadingFav || !st.hasMoreFav) return
        val nextPage = st.favPage + 1
        favJob?.cancel()
        favJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingFav = true) }
            runCatching { gateway.getFavoriteItems(folderId, page = nextPage) }
                .onSuccess { more ->
                    _uiState.update { current ->
                        val existingKeys = current.favItems.map { "${it.bvid}_${it.cid}" }.toHashSet()
                        val fresh = more.filter { existingKeys.add("${it.bvid}_${it.cid}") }
                        current.copy(
                            favItems = current.favItems + fresh,
                            favPage = nextPage,
                            isLoadingFav = false,
                            hasMoreFav = fresh.size >= 20,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoadingFav = false) }
                    postError("加载更多收藏失败：${err.message ?: "未知错误"}")
                }
        }
    }

    // --- Settings, Cache, Auth & SAF Backup Export/Import ---

    fun setEnableHiRes(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchSettings(SettingsPatch(enableHiRes = enabled))
                StreamResolutionRegistry.clear()
                _uiState.update { it.copy(settings = updated) }
            }.onFailure { err ->
                postError("更新音质设置失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun setAutoCache(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchSettings(SettingsPatch(autoCache = enabled))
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
                val updated = gateway.patchSettings(SettingsPatch(maxCacheMB = limitMb))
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

    fun startQrLogin() {
        stopQrAutoPolling()
        viewModelScope.launch {
            runCatching { gateway.createQrLogin() }
                .onSuccess { state ->
                    _uiState.update { it.copy(showQrDialog = true, qrLoginState = state) }
                    startQrAutoPolling()
                }
                .onFailure { err ->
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
        runCatching { gateway.pollQrLogin(qrKey) }
            .onSuccess { polled ->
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
                        stopQrAutoPolling()
                        _uiState.update { it.copy(showQrDialog = false) }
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
                _uiState.update { ui ->
                    val current = ui.qrLoginState ?: return@update ui
                    ui.copy(qrLoginState = current.copy(message = "网络波动，将继续自动检测：${err.message ?: ""}"))
                }
            }
    }

    private fun stopQrAutoPolling() {
        qrPollJob?.cancel()
        qrPollJob = null
    }

    fun closeQrDialog() {
        stopQrAutoPolling()
        _uiState.update { it.copy(showQrDialog = false) }
    }

    fun openCookieDialog(open: Boolean) {
        _uiState.update { it.copy(showCookieDialog = open) }
    }

    fun submitCookieLogin(sessdata: String, biliJct: String, dedeUserId: String) {
        viewModelScope.launch {
            runCatching {
                val updated = gateway.loginWithCookie(sessdata, biliJct, dedeUserId)
                _uiState.update { it.copy(settings = updated, showCookieDialog = false) }
                refreshFavorites(silent = true)
                postSuccess("登录成功")
            }.onFailure { err ->
                postError("登录失败：${err.message ?: "Cookie 无效或已过期"}")
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            StreamHeaderRegistry.clear()
            StreamResolutionRegistry.clear()
            runCatching {
                val updated = gateway.logout()
                _uiState.update {
                    it.copy(
                        settings = updated,
                        favFolders = emptyList(),
                        selectedFavFolderId = null,
                        favItems = emptyList(),
                        favPage = 1,
                        hasMoreFav = false,
                        favError = null,
                    )
                }
                postSuccess("已退出登录")
            }.onFailure { err ->
                postError("退出登录失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun openExportImportDialog() {
        viewModelScope.launch {
            runCatching { gateway.exportSanitizedLibraryJson() }
                .onSuccess { json ->
                    _uiState.update {
                        it.copy(showExportImportDialog = true, exportedLibraryJson = json)
                    }
                }
                .onFailure { err ->
                    postError("导出失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun closeExportImportDialog() {
        _uiState.update { it.copy(showExportImportDialog = false) }
    }

    fun importSanitizedLibraryJson(rawJson: String) {
        viewModelScope.launch {
            runCatching { gateway.importSanitizedLibraryJson(rawJson) }
                .onSuccess { snapshot ->
                    playbackController.syncLibraryTracks(snapshot.tracks)
                    _uiState.update {
                        it.copy(
                            tracks = snapshot.tracks,
                            playlists = snapshot.playlists,
                            settings = snapshot.settings,
                            showExportImportDialog = false,
                        )
                    }
                    postSuccess("已导入曲库（共 ${snapshot.tracks.size} 首）")
                }
                .onFailure { err ->
                    postError("导入失败：${err.message ?: "未知错误"}")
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

    fun importLibraryFromUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val raw = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("无法读取所选文件")
                }
                val snapshot = gateway.importSanitizedLibraryJson(raw)
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update {
                    it.copy(
                        tracks = snapshot.tracks,
                        playlists = snapshot.playlists,
                        settings = snapshot.settings,
                        showExportImportDialog = false,
                    )
                }
                postSuccess("已导入曲库（共 ${snapshot.tracks.size} 首）")
            }.onFailure { err ->
                postError("导入文件失败：${err.message ?: "未知错误"}")
            }
        }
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
            runCatching {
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
            runCatching {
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
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = info,
                            showUpdateDialog = true,
                            updateDownloadState = UpdateDownloadState.Idle,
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
        _uiState.update { it.copy(showUpdateDialog = false) }
    }

    fun ignoreUpdateVersion(version: String) {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        updateManager.setIgnoredVersion(version)
        _uiState.update {
            it.copy(
                showUpdateDialog = false,
                updateDownloadState = UpdateDownloadState.Idle,
            )
        }
        val clean = UpdateManager.normalizeVersion(version)
        if (clean.isNotEmpty()) {
            postMessage("已忽略版本 v$clean", NoticeTone.INFO)
        }
    }

    fun downloadAndInstallUpdate(info: UpdateCheckInfo) {
        val currentState = _uiState.value.updateDownloadState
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
            _uiState.update {
                it.copy(
                    updateDownloadState = UpdateDownloadState.Downloading(
                        downloadedBytes = 0L,
                        totalBytes = info.assetSizeBytes ?: -1L,
                    ),
                )
            }
            when (
                val result = updateManager.downloadApk(
                    info = info,
                    onProgress = { downloaded, total ->
                        _uiState.update {
                            it.copy(
                                updateDownloadState = UpdateDownloadState.Downloading(downloaded, total),
                            )
                        }
                    },
                    onVerifying = {
                        _uiState.update { it.copy(updateDownloadState = UpdateDownloadState.Verifying) }
                    },
                )
            ) {
                is UpdateDownloadResult.ReadyToInstall -> {
                    launchInstallerForApk(result.apkFile)
                }
                is UpdateDownloadResult.Failed -> {
                    _uiState.update { it.copy(updateDownloadState = UpdateDownloadState.Error(result.message)) }
                    postError(result.message)
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        _uiState.update { it.copy(updateDownloadState = UpdateDownloadState.Idle) }
    }

    fun retryInstallDownloadedUpdate() {
        val apkFile = when (val st = _uiState.value.updateDownloadState) {
            is UpdateDownloadState.ReadyToInstall -> st.apkFile
            is UpdateDownloadState.NeedsInstallPermission -> st.apkFile
            else -> null
        } ?: return
        launchInstallerForApk(apkFile)
    }

    private fun launchInstallerForApk(apkFile: File) {
        when (val result = updateManager.launchApkInstaller(app, apkFile)) {
            UpdateInstallLaunchResult.Launched -> {
                _uiState.update { it.copy(updateDownloadState = UpdateDownloadState.ReadyToInstall(apkFile)) }
            }
            UpdateInstallLaunchResult.PermissionRequired -> {
                _uiState.update { it.copy(updateDownloadState = UpdateDownloadState.NeedsInstallPermission(apkFile)) }
                val opened = updateManager.openUnknownAppSourcesSettings(app)
                if (opened) {
                    postMessage("请开启「允许安装未知应用」后返回继续安装", NoticeTone.INFO)
                } else {
                    postError("请在系统设置中允许 BiliWave 安装应用更新")
                }
            }
            is UpdateInstallLaunchResult.Failed -> {
                _uiState.update { it.copy(updateDownloadState = UpdateDownloadState.Error(result.message)) }
                postError(result.message)
            }
        }
    }

    override fun onCleared() {
        stopQrAutoPolling()
        discoverJob?.cancel()
        searchJob?.cancel()
        favJob?.cancel()
        resolveJob?.cancel()
        lyricSearchJob?.cancel()
        autoUpdateJob?.cancel()
        updateDownloadJob?.cancel()
        // NOTE (A-02): Do NOT release `playbackController` here — it is process-scoped in BiliWaveApplication!
        super.onCleared()
    }

    data class QueueModeResolution(
        val playModeOverride: PlayMode?,
        val nextOverrideActive: Boolean,
    )

    companion object {
        private const val QR_POLL_INTERVAL_MS = 2_000L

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
        ): QueueModeResolution = when {
            playlistDefaultMode != null -> QueueModeResolution(
                playModeOverride = playlistDefaultMode,
                nextOverrideActive = true,
            )
            wasOverrideActive -> QueueModeResolution(
                playModeOverride = globalPlayMode,
                nextOverrideActive = false,
            )
            else -> QueueModeResolution(
                playModeOverride = null,
                nextOverrideActive = false,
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

        fun filterLibraryTracks(state: BiliWaveUiState): List<TrackItem> {
            val q = state.librarySearchQuery.trim()
            return state.tracks.filter { track ->
                val matchesFav = !state.favoritesOnly || track.favorite
                val matchesCached = !state.cachedOnly || isTrackCachedForUi(track, state.cachedTrackKeys)
                val matchesQuery = q.isEmpty() ||
                    track.title.contains(q, ignoreCase = true) ||
                    track.artist.contains(q, ignoreCase = true) ||
                    track.album.contains(q, ignoreCase = true) ||
                    track.bvid.contains(q, ignoreCase = true)
                matchesFav && matchesCached && matchesQuery
            }
        }
    }
}
