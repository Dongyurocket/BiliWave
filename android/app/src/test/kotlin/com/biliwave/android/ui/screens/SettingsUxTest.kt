package com.biliwave.android.ui.screens

import com.biliwave.android.core.BiliUserInfo
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.ui.theme.AppThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsUxTest {

    @Test
    fun activeCacheLimitOptionsExcludeZeroAndMatchCoreUnlimitedSemantics() {
        assertEquals(
            listOf(300L, 500L, 1024L, MediaCacheManager.UNLIMITED_CACHE_MB),
            MediaCacheManager.CACHE_LIMIT_OPTIONS_MB,
        )
        assertFalse(
            "Active cache limit picker must not include redundant 0 MB option",
            MediaCacheManager.CACHE_LIMIT_OPTIONS_MB.contains(0L),
        )
        assertEquals(
            listOf("300 MB", "500 MB", "1 GB", "不限制"),
            MediaCacheManager.CACHE_LIMIT_OPTIONS_MB.map(MediaCacheManager::formatCacheLimitLabel),
        )
    }

    @Test
    fun formatCacheLimitLabelKeepsZeroFallbackAndFormatsGbAndMb() {
        assertEquals("不缓存", MediaCacheManager.formatCacheLimitLabel(0L))
        assertEquals("不限制", MediaCacheManager.formatCacheLimitLabel(-1L))
        assertEquals("300 MB", MediaCacheManager.formatCacheLimitLabel(300L))
        assertEquals("500 MB", MediaCacheManager.formatCacheLimitLabel(500L))
        assertEquals("1 GB", MediaCacheManager.formatCacheLimitLabel(1024L))
        assertEquals("2 GB", MediaCacheManager.formatCacheLimitLabel(2048L))
    }

    @Test
    fun effectiveActiveCacheLimitNormalizesLegacyZeroToUnlimited() {
        assertEquals(MediaCacheManager.UNLIMITED_CACHE_MB, MediaCacheManager.effectiveActiveCacheLimitMb(0L))
        assertEquals(MediaCacheManager.UNLIMITED_CACHE_MB, MediaCacheManager.effectiveActiveCacheLimitMb(-1L))
        assertEquals(500L, MediaCacheManager.effectiveActiveCacheLimitMb(500L))
        assertEquals(Long.MAX_VALUE, MediaCacheManager.mbToBytes(MediaCacheManager.UNLIMITED_CACHE_MB))
        assertEquals(Long.MAX_VALUE, MediaCacheManager.mbToBytes(0L))
        assertEquals(500L * 1024L * 1024L, MediaCacheManager.mbToBytes(500L))
    }

    @Test
    fun cacheLimitRowIsShownOnlyWhenAutoCacheIsEnabled() {
        assertFalse(shouldShowCacheLimitRow(autoCache = false))
        assertTrue(shouldShowCacheLimitRow(autoCache = true))
    }

    @Test
    fun settingsOrganizedIntoFourMentalGroupsWithCorrectItemPlacement() {
        val groups = SettingsMentalGroup.entries
        assertEquals(4, groups.size)
        assertEquals(
            listOf("账号", "播放与缓存", "外观与交互", "关于与高级"),
            groups.map { it.titleZh },
        )
        assertEquals(
            listOf("播放与缓存", "外观与交互", "关于与高级"),
            SettingsCopy.LEVEL_ONE_SECTION_HEADERS,
        )
        assertTrue(SettingsMentalGroup.PLAYBACK_CACHE.itemKeys.contains("battery_protection"))
        assertTrue(SettingsMentalGroup.APPEARANCE_INTERACTION.itemKeys.contains("list_swipe"))
        assertEquals(
            listOf("backup", "check_update", "about_legal"),
            SettingsMentalGroup.ABOUT_ADVANCED.itemKeys,
        )
    }

    @Test
    fun batteryProtectionStatusMapsEnabledAndDisabledCleanly() {
        val enabled = resolveBatteryProtectionStatus(isIgnoringOptimizations = true)
        assertTrue(enabled.isProtected)
        assertEquals("已开启", enabled.badgeLabel)
        assertTrue(enabled.subtitle.contains("白名单"))

        val disabled = resolveBatteryProtectionStatus(isIgnoringOptimizations = false)
        assertFalse(disabled.isProtected)
        assertEquals("未开启", disabled.badgeLabel)
        assertTrue(disabled.subtitle.contains("防止息屏"))
    }

    @Test
    fun cacheUsageSummaryAndFractionFormatMbGbAndLimits() {
        assertEquals(
            "12 首 · 50.00 MB",
            formatCacheUsageSummary(cachedCount = 12, cachedBytes = 50L * 1024L * 1024L),
        )
        assertEquals(
            "80 首 · 1.50 GB",
            formatCacheUsageSummary(cachedCount = 80, cachedBytes = 1536L * 1024L * 1024L),
        )
        assertEquals(
            0.5f,
            calculateCacheUsageFraction(
                cachedBytes = 250L * 1024L * 1024L,
                effectiveLimitMb = 500L,
            )!!,
            0.001f,
        )
        assertNull(
            calculateCacheUsageFraction(
                cachedBytes = 250L * 1024L * 1024L,
                effectiveLimitMb = MediaCacheManager.UNLIMITED_CACHE_MB,
            ),
        )
    }

    @Test
    fun levelOneAndBackupConfirmationCopyContainsZeroEngineeringJargonOrForbiddenGlossaryTerms() {
        val forbiddenTerms = listOf(
            "Keystore",
            "AES-GCM",
            "Media3",
            "SimpleCache",
            "DASH",
            "LRU",
            "library.json",
            "local_path",
            "SESSDATA",
            "biliJct",
            "bili_jct",
            "DedeUserID",
            "Rust",
            "UniFFI",
            "Compose",
            "Material You",
            "Cookie",
            "JSON",
            "播放列表",
            "语义主题与系统栏图标自适应对比度",
        )

        val userFacingSamples = SettingsCopy.allLevelOneStrings() +
            SettingsCopy.allBackupAndConfirmationStrings() +
            listOf(
                buildAccountDisplayTitle(hasCookie = false, user = null),
                buildAccountDisplayTitle(
                    hasCookie = true,
                    user = BiliUserInfo(uname = "测试听众", vipType = 2, vipLabel = "年度大会员", level = 6),
                ),
                buildAccountDisplaySubtitle(hasCookie = false),
                buildAccountDisplaySubtitle(hasCookie = true),
                formatCacheUsageSummary(cachedCount = 12, cachedBytes = 50L * 1024L * 1024L),
                resolveBatteryProtectionStatus(isIgnoringOptimizations = true).badgeLabel,
                resolveBatteryProtectionStatus(isIgnoringOptimizations = true).subtitle,
                resolveBatteryProtectionStatus(isIgnoringOptimizations = false).badgeLabel,
                resolveBatteryProtectionStatus(isIgnoringOptimizations = false).subtitle,
            ) + MediaCacheManager.CACHE_LIMIT_OPTIONS_MB.map(MediaCacheManager::formatCacheLimitLabel)

        for (text in userFacingSamples) {
            for (term in forbiddenTerms) {
                assertFalse(
                    "Settings copy must not contain '$term', found in: $text",
                    text.contains(term, ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun themeModeOrderMatchesSystemLightDark() {
        assertEquals(
            listOf(AppThemeMode.SYSTEM, AppThemeMode.LIGHT, AppThemeMode.DARK),
            SettingsCopy.THEME_MODE_ORDER,
        )
        assertEquals(
            listOf("跟随系统", "浅色", "深色"),
            SettingsCopy.THEME_MODE_ORDER.map { it.labelZh },
        )
    }

    @Test
    fun accountSummaryFormatsLoggedInAndLoggedOutStatesCleanly() {
        assertEquals("登录 B 站账号", buildAccountDisplayTitle(hasCookie = false, user = null))
        assertEquals("解锁 Hi-Res 音质与个人收藏夹", buildAccountDisplaySubtitle(hasCookie = false))

        val vipUser = BiliUserInfo(uname = "音乐控", vipType = 2, vipLabel = "大会员", level = 5)
        assertEquals("音乐控 · 大会员 · Lv.5", buildAccountDisplayTitle(hasCookie = true, user = vipUser))
        assertEquals("本地安全保存，仅用于音频与收藏夹", buildAccountDisplaySubtitle(hasCookie = true))

        val fallbackVip = BiliUserInfo(uname = "", vipType = 1, vipLabel = "", level = 0)
        assertEquals("B 站账号 · 大会员", buildAccountDisplayTitle(hasCookie = true, user = fallbackVip))
    }

    @Test
    fun aboutSheetCopyPreservesFullMitAttributionAndLegalAssets() {
        assertTrue(SettingsCopy.MAINTAINER_COPY.contains("Dongyurocket"))
        assertEquals("https://github.com/Dongyurocket/BiliWave", SettingsCopy.GITHUB_REPO_URL)
        assertEquals("https://github.com/Dongyurocket/BiliWave/issues", SettingsCopy.GITHUB_ISSUES_URL)
        assertTrue(SettingsCopy.ORIGINAL_AUTHOR_COPY.contains("sunyiming122-ai"))
        assertTrue(SettingsCopy.ORIGINAL_AUTHOR_COPY.contains("极其极其极其Cat"))
        assertEquals("https://space.bilibili.com/512412890", SettingsCopy.ORIGINAL_AUTHOR_BILI_URL)
        assertTrue(SettingsCopy.MIT_COPYRIGHT_COPY.contains("MIT License"))
        assertTrue(SettingsCopy.MIT_COPYRIGHT_COPY.contains("Dongyurocket"))
        assertEquals("LICENSE", SettingsCopy.LICENSE_ASSET_NAME)
        assertEquals("NOTICE", SettingsCopy.NOTICE_ASSET_NAME)
    }
}
