package com.biliwave.android.ui

import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.LibraryCollectionGrouper
import com.biliwave.android.core.LibraryDocumentV1
import com.biliwave.android.core.LibraryFilterTab
import com.biliwave.android.core.LibrarySanitizer
import com.biliwave.android.core.LibrarySnapshot
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.QrLoginState
import com.biliwave.android.core.QrLoginStatus
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.UniffiCoreGateway
import com.biliwave.android.playback.QueueSource
import com.biliwave.android.playback.StreamResolutionRegistry
import com.biliwave.android.core.DiscoverLibraryLookup
import com.biliwave.android.ui.screens.canonicalChapterNumbers
import com.biliwave.android.ui.screens.resolveVisiblePartsForCollection
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidAuditTest {
    private val item = DiscoverItem("BV1", 1, "歌曲", "作者")
    private val track = TrackItem("one", bvid = item.bvid, cid = item.cid)
    private val playlist = PlaylistItem("p", "晚安", listOf(track.id))

    @Test
    fun editsDoNotRelabelOrPaginateAnUnsubmittedQuery() {
        val state = BiliWaveUiState(
            discoverSubTab = DiscoverSubTab.SEARCH,
            searchQuery = "草稿",
            committedSearchQuery = "晴天",
            hasSearched = true,
        )
        assertEquals("晴天", BiliWaveViewModel.resolveSearchRequest(state, 2).keyword)
        assertEquals("搜索：晴天", BiliWaveViewModel.resolveDiscoverSourceLabel(state))
        val cleared = state.copy(searchResults = listOf(item), isLoadingMoreSearch = true).clearedSearch()
        assertTrue(cleared.committedSearchQuery.isEmpty())
        assertTrue(cleared.searchResults.isEmpty())
        assertFalse(cleared.hasSearched)
        assertFalse(cleared.isLoadingMoreSearch)
    }

    @Test
    fun accountChangeClearsInFlightFoldersSelectionsLoginAndRecommendations() {
        val previous = BiliWaveUiState(
            selectedFavFolderId = 1L, favPage = 4, hasMoreFav = true,
            favItems = listOf(item), favSelectedKeys = setOf("BV1_1"), favSelectionMode = true,
            isLoadingMoreFav = true, isImportingFavBatch = true, favLoadMoreError = "失败",
            qrLoginState = QrLoginState(QrLoginStatus.PENDING), showQrDialog = true,
            discoverItems = listOf(item), tracks = listOf(track),
        )
        val reset = previous.resetAccountContent()
        val lateResponse = reset.appendFavoritePage(1L, listOf(item), 2, true)
        assertEquals(reset, lateResponse)
        assertEquals(BiliWaveUiState(tracks = listOf(track), hasMoreDiscover = false), reset)
    }

    @Test
    fun repeatedFavoritePageStopsDespiteServerHasMore() {
        val state = BiliWaveUiState(selectedFavFolderId = 1L, favItems = listOf(item), isLoadingMoreFav = true)
        val second = state.appendFavoritePage(1L, listOf(item, item.copy(cid = 2), item.copy(cid = 2)), 2, true)
        assertEquals(2, second.favItems.size)
        assertTrue(second.hasMoreFav)
        assertFalse(second.isLoadingMoreFav)
        assertFalse(second.appendFavoritePage(1L, listOf(item), 3, true).hasMoreFav)
        assertFalse(second.appendFavoritePage(1L, emptyList(), 3, true).hasMoreFav)
    }

    @Test
    fun renameSerializesExplicitCollectionTitleOnlyForNamedMembers() {
        val patch = track.copy(collectionTitle = "旧名").collectionRenamePatch("新名")
        val payload = LibrarySanitizer.json.parseToJsonElement(UniffiCoreGateway.buildPatchTrackPayloadJson(patch)).jsonObject
        assertEquals("新名", payload.getValue("collectionTitle").jsonPrimitive.content)
        assertEquals("新名", patch.album)
        assertNull(track.collectionRenamePatch("专辑").collectionTitle)
    }

    @Test
    fun disappearingLastCollectionResetsFilterAndQueueLabel() {
        val stale = BiliWaveUiState(tracks = listOf(track), libraryFilterTab = LibraryFilterTab.COLLECTIONS)
        assertEquals(QueueSource.libraryAll(), BiliWaveViewModel.resolveLibraryQueueSource(stale))
        assertEquals(LibraryFilterTab.ALL, stale.withTracks(listOf(track)).libraryFilterTab)
    }

    @Test
    fun duplicatePlaylistAddShortCircuitsOnlyExistingTrack() {
        assertEquals("已在歌单「晚安」中", playlist.duplicateMessage(track.id))
        assertNull(playlist.duplicateMessage("two"))
    }

    @Test
    fun backupPreviewAndConfirmationSyncCachePlaybackAndUi() = runTest {
        val settings = SettingsViewData(autoCache = false, maxCacheMB = 512, playMode = "single")
        val backup = LibraryDocumentV1(
            tracks = listOf(track.copy(localPath = "old.mp3")), playlists = listOf(playlist), settings = settings,
        )
        val preview = BackupPreview.parse(LibrarySanitizer.exportSanitized(backup))
        assertEquals(1, preview.tracks)
        assertEquals(1, preview.playlists)
        assertFalse(preview.json.contains("old.mp3"))
        val snapshot = LibrarySnapshot(listOf(track), listOf(playlist), settings, CacheStatsData())
        StreamResolutionRegistry.put(track.id, ResolvedStream(track.id, "https://example.invalid/audio"))
        var cache: Pair<Boolean, Long>? = null
        var mode: PlayMode? = null
        var tracks = emptyList<TrackItem>()
        snapshot.syncImportedSettings({ enabled, mb -> cache = enabled to mb }, { tracks = it }, { mode = it })
        assertNull(StreamResolutionRegistry.getValid(track.id))
        assertEquals(false to 512L, cache)
        assertEquals(PlayMode.REPEAT_ONE, mode)
        assertEquals(snapshot.tracks, tracks)
        val result = BiliWaveUiState(pendingBackup = preview, showExportImportDialog = true).afterBackupImport(snapshot)
        assertEquals(settings, result.settings)
        assertEquals(listOf(playlist), result.playlists)
        assertNull(result.pendingBackup)
        assertFalse(result.showExportImportDialog)
    }

    @Test
    fun lookupSupportsVideoWildcardAndExactParts() {
        val lookup = DiscoverLibraryLookup(listOf(track, track.copy(id = "two", cid = 2)))
        assertEquals(track, lookup[item.copy(cid = 0)])
        assertEquals("two", lookup[item.copy(cid = 2)]?.id)
        assertNull(lookup[item.copy(cid = 3)])
    }

    @Test
    fun chapterSearchUsesForwardNumberEvenWhenReversed() {
        val first = track.copy(isChapter = true)
        val second = first.copy(id = "two", trimStart = 60.0)
        val tracks = listOf(second, first)
        val collection = requireNotNull(LibraryCollectionGrouper.findCollectionForTrack(tracks, first))
        val numbers = canonicalChapterNumbers(tracks)
        assertEquals(2, numbers[second.id])
        assertEquals(listOf(second), resolveVisiblePartsForCollection(collection.copy(tracks = tracks), numbers, "P2"))
    }
}
