package com.biliwave.android

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.core.FavCategoryFilter
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.DiscoverSubTab
import com.biliwave.android.ui.screens.DiscoverScreen
import com.biliwave.android.ui.theme.BiliWaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Instrumentation wiring tests for Discover Favorites (D-03=A2, D-04=A).
 * Exercises the real `DiscoverScreen(DiscoverSubTab.FAVORITES)` composable so missing callback
 * wiring on `DiscoverFeedList` or squeezed/missing controls can never regress silently.
 */
class DiscoverFavoritesWiringUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val createdFolder = FavFolderItem(
        id = 1001L,
        title = "自建常听",
        mediaCount = 5,
        kind = "created",
    )
    private val seasonFolder = FavFolderItem(
        id = 1001L,
        title = "追更精选合集",
        mediaCount = 8,
        kind = "season",
        upperName = "VV音乐局",
    )
    private val collectedFolder = FavFolderItem(
        id = 2002L,
        title = "订阅器乐夹",
        mediaCount = 4,
        kind = "collected_folder",
        upperName = "星夜",
    )
    private val sampleItem = DiscoverItem(
        bvid = "BV1TEST00001",
        cid = 101L,
        title = "测试曲目一",
        artist = "VV音乐局",
        duration = 240L,
    )

    @Test
    fun discoverFavoritesCategorySwitchAndBatchEntryWork() {
        val state = mutableStateOf(
            BiliWaveUiState(
                discoverSubTab = DiscoverSubTab.FAVORITES,
                settings = SettingsViewData(hasCookie = true),
                favFolders = listOf(createdFolder, seasonFolder, collectedFolder),
                favCategoryFilter = FavCategoryFilter.ALL,
                selectedFavFolderId = createdFolder.id,
                selectedFavFolderKey = createdFolder.compositeKey,
                favItems = listOf(sampleItem),
            ),
        )
        val selectedCategories = mutableListOf<FavCategoryFilter>()
        val selectedFolderKeys = mutableListOf<String>()
        var batchOpenedCount = 0
        var importAllCount = 0

        compose.setContent {
            BiliWaveTheme {
                DiscoverScreen(
                    state = state.value,
                    onSelectSubTab = {},
                    onUpdateSearchQuery = {},
                    onClearSearchQuery = {},
                    onRunSearch = {},
                    onLoadMoreSearch = {},
                    onSelectSearchSortOrder = {},
                    onSearchHistoryClick = {},
                    onRemoveSearchHistory = {},
                    onClearSearchHistory = {},
                    onSelectDiscoverMode = {},
                    onSelectUpFilter = {},
                    onSelectUpSortOrder = {},
                    onAddPriorityUp = {},
                    onDeletePriorityUp = {},
                    onRefreshDiscover = {},
                    onLoadMoreDiscover = {},
                    onSelectFavFolder = {},
                    onRefreshFavorites = {},
                    onLoadMoreFavItems = {},
                    onGoToSettingsLogin = {},
                    onPlayDiscoverItem = { _, _, _ -> },
                    onPlayDiscoverAll = { _, _ -> },
                    onAddDiscoverItem = {},
                    onToggleDiscoverFavorite = {},
                    onPlayNextDiscoverItem = {},
                    onAppendDiscoverItemToQueue = {},
                    onAddDiscoverItemToPlaylist = { _, _ -> },
                    onCreatePlaylistAndAddDiscoverItem = { _, _ -> },
                    onResolveDiscoverSelection = {},
                    onToggleFavSelectionMode = {},
                    onToggleFavItemSelected = {},
                    onSelectAllFavItemsOnPage = {},
                    onImportSelectedFavItems = {},
                    onSelectFavFolderItem = { folder ->
                        selectedFolderKeys += folder.compositeKey
                        state.value = state.value.copy(
                            selectedFavFolderId = folder.id,
                            selectedFavFolderKey = folder.compositeKey,
                        )
                    },
                    onSelectFavCategory = { category ->
                        selectedCategories += category
                        state.value = state.value.copy(favCategoryFilter = category)
                    },
                    onOpenBatchSubscribed = { batchOpenedCount++ },
                    onImportCurrentFavFolderAll = { importAllCount++ },
                )
            }
        }

        // Initial ALL view shows full-width category bar, folder cards, and D-03=A2 batch entry.
        compose.onNodeWithText("全部 (3)").assertIsDisplayed()
        compose.onNodeWithText("我追的 (2)").assertIsDisplayed()
        compose.onNodeWithText("自建 (1)").assertIsDisplayed()
        compose.onNodeWithText("批量导合集").assertIsDisplayed()
        compose.onNodeWithText("自建常听").assertIsDisplayed()
        compose.onNodeWithText("追更精选合集").assertIsDisplayed()

        // Switch to 我追的 (2): created folder disappears, collected folders remain.
        compose.onNodeWithText("我追的 (2)").performClick()
        compose.waitForIdle()
        assertEquals(FavCategoryFilter.COLLECTED, selectedCategories.last())
        compose.onNodeWithText("追更精选合集").assertIsDisplayed()
        compose.onNodeWithText("订阅器乐夹").assertIsDisplayed()
        compose.onNodeWithText("自建常听").assertDoesNotExist()

        // Clicking season folder (same numeric id=1001 as createdFolder) fires compositeKey callback.
        compose.onNodeWithText("追更精选合集").performClick()
        compose.waitForIdle()
        assertEquals("season:1001", selectedFolderKeys.last())

        // Switch to 自建 (1): only created folder is visible.
        compose.onNodeWithText("自建 (1)").performClick()
        compose.waitForIdle()
        assertEquals(FavCategoryFilter.CREATED, selectedCategories.last())
        compose.onNodeWithText("自建常听").assertIsDisplayed()
        compose.onNodeWithText("追更精选合集").assertDoesNotExist()

        // Switch back to 全部 (3): both created and subscribed folders are visible again.
        compose.onNodeWithText("全部 (3)").performClick()
        compose.waitForIdle()
        assertEquals(FavCategoryFilter.ALL, selectedCategories.last())
        compose.onNodeWithText("自建常听").assertIsDisplayed()
        compose.onNodeWithText("追更精选合集").assertIsDisplayed()

        // Trigger 批量导合集.
        compose.onNodeWithText("批量导合集").performClick()
        compose.waitForIdle()
        assertEquals(1, batchOpenedCount)

        // Open 导入曲库 menu and trigger 导入当前全部.
        compose.onNodeWithText("导入曲库").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("导入当前全部", substring = true))
            .assertIsDisplayed()
            .performClick()
        compose.waitForIdle()
        assertEquals(1, importAllCount)
    }

    @Test
    fun discoverFavoritesInvalidFolderShowsDedicatedEmptyCopyAndKeepsBatchEntryReachable() {
        val invalidSeason = FavFolderItem(
            id = 2099L,
            title = "已失效合集",
            mediaCount = 0,
            kind = "season",
            upperName = "已注销UP",
            invalid = true,
        )
        var batchOpenedCount = 0
        var refreshCount = 0

        compose.setContent {
            BiliWaveTheme {
                DiscoverScreen(
                    state = BiliWaveUiState(
                        discoverSubTab = DiscoverSubTab.FAVORITES,
                        settings = SettingsViewData(hasCookie = true),
                        favFolders = listOf(createdFolder, invalidSeason),
                        favCategoryFilter = FavCategoryFilter.COLLECTED,
                        selectedFavFolderId = invalidSeason.id,
                        selectedFavFolderKey = invalidSeason.compositeKey,
                        favItems = emptyList(),
                    ),
                    onSelectSubTab = {},
                    onUpdateSearchQuery = {},
                    onClearSearchQuery = {},
                    onRunSearch = {},
                    onLoadMoreSearch = {},
                    onSelectSearchSortOrder = {},
                    onSearchHistoryClick = {},
                    onRemoveSearchHistory = {},
                    onClearSearchHistory = {},
                    onSelectDiscoverMode = {},
                    onSelectUpFilter = {},
                    onSelectUpSortOrder = {},
                    onAddPriorityUp = {},
                    onDeletePriorityUp = {},
                    onRefreshDiscover = {},
                    onLoadMoreDiscover = {},
                    onSelectFavFolder = {},
                    onRefreshFavorites = { refreshCount++ },
                    onLoadMoreFavItems = {},
                    onGoToSettingsLogin = {},
                    onPlayDiscoverItem = { _, _, _ -> },
                    onPlayDiscoverAll = { _, _ -> },
                    onAddDiscoverItem = {},
                    onToggleDiscoverFavorite = {},
                    onPlayNextDiscoverItem = {},
                    onAppendDiscoverItemToQueue = {},
                    onAddDiscoverItemToPlaylist = { _, _ -> },
                    onCreatePlaylistAndAddDiscoverItem = { _, _ -> },
                    onResolveDiscoverSelection = {},
                    onToggleFavSelectionMode = {},
                    onToggleFavItemSelected = {},
                    onSelectAllFavItemsOnPage = {},
                    onImportSelectedFavItems = {},
                    onSelectFavFolderItem = {},
                    onSelectFavCategory = {},
                    onOpenBatchSubscribed = { batchOpenedCount++ },
                    onImportCurrentFavFolderAll = {},
                )
            }
        }

        // D-04=A dedicated invalid-folder copy & refresh CTA.
        compose.onNodeWithText("该合集已失效，无法查看内容").assertIsDisplayed()
        compose.onNodeWithText("刷新收藏夹").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, refreshCount)

        // D-03=A2: 批量导合集 stays reachable even when items are empty.
        compose.onNodeWithText("批量导合集").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, batchOpenedCount)
    }
}
