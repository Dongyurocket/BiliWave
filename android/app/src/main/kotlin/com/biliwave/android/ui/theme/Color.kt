package com.biliwave.android.ui.theme

import androidx.compose.ui.graphics.Color

// =============================================================================
// BiliWave Tactile Depth — Opaque / High-Alpha Tonal Layering Palette
// Aligned with desktop obsidian dark + coral crimson brand identity while
// enforcing WCAG AA (>= 4.5:1) contrast on all text and icon pairs.
// =============================================================================

// Dark palette tokens (Obsidian Neutral)
val BgCanvasDark = Color(0xFF0B0C10)
val SurfaceBaseDark = Color(0xFF13151C)
val SurfaceElevatedDark = Color(0xFF1C1F29)
val SurfaceFloatingDark = Color(0xF5232734) // 96% alpha floating pill (zero bleed-through)
val SurfaceSubtleDark = Color(0xFF1A1D26)
val BorderHairlineDark = Color(0x14FFFFFF) // rgba(255,255,255, 0.08)
val BorderSubtleDark = Color(0x0DFFFFFF) // rgba(255,255,255, 0.05)

// Light palette tokens (Porcelain Crisp)
val BgCanvasLight = Color(0xFFF6F7FA)
val SurfaceBaseLight = Color(0xFFFFFFFF)
val SurfaceElevatedLight = Color(0xFFFFFFFF)
val SurfaceFloatingLight = Color(0xFAFFFFFF) // 98% crisp white pill + 8dp shadow
val SurfaceSubtleLight = Color(0xFFEDF0F6)
val BorderHairlineLight = Color(0x140F172A) // rgba(15,23,42, 0.08)
val BorderSubtleLight = Color(0x0D0F172A) // rgba(15,23,42, 0.05)

// Brand accents & soft containers (NEVER place cyan/info text on brandSoftContainer)
// Bright accent for icons and text. Filled controls use BrandPrimaryFillDark.
val BrandPrimaryDark = Color(0xFFFF4D6D)
val BrandPrimaryFillDark = Color(0xFFE11D48) // #FFFFFF on #E11D48 = 4.7:1 AA
val BrandSoftContainerDark = Color(0xFF2D141E)
val OnBrandSoftDark = Color(0xFFFF7590) // #FF7590 on #2D141E >= 6.5:1 AA

val BrandPrimaryLight = Color(0xFFD81B52) // #FFFFFF on #D81B52 = 5.4:1 AA
val BrandPrimaryFillLight = Color(0xFFD81B52)
val BrandSoftContainerLight = Color(0xFFFCE7EE)
val OnBrandSoftLight = Color(0xFFA8123F) // #A8123F on #FCE7EE = 7.1:1 AA

// Secondary info / resume / UP badge accents (isolated from brandSoftContainer)
val AccentInfoDark = Color(0xFF38BDF8) // on #13151C = 9.3:1 AA
val InfoSoftContainerDark = Color(0xFF0F2736)
val OnInfoSoftDark = Color(0xFF56CCF2) // on #0F2736 = 8.1:1 AA

val AccentInfoLight = Color(0xFF0369A1) // on #FFFFFF = 5.9:1 AA
val InfoSoftContainerLight = Color(0xFFE0F2FE)
val OnInfoSoftLight = Color(0xFF075985) // on #E0F2FE = 6.6:1 AA

// Tertiary / Chapter badge
val AccentVioletDark = Color(0xFFA5B4FC) // on #13151C = 9.6:1 AA
val VioletSoftContainerDark = Color(0xFF23254A)
val OnVioletSoftDark = Color(0xFFC7D2FE)

val AccentVioletLight = Color(0xFF4F46E5) // on #FFFFFF = 6.3:1 AA
val VioletSoftContainerLight = Color(0xFFE0E7FF)
val OnVioletSoftLight = Color(0xFF3730A3)

// Semantic status tokens
val AccentSuccessDark = Color(0xFF34D399)
val SuccessSoftContainerDark = Color(0xFF0F2E24)
val OnSuccessSoftDark = Color(0xFF6EE7B7)

val AccentSuccessLight = Color(0xFF047857) // on #FFFFFF = 5.5:1 AA
val SuccessSoftContainerLight = Color(0xFFD1FAE5)
val OnSuccessSoftLight = Color(0xFF065F46)

val AccentWarningDark = Color(0xFFF59E0B)
val AccentWarningLight = Color(0xFFB45309) // on #FFFFFF = 5.0:1 AA

val AccentErrorDark = Color(0xFFF87171)
val AccentErrorLight = Color(0xFFDC2626)

// Text contrast tokens (all >= 4.5:1 WCAG AA on canvas, base, elevated, and subtle surfaces)
val DarkTextPrimary = Color(0xFFF4F6FA)
val DarkTextSecondary = Color(0xFFA1AABF)
val DarkTextMuted = Color(0xFF848FA6) // >= 4.7:1 even on #1C1F29 elevated surface

val LightTextPrimary = Color(0xFF111827)
val LightTextSecondary = Color(0xFF4B5563)
val LightTextMuted = Color(0xFF5A677D) // >= 4.9:1 even on #EDF0F6 subtle surface
