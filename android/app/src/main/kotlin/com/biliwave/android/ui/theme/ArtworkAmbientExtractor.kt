package com.biliwave.android.ui.theme

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Safety-clamped ambient gradient stops derived from album artwork for a single theme polarity.
 */
@Immutable
data class ArtworkAmbientColors(
    val top: Color,
    val middle: Color,
    val bottom: Color,
    val glow: Color,
    val isNeutralFallback: Boolean = false,
) {
    fun gradientStops(): List<Color> = listOf(top, middle, bottom)
}

/**
 * Theme-independent extraction result holding both dark and light ambient palettes so
 * toggling theme mode requires zero bitmap re-sampling.
 */
@Immutable
data class ArtworkAmbientPair(
    val dark: ArtworkAmbientColors,
    val light: ArtworkAmbientColors,
    val seedHue: Float,
    val isNeutralFallback: Boolean,
) {
    fun forTheme(isDark: Boolean): ArtworkAmbientColors = if (isDark) dark else light
}

/**
 * Pure JVM HSL triple (`h` in `[0, 360)`, `s` in `[0, 1]`, `l` in `[0, 1]`).
 */
data class HslColor(
    val h: Float,
    val s: Float,
    val l: Float,
)

/**
 * Zero-dependency album artwork ambient color extractor (`BiliWave 3.0` §2.2 C).
 *
 * - Downsamples source [Bitmap] to `24 x 24` on `Dispatchers.Default` (no Palette library needed).
 * - Filters out near-black (`L < 0.08`), near-white (`L > 0.92`), and achromatic (`S < 0.12`) pixels.
 * - Clamps extracted HSL strictly within WCAG AAA (>= 7:1 foreground text) safe envelopes:
 *   - Dark: `L in [0.10, 0.22]` (tuned `[0.11, 0.17]`), `S <= 0.45` (tuned `[0.18, 0.42]`)
 *   - Light: `L in [0.91, 0.96]` (tuned `[0.91, 0.95]`), `S <= 0.22` (tuned `[0.10, 0.22]`)
 * - Caches results in a thread-safe LRU-32 cache keyed by artwork URL/cache key.
 */
object ArtworkAmbientExtractor {
    const val SAMPLE_DIMENSION: Int = 24
    const val MAX_CACHE_ENTRIES: Int = 32

    // Dark safe envelope (subset of L in [0.10, 0.22], S <= 0.45 guaranteeing >= 7:1 for all hues)
    const val DARK_MIN_S = 0.18f
    const val DARK_MAX_S = 0.42f
    const val DARK_MIN_L = 0.11f
    const val DARK_MAX_L = 0.17f
    const val DARK_MID_L = 0.08f

    // Light safe envelope (subset of L in [0.91, 0.96], S <= 0.22 guaranteeing >= 7:1 for all hues)
    const val LIGHT_MIN_S = 0.10f
    const val LIGHT_MAX_S = 0.22f
    const val LIGHT_MIN_L = 0.91f
    const val LIGHT_MAX_L = 0.95f

    private const val HUE_BUCKET_COUNT = 24 // 15-degree buckets
    private const val MIN_CHROMATIC_RATIO = 0.04f

    val NeutralDark = ArtworkAmbientColors(
        top = Color(0xFF1A1A22),
        middle = Color(0xFF101016),
        bottom = BgCanvasDark,
        glow = Color(0xFF23232E),
        isNeutralFallback = true,
    )

    val NeutralLight = ArtworkAmbientColors(
        top = Color(0xFFECEEF3),
        middle = Color(0xFFF0F1F5),
        bottom = BgCanvasLight,
        glow = Color(0xFFE5E7EE),
        isNeutralFallback = true,
    )

    val NeutralPair = ArtworkAmbientPair(
        dark = NeutralDark,
        light = NeutralLight,
        seedHue = 0f,
        isNeutralFallback = true,
    )

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, ArtworkAmbientPair>(
        MAX_CACHE_ENTRIES,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArtworkAmbientPair>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun getCached(cacheKey: String): ArtworkAmbientPair? {
        if (cacheKey.isBlank()) return null
        return synchronized(cacheLock) { cache[cacheKey] }
    }

    fun putCached(cacheKey: String, pair: ArtworkAmbientPair) {
        if (cacheKey.isBlank()) return
        synchronized(cacheLock) {
            cache[cacheKey] = pair
        }
    }

    fun clearCache() {
        synchronized(cacheLock) { cache.clear() }
    }

    fun cacheSize(): Int = synchronized(cacheLock) { cache.size }

    /**
     * Extracts and caches the ambient palette for [bitmap] off the main thread.
     * Never mutates or recycles the caller's [bitmap].
     */
    suspend fun extractFromBitmap(
        cacheKey: String,
        bitmap: Bitmap?,
    ): ArtworkAmbientPair {
        if (cacheKey.isNotBlank()) {
            getCached(cacheKey)?.let { return it }
        }
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return NeutralPair
        }
        val pair = withContext(Dispatchers.Default) {
            extractFromBitmapSync(bitmap)
        }
        if (cacheKey.isNotBlank()) {
            putCached(cacheKey, pair)
        }
        return pair
    }

    internal fun extractFromBitmapSync(bitmap: Bitmap): ArtworkAmbientPair {
        val pixels = sampleBitmapPixels(bitmap) ?: return NeutralPair
        return extractFromPixels(pixels)
    }

    private fun sampleBitmapPixels(source: Bitmap): IntArray? {
        var softwareCopy: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val readable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                source.config == Bitmap.Config.HARDWARE
            ) {
                source.copy(Bitmap.Config.ARGB_8888, false)?.also { softwareCopy = it } ?: return null
            } else {
                source
            }
            val target = if (readable.width == SAMPLE_DIMENSION && readable.height == SAMPLE_DIMENSION) {
                readable
            } else {
                Bitmap.createScaledBitmap(readable, SAMPLE_DIMENSION, SAMPLE_DIMENSION, true)
                    .also { if (it !== readable) scaled = it }
            }
            val pixels = IntArray(target.width * target.height)
            target.getPixels(pixels, 0, target.width, 0, 0, target.width, target.height)
            pixels
        } catch (_: Throwable) {
            null
        } finally {
            scaled?.let { if (!it.isRecycled) it.recycle() }
            softwareCopy?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    /**
     * Pure JVM core: extracts dominant chromatic hue from ARGB [pixels] and clamps to WCAG AAA
     * dark & light ambient palettes.
     */
    fun extractFromPixels(pixels: IntArray): ArtworkAmbientPair {
        if (pixels.isEmpty()) return NeutralPair

        val bucketWeights = FloatArray(HUE_BUCKET_COUNT)
        val bucketSin = FloatArray(HUE_BUCKET_COUNT)
        val bucketCos = FloatArray(HUE_BUCKET_COUNT)
        val bucketSatSum = FloatArray(HUE_BUCKET_COUNT)
        val bucketLightSum = FloatArray(HUE_BUCKET_COUNT)

        var opaqueCount = 0
        var chromaticCount = 0

        for (argb in pixels) {
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 128) continue
            opaqueCount++

            val hsl = argbToHsl(argb)
            if (hsl.l < 0.08f || hsl.l > 0.92f || hsl.s < 0.12f) continue
            chromaticCount++

            val bucket = (((hsl.h % 360f) + 360f) % 360f / (360f / HUE_BUCKET_COUNT))
                .toInt()
                .coerceIn(0, HUE_BUCKET_COUNT - 1)
            val lightnessScore = (1f - abs(hsl.l - 0.5f) * 1.2f).coerceAtLeast(0.15f)
            val weight = (0.40f + 0.60f * hsl.s) * lightnessScore

            val rad = Math.toRadians(hsl.h.toDouble())
            bucketWeights[bucket] += weight
            bucketSin[bucket] += (sin(rad) * weight).toFloat()
            bucketCos[bucket] += (cos(rad) * weight).toFloat()
            bucketSatSum[bucket] += hsl.s * weight
            bucketLightSum[bucket] += hsl.l * weight
        }

        if (opaqueCount == 0 || chromaticCount.toFloat() / opaqueCount.toFloat() < MIN_CHROMATIC_RATIO) {
            return NeutralPair
        }

        var bestBucket = 0
        var bestWeight = -1f
        for (i in 0 until HUE_BUCKET_COUNT) {
            if (bucketWeights[i] > bestWeight) {
                bestWeight = bucketWeights[i]
                bestBucket = i
            }
        }
        if (bestWeight <= 0f) return NeutralPair

        // Blend winning bucket with its immediate +/-15° neighbors for hue stability.
        val prevBucket = (bestBucket - 1 + HUE_BUCKET_COUNT) % HUE_BUCKET_COUNT
        val nextBucket = (bestBucket + 1) % HUE_BUCKET_COUNT
        val totalWeight = bucketWeights[prevBucket] + bucketWeights[bestBucket] + bucketWeights[nextBucket]
        if (totalWeight <= 0f) return NeutralPair

        val sumSin = bucketSin[prevBucket] + bucketSin[bestBucket] + bucketSin[nextBucket]
        val sumCos = bucketCos[prevBucket] + bucketCos[bestBucket] + bucketCos[nextBucket]
        val meanHue = ((Math.toDegrees(atan2(sumSin.toDouble(), sumCos.toDouble())).toFloat()) + 360f) % 360f
        val meanSat = (bucketSatSum[prevBucket] + bucketSatSum[bestBucket] + bucketSatSum[nextBucket]) / totalWeight
        val meanLight = (bucketLightSum[prevBucket] + bucketLightSum[bestBucket] + bucketLightSum[nextBucket]) / totalWeight

        return clampToAmbientPair(HslColor(h = meanHue, s = meanSat, l = meanLight))
    }

    /**
     * Pure JVM HSL safety clamping function. Guarantees dark and light ambient top/middle/glow
     * colors strictly reside within the WCAG AAA (>= 7:1) contrast envelope.
     */
    fun clampToAmbientPair(seed: HslColor): ArtworkAmbientPair {
        val hue = ((seed.h % 360f) + 360f) % 360f
        if (seed.s < 0.08f) return NeutralPair

        val darkSat = seed.s.coerceIn(DARK_MIN_S, DARK_MAX_S)
        val darkTopL = (DARK_MIN_L + (DARK_MAX_L - DARK_MIN_L) * seed.l.coerceIn(0f, 1f))
            .coerceIn(DARK_MIN_L, DARK_MAX_L)
        val darkTop = hslToColor(hue, darkSat, darkTopL)
        val darkMiddle = hslToColor(hue, (darkSat * 0.72f).coerceAtMost(DARK_MAX_S), DARK_MID_L)
        val darkGlow = hslToColor(hue, (darkSat * 1.05f).coerceAtMost(0.45f), (darkTopL + 0.03f).coerceAtMost(0.20f))

        val lightSat = (seed.s * 0.45f).coerceIn(LIGHT_MIN_S, LIGHT_MAX_S)
        val lightTopL = (LIGHT_MIN_L + (LIGHT_MAX_L - LIGHT_MIN_L) * (0.35f + 0.65f * seed.l.coerceIn(0f, 1f)))
            .coerceIn(LIGHT_MIN_L, LIGHT_MAX_L)
        val lightTop = hslToColor(hue, lightSat, lightTopL)
        val lightMiddle = hslToColor(hue, (lightSat * 0.55f).coerceAtMost(LIGHT_MAX_S), 0.945f)
        val lightGlow = hslToColor(hue, (lightSat * 1.0f).coerceAtMost(LIGHT_MAX_S), (lightTopL - 0.01f).coerceAtLeast(LIGHT_MIN_L))

        return ArtworkAmbientPair(
            dark = ArtworkAmbientColors(
                top = darkTop,
                middle = darkMiddle,
                bottom = BgCanvasDark,
                glow = darkGlow,
                isNeutralFallback = false,
            ),
            light = ArtworkAmbientColors(
                top = lightTop,
                middle = lightMiddle,
                bottom = BgCanvasLight,
                glow = lightGlow,
                isNeutralFallback = false,
            ),
            seedHue = hue,
            isNeutralFallback = false,
        )
    }

    fun argbToHsl(argb: Int): HslColor {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return rgbToHsl(r, g, b)
    }

    fun colorToHsl(color: Color): HslColor = rgbToHsl(color.red, color.green, color.blue)

    fun rgbToHsl(r: Float, g: Float, b: Float): HslColor {
        val maxVal = max(r, max(g, b))
        val minVal = min(r, min(g, b))
        val delta = maxVal - minVal
        val l = (maxVal + minVal) * 0.5f

        val s = if (delta < 1e-6f) {
            0f
        } else {
            (delta / (1f - abs(2f * l - 1f))).coerceIn(0f, 1f)
        }

        val h = when {
            delta < 1e-6f -> 0f
            maxVal == r -> 60f * (((g - b) / delta) % 6f)
            maxVal == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        return HslColor(
            h = ((h % 360f) + 360f) % 360f,
            s = s,
            l = l.coerceIn(0f, 1f),
        )
    }

    fun hslToColor(h: Float, s: Float, l: Float): Color {
        val hue = ((h % 360f) + 360f) % 360f
        val sat = s.coerceIn(0f, 1f)
        val lig = l.coerceIn(0f, 1f)

        val c = (1f - abs(2f * lig - 1f)) * sat
        val x = c * (1f - abs((hue / 60f) % 2f - 1f))
        val m = lig - c * 0.5f

        val (rp, gp, bp) = when {
            hue < 60f -> Triple(c, x, 0f)
            hue < 120f -> Triple(x, c, 0f)
            hue < 180f -> Triple(0f, c, x)
            hue < 240f -> Triple(0f, x, c)
            hue < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color(
            red = (rp + m).coerceIn(0f, 1f),
            green = (gp + m).coerceIn(0f, 1f),
            blue = (bp + m).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }
}
