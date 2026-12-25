package com.biliwave.android.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics

internal fun isTrackAlreadyInPlaylist(
    playlist: PlaylistItem,
    existingTrackId: String?,
): Boolean = existingTrackId != null && existingTrackId in playlist.trackIds

internal fun togglePlaylistSelection(
    selectedIds: List<String>,
    playlistId: String,
    alreadyInPlaylist: Boolean,
): List<String> {
    if (alreadyInPlaylist) return selectedIds
    return if (playlistId in selectedIds) {
        selectedIds.filterNot { it == playlistId }
    } else {
        selectedIds + playlistId
    }
}

internal fun resolveConfirmedPlaylists(
    playlists: List<PlaylistItem>,
    selectedIds: Set<String>,
    existingTrackId: String?,
): List<PlaylistItem> = playlists.filter { playlist ->
    playlist.id in selectedIds && !isTrackAlreadyInPlaylist(playlist, existingTrackId)
}

/**
 * Shared "add to playlist" bottom sheet used by Discover, Library, Playlists and the fullscreen player.
 *
 * Upgraded in BiliWave 3.0 to a bottom-anchored multi-select [BiliWaveModalSheet] while retaining
 * 100% source compatibility with legacy single-select callers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistDialog(
    trackTitle: String,
    playlists: List<PlaylistItem>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistItem) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    existingTrackId: String? = null,
    onConfirmPlaylists: ((List<String>) -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showCreateInline by rememberSaveable { mutableStateOf(playlists.isEmpty()) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var selectedIdList by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val selectedIdSet = remember(selectedIdList) { selectedIdList.toSet() }

    // Prune stale selections if the playlist list changes while the sheet is visible.
    LaunchedEffect(playlists, existingTrackId) {
        val selectableIds = playlists
            .filterNot { isTrackAlreadyInPlaylist(it, existingTrackId) }
            .mapTo(HashSet()) { it.id }
        val pruned = selectedIdList.filter { it in selectableIds }
        if (pruned != selectedIdList) {
            selectedIdList = pruned
        }
        if (playlists.isEmpty()) {
            showCreateInline = true
        }
    }

    val confirmedPlaylists = remember(playlists, selectedIdSet, existingTrackId) {
        resolveConfirmedPlaylists(playlists, selectedIdSet, existingTrackId)
    }

    val submitCreate: () -> Unit = {
        val clean = newPlaylistName.trim()
        if (clean.isNotEmpty()) {
            haptics.crispClick()
            onCreateAndAdd(clean)
            newPlaylistName = ""
            showCreateInline = false
        }
    }

    BiliWaveModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Sheet header with optional select-all action for multi-playlist selection (BW-104)
            val selectablePlaylistIds = remember(playlists, existingTrackId) {
                playlists
                    .filterNot { isTrackAlreadyInPlaylist(it, existingTrackId) }
                    .map { it.id }
            }
            val allPlaylistsSelected = selectablePlaylistIds.isNotEmpty() &&
                selectablePlaylistIds.all { it in selectedIdSet }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "加入歌单",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = trackTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (selectablePlaylistIds.size >= 2) {
                    TextButton(
                        onClick = {
                            haptics.microTick()
                            selectedIdList = if (allPlaylistsSelected) {
                                emptyList()
                            } else {
                                selectablePlaylistIds
                            }
                        },
                        modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Text(
                            text = if (allPlaylistsSelected) "取消全选" else "全选 (${selectablePlaylistIds.size})",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Top quick-create row / inline form
            if (!showCreateInline) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .background(palette.surfaceRecessed)
                        .clickable(role = Role.Button) {
                            haptics.microTick()
                            showCreateInline = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(BiliWaveRadius.Xs))
                            .background(palette.brandSoftContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = palette.onBrandSoft,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = "新建歌单",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                }
            }

            AnimatedVisibility(visible = showCreateInline) {
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Md),
                    color = palette.surfaceRecessed,
                    border = BorderStroke(0.75.dp, palette.borderHairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = newPlaylistName,
                            onValueChange = { newPlaylistName = it },
                            label = { Text("新建歌单名称") },
                            singleLine = true,
                            shape = RoundedCornerShape(BiliWaveRadius.Sm),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitCreate() }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (playlists.isNotEmpty()) {
                                BiliWaveSecondaryButton(
                                    text = "收起",
                                    onClick = {
                                        newPlaylistName = ""
                                        showCreateInline = false
                                    },
                                )
                            }
                            BiliWavePrimaryButton(
                                text = "新建并加入",
                                leadingIcon = Icons.Rounded.Add,
                                enabled = newPlaylistName.isNotBlank(),
                                onClick = submitCreate,
                            )
                        }
                    }
                }
            }

            if (playlists.isEmpty()) {
                Text(
                    text = "暂无歌单，请输入名称创建并加入曲目。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(
                        items = playlists,
                        key = { it.id },
                        contentType = { "add_to_playlist_row" },
                    ) { playlist ->
                        val alreadyInPlaylist = isTrackAlreadyInPlaylist(playlist, existingTrackId)
                        val isSelected = playlist.id in selectedIdSet
                        val rowBackground = when {
                            isSelected -> palette.brandSoftContainer
                            alreadyInPlaylist -> palette.surfaceRecessed.copy(alpha = 0.65f)
                            else -> Color.Transparent
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                                .background(rowBackground)
                                .clickable(
                                    enabled = !alreadyInPlaylist,
                                    role = Role.Checkbox,
                                    onClick = {
                                        haptics.microTick()
                                        selectedIdList = togglePlaylistSelection(
                                            selectedIds = selectedIdList,
                                            playlistId = playlist.id,
                                            alreadyInPlaylist = alreadyInPlaylist,
                                        )
                                    },
                                )
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = alreadyInPlaylist || isSelected,
                                onCheckedChange = null,
                                enabled = !alreadyInPlaylist,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = palette.brandPrimaryFill,
                                    checkmarkColor = palette.onBrandPrimaryFill,
                                    disabledCheckedColor = palette.textMuted.copy(alpha = 0.45f),
                                    disabledUncheckedColor = palette.textMuted.copy(alpha = 0.35f),
                                ),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = playlist.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = when {
                                        alreadyInPlaylist -> palette.textMuted
                                        isSelected -> palette.onBrandSoft
                                        else -> palette.textPrimary
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${playlist.trackIds.size} 首",
                                    style = BiliWaveTextStyles.numericLabel,
                                    color = if (isSelected) {
                                        palette.onBrandSoft.copy(alpha = 0.8f)
                                    } else {
                                        palette.textMuted
                                    },
                                )
                            }
                            if (alreadyInPlaylist) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                                    color = palette.surfaceRecessed,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = palette.textMuted,
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            text = "已加入",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.textMuted,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = palette.borderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BiliWaveSecondaryButton(
                        text = "取消",
                        onClick = onDismiss,
                    )
                    BiliWavePrimaryButton(
                        text = if (confirmedPlaylists.isNotEmpty()) {
                            "确定加入 (${confirmedPlaylists.size})"
                        } else {
                            "确定加入"
                        },
                        enabled = confirmedPlaylists.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (confirmedPlaylists.isEmpty()) return@BiliWavePrimaryButton
                            haptics.crispClick()
                            if (onConfirmPlaylists != null) {
                                onConfirmPlaylists(confirmedPlaylists.map { it.id })
                                onDismiss()
                            } else {
                                confirmedPlaylists.forEach { playlist ->
                                    onSelectPlaylist(playlist)
                                }
                                onDismiss()
                            }
                        },
                    )
                }
            }
        }
    }
}
