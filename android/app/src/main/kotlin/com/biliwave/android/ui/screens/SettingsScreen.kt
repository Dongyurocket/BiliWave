package com.biliwave.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.QrLoginStatus
import com.biliwave.android.ui.BiliWaveUiState
import com.biliwave.android.ui.components.QrCodeImage
import com.biliwave.android.ui.theme.BiliCyan
import com.biliwave.android.ui.theme.BiliPink
import com.biliwave.android.ui.theme.EmeraldAccent
import com.biliwave.android.ui.theme.GlassCard
import com.biliwave.android.ui.theme.TextMuted
import com.biliwave.android.ui.theme.TextPrimary
import com.biliwave.android.ui.theme.TextSecondary

@Composable
fun SettingsScreen(
    state: BiliWaveUiState,
    onStartQrLogin: () -> Unit,
    onPollQrLogin: () -> Unit,
    onRetryQrLogin: () -> Unit,
    onCloseQrDialog: () -> Unit,
    onOpenCookieDialog: (Boolean) -> Unit,
    onSubmitCookieLogin: (sessdata: String, biliJct: String, dedeUserId: String) -> Unit,
    onLogout: () -> Unit,
    onToggleHiRes: (Boolean) -> Unit,
    onToggleAutoCache: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onOpenExportImport: () -> Unit,
    onCloseExportImport: () -> Unit,
    onImportSanitizedJson: (String) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("设置", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
            Text("账号安全、音质缓存、双端歌单互通与后台保活", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }

        // Bilibili account card
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("哔哩哔哩账号（Android Keystore 加密存储）", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(
                        text = if (state.settings.hasCookie) {
                            "已登录：${state.settings.user?.uname ?: "B 站账号"}（敏感 Cookie 经 AES-GCM 加密，不入日志与导出）"
                        } else {
                            "未登录（登录后可解锁 Hi-Res 无损音质与个人收藏夹）"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.settings.hasCookie) EmeraldAccent else TextSecondary,
                    )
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

        // Audio quality & Cache card
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("音质与本地缓存", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    SettingSwitchRow(
                        title = "优先 Hi-Res / Dolby 无损流",
                        subtitle = "开启后优先请求最高可用 B 站 DASH 音质",
                        checked = state.settings.enableHiRes,
                        onCheckedChange = onToggleHiRes,
                    )
                    SettingSwitchRow(
                        title = "边播边缓存",
                        subtitle = "上限 ${state.settings.maxCacheMB} MB，减少重复流量消耗",
                        checked = state.settings.autoCache,
                        onCheckedChange = onToggleAutoCache,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val sizeMb = state.cacheStats.cachedBytes / (1024.0 * 1024.0)
                        Text(
                            text = "已缓存 ${state.cacheStats.cachedCount} 首 · ${"%.2f".format(sizeMb)} MB",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                        OutlinedButton(onClick = onClearCache) {
                            Text("清理缓存")
                        }
                    }
                }
            }
        }

        // Cross-platform sanitized library.json import/export
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("跨端曲库互通（library.json v1）", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(
                        text = "与 Windows 桌面端共享同一 v1 数据格式；导出与导入均自动脱敏清除 SESSDATA / biliJct。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                    FilledTonalButton(onClick = onOpenExportImport) {
                        Text("脱敏导出 / 导入 library.json")
                    }
                }
            }
        }

        // Background survival / battery optimization hint
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("后台与锁屏不断流提示", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(
                        text = "BiliWave 使用 AndroidX Media3 前台媒体服务保活。在部分国产 ROM 上，建议将本应用设为「无限制电池优化」以防止息屏后系统强杀。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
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

        // Core engine badge
        item {
            Text(
                text = "核心引擎：${state.backendName} · Android Media3 + Compose",
                style = MaterialTheme.typography.labelMedium,
                color = TextMuted,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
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
                            QrLoginStatus.CONFIRMED -> EmeraldAccent
                            QrLoginStatus.EXPIRED, QrLoginStatus.ERROR -> BiliPink
                            else -> BiliCyan
                        },
                        textAlign = TextAlign.Center,
                    )

                    if (qr.message.isNotBlank()) {
                        Text(
                            text = qr.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }

                    if (qr.isPollingActive) {
                        Text(
                            text = "正在自动检测扫码状态…",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextMuted,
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
        var sessdata by remember { mutableStateOf("") }
        var biliJct by remember { mutableStateOf("") }
        var dedeUserId by remember { mutableStateOf("") }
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
                    Text("加密保存")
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
        var editableJson by remember(state.exportedLibraryJson) {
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
                        color = TextSecondary,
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
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
