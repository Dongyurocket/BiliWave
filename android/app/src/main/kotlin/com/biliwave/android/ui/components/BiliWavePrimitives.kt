package com.biliwave.android.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.ui.theme.BiliWaveMotion
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.LocalReducedMotion
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import kotlin.math.roundToInt

/**
 * 跨页面共享的 BiliWave 3.0 统一组件原语（Editorial Obsidian & Porcelain）。
 *
 * 严格遵循：
 * - 4dp 网格与 5 档圆角（6/8/12/16/24dp + Full）；
 * - 热区与视觉解耦（外层透明 `44dp` 热区，内部紧凑可见胶囊，全面消灭裸 `Surface(onClick)` 撑胖畸变）；
 * - 三层语义按钮家族（Primary / Secondary / Destructive）与圆形播放钮光学居中规范；
 * - Draw Phase 零重组骨架屏与 `isPlaying` / `LocalReducedMotion` 门控音律柱；
 * - WCAG AA >= 4.5:1 对比度与 5 级 `BiliWaveHaptics`。
 */

/** 播放三角形在圆形主钮内的水平光学居中右移量（对齐桌面端 Dock 视觉精调）。 */
val BiliWavePlayIconOpticalOffsetX: Dp = 1.5.dp

/** 1. 极简单行顶栏：52dp 高度，粗体标题 + 可选计数胶囊 + 右侧最多 2–3 个 48dp 图标动作。 */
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
                    color = palette.surfaceRecessed,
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
 * 2. 统一分段控制器（BiliWave 3.0 §2.4）。
 *
 * - 彻底摒弃内部 `Surface(onClick)`，杜绝 48dp 隐形撑胖与上下 12dp 悬空畸变；
 * - 外层透明容器保证 `44dp` 无障碍触控热区，内部可见滑槽严格锁定 `38dp`（常规）或 `34dp`（紧凑）；
 * - 四周均等 `3dp` 内边距 + `fillMaxHeight()` 连续滑动指示块（`surfaceActiveThumb` + `SpatialSnappy` 弹簧）。
 */
@Composable
fun BiliWaveSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val safeSelected = selectedIndex.coerceIn(0, options.lastIndex)
    val trackHeight = if (compact) 34.dp else 38.dp
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = BiliWaveSpacing.MinTouchTarget),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(pillShape)
                .background(palette.surfaceRecessed)
                .border(0.75.dp, palette.borderSubtle, pillShape)
                .padding(3.dp),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val slotWidth = maxWidth / options.size.toFloat()
                val thumbOffset by animateDpAsState(
                    targetValue = slotWidth * safeSelected,
                    animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                    label = "segmentedThumbOffset",
                )
                val thumbShadow = if (!palette.isDark) 1.5.dp else 0.dp
                val thumbBorderColor = if (palette.isDark) {
                    palette.borderHairline
                } else {
                    palette.borderHairline
                }

                // Sliding active thumb strictly fills the inner track height with uniform 3dp inset.
                Box(
                    modifier = Modifier
                        .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                        .width(slotWidth)
                        .fillMaxHeight()
                        .shadow(elevation = thumbShadow, shape = pillShape, clip = false)
                        .clip(pillShape)
                        .background(palette.surfaceActiveThumb)
                        .border(0.75.dp, thumbBorderColor, pillShape),
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    options.forEachIndexed { index, label ->
                        val isSelected = index == safeSelected
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(pillShape)
                                .clickable(
                                    enabled = enabled,
                                    role = Role.Tab,
                                    onClick = {
                                        if (!isSelected) {
                                            haptics.microTick()
                                            onSelect(index)
                                        }
                                    },
                                )
                                .padding(horizontal = if (compact) 6.dp else 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = if (compact) {
                                    MaterialTheme.typography.labelMedium
                                } else {
                                    MaterialTheme.typography.labelLarge
                                },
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
}

/**
 * 3. 筛选胶囊（热区与视觉解耦）：
 * 外层透明 `Box(heightIn(min = 44.dp))` 承接无障碍热区，内部可见胶囊收紧为 `32dp` 高，
 * 全面告别裸 `Surface(onClick)` 撑胖导致的折行与视觉臃肿。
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
    enabled: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    val containerColor = when {
        selected && usePrimaryFill -> palette.brandPrimaryFill
        selected -> palette.brandSoftContainer
        else -> palette.surfaceRecessed
    }
    val contentColor = when {
        selected && usePrimaryFill -> palette.onBrandPrimaryFill
        selected -> palette.onBrandSoft
        else -> palette.textSecondary
    }
    val borderColor = if (selected && !usePrimaryFill) {
        palette.brandPrimary.copy(alpha = 0.25f)
    } else {
        null
    }

    Box(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(pillShape)
            .clickable(enabled = enabled, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(pillShape)
                .background(containerColor.copy(alpha = if (enabled) containerColor.alpha else 0.45f))
                .then(
                    if (borderColor != null) {
                        Modifier.border(0.75.dp, borderColor, pillShape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = if (enabled) 1f else 0.45f),
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor.copy(alpha = if (enabled) 1f else 0.45f),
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
 * 3b. 三层语义按钮家族（终结默认青蓝 `FilledTonalButton` 蓝粉精分）：
 * - [BiliWavePrimaryButton]：品牌实心主按钮（`brandPrimaryFill` + `onBrandPrimaryFill`，每首屏最多 1 处）
 * - [BiliWaveSecondaryButton]：中性次按钮（`surfaceRecessed` + `textPrimary` + `0.75dp hairline`）
 * - [BiliWaveDestructiveButton]：危险按钮（实心 `errorFill #DC2626` + `#FFFFFF` >= 4.83:1，或轻文字 `accentError`）
 */
@Composable
fun BiliWavePrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
) {
    val palette = BiliWaveTheme.colors
    BiliWaveSemanticPillButton(
        text = text,
        onClick = onClick,
        containerColor = palette.brandPrimaryFill,
        contentColor = palette.onBrandPrimaryFill,
        borderColor = null,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        contentPadding = contentPadding,
    )
}

@Composable
fun BiliWaveSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
) {
    val palette = BiliWaveTheme.colors
    BiliWaveSemanticPillButton(
        text = text,
        onClick = onClick,
        containerColor = palette.surfaceRecessed,
        contentColor = palette.textPrimary,
        borderColor = palette.borderHairline,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        contentPadding = contentPadding,
    )
}

@Composable
fun BiliWaveDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = true,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
) {
    val palette = BiliWaveTheme.colors
    BiliWaveSemanticPillButton(
        text = text,
        onClick = onClick,
        containerColor = if (filled) palette.errorFill else Color.Transparent,
        contentColor = if (filled) palette.onErrorFill else palette.accentError,
        borderColor = if (filled) null else palette.accentError.copy(alpha = 0.35f),
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        contentPadding = contentPadding,
    )
}

@Composable
private fun BiliWaveSemanticPillButton(
    text: String,
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color?,
    modifier: Modifier,
    enabled: Boolean,
    leadingIcon: ImageVector?,
    contentPadding: PaddingValues,
) {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = BiliWaveMotion.pressTargetScale(pressed && enabled, reducedMotion),
        animationSpec = BiliWaveMotion.pressMicroSpec(pressed, reducedMotion),
        label = "semanticBtnScale",
    )
    val shape = RoundedCornerShape(BiliWaveRadius.Full)
    val alphaFactor = if (enabled) 1f else 0.42f

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(shape)
            .background(containerColor.copy(alpha = containerColor.alpha * alphaFactor))
            .then(
                if (borderColor != null) {
                    Modifier.border(0.75.dp, borderColor.copy(alpha = borderColor.alpha * alphaFactor), shape)
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = alphaFactor),
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = contentColor.copy(alpha = alphaFactor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 圆形播放/暂停主钮（严格 1:1 正圆 + 播放三角形光学右移 + 轻按压缩放 + Tier 2 触觉）。
 */
@Composable
fun BiliWavePlayCircleButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    iconSize: Dp = 32.dp,
    enabled: Boolean = true,
    contentDescription: String = if (isPlaying) "暂停" else "播放",
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = BiliWaveMotion.pressTargetScale(pressed && enabled, reducedMotion),
        animationSpec = BiliWaveMotion.pressMicroSpec(pressed, reducedMotion),
        label = "playCircleScale",
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .requiredSize(size)
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(palette.brandPrimaryFill.copy(alpha = if (enabled) 1f else 0.45f))
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    haptics.crispClick()
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = contentDescription,
            tint = palette.onBrandPrimaryFill,
            modifier = Modifier
                .size(iconSize)
                .offset(x = if (isPlaying) 0.dp else BiliWavePlayIconOpticalOffsetX),
        )
    }
}

/**
 * 4. 统一填充搜索栏（46dp 高，`Radius.Md`，`surfaceRecessed` 底，聚焦时 `1.5dp brandPrimary` 描边）。
 * 内部「搜索」胶囊采用热区/视觉解耦，不再因 `Surface(onClick)` 将搜索框撑胖。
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
    focusRequester: FocusRequester? = null,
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
        color = palette.surfaceRecessed,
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
                    enabled = searchEnabled,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = if (searchEnabled) palette.textPrimary else palette.textMuted,
                    ),
                    cursorBrush = SolidColor(palette.brandPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { submit() },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (focusRequester != null) {
                                Modifier.focusRequester(focusRequester)
                            } else {
                                Modifier
                            },
                        )
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (value.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    enabled = searchEnabled,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清空搜索词",
                        tint = if (searchEnabled) palette.textSecondary else palette.textMuted.copy(alpha = 0.45f),
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (showSearchActionButton && onSearch != null) {
                    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
                    Box(
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                            .clip(pillShape)
                            .clickable(enabled = searchEnabled, role = Role.Button, onClick = submit),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(pillShape)
                                .background(
                                    palette.brandPrimaryFill.copy(alpha = if (searchEnabled) 1f else 0.45f),
                                )
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "搜索",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.onBrandPrimaryFill,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 柔粉播放胶囊：`brandSoftContainer` + `onBrandSoft`（热区 44dp / 可见胶囊 32dp 解耦）。 */
@Composable
fun BiliWavePlayPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String = "播放",
    enabled: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    val contentColor = palette.onBrandSoft.copy(alpha = if (enabled) 1f else 0.45f)
    Box(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(pillShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(pillShape)
                .background(palette.brandSoftContainer.copy(alpha = if (enabled) 1f else 0.55f))
                .padding(horizontal = 12.dp),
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
    containerColor: Color = BiliWaveTheme.colors.surfaceRecessed,
    enabled: Boolean = true,
    sizeDp: Int = 36,
) {
    val touchSize = maxOf(sizeDp, 44).dp
    Box(
        modifier = modifier
            .size(touchSize)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(containerColor.copy(alpha = if (enabled) containerColor.alpha else 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint.copy(alpha = if (enabled) tint.alpha else 0.4f),
                modifier = Modifier.size((sizeDp * 0.52f).dp),
            )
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
    val haptics = rememberBiliWaveHaptics()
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
                        haptics.heavyConfirm()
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
        shadowElevation = if (highlighted) palette.elevatedCardShadow else palette.cardElevation,
        content = content,
    )
}

/**
 * 动态在播音律指示柱（叠加于正在播放的封面图上）。
 * 当 [isPlaying] 为 `false` 或系统开启减少动画（[LocalReducedMotion]）时显示静态三柱，零动画空转。
 */
@Composable
fun PlayingEqualizerOverlay(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = BiliWaveRadius.Sm,
    isPlaying: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val shouldAnimate = BiliWaveMotion.shouldRunInfiniteAnimation(
        reducedMotion = reducedMotion,
        active = isPlaying,
    )

    if (shouldAnimate) {
        val transition = rememberInfiniteTransition(label = "eq")
        val bar1 = transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(BiliWaveMotion.EQ_BAR1_DURATION_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "eq1",
        )
        val bar2 = transition.animateFloat(
            initialValue = 0.9f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(
                animation = tween(BiliWaveMotion.EQ_BAR2_DURATION_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "eq2",
        )
        val bar3 = transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(
                animation = tween(BiliWaveMotion.EQ_BAR3_DURATION_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "eq3",
        )
        EqualizerBarsCanvas(
            modifier = modifier,
            cornerRadius = cornerRadius,
            scrimColor = palette.scrimMedium,
            bar1Provider = { bar1.value },
            bar2Provider = { bar2.value },
            bar3Provider = { bar3.value },
        )
    } else {
        EqualizerBarsCanvas(
            modifier = modifier,
            cornerRadius = cornerRadius,
            scrimColor = palette.scrimMedium,
            bar1Provider = { 0.42f },
            bar2Provider = { 0.80f },
            bar3Provider = { 0.56f },
        )
    }
}

@Composable
private fun EqualizerBarsCanvas(
    modifier: Modifier,
    cornerRadius: Dp,
    scrimColor: Color,
    bar1Provider: () -> Float,
    bar2Provider: () -> Float,
    bar3Provider: () -> Float,
) {
    Canvas(
        modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(scrimColor),
    ) {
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
        bar(center.x - step, bar1Provider())
        bar(center.x, bar2Provider())
        bar(center.x + step, bar3Provider())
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
            textAlign = TextAlign.Start,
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
    isAudioPlaying: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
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
                            haptics.heavyConfirm()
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
                        isPlaying = isAudioPlaying,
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

/**
 * 16:10 封面图通用容器（发现页精选横滑卡与发现列表行共用）。
 *
 * - 统一采用低饱和中性占位渐变（`surfaceRecessed -> surfaceElevated`）；
 * - 移除 `imageLoaded` 状态切换，避免图片就绪时触发二次 Composition 重组；
 * - 支持 [topCornersOnly] 实现卡片顶部封面同心圆角、底边平齐过渡。
 */
@Composable
fun MediaCoverBox(
    coverUrl: String?,
    cornerRadius: Dp,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    durationLabel: String? = null,
    isPlaying: Boolean = false,
    isAudioPlaying: Boolean = true,
    showCornerPlayBadge: Boolean = false,
    enableCrossfade: Boolean = false,
    topCornersOnly: Boolean = false,
    multiPartLabel: String? = null,
) {
    val context = LocalContext.current
    val palette = BiliWaveTheme.colors
    val sizePx = with(LocalDensity.current) {
        if (showCornerPlayBadge || topCornersOnly) 210.dp.roundToPx() else 76.dp.roundToPx()
    }
    val heightPx = (sizePx * 0.625f).toInt().coerceAtLeast(1)
    val normalizedUrl = remember(coverUrl, sizePx, heightPx) {
        BiliImageHeaders.normalizeImageUrl(coverUrl, sizePx, heightPx)
    }
    val shape = if (topCornersOnly) {
        RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
    } else {
        RoundedCornerShape(cornerRadius)
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(palette.surfaceRecessed, palette.surfaceElevated),
                ),
            )
            .then(
                if (topCornersOnly) Modifier else Modifier.border(0.5.dp, palette.borderHairline, shape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = palette.textMuted.copy(alpha = 0.55f),
            modifier = Modifier.size(22.dp),
        )
        if (normalizedUrl != null) {
            val request = remember(context, normalizedUrl, sizePx, heightPx, enableCrossfade) {
                ImageRequest.Builder(context)
                    .data(normalizedUrl)
                    .size(sizePx, heightPx)
                    .crossfade(if (enableCrossfade) 180 else 0)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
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
                            listOf(Color.Transparent, palette.scrimStrong),
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(palette.brandPrimaryFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = palette.onBrandPrimaryFill,
                    modifier = Modifier
                        .size(18.dp)
                        .offset(x = 1.dp),
                )
            }
        }
        if (isPlaying) {
            PlayingEqualizerOverlay(
                cornerRadius = if (topCornersOnly) 0.dp else cornerRadius,
                isPlaying = isAudioPlaying,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (!durationLabel.isNullOrBlank() || !multiPartLabel.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(if (showCornerPlayBadge || topCornersOnly) 8.dp else 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!multiPartLabel.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(BiliWaveRadius.Xxs))
                            .background(palette.scrimStrong)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = multiPartLabel,
                            style = BiliWaveTextStyles.numericLabelSmall,
                            color = Color.White,
                            maxLines = 1,
                        )
                    }
                }
                if (!durationLabel.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(BiliWaveRadius.Xxs))
                            .background(palette.scrimStrong)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = durationLabel,
                            style = BiliWaveTextStyles.numericLabelSmall,
                            color = Color.White,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 6a. 发现页精选横滑卡（BiliWave 3.0 §2.4 & D-03）：
 * - 16:10 纯净封面仅做顶角同心圆角（`topCornersOnly = true`），彻底消除四角遮挡与横滑误触；
 * - 仅保留右下时长与可选多 P 角标，将 `+`/`✓` 按钮下移至文字副标题行右侧，长按开抽屉。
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
    multiPartLabel: String? = null,
    isAudioPlaying: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
    val shape = RoundedCornerShape(BiliWaveRadius.Md)
    Surface(
        modifier = modifier
            .width(210.dp)
            .clip(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.heavyConfirm()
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
            MediaCoverBox(
                coverUrl = coverUrl,
                cornerRadius = BiliWaveRadius.Md,
                contentDescription = title,
                durationLabel = durationLabel,
                multiPartLabel = multiPartLabel,
                isPlaying = isPlaying,
                isAudioPlaying = isAudioPlaying,
                showCornerPlayBadge = false,
                topCornersOnly = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.6f),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isPlaying) palette.onBrandSoft else palette.textPrimary,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isPlaying) palette.onBrandSoft.copy(alpha = 0.85f) else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(BiliWaveSpacing.MinTouchTarget)
                            .clip(CircleShape)
                            .clickable(
                                enabled = !isImporting,
                                role = Role.Button,
                                onClick = {
                                    if (!inLibrary) {
                                        onAdd()
                                    } else {
                                        onMore?.invoke() ?: onAdd()
                                    }
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = palette.brandPrimary,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = if (inLibrary) Icons.Rounded.Check else Icons.Rounded.Add,
                                contentDescription = if (inLibrary) "已在曲库" else "加入曲库",
                                tint = if (inLibrary) palette.accentSuccess else palette.brandPrimary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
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
    isAudioPlaying: Boolean = true,
) {
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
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
                            haptics.heavyConfirm()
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
                isAudioPlaying = isAudioPlaying,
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
                            tint = if (inLibrary) palette.accentSuccess else palette.brandPrimary,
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

/**
 * Tracks active modal bottom sheet tokens and bridges the single global `uiEvents` toast notice
 * into the topmost [BiliWaveModalSheet] Dialog Window (`BW-043`) without recomposing root screens.
 */
@Stable
class SheetOverlayFeedbackController(
    val noticeState: State<ToastNotice?>,
    val onDismiss: () -> Unit,
    val onAction: (Long) -> Unit,
) {
    private var nextToken = 0
    private val openTokens = mutableStateListOf<Int>()

    val hasActiveSheet: Boolean
        get() = openTokens.isNotEmpty()

    fun registerSheet(): Int {
        val token = ++nextToken
        openTokens.add(token)
        return token
    }

    fun unregisterSheet(token: Int) {
        openTokens.remove(token)
    }

    fun isTopmostSheet(token: Int): Boolean = openTokens.lastOrNull() == token
}

val LocalSheetOverlayFeedback = staticCompositionLocalOf<SheetOverlayFeedbackController?> { null }

/**
 * Inline error banner for forms inside bottom sheets (`BW-043`), ensuring validation and network
 * failures stay directly visible inside the sheet Dialog Window above the IME.
 */
@Composable
fun BiliWaveInlineErrorBanner(
    message: String?,
    modifier: Modifier = Modifier,
) {
    val clean = message?.trim().orEmpty()
    if (clean.isEmpty()) return
    val palette = BiliWaveTheme.colors
    Surface(
        shape = RoundedCornerShape(BiliWaveRadius.Sm),
        color = palette.accentError.copy(alpha = if (palette.isDark) 0.14f else 0.10f),
        border = BorderStroke(0.75.dp, palette.accentError.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = palette.accentError,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = clean,
                style = MaterialTheme.typography.bodySmall,
                color = palette.accentError,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 7. 统一底部抽屉容器：`surfaceBase` + `24dp` 顶角 + 居中 `36×4dp` 拖拽条 + 统一 `scrimMedium`。
 * - `BW-086`: 施加 `Modifier.statusBarsPadding()` 避免全高抽屉侵入系统状态栏；
 * - `BW-087`: 同步 Dialog Window 的状态栏/导航栏明暗图标，根治浅色系统+深色 App 状态栏图标不可见；
 * - `BW-043`: 内置顶层浮层反馈槽，确保抽屉内触发的 Toast 不被 Dialog Window 遮挡。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiliWaveModalSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    overlayFeedback: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val feedbackController = LocalSheetOverlayFeedback.current
    val sheetToken = remember(feedbackController) { mutableIntStateOf(0) }
    if (feedbackController != null) {
        DisposableEffect(feedbackController) {
            val token = feedbackController.registerSheet()
            sheetToken.intValue = token
            onDispose {
                feedbackController.unregisterSheet(token)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        shape = RoundedCornerShape(topStart = BiliWaveRadius.Lg, topEnd = BiliWaveRadius.Lg),
        containerColor = palette.surfaceBase,
        contentColor = palette.textPrimary,
        scrimColor = palette.scrimMedium,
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
        content = {
            // BW-087: synchronize status & nav bar icon polarity with BiliWave's effective theme.
            val view = LocalView.current
            val isDark = palette.isDark
            SideEffect {
                val dialogWindow = (view.parent as? DialogWindowProvider)?.window
                if (dialogWindow != null) {
                    WindowInsetsControllerCompat(dialogWindow, view).apply {
                        isAppearanceLightStatusBars = !isDark
                        isAppearanceLightNavigationBars = !isDark
                    }
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth(), content = content)
                if (overlayFeedback != null) {
                    overlayFeedback()
                } else if (feedbackController != null) {
                    val notice = if (feedbackController.isTopmostSheet(sheetToken.intValue)) {
                        feedbackController.noticeState.value
                    } else {
                        null
                    }
                    BiliWaveToastBanner(
                        notice = notice,
                        onDismiss = feedbackController.onDismiss,
                        onAction = feedbackController.onAction,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        },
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

/**
 * 9. 呼吸态 Shimmer 骨架屏（发现页：横滑卡 + 5 条 76×48dp 占位行）。
 * Shimmer 动画完全下沉至 Draw Phase（`drawBehind` 读取 `State<Float>`），0 Composition 重组，
 * 且在 [LocalReducedMotion] 开启时静止零 GPU 唤醒。
 */
@Composable
fun DiscoverSkeletonList(
    showFeaturedRail: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val shimmerAlphaState = rememberShimmerAlphaState(reducedMotion)
    val baseBoneColor = palette.surfaceRecessed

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
                                .shimmerBone(baseBoneColor, shimmerAlphaState, 0.dp),
                        )
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.88f)
                                    .height(14.dp)
                                    .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Xxs),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.55f)
                                    .height(12.dp)
                                    .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Xxs),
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
                        .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Sm),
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
                            .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Xxs),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.48f)
                            .height(11.dp)
                            .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Xxs),
                    )
                }
            }
        }
    }
}

/** 曲库骨架屏占位行（Draw Phase 零重组）。 */
@Composable
fun LibrarySkeletonList(modifier: Modifier = Modifier) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val shimmerAlphaState = rememberShimmerAlphaState(reducedMotion)
    val baseBoneColor = palette.surfaceRecessed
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
                        .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Sm),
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
                            .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Xxs),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.45f)
                            .height(11.dp)
                            .shimmerBone(baseBoneColor, shimmerAlphaState, BiliWaveRadius.Xxs),
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberShimmerAlphaState(reducedMotion: Boolean): State<Float> {
    if (!BiliWaveMotion.shouldRunInfiniteAnimation(reducedMotion = reducedMotion, active = true)) {
        return remember { mutableFloatStateOf(0.62f) }
    }
    val transition = rememberInfiniteTransition(label = "shimmer")
    return transition.animateFloat(
        initialValue = 0.42f,
        targetValue = 0.88f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = BiliWaveMotion.SHIMMER_DURATION_MS, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "shimmerAlpha",
    )
}

private fun Modifier.shimmerBone(
    baseColor: Color,
    alphaState: State<Float>,
    cornerRadius: Dp,
): Modifier = drawBehind {
    val r = cornerRadius.toPx()
    drawRoundRect(
        color = baseColor.copy(alpha = alphaState.value),
        cornerRadius = CornerRadius(r, r),
    )
}

/** 抽屉 4 宫格高频动作砖。 */
@Composable
fun DrawerQuickActionTile(
    label: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val shape = RoundedCornerShape(BiliWaveRadius.Sm)
    val contentAlpha = if (enabled) 1f else 0.38f
    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(palette.surfaceRecessed)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint.copy(alpha = tint.alpha * contentAlpha),
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textPrimary.copy(alpha = contentAlpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
        else -> palette.surfaceRecessed to tint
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

/** 统一空态 / 错误态：圆底柔色图标 + 主副文案 + 3.0 语义主/次按钮（告别默认蓝底按钮）。 */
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
            color = palette.surfaceRecessed,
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
                        BiliWavePrimaryButton(
                            text = label,
                            onClick = action,
                            leadingIcon = primaryActionIcon,
                        )
                    }
                }
                secondaryActionLabel?.let { label ->
                    onSecondaryAction?.let { action ->
                        BiliWaveSecondaryButton(
                            text = label,
                            onClick = action,
                            leadingIcon = secondaryActionIcon,
                        )
                    }
                }
            }
        }
    }
}

/** 底部浮动多选栏的单个动作。 */
@Immutable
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
