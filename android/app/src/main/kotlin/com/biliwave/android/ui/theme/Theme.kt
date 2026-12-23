package com.biliwave.android.ui.theme

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class BiliWaveExtendedColors(
    val isDark: Boolean,
    val screenGradient: List<Color>,
    val playerGradient: List<Color>,
    val glassFill: Color,
    val glassFillStrong: Color,
    val glassBorder: Color,
    val navBarContainer: Color,
    val accentPink: Color,
    val accentCyan: Color,
    val accentViolet: Color,
    val accentSuccess: Color,
    val textMuted: Color,
    val activeHighlightFill: Color,
    val subtleItemFill: Color,
    val sliderInactiveTrack: Color,
    val collectionCardFill: Color,
    val collectionCardExpandedFill: Color,
    val collectionCardBorder: Color,
    val listDividerSubtle: Color,
    val accentWarning: Color,
)

private val DarkExtendedColors = BiliWaveExtendedColors(
    isDark = true,
    screenGradient = listOf(Color(0xFF141828), ObsidianBase, ObsidianDeep),
    playerGradient = listOf(Color(0xFF1D132B), ObsidianBase, ObsidianDeep),
    glassFill = GlassFillDark,
    glassFillStrong = GlassFillStrongDark,
    glassBorder = GlassBorderDark,
    navBarContainer = Color(0xD90C101B),
    accentPink = BiliPink,
    accentCyan = BiliCyan,
    accentViolet = BiliViolet,
    accentSuccess = EmeraldAccent,
    textMuted = DarkTextMuted,
    activeHighlightFill = Color(0x28FB7299),
    subtleItemFill = Color(0x14FFFFFF),
    sliderInactiveTrack = Color(0x33FFFFFF),
    collectionCardFill = CollectionFillDark,
    collectionCardExpandedFill = CollectionFillExpandedDark,
    collectionCardBorder = CollectionBorderDark,
    listDividerSubtle = Color(0x12FFFFFF),
    accentWarning = AmberWarningDark,
)

private val LightExtendedColors = BiliWaveExtendedColors(
    isDark = false,
    screenGradient = listOf(Color(0xFFFDF5F8), Color(0xFFF3F7FD), Color(0xFFEDF3FA)),
    playerGradient = listOf(Color(0xFFFCEEF4), Color(0xFFF4F6FC), Color(0xFFECF2FA)),
    glassFill = GlassFillLight,
    glassFillStrong = GlassFillStrongLight,
    glassBorder = GlassBorderLight,
    navBarContainer = Color(0xEBFFFFFF),
    accentPink = BiliPinkLightMode,
    accentCyan = BiliCyanLightMode,
    accentViolet = BiliVioletLightMode,
    accentSuccess = EmeraldAccentLightMode,
    textMuted = LightTextMuted,
    activeHighlightFill = Color(0x1ED83B6A),
    subtleItemFill = Color(0x0D0F172A),
    sliderInactiveTrack = Color(0x290F172A),
    collectionCardFill = CollectionFillLight,
    collectionCardExpandedFill = CollectionFillExpandedLight,
    collectionCardBorder = CollectionBorderLight,
    listDividerSubtle = Color(0x0F0F172A),
    accentWarning = AmberWarningLight,
)

private val BiliWaveDarkColorScheme = darkColorScheme(
    primary = BiliPink,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF4A182B),
    onPrimaryContainer = Color(0xFFFFD9E2),
    secondary = BiliCyan,
    onSecondary = ObsidianDeep,
    secondaryContainer = Color(0xFF0E3449),
    onSecondaryContainer = Color(0xFFC8ECFF),
    tertiary = BiliViolet,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF282B59),
    onTertiaryContainer = Color(0xFFE0E2FF),
    background = ObsidianDeep,
    onBackground = DarkTextPrimary,
    surface = ObsidianBase,
    onSurface = DarkTextPrimary,
    surfaceVariant = ObsidianElevated,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLowest = ObsidianDeep,
    surfaceContainerLow = ObsidianBase,
    surfaceContainer = ObsidianElevated,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    surfaceContainerHighest = Color(0xFF253048),
    outline = GlassBorderDark,
    outlineVariant = Color(0x1FFFFFFF),
    error = DarkError,
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF5F1418),
    onErrorContainer = Color(0xFFFEE2E2),
)

private val BiliWaveLightColorScheme = lightColorScheme(
    primary = BiliPinkLightMode,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDCE6),
    onPrimaryContainer = Color(0xFF5D0F29),
    secondary = BiliCyanLightMode,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD8F1FF),
    onSecondaryContainer = Color(0xFF063752),
    tertiary = BiliVioletLightMode,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE3E5FF),
    onTertiaryContainer = Color(0xFF1F1D63),
    background = FrostBackground,
    onBackground = LightTextPrimary,
    surface = FrostSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = FrostSurfaceVariant,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = FrostSurface,
    surfaceContainerLow = FrostBackground,
    surfaceContainer = FrostSurfaceVariant,
    surfaceContainerHigh = FrostSurfaceHigh,
    surfaceContainerHighest = Color(0xFFD5DFEE),
    outline = Color(0x3D0F172A),
    outlineVariant = Color(0x1F0F172A),
    error = LightError,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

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
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> BiliWaveDarkColorScheme
        else -> BiliWaveLightColorScheme
    }

    val extendedColors = if (darkTheme) {
        if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DarkExtendedColors.copy(
                accentPink = colorScheme.primary,
                accentCyan = colorScheme.secondary,
                accentViolet = colorScheme.tertiary,
                activeHighlightFill = colorScheme.primary.copy(alpha = 0.18f),
            )
        } else {
            DarkExtendedColors
        }
    } else {
        if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            LightExtendedColors.copy(
                accentPink = colorScheme.primary,
                accentCyan = colorScheme.secondary,
                accentViolet = colorScheme.tertiary,
                activeHighlightFill = colorScheme.primary.copy(alpha = 0.14f),
            )
        } else {
            LightExtendedColors
        }
    }

    CompositionLocalProvider(LocalBiliWaveColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = BiliWaveTypography,
            content = content,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    strong: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (strong) palette.glassFillStrong else palette.glassFill
    val border = BorderStroke(1.dp, palette.glassBorder)
    if (onLongClick != null) {
        val haptic = LocalHapticFeedback.current
        Surface(
            modifier = modifier.combinedClickable(
                onClick = { onClick?.invoke() },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
            shape = shape,
            color = fill,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            content = content,
        )
    } else if (onClick != null) {
        Surface(
            modifier = modifier,
            shape = shape,
            color = fill,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            onClick = onClick,
            content = content,
        )
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = fill,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            content = content,
        )
    }
}
