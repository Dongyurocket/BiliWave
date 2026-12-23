package com.biliwave.android.playback

import androidx.media3.common.Player
import com.biliwave.android.core.BiliWaveCoreException
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.LyricDocument
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.TrackPatch
import com.biliwave.android.core.toPreviewTrackItem
import kotlin.random.Random
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.BiliWaveViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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

    private class InMemoryPlaybackStateStorage : PlaybackStateStorage {
        var latest: PersistedPlaybackSnapshot? = null
        override fun save(snapshot: PersistedPlaybackSnapshot) {
            latest = snapshot
        }

        override fun load(): PersistedPlaybackSnapshot? = latest
    }

    @Test
    fun orderOnceStopsAtLastTrackAndPublishesCompletionNotice() = runTest {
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
            )
            controller.playQueue(
                tracks = q,
                startIndex = 0,
                source = QueueSource.playlist("pl_sleep", "睡前助眠"),
                playModeOverride = PlayMode.ORDER_ONCE,
            )
            advanceUntilIdle()
            assertEquals(PlayMode.ORDER_ONCE, controller.state.value.playMode)
            assertEquals("t1", controller.state.value.currentTrack?.id)

            // Advance from 0 -> 1
            controller.skipNext(isAutoAdvance = true)
            advanceUntilIdle()
            assertEquals("t2", controller.state.value.currentTrack?.id)
            assertTrue(controller.state.value.isPlaying)

            // Auto-advance at last track in ORDER_ONCE stops playback instead of wrapping
            controller.skipNext(isAutoAdvance = true)
            advanceUntilIdle()
            assertEquals("t2", controller.state.value.currentTrack?.id)
            assertFalse("ORDER_ONCE must stop at end of queue", controller.state.value.isPlaying)
            assertEquals(PlaybackController.ORDER_ONCE_FINISHED_NOTICE, controller.state.value.statusNotice)
            assertFalse(controller.state.value.isErrorNotice)
        } finally {
            controller.release()
        }
    }

    @Test
    fun coldStartRestoreLoadsPersistedQueuePausedAndRespectsPlaylistDefaultMode() = runTest {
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
                LyricDocument(trackId = trackId)
        }

        val storage = InMemoryPlaybackStateStorage()
        val libraryTracks = listOf(
            TrackItem(id = "t1", title = "One", duration = 180L, quality = "Hi-Res"),
            TrackItem(id = "t2", title = "Two", duration = 200L, quality = "Hi-Res"),
            TrackItem(id = "t3", title = "Three", duration = 220L, quality = "192K"),
        )
        val playlistWithOverride = PlaylistItem(
            id = "pl_night",
            name = "夜听",
            trackIds = listOf("t1", "t2", "t3"),
            defaultPlayMode = "order_once",
        )
        val playlistFollowGlobal = PlaylistItem(
            id = "pl_follow",
            name = "随缘",
            trackIds = listOf("t1", "t2"),
            defaultPlayMode = null,
        )

        // Session 1: play playlist with defaultPlayMode override & persist snapshot
        val session1 = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
            stateStorage = storage,
        )
        try {
            // Follow-global playlist keeps current global mode (LIST_LOOP)
            session1.playQueue(
                tracks = libraryTracks.take(2),
                startIndex = 0,
                source = QueueSource.playlist(playlistFollowGlobal.id, playlistFollowGlobal.name),
                playModeOverride = playlistFollowGlobal.resolvedDefaultPlayMode,
            )
            advanceUntilIdle()
            assertEquals(PlayMode.LIST_LOOP, session1.state.value.playMode)

            // Playlist with explicit defaultPlayMode overrides to ORDER_ONCE
            session1.playQueue(
                tracks = libraryTracks,
                startIndex = 1,
                source = QueueSource.playlist(playlistWithOverride.id, playlistWithOverride.name),
                playModeOverride = playlistWithOverride.resolvedDefaultPlayMode,
                isModeOverride = true,
            )
            advanceUntilIdle()
            assertEquals(PlayMode.ORDER_ONCE, session1.state.value.playMode)
            assertEquals("t2", session1.state.value.currentTrack?.id)
            assertEquals("pl_night", storage.latest?.sourceId)
            assertEquals("歌单：夜听", storage.latest?.sourceLabel)
            assertEquals("playlist", storage.latest?.sourceType)
            assertTrue(storage.latest?.isModeOverride == true)
        } finally {
            session1.release()
        }

        // Session 2: cold start restores queue into PAUSED state, skipping deleted track t1 while keeping t2 active
        val session2 = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
            stateStorage = storage,
        )
        try {
            val remainingTracks = libraryTracks.filterNot { it.id == "t1" }
            val restored = session2.restorePersistedQueueIfEmpty(remainingTracks, fallbackPlayMode = PlayMode.LIST_LOOP)
            advanceUntilIdle()

            assertTrue("Should restore persisted queue on cold start", restored)
            assertFalse("Restored queue MUST start in paused state (no surprise auto-play)", session2.state.value.isPlaying)
            assertEquals(listOf("t2", "t3"), session2.state.value.queue.items.map { it.id })
            assertEquals("t2", session2.state.value.currentTrack?.id)
            assertEquals(0, session2.state.value.queue.currentIndex)
            assertEquals(PlayMode.ORDER_ONCE, session2.state.value.playMode)
            assertEquals("歌单：夜听", session2.state.value.queue.source.label)
            assertEquals("pl_night", session2.state.value.queue.source.id)
            assertTrue(session2.isModeOverride)
            val nextMode = com.biliwave.android.ui.BiliWaveViewModel.resolveEffectiveModeForQueueStart(
                playlistDefaultMode = null,
                globalPlayMode = PlayMode.LIST_LOOP,
                wasOverrideActive = session2.isModeOverride,
            )
            assertEquals(PlayMode.LIST_LOOP, nextMode.playModeOverride)
            assertFalse(nextMode.nextOverrideActive)

            // Second restore call is a no-op because live queue is already non-empty
            assertFalse(session2.restorePersistedQueueIfEmpty(remainingTracks, fallbackPlayMode = PlayMode.LIST_LOOP))

            // Queue mutations: insertNext & appendToQueue & toggle shuffle back to original preserving current track
            val extra = TrackItem(id = "t4", title = "Four", duration = 210L)
            session2.insertNext(extra)
            assertEquals(listOf("t2", "t4", "t3"), session2.state.value.queue.items.map { it.id })

            session2.setPlayMode(PlayMode.SHUFFLE, random = Random(9))
            assertFalse(session2.isModeOverride)
            assertEquals(false, storage.latest?.isModeOverride)
            assertEquals(PlayMode.SHUFFLE, session2.state.value.playMode)
            assertEquals("t2", session2.state.value.currentTrack?.id)

            session2.setPlayMode(PlayMode.LIST_LOOP)
            assertEquals(PlayMode.LIST_LOOP, session2.state.value.playMode)
            assertEquals("t2", session2.state.value.currentTrack?.id)

            // Clearing queue clears persisted snapshot so next cold start stays empty
            session2.clearQueue()
            assertTrue(session2.state.value.queue.isEmpty())
            assertTrue(storage.latest?.queueIds.isNullOrEmpty())
        } finally {
            session2.release()
        }
    }

    @Test
    fun playlistDefaultPlayModeOverrideRevertsToGlobalWhenSwitchingToFollowGlobalOrLibrary() = runTest {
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
                LyricDocument(trackId = trackId)
        }

        val controller = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
        )
        try {
            val globalMode = PlayMode.LIST_LOOP
            var overrideActive = false
            val tracks = listOf(
                TrackItem(id = "t1", title = "One", duration = 180L),
                TrackItem(id = "t2", title = "Two", duration = 200L),
            )
            val sleepPlaylist = PlaylistItem(id = "pl_sleep", name = "助眠", trackIds = listOf("t1", "t2"), defaultPlayMode = "order_once")
            val normalPlaylist = PlaylistItem(id = "pl_normal", name = "常听", trackIds = listOf("t1", "t2"), defaultPlayMode = null)

            controller.setPlayMode(globalMode)
            assertEquals(PlayMode.LIST_LOOP, controller.state.value.playMode)

            // 1. Play playlist with ORDER_ONCE override -> switches to ORDER_ONCE and marks override active
            val step1 = BiliWaveViewModel.resolveEffectiveModeForQueueStart(
                playlistDefaultMode = sleepPlaylist.resolvedDefaultPlayMode,
                globalPlayMode = globalMode,
                wasOverrideActive = overrideActive,
            )
            overrideActive = step1.nextOverrideActive
            assertTrue(overrideActive)
            assertEquals(PlayMode.ORDER_ONCE, step1.playModeOverride)
            controller.playQueue(
                tracks = tracks,
                startIndex = 0,
                source = QueueSource.playlist(sleepPlaylist.id, sleepPlaylist.name),
                playModeOverride = step1.playModeOverride,
            )
            advanceUntilIdle()
            assertEquals(PlayMode.ORDER_ONCE, controller.state.value.playMode)

            // 2. Switch to follow-global playlist -> reverts cleanly to global LIST_LOOP and clears override
            val step2 = BiliWaveViewModel.resolveEffectiveModeForQueueStart(
                playlistDefaultMode = normalPlaylist.resolvedDefaultPlayMode,
                globalPlayMode = globalMode,
                wasOverrideActive = overrideActive,
            )
            overrideActive = step2.nextOverrideActive
            assertFalse(overrideActive)
            assertEquals(PlayMode.LIST_LOOP, step2.playModeOverride)
            controller.playQueue(
                tracks = tracks,
                startIndex = 0,
                source = QueueSource.playlist(normalPlaylist.id, normalPlaylist.name),
                playModeOverride = step2.playModeOverride,
            )
            advanceUntilIdle()
            assertEquals(PlayMode.LIST_LOOP, controller.state.value.playMode)

            // 3. Play override playlist again, then switch to Library -> also reverts cleanly to global LIST_LOOP
            val step3 = BiliWaveViewModel.resolveEffectiveModeForQueueStart(
                playlistDefaultMode = sleepPlaylist.resolvedDefaultPlayMode,
                globalPlayMode = globalMode,
                wasOverrideActive = overrideActive,
            )
            overrideActive = step3.nextOverrideActive
            controller.playQueue(tracks, 0, QueueSource.playlist(sleepPlaylist.id, sleepPlaylist.name), step3.playModeOverride)
            advanceUntilIdle()
            assertEquals(PlayMode.ORDER_ONCE, controller.state.value.playMode)

            val step4 = BiliWaveViewModel.resolveEffectiveModeForQueueStart(
                playlistDefaultMode = null,
                globalPlayMode = globalMode,
                wasOverrideActive = overrideActive,
            )
            overrideActive = step4.nextOverrideActive
            assertFalse(overrideActive)
            assertEquals(PlayMode.LIST_LOOP, step4.playModeOverride)
            controller.playQueue(tracks, 0, QueueSource.libraryAll(), step4.playModeOverride)
            advanceUntilIdle()
            assertEquals(PlayMode.LIST_LOOP, controller.state.value.playMode)
        } finally {
            controller.release()
        }
    }

    @Test
    fun sleepTimerCountdownTicksOnlyEmitSleepTimerStateAndNotPlaybackUiState() = runTest {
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
            val track = TrackItem(id = "t_sleep", title = "Sleep Track", duration = 600L)
            controller.playQueue(listOf(track), startIndex = 0)
            advanceUntilIdle()
            assertTrue(controller.state.value.isPlaying)

            val uiStateEmissions = mutableListOf<PlaybackUiState>()
            val timerEmissions = mutableListOf<SleepTimerState>()

            val uiCollectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.state.collect { uiStateEmissions += it }
            }
            val timerCollectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.sleepTimerState.collect { timerEmissions += it }
            }

            // Clear initial replay emissions
            uiStateEmissions.clear()
            timerEmissions.clear()

            // Start 15-minute countdown: emits once on both state & sleepTimerState
            controller.setSleepTimer(SleepTimerOption.MIN_15)
            assertEquals(1, uiStateEmissions.size)
            assertEquals(SleepTimerState(SleepTimerOption.MIN_15, 900), controller.state.value.sleepTimer)
            assertEquals(SleepTimerState(SleepTimerOption.MIN_15, 900), controller.sleepTimerState.value)

            uiStateEmissions.clear()
            timerEmissions.clear()

            // Advance 5 seconds: ONLY sleepTimerState updates per second, PlaybackUiState receives ZERO emissions
            advanceTimeBy(5_100L)
            runCurrent()
            assertEquals(
                "PlaybackUiState must receive ZERO emissions during per-second sleep timer ticks",
                0,
                uiStateEmissions.size,
            )
            assertEquals(listOf(899, 898, 897, 896, 895), timerEmissions.map { it.remainingSec })
            assertEquals(SleepTimerState(SleepTimerOption.MIN_15, 895), controller.sleepTimerState.value)

            // Advance remaining 895 seconds to trigger auto-pause transition
            advanceTimeBy(895_000L)
            runCurrent()
            assertEquals(
                "PlaybackUiState should emit exactly once on countdown expiry auto-pause",
                1,
                uiStateEmissions.size,
            )
            assertFalse(controller.state.value.isPlaying)
            assertEquals(SleepTimerState(SleepTimerOption.OFF, 0), controller.state.value.sleepTimer)
            assertEquals(SleepTimerState(SleepTimerOption.OFF, 0), controller.sleepTimerState.value)
            assertEquals("定时关闭已触发，已暂停播放", controller.state.value.statusNotice)

            uiCollectJob.cancel()
            timerCollectJob.cancel()
        } finally {
            controller.release()
        }
    }

    @Test
    fun sleepTimerAfterCurrentTrackPreservesNoticeAndSkipsNextTrackPlayCount() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val baseGateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val playCountPatchedIds = mutableListOf<String>()
        val stubGateway = object : BiliWaveCoreGateway by baseGateway {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(trackId = trackId, url = "https://upos-sz-mirrorcos.bilivideo.com/$trackId.m4s", qualityLabel = "192K AAC")

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId = trackId)

            override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem {
                if (patch.incrementPlayCount) playCountPatchedIds += trackId
                return TrackItem(id = trackId, title = trackId, playCount = 1L)
            }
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
                TrackItem(id = "t3", title = "Track 3", duration = 210L),
            )
            controller.playQueue(q, startIndex = 0)
            advanceUntilIdle()

            // Normal auto-transition increments t2 playCount
            controller.handleMediaItemTransition("t2", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            advanceUntilIdle()
            assertEquals(listOf("t2"), playCountPatchedIds)

            // Now arm AFTER_CURRENT_TRACK sleep timer and auto-transition to t3
            controller.setSleepTimer(SleepTimerOption.AFTER_CURRENT_TRACK)
            controller.handleMediaItemTransition("t3", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            advanceUntilIdle()

            // AU-01: Must stay paused, keep sleep-timer notice intact, and NOT increment t3's playCount!
            assertFalse(controller.state.value.isPlaying)
            assertEquals(PlaybackController.SLEEP_TIMER_AFTER_TRACK_NOTICE, controller.state.value.statusNotice)
            assertEquals(SleepTimerOption.OFF, controller.sleepTimerState.value.option)
            assertEquals(
                "AU-01: Next track must NOT receive playCount++ when stopped by sleep timer",
                listOf("t2"),
                playCountPatchedIds,
            )
        } finally {
            controller.release()
        }
    }

    @Test
    fun shufflePersistedSnapshotPreservesOriginalOrderAndEmitsPlayCountIncrementEvent() = runTest {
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

            override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem =
                TrackItem(id = trackId, title = "Track $trackId", playCount = if (patch.incrementPlayCount) 7L else 0L)
        }

        val storage = InMemoryPlaybackStateStorage()
        val tracks = (1..5).map { idx -> TrackItem(id = "t$idx", title = "Track $idx", duration = 180L) }
        val emittedPlayCounts = mutableListOf<TrackItem>()

        val session1 = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
            stateStorage = storage,
        )
        try {
            val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                session1.playCountIncremented.collect { emittedPlayCounts += it }
            }
            session1.playQueue(tracks, startIndex = 0, playModeOverride = PlayMode.LIST_LOOP)
            advanceUntilIdle()
            session1.handleMediaItemTransition("t2", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            advanceUntilIdle()

            // AU-07(a): playCountIncremented emits updated TrackItem for ViewModel in-memory sync
            assertEquals(1, emittedPlayCounts.size)
            assertEquals("t2", emittedPlayCounts.single().id)
            assertEquals(7L, emittedPlayCounts.single().playCount)

            // Switch to SHUFFLE: snapshot persists BOTH shuffled queueIds and canonical originalQueueIds
            session1.setPlayMode(PlayMode.SHUFFLE, random = Random(42))
            val snap = storage.latest!!
            assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), snap.originalQueueIds)
            assertEquals(PlayMode.SHUFFLE.wireValue, snap.playModeWire)
            collectJob.cancel()
        } finally {
            session1.release()
        }

        // AU-07(b): Restoring in a fresh session keeps originalItems so leaving SHUFFLE restores canonical order
        val session2 = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
            stateStorage = storage,
        )
        try {
            assertTrue(session2.restorePersistedQueueIfEmpty(tracks))
            assertEquals(PlayMode.SHUFFLE, session2.state.value.playMode)
            assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), session2.state.value.queue.originalItems.map { it.id })

            session2.setPlayMode(PlayMode.LIST_LOOP)
            assertEquals(
                "Leaving SHUFFLE after restore must recover original canonical order",
                listOf("t1", "t2", "t3", "t4", "t5"),
                session2.state.value.queue.items.map { it.id },
            )
        } finally {
            session2.release()
        }
    }

    @Test
    fun adjustLyricOffsetRoundsWithoutFloatingPointTruncationAndLiveTrimSyncsProgress() = runTest {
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
            val track = TrackItem(id = "t_trim", title = "Trim Song", duration = 200L)
            controller.playQueue(listOf(track), startIndex = 0)
            advanceUntilIdle()

            // AU-22: 0.1 + 0.1 + 0.1 must round cleanly to 0.3 (not truncate to 0.1 or 0.2)
            controller.adjustLyricOffset(0.1)
            assertEquals(0.1, controller.state.value.lyricOffsetSec, 0.0001)
            controller.adjustLyricOffset(0.1)
            assertEquals(0.2, controller.state.value.lyricOffsetSec, 0.0001)
            controller.adjustLyricOffset(0.1)
            assertEquals(0.3, controller.state.value.lyricOffsetSec, 0.0001)
            controller.adjustLyricOffset(-0.3)
            assertEquals(0.0, controller.state.value.lyricOffsetSec, 0.0001)

            // AU-04: Updating trimStart/trimEnd live-clamps progressState immediately
            controller.publishProgressForTest(positionMs = 5_000L, durationMs = 200_000L)
            controller.onTrackUpdated(track.copy(trimStart = 15.0, trimEnd = 120.0))
            assertEquals(15_000L, controller.progressState.value.trimStartMs)
            assertEquals(120_000L, controller.progressState.value.durationMs)
            assertEquals(15_000L, controller.progressState.value.currentPositionMs)
        } finally {
            controller.release()
        }
    }

    @Test
    fun promotedPreviewRecoveryRefreshesBothCanonicalAndLegacyPreviewStreamRegistryKeys() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val baseGateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val stubGateway = object : BiliWaveCoreGateway by baseGateway {
            override suspend fun resolvePreviewAudioStream(bvid: String, cid: Long, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(trackId = "preview_${bvid}_$cid", url = "https://cdn.bilivideo.com/preview.m4s", qualityLabel = "192K")

            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(
                    trackId = trackId,
                    url = "https://cdn.bilivideo.com/fresh_$trackId.m4s",
                    backupUrls = listOf("https://backup.bilivideo.com/fresh_$trackId.m4s"),
                    qualityLabel = "Hi-Res FLAC",
                    expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 2400L,
                )

            override suspend fun getPreviewLyrics(bvid: String, cid: Long, title: String, artist: String): LyricDocument =
                LyricDocument(trackId = "preview_${bvid}_$cid")

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId = trackId)
        }

        StreamResolutionRegistry.clear()
        val controller = PlaybackController(
            appContext = null,
            gateway = stubGateway,
            dispatcher = dispatcher,
            connectServiceOnDemand = false,
        )
        try {
            val preview = DiscoverItem(bvid = "BV1PROMO", cid = 55L, title = "Promo", artist = "UP").toPreviewTrackItem()
            controller.playQueue(listOf(preview), startIndex = 0)
            advanceUntilIdle()

            val canonical = TrackItem(id = "tr_promo_real", bvid = "BV1PROMO", cid = 55L, title = "Promo", artist = "UP", duration = 200L)
            controller.promotePreviewTrack(preview.id, canonical)

            // AU-05: Trigger HTTP 403 recovery on promoted track -> refreshes BOTH canonical & legacy preview registry keys
            controller.triggerStreamRecoveryForTest(canonical.id, httpStatusCode = 403, resumeAbsolutePosMs = 30_000L)
            advanceUntilIdle()

            assertEquals("https://cdn.bilivideo.com/fresh_tr_promo_real.m4s", StreamResolutionRegistry.getValid(canonical.id)?.url)
            assertEquals("https://cdn.bilivideo.com/fresh_tr_promo_real.m4s", StreamResolutionRegistry.getValid(preview.id)?.url)
            assertEquals(listOf("https://backup.bilivideo.com/fresh_tr_promo_real.m4s"), StreamResolutionRegistry.getBackupUrls(canonical.id))
        } finally {
            StreamResolutionRegistry.clear()
            controller.release()
        }
    }
}
