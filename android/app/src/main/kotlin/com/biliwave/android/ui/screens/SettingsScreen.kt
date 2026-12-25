package com.biliwave.android.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.biliwave.android.BuildConfig
import com.biliwave.android.core.AudioQualityPreference
import com.biliwave.android.core.BiliAuthDeepLinkHelper
import com.biliwave.android.core.BiliUserInfo
import com.biliwave.android.core.LibraryImportMode
import com.biliwave.android.core.QrLoginStatus
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.BiliWaveDestructiveButton
import com.biliwave.android.ui.components.BiliWaveDialog
import com.biliwave.android.ui.components.BiliWaveInlineErrorBanner
import com.biliwave.android.ui.components.BiliWaveModalSheet
import com.biliwave.android.ui.components.BiliWavePrimaryButton
import com.biliwave.android.ui.components.BiliWaveSecondaryButton
import com.biliwave.android.ui.components.BiliWaveSegmentedControl
import com.biliwave.android.ui.components.BiliWaveTopBar
import com.biliwave.android.ui.components.QrCodeImage
import com.biliwave.android.ui.components.SoftCardContainer
import com.biliwave.android.ui.components.UserAvatar
import com.biliwave.android.ui.theme.AppThemeMode
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveSpacing
import com.biliwave.android.ui.theme.BiliWaveTextStyles
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.ThemePreferenceState
import com.biliwave.android.ui.theme.rememberBiliWaveHaptics
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * BiliWave 3.0 设置页四大心智分区（账号卡片 + 3 组功能卡片）。
 */
internal enum class SettingsMentalGroup(
    val titleZh: String,
    val itemKeys: List<String>,
) {
    ACCOUNT(
        titleZh = "账号",
        itemKeys = listOf("account"),
    ),
    PLAYBACK_CACHE(
        titleZh = SettingsCopy.SECTION_PLAYBACK_CACHE,
        itemKeys = listOf("hires", "preferred_qn", "auto_cache", "cache_limit", "cache_usage", "battery_protection"),
    ),
    APPEARANCE_INTERACTION(
        titleZh = SettingsCopy.SECTION_APPEARANCE_INTERACTION,
        itemKeys = listOf("theme_mode", "dynamic_color", "list_swipe"),
    ),
    ABOUT_ADVANCED(
        titleZh = SettingsCopy.SECTION_ABOUT_ADVANCED,
        itemKeys = listOf("backup", "check_update", "about_legal"),
    ),
}

@Immutable
internal data class BatteryProtectionStatus(
    val isProtected: Boolean,
    val badgeLabel: String,
    val subtitle: String,
)

private enum class LegalDocumentType(
    val title: String,
    val assetName: String,
) {
    LICENSE(
        title = "开源许可证（MIT License）",
        assetName = SettingsCopy.LICENSE_ASSET_NAME,
    ),
    NOTICE(
        title = "第三方致谢与声明",
        assetName = SettingsCopy.NOTICE_ASSET_NAME,
    ),
}

private sealed interface LegalDocLoadState {
    data object Idle : LegalDocLoadState
    data object Loading : LegalDocLoadState
    data class Ready(val text: String) : LegalDocLoadState
}

internal object SettingsCopy {
    const val PAGE_TITLE = "设置"

    // Account top card (level-1)
    const val ACCOUNT_LOGGED_OUT_TITLE = "登录 B 站账号"
    const val ACCOUNT_LOGGED_OUT_SUBTITLE = "解锁 Hi-Res 音质与个人收藏夹"
    const val ACCOUNT_LOGGED_IN_SUBTITLE = "本地安全保存，仅用于音频与收藏夹"
    const val ACCOUNT_LOGIN_ACTION = "登录"
    const val ACCOUNT_SWITCH_ACTION = "切换账号"
    const val ACCOUNT_LOGOUT_ACTION = "退出登录"

    // Logout confirmation dialog
    const val LOGOUT_CONFIRM_TITLE = "退出 B 站账号？"
    const val LOGOUT_CONFIRM_BODY = "退出后仅清除本机登录凭据，不会删除已保存的曲库与歌单。"

    // Section headers (level-1: 3 grouped cards below account card = 4 mental groups)
    const val SECTION_PLAYBACK_CACHE = "播放与缓存"
    const val SECTION_APPEARANCE_INTERACTION = "外观与交互"
    const val SECTION_ABOUT_ADVANCED = "关于与高级"

    // Group 1: 播放与缓存 (level-1)
    const val HIRES_TITLE = "优先无损音质"
    const val HIRES_SUBTITLE = "自动选择最高可用音质（Hi-Res 需大会员）"
    const val PREFERRED_QN_TITLE = "默认音质档位"
    const val PREFERRED_QN_SUBTITLE = "按网络环境选择高码率或省流音质"
    const val AUTO_CACHE_TITLE = "边播边缓存"
    const val AUTO_CACHE_SUBTITLE = "播放过的歌曲自动存本地，断网可听"
    const val CACHE_LIMIT_TITLE = "缓存上限"
    const val CACHE_LIMIT_SUBTITLE = "超出后自动清理较久未听的歌曲"
    const val CACHE_USAGE_TITLE = "已占用缓存"
    const val CACHE_CLEAR_ACTION = "清理"
    const val BATTERY_PROTECTION_TITLE = "后台播放保护"
    const val BATTERY_STATUS_ENABLED = "已开启"
    const val BATTERY_STATUS_DISABLED = "未开启"
    const val BATTERY_PROTECTION_ENABLED_SUBTITLE = "已加入系统电池白名单，息屏连播更稳定"
    const val BATTERY_PROTECTION_DISABLED_SUBTITLE = "防止息屏被系统清理中断，点按前往开启"

    // Group 2: 外观与交互 (level-1)
    const val THEME_MODE_TITLE = "主题模式"
    const val DYNAMIC_COLOR_TITLE = "壁纸动态取色"
    const val DYNAMIC_COLOR_SUBTITLE = "跟随系统壁纸调整界面强调色"
    const val SWIPE_TITLE = "列表滑动快捷操作"
    const val SWIPE_SUBTITLE = "左右滑动列表项，快捷入库、插队或移出"

    // Group 3: 关于与高级 (level-1)
    const val BACKUP_TITLE = "数据备份与恢复"
    const val BACKUP_SUBTITLE = "脱敏曲库备份文件，与桌面端互通曲库与歌单"
    const val CHECK_UPDATE_TITLE = "检查更新"
    const val CHECK_UPDATE_CHECKING = "检查中…"
    const val ABOUT_LEGAL_TITLE = "开源协议与声明"
    const val ABOUT_LEGAL_SUBTITLE = "关于 BiliWave、版本信息与开源致谢"
    const val UPDATE_BADGE_PREFIX = "新版本 v"

    // Backup & Restore (level-2, zero internal field leaks)
    const val BACKUP_SANITIZED_DESC = "脱敏曲库备份文件（不含登录信息与本机路径），支持与桌面端互通曲库与歌单。"
    const val BACKUP_TEXT_ENTRY_TITLE = "高级：文本备份迁移"
    const val BACKUP_TEXT_ENTRY_DESC = "适合手动复制或粘贴脱敏曲库备份文本（不含登录信息与本机路径）进行跨设备迁移。"
    const val BACKUP_TEXT_SHEET_TITLE = "脱敏曲库备份文本"
    const val BACKUP_COPY_TEXT_ACTION = "复制脱敏备份文本"
    const val BACKUP_IMPORT_TEXT_LABEL = "粘贴脱敏备份文本"
    const val BACKUP_IMPORT_TEXT_ACTION = "校验并导入"
    const val BACKUP_OVERWRITE_TITLE = "确认恢复曲库备份？"
    const val BACKUP_OVERWRITE_LOCAL_NOTE = "本机导入的本地音频路径不会被保留，恢复后如需收听请重新导入手机本地音频。"
    const val BACKUP_OVERWRITE_ACTION = "覆盖恢复"
    const val BACKUP_MERGE_ACTION = "合并导入"
    const val BACKUP_REPLACE_MODE_DESC = "覆盖当前曲库、歌单和设置，无法撤销。"
    const val BACKUP_MERGE_MODE_DESC = "保留现有曲库与歌单，增量合入新曲目和歌单。"

    // Login sheet (level-2)
    const val LOGIN_SHEET_SUBTITLE = "推荐使用哔哩哔哩 App 扫码，或一键唤起客户端授权登录。"
    const val COOKIE_ADVANCED_ENTRY_TITLE = "Cookie 高级登录"

    // About & MIT attribution (level-2 bottom sheet)
    const val ABOUT_SHEET_TITLE = "关于 BiliWave"
    const val GITHUB_REPO_URL = "https://github.com/Dongyurocket/BiliWave"
    const val GITHUB_ISSUES_URL = "https://github.com/Dongyurocket/BiliWave/issues"
    const val ORIGINAL_AUTHOR_BILI_URL = "https://space.bilibili.com/512412890"
    const val MAINTAINER_COPY = "当前维护者（v3.x 跨平台重构）：Dongyurocket。使用中遇到问题或功能建议，欢迎在 GitHub Issues 反馈。"
    const val ORIGINAL_AUTHOR_COPY = "原作者致谢：基于 BiliWave v1.0.0 重构，衷心感谢原作者 sunyiming122-ai（B 站：极其极其极其Cat）。"
    const val MIT_COPYRIGHT_COPY = "开源协议：本项目严格延续 MIT License 开源（Copyright (c) 2026 BiliWave Contributors & Dongyurocket）。"
    const val LICENSE_ASSET_NAME = "LICENSE"
    const val NOTICE_ASSET_NAME = "NOTICE"

    val THEME_MODE_ORDER: List<AppThemeMode> = listOf(
        AppThemeMode.SYSTEM,
        AppThemeMode.LIGHT,
        AppThemeMode.DARK,
    )

    val LEVEL_ONE_SECTION_HEADERS: List<String> = listOf(
        SECTION_PLAYBACK_CACHE,
        SECTION_APPEARANCE_INTERACTION,
        SECTION_ABOUT_ADVANCED,
    )

    fun allLevelOneStrings(): List<String> = listOf(
        PAGE_TITLE,
        ACCOUNT_LOGGED_OUT_TITLE,
        ACCOUNT_LOGGED_OUT_SUBTITLE,
        ACCOUNT_LOGGED_IN_SUBTITLE,
        ACCOUNT_LOGIN_ACTION,
        ACCOUNT_SWITCH_ACTION,
        ACCOUNT_LOGOUT_ACTION,
        SECTION_PLAYBACK_CACHE,
        SECTION_APPEARANCE_INTERACTION,
        SECTION_ABOUT_ADVANCED,
        HIRES_TITLE,
        HIRES_SUBTITLE,
        PREFERRED_QN_TITLE,
        PREFERRED_QN_SUBTITLE,
        AUTO_CACHE_TITLE,
        AUTO_CACHE_SUBTITLE,
        CACHE_LIMIT_TITLE,
        CACHE_LIMIT_SUBTITLE,
        CACHE_USAGE_TITLE,
        CACHE_CLEAR_ACTION,
        BATTERY_PROTECTION_TITLE,
        BATTERY_STATUS_ENABLED,
        BATTERY_STATUS_DISABLED,
        BATTERY_PROTECTION_ENABLED_SUBTITLE,
        BATTERY_PROTECTION_DISABLED_SUBTITLE,
        THEME_MODE_TITLE,
        DYNAMIC_COLOR_TITLE,
        DYNAMIC_COLOR_SUBTITLE,
        SWIPE_TITLE,
        SWIPE_SUBTITLE,
        BACKUP_TITLE,
        BACKUP_SUBTITLE,
        CHECK_UPDATE_TITLE,
        CHECK_UPDATE_CHECKING,
        ABOUT_LEGAL_TITLE,
        ABOUT_LEGAL_SUBTITLE,
        UPDATE_BADGE_PREFIX,
    ) + THEME_MODE_ORDER.map { it.labelZh } +
        AudioQualityPreference.entries.flatMap { listOf(it.labelZh, it.descriptionZh) }

    fun allBackupAndConfirmationStrings(): List<String> = listOf(
        LOGOUT_CONFIRM_TITLE,
        LOGOUT_CONFIRM_BODY,
        BACKUP_SANITIZED_DESC,
        BACKUP_TEXT_ENTRY_TITLE,
        BACKUP_TEXT_ENTRY_DESC,
        BACKUP_TEXT_SHEET_TITLE,
        BACKUP_COPY_TEXT_ACTION,
        BACKUP_IMPORT_TEXT_LABEL,
        BACKUP_IMPORT_TEXT_ACTION,
        BACKUP_OVERWRITE_TITLE,
        BACKUP_OVERWRITE_LOCAL_NOTE,
        BACKUP_OVERWRITE_ACTION,
        BACKUP_MERGE_ACTION,
        BACKUP_REPLACE_MODE_DESC,
        BACKUP_MERGE_MODE_DESC,
    )
}

internal fun shouldShowCacheLimitRow(autoCache: Boolean): Boolean = autoCache

internal fun resolveBatteryProtectionStatus(isIgnoringOptimizations: Boolean): BatteryProtectionStatus =
    if (isIgnoringOptimizations) {
        BatteryProtectionStatus(
            isProtected = true,
            badgeLabel = SettingsCopy.BATTERY_STATUS_ENABLED,
            subtitle = SettingsCopy.BATTERY_PROTECTION_ENABLED_SUBTITLE,
        )
    } else {
        BatteryProtectionStatus(
            isProtected = false,
            badgeLabel = SettingsCopy.BATTERY_STATUS_DISABLED,
            subtitle = SettingsCopy.BATTERY_PROTECTION_DISABLED_SUBTITLE,
        )
    }

internal fun buildAccountDisplayTitle(hasCookie: Boolean, user: BiliUserInfo?): String {
    if (!hasCookie) return SettingsCopy.ACCOUNT_LOGGED_OUT_TITLE
    val baseName = user?.uname?.ifBlank { "B 站账号" } ?: "B 站账号"
    val badgeSuffix = buildString {
        if (user != null) {
            if (user.vipLabel.isNotBlank()) {
                append(" · ")
                append(user.vipLabel)
            } else if (user.vipType > 0) {
                append(" · 大会员")
            }
            if (user.level > 0) {
                append(" · Lv.")
                append(user.level)
            }
        }
    }
    return "$baseName$badgeSuffix"
}

internal fun buildAccountDisplaySubtitle(hasCookie: Boolean): String =
    if (hasCookie) SettingsCopy.ACCOUNT_LOGGED_IN_SUBTITLE else SettingsCopy.ACCOUNT_LOGGED_OUT_SUBTITLE

internal fun formatCacheUsageSummary(cachedCount: Int, cachedBytes: Long): String {
    val safeBytes = cachedBytes.coerceAtLeast(0L)
    val sizeMb = safeBytes / (1024.0 * 1024.0)
    val formattedSize = if (sizeMb >= 1024.0) {
        "${String.format(Locale.US, "%.2f", sizeMb / 1024.0)} GB"
    } else {
        "${String.format(Locale.US, "%.2f", sizeMb)} MB"
    }
    return "$cachedCount 首 · $formattedSize"
}

internal fun calculateCacheUsageFraction(cachedBytes: Long, effectiveLimitMb: Long): Float? {
    if (effectiveLimitMb <= 0L) return null
    val limitBytes = MediaCacheManager.mbToBytes(effectiveLimitMb)
    if (limitBytes <= 0L || limitBytes == Long.MAX_VALUE) return null
    return (cachedBytes.coerceAtLeast(0L).toDouble() / limitBytes.toDouble())
        .toFloat()
        .coerceIn(0f, 1f)
}

private fun queryIgnoringBatteryOptimizations(context: Context): Boolean =
    runCatching {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)

/**
 * Immutable callback container for [SettingsScreen] (`BW-050`), cutting 28+ loose lambdas down
 * to 4 parameters and eliminating the 5.3 MB JIT allocation spike.
 */
@Immutable
data class SettingsScreenActions(
    val onSelectThemeMode: (AppThemeMode) -> Unit,
    val onToggleDynamicColor: (Boolean) -> Unit,
    val onToggleListSwipe: (Boolean) -> Unit,
    val onStartQrLogin: () -> Unit,
    val onPollQrLogin: () -> Unit,
    val onRetryQrLogin: () -> Unit,
    val onCloseQrDialog: () -> Unit,
    val onOpenQrAuthInBilibiliApp: (() -> Unit)? = null,
    val onSaveQrToGallery: () -> Unit = {},
    val onOpenCookieDialog: (Boolean) -> Unit,
    val onSubmitCookieLogin: (sessdata: String, biliJct: String, dedeUserId: String) -> Unit,
    val onClearCookieLoginError: () -> Unit = {},
    val onLogout: () -> Unit,
    val onToggleHiRes: (Boolean) -> Unit,
    val onSelectPreferredQn: (Int) -> Unit = {},
    val onToggleAutoCache: (Boolean) -> Unit,
    val onSelectMaxCacheMB: (Long) -> Unit,
    val onClearCache: () -> Unit,
    val onOpenExportImport: () -> Unit,
    val onCloseExportImport: () -> Unit,
    val onImportSanitizedJson: (String) -> Unit,
    val onClearBackupImportError: () -> Unit = {},
    val onConfirmBackup: () -> Unit,
    val onConfirmBackupWithMode: (LibraryImportMode) -> Unit = { onConfirmBackup() },
    val onCancelBackup: () -> Unit,
    val onExportLibraryToUri: (Uri) -> Unit,
    val onImportLibraryFromUri: (Uri) -> Unit,
    val onShowMessage: (String) -> Unit,
    val onCheckUpdates: () -> Unit = {},
    val onToggleAutoCheckUpdate: (Boolean) -> Unit = {},
    val onOpenUpdateDialog: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: BiliWaveUiState,
    themePreference: ThemePreferenceState,
    actions: SettingsScreenActions,
    listState: LazyListState = rememberLazyListState(),
) {
    SettingsScreenContent(
        state = state,
        themePreference = themePreference,
        actions = actions,
        listState = listState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: BiliWaveUiState,
    themePreference: ThemePreferenceState,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onToggleListSwipe: (Boolean) -> Unit,
    onStartQrLogin: () -> Unit,
    onPollQrLogin: () -> Unit,
    onRetryQrLogin: () -> Unit,
    onCloseQrDialog: () -> Unit,
    onOpenQrAuthInBilibiliApp: (() -> Unit)? = null,
    onSaveQrToGallery: () -> Unit = {},
    onOpenCookieDialog: (Boolean) -> Unit,
    onSubmitCookieLogin: (sessdata: String, biliJct: String, dedeUserId: String) -> Unit,
    onLogout: () -> Unit,
    onToggleHiRes: (Boolean) -> Unit,
    onToggleAutoCache: (Boolean) -> Unit,
    onSelectMaxCacheMB: (Long) -> Unit,
    onClearCache: () -> Unit,
    onOpenExportImport: () -> Unit,
    onCloseExportImport: () -> Unit,
    onImportSanitizedJson: (String) -> Unit,
    onConfirmBackup: () -> Unit,
    onCancelBackup: () -> Unit,
    onExportLibraryToUri: (Uri) -> Unit,
    onImportLibraryFromUri: (Uri) -> Unit,
    onShowMessage: (String) -> Unit,
    onCheckUpdates: () -> Unit = {},
    onToggleAutoCheckUpdate: (Boolean) -> Unit = {},
    onOpenUpdateDialog: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
) {
    val actions = SettingsScreenActions(
        onSelectThemeMode = onSelectThemeMode,
        onToggleDynamicColor = onToggleDynamicColor,
        onToggleListSwipe = onToggleListSwipe,
        onStartQrLogin = onStartQrLogin,
        onPollQrLogin = onPollQrLogin,
        onRetryQrLogin = onRetryQrLogin,
        onCloseQrDialog = onCloseQrDialog,
        onOpenQrAuthInBilibiliApp = onOpenQrAuthInBilibiliApp,
        onSaveQrToGallery = onSaveQrToGallery,
        onOpenCookieDialog = onOpenCookieDialog,
        onSubmitCookieLogin = onSubmitCookieLogin,
        onLogout = onLogout,
        onToggleHiRes = onToggleHiRes,
        onToggleAutoCache = onToggleAutoCache,
        onSelectMaxCacheMB = onSelectMaxCacheMB,
        onClearCache = onClearCache,
        onOpenExportImport = onOpenExportImport,
        onCloseExportImport = onCloseExportImport,
        onImportSanitizedJson = onImportSanitizedJson,
        onConfirmBackup = onConfirmBackup,
        onCancelBackup = onCancelBackup,
        onExportLibraryToUri = onExportLibraryToUri,
        onImportLibraryFromUri = onImportLibraryFromUri,
        onShowMessage = onShowMessage,
        onCheckUpdates = onCheckUpdates,
        onToggleAutoCheckUpdate = onToggleAutoCheckUpdate,
        onOpenUpdateDialog = onOpenUpdateDialog,
    )
    SettingsScreenContent(
        state = state,
        themePreference = themePreference,
        actions = actions,
        listState = listState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreenContent(
    state: BiliWaveUiState,
    themePreference: ThemePreferenceState,
    actions: SettingsScreenActions,
    listState: LazyListState,
) {
    val onSelectThemeMode = actions.onSelectThemeMode
    val onToggleDynamicColor = actions.onToggleDynamicColor
    val onToggleListSwipe = actions.onToggleListSwipe
    val onStartQrLogin = actions.onStartQrLogin
    val onPollQrLogin = actions.onPollQrLogin
    val onRetryQrLogin = actions.onRetryQrLogin
    val onCloseQrDialog = actions.onCloseQrDialog
    val onOpenQrAuthInBilibiliApp = actions.onOpenQrAuthInBilibiliApp
    val onSaveQrToGallery = actions.onSaveQrToGallery
    val onOpenCookieDialog = actions.onOpenCookieDialog
    val onSubmitCookieLogin = actions.onSubmitCookieLogin
    val onClearCookieLoginError = actions.onClearCookieLoginError
    val onLogout = actions.onLogout
    val onToggleHiRes = actions.onToggleHiRes
    val onSelectPreferredQn = actions.onSelectPreferredQn
    val onToggleAutoCache = actions.onToggleAutoCache
    val onSelectMaxCacheMB = actions.onSelectMaxCacheMB
    val onClearCache = actions.onClearCache
    val onOpenExportImport = actions.onOpenExportImport
    val onCloseExportImport = actions.onCloseExportImport
    val onImportSanitizedJson = actions.onImportSanitizedJson
    val onClearBackupImportError = actions.onClearBackupImportError
    val onConfirmBackupWithMode = actions.onConfirmBackupWithMode
    val onCancelBackup = actions.onCancelBackup
    val onExportLibraryToUri = actions.onExportLibraryToUri
    val onImportLibraryFromUri = actions.onImportLibraryFromUri
    val onShowMessage = actions.onShowMessage
    val onCheckUpdates = actions.onCheckUpdates
    val onToggleAutoCheckUpdate = actions.onToggleAutoCheckUpdate
    val onOpenUpdateDialog = actions.onOpenUpdateDialog
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = BiliWaveTheme.colors
    val haptics = rememberBiliWaveHaptics()

    var showPreferredQnSheet by rememberSaveable { mutableStateOf(false) }
    var showCacheLimitSheet by rememberSaveable { mutableStateOf(false) }
    var showBackupSheet by rememberSaveable { mutableStateOf(false) }
    var showAboutSheet by rememberSaveable { mutableStateOf(false) }
    var activeLegalDocName by rememberSaveable { mutableStateOf<String?>(null) }
    var showClearCacheDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutConfirmDialog by rememberSaveable { mutableStateOf(false) }

    var isIgnoringBatteryOpt by remember(context) {
        mutableStateOf(queryIgnoringBatteryOptimizations(context))
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isIgnoringBatteryOpt = queryIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val batteryStatus = remember(isIgnoringBatteryOpt) {
        resolveBatteryProtectionStatus(isIgnoringBatteryOpt)
    }

    val hasCache = state.cacheStats.cachedCount > 0 || state.cacheStats.cachedBytes > 0
    val effectiveCacheLimitMb = MediaCacheManager.effectiveActiveCacheLimitMb(state.settings.maxCacheMB)
    val cacheUsageFraction = remember(state.cacheStats.cachedBytes, effectiveCacheLimitMb) {
        calculateCacheUsageFraction(state.cacheStats.cachedBytes, effectiveCacheLimitMb)
    }

    LaunchedEffect(state.showUpdateDialog) {
        if (state.showUpdateDialog) showAboutSheet = false
    }

    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onSaveQrToGallery() else onShowMessage("需要存储权限才能保存到相册")
    }

    // SAF document launchers for sanitized library backup export/import
    val exportLibraryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) onExportLibraryToUri(uri)
    }

    val importLibraryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportLibraryFromUri(uri)
    }

    fun openExternalUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            onShowMessage("无法打开链接，请检查浏览器应用")
        }
    }

    fun openBatteryOptimizationSettings() {
        val opened = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                },
            )
            true
        }.getOrElse {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    },
                )
                true
            }.getOrDefault(false)
        }
        if (!opened) {
            onShowMessage("无法打开系统电池优化设置，请在系统设置中将 BiliWave 设为无限制")
        }
    }

    fun openUnifiedLoginSheet() {
        if (!state.isCreatingQr) {
            onStartQrLogin()
        }
    }

    val dismissUnifiedLoginSheet: () -> Unit = {
        onCloseQrDialog()
        if (state.showCookieDialog) onOpenCookieDialog(false)
    }

    // Asynchronous IO asset loading for LICENSE / NOTICE (zero main-thread disk IO)
    val activeLegalDoc = remember(activeLegalDocName) {
        LegalDocumentType.entries.firstOrNull { it.name == activeLegalDocName }
    }
    val legalDocState by produceState<LegalDocLoadState>(
        initialValue = LegalDocLoadState.Idle,
        key1 = activeLegalDoc,
    ) {
        val doc = activeLegalDoc
        if (doc == null) {
            value = LegalDocLoadState.Idle
            return@produceState
        }
        value = LegalDocLoadState.Loading
        val loadedText = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(doc.assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrElse {
                "未能读取内置 ${doc.assetName} 文件（${it.message ?: "未知错误"}）"
            }
        }
        value = LegalDocLoadState.Ready(loadedText)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
    ) {
        // Top Bar
        item(key = "settings_header", contentType = "header") {
            BiliWaveTopBar(title = SettingsCopy.PAGE_TITLE)
        }

        // Mental Group 0: High-craft Top Account Card (L1 surfaceBase, consistent with group cards)
        item(key = "settings_account", contentType = "account_card") {
            Spacer(modifier = Modifier.height(12.dp))
            val user = state.settings.user
            val loggedIn = state.settings.hasCookie
            val displayTitle = buildAccountDisplayTitle(loggedIn, user)
            val displaySubtitle = buildAccountDisplaySubtitle(loggedIn)

            SoftCardContainer(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = BiliWaveRadius.Md,
                onClick = if (!loggedIn) {
                    { openUnifiedLoginSheet() }
                } else {
                    null
                },
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 72.dp)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UserAvatar(
                            faceUrl = if (loggedIn) user?.face else null,
                            displayName = user?.uname?.ifBlank { "B" } ?: "B",
                            sizeDp = 48,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = displayTitle,
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (loggedIn) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(palette.accentSuccess),
                                    )
                                }
                                Text(
                                    text = displaySubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (!loggedIn) {
                            Spacer(modifier = Modifier.width(10.dp))
                            BiliWavePrimaryButton(
                                text = SettingsCopy.ACCOUNT_LOGIN_ACTION,
                                onClick = { openUnifiedLoginSheet() },
                                enabled = !state.isCreatingQr,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }

                    if (loggedIn) {
                        SettingsRowDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BiliWaveSecondaryButton(
                                text = SettingsCopy.ACCOUNT_SWITCH_ACTION,
                                onClick = { openUnifiedLoginSheet() },
                                enabled = !state.isCreatingQr,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            )
                            BiliWaveDestructiveButton(
                                text = SettingsCopy.ACCOUNT_LOGOUT_ACTION,
                                filled = false,
                                onClick = { showLogoutConfirmDialog = true },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        // Mental Group 1: 播放与缓存
        item(key = "settings_section_playback_cache", contentType = "section_header") {
            SettingsSectionHeader(title = SettingsCopy.SECTION_PLAYBACK_CACHE)
        }
        item(key = "settings_group_playback_cache", contentType = "settings_group_card") {
            SettingsGroupCard {
                SettingSwitchRow(
                    title = SettingsCopy.HIRES_TITLE,
                    subtitle = SettingsCopy.HIRES_SUBTITLE,
                    checked = state.settings.enableHiRes,
                    onCheckedChange = { checked ->
                        haptics.toggle(checked)
                        onToggleHiRes(checked)
                    },
                )
                SettingsRowDivider()
                SettingNavigationRow(
                    title = SettingsCopy.PREFERRED_QN_TITLE,
                    subtitle = SettingsCopy.PREFERRED_QN_SUBTITLE,
                    trailingText = AudioQualityPreference.fromQn(state.settings.preferredQn).labelZh,
                    onClick = { showPreferredQnSheet = true },
                )
                SettingsRowDivider()
                SettingSwitchRow(
                    title = SettingsCopy.AUTO_CACHE_TITLE,
                    subtitle = SettingsCopy.AUTO_CACHE_SUBTITLE,
                    checked = state.settings.autoCache,
                    onCheckedChange = { checked ->
                        haptics.toggle(checked)
                        onToggleAutoCache(checked)
                    },
                )
                if (shouldShowCacheLimitRow(state.settings.autoCache)) {
                    SettingsRowDivider()
                    SettingNavigationRow(
                        title = SettingsCopy.CACHE_LIMIT_TITLE,
                        subtitle = SettingsCopy.CACHE_LIMIT_SUBTITLE,
                        trailingText = MediaCacheManager.formatCacheLimitLabel(effectiveCacheLimitMb),
                        onClick = { showCacheLimitSheet = true },
                    )
                }
                SettingsRowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = SettingsCopy.CACHE_USAGE_TITLE,
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = formatCacheUsageSummary(
                                cachedCount = state.cacheStats.cachedCount,
                                cachedBytes = state.cacheStats.cachedBytes,
                            ),
                            style = BiliWaveTextStyles.numericLabel,
                            color = palette.textSecondary,
                        )
                        if (cacheUsageFraction != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                    .background(palette.surfaceRecessed),
                            ) {
                                if (cacheUsageFraction > 0f) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(cacheUsageFraction.coerceAtLeast(0.03f))
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                            .background(palette.brandPrimary),
                                    )
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                            .clip(RoundedCornerShape(BiliWaveRadius.Full))
                            .clickable(enabled = hasCache) {
                                haptics.crispClick()
                                showClearCacheDialog = true
                            }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(RoundedCornerShape(BiliWaveRadius.Full))
                                .background(
                                    if (hasCache) palette.accentError.copy(alpha = 0.10f)
                                    else palette.surfaceRecessed,
                                )
                                .border(
                                    width = 0.75.dp,
                                    color = if (hasCache) palette.accentError.copy(alpha = 0.28f) else palette.borderHairline,
                                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                                )
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = SettingsCopy.CACHE_CLEAR_ACTION,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (hasCache) palette.accentError else palette.textMuted,
                            )
                        }
                    }
                }
                SettingsRowDivider()
                SettingNavigationRow(
                    title = SettingsCopy.BATTERY_PROTECTION_TITLE,
                    subtitle = batteryStatus.subtitle,
                    trailingBadgeText = batteryStatus.badgeLabel,
                    trailingBadgeContainerColor = if (batteryStatus.isProtected) {
                        palette.successSoftContainer
                    } else {
                        palette.brandSoftContainer
                    },
                    trailingBadgeContentColor = if (batteryStatus.isProtected) {
                        palette.onSuccessSoft
                    } else {
                        palette.onBrandSoft
                    },
                    onClick = ::openBatteryOptimizationSettings,
                )
            }
        }

        // Mental Group 2: 外观与交互
        item(key = "settings_section_appearance", contentType = "section_header") {
            SettingsSectionHeader(title = SettingsCopy.SECTION_APPEARANCE_INTERACTION)
        }
        item(key = "settings_group_appearance", contentType = "settings_group_card") {
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = SettingsCopy.THEME_MODE_TITLE,
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.textPrimary,
                    )
                    val modes = SettingsCopy.THEME_MODE_ORDER
                    val selectedIdx = modes.indexOf(themePreference.mode).coerceAtLeast(0)
                    BiliWaveSegmentedControl(
                        options = modes.map { it.labelZh },
                        selectedIndex = selectedIdx,
                        onSelect = { idx -> onSelectThemeMode(modes[idx]) },
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingsRowDivider()
                    SettingSwitchRow(
                        title = SettingsCopy.DYNAMIC_COLOR_TITLE,
                        subtitle = SettingsCopy.DYNAMIC_COLOR_SUBTITLE,
                        checked = themePreference.dynamicColor,
                        onCheckedChange = { checked ->
                            haptics.toggle(checked)
                            onToggleDynamicColor(checked)
                        },
                    )
                }
                SettingsRowDivider()
                SettingSwitchRow(
                    title = SettingsCopy.SWIPE_TITLE,
                    subtitle = SettingsCopy.SWIPE_SUBTITLE,
                    checked = themePreference.listSwipeGesturesEnabled,
                    onCheckedChange = { checked ->
                        haptics.toggle(checked)
                        onToggleListSwipe(checked)
                    },
                )
            }
        }

        // Mental Group 3: 关于与高级 (Single refined L1 card)
        item(key = "settings_section_about_advanced", contentType = "section_header") {
            SettingsSectionHeader(title = SettingsCopy.SECTION_ABOUT_ADVANCED)
        }
        item(key = "settings_group_about_advanced", contentType = "settings_group_card") {
            val pendingUpdate = state.availableUpdate
            SettingsGroupCard {
                SettingNavigationRow(
                    title = SettingsCopy.BACKUP_TITLE,
                    subtitle = SettingsCopy.BACKUP_SUBTITLE,
                    onClick = { showBackupSheet = true },
                )
                SettingsRowDivider()
                // BW-107: show version badge once cleanly on the trailing side (remove duplicate v3.2.1).
                SettingNavigationRow(
                    title = SettingsCopy.CHECK_UPDATE_TITLE,
                    subtitle = if (state.isCheckingUpdate) {
                        SettingsCopy.CHECK_UPDATE_CHECKING
                    } else {
                        "点击检查最新版本与更新说明"
                    },
                    trailingText = if (pendingUpdate == null && !state.isCheckingUpdate) {
                        "v${BuildConfig.VERSION_NAME}"
                    } else {
                        null
                    },
                    trailingBadgeText = pendingUpdate?.let {
                        "${SettingsCopy.UPDATE_BADGE_PREFIX}${it.latestVersion.removePrefix("v")}"
                    },
                    trailingLoading = state.isCheckingUpdate,
                    onClick = {
                        if (pendingUpdate != null) {
                            onOpenUpdateDialog()
                        } else if (!state.isCheckingUpdate) {
                            onCheckUpdates()
                        }
                    },
                )
                SettingsRowDivider()
                SettingNavigationRow(
                    title = SettingsCopy.ABOUT_LEGAL_TITLE,
                    subtitle = SettingsCopy.ABOUT_LEGAL_SUBTITLE,
                    onClick = { showAboutSheet = true },
                )
            }
        }
    }

    // 1-step Unified Login ModalBottomSheet:
    // QR scan + Bilibili App deep-link + Save-QR-to-Gallery + collapsed inline Cookie advanced login
    val showUnifiedLoginSheet =
        state.isCreatingQr || (state.showQrDialog && state.qrLoginState != null) || state.showCookieDialog
    if (showUnifiedLoginSheet) {
        val loginSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val qr = state.qrLoginState
        // BUG-01: keep sensitive credentials in memory only, never SavedInstanceState Bundle.
        var showCookieAdvanced by remember(state.showCookieDialog) { mutableStateOf(state.showCookieDialog) }
        var cookieOrSessdata by remember { mutableStateOf("") }
        var showCookieText by remember { mutableStateOf(false) }
        var showSeparateFields by remember { mutableStateOf(false) }
        var biliJct by remember { mutableStateOf("") }
        var dedeUserId by remember { mutableStateOf("") }
        var localLoginNotice by remember { mutableStateOf<String?>(null) }

        BiliWaveModalSheet(
            onDismissRequest = dismissUnifiedLoginSheet,
            sheetState = loginSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (state.settings.hasCookie) {
                        "切换 B 站账号"
                    } else {
                        SettingsCopy.ACCOUNT_LOGGED_OUT_TITLE
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = SettingsCopy.LOGIN_SHEET_SUBTITLE,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )

                // QR code area (directly available in 1 step)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when {
                        state.isCreatingQr -> {
                            Spacer(modifier = Modifier.height(10.dp))
                            CircularProgressIndicator(
                                color = palette.brandPrimary,
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                            )
                            Text(
                                text = "正在生成 B 站登录二维码…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                        }

                        qr != null -> {
                            if (qr.qrUrl.isNotBlank()) {
                                QrCodeImage(content = qr.qrUrl, size = 200.dp)
                                BiliWavePrimaryButton(
                                    text = "打开哔哩哔哩授权",
                                    onClick = {
                                        localLoginNotice = null
                                        if (onOpenQrAuthInBilibiliApp != null) {
                                            onOpenQrAuthInBilibiliApp()
                                        } else {
                                            BiliAuthDeepLinkHelper.openAuthUrl(context, qr.qrUrl)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    BiliWaveSecondaryButton(
                                        text = "保存到相册",
                                        onClick = {
                                            localLoginNotice = null
                                            val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
                                            if (Build.VERSION.SDK_INT <= 28 &&
                                                context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
                                            ) {
                                                storagePermission.launch(permission)
                                            } else {
                                                onSaveQrToGallery()
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    )
                                    BiliWaveSecondaryButton(
                                        text = "复制授权链接",
                                        onClick = {
                                            runCatching {
                                                val clipboard =
                                                    context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                clipboard.setPrimaryClip(
                                                    ClipData.newPlainText("BiliWave Auth", qr.qrUrl),
                                                )
                                                localLoginNotice = "已复制授权链接"
                                                onShowMessage("已复制授权链接")
                                            }.onFailure {
                                                localLoginNotice = "复制链接失败"
                                                onShowMessage("复制链接失败")
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    )
                                }
                            }

                            // Flow-local QR status pill (never reads global toastNotice)
                            val (statusBg, statusFg) = when (qr.status) {
                                QrLoginStatus.CONFIRMED -> palette.successSoftContainer to palette.onSuccessSoft
                                QrLoginStatus.EXPIRED, QrLoginStatus.ERROR ->
                                    palette.surfaceRecessed to palette.accentError
                                else -> palette.infoSoftContainer to palette.onInfoSoft
                            }
                            Surface(
                                shape = RoundedCornerShape(BiliWaveRadius.Full),
                                color = statusBg,
                            ) {
                                Text(
                                    text = "状态：${qr.status.labelZh}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusFg,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }

                            if (qr.message.isNotBlank()) {
                                Text(
                                    text = qr.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            if (qr.isPollingActive) {
                                Text(
                                    text = "正在自动检测扫码状态…",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.textMuted,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            if (localLoginNotice != null) {
                                Text(
                                    text = localLoginNotice.orEmpty(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.textSecondary,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            when {
                                qr.status == QrLoginStatus.CONFIRMED -> {
                                    BiliWavePrimaryButton(
                                        text = "完成",
                                        onClick = dismissUnifiedLoginSheet,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                qr.isRetryableFailure -> {
                                    BiliWavePrimaryButton(
                                        text = "重新生成二维码",
                                        onClick = onRetryQrLogin,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                else -> {
                                    BiliWaveSecondaryButton(
                                        text = "刷新扫码状态",
                                        onClick = onPollQrLogin,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }

                        else -> {
                            BiliWaveSecondaryButton(
                                text = "生成扫码登录二维码",
                                onClick = onStartQrLogin,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                // Collapsed inline Cookie advanced login (zero nested AlertDialog)
                HorizontalDivider(color = palette.borderSubtle)
                ExpandableSheetRow(
                    title = SettingsCopy.COOKIE_ADVANCED_ENTRY_TITLE,
                    expanded = showCookieAdvanced,
                    onToggle = { showCookieAdvanced = !showCookieAdvanced },
                )
                AnimatedVisibility(visible = showCookieAdvanced) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "直接粘贴完整 Cookie（含 SESSDATA、bili_jct、DedeUserID）或单个 SESSDATA 凭据，系统将自动解析并本地加密保存。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        OutlinedTextField(
                            value = cookieOrSessdata,
                            onValueChange = {
                                cookieOrSessdata = it
                                onClearCookieLoginError()
                            },
                            label = { Text("Cookie 或 SESSDATA（必填）") },
                            placeholder = { Text("SESSDATA=...; bili_jct=...; DedeUserID=...") },
                            visualTransformation = if (showCookieText) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { showCookieText = !showCookieText },
                                    modifier = Modifier.size(BiliWaveSpacing.MinTouchTarget),
                                ) {
                                    Icon(
                                        imageVector = if (showCookieText) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = if (showCookieText) "隐藏内容" else "显示内容",
                                    )
                                }
                            },
                            singleLine = false,
                            maxLines = 4,
                            shape = RoundedCornerShape(BiliWaveRadius.Sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ExpandableSheetRow(
                            title = "分别填写 bili_jct / DedeUserID（可选）",
                            expanded = showSeparateFields,
                            onToggle = { showSeparateFields = !showSeparateFields },
                        )
                        AnimatedVisibility(visible = showSeparateFields) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = biliJct,
                                    onValueChange = { biliJct = it },
                                    label = { Text("bili_jct（可选）") },
                                    visualTransformation = if (showCookieText) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    singleLine = true,
                                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = dedeUserId,
                                    onValueChange = { dedeUserId = it },
                                    label = { Text("DedeUserID（可选）") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        BiliWaveInlineErrorBanner(message = state.cookieLoginError)
                        BiliWavePrimaryButton(
                            text = if (state.isSubmittingCookie) "校验中…" else "校验并加密保存",
                            enabled = cookieOrSessdata.isNotBlank() && !state.isSubmittingCookie,
                            onClick = {
                                // Keep unified sheet open while validating Cookie and stop QR polling
                                // so QR poll and Cookie auth never race.
                                onOpenCookieDialog(true)
                                onCloseQrDialog()
                                onSubmitCookieLogin(cookieOrSessdata, biliJct, dedeUserId)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    // Logout confirmation dialog (BiliWaveDialog + BiliWaveDestructiveButton WCAG 4.83:1)
    if (showLogoutConfirmDialog) {
        BiliWaveDialog(
            onDismissRequest = { showLogoutConfirmDialog = false },
            title = { Text(SettingsCopy.LOGOUT_CONFIRM_TITLE) },
            text = { Text(SettingsCopy.LOGOUT_CONFIRM_BODY) },
            confirmButton = {
                BiliWaveDestructiveButton(
                    text = SettingsCopy.ACCOUNT_LOGOUT_ACTION,
                    filled = true,
                    onClick = {
                        haptics.heavyConfirm()
                        showLogoutConfirmDialog = false
                        onLogout()
                    },
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { showLogoutConfirmDialog = false },
                    modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                ) {
                    Text("取消")
                }
            },
        )
    }

    // Preferred audio quality tier selector ModalBottomSheet (`BW-056`)
    if (showPreferredQnSheet) {
        val qnSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val currentPref = AudioQualityPreference.fromQn(state.settings.preferredQn)
        BiliWaveModalSheet(
            onDismissRequest = { showPreferredQnSheet = false },
            sheetState = qnSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = BiliWaveSpacing.SheetHorizontal, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = SettingsCopy.PREFERRED_QN_TITLE,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = SettingsCopy.PREFERRED_QN_SUBTITLE,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                AudioQualityPreference.entries.forEachIndexed { index, option ->
                    val selected = currentPref == option
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = BiliWaveSpacing.SheetHorizontal),
                            color = palette.borderSubtle,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(role = Role.RadioButton) {
                                haptics.microTick()
                                showPreferredQnSheet = false
                                onSelectPreferredQn(option.qn)
                            }
                            .padding(horizontal = BiliWaveSpacing.SheetHorizontal, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = option.labelZh,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (selected) palette.brandPrimary else palette.textPrimary,
                            )
                            Text(
                                text = option.descriptionZh,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "已选中",
                                tint = palette.brandPrimary,
                            )
                        }
                    }
                }
            }
        }
    }

    // Cache Limit selector ModalBottomSheet
    if (showCacheLimitSheet) {
        val cacheSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        BiliWaveModalSheet(
            onDismissRequest = { showCacheLimitSheet = false },
            sheetState = cacheSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = BiliWaveSpacing.SheetHorizontal, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = SettingsCopy.CACHE_LIMIT_TITLE,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "达到上限后会自动清理较久未播放的缓存文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                MediaCacheManager.CACHE_LIMIT_OPTIONS_MB.forEachIndexed { index, limitMb ->
                    val selected = effectiveCacheLimitMb == limitMb
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = BiliWaveSpacing.SheetHorizontal),
                            color = palette.borderSubtle,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(role = Role.RadioButton) {
                                haptics.microTick()
                                showCacheLimitSheet = false
                                onSelectMaxCacheMB(limitMb)
                            }
                            .padding(horizontal = BiliWaveSpacing.SheetHorizontal, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = MediaCacheManager.formatCacheLimitLabel(limitMb),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selected) palette.brandPrimary else palette.textPrimary,
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "已选中",
                                tint = palette.brandPrimary,
                            )
                        }
                    }
                }
            }
        }
    }

    // Clear Cache confirmation dialog (BiliWaveDialog + BiliWaveDestructiveButton)
    if (showClearCacheDialog) {
        BiliWaveDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = { Text("清理播放缓存？") },
            text = {
                Text(
                    "将清理 ${formatCacheUsageSummary(state.cacheStats.cachedCount, state.cacheStats.cachedBytes)}，再次播放时需要重新下载。",
                )
            },
            confirmButton = {
                BiliWaveDestructiveButton(
                    text = SettingsCopy.CACHE_CLEAR_ACTION,
                    filled = true,
                    enabled = hasCache,
                    onClick = {
                        haptics.heavyConfirm()
                        showClearCacheDialog = false
                        onClearCache()
                    },
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearCacheDialog = false },
                    modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                ) {
                    Text("取消")
                }
            },
        )
    }

    // Data Backup & Restore ModalBottomSheet (zero engineering jargon)
    if (showBackupSheet) {
        val backupSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var showAdvancedTextBackup by remember { mutableStateOf(false) }
        BiliWaveModalSheet(
            onDismissRequest = { showBackupSheet = false },
            sheetState = backupSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = SettingsCopy.BACKUP_TITLE,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = SettingsCopy.BACKUP_SANITIZED_DESC,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                BiliWavePrimaryButton(
                    text = "导出备份文件",
                    onClick = {
                        showBackupSheet = false
                        exportLibraryLauncher.launch("biliwave-library.json")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                BiliWaveSecondaryButton(
                    text = "从备份文件恢复",
                    onClick = {
                        showBackupSheet = false
                        importLibraryLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                HorizontalDivider(color = palette.borderSubtle)
                ExpandableSheetRow(
                    title = SettingsCopy.BACKUP_TEXT_ENTRY_TITLE,
                    expanded = showAdvancedTextBackup,
                    onToggle = { showAdvancedTextBackup = !showAdvancedTextBackup },
                )
                AnimatedVisibility(visible = showAdvancedTextBackup) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = SettingsCopy.BACKUP_TEXT_ENTRY_DESC,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        BiliWaveSecondaryButton(
                            text = "查看或粘贴备份文本",
                            onClick = {
                                showBackupSheet = false
                                onOpenExportImport()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    // Text Backup Export/Import ModalBottomSheet (zero `library.json` / `JSON` jargon, IME-safe)
    if (state.showExportImportDialog) {
        val textBackupSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        // BUG-01: keep potentially large backup payload out of SavedInstanceState Bundle.
        var editableBackupText by remember { mutableStateOf("") }
        var localCopyHint by remember { mutableStateOf<String?>(null) }

        BiliWaveModalSheet(
            onDismissRequest = onCloseExportImport,
            sheetState = textBackupSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = SettingsCopy.BACKUP_TEXT_SHEET_TITLE,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = SettingsCopy.BACKUP_SANITIZED_DESC,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                BiliWaveSecondaryButton(
                    text = SettingsCopy.BACKUP_COPY_TEXT_ACTION,
                    enabled = state.exportedLibraryJson.isNotBlank(),
                    onClick = {
                        runCatching {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText("BiliWave Library Backup", state.exportedLibraryJson),
                            )
                            localCopyHint = "已复制脱敏备份文本"
                            onShowMessage("已复制脱敏备份文本")
                        }.onFailure {
                            localCopyHint = "复制文本失败"
                            onShowMessage("复制文本失败")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (localCopyHint != null) {
                    Text(
                        text = localCopyHint.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary,
                    )
                }
                HorizontalDivider(color = palette.borderSubtle)
                OutlinedTextField(
                    label = { Text(SettingsCopy.BACKUP_IMPORT_TEXT_LABEL) },
                    value = editableBackupText,
                    onValueChange = {
                        editableBackupText = it
                        onClearBackupImportError()
                    },
                    minLines = 5,
                    maxLines = 10,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                BiliWaveInlineErrorBanner(message = state.backupImportError)
                BiliWavePrimaryButton(
                    text = SettingsCopy.BACKUP_IMPORT_TEXT_ACTION,
                    enabled = editableBackupText.isNotBlank(),
                    onClick = { onImportSanitizedJson(editableBackupText) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    // Backup restore confirmation dialog with Replace vs Merge mode (`BW-019`)
    state.pendingBackup?.let { backup ->
        var selectedMode by remember(backup) { mutableStateOf(LibraryImportMode.REPLACE) }
        val modeOptions = listOf(LibraryImportMode.MERGE, LibraryImportMode.REPLACE)
        BiliWaveDialog(
            onDismissRequest = onCancelBackup,
            title = { Text(SettingsCopy.BACKUP_OVERWRITE_TITLE) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "备份包含 ${backup.tracks} 首曲目、${backup.playlists} 个歌单。",
                        color = palette.textPrimary,
                    )
                    BiliWaveSegmentedControl(
                        options = modeOptions.map { it.labelZh },
                        selectedIndex = modeOptions.indexOf(selectedMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            val next = modeOptions.getOrElse(idx) { LibraryImportMode.REPLACE }
                            if (next != selectedMode) {
                                haptics.microTick()
                                selectedMode = next
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = if (selectedMode == LibraryImportMode.MERGE) {
                            SettingsCopy.BACKUP_MERGE_MODE_DESC
                        } else {
                            SettingsCopy.BACKUP_REPLACE_MODE_DESC
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selectedMode == LibraryImportMode.REPLACE) {
                            palette.accentError
                        } else {
                            palette.textSecondary
                        },
                    )
                    Text(
                        text = SettingsCopy.BACKUP_OVERWRITE_LOCAL_NOTE,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            },
            confirmButton = {
                if (selectedMode == LibraryImportMode.MERGE) {
                    BiliWavePrimaryButton(
                        text = if (state.isImportingBackup) "导入中…" else SettingsCopy.BACKUP_MERGE_ACTION,
                        enabled = !state.isImportingBackup,
                        onClick = {
                            haptics.crispClick()
                            onConfirmBackupWithMode(LibraryImportMode.MERGE)
                        },
                    )
                } else {
                    BiliWaveDestructiveButton(
                        text = if (state.isImportingBackup) "恢复中…" else SettingsCopy.BACKUP_OVERWRITE_ACTION,
                        filled = true,
                        enabled = !state.isImportingBackup,
                        onClick = {
                            haptics.heavyConfirm()
                            onConfirmBackupWithMode(LibraryImportMode.REPLACE)
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !state.isImportingBackup,
                    onClick = onCancelBackup,
                    modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                ) {
                    Text("取消")
                }
            },
        )
    }

    // About & Open-Source Legal ModalBottomSheet (zero pink button wall: grouped list rows + lightweight tags)
    if (showAboutSheet) {
        val aboutSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetUpdate = state.availableUpdate
        BiliWaveModalSheet(
            onDismissRequest = { showAboutSheet = false },
            sheetState = aboutSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = SettingsCopy.ABOUT_SHEET_TITLE,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                    )
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                        color = palette.surfaceRecessed,
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            style = BiliWaveTextStyles.numericLabel,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                Text(
                    text = SettingsCopy.MAINTAINER_COPY,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )

                if (sheetUpdate != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget)
                            .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                            .background(palette.brandSoftContainer)
                            .clickable(role = Role.Button) {
                                showAboutSheet = false
                                onOpenUpdateDialog()
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "发现新版本 v${sheetUpdate.latestVersion.removePrefix("v")}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = palette.onBrandSoft,
                        )
                        Text(
                            text = "查看更新 ›",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.onBrandSoft,
                        )
                    }
                }

                // Single primary CTA in About sheet
                BiliWavePrimaryButton(
                    text = if (state.isCheckingUpdate) "正在检查更新…" else SettingsCopy.CHECK_UPDATE_TITLE,
                    enabled = !state.isCheckingUpdate,
                    onClick = onCheckUpdates,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Update preference card
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Md),
                    color = palette.surfaceRecessed,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SettingSwitchRow(
                        title = "自动检查更新",
                        subtitle = "应用启动后在后台静默检查新版本",
                        checked = state.autoCheckUpdate,
                        onCheckedChange = { checked ->
                            haptics.toggle(checked)
                            onToggleAutoCheckUpdate(checked)
                        },
                    )
                }

                // Grouped list rows: Project & Feedback
                Text(
                    text = "项目与反馈",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textMuted,
                    modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                )
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Md),
                    color = palette.surfaceRecessed,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingNavigationRow(
                            title = "GitHub 仓库",
                            subtitle = "Dongyurocket/BiliWave",
                            trailingTag = "开源",
                            onClick = { openExternalUrl(SettingsCopy.GITHUB_REPO_URL) },
                        )
                        SettingsRowDivider()
                        SettingNavigationRow(
                            title = "问题与建议反馈",
                            subtitle = "前往 GitHub Issues 提交反馈",
                            trailingTag = "Issues",
                            onClick = { openExternalUrl(SettingsCopy.GITHUB_ISSUES_URL) },
                        )
                    }
                }

                // Grouped list rows: Attribution & Open-Source Licenses
                Text(
                    text = "致谢与开源协议",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textMuted,
                    modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                )
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Md),
                    color = palette.surfaceRecessed,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingNavigationRow(
                            title = "原作者 B 站主页",
                            subtitle = "致谢 sunyiming122-ai（极其极其极其Cat）",
                            trailingTag = "致谢",
                            onClick = { openExternalUrl(SettingsCopy.ORIGINAL_AUTHOR_BILI_URL) },
                        )
                        SettingsRowDivider()
                        SettingNavigationRow(
                            title = LegalDocumentType.LICENSE.title,
                            subtitle = "查看内置 LICENSE 原文",
                            trailingTag = "MIT",
                            onClick = { activeLegalDocName = LegalDocumentType.LICENSE.name },
                        )
                        SettingsRowDivider()
                        SettingNavigationRow(
                            title = LegalDocumentType.NOTICE.title,
                            subtitle = "查看内置 NOTICE 声明原文",
                            trailingTag = "声明",
                            onClick = { activeLegalDocName = LegalDocumentType.NOTICE.name },
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = SettingsCopy.ORIGINAL_AUTHOR_COPY,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted,
                    )
                    Text(
                        text = SettingsCopy.MIT_COPYRIGHT_COPY,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted,
                    )
                }
            }
        }
    }

    // Async Legal Document ModalBottomSheet (LICENSE / NOTICE loaded via produceState + Dispatchers.IO)
    activeLegalDoc?.let { doc ->
        val legalSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        BiliWaveModalSheet(
            onDismissRequest = { activeLegalDocName = null },
            sheetState = legalSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = BiliWaveSpacing.SheetHorizontal)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = doc.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(BiliWaveRadius.Sm))
                        .background(palette.surfaceRecessed)
                        .padding(12.dp),
                ) {
                    when (val loadState = legalDocState) {
                        LegalDocLoadState.Idle,
                        LegalDocLoadState.Loading,
                        -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(180.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    color = palette.brandPrimary,
                                    strokeWidth = 2.dp,
                                )
                            }
                        }

                        is LegalDocLoadState.Ready -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 180.dp, max = 380.dp)
                                    .verticalScroll(rememberScrollState())
                                    .navigationBarsPadding()
                                    .padding(bottom = 24.dp),
                            ) {
                                Text(
                                    text = loadState.text,
                                    style = BiliWaveTextStyles.monoBody,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                    }
                }
                BiliWaveSecondaryButton(
                    text = "关闭",
                    onClick = { activeLegalDocName = null },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = BiliWaveTheme.colors.textMuted,
        modifier = Modifier.padding(start = 6.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun SettingsGroupCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    SoftCardContainer(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = BiliWaveRadius.Md,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
    }
}

@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = BiliWaveTheme.colors.borderSubtle,
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = BiliWaveTheme.colors
    // BW-051: single toggleable semantics target with Switch(onCheckedChange = null) eliminates double TalkBack focus.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SettingNavigationRow(
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    trailingTag: String? = null,
    trailingBadgeText: String? = null,
    trailingBadgeContainerColor: Color = BiliWaveTheme.colors.brandSoftContainer,
    trailingBadgeContentColor: Color = BiliWaveTheme.colors.onBrandSoft,
    trailingLoading: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                trailingLoading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = palette.brandPrimary,
                        strokeWidth = 2.dp,
                    )
                }

                !trailingBadgeText.isNullOrBlank() -> {
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                        color = trailingBadgeContainerColor,
                    ) {
                        Text(
                            text = trailingBadgeText,
                            style = MaterialTheme.typography.labelMedium,
                            color = trailingBadgeContentColor,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                !trailingTag.isNullOrBlank() -> {
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Full),
                        color = palette.surfaceElevated,
                    ) {
                        Text(
                            text = trailingTag,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                !trailingText.isNullOrBlank() -> {
                    Text(
                        text = trailingText,
                        style = BiliWaveTextStyles.numericLabel,
                        color = palette.textSecondary,
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ExpandableSheetRow(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textSecondary,
        )
        Icon(
            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = if (expanded) "收起" else "展开",
            tint = palette.textSecondary,
        )
    }
}
