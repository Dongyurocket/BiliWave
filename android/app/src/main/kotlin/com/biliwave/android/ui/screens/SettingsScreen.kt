package com.biliwave.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.LaunchedEffect
import com.biliwave.android.ui.components.NoticeTone
import com.biliwave.android.ui.components.ToastNotice
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biliwave.android.BuildConfig
import com.biliwave.android.core.BiliAuthDeepLinkHelper
import com.biliwave.android.core.BiliUserInfo
import com.biliwave.android.core.QrLoginStatus
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.BiliWaveDialog
import com.biliwave.android.ui.components.BiliWaveModalSheet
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
import java.util.Locale

internal object SettingsCopy {
    const val PAGE_TITLE = "设置"

    // Account top card (level-1)
    const val ACCOUNT_LOGGED_OUT_TITLE = "登录 B 站账号"
    const val ACCOUNT_LOGGED_OUT_SUBTITLE = "解锁 Hi-Res 音质与个人收藏夹"
    const val ACCOUNT_LOGGED_IN_SUBTITLE = "本地安全保存，仅用于音频与收藏夹"
    const val ACCOUNT_LOGIN_ACTION = "登录"

    // Section headers (level-1)
    const val SECTION_PLAYBACK_CACHE = "播放与缓存"
    const val SECTION_APPEARANCE = "外观"
    const val SECTION_DATA_ABOUT = "数据与关于"

    // Playback & cache (level-1)
    const val HIRES_TITLE = "优先无损音质"
    const val HIRES_SUBTITLE = "自动选择最高可用音质（Hi-Res 需大会员）"
    const val AUTO_CACHE_TITLE = "边播边缓存"
    const val AUTO_CACHE_SUBTITLE = "播放过的歌曲自动存本地，断网可听"
    const val CACHE_LIMIT_TITLE = "缓存上限"
    const val CACHE_LIMIT_SUBTITLE = "超出后自动清理较久未听的歌曲"
    const val CACHE_USAGE_TITLE = "已占用缓存"
    const val CACHE_CLEAR_ACTION = "清理"

    // Appearance (level-1)
    const val SWIPE_TITLE = "列表滑动快捷操作"
    const val SWIPE_SUBTITLE = "左右滑动列表项，快捷入库、插队或移出"
    const val THEME_MODE_TITLE = "主题模式"
    const val DYNAMIC_COLOR_TITLE = "壁纸动态取色"
    const val DYNAMIC_COLOR_SUBTITLE = "跟随系统壁纸调整界面强调色"

    // Data & About (level-1)
    const val BACKUP_TITLE = "曲库备份与迁移"
    const val BACKUP_SUBTITLE = "与桌面端互通歌单，不含账号凭据"
    const val BATTERY_PROTECTION_TITLE = "后台播放保护"
    const val BATTERY_PROTECTION_SUBTITLE = "防止息屏被系统清理中断"
    const val ABOUT_TITLE = "关于 BiliWave"
    const val UPDATE_BADGE_PREFIX = "新版本 v"

    // About & MIT attribution (level-2 bottom sheet)
    const val GITHUB_REPO_URL = "https://github.com/Dongyurocket/BiliWave"
    const val GITHUB_ISSUES_URL = "https://github.com/Dongyurocket/BiliWave/issues"
    const val ORIGINAL_AUTHOR_BILI_URL = "https://space.bilibili.com/512412890"
    const val MAINTAINER_COPY = "当前维护者（v2.x 跨平台重构）：Dongyurocket。使用中遇到问题或功能建议，欢迎在 GitHub Issues 反馈。"
    const val ORIGINAL_AUTHOR_COPY = "原作者致谢：基于 BiliWave v1.0.0 重构，衷心感谢原作者 sunyiming122-ai（B 站：极其极其极其Cat）。"
    const val MIT_COPYRIGHT_COPY = "开源协议：本项目严格延续 MIT License 开源（Copyright (c) 2026 BiliWave Contributors & Dongyurocket）。"
    const val LICENSE_ASSET_NAME = "LICENSE"
    const val NOTICE_ASSET_NAME = "NOTICE"

    val THEME_MODE_ORDER: List<AppThemeMode> = listOf(
        AppThemeMode.SYSTEM,
        AppThemeMode.LIGHT,
        AppThemeMode.DARK,
    )

    fun allLevelOneStrings(): List<String> = listOf(
        PAGE_TITLE,
        ACCOUNT_LOGGED_OUT_TITLE,
        ACCOUNT_LOGGED_OUT_SUBTITLE,
        ACCOUNT_LOGGED_IN_SUBTITLE,
        ACCOUNT_LOGIN_ACTION,
        SECTION_PLAYBACK_CACHE,
        SECTION_APPEARANCE,
        SECTION_DATA_ABOUT,
        HIRES_TITLE,
        HIRES_SUBTITLE,
        AUTO_CACHE_TITLE,
        AUTO_CACHE_SUBTITLE,
        CACHE_LIMIT_TITLE,
        CACHE_LIMIT_SUBTITLE,
        CACHE_USAGE_TITLE,
        CACHE_CLEAR_ACTION,
        THEME_MODE_TITLE,
        SWIPE_TITLE,
        SWIPE_SUBTITLE,
        DYNAMIC_COLOR_TITLE,
        DYNAMIC_COLOR_SUBTITLE,
        BACKUP_TITLE,
        BACKUP_SUBTITLE,
        BATTERY_PROTECTION_TITLE,
        BATTERY_PROTECTION_SUBTITLE,
        ABOUT_TITLE,
        UPDATE_BADGE_PREFIX,
    ) + THEME_MODE_ORDER.map { it.labelZh }
}

internal fun shouldShowCacheLimitRow(autoCache: Boolean): Boolean = autoCache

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
    val sizeMb = cachedBytes / (1024.0 * 1024.0)
    return "$cachedCount 首 · ${String.format(Locale.US, "%.2f", sizeMb)} MB"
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
    val context = LocalContext.current
    val palette = BiliWaveTheme.colors

    var showAccountSheet by rememberSaveable { mutableStateOf(false) }
    var showCacheLimitSheet by rememberSaveable { mutableStateOf(false) }
    var showBackupSheet by rememberSaveable { mutableStateOf(false) }
    var showAboutSheet by rememberSaveable { mutableStateOf(false) }
    var legalDocDialogTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var showClearCache by rememberSaveable { mutableStateOf(false) }
    val hasCache = state.cacheStats.cachedCount > 0 || state.cacheStats.cachedBytes > 0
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
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            onShowMessage("无法打开链接，请检查浏览器应用")
        }
    }

    fun openBatteryOptimizationSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                },
            )
        }.onFailure {
            onShowMessage("无法打开系统电池优化设置，请在系统设置中将 BiliWave 设为无限制")
        }
    }

    val legalDocDialogContent = remember(legalDocDialogTitle) {
        val assetName = when (legalDocDialogTitle) {
            "MIT License（LICENSE）" -> SettingsCopy.LICENSE_ASSET_NAME
            "致谢与声明（NOTICE）" -> SettingsCopy.NOTICE_ASSET_NAME
            else -> return@remember ""
        }
        runCatching {
            context.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse {
            "未能读取内置 $assetName 文件（${it.message ?: "未知错误"}）"
        }
    }

    val effectiveCacheLimitMb = MediaCacheManager.effectiveActiveCacheLimitMb(state.settings.maxCacheMB)

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = BiliWaveSpacing.ScreenHorizontal),
        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
    ) {
        // Level-1 header aligned to Library/Discover/Playlists baseline
        item(key = "settings_header", contentType = "header") {
            BiliWaveTopBar(title = SettingsCopy.PAGE_TITLE)
        }

        // Compact single-row top account summary card
        item(key = "settings_account", contentType = "account_card") {
            Spacer(Modifier.height(16.dp))
            val user = state.settings.user
            val title = buildAccountDisplayTitle(state.settings.hasCookie, user)
            val subtitle = buildAccountDisplaySubtitle(state.settings.hasCookie)
            SoftCardContainer(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = BiliWaveRadius.Md,
                onClick = { showAccountSheet = true },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 68.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    UserAvatar(
                        faceUrl = if (state.settings.hasCookie) user?.face else null,
                        displayName = user?.uname?.ifBlank { "B" } ?: "B",
                        sizeDp = 44,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (state.settings.hasCookie) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(palette.accentSuccess),
                                )
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (state.settings.hasCookie) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "管理账号",
                            tint = palette.textMuted,
                        )
                    } else {
                        FilledTonalButton(
                            onClick = { showAccountSheet = true },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 38.dp),
                        ) {
                            Text(SettingsCopy.ACCOUNT_LOGIN_ACTION, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // Group 1: 播放与缓存
        settingsRow("hires", title = SettingsCopy.SECTION_PLAYBACK_CACHE) {
            SettingSwitchRow(
                title = SettingsCopy.HIRES_TITLE,
                subtitle = SettingsCopy.HIRES_SUBTITLE,
                checked = state.settings.enableHiRes,
                onCheckedChange = onToggleHiRes,
            )
        }
        settingsRow("auto_cache") {
            SettingSwitchRow(
                title = SettingsCopy.AUTO_CACHE_TITLE,
                subtitle = SettingsCopy.AUTO_CACHE_SUBTITLE,
                checked = state.settings.autoCache,
                onCheckedChange = onToggleAutoCache,
            )
        }
        if (shouldShowCacheLimitRow(state.settings.autoCache)) {
            settingsRow("cache_limit") {
                SettingNavigationRow(
                    title = SettingsCopy.CACHE_LIMIT_TITLE,
                    subtitle = SettingsCopy.CACHE_LIMIT_SUBTITLE,
                    trailingText = MediaCacheManager.formatCacheLimitLabel(effectiveCacheLimitMb),
                    onClick = { showCacheLimitSheet = true },
                )
            }
        }
        settingsRow("cache_usage", last = true) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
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
                }
                TextButton(
                    onClick = { showClearCache = true },
                    enabled = hasCache,
                    modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                ) {
                    Text(SettingsCopy.CACHE_CLEAR_ACTION)
                }
            }
        }
        settingsRow("theme", title = SettingsCopy.SECTION_APPEARANCE) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            settingsRow("dynamic_color") {
                SettingSwitchRow(
                    title = SettingsCopy.DYNAMIC_COLOR_TITLE,
                    subtitle = SettingsCopy.DYNAMIC_COLOR_SUBTITLE,
                    checked = themePreference.dynamicColor,
                    onCheckedChange = onToggleDynamicColor,
                )
            }
        }
        settingsRow("swipe", last = true) {
            SettingSwitchRow(
                title = SettingsCopy.SWIPE_TITLE,
                subtitle = SettingsCopy.SWIPE_SUBTITLE,
                checked = themePreference.listSwipeGesturesEnabled,
                onCheckedChange = onToggleListSwipe,
            )
        }
        settingsRow("backup", title = SettingsCopy.SECTION_DATA_ABOUT) {
            SettingNavigationRow(
                title = SettingsCopy.BACKUP_TITLE,
                subtitle = SettingsCopy.BACKUP_SUBTITLE,
                onClick = { showBackupSheet = true },
            )
        }
        settingsRow("battery") {
            SettingNavigationRow(
                title = SettingsCopy.BATTERY_PROTECTION_TITLE,
                subtitle = SettingsCopy.BATTERY_PROTECTION_SUBTITLE,
                onClick = ::openBatteryOptimizationSettings,
            )
        }
        settingsRow("about", last = true) {
            val pendingUpdate = state.availableUpdate
            SettingNavigationRow(
                title = SettingsCopy.ABOUT_TITLE,
                trailingText = if (pendingUpdate == null) "v${BuildConfig.VERSION_NAME}" else null,
                trailingBadgeText = pendingUpdate?.let {
                    "${SettingsCopy.UPDATE_BADGE_PREFIX}${it.latestVersion.removePrefix("v")}"
                },
                onClick = { showAboutSheet = true },
            )
        }
    }

    // Account ModalBottomSheet
    if (showAccountSheet) {
        val accountSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var showCookieOption by remember { mutableStateOf(false) }
        val user = state.settings.user
        BiliWaveModalSheet(
            onDismissRequest = { showAccountSheet = false },
            sheetState = accountSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.settings.hasCookie) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UserAvatar(
                            faceUrl = user?.face,
                            displayName = user?.uname?.ifBlank { "B" } ?: "B",
                            sizeDp = 48,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = buildAccountDisplayTitle(hasCookie = true, user = user),
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(palette.accentSuccess),
                                )
                                Text(
                                    text = SettingsCopy.ACCOUNT_LOGGED_IN_SUBTITLE,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                    }
                    Button(
                        onClick = {
                            showAccountSheet = false
                            onStartQrLogin()
                        },
                        enabled = !state.isCreatingQr,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        if (state.isCreatingQr) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在生成二维码…")
                        } else {
                            Text("扫码切换账号")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            showAccountSheet = false
                            onLogout()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("退出登录", color = palette.accentError)
                    }
                } else {
                    Text(
                        text = SettingsCopy.ACCOUNT_LOGGED_OUT_TITLE,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "推荐直接使用哔哩哔哩 App 扫码登录；本机也支持一键唤起客户端授权或保存二维码到相册识别。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    Button(
                        onClick = {
                            showAccountSheet = false
                            onStartQrLogin()
                        },
                        enabled = !state.isCreatingQr,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        if (state.isCreatingQr) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在生成二维码…")
                        } else {
                            Text("扫码登录")
                        }
                    }
                }

                HorizontalDivider(color = palette.borderSubtle)
                ExpandableSheetRow(
                    title = "其他方式：Cookie 登录",
                    expanded = showCookieOption,
                    onToggle = { showCookieOption = !showCookieOption },
                )
                AnimatedVisibility(visible = showCookieOption) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "支持直接粘贴浏览器完整 Cookie 字符串或 SESSDATA 凭据。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        OutlinedButton(
                            onClick = {
                                showAccountSheet = false
                                onOpenCookieDialog(true)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(if (state.settings.hasCookie) "使用 Cookie 切换账号" else "输入 Cookie 登录")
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
                        .padding(horizontal = 20.dp, vertical = 4.dp),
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
                            modifier = Modifier.padding(horizontal = 20.dp),
                            color = palette.borderSubtle,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable {
                                showCacheLimitSheet = false
                                onSelectMaxCacheMB(limitMb)
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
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

    // Library Backup & Migration ModalBottomSheet
    if (showBackupSheet) {
        val backupSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var showAdvancedJson by remember { mutableStateOf(false) }
        BiliWaveModalSheet(
            onDismissRequest = { showBackupSheet = false },
            sheetState = backupSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = SettingsCopy.BACKUP_TITLE,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = "可与桌面端互导曲库与歌单；导出与导入均自动去除登录凭据，保护账号安全。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                FilledTonalButton(
                    onClick = {
                        showBackupSheet = false
                        exportLibraryLauncher.launch("biliwave-library.json")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("导出备份文件")
                }
                OutlinedButton(
                    onClick = {
                        showBackupSheet = false
                        importLibraryLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("导入备份文件")
                }
                HorizontalDivider(color = palette.borderSubtle)
                ExpandableSheetRow(
                    title = "高级：JSON 文本",
                    expanded = showAdvancedJson,
                    onToggle = { showAdvancedJson = !showAdvancedJson },
                )
                AnimatedVisibility(visible = showAdvancedJson) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "适合手动复制或粘贴脱敏曲库 JSON 文本进行迁移。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        OutlinedButton(
                            onClick = {
                                showBackupSheet = false
                                onOpenExportImport()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text("查看 / 粘贴 JSON 文本")
                        }
                    }
                }
            }
        }
    }

    // About BiliWave & MIT Compliance ModalBottomSheet
    if (showClearCache) {
        BiliWaveDialog(
            onDismissRequest = { showClearCache = false },
            title = { Text("清理播放缓存？") },
            text = { Text("将清理 ${formatCacheUsageSummary(state.cacheStats.cachedCount, state.cacheStats.cachedBytes)}，再次播放时需要重新下载。") },
            confirmButton = {
                Button(
                    enabled = hasCache,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentError),
                    onClick = {
                        showClearCache = false
                        onClearCache()
                    },
                ) { Text(SettingsCopy.CACHE_CLEAR_ACTION) }
            },
            dismissButton = { TextButton(onClick = { showClearCache = false }) { Text("取消") } },
        )
    }

    if (showAboutSheet) {
        val aboutSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        BiliWaveModalSheet(
            onDismissRequest = { showAboutSheet = false },
            sheetState = aboutSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = SettingsCopy.ABOUT_TITLE,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
                val actionColors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = palette.brandSoftContainer,
                    contentColor = palette.onBrandSoft,
                )
                ModalFeedback(state.toastNotice)
                val sheetUpdate = state.availableUpdate
                if (sheetUpdate != null) {
                    Surface(
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        color = palette.brandSoftContainer,
                        onClick = {
                            showAboutSheet = false
                            onOpenUpdateDialog()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "发现新版本 v${sheetUpdate.latestVersion.removePrefix("v")}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = palette.onBrandSoft,
                            )
                            Text(
                                text = "查看更新 ›",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.onBrandSoft,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        colors = actionColors,
                        onClick = onCheckUpdates,
                        enabled = !state.isCheckingUpdate,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = BiliWaveSpacing.MinTouchTarget),
                    ) {
                        if (state.isCheckingUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在检查更新…")
                        } else {
                            Text("检查更新")
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onToggleAutoCheckUpdate(!state.autoCheckUpdate) }
                        .padding(vertical = 4.dp),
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
                            text = "自动检查更新",
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "应用启动后在后台静默检查新版本",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                    Switch(
                        checked = state.autoCheckUpdate,
                        onCheckedChange = onToggleAutoCheckUpdate,
                    )
                }
                HorizontalDivider(color = palette.borderSubtle)
                Text(
                    text = SettingsCopy.MAINTAINER_COPY,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        colors = actionColors,
                        onClick = { openExternalUrl(SettingsCopy.GITHUB_REPO_URL) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("GitHub 仓库", maxLines = 1)
                    }
                    FilledTonalButton(
                        colors = actionColors,
                        onClick = { openExternalUrl(SettingsCopy.GITHUB_ISSUES_URL) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("问题反馈", maxLines = 1)
                    }
                }
                HorizontalDivider(color = palette.borderSubtle)
                Text(
                    text = SettingsCopy.ORIGINAL_AUTHOR_COPY,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                FilledTonalButton(
                    colors = actionColors,
                    onClick = { openExternalUrl(SettingsCopy.ORIGINAL_AUTHOR_BILI_URL) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("原作者 B 站主页")
                }
                HorizontalDivider(color = palette.borderSubtle)
                Text(
                    text = SettingsCopy.MIT_COPYRIGHT_COPY,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        colors = actionColors,
                        onClick = {
                            legalDocDialogTitle = "MIT License（LICENSE）"
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("查看 LICENSE", maxLines = 1)
                    }
                    FilledTonalButton(
                        colors = actionColors,
                        onClick = {
                            legalDocDialogTitle = "致谢与声明（NOTICE）"
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("查看 NOTICE", maxLines = 1)
                    }
                }
            }
        }
    }

    legalDocDialogTitle?.let { docTitle ->
        BiliWaveDialog(
            onDismissRequest = { legalDocDialogTitle = null },
            title = { Text(docTitle) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = legalDocDialogContent,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = palette.textSecondary,
                    )
                }
            },
            confirmButton = {
                Button(onClick = { legalDocDialogTitle = null }) {
                    Text("关闭")
                }
            },
        )
    }

    // LD-01 + LD-04: QR Login Dialog with immediate creation spinner, Bilibili App deep-link,
    // and Save-QR-to-Gallery fallback for same-device login.
    if (state.isCreatingQr || (state.showQrDialog && state.qrLoginState != null)) {
        val qr = state.qrLoginState
        BiliWaveDialog(
            onDismissRequest = onCloseQrDialog,
            title = { Text("B 站扫码登录") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ModalFeedback(state.toastNotice)
                    if (state.isCreatingQr || qr == null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        CircularProgressIndicator(color = palette.brandPrimary)
                        Text(
                            text = "正在生成 B 站登录二维码…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    } else {
                        if (qr.qrUrl.isNotBlank()) {
                            QrCodeImage(content = qr.qrUrl)
                            Button(
                                onClick = {
                                    if (onOpenQrAuthInBilibiliApp != null) {
                                        onOpenQrAuthInBilibiliApp()
                                    } else {
                                        BiliAuthDeepLinkHelper.openAuthUrl(context, qr.qrUrl)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = BiliWaveSpacing.MinTouchTarget),
                            ) {
                                Text("打开哔哩哔哩授权", maxLines = 1)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        val permission = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                                        if (Build.VERSION.SDK_INT <= 28 &&
                                            context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                        ) {
                                            storagePermission.launch(permission)
                                        } else {
                                            onSaveQrToGallery()
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = BiliWaveSpacing.MinTouchTarget),
                                ) {
                                    Text("保存二维码到相册", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = {
                                        runCatching {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            clipboard.setPrimaryClip(ClipData.newPlainText("BiliWave QR Login", qr.qrUrl))
                                            onShowMessage("已复制授权链接")
                                        }.onFailure {
                                            onShowMessage("复制链接失败")
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = BiliWaveSpacing.MinTouchTarget),
                                ) {
                                    Text("复制链接", maxLines = 1)
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                color = palette.infoSoftContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "同机登录：点击上方按钮直达哔哩哔哩确认；若未自动跳转，可先保存二维码到相册，再打开哔哩哔哩「扫一扫 → 相册」识别。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.onInfoSoft,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }

                        Text(
                            text = "状态：${qr.status.labelZh}",
                            style = MaterialTheme.typography.titleMedium,
                            color = when (qr.status) {
                                QrLoginStatus.CONFIRMED -> palette.accentSuccess
                                QrLoginStatus.EXPIRED, QrLoginStatus.ERROR -> palette.accentError
                                else -> palette.accentInfo
                            },
                            textAlign = TextAlign.Center,
                        )

                        if (qr.message.isNotBlank()) {
                            Text(
                                text = qr.message,
                                style = MaterialTheme.typography.bodyMedium,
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
                    }
                }
            },
            confirmButton = {
                if (!state.isCreatingQr && qr != null) {
                    if (qr.isRetryableFailure) {
                        Button(onClick = onRetryQrLogin) {
                            Text("重新生成二维码")
                        }
                    } else {
                        Button(onClick = onPollQrLogin) {
                            Text("刷新状态")
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onCloseQrDialog) {
                    Text("关闭")
                }
            },
        )
    }

    // LD-02: Single clear multi-format Cookie paste field with show/hide visibility toggle
    // (supporting full `Cookie: SESSDATA=...; bili_jct=...`, `SESSDATA=...`, or raw token).
    if (state.showCookieDialog) {
        // BUG-01: keep sensitive credentials in memory only, never SavedInstanceState Bundle.
        var cookieOrSessdata by remember { mutableStateOf("") }
        var showCookieText by remember { mutableStateOf(false) }
        var showSeparateFields by remember { mutableStateOf(false) }
        var biliJct by remember { mutableStateOf("") }
        var dedeUserId by remember { mutableStateOf("") }

        BiliWaveDialog(
            onDismissRequest = { onOpenCookieDialog(false) },
            title = { Text("Cookie 登录（本地加密）") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ModalFeedback(state.toastNotice)
                    Text(
                        text = "直接粘贴完整 Cookie（含 SESSDATA=...; bili_jct=...; DedeUserID=...）、单个 SESSDATA=... 或纯令牌均可自动识别。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    OutlinedTextField(
                        value = cookieOrSessdata,
                        onValueChange = { cookieOrSessdata = it },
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
                }
            },
            confirmButton = {
                Button(
                    onClick = { onSubmitCookieLogin(cookieOrSessdata, biliJct, dedeUserId) },
                    enabled = cookieOrSessdata.isNotBlank() && !state.isSubmittingCookie,
                ) {
                    Text(if (state.isSubmittingCookie) "校验中…" else "校验并加密保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { onOpenCookieDialog(false) }) {
                    Text("取消")
                }
            },
        )
    }

    if (state.showExportImportDialog) {
        // BUG-01: keep potentially large library JSON out of SavedInstanceState Bundle.
        var editableJson by remember { mutableStateOf("") }
        BiliWaveDialog(
            onDismissRequest = onCloseExportImport,
            title = { Text("脱敏 library.json（v1）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModalFeedback(state.toastNotice)
                    Text("导出备份", style = MaterialTheme.typography.titleSmall)
                    TextButton(
                        onClick = {
                            runCatching {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("BiliWave Library JSON", state.exportedLibraryJson))
                                onShowMessage("已复制脱敏备份文本")
                            }.onFailure { onShowMessage("复制文本失败") }
                        },
                        enabled = state.exportedLibraryJson.isNotBlank(),
                    ) { Text("复制脱敏 JSON") }
                    SettingsRowDivider()
                    OutlinedTextField(
                        label = { Text("粘贴导入") },
                        value = editableJson,
                        onValueChange = { editableJson = it },
                        minLines = 6,
                        maxLines = 12,
                        shape = RoundedCornerShape(BiliWaveRadius.Sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(enabled = editableJson.isNotBlank(), onClick = { onImportSanitizedJson(editableJson) }) {
                    Text("导入此 JSON")
                }
            },
            dismissButton = {
                TextButton(onClick = onCloseExportImport) {
                    Text("关闭")
                }
            },
        )
    }

    state.pendingBackup?.let { backup ->
        BiliWaveDialog(
            onDismissRequest = onCancelBackup,
            title = { Text("确认覆盖当前曲库？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("备份包含 ${backup.tracks} 首曲目、${backup.playlists} 个歌单。导入将覆盖当前曲库、歌单和设置，无法撤销。")
                    Text("所有本地音频链接（local_path）都会被移除，需重新导入本地音频。")
                    ModalFeedback(state.toastNotice)
                }
            },
            confirmButton = {
                Button(
                    onClick = onConfirmBackup,
                    enabled = !state.isImportingBackup,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentError),
                ) { Text(if (state.isImportingBackup) "导入中…" else "覆盖导入") }
            },
            dismissButton = {
                TextButton(enabled = !state.isImportingBackup, onClick = onCancelBackup) { Text("取消") }
            },
        )
    }
}

@Composable
internal fun ModalFeedback(notice: ToastNotice?) {
    if (notice == null) return
    val palette = BiliWaveTheme.colors
    Text(
        notice.message,
        color = if (notice.tone == NoticeTone.ERROR) palette.accentError else palette.textPrimary,
        style = MaterialTheme.typography.bodyMedium,
    )
}

private fun LazyListScope.settingsRow(
    key: String,
    title: String? = null,
    last: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    item(key = "settings_$key", contentType = "settings_row") {
        val palette = BiliWaveTheme.colors
        val top = if (title == null) 0.dp else BiliWaveRadius.Md
        val bottom = if (last) BiliWaveRadius.Md else 0.dp
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textMuted,
                modifier = Modifier.padding(start = 6.dp, top = 16.dp, bottom = 6.dp),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(top, top, bottom, bottom),
            color = if (palette.isDark) palette.surfaceElevated else palette.surfaceBase,
        ) {
            Column(Modifier.fillMaxWidth()) {
                if (title == null) SettingsRowDivider()
                content()
            }
        }
    }
}

@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable { onCheckedChange(!checked) }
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingNavigationRow(
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    trailingBadgeText: String? = null,
    onClick: () -> Unit,
) {
    val palette = BiliWaveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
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
            if (!trailingBadgeText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(BiliWaveRadius.Full),
                    color = palette.brandSoftContainer,
                ) {
                    Text(
                        text = trailingBadgeText,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.onBrandSoft,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            } else if (!trailingText.isNullOrBlank()) {
                Text(
                    text = trailingText,
                    style = BiliWaveTextStyles.numericLabel,
                    color = palette.textSecondary,
                )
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
            .clickable(onClick = onToggle)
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
