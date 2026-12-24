package com.biliwave.android.core

import com.biliwave.android.playback.BiliHeaderConstants
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalDemoCoreGatewayTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createGateway(seed: Boolean = false): LocalDemoCoreGateway {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val dataDir = tempFolder.newFolder("data")
        val cacheDir = tempFolder.newFolder("cache")
        return LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = seed).apply {
            initPaths(dataDir.absolutePath, cacheDir.absolutePath)
        }
    }

    @Test
    fun importedLocalPathsAreRemovedAndCustomCollectionRenamesPersist() = runTest {
        val gateway = createGateway()
        val document = LibraryDocumentV1(
            tracks = listOf(TrackItem(id = "local", collectionTitle = "原名", localPath = "private.mp3")),
        )
        val imported = gateway.importSanitizedLibraryJson(LibrarySanitizer.exportSanitized(document))
        assertNull(imported.tracks.single().localPath)
        gateway.patchTrack("local", TrackPatch(collectionTitle = "新名", album = "新名"))
        assertEquals("新名", gateway.loadLibrary().tracks.single().collectionTitle)
    }

    @Test
    fun fullTrackPlaylistSettingsAndSanitizedPersistenceFlow() = runTest {
        val gateway = createGateway(seed = false)

        // Import & dedup by (bvid, cid)
        val firstImport = gateway.importTracks(
            listOf(
                TrackImportInput(
                    bvid = "BV1GJ411x7h7",
                    cid = 555L,
                    title = "【Hi-Res无损】测试歌曲",
                    artist = "VV音乐局",
                    duration = 210L,
                    sourceUrl = "https://www.bilibili.com/video/BV1GJ411x7h7",
                ),
            ),
            newPlaylistName = "我的歌单",
        )
        assertEquals(1, firstImport.size)
        val trackId = firstImport.first().id

        val secondImport = gateway.importTracks(
            listOf(
                TrackImportInput(
                    bvid = "BV1GJ411x7h7",
                    cid = 555L,
                    title = "Duplicate",
                    artist = "VV音乐局",
                ),
            ),
        )
        assertEquals(trackId, secondImport.first().id)

        // Clean track names removes 【Hi-Res无损】
        val cleaned = gateway.cleanTrackNames()
        assertEquals(1, cleaned)
        assertEquals("测试歌曲", gateway.loadLibrary().tracks.first().title)

        // Cookie login stores secret securely & attaches Cookie + Referer headers to audio stream
        val settingsAfterLogin = gateway.loginWithCookie(
            sessdata = "placeholder-sessdata-abc",
            biliJct = "placeholder-jct-xyz",
            dedeUserId = "424242",
        )
        assertTrue(settingsAfterLogin.hasCookie)

        val stream = gateway.resolveAudioStream(trackId)
        assertEquals(BiliHeaderConstants.DEFAULT_REFERER, stream.headers[BiliHeaderConstants.HEADER_REFERER])
        assertEquals(BiliHeaderConstants.DEFAULT_ORIGIN, stream.headers[BiliHeaderConstants.HEADER_ORIGIN])
        assertTrue(stream.headers[BiliHeaderConstants.HEADER_COOKIE]?.contains("SESSDATA=placeholder-sessdata-abc") == true)

        // Exported library.json MUST NOT leak cookies
        val exported = gateway.exportSanitizedLibraryJson()
        assertFalse(exported.contains("placeholder-sessdata-abc"))
        assertFalse(exported.contains("placeholder-jct-xyz"))
        assertFalse(exported.contains("424242"))

        // Bilingual lyrics save & parse
        val lyrics = gateway.saveLyrics(
            trackId,
            "[00:01.50]第一句歌词\n[00:01.50]First lyric line\n[00:05.00]第二句歌词",
            offsetSec = 0.5,
        )
        assertEquals(2, lyrics.lines.size)
        assertEquals("First lyric line", lyrics.lines.first().trans)
        assertEquals(0.5, lyrics.offsetSec, 0.001)

        // Delete track cascades from playlists
        gateway.deleteTrack(trackId)
        val afterDelete = gateway.loadLibrary()
        assertTrue(afterDelete.tracks.isEmpty())
        assertTrue(afterDelete.playlists.first().trackIds.isEmpty())
    }

    @Test
    fun cacheClearRemovesAudioFiles() = runTest {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val dataDir = tempFolder.newFolder("data_cache_test")
        val cacheDir = tempFolder.newFolder("cache_cache_test")
        val gateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false).apply {
            initPaths(dataDir.absolutePath, cacheDir.absolutePath)
        }

        val audioFile = File(File(cacheDir, "audio"), "tr_test.m4a")
        audioFile.writeBytes(ByteArray(8192) { 1 })

        val before = gateway.getCacheStats()
        assertEquals(1, before.cachedCount)
        assertEquals(8192L, before.cachedBytes)

        val after = gateway.clearCache()
        assertEquals(0, after.cachedCount)
        assertEquals(0L, after.cachedBytes)
    }

    @Test
    fun playlistDefaultPlayModePersistsPreservesAndClearsCleanly() = runTest {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val dataDir = tempFolder.newFolder("data_pl_mode")
        val cacheDir = tempFolder.newFolder("cache_pl_mode")
        val gateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false).apply {
            initPaths(dataDir.absolutePath, cacheDir.absolutePath)
        }

        val created = gateway.createPlaylist("夜听")
        assertNull(created.defaultPlayMode)
        assertNull(created.resolvedDefaultPlayMode)

        // Set defaultPlayMode = order_once
        val withMode = gateway.updatePlaylist(
            playlistId = created.id,
            defaultPlayMode = PlayMode.ORDER_ONCE.wireValue,
            updateDefaultPlayMode = true,
        )
        assertEquals("order_once", withMode.defaultPlayMode)
        assertEquals(PlayMode.ORDER_ONCE, withMode.resolvedDefaultPlayMode)

        // Renaming without updateDefaultPlayMode preserves existing defaultPlayMode
        val renamed = gateway.updatePlaylist(playlistId = created.id, name = "助眠夜听")
        assertEquals("助眠夜听", renamed.name)
        assertEquals("order_once", renamed.defaultPlayMode)

        // Reloading from disk preserves defaultPlayMode
        val reloadedGateway = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false).apply {
            initPaths(dataDir.absolutePath, cacheDir.absolutePath)
        }
        val reloadedPl = reloadedGateway.loadLibrary().playlists.first { it.id == created.id }
        assertEquals("order_once", reloadedPl.defaultPlayMode)
        assertEquals(PlayMode.ORDER_ONCE, reloadedPl.resolvedDefaultPlayMode)

        // Clearing back to follow global (null)
        val cleared = reloadedGateway.updatePlaylist(
            playlistId = created.id,
            defaultPlayMode = null,
            updateDefaultPlayMode = true,
        )
        assertNull(cleared.defaultPlayMode)
        assertNull(cleared.resolvedDefaultPlayMode)

        // Invalid value is rejected without mutating state
        try {
            reloadedGateway.updatePlaylist(
                playlistId = created.id,
                defaultPlayMode = "not_a_mode",
                updateDefaultPlayMode = true,
            )
            fail("Expected IllegalArgumentException for invalid defaultPlayMode")
        } catch (_: IllegalArgumentException) {
            assertNull(reloadedGateway.loadLibrary().playlists.first { it.id == created.id }.defaultPlayMode)
        }
    }

    @Test
    fun favoriteFoldersV2AndCollectionItemsV2SupportSubscribedPaginationAndFetchAll() = runTest {
        val gateway = createGateway(seed = false)

        val onlyCreated = gateway.getFavoriteFoldersV2(includeCollected = false)
        assertEquals(2, onlyCreated.folders.size)
        assertTrue(onlyCreated.collectedFolders.isEmpty())

        val bundle = gateway.getFavoriteFoldersV2(includeCollected = true)
        assertEquals(2, bundle.folders.size)
        assertEquals(3, bundle.collectedFolders.size)
        assertTrue(bundle.collectedFolders.any { it.invalid })

        // Overlapping numeric id=1001L across created and season keeps distinct composite keys.
        val merged = bundle.merged()
        assertEquals(5, merged.size)
        assertEquals(5, merged.map { it.compositeKey }.distinct().size)
        assertTrue(merged.any { it.compositeKey == "created:1001" })
        assertTrue(merged.any { it.compositeKey == "season:1001" })

        // Paginated vs fetchAll for subscribed season 1001L
        val page1 = gateway.getCollectionItemsV2(
            mediaId = 1001L,
            kind = FavFolderKind.SEASON,
            page = 1,
            fetchAll = false,
        )
        assertEquals(2, page1.items.size)
        assertTrue(page1.hasMore)

        val page2 = gateway.getCollectionItemsV2(
            mediaId = 1001L,
            kind = FavFolderKind.SEASON,
            page = 2,
            fetchAll = false,
        )
        assertEquals(1, page2.items.size)
        assertFalse(page2.hasMore)

        val allSeason = gateway.getCollectionItemsV2(
            mediaId = 1001L,
            kind = FavFolderKind.SEASON,
            page = 1,
            fetchAll = true,
        )
        assertEquals(3, allSeason.items.size)
        assertFalse(allSeason.hasMore)

        // Invalid folder returns empty page cleanly
        val invalidPage = gateway.getCollectionItemsV2(
            mediaId = 2099L,
            kind = FavFolderKind.SEASON,
            fetchAll = true,
        )
        assertTrue(invalidPage.items.isEmpty())
        assertFalse(invalidPage.hasMore)
    }

    @Test
    fun resolveBilibiliInputV2SupportsSingleSeasonCollectionUrlAndMultiLineBatch() = runTest {
        val gateway = createGateway(seed = false)

        // 1. Single video with ugc_season metadata
        val single = gateway.resolveBilibiliInputV2("https://www.bilibili.com/video/BV1GJ411x7h7?p=2")
        assertEquals(1, single.items.size)
        assertEquals(2, single.requestedPage)
        assertNull(single.collectionKind)
        assertTrue(single.hasSeasonOption)
        assertEquals(3, single.season?.items?.size)
        assertTrue(single.season?.collectionId?.startsWith("bili_season_") == true)

        // 2. Direct collection URL
        val col = gateway.resolveBilibiliInputV2(
            "https://space.bilibili.com/123456/channel/collectiondetail?sid=9001",
        )
        assertEquals("season", col.collectionKind)
        assertEquals("bili_season_9001", col.collectionId)
        assertTrue(col.isCrossBvidCollection)
        assertEquals(3, col.items.size)
        assertTrue(col.items.all { it.collectionId == "bili_season_9001" })

        // 3. Multi-line batch input
        val batch = gateway.resolveBilibiliInputV2(
            "https://www.bilibili.com/video/BV1GJ411x7h7\nBV17x411w7KC",
        )
        assertEquals("batch", batch.collectionKind)
        assertTrue(batch.isBatchInput)
        assertEquals(2, batch.items.size)
        assertTrue(batch.items.all { it.collectionId == null })
    }

    @Test
    fun importTracksReattachesCollectionIdToExistingStandaloneTrack() = runTest {
        val gateway = createGateway(seed = false)

        val standalone = gateway.importTracks(
            listOf(
                TrackImportInput(
                    bvid = "BV1REATTACH",
                    cid = 9001L,
                    title = "单曲原版",
                    artist = "UP",
                ),
            ),
        ).single()
        assertNull(standalone.collectionId)

        val reimported = gateway.importTracks(
            listOf(
                TrackImportInput(
                    bvid = "BV1REATTACH",
                    cid = 9001L,
                    title = "单曲原版",
                    artist = "UP",
                    collectionId = "bili_season_5001",
                    collectionTitle = "归属合集",
                ),
            ),
        ).single()
        assertEquals(standalone.id, reimported.id)
        assertEquals("bili_season_5001", reimported.collectionId)
        assertEquals("归属合集", reimported.collectionTitle)
        assertEquals("bili_season_5001", gateway.loadLibrary().tracks.single().collectionId)
    }
}
