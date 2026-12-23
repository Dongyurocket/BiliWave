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
    fun extractsB23ShortLinkWithHyphensAndUnderscores() {
        val shared = "分享好歌 https://b23.tv/aB_12-cD?share_medium=android_i，快听！"
        assertEquals(
            "https://b23.tv/aB_12-cD?share_medium=android_i",
            ShareUrlExtractor.extract(shared),
        )
        assertEquals(
            "https://b23.tv/xY-9_z0",
            ShareUrlExtractor.extract("点开 https://b23.tv/xY-9_z0）"),
        )
    }

    @Test
    fun extractsBili2233ShortLinkFromShareText() {
        val shared = "【现场版】星海 https://bili2233.cn/Xy_99-ab。"
        assertEquals(
            "https://bili2233.cn/Xy_99-ab",
            ShareUrlExtractor.extract(shared),
        )
        assertEquals(
            "https://www.bili2233.cn/mN_01-PQ?share_source=copy_web",
            ShareUrlExtractor.extract("链接：https://www.bili2233.cn/mN_01-PQ?share_source=copy_web】"),
        )
    }

    @Test
    fun extractsBilibiliListCollectionUrl() {
        val desktopList = "收藏播单 https://www.bilibili.com/list/123456?sid=7890&desc=1)"
        assertEquals(
            "https://www.bilibili.com/list/123456?sid=7890&desc=1",
            ShareUrlExtractor.extract(desktopList),
        )
        val mobileList = "合集 https://m.bilibili.com/list/ml998877?oid=12345，推荐"
        assertEquals(
            "https://m.bilibili.com/list/ml998877?oid=12345",
            ShareUrlExtractor.extract(mobileList),
        )
    }

    @Test
    fun returnsNullForNonBilibiliText() {
        assertNull(ShareUrlExtractor.extract("https://example.com/music/123"))
        assertNull(ShareUrlExtractor.extract("https://evil-bili2233.cn/abc_123"))
        assertNull(ShareUrlExtractor.extract("https://notb23.tv/abc-123"))
        assertNull(ShareUrlExtractor.extract("   "))
        assertNull(ShareUrlExtractor.extract(null))
    }
}
