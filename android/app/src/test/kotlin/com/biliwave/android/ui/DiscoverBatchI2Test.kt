package com.biliwave.android.ui

import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.DiscoverRecommendMode
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.PriorityUpItem
import com.biliwave.android.core.SearchSortOrder
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.UpSortOrder
import com.biliwave.android.core.findLibraryTrackFor
import com.biliwave.android.core.toImportInput
import com.biliwave.android.core.toPreviewTrackItem
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.screens.DiscoverBackAction
import com.biliwave.android.ui.screens.FeaturedRailAxisDecision
import com.biliwave.android.ui.screens.FeaturedRailAxisLock
import com.biliwave.android.ui.screens.extractMultiPartBadge
import com.biliwave.android.ui.screens.filterLibraryTracksForDiscoverSearch
import com.biliwave.android.ui.screens.formatDiscoverSubtitle
import com.biliwave.android.ui.screens.isDiscoverItemPlaying
import com.biliwave.android.ui.screens.resolveDiscoverBackAction
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiscoverBatchI2Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createGateway(root: File): LocalDemoCoreGateway {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        return LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false).apply {
            initPaths(dataDir.absolutePath, cacheDir.absolutePath)
        }
    }

    @Test
    fun discoverItemPlayingMatchesBvidCidAndFallsBackWhenDiscoverCidIsZero() {
        val playing = TrackItem(id = "tr_playing", bvid = "BV1PLAY", cid = 42L, title = "Playing")

        assertTrue(
            "Exact bvid + cid must highlight",
            isDiscoverItemPlaying(
                DiscoverItem(bvid = "BV1PLAY", cid = 42L, title = "", artist = ""),
                playing,
            ),
        )
        assertTrue(
            "Single-part discover cards (cid == 0) fall back to bvid",
            isDiscoverItemPlaying(
                DiscoverItem(bvid = "BV1PLAY", cid = 0L, title = "", artist = ""),
                playing,
            ),
        )
        assertFalse(
            "Another part of the same video must not highlight",
            isDiscoverItemPlaying(
                DiscoverItem(bvid = "BV1PLAY", cid = 43L, title = "", artist = ""),
                playing,
            ),
        )
        assertFalse(
            "Unrelated bvid must not highlight",
            isDiscoverItemPlaying(
                DiscoverItem(bvid = "BV1OTHER", cid = 42L, title = "", artist = ""),
                playing,
            ),
        )
        assertFalse(
            "Nothing is playing when the current track is null",
            isDiscoverItemPlaying(
                DiscoverItem(bvid = "BV1PLAY", cid = 42L, title = "", artist = ""),
                null,
            ),
        )
        assertFalse(
            "Blank bvids never match",
            isDiscoverItemPlaying(
                DiscoverItem(bvid = "", cid = 0L, title = "", artist = ""),
                TrackItem(id = "tr_blank", bvid = "", cid = 0L, title = "Blank"),
            ),
        )
    }

    @Test
    fun discoverSubtitleOmitsTagAlreadyShownBySelectedUpBadge() {
        val base = DiscoverItem(
            bvid = "BV1SUB",
            cid = 1L,
            title = "晴天",
            artist = "VV音乐局",
            duration = 269L,
            playCount = 123_000L,
        )

        assertEquals(
            "VV音乐局 · 04:29 · 12.3万播放 · Hi-Res",
            formatDiscoverSubtitle(base.copy(tag = "Hi-Res")),
        )
        assertEquals(
            "精选 UP badge already carries the tag, so it must not repeat in the subtitle",
            "VV音乐局 · 04:29 · 12.3万播放",
            formatDiscoverSubtitle(base.copy(tag = "精选 UP")),
        )
        assertEquals(
            "优先 tag is also represented by the badge",
            "VV音乐局 · 04:29 · 12.3万播放",
            formatDiscoverSubtitle(base.copy(tag = "优先推荐")),
        )
        assertEquals(
            "Empty metadata degrades to just the artist",
            "VV音乐局",
            formatDiscoverSubtitle(
                DiscoverItem(bvid = "BV1SUB", cid = 1L, title = "晴天", artist = "VV音乐局"),
            ),
        )
        assertEquals(
            "Nothing to show stays blank",
            "",
            formatDiscoverSubtitle(DiscoverItem(bvid = "BV1SUB", cid = 1L, title = "", artist = "")),
        )
    }

    @Test
    fun discoverItemMatchingPrefersBvidCidAndFallsBackWhenCidZero() {
        val formalP1 = TrackItem(id = "tr_p1", bvid = "BV1MULTI", cid = 10L, title = "P1")
        val formalP2 = TrackItem(id = "tr_p2", bvid = "BV1MULTI", cid = 20L, title = "P2")
        val previewLike = TrackItem(
            id = "preview_BV1MULTI_20",
            bvid = "BV1MULTI",
            cid = 20L,
            title = "Preview",
        )
        val tracks = listOf(previewLike, formalP1, formalP2)

        assertEquals(
            "tr_p2",
            tracks.findLibraryTrackFor(DiscoverItem(bvid = "BV1MULTI", cid = 20L, title = "", artist = ""))?.id,
        )
        assertNull(
            "A different multi-part cid must not fall back to another part",
            tracks.findLibraryTrackFor(DiscoverItem(bvid = "BV1MULTI", cid = 30L, title = "", artist = "")),
        )
        assertEquals(
            "tr_p1",
            tracks.findLibraryTrackFor(DiscoverItem(bvid = "BV1MULTI", cid = 0L, title = "", artist = ""))?.id,
        )
        assertNull(
            "Unrelated bvid is not in library",
            tracks.findLibraryTrackFor(DiscoverItem(bvid = "BV1OTHER", cid = 0L, title = "", artist = "")),
        )
    }

    @Test
    fun discoverFeedAndSearchRequestsForwardModeUpMidAndSortOrder() {
        assertEquals(
            listOf("ups", "for_you", "hires", "vocal", "mix"),
            DiscoverRecommendMode.entries.map { it.wireValue },
        )
        assertEquals(listOf("click", "pubdate"), UpSortOrder.entries.map { it.wireValue })
        assertEquals(
            listOf("totalrank", "click", "pubdate", "dm", "stow"),
            SearchSortOrder.entries.map { it.wireValue },
        )

        val up = PriorityUpItem(mid = 9_666_167L, name = "VV音乐局", tag = "Hi-Res 无损")
        DiscoverRecommendMode.entries.forEach { mode ->
            val state = BiliWaveUiState(
                discoverMode = mode,
                selectedUpMid = if (mode == DiscoverRecommendMode.UPS) "9666167" else "42",
                upSortOrder = UpSortOrder.PUBDATE,
                settings = SettingsViewData(priorityUps = listOf(up)),
            )
            val request = BiliWaveViewModel.resolveDiscoverFeedRequest(state, page = 2)
            assertEquals(mode, request.mode)
            assertEquals(2, request.page)
            assertEquals(if (mode == DiscoverRecommendMode.UPS) "9666167" else "all", request.upMid)
            assertEquals("pubdate", request.order.wireValue)
        }

        val searchRequest = BiliWaveViewModel.resolveSearchRequest(
            BiliWaveUiState(searchQuery = " 晴天 ", searchSortOrder = SearchSortOrder.DM),
            page = 3,
        )
        assertEquals("晴天", searchRequest.keyword)
        assertEquals(3, searchRequest.page)
        assertEquals("dm", searchRequest.order.wireValue)

        assertEquals(
            "发现 · 精选 UP · VV音乐局",
            BiliWaveViewModel.resolveDiscoverSourceLabel(
                BiliWaveUiState(
                    discoverMode = DiscoverRecommendMode.UPS,
                    selectedUpMid = "9666167",
                    settings = SettingsViewData(priorityUps = listOf(up)),
                ),
            ),
        )
        assertEquals(
            "收藏夹：夜听",
            BiliWaveViewModel.resolveDiscoverSourceLabel(
                BiliWaveUiState(
                    discoverSubTab = DiscoverSubTab.FAVORITES,
                    selectedFavFolderId = 1001L,
                    favFolders = listOf(
                        FavFolderItem(id = 1001L, mediaId = 1L, title = "夜听", mediaCount = 12),
                    ),
                ),
            ),
        )
        assertEquals(
            "搜索：晴天",
            BiliWaveViewModel.resolveDiscoverSourceLabel(
                BiliWaveUiState(discoverSubTab = DiscoverSubTab.SEARCH, searchQuery = "晴天"),
            ),
        )
    }

    @Test
    fun queuePlaylistPlanReplacesPreviewIdsWithImportedTracksInOrder() {
        val realA = TrackItem(id = "tr_a", bvid = "BV1PA", cid = 1L, title = "A")
        val previewB = DiscoverItem(bvid = "BV1PB", cid = 2L, title = "B", artist = "UP").toPreviewTrackItem()
        val previewC = DiscoverItem(bvid = "BV1PC", cid = 3L, title = "C", artist = "UP").toPreviewTrackItem()
        val realB = TrackItem(id = "tr_b", bvid = "BV1PB", cid = 2L, title = "B")
        val realC = TrackItem(id = "tr_c", bvid = "BV1PC", cid = 3L, title = "C")

        val promptIds = BiliWaveViewModel.buildQueuePlaylistTrackIds(
            queueItems = listOf(realA, previewB, realA, previewC, previewB),
            importedByPreviewId = mapOf(previewB.id to realB, previewC.id to realC),
        )
        assertEquals(listOf("tr_a", "tr_b", "tr_c"), promptIds)
        assertFalse(promptIds.any { it.startsWith("preview_") })

        // Missing imports are skipped so a preview ID can never leak into a saved playlist.
        assertTrue(
            BiliWaveViewModel.buildQueuePlaylistTrackIds(
                queueItems = listOf(previewC),
                importedByPreviewId = emptyMap(),
            ).isEmpty(),
        )
    }

    @Test
    fun searchHistoryDeduplicatesKeepsLatestAndCapsAtTen() {
        val history = (1..10).map { "词$it" }
        val merged = BiliWaveViewModel.mergeSearchHistory(history, "词5")
        assertEquals(10, merged.size)
        assertEquals("词5", merged.first())
        assertEquals(1, merged.count { it == "词5" })

        val capped = BiliWaveViewModel.mergeSearchHistory(history, "新词")
        assertEquals(10, capped.size)
        assertEquals("新词", capped.first())
        assertFalse(capped.contains("词10"))

        val appended = BiliWaveViewModel.mergeSearchHistory(listOf("晴天", "夜航星"), "  起风了  ")
        assertEquals(listOf("起风了", "晴天", "夜航星"), appended)
    }

    @Test
    fun favoriteAndPlaylistAutoImportDedupesAndBatchCreatesSameNamePlaylist() = runTest {
        val gateway = createGateway(tempFolder.newFolder("fav-dedupe"))

        // DEC-1: favoriting a not-yet-imported item auto-imports it once, then favorites it.
        val item = DiscoverItem(
            bvid = "BV1FAV000001",
            cid = 777L,
            title = "Favorite Song",
            artist = "UP",
            duration = 200L,
        )
        val firstImport = gateway.importTracks(listOf(item.toImportInput())).single()
        gateway.patchTrack(firstImport.id, TrackPatch(favorite = true))
        val duplicateImport = gateway.importTracks(listOf(item.toImportInput())).single()
        assertEquals(firstImport.id, duplicateImport.id)
        assertEquals(1, gateway.loadLibrary().tracks.size)
        assertTrue(gateway.loadLibrary().tracks.single().favorite)

        // DEC-1: adding the same item to an existing playlist must not duplicate playlist entries.
        val playlist = gateway.createPlaylist("测试歌单")
        gateway.importTracks(listOf(item.toImportInput()), playlistId = playlist.id)
        gateway.importTracks(listOf(item.toImportInput()), playlistId = playlist.id)
        assertEquals(
            listOf(firstImport.id),
            gateway.loadLibrary().playlists.first { it.id == playlist.id }.trackIds,
        )

        // Favorites batch import with auto-created same-name playlist.
        val favItems = listOf(
            DiscoverItem(bvid = "BV1FAV000002", cid = 778L, title = "Fav 2", artist = "UP"),
            DiscoverItem(bvid = "BV1FAV000003", cid = 779L, title = "Fav 3", artist = "UP"),
        )
        val imported = gateway.importTracks(
            favItems.map { it.toImportInput() },
            newPlaylistName = "收藏夹 · 夜听",
        )
        assertEquals(2, imported.size)
        val created = gateway.loadLibrary().playlists.first { it.name == "收藏夹 · 夜听" }
        assertEquals(imported.map { it.id }.toSet(), created.trackIds.toSet())
        assertFalse(gateway.exportSanitizedLibraryJson().contains("preview_"))
    }

    @Test
    fun priorityUpAddDeleteParsesLinksAndPersistsDeduplication() = runTest {
        val gateway = createGateway(tempFolder.newFolder("priority-ups"))

        val added = gateway.addPriorityUp("https://space.bilibili.com/123456789?spm_id_from=333.1")
        assertTrue(added.added)
        assertEquals(123456789L, added.priorityUps.last().mid)
        assertEquals("UP 123456789", added.priorityUps.last().name)
        assertEquals("已加入聚合列表", added.message)

        val duplicate = gateway.addPriorityUp("uid:123456789")
        assertFalse(duplicate.added)
        assertEquals("该 UP 已在聚合列表中", duplicate.message)
        assertEquals(1, gateway.loadLibrary().settings.priorityUps.count { it.mid == 123456789L })

        val deleted = gateway.deletePriorityUp(123456789L)
        assertFalse(deleted.any { it.mid == 123456789L })
        assertFalse(gateway.loadLibrary().settings.priorityUps.any { it.mid == 123456789L })
    }

    @Test
    fun localPreviewGatewayNeverMutatesLibraryFile() = runTest {
        val root = tempFolder.newFolder("local-preview")
        val gateway = createGateway(root)
        val libraryFile = File(root, "data/library.json")
        val before = libraryFile.readBytes()

        val stream = gateway.resolvePreviewAudioStream("BV1PREVIEWLOC", 77L)
        val lyrics = gateway.getPreviewLyrics("BV1PREVIEWLOC", 77L, "Preview Song", "UP")

        assertEquals("preview_BV1PREVIEWLOC_77", stream.trackId)
        assertEquals(false, stream.isLocalFile)
        assertTrue(stream.url.isNotBlank())
        assertEquals("preview_BV1PREVIEWLOC_77", lyrics.trackId)
        assertTrue(lyrics.lines.isNotEmpty())
        assertTrue(libraryFile.readBytes().contentEquals(before))
        assertTrue(gateway.loadLibrary().tracks.isEmpty())
    }

    @Test
    fun featuredRailAxisLockRespondsAtNativeSlopAndYieldsVerticalDiagonalPulls() {
        val slop = 8f
        assertEquals(
            "Pure horizontal drag locks immediately at 1.0x touchSlop without 1.8x sluggishness",
            FeaturedRailAxisDecision.LOCK_HORIZONTAL,
            FeaturedRailAxisLock.decide(dx = 9f, dy = 0f, touchSlop = slop),
        )
        assertEquals(
            FeaturedRailAxisDecision.LOCK_HORIZONTAL,
            FeaturedRailAxisLock.decide(dx = -9f, dy = 2f, touchSlop = slop),
        )
        assertEquals(
            "Mildly diagonal horizontal pull still locks horizontal",
            FeaturedRailAxisDecision.LOCK_HORIZONTAL,
            FeaturedRailAxisLock.decide(dx = 12f, dy = 10f, touchSlop = slop),
        )
        assertEquals(
            "Predominantly vertical diagonal pull yields to outer LazyColumn / PullToRefreshBox",
            FeaturedRailAxisDecision.YIELD_VERTICAL,
            FeaturedRailAxisLock.decide(dx = 12f, dy = 15f, touchSlop = slop),
        )
        assertEquals(
            FeaturedRailAxisDecision.YIELD_VERTICAL,
            FeaturedRailAxisLock.decide(dx = 0f, dy = 9f, touchSlop = slop),
        )
        assertEquals(
            "Sub-slop jitter stays undecided",
            FeaturedRailAxisDecision.UNDECIDED,
            FeaturedRailAxisLock.decide(dx = 4f, dy = 4f, touchSlop = slop),
        )
    }

    @Test
    fun discoverBackActionFollowsLayeredHierarchy() {
        assertEquals(
            DiscoverBackAction.NONE,
            resolveDiscoverBackAction(
                selectedTab = MainTab.LIBRARY,
                discoverSubTab = DiscoverSubTab.SEARCH,
                favSelectionMode = true,
                searchQuery = "晴天",
            ),
        )
        assertEquals(
            DiscoverBackAction.EXIT_FAV_SELECTION,
            resolveDiscoverBackAction(
                selectedTab = MainTab.DISCOVER,
                discoverSubTab = DiscoverSubTab.FAVORITES,
                favSelectionMode = true,
                searchQuery = "",
            ),
        )
        assertEquals(
            DiscoverBackAction.CLEAR_SEARCH_QUERY,
            resolveDiscoverBackAction(
                selectedTab = MainTab.DISCOVER,
                discoverSubTab = DiscoverSubTab.SEARCH,
                favSelectionMode = false,
                searchQuery = "晴天",
            ),
        )
        assertEquals(
            DiscoverBackAction.EXIT_SEARCH_TO_BROWSE,
            resolveDiscoverBackAction(
                selectedTab = MainTab.DISCOVER,
                discoverSubTab = DiscoverSubTab.SEARCH,
                favSelectionMode = false,
                searchQuery = "",
            ),
        )
        assertEquals(
            DiscoverBackAction.RETURN_TO_RECOMMEND,
            resolveDiscoverBackAction(
                selectedTab = MainTab.DISCOVER,
                discoverSubTab = DiscoverSubTab.FAVORITES,
                favSelectionMode = false,
                searchQuery = "",
            ),
        )
        assertEquals(
            DiscoverBackAction.NONE,
            resolveDiscoverBackAction(
                selectedTab = MainTab.DISCOVER,
                discoverSubTab = DiscoverSubTab.RECOMMEND,
                favSelectionMode = false,
                searchQuery = "",
            ),
        )
    }

    @Test
    fun filterLibraryTracksForDiscoverSearchMatchesMetadataAndExcludesPreviews() {
        val tracks = listOf(
            TrackItem(id = "tr_1", bvid = "BV1AAA", title = "晴天 Live", artist = "周杰伦", album = "叶惠美"),
            TrackItem(id = "tr_2", bvid = "BV1BBB", title = "夜航星", artist = "不才", album = "我的三体"),
            TrackItem(id = "preview_BV1CCC_1", bvid = "BV1CCC", title = "晴天 试听", artist = "UP"),
            TrackItem(id = "tr_3", bvid = "BV1QING", title = "钢琴曲", artist = "晴天钢琴社", album = "纯音乐"),
        )

        assertTrue(filterLibraryTracksForDiscoverSearch(tracks, "   ").isEmpty())
        assertEquals(
            listOf("tr_1", "tr_3"),
            filterLibraryTracksForDiscoverSearch(tracks, "晴天").map { it.id },
        )
        assertEquals(
            listOf("tr_2"),
            filterLibraryTracksForDiscoverSearch(tracks, "三体").map { it.id },
        )
        assertEquals(
            listOf("tr_3"),
            filterLibraryTracksForDiscoverSearch(tracks, "bv1qing").map { it.id },
        )
    }

    @Test
    fun extractMultiPartBadgeDetectsMultiPartCountsAndIgnoresSinglePart() {
        fun itemWithTag(tag: String) = DiscoverItem(bvid = "BV1MP", title = "合集", artist = "UP", tag = tag)

        assertEquals("12P", extractMultiPartBadge(itemWithTag("12P")))
        assertEquals("3P", extractMultiPartBadge(itemWithTag("精选 · 3p")))
        assertEquals("8P", extractMultiPartBadge(itemWithTag("共 8 集")))
        assertEquals("多P", extractMultiPartBadge(itemWithTag("多P合集")))
        assertNull(extractMultiPartBadge(itemWithTag("1P")))
        assertNull(extractMultiPartBadge(itemWithTag("Hi-Res")))
        assertNull(extractMultiPartBadge(itemWithTag("")))
    }
}
