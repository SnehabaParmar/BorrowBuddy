package com.borrowbuddy.app

import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.ui.ExchangeTimePresenter
import com.borrowbuddy.app.util.TimeManagementHelper
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_DAY
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_HOUR
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_MINUTE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class ExchangeTimePresenterTest {

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val handoverAtMillis: Long = ZonedDateTime.of(2026, 12, 2, 10, 0, 0, 0, istZone)
        .toInstant()
        .toEpochMilli()

    private fun sampleBorrowed(
        type: ExchangeType = ExchangeType.BORROW,
        status: ExchangeStatus = ExchangeStatus.BORROWED,
        durationLabel: String = "Up to 2 days",
        requestedDurationMillis: Long? = 2L * MILLIS_PER_DAY,
        updatedAtMillis: Long? = handoverAtMillis,
        expectedReturnDate: String = "Within 2 days of pickup"
    ): ExchangeItem {
        return ExchangeItem(
            id = "ex_pres_1",
            itemId = "item_calc",
            type = type,
            title = "Scientific Calculator",
            ownerName = "Priya",
            ownerUid = "uid_owner",
            borrowerName = "Harsh",
            borrowerUid = "uid_borrower",
            pickupSpot = "Main Library",
            duration = durationLabel,
            requestDate = "Just now",
            expectedReturnDate = expectedReturnDate,
            status = status,
            currentStepIndex = 4,
            requestedDurationMillis = requestedDurationMillis,
            createdAtMillis = handoverAtMillis - MILLIS_PER_HOUR,
            updatedAtMillis = updatedAtMillis
        )
    }

    @Test
    fun buildDisplayInfo_formatsAllRemainingOverdueAndBoundaryCountdowns() {
        val twoHoursExchange = sampleBorrowed(
            durationLabel = "A Few Hours",
            requestedDurationMillis = 4L * MILLIS_PER_HOUR,
            expectedReturnDate = "Within 4 hours of pickup"
        )
        val dueAt = handoverAtMillis + 4L * MILLIS_PER_HOUR // Dec 2, 2:00 PM IST

        // Less than 1 minute remaining
        val underOneMin = ExchangeTimePresenter.buildDisplayInfo(
            exchange = twoHoursExchange,
            nowMillis = dueAt - 30_000L,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.BORROWED, underOneMin.effectiveStatus)
        assertEquals("02 Dec, 2:00 PM", underOneMin.formattedDueDateTime)
        assertEquals("Due in < 1m", underOneMin.countdownLabel)
        assertEquals("Due 02 Dec, 2:00 PM", underOneMin.cardScheduleSummary)
        assertEquals("Due: 02 Dec, 2:00 PM", underOneMin.passDueDisplayText)
        assertEquals("Agreed duration: Within 4 hours of pickup", underOneMin.passAgreedDurationText)
        assertFalse(underOneMin.isOverdue)
        assertTrue(underOneMin.canBorrowInitiateReturn)

        // Exact hours remaining
        val fourHoursLeft = ExchangeTimePresenter.buildDisplayInfo(
            exchange = twoHoursExchange,
            nowMillis = handoverAtMillis,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals("Due in 4h", fourHoursLeft.countdownLabel)

        // Multiple days remaining (1d 2h)
        val twoDayExchange = sampleBorrowed()
        val twoDayDue = handoverAtMillis + 2L * MILLIS_PER_DAY
        val oneDayTwoHoursLeft = ExchangeTimePresenter.buildDisplayInfo(
            exchange = twoDayExchange,
            nowMillis = twoDayDue - (1L * MILLIS_PER_DAY + 2L * MILLIS_PER_HOUR),
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.BORROWED, oneDayTwoHoursLeft.effectiveStatus)
        assertEquals("Due in 1d 2h", oneDayTwoHoursLeft.countdownLabel)

        // Exactly at deadline -> OVERDUE
        val atDeadline = ExchangeTimePresenter.buildDisplayInfo(
            exchange = twoHoursExchange,
            nowMillis = dueAt,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.OVERDUE, atDeadline.effectiveStatus)
        assertEquals("Overdue", atDeadline.countdownLabel)
        assertTrue(atDeadline.isOverdue)
        assertTrue(atDeadline.canBorrowInitiateReturn)

        // Overdue duration ("Overdue by 2h")
        val twoHoursOverdue = ExchangeTimePresenter.buildDisplayInfo(
            exchange = twoHoursExchange,
            nowMillis = dueAt + 2L * MILLIS_PER_HOUR,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.OVERDUE, twoHoursOverdue.effectiveStatus)
        assertEquals("Overdue by 2h", twoHoursOverdue.countdownLabel)
        assertTrue(twoHoursOverdue.detailStatusDescription!!.contains("Overdue by 2h"))
        assertTrue(twoHoursOverdue.canBorrowInitiateReturn)
    }

    @Test
    fun buildDisplayInfo_preservesMissingTimestampFallbackWithoutInventingDeadlines() {
        // Legacy BORROWED document without timestamps
        val legacyBorrowed = ExchangeItem(
            id = "ex_legacy_1",
            itemId = "item_1",
            type = ExchangeType.BORROW,
            title = "Legacy Tripod",
            ownerName = "Sneha",
            borrowerName = "Harsh",
            pickupSpot = "Reading Hall",
            duration = "3 Days",
            requestDate = "2 days ago",
            expectedReturnDate = "Tomorrow, 6:00 PM",
            status = ExchangeStatus.BORROWED
        )
        val legacyInfo = ExchangeTimePresenter.buildDisplayInfo(
            exchange = legacyBorrowed,
            nowMillis = handoverAtMillis + 30L * MILLIS_PER_DAY,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.BORROWED, legacyInfo.effectiveStatus)
        assertNull(legacyInfo.dueAtMillis)
        assertNull(legacyInfo.formattedDueDateTime)
        assertNull(legacyInfo.countdownLabel)
        assertEquals("Due: Tomorrow, 6:00 PM", legacyInfo.cardScheduleSummary)
        assertEquals("Tomorrow, 6:00 PM", legacyInfo.detailReturnValue)
        assertEquals("Due: Tomorrow, 6:00 PM", legacyInfo.passDueDisplayText)
        assertNull(legacyInfo.passAgreedDurationText)
        assertFalse(legacyInfo.isOverdue)
        assertTrue(legacyInfo.canBorrowInitiateReturn)

        // Pre-handover exchange keeps agreed duration without starting clock
        val preHandover = sampleBorrowed(
            status = ExchangeStatus.HANDOVER_PENDING,
            expectedReturnDate = "Within 2 days of pickup"
        )
        val preInfo = ExchangeTimePresenter.buildDisplayInfo(preHandover, nowMillis = handoverAtMillis + 5L * MILLIS_PER_DAY, zoneId = istZone)
        assertEquals(ExchangeStatus.HANDOVER_PENDING, preInfo.effectiveStatus)
        assertNull(preInfo.dueAtMillis)
        assertNull(preInfo.countdownLabel)
        assertEquals("Return: Within 2 days of pickup", preInfo.cardScheduleSummary)
        assertEquals("Due: Within 2 days of pickup", preInfo.passDueDisplayText)
        assertFalse(preInfo.canBorrowInitiateReturn)

        // Legacy stored OVERDUE without timestamps retains OVERDUE and return capability without fake overdue duration
        val legacyOverdue = legacyBorrowed.copy(status = ExchangeStatus.OVERDUE)
        val legacyOverdueInfo = ExchangeTimePresenter.buildDisplayInfo(legacyOverdue, nowMillis = handoverAtMillis, zoneId = istZone)
        assertEquals(ExchangeStatus.OVERDUE, legacyOverdueInfo.effectiveStatus)
        assertNull(legacyOverdueInfo.countdownLabel)
        assertTrue(legacyOverdueInfo.isOverdue)
        assertTrue(legacyOverdueInfo.canBorrowInitiateReturn)
    }

    @Test
    fun actionResolution_allowsInitiateReturnForBothBorrowedAndOverdueAndPreservesOtherStatuses() {
        assertTrue(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.BORROWED))
        assertTrue(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.OVERDUE))
        assertEquals("Initiate Return", ExchangeTimePresenter.borrowCardPrimaryActionLabel(ExchangeStatus.BORROWED))
        assertEquals("Initiate Return", ExchangeTimePresenter.borrowCardPrimaryActionLabel(ExchangeStatus.OVERDUE))
        assertEquals("Initiate Return", ExchangeTimePresenter.borrowDetailPrimaryActionLabel(ExchangeStatus.BORROWED))
        assertEquals("Initiate Return", ExchangeTimePresenter.borrowDetailPrimaryActionLabel(ExchangeStatus.OVERDUE))

        // Lender side cannot trigger borrower's Initiate Return
        val lendBorrowed = sampleBorrowed(type = ExchangeType.LEND, status = ExchangeStatus.BORROWED)
        val lendInfo = ExchangeTimePresenter.buildDisplayInfo(lendBorrowed, nowMillis = handoverAtMillis + 5L * MILLIS_PER_DAY)
        assertEquals(ExchangeStatus.OVERDUE, lendInfo.effectiveStatus)
        assertFalse(lendInfo.canBorrowInitiateReturn)

        // Other statuses retain their existing primary action semantics
        assertFalse(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.AWAITING_RESPONSE))
        assertFalse(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.ACCEPTED))
        assertFalse(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.HANDOVER_PENDING))
        assertFalse(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.RETURN_PENDING))
        assertFalse(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.COMPLETED))
        assertFalse(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.DECLINED))
        assertFalse(ExchangeTimePresenter.canInitiateReturn(ExchangeStatus.CANCELLED))

        assertEquals("View Details", ExchangeTimePresenter.borrowCardPrimaryActionLabel(ExchangeStatus.AWAITING_RESPONSE))
        assertEquals("Show QR Pass", ExchangeTimePresenter.borrowCardPrimaryActionLabel(ExchangeStatus.HANDOVER_PENDING))
        assertEquals("View Details", ExchangeTimePresenter.borrowCardPrimaryActionLabel(ExchangeStatus.RETURN_PENDING))
        assertEquals("View Details", ExchangeTimePresenter.borrowCardPrimaryActionLabel(ExchangeStatus.COMPLETED))
        assertEquals("Cancel Request", ExchangeTimePresenter.borrowDetailPrimaryActionLabel(ExchangeStatus.AWAITING_RESPONSE))
        assertEquals("Show Handover QR Pass", ExchangeTimePresenter.borrowDetailPrimaryActionLabel(ExchangeStatus.HANDOVER_PENDING))
        assertEquals("Return Awaiting Confirmation", ExchangeTimePresenter.borrowDetailPrimaryActionLabel(ExchangeStatus.RETURN_PENDING))
        assertEquals("Close", ExchangeTimePresenter.borrowDetailPrimaryActionLabel(ExchangeStatus.COMPLETED))
    }

    @Test
    fun buildDisplayInfo_replacesBlankAndMisleadingLegacyToday5PmFallbacks() {
        listOf("", "   ", "Today, 5:00 PM", "Today, 5 PM", "today, 5:00 pm").forEach { misleadingText ->
            val legacyBorrowed = ExchangeItem(
                id = "ex_legacy_5pm",
                itemId = "item_legacy",
                type = ExchangeType.BORROW,
                title = "Legacy Calculator",
                ownerName = "Priya",
                borrowerName = "Harsh",
                pickupSpot = "Main Library",
                duration = "1 Day",
                requestDate = "Just now",
                expectedReturnDate = misleadingText,
                status = ExchangeStatus.BORROWED,
                requestedDurationMillis = null,
                createdAtMillis = handoverAtMillis - MILLIS_PER_DAY,
                updatedAtMillis = handoverAtMillis
            )

            val info = ExchangeTimePresenter.buildDisplayInfo(
                exchange = legacyBorrowed,
                nowMillis = handoverAtMillis + MILLIS_PER_HOUR,
                zoneId = istZone,
                locale = Locale.US
            )
            assertNull(info.dueAtMillis)
            assertNull(info.formattedDueDateTime)
            assertEquals("Return time unavailable", info.cardScheduleSummary)
            assertEquals("Return time unavailable", info.detailReturnValue)
            assertEquals("Return time unavailable", info.passDueDisplayText)
            assertEquals("Item is actively borrowed. Return time unavailable.", info.detailStatusDescription)
        }
    }

    @Test
    fun buildDisplayInfo_usesHandoverAtMillisPriorityAndHidesOverdueAfterReturn() {
        val fourHours = 4L * MILLIS_PER_HOUR
        val borrowedWithMilestone = sampleBorrowed(
            durationLabel = "A Few Hours",
            requestedDurationMillis = fourHours,
            updatedAtMillis = handoverAtMillis + 48L * MILLIS_PER_HOUR,
            expectedReturnDate = "Within 4 hours of pickup"
        ).copy(
            handoverAtMillis = handoverAtMillis
        )

        // Deadline is anchored to handoverAtMillis (Dec 2, 2:00 PM IST), NOT the later updatedAtMillis
        val infoAtOneHour = ExchangeTimePresenter.buildDisplayInfo(
            exchange = borrowedWithMilestone,
            nowMillis = handoverAtMillis + MILLIS_PER_HOUR,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.BORROWED, infoAtOneHour.effectiveStatus)
        assertEquals(handoverAtMillis + fourHours, infoAtOneHour.dueAtMillis)
        assertEquals("Due in 3h", infoAtOneHour.countdownLabel)
        assertEquals("02 Dec, 2:00 PM", infoAtOneHour.formattedDueDateTime)

        // Past handoverAtMillis + duration transitions to OVERDUE
        val infoOverdue = ExchangeTimePresenter.buildDisplayInfo(
            exchange = borrowedWithMilestone,
            nowMillis = handoverAtMillis + fourHours + 2L * MILLIS_PER_HOUR,
            zoneId = istZone,
            locale = Locale.US
        )
        assertEquals(ExchangeStatus.OVERDUE, infoOverdue.effectiveStatus)
        assertTrue(infoOverdue.isOverdue)
        assertEquals("Overdue by 2h", infoOverdue.countdownLabel)

        // Preserved handoverAtMillis on RETURN_PENDING and COMPLETED must NOT trigger active overdue display
        val farPastDueNow = handoverAtMillis + 30L * MILLIS_PER_DAY
        listOf(ExchangeStatus.RETURN_PENDING, ExchangeStatus.COMPLETED).forEach { postBorrowStatus ->
            val postBorrow = borrowedWithMilestone.copy(status = postBorrowStatus)
            val postInfo = ExchangeTimePresenter.buildDisplayInfo(
                exchange = postBorrow,
                nowMillis = farPastDueNow,
                zoneId = istZone,
                locale = Locale.US
            )
            assertEquals(handoverAtMillis, postBorrow.handoverAtMillis)
            assertEquals(postBorrowStatus, postInfo.effectiveStatus)
            assertNull(postInfo.dueAtMillis)
            assertNull(postInfo.countdownLabel)
            assertFalse(postInfo.isOverdue)
        }
    }
}
