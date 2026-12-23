package com.biliwave.android.ui

import com.biliwave.android.core.LibraryFilterTab
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.TrackItem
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
}
