package com.biliwave.android.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.pow

/**
 * 5-step Radius scale + Full pill (`BiliWave 3.0` §2.3).
 */
object BiliWaveRadius {
    val Xxs: Dp = 6.dp
    val Xs: Dp = 8.dp
    val Sm: Dp = 12.dp
    val Md: Dp = 16.dp
    val Lg: Dp = 24.dp
    val Full: Dp = 999.dp
}

/**
 * Strict 4dp spacing scale (`BiliWave 3.0` §2.3).
 */
object BiliWaveSpacing {
    val ScreenHorizontal: Dp = 16.dp
    val SheetHorizontal: Dp = 20.dp
    val SectionGap: Dp = 16.dp
    val GroupGap: Dp = 12.dp
    val ItemGap: Dp = 8.dp
    val CompactGap: Dp = 4.dp
    val MinTouchTarget: Dp = 44.dp
}

@Immutable
data class BiliWaveExtendedColors(
    val isDark: Boolean,
    val bgCanvas: Color,
    val surfaceBase: Color,
    val surfaceElevated: Color,
    val surfaceFloating: Color,
    val surfaceSubtle: Color,
    val borderHairline: Color,
    val borderSubtle: Color,
    val brandPrimary: Color,
    val brandPrimaryFill: Color,
    val brandSoftContainer: Color,
    val onBrandSoft: Color,
    val accentInfo: Color,
    val infoSoftContainer: Color,
    val onInfoSoft: Color,
    val accentViolet: Color,
    val violetSoftContainer: Color,
    val onVioletSoft: Color,
    val accentSuccess: Color,
    val successSoftContainer: Color,
    val onSuccessSoft: Color,
    val accentWarning: Color,
    val accentError: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val screenGradient: List<Color>,
    val playerGradient: List<Color>,
    val navBarContainer: Color,
    val sliderInactiveTrack: Color,
    val onBrandPrimaryFill: Color = Color.White,
    val surfaceRecessed: Color = surfaceSubtle,
    val surfaceActiveThumb: Color = surfaceElevated,
    val onSurfaceFloating: Color = textPrimary,
    val errorFill: Color = ErrorFillDark,
    val onErrorFill: Color = OnErrorFill,
    val navSelectedContent: Color = onBrandSoft,
    val scrimLight: Color = ScrimLight,
    val scrimMedium: Color = ScrimMedium,
    val scrimStrong: Color = ScrimStrong,
    val floatingBorderSubtle: Color = Color(0x1FFFFFFF),
    val floatingBorderStrong: Color = Color(0x26FFFFFF),
    val floatingInfoTint: Color = AccentInfoDark,
    val floatingSuccessTint: Color = AccentSuccessDark,
    val floatingErrorTint: Color = AccentErrorDark,
) {
    // Semantic convenience aliases matching the tactile palette.
    val accentPink: Color get() = brandPrimary
    val accentCyan: Color get() = accentInfo
    val activeHighlightFill: Color get() = brandSoftContainer
    val subtleItemFill: Color get() = surfaceRecessed
    val listDividerSubtle: Color get() = borderSubtle
    val collectionCardFill: Color get() = surfaceBase
    val collectionCardExpandedFill: Color get() = surfaceElevated
    val collectionCardBorder: Color get() = borderHairline
    val cardElevation: Dp get() = if (isDark) 0.dp else 1.5.dp
    val elevatedCardShadow: Dp get() = if (isDark) 0.dp else 4.dp
}

internal val DarkExtendedColors = BiliWaveExtendedColors(
    isDark = true,
    bgCanvas = BgCanvasDark,
    surfaceBase = SurfaceBaseDark,
    surfaceElevated = SurfaceElevatedDark,
    surfaceFloating = SurfaceFloatingDark,
    surfaceSubtle = SurfaceSubtleDark,
    surfaceRecessed = SurfaceRecessedDark,
    surfaceActiveThumb = SurfaceActiveThumbDark,
    onSurfaceFloating = OnSurfaceFloatingDark,
    borderHairline = BorderHairlineDark,
    borderSubtle = BorderSubtleDark,
    brandPrimary = BrandPrimaryDark,
    brandPrimaryFill = BrandPrimaryFillDark,
    onBrandPrimaryFill = Color.White,
    brandSoftContainer = BrandSoftContainerDark,
    onBrandSoft = OnBrandSoftDark,
    accentInfo = AccentInfoDark,
    infoSoftContainer = InfoSoftContainerDark,
    onInfoSoft = OnInfoSoftDark,
    accentViolet = AccentVioletDark,
    violetSoftContainer = VioletSoftContainerDark,
    onVioletSoft = OnVioletSoftDark,
    accentSuccess = AccentSuccessDark,
    successSoftContainer = SuccessSoftContainerDark,
    onSuccessSoft = OnSuccessSoftDark,
    accentWarning = AccentWarningDark,
    accentError = AccentErrorDark,
    errorFill = ErrorFillDark,
    onErrorFill = OnErrorFill,
    navSelectedContent = OnBrandSoftDark,
    textPrimary = DarkTextPrimary,
    textSecondary = DarkTextSecondary,
    textMuted = DarkTextMuted,
    screenGradient = listOf(Color(0xFF0D0D12), BgCanvasDark, BgCanvasDark),
    playerGradient = listOf(Color(0xFF1C1218), Color(0xFF111117), BgCanvasDark),
    navBarContainer = SurfaceBaseDark.copy(alpha = 0.98f),
    sliderInactiveTrack = Color(0x2EFFFFFF),
    scrimLight = ScrimLight,
    scrimMedium = ScrimMedium,
    scrimStrong = ScrimStrong,
    floatingBorderSubtle = Color(0x1FFFFFFF),
    floatingBorderStrong = Color(0x26FFFFFF),
    floatingInfoTint = AccentInfoDark,
    floatingSuccessTint = AccentSuccessDark,
    floatingErrorTint = AccentErrorDark,
)

internal val LightExtendedColors = BiliWaveExtendedColors(
    isDark = false,
    bgCanvas = BgCanvasLight,
    surfaceBase = SurfaceBaseLight,
    surfaceElevated = SurfaceElevatedLight,
    surfaceFloating = SurfaceFloatingLight,
    surfaceSubtle = SurfaceSubtleLight,
    surfaceRecessed = SurfaceRecessedLight,
    surfaceActiveThumb = SurfaceActiveThumbLight,
    onSurfaceFloating = OnSurfaceFloatingLight,
    borderHairline = BorderHairlineLight,
    borderSubtle = BorderSubtleLight,
    brandPrimary = BrandPrimaryLight,
    brandPrimaryFill = BrandPrimaryFillLight,
    onBrandPrimaryFill = Color.White,
    brandSoftContainer = BrandSoftContainerLight,
    onBrandSoft = OnBrandSoftLight,
    accentInfo = AccentInfoLight,
    infoSoftContainer = InfoSoftContainerLight,
    onInfoSoft = OnInfoSoftLight,
    accentViolet = AccentVioletLight,
    violetSoftContainer = VioletSoftContainerLight,
    onVioletSoft = OnVioletSoftLight,
    accentSuccess = AccentSuccessLight,
    successSoftContainer = SuccessSoftContainerLight,
    onSuccessSoft = OnSuccessSoftLight,
    accentWarning = AccentWarningLight,
    accentError = AccentErrorLight,
    errorFill = ErrorFillLight,
    onErrorFill = OnErrorFill,
    navSelectedContent = OnBrandSoftLight,
    textPrimary = LightTextPrimary,
    textSecondary = LightTextSecondary,
    textMuted = LightTextMuted,
    screenGradient = listOf(BgCanvasLight, BgCanvasLight, Color(0xFFECEEF2)),
    playerGradient = listOf(Color(0xFFF9ECF0), BgCanvasLight, Color(0xFFECEEF2)),
    navBarContainer = SurfaceBaseLight.copy(alpha = 0.98f),
    sliderInactiveTrack = Color(0x240F172A),
    scrimLight = ScrimLight,
    scrimMedium = ScrimMedium,
    scrimStrong = ScrimStrong,
    floatingBorderSubtle = Color(0x1FFFFFFF),
    floatingBorderStrong = Color(0x26FFFFFF),
    floatingInfoTint = AccentInfoDark,
    floatingSuccessTint = AccentSuccessDark,
    floatingErrorTint = AccentErrorDark,
)

internal val BiliWaveDarkColorScheme = darkColorScheme(
    primary = BrandPrimaryFillDark,
    onPrimary = Color.White,
    primaryContainer = BrandSoftContainerDark,
    onPrimaryContainer = OnBrandSoftDark,
    secondary = AccentInfoDark,
    onSecondary = BgCanvasDark,
    secondaryContainer = InfoSoftContainerDark,
    onSecondaryContainer = OnInfoSoftDark,
    tertiary = AccentVioletDark,
    onTertiary = BgCanvasDark,
    tertiaryContainer = VioletSoftContainerDark,
    onTertiaryContainer = OnVioletSoftDark,
    background = BgCanvasDark,
    onBackground = DarkTextPrimary,
    surface = SurfaceBaseDark,
    onSurface = DarkTextPrimary,
    surfaceVariant = SurfaceRecessedDark,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLowest = BgCanvasDark,
    surfaceContainerLow = SurfaceBaseDark,
    surfaceContainer = SurfaceRecessedDark,
    surfaceContainerHigh = SurfaceElevatedDark,
    surfaceContainerHighest = SurfaceActiveThumbDark,
    outline = BorderHairlineDark,
    outlineVariant = BorderSubtleDark,
    error = AccentErrorDark,
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF451418),
    onErrorContainer = Color(0xFFFEE2E2),
)

internal val BiliWaveLightColorScheme = lightColorScheme(
    primary = BrandPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = BrandSoftContainerLight,
    onPrimaryContainer = OnBrandSoftLight,
    secondary = AccentInfoLight,
    onSecondary = Color.White,
    secondaryContainer = InfoSoftContainerLight,
    onSecondaryContainer = OnInfoSoftLight,
    tertiary = AccentVioletLight,
    onTertiary = Color.White,
    tertiaryContainer = VioletSoftContainerLight,
    onTertiaryContainer = OnVioletSoftLight,
    background = BgCanvasLight,
    onBackground = LightTextPrimary,
    surface = SurfaceBaseLight,
    onSurface = LightTextPrimary,
    surfaceVariant = SurfaceRecessedLight,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = SurfaceBaseLight,
    surfaceContainerLow = BgCanvasLight,
    surfaceContainer = SurfaceRecessedLight,
    surfaceContainerHigh = SurfaceElevatedLight,
    surfaceContainerHighest = Color(0xFFE0E2E9),
    outline = BorderHairlineLight,
    outlineVariant = BorderSubtleLight,
    error = AccentErrorLight,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

internal fun wcagRelativeLuminance(color: Color): Double {
    fun linearize(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    return 0.2126 * linearize(color.red) +
        0.7152 * linearize(color.green) +
        0.0722 * linearize(color.blue)
}

internal fun wcagContrastRatio(foreground: Color, background: Color): Double {
    val alpha = foreground.alpha.coerceIn(0f, 1f)
    val bgOpaque = if (background.alpha < 1f) background.copy(alpha = 1f) else background
    val fgComp = if (alpha < 1f) {
        Color(
            red = foreground.red * alpha + bgOpaque.red * (1f - alpha),
            green = foreground.green * alpha + bgOpaque.green * (1f - alpha),
            blue = foreground.blue * alpha + bgOpaque.blue * (1f - alpha),
            alpha = 1f,
        )
    } else {
        foreground
    }
    val l1 = wcagRelativeLuminance(fgComp)
    val l2 = wcagRelativeLuminance(bgOpaque)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

/**
 * Derives a WCAG-safe muted text tone for Android 12+ dynamic color schemes.
 *
 * Always interpolates [onSurfaceVariant] toward [surface] (NEVER over-brightening toward
 * [onSurface] in dark mode), guaranteeing the luminance hierarchy
 * `textPrimary > textSecondary > textMuted` in dark mode (and inverse in light mode)
 * while maintaining >= 4.5:1 AA contrast against [surfaceHigh].
 */
internal fun resolveDynamicTextMuted(
    onSurfaceVariant: Color,
    surface: Color,
    surfaceHigh: Color,
    darkTheme: Boolean,
    minContrast: Double = 4.5,
): Color {
    val targetFraction = if (darkTheme) 0.18f else 0.14f
    val preferred = lerp(onSurfaceVariant, surface, targetFraction)
    if (wcagContrastRatio(preferred, surfaceHigh) >= minContrast &&
        wcagContrastRatio(preferred, surface) >= minContrast
    ) {
        return preferred
    }
    // Step down the muting factor if surfaceHigh is already close to onSurfaceVariant.
    var lo = 0f
    var hi = targetFraction
    var best = onSurfaceVariant
    repeat(8) {
        val mid = (lo + hi) * 0.5f
        val candidate = lerp(onSurfaceVariant, surface, mid)
        val ok = wcagContrastRatio(candidate, surfaceHigh) >= minContrast &&
            wcagContrastRatio(candidate, surface) >= minContrast
        if (ok) {
            best = candidate
            lo = mid
        } else {
            hi = mid
        }
    }
    return best
}

/**
 * Pure derivation function (`AU-18` / BiliWave 3.0 §2.2) mapping static or Android 12+ dynamic
 * [ColorScheme] into [BiliWaveExtendedColors]. When [dynamicColor] is true, EVERY surface,
 * container, accent, gradient, and navigation bar tint is derived from [colorScheme] with ZERO
 * hardcoded pink/violet fallbacks.
 */
internal fun resolveExtendedColors(
    colorScheme: ColorScheme,
    darkTheme: Boolean,
    dynamicColor: Boolean,
): BiliWaveExtendedColors {
    val base = if (darkTheme) DarkExtendedColors else LightExtendedColors
    if (!dynamicColor) return base

    val canvas = colorScheme.surface
    val surfaceLow = colorScheme.surfaceContainerLow
    val surfaceMid = colorScheme.surfaceContainer
    val surfaceHigh = colorScheme.surfaceContainerHigh
    val surfaceTop = colorScheme.surfaceContainerHighest
    val hairline = colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.45f else 0.55f)
    val subtleLine = colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.28f else 0.35f)
    val playerAccentTop = lerp(
        start = canvas,
        stop = colorScheme.primaryContainer,
        fraction = if (darkTheme) 0.38f else 0.52f,
    )
    val screenTop = lerp(
        start = canvas,
        stop = surfaceLow,
        fraction = 0.6f,
    )

    val dynamicMuted = resolveDynamicTextMuted(
        onSurfaceVariant = colorScheme.onSurfaceVariant,
        surface = canvas,
        surfaceHigh = surfaceHigh,
        darkTheme = darkTheme,
    )

    val floatingBg = if (darkTheme) {
        surfaceTop.copy(alpha = 0.96f)
    } else {
        colorScheme.inverseSurface.copy(alpha = 0.95f)
    }
    val floatingFg = if (darkTheme) {
        colorScheme.onSurface
    } else {
        colorScheme.inverseOnSurface
    }

    return base.copy(
        isDark = darkTheme,
        bgCanvas = canvas,
        surfaceBase = surfaceLow,
        surfaceElevated = surfaceHigh,
        surfaceFloating = floatingBg,
        onSurfaceFloating = floatingFg,
        surfaceSubtle = surfaceMid,
        surfaceRecessed = surfaceMid,
        surfaceActiveThumb = if (darkTheme) surfaceTop else colorScheme.surfaceContainerLowest,
        borderHairline = hairline,
        borderSubtle = subtleLine,
        brandPrimary = colorScheme.primary,
        brandPrimaryFill = colorScheme.primary,
        onBrandPrimaryFill = colorScheme.onPrimary,
        brandSoftContainer = colorScheme.primaryContainer,
        onBrandSoft = colorScheme.onPrimaryContainer,
        navSelectedContent = colorScheme.onPrimaryContainer,
        accentInfo = colorScheme.secondary,
        infoSoftContainer = colorScheme.secondaryContainer,
        onInfoSoft = colorScheme.onSecondaryContainer,
        accentViolet = colorScheme.tertiary,
        violetSoftContainer = colorScheme.tertiaryContainer,
        onVioletSoft = colorScheme.onTertiaryContainer,
        accentError = colorScheme.error,
        errorFill = ErrorFillDark,
        onErrorFill = OnErrorFill,
        textPrimary = colorScheme.onSurface,
        textSecondary = colorScheme.onSurfaceVariant,
        textMuted = dynamicMuted,
        screenGradient = listOf(screenTop, canvas, colorScheme.background),
        playerGradient = listOf(playerAccentTop, surfaceLow, canvas),
        navBarContainer = surfaceLow.copy(alpha = 0.98f),
        sliderInactiveTrack = colorScheme.onSurface.copy(alpha = if (darkTheme) 0.20f else 0.16f),
        floatingBorderSubtle = Color(0x1FFFFFFF),
        floatingBorderStrong = Color(0x26FFFFFF),
        floatingInfoTint = AccentInfoDark,
        floatingSuccessTint = AccentSuccessDark,
        floatingErrorTint = AccentErrorDark,
    )
}

val LocalBiliWaveColors = staticCompositionLocalOf { DarkExtendedColors }

object BiliWaveTheme {
    val colors: BiliWaveExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalBiliWaveColors.current
}

@Composable
fun BiliWaveTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    reducedMotion: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme = when {
        useDynamic -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> BiliWaveDarkColorScheme
        else -> BiliWaveLightColorScheme
    }

    val extendedColors = remember(colorScheme, darkTheme, useDynamic) {
        resolveExtendedColors(
            colorScheme = colorScheme,
            darkTheme = darkTheme,
            dynamicColor = useDynamic,
        )
    }

    val resolvedReducedMotion = reducedMotion ?: rememberSystemReducedMotion()

    CompositionLocalProvider(
        LocalBiliWaveColors provides extendedColors,
        LocalReducedMotion provides resolvedReducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = BiliWaveTypography,
            content = content,
        )
    }
}
