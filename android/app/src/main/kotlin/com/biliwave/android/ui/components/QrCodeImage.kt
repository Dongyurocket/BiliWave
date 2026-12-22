package com.biliwave.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure JVM boolean matrix representation of an encoded QR code.
 */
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

/**
 * Renders a crisp vector QR code on a pure white rounded card via Compose [Canvas].
 */
@Composable
fun QrCodeImage(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 220.dp,
) {
    val matrix = remember(content) { encodeQrMatrix(content) }

    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(16.dp),
        color = Color.White,
        shadowElevation = 4.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (matrix == null) {
                Text(text = "二维码生成失败", color = Color.DarkGray)
            } else {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cellW = this.size.width / matrix.width.toFloat()
                    val cellH = this.size.height / matrix.height.toFloat()
                    for (y in 0 until matrix.height) {
                        val top = floor(y * cellH)
                        val bottom = ceil((y + 1) * cellH)
                        val rectH = (bottom - top).coerceAtLeast(1f)
                        for (x in 0 until matrix.width) {
                            if (matrix[x, y]) {
                                val left = floor(x * cellW)
                                val right = ceil((x + 1) * cellW)
                                val rectW = (right - left).coerceAtLeast(1f)
                                drawRect(
                                    color = Color.Black,
                                    topLeft = Offset(left, top),
                                    size = Size(rectW, rectH),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
