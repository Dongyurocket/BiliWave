package com.biliwave.android.core

/**
 * Extracts Bilibili video/list URLs, short links (`b23.tv` / `bili2233.cn`), or raw BV/av
 * identifiers from Android `ACTION_SEND` shared text or user clipboard input.
 */
object ShareUrlExtractor {

    private val BILI_URL_REGEX = Regex(
        """https?://(?:(?:www|m)\.)?(?:bilibili\.com/(?:video|audio|festival|list)/[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+|(?:b23\.tv|bili2233\.cn)/[A-Za-z0-9_\-]+(?:/[A-Za-z0-9_\-]+)*(?:\?[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]*)?)""",
        RegexOption.IGNORE_CASE,
    )

    private val BVID_REGEX = Regex("""\b(BV[0-9A-Za-z]{10})\b""")
    private val AVID_REGEX = Regex("""\b(av\d+)\b""", RegexOption.IGNORE_CASE)

    /**
     * Returns the normalized Bilibili URL or BV/av token extracted from [sharedText],
     * or `null` if no Bilibili link/identifier is present.
     */
    fun extract(sharedText: String?): String? {
        if (sharedText.isNullOrBlank()) return null

        val urlMatch = BILI_URL_REGEX.find(sharedText)
        if (urlMatch != null) {
            return trimTrailingPunctuation(urlMatch.value)
        }

        val bvidMatch = BVID_REGEX.find(sharedText)
        if (bvidMatch != null) {
            return "https://www.bilibili.com/video/${bvidMatch.groupValues[1]}"
        }

        val avidMatch = AVID_REGEX.find(sharedText)
        if (avidMatch != null) {
            return "https://www.bilibili.com/video/${avidMatch.groupValues[1].lowercase()}"
        }

        return null
    }

    /**
     * Extracts a BV ID (e.g. `BV1xx411c7mD`) if present in [input].
     */
    fun extractBvid(input: String?): String? {
        if (input.isNullOrBlank()) return null
        return BVID_REGEX.find(input)?.groupValues?.get(1)
    }

    private fun trimTrailingPunctuation(url: String): String {
        return url.trimEnd('.', ',', ';', ')', ']', '}', '】', '）', '。', '，', '！', '？')
    }
}
