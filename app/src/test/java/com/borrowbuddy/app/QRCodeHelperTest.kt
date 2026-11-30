package com.borrowbuddy.app

import com.borrowbuddy.app.util.HandoverQrPayload
import com.borrowbuddy.app.util.QRCodeHelper
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QRCodeHelperTest {

    @Test
    fun testBuildHandoverPayload_validInputs() {
        assertEquals(
            "BB_HANDOVER|ex_100|4892",
            QRCodeHelper.buildHandoverPayload("ex_100", "4892")
        )
        assertEquals(
            "BB_HANDOVER|ex_trimmed|0042",
            QRCodeHelper.buildHandoverPayload("  ex_trimmed ", " 0042 ")
        )
    }

    @Test
    fun testBuildHandoverPayload_rejectsInvalidInputs() {
        assertNull(QRCodeHelper.buildHandoverPayload("", "4892"))
        assertNull(QRCodeHelper.buildHandoverPayload("   ", "4892"))
        assertNull(QRCodeHelper.buildHandoverPayload("ex|100", "4892"))
        assertNull(QRCodeHelper.buildHandoverPayload("ex 100", "4892"))
        assertNull(QRCodeHelper.buildHandoverPayload("ex_100", ""))
        assertNull(QRCodeHelper.buildHandoverPayload("ex_100", "123"))
        assertNull(QRCodeHelper.buildHandoverPayload("ex_100", "12345"))
        assertNull(QRCodeHelper.buildHandoverPayload("ex_100", "12ab"))
        assertNull(QRCodeHelper.buildHandoverPayload("ex_100", "\u0661\u0662\u0663\u0664"))
    }

    @Test
    fun testParseHandoverPayload_validPayloads() {
        assertEquals(
            HandoverQrPayload(exchangeId = "ex_100", pin = "4892"),
            QRCodeHelper.parseHandoverPayload("BB_HANDOVER|ex_100|4892")
        )
        assertEquals(
            HandoverQrPayload(exchangeId = "ex_001-abc", pin = "0007"),
            QRCodeHelper.parseHandoverPayload("  BB_HANDOVER|ex_001-abc|0007\n")
        )
    }

    @Test
    fun testParseHandoverPayload_rejectsMalformedPayloads() {
        val malformed = listOf(
            null,
            "",
            "   ",
            "BORROW_ex_100_Priya_4892",
            "bb_handover|ex_100|4892",
            "BB_RETURN|ex_100|4892",
            "BB_HANDOVER|ex_100",
            "BB_HANDOVER|ex_100|4892|extra",
            "BB_HANDOVER||4892",
            "BB_HANDOVER|ex 100|4892",
            "BB_HANDOVER|ex_100|",
            "BB_HANDOVER|ex_100|123",
            "BB_HANDOVER|ex_100|12345",
            "BB_HANDOVER|ex_100|abcd",
            "https://borrowbuddy.app/ex_100"
        )
        for (raw in malformed) {
            assertNull("Expected null for malformed payload: $raw", QRCodeHelper.parseHandoverPayload(raw))
        }
    }

    @Test
    fun testEncodeQrMatrix_generatesDecodableStandardQrCode() {
        val payload = QRCodeHelper.buildHandoverPayload("ex_firebase_99", "7420")
        assertNotNull(payload)

        val matrix = QRCodeHelper.encodeQrMatrix(payload!!, size = 300)
        assertTrue(matrix.width >= 128)
        assertEquals(matrix.width, matrix.height)

        val pixels = IntArray(matrix.width * matrix.height) { idx ->
            val x = idx % matrix.width
            val y = idx / matrix.width
            if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val source = RGBLuminanceSource(matrix.width, matrix.height, pixels)
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)))

        assertEquals(payload, decoded.text)
        assertEquals(
            HandoverQrPayload("ex_firebase_99", "7420"),
            QRCodeHelper.parseHandoverPayload(decoded.text)
        )

        val otherMatrix = QRCodeHelper.encodeQrMatrix(
            QRCodeHelper.buildHandoverPayload("ex_firebase_99", "1234")!!,
            size = 300
        )
        assertNotEquals(matrix, otherMatrix)
    }
}
