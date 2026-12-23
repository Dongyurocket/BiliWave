package com.biliwave.android.ui.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * Global reduced-motion flag synchronized with `Settings.Global.ANIMATOR_DURATION_SCALE == 0f`.
 * Every motion factory and infinite animation in BiliWave 3.0 observes this flag.
 */
val LocalReducedMotion = compositionLocalOf { false }

/**
 * Pure JVM helper converting Android's `ANIMATOR_DURATION_SCALE` value into a reduced-motion boolean.
 */
fun isReducedMotionScale(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0f

/**
 * Safely reads `Settings.Global.ANIMATOR_DURATION_SCALE` from the host [Context].
 */
fun readSystemReducedMotion(context: Context): Boolean = runCatching {
    val scale = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
    isReducedMotionScale(scale)
}.getOrDefault(false)

/**
 * Observes `Settings.Global.ANIMATOR_DURATION_SCALE` changes in real time so toggling
 * "Remove animations" in system accessibility settings takes effect immediately.
 */
@Composable
fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember(context) { mutableStateOf(readSystemReducedMotion(context)) }

    DisposableEffect(context) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readSystemReducedMotion(context)
            }
        }
        val registered = runCatching {
            if (uri != null) {
                resolver.registerContentObserver(uri, false, observer)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        reduced = readSystemReducedMotion(context)
        onDispose {
            if (registered) {
                runCatching { resolver.unregisterContentObserver(observer) }
            }
        }
    }

    return reduced
}

/**
 * BiliWave 3.0 unified physical motion tokens (§4.4).
 *
 * Covers all 9+ motion categories:
 * 1. [SpatialExpressive] — Full-player expansion, shared artwork morph, cover <-> lyrics
 * 2. [SpatialSnappy] — Segmented thumb, swipe rebound, cover play/pause scale, queue animateItem
 * 3. [SpatialGentle] / [LyricFocus] — Smooth lyric focus depth & gentle panel settling
 * 4. [TactileBounce] — Favorite heart pop, swipe-threshold icon bounce, play circle bounce
 * 5. [PressMicroDown] / [PressMicroUp] — Micro press compression (0.94f-0.96f)
 * 6. [ScrubExpand] — Seekbar track expansion (4dp -> 8dp) & time bubble reveal
 * 7. [EffectQuick] — Fast opacity / micro-state transitions
 * 8. [TabFadeThrough] — Top-level tab fade-through without horizontal sweep dizziness
 * 9. [AmbientColor] — Full-player dynamic artwork gradient cross-fade
 * 10. [InfiniteIdle] — Equalizer bars & shimmer skeleton (frozen under reduced motion or pause)
 */
object BiliWaveMotion {
    // 1. SpatialExpressive
    const val SPATIAL_EXPRESSIVE_DAMPING = 0.86f
    const val SPATIAL_EXPRESSIVE_STIFFNESS = 380f
    const val SPATIAL_EXPRESSIVE_REDUCED_MS = 140

    // 2. SpatialSnappy
    const val SPATIAL_SNAPPY_DAMPING = 0.82f
    const val SPATIAL_SNAPPY_STIFFNESS = 520f
    const val SPATIAL_SNAPPY_REDUCED_MS = 100

    // 3. SpatialGentle / LyricFocus
    const val SPATIAL_GENTLE_DAMPING = 0.90f
    const val SPATIAL_GENTLE_STIFFNESS = 320f
    const val SPATIAL_GENTLE_REDUCED_MS = 120
    const val LYRIC_ALPHA_MS = 260
    const val LYRIC_ALPHA_REDUCED_MS = 120

    // 4. TactileBounce
    const val TACTILE_BOUNCE_DAMPING = 0.58f
    const val TACTILE_BOUNCE_STIFFNESS = 620f
    const val TACTILE_BOUNCE_REDUCED_MS = 120

    // 5. PressMicro
    const val PRESS_MICRO_DOWN_DAMPING = 1.0f
    const val PRESS_MICRO_DOWN_STIFFNESS = 1400f
    const val PRESS_MICRO_UP_DAMPING = 0.72f
    const val PRESS_MICRO_UP_STIFFNESS = 600f
    const val PRESS_SCALE_TARGET = 0.95f

    // 6. ScrubExpand
    const val SCRUB_EXPAND_DAMPING = 0.78f
    const val SCRUB_EXPAND_STIFFNESS = 700f
    const val SCRUB_EXPAND_REDUCED_MS = 80

    // 7. EffectQuick
    const val EFFECT_QUICK_MS = 150
    const val EFFECT_QUICK_REDUCED_MS = 80

    // 8. TabFadeThrough
    const val TAB_ENTER_MS = 150
    const val TAB_ENTER_DELAY_MS = 30
    const val TAB_EXIT_MS = 90
    const val TAB_ENTER_SCALE = 0.985f
    const val TAB_ENTER_REDUCED_MS = 80
    const val TAB_EXIT_REDUCED_MS = 60

    // 9. AmbientColor
    const val AMBIENT_COLOR_MS = 550
    const val AMBIENT_COLOR_REDUCED_MS = 250

    // 10. InfiniteIdle
    const val SHIMMER_DURATION_MS = 850
    const val EQ_BAR1_DURATION_MS = 420
    const val EQ_BAR2_DURATION_MS = 540
    const val EQ_BAR3_DURATION_MS = 380

    fun <T> spatialExpressiveSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = SPATIAL_EXPRESSIVE_REDUCED_MS, easing = LinearEasing)
        } else {
            spring(
                dampingRatio = SPATIAL_EXPRESSIVE_DAMPING,
                stiffness = SPATIAL_EXPRESSIVE_STIFFNESS,
            )
        }

    fun <T> spatialSnappySpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = SPATIAL_SNAPPY_REDUCED_MS, easing = LinearEasing)
        } else {
            spring(
                dampingRatio = SPATIAL_SNAPPY_DAMPING,
                stiffness = SPATIAL_SNAPPY_STIFFNESS,
            )
        }

    fun <T> spatialGentleSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = SPATIAL_GENTLE_REDUCED_MS, easing = LinearEasing)
        } else {
            spring(
                dampingRatio = SPATIAL_GENTLE_DAMPING,
                stiffness = SPATIAL_GENTLE_STIFFNESS,
            )
        }

    fun <T> tactileBounceSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = TACTILE_BOUNCE_REDUCED_MS, easing = LinearEasing)
        } else {
            spring(
                dampingRatio = TACTILE_BOUNCE_DAMPING,
                stiffness = TACTILE_BOUNCE_STIFFNESS,
            )
        }

    fun <T> pressMicroSpec(pressed: Boolean, reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            snap()
        } else if (pressed) {
            spring(
                dampingRatio = PRESS_MICRO_DOWN_DAMPING,
                stiffness = PRESS_MICRO_DOWN_STIFFNESS,
            )
        } else {
            spring(
                dampingRatio = PRESS_MICRO_UP_DAMPING,
                stiffness = PRESS_MICRO_UP_STIFFNESS,
            )
        }

    fun <T> scrubExpandSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = SCRUB_EXPAND_REDUCED_MS, easing = LinearEasing)
        } else {
            spring(
                dampingRatio = SCRUB_EXPAND_DAMPING,
                stiffness = SCRUB_EXPAND_STIFFNESS,
            )
        }

    fun <T> lyricFocusSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        spatialGentleSpec(reducedMotion)

    fun <T> lyricAlphaSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = LYRIC_ALPHA_REDUCED_MS, easing = LinearEasing)
        } else {
            tween(durationMillis = LYRIC_ALPHA_MS, easing = FastOutSlowInEasing)
        }

    fun <T> effectQuickSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = EFFECT_QUICK_REDUCED_MS, easing = LinearEasing)
        } else {
            tween(durationMillis = EFFECT_QUICK_MS, easing = FastOutSlowInEasing)
        }

    fun ambientColorSpec(reducedMotion: Boolean = false): FiniteAnimationSpec<Color> =
        if (reducedMotion) {
            tween(durationMillis = AMBIENT_COLOR_REDUCED_MS, easing = LinearEasing)
        } else {
            tween(durationMillis = AMBIENT_COLOR_MS, easing = FastOutSlowInEasing)
        }

    fun tabEnterTransition(reducedMotion: Boolean = false): EnterTransition =
        if (reducedMotion) {
            fadeIn(animationSpec = tween(durationMillis = TAB_ENTER_REDUCED_MS, easing = LinearEasing))
        } else {
            fadeIn(
                animationSpec = tween(
                    durationMillis = TAB_ENTER_MS,
                    delayMillis = TAB_ENTER_DELAY_MS,
                    easing = FastOutSlowInEasing,
                ),
            ) + scaleIn(
                initialScale = TAB_ENTER_SCALE,
                animationSpec = tween(
                    durationMillis = TAB_ENTER_MS,
                    delayMillis = TAB_ENTER_DELAY_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
        }

    fun tabExitTransition(reducedMotion: Boolean = false): ExitTransition =
        if (reducedMotion) {
            fadeOut(animationSpec = tween(durationMillis = TAB_EXIT_REDUCED_MS, easing = LinearEasing))
        } else {
            fadeOut(animationSpec = tween(durationMillis = TAB_EXIT_MS, easing = FastOutSlowInEasing))
        }

    /**
     * Gate for infinite idle animations (equalizer bars, skeleton shimmer).
     * Returns false when reduced motion is enabled OR when the underlying state is inactive/paused.
     */
    fun shouldRunInfiniteAnimation(reducedMotion: Boolean, active: Boolean): Boolean =
        !reducedMotion && active

    /**
     * Computes a reduced-motion-aware press target scale (returns `1f` under reduced motion).
     */
    fun pressTargetScale(pressed: Boolean, reducedMotion: Boolean): Float =
        if (pressed && !reducedMotion) PRESS_SCALE_TARGET else 1f

    // Direct spring spec accessors for non-reduced callers (e.g., AnchoredDraggable snap spec).
    val SpatialExpressive: SpringSpec<Float> =
        spring(dampingRatio = SPATIAL_EXPRESSIVE_DAMPING, stiffness = SPATIAL_EXPRESSIVE_STIFFNESS)
    val SpatialSnappy: SpringSpec<Float> =
        spring(dampingRatio = SPATIAL_SNAPPY_DAMPING, stiffness = SPATIAL_SNAPPY_STIFFNESS)
    val SpatialGentle: SpringSpec<Float> =
        spring(dampingRatio = SPATIAL_GENTLE_DAMPING, stiffness = SPATIAL_GENTLE_STIFFNESS)
    val TactileBounce: SpringSpec<Float> =
        spring(dampingRatio = TACTILE_BOUNCE_DAMPING, stiffness = TACTILE_BOUNCE_STIFFNESS)
    val ScrubExpand: SpringSpec<Float> =
        spring(dampingRatio = SCRUB_EXPAND_DAMPING, stiffness = SCRUB_EXPAND_STIFFNESS)
    val EffectQuick: FiniteAnimationSpec<Float> =
        tween(durationMillis = EFFECT_QUICK_MS, easing = FastOutSlowInEasing)
}
