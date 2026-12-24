package com.biliwave.android.ui

import com.biliwave.android.core.CollectionProgress
import com.biliwave.android.core.LibraryCollectionItem
import com.biliwave.android.core.LibraryCollectionKind
import com.biliwave.android.core.TrackItem
import com.biliwave.android.ui.screens.buildCollectionSubtitle
import com.biliwave.android.ui.screens.formatCollectionItemBadge
import com.biliwave.android.ui.screens.formatCollectionOrdinal
import com.biliwave.android.ui.screens.formatCollectionPrimaryPlayLabel
import com.biliwave.android.ui.screens.formatCollectionResumeLabel
import com.biliwave.android.ui.screens.formatCollectionSubtitleResumePrefix
import com.biliwave.android.ui.screens.resolveVisiblePartsForCollection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCollectionDisplayLabelTest {

    @Test
    fun formatCollectionOrdinal_distinguishesCustomFromMultiPartAndChapters() {
        assertEquals("第 5 首", formatCollectionOrdinal(LibraryCollectionKind.CUSTOM, 5))
        assertEquals("第 1 首", formatCollectionOrdinal(LibraryCollectionKind.CUSTOM, 0))
        assertEquals("P5", formatCollectionOrdinal(LibraryCollectionKind.MULTI_PART, 5))
        assertEquals("P1", formatCollectionOrdinal(LibraryCollectionKind.MULTI_PART, 0))
        assertEquals("P3", formatCollectionOrdinal(LibraryCollectionKind.CHAPTERS, 3))
    }

    @Test
    fun formatCollectionResumeLabel_usesTrackIndexForCustomAndPagePrefixForNonCustom() {
        assertEquals(
            "续播 第 5 首 · 01:23",
            formatCollectionResumeLabel(LibraryCollectionKind.CUSTOM, lastPage = 5, positionText = "01:23"),
        )
        assertEquals(
            "续播 第 5 首",
            formatCollectionResumeLabel(LibraryCollectionKind.CUSTOM, lastPage = 5, positionText = ""),
        )
        assertEquals(
            "续播 P5 · 01:23",
            formatCollectionResumeLabel(LibraryCollectionKind.MULTI_PART, lastPage = 5, positionText = "01:23"),
        )
        assertEquals(
            "续播 P5",
            formatCollectionResumeLabel(LibraryCollectionKind.MULTI_PART, lastPage = 5, positionText = ""),
        )
        assertEquals(
            "续播 P2 · 04:05",
            formatCollectionResumeLabel(LibraryCollectionKind.CHAPTERS, lastPage = 2, positionText = "04:05"),
        )
    }

    @Test
    fun formatCollectionItemBadge_keepsCompactZeroPaddedForCustomAndChaptersAndPPrefixForMultiPart() {
        // Cross-BV CUSTOM collections use compact 01/02 badges to fit the 44dp badge box without clipping.
        assertEquals("01", formatCollectionItemBadge(LibraryCollectionKind.CUSTOM, page = 1, index = 0))
        assertEquals("05", formatCollectionItemBadge(LibraryCollectionKind.CUSTOM, page = 5, index = 4))
        assertEquals("100", formatCollectionItemBadge(LibraryCollectionKind.CUSTOM, page = 100, index = 99))
        // Fallback to 0-based index + 1 when page is missing/non-positive.
        assertEquals("03", formatCollectionItemBadge(LibraryCollectionKind.CUSTOM, page = 0, index = 2))

        // Same-BV multi-part videos preserve P01/P02 badges.
        assertEquals("P01", formatCollectionItemBadge(LibraryCollectionKind.MULTI_PART, page = 1, index = 0))
        assertEquals("P12", formatCollectionItemBadge(LibraryCollectionKind.MULTI_PART, page = 12, index = 11))
        assertEquals("P01", formatCollectionItemBadge(LibraryCollectionKind.MULTI_PART, page = 0, index = 5))

        // Chapter-split collections preserve compact 01/02 chapter badges.
        assertEquals("01", formatCollectionItemBadge(LibraryCollectionKind.CHAPTERS, page = 1, index = 0))
        assertEquals("04", formatCollectionItemBadge(LibraryCollectionKind.CHAPTERS, page = 1, index = 3))
    }

    @Test
    fun formatCollectionPrimaryPlayLabel_coversPlayingResumingAndFreshStates() {
        val resumeWithPos = CollectionProgress(
            collectionKey = "col:bili_season_42",
            lastTrackId = "tr_5",
            lastPage = 5,
            lastPositionMs = 83_000L,
            lastDurationMs = 240_000L,
            completed = false,
        )
        val resumeNoPos = resumeWithPos.copy(lastPositionMs = 0L)

        // CUSTOM: playing, resuming (with/without position), fresh (forward/reversed)
        assertEquals(
            "暂停播放 · 第 5 首",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.CUSTOM,
                isPlayingInside = true,
                playingPage = 5,
                progress = resumeWithPos,
                firstNumber = 1,
                isReversed = false,
            ),
        )
        assertEquals(
            "续播 第 5 首 · 01:23",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.CUSTOM,
                isPlayingInside = false,
                playingPage = null,
                progress = resumeWithPos,
                firstNumber = 1,
                isReversed = false,
            ),
        )
        assertEquals(
            "续播 第 5 首",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.CUSTOM,
                isPlayingInside = false,
                playingPage = null,
                progress = resumeNoPos,
                firstNumber = 1,
                isReversed = false,
            ),
        )
        assertEquals(
            "从第 1 首顺序播放",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.CUSTOM,
                isPlayingInside = false,
                playingPage = null,
                progress = null,
                firstNumber = 1,
                isReversed = false,
            ),
        )
        assertEquals(
            "从第 12 首倒序播放",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.CUSTOM,
                isPlayingInside = false,
                playingPage = null,
                progress = null,
                firstNumber = 12,
                isReversed = true,
            ),
        )

        // MULTI_PART: preserves exact P-prefixed labels
        assertEquals(
            "暂停播放 · P5",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.MULTI_PART,
                isPlayingInside = true,
                playingPage = 5,
                progress = resumeWithPos,
                firstNumber = 1,
                isReversed = false,
            ),
        )
        assertEquals(
            "续播 P5 · 01:23",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.MULTI_PART,
                isPlayingInside = false,
                playingPage = null,
                progress = resumeWithPos,
                firstNumber = 1,
                isReversed = false,
            ),
        )
        assertEquals(
            "从 P1 顺序播放",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.MULTI_PART,
                isPlayingInside = false,
                playingPage = null,
                progress = null,
                firstNumber = 1,
                isReversed = false,
            ),
        )
        assertEquals(
            "从 P12 倒序播放",
            formatCollectionPrimaryPlayLabel(
                kind = LibraryCollectionKind.MULTI_PART,
                isPlayingInside = false,
                playingPage = null,
                progress = null,
                firstNumber = 12,
                isReversed = true,
            ),
        )
    }

    @Test
    fun buildCollectionSubtitle_formatsResumePrefixWithoutFakePForCustomCollections() {
        assertEquals(
            "上次 第 5 首 01:23 · ",
            formatCollectionSubtitleResumePrefix(LibraryCollectionKind.CUSTOM, lastPage = 5, positionText = "01:23"),
        )
        assertEquals(
            "上次 P5 01:23 · ",
            formatCollectionSubtitleResumePrefix(LibraryCollectionKind.MULTI_PART, lastPage = 5, positionText = "01:23"),
        )

        val tracks = listOf(
            TrackItem(id = "t1", bvid = "BV1aaa", page = 1, title = "曲目一", collectionId = "bili_season_1"),
            TrackItem(id = "t2", bvid = "BV1bbb", page = 2, title = "曲目二", collectionId = "bili_season_1"),
        )
        val customCol = LibraryCollectionItem(
            key = "col:bili_season_1",
            kind = LibraryCollectionKind.CUSTOM,
            bvid = "BV1aaa",
            title = "深夜电台合集",
            artist = "电台UP",
            cover = "",
            tracks = tracks,
            totalCountInLibrary = 12,
            totalDurationSec = 3600L,
            latestAddedAt = 100L,
            totalPlayCount = 0L,
        )
        val multiPartCol = customCol.copy(
            key = "bvid:BV1aaa",
            kind = LibraryCollectionKind.MULTI_PART,
        )
        val progress = CollectionProgress(
            collectionKey = customCol.key,
            lastTrackId = "t2",
            lastPage = 5,
            lastPositionMs = 83_000L,
            lastDurationMs = 300_000L,
            completed = false,
        )

        val customSub = buildCollectionSubtitle(customCol, progress)
        assertTrue(customSub.startsWith("上次 第 5 首 01:23 · "))
        assertTrue(customSub.contains("共 12 首"))
        assertFalse(customSub.contains("上次 P5"))

        val multiPartSub = buildCollectionSubtitle(multiPartCol, progress)
        assertTrue(multiPartSub.startsWith("上次 P5 01:23 · "))
        assertTrue(multiPartSub.contains("共 12 个分 P"))
    }

    @Test
    fun resolveVisiblePartsForCollection_matchesChineseOrdinalQueryForCustomCollection() {
        val t1 = TrackItem(id = "t1", bvid = "BV1aaa", page = 1, title = "序曲", collectionId = "bili_fav_1")
        val t2 = TrackItem(id = "t2", bvid = "BV1bbb", page = 2, title = "星尘", collectionId = "bili_fav_1")
        val customCol = LibraryCollectionItem(
            key = "col:bili_fav_1",
            kind = LibraryCollectionKind.CUSTOM,
            bvid = "BV1aaa",
            title = "我的收藏夹",
            artist = "UP",
            cover = "",
            tracks = listOf(t1, t2),
            totalCountInLibrary = 2,
            totalDurationSec = 360L,
            latestAddedAt = 100L,
            totalPlayCount = 0L,
        )

        assertEquals(listOf(t2), resolveVisiblePartsForCollection(customCol, emptyMap(), "第 2 首"))
        assertEquals(listOf(t2), resolveVisiblePartsForCollection(customCol, emptyMap(), "第2首"))
        assertEquals(listOf(t2), resolveVisiblePartsForCollection(customCol, emptyMap(), "2"))
    }
}
