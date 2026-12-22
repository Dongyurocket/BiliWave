package com.biliwave.android.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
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

    fun isBiliImageHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return false
        return BILI_IMAGE_HOST_SUFFIXES.any { suffix ->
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
        return OkHttpClient.Builder()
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
