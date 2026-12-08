package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.ui.HandoverVerificationResult
import com.borrowbuddy.app.util.TimeManagementHelper
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Date

class ExchangeRepositoryTest {

    @Before
    fun setUp() {
        // Any setup if required
    }

    @Test
    fun testInitialExchangesExist() {
        val all = ExchangeRepository.getAll()
        assertTrue("Repository should have initial seeded exchange items", all.isNotEmpty())
        
        val borrowItems = ExchangeRepository.getBorrowItems()
        val lendItems = ExchangeRepository.getLendItems()
        assertTrue("Should have borrow items", borrowItems.isNotEmpty())
        assertTrue("Should have lend items", lendItems.isNotEmpty())
        assertEquals(all.size, borrowItems.size + lendItems.size)
    }

    @Test
    fun testFindByIdReturnsCorrectItem() {
        val all = ExchangeRepository.getAll()
        val first = all.first()
        val found = ExchangeRepository.findById(first.id)
        assertNotNull(found)
        assertEquals(first.title, found?.title)
        assertEquals(first.exchangeCode, found?.exchangeCode)
    }

    @Test
    fun testFindByIdWithUnknownIdReturnsNull() {
        val found = ExchangeRepository.findById("non_existent_id_99999")
        assertNull(found)
    }

    @Test
    fun testStateTransitions_acceptRequest() {
        // Find an incoming request
        val incoming = ExchangeRepository.getLendItems().firstOrNull { it.status == ExchangeStatus.AWAITING_RESPONSE }
        assertNotNull("Should have an incoming request to test", incoming)
        val id = incoming!!.id

        ExchangeRepository.acceptRequest(id)
        val updated = ExchangeRepository.findById(id)
        assertNotNull(updated)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, updated?.status)
        assertEquals(3, updated?.currentStepIndex)
    }

    @Test
    fun testStateTransitions_declineRequest() {
        // Create a temporary borrow request to test declining
        val testItem = CampusItem(
            id = "test_item_decline",
            title = "Test Item for Decline",
            category = "TECH",
            pickupSpot = "Main Library"
        )
        val newExchange = ExchangeRepository.addBorrowRequest(
            item = testItem,
            returnTime = "Tomorrow, 5:00 PM",
            borrowerNote = "Testing decline",
            pin = "1234"
        )

        ExchangeRepository.declineRequest(newExchange.id)
        val updated = ExchangeRepository.findById(newExchange.id)
        assertNotNull(updated)
        assertEquals(ExchangeStatus.DECLINED, updated?.status)
    }

    @Test
    fun testStateTransitions_fullLifecycle_HandoverToComplete() {
        // Create an item and walk through lifecycle: AWAITING -> HANDOVER_PENDING -> BORROWED -> RETURN_PENDING -> COMPLETED
        val testItem = CampusItem(
            id = "test_item_lifecycle",
            title = "Test Lifecycle Book",
            category = "BOOKS",
            pickupSpot = "IT Block Entrance"
        )
        val exchange = ExchangeRepository.addBorrowRequest(
            item = testItem,
            returnTime = "Tomorrow, 2:00 PM",
            borrowerNote = "Lifecycle test",
            pin = "4321"
        )
        val id = exchange.id

        // 1. Accept -> HANDOVER_PENDING
        ExchangeRepository.acceptRequest(id)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(id)?.status)
        assertEquals(3, ExchangeRepository.findById(id)?.currentStepIndex)

        // 2. Confirm Handover -> BORROWED (requires verified PIN)
        var handoverSuccess = false
        ExchangeRepository.confirmHandoverWithVerification(
            exchangeId = id,
            enteredPin = "4321",
            verificationMethod = HandoverVerificationMethod.QR_SCAN
        ) { success, _ -> handoverSuccess = success }
        assertTrue(handoverSuccess)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.findById(id)?.status)
        assertEquals(4, ExchangeRepository.findById(id)?.currentStepIndex)

        // 3. Initiate Return -> RETURN_PENDING
        ExchangeRepository.initiateReturn(id)
        assertEquals(ExchangeStatus.RETURN_PENDING, ExchangeRepository.findById(id)?.status)
        assertEquals(5, ExchangeRepository.findById(id)?.currentStepIndex)

        // 4. Confirm Return -> COMPLETED
        ExchangeRepository.confirmReturn(id)
        assertEquals(ExchangeStatus.COMPLETED, ExchangeRepository.findById(id)?.status)
        assertEquals(7, ExchangeRepository.findById(id)?.currentStepIndex)
    }

    @Test
    fun testIsItemAvailable() {
        // Blank item is considered available
        assertTrue(ExchangeRepository.isItemAvailable(""))

        // Item committed to active exchange is unavailable
        val activeBorrow = ExchangeRepository.getAll().firstOrNull { 
            it.status in listOf(ExchangeStatus.HANDOVER_PENDING, ExchangeStatus.BORROWED, ExchangeStatus.RETURN_PENDING)
        }
        if (activeBorrow != null) {
            assertFalse(ExchangeRepository.isItemAvailable(activeBorrow.itemId))
        }

        // Fresh random item is available
        assertTrue(ExchangeRepository.isItemAvailable("completely_unrelated_item_id_xyz"))
    }

    @Test
    fun testListenerNotificationOnStateChange() {
        var notified = false
        val listener = { notified = true }
        ExchangeRepository.registerListener(listener)

        val item = ExchangeRepository.getAll().first()
        ExchangeRepository.markCategorySeen("NON_EXISTENT_KEY") // No-op won't notify
        assertFalse(notified)

        ExchangeRepository.addUnseenActivity("TEST_KEY_NOTIF")
        assertTrue(notified)

        ExchangeRepository.unregisterListener(listener)
        notified = false
        ExchangeRepository.addUnseenActivity("TEST_KEY_NOTIF_2")
        assertFalse("Unregistered listener should not receive notifications", notified)
    }

    @Test
    fun testUnseenActivityTracking() {
        ExchangeRepository.addUnseenActivity("BORROW_TEST_UNSEEN")
        assertTrue(ExchangeRepository.isCategoryUnseen("BORROW_TEST_UNSEEN"))
        assertTrue(ExchangeRepository.hasUnseenActivity(ExchangeType.BORROW))

        ExchangeRepository.markCategorySeen("BORROW_TEST_UNSEEN")
        assertFalse(ExchangeRepository.isCategoryUnseen("BORROW_TEST_UNSEEN"))
    }

    @Test
    fun testClearSession_removesDynamicExchanges() {
        val testItem = CampusItem(
            id = "test_item_clear_session",
            title = "Test Clear Session Item",
            category = "TECH",
            pickupSpot = "Main Library"
        )
        val newExchange = ExchangeRepository.addBorrowRequest(
            item = testItem,
            returnTime = "Tomorrow, 5:00 PM",
            borrowerNote = "Testing clear session",
            pin = "9999"
        )
        assertNotNull(ExchangeRepository.findById(newExchange.id))

        // Clear session
        ExchangeRepository.clearSession()
        assertNull("Dynamic exchange should be removed after clearSession", ExchangeRepository.findById(newExchange.id))
    }

    @Test
    fun testClearSession_restoresMutatedDemoExchangeStatuses() {
        // 1. Mutate an incoming seed request by accepting it
        val incoming = ExchangeRepository.getLendItems().firstOrNull { it.status == ExchangeStatus.AWAITING_RESPONSE }
        assertNotNull(incoming)
        val id = incoming!!.id

        ExchangeRepository.acceptRequest(id)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(id)?.status)

        // 2. Clear session
        ExchangeRepository.clearSession()

        // 3. Verify original demo status is restored to AWAITING_RESPONSE
        val restored = ExchangeRepository.findById(id)
        assertNotNull(restored)
        assertEquals(ExchangeStatus.AWAITING_RESPONSE, restored?.status)
        assertEquals(1, restored?.currentStepIndex)
    }

    @Test
    fun testResolveExchangeType_identifiesBorrowLendAndNonParticipants() {
        assertEquals(
            ExchangeType.BORROW,
            ExchangeRepository.resolveExchangeType("uid_owner", "uid_borrower", "uid_borrower")
        )
        assertEquals(
            ExchangeType.LEND,
            ExchangeRepository.resolveExchangeType("uid_owner", "uid_borrower", "uid_owner")
        )
        assertNull(ExchangeRepository.resolveExchangeType("uid_owner", "uid_borrower", "uid_other"))
        assertNull(ExchangeRepository.resolveExchangeType("uid_same", "uid_same", "uid_same"))
        assertNull(ExchangeRepository.resolveExchangeType("uid_owner", "uid_borrower", ""))
    }

    @Test
    fun testExchangeSerializationAndDeserialization_resolvesParticipantsCorrectly() {
        val original = ExchangeItem(
            id = "ex_doc_1",
            itemId = "item_99",
            exchangeCode = "#EX-5511",
            type = ExchangeType.BORROW,
            title = "Scientific Calculator",
            category = "TECH",
            imageUri = "https://res.cloudinary.com/demo/image/upload/calc.jpg",
            ownerName = "Priya Patel",
            ownerDept = "IMSc.IT",
            ownerUid = "uid_owner",
            borrowerName = "Harsh Mistry",
            borrowerDept = "IMSc.IT",
            borrowerUid = "uid_borrower",
            pickupSpot = "Main Library • 2m",
            duration = "Up to 3 days",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "Just now",
            expectedReturnDate = "Tomorrow, 12:00 PM",
            borrowerNote = "Need for exam",
            status = ExchangeStatus.AWAITING_RESPONSE,
            currentStepIndex = 1,
            pin = "7420"
        )

        val map = ExchangeRepository.exchangeToMap(original, createdAtMillis = 1732700000000L)
        assertEquals("AWAITING_RESPONSE", map["status"])
        assertEquals("uid_owner", map["ownerUid"])
        assertEquals("uid_borrower", map["borrowerUid"])
        assertEquals("7420", map["pin"])

        val asBorrower = ExchangeRepository.mapToExchangeItem("ex_doc_1", map, "uid_borrower")
        val asOwner = ExchangeRepository.mapToExchangeItem("ex_doc_1", map, "uid_owner")
        val asOutsider = ExchangeRepository.mapToExchangeItem("ex_doc_1", map, "uid_stranger")

        assertEquals(ExchangeType.BORROW, asBorrower?.type)
        assertEquals(ExchangeType.LEND, asOwner?.type)
        assertNull(asOutsider)
        assertEquals("7420", asBorrower?.pin)
        assertEquals("Need for exam", asOwner?.borrowerNote)

        val mapWithTimestamp = map.toMutableMap().apply {
            put("createdAt", Timestamp(Date(1732700000000L)))
        }
        assertNotNull(ExchangeRepository.mapToExchangeItem("ex_doc_1", mapWithTimestamp, "uid_borrower"))
    }

    @Test
    fun testMergeParticipantExchanges_deduplicatesAndAppliesCurrentUserRole() {
        val sharedAsRawBorrow = ExchangeItem(
            id = "ex_shared",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Arduino Kit",
            ownerName = "Owner",
            ownerUid = "uid_me",
            borrowerName = "Borrower",
            borrowerUid = "uid_peer",
            pickupSpot = "Lab 1",
            duration = "1 Day",
            requestDate = "Today",
            status = ExchangeStatus.AWAITING_RESPONSE
        )
        val duplicateWithSameId = sharedAsRawBorrow.copy(type = ExchangeType.LEND)

        val merged = ExchangeRepository.mergeParticipantExchanges(
            borrowItems = listOf(sharedAsRawBorrow),
            lendItems = listOf(duplicateWithSameId),
            currentUserUid = "uid_me"
        )

        assertEquals(1, merged.size)
        assertEquals(ExchangeType.LEND, merged.first().type)
    }

    @Test
    fun testDuplicateActiveBorrowRequest_preventedWhileOpenAndAllowedAfterDecline() {
        ExchangeRepository.clearSession()
        val testItem = CampusItem(
            id = "dup_guard_item_1",
            title = "HDMI Cable",
            category = "TECH",
            pickupSpot = "Main Library",
            ownerName = "Priya",
            ownerUid = "uid_priya"
        )

        var firstSuccess = false
        val firstReq = ExchangeRepository.addBorrowRequest(
            item = testItem,
            returnTime = "Today, 5:00 PM",
            borrowerNote = "First request",
            pin = "1111"
        ) { success, _ -> firstSuccess = success }

        assertTrue(firstSuccess)

        var secondSuccess = true
        var secondError: String? = null
        ExchangeRepository.addBorrowRequest(
            item = testItem,
            returnTime = "Today, 5:00 PM",
            borrowerNote = "Duplicate request",
            pin = "2222"
        ) { success, err ->
            secondSuccess = success
            secondError = err
        }

        assertFalse("Duplicate active borrow request must be rejected", secondSuccess)
        assertNotNull(secondError)
        assertEquals(1, ExchangeRepository.getAll().count { it.itemId == "dup_guard_item_1" })

        // Once declined, a new borrow request for the same item should be allowed
        ExchangeRepository.declineRequest(firstReq.id)
        var thirdSuccess = false
        ExchangeRepository.addBorrowRequest(
            item = testItem,
            returnTime = "Tomorrow, 12:00 PM",
            borrowerNote = "Retry after decline",
            pin = "3333"
        ) { success, _ -> thirdSuccess = success }

        assertTrue("New request should be allowed after previous request was declined", thirdSuccess)
        ExchangeRepository.clearSession()
    }

    @Test
    fun testInvalidAndRepeatedTransitions_areRejected() {
        ExchangeRepository.clearSession()
        val testItem = CampusItem(
            id = "transition_guard_item",
            title = "Lab Manual",
            category = "BOOKS",
            pickupSpot = "Main Library",
            ownerUid = "uid_owner",
            ownerName = "Priya"
        )
        val req = ExchangeRepository.addBorrowRequest(
            item = testItem,
            returnTime = "Tomorrow, 2:00 PM",
            borrowerNote = "Exam prep",
            pin = "5678"
        )

        // Cannot confirm return before return is initiated
        var skipResult = true
        ExchangeRepository.confirmReturn(req.id) { success, _ -> skipResult = success }
        assertFalse(skipResult)
        assertEquals(ExchangeStatus.AWAITING_RESPONSE, ExchangeRepository.findById(req.id)?.status)

        // Accept succeeds once
        var firstAccept = false
        ExchangeRepository.acceptRequest(req.id) { success, _ -> firstAccept = success }
        assertTrue(firstAccept)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(req.id)?.status)

        // Repeated accept or decline after accept must be rejected
        var repeatedAccept = true
        ExchangeRepository.acceptRequest(req.id) { success, _ -> repeatedAccept = success }
        assertFalse(repeatedAccept)

        var declineAfterAccept = true
        ExchangeRepository.declineRequest(req.id) { success, _ -> declineAfterAccept = success }
        assertFalse(declineAfterAccept)

        // Walk to COMPLETED, then verify further transitions are blocked
        ExchangeRepository.confirmHandoverWithVerification(
            req.id,
            "5678",
            HandoverVerificationMethod.MANUAL_OTP
        )
        ExchangeRepository.initiateReturn(req.id)
        var confirmReturnSuccess = false
        ExchangeRepository.confirmReturn(req.id) { success, _ -> confirmReturnSuccess = success }
        assertTrue(confirmReturnSuccess)
        assertEquals(ExchangeStatus.COMPLETED, ExchangeRepository.findById(req.id)?.status)

        var cancelAfterComplete = true
        ExchangeRepository.cancelRequest(req.id) { success, _ -> cancelAfterComplete = success }
        assertFalse(cancelAfterComplete)
        assertEquals(ExchangeStatus.COMPLETED, ExchangeRepository.findById(req.id)?.status)

        ExchangeRepository.clearSession()
    }

    @Test
    fun testTransitionRoleValidation_enforcesOwnerAndBorrowerRules() {
        // Owner-only transitions reject borrower
        assertNotNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.ACCEPT,
                ExchangeStatus.AWAITING_RESPONSE,
                "uid_owner",
                "uid_borrower",
                "uid_borrower"
            )
        )
        assertNotNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.DECLINE,
                ExchangeStatus.AWAITING_RESPONSE,
                "uid_owner",
                "uid_borrower",
                "uid_borrower"
            )
        )
        assertNotNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.CONFIRM_RETURN,
                ExchangeStatus.RETURN_PENDING,
                "uid_owner",
                "uid_borrower",
                "uid_borrower"
            )
        )

        // Borrower-only transitions reject owner
        assertNotNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.CANCEL,
                ExchangeStatus.AWAITING_RESPONSE,
                "uid_owner",
                "uid_borrower",
                "uid_owner"
            )
        )
        assertNotNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.INITIATE_RETURN,
                ExchangeStatus.BORROWED,
                "uid_owner",
                "uid_borrower",
                "uid_owner"
            )
        )

        // Confirm handover allows ONLY owner/lender and blocks borrower and outsiders
        assertNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.CONFIRM_HANDOVER,
                ExchangeStatus.HANDOVER_PENDING,
                "uid_owner",
                "uid_borrower",
                "uid_owner"
            )
        )
        assertNotNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.CONFIRM_HANDOVER,
                ExchangeStatus.HANDOVER_PENDING,
                "uid_owner",
                "uid_borrower",
                "uid_borrower"
            )
        )
        assertNotNull(
            ExchangeRepository.validateTransition(
                ExchangeRepository.TransitionAction.CONFIRM_HANDOVER,
                ExchangeStatus.HANDOVER_PENDING,
                "uid_owner",
                "uid_borrower",
                "uid_outsider"
            )
        )
    }

    @Test
    fun testAvailabilitySyncDecisions_andLifecycleAvailability() {
        assertEquals(
            false,
            ExchangeRepository.availabilityUpdateForTransition(
                ExchangeRepository.TransitionAction.ACCEPT,
                ExchangeStatus.AWAITING_RESPONSE,
                "uid_owner",
                "uid_owner"
            )
        )
        assertEquals(
            true,
            ExchangeRepository.availabilityUpdateForTransition(
                ExchangeRepository.TransitionAction.CONFIRM_RETURN,
                ExchangeStatus.RETURN_PENDING,
                "uid_owner",
                "uid_owner"
            )
        )
        assertNull(
            ExchangeRepository.availabilityUpdateForTransition(
                ExchangeRepository.TransitionAction.DECLINE,
                ExchangeStatus.AWAITING_RESPONSE,
                "uid_owner",
                "uid_owner"
            )
        )
        assertNull(
            ExchangeRepository.availabilityUpdateForTransition(
                ExchangeRepository.TransitionAction.CONFIRM_HANDOVER,
                ExchangeStatus.HANDOVER_PENDING,
                "uid_owner",
                "uid_borrower"
            )
        )
        assertNull(
            ExchangeRepository.availabilityUpdateForTransition(
                ExchangeRepository.TransitionAction.CANCEL,
                ExchangeStatus.AWAITING_RESPONSE,
                "uid_owner",
                "uid_borrower"
            )
        )
        assertEquals(
            true,
            ExchangeRepository.availabilityUpdateForTransition(
                ExchangeRepository.TransitionAction.CANCEL,
                ExchangeStatus.HANDOVER_PENDING,
                "uid_owner",
                "uid_borrower"
            )
        )
        assertEquals(
            true,
            ExchangeRepository.availabilityUpdateForTransition(
                ExchangeRepository.TransitionAction.CANCEL,
                ExchangeStatus.ACCEPTED,
                "uid_owner",
                "uid_borrower"
            )
        )

        ExchangeRepository.clearSession()
        val item = CampusItem(id = "avail_sync_item", title = "Calculator", ownerUid = "uid_owner")
        val req = ExchangeRepository.addBorrowRequest(item, "Tomorrow", "", "1212")
        assertTrue(ExchangeRepository.isItemAvailable("avail_sync_item"))

        ExchangeRepository.acceptRequest(req.id)
        assertFalse(ExchangeRepository.isItemAvailable("avail_sync_item"))

        ExchangeRepository.cancelRequest(req.id)
        assertTrue(ExchangeRepository.isItemAvailable("avail_sync_item"))

        val req2 = ExchangeRepository.addBorrowRequest(item, "Tomorrow", "", "3434")
        ExchangeRepository.acceptRequest(req2.id)
        assertFalse(ExchangeRepository.isItemAvailable("avail_sync_item"))
        ExchangeRepository.confirmHandoverWithVerification(
            req2.id,
            "3434",
            HandoverVerificationMethod.QR_SCAN
        )
        ExchangeRepository.initiateReturn(req2.id)
        ExchangeRepository.confirmReturn(req2.id)
        assertTrue(ExchangeRepository.isItemAvailable("avail_sync_item"))

        ExchangeRepository.clearSession()
    }

    @Test
    fun testVerifiedHandover_correctIncorrectPinAndLegacyBypassBlocked() {
        ExchangeRepository.clearSession()
        val item = CampusItem(id = "verify_item_1", title = "Tripod", ownerUid = "uid_owner")
        val req = ExchangeRepository.addBorrowRequest(item, "Tomorrow, 5:00 PM", "", "6789")
        ExchangeRepository.acceptRequest(req.id)

        // Legacy no-PIN confirmHandover must never bypass verification
        @Suppress("DEPRECATION")
        var legacySuccess = true
        var legacyErr: String? = null
        @Suppress("DEPRECATION")
        ExchangeRepository.confirmHandover(req.id) { success, err ->
            legacySuccess = success
            legacyErr = err
        }
        assertFalse(legacySuccess)
        assertNotNull(legacyErr)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(req.id)?.status)
        assertEquals(3, ExchangeRepository.findById(req.id)?.currentStepIndex)

        // Incorrect PIN leaves exchange unchanged
        var wrongPinSuccess = true
        var wrongPinErr: String? = null
        ExchangeRepository.confirmHandoverWithVerification(
            exchangeId = req.id,
            enteredPin = "0000",
            verificationMethod = HandoverVerificationMethod.MANUAL_OTP
        ) { success, err ->
            wrongPinSuccess = success
            wrongPinErr = err
        }
        assertFalse(wrongPinSuccess)
        assertNotNull(wrongPinErr)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(req.id)?.status)
        assertEquals("", ExchangeRepository.findById(req.id)?.handoverDate)

        // Malformed or untrimmed PIN leaves exchange unchanged
        var malformedSuccess = true
        ExchangeRepository.confirmHandoverWithVerification(
            exchangeId = req.id,
            enteredPin = " 6789",
            verificationMethod = HandoverVerificationMethod.MANUAL_OTP
        ) { success, _ -> malformedSuccess = success }
        assertFalse(malformedSuccess)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(req.id)?.status)

        // Scanned QR belonging to a different exchange leaves exchange unchanged
        var mismatchSuccess = true
        var mismatchErr: String? = null
        ExchangeRepository.confirmHandoverWithVerification(
            targetExchangeId = req.id,
            verificationResult = HandoverVerificationResult(
                exchangeId = "ex_wrong_id",
                pin = "6789",
                method = HandoverVerificationMethod.QR_SCAN
            )
        ) { success, err ->
            mismatchSuccess = success
            mismatchErr = err
        }
        assertFalse(mismatchSuccess)
        assertNotNull(mismatchErr)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(req.id)?.status)

        // Correct PIN via QR result transitions to BORROWED step 4
        var validSuccess = false
        ExchangeRepository.confirmHandoverWithVerification(
            targetExchangeId = req.id,
            verificationResult = HandoverVerificationResult(
                exchangeId = req.id,
                pin = "6789",
                method = HandoverVerificationMethod.QR_SCAN
            )
        ) { success, _ -> validSuccess = success }
        assertTrue(validSuccess)
        val updated = ExchangeRepository.findById(req.id)
        assertEquals(ExchangeStatus.BORROWED, updated?.status)
        assertEquals(4, updated?.currentStepIndex)
        assertEquals("Just now", updated?.handoverDate)

        ExchangeRepository.clearSession()
    }

    @Test
    fun testValidateHandoverVerification_checksOwnerStatusPinAndExchangeId() {
        // Valid owner handover with matching PIN in HANDOVER_PENDING or ACCEPTED
        assertNull(
            ExchangeRepository.validateHandoverVerification(
                targetExchangeId = "ex_1",
                snapshotExchangeId = "ex_1",
                enteredPin = "4892",
                storedPin = "4892",
                currentStatus = ExchangeStatus.HANDOVER_PENDING,
                ownerUid = "uid_owner",
                borrowerUid = "uid_borrower",
                actorUid = "uid_owner",
                verificationMethod = HandoverVerificationMethod.QR_SCAN
            )
        )
        assertNull(
            ExchangeRepository.validateHandoverVerification(
                targetExchangeId = "ex_1",
                snapshotExchangeId = "ex_1",
                enteredPin = "4892",
                storedPin = "4892",
                currentStatus = ExchangeStatus.ACCEPTED,
                ownerUid = "uid_owner",
                borrowerUid = "uid_borrower",
                actorUid = "uid_owner",
                verificationMethod = HandoverVerificationMethod.MANUAL_OTP
            )
        )

        // Wrong user: borrower and outsider rejected
        assertNotNull(
            ExchangeRepository.validateHandoverVerification(
                "ex_1", "ex_1", "4892", "4892",
                ExchangeStatus.HANDOVER_PENDING, "uid_owner", "uid_borrower",
                "uid_borrower", HandoverVerificationMethod.MANUAL_OTP
            )
        )
        assertNotNull(
            ExchangeRepository.validateHandoverVerification(
                "ex_1", "ex_1", "4892", "4892",
                ExchangeStatus.HANDOVER_PENDING, "uid_owner", "uid_borrower",
                "uid_stranger", HandoverVerificationMethod.QR_SCAN
            )
        )

        // Invalid statuses rejected
        val invalidStatuses = listOf(
            ExchangeStatus.AWAITING_RESPONSE,
            ExchangeStatus.BORROWED,
            ExchangeStatus.RETURN_PENDING,
            ExchangeStatus.COMPLETED,
            ExchangeStatus.DECLINED,
            ExchangeStatus.CANCELLED
        )
        for (badStatus in invalidStatuses) {
            assertNotNull(
                "Expected rejection for $badStatus",
                ExchangeRepository.validateHandoverVerification(
                    "ex_1", "ex_1", "4892", "4892",
                    badStatus, "uid_owner", "uid_borrower",
                    "uid_owner", HandoverVerificationMethod.MANUAL_OTP
                )
            )
        }

        // Snapshot exchange ID mismatch rejected
        assertNotNull(
            ExchangeRepository.validateHandoverVerification(
                "ex_1", "ex_other", "4892", "4892",
                ExchangeStatus.HANDOVER_PENDING, "uid_owner", "uid_borrower",
                "uid_owner", HandoverVerificationMethod.QR_SCAN
            )
        )

        // Incorrect PIN rejected
        assertNotNull(
            ExchangeRepository.validateHandoverVerification(
                "ex_1", "ex_1", "1111", "4892",
                ExchangeStatus.HANDOVER_PENDING, "uid_owner", "uid_borrower",
                "uid_owner", HandoverVerificationMethod.MANUAL_OTP
            )
        )
    }

    @Test
    fun testBuildTransitionUpdates_includesVerificationMetadataOnlyForHandoverAndPreservesPin() {
        val qrUpdates = ExchangeRepository.buildTransitionUpdates(
            action = ExchangeRepository.TransitionAction.CONFIRM_HANDOVER,
            targetStatus = ExchangeStatus.BORROWED,
            targetStepIndex = 4,
            updatedAtMillis = 123456L,
            existingHandoverDate = "",
            verifiedPin = "4892",
            verificationMethod = HandoverVerificationMethod.QR_SCAN
        )
        assertEquals("BORROWED", qrUpdates["status"])
        assertEquals(4, qrUpdates["currentStepIndex"])
        assertEquals(123456L, qrUpdates["updatedAt"])
        assertEquals("Just now", qrUpdates["handoverDate"])
        assertEquals("4892", qrUpdates["handoverVerifiedPin"])
        assertEquals("QR_SCAN", qrUpdates["handoverVerificationMethod"])
        assertFalse(qrUpdates.containsKey("pin"))

        val manualExistingDateUpdates = ExchangeRepository.buildTransitionUpdates(
            action = ExchangeRepository.TransitionAction.CONFIRM_HANDOVER,
            targetStatus = ExchangeStatus.BORROWED,
            targetStepIndex = 4,
            updatedAtMillis = 123457L,
            existingHandoverDate = "Today, 1:00 PM",
            verifiedPin = "7420",
            verificationMethod = HandoverVerificationMethod.MANUAL_OTP
        )
        assertFalse(manualExistingDateUpdates.containsKey("handoverDate"))
        assertEquals("7420", manualExistingDateUpdates["handoverVerifiedPin"])
        assertEquals("MANUAL_OTP", manualExistingDateUpdates["handoverVerificationMethod"])
        assertFalse(manualExistingDateUpdates.containsKey("pin"))

        val nonHandoverUpdates = ExchangeRepository.buildTransitionUpdates(
            action = ExchangeRepository.TransitionAction.ACCEPT,
            targetStatus = ExchangeStatus.HANDOVER_PENDING,
            targetStepIndex = 3,
            updatedAtMillis = 123458L,
            existingHandoverDate = "",
            verifiedPin = null,
            verificationMethod = null
        )
        assertEquals(
            setOf("status", "currentStepIndex", "updatedAt"),
            nonHandoverUpdates.keys
        )
    }

    @Test
    fun testConfirmHandoverWithVerification_rejectsBlankQrExchangeIdAndBlankTargetId() {
        ExchangeRepository.clearSession()
        val item = CampusItem(id = "qr_blank_id_item", title = "Graphing Calculator", ownerUid = "uid_owner")
        val req = ExchangeRepository.addBorrowRequest(item, "Tomorrow, 5:00 PM", "", "4892")
        ExchangeRepository.acceptRequest(req.id)

        // Blank exchangeId on QR_SCAN result must NOT bypass exchange matching even when PIN matches
        var blankQrSuccess = true
        var blankQrErr: String? = null
        ExchangeRepository.confirmHandoverWithVerification(
            targetExchangeId = req.id,
            verificationResult = HandoverVerificationResult(
                exchangeId = "",
                pin = "4892",
                method = HandoverVerificationMethod.QR_SCAN
            )
        ) { success, err ->
            blankQrSuccess = success
            blankQrErr = err
        }
        assertFalse(blankQrSuccess)
        assertNotNull(blankQrErr)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(req.id)?.status)

        // Blank targetExchangeId must be rejected cleanly
        var blankTargetSuccess = true
        ExchangeRepository.confirmHandoverWithVerification(
            targetExchangeId = "   ",
            verificationResult = HandoverVerificationResult(
                exchangeId = req.id,
                pin = "4892",
                method = HandoverVerificationMethod.MANUAL_OTP
            )
        ) { success, _ -> blankTargetSuccess = success }
        assertFalse(blankTargetSuccess)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, ExchangeRepository.findById(req.id)?.status)

        // MANUAL_OTP with empty captured exchangeId against valid targetExchangeId is allowed
        var manualSuccess = false
        ExchangeRepository.confirmHandoverWithVerification(
            targetExchangeId = req.id,
            verificationResult = HandoverVerificationResult(
                exchangeId = "",
                pin = "4892",
                method = HandoverVerificationMethod.MANUAL_OTP
            )
        ) { success, _ -> manualSuccess = success }
        assertTrue(manualSuccess)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.findById(req.id)?.status)

        ExchangeRepository.clearSession()
    }

    @Test
    fun testMapToExchangeItem_missingPinRemainsBlankWithoutFakeDefault() {
        val dataWithoutPin = mapOf<String, Any>(
            "itemId" to "item_1",
            "title" to "Arduino Kit",
            "ownerUid" to "uid_owner",
            "borrowerUid" to "uid_borrower",
            "status" to "HANDOVER_PENDING",
            "currentStepIndex" to 3
        )
        val parsed = ExchangeRepository.mapToExchangeItem("ex_no_pin", dataWithoutPin, "uid_borrower")
        assertNotNull(parsed)
        assertEquals("", parsed?.pin)
    }

    @Test
    fun testTimestampFields_serializationDeserializationAndLegacyCompatibility() {
        val requestedDuration = 4L * TimeManagementHelper.MILLIS_PER_HOUR
        val created = 1733100000000L
        val updated = 1733103600000L

        val withDuration = ExchangeItem(
            id = "ex_ts_1",
            itemId = "item_calc",
            type = ExchangeType.BORROW,
            title = "Casio Calculator",
            ownerName = "Owner",
            ownerUid = "uid_owner",
            borrowerName = "Borrower",
            borrowerUid = "uid_borrower",
            pickupSpot = "Main Library",
            duration = "A Few Hours",
            requestDate = "Just now",
            status = ExchangeStatus.AWAITING_RESPONSE,
            requestedDurationMillis = requestedDuration
        )
        val serialized = ExchangeRepository.exchangeToMap(
            item = withDuration,
            createdAtMillis = created,
            updatedAtMillis = updated
        )
        assertEquals(requestedDuration, serialized["requestedDurationMillis"])
        assertEquals(created, serialized["createdAt"])
        assertEquals(updated, serialized["updatedAt"])

        val roundTrip = ExchangeRepository.mapToExchangeItem("ex_ts_1", serialized, "uid_borrower")
        assertNotNull(roundTrip)
        assertEquals(requestedDuration, roundTrip?.requestedDurationMillis)
        assertEquals(created, roundTrip?.createdAtMillis)
        assertEquals(updated, roundTrip?.updatedAtMillis)

        // Legacy documents without numeric timestamps or with malformed fields parse safely to null
        val legacyMap = mapOf<String, Any>(
            "itemId" to "item_legacy",
            "title" to "Legacy Tripod",
            "ownerUid" to "uid_owner",
            "borrowerUid" to "uid_borrower",
            "status" to "BORROWED",
            "currentStepIndex" to 4
        )
        val legacyParsed = ExchangeRepository.mapToExchangeItem("ex_legacy", legacyMap, "uid_borrower")
        assertNotNull(legacyParsed)
        assertNull(legacyParsed?.requestedDurationMillis)
        assertNull(legacyParsed?.createdAtMillis)
        assertNull(legacyParsed?.updatedAtMillis)

        val malformedMap = mapOf<String, Any>(
            "itemId" to "item_bad",
            "title" to "Malformed Item",
            "ownerUid" to "uid_owner",
            "borrowerUid" to "uid_borrower",
            "status" to "BORROWED",
            "requestedDurationMillis" to "6 hours",
            "createdAt" to -50L,
            "updatedAt" to Double.NaN
        )
        val malformedParsed = ExchangeRepository.mapToExchangeItem("ex_bad", malformedMap, "uid_borrower")
        assertNotNull(malformedParsed)
        assertNull(malformedParsed?.requestedDurationMillis)
        assertNull(malformedParsed?.createdAtMillis)
        assertNull(malformedParsed?.updatedAtMillis)

        // Null requestedDurationMillis must not write empty/zero field to Firestore map
        val legacyMapSerialized = ExchangeRepository.exchangeToMap(legacyParsed!!)
        assertFalse(legacyMapSerialized.containsKey("requestedDurationMillis"))
    }

    @Test
    fun testValidateRequestedBorrowDuration_enforcesAllListingDurationPolicies() {
        val hour = TimeManagementHelper.MILLIS_PER_HOUR
        val day = TimeManagementHelper.MILLIS_PER_DAY

        // A Few Hours -> 6h max
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("A Few Hours", 6L * hour))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("A Few Hours", 6L * hour + 1L))

        // 1 Day -> 24h max
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("1 Day", 1L * day))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("1 Day", 1L * day + 1L))

        // Up to 2 days & alias "2 Days" -> 48h max
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("Up to 2 days", 2L * day))
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("2 Days", 2L * day))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("2 Days", 2L * day + 1L))

        // Up to 3 days & alias "3 Days" -> 72h max
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("Up to 3 days", 3L * day))
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("3 Days", 3L * day))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Up to 3 days", 3L * day + 1L))

        // 1 Week -> 7d max
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("1 Week", 7L * day))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("1 Week", 7L * day + 1L))

        // Minimum duration (2h = 7,200,000 ms) enforced uniformly across policies
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("A Few Hours", 2L * hour))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("A Few Hours", 2L * hour - 1L))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("1 Day", TimeManagementHelper.MILLIS_PER_HOUR))
        assertNotNull(ExchangeRepository.validateRemoteBorrowDuration("1 Day", 2L * hour - 1L))
        assertNull(ExchangeRepository.validateRemoteBorrowDuration("1 Day", 2L * hour))

        // Flexible -> standardized to [2 hours, 7 days] matching UI & Firestore rules
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 2L * hour))
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 7L * day))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 2L * hour - 1L))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 7L * day + 1L))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 30L * day))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", null))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 0L))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", -1000L))

        // Invalid / null / zero / negative / unknown policy rejected
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("1 Day", null))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("1 Day", 0L))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("1 Day", -hour))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("Unknown Policy", hour))
        assertNotNull(ExchangeRepository.validateRequestedBorrowDuration("", hour))
    }

    @Test
    fun testAddBorrowRequest_validatesExplicitDurationAndPreservesLegacyNullCallers() {
        ExchangeRepository.clearSession()
        val item = CampusItem(
            id = "duration_guard_item",
            title = "Lab Multimeter",
            category = "LAB",
            pickupSpot = "NRS Lab",
            maxDuration = "A Few Hours",
            ownerUid = "uid_owner"
        )

        // Excessive duration (> 6h) rejected without adding exchange
        var excessiveSuccess = true
        var excessiveErr: String? = null
        ExchangeRepository.addBorrowRequest(
            item = item,
            returnTime = "Tomorrow, 12:00 PM",
            borrowerNote = "Too long",
            pin = "1234",
            requestedDurationMillis = 12L * TimeManagementHelper.MILLIS_PER_HOUR
        ) { success, err ->
            excessiveSuccess = success
            excessiveErr = err
        }
        assertFalse(excessiveSuccess)
        assertNotNull(excessiveErr)
        assertTrue(ExchangeRepository.getAll().none { it.itemId == "duration_guard_item" })

        // Zero duration rejected without adding exchange
        var zeroSuccess = true
        ExchangeRepository.addBorrowRequest(
            item = item,
            returnTime = "Invalid",
            borrowerNote = "",
            pin = "1234",
            requestedDurationMillis = 0L
        ) { success, _ -> zeroSuccess = success }
        assertFalse(zeroSuccess)
        assertTrue(ExchangeRepository.getAll().none { it.itemId == "duration_guard_item" })

        // Valid 4h duration accepted & stored
        var validSuccess = false
        val validReq = ExchangeRepository.addBorrowRequest(
            item = item,
            returnTime = "4 hours after handover",
            borrowerNote = "Practical exam",
            pin = "5678",
            requestedDurationMillis = 4L * TimeManagementHelper.MILLIS_PER_HOUR
        ) { success, _ -> validSuccess = success }
        assertTrue(validSuccess)
        val stored = ExchangeRepository.findById(validReq.id)
        assertNotNull(stored)
        assertEquals(4L * TimeManagementHelper.MILLIS_PER_HOUR, stored?.requestedDurationMillis)
        assertNotNull(stored?.createdAtMillis)
        assertNotNull(stored?.updatedAtMillis)

        ExchangeRepository.clearSession()
    }

    @Test
    fun testEffectiveDeadline_startsAtHandoverAndHandlesDelayedHandoverAndOverflow() {
        val tRequest = 1733100000000L
        val delayMillis = 5L * TimeManagementHelper.MILLIS_PER_HOUR
        val tHandover = tRequest + delayMillis
        val durationMillis = 6L * TimeManagementHelper.MILLIS_PER_HOUR

        // Before handover (AWAITING_RESPONSE / HANDOVER_PENDING): no deadline yet
        val pendingExchange = ExchangeItem(
            id = "ex_delay",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "HDMI Cable",
            ownerName = "Owner",
            borrowerName = "Borrower",
            pickupSpot = "Main Library",
            duration = "A Few Hours",
            requestDate = "Just now",
            status = ExchangeStatus.HANDOVER_PENDING,
            requestedDurationMillis = durationMillis,
            createdAtMillis = tRequest,
            updatedAtMillis = tRequest + TimeManagementHelper.MILLIS_PER_HOUR
        )
        assertNull(ExchangeRepository.resolveHandoverAtMillis(pendingExchange))
        assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(pendingExchange))
        assertEquals(
            ExchangeStatus.HANDOVER_PENDING,
            ExchangeRepository.resolveEffectiveStatus(pendingExchange, tRequest + 24L * TimeManagementHelper.MILLIS_PER_HOUR)
        )

        // Confirmed handover 5h after request -> clock starts at tHandover, NOT tRequest
        val borrowedExchange = pendingExchange.copy(
            status = ExchangeStatus.BORROWED,
            currentStepIndex = 4,
            updatedAtMillis = tHandover
        )
        val expectedDue = tHandover + durationMillis
        assertEquals(tHandover, ExchangeRepository.resolveHandoverAtMillis(borrowedExchange))
        assertEquals(expectedDue, ExchangeRepository.calculateEffectiveDueAtMillis(borrowedExchange))

        // At tRequest + durationMillis (+5h behind handover-based due), item MUST still be BORROWED
        assertEquals(
            ExchangeStatus.BORROWED,
            ExchangeRepository.resolveEffectiveStatus(borrowedExchange, tRequest + durationMillis)
        )

        // Just before handover + durationMillis -> BORROWED
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.resolveEffectiveStatus(borrowedExchange, expectedDue - 1L))
        // Exactly at deadline and past deadline -> derived OVERDUE
        assertEquals(ExchangeStatus.OVERDUE, ExchangeRepository.resolveEffectiveStatus(borrowedExchange, expectedDue))
        assertEquals(ExchangeStatus.OVERDUE, ExchangeRepository.resolveEffectiveStatus(borrowedExchange, expectedDue + 1L))

        // Arithmetic overflow protection returns null and keeps BORROWED safely
        val overflowExchange = borrowedExchange.copy(
            updatedAtMillis = Long.MAX_VALUE - 1000L,
            requestedDurationMillis = 10_000L
        )
        assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(overflowExchange))
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.resolveEffectiveStatus(overflowExchange, Long.MAX_VALUE))
    }

    @Test
    fun testResolveEffectiveStatus_preservesNonBorrowedStatusesStoredOverdueAndLegacyExchanges() {
        val pastHandover = 1733000000000L
        val oneDay = TimeManagementHelper.MILLIS_PER_DAY
        val farFutureNow = pastHandover + 10L * oneDay

        val unchangedStatuses = listOf(
            ExchangeStatus.AWAITING_RESPONSE,
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING,
            ExchangeStatus.RETURN_PENDING,
            ExchangeStatus.RETURNED,
            ExchangeStatus.COMPLETED,
            ExchangeStatus.DECLINED,
            ExchangeStatus.CANCELLED
        )
        for (status in unchangedStatuses) {
            val exchange = ExchangeItem(
                id = "ex_status_${status.name}",
                itemId = "item_1",
                type = ExchangeType.BORROW,
                title = "Tripod",
                ownerName = "Owner",
                borrowerName = "Borrower",
                pickupSpot = "Main Library",
                duration = "1 Day",
                requestDate = "Just now",
                status = status,
                requestedDurationMillis = oneDay,
                createdAtMillis = pastHandover,
                updatedAtMillis = pastHandover
            )
            assertEquals(
                "Status $status must not be overwritten by overdue check",
                status,
                ExchangeRepository.resolveEffectiveStatus(exchange, farFutureNow)
            )
        }

        // Stored OVERDUE remains OVERDUE even without numeric timestamps
        val storedOverdueLegacy = ExchangeItem(
            id = "ex_stored_overdue",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Legacy Overdue",
            ownerName = "Owner",
            borrowerName = "Borrower",
            pickupSpot = "Main Library",
            duration = "1 Day",
            requestDate = "10 Nov 2026",
            status = ExchangeStatus.OVERDUE
        )
        assertEquals(ExchangeStatus.OVERDUE, ExchangeRepository.resolveEffectiveStatus(storedOverdueLegacy, pastHandover))

        // Legacy BORROWED exchanges missing timestamps/durations are never falsely marked OVERDUE
        val legacyNoTimestamps = ExchangeItem(
            id = "ex_legacy_no_ts",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Legacy Borrowed",
            ownerName = "Owner",
            borrowerName = "Borrower",
            pickupSpot = "Main Library",
            duration = "1 Day",
            requestDate = "Yesterday",
            status = ExchangeStatus.BORROWED
        )
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.resolveEffectiveStatus(legacyNoTimestamps, farFutureNow))

        val legacyMissingDurationOnly = legacyNoTimestamps.copy(updatedAtMillis = pastHandover)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.resolveEffectiveStatus(legacyMissingDurationOnly, farFutureNow))
    }

    @Test
    fun testRepositoryReads_applyEffectiveOverdueStatusAndAllowReturnWithoutMutatingUnderlyingStorage() {
        ExchangeRepository.clearSession()
        val item = CampusItem(
            id = "overdue_read_item",
            title = "Casio ClassWiz",
            category = "TECH",
            pickupSpot = "Main Library",
            maxDuration = "A Few Hours",
            ownerUid = "uid_owner"
        )
        val fourHours = 4L * TimeManagementHelper.MILLIS_PER_HOUR
        val req = ExchangeRepository.addBorrowRequest(
            item = item,
            returnTime = "Within 4 hours of pickup",
            borrowerNote = "Math quiz",
            pin = "4321",
            requestedDurationMillis = fourHours
        )
        ExchangeRepository.acceptRequest(req.id)
        ExchangeRepository.confirmHandoverWithVerification(req.id, "4321", HandoverVerificationMethod.QR_SCAN)

        val handedOver = ExchangeRepository.findById(req.id)!!
        val handoverAt = handedOver.updatedAtMillis!!
        val dueAt = handoverAt + fourHours

        // Before deadline -> BORROWED across getBorrowItems, getAll, and findById
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.findById(req.id, dueAt - 1L)?.status)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.getBorrowItems(dueAt - 1L).first { it.id == req.id }.status)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.getAll(dueAt - 1L).first { it.id == req.id }.status)

        // Exactly at deadline & past deadline -> effectively OVERDUE on reads
        assertEquals(ExchangeStatus.OVERDUE, ExchangeRepository.findById(req.id, dueAt)?.status)
        assertEquals(ExchangeStatus.OVERDUE, ExchangeRepository.findById(req.id, dueAt + 60_000L)?.status)
        assertEquals(ExchangeStatus.OVERDUE, ExchangeRepository.getBorrowItems(dueAt + 60_000L).first { it.id == req.id }.status)
        assertEquals(ExchangeStatus.OVERDUE, ExchangeRepository.getAll(dueAt + 60_000L).first { it.id == req.id }.status)

        // Evaluating at an earlier clock still observes BORROWED (no forced stored status overwrite)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.findById(req.id, handoverAt + 1_000L)?.status)

        // Borrower can initiate return when effectively OVERDUE, transitioning cleanly to RETURN_PENDING
        var returnSuccess = false
        ExchangeRepository.initiateReturn(req.id) { success, _ -> returnSuccess = success }
        assertTrue(returnSuccess)
        assertEquals(ExchangeStatus.RETURN_PENDING, ExchangeRepository.findById(req.id, dueAt + TimeManagementHelper.MILLIS_PER_DAY)?.status)

        ExchangeRepository.clearSession()
    }

    @Test
    fun testAddBorrowRequest_rejectsPausedUpcomingExpiredAndLentOutListings() {
        ExchangeRepository.clearSession()
        val now = System.currentTimeMillis()

        val pausedItem = CampusItem(
            id = "guard_paused_item",
            title = "Paused Tripod",
            ownerUid = "uid_owner",
            isAvailable = false
        )
        var pausedSuccess = true
        var pausedError: String? = null
        ExchangeRepository.addBorrowRequest(pausedItem, "2 hours after pickup", "", "1234") { ok, err ->
            pausedSuccess = ok
            pausedError = err
        }
        assertFalse(pausedSuccess)
        assertTrue(pausedError?.contains("paused", ignoreCase = true) == true)
        assertTrue(ExchangeRepository.getAll().none { it.itemId == pausedItem.id })

        val upcomingItem = CampusItem(
            id = "guard_upcoming_item",
            title = "Upcoming Microscope",
            ownerUid = "uid_owner",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = now + 2L * TimeManagementHelper.MILLIS_PER_HOUR,
            availableUntilMillis = now + 6L * TimeManagementHelper.MILLIS_PER_HOUR
        )
        var upcomingSuccess = true
        var upcomingError: String? = null
        ExchangeRepository.addBorrowRequest(upcomingItem, "2 hours after pickup", "", "1234") { ok, err ->
            upcomingSuccess = ok
            upcomingError = err
        }
        assertFalse(upcomingSuccess)
        assertTrue(upcomingError?.contains("Available from", ignoreCase = true) == true)
        assertTrue(ExchangeRepository.getAll().none { it.itemId == upcomingItem.id })

        val expiredItem = CampusItem(
            id = "guard_expired_item",
            title = "Expired Clicker",
            ownerUid = "uid_owner",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
            availableFromMillis = now - 3L * TimeManagementHelper.MILLIS_PER_DAY,
            availableUntilMillis = now - TimeManagementHelper.MILLIS_PER_HOUR
        )
        var expiredSuccess = true
        var expiredError: String? = null
        ExchangeRepository.addBorrowRequest(expiredItem, "2 hours after pickup", "", "1234") { ok, err ->
            expiredSuccess = ok
            expiredError = err
        }
        assertFalse(expiredSuccess)
        assertTrue(expiredError?.contains("ended", ignoreCase = true) == true)
        assertTrue(ExchangeRepository.getAll().none { it.itemId == expiredItem.id })

        // Item held by an active exchange rejects new borrow requests even if item.isAvailable is stale/true
        val activeBorrowable = CampusItem(
            id = "guard_lent_item",
            title = "DSLR Camera",
            ownerUid = "uid_owner",
            isAvailable = true
        )
        val firstReq = ExchangeRepository.addBorrowRequest(activeBorrowable, "1 day after pickup", "", "1111")
        ExchangeRepository.acceptRequest(firstReq.id)
        assertFalse(ExchangeRepository.isItemAvailable(activeBorrowable.id))

        var lentSuccess = true
        var lentError: String? = null
        ExchangeRepository.addBorrowRequest(activeBorrowable, "1 day after pickup", "", "2222") { ok, err ->
            lentSuccess = ok
            lentError = err
        }
        assertFalse(lentSuccess)
        assertTrue(lentError?.contains("lent out", ignoreCase = true) == true)
        assertEquals(1, ExchangeRepository.getAll().count { it.itemId == activeBorrowable.id })

        ExchangeRepository.clearSession()
    }

    @Test
    fun testExistingAcceptedExchange_continuesNormallyWhenOwnerLaterPausesOrWindowEnds() {
        ExchangeRepository.clearSession()
        val start = System.currentTimeMillis() - TimeManagementHelper.MILLIS_PER_HOUR
        val end = System.currentTimeMillis() + TimeManagementHelper.MILLIS_PER_HOUR
        val item = CampusItem(
            id = "lifecycle_pause_item",
            title = "Oscilloscope Probe",
            ownerUid = "uid_owner",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = start,
            availableUntilMillis = end
        )

        val req = ExchangeRepository.addBorrowRequest(
            item = item,
            returnTime = "Within 4 hours of pickup",
            borrowerNote = "Circuits lab",
            pin = "7890",
            requestedDurationMillis = 4L * TimeManagementHelper.MILLIS_PER_HOUR
        )
        var acceptOk = false
        ExchangeRepository.acceptRequest(req.id) { ok, _ -> acceptOk = ok }
        assertTrue(acceptOk)
        assertFalse(ExchangeRepository.isItemAvailable(item.id))

        // Even if the item record is later paused/unavailable or its window expires, active exchange
        // continues normally through handover, return initiation, and return confirmation.
        val pausedExpiredSnapshot = item.copy(
            isAvailable = false,
            availableUntilMillis = System.currentTimeMillis() - 1_000L
        )
        assertEquals(
            com.borrowbuddy.app.util.ListingAvailabilityStatus.LENT_OUT,
            com.borrowbuddy.app.model.ItemRepository.evaluateAvailability(
                pausedExpiredSnapshot,
                hasActiveExchange = !ExchangeRepository.isItemAvailable(pausedExpiredSnapshot.id),
                nowMillis = System.currentTimeMillis()
            )
        )

        var handoverOk = false
        ExchangeRepository.confirmHandoverWithVerification(req.id, "7890", HandoverVerificationMethod.MANUAL_OTP) { ok, _ ->
            handoverOk = ok
        }
        assertTrue(handoverOk)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.findById(req.id)?.status)

        var returnInitOk = false
        ExchangeRepository.initiateReturn(req.id) { ok, _ -> returnInitOk = ok }
        assertTrue(returnInitOk)
        assertEquals(ExchangeStatus.RETURN_PENDING, ExchangeRepository.findById(req.id)?.status)

        var returnConfirmOk = false
        ExchangeRepository.confirmReturn(req.id) { ok, _ -> returnConfirmOk = ok }
        assertTrue(returnConfirmOk)
        assertEquals(ExchangeStatus.COMPLETED, ExchangeRepository.findById(req.id)?.status)
        assertTrue(ExchangeRepository.isItemAvailable(item.id))

        ExchangeRepository.clearSession()
    }

    @Test
    fun testCrit2SecretSerializationAndSecurePinGeneration() {
        val sample = ExchangeItem(
            id = "ex_crit2_1",
            itemId = "item_crit2_1",
            type = ExchangeType.BORROW,
            title = "Soldering Station",
            ownerName = "Owner",
            ownerUid = "uid_owner",
            borrowerName = "Borrower",
            borrowerUid = "uid_borrower",
            pickupSpot = "Lab 2",
            duration = "1 Day",
            requestDate = "Today",
            status = ExchangeStatus.AWAITING_RESPONSE,
            pin = "7420"
        )

        val sharedDoc = ExchangeRepository.exchangeToMap(
            sample,
            createdAtMillis = 1732700000000L,
            includePin = false
        )
        assertFalse(sharedDoc.containsKey("pin"))

        val secretDoc = ExchangeRepository.handoverSecretToMap("uid_borrower", "7420")
        assertEquals(setOf("borrowerUid", "pin"), secretDoc.keys)
        assertEquals("uid_borrower", secretDoc["borrowerUid"])
        assertEquals("7420", secretDoc["pin"])

        repeat(20) {
            val generated = com.borrowbuddy.app.ui.BorrowConfirmBottomSheetFragment.generateHandoverPin()
            assertEquals(4, generated.length)
            assertTrue(generated.all { it in '0'..'9' })
            val numeric = generated.toInt()
            assertTrue(numeric in 1000..9999)
        }
    }

    @Test
    fun testValidateHandoverVerification_deferredServerSecretModeStillEnforcesGuards() {
        // Blank storedPin allowed ONLY when requireStoredPinMatch = false (CRIT-2 secret stored server-side)
        assertNull(
            ExchangeRepository.validateHandoverVerification(
                targetExchangeId = "ex_1",
                snapshotExchangeId = "ex_1",
                enteredPin = "7420",
                storedPin = "",
                currentStatus = ExchangeStatus.HANDOVER_PENDING,
                ownerUid = "uid_owner",
                borrowerUid = "uid_borrower",
                actorUid = "uid_owner",
                verificationMethod = HandoverVerificationMethod.QR_SCAN,
                requireStoredPinMatch = false
            )
        )

        // Format, role, exchange ID, and status checks still reject invalid attempts
        assertNotNull(
            ExchangeRepository.validateHandoverVerification(
                targetExchangeId = "ex_1",
                snapshotExchangeId = "ex_1",
                enteredPin = "74a0",
                storedPin = "",
                currentStatus = ExchangeStatus.HANDOVER_PENDING,
                ownerUid = "uid_owner",
                borrowerUid = "uid_borrower",
                actorUid = "uid_owner",
                verificationMethod = HandoverVerificationMethod.MANUAL_OTP,
                requireStoredPinMatch = false
            )
        )
        assertNotNull(
            ExchangeRepository.validateHandoverVerification(
                targetExchangeId = "ex_1",
                snapshotExchangeId = "ex_1",
                enteredPin = "7420",
                storedPin = "",
                currentStatus = ExchangeStatus.HANDOVER_PENDING,
                ownerUid = "uid_owner",
                borrowerUid = "uid_borrower",
                actorUid = "uid_borrower",
                verificationMethod = HandoverVerificationMethod.QR_SCAN,
                requireStoredPinMatch = false
            )
        )
        assertNotNull(
            ExchangeRepository.validateHandoverVerification(
                targetExchangeId = "ex_1",
                snapshotExchangeId = "ex_other",
                enteredPin = "7420",
                storedPin = "",
                currentStatus = ExchangeStatus.HANDOVER_PENDING,
                ownerUid = "uid_owner",
                borrowerUid = "uid_borrower",
                actorUid = "uid_owner",
                verificationMethod = HandoverVerificationMethod.QR_SCAN,
                requireStoredPinMatch = false
            )
        )

        val mapped = ExchangeRepository.mapPermissionDeniedMessage(
            ExchangeRepository.TransitionAction.CONFIRM_HANDOVER
        )
        assertEquals("Incorrect handover PIN or verification failed.", mapped)
    }

    @Test
    fun testIsMatchingActiveSession_enforcesUidAndListenerIdentity() {
        assertTrue(ExchangeRepository.isMatchingActiveSession("uid_a", "uid_a", "uid_a"))
        assertTrue(ExchangeRepository.isMatchingActiveSession("uid_a", "uid_a", null))
        assertTrue(ExchangeRepository.isMatchingActiveSession("uid_a", null, "uid_a"))

        // Signed out
        assertFalse(ExchangeRepository.isMatchingActiveSession("uid_a", null, null))
        // Switched FirebaseAuth UID even before listener updates
        assertFalse(ExchangeRepository.isMatchingActiveSession("uid_a", "uid_b", "uid_a"))
        // Switched listener UID
        assertFalse(ExchangeRepository.isMatchingActiveSession("uid_a", "uid_a", "uid_b"))
        // Blank expected UID
        assertFalse(ExchangeRepository.isMatchingActiveSession("", "uid_a", "uid_a"))
    }

    @Test
    fun testL1_applyBorrowRequestCommitSuccess_ignoresStaleSignOutAndAccountSwitch() {
        val sampleExchange = ExchangeItem(
            id = "ex_b1_1",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Multimeter",
            ownerName = "Owner",
            ownerUid = "uid_owner",
            borrowerName = "Borrower 1",
            borrowerUid = "uid_b1",
            pickupSpot = "Lab",
            duration = "1 Day",
            requestDate = "Just now",
            status = ExchangeStatus.AWAITING_RESPONSE,
            pin = "7420",
            createdAtMillis = 1000L,
            updatedAtMillis = 1000L
        )

        // 1. User signed out while commit was in flight
        ExchangeRepository.configureSessionForUnitTest(uid = null)
        val appliedAfterSignOut = ExchangeRepository.applyBorrowRequestCommitSuccess(
            signedInUid = "uid_b1",
            currentAuthUid = null,
            submissionKey = "uid_b1::item_1",
            storedExchange = sampleExchange,
            cleanPin = "7420",
            writeNow = 1000L
        )
        assertFalse(appliedAfterSignOut)
        assertNull(ExchangeRepository.getCachedBorrowPin("ex_b1_1"))
        assertNull(ExchangeRepository.findById("ex_b1_1"))
        assertFalse(ExchangeRepository.isCategoryUnseen("BORROW_PENDING"))

        // 2. Account switched to uid_b2 while commit was in flight
        ExchangeRepository.configureSessionForUnitTest(uid = "uid_b2")
        val appliedAfterSwitch = ExchangeRepository.applyBorrowRequestCommitSuccess(
            signedInUid = "uid_b1",
            currentAuthUid = "uid_b2",
            submissionKey = "uid_b1::item_1",
            storedExchange = sampleExchange,
            cleanPin = "7420",
            writeNow = 1000L
        )
        assertFalse(appliedAfterSwitch)
        assertNull(ExchangeRepository.getCachedBorrowPin("ex_b1_1"))
        assertNull(ExchangeRepository.findById("ex_b1_1"))
        assertFalse(ExchangeRepository.isCategoryUnseen("BORROW_PENDING"))

        // 3. Matching active session uid_b1 updates cache cleanly
        ExchangeRepository.configureSessionForUnitTest(uid = "uid_b1")
        val appliedSameSession = ExchangeRepository.applyBorrowRequestCommitSuccess(
            signedInUid = "uid_b1",
            currentAuthUid = "uid_b1",
            submissionKey = "uid_b1::item_1",
            storedExchange = sampleExchange,
            cleanPin = "7420",
            writeNow = 1000L
        )
        assertTrue(appliedSameSession)
        assertEquals("7420", ExchangeRepository.getCachedBorrowPin("ex_b1_1"))
        assertEquals("7420", ExchangeRepository.findById("ex_b1_1")?.pin)
        assertTrue(ExchangeRepository.isCategoryUnseen("BORROW_PENDING"))

        ExchangeRepository.clearSession()
    }

    @Test
    fun testL2_applyHydratedBorrowPinOutcome_ignoresStaleLegacyAndErrorCallbacksOnSessionSwitch() {
        val b1ExchangeNoPin = ExchangeItem(
            id = "ex_legacy_b1",
            itemId = "item_legacy",
            type = ExchangeType.BORROW,
            title = "Drawing Tube",
            ownerName = "Owner",
            ownerUid = "uid_owner",
            borrowerName = "Borrower 1",
            borrowerUid = "uid_b1",
            pickupSpot = "Studio",
            duration = "1 Day",
            requestDate = "Yesterday",
            status = ExchangeStatus.HANDOVER_PENDING,
            pin = "",
            createdAtMillis = 1000L,
            updatedAtMillis = 1000L
        )

        var listenerNotifications = 0
        val listener: () -> Unit = { listenerNotifications++ }
        ExchangeRepository.registerListener(listener)
        try {
            // 1. Stale legacy fallback callback arriving after sign-out does not cache, notify, or callback
            ExchangeRepository.configureSessionForUnitTest(uid = null)
            var staleCallbackInvoked = false
            val signOutApplied = ExchangeRepository.applyHydratedBorrowPinOutcome(
                expectedUid = "uid_b1",
                currentAuthUid = null,
                exchangeId = "ex_legacy_b1",
                resolvedPin = "4321"
            ) { _, _ -> staleCallbackInvoked = true }
            assertFalse(signOutApplied)
            assertFalse(staleCallbackInvoked)
            assertEquals(0, listenerNotifications)
            assertNull(ExchangeRepository.getCachedBorrowPin("ex_legacy_b1"))

            // 2. Stale callback arriving after switching to uid_b2 does not touch uid_b2 state or notify
            ExchangeRepository.configureSessionForUnitTest(uid = "uid_b2")
            var switchCallbackInvoked = false
            val switchApplied = ExchangeRepository.applyHydratedBorrowPinOutcome(
                expectedUid = "uid_b1",
                currentAuthUid = "uid_b2",
                exchangeId = "ex_legacy_b1",
                resolvedPin = "4321"
            ) { _, _ -> switchCallbackInvoked = true }
            assertFalse(switchApplied)
            assertFalse(switchCallbackInvoked)
            assertEquals(0, listenerNotifications)
            assertNull(ExchangeRepository.getCachedBorrowPin("ex_legacy_b1"))

            // Stale error callback after switch also ignored
            val switchErrApplied = ExchangeRepository.applyHydratedBorrowPinOutcome(
                expectedUid = "uid_b1",
                currentAuthUid = "uid_b2",
                exchangeId = "ex_legacy_b1",
                resolvedPin = null,
                errorMessage = "Network error"
            ) { _, _ -> switchCallbackInvoked = true }
            assertFalse(switchErrApplied)
            assertFalse(switchCallbackInvoked)

            // 3. Matching active session uid_b1 hydrates legacy PIN, updates list, notifies, and calls back
            ExchangeRepository.configureSessionForUnitTest(
                uid = "uid_b1",
                exchanges = listOf(b1ExchangeNoPin)
            )
            var resolvedPin: String? = null
            var resolvedErr: String? = "unexpected"
            val activeApplied = ExchangeRepository.applyHydratedBorrowPinOutcome(
                expectedUid = "uid_b1",
                currentAuthUid = "uid_b1",
                exchangeId = "ex_legacy_b1",
                resolvedPin = "4321"
            ) { pin, err ->
                resolvedPin = pin
                resolvedErr = err
            }
            assertTrue(activeApplied)
            assertEquals("4321", resolvedPin)
            assertNull(resolvedErr)
            assertEquals(1, listenerNotifications)
            assertEquals("4321", ExchangeRepository.getCachedBorrowPin("ex_legacy_b1"))
            assertEquals("4321", ExchangeRepository.findById("ex_legacy_b1")?.pin)
        } finally {
            ExchangeRepository.unregisterListener(listener)
            ExchangeRepository.clearSession()
        }
    }

    @Test
    fun testCrit3Phase1_resolveRemoteBorrowSnapshot_refreshesStaleTermsAndEnforcesLatestDuration() {
        val hour = TimeManagementHelper.MILLIS_PER_HOUR
        val staleUiItem = CampusItem(
            id = "item_crit3_1",
            title = "Old Title",
            category = "BOOKS",
            priceLabel = "FREE",
            isFree = true,
            pickupSpot = "Old Spot",
            ownerName = "Old Owner",
            ownerUid = "uid_owner_real",
            department = "CS",
            maxDuration = "1 Week",
            securityDeposit = "None"
        )
        val templateExchange = ExchangeItem(
            id = "ex_crit3_template",
            itemId = staleUiItem.id,
            type = ExchangeType.BORROW,
            title = staleUiItem.title,
            category = staleUiItem.category,
            ownerName = staleUiItem.ownerName,
            ownerDept = staleUiItem.department,
            ownerUid = staleUiItem.ownerUid,
            borrowerName = "Borrower",
            borrowerUid = "uid_borrower",
            pickupSpot = staleUiItem.pickupSpot,
            duration = staleUiItem.maxDuration,
            priceLabel = staleUiItem.priceLabel,
            isFree = staleUiItem.isFree,
            securityDeposit = staleUiItem.securityDeposit,
            requestDate = "Just now",
            status = ExchangeStatus.AWAITING_RESPONSE,
            pin = "7420"
        )

        val latestServerItem = CampusItem(
            id = "item_crit3_1",
            title = "Updated Digital Multimeter",
            category = "LAB",
            priceLabel = "₹50/day",
            isFree = false,
            pickupSpot = "NRS Lab",
            ownerName = "Real Owner",
            ownerUid = "uid_owner_real",
            department = "IMSc.IT",
            maxDuration = "A Few Hours",
            securityDeposit = "₹500 (Refundable)"
        )

        // Duration valid under stale "1 Week" (2 days) MUST be rejected against latest "A Few Hours" (6h max)
        val (exceededExchange, exceededErr) = ExchangeRepository.resolveRemoteBorrowSnapshot(
            templateExchange = templateExchange,
            latestItem = latestServerItem,
            returnTime = "Within 2 days of pickup",
            requestedDurationMillis = 48L * hour
        )
        assertNull(exceededExchange)
        assertNotNull(exceededErr)

        // Missing, zero, below 2h, negative, and oversized returnText remote inputs must be rejected
        assertNotNull(ExchangeRepository.validateRemoteBorrowDuration("1 Day", null))
        assertNotNull(ExchangeRepository.validateRemoteBorrowDuration("1 Day", 0L))
        assertNotNull(ExchangeRepository.validateRemoteBorrowDuration("1 Day", 2L * hour - 1L))
        assertNotNull(ExchangeRepository.validateRemoteBorrowDuration("1 Day", -hour))
        assertNotNull(ExchangeRepository.validateRemoteBorrowDuration("Flexible", 7L * TimeManagementHelper.MILLIS_PER_DAY + 1L))
        val (overLengthRet, overLengthErr) = ExchangeRepository.resolveRemoteBorrowSnapshot(
            templateExchange = templateExchange,
            latestItem = latestServerItem,
            returnTime = "x".repeat(161),
            requestedDurationMillis = 2L * hour
        )
        assertNull(overLengthRet)
        assertNotNull(overLengthErr)
        val (blankRet, blankRetErr) = ExchangeRepository.resolveRemoteBorrowSnapshot(
            templateExchange = templateExchange,
            latestItem = latestServerItem,
            returnTime = "   ",
            requestedDurationMillis = 2L * hour
        )
        assertNull(blankRet)
        assertNotNull(blankRetErr)

        // Valid 4h duration refreshes EVERY snapshot term from latestServerItem
        val (refreshed, validErr) = ExchangeRepository.resolveRemoteBorrowSnapshot(
            templateExchange = templateExchange,
            latestItem = latestServerItem,
            returnTime = "Within 4 hours of pickup",
            requestedDurationMillis = 4L * hour
        )
        assertNull(validErr)
        assertNotNull(refreshed)
        assertEquals("Updated Digital Multimeter", refreshed?.title)
        assertEquals("LAB", refreshed?.category)
        assertEquals("₹50/day", refreshed?.priceLabel)
        assertEquals(false, refreshed?.isFree)
        assertEquals("₹500 (Refundable)", refreshed?.securityDeposit)
        assertEquals("NRS Lab", refreshed?.pickupSpot)
        assertEquals("A Few Hours", refreshed?.duration)
        assertEquals("Real Owner", refreshed?.ownerName)
        assertEquals("IMSc.IT", refreshed?.ownerDept)
        assertEquals(4L * hour, refreshed?.requestedDurationMillis)
        assertEquals("Within 4 hours of pickup", refreshed?.expectedReturnDate)

        // Legacy item missing optional fields uses consistent canonical defaults
        val legacyParsedItem = com.borrowbuddy.app.model.ItemRepository.mapToCampusItem(
            "legacy_item_id",
            mapOf("title" to "Legacy Tripod", "ownerUid" to "uid_owner_real")
        )
        assertNotNull(legacyParsedItem)
        val (legacySnapshot, legacyErr) = ExchangeRepository.resolveRemoteBorrowSnapshot(
            templateExchange = templateExchange,
            latestItem = legacyParsedItem!!,
            returnTime = "Within 1 day of pickup",
            requestedDurationMillis = 24L * hour
        )
        assertNull(legacyErr)
        assertEquals("Main Library", legacySnapshot?.pickupSpot)
        assertEquals("FREE", legacySnapshot?.priceLabel)
        assertEquals(true, legacySnapshot?.isFree)
        assertEquals("None", legacySnapshot?.securityDeposit)
        assertEquals("Up to 3 days", legacySnapshot?.duration)
    }

    @Test
    fun testMapToExchangeItem_parsesLifecycleTimestampsFromTimestampDateAndNumeric() {
        val createdMs = 1733000100000L
        val updatedMs = 1733000700000L
        val acceptedMs = 1733000200000L
        val declinedMs = 1733000250000L
        val handoverMs = 1733000300000L
        val returnInitMs = 1733000400000L
        val completedMs = 1733000500000L
        val cancelledMs = 1733000600000L

        val timestampMap = mapOf<String, Any>(
            "itemId" to "item_ts_all",
            "title" to "oscilloscope",
            "ownerUid" to "uid_owner",
            "borrowerUid" to "uid_borrower",
            "status" to "COMPLETED",
            "createdAt" to Timestamp(Date(createdMs)),
            "updatedAt" to Timestamp(Date(updatedMs)),
            "acceptedAt" to Timestamp(Date(acceptedMs)),
            "declinedAt" to Timestamp(Date(declinedMs)),
            "handoverAt" to Timestamp(Date(handoverMs)),
            "returnInitiatedAt" to Timestamp(Date(returnInitMs)),
            "completedAt" to Timestamp(Date(completedMs)),
            "cancelledAt" to Timestamp(Date(cancelledMs))
        )
        val parsedTs = ExchangeRepository.mapToExchangeItem("ex_ts_all", timestampMap, "uid_borrower")
        assertNotNull(parsedTs)
        assertEquals(createdMs, parsedTs?.createdAtMillis)
        assertEquals(updatedMs, parsedTs?.updatedAtMillis)
        assertEquals(acceptedMs, parsedTs?.acceptedAtMillis)
        assertEquals(declinedMs, parsedTs?.declinedAtMillis)
        assertEquals(handoverMs, parsedTs?.handoverAtMillis)
        assertEquals(returnInitMs, parsedTs?.returnInitiatedAtMillis)
        assertEquals(completedMs, parsedTs?.completedAtMillis)
        assertEquals(cancelledMs, parsedTs?.cancelledAtMillis)

        // Supports java.util.Date and legacy numeric epoch millis
        val dateAndNumericMap = mapOf<String, Any>(
            "itemId" to "item_ts_mixed",
            "title" to "Power Supply",
            "ownerUid" to "uid_owner",
            "borrowerUid" to "uid_borrower",
            "status" to "BORROWED",
            "createdAt" to Date(createdMs),
            "updatedAt" to updatedMs.toDouble(),
            "acceptedAt" to acceptedMs,
            "declinedAt" to Date(declinedMs),
            "handoverAt" to handoverMs.toDouble(),
            "returnInitiatedAt" to returnInitMs,
            "completedAt" to Date(completedMs),
            "cancelledAt" to cancelledMs
        )
        val parsedMixed = ExchangeRepository.mapToExchangeItem("ex_ts_mixed", dateAndNumericMap, "uid_owner")
        assertNotNull(parsedMixed)
        assertEquals(createdMs, parsedMixed?.createdAtMillis)
        assertEquals(updatedMs, parsedMixed?.updatedAtMillis)
        assertEquals(acceptedMs, parsedMixed?.acceptedAtMillis)
        assertEquals(declinedMs, parsedMixed?.declinedAtMillis)
        assertEquals(handoverMs, parsedMixed?.handoverAtMillis)
        assertEquals(returnInitMs, parsedMixed?.returnInitiatedAtMillis)
        assertEquals(completedMs, parsedMixed?.completedAtMillis)
        assertEquals(cancelledMs, parsedMixed?.cancelledAtMillis)

        // Missing, null, zero, negative, NaN, and non-numeric values parse safely to null
        val invalidMap = hashMapOf<String, Any?>(
            "itemId" to "item_ts_bad",
            "title" to "Tripod",
            "ownerUid" to "uid_owner",
            "borrowerUid" to "uid_borrower",
            "status" to "BORROWED",
            "acceptedAt" to null,
            "declinedAt" to 0L,
            "handoverAt" to -100L,
            "returnInitiatedAt" to Double.NaN,
            "completedAt" to "invalid-date",
            "cancelledAt" to Float.POSITIVE_INFINITY
        )
        @Suppress("UNCHECKED_CAST")
        val parsedInvalid = ExchangeRepository.mapToExchangeItem("ex_ts_bad", invalidMap as Map<String, Any>, "uid_borrower")
        assertNotNull(parsedInvalid)
        assertNull(parsedInvalid?.acceptedAtMillis)
        assertNull(parsedInvalid?.declinedAtMillis)
        assertNull(parsedInvalid?.handoverAtMillis)
        assertNull(parsedInvalid?.returnInitiatedAtMillis)
        assertNull(parsedInvalid?.completedAtMillis)
        assertNull(parsedInvalid?.cancelledAtMillis)
    }

    @Test
    fun testResolveHandoverAtMillis_prefersHandoverAtPreservesHistoryAndLegacyFallback() {
        val hour = TimeManagementHelper.MILLIS_PER_HOUR
        val handoverAt = 1733100000000L
        val newerUpdatedAt = handoverAt + 12L * hour
        val duration = 4L * hour

        // 1. New handoverAtMillis takes strict priority over updatedAtMillis
        val withHandoverAt = ExchangeItem(
            id = "ex_ho_priority",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Meter",
            ownerName = "Owner",
            ownerUid = "uid_owner",
            borrowerName = "Borrower",
            borrowerUid = "uid_borrower",
            pickupSpot = "Main Library",
            duration = "A Few Hours",
            requestDate = "Just now",
            status = ExchangeStatus.BORROWED,
            currentStepIndex = 4,
            requestedDurationMillis = duration,
            createdAtMillis = handoverAt - hour,
            updatedAtMillis = newerUpdatedAt,
            handoverAtMillis = handoverAt
        )
        assertEquals(handoverAt, ExchangeRepository.resolveHandoverAtMillis(withHandoverAt))
        assertEquals(handoverAt + duration, ExchangeRepository.calculateEffectiveDueAtMillis(withHandoverAt))

        val overdueWithHandoverAt = withHandoverAt.copy(status = ExchangeStatus.OVERDUE)
        assertEquals(handoverAt, ExchangeRepository.resolveHandoverAtMillis(overdueWithHandoverAt))

        // 2. Missing requestedDurationMillis never fabricates a deadline even with handoverAtMillis
        val missingDuration = withHandoverAt.copy(requestedDurationMillis = null)
        assertEquals(handoverAt, ExchangeRepository.resolveHandoverAtMillis(missingDuration))
        assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(missingDuration))

        // 3. Legacy BORROWED/OVERDUE falls back to updatedAtMillis without mutating handoverAtMillis
        val legacyBorrowed = withHandoverAt.copy(handoverAtMillis = null, updatedAtMillis = newerUpdatedAt)
        assertNull(legacyBorrowed.handoverAtMillis)
        assertEquals(newerUpdatedAt, ExchangeRepository.resolveHandoverAtMillis(legacyBorrowed))
        assertEquals(newerUpdatedAt + duration, ExchangeRepository.calculateEffectiveDueAtMillis(legacyBorrowed))

        val legacyNoTimestamps = legacyBorrowed.copy(updatedAtMillis = null)
        assertNull(ExchangeRepository.resolveHandoverAtMillis(legacyNoTimestamps))
        assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(legacyNoTimestamps))

        // 4. Transitioning through RETURN_PENDING -> COMPLETED preserves handoverAtMillis while returning null active handover
        ExchangeRepository.configureSessionForUnitTest("uid_borrower", listOf(withHandoverAt))
        try {
            var initOk = false
            ExchangeRepository.initiateReturn(withHandoverAt.id) { ok, _ -> initOk = ok }
            assertTrue(initOk)
            val returnPending = ExchangeRepository.findById(withHandoverAt.id)!!
            assertEquals(ExchangeStatus.RETURN_PENDING, returnPending.status)
            assertEquals(handoverAt, returnPending.handoverAtMillis)
            assertNull(ExchangeRepository.resolveHandoverAtMillis(returnPending))
            assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(returnPending))

            ExchangeRepository.configureSessionForUnitTest("uid_owner", listOf(returnPending.copy(type = ExchangeType.LEND)))
            var confirmOk = false
            ExchangeRepository.confirmReturn(withHandoverAt.id) { ok, _ -> confirmOk = ok }
            assertTrue(confirmOk)
            val completed = ExchangeRepository.findById(withHandoverAt.id)!!
            assertEquals(ExchangeStatus.COMPLETED, completed.status)
            assertEquals(handoverAt, completed.handoverAtMillis)
            assertNull(ExchangeRepository.resolveHandoverAtMillis(completed))
            assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(completed))
        } finally {
            ExchangeRepository.clearSession()
        }
    }

    @Test
    fun testResolveSnapshotSortTimestampMillis_handlesPendingServerTimestampsAndLegacyDocs() {
        val estimatedCreated = 1733200000000L
        val fallbackNow = 1733200500000L

        val baseExchange = ExchangeItem(
            id = "ex_sort_1",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Meter",
            ownerName = "Owner",
            borrowerName = "Borrower",
            pickupSpot = "Main Library",
            duration = "1 Day",
            requestDate = "Just now",
            status = ExchangeStatus.AWAITING_RESPONSE,
            createdAtMillis = estimatedCreated,
            updatedAtMillis = fallbackNow
        )

        // Estimated/server createdAt wins regardless of pending status
        assertEquals(
            estimatedCreated,
            ExchangeRepository.resolveSnapshotSortTimestampMillis(
                exchange = baseExchange,
                hasPendingWrites = true,
                fallbackNowMillis = fallbackNow
            )
        )

        // Pending write without createdAt estimate yet uses updatedAtMillis or fallbackNow instead of 0L
        val pendingNoEstimate = baseExchange.copy(createdAtMillis = null, updatedAtMillis = fallbackNow)
        assertEquals(
            fallbackNow,
            ExchangeRepository.resolveSnapshotSortTimestampMillis(
                exchange = pendingNoEstimate,
                hasPendingWrites = true,
                fallbackNowMillis = fallbackNow + 1000L
            )
        )
        val pendingNoTimestamps = pendingNoEstimate.copy(updatedAtMillis = null)
        assertEquals(
            fallbackNow,
            ExchangeRepository.resolveSnapshotSortTimestampMillis(
                exchange = pendingNoTimestamps,
                hasPendingWrites = true,
                fallbackNowMillis = fallbackNow
            )
        )

        // Settled legacy document genuinely lacking createdAt preserves 0L
        assertEquals(
            0L,
            ExchangeRepository.resolveSnapshotSortTimestampMillis(
                exchange = pendingNoEstimate,
                hasPendingWrites = false,
                fallbackNowMillis = fallbackNow
            )
        )
    }

    @Test
    fun testFirestoreWritePayloads_useServerTimestampTransformsAndNeverTouchOtherMilestones() {
        val serverTimestampSentinel = FieldValue.serverTimestamp()
        val allMilestones = setOf(
            "acceptedAt",
            "declinedAt",
            "handoverAt",
            "returnInitiatedAt",
            "completedAt",
            "cancelledAt"
        )

        val requestItem = ExchangeItem(
            id = "ex_fs_payload_1",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Scientific Calculator",
            ownerName = "Owner",
            ownerUid = "uid_owner",
            borrowerName = "Borrower",
            borrowerUid = "uid_borrower",
            pickupSpot = "Main Library",
            duration = "1 Day",
            requestDate = "Just now",
            handoverDate = "spoofed_on_client",
            expectedReturnDate = "Within 1 day of pickup",
            status = ExchangeStatus.AWAITING_RESPONSE,
            currentStepIndex = 1,
            pin = "7420",
            requestedDurationMillis = TimeManagementHelper.MILLIS_PER_DAY
        )

        val createPayload = ExchangeRepository.exchangeToFirestoreMap(requestItem, includePin = false)
        assertEquals(serverTimestampSentinel, createPayload["createdAt"])
        assertEquals(serverTimestampSentinel, createPayload["updatedAt"])
        assertEquals("", createPayload["handoverDate"])
        assertFalse(createPayload.containsKey("pin"))
        allMilestones.forEach { milestone ->
            assertFalse("Creation payload must not pre-seed $milestone", createPayload.containsKey(milestone))
        }

        val expectedTransitions = listOf(
            Triple(ExchangeRepository.TransitionAction.ACCEPT, ExchangeStatus.HANDOVER_PENDING to 3, "acceptedAt"),
            Triple(ExchangeRepository.TransitionAction.DECLINE, ExchangeStatus.DECLINED to 1, "declinedAt"),
            Triple(ExchangeRepository.TransitionAction.CONFIRM_HANDOVER, ExchangeStatus.BORROWED to 4, "handoverAt"),
            Triple(ExchangeRepository.TransitionAction.INITIATE_RETURN, ExchangeStatus.RETURN_PENDING to 5, "returnInitiatedAt"),
            Triple(ExchangeRepository.TransitionAction.CONFIRM_RETURN, ExchangeStatus.COMPLETED to 7, "completedAt"),
            Triple(ExchangeRepository.TransitionAction.CANCEL, ExchangeStatus.CANCELLED to 1, "cancelledAt")
        )

        expectedTransitions.forEach { (action, targetPair, expectedMilestone) ->
            val (targetStatus, targetStep) = targetPair
            val updates = ExchangeRepository.buildFirestoreTransitionUpdates(
                action = action,
                targetStatus = targetStatus,
                targetStepIndex = targetStep,
                existingHandoverDate = if (action == ExchangeRepository.TransitionAction.CONFIRM_HANDOVER) "" else null,
                verifiedPin = if (action == ExchangeRepository.TransitionAction.CONFIRM_HANDOVER) "7420" else null,
                verificationMethod = if (action == ExchangeRepository.TransitionAction.CONFIRM_HANDOVER) HandoverVerificationMethod.QR_SCAN else null
            )

            assertEquals(targetStatus.name, updates["status"])
            assertEquals(targetStep, updates["currentStepIndex"])
            assertEquals(serverTimestampSentinel, updates["updatedAt"])
            assertEquals(serverTimestampSentinel, updates[expectedMilestone])
            assertFalse(updates.containsKey("createdAt"))
            (allMilestones - expectedMilestone).forEach { otherMilestone ->
                assertFalse(
                    "Transition $action must not touch unrelated milestone $otherMilestone",
                    updates.containsKey(otherMilestone)
                )
            }
        }

        // Local milestone tracking preserves existing handoverAtMillis and never fabricates missing legacy handoverAtMillis
        val existingHandover = 1733100020000L
        val withHandover = requestItem.copy(
            status = ExchangeStatus.BORROWED,
            handoverAtMillis = existingHandover
        )
        val afterReturnInit = ExchangeRepository.applyMilestoneTimestampToLocalExchange(
            item = withHandover,
            action = ExchangeRepository.TransitionAction.INITIATE_RETURN,
            nowMillis = existingHandover + 10_000L
        )
        assertEquals(existingHandover, afterReturnInit.handoverAtMillis)
        assertEquals(existingHandover + 10_000L, afterReturnInit.returnInitiatedAtMillis)

        val legacyWithoutHandover = requestItem.copy(status = ExchangeStatus.BORROWED, handoverAtMillis = null)
        val legacyAfterReturn = ExchangeRepository.applyMilestoneTimestampToLocalExchange(
            item = legacyWithoutHandover,
            action = ExchangeRepository.TransitionAction.CONFIRM_RETURN,
            nowMillis = existingHandover + 20_000L
        )
        assertNull(legacyAfterReturn.handoverAtMillis)
        assertEquals(existingHandover + 20_000L, legacyAfterReturn.completedAtMillis)
    }

    @Test
    fun testBorrowerAcknowledgement_serializationDeserializationLegacyImmutabilityAndStaleListingDetection() {
        val serverTimestampSentinel = com.google.firebase.firestore.FieldValue.serverTimestamp()
        val ackTsMillis = 1733600000000L

        // 1. Firestore serialization writes explicit acknowledgement + version + serverTimestamp
        val acknowledgedItem = ExchangeItem(
            id = "ex_ack_1",
            itemId = "item_ack_1",
            type = ExchangeType.BORROW,
            title = "Scientific Calculator",
            ownerName = "Owner",
            ownerUid = "uid_owner",
            borrowerName = "Borrower",
            borrowerUid = "uid_borrower",
            pickupSpot = "Main Library",
            duration = "1 Day",
            requestDate = "Just now",
            expectedReturnDate = "Within 1 day of pickup",
            status = ExchangeStatus.AWAITING_RESPONSE,
            pin = "7420",
            requestedDurationMillis = TimeManagementHelper.MILLIS_PER_DAY,
            borrowerAcknowledged = true,
            borrowerAcknowledgementVersion = com.borrowbuddy.app.model.LegalDocuments.CURRENT_POLICY_VERSION,
            borrowerAcknowledgedAtMillis = ackTsMillis
        )
        val localMap = ExchangeRepository.exchangeToMap(acknowledgedItem, createdAtMillis = 1000L, includePin = false)
        assertEquals(true, localMap["borrowerAcknowledged"])
        assertEquals("1.0", localMap["borrowerAcknowledgementVersion"])
        assertEquals(ackTsMillis, localMap["borrowerAcknowledgedAt"])

        val firestoreMap = ExchangeRepository.exchangeToFirestoreMap(acknowledgedItem, includePin = false)
        assertEquals(true, firestoreMap["borrowerAcknowledged"])
        assertEquals("1.0", firestoreMap["borrowerAcknowledgementVersion"])
        assertEquals(serverTimestampSentinel, firestoreMap["borrowerAcknowledgedAt"])

        // Unacknowledged items are never silently flipped to true
        val unacknowledgedItem = acknowledgedItem.copy(
            borrowerAcknowledged = false,
            borrowerAcknowledgementVersion = "",
            borrowerAcknowledgedAtMillis = null
        )
        val unackMap = ExchangeRepository.exchangeToFirestoreMap(unacknowledgedItem, includePin = false)
        assertEquals(false, unackMap["borrowerAcknowledged"])
        assertEquals("", unackMap["borrowerAcknowledgementVersion"])

        // 2. Deserialization supports Timestamp, Date, numeric millis, and safe legacy defaults
        val parsedTimestampDoc = ExchangeRepository.mapToExchangeItem(
            id = "ex_parsed_ts",
            data = mapOf(
                "itemId" to "item_ack_1",
                "title" to "Scientific Calculator",
                "ownerUid" to "uid_owner",
                "borrowerUid" to "uid_borrower",
                "borrowerAcknowledged" to true,
                "borrowerAcknowledgementVersion" to "1.0",
                "borrowerAcknowledgedAt" to com.google.firebase.Timestamp(java.util.Date(ackTsMillis))
            ),
            currentUserUid = "uid_borrower"
        )!!
        assertTrue(parsedTimestampDoc.borrowerAcknowledged)
        assertEquals("1.0", parsedTimestampDoc.borrowerAcknowledgementVersion)
        assertEquals(ackTsMillis, parsedTimestampDoc.borrowerAcknowledgedAtMillis)

        val parsedDateDoc = ExchangeRepository.mapToExchangeItem(
            id = "ex_parsed_date",
            data = mapOf(
                "itemId" to "item_ack_1",
                "title" to "Scientific Calculator",
                "ownerUid" to "uid_owner",
                "borrowerUid" to "uid_borrower",
                "borrowerAcknowledged" to true,
                "borrowerAcknowledgementVersion" to " 1.0 ",
                "borrowerAcknowledgedAt" to java.util.Date(ackTsMillis)
            ),
            currentUserUid = "uid_borrower"
        )!!
        assertTrue(parsedDateDoc.borrowerAcknowledged)
        assertEquals("1.0", parsedDateDoc.borrowerAcknowledgementVersion)
        assertEquals(ackTsMillis, parsedDateDoc.borrowerAcknowledgedAtMillis)

        val legacyOrMalformedDoc = ExchangeRepository.mapToExchangeItem(
            id = "ex_legacy_no_ack",
            data = mapOf(
                "itemId" to "item_ack_1",
                "title" to "Scientific Calculator",
                "ownerUid" to "uid_owner",
                "borrowerUid" to "uid_borrower",
                "borrowerAcknowledged" to "true" // malformed non-boolean must not convert to true
            ),
            currentUserUid = "uid_borrower"
        )!!
        assertFalse(legacyOrMalformedDoc.borrowerAcknowledged)
        assertEquals("", legacyOrMalformedDoc.borrowerAcknowledgementVersion)
        assertNull(legacyOrMalformedDoc.borrowerAcknowledgedAtMillis)

        // 3. Explicit acknowledgement validation & transition immutability
        assertNotNull(ExchangeRepository.validateBorrowerAcknowledgement(false))
        assertNull(ExchangeRepository.validateBorrowerAcknowledgement(true))

        ExchangeRepository.TransitionAction.entries.forEach { action ->
            val targetStatus = when (action) {
                ExchangeRepository.TransitionAction.ACCEPT -> ExchangeStatus.HANDOVER_PENDING
                ExchangeRepository.TransitionAction.DECLINE -> ExchangeStatus.DECLINED
                ExchangeRepository.TransitionAction.CONFIRM_HANDOVER -> ExchangeStatus.BORROWED
                ExchangeRepository.TransitionAction.INITIATE_RETURN -> ExchangeStatus.RETURN_PENDING
                ExchangeRepository.TransitionAction.CONFIRM_RETURN -> ExchangeStatus.COMPLETED
                ExchangeRepository.TransitionAction.CANCEL -> ExchangeStatus.CANCELLED
            }
            val updates = ExchangeRepository.buildFirestoreTransitionUpdates(
                action = action,
                targetStatus = targetStatus,
                targetStepIndex = ExchangeRepository.stepIndexForStatus(targetStatus),
                existingHandoverDate = if (action == ExchangeRepository.TransitionAction.CONFIRM_HANDOVER) "" else null,
                verifiedPin = if (action == ExchangeRepository.TransitionAction.CONFIRM_HANDOVER) "7420" else null,
                verificationMethod = if (action == ExchangeRepository.TransitionAction.CONFIRM_HANDOVER) HandoverVerificationMethod.QR_SCAN else null
            )
            assertFalse(updates.containsKey("borrowerAcknowledged"))
            assertFalse(updates.containsKey("borrowerAcknowledgementVersion"))
            assertFalse(updates.containsKey("borrowerAcknowledgedAt"))
        }

        // 4. Stale listing detection rejects requests when owner modified key listing terms after sheet opened
        val reviewedItem = CampusItem(
            id = "item_stale_1",
            title = "Digital Multimeter",
            condition = "Like New",
            ownerUid = "uid_owner",
            ownerName = "Owner A",
            pickupSpot = "Main Library",
            pickupLocationId = "GU_CENTRAL_LIBRARY_MAIN_ENTRANCE",
            isFree = true,
            priceLabel = "FREE",
            securityDeposit = "None",
            maxDuration = "Up to 3 days"
        )
        val unchangedLatest = reviewedItem.copy(title = "  Digital Multimeter ")
        assertNull(ExchangeRepository.validateReviewedListingMatchesLatest(reviewedItem, unchangedLatest))

        val staleVariants = listOf(
            reviewedItem.copy(title = "Changed Title"),
            reviewedItem.copy(condition = "Used"),
            reviewedItem.copy(ownerUid = "uid_owner_2"),
            reviewedItem.copy(ownerName = "Owner B"),
            reviewedItem.copy(pickupSpot = "NRS Lab"),
            reviewedItem.copy(pickupLocationId = "GU_NRS_LAB"),
            reviewedItem.copy(isFree = false, priceLabel = "₹50/day"),
            reviewedItem.copy(securityDeposit = "₹500"),
            reviewedItem.copy(maxDuration = "1 Day")
        )
        staleVariants.forEach { modifiedLatest ->
            val err = ExchangeRepository.validateReviewedListingMatchesLatest(reviewedItem, modifiedLatest)
            assertNotNull("Expected stale listing error when owner modified terms", err)

            val (snap, snapErr) = ExchangeRepository.resolveRemoteBorrowSnapshot(
                templateExchange = acknowledgedItem,
                latestItem = modifiedLatest,
                returnTime = "Within 1 day of pickup",
                requestedDurationMillis = TimeManagementHelper.MILLIS_PER_DAY,
                reviewedItem = reviewedItem
            )
            assertNull(snap)
            assertEquals(err, snapErr)
        }
    }
}
