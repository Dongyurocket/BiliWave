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
}
