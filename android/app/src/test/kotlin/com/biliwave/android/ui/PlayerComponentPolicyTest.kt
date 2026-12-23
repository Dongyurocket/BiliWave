package com.biliwave.android.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.ui.components.LyricStageState
import com.biliwave.android.ui.components.LyricVisualPolicy
import com.biliwave.android.ui.components.NoticeTone
import com.biliwave.android.ui.components.PlayerOverlayPolicy
import com.biliwave.android.ui.components.QueueReorderPolicy
import com.biliwave.android.ui.components.ScrubSpeedTier
import com.biliwave.android.ui.components.ScrubbingPolicy
import com.biliwave.android.ui.components.ToastNoticePolicy
import com.biliwave.android.ui.components.formatMs
import com.biliwave.android.ui.components.isValidTrackTrim
import com.biliwave.android.ui.components.resolveLyricStageState
import com.biliwave.android.ui.components.shouldDismissPlayer
import com.biliwave.android.ui.components.swipeForeground
import com.biliwave.android.ui.theme.DarkExtendedColors
import com.biliwave.android.ui.theme.LightExtendedColors
import com.biliwave.android.ui.theme.resolveExtendedColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerComponentPolicyTest {
    @Test
    fun dismissByDistanceOrDownwardVelocity() {
        assertFalse(shouldDismissPlayer(120f, 120f, 900f))
        assertFalse(shouldDismissPlayer(20f, 120f, -1200f))
        assertTrue(shouldDismissPlayer(121f, 120f, 0f))
        assertTrue(shouldDismissPlayer(20f, 120f, 901f))
    }

    @Test
    fun trimUsesTrackEndForZeroAndAcceptsUnknownDuration() {
        assertTrue(isValidTrackTrim(0.0, 0.0, 60))
        assertTrue(isValidTrackTrim(59.0, 60.0, 60))
        assertFalse(isValidTrackTrim(59.5, 0.0, 60))
        assertFalse(isValidTrackTrim(61.0, 0.0, 60))
        assertFalse(isValidTrackTrim(0.0, 60.1, 60))
        assertFalse(isValidTrackTrim(0.0, -1.0, 60))
        assertTrue(isValidTrackTrim(60.0, 0.0, 0))
        assertFalse(isValidTrackTrim(Double.NaN, 0.0, 0))
    }

    @Test
    fun longMessagesKeepErrorAndActionPriorities() {
        for (tone in listOf(NoticeTone.INFO, NoticeTone.SUCCESS)) {
            assertEquals(1600L, ToastNoticePolicy.durationMs(tone, messageLength = 16))
            assertEquals(2400L, ToastNoticePolicy.durationMs(tone, messageLength = 17))
        }
        assertEquals(3200L, ToastNoticePolicy.durationMs(NoticeTone.ERROR, messageLength = 24))
        assertEquals(4200L, ToastNoticePolicy.durationMs(NoticeTone.INFO, true, 24))
    }

    @Test
    fun swipeAndBrandForegroundsMeetAA() {
        fun contrast(a: Color, b: Color): Float {
            val first = a.luminance() + 0.05f
            val second = b.luminance() + 0.05f
            return maxOf(first, second) / minOf(first, second)
        }
        for (level in 0..255) {
            val background = Color(level, level, level)
            assertTrue(contrast(background, swipeForeground(background)) >= 4.5f)
        }
        val scheme = darkColorScheme(primary = Color.Yellow, onPrimary = Color.Black)
        val dynamic = resolveExtendedColors(scheme, darkTheme = true, dynamicColor = true)
        assertEquals(scheme.onPrimary, dynamic.onBrandPrimaryFill)
        for (palette in listOf(dynamic, DarkExtendedColors, LightExtendedColors)) {
            assertTrue(contrast(palette.brandPrimaryFill, palette.onBrandPrimaryFill) >= 4.5f)
        }
    }

    @Test
    fun formatMsHandlesUnderAndOverSixtyMinutes() {
        assertEquals("00:00", formatMs(-5_000L))
        assertEquals("00:00", formatMs(0L))
        assertEquals("00:59", formatMs(59_000L))
        assertEquals("01:00", formatMs(60_000L))
        assertEquals("59:59", formatMs(3_599_000L))
        assertEquals("1:00:00", formatMs(3_600_000L))
        assertEquals("1:05:30", formatMs(3_930_000L))
        assertEquals("6:59:38", formatMs(25_178_000L))
    }

    @Test
    fun scrubbingPolicyMapsThreeVerticalSpeedTiersAndClampsDelta() {
        assertEquals(ScrubSpeedTier.FULL, ScrubbingPolicy.resolveTier(0f))
        assertEquals(ScrubSpeedTier.FULL, ScrubbingPolicy.resolveTier(48f))
        assertEquals(ScrubSpeedTier.FULL, ScrubbingPolicy.resolveTier(-48f))
        assertEquals(ScrubSpeedTier.HALF, ScrubbingPolicy.resolveTier(48.1f))
        assertEquals(ScrubSpeedTier.HALF, ScrubbingPolicy.resolveTier(104f))
        assertEquals(ScrubSpeedTier.HALF, ScrubbingPolicy.resolveTier(-90f))
        assertEquals(ScrubSpeedTier.FINE, ScrubbingPolicy.resolveTier(104.1f))
        assertEquals(ScrubSpeedTier.FINE, ScrubbingPolicy.resolveTier(-180f))

        assertEquals(1.0f, ScrubSpeedTier.FULL.multiplier, 0.0001f)
        assertEquals(0.5f, ScrubSpeedTier.HALF.multiplier, 0.0001f)
        assertEquals(0.25f, ScrubSpeedTier.FINE.multiplier, 0.0001f)

        // 10% drag across a 100s track scales accurately by tier
        assertEquals(60_000L, ScrubbingPolicy.applyIncrementalDelta(50_000L, 0.1f, 0L, 100_000L, ScrubSpeedTier.FULL))
        assertEquals(55_000L, ScrubbingPolicy.applyIncrementalDelta(50_000L, 0.1f, 0L, 100_000L, ScrubSpeedTier.HALF))
        assertEquals(52_500L, ScrubbingPolicy.applyIncrementalDelta(50_000L, 0.1f, 0L, 100_000L, ScrubSpeedTier.FINE))

        // Clamps strictly to trim bounds
        assertEquals(10_000L, ScrubbingPolicy.applyIncrementalDelta(12_000L, -0.5f, 10_000L, 100_000L, ScrubSpeedTier.FULL))
        assertEquals(100_000L, ScrubbingPolicy.applyIncrementalDelta(95_000L, 0.5f, 10_000L, 100_000L, ScrubSpeedTier.FULL))
    }

    @Test
    fun lyricVisualPolicyComputesDepthBlurManualAndReducedMotion() {
        val d0 = LyricVisualPolicy.styleForDistance(0, isManualScrolling = false, reducedMotion = false)
        val d1 = LyricVisualPolicy.styleForDistance(1, isManualScrolling = false, reducedMotion = false)
        val d2 = LyricVisualPolicy.styleForDistance(-2, isManualScrolling = false, reducedMotion = false)
        val d3 = LyricVisualPolicy.styleForDistance(4, isManualScrolling = false, reducedMotion = false)

        assertEquals(1.0f, d0.scale, 0.001f)
        assertEquals(1.0f, d0.alpha, 0.001f)
        assertEquals(0f, d0.blurDp, 0.001f)
        assertTrue(d0.scale > d1.scale && d1.scale > d2.scale && d2.scale > d3.scale)
        assertTrue(d0.alpha > d1.alpha && d1.alpha > d2.alpha && d2.alpha > d3.alpha)
        assertTrue(d0.blurDp < d1.blurDp && d1.blurDp < d2.blurDp && d2.blurDp < d3.blurDp)

        // Manual scrolling clears blur and lifts readability of nearby lines
        val manualFar = LyricVisualPolicy.styleForDistance(3, isManualScrolling = true, reducedMotion = false)
        assertEquals(0f, manualFar.blurDp, 0.001f)
        assertEquals(0.72f, manualFar.alpha, 0.001f)

        // Reduced motion removes scale & blur while keeping opacity hierarchy
        val reducedFar = LyricVisualPolicy.styleForDistance(2, isManualScrolling = false, reducedMotion = true)
        assertEquals(1.0f, reducedFar.scale, 0.001f)
        assertEquals(0f, reducedFar.blurDp, 0.001f)
        assertEquals(0.34f, reducedFar.alpha, 0.001f)
    }

    @Test
    fun lyricStageStateClassifiesAllSixStates() {
        assertEquals(
            LyricStageState.LOADING,
            resolveLyricStageState(emptyList(), "", isLoadingWindow = true),
        )
        assertEquals(
            LyricStageState.EMPTY,
            resolveLyricStageState(emptyList(), "none", isLoadingWindow = true),
        )
        assertEquals(
            LyricStageState.ERROR,
            resolveLyricStageState(emptyList(), "error", isLoadingWindow = false),
        )
        assertEquals(
            LyricStageState.INSTRUMENTAL,
            resolveLyricStageState(listOf(LyricLineItem(0.0, "纯音乐，请欣赏")), "netease", isLoadingWindow = false),
        )
        assertEquals(
            LyricStageState.PLAIN_TEXT,
            resolveLyricStageState(
                listOf(LyricLineItem(0.0, "第一行"), LyricLineItem(0.0, "第二行")),
                "custom",
                isLoadingWindow = false,
            ),
        )
        assertEquals(
            LyricStageState.SYNCED,
            resolveLyricStageState(
                listOf(LyricLineItem(1.2, "Line 1"), LyricLineItem(5.4, "Line 2")),
                "netease",
                isLoadingWindow = false,
            ),
        )
    }

    @Test
    fun playerOverlayAndQueueReorderPoliciesBehaveDeterministically() {
        assertEquals(0f, PlayerOverlayPolicy.expansionFraction(1000f, 1000f), 0.001f)
        assertEquals(0.5f, PlayerOverlayPolicy.expansionFraction(500f, 1000f), 0.001f)
        assertEquals(1f, PlayerOverlayPolicy.expansionFraction(0f, 1000f), 0.001f)
        assertEquals(1f, PlayerOverlayPolicy.backgroundScale(1f, reducedMotion = true), 0.001f)
        assertEquals(0.95f, PlayerOverlayPolicy.backgroundScale(1f, reducedMotion = false), 0.001f)
        assertEquals(0f, PlayerOverlayPolicy.miniPlayerFadeAlpha(0.25f), 0.001f)
        assertEquals(0f, PlayerOverlayPolicy.fullPlayerContentAlpha(0.25f), 0.001f)
        assertEquals(1f, PlayerOverlayPolicy.fullPlayerContentAlpha(1f), 0.001f)

        assertEquals(2, QueueReorderPolicy.computeTargetIndex(1, 90f, 160f, 5))
        assertEquals(0, QueueReorderPolicy.computeTargetIndex(1, -90f, 160f, 5))
        assertEquals(1, QueueReorderPolicy.computeTargetIndex(1, 40f, 160f, 5))
        assertEquals(0, QueueReorderPolicy.computeTargetIndex(0, -120f, 160f, 5))
        assertEquals(4, QueueReorderPolicy.computeTargetIndex(4, 120f, 160f, 5))
    }
}
