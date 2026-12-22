package com.biliwave.android.ui

import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.playback.PlaybackQueue
import com.biliwave.android.playback.QueueSource
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.components.LyricAutoScrollGuard
import com.biliwave.android.ui.components.NoticeTone
import com.biliwave.android.ui.components.ToastNoticePolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GestureInteractionBatchI3Test {

    private fun createGateway(): BiliWaveCoreGateway {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val base = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        return object : BiliWaveCoreGateway by base {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(
                    trackId = trackId,
                    url = "https://upos-sz-mirrorcos.bilivideo.com/$trackId.m4s",
                    qualityLabel = "192K AAC",
                )

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId = trackId)
        }
    }

    @Test
    fun toastWithActionUsesLongerDurationAndCarriesActionLabel() {
        assertEquals(4_200L, ToastNoticePolicy.durationMs(NoticeTone.INFO, hasAction = true))
        assertEquals(4_200L, ToastNoticePolicy.durationMs(NoticeTone.ERROR, hasAction = true))
        assertEquals(1_600L, ToastNoticePolicy.durationMs(NoticeTone.SUCCESS))

        val notice = ToastNoticePolicy.createReplacement(
            previous = null,
            message = "已移出播放队列：Song",
            tone = NoticeTone.INFO,
            actionLabel = "撤销",
        )
        assertNotNull(notice)
        assertEquals("撤销", notice?.actionLabel)
        assertEquals(
            4_200L,
            ToastNoticePolicy.durationMs(notice!!.tone, hasAction = notice.actionLabel != null),
        )

        val replaced = ToastNoticePolicy.createReplacement(notice, "下一条", NoticeTone.INFO)
        assertNull(replaced?.actionLabel)
        assertEquals(notice.id + 1L, replaced?.id)
    }

    @Test
    fun playbackQueueInsertAtPreservesCurrentTrackAndRestoresSlot() {
        val a = TrackItem(id = "a", title = "A")
        val b = TrackItem(id = "b", title = "B")
        val c = TrackItem(id = "c", title = "C")
        val queue = PlaybackQueue().withTracks(listOf(a, b, c), startIndex = 1)

        val removed = queue.removeAt(0)
        assertEquals(listOf("b", "c"), removed.items.map { it.id })
        assertEquals(0, removed.currentIndex)

        val restored = removed.insertAt(0, a)
        assertEquals(listOf("a", "b", "c"), restored.items.map { it.id })
        assertEquals(1, restored.currentIndex)
        assertEquals("b", restored.currentTrack?.id)

        // Duplicate restore is a no-op; inserting after current keeps the current index.
        assertEquals(restored, restored.insertAt(1, a))
        val tail = restored.insertAt(3, TrackItem(id = "d", title = "D"))
        assertEquals(listOf("a", "b", "c", "d"), tail.items.map { it.id })
        assertEquals(1, tail.currentIndex)

        val emptyRestored = PlaybackQueue().insertAt(5, a)
        assertEquals(listOf("a"), emptyRestored.items.map { it.id })
        assertEquals(0, emptyRestored.currentIndex)
    }

    @Test
    fun playbackControllerQueueRemovalUndoRestoresIndexAndCurrentTrack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = PlaybackController(
            appContext = null,
            gateway = createGateway(),
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
        )
        try {
            val a = TrackItem(id = "a", title = "A")
            val b = TrackItem(id = "b", title = "B")
            val c = TrackItem(id = "c", title = "C")
            controller.playQueue(listOf(a, b, c), startIndex = 1, source = QueueSource.libraryAll())
            advanceUntilIdle()
            assertEquals("b", controller.state.value.currentTrack?.id)

            controller.removeFromQueue(0)
            advanceUntilIdle()
            assertEquals(listOf("b", "c"), controller.state.value.queue.items.map { it.id })
            assertEquals("b", controller.state.value.currentTrack?.id)

            controller.restoreQueueTrackAt(0, a)
            advanceUntilIdle()
            assertEquals(listOf("a", "b", "c"), controller.state.value.queue.items.map { it.id })
            assertEquals(1, controller.state.value.queue.currentIndex)
            assertEquals("b", controller.state.value.currentTrack?.id)
            assertTrue(controller.state.value.isPlaying)

            controller.removeFromQueue(1)
            advanceUntilIdle()
            assertEquals("c", controller.state.value.currentTrack?.id)

            controller.restoreQueueTrackAt(1, b, restoreAsCurrent = true)
            advanceUntilIdle()
            assertEquals(listOf("a", "b", "c"), controller.state.value.queue.items.map { it.id })
            assertEquals(1, controller.state.value.queue.currentIndex)
            assertEquals("b", controller.state.value.currentTrack?.id)
        } finally {
            controller.release()
        }
    }

    @Test
    fun playlistUndoInsertsTrackAtOriginalIndexAndDeduplicates() {
        val ids = listOf("a", "c")
        assertEquals(
            listOf("a", "b", "c"),
            BiliWaveViewModel.insertTrackIdAt(ids, "b", index = 1),
        )
        assertEquals(ids, BiliWaveViewModel.insertTrackIdAt(ids, "a", index = 0))
        assertEquals(
            listOf("a", "c", "b"),
            BiliWaveViewModel.insertTrackIdAt(ids, "b", index = 99),
        )
        assertEquals(
            listOf("b", "a", "c"),
            BiliWaveViewModel.insertTrackIdAt(ids, "b", index = -5),
        )
    }

    @Test
    fun lyricAutoScrollGuardPausesAfterManualScrollAndResets() {
        val guard = LyricAutoScrollGuard(cooldownMs = 4_000L)
        assertTrue(guard.canAutoScroll(1_000L))

        guard.onUserScrollStart(1_000L)
        assertTrue(guard.isCoolingDown)
        assertFalse(guard.canAutoScroll(1_500L))
        assertEquals(3_500L, guard.remainingMs(1_500L))
        assertFalse(guard.tick(4_999L))
        assertTrue(guard.tick(5_000L))
        assertTrue(guard.canAutoScroll(5_000L))
        assertFalse(guard.isCoolingDown)

        // Cooldown is measured from the end of a manual scroll gesture.
        guard.onUserScrollStart(6_000L)
        guard.onUserScrollEnd(7_000L)
        assertFalse(guard.canAutoScroll(10_999L))
        assertTrue(guard.canAutoScroll(11_000L))

        guard.onUserScrollStart(12_000L)
        guard.reset()
        assertFalse(guard.isCoolingDown)
        assertTrue(guard.canAutoScroll(12_000L))
    }
}
