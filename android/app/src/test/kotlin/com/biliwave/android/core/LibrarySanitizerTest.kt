package com.biliwave.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySanitizerTest {

    @Test
    fun exportSanitized_stripsAllSensitiveFieldsAndPreservesLibraryV1() {
        val doc = LibraryDocumentV1(
            version = 1,
            tracks = listOf(
                TrackItem(
                    id = "tr_0123456789",
                    bvid = "BV1GJ411x7h7",
                    cid = 1001L,
                    title = "夜航星",
                    artist = "VV音乐局",
                    duration = 260L,
                    favorite = true,
                    trimStart = 3.5,
                    trimEnd = 250.0,
                ),
            ),
            playlists = listOf(
                PlaylistItem(
                    id = "pl_abcdef0123",
                    name = "深夜无损",
                    trackIds = listOf("tr_0123456789"),
                    createdAt = 1_766_000_000L,
                ),
            ),
            settings = SettingsViewData(
                volume = 0.72,
                playMode = "shuffle",
                enableHiRes = true,
                dedeUserId = "placeholder-uid-99",
                user = BiliUserInfo(mid = 99L, uname = "测试用户"),
                hasCookie = true,
            ),
        )

        val exported = LibrarySanitizer.exportSanitized(doc)

        assertFalse("Export must not contain sessdata key", exported.contains("sessdata", ignoreCase = true))
        assertFalse("Export must not contain biliJct key", exported.contains("biliJct", ignoreCase = true))
        assertFalse("Export must not contain bili_jct key", exported.contains("bili_jct", ignoreCase = true))
        assertFalse("Export must not contain SessionToken key", exported.contains("SessionToken", ignoreCase = true))
        assertFalse("Export must not leak DedeUserID", exported.contains("placeholder-uid-99"))

        val reparsed = LibrarySanitizer.parseSanitizedImport(exported)
        assertEquals(1, reparsed.version)
        assertEquals(1, reparsed.tracks.size)
        assertEquals("夜航星", reparsed.tracks.first().title)
        assertEquals(3.5, reparsed.tracks.first().trimStart, 0.001)
        assertEquals(250.0, reparsed.tracks.first().trimEnd, 0.001)
        assertEquals(1, reparsed.playlists.size)
        assertEquals("深夜无损", reparsed.playlists.first().name)
        assertEquals("shuffle", reparsed.settings.playMode)
        assertFalse(reparsed.settings.hasCookie)
        assertNull(reparsed.settings.user)
        assertEquals("", reparsed.settings.dedeUserId)
    }

    @Test
    fun parseSanitizedImport_stripsLegacyDesktopCookiesAndRestoresDefaultPriorityUps() {
        val legacyDesktopJson = """
            {
              "version": 1,
              "tracks": [
                {
                  "id": "tr_legacy0001",
                  "source": "bilibili",
                  "bvid": "BV17x411w7KC",
                  "cid": 2002,
                  "title": "晴天",
                  "artist": "JLRS-jayfm",
                  "duration": 269
                }
              ],
              "playlists": [],
              "settings": {
                "volume": 0.9,
                "playMode": "sequence",
                "sessdata": "placeholder-legacy-sessdata",
                "biliJct": "placeholder-legacy-jct",
                "dedeUserId": "placeholder-legacy-uid",
                "SessionToken": "placeholder-session-token",
                "enableHiRes": true,
                "priorityUps": []
              }
            }
        """.trimIndent()

        val parsed = LibrarySanitizer.parseSanitizedImport(legacyDesktopJson)
        assertEquals(1, parsed.version)
        assertEquals(1, parsed.tracks.size)
        assertEquals("tr_legacy0001", parsed.tracks.first().id)
        assertFalse(parsed.settings.hasCookie)
        assertEquals("", parsed.settings.dedeUserId)
        assertTrue(parsed.settings.priorityUps.isNotEmpty())
        assertEquals(9_666_167L, parsed.settings.priorityUps.first().mid)

        val reExported = LibrarySanitizer.exportSanitized(parsed)
        assertFalse(reExported.contains("placeholder-legacy-sessdata"))
        assertFalse(reExported.contains("placeholder-legacy-jct"))
        assertFalse(reExported.contains("placeholder-session-token"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun parseSanitizedImport_rejectsUnsupportedSchemaVersion() {
        LibrarySanitizer.parseSanitizedImport("""{"version": 2, "tracks": []}""")
    }
}
