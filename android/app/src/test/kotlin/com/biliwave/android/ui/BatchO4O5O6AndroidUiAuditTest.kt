package com.biliwave.android.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.DiscoverRecommendMode
import com.biliwave.android.core.LibrarySnapshot
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.SettingsViewData
import com.biliwave.android.ui.components.LYRIC_BLUR_TIERS_DP
import com.biliwave.android.ui.components.SeekBarCommitPolicy
import com.biliwave.android.ui.components.SheetOverlayFeedbackController
import com.biliwave.android.ui.components.SwipeRowCoordinator
import com.biliwave.android.ui.components.ToastNotice
import com.biliwave.android.ui.components.computeNextTrimEndSec
import com.biliwave.android.ui.components.lyricTeaserLineSnapshot
import com.biliwave.android.ui.components.resolveLyricBlurTierIndex
import com.biliwave.android.ui.screens.SettingsCopy
import com.biliwave.android.ui.screens.computePlaylistReorderStepPx
import com.biliwave.android.ui.screens.moveListItem
import com.biliwave.android.ui.screens.recommendEmptyStateCopy
import com.biliwave.android.ui.theme.BiliWaveHapticEffect
import com.biliwave.android.ui.theme.BiliWaveHaptics
import com.biliwave.android.ui.theme.DarkExtendedColors
import com.biliwave.android.ui.theme.LightExtendedColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM regression suite for Android UI / Gesture / 120Hz / Accessibility / Lint & Theme fixes
 * across Batches O4, O5, and O6 (`BW-001`, `BW-043`, `BW-045`, `BW-079`, `BW-081`, `BW-084`,
 * `BW-088`, `BW-091`, `BW-092`, `BW-097`, `BW-104`, `BW-105`, `BW-107`).
 */
class BatchO4O5O6AndroidUiAuditTest {

    @Test
    fun recommendEmptyStateCopyMatchesEveryDiscoverModeWithoutHardcodedUpTextOrOrphanWrap() {
        val copies = DiscoverRecommendMode.entries.associateWith { recommendEmptyStateCopy(it) }
        // Each mode has distinct, mode-accurate empty copy.
        assertEquals(DiscoverRecommendMode.entries.size, copies.values.map { it.title }.toSet().size)
        for ((mode, copy) in copies) {
            assertTrue("Title must be non-blank for $mode", copy.title.isNotBlank())
            assertTrue("Subtitle must be non-blank for $mode", copy.subtitle.isNotBlank())
            assertFalse(
                "Must not hardcode '精选音乐 UP 推荐流' for $mode",
                copy.subtitle.contains("精选音乐 UP 推荐流"),
            )
            assertFalse(
                "Must not end with orphan-wrapping '流。' for $mode",
                copy.subtitle.endsWith("流。"),
            )
            assertFalse(
                "Must not contain banned term '播放列表' for $mode",
                copy.title.contains("播放列表") || copy.subtitle.contains("播放列表"),
            )
        }
        assertTrue(copies.getValue(DiscoverRecommendMode.HIRES).title.contains("Hi-Res"))
        assertTrue(copies.getValue(DiscoverRecommendMode.VOCAL).title.contains("翻唱"))
        assertTrue(copies.getValue(DiscoverRecommendMode.MIX).title.contains("歌单"))
        assertTrue(copies.getValue(DiscoverRecommendMode.UPS).subtitle.contains("管理"))
    }

    @Test
    fun seekBarCommitPolicyCommitsOnlyOnNormalReleaseWithoutTrackSwitch() {
        assertTrue(
            SeekBarCommitPolicy.shouldCommitSeek(
                normalRelease = true,
                startTrackId = "track_1",
                currentTrackId = "track_1",
            ),
        )
        // Cancelled gesture must never seek.
        assertFalse(
            SeekBarCommitPolicy.shouldCommitSeek(
                normalRelease = false,
                startTrackId = "track_1",
                currentTrackId = "track_1",
            ),
        )
        // Track switched mid-drag must never seek the newly active track.
        assertFalse(
            SeekBarCommitPolicy.shouldCommitSeek(
                normalRelease = true,
                startTrackId = "track_1",
                currentTrackId = "track_2",
            ),
        )
        assertFalse(
            SeekBarCommitPolicy.shouldCommitSeek(
                normalRelease = false,
                startTrackId = "track_1",
                currentTrackId = "track_2",
            ),
        )
    }

    @Test
    fun lyricBlurTierIndexQuantizesToPreCachedDiscreteTiers() {
        assertEquals(0, resolveLyricBlurTierIndex(0f))
        assertEquals(0, resolveLyricBlurTierIndex(0.2f))
        assertEquals(1, resolveLyricBlurTierIndex(0.5f))
        assertEquals(2, resolveLyricBlurTierIndex(1.1f))
        assertEquals(3, resolveLyricBlurTierIndex(1.4f))
        assertEquals(LYRIC_BLUR_TIERS_DP.lastIndex, resolveLyricBlurTierIndex(1.8f))
        assertEquals(LYRIC_BLUR_TIERS_DP.lastIndex, resolveLyricBlurTierIndex(4.0f))
    }

    @Test
    fun toastBannerPlacementAnchorsToTopSafeAreaWhenFullscreenPlayerIsExpanded() {
        assertEquals(
            ToastBannerPlacement.TOP_SAFE_AREA,
            resolveToastBannerPlacement(
                fullscreenPlayerExpanded = true,
                imeVisible = false,
                anyMultiSelectActive = false,
                showBottomChrome = true,
            ),
        )
        assertEquals(
            ToastBannerPlacement.TOP_SAFE_AREA,
            resolveToastBannerPlacement(
                fullscreenPlayerExpanded = true,
                imeVisible = true,
                anyMultiSelectActive = true,
                showBottomChrome = false,
            ),
        )
        assertEquals(
            ToastBannerPlacement.ABOVE_IME,
            resolveToastBannerPlacement(
                fullscreenPlayerExpanded = false,
                imeVisible = true,
                anyMultiSelectActive = false,
                showBottomChrome = false,
            ),
        )
        assertEquals(
            ToastBannerPlacement.ABOVE_MULTI_SELECT_BAR,
            resolveToastBannerPlacement(
                fullscreenPlayerExpanded = false,
                imeVisible = false,
                anyMultiSelectActive = true,
                showBottomChrome = false,
            ),
        )
        assertEquals(
            ToastBannerPlacement.ABOVE_BOTTOM_CHROME,
            resolveToastBannerPlacement(
                fullscreenPlayerExpanded = false,
                imeVisible = false,
                anyMultiSelectActive = false,
                showBottomChrome = true,
            ),
        )
        assertEquals(
            ToastBannerPlacement.BOTTOM_DEFAULT,
            resolveToastBannerPlacement(
                fullscreenPlayerExpanded = false,
                imeVisible = false,
                anyMultiSelectActive = false,
                showBottomChrome = false,
            ),
        )
    }

    @Test
    fun sheetOverlayFeedbackControllerTracksTopmostActiveSheetCleanly() {
        val noticeState = mutableStateOf<ToastNotice?>(null)
        val controller = SheetOverlayFeedbackController(
            noticeState = noticeState,
            onDismiss = {},
            onAction = {},
        )
        assertFalse(controller.hasActiveSheet)

        val first = controller.registerSheet()
        assertTrue(controller.hasActiveSheet)
        assertTrue(controller.isTopmostSheet(first))

        val second = controller.registerSheet()
        assertFalse(controller.isTopmostSheet(first))
        assertTrue(controller.isTopmostSheet(second))

        controller.unregisterSheet(second)
        assertTrue(controller.hasActiveSheet)
        assertTrue(controller.isTopmostSheet(first))

        controller.unregisterSheet(first)
        assertFalse(controller.hasActiveSheet)
    }

    @Test
    fun playlistReorderStepIncludesSpacingCompensationAndMinimumFloor() {
        assertEquals(172f, computePlaylistReorderStepPx(neighborHeightPx = 160f, itemSpacingPx = 12f), 0.01f)
        assertEquals(44f, computePlaylistReorderStepPx(neighborHeightPx = 10f, itemSpacingPx = 12f), 0.01f)
        assertEquals(160f, computePlaylistReorderStepPx(neighborHeightPx = 160f, itemSpacingPx = -4f), 0.01f)
        assertEquals(listOf("b", "c", "a"), moveListItem(listOf("a", "b", "c"), 0, 2))
    }

    @Test
    fun errorFormattingDeduplicatesNestedUpstreamPrefixes() {
        assertEquals(
            "上游请求失败：触发风控 -412",
            BiliWaveViewModel.normalizeErrorDetail("上游请求失败：上游请求失败：触发风控 -412"),
        )
        assertEquals(
            "刷新推荐失败：上游请求失败：触发风控 -412",
            BiliWaveViewModel.formatUserError(
                prefix = "刷新推荐失败",
                rawDetail = "刷新推荐失败：上游请求失败：上游请求失败：触发风控 -412",
            ),
        )
        assertEquals(
            "解析失败：未知错误",
            BiliWaveViewModel.formatUserError("解析失败", "   ", "未知错误"),
        )
    }

    @Test
    fun computeNextTrimEndSecStartsFromDurationMinusDeltaWhenEndIsZero() {
        // BW-104: trimEnd == 0 + tapping -5s -> duration - 5s instead of staying stuck at 0.
        assertEquals(
            175.0,
            computeNextTrimEndSec(currentEnd = 0.0, deltaSec = -5, trimStart = 0.0, durationSec = 180L),
            0.001,
        )
        assertEquals(
            179.0,
            computeNextTrimEndSec(currentEnd = 0.0, deltaSec = -1, trimStart = 0.0, durationSec = 180L),
            0.001,
        )
        // Clamped safely above trimStart + 1s.
        assertEquals(
            177.0,
            computeNextTrimEndSec(currentEnd = 0.0, deltaSec = -5, trimStart = 176.0, durationSec = 180L),
            0.001,
        )
        // Unknown duration (0L) stays safe at 0.0.
        assertEquals(
            0.0,
            computeNextTrimEndSec(currentEnd = 0.0, deltaSec = -5, trimStart = 0.0, durationSec = 0L),
            0.001,
        )
        // Non-zero trimEnd applies delta normally and clamps within [0, duration].
        assertEquals(
            55.0,
            computeNextTrimEndSec(currentEnd = 60.0, deltaSec = -5, trimStart = 10.0, durationSec = 180L),
            0.001,
        )
        assertEquals(
            180.0,
            computeNextTrimEndSec(currentEnd = 178.0, deltaSec = 5, trimStart = 0.0, durationSec = 180L),
            0.001,
        )
    }

    @Test
    fun settingsAboutCopyUsesStandaloneAttributionAndInlineErrorStateTransitionsClearCleanly() {
        assertTrue(SettingsCopy.MAINTAINER_COPY.contains("Dongyurocket"))
        assertFalse(SettingsCopy.MAINTAINER_COPY.contains("v2.x"))
        assertFalse(SettingsCopy.MAINTAINER_COPY.contains("当前维护者"))
        assertFalse(SettingsCopy.MAINTAINER_COPY.contains("跨平台重构"))

        val dirtyImport = BiliWaveUiState(importErrorMessage = "解析失败：无效链接")
        val openedImport = BiliWaveViewModel.stateAfterOpenImportDialog(dirtyImport)
        assertNull(openedImport.importErrorMessage)

        val dirtyBackup = BiliWaveUiState(backupImportError = "无法读取备份")
        val afterBackup = dirtyBackup.afterBackupImport(
            LibrarySnapshot(
                tracks = emptyList(),
                playlists = emptyList(),
                settings = SettingsViewData(),
                cacheStats = CacheStatsData(),
            ),
        )
        assertNull(afterBackup.backupImportError)

        val defaultBatch = BatchSubscribedUiState()
        assertFalse(defaultBatch.isLoadingFolders)
    }

    @Test
    fun themeFloatingBannerTokensAndSwipeCoordinatorAndHapticsStaySound() {
        for (colors in listOf(DarkExtendedColors, LightExtendedColors)) {
            assertNotEquals(Color.Unspecified, colors.floatingBorderSubtle)
            assertNotEquals(Color.Unspecified, colors.floatingBorderStrong)
            assertNotEquals(Color.Unspecified, colors.floatingInfoTint)
            assertNotEquals(Color.Unspecified, colors.floatingSuccessTint)
            assertNotEquals(Color.Unspecified, colors.floatingErrorTint)
        }

        val coordinator = SwipeRowCoordinator()
        assertNull(coordinator.activeRowKey)
        coordinator.claim("row_a")
        assertEquals("row_a", coordinator.activeRowKey)
        coordinator.claim("row_b")
        assertEquals("row_b", coordinator.activeRowKey)
        coordinator.release("row_a")
        assertEquals("row_b", coordinator.activeRowKey)
        coordinator.resetAll()
        assertNull(coordinator.activeRowKey)

        // Haptics API 26..34 matrix continues to resolve cleanly under @SuppressLint("InlinedApi").
        assertNull(BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.SILENT, sdkInt = 34))
        assertTrue(BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.MICRO_TICK, sdkInt = 26) != null)
        assertTrue(BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.TOGGLE_ON, sdkInt = 34) != null)
        assertTrue(BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.ERROR_REJECT, sdkInt = 30) != null)
    }

    @Test
    fun lyricTeaserLineSnapshotCapturesOutgoingLineAcrossShrinkAndClear() {
        val fifteen = (0 until 15).map { index ->
            LyricLineItem(timeSec = index.toDouble(), text = "line-$index")
        }
        val captured = lyricTeaserLineSnapshot(fifteen, activeIndex = 11)
        assertEquals(11, captured?.index)
        assertEquals("line-11", captured?.text)
        assertEquals("line-12", captured?.secondaryText)

        // R-1: after saving a 1-line custom LRC the captured value stays immutable and readable;
        // a new lookup is safely coerced instead of indexing out of bounds.
        val oneLine = listOf(LyricLineItem(timeSec = 0.0, text = "custom one line"))
        val rebound = lyricTeaserLineSnapshot(oneLine, activeIndex = 11)
        assertEquals(0, rebound?.index)
        assertEquals("custom one line", rebound?.text)
        assertEquals("line-11", captured?.text)

        assertNull(lyricTeaserLineSnapshot(emptyList(), activeIndex = 11))
    }

    @Test
    fun lyricTeaserLineSnapshotHonorsTranslationAndNextLineFallback() {
        val lyrics = listOf(
            LyricLineItem(timeSec = 0.0, text = "一", trans = "translated"),
            LyricLineItem(timeSec = 1.0, text = "二"),
        )
        assertEquals("translated", lyricTeaserLineSnapshot(lyrics, 0)?.secondaryText)
        assertEquals("", lyricTeaserLineSnapshot(lyrics, 1)?.secondaryText)
    }
}
