package com.biliwave.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveTheme
import com.biliwave.android.ui.theme.LightTextPrimary
import com.biliwave.android.ui.theme.SurfaceBaseLight
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure JVM boolean matrix representation of an encoded QR code.
 */
@Immutable
class QrMatrix(
    val width: Int,
    val height: Int,
    private val modules: BooleanArray,
) {
    init {
        require(width > 0 && height > 0) { "QR dimensions must be positive" }
        require(modules.size == width * height) { "QR modules length mismatch" }
    }

    operator fun get(x: Int, y: Int): Boolean = modules[y * width + x]

    fun darkModuleCount(): Int = modules.count { it }

    fun lightModuleCount(): Int = modules.count { !it }
}

/**
 * Pure JVM ZXing QR code encoder (no Android bitmap dependency).
 */
object QrCodeEncoder {
    fun encodeQrMatrix(content: String): QrMatrix? {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 2,
            )
            val bitMatrix = QRCodeWriter().encode(trimmed, BarcodeFormat.QR_CODE, 0, 0, hints)
            val w = bitMatrix.width
            val h = bitMatrix.height
            val modules = BooleanArray(w * h)
            for (y in 0 until h) {
                val rowOffset = y * w
                for (x in 0 until w) {
                    modules[rowOffset + x] = bitMatrix.get(x, y)
                }
            }
            QrMatrix(width = w, height = h, modules = modules)
        }.getOrNull()
    }
}

fun encodeQrMatrix(content: String): QrMatrix? = QrCodeEncoder.encodeQrMatrix(content)

private sealed interface QrRenderState {
    data object Loading : QrRenderState
    data object Error : QrRenderState
    data class Ready(val matrix: QrMatrix) : QrRenderState
}

/**
 * Renders a crisp vector QR code on a high-contrast light card (required for scanner reliability):
 * - Encodes ZXing matrix asynchronously via `produceState` on `Dispatchers.Default` (0 main-thread stall).
 * - Batches all dark modules into a single cached [Path] via `drawWithCache` and paints in one `drawPath` call.
 * - Uses theme tokens exclusively (no hardcoded colors or corner radii).
 */
@Composable
fun QrCodeImage(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 220.dp,
) {
    val palette = BiliWaveTheme.colors
    val renderState by produceState<QrRenderState>(
        initialValue = QrRenderState.Loading,
        key1 = content,
    ) {
        value = QrRenderState.Loading
        val matrix = withContext(Dispatchers.Default) {
            encodeQrMatrix(content)
        }
        value = if (matrix != null) QrRenderState.Ready(matrix) else QrRenderState.Error
    }

    // Scannable QR cards require high-contrast light ground + dark ink modules even in dark mode.
    val cardBackground = when (renderState) {
        is QrRenderState.Ready -> SurfaceBaseLight
        else -> palette.surfaceRecessed
    }

    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(BiliWaveRadius.Md),
        color = cardBackground,
        border = BorderStroke(0.75.dp, palette.borderHairline),
        shadowElevation = palette.elevatedCardShadow,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(cardBackground)
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (val state = renderState) {
                QrRenderState.Loading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = palette.brandPrimary,
                        strokeWidth = 2.dp,
                    )
                }
                QrRenderState.Error -> {
                    Text(
                        text = "二维码生成失败",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                }
                is QrRenderState.Ready -> {
                    val matrix = state.matrix
                    val moduleColor = LightTextPrimary
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithCache {
                                val path = Path()
                                val cellW = this.size.width / matrix.width.toFloat()
                                val cellH = this.size.height / matrix.height.toFloat()
                                for (y in 0 until matrix.height) {
                                    val top = floor(y * cellH)
                                    val bottom = ceil((y + 1) * cellH).coerceAtLeast(top + 1f)
                                    var x = 0
                                    while (x < matrix.width) {
                                        if (matrix[x, y]) {
                                            val runStart = x
                                            while (x + 1 < matrix.width && matrix[x + 1, y]) {
                                                x++
                                            }
                                            val left = floor(runStart * cellW)
                                            val right = ceil((x + 1) * cellW).coerceAtLeast(left + 1f)
                                            path.addRect(Rect(left = left, top = top, right = right, bottom = bottom))
                                        }
                                        x++
                                    }
                                }
                                onDrawBehind {
                                    drawPath(path = path, color = moduleColor)
                                }
                            },
                    )
                }
            }
        }
    }
}
