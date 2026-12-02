package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusRequestRepository
import com.borrowbuddy.app.model.GlanceRequest
import com.borrowbuddy.app.ui.HomeFragment
import com.borrowbuddy.app.util.TimeManagementHelper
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
            requests = listOf(older, duplicateOlder, newest, fulfilled),
            nowMillis = 10_000L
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
        val now = 10_000L

        val updatedExisting = GlanceRequest(id = "r2", item = "HDMI Cable Updated", state = "ACTIVE", createdAt = 3000L)
        val afterUpdate = CampusRequestRepository.upsertActiveRequest(existing, updatedExisting, now)
        assertEquals(listOf("r2", "r1"), afterUpdate.map { it.id })
        assertEquals("HDMI Cable Updated", afterUpdate.first().item)

        val brandNew = GlanceRequest(id = "r3", item = "Tripod Stand", state = "ACTIVE", createdAt = 6000L)
        val afterInsert = CampusRequestRepository.upsertActiveRequest(afterUpdate, brandNew, now)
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

    @Test
    fun testExpirationFiltering_respectsBoundariesAndAllExpirationHours() {
        val baseCreatedAt = 1733100000000L
        val hour = TimeManagementHelper.MILLIS_PER_HOUR

        val req6h = GlanceRequest(id = "r_6h", item = "Calculator", expirationHours = 6, state = "ACTIVE", createdAt = baseCreatedAt)
        val req12h = GlanceRequest(id = "r_12h", item = "Charger", expirationHours = 12, state = "ACTIVE", createdAt = baseCreatedAt)
        val req24h = GlanceRequest(id = "r_24h", item = "Lab Coat", expirationHours = 24, state = "ACTIVE", createdAt = baseCreatedAt)
        val req48h = GlanceRequest(id = "r_48h", item = "Arduino Kit", expirationHours = 48, state = "ACTIVE", createdAt = baseCreatedAt)

        assertEquals(baseCreatedAt + 6L * hour, CampusRequestRepository.calculateExpirationTimestampMillis(req6h))
        assertEquals(baseCreatedAt + 12L * hour, CampusRequestRepository.calculateExpirationTimestampMillis(req12h))
        assertEquals(baseCreatedAt + 24L * hour, CampusRequestRepository.calculateExpirationTimestampMillis(req24h))
        assertEquals(baseCreatedAt + 48L * hour, CampusRequestRepository.calculateExpirationTimestampMillis(req48h))

        val allFour = listOf(req6h, req12h, req24h, req48h)

        // 1ms before 6h expiration: all 4 remain active
        val justBefore6h = baseCreatedAt + 6L * hour - 1L
        assertFalse(CampusRequestRepository.isRequestExpired(req6h, justBefore6h))
        assertTrue(CampusRequestRepository.isRequestActive(req6h, justBefore6h))
        assertEquals(listOf("r_6h", "r_12h", "r_24h", "r_48h"), CampusRequestRepository.normalizeActiveRequests(allFour, justBefore6h).map { it.id })

        // Exactly at 6h expiration timestamp -> req6h is expired
        val exact6h = baseCreatedAt + 6L * hour
        assertTrue(CampusRequestRepository.isRequestExpired(req6h, exact6h))
        assertFalse(CampusRequestRepository.isRequestActive(req6h, exact6h))
        assertEquals(listOf("r_12h", "r_24h", "r_48h"), CampusRequestRepository.normalizeActiveRequests(allFour, exact6h).map { it.id })

        // Past 12h & exact 24h -> only req48h survives
        val exact24h = baseCreatedAt + 24L * hour
        assertTrue(CampusRequestRepository.isRequestExpired(req12h, exact24h))
        assertTrue(CampusRequestRepository.isRequestExpired(req24h, exact24h))
        assertFalse(CampusRequestRepository.isRequestExpired(req48h, exact24h))
        assertEquals(listOf("r_48h"), CampusRequestRepository.normalizeActiveRequests(allFour, exact24h).map { it.id })

        // Past 48h -> none active
        val after48h = baseCreatedAt + 48L * hour + 1_000L
        assertTrue(CampusRequestRepository.normalizeActiveRequests(allFour, after48h).isEmpty())
    }

    @Test
    fun testLegacyAndInvalidTimestamps_doNotUnexpectedlyDisappearOrOverflow() {
        val farFuture = 1800000000000L
        val missingCreated = GlanceRequest(id = "r_legacy_zero", item = "Book", state = "ACTIVE", expirationHours = 24, createdAt = 0L)
        val negativeCreated = GlanceRequest(id = "r_legacy_neg", item = "Adapter", state = "ACTIVE", expirationHours = 24, createdAt = -50L)
        val badHours = GlanceRequest(id = "r_bad_hours", item = "Scale", state = "ACTIVE", expirationHours = 0, createdAt = 1733100000000L)
        val overflowReq = GlanceRequest(id = "r_overflow", item = "Tripod", state = "ACTIVE", expirationHours = 48, createdAt = Long.MAX_VALUE - 1_000L)

        listOf(missingCreated, negativeCreated, badHours, overflowReq).forEach { req ->
            assertNull(CampusRequestRepository.calculateExpirationTimestampMillis(req))
            assertFalse("Expected $req not to be falsely expired", CampusRequestRepository.isRequestExpired(req, farFuture))
            assertTrue("Expected $req to remain active safely", CampusRequestRepository.isRequestActive(req, farFuture))
            assertNull("Expected no remaining-time label without valid expiry for $req", CampusRequestRepository.formatRemainingValidity(req, farFuture))
        }

        val normalized = CampusRequestRepository.normalizeActiveRequests(listOf(missingCreated), farFuture)
        assertEquals(listOf("r_legacy_zero"), normalized.map { it.id })
    }

    @Test
    fun testUpsertActiveRequest_doesNotReintroduceExpiredRequestAndPrunesExpiredCurrent() {
        val base = 1733100000000L
        val hour = TimeManagementHelper.MILLIS_PER_HOUR

        val activeReq = GlanceRequest(id = "r_active", item = "Calculator", expirationHours = 24, state = "ACTIVE", createdAt = base + 2L * hour)
        val expiringReq = GlanceRequest(id = "r_old", item = "Dongle", expirationHours = 6, state = "ACTIVE", createdAt = base)
        val expiredIncoming = GlanceRequest(id = "r_expired_in", item = "Old Notes", expirationHours = 6, state = "ACTIVE", createdAt = base)

        val nowAfter6h = base + 6L * hour + 1_000L
        val result = CampusRequestRepository.upsertActiveRequest(
            current = listOf(activeReq, expiringReq),
            incoming = expiredIncoming,
            nowMillis = nowAfter6h
        )
        assertEquals(listOf("r_active"), result.map { it.id })
    }

    @Test
    fun testExpirationDisplayAndTimingLine_neverShowNegativeOrMisleadingLabels() {
        val base = 1733100000000L
        val hour = TimeManagementHelper.MILLIS_PER_HOUR
        val min = TimeManagementHelper.MILLIS_PER_MINUTE

        val req = GlanceRequest(
            id = "r_disp",
            item = "USB-C Hub",
            neededBy = "Today, 4:00 PM",
            expirationHours = 6,
            state = "ACTIVE",
            createdAt = base
        )
        val expiresAt = base + 6L * hour

        assertEquals("Expires in 5h", CampusRequestRepository.formatRemainingValidity(req, expiresAt - 5L * hour))
        assertEquals("Expires in 30m", CampusRequestRepository.formatRemainingValidity(req, expiresAt - 30L * min))
        assertEquals(
            "Needed by Today, 4:00 PM • Expires in 5h",
            HomeFragment.buildGlanceTimingText(req, expiresAt - 5L * hour)
        )

        // Exactly at and past expiration: remaining validity is null, no negative countdown shown
        assertNull(CampusRequestRepository.formatRemainingValidity(req, expiresAt))
        assertNull(CampusRequestRepository.formatRemainingValidity(req, expiresAt + 2L * hour))
        assertEquals("Needed by Today, 4:00 PM", HomeFragment.buildGlanceTimingText(req, expiresAt + 2L * hour))

        // Legacy missing timestamp keeps Needed By without invented expiry
        val legacy = req.copy(createdAt = 0L)
        assertEquals("Needed by Today, 4:00 PM", HomeFragment.buildGlanceTimingText(legacy, base))
    }
}
