package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusRequestRepository
import com.borrowbuddy.app.model.GlanceRequest
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class CampusRequestRepositoryTest {

    @Test
    fun testMapToGlanceRequest_parsesRequestItemActivitySchema() {
        val now = 1732645000000L
        val data = hashMapOf<String, Any>(
            "name" to "Harsh",
            "location" to "Main Library",
            "item" to "Scientific Calculator",
            "avatarLetter" to "H",
            "description" to "Need for practical exam",
            "category" to "TECH",
            "quantity" to 2L,
            "neededBy" to "Today, 2:00 PM",
            "expirationHours" to 12L,
            "state" to "ACTIVE",
            "uid" to "uid_harsh",
            "createdAt" to now
        )

        val request = CampusRequestRepository.mapToGlanceRequest("req_doc_1", data)
        assertNotNull(request)
        assertEquals("req_doc_1", request?.id)
        assertEquals("Harsh", request?.name)
        assertEquals("Main Library", request?.location)
        assertEquals("Scientific Calculator", request?.item)
        assertEquals("H", request?.avatarLetter)
        assertEquals("Need for practical exam", request?.description)
        assertEquals("TECH", request?.category)
        assertEquals(2, request?.quantity)
        assertEquals("Today, 2:00 PM", request?.neededBy)
        assertEquals(12, request?.expirationHours)
        assertEquals("ACTIVE", request?.state)
        assertEquals(now, request?.createdAt)
        assertEquals("uid_harsh", request?.requesterUid)
    }

    @Test
    fun testMapToGlanceRequest_supportsPostRequestSchemaAndTimestamp() {
        val data = hashMapOf<String, Any>(
            "userName" to "Priya",
            "location" to "CS Lab 3",
            "item" to "Type-C Dongle",
            "uid" to "uid_priya",
            "quantity" to "3",
            "createdAt" to Timestamp(Date(1732646000000L))
        )

        val request = CampusRequestRepository.mapToGlanceRequest("req_doc_2", data)
        assertNotNull(request)
        assertEquals("Priya", request?.name)
        assertEquals("P", request?.avatarLetter)
        assertEquals("Type-C Dongle", request?.item)
        assertEquals("CS Lab 3", request?.location)
        assertEquals(3, request?.quantity)
        assertEquals("ACTIVE", request?.state)
        assertEquals(1732646000000L, request?.createdAt)
        assertEquals("uid_priya", request?.requesterUid)
    }

    @Test
    fun testMapToGlanceRequest_rejectsBlankItemOrBlankId() {
        val validMap = hashMapOf<String, Any>("item" to "Lab Coat")
        val blankItemMap = hashMapOf<String, Any>("item" to "   ")

        assertNull(CampusRequestRepository.mapToGlanceRequest("", validMap))
        assertNull(CampusRequestRepository.mapToGlanceRequest("doc_1", blankItemMap))
        assertNull(CampusRequestRepository.mapToGlanceRequest("doc_2", null))
    }

    @Test
    fun testNormalizeActiveRequests_filtersStateDeduplicatesAndSortsNewestFirst() {
        val older = GlanceRequest(id = "r1", item = "Calculator", state = "ACTIVE", createdAt = 1000L)
        val duplicateOlder = GlanceRequest(id = "r1", item = "Calculator Dup", state = "ACTIVE", createdAt = 1000L)
        val newest = GlanceRequest(id = "r2", item = "Arduino Kit", state = "ACTIVE", createdAt = 5000L)
        val fulfilled = GlanceRequest(id = "r3", item = "Lab Coat", state = "FULFILLED", createdAt = 9000L)

        val normalized = CampusRequestRepository.normalizeActiveRequests(
            listOf(older, duplicateOlder, newest, fulfilled)
        )

        assertEquals(listOf("r2", "r1"), normalized.map { it.id })
        assertEquals("Calculator", normalized[1].item)
    }

    @Test
    fun testUpsertActiveRequest_preventsDuplicatesAndOrdersNewestFirst() {
        val existing = listOf(
            GlanceRequest(id = "r2", item = "HDMI Cable", state = "ACTIVE", createdAt = 3000L),
            GlanceRequest(id = "r1", item = "Notes", state = "ACTIVE", createdAt = 1000L)
        )

        val updatedExisting = GlanceRequest(id = "r2", item = "HDMI Cable Updated", state = "ACTIVE", createdAt = 3000L)
        val afterUpdate = CampusRequestRepository.upsertActiveRequest(existing, updatedExisting)
        assertEquals(listOf("r2", "r1"), afterUpdate.map { it.id })
        assertEquals("HDMI Cable Updated", afterUpdate.first().item)

        val brandNew = GlanceRequest(id = "r3", item = "Tripod Stand", state = "ACTIVE", createdAt = 6000L)
        val afterInsert = CampusRequestRepository.upsertActiveRequest(afterUpdate, brandNew)
        assertEquals(listOf("r3", "r2", "r1"), afterInsert.map { it.id })
    }

    @Test
    fun testCreateRequest_requiresAuthAndReportsWriteResult() {
        var activeUid: String? = null
        var shouldFailWrite = false
        var writtenId: String? = null
        var writtenData: Map<String, Any>? = null

        val fakeBackend = object : CampusRequestRepository.RequestWriteBackend {
            override fun getCurrentUid(): String? = activeUid
            override fun allocateRequestId(): String = "req_generated_1"
            override fun writeRequest(
                requestId: String,
                data: Map<String, Any>,
                onSuccess: () -> Unit,
                onFailure: (Exception) -> Unit
            ) {
                writtenId = requestId
                writtenData = data
                if (shouldFailWrite) {
                    onFailure(IllegalStateException("PERMISSION_DENIED"))
                } else {
                    onSuccess()
                }
            }
        }

        // 1. Unauthenticated user must be rejected without writing
        var resultSuccess = true
        var resultError: String? = null
        CampusRequestRepository.createRequestForTesting(
            GlanceRequest(item = "Calculator", location = "Main Library"),
            fakeBackend
        ) { success, _, err ->
            resultSuccess = success
            resultError = err
        }
        assertFalse(resultSuccess)
        assertNotNull(resultError)
        assertNull(writtenId)

        // 2. Spoofed requesterUid must be rejected
        activeUid = "uid_real"
        CampusRequestRepository.createRequestForTesting(
            GlanceRequest(item = "Calculator", location = "Main Library", requesterUid = "uid_other"),
            fakeBackend
        ) { success, _, _ -> resultSuccess = success }
        assertFalse(resultSuccess)
        assertNull(writtenId)

        // 3. Firestore write failure must report false and error message
        shouldFailWrite = true
        CampusRequestRepository.createRequestForTesting(
            GlanceRequest(item = "Calculator", location = "Main Library", requesterUid = "uid_real"),
            fakeBackend
        ) { success, created, err ->
            resultSuccess = success
            resultError = err
            assertNull(created)
        }
        assertFalse(resultSuccess)
        assertEquals("PERMISSION_DENIED", resultError)

        // 4. Valid authenticated submission succeeds with allocated ID and UID
        shouldFailWrite = false
        var createdRequest: GlanceRequest? = null
        CampusRequestRepository.createRequestForTesting(
            GlanceRequest(id = "", name = "Harsh", item = "Calculator", location = "Main Library", requesterUid = "uid_real"),
            fakeBackend
        ) { success, created, err ->
            resultSuccess = success
            createdRequest = created
            resultError = err
        }
        assertTrue(resultSuccess)
        assertNull(resultError)
        assertEquals("req_generated_1", createdRequest?.id)
        assertEquals("uid_real", writtenData?.get("uid"))
        assertEquals("ACTIVE", writtenData?.get("state"))
    }
}
