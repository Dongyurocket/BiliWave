package com.biliwave.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertNull(ShareUrlExtractor.extract("https://evil-b22.top/abc123"))
        assertNull(ShareUrlExtractor.extract("https://evil-space.bilibili.com/123/favlist?fid=456"))
        assertNull(ShareUrlExtractor.extract("   "))
        assertNull(ShareUrlExtractor.extract(null))
    }

    @Test
    fun extractsSpaceCollectionFavlistSeriesMedialistAndB22TopUrls() {
        val cases = listOf(
            "追更合集 https://space.bilibili.com/123456/favlist?fid=9988&ftype=collect&ctype=21】" to
                "https://space.bilibili.com/123456/favlist?fid=9988&ftype=collect&ctype=21",
            "收藏夹 https://space.bilibili.com/123456/favlist?fid=1001，" to
                "https://space.bilibili.com/123456/favlist?fid=1001",
            "合集详情 https://space.bilibili.com/123456/channel/collectiondetail?sid=67890）" to
                "https://space.bilibili.com/123456/channel/collectiondetail?sid=67890",
            "系列详情 https://space.bilibili.com/123456/channel/seriesdetail?sid=54321。" to
                "https://space.bilibili.com/123456/channel/seriesdetail?sid=54321",
            "列表路径 https://space.bilibili.com/123456/lists/67890?type=season；" to
                "https://space.bilibili.com/123456/lists/67890?type=season",
            "列表参数 https://space.bilibili.com/123456/lists?sid=54321&type=series》" to
                "https://space.bilibili.com/123456/lists?sid=54321&type=series",
            "媒体列表 https://www.bilibili.com/medialist/detail/ml123456?type=2" to
                "https://www.bilibili.com/medialist/detail/ml123456?type=2",
            "播单播放 https://m.bilibili.com/medialist/play/12345?business=space_collection&business_id=99" to
                "https://m.bilibili.com/medialist/play/12345?business=space_collection&business_id=99",
        )
        for ((input, expected) in cases) {
            assertEquals(expected, ShareUrlExtractor.extract(input))
            assertEquals(expected, ShareUrlExtractor.extractFirstBilibiliUrl(input))
            assertEquals(expected, ShareUrlExtractor.extractInputForResolve(input))
            assertTrue("Expected collection URL: $expected", ShareUrlExtractor.isCollectionUrl(expected))
            assertFalse(ShareUrlExtractor.isMultiLineBatchInput(input))
        }

        val b22 = "分享 https://b22.top/AbCd_12-3?share_source=copy_web】"
        assertEquals("https://b22.top/AbCd_12-3?share_source=copy_web", ShareUrlExtractor.extract(b22))
        assertFalse(ShareUrlExtractor.isCollectionUrl(b22))
    }

    @Test
    fun extractInputForResolvePreservesMultiLineBatchAndDeduplicatesRepeatedTokens() {
        val multiLine = """
            第一首 https://www.bilibili.com/video/BV1GJ411x7h7?p=1
            第二首 https://b22.top/AbCd123
            第三首 BV17x411w7KC
            第四首 AV170001
        """.trimIndent()

        assertTrue(ShareUrlExtractor.isMultiLineBatchInput(multiLine))
        assertEquals(
            listOf(
                "https://www.bilibili.com/video/BV1GJ411x7h7?p=1",
                "https://b22.top/AbCd123",
                "BV17x411w7KC",
                "av170001",
            ).joinToString("\n"),
            ShareUrlExtractor.extractInputForResolve(multiLine),
        )

        // Same BV repeated in share title + URL must NOT trigger batch mode
        val duplicateBv = "推荐 BV1GJ411x7h7 链接 https://www.bilibili.com/video/BV1GJ411x7h7"
        assertFalse(ShareUrlExtractor.isMultiLineBatchInput(duplicateBv))
        assertEquals(
            "https://www.bilibili.com/video/BV1GJ411x7h7",
            ShareUrlExtractor.extractInputForResolve(duplicateBv),
        )

        // Distinct ?p= pages on the same BV stay separate in batch mode
        val multiPageBatch = "BV1GJ411x7h7?p=1\nBV1GJ411x7h7?p=2"
        assertTrue(ShareUrlExtractor.isMultiLineBatchInput(multiPageBatch))
        assertEquals("BV1GJ411x7h7?p=1\nBV1GJ411x7h7?p=2", ShareUrlExtractor.extractInputForResolve(multiPageBatch))

        // Mixed Bilibili link + unrelated external link stays single-video
        val withUnrelated = "视频 https://www.bilibili.com/video/BV1GJ411x7h7 官网 https://example.com"
        assertFalse(ShareUrlExtractor.isMultiLineBatchInput(withUnrelated))
        assertEquals(
            "https://www.bilibili.com/video/BV1GJ411x7h7",
            ShareUrlExtractor.extractInputForResolve(withUnrelated),
        )
    }
}
