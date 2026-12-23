package com.biliwave.android.core

import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.CredentialStore
import com.biliwave.android.security.InMemoryAesGcmCipherBackend
import com.biliwave.android.security.InMemoryEncryptedStorage
import com.biliwave.android.ui.components.QrCodeEncoder
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uniffi.biliwave_ffi.BiliWaveFfiCoreInterface
import uniffi.biliwave_ffi.FfiException
import java.lang.reflect.Proxy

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
        assertFalse(UniffiCoreGateway.isAuthRejectionMessage("[network timeout] request timed out"))
        assertTrue(UniffiCoreGateway.isNetworkUnreachableMessage("dns error: failed to lookup address"))
        assertTrue(UniffiCoreGateway.isNetworkUnreachableMessage("connection timed out"))
        // LD-05: Wave 1 structured [network ...] markers
        assertTrue(UniffiCoreGateway.isNetworkUnreachableMessage("[network timeout] error sending request"))
        assertTrue(UniffiCoreGateway.isNetworkUnreachableMessage("[network connect failed] tcp connect error"))
        assertTrue(UniffiCoreGateway.isNetworkUnreachableMessage("[network error] connection reset"))
        // LD-05: HTTP 412 / 429 / -352 / -412 risk control must NOT be misclassified as offline
        assertFalse(UniffiCoreGateway.isNetworkUnreachableMessage("HTTP 412 Precondition Failed"))
        assertFalse(UniffiCoreGateway.isNetworkUnreachableMessage("HTTP 429 Too Many Requests"))
        assertFalse(UniffiCoreGateway.isNetworkUnreachableMessage("B 站风控拦截 (-352)"))
        assertFalse(UniffiCoreGateway.isNetworkUnreachableMessage("请求过于频繁 (-412)"))
    }

    @Test
    fun parseCookieLoginInputHandlesRawTokenPrefixedAndFullHeaderWithoutDoublePrefix() {
        // 1. Raw SESSDATA token
        val raw = UniffiCoreGateway.parseCookieLoginInput("abc%2C123%2C456")
        assertEquals("abc%2C123%2C456", raw.sessdata)
        assertEquals("", raw.biliJct)
        assertEquals("", raw.dedeUserId)
        assertEquals("SESSDATA=abc%2C123%2C456", raw.rawCookieHeader)

        // 2. SESSDATA=... prefixed paste
        val prefixed = UniffiCoreGateway.parseCookieLoginInput("SESSDATA=abc%2C123%2C456")
        assertEquals("abc%2C123%2C456", prefixed.sessdata)
        assertEquals("SESSDATA=abc%2C123%2C456", prefixed.rawCookieHeader)
        assertFalse(prefixed.rawCookieHeader.contains("SESSDATA=SESSDATA="))

        // 3. Full Cookie: header paste with extra fields
        val full = UniffiCoreGateway.parseCookieLoginInput(
            "Cookie: buvid3=TESTBUVID; SESSDATA=tok%2C999; bili_jct=csrf_123; DedeUserID=887766",
        )
        assertEquals("tok%2C999", full.sessdata)
        assertEquals("csrf_123", full.biliJct)
        assertEquals("887766", full.dedeUserId)
        assertEquals("SESSDATA=tok%2C999; bili_jct=csrf_123; DedeUserID=887766", full.rawCookieHeader)

        // 4. Explicit secondary fields override parsed values and strip accidental key prefixes
        val overridden = UniffiCoreGateway.parseCookieLoginInput(
            sessdataInput = "SESSDATA=tok_a; bili_jct=old_jct",
            biliJctInput = "bili_jct=new_jct",
            dedeUserIdInput = "DedeUserID=12345",
        )
        assertEquals("tok_a", overridden.sessdata)
        assertEquals("new_jct", overridden.biliJct)
        assertEquals("12345", overridden.dedeUserId)

        // 5. Cookie header missing SESSDATA fails cleanly
        try {
            UniffiCoreGateway.parseCookieLoginInput("Cookie: buvid3=only_buvid; bili_jct=abc")
            fail("Expected BiliWaveCoreException when SESSDATA is absent")
        } catch (err: BiliWaveCoreException) {
            assertTrue(err.message.orEmpty().contains("SESSDATA"))
        }
    }

    @Test
    fun loginWithCookiePersistsOnlyNormalizedRustCredentialsAndDeletesStaleKeysOnAccountSwitch() = runTest {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        // Seed previous account credentials including bili_jct and DedeUserID
        credStore.save(CredentialStore.KEY_SESSDATA, "old_account_sess")
        credStore.save(CredentialStore.KEY_BILI_JCT, "old_account_jct")
        credStore.save(CredentialStore.KEY_DEDE_USER_ID, "10001")

        var capturedCookieInput = ""
        val fakeNative = fakeFfiCore { method, args ->
            when (method) {
                "coreVersion" -> "biliwave-core 2.5.0 (test)"
                "setCredentials" -> Unit
                "loginWithCookieJson" -> {
                    capturedCookieInput = args[0] as String
                    // Simulate Rust returning normalized credentials where biliJct is empty for new account
                    """
                    {
                      "hasCookie": true,
                      "dedeUserId": "20002",
                      "sessdata": "normalized_sess%2C20002",
                      "biliJct": "",
                      "user": { "mid": 20002, "uname": "NewUser" }
                    }
                    """.trimIndent()
                }
                else -> error("Unexpected FFI call: $method")
            }
        }

        val fallback = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false)
        val gateway = UniffiCoreGateway(
            credentialStore = credStore,
            fallback = fallback,
            allowFallbackOnNativeFailure = false,
            nativeCoreFactory = { _, _ -> fakeNative },
        )
        gateway.initPaths("/tmp/data", "/tmp/cache")
        assertTrue(gateway.isUsingNativeCore())

        val settings = gateway.loginWithCookie(
            sessdata = "Cookie: SESSDATA=raw_sess%2C20002; DedeUserID=20002",
            biliJct = "",
            dedeUserId = "",
        )
        assertEquals("SESSDATA=raw_sess%2C20002; DedeUserID=20002", capturedCookieInput)
        assertTrue(settings.hasCookie)
        assertEquals("NewUser", settings.user?.uname)

        // LD-02 & LD-06(b): Keystore stores ONLY normalized values and deleted stale bili_jct!
        assertEquals("normalized_sess%2C20002", credStore.load(CredentialStore.KEY_SESSDATA))
        assertNull("Stale bili_jct from previous account must be deleted", credStore.load(CredentialStore.KEY_BILI_JCT))
        assertEquals("20002", credStore.load(CredentialStore.KEY_DEDE_USER_ID))
    }

    @Test
    fun initPathsSeparatesNativeCoreConstructionFromKeystoreFailureAndRefusesProdFallback() {
        val throwingCredStore = object : CredentialStore {
            override fun load(key: String): String? = throw SecurityException("Keystore locked")
            override fun save(key: String, secret: String) = Unit
            override fun delete(key: String) = Unit
            override fun clearAll() = Unit
        }
        val fakeNative = fakeFfiCore { method, _ ->
            when (method) {
                "coreVersion" -> "biliwave-core 2.5.0 (test)"
                "setCredentials" -> Unit
                else -> error("Unexpected FFI call: $method")
            }
        }
        var fallbackInitCount = 0
        val baseFallback = LocalDemoCoreGateway(throwingCredStore, seedDemoTracksIfEmpty = false)
        val spyFallback = object : BiliWaveCoreGateway by baseFallback {
            override fun initPaths(dataDir: String, cacheDir: String) {
                fallbackInitCount++
            }
        }

        // LD-07(a): Keystore read throws -> native core MUST remain active and NOT downgrade to demo!
        val gwWithKeystoreError = UniffiCoreGateway(
            credentialStore = throwingCredStore,
            fallback = spyFallback,
            allowFallbackOnNativeFailure = false,
            nativeCoreFactory = { _, _ -> fakeNative },
        )
        gwWithKeystoreError.initPaths("/tmp/data", "/tmp/cache")
        assertTrue("Native core must stay active when Keystore throws", gwWithKeystoreError.isUsingNativeCore())
        assertEquals("Must never invoke demo fallback on Keystore error", 0, fallbackInitCount)

        // LD-07(b): On production Android (allowFallbackOnNativeFailure = false), native init failure throws instead of demo fallback
        val gwProdNativeFailure = UniffiCoreGateway(
            credentialStore = throwingCredStore,
            fallback = spyFallback,
            allowFallbackOnNativeFailure = false,
            nativeCoreFactory = { _, _ -> throw UnsatisfiedLinkError("libbiliwave_ffi.so missing") },
        )
        try {
            gwProdNativeFailure.initPaths("/tmp/data", "/tmp/cache")
            fail("Expected BiliWaveCoreException when native core fails in production mode")
        } catch (err: BiliWaveCoreException) {
            assertFalse(gwProdNativeFailure.isUsingNativeCore())
            assertEquals(0, fallbackInitCount)
        }
    }

    @Test
    fun refreshAuthStatusAndFavoriteItemsV2DecodeNewWave1FfiPayloads() = runTest {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        var capturedFavArgs: Pair<String, UInt>? = null
        val fakeNative = fakeFfiCore { method, args ->
            when {
                method == "coreVersion" -> "biliwave-core 2.5.0 (test)"
                method == "setCredentials" -> Unit
                method == "refreshAuthStatusJson" -> {
                    assertEquals(true, args[0])
                    """{"loggedIn": false, "hasCookie": true, "user": null}"""
                }
                method.startsWith("getFavoriteItemsV2Json") -> {
                    val pageArg = when (val raw = args[1]) {
                        is UInt -> raw
                        is Int -> raw.toUInt()
                        else -> error("Unexpected page arg type: $raw")
                    }
                    capturedFavArgs = (args[0] as String) to pageArg
                    """
                    {
                      "items": [
                        { "bvid": "BV1FAV001", "cid": 11, "title": "Song 1", "artist": "UP1", "duration": 200 }
                      ],
                      "hasMore": true
                    }
                    """.trimIndent()
                }
                else -> error("Unexpected FFI call: $method")
            }
        }
        val gw = UniffiCoreGateway(
            credentialStore = credStore,
            fallback = LocalDemoCoreGateway(credStore, seedDemoTracksIfEmpty = false),
            allowFallbackOnNativeFailure = false,
            nativeCoreFactory = { _, _ -> fakeNative },
        )
        gw.initPaths("/tmp/data", "/tmp/cache")

        val auth = gw.refreshAuthStatus(refresh = true)
        assertFalse(auth.loggedIn)
        assertTrue(auth.hasCookie)
        assertNull(auth.user)

        val favPage = gw.getFavoriteItemsV2(folderId = 998877L, page = 2)
        assertEquals("998877" to 2u, capturedFavArgs)
        assertEquals(1, favPage.items.size)
        assertEquals("BV1FAV001", favPage.items.single().bvid)
        assertTrue("LD-13: must respect real hasMore=true even when items.size < 20", favPage.hasMore)
    }

    @Test
    fun biliAuthDeepLinkHelperBuildsBilibiliSchemeUriAndRasterizesQrMatrix() {
        val qrUrl = "https://passport.bilibili.com/h5-app/passport/login/scan?qrcode_key=abc123&from=test"
        val deepLink = BiliAuthDeepLinkHelper.buildBiliAppAuthUri(qrUrl)
        assertNotNull(deepLink)
        assertTrue(deepLink!!.startsWith("bilibili://browser/?url=https%3A%2F%2Fpassport.bilibili.com"))
        assertNull(BiliAuthDeepLinkHelper.buildBiliAppAuthUri("   "))
        assertNull(BiliAuthDeepLinkHelper.buildBiliAppAuthUri("javascript:alert(1)"))

        val matrix = QrCodeEncoder.encodeQrMatrix(qrUrl)
        assertNotNull(matrix)
        val (imgSize, pixels) = BiliAuthDeepLinkHelper.renderQrMatrixToPixels(matrix!!, targetSizePx = 512)
        assertTrue(imgSize >= 256)
        assertEquals(imgSize * imgSize, pixels.size)
        assertTrue("QR raster must contain dark modules", pixels.any { it == -0x1000000 })
        assertTrue("QR raster must contain white quiet zone", pixels.first() == -0x1)
    }

    @Test
    fun qrLoginStatusIsSerializableForR8Safety() {
        val state = QrLoginState(
            status = QrLoginStatus.SCANNED,
            qrKey = "k1",
            qrUrl = "https://passport.bilibili.com/h5-app/passport/login/scan?qrcode_key=k1",
            message = "已扫码",
        )
        val encoded = Json.encodeToString(state)
        assertTrue(encoded.contains("SCANNED"))
        val decoded = Json.decodeFromString<QrLoginState>(encoded)
        assertEquals(QrLoginStatus.SCANNED, decoded.status)
    }

    private fun fakeFfiCore(
        handler: (methodName: String, args: Array<out Any?>) -> Any?,
    ): BiliWaveFfiCoreInterface {
        return Proxy.newProxyInstance(
            BiliWaveFfiCoreInterface::class.java.classLoader,
            arrayOf(BiliWaveFfiCoreInterface::class.java),
        ) { _, method, args ->
            handler(method.name, args ?: emptyArray())
        } as BiliWaveFfiCoreInterface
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
