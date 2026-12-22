package com.biliwave.android.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.ui.theme.BiliWaveTheme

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
data class ToastNotice(
    val id: Long,
    val message: String,
    val tone: NoticeTone = NoticeTone.INFO,
    val actionLabel: String? = null,
)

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

    fun durationMs(tone: NoticeTone, hasAction: Boolean = false): Long =
        if (hasAction) {
            ACTION_DURATION_MS
        } else {
            when (tone) {
                NoticeTone.INFO -> INFO_DURATION_MS
                NoticeTone.SUCCESS -> SUCCESS_DURATION_MS
                NoticeTone.ERROR -> ERROR_DURATION_MS
            }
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
 * Theme-adaptive liquid-glass floating toast pill replacing the harsh default dark Material 3 Snackbar.
 *
 * - Light theme: frosted translucent white glass pill + fine border + dark text.
 * - Dark theme: obsidian translucent glass pill + subtle light border + crisp light text.
 * - Semantic accent sits strictly in the leading micro-icon (and soft error border for [NoticeTone.ERROR]).
 * - Tapping the pill dismisses it immediately.
 */
@Composable
fun BiliWaveToastBanner(
    notice: ToastNotice?,
    onDismiss: () -> Unit,
    onAction: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    var lastRendered by remember { mutableStateOf(notice) }
    if (notice != null) {
        lastRendered = notice
    }

    AnimatedVisibility(
        visible = notice != null,
        enter = fadeIn(animationSpec = tween(durationMillis = 180)) +
            slideInVertically(animationSpec = tween(durationMillis = 200)) { fullHeight -> fullHeight / 2 },
        exit = fadeOut(animationSpec = tween(durationMillis = 160)) +
            slideOutVertically(animationSpec = tween(durationMillis = 160)) { fullHeight -> fullHeight / 3 },
        modifier = modifier,
    ) {
        val rendered = lastRendered ?: return@AnimatedVisibility
        val isError = rendered.tone == NoticeTone.ERROR
        val borderColor = if (isError) {
            colorScheme.error.copy(alpha = 0.45f)
        } else {
            palette.glassBorder
        }
        val iconVector = when (rendered.tone) {
            NoticeTone.INFO -> Icons.Rounded.Info
            NoticeTone.SUCCESS -> Icons.Rounded.CheckCircle
            NoticeTone.ERROR -> Icons.Rounded.ErrorOutline
        }
        val iconTint = when (rendered.tone) {
            NoticeTone.INFO -> palette.accentCyan
            NoticeTone.SUCCESS -> palette.accentSuccess
            NoticeTone.ERROR -> colorScheme.error
        }

        Surface(
            onClick = onDismiss,
            shape = RoundedCornerShape(999.dp),
            color = palette.glassFillStrong,
            contentColor = colorScheme.onSurface,
            border = BorderStroke(1.dp, borderColor),
            shadowElevation = if (palette.isDark) 8.dp else 6.dp,
            modifier = Modifier.widthIn(max = 360.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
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
                    color = colorScheme.onSurface,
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
                            color = palette.accentCyan,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
