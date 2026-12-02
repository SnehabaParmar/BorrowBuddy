package com.borrowbuddy.app

import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.model.NotificationItem
import com.borrowbuddy.app.model.NotificationRepository
import com.borrowbuddy.app.model.NotificationType
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class NotificationRepositoryTest {

    private val sampleExchange = ExchangeItem(
        id = "ex_100",
        itemId = "item_calc",
        exchangeCode = "#EX-1234",
        type = ExchangeType.BORROW,
        title = "Scientific Calculator",
        category = "TECH",
        ownerName = "Priya",
        ownerUid = "uid_owner",
        borrowerName = "Harsh",
        borrowerUid = "uid_borrower",
        pickupSpot = "Main Library",
        duration = "2 Days",
        requestDate = "Today",
        expectedReturnDate = "Tomorrow, 5:00 PM",
        status = ExchangeStatus.AWAITING_RESPONSE
    )

    @Test
    fun testBuildNotificationDocumentId_isDeterministicPerTransition() {
        val id1 = NotificationRepository.buildNotificationDocumentId("ex_100", ExchangeStatus.HANDOVER_PENDING)
        val id2 = NotificationRepository.buildNotificationDocumentId("ex_100", ExchangeStatus.HANDOVER_PENDING)
        val id3 = NotificationRepository.buildNotificationDocumentId("ex_100", ExchangeStatus.COMPLETED)

        assertEquals(id1, id2)
        assertEquals("notif_ex_100_HANDOVER_PENDING", id1)
        assertEquals("notif_ex_100_COMPLETED", id3)
    }

    @Test
    fun testBuildExchangeNotificationPayload_allStatusTransitions() {
        val pending = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.AWAITING_RESPONSE, "uid_borrower", 1000L
        )
        assertEquals("uid_owner", pending?.second?.get("recipientUid"))
        assertEquals(NotificationType.BORROW_REQUEST_RECEIVED.name, pending?.second?.get("type"))
        assertEquals("INCOMING", pending?.second?.get("targetCategory"))
        assertEquals(false, pending?.second?.get("isRead"))

        val accepted = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.HANDOVER_PENDING, "uid_owner", 2000L
        )
        assertEquals("uid_borrower", accepted?.second?.get("recipientUid"))
        assertEquals(NotificationType.REQUEST_ACCEPTED.name, accepted?.second?.get("type"))
        assertEquals("ACTIVE", accepted?.second?.get("targetCategory"))
        assertEquals(ExchangeType.BORROW.name, accepted?.second?.get("targetExchangeType"))

        val declined = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.DECLINED, "uid_owner", 3000L
        )
        assertEquals("uid_borrower", declined?.second?.get("recipientUid"))
        assertEquals(NotificationType.REQUEST_DECLINED.name, declined?.second?.get("type"))
        assertEquals("HISTORY", declined?.second?.get("targetCategory"))

        val cancelled = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.CANCELLED, "uid_borrower", 4000L
        )
        assertEquals("uid_owner", cancelled?.second?.get("recipientUid"))
        assertEquals(ExchangeType.LEND.name, cancelled?.second?.get("targetExchangeType"))
        assertEquals("HISTORY", cancelled?.second?.get("targetCategory"))

        val handoverByOwner = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.BORROWED, "uid_owner", 5000L
        )
        assertEquals("uid_borrower", handoverByOwner?.second?.get("recipientUid"))

        val handoverByBorrower = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.BORROWED, "uid_borrower", 5500L
        )
        assertEquals("uid_owner", handoverByBorrower?.second?.get("recipientUid"))

        val returnInit = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.RETURN_PENDING, "uid_borrower", 6000L
        )
        assertEquals("uid_owner", returnInit?.second?.get("recipientUid"))
        assertEquals(NotificationType.RETURN_UPDATE.name, returnInit?.second?.get("type"))

        val completed = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.COMPLETED, "uid_owner", 7000L
        )
        assertEquals("uid_borrower", completed?.second?.get("recipientUid"))
        assertEquals("HISTORY", completed?.second?.get("targetCategory"))
    }

    @Test
    fun testMapToNotificationItem_parsesAndFiltersRecipient() {
        val data = hashMapOf<String, Any>(
            "recipientUid" to "uid_borrower",
            "senderUid" to "uid_owner",
            "type" to "REQUEST_ACCEPTED",
            "title" to "Borrow Request Accepted",
            "description" to "Priya accepted your request",
            "dateDisplay" to "27 Nov, 2:00 PM",
            "category" to "TECH",
            "isRead" to false,
            "targetTab" to 3L,
            "targetCategory" to "ACTIVE",
            "targetExchangeType" to "BORROW",
            "timestamp" to Timestamp(Date(1732701000000L))
        )

        val item = NotificationRepository.mapToNotificationItem("notif_ex_100_HANDOVER_PENDING", data, "uid_borrower")
        assertNotNull(item)
        assertEquals(NotificationType.REQUEST_ACCEPTED, item?.type)
        assertEquals("Borrow Request Accepted", item?.title)
        assertFalse(item!!.isRead)
        assertEquals("ACTIVE", item.targetCategory)
        assertEquals(ExchangeType.BORROW, item.targetExchangeType)
        assertEquals(1732701000000L, item.timestamp)

        // Mismatched recipient must be filtered out
        assertNull(NotificationRepository.mapToNotificationItem("notif_ex_100_HANDOVER_PENDING", data, "uid_other"))
        assertNull(NotificationRepository.mapToNotificationItem("", data, "uid_borrower"))
    }

    @Test
    fun testNormalizeNotifications_deduplicatesAndOrdersDescending() {
        val old = NotificationItem(
            id = "n1",
            type = NotificationType.BORROW_REQUEST_RECEIVED,
            title = "Older",
            description = "",
            dateDisplay = "Yesterday",
            timestamp = 1000L,
            category = "TECH",
            isRead = false
        )
        val dup = old.copy(title = "Duplicate Older")
        val newer = old.copy(id = "n2", title = "Newer", timestamp = 5000L, isRead = true)

        val normalized = NotificationRepository.normalizeNotifications(listOf(old, dup, newer))
        assertEquals(listOf("n2", "n1"), normalized.map { it.id })
        assertEquals(1, normalized.count { !it.isRead })
    }

    @Test
    fun testPublishExchangeNotification_errorHandlingAndDuplicates() {
        NotificationRepository.resetPublishCacheForTesting()
        var callCount = 0
        var nextOutcome = NotificationRepository.PublishOutcome.TRANSIENT_ERROR
        var nextErrorCode: String? = "UNAVAILABLE"
        var nextThrowable: Throwable? = null
        val loggedErrors = mutableListOf<String>()

        val fakeBackend = object : NotificationRepository.NotificationPublishBackend {
            override fun createNotification(
                docId: String,
                payload: Map<String, Any>,
                onComplete: (NotificationRepository.PublishOutcome, String?, Throwable?) -> Unit
            ) {
                callCount++
                onComplete(nextOutcome, nextErrorCode, nextThrowable)
            }
        }

        val logger: (String, Throwable?) -> Unit = { msg, _ ->
            loggedErrors.add(msg)
        }

        // 1. Transient error removes docId from cache so a subsequent retry is allowed
        NotificationRepository.publishExchangeNotificationForTesting(
            sampleExchange, ExchangeStatus.HANDOVER_PENDING, "uid_owner", fakeBackend, logger
        )
        assertEquals(1, callCount)
        assertTrue(loggedErrors.isEmpty())

        // 2. Retry succeeds and suppresses subsequent duplicate emits for same deterministic doc ID
        nextOutcome = NotificationRepository.PublishOutcome.SUCCESS
        nextErrorCode = null
        NotificationRepository.publishExchangeNotificationForTesting(
            sampleExchange, ExchangeStatus.HANDOVER_PENDING, "uid_owner", fakeBackend, logger
        )
        NotificationRepository.publishExchangeNotificationForTesting(
            sampleExchange, ExchangeStatus.HANDOVER_PENDING, "uid_owner", fakeBackend, logger
        )
        assertEquals(2, callCount)
        assertTrue(loggedErrors.isEmpty())

        // 3. ALREADY_EXISTS is treated as a harmless duplicate (no error logged, stays suppressed)
        nextOutcome = NotificationRepository.PublishOutcome.ALREADY_EXISTS_IGNORED
        nextErrorCode = "ALREADY_EXISTS"
        NotificationRepository.publishExchangeNotificationForTesting(
            sampleExchange, ExchangeStatus.BORROWED, "uid_owner", fakeBackend, logger
        )
        NotificationRepository.publishExchangeNotificationForTesting(
            sampleExchange, ExchangeStatus.BORROWED, "uid_owner", fakeBackend, logger
        )
        assertEquals(3, callCount)
        assertTrue(loggedErrors.isEmpty())

        // 4. PERMISSION_DENIED is NOT silently suppressed: logs exchangeId, notificationId, and error code
        nextOutcome = NotificationRepository.PublishOutcome.PERMISSION_DENIED
        nextErrorCode = "PERMISSION_DENIED"
        nextThrowable = SecurityException("Missing or insufficient permissions")
        NotificationRepository.publishExchangeNotificationForTesting(
            sampleExchange, ExchangeStatus.DECLINED, "uid_owner", fakeBackend, logger
        )
        assertEquals(4, callCount)
        assertEquals(1, loggedErrors.size)
        val logged = loggedErrors.single()
        assertTrue("Expected exchangeId in log: $logged", logged.contains("ex_100"))
        assertTrue("Expected notificationId in log: $logged", logged.contains("notif_ex_100_DECLINED"))
        assertTrue("Expected error code in log: $logged", logged.contains("PERMISSION_DENIED"))

        NotificationRepository.resetPublishCacheForTesting()
    }

    @Test
    fun testClassifyPublishErrorCode_distinguishesDuplicatePermissionAndTransient() {
        val alreadyExists = NotificationRepository.classifyPublishErrorCode("ALREADY_EXISTS")
        assertEquals(NotificationRepository.PublishOutcome.ALREADY_EXISTS_IGNORED, alreadyExists.first)
        assertEquals("ALREADY_EXISTS", alreadyExists.second)

        val permissionDenied = NotificationRepository.classifyPublishErrorCode("PERMISSION_DENIED")
        assertEquals(NotificationRepository.PublishOutcome.PERMISSION_DENIED, permissionDenied.first)
        assertEquals("PERMISSION_DENIED", permissionDenied.second)

        val unavailable = NotificationRepository.classifyPublishErrorCode("UNAVAILABLE")
        assertEquals(NotificationRepository.PublishOutcome.TRANSIENT_ERROR, unavailable.first)
        assertEquals("UNAVAILABLE", unavailable.second)

        val generic = NotificationRepository.classifyPublishErrorCode(null, "IllegalStateException")
        assertEquals(NotificationRepository.PublishOutcome.TRANSIENT_ERROR, generic.first)
        assertEquals("IllegalStateException", generic.second)
    }

    @Test
    fun testStartListening_clearsFailedListenerAndRecoversOnSubsequentCall() {
        NotificationRepository.resetSessionForTesting()
        var attachCount = 0
        var removeCount = 0
        var emitNotifications: ((List<NotificationItem>) -> Unit)? = null
        var emitError: ((Exception) -> Unit)? = null
        val loggedErrors = mutableListOf<String>()
        var changeEvents = 0
        val listener: () -> Unit = { changeEvents++ }
        NotificationRepository.registerListener(listener)

        val backend = object : NotificationRepository.NotificationListenBackend {
            override fun getCurrentUid(): String = "uid_user_1"
            override fun attachListener(
                uid: String,
                onNotifications: (List<NotificationItem>) -> Unit,
                onError: (Exception) -> Unit
            ): com.google.firebase.firestore.ListenerRegistration {
                attachCount++
                emitNotifications = onNotifications
                emitError = onError
                return com.google.firebase.firestore.ListenerRegistration { removeCount++ }
            }
        }
        val logger: (String, Throwable?) -> Unit = { msg, _ -> loggedErrors.add(msg) }

        try {
            NotificationRepository.startListeningForTesting(backend, logger)
            assertEquals(1, attachCount)
            assertTrue(NotificationRepository.hasActiveListenerForTesting())
            assertEquals("uid_user_1", NotificationRepository.getListeningUidForTesting())

            // Duplicate startListening while healthy should be a no-op
            NotificationRepository.startListeningForTesting(backend, logger)
            assertEquals(1, attachCount)

            // Deliver initial notification
            val notif1 = NotificationItem(
                id = "notif_1",
                type = NotificationType.BORROW_REQUEST_RECEIVED,
                title = "New Borrow Request",
                description = "Harsh requested Calculator",
                dateDisplay = "Just now",
                timestamp = 1000L,
                category = "TECH",
                isRead = false
            )
            emitNotifications?.invoke(listOf(notif1))
            val eventsBeforeError = changeEvents

            // Simulate Firestore listener failure -> error logged, registration cleared for recovery
            emitError?.invoke(IllegalStateException("Stream terminated"))
            assertEquals(1, loggedErrors.size)
            assertTrue(loggedErrors.single().contains("uid_user_1"))
            assertEquals(1, removeCount)
            assertFalse(NotificationRepository.hasActiveListenerForTesting())
            assertNull(NotificationRepository.getListeningUidForTesting())

            // Subsequent lifecycle startListening() attaches a fresh listener and delivers new items
            NotificationRepository.startListeningForTesting(backend, logger)
            assertEquals(2, attachCount)
            assertTrue(NotificationRepository.hasActiveListenerForTesting())
            assertEquals("uid_user_1", NotificationRepository.getListeningUidForTesting())

            val notif2 = notif1.copy(id = "notif_2", title = "Accepted", timestamp = 2000L)
            emitNotifications?.invoke(listOf(notif1, notif2))
            assertTrue(changeEvents > eventsBeforeError)
        } finally {
            NotificationRepository.unregisterListener(listener)
            NotificationRepository.resetSessionForTesting()
        }
    }

    @Test
    fun testStartListening_staleListenerCallbackDoesNotClearNewAccountListener() {
        NotificationRepository.resetSessionForTesting()
        var activeUid = "uid_account_a"
        val errorCallbacks = mutableMapOf<String, (Exception) -> Unit>()
        val dataCallbacks = mutableMapOf<String, (List<NotificationItem>) -> Unit>()
        val removedUids = mutableListOf<String>()

        val backend = object : NotificationRepository.NotificationListenBackend {
            override fun getCurrentUid(): String = activeUid
            override fun attachListener(
                uid: String,
                onNotifications: (List<NotificationItem>) -> Unit,
                onError: (Exception) -> Unit
            ): com.google.firebase.firestore.ListenerRegistration {
                dataCallbacks[uid] = onNotifications
                errorCallbacks[uid] = onError
                return com.google.firebase.firestore.ListenerRegistration { removedUids.add(uid) }
            }
        }

        try {
            // Attach listener for Account A
            NotificationRepository.startListeningForTesting(backend)
            assertEquals("uid_account_a", NotificationRepository.getListeningUidForTesting())

            // Switch to Account B
            activeUid = "uid_account_b"
            NotificationRepository.startListeningForTesting(backend)
            assertEquals("uid_account_b", NotificationRepository.getListeningUidForTesting())
            assertTrue(NotificationRepository.hasActiveListenerForTesting())
            assertEquals(listOf("uid_account_a"), removedUids)

            // Delayed error from Account A's stale listener must NOT clear Account B's active listener
            errorCallbacks["uid_account_a"]?.invoke(IllegalStateException("Stale permission denied"))
            assertEquals("uid_account_b", NotificationRepository.getListeningUidForTesting())
            assertTrue(NotificationRepository.hasActiveListenerForTesting())
            assertEquals(listOf("uid_account_a"), removedUids)
        } finally {
            NotificationRepository.resetSessionForTesting()
        }
    }

    @Test
    fun testCompletedPayloads_generateBothNonCollidingNotificationsAndPreserveSecurityGuards() {
        val borrowerDocId = NotificationRepository.buildNotificationDocumentId("ex_100", ExchangeStatus.COMPLETED)
        val ownerDocId = NotificationRepository.buildOwnerCompletionNotificationDocumentId("ex_100")

        // Deterministic, distinct, backward-compatible document IDs
        assertEquals("notif_ex_100_COMPLETED", borrowerDocId)
        assertEquals("notif_ex_100_COMPLETED_OWNER", ownerDocId)
        assertEquals(ownerDocId, NotificationRepository.buildOwnerCompletionNotificationDocumentId("ex_100"))
        assertFalse(borrowerDocId == ownerDocId)

        // Existing single-payload helper stays backward-compatible for borrower notification
        val legacyBorrower = NotificationRepository.buildExchangeNotificationPayload(
            sampleExchange, ExchangeStatus.COMPLETED, "uid_owner", 7000L
        )
        assertNotNull(legacyBorrower)
        assertEquals(borrowerDocId, legacyBorrower!!.first)
        assertEquals("uid_borrower", legacyBorrower.second["recipientUid"])
        assertEquals("Item Returned Successfully", legacyBorrower.second["title"])
        assertEquals(ExchangeType.BORROW.name, legacyBorrower.second["targetExchangeType"])
        assertEquals("HISTORY", legacyBorrower.second["targetCategory"])

        // COMPLETED by owner produces both borrower and owner completion notifications
        val payloads = NotificationRepository.buildExchangeNotificationPayloads(
            sampleExchange, ExchangeStatus.COMPLETED, "uid_owner", 7000L
        )
        assertEquals(2, payloads.size)

        val borrowerEntry = payloads[0]
        assertEquals(borrowerDocId, borrowerEntry.first)
        assertEquals("uid_borrower", borrowerEntry.second["recipientUid"])
        assertEquals("uid_owner", borrowerEntry.second["senderUid"])
        assertEquals(NotificationType.RETURN_UPDATE.name, borrowerEntry.second["type"])
        assertEquals("Item Returned Successfully", borrowerEntry.second["title"])
        assertEquals(ExchangeType.BORROW.name, borrowerEntry.second["targetExchangeType"])
        assertEquals("HISTORY", borrowerEntry.second["targetCategory"])
        assertEquals(false, borrowerEntry.second["isRead"])

        val ownerEntry = payloads[1]
        assertEquals(ownerDocId, ownerEntry.first)
        assertEquals("uid_owner", ownerEntry.second["recipientUid"])
        assertEquals("uid_owner", ownerEntry.second["senderUid"])
        assertEquals(NotificationType.RETURN_UPDATE.name, ownerEntry.second["type"])
        assertEquals("Lend Completed", ownerEntry.second["title"])
        assertEquals(ExchangeType.LEND.name, ownerEntry.second["targetExchangeType"])
        assertEquals("HISTORY", ownerEntry.second["targetCategory"])
        assertEquals(false, ownerEntry.second["isRead"])

        // Existing self-notification protection remains strict for non-owners and other statuses
        assertTrue(
            NotificationRepository.buildExchangeNotificationPayloads(
                sampleExchange, ExchangeStatus.COMPLETED, "uid_borrower", 7000L
            ).isEmpty()
        )
        assertTrue(
            NotificationRepository.buildExchangeNotificationPayloads(
                sampleExchange, ExchangeStatus.HANDOVER_PENDING, "uid_borrower", 7000L
            ).isEmpty()
        )
        assertTrue(
            NotificationRepository.buildExchangeNotificationPayloads(
                sampleExchange, ExchangeStatus.RETURN_PENDING, "uid_owner", 7000L
            ).isEmpty()
        )
        val selfExchange = sampleExchange.copy(borrowerUid = "uid_owner")
        assertTrue(
            NotificationRepository.buildExchangeNotificationPayloads(
                selfExchange, ExchangeStatus.COMPLETED, "uid_owner", 7000L
            ).isEmpty()
        )

        // Non-COMPLETED statuses emit only their single expected notification
        val acceptedPayloads = NotificationRepository.buildExchangeNotificationPayloads(
            sampleExchange, ExchangeStatus.HANDOVER_PENDING, "uid_owner", 2000L
        )
        assertEquals(1, acceptedPayloads.size)
        assertEquals("notif_ex_100_HANDOVER_PENDING", acceptedPayloads.single().first)
    }

    @Test
    fun testPublishExchangeNotification_completedPublishesBothAndHandlesErrorsIndependently() {
        NotificationRepository.resetPublishCacheForTesting()
        val published = mutableListOf<Pair<String, Map<String, Any>>>()
        val loggedErrors = mutableListOf<String>()
        var failOwnerTransientOnce = true

        val backend = object : NotificationRepository.NotificationPublishBackend {
            override fun createNotification(
                docId: String,
                payload: Map<String, Any>,
                onComplete: (NotificationRepository.PublishOutcome, String?, Throwable?) -> Unit
            ) {
                published.add(docId to payload)
                if (docId.endsWith("_OWNER") && failOwnerTransientOnce) {
                    failOwnerTransientOnce = false
                    onComplete(NotificationRepository.PublishOutcome.TRANSIENT_ERROR, "UNAVAILABLE", null)
                } else {
                    onComplete(NotificationRepository.PublishOutcome.SUCCESS, null, null)
                }
            }
        }
        val logger: (String, Throwable?) -> Unit = { msg, _ -> loggedErrors.add(msg) }

        try {
            NotificationRepository.publishExchangeNotificationForTesting(
                sampleExchange, ExchangeStatus.COMPLETED, "uid_owner", backend, logger
            )
            assertEquals(
                listOf("notif_ex_100_COMPLETED", "notif_ex_100_COMPLETED_OWNER"),
                published.map { it.first }
            )
            assertTrue(loggedErrors.isEmpty())

            // Retrying after owner transient failure must only re-publish the owner doc, not borrower doc
            NotificationRepository.publishExchangeNotificationForTesting(
                sampleExchange, ExchangeStatus.COMPLETED, "uid_owner", backend, logger
            )
            assertEquals(
                listOf(
                    "notif_ex_100_COMPLETED",
                    "notif_ex_100_COMPLETED_OWNER",
                    "notif_ex_100_COMPLETED_OWNER"
                ),
                published.map { it.first }
            )

            // Subsequent duplicate emit suppresses both
            NotificationRepository.publishExchangeNotificationForTesting(
                sampleExchange, ExchangeStatus.COMPLETED, "uid_owner", backend, logger
            )
            assertEquals(3, published.size)

            // Verify PERMISSION_DENIED on COMPLETED still logs both doc IDs clearly if denied
            NotificationRepository.resetPublishCacheForTesting()
            val deniedBackend = object : NotificationRepository.NotificationPublishBackend {
                override fun createNotification(
                    docId: String,
                    payload: Map<String, Any>,
                    onComplete: (NotificationRepository.PublishOutcome, String?, Throwable?) -> Unit
                ) {
                    onComplete(
                        NotificationRepository.PublishOutcome.PERMISSION_DENIED,
                        "PERMISSION_DENIED",
                        SecurityException("Denied")
                    )
                }
            }
            NotificationRepository.publishExchangeNotificationForTesting(
                sampleExchange, ExchangeStatus.COMPLETED, "uid_owner", deniedBackend, logger
            )
            assertEquals(2, loggedErrors.size)
            assertTrue(loggedErrors.any { it.contains("notif_ex_100_COMPLETED") && it.contains("PERMISSION_DENIED") })
            assertTrue(loggedErrors.any { it.contains("notif_ex_100_COMPLETED_OWNER") && it.contains("PERMISSION_DENIED") })
        } finally {
            NotificationRepository.resetPublishCacheForTesting()
        }
    }

    @Test
    fun testBuildExchangeNotificationPayload_borrowedUsesComputedDeadlineAndAvoidsToday5Pm() {
        val zone = java.time.ZoneId.systemDefault()
        val handoverAt = java.time.ZonedDateTime.of(2026, 12, 2, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val durationMillis = 4L * com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_HOUR
        val expectedFormattedDue = com.borrowbuddy.app.util.TimeManagementHelper.formatDateTime(
            handoverAt + durationMillis,
            zone,
            java.util.Locale.US
        )

        val newBorrowed = sampleExchange.copy(
            status = ExchangeStatus.BORROWED,
            expectedReturnDate = "Within 4 hours of pickup",
            requestedDurationMillis = durationMillis,
            updatedAtMillis = handoverAt
        )
        val newPayload = NotificationRepository.buildExchangeNotificationPayload(
            exchange = newBorrowed,
            newStatus = ExchangeStatus.BORROWED,
            actorUid = "uid_owner",
            timestampMillis = handoverAt
        )
        assertNotNull(newPayload)
        val newDesc = newPayload!!.second["description"] as String
        assertTrue(newDesc.contains("Due $expectedFormattedDue"))
        assertFalse(newDesc.contains("Today, 5:00 PM"))

        val legacyBorrowed = sampleExchange.copy(
            status = ExchangeStatus.BORROWED,
            expectedReturnDate = "Today, 5:00 PM",
            requestedDurationMillis = null,
            updatedAtMillis = handoverAt
        )
        val legacyPayload = NotificationRepository.buildExchangeNotificationPayload(
            exchange = legacyBorrowed,
            newStatus = ExchangeStatus.BORROWED,
            actorUid = "uid_owner",
            timestampMillis = handoverAt
        )
        assertNotNull(legacyPayload)
        val legacyDesc = legacyPayload!!.second["description"] as String
        assertFalse(legacyDesc.contains("Today, 5:00 PM"))
        assertEquals("You collected \"Scientific Calculator\" from Priya.", legacyDesc)
    }
}
