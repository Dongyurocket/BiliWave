package com.biliwave.android.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.biliwave.android.ui.screens.shouldResetImportDialogState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class TactileDepthThemeAndUiTest {

    private fun linearizeChannel(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double {
        val r = linearizeChannel(color.red)
        val g = linearizeChannel(color.green)
        val b = linearizeChannel(color.blue)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** Composites [fg] over opaque [bg] when alpha < 1f, then returns WCAG 2.1 contrast ratio. */
    private fun contrastRatio(fg: Color, bg: Color): Double {
        val alpha = fg.alpha.coerceIn(0f, 1f)
        val compFg = if (alpha < 1f) {
            Color(
                red = fg.red * alpha + bg.red * (1f - alpha),
                green = fg.green * alpha + bg.green * (1f - alpha),
                blue = fg.blue * alpha + bg.blue * (1f - alpha),
                alpha = 1f,
            )
        } else {
            fg
        }
        val compBg = if (bg.alpha < 1f) bg.copy(alpha = 1f) else bg
        val l1 = relativeLuminance(compFg)
        val l2 = relativeLuminance(compBg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun assertWcagAA(label: String, fg: Color, bg: Color, minRatio: Double = 4.5) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label failed WCAG AA contrast: expected >= $minRatio, actual = ${"%.2f".format(ratio)}",
            ratio >= minRatio,
        )
    }

    @Test
    fun darkPaletteMeetsWcagAaContrastAndHighOpacityFloatingSurface() {
        val p = DarkExtendedColors
        assertTrue("Dark Toast surfaceFloating must be >= 94% opaque to prevent bleed-through", p.surfaceFloating.alpha >= 0.94f)
        assertTrue("Dark NavBar must be >= 95% opaque", p.navBarContainer.alpha >= 0.95f)

        val surfaces = listOf(
            "bgCanvas" to p.bgCanvas,
            "surfaceBase" to p.surfaceBase,
            "surfaceElevated" to p.surfaceElevated,
            "surfaceSubtle" to p.surfaceSubtle,
            "surfaceRecessed" to p.surfaceRecessed,
            "surfaceFloating" to p.surfaceFloating.copy(alpha = 1f),
        )
        surfaces.forEach { (name, bg) ->
            assertWcagAA("dark textPrimary on $name", p.textPrimary, bg)
            assertWcagAA("dark textSecondary on $name", p.textSecondary, bg)
            assertWcagAA("dark textMuted on $name", p.textMuted, bg)
        }

        assertWcagAA("dark onSurfaceFloating on surfaceFloating", p.onSurfaceFloating, p.surfaceFloating.copy(alpha = 1f))
        assertWcagAA("dark white on brandPrimaryFill", Color.White, p.brandPrimaryFill)
        assertWcagAA("dark onErrorFill on errorFill", p.onErrorFill, p.errorFill)
        assertWcagAA("dark onBrandSoft on brandSoftContainer", p.onBrandSoft, p.brandSoftContainer)
        assertWcagAA("dark navSelectedContent on brandSoftContainer", p.navSelectedContent, p.brandSoftContainer)
        assertWcagAA("dark onInfoSoft on infoSoftContainer", p.onInfoSoft, p.infoSoftContainer)
        assertWcagAA("dark onVioletSoft on violetSoftContainer", p.onVioletSoft, p.violetSoftContainer)
        assertWcagAA("dark onSuccessSoft on successSoftContainer", p.onSuccessSoft, p.successSoftContainer)
        assertWcagAA("dark accentInfo on surfaceBase", p.accentInfo, p.surfaceBase)
        assertWcagAA("dark accentSuccess on surfaceBase", p.accentSuccess, p.surfaceBase)
        assertWcagAA("dark accentWarning on surfaceBase", p.accentWarning, p.surfaceBase)
        assertWcagAA("dark accentError on surfaceBase", p.accentError, p.surfaceBase)
    }

    @Test
    fun lightPaletteMeetsWcagAaContrastAndHighOpacityFloatingSurface() {
        val p = LightExtendedColors
        assertTrue("Light Toast surfaceFloating must be >= 94% opaque", p.surfaceFloating.alpha >= 0.94f)
        assertTrue("Light NavBar must be >= 95% opaque", p.navBarContainer.alpha >= 0.95f)
        assertNotEquals("Light surfaceBase and surfaceElevated must remain distinct", p.surfaceBase, p.surfaceElevated)

        val surfaces = listOf(
            "bgCanvas" to p.bgCanvas,
            "surfaceBase" to p.surfaceBase,
            "surfaceElevated" to p.surfaceElevated,
            "surfaceSubtle" to p.surfaceSubtle,
            "surfaceRecessed" to p.surfaceRecessed,
        )
        surfaces.forEach { (name, bg) ->
            assertWcagAA("light textPrimary on $name", p.textPrimary, bg)
            assertWcagAA("light textSecondary on $name", p.textSecondary, bg)
            assertWcagAA("light textMuted on $name", p.textMuted, bg)
        }

        // Porcelain 3.0 uses an inverted dark ink floating pill with high-contrast light text.
        assertWcagAA("light onSurfaceFloating on inverted surfaceFloating", p.onSurfaceFloating, p.surfaceFloating.copy(alpha = 1f), minRatio = 7.0)
        assertWcagAA("light white on brandPrimaryFill", Color.White, p.brandPrimaryFill)
        assertWcagAA("light onErrorFill on errorFill", p.onErrorFill, p.errorFill)
        assertWcagAA("light onBrandSoft on brandSoftContainer", p.onBrandSoft, p.brandSoftContainer)
        assertWcagAA("light navSelectedContent on brandSoftContainer", p.navSelectedContent, p.brandSoftContainer)
        assertWcagAA("light onInfoSoft on infoSoftContainer", p.onInfoSoft, p.infoSoftContainer)
        assertWcagAA("light onVioletSoft on violetSoftContainer", p.onVioletSoft, p.violetSoftContainer)
        assertWcagAA("light onSuccessSoft on successSoftContainer", p.onSuccessSoft, p.successSoftContainer)
        assertWcagAA("light accentInfo on surfaceBase", p.accentInfo, p.surfaceBase)
        assertWcagAA("light accentSuccess on surfaceBase", p.accentSuccess, p.surfaceBase)
        assertWcagAA("light accentWarning on surfaceBase", p.accentWarning, p.surfaceBase)
        assertWcagAA("light accentError on surfaceBase", p.accentError, p.surfaceBase)
    }

    @Test
    fun dynamicColorDerivesAllSurfacesGradientsAndNavBarWithoutHardcodedPink() {
        val greenDarkScheme = darkColorScheme(
            primary = Color(0xFF4ADE80),
            primaryContainer = Color(0xFF14532D),
            onPrimaryContainer = Color(0xFFDCFCE7),
            secondary = Color(0xFF38BDF8),
            secondaryContainer = Color(0xFF0C4A6E),
            onSecondaryContainer = Color(0xFFE0F2FE),
            background = Color(0xFF09120C),
            surface = Color(0xFF0D1710),
            surfaceContainerLow = Color(0xFF121E15),
            surfaceContainer = Color(0xFF17251A),
            surfaceContainerHigh = Color(0xFF1D2E21),
            surfaceContainerHighest = Color(0xFF243829),
        )
        val derivedDark = resolveExtendedColors(greenDarkScheme, darkTheme = true, dynamicColor = true)
        assertEquals(greenDarkScheme.surface, derivedDark.bgCanvas)
        assertEquals(greenDarkScheme.surfaceContainerLow, derivedDark.surfaceBase)
        assertEquals(greenDarkScheme.surfaceContainerHigh, derivedDark.surfaceElevated)
        assertEquals(greenDarkScheme.primary, derivedDark.brandPrimary)
        assertEquals(greenDarkScheme.primaryContainer, derivedDark.brandSoftContainer)
        assertEquals(greenDarkScheme.onPrimaryContainer, derivedDark.onBrandSoft)
        assertEquals(greenDarkScheme.surfaceContainerLow.copy(alpha = 0.98f), derivedDark.navBarContainer)
        assertNotEquals(DarkExtendedColors.screenGradient, derivedDark.screenGradient)
        assertNotEquals(DarkExtendedColors.playerGradient, derivedDark.playerGradient)
        assertFalse(derivedDark.playerGradient.contains(DarkExtendedColors.playerGradient.first()))

        val amberLightScheme = lightColorScheme(
            primary = Color(0xFFB45309),
            primaryContainer = Color(0xFFFEF3C7),
            onPrimaryContainer = Color(0xFF78350F),
            secondary = Color(0xFF0369A1),
            secondaryContainer = Color(0xFFE0F2FE),
            onSecondaryContainer = Color(0xFF0C4A6E),
            background = Color(0xFFFFFBF5),
            surface = Color(0xFFFFFBF5),
            surfaceContainerLow = Color(0xFFFAF4EA),
            surfaceContainer = Color(0xFFF3EBDD),
            surfaceContainerHigh = Color(0xFFECE2D0),
            surfaceContainerHighest = Color(0xFFE5D8C2),
        )
        val derivedLight = resolveExtendedColors(amberLightScheme, darkTheme = false, dynamicColor = true)
        assertEquals(amberLightScheme.surface, derivedLight.bgCanvas)
        assertEquals(amberLightScheme.surfaceContainerLow, derivedLight.surfaceBase)
        assertEquals(amberLightScheme.primary, derivedLight.brandPrimary)
        assertEquals(amberLightScheme.primaryContainer, derivedLight.brandSoftContainer)
        assertNotEquals(LightExtendedColors.screenGradient, derivedLight.screenGradient)
        assertNotEquals(LightExtendedColors.playerGradient, derivedLight.playerGradient)
        assertNotEquals(LightExtendedColors.navBarContainer, derivedLight.navBarContainer)
    }

    @Test
    fun typographyDefinesCalibratedScaleAndTabularNumericStyles() {
        assertEquals(28f, BiliWaveTypography.headlineLarge.fontSize.value, 0.01f)
        assertEquals(24f, BiliWaveTypography.headlineMedium.fontSize.value, 0.01f)
        assertEquals(21f, BiliWaveTypography.titleLarge.fontSize.value, 0.01f)
        assertEquals(16f, BiliWaveTypography.titleMedium.fontSize.value, 0.01f)
        assertEquals(14.5f, BiliWaveTypography.titleSmall.fontSize.value, 0.01f)
        assertEquals(15f, BiliWaveTypography.bodyLarge.fontSize.value, 0.01f)
        assertEquals(13.5f, BiliWaveTypography.bodyMedium.fontSize.value, 0.01f)
        assertEquals(12f, BiliWaveTypography.bodySmall.fontSize.value, 0.01f)
        assertEquals(13.5f, BiliWaveTypography.labelLarge.fontSize.value, 0.01f)
        assertEquals(12f, BiliWaveTypography.labelMedium.fontSize.value, 0.01f)
        assertEquals(11f, BiliWaveTypography.labelSmall.fontSize.value, 0.01f)
        assertEquals("tnum", BiliWaveTextStyles.numericLabel.fontFeatureSettings)
        assertEquals("tnum", BiliWaveTextStyles.numericLabelSmall.fontFeatureSettings)
        assertEquals(BiliWaveTextStyles.lyricActive.fontSize, BiliWaveTextStyles.lyricInactive.fontSize)
        assertEquals(BiliWaveTextStyles.lyricActive.lineHeight, BiliWaveTextStyles.lyricInactive.lineHeight)
    }

    @Test
    fun importBilibiliDialogResetsOnlyOnNewResolveSessionNotRotation() {
        // Fresh resolve session (1L != -1L) triggers initial defaults
        assertTrue(shouldResetImportDialogState(resolveSessionId = 1L, lastAppliedSessionId = -1L, hasCandidates = true))
        // Screen rotation replays same session ID (1L == 1L) -> MUST preserve user edits & selections
        assertFalse(shouldResetImportDialogState(resolveSessionId = 1L, lastAppliedSessionId = 1L, hasCandidates = true))
        // New URL resolve bumps session ID (2L != 1L) -> resets to new candidates
        assertTrue(shouldResetImportDialogState(resolveSessionId = 2L, lastAppliedSessionId = 1L, hasCandidates = true))
        // Empty candidates never triggers candidate reset
        assertFalse(shouldResetImportDialogState(resolveSessionId = 2L, lastAppliedSessionId = 1L, hasCandidates = false))
    }
}
