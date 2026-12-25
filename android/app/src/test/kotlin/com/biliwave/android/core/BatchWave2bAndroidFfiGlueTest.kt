package com.biliwave.android.core

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.biliwave.android.playback.BiliHttpDataSourceFactory
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.playback.StreamResolutionRegistry
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.withLibrarySnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

/**
 * JVM regression suite for Wave 2b Android FFI consumer glue (`BW-002`, `BW-004`, `BW-013`,
 * `BW-016`, `BW-017`, `BW-018`, `BW-019`, `BW-056`).
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class BatchWave2bAndroidFfiGlueTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun demoBase(): LocalDemoCoreGateway = LocalDemoCoreGateway(
        AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        ),
        seedDemoTracksIfEmpty = false,
    )

    private class JvmPlaybackException(
        message: String,
        errorCode: Int,
    ) : PlaybackException(message, null, errorCode, android.os.Bundle.EMPTY, 0L)

    // --- BW-002: Corrupt Library Detection & Unlock Flow ---

    @Test
    fun bw002CorruptLibraryStatePropagatesToUiAndUnlockClearsDegradedFlag() = runTest {
        val dataDir = tempFolder.newFolder("corrupt_data")
        val cacheDir = tempFolder.newFolder("corrupt_cache")
        File(dataDir, "library.json").writeText("{ corrupted json !!!", Charsets.UTF_8)

        val gateway = demoBase().apply {
            initPaths(dataDir.absolutePath, cacheDir.absolutePath)
        }
        val mutations = LibraryMutationQueue(gateway)

        val initial = mutations.reload()
        assertTrue("Corrupt library.json must set degradedFromCorrupt=true", initial.degradedFromCorrupt)
        val backupPath = requireNotNull(initial.corruptBackupPath) { "Backup path must be reported to user" }
        assertTrue(File(backupPath).exists())

        val degradedUi = BiliWaveUiState().withLibrarySnapshot(initial)
        assertTrue(degradedUi.degradedFromCorrupt)
        assertEquals(backupPath, degradedUi.corruptBackupPath)

        val versionBeforeUnlock = mutations.mutationVersion
        val unlocked = mutations.acknowledgeCorruptReset()
        assertFalse("Unlock must clear degradedFromCorrupt", unlocked.degradedFromCorrupt)
        assertTrue(mutations.mutationVersion > versionBeforeUnlock)
        assertTrue("Corrupt backup file must remain preserved on disk", File(backupPath).exists())

        val unlockedUi = degradedUi.withLibrarySnapshot(unlocked)
        assertFalse(unlockedUi.degradedFromCorrupt)
        assertEquals(backupPath, unlockedUi.corruptBackupPath)
    }

    // --- BW-004: Preview / Trial Stream Cache Bypass & User Notice ---

    @Test
    fun bw004RoutingDataSourceBypassesSimpleCacheForTrialPreviewStreams() {
        var cachedCreated = 0
        var directCreated = 0

        fun spyDataSource(): DataSource = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long = 0L
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        var nextIsPreview = true
        var alreadyCachedOnDisk = false
        var resolvePolicyCalls = 0
        val routing = BiliHttpDataSourceFactory.RoutingDataSource(
            localSourceFactory = { spyDataSource() },
            cachedOnlineSourceFactory = { cachedCreated++; spyDataSource() },
            previewOnlineSourceFactory = { spyDataSource() },
            isAutoCacheEnabled = { true },
            onClosedAfterOnlineRead = {},
            directOnlineSourceFactory = { directCreated++; spyDataSource() },
            isKeyCachedOnDisk = { alreadyCachedOnDisk },
            isForceRefreshPending = { false },
            resolveTrackForCachePolicy = { trackId, _ ->
                resolvePolicyCalls++
                ResolvedStream(
                    trackId = trackId,
                    url = "https://cdn.bilivideo.com/audio.m4s",
                    isPreview = nextIsPreview,
                    timelengthMs = if (nextIsPreview) 45_000L else 240_000L,
                )
            },
        )

        // 1. Trial/preview stream -> MUST bypass CacheDataSource and never schedule cache stats check!
        nextIsPreview = true
        val trialDecision = routing.decideRoute(
            scheme = "biliwave",
            isPreviewUri = false,
            trackId = "tr_vip_trial",
            dataSpecKey = "bw_track_tr_vip_trial",
        )
        assertEquals(BiliHttpDataSourceFactory.RoutingDataSource.StreamRoute.DIRECT_ONLINE_NO_CACHE, trialDecision.route)
        assertNull("Trial stream must NOT produce cache key for stats refresh", trialDecision.openedCacheKey)
        routing.sourceForRoute(trialDecision.route)
        assertEquals("Trial stream must open direct upstream without CacheDataSource", 1, directCreated)
        assertEquals("Trial stream must NEVER instantiate CacheDataSource / SimpleCache", 0, cachedCreated)
        assertEquals(1, resolvePolicyCalls)

        // 2. Normal full stream -> routes through CacheDataSource and reports cache key on close.
        nextIsPreview = false
        val fullDecision = routing.decideRoute(
            scheme = "biliwave",
            isPreviewUri = false,
            trackId = "tr_full",
            dataSpecKey = "bw_track_tr_full",
        )
        assertEquals(BiliHttpDataSourceFactory.RoutingDataSource.StreamRoute.CACHED_ONLINE, fullDecision.route)
        assertEquals("bw_track_tr_full", fullDecision.openedCacheKey)
        routing.sourceForRoute(fullDecision.route)
        assertEquals(1, cachedCreated)

        // 3. Already cached offline on disk -> skips network policy check and opens CacheDataSource directly.
        alreadyCachedOnDisk = true
        nextIsPreview = true
        val prevPolicyCalls = resolvePolicyCalls
        val offlineDecision = routing.decideRoute(
            scheme = "biliwave",
            isPreviewUri = false,
            trackId = "tr_offline",
            dataSpecKey = "bw_track_tr_offline",
        )
        assertEquals(BiliHttpDataSourceFactory.RoutingDataSource.StreamRoute.CACHED_ONLINE, offlineDecision.route)
        assertEquals("Offline cached track must not resolve over network", prevPolicyCalls, resolvePolicyCalls)
    }

    @Test
    fun bw004PlaybackControllerEmitsAndPreservesPreviewNoticeAcrossStateReady() = runTest {
        StreamResolutionRegistry.clear()
        val vipTrack = TrackItem(id = "tr_vip_1", bvid = "BV1VIP0001", cid = 11L, title = "大会员专享", artist = "UP", duration = 240L)
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream =
                ResolvedStream(
                    trackId = trackId,
                    url = "https://cdn.example/trial.m4s",
                    qualityLabel = "192K AAC",
                    codecs = "mp4a.40.2",
                    isPreview = true,
                    timelengthMs = 45_000L,
                    expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 1800L,
                )

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }

        lateinit var listener: Player.Listener
        var state = Player.STATE_IDLE
        var playing = false
        val items = mutableListOf<MediaItem>()
        @Suppress("UNCHECKED_CAST")
        val fakePlayer = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "addListener" -> listener = args[0] as Player.Listener
                "removeListener", "release", "setShuffleModeEnabled", "setPlaybackSpeed", "setRepeatMode", "stop", "clearMediaItems" -> Unit
                "getCurrentMediaItem" -> items.firstOrNull()
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "getCurrentMediaItemIndex" -> 0
                "getCurrentPosition", "getBufferedPosition" -> 0L
                "getDuration" -> 45_000L
                "getPlaybackState" -> state
                "isPlaying" -> playing
                "getPlayWhenReady" -> playing
                "setMediaItems" -> {
                    items.clear()
                    items.addAll(args[0] as List<MediaItem>)
                }
                "prepare" -> {
                    state = Player.STATE_READY
                    listener.onPlaybackStateChanged(Player.STATE_READY)
                }
                "play" -> {
                    playing = true
                    listener.onIsPlayingChanged(true)
                }
                "pause" -> playing = false
                else -> error("Unexpected Player method: ${method.name}")
            }
        } as Player

        val controller = PlaybackController(
            appContext = null,
            gateway = gateway,
            dispatcher = StandardTestDispatcher(testScheduler),
            connectServiceOnDemand = false,
            mediaUri = { null },
        )
        try {
            controller.attachPlayer(fakePlayer)
            controller.playQueue(listOf(vipTrack), startIndex = 0)
            runCurrent()

            assertTrue(controller.state.value.isPreviewStream)
            assertFalse(controller.state.value.isErrorNotice)
            assertEquals(PlaybackController.PREVIEW_STREAM_NOTICE, controller.state.value.statusNotice)

            // Subsequent STATE_READY / isPlaying=true events must NOT clear the sticky preview notice.
            listener.onPlaybackStateChanged(Player.STATE_READY)
            listener.onIsPlayingChanged(true)
            runCurrent()
            assertEquals(PlaybackController.PREVIEW_STREAM_NOTICE, controller.state.value.statusNotice)
        } finally {
            controller.release()
            StreamResolutionRegistry.clear()
        }
    }

    // --- BW-013: Dolby E-AC-3 Codec Awareness ---

    @Test
    fun bw013DecoderUnsupportedOnDolbySurfacesCleanErrorWithoutWastingRetries() = runTest {
        StreamResolutionRegistry.clear()
        val dolbyTrack = TrackItem(id = "tr_dolby", bvid = "BV1DOLBY", cid = 22L, title = "杜比全景声", artist = "UP", duration = 200L)
        var resolveCount = 0
        val gateway = object : BiliWaveCoreGateway by demoBase() {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
                resolveCount++
                return ResolvedStream(
                    trackId = trackId,
                    url = "https://cdn.example/dolby.m4s",
                    qualityLabel = "杜比全景声",
                    codecs = "ec-3",
                    expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 1800L,
                )
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument =
                LyricDocument(trackId)
        }

        lateinit var listener: Player.Listener
        val items = mutableListOf<MediaItem>()
        @Suppress("UNCHECKED_CAST")
        val fakePlayer = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "addListener" -> listener = args[0] as Player.Listener
                "removeListener", "release", "setShuffleModeEnabled", "setPlaybackSpeed", "setRepeatMode", "stop", "clearMediaItems", "prepare", "play", "pause" -> Unit
                "getCurrentMediaItem" -> items.firstOrNull()
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "getCurrentMediaItemIndex" -> 0
                "getCurrentPosition", "getBufferedPosition" -> 0L
                "getDuration" -> 200_000L
                "getPlaybackState" -> Player.STATE_BUFFERING
                "isPlaying", "getPlayWhenReady" -> false
                "setMediaItems" -> {
                    items.clear()
                    items.addAll(args[0] as List<MediaItem>)
                }
                else -> error("Unexpected Player method: ${method.name}")
            }
        } as Player

        val controller = PlaybackController(
            appContext = null,
            gateway = gateway,
            dispatcher = StandardTestDispatcher(testScheduler),
            connectServiceOnDemand = false,
            mediaUri = { null },
        )
        try {
            controller.attachPlayer(fakePlayer)
            controller.playQueue(listOf(dolbyTrack), startIndex = 0)
            advanceUntilIdle()
            assertEquals("ec-3", controller.state.value.activeCodecs)
            assertEquals(1, resolveCount)

            val err = JvmPlaybackException(
                "Decoder unsupported: ec-3",
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            )
            assertTrue(PlaybackController.isDecoderUnsupportedError(err))
            assertTrue(PlaybackController.isDolbyEac3Codec("ec-3"))

            listener.onPlayerError(err)
            advanceUntilIdle()

            assertEquals("Decoder unsupported must NOT waste CDN forceRefresh retries", 1, resolveCount)
            assertTrue(controller.state.value.isErrorNotice)
            assertTrue(controller.state.value.statusNotice.orEmpty().contains("杜比"))
            assertTrue(controller.state.value.statusNotice.orEmpty().contains("ec-3"))
        } finally {
            controller.release()
            StreamResolutionRegistry.clear()
        }
    }

    // --- BW-019: Sanitized Backup Import v2 (Merge vs Replace & Report Summary) ---

    @Test
    fun bw019BackupImportMergeVsReplaceAndSummaryFormatting() = runTest {
        val dataDir = tempFolder.newFolder("backup_v2_data")
        val cacheDir = tempFolder.newFolder("backup_v2_cache")
        val gateway = demoBase().apply {
            initPaths(dataDir.absolutePath, cacheDir.absolutePath)
        }
        gateway.importTracks(listOf(TrackImportInput(bvid = "BV1EXIST", cid = 1L, title = "已有歌曲", artist = "UP")))

        val incomingJson = """
            {
              "version": 1,
              "tracks": [
                { "id": "tr_new_bili", "source": "bilibili", "bvid": "BV1NEW", "cid": 2, "title": "新歌", "artist": "UP" },
                { "id": "tr_dead_local", "source": "local", "title": "丢失本地", "artist": "Local", "local_path": "/nonexistent/missing.mp3" }
              ],
              "playlists": [
                { "id": "pl_b1", "name": "备份歌单", "trackIds": ["tr_new_bili", "tr_dead_local"] }
              ],
              "settings": { "playMode": "list_loop" }
            }
        """.trimIndent()

        // 1. Merge mode preserves existing track, imports new track, filters dead local track & cleans playlist ref.
        val merged = gateway.importSanitizedLibraryJson(incomingJson, LibraryImportMode.MERGE)
        assertEquals(2, merged.tracks.size)
        assertTrue(merged.tracks.any { it.bvid == "BV1EXIST" })
        assertTrue(merged.tracks.any { it.bvid == "BV1NEW" })
        assertEquals(listOf("tr_new_bili"), merged.playlists.single { it.id == "pl_b1" }.trackIds)
        assertEquals(1, merged.importReport?.importedTracks)
        assertEquals(1, merged.importReport?.skippedDeadLocalTracks)

        val mergeToast = BiliWaveViewModel.formatBackupImportSummary(
            merged.copy(
                importReport = merged.importReport!!.copy(cleanedOrphanLocalFiles = 2),
            ),
            LibraryImportMode.MERGE,
        )
        assertTrue(mergeToast.contains("已合并导入 1 首新曲目"))
        assertTrue(mergeToast.contains("1 个歌单"))
        assertTrue(mergeToast.contains("已过滤 1 首失效本地曲目"))
        assertTrue(mergeToast.contains("已清理 2 个孤儿本地音频"))

        // 2. Replace mode replaces existing track with incoming sanitized tracks.
        val replaced = gateway.importSanitizedLibraryJson(incomingJson, LibraryImportMode.REPLACE)
        assertEquals(1, replaced.tracks.size)
        assertEquals("BV1NEW", replaced.tracks.single().bvid)
        val replaceToast = BiliWaveViewModel.formatBackupImportSummary(replaced, LibraryImportMode.REPLACE)
        assertTrue(replaceToast.contains("已覆盖恢复曲库（共 1 首）"))
        assertTrue(replaceToast.contains("已过滤 1 首失效本地曲目"))
    }

    // --- BW-056: preferredQn Mapping & pubdate Search Sort ---

    @Test
    fun bw056AudioQualityPreferenceAndPubdateSearchSortAlignWithRustCore() {
        assertEquals(AudioQualityPreference.AUTO, AudioQualityPreference.fromQn(0))
        assertEquals(AudioQualityPreference.AUTO, AudioQualityPreference.fromQn(127))
        assertEquals(AudioQualityPreference.HIGH, AudioQualityPreference.fromQn(80))
        assertEquals(AudioQualityPreference.STANDARD, AudioQualityPreference.fromQn(64))
        assertEquals(AudioQualityPreference.SAVER, AudioQualityPreference.fromQn(32))
        assertEquals(AudioQualityPreference.SAVER, AudioQualityPreference.fromQn(16))

        assertEquals("pubdate", SearchSortOrder.PUBDATE.wireValue)
        assertEquals("最新发布", SearchSortOrder.PUBDATE.labelZh)
        assertTrue(SearchSortOrder.entries.contains(SearchSortOrder.PUBDATE))
    }
}
