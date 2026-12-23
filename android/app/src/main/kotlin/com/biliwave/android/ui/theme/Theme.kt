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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 4-step Radius scale + Full pill (`BiliWave Tactile Depth` 3.3).
 */
object BiliWaveRadius {
    val Xs: Dp = 8.dp
    val Sm: Dp = 12.dp
    val Md: Dp = 16.dp
    val Lg: Dp = 24.dp
    val Full: Dp = 999.dp
}

/**
 * Strict 4dp spacing scale (`BiliWave Tactile Depth` 3.3).
 */
object BiliWaveSpacing {
    val ScreenHorizontal: Dp = 16.dp
    val SectionGap: Dp = 16.dp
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
) {
    // Semantic convenience aliases matching the tactile palette.
    val accentPink: Color get() = brandPrimary
    val accentCyan: Color get() = accentInfo
    val activeHighlightFill: Color get() = brandSoftContainer
    val subtleItemFill: Color get() = surfaceSubtle
    val listDividerSubtle: Color get() = borderSubtle
    val collectionCardFill: Color get() = surfaceBase
    val collectionCardExpandedFill: Color get() = surfaceElevated
    val collectionCardBorder: Color get() = borderHairline
    val cardElevation: Dp get() = if (isDark) 0.dp else 1.5.dp
}

internal val DarkExtendedColors = BiliWaveExtendedColors(
    isDark = true,
    bgCanvas = BgCanvasDark,
    surfaceBase = SurfaceBaseDark,
    surfaceElevated = SurfaceElevatedDark,
    surfaceFloating = SurfaceFloatingDark,
    surfaceSubtle = SurfaceSubtleDark,
    borderHairline = BorderHairlineDark,
    borderSubtle = BorderSubtleDark,
    brandPrimary = BrandPrimaryDark,
    brandPrimaryFill = BrandPrimaryFillDark,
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
    textPrimary = DarkTextPrimary,
    textSecondary = DarkTextSecondary,
    textMuted = DarkTextMuted,
    screenGradient = listOf(Color(0xFF0E1017), BgCanvasDark, BgCanvasDark),
    playerGradient = listOf(Color(0xFF1F121A), Color(0xFF11131A), BgCanvasDark),
    navBarContainer = SurfaceBaseDark.copy(alpha = 0.98f),
    sliderInactiveTrack = Color(0x2EFFFFFF),
)

internal val LightExtendedColors = BiliWaveExtendedColors(
    isDark = false,
    bgCanvas = BgCanvasLight,
    surfaceBase = SurfaceBaseLight,
    surfaceElevated = SurfaceElevatedLight,
    surfaceFloating = SurfaceFloatingLight,
    surfaceSubtle = SurfaceSubtleLight,
    borderHairline = BorderHairlineLight,
    borderSubtle = BorderSubtleLight,
    brandPrimary = BrandPrimaryLight,
    brandPrimaryFill = BrandPrimaryFillLight,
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
    textPrimary = LightTextPrimary,
    textSecondary = LightTextSecondary,
    textMuted = LightTextMuted,
    screenGradient = listOf(BgCanvasLight, BgCanvasLight, Color(0xFFF1F3F8)),
    playerGradient = listOf(Color(0xFFFCEFF4), BgCanvasLight, Color(0xFFEEF1F7)),
    navBarContainer = SurfaceBaseLight.copy(alpha = 0.98f),
    sliderInactiveTrack = Color(0x240F172A),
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
    surfaceVariant = SurfaceSubtleDark,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLowest = BgCanvasDark,
    surfaceContainerLow = SurfaceBaseDark,
    surfaceContainer = SurfaceSubtleDark,
    surfaceContainerHigh = SurfaceElevatedDark,
    surfaceContainerHighest = Color(0xFF232734),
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
    surfaceVariant = SurfaceSubtleLight,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = SurfaceBaseLight,
    surfaceContainerLow = BgCanvasLight,
    surfaceContainer = SurfaceSubtleLight,
    surfaceContainerHigh = SurfaceElevatedLight,
    surfaceContainerHighest = Color(0xFFE2E6F0),
    outline = BorderHairlineLight,
    outlineVariant = BorderSubtleLight,
    error = AccentErrorLight,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

/**
 * Pure derivation function (`AU-18`) mapping static or Android 12+ dynamic [ColorScheme]
 * into [BiliWaveExtendedColors]. When [dynamicColor] is true, EVERY surface, container,
 * accent, gradient, and navigation bar tint is derived from [colorScheme] with ZERO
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

    return base.copy(
        isDark = darkTheme,
        bgCanvas = canvas,
        surfaceBase = surfaceLow,
        surfaceElevated = surfaceHigh,
        surfaceFloating = surfaceTop.copy(alpha = if (darkTheme) 0.96f else 0.98f),
        surfaceSubtle = surfaceMid,
        borderHairline = hairline,
        borderSubtle = subtleLine,
        brandPrimary = colorScheme.primary,
        brandPrimaryFill = colorScheme.primary,
        onBrandPrimaryFill = colorScheme.onPrimary,
        brandSoftContainer = colorScheme.primaryContainer,
        onBrandSoft = colorScheme.onPrimaryContainer,
        accentInfo = colorScheme.secondary,
        infoSoftContainer = colorScheme.secondaryContainer,
        onInfoSoft = colorScheme.onSecondaryContainer,
        accentViolet = colorScheme.tertiary,
        violetSoftContainer = colorScheme.tertiaryContainer,
        onVioletSoft = colorScheme.onTertiaryContainer,
        accentError = colorScheme.error,
        textPrimary = colorScheme.onSurface,
        textSecondary = colorScheme.onSurfaceVariant,
        textMuted = lerp(colorScheme.onSurfaceVariant, colorScheme.onSurface, if (darkTheme) 0.08f else 0.0f),
        screenGradient = listOf(screenTop, canvas, colorScheme.background),
        playerGradient = listOf(playerAccentTop, surfaceLow, canvas),
        navBarContainer = surfaceLow.copy(alpha = 0.98f),
        sliderInactiveTrack = colorScheme.onSurface.copy(alpha = if (darkTheme) 0.20f else 0.16f),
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

    val extendedColors = resolveExtendedColors(
        colorScheme = colorScheme,
        darkTheme = darkTheme,
        dynamicColor = useDynamic,
    )

    CompositionLocalProvider(LocalBiliWaveColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = BiliWaveTypography,
            content = content,
        )
    }
}
