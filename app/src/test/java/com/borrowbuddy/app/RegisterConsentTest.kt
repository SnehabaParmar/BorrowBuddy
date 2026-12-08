package com.borrowbuddy.app

import com.borrowbuddy.app.model.LegalDocuments
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegisterConsentTest {

    @Test
    fun uncheckedConsentBlocksRegistrationWithClearMessage() {
        val error = RegisterActivity.validateConsentAccepted(false)
        assertNotNull(error)
        assertTrue(error!!.contains("Terms & Conditions"))
        assertTrue(error.contains("Privacy Policy"))
    }

    @Test
    fun checkedConsentPassesValidation() {
        assertNull(RegisterActivity.validateConsentAccepted(true))
    }

    @Test
    fun buildNewUserDocumentMapIncludesServerTimestampsVersionsAndNoSecrets() {
        val sentinelServerTs = FieldValue.serverTimestamp()
        val payload = RegisterActivity.buildNewUserDocumentMap(
            uid = "uid_123",
            fullName = "Priya Patel",
            email = "priya@example.edu",
            serverTimestampValue = sentinelServerTs
        )

        assertEquals("uid_123", payload["uid"])
        assertEquals("Priya Patel", payload["name"])
        assertEquals("priya@example.edu", payload["email"])
        assertEquals("", payload["profileImage"])
        assertEquals("active", payload["accountStatus"])
        assertEquals(sentinelServerTs, payload["createdAt"])

        assertEquals(true, payload["termsAccepted"])
        assertEquals(LegalDocuments.CURRENT_POLICY_VERSION, payload["termsPolicyVersion"])
        assertEquals(sentinelServerTs, payload["termsAcceptedAt"])

        assertEquals(true, payload["privacyPolicyAccepted"])
        assertEquals(LegalDocuments.CURRENT_POLICY_VERSION, payload["privacyPolicyVersion"])
        assertEquals(sentinelServerTs, payload["privacyPolicyAcceptedAt"])

        assertFalse(payload.containsKey("password"))
        assertFalse(payload.containsKey("confirmPassword"))
        assertFalse(payload.containsKey("pin"))
    }
}
