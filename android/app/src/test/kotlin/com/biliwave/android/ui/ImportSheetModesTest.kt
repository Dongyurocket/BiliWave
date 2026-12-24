package com.biliwave.android.ui

import com.biliwave.android.core.ResolveInputOutcome
import com.biliwave.android.core.ResolvedBiliCandidate
import com.biliwave.android.core.ResolvedSeasonData
import com.biliwave.android.ui.screens.ImportPreviewMode
import com.biliwave.android.ui.screens.clipboardBannerLabel
import com.biliwave.android.ui.screens.clipboardBannerPreview
import com.biliwave.android.ui.screens.defaultImportCollectionName
import com.biliwave.android.ui.screens.detectClipboardBiliUrl
import com.biliwave.android.ui.screens.importCollectionNameArg
import com.biliwave.android.ui.screens.importPreviewHint
import com.biliwave.android.ui.screens.importPreviewRowPrefix
import com.biliwave.android.ui.screens.importPrimaryButtonText
import com.biliwave.android.ui.screens.importSheetTitle
import com.biliwave.android.ui.screens.isImportCollectionNameRequired
import com.biliwave.android.ui.screens.resolveImportPreviewMode
import com.biliwave.android.ui.screens.seasonSwitchCardText
import com.biliwave.android.ui.screens.seasonSwitchPillLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch S4: pure helpers behind the upgraded `ImportMusicBottomSheet` (Decision A-02). */
class ImportSheetModesTest {

    private fun candidate(
        bvid: String,
        page: Int = 1,
        title: String = "曲目 $page",
        album: String = "",
        collectionTitle: String? = null,
    ) = ResolvedBiliCandidate(
        bvid = bvid,
        cid = 100L + page,
        page = page,
        title = title,
        artist = "UP 主",
        album = album,
        collectionTitle = collectionTitle,
    )

    private val multiPartItems = listOf(
        candidate("BV1xx411c7mD", 1, "第一集"),
        candidate("BV1xx411c7mD", 2, "第二集"),
        candidate("BV1xx411c7mD", 3, "第三集"),
    )

    private val seasonData = ResolvedSeasonData(
        seasonId = 77L,
        collectionId = "bili_season_77",
        title = "夏日歌单",
        items = listOf(
            candidate("BV1aa411c7mA", title = "歌 A"),
            candidate("BV1bb411c7mB", title = "歌 B"),
        ),
    )

    @Test
    fun clipboardDetection_usesExtractInputForResolve_andKeepsSingleUrlBehaviour() {
        assertEquals("https://b23.tv/ab_12-CD", detectClipboardBiliUrl("看看这个 https://b23.tv/ab_12-CD 好听"))
        assertNull(detectClipboardBiliUrl("普通文本"))
        val batch = detectClipboardBiliUrl("BV1xx411c7mD\nBV1ab411c7mE")
        assertEquals("BV1xx411c7mD\nBV1ab411c7mE", batch)
    }

    @Test
    fun clipboardBanner_labelsCollectionBatchAndSingleInputs() {
        assertEquals("检测到 B 站合集/收藏夹链接", clipboardBannerLabel("https://space.bilibili.com/123/favlist?fid=456"))
        assertEquals("检测到多条 B 站链接", clipboardBannerLabel("BV1xx411c7mD\nBV1ab411c7mE"))
        assertEquals("检测到剪贴板 B 站链接", clipboardBannerLabel("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertEquals("共 2 条 · BV1xx411c7mD", clipboardBannerPreview("BV1xx411c7mD\nBV1ab411c7mE"))
        assertEquals("https://b23.tv/abc", clipboardBannerPreview("https://b23.tv/abc"))
        assertEquals("", clipboardBannerPreview(null))
    }

    @Test
    fun previewMode_distinguishesAllFiveModes() {
        assertEquals(ImportPreviewMode.SINGLE, resolveImportPreviewMode(null, false, 1))
        assertEquals(ImportPreviewMode.MULTI_PART, resolveImportPreviewMode(null, false, 3))
        assertEquals(
            ImportPreviewMode.MULTI_PART,
            resolveImportPreviewMode(ResolveInputOutcome(isMultiPart = true, items = multiPartItems), false, 3),
        )
        listOf("season", "fav", "series").forEach { kind ->
            assertEquals(
                ImportPreviewMode.CROSS_BV_COLLECTION,
                resolveImportPreviewMode(ResolveInputOutcome(collectionKind = kind), false, 2),
            )
        }
        assertEquals(
            ImportPreviewMode.BATCH,
            resolveImportPreviewMode(ResolveInputOutcome(collectionKind = "batch"), false, 2),
        )
        val singleWithSeason = ResolveInputOutcome(season = seasonData, items = listOf(candidate("BV1aa411c7mA")))
        assertTrue(singleWithSeason.hasSeasonOption)
        assertEquals(ImportPreviewMode.SINGLE, resolveImportPreviewMode(singleWithSeason, false, 1))
        assertEquals(ImportPreviewMode.SEASON_SWITCHED, resolveImportPreviewMode(singleWithSeason, true, 2))
    }

    @Test
    fun previewHints_matchSpecWording() {
        assertEquals("检测到 3 个分 P，将作为 1 个合集加入曲库", importPreviewHint(ImportPreviewMode.MULTI_PART, 3))
        assertEquals(
            "已解析整套 B 站合集/收藏夹/系列（共 12 首），将收拢为 1 个曲库合集",
            importPreviewHint(ImportPreviewMode.CROSS_BV_COLLECTION, 12),
        )
        assertEquals(
            "已批量解析 4 首曲目；填名称可收拢为合集，留空则按单曲入库",
            importPreviewHint(ImportPreviewMode.BATCH, 4),
        )
        assertNull(importPreviewHint(ImportPreviewMode.SINGLE, 1))
        assertNull(importPreviewHint(ImportPreviewMode.SEASON_SWITCHED, 2))
    }

    @Test
    fun rowPrefix_usesPageForMultiPartAndOrdinalForCollections() {
        assertEquals("P2 · ", importPreviewRowPrefix(ImportPreviewMode.MULTI_PART, index = 0, page = 2))
        assertEquals("P1 · ", importPreviewRowPrefix(ImportPreviewMode.MULTI_PART, index = 0, page = 0))
        assertEquals("1. ", importPreviewRowPrefix(ImportPreviewMode.CROSS_BV_COLLECTION, index = 0, page = 5))
        assertEquals("3. ", importPreviewRowPrefix(ImportPreviewMode.SEASON_SWITCHED, index = 2, page = 1))
        assertEquals("2. ", importPreviewRowPrefix(ImportPreviewMode.BATCH, index = 1, page = 1))
        assertEquals("", importPreviewRowPrefix(ImportPreviewMode.SINGLE, index = 0, page = 1))
    }

    @Test
    fun defaultName_perMode() {
        val multi = ResolveInputOutcome(title = "原视频标题", isMultiPart = true, items = multiPartItems)
        assertEquals("原视频标题", defaultImportCollectionName(ImportPreviewMode.MULTI_PART, multi, multiPartItems))
        // Legacy path without outcome falls back to album, then first title.
        assertEquals("第一集", defaultImportCollectionName(ImportPreviewMode.MULTI_PART, null, multiPartItems))

        val crossItems = listOf(candidate("BV1aa411c7mA", collectionTitle = "条目合集名"))
        assertEquals(
            "收藏夹名",
            defaultImportCollectionName(
                ImportPreviewMode.CROSS_BV_COLLECTION,
                ResolveInputOutcome(title = "收藏夹名", collectionKind = "fav"),
                crossItems,
            ),
        )
        assertEquals(
            "条目合集名",
            defaultImportCollectionName(
                ImportPreviewMode.CROSS_BV_COLLECTION,
                ResolveInputOutcome(title = " ", collectionKind = "season"),
                crossItems,
            ),
        )

        val seasonOutcome = ResolveInputOutcome(title = "单曲", season = seasonData, items = listOf(candidate("BV1aa411c7mA")))
        assertEquals("夏日歌单", defaultImportCollectionName(ImportPreviewMode.SEASON_SWITCHED, seasonOutcome, seasonData.items))

        assertEquals(
            "",
            defaultImportCollectionName(
                ImportPreviewMode.BATCH,
                ResolveInputOutcome(title = "whatever", collectionKind = "batch"),
                crossItems,
            ),
        )
    }

    @Test
    fun nameRequirementAndArgForwarding() {
        assertTrue(isImportCollectionNameRequired(ImportPreviewMode.MULTI_PART))
        assertFalse(isImportCollectionNameRequired(ImportPreviewMode.BATCH))
        assertFalse(isImportCollectionNameRequired(ImportPreviewMode.CROSS_BV_COLLECTION))

        assertNull(importCollectionNameArg(ImportPreviewMode.SINGLE, "任意"))
        assertNull(importCollectionNameArg(ImportPreviewMode.BATCH, "   "))
        assertEquals("我的合集", importCollectionNameArg(ImportPreviewMode.BATCH, " 我的合集 "))
        assertEquals("夏日歌单", importCollectionNameArg(ImportPreviewMode.SEASON_SWITCHED, "夏日歌单"))
        assertEquals("多 P", importCollectionNameArg(ImportPreviewMode.MULTI_PART, "多 P"))
    }

    @Test
    fun sheetTitleAndPrimaryButtonText() {
        assertEquals("导入音乐", importSheetTitle(ImportPreviewMode.SINGLE))
        assertEquals("导入多 P 合集", importSheetTitle(ImportPreviewMode.MULTI_PART))
        assertEquals("导入 B 站合集", importSheetTitle(ImportPreviewMode.CROSS_BV_COLLECTION))
        assertEquals("批量导入", importSheetTitle(ImportPreviewMode.BATCH))

        assertEquals("作为合集导入 (3)", importPrimaryButtonText(ImportPreviewMode.MULTI_PART, false, 3, "x"))
        assertEquals("导入合集并播放 (3)", importPrimaryButtonText(ImportPreviewMode.CROSS_BV_COLLECTION, true, 3, ""))
        assertEquals("逐首导入 (4)", importPrimaryButtonText(ImportPreviewMode.BATCH, false, 4, ""))
        assertEquals("导入并播放 (4)", importPrimaryButtonText(ImportPreviewMode.BATCH, true, 4, " "))
        assertEquals("作为合集导入 (4)", importPrimaryButtonText(ImportPreviewMode.BATCH, false, 4, "收拢"))
        assertEquals("导入曲库", importPrimaryButtonText(ImportPreviewMode.SINGLE, false, 1, ""))
        assertEquals("导入并播放", importPrimaryButtonText(ImportPreviewMode.SINGLE, true, 1, ""))
    }

    @Test
    fun seasonSwitchCard_textAndPill() {
        assertEquals("该视频属于合集《夏日歌单》（共 2 首）", seasonSwitchCardText("夏日歌单", 2, switched = false))
        assertEquals("当前预览合集《夏日歌单》（共 2 首）", seasonSwitchCardText("夏日歌单", 2, switched = true))
        assertEquals("切换整套", seasonSwitchPillLabel(false))
        assertEquals("仅当前视频", seasonSwitchPillLabel(true))
    }
}
