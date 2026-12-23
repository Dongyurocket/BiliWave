package com.biliwave.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.biliwave.android.core.TrackItem
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.lang.reflect.Proxy
import java.util.Locale

@OptIn(UnstableApi::class)
class Batch3PlaybackAndCacheTest {

    @Test
    fun partialCacheSpansCountInDiskStatsButAreNeverMarkedFullyCached() {
        val entries = listOf(
            // Partial 2s stream: 128 KB of 4 MB -> must NOT enter fullyCachedKeys (AU-02)
            MediaCacheManager.CacheEntryInspection(
                key = "bw_track_partial",
                cachedBytes = 128_000L,
                contentLength = 4_000_000L,
            ),
            // Unknown content length (-1L) -> must NOT enter fullyCachedKeys (AU-02)
            MediaCacheManager.CacheEntryInspection(
                key = "bw_track_unknown_len",
                cachedBytes = 500_000L,
                contentLength = -1L,
            ),
            // Complete track on disk -> MUST enter fullyCachedKeys
            MediaCacheManager.CacheEntryInspection(
                key = "bw_track_complete",
                cachedBytes = 3_500_000L,
                contentLength = 3_500_000L,
            ),
        )

        val inventory = MediaCacheManager.aggregateCacheEntries(entries)
        assertEquals(3, inventory.stats.cachedCount)
        assertEquals(128_000L + 500_000L + 3_500_000L, inventory.stats.cachedBytes)
        assertEquals(setOf("bw_track_complete"), inventory.fullyCachedKeys)
        assertFalse(MediaCacheManager.isFullyCached(128_000L, 4_000_000L))
        assertFalse(MediaCacheManager.isFullyCached(500_000L, -1L))
        assertTrue(MediaCacheManager.isFullyCached(3_500_000L, 3_500_000L))
    }

    @Test
    fun orderOnceForwardingPlayerClampsNextAndPrevWithoutWrapAround() {
        var repeatMode = Player.REPEAT_MODE_OFF
        var currentIndex = 2
        val itemCount = 3
        var currentPos = 1_000L
        val calls = mutableListOf<String>()

        val fakeBase = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getMediaItemCount" -> itemCount
                "getCurrentMediaItemIndex" -> currentIndex
                "getRepeatMode" -> repeatMode
                "getCurrentPosition" -> currentPos
                "hasNextMediaItem" -> currentIndex < itemCount - 1
                "hasPreviousMediaItem" -> currentIndex > 0
                "getAvailableCommands" -> Player.Commands.EMPTY
                "isCommandAvailable" -> false
                "seekToNextMediaItem" -> {
                    calls += "super.seekToNextMediaItem"
                    currentIndex++
                    Unit
                }
                "seekToPreviousMediaItem" -> {
                    calls += "super.seekToPreviousMediaItem"
                    currentIndex--
                    Unit
                }
                "seekTo" -> {
                    if (args != null && args.size == 2) {
                        calls += "seekTo(${args[0]},${args[1]})"
                        currentIndex = args[0] as Int
                        currentPos = args[1] as Long
                    } else if (args != null && args.size == 1) {
                        calls += "seekTo(${args[0]})"
                        currentPos = args[0] as Long
                    }
                    Unit
                }
                else -> error("Unexpected Player call: ${method.name}")
            }
        } as Player

        val forwarding = BiliWavePlaybackService.QueueAwareForwardingPlayer(fakeBase)

        // AU-03: In REPEAT_MODE_OFF (ORDER_ONCE) at last track (index 2 of 3)
        assertFalse(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertFalse(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))

        forwarding.seekToNextMediaItem()
        assertEquals("Next on last track in ORDER_ONCE must be a no-op (no wrap)", 2, currentIndex)
        assertTrue(calls.isEmpty())

        // Move to index 0 in ORDER_ONCE
        currentIndex = 0
        currentPos = 1_500L
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertFalse(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))

        forwarding.seekToPreviousMediaItem()
        assertEquals("Prev on index 0 in ORDER_ONCE must NOT wrap to last track", 0, currentIndex)
        assertEquals(listOf("seekTo(0)"), calls)

        // Switch to REPEAT_MODE_ALL -> wrap-around works again
        calls.clear()
        repeatMode = Player.REPEAT_MODE_ALL
        currentIndex = 2
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        forwarding.seekToNextMediaItem()
        assertEquals(listOf("seekTo(0,0)"), calls)
    }

    @Test
    fun backupUrlsFallbackRetriesOn403_404_410AndStopsOnNonRetryableError() {
        val tried = mutableListOf<String>()
        val result = BiliHttpDataSourceFactory.openWithBackupFallback(
            primaryUrl = "https://cdn1.bilivideo.com/a.m4s",
            backupUrls = listOf("https://cdn2.bilivideo.com/a.m4s", "https://cdn3.bilivideo.com/a.m4s"),
            statusCodeExtractor = { (it as? FakeHttpStatusException)?.statusCode },
        ) { url ->
            tried += url
            when (url) {
                "https://cdn1.bilivideo.com/a.m4s" -> throw FakeHttpStatusException(403)
                "https://cdn2.bilivideo.com/a.m4s" -> throw FakeHttpStatusException(404)
                else -> 12345L
            }
        }
        assertEquals(12345L, result)
        assertEquals(
            listOf(
                "https://cdn1.bilivideo.com/a.m4s",
                "https://cdn2.bilivideo.com/a.m4s",
                "https://cdn3.bilivideo.com/a.m4s",
            ),
            tried,
        )

        // Non-403/404/410 error (e.g. HTTP 500) surfaces immediately without iterating backups
        val tried500 = mutableListOf<String>()
        try {
            BiliHttpDataSourceFactory.openWithBackupFallback(
                primaryUrl = "https://cdn1.bilivideo.com/a.m4s",
                backupUrls = listOf("https://cdn2.bilivideo.com/a.m4s"),
                statusCodeExtractor = { (it as? FakeHttpStatusException)?.statusCode },
            ) { url ->
                tried500 += url
                throw FakeHttpStatusException(500)
            }
            fail("Expected HTTP 500 exception")
        } catch (err: FakeHttpStatusException) {
            assertEquals(500, err.statusCode)
            assertEquals(listOf("https://cdn1.bilivideo.com/a.m4s"), tried500)
        }
    }

    @Test
    fun runBlockingWithResolveTimeoutMapsTimeoutToInterruptedIoException() {
        try {
            BiliHttpDataSourceFactory.runBlockingWithResolveTimeout(timeoutMs = 50L) {
                delay(500L)
                "unreachable"
            }
            fail("Expected InterruptedIOException on stream resolve timeout")
        } catch (err: InterruptedIOException) {
            assertTrue(err.message.orEmpty().contains("超时"))
        }
    }

    @Test
    fun pauseForceFlushPersistsWithinFiveSecondThrottleWindow() {
        val backend = InMemoryProgressBackend()
        val store = CollectionProgressStore(backend = backend, throttleIntervalMs = 5_000L)
        val track = TrackItem(id = "tr_book1", bvid = "BV1BOOK", cid = 1L, page = 1, title = "Ch1", duration = 900L)

        // Periodic tick at t = 10_000ms writes position 30s
        store.recordProgress("bvid:BV1BOOK", track, positionMs = 30_000L, durationMs = 900_000L, force = false, nowMs = 10_000L)
        assertEquals(30_000L, store.getProgress("bvid:BV1BOOK")?.lastPositionMs)
        assertEquals(1, backend.writeCount)

        // Unforced tick at t = 12_000ms (2s later) is throttled
        store.recordProgress("bvid:BV1BOOK", track, positionMs = 32_000L, durationMs = 900_000L, force = false, nowMs = 12_000L)
        assertEquals(30_000L, store.getProgress("bvid:BV1BOOK")?.lastPositionMs)
        assertEquals(1, backend.writeCount)

        // AU-06: Pause force-flush at t = 12_500ms bypasses throttle and persists 32.5s immediately
        store.recordProgress("bvid:BV1BOOK", track, positionMs = 32_500L, durationMs = 900_000L, force = true, nowMs = 12_500L)
        assertEquals(32_500L, store.getProgress("bvid:BV1BOOK")?.lastPositionMs)
        assertEquals(2, backend.writeCount)
    }

    @Test
    fun sleepTimerBadgeLabelUsesUsLocaleDigits() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale("ar", "EG"))
            val label = SleepTimerState(SleepTimerOption.MIN_15, remainingSec = 125).badgeLabel()
            assertEquals("02:05", label)
        } finally {
            Locale.setDefault(original)
        }
    }

    private class FakeHttpStatusException(val statusCode: Int) : IOException("HTTP $statusCode")
}
