package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.StudentProfileRepository
import com.borrowbuddy.app.ui.ExploreFilterCriteria
import com.borrowbuddy.app.ui.ExploreLocationCoordinator
import com.borrowbuddy.app.ui.ExploreSortOption
import com.borrowbuddy.app.ui.FilterCriteria
import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.ui.HomeLocationCoordinator
import com.borrowbuddy.app.ui.ItemDetailBottomSheetFragment
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import com.borrowbuddy.app.util.ListingAvailabilityStatus
import com.borrowbuddy.app.util.TimeManagementHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ListingAvailabilityEvaluationTest {

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val windowStart: Long = ZonedDateTime.of(2026, 12, 5, 9, 0, 0, 0, istZone)
        .toInstant()
        .toEpochMilli()
    private val windowEnd: Long = ZonedDateTime.of(2026, 12, 5, 17, 0, 0, 0, istZone)
        .toInstant()
        .toEpochMilli()

    @Test
    fun evaluateAvailability_handlesAllStatusesBoundariesLegacyAndActivePrecedence() {
        val manualItem = CampusItem(
            id = "eval_manual",
            title = "Manual Item",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_MANUAL,
            availableFromMillis = windowEnd + 10_000L,
            availableUntilMillis = windowStart - 10_000L
        )
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            ItemRepository.evaluateAvailability(manualItem, hasActiveExchange = false, nowMillis = windowStart)
        )

        val legacyItem = CampusItem(id = "eval_legacy", title = "Legacy Textbook")
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            ItemRepository.evaluateAvailability(legacyItem, hasActiveExchange = false, nowMillis = windowStart)
        )

        val pausedItem = CampusItem(
            id = "eval_paused",
            title = "Paused Tripod",
            isAvailable = false,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = windowStart,
            availableUntilMillis = windowEnd
        )
        assertEquals(
            ListingAvailabilityStatus.PAUSED,
            ItemRepository.evaluateAvailability(pausedItem, hasActiveExchange = false, nowMillis = windowStart + 1_000L)
        )

        val scheduledItem = CampusItem(
            id = "eval_scheduled",
            title = "Lab Microscope",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = windowStart,
            availableUntilMillis = windowEnd
        )
        // Before start -> UPCOMING
        assertEquals(
            ListingAvailabilityStatus.UPCOMING,
            ItemRepository.evaluateAvailability(scheduledItem, hasActiveExchange = false, nowMillis = windowStart - 1L)
        )
        // Start boundary is inclusive -> AVAILABLE
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            ItemRepository.evaluateAvailability(scheduledItem, hasActiveExchange = false, nowMillis = windowStart)
        )
        // Inside window -> AVAILABLE
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            ItemRepository.evaluateAvailability(scheduledItem, hasActiveExchange = false, nowMillis = windowEnd - 1L)
        )
        // End boundary is exclusive -> EXPIRED
        assertEquals(
            ListingAvailabilityStatus.EXPIRED,
            ItemRepository.evaluateAvailability(scheduledItem, hasActiveExchange = false, nowMillis = windowEnd)
        )

        // Active exchange takes precedence over PAUSED, UPCOMING, EXPIRED, and AVAILABLE
        assertEquals(
            ListingAvailabilityStatus.LENT_OUT,
            ItemRepository.evaluateAvailability(pausedItem, hasActiveExchange = true, nowMillis = windowStart + 1_000L)
        )
        assertEquals(
            ListingAvailabilityStatus.LENT_OUT,
            ItemRepository.evaluateAvailability(scheduledItem, hasActiveExchange = true, nowMillis = windowStart - 1_000L)
        )
        assertEquals(
            ListingAvailabilityStatus.LENT_OUT,
            ItemRepository.evaluateAvailability(scheduledItem, hasActiveExchange = true, nowMillis = windowEnd + 1_000L)
        )
    }

    @Test
    fun homeAndExploreCoordinators_filterUnavailableItemsWithoutMutatingOrBreakingLocationSorting() {
        ExchangeRepository.clearSession()
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!
        val ksSchool = CampusPickupLocationDirectory.getLocationById("GU_KS_SCHOOL_MAIN_ENTRANCE")!!
        val rollwala = CampusPickupLocationDirectory.getLocationById("GU_ROLLWALA_CC")!!

        val activeTimeItem = CampusItem(
            id = "feed_active_time",
            title = "Active Calculator",
            category = "TECH",
            pickupSpot = rollwala.name,
            pickupLocationId = rollwala.id,
            rating = "★ 5.0",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = windowStart,
            availableUntilMillis = windowEnd,
            createdAt = 5000L
        )
        val manualCloserItem = CampusItem(
            id = "feed_manual_closer",
            title = "Manual Closer Book",
            category = "BOOKS",
            pickupSpot = ksSchool.name,
            pickupLocationId = ksSchool.id,
            rating = "★ 4.9",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_MANUAL,
            createdAt = 4000L
        )
        val pausedItem = CampusItem(
            id = "feed_paused",
            title = "Paused Calculator",
            category = "TECH",
            pickupSpot = ksSchool.name,
            pickupLocationId = ksSchool.id,
            rating = "★ 5.0",
            isAvailable = false
        )
        val upcomingItem = CampusItem(
            id = "feed_upcoming",
            title = "Upcoming Tripod",
            category = "EVENT",
            pickupSpot = ksSchool.name,
            pickupLocationId = ksSchool.id,
            rating = "★ 5.0",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = windowStart + 2L * TimeManagementHelper.MILLIS_PER_HOUR,
            availableUntilMillis = windowEnd
        )
        val expiredItem = CampusItem(
            id = "feed_expired",
            title = "Expired Drafter",
            category = "LAB",
            pickupSpot = ksSchool.name,
            pickupLocationId = ksSchool.id,
            rating = "★ 5.0",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = windowStart - 4L * TimeManagementHelper.MILLIS_PER_HOUR,
            availableUntilMillis = windowStart
        )

        val allFeed = listOf(activeTimeItem, manualCloserItem, pausedItem, upcomingItem, expiredItem)
        val atWindowStart = windowStart

        val homeState = HomeLocationCoordinator.computeDisplayState(
            allItems = allFeed,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude,
            nowMillis = atWindowStart
        )
        // Sorted closest-first (KS School before Rollwala), excluding paused, upcoming, expired
        assertEquals(listOf("feed_manual_closer", "feed_active_time"), homeState.displayedItems.map { it.id })
        assertTrue(homeState.distanceLabels.containsKey("feed_manual_closer"))
        assertTrue(homeState.distanceLabels.containsKey("feed_active_time"))
        assertEquals(true, pausedItem.isAvailable.let { !it }) // Source objects remain untouched

        // Re-evaluating at windowEnd automatically drops activeTimeItem without mutating it
        val homeAfterExpiry = HomeLocationCoordinator.computeDisplayState(
            allItems = allFeed,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude,
            nowMillis = windowEnd
        )
        assertEquals(listOf("feed_manual_closer"), homeAfterExpiry.displayedItems.map { it.id })
        assertEquals(windowEnd, activeTimeItem.availableUntilMillis)

        val exploreState = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = allFeed,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(sortBy = ExploreSortOption.NEAREST_FIRST),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude,
            nowMillis = atWindowStart
        )
        assertEquals(listOf("feed_manual_closer", "feed_active_time"), exploreState.displayedItems.map { it.id })
        assertEquals(listOf("feed_active_time", "feed_manual_closer"), exploreState.trendingItems.map { it.id })
    }

    @Test
    fun studentProfileRepository_filtersPublicAvailabilityWhilePreservingOwnerVisibility() {
        ExchangeRepository.clearSession()
        val pausedOwned = CampusItem(
            id = "own_paused_1",
            title = "Paused Projector",
            ownerUid = "user_current",
            isAvailable = false
        )
        val expiredOwned = CampusItem(
            id = "own_expired_1",
            title = "Expired Lab Manual",
            ownerUid = "user_current",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
            availableFromMillis = windowStart - 2L * TimeManagementHelper.MILLIS_PER_DAY,
            availableUntilMillis = windowStart
        )
        val activeOwned = CampusItem(
            id = "own_active_1",
            title = "Active Oscilloscope",
            ownerUid = "user_current",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = windowStart,
            availableUntilMillis = windowEnd
        )

        StudentProfileRepository.addCurrentUserItem(pausedOwned)
        StudentProfileRepository.addCurrentUserItem(expiredOwned)
        StudentProfileRepository.addCurrentUserItem(activeOwned)

        // Owner management retains paused and expired items
        val ownerManagedIds = StudentProfileRepository.getCurrentUserItems().map { it.id }
        assertTrue(ownerManagedIds.containsAll(listOf("own_paused_1", "own_expired_1", "own_active_1")))

        // Public/available listing filtering excludes paused, expired, and upcoming items
        val availableIds = StudentProfileRepository.filterAvailableStudentItems(
            listOf(pausedOwned, expiredOwned, activeOwned),
            nowMillis = windowStart + 1_000L
        ).map { it.id }
        assertEquals(listOf("own_active_1"), availableIds)

        StudentProfileRepository.clearSession()
    }

    @Test
    fun itemDetailBottomSheet_resolvesDisabledReasonsAndOwnerStateAccurately() {
        val scheduledItem = CampusItem(
            id = "detail_item_1",
            title = "DSLR Camera",
            ownerUid = "owner_1",
            isAvailable = true,
            availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            availableFromMillis = windowStart,
            availableUntilMillis = windowEnd
        )

        val availableState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = scheduledItem,
            currentUid = "borrower_1",
            hasActiveExchange = false,
            nowMillis = windowStart,
            zoneId = istZone
        )
        assertTrue(availableState.isBorrowEnabled)
        assertEquals("Request to Borrow", availableState.buttonText)
        assertNull(availableState.explanationText)

        val pausedState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = scheduledItem.copy(isAvailable = false),
            currentUid = "borrower_1",
            hasActiveExchange = false,
            nowMillis = windowStart,
            zoneId = istZone
        )
        assertFalse(pausedState.isBorrowEnabled)
        assertEquals("Paused by owner", pausedState.explanationText)

        val lentOutState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = scheduledItem.copy(isAvailable = false),
            currentUid = "borrower_1",
            hasActiveExchange = true,
            nowMillis = windowStart,
            zoneId = istZone
        )
        assertFalse(lentOutState.isBorrowEnabled)
        assertEquals("Currently lent out", lentOutState.explanationText)

        val upcomingState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = scheduledItem,
            currentUid = "borrower_1",
            hasActiveExchange = false,
            nowMillis = windowStart - 60_000L,
            zoneId = istZone
        )
        assertFalse(upcomingState.isBorrowEnabled)
        assertEquals("Available from 05 Dec, 9:00 AM", upcomingState.explanationText)

        val expiredState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = scheduledItem,
            currentUid = "borrower_1",
            hasActiveExchange = false,
            nowMillis = windowEnd,
            zoneId = istZone
        )
        assertFalse(expiredState.isBorrowEnabled)
        assertEquals("Availability period ended", expiredState.explanationText)

        val ownerPausedState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = scheduledItem.copy(isAvailable = false),
            currentUid = "owner_1",
            hasActiveExchange = false,
            nowMillis = windowStart,
            zoneId = istZone
        )
        assertTrue(ownerPausedState.isOwner)
        assertFalse(ownerPausedState.isBorrowEnabled)
        assertEquals("Your Listing", ownerPausedState.buttonText)
        assertEquals("Listing status: Paused by owner", ownerPausedState.explanationText)
    }

    @Test
    fun itemDetailBottomSheet_distinguishesReservedHandoverFromLentOutStates() {
        ExchangeRepository.clearSession()
        val item = CampusItem(
            id = "detail_exchange_wording_item",
            title = "Graphic Tablet",
            ownerUid = "owner_1",
            isAvailable = true
        )

        val acceptedState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = item,
            currentUid = "borrower_other",
            hasActiveExchange = true,
            nowMillis = windowStart,
            zoneId = istZone,
            activeExchangeStatus = ExchangeStatus.ACCEPTED
        )
        assertEquals(ListingAvailabilityStatus.LENT_OUT, acceptedState.status)
        assertFalse(acceptedState.isBorrowEnabled)
        assertEquals("Already Reserved", acceptedState.buttonText)
        assertEquals("Already reserved", acceptedState.explanationText)

        val handoverPendingState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = item,
            currentUid = "borrower_other",
            hasActiveExchange = true,
            nowMillis = windowStart,
            zoneId = istZone,
            activeExchangeStatus = ExchangeStatus.HANDOVER_PENDING
        )
        assertEquals(ListingAvailabilityStatus.LENT_OUT, handoverPendingState.status)
        assertEquals("Handover in Progress", handoverPendingState.buttonText)
        assertEquals("Handover in progress", handoverPendingState.explanationText)

        listOf(ExchangeStatus.BORROWED, ExchangeStatus.RETURN_PENDING, ExchangeStatus.OVERDUE).forEach { borrowedStage ->
            val borrowedState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
                item = item,
                currentUid = "borrower_other",
                hasActiveExchange = true,
                nowMillis = windowStart,
                zoneId = istZone,
                activeExchangeStatus = borrowedStage
            )
            assertEquals(ListingAvailabilityStatus.LENT_OUT, borrowedState.status)
            assertFalse(borrowedState.isBorrowEnabled)
            assertEquals("Currently Lent Out", borrowedState.buttonText)
            assertEquals("Currently lent out", borrowedState.explanationText)
        }

        // End-to-end check against ExchangeRepository state lookup
        val req = ExchangeRepository.addBorrowRequest(item, "Within 4 hours of pickup", "", "4321")
        ExchangeRepository.acceptRequest(req.id) { _, _ -> }
        val liveHandoverState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = item,
            currentUid = "borrower_other",
            nowMillis = windowStart,
            zoneId = istZone
        )
        assertEquals(ListingAvailabilityStatus.LENT_OUT, liveHandoverState.status)
        assertEquals("Handover in progress", liveHandoverState.explanationText)

        ExchangeRepository.confirmHandoverWithVerification(req.id, "4321", HandoverVerificationMethod.MANUAL_OTP)
        val liveBorrowedState = ItemDetailBottomSheetFragment.resolveAvailabilityUiState(
            item = item,
            currentUid = "borrower_other",
            nowMillis = windowStart,
            zoneId = istZone
        )
        assertEquals(ListingAvailabilityStatus.LENT_OUT, liveBorrowedState.status)
        assertEquals("Currently lent out", liveBorrowedState.explanationText)

        ExchangeRepository.clearSession()
    }
}
