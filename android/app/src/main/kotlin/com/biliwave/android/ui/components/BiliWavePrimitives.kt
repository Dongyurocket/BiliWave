package com.biliwave.android.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme

/**
 * 跨页面共享的 BiliWave Tactile Depth 统一组件原语。
 *
 * 严格遵循 4dp 网格、4 档圆角（8/12/16/24dp + Full）、44–48dp 最小触控热区、
 * 不透明色阶分层（告别无模糊伪毛玻璃）及 WCAG AA >= 4.5:1 对比度红线。
 */

/** 1. 极简单行顶栏：52dp 高度，`headlineMedium` 粗体标题 + 可选计数胶囊 + 右侧最多 2–3 个 48dp 图标动作。 */
@Composable
fun BiliWaveTopBar(
    title: String,
    countText: String? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (countText != null) {
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                    color = palette.surfaceSubtle,
                ) {
                    Text(
                        text = countText,
                        style = BiliWaveTextStyles.numericLabel,
                        color = palette.textSecondary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
        actions()
    }
}

/** 多选顶栏：`已选 N 首` + 全选/取消全选 + 完成，与 [BiliWaveTopBar] 保持同一基线高度。 */
@Composable
fun BiliWaveMultiSelectTopBar(
    selectedCount: Int,
    allSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    unitLabel: String = "首",
    selectAllLabel: String = "全选",
    cancelSelectAllLabel: String = "取消全选",
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "已选 $selectedCount $unitLabel",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onToggleSelectAll,
            modifier = Modifier.defaultMinSize(minHeight = BiliWaveSpacing.MinTouchTarget),
        ) {
            Text(if (allSelected) cancelSelectAllLabel else selectAllLabel)
        }
        TextButton(
            onClick = onDone,
            modifier = Modifier.defaultMinSize(minHeight = BiliWaveSpacing.MinTouchTarget),
        ) {
            Text("完成")
        }
    }
}

/**
 * 2. 统一分段控制器（发现子分页「推荐 | 收藏夹 | 搜索」与设置主题「跟随系统 | 浅色 | 深色」100% 同源）。
 *
 * 40dp 胶囊滑槽（`surfaceSubtle`，3dp 内边距）+ 抬升滑块（暗色 `surfaceElevated` / 浅色 `surfaceBase` + 轻投影）。
 */
@Composable
fun BiliWaveSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp),
        shape = RoundedCornerShape(BiliWaveRadius.Full),
        color = palette.surfaceSubtle,
        border = BorderStroke(0.75.dp, palette.borderSubtle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, label ->
                val isSelected = index == selectedIndex
                val thumbColor = when {
                    !isSelected -> Color.Transparent
                    palette.isDark -> Color.White.copy(alpha = 0.14f).compositeOver(palette.surfaceElevated)
                    else -> palette.surfaceBase
                }
                val thumbShadow = if (isSelected && !palette.isDark) 1.5.dp else 0.dp
                val thumbBorder = when {
                    !isSelected -> null
                    palette.isDark -> BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.28f))
                    else -> BorderStroke(0.75.dp, palette.borderHairline)
                }
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 34.dp),
                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                    color = thumbColor,
                    border = thumbBorder,
                    shadowElevation = thumbShadow,
                    onClick = { if (!isSelected) onSelect(index) },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) palette.textPrimary else palette.textSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 3. 筛选胶囊：选中 `brandSoftContainer` + `onBrandSoft`（或主强调 `brandPrimaryFill` + `onBrandPrimaryFill`），
 * 未选 `surfaceSubtle` + `textSecondary`。
 */
@Composable
fun BiliWaveFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    usePrimaryFill: Boolean = false,
    horizontalPadding: Dp = 12.dp,
) {
    val palette = BiliWaveTheme.colors
    val containerColor = when {
        selected && usePrimaryFill -> palette.brandPrimaryFill
        selected -> palette.brandSoftContainer
        else -> palette.surfaceSubtle
    }
    val contentColor = when {
        selected && usePrimaryFill -> palette.onBrandPrimaryFill
        selected -> palette.onBrandSoft
        else -> palette.textSecondary
    }
    val border = if (selected && !usePrimaryFill) {
        BorderStroke(0.75.dp, palette.brandPrimary.copy(alpha = 0.25f))
    } else {
        null
    }
    Surface(
        modifier = modifier.defaultMinSize(minHeight = 44.dp),
        shape = RoundedCornerShape(BiliWaveRadius.Full),
        color = containerColor,
        border = border,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

/** 兼容别称：统一转发至 [BiliWaveFilterChip]。 */
@Composable
fun BiliWavePillChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
) = BiliWaveFilterChip(
    text = text,
    selected = selected,
    onClick = onClick,
    modifier = modifier,
    leadingIcon = leadingIcon,
)

/**
 * 4. 统一填充搜索栏（46dp 高，`Radius.Md`，`surfaceSubtle` 底，聚焦时 `1.5dp brandPrimary` 描边）。
 */
@Composable
fun BiliWaveSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    onClear: () -> Unit = { onValueChange("") },
    showSearchActionButton: Boolean = false,
    searchEnabled: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val submit: () -> Unit = {
        keyboard?.hide()
        focus.clearFocus()
        if (searchEnabled) onSearch?.invoke()
    }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(BiliWaveRadius.Md)
    val borderStroke = if (focused) {
        BorderStroke(1.5.dp, palette.brandPrimary)
    } else {
        BorderStroke(0.75.dp, palette.borderHairline)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp),
        shape = shape,
        color = palette.surfaceSubtle,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = if (focused) palette.brandPrimary else palette.textMuted,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                    cursorBrush = SolidColor(palette.brandPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { submit() },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (value.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清空搜索词",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (showSearchActionButton && onSearch != null) {
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                        color = palette.brandPrimaryFill,
                        onClick = submit,
                        enabled = searchEnabled,
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Text(
                            text = "搜索",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.onBrandPrimaryFill,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 柔粉播放胶囊：`brandSoftContainer` + `onBrandSoft`（严格满足 WCAG AA 对比度）。 */
@Composable
fun BiliWavePlayPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String = "播放",
    enabled: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val contentColor = palette.onBrandSoft.copy(alpha = if (enabled) 1f else 0.45f)
    Surface(
        modifier = modifier.defaultMinSize(minHeight = 44.dp),
        shape = RoundedCornerShape(BiliWaveRadius.Full),
        color = palette.brandSoftContainer,
        onClick = onClick,
        enabled = enabled,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 圆形图标按钮：视觉圆径可控（默认 `36dp`），外层保证 `>= 44dp` 无障碍最小触控热区（`AU-20`）。
 */
@Composable
fun BiliWaveCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = BiliWaveTheme.colors.textSecondary,
    containerColor: Color = BiliWaveTheme.colors.surfaceSubtle,
    enabled: Boolean = true,
    sizeDp: Int = 36,
) {
    val touchSize = maxOf(sizeDp, 44).dp
    Box(
        modifier = modifier
            .size(touchSize)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(sizeDp.dp),
            shape = CircleShape,
            color = containerColor.copy(alpha = if (enabled) containerColor.alpha else 0.45f),
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = tint.copy(alpha = if (enabled) tint.alpha else 0.4f),
                    modifier = Modifier.size((sizeDp * 0.52f).dp),
                )
            }
        }
    }
}

/**
 * 不透明色阶分层卡片容器（`surfaceBase` + `0.75dp borderHairline` + 浅色轻投影，暗色 `0dp` 投影）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SoftCardContainer(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = BiliWaveRadius.Md,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (highlighted) palette.surfaceElevated else palette.surfaceBase
    val borderColor = if (highlighted) {
        palette.brandPrimary.copy(alpha = 0.28f)
    } else {
        palette.borderHairline
    }
    val containerModifier = if (onClick != null || onLongClick != null) {
        modifier
            .clip(shape)
            .combinedClickable(
                onClick = { onClick?.invoke() },
                onLongClick = onLongClick?.let { longClick ->
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        longClick()
                    }
                },
            )
    } else {
        modifier
    }
    Surface(
        modifier = containerModifier,
        shape = shape,
        color = fill,
        contentColor = palette.textPrimary,
        border = BorderStroke(0.75.dp, borderColor),
        shadowElevation = palette.cardElevation,
        content = content,
    )
}

/** 动态在播音律指示柱（叠加于正在播放的封面图上）。 */
@Composable
fun PlayingEqualizerOverlay(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = BiliWaveRadius.Sm,
) {
    val transition = rememberInfiniteTransition(label = "eq")
    val bar1 = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(420, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "eq1",
    )
    val bar2 = transition.animateFloat(
        initialValue = 0.9f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(540, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "eq2",
    )
    val bar3 = transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(380, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "eq3",
    )
    Canvas(modifier.clip(RoundedCornerShape(cornerRadius)).background(Color(0x8A0B0C10))) {
        val width = 3.dp.toPx()
        val step = width + 2.5.dp.toPx()
        val fullHeight = 14.dp.toPx()
        val baseline = center.y + fullHeight / 2f
        fun bar(x: Float, fraction: Float) {
            val height = fullHeight * fraction
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(x - width / 2f, baseline - height),
                size = Size(width, height),
                cornerRadius = CornerRadius(width / 2f),
            )
        }
        bar(center.x - step, bar1.value)
        bar(center.x, bar2.value)
        bar(center.x + step, bar3.value)
    }
}

// Reserve the part label before ellipsizing a long collection title.
@Composable
internal fun CompactTrackTitle(
    title: String,
    suffix: String,
    color: Color,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
) {
    val style = MaterialTheme.typography.titleSmall
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title.removeSuffix(suffix).trimEnd(),
            textAlign = if (suffix.isEmpty()) TextAlign.Start else TextAlign.End,
            style = style,
            fontWeight = fontWeight,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix.trimStart(),
                style = style,
                fontWeight = fontWeight,
                color = color,
                maxLines = 1,
                modifier = Modifier.padding(start = 2.dp),
            )
        }
    }
}

/**
 * 5. 全端唯一标准曲目行（覆盖 曲库 / 歌单 / 播放队列）：
 * - 标准模式：`48dp` 封面（`Radius.Sm`）+ `titleSmall` + `bodySmall` + 在播音律 + `44dp MoreVert`。
 * - 紧凑模式（播放队列）：`40dp` 封面（`Radius.Xs`）+ 自定义右侧调序/移除按钮（`44dp` 热区）。
 * - 严禁在 `brandSoftContainer` 上使用青色文字；高亮行副标题使用 `onBrandSoft`（AA 达标）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BiliWaveTrackRow(
    title: String,
    subtitle: String,
    coverUrl: String?,
    isPlayingCurrent: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    titleSuffix: String = "",
    isCached: Boolean = false,
    isFavorite: Boolean = false,
    badgeText: String? = null,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val highlight = isPlayingCurrent || (selectionMode && selected)
    val thumbSize = if (compact) 40 else 48
    val thumbCorner = if (compact) BiliWaveRadius.Xs else BiliWaveRadius.Sm
    val rowCorner = BiliWaveRadius.Sm
    val rowMinHeight = if (compact) 56.dp else 64.dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(rowCorner))
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() else onClick() },
                onLongClick = if (selectionMode) {
                    null
                } else {
                    onLongClick?.let { longPress ->
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            longPress()
                        }
                    }
                },
            ),
        shape = RoundedCornerShape(rowCorner),
        color = if (highlight) palette.brandSoftContainer else Color.Transparent,
        contentColor = palette.textPrimary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = rowMinHeight)
                .padding(start = 8.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() },
                )
            }
            Box(modifier = Modifier.size(thumbSize.dp)) {
                ArtworkThumb(
                    coverUrl = coverUrl,
                    sizeDp = thumbSize,
                    cornerRadiusDp = if (compact) 8 else 12,
                    contentDescription = title,
                    modifier = Modifier.border(
                        width = 0.5.dp,
                        color = palette.borderHairline,
                        shape = RoundedCornerShape(thumbCorner),
                    ),
                )
                if (isPlayingCurrent) {
                    PlayingEqualizerOverlay(
                        cornerRadius = thumbCorner,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CompactTrackTitle(
                        title = title,
                        suffix = titleSuffix,
                        fontWeight = if (isPlayingCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isPlayingCurrent) palette.onBrandSoft else palette.textPrimary,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!badgeText.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(BiliWaveRadius.Full),
                            color = if (highlight) palette.brandPrimaryFill else palette.brandSoftContainer,
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (highlight) palette.onBrandPrimaryFill else palette.onBrandSoft,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (isCached) {
                        Icon(
                            imageVector = Icons.Rounded.DownloadDone,
                            contentDescription = "离线可用",
                            tint = palette.accentSuccess,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (highlight) palette.onBrandSoft.copy(alpha = 0.85f) else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!selectionMode) {
                if (trailingContent != null) {
                    trailingContent()
                } else {
                    if (isFavorite) {
                        Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = "已收藏",
                            tint = palette.brandPrimary,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(16.dp),
                        )
                    }
                    if (onMoreClick != null) {
                        IconButton(
                            onClick = onMoreClick,
                            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "更多操作",
                                tint = if (highlight) palette.onBrandSoft else palette.textMuted,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 16:10 封面图通用容器（发现页精选横滑卡与发现列表行共用）。 */
@Composable
fun MediaCoverBox(
    coverUrl: String?,
    cornerRadius: Dp,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    durationLabel: String? = null,
    isPlaying: Boolean = false,
    showCornerPlayBadge: Boolean = false,
    enableCrossfade: Boolean = false,
) {
    val context = LocalContext.current
    val palette = BiliWaveTheme.colors
    val normalizedUrl = remember(coverUrl) { BiliImageHeaders.normalizeImageUrl(coverUrl) }
    val sizePx = with(LocalDensity.current) {
        if (showCornerPlayBadge) 210.dp.roundToPx() else 76.dp.roundToPx()
    }
    var imageLoaded by remember(normalizedUrl) { mutableStateOf(false) }
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(palette.brandSoftContainer, palette.surfaceElevated, palette.infoSoftContainer),
                ),
            )
            .border(0.5.dp, palette.borderHairline, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageLoaded) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = palette.textMuted.copy(alpha = 0.65f),
                modifier = Modifier.size(22.dp),
            )
        }
        if (normalizedUrl != null) {
            val request = remember(context, normalizedUrl, sizePx, enableCrossfade) {
                ImageRequest.Builder(context)
                    .data(normalizedUrl)
                    .size(sizePx, (sizePx * 0.625f).toInt().coerceAtLeast(1))
                    .crossfade(if (enableCrossfade) 220 else 0)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onSuccess = { imageLoaded = true },
                onError = { imageLoaded = false },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (showCornerPlayBadge) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xBA0B0C10)),
                        ),
                    ),
            )
            Surface(
                shape = CircleShape,
                color = palette.brandPrimaryFill,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .size(30.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = palette.onBrandPrimaryFill,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (isPlaying) {
            PlayingEqualizerOverlay(
                cornerRadius = cornerRadius,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (!durationLabel.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xCC0B0C10),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(if (showCornerPlayBadge) 8.dp else 4.dp),
            ) {
                Text(
                    text = durationLabel,
                    style = BiliWaveTextStyles.numericLabelSmall,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

/**
 * 6a. 发现页精选横滑卡（210dp 宽，16:10 封面 + 底部暗角渐变 + 时长胶囊 + 悬浮播放键）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BiliWaveFeaturedMediaCard(
    inLibrary: Boolean,
    onAdd: () -> Unit,
    title: String,
    subtitle: String,
    coverUrl: String?,
    durationLabel: String?,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    isImporting: Boolean = false,
    onMore: (() -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(BiliWaveRadius.Md)
    Surface(
        modifier = modifier
            .width(210.dp)
            .clip(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
        shape = shape,
        color = if (isPlaying) palette.brandSoftContainer else palette.surfaceBase,
        border = BorderStroke(
            width = 0.75.dp,
            color = if (isPlaying) palette.brandPrimary.copy(alpha = 0.4f) else palette.borderHairline,
        ),
        shadowElevation = palette.cardElevation,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box {
                MediaCoverBox(
                    coverUrl = coverUrl,
                    cornerRadius = BiliWaveRadius.Md,
                    contentDescription = title,
                    durationLabel = durationLabel,
                    isPlaying = isPlaying,
                    showCornerPlayBadge = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.6f),
                )
                if (onMore != null) {
                    IconButton(onClick = onMore, modifier = Modifier.align(Alignment.TopStart).size(48.dp)) {
                        Icon(
                            Icons.Rounded.MoreVert,
                            contentDescription = "更多操作",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp).background(Color.Black.copy(alpha = 0.58f), CircleShape)
                                .padding(5.dp),
                        )
                    }
                }
                IconButton(
                    onClick = { if (!inLibrary && !isImporting) onAdd() },
                    modifier = Modifier.align(Alignment.TopEnd).size(48.dp),
                ) {
                    Box(
                        modifier = Modifier.size(32.dp).background(Color.Black.copy(alpha = 0.58f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isImporting) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                                contentDescription = if (inLibrary) "已在曲库" else "加入曲库",
                                tint = if (inLibrary) palette.accentSuccess else Color.White,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isPlaying) palette.onBrandSoft else palette.textPrimary,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isPlaying) palette.onBrandSoft.copy(alpha = 0.85f) else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 6b. 发现页 16:10 列表媒体行（`76 × 48dp` 缩略图 + 右下角时长微标 + `infoSoftContainer` 标签 + 单条 `+` 加载态）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BiliWaveMediaRow(
    title: String,
    subtitle: String,
    coverUrl: String?,
    durationLabel: String?,
    inLibrary: Boolean,
    isPlaying: Boolean,
    isImporting: Boolean = false,
    showSelectedUpBadge: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onPlay: () -> Unit,
    onAdd: () -> Unit,
    onMore: () -> Unit,
    onToggleSelect: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(BiliWaveRadius.Sm)
    val highlight = isPlaying || (selectionMode && selected)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (selectionMode && inLibrary) 0.55f else 1f)
            .clip(shape)
            .combinedClickable(
                onClick = {
                    if (selectionMode) {
                        if (!inLibrary) onToggleSelect()
                    } else {
                        onPlay()
                    }
                },
                onLongClick = if (selectionMode) {
                    null
                } else {
                    onLongClick?.let { longPress ->
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            longPress()
                        }
                    }
                },
            ),
        shape = shape,
        color = if (highlight) palette.brandSoftContainer else Color.Transparent,
        contentColor = palette.textPrimary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { if (!inLibrary) onToggleSelect() },
                    enabled = !inLibrary,
                )
            }
            MediaCoverBox(
                coverUrl = coverUrl,
                cornerRadius = BiliWaveRadius.Sm,
                contentDescription = title,
                durationLabel = durationLabel,
                isPlaying = isPlaying,
                modifier = Modifier.size(width = 76.dp, height = 48.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isPlaying) palette.onBrandSoft else palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (showSelectedUpBadge) {
                        // Isolated infoSoftContainer + onInfoSoft (NEVER cyan on pink container!)
                        Surface(
                            shape = RoundedCornerShape(BiliWaveRadius.Full),
                            color = palette.infoSoftContainer,
                        ) {
                            Text(
                                text = "精选 UP",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.onInfoSoft,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (highlight) palette.onBrandSoft.copy(alpha = 0.85f) else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (selectionMode && inLibrary) {
                    Text(
                        text = "已在曲库",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted,
                    )
                }
            }
            if (!selectionMode) {
                IconButton(
                    onClick = { if (!isImporting) onAdd() },
                    enabled = !isImporting,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    if (isImporting) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = palette.brandPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                            contentDescription = if (inLibrary) "已在曲库" else "加入曲库",
                            tint = if (inLibrary) palette.accentSuccess else palette.accentInfo,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onMore,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = if (highlight) palette.onBrandSoft else palette.textMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** 7. 统一底部抽屉容器：`surfaceBase` + `24dp` 顶角 + 居中 `36×4dp` 拖拽条。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiliWaveModalSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = BiliWaveTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = BiliWaveRadius.Lg, topEnd = BiliWaveRadius.Lg),
        containerColor = palette.surfaceBase,
        contentColor = palette.textPrimary,
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Full))
                        .background(palette.textMuted.copy(alpha = 0.4f)),
                )
            }
        },
        content = content,
    )
}

/** 8. 统一弹窗容器：`surfaceElevated` + `24dp` 圆角。 */
@Composable
fun BiliWaveDialog(
    onDismissRequest: () -> Unit,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    AlertDialog(
        onDismissRequest = onDismissRequest,
        shape = RoundedCornerShape(BiliWaveRadius.Lg),
        containerColor = palette.surfaceElevated,
        titleContentColor = palette.textPrimary,
        textContentColor = palette.textSecondary,
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}

/** 9. 呼吸态 Shimmer 骨架屏（发现页：横滑卡 + 5 条 76×48dp 占位行）。 */
@Composable
fun DiscoverSkeletonList(
    showFeaturedRail: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val shimmerAlpha = rememberShimmerAlpha()
    val boneColor = palette.surfaceSubtle.copy(alpha = shimmerAlpha)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (showFeaturedRail) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                userScrollEnabled = false,
            ) {
                items(3) {
                    Column(
                        modifier = Modifier
                            .width(210.dp)
                            .clip(RoundedCornerShape(BiliWaveRadius.Md))
                            .background(palette.surfaceBase)
                            .border(0.75.dp, palette.borderSubtle, RoundedCornerShape(BiliWaveRadius.Md)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1.6f)
                                .background(boneColor),
                        )
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.88f)
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(boneColor),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.55f)
                                    .height(12.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(boneColor),
                            )
                        }
                    }
                }
            }
        }
        repeat(5) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 76.dp, height = 48.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .background(boneColor),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.82f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(boneColor),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.48f)
                            .height(11.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(boneColor),
                    )
                }
            }
        }
    }
}

/** 曲库骨架屏占位行。 */
@Composable
fun LibrarySkeletonList(modifier: Modifier = Modifier) {
    val palette = BiliWaveTheme.colors
    val shimmerAlpha = rememberShimmerAlpha()
    val boneColor = palette.surfaceSubtle.copy(alpha = shimmerAlpha)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(6) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .background(boneColor),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(boneColor),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.45f)
                            .height(11.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(boneColor),
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberShimmerAlpha(): Float {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.42f,
        targetValue = 0.88f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "shimmerAlpha",
    )
    return alpha
}

/** 抽屉 4 宫格高频动作砖。 */
@Composable
fun DrawerQuickActionTile(
    label: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Surface(
        modifier = modifier.heightIn(min = 56.dp),
        shape = RoundedCornerShape(BiliWaveRadius.Sm),
        color = palette.surfaceSubtle,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 抽屉紧凑次级动作行（48dp 最小触控高度）。 */
@Composable
fun DrawerSheetActionRow(
    label: String,
    icon: ImageVector,
    tint: Color,
    labelColor: Color = BiliWaveTheme.colors.textPrimary,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = labelColor,
        )
    }
}

/** 抽屉标题区的状态微标（使用实心柔底色阶，保证 AA 对比度）。 */
@Composable
fun DrawerMetaBadge(text: String, tint: Color) {
    val palette = BiliWaveTheme.colors
    val (bg, fg) = when (tint) {
        palette.brandPrimary -> palette.brandSoftContainer to palette.onBrandSoft
        palette.accentInfo -> palette.infoSoftContainer to palette.onInfoSoft
        palette.accentViolet -> palette.violetSoftContainer to palette.onVioletSoft
        palette.accentSuccess -> palette.successSoftContainer to palette.onSuccessSoft
        else -> palette.surfaceSubtle to tint
    }
    Surface(
        shape = RoundedCornerShape(BiliWaveRadius.Full),
        color = bg,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

/** 统一空态 / 错误态：圆底柔色图标 + 主副文案 + 可选主/次操作按钮。 */
@Composable
fun BiliWaveEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    iconTint: Color = BiliWaveTheme.colors.brandPrimary,
    primaryActionLabel: String? = null,
    primaryActionIcon: ImageVector? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    secondaryActionIcon: ImageVector? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = palette.surfaceSubtle,
            border = BorderStroke(0.75.dp, palette.borderHairline),
            modifier = Modifier.size(64.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(30.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
        if ((primaryActionLabel != null && onPrimaryAction != null) ||
            (secondaryActionLabel != null && onSecondaryAction != null)
        ) {
            Spacer(modifier = Modifier.height(18.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                primaryActionLabel?.let { label ->
                    onPrimaryAction?.let { action ->
                        FilledTonalButton(
                            onClick = action,
                            modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                        ) {
                            if (primaryActionIcon != null) {
                                Icon(
                                    imageVector = primaryActionIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(label)
                        }
                    }
                }
                secondaryActionLabel?.let { label ->
                    onSecondaryAction?.let { action ->
                        OutlinedButton(
                            onClick = action,
                            modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                        ) {
                            if (secondaryActionIcon != null) {
                                Icon(
                                    imageVector = secondaryActionIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(label)
                        }
                    }
                }
            }
        }
    }
}

/** 底部浮动多选栏的单个动作。 */
data class BiliWaveBatchAction(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit,
)

/** 底部固定浮动多选操作栏：`surfaceElevated` 卡片 + 48dp 触控热区。 */
@Composable
fun BiliWaveBatchBar(
    actions: List<BiliWaveBatchAction>,
    modifier: Modifier = Modifier,
) {
    if (actions.isEmpty()) return
    SoftCardContainer(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = BiliWaveRadius.Md,
        highlighted = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEach { action ->
                BiliWaveBatchActionButton(
                    action = action,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun BiliWaveBatchActionButton(
    action: BiliWaveBatchAction,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val baseTint = if (action.isDestructive) palette.accentError else palette.textPrimary
    val tint = if (action.enabled) baseTint else baseTint.copy(alpha = 0.35f)
    Column(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(enabled = action.enabled, onClick = action.onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = action.label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
