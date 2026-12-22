package com.biliwave.android.playback

import com.biliwave.android.core.BiliWaveCoreException
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.TrackItem
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerTest {

    @Test
    fun playbackControllerDoesNotShowFakeHiResOnResolveFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val baseGateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val failingGateway = object : BiliWaveCoreGateway by baseGateway {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
                throw BiliWaveCoreException("上游请求失败：请求错误")
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId = trackId)
        }

        val controller = PlaybackController(
            appContext = null,
            gateway = failingGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
        )
        try {
            val track = TrackItem(
                id = "tr_bili_fail",
                bvid = "BV1xx411c7mD",
                cid = 0L,
                title = "《二次元歌曲合集》",
                artist = "JLRS-LeoFM",
                duration = 2972L,
                quality = null,
            )

            controller.playQueue(listOf(track), startIndex = 0)
            advanceUntilIdle()

            val state = controller.state.value
            assertNotEquals("Must not display fake Hi-Res on resolve failure", "Hi-Res", state.qualityLabel)
            assertEquals("", state.qualityLabel)
            assertFalse("Must not mark playing on resolve failure", state.isPlaying)
            assertFalse("Must clear buffering flag on resolve failure", state.isBuffering)
            assertTrue("Must mark error notice flag", state.isErrorNotice)
            assertEquals("音频流解析失败：上游请求失败：请求错误", state.statusNotice)
            assertFalse(
                "Error message must not expose raw detail= prefix",
                state.statusNotice.orEmpty().contains("detail="),
            )
        } finally {
            controller.release()
        }
    }

    @Test
    fun playbackControllerRecoversFromHttp403WithForceRefreshAndPreservesPosition() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val baseGateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val resolveCalls = mutableListOf<Pair<String, Boolean>>()

        val mockGateway = object : BiliWaveCoreGateway by baseGateway {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
                resolveCalls += (trackId to forceRefresh)
                return ResolvedStream(
                    trackId = trackId,
                    url = if (forceRefresh) {
                        "https://upos-sz-mirrorcos.bilivideo.com/fresh_url.m4s"
                    } else {
                        "https://upos-sz-mirrorcos.bilivideo.com/initial_url.m4s"
                    },
                    qualityLabel = "Hi-Res FLAC",
                    isLocalFile = false,
                    expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 2400L,
                )
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId = trackId)
        }

        val controller = PlaybackController(
            appContext = null,
            gateway = mockGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
        )
        try {
            val longMix = TrackItem(
                id = "tr_long_mix",
                bvid = "BV1longmix49",
                cid = 9999L,
                title = "《二次元歌曲合集》49:32",
                artist = "JLRS-LeoFM",
                duration = 2972L,
            )

            controller.playQueue(listOf(longMix), startIndex = 0)
            advanceUntilIdle()
            assertEquals(1, resolveCalls.size)
            assertFalse(resolveCalls[0].second)

            // Simulate HTTP 403 expiration at 40:50 (2,450,000 ms)
            val resumePosMs = 2_450_000L
            controller.triggerStreamRecoveryForTest("tr_long_mix", httpStatusCode = 403, resumeAbsolutePosMs = resumePosMs)
            advanceUntilIdle()

            assertEquals(2, resolveCalls.size)
            assertTrue("Recovery must pass forceRefresh=true", resolveCalls[1].second)
            assertEquals("Resume position must be preserved", resumePosMs, controller.progressState.value.currentPositionMs)
            assertTrue(controller.state.value.isPlaying)
            assertFalse(controller.state.value.isErrorNotice)

            // Second retry (attempt 2/2) also succeeds
            controller.triggerStreamRecoveryForTest("tr_long_mix", httpStatusCode = 410, resumeAbsolutePosMs = resumePosMs + 5_000L)
            advanceUntilIdle()
            assertEquals(3, resolveCalls.size)
            assertTrue(resolveCalls[2].second)

            // Third consecutive failure exceeds maxRetries (2) and enters clean error state
            controller.triggerStreamRecoveryForTest("tr_long_mix", httpStatusCode = 403, resumeAbsolutePosMs = resumePosMs + 5_000L)
            advanceUntilIdle()
            assertEquals("Must not retry beyond maxRetries=2", 3, resolveCalls.size)
            assertTrue(controller.state.value.isErrorNotice)
            assertFalse(controller.state.value.isPlaying)
        } finally {
            controller.release()
        }
    }

    @Test
    fun queueNavigationSpeedAndSleepTimerUpdateStateCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val baseGateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val stubGateway = object : BiliWaveCoreGateway by baseGateway {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(trackId = trackId, url = "https://upos-sz-mirrorcos.bilivideo.com/$trackId.m4s", qualityLabel = "192K AAC")

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId = trackId)
        }

        val controller = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
        )
        try {
            val q = listOf(
                TrackItem(id = "t1", title = "Track 1", duration = 180L),
                TrackItem(id = "t2", title = "Track 2", duration = 200L),
                TrackItem(id = "t3", title = "Track 3", duration = 220L),
            )
            controller.playQueue(q, startIndex = 0)
            advanceUntilIdle()
            assertEquals("t1", controller.state.value.currentTrack?.id)

            controller.skipNext()
            advanceUntilIdle()
            assertEquals("t2", controller.state.value.currentTrack?.id)

            controller.setPlaybackSpeed(1.5f)
            assertEquals(1.5f, controller.state.value.playbackSpeed, 0.001f)

            controller.setSleepTimer(SleepTimerOption.AFTER_CURRENT_TRACK)
            assertEquals(SleepTimerOption.AFTER_CURRENT_TRACK, controller.state.value.sleepTimer.option)
            assertTrue(controller.state.value.sleepTimer.isActive)

            controller.removeFromQueue(0)
            advanceUntilIdle()
            assertEquals(2, controller.state.value.queue.items.size)
            assertEquals("t2", controller.state.value.currentTrack?.id)
        } finally {
            controller.release()
        }
    }

    @Test
    fun highFrequencyProgressUpdatesDoNotEmitToLowFrequencyPlaybackUiState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val baseGateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val stubGateway = object : BiliWaveCoreGateway by baseGateway {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(trackId = trackId, url = "https://upos-sz-mirrorcos.bilivideo.com/$trackId.m4s", qualityLabel = "Hi-Res FLAC")

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(
                    trackId = trackId,
                    source = "netease",
                    lines = listOf(
                        LyricLineItem(0.0, "Line 0"),
                        LyricLineItem(10.0, "Line 1"),
                        LyricLineItem(25.0, "Line 2"),
                    ),
                )
        }

        val controller = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
        )
        try {
            val track = TrackItem(id = "t_prog", title = "Progress Track", duration = 120L)
            controller.playQueue(listOf(track), startIndex = 0)
            advanceUntilIdle()

            val uiStateEmissions = mutableListOf<PlaybackUiState>()
            val progressEmissions = mutableListOf<PlaybackProgressState>()

            val uiCollectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.state.collect { uiStateEmissions += it }
            }
            val progCollectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.progressState.collect { progressEmissions += it }
            }

            // Clear initial replay emissions
            uiStateEmissions.clear()
            progressEmissions.clear()

            // Simulate 500ms progress ticks + user seek
            controller.publishProgressForTest(positionMs = 5_000L, bufferedPositionMs = 40_000L)
            controller.publishProgressForTest(positionMs = 12_000L, bufferedPositionMs = 60_000L)
            controller.seekTo(26_000L)

            assertEquals(
                "PlaybackUiState must receive ZERO emissions during progress ticks and seeks",
                0,
                uiStateEmissions.size,
            )
            assertEquals(3, progressEmissions.size)
            assertEquals(0, progressEmissions[0].activeLyricIndex)
            assertEquals(40_000L, progressEmissions[0].bufferedPositionMs)
            assertEquals(1, progressEmissions[1].activeLyricIndex)
            assertEquals(26_000L, controller.progressState.value.currentPositionMs)
            assertEquals(2, controller.progressState.value.activeLyricIndex)

            uiCollectJob.cancel()
            progCollectJob.cancel()
        } finally {
            controller.release()
        }
    }
}
