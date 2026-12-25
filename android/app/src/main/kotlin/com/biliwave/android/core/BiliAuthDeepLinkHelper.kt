package com.biliwave.android.core

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import com.biliwave.android.ui.components.QrCodeEncoder
import com.biliwave.android.ui.components.QrMatrix
import java.net.URLEncoder

/**
 * Helpers for same-device Bilibili QR authorization (`LD-01`):
 * 1. Launch the official Bilibili Android client via `bilibili://browser/?url=<encoded>`
 *    (falling back to the external browser only when no Bilibili client handles it).
 * 2. Render & save the login QR code PNG to the system Gallery via `MediaStore` so users can
 *    always complete login using Bilibili App's "扫一扫 → 相册".
 */
object BiliAuthDeepLinkHelper {

    const val BILIBILI_MAIN_PACKAGE = "tv.danmaku.bili"
    const val BILIBILI_INTL_PACKAGE = "com.bilibili.app.in"
    val BILIBILI_PACKAGES: List<String> = listOf(BILIBILI_MAIN_PACKAGE, BILIBILI_INTL_PACKAGE)

    enum class AuthLaunchResult {
        OPENED_IN_BILI_APP,
        OPENED_IN_BROWSER,
        FAILED,
    }

    /**
     * Builds the Bilibili app deep-link URI `bilibili://browser/?url=<url-encoded qrUrl>`.
     * Returns `null` when [qrUrl] is blank or does not use `http(s)`.
     */
    fun buildBiliAppAuthUri(qrUrl: String): String? {
        val clean = qrUrl.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
        val encoded = URLEncoder.encode(clean, Charsets.UTF_8.name())
        return "bilibili://browser/?url=$encoded"
    }

    /** Returns the first installed official Bilibili package (`tv.danmaku.bili` or `com.bilibili.app.in`), or `null`. */
    fun findInstalledBilibiliPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in BILIBILI_PACKAGES) {
            val installed = runCatching {
                pm.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
            if (installed) return pkg
        }
        return null
    }

    fun isBilibiliAppInstalled(context: Context): Boolean =
        findInstalledBilibiliPackage(context) != null

    /**
     * Attempts to open [qrUrl] inside the installed Bilibili Android client first via
     * `bilibili://browser/?url=...`; falls back to the system browser when unavailable.
     */
    fun openAuthUrl(context: Context, qrUrl: String): AuthLaunchResult {
        val clean = qrUrl.trim()
        val deepLink = buildBiliAppAuthUri(clean) ?: return AuthLaunchResult.FAILED
        val needsNewTask = context !is Activity

        val installedPkg = findInstalledBilibiliPackage(context)
        val appIntents = buildList {
            if (installedPkg != null) {
                add(
                    Intent(Intent.ACTION_VIEW, deepLink.toUri()).apply {
                        setPackage(installedPkg)
                        if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
            add(
                Intent(Intent.ACTION_VIEW, deepLink.toUri()).apply {
                    if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        }

        for (intent in appIntents) {
            val launched = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) {
                return AuthLaunchResult.OPENED_IN_BILI_APP
            }
        }

        val browserIntent = Intent(Intent.ACTION_VIEW, clean.toUri()).apply {
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openedBrowser = runCatching {
            context.startActivity(browserIntent)
            true
        }.getOrDefault(false)

        return if (openedBrowser) AuthLaunchResult.OPENED_IN_BROWSER else AuthLaunchResult.FAILED
    }

    /**
     * Pure JVM rasterizer converting a [QrMatrix] into a crisp square ARGB pixel buffer
     * with a white quiet zone suitable for PNG export to Gallery.
     */
    internal fun renderQrMatrixToPixels(
        matrix: QrMatrix,
        targetSizePx: Int = DEFAULT_EXPORT_SIZE_PX,
        quietZonePx: Int = DEFAULT_QUIET_ZONE_PX,
    ): Pair<Int, IntArray> {
        val safeTarget = targetSizePx.coerceIn(256, 2048)
        val safeQuiet = quietZonePx.coerceIn(8, safeTarget / 4)
        val available = (safeTarget - safeQuiet * 2).coerceAtLeast(matrix.width)
        val scale = (available / matrix.width).coerceAtLeast(1)
        val qrDrawSize = matrix.width * scale
        val imageSize = qrDrawSize + safeQuiet * 2
        val pixels = IntArray(imageSize * imageSize) { PIXEL_WHITE }

        for (y in 0 until matrix.height) {
            val pyStart = safeQuiet + y * scale
            for (x in 0 until matrix.width) {
                if (!matrix[x, y]) continue
                val pxStart = safeQuiet + x * scale
                for (dy in 0 until scale) {
                    val rowOffset = (pyStart + dy) * imageSize + pxStart
                    for (dx in 0 until scale) {
                        pixels[rowOffset + dx] = PIXEL_BLACK
                    }
                }
            }
        }
        return imageSize to pixels
    }

    /**
     * Encodes [qrUrl] and exports it as a crisp PNG image into the user's Pictures/BiliWave gallery
     * via `MediaStore`. Safe to call on a background dispatcher (or directly from a button coroutine).
     */
    fun saveQrUrlToGallery(
        context: Context,
        qrUrl: String,
        displayName: String = "BiliWave_QR_${System.currentTimeMillis()}.png",
    ): Result<Uri> {
        val matrix = QrCodeEncoder.encodeQrMatrix(qrUrl)
            ?: return Result.failure(IllegalArgumentException("二维码内容为空，无法保存"))
        return saveQrMatrixToGallery(context, matrix, displayName)
    }

    /**
     * Exports [matrix] as a crisp PNG image into `Pictures/BiliWave` via `MediaStore`.
     */
    fun saveQrMatrixToGallery(
        context: Context,
        matrix: QrMatrix,
        displayName: String = "BiliWave_QR_${System.currentTimeMillis()}.png",
    ): Result<Uri> = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            check(context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) { "请允许存储权限后再保存二维码" }
        }
        val (size, pixels) = renderQrMatrixToPixels(matrix)
        val bitmap = createBitmap(size, size)
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size)

        val resolver = context.applicationContext.contentResolver
        val safeName = displayName.trim().ifBlank { "BiliWave_QR_${System.currentTimeMillis()}.png" }
            .let { if (it.endsWith(".png", ignoreCase = true)) it else "$it.png" }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/BiliWave")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法创建相册图片条目")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IllegalStateException("二维码图片编码失败")
                }
            } ?: throw IllegalStateException("无法写入相册输出流")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publish = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publish, null, null)
            }
            uri
        } catch (err: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw err
        } finally {
            bitmap.recycle()
        }
    }

    private const val DEFAULT_EXPORT_SIZE_PX = 720
    private const val DEFAULT_QUIET_ZONE_PX = 48
    private const val PIXEL_WHITE = -0x1
    private const val PIXEL_BLACK = -0x1000000
}
