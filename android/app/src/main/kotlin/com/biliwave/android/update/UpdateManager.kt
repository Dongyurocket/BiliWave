package com.biliwave.android.update

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import com.biliwave.android.BuildConfig
import com.biliwave.android.core.UpdateCheckInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : UpdateDownloadState
    data object Verifying : UpdateDownloadState
    data class ReadyToInstall(val apkFile: File) : UpdateDownloadState
    data class NeedsInstallPermission(val apkFile: File) : UpdateDownloadState
    data class Error(val message: String) : UpdateDownloadState
}

sealed interface UpdateDownloadResult {
    data class ReadyToInstall(val apkFile: File) : UpdateDownloadResult
    data class Failed(val message: String) : UpdateDownloadResult
}

sealed interface UpdateInstallLaunchResult {
    data object Launched : UpdateInstallLaunchResult
    data object PermissionRequired : UpdateInstallLaunchResult
    data class Failed(val message: String) : UpdateInstallLaunchResult
}

/**
 * Manages update preferences (`biliwave_update_prefs`), stale APK cleanup,
 * allowlist-enforced HTTPS streaming APK downloads, SHA-256 integrity checks,
 * and `FileProvider`-scoped Android system installer launches.
 */
class UpdateManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoCheckEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_CHECK_UPDATE, true)

    fun setAutoCheckEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_CHECK_UPDATE, enabled) }
    }

    fun lastCheckEpochMs(): Long = prefs.getLong(KEY_LAST_CHECK_EPOCH_MS, 0L)

    fun recordLastCheckEpochMs(epochMs: Long = System.currentTimeMillis()) {
        prefs.edit { putLong(KEY_LAST_CHECK_EPOCH_MS, epochMs) }
    }

    fun ignoredVersion(): String = prefs.getString(KEY_IGNORED_VERSION, "").orEmpty()

    fun setIgnoredVersion(version: String) {
        prefs.edit { putString(KEY_IGNORED_VERSION, normalizeVersion(version)) }
    }

    fun cleanupStaleApks(): Int = cleanupStaleApks(appContext.cacheDir)

    suspend fun downloadApk(
        info: UpdateCheckInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        onVerifying: () -> Unit = {},
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        val preflightError = validateInAppDownloadEligibility(info)
        if (preflightError != null) {
            return@withContext UpdateDownloadResult.Failed(preflightError)
        }
        val rawUrl = info.downloadUrl!!.trim()
        val expectedSha = info.expectedSha256!!.trim()

        val updatesDir = File(appContext.cacheDir, UPDATES_DIR_NAME).apply { mkdirs() }
        val fileName = sanitizeApkFileName(info.assetName, info.latestVersion)
        val partFile = File(updatesDir, "$fileName.part")
        val targetApk = File(updatesDir, fileName)

        if (partFile.exists()) partFile.delete()

        // BW-085: immediately disconnect blocking HttpURLConnection when the coroutine is cancelled
        // so cancelling a slow APK download does not wait up to READ_TIMEOUT_MS (30s).
        val activeConnection = AtomicReference<HttpURLConnection?>(null)
        try {
            withCancellableHttpConnection(activeConnection) {
                val connection = openAllowedConnectionWithRedirects(rawUrl, activeConnection)
                coroutineContext.ensureActive()
                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    return@withCancellableHttpConnection UpdateDownloadResult.Failed("下载安装包失败（HTTP $responseCode）")
                }

                val contentLength = connection.contentLengthLong
                val expectedTotal = when {
                    contentLength > 0L -> contentLength
                    (info.assetSizeBytes ?: 0L) > 0L -> info.assetSizeBytes!!
                    else -> -1L
                }

                var downloaded = 0L
                var lastReportedBytes = 0L
                var lastReportAt = 0L
                onProgress(0L, expectedTotal)

                BufferedInputStream(connection.inputStream).use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (downloaded - lastReportedBytes >= PROGRESS_BYTE_STEP || now - lastReportAt >= PROGRESS_TIME_STEP_MS) {
                                lastReportedBytes = downloaded
                                lastReportAt = now
                                onProgress(downloaded, expectedTotal)
                            }
                        }
                        output.flush()
                    }
                }
                coroutineContext.ensureActive()
                onProgress(downloaded, if (expectedTotal > 0L) expectedTotal else downloaded)

                // DEC-2 / AU-13: Strict Fail-Closed SHA-256 verification (never skip missing/blank hashes).
                onVerifying()
                if (!verifyFileSha256(partFile, expectedSha)) {
                    partFile.delete()
                    return@withCancellableHttpConnection UpdateDownloadResult.Failed("安装包校验失败，已自动删除，请重试或通过浏览器下载")
                }

                if (targetApk.exists()) targetApk.delete()
                if (!partFile.renameTo(targetApk)) {
                    partFile.copyTo(targetApk, overwrite = true)
                    partFile.delete()
                }

                UpdateDownloadResult.ReadyToInstall(targetApk)
            }
        } catch (cancel: CancellationException) {
            partFile.delete()
            throw cancel
        } catch (err: Exception) {
            coroutineContext.ensureActive()
            partFile.delete()
            UpdateDownloadResult.Failed("下载失败：${err.message ?: "网络连接中断"}")
        } finally {
            runCatching { activeConnection.getAndSet(null)?.disconnect() }
        }
    }

    fun canRequestPackageInstalls(context: Context = appContext): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun launchApkInstaller(context: Context = appContext, apkFile: File): UpdateInstallLaunchResult {
        if (!apkFile.exists() || !apkFile.isFile) {
            return UpdateInstallLaunchResult.Failed("安装包文件不存在，请重新下载")
        }
        if (!canRequestPackageInstalls(context)) {
            return UpdateInstallLaunchResult.PermissionRequired
        }
        return runCatching {
            val authority = "${context.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            UpdateInstallLaunchResult.Launched
        }.getOrElse { err ->
            UpdateInstallLaunchResult.Failed("无法拉起系统安装器：${err.message ?: "未知错误"}")
        }
    }

    fun openUnknownAppSourcesSettings(context: Context = appContext): Boolean {
        return runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri(),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private suspend fun openAllowedConnectionWithRedirects(
        initialUrl: String,
        activeConnection: AtomicReference<HttpURLConnection?>,
    ): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            coroutineContext.ensureActive()
            if (!isAllowedDownloadUrl(currentUrl)) {
                throw SecurityException("重定向目标不在官方下载白名单中")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "BiliWave/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/octet-stream")
            }
            activeConnection.set(conn)
            coroutineContext.ensureActive()
            val status = conn.responseCode
            if (status in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                activeConnection.compareAndSet(conn, null)
                conn.disconnect()
                if (location.isNullOrBlank() || hop >= MAX_REDIRECTS) {
                    throw IllegalStateException("重定向次数过多或缺少目标地址")
                }
                currentUrl = URI(currentUrl).resolve(location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    companion object {
        const val PREFS_NAME = "biliwave_update_prefs"
        const val KEY_AUTO_CHECK_UPDATE = "auto_check_update"
        const val KEY_LAST_CHECK_EPOCH_MS = "last_check_epoch_ms"
        const val KEY_IGNORED_VERSION = "ignored_version"
        const val UPDATES_DIR_NAME = "updates"
        const val TARGET_ANDROID_ARM64 = "android_arm64"
        const val REQUIRED_APK_ABI = "arm64-v8a"
        const val DEFAULT_THROTTLE_MS = 24L * 60L * 60L * 1000L
        const val AUTO_CHECK_STARTUP_DELAY_MS = 4_000L

        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_REDIRECTS = 5
        private const val PROGRESS_BYTE_STEP = 64L * 1024L
        private const val PROGRESS_TIME_STEP_MS = 120L

        private val ALLOWED_DOWNLOAD_HOSTS = setOf(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )

        private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

        /**
         * Runs [block] while immediately calling `HttpURLConnection.disconnect()` from a companion
         * watcher coroutine whenever the enclosing coroutine is cancelled (`BW-085`), aborting
         * blocking socket reads without waiting for `READ_TIMEOUT_MS`.
         */
        internal suspend fun <T> withCancellableHttpConnection(
            activeConnection: AtomicReference<HttpURLConnection?>,
            block: suspend () -> T,
        ): T = coroutineScope {
            val watcher = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    runCatching { activeConnection.getAndSet(null)?.disconnect() }
                }
            }
            try {
                block()
            } finally {
                watcher.cancel()
                runCatching { activeConnection.getAndSet(null)?.disconnect() }
            }
        }

        fun normalizeVersion(version: String): String =
            version.trim().removePrefix("v").removePrefix("V")

        fun shouldAutoCheck(
            autoEnabled: Boolean,
            lastCheckMs: Long,
            nowMs: Long,
            throttleMs: Long = DEFAULT_THROTTLE_MS,
        ): Boolean {
            if (!autoEnabled) return false
            if (lastCheckMs <= 0L) return true
            val elapsed = nowMs - lastCheckMs
            return elapsed >= throttleMs
        }

        fun shouldPromptUpdate(
            info: UpdateCheckInfo,
            ignoredVersion: String,
            isManual: Boolean,
        ): Boolean {
            if (!info.hasUpdate) return false
            if (isManual) return true
            val ignored = normalizeVersion(ignoredVersion)
            val latest = normalizeVersion(info.latestVersion)
            if (ignored.isNotEmpty() && ignored.equals(latest, ignoreCase = true)) {
                return false
            }
            return true
        }

        fun isAllowedDownloadUrl(url: String?): Boolean {
            val raw = url?.trim().orEmpty()
            if (raw.isEmpty()) return false
            val uri = runCatching { URI(raw) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (uri.userInfo != null) return false
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
            return host in ALLOWED_DOWNLOAD_HOSTS
        }

        fun isArm64Supported(
            supportedAbis: Array<String> = runCatching { Build.SUPPORTED_ABIS }.getOrDefault(emptyArray()),
        ): Boolean = supportedAbis.any { it.equals(REQUIRED_APK_ABI, ignoreCase = true) }

        fun isValidSha256Hex(expectedHex: String?): Boolean {
            val normalized = expectedHex?.trim()?.lowercase().orEmpty()
            return SHA256_HEX_REGEX.matches(normalized)
        }

        /**
         * Validates whether [info] is eligible for in-app APK download & install (`AU-13` / `DEC-2`):
         * 1. Device must support `arm64-v8a` (otherwise redirect user to browser Release page).
         * 2. Download URL must be HTTPS on an allowlisted GitHub Releases host.
         * 3. `expectedSha256` must be present and valid 64-hex (Fail-Closed).
         *
         * Returns `null` when eligible, or a clear user-facing error message when blocked.
         */
        fun validateInAppDownloadEligibility(
            info: UpdateCheckInfo,
            supportedAbis: Array<String> = runCatching { Build.SUPPORTED_ABIS }.getOrDefault(emptyArray()),
        ): String? {
            if (!isArm64Supported(supportedAbis)) {
                return "当前设备不支持 arm64-v8a 安装包，请通过浏览器前往 GitHub Release 页面手动下载"
            }
            if (!isAllowedDownloadUrl(info.downloadUrl)) {
                return "不支持的下载地址，请通过浏览器前往发布页下载"
            }
            if (!isValidSha256Hex(info.expectedSha256)) {
                return "未获取到官方 SHA-256 校验和，为保障安全已禁止应用内自动安装，请前往 GitHub Release 页面手动下载"
            }
            return null
        }

        fun canDownloadInApp(
            info: UpdateCheckInfo,
            supportedAbis: Array<String> = runCatching { Build.SUPPORTED_ABIS }.getOrDefault(emptyArray()),
        ): Boolean = validateInAppDownloadEligibility(info, supportedAbis) == null

        suspend fun verifyFileSha256(file: File, expectedHex: String): Boolean {
            val normalizedExpected = expectedHex.trim().lowercase()
            if (!SHA256_HEX_REGEX.matches(normalizedExpected)) return false
            if (!file.exists() || !file.isFile) return false
            return try {
                val digest = MessageDigest.getInstance("SHA-256")
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        digest.update(buffer, 0, read)
                    }
                }
                val actualHex = digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
                actualHex == normalizedExpected
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            }
        }

        fun cleanupStaleApks(cacheDir: File): Int {
            val updatesDir = File(cacheDir, UPDATES_DIR_NAME)
            if (!updatesDir.exists() || !updatesDir.isDirectory) return 0
            var deleted = 0
            updatesDir.listFiles().orEmpty().forEach { file ->
                if (file.isFile) {
                    val lower = file.name.lowercase()
                    if (lower.endsWith(".apk") || lower.endsWith(".part")) {
                        if (file.delete()) deleted++
                    }
                }
            }
            return deleted
        }

        fun sanitizeApkFileName(assetName: String?, latestVersion: String): String {
            val base = assetName
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                ?.takeIf { it.isNotBlank() && it != "." && it != ".." }
                ?: "BiliWave_${normalizeVersion(latestVersion).ifBlank { "update" }}_android-arm64.apk"
            return if (base.endsWith(".apk", ignoreCase = true)) base else "$base.apk"
        }

        fun formatFileSize(bytes: Long?): String {
            val value = bytes ?: return ""
            if (value <= 0L) return ""
            val mb = value / (1024.0 * 1024.0)
            return if (mb >= 1.0) {
                "${String.format(Locale.US, "%.1f", mb)} MB"
            } else {
                val kb = (value / 1024.0).coerceAtLeast(1.0)
                "${String.format(Locale.US, "%.0f", kb)} KB"
            }
        }
    }
}
