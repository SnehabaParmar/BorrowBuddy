package com.borrowbuddy.app

import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.util.ActivityHelper
import org.junit.Assert.*
import org.junit.Test

class ActivityHelperTest {

    private fun createTestExchange(
        type: ExchangeType,
        status: ExchangeStatus,
        requestDate: String = "Today, 10:30 AM",
        handoverDate: String = ""
    ): ExchangeItem {
        return ExchangeItem(
            id = "test_${type.name}_${status.name}",
            type = type,
            title = "Test Item",
            ownerName = "Rahul Dave",
            borrowerName = "Harsh Mistry",
            pickupSpot = "Main Library",
            duration = "1 Day",
            requestDate = requestDate,
            handoverDate = handoverDate,
            status = status
        )
    }

    @Test
    fun testGetActivityDescription_borrowFlow() {
        val awaiting = createTestExchange(ExchangeType.BORROW, ExchangeStatus.AWAITING_RESPONSE)
        assertEquals("You requested to borrow this item.", ActivityHelper.getActivityDescription(awaiting))

        val accepted = createTestExchange(ExchangeType.BORROW, ExchangeStatus.HANDOVER_PENDING)
        assertEquals("Borrowing request accepted.", ActivityHelper.getActivityDescription(accepted))

        val borrowed = createTestExchange(ExchangeType.BORROW, ExchangeStatus.BORROWED)
        assertEquals("You borrowed this item.", ActivityHelper.getActivityDescription(borrowed))

        val returnPending = createTestExchange(ExchangeType.BORROW, ExchangeStatus.RETURN_PENDING)
        assertEquals("Return in progress.", ActivityHelper.getActivityDescription(returnPending))

        val completed = createTestExchange(ExchangeType.BORROW, ExchangeStatus.COMPLETED)
        assertEquals("You returned this item.", ActivityHelper.getActivityDescription(completed))

        val declined = createTestExchange(ExchangeType.BORROW, ExchangeStatus.DECLINED)
        assertEquals("Borrow request declined.", ActivityHelper.getActivityDescription(declined))

        val cancelled = createTestExchange(ExchangeType.BORROW, ExchangeStatus.CANCELLED)
        assertEquals("Borrow request cancelled.", ActivityHelper.getActivityDescription(cancelled))

        val overdue = createTestExchange(ExchangeType.BORROW, ExchangeStatus.OVERDUE)
        assertEquals("Return overdue.", ActivityHelper.getActivityDescription(overdue))
    }

    @Test
    fun testGetActivityDescription_lendFlow() {
        val awaiting = createTestExchange(ExchangeType.LEND, ExchangeStatus.AWAITING_RESPONSE)
        assertEquals("You received a borrowing request.", ActivityHelper.getActivityDescription(awaiting))

        val handover = createTestExchange(ExchangeType.LEND, ExchangeStatus.HANDOVER_PENDING)
        assertEquals("You lent this item.", ActivityHelper.getActivityDescription(handover))

        val returnPending = createTestExchange(ExchangeType.LEND, ExchangeStatus.RETURN_PENDING)
        assertEquals("Borrower returned this item.", ActivityHelper.getActivityDescription(returnPending))

        val completed = createTestExchange(ExchangeType.LEND, ExchangeStatus.COMPLETED)
        assertEquals("You lent this item.", ActivityHelper.getActivityDescription(completed))

        val declined = createTestExchange(ExchangeType.LEND, ExchangeStatus.DECLINED)
        assertEquals("Lending request declined.", ActivityHelper.getActivityDescription(declined))

        val cancelled = createTestExchange(ExchangeType.LEND, ExchangeStatus.CANCELLED)
        assertEquals("Lending request cancelled.", ActivityHelper.getActivityDescription(cancelled))

        val overdue = createTestExchange(ExchangeType.LEND, ExchangeStatus.OVERDUE)
        assertEquals("Item return overdue.", ActivityHelper.getActivityDescription(overdue))
    }

    @Test
    fun testGetActivityDate() {
        val itemWithHandover = createTestExchange(
            type = ExchangeType.BORROW,
            status = ExchangeStatus.BORROWED,
            requestDate = "Yesterday, 10:00 AM",
            handoverDate = "Today, 12:00 PM"
        )
        assertEquals("Today, 12:00 PM", ActivityHelper.getActivityDate(itemWithHandover))

        val itemAwaiting = createTestExchange(
            type = ExchangeType.BORROW,
            status = ExchangeStatus.AWAITING_RESPONSE,
            requestDate = "Yesterday, 10:00 AM",
            handoverDate = "Today, 12:00 PM"
        )
        assertEquals("Yesterday, 10:00 AM", ActivityHelper.getActivityDate(itemAwaiting))
    }

    @Test
    fun testParseActivityTimestamp_handlesVariousFormats() {
        val now = System.currentTimeMillis()

        // Empty string
        assertEquals(0L, ActivityHelper.parseActivityTimestamp(""))
        assertEquals(0L, ActivityHelper.parseActivityTimestamp("   "))

        // "Today, 10:30 AM"
        val todayTs = ActivityHelper.parseActivityTimestamp("Today, 10:30 AM")
        assertTrue("Today timestamp should be positive", todayTs > 0L)

        // "Yesterday, 4:15 PM"
        val yesterdayTs = ActivityHelper.parseActivityTimestamp("Yesterday, 4:15 PM")
        assertTrue("Yesterday timestamp should be positive", yesterdayTs > 0L)
        assertTrue("Yesterday should be earlier than today", yesterdayTs < todayTs || (todayTs - yesterdayTs) > 0)

        // "3 days ago"
        val daysAgoTs = ActivityHelper.parseActivityTimestamp("3 days ago")
        assertTrue("Days ago timestamp should be positive", daysAgoTs > 0L)
        assertTrue(daysAgoTs < now)

        // Standard date format e.g. "15 Nov 2026"
        val standardDateTs = ActivityHelper.parseActivityTimestamp("15 Nov 2026")
        assertTrue("Standard date string should parse without throwing", standardDateTs >= 0L)

        // Literal "Just now" must never be treated as a real timestamp
        assertEquals(0L, ActivityHelper.parseActivityTimestamp("Just now"))
        assertEquals(0L, ActivityHelper.parseActivityTimestamp("  just now  "))
    }

    @Test
    fun testNumericTimestamps_formatRequestHandoverOverdueAndSortChronologically() {
        val istZone = java.time.ZoneId.of("Asia/Kolkata")
        val nowMillis = java.time.ZonedDateTime.of(2026, 12, 2, 18, 0, 0, 0, istZone).toInstant().toEpochMilli()
        val threeDaysAgo = java.time.ZonedDateTime.of(2026, 11, 29, 14, 15, 0, 0, istZone).toInstant().toEpochMilli()
        val yesterdayMillis = java.time.ZonedDateTime.of(2026, 12, 1, 16, 30, 0, 0, istZone).toInstant().toEpochMilli()
        val todayMorningMillis = java.time.ZonedDateTime.of(2026, 12, 2, 10, 45, 0, 0, istZone).toInstant().toEpochMilli()

        // Request-related activity uses createdAtMillis rather than "Just now"
        val awaitingItem = createTestExchange(
            type = ExchangeType.BORROW,
            status = ExchangeStatus.AWAITING_RESPONSE,
            requestDate = "Just now",
            handoverDate = ""
        ).copy(
            createdAtMillis = threeDaysAgo,
            updatedAtMillis = todayMorningMillis
        )
        assertEquals(threeDaysAgo, ActivityHelper.getActivityTimestampMillis(awaitingItem))
        assertEquals(
            "29 Nov, 2:15 PM",
            ActivityHelper.getActivityDate(awaitingItem, nowMillis = nowMillis, zoneId = istZone, locale = java.util.Locale.US)
        )

        // Handover-related activity (including OVERDUE) uses updatedAtMillis rather than "Just now"
        val borrowedItem = createTestExchange(
            type = ExchangeType.BORROW,
            status = ExchangeStatus.BORROWED,
            requestDate = "Just now",
            handoverDate = "Just now"
        ).copy(
            createdAtMillis = threeDaysAgo,
            updatedAtMillis = yesterdayMillis
        )
        assertEquals(yesterdayMillis, ActivityHelper.getActivityTimestampMillis(borrowedItem))
        assertEquals(
            "Yesterday, 4:30 PM",
            ActivityHelper.getActivityDate(borrowedItem, nowMillis = nowMillis, zoneId = istZone, locale = java.util.Locale.US)
        )

        val overdueItem = borrowedItem.copy(
            id = "test_overdue_numeric",
            status = ExchangeStatus.OVERDUE,
            updatedAtMillis = todayMorningMillis
        )
        assertEquals(todayMorningMillis, ActivityHelper.getActivityTimestampMillis(overdueItem))
        assertEquals(
            "Today, 10:45 AM",
            ActivityHelper.getActivityDate(overdueItem, nowMillis = nowMillis, zoneId = istZone, locale = java.util.Locale.US)
        )

        // Legacy OVERDUE without numeric timestamps falls back to valid handoverDate
        val legacyOverdue = createTestExchange(
            type = ExchangeType.LEND,
            status = ExchangeStatus.OVERDUE,
            requestDate = "Yesterday, 9:00 AM",
            handoverDate = "Today, 11:00 AM"
        )
        assertEquals("Today, 11:00 AM", ActivityHelper.getActivityDate(legacyOverdue, nowMillis = nowMillis, zoneId = istZone))

        // Legacy record with only "Just now" and no numeric timestamps never displays "Just now"
        val legacyJustNowOnly = createTestExchange(
            type = ExchangeType.BORROW,
            status = ExchangeStatus.AWAITING_RESPONSE,
            requestDate = "Just now",
            handoverDate = "Just now"
        )
        assertEquals(0L, ActivityHelper.getActivityTimestampMillis(legacyJustNowOnly))
        assertEquals("Date unavailable", ActivityHelper.getActivityDate(legacyJustNowOnly, nowMillis = nowMillis, zoneId = istZone))

        // Chronological sorting orders newest first using actual numeric timestamps instead of 0L
        val sorted = listOf(awaitingItem, overdueItem, borrowedItem).sortedByDescending {
            ActivityHelper.getActivityTimestampMillis(it)
        }
        assertEquals(listOf(overdueItem.id, borrowedItem.id, awaitingItem.id), sorted.map { it.id })
    }

    @Test
    fun testActivityTimestamp_prefersLifecycleMilestonesAndLegacyFallbacks() {
        val base = 1733100000000L
        val created = base + 1_000L
        val accepted = base + 2_000L
        val declined = base + 2_500L
        val handover = base + 3_000L
        val returnInitiated = base + 4_000L
        val completed = base + 5_000L
        val cancelled = base + 6_000L
        val genericUpdated = base + 99_000L

        val withAllMilestones = createTestExchange(
            type = ExchangeType.BORROW,
            status = ExchangeStatus.AWAITING_RESPONSE,
            requestDate = "Just now",
            handoverDate = "Just now"
        ).copy(
            createdAtMillis = created,
            updatedAtMillis = genericUpdated,
            acceptedAtMillis = accepted,
            declinedAtMillis = declined,
            handoverAtMillis = handover,
            returnInitiatedAtMillis = returnInitiated,
            completedAtMillis = completed,
            cancelledAtMillis = cancelled
        )

        assertEquals(created, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.AWAITING_RESPONSE)))
        assertEquals(accepted, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.ACCEPTED)))
        assertEquals(accepted, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.HANDOVER_PENDING)))
        assertEquals(handover, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.BORROWED)))
        assertEquals(handover, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.OVERDUE)))
        assertEquals(returnInitiated, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.RETURN_PENDING)))
        assertEquals(completed, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.COMPLETED)))
        assertEquals(completed, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.RETURNED)))
        assertEquals(cancelled, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.CANCELLED)))
        assertEquals(declined, ActivityHelper.getActivityTimestampMillis(withAllMilestones.copy(status = ExchangeStatus.DECLINED)))

        // When status-specific milestone is missing, fall back cleanly to updatedAtMillis, then createdAtMillis
        val missingMilestones = withAllMilestones.copy(
            acceptedAtMillis = null,
            declinedAtMillis = null,
            handoverAtMillis = null,
            returnInitiatedAtMillis = null,
            completedAtMillis = null,
            cancelledAtMillis = null
        )
        listOf(
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING,
            ExchangeStatus.BORROWED,
            ExchangeStatus.OVERDUE,
            ExchangeStatus.RETURN_PENDING,
            ExchangeStatus.COMPLETED,
            ExchangeStatus.RETURNED,
            ExchangeStatus.CANCELLED,
            ExchangeStatus.DECLINED
        ).forEach { status ->
            assertEquals(genericUpdated, ActivityHelper.getActivityTimestampMillis(missingMilestones.copy(status = status)))
            assertEquals(
                created,
                ActivityHelper.getActivityTimestampMillis(missingMilestones.copy(status = status, updatedAtMillis = null))
            )
        }
    }
}
