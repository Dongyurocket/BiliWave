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
    private var degradedFromCorrupt = false
    private var corruptBackupPath: String? = null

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

    override suspend fun acknowledgeCorruptReset(): LibrarySnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            degradedFromCorrupt = false
            saveDocumentAtomic()
            snapshotUnlocked()
        }
    }

    override suspend fun resolveBilibiliUrl(input: String): List<ResolvedBiliCandidate> =
        resolveBilibiliInputV2(input).items

    override suspend fun resolveBilibiliInputV2(input: String): ResolveInputOutcome = mutex.withLock {
        val trimmed = input.trim()
        require(trimmed.isNotBlank()) { "请输入有效的 B 站视频链接、合集链接或 BV 号" }

        // 1. Direct collection / favlist / series URL
        if (ShareUrlExtractor.isCollectionUrl(trimmed)) {
            val lower = trimmed.lowercase()
            val collectionKind = when {
                lower.contains("/seriesdetail") || lower.contains("type=series") || lower.contains("space_series") -> "series"
                lower.contains("/favlist") && !lower.contains("ctype=21") -> "fav"
                lower.contains("/ml") -> "fav"
                else -> "season"
            }
            val numericId = Regex("""(?:(?:fid|sid|season_id|series_id|business_id)=|ml|lists/)(\d+)""", RegexOption.IGNORE_CASE)
                .find(trimmed)
                ?.groupValues
                ?.getOrNull(1)
                ?.toLongOrNull()
                ?: 8801L
            val prefix = when (collectionKind) {
                "fav" -> "bili_fav"
                "series" -> "bili_series"
                else -> "bili_season"
            }
            val collectionId = "${prefix}_$numericId"
            val collectionTitle = when (collectionKind) {
                "fav" -> "演示收藏夹 #$numericId"
                "series" -> "演示视频系列 #$numericId"
                else -> "演示 B 站合集 #$numericId"
            }
            val items = listOf(
                ResolvedBiliCandidate(
                    bvid = "BV1CL${stableHex("${collectionId}_1", 6)}",
                    cid = 410_001L + (numericId % 1000L),
                    page = 1,
                    title = "$collectionTitle · 第 1 首",
                    artist = "VV音乐局",
                    duration = 242L,
                    sourceUrl = "https://www.bilibili.com/video/BV1CL${stableHex("${collectionId}_1", 6)}",
                    album = collectionTitle,
                    collectionId = collectionId,
                    collectionTitle = collectionTitle,
                ),
                ResolvedBiliCandidate(
                    bvid = "BV1CL${stableHex("${collectionId}_2", 6)}",
                    cid = 410_002L + (numericId % 1000L),
                    page = 2,
                    title = "$collectionTitle · 第 2 首",
                    artist = "VV音乐局",
                    duration = 258L,
                    sourceUrl = "https://www.bilibili.com/video/BV1CL${stableHex("${collectionId}_2", 6)}",
                    album = collectionTitle,
                    collectionId = collectionId,
                    collectionTitle = collectionTitle,
                ),
                ResolvedBiliCandidate(
                    bvid = "BV1CL${stableHex("${collectionId}_3", 6)}",
                    cid = 410_003L + (numericId % 1000L),
                    page = 3,
                    title = "$collectionTitle · 第 3 首",
                    artist = "VV音乐局",
                    duration = 275L,
                    sourceUrl = "https://www.bilibili.com/video/BV1CL${stableHex("${collectionId}_3", 6)}",
                    album = collectionTitle,
                    collectionId = collectionId,
                    collectionTitle = collectionTitle,
                ),
            )
            return@withLock ResolveInputOutcome(
                title = collectionTitle,
                artist = "VV音乐局",
                isMultiPart = items.size > 1,
                collectionId = collectionId,
                collectionKind = collectionKind,
                items = items,
            )
        }

        // 2. Multi-line / multi-token batch video input
        val batchTokens = ShareUrlExtractor.extractBatchTokens(trimmed)
        if (batchTokens.size >= 2) {
            val items = batchTokens.mapIndexed { idx, token ->
                val bvid = ShareUrlExtractor.extractBvid(token) ?: "BV1BT${stableHex("${idx}_$token", 6)}"
                val page = ShareUrlExtractor.extractPageParam(token) ?: (idx + 1)
                val cid = (bvid.hashCode().toLong() and 0x7FFF_FFFFL) + 100_000L + idx
                ResolvedBiliCandidate(
                    bvid = bvid,
                    cid = cid,
                    page = page,
                    title = "批量音频 ${idx + 1} · $bvid",
                    artist = "BiliWave 批量解析",
                    duration = 215L + idx * 12L,
                    sourceUrl = "https://www.bilibili.com/video/$bvid",
                )
            }
            return@withLock ResolveInputOutcome(
                title = "批量导入（共 ${items.size} 首曲目）",
                artist = "多来源批量",
                isMultiPart = items.size > 1,
                collectionKind = "batch",
                items = items,
            )
        }

        // 3. Single video (attaches demo ugc_season metadata for Decision A-02 testing)
        val extracted = ShareUrlExtractor.extract(trimmed) ?: trimmed
        val bvid = ShareUrlExtractor.extractBvid(extracted) ?: "BV1BW${stableHex(extracted, 6)}"
        val requestedPage = ShareUrlExtractor.extractPageParam(extracted)
        val cid = (bvid.hashCode().toLong() and 0x7FFF_FFFFL) + 100_000L
        val singleItem = ResolvedBiliCandidate(
            bvid = bvid,
            cid = cid,
            page = requestedPage ?: 1,
            title = "B 站音频 · $bvid",
            artist = "BiliWave 解析预览",
            cover = "",
            duration = 238L,
            sourceUrl = "https://www.bilibili.com/video/$bvid",
            album = "B 站音频 · $bvid",
        )
        val seasonId = 5001L
        val seasonCollectionId = "bili_season_$seasonId"
        val seasonTitle = "录音棚精选合集 · $bvid"
        val seasonItems = listOf(
            singleItem.copy(
                page = 1,
                album = seasonTitle,
                collectionId = seasonCollectionId,
                collectionTitle = seasonTitle,
            ),
            ResolvedBiliCandidate(
                bvid = "BV1SN${stableHex("${bvid}_2", 6)}",
                cid = cid + 1L,
                page = 2,
                title = "合集曲目 2 · 星海漫游",
                artist = "BiliWave 解析预览",
                duration = 251L,
                sourceUrl = "https://www.bilibili.com/video/BV1SN${stableHex("${bvid}_2", 6)}",
                album = seasonTitle,
                collectionId = seasonCollectionId,
                collectionTitle = seasonTitle,
            ),
            ResolvedBiliCandidate(
                bvid = "BV1SN${stableHex("${bvid}_3", 6)}",
                cid = cid + 2L,
                page = 3,
                title = "合集曲目 3 · 拂晓之歌",
                artist = "BiliWave 解析预览",
                duration = 264L,
                sourceUrl = "https://www.bilibili.com/video/BV1SN${stableHex("${bvid}_3", 6)}",
                album = seasonTitle,
                collectionId = seasonCollectionId,
                collectionTitle = seasonTitle,
            ),
        )
        ResolveInputOutcome(
            title = singleItem.title,
            artist = singleItem.artist,
            cover = singleItem.cover,
            isMultiPart = false,
            requestedPage = requestedPage,
            season = ResolvedSeasonData(
                seasonId = seasonId,
                collectionId = seasonCollectionId,
                title = seasonTitle,
                artist = singleItem.artist,
                cover = singleItem.cover,
                items = seasonItems,
            ),
            items = listOf(singleItem),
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
                    val matchesExisting: (TrackItem) -> Boolean = {
                        it.source == "bilibili" &&
                            it.bvid == item.bvid &&
                            it.isChapter != true &&
                            if (item.cid != 0L) it.cid == item.cid else it.page == item.page
                    }
                    mutableTracks.firstOrNull(matchesExisting) ?: newlyCreated.firstOrNull(matchesExisting)
                } else {
                    null
                }
                if (existing != null) {
                    val incomingColId = item.collectionId?.trim()?.takeIf { it.isNotEmpty() }
                    val incomingColTitle = item.collectionTitle?.trim()?.takeIf { it.isNotEmpty() }
                    if (existing.collectionId.isNullOrBlank() && incomingColId != null) {
                        val reattached = existing.copy(
                            page = if (item.page > 0) item.page else existing.page,
                            collectionId = incomingColId,
                            collectionTitle = incomingColTitle ?: existing.collectionTitle,
                            album = existing.album.ifBlank { incomingColTitle.orEmpty() },
                        )
                        val existingIdx = mutableTracks.indexOfFirst { it.id == existing.id }
                        if (existingIdx >= 0) {
                            mutableTracks[existingIdx] = reattached
                        } else {
                            val newIdx = newlyCreated.indexOfFirst { it.id == existing.id }
                            if (newIdx >= 0) newlyCreated[newIdx] = reattached
                        }
                        addedOrReused += reattached
                    } else {
                        addedOrReused += existing
                    }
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

    override suspend fun importTracksV2(
        items: List<TrackImportInput>,
        playlistId: String?,
        newPlaylistName: String?,
    ): TrackImportOutcome {
        val added = importTracks(items, playlistId, newPlaylistName)
        val playlist = mutex.withLock {
            when {
                !newPlaylistName.isNullOrBlank() -> document.playlists.firstOrNull { it.name == newPlaylistName.trim() }
                !playlistId.isNullOrBlank() -> document.playlists.firstOrNull { it.id == playlistId }
                else -> null
            }
        }
        return TrackImportOutcome(added = added, playlist = playlist)
    }

    override suspend fun cleanTrackNamesByIds(trackIds: List<String>): CleanTrackNamesOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val filter = trackIds.filter { it.isNotBlank() }.toSet()
            var cleanedCount = 0
            val bracketNoise = Regex("""【[^】]*(?:Hi-?Res|无损|4K|MV|官方|纯享|现场|Live|音频)[^】]*】""", RegexOption.IGNORE_CASE)
            val nextTracks = document.tracks.map { track ->
                if (filter.isNotEmpty() && track.id !in filter) return@map track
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
            CleanTrackNamesOutcome(cleaned = cleanedCount, tracks = document.tracks)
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
                source = "自定义歌词",
                offsetSec = offsetSec,
                lines = lines,
                isCustom = true,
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
        demoCreatedFavFolders()
    }

    override suspend fun getFavoriteFoldersV2(includeCollected: Boolean): FavFoldersBundle = mutex.withLock {
        FavFoldersBundle(
            folders = demoCreatedFavFolders(),
            collectedFolders = if (includeCollected) demoCollectedFavFolders() else emptyList(),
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

    override suspend fun getCollectionItemsV2(
        mediaId: Long,
        kind: FavFolderKind,
        upperMid: Long?,
        page: Int,
        fetchAll: Boolean,
    ): FavItemsPage = mutex.withLock {
        val safePage = page.coerceAtLeast(1)
        val allItems = demoItemsForCollection(mediaId, kind)
        if (allItems.isEmpty()) {
            return@withLock FavItemsPage(items = emptyList(), hasMore = false)
        }
        if (fetchAll) {
            return@withLock FavItemsPage(items = allItems, hasMore = false)
        }
        val pageSize = 2
        val fromIdx = (safePage - 1) * pageSize
        if (fromIdx >= allItems.size) {
            return@withLock FavItemsPage(items = emptyList(), hasMore = false)
        }
        val toIdx = (fromIdx + pageSize).coerceAtMost(allItems.size)
        FavItemsPage(
            items = allItems.subList(fromIdx, toIdx),
            hasMore = toIdx < allItems.size,
        )
    }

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

    override suspend fun importSanitizedLibraryJson(rawJson: String): LibrarySnapshot =
        importSanitizedLibraryJson(rawJson, LibraryImportMode.REPLACE)

    override suspend fun importSanitizedLibraryJson(
        rawJson: String,
        mode: LibraryImportMode,
    ): LibrarySnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitialized()
            val imported = LibrarySanitizer.parseSanitizedImport(rawJson)
            var skippedDeadLocal = 0
            val droppedIds = hashSetOf<String>()
            val sanitizedIncomingTracks = buildList {
                for (track in imported.tracks) {
                    if (track.source == "local") {
                        val validFile = track.localPath?.let(::File)?.takeIf { it.exists() && it.isFile }
                        if (validFile != null) {
                            add(track.copy(localPath = validFile.absolutePath))
                        } else {
                            skippedDeadLocal++
                            if (track.id.isNotBlank()) droppedIds += track.id
                        }
                    } else {
                        add(track.copy(localPath = null))
                    }
                }
            }
            val cleanedIncomingPlaylists = imported.playlists.map { pl ->
                pl.copy(trackIds = pl.trackIds.filterNot { it in droppedIds })
            }

            val report = when (mode) {
                LibraryImportMode.REPLACE -> {
                    val mergedSettings = imported.settings.copy(
                        dedeUserId = document.settings.dedeUserId,
                        user = document.settings.user,
                        hasCookie = hasStoredCookie(),
                    )
                    document = imported.copy(
                        tracks = sanitizedIncomingTracks,
                        playlists = cleanedIncomingPlaylists,
                        settings = mergedSettings,
                    )
                    SanitizedImportReport(
                        mode = LibraryImportMode.REPLACE.wireValue,
                        importedTracks = sanitizedIncomingTracks.size,
                        skippedDeadLocalTracks = skippedDeadLocal,
                        importedPlaylists = cleanedIncomingPlaylists.size,
                    )
                }
                LibraryImportMode.MERGE -> {
                    val idRemap = hashMapOf<String, String>()
                    val addedTracks = mutableListOf<TrackItem>()
                    for (track in sanitizedIncomingTracks) {
                        val existing = (document.tracks + addedTracks).firstOrNull { candidate ->
                            (track.id.isNotBlank() && candidate.id == track.id) ||
                                (track.source == "bilibili" &&
                                    track.bvid.isNotBlank() &&
                                    track.isChapter != true &&
                                    candidate.isChapter != true &&
                                    candidate.bvid == track.bvid &&
                                    if (track.cid != 0L) candidate.cid == track.cid else candidate.page == track.page)
                        }
                        if (existing != null) {
                            if (track.id.isNotBlank() && track.id != existing.id) {
                                idRemap[track.id] = existing.id
                            }
                        } else {
                            addedTracks += track.copy(id = track.id.ifBlank { "tr_${randomHex(10)}" })
                        }
                    }
                    val mergedTracks = addedTracks + document.tracks
                    val validTrackIds = mergedTracks.mapTo(hashSetOf()) { it.id }
                    val mergedPlaylists = document.playlists.toMutableList()
                    var touchedPlaylists = 0
                    for (pl in cleanedIncomingPlaylists) {
                        val normalizedIds = pl.trackIds
                            .map { idRemap[it] ?: it }
                            .filter { it in validTrackIds }
                            .distinct()
                        val existingIdx = mergedPlaylists.indexOfFirst { pl.id.isNotBlank() && it.id == pl.id }
                        if (existingIdx >= 0) {
                            val existing = mergedPlaylists[existingIdx]
                            mergedPlaylists[existingIdx] = existing.copy(
                                trackIds = (existing.trackIds + normalizedIds).distinct(),
                            )
                        } else {
                            mergedPlaylists += pl.copy(
                                id = pl.id.ifBlank { "pl_${randomHex(10)}" },
                                trackIds = normalizedIds,
                            )
                        }
                        touchedPlaylists++
                    }
                    val mergedUps = (document.settings.priorityUps + imported.settings.priorityUps)
                        .distinctBy { it.mid }
                    document = document.copy(
                        tracks = mergedTracks,
                        playlists = mergedPlaylists,
                        settings = document.settings.copy(priorityUps = mergedUps, hasCookie = hasStoredCookie()),
                    )
                    SanitizedImportReport(
                        mode = LibraryImportMode.MERGE.wireValue,
                        importedTracks = addedTracks.size,
                        skippedDeadLocalTracks = skippedDeadLocal,
                        importedPlaylists = touchedPlaylists,
                    )
                }
            }
            saveDocumentAtomic()
            snapshotUnlocked(importReport = report)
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
                degradedFromCorrupt = false
                corruptBackupPath = null
                document = loaded.copy(
                    settings = loaded.settings.copy(hasCookie = hasStoredCookie()),
                )
                return
            }
            val backupFile = File(file.parentFile, "library.json.corrupt.${System.currentTimeMillis() / 1000L}")
            runCatching { file.copyTo(backupFile, overwrite = true) }
            degradedFromCorrupt = true
            corruptBackupPath = backupFile.takeIf { it.exists() }?.absolutePath
            document = LibraryDocumentV1(
                version = 1,
                tracks = emptyList(),
                playlists = emptyList(),
                settings = SettingsViewData(
                    buvid3 = "${UUID.randomUUID()}infoc",
                    hasCookie = hasStoredCookie(),
                ),
            )
            return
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

    private fun snapshotUnlocked(importReport: SanitizedImportReport? = null): LibrarySnapshot {
        val settings = document.settings.copy(hasCookie = hasStoredCookie())
        return LibrarySnapshot(
            tracks = document.tracks,
            playlists = document.playlists,
            settings = settings,
            cacheStats = computeCacheStatsUnlocked(),
            degradedFromCorrupt = degradedFromCorrupt,
            corruptBackupPath = corruptBackupPath,
            importReport = importReport,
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

        private fun demoCreatedFavFolders(): List<FavFolderItem> = listOf(
            FavFolderItem(
                id = 1001L,
                mediaId = 1001L,
                title = "深夜循环 · 无损精选",
                mediaCount = 4,
                kind = FavFolderKind.CREATED.wireValue,
            ),
            FavFolderItem(
                id = 1002L,
                mediaId = 1002L,
                title = "ACG / 日系现场合集",
                mediaCount = 2,
                kind = FavFolderKind.CREATED.wireValue,
            ),
        )

        private fun demoCollectedFavFolders(): List<FavFolderItem> = listOf(
            // Intentionally shares numeric id=1001L with created folder 1001L to exercise compositeKey.
            FavFolderItem(
                id = 1001L,
                mediaId = 1001L,
                title = "百万录音棚 · 追更合集",
                mediaCount = 3,
                kind = FavFolderKind.SEASON.wireValue,
                upperName = "JLRS-jayfm",
                upperMid = 3_493_082_817_366_845L,
            ),
            FavFolderItem(
                id = 2002L,
                mediaId = 2002L,
                title = "日系器乐精选夹（订阅）",
                mediaCount = 2,
                kind = FavFolderKind.COLLECTED_FOLDER.wireValue,
                upperName = "星夜乐团",
                upperMid = 88_002L,
            ),
            FavFolderItem(
                id = 2099L,
                mediaId = 2099L,
                title = "已失效的旧合集",
                mediaCount = 0,
                kind = FavFolderKind.SEASON.wireValue,
                upperName = "已注销UP",
                upperMid = 99_999L,
                invalid = true,
            ),
        )

        private fun demoItemsForCollection(mediaId: Long, kind: FavFolderKind): List<DiscoverItem> = when (kind) {
            FavFolderKind.SEASON -> when (mediaId) {
                1001L -> listOf(
                    DiscoverItem(
                        bvid = "BV1SN1001001",
                        cid = 501_001L,
                        title = "七里香 · 百万录音棚 Hi-Res",
                        artist = "JLRS-jayfm",
                        duration = 295L,
                        playCount = 521_000L,
                        tag = "合集",
                        sourceUrl = "https://www.bilibili.com/video/BV1SN1001001",
                    ),
                    DiscoverItem(
                        bvid = "BV1SN1001002",
                        cid = 501_002L,
                        title = "夜曲 · 百万录音棚重制母带",
                        artist = "JLRS-jayfm",
                        duration = 228L,
                        playCount = 489_000L,
                        tag = "合集",
                        sourceUrl = "https://www.bilibili.com/video/BV1SN1001002",
                    ),
                    DiscoverItem(
                        bvid = "BV1SN1001003",
                        cid = 501_003L,
                        title = "一路向北 · 棚录无损现场",
                        artist = "JLRS-jayfm",
                        duration = 294L,
                        playCount = 410_000L,
                        tag = "合集",
                        sourceUrl = "https://www.bilibili.com/video/BV1SN1001003",
                    ),
                )
                else -> emptyList()
            }
            FavFolderKind.COLLECTED_FOLDER -> when (mediaId) {
                2002L -> listOf(
                    DiscoverItem(
                        bvid = "BV1CF2002001",
                        cid = 601_001L,
                        title = "Summer · 久石让交响弦乐版",
                        artist = "星夜乐团",
                        duration = 212L,
                        playCount = 264_000L,
                        tag = "订阅",
                        sourceUrl = "https://www.bilibili.com/video/BV1CF2002001",
                    ),
                    DiscoverItem(
                        bvid = "BV1CF2002002",
                        cid = 601_002L,
                        title = "Merry Christmas Mr. Lawrence · 钢琴独奏",
                        artist = "星夜乐团",
                        duration = 278L,
                        playCount = 318_000L,
                        tag = "订阅",
                        sourceUrl = "https://www.bilibili.com/video/BV1CF2002002",
                    ),
                )
                else -> emptyList()
            }
            FavFolderKind.CREATED -> when (mediaId) {
                1001L -> defaultDiscoverFeed()
                1002L -> defaultDiscoverFeed().filterIndexed { idx, _ -> idx % 2 == 1 }
                else -> emptyList()
            }
        }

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
