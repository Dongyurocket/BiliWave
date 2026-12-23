package com.biliwave.android.core

import com.biliwave.android.playback.BiliHeaderConstants
import com.biliwave.android.security.CredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

/**
 * Working local `library.json` v1 implementation of [BiliWaveCoreGateway].
 *
 * Persists state atomically (`.tmp` + rename) inside `dataDir/library.json` without writing
 * sensitive Bilibili cookies to disk (delegated to [CredentialStore]). Used as a clean runtime
 * fallback and as a deterministic JVM test double.
 */
class LocalDemoCoreGateway(
    private val credentialStore: CredentialStore,
    private val seedDemoTracksIfEmpty: Boolean = true,
) : BiliWaveCoreGateway {

    override val backendName: String = "Local LibraryV1 Store"

    private val mutex = Mutex()
    private var dataDir: File? = null
    private var cacheDir: File? = null
    private var document: LibraryDocumentV1 = LibraryDocumentV1()
    private val lyricsMap = mutableMapOf<String, LyricDocument>()
    private val qrPollCounts = mutableMapOf<String, Int>()
    private var initialized = false

    override fun initPaths(dataDir: String, cacheDir: String) {
        val dataFolder = File(dataDir).apply { mkdirs() }
        val cacheFolder = File(cacheDir).apply { mkdirs() }
        File(cacheFolder, "audio").mkdirs()
        File(cacheFolder, "covers").mkdirs()
        File(cacheFolder, "lyrics").mkdirs()
        this.dataDir = dataFolder
        this.cacheDir = cacheFolder
        loadOrCreateDocument()
        initialized = true
    }

    override suspend fun loadLibrary(): LibrarySnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            snapshotUnlocked()
        }
    }

    override suspend fun resolveBilibiliUrl(input: String): List<ResolvedBiliCandidate> = mutex.withLock {
        val extracted = ShareUrlExtractor.extract(input) ?: input.trim()
        require(extracted.isNotBlank()) { "请输入有效的 B 站视频链接或 BV 号" }
        val bvid = ShareUrlExtractor.extractBvid(extracted) ?: "BV1BW${stableHex(extracted, 6)}"
        val cid = (bvid.hashCode().toLong() and 0x7FFF_FFFFL) + 100_000L
        listOf(
            ResolvedBiliCandidate(
                bvid = bvid,
                cid = cid,
                page = 1,
                title = "B 站音频 · $bvid",
                artist = "BiliWave 解析预览",
                cover = "",
                duration = 238L,
                sourceUrl = "https://www.bilibili.com/video/$bvid",
                album = "B 站音频 · $bvid",
            ),
        )
    }

    override suspend fun importTracks(
        items: List<TrackImportInput>,
        playlistId: String?,
        newPlaylistName: String?,
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            require(items.isNotEmpty()) { "导入曲目列表不能为空" }

            val mutableTracks = document.tracks.toMutableList()
            val mutablePlaylists = document.playlists.toMutableList()
            val addedOrReused = mutableListOf<TrackItem>()
            val newlyCreated = mutableListOf<TrackItem>()
            val nowSec = System.currentTimeMillis() / 1000L

            for (item in items) {
                val existing = if (item.source == "bilibili" && item.bvid.isNotBlank()) {
                    mutableTracks.firstOrNull {
                        it.source == "bilibili" && it.bvid == item.bvid && it.cid == item.cid && it.isChapter != true
                    } ?: newlyCreated.firstOrNull {
                        it.source == "bilibili" && it.bvid == item.bvid && it.cid == item.cid && it.isChapter != true
                    }
                } else {
                    null
                }
                if (existing != null) {
                    addedOrReused += existing
                } else {
                    val created = TrackItem(
                        id = "tr_${randomHex(10)}",
                        source = item.source.ifBlank { "bilibili" },
                        bvid = item.bvid,
                        cid = item.cid,
                        page = item.page.coerceAtLeast(1),
                        title = item.title.ifBlank { "Untitled" },
                        artist = item.artist.ifBlank { "Unknown" },
                        album = item.album,
                        cover = item.cover,
                        duration = item.duration.coerceAtLeast(0L),
                        sourceUrl = item.sourceUrl,
                        addedAt = nowSec,
                        localPath = item.localPath,
                        quality = if (item.source == "local") "本地音频" else if (document.settings.enableHiRes) "Hi-Res" else "高品 192K",
                        collectionId = item.collectionId?.trim()?.takeIf { it.isNotEmpty() },
                        collectionTitle = item.collectionTitle?.trim()?.takeIf { it.isNotEmpty() },
                    )
                    newlyCreated += created
                    addedOrReused += created
                }
            }
            if (newlyCreated.isNotEmpty()) {
                // Prepend the whole batch while preserving [P1, P2, ..., Pn] forward order.
                mutableTracks.addAll(0, newlyCreated)
            }

            val targetPlaylistId = when {
                !newPlaylistName.isNullOrBlank() -> {
                    val pl = PlaylistItem(
                        id = "pl_${randomHex(10)}",
                        name = newPlaylistName.trim(),
                        trackIds = addedOrReused.map { it.id }.distinct(),
                        createdAt = nowSec,
                    )
                    mutablePlaylists.add(0, pl)
                    pl.id
                }
                !playlistId.isNullOrBlank() -> playlistId
                else -> null
            }

            if (targetPlaylistId != null && newPlaylistName.isNullOrBlank()) {
                val idx = mutablePlaylists.indexOfFirst { it.id == targetPlaylistId }
                if (idx >= 0) {
                    val current = mutablePlaylists[idx]
                    val merged = (current.trackIds + addedOrReused.map { it.id }).distinct()
                    mutablePlaylists[idx] = current.copy(trackIds = merged)
                }
            }

            document = document.copy(tracks = mutableTracks, playlists = mutablePlaylists)
            saveDocumentAtomic()
            addedOrReused
        }
    }

    override suspend fun patchTrack(trackId: String, patch: TrackPatch): TrackItem = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val idx = document.tracks.indexOfFirst { it.id == trackId }
            require(idx >= 0) { "未找到曲目：$trackId" }
            val current = document.tracks[idx]
            val updated = current.copy(
                title = patch.title ?: current.title,
                artist = patch.artist ?: current.artist,
                album = patch.album ?: current.album,
                collectionTitle = patch.collectionTitle ?: current.collectionTitle,
                favorite = patch.favorite ?: current.favorite,
                trimStart = patch.trimStart?.coerceAtLeast(0.0) ?: current.trimStart,
                trimEnd = patch.trimEnd?.coerceAtLeast(0.0) ?: current.trimEnd,
                lyricOffset = patch.lyricOffset ?: current.lyricOffset,
                playCount = if (patch.incrementPlayCount) current.playCount + 1 else current.playCount,
            )
            val nextTracks = document.tracks.toMutableList().apply { set(idx, updated) }
            document = document.copy(tracks = nextTracks)
            saveDocumentAtomic()
            updated
        }
    }

    override suspend fun deleteTrack(trackId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val nextTracks = document.tracks.filterNot { it.id == trackId }
            val nextPlaylists = document.playlists.map { pl ->
                pl.copy(trackIds = pl.trackIds.filterNot { it == trackId })
            }
            lyricsMap.remove(trackId)
            document = document.copy(tracks = nextTracks, playlists = nextPlaylists)
            saveDocumentAtomic()
        }
    }

    override suspend fun cleanTrackNames(): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            var cleanedCount = 0
            val bracketNoise = Regex("""【[^】]*(?:Hi-?Res|无损|4K|MV|官方|纯享|现场|Live|音频)[^】]*】""", RegexOption.IGNORE_CASE)
            val nextTracks = document.tracks.map { track ->
                val cleaned = bracketNoise.replace(track.title, "").replace(Regex("""\s{2,}"""), " ").trim()
                if (cleaned.isNotBlank() && cleaned != track.title) {
                    cleanedCount++
                    track.copy(title = cleaned)
                } else {
                    track
                }
            }
            if (cleanedCount > 0) {
                document = document.copy(tracks = nextTracks)
                saveDocumentAtomic()
            }
            cleanedCount
        }
    }

    override suspend fun createPlaylist(name: String, trackIds: List<String>): PlaylistItem = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val cleanName = name.trim()
            require(cleanName.isNotEmpty()) { "歌单名称不能为空" }
            val created = PlaylistItem(
                id = "pl_${randomHex(10)}",
                name = cleanName,
                trackIds = trackIds.distinct(),
                createdAt = System.currentTimeMillis() / 1000L,
            )
            document = document.copy(playlists = listOf(created) + document.playlists)
            saveDocumentAtomic()
            created
        }
    }

    override suspend fun updatePlaylist(
        playlistId: String,
        name: String?,
        trackIds: List<String>?,
        defaultPlayMode: String?,
        updateDefaultPlayMode: Boolean,
    ): PlaylistItem = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val idx = document.playlists.indexOfFirst { it.id == playlistId }
            require(idx >= 0) { "未找到歌单：$playlistId" }
            val current = document.playlists[idx]
            val shouldUpdateMode = updateDefaultPlayMode || defaultPlayMode != null
            val nextDefaultPlayMode = if (shouldUpdateMode) {
                PlayMode.normalizePlaylistDefaultWire(defaultPlayMode)
            } else {
                current.defaultPlayMode
            }
            val updated = current.copy(
                name = name?.trim()?.takeIf { it.isNotEmpty() } ?: current.name,
                trackIds = trackIds?.distinct() ?: current.trackIds,
                defaultPlayMode = nextDefaultPlayMode,
            )
            val next = document.playlists.toMutableList().apply { set(idx, updated) }
            document = document.copy(playlists = next)
            saveDocumentAtomic()
            updated
        }
    }

    override suspend fun deletePlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            document = document.copy(playlists = document.playlists.filterNot { it.id == playlistId })
            saveDocumentAtomic()
        }
    }

    override suspend fun patchSettings(patch: SettingsPatch): SettingsViewData = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val current = document.settings
            val updated = current.copy(
                volume = patch.volume?.coerceIn(0.0, 1.0) ?: current.volume,
                playMode = patch.playMode ?: current.playMode,
                visualizer = patch.visualizer ?: current.visualizer,
                vinylMode = patch.vinylMode ?: current.vinylMode,
                autoCache = patch.autoCache ?: current.autoCache,
                maxCacheMB = patch.maxCacheMB ?: current.maxCacheMB,
                preferredQn = patch.preferredQn ?: current.preferredQn,
                enableHiRes = patch.enableHiRes ?: current.enableHiRes,
                hasCookie = hasStoredCookie(),
            )
            document = document.copy(settings = updated)
            saveDocumentAtomic()
            updated
        }
    }

    override suspend fun getCacheStats(): CacheStatsData = withContext(Dispatchers.IO) {
        mutex.withLock {
            computeCacheStatsUnlocked()
        }
    }

    override suspend fun clearCache(): CacheStatsData = withContext(Dispatchers.IO) {
        mutex.withLock {
            val audioDir = cacheDir?.let { File(it, "audio") }
            audioDir?.listFiles()?.forEach { file ->
                if (file.isFile) file.delete()
            }
            computeCacheStatsUnlocked()
        }
    }

    override suspend fun resolveAudioStream(
        trackId: String,
        forceRefresh: Boolean,
    ): ResolvedStream = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val track = document.tracks.firstOrNull { it.id == trackId }
                ?: throw IllegalArgumentException("未找到曲目：$trackId")

            val localFile = track.localPath?.let(::File)?.takeIf { it.exists() && it.isFile }
            if (localFile != null) {
                return@withLock ResolvedStream(
                    trackId = track.id,
                    url = localFile.toURI().toString(),
                    mimeType = "audio/mpeg",
                    qualityLabel = "本地无损",
                    isLocalFile = true,
                    headers = emptyMap(),
                )
            }

            val cookieHeader = buildCookieHeader()
            val headers = BiliHeaderConstants.defaultStreamHeaders(cookieHeader)
            val url = track.sourceUrl.ifBlank {
                if (track.bvid.isNotBlank()) "https://www.bilibili.com/video/${track.bvid}" else ""
            }
            ResolvedStream(
                trackId = track.id,
                url = url,
                mimeType = "audio/mp4",
                qualityLabel = track.quality ?: if (document.settings.enableHiRes) "Hi-Res FLAC" else "192K AAC",
                isLocalFile = false,
                headers = headers,
                expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 2400L,
            )
        }
    }

    override suspend fun resolvePreviewAudioStream(
        bvid: String,
        cid: Long,
        forceRefresh: Boolean,
    ): ResolvedStream = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val cleanBvid = bvid.trim()
            require(cleanBvid.isNotBlank()) { "缺少 BV 号" }
            val headers = BiliHeaderConstants.defaultStreamHeaders(buildCookieHeader())
            ResolvedStream(
                trackId = previewTrackId(cleanBvid, cid),
                url = "https://www.bilibili.com/video/$cleanBvid",
                mimeType = "audio/mp4",
                qualityLabel = if (document.settings.enableHiRes) "Hi-Res FLAC" else "192K AAC",
                isLocalFile = false,
                headers = headers,
                expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 2400L,
            )
        }
    }

    override suspend fun getLyrics(trackId: String, refresh: Boolean): LyricDocument = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val track = document.tracks.firstOrNull { it.id == trackId }
            if (!refresh) {
                val stored = lyricsMap[trackId]
                if (stored != null) {
                    return@withLock stored.copy(offsetSec = track?.lyricOffset ?: stored.offsetSec)
                }
            } else {
                lyricsMap.remove(trackId)
            }
            LyricDocument(
                trackId = trackId,
                source = "demo-bilingual",
                offsetSec = track?.lyricOffset ?: 0.0,
                lines = defaultDemoLyrics(track?.title ?: "BiliWave"),
            )
        }
    }

    override suspend fun getPreviewLyrics(
        bvid: String,
        cid: Long,
        title: String,
        artist: String,
    ): LyricDocument = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val cleanBvid = bvid.trim()
            require(cleanBvid.isNotBlank()) { "缺少 BV 号" }
            LyricDocument(
                trackId = previewTrackId(cleanBvid, cid),
                source = "demo-bilingual",
                offsetSec = 0.0,
                lines = defaultDemoLyrics(title.trim().ifBlank { "BiliWave" }),
            )
        }
    }

    override suspend fun searchLyrics(trackId: String, query: String): List<LyricSearchResult> = mutex.withLock {
        val clean = query.trim().ifBlank { "BiliWave" }
        val demoLines = listOf(
            LyricLineItem(0.0, clean, ""),
            LyricLineItem(4.0, "光影落进夜色的窗台", "Light falls softly across the night window"),
            LyricLineItem(12.0, "旋律在耳机里缓缓铺开", "Melody unfolds gently in the headphones"),
        )
        listOf(
            LyricSearchResult(
                id = "lrc_${stableHex(clean, 8)}",
                title = clean,
                artist = "双语歌词匹配",
                album = "BiliWave Lyrics",
                source = "netease",
                rawLrc = "[00:00.00]$clean\n[00:04.00]光影落进夜色的窗台\n[00:04.00]Light falls softly across the night window",
                preview = "$clean / 光影落进夜色的窗台",
                lineCount = demoLines.size,
                hasTrans = true,
                lines = demoLines,
            ),
        )
    }

    override suspend fun saveLyrics(
        trackId: String,
        rawLrc: String,
        offsetSec: Double,
    ): LyricDocument = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val lines = parseCandidateJsonLines(rawLrc) ?: parseLrcLines(rawLrc)
            val doc = LyricDocument(
                trackId = trackId,
                source = "custom",
                offsetSec = offsetSec,
                lines = lines,
            )
            lyricsMap[trackId] = doc
            val idx = document.tracks.indexOfFirst { it.id == trackId }
            if (idx >= 0) {
                val next = document.tracks.toMutableList()
                next[idx] = next[idx].copy(lyricOffset = offsetSec)
                document = document.copy(tracks = next)
                saveDocumentAtomic()
            }
            doc
        }
    }

    override suspend fun deleteLyrics(trackId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            lyricsMap.remove(trackId)
            Unit
        }
    }

    override suspend fun splitChapters(trackId: String): ChapterSplitOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val track = document.tracks.firstOrNull { it.id == trackId }
                ?: throw IllegalArgumentException("未找到曲目：$trackId")
            throw IllegalStateException("本地预览模式暂不支持章节拆分（${track.title}）")
        }
    }

    override suspend fun createQrLogin(): QrLoginState = mutex.withLock {
        val key = "qr_${randomHex(12)}"
        qrPollCounts[key] = 0
        QrLoginState(
            status = QrLoginStatus.PENDING,
            qrKey = key,
            qrUrl = "https://passport.bilibili.com/h5-app/passport/login/scan?qrcode_key=$key",
            message = "请使用哔哩哔哩客户端扫描二维码（UniFFI 接入后直连 B 站扫码接口）",
        )
    }

    override suspend fun pollQrLogin(qrKey: String): QrLoginState = mutex.withLock {
        val count = (qrPollCounts[qrKey] ?: 0) + 1
        qrPollCounts[qrKey] = count
        when {
            count < 2 -> QrLoginState(
                status = QrLoginStatus.PENDING,
                qrKey = qrKey,
                message = "等待扫码中…",
            )
            count == 2 -> QrLoginState(
                status = QrLoginStatus.SCANNED,
                qrKey = qrKey,
                message = "已扫码，请在 B 站 App 点击确认登录",
            )
            else -> QrLoginState(
                status = QrLoginStatus.PENDING,
                qrKey = qrKey,
                message = "本地预览模式：接入 biliwave-ffi 后将自动完成真实 B 站扫码登录",
            )
        }
    }

    override suspend fun loginWithCookie(
        sessdata: String,
        biliJct: String,
        dedeUserId: String,
    ): SettingsViewData = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val parsed = UniffiCoreGateway.parseCookieLoginInput(sessdata, biliJct, dedeUserId)
            credentialStore.replaceBilibiliCredentials(
                sessdata = parsed.sessdata,
                biliJct = parsed.biliJct,
                dedeUserId = parsed.dedeUserId,
            )
            val uid = parsed.dedeUserId.toLongOrNull() ?: 0L
            val updated = document.settings.copy(
                dedeUserId = parsed.dedeUserId,
                hasCookie = true,
                user = BiliUserInfo(
                    mid = uid,
                    uname = if (uid > 0L) "B站用户 $uid" else "已登录 B 站账号",
                    vipLabel = if (document.settings.enableHiRes) "Hi-Res 就绪" else "",
                ),
            )
            document = document.copy(settings = updated)
            saveDocumentAtomic()
            updated
        }
    }

    override suspend fun refreshAuthStatus(refresh: Boolean): AuthStatusData = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val hasCookie = hasStoredCookie()
            val user = if (hasCookie) document.settings.user else null
            AuthStatusData(
                loggedIn = hasCookie && user != null,
                hasCookie = hasCookie,
                user = user,
            )
        }
    }

    override suspend fun logout(): SettingsViewData = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            credentialStore.clearAll()
            val updated = document.settings.copy(
                dedeUserId = "",
                user = null,
                hasCookie = false,
            )
            document = document.copy(settings = updated)
            saveDocumentAtomic()
            updated
        }
    }

    override suspend fun getDiscoverFeed(
        category: String,
        page: Int,
        upMid: String,
        order: String,
    ): List<DiscoverItem> = mutex.withLock {
        if (page > 1) emptyList() else defaultDiscoverFeed()
    }

    override suspend fun searchBilibili(
        keyword: String,
        page: Int,
        order: String,
    ): List<DiscoverItem> = mutex.withLock {
        val q = keyword.trim()
        if (q.isEmpty() || page > 1) return@withLock emptyList()
        val filtered = defaultDiscoverFeed().filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.tag.contains(q, ignoreCase = true)
        }
        val matched = if (filtered.isNotEmpty()) {
            filtered
        } else {
            listOf(
                DiscoverItem(
                    bvid = "BV1SR${stableHex(q, 6)}",
                    cid = 200_001L,
                    title = "$q（Hi-Res 现场版）",
                    artist = "VV音乐局",
                    duration = 252L,
                    playCount = 128_000L,
                    tag = "搜索预览",
                    sourceUrl = "https://www.bilibili.com/video/BV1SR${stableHex(q, 6)}",
                ),
            )
        }
        if (order.equals(SearchSortOrder.CLICK.wireValue, ignoreCase = true)) {
            matched.sortedByDescending { it.playCount }
        } else {
            matched
        }
    }

    override suspend fun getFavoriteFolders(): List<FavFolderItem> = mutex.withLock {
        listOf(
            FavFolderItem(id = 1001L, mediaId = 1001L, title = "深夜循环 · 无损精选", mediaCount = 12),
            FavFolderItem(id = 1002L, mediaId = 1002L, title = "ACG / 日系现场合集", mediaCount = 8),
        )
    }

    override suspend fun getFavoriteItems(folderId: Long, page: Int): List<DiscoverItem> = mutex.withLock {
        if (page > 1) return@withLock emptyList()
        defaultDiscoverFeed().filterIndexed { idx, _ ->
            if (folderId == 1001L) idx % 2 == 0 else idx % 2 == 1
        }
    }

    override suspend fun getFavoriteItemsV2(folderId: Long, page: Int): FavItemsPage =
        FavItemsPage(items = getFavoriteItems(folderId, page), hasMore = false)

    override suspend fun addPriorityUp(input: String): PriorityUpMutationResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val mid = parsePriorityUpMid(input)
                ?: throw IllegalArgumentException("请粘贴 B 站 UP 主空间链接或数字 UID")
            val current = document.settings.priorityUps
            if (current.any { it.mid == mid }) {
                return@withLock PriorityUpMutationResult(
                    priorityUps = current,
                    added = false,
                    message = "该 UP 已在聚合列表中",
                )
            }
            val next = current + PriorityUpItem(mid = mid, name = "UP $mid", tag = "关注 UP")
            document = document.copy(settings = document.settings.copy(priorityUps = next))
            saveDocumentAtomic()
            PriorityUpMutationResult(
                priorityUps = next,
                added = true,
                message = "已加入聚合列表",
            )
        }
    }

    override suspend fun deletePriorityUp(mid: Long): List<PriorityUpItem> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val next = document.settings.priorityUps.filterNot { it.mid == mid }
            document = document.copy(settings = document.settings.copy(priorityUps = next))
            saveDocumentAtomic()
            next
        }
    }

    override suspend fun exportSanitizedLibraryJson(): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            LibrarySanitizer.exportSanitized(document)
        }
    }

    override suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val imported = LibrarySanitizer.parseSanitizedImport(rawJson)
            val mergedSettings = imported.settings.copy(
                dedeUserId = document.settings.dedeUserId,
                user = document.settings.user,
                hasCookie = hasStoredCookie(),
            )
            document = imported.copy(
                tracks = imported.tracks.map { it.copy(localPath = null) },
                settings = mergedSettings,
            )
            saveDocumentAtomic()
            snapshotUnlocked()
        }
    }

    override suspend fun checkUpdate(
        currentVersion: String,
        target: String,
    ): UpdateCheckInfo = UpdateCheckInfo(
        currentVersion = currentVersion,
        latestVersion = currentVersion,
        tagName = if (currentVersion.startsWith("v", ignoreCase = true)) currentVersion else "v$currentVersion",
        hasUpdate = false,
        releaseUrl = "https://github.com/Dongyurocket/BiliWave/releases",
    )

    private fun ensureInitialized() {
        if (!initialized) {
            loadOrCreateDocument()
            initialized = true
        }
    }

    private fun loadOrCreateDocument() {
        val file = dataDir?.let { File(it, "library.json") }
        if (file != null && file.exists()) {
            val loaded = runCatching {
                LibrarySanitizer.parseSanitizedImport(file.readText(Charsets.UTF_8))
            }.getOrNull()
            if (loaded != null) {
                document = loaded.copy(
                    settings = loaded.settings.copy(hasCookie = hasStoredCookie()),
                )
                return
            }
        }
        val initialTracks = if (seedDemoTracksIfEmpty) defaultDemoTracks() else emptyList()
        val initialPlaylists = if (initialTracks.isNotEmpty()) {
            listOf(
                PlaylistItem(
                    id = "pl_demo000001",
                    name = "深夜无损电台",
                    trackIds = initialTracks.map { it.id },
                    createdAt = System.currentTimeMillis() / 1000L,
                ),
            )
        } else {
            emptyList()
        }
        document = LibraryDocumentV1(
            version = 1,
            tracks = initialTracks,
            playlists = initialPlaylists,
            settings = SettingsViewData(
                buvid3 = "${UUID.randomUUID()}infoc",
                hasCookie = hasStoredCookie(),
            ),
        )
        saveDocumentAtomic()
    }

    private fun saveDocumentAtomic() {
        val dir = dataDir ?: return
        val target = File(dir, "library.json")
        val tmp = File(dir, "library.json.${UUID.randomUUID()}.tmp")
        val content = LibrarySanitizer.exportSanitized(document)
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun snapshotUnlocked(): LibrarySnapshot {
        val settings = document.settings.copy(hasCookie = hasStoredCookie())
        return LibrarySnapshot(
            tracks = document.tracks,
            playlists = document.playlists,
            settings = settings,
            cacheStats = computeCacheStatsUnlocked(),
        )
    }

    private fun computeCacheStatsUnlocked(): CacheStatsData {
        val audioDir = cacheDir?.let { File(it, "audio") } ?: return CacheStatsData()
        val files = audioDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") } ?: emptyList()
        return CacheStatsData(
            cachedCount = files.size,
            cachedBytes = files.sumOf { it.length() },
        )
    }

    private fun hasStoredCookie(): Boolean {
        return !credentialStore.load(CredentialStore.KEY_SESSDATA).isNullOrBlank()
    }

    private fun buildCookieHeader(): String? {
        val parts = mutableListOf<String>()
        credentialStore.load(CredentialStore.KEY_SESSDATA)?.takeIf { it.isNotBlank() }?.let {
            parts += "SESSDATA=$it"
        }
        credentialStore.load(CredentialStore.KEY_BILI_JCT)?.takeIf { it.isNotBlank() }?.let {
            parts += "bili_jct=$it"
        }
        credentialStore.load(CredentialStore.KEY_DEDE_USER_ID)?.takeIf { it.isNotBlank() }?.let {
            parts += "DedeUserID=$it"
        }
        document.settings.buvid3.takeIf { it.isNotBlank() }?.let {
            parts += "buvid3=$it"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    private fun randomHex(len: Int): String =
        UUID.randomUUID().toString().replace("-", "").take(len)

    private fun stableHex(seed: String, len: Int): String =
        Integer.toHexString(seed.hashCode()).padStart(len, '0').take(len).uppercase()

    companion object {
        internal fun parsePriorityUpMid(input: String): Long? {
            val regex = Regex("""(?:space\.bilibili\.com/|uid[:=]?)?(\d{4,18})""")
            return regex.find(input.trim())?.groupValues?.getOrNull(1)?.toLongOrNull()
        }

        private fun parseCandidateJsonLines(raw: String): List<LyricLineItem>? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching {
                val obj = Json.parseToJsonElement(trimmed).jsonObject
                val arr = obj["lines"]?.jsonArray ?: return null
                arr.mapNotNull { el ->
                    val lineObj = el.jsonObject
                    val time = lineObj["time"]?.jsonPrimitive?.content?.toDoubleOrNull()
                        ?: lineObj["timeSec"]?.jsonPrimitive?.content?.toDoubleOrNull()
                        ?: 0.0
                    val text = lineObj["text"]?.jsonPrimitive?.content.orEmpty()
                    val trans = lineObj["trans"]?.jsonPrimitive?.content.orEmpty()
                    if (text.isBlank()) null else LyricLineItem(timeSec = time, text = text, trans = trans)
                }
            }.getOrNull()
        }

        internal fun parseLrcLines(rawLrc: String): List<LyricLineItem> {
            val regex = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?](.*)""")
            val grouped = linkedMapOf<Long, MutableList<String>>()
            for (line in rawLrc.lines()) {
                val match = regex.find(line.trim()) ?: continue
                val min = match.groupValues[1].toLongOrNull() ?: 0L
                val sec = match.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = match.groupValues[3]
                val millis = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val text = match.groupValues[4].trim()
                if (text.isEmpty()) continue
                val keyMs = (min * 60 + sec) * 1000L + millis
                grouped.getOrPut(keyMs) { mutableListOf() }.add(text)
            }
            if (grouped.isEmpty()) {
                // Fallback for plain text lyrics without timestamps
                return rawLrc.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { LyricLineItem(timeSec = 0.0, text = it) }
            }
            return grouped.entries
                .sortedBy { it.key }
                .map { (timeMs, texts) ->
                    LyricLineItem(
                        timeSec = timeMs / 1000.0,
                        text = texts.first(),
                        trans = texts.getOrNull(1).orEmpty(),
                    )
                }
        }

        private fun defaultDemoTracks(): List<TrackItem> = listOf(
            TrackItem(
                id = "tr_demo000001",
                source = "bilibili",
                bvid = "BV1GJ411x7h7",
                cid = 100_001L,
                title = "【Hi-Res无损】夜航星 (Night Voyager Live)",
                artist = "VV音乐局",
                album = "BiliWave 精选集",
                duration = 264L,
                sourceUrl = "https://www.bilibili.com/video/BV1GJ411x7h7",
                favorite = true,
                quality = "Hi-Res",
                addedAt = 1_766_000_000L,
            ),
            TrackItem(
                id = "tr_demo000002",
                source = "bilibili",
                bvid = "BV17x411w7KC",
                cid = 100_002L,
                title = "【4K MV】晴天 · 百万录音棚重制版",
                artist = "JLRS-jayfm",
                album = "录音棚现场",
                duration = 269L,
                sourceUrl = "https://www.bilibili.com/video/BV17x411w7KC",
                favorite = false,
                trimStart = 4.0,
                trimEnd = 262.0,
                quality = "Dolby",
                addedAt = 1_766_000_100L,
            ),
        )

        private fun defaultDiscoverFeed(): List<DiscoverItem> = listOf(
            DiscoverItem(
                bvid = "BV1VV9666167",
                cid = 301_001L,
                title = "【Hi-Res】Lemon · 录音棚高解析母带版",
                artist = "VV音乐局",
                duration = 256L,
                playCount = 892_400L,
                tag = "Hi-Res 无损",
                sourceUrl = "https://www.bilibili.com/video/BV1VV9666167",
            ),
            DiscoverItem(
                bvid = "BV1JL3493082",
                cid = 301_002L,
                title = "搁浅 · 百万录音棚全频段沉浸版",
                artist = "JLRS-jayfm",
                duration = 241L,
                playCount = 654_100L,
                tag = "百万录音棚",
                sourceUrl = "https://www.bilibili.com/video/BV1JL3493082",
            ),
            DiscoverItem(
                bvid = "BV1BW2026003",
                cid = 301_003L,
                title = "群青 (YOASOBI) · 东京巨蛋现场音源",
                artist = "日系现场档案馆",
                duration = 248L,
                playCount = 412_300L,
                tag = "Live 现场",
                sourceUrl = "https://www.bilibili.com/video/BV1BW2026003",
            ),
            DiscoverItem(
                bvid = "BV1BW2026004",
                cid = 301_004L,
                title = "打上花火 · 钢琴弦乐重编无损版",
                artist = "星夜乐团",
                duration = 289L,
                playCount = 319_800L,
                tag = "器乐重编",
                sourceUrl = "https://www.bilibili.com/video/BV1BW2026004",
            ),
        )

        private fun defaultDemoLyrics(title: String): List<LyricLineItem> = listOf(
            LyricLineItem(0.0, title, "BiliWave 沉浸双语歌词"),
            LyricLineItem(8.0, "夜色漫过窗台，旋律在耳机里缓缓铺开", "Night drifts past the window as the melody unfolds"),
            LyricLineItem(16.0, "把每一段收藏的 B 站好声音装进口袋", "Keep every favorite Bilibili track right in your pocket"),
            LyricLineItem(25.0, "锁屏之后依然顺滑不断流", "Seamless playback even with the screen locked"),
            LyricLineItem(34.0, "点击任意歌词行即可精准跳转进度", "Tap any lyric line to seek precisely"),
            LyricLineItem(44.0, "支持 ±0.5 秒歌词时间轴微调", "Supports ±0.5s lyric offset fine-tuning"),
        )
    }
}
