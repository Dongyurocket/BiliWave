package com.biliwave.android.ui

import com.biliwave.android.core.LibraryFilterTab
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.CollectionProgressStore
import com.biliwave.android.playback.InMemoryProgressBackend
import com.biliwave.android.playback.QueueSource
import com.biliwave.android.playback.QueueSourceType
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
}
