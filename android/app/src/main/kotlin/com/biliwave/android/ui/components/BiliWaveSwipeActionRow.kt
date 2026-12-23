package com.biliwave.android.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.biliwave.android.ui.theme.BiliWaveRadius
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalListSwipeGesturesEnabled = compositionLocalOf { true }

internal object SwipeMath {
    val coverThreshold = 68.dp
    val coverLimit = 108.dp
    val miniThreshold = 72.dp

    fun playerHorizontal(x: Float, y: Float) = abs(x) >= abs(y) * 1.6f

    fun rowHorizontal(x: Float, y: Float, slop: Float) =
        abs(x) > slop * 1.5f && abs(x) >= abs(y) * 1.8f

    fun rowThreshold(width: Int, density: Float, destructive: Boolean): Float =
        if (destructive) maxOf(112f * density, width * 0.40f)
        else maxOf(96f * density, width * 0.34f)

    // Resist travel beyond the trigger without changing the release distance.
    fun resistedOffset(x: Float, threshold: Float): Float {
        val extra = abs(x) - threshold
        if (extra <= 0f) return x
        val travel = threshold + extra / (1f + 3f * extra / threshold)
        return if (x > 0f) travel else -travel
    }

    fun reached(distance: Float, threshold: Float) = abs(distance) >= threshold
}

internal class SwipeAction(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val destructive: Boolean = false,
    val onTrigger: () -> Unit,
)

@Composable
internal fun BiliWaveSwipeActionRow(
    rowKey: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    startToEnd: SwipeAction? = null,
    endToStart: SwipeAction? = null,
    onSwipeActive: (String, Boolean) -> Unit = { _, _ -> },
    content: @Composable () -> Unit,
) {
    if (!enabled || !LocalListSwipeGesturesEnabled.current || (startToEnd == null && endToStart == null)) {
        Box(modifier.fillMaxWidth()) { content() }
        return
    }

    val start by rememberUpdatedState(startToEnd)
    val end by rememberUpdatedState(endToStart)
    val notify by rememberUpdatedState(onSwipeActive)
    val haptic = LocalHapticFeedback.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val scope = rememberCoroutineScope()
    var offset by remember(rowKey) { mutableFloatStateOf(0f) }
    var armed by remember(rowKey) { mutableStateOf(false) }
    var rebound by remember(rowKey) { mutableStateOf<Job?>(null) }

    DisposableEffect(rowKey) {
        onDispose {
            rebound?.cancel()
            notify(rowKey, false)
        }
    }

    Box(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .pointerInput(rowKey, direction, startToEnd?.destructive, endToStart?.destructive) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    var locked = false
                    var ticked = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed) break
                            val delta = change.position - down.position
                            val x = delta.x * direction
                            val action = if (x > 0f) start else end
                            if (!locked) {
                                if (!change.pressed) break
                                if (!SwipeMath.rowHorizontal(x, delta.y, slop)) {
                                    if (abs(delta.y) > slop) break
                                    continue
                                }
                                if (action == null) break
                                locked = true
                                rebound?.cancel()
                                notify(rowKey, true)
                            }
                            change.consume()
                            if (action == null) {
                                offset = 0f
                                armed = false
                                if (!change.pressed) break
                                continue
                            }
                            val threshold = SwipeMath.rowThreshold(size.width, density, action.destructive)
                            armed = SwipeMath.reached(x, threshold)
                            offset = SwipeMath.resistedOffset(x, threshold)
                            if (armed && !ticked) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                ticked = true
                            }
                            if (!change.pressed) {
                                if (armed) action.onTrigger()
                                break
                            }
                        }
                    } finally {
                        if (locked) {
                            armed = false
                            notify(rowKey, false)
                            rebound = scope.launch {
                                Animatable(offset).animateTo(0f, spring()) { offset = value }
                            }
                        }
                    }
                }
            },
    ) {
        val action = if (offset > 0f) start else end
        if (offset != 0f && action != null) {
            Box(
                Modifier.matchParentSize()
                    .drawWithContent {
                        val left = if (offset * direction > 0f) 0f else size.width - abs(offset)
                        clipRect(left = left, right = left + abs(offset)) { this@drawWithContent.drawContent() }
                    }
                    .background(action.color)
                    .padding(horizontal = 10.dp),
                contentAlignment = if (offset > 0f) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Column(
                    Modifier.scale(if (armed) 1.12f else 0.9f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(action.icon, null, Modifier.size(20.dp), tint = Color.White)
                    Text(action.label, color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Box(Modifier.offset { IntOffset(offset.roundToInt(), 0) }) { content() }
    }
}
