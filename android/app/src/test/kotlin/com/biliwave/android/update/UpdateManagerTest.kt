package com.biliwave.android.update

import com.biliwave.android.core.UpdateCheckInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class UpdateManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun shouldAutoCheckRespectsEnabledFlagAnd24HourThrottle() {
        val now = 1_750_000_000_000L
        val throttle = UpdateManager.DEFAULT_THROTTLE_MS

        assertFalse(UpdateManager.shouldAutoCheck(autoEnabled = false, lastCheckMs = 0L, nowMs = now))
        assertTrue(UpdateManager.shouldAutoCheck(autoEnabled = true, lastCheckMs = 0L, nowMs = now))
        assertFalse(
            UpdateManager.shouldAutoCheck(
                autoEnabled = true,
                lastCheckMs = now - throttle + 1_000L,
                nowMs = now,
            ),
        )
        assertTrue(
            UpdateManager.shouldAutoCheck(
                autoEnabled = true,
                lastCheckMs = now - throttle,
                nowMs = now,
            ),
        )
        assertTrue(
            UpdateManager.shouldAutoCheck(
                autoEnabled = true,
                lastCheckMs = now - throttle - 60_000L,
                nowMs = now,
            ),
        )
    }

    @Test
    fun shouldPromptUpdateRespectsIgnoredVersionForAutoAndBypassesForManual() {
        val update = UpdateCheckInfo(
            currentVersion = "2.1.0",
            latestVersion = "2.2.0",
            tagName = "v2.2.0",
            hasUpdate = true,
        )
        val noUpdate = update.copy(hasUpdate = false, latestVersion = "2.1.0")

        assertFalse(UpdateManager.shouldPromptUpdate(noUpdate, ignoredVersion = "", isManual = false))
        assertFalse(UpdateManager.shouldPromptUpdate(noUpdate, ignoredVersion = "", isManual = true))

        // Auto check suppresses ignored version (with or without leading v)
        assertFalse(UpdateManager.shouldPromptUpdate(update, ignoredVersion = "2.2.0", isManual = false))
        assertFalse(UpdateManager.shouldPromptUpdate(update, ignoredVersion = "v2.2.0", isManual = false))
        // Newer version than ignored still prompts automatically
        assertTrue(UpdateManager.shouldPromptUpdate(update, ignoredVersion = "2.1.5", isManual = false))
        // Manual check always prompts even if previously ignored
        assertTrue(UpdateManager.shouldPromptUpdate(update, ignoredVersion = "2.2.0", isManual = true))
    }

    @Test
    fun isAllowedDownloadUrlEnforcesHttpsAndOfficialGitHubHosts() {
        assertTrue(
            UpdateManager.isAllowedDownloadUrl(
                "https://github.com/Dongyurocket/BiliWave/releases/download/v2.2.0/BiliWave_2.2.0_android-arm64.apk",
            ),
        )
        assertTrue(
            UpdateManager.isAllowedDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-123/file.apk",
            ),
        )
        assertTrue(
            UpdateManager.isAllowedDownloadUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset-123/file.apk",
            ),
        )

        // Reject HTTP, untrusted hosts, subdomain spoofing, userinfo, and blank URLs
        assertFalse(UpdateManager.isAllowedDownloadUrl("http://github.com/Dongyurocket/BiliWave/releases/latest"))
        assertFalse(UpdateManager.isAllowedDownloadUrl("https://evil.example.com/BiliWave.apk"))
        assertFalse(UpdateManager.isAllowedDownloadUrl("https://github.com.evil.com/BiliWave.apk"))
        assertFalse(UpdateManager.isAllowedDownloadUrl("https://user:pass@github.com/Dongyurocket/BiliWave/file.apk"))
        assertFalse(UpdateManager.isAllowedDownloadUrl(""))
        assertFalse(UpdateManager.isAllowedDownloadUrl(null))
    }

    @Test
    fun verifyFileSha256DetectsMatchAndMismatch() {
        val sampleFile = tempFolder.newFile("sample.apk")
        val payload = "BiliWave-Android-Release-APK-Test-Payload".toByteArray(Charsets.UTF_8)
        sampleFile.writeBytes(payload)

        val expectedHex = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }

        assertTrue(UpdateManager.verifyFileSha256(sampleFile, expectedHex))
        assertTrue(UpdateManager.verifyFileSha256(sampleFile, expectedHex.uppercase()))

        val tamperedHex = "0".repeat(64)
        assertFalse(UpdateManager.verifyFileSha256(sampleFile, tamperedHex))
        assertFalse(UpdateManager.verifyFileSha256(sampleFile, "not-a-sha256"))
        assertFalse(UpdateManager.verifyFileSha256(File(tempFolder.root, "missing.apk"), expectedHex))
    }

    @Test
    fun cleanupStaleApksRemovesApkAndPartFilesOnlyInUpdatesDir() {
        val cacheDir = tempFolder.newFolder("cache")
        val updatesDir = File(cacheDir, UpdateManager.UPDATES_DIR_NAME).apply { mkdirs() }
        val staleApk = File(updatesDir, "BiliWave_2.1.0_android-arm64.apk").apply { writeText("apk") }
        val stalePart = File(updatesDir, "BiliWave_2.2.0_android-arm64.apk.part").apply { writeText("part") }
        val unrelatedInUpdates = File(updatesDir, "readme.txt").apply { writeText("keep") }
        val otherCacheFile = File(cacheDir, "audio_keep.apk").apply { writeText("outside") }

        val deleted = UpdateManager.cleanupStaleApks(cacheDir)

        assertEquals(2, deleted)
        assertFalse(staleApk.exists())
        assertFalse(stalePart.exists())
        assertTrue(unrelatedInUpdates.exists())
        assertTrue(otherCacheFile.exists())
    }

    @Test
    fun sanitizeApkFileNameStripsPathTraversalAndEnsuresApkSuffix() {
        assertEquals(
            "BiliWave_2.2.0_android-arm64.apk",
            UpdateManager.sanitizeApkFileName("../evil/BiliWave_2.2.0_android-arm64.apk", "2.2.0"),
        )
        assertEquals(
            "BiliWave_2.2.0_android-arm64.apk",
            UpdateManager.sanitizeApkFileName(null, "v2.2.0"),
        )
        assertEquals(
            "custom_build.apk",
            UpdateManager.sanitizeApkFileName("custom build", "2.2.0"),
        )
    }
}
