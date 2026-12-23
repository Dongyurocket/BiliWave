package com.biliwave.android.core

import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackTitlesTest {
    private val collection = "【莲之空3DMV】《海屿你》"
    private val track = TrackItem(
        id = "part-1", bvid = "BVtest", cid = 12L, title = "SDR", collectionTitle = collection,
    )

    @Test
    fun shortAndGenericPartsUseCollectionForDisplayAndSearch() {
        val parts = listOf(
            "SDR", "HDR", "4K", "1080P", "P1", "01", "纯享版", "完整版", "伴奏", "Live", "MV",
            "4K HDR", "1080p SDR", "P12345", "四字标题",
        )
        for (part in parts) {
            val item = track.copy(title = part)
            assertTrue(part, item.hasGenericPartTitle())
            assertEquals("$collection · $part", item.playbackTitle)
            assertEquals("海屿你", item.lyricsTitle)
            assertEquals(" · $part", item.playbackPartSuffix)
            assertEquals(part, item.title)
        }
    }

    @Test
    fun ordinaryTitlesAndStandaloneSongsKeepTheirIdentity() {
        val ordinary = listOf(
            track.copy(title = "My Live Song"),
            track.copy(collectionTitle = " "),
            track.copy(collectionTitle = null),
        )
        for (item in ordinary) {
            assertFalse(item.hasGenericPartTitle())
            assertEquals(item.title, item.playbackTitle)
            assertEquals(item.title, item.lyricsTitle)
        }
        assertEquals("海屿你", track.copy(collectionTitle = "【3DMV】海屿你（无损）").lyricsTitle)
        assertEquals("SDR", track.copy(collectionTitle = "SDR").playbackTitle)
    }

    @Test
    fun legacyAlbumIsOnlyUsedForActualMultiPartGroups() {
        val legacy = track.copy(collectionTitle = null, album = collection)
        assertEquals(legacy, listOf(legacy).withMultiPartTitles().single())
        val second = legacy.copy(id = "part-2", cid = 13L, title = "HDR")
        val parts = listOf(legacy, second).withMultiPartTitles()
        assertEquals("$collection · SDR", parts.first().playbackTitle)
        assertEquals("海屿你", parts.last().lyricsTitle)
    }

    @Test
    fun automaticMatchingUsesCleanTitleAndRestoresLibraryIdentity() = runTest {
        val delegate = LocalDemoCoreGateway(
            AndroidKeystoreCredentialStore(InMemoryEncryptedStorage(), InMemoryAesGcmCipherBackend()),
        )
        val gateway = object : BiliWaveCoreGateway by delegate {
            override suspend fun getPreviewLyrics(bvid: String, cid: Long, title: String, artist: String): LyricDocument {
                assertEquals("海屿你", title)
                assertEquals(track.cid, cid)
                return LyricDocument(previewTrackId(bvid, cid), source = "matched")
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean) =
                LyricDocument(trackId, source = "custom")
        }
        val match = gateway.playbackLyrics(track, refresh = false)
        assertEquals(track.id, match.trackId)
        assertEquals("matched", match.source)
        val saved = track.copy(lyricOffset = 0.0)
        assertEquals("custom", gateway.playbackLyrics(saved, refresh = false).source)
        assertEquals("matched", gateway.playbackLyrics(saved, refresh = true).source)
    }
}
