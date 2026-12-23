package com.biliwave.android.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Shared URL normalization and anti-hotlink header helpers for Bilibili artwork/avatar loading
 * (Coil global [okhttp3.OkHttpClient] and Media3 lockscreen [androidx.media3.datasource.DataSourceBitmapLoader]).
 */
object BiliImageHeaders {

    private val BILI_IMAGE_HOST_SUFFIXES = listOf(
        "hdslb.com",
        "biliimg.com",
        "bilibili.com",
        "bilivideo.com",
        "bilivideo.cn",
        "acgvideo.com",
    )

    private val BILI_RESIZABLE_IMAGE_HOST_SUFFIXES = listOf(
        "hdslb.com",
        "biliimg.com",
    )

    private val WEBP_SIZE_BUCKETS = listOf(160, 320, 480, 640, 720)

    private val RESIZABLE_IMAGE_EXTENSIONS = setOf(
        "jpg",
        "jpeg",
        "png",
        "webp",
        "bmp",
    )

    /**
     * Normalizes raw Bilibili cover / avatar URLs:
     * - Trims whitespace and returns `null` for blank values.
     * - Converts protocol-relative `//i0.hdslb.com/...` to `https://i0.hdslb.com/...`.
     * - Upgrades cleartext `http://` on Bilibili image domains to `https://` so Android 9+
     *   cleartext traffic restrictions never block covers or avatars.
     */
    fun normalizeImageUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val withScheme = when {
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> trimmed
        }
        if (withScheme.startsWith("http://", ignoreCase = true)) {
            val host = extractHost(withScheme)
            if (isBiliImageHost(host)) {
                return "https://" + withScheme.substring("http://".length)
            }
        }
        return withScheme
    }

    /**
     * Normalizes [raw] and appends Bilibili BFS server-side WebP downsampling suffix
     * (`@${bucketW}w_${bucketH}h_1c.webp`) for eligible `*.hdslb.com` / `*.biliimg.com` artwork URLs.
     *
     * Requested dimensions snap upward to fixed cache-friendly buckets (`160, 320, 480, 640, 720`;
     * values above `720` cap at `720`). URLs that already contain `@`, belong to non-BFS hosts,
     * carry query/fragment parameters, point to unsupported extensions (e.g. `.gif`), or receive
     * non-positive dimensions are returned unchanged after base normalization.
     */
    fun normalizeImageUrl(raw: String?, widthPx: Int, heightPx: Int = widthPx): String? {
        val normalized = normalizeImageUrl(raw) ?: return null
        if (widthPx <= 0 || heightPx <= 0) return normalized

        val uri = runCatching { URI(normalized) }.getOrNull() ?: return normalized
        if (!isBiliResizableImageHost(uri.host)) return normalized
        if (!uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) return normalized

        val path = uri.rawPath.orEmpty()
        if (path.isEmpty() || path.endsWith("/") || path.contains('@')) return normalized

        val lowerPath = path.lowercase()
        val lastSegment = lowerPath.substringAfterLast('/')
        if (lastSegment.isEmpty()) return normalized

        val dotIndex = lastSegment.lastIndexOf('.')
        val supportsResize = if (dotIndex >= 0) {
            val ext = lastSegment.substring(dotIndex + 1)
            ext in RESIZABLE_IMAGE_EXTENSIONS
        } else {
            lowerPath.startsWith("/bfs/")
        }
        if (!supportsResize) return normalized

        val bucketW = snapToBucket(widthPx)
        val bucketH = snapToBucket(heightPx)
        return "$normalized@${bucketW}w_${bucketH}h_1c.webp"
    }

    internal fun snapToBucket(px: Int): Int =
        WEBP_SIZE_BUCKETS.firstOrNull { px <= it } ?: WEBP_SIZE_BUCKETS.last()

    fun isBiliImageHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return false
        return BILI_IMAGE_HOST_SUFFIXES.any { suffix ->
            clean == suffix || clean.endsWith(".$suffix")
        }
    }

    internal fun isBiliResizableImageHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return false
        return BILI_RESIZABLE_IMAGE_HOST_SUFFIXES.any { suffix ->
            clean == suffix || clean.endsWith(".$suffix")
        }
    }

    internal fun extractHost(url: String): String =
        runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")

    /**
     * OkHttpClient for Coil that injects Bilibili `Referer` and desktop `User-Agent`
     * whenever fetching artwork/avatars from `*.hdslb.com` / `*.bilibili.com`.
     */
    fun createBiliOkHttpClient(): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                val host = original.url.host
                if (!isBiliImageHost(host)) {
                    return@addInterceptor chain.proceed(original)
                }
                val builder = original.newBuilder()
                if (original.header(BiliHeaderConstants.HEADER_REFERER).isNullOrBlank()) {
                    builder.header(BiliHeaderConstants.HEADER_REFERER, BiliHeaderConstants.DEFAULT_REFERER)
                }
                if (original.header(BiliHeaderConstants.HEADER_USER_AGENT).isNullOrBlank()) {
                    builder.header(BiliHeaderConstants.HEADER_USER_AGENT, BiliHeaderConstants.DEFAULT_USER_AGENT)
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    /**
     * Media3 [DataSource.Factory] configured with Bilibili anti-hotlink headers so lockscreen
     * and system media notifications decode `*.hdslb.com` artwork reliably.
     */
    @OptIn(UnstableApi::class)
    fun createArtworkDataSourceFactory(context: Context): DataSource.Factory {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(BiliHeaderConstants.DEFAULT_USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setDefaultRequestProperties(
                mapOf(
                    BiliHeaderConstants.HEADER_REFERER to BiliHeaderConstants.DEFAULT_REFERER,
                    BiliHeaderConstants.HEADER_ORIGIN to BiliHeaderConstants.DEFAULT_ORIGIN,
                    BiliHeaderConstants.HEADER_USER_AGENT to BiliHeaderConstants.DEFAULT_USER_AGENT,
                ),
            )
        return DefaultDataSource.Factory(context.applicationContext, httpFactory)
    }
}
