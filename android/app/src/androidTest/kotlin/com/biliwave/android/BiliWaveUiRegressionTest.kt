package com.biliwave.android

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.biliwave.android.core.LyricLineItem
import com.biliwave.android.core.TrackItem
import com.biliwave.android.playback.PlaybackProgressState
import com.biliwave.android.playback.PlaybackQueue
import com.biliwave.android.playback.PlaybackUiState
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.FullNowPlayingSheet
import com.biliwave.android.ui.components.MiniPlayerBar
import com.biliwave.android.ui.components.PlayerOverlayHost
import com.biliwave.android.ui.screens.LibraryScreen
import com.biliwave.android.ui.theme.AppThemeMode
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.ThemePreferencesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test

@Composable
private fun RegressionFullNowPlayingSheet(
    playback: PlaybackUiState,
    progressStateFlow: StateFlow<PlaybackProgressState>,
    onDismiss: () -> Unit,
    sheetNestedScrollConnection: NestedScrollConnection? = null,
) {
    FullNowPlayingSheet(
        playback = playback,
        progressStateFlow = progressStateFlow,
        lyricSearchResults = emptyList(),
        isSearchingLyrics = false,
        onDismiss = onDismiss,
        onTogglePlayPause = {},
        onSkipPrevious = {},
        onSkipNext = {},
        onSeekTo = {},
        onCyclePlayMode = {},
        onToggleFavorite = {},
        onOpenQueue = {},
        onSetPlaybackSpeed = {},
        onSetSleepTimer = {},
        onAdjustLyricOffset = {},
        onResetLyricOffset = {},
        onSearchLyrics = {},
        onApplyLyricCandidate = {},
        onSaveCustomLyrics = {},
        onDeleteAndRefreshLyrics = {},
        playlists = emptyList(),
        onImportCurrentTrack = {},
        onAddToPlaylist = { _, _ -> },
        onCreatePlaylistAndAdd = { _, _ -> },
        onUpdateTrackTrim = { _, _, _ -> },
        sheetNestedScrollConnection = sheetNestedScrollConnection,
    )
}

class BiliWaveUiRegressionTest {
    companion object {
        // MainActivity asks on first launch, before Compose can receive input.
        @BeforeClass
        @JvmStatic
        fun allowNotificationsOnTestDevice() {
            if (Build.VERSION.SDK_INT >= 33) {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.uiAutomation.grantRuntimePermission(
                    instrumentation.targetContext.packageName,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
            }
        }
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun tab(label: String) =
        compose.onNode(hasText(label) and isSelectable())

    private fun select(label: String) {
        tab(label).performClick().assertIsSelected()
    }

    @Test
    fun launchAndNavigateAllTabs() {
        listOf("曲库", "发现", "歌单", "设置").forEach { tab(it).assertIsDisplayed() }
        tab("曲库").assertIsSelected()
        select("发现")
        compose.onNodeWithText("收藏夹").assertIsDisplayed()
        select("歌单")
        compose.onAllNodes(hasText("新建歌单") and hasClickAction()).onFirst().assertIsDisplayed()
        select("设置")
        compose.onNodeWithText("播放与缓存").assertIsDisplayed()
        select("曲库")
        compose.onNodeWithContentDescription("搜索曲库").assertIsDisplayed()
    }

    @Test
    fun librarySearchSurvivesPopupBackAndClearsOnClose() {
        val toggle = compose.onNodeWithContentDescription("搜索曲库")
        val input = compose.onNode(hasSetTextAction())
        toggle.performClick()
        input.assertIsDisplayed().performTextInput("offline")
        fun imeVisible() = compose.runOnUiThread {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        // Hardware-keyboard configurations can leave the IME hidden.
        if (imeVisible()) {
            Espresso.pressBack()
            compose.waitUntil(3_000) { !imeVisible() }
        } else {
            Espresso.closeSoftKeyboard()
        }
        input.assertTextContains("offline")
        // v3.0+ moved the overflow dropdown menu (including local audio import) to "整理曲库".
        compose.onNodeWithContentDescription("整理曲库").performClick()
        val menu = compose.onNodeWithText("导入手机本地音频")
        menu.assertIsDisplayed()
        Espresso.pressBack()
        compose.waitUntil(3_000) {
            compose.onAllNodesWithText("导入手机本地音频").fetchSemanticsNodes().isEmpty()
        }
        menu.assertDoesNotExist()
        input.assertTextContains("offline")
        toggle.performClick()
        input.assertDoesNotExist()
        toggle.performClick()
        input.assertTextContains("")
        toggle.performClick()
        input.assertDoesNotExist()
    }

    @Test
    fun discoverSubTabsWorkOffline() {
        select("发现")
        compose.onNodeWithText("推荐").performClick()
        compose.onNodeWithText("收藏夹").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(
                hasText("登录查看个人收藏夹") or
                    hasText("试听全部") or
                    hasText("批量导合集") or
                    hasText("当前收藏夹暂无可播放视频") or
                    hasText("该合集已失效，无法查看内容") or
                    hasText("刷新收藏夹"),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        // v3.0+ Discover top bar opens immersive search via "搜索音乐" icon and exits via "退出搜索".
        compose.onNodeWithContentDescription("搜索音乐").assertIsDisplayed().performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("退出搜索").assertIsDisplayed().performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("推荐").assertIsDisplayed().performClick()
        tab("发现").assertIsSelected()
    }

    @Test
    fun discoverLinkButtonOpensImportSheetWithoutLeavingDiscover() {
        select("发现")
        // Clear clipboard so tapping the Discover top-right Link button exercises the
        // empty-clipboard `onOpenImportLink` branch (D-01=A) without leaving Discover.
        compose.runOnUiThread {
            val cm = compose.activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    cm.clearPrimaryClip()
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
        compose.onNodeWithContentDescription("粘贴链接导入")
            .assertIsDisplayed()
            .performClick()

        val inputLabel = "粘贴视频、合集/收藏夹链接，或多行 BV 号"
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(inputLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(inputLabel).assertIsDisplayed()
        compose.onNodeWithText("导入音乐").assertIsDisplayed()

        Espresso.pressBack()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(inputLabel).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(inputLabel).assertDoesNotExist()
        tab("发现").assertIsSelected()
        tab("曲库").assertIsNotSelected()
        compose.onNodeWithContentDescription("粘贴链接导入").assertIsDisplayed()
    }

    @Test
    fun settingsSectionsAndPersistedTheme() {
        select("设置")
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        fun reveal(label: String): SemanticsNodeInteraction {
            list.performScrollToNode(hasText(label))
            return compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
        fun mode() = ThemePreferencesStore(compose.activity).state.value.mode
        val original = mode()
        reveal("播放与缓存")
        reveal("外观与交互")
        reveal("主题模式")
        try {
            for (theme in listOf(AppThemeMode.DARK, AppThemeMode.LIGHT, AppThemeMode.SYSTEM)) {
                reveal(theme.labelZh).performClick()
                compose.waitForIdle()
                assertEquals(theme, mode())
            }
        } finally {
            reveal(original.labelZh).performClick()
            compose.waitForIdle()
            assertEquals(original, mode())
        }
        reveal("关于与高级")
    }
}

// The production library hides its filters when empty. Exercise the real screen
// with one in-memory track, without importing files or starting playback.
class LibraryFilterRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun filterChipsChangeVisibleRows() {
        val track = TrackItem(id = "fixture", title = "Offline fixture")
        val state = mutableStateOf(BiliWaveUiState(tracks = listOf(track)))
        compose.setContent {
            BiliWaveTheme {
                LibraryScreen(
                    state = state.value,
                    currentTrackId = null,
                    isPlaying = false,
                    onTogglePlayPause = {},
                    onPlayTrack = {},
                    onPlayAllVisible = {},
                    onShuffleAllVisible = {},
                    onPlayNext = {},
                    onAppendToQueue = {},
                    onToggleFavorite = {},
                    onDeleteTrack = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onCreatePlaylistAndAddTrack = { _, _ -> },
                    onCleanNames = {},
                    onSelectFilterTab = { state.value = state.value.copy(libraryFilterTab = it) },
                    onUpdateLibrarySearch = {},
                    onImportLocalAudioUris = {},
                    onOpenImportDialog = {},
                )
            }
        }
        fun chip(label: String) {
            compose.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
        }
        val row = compose.onNodeWithText(track.title)
        row.assertIsDisplayed()
        chip("收藏")
        compose.onNodeWithText("暂无收藏曲目").assertIsDisplayed()
        row.assertDoesNotExist()
        chip("已缓存")
        compose.onNodeWithText("暂无离线已缓存曲目").assertIsDisplayed()
        chip("全部")
        row.assertIsDisplayed()
    }
}

class FullNowPlayingSheetRegressionTest {
    @get:Rule val compose = createComposeRule()
    private var dismissals = 0
    private val expanded = mutableStateOf(true)

    private fun showPlayer() {
        val track = TrackItem(id = "fixture", title = "Offline fixture")
        val playback = PlaybackUiState(queue = PlaybackQueue(listOf(track), currentIndex = 0))
        val progress = MutableStateFlow(PlaybackProgressState())
        compose.setContent {
            BiliWaveTheme {
                // BW-039 moved vertical sheet drag + PredictiveBackHandler to PlayerOverlayHost;
                // mount the real unified production host so these tests exercise that path.
                PlayerOverlayHost(
                    expanded = expanded.value,
                    // Keep the layer mounted so a reset after the callback is observable.
                    onExpandedChange = { isExpanded -> if (!isExpanded) dismissals++ },
                    hasTrack = true,
                    backgroundContent = {},
                    miniPlayerContent = { _ -> },
                    fullPlayerContent = { sheetNestedScrollConnection, onCollapse ->
                        RegressionFullNowPlayingSheet(
                            playback = playback,
                            progressStateFlow = progress,
                            onDismiss = onCollapse,
                            sheetNestedScrollConnection = sheetNestedScrollConnection,
                        )
                    },
                )
            }
        }
        compose.waitForIdle()
    }

    // The outer pointer receiver stays fixed. This icon is inside the translated
    // layer. Read unclipped coordinates even when it has moved past the viewport.
    private fun markerY(): Float {
        val marker = compose.onNodeWithContentDescription("收起播放页", useUnmergedTree = true)
            .fetchSemanticsNode()
        return compose.runOnIdle { marker.layoutInfo.coordinates.positionInRoot().y }
    }

    private fun checkDrag(distanceDp: Int, dismiss: Boolean) {
        showPlayer()
        compose.mainClock.autoAdvance = false
        val root = compose.onRoot()
        val height = root.fetchSemanticsNode().size.height.toFloat()
        val distance = with(compose.density) { distanceDp.dp.toPx() }
        val baseline = markerY()
        fun frame(): Float {
            compose.mainClock.advanceTimeByFrame()
            return markerY() - baseline
        }
        val start = Offset(root.fetchSemanticsNode().size.width * 0.5f, height * 0.25f)
        var previous = 0f
        root.performTouchInput { down(start) }
        for (step in 1..20) {
            root.performTouchInput {
                moveTo(start + Offset(0f, distance * step / 20), delayMillis = 48)
            }
            val y = frame()
            assertTrue("drag $step: $previous -> $y", y >= previous - 0.5f)
            if (step >= 5) assertTrue("stalled at $step", y > previous)
            previous = y
        }
        assertTrue("drag travel $previous / $distance", previous in distance * 0.7f..distance + 1f)
        assertEquals(0, dismissals)
        root.performTouchInput {
            advanceEventTime(200)
            up()
        }
        var movingFrames = 0
        repeat(45) { index ->
            val y = frame()
            val delta = if (dismiss) y - previous else previous - y
            assertTrue("release $index: $previous -> $y", delta >= -0.5f && y >= -0.5f)
            if (delta > 0.5f) movingFrames++
            if (!dismiss || y < height - 1f) assertEquals(0, dismissals)
            previous = y
        }
        assertTrue("settled in $movingFrames moving frames", movingFrames >= 3)
        assertEquals(if (dismiss) height else 0f, previous, 1f)
        assertEquals(if (dismiss) 1 else 0, dismissals)
    }

    // PlayerOverlayHost uses a 30%-of-container positional threshold (274dp on the test device),
    // so the long drag must cross it; 168dp (the old standalone-sheet threshold) is only a rebound.
    @Test fun longDragDismissesWithoutSnapBack() = checkDrag(360, dismiss = true)

    @Test fun shortDragReboundsToOrigin() = checkDrag(72, dismiss = false)

    @Test
    fun lyricsBackReturnsToCoverBeforeDismiss() {
        showPlayer()
        val lyrics = compose.onAllNodesWithText("歌词").onFirst()
        val panel = compose.onNodeWithText("点击跳转")
        panel.assertDoesNotExist()
        lyrics.performClick()
        panel.assertIsDisplayed()
        compose.onNodeWithText("封面").performClick()
        panel.assertDoesNotExist()
        lyrics.performClick()
        panel.assertIsDisplayed()
        Espresso.pressBack()
        panel.assertDoesNotExist()
        assertEquals(0, dismissals)
        Espresso.pressBack()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }
}

class PlayerOverlayHostRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun liveLyricTeaserSurvivesReplacingFifteenLinesAtIndexElevenWithOneLine() {
        val track = TrackItem(id = "lyric_fixture", title = "Lyric fixture")
        val fifteen = (0 until 15).map { index ->
            LyricLineItem(timeSec = index.toDouble(), text = "line-$index")
        }
        val playback = mutableStateOf(
            PlaybackUiState(
                queue = PlaybackQueue(listOf(track), currentIndex = 0),
                lyrics = fifteen,
                lyricSource = "custom",
            ),
        )
        val progress = MutableStateFlow(PlaybackProgressState(activeLyricIndex = 11))
        compose.setContent {
            BiliWaveTheme {
                RegressionFullNowPlayingSheet(
                    playback = playback.value,
                    progressStateFlow = progress,
                    onDismiss = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("line-11").assertIsDisplayed()

        // R-1: save a 1-line custom LRC while the teaser is at lyric index 11. The outgoing
        // AnimatedContent fade slot must render its captured line, not re-index the shrunken list.
        playback.value = playback.value.copy(
            lyrics = listOf(LyricLineItem(timeSec = 0.0, text = "custom one line")),
        )
        compose.waitForIdle()
        compose.onNodeWithText("custom one line").assertIsDisplayed()

        playback.value = playback.value.copy(lyrics = emptyList())
        compose.waitForIdle()
        compose.onNodeWithText("轻点查看歌词").assertIsDisplayed()
    }

    @Test
    fun miniPlayerSwipeUpSettlesExpandedAndBackCollapsesToMiniPlayer() {
        val track = TrackItem(id = "swipe_fixture", title = "Swipe fixture")
        val playback = PlaybackUiState(queue = PlaybackQueue(listOf(track), currentIndex = 0))
        val progress = MutableStateFlow(PlaybackProgressState())
        val expanded = mutableStateOf(false)
        val changes = mutableListOf<Boolean>()
        compose.setContent {
            BiliWaveTheme {
                PlayerOverlayHost(
                    expanded = expanded.value,
                    onExpandedChange = { value ->
                        changes += value
                        expanded.value = value
                    },
                    hasTrack = true,
                    backgroundContent = {},
                    miniPlayerContent = { dragMod ->
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            MiniPlayerBar(
                                playback = playback,
                                progressStateFlow = progress,
                                onExpand = { expanded.value = true },
                                onTogglePlayPause = {},
                                onSkipNext = {},
                                onOpenQueue = {},
                                modifier = dragMod,
                            )
                        }
                    },
                    fullPlayerContent = { _, _ ->
                        Box(modifier = Modifier.fillMaxSize()) {
                            Text("Full player fixture")
                        }
                    },
                )
            }
        }
        compose.waitForIdle()
        assertEquals(false, expanded.value)

        val anchor = compose.onNodeWithText("Swipe fixture").fetchSemanticsNode().boundsInRoot
        val root = compose.onRoot()
        val rootHeight = root.fetchSemanticsNode().size.height.toFloat()
        val start = Offset(anchor.center.x, anchor.center.y)
        root.performTouchInput {
            down(start)
            for (step in 1..20) {
                moveTo(Offset(start.x, start.y - rootHeight * 0.6f * step / 20f), delayMillis = 16)
            }
            up()
        }
        compose.waitForIdle()

        // R-2: swipe-up must settle expanded=true (not leave it stuck false), so the
        // PredictiveBackHandler is live and Back collapses to the MiniPlayer.
        assertEquals(true, expanded.value)
        assertTrue(changes.contains(true))
        compose.onNodeWithText("Full player fixture").assertIsDisplayed()

        Espresso.pressBack()
        compose.waitForIdle()

        assertEquals(false, expanded.value)
        assertEquals(false, changes.last())
        compose.onNodeWithText("Swipe fixture").assertIsDisplayed()
    }

    @Test
    fun miniPlayerHorizontalSwipeStillSkipsTrackWithoutExpanding() {
        val track = TrackItem(id = "swipe_h_fixture", title = "Swipe fixture")
        val playback = PlaybackUiState(queue = PlaybackQueue(listOf(track), currentIndex = 0))
        val progress = MutableStateFlow(PlaybackProgressState())
        val expanded = mutableStateOf(false)
        var skips = 0
        compose.setContent {
            BiliWaveTheme {
                PlayerOverlayHost(
                    expanded = expanded.value,
                    onExpandedChange = { expanded.value = it },
                    hasTrack = true,
                    backgroundContent = {},
                    miniPlayerContent = { dragMod ->
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            MiniPlayerBar(
                                playback = playback,
                                progressStateFlow = progress,
                                onExpand = { expanded.value = true },
                                onTogglePlayPause = {},
                                onSkipNext = { skips++ },
                                onOpenQueue = {},
                                modifier = dragMod,
                            )
                        }
                    },
                    fullPlayerContent = { _, _ -> },
                )
            }
        }
        compose.waitForIdle()

        val anchor = compose.onNodeWithText("Swipe fixture").fetchSemanticsNode().boundsInRoot
        val root = compose.onRoot()
        val rootWidth = root.fetchSemanticsNode().size.width.toFloat()
        val start = Offset(anchor.center.x, anchor.center.y)
        root.performTouchInput {
            down(start)
            for (step in 1..20) {
                moveTo(Offset(start.x - rootWidth * 0.5f * step / 20f, start.y), delayMillis = 16)
            }
            up()
        }
        compose.waitForIdle()

        assertEquals(1, skips)
        assertEquals(false, expanded.value)
    }
}
