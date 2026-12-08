package com.borrowbuddy.app

import com.borrowbuddy.app.model.LegalDocument
import com.borrowbuddy.app.model.LegalDocumentType
import com.borrowbuddy.app.model.LegalDocuments
import com.borrowbuddy.app.model.LegalParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegalDocumentsTest {

    private fun LegalDocument.flattenText(): String {
        val parts = mutableListOf(title, version, effectiveDate, summary, footerNote, supportEmail)
        sections.forEach { section ->
            parts.add(section.heading)
            section.paragraphs.forEach { block ->
                when (block) {
                    is LegalParagraph.Subheading -> parts.add(block.text)
                    is LegalParagraph.Body -> parts.add(block.text)
                    is LegalParagraph.Bullet -> parts.add(block.text)
                }
            }
        }
        return parts.joinToString("\n")
    }

    @Test
    fun bothDocumentsShareCanonicalMetadataAndZeroPlaceholders() {
        val privacy = LegalDocuments.getDocument(LegalDocumentType.PRIVACY_POLICY)
        val terms = LegalDocuments.getDocument(LegalDocumentType.TERMS_AND_CONDITIONS)

        listOf(privacy, terms).forEach { doc ->
            assertEquals("1.0", doc.version)
            assertEquals("8 December 2026", doc.effectiveDate)
            assertEquals("customartistry12@gmail.com", doc.supportEmail)
            assertTrue(doc.sections.isNotEmpty())
            val fullText = doc.flattenText()
            assertFalse("Unexpected bracket placeholder in ${doc.title}", fullText.contains("["))
            assertFalse("Unexpected bracket placeholder in ${doc.title}", fullText.contains("]"))
            assertTrue(fullText.contains("customartistry12@gmail.com"))
        }
    }

    @Test
    fun privacyPolicyDisclosesImplementedArchitectureAndLimitationsAccurately() {
        val text = LegalDocuments.privacyPolicy().flattenText()

        // Required disclosures from Phase 1 audit
        assertTrue(text.contains("college or campus label", ignoreCase = true))
        assertTrue(text.contains("department", ignoreCase = true))
        assertTrue(text.contains("Glance", ignoreCase = true))
        assertTrue(text.contains("notifications", ignoreCase = true))
        assertTrue(text.contains("Firebase", ignoreCase = true))
        assertTrue(text.contains("Cloudinary", ignoreCase = true))
        assertTrue(text.contains("Google Play Services", ignoreCase = true))
        assertTrue(text.contains("SharedPreferences", ignoreCase = true))
        assertTrue(text.contains("foreground", ignoreCase = true))
        assertTrue(text.contains("not saved to Firestore", ignoreCase = true))
        assertTrue(text.contains("Self-service account or profile deletion is not currently available", ignoreCase = true))
        assertTrue(text.contains("without automated university domain or student-ID verification", ignoreCase = true))
    }

    @Test
    fun termsAndConditionsMatchWorkflowAndDoNotOverclaimUnbuiltFeatures() {
        val text = LegalDocuments.termsAndConditions().flattenText()

        assertTrue(text.contains("agreed borrowing duration", ignoreCase = true))
        assertTrue(text.contains("handover timestamp plus the agreed borrowing duration", ignoreCase = true))
        assertTrue(text.contains("QR-code and 4-digit PIN", ignoreCase = true))
        assertTrue(text.contains("Automated moderation, automated account suspension, persisted user-report queues, and enforced user-blocking workflows are not currently implemented", ignoreCase = true))
        assertTrue(text.contains("Does not verify user enrollment", ignoreCase = true))
        assertFalse(text.contains("requires the borrower to acknowledge", ignoreCase = true))
    }

    @Test
    fun resolveDocumentTypeFallsBackSafelyToPrivacyPolicy() {
        assertEquals(
            LegalDocumentType.PRIVACY_POLICY,
            LegalDocumentActivity.resolveDocumentType(null)
        )
        assertEquals(
            LegalDocumentType.PRIVACY_POLICY,
            LegalDocumentActivity.resolveDocumentType("unknown")
        )
        assertEquals(
            LegalDocumentType.TERMS_AND_CONDITIONS,
            LegalDocumentActivity.resolveDocumentType("terms_and_conditions")
        )
    }
}
