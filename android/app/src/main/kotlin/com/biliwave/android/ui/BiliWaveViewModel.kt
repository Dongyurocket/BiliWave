package com.biliwave.android.ui

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.biliwave.android.BiliWaveApplication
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
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.playback.SleepTimerOption
import com.biliwave.android.playback.StreamHeaderRegistry
import com.biliwave.android.playback.StreamResolutionRegistry
import com.biliwave.android.ui.theme.AppThemeMode
import com.biliwave.android.ui.theme.ThemePreferenceState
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
    // Fullscreen player
    val showNowPlayingSheet: Boolean = false,
    // User feedback
    val snackbarMessage: String? = null,
)

class BiliWaveViewModel(application: Application) : AndroidViewModel(application) {

    private val app: BiliWaveApplication = application as BiliWaveApplication
    val gateway: BiliWaveCoreGateway get() = app.gateway
    val playbackController: PlaybackController get() = app.playbackController
    private val mediaCacheManager: MediaCacheManager get() = app.mediaCacheManager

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
    private var pendingShareText: String? = null
    private var hasLoadedInitialData = false

    init {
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
                playbackController.setPlayMode(PlayMode.fromWire(snapshot.settings.playMode))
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
                postMessage("加载曲库失败：${err.message ?: "未知错误"}")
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

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun postMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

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
            postMessage("请粘贴 B 站视频链接或 BV 号")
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
                    postMessage("解析失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun importResolvedCandidates(
        selectedCandidates: List<ResolvedBiliCandidate> = _uiState.value.resolvedCandidates,
        newPlaylistName: String? = null,
        autoPlay: Boolean = true,
    ) {
        if (selectedCandidates.isEmpty()) {
            postMessage("请至少勾选 1 首曲目")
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
                    playbackController.playQueue(added, 0)
                }
                val plSuffix = cleanPlaylistName?.let { "并创建歌单「$it」" }.orEmpty()
                postMessage("已导入 ${added.size} 首曲目$plSuffix")
            }.onFailure { err ->
                postMessage("导入失败：${err.message ?: "未知错误"}")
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
                    postMessage("未读取到有效的本地音频文件")
                    return@runCatching
                }
                val added = gateway.importTracks(importedInputs)
                val snapshot = gateway.loadLibrary()
                playbackController.syncLibraryTracks(snapshot.tracks)
                _uiState.update { it.copy(tracks = snapshot.tracks, playlists = snapshot.playlists) }
                if (added.isNotEmpty()) {
                    playbackController.playTrack(added.first(), snapshot.tracks)
                }
                postMessage("已导入 ${added.size} 首本地音频")
            }.onFailure { err ->
                postMessage("导入本地音频失败：${err.message ?: "未知错误"}")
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
                    playbackController.playTrack(added.first(), snapshot.tracks)
                }
                postMessage(if (autoPlay) "正在播放：${item.title}" else "已加入曲库：${item.title}")
            }.onFailure { err ->
                postMessage("操作失败：${err.message ?: "未知错误"}")
            }
        }
    }

    // --- Track Actions ---

    fun playTrack(track: TrackItem) {
        val current = _uiState.value
        val list = filterLibraryTracks(current)
        val queueList = if (list.any { it.id == track.id }) list else current.tracks
        playbackController.playTrack(track, queueList)
    }

    fun playTrackInPlaylist(playlist: PlaylistItem, track: TrackItem) {
        val trackMap = _uiState.value.tracks.associateBy { it.id }
        val ordered = playlist.trackIds.mapNotNull { trackMap[it] }
        if (ordered.isEmpty()) {
            postMessage("歌单暂无可播放曲目")
            return
        }
        val idx = ordered.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        playbackController.playQueue(ordered, idx)
    }

    fun toggleFavorite(track: TrackItem) {
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchTrack(track.id, TrackPatch(favorite = !track.favorite))
                playbackController.onTrackUpdated(updated)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(tracks = snapshot.tracks) }
            }.onFailure { err ->
                postMessage("更新收藏状态失败：${err.message ?: "未知错误"}")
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
                postMessage("已删除：${track.title}")
            }.onFailure { err ->
                postMessage("删除失败：${err.message ?: "未知错误"}")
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
                postMessage(if (count > 0) "已智能整理 $count 首曲目标题" else "曲目标题已很干净")
            }.onFailure { err ->
                postMessage("整理歌名失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun cyclePlayMode() {
        val mode = playbackController.cyclePlayMode()
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchSettings(SettingsPatch(playMode = mode.wireValue))
                _uiState.update { it.copy(settings = updated) }
            }.onFailure { err ->
                postMessage("保存播放模式失败：${err.message ?: "未知错误"}")
            }
        }
        postMessage("播放模式：${mode.labelZh}")
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackController.setPlaybackSpeed(speed)
        postMessage("倍速：${speed}x")
    }

    fun setSleepTimer(option: SleepTimerOption) {
        playbackController.setSleepTimer(option)
        val msg = when (option) {
            SleepTimerOption.OFF -> "已关闭定时停止"
            SleepTimerOption.AFTER_CURRENT_TRACK -> "定时关闭：播完本首后暂停"
            else -> "定时关闭：${option.labelZh}后暂停"
        }
        postMessage(msg)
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
                        postMessage("未搜索到匹配歌词，可尝试简化关键词")
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSearchingLyrics = false) }
                    postMessage("搜索歌词失败：${err.message ?: "未知错误"}")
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
                    postMessage("已切换歌词：${candidate.title}")
                }
                .onFailure { err ->
                    postMessage("应用歌词失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun saveCustomLyricsForCurrentTrack(rawText: String) {
        val track = playbackController.state.value.currentTrack ?: return
        val clean = rawText.trim()
        if (clean.isEmpty()) {
            postMessage("歌词内容不能为空")
            return
        }
        val offset = playbackController.state.value.lyricOffsetSec
        viewModelScope.launch {
            runCatching { gateway.saveLyrics(track.id, clean, offset) }
                .onSuccess { doc ->
                    playbackController.applySavedLyrics(doc)
                    postMessage("已保存自定义歌词（共 ${doc.lines.size} 行）")
                }
                .onFailure { err ->
                    postMessage("保存歌词失败：${err.message ?: "未知错误"}")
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
                postMessage(if (fresh.lines.isNotEmpty()) "已重置并重新拉取歌词" else "已清除自定义歌词")
            }.onFailure { err ->
                postMessage("重刷歌词失败：${err.message ?: "未知错误"}")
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
                postMessage("已创建歌单：$name")
            }.onFailure { err ->
                postMessage("创建歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) {
            postMessage("歌单名称不能为空")
            return
        }
        viewModelScope.launch {
            runCatching {
                gateway.updatePlaylist(playlistId, name = clean)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
                postMessage("已重命名歌单为「$clean」")
            }.onFailure { err ->
                postMessage("重命名失败：${err.message ?: "未知错误"}")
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
                postMessage("已添加到歌单「${playlist.name}」")
            }.onFailure { err ->
                postMessage("添加到歌单失败：${err.message ?: "未知错误"}")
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
                postMessage("移出歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun deletePlaylist(playlist: PlaylistItem) {
        viewModelScope.launch {
            runCatching {
                gateway.deletePlaylist(playlist.id)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(playlists = snapshot.playlists) }
                postMessage("已删除歌单「${playlist.name}」")
            }.onFailure { err ->
                postMessage("删除歌单失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun playPlaylist(playlist: PlaylistItem) {
        val trackMap = _uiState.value.tracks.associateBy { it.id }
        val ordered = playlist.trackIds.mapNotNull { trackMap[it] }
        if (ordered.isEmpty()) {
            postMessage("歌单暂无可播放曲目")
            return
        }
        playbackController.playQueue(ordered, 0)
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
                    if (!silent) postMessage("刷新推荐失败：$detail")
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
                    postMessage("加载更多推荐失败：${err.message ?: "未知错误"}")
                }
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun runSearch() {
        val q = _uiState.value.searchQuery.trim()
        if (q.isEmpty()) {
            postMessage("请输入搜索关键词")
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
                    postMessage("搜索失败：$detail")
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
                    postMessage("加载更多搜索结果失败：${err.message ?: "未知错误"}")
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
                    if (!silent) postMessage("加载收藏夹失败：$detail")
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
                    postMessage("加载收藏夹内容失败：$detail")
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
                    postMessage("加载更多收藏失败：${err.message ?: "未知错误"}")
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
                postMessage("更新音质设置失败：${err.message ?: "未知错误"}")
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
                postMessage("更新缓存开关失败：${err.message ?: "未知错误"}")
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
                postMessage("缓存上限已设为 ${MediaCacheManager.formatCacheLimitLabel(limitMb)}")
            }.onFailure { err ->
                postMessage("更新缓存上限失败：${err.message ?: "未知错误"}")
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
                postMessage("已清空本地音频缓存")
            }.onFailure { err ->
                postMessage("清理缓存失败：${err.message ?: "未知错误"}")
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
                    postMessage("创建二维码失败：${err.message ?: "未知错误"}")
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
                        postMessage("B 站扫码登录成功")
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
                postMessage("Cookie 校验通过并已加密保存")
            }.onFailure { err ->
                postMessage("登录失败：${err.message ?: "Cookie 无效或已过期"}")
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
                postMessage("已退出登录并清除加密凭据")
            }.onFailure { err ->
                postMessage("退出登录失败：${err.message ?: "未知错误"}")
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
                    postMessage("导出失败：${err.message ?: "未知错误"}")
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
                    postMessage("已导入脱敏曲库（共 ${snapshot.tracks.size} 首曲目）")
                }
                .onFailure { err ->
                    postMessage("导入失败：${err.message ?: "未知错误"}")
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
                postMessage("已导出脱敏 library.json 到文件")
            }.onFailure { err ->
                postMessage("导出文件失败：${err.message ?: "未知错误"}")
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
                postMessage("已从文件导入脱敏曲库（共 ${snapshot.tracks.size} 首曲目）")
            }.onFailure { err ->
                postMessage("导入文件失败：${err.message ?: "未知错误"}")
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
        // NOTE (A-02): Do NOT release `playbackController` here — it is process-scoped in BiliWaveApplication!
        super.onCleared()
    }

    companion object {
        private const val QR_POLL_INTERVAL_MS = 2_000L

        fun isTrackCachedForUi(track: TrackItem, cachedTrackKeys: Set<String>): Boolean {
            if (!track.localPath.isNullOrBlank()) return true
            if (track.cached) return true
            return cachedTrackKeys.contains(MediaCacheManager.cacheKeyForTrack(track))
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
