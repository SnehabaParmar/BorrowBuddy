package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.OwnerListingBadgeStatus
import com.borrowbuddy.app.model.StudentProfileRepository
import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.util.TimeManagementHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OwnerPauseResumeTest {

    @Before
    fun setUp() {
        ExchangeRepository.clearSession()
        StudentProfileRepository.clearSession()
    }

    @After
    fun tearDown() {
        ExchangeRepository.clearSession()
        StudentProfileRepository.clearSession()
    }

    @Test
    fun ownerBadgeStates_resolveAllSixRequiredLabelsAccurately() {
        val now = 1_796_200_000_000L
        val ownerUid = "owner_badge_1"
        val baseItem = CampusItem(
            id = "badge_item_1",
            title = "Scientific Calculator",
            ownerUid = ownerUid,
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = now - TimeManagementHelper.MILLIS_PER_HOUR,
            availableUntilMillis = now + 2L * TimeManagementHelper.MILLIS_PER_HOUR
        )

        val available = ItemRepository.resolveOwnerListingUiState(
            item = baseItem,
            currentUid = ownerUid,
            hasActiveExchange = false,
            nowMillis = now
        )
        assertEquals(OwnerListingBadgeStatus.AVAILABLE, available.badgeStatus)
        assertEquals("Available", available.badgeLabel)
        assertTrue(available.canToggleAvailability)
        assertEquals("Pause Listing", available.toggleButtonText)
        assertFalse(available.targetIsAvailableOnToggle)

        val paused = ItemRepository.resolveOwnerListingUiState(
            item = baseItem.copy(isAvailable = false),
            currentUid = ownerUid,
            hasActiveExchange = false,
            nowMillis = now
        )
        assertEquals(OwnerListingBadgeStatus.PAUSED, paused.badgeStatus)
        assertEquals("Paused", paused.badgeLabel)
        assertTrue(paused.canToggleAvailability)
        assertEquals("Resume Listing", paused.toggleButtonText)
        assertTrue(paused.targetIsAvailableOnToggle)

        val upcoming = ItemRepository.resolveOwnerListingUiState(
            item = baseItem.copy(
                availableFromMillis = now + TimeManagementHelper.MILLIS_PER_HOUR,
                availableUntilMillis = now + 5L * TimeManagementHelper.MILLIS_PER_HOUR
            ),
            currentUid = ownerUid,
            hasActiveExchange = false,
            nowMillis = now
        )
        assertEquals(OwnerListingBadgeStatus.UPCOMING, upcoming.badgeStatus)
        assertEquals("Upcoming", upcoming.badgeLabel)
        assertTrue(upcoming.canToggleAvailability)

        val expired = ItemRepository.resolveOwnerListingUiState(
            item = baseItem.copy(
                availableFromMillis = now - 4L * TimeManagementHelper.MILLIS_PER_HOUR,
                availableUntilMillis = now
            ),
            currentUid = ownerUid,
            hasActiveExchange = false,
            nowMillis = now
        )
        assertEquals(OwnerListingBadgeStatus.EXPIRED, expired.badgeStatus)
        assertEquals("Availability ended", expired.badgeLabel)
        assertTrue(expired.canToggleAvailability)

        val reserved = ItemRepository.resolveOwnerListingUiState(
            item = baseItem.copy(isAvailable = false),
            currentUid = ownerUid,
            hasActiveExchange = true,
            activeExchangeStatus = ExchangeStatus.ACCEPTED,
            nowMillis = now
        )
        assertEquals(OwnerListingBadgeStatus.RESERVED, reserved.badgeStatus)
        assertEquals("Reserved", reserved.badgeLabel)
        assertFalse(reserved.canToggleAvailability)

        val handoverPending = ItemRepository.resolveOwnerListingUiState(
            item = baseItem.copy(isAvailable = false),
            currentUid = ownerUid,
            hasActiveExchange = true,
            activeExchangeStatus = ExchangeStatus.HANDOVER_PENDING,
            nowMillis = now
        )
        assertEquals(OwnerListingBadgeStatus.HANDOVER_IN_PROGRESS, handoverPending.badgeStatus)
        assertEquals("Handover in progress", handoverPending.badgeLabel)
        assertFalse(handoverPending.canToggleAvailability)

        listOf(ExchangeStatus.BORROWED, ExchangeStatus.RETURN_PENDING, ExchangeStatus.OVERDUE).forEach { status ->
            val lentOut = ItemRepository.resolveOwnerListingUiState(
                item = baseItem.copy(isAvailable = false),
                currentUid = ownerUid,
                hasActiveExchange = true,
                activeExchangeStatus = status,
                nowMillis = now
            )
            assertEquals(OwnerListingBadgeStatus.LENT_OUT, lentOut.badgeStatus)
            assertEquals("Currently lent out", lentOut.badgeLabel)
            assertFalse(lentOut.canToggleAvailability)
        }
    }

    @Test
    fun ownershipRestrictions_onlyOwnerCanPauseOrResumeListing() {
        val ownerUid = "user_current"
        val item = CampusItem(
            id = "own_toggle_1",
            title = "Digital Multimeter",
            ownerUid = ownerUid,
            isAvailable = true
        )
        StudentProfileRepository.addCurrentUserItem(item)

        // Non-owner UI state hides toggle and disables action
        val nonOwnerState = ItemRepository.resolveOwnerListingUiState(
            item = item,
            currentUid = "other_student_uid",
            hasActiveExchange = false
        )
        assertFalse(nonOwnerState.isOwner)
        assertFalse(nonOwnerState.showToggleControl)
        assertFalse(nonOwnerState.canToggleAvailability)
        assertNotNull(nonOwnerState.toggleDisabledReason)

        // Non-owner call to updateItemAvailability is rejected without modifying cached item
        var nonOwnerSuccess = true
        var nonOwnerErr: String? = null
        ItemRepository.updateItemAvailability(
            item = item,
            isAvailable = false,
            actorUid = "other_student_uid"
        ) { ok, err ->
            nonOwnerSuccess = ok
            nonOwnerErr = err
        }
        assertFalse(nonOwnerSuccess)
        assertTrue(nonOwnerErr?.contains("owner", ignoreCase = true) == true)
        assertTrue(StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }.isAvailable)

        // Blank/unauthenticated actor also rejected
        var blankSuccess = true
        ItemRepository.updateItemAvailability(item = item, isAvailable = false, actorUid = "  ") { ok, _ ->
            blankSuccess = ok
        }
        assertFalse(blankSuccess)
        assertTrue(StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }.isAvailable)

        // Real owner succeeds
        var ownerSuccess = false
        var ownerErr: String? = "err"
        ItemRepository.updateItemAvailability(
            item = item,
            isAvailable = false,
            actorUid = ownerUid
        ) { ok, err ->
            ownerSuccess = ok
            ownerErr = err
        }
        assertTrue(ownerSuccess)
        assertNull(ownerErr)
        assertFalse(StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }.isAvailable)
    }

    @Test
    fun activeExchangeRestrictions_disableAndRejectPauseResumeAcrossAllActiveStatuses() {
        val ownerUid = "owner_lock_1"
        val item = CampusItem(
            id = "active_lock_item",
            title = "Arduino Kit",
            ownerUid = ownerUid,
            isAvailable = true
        )
        StudentProfileRepository.addCurrentUserItem(item)

        val activeStatuses = listOf(
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING,
            ExchangeStatus.BORROWED,
            ExchangeStatus.RETURN_PENDING,
            ExchangeStatus.OVERDUE
        )
        activeStatuses.forEach { activeStatus ->
            val state = ItemRepository.resolveOwnerListingUiState(
                item = item,
                currentUid = ownerUid,
                hasActiveExchange = true,
                activeExchangeStatus = activeStatus
            )
            assertFalse("Expected pause/resume disabled for $activeStatus", state.canToggleAvailability)
            assertEquals("Exchange Active", state.toggleButtonText)
            assertNotNull(state.toggleDisabledReason)

            val guardError = ItemRepository.validateOwnerAvailabilityToggle(
                item = item,
                actorUid = ownerUid,
                hasActiveExchange = true
            )
            assertNotNull("Expected guard error for $activeStatus", guardError)
        }

        // End-to-end with ExchangeRepository active exchange blocking updateItemAvailability
        val req = ExchangeRepository.addBorrowRequest(item, "Within 6 hours of pickup", "", "2468")
        ExchangeRepository.acceptRequest(req.id) { _, _ -> }
        assertFalse(ExchangeRepository.isItemAvailable(item.id))

        var attemptOk = true
        var attemptErr: String? = null
        ItemRepository.updateItemAvailability(item = item, isAvailable = false, actorUid = ownerUid) { ok, err ->
            attemptOk = ok
            attemptErr = err
        }
        assertFalse(attemptOk)
        assertTrue(attemptErr?.contains("active exchange", ignoreCase = true) == true)

        // Complete exchange lifecycle -> pause/resume becomes unlocked again
        ExchangeRepository.confirmHandoverWithVerification(req.id, "2468", HandoverVerificationMethod.MANUAL_OTP)
        ExchangeRepository.initiateReturn(req.id)
        ExchangeRepository.confirmReturn(req.id)
        assertTrue(ExchangeRepository.isItemAvailable(item.id))

        var unlockedOk = false
        ItemRepository.updateItemAvailability(item = item, isAvailable = false, actorUid = ownerUid) { ok, _ ->
            unlockedOk = ok
        }
        assertTrue(unlockedOk)
        assertFalse(StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }.isAvailable)
    }

    @Test
    fun pauseAndResume_preservesMyListingsVisibilityWindowAndPendingRequests() {
        val now = System.currentTimeMillis()
        val ownerUid = "owner_vis_1"
        val item = CampusItem(
            id = "vis_item_1",
            title = "Tripod Stand",
            ownerUid = ownerUid,
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = now + TimeManagementHelper.MILLIS_PER_HOUR,
            availableUntilMillis = now + 5L * TimeManagementHelper.MILLIS_PER_HOUR
        )
        StudentProfileRepository.addCurrentUserItem(item)

        // Pause item -> stays visible in owner My Listings with PAUSED badge, bounds preserved
        var pauseOk = false
        ItemRepository.updateItemAvailability(item = item, isAvailable = false, actorUid = ownerUid) { ok, _ ->
            pauseOk = ok
        }
        assertTrue(pauseOk)
        val cachedPaused = StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }
        assertFalse(cachedPaused.isAvailable)
        assertEquals(item.availableFromMillis, cachedPaused.availableFromMillis)
        assertEquals(item.availableUntilMillis, cachedPaused.availableUntilMillis)
        assertEquals(
            OwnerListingBadgeStatus.PAUSED,
            ItemRepository.resolveOwnerListingUiState(cachedPaused, ownerUid, hasActiveExchange = false, nowMillis = now).badgeStatus
        )

        // Resume item -> UPCOMING window resumes as Upcoming (not prematurely Available)
        var resumeOk = false
        ItemRepository.updateItemAvailability(item = cachedPaused, isAvailable = true, actorUid = ownerUid) { ok, _ ->
            resumeOk = ok
        }
        assertTrue(resumeOk)
        val cachedResumed = StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }
        assertTrue(cachedResumed.isAvailable)
        assertEquals(
            OwnerListingBadgeStatus.UPCOMING,
            ItemRepository.resolveOwnerListingUiState(cachedResumed, ownerUid, hasActiveExchange = false, nowMillis = now).badgeStatus
        )
        assertEquals(
            OwnerListingBadgeStatus.EXPIRED,
            ItemRepository.resolveOwnerListingUiState(
                cachedResumed,
                ownerUid,
                hasActiveExchange = false,
                nowMillis = item.availableUntilMillis!!
            ).badgeStatus
        )

        // Pausing an item with a pending (not yet accepted) AWAITING_RESPONSE request does not alter the exchange
        val borrowableItem = CampusItem(id = "vis_item_2", title = "Lab Coat", ownerUid = ownerUid, isAvailable = true)
        StudentProfileRepository.addCurrentUserItem(borrowableItem)
        val pendingReq = ExchangeRepository.addBorrowRequest(borrowableItem, "1 day after pickup", "Need for lab", "1357")
        assertEquals(ExchangeStatus.AWAITING_RESPONSE, ExchangeRepository.findById(pendingReq.id)?.status)

        var pauseWithPendingOk = false
        ItemRepository.updateItemAvailability(item = borrowableItem, isAvailable = false, actorUid = ownerUid) { ok, _ ->
            pauseWithPendingOk = ok
        }
        assertTrue(pauseWithPendingOk)
        assertEquals(ExchangeStatus.AWAITING_RESPONSE, ExchangeRepository.findById(pendingReq.id)?.status)
    }
}
