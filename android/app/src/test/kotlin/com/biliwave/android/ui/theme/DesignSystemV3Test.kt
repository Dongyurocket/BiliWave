package com.biliwave.android.ui.theme

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.biliwave.android.ui.components.BiliWavePlayIconOpticalOffsetX
import com.biliwave.android.ui.components.SwipeMath
import com.biliwave.android.ui.components.SwipeRowCoordinator
import com.biliwave.android.ui.components.UndoBannerState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignSystemV3Test {

    @After
    fun tearDown() {
        ArtworkAmbientExtractor.clearCache()
    }

    private fun assertContrastAtLeast(label: String, fg: Color, bg: Color, minRatio: Double) {
        val ratio = wcagContrastRatio(fg, bg)
        assertTrue(
            "$label contrast too low: expected >= $minRatio, got ${"%.2f".format(ratio)}",
            ratio >= minRatio,
        )
    }

    @Test
    fun warmObsidianAndPorcelainMaintainDistinctFourTierSurfaceHierarchy() {
        // Dark Warm Obsidian: strictly ascending luminance from L0 canvas to L3 active thumb.
        val d = DarkExtendedColors
        assertEquals(Color(0xFF09090C), d.bgCanvas)
        assertTrue(wcagRelativeLuminance(d.bgCanvas) < wcagRelativeLuminance(d.surfaceBase))
        assertTrue(wcagRelativeLuminance(d.surfaceBase) < wcagRelativeLuminance(d.surfaceRecessed))
        assertTrue(wcagRelativeLuminance(d.surfaceRecessed) < wcagRelativeLuminance(d.surfaceElevated))
        assertTrue(wcagRelativeLuminance(d.surfaceElevated) < wcagRelativeLuminance(d.surfaceFloating.copy(alpha = 1f)))
        assertTrue(wcagRelativeLuminance(d.surfaceFloating.copy(alpha = 1f)) < wcagRelativeLuminance(d.surfaceActiveThumb))

        // Light Porcelain: fixes SurfaceBaseLight == SurfaceElevatedLight collapse.
        val l = LightExtendedColors
        assertEquals(Color(0xFFF3F4F6), l.bgCanvas)
        assertEquals(Color(0xFFFFFFFF), l.surfaceBase)
        assertEquals(Color(0xFFFAFBFD), l.surfaceElevated)
        assertNotEquals(l.surfaceBase, l.surfaceElevated)
        assertNotEquals(l.bgCanvas, l.surfaceBase)
        assertNotEquals(l.bgCanvas, l.surfaceRecessed)
        assertNotEquals(l.surfaceElevated, l.surfaceRecessed)

        // 3-tier semantic scrims strictly ascend in opacity.
        assertTrue(d.scrimLight.alpha < d.scrimMedium.alpha)
        assertTrue(d.scrimMedium.alpha < d.scrimStrong.alpha)

        // Radius Xxs and optical play offset constants exist.
        assertEquals(6.dp, BiliWaveRadius.Xxs)
        assertTrue(BiliWavePlayIconOpticalOffsetX > 0.dp)
    }

    @Test
    fun errorFillNavSelectedAndAllStaticPairsMeetWcagAA() {
        for ((name, p) in listOf("dark" to DarkExtendedColors, "light" to LightExtendedColors)) {
            assertEquals(Color(0xFFDC2626), p.errorFill)
            assertEquals(Color.White, p.onErrorFill)
            assertContrastAtLeast("$name errorFill", p.onErrorFill, p.errorFill, 4.8)
            assertContrastAtLeast("$name brandPrimaryFill", p.onBrandPrimaryFill, p.brandPrimaryFill, 4.5)
            assertContrastAtLeast("$name navSelectedContent on brandSoftContainer", p.navSelectedContent, p.brandSoftContainer, 4.5)
            assertContrastAtLeast("$name brandPrimary on brandSoftContainer", p.brandPrimary, p.brandSoftContainer, 4.5)
            assertContrastAtLeast("$name onSurfaceFloating on surfaceFloating", p.onSurfaceFloating, p.surfaceFloating.copy(alpha = 1f), 4.5)
            assertContrastAtLeast("$name accentError on surfaceBase", p.accentError, p.surfaceBase, 4.5)
        }
    }

    @Test
    fun dynamicDarkAndLightPreserveTextMutedLuminanceOrderingAndMeetWcagAA() {
        val dynamicDark = resolveExtendedColors(
            colorScheme = darkColorScheme(
                primary = Color(0xFF80D8FF),
                onPrimary = Color(0xFF003547),
                primaryContainer = Color(0xFF004D65),
                onPrimaryContainer = Color(0xFFC5E7FF),
                surface = Color(0xFF101417),
                surfaceContainerLow = Color(0xFF181C20),
                surfaceContainer = Color(0xFF1C2024),
                surfaceContainerHigh = Color(0xFF262B2F),
                surfaceContainerHighest = Color(0xFF31353A),
                onSurface = Color(0xFFE0E3E8),
                onSurfaceVariant = Color(0xFFC1C7CE),
            ),
            darkTheme = true,
            dynamicColor = true,
        )

        val darkL1 = wcagRelativeLuminance(dynamicDark.textPrimary)
        val darkL2 = wcagRelativeLuminance(dynamicDark.textSecondary)
        val darkL3 = wcagRelativeLuminance(dynamicDark.textMuted)
        assertTrue(
            "Dynamic dark luminance order violated: primary=$darkL1, secondary=$darkL2, muted=$darkL3",
            darkL1 > darkL2 && darkL2 > darkL3,
        )
        assertContrastAtLeast("dynamic dark textPrimary on elevated", dynamicDark.textPrimary, dynamicDark.surfaceElevated, 4.5)
        assertContrastAtLeast("dynamic dark textSecondary on elevated", dynamicDark.textSecondary, dynamicDark.surfaceElevated, 4.5)
        assertContrastAtLeast("dynamic dark textMuted on elevated", dynamicDark.textMuted, dynamicDark.surfaceElevated, 4.5)
        assertContrastAtLeast("dynamic dark errorFill", dynamicDark.onErrorFill, dynamicDark.errorFill, 4.8)
        assertContrastAtLeast("dynamic dark navSelected", dynamicDark.navSelectedContent, dynamicDark.brandSoftContainer, 4.5)

        val dynamicLight = resolveExtendedColors(
            colorScheme = lightColorScheme(
                primary = Color(0xFF00658E),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFC8E6FF),
                onPrimaryContainer = Color(0xFF001E2E),
                surface = Color(0xFFF7F9FC),
                surfaceContainerLow = Color(0xFFF1F4F9),
                surfaceContainer = Color(0xFFEBEEF3),
                surfaceContainerHigh = Color(0xFFE5E8EE),
                surfaceContainerHighest = Color(0xFFDFE3E8),
                onSurface = Color(0xFF181C20),
                onSurfaceVariant = Color(0xFF42474E),
                inverseSurface = Color(0xFF2D3135),
                inverseOnSurface = Color(0xFFEFF1F5),
            ),
            darkTheme = false,
            dynamicColor = true,
        )

        val lightL1 = wcagRelativeLuminance(dynamicLight.textPrimary)
        val lightL2 = wcagRelativeLuminance(dynamicLight.textSecondary)
        val lightL3 = wcagRelativeLuminance(dynamicLight.textMuted)
        assertTrue(
            "Dynamic light luminance order violated: primary=$lightL1, secondary=$lightL2, muted=$lightL3",
            lightL1 < lightL2 && lightL2 < lightL3,
        )
        assertContrastAtLeast("dynamic light textPrimary on elevated", dynamicLight.textPrimary, dynamicLight.surfaceElevated, 4.5)
        assertContrastAtLeast("dynamic light textSecondary on elevated", dynamicLight.textSecondary, dynamicLight.surfaceElevated, 4.5)
        assertContrastAtLeast("dynamic light textMuted on elevated", dynamicLight.textMuted, dynamicLight.surfaceElevated, 4.5)
        assertContrastAtLeast("dynamic light floating", dynamicLight.onSurfaceFloating, dynamicLight.surfaceFloating.copy(alpha = 1f), 4.5)
        assertContrastAtLeast("dynamic light errorFill", dynamicLight.onErrorFill, dynamicLight.errorFill, 4.8)
        assertContrastAtLeast("dynamic light navSelected", dynamicLight.navSelectedContent, dynamicLight.brandSoftContainer, 4.5)
    }

    @Test
    fun artworkAmbientExtractorClampsExtremeColorsAndGuaranteesSevenToOneContrast() {
        // Pure white, pure black, and mid-gray fall back to calm neutral ambient palettes.
        val achromaticCases = listOf(
            "pure white" to 0xFFFFFFFF.toInt(),
            "pure black" to 0xFF000000.toInt(),
            "neutral gray" to 0xFF808080.toInt(),
        )
        for ((name, argb) in achromaticCases) {
            val pair = ArtworkAmbientExtractor.extractFromPixels(IntArray(24 * 24) { argb })
            assertTrue("$name should trigger neutral fallback", pair.isNeutralFallback)
            assertContrastAtLeast("$name dark top vs textPrimary", DarkTextPrimary, pair.dark.top, 7.0)
            assertContrastAtLeast("$name light top vs textPrimary", LightTextPrimary, pair.light.top, 7.0)
        }

        // High-saturation primary & secondary colors must stay inside safe HSL envelopes with >= 7:1 contrast.
        val saturatedCases = listOf(
            "pure red" to 0xFFFF0000.toInt(),
            "pure green" to 0xFF00FF00.toInt(),
            "pure blue" to 0xFF0000FF.toInt(),
            "pure yellow" to 0xFFFFFF00.toInt(),
            "pure cyan" to 0xFF00FFFF.toInt(),
            "pure magenta" to 0xFFFF00FF.toInt(),
        )
        for ((name, argb) in saturatedCases) {
            val pair = ArtworkAmbientExtractor.extractFromPixels(IntArray(24 * 24) { argb })
            assertFalse("$name should extract chromatic ambient", pair.isNeutralFallback)

            val darkTopHsl = ArtworkAmbientExtractor.colorToHsl(pair.dark.top)
            assertTrue("$name dark L=${darkTopHsl.l} out of [0.10, 0.22]", darkTopHsl.l in 0.10f..0.22f)
            assertTrue("$name dark S=${darkTopHsl.s} exceeds 0.45", darkTopHsl.s <= 0.45f)
            assertContrastAtLeast("$name dark top vs DarkTextPrimary", DarkTextPrimary, pair.dark.top, 7.0)
            assertContrastAtLeast("$name dark top vs White", Color.White, pair.dark.top, 7.0)

            val lightTopHsl = ArtworkAmbientExtractor.colorToHsl(pair.light.top)
            assertTrue("$name light L=${lightTopHsl.l} out of [0.91, 0.96]", lightTopHsl.l in 0.91f..0.96f)
            assertTrue("$name light S=${lightTopHsl.s} exceeds 0.22", lightTopHsl.s <= 0.22f)
            assertContrastAtLeast("$name light top vs LightTextPrimary", LightTextPrimary, pair.light.top, 7.0)
            assertContrastAtLeast("$name light top vs Black", Color.Black, pair.light.top, 7.0)
        }

        // Full 360-degree hue sweep at maximum saturation and bright lightness.
        for (hue in 0 until 360 step 10) {
            val clamped = ArtworkAmbientExtractor.clampToAmbientPair(HslColor(h = hue.toFloat(), s = 1f, l = 0.85f))
            assertContrastAtLeast("hue=$hue dark top", DarkTextPrimary, clamped.dark.top, 7.0)
            assertContrastAtLeast("hue=$hue light top", LightTextPrimary, clamped.light.top, 7.0)
        }
    }

    @Test
    fun artworkAmbientExtractorLru32CacheEvictsLeastRecentlyUsedEntries() {
        ArtworkAmbientExtractor.clearCache()
        for (i in 1..32) {
            val pair = ArtworkAmbientExtractor.clampToAmbientPair(HslColor((i * 10f) % 360f, 0.8f, 0.5f))
            ArtworkAmbientExtractor.putCached("cover_$i", pair)
        }
        assertEquals(32, ArtworkAmbientExtractor.cacheSize())

        // Touch cover_1 so it becomes MRU; cover_2 becomes LRU.
        assertNotNull(ArtworkAmbientExtractor.getCached("cover_1"))

        val extra = ArtworkAmbientExtractor.clampToAmbientPair(HslColor(210f, 0.8f, 0.5f))
        ArtworkAmbientExtractor.putCached("cover_33", extra)

        assertEquals(32, ArtworkAmbientExtractor.cacheSize())
        assertNotNull("MRU cover_1 must survive eviction", ArtworkAmbientExtractor.getCached("cover_1"))
        assertNull("LRU cover_2 must be evicted", ArtworkAmbientExtractor.getCached("cover_2"))
        assertNotNull("Newly inserted cover_33 must be cached", ArtworkAmbientExtractor.getCached("cover_33"))
    }

    @Test
    fun motionTokensDegradeCleanlyUnderReducedMotion() {
        assertTrue(isReducedMotionScale(0f))
        assertTrue(isReducedMotionScale(-0.5f))
        assertFalse(isReducedMotionScale(0.5f))
        assertFalse(isReducedMotionScale(1f))

        assertTrue(BiliWaveMotion.spatialExpressiveSpec<Float>(reducedMotion = false) is SpringSpec)
        assertTrue(BiliWaveMotion.spatialExpressiveSpec<Float>(reducedMotion = true) is TweenSpec)

        assertTrue(BiliWaveMotion.spatialSnappySpec<Float>(reducedMotion = false) is SpringSpec)
        assertTrue(BiliWaveMotion.spatialSnappySpec<Float>(reducedMotion = true) is TweenSpec)

        assertTrue(BiliWaveMotion.spatialGentleSpec<Float>(reducedMotion = false) is SpringSpec)
        assertTrue(BiliWaveMotion.spatialGentleSpec<Float>(reducedMotion = true) is TweenSpec)

        assertTrue(BiliWaveMotion.tactileBounceSpec<Float>(reducedMotion = false) is SpringSpec)
        assertTrue(BiliWaveMotion.tactileBounceSpec<Float>(reducedMotion = true) is TweenSpec)

        assertTrue(BiliWaveMotion.scrubExpandSpec<Float>(reducedMotion = false) is SpringSpec)
        assertTrue(BiliWaveMotion.scrubExpandSpec<Float>(reducedMotion = true) is TweenSpec)

        assertTrue(BiliWaveMotion.pressMicroSpec<Float>(pressed = true, reducedMotion = false) is SpringSpec)
        assertTrue(BiliWaveMotion.pressMicroSpec<Float>(pressed = true, reducedMotion = true) is SnapSpec)
        assertTrue(BiliWaveMotion.pressTargetScale(pressed = true, reducedMotion = false) < 1f)
        assertEquals(1f, BiliWaveMotion.pressTargetScale(pressed = true, reducedMotion = true), 0f)

        assertTrue(BiliWaveMotion.shouldRunInfiniteAnimation(reducedMotion = false, active = true))
        assertFalse(BiliWaveMotion.shouldRunInfiniteAnimation(reducedMotion = false, active = false))
        assertFalse(BiliWaveMotion.shouldRunInfiniteAnimation(reducedMotion = true, active = true))
    }

    @Test
    fun hapticsDegradeAcrossApi26To35WithoutMisusingLongPress() {
        // Tier 0 is always silent.
        for (sdk in listOf(26, 27, 30, 34, 35)) {
            assertNull(BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.SILENT, sdk))
        }

        // Tier 1: MicroTick never falls back to LONG_PRESS.
        assertEquals(
            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.MICRO_TICK, Build.VERSION_CODES.UPSIDE_DOWN_CAKE),
        )
        assertEquals(
            HapticFeedbackConstants.TEXT_HANDLE_MOVE,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.MICRO_TICK, Build.VERSION_CODES.R),
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.MICRO_TICK, Build.VERSION_CODES.O),
        )

        // Tier 2: CrispClick & Toggle.
        assertEquals(
            HapticFeedbackConstants.TOGGLE_ON,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.TOGGLE_ON, 34),
        )
        assertEquals(
            HapticFeedbackConstants.TOGGLE_OFF,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.TOGGLE_OFF, 34),
        )
        assertEquals(
            HapticFeedbackConstants.CONFIRM,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.CRISP_CLICK, 30),
        )
        assertEquals(
            HapticFeedbackConstants.CONTEXT_CLICK,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.CRISP_CLICK, 26),
        )

        // Tier 3: Threshold activate/deactivate never use LONG_PRESS.
        assertEquals(
            HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.THRESHOLD_ACTIVATE, 34),
        )
        assertEquals(
            HapticFeedbackConstants.TEXT_HANDLE_MOVE,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.THRESHOLD_ACTIVATE, 30),
        )
        assertEquals(
            HapticFeedbackConstants.KEYBOARD_TAP,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.THRESHOLD_ACTIVATE, 26),
        )
        assertEquals(
            HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.THRESHOLD_DEACTIVATE, 34),
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.THRESHOLD_DEACTIVATE, 26),
        )

        // Tier 4: Heavy confirm & error reject.
        assertEquals(
            HapticFeedbackConstants.DRAG_START,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.HEAVY_CONFIRM, 34),
        )
        assertEquals(
            HapticFeedbackConstants.CONFIRM,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.HEAVY_CONFIRM, 30),
        )
        assertEquals(
            HapticFeedbackConstants.REJECT,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.ERROR_REJECT, 30),
        )
        assertEquals(
            HapticFeedbackConstants.LONG_PRESS,
            BiliWaveHaptics.resolvePlatformConstant(BiliWaveHapticEffect.ERROR_REJECT, 26),
        )
    }

    @Test
    fun swipeRowEdgeExclusionCoordinatorAndUndoBannerContract() {
        assertEquals(28.dp, SwipeMath.edgeExclusionZone)
        val widthPx = 1080
        val density = 3f
        val edgePx = SwipeMath.edgeExclusionZone.value * density // 84px

        // Left & right 28dp edges are excluded to yield to Android system edge-back.
        assertTrue(SwipeMath.isInEdgeExclusionZone(0f, widthPx, edgePx))
        assertTrue(SwipeMath.isInEdgeExclusionZone(edgePx - 0.5f, widthPx, edgePx))
        assertTrue(SwipeMath.isInEdgeExclusionZone(widthPx - edgePx + 0.5f, widthPx, edgePx))
        assertTrue(SwipeMath.isInEdgeExclusionZone(widthPx.toFloat(), widthPx, edgePx))

        // Interior touches remain eligible for row swipe.
        assertFalse(SwipeMath.isInEdgeExclusionZone(edgePx, widthPx, edgePx))
        assertFalse(SwipeMath.isInEdgeExclusionZone(widthPx / 2f, widthPx, edgePx))
        assertFalse(SwipeMath.isInEdgeExclusionZone(widthPx - edgePx, widthPx, edgePx))

        // Coordinator enforces single-row mutual exclusion.
        val coordinator = SwipeRowCoordinator()
        assertNull(coordinator.activeRowKey)
        coordinator.claim("row_1")
        assertEquals("row_1", coordinator.activeRowKey)
        coordinator.claim("row_2")
        assertEquals("row_2", coordinator.activeRowKey)
        coordinator.release("row_1")
        assertEquals("row_2", coordinator.activeRowKey)
        coordinator.release("row_2")
        assertNull(coordinator.activeRowKey)
        coordinator.claim("row_3")
        coordinator.resetAll()
        assertNull(coordinator.activeRowKey)

        // UndoBannerState defaults to 5-second safety net.
        val undo = UndoBannerState(id = 1L, message = "已移出播放队列")
        assertEquals(5_000L, undo.durationMs)
        assertEquals("撤销", undo.actionLabel)
    }
}
