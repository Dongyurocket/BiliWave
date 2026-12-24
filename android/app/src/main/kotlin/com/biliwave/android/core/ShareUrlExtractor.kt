package com.biliwave.android.core

/**
 * Extracts Bilibili video/audio/collection/favlist/series URLs, short links
 * (`b23.tv` / `b22.top` / `bili2233.cn`), raw BV/av identifiers, and multi-line batch inputs
 * from Android `ACTION_SEND` shared text or user clipboard content.
 */
object ShareUrlExtractor {

    private val BILI_URL_REGEX = Regex(
        """https?://(?:space\.bilibili\.com/\d+/(?:favlist|channel/(?:collectiondetail|seriesdetail)|lists(?:/\d+)?)(?:[/?#][A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]*)?|(?:(?:www|m)\.)?(?:bilibili\.com/(?:video|audio|festival|list|medialist/detail|medialist/play)/[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+|(?:b23\.tv|b22\.top|bili2233\.cn)/[A-Za-z0-9_\-]+(?:/[A-Za-z0-9_\-]+)*(?:\?[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]*)?))""",
        RegexOption.IGNORE_CASE,
    )

    private val COLLECTION_URL_REGEX = Regex(
        """https?://(?:space\.bilibili\.com/\d+/(?:favlist|channel/(?:collectiondetail|seriesdetail)|lists(?:/\d+)?)|(?:(?:www|m)\.)?bilibili\.com/(?:medialist/detail/ml\d+|list/ml\d+|medialist/play/\d+|list/\d+))""",
        RegexOption.IGNORE_CASE,
    )

    private val BVID_REGEX = Regex("""\b(BV[0-9A-Za-z]{10})\b""")
    private val BVID_TOKEN_REGEX = Regex("""(BV[0-9A-Za-z]{10})(?:\?p=(\d+))?""")
    private val AVID_REGEX = Regex("""\b(av\d+)\b""", RegexOption.IGNORE_CASE)
    private val AVID_TOKEN_REGEX = Regex("""(av\d+)(?:\?p=(\d+))?""", RegexOption.IGNORE_CASE)
    private val PAGE_PARAM_REGEX = Regex("""[?&]p=(\d+)""", RegexOption.IGNORE_CASE)

    /**
     * Returns the first normalized Bilibili URL or BV/av token extracted from [sharedText],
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

    /** Backward-compatible alias for [extract]. */
    fun extractFirstBilibiliUrl(sharedText: String?): String? = extract(sharedText)

    /**
     * Extracts normalized text suitable for `resolveBilibiliInputV2`:
     * - When `>= 2` distinct Bilibili video/shortlink/BV/av entries are detected across lines
     *   or tokens, preserves them as a clean multi-line string for batch resolution.
     * - Otherwise returns the single collection URL, video URL, short link, or normalized BV/av.
     */
    fun extractInputForResolve(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        val batchTokens = extractBatchTokens(rawText)
        if (batchTokens.size >= 2) {
            return batchTokens.joinToString("\n")
        }
        return extract(rawText)
    }

    /**
     * Returns `true` when [input] represents a Bilibili space collection / favlist / series /
     * medialist URL (without an explicit BV/av single-video identifier).
     */
    fun isCollectionUrl(input: String?): Boolean {
        if (input.isNullOrBlank()) return false
        if (BVID_REGEX.containsMatchIn(input) || AVID_REGEX.containsMatchIn(input)) return false
        return COLLECTION_URL_REGEX.containsMatchIn(input)
    }

    /**
     * Returns `true` when [input] contains `>= 2` distinct Bilibili video/shortlink/BV/av tokens
     * suitable for multi-item batch resolution.
     */
    fun isMultiLineBatchInput(input: String?): Boolean {
        if (input.isNullOrBlank()) return false
        return extractBatchTokens(input).size >= 2
    }

    /**
     * Extracts ordered, deduplicated Bilibili video/shortlink/BV/av tokens from [rawText]
     * (excluding pure collection URLs, matching `biliwave-core::extract_batch_video_inputs`).
     */
    fun extractBatchTokens(rawText: String?): List<String> {
        if (rawText.isNullOrBlank()) return emptyList()

        val urlMatches = BILI_URL_REGEX.findAll(rawText).toList()
        val urlRanges = urlMatches.map { it.range }
        val candidates = mutableListOf<Pair<Int, String>>()

        for (match in urlMatches) {
            val cleaned = trimTrailingPunctuation(match.value)
            if (isCollectionUrl(cleaned)) continue
            candidates += match.range.first to cleaned
        }

        for (match in BVID_TOKEN_REGEX.findAll(rawText)) {
            if (overlapsAny(match.range, urlRanges)) continue
            if (!isTokenBoundary(rawText, match.range.first, match.range.last + 1)) continue
            candidates += match.range.first to match.value
        }

        for (match in AVID_TOKEN_REGEX.findAll(rawText)) {
            if (overlapsAny(match.range, urlRanges)) continue
            if (!isTokenBoundary(rawText, match.range.first, match.range.last + 1)) continue
            candidates += match.range.first to match.value.lowercase()
        }

        candidates.sortBy { it.first }
        val seenKeys = LinkedHashSet<String>()
        val result = ArrayList<String>(candidates.size)
        for ((_, token) in candidates) {
            val key = batchDedupKey(token)
            if (seenKeys.add(key)) {
                result += token
            }
        }
        return result
    }

    /**
     * Extracts a BV ID (e.g. `BV1xx411c7mD`) if present in [input].
     */
    fun extractBvid(input: String?): String? {
        if (input.isNullOrBlank()) return null
        return BVID_REGEX.find(input)?.groupValues?.get(1)
    }

    /** Extracts an optional `?p=<n>` / `&p=<n>` page number if present in [input]. */
    fun extractPageParam(input: String?): Int? {
        if (input.isNullOrBlank()) return null
        return PAGE_PARAM_REGEX.find(input)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
    }

    private fun batchDedupKey(token: String): String {
        val page = extractPageParam(token)
        val bvid = extractBvid(token)
        if (bvid != null) {
            return if (page != null) "bv:$bvid:p$page" else "bv:$bvid"
        }
        val avid = AVID_REGEX.find(token)?.groupValues?.get(1)?.lowercase()
        if (avid != null) {
            return if (page != null) "av:$avid:p$page" else "av:$avid"
        }
        return "url:$token"
    }

    private fun overlapsAny(range: IntRange, ranges: List<IntRange>): Boolean =
        ranges.any { other -> range.first <= other.last && range.last >= other.first }

    private fun isTokenBoundary(text: String, start: Int, endExclusive: Int): Boolean {
        val prevOk = start == 0 || !isAsciiWordChar(text[start - 1])
        val nextOk = endExclusive >= text.length || !isAsciiWordChar(text[endExclusive])
        return prevOk && nextOk
    }

    private fun isAsciiWordChar(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'A'..'Z' || ch in 'a'..'z' || ch == '_'

    private fun trimTrailingPunctuation(url: String): String {
        return url.trimEnd(
            '.', ',', ';', ')', ']', '}', '"', '\'',
            '】', '）', '。', '，', '！', '？', '；', '》', '」', '”', '’',
        )
    }
}
