package com.biliwave.android.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val BiliWaveDarkColorScheme = darkColorScheme(
    primary = BiliPink,
    onPrimary = Color.White,
    secondary = BiliCyan,
    onSecondary = ObsidianDeep,
    tertiary = BiliViolet,
    background = ObsidianDeep,
    onBackground = TextPrimary,
    surface = ObsidianBase,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianElevated,
    onSurfaceVariant = TextSecondary,
    outline = GlassBorder,
)

@Composable
fun BiliWaveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BiliWaveDarkColorScheme,
        typography = BiliWaveTypography,
        content = content,
    )
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    strong: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (strong) GlassFillStrong else GlassFill
    val border = BorderStroke(1.dp, GlassBorder)
    if (onClick != null) {
        Surface(
            modifier = modifier,
            shape = shape,
            color = fill,
            border = border,
            onClick = onClick,
            content = content,
        )
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = fill,
            border = border,
            content = content,
        )
    }
}
