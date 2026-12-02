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

        // Flexible -> any valid positive duration allowed; null/zero/negative still rejected
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 2L * hour))
        assertNull(ExchangeRepository.validateRequestedBorrowDuration("Flexible", 30L * day))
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
}
