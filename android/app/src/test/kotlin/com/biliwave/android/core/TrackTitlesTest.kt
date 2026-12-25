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
            "SDR", "HDR", "4K", "1080P", "P1", "P 2", "01", "007",
            "第1集", "第12话", "3期", "纯享版", "完整版", "伴奏", "Live", "MV",
            "4K HDR", "1080p SDR", "P12345",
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
    fun shortChineseAndForeignSongTitlesAreNotMisclassifiedAsGenericParts() {
        // BW-090: 2-4 char real song names inside multi-P collections must preserve their own title/lyrics query.
        val shortSongs = listOf("晴天", "夜曲", "稻香", "七里香", "Хоп", "Stay", "Halo", "四字标题", "海屿你")
        for (song in shortSongs) {
            val item = track.copy(title = song)
            assertFalse("Real short song '$song' must not be treated as generic part", item.hasGenericPartTitle())
            assertEquals(song, item.playbackTitle)
            assertEquals(song, item.lyricsTitle)
            assertEquals("", item.playbackPartSuffix)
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
    fun automaticMatchingUsesCleanTitleAndRetainsCustomLyricsViaIsCustomFlag() = runTest {
        val delegate = LocalDemoCoreGateway(
            AndroidKeystoreCredentialStore(InMemoryEncryptedStorage(), InMemoryAesGcmCipherBackend()),
        )
        var savedIsCustom = false
        val gateway = object : BiliWaveCoreGateway by delegate {
            override suspend fun getPreviewLyrics(bvid: String, cid: Long, title: String, artist: String): LyricDocument {
                assertEquals("海屿你", title)
                assertEquals(track.cid, cid)
                return LyricDocument(previewTrackId(bvid, cid), source = "matched", isCustom = false)
            }

            override suspend fun getLyrics(trackId: String, refresh: Boolean) =
                LyricDocument(
                    trackId = trackId,
                    source = "网易云音乐",
                    offsetSec = 0.0,
                    lines = listOf(LyricLineItem(1.0, "自定义/手选歌词")),
                    isCustom = savedIsCustom,
                )
        }
        // When saved lyrics are NOT custom, generic-titled multi-P falls back to preview matcher with cleaned collection title.
        savedIsCustom = false
        val match = gateway.playbackLyrics(track, refresh = false)
        assertEquals(track.id, match.trackId)
        assertEquals("matched", match.source)

        // BW-016: When saved.isCustom == true (even with non-"custom" Chinese provider source and null lyricOffset!),
        // playbackLyrics MUST return the saved custom lyrics instead of overwriting them!
        savedIsCustom = true
        val noOffsetTrack = track.copy(lyricOffset = null)
        val retained = gateway.playbackLyrics(noOffsetTrack, refresh = false)
        assertTrue(retained.isCustom)
        assertEquals("网易云音乐", retained.source)

        // Explicit refresh=true bypasses saved custom cache and re-matches cleanly.
        assertEquals("matched", gateway.playbackLyrics(noOffsetTrack, refresh = true).source)
    }
}
