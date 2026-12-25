package com.biliwave.android.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import com.biliwave.android.core.CacheStatsData
import com.biliwave.android.core.TrackItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.TreeSet

/**
 * Dynamic LRU [CacheEvictor] whose capacity limit can be changed at runtime from Settings
 * without releasing or recreating [SimpleCache] while playback is active.
 */
@OptIn(UnstableApi::class)
class DynamicLruCacheEvictor(
    initialMaxBytes: Long,
) : CacheEvictor {

    @Volatile
    private var maxBytes: Long = initialMaxBytes

    private val lock = Any()
    private val leastRecentlyUsed = TreeSet<CacheSpan> { lhs, rhs ->
        val cmp = lhs.lastTouchTimestamp.compareTo(rhs.lastTouchTimestamp)
        if (cmp == 0) lhs.compareTo(rhs) else cmp
    }
    private var currentSize: Long = 0L

    fun setMaxBytes(newMaxBytes: Long) {
        maxBytes = newMaxBytes
    }

    fun getMaxBytes(): Long = maxBytes

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) {
            evictCache(cache, length)
        }
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            leastRecentlyUsed.add(span)
            currentSize += span.length
        }
        evictCache(cache, 0L)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            if (leastRecentlyUsed.remove(span)) {
                currentSize = (currentSize - span.length).coerceAtLeast(0L)
            }
        }
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    fun enforceLimit(cache: Cache) {
        evictCache(cache, 0L)
    }

    private fun evictCache(cache: Cache, requiredSpace: Long) {
        val limit = maxBytes
        if (limit <= 0L || limit == Long.MAX_VALUE) return
        // BW-012: bounded loop + no-progress guard so a Cache.removeSpan() that silently returns
        // without calling onSpanRemoved() can never spin forever inside SimpleCache's lock.
        val maxIterations = synchronized(lock) { leastRecentlyUsed.size }
        var iterations = 0
        while (iterations < maxIterations) {
            iterations++
            val candidate = synchronized(lock) {
                if (currentSize + requiredSpace <= limit || leastRecentlyUsed.isEmpty()) {
                    null
                } else {
                    leastRecentlyUsed.first()
                }
            } ?: break
            val failed = runCatching { cache.removeSpan(candidate) }.isFailure
            val madeNoProgress = synchronized(lock) {
                val stillPresent = leastRecentlyUsed.firstOrNull() === candidate
                if (failed || stillPresent) {
                    if (leastRecentlyUsed.remove(candidate)) {
                        currentSize = (currentSize - candidate.length).coerceAtLeast(0L)
                    }
                    stillPresent && !failed
                } else {
                    false
                }
            }
            if (madeNoProgress) {
                break
            }
        }
    }
}

/**
 * Process-scoped Media3 [SimpleCache] manager implementing DEC-03 Plan A ("边播边缓存").
 *
 * - Stores streamed Bilibili audio chunks under deterministic per-track cache keys
 *   (`bw_track_<cacheKeyOrTrackId>`), so CDN URL rotation never invalidates cached tracks.
 * - Supports live `autoCache` toggle, dynamic `maxCacheMB` limit (-1 = unlimited, 0 = disabled),
 *   accurate disk usage & cached-track inventory, and one-click cache wipe.
 */
@OptIn(UnstableApi::class)
class MediaCacheManager(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val cacheRoot = File(appContext.cacheDir, CACHE_DIR_NAME)
    private val legacyAudioCacheDir = File(appContext.cacheDir, "audio")

    @Volatile
    private var autoCacheEnabled: Boolean = true

    @Volatile
    private var maxCacheMb: Long = DEFAULT_MAX_CACHE_MB

    private val evictor = DynamicLruCacheEvictor(mbToBytes(DEFAULT_MAX_CACHE_MB))

    private val databaseProvider by lazy { StandaloneDatabaseProvider(appContext) }

    val cache: SimpleCache by lazy {
        cacheRoot.mkdirs()
        SimpleCache(cacheRoot, evictor, databaseProvider)
    }

    private val _stats = MutableStateFlow(CacheStatsData())
    val stats: StateFlow<CacheStatsData> = _stats.asStateFlow()

    private val _cachedKeys = MutableStateFlow<Set<String>>(emptySet())
    val cachedKeys: StateFlow<Set<String>> = _cachedKeys.asStateFlow()

    fun isAutoCacheEnabled(): Boolean = autoCacheEnabled

    fun maxCacheMB(): Long = maxCacheMb

    fun updateSettings(autoCache: Boolean, maxCacheMB: Long) {
        autoCacheEnabled = autoCache
        maxCacheMb = if (maxCacheMB < 0L) UNLIMITED_CACHE_MB else maxCacheMB
        evictor.setMaxBytes(mbToBytes(maxCacheMb))
        runCatching {
            evictor.enforceLimit(cache)
            refreshStats()
        }
    }

    fun isTrackCached(track: TrackItem): Boolean {
        if (!track.localPath.isNullOrBlank()) return true
        val key = cacheKeyForTrack(track)
        // F-03: UI/threads read ONLY the in-memory snapshot. Disk span scanning stays in
        // `refreshStats()`/`computeStats()` on Dispatchers.IO, never on the main thread.
        return _cachedKeys.value.contains(key)
    }

    fun isKeyCachedOnDisk(cacheKey: String): Boolean {
        return runCatching {
            val spans = cache.getCachedSpans(cacheKey)
            if (spans.isEmpty()) return false
            val cachedBytes = spans.sumOf { it.length }
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
            isFullyCached(cachedBytes = cachedBytes, contentLength = contentLength)
        }.getOrDefault(false)
    }

    fun hasAnyCachedBytes(cacheKey: String): Boolean {
        return runCatching {
            cache.getCachedSpans(cacheKey).any { it.length > 0L }
        }.getOrDefault(false)
    }

    fun removeTrackCache(track: TrackItem) {
        val key = cacheKeyForTrack(track)
        runCatching {
            cache.removeResource(key)
            refreshStats()
        }
    }

    fun removeCacheKey(cacheKey: String) {
        runCatching {
            cache.removeResource(cacheKey)
            refreshStats()
        }
    }

    fun refreshStats(): CacheStatsData {
        val computed = computeStats()
        _stats.value = computed
        return computed
    }

    fun computeStats(): CacheStatsData {
        val cacheEntries = mutableListOf<CacheEntryInspection>()
        runCatching {
            val allKeys = cache.keys.toList()
            for (key in allKeys) {
                val spans = cache.getCachedSpans(key)
                val keyBytes = spans.sumOf { it.length }
                val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                cacheEntries += CacheEntryInspection(
                    key = key,
                    cachedBytes = keyBytes,
                    contentLength = contentLength,
                )
            }
        }
        // Include any legacy Rust `cache/audio` files if present so reported usage is honest.
        val legacyFiles = mutableListOf<Pair<String, Long>>()
        runCatching {
            legacyAudioCacheDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") }
                .orEmpty()
                .forEach { file ->
                    legacyFiles += (file.nameWithoutExtension to file.length())
                }
        }
        val inventory = aggregateCacheEntries(cacheEntries = cacheEntries, legacyFiles = legacyFiles)
        _cachedKeys.value = inventory.fullyCachedKeys
        _stats.value = inventory.stats
        return inventory.stats
    }

    fun clearAll(): CacheStatsData {
        runCatching {
            val allKeys = cache.keys.toList()
            for (key in allKeys) {
                runCatching { cache.removeResource(key) }
            }
        }
        runCatching {
            legacyAudioCacheDir.listFiles()?.forEach { file ->
                if (file.isFile) file.delete()
            }
        }
        _cachedKeys.value = emptySet()
        val empty = CacheStatsData(cachedCount = 0, cachedBytes = 0L)
        _stats.value = empty
        return empty
    }

    internal data class CacheEntryInspection(
        val key: String,
        val cachedBytes: Long,
        val contentLength: Long,
    )

    internal data class ComputedCacheInventory(
        val stats: CacheStatsData,
        val fullyCachedKeys: Set<String>,
    )

    companion object {
        const val CACHE_DIR_NAME = "media3_audio_cache"
        const val CACHE_KEY_PREFIX = "bw_track_"
        const val DEFAULT_MAX_CACHE_MB = 500L
        const val UNLIMITED_CACHE_MB = -1L

        /**
         * Returns true ONLY when the total content length is known and every byte is on disk (`AU-02`).
         * Prevents partial 2-second playback spans from lighting up the offline-cached checkmark.
         */
        internal fun isFullyCached(cachedBytes: Long, contentLength: Long): Boolean =
            contentLength > 0L && cachedBytes >= contentLength

        /**
         * Aggregates disk usage (`cachedCount`/`cachedBytes` includes partial spans for honest
         * storage accounting) separately from `fullyCachedKeys` (strictly complete tracks, `AU-02`).
         */
        internal fun aggregateCacheEntries(
            cacheEntries: List<CacheEntryInspection>,
            legacyFiles: List<Pair<String, Long>> = emptyList(),
        ): ComputedCacheInventory {
            var count = 0
            var bytes = 0L
            val fullyCached = linkedSetOf<String>()
            for (entry in cacheEntries) {
                if (entry.cachedBytes > 0L) {
                    count++
                    bytes += entry.cachedBytes
                    if (isFullyCached(entry.cachedBytes, entry.contentLength)) {
                        fullyCached += entry.key
                    }
                }
            }
            for ((fileBaseName, fileLen) in legacyFiles) {
                if (fileLen > 0L) {
                    count++
                    bytes += fileLen
                    fullyCached += CACHE_KEY_PREFIX + fileBaseName
                }
            }
            return ComputedCacheInventory(
                stats = CacheStatsData(cachedCount = count, cachedBytes = bytes),
                fullyCachedKeys = fullyCached,
            )
        }

        /**
         * Active cache limit presets shown when auto-cache is enabled.
         * Uses [UNLIMITED_CACHE_MB] (-1) for "不限制" to match `biliwave-core`
         * (`0` disables auto-cache; negative means unlimited).
         */
        val CACHE_LIMIT_OPTIONS_MB: List<Long> = listOf(300L, 500L, 1024L, UNLIMITED_CACHE_MB)

        fun formatCacheLimitLabel(mb: Long): String = when {
            mb < 0L -> "不限制"
            mb == 0L -> "不缓存"
            mb >= 1024L && mb % 1024L == 0L -> "${mb / 1024L} GB"
            else -> "$mb MB"
        }

        fun effectiveActiveCacheLimitMb(mb: Long): Long = if (mb <= 0L) UNLIMITED_CACHE_MB else mb

        fun cacheKeyForTrack(track: TrackItem): String {
            val logicalId = track.cacheKey?.takeIf { it.isNotBlank() } ?: track.id
            return "$CACHE_KEY_PREFIX$logicalId"
        }

        fun cacheKeyForTrackId(trackId: String, sharedCacheKey: String? = null): String {
            val logicalId = sharedCacheKey?.takeIf { it.isNotBlank() } ?: trackId
            return "$CACHE_KEY_PREFIX$logicalId"
        }

        internal fun mbToBytes(mb: Long): Long {
            if (mb <= 0L) return Long.MAX_VALUE
            return mb * 1024L * 1024L
        }
    }
}
