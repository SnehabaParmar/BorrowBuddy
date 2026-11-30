package com.borrowbuddy.app.util

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

data class HandoverQrPayload(
    val exchangeId: String,
    val pin: String
)

object QRCodeHelper {

    const val HANDOVER_PAYLOAD_PREFIX = "BB_HANDOVER"
    private val PIN_REGEX = Regex("^[0-9]{4}$")
    private const val QR_DARK_COLOR = 0xFF0B2A6F.toInt()
    private const val QR_LIGHT_COLOR = 0xFFFFFFFF.toInt()

    /**
     * Builds a standardized handover QR payload (`BB_HANDOVER|<exchangeId>|<pin>`),
     * returning null if [exchangeId] is invalid or [pin] is not a 4-digit code.
     */
    fun buildHandoverPayload(exchangeId: String, pin: String): String? {
        val cleanId = exchangeId.trim()
        val cleanPin = pin.trim()
        if (cleanId.isBlank() || cleanId.contains('|') || cleanId.any { it.isWhitespace() }) {
            return null
        }
        if (!PIN_REGEX.matches(cleanPin)) {
            return null
        }
        return "$HANDOVER_PAYLOAD_PREFIX|$cleanId|$cleanPin"
    }

    /**
     * Safely parses a scanned QR string into a [HandoverQrPayload], returning null if
     * the format, prefix, exchange ID, or 4-digit PIN fails validation.
     */
    fun parseHandoverPayload(rawPayload: String?): HandoverQrPayload? {
        val trimmed = rawPayload?.trim() ?: return null
        if (trimmed.isEmpty()) return null

        val parts = trimmed.split('|')
        if (parts.size != 3) return null
        if (parts[0] != HANDOVER_PAYLOAD_PREFIX) return null

        val exchangeId = parts[1]
        val pin = parts[2]
        if (exchangeId.isEmpty() || exchangeId.any { it.isWhitespace() }) return null
        if (!PIN_REGEX.matches(pin)) return null

        return HandoverQrPayload(exchangeId = exchangeId, pin = pin)
    }

    internal fun encodeQrMatrix(payload: String, size: Int = 400): BitMatrix {
        require(payload.isNotBlank()) { "QR payload must not be blank" }
        val safeSize = size.coerceAtLeast(128)
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1
        )
        return QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, safeSize, safeSize, hints)
    }

    /**
     * Generates a scannable ISO/IEC 18004 QR code bitmap encoding [payload].
     */
    fun generateHandoverQR(payload: String, size: Int = 400): Bitmap {
        val matrix = encodeQrMatrix(payload, size)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)

        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) QR_DARK_COLOR else QR_LIGHT_COLOR
            }
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }
}
