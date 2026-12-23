package com.biliwave.android.ui

import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.LibraryMutationQueue
import com.biliwave.android.core.LibrarySnapshot
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.core.TrackItem
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for BiliWave Android 3.0 shell wiring and playlist mutation operations:
 * - Batch deduplicated playlist track append (`addTracksToPlaylist` / `LibraryMutationQueue`)
 * - Bounds-safe persisted playlist track reordering (`reorderPlaylistTrackIds` / `LibraryBatchOps`)
 * - Active-tab single-tap detail pop vs scroll-to-top decision (`resolveSameTabTapOutcome`)
 * - Bottom chrome multi-select / IME visibility, cold-start skeleton threshold, and undo mapping
 */
class AppShellAndPlaylistOpsTest {

    private class InMemoryPlaylistGateway(
        initialTracks: List<TrackItem>,
        initialPlaylists: List<PlaylistItem>,
    ) : BiliWaveCoreGateway by createBaseGateway() {
        val tracks = initialTracks.toMutableList()
        val playlists = initialPlaylists.toMutableList()
        var updatePlaylistCalls: Int = 0

        override suspend fun loadLibrary(): LibrarySnapshot = LibrarySnapshot(
            tracks = tracks.toList(),
            playlists = playlists.toList(),
            settings = SettingsViewData(),
            cacheStats = CacheStatsData(),
        )

        override suspend fun updatePlaylist(
            playlistId: String,
            name: String?,
            trackIds: List<String>?,
            defaultPlayMode: String?,
            updateDefaultPlayMode: Boolean,
        ): PlaylistItem {
            updatePlaylistCalls++
            val idx = playlists.indexOfFirst { it.id == playlistId }
            require(idx >= 0) { "歌单不存在" }
            val updated = playlists[idx].copy(
                name = name ?: playlists[idx].name,
                trackIds = trackIds ?: playlists[idx].trackIds,
                defaultPlayMode = if (updateDefaultPlayMode) defaultPlayMode else playlists[idx].defaultPlayMode,
            )
            playlists[idx] = updated
            return updated
        }
    }

    private fun track(id: String): TrackItem = TrackItem(
        id = id,
        bvid = "BV1${id.uppercase()}",
        cid = 1L,
        title = "Track $id",
        artist = "UP",
        duration = 180L,
    )

    @Test
    fun batchAddTracksToPlaylistDeduplicatesAndPreservesOrder() = runBlocking {
        val gateway = InMemoryPlaylistGateway(
            initialTracks = listOf(track("t1"), track("t2"), track("t3"), track("t4")),
            initialPlaylists = listOf(
                PlaylistItem(id = "pl1", name = "深夜歌单", trackIds = listOf("t1", "t2")),
            ),
        )
        val queue = LibraryMutationQueue(gateway)

        // Append overlapping, duplicate, and blank track IDs.
        val first = queue.addTracksToPlaylist("pl1", listOf("t2", "t3", "t3", "t4", "t1"))
        assertTrue(first.changed)
        assertEquals(listOf("t1", "t2", "t3", "t4"), first.playlist.trackIds)
        assertEquals(listOf("t1", "t2", "t3", "t4"), gateway.playlists.single().trackIds)
        assertEquals(1, gateway.updatePlaylistCalls)

        // Re-adding already present IDs is a no-op with changed = false (zero redundant disk writes).
        val duplicateOnly = queue.addTracksToPlaylist("pl1", listOf("t1", "t4"))
        assertFalse(duplicateOnly.changed)
        assertEquals(listOf("t1", "t2", "t3", "t4"), duplicateOnly.playlist.trackIds)
        assertEquals(1, gateway.updatePlaylistCalls)
    }

    @Test
    fun concurrentBatchAddTracksToPlaylistNeverDropsItems() = runBlocking {
        val allTracks = (1..12).map { track("t$it") }
        val gateway = InMemoryPlaylistGateway(
            initialTracks = allTracks,
            initialPlaylists = listOf(PlaylistItem(id = "pl1", name = "并发歌单", trackIds = emptyList())),
        )
        val queue = LibraryMutationQueue(gateway)

        coroutineScope {
            listOf(
                listOf("t1", "t2", "t3"),
                listOf("t3", "t4", "t5", "t6"),
                listOf("t7", "t8", "t9"),
                listOf("t9", "t10", "t11", "t12"),
            ).map { batch ->
                async { queue.addTracksToPlaylist("pl1", batch) }
            }.awaitAll()
        }

        val finalIds = gateway.playlists.single().trackIds
        assertEquals(12, finalIds.size)
        assertEquals((1..12).map { "t$it" }.toSet(), finalIds.toSet())
    }

    @Test
    fun playlistTrackIdsAfterBatchAddStripsBlanksAndDuplicates() {
        val next = BiliWaveViewModel.playlistTrackIdsAfterBatchAdd(
            currentIds = listOf("a", "b"),
            addIds = listOf("b", "", "   ", "c", "c", "d"),
        )
        assertEquals(listOf("a", "b", "c", "d"), next)
    }

    @Test
    fun reorderPlaylistTrackIdsPersistsOrderAndGuardsOutOfBounds() = runBlocking {
        // Pure bounds checks
        val initial = listOf("t1", "t2", "t3", "t4")
        assertEquals(listOf("t2", "t3", "t1", "t4"), BiliWaveViewModel.reorderPlaylistTrackIds(initial, 0, 2))
        assertEquals(listOf("t4", "t1", "t2", "t3"), BiliWaveViewModel.reorderPlaylistTrackIds(initial, 3, 0))
        assertEquals(initial, BiliWaveViewModel.reorderPlaylistTrackIds(initial, 1, 1))
        assertEquals(initial, BiliWaveViewModel.reorderPlaylistTrackIds(initial, -1, 2))
        assertEquals(initial, BiliWaveViewModel.reorderPlaylistTrackIds(initial, 0, 4))
        assertEquals(initial, BiliWaveViewModel.reorderPlaylistTrackIds(initial, 99, 0))
        assertEquals(emptyList<String>(), BiliWaveViewModel.reorderPlaylistTrackIds(emptyList(), 0, 0))

        // Gateway persistence via LibraryBatchOps.reorderPlaylistTrack
        val gateway = InMemoryPlaylistGateway(
            initialTracks = initial.map(::track),
            initialPlaylists = listOf(PlaylistItem(id = "pl1", name = "排序歌单", trackIds = initial)),
        )
        val reordered = LibraryBatchOps.reorderPlaylistTrack(gateway, "pl1", fromIndex = 3, toIndex = 1)
        assertEquals(listOf("t1", "t4", "t2", "t3"), reordered.trackIds)
        assertEquals(listOf("t1", "t4", "t2", "t3"), gateway.playlists.single().trackIds)
        assertEquals(1, gateway.updatePlaylistCalls)

        // Out-of-bounds call leaves persisted playlist intact without redundant write
        val unchanged = LibraryBatchOps.reorderPlaylistTrack(gateway, "pl1", fromIndex = -2, toIndex = 10)
        assertEquals(listOf("t1", "t4", "t2", "t3"), unchanged.trackIds)
        assertEquals(1, gateway.updatePlaylistCalls)

        // Serialized persistence through LibraryMutationQueue.updatePlaylistTracks
        val queue = LibraryMutationQueue(gateway)
        val nextIds = BiliWaveViewModel.reorderPlaylistTrackIds(reordered.trackIds, fromIndex = 0, toIndex = 3)
        val mutation = queue.updatePlaylistTracks("pl1", nextIds)
        assertTrue(mutation.changed)
        assertEquals(listOf("t4", "t2", "t3", "t1"), mutation.playlist.trackIds)
        assertEquals(listOf("t4", "t2", "t3", "t1"), gateway.playlists.single().trackIds)
    }

    @Test
    fun sameTabTapPopsLevelTwoDetailBeforeScrollingToTop() {
        // Playlists tab with open detail pops back to overview
        assertEquals(
            SameTabTapOutcome.POP_PLAYLIST_DETAIL,
            resolveSameTabTapOutcome(
                tab = MainTab.PLAYLISTS,
                selectedPlaylistId = "pl_123",
                activeCollectionKey = null,
            ),
        )
        // Playlists tab without open detail scrolls to top even if a stale library key existed
        assertEquals(
            SameTabTapOutcome.SCROLL_TO_TOP,
            resolveSameTabTapOutcome(
                tab = MainTab.PLAYLISTS,
                selectedPlaylistId = null,
                activeCollectionKey = "bvid:BV1TEST",
            ),
        )
        // Library tab with open collection detail pops collection detail
        assertEquals(
            SameTabTapOutcome.POP_COLLECTION_DETAIL,
            resolveSameTabTapOutcome(
                tab = MainTab.LIBRARY,
                selectedPlaylistId = null,
                activeCollectionKey = "bvid:BV1TEST",
            ),
        )
        // Library tab at root level scrolls to top
        assertEquals(
            SameTabTapOutcome.SCROLL_TO_TOP,
            resolveSameTabTapOutcome(
                tab = MainTab.LIBRARY,
                selectedPlaylistId = "pl_123",
                activeCollectionKey = "",
            ),
        )
        // Discover & Settings tabs always scroll to top on active-tab tap
        assertEquals(
            SameTabTapOutcome.SCROLL_TO_TOP,
            resolveSameTabTapOutcome(MainTab.DISCOVER, "pl_123", "bvid:BV1TEST"),
        )
        assertEquals(
            SameTabTapOutcome.SCROLL_TO_TOP,
            resolveSameTabTapOutcome(MainTab.SETTINGS, "pl_123", "bvid:BV1TEST"),
        )
    }

    @Test
    fun bottomChromeVisibilityAndColdStartSkeletonAndUndoMapping() {
        assertTrue(shouldShowBottomShellChrome(imeVisible = false, anyMultiSelectActive = false))
        assertFalse(shouldShowBottomShellChrome(imeVisible = true, anyMultiSelectActive = false))
        assertFalse(shouldShowBottomShellChrome(imeVisible = false, anyMultiSelectActive = true))
        assertFalse(shouldShowBottomShellChrome(imeVisible = true, anyMultiSelectActive = true))

        assertFalse(shouldShowColdStartSkeleton(0L))
        assertFalse(shouldShowColdStartSkeleton(249L))
        assertTrue(shouldShowColdStartSkeleton(250L))
        assertTrue(shouldShowColdStartSkeleton(600L))

        val vmUndo = UndoBannerState(token = 42L, message = "已清空播放队列（8 首）", actionLabel = "撤销")
        val uiUndo = vmUndo.toComponentState()
        assertEquals(42L, uiUndo.id)
        assertEquals("已清空播放队列（8 首）", uiUndo.message)
        assertEquals("撤销", uiUndo.actionLabel)
        assertEquals(UndoBannerState.UNDO_BANNER_WINDOW_MS, uiUndo.durationMs)
    }

    companion object {
        private fun createBaseGateway(): BiliWaveCoreGateway = LocalDemoCoreGateway(
            AndroidKeystoreCredentialStore(
                storage = InMemoryEncryptedStorage(),
                cipher = InMemoryAesGcmCipherBackend(),
            ),
            seedDemoTracksIfEmpty = false,
        )
    }
}
