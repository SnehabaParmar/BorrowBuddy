package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.ui.HandoverVerificationResult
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
}
