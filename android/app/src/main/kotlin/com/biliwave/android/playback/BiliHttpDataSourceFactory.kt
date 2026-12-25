package com.biliwave.android.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.ResolvedStream
import com.biliwave.android.core.previewTrackId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * Custom internal URI scheme for Media3 Timeline entries (`biliwave://track/{trackId}`),
 * allowing ALL online Bilibili tracks in the queue to live inside ExoPlayer's native Timeline
 * and resolve fresh CDN URLs lazily via [ResolvingDataSource] during playback or track switch.
 */
object BiliWaveStreamUri {
    const val SCHEME = "biliwave"
    const val HOST_TRACK = "track"
    const val HOST_PREVIEW = "preview"

    data class PreviewRef(
        val bvid: String,
        val cid: Long,
    )

    fun buildTrackUri(trackId: String): Uri =
        Uri.Builder()
            .scheme(SCHEME)
            .authority(HOST_TRACK)
            .appendPath(trackId)
            .build()

    fun buildTrackUriString(trackId: String): String = "$SCHEME://$HOST_TRACK/$trackId"

    fun extractTrackId(uri: Uri?): String? {
        if (uri == null || uri.scheme != SCHEME || uri.host != HOST_TRACK) return null
        return uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
    }

    fun extractTrackIdFromString(rawUri: String?): String? {
        if (rawUri.isNullOrBlank()) return null
        val prefix = "$SCHEME://$HOST_TRACK/"
        if (!rawUri.startsWith(prefix)) return null
        return rawUri.removePrefix(prefix).substringBefore('?').substringBefore('/').takeIf { it.isNotBlank() }
    }

    fun buildPreviewUri(bvid: String, cid: Long): Uri =
        Uri.Builder()
            .scheme(SCHEME)
            .authority(HOST_PREVIEW)
            .appendPath(bvid)
            .appendPath(cid.toString())
            .build()

    fun buildPreviewUriString(bvid: String, cid: Long): String =
        "$SCHEME://$HOST_PREVIEW/$bvid/$cid"

    fun isPreviewUri(uri: Uri?): Boolean {
        return uri != null && uri.scheme == SCHEME && uri.host == HOST_PREVIEW
    }

    fun extractPreviewRef(uri: Uri?): PreviewRef? {
        if (!isPreviewUri(uri)) return null
        val segments = uri!!.pathSegments
        val bvid = segments.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val cid = segments.getOrNull(1)?.toLongOrNull() ?: 0L
        return PreviewRef(bvid = bvid, cid = cid)
    }
}

/**
 * Bounded process-local LRU registry mapping active Bilibili stream URLs/trackIds to their
 * per-stream HTTP headers (`User-Agent`, `Referer`, `Origin`, and optional `Cookie`).
 *
 * - Bounded to [MAX_ENTRIES] (32) entries so long listening sessions never grow memory unboundedly.
 * - Cookies are strictly restricted to trusted Bilibili CDN/API hosts.
 */
object StreamHeaderRegistry {
    const val MAX_ENTRIES = 32

    private val lock = Any()
    private val headersByKey = object : LinkedHashMap<String, Map<String, String>>(MAX_ENTRIES + 4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    fun register(url: String, headers: Map<String, String>, trackId: String? = null) {
        if (url.isBlank() && trackId.isNullOrBlank()) return
        val copy = headers.toMap()
        synchronized(lock) {
            if (url.isNotBlank()) {
                headersByKey[url] = copy
            }
            if (!trackId.isNullOrBlank()) {
                headersByKey["track:$trackId"] = copy
            }
        }
    }

    fun resolveFor(uri: Uri?, trackId: String? = null): Map<String, String> =
        resolveForUrl(uri?.toString(), trackId)

    fun resolveForUrl(rawUrl: String?, trackId: String? = null): Map<String, String> {
        val base = BiliHeaderConstants.defaultStreamHeaders()
        val extra = synchronized(lock) {
            rawUrl?.let { headersByKey[it] }
                ?: trackId?.let { headersByKey["track:$it"] }
        } ?: return base

        val host = extractHost(rawUrl)
        val trustedForCookie = isTrustedBilibiliHost(host)
        val merged = LinkedHashMap<String, String>(base.size + extra.size)
        merged.putAll(base)
        for ((k, v) in extra) {
            if (k.equals(BiliHeaderConstants.HEADER_COOKIE, ignoreCase = true) && !trustedForCookie) {
                continue
            }
            merged[k] = v
        }
        return merged
    }

    fun size(): Int = synchronized(lock) { headersByKey.size }

    fun clear() {
        synchronized(lock) {
            headersByKey.clear()
        }
    }

    internal fun extractHost(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        return runCatching { URI(rawUrl).host?.lowercase().orEmpty() }.getOrDefault("")
    }

    internal fun isTrustedBilibiliHost(host: String): Boolean {
        val clean = host.trim().lowercase()
        if (clean.isEmpty()) return false
        return TRUSTED_HOST_SUFFIXES.any { suffix ->
            clean == suffix || clean.endsWith(".$suffix")
        }
    }

    private val TRUSTED_HOST_SUFFIXES = listOf(
        "bilibili.com",
        "bilivideo.com",
        "bilivideo.cn",
        "hdslb.com",
        "acgvideo.com",
        "akamaized.net",
    )
}

/**
 * Bounded process-local cache of resolved streams with proactive expiration tracking and
 * `forceRefresh` signaling between [PlaybackController] (403 recovery) and [ResolvingDataSource].
 */
object StreamResolutionRegistry {
    const val MAX_ENTRIES = 64

    fun interface Listener {
        fun onStreamResolved(trackId: String, stream: ResolvedStream)
    }

    private val lock = Any()
    private val resolvedByTrack = object : LinkedHashMap<String, ResolvedStream>(MAX_ENTRIES + 4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedStream>?): Boolean {
            return size > MAX_ENTRIES
        }
    }
    private val previewStoredAtEpochSec = HashMap<String, Long>()
    private val forceRefreshPending = mutableSetOf<String>()
    private val listeners = CopyOnWriteArraySet<Listener>()
    /**
     * Secondary index `SimpleCache key -> canonical trackId` (`L-04`).
     *
     * Chapter slices and shared-cache tracks have `track.cacheKey != track.id`, so deriving the
     * track ID by stripping the `bw_track_` prefix produced the shared key and lost every
     * `backupUrls` / per-stream header entry. The index is populated both when a stream is
     * resolved (where the real `DataSpec.key` is known) and when a MediaItem is built.
     */
    private val trackIdByCacheKey = HashMap<String, String>()

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun put(trackId: String, stream: ResolvedStream, cacheKey: String? = null) {
        synchronized(lock) {
            resolvedByTrack[trackId] = stream
            if (stream.isPreview) {
                previewStoredAtEpochSec[trackId] = System.currentTimeMillis() / 1000L
            } else {
                previewStoredAtEpochSec.remove(trackId)
            }
            forceRefreshPending.remove(trackId)
            registerCacheKeyLocked(cacheKey, trackId)
            registerCacheKeyLocked(MediaCacheManager.cacheKeyForTrackId(trackId), trackId)
            if (trackIdByCacheKey.size > MAX_ENTRIES * 4) {
                val liveIds = resolvedByTrack.keys
                trackIdByCacheKey.entries.removeAll { it.value !in liveIds }
                previewStoredAtEpochSec.keys.retainAll(liveIds)
            }
        }
        if (stream.headers.isNotEmpty()) {
            StreamHeaderRegistry.register(stream.url, stream.headers, trackId = trackId)
            stream.backupUrls.forEach { backup ->
                if (backup.isNotBlank()) {
                    StreamHeaderRegistry.register(backup, stream.headers, trackId = trackId)
                }
            }
        }
        listeners.forEach { it.onStreamResolved(trackId, stream) }
    }

    fun getBackupUrls(trackId: String): List<String> = synchronized(lock) {
        resolvedByTrack[trackId]?.backupUrls.orEmpty()
    }

    /** Associates an arbitrary `SimpleCache` key with its canonical track ID (`L-04`). */
    fun registerCacheKey(cacheKey: String?, trackId: String) {
        if (cacheKey.isNullOrBlank() || trackId.isBlank()) return
        synchronized(lock) { registerCacheKeyLocked(cacheKey, trackId) }
    }

    fun resolveTrackIdForKey(cacheKey: String?): String? {
        if (cacheKey.isNullOrBlank()) return null
        return synchronized(lock) { trackIdByCacheKey[cacheKey] }
    }

    /** Backup CDN URLs keyed by the real `SimpleCache` key (never assumptions about ID shape). */
    fun getBackupUrlsForKey(cacheKey: String?): List<String> {
        val trackId = resolveTrackIdForKey(cacheKey)
            ?: cacheKey?.removePrefix(MediaCacheManager.CACHE_KEY_PREFIX)?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        return getBackupUrls(trackId)
    }

    fun getValid(trackId: String, nowEpochSec: Long = System.currentTimeMillis() / 1000L): ResolvedStream? {
        synchronized(lock) {
            if (forceRefreshPending.contains(trackId)) return null
            val cached = resolvedByTrack[trackId] ?: return null
            if (cached.isPreview) {
                val storedAt = previewStoredAtEpochSec[trackId] ?: nowEpochSec
                if (nowEpochSec - storedAt >= PREVIEW_STREAM_IN_MEMORY_TTL_SEC) {
                    resolvedByTrack.remove(trackId)
                    previewStoredAtEpochSec.remove(trackId)
                    return null
                }
            }
            if (cached.isExpired(nowEpochSec = nowEpochSec, safetyMarginSec = 120L)) {
                resolvedByTrack.remove(trackId)
                previewStoredAtEpochSec.remove(trackId)
                return null
            }
            return cached
        }
    }

    fun hasPendingForceRefresh(trackId: String): Boolean = synchronized(lock) {
        forceRefreshPending.contains(trackId)
    }

    fun requestForceRefresh(trackId: String) {
        synchronized(lock) {
            resolvedByTrack.remove(trackId)
            previewStoredAtEpochSec.remove(trackId)
            forceRefreshPending.add(trackId)
            removeCacheKeysLocked(trackId)
        }
    }

    fun consumeForceRefresh(trackId: String): Boolean {
        synchronized(lock) {
            return forceRefreshPending.remove(trackId)
        }
    }

    fun invalidate(trackId: String) {
        synchronized(lock) {
            resolvedByTrack.remove(trackId)
            previewStoredAtEpochSec.remove(trackId)
            forceRefreshPending.remove(trackId)
            removeCacheKeysLocked(trackId)
        }
    }

    fun clear() {
        synchronized(lock) {
            resolvedByTrack.clear()
            previewStoredAtEpochSec.clear()
            forceRefreshPending.clear()
            trackIdByCacheKey.clear()
        }
    }

    private const val PREVIEW_STREAM_IN_MEMORY_TTL_SEC = 60L

    private fun registerCacheKeyLocked(cacheKey: String?, trackId: String) {
        if (cacheKey.isNullOrBlank() || trackId.isBlank()) return
        trackIdByCacheKey[cacheKey] = trackId
    }

    private fun removeCacheKeysLocked(trackId: String) {
        trackIdByCacheKey.entries.removeAll { it.value == trackId }
    }
}

/**
 * Custom Media3 [DataSource.Factory] wrapping:
 * 1. Local `file://` / `content://` direct pass-through via [DefaultDataSource] (avoids duplicating local audio into cache).
 * 2. Media3 [CacheDataSource] backed by [MediaCacheManager.cache] (`SimpleCache`) using per-track cache keys
 *    so cached tracks play 100% offline with zero network calls and zero double-downloads.
 * 3. Upstream [ResolvingDataSource] that resolves `biliwave://track/{trackId}` lazily via [BiliWaveCoreGateway]
 *    (with proactive TTL refresh and 403 force-refresh support) and injects Bilibili CDN headers via [StreamHeaderRegistry].
 */
@OptIn(UnstableApi::class)
class BiliHttpDataSourceFactory(
    private val context: Context,
    private val gatewayProvider: () -> BiliWaveCoreGateway,
    private val cacheManager: MediaCacheManager,
    private val onCacheUpdated: (() -> Unit)? = null,
    private val onCacheKeyUpdated: ((String) -> Unit)? = null,
    private val streamingHttpClient: OkHttpClient = sharedStreamingOkHttpClient,
) : DataSource.Factory {

    private val appContext = context.applicationContext
    private val statsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val statsRefreshLock = Any()
    private val pendingCacheKeys = linkedSetOf<String>()
    private var pendingStatsRefreshJob: Job? = null

    /** Cancels background cache-stats refresh jobs when the owning PlaybackService is destroyed (`BW-085`). */
    fun release() {
        synchronized(statsRefreshLock) {
            pendingStatsRefreshJob?.cancel()
            pendingStatsRefreshJob = null
            pendingCacheKeys.clear()
        }
        statsScope.cancel()
    }

    /**
     * Batch V6 §6.3: incremental single-key cache check replacing full-directory scans on every
     * seek `close()`. Only triggers `cacheManager.refreshStats()` when a dirty key newly transitions
     * to fully cached on disk, eliminating repeated `SimpleCache.keys` / `listFiles()` scans during
     * scrubbing or seeking inside already-cached tracks.
     */
    private fun scheduleIncrementalCacheCheck(cacheKey: String) {
        if (cacheKey.isBlank()) return
        synchronized(statsRefreshLock) {
            pendingCacheKeys.add(cacheKey)
            pendingStatsRefreshJob?.cancel()
            pendingStatsRefreshJob = statsScope.launch {
                delay(CACHE_STATS_DEBOUNCE_MS)
                val keysToCheck = synchronized(statsRefreshLock) {
                    val snapshot = pendingCacheKeys.toList()
                    pendingCacheKeys.clear()
                    snapshot
                }
                if (keysToCheck.isEmpty()) return@launch
                runCatching {
                    val knownFullKeys = cacheManager.cachedKeys.value
                    val newlyCompletedKeys = keysToCheck.filter { key ->
                        shouldRefreshFullCacheStats(
                            cacheKey = key,
                            knownFullyCachedKeys = knownFullKeys,
                            isKeyFullyCachedOnDisk = { cacheManager.isKeyCachedOnDisk(it) },
                        )
                    }
                    if (newlyCompletedKeys.isNotEmpty()) {
                        cacheManager.refreshStats()
                        newlyCompletedKeys.forEach { key -> onCacheKeyUpdated?.invoke(key) }
                        onCacheUpdated?.invoke()
                    }
                }
            }
        }
    }

    private val localDataSourceFactory = DefaultDataSource.Factory(appContext)

    private val streamingHttpFactory: DataSource.Factory = DataSource.Factory {
        val perStreamHttp = PerStreamHeaderHttpDataSource(streamingHttpClient)
        DefaultDataSource.Factory(appContext, DataSource.Factory { perStreamHttp }).createDataSource()
    }

    private fun resolveTrackStream(trackId: String, cacheKey: String?): ResolvedStream {
        val shouldForceRefresh = StreamResolutionRegistry.consumeForceRefresh(trackId)
        val cached = if (!shouldForceRefresh) {
            StreamResolutionRegistry.getValid(trackId)
        } else {
            null
        }
        val resolved = cached ?: runBlockingWithResolveTimeout(STREAM_RESOLVE_TIMEOUT_MS) {
            gatewayProvider().resolveAudioStream(trackId, forceRefresh = shouldForceRefresh)
        }.also { fresh ->
            StreamResolutionRegistry.put(trackId, fresh, cacheKey = cacheKey)
        }
        StreamResolutionRegistry.registerCacheKey(cacheKey, trackId)
        return resolved
    }

    private val resolvingUpstreamFactory: DataSource.Factory = ResolvingDataSource.Factory(
        streamingHttpFactory,
        object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val trackId = BiliWaveStreamUri.extractTrackId(dataSpec.uri) ?: return dataSpec
                val resolved = resolveTrackStream(trackId, dataSpec.key)

                if (resolved.url.isBlank()) {
                    throw IOException("解析到空音频流地址")
                }

                val resolvedUri = resolved.url.toUri()
                val cacheKey = dataSpec.key ?: MediaCacheManager.cacheKeyForTrackId(trackId)
                return dataSpec.buildUpon()
                    .setUri(resolvedUri)
                    .setKey(cacheKey)
                    .build()
            }
        },
    )

    /**
     * Pure-online preview resolver: `biliwave://preview/{bvid}/{cid}` resolves DASH audio via
     * `resolvePreviewAudioStream` and is NEVER wrapped in `CacheDataSource`, so preview listening
     * cannot write to or evict library `SimpleCache` entries.
     */
    private val previewResolvingFactory: DataSource.Factory = ResolvingDataSource.Factory(
        streamingHttpFactory,
        object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val ref = BiliWaveStreamUri.extractPreviewRef(dataSpec.uri) ?: return dataSpec
                val previewId = previewTrackId(ref.bvid, ref.cid)
                val shouldForceRefresh = StreamResolutionRegistry.consumeForceRefresh(previewId)
                val cached = if (!shouldForceRefresh) {
                    StreamResolutionRegistry.getValid(previewId)
                } else {
                    null
                }
                val resolved = cached ?: runBlockingWithResolveTimeout(STREAM_RESOLVE_TIMEOUT_MS) {
                    gatewayProvider().resolvePreviewAudioStream(
                        bvid = ref.bvid,
                        cid = ref.cid,
                        forceRefresh = shouldForceRefresh,
                    )
                }.also { fresh ->
                    StreamResolutionRegistry.put(previewId, fresh, cacheKey = dataSpec.key)
                }
                StreamResolutionRegistry.registerCacheKey(dataSpec.key, previewId)
                if (resolved.url.isBlank()) {
                    throw IOException("解析到空音频流地址")
                }
                return dataSpec.buildUpon()
                    .setUri(resolved.url.toUri())
                    .setKey(MediaCacheManager.cacheKeyForTrackId(previewId))
                    .build()
            }
        },
    )

    override fun createDataSource(): DataSource {
        return RoutingDataSource(
            localSourceFactory = { localDataSourceFactory.createDataSource() },
            cachedOnlineSourceFactory = { buildCacheDataSource() },
            previewOnlineSourceFactory = { previewResolvingFactory.createDataSource() },
            isAutoCacheEnabled = { cacheManager.isAutoCacheEnabled() },
            onClosedAfterOnlineRead = { cacheKey -> scheduleIncrementalCacheCheck(cacheKey) },
            directOnlineSourceFactory = { resolvingUpstreamFactory.createDataSource() },
            isKeyCachedOnDisk = { key -> cacheManager.isKeyCachedOnDisk(key) },
            isForceRefreshPending = { trackId -> StreamResolutionRegistry.hasPendingForceRefresh(trackId) },
            resolveTrackForCachePolicy = { trackId, cacheKey -> resolveTrackStream(trackId, cacheKey) },
        )
    }

    private fun buildCacheDataSource(): DataSource {
        val builder = CacheDataSource.Factory()
            .setCache(cacheManager.cache)
            .setUpstreamDataSourceFactory(resolvingUpstreamFactory)
            .setCacheReadDataSourceFactory(DefaultDataSource.Factory(appContext))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        if (cacheManager.isAutoCacheEnabled()) {
            builder.setCacheWriteDataSinkFactory(
                CacheDataSink.Factory()
                    .setCache(cacheManager.cache)
                    .setFragmentSize(CacheDataSink.DEFAULT_FRAGMENT_SIZE),
            )
        } else {
            builder.setCacheWriteDataSinkFactory(null)
        }
        return builder.createDataSource()
    }

    /**
     * Routes `file://` and `content://` directly to local storage while sending `biliwave://`
     * and `http(s)://` through [CacheDataSource] -> [ResolvingDataSource].
     *
     * Batch V6 §6.3: all delegate DataSources are created lazily on first use so opening an online
     * stream never allocates local/preview sources, and `close()` forwards only the opened `cacheKey`
     * for single-key incremental cache checks.
     */
    internal class RoutingDataSource(
        private val localSourceFactory: () -> DataSource,
        private val cachedOnlineSourceFactory: () -> DataSource,
        private val previewOnlineSourceFactory: () -> DataSource,
        private val isAutoCacheEnabled: () -> Boolean,
        private val onClosedAfterOnlineRead: (cacheKey: String) -> Unit,
        private val directOnlineSourceFactory: (() -> DataSource)? = null,
        private val isKeyCachedOnDisk: (cacheKey: String) -> Boolean = { false },
        private val isForceRefreshPending: (trackId: String) -> Boolean = { false },
        private val resolveTrackForCachePolicy: ((trackId: String, cacheKey: String?) -> ResolvedStream?)? = null,
    ) : DataSource {

        private val transferListeners = mutableListOf<TransferListener>()
        private val initializedSources = mutableListOf<DataSource>()

        private val localSource: DataSource by lazy(LazyThreadSafetyMode.NONE) {
            attachTransferListeners(localSourceFactory())
        }
        private val cachedOnlineSource: DataSource by lazy(LazyThreadSafetyMode.NONE) {
            attachTransferListeners(cachedOnlineSourceFactory())
        }
        private val previewOnlineSource: DataSource by lazy(LazyThreadSafetyMode.NONE) {
            attachTransferListeners(previewOnlineSourceFactory())
        }
        private val directOnlineSource: DataSource by lazy(LazyThreadSafetyMode.NONE) {
            attachTransferListeners((directOnlineSourceFactory ?: cachedOnlineSourceFactory)())
        }

        private var activeSource: DataSource? = null
        private var openedCacheKey: String? = null

        internal enum class StreamRoute {
            LOCAL,
            PREVIEW_URI,
            DIRECT_ONLINE_NO_CACHE,
            CACHED_ONLINE,
        }

        internal data class RouteDecision(
            val route: StreamRoute,
            val openedCacheKey: String?,
        )

        internal fun decideRoute(
            scheme: String?,
            isPreviewUri: Boolean,
            trackId: String?,
            dataSpecKey: String?,
        ): RouteDecision {
            val isDirectLocal = scheme == "file" || scheme == "content"
            val effectiveTrackId = if (!isDirectLocal && !isPreviewUri) trackId else null
            val resolvedCacheKey = dataSpecKey?.takeIf { it.isNotBlank() }
                ?: effectiveTrackId?.let { MediaCacheManager.cacheKeyForTrackId(it) }

            // BW-004: When a formal Bilibili track resolves to a paid/VIP trial preview stream
            // (`resolved.isPreview == true`), bypass `CacheDataSource` completely and stream directly
            // from upstream `OkHttpStreamDataSource` without writing truncated audio into `SimpleCache`.
            val isTrialPreviewStream = if (effectiveTrackId != null && directOnlineSourceFactory != null) {
                val alreadyCachedOffline = !isForceRefreshPending(effectiveTrackId) &&
                    !resolvedCacheKey.isNullOrBlank() &&
                    isKeyCachedOnDisk(resolvedCacheKey)
                if (alreadyCachedOffline) {
                    false
                } else {
                    resolveTrackForCachePolicy?.invoke(effectiveTrackId, resolvedCacheKey)?.isPreview == true
                }
            } else {
                false
            }

            val route = when {
                isDirectLocal -> StreamRoute.LOCAL
                isPreviewUri -> StreamRoute.PREVIEW_URI
                isTrialPreviewStream -> StreamRoute.DIRECT_ONLINE_NO_CACHE
                else -> StreamRoute.CACHED_ONLINE
            }
            val cacheKeyForStats = if (route == StreamRoute.CACHED_ONLINE && isAutoCacheEnabled()) {
                resolvedCacheKey
            } else {
                null
            }
            return RouteDecision(route = route, openedCacheKey = cacheKeyForStats)
        }

        internal fun sourceForRoute(route: StreamRoute): DataSource = when (route) {
            StreamRoute.LOCAL -> localSource
            StreamRoute.PREVIEW_URI -> previewOnlineSource
            StreamRoute.DIRECT_ONLINE_NO_CACHE -> directOnlineSource
            StreamRoute.CACHED_ONLINE -> cachedOnlineSource
        }

        private fun attachTransferListeners(source: DataSource): DataSource {
            transferListeners.forEach { source.addTransferListener(it) }
            initializedSources += source
            return source
        }

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners += transferListener
            initializedSources.forEach { it.addTransferListener(transferListener) }
        }

        override fun open(dataSpec: DataSpec): Long {
            val decision = decideRoute(
                scheme = dataSpec.uri.scheme?.lowercase(),
                isPreviewUri = BiliWaveStreamUri.isPreviewUri(dataSpec.uri),
                trackId = BiliWaveStreamUri.extractTrackId(dataSpec.uri),
                dataSpecKey = dataSpec.key,
            )
            val target = sourceForRoute(decision.route)
            activeSource = target
            // AU-08 / Batch V6 / BW-004: capture the exact cache key only for full cacheable tracks.
            openedCacheKey = decision.openedCacheKey
            return target.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            activeSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = activeSource?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            activeSource?.responseHeaders ?: emptyMap()

        override fun close() {
            val closedKey = openedCacheKey
            openedCacheKey = null
            try {
                activeSource?.close()
            } finally {
                if (!closedKey.isNullOrBlank()) {
                    runCatching { onClosedAfterOnlineRead(closedKey) }
                }
            }
        }
    }

    private class PerStreamHeaderHttpDataSource(
        private val callFactory: Call.Factory,
    ) : DataSource {

        private var activeSource: OkHttpStreamDataSource? = null
        private val transferListeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners += transferListener
            activeSource?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            // L-04: resolve the canonical track ID through the cacheKey index so chapter slices
            // (`cacheKey != trackId`) still get their backups & per-stream headers.
            val cacheKey = dataSpec.key
            val trackId = StreamResolutionRegistry.resolveTrackIdForKey(cacheKey)
                ?: cacheKey?.removePrefix(MediaCacheManager.CACHE_KEY_PREFIX)?.takeIf { it.isNotBlank() }
            val primaryUrl = dataSpec.uri.toString()
            val backupUrls = StreamResolutionRegistry.getBackupUrlsForKey(cacheKey)
                .ifEmpty { trackId?.let { StreamResolutionRegistry.getBackupUrls(it) }.orEmpty() }
            return openWithBackupFallback(primaryUrl, backupUrls) { candidateUrl ->
                val candidateSpec = if (candidateUrl == primaryUrl) {
                    dataSpec
                } else {
                    dataSpec.buildUpon().setUri(candidateUrl.toUri()).build()
                }
                val headers = StreamHeaderRegistry.resolveForUrl(candidateUrl, trackId = trackId)
                val source = OkHttpStreamDataSource(callFactory)
                headers.forEach { (key, value) ->
                    source.setRequestProperty(key, value)
                }
                transferListeners.forEach { source.addTransferListener(it) }
                try {
                    val bytes = source.open(candidateSpec)
                    activeSource = source
                    bytes
                } catch (err: Throwable) {
                    runCatching { source.close() }
                    throw err
                }
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            activeSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = activeSource?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            activeSource?.responseHeaders ?: emptyMap()

        override fun close() {
            activeSource?.close()
            activeSource = null
        }
    }

    /**
     * Lightweight Media3 [HttpDataSource] backed by a shared HTTP/2 [OkHttpClient] connection pool
     * (`Batch V6 §6.3`), eliminating per-stream `HttpURLConnection` TLS handshakes without pulling
     * an extra uncached `media3-datasource-okhttp` Maven artifact.
     */
    internal class OkHttpStreamDataSource(
        private val callFactory: Call.Factory,
    ) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

        private val requestProperties = LinkedHashMap<String, String>(
            BiliHeaderConstants.defaultStreamHeaders(),
        )
        private var dataSpec: DataSpec? = null
        @Volatile
        private var activeCall: Call? = null
        private var response: Response? = null
        private var responseInputStream: InputStream? = null
        private var opened: Boolean = false
        private var bytesToRead: Long = C.LENGTH_UNSET.toLong()
        private var bytesRead: Long = 0L

        override fun setRequestProperty(name: String, value: String) {
            requestProperties[name] = value
        }

        override fun clearRequestProperty(name: String) {
            requestProperties.remove(name)
        }

        override fun clearAllRequestProperties() {
            requestProperties.clear()
        }

        override fun getResponseCode(): Int = response?.code ?: -1

        override fun getResponseHeaders(): Map<String, List<String>> =
            response?.headers?.toMultimap() ?: emptyMap()

        override fun getUri(): Uri? =
            response?.request?.url?.toString()?.toUri() ?: dataSpec?.uri

        override fun open(dataSpec: DataSpec): Long {
            this.dataSpec = dataSpec
            bytesRead = 0L
            bytesToRead = 0L
            transferInitializing(dataSpec)

            val request = buildOkHttpRequest(dataSpec)
            val execResponse = try {
                executeRequest(request)
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            response = execResponse
            val responseCode = execResponse.code
            val headers = execResponse.headers.toMultimap()

            if (!execResponse.isSuccessful) {
                if (responseCode == 416) {
                    val documentSize = HttpUtil.getDocumentSize(execResponse.header("Content-Range"))
                    if (dataSpec.position == documentSize) {
                        opened = true
                        transferStarted(dataSpec)
                        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else 0L
                    }
                    closeConnectionQuietly()
                    throw HttpDataSource.InvalidResponseCodeException(
                        responseCode,
                        execResponse.message,
                        DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE),
                        headers,
                        dataSpec,
                        Util.EMPTY_BYTE_ARRAY,
                    )
                }
                val errorBody = runCatching { execResponse.body?.bytes() }.getOrNull() ?: Util.EMPTY_BYTE_ARRAY
                closeConnectionQuietly()
                throw HttpDataSource.InvalidResponseCodeException(
                    responseCode,
                    execResponse.message,
                    null,
                    headers,
                    dataSpec,
                    errorBody,
                )
            }

            val bytesToSkip = if (responseCode == 200 && dataSpec.position != 0L) {
                dataSpec.position
            } else {
                0L
            }
            bytesToRead = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                val contentLength = execResponse.body?.contentLength() ?: C.LENGTH_UNSET.toLong()
                if (contentLength != C.LENGTH_UNSET.toLong()) {
                    (contentLength - bytesToSkip).coerceAtLeast(0L)
                } else {
                    C.LENGTH_UNSET.toLong()
                }
            }
            responseInputStream = execResponse.body?.byteStream()
            opened = true
            transferStarted(dataSpec)

            if (bytesToSkip > 0L) {
                try {
                    skipFully(bytesToSkip, dataSpec)
                } catch (e: HttpDataSource.HttpDataSourceException) {
                    closeConnectionQuietly()
                    throw e
                } catch (e: IOException) {
                    closeConnectionQuietly()
                    throw HttpDataSource.HttpDataSourceException.createForIOException(
                        e,
                        dataSpec,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    )
                }
            }
            return bytesToRead
        }

        override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
            if (readLength == 0) return 0
            val spec = dataSpec ?: return C.RESULT_END_OF_INPUT
            val effectiveReadLength = if (bytesToRead != C.LENGTH_UNSET.toLong()) {
                val bytesRemaining = bytesToRead - bytesRead
                if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
                minOf(readLength.toLong(), bytesRemaining).toInt()
            } else {
                readLength
            }
            val stream = responseInputStream ?: return C.RESULT_END_OF_INPUT
            val read = try {
                stream.read(buffer, offset, effectiveReadLength)
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    spec,
                    HttpDataSource.HttpDataSourceException.TYPE_READ,
                )
            }
            if (read == -1) return C.RESULT_END_OF_INPUT
            bytesRead += read
            bytesTransferred(read)
            return read
        }

        override fun close() {
            if (opened) {
                opened = false
                transferEnded()
                closeConnectionQuietly()
            } else {
                closeConnectionQuietly()
            }
            dataSpec = null
        }

        private fun buildOkHttpRequest(dataSpec: DataSpec): Request {
            val builder = Request.Builder().url(dataSpec.uri.toString())
            val mergedHeaders = LinkedHashMap<String, String>(requestProperties.size + dataSpec.httpRequestHeaders.size)
            mergedHeaders.putAll(requestProperties)
            mergedHeaders.putAll(dataSpec.httpRequestHeaders)
            mergedHeaders.forEach { (key, value) ->
                builder.header(key, value)
            }
            HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)?.let { range ->
                builder.header("Range", range)
            }
            if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
                builder.header("Accept-Encoding", "identity")
            }
            when (dataSpec.httpMethod) {
                DataSpec.HTTP_METHOD_HEAD -> builder.head()
                else -> builder.get()
            }
            return builder.build()
        }

        private fun skipFully(bytesToSkip: Long, spec: DataSpec) {
            var remaining = bytesToSkip
            val skipBuffer = ByteArray(4096)
            val stream = responseInputStream ?: throw HttpDataSource.HttpDataSourceException(
                spec,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
            while (remaining > 0L) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException()
                }
                val read = stream.read(skipBuffer, 0, minOf(remaining, skipBuffer.size.toLong()).toInt())
                if (read == -1) {
                    throw HttpDataSource.HttpDataSourceException(
                        spec,
                        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    )
                }
                remaining -= read
            }
        }

        internal fun executeRequest(request: Request): Response {
            val call = callFactory.newCall(request)
            activeCall = call
            return try {
                call.execute()
            } catch (e: IOException) {
                activeCall = null
                throw e
            }
        }

        private fun closeConnectionQuietly() {
            // BW-042: abort any in-flight OkHttp call immediately on fast track switches/cancels.
            val call = activeCall
            activeCall = null
            runCatching { call?.cancel() }
            runCatching { responseInputStream?.close() }
            responseInputStream = null
            runCatching { response?.close() }
            response = null
        }
    }

    companion object {
        const val STREAM_RESOLVE_TIMEOUT_MS = 15_000L
        private const val CACHE_STATS_DEBOUNCE_MS = 350L
        private val BACKUP_FALLBACK_HTTP_CODES = setOf(403, 404, 410, 429)

        /**
         * Process-shared HTTP/2 [OkHttpClient] connection pool reused across all audio streams
         * (`Batch V6 §6.3`), avoiding per-track TCP + TLS setup overhead on Bilibili CDN nodes.
         */
        internal val sharedStreamingOkHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        /**
         * Pure decision predicate for single-key incremental cache updates (`Batch V6 §6.3`):
         * returns `true` ONLY when [cacheKey] is non-blank, not yet recorded in [knownFullyCachedKeys],
         * and is now fully cached on disk.
         */
        internal fun shouldRefreshFullCacheStats(
            cacheKey: String?,
            knownFullyCachedKeys: Set<String>,
            isKeyFullyCachedOnDisk: (String) -> Boolean,
        ): Boolean {
            if (cacheKey.isNullOrBlank()) return false
            if (knownFullyCachedKeys.contains(cacheKey)) return false
            return isKeyFullyCachedOnDisk(cacheKey)
        }

        /**
         * Bounded blocking stream resolution (`AU-08`) mapping timeout/cancellation to
         * [InterruptedIOException] so ExoPlayer loader threads never hang indefinitely.
         */
        internal fun <T> runBlockingWithResolveTimeout(
            timeoutMs: Long = STREAM_RESOLVE_TIMEOUT_MS,
            block: suspend () -> T,
        ): T {
            return try {
                runBlocking {
                    withTimeout(timeoutMs) {
                        block()
                    }
                }
            } catch (err: TimeoutCancellationException) {
                throw InterruptedIOException("音频流解析超时（>${timeoutMs / 1000L}s）").apply {
                    initCause(err)
                }
            } catch (err: CancellationException) {
                throw InterruptedIOException("音频流解析已取消").apply {
                    initCause(err)
                }
            } catch (err: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("音频流解析被中断").apply {
                    initCause(err)
                }
            } catch (err: IOException) {
                throw err
            } catch (err: Throwable) {
                throw IOException(err.message ?: "音频流解析失败", err)
            }
        }

        /**
         * Iterates `[primaryUrl] + backupUrls` on HTTP 403/404/410/429/5xx CDN failures and
         * connect/timeout network [IOException]s before surfacing an error (`AU-05` / `BW-042`).
         */
        internal fun <R> openWithBackupFallback(
            primaryUrl: String,
            backupUrls: List<String>,
            statusCodeExtractor: (Throwable) -> Int? = ::extractHttpStatusCode,
            opener: (String) -> R,
        ): R {
            val candidates = buildList {
                if (primaryUrl.isNotBlank()) add(primaryUrl)
                backupUrls.forEach { backup ->
                    val trimmed = backup.trim()
                    if (trimmed.isNotEmpty() && trimmed !in this) add(trimmed)
                }
            }
            if (candidates.isEmpty()) {
                throw IOException("解析到空音频流地址")
            }
            var lastError: Throwable? = null
            for (index in candidates.indices) {
                val url = candidates[index]
                try {
                    return opener(url)
                } catch (err: Throwable) {
                    lastError = err
                    val hasMore = index + 1 < candidates.size
                    val statusCode = statusCodeExtractor(err)
                    if (!hasMore || !shouldTryBackupCdn(err, statusCode)) {
                        throw err
                    }
                }
            }
            throw lastError ?: IOException("音频流打开失败")
        }

        internal fun shouldTryBackupCdn(err: Throwable, statusCode: Int?): Boolean {
            if (statusCode != null) {
                return statusCode in BACKUP_FALLBACK_HTTP_CODES || statusCode in 500..599
            }
            return isRetryableNetworkIoException(err)
        }

        internal fun isRetryableNetworkIoException(err: Throwable): Boolean {
            var cur: Throwable? = err
            while (cur != null) {
                when (cur) {
                    is SocketTimeoutException -> return true
                    // Explicit thread/call cancellation must NOT waste time probing backup CDNs.
                    is InterruptedIOException -> return false
                    is ConnectException,
                    is UnknownHostException,
                    is NoRouteToHostException,
                    is SocketException,
                    is SSLException,
                    is EOFException,
                    -> return true
                }
                cur = cur.cause
            }
            return false
        }

        private fun extractHttpStatusCode(err: Throwable): Int? {
            var cur: Throwable? = err
            while (cur != null) {
                if (cur is HttpDataSource.InvalidResponseCodeException) {
                    return cur.responseCode
                }
                cur = cur.cause
            }
            return null
        }
    }
}
