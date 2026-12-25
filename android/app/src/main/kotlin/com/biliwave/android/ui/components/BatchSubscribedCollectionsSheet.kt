package com.biliwave.android.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.FavCategoryFilter
import com.biliwave.android.core.FavFolderItem
import com.biliwave.android.core.FavFolderKind
import com.biliwave.android.ui.BatchSubscribedUiState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme

// --- Pure presentation helpers shared by Discover favorites and the batch sheet ---

/** Semantic badge for a folder card/row: `合集` for seasons, `订阅` for collected folders, none for created. */
internal fun favFolderBadgeLabel(folder: FavFolderItem): String? = when (folder.resolvedKind) {
    FavFolderKind.SEASON -> "合集"
    FavFolderKind.COLLECTED_FOLDER -> "订阅"
    FavFolderKind.CREATED -> null
}

/** Secondary line: `UP 主 · N 首`, `N 首`, or `已失效`. */
internal fun favFolderSubtitle(folder: FavFolderItem): String {
    if (folder.invalid) return "已失效"
    val upper = folder.upperName?.trim().orEmpty()
    val count = "${folder.mediaCount.coerceAtLeast(0)} 首"
    return if (upper.isNotEmpty()) "$upper · $count" else count
}

/** Invalid or empty folders/collections cannot be batch-selected. */
internal fun isBatchFolderSelectable(folder: FavFolderItem): Boolean =
    !folder.invalid && folder.mediaCount > 0

/** Category segments for the batch sheet in plan order: `我追的 (N)` / `自建 (N)` / `全部 (N)`. */
internal fun batchSheetCategoryOptions(folders: List<FavFolderItem>): List<Pair<FavCategoryFilter, String>> {
    val collected = folders.count { it.isCollected }
    val created = folders.size - collected
    return listOf(
        FavCategoryFilter.COLLECTED to "${FavCategoryFilter.COLLECTED.labelZh} ($collected)",
        FavCategoryFilter.CREATED to "${FavCategoryFilter.CREATED.labelZh} ($created)",
        FavCategoryFilter.ALL to "${FavCategoryFilter.ALL.labelZh} (${folders.size})",
    )
}

/** `已选 N 个 · 约 M 首` summary (only counts currently selectable folders). */
internal fun batchSelectionSummary(folders: List<FavFolderItem>, selectedKeys: Set<String>): String {
    val selected = folders.filter { it.compositeKey in selectedKeys && isBatchFolderSelectable(it) }
    val tracks = selected.sumOf { it.mediaCount.coerceAtLeast(0) }
    return "已选 ${selected.size} 个 · 约 $tracks 首"
}

internal fun batchSelectedCount(folders: List<FavFolderItem>, selectedKeys: Set<String>): Int =
    folders.count { it.compositeKey in selectedKeys && isBatchFolderSelectable(it) }

internal fun batchProgressFraction(state: BatchSubscribedUiState): Float {
    if (state.totalCount <= 0) return 0f
    return (state.currentIndex.toFloat() / state.totalCount.toFloat()).coerceIn(0f, 1f)
}

internal fun batchProgressLabel(state: BatchSubscribedUiState): String {
    val title = state.currentTitle.trim()
    val base = "正在拉取并导入 (${state.currentIndex} / ${state.totalCount})"
    return if (title.isNotEmpty()) "$base：《$title》…" else "$base…"
}

internal fun batchPrimaryButtonLabel(state: BatchSubscribedUiState, selectedCount: Int): String =
    if (state.running) "导入中…" else "批量导入 ($selectedCount 个)"

/**
 * 「批量添加合集」底部抽屉（Decision A-04）。
 *
 * 结构：标题栏 → 分段筛选 / 搜索 / 快捷操作 → 限高 300dp 可勾选列表 → 导入选项、进度卡与主按钮。
 * 运行中通过 `confirmValueChange` 同时拦截下拉手势、遮罩点击与系统返回，仅暴露「取消剩余」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchSubscribedCollectionsSheet(
    folders: List<FavFolderItem>,
    state: BatchSubscribedUiState,
    onDismiss: () -> Unit,
    onSelectCategory: (FavCategoryFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleSelection: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRefresh: () -> Unit,
    onSetGroupAsCollection: (Boolean) -> Unit,
    onSetCreatePlaylist: (Boolean) -> Unit,
    onCancelRemaining: () -> Unit,
    onStartImport: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val running by rememberUpdatedState(state.running)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || !running },
    )
    val visibleFolders = remember(folders, state.categoryFilter, state.searchQuery) {
        BiliWaveViewModel.filterFavFolders(folders, state.categoryFilter, state.searchQuery)
    }
    val categoryOptions = remember(folders) { batchSheetCategoryOptions(folders) }
    val selectedCount = batchSelectedCount(folders, state.selectedKeys)
    val controlsEnabled = !state.running

    BiliWaveModalSheet(
        onDismissRequest = { if (!running) onDismiss() },
        sheetState = sheetState,
    ) {
        BackHandler(enabled = state.running) { /* Blocked while running; use 「取消剩余」. */ }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 1. Title bar
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "批量添加合集",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                    )
                    Text(
                        text = "自动翻页拉取全部曲目，按需收拢为曲库合集",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    enabled = controlsEnabled,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.textSecondary.copy(alpha = if (controlsEnabled) 1f else 0.4f),
                    )
                }
            }

            // 2. Filters & quick actions
            BiliWaveSegmentedControl(
                options = categoryOptions.map { it.second },
                selectedIndex = categoryOptions.indexOfFirst { it.first == state.categoryFilter }.coerceAtLeast(0),
                onSelect = { idx -> onSelectCategory(categoryOptions[idx].first) },
                compact = true,
                enabled = controlsEnabled,
            )
            BiliWaveSearchBar(
                value = state.searchQuery,
                onValueChange = { if (controlsEnabled) onSearchQueryChange(it) },
                placeholder = "搜索合集名或 UP 主…",
                searchEnabled = controlsEnabled,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SheetTextAction("全选合集", enabled = controlsEnabled && !state.isLoadingFolders, onClick = onSelectAllVisible)
                SheetTextAction("清空", enabled = controlsEnabled && !state.isLoadingFolders, onClick = onClearSelection)
                SheetTextAction(
                    text = if (state.isLoadingFolders) "刷新中…" else "刷新",
                    enabled = controlsEnabled && !state.isLoadingFolders,
                    onClick = onRefresh,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = batchSelectionSummary(folders, state.selectedKeys),
                    style = BiliWaveTextStyles.numericLabel,
                    color = palette.textSecondary,
                    maxLines = 1,
                )
            }

            // 3. Checkable list: weight(1f, fill=false) lets the IME-shrunk viewport compress the
            // list (min 96dp / max 300dp) instead of pushing the option rows and CTA footer off-screen.
            if (state.isLoadingFolders && visibleFolders.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = palette.brandPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "正在加载合集与收藏夹目录…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                }
            } else if (visibleFolders.isEmpty()) {
                Text(
                    text = if (folders.isEmpty()) "暂无可导入的合集或收藏夹" else "暂无匹配的合集或收藏夹",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textMuted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 96.dp, max = 300.dp),
                ) {
                    items(
                        items = visibleFolders,
                        key = { "batch_folder_${it.compositeKey}" },
                        contentType = { "batch_folder_row" },
                    ) { folder ->
                        BatchFolderRow(
                            folder = folder,
                            checked = folder.compositeKey in state.selectedKeys,
                            enabled = controlsEnabled && isBatchFolderSelectable(folder),
                            onToggle = { onToggleSelection(folder.compositeKey) },
                        )
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = palette.borderSubtle,
            )

            // 4. Options, progress and primary actions
            SheetCheckRow(
                label = "收拢为曲库合集（推荐，不刷屏）",
                checked = state.groupAsCollection,
                enabled = controlsEnabled,
                onCheckedChange = onSetGroupAsCollection,
            )
            SheetCheckRow(
                label = "同时创建同名歌单",
                checked = state.createPlaylist,
                enabled = controlsEnabled,
                onCheckedChange = onSetCreatePlaylist,
            )

            if (state.running) {
                SoftCardContainer(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = { batchProgressFraction(state) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(BiliWaveRadius.Full)),
                            color = palette.brandPrimary,
                            trackColor = palette.surfaceRecessed,
                            drawStopIndicator = {},
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = batchProgressLabel(state),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            BiliWaveSecondaryButton(
                                text = if (state.cancelRequested) "正在收尾…" else "取消剩余",
                                enabled = !state.cancelRequested,
                                onClick = onCancelRemaining,
                            )
                        }
                    }
                }
            } else {
                val summary = state.summaryMessage
                if (!summary.isNullOrBlank()) {
                    SoftCardContainer(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.skippedOrFailedNames.isEmpty()) palette.textPrimary else palette.accentWarning,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BiliWaveSecondaryButton(
                    text = "取消",
                    enabled = controlsEnabled,
                    onClick = onDismiss,
                )
                BiliWavePrimaryButton(
                    text = batchPrimaryButtonLabel(state, selectedCount),
                    enabled = controlsEnabled && selectedCount > 0,
                    onClick = onStartImport,
                )
            }
        }
    }
}

@Composable
private fun SheetTextAction(text: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun SheetCheckRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(enabled = enabled, role = Role.Checkbox) { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = palette.brandPrimary),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary.copy(alpha = if (enabled) 1f else 0.6f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BatchFolderRow(
    folder: FavFolderItem,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    val selectable = isBatchFolderSelectable(folder)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .alpha(if (selectable) 1f else 0.5f)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(enabled = enabled, role = Role.Checkbox, onClick = onToggle)
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked && selectable,
            onCheckedChange = null,
            enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = palette.brandPrimary),
        )
        Spacer(modifier = Modifier.width(4.dp))
        FolderKindBadge(folder = folder, showCreated = true)
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.title.ifBlank { "未命名合集" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val secondary = when {
                folder.invalid -> "该合集已失效"
                !folder.upperName.isNullOrBlank() -> folder.upperName
                else -> null
            }
            if (secondary != null) {
                Text(
                    text = secondary,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "${folder.mediaCount.coerceAtLeast(0)} 首",
            style = BiliWaveTextStyles.numericLabel,
            color = palette.textSecondary,
            maxLines = 1,
        )
    }
}

/** Tiny semantic badge: `合集` (accentInfo) / `订阅` (brandPrimary) / optional `自建` (muted). */
@Composable
internal fun FolderKindBadge(folder: FavFolderItem, showCreated: Boolean = false) {
    val palette = BiliWaveTheme.colors
    val label = favFolderBadgeLabel(folder) ?: if (showCreated) "自建" else return
    val tint: Color = when (folder.resolvedKind) {
        FavFolderKind.SEASON -> palette.accentInfo
        FavFolderKind.COLLECTED_FOLDER -> palette.brandPrimary
        FavFolderKind.CREATED -> palette.textMuted
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = tint,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(BiliWaveRadius.Full))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}
