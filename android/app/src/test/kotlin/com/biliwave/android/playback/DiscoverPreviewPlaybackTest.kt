package com.biliwave.android.playback

import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.toPreviewTrackItem
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverPreviewPlaybackTest {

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

    private class RecordingGateway(
        private val delegate: BiliWaveCoreGateway,
    ) : BiliWaveCoreGateway by delegate {
        val previewResolutions = mutableListOf<Triple<String, Long, Boolean>>()
        val previewLyricsCalls = mutableListOf<Triple<String, Long, String>>()
        val patchTrackCalls = mutableListOf<String>()
        var resolveAudioCalls = 0

        override suspend fun resolvePreviewAudioStream(
            bvid: String,
            cid: Long,
            forceRefresh: Boolean,
        ): ResolvedStream {
            previewResolutions += Triple(bvid, cid, forceRefresh)
            return ResolvedStream(
                trackId = "preview_${bvid}_$cid",
                url = "https://upos-sz-mirrorcos.bilivideo.com/preview_${bvid}_$cid.m4s",
                qualityLabel = "192K AAC",
                isLocalFile = false,
                expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 2400L,
            )
        }

        override suspend fun getPreviewLyrics(
            bvid: String,
            cid: Long,
            title: String,
            artist: String,
        ): LyricDocument {
            previewLyricsCalls += Triple(bvid, cid, title)
            return LyricDocument(trackId = "preview_${bvid}_$cid", source = "test")
        }

        override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
            resolveAudioCalls++
            return delegate.resolveAudioStream(trackId, forceRefresh)
        }

        override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem {
            patchTrackCalls += trackId
            return delegate.patchTrack(trackId, patch)
        }
    }

    private class MemoryPlaybackStateStorage : PlaybackStateStorage {
        var latest: PersistedPlaybackSnapshot? = null
        override fun save(snapshot: PersistedPlaybackSnapshot) {
            latest = snapshot
        }

        override fun load(): PersistedPlaybackSnapshot? = latest
    }

    @Test
    fun discoverClickPreviewDoesNotWriteLibraryAndUsesPreviewStreams() = runTest {
        val root = tempFolder.newFolder("preview-click")
        val local = createGateway(root)
        val gateway = RecordingGateway(local)
        val libraryFile = File(root, "data/library.json")
        val libraryBefore = libraryFile.readBytes()
        val controller = PlaybackController(
            appContext = null,
            gateway = gateway,
            dispatcher = StandardTestDispatcher(testScheduler),
            connectServiceOnDemand = false,
        )
        try {
            val items = listOf(
                DiscoverItem(
                    bvid = "BV1PREVIEW0001",
                    cid = 111L,
                    title = "Preview One",
                    artist = "UP1",
                    duration = 200L,
                ),
                DiscoverItem(
                    bvid = "BV1PREVIEW0002",
                    cid = 0L,
                    title = "Preview Two",
                    artist = "UP2",
                    duration = 210L,
                ),
            )
            val previewTracks = items.map { it.toPreviewTrackItem() }
            assertTrue(previewTracks.all { it.isPreview })
            assertEquals("preview_BV1PREVIEW0001_111", previewTracks[0].id)

            controller.playQueue(
                previewTracks,
                startIndex = 1,
                source = QueueSource.discoverPreview("发现 · Hi-Res"),
            )
            advanceUntilIdle()

            assertEquals(QueueSourceType.DISCOVER_PREVIEW, controller.state.value.queue.source.type)
            assertEquals("来自发现 · Hi-Res", controller.state.value.queue.source.displayOrigin())
            assertEquals("preview_BV1PREVIEW0002_0", controller.state.value.currentTrack?.id)
            assertEquals(1, gateway.previewResolutions.size)
            assertEquals("BV1PREVIEW0002", gateway.previewResolutions.first().first)
            assertEquals(0L, gateway.previewResolutions.first().second)
            assertEquals(1, gateway.previewLyricsCalls.size)
            assertEquals("Preview Two", gateway.previewLyricsCalls.first().third)
            assertEquals(0, gateway.resolveAudioCalls)
            assertEquals(0, gateway.patchTrackCalls.size)
            assertTrue(libraryFile.readBytes().contentEquals(libraryBefore))
            assertTrue(local.loadLibrary().tracks.isEmpty())
        } finally {
            controller.release()
        }
    }

    @Test
    fun promotePreviewTrackKeepsQueuePositionAndAvoidsRestart() = runTest {
        val root = tempFolder.newFolder("preview-promote")
        val local = createGateway(root)
        val gateway = RecordingGateway(local)
        val controller = PlaybackController(
            appContext = null,
            gateway = gateway,
            dispatcher = StandardTestDispatcher(testScheduler),
            connectServiceOnDemand = false,
        )
        try {
            val first = TrackItem(
                id = "tr_first",
                bvid = "BV1REAL00001",
                cid = 101L,
                title = "First",
                duration = 180L,
            )
            val preview = DiscoverItem(
                bvid = "BV1PREVIEW0003",
                cid = 333L,
                title = "Preview",
                artist = "UP",
                duration = 200L,
            ).toPreviewTrackItem()
            val last = TrackItem(
                id = "tr_last",
                bvid = "BV1REAL00002",
                cid = 102L,
                title = "Last",
                duration = 220L,
            )
            controller.playQueue(
                listOf(first, preview, last),
                startIndex = 1,
                source = QueueSource.discoverPreview("发现"),
            )
            advanceUntilIdle()
            val resolvesBeforePromote = gateway.previewResolutions.size
            assertFalse(
                "Preview playback must not enter error state: ${controller.state.value.statusNotice}",
                controller.state.value.isErrorNotice,
            )
            assertTrue(
                "Preview playback should be active in simulation mode",
                controller.state.value.isPlaying,
            )

            val promoted = TrackItem(
                id = "tr_promoted",
                bvid = preview.bvid,
                cid = preview.cid,
                title = "Preview",
                artist = "UP",
                duration = 200L,
                favorite = true,
            )
            controller.promotePreviewTrack(preview.id, promoted)
            advanceUntilIdle()

            val queue = controller.state.value.queue
            assertEquals(listOf("tr_first", "tr_promoted", "tr_last"), queue.items.map { it.id })
            assertEquals(listOf("tr_first", "tr_promoted", "tr_last"), queue.originalItems.map { it.id })
            assertEquals(1, queue.currentIndex)
            assertEquals("tr_promoted", controller.state.value.currentTrack?.id)
            assertEquals(true, queue.currentTrack?.favorite)
            assertFalse(queue.items.any { it.isPreview })
            assertEquals(resolvesBeforePromote, gateway.previewResolutions.size)
            assertEquals(0, gateway.resolveAudioCalls)

            controller.togglePlayPause()
            assertFalse(controller.state.value.isPlaying)
            controller.togglePlayPause()
            assertTrue(controller.state.value.isPlaying)
        } finally {
            controller.release()
        }
    }

    @Test
    fun playbackQueuePromoteTrackDeduplicatesExistingRealTrack() {
        val preview = DiscoverItem(
            bvid = "BV1PREVIEW0004",
            cid = 444L,
            title = "Preview",
            artist = "UP",
        ).toPreviewTrackItem()
        val real = TrackItem(
            id = "tr_real",
            bvid = preview.bvid,
            cid = preview.cid,
            title = "Preview",
            artist = "UP",
        )
        val other = TrackItem(id = "tr_other", title = "Other")
        val queue = PlaybackQueue().withTracks(listOf(other, real, preview), startIndex = 2)
        val promoted = queue.promoteTrack(preview.id, real)
        assertEquals(listOf("tr_other", "tr_real"), promoted.items.map { it.id })
        assertEquals(1, promoted.currentIndex)
        assertEquals("tr_real", promoted.currentTrack?.id)
    }

    @Test
    fun previewPersistenceFiltersPreviewAndSkipsAllPreviewOverwrite() = runTest {
        val root = tempFolder.newFolder("preview-persist")
        val local = createGateway(root)
        val gateway = RecordingGateway(local)
        val storage = MemoryPlaybackStateStorage()
        val controller = PlaybackController(
            appContext = null,
            gateway = gateway,
            dispatcher = StandardTestDispatcher(testScheduler),
            connectServiceOnDemand = false,
            stateStorage = storage,
        )
        try {
            val realA = TrackItem(id = "tr_a", bvid = "BV1REALA", cid = 1L, title = "A", duration = 180L)
            val realC = TrackItem(id = "tr_c", bvid = "BV1REALC", cid = 3L, title = "C", duration = 200L)
            val preview = DiscoverItem(
                bvid = "BV1PREVIEW0005",
                cid = 5L,
                title = "Preview",
                artist = "UP",
                duration = 210L,
            ).toPreviewTrackItem()
            controller.playQueue(
                listOf(realA, preview, realC),
                startIndex = 1,
                source = QueueSource.discoverPreview("发现"),
            )
            advanceUntilIdle()

            val mixedSnapshot = storage.latest
            assertNotNull(
                "Mixed queue should persist formal tracks; status=${controller.state.value.statusNotice}",
                mixedSnapshot,
            )
            assertEquals(listOf("tr_a", "tr_c"), mixedSnapshot!!.queueIds)
            assertFalse(mixedSnapshot.queueIds.any { it.startsWith("preview_") })
            assertEquals(1, mixedSnapshot.currentIndex)

            // An all-preview queue must not overwrite the last formal library snapshot.
            controller.playQueue(listOf(preview), startIndex = 0, source = QueueSource.discoverPreview("发现"))
            advanceUntilIdle()
            assertEquals(mixedSnapshot, storage.latest)
        } finally {
            controller.release()
        }
    }
}
