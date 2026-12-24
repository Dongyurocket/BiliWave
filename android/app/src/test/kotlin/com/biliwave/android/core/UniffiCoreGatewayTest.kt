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
    fun subscribedCollectionsAndResolveInputV2DecodeRustFfiPayloads() = runTest {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val capturedIncludeCollected = mutableListOf<Boolean>()
        val capturedCollectionArgs = mutableListOf<List<Any?>>()
        var capturedResolveInput = ""
        val fakeNative = fakeFfiCore { method, args ->
            when {
                method == "coreVersion" -> "biliwave-core 3.1.0 (test)"
                method == "setCredentials" -> Unit
                method == "getFavoriteFoldersV2Json" -> {
                    val include = args[0] as Boolean
                    capturedIncludeCollected += include
                    if (include) {
                        """
                        {
                          "folders": [
                            { "id": 1001, "title": "我的默认收藏夹", "count": 12 }
                          ],
                          "collectedFolders": [
                            { "id": 1001, "title": "追更钢琴合集", "count": 24, "kind": "season",
                              "upperName": "钢琴UP", "upperMid": 88001, "cover": "https://i0.hdslb.com/season.jpg" },
                            { "id": 2002, "title": "订阅他人收藏夹", "count": 8, "kind": "collected_folder",
                              "upperName": "歌单君", "upperMid": 88002 },
                            { "id": 3003, "title": "该合集已失效", "count": 0, "kind": "season", "invalid": true }
                          ]
                        }
                        """.trimIndent()
                    } else {
                        """{"folders": [{ "id": 1001, "title": "我的默认收藏夹", "count": 12 }], "collectedFolders": []}"""
                    }
                }
                method.startsWith("getCollectionItemsV2Json") -> {
                    val pageArg = when (val raw = args[3]) {
                        is UInt -> raw
                        is Int -> raw.toUInt()
                        else -> error("Unexpected page arg type: $raw")
                    }
                    capturedCollectionArgs.add(listOf(args[0], args[1], args[2], pageArg, args[4]))
                    val fetchAll = args[4] as Boolean
                    if (fetchAll) {
                        """
                        {
                          "items": [
                            { "source": "bilibili", "bvid": "BV1SEASON001", "cid": 51001, "page": 1, "title": "第一乐章", "artist": "交响UP", "duration": 300 },
                            { "source": "bilibili", "bvid": "BV1SEASON002", "cid": 51002, "page": 1, "title": "第二乐章", "artist": "交响UP", "duration": 320 }
                          ],
                          "hasMore": false
                        }
                        """.trimIndent()
                    } else {
                        """
                        {
                          "items": [
                            { "source": "bilibili", "bvid": "BV1SEASON001", "cid": 51001, "page": 1, "title": "第一乐章", "artist": "交响UP", "duration": 300 }
                          ],
                          "hasMore": true
                        }
                        """.trimIndent()
                    }
                }
                method == "resolveBilibiliInputV2Json" -> {
                    capturedResolveInput = args[0] as String
                    """
                    {
                      "title": "带合集单视频",
                      "artist": "单曲UP",
                      "cover": "https://i0.hdslb.com/single.jpg",
                      "isMultiPart": true,
                      "items": [
                        { "source": "bilibili", "bvid": "BV1SINGLE001", "cid": 71001, "page": 1, "title": "第一P", "artist": "单曲UP",
                          "album": "带合集单视频", "cover": "https://i0.hdslb.com/single.jpg", "duration": 200,
                          "sourceUrl": "https://www.bilibili.com/video/BV1SINGLE001?p=1" },
                        { "source": "bilibili", "bvid": "BV1SINGLE001", "cid": 71002, "page": 2, "title": "第二P", "artist": "单曲UP",
                          "album": "带合集单视频", "cover": "https://i0.hdslb.com/single.jpg", "duration": 220,
                          "sourceUrl": "https://www.bilibili.com/video/BV1SINGLE001?p=2" }
                      ],
                      "season": {
                        "seasonId": 9901,
                        "collectionId": "bili_season_9901",
                        "title": "所属UGC合集",
                        "artist": "单曲UP",
                        "cover": "https://i0.hdslb.com/ugc.jpg",
                        "items": [
                          { "source": "bilibili", "bvid": "BV1SINGLE001", "cid": 71001, "page": 1, "title": "合集EP1", "artist": "单曲UP",
                            "cover": "", "duration": 200, "sourceUrl": "https://www.bilibili.com/video/BV1SINGLE001",
                            "collectionId": "bili_season_9901", "collectionTitle": "所属UGC合集" },
                          { "source": "bilibili", "bvid": "BV1SINGLE002", "cid": 72001, "page": 2, "title": "合集EP2", "artist": "单曲UP",
                            "cover": "", "duration": 230, "sourceUrl": "https://www.bilibili.com/video/BV1SINGLE002",
                            "collectionId": "bili_season_9901", "collectionTitle": "所属UGC合集" }
                        ]
                      },
                      "requestedPage": 2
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
        assertTrue(gw.isUsingNativeCore())

        // 1. Favorite folders V2: created-only and created + collected bundles.
        val createdOnly = gw.getFavoriteFoldersV2(includeCollected = false)
        assertEquals(1, createdOnly.folders.size)
        assertTrue(createdOnly.collectedFolders.isEmpty())

        val bundle = gw.getFavoriteFoldersV2(includeCollected = true)
        assertEquals(listOf(false, true), capturedIncludeCollected)
        val created = bundle.folders.single()
        assertEquals(1001L, created.id)
        assertEquals(1001L, created.mediaId)
        assertEquals(12, created.mediaCount)
        assertEquals(FavFolderKind.CREATED, created.resolvedKind)
        assertFalse(created.isCollected)
        assertEquals(3, bundle.collectedFolders.size)
        val season = bundle.collectedFolders[0]
        assertEquals(FavFolderKind.SEASON, season.resolvedKind)
        assertEquals("钢琴UP", season.upperName)
        assertEquals(88001L, season.upperMid)
        assertEquals("https://i0.hdslb.com/season.jpg", season.cover)
        assertEquals("bili_season_1001", season.collectionId)
        assertEquals(FavFolderKind.COLLECTED_FOLDER, bundle.collectedFolders[1].resolvedKind)
        assertTrue(bundle.collectedFolders[2].invalid)
        // Same numeric id across kinds must not collide in compositeKey.
        assertTrue(created.compositeKey != season.compositeKey)
        assertEquals(4, bundle.merged().size)

        // 2. Collection items V2: single season page (hasMore) and fetchAll (hasMore forced false).
        val seasonPage = gw.getCollectionItemsV2(
            mediaId = 8888L,
            kind = FavFolderKind.SEASON,
            upperMid = 66001L,
            page = 2,
            fetchAll = false,
        )
        assertEquals(listOf<Any?>("8888", "season", 66001L, 2u, false), capturedCollectionArgs[0])
        assertTrue(seasonPage.hasMore)
        assertEquals("BV1SEASON001", seasonPage.items.single().bvid)
        assertEquals(51001L, seasonPage.items.single().cid)

        val seasonAll = gw.getCollectionItemsV2(
            mediaId = 8888L,
            kind = FavFolderKind.SEASON,
            upperMid = 66001L,
            fetchAll = true,
        )
        assertEquals(listOf<Any?>("8888", "season", 66001L, 1u, true), capturedCollectionArgs[1])
        assertFalse(seasonAll.hasMore)
        assertEquals(listOf("BV1SEASON001", "BV1SEASON002"), seasonAll.items.map { it.bvid })

        // Created folder with non-positive upperMid sends null + "created" wire kind.
        gw.getCollectionItemsV2(mediaId = 1001L, kind = FavFolderKind.CREATED, upperMid = 0L, page = 0)
        assertEquals(listOf<Any?>("1001", "created", null, 1u, false), capturedCollectionArgs[2])

        // 3. Resolve input V2: full ResolveResult + requestedPage + ugc_season.
        val outcome = gw.resolveBilibiliInputV2("https://www.bilibili.com/video/BV1SINGLE001?p=2")
        assertEquals("https://www.bilibili.com/video/BV1SINGLE001?p=2", capturedResolveInput)
        assertEquals("带合集单视频", outcome.title)
        assertTrue(outcome.isMultiPart)
        assertEquals(2, outcome.requestedPage)
        assertNull(outcome.collectionKind)
        assertNull(outcome.collectionId)
        assertEquals(2, outcome.items.size)
        assertEquals(71002L, outcome.items[1].cid)
        assertEquals("带合集单视频", outcome.items[1].album)
        val resolvedSeason = outcome.season
        assertNotNull(resolvedSeason)
        assertEquals(9901L, resolvedSeason!!.seasonId)
        assertEquals("bili_season_9901", resolvedSeason.collectionId)
        assertEquals(2, resolvedSeason.items.size)
        assertEquals("bili_season_9901", resolvedSeason.items[1].collectionId)
        assertEquals("所属UGC合集", resolvedSeason.items[1].collectionTitle)
        assertTrue(outcome.hasSeasonOption)
    }

    @Test
    fun resolveInputV2DecodesCollectionAndBatchPayloads() = runTest {
        val credStore = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        val fakeNative = fakeFfiCore { method, args ->
            when (method) {
                "coreVersion" -> "biliwave-core 3.1.0 (test)"
                "setCredentials" -> Unit
                "resolveBilibiliInputV2Json" -> when (args[0] as String) {
                    "collection" -> """
                        {
                          "title": "空间合集精选", "artist": "合集UP", "cover": "", "isMultiPart": true,
                          "collectionId": "bili_season_8888", "collectionKind": "season",
                          "items": [
                            { "source": "bilibili", "bvid": "BV1COLITEM001", "cid": 61001, "page": 1, "title": "合集首曲",
                              "artist": "合集UP", "cover": "", "duration": 200, "sourceUrl": "",
                              "collectionId": "bili_season_8888", "collectionTitle": "空间合集精选" }
                          ],
                          "requestedPage": null
                        }
                    """.trimIndent()
                    "batch" -> """
                        {
                          "title": "批量导入（共 2 首曲目）", "artist": "", "cover": "", "isMultiPart": true,
                          "collectionKind": "batch",
                          "items": [
                            { "source": "bilibili", "bvid": "BV1A", "cid": 1, "page": 1, "title": "A", "artist": "X", "cover": "", "duration": 1, "sourceUrl": "" },
                            { "source": "bilibili", "bvid": "BV1B", "cid": 2, "page": 1, "title": "B", "artist": "Y", "cover": "", "duration": 2, "sourceUrl": "" }
                          ],
                          "requestedPage": null
                        }
                    """.trimIndent()
                    else -> error("Unexpected resolve input: ${args[0]}")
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

        val collection = gw.resolveBilibiliInputV2("collection")
        assertEquals("season", collection.collectionKind)
        assertEquals("bili_season_8888", collection.collectionId)
        assertNull(collection.requestedPage)
        assertTrue(collection.isCrossBvidCollection)
        assertFalse(collection.hasSeasonOption)
        assertEquals("空间合集精选", collection.items.single().collectionTitle)

        val batch = gw.resolveBilibiliInputV2("batch")
        assertTrue(batch.isBatchInput)
        assertNull(batch.collectionId)
        assertEquals(listOf("BV1A", "BV1B"), batch.items.map { it.bvid })
        assertEquals("", batch.items[0].album)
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
