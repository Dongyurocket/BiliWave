package com.biliwave.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareUrlExtractorTest {

    @Test
    fun extractsFullBilibiliVideoUrlFromShareCopy() {
        val shared = "【Hi-Res无损】夜航星 现场版 https://www.bilibili.com/video/BV1GJ411x7h7?p=2，快来听！"
        assertEquals(
            "https://www.bilibili.com/video/BV1GJ411x7h7?p=2",
            ShareUrlExtractor.extract(shared),
        )
        assertEquals("BV1GJ411x7h7", ShareUrlExtractor.extractBvid(shared))
    }

    @Test
    fun extractsB23ShortLinkFromMobileShareText() {
        val shared = "【百万录音棚】晴天 https://b23.tv/AbCd123】"
        assertEquals("https://b23.tv/AbCd123", ShareUrlExtractor.extract(shared))
    }

    @Test
    fun normalizesBareBvidAndAvid() {
        assertEquals(
            "https://www.bilibili.com/video/BV17x411w7KC",
            ShareUrlExtractor.extract("帮我导入 BV17x411w7KC"),
        )
        assertEquals(
            "https://www.bilibili.com/video/av170001",
            ShareUrlExtractor.extract("老视频 AV170001"),
        )
    }

    @Test
    fun returnsNullForNonBilibiliText() {
        assertNull(ShareUrlExtractor.extract("https://example.com/music/123"))
        assertNull(ShareUrlExtractor.extract("   "))
        assertNull(ShareUrlExtractor.extract(null))
    }
}
