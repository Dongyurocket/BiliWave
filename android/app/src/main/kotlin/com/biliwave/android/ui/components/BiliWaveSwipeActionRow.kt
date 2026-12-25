package com.biliwave.android.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.biliwave.android.ui.theme.BiliWaveMotion
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.LocalReducedMotion
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

internal val LocalListSwipeGesturesEnabled = compositionLocalOf { true }

/**
 * Coordinates single-row mutual exclusion across list swipe rows (`BiliWave 3.0` §4.3).
 *
 * When a new row claims active swipe ownership (or when an outer scroll calls [resetAll]),
 * any previously open row smoothly rebounds back to rest.
 */
@Stable
class SwipeRowCoordinator {
    private val _activeRowKey = mutableStateOf<String?>(null)
    val activeRowKey: String? get() = _activeRowKey.value

    fun claim(rowKey: String) {
        _activeRowKey.value = rowKey
    }

    fun release(rowKey: String) {
        if (_activeRowKey.value == rowKey) {
            _activeRowKey.value = null
        }
    }

    fun resetAll() {
        _activeRowKey.value = null
    }
}

val LocalSwipeRowCoordinator = compositionLocalOf { SwipeRowCoordinator() }

internal object SwipeMath {
    val coverThreshold = 68.dp
    val coverLimit = 108.dp
    val miniThreshold = 72.dp
    val edgeExclusionZone: Dp = 28.dp

    fun playerHorizontal(x: Float, y: Float) = abs(x) >= abs(y) * 1.6f

    fun rowHorizontal(x: Float, y: Float, slop: Float) =
        abs(x) > slop * 1.5f && abs(x) >= abs(y) * 1.8f

    fun rowThreshold(width: Int, density: Float, destructive: Boolean): Float =
        if (destructive) maxOf(112f * density, width * 0.40f)
        else maxOf(96f * density, width * 0.34f)

    /**
     * Returns true when [downX] lands inside the left or right system edge-back exclusion zone
     * (`28.dp` by default), so the swipe row yields 100% cleanly to Android edge-back / predictive back.
     */
    fun isInEdgeExclusionZone(downX: Float, rowWidthPx: Int, edgeExclusionPx: Float): Boolean {
        if (rowWidthPx <= 0 || edgeExclusionPx <= 0f) return false
        return downX < edgeExclusionPx || downX > (rowWidthPx - edgeExclusionPx)
    }

    // Resist travel beyond the trigger without changing the release distance.
    fun resistedOffset(x: Float, threshold: Float): Float {
        val extra = abs(x) - threshold
        if (extra <= 0f) return x
        val travel = threshold + extra / (1f + 3f * extra / threshold)
        return if (x > 0f) travel else -travel
    }

    fun reached(distance: Float, threshold: Float) = abs(distance) >= threshold
}

// White meets AA through luminance 1.05 / 4.5 - 0.05. Above it black meets AA.
internal fun swipeForeground(background: Color): Color =
    if (background.luminance() <= 1.05f / 4.5f - 0.05f) Color.White else Color.Black

@Immutable
internal class SwipeAction(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val destructive: Boolean = false,
    val contentColor: Color = swipeForeground(color),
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
    if (!enabled || (startToEnd == null && endToStart == null)) {
        Box(modifier.fillMaxWidth()) { content() }
        return
    }

    val start by rememberUpdatedState(startToEnd)
    val end by rememberUpdatedState(endToStart)

    val a11yCustomActions = remember(startToEnd?.label, endToStart?.label) {
        buildList {
            if (startToEnd != null) {
                add(CustomAccessibilityAction(label = startToEnd.label) {
                    start?.onTrigger()
                    true
                })
            }
            if (endToStart != null) {
                add(CustomAccessibilityAction(label = endToStart.label) {
                    end?.onTrigger()
                    true
                })
            }
        }
    }
    val a11yModifier = if (a11yCustomActions.isNotEmpty()) {
        Modifier.semantics { customActions = a11yCustomActions }
    } else {
        Modifier
    }

    if (!LocalListSwipeGesturesEnabled.current) {
        Box(modifier.fillMaxWidth().then(a11yModifier)) { content() }
        return
    }

    val notify by rememberUpdatedState(onSwipeActive)
    val coordinator = LocalSwipeRowCoordinator.current
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val scope = rememberCoroutineScope()

    val offsetAnim = remember(rowKey) { Animatable(0f) }
    var currentOffset by remember(rowKey) { mutableFloatStateOf(0f) }
    var swipeSide by remember(rowKey) { mutableIntStateOf(0) }
    var armed by remember(rowKey) { mutableStateOf(false) }
    var rebound by remember(rowKey) { mutableStateOf<Job?>(null) }

    // BW-050: observe coordinator.activeRowKey via snapshotFlow in LaunchedEffect rather than
    // reading it in Composition, preventing 1-row swipe from recomposing 10-15 sibling rows.
    LaunchedEffect(coordinator, rowKey, reducedMotion) {
        snapshotFlow { coordinator.activeRowKey }
            .distinctUntilChanged()
            .collect { activeKey ->
                if (activeKey != rowKey && (currentOffset != 0f || swipeSide != 0)) {
                    armed = false
                    rebound?.cancel()
                    offsetAnim.snapTo(currentOffset)
                    offsetAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                    ) {
                        currentOffset = value
                    }
                    swipeSide = 0
                }
            }
    }

    DisposableEffect(rowKey, coordinator) {
        onDispose {
            rebound?.cancel()
            coordinator.release(rowKey)
            notify(rowKey, false)
        }
    }

    val iconScale by animateFloatAsState(
        targetValue = if (armed) 1.15f else 0.90f,
        animationSpec = BiliWaveMotion.tactileBounceSpec(reducedMotion),
        label = "swipeIconScale",
    )

    Box(
        modifier
            .fillMaxWidth()
            .then(a11yModifier)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .pointerInput(rowKey, direction, startToEnd?.destructive, endToStart?.destructive, reducedMotion) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val edgePx = SwipeMath.edgeExclusionZone.toPx()
                    if (SwipeMath.isInEdgeExclusionZone(down.position.x, size.width, edgePx)) {
                        return@awaitEachGesture
                    }

                    val slop = viewConfiguration.touchSlop
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    var locked = false
                    var ticked = false
                    var dragDistance = 0f
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed) break
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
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
                                coordinator.claim(rowKey)
                                notify(rowKey, true)
                            }
                            change.consume()
                            val side = when {
                                action == null || x == 0f -> 0
                                x > 0f -> 1
                                else -> -1
                            }
                            if (side != swipeSide) {
                                if (ticked) {
                                    haptics.thresholdDeactivate()
                                }
                                ticked = false
                            }
                            swipeSide = side
                            if (action == null || side == 0) {
                                dragDistance = 0f
                                currentOffset = 0f
                                armed = false
                                if (!change.pressed) break
                                continue
                            }
                            val threshold = SwipeMath.rowThreshold(size.width, density, action.destructive)
                            val nowArmed = SwipeMath.reached(x, threshold)
                            armed = nowArmed
                            dragDistance = SwipeMath.resistedOffset(x, threshold)
                            currentOffset = dragDistance * direction
                            if (!nowArmed && ticked) {
                                haptics.thresholdDeactivate()
                                ticked = false
                            } else if (nowArmed && !ticked) {
                                haptics.thresholdActivate()
                                ticked = true
                            }
                            if (!change.pressed) {
                                if (nowArmed) {
                                    if (action.destructive) {
                                        haptics.errorReject()
                                    } else {
                                        haptics.crispClick()
                                    }
                                    action.onTrigger()
                                }
                                break
                            }
                        }
                    } finally {
                        if (locked) {
                            val releaseVelocityX = velocityTracker.calculateVelocity().x
                                .coerceIn(-3600f, 3600f)
                            armed = false
                            coordinator.release(rowKey)
                            notify(rowKey, false)
                            rebound = scope.launch {
                                offsetAnim.snapTo(currentOffset)
                                offsetAnim.animateTo(
                                    targetValue = 0f,
                                    animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                                    initialVelocity = releaseVelocityX,
                                ) {
                                    currentOffset = value
                                }
                                swipeSide = 0
                            }
                        }
                    }
                }
            },
    ) {
        val action = if (swipeSide > 0) start else end
        if (swipeSide != 0 && action != null) {
            Box(
                Modifier
                    .matchParentSize()
                    .drawWithContent {
                        val liveOffset = currentOffset
                        val absOffset = abs(liveOffset)
                        if (absOffset > 0.5f) {
                            val left = if (liveOffset > 0f) 0f else size.width - absOffset
                            clipRect(left = left, right = left + absOffset) {
                                this@drawWithContent.drawContent()
                            }
                        }
                    }
                    .background(action.color)
                    .padding(horizontal = 10.dp),
                contentAlignment = if (swipeSide > 0) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Column(
                    Modifier.graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(action.icon, null, Modifier.size(20.dp), tint = action.contentColor)
                    Text(action.label, color = action.contentColor, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Box(Modifier.graphicsLayer { translationX = currentOffset }) { content() }
    }
}
