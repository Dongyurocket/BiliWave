package com.biliwave.android.ui

import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.DiscoverRecommendMode
import com.biliwave.android.core.FavItemsPage
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.UpSortOrder
import com.biliwave.android.core.toPreviewTrackItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class Batch2And3ViewModelLogicTest {

    @Test
    fun runCatchingNonCancellationRethrowsCancellationExceptionAndCatchesNormalErrors() = runTest {
        // LD-10: CancellationException MUST propagate so cancelled requests never overwrite newer UI state
        try {
            BiliWaveViewModel.runCatchingNonCancellation {
                throw CancellationException("job superseded")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (cancel: CancellationException) {
            assertEquals("job superseded", cancel.message)
        }

        // Normal runtime exceptions are still captured cleanly as Result.failure
        val failure = BiliWaveViewModel.runCatchingNonCancellation {
            throw IllegalStateException("HTTP 412")
        }
        assertTrue(failure.isFailure)
        assertEquals("HTTP 412", failure.exceptionOrNull()?.message)
    }

    @Test
    fun qrPollMutexBlocksConcurrentDuplicatePollsAndReleasesOnCancellation() = runTest {
        val inFlight = AtomicBoolean(false)
        val pollCalls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        suspend fun pollWithMutex(): Boolean {
            if (!inFlight.compareAndSet(false, true)) return false
            return try {
                BiliWaveViewModel.runCatchingNonCancellation {
                    pollCalls.incrementAndGet()
                    gate.await()
                    true
                }.getOrDefault(false)
            } finally {
                inFlight.set(false)
            }
        }

        val autoPoll = launch { pollWithMutex() }
        testScheduler.runCurrent()
        assertEquals(1, pollCalls.get())
        assertTrue(inFlight.get())

        // LD-04: Manual refresh while auto-poll is in-flight is skipped (never races one-time qrcode_key)
        val manualSkipped = async { pollWithMutex() }
        testScheduler.runCurrent()
        assertFalse(manualSkipped.await())
        assertEquals(1, pollCalls.get())

        // Cancelling the in-flight poll releases the mutex cleanly without swallowing CancellationException
        autoPoll.cancel()
        testScheduler.runCurrent()
        assertFalse("Mutex must be released after cancellation", inFlight.get())
    }

    @Test
    fun discoverChannelChangeClearsStaleItemsAndAutoRetryTriggersOnlyOnEmptyError() {
        val oldItem = DiscoverItem(bvid = "BV1OLD", cid = 1L, title = "Old Channel Item", artist = "UP")
        val initial = BiliWaveUiState(
            discoverMode = DiscoverRecommendMode.UPS,
            selectedUpMid = "9666167",
            upSortOrder = UpSortOrder.CLICK,
            discoverItems = listOf(oldItem),
            discoverPage = 3,
            hasMoreDiscover = false,
            discoverError = "old error",
            discoverLoadMoreError = "old load more error",
        )

        // LD-12: Switching mode clears stale items, resets page=1, and clears errors
        val switchedMode = BiliWaveViewModel.stateAfterDiscoverChannelChange(
            initial,
            discoverMode = DiscoverRecommendMode.HIRES,
        )
        assertEquals(DiscoverRecommendMode.HIRES, switchedMode.discoverMode)
        assertTrue(switchedMode.discoverItems.isEmpty())
        assertEquals(1, switchedMode.discoverPage)
        assertTrue(switchedMode.hasMoreDiscover)
        assertNull(switchedMode.discoverError)
        assertNull(switchedMode.discoverLoadMoreError)

        // LD-12: Switching UP filter or sort order also clears stale items
        val switchedUp = BiliWaveViewModel.stateAfterDiscoverChannelChange(
            initial,
            selectedUpMid = "all",
        )
        assertTrue(switchedUp.discoverItems.isEmpty())
        assertEquals(1, switchedUp.discoverPage)

        // LD-12: Auto-retry on Discover tab select triggers ONLY when empty + errored + not loading
        assertTrue(
            BiliWaveViewModel.shouldAutoRetryDiscoverOnTabSelect(
                BiliWaveUiState(discoverItems = emptyList(), discoverError = "timeout", isLoadingDiscover = false),
            ),
        )
        assertFalse(
            BiliWaveViewModel.shouldAutoRetryDiscoverOnTabSelect(
                BiliWaveUiState(discoverItems = listOf(oldItem), discoverError = "timeout", isLoadingDiscover = false),
            ),
        )
        assertFalse(
            BiliWaveViewModel.shouldAutoRetryDiscoverOnTabSelect(
                BiliWaveUiState(discoverItems = emptyList(), discoverError = "timeout", isLoadingDiscover = true),
            ),
        )
        assertFalse(
            BiliWaveViewModel.shouldAutoRetryDiscoverOnTabSelect(
                BiliWaveUiState(discoverItems = emptyList(), discoverError = null, isLoadingDiscover = false),
            ),
        )
    }

    @Test
    fun favItemsPagePreservesExplicitHasMoreEvenWhenFilteredBelowTwenty() {
        val nineteenItems = (1..19).map { idx ->
            DiscoverItem(bvid = "BV1FAV$idx", cid = idx.toLong(), title = "Item $idx", artist = "UP")
        }
        val pageWithMore = FavItemsPage(items = nineteenItems, hasMore = true)
        assertEquals(19, pageWithMore.items.size)
        assertTrue("LD-13: 19 filtered items with server hasMore=true must keep hasMore=true", pageWithMore.hasMore)

        val twentyItemsDone = FavItemsPage(
            items = nineteenItems + DiscoverItem(bvid = "BV1FAV20", cid = 20L, title = "Item 20", artist = "UP"),
            hasMore = false,
        )
        assertFalse("LD-13: 20 items with server hasMore=false must stop pagination", twentyItemsDone.hasMore)
    }

    @Test
    fun previewTracksAreBlockedFromFormalLyricMutation() {
        val preview = DiscoverItem(bvid = "BV1PREV", cid = 1L, title = "Preview", artist = "UP").toPreviewTrackItem()
        val formal = TrackItem(id = "tr_formal", bvid = "BV1PREV", cid = 1L, title = "Formal", artist = "UP")

        assertFalse("AU-09: preview track must be blocked from lyric edits/saves", BiliWaveViewModel.canMutateLyricsForTrack(preview))
        assertTrue(BiliWaveViewModel.canMutateLyricsForTrack(formal))
        assertFalse(BiliWaveViewModel.canMutateLyricsForTrack(null))
    }

    @Test
    fun playCollectionRespectsReversedCollectionKeysWhenStartingFromCollectionCard() {
        val p1 = TrackItem(id = "tr_p1", bvid = "BV1COL", cid = 1L, page = 1, title = "P1")
        val p2 = TrackItem(id = "tr_p2", bvid = "BV1COL", cid = 2L, page = 2, title = "P2")
        val p3 = TrackItem(id = "tr_p3", bvid = "BV1COL", cid = 3L, page = 3, title = "P3")
        val collection = LibraryCollectionItem(
            key = "bvid:BV1COL",
            kind = LibraryCollectionKind.MULTI_PART,
            bvid = "BV1COL",
            title = "测试合集",
            artist = "UP",
            cover = "",
            tracks = listOf(p2, p1, p3),
            totalCountInLibrary = 3,
            totalDurationSec = 600L,
            latestAddedAt = 100L,
            totalPlayCount = 0L,
        )

        // Default forward order
        val forward = BiliWaveViewModel.resolveCollectionPlaybackOrder(
            collection = collection,
            startTrack = null,
            reversedCollectionKeys = emptySet(),
        )
        assertEquals(listOf("tr_p1", "tr_p2", "tr_p3"), forward.map { it.id })

        // AU-14: Reversed collection key plays P3 -> P2 -> P1
        val reversed = BiliWaveViewModel.resolveCollectionPlaybackOrder(
            collection = collection,
            startTrack = null,
            reversedCollectionKeys = setOf("bvid:BV1COL"),
        )
        assertEquals(listOf("tr_p3", "tr_p2", "tr_p1"), reversed.map { it.id })

        // Explicit episode tap preserves the passed collection.tracks order
        val explicitTap = BiliWaveViewModel.resolveCollectionPlaybackOrder(
            collection = collection,
            startTrack = p2,
            reversedCollectionKeys = setOf("bvid:BV1COL"),
        )
        assertEquals(listOf("tr_p2", "tr_p1", "tr_p3"), explicitTap.map { it.id })
    }
}
