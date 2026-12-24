package com.biliwave.android.ui

import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.FavCategoryFilter
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.ui.components.batchPrimaryButtonLabel
import com.biliwave.android.ui.components.batchProgressFraction
import com.biliwave.android.ui.components.batchProgressLabel
import com.biliwave.android.ui.components.batchSelectedCount
import com.biliwave.android.ui.components.batchSelectionSummary
import com.biliwave.android.ui.components.batchSheetCategoryOptions
import com.biliwave.android.ui.components.favFolderBadgeLabel
import com.biliwave.android.ui.components.favFolderSubtitle
import com.biliwave.android.ui.components.isBatchFolderSelectable
import com.biliwave.android.ui.screens.canImportCurrentFavFolderAll
import com.biliwave.android.ui.screens.favCategoryOptions
import com.biliwave.android.ui.screens.favFolderLazyKey
import com.biliwave.android.ui.screens.favImportAllCount
import com.biliwave.android.ui.screens.favImportAllMenuLabel
import com.biliwave.android.ui.screens.isFavFolderSelected
import com.biliwave.android.ui.screens.shouldShowFavCategoryControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverFavoritesAndBatchSheetTest {

    private val created1 = FavFolderItem(id = 1001L, title = "深夜循环", mediaCount = 12, kind = "created")
    private val seasonSameId = FavFolderItem(
        id = 1001L,
        title = "百万录音棚合集",
        mediaCount = 18,
        kind = "season",
        upperName = "JLRS-jayfm",
    )
    private val collectedFolder = FavFolderItem(
        id = 2002L,
        title = "器乐订阅夹",
        mediaCount = 6,
        kind = "collected_folder",
        upperName = "星夜乐团",
    )
    private val invalidSeason = FavFolderItem(
        id = 2099L,
        title = "旧合集",
        mediaCount = 0,
        kind = "season",
        upperName = "已注销UP",
        invalid = true,
    )
    private val emptyCreated = FavFolderItem(id = 3003L, title = "空夹", mediaCount = 0, kind = "created")

    @Test
    fun categoryControlVisibilityAndSegmentLabelsFollowPlanA01() {
        assertFalse(shouldShowFavCategoryControl(listOf(created1, emptyCreated)))
        assertTrue(shouldShowFavCategoryControl(listOf(created1, seasonSameId)))

        val all = listOf(created1, seasonSameId, collectedFolder, invalidSeason)
        assertEquals(
            listOf(
                FavCategoryFilter.ALL to "全部 (4)",
                FavCategoryFilter.COLLECTED to "我追的 (3)",
                FavCategoryFilter.CREATED to "自建 (1)",
            ),
            favCategoryOptions(all),
        )
        assertEquals(
            listOf(
                FavCategoryFilter.COLLECTED to "我追的 (3)",
                FavCategoryFilter.CREATED to "自建 (1)",
                FavCategoryFilter.ALL to "全部 (4)",
            ),
            batchSheetCategoryOptions(all),
        )
    }

    @Test
    fun folderKeysBadgesSubtitlesAndCompositeSelectionPreventCollisions() {
        assertEquals("fav_folder_created:1001", favFolderLazyKey(created1))
        assertEquals("fav_folder_season:1001", favFolderLazyKey(seasonSameId))
        assertEquals("fav_folder_collected_folder:2002", favFolderLazyKey(collectedFolder))

        assertNull(favFolderBadgeLabel(created1))
        assertEquals("合集", favFolderBadgeLabel(seasonSameId))
        assertEquals("订阅", favFolderBadgeLabel(collectedFolder))

        assertEquals("12 首", favFolderSubtitle(created1))
        assertEquals("JLRS-jayfm · 18 首", favFolderSubtitle(seasonSameId))
        assertEquals("已失效", favFolderSubtitle(invalidSeason))

        val state = BiliWaveUiState(
            favFolders = listOf(created1, seasonSameId),
            selectedFavFolderId = 1001L,
            selectedFavFolderKey = "season:1001",
        )
        assertFalse(isFavFolderSelected(created1, state))
        assertTrue(isFavFolderSelected(seasonSameId, state))
    }

    @Test
    fun importCurrentFavFolderAllMenuReflectsCountAndGuardsInvalidOrBusyState() {
        val loadedItems = listOf(
            DiscoverItem(bvid = "BV1A", cid = 1L, title = "A", artist = "UP"),
            DiscoverItem(bvid = "BV1B", cid = 2L, title = "B", artist = "UP"),
        )
        val loggedIn = SettingsViewData(hasCookie = true)
        val ready = BiliWaveUiState(
            settings = loggedIn,
            favFolders = listOf(created1, seasonSameId, invalidSeason),
            selectedFavFolderId = 1001L,
            selectedFavFolderKey = "season:1001",
            favItems = loadedItems,
        )
        assertEquals(18, favImportAllCount(ready))
        assertEquals("导入当前全部（共 18 首）", favImportAllMenuLabel(ready))
        assertTrue(canImportCurrentFavFolderAll(ready))

        // Disabled while full-collection import is running
        assertFalse(canImportCurrentFavFolderAll(ready.copy(importingFavCollection = true)))
        assertFalse(canImportCurrentFavFolderAll(ready.copy(isImportingFavBatch = true)))

        // Disabled for invalid folder or logged-out state
        assertFalse(canImportCurrentFavFolderAll(ready.copy(selectedFavFolderKey = "season:2099", selectedFavFolderId = 2099L)))
        assertFalse(canImportCurrentFavFolderAll(ready.copy(settings = SettingsViewData(hasCookie = false))))
    }

    @Test
    fun batchSheetSelectabilityCountsAndProgressFormatting() {
        val folders = listOf(created1, seasonSameId, collectedFolder, invalidSeason, emptyCreated)
        assertTrue(isBatchFolderSelectable(created1))
        assertTrue(isBatchFolderSelectable(seasonSameId))
        assertTrue(isBatchFolderSelectable(collectedFolder))
        assertFalse(isBatchFolderSelectable(invalidSeason))
        assertFalse(isBatchFolderSelectable(emptyCreated))

        val selectedKeys = setOf(
            seasonSameId.compositeKey,
            collectedFolder.compositeKey,
            invalidSeason.compositeKey, // must be ignored in counts
            emptyCreated.compositeKey, // must be ignored in counts
        )
        assertEquals(2, batchSelectedCount(folders, selectedKeys))
        assertEquals("已选 2 个 · 约 24 首", batchSelectionSummary(folders, selectedKeys))

        val idle = BatchSubscribedUiState(visible = true, running = false)
        assertEquals("批量导入 (2 个)", batchPrimaryButtonLabel(idle, 2))
        assertEquals(0f, batchProgressFraction(idle), 0.001f)

        val running = BatchSubscribedUiState(
            visible = true,
            running = true,
            currentIndex = 2,
            totalCount = 4,
            currentTitle = "百万录音棚合集",
        )
        assertEquals("导入中…", batchPrimaryButtonLabel(running, 2))
        assertEquals(0.5f, batchProgressFraction(running), 0.001f)
        assertEquals("正在拉取并导入 (2 / 4)：《百万录音棚合集》…", batchProgressLabel(running))
    }
}
