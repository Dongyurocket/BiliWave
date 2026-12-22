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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biliwave.android.BuildConfig
import com.biliwave.android.core.QrLoginStatus
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.QrCodeImage
import com.biliwave.android.ui.components.UserAvatar
import com.biliwave.android.ui.theme.AppThemeMode
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.GlassCard
import com.biliwave.android.ui.theme.ThemePreferenceState

@Composable
fun SettingsScreen(
    state: BiliWaveUiState,
    themePreference: ThemePreferenceState,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onStartQrLogin: () -> Unit,
    onPollQrLogin: () -> Unit,
    onRetryQrLogin: () -> Unit,
    onCloseQrDialog: () -> Unit,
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
    onExportLibraryToUri: (Uri) -> Unit,
    onImportLibraryFromUri: (Uri) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val palette = BiliWaveTheme.colors

    var legalDocDialogTitle by remember { mutableStateOf<String?>(null) }
    var legalDocDialogContent by remember { mutableStateOf("") }

    // A-09 & DEC-06: SAF document launchers for sanitized library.json v1 backup export/import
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

    fun openAssetLegalDoc(title: String, assetName: String) {
        val text = runCatching {
            context.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse {
            "未能读取内置 $assetName 文件（${it.message ?: "未知错误"}）"
        }
        legalDocDialogTitle = title
        legalDocDialogContent = text
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "settings_header", contentType = "header") {
            Text("设置", style = MaterialTheme.typography.headlineMedium, color = colorScheme.onBackground)
            Text(
                text = "账号安全、外观主题、音质缓存与双端歌单互通",
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
        }

        // Bilibili account card with real user avatar (A-06)
        item(key = "settings_account", contentType = "settings_card") {
            val user = state.settings.user
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "哔哩哔哩账号（Android Keystore 加密存储）",
                        style = MaterialTheme.typography.titleMedium,
                        color = colorScheme.onSurface,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UserAvatar(
                            faceUrl = if (state.settings.hasCookie) user?.face else null,
                            displayName = user?.uname?.ifBlank { "B" } ?: "B",
                            sizeDp = 50,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            if (state.settings.hasCookie) {
                                val badgeSuffix = buildString {
                                    if (user != null) {
                                        if (user.vipLabel.isNotBlank()) {
                                            append(" · ")
                                            append(user.vipLabel)
                                        } else if (user.vipType > 0) {
                                            append(" · 大会员")
                                        }
                                        if (user.level > 0) {
                                            append(" · Lv.${user.level}")
                                        }
                                    }
                                }
                                Text(
                                    text = "${user?.uname?.ifBlank { "B 站账号" } ?: "B 站账号"}$badgeSuffix",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.accentSuccess,
                                )
                                Text(
                                    text = "敏感 Cookie 经 AES-GCM 加密，不入日志、云备份与导出",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    text = "未登录",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colorScheme.onSurface,
                                )
                                Text(
                                    text = "登录后可解锁 Hi-Res 无损音质与个人收藏夹",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onStartQrLogin) {
                            Text("扫码登录")
                        }
                        OutlinedButton(onClick = { onOpenCookieDialog(true) }) {
                            Text("Cookie 登录")
                        }
                        if (state.settings.hasCookie) {
                            TextButton(onClick = onLogout) {
                                Text("退出登录")
                            }
                        }
                    }
                }
            }
        }

        // Appearance & Material 3 Light/Dark/Dynamic theme card (A-12)
        item(key = "settings_appearance", contentType = "settings_card") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("外观与主题", style = MaterialTheme.typography.titleMedium, color = colorScheme.onSurface)
                    Text(
                        text = "支持亮/暗色语义主题与系统栏图标自适应对比度",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            items = AppThemeMode.entries,
                            key = { it.wireValue },
                            contentType = { "theme_mode_chip" },
                        ) { mode ->
                            FilterChip(
                                selected = themePreference.mode == mode,
                                onClick = { onSelectThemeMode(mode) },
                                label = { Text(mode.labelZh) },
                            )
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        SettingSwitchRow(
                            title = "Material You 动态取色",
                            subtitle = "从系统壁纸提取强调色（Android 12+）",
                            checked = themePreference.dynamicColor,
                            onCheckedChange = onToggleDynamicColor,
                        )
                    }
                }
            }
        }

        // Audio quality & Real Media3 SimpleCache card (A-05 / DEC-03 Plan A)
        item(key = "settings_audio_cache", contentType = "settings_card") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "音质与离线缓存（Media3 SimpleCache）",
                        style = MaterialTheme.typography.titleMedium,
                        color = colorScheme.onSurface,
                    )
                    SettingSwitchRow(
                        title = "优先 Hi-Res / Dolby 无损流",
                        subtitle = "开启后优先请求最高可用 B 站 DASH 音质",
                        checked = state.settings.enableHiRes,
                        onCheckedChange = onToggleHiRes,
                    )
                    SettingSwitchRow(
                        title = "边播边缓存",
                        subtitle = "当前上限：${MediaCacheManager.formatCacheLimitLabel(state.settings.maxCacheMB)}（支持断网离线重播）",
                        checked = state.settings.autoCache,
                        onCheckedChange = onToggleAutoCache,
                    )
                    Text(
                        text = "缓存容量上限（LRU 自动淘汰）",
                        style = MaterialTheme.typography.labelMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            items = MediaCacheManager.CACHE_LIMIT_OPTIONS_MB,
                            key = { it },
                            contentType = { "cache_limit_chip" },
                        ) { limitMb ->
                            FilterChip(
                                selected = state.settings.maxCacheMB == limitMb,
                                onClick = { onSelectMaxCacheMB(limitMb) },
                                label = { Text(MediaCacheManager.formatCacheLimitLabel(limitMb)) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val sizeMb = state.cacheStats.cachedBytes / (1024.0 * 1024.0)
                        Text(
                            text = "已缓存 ${state.cacheStats.cachedCount} 首 · ${"%.2f".format(sizeMb)} MB",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = onClearCache) {
                            Text("清理缓存")
                        }
                    }
                }
            }
        }

        // Cross-platform sanitized library.json SAF export/import
        item(key = "settings_library_interop", contentType = "settings_card") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "跨端曲库互通（library.json v1）",
                        style = MaterialTheme.typography.titleMedium,
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = "与 Windows 桌面端共享同一 v1 数据格式；导出与导入均自动脱敏清除 SESSDATA / biliJct。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { exportLibraryLauncher.launch("biliwave-library.json") }) {
                            Text("导出到文件")
                        }
                        OutlinedButton(onClick = { importLibraryLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                            Text("从文件导入")
                        }
                    }
                    TextButton(onClick = onOpenExportImport) {
                        Text("查看 / 粘贴脱敏 JSON 文本", color = palette.accentCyan)
                    }
                }
            }
        }

        // Background survival / battery optimization hint
        item(key = "settings_background", contentType = "settings_card") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "后台与锁屏不断流提示",
                        style = MaterialTheme.typography.titleMedium,
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = "BiliWave 使用 AndroidX Media3 前台媒体服务保活。在部分国产 ROM 上，建议将本应用设为「无限制电池优化」以防止息屏后系统强杀。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    },
                                )
                            }
                        },
                    ) {
                        Text("前往系统电池优化设置")
                    }
                }
            }
        }

        // About BiliWave, Attribution & MIT License card
        item(key = "settings_about", contentType = "settings_card") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("关于 BiliWave", style = MaterialTheme.typography.titleMedium, color = colorScheme.onSurface)
                    Text(
                        text = "版本：v${BuildConfig.VERSION_NAME} · ${state.backendName} · Android Media3 + Compose",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accentCyan,
                    )
                    Text(
                        text = "当前维护者（v2.x 跨平台重构）：Dongyurocket。使用中遇到问题或功能建议，欢迎在 GitHub Issues 反馈。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { openExternalUrl("https://github.com/Dongyurocket/BiliWave") }) {
                            Text("GitHub 仓库")
                        }
                        OutlinedButton(onClick = { openExternalUrl("https://github.com/Dongyurocket/BiliWave/issues") }) {
                            Text("问题反馈 (Issues)")
                        }
                    }
                    Text(
                        text = "原作者致谢：基于 BiliWave v1.0.0 重构，衷心感谢原作者 sunyiming122-ai（B 站：极其极其极其Cat）。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = { openExternalUrl("https://space.bilibili.com/512412890") }) {
                        Text("原作者 B 站主页")
                    }
                    Text(
                        text = "开源协议：本项目严格延续 MIT License 开源（Copyright (c) 2026 BiliWave Contributors & Dongyurocket）。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { openAssetLegalDoc("MIT License（LICENSE）", "LICENSE") }) {
                            Text("查看 LICENSE")
                        }
                        OutlinedButton(onClick = { openAssetLegalDoc("致谢与声明（NOTICE）", "NOTICE") }) {
                            Text("查看 NOTICE")
                        }
                    }
                }
            }
        }
    }

    legalDocDialogTitle?.let { docTitle ->
        AlertDialog(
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
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { legalDocDialogTitle = null }) {
                    Text("关闭")
                }
            },
        )
    }

    if (state.showQrDialog && state.qrLoginState != null) {
        val qr = state.qrLoginState
        AlertDialog(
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
                    if (qr.qrUrl.isNotBlank()) {
                        QrCodeImage(content = qr.qrUrl)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(qr.qrUrl)).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(intent)
                                    }.onFailure {
                                        onShowMessage("无法打开授权页面，请尝试复制链接")
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("打开授权链接", maxLines = 1)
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
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("复制链接", maxLines = 1)
                            }
                        }
                    }

                    Text(
                        text = "状态：${qr.status.labelZh}",
                        style = MaterialTheme.typography.titleMedium,
                        color = when (qr.status) {
                            QrLoginStatus.CONFIRMED -> palette.accentSuccess
                            QrLoginStatus.EXPIRED, QrLoginStatus.ERROR -> colorScheme.error
                            else -> palette.accentCyan
                        },
                        textAlign = TextAlign.Center,
                    )

                    if (qr.message.isNotBlank()) {
                        Text(
                            text = qr.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant,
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
            },
            confirmButton = {
                if (qr.isRetryableFailure) {
                    Button(onClick = onRetryQrLogin) {
                        Text("重新生成二维码")
                    }
                } else {
                    Button(onClick = onPollQrLogin) {
                        Text("刷新状态")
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

    if (state.showCookieDialog) {
        var sessdata by rememberSaveable { mutableStateOf("") }
        var biliJct by rememberSaveable { mutableStateOf("") }
        var dedeUserId by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onOpenCookieDialog(false) },
            title = { Text("Cookie 登录（本地加密）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = sessdata,
                        onValueChange = { sessdata = it },
                        label = { Text("SESSDATA（必填）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = biliJct,
                        onValueChange = { biliJct = it },
                        label = { Text("bili_jct（可选）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = dedeUserId,
                        onValueChange = { dedeUserId = it },
                        label = { Text("DedeUserID（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { onSubmitCookieLogin(sessdata, biliJct, dedeUserId) },
                    enabled = sessdata.isNotBlank(),
                ) {
                    Text("校验并加密保存")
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
        var editableJson by rememberSaveable(state.exportedLibraryJson) {
            mutableStateOf(state.exportedLibraryJson)
        }
        AlertDialog(
            onDismissRequest = onCloseExportImport,
            title = { Text("脱敏 library.json（v1）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "下方 JSON 已自动移除敏感 Cookie，可复制备份或粘贴桌面端导出的 library.json 后点击导入。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = editableJson,
                        onValueChange = { editableJson = it },
                        minLines = 6,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onImportSanitizedJson(editableJson) }) {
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
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
