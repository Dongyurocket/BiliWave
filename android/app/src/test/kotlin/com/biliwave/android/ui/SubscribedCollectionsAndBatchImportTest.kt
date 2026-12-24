package com.biliwave.android.ui

import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.FavCategoryFilter
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.FavFolderKind
import com.biliwave.android.core.FavFoldersBundle
import com.biliwave.android.core.FavItemsPage
import com.biliwave.android.core.LibraryMutationQueue
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.ResolveInputOutcome
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.ResolvedSeasonData
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class SubscribedCollectionsAndBatchImportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val wireJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private fun createLocalGateway(name: String): LocalDemoCoreGateway {
        val root = tempFolder.newFolder(name)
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

    @Test
    fun wireJsonDeserializesCoreFavFoldersBundleAndResolveOutcomeDefensively() {
        val rawFavBundle = """
            {
              "folders": [
                {"id": 1001, "title": "我的收藏", "count": 12}
              ],
              "collectedFolders": [
                {"id": 1001, "title": "追更合集", "count": 25, "kind": "season", "upperName": "VV音乐局", "upperMid": 9666167, "cover": "https://i0.hdslb.com/a.jpg"},
                {"id": 2002, "title": "他人收藏夹", "count": 8, "kind": "collected_folder", "upperName": "星夜", "upperMid": 88002},
                {"id": 2099, "title": "已失效", "count": 0, "kind": "season", "invalid": true}
              ]
            }
        """.trimIndent()

        val bundle = wireJson.decodeFromString<FavFoldersBundle>(rawFavBundle)
        assertEquals(1, bundle.folders.size)
        assertEquals(3, bundle.collectedFolders.size)

        val created = bundle.folders.single()
        assertEquals(1001L, created.id)
        assertEquals(1001L, created.mediaId)
        assertEquals(12, created.mediaCount)
        assertEquals(FavFolderKind.CREATED, created.resolvedKind)
        assertFalse(created.isCollected)
        assertEquals("created:1001", created.compositeKey)
        assertEquals("bili_fav_1001", created.collectionId)

        val season = bundle.collectedFolders[0]
        assertEquals(25, season.mediaCount)
        assertEquals(FavFolderKind.SEASON, season.resolvedKind)
        assertTrue(season.isCollected)
        assertEquals("season:1001", season.compositeKey)
        assertEquals("bili_season_1001", season.collectionId)
        assertEquals("VV音乐局", season.upperName)
        assertEquals(9666167L, season.upperMid)
        assertFalse(season.invalid)

        val collectedFolder = bundle.collectedFolders[1]
        assertEquals(FavFolderKind.COLLECTED_FOLDER, collectedFolder.resolvedKind)
        assertTrue(collectedFolder.isCollected)
        assertEquals("collected_folder:2002", collectedFolder.compositeKey)
        assertEquals("bili_fav_2002", collectedFolder.collectionId)

        assertTrue(bundle.collectedFolders[2].invalid)

        // Merged deduplicates by compositeKey without dropping overlapping numeric IDs.
        val merged = bundle.merged()
        assertEquals(4, merged.size)
        assertEquals(listOf("created:1001", "season:1001", "collected_folder:2002", "season:2099"), merged.map { it.compositeKey })

        // Also accepts `mediaCount` JSON key seamlessly
        val mediaCountFolder = wireJson.decodeFromString<FavFolderItem>(
            """{"id": 42, "mediaId": 42, "title": "兼容夹", "mediaCount": 7}""",
        )
        assertEquals(7, mediaCountFolder.mediaCount)

        // Wire JSON for ResolveInputOutcome (including null album & season payload)
        val rawResolve = """
            {
              "title": "晴天",
              "artist": "JLRS-jayfm",
              "cover": "https://i0.hdslb.com/cover.jpg",
              "isMultiPart": false,
              "requestedPage": 2,
              "items": [
                {
                  "source": "bilibili",
                  "bvid": "BV1GJ411x7h7",
                  "cid": 123456,
                  "page": 1,
                  "title": "晴天",
                  "artist": "JLRS-jayfm",
                  "album": null,
                  "cover": "https://i0.hdslb.com/cover.jpg",
                  "duration": 269,
                  "sourceUrl": "https://www.bilibili.com/video/BV1GJ411x7h7"
                }
              ],
              "season": {
                "seasonId": 7788,
                "collectionId": "bili_season_7788",
                "title": "百万录音棚精选",
                "artist": "JLRS-jayfm",
                "cover": "https://i0.hdslb.com/season.jpg",
                "items": [
                  {
                    "bvid": "BV1GJ411x7h7",
                    "cid": 123456,
                    "page": 1,
                    "title": "晴天",
                    "artist": "JLRS-jayfm",
                    "collectionId": "bili_season_7788",
                    "collectionTitle": "百万录音棚精选"
                  }
                ]
              }
            }
        """.trimIndent()
        val outcome = wireJson.decodeFromString<ResolveInputOutcome>(rawResolve)
        assertEquals(2, outcome.requestedPage)
        assertTrue(outcome.hasSeasonOption)
        assertFalse(outcome.isCrossBvidCollection)
        assertFalse(outcome.isBatchInput)
        assertEquals("", outcome.items.single().album)
        assertEquals(7788L, outcome.season?.seasonId)
        assertEquals("bili_season_7788", outcome.season?.items?.single()?.collectionId)
    }

    @Test
    fun favCategoryFilterCompositeSelectionAndPaginationPreventIdCollisions() {
        val createdSameId = FavFolderItem(id = 1001L, title = "我的夹", mediaCount = 5, kind = "created")
        val seasonSameId = FavFolderItem(id = 1001L, title = "追更合集", mediaCount = 8, kind = "season", upperName = "JLRS-jayfm")
        val collectedOther = FavFolderItem(id = 2002L, title = "订阅夹", mediaCount = 4, kind = "collected_folder", upperName = "星夜乐团")
        val all = listOf(createdSameId, seasonSameId, collectedOther)

        assertEquals(3, BiliWaveViewModel.filterFavFolders(all, FavCategoryFilter.ALL).size)
        assertEquals(
            listOf("season:1001", "collected_folder:2002"),
            BiliWaveViewModel.filterFavFolders(all, FavCategoryFilter.COLLECTED).map { it.compositeKey },
        )
        assertEquals(
            listOf("created:1001"),
            BiliWaveViewModel.filterFavFolders(all, FavCategoryFilter.CREATED).map { it.compositeKey },
        )
        // Search matches both title and upperName case-insensitively
        assertEquals(
            listOf("season:1001"),
            BiliWaveViewModel.filterFavFolders(all, FavCategoryFilter.ALL, "jlrs").map { it.compositeKey },
        )

        // Selection by compositeKey picks season:1001 rather than created:1001 even though both share id=1001
        val item1 = DiscoverItem(bvid = "BV1A", cid = 1L, title = "A", artist = "UP")
        val item2 = DiscoverItem(bvid = "BV1B", cid = 2L, title = "B", artist = "UP")
        val state = BiliWaveUiState(
            discoverSubTab = DiscoverSubTab.FAVORITES,
            favFolders = all,
            selectedFavFolderId = 1001L,
            selectedFavFolderKey = "season:1001",
            favItems = listOf(item1),
            favPage = 1,
            isLoadingMoreFav = true,
            hasMoreFav = true,
        )
        assertEquals(seasonSameId, state.selectedFavFolder())
        assertEquals("收藏夹：追更合集", BiliWaveViewModel.resolveDiscoverSourceLabel(state))

        // Pagination guarded by compositeKey ignores stale responses from created:1001
        val ignored = state.appendFavoritePageByKey("created:1001", listOf(item2), page = 2, hasMore = false)
        assertEquals(state, ignored)
        val appended = state.appendFavoritePageByKey("season:1001", listOf(item2), page = 2, hasMore = false)
        assertEquals(2, appended.favItems.size)
        assertEquals(2, appended.favPage)
        assertFalse(appended.hasMoreFav)
        assertFalse(appended.isLoadingMoreFav)
    }

    @Test
    fun selectedFavImportAttachesSeasonCollectionMetadataOnlyForSeasonFolders() {
        val items = listOf(
            DiscoverItem(bvid = "BV1S1", cid = 11L, title = "曲目1", artist = "UP"),
            DiscoverItem(bvid = "BV1S2", cid = 12L, title = "曲目2", artist = "UP"),
        )
        val seasonFolder = FavFolderItem(id = 777L, title = "精选合集", mediaCount = 2, kind = "season")
        val seasonInputs = BiliWaveViewModel.buildSelectedFavImportInputs(seasonFolder, items)
        assertEquals(listOf("bili_season_777", "bili_season_777"), seasonInputs.map { it.collectionId })
        assertEquals(listOf("精选合集", "精选合集"), seasonInputs.map { it.collectionTitle })
        assertEquals(listOf(1, 2), seasonInputs.map { it.page })

        val createdFolder = FavFolderItem(id = 777L, title = "自建夹", mediaCount = 2, kind = "created")
        val createdInputs = BiliWaveViewModel.buildSelectedFavImportInputs(createdFolder, items)
        assertTrue(createdInputs.all { it.collectionId == null && it.collectionTitle == null })
        assertTrue(createdInputs.all { it.page == 1 })

        // Season picks keep their real position inside the collection (e.g. #3 and #7).
        val positioned = BiliWaveViewModel.buildSelectedFavImportInputs(
            seasonFolder,
            items,
            positionInCollection = mapOf("BV1S1_11" to 3, "BV1S2_12" to 7),
        )
        assertEquals(listOf(3, 7), positioned.map { it.page })
    }

    @Test
    fun folderImportInputsOnlyUseOrdinalPagesWhenGroupedAsCollection() {
        val folder = FavFolderItem(id = 5L, title = "夹", mediaCount = 3, kind = "created")
        val items = listOf(
            DiscoverItem(bvid = "BV1P1", cid = 0L, title = "一", artist = "UP"),
            DiscoverItem(bvid = "BV1P2", cid = 0L, title = "二", artist = "UP"),
            DiscoverItem(bvid = "BV1P3", cid = 0L, title = "三", artist = "UP"),
        )
        val grouped = BiliWaveViewModel.buildFolderCollectionImportInputs(folder, items, groupAsCollection = true)
        assertEquals(listOf(1, 2, 3), grouped.map { it.page })
        assertTrue(grouped.all { it.collectionId == "bili_fav_5" && it.collectionTitle == "夹" })

        // Standalone imports must keep page = 1 so cid backfill never grabs P<idx> of a multi-P video.
        val standalone = BiliWaveViewModel.buildFolderCollectionImportInputs(folder, items, groupAsCollection = false)
        assertEquals(listOf(1, 1, 1), standalone.map { it.page })
        assertTrue(standalone.all { it.collectionId == null && it.collectionTitle == null })
    }

    @Test
    fun fullFolderImportFetchesAllPagesAndAbortsCleanlyOnAuthChange() = runTest {
        val gateway = createLocalGateway("full-folder-import")
        val mutations = LibraryMutationQueue(gateway)
        val seasonFolder = gateway.getFavoriteFoldersV2(includeCollected = true)
            .collectedFolders
            .first { it.compositeKey == "season:1001" }

        val success = BiliWaveViewModel.runCurrentFavFolderFullImport(
            gateway = gateway,
            libraryMutations = mutations,
            folder = seasonFolder,
            createSameNamePlaylist = true,
            isAuthValid = { true },
        ).getOrThrow()

        assertFalse(success.abortedForAuth)
        assertEquals(3, success.importedTracks.size)
        assertTrue(success.importedTracks.all { it.collectionId == "bili_season_1001" })
        assertTrue(success.importedTracks.all { it.collectionTitle == seasonFolder.title })
        val snapshot = gateway.loadLibrary()
        assertEquals(3, snapshot.tracks.size)
        assertTrue(snapshot.playlists.any { it.name == seasonFolder.title && it.trackIds.size == 3 })

        // Auth invalidation before commit prevents writing any tracks
        val gateway2 = createLocalGateway("full-folder-auth-abort")
        val mutations2 = LibraryMutationQueue(gateway2)
        val authValid = AtomicBoolean(true)
        val raceGateway = object : BiliWaveCoreGateway by gateway2 {
            override suspend fun getCollectionItemsV2(
                mediaId: Long,
                kind: FavFolderKind,
                upperMid: Long?,
                page: Int,
                fetchAll: Boolean,
            ): FavItemsPage {
                val res = gateway2.getCollectionItemsV2(mediaId, kind, upperMid, page, fetchAll)
                authValid.set(false) // simulate logout during network fetch
                return res
            }
        }
        val aborted = BiliWaveViewModel.runCurrentFavFolderFullImport(
            gateway = raceGateway,
            libraryMutations = mutations2,
            folder = seasonFolder,
            createSameNamePlaylist = false,
            isAuthValid = { authValid.get() },
        ).getOrThrow()

        assertTrue(aborted.abortedForAuth)
        assertTrue(gateway2.loadLibrary().tracks.isEmpty())
    }

    @Test
    fun batchSubscribedImportHandlesPartialFailuresEmptyFoldersPlaylistsAndGrouping() = runTest {
        val base = createLocalGateway("batch-partial")
        val f1 = FavFolderItem(id = 1001L, title = "成功合集", mediaCount = 3, kind = "season")
        val f2 = FavFolderItem(id = 9002L, title = "网络失败合集", mediaCount = 2, kind = "season")
        val f3 = FavFolderItem(id = 9003L, title = "空合集", mediaCount = 1, kind = "collected_folder")
        val f4 = FavFolderItem(id = 2002L, title = "成功订阅夹", mediaCount = 2, kind = "collected_folder")

        val fakeGateway = object : BiliWaveCoreGateway by base {
            val fetchAllFlags = mutableListOf<Pair<String, Boolean>>()
            override suspend fun getCollectionItemsV2(
                mediaId: Long,
                kind: FavFolderKind,
                upperMid: Long?,
                page: Int,
                fetchAll: Boolean,
            ): FavItemsPage {
                fetchAllFlags += "${kind.wireValue}:$mediaId" to fetchAll
                return when (mediaId) {
                    9002L -> throw RuntimeException("upstream 502")
                    9003L -> FavItemsPage(emptyList(), hasMore = false)
                    else -> base.getCollectionItemsV2(mediaId, kind, upperMid, page, fetchAll)
                }
            }
        }

        val mutations = LibraryMutationQueue(fakeGateway)
        var sheetState = BatchSubscribedUiState(
            visible = true,
            selectedKeys = setOf(f1.compositeKey, f2.compositeKey, f3.compositeKey, f4.compositeKey),
            groupAsCollection = true,
            createPlaylist = true,
        )
        var runningObservedWhileBusy = false

        val outcome = BiliWaveViewModel.runBatchSubscribedImport(
            gateway = fakeGateway,
            libraryMutations = mutations,
            targets = listOf(f1, f2, f3, f4),
            groupAsCollection = true,
            createPlaylist = true,
            isAuthValid = { true },
            isCancelRequested = { false },
            onStateUpdate = { transform ->
                sheetState = transform(sheetState)
                if (sheetState.running) {
                    runningObservedWhileBusy = true
                    // Closing sheet while running must be blocked (Decision A-04).
                    val ui = BiliWaveUiState(batchSubscribed = sheetState)
                    assertTrue(BiliWaveViewModel.stateAfterCloseBatchSubscribed(ui).batchSubscribed.visible)
                }
            },
        )

        assertTrue(runningObservedWhileBusy)
        assertFalse(sheetState.running)
        assertFalse(outcome.cancelled)
        assertFalse(outcome.abortedForAuth)
        assertEquals(2, outcome.succeededCollections)
        assertEquals(5, outcome.importedTracksCount)
        assertEquals(listOf("网络失败合集", "空合集"), outcome.skippedOrFailedNames)
        assertEquals(listOf("网络失败合集", "空合集"), sheetState.skippedOrFailedNames)
        assertTrue(fakeGateway.fetchAllFlags.all { it.second })

        val lib = base.loadLibrary()
        assertEquals(5, lib.tracks.size)
        assertEquals(3, lib.tracks.count { it.collectionId == "bili_season_1001" && it.collectionTitle == "成功合集" })
        assertEquals(2, lib.tracks.count { it.collectionId == "bili_fav_2002" && it.collectionTitle == "成功订阅夹" })
        assertEquals(setOf("成功合集", "成功订阅夹"), lib.playlists.map { it.name }.toSet())

        // After completion, closing sheet succeeds cleanly.
        val closed = BiliWaveViewModel.stateAfterCloseBatchSubscribed(BiliWaveUiState(batchSubscribed = sheetState))
        assertFalse(closed.batchSubscribed.visible)
    }

    @Test
    fun batchSubscribedImportHonorsCancelRemainingBetweenCollections() = runTest {
        val base = createLocalGateway("batch-cancel")
        val f1 = FavFolderItem(id = 1001L, title = "第一合集", mediaCount = 3, kind = "season")
        val f2 = FavFolderItem(id = 2002L, title = "第二订阅夹", mediaCount = 2, kind = "collected_folder")
        val cancelFlag = AtomicBoolean(false)
        val fetchedIds = mutableListOf<Long>()

        val fakeGateway = object : BiliWaveCoreGateway by base {
            override suspend fun getCollectionItemsV2(
                mediaId: Long,
                kind: FavFolderKind,
                upperMid: Long?,
                page: Int,
                fetchAll: Boolean,
            ): FavItemsPage {
                fetchedIds += mediaId
                val result = base.getCollectionItemsV2(mediaId, kind, upperMid, page, fetchAll)
                if (mediaId == 1001L) {
                    cancelFlag.set(true) // user taps "取消剩余" while collection 1 is running
                }
                return result
            }
        }

        val mutations = LibraryMutationQueue(fakeGateway)
        var sheetState = BatchSubscribedUiState(visible = true, selectedKeys = setOf(f1.compositeKey, f2.compositeKey))

        val outcome = BiliWaveViewModel.runBatchSubscribedImport(
            gateway = fakeGateway,
            libraryMutations = mutations,
            targets = listOf(f1, f2),
            groupAsCollection = false,
            createPlaylist = false,
            isAuthValid = { true },
            isCancelRequested = { cancelFlag.get() },
            onStateUpdate = { sheetState = it(sheetState) },
        )

        assertTrue(outcome.cancelled)
        assertFalse(outcome.abortedForAuth)
        assertEquals(listOf(1001L), fetchedIds)
        assertEquals(1, outcome.succeededCollections)
        assertEquals(3, outcome.importedTracksCount)
        assertFalse(sheetState.running)
        // groupAsCollection = false -> standalone tracks with null collectionId and page = 1
        assertTrue(base.loadLibrary().tracks.all { it.collectionId == null && it.page == 1 })
    }

    @Test
    fun batchSubscribedImportAbortsImmediatelyOnAuthGenerationMismatch() = runTest {
        val base = createLocalGateway("batch-auth-race")
        val f1 = FavFolderItem(id = 1001L, title = "第一合集", mediaCount = 3, kind = "season")
        val f2 = FavFolderItem(id = 2002L, title = "第二订阅夹", mediaCount = 2, kind = "collected_folder")
        var authGen = 1L
        val capturedGen = authGen
        val fetchedIds = mutableListOf<Long>()

        val fakeGateway = object : BiliWaveCoreGateway by base {
            override suspend fun getCollectionItemsV2(
                mediaId: Long,
                kind: FavFolderKind,
                upperMid: Long?,
                page: Int,
                fetchAll: Boolean,
            ): FavItemsPage {
                fetchedIds += mediaId
                val result = base.getCollectionItemsV2(mediaId, kind, upperMid, page, fetchAll)
                if (mediaId == 2002L) {
                    authGen++ // simulate logout / account switch mid-flight during collection 2
                }
                return result
            }
        }

        val mutations = LibraryMutationQueue(fakeGateway)
        var sheetState = BatchSubscribedUiState(visible = true, selectedKeys = setOf(f1.compositeKey, f2.compositeKey))

        val outcome = BiliWaveViewModel.runBatchSubscribedImport(
            gateway = fakeGateway,
            libraryMutations = mutations,
            targets = listOf(f1, f2),
            groupAsCollection = true,
            createPlaylist = false,
            isAuthValid = { authGen == capturedGen },
            isCancelRequested = { false },
            onStateUpdate = { sheetState = it(sheetState) },
        )

        assertTrue(outcome.abortedForAuth)
        assertEquals(listOf(1001L, 2002L), fetchedIds)
        // Collection 1 committed before logout; Collection 2 must NOT commit after authGeneration changed.
        val lib = base.loadLibrary()
        assertEquals(3, lib.tracks.size)
        assertTrue(lib.tracks.all { it.collectionId == "bili_season_1001" })
    }

    @Test
    fun resolvePreviewSeasonToggleAndResolvedImportInputsCoverAllFourModes() {
        val singleItem = ResolvedBiliCandidate(
            bvid = "BV1SINGLE001",
            cid = 101L,
            page = 1,
            title = "单曲",
            artist = "UP",
            album = "单曲",
        )
        val seasonItems = listOf(
            singleItem.copy(collectionId = "bili_season_55", collectionTitle = "整套合集"),
            ResolvedBiliCandidate(
                bvid = "BV1SINGLE002",
                cid = 102L,
                page = 2,
                title = "合集第二首",
                artist = "UP",
                collectionId = "bili_season_55",
                collectionTitle = "整套合集",
            ),
        )
        val singleWithSeason = ResolveInputOutcome(
            title = "单曲",
            artist = "UP",
            isMultiPart = false,
            requestedPage = 1,
            season = ResolvedSeasonData(
                seasonId = 55L,
                collectionId = "bili_season_55",
                title = "整套合集",
                artist = "UP",
                items = seasonItems,
            ),
            items = listOf(singleItem),
        )

        // Decision A-02: defaults to previewUseSeason = false (single video only)
        val initial = BiliWaveUiState(
            resolveInputOutcome = singleWithSeason,
            previewUseSeason = false,
            resolvedCandidates = singleWithSeason.items,
            resolveSessionId = 1L,
        )
        assertEquals(1, initial.resolvedCandidates.size)

        // Toggle to season preview
        val switchedToSeason = BiliWaveViewModel.stateAfterToggleResolvePreviewSeason(initial)
        assertTrue(switchedToSeason.previewUseSeason)
        assertEquals(2, switchedToSeason.resolvedCandidates.size)
        assertEquals(2L, switchedToSeason.resolveSessionId)

        val seasonImportInputs = BiliWaveViewModel.buildResolvedTrackImportInputs(
            selectedCandidates = switchedToSeason.resolvedCandidates,
            outcome = singleWithSeason,
            previewUseSeason = true,
            customCollectionTitle = "自定义合集名",
        )
        assertEquals(listOf("bili_season_55", "bili_season_55"), seasonImportInputs.map { it.collectionId })
        assertEquals(listOf("自定义合集名", "自定义合集名"), seasonImportInputs.map { it.collectionTitle })

        // Toggle back to single video
        val switchedBack = BiliWaveViewModel.stateAfterToggleResolvePreviewSeason(switchedToSeason)
        assertFalse(switchedBack.previewUseSeason)
        assertEquals(1, switchedBack.resolvedCandidates.size)
        assertEquals(3L, switchedBack.resolveSessionId)

        // Cross-BV collection URL
        val crossBvOutcome = ResolveInputOutcome(
            title = "空间系列",
            artist = "UP",
            isMultiPart = true,
            collectionId = "bili_series_99",
            collectionKind = "series",
            items = listOf(
                ResolvedBiliCandidate(bvid = "BV1A", cid = 1L, page = 1, title = "一", artist = "UP"),
                ResolvedBiliCandidate(bvid = "BV1B", cid = 2L, page = 2, title = "二", artist = "UP"),
            ),
        )
        val crossBvInputs = BiliWaveViewModel.buildResolvedTrackImportInputs(
            selectedCandidates = crossBvOutcome.items,
            outcome = crossBvOutcome,
            previewUseSeason = false,
        )
        assertEquals(listOf("bili_series_99", "bili_series_99"), crossBvInputs.map { it.collectionId })
        assertEquals(listOf("空间系列", "空间系列"), crossBvInputs.map { it.collectionTitle })

        // Multi-line batch: blank collection title -> standalone tracks; provided title -> bili_batch_<ts>
        val batchOutcome = ResolveInputOutcome(
            title = "批量导入（共 2 首曲目）",
            isMultiPart = true,
            collectionKind = "batch",
            items = listOf(
                ResolvedBiliCandidate(bvid = "BV1X", cid = 1L, page = 1, title = "X", artist = "A"),
                ResolvedBiliCandidate(bvid = "BV1Y", cid = 2L, page = 2, title = "Y", artist = "B"),
            ),
        )
        val batchStandalone = BiliWaveViewModel.buildResolvedTrackImportInputs(
            selectedCandidates = batchOutcome.items,
            outcome = batchOutcome,
            previewUseSeason = false,
            customCollectionTitle = "   ",
        )
        assertTrue(batchStandalone.all { it.collectionId == null && it.collectionTitle == null })

        val batchGrouped = BiliWaveViewModel.buildResolvedTrackImportInputs(
            selectedCandidates = batchOutcome.items,
            outcome = batchOutcome,
            previewUseSeason = false,
            customCollectionTitle = "我的批量合集",
            nowEpochMs = 1_766_500_000_000L,
        )
        assertEquals(
            listOf("bili_batch_1766500000000", "bili_batch_1766500000000"),
            batchGrouped.map { it.collectionId },
        )
        assertEquals(listOf("我的批量合集", "我的批量合集"), batchGrouped.map { it.collectionTitle })

        // Same-BV multi-P preserves page numbers and custom album title without forcing collectionId
        val multiPOutcome = ResolveInputOutcome(
            title = "同视频多P",
            isMultiPart = true,
            items = listOf(
                ResolvedBiliCandidate(bvid = "BV1MP", cid = 10L, page = 1, title = "P1", artist = "UP", album = "同视频多P"),
                ResolvedBiliCandidate(bvid = "BV1MP", cid = 20L, page = 3, title = "P3", artist = "UP", album = "同视频多P"),
            ),
        )
        val multiPInputs = BiliWaveViewModel.buildResolvedTrackImportInputs(
            selectedCandidates = multiPOutcome.items,
            outcome = multiPOutcome,
            previewUseSeason = false,
            customAlbumTitle = "重命名专辑",
        )
        assertEquals(listOf(1, 3), multiPInputs.map { it.page })
        assertEquals(listOf("重命名专辑", "重命名专辑"), multiPInputs.map { it.album })
        assertTrue(multiPInputs.all { it.collectionId == null })
    }
}
