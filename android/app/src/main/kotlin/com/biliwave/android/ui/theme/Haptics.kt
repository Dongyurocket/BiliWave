package com.biliwave.android.ui.theme

import android.annotation.SuppressLint
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * BiliWave 3.0 5-tier haptic feedback taxonomy (§4.4 B).
 *
 * Strictly replaces overused heavy [HapticFeedbackConstants.LONG_PRESS] buzzes with
 * API 26-35 calibrated constants and always honors the system touch-feedback toggle
 * (never passes deprecated `FLAG_IGNORE_GLOBAL_SETTING`).
 */
enum class BiliWaveHapticEffect {
    /** Tier 0: Deliberately silent (scrolling, secondary filters, normal dismiss). */
    SILENT,

    /** Tier 1: Subtle mechanical tick (segmented switch, tab click, scrubbing detents, queue reorder slot). */
    MICRO_TICK,

    /** Tier 2a: Crisp confirmation tap (play/pause, skip, mode cycle, lyric seek). */
    CRISP_CLICK,

    /** Tier 2b: Switch / favorite toggle turned ON. */
    TOGGLE_ON,

    /** Tier 2c: Switch / favorite toggle turned OFF. */
    TOGGLE_OFF,

    /** Tier 3a: Gesture crossed trigger threshold (swipe row / cover / refresh armed). */
    THRESHOLD_ACTIVATE,

    /** Tier 3b: Gesture retreated below trigger threshold (disarmed). */
    THRESHOLD_DEACTIVATE,

    /** Tier 4a: Heavy confirmation / drag-start pickup (long-press multi-select, queue drag handle). */
    HEAVY_CONFIRM,

    /** Tier 4b: Destructive rejection / error double-pulse. */
    ERROR_REJECT,
}

/**
 * Pure JVM-testable API level degradation matrix (API 26–35) for [BiliWaveHapticEffect].
 */
object BiliWaveHaptics {
    /**
     * Resolves the best Android [HapticFeedbackConstants] value for [effect] at [sdkInt],
     * or `null` for [BiliWaveHapticEffect.SILENT].
     */
    @SuppressLint("InlinedApi")
    fun resolvePlatformConstant(
        effect: BiliWaveHapticEffect,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Int? = when (effect) {
        BiliWaveHapticEffect.SILENT -> null

        // Tier 1: API 34 SEGMENT_FREQUENT_TICK -> API 27 TEXT_HANDLE_MOVE -> API 26 CLOCK_TICK
        BiliWaveHapticEffect.MICRO_TICK -> when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            sdkInt >= Build.VERSION_CODES.O_MR1 -> HapticFeedbackConstants.TEXT_HANDLE_MOVE
            else -> HapticFeedbackConstants.CLOCK_TICK
        }

        // Tier 2a: API 30 CONFIRM -> API 26 CONTEXT_CLICK
        BiliWaveHapticEffect.CRISP_CLICK -> when {
            sdkInt >= Build.VERSION_CODES.R -> HapticFeedbackConstants.CONFIRM
            else -> HapticFeedbackConstants.CONTEXT_CLICK
        }

        // Tier 2b: API 34 TOGGLE_ON -> API 30 CONFIRM -> API 26 CONTEXT_CLICK
        BiliWaveHapticEffect.TOGGLE_ON -> when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> HapticFeedbackConstants.TOGGLE_ON
            sdkInt >= Build.VERSION_CODES.R -> HapticFeedbackConstants.CONFIRM
            else -> HapticFeedbackConstants.CONTEXT_CLICK
        }

        // Tier 2c: API 34 TOGGLE_OFF -> API 26 CONTEXT_CLICK
        BiliWaveHapticEffect.TOGGLE_OFF -> when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> HapticFeedbackConstants.TOGGLE_OFF
            else -> HapticFeedbackConstants.CONTEXT_CLICK
        }

        // Tier 3a: API 34 GESTURE_THRESHOLD_ACTIVATE -> API 27 TEXT_HANDLE_MOVE -> API 26 KEYBOARD_TAP
        BiliWaveHapticEffect.THRESHOLD_ACTIVATE -> when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
            sdkInt >= Build.VERSION_CODES.O_MR1 -> HapticFeedbackConstants.TEXT_HANDLE_MOVE
            else -> HapticFeedbackConstants.KEYBOARD_TAP
        }

        // Tier 3b: API 34 GESTURE_THRESHOLD_DEACTIVATE -> API 26 CLOCK_TICK
        BiliWaveHapticEffect.THRESHOLD_DEACTIVATE -> when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE
            else -> HapticFeedbackConstants.CLOCK_TICK
        }

        // Tier 4a: API 34 DRAG_START -> API 30 CONFIRM -> API 26 LONG_PRESS
        BiliWaveHapticEffect.HEAVY_CONFIRM -> when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> HapticFeedbackConstants.DRAG_START
            sdkInt >= Build.VERSION_CODES.R -> HapticFeedbackConstants.CONFIRM
            else -> HapticFeedbackConstants.LONG_PRESS
        }

        // Tier 4b: API 30 REJECT -> API 26 LONG_PRESS
        BiliWaveHapticEffect.ERROR_REJECT -> when {
            sdkInt >= Build.VERSION_CODES.R -> HapticFeedbackConstants.REJECT
            else -> HapticFeedbackConstants.LONG_PRESS
        }
    }

    /**
     * Dispatches [effect] through [view] while respecting system haptic settings.
     */
    fun perform(view: View?, effect: BiliWaveHapticEffect): Boolean {
        val target = view ?: return false
        val constant = resolvePlatformConstant(effect) ?: return false
        return runCatching { target.performHapticFeedback(constant) }.getOrDefault(false)
    }
}

@Immutable
class BiliWaveHapticController internal constructor(
    private val view: View,
) {
    fun perform(effect: BiliWaveHapticEffect) {
        BiliWaveHaptics.perform(view, effect)
    }

    fun microTick() = perform(BiliWaveHapticEffect.MICRO_TICK)
    fun crispClick() = perform(BiliWaveHapticEffect.CRISP_CLICK)
    fun toggle(checked: Boolean) = perform(
        if (checked) BiliWaveHapticEffect.TOGGLE_ON else BiliWaveHapticEffect.TOGGLE_OFF,
    )
    fun thresholdActivate() = perform(BiliWaveHapticEffect.THRESHOLD_ACTIVATE)
    fun thresholdDeactivate() = perform(BiliWaveHapticEffect.THRESHOLD_DEACTIVATE)
    fun heavyConfirm() = perform(BiliWaveHapticEffect.HEAVY_CONFIRM)
    fun dragStart() = perform(BiliWaveHapticEffect.HEAVY_CONFIRM)
    fun errorReject() = perform(BiliWaveHapticEffect.ERROR_REJECT)
}

@Composable
fun rememberBiliWaveHaptics(): BiliWaveHapticController {
    val view = LocalView.current
    return remember(view) { BiliWaveHapticController(view) }
}
