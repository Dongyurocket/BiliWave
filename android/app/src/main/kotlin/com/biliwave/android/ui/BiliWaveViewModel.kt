package com.biliwave.android.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.biliwave.android.core.BiliWaveCoreFactory
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.FavFolderItem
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
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.playback.StreamHeaderRegistry
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
    val backendName: String = "",
    val favoritesOnly: Boolean = false,
    // Discover / Search / Favorites
    val discoverSubTab: DiscoverSubTab = DiscoverSubTab.RECOMMEND,
    val discoverItems: List<DiscoverItem> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<DiscoverItem> = emptyList(),
    val favFolders: List<FavFolderItem> = emptyList(),
    val selectedFavFolderId: Long? = null,
    val favItems: List<DiscoverItem> = emptyList(),
    // Import dialog (manual or via ACTION_SEND share intent)
    val showImportDialog: Boolean = false,
    val importInputText: String = "",
    val resolvedCandidates: List<ResolvedBiliCandidate> = emptyList(),
    val isResolving: Boolean = false,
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

    private val credentialStore = AndroidKeystoreCredentialStore.create(application)
    val gateway: BiliWaveCoreGateway = BiliWaveCoreFactory.create(application, credentialStore)
    val playbackController = PlaybackController(application, gateway)

    private val _uiState = MutableStateFlow(BiliWaveUiState(backendName = gateway.backendName))
    val uiState: StateFlow<BiliWaveUiState> = _uiState.asStateFlow()
    val playbackState: StateFlow<PlaybackUiState> = playbackController.state

    private var qrPollJob: Job? = null

    init {
        playbackController.connect()
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch {
            runCatching {
                val snapshot = gateway.loadLibrary()
                playbackController.setPlayMode(PlayMode.fromWire(snapshot.settings.playMode))
                _uiState.update {
                    it.copy(
                        tracks = snapshot.tracks,
                        playlists = snapshot.playlists,
                        settings = snapshot.settings,
                        cacheStats = snapshot.cacheStats,
                    )
                }
            }.onFailure { err ->
                postMessage("加载曲库失败：${err.message}")
            }

            // Load network-backed discover & favorite folders independently so offline cold start never blocks library.
            runCatching { gateway.getDiscoverFeed() }.onSuccess { discover ->
                _uiState.update { it.copy(discoverItems = discover) }
            }
            runCatching { gateway.getFavoriteFolders() }.onSuccess { folders ->
                val firstFolderId = folders.firstOrNull()?.id
                val favItems = firstFolderId?.let { runCatching { gateway.getFavoriteItems(it) }.getOrDefault(emptyList()) }.orEmpty()
                _uiState.update {
                    it.copy(
                        favFolders = folders,
                        selectedFavFolderId = firstFolderId,
                        favItems = favItems,
                    )
                }
            }
        }
    }

    fun importAndPlayLocalAudio(filePath: String, title: String? = null) {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            postMessage("本地音频文件不存在：$filePath")
            return
        }
        viewModelScope.launch {
            runCatching {
                val added = gateway.importTracks(
                    listOf(
                        TrackImportInput(
                            source = "local",
                            title = title?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension,
                            artist = "本地音频",
                            duration = 60L,
                            localPath = file.absolutePath,
                        ),
                    ),
                )
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(tracks = snapshot.tracks, playlists = snapshot.playlists) }
                if (added.isNotEmpty()) {
                    playbackController.playTrack(added.first(), snapshot.tracks)
                }
                postMessage("正在播放本地音频：${added.firstOrNull()?.title ?: file.name}")
            }.onFailure { err ->
                postMessage("导入本地音频失败：${err.message}")
            }
        }
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun toggleFavoritesFilter() {
        _uiState.update { it.copy(favoritesOnly = !it.favoritesOnly) }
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
        viewModelScope.launch {
            _uiState.update { it.copy(isResolving = true) }
            runCatching { gateway.resolveBilibiliUrl(query) }
                .onSuccess { list ->
                    _uiState.update { it.copy(isResolving = false, resolvedCandidates = list) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isResolving = false) }
                    postMessage("解析失败：${err.message}")
                }
        }
    }

    fun importResolvedCandidates(autoPlay: Boolean = true) {
        val candidates = _uiState.value.resolvedCandidates
        if (candidates.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val inputs = candidates.map { c ->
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
                val added = gateway.importTracks(inputs)
                val snapshot = gateway.loadLibrary()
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
                    playbackController.playTrack(added.first(), snapshot.tracks)
                }
                postMessage("已导入 ${added.size} 首曲目")
            }.onFailure { err ->
                postMessage("导入失败：${err.message}")
            }
        }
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
                _uiState.update { it.copy(tracks = snapshot.tracks, playlists = snapshot.playlists) }
                if (autoPlay && added.isNotEmpty()) {
                    playbackController.playTrack(added.first(), snapshot.tracks)
                }
                postMessage(if (autoPlay) "正在播放：${item.title}" else "已加入曲库：${item.title}")
            }.onFailure { err ->
                postMessage("操作失败：${err.message}")
            }
        }
    }

    // --- Track Actions ---

    fun playTrack(track: TrackItem) {
        val list = if (_uiState.value.favoritesOnly) {
            _uiState.value.tracks.filter { it.favorite }
        } else {
            _uiState.value.tracks
        }
        playbackController.playTrack(track, list)
    }

    fun toggleFavorite(track: TrackItem) {
        viewModelScope.launch {
            runCatching {
                gateway.patchTrack(track.id, TrackPatch(favorite = !track.favorite))
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(tracks = snapshot.tracks) }
            }
        }
    }

    fun deleteTrack(track: TrackItem) {
        viewModelScope.launch {
            runCatching {
                gateway.deleteTrack(track.id)
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(tracks = snapshot.tracks, playlists = snapshot.playlists) }
                postMessage("已删除：${track.title}")
            }
        }
    }

    fun cleanTrackNames() {
        viewModelScope.launch {
            runCatching {
                val count = gateway.cleanTrackNames()
                val snapshot = gateway.loadLibrary()
                _uiState.update { it.copy(tracks = snapshot.tracks) }
                postMessage(if (count > 0) "已智能整理 $count 首曲目标题" else "曲目标题已很干净")
            }
        }
    }

    fun cyclePlayMode() {
        val mode = playbackController.cyclePlayMode()
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchSettings(SettingsPatch(playMode = mode.wireValue))
                _uiState.update { it.copy(settings = updated) }
            }
        }
        postMessage("播放模式：${mode.labelZh}")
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
                postMessage("创建歌单失败：${err.message}")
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

    // --- Discover / Search / Favorites ---

    fun selectDiscoverSubTab(tab: DiscoverSubTab) {
        _uiState.update { it.copy(discoverSubTab = tab) }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun runSearch() {
        val q = _uiState.value.searchQuery.trim()
        viewModelScope.launch {
            runCatching { gateway.searchBilibili(q) }
                .onSuccess { results ->
                    _uiState.update { it.copy(searchResults = results) }
                }
                .onFailure { err ->
                    postMessage("搜索失败：${err.message}")
                }
        }
    }

    fun selectFavFolder(folderId: Long) {
        viewModelScope.launch {
            _uiState.update { it.copy(selectedFavFolderId = folderId) }
            runCatching { gateway.getFavoriteItems(folderId) }
                .onSuccess { items ->
                    _uiState.update { it.copy(favItems = items) }
                }
        }
    }

    // --- Settings, Auth & Sanitized Export/Import ---

    fun setEnableHiRes(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchSettings(SettingsPatch(enableHiRes = enabled))
                _uiState.update { it.copy(settings = updated) }
            }
        }
    }

    fun setAutoCache(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val updated = gateway.patchSettings(SettingsPatch(autoCache = enabled))
                _uiState.update { it.copy(settings = updated) }
            }
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            runCatching {
                val stats = gateway.clearCache()
                _uiState.update { it.copy(cacheStats = stats) }
                postMessage("已清空本地音频缓存")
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
                    postMessage("创建二维码失败：${err.message}")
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
                // Transient network hiccup during auto-poll should not wipe qrUrl.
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
                postMessage("Cookie 已通过 Android Keystore 加密保存")
            }.onFailure { err ->
                postMessage("登录失败：${err.message}")
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            StreamHeaderRegistry.clear()
            runCatching {
                val updated = gateway.logout()
                _uiState.update { it.copy(settings = updated) }
                postMessage("已退出登录并清除加密凭据")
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
                    postMessage("导出失败：${err.message}")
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
                    _uiState.update {
                        it.copy(
                            tracks = snapshot.tracks,
                            playlists = snapshot.playlists,
                            settings = snapshot.settings,
                            cacheStats = snapshot.cacheStats,
                            showExportImportDialog = false,
                        )
                    }
                    postMessage("已导入脱敏曲库（共 ${snapshot.tracks.size} 首曲目）")
                }
                .onFailure { err ->
                    postMessage("导入失败：${err.message}")
                }
        }
    }

    override fun onCleared() {
        stopQrAutoPolling()
        playbackController.release()
        super.onCleared()
    }

    companion object {
        private const val QR_POLL_INTERVAL_MS = 2_000L
    }
}
