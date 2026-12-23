package com.biliwave.android.ui

import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackImportInput
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.PlaybackQueue
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.components.isTrackAlreadyInPlaylist
import com.biliwave.android.ui.components.resolveConfirmedPlaylists
import com.biliwave.android.ui.components.togglePlaylistSelection
import com.biliwave.android.ui.screens.buildResolvedPlaylistMetaMap
import com.biliwave.android.ui.screens.filterPlaylistTracks
import com.biliwave.android.ui.screens.formatPlaylistTotalDuration
import com.biliwave.android.ui.screens.moveListItem
import com.biliwave.android.ui.screens.reconcilePlaylistUiState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class ManagementBatchI4Test {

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

    private fun track(
        id: String,
        title: String = id,
        addedAt: Long = 0L,
        playCount: Long = 0L,
        duration: Long = 0L,
    ) = TrackItem(
        id = id,
        title = title,
        addedAt = addedAt,
        playCount = playCount,
        duration = duration,
    )

    @Test
    fun librarySortOrderSortsFourWaysAndFilterAppliesIt() {
        val tracks = listOf(
            track("a", title = "beta", addedAt = 100L, playCount = 5L, duration = 200L),
            track("b", title = "Alpha", addedAt = 300L, playCount = 5L, duration = 100L),
            track("c", title = "gamma", addedAt = 200L, playCount = 9L, duration = 400L),
            track("d", title = "delta", addedAt = 50L, playCount = 1L, duration = 400L),
        )

        assertEquals(
            listOf("b", "c", "a", "d"),
            BiliWaveViewModel.sortLibraryTracks(tracks, LibrarySortOrder.ADDED_DESC).map { it.id },
        )
        assertEquals(
            listOf("c", "a", "b", "d"),
            BiliWaveViewModel.sortLibraryTracks(tracks, LibrarySortOrder.PLAY_COUNT_DESC).map { it.id },
        )
        assertEquals(
            listOf("b", "a", "d", "c"),
            BiliWaveViewModel.sortLibraryTracks(tracks, LibrarySortOrder.TITLE_ASC).map { it.id },
        )
        assertEquals(
            listOf("c", "d", "a", "b"),
            BiliWaveViewModel.sortLibraryTracks(tracks, LibrarySortOrder.DURATION_DESC).map { it.id },
        )

        val state = BiliWaveUiState(
            tracks = tracks,
            librarySortOrder = LibrarySortOrder.PLAY_COUNT_DESC,
        )
        assertEquals(
            listOf("c", "a", "b", "d"),
            BiliWaveViewModel.filterLibraryTracks(state).map { it.id },
        )
        assertEquals(LibrarySortOrder.ADDED_DESC, LibrarySortOrder.fromName("unknown"))
        assertEquals(LibrarySortOrder.TITLE_ASC, LibrarySortOrder.fromName("TITLE_ASC"))
    }

    @Test
    fun smartExtractMetaMirrorsDesktopRules() {
        val cases = listOf(
            Triple("《晴天》- 周杰伦", "未知歌手", "晴天" to "周杰伦"),
            Triple("【Hi-Res无损】七里香", "周杰伦", "七里香" to "周杰伦"),
            Triple("【歌名｜周杰伦】", "未知歌手", "【歌名｜周杰伦】" to "周杰伦"),
            Triple("【歌名|周杰伦】", "未知歌手", "【歌名|周杰伦】" to "周杰伦"),
            Triple("《稻香》 — 周杰伦", "", "稻香" to "周杰伦"),
            Triple("-·《夜曲》·-", "周杰伦", "夜曲" to "周杰伦"),
            Triple("【无损】A【歌词】B", "歌手", "AB" to "歌手"),
            Triple("【歌名｜无损】", "原唱", "【歌名｜无损】" to "原唱"),
            Triple("【Hi-Res】《七里香》-周杰伦", "", "七里香" to "周杰伦"),
        )
        cases.forEach { (title, artist, expected) ->
            assertEquals(
                "input=($title, $artist)",
                expected,
                BiliWaveViewModel.smartExtractMeta(title, artist),
            )
        }
    }

    @Test
    fun trimRangeValidationFollowsZeroOrHalfSecondMargin() {
        assertTrue(isValidTrimRange(0.0, 0.0))
        assertTrue(isValidTrimRange(10.0, 0.0))
        assertTrue(isValidTrimRange(10.0, 10.51))
        assertTrue(isValidTrimRange(0.0, 0.51))

        assertFalse(isValidTrimRange(10.0, 10.5))
        assertFalse(isValidTrimRange(10.0, 10.2))
        assertFalse(isValidTrimRange(10.0, 10.0))
        assertFalse(isValidTrimRange(-1.0, 0.0))
        assertFalse(isValidTrimRange(Double.NaN, 0.0))
        assertFalse(isValidTrimRange(0.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun batchLibraryAndPlaylistOperationsAddFavoriteRemoveDelete() = runTest {
        val gateway = createGateway(tempFolder.root)
        val imported = gateway.importTracks(
            items = listOf(
                TrackImportInput(
                    source = "bilibili",
                    bvid = "BV1BATCHA",
                    cid = 101L,
                    title = "A",
                    artist = "Artist A",
                    duration = 200L,
                ),
                TrackImportInput(
                    source = "bilibili",
                    bvid = "BV1BATCHB",
                    cid = 102L,
                    title = "B",
                    artist = "Artist B",
                    duration = 220L,
                ),
                TrackImportInput(
                    source = "bilibili",
                    bvid = "BV1BATCHC",
                    cid = 103L,
                    title = "C",
                    artist = "Artist C",
                    duration = 240L,
                ),
            ),
            newPlaylistName = "批量源歌单",
        )
        val ids = imported.map { it.id }
        assertEquals(3, ids.size)
        val sourcePlaylist = gateway.loadLibrary().playlists.first { it.name == "批量源歌单" }
        assertEquals(ids, sourcePlaylist.trackIds)

        // Batch add to an existing playlist, deduplicating repeated track IDs.
        val targetPlaylist = gateway.createPlaylist("批量目标歌单")
        LibraryBatchOps.addTracksToPlaylist(gateway, targetPlaylist.id, listOf(ids[0], ids[1]))
        LibraryBatchOps.addTracksToPlaylist(gateway, targetPlaylist.id, listOf(ids[1], ids[2]))
        assertEquals(
            listOf(ids[0], ids[1], ids[2]),
            gateway.loadLibrary().playlists.first { it.id == targetPlaylist.id }.trackIds,
        )

        // Batch favorite.
        LibraryBatchOps.favoriteTracks(gateway, listOf(ids[0], ids[1]))
        val favoritedIds = gateway.loadLibrary().tracks.filter { it.favorite }.map { it.id }.toSet()
        assertEquals(setOf(ids[0], ids[1]), favoritedIds)

        // Batch remove from playlist + position-preserving undo helper.
        LibraryBatchOps.removeTracksFromPlaylist(
            gateway,
            sourcePlaylist.id,
            listOf(ids[0], ids[2]),
        )
        val afterRemove = gateway.loadLibrary().playlists.first { it.id == sourcePlaylist.id }
        assertEquals(listOf(ids[1]), afterRemove.trackIds)
        val restored = BiliWaveViewModel.restoreTrackIdsAtOriginalPositions(
            currentIds = afterRemove.trackIds,
            removedIds = listOf(ids[0], ids[2]),
            originalIds = ids,
        )
        assertEquals(ids, restored)
        gateway.updatePlaylist(sourcePlaylist.id, trackIds = restored)

        // Batch delete cascades through playlists.
        LibraryBatchOps.deleteTracks(gateway, listOf(ids[1], ids[2]))
        val afterDelete = gateway.loadLibrary()
        assertEquals(listOf(ids[0]), afterDelete.tracks.map { it.id })
        assertEquals(
            listOf(ids[0]),
            afterDelete.playlists.first { it.id == sourcePlaylist.id }.trackIds,
        )
        assertEquals(
            listOf(ids[0]),
            afterDelete.playlists.first { it.id == targetPlaylist.id }.trackIds,
        )
    }

    @Test
    fun playbackQueueMoveItemFollowsCurrentAndKeepsOriginalInSync() {
        val a = track("a")
        val b = track("b")
        val c = track("c")
        val d = track("d")
        val queue = PlaybackQueue().withTracks(listOf(a, b, c, d), startIndex = 2)

        val moved = queue.moveItem(0, 3)
        assertEquals(listOf("b", "c", "d", "a"), moved.items.map { it.id })
        assertEquals("c", moved.currentTrack?.id)
        assertEquals(1, moved.currentIndex)
        assertEquals(moved.items, moved.originalItems)

        val movedAgain = moved.moveItem(3, 1)
        assertEquals(listOf("b", "a", "c", "d"), movedAgain.items.map { it.id })
        assertEquals("c", movedAgain.currentTrack?.id)
        assertEquals(2, movedAgain.currentIndex)

        assertEquals(queue, queue.moveItem(0, 0))
        assertEquals(queue, queue.moveItem(-1, 2))
        assertEquals(queue, queue.moveItem(0, 99))

        // Shuffle mode: moving one row keeps the current track and makes visible order canonical.
        val shuffle = PlaybackQueue().withTracks(
            tracks = listOf(a, b, c, d),
            startIndex = 1,
            playMode = PlayMode.SHUFFLE,
            random = Random(7),
        )
        val shuffleMoved = shuffle.moveItem(2, 0)
        assertEquals(shuffle.currentTrack?.id, shuffleMoved.currentTrack?.id)
        // L-08: shuffle-mode reorders are session-only; canonical originalItems stay untouched.
        assertEquals(listOf("a", "b", "c", "d"), shuffleMoved.originalItems.map { it.id })
        assertEquals(
            listOf("a", "b", "c", "d"),
            shuffleMoved.withPlayMode(PlayMode.LIST_LOOP, Random(7)).items.map { it.id },
        )
    }

    @Test
    fun playbackQueueMoveToPlayNextMaintainsCurrentAndHandlesEdges() {
        val a = track("a")
        val b = track("b")
        val c = track("c")
        val d = track("d")
        val queue = PlaybackQueue().withTracks(listOf(a, b, c, d), startIndex = 1)

        val moved = queue.moveToPlayNext(3)
        assertEquals(listOf("a", "b", "d", "c"), moved.items.map { it.id })
        assertEquals("b", moved.currentTrack?.id)
        assertEquals(1, moved.currentIndex)
        assertEquals(moved.items, moved.originalItems)

        // Already next / current / out of bounds are no-ops.
        assertEquals(queue, queue.moveToPlayNext(2))
        assertEquals(queue, queue.moveToPlayNext(1))
        assertEquals(queue, queue.moveToPlayNext(-1))
        assertEquals(queue, queue.moveToPlayNext(10))

        // Current at last index: moving the first item puts it directly after current.
        val tailCurrent = PlaybackQueue().withTracks(listOf(a, b, c), startIndex = 2)
        val tailMoved = tailCurrent.moveToPlayNext(0)
        assertEquals(listOf("b", "c", "a"), tailMoved.items.map { it.id })
        assertEquals("c", tailMoved.currentTrack?.id)
        assertEquals(1, tailMoved.currentIndex)

        // Shuffle WYSIWYG is preserved when leaving shuffle mode.
        val shuffle = PlaybackQueue().withTracks(
            tracks = listOf(a, b, c, d),
            startIndex = 0,
            playMode = PlayMode.SHUFFLE,
            random = Random(11),
        )
        val targetIndex = shuffle.items.indices.first { it != shuffle.currentIndex && it != shuffle.currentIndex + 1 }
        val shuffleMoved = shuffle.moveToPlayNext(targetIndex)
        assertEquals(shuffle.currentTrack?.id, shuffleMoved.currentTrack?.id)
        // L-08: "play next" in shuffle must preserve the pre-shuffle canonical order.
        assertEquals(listOf("a", "b", "c", "d"), shuffleMoved.originalItems.map { it.id })
        assertEquals(
            listOf("a", "b", "c", "d"),
            shuffleMoved.withPlayMode(PlayMode.LIST_LOOP, Random(11)).items.map { it.id },
        )
    }

    @Test
    fun addToPlaylistDialogDetectsExistingTrackMembership() {
        val playlist = PlaylistItem(
            id = "pl_1",
            name = "通勤听歌",
            trackIds = listOf("t1", "t2"),
        )
        assertTrue(isTrackAlreadyInPlaylist(playlist, "t1"))
        assertTrue(isTrackAlreadyInPlaylist(playlist, "t2"))
        assertFalse(isTrackAlreadyInPlaylist(playlist, "t3"))
        assertFalse(isTrackAlreadyInPlaylist(playlist, null))
    }

    @Test
    fun reconcilePlaylistUiStateClearsDeletedPlaylistAndStaleSelections() {
        val pl1 = PlaylistItem(id = "pl_1", name = "歌单1", trackIds = listOf("t1", "t2"))
        val pl2 = PlaylistItem(id = "pl_2", name = "歌单2", trackIds = listOf("t3"))

        // Deleting the active expanded + multi-select playlist clears both IDs and selections.
        val afterDeleteActive = reconcilePlaylistUiState(
            playlists = listOf(pl2),
            expandedPlaylistId = "pl_1",
            multiSelectPlaylistId = "pl_1",
            selectedTrackIds = setOf("t1", "t2"),
        )
        assertNull(afterDeleteActive.expandedPlaylistId)
        assertNull(afterDeleteActive.multiSelectPlaylistId)
        assertTrue(afterDeleteActive.selectedTrackIds.isEmpty())

        // Keeping the active playlist preserves IDs while pruning tracks removed from it.
        val afterPartialRemove = reconcilePlaylistUiState(
            playlists = listOf(pl1.copy(trackIds = listOf("t2")), pl2),
            expandedPlaylistId = "pl_1",
            multiSelectPlaylistId = "pl_1",
            selectedTrackIds = setOf("t1", "t2"),
        )
        assertEquals("pl_1", afterPartialRemove.expandedPlaylistId)
        assertEquals("pl_1", afterPartialRemove.multiSelectPlaylistId)
        assertEquals(setOf("t2"), afterPartialRemove.selectedTrackIds)
    }

    @Test
    fun addToPlaylistSheetMultiSelectTogglesAndExcludesAlreadyJoined() {
        val pl1 = PlaylistItem(id = "pl_1", name = "通勤", trackIds = listOf("t1"))
        val pl2 = PlaylistItem(id = "pl_2", name = "学习", trackIds = listOf("t2"))
        val pl3 = PlaylistItem(id = "pl_3", name = "深夜", trackIds = emptyList())

        var selected = emptyList<String>()
        // Already joined playlist cannot be toggled on.
        selected = togglePlaylistSelection(selected, "pl_1", alreadyInPlaylist = true)
        assertTrue(selected.isEmpty())

        selected = togglePlaylistSelection(selected, "pl_2", alreadyInPlaylist = false)
        selected = togglePlaylistSelection(selected, "pl_3", alreadyInPlaylist = false)
        assertEquals(listOf("pl_2", "pl_3"), selected)

        val confirmed = resolveConfirmedPlaylists(
            playlists = listOf(pl1, pl2, pl3),
            selectedIds = setOf("pl_1", "pl_2", "pl_3"),
            existingTrackId = "t1",
        )
        assertEquals(listOf("pl_2", "pl_3"), confirmed.map { it.id })

        // Deselecting works cleanly.
        selected = togglePlaylistSelection(selected, "pl_2", alreadyInPlaylist = false)
        assertEquals(listOf("pl_3"), selected)
    }

    @Test
    fun buildResolvedPlaylistMetaMapHandlesCollageCoversAndDuration() {
        val tracks = listOf(
            TrackItem(id = "t1", title = "One", artist = "A", cover = "https://i0.hdslb.com/1.jpg", duration = 120L),
            TrackItem(id = "t2", title = "Two", artist = "B", cover = "https://i0.hdslb.com/2.jpg", duration = 180L),
            TrackItem(id = "t3", title = "Three", artist = "C", cover = "https://i0.hdslb.com/3.jpg", duration = 200L),
            TrackItem(id = "t4", title = "Four", artist = "D", cover = "https://i0.hdslb.com/4.jpg", duration = 100L),
            TrackItem(id = "t5", title = "Same1", artist = "E", cover = "https://i0.hdslb.com/1.jpg", duration = 60L),
            TrackItem(id = "t6", title = "Same2", artist = "E", cover = "https://i0.hdslb.com/1.jpg", duration = 60L),
            TrackItem(id = "t7", title = "Same3", artist = "E", cover = "https://i0.hdslb.com/1.jpg", duration = 60L),
        )
        val trackById = tracks.associateBy { it.id }

        val emptyPl = PlaylistItem(id = "empty", name = "空歌单", trackIds = emptyList())
        val smallPl = PlaylistItem(id = "small", name = "小歌单", trackIds = listOf("t1", "t2", "missing", "t1"))
        val quadPl = PlaylistItem(id = "quad", name = "四宫格", trackIds = listOf("t1", "t2", "t3", "t4"))
        val sameCoverPl = PlaylistItem(id = "same", name = "同封面", trackIds = listOf("t1", "t5", "t6", "t7"))

        val map = buildResolvedPlaylistMetaMap(listOf(emptyPl, smallPl, quadPl, sameCoverPl), trackById)

        assertTrue(map.getValue("empty").collageCovers.isEmpty())
        assertEquals(0L, map.getValue("empty").totalDurationSec)

        assertEquals(listOf("t1", "t2"), map.getValue("small").tracks.map { it.id })
        assertEquals(listOf("https://i0.hdslb.com/1.jpg"), map.getValue("small").collageCovers)
        assertEquals(300L, map.getValue("small").totalDurationSec)

        assertEquals(4, map.getValue("quad").collageCovers.size)
        assertEquals(600L, map.getValue("quad").totalDurationSec)

        // 4 tracks sharing 1 identical cover collapse to a single hero cover rather than 4x duplicate.
        assertEquals(listOf("https://i0.hdslb.com/1.jpg"), map.getValue("same").collageCovers)
    }

    @Test
    fun playlistSearchReorderAndDurationHelpersWorkCorrectly() {
        val t1 = TrackItem(id = "1", title = "晴天", artist = "周杰伦", album = "叶惠美")
        val t2 = TrackItem(id = "2", title = "Night Glow", artist = "Tanya", album = "Honkai")
        val t3 = TrackItem(id = "3", title = "稻香", artist = "周杰伦", album = "魔杰座")
        val list = listOf(t1, t2, t3)

        assertEquals(list, filterPlaylistTracks(list, "  "))
        assertEquals(listOf(t1, t3), filterPlaylistTracks(list, "周杰伦"))
        assertEquals(listOf(t2), filterPlaylistTracks(list, "honkai"))

        assertEquals(listOf(t2, t3, t1), moveListItem(list, 0, 2))
        assertEquals(listOf(t3, t1, t2), moveListItem(list, 2, 0))
        assertEquals(list, moveListItem(list, 1, 1))
        assertEquals(list, moveListItem(list, -1, 1))
        assertEquals(list, moveListItem(list, 0, 9))

        assertEquals("", formatPlaylistTotalDuration(0L))
        assertEquals("45秒", formatPlaylistTotalDuration(45L))
        assertEquals("3分钟", formatPlaylistTotalDuration(180L))
        assertEquals("3分35秒", formatPlaylistTotalDuration(215L))
        assertEquals("1小时", formatPlaylistTotalDuration(3600L))
        assertEquals("1小时30分", formatPlaylistTotalDuration(5400L))
    }
}
