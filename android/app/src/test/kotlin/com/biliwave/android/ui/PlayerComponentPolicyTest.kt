package com.biliwave.android.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.biliwave.android.ui.components.NoticeTone
import com.biliwave.android.ui.components.ToastNoticePolicy
import com.biliwave.android.ui.components.isValidTrackTrim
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
}
