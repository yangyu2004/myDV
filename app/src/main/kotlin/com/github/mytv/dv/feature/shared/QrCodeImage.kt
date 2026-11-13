package com.github.mytv.dv.feature.shared

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter

@Composable
internal fun QrCodeImage(value: String, description: String, modifier: Modifier = Modifier) {
    val matrix = remember(value) { encodeQrMatrix(value) }
    val semanticsModifier = modifier.semantics {
        contentDescription = description
        role = Role.Image
    }
    if (matrix == null) {
        Box(semanticsModifier)
        return
    }
    Canvas(semanticsModifier) {
        drawRect(Color.White)
        val matrixWidth = matrix.width
        val matrixHeight = matrix.height
        if (matrixWidth <= 0 || matrixHeight <= 0 || size.width <= 0f || size.height <= 0f) return@Canvas
        for (y in 0 until matrixHeight) {
            val top = (y * size.height / matrixHeight).toInt().toFloat()
            val bottom = ((y + 1) * size.height / matrixHeight).toInt().toFloat()
            val cellHeight = bottom - top
            if (cellHeight <= 0f) continue
            for (x in 0 until matrixWidth) {
                if (matrix[x, y]) {
                    val left = (x * size.width / matrixWidth).toInt().toFloat()
                    val right = ((x + 1) * size.width / matrixWidth).toInt().toFloat()
                    val cellWidth = right - left
                    if (cellWidth > 0f) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(left, top),
                            size = Size(cellWidth, cellHeight),
                        )
                    }
                }
            }
        }
    }
}

internal fun encodeQrMatrix(value: String): BitMatrix? {
    if (value.isBlank() || value.length > MAX_QR_CONTENT_LENGTH) return null
    return runCatching {
        QRCodeWriter().encode(
            value,
            BarcodeFormat.QR_CODE,
            1,
            1,
            mapOf(
                EncodeHintType.MARGIN to 2,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }.getOrNull()
}

private const val MAX_QR_CONTENT_LENGTH = 2_048
