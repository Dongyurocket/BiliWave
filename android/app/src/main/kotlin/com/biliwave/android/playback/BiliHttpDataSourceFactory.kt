package com.biliwave.android.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-local registry mapping active Bilibili stream URIs to their per-stream HTTP headers
 * (including `User-Agent`, `Referer`, `Origin`, and optional `Cookie`).
 *
 * Keeping cookies out of `MediaItem` public metadata prevents sensitive credentials from
 * leaking via MediaSession broadcasts or system logs.
 */
object StreamHeaderRegistry {
    private val headersByUri = ConcurrentHashMap<String, Map<String, String>>()

    fun register(url: String, headers: Map<String, String>) {
        if (url.isBlank()) return
        headersByUri[url] = headers.toMap()
    }

    fun resolveFor(uri: Uri?): Map<String, String> {
        val base = BiliHeaderConstants.defaultStreamHeaders()
        val extra = uri?.toString()?.let { headersByUri[it] } ?: return base
        return base + extra
    }

    fun clear() {
        headersByUri.clear()
    }
}

/**
 * Custom Media3 [DataSource.Factory] wrapping [DefaultHttpDataSource.Factory] + [DefaultDataSource.Factory].
 *
 * - For HTTP/HTTPS URLs: attaches Bilibili `User-Agent`, `Referer: https://www.bilibili.com/`,
 *   `Origin: https://www.bilibili.com`, and per-stream `Cookie` headers via [StreamHeaderRegistry].
 * - For `file://` and `content://` URIs: delegates seamlessly to local file data sources.
 */
@OptIn(UnstableApi::class)
class BiliHttpDataSourceFactory(
    private val context: Context,
) : DataSource.Factory {

    private val httpFactory: DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setUserAgent(BiliHeaderConstants.DEFAULT_USER_AGENT)
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(20_000)
        .setDefaultRequestProperties(BiliHeaderConstants.defaultStreamHeaders())

    override fun createDataSource(): DataSource {
        val perStreamHttp = PerStreamHeaderHttpDataSource(httpFactory)
        return DefaultDataSource.Factory(context.applicationContext, DataSource.Factory { perStreamHttp })
            .createDataSource()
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
            val headers = StreamHeaderRegistry.resolveFor(dataSpec.uri)
            val source = delegateFactory.createDataSource()
            headers.forEach { (key, value) ->
                source.setRequestProperty(key, value)
            }
            transferListeners.forEach { source.addTransferListener(it) }
            activeSource = source
            return activeSource.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            activeSource.read(buffer, offset, length)

        override fun getUri(): Uri? = activeSource.uri

        override fun getResponseHeaders(): Map<String, List<String>> = activeSource.responseHeaders

        override fun close() {
            activeSource.close()
        }
    }
}
