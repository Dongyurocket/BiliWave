package com.biliwave.android.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.util.concurrent.CopyOnWriteArraySet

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
    private val forceRefreshPending = mutableSetOf<String>()
    private val listeners = CopyOnWriteArraySet<Listener>()

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun put(trackId: String, stream: ResolvedStream) {
        synchronized(lock) {
            resolvedByTrack[trackId] = stream
            forceRefreshPending.remove(trackId)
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

    fun getValid(trackId: String, nowEpochSec: Long = System.currentTimeMillis() / 1000L): ResolvedStream? {
        synchronized(lock) {
            if (forceRefreshPending.contains(trackId)) return null
            val cached = resolvedByTrack[trackId] ?: return null
            if (cached.isExpired(nowEpochSec = nowEpochSec, safetyMarginSec = 120L)) {
                resolvedByTrack.remove(trackId)
                return null
            }
            return cached
        }
    }

    fun requestForceRefresh(trackId: String) {
        synchronized(lock) {
            resolvedByTrack.remove(trackId)
            forceRefreshPending.add(trackId)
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
            forceRefreshPending.remove(trackId)
        }
    }

    fun clear() {
        synchronized(lock) {
            resolvedByTrack.clear()
            forceRefreshPending.clear()
        }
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
) : DataSource.Factory {

    private val appContext = context.applicationContext
    private val statsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val statsRefreshLock = Any()
    private var pendingStatsRefreshJob: Job? = null

    private fun scheduleCacheStatsRefresh() {
        synchronized(statsRefreshLock) {
            pendingStatsRefreshJob?.cancel()
            pendingStatsRefreshJob = statsScope.launch {
                delay(CACHE_STATS_DEBOUNCE_MS)
                runCatching {
                    cacheManager.refreshStats()
                    onCacheUpdated?.invoke()
                }
            }
        }
    }

    private val httpFactory: DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setUserAgent(BiliHeaderConstants.DEFAULT_USER_AGENT)
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(20_000)
        .setDefaultRequestProperties(BiliHeaderConstants.defaultStreamHeaders())

    private val localDataSourceFactory = DefaultDataSource.Factory(appContext)

    private val streamingHttpFactory: DataSource.Factory = DataSource.Factory {
        val perStreamHttp = PerStreamHeaderHttpDataSource(httpFactory)
        DefaultDataSource.Factory(appContext, DataSource.Factory { perStreamHttp }).createDataSource()
    }

    private val resolvingUpstreamFactory: DataSource.Factory = ResolvingDataSource.Factory(
        streamingHttpFactory,
        object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val trackId = BiliWaveStreamUri.extractTrackId(dataSpec.uri) ?: return dataSpec
                val shouldForceRefresh = StreamResolutionRegistry.consumeForceRefresh(trackId)
                val cached = if (!shouldForceRefresh) {
                    StreamResolutionRegistry.getValid(trackId)
                } else {
                    null
                }

                val resolved = cached ?: runBlockingWithResolveTimeout(STREAM_RESOLVE_TIMEOUT_MS) {
                    gatewayProvider().resolveAudioStream(trackId, forceRefresh = shouldForceRefresh)
                }.also { fresh ->
                    StreamResolutionRegistry.put(trackId, fresh)
                }

                if (resolved.url.isBlank()) {
                    throw IOException("解析到空音频流地址")
                }

                val resolvedUri = Uri.parse(resolved.url)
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
                    StreamResolutionRegistry.put(previewId, fresh)
                }
                if (resolved.url.isBlank()) {
                    throw IOException("解析到空音频流地址")
                }
                return dataSpec.buildUpon()
                    .setUri(Uri.parse(resolved.url))
                    .setKey(MediaCacheManager.cacheKeyForTrackId(previewId))
                    .build()
            }
        },
    )

    override fun createDataSource(): DataSource {
        val cacheSource = buildCacheDataSource()
        val localSource = localDataSourceFactory.createDataSource()
        val previewSource = previewResolvingFactory.createDataSource()
        return RoutingDataSource(
            localSource = localSource,
            cachedOnlineSource = cacheSource,
            previewOnlineSource = previewSource,
            isAutoCacheEnabled = { cacheManager.isAutoCacheEnabled() },
            onClosedAfterOnlineRead = { scheduleCacheStatsRefresh() },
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
     */
    private class RoutingDataSource(
        private val localSource: DataSource,
        private val cachedOnlineSource: DataSource,
        private val previewOnlineSource: DataSource,
        private val isAutoCacheEnabled: () -> Boolean,
        private val onClosedAfterOnlineRead: () -> Unit,
    ) : DataSource {

        private var activeSource: DataSource = cachedOnlineSource
        private var openedOnline: Boolean = false
        private val transferListeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners += transferListener
            localSource.addTransferListener(transferListener)
            cachedOnlineSource.addTransferListener(transferListener)
            previewOnlineSource.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme?.lowercase()
            val isDirectLocal = scheme == "file" || scheme == "content"
            val isPreview = BiliWaveStreamUri.isPreviewUri(dataSpec.uri)
            activeSource = when {
                isDirectLocal -> localSource
                isPreview -> previewOnlineSource
                else -> cachedOnlineSource
            }
            // AU-08: Only trigger debounced cache stats refresh when a cacheable online track opened.
            openedOnline = !isDirectLocal && !isPreview && isAutoCacheEnabled()
            return activeSource.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            activeSource.read(buffer, offset, length)

        override fun getUri(): Uri? = activeSource.uri

        override fun getResponseHeaders(): Map<String, List<String>> = activeSource.responseHeaders

        override fun close() {
            val notify = openedOnline
            openedOnline = false
            try {
                activeSource.close()
            } finally {
                if (notify) {
                    runCatching { onClosedAfterOnlineRead() }
                }
            }
        }
    }

    private class PerStreamHeaderHttpDataSource(
        private val delegateFactory: DefaultHttpDataSource.Factory,
    ) : DataSource {

        private var activeSource: DefaultHttpDataSource = delegateFactory.createDataSource()
        private val transferListeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners += transferListener
            activeSource.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val trackId = dataSpec.key?.removePrefix(MediaCacheManager.CACHE_KEY_PREFIX)
            val primaryUrl = dataSpec.uri.toString()
            val backupUrls = trackId?.let { StreamResolutionRegistry.getBackupUrls(it) }.orEmpty()
            return openWithBackupFallback(primaryUrl, backupUrls) { candidateUrl ->
                val candidateSpec = if (candidateUrl == primaryUrl) {
                    dataSpec
                } else {
                    dataSpec.buildUpon().setUri(Uri.parse(candidateUrl)).build()
                }
                val headers = StreamHeaderRegistry.resolveForUrl(candidateUrl, trackId = trackId)
                val source = delegateFactory.createDataSource()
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
            activeSource.read(buffer, offset, length)

        override fun getUri(): Uri? = activeSource.uri

        override fun getResponseHeaders(): Map<String, List<String>> = activeSource.responseHeaders

        override fun close() {
            activeSource.close()
        }
    }

    companion object {
        const val STREAM_RESOLVE_TIMEOUT_MS = 15_000L
        private const val CACHE_STATS_DEBOUNCE_MS = 350L
        private val BACKUP_FALLBACK_HTTP_CODES = setOf(403, 404, 410)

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
         * Iterates `[primaryUrl] + backupUrls` on HTTP 403/404/410 CDN failures before surfacing
         * an error (`AU-05`).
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
                    if (!hasMore || statusCode !in BACKUP_FALLBACK_HTTP_CODES) {
                        throw err
                    }
                }
            }
            throw lastError ?: IOException("音频流打开失败")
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
