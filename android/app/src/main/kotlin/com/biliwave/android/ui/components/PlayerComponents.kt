package com.biliwave.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biliwave.android.core.PlayMode
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.ui.theme.BiliCyan
import com.biliwave.android.ui.theme.BiliPink
import com.biliwave.android.ui.theme.BiliViolet
import com.biliwave.android.ui.theme.GlassCard
import com.biliwave.android.ui.theme.ObsidianBase
import com.biliwave.android.ui.theme.ObsidianDeep
import com.biliwave.android.ui.theme.TextMuted
import com.biliwave.android.ui.theme.TextPrimary
import com.biliwave.android.ui.theme.TextSecondary

@Composable
fun MiniPlayerBar(
    playback: PlaybackUiState,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = playback.currentTrack ?: return
    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        cornerRadius = 18.dp,
        strong = true,
        onClick = onExpand,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkThumb(sizeDp = 42)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${track.artist} · ${playback.qualityLabel.ifBlank { "Hi-Res" }}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onTogglePlayPause) {
                Icon(
                    imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playback.isPlaying) "暂停" else "播放",
                    tint = TextPrimary,
                )
            }
            IconButton(onClick = onSkipNext) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "下一首",
                    tint = TextSecondary,
                )
            }
        }
    }
}

@Composable
fun FullNowPlayingSheet(
    playback: PlaybackUiState,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onCyclePlayMode: () -> Unit,
    onAdjustLyricOffset: (Double) -> Unit,
    onResetLyricOffset: () -> Unit,
) {
    val track = playback.currentTrack ?: return
    val listState = rememberLazyListState()

    LaunchedEffect(playback.activeLyricIndex) {
        if (playback.activeLyricIndex >= 0 && playback.activeLyricIndex < playback.lyrics.size) {
            listState.animateScrollToItem((playback.activeLyricIndex - 1).coerceAtLeast(0))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF1A1228), ObsidianBase, ObsidianDeep),
                ),
            )
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "收起播放页",
                        tint = TextPrimary,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0x28FB7299),
                ) {
                    Text(
                        text = playback.qualityLabel.ifBlank { "Hi-Res" },
                        color = BiliPink,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
                Spacer(modifier = Modifier.width(40.dp))
            }

            // Track header + compact album art
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkThumb(sizeDp = 72)
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (track.trimStart > 0.0 || track.trimEnd > 0.0) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "裁剪区间：${formatSec(track.trimStart)} - ${if (track.trimEnd > 0) formatSec(track.trimEnd) else "结尾"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = BiliCyan,
                        )
                    }
                }
            }

            playback.statusNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.labelMedium,
                    color = BiliCyan,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }

            // Synchronized bilingual scrolling lyrics card
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                cornerRadius = 22.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "双语歌词（点击跳转）",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OffsetChip("-0.5s") { onAdjustLyricOffset(-0.5) }
                            OffsetChip(
                                if (playback.lyricOffsetSec == 0.0) "0.0s"
                                else "${if (playback.lyricOffsetSec > 0) "+" else ""}${playback.lyricOffsetSec}s",
                            ) { onResetLyricOffset() }
                            OffsetChip("+0.5s") { onAdjustLyricOffset(0.5) }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    if (playback.lyrics.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("暂无歌词", color = TextMuted)
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(playback.lyrics) { index, line ->
                                val isActive = index == playback.activeLyricIndex
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isActive) Color(0x22FB7299) else Color.Transparent)
                                        .clickable {
                                            val targetMs = ((line.timeSec - playback.lyricOffsetSec) * 1000.0)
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
                                        color = if (isActive) TextPrimary else TextSecondary,
                                    )
                                    if (line.trans.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = line.trans,
                                            fontSize = 13.sp,
                                            color = if (isActive) BiliCyan else TextMuted,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Seek slider
            val totalMs = playback.durationMs.coerceAtLeast(1L)
            val sliderPos = (playback.positionMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            Slider(
                value = sliderPos,
                onValueChange = { fraction -> onSeekTo((fraction * totalMs).toLong()) },
                colors = SliderDefaults.colors(
                    thumbColor = BiliPink,
                    activeTrackColor = BiliPink,
                    inactiveTrackColor = Color(0x33FFFFFF),
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(formatMs(playback.positionMs), style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                Text(formatMs(playback.durationMs), style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Transport controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCyclePlayMode) {
                    Icon(
                        imageVector = when (playback.playMode) {
                            PlayMode.SEQUENCE -> Icons.Rounded.Repeat
                            PlayMode.REPEAT_ONE -> Icons.Rounded.RepeatOne
                            PlayMode.SHUFFLE -> Icons.Rounded.Shuffle
                        },
                        contentDescription = playback.playMode.labelZh,
                        tint = BiliCyan,
                    )
                }
                IconButton(onClick = onSkipPrevious) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "上一首",
                        tint = TextPrimary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = BiliPink,
                    modifier = Modifier.size(64.dp),
                    onClick = onTogglePlayPause,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playback.isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
                IconButton(onClick = onSkipNext) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = TextPrimary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(modifier = Modifier.width(40.dp))
            }
        }
    }
}

@Composable
fun ArtworkThumb(sizeDp: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(listOf(BiliPink, BiliViolet, BiliCyan)),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.92f),
            modifier = Modifier.size((sizeDp * 0.48f).dp),
        )
    }
}

@Composable
private fun OffsetChip(label: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        modifier = Modifier.height(28.dp),
    ) {
        Text(text = label, fontSize = 11.sp)
    }
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%02d:%02d".format(min, sec)
}

private fun formatSec(sec: Double): String = formatMs((sec * 1000.0).toLong())
