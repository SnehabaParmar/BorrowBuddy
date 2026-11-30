package com.borrowbuddy.app

import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.ui.HandoverVerificationResult
import com.borrowbuddy.app.ui.HandoverVerificationValidator
import com.borrowbuddy.app.ui.VerificationCaptureOutcome
import com.borrowbuddy.app.util.QRCodeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoverVerificationTest {

    @Test
    fun testIsValidAsciiPin_acceptsOnlyFourAsciiDigits() {
        assertTrue(HandoverVerificationValidator.isValidAsciiPin("0000"))
        assertTrue(HandoverVerificationValidator.isValidAsciiPin("4892"))
        assertTrue(HandoverVerificationValidator.isValidAsciiPin("9999"))

        assertFalse(HandoverVerificationValidator.isValidAsciiPin(null))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin(""))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin("   "))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin("123"))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin("12345"))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin("12a4"))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin("12 4"))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin("\u0661\u0662\u0663\u0664"))
        assertFalse(HandoverVerificationValidator.isValidAsciiPin("\u0967\u0968\u0969\u096A"))
    }

    @Test
    fun testValidateManualOtp_returnsCapturedResultOrClearError() {
        val valid = HandoverVerificationValidator.validateManualOtp(" 4892 ", "ex_100")
        assertTrue(valid is VerificationCaptureOutcome.Valid)
        assertEquals(
            HandoverVerificationResult(
                exchangeId = "ex_100",
                pin = "4892",
                method = HandoverVerificationMethod.MANUAL_OTP
            ),
            (valid as VerificationCaptureOutcome.Valid).result
        )

        val tooShort = HandoverVerificationValidator.validateManualOtp("489", "ex_100")
        assertTrue(tooShort is VerificationCaptureOutcome.Error)

        val nonAscii = HandoverVerificationValidator.validateManualOtp("\u0664\u0668\u0669\u0662", "ex_100")
        assertTrue(nonAscii is VerificationCaptureOutcome.Error)

        val empty = HandoverVerificationValidator.validateManualOtp("", "ex_100")
        assertTrue(empty is VerificationCaptureOutcome.Error)
    }

    @Test
    fun testValidateScannedQr_parsesStandardizedPayloadAndRejectsMalformedOrMismatched() {
        val encoded = QRCodeHelper.buildHandoverPayload("ex_100", "7420")
        val valid = HandoverVerificationValidator.validateScannedQr(encoded, expectedExchangeId = "ex_100")
        assertTrue(valid is VerificationCaptureOutcome.Valid)
        assertEquals(
            HandoverVerificationResult(
                exchangeId = "ex_100",
                pin = "7420",
                method = HandoverVerificationMethod.QR_SCAN
            ),
            (valid as VerificationCaptureOutcome.Valid).result
        )

        // Works without expectedExchangeId filter when general scan is used
        val validUnfiltered = HandoverVerificationValidator.validateScannedQr(encoded)
        assertTrue(validUnfiltered is VerificationCaptureOutcome.Valid)

        // Malformed QR payloads are rejected
        val malformedInputs = listOf(
            null,
            "",
            "BORROW_ex_100_Owner_7420",
            "BB_HANDOVER|ex_100",
            "BB_HANDOVER||7420",
            "BB_HANDOVER|ex_100|abcd",
            "https://example.com"
        )
        for (bad in malformedInputs) {
            val outcome = HandoverVerificationValidator.validateScannedQr(bad, "ex_100")
            assertTrue("Expected error for $bad", outcome is VerificationCaptureOutcome.Error)
        }

        // Valid QR for a different exchange must be rejected when expectedExchangeId is specified
        val otherExchangeQr = QRCodeHelper.buildHandoverPayload("ex_other", "7420")
        val mismatched = HandoverVerificationValidator.validateScannedQr(otherExchangeQr, expectedExchangeId = "ex_100")
        assertTrue(mismatched is VerificationCaptureOutcome.Error)
        assertTrue((mismatched as VerificationCaptureOutcome.Error).message.contains("different exchange"))
    }

    @Test
    fun testParseFragmentResult_preservesTargetAndRejectsInvalidOrMissingFields() {
        val qrParsed = HandoverVerificationValidator.parseFragmentResult(
            targetExchangeId = "ex_100",
            capturedExchangeId = "ex_100",
            rawPin = "4892",
            rawMethod = HandoverVerificationMethod.QR_SCAN.name
        )
        assertNotNull(qrParsed)
        assertEquals("ex_100", qrParsed!!.first)
        assertEquals(
            HandoverVerificationResult("ex_100", "4892", HandoverVerificationMethod.QR_SCAN),
            qrParsed.second
        )

        val manualParsed = HandoverVerificationValidator.parseFragmentResult(
            targetExchangeId = "ex_100",
            capturedExchangeId = "",
            rawPin = "0042",
            rawMethod = HandoverVerificationMethod.MANUAL_OTP.name
        )
        assertNotNull(manualParsed)
        assertEquals("ex_100", manualParsed!!.first)
        assertEquals(
            HandoverVerificationResult("ex_100", "0042", HandoverVerificationMethod.MANUAL_OTP),
            manualParsed.second
        )

        // Blank QR capturedExchangeId must be rejected
        assertNull(
            HandoverVerificationValidator.parseFragmentResult(
                targetExchangeId = "ex_100",
                capturedExchangeId = "",
                rawPin = "4892",
                rawMethod = HandoverVerificationMethod.QR_SCAN.name
            )
        )
        // Missing both target and captured ID rejected
        assertNull(
            HandoverVerificationValidator.parseFragmentResult(
                targetExchangeId = "",
                capturedExchangeId = "",
                rawPin = "4892",
                rawMethod = HandoverVerificationMethod.MANUAL_OTP.name
            )
        )
        // Malformed PIN or unknown method rejected
        assertNull(
            HandoverVerificationValidator.parseFragmentResult("ex_100", "ex_100", "12a4", "QR_SCAN")
        )
        assertNull(
            HandoverVerificationValidator.parseFragmentResult("ex_100", "ex_100", "4892", "UNKNOWN")
        )
    }

    @Test
    fun testExtractRawQrValue_handlesNullBlankAndDisplayFallback() {
        assertEquals(
            "BB_HANDOVER|ex_100|4892",
            HandoverVerificationValidator.extractRawQrValue("BB_HANDOVER|ex_100|4892", "ignored")
        )
        assertEquals(
            "BB_HANDOVER|ex_100|4892",
            HandoverVerificationValidator.extractRawQrValue(null, "BB_HANDOVER|ex_100|4892")
        )
        assertEquals(
            "BB_HANDOVER|ex_100|4892",
            HandoverVerificationValidator.extractRawQrValue("   ", "BB_HANDOVER|ex_100|4892")
        )
        assertNull(HandoverVerificationValidator.extractRawQrValue(null, null))
        assertNull(HandoverVerificationValidator.extractRawQrValue("", "   "))

        // Extracted null/blank value feeds cleanly into validateScannedQr without throwing
        val nullScanOutcome = HandoverVerificationValidator.validateScannedQr(
            HandoverVerificationValidator.extractRawQrValue(null, null),
            expectedExchangeId = "ex_100"
        )
        assertTrue(nullScanOutcome is VerificationCaptureOutcome.Error)
    }
}
