package com.biliwave.android.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import com.biliwave.android.ui.theme.BiliWaveMotion
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.LocalReducedMotion
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Semantic tone for lightweight floating feedback pills.
 */
enum class NoticeTone {
    INFO,
    SUCCESS,
    ERROR,
}

/**
 * Monotonically identified toast notice so identical consecutive messages still reset
 * the auto-dismiss timer and replace immediately without queueing.
 */
@Immutable
data class ToastNotice(
    val id: Long,
    val message: String,
    val tone: NoticeTone = NoticeTone.INFO,
    val actionLabel: String? = null,
)

/**
 * Dedicated 5-second safety-net state for reversible actions (queue removal, clear queue,
 * playlist removal) that must never be evicted by ordinary informational toasts (`BiliWave 3.0` §5.3).
 */
@Immutable
data class UndoBannerState(
    val id: Long,
    val message: String,
    val actionLabel: String = "撤销",
    val durationMs: Long = DEFAULT_DURATION_MS,
) {
    companion object {
        const val DEFAULT_DURATION_MS: Long = 5_000L
    }
}

/**
 * Pure, JVM-testable policy for tiered toast durations, automatic tone classification,
 * instant replacement ID generation, and L0 silent-feedback rules.
 */
object ToastNoticePolicy {
    const val INFO_DURATION_MS: Long = 1_600L
    const val SUCCESS_DURATION_MS: Long = 1_600L
    const val ERROR_DURATION_MS: Long = 3_200L
    const val ACTION_DURATION_MS: Long = 4_200L

    private val ERROR_KEYWORDS = listOf(
        "失败",
        "错误",
        "无效",
        "无法",
        "不能为空",
        "过期",
        "请粘贴",
        "请至少",
        "请输入",
        "未读取",
        "异常",
        "拒绝",
    )

    private val SUCCESS_KEYWORDS = listOf(
        "已复制",
        "已清理",
        "已清空",
        "已导入",
        "已导出",
        "已保存",
        "已创建",
        "已重命名",
        "已加入",
        "已设为",
        "已删除",
        "已整理",
        "已切换",
        "已另存",
        "已退出",
        "已清除",
        "已重新",
        "成功",
        "通过",
        "完成",
    )

    fun durationMs(tone: NoticeTone, hasAction: Boolean = false, messageLength: Int = 0): Long {
        if (hasAction) return ACTION_DURATION_MS
        val base = when (tone) {
            NoticeTone.INFO -> INFO_DURATION_MS
            NoticeTone.SUCCESS -> SUCCESS_DURATION_MS
            NoticeTone.ERROR -> return ERROR_DURATION_MS
        }
        return if (messageLength > 16) maxOf(base, 2_400L) else base
    }

    fun inferTone(message: String): NoticeTone {
        val trimmed = message.trim()
        if (ERROR_KEYWORDS.any { trimmed.contains(it) }) {
            return NoticeTone.ERROR
        }
        if (SUCCESS_KEYWORDS.any { trimmed.contains(it) }) {
            return NoticeTone.SUCCESS
        }
        return NoticeTone.INFO
    }

    /**
     * Produces a replacement [ToastNotice] with a strictly increasing ID so rapid posts
     * immediately replace the active pill and restart its auto-dismiss timer.
     */
    fun createReplacement(
        previous: ToastNotice?,
        message: String,
        tone: NoticeTone = inferTone(message),
        actionLabel: String? = null,
    ): ToastNotice? {
        val clean = message.trim()
        if (clean.isEmpty()) return null
        val nextId = (previous?.id ?: 0L) + 1L
        return ToastNotice(
            id = nextId,
            message = clean,
            tone = tone,
            actionLabel = actionLabel?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    // L0 silent rules: operations with immediate visual confirmation emit no toast.
    fun shouldEmitForPlaybackSpeedChange(): Boolean = false
    fun shouldEmitForSleepTimerChange(): Boolean = false
    fun shouldEmitForCacheLimitChange(): Boolean = false
    fun shouldEmitForDiscoverImport(autoPlay: Boolean): Boolean = !autoPlay
    fun shouldEmitForPlayModeCycle(silent: Boolean): Boolean = !silent
}

/**
 * High-contrast, near-opaque floating toast pill (`BiliWave 3.0` §2.2 & §4.4).
 *
 * - Uses `surfaceFloating` + `onSurfaceFloating` (inverted dark ink pill in light mode for AAA focus).
 * - Spring-driven enter/exit honoring [LocalReducedMotion].
 * - Supports horizontal flick-to-dismiss with spring snap-back.
 */
@Composable
fun BiliWaveToastBanner(
    notice: ToastNotice?,
    onDismiss: () -> Unit,
    onAction: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val dismissThresholdPx = with(LocalDensity.current) { 56.dp.toPx() }
    val dragOffsetX = remember { Animatable(0f) }

    var lastRendered by remember { mutableStateOf(notice) }
    if (notice != null) {
        lastRendered = notice
    }

    LaunchedEffect(notice?.id) {
        dragOffsetX.snapTo(0f)
    }

    AnimatedVisibility(
        visible = notice != null,
        enter = fadeIn(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
            slideInVertically(
                animationSpec = BiliWaveMotion.spatialSnappySpec<IntOffset>(reducedMotion),
            ) { fullHeight -> fullHeight / 2 },
        exit = fadeOut(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
            slideOutVertically(
                animationSpec = BiliWaveMotion.spatialSnappySpec<IntOffset>(reducedMotion),
            ) { fullHeight -> fullHeight / 3 },
        modifier = modifier,
    ) {
        val rendered = lastRendered ?: return@AnimatedVisibility
        val isDarkFloating = palette.surfaceFloating.copy(alpha = 1f).luminance() < 0.35f
        val isError = rendered.tone == NoticeTone.ERROR

        val iconVector = when (rendered.tone) {
            NoticeTone.INFO -> Icons.Rounded.Info
            NoticeTone.SUCCESS -> Icons.Rounded.CheckCircle
            NoticeTone.ERROR -> Icons.Rounded.ErrorOutline
        }
        val iconTint = when (rendered.tone) {
            NoticeTone.INFO -> if (isDarkFloating) palette.floatingInfoTint else palette.accentInfo
            NoticeTone.SUCCESS -> if (isDarkFloating) palette.floatingSuccessTint else palette.accentSuccess
            NoticeTone.ERROR -> if (isDarkFloating) palette.floatingErrorTint else palette.accentError
        }
        val actionTint = if (isDarkFloating) palette.floatingInfoTint else palette.accentInfo
        val borderColor = if (isError) {
            iconTint.copy(alpha = 0.55f)
        } else if (isDarkFloating) {
            palette.floatingBorderSubtle
        } else {
            palette.borderHairline
        }

        val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
        Surface(
            shape = pillShape,
            color = palette.surfaceFloating,
            contentColor = palette.onSurfaceFloating,
            border = BorderStroke(0.75.dp, borderColor),
            shadowElevation = 8.dp,
            modifier = Modifier
                .widthIn(max = 360.dp)
                .semantics {
                    liveRegion = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite
                }
                .graphicsLayer {
                    translationX = dragOffsetX.value
                    alpha = (1f - (abs(dragOffsetX.value) / (dismissThresholdPx * 2.5f))).coerceIn(0.35f, 1f)
                }
                .pointerInput(rendered.id, dismissThresholdPx, reducedMotion) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                dragOffsetX.snapTo(dragOffsetX.value + dragAmount)
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                dragOffsetX.animateTo(0f, BiliWaveMotion.spatialSnappySpec(reducedMotion))
                            }
                        },
                        onDragEnd = {
                            if (abs(dragOffsetX.value) >= dismissThresholdPx) {
                                onDismiss()
                            } else {
                                scope.launch {
                                    dragOffsetX.animateTo(0f, BiliWaveMotion.spatialSnappySpec(reducedMotion))
                                }
                            }
                        },
                    )
                },
        ) {
            Row(
                modifier = Modifier
                    .clip(pillShape)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = iconVector,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = rendered.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.onSurfaceFloating,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (rendered.actionLabel != null) {
                    TextButton(
                        onClick = { onAction(rendered.id) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = rendered.actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = actionTint,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Dedicated 5-second safety-net Undo banner primitive (`BiliWave 3.0` §5.3 & D-05).
 *
 * Visually distinguished from transient toasts by an explicit undo icon, rounded-card silhouette,
 * 44dp high-contrast Undo action pill, and flick-to-dismiss gesture.
 */
@Composable
fun BiliWaveUndoBanner(
    state: UndoBannerState?,
    onUndo: (Long) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val scope = rememberCoroutineScope()
    val dismissThresholdPx = with(LocalDensity.current) { 56.dp.toPx() }
    val dragOffsetX = remember { Animatable(0f) }

    var lastRendered by remember { mutableStateOf(state) }
    if (state != null) {
        lastRendered = state
    }

    LaunchedEffect(state?.id) {
        dragOffsetX.snapTo(0f)
    }

    AnimatedVisibility(
        visible = state != null,
        enter = fadeIn(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
            slideInVertically(
                animationSpec = BiliWaveMotion.spatialSnappySpec<IntOffset>(reducedMotion),
            ) { fullHeight -> fullHeight / 2 },
        exit = fadeOut(animationSpec = BiliWaveMotion.effectQuickSpec(reducedMotion)) +
            slideOutVertically(
                animationSpec = BiliWaveMotion.spatialSnappySpec<IntOffset>(reducedMotion),
            ) { fullHeight -> fullHeight / 3 },
        modifier = modifier,
    ) {
        val rendered = lastRendered ?: return@AnimatedVisibility
        val isDarkFloating = palette.surfaceFloating.copy(alpha = 1f).luminance() < 0.35f
        val accentTint = if (isDarkFloating) palette.floatingInfoTint else palette.accentInfo
        val borderColor = if (isDarkFloating) palette.floatingBorderStrong else palette.borderHairline
        val cardShape = RoundedCornerShape(BiliWaveRadius.Md)
        val actionPillShape = RoundedCornerShape(BiliWaveRadius.Full)

        Surface(
            shape = cardShape,
            color = palette.surfaceFloating,
            contentColor = palette.onSurfaceFloating,
            border = BorderStroke(0.75.dp, borderColor),
            shadowElevation = 8.dp,
            modifier = Modifier
                .widthIn(max = 380.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                }
                .graphicsLayer {
                    translationX = dragOffsetX.value
                    alpha = (1f - (abs(dragOffsetX.value) / (dismissThresholdPx * 2.5f))).coerceIn(0.35f, 1f)
                }
                .pointerInput(rendered.id, dismissThresholdPx, reducedMotion) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                dragOffsetX.snapTo(dragOffsetX.value + dragAmount)
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                dragOffsetX.animateTo(0f, BiliWaveMotion.spatialSnappySpec(reducedMotion))
                            }
                        },
                        onDragEnd = {
                            if (abs(dragOffsetX.value) >= dismissThresholdPx) {
                                onDismiss()
                            } else {
                                scope.launch {
                                    dragOffsetX.animateTo(0f, BiliWaveMotion.spatialSnappySpec(reducedMotion))
                                }
                            }
                        },
                    )
                },
        ) {
            Row(
                modifier = Modifier
                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Undo,
                    contentDescription = null,
                    tint = accentTint,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = rendered.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.onSurfaceFloating,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                        .clip(actionPillShape)
                        .clickable(
                            role = Role.Button,
                            onClick = {
                                haptics.crispClick()
                                onUndo(rendered.id)
                            },
                        )
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(actionPillShape)
                            .background(accentTint.copy(alpha = 0.16f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = rendered.actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = accentTint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
