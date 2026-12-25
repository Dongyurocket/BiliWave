package com.biliwave.android.playback

/**
 * Classification of an audio-stream failure (`L-03`).
 *
 * - [TRANSIENT]: expired/rotated signed CDN URLs, `403`/`410`/`416`, HTTP 5xx and I/O blips.
 *   These are retried against the resolved `backupUrls` first, then at most twice with an
 *   exponential backoff `forceRefresh`.
 * - [PERMANENT]: the media itself is gone (`-404`), invisible/blocked (`62002`), or
 *   copyright-restricted. Retrying burns requests and API risk-control budget, so the queue
 *   advances immediately instead of spinning.
 */
enum class StreamFailureKind {
    TRANSIENT,
    PERMANENT,
}

/**
 * Pure, JVM-testable classifier for Bilibili stream failures (`L-03`).
 */
object BiliStreamFailureClassifier {

    private val PERMANENT_API_CODES = listOf("-404", "62002", "-10403", "87008")
    private val PERMANENT_KEYWORDS = listOf(
        "版权",
        "不可见",
        "已删除",
        "已失效",
        "不存在",
        "没有找到",
        "区域限制",
        "仅限",
        "解码",
        "不支持该音频",
        "copyright",
    )

    /**
     * @param httpStatus HTTP response code surfaced by Media3 (or `null` when the failure was
     *   raised before headers arrived).
     * @param isTransientIo Media3 reported an I/O/network/socket level failure.
     * @param detail Human-readable error detail (e.g. `请求错误 (-404)`).
     */
    fun classify(
        httpStatus: Int?,
        isTransientIo: Boolean,
        detail: String? = null,
    ): StreamFailureKind {
        val text = detail.orEmpty().lowercase()
        if (PERMANENT_API_CODES.any { text.contains(it) }) return StreamFailureKind.PERMANENT
        if (PERMANENT_KEYWORDS.any { text.contains(it.lowercase()) }) {
            return StreamFailureKind.PERMANENT
        }
        // HTTP 404 is only permanently fatal for a Bilibili API payload; a bare CDN 404 is a
        // normal hotlink/signed-URL rotation and is healed by the backup CDN fallback path.
        if (httpStatus == 404 && text.isNotBlank()) return StreamFailureKind.PERMANENT
        return StreamFailureKind.TRANSIENT
    }
}

/**
 * Consecutive permanent/transient failure circuit breaker (`L-03`).
 *
 * Any `STATE_READY` resets the counter. Below [threshold] the queue auto-advances to the next
 * track; reaching [threshold] trips the breaker so a plane/underground network outage or
 * risk-control (`-352`/`-412`) block never turns into an infinite API storm.
 */
class ConsecutiveFailureCircuitBreaker(
    val threshold: Int = DEFAULT_THRESHOLD,
) {
    private var failures: Int = 0

    enum class Decision {
        /** Still below the threshold: auto-advance to the next playable track. */
        ADVANCE,

        /** Threshold reached: stop playback and surface a retryable error. */
        TRIP,
    }

    val consecutiveFailures: Int
        get() = failures

    val isTripped: Boolean
        get() = failures >= threshold

    fun onTrackReady() {
        failures = 0
    }

    fun onFailure(): Decision {
        failures += 1
        return if (failures >= threshold) Decision.TRIP else Decision.ADVANCE
    }

    fun reset() {
        failures = 0
    }

    companion object {
        const val DEFAULT_THRESHOLD = 3
    }
}
