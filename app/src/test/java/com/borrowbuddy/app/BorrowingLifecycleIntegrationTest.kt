package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.NotificationRepository
import com.borrowbuddy.app.model.OwnerListingBadgeStatus
import com.borrowbuddy.app.model.StudentProfileRepository
import com.borrowbuddy.app.ui.BorrowConfirmBottomSheetFragment
import com.borrowbuddy.app.ui.BorrowRequestDispatcher
import com.borrowbuddy.app.ui.ExploreFilterCriteria
import com.borrowbuddy.app.ui.ExploreLocationCoordinator
import com.borrowbuddy.app.ui.FilterCriteria
import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.ui.HomeLocationCoordinator
import com.borrowbuddy.app.ui.ItemDetailBottomSheetFragment
import com.borrowbuddy.app.ui.ExchangeTimePresenter
import com.borrowbuddy.app.util.ActivityHelper
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import com.borrowbuddy.app.util.ListingAvailabilityStatus
import com.borrowbuddy.app.util.TimeManagementHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class BorrowingLifecycleIntegrationTest {

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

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
    fun fullBorrowingLifecycle_fromScheduledListingCreationThroughReturnAndPauseResume() {
        // 1. Listing availability configuration (TIME_WINDOW) + serialization round-trip
        val listingDate = LocalDate.now(istZone)
        val nowTime = LocalTime.now(istZone)
        val startTime = if (nowTime.hour >= 2) nowTime.minusHours(1).withSecond(0).withNano(0) else LocalTime.of(0, 1)
        val endTime = if (nowTime.hour <= 20) nowTime.plusHours(3).withSecond(0).withNano(0) else LocalTime.of(23, 59)
        val beforeWindow = ZonedDateTime.of(listingDate, startTime.minusMinutes(1), istZone).toInstant().toEpochMilli()
        val duringWindow = System.currentTimeMillis()
        val afterWindow = ZonedDateTime.of(listingDate, endTime, istZone).toInstant().toEpochMilli()

        val selectionResult = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            dateRangeStart = null,
            dateRangeEnd = null,
            timeWindowDate = listingDate,
            timeWindowStart = startTime,
            timeWindowEnd = endTime,
            nowMillis = beforeWindow,
            zoneId = istZone
        )
        assertTrue(selectionResult is AvailabilityResolutionResult.Valid)
        val selection = (selectionResult as AvailabilityResolutionResult.Valid).selection

        val pickupLocation = CampusPickupLocationDirectory.getLocationById("GU_CENTRAL_LIBRARY_MAIN_ENTRANCE")!!
        val createdItem = CampusItem(
            id = "e2e_item_1",
            title = "Casio Scientific Calculator",
            category = "TECH",
            pickupSpot = pickupLocation.name,
            pickupLocationId = pickupLocation.id,
            ownerName = "Priya Patel",
            ownerUid = "uid_owner_e2e",
            maxDuration = "1 Day",
            isAvailable = true,
            availabilityMode = selection.availabilityMode,
            availableFromMillis = selection.availableFromMillis,
            availableUntilMillis = selection.availableUntilMillis
        )

        val serializedMap = ItemRepository.campusItemToMap(createdItem)
        val item = ItemRepository.mapToCampusItem(createdItem.id, serializedMap)!!
        StudentProfileRepository.addCurrentUserItem(item)

        // Before window start -> UPCOMING and hidden from feeds
        assertEquals(
            ListingAvailabilityStatus.UPCOMING,
            ItemRepository.evaluateAvailability(item, hasActiveExchange = false, nowMillis = beforeWindow)
        )
        assertTrue(
            HomeLocationCoordinator.computeDisplayState(
                allItems = listOf(item),
                query = "",
                selectedCategory = null,
                filterCriteria = FilterCriteria(),
                deviceLat = null,
                deviceLon = null,
                nowMillis = beforeWindow
            ).displayedItems.isEmpty()
        )

        // During window -> AVAILABLE and visible in Home/Explore
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            ItemRepository.evaluateAvailability(item, hasActiveExchange = false, nowMillis = duringWindow)
        )
        assertEquals(
            listOf(item.id),
            ExploreLocationCoordinator.computeDisplayState(
                allExploreItems = listOf(item),
                searchQuery = "",
                selectedCategory = null,
                filterCriteria = ExploreFilterCriteria(),
                deviceLat = null,
                deviceLon = null,
                nowMillis = duringWindow
            ).displayedItems.map { it.id }
        )

        // 2. Borrow request duration selection & submission
        val options = BorrowConfirmBottomSheetFragment.availableDurationOptions(item.maxDuration)
        val sixHourOption = options.first { it.durationMillis == 6L * TimeManagementHelper.MILLIS_PER_HOUR }
        assertNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit(item.maxDuration, sixHourOption, borrowerAcknowledged = true))

        var submitOk = false
        val createdExchange = BorrowConfirmBottomSheetFragment.submitBorrowRequest(
            item = item,
            selectedOption = sixHourOption,
            borrowerNote = "Need for afternoon exam",
            pin = "4321",
            borrowerAcknowledged = true,
            dispatcher = BorrowRequestDispatcher { target, returnTime, note, pin, durationMillis, acknowledged, cb ->
                ExchangeRepository.addBorrowRequest(
                    item = target,
                    returnTime = returnTime,
                    borrowerNote = note,
                    pin = pin,
                    requestedDurationMillis = durationMillis,
                    borrowerAcknowledged = acknowledged,
                    onComplete = cb
                )
            }
        ) { ok, _ -> submitOk = ok }

        assertTrue(submitOk)
        assertNotNull(createdExchange)
        val exchangeId = createdExchange!!.id
        assertEquals(ExchangeStatus.AWAITING_RESPONSE, ExchangeRepository.findById(exchangeId)?.status)
        assertTrue(ActivityHelper.getActivityTimestampMillis(createdExchange) > 0L)
        assertFalse(ActivityHelper.getActivityDate(createdExchange) == "Just now")

        // Pre-handover display shows agreed duration, not a calculated deadline
        val preHandoverInfo = ExchangeTimePresenter.buildDisplayInfo(createdExchange, nowMillis = duringWindow, zoneId = istZone)
        assertNull(preHandoverInfo.dueAtMillis)
        assertEquals("Return: Within 6 hours of pickup", preHandoverInfo.cardScheduleSummary)

        // 3. Owner acceptance -> HANDOVER_PENDING; item held; pause/resume locked
        var acceptOk = false
        ExchangeRepository.acceptRequest(exchangeId) { ok, _ -> acceptOk = ok }
        assertTrue(acceptOk)
        assertFalse(ExchangeRepository.isItemAvailable(item.id))
        assertEquals(
            OwnerListingBadgeStatus.HANDOVER_IN_PROGRESS,
            ItemRepository.resolveOwnerListingUiState(item, item.ownerUid, nowMillis = duringWindow).badgeStatus
        )
        assertEquals(
            "Handover in progress",
            ItemDetailBottomSheetFragment.resolveAvailabilityUiState(item, "uid_other_borrower", nowMillis = duringWindow).explanationText
        )

        var pauseDuringHandoverOk = true
        ItemRepository.updateItemAvailability(item, false, item.ownerUid) { ok, _ -> pauseDuringHandoverOk = ok }
        assertFalse(pauseDuringHandoverOk)

        // 4. Confirmed handover -> BORROWED + deadline from handover time
        var handoverOk = false
        ExchangeRepository.confirmHandoverWithVerification(exchangeId, "4321", HandoverVerificationMethod.QR_SCAN) { ok, _ ->
            handoverOk = ok
        }
        assertTrue(handoverOk)
        val handedOver = ExchangeRepository.findById(exchangeId)!!
        assertEquals(ExchangeStatus.BORROWED, handedOver.status)

        val handoverAt = ExchangeRepository.resolveHandoverAtMillis(handedOver)!!
        val expectedDueAt = handoverAt + sixHourOption.durationMillis
        assertEquals(expectedDueAt, ExchangeRepository.calculateEffectiveDueAtMillis(handedOver))

        val borrowedInfo = ExchangeTimePresenter.buildDisplayInfo(
            handedOver,
            nowMillis = handoverAt + TimeManagementHelper.MILLIS_PER_HOUR,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.BORROWED, borrowedInfo.effectiveStatus)
        assertEquals("Due in 5h", borrowedInfo.countdownLabel)
        assertTrue(borrowedInfo.canBorrowInitiateReturn)

        val borrowedNotif = NotificationRepository.buildExchangeNotificationPayload(
            exchange = handedOver,
            newStatus = ExchangeStatus.BORROWED,
            actorUid = item.ownerUid,
            timestampMillis = handoverAt
        )
        assertNotNull(borrowedNotif)
        assertTrue((borrowedNotif!!.second["description"] as String).contains("Due ${borrowedInfo.formattedDueDateTime}"))

        // 5. BORROWED -> OVERDUE effective status after deadline
        val overdueAt = expectedDueAt + 2L * TimeManagementHelper.MILLIS_PER_HOUR
        val overdueExchange = ExchangeRepository.findById(exchangeId, nowMillis = overdueAt)!!
        assertEquals(ExchangeStatus.OVERDUE, overdueExchange.status)
        val overdueInfo = ExchangeTimePresenter.buildDisplayInfo(overdueExchange, nowMillis = overdueAt, zoneId = istZone)
        assertTrue(overdueInfo.isOverdue)
        assertEquals("Overdue by 2h", overdueInfo.countdownLabel)
        assertTrue(overdueInfo.canBorrowInitiateReturn)
        assertEquals(handoverAt, ActivityHelper.getActivityTimestampMillis(overdueExchange))

        // Pause remains blocked while OVERDUE
        var pauseWhileOverdueOk = true
        ItemRepository.updateItemAvailability(item, false, item.ownerUid) { ok, _ -> pauseWhileOverdueOk = ok }
        assertFalse(pauseWhileOverdueOk)

        // 6. Borrower return initiation -> RETURN_PENDING
        var returnInitOk = false
        ExchangeRepository.initiateReturn(exchangeId) { ok, _ -> returnInitOk = ok }
        assertTrue(returnInitOk)
        assertEquals(ExchangeStatus.RETURN_PENDING, ExchangeRepository.findById(exchangeId)?.status)

        // 7. Owner return confirmation -> COMPLETED + listing availability restored
        var returnConfirmOk = false
        ExchangeRepository.confirmReturn(exchangeId) { ok, _ -> returnConfirmOk = ok }
        assertTrue(returnConfirmOk)
        assertEquals(ExchangeStatus.COMPLETED, ExchangeRepository.findById(exchangeId)?.status)
        assertTrue(ExchangeRepository.isItemAvailable(item.id))
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            ItemRepository.evaluateAvailability(item, hasActiveExchange = false, nowMillis = duringWindow)
        )

        // 8. Owner pause/resume unlocked after completion
        var pauseAfterCompleteOk = false
        ItemRepository.updateItemAvailability(item, false, item.ownerUid) { ok, _ -> pauseAfterCompleteOk = ok }
        assertTrue(pauseAfterCompleteOk)
        val pausedItem = StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }
        assertFalse(pausedItem.isAvailable)
        assertTrue(
            HomeLocationCoordinator.computeDisplayState(
                allItems = listOf(pausedItem),
                query = "",
                selectedCategory = null,
                filterCriteria = FilterCriteria(),
                deviceLat = null,
                deviceLon = null,
                nowMillis = duringWindow
            ).displayedItems.isEmpty()
        )

        var resumeOk = false
        ItemRepository.updateItemAvailability(pausedItem, true, item.ownerUid) { ok, _ -> resumeOk = ok }
        assertTrue(resumeOk)
        val resumedItem = StudentProfileRepository.getCurrentUserItems().first { it.id == item.id }
        assertTrue(resumedItem.isAvailable)
        assertEquals(
            ListingAvailabilityStatus.EXPIRED,
            ItemRepository.evaluateAvailability(resumedItem, hasActiveExchange = false, nowMillis = afterWindow)
        )
    }

    @Test
    fun legacyRecordCompatibility_completesLifecycleWithoutFakeDeadlinesOrJustNow() {
        val legacyItem = CampusItem(
            id = "e2e_legacy_1",
            title = "Legacy Lab Coat",
            ownerUid = "uid_owner_legacy",
            isAvailable = true
        )
        assertEquals(ListingAvailabilityStatus.AVAILABLE, ItemRepository.evaluateAvailability(legacyItem))

        val legacyMap = hashMapOf<String, Any>(
            "id" to "ex_legacy_e2e",
            "itemId" to legacyItem.id,
            "title" to legacyItem.title,
            "ownerUid" to legacyItem.ownerUid,
            "borrowerUid" to "uid_borrower_legacy",
            "requestDate" to "Just now",
            "handoverDate" to "Just now",
            "expectedReturnDate" to "Today, 5:00 PM",
            "status" to ExchangeStatus.BORROWED.name
        )
        val parsedLegacy = ExchangeRepository.mapToExchangeItem("ex_legacy_e2e", legacyMap, "uid_borrower_legacy")!!
        assertNull(parsedLegacy.requestedDurationMillis)
        assertEquals(ExchangeStatus.BORROWED, ExchangeRepository.resolveEffectiveStatus(parsedLegacy))

        val legacyInfo = ExchangeTimePresenter.buildDisplayInfo(parsedLegacy, zoneId = istZone)
        assertEquals("Return time unavailable", legacyInfo.cardScheduleSummary)
        assertEquals("Return time unavailable", legacyInfo.detailReturnValue)
        assertEquals("Return time unavailable", legacyInfo.passDueDisplayText)
        assertEquals("Date unavailable", ActivityHelper.getActivityDate(parsedLegacy, zoneId = istZone))
        assertEquals(0L, ActivityHelper.getActivityTimestampMillis(parsedLegacy))
    }
}
