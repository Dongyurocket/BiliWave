package com.biliwave.android.ui.theme

import androidx.compose.ui.graphics.Color

// Dark palette tokens
val ObsidianDeep = Color(0xFF070910)
val ObsidianBase = Color(0xFF0D111C)
val ObsidianElevated = Color(0xFF151B2B)
val ObsidianSurfaceHigh = Color(0xFF1D2538)

val GlassFillDark = Color(0x1EFFFFFF)
val GlassFillStrongDark = Color(0x2EFFFFFF)
val GlassBorderDark = Color(0x30FFFFFF)
val CollectionFillDark = Color(0x14FFFFFF)
val CollectionFillExpandedDark = Color(0x20FFFFFF)
val CollectionBorderDark = Color(0x1FFFFFFF)

// Light palette tokens
val FrostBackground = Color(0xFFF4F7FC)
val FrostSurface = Color(0xFFFFFFFF)
val FrostSurfaceVariant = Color(0xFFE9EFF8)
val FrostSurfaceHigh = Color(0xFFDFE7F4)

val GlassFillLight = Color(0xCCFFFFFF)
val GlassFillStrongLight = Color(0xF5FFFFFF)
val GlassBorderLight = Color(0x260F172A)
val CollectionFillLight = Color(0xB8FFFFFF)
val CollectionFillExpandedLight = Color(0xECFFFFFF)
val CollectionBorderLight = Color(0x1A0F172A)

// Brand & semantic accents
val BiliPink = Color(0xFFFB7299)
val BiliPinkLightMode = Color(0xFFD83B6A)
val BiliCyan = Color(0xFF38BDF8)
val BiliCyanLightMode = Color(0xFF0284C7)
val BiliViolet = Color(0xFF818CF8)
val BiliVioletLightMode = Color(0xFF4F46E5)
val EmeraldAccent = Color(0xFF34D399)
val EmeraldAccentLightMode = Color(0xFF059669)

// Text contrast tokens
val DarkTextPrimary = Color(0xFFF8FAFC)
val DarkTextSecondary = Color(0xFFA8B5CA)
val DarkTextMuted = Color(0xFF8895AC)

val LightTextPrimary = Color(0xFF0F172A)
val LightTextSecondary = Color(0xFF475569)
val LightTextMuted = Color(0xFF64748B)

// Error tokens
val DarkError = Color(0xFFFCA5A5)
val LightError = Color(0xFFDC2626)

// Semantic warning tokens (swipe-to-remove, destructive hints)
val AmberWarningDark = Color(0xFFF59E0B)
val AmberWarningLight = Color(0xFFD97706)

// Legacy aliases retained for any external callers while UI migrates to MaterialTheme.colorScheme
val GlassFill = GlassFillDark
val GlassFillStrong = GlassFillStrongDark
val GlassBorder = GlassBorderDark
val TextPrimary = DarkTextPrimary
val TextSecondary = DarkTextSecondary
val TextMuted = DarkTextMuted
