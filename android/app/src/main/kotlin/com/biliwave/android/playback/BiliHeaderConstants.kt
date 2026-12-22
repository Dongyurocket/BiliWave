package com.biliwave.android.playback

/**
 * Standard HTTP request headers required by Bilibili DASH / CDN audio streams.
 */
object BiliHeaderConstants {
    const val HEADER_USER_AGENT = "User-Agent"
    const val HEADER_REFERER = "Referer"
    const val HEADER_ORIGIN = "Origin"
    const val HEADER_COOKIE = "Cookie"

    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val DEFAULT_REFERER = "https://www.bilibili.com/"
    const val DEFAULT_ORIGIN = "https://www.bilibili.com"

    fun defaultStreamHeaders(cookieHeader: String? = null): Map<String, String> = buildMap {
        put(HEADER_USER_AGENT, DEFAULT_USER_AGENT)
        put(HEADER_REFERER, DEFAULT_REFERER)
        put(HEADER_ORIGIN, DEFAULT_ORIGIN)
        if (!cookieHeader.isNullOrBlank()) {
            put(HEADER_COOKIE, cookieHeader)
        }
    }
}
