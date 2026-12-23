package com.biliwave.android.playback

import com.biliwave.android.ui.theme.AppThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliImageHeadersAndThemeTest {

    @Test
    fun normalizeImageUrlUpgradesBilibiliHttpAndProtocolRelativeUrls() {
        assertNull(BiliImageHeaders.normalizeImageUrl(null))
        assertNull(BiliImageHeaders.normalizeImageUrl("   "))

        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc123.jpg",
            BiliImageHeaders.normalizeImageUrl("http://i0.hdslb.com/bfs/archive/abc123.jpg"),
        )
        assertEquals(
            "https://i1.hdslb.com/bfs/face/avatar.jpg",
            BiliImageHeaders.normalizeImageUrl("//i1.hdslb.com/bfs/face/avatar.jpg"),
        )
        assertEquals(
            "https://i2.hdslb.com/bfs/archive/cover.png",
            BiliImageHeaders.normalizeImageUrl("  https://i2.hdslb.com/bfs/archive/cover.png  "),
        )
        // Non-Bilibili http URL is left untouched (only Bilibili domains forced to https)
        assertEquals(
            "http://example.com/local.jpg",
            BiliImageHeaders.normalizeImageUrl("http://example.com/local.jpg"),
        )
    }

    @Test
    fun isBiliImageHostMatchesTrustedDomainsOnly() {
        assertTrue(BiliImageHeaders.isBiliImageHost("i0.hdslb.com"))
        assertTrue(BiliImageHeaders.isBiliImageHost("hdslb.com"))
        assertTrue(BiliImageHeaders.isBiliImageHost("archive.biliimg.com"))
        assertTrue(BiliImageHeaders.isBiliImageHost("www.bilibili.com"))

        assertFalse(BiliImageHeaders.isBiliImageHost("not-hdslb.com"))
        assertFalse(BiliImageHeaders.isBiliImageHost("evil.example.com"))
        assertFalse(BiliImageHeaders.isBiliImageHost(""))
        assertFalse(BiliImageHeaders.isBiliImageHost(null))
    }

    @Test
    fun appThemeModeRoundTripsWireValues() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromWire("system"))
        assertEquals(AppThemeMode.DARK, AppThemeMode.fromWire("dark"))
        assertEquals(AppThemeMode.LIGHT, AppThemeMode.fromWire("LIGHT"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromWire(null))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromWire("unexpected"))
    }

    @Test
    fun normalizeImageUrlWithDimensionsSnapsToWebpBucketsForBiliCdnHosts() {
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc123.jpg@160w_160h_1c.webp",
            BiliImageHeaders.normalizeImageUrl("http://i0.hdslb.com/bfs/archive/abc123.jpg", 96),
        )
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc123.jpg@160w_160h_1c.webp",
            BiliImageHeaders.normalizeImageUrl("https://i0.hdslb.com/bfs/archive/abc123.jpg", 160),
        )
        assertEquals(
            "https://i1.hdslb.com/bfs/face/avatar.png@320w_320h_1c.webp",
            BiliImageHeaders.normalizeImageUrl("//i1.hdslb.com/bfs/face/avatar.png", 161),
        )
        assertEquals(
            "https://archive.biliimg.com/bfs/archive/cover.jpeg@480w_320h_1c.webp",
            BiliImageHeaders.normalizeImageUrl("https://archive.biliimg.com/bfs/archive/cover.jpeg", 400, 260),
        )
        assertEquals(
            "https://i2.hdslb.com/bfs/archive/cover.webp@640w_640h_1c.webp",
            BiliImageHeaders.normalizeImageUrl("https://i2.hdslb.com/bfs/archive/cover.webp", 520),
        )
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/large.jpg@720w_720h_1c.webp",
            BiliImageHeaders.normalizeImageUrl("https://i0.hdslb.com/bfs/archive/large.jpg", 1080),
        )
    }

    @Test
    fun normalizeImageUrlWithDimensionsSkipsAlreadyResizedNonBiliAndInvalidInputs() {
        // Already contains '@' resize suffix -> must not append twice
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc123.jpg@320w_320h_1c.webp",
            BiliImageHeaders.normalizeImageUrl(
                "https://i0.hdslb.com/bfs/archive/abc123.jpg@320w_320h_1c.webp",
                640,
            ),
        )
        // Non-hdslb / non-biliimg host -> passthrough unchanged
        assertEquals(
            "https://example.com/artwork/cover.jpg",
            BiliImageHeaders.normalizeImageUrl("https://example.com/artwork/cover.jpg", 320),
        )
        assertEquals(
            "http://example.com/local.jpg",
            BiliImageHeaders.normalizeImageUrl("http://example.com/local.jpg", 320),
        )
        assertEquals(
            "https://www.bilibili.com/cover.jpg",
            BiliImageHeaders.normalizeImageUrl("https://www.bilibili.com/cover.jpg", 320),
        )
        // Non-positive dimensions -> normalized URL without suffix
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc123.jpg",
            BiliImageHeaders.normalizeImageUrl("http://i0.hdslb.com/bfs/archive/abc123.jpg", 0),
        )
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc123.jpg",
            BiliImageHeaders.normalizeImageUrl("https://i0.hdslb.com/bfs/archive/abc123.jpg", 320, -1),
        )
        // GIF animation or signed query URL -> left untouched
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/animated.gif",
            BiliImageHeaders.normalizeImageUrl("https://i0.hdslb.com/bfs/archive/animated.gif", 320),
        )
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/abc.jpg?token=1",
            BiliImageHeaders.normalizeImageUrl("https://i0.hdslb.com/bfs/archive/abc.jpg?token=1", 320),
        )
        assertNull(BiliImageHeaders.normalizeImageUrl(null, 320))
        assertNull(BiliImageHeaders.normalizeImageUrl("   ", 320))
    }

    @Test
    fun createBiliOkHttpClientConfiguresHighConcurrencyDispatcher() {
        val client = BiliImageHeaders.createBiliOkHttpClient()
        assertEquals(64, client.dispatcher.maxRequests)
        assertEquals(12, client.dispatcher.maxRequestsPerHost)
    }
}
