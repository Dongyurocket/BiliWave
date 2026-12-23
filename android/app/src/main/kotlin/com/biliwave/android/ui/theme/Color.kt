package com.biliwave.android.ui.theme

import androidx.compose.ui.graphics.Color

// =============================================================================
// BiliWave 3.0 — Editorial Obsidian & Porcelain
// Warm Obsidian dark canvas (#09090C) x Porcelain light canvas (#F3F4F6) with
// strict 4-tier surface hierarchy, semantic scrims, and WCAG AA (>= 4.5:1)
// contrast guarantees across all text, fill, navigation, and error pairs.
// =============================================================================

// Dark palette tokens (Warm Obsidian)
val BgCanvasDark = Color(0xFF09090C) // L0 root canvas
val SurfaceBaseDark = Color(0xFF121217) // L1 base cards, drawers, nav bar
val SurfaceRecessedDark = Color(0xFF16161D) // L0.5 inputs, segmented track, unselected chips
val SurfaceSubtleDark = SurfaceRecessedDark // Backward-compatible alias
val SurfaceElevatedDark = Color(0xFF1B1B22) // L2 MiniPlayer, dialogs, batch bar
val SurfaceFloatingDark = Color(0xF524242E) // L3 96% opaque toast / floating menu
val OnSurfaceFloatingDark = Color(0xFFF5F5F7)
val SurfaceActiveThumbDark = Color(0xFF282833) // L3 segmented active sliding thumb
val BorderHairlineDark = Color(0x14FFFFFF) // rgba(255,255,255, 0.08)
val BorderSubtleDark = Color(0x0CFFFFFF) // rgba(255,255,255, 0.05)

// Light palette tokens (Porcelain Gallery)
val BgCanvasLight = Color(0xFFF3F4F6) // L0 root canvas
val SurfaceRecessedLight = Color(0xFFE8E9EE) // L0.5 inputs, segmented track, unselected chips
val SurfaceSubtleLight = SurfaceRecessedLight // Backward-compatible alias
val SurfaceBaseLight = Color(0xFFFFFFFF) // L1 base cards, sheets, nav bar
val SurfaceElevatedLight = Color(0xFFFAFBFD) // L2 elevated cards/dialogs (distinct from L1)
val SurfaceFloatingLight = Color(0xF218181C) // L3 95% inverted dark ink toast pill
val OnSurfaceFloatingLight = Color(0xFFF5F5F7) // #F5F5F7 on #18181C = 16.26:1 AAA
val SurfaceActiveThumbLight = Color(0xFFFFFFFF) // L3 segmented active sliding thumb
val BorderHairlineLight = Color(0x140F172A) // rgba(15,23,42, 0.08)
val BorderSubtleLight = Color(0x0D0F172A) // rgba(15,23,42, 0.05)

// Brand accents & soft containers (NEVER place cyan/info text on brandSoftContainer)
val BrandPrimaryDark = Color(0xFFFF3B5C) // on #121217 = 5.36:1 AA, on #2A1219 = 5.03:1 AA
val BrandPrimaryFillDark = Color(0xFFE11D48) // #FFFFFF on #E11D48 = 4.70:1 AA
val BrandSoftContainerDark = Color(0xFF2A1219)
val OnBrandSoftDark = Color(0xFFFF7A93) // #FF7A93 on #2A1219 = 7.05:1 AAA

val BrandPrimaryLight = Color(0xFFCE1344) // #FFFFFF on #CE1344 = 5.52:1 AA, on #FDE8EE = 4.72:1 AA
val BrandPrimaryFillLight = Color(0xFFCE1344)
val BrandSoftContainerLight = Color(0xFFFDE8EE)
val OnBrandSoftLight = Color(0xFFA31039) // #A31039 on #FDE8EE = 6.67:1 AA+

// Secondary info / resume / UP badge accents (isolated from brandSoftContainer)
val AccentInfoDark = Color(0xFF5AC8FA) // on #121217 = 10.6:1 AAA
val InfoSoftContainerDark = Color(0xFF0F2736)
val OnInfoSoftDark = Color(0xFF7DD3FC) // on #0F2736 = 9.5:1 AAA

val AccentInfoLight = Color(0xFF0369A1) // on #FFFFFF = 5.9:1 AA
val InfoSoftContainerLight = Color(0xFFE0F2FE)
val OnInfoSoftLight = Color(0xFF075985) // on #E0F2FE = 6.6:1 AA

// Tertiary / Chapter badge
val AccentVioletDark = Color(0xFFA5B4FC) // on #121217 = 9.8:1 AAA
val VioletSoftContainerDark = Color(0xFF23254A)
val OnVioletSoftDark = Color(0xFFC7D2FE)

val AccentVioletLight = Color(0xFF4F46E5) // on #FFFFFF = 6.3:1 AA
val VioletSoftContainerLight = Color(0xFFE0E7FF)
val OnVioletSoftLight = Color(0xFF3730A3)

// Semantic status tokens
val AccentSuccessDark = Color(0xFF34D399) // on #121217 = 10.0:1 AAA
val SuccessSoftContainerDark = Color(0xFF0F2E24)
val OnSuccessSoftDark = Color(0xFF6EE7B7)

val AccentSuccessLight = Color(0xFF047857) // on #FFFFFF = 5.5:1 AA
val SuccessSoftContainerLight = Color(0xFFD1FAE5)
val OnSuccessSoftLight = Color(0xFF065F46)

val AccentWarningDark = Color(0xFFF59E0B) // on #121217 = 8.9:1 AAA
val AccentWarningLight = Color(0xFFB45309) // on #FFFFFF = 5.0:1 AA

// Destructive text vs filled destructive button (fixes 2.77:1 dark button defect)
val AccentErrorDark = Color(0xFFF87171) // text/icon on #121217 = 6.75:1 AA+
val AccentErrorLight = Color(0xFFDC2626) // text/icon on #FFFFFF = 4.83:1 AA
val ErrorFillDark = Color(0xFFDC2626) // #FFFFFF on #DC2626 = 4.83:1 AA
val ErrorFillLight = Color(0xFFDC2626) // #FFFFFF on #DC2626 = 4.83:1 AA
val OnErrorFill = Color(0xFFFFFFFF)

// 3-tier semantic scrims (unifying scattered black overlays)
val ScrimLight = Color(0x5C09090C) // 36% subtle artwork / card scrim
val ScrimMedium = Color(0x9409090C) // 58% equalizer / sheet backdrop scrim
val ScrimStrong = Color(0xCC09090C) // 80% high-contrast badge / modal scrim

// Text contrast tokens (all >= 4.5:1 WCAG AA on canvas, base, elevated, recessed)
val DarkTextPrimary = Color(0xFFF5F5F7)
val DarkTextSecondary = Color(0xFFA1A1AA)
val DarkTextMuted = Color(0xFF8E8E98) // >= 4.74:1 even on #24242E floating & 5.27:1 on #1B1B22 elevated

val LightTextPrimary = Color(0xFF111114)
val LightTextSecondary = Color(0xFF52525B)
val LightTextMuted = Color(0xFF656572) // >= 4.73:1 even on #E8E9EE recessed surface
