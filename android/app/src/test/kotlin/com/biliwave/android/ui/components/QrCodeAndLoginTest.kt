package com.biliwave.android.ui.components

import com.biliwave.android.core.BiliUserInfo
import com.biliwave.android.core.QrLoginState
import com.biliwave.android.core.QrLoginStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeAndLoginTest {

    @Test
    fun qrCodeEncoder_encodesBilibiliLoginUrlIntoValidSquareMatrix() {
        val url = "https://passport.bilibili.com/h5-app/passport/login/scan?navhide=1&qrcode_key=0123456789abcdef0123456789abcdef&from=main-fe-header"
        val matrix = QrCodeEncoder.encodeQrMatrix(url)

        assertNotNull("QR matrix should be generated for Bilibili login URL", matrix)
        val m = matrix!!
        assertEquals("QR matrix must be square", m.width, m.height)
        assertTrue("QR matrix must be at least 21x21 + margin", m.width >= 25)
        assertTrue("QR matrix must contain dark modules", m.darkModuleCount() > 0)
        assertTrue("QR matrix must contain light modules", m.lightModuleCount() > 0)
        // Outer quiet-zone corner (margin = 2) should be light
        assertFalse("Quiet zone corner should be white", m[0, 0])
    }

    @Test
    fun qrCodeEncoder_handlesBlankStringsSafely() {
        assertNull(QrCodeEncoder.encodeQrMatrix(""))
        assertNull(QrCodeEncoder.encodeQrMatrix("   \t\n  "))
    }

    @Test
    fun qrLoginState_mergePollResultPreservesQrUrlAndKeyAcrossTransitions() {
        val originalUrl = "https://passport.bilibili.com/h5-app/passport/login/scan?qrcode_key=test_key_v201"
        val initial = QrLoginState(
            status = QrLoginStatus.PENDING,
            qrKey = "test_key_v201",
            qrUrl = originalUrl,
            message = "请使用哔哩哔哩 App 扫描二维码",
        )
        assertTrue(initial.isPollingActive)
        assertFalse(initial.isRetryableFailure)

        // Poll 1: SCANNED response with blank qrUrl and blank qrKey
        val afterScan = initial.mergePollResult(
            QrLoginState(
                status = QrLoginStatus.SCANNED,
                qrKey = "",
                qrUrl = "",
                message = "已扫码，请在手机上确认",
            ),
        )
        assertEquals(QrLoginStatus.SCANNED, afterScan.status)
        assertEquals("test_key_v201", afterScan.qrKey)
        assertEquals(originalUrl, afterScan.qrUrl)
        assertTrue(afterScan.isPollingActive)

        // Poll 2: CONFIRMED response with user info and blank qrUrl
        val user = BiliUserInfo(mid = 123456L, uname = "测试用户")
        val afterConfirm = afterScan.mergePollResult(
            QrLoginState(
                status = QrLoginStatus.CONFIRMED,
                qrKey = "test_key_v201",
                qrUrl = "",
                message = "登录成功",
                user = user,
            ),
        )
        assertEquals(QrLoginStatus.CONFIRMED, afterConfirm.status)
        assertEquals("test_key_v201", afterConfirm.qrKey)
        assertEquals(originalUrl, afterConfirm.qrUrl)
        assertEquals(user, afterConfirm.user)
        assertFalse(afterConfirm.isPollingActive)
        assertFalse(afterConfirm.isRetryableFailure)

        // Poll 3: EXPIRED marks retryable failure while still preserving qrKey/qrUrl
        val afterExpire = initial.mergePollResult(
            QrLoginState(
                status = QrLoginStatus.EXPIRED,
                qrKey = "",
                qrUrl = "",
                message = "二维码已过期",
            ),
        )
        assertFalse(afterExpire.isPollingActive)
        assertTrue(afterExpire.isRetryableFailure)
        assertEquals(originalUrl, afterExpire.qrUrl)
    }
}
