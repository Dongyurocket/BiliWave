package com.biliwave.android.ui

import com.biliwave.android.ui.components.NoticeTone
import com.biliwave.android.ui.components.ToastNoticePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToastBannerPolicyTest {

    @Test
    fun tieredDurationsMatchShortInfoSuccessAndLongerError() {
        assertEquals(1_600L, ToastNoticePolicy.durationMs(NoticeTone.INFO))
        assertEquals(1_600L, ToastNoticePolicy.durationMs(NoticeTone.SUCCESS))
        assertEquals(3_200L, ToastNoticePolicy.durationMs(NoticeTone.ERROR))
    }

    @Test
    fun monotonicIdReplacementResetsTimerEvenForIdenticalConsecutiveMessages() {
        val first = ToastNoticePolicy.createReplacement(null, "已加入播放队列", NoticeTone.SUCCESS)
        assertNotNull(first)
        assertEquals(1L, first!!.id)
        assertEquals("已加入播放队列", first.message)
        assertEquals(NoticeTone.SUCCESS, first.tone)

        // Rapid identical message gets a strictly higher ID so LaunchedEffect(notice.id) restarts timer
        val second = ToastNoticePolicy.createReplacement(first, "已加入播放队列", NoticeTone.SUCCESS)
        assertNotNull(second)
        assertEquals(2L, second!!.id)
        assertTrue(second.id > first.id)

        // Subsequent error notice immediately replaces previous pill with ERROR tone
        val third = ToastNoticePolicy.createReplacement(second, "网络超时，刷新失败", NoticeTone.ERROR)
        assertNotNull(third)
        assertEquals(3L, third!!.id)
        assertEquals(NoticeTone.ERROR, third.tone)

        // Blank strings are ignored
        assertNull(ToastNoticePolicy.createReplacement(third, "   "))
    }

    @Test
    fun toneInferenceClassifiesErrorsSuccessAndInfoAccurately() {
        assertEquals(NoticeTone.ERROR, ToastNoticePolicy.inferTone("加载曲库失败：网络错误"))
        assertEquals(NoticeTone.ERROR, ToastNoticePolicy.inferTone("无法打开链接，请检查浏览器应用"))
        assertEquals(NoticeTone.ERROR, ToastNoticePolicy.inferTone("歌单名称不能为空"))
        assertEquals(NoticeTone.ERROR, ToastNoticePolicy.inferTone("复制链接失败"))

        assertEquals(NoticeTone.SUCCESS, ToastNoticePolicy.inferTone("已复制授权链接"))
        assertEquals(NoticeTone.SUCCESS, ToastNoticePolicy.inferTone("已清理本地音频缓存"))
        assertEquals(NoticeTone.SUCCESS, ToastNoticePolicy.inferTone("B 站扫码登录成功"))

        assertEquals(NoticeTone.INFO, ToastNoticePolicy.inferTone("列表循环"))
        assertEquals(NoticeTone.INFO, ToastNoticePolicy.inferTone("当前列表已播放完毕"))
    }

    @Test
    fun levelZeroSilentRulesSuppressNoisySelfEvidentToasts() {
        assertFalse(ToastNoticePolicy.shouldEmitForPlaybackSpeedChange())
        assertFalse(ToastNoticePolicy.shouldEmitForSleepTimerChange())
        assertFalse(ToastNoticePolicy.shouldEmitForCacheLimitChange())
        assertFalse(ToastNoticePolicy.shouldEmitForDiscoverImport(autoPlay = true))
        assertTrue(ToastNoticePolicy.shouldEmitForDiscoverImport(autoPlay = false))
        assertFalse(ToastNoticePolicy.shouldEmitForPlayModeCycle(silent = true))
        assertTrue(ToastNoticePolicy.shouldEmitForPlayModeCycle(silent = false))
    }
}
