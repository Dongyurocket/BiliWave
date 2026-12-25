package com.biliwave.android.playback

import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionProgressStoreTest {

    private fun part(id: String, page: Int, durationSec: Long = 1_200L): TrackItem = TrackItem(
        id = id,
        source = "bilibili",
        bvid = "BV1BOOK001",
        cid = 10_000L + page,
        page = page,
        title = "第${page}集",
        artist = "有声书主播",
        album = "三体全集",
        duration = durationSec,
    )

    private fun collectionOf(tracks: List<TrackItem>, key: String = "bvid:BV1BOOK001"): LibraryCollectionItem =
        LibraryCollectionItem(
            key = key,
            kind = LibraryCollectionKind.MULTI_PART,
            bvid = "BV1BOOK001",
            title = "三体全集",
            artist = "有声书主播",
            cover = "",
            tracks = tracks,
            totalCountInLibrary = tracks.size,
            totalDurationSec = tracks.sumOf { it.duration },
            latestAddedAt = 1_000L,
            totalPlayCount = 0L,
        )

    @Test
    fun recordProgressPersistsAcrossReloadAndUpdatesStateFlow() {
        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend)
        val p2 = part("tr_p2", page = 2, durationSec = 1_800L)

        store.recordProgress(
            collectionKey = "bvid:BV1BOOK001",
            track = p2,
            positionMs = 872_000L,
            durationMs = 1_800_000L,
            force = true,
            nowMs = 1_766_450_000_000L,
        )

        val inMemory = store.progressMap.value["bvid:BV1BOOK001"]
        assertNotNull(inMemory)
        assertEquals("tr_p2", inMemory!!.lastTrackId)
        assertEquals(2, inMemory.lastPage)
        assertEquals(872_000L, inMemory.lastPositionMs)
        assertEquals(1_800_000L, inMemory.lastDurationMs)
        assertFalse(inMemory.completed)
        assertEquals(1_766_450_000_000L, inMemory.updatedAtEpochMs)

        // Fresh store instance reloads identical progress from backend JSON
        val reloaded = CollectionProgressStore(backend)
        assertEquals(inMemory, reloaded.getProgress("bvid:BV1BOOK001"))
    }

    @Test
    fun throttlesWritesWithinFiveSecondsUnlessForcedOrTrackChanged() {
        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend)
        val p1 = part("tr_p1", page = 1, durationSec = 600L)
        val p2 = part("tr_p2", page = 2, durationSec = 600L)

        // Initial write succeeds
        store.recordProgress("bvid:BV1BOOK001", p1, 10_000L, 600_000L, force = false, nowMs = 10_000L)
        assertEquals(1, backend.writeCount)
        assertEquals(10_000L, store.getProgress("bvid:BV1BOOK001")?.lastPositionMs)

        // 2 seconds later on same track with force=false -> throttled
        store.recordProgress("bvid:BV1BOOK001", p1, 12_000L, 600_000L, force = false, nowMs = 12_000L)
        assertEquals(1, backend.writeCount)
        assertEquals(10_000L, store.getProgress("bvid:BV1BOOK001")?.lastPositionMs)

        // 3 seconds later with force=true -> immediately persisted (e.g. pause / background)
        store.recordProgress("bvid:BV1BOOK001", p1, 13_000L, 600_000L, force = true, nowMs = 13_000L)
        assertEquals(2, backend.writeCount)
        assertEquals(13_000L, store.getProgress("bvid:BV1BOOK001")?.lastPositionMs)

        // 5 seconds after forced write with force=false -> allowed again
        store.recordProgress("bvid:BV1BOOK001", p1, 18_000L, 600_000L, force = false, nowMs = 18_000L)
        assertEquals(3, backend.writeCount)
        assertEquals(18_000L, store.getProgress("bvid:BV1BOOK001")?.lastPositionMs)

        // Switching to a different track within 1 second bypasses throttle immediately
        store.recordProgress("bvid:BV1BOOK001", p2, 1_000L, 600_000L, force = false, nowMs = 19_000L)
        assertEquals(4, backend.writeCount)
        assertEquals("tr_p2", store.getProgress("bvid:BV1BOOK001")?.lastTrackId)
        assertEquals(1_000L, store.getProgress("bvid:BV1BOOK001")?.lastPositionMs)
    }

    @Test
    fun advanceOnTrackCompletedMovesToNextPartAndMarksFinalPartCompleted() {
        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend)
        val p1 = part("tr_p1", page = 1, durationSec = 300L)
        val p2 = part("tr_p2", page = 2, durationSec = 400L)
        val p3 = part("tr_p3", page = 3, durationSec = 500L)
        val ordered = listOf(p1, p2, p3)

        // Natural completion of P1 -> moves to P2 at 0ms
        store.advanceOnTrackCompleted("bvid:BV1BOOK001", p1, ordered, nowMs = 1_000L)
        val afterP1 = store.getProgress("bvid:BV1BOOK001")!!
        assertEquals("tr_p2", afterP1.lastTrackId)
        assertEquals(2, afterP1.lastPage)
        assertEquals(0L, afterP1.lastPositionMs)
        assertEquals(400_000L, afterP1.lastDurationMs)
        assertFalse(afterP1.completed)

        // Near-end (<= 5000ms remaining) via recordProgress with orderedTracks -> advances P2 to P3 at 0ms
        store.recordProgress(
            collectionKey = "bvid:BV1BOOK001",
            track = p2,
            positionMs = 396_000L,
            durationMs = 400_000L,
            force = false,
            nowMs = 2_000L,
            orderedTracks = ordered,
        )
        val afterP2 = store.getProgress("bvid:BV1BOOK001")!!
        assertEquals("tr_p3", afterP2.lastTrackId)
        assertEquals(3, afterP2.lastPage)
        assertEquals(0L, afterP2.lastPositionMs)
        assertFalse(afterP2.completed)

        // Completing final part P3 -> marks completed = true
        store.advanceOnTrackCompleted("bvid:BV1BOOK001", p3, ordered, nowMs = 3_000L)
        val afterP3 = store.getProgress("bvid:BV1BOOK001")!!
        assertEquals("tr_p3", afterP3.lastTrackId)
        assertEquals(3, afterP3.lastPage)
        assertTrue(afterP3.completed)
    }

    @Test
    fun resolveResumeTargetHandlesActiveCompletedMissingTrackAndPositionClamping() {
        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend)
        val p1 = part("tr_p1", page = 1, durationSec = 600L)
        val p2 = part("tr_p2", page = 2, durationSec = 600L)
        val p3 = part("tr_p3", page = 3, durationSec = 600L)
        val col = collectionOf(listOf(p1, p2, p3))

        // 1. No progress -> (0, 0L)
        assertEquals(0 to 0L, store.resolveResumeTarget(col))

        // 2. Active progress on P2 -> (1, 245_000L)
        store.recordProgress(col.key, p2, 245_000L, 600_000L, force = true, nowMs = 1_000L)
        assertEquals(1 to 245_000L, store.resolveResumeTarget(col))

        // 3. Deleted lastTrackId -> gracefully falls back to (0, 0L)
        val withoutP2 = collectionOf(listOf(p1, p3))
        assertEquals(0 to 0L, store.resolveResumeTarget(withoutP2))

        // 4. Completed collection -> restarts from (0, 0L)
        store.advanceOnTrackCompleted(col.key, p3, col.tracks, nowMs = 2_000L)
        assertEquals(0 to 0L, store.resolveResumeTarget(col))

        // 5. Out-of-range position gets clamped to duration
        store.recordProgress(col.key, p1, 999_999L, 600_000L, force = true, nowMs = 3_000L)
        assertEquals(0 to 600_000L, store.resolveResumeTarget(col))
    }

    @Test
    fun longAudioThresholdAndNearEndHelpersWorkCorrectly() {
        val store = CollectionProgressStore(InMemoryProgressBackend())
        assertFalse(store.shouldTrackLongAudioProgress(0L))
        assertFalse(store.shouldTrackLongAudioProgress(599L))
        assertTrue(store.shouldTrackLongAudioProgress(600L))
        assertTrue(store.shouldTrackLongAudioProgress(3_600L))

        assertFalse(store.isNearTrackEnd(590_000L, 600_000L))
        assertTrue(store.isNearTrackEnd(595_000L, 600_000L))
        assertTrue(store.isNearTrackEnd(599_500L, 600_000L))
        assertFalse(store.isNearTrackEnd(0L, 0L))
    }

    @Test
    fun evictsOldestEntriesBeyond200Limit() {
        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend)

        for (i in 1..205) {
            val key = "bvid:BV1CAP_${i.toString().padStart(3, '0')}"
            val tr = part("tr_$i", page = 1, durationSec = 900L)
            store.recordProgress(
                collectionKey = key,
                track = tr,
                positionMs = i * 1_000L,
                durationMs = 900_000L,
                force = true,
                nowMs = 10_000L + i * 10L,
            )
        }

        assertEquals(CollectionProgressStore.MAX_ENTRIES, store.progressMap.value.size)
        // Oldest 5 entries (1..5) must have been evicted
        for (i in 1..5) {
            val oldKey = "bvid:BV1CAP_${i.toString().padStart(3, '0')}"
            assertNull("Expected $oldKey to be evicted", store.getProgress(oldKey))
        }
        // Newest entries (6..205) must still exist
        assertNotNull(store.getProgress("bvid:BV1CAP_006"))
        assertNotNull(store.getProgress("bvid:BV1CAP_205"))

        // Reloading from backend confirms bounded persistence
        val reloaded = CollectionProgressStore(backend)
        assertEquals(200, reloaded.progressMap.value.size)
        assertNull(reloaded.getProgress("bvid:BV1CAP_001"))
        assertNotNull(reloaded.getProgress("bvid:BV1CAP_205"))
    }

    @Test
    fun clearPruneAndCorruptBackendRecoveryWorkCleanly() {
        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend)
        val p1 = part("tr_1", page = 1)
        val p2 = part("tr_2", page = 1)
        val p3 = part("tr_3", page = 1)

        store.recordProgress("bvid:BV1A", p1, 10_000L, 600_000L, force = true, nowMs = 1_000L)
        store.recordProgress("bvid:BV1B", p2, 20_000L, 600_000L, force = true, nowMs = 2_000L)
        store.recordProgress("bvid:BV1C", p3, 30_000L, 600_000L, force = true, nowMs = 3_000L)

        // clearProgress removes single key
        store.clearProgress("bvid:BV1B")
        assertNull(store.getProgress("bvid:BV1B"))
        assertEquals(setOf("bvid:BV1A", "bvid:BV1C"), store.progressMap.value.keys)

        // pruneRemovedCollections removes stale keys and skips write when already clean
        store.pruneRemovedCollections(setOf("bvid:BV1C"))
        assertEquals(setOf("bvid:BV1C"), store.progressMap.value.keys)
        val writesBeforeNoOp = backend.writeCount
        store.pruneRemovedCollections(setOf("bvid:BV1C", "bvid:BV1EXTRA"))
        assertEquals(writesBeforeNoOp, backend.writeCount)

        // Corrupt JSON recovers cleanly to empty map
        val corruptBackend = InMemoryProgressBackend().apply {
            putString(CollectionProgressStore.KEY_PROGRESS_MAP, "{not valid json!!!")
        }
        val recovered = CollectionProgressStore(corruptBackend)
        assertTrue(recovered.progressMap.value.isEmpty())
    }

    @Test
    fun deferredInitialLoadHydratesBeforeAllFourWriteMethodsWithoutWipingPersistedEntries() {
        // BW-011: persist 10 entries in backend, then create a fresh store with deferInitialLoad = true
        // and immediately invoke write methods before any read/ensureLoaded().
        val backend = InMemoryProgressBackend()
        val seedStore = CollectionProgressStore(backend)
        for (i in 1..10) {
            val tr = part("tr_seed_$i", page = 1, durationSec = 900L)
            seedStore.recordProgress(
                collectionKey = "bvid:BV1SEED_$i",
                track = tr,
                positionMs = i * 10_000L,
                durationMs = 900_000L,
                force = true,
                nowMs = 1_000L + i,
            )
        }
        assertEquals(10, seedStore.progressMap.value.size)

        // 1. Immediate recordProgress preserves all 10 existing entries + writes 11th -> 11 total
        val deferredRecordStore = CollectionProgressStore(backend, deferInitialLoad = true)
        deferredRecordStore.recordProgress(
            collectionKey = "bvid:BV1NEW_11",
            track = part("tr_new_11", page = 1, durationSec = 900L),
            positionMs = 45_000L,
            durationMs = 900_000L,
            force = true,
            nowMs = 2_000L,
        )
        assertEquals(11, deferredRecordStore.progressMap.value.size)
        assertEquals(11, CollectionProgressStore(backend).progressMap.value.size)

        // 2. Immediate advanceOnTrackCompleted preserves all 11 entries
        val deferredAdvanceStore = CollectionProgressStore(backend, deferInitialLoad = true)
        val ep1 = part("tr_adv_1", page = 1, durationSec = 600L)
        val ep2 = part("tr_adv_2", page = 2, durationSec = 600L)
        deferredAdvanceStore.advanceOnTrackCompleted(
            collectionKey = "bvid:BV1ADV_12",
            completedTrack = ep1,
            orderedTracks = listOf(ep1, ep2),
            nowMs = 3_000L,
        )
        assertEquals(12, deferredAdvanceStore.progressMap.value.size)
        assertEquals("tr_adv_2", deferredAdvanceStore.getProgress("bvid:BV1ADV_12")?.lastTrackId)

        // 3. Immediate clearProgress removes ONLY the target key, leaving 11 intact
        val deferredClearStore = CollectionProgressStore(backend, deferInitialLoad = true)
        deferredClearStore.clearProgress("bvid:BV1SEED_1")
        assertEquals(11, deferredClearStore.progressMap.value.size)
        assertNull(deferredClearStore.getProgress("bvid:BV1SEED_1"))
        assertNotNull(deferredClearStore.getProgress("bvid:BV1SEED_2"))

        // 4. Immediate pruneRemovedCollections hydrates persisted entries and keeps valid subset
        val deferredPruneStore = CollectionProgressStore(backend, deferInitialLoad = true)
        deferredPruneStore.pruneRemovedCollections(setOf("bvid:BV1SEED_2", "bvid:BV1NEW_11"))
        assertEquals(setOf("bvid:BV1SEED_2", "bvid:BV1NEW_11"), deferredPruneStore.progressMap.value.keys)
    }
}
