package com.biliwave.android.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.LyricSearchResult
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.playback.PlaybackQueue
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.playback.SleepTimerOption
import com.biliwave.android.ui.isValidTrimRange
import com.biliwave.android.ui.theme.BiliCyan
import com.biliwave.android.ui.theme.BiliPink
import com.biliwave.android.ui.theme.BiliViolet
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import java.util.Locale

fun playModeIcon(mode: PlayMode): ImageVector = when (mode) {
    PlayMode.LIST_LOOP -> Icons.Rounded.Repeat
    PlayMode.SHUFFLE -> Icons.Rounded.Shuffle
    PlayMode.REPEAT_ONE -> Icons.Rounded.RepeatOne
    PlayMode.ORDER_ONCE -> Icons.AutoMirrored.Rounded.TrendingFlat
}

@Composable
fun MiniPlayerBar(
    playback: PlaybackUiState,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit = {},
    onSkipNext: () -> Unit,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = playback.currentTrack ?: return
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 48.dp.toPx() }
    val expandThresholdPx = with(density) { 32.dp.toPx() }
    val maxOffsetPx = with(density) { 72.dp.toPx() }
    var horizontalDrag by remember(track.id) { mutableFloatStateOf(0f) }
    var verticalDrag by remember(track.id) { mutableFloatStateOf(0f) }
    var dragAxis by remember(track.id) { mutableStateOf<Boolean?>(null) }
    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        cornerRadius = 18.dp,
        strong = true,
        onClick = onExpand,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .offset { IntOffset(horizontalDrag.roundToInt(), 0) }
                        .pointerInput(track.id) {
                            detectDragGestures(
                                onDragStart = {
                                    horizontalDrag = 0f
                                    verticalDrag = 0f
                                    dragAxis = null
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    if (dragAxis == null) {
                                        if (abs(dragAmount.x) > 1f || abs(dragAmount.y) > 1f) {
                                            dragAxis = abs(dragAmount.x) >= abs(dragAmount.y)
                                        }
                                    }
                                    if (dragAxis == true) {
                                        horizontalDrag = (horizontalDrag + dragAmount.x)
                                            .coerceIn(-maxOffsetPx, maxOffsetPx)
                                    } else if (dragAxis == false) {
                                        verticalDrag = (verticalDrag + dragAmount.y)
                                            .coerceIn(-maxOffsetPx, maxOffsetPx)
                                    }
                                },
                                onDragEnd = {
                                    when (dragAxis) {
                                        true -> {
                                            if (horizontalDrag <= -swipeThresholdPx) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onSkipNext()
                                            } else if (horizontalDrag >= swipeThresholdPx) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onSkipPrevious()
                                            }
                                        }
                                        false -> {
                                            if (verticalDrag <= -expandThresholdPx) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onExpand()
                                            }
                                        }
                                        null -> Unit
                                    }
                                    horizontalDrag = 0f
                                    verticalDrag = 0f
                                    dragAxis = null
                                },
                                onDragCancel = {
                                    horizontalDrag = 0f
                                    verticalDrag = 0f
                                    dragAxis = null
                                },
                            )
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = track.cover,
                        sizeDp = 42,
                        cornerRadiusDp = 12,
                        contentDescription = track.title,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (playback.qualityLabel.isNotBlank()) {
                                "${track.artist} · ${playback.qualityLabel}"
                            } else {
                                track.artist
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(44.dp),
                ) {
                    if (playback.isBuffering) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playback.isPlaying) "暂停" else "播放",
                            tint = colorScheme.onSurface,
                        )
                    }
                }
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onOpenQueue,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = colorScheme.onSurfaceVariant,
                    )
                }
            }
            // A-11: Localized thin progress bar — only this 2.5dp strip recomposes on 500ms ticks.
            MiniPlayerThinProgressBar(progressStateFlow = progressStateFlow)
        }
    }
}

@Composable
private fun MiniPlayerThinProgressBar(
    progressStateFlow: StateFlow<PlaybackProgressState>,
) {
    val progress by progressStateFlow.collectAsStateWithLifecycle()
    val palette = BiliWaveTheme.colors
    val minMs = progress.trimStartMs.coerceAtLeast(0L)
    val spanMs = (progress.durationMs - minMs).coerceAtLeast(1L)
    val fraction = ((progress.currentPositionMs - minMs).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier
            .fillMaxWidth()
            .height(2.5.dp),
        color = palette.accentPink,
        trackColor = palette.sliderInactiveTrack,
    )
}

@Composable
fun FullNowPlayingSheet(
    playback: PlaybackUiState,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    lyricSearchResults: List<LyricSearchResult>,
    isSearchingLyrics: Boolean,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onCyclePlayMode: () -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onOpenQueue: () -> Unit,
    onSetPlaybackSpeed: (Float) -> Unit,
    onSetSleepTimer: (SleepTimerOption) -> Unit,
    onAdjustLyricOffset: (Double) -> Unit,
    onResetLyricOffset: () -> Unit,
    onSearchLyrics: (String) -> Unit,
    onApplyLyricCandidate: (LyricSearchResult) -> Unit,
    onSaveCustomLyrics: (String) -> Unit,
    onDeleteAndRefreshLyrics: () -> Unit,
    playlists: List<PlaylistItem>,
    onImportCurrentTrack: (TrackItem) -> Unit,
    onAddToPlaylist: (TrackItem, PlaylistItem) -> Unit,
    onCreatePlaylistAndAdd: (TrackItem, String) -> Unit,
    onUpdateTrackTrim: (TrackItem, Double, Double) -> Unit,
    onRetry: () -> Unit = onTogglePlayPause,
) {
    val track = playback.currentTrack ?: return
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val dismissThresholdPx = with(density) { 120.dp.toPx() }
    val coverSwipeThresholdPx = with(density) { 48.dp.toPx() }

    var showLyricsDialog by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showSleepMenu by remember { mutableStateOf(false) }
    var showPlaylistPicker by remember { mutableStateOf(false) }
    var showTrimEditor by remember { mutableStateOf(false) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var coverDragX by remember(track.id) { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    val settleDragBack: () -> Unit = {
        settleJob?.cancel()
        val start = dragOffsetY
        settleJob = scope.launch {
            val animation = Animatable(start)
            animation.animateTo(
                targetValue = 0f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            ) {
                dragOffsetY = value
            }
        }
    }
    val verticalSheetDrag = Modifier.pointerInput(Unit) {
        detectVerticalDragGestures(
            onDragStart = { settleJob?.cancel() },
            onVerticalDrag = { change, dragAmount ->
                change.consume()
                dragOffsetY = (dragOffsetY + dragAmount).coerceAtLeast(0f)
            },
            onDragEnd = {
                if (dragOffsetY > dismissThresholdPx) {
                    dragOffsetY = 0f
                    onDismiss()
                } else {
                    settleDragBack()
                }
            },
            onDragCancel = { settleDragBack() },
        )
    }

    // A-07: Intercept system back button / swipe-back so fullscreen player collapses cleanly.
    BackHandler(enabled = true) {
        when {
            showLyricsDialog -> showLyricsDialog = false
            else -> onDismiss()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dragOffsetY.roundToInt()) }
            .background(Brush.verticalGradient(palette.playerGradient))
            // Block clicks from passing through to the underlying Scaffold screens
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar with swipe-down to dismiss
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(verticalSheetDrag),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "收起播放页",
                        tint = colorScheme.onSurface,
                    )
                }
                if (playback.qualityLabel.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.activeHighlightFill,
                    ) {
                        Text(
                            text = playback.qualityLabel,
                            color = palette.accentPink,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }
                // Fullscreen Favorite button (DEC-06)
                IconButton(onClick = { onToggleFavorite(track) }) {
                    Icon(
                        imageVector = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (track.favorite) "取消收藏" else "收藏",
                        tint = if (track.favorite) palette.accentPink else colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Track header + large real album art (A-06)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .then(verticalSheetDrag),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkThumb(
                    modifier = Modifier
                        .offset { IntOffset(coverDragX.roundToInt(), 0) }
                        .pointerInput(track.id) {
                            detectHorizontalDragGestures(
                                onDragStart = { coverDragX = 0f },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    coverDragX = (coverDragX + dragAmount).coerceIn(-120f, 120f)
                                },
                                onDragEnd = {
                                    if (coverDragX <= -coverSwipeThresholdPx) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onSkipNext()
                                    } else if (coverDragX >= coverSwipeThresholdPx) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onSkipPrevious()
                                    }
                                    coverDragX = 0f
                                },
                                onDragCancel = { coverDragX = 0f },
                            )
                        },
                    coverUrl = track.cover,
                    sizeDp = 82,
                    cornerRadiusDp = 18,
                    contentDescription = track.title,
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (track.trimStart > 0.0 || track.trimEnd > 0.0) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "裁剪区间：${formatSec(track.trimStart)} - ${if (track.trimEnd > 0) formatSec(track.trimEnd) else "结尾"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.accentCyan,
                        )
                    }
                }
            }

            if (track.isPreview) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.activeHighlightFill,
                        onClick = { onImportCurrentTrack(track) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = palette.accentCyan,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "加入曲库",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.accentCyan,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            playback.statusNotice?.let { notice ->
                val isError = playback.isErrorNotice || notice.contains("失败") || notice.contains("错误")
                if (isError) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.labelMedium,
                            color = colorScheme.error,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        TextButton(
                            onClick = onRetry,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        ) {
                            Text("重试", color = colorScheme.error)
                        }
                    }
                } else {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accentCyan,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            }

            // Synchronized bilingual scrolling lyrics card (A-11: isolated activeLyricIndex collection)
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                cornerRadius = 22.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "双语歌词（点击跳转）",
                            style = MaterialTheme.typography.labelMedium,
                            color = colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            OffsetChip("-0.5s") { onAdjustLyricOffset(-0.5) }
                            OffsetChip(
                                if (playback.lyricOffsetSec == 0.0) "0.0s"
                                else "${if (playback.lyricOffsetSec > 0) "+" else ""}${playback.lyricOffsetSec}s",
                            ) { onResetLyricOffset() }
                            OffsetChip("+0.5s") { onAdjustLyricOffset(0.5) }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    SynchronizedLyricsContent(
                        lyrics = playback.lyrics,
                        lyricOffsetSec = playback.lyricOffsetSec,
                        progressStateFlow = progressStateFlow,
                        onSeekTo = onSeekTo,
                        onOpenLyricsDialog = { showLyricsDialog = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Secondary tool row: Speed, Sleep Timer, Lyrics Management (DEC-06 Plan A)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    TextButton(onClick = { showSpeedMenu = true }) {
                        Icon(
                            Icons.Rounded.Speed,
                            contentDescription = "倍速",
                            tint = if (playback.playbackSpeed != 1.0f) palette.accentPink else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${playback.playbackSpeed}x",
                            color = if (playback.playbackSpeed != 1.0f) palette.accentPink else colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    DropdownMenu(
                        expanded = showSpeedMenu,
                        onDismissRequest = { showSpeedMenu = false },
                    ) {
                        PlaybackQueue.PLAYBACK_SPEED_OPTIONS.forEach { spd ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${spd}x" + if (spd == playback.playbackSpeed) " ✓" else "",
                                        color = if (spd == playback.playbackSpeed) palette.accentPink else colorScheme.onSurface,
                                    )
                                },
                                onClick = {
                                    showSpeedMenu = false
                                    onSetPlaybackSpeed(spd)
                                },
                            )
                        }
                    }
                }

                Box {
                    TextButton(onClick = { showSleepMenu = true }) {
                        Icon(
                            Icons.Rounded.Bedtime,
                            contentDescription = "定时关闭",
                            tint = if (playback.sleepTimer.isActive) palette.accentCyan else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = playback.sleepTimer.badgeLabel(),
                            color = if (playback.sleepTimer.isActive) palette.accentCyan else colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    DropdownMenu(
                        expanded = showSleepMenu,
                        onDismissRequest = { showSleepMenu = false },
                    ) {
                        SleepTimerOption.entries.forEach { option ->
                            val selected = playback.sleepTimer.option == option
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = option.labelZh + if (selected) " ✓" else "",
                                        color = if (selected) palette.accentCyan else colorScheme.onSurface,
                                    )
                                },
                                onClick = {
                                    showSleepMenu = false
                                    onSetSleepTimer(option)
                                },
                            )
                        }
                    }
                }

                TextButton(onClick = { showLyricsDialog = true }) {
                    Icon(
                        Icons.Rounded.Lyrics,
                        contentDescription = "管理歌词",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("换词/编辑", color = colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                }

                if (!track.isPreview) {
                    TextButton(onClick = { showTrimEditor = true }) {
                        Icon(
                            Icons.Rounded.ContentCut,
                            contentDescription = "掐头去尾",
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("裁剪", color = colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    }
                }

                TextButton(onClick = { showPlaylistPicker = true }) {
                    Icon(
                        Icons.AutoMirrored.Rounded.PlaylistAdd,
                        contentDescription = "加入歌单",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("歌单", color = colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                }
            }

            // A-11: Localized progress slider & time readouts — only this sub-composable collects 500ms progress.
            PlaybackProgressSection(
                trackId = track.id,
                progressStateFlow = progressStateFlow,
                onSeekTo = onSeekTo,
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Transport controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val playModeTint = when (playback.playMode) {
                    PlayMode.LIST_LOOP -> palette.accentCyan
                    PlayMode.SHUFFLE -> palette.accentPink
                    PlayMode.REPEAT_ONE -> palette.accentCyan
                    PlayMode.ORDER_ONCE -> colorScheme.onSurfaceVariant
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onCyclePlayMode)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = playModeIcon(playback.playMode),
                        contentDescription = playback.playMode.labelZh,
                        tint = playModeTint,
                    )
                    Text(
                        text = playback.playMode.labelZh,
                        style = MaterialTheme.typography.labelSmall,
                        color = playModeTint,
                    )
                }
                IconButton(onClick = onSkipPrevious) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "上一首",
                        tint = colorScheme.onSurface,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = palette.accentPink,
                    modifier = Modifier.size(64.dp),
                    onClick = onTogglePlayPause,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (playback.isBuffering) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(28.dp),
                            )
                        } else {
                            Icon(
                                imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (playback.isPlaying) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                }
                IconButton(onClick = onSkipNext) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = colorScheme.onSurface,
                        modifier = Modifier.size(34.dp),
                    )
                }
                // Queue Sheet Trigger (shared ModalBottomSheet)
                IconButton(onClick = onOpenQueue) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = colorScheme.onSurface,
                    )
                }
            }
        }
    }

    if (showLyricsDialog) {
        LyricsManagerDialog(
            track = track,
            lyricSearchResults = lyricSearchResults,
            isSearching = isSearchingLyrics,
            onDismiss = { showLyricsDialog = false },
            onSearch = onSearchLyrics,
            onSelectCandidate = { candidate ->
                onApplyLyricCandidate(candidate)
                showLyricsDialog = false
            },
            onSaveCustom = { raw ->
                onSaveCustomLyrics(raw)
                showLyricsDialog = false
            },
            onDeleteAndRefresh = {
                onDeleteAndRefreshLyrics()
                showLyricsDialog = false
            },
        )
    }

    if (showPlaylistPicker) {
        AddToPlaylistDialog(
            trackTitle = track.title,
            playlists = playlists,
            onDismiss = { showPlaylistPicker = false },
            onSelectPlaylist = { playlist ->
                onAddToPlaylist(track, playlist)
                showPlaylistPicker = false
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAdd(track, name)
                showPlaylistPicker = false
            },
        )
    }

    if (showTrimEditor && !track.isPreview) {
        TrimEditorDialog(
            track = track,
            isCurrentTrack = true,
            progressStateFlow = progressStateFlow,
            onDismiss = { showTrimEditor = false },
            onSave = { trimStart, trimEnd ->
                showTrimEditor = false
                onUpdateTrackTrim(track, trimStart, trimEnd)
            },
        )
    }
}

/**
 * A-11: Localized lyrics list subscribing ONLY to distinct `activeLyricIndex` changes,
 * so the lyrics LazyColumn recomposes only when the active line actually advances (~every few seconds).
 */
@Composable
private fun SynchronizedLyricsContent(
    lyrics: List<LyricLineItem>,
    lyricOffsetSec: Double,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    onSeekTo: (Long) -> Unit,
    onOpenLyricsDialog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    if (lyrics.isEmpty()) {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("暂无歌词", color = palette.textMuted)
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onOpenLyricsDialog) {
                    Text("搜词 / 粘贴歌词", color = palette.accentCyan)
                }
            }
        }
        return
    }

    val listState = rememberLazyListState()
    val activeLyricIndexFlow = remember(progressStateFlow) {
        progressStateFlow.map { it.activeLyricIndex }.distinctUntilChanged()
    }
    val activeLyricIndex by activeLyricIndexFlow.collectAsStateWithLifecycle(
        initialValue = progressStateFlow.value.activeLyricIndex,
    )
    val guard = remember { LyricAutoScrollGuard() }
    val coroutineScope = rememberCoroutineScope()
    var autoScrolling by remember { mutableStateOf(false) }
    var manualScrollActive by remember { mutableStateOf(false) }
    var showReturnToCurrent by remember { mutableStateOf(false) }
    val currentActiveLine by rememberUpdatedState(activeLyricIndex)

    LaunchedEffect(activeLyricIndex) {
        if (activeLyricIndex in lyrics.indices) {
            if (guard.canAutoScroll(System.currentTimeMillis())) {
                autoScrolling = true
                try {
                    listState.animateScrollToItem((activeLyricIndex - 1).coerceAtLeast(0))
                } finally {
                    autoScrolling = false
                }
            } else {
                showReturnToCurrent = true
            }
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling && !autoScrolling) {
                manualScrollActive = true
                guard.onUserScrollStart(System.currentTimeMillis())
                showReturnToCurrent = true
            } else if (!scrolling && manualScrollActive) {
                manualScrollActive = false
                guard.onUserScrollEnd(System.currentTimeMillis())
            }
        }
    }

    LaunchedEffect(showReturnToCurrent) {
        if (!showReturnToCurrent) return@LaunchedEffect
        while (isActive) {
            val now = System.currentTimeMillis()
            if (guard.tick(now)) {
                showReturnToCurrent = false
                val line = currentActiveLine
                if (line in lyrics.indices) {
                    autoScrolling = true
                    try {
                        listState.animateScrollToItem((line - 1).coerceAtLeast(0))
                    } finally {
                        autoScrolling = false
                    }
                }
                break
            }
            val remaining = guard.remainingMs(now)
            delay(remaining.coerceIn(50L, 150L))
        }
    }

    Box(modifier = modifier) {
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                items = lyrics,
                key = { index, line -> "${index}_${line.timeSec}" },
                contentType = { _, _ -> "lyric_line" },
            ) { index, line ->
                val isActive = index == activeLyricIndex
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isActive) palette.activeHighlightFill else Color.Transparent)
                        .clickable {
                            val targetMs = ((line.timeSec - lyricOffsetSec) * 1000.0)
                                .toLong()
                                .coerceAtLeast(0L)
                            onSeekTo(targetMs)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = line.text,
                        fontSize = if (isActive) 18.sp else 15.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isActive) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                    )
                    if (line.trans.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = line.trans,
                            fontSize = 13.sp,
                            color = if (isActive) palette.accentCyan else palette.textMuted,
                        )
                    }
                }
            }
        }

        if (showReturnToCurrent) {
            Surface(
                onClick = {
                    guard.reset()
                    showReturnToCurrent = false
                    coroutineScope.launch {
                        val line = currentActiveLine
                        if (line in lyrics.indices) {
                            autoScrolling = true
                            try {
                                listState.animateScrollToItem((line - 1).coerceAtLeast(0))
                            } finally {
                                autoScrolling = false
                            }
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 6.dp, bottom = 6.dp),
                shape = RoundedCornerShape(999.dp),
                color = palette.activeHighlightFill,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = palette.accentCyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "回到当前句",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accentCyan,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/**
 * Pure JVM-testable cooldown state for manual lyric scrolling (`W-07` desktop parity).
 */
class LyricAutoScrollGuard(
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private var cooldownUntilMs: Long = 0L
    var isCoolingDown: Boolean = false
        private set

    fun onUserScrollStart(nowMs: Long) = beginCooldown(nowMs)

    fun onUserScrollEnd(nowMs: Long) = beginCooldown(nowMs)

    private fun beginCooldown(nowMs: Long) {
        cooldownUntilMs = nowMs + cooldownMs.coerceAtLeast(0L)
        isCoolingDown = true
    }

    fun canAutoScroll(nowMs: Long): Boolean {
        tick(nowMs)
        return !isCoolingDown
    }

    /** Returns true when the cooldown transitioned from active to expired. */
    fun tick(nowMs: Long): Boolean {
        if (!isCoolingDown) return false
        if (nowMs >= cooldownUntilMs) {
            isCoolingDown = false
            return true
        }
        return false
    }

    fun reset() {
        isCoolingDown = false
        cooldownUntilMs = 0L
    }

    fun remainingMs(nowMs: Long): Long =
        if (!isCoolingDown) 0L else (cooldownUntilMs - nowMs).coerceAtLeast(0L)

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 4_000L
    }
}

/**
 * A-11: Localized progress slider & time readouts collecting 500ms [PlaybackProgressState]
 * without triggering recomposition in the parent [FullNowPlayingSheet].
 */
@Composable
private fun PlaybackProgressSection(
    trackId: String,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    onSeekTo: (Long) -> Unit,
) {
    val progress by progressStateFlow.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    var isDraggingSlider by remember(trackId) { mutableStateOf(false) }
    var sliderDraftMs by remember(trackId) { mutableLongStateOf(progress.currentPositionMs) }

    val minMs = progress.trimStartMs.coerceAtLeast(0L)
    val maxMs = progress.durationMs.coerceAtLeast(minMs + 1L)
    val displayedMs = (if (isDraggingSlider) sliderDraftMs else progress.currentPositionMs).coerceIn(minMs, maxMs)

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = displayedMs.toFloat(),
            valueRange = minMs.toFloat()..maxMs.toFloat(),
            onValueChange = { rawValue ->
                isDraggingSlider = true
                sliderDraftMs = rawValue.toLong().coerceIn(minMs, maxMs)
            },
            onValueChangeFinished = {
                val target = sliderDraftMs
                isDraggingSlider = false
                onSeekTo(target)
            },
            colors = SliderDefaults.colors(
                thumbColor = palette.accentPink,
                activeTrackColor = palette.accentPink,
                inactiveTrackColor = palette.sliderInactiveTrack,
            ),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatMs(displayedMs),
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatMs(maxMs),
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackQueueBottomSheet(
    playback: PlaybackUiState,
    onDismiss: () -> Unit,
    onCyclePlayMode: () -> Unit,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onMoveIndex: (Int, Int) -> Unit,
    onMoveToNext: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onSaveAsPlaylist: (String) -> Unit,
) {
    val items = playback.queue.items
    val source = playback.queue.source
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()

    var showSavePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var savePlaylistName by rememberSaveable { mutableStateOf("") }
    var showClearConfirmDialog by rememberSaveable { mutableStateOf(false) }
    val previewCount = items.count { it.isPreview }

    LaunchedEffect(Unit) {
        val cur = playback.queue.currentIndex
        if (cur in items.indices) {
            listState.scrollToItem((cur - 1).coerceAtLeast(0))
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
        ) {
            // Sheet header: clickable PlayMode pill + QueueSource subtitle + Save/Clear actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val modeTint = when (playback.playMode) {
                        PlayMode.LIST_LOOP -> palette.accentCyan
                        PlayMode.SHUFFLE -> palette.accentPink
                        PlayMode.REPEAT_ONE -> palette.accentCyan
                        PlayMode.ORDER_ONCE -> colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.subtleItemFill,
                        onClick = onCyclePlayMode,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = playModeIcon(playback.playMode),
                                contentDescription = playback.playMode.labelZh,
                                tint = modeTint,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "${playback.playMode.labelZh} (${items.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = source.displayOrigin(),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(
                        onClick = {
                            savePlaylistName = source.label.removePrefix("歌单：").takeIf { it.isNotBlank() } ?: ""
                            showSavePlaylistDialog = true
                        },
                        enabled = items.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("另存为歌单")
                    }
                    IconButton(
                        onClick = { showClearConfirmDialog = true },
                        enabled = items.isNotEmpty(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "清空队列",
                            tint = if (items.isNotEmpty()) colorScheme.onSurfaceVariant else palette.textMuted,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = palette.subtleItemFill)
            Spacer(modifier = Modifier.height(8.dp))

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "当前播放队列为空，可在曲库或歌单中选择曲目播放或插队",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(
                        items = items,
                        key = { idx, item -> "${idx}_${item.id}" },
                        contentType = { _, _ -> "queue_item" },
                    ) { index, item ->
                        val isCurrent = index == playback.queue.currentIndex
                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { target ->
                                when (target) {
                                    SwipeToDismissBoxValue.EndToStart -> {
                                        onRemoveIndex(index)
                                        true
                                    }
                                    SwipeToDismissBoxValue.StartToEnd -> false
                                    SwipeToDismissBoxValue.Settled -> true
                                }
                            },
                            positionalThreshold = { it * 0.38f },
                        )
                        var showReorderMenu by remember(item.id) { mutableStateOf(false) }
                        SwipeToDismissBox(
                            state = dismissState,
                            backgroundContent = { QueueSwipeBackground(dismissState) },
                            enableDismissFromStartToEnd = false,
                            enableDismissFromEndToStart = true,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isCurrent) palette.activeHighlightFill else palette.subtleItemFill)
                                    .clickable { onSelectIndex(index) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArtworkThumb(
                                    coverUrl = item.cover,
                                    sizeDp = 38,
                                    cornerRadiusDp = 8,
                                    contentDescription = item.title,
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = item.title,
                                            color = if (isCurrent) palette.accentPink else colorScheme.onSurface,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isCurrent) {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = palette.accentPink.copy(alpha = 0.16f),
                                            ) {
                                                Text(
                                                    text = if (playback.isPlaying) "播放中" else "当前",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.accentPink,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = item.artist,
                                        color = colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Box {
                                    IconButton(
                                        onClick = { showReorderMenu = true },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.MoreVert,
                                            contentDescription = "调序",
                                            tint = palette.textMuted,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showReorderMenu,
                                        onDismissRequest = { showReorderMenu = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("置顶为下一首") },
                                            onClick = {
                                                showReorderMenu = false
                                                onMoveToNext(index)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("上移") },
                                            enabled = index > 0,
                                            onClick = {
                                                showReorderMenu = false
                                                onMoveIndex(index, index - 1)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("下移") },
                                            enabled = index < items.lastIndex,
                                            onClick = {
                                                showReorderMenu = false
                                                onMoveIndex(index, index + 1)
                                            },
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onRemoveIndex(index) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "从队列移除",
                                        tint = palette.textMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSavePlaylistDialog) {
        AlertDialog(
            onDismissRequest = { showSavePlaylistDialog = false },
            title = { Text("另存当前队列为歌单") },
            text = {
                Column {
                    OutlinedTextField(
                        value = savePlaylistName,
                        onValueChange = { savePlaylistName = it },
                        label = { Text("新歌单名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (previewCount > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "队列含 $previewCount 首试听曲目，保存时将自动导入曲库后创建歌单。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = savePlaylistName.trim()
                        if (trimmed.isNotEmpty()) {
                            onSaveAsPlaylist(trimmed)
                            showSavePlaylistDialog = false
                            savePlaylistName = ""
                        }
                    },
                    enabled = savePlaylistName.isNotBlank(),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePlaylistDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("清空当前播放队列？") },
            text = {
                Text(
                    text = "仅清空当前临时待播列表，不会删除曲库中的曲目或任何已保存的歌单。",
                    color = colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearQueue()
                    },
                ) {
                    Text("确认清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun QueueSwipeBackground(state: SwipeToDismissBoxState) {
    val direction = state.dismissDirection
    val background = if (direction == SwipeToDismissBoxValue.EndToStart) {
        Color(0xFFD97706)
    } else {
        Color.Transparent
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (direction == SwipeToDismissBoxValue.EndToStart) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "移出队列",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun LyricsManagerDialog(
    track: TrackItem,
    lyricSearchResults: List<LyricSearchResult>,
    isSearching: Boolean,
    onDismiss: () -> Unit,
    onSearch: (String) -> Unit,
    onSelectCandidate: (LyricSearchResult) -> Unit,
    onSaveCustom: (String) -> Unit,
    onDeleteAndRefresh: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable(track.id) { mutableStateOf(track.title) }
    var customLrc by rememberSaveable(track.id) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("歌词管理") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color.Transparent,
                ) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("搜词换词") })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("粘贴歌词") })
                }

                if (selectedTab == 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = { Text("关键词") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = { onSearch(searchQuery) },
                            enabled = !isSearching,
                        ) {
                            if (isSearching) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            } else {
                                Icon(Icons.Rounded.Search, contentDescription = "搜词")
                            }
                        }
                    }

                    if (lyricSearchResults.isEmpty()) {
                        Text(
                            text = if (isSearching) "正在检索多源歌词…" else "输入歌名或歌手点击搜索，从网易云/LRCLIB/B站字幕选择匹配歌词",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textMuted,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            itemsIndexed(
                                items = lyricSearchResults,
                                key = { idx, item -> "${idx}_${item.id}" },
                                contentType = { _, _ -> "lyric_candidate" },
                            ) { _, cand ->
                                GlassCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 12.dp,
                                    onClick = { onSelectCandidate(cand) },
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = cand.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = buildString {
                                                append(cand.artist)
                                                append(" · ")
                                                append(cand.source)
                                                if (cand.lineCount > 0) append(" · ${cand.lineCount}行")
                                                if (cand.hasTrans) append(" · 双语")
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.accentCyan,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (cand.preview.isNotBlank()) {
                                            Text(
                                                text = cand.preview,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = customLrc,
                        onValueChange = { customLrc = it },
                        label = { Text("粘贴 LRC / SRT 或纯文本歌词") },
                        minLines = 6,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = { onSaveCustom(customLrc) },
                        enabled = customLrc.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("保存自定义歌词")
                    }
                }

                OutlinedButton(
                    onClick = onDeleteAndRefresh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("删除缓存歌词并重新匹配")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

/**
 * Shared trim editor (`DEC` I4) supporting ±1s/±5s nudges, reset, and one-tap current position
 * marking when the edited track is currently playing.
 */
@Composable
fun TrimEditorDialog(
    track: TrackItem,
    isCurrentTrack: Boolean,
    progressStateFlow: StateFlow<PlaybackProgressState>?,
    onDismiss: () -> Unit,
    onSave: (trimStart: Double, trimEnd: Double) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var startInput by remember(track.id) { mutableStateOf(formatTrimSec(track.trimStart)) }
    var endInput by remember(track.id) { mutableStateOf(formatTrimSec(track.trimEnd)) }
    val liveProgress = if (progressStateFlow != null) {
        progressStateFlow.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val currentSec = liveProgress?.let { (it.currentPositionMs / 1000.0).coerceAtLeast(0.0) }
    val canMarkCurrent = isCurrentTrack && currentSec != null
    val startValue = startInput.trim().toDoubleOrNull()
    val endValue = endInput.trim().toDoubleOrNull()
    val valid = startValue != null && endValue != null && isValidTrimRange(startValue, endValue)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("掐头去尾") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "起点（秒）",
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = startInput,
                    onValueChange = { startInput = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                TrimAdjustRow(
                    enabled = startValue != null,
                    canMarkCurrent = canMarkCurrent,
                    onDelta = { delta ->
                        startValue?.let { startInput = formatTrimSec((it + delta).coerceAtLeast(0.0)) }
                    },
                    onMarkCurrent = { currentSec?.let { startInput = formatTrimSec(it) } },
                )
                Text(
                    text = "终点（秒，0 表示完整结尾）",
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = endInput,
                    onValueChange = { endInput = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                TrimAdjustRow(
                    enabled = endValue != null,
                    canMarkCurrent = canMarkCurrent,
                    onDelta = { delta ->
                        endValue?.let { endInput = formatTrimSec((it + delta).coerceAtLeast(0.0)) }
                    },
                    onMarkCurrent = { currentSec?.let { endInput = formatTrimSec(it) } },
                )
                Text(
                    text = if (valid) {
                        "起点 ${formatTrimSec(startValue)}s · 终点 ${formatTrimSec(endValue)}s"
                    } else {
                        "区间无效：终点需大于起点 0.5 秒以上（0 表示完整结尾）"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (valid) colorScheme.onSurfaceVariant else colorScheme.error,
                )
                TextButton(
                    onClick = {
                        startInput = "0.0"
                        endInput = "0.0"
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text("重置")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (startValue != null && endValue != null) {
                        onSave(startValue, endValue)
                    }
                },
                enabled = valid,
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun TrimAdjustRow(
    enabled: Boolean,
    canMarkCurrent: Boolean,
    onDelta: (Int) -> Unit,
    onMarkCurrent: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(-5, -1, 1, 5).forEach { delta ->
            TextButton(
                onClick = { onDelta(delta) },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 2.dp),
                modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 1.dp),
            ) {
                Text(
                    text = if (delta > 0) "+${delta}s" else "${delta}s",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }
        TextButton(
            onClick = onMarkCurrent,
            enabled = canMarkCurrent,
            contentPadding = PaddingValues(horizontal = 5.dp, vertical = 2.dp),
            modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 1.dp),
        ) {
            Text(
                text = "设为当前进度",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

private fun formatTrimSec(value: Double): String =
    String.format(Locale.CHINA, "%.1f", value.coerceAtLeast(0.0))

/**
 * Real album / video cover artwork with smooth crossfade, memory/disk caching via global
 * anti-hotlink Coil [coil.ImageLoader], and graceful gradient + music-note fallback (A-06).
 */
@Composable
fun ArtworkThumb(
    sizeDp: Int,
    modifier: Modifier = Modifier,
    coverUrl: String? = null,
    cornerRadiusDp: Int = 14,
    contentDescription: String? = null,
) {
    val context = LocalContext.current
    val normalizedUrl = remember(coverUrl) { BiliImageHeaders.normalizeImageUrl(coverUrl) }
    var imageLoaded by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(cornerRadiusDp.dp))
            .background(
                Brush.linearGradient(listOf(BiliPink, BiliViolet, BiliCyan)),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageLoaded) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size((sizeDp * 0.48f).dp),
            )
        }
        if (normalizedUrl != null) {
            val request = remember(context, normalizedUrl) {
                ImageRequest.Builder(context)
                    .data(normalizedUrl)
                    .crossfade(220)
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
    }
}

/**
 * Circular user avatar for logged-in Bilibili accounts in Settings (A-06).
 */
@Composable
fun UserAvatar(
    faceUrl: String?,
    displayName: String,
    sizeDp: Int = 48,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val normalizedUrl = remember(faceUrl) { BiliImageHeaders.normalizeImageUrl(faceUrl) }
    var imageLoaded by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(listOf(BiliPink, BiliCyan)),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageLoaded) {
            val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString()
            if (!initial.isNullOrBlank()) {
                Text(
                    text = initial,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = (sizeDp * 0.4f).sp,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size((sizeDp * 0.52f).dp),
                )
            }
        }
        if (normalizedUrl != null) {
            val request = remember(context, normalizedUrl) {
                ImageRequest.Builder(context)
                    .data(normalizedUrl)
                    .crossfade(220)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                onSuccess = { imageLoaded = true },
                onError = { imageLoaded = false },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * A-11: Lyric offset control chip with >= 48dp touch target while keeping a sleek visual footprint.
 */
@Composable
private fun OffsetChip(label: String, onClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = colorScheme.secondaryContainer,
        ) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    }
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%02d:%02d".format(min, sec)
}

private fun formatSec(sec: Double): String = formatMs((sec * 1000.0).toLong())
