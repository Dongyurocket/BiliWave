package com.biliwave.android.core

import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uniffi.biliwave_ffi.FfiException

class UniffiCoreGatewayTest {

    private fun createGateway(throwingFallback: BiliWaveCoreGateway): UniffiCoreGateway {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        return UniffiCoreGateway(
            credentialStore = credStore,
            fallback = throwingFallback,
        )
    }

    @Test
    fun uniffiGatewayUnwrapsFfiExceptionDetailWithoutPrefix() = runTest {
        val rawDetail = "上游请求失败：请求错误"
        // Confirm generated UniFFI exception itself carries the "detail=" prefix
        val rawFfiError = FfiException.Core(rawDetail)
        assertEquals("detail=$rawDetail", rawFfiError.message)

        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val baseFallback = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val throwingGateway = object : BiliWaveCoreGateway by baseFallback {
            override suspend fun resolveAudioStream(trackId: String, forceRefresh: Boolean): ResolvedStream {
                throw FfiException.Core(rawDetail)
            }
        }
        val gateway = createGateway(throwingGateway)

        // 1. Direct synchronous unwrap path (used by native Rust FFI calls)
        try {
            gateway.runUnwrapped {
                throw FfiException.Core(rawDetail)
            }
            fail("Expected BiliWaveCoreException to be thrown")
        } catch (err: BiliWaveCoreException) {
            assertEquals(rawDetail, err.message)
            assertFalse("Message must not leak detail= prefix", err.message.orEmpty().contains("detail="))
            assertTrue(err.cause is FfiException.Core)
        }

        // 2. End-to-end suspend gateway call path via withNativeOrFallback
        try {
            gateway.resolveAudioStream("tr_zero_cid", forceRefresh = true)
            fail("Expected BiliWaveCoreException to be thrown")
        } catch (err: BiliWaveCoreException) {
            assertEquals(rawDetail, err.message)
            assertFalse("Message must not leak detail= prefix", err.message.orEmpty().contains("detail="))
            assertTrue(err.cause is FfiException.Core)
        }
    }

    @Test
    fun candidateSavePayloadPreservesBilingualLines() {
        val candidate = LyricSearchResult(
            id = "netease:42",
            title = "夜航星",
            artist = "不才",
            source = "网易云音乐",
            lineCount = 2,
            hasTrans = true,
            lines = listOf(
                LyricLineItem(timeSec = 1.5, text = "原句歌词", trans = "Translated line"),
                LyricLineItem(timeSec = 5.0, text = "第二句", trans = ""),
            ),
        )
        val payload = UniffiCoreGateway.buildCandidateSavePayload(candidate)
        assertTrue(payload.contains("\"lines\""))
        assertTrue(payload.contains("原句歌词"))
        assertTrue(payload.contains("Translated line"))
        assertTrue(payload.contains("网易云音乐"))
    }

    @Test
    fun authRejectionClassifierDistinguishesInvalidCookieFromOffline() {
        assertTrue(UniffiCoreGateway.isAuthRejectionMessage("账号未登录 (-101)"))
        assertTrue(UniffiCoreGateway.isAuthRejectionMessage("Cookie 已失效，请重新登录"))
        assertFalse(UniffiCoreGateway.isAuthRejectionMessage("dns error: failed to lookup address"))
        assertTrue(UniffiCoreGateway.isNetworkUnreachableMessage("dns error: failed to lookup address"))
        assertTrue(UniffiCoreGateway.isNetworkUnreachableMessage("connection timed out"))
    }

    @Test
    fun updatePlaylistPayloadJsonMatchesRustFfiWireContract() {
        // Legacy trackIds-only update uses plain JSON array
        assertEquals(
            """["tr_1","tr_2"]""",
            UniffiCoreGateway.buildUpdatePlaylistPayloadJson(
                trackIds = listOf("tr_1", "tr_2"),
                defaultPlayMode = null,
                updateDefaultPlayMode = false,
            ),
        )
        // Name-only update sends null payload
        assertNull(
            UniffiCoreGateway.buildUpdatePlaylistPayloadJson(
                trackIds = null,
                defaultPlayMode = null,
                updateDefaultPlayMode = false,
            ),
        )
        // Setting defaultPlayMode uses patch object with canonical wire value (sequence -> list_loop)
        assertEquals(
            """{"defaultPlayMode":"list_loop"}""",
            UniffiCoreGateway.buildUpdatePlaylistPayloadJson(
                trackIds = null,
                defaultPlayMode = "sequence",
                updateDefaultPlayMode = true,
            ),
        )
        // Explicit clear emits {"defaultPlayMode":null}
        assertEquals(
            """{"defaultPlayMode":null}""",
            UniffiCoreGateway.buildUpdatePlaylistPayloadJson(
                trackIds = null,
                defaultPlayMode = null,
                updateDefaultPlayMode = true,
            ),
        )
        assertEquals(
            """{"trackIds":["tr_a"],"defaultPlayMode":"order_once"}""",
            UniffiCoreGateway.buildUpdatePlaylistPayloadJson(
                trackIds = listOf("tr_a"),
                defaultPlayMode = "order_once",
                updateDefaultPlayMode = true,
            ),
        )
    }
}
