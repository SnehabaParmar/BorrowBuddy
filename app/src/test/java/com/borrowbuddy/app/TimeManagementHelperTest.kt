package com.borrowbuddy.app

import com.borrowbuddy.app.util.ListingAvailabilityStatus
import com.borrowbuddy.app.util.TimeManagementHelper
import com.borrowbuddy.app.util.TimeManagementHelper.FEW_HOURS_DURATION_MILLIS
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_DAY
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_HOUR
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_MINUTE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class TimeManagementHelperTest {

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val sampleStartMillis: Long = ZonedDateTime.of(2026, 12, 2, 10, 0, 0, 0, istZone)
        .toInstant()
        .toEpochMilli()

    // ==================== BORROWING DURATION PARSING ====================

    @Test
    fun parseBorrowDuration_handlesAllCanonicalLabelsAndAliases() {
        val fewHours = TimeManagementHelper.parseBorrowDuration("A Few Hours")
        assertNotNull(fewHours)
        assertEquals(TimeManagementHelper.LABEL_A_FEW_HOURS, fewHours?.canonicalLabel)
        assertEquals(FEW_HOURS_DURATION_MILLIS, fewHours?.maxDurationMillis)
        assertFalse(fewHours!!.isFlexible)

        val oneDay = TimeManagementHelper.parseBorrowDuration("1 Day")
        assertNotNull(oneDay)
        assertEquals(TimeManagementHelper.LABEL_ONE_DAY, oneDay?.canonicalLabel)
        assertEquals(1L * MILLIS_PER_DAY, oneDay?.maxDurationMillis)
        assertFalse(oneDay!!.isFlexible)

        val upToTwoDays = TimeManagementHelper.parseBorrowDuration("Up to 2 days")
        val twoDaysAlias = TimeManagementHelper.parseBorrowDuration("2 Days")
        assertNotNull(upToTwoDays)
        assertEquals(upToTwoDays, twoDaysAlias)
        assertEquals(TimeManagementHelper.LABEL_UP_TO_TWO_DAYS, upToTwoDays?.canonicalLabel)
        assertEquals(2L * MILLIS_PER_DAY, upToTwoDays?.maxDurationMillis)

        val upToThreeDays = TimeManagementHelper.parseBorrowDuration("Up to 3 days")
        val threeDaysAlias = TimeManagementHelper.parseBorrowDuration("3 Days")
        assertNotNull(upToThreeDays)
        assertEquals(upToThreeDays, threeDaysAlias)
        assertEquals(TimeManagementHelper.LABEL_UP_TO_THREE_DAYS, upToThreeDays?.canonicalLabel)
        assertEquals(3L * MILLIS_PER_DAY, upToThreeDays?.maxDurationMillis)

        val oneWeek = TimeManagementHelper.parseBorrowDuration("1 Week")
        val sevenDaysAlias = TimeManagementHelper.parseBorrowDuration("7 Days")
        assertNotNull(oneWeek)
        assertEquals(oneWeek, sevenDaysAlias)
        assertEquals(TimeManagementHelper.LABEL_ONE_WEEK, oneWeek?.canonicalLabel)
        assertEquals(7L * MILLIS_PER_DAY, oneWeek?.maxDurationMillis)

        // Case-insensitive and extra whitespace tolerance
        val messyTwoDays = TimeManagementHelper.parseBorrowDuration("  up   TO  2   DAYS ")
        assertEquals(upToTwoDays, messyTwoDays)
    }

    @Test
    fun parseBorrowDuration_standardizesFlexibleToSevenDaysWithFlexibleFlag() {
        val flexible = TimeManagementHelper.parseBorrowDuration("Flexible")
        assertNotNull(flexible)
        assertEquals(TimeManagementHelper.LABEL_FLEXIBLE, flexible?.canonicalLabel)
        assertTrue(flexible!!.isFlexible)
        assertEquals(7L * MILLIS_PER_DAY, flexible.maxDurationMillis)
        assertEquals(7L * MILLIS_PER_DAY, TimeManagementHelper.getMaxDurationMillis("Flexible"))
        assertEquals(
            sampleStartMillis + 7L * MILLIS_PER_DAY,
            TimeManagementHelper.calculateMaxReturnDeadlineMillis(sampleStartMillis, "Flexible")
        )
    }

    @Test
    fun parseBorrowDuration_rejectsNullBlankAndUnknownLabels() {
        assertNull(TimeManagementHelper.parseBorrowDuration(null))
        assertNull(TimeManagementHelper.parseBorrowDuration(""))
        assertNull(TimeManagementHelper.parseBorrowDuration("   "))
        assertNull(TimeManagementHelper.parseBorrowDuration("Forever"))
        assertNull(TimeManagementHelper.getMaxDurationMillis("Unknown"))
        assertNull(TimeManagementHelper.calculateMaxReturnDeadlineMillis(sampleStartMillis, null))
        assertNull(TimeManagementHelper.calculateMaxReturnDeadlineMillis(0L, "1 Day"))
    }

    // ==================== RETURN DEADLINE VALIDATION ====================

    @Test
    fun isReturnWithinPermittedDuration_enforcesBoundsAndExactBoundaries() {
        // Exactly at max limit is allowed
        val fewHoursLimit = sampleStartMillis + FEW_HOURS_DURATION_MILLIS
        assertTrue(
            TimeManagementHelper.isReturnWithinPermittedDuration(
                durationLabel = "A Few Hours",
                startMillis = sampleStartMillis,
                proposedReturnAtMillis = fewHoursLimit
            )
        )
        // 1ms beyond limit is rejected
        assertFalse(
            TimeManagementHelper.isReturnWithinPermittedDuration(
                durationLabel = "A Few Hours",
                startMillis = sampleStartMillis,
                proposedReturnAtMillis = fewHoursLimit + 1L
            )
        )

        // Alias "2 Days" and canonical "Up to 2 days" share 48h cap
        val twoDaysExact = sampleStartMillis + 2L * MILLIS_PER_DAY
        assertTrue(TimeManagementHelper.isReturnWithinPermittedDuration("2 Days", sampleStartMillis, twoDaysExact))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("2 Days", sampleStartMillis, twoDaysExact + 1L))
        assertTrue(TimeManagementHelper.isReturnWithinPermittedDuration("Up to 2 days", sampleStartMillis, twoDaysExact))

        // Alias "3 Days"
        val threeDaysExact = sampleStartMillis + 3L * MILLIS_PER_DAY
        assertTrue(TimeManagementHelper.isReturnWithinPermittedDuration("3 Days", sampleStartMillis, threeDaysExact))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("3 Days", sampleStartMillis, threeDaysExact + 1L))

        // 1 Week
        val oneWeekExact = sampleStartMillis + 7L * MILLIS_PER_DAY
        assertTrue(TimeManagementHelper.isReturnWithinPermittedDuration("1 Week", sampleStartMillis, oneWeekExact))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("1 Week", sampleStartMillis, oneWeekExact + 1L))
    }

    @Test
    fun isReturnWithinPermittedDuration_flexibleEnforcesTwoHourMinAndSevenDayMax() {
        val twoHoursExact = sampleStartMillis + TimeManagementHelper.MIN_BORROW_DURATION_MILLIS
        val sevenDaysExact = sampleStartMillis + 7L * MILLIS_PER_DAY
        val thirtyDaysLater = sampleStartMillis + 30L * MILLIS_PER_DAY

        assertTrue(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, twoHoursExact))
        assertTrue(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, sevenDaysExact))

        // Below 2 hours or beyond 7 days rejected consistently with UI & Firestore rules
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, twoHoursExact - 1L))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, sampleStartMillis + 1L))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, sevenDaysExact + 1L))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, thirtyDaysLater))

        // Equal, past, null, or invalid bounds rejected
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, sampleStartMillis))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, sampleStartMillis - 1_000L))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", sampleStartMillis, null))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", 0L, sevenDaysExact))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Flexible", -500L, sevenDaysExact))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("Unknown", sampleStartMillis, sevenDaysExact))

        // Minimum 2h applies across fixed policies as well
        assertTrue(TimeManagementHelper.isReturnWithinPermittedDuration("A Few Hours", sampleStartMillis, twoHoursExact))
        assertFalse(TimeManagementHelper.isReturnWithinPermittedDuration("A Few Hours", sampleStartMillis, twoHoursExact - 1L))
    }

    // ==================== REQUEST EXPIRATION CALCULATIONS ====================

    @Test
    fun calculateExpirationTimestampMillis_computesExpectedTimestampsAndGuardsInvalidInputs() {
        val exp6 = TimeManagementHelper.calculateExpirationTimestampMillis(sampleStartMillis, 6)
        val exp24 = TimeManagementHelper.calculateExpirationTimestampMillis(sampleStartMillis, 24)
        val exp48 = TimeManagementHelper.calculateExpirationTimestampMillis(sampleStartMillis, 48)

        assertEquals(sampleStartMillis + 6L * MILLIS_PER_HOUR, exp6)
        assertEquals(sampleStartMillis + 24L * MILLIS_PER_HOUR, exp24)
        assertEquals(sampleStartMillis + 48L * MILLIS_PER_HOUR, exp48)

        // Invalid creation time or expiration hours
        assertNull(TimeManagementHelper.calculateExpirationTimestampMillis(0L, 24))
        assertNull(TimeManagementHelper.calculateExpirationTimestampMillis(-100L, 24))
        assertNull(TimeManagementHelper.calculateExpirationTimestampMillis(sampleStartMillis, 0))
        assertNull(TimeManagementHelper.calculateExpirationTimestampMillis(sampleStartMillis, -6))

        // Overflow protection
        assertNull(TimeManagementHelper.calculateExpirationTimestampMillis(Long.MAX_VALUE - 1000L, 24))
        assertNull(TimeManagementHelper.calculateDeadlineMillis(Long.MAX_VALUE - 1000L, 2000L))
        assertNull(TimeManagementHelper.calculateDeadlineMillis(null, MILLIS_PER_HOUR))
        assertNull(TimeManagementHelper.calculateDeadlineMillis(sampleStartMillis, 0L))
        assertEquals(
            sampleStartMillis + 6L * MILLIS_PER_HOUR,
            TimeManagementHelper.calculateDeadlineMillis(sampleStartMillis, 6L * MILLIS_PER_HOUR)
        )
    }

    @Test
    fun isExpired_evaluatesBoundaryConditionsSafely() {
        val expiresAt = sampleStartMillis + 12L * MILLIS_PER_HOUR

        assertFalse(TimeManagementHelper.isExpired(sampleStartMillis, 12, expiresAt - 1L))
        assertTrue(TimeManagementHelper.isExpired(sampleStartMillis, 12, expiresAt))
        assertTrue(TimeManagementHelper.isExpired(sampleStartMillis, 12, expiresAt + 60_000L))

        // Invalid parameters never falsely expire
        assertFalse(TimeManagementHelper.isExpired(0L, 12, sampleStartMillis))
        assertFalse(TimeManagementHelper.isExpired(sampleStartMillis, 0, sampleStartMillis))
        assertFalse(TimeManagementHelper.isExpired(sampleStartMillis, 12, -1L))
    }

    // ==================== FUTURE / PASSED / OVERDUE CHECKS ====================

    @Test
    fun futureAndPassedDeadlineChecks_respectExactBoundariesAndNullInvalidSafety() {
        val deadline = sampleStartMillis + 4L * MILLIS_PER_HOUR

        // Strictly before deadline -> in future, not passed
        assertTrue(TimeManagementHelper.isDeadlineInFuture(deadline, deadline - 1L))
        assertFalse(TimeManagementHelper.hasDeadlinePassed(deadline, deadline - 1L))

        // Exact equality -> no longer in future, deadline has passed
        assertFalse(TimeManagementHelper.isDeadlineInFuture(deadline, deadline))
        assertTrue(TimeManagementHelper.hasDeadlinePassed(deadline, deadline))

        // Past deadline -> passed
        assertFalse(TimeManagementHelper.isDeadlineInFuture(deadline, deadline + 1L))
        assertTrue(TimeManagementHelper.hasDeadlinePassed(deadline, deadline + 1L))

        // Null / zero / negative safety
        assertFalse(TimeManagementHelper.isDeadlineInFuture(null, sampleStartMillis))
        assertFalse(TimeManagementHelper.isDeadlineInFuture(0L, sampleStartMillis))
        assertFalse(TimeManagementHelper.isDeadlineInFuture(-1L, sampleStartMillis))
        assertFalse(TimeManagementHelper.isDeadlineInFuture(deadline, -1L))

        assertFalse(TimeManagementHelper.hasDeadlinePassed(null, sampleStartMillis))
        assertFalse(TimeManagementHelper.hasDeadlinePassed(0L, sampleStartMillis))
        assertFalse(TimeManagementHelper.hasDeadlinePassed(-100L, sampleStartMillis))
        assertFalse(TimeManagementHelper.hasDeadlinePassed(deadline, -1L))
    }

    // ==================== COUNTDOWN & STATUS FORMATTING ====================

    @Test
    fun formatRemainingTime_formatsDueOverdueAndExpiredExamples() {
        val now = sampleStartMillis

        // Examples specified by module contract
        assertEquals("Due in 45m", TimeManagementHelper.formatRemainingTime(now + 45L * MILLIS_PER_MINUTE, now))
        assertEquals("Due in 4h", TimeManagementHelper.formatRemainingTime(now + 4L * MILLIS_PER_HOUR, now))
        assertEquals(
            "Due in 1d 2h",
            TimeManagementHelper.formatRemainingTime(now + 1L * MILLIS_PER_DAY + 2L * MILLIS_PER_HOUR, now)
        )
        assertEquals("Overdue by 2h", TimeManagementHelper.formatRemainingTime(now - 2L * MILLIS_PER_HOUR, now))
        assertEquals(
            "Expired",
            TimeManagementHelper.formatRemainingTime(now - 2L * MILLIS_PER_HOUR, now, showOverdueDuration = false)
        )
        assertEquals("Expired", TimeManagementHelper.formatExpirationStatus(now, now))
        assertEquals("Expires in 5h", TimeManagementHelper.formatExpiresInStatus(now + 5L * MILLIS_PER_HOUR, now))
        assertEquals("Expires in 30m", TimeManagementHelper.formatExpiresInStatus(now + 30L * MILLIS_PER_MINUTE, now))
        assertEquals("Expires in < 1m", TimeManagementHelper.formatExpiresInStatus(now + 20_000L, now))
        assertEquals("Expired", TimeManagementHelper.formatExpiresInStatus(now, now))
        assertEquals("Expired", TimeManagementHelper.formatExpiresInStatus(now - MILLIS_PER_HOUR, now))
        assertNull(TimeManagementHelper.formatExpiresInStatus(null, now))
        assertNull(TimeManagementHelper.formatExpiresInStatus(0L, now))

        // Additional edge & granular cases
        assertEquals("Due in < 1m", TimeManagementHelper.formatRemainingTime(now + 30_000L, now))
        assertEquals("Due in 4h 15m", TimeManagementHelper.formatRemainingTime(now + 4L * MILLIS_PER_HOUR + 15L * MILLIS_PER_MINUTE, now))
        assertEquals("Due in 2d", TimeManagementHelper.formatRemainingTime(now + 2L * MILLIS_PER_DAY, now))
        assertEquals("Overdue", TimeManagementHelper.formatRemainingTime(now, now))
        assertEquals("Overdue by < 1m", TimeManagementHelper.formatRemainingTime(now - 15_000L, now))
        assertEquals(
            "Overdue by 1d 2h",
            TimeManagementHelper.formatRemainingTime(now - (1L * MILLIS_PER_DAY + 2L * MILLIS_PER_HOUR), now)
        )

        // Null / invalid timestamp safety
        assertNull(TimeManagementHelper.formatRemainingTime(null, now))
        assertNull(TimeManagementHelper.formatRemainingTime(0L, now))
        assertNull(TimeManagementHelper.formatRemainingTime(-100L, now))
        assertNull(TimeManagementHelper.formatRemainingTime(now + 1000L, -1L))
        assertNull(TimeManagementHelper.formatExpirationStatus(null, now))
    }

    @Test
    fun formatCompactDuration_rejectsNegativeDuration() {
        assertThrows(IllegalArgumentException::class.java) {
            TimeManagementHelper.formatCompactDuration(-1L)
        }
    }

    // ==================== JAVA.TIME DATE FORMATTING ====================

    @Test
    fun javaTimeFormatting_producesConsistentStringsWithoutParsingDisplayStrings() {
        val fivePmToday = ZonedDateTime.of(2026, 12, 2, 17, 0, 0, 0, istZone)
            .toInstant()
            .toEpochMilli()
        val noonTomorrow = ZonedDateTime.of(2026, 12, 3, 12, 0, 0, 0, istZone)
            .toInstant()
            .toEpochMilli()
        val fourFifteenYesterday = ZonedDateTime.of(2026, 12, 1, 16, 15, 0, 0, istZone)
            .toInstant()
            .toEpochMilli()
        val threeDaysLater = ZonedDateTime.of(2026, 12, 5, 11, 30, 0, 0, istZone)
            .toInstant()
            .toEpochMilli()

        assertEquals("02 Dec, 5:00 PM", TimeManagementHelper.formatDateTime(fivePmToday, istZone, Locale.US))
        assertEquals("02 Dec 2026", TimeManagementHelper.formatDate(fivePmToday, istZone, Locale.US))
        assertEquals("5:00 PM", TimeManagementHelper.formatTime(fivePmToday, istZone, Locale.US))

        assertEquals(
            "Today, 5:00 PM",
            TimeManagementHelper.formatContextualDateTime(fivePmToday, sampleStartMillis, istZone, Locale.US)
        )
        assertEquals(
            "Tomorrow, 12:00 PM",
            TimeManagementHelper.formatContextualDateTime(noonTomorrow, sampleStartMillis, istZone, Locale.US)
        )
        assertEquals(
            "Yesterday, 4:15 PM",
            TimeManagementHelper.formatContextualDateTime(fourFifteenYesterday, sampleStartMillis, istZone, Locale.US)
        )
        assertEquals(
            "05 Dec, 11:30 AM",
            TimeManagementHelper.formatContextualDateTime(threeDaysLater, sampleStartMillis, istZone, Locale.US)
        )

        // Null & invalid timestamp safety
        assertEquals("", TimeManagementHelper.formatDateTime(null, istZone, Locale.US))
        assertEquals("", TimeManagementHelper.formatDate(0L, istZone, Locale.US))
        assertEquals("", TimeManagementHelper.formatTime(-50L, istZone, Locale.US))
        assertEquals("", TimeManagementHelper.formatContextualDateTime(null, sampleStartMillis, istZone, Locale.US))
        assertEquals("", TimeManagementHelper.formatContextualDateTime(fivePmToday, -1L, istZone, Locale.US))
    }

    // ==================== AVAILABILITY WINDOWS & LOCAL BOUNDARIES ====================

    @Test
    fun validateAvailabilityWindow_handlesOpenBoundsOrderingAndFutureRequirement() {
        val now = sampleStartMillis
        val futureStart = now + MILLIS_PER_HOUR
        val futureEnd = now + 4L * MILLIS_PER_HOUR
        val pastEnd = now - MILLIS_PER_HOUR

        // Open bounds (null start and/or null end)
        assertNull(TimeManagementHelper.validateAvailabilityWindow(null, null, now))
        assertTrue(TimeManagementHelper.isValidAvailabilityWindow(null, null, now))
        assertNull(TimeManagementHelper.validateAvailabilityWindow(futureStart, null, now))
        assertNull(TimeManagementHelper.validateAvailabilityWindow(null, futureEnd, now))
        assertNull(TimeManagementHelper.validateAvailabilityWindow(futureStart, futureEnd, now))

        // Invalid non-positive timestamps
        assertNotNull(TimeManagementHelper.validateAvailabilityWindow(0L, futureEnd, now))
        assertNotNull(TimeManagementHelper.validateAvailabilityWindow(-10L, futureEnd, now))
        assertNotNull(TimeManagementHelper.validateAvailabilityWindow(futureStart, 0L, now))
        assertFalse(TimeManagementHelper.isValidAvailabilityWindow(futureStart, -1L, now))

        // End <= start
        assertNotNull(TimeManagementHelper.validateAvailabilityWindow(futureStart, futureStart, now))
        assertNotNull(TimeManagementHelper.validateAvailabilityWindow(futureEnd, futureStart, now))
        assertFalse(TimeManagementHelper.isValidAvailabilityWindow(futureEnd, futureStart, now))

        // Past/current end check when nowMillis is provided vs omitted
        assertNotNull(TimeManagementHelper.validateAvailabilityWindow(null, now, now))
        assertNotNull(TimeManagementHelper.validateAvailabilityWindow(pastEnd - MILLIS_PER_HOUR, pastEnd, now))
        assertNull(TimeManagementHelper.validateAvailabilityWindow(pastEnd - MILLIS_PER_HOUR, pastEnd, nowMillis = null))
    }

    @Test
    fun isWithinAvailabilityWindow_enforcesHalfOpenBoundsAndSafeDefaults() {
        val start = sampleStartMillis
        val end = start + 5L * MILLIS_PER_HOUR

        // Null bounds mean unrestricted on that side
        assertTrue(TimeManagementHelper.isWithinAvailabilityWindow(null, null, start))
        assertTrue(TimeManagementHelper.isWithinAvailabilityWindow(null, end, start))
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(null, end, end))
        assertTrue(TimeManagementHelper.isWithinAvailabilityWindow(start, null, start))
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(start, null, start - 1L))

        // Bounded window [start, end)
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(start, end, start - 1L))
        assertTrue(TimeManagementHelper.isWithinAvailabilityWindow(start, end, start))
        assertTrue(TimeManagementHelper.isWithinAvailabilityWindow(start, end, start + MILLIS_PER_HOUR))
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(start, end, end))
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(start, end, end + 1_000L))

        // Invalid bounds or negative nowMillis safely return false
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(null, null, -1L))
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(end, start, start))
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(0L, end, start))
        assertFalse(TimeManagementHelper.isWithinAvailabilityWindow(start, -5L, start))
    }

    @Test
    fun localDayAndDateTimeHelpers_computeExactBoundariesIncludingDst() {
        val date = LocalDate.of(2026, 12, 2)
        val expectedStart = ZonedDateTime.of(2026, 12, 2, 0, 0, 0, 0, istZone).toInstant().toEpochMilli()
        val expectedEnd = ZonedDateTime.of(2026, 12, 3, 0, 0, 0, 0, istZone).toInstant().toEpochMilli() - 1L
        val expectedDateTime = ZonedDateTime.of(2026, 12, 2, 14, 30, 0, 0, istZone).toInstant().toEpochMilli()

        assertEquals(expectedStart, TimeManagementHelper.startOfLocalDayMillis(date, istZone))
        assertEquals(expectedEnd, TimeManagementHelper.endOfLocalDayMillis(date, istZone))
        assertEquals(
            expectedDateTime,
            TimeManagementHelper.localDateTimeMillis(date, LocalTime.of(14, 30), istZone)
        )

        // DST fall-back day in America/New_York is 25 hours long
        val nyZone = ZoneId.of("America/New_York")
        val dstFallbackDate = LocalDate.of(2026, 11, 1)
        val nyStart = TimeManagementHelper.startOfLocalDayMillis(dstFallbackDate, nyZone)
        val nyEnd = TimeManagementHelper.endOfLocalDayMillis(dstFallbackDate, nyZone)
        assertEquals(25L * MILLIS_PER_HOUR - 1L, nyEnd - nyStart)
    }

    @Test
    fun evaluateAvailabilityStatus_andReasonFormatting_enforcesPrecedenceAndBoundaries() {
        val start = sampleStartMillis
        val end = start + 4L * MILLIS_PER_HOUR

        // Active exchange takes precedence over PAUSED, UPCOMING, EXPIRED, and AVAILABLE
        assertEquals(
            ListingAvailabilityStatus.LENT_OUT,
            TimeManagementHelper.evaluateAvailabilityStatus(false, "TIME_WINDOW", end + 1000L, start, true, start)
        )
        // Paused overrides scheduled/manual when no active exchange exists
        assertEquals(
            ListingAvailabilityStatus.PAUSED,
            TimeManagementHelper.evaluateAvailabilityStatus(false, "MANUAL", null, null, false, start)
        )
        // MANUAL ignores date bounds
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            TimeManagementHelper.evaluateAvailabilityStatus(true, "MANUAL", start - 2000L, start - 1000L, false, start)
        )
        // Boundaries: inclusive start, exclusive end
        assertEquals(
            ListingAvailabilityStatus.UPCOMING,
            TimeManagementHelper.evaluateAvailabilityStatus(true, "TIME_WINDOW", start, end, false, start - 1L)
        )
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            TimeManagementHelper.evaluateAvailabilityStatus(true, "TIME_WINDOW", start, end, false, start)
        )
        assertEquals(
            ListingAvailabilityStatus.AVAILABLE,
            TimeManagementHelper.evaluateAvailabilityStatus(true, "TIME_WINDOW", start, end, false, end - 1L)
        )
        assertEquals(
            ListingAvailabilityStatus.EXPIRED,
            TimeManagementHelper.evaluateAvailabilityStatus(true, "TIME_WINDOW", start, end, false, end)
        )

        // Explanations match required UI copy
        assertNull(TimeManagementHelper.formatAvailabilityUnavailableReason(ListingAvailabilityStatus.AVAILABLE))
        assertEquals(
            "Paused by owner",
            TimeManagementHelper.formatAvailabilityUnavailableReason(ListingAvailabilityStatus.PAUSED)
        )
        assertEquals(
            "Currently lent out",
            TimeManagementHelper.formatAvailabilityUnavailableReason(ListingAvailabilityStatus.LENT_OUT)
        )
        assertEquals(
            "Availability period ended",
            TimeManagementHelper.formatAvailabilityUnavailableReason(ListingAvailabilityStatus.EXPIRED)
        )
        assertEquals(
            "Available from 02 Dec, 10:00 AM",
            TimeManagementHelper.formatAvailabilityUnavailableReason(
                ListingAvailabilityStatus.UPCOMING,
                availableFromMillis = start,
                availabilityMode = "TIME_WINDOW",
                zoneId = istZone,
                locale = Locale.US
            )
        )
        assertEquals(
            "Available from 02 Dec 2026",
            TimeManagementHelper.formatAvailabilityUnavailableReason(
                ListingAvailabilityStatus.UPCOMING,
                availableFromMillis = TimeManagementHelper.startOfLocalDayMillis(LocalDate.of(2026, 12, 2), istZone),
                availabilityMode = "DATE_RANGE",
                zoneId = istZone,
                locale = Locale.US
            )
        )
    }
}
