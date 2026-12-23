package com.biliwave.android.ui

import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.LibraryFilterTab
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.CollectionProgressStore
import com.biliwave.android.playback.InMemoryProgressBackend
import com.biliwave.android.playback.QueueSource
import com.biliwave.android.playback.QueueSourceType
import com.biliwave.android.ui.screens.buildSingleTrackSubtitle
import com.biliwave.android.ui.screens.computeCleanNamePreviews
import com.biliwave.android.ui.screens.detectClipboardBiliUrl
import com.biliwave.android.ui.screens.resolveCollectionLocateIndex
import com.biliwave.android.ui.screens.shouldShowClipboardBanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCollectionsWiringTest {

    @Test
    fun resolveCollectionModeOverride_switchesToOrderOnceWhenGlobalOrCurrentIsShuffle() {
        val fromGlobalShuffle = BiliWaveViewModel.resolveCollectionModeOverride(
            globalPlayMode = PlayMode.SHUFFLE,
            currentActiveMode = PlayMode.SHUFFLE,
            wasOverrideActive = false,
        )
        assertEquals(PlayMode.ORDER_ONCE, fromGlobalShuffle.playModeOverride)
        assertTrue(fromGlobalShuffle.nextOverrideActive)

        val fromActiveShuffleOnly = BiliWaveViewModel.resolveCollectionModeOverride(
            globalPlayMode = PlayMode.LIST_LOOP,
            currentActiveMode = PlayMode.SHUFFLE,
            wasOverrideActive = false,
        )
        assertEquals(PlayMode.ORDER_ONCE, fromActiveShuffleOnly.playModeOverride)
        assertTrue(fromActiveShuffleOnly.nextOverrideActive)
    }

    @Test
    fun resolveCollectionModeOverride_preservesSequentialModesAndClearsStaleOverride() {
        val normalLoop = BiliWaveViewModel.resolveCollectionModeOverride(
            globalPlayMode = PlayMode.LIST_LOOP,
            currentActiveMode = PlayMode.LIST_LOOP,
            wasOverrideActive = false,
        )
        assertNull(normalLoop.playModeOverride)
        assertFalse(normalLoop.nextOverrideActive)

        val restoreAfterOverride = BiliWaveViewModel.resolveCollectionModeOverride(
            globalPlayMode = PlayMode.LIST_LOOP,
            currentActiveMode = PlayMode.REPEAT_ONE,
            wasOverrideActive = true,
        )
        assertEquals(PlayMode.LIST_LOOP, restoreAfterOverride.playModeOverride)
        assertFalse(restoreAfterOverride.nextOverrideActive)
    }

    @Test
    fun filterLibraryTracks_collectionsTabOnlyReturnsGroupedMembers() {
        val tracks = listOf(
            TrackItem(id = "tr_s1", bvid = "BV1single0001", cid = 1, title = "单曲A", addedAt = 10),
            TrackItem(id = "tr_m1", bvid = "BV1book000001", cid = 11, page = 1, title = "第一章", album = "三体", addedAt = 20),
            TrackItem(id = "tr_m2", bvid = "BV1book000001", cid = 12, page = 2, title = "第二章", album = "三体", addedAt = 20),
        )
        val state = BiliWaveUiState(
            tracks = tracks,
            libraryFilterTab = LibraryFilterTab.COLLECTIONS,
        )
        val filtered = BiliWaveViewModel.filterLibraryTracks(state)
        assertEquals(listOf("tr_m1", "tr_m2"), filtered.map { it.id })
    }

    @Test
    fun queueSourceCollection_exposesCollectionOriginLabel() {
        val source = QueueSource.collection("bvid:BV1book000001", "三体全集")
        assertEquals(QueueSourceType.COLLECTION, source.type)
        assertEquals("来自合集：三体全集", source.displayOrigin())
    }

    @Test
    fun visibleLibraryTracksForPlayback_preservesCollectionOrderUnderTitleAndDurationSort() {
        val singleAlpha = TrackItem(
            id = "tr_alpha",
            bvid = "BV1single0001",
            cid = 1L,
            title = "Alpha 单曲",
            duration = 60L,
            addedAt = 100L,
        )
        val singleZeta = TrackItem(
            id = "tr_zeta",
            bvid = "BV1single0002",
            cid = 2L,
            title = "Zeta 长曲",
            duration = 900L,
            addedAt = 50L,
        )
        val colP1 = TrackItem(
            id = "tr_p1",
            bvid = "BV1book000001",
            cid = 11L,
            page = 1,
            title = "Z-第1集",
            album = "Middle 合集",
            duration = 100L,
            addedAt = 200L,
        )
        val colP2 = TrackItem(
            id = "tr_p2",
            bvid = "BV1book000001",
            cid = 12L,
            page = 2,
            title = "A-第2集",
            album = "Middle 合集",
            duration = 500L,
            addedAt = 200L,
        )
        val colP3 = TrackItem(
            id = "tr_p3",
            bvid = "BV1book000001",
            cid = 13L,
            page = 3,
            title = "M-第3集",
            album = "Middle 合集",
            duration = 200L,
            addedAt = 200L,
        )
        val tracks = listOf(singleAlpha, colP3, singleZeta, colP1, colP2)

        // TITLE_ASC: Alpha < Middle 合集 (parts stay strictly p1 -> p2 -> p3) < Zeta
        val byTitle = BiliWaveViewModel.visibleLibraryTracksForPlayback(
            BiliWaveUiState(
                tracks = tracks,
                librarySortOrder = LibrarySortOrder.TITLE_ASC,
            ),
        )
        assertEquals(
            listOf("tr_alpha", "tr_p1", "tr_p2", "tr_p3", "tr_zeta"),
            byTitle.map { it.id },
        )

        // DURATION_DESC: Zeta (900s) > Middle 合集 (total 800s, parts stay p1 -> p2 -> p3) > Alpha (60s)
        val byDuration = BiliWaveViewModel.visibleLibraryTracksForPlayback(
            BiliWaveUiState(
                tracks = tracks,
                librarySortOrder = LibrarySortOrder.DURATION_DESC,
            ),
        )
        assertEquals(
            listOf("tr_zeta", "tr_p1", "tr_p2", "tr_p3", "tr_alpha"),
            byDuration.map { it.id },
        )

        // Reversed collection key mirrors LibraryScreen reversed episode display order
        val reversedCol = BiliWaveViewModel.visibleLibraryTracksForPlayback(
            BiliWaveUiState(
                tracks = tracks,
                librarySortOrder = LibrarySortOrder.TITLE_ASC,
                reversedCollectionKeys = setOf("bvid:BV1book000001"),
            ),
        )
        assertEquals(
            listOf("tr_alpha", "tr_p3", "tr_p2", "tr_p1", "tr_zeta"),
            reversedCol.map { it.id },
        )

        // COLLECTIONS filter falls back to ALL when library has no collections (matching LibraryScreen)
        val fallbackWhenNoCollections = BiliWaveViewModel.visibleLibraryTracksForPlayback(
            BiliWaveUiState(
                tracks = listOf(singleAlpha, singleZeta),
                libraryFilterTab = LibraryFilterTab.COLLECTIONS,
                librarySortOrder = LibrarySortOrder.TITLE_ASC,
            ),
        )
        assertEquals(
            listOf("tr_alpha", "tr_zeta"),
            fallbackWhenNoCollections.map { it.id },
        )
    }

    @Test
    fun cleanupDeletedTrackResources_evictsCacheWithoutSiblingAndClearsProgress() {
        val progressStore = CollectionProgressStore(InMemoryProgressBackend())
        val p1 = TrackItem(
            id = "tr_p1",
            bvid = "BV1book000001",
            cid = 11L,
            page = 1,
            title = "第1集",
            duration = 900L,
            cacheKey = "ck_p1",
        )
        val p2 = TrackItem(
            id = "tr_p2",
            bvid = "BV1book000001",
            cid = 12L,
            page = 2,
            title = "第2集",
            duration = 900L,
            cacheKey = null,
        )
        val sharedChapter = TrackItem(
            id = "tr_ch1",
            bvid = "BV1shared0001",
            cid = 21L,
            page = 1,
            title = "章节1",
            duration = 900L,
            isChapter = true,
            cacheKey = "ck_shared",
        )
        val remainingSibling = TrackItem(
            id = "tr_full",
            bvid = "BV1shared0001",
            cid = 21L,
            page = 1,
            title = "原完整视频",
            duration = 3600L,
            cacheKey = "ck_shared",
        )
        val unrelated = TrackItem(
            id = "tr_keep",
            bvid = "BV1keep000001",
            cid = 31L,
            title = "保留长音频",
            duration = 1200L,
            cacheKey = "ck_keep",
        )
        val allTracks = listOf(p1, p2, sharedChapter, remainingSibling, unrelated)

        progressStore.recordProgress("bvid:BV1book000001", p1, 120_000L, 900_000L, force = true)
        progressStore.recordProgress("track:tr_p1", p1, 120_000L, 900_000L, force = true)
        progressStore.recordProgress("track:tr_p2", p2, 60_000L, 900_000L, force = true)
        progressStore.recordProgress("track:tr_ch1", sharedChapter, 30_000L, 900_000L, force = true)
        progressStore.recordProgress("track:tr_keep", unrelated, 240_000L, 1_200_000L, force = true)

        val evictedIds = mutableListOf<String>()
        BiliWaveViewModel.cleanupDeletedTrackResources(
            deletedTracks = listOf(p1, p2, sharedChapter),
            allTracksBeforeDelete = allTracks,
            collectionKey = "bvid:BV1book000001",
            clearProgress = progressStore::clearProgress,
            removeTrackCache = { evictedIds += it.id },
        )

        assertEquals(listOf("tr_p1", "tr_p2"), evictedIds)
        assertNull(progressStore.getProgress("bvid:BV1book000001"))
        assertNull(progressStore.getProgress("track:tr_p1"))
        assertNull(progressStore.getProgress("track:tr_p2"))
        assertNull(progressStore.getProgress("track:tr_ch1"))
        assertEquals("tr_keep", progressStore.getProgress("track:tr_keep")?.lastTrackId)
    }

    @Test
    fun stateAfterSelectTab_resetsFavoritesSelectionWhenLeavingDiscover() {
        val inDiscoverBatch = BiliWaveUiState(
            selectedTab = MainTab.DISCOVER,
            favSelectionMode = true,
            favSelectedKeys = setOf("BV1a:1", "BV1b:2"),
        )
        val stayingDiscover = BiliWaveViewModel.stateAfterSelectTab(inDiscoverBatch, MainTab.DISCOVER)
        assertTrue(stayingDiscover.favSelectionMode)
        assertEquals(setOf("BV1a:1", "BV1b:2"), stayingDiscover.favSelectedKeys)

        val leftToLibrary = BiliWaveViewModel.stateAfterSelectTab(inDiscoverBatch, MainTab.LIBRARY)
        assertEquals(MainTab.LIBRARY, leftToLibrary.selectedTab)
        assertFalse(leftToLibrary.favSelectionMode)
        assertTrue(leftToLibrary.favSelectedKeys.isEmpty())
    }

    @Test
    fun detectClipboardBiliUrl_andBannerVisibility_respectsDismissalAndMultiSelect() {
        val extracted = detectClipboardBiliUrl("【推荐】看看这个 https://b23.tv/ab_12-CD 非常好听")
        assertEquals("https://b23.tv/ab_12-CD", extracted)

        val bvidFallback = detectClipboardBiliUrl("快听 BV1xx411c7mD 这首")
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD", bvidFallback)

        assertNull(detectClipboardBiliUrl("普通剪贴板文本，没有视频链接"))

        assertTrue(
            shouldShowClipboardBanner(
                detectedUrl = extracted,
                dismissedUrl = null,
                multiSelectMode = false,
            ),
        )
        assertFalse(
            shouldShowClipboardBanner(
                detectedUrl = extracted,
                dismissedUrl = extracted,
                multiSelectMode = false,
            ),
        )
        assertFalse(
            shouldShowClipboardBanner(
                detectedUrl = extracted,
                dismissedUrl = null,
                multiSelectMode = true,
            ),
        )
    }

    @Test
    fun buildSingleTrackSubtitle_placesResumePositionBeforeLongArtist() {
        val track = TrackItem(
            id = "tr_long",
            title = "深夜电台",
            artist = "非常非常长的播客电台创作者名字测试截断",
            duration = 3600L,
            quality = "Hi-Res",
        )
        val progress = CollectionProgress(
            collectionKey = "track:tr_long",
            lastTrackId = "tr_long",
            lastPage = 1,
            lastPositionMs = 83_000L,
            lastDurationMs = 3_600_000L,
            completed = false,
        )
        val withResume = buildSingleTrackSubtitle(track, progress)
        assertTrue(withResume.startsWith("续播 01:23 · "))
        assertTrue(withResume.contains("Hi-Res"))

        val completedSub = buildSingleTrackSubtitle(track, progress.copy(completed = true))
        assertFalse(completedSub.startsWith("续播 "))
        assertTrue(completedSub.startsWith(track.artist))
    }

    @Test
    fun resolveCollectionLocateIndex_prefersCurrentTrackThenResumedTrackOnDemand() {
        val p1 = TrackItem(id = "tr_p1", bvid = "BV1col0000001", page = 1, title = "第1集")
        val p2 = TrackItem(id = "tr_p2", bvid = "BV1col0000001", page = 2, title = "第2集")
        val p3 = TrackItem(id = "tr_p3", bvid = "BV1col0000001", page = 3, title = "第3集")
        val parts = listOf(p1, p2, p3)
        val progress = CollectionProgress(
            collectionKey = "bvid:BV1col0000001",
            lastTrackId = "tr_p2",
            lastPage = 2,
            lastPositionMs = 45_000L,
            lastDurationMs = 300_000L,
            completed = false,
        )

        assertEquals(2, resolveCollectionLocateIndex(parts, currentTrackId = "tr_p3", progress = progress))
        assertEquals(1, resolveCollectionLocateIndex(parts, currentTrackId = "tr_other", progress = progress))
        assertEquals(-1, resolveCollectionLocateIndex(parts, currentTrackId = "tr_other", progress = null))
        assertEquals(-1, resolveCollectionLocateIndex(emptyList(), currentTrackId = "tr_p1", progress = progress))
    }

    @Test
    fun computeCleanNamePreviews_detectsDirtyTitlesAndSkipsCleanTracks() {
        val dirty = TrackItem(
            id = "tr_dirty",
            title = "【Hi-Res无损】《夜曲》- 周杰伦 [官方MV]",
            artist = "搬运UP主",
        )
        val clean = TrackItem(
            id = "tr_clean",
            title = "晴天",
            artist = "周杰伦",
        )

        val previews = computeCleanNamePreviews(listOf(dirty, clean))
        assertEquals(1, previews.size)
        assertEquals("tr_dirty", previews.first().trackId)
        assertEquals("夜曲", previews.first().newTitle)
        assertEquals("周杰伦", previews.first().newArtist)
    }
}
