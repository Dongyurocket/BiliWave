package com.biliwave.android.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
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
import com.biliwave.android.playback.SleepTimerState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.isValidTrimRange
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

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
    val palette = BiliWaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 48.dp.toPx() }
    val expandThresholdPx = with(density) { 32.dp.toPx() }
    val maxOffsetPx = with(density) { 72.dp.toPx() }
    var horizontalDrag by remember(track.id) { mutableFloatStateOf(0f) }
    var verticalDrag by remember(track.id) { mutableFloatStateOf(0f) }
    val currentOnExpand by rememberUpdatedState(onExpand)
    val currentOnSkipNext by rememberUpdatedState(onSkipNext)
    val currentOnSkipPrevious by rememberUpdatedState(onSkipPrevious)

    val containerShape = RoundedCornerShape(BiliWaveRadius.Md)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = containerShape,
        color = palette.surfaceElevated,
        contentColor = palette.textPrimary,
        border = BorderStroke(0.75.dp, palette.borderHairline),
        shadowElevation = 4.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .offset { IntOffset(horizontalDrag.roundToInt(), 0) }
                        // BUG-10: only lock drag axis and consume after exceeding touchSlop;
                        // clean taps (within touchSlop) reliably invoke onExpand().
                        .pointerInput(track.id) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val touchSlop = viewConfiguration.touchSlop
                                var totalX = 0f
                                var totalY = 0f
                                var lockedHorizontal: Boolean? = null
                                var movedPastSlop = false
                                var cancelled = false

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        if (!movedPastSlop && !change.isConsumed) {
                                            change.consume()
                                            currentOnExpand()
                                        }
                                        break
                                    }
                                    if (change.isConsumed) {
                                        cancelled = true
                                        break
                                    }
                                    val delta = change.positionChange()
                                    totalX += delta.x
                                    totalY += delta.y
                                    if (!movedPastSlop) {
                                        if (abs(totalX) > touchSlop || abs(totalY) > touchSlop) {
                                            movedPastSlop = true
                                            lockedHorizontal = abs(totalX) >= abs(totalY)
                                        }
                                    }
                                    if (movedPastSlop) {
                                        change.consume()
                                        if (lockedHorizontal == true) {
                                            horizontalDrag = totalX.coerceIn(-maxOffsetPx, maxOffsetPx)
                                        } else if (lockedHorizontal == false) {
                                            verticalDrag = totalY.coerceIn(-maxOffsetPx, maxOffsetPx)
                                        }
                                    }
                                }

                                if (!cancelled && movedPastSlop) {
                                    when (lockedHorizontal) {
                                        true -> {
                                            if (horizontalDrag <= -swipeThresholdPx) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                currentOnSkipNext()
                                            } else if (horizontalDrag >= swipeThresholdPx) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                currentOnSkipPrevious()
                                            }
                                        }
                                        false -> {
                                            if (verticalDrag <= -expandThresholdPx) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                currentOnExpand()
                                            }
                                        }
                                        null -> Unit
                                    }
                                }
                                horizontalDrag = 0f
                                verticalDrag = 0f
                            }
                        }
                        .padding(start = 10.dp, top = 8.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = track.cover,
                        sizeDp = 42,
                        cornerRadiusDp = 12,
                        contentDescription = track.title,
                        modifier = Modifier.border(
                            0.5.dp,
                            palette.borderHairline,
                            RoundedCornerShape(BiliWaveRadius.Sm),
                        ),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (playback.qualityLabel.isNotBlank()) {
                                "${track.artist} · ${playback.qualityLabel}"
                            } else {
                                track.artist
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    if (playback.isBuffering) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = palette.brandPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playback.isPlaying) "暂停" else "播放",
                            tint = palette.textPrimary,
                        )
                    }
                }
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = palette.textSecondary,
                    )
                }
                IconButton(
                    onClick = onOpenQueue,
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = palette.textSecondary,
                    )
                }
            }
            // AU-21: Horizontally inset 2dp progress strip so rounded corners never clip the ends.
            MiniPlayerThinProgressBar(progressStateFlow = progressStateFlow)
            Spacer(modifier = Modifier.height(2.dp))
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
            .padding(horizontal = 14.dp)
            .height(2.dp)
            .clip(RoundedCornerShape(BiliWaveRadius.Full)),
        color = palette.brandPrimary,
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
    sleepTimerStateFlow: StateFlow<SleepTimerState>? = null,
) {
    val track = playback.currentTrack ?: return
    val palette = BiliWaveTheme.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val dismissThresholdPx = with(density) { 120.dp.toPx() }
    val coverSwipeThresholdPx = with(density) { 48.dp.toPx() }
    val canMutateLyrics = BiliWaveViewModel.canMutateLyricsForTrack(track)

    // AU-21: Cover-first (0) + Full-height Lyrics (1) dual-view player.
    var activeViewMode by rememberSaveable { mutableIntStateOf(0) }
    var showLyricsDialog by rememberSaveable { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showPlaylistPicker by rememberSaveable { mutableStateOf(false) }
    var showTrimEditor by rememberSaveable { mutableStateOf(false) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var coverDragX by remember(track.id) { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val currentOnSkipNext by rememberUpdatedState(onSkipNext)
    val currentOnSkipPrevious by rememberUpdatedState(onSkipPrevious)

    var lastStatusNotice by remember { mutableStateOf<String?>(null) }
    var lastStatusNoticeIsError by remember { mutableStateOf(false) }
    val activeStatusNotice = playback.statusNotice
    if (activeStatusNotice != null) {
        lastStatusNotice = activeStatusNotice
        lastStatusNoticeIsError = playback.isErrorNotice ||
            activeStatusNotice.contains("失败") ||
            activeStatusNotice.contains("错误")
    }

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
            activeViewMode == 1 -> activeViewMode = 0
            else -> onDismiss()
        }
    }

    val dismissAlpha = (1f - (dragOffsetY / (dismissThresholdPx * 3f)).coerceIn(0f, 0.25f))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { isTraversalGroup = true }
            .offset { IntOffset(0, dragOffsetY.roundToInt()) }
            .alpha(dismissAlpha)
            .background(Brush.verticalGradient(palette.playerGradient))
            // Block clicks & modal interaction from leaking to the underlying Scaffold
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: collapse + dual-view switcher (封面 / 歌词) + queue origin + favorite
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(verticalSheetDrag),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "收起播放页",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(28.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Compact Cover / Lyrics segmented pill switcher
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                        color = palette.surfaceSubtle,
                        border = BorderStroke(0.75.dp, palette.borderHairline),
                    ) {
                        Row(
                            modifier = Modifier.padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            listOf("封面", "歌词").forEachIndexed { idx, label ->
                                val selected = activeViewMode == idx
                                Surface(
                                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                                    color = if (selected) {
                                        if (palette.isDark) palette.surfaceElevated else palette.surfaceBase
                                    } else {
                                        Color.Transparent
                                    },
                                    onClick = { activeViewMode = idx },
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) palette.textPrimary else palette.textMuted,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (playback.queue.source.isSpecified) {
                        Text(
                            text = playback.queue.source.displayOrigin(),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                .clickable(onClick = onOpenQueue)
                                .padding(horizontal = 8.dp, vertical = 1.dp),
                        )
                    }
                }

                IconButton(
                    onClick = { onToggleFavorite(track) },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (track.favorite) "取消收藏" else "收藏",
                        tint = if (track.favorite) palette.brandPrimary else palette.textSecondary,
                    )
                }
            }

            AnimatedVisibility(
                visible = activeStatusNotice != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                val notice = lastStatusNotice ?: return@AnimatedVisibility
                if (lastStatusNoticeIsError) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.accentError,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        TextButton(
                            onClick = onRetry,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        ) {
                            Text("重试", color = palette.accentError)
                        }
                    }
                } else {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accentInfo,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    )
                }
            }

            // Main stage: Cover-first view (0) vs Full-height Lyrics view (1)
            AnimatedContent(
                targetState = activeViewMode,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(150)) },
                label = "now_playing_view_mode",
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { mode ->
                if (mode == 0) {
                    // --- Cover-first View ---
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(verticalSheetDrag),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            contentAlignment = Alignment.Center,
                        ) {
                            val coverDp = minOf(maxWidth - 32.dp, 276.dp).coerceIn(196.dp, 280.dp)
                            Box(
                                modifier = Modifier
                                    .size(coverDp + 24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                // Ambient radial glow behind the album artwork
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.radialGradient(
                                                colors = listOf(
                                                    palette.brandPrimary.copy(alpha = if (palette.isDark) 0.24f else 0.16f),
                                                    Color.Transparent,
                                                ),
                                            ),
                                            shape = CircleShape,
                                        ),
                                )
                                ArtworkThumb(
                                    modifier = Modifier
                                        .offset { IntOffset(coverDragX.roundToInt(), 0) }
                                        .shadow(
                                            elevation = if (palette.isDark) 18.dp else 14.dp,
                                            shape = RoundedCornerShape(BiliWaveRadius.Lg),
                                            clip = false,
                                        )
                                        // Axis-locked horizontal cover swipe + clean tap to open Lyrics view
                                        .pointerInput(track.id) {
                                            awaitEachGesture {
                                                val down = awaitFirstDown(requireUnconsumed = false)
                                                val touchSlop = viewConfiguration.touchSlop
                                                var totalX = 0f
                                                var totalY = 0f
                                                var lockedHorizontal: Boolean? = null
                                                var movedPastSlop = false
                                                var cancelled = false

                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                    if (!change.pressed) {
                                                        if (!movedPastSlop && !change.isConsumed) {
                                                            change.consume()
                                                            activeViewMode = 1
                                                        }
                                                        break
                                                    }
                                                    if (change.isConsumed) {
                                                        cancelled = true
                                                        break
                                                    }
                                                    val delta = change.positionChange()
                                                    totalX += delta.x
                                                    totalY += delta.y
                                                    if (!movedPastSlop) {
                                                        if (abs(totalX) > touchSlop || abs(totalY) > touchSlop) {
                                                            movedPastSlop = true
                                                            lockedHorizontal = abs(totalX) >= abs(totalY)
                                                            if (lockedHorizontal == false) {
                                                                break
                                                            }
                                                        }
                                                    }
                                                    if (lockedHorizontal == true) {
                                                        change.consume()
                                                        coverDragX = totalX.coerceIn(-120f, 120f)
                                                    }
                                                }

                                                if (!cancelled && lockedHorizontal == true) {
                                                    if (coverDragX <= -coverSwipeThresholdPx) {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        currentOnSkipNext()
                                                    } else if (coverDragX >= coverSwipeThresholdPx) {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        currentOnSkipPrevious()
                                                    }
                                                }
                                                coverDragX = 0f
                                            }
                                        },
                                    coverUrl = track.cover,
                                    sizeDp = coverDp.value.roundToInt(),
                                    cornerRadiusDp = 24,
                                    contentDescription = track.title,
                                )
                            }
                        }

                        // Song identity block
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = palette.textPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = track.artist,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (playback.qualityLabel.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                                        color = palette.infoSoftContainer,
                                    ) {
                                        Text(
                                            text = playback.qualityLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.onInfoSoft,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            if (track.trimStart > 0.0 || track.trimEnd > 0.0) {
                                Text(
                                    text = "裁剪区间：${formatSec(track.trimStart)} - ${if (track.trimEnd > 0) formatSec(track.trimEnd) else "结尾"}",
                                    style = BiliWaveTextStyles.numericLabel,
                                    color = palette.accentInfo,
                                )
                            }
                            if (track.isPreview) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Surface(
                                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                                    color = palette.brandSoftContainer,
                                    onClick = { onImportCurrentTrack(track) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = null,
                                            tint = palette.onBrandSoft,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "加入曲库",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = palette.onBrandSoft,
                                        )
                                    }
                                }
                            }
                        }

                        // 2-line live synced lyric teaser (tap to expand into Lyrics view)
                        LiveLyricTeaser(
                            lyrics = playback.lyrics,
                            progressStateFlow = progressStateFlow,
                            onTapToOpenLyrics = { activeViewMode = 1 },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                        )
                    }
                } else {
                    // --- Full-height Lyrics View ---
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 6.dp),
                    ) {
                        // Compact 52dp header (tap returns to Cover view)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                                .clickable { activeViewMode = 0 }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ArtworkThumb(
                                coverUrl = track.cover,
                                sizeDp = 44,
                                cornerRadiusDp = 12,
                                contentDescription = track.title,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = track.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (track.isPreview) {
                                Surface(
                                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                                    color = palette.brandSoftContainer,
                                    onClick = { onImportCurrentTrack(track) },
                                ) {
                                    Text(
                                        text = "加入曲库",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.onBrandSoft,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        SoftCardContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            cornerRadius = BiliWaveRadius.Md,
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
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "歌词",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.textSecondary,
                                            maxLines = 1,
                                        )
                                        Text(
                                            text = "点击跳转",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        OffsetChip("-0.5s") { onAdjustLyricOffset(-0.5) }
                                        OffsetChip(
                                            if (playback.lyricOffsetSec == 0.0) {
                                                "0.0s"
                                            } else {
                                                String.format(
                                                    Locale.US,
                                                    "%+.1fs",
                                                    playback.lyricOffsetSec,
                                                )
                                            },
                                        ) { onResetLyricOffset() }
                                        OffsetChip("+0.5s") { onAdjustLyricOffset(0.5) }
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                SynchronizedLyricsContent(
                                    lyrics = playback.lyrics,
                                    lyricOffsetSec = playback.lyricOffsetSec,
                                    progressStateFlow = progressStateFlow,
                                    canMutateLyrics = canMutateLyrics,
                                    onSeekTo = onSeekTo,
                                    onOpenLyricsDialog = { showLyricsDialog = true },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Secondary tool row: 5 equal-width icon + micro-label actions, zero horizontal scrolling.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    val speedTint = if (playback.playbackSpeed != 1.0f) {
                        palette.brandPrimary
                    } else {
                        palette.textSecondary
                    }
                    PlayerToolAction(
                        icon = Icons.Rounded.Speed,
                        label = "${playback.playbackSpeed}x",
                        contentDescription = "倍速",
                        tint = speedTint,
                        onClick = { showSpeedMenu = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DropdownMenu(
                        expanded = showSpeedMenu,
                        onDismissRequest = { showSpeedMenu = false },
                    ) {
                        PlaybackQueue.PLAYBACK_SPEED_OPTIONS.forEach { spd ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${spd}x" + if (spd == playback.playbackSpeed) " ✓" else "",
                                        color = if (spd == playback.playbackSpeed) palette.brandPrimary else palette.textPrimary,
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

                // BUG-02: isolated sleep timer state collection prevents per-second full-sheet recomposition.
                SleepTimerToolAction(
                    sleepTimerStateFlow = sleepTimerStateFlow,
                    fallbackState = playback.sleepTimer,
                    onSetSleepTimer = onSetSleepTimer,
                    modifier = Modifier.weight(1f),
                )

                PlayerToolAction(
                    icon = Icons.Rounded.Lyrics,
                    label = if (canMutateLyrics) "换词" else "歌词",
                    contentDescription = "管理歌词",
                    tint = palette.textSecondary,
                    onClick = { showLyricsDialog = true },
                    modifier = Modifier.weight(1f),
                )

                if (!track.isPreview) {
                    val trimActive = track.trimStart > 0.0 || track.trimEnd > 0.0
                    PlayerToolAction(
                        icon = Icons.Rounded.ContentCut,
                        label = "裁剪",
                        contentDescription = "掐头去尾",
                        tint = if (trimActive) palette.accentInfo else palette.textSecondary,
                        onClick = { showTrimEditor = true },
                        modifier = Modifier.weight(1f),
                    )
                }

                PlayerToolAction(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    label = "歌单",
                    contentDescription = "加入歌单",
                    tint = palette.textSecondary,
                    onClick = { showPlaylistPicker = true },
                    modifier = Modifier.weight(1f),
                )
            }

            // A-11: Localized progress slider & tabular time readouts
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
                    PlayMode.LIST_LOOP -> palette.accentInfo
                    PlayMode.SHUFFLE -> palette.brandPrimary
                    PlayMode.REPEAT_ONE -> palette.accentInfo
                    PlayMode.ORDER_ONCE -> palette.textSecondary
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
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
                IconButton(
                    onClick = onSkipPrevious,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "上一首",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = palette.brandPrimaryFill,
                    shadowElevation = 6.dp,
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
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                IconButton(
                    onClick = onOpenQueue,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = palette.textPrimary,
                    )
                }
            }
        }
    }

    if (showLyricsDialog) {
        LyricsManagerDialog(
            track = track,
            canMutateLyrics = canMutateLyrics,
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
            onImportTrack = {
                onImportCurrentTrack(track)
                showLyricsDialog = false
            },
        )
    }

    if (showPlaylistPicker) {
        AddToPlaylistDialog(
            trackTitle = track.title,
            playlists = playlists,
            existingTrackId = track.id.takeIf { !track.isPreview },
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
 * 2-line live synced lyric teaser shown on the Cover-first view.
 * Subscribes ONLY to distinct `activeLyricIndex` changes (preserving A-11 perf isolation).
 */
@Composable
private fun LiveLyricTeaser(
    lyrics: List<LyricLineItem>,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    onTapToOpenLyrics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val activeLyricIndexFlow = remember(progressStateFlow) {
        progressStateFlow.map { it.activeLyricIndex }.distinctUntilChanged()
    }
    val activeIdx by activeLyricIndexFlow.collectAsStateWithLifecycle(
        initialValue = progressStateFlow.value.activeLyricIndex,
    )

    Surface(
        modifier = modifier.heightIn(min = 52.dp),
        shape = RoundedCornerShape(BiliWaveRadius.Sm),
        color = palette.surfaceSubtle.copy(alpha = 0.65f),
        border = BorderStroke(0.5.dp, palette.borderSubtle),
        onClick = onTapToOpenLyrics,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (lyrics.isEmpty()) {
                Text(
                    text = "暂无同步歌词 · 轻点查看歌词面板",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                val safeIdx = activeIdx.coerceIn(0, lyrics.lastIndex)
                val primaryLine = lyrics[safeIdx]
                val secondaryText = primaryLine.trans.ifBlank {
                    lyrics.getOrNull(safeIdx + 1)?.text.orEmpty()
                }
                Text(
                    text = primaryLine.text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (secondaryText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = secondaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerToolAction(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * BUG-02: Localized sleep timer tool action collecting independent [sleepTimerStateFlow]
 * so per-second countdown ticks only recompose this single button instead of the whole app.
 */
@Composable
private fun SleepTimerToolAction(
    sleepTimerStateFlow: StateFlow<SleepTimerState>?,
    fallbackState: SleepTimerState,
    onSetSleepTimer: (SleepTimerOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val timerState = if (sleepTimerStateFlow != null) {
        sleepTimerStateFlow.collectAsStateWithLifecycle().value
    } else {
        fallbackState
    }
    var showSleepMenu by remember { mutableStateOf(false) }
    val tint = if (timerState.isActive) palette.accentInfo else palette.textSecondary

    Box(modifier = modifier) {
        PlayerToolAction(
            icon = Icons.Rounded.Bedtime,
            label = timerState.badgeLabel(),
            contentDescription = "定时关闭",
            tint = tint,
            onClick = { showSleepMenu = true },
            modifier = Modifier.fillMaxWidth(),
        )
        DropdownMenu(
            expanded = showSleepMenu,
            onDismissRequest = { showSleepMenu = false },
        ) {
            SleepTimerOption.entries.forEach { option ->
                val selected = timerState.option == option
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option.labelZh + if (selected) " ✓" else "",
                            color = if (selected) palette.accentInfo else palette.textPrimary,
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
}

/**
 * A-11: Localized lyrics list subscribing ONLY to distinct `activeLyricIndex` changes.
 */
@Composable
private fun SynchronizedLyricsContent(
    lyrics: List<LyricLineItem>,
    lyricOffsetSec: Double,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    canMutateLyrics: Boolean,
    onSeekTo: (Long) -> Unit,
    onOpenLyricsDialog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors

    if (lyrics.isEmpty()) {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("暂无歌词", style = MaterialTheme.typography.bodyMedium, color = palette.textMuted)
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onOpenLyricsDialog) {
                    Text(
                        text = if (canMutateLyrics) "搜词 / 粘贴歌词" else "重新匹配试听歌词",
                        color = palette.accentInfo,
                    )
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .background(if (isActive) palette.brandSoftContainer else Color.Transparent)
                        .clickable {
                            val targetMs = ((line.timeSec - lyricOffsetSec) * 1000.0)
                                .toLong()
                                .coerceAtLeast(0L)
                            onSeekTo(targetMs)
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = line.text,
                        style = if (isActive) {
                            MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 24.sp)
                        } else {
                            MaterialTheme.typography.bodyLarge
                        },
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isActive) palette.onBrandSoft else palette.textSecondary,
                    )
                    if (line.trans.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = line.trans,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isActive) palette.onBrandSoft.copy(alpha = 0.85f) else palette.textMuted,
                        )
                    }
                }
            }
        }

        if (showReturnToCurrent) {
            // Isolated infoSoftContainer + onInfoSoft (NEVER cyan text on pink container!)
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
                    .padding(end = 6.dp, bottom = 6.dp)
                    .heightIn(min = 38.dp),
                shape = RoundedCornerShape(BiliWaveRadius.Full),
                color = palette.infoSoftContainer,
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = palette.onInfoSoft,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "回到当前句",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.onInfoSoft,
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
 * A-11: Localized progress slider & tabular (`tnum`) time readouts collecting 500ms [PlaybackProgressState].
 */
@Composable
private fun PlaybackProgressSection(
    trackId: String,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    onSeekTo: (Long) -> Unit,
) {
    val progress by progressStateFlow.collectAsStateWithLifecycle()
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
                thumbColor = palette.brandPrimary,
                activeTrackColor = palette.brandPrimary,
                inactiveTrackColor = palette.sliderInactiveTrack,
            ),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatMs(displayedMs),
                style = BiliWaveTextStyles.numericLabel,
                color = palette.textSecondary,
            )
            Text(
                text = formatMs(maxMs),
                style = BiliWaveTextStyles.numericLabel,
                color = palette.textSecondary,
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

    BiliWaveModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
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
                        PlayMode.LIST_LOOP -> palette.accentInfo
                        PlayMode.SHUFFLE -> palette.brandPrimary
                        PlayMode.REPEAT_ONE -> palette.accentInfo
                        PlayMode.ORDER_ONCE -> palette.textSecondary
                    }
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                        color = palette.surfaceSubtle,
                        onClick = onCyclePlayMode,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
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
                                color = palette.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = source.displayOrigin(),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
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
                        modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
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
                        modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "清空队列",
                            tint = if (items.isNotEmpty()) palette.textSecondary else palette.textMuted,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = palette.borderSubtle)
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
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(
                        items = items,
                        key = { _, item -> item.id },
                        contentType = { _, _ -> "queue_item" },
                    ) { index, item ->
                        val isCurrent = index == playback.queue.currentIndex
                        val currentIndex by rememberUpdatedState(index)
                        val currentOnRemoveIndex by rememberUpdatedState(onRemoveIndex)
                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { target ->
                                when (target) {
                                    SwipeToDismissBoxValue.EndToStart -> {
                                        currentOnRemoveIndex(currentIndex)
                                        // BUG-07: return false so undo restoration starts in Settled state.
                                        false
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
                            BiliWaveTrackRow(
                                title = item.title,
                                subtitle = item.artist,
                                coverUrl = item.cover,
                                isPlayingCurrent = isCurrent,
                                compact = true,
                                badgeText = if (isCurrent) {
                                    if (playback.isPlaying) "播放中" else "当前"
                                } else {
                                    null
                                },
                                onClick = { onSelectIndex(index) },
                                trailingContent = {
                                    Box {
                                        IconButton(
                                            onClick = { showReorderMenu = true },
                                            modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                        ) {
                                            Icon(
                                                Icons.Rounded.MoreVert,
                                                contentDescription = "调序",
                                                tint = if (isCurrent) palette.onBrandSoft else palette.textMuted,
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
                                        modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "从队列移除",
                                            tint = if (isCurrent) palette.onBrandSoft else palette.textMuted,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSavePlaylistDialog) {
        BiliWaveDialog(
            onDismissRequest = { showSavePlaylistDialog = false },
            title = { Text("另存当前队列为歌单") },
            text = {
                Column {
                    OutlinedTextField(
                        value = savePlaylistName,
                        onValueChange = { savePlaylistName = it },
                        label = { Text("新歌单名称") },
                        singleLine = true,
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (previewCount > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "队列含 $previewCount 首试听曲目，保存时将自动导入曲库后创建歌单。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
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
        BiliWaveDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("清空当前播放队列？") },
            text = {
                Text(
                    text = "仅清空当前临时待播列表，不会删除曲库中的曲目或任何已保存的歌单。",
                    color = palette.textSecondary,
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
    val palette = BiliWaveTheme.colors
    val direction = state.dismissDirection
    val background = if (direction == SwipeToDismissBoxValue.EndToStart) {
        palette.accentWarning
    } else {
        Color.Transparent
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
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
    canMutateLyrics: Boolean,
    lyricSearchResults: List<LyricSearchResult>,
    isSearching: Boolean,
    onDismiss: () -> Unit,
    onSearch: (String) -> Unit,
    onSelectCandidate: (LyricSearchResult) -> Unit,
    onSaveCustom: (String) -> Unit,
    onDeleteAndRefresh: () -> Unit,
    onImportTrack: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable(track.id) { mutableStateOf(track.title) }
    var customLrc by rememberSaveable(track.id) { mutableStateOf("") }

    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("歌词管理") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!canMutateLyrics) {
                    // AU-09: Guard formal lyric mutations for preview tracks.
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        color = palette.infoSoftContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "试听曲目不支持自定义保存歌词；请先加入曲库后再搜词换词或粘贴自定义歌词。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.onInfoSoft,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Button(
                        onClick = onImportTrack,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("加入曲库以自定义歌词")
                    }
                    OutlinedButton(
                        onClick = onDeleteAndRefresh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("重新匹配试听歌词")
                    }
                } else {
                    BiliWaveSegmentedControl(
                        options = listOf("搜词换词", "粘贴歌词"),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                    )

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
                                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                modifier = Modifier.weight(1f),
                            )
                            FilledTonalButton(
                                onClick = { onSearch(searchQuery) },
                                enabled = !isSearching,
                                modifier = Modifier.heightIn(min = 48.dp),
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
                                text = if (isSearching) {
                                    "正在检索多源歌词…"
                                } else {
                                    "输入歌名或歌手点击搜索，从网易云/LRCLIB/B站字幕选择匹配歌词"
                                },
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
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                        color = palette.surfaceSubtle,
                                        onClick = { onSelectCandidate(cand) },
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Text(
                                                text = cand.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = palette.textPrimary,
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
                                                color = palette.accentInfo,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (cand.preview.isNotBlank()) {
                                                Text(
                                                    text = cand.preview,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = palette.textSecondary,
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
                            shape = RoundedCornerShape(BiliWaveRadius.Sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { onSaveCustom(customLrc) },
                            enabled = customLrc.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = BiliWaveSpacing.MinTouchTarget),
                        ) {
                            Text("保存自定义歌词")
                        }
                    }

                    OutlinedButton(
                        onClick = onDeleteAndRefresh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("删除缓存歌词并重新匹配")
                    }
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
    val palette = BiliWaveTheme.colors
    var startInput by rememberSaveable(track.id) { mutableStateOf(formatTrimSec(track.trimStart)) }
    var endInput by rememberSaveable(track.id) { mutableStateOf(formatTrimSec(track.trimEnd)) }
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

    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("掐头去尾") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "起点（秒）",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
                OutlinedTextField(
                    value = startInput,
                    onValueChange = { startInput = it },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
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
                    color = palette.textSecondary,
                )
                OutlinedTextField(
                    value = endInput,
                    onValueChange = { endInput = it },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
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
                    style = BiliWaveTextStyles.numericLabel,
                    color = if (valid) palette.textSecondary else palette.accentError,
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
                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 4.dp),
                modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 40.dp),
            ) {
                Text(
                    text = if (delta > 0) "+${delta}s" else "${delta}s",
                    style = BiliWaveTextStyles.numericLabel,
                    maxLines = 1,
                )
            }
        }
        TextButton(
            onClick = onMarkCurrent,
            enabled = canMarkCurrent,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 40.dp),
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
    String.format(Locale.US, "%.1f", value.coerceAtLeast(0.0))

/**
 * Real album / video cover artwork with smooth crossfade, memory/disk caching via global
 * anti-hotlink Coil [coil.ImageLoader], and graceful gradient + music-note fallback.
 */
@Composable
fun ArtworkThumb(
    sizeDp: Int,
    modifier: Modifier = Modifier,
    coverUrl: String? = null,
    cornerRadiusDp: Int = 12,
    contentDescription: String? = null,
) {
    val context = LocalContext.current
    val palette = BiliWaveTheme.colors
    val normalizedUrl = remember(coverUrl) { BiliImageHeaders.normalizeImageUrl(coverUrl) }
    var imageLoaded by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(cornerRadiusDp.dp))
            .background(
                Brush.linearGradient(
                    listOf(palette.brandPrimaryFill, palette.accentViolet, palette.accentInfo),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageLoaded) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size((sizeDp * 0.46f).dp),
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
 * Circular user avatar for logged-in Bilibili accounts in Settings.
 */
@Composable
fun UserAvatar(
    faceUrl: String?,
    displayName: String,
    sizeDp: Int = 48,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = BiliWaveTheme.colors
    val normalizedUrl = remember(faceUrl) { BiliImageHeaders.normalizeImageUrl(faceUrl) }
    var imageLoaded by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(listOf(palette.brandPrimaryFill, palette.accentInfo)),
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
 * Compact lyric offset control chip with 44dp minimum touch target (`AU-20`) and `tnum` font (`AU-19`).
 */
@Composable
private fun OffsetChip(label: String, onClick: () -> Unit) {
    val palette = BiliWaveTheme.colors
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = BiliWaveSpacing.MinTouchTarget)
            .clip(RoundedCornerShape(BiliWaveRadius.Xs))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(BiliWaveRadius.Xs),
            color = palette.infoSoftContainer,
        ) {
            Text(
                text = label,
                style = BiliWaveTextStyles.numericLabelSmall,
                color = palette.onInfoSoft,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            )
        }
    }
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60
    val sec = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", min, sec)
}

private fun formatSec(sec: Double): String = formatMs((sec * 1000.0).toLong())
