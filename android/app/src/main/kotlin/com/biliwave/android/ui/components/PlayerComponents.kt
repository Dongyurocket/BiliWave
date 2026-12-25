package com.biliwave.android.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MyLocation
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
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.LyricSearchResult
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.core.lyricsTitle
import com.biliwave.android.core.playbackPartSuffix
import com.biliwave.android.core.playbackTitle
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.playback.PlaybackQueue
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.playback.SleepTimerOption
import com.biliwave.android.playback.SleepTimerState
import com.biliwave.android.ui.BiliWaveViewModel
import com.biliwave.android.ui.isValidTrimRange
import com.biliwave.android.ui.theme.ArtworkAmbientExtractor
import com.biliwave.android.ui.theme.BiliWaveMotion
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.LocalReducedMotion
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

fun playModeIcon(mode: PlayMode): ImageVector = when (mode) {
    PlayMode.LIST_LOOP -> Icons.Rounded.Repeat
    PlayMode.SHUFFLE -> Icons.Rounded.Shuffle
    PlayMode.REPEAT_ONE -> Icons.Rounded.RepeatOne
    PlayMode.ORDER_ONCE -> Icons.AutoMirrored.Rounded.TrendingFlat
}

/**
 * Three-tier vertical scrubbing precision speed levels (`BiliWave 3.0` §4.2).
 */
enum class ScrubSpeedTier(
    val multiplier: Float,
    val labelZh: String,
) {
    FULL(1.0f, "原速拖动"),
    HALF(0.5f, "0.5x 慢速微调"),
    FINE(0.25f, "0.25x 精细微调"),
}

/**
 * Pure JVM-testable scrubbing tier & incremental seek calculation policy.
 */
object ScrubbingPolicy {
    const val HALF_SPEED_THRESHOLD_DP: Float = 48f
    const val FINE_SPEED_THRESHOLD_DP: Float = 104f

    fun resolveTier(verticalOffsetDp: Float): ScrubSpeedTier {
        val absDy = abs(verticalOffsetDp)
        return when {
            absDy > FINE_SPEED_THRESHOLD_DP -> ScrubSpeedTier.FINE
            absDy > HALF_SPEED_THRESHOLD_DP -> ScrubSpeedTier.HALF
            else -> ScrubSpeedTier.FULL
        }
    }

    fun applyIncrementalDelta(
        currentMs: Long,
        deltaFraction: Float,
        minMs: Long,
        maxMs: Long,
        tier: ScrubSpeedTier,
    ): Long {
        val safeMin = minMs.coerceAtLeast(0L)
        val safeMax = maxMs.coerceAtLeast(safeMin + 1L)
        val span = (safeMax - safeMin).toDouble()
        val deltaMs = (deltaFraction.toDouble() * span * tier.multiplier.toDouble()).roundToLong()
        return (currentMs + deltaMs).coerceIn(safeMin, safeMax)
    }
}

/**
 * Pure JVM-testable GPU depth style for the borderless centered lyric stage (`BiliWave 3.0` §4.2).
 */
@Immutable
data class LyricDepthStyle(
    val scale: Float,
    val alpha: Float,
    val blurDp: Float,
)

object LyricVisualPolicy {
    fun styleForDistance(
        distance: Int,
        isManualScrolling: Boolean,
        reducedMotion: Boolean,
    ): LyricDepthStyle {
        val d = abs(distance)
        if (isManualScrolling) {
            return LyricDepthStyle(
                scale = if (d == 0 || reducedMotion) 1.0f else 0.94f,
                alpha = if (d == 0) 1.0f else 0.72f,
                blurDp = 0f,
            )
        }
        val scale = if (reducedMotion) {
            1.0f
        } else {
            when (d) {
                0 -> 1.0f
                1 -> 0.92f
                2 -> 0.88f
                else -> 0.86f
            }
        }
        val alpha = when (d) {
            0 -> 1.0f
            1 -> 0.52f
            2 -> 0.34f
            else -> 0.22f
        }
        val blurDp = if (reducedMotion) {
            0f
        } else {
            when (d) {
                0 -> 0f
                1 -> 0.5f
                2 -> 1.1f
                else -> 1.8f
            }
        }
        return LyricDepthStyle(scale = scale, alpha = alpha, blurDp = blurDp)
    }
}

/**
 * Explicit lyric stage display states distinguishing loading, synced, plain text, instrumental,
 * empty, and load error (`BiliWave 3.0` §4.2).
 */
enum class LyricStageState {
    LOADING,
    SYNCED,
    PLAIN_TEXT,
    INSTRUMENTAL,
    EMPTY,
    ERROR,
}

internal fun resolveLyricStageState(
    lyrics: List<LyricLineItem>,
    lyricSource: String,
    isLoadingWindow: Boolean,
    isError: Boolean = false,
): LyricStageState {
    val src = lyricSource.trim().lowercase(Locale.US)
    if (isError || src == "error") return LyricStageState.ERROR
    if (lyrics.isEmpty()) {
        return when {
            src == "loading" -> LyricStageState.LOADING
            src.isEmpty() && isLoadingWindow -> LyricStageState.LOADING
            else -> LyricStageState.EMPTY
        }
    }
    val instrumentalMarker = lyrics.size <= 2 && lyrics.any { line ->
        val text = line.text.trim()
        text.contains("纯音乐") ||
            text.contains("请欣赏") ||
            text.contains("无歌词") ||
            text.equals("instrumental", ignoreCase = true)
    }
    if (instrumentalMarker) return LyricStageState.INSTRUMENTAL
    val allZeroTime = lyrics.size > 1 && lyrics.all { it.timeSec <= 0.0 }
    if (allZeroTime) return LyricStageState.PLAIN_TEXT
    return LyricStageState.SYNCED
}

internal fun formatLyricSourceLabel(lyricSource: String, hasTranslation: Boolean): String? {
    val normalized = lyricSource.trim().lowercase(Locale.US)
    val base = when {
        normalized.isEmpty() || normalized == "none" || normalized == "loading" || normalized == "error" -> return null
        normalized.contains("netease") -> "网易云"
        normalized.contains("lrclib") -> "LRCLIB"
        normalized.contains("subtitle") || normalized.contains("bilibili") || normalized.contains("bili") -> "B站字幕"
        normalized.contains("custom") -> "自定义"
        normalized.contains("cache") -> "已缓存"
        else -> lyricSource.trim()
    }
    return if (hasTranslation) "$base · 双语" else base
}

/**
 * Anchors for continuous full-player expansion driven by [PlayerOverlayHost].
 */
enum class PlayerSheetAnchor {
    COLLAPSED,
    EXPANDED,
}

/**
 * Pure JVM-testable continuous expansion parallax and opacity curves (`BiliWave 3.0` §4.1).
 */
object PlayerOverlayPolicy {
    fun expansionFraction(offsetPx: Float, collapsedOffsetPx: Float): Float {
        if (collapsedOffsetPx <= 0f || offsetPx.isNaN()) return 0f
        return (1f - (offsetPx / collapsedOffsetPx)).coerceIn(0f, 1f)
    }

    fun backgroundScale(expansion: Float, reducedMotion: Boolean): Float =
        if (reducedMotion) 1f else lerpFloat(1f, 0.95f, expansion.coerceIn(0f, 1f))

    fun backgroundCornerDp(expansion: Float, reducedMotion: Boolean): Float =
        if (reducedMotion) 0f else lerpFloat(0f, 20f, expansion.coerceIn(0f, 1f))

    fun scrimAlpha(expansion: Float): Float =
        lerpFloat(0f, 0.42f, expansion.coerceIn(0f, 1f))

    fun miniPlayerFadeAlpha(expansion: Float): Float =
        (1f - expansion.coerceIn(0f, 1f) * 4f).coerceIn(0f, 1f)

    fun fullPlayerContentAlpha(expansion: Float): Float =
        ((expansion.coerceIn(0f, 1f) - 0.25f) / 0.75f).coerceIn(0f, 1f)
}

/**
 * Pure JVM-testable slot-crossing math for queue drag-to-reorder.
 */
object QueueReorderPolicy {
    fun computeTargetIndex(
        currentIndex: Int,
        dragOffsetPx: Float,
        itemStepPx: Float,
        itemCount: Int,
    ): Int {
        if (itemCount <= 1 || itemStepPx <= 0f || currentIndex !in 0 until itemCount) {
            return currentIndex
        }
        return when {
            dragOffsetPx > itemStepPx * 0.5f && currentIndex < itemCount - 1 -> currentIndex + 1
            dragOffsetPx < -itemStepPx * 0.5f && currentIndex > 0 -> currentIndex - 1
            else -> currentIndex
        }
    }
}

/**
 * Continuous gesture-driven host bridging MiniPlayer and FullNowPlayingSheet via ONE single
 * [AnchoredDraggableState] (`BiliWave 3.0` §4.1, `BW-039` D-07, `BW-050` 120Hz zero-recomposition):
 * - All per-frame `draggableState.offset` & `predictiveBackProgress` reads stay inside
 *   `graphicsLayer {}` / `drawBehind {}` phases (0 Composition recompositions during drag/fling).
 * - Owns the sole [PredictiveBackHandler] for collapsing the player overlay.
 * - Exposes a shared [NestedScrollConnection] for the Lyrics list top-edge pull-down handoff.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerOverlayHost(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    hasTrack: Boolean,
    backgroundContent: @Composable () -> Unit,
    miniPlayerContent: @Composable (modifier: Modifier) -> Unit,
    fullPlayerContent: @Composable (nestedScrollConnection: NestedScrollConnection, onCollapse: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val decaySpec = rememberSplineBasedDecay<Float>()
    val snapSpec = remember(reducedMotion) {
        if (reducedMotion) {
            BiliWaveMotion.spatialExpressiveSpec<Float>(reducedMotion = true)
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = BiliWaveMotion.SPATIAL_EXPRESSIVE_STIFFNESS,
            )
        }
    }

    val draggableState = remember(snapSpec, decaySpec) {
        AnchoredDraggableState(
            initialValue = if (expanded && hasTrack) PlayerSheetAnchor.EXPANDED else PlayerSheetAnchor.COLLAPSED,
            positionalThreshold = { totalDistance -> totalDistance * 0.30f },
            velocityThreshold = { with(density) { 420.dp.toPx() } },
            snapAnimationSpec = snapSpec,
            decayAnimationSpec = decaySpec,
        )
    }

    var containerHeightPx by remember { mutableFloatStateOf(0f) }
    var predictiveBackProgress by remember { mutableFloatStateOf(0f) }
    val latestExpanded by rememberUpdatedState(expanded)
    val latestHasTrack by rememberUpdatedState(hasTrack)
    val latestOnExpandedChange by rememberUpdatedState(onExpandedChange)

    LaunchedEffect(containerHeightPx) {
        if (containerHeightPx > 0f) {
            val targetAnchor = if (latestExpanded && latestHasTrack) {
                PlayerSheetAnchor.EXPANDED
            } else {
                PlayerSheetAnchor.COLLAPSED
            }
            draggableState.updateAnchors(
                newAnchors = DraggableAnchors {
                    PlayerSheetAnchor.COLLAPSED at containerHeightPx
                    PlayerSheetAnchor.EXPANDED at 0f
                },
                newTarget = targetAnchor,
            )
        }
    }

    LaunchedEffect(expanded, hasTrack, containerHeightPx) {
        if (containerHeightPx <= 0f) return@LaunchedEffect
        val target = if (expanded && hasTrack) PlayerSheetAnchor.EXPANDED else PlayerSheetAnchor.COLLAPSED
        if (draggableState.targetValue != target || draggableState.currentValue != target) {
            draggableState.animateTo(target)
        }
        if (!expanded) {
            predictiveBackProgress = 0f
        }
    }

    LaunchedEffect(draggableState) {
        snapshotFlow { draggableState.settledValue }
            .distinctUntilChanged()
            .collect { settled ->
                val isExp = settled == PlayerSheetAnchor.EXPANDED
                if (isExp != latestExpanded) {
                    latestOnExpandedChange(isExp)
                }
            }
    }

    fun readEffectiveExpansion(): Float {
        val h = containerHeightPx
        val offset = draggableState.offset
        val raw = if (h > 0f && !offset.isNaN()) {
            PlayerOverlayPolicy.expansionFraction(offset, h)
        } else if (latestExpanded && latestHasTrack) {
            1f
        } else {
            0f
        }
        return (raw * (1f - predictiveBackProgress * 0.35f)).coerceIn(0f, 1f)
    }

    // Discrete visibility gates flip at most twice per gesture -> 0 per-frame recompositions.
    val showScrim by remember(draggableState) {
        derivedStateOf {
            latestHasTrack && (latestExpanded || PlayerOverlayPolicy.scrimAlpha(readEffectiveExpansion()) > 0.005f)
        }
    }
    val showFullPlayer by remember(draggableState) {
        derivedStateOf {
            latestHasTrack && (latestExpanded || readEffectiveExpansion() > 0.002f)
        }
    }
    // True only once the sheet has fully settled at EXPANDED. The mini slot may stop accepting
    // pointer input / accessibility actions then, but must stay mounted for the whole drag &
    // settle lifecycle (see the mini slot below).
    val miniSlotSettledExpanded by remember(draggableState) {
        derivedStateOf {
            draggableState.settledValue == PlayerSheetAnchor.EXPANDED &&
                draggableState.currentValue == PlayerSheetAnchor.EXPANDED &&
                !draggableState.isAnimationRunning
        }
    }

    // Shared NestedScrollConnection so pulling down from the top of Lyrics drives draggableState.
    val sheetNestedScrollConnection = remember(draggableState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y < 0f) {
                    val current = draggableState.offset
                    if (!current.isNaN() && current > 0f) {
                        val consumed = draggableState.dispatchRawDelta(available.y)
                        return Offset(0f, consumed)
                    }
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && containerHeightPx > 0f) {
                    val consumedY = draggableState.dispatchRawDelta(available.y)
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val current = draggableState.offset
                if (!current.isNaN() && current > 0f) {
                    draggableState.settle(available.y)
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val current = draggableState.offset
                if (!current.isNaN() && current > 0f) {
                    draggableState.settle(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    if (hasTrack && expanded) {
        PredictiveBackHandler(enabled = true) { progress ->
            try {
                progress.collect { backEvent ->
                    predictiveBackProgress = backEvent.progress.coerceIn(0f, 1f)
                }
                latestOnExpandedChange(false)
            } catch (cancel: CancellationException) {
                predictiveBackProgress = 0f
                throw cancel
            }
        }
    }

    val collapseSheet: () -> Unit = remember(draggableState) {
        {
            scope.launch {
                if (containerHeightPx > 0f) {
                    draggableState.animateTo(PlayerSheetAnchor.COLLAPSED)
                }
                predictiveBackProgress = 0f
                latestOnExpandedChange(false)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerHeightPx = it.height.toFloat() },
    ) {
        // Underlying app surface with GPU-only scale & corner parallax (Layer phase only).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val exp = readEffectiveExpansion()
                    val bgScale = PlayerOverlayPolicy.backgroundScale(exp, reducedMotion)
                    val bgCornerPx = PlayerOverlayPolicy.backgroundCornerDp(exp, reducedMotion).dp.toPx()
                    scaleX = bgScale
                    scaleY = bgScale
                    if (bgCornerPx > 0.5f) {
                        shape = RoundedCornerShape(bgCornerPx)
                        clip = true
                    } else {
                        clip = false
                    }
                },
        ) {
            backgroundContent()
        }

        // Scrim veil over background during continuous transition (Draw phase only).
        if (showScrim) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val alpha = PlayerOverlayPolicy.scrimAlpha(readEffectiveExpansion())
                        if (alpha > 0.005f) {
                            drawRect(Color.Black.copy(alpha = alpha))
                        }
                    },
            )
        }

        // MiniPlayer slot wired to the shared vertical AnchoredDraggableState.
        // IMPORTANT: keep this composable mounted for the whole drag & settle lifecycle.
        // Gating it on the fade alpha used to unmount the .anchoredDraggable node at ~25%
        // expansion, which cancelled the pointer gesture and AnchoredDraggableState.settle()
        // mid-flight and left `expanded` stuck at false.
        if (hasTrack) {
            val dragMod = Modifier
                .anchoredDraggable(
                    state = draggableState,
                    orientation = Orientation.Vertical,
                    enabled = containerHeightPx > 0f && !miniSlotSettledExpanded,
                )
                .graphicsLayer {
                    alpha = PlayerOverlayPolicy.miniPlayerFadeAlpha(readEffectiveExpansion())
                }
            Box(modifier = if (miniSlotSettledExpanded) Modifier.clearAndSetSemantics {} else Modifier) {
                miniPlayerContent(dragMod)
            }
        }

        // Fullscreen player overlay translating continuously from bottom to top (single state machine).
        if (showFullPlayer) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .anchoredDraggable(
                        state = draggableState,
                        orientation = Orientation.Vertical,
                        enabled = containerHeightPx > 0f,
                    )
                    .graphicsLayer {
                        val rawOffset = draggableState.offset
                        val baseOffsetY = when {
                            !rawOffset.isNaN() -> rawOffset.coerceAtLeast(0f)
                            latestExpanded -> 0f
                            else -> containerHeightPx
                        }
                        val backProgress = predictiveBackProgress
                        val backShiftPx = (backProgress * 72f).dp.toPx()
                        val backScale = if (reducedMotion) 1f else lerpFloat(1f, 0.94f, backProgress)
                        val backCornerPx = (backProgress * 24f).dp.toPx()
                        translationY = baseOffsetY + backShiftPx
                        scaleX = backScale
                        scaleY = backScale
                        if (backCornerPx > 0.5f) {
                            shape = RoundedCornerShape(backCornerPx)
                            clip = true
                        } else {
                            clip = false
                        }
                    },
            ) {
                fullPlayerContent(sheetNestedScrollConnection, collapseSheet)
            }
        }
    }
}

@Composable
private fun TransportAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    showActiveDot: Boolean = false,
    activeDotColor: Color = BiliWaveTheme.colors.brandPrimary,
) {
    Column(
        modifier = Modifier
            .widthIn(min = 64.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
            if (showActiveDot) {
                Box(
                    modifier = Modifier
                        .offset(x = 3.dp, y = (-1).dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(activeDotColor),
                )
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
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
 * Horizontal track-swipe + tap gesture modifier (`BW-039` D-07):
 * - Strictly handles horizontal track skipping (`SwipeMath.playerHorizontal`) and clean taps.
 * - Yields all vertical motion unconsumed to parent [PlayerOverlayHost] `anchoredDraggable`.
 */
@Composable
private fun Modifier.playerSwipe(
    trackId: String,
    onTap: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    isMiniPlayer: Boolean = false,
): Modifier {
    val tap by rememberUpdatedState(onTap)
    val next by rememberUpdatedState(onSkipNext)
    val previous by rememberUpdatedState(onSkipPrevious)
    val haptics = rememberBiliWaveHaptics()
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    var rebound by remember { mutableStateOf<Job?>(null) }
    var dragX by remember { mutableFloatStateOf(0f) }

    // Keep the pointer origin stationary while translating the artwork beneath it.
    return pointerInput(trackId, isMiniPlayer, reducedMotion) {
        val threshold = if (isMiniPlayer) SwipeMath.miniThreshold.toPx() else SwipeMath.coverThreshold.toPx()
        val limit = if (isMiniPlayer) threshold * 1.18f else SwipeMath.coverLimit.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val slop = viewConfiguration.touchSlop
            var horizontal: Boolean? = null
            var crossedThreshold = false
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val delta = change.position - down.position
                    if (horizontal == null && maxOf(abs(delta.x), abs(delta.y)) > slop) {
                        horizontal = SwipeMath.playerHorizontal(delta.x, delta.y)
                        // Yield vertical gestures unconsumed so PlayerOverlayHost anchoredDraggable owns them.
                        if (horizontal != true) break
                        rebound?.cancel()
                    }
                    if (horizontal == true) {
                        val resisted = SwipeMath.resistedOffset(delta.x, threshold).coerceIn(-limit, limit)
                        dragX = resisted
                        val nowCrossed = SwipeMath.reached(delta.x, threshold)
                        if (nowCrossed && !crossedThreshold) {
                            haptics.thresholdActivate()
                            crossedThreshold = true
                        } else if (!nowCrossed && crossedThreshold) {
                            haptics.thresholdDeactivate()
                            crossedThreshold = false
                        }
                        change.consume()
                    }
                    if (!change.pressed) {
                        when {
                            horizontal == null && maxOf(abs(delta.x), abs(delta.y)) <= slop -> {
                                change.consume()
                                tap()
                            }
                            horizontal == true && SwipeMath.reached(dragX, threshold) -> {
                                haptics.crispClick()
                                if (dragX < 0f) next() else previous()
                            }
                        }
                        break
                    }
                }
            } finally {
                if (horizontal == true) {
                    val startX = dragX
                    rebound = scope.launch {
                        Animatable(startX).animateTo(
                            targetValue = 0f,
                            animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
                        ) { dragX = value }
                    }
                }
            }
        }
    }.graphicsLayer { translationX = dragX }
}

/**
 * Compact floating capsule MiniPlayer (`56.dp` height, `Radius.Md = 16.dp`, zero corner dot bleed).
 */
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
    onRetry: (() -> Unit)? = null,
) {
    val track = playback.currentTrack ?: return
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()
    val containerShape = RoundedCornerShape(BiliWaveRadius.Md)
    val thumbSizeDp = 40
    val thumbSizePx = with(LocalDensity.current) { thumbSizeDp.dp.roundToPx().coerceAtLeast(1) }
    val thumbCacheKey = remember(track.cover, thumbSizePx) {
        BiliImageHeaders.normalizeImageUrl(track.cover, thumbSizePx, thumbSizePx)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = containerShape,
        color = palette.surfaceElevated.copy(alpha = 1f),
        contentColor = palette.textPrimary,
        tonalElevation = 0.dp,
        border = BorderStroke(0.75.dp, palette.borderHairline),
        shadowElevation = if (palette.isDark) 2.dp else 4.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(containerShape),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .padding(end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clipToBounds()
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            onClick(label = "展开播放页") {
                                onExpand()
                                true
                            }
                        }
                        .playerSwipe(
                            trackId = track.id,
                            onTap = onExpand,
                            onSkipNext = onSkipNext,
                            onSkipPrevious = onSkipPrevious,
                            isMiniPlayer = true,
                        )
                        .padding(start = 8.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkThumb(
                        coverUrl = track.cover,
                        sizeDp = thumbSizeDp,
                        cornerRadiusDp = 8,
                        contentDescription = track.playbackTitle,
                        memoryCacheKey = thumbCacheKey,
                        modifier = Modifier.border(
                            0.5.dp,
                            palette.borderHairline,
                            RoundedCornerShape(BiliWaveRadius.Xs),
                        ),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        CompactTrackTitle(
                            title = track.playbackTitle,
                            suffix = track.playbackPartSuffix,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = if (playback.isErrorNotice) {
                                playback.statusNotice ?: "播放失败"
                            } else if (playback.qualityLabel.isNotBlank()) {
                                "${track.artist} · ${playback.qualityLabel}"
                            } else {
                                track.artist
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (playback.isErrorNotice) palette.accentError else palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = {
                        haptics.crispClick()
                        if (playback.isErrorNotice) (onRetry ?: onTogglePlayPause)() else onTogglePlayPause()
                    },
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    if (playback.isErrorNotice) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "重试",
                            tint = palette.accentError,
                            modifier = Modifier.size(21.dp),
                        )
                    } else if (playback.isBuffering) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = palette.brandPrimary,
                            modifier = Modifier.size(19.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playback.isPlaying) "暂停" else "播放",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                }
                IconButton(
                    onClick = {
                        haptics.crispClick()
                        onSkipNext()
                    },
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(
                    onClick = {
                        haptics.crispClick()
                        onOpenQueue()
                    },
                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
            // Canvas-drawn 2dp progress strip inset safely within the 16dp rounded capsule:
            // eliminates Material 3 LinearProgressIndicator's trailing stop-indicator red dot!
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
    val playedFraction = ((progress.currentPositionMs - minMs).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)
    val bufferedFraction = ((progress.bufferedPositionMs - minMs).toFloat() / spanMs.toFloat()).coerceIn(playedFraction, 1f)
    val trackColor = palette.sliderInactiveTrack
    val bufferedColor = palette.textMuted.copy(alpha = 0.28f)
    val activeColor = palette.brandPrimary

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .height(2.dp),
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = radius,
        )
        if (bufferedFraction > playedFraction) {
            drawRoundRect(
                color = bufferedColor,
                topLeft = Offset.Zero,
                size = Size(size.width * bufferedFraction, size.height),
                cornerRadius = radius,
            )
        }
        if (playedFraction > 0f) {
            drawRoundRect(
                color = activeColor,
                topLeft = Offset.Zero,
                size = Size((size.width * playedFraction).coerceAtLeast(size.height), size.height),
                cornerRadius = radius,
            )
        }
    }
}

internal fun shouldDismissPlayer(offset: Float, threshold: Float, velocityY: Float): Boolean =
    offset > threshold || velocityY > 900f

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
    onClearLyricSearchResults: () -> Unit = {},
    sheetNestedScrollConnection: NestedScrollConnection? = null,
) {
    val track = playback.currentTrack ?: return
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val canMutateLyrics = BiliWaveViewModel.canMutateLyricsForTrack(track)

    // Dynamic ambient extraction keyed by track.cover / track.id (LRU-32 cached).
    val ambientCacheKey = remember(track.id, track.cover) {
        BiliImageHeaders.normalizeImageUrl(track.cover) ?: track.id
    }
    var ambientPair by remember {
        mutableStateOf(
            ArtworkAmbientExtractor.getCached(ambientCacheKey) ?: ArtworkAmbientExtractor.NeutralPair,
        )
    }
    LaunchedEffect(ambientCacheKey, track.cover) {
        val cached = ArtworkAmbientExtractor.getCached(ambientCacheKey)
        if (cached != null) {
            ambientPair = cached
        } else if (track.cover.isBlank()) {
            ambientPair = ArtworkAmbientExtractor.NeutralPair
        }
    }
    val targetAmbient = ambientPair.forTheme(palette.isDark)
    val ambientTop by animateColorAsState(
        targetValue = targetAmbient.top,
        animationSpec = BiliWaveMotion.ambientColorSpec(reducedMotion),
        label = "ambientTop",
    )
    val ambientMid by animateColorAsState(
        targetValue = targetAmbient.middle,
        animationSpec = BiliWaveMotion.ambientColorSpec(reducedMotion),
        label = "ambientMid",
    )
    val ambientBottom by animateColorAsState(
        targetValue = targetAmbient.bottom,
        animationSpec = BiliWaveMotion.ambientColorSpec(reducedMotion),
        label = "ambientBottom",
    )
    val ambientGlow by animateColorAsState(
        targetValue = targetAmbient.glow,
        animationSpec = BiliWaveMotion.ambientColorSpec(reducedMotion),
        label = "ambientGlow",
    )

    // MiniPlayer thumbnail cache key so fullscreen artwork inherits cached bitmap with zero flash.
    val miniThumbPx = with(density) { 40.dp.roundToPx().coerceAtLeast(1) }
    val miniPlaceholderCacheKey = remember(track.cover, miniThumbPx) {
        BiliImageHeaders.normalizeImageUrl(track.cover, miniThumbPx, miniThumbPx)
    }

    // Cover-first (0) + Borderless Full-height Lyrics (1) dual-view player.
    var activeViewMode by rememberSaveable { mutableIntStateOf(0) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showOffsetBar by rememberSaveable { mutableStateOf(false) }
    var lyricsTarget by remember(track.id) { mutableStateOf<TrackItem?>(null) }
    var playlistTarget by remember { mutableStateOf<TrackItem?>(null) }
    var trimTarget by remember { mutableStateOf<TrackItem?>(null) }
    val clearResults by rememberUpdatedState(onClearLyricSearchResults)
    val latestTrackId by rememberUpdatedState(track.id)
    LaunchedEffect(track.id) { clearResults() }

    var lastStatusNotice by remember { mutableStateOf<String?>(null) }
    var lastStatusNoticeIsError by remember { mutableStateOf(false) }
    val activeStatusNotice = playback.statusNotice
    if (activeStatusNotice != null) {
        lastStatusNotice = activeStatusNotice
        lastStatusNoticeIsError = playback.isErrorNotice ||
            activeStatusNotice.contains("失败") ||
            activeStatusNotice.contains("错误")
    }

    // Favorite heart tactile bounce.
    var favoritePopToken by remember { mutableIntStateOf(0) }
    val heartScale = remember { Animatable(1f) }
    LaunchedEffect(favoritePopToken) {
        if (favoritePopToken > 0 && !reducedMotion) {
            heartScale.snapTo(0.82f)
            heartScale.animateTo(1f, BiliWaveMotion.tactileBounceSpec(reducedMotion = false))
        }
    }

    // Play/pause artwork breathing scale & shadow elevation.
    val coverBreathScale by animateFloatAsState(
        targetValue = if (reducedMotion || playback.isPlaying) 1.0f else 0.88f,
        animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
        label = "coverBreathScale",
    )
    val coverElevation by animateDpAsState(
        targetValue = if (playback.isPlaying) 18.dp else 6.dp,
        animationSpec = BiliWaveMotion.spatialSnappySpec(reducedMotion),
        label = "coverElevation",
    )

    val lyricsPullDownConnection = sheetNestedScrollConnection
        ?: remember { object : NestedScrollConnection {} }

    // BW-039: inner back handling only (lyrics dialog -> lyrics tab -> cover).
    // Player collapse & predictive back belong exclusively to PlayerOverlayHost's single state machine.
    BackHandler(enabled = lyricsTarget != null || activeViewMode == 1) {
        when {
            lyricsTarget != null -> lyricsTarget = null
            activeViewMode == 1 -> activeViewMode = 0
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { isTraversalGroup = true }
            .background(Brush.verticalGradient(listOf(ambientTop, ambientMid, ambientBottom)))
            // Block clicks & modal interaction from leaking to the underlying Scaffold.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: collapse + compact unified SegmentedControl (封面 | 歌词) + queue origin + favorite
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(
                    onClick = {
                        haptics.crispClick()
                        onDismiss()
                    },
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
                        .padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    BiliWaveSegmentedControl(
                        options = listOf("封面", "歌词"),
                        selectedIndex = activeViewMode,
                        onSelect = { activeViewMode = it },
                        compact = true,
                        modifier = Modifier.width(148.dp),
                    )

                    if (playback.queue.source.isSpecified) {
                        Text(
                            text = playback.queue.source.displayOrigin(),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                .clickable(role = Role.Button) {
                                    haptics.crispClick()
                                    onOpenQueue()
                                }
                                .padding(horizontal = 8.dp, vertical = 1.dp),
                        )
                    }
                }

                IconButton(
                    onClick = {
                        haptics.toggle(!track.favorite)
                        favoritePopToken++
                        onToggleFavorite(track)
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (track.favorite) "取消收藏" else "收藏",
                        tint = if (track.favorite) palette.brandPrimary else palette.textSecondary,
                        modifier = Modifier.graphicsLayer {
                            scaleX = heartScale.value
                            scaleY = heartScale.value
                        },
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
                            onClick = {
                                haptics.crispClick()
                                onRetry()
                            },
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

            // Main stage: Cover-first view (0) vs Borderless Centered Lyrics view (1)
            AnimatedContent(
                targetState = activeViewMode,
                transitionSpec = {
                    fadeIn(BiliWaveMotion.effectQuickSpec(reducedMotion)) togetherWith
                        fadeOut(BiliWaveMotion.effectQuickSpec(reducedMotion))
                },
                label = "now_playing_view_mode",
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { mode ->
                if (mode == 0) {
                    // --- Cover-first Stage ---
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            contentAlignment = Alignment.Center,
                        ) {
                            val coverDp = minOf(maxWidth - 28.dp, 280.dp).coerceIn(196.dp, 284.dp)
                            val coverShape = RoundedCornerShape(BiliWaveRadius.Lg)
                            Box(
                                modifier = Modifier.size(coverDp + 28.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                // Dynamic artwork ambient radial glow behind cover
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.radialGradient(
                                                colors = listOf(
                                                    ambientGlow.copy(alpha = if (palette.isDark) 0.55f else 0.48f),
                                                    Color.Transparent,
                                                ),
                                            ),
                                            shape = CircleShape,
                                        ),
                                )
                                Box(
                                    modifier = Modifier
                                        .graphicsLayer {
                                            scaleX = coverBreathScale
                                            scaleY = coverBreathScale
                                        }
                                        .shadow(
                                            elevation = coverElevation,
                                            shape = coverShape,
                                            ambientColor = ambientGlow,
                                            spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.62f else 0.24f),
                                            clip = false,
                                        ),
                                ) {
                                    ArtworkThumb(
                                        modifier = Modifier
                                            .playerSwipe(
                                                trackId = track.id,
                                                onTap = {
                                                    haptics.microTick()
                                                    activeViewMode = 1
                                                },
                                                onSkipNext = onSkipNext,
                                                onSkipPrevious = onSkipPrevious,
                                            )
                                            .border(0.75.dp, palette.borderHairline, coverShape),
                                        coverUrl = track.cover,
                                        sizeDp = coverDp.value.roundToInt(),
                                        cornerRadiusDp = 24,
                                        contentDescription = track.playbackTitle,
                                        enableCrossfade = true,
                                        placeholderMemoryCacheKey = miniPlaceholderCacheKey,
                                        onBitmapLoaded = { bitmap ->
                                            val expectedTrackId = track.id
                                            val key = ambientCacheKey
                                            scope.launch {
                                                val extracted = ArtworkAmbientExtractor.extractFromBitmap(key, bitmap)
                                                if (latestTrackId == expectedTrackId) {
                                                    ambientPair = extracted
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        // Song identity block
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = track.playbackTitle,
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
                                        color = palette.surfaceRecessed.copy(alpha = 0.82f),
                                        border = BorderStroke(0.5.dp, palette.borderHairline),
                                    ) {
                                        Text(
                                            text = playback.qualityLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.textSecondary,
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
                                CompactActionPill(
                                    label = "加入曲库",
                                    leadingIcon = Icons.Rounded.Add,
                                    containerColor = palette.brandSoftContainer,
                                    contentColor = palette.onBrandSoft,
                                    borderColor = palette.brandPrimary.copy(alpha = 0.25f),
                                    onClick = {
                                        haptics.crispClick()
                                        onImportCurrentTrack(track)
                                    },
                                )
                            }
                        }

                        // Frameless transparent 2-line live lyric teaser
                        LiveLyricTeaser(
                            lyrics = playback.lyrics,
                            progressStateFlow = progressStateFlow,
                            onTapToOpenLyrics = {
                                haptics.microTick()
                                activeViewMode = 1
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                        )
                    }
                } else {
                    // --- Borderless Full-height Lyrics Stage ---
                    val sourceLabel = remember(playback.lyricSource, playback.lyrics) {
                        formatLyricSourceLabel(
                            lyricSource = playback.lyricSource,
                            hasTranslation = playback.lyrics.any { it.trans.isNotBlank() },
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 4.dp),
                    ) {
                        // Compact 52dp header (tap returns to Cover view)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                                .clickable(role = Role.Button) {
                                    haptics.microTick()
                                    activeViewMode = 0
                                }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ArtworkThumb(
                                coverUrl = track.cover,
                                sizeDp = 42,
                                cornerRadiusDp = 10,
                                contentDescription = track.playbackTitle,
                                placeholderMemoryCacheKey = miniPlaceholderCacheKey,
                                onBitmapLoaded = { bitmap ->
                                    val expectedTrackId = track.id
                                    val key = ambientCacheKey
                                    scope.launch {
                                        val extracted = ArtworkAmbientExtractor.extractFromBitmap(key, bitmap)
                                        if (latestTrackId == expectedTrackId) {
                                            ambientPair = extracted
                                        }
                                    }
                                },
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                CompactTrackTitle(
                                    title = track.playbackTitle,
                                    suffix = track.playbackPartSuffix,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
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
                                CompactActionPill(
                                    label = "加入曲库",
                                    leadingIcon = null,
                                    containerColor = palette.brandSoftContainer,
                                    contentColor = palette.onBrandSoft,
                                    borderColor = palette.brandPrimary.copy(alpha = 0.25f),
                                    pillHeightDp = 30,
                                    horizontalPaddingDp = 12,
                                    onClick = {
                                        haptics.crispClick()
                                        onImportCurrentTrack(track)
                                    },
                                )
                            }
                        }

                        // Subtle corner metadata row: source tag + hint + collapsible offset toggle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (sourceLabel != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                            .background(palette.surfaceRecessed.copy(alpha = 0.62f))
                                            .border(0.5.dp, palette.borderSubtle, RoundedCornerShape(BiliWaveRadius.Full))
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = sourceLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.textSecondary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                Text(
                                    text = "点击跳转",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textMuted.copy(alpha = 0.8f),
                                    maxLines = 1,
                                )
                            }

                            if (playback.lyrics.isNotEmpty()) {
                                val offsetActive = playback.lyricOffsetSec != 0.0
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (offsetActive && !showOffsetBar) {
                                        Text(
                                            text = String.format(Locale.US, "%+.1fs", playback.lyricOffsetSec),
                                            style = BiliWaveTextStyles.numericLabelSmall,
                                            color = palette.brandPrimary,
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            haptics.microTick()
                                            showOffsetBar = !showOffsetBar
                                        },
                                        modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Tune,
                                            contentDescription = "调整歌词偏移",
                                            tint = if (showOffsetBar || offsetActive) {
                                                palette.brandPrimary
                                            } else {
                                                palette.textSecondary
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = showOffsetBar && playback.lyrics.isNotEmpty(),
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "歌词时间微调",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textMuted,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                                OffsetChip("-0.5s") {
                                    haptics.microTick()
                                    onAdjustLyricOffset(-0.5)
                                }
                                OffsetChip(
                                    if (playback.lyricOffsetSec == 0.0) {
                                        "0.0s"
                                    } else {
                                        String.format(Locale.US, "%+.1fs", playback.lyricOffsetSec)
                                    },
                                ) {
                                    haptics.crispClick()
                                    onResetLyricOffset()
                                }
                                OffsetChip("+0.5s") {
                                    haptics.microTick()
                                    onAdjustLyricOffset(0.5)
                                }
                            }
                        }

                        // Borderless gradient-faded centered lyric stage
                        SynchronizedLyricsContent(
                            trackId = track.id,
                            lyrics = playback.lyrics,
                            lyricSource = playback.lyricSource,
                            lyricOffsetSec = playback.lyricOffsetSec,
                            progressStateFlow = progressStateFlow,
                            canMutateLyrics = canMutateLyrics,
                            onSeekTo = onSeekTo,
                            onOpenLyricsDialog = { lyricsTarget = track },
                            onRetryLyrics = onDeleteAndRefreshLyrics,
                            nestedScrollConnection = lyricsPullDownConnection,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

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
                                    haptics.microTick()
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
                    onClick = { lyricsTarget = track },
                    modifier = Modifier.weight(1f),
                )

                if (!track.isPreview) {
                    val trimActive = track.trimStart > 0.0 || track.trimEnd > 0.0
                    PlayerToolAction(
                        icon = Icons.Rounded.ContentCut,
                        label = "裁剪",
                        contentDescription = "掐头去尾",
                        tint = if (trimActive) palette.brandPrimary else palette.textSecondary,
                        onClick = { trimTarget = track },
                        modifier = Modifier.weight(1f),
                    )
                }

                PlayerToolAction(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    label = "歌单",
                    contentDescription = "加入歌单",
                    tint = palette.textSecondary,
                    onClick = { playlistTarget = track },
                    modifier = Modifier.weight(1f),
                )
            }

            // Custom slim 3-tier scrubbing seekbar & tabular time readouts
            PlaybackProgressSection(
                trackId = track.id,
                trackTrimStartSec = track.trimStart,
                trackTrimEndSec = track.trimEnd,
                trackFullDurationSec = track.duration,
                progressStateFlow = progressStateFlow,
                onSeekTo = onSeekTo,
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Transport controls: refined monochrome side controls + sole brandPrimary focal play circle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val modeEmphasized = playback.playMode == PlayMode.SHUFFLE || playback.playMode == PlayMode.REPEAT_ONE
                val playModeTint = if (modeEmphasized) palette.textPrimary else palette.textSecondary
                TransportAction(
                    icon = playModeIcon(playback.playMode),
                    label = playback.playMode.labelZh,
                    tint = playModeTint,
                    showActiveDot = modeEmphasized,
                    activeDotColor = palette.brandPrimary,
                    onClick = {
                        haptics.crispClick()
                        onCyclePlayMode()
                    },
                )
                IconButton(
                    onClick = {
                        haptics.crispClick()
                        onSkipPrevious()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "上一首",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Box(contentAlignment = Alignment.Center) {
                    BiliWavePlayCircleButton(
                        isPlaying = playback.isPlaying,
                        onClick = onTogglePlayPause,
                        size = 64.dp,
                        iconSize = 34.dp,
                    )
                    if (playback.isBuffering) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(palette.brandPrimaryFill)
                                .clickable(role = Role.Button) {
                                    haptics.crispClick()
                                    onTogglePlayPause()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = palette.onBrandPrimaryFill,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
                IconButton(
                    onClick = {
                        haptics.crispClick()
                        onSkipNext()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                TransportAction(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    label = "播放队列",
                    tint = palette.textSecondary,
                    onClick = {
                        haptics.crispClick()
                        onOpenQueue()
                    },
                )
            }
        }
    }

    lyricsTarget?.let { target ->
        // The legacy lyric callbacks target the current track. Drop the dialog on advance.
        DisposableEffect(target.id) { onDispose { clearResults() } }
        var requestedLyrics by remember(target.id) { mutableStateOf(false) }
        LyricsManagerDialog(
            track = target,
            canMutateLyrics = canMutateLyrics,
            lyricSearchResults = if (requestedLyrics && !isSearchingLyrics) lyricSearchResults else emptyList(),
            isSearching = isSearchingLyrics,
            onDismiss = { lyricsTarget = null },
            onSearch = { query ->
                requestedLyrics = true
                onSearchLyrics(query)
            },
            onSelectCandidate = { candidate ->
                onApplyLyricCandidate(candidate)
                lyricsTarget = null
            },
            onSaveCustom = { raw ->
                onSaveCustomLyrics(raw)
                lyricsTarget = null
            },
            onDeleteAndRefresh = {
                onDeleteAndRefreshLyrics()
                lyricsTarget = null
            },
            onImportTrack = {
                onImportCurrentTrack(target)
                lyricsTarget = null
            },
        )
    }

    playlistTarget?.let { target ->
        AddToPlaylistDialog(
            trackTitle = target.title,
            playlists = playlists,
            existingTrackId = target.id.takeIf { !target.isPreview },
            onDismiss = { playlistTarget = null },
            onSelectPlaylist = { playlist ->
                onAddToPlaylist(target, playlist)
                playlistTarget = null
            },
            onCreateAndAdd = { name ->
                onCreatePlaylistAndAdd(target, name)
                playlistTarget = null
            },
        )
    }

    trimTarget?.takeUnless { it.isPreview }?.let { target ->
        TrimEditorDialog(
            track = target,
            isCurrentTrack = target.id == track.id,
            progressStateFlow = progressStateFlow,
            onDismiss = { trimTarget = null },
            onSave = { trimStart, trimEnd ->
                trimTarget = null
                onUpdateTrackTrim(target, trimStart, trimEnd)
            },
        )
    }
}

/**
 * Decoupled compact action pill (`heightIn(min = 44.dp)` invisible touch target wrapping a slim
 * visible capsule — completely eliminates M3 `Surface(onClick)` vertical bloating).
 */
@Composable
private fun CompactActionPill(
    label: String,
    leadingIcon: ImageVector?,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    borderColor: Color? = null,
    pillHeightDp: Int = 34,
    horizontalPaddingDp: Int = 14,
) {
    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
    Box(
        modifier = modifier
            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
            .clip(pillShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(pillHeightDp.dp)
                .clip(pillShape)
                .background(containerColor)
                .then(
                    if (borderColor != null) {
                        Modifier.border(0.75.dp, borderColor, pillShape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = horizontalPaddingDp.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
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
 * Immutable line snapshot handed to [AnimatedContent] as its target state.
 *
 * The transition keeps the outgoing slot composed while it fades out. That slot must render the
 * line it captured when it was targeted — never re-index the current (possibly shrunken) lyrics
 * list or it can throw `IndexOutOfBoundsException` after a shorter custom LRC is saved.
 */
@Immutable
internal data class LyricTeaserLineSnapshot(
    val index: Int,
    val text: String,
    val secondaryText: String,
)

internal fun lyricTeaserLineSnapshot(
    lyrics: List<LyricLineItem>,
    activeIndex: Int,
): LyricTeaserLineSnapshot? {
    if (lyrics.isEmpty()) return null
    val index = activeIndex.coerceIn(0, lyrics.lastIndex)
    val line = lyrics.getOrNull(index) ?: return null
    return LyricTeaserLineSnapshot(
        index = index,
        text = line.text,
        secondaryText = line.trans.ifBlank { lyrics.getOrNull(index + 1)?.text.orEmpty() },
    )
}

/**
 * Frameless, transparent 2-line live synced lyric teaser shown on the Cover-first view.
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
    val reducedMotion = LocalReducedMotion.current
    val activeLyricIndexFlow = remember(progressStateFlow) {
        progressStateFlow.map { it.activeLyricIndex }.distinctUntilChanged()
    }
    val activeIdx by activeLyricIndexFlow.collectAsStateWithLifecycle(
        initialValue = progressStateFlow.value.activeLyricIndex,
    )

    Box(
        modifier = modifier
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
            .clickable(role = Role.Button, onClick = onTapToOpenLyrics)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (lyrics.isEmpty()) {
            Text(
                text = "轻点查看歌词",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val safeIdx = activeIdx.coerceIn(0, lyrics.lastIndex)
            val targetLine = remember(lyrics, safeIdx) { lyricTeaserLineSnapshot(lyrics, safeIdx) }
            AnimatedContent(
                targetState = targetLine,
                contentKey = { line -> line?.let { "${it.index}:${it.text}" } ?: "none" },
                transitionSpec = {
                    fadeIn(BiliWaveMotion.lyricAlphaSpec(reducedMotion)) togetherWith
                        fadeOut(BiliWaveMotion.effectQuickSpec(reducedMotion))
                },
                label = "lyricTeaserLine",
            ) { line ->
                if (line == null) return@AnimatedContent
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary.copy(alpha = 0.92f),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (line.secondaryText.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = line.secondaryText,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary.copy(alpha = 0.72f),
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
            .clickable(role = Role.Button, onClick = onClick)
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
    val haptics = rememberBiliWaveHaptics()
    val timerState = if (sleepTimerStateFlow != null) {
        sleepTimerStateFlow.collectAsStateWithLifecycle().value
    } else {
        fallbackState
    }
    var showSleepMenu by remember { mutableStateOf(false) }
    val tint = if (timerState.isActive) palette.brandPrimary else palette.textSecondary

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
                            color = if (selected) palette.brandPrimary else palette.textPrimary,
                        )
                    },
                    onClick = {
                        haptics.microTick()
                        showSleepMenu = false
                        onSetSleepTimer(option)
                    },
                )
            }
        }
    }
}

/**
 * Borderless gradient-faded centered lyric stage (`BiliWave 3.0` §4.2):
 * - Offscreen `BlendMode.DstIn` top 14% / bottom 16% fade veil
 * - Dynamic top 34% / bottom 44% `contentPadding` so first & last lines center cleanly
 * - Zero-relayout GPU `graphicsLayer` scale, opacity & API 31+ subtle blur
 * - Manual-scroll aiming timeline with `tnum` timestamp & jump `▶` button
 * - Explicit 6-state display (`LOADING` / `SYNCED` / `PLAIN_TEXT` / `INSTRUMENTAL` / `EMPTY` / `ERROR`)
 */
@Composable
private fun SynchronizedLyricsContent(
    trackId: String,
    lyrics: List<LyricLineItem>,
    lyricSource: String,
    lyricOffsetSec: Double,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    canMutateLyrics: Boolean,
    onSeekTo: (Long) -> Unit,
    onOpenLyricsDialog: () -> Unit,
    onRetryLyrics: () -> Unit,
    nestedScrollConnection: NestedScrollConnection,
    modifier: Modifier = Modifier,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val density = LocalDensity.current

    // Short loading window on track switch before declaring empty lyrics.
    var loadingWindowActive by remember(trackId) { mutableStateOf(lyrics.isEmpty() && lyricSource.isBlank()) }
    LaunchedEffect(trackId, lyrics.isEmpty(), lyricSource) {
        if (lyrics.isEmpty() && lyricSource.isBlank()) {
            loadingWindowActive = true
            delay(1_200L)
            loadingWindowActive = false
        } else {
            loadingWindowActive = false
        }
    }

    val stageState = resolveLyricStageState(
        lyrics = lyrics,
        lyricSource = lyricSource,
        isLoadingWindow = loadingWindowActive,
    )

    when (stageState) {
        LyricStageState.LOADING -> {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        color = palette.brandPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = "正在匹配歌词…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                }
            }
            return
        }
        LyricStageState.INSTRUMENTAL -> {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = palette.textMuted,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = lyrics.firstOrNull()?.text?.ifBlank { "纯音乐，请欣赏" } ?: "纯音乐，请欣赏",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                    TextButton(onClick = onOpenLyricsDialog) {
                        Text(
                            text = if (canMutateLyrics) "手动换词" else "重新匹配",
                            color = palette.brandPrimary,
                        )
                    }
                }
            }
            return
        }
        LyricStageState.ERROR -> {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "歌词加载失败",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.accentError,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BiliWaveSecondaryButton(text = "重试", onClick = onRetryLyrics)
                        BiliWaveSecondaryButton(
                            text = if (canMutateLyrics) "搜词换词" else "歌词管理",
                            onClick = onOpenLyricsDialog,
                        )
                    }
                }
            }
            return
        }
        LyricStageState.EMPTY -> {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "暂无歌词",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted,
                    )
                    BiliWaveSecondaryButton(
                        text = if (canMutateLyrics) "搜词 / 粘贴歌词" else "重新匹配试听歌词",
                        onClick = onOpenLyricsDialog,
                    )
                }
            }
            return
        }
        LyricStageState.PLAIN_TEXT -> {
            BoxWithConstraints(modifier = modifier) {
                val topPad = maxHeight * 0.14f
                val bottomPad = maxHeight * 0.24f
                LazyColumn(
                    contentPadding = PaddingValues(top = topPad, bottom = bottomPad),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(nestedScrollConnection)
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    0.14f to Color.Black,
                                    0.84f to Color.Black,
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    item(key = "plain_hint") {
                        Text(
                            text = "纯文本歌词（不支持逐句同步）",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textMuted,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    itemsIndexed(
                        items = lyrics,
                        key = { index, _ -> "plain_$index" },
                        contentType = { _, _ -> "plain_lyric" },
                    ) { _, line ->
                        Text(
                            text = line.text,
                            style = BiliWaveTextStyles.lyricInactive,
                            color = palette.textPrimary.copy(alpha = 0.88f),
                        )
                    }
                }
            }
            return
        }
        LyricStageState.SYNCED -> Unit
    }

    // BW-079: Initialize listState directly at the current lyric line (no race with scrollToItem(0))
    // and distinguish real user drags cleanly via collectIsDraggedAsState().
    val activeLyricIndexFlow = remember(progressStateFlow) {
        progressStateFlow.map { it.activeLyricIndex }.distinctUntilChanged()
    }
    val activeLyricIndex by activeLyricIndexFlow.collectAsStateWithLifecycle(
        initialValue = progressStateFlow.value.activeLyricIndex,
    )
    val initialIndex = remember(trackId, lyrics) {
        progressStateFlow.value.activeLyricIndex.coerceIn(0, (lyrics.size - 1).coerceAtLeast(0))
    }
    val listState = key(trackId) {
        rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    }
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    val guard = remember(trackId, lyrics) { LyricAutoScrollGuard() }
    var manualScrollActive by remember(guard) { mutableStateOf(false) }
    var showReturnToCurrent by remember(guard) { mutableStateOf(false) }
    var hasSyncedInitialPosition by remember(guard) { mutableStateOf(false) }

    // Pre-cache discrete BlurEffect tiers in remember(density) (API 31+, zero per-frame GPU allocs).
    val cachedBlurTiers = remember(density) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            LYRIC_BLUR_TIERS_DP.map { blurDp ->
                if (blurDp <= 0f) {
                    null
                } else {
                    val radiusPx = with(density) { blurDp.dp.toPx() }.coerceAtLeast(0.5f)
                    BlurEffect(
                        renderEffect = null,
                        radiusX = radiusPx,
                        radiusY = radiusPx,
                        edgeTreatment = TileMode.Decal,
                    )
                }
            }
        } else {
            emptyList()
        }
    }

    LaunchedEffect(guard, isDragged) {
        if (isDragged) {
            manualScrollActive = true
            guard.onUserScrollStart(System.currentTimeMillis())
            showReturnToCurrent = true
        } else if (manualScrollActive) {
            guard.onUserScrollEnd(System.currentTimeMillis())
            manualScrollActive = false
        }
    }

    // Only the release timer can expire the guard, even when a new line becomes active.
    LaunchedEffect(guard, showReturnToCurrent, manualScrollActive) {
        if (!showReturnToCurrent || manualScrollActive) return@LaunchedEffect
        while (guard.isCoolingDown && !manualScrollActive) {
            delay(guard.remainingMs(System.currentTimeMillis()))
            if (!manualScrollActive && guard.tick(System.currentTimeMillis())) {
                showReturnToCurrent = false
            }
        }
    }

    // Single merged scroll coordinator: immediate jump on first sync, smooth animate afterward.
    LaunchedEffect(guard, activeLyricIndex, showReturnToCurrent, isDragged) {
        if (showReturnToCurrent || isDragged || activeLyricIndex !in lyrics.indices) return@LaunchedEffect
        if (!hasSyncedInitialPosition) {
            hasSyncedInitialPosition = true
            if (listState.firstVisibleItemIndex != activeLyricIndex) {
                listState.scrollToItem(index = activeLyricIndex, scrollOffset = 0)
            }
        } else {
            listState.animateScrollToItem(index = activeLyricIndex, scrollOffset = 0)
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val stageHeightDp = maxHeight
        val topPad = stageHeightDp * 0.34f
        val bottomPad = stageHeightDp * 0.44f
        val aimYFraction = 0.36f
        val aimYPx = with(density) { (stageHeightDp * aimYFraction).toPx() }

        // Determine which lyric line sits closest to the golden-ratio aiming line while manually browsing.
        val aimedIndex by remember(aimYPx, lyrics.size) {
            derivedStateOf {
                val visible = listState.layoutInfo.visibleItemsInfo
                val lastIndex = lyrics.lastIndex.coerceAtLeast(0)
                if (visible.isEmpty()) return@derivedStateOf activeLyricIndex.coerceIn(0, lastIndex)
                val targetY = aimYPx - listState.layoutInfo.beforeContentPadding
                visible.minByOrNull { item ->
                    val centerY = item.offset + item.size * 0.5f
                    abs(centerY - targetY)
                }?.index?.coerceIn(0, lastIndex) ?: 0
            }
        }

        // Subtle tactile tick as user manually scrolls across lyric lines.
        LaunchedEffect(aimedIndex, manualScrollActive) {
            if (manualScrollActive) {
                haptics.microTick()
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = topPad, bottom = bottomPad),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(nestedScrollConnection)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.14f to Color.Black,
                            0.84f to Color.Black,
                            1.0f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            itemsIndexed(
                items = lyrics,
                key = { index, line -> "${index}_${line.timeSec}" },
                contentType = { _, _ -> "lyric_line" },
            ) { index, line ->
                val referenceIdx = if (showReturnToCurrent) aimedIndex else activeLyricIndex.coerceAtLeast(0)
                val distance = abs(index - referenceIdx)
                val depthStyle = LyricVisualPolicy.styleForDistance(
                    distance = distance,
                    isManualScrolling = showReturnToCurrent,
                    reducedMotion = reducedMotion,
                )
                val animatedScale by animateFloatAsState(
                    targetValue = depthStyle.scale,
                    animationSpec = BiliWaveMotion.lyricFocusSpec(reducedMotion),
                    label = "lyricScale",
                )
                val animatedAlpha by animateFloatAsState(
                    targetValue = depthStyle.alpha,
                    animationSpec = BiliWaveMotion.lyricAlphaSpec(reducedMotion),
                    label = "lyricAlpha",
                )
                val animatedBlurDp by animateFloatAsState(
                    targetValue = depthStyle.blurDp,
                    animationSpec = BiliWaveMotion.lyricAlphaSpec(reducedMotion),
                    label = "lyricBlur",
                )
                val isActive = index == activeLyricIndex

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .clickable {
                            val targetMs = ((line.timeSec - lyricOffsetSec) * 1000.0)
                                .toLong()
                                .coerceAtLeast(0L)
                            haptics.crispClick()
                            guard.reset()
                            manualScrollActive = false
                            showReturnToCurrent = false
                            onSeekTo(targetMs)
                        }
                        .graphicsLayer {
                            scaleX = animatedScale
                            scaleY = animatedScale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            alpha = animatedAlpha
                            if (cachedBlurTiers.isNotEmpty()) {
                                val tierIdx = resolveLyricBlurTierIndex(animatedBlurDp)
                                renderEffect = cachedBlurTiers.getOrNull(tierIdx)
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = line.text,
                        style = if (isActive) BiliWaveTextStyles.lyricActive else BiliWaveTextStyles.lyricInactive,
                        color = palette.textPrimary,
                    )
                    if (line.trans.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = line.trans,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary.copy(alpha = if (isActive) 0.92f else 0.78f),
                        )
                    }
                }
            }
        }

        // Manual-scroll center aiming timeline + seek jump button
        AnimatedVisibility(
            visible = showReturnToCurrent && aimedIndex in lyrics.indices,
            enter = fadeIn(BiliWaveMotion.effectQuickSpec(reducedMotion)),
            exit = fadeOut(BiliWaveMotion.effectQuickSpec(reducedMotion)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (stageHeightDp * aimYFraction - 22.dp).coerceAtLeast(0.dp)),
        ) {
            val aimedLine = lyrics.getOrNull(aimedIndex) ?: return@AnimatedVisibility
            val targetMs = ((aimedLine.timeSec - lyricOffsetSec) * 1000.0).toLong().coerceAtLeast(0L)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(BiliWaveRadius.Full))
                        .background(palette.surfaceFloating.copy(alpha = 0.88f))
                        .border(0.5.dp, palette.borderHairline, RoundedCornerShape(BiliWaveRadius.Full))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = formatMs(targetMs),
                        style = BiliWaveTextStyles.numericLabelSmall,
                        color = palette.onSurfaceFloating,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    palette.textMuted.copy(alpha = 0.45f),
                                    palette.textMuted.copy(alpha = 0.14f),
                                    palette.textMuted.copy(alpha = 0.45f),
                                ),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .size(BiliWaveSpacing.MinTouchTarget)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            haptics.crispClick()
                            guard.reset()
                            manualScrollActive = false
                            showReturnToCurrent = false
                            onSeekTo(targetMs)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(palette.brandPrimaryFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "跳转到此句",
                            tint = palette.onBrandPrimaryFill,
                            modifier = Modifier
                                .size(18.dp)
                                .offset(x = 1.dp),
                        )
                    }
                }
            }
        }

        // Return-to-current floating pill
        AnimatedVisibility(
            visible = showReturnToCurrent,
            enter = fadeIn(BiliWaveMotion.effectQuickSpec(reducedMotion)),
            exit = fadeOut(BiliWaveMotion.effectQuickSpec(reducedMotion)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 2.dp, bottom = 6.dp),
        ) {
            CompactActionPill(
                label = "回到当前句",
                leadingIcon = Icons.Rounded.MyLocation,
                containerColor = palette.surfaceElevated.copy(alpha = 0.94f),
                contentColor = palette.textPrimary,
                borderColor = palette.borderHairline,
                pillHeightDp = 34,
                horizontalPaddingDp = 12,
                onClick = {
                    haptics.crispClick()
                    guard.reset()
                    manualScrollActive = false
                    showReturnToCurrent = false
                },
            )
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
 * Pure JVM-testable commit guard for [BiliWaveSeekBar] (`BW-081`):
 * only commits a seek on normal pointer release when the active track has not changed.
 */
internal object SeekBarCommitPolicy {
    fun shouldCommitSeek(
        normalRelease: Boolean,
        startTrackId: String,
        currentTrackId: String,
    ): Boolean = normalRelease && startTrackId == currentTrackId
}

/** Discrete blur radius tiers (dp) pre-cached per density to avoid per-frame GPU BlurEffect allocs (`BW-079`). */
internal val LYRIC_BLUR_TIERS_DP: List<Float> = listOf(0f, 0.5f, 1.0f, 1.4f, 1.8f)

internal fun resolveLyricBlurTierIndex(blurDp: Float): Int {
    if (blurDp <= 0.25f) return 0
    var bestIdx = 0
    var bestDiff = Float.MAX_VALUE
    for (i in LYRIC_BLUR_TIERS_DP.indices) {
        val diff = abs(blurDp - LYRIC_BLUR_TIERS_DP[i])
        if (diff < bestDiff) {
            bestDiff = diff
            bestIdx = i
        }
    }
    return bestIdx
}

/**
 * Custom slim 3-tier scrubbing seekbar (`BiliWave 3.0` §4.2, `BW-051` TalkBack, `BW-081` cancel safety):
 * - Resting `4dp` rounded track expanding smoothly to `8dp` + thumb & floating `tnum` bubble when scrubbing
 * - Clear `bufferedPositionMs` buffer layer & subtle trim-range indicators, ZERO trailing stop-indicator dot
 * - Vertical distance from track center dynamically switches `1.0x` / `0.5x` / `0.25x 精细微调` with micro-tick haptics
 * - TalkBack accessible with `contentDescription`, `stateDescription`, `progressBarRangeInfo`, `setProgress`
 */
@Composable
fun BiliWaveSeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    trackId: String = "",
    bufferedPositionMs: Long = 0L,
    minPositionMs: Long = 0L,
    fullDurationMs: Long = 0L,
    hasTrimRange: Boolean = false,
    onScrubPositionChange: ((Long?) -> Unit)? = null,
) {
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val localDensity = LocalDensity.current

    val safeMin = minPositionMs.coerceAtLeast(0L)
    val safeMax = durationMs.coerceAtLeast(safeMin + 1L)
    val span = (safeMax - safeMin).coerceAtLeast(1L)

    var isScrubbing by remember(trackId) { mutableStateOf(false) }
    var draftMs by remember(trackId) { mutableLongStateOf(positionMs.coerceIn(safeMin, safeMax)) }
    var activeTier by remember(trackId) { mutableStateOf(ScrubSpeedTier.FULL) }

    val latestTrackId by rememberUpdatedState(trackId)
    val latestMin by rememberUpdatedState(safeMin)
    val latestMax by rememberUpdatedState(safeMax)
    val latestOnSeekTo by rememberUpdatedState(onSeekTo)
    val latestOnScrubChange by rememberUpdatedState(onScrubPositionChange)

    val displayedMs = (if (isScrubbing) draftMs else positionMs).coerceIn(safeMin, safeMax)
    val playedFraction = ((displayedMs - safeMin).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    val bufferedFraction = ((bufferedPositionMs - safeMin).toFloat() / span.toFloat()).coerceIn(playedFraction, 1f)

    val trackHeightDp by animateDpAsState(
        targetValue = if (isScrubbing) 8.dp else 4.dp,
        animationSpec = BiliWaveMotion.scrubExpandSpec(reducedMotion),
        label = "seekTrackHeight",
    )
    val thumbRadiusDp by animateDpAsState(
        targetValue = if (isScrubbing) 8.dp else 4.5.dp,
        animationSpec = BiliWaveMotion.scrubExpandSpec(reducedMotion),
        label = "seekThumbRadius",
    )

    val inactiveColor = palette.sliderInactiveTrack
    val bufferedColor = palette.textMuted.copy(alpha = 0.30f)
    val activeColor = palette.brandPrimary
    val trimHatchColor = palette.accentInfo.copy(alpha = 0.55f)
    val thumbHaloColor = palette.brandPrimary.copy(alpha = 0.24f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "播放进度"
                stateDescription = "${formatMs(displayedMs)} / ${formatMs(safeMax)}"
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = playedFraction,
                    range = 0f..1f,
                )
                setProgress(label = "调整播放进度") { targetFraction ->
                    val clamped = targetFraction.coerceIn(0f, 1f)
                    val targetMs = (latestMin + (clamped * (latestMax - latestMin)).roundToLong())
                        .coerceIn(latestMin, latestMax)
                    latestOnSeekTo(targetMs)
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Floating tabular preview bubble + vertical speed tier indicator during scrubbing
        AnimatedVisibility(
            visible = isScrubbing,
            enter = fadeIn(BiliWaveMotion.effectQuickSpec(reducedMotion)),
            exit = fadeOut(BiliWaveMotion.effectQuickSpec(reducedMotion)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-26).dp),
        ) {
            val bubbleShape = RoundedCornerShape(BiliWaveRadius.Full)
            Row(
                modifier = Modifier
                    .clip(bubbleShape)
                    .background(palette.surfaceFloating)
                    .border(0.5.dp, palette.borderHairline, bubbleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = formatMs(displayedMs),
                    style = BiliWaveTextStyles.numericLabel,
                    color = palette.onSurfaceFloating,
                    fontWeight = FontWeight.SemiBold,
                )
                if (activeTier != ScrubSpeedTier.FULL) {
                    Text(
                        text = "· ${activeTier.labelZh}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.brandPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .pointerInput(trackId) {
                    awaitEachGesture {
                        val startTrackId = latestTrackId
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        val padPx = 8.dp.toPx()
                        val usableWidth = (width - padPx * 2f).coerceAtLeast(1f)
                        val centerY = size.height * 0.5f

                        val downFrac = ((down.position.x - padPx) / usableWidth).coerceIn(0f, 1f)
                        val initialMs = (latestMin + (downFrac * (latestMax - latestMin)).roundToLong())
                            .coerceIn(latestMin, latestMax)

                        isScrubbing = true
                        draftMs = initialMs
                        activeTier = ScrubSpeedTier.FULL
                        latestOnScrubChange?.invoke(initialMs)
                        haptics.microTick()
                        down.consume()

                        var prevX = down.position.x
                        var currentMs = initialMs
                        var currentTier = ScrubSpeedTier.FULL
                        var normalRelease = false

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    normalRelease = true
                                    break
                                }
                                change.consume()
                                val dyDp = abs(change.position.y - centerY) / localDensity.density
                                val nextTier = ScrubbingPolicy.resolveTier(dyDp)
                                if (nextTier != currentTier) {
                                    currentTier = nextTier
                                    activeTier = nextTier
                                    haptics.microTick()
                                }
                                val dx = change.position.x - prevX
                                prevX = change.position.x
                                if (dx != 0f) {
                                    currentMs = ScrubbingPolicy.applyIncrementalDelta(
                                        currentMs = currentMs,
                                        deltaFraction = dx / usableWidth,
                                        minMs = latestMin,
                                        maxMs = latestMax,
                                        tier = currentTier,
                                    )
                                    draftMs = currentMs
                                    latestOnScrubChange?.invoke(currentMs)
                                }
                            }
                        } finally {
                            isScrubbing = false
                            activeTier = ScrubSpeedTier.FULL
                            latestOnScrubChange?.invoke(null)
                            if (SeekBarCommitPolicy.shouldCommitSeek(normalRelease, startTrackId, latestTrackId)) {
                                latestOnSeekTo(currentMs)
                            }
                        }
                    }
                },
        ) {
            val padPx = 8.dp.toPx()
            val trackH = trackHeightDp.toPx()
            val thumbR = thumbRadiusDp.toPx()
            val usableW = (size.width - padPx * 2f).coerceAtLeast(1f)
            val centerY = size.height * 0.5f
            val topY = centerY - trackH * 0.5f
            val corner = CornerRadius(trackH * 0.5f, trackH * 0.5f)

            // 1. Base inactive rounded track (zero trailing dot)
            drawRoundRect(
                color = inactiveColor,
                topLeft = Offset(padPx, topY),
                size = Size(usableW, trackH),
                cornerRadius = corner,
            )

            // 2. Subtle trim-range diagonal hatch markers at boundaries when track is trimmed
            if (hasTrimRange) {
                val hatchW = 14.dp.toPx().coerceAtMost(usableW * 0.08f)
                val step = 4.dp.toPx()
                var x = padPx + 2.dp.toPx()
                while (x < padPx + hatchW) {
                    drawLine(
                        color = trimHatchColor,
                        start = Offset(x, topY + trackH),
                        end = Offset((x + trackH * 0.7f).coerceAtMost(padPx + hatchW), topY),
                        strokeWidth = 1.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    x += step
                }
                if (fullDurationMs > 0L && safeMax < fullDurationMs) {
                    val endStart = padPx + usableW - hatchW
                    var rx = endStart
                    while (rx < padPx + usableW - 2.dp.toPx()) {
                        drawLine(
                            color = trimHatchColor,
                            start = Offset(rx, topY + trackH),
                            end = Offset((rx + trackH * 0.7f).coerceAtMost(padPx + usableW), topY),
                            strokeWidth = 1.2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        rx += step
                    }
                }
            }

            // 3. Buffered progress layer
            if (bufferedFraction > 0.001f) {
                drawRoundRect(
                    color = bufferedColor,
                    topLeft = Offset(padPx, topY),
                    size = Size((usableW * bufferedFraction).coerceAtLeast(trackH), trackH),
                    cornerRadius = corner,
                )
            }

            // 4. Played active progress layer
            val activeW = usableW * playedFraction
            if (activeW > 0.5f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset(padPx, topY),
                    size = Size(activeW.coerceAtLeast(trackH), trackH),
                    cornerRadius = corner,
                )
            }

            // 5. Rounded thumb + soft press halo
            val thumbCenter = Offset(padPx + activeW, centerY)
            if (isScrubbing) {
                drawCircle(
                    color = thumbHaloColor,
                    radius = thumbR * 1.9f,
                    center = thumbCenter,
                )
            }
            drawCircle(
                color = activeColor,
                radius = thumbR,
                center = thumbCenter,
            )
        }
    }
}

/**
 * A-11: Localized progress section & tabular (`tnum`) time readouts collecting [PlaybackProgressState].
 */
@Composable
private fun PlaybackProgressSection(
    trackId: String,
    trackTrimStartSec: Double,
    trackTrimEndSec: Double,
    trackFullDurationSec: Long,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    onSeekTo: (Long) -> Unit,
) {
    val progress by progressStateFlow.collectAsStateWithLifecycle()
    val palette = BiliWaveTheme.colors
    var scrubbingPreviewMs by remember(trackId) { mutableStateOf<Long?>(null) }

    val minMs = progress.trimStartMs.coerceAtLeast(0L)
    val maxMs = progress.durationMs.coerceAtLeast(minMs + 1L)
    val displayedMs = (scrubbingPreviewMs ?: progress.currentPositionMs).coerceIn(minMs, maxMs)
    val hasTrim = trackTrimStartSec > 0.0 || trackTrimEndSec > 0.0

    Column(modifier = Modifier.fillMaxWidth()) {
        BiliWaveSeekBar(
            positionMs = progress.currentPositionMs,
            bufferedPositionMs = progress.bufferedPositionMs,
            minPositionMs = minMs,
            durationMs = maxMs,
            fullDurationMs = trackFullDurationSec * 1000L,
            hasTrimRange = hasTrim,
            trackId = trackId,
            onScrubPositionChange = { scrubbingPreviewMs = it },
            onSeekTo = onSeekTo,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatMs(displayedMs),
                style = BiliWaveTextStyles.numericLabel,
                color = if (scrubbingPreviewMs != null) palette.textPrimary else palette.textSecondary,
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
    undoMessage: String? = null,
    undoActionLabel: String? = null,
    onUndo: (() -> Unit)? = null,
    onDismissUndo: (() -> Unit)? = null,
) {
    val items = playback.queue.items
    val source = playback.queue.source
    val palette = BiliWaveTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val haptics = rememberBiliWaveHaptics()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.dp
    val queueItemSpacingPx = with(density) { 2.dp.toPx() }

    // BW-044 (D-07): always skipPartiallyExpanded with bounded 0.72f height so bottom UndoBanner
    // and 「定位当前」 pill stay 100% inside the viewport.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val currentIndex = playback.queue.currentIndex
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 1).coerceAtLeast(0))
    var lastMode by remember { mutableStateOf(playback.playMode) }

    var showSavePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var savePlaylistName by rememberSaveable { mutableStateOf("") }
    var showClearConfirmDialog by rememberSaveable { mutableStateOf(false) }
    val previewCount = remember(items) { items.count { it.isPreview } }

    // Direct drag-to-reorder state
    var draggingTrackId by remember { mutableStateOf<String?>(null) }
    var draggingCurrentIndex by remember { mutableIntStateOf(-1) }
    var draggingOffsetY by remember { mutableFloatStateOf(0f) }
    val latestItems by rememberUpdatedState(items)
    val latestOnMoveIndex by rememberUpdatedState(onMoveIndex)

    fun advanceQueueDrag(deltaY: Float) {
        if (draggingTrackId == null || deltaY == 0f) return
        draggingOffsetY += deltaY
        val currentIdx = draggingCurrentIndex
        val visibleItem = listState.layoutInfo.visibleItemsInfo
            .firstOrNull { it.index == currentIdx }
        val stepPx = (visibleItem?.size?.toFloat() ?: 160f) + queueItemSpacingPx
        val targetIdx = QueueReorderPolicy.computeTargetIndex(
            currentIndex = currentIdx,
            dragOffsetPx = draggingOffsetY,
            itemStepPx = stepPx,
            itemCount = latestItems.size,
        )
        if (targetIdx != currentIdx) {
            latestOnMoveIndex(currentIdx, targetIdx)
            draggingOffsetY -= (targetIdx - currentIdx) * stepPx
            draggingCurrentIndex = targetIdx
            haptics.microTick()
        }
    }

    // BW-080: Auto-scroll near top/bottom viewport edge and accumulate scrollDelta into drag swaps.
    LaunchedEffect(draggingTrackId) {
        if (draggingTrackId == null) return@LaunchedEffect
        while (draggingTrackId != null) {
            val info = listState.layoutInfo
            val activeItem = info.visibleItemsInfo.firstOrNull { it.index == draggingCurrentIndex }
            if (activeItem != null) {
                val itemCenter = activeItem.offset + activeItem.size * 0.5f + draggingOffsetY
                val edgeBand = 120f
                val scrollDelta = when {
                    itemCenter < info.viewportStartOffset + edgeBand -> -14f
                    itemCenter > info.viewportEndOffset - edgeBand -> 14f
                    else -> 0f
                }
                if (scrollDelta != 0f) {
                    val consumed = listState.scrollBy(scrollDelta)
                    if (consumed != 0f) {
                        advanceQueueDrag(consumed)
                    }
                }
            }
            delay(16L)
        }
    }

    LaunchedEffect(playback.playMode) {
        if (lastMode != playback.playMode) {
            lastMode = playback.playMode
            if (currentIndex in items.indices) listState.scrollToItem(currentIndex)
        }
    }

    val isCurrentVisible by remember(currentIndex, items.size) {
        derivedStateOf {
            if (currentIndex !in items.indices) {
                true
            } else {
                listState.layoutInfo.visibleItemsInfo.any { it.index == currentIndex }
            }
        }
    }

    // Floating overlay UndoBannerState (zero list jump)
    var undoSeq by remember { mutableLongStateOf(0L) }
    var lastUndoMsg by remember { mutableStateOf<String?>(null) }
    if (undoMessage != lastUndoMsg) {
        lastUndoMsg = undoMessage
        if (!undoMessage.isNullOrBlank()) {
            undoSeq++
        }
    }
    val overlayUndoState = remember(undoMessage, undoActionLabel, undoSeq) {
        undoMessage?.takeIf { it.isNotBlank() }?.let { msg ->
            UndoBannerState(
                id = undoSeq,
                message = msg,
                actionLabel = undoActionLabel ?: "撤销",
            )
        }
    }

    BiliWaveModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height((screenHeightDp * 0.72f).coerceAtLeast(360.dp))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
        ) {
            // Sheet header: decoupled PlayMode pill + QueueSource subtitle + Save/Clear actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val modeEmphasized = playback.playMode == PlayMode.SHUFFLE || playback.playMode == PlayMode.REPEAT_ONE
                    val modeIconTint = if (modeEmphasized) palette.brandPrimary else palette.textPrimary
                    val pillShape = RoundedCornerShape(BiliWaveRadius.Full)
                    Box(
                        modifier = Modifier
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                            .clip(pillShape)
                            .clickable(role = Role.Button) {
                                haptics.crispClick()
                                onCyclePlayMode()
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Row(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(pillShape)
                                .background(palette.surfaceRecessed)
                                .border(0.75.dp, palette.borderHairline, pillShape)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = playModeIcon(playback.playMode),
                                contentDescription = playback.playMode.labelZh,
                                tint = modeIconTint,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "${playback.playMode.labelZh} (${items.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = palette.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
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

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(color = palette.borderSubtle)
            Spacer(modifier = Modifier.height(6.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (items.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "当前播放队列为空，可在曲库或歌单中选择曲目播放或插队",
                            color = palette.textMuted,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = 64.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(
                            items = items,
                            key = { _, item -> item.id },
                            contentType = { _, _ -> "queue_item" },
                        ) { index, item ->
                            val isCurrent = index == playback.queue.currentIndex
                            val isDragging = draggingTrackId == item.id
                            var showReorderMenu by remember(item.id) { mutableStateOf(false) }

                            val itemModifier = if (isDragging) {
                                Modifier
                                    .zIndex(2f)
                                    .graphicsLayer {
                                        translationY = draggingOffsetY
                                        scaleX = if (reducedMotion) 1f else 1.02f
                                        scaleY = if (reducedMotion) 1f else 1.02f
                                        shadowElevation = 12f
                                    }
                            } else {
                                Modifier.animateItem(
                                    placementSpec = BiliWaveMotion.spatialSnappySpec<IntOffset>(reducedMotion),
                                )
                            }

                            Box(modifier = itemModifier) {
                                BiliWaveSwipeActionRow(
                                    rowKey = "queue_${item.id}",
                                    enabled = draggingTrackId == null,
                                    endToStart = SwipeAction(
                                        "移出队列",
                                        Icons.Rounded.DeleteSweep,
                                        palette.accentWarning,
                                        destructive = true,
                                    ) { onRemoveIndex(index) },
                                ) {
                                    BiliWaveTrackRow(
                                        title = item.playbackTitle,
                                        titleSuffix = item.playbackPartSuffix,
                                        subtitle = item.artist,
                                        coverUrl = item.cover,
                                        isPlayingCurrent = isCurrent,
                                        isAudioPlaying = playback.isPlaying,
                                        compact = true,
                                        badgeText = if (isCurrent) {
                                            if (playback.isPlaying) "播放中" else "当前"
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            haptics.crispClick()
                                            onSelectIndex(index)
                                        },
                                        trailingContent = {
                                            // Direct drag-to-reorder handle (44dp touch target)
                                            Box(
                                                modifier = Modifier
                                                    .size(BiliWaveSpacing.MinTouchTarget)
                                                    .pointerInput(item.id) {
                                                        detectVerticalDragGestures(
                                                            onDragStart = {
                                                                val startIdx = latestItems.indexOfFirst { it.id == item.id }
                                                                if (startIdx >= 0) {
                                                                    draggingTrackId = item.id
                                                                    draggingCurrentIndex = startIdx
                                                                    draggingOffsetY = 0f
                                                                    haptics.dragStart()
                                                                }
                                                            },
                                                            onVerticalDrag = { change, dragAmount ->
                                                                if (draggingTrackId != item.id) return@detectVerticalDragGestures
                                                                change.consume()
                                                                advanceQueueDrag(dragAmount)
                                                            },
                                                            onDragEnd = {
                                                                draggingTrackId = null
                                                                draggingCurrentIndex = -1
                                                                draggingOffsetY = 0f
                                                            },
                                                            onDragCancel = {
                                                                draggingTrackId = null
                                                                draggingCurrentIndex = -1
                                                                draggingOffsetY = 0f
                                                            },
                                                        )
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.DragHandle,
                                                    contentDescription = "拖动排序",
                                                    tint = if (isDragging) {
                                                        palette.brandPrimary
                                                    } else if (isCurrent) {
                                                        palette.onBrandSoft
                                                    } else {
                                                        palette.textMuted
                                                    },
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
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
                                                        enabled = !isCurrent && index != currentIndex + 1,
                                                        onClick = {
                                                            haptics.crispClick()
                                                            showReorderMenu = false
                                                            onMoveToNext(index)
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("上移") },
                                                        enabled = index > 0,
                                                        onClick = {
                                                            haptics.microTick()
                                                            showReorderMenu = false
                                                            onMoveIndex(index, index - 1)
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("下移") },
                                                        enabled = index < items.lastIndex,
                                                        onClick = {
                                                            haptics.microTick()
                                                            showReorderMenu = false
                                                            onMoveIndex(index, index + 1)
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("从队列移出", color = palette.accentError) },
                                                        onClick = {
                                                            haptics.crispClick()
                                                            showReorderMenu = false
                                                            onRemoveIndex(index)
                                                        },
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Floating "定位当前" pill when current track scrolls out of viewport
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !isCurrentVisible && currentIndex in items.indices,
                        enter = fadeIn(BiliWaveMotion.effectQuickSpec(reducedMotion)) +
                            slideInVertically(BiliWaveMotion.spatialSnappySpec<IntOffset>(reducedMotion)) { it / 2 },
                        exit = fadeOut(BiliWaveMotion.effectQuickSpec(reducedMotion)) +
                            slideOutVertically(BiliWaveMotion.spatialSnappySpec<IntOffset>(reducedMotion)) { it / 2 },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 4.dp, bottom = if (overlayUndoState != null) 62.dp else 8.dp),
                    ) {
                        CompactActionPill(
                            label = "定位当前",
                            leadingIcon = Icons.Rounded.MyLocation,
                            containerColor = palette.surfaceElevated,
                            contentColor = palette.textPrimary,
                            borderColor = palette.borderHairline,
                            pillHeightDp = 36,
                            horizontalPaddingDp = 14,
                            onClick = {
                                haptics.crispClick()
                                scope.launch {
                                    listState.animateScrollToItem((currentIndex - 1).coerceAtLeast(0))
                                }
                            },
                        )
                    }
                }

                // Overlay BiliWaveUndoBanner: floats cleanly over bottom even after clearing queue (BW-044).
                BiliWaveUndoBanner(
                    state = overlayUndoState,
                    onUndo = { onUndo?.invoke() },
                    onDismiss = { onDismissUndo?.invoke() },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp),
                )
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
                BiliWavePrimaryButton(
                    text = "保存",
                    onClick = {
                        val trimmed = savePlaylistName.trim()
                        if (trimmed.isNotEmpty()) {
                            haptics.crispClick()
                            onSaveAsPlaylist(trimmed)
                            showSavePlaylistDialog = false
                            savePlaylistName = ""
                        }
                    },
                    enabled = savePlaylistName.isNotBlank(),
                )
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
                    text = "仅清空当前播放队列，不会删除曲库中的曲目或任何已保存的歌单。",
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                BiliWaveDestructiveButton(
                    text = "确认清空",
                    filled = true,
                    onClick = {
                        haptics.errorReject()
                        showClearConfirmDialog = false
                        onClearQueue()
                    },
                )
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
    val haptics = rememberBiliWaveHaptics()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable(track.id) { mutableStateOf(track.lyricsTitle) }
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
                    BiliWavePrimaryButton(
                        text = "加入曲库以自定义歌词",
                        leadingIcon = Icons.Rounded.Add,
                        onClick = onImportTrack,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    BiliWaveSecondaryButton(
                        text = "重新匹配试听歌词",
                        leadingIcon = Icons.Rounded.Refresh,
                        onClick = onDeleteAndRefresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    BiliWaveSegmentedControl(
                        options = listOf("搜词换词", "粘贴歌词"),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                    )

                    if (selectedTab == 0) {
                        val keyboard = LocalSoftwareKeyboardController.current
                        val focus = LocalFocusManager.current
                        val submitSearch: () -> Unit = {
                            keyboard?.hide()
                            focus.clearFocus()
                            if (!isSearching) onSearch(searchQuery)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                                onValueChange = { searchQuery = it },
                                label = { Text("关键词") },
                                singleLine = true,
                                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                modifier = Modifier.weight(1f),
                            )
                            BiliWaveSecondaryButton(
                                text = if (isSearching) "…" else "搜词",
                                leadingIcon = if (isSearching) null else Icons.Rounded.Search,
                                onClick = submitSearch,
                                enabled = !isSearching,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            )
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
                                    val candShape = RoundedCornerShape(BiliWaveRadius.Sm)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(candShape)
                                            .background(palette.surfaceRecessed)
                                            .border(0.5.dp, palette.borderSubtle, candShape)
                                            .clickable(role = Role.Button) {
                                                haptics.crispClick()
                                                onSelectCandidate(cand)
                                            }
                                            .padding(10.dp),
                                    ) {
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
                        BiliWavePrimaryButton(
                            text = "保存自定义歌词",
                            onClick = {
                                haptics.crispClick()
                                onSaveCustom(customLrc)
                            },
                            enabled = customLrc.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    BiliWaveSecondaryButton(
                        text = "删除缓存歌词并重新匹配",
                        leadingIcon = Icons.Rounded.Refresh,
                        onClick = onDeleteAndRefresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

internal fun isValidTrackTrim(start: Double, end: Double, duration: Long): Boolean {
    if (end < 0.0 || !isValidTrimRange(start, end)) return false
    if (duration <= 0L) return true
    val effectiveEnd = if (end == 0.0) duration.toDouble() else end
    return effectiveEnd <= duration && effectiveEnd > start + 0.5
}

/**
 * Computes the next `trimEnd` value after applying [deltaSec] (`BW-104`).
 * When `currentEnd == 0` (meaning full ending) and the user taps a negative delta (e.g. `-5s`),
 * nudges backward from `durationSec` instead of clamping flat at `0`.
 */
internal fun computeNextTrimEndSec(
    currentEnd: Double,
    deltaSec: Int,
    trimStart: Double,
    durationSec: Long,
): Double {
    if (currentEnd <= 0.0 && deltaSec < 0 && durationSec > 0L) {
        val minEnd = (trimStart.coerceAtLeast(0.0) + 1.0).coerceAtMost(durationSec.toDouble())
        return (durationSec.toDouble() + deltaSec).coerceIn(minEnd, durationSec.toDouble())
    }
    val candidate = (currentEnd + deltaSec).coerceAtLeast(0.0)
    return if (durationSec > 0L) candidate.coerceAtMost(durationSec.toDouble()) else candidate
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
    val haptics = rememberBiliWaveHaptics()
    var startInput by rememberSaveable(track.id) { mutableStateOf(formatTrimSec(track.trimStart)) }
    var endInput by rememberSaveable(track.id) { mutableStateOf(formatTrimSec(track.trimEnd)) }
    val canMarkCurrent = isCurrentTrack && progressStateFlow != null
    fun currentSec() = progressStateFlow?.value?.currentPositionMs?.coerceAtLeast(0L)?.div(1000.0)
    val startValue = startInput.trim().toDoubleOrNull()
    val endValue = endInput.trim().toDoubleOrNull()
    val valid = startValue != null && endValue != null && isValidTrackTrim(startValue, endValue, track.duration)

    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("掐头去尾") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track.duration > 0) {
                    Text("总时长 ${track.duration} 秒", style = BiliWaveTextStyles.numericLabel)
                }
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
                        haptics.microTick()
                        startValue?.let { startInput = formatTrimSec((it + delta).coerceAtLeast(0.0)) }
                    },
                    onMarkCurrent = {
                        haptics.crispClick()
                        currentSec()?.let { startInput = formatTrimSec(it) }
                    },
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
                        haptics.microTick()
                        endValue?.let {
                            val nextEnd = computeNextTrimEndSec(
                                currentEnd = it,
                                deltaSec = delta,
                                trimStart = startValue ?: 0.0,
                                durationSec = track.duration,
                            )
                            endInput = formatTrimSec(nextEnd)
                        }
                    },
                    onMarkCurrent = {
                        haptics.crispClick()
                        currentSec()?.let { endInput = formatTrimSec(it) }
                    },
                )
                Text(
                    text = if (valid) {
                        "起点 ${formatTrimSec(startValue)}s · 终点 ${formatTrimSec(endValue)}s"
                    } else {
                        "裁剪区间须在曲长内，且长度须超过 0.5 秒"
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
            BiliWavePrimaryButton(
                text = "保存",
                onClick = {
                    if (startValue != null && endValue != null) {
                        haptics.crispClick()
                        onSave(startValue, endValue)
                    }
                },
                enabled = valid,
            )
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
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp),
            ) {
                Text(
                    text = if (delta > 0) "+${delta}s" else "${delta}s",
                    style = BiliWaveTextStyles.numericLabel,
                    maxLines = 1,
                )
            }
        }
    }
    if (canMarkCurrent) {
        TextButton(
            onClick = onMarkCurrent,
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

private fun extractDrawableBitmap(drawable: Drawable): Bitmap? {
    if (drawable is BitmapDrawable) {
        return drawable.bitmap
    }
    return runCatching {
        drawable.toBitmap(
            width = ArtworkAmbientExtractor.SAMPLE_DIMENSION,
            height = ArtworkAmbientExtractor.SAMPLE_DIMENSION,
            config = Bitmap.Config.ARGB_8888,
        )
    }.getOrNull()
}

/**
 * Real album / video cover artwork with Bilibili BFS WebP bucket downsampling, optional crossfade,
 * zero-flash `placeholderMemoryCacheKey` handoff, neutral fallback (not overdrawn once loaded),
 * and optional decoded [Bitmap] callback for [ArtworkAmbientExtractor].
 */
@Composable
fun ArtworkThumb(
    sizeDp: Int,
    modifier: Modifier = Modifier,
    coverUrl: String? = null,
    cornerRadiusDp: Int = 12,
    contentDescription: String? = null,
    enableCrossfade: Boolean = true,
    placeholderMemoryCacheKey: String? = null,
    memoryCacheKey: String? = null,
    onBitmapLoaded: ((Bitmap) -> Unit)? = null,
) {
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    val sizePx = with(LocalDensity.current) { sizeDp.dp.roundToPx().coerceAtLeast(1) }
    val palette = BiliWaveTheme.colors
    val normalizedUrl = remember(coverUrl, sizePx) {
        BiliImageHeaders.normalizeImageUrl(coverUrl, sizePx, sizePx)
    }
    val latestOnBitmapLoaded by rememberUpdatedState(onBitmapLoaded)
    val shape = RoundedCornerShape(cornerRadiusDp.dp)

    // BW-083: avoid mutableStateOf(imageReady) recomposition per thumbnail load; AsyncImage
    // naturally overdraws the lightweight static placeholder once decoded.
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(palette.surfaceRecessed, palette.surfaceElevated),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = palette.textMuted.copy(alpha = 0.55f),
            modifier = Modifier.size((sizeDp * 0.42f).dp),
        )
        if (normalizedUrl != null) {
            val resolvedCrossfadeMs = if (enableCrossfade && !reducedMotion) 180 else 0
            val resolvedMemoryKey = memoryCacheKey ?: normalizedUrl
            val request = remember(
                context,
                normalizedUrl,
                sizePx,
                resolvedCrossfadeMs,
                placeholderMemoryCacheKey,
                resolvedMemoryKey,
            ) {
                ImageRequest.Builder(context)
                    .data(normalizedUrl)
                    .size(sizePx)
                    .memoryCacheKey(resolvedMemoryKey)
                    .apply {
                        if (!placeholderMemoryCacheKey.isNullOrBlank()) {
                            placeholderMemoryCacheKey(placeholderMemoryCacheKey)
                        }
                    }
                    .crossfade(resolvedCrossfadeMs)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onSuccess = if (onBitmapLoaded != null) {
                    { state ->
                        latestOnBitmapLoaded?.let { callback ->
                            extractDrawableBitmap(state.result.drawable)?.let(callback)
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Circular user avatar for logged-in Bilibili accounts in Settings,
 * sized with explicit pixel decoding and BFS WebP downsampling.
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
    val reducedMotion = LocalReducedMotion.current
    val sizePx = with(LocalDensity.current) { sizeDp.dp.roundToPx().coerceAtLeast(1) }
    val normalizedUrl = remember(faceUrl, sizePx) {
        BiliImageHeaders.normalizeImageUrl(faceUrl, sizePx, sizePx)
    }
    var imageLoaded by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .then(
                if (!imageLoaded) {
                    Modifier.background(
                        Brush.linearGradient(listOf(palette.brandPrimaryFill, palette.accentInfo)),
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageLoaded) {
            val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString()
            if (!initial.isNullOrBlank()) {
                Text(
                    text = initial,
                    color = palette.onBrandPrimaryFill,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = (sizeDp * 0.4f).sp,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = null,
                    tint = palette.onBrandPrimaryFill,
                    modifier = Modifier.size((sizeDp * 0.52f).dp),
                )
            }
        }
        if (normalizedUrl != null) {
            val crossfadeMs = if (reducedMotion) 0 else 200
            val request = remember(context, normalizedUrl, sizePx, crossfadeMs) {
                ImageRequest.Builder(context)
                    .data(normalizedUrl)
                    .size(sizePx)
                    .crossfade(crossfadeMs)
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
    val chipShape = RoundedCornerShape(BiliWaveRadius.Xs)
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = BiliWaveSpacing.MinTouchTarget)
            .clip(chipShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(chipShape)
                .background(palette.surfaceRecessed)
                .border(0.5.dp, palette.borderHairline, chipShape)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = BiliWaveTextStyles.numericLabelSmall,
                color = palette.textPrimary,
                maxLines = 1,
            )
        }
    }
}

/**
 * Formats millisecond durations as `MM:SS` under 60 minutes and `H:MM:SS` at or above 60 minutes
 * (`BiliWave 3.0` §4.2: prevents `419:38` formatting on long Bilibili compilations).
 */
fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val min = (totalSec % 3600L) / 60L
    val sec = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, min, sec)
    } else {
        String.format(Locale.US, "%02d:%02d", min, sec)
    }
}

private fun formatSec(sec: Double): String = formatMs((sec * 1000.0).toLong())
