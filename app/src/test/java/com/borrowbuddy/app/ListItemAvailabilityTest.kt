package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.util.TimeManagementHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ListItemAvailabilityTest {

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val nowMillis: Long = ZonedDateTime.of(2026, 12, 2, 18, 0, 0, 0, istZone)
        .toInstant()
        .toEpochMilli()

    @Test
    fun manualMode_returnsManualWithNullBoundsRegardlessOfHiddenPickers() {
        val result = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_MANUAL,
            dateRangeStart = LocalDate.of(2020, 1, 1),
            dateRangeEnd = LocalDate.of(2019, 1, 1),
            timeWindowDate = LocalDate.of(2020, 1, 1),
            timeWindowStart = LocalTime.of(17, 0),
            timeWindowEnd = LocalTime.of(9, 0),
            nowMillis = nowMillis,
            zoneId = istZone
        )

        assertTrue(result is AvailabilityResolutionResult.Valid)
        val selection = (result as AvailabilityResolutionResult.Valid).selection
        assertEquals(CampusItem.AVAILABILITY_MODE_MANUAL, selection.availabilityMode)
        assertNull(selection.availableFromMillis)
        assertNull(selection.availableUntilMillis)
    }

    @Test
    fun dateRangeMode_computesLocalDayBoundariesAndPreservesSameDayFutureRange() {
        val today = LocalDate.of(2026, 12, 2)
        val endDay = LocalDate.of(2026, 12, 5)

        val result = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
            dateRangeStart = today,
            dateRangeEnd = endDay,
            timeWindowDate = null,
            timeWindowStart = null,
            timeWindowEnd = null,
            nowMillis = nowMillis,
            zoneId = istZone
        )

        assertTrue(result is AvailabilityResolutionResult.Valid)
        val selection = (result as AvailabilityResolutionResult.Valid).selection
        assertEquals(CampusItem.AVAILABILITY_MODE_DATE_RANGE, selection.availabilityMode)
        assertEquals(
            ZonedDateTime.of(2026, 12, 2, 0, 0, 0, 0, istZone).toInstant().toEpochMilli(),
            selection.availableFromMillis
        )
        assertEquals(
            ZonedDateTime.of(2026, 12, 6, 0, 0, 0, 0, istZone).toInstant().toEpochMilli() - 1L,
            selection.availableUntilMillis
        )
    }

    @Test
    fun dateRangeMode_allowsSingleDayRangeWhenEndOfDayIsStillInFuture() {
        val today = LocalDate.of(2026, 12, 2)

        val result = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
            dateRangeStart = today,
            dateRangeEnd = today,
            timeWindowDate = null,
            timeWindowStart = null,
            timeWindowEnd = null,
            nowMillis = nowMillis,
            zoneId = istZone
        )

        assertTrue(result is AvailabilityResolutionResult.Valid)
        val selection = (result as AvailabilityResolutionResult.Valid).selection
        assertEquals(TimeManagementHelper.startOfLocalDayMillis(today, istZone), selection.availableFromMillis)
        assertEquals(TimeManagementHelper.endOfLocalDayMillis(today, istZone), selection.availableUntilMillis)
    }

    @Test
    fun dateRangeMode_rejectsMissingDatesReversedDatesAndPastEndDate() {
        val today = LocalDate.of(2026, 12, 2)
        val yesterday = LocalDate.of(2026, 12, 1)

        val missingStart = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
            dateRangeStart = null,
            dateRangeEnd = today,
            timeWindowDate = null,
            timeWindowStart = null,
            timeWindowEnd = null,
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(missingStart is AvailabilityResolutionResult.Invalid)

        val reversed = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
            dateRangeStart = today.plusDays(2),
            dateRangeEnd = today,
            timeWindowDate = null,
            timeWindowStart = null,
            timeWindowEnd = null,
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(reversed is AvailabilityResolutionResult.Invalid)

        val pastRange = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
            dateRangeStart = yesterday.minusDays(2),
            dateRangeEnd = yesterday,
            timeWindowDate = null,
            timeWindowStart = null,
            timeWindowEnd = null,
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(pastRange is AvailabilityResolutionResult.Invalid)
    }

    @Test
    fun timeWindowMode_computesCombinedTimestampsAndRejectsInvalidOrPastWindows() {
        val today = LocalDate.of(2026, 12, 2)
        val tomorrow = LocalDate.of(2026, 12, 3)

        val valid = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            dateRangeStart = null,
            dateRangeEnd = null,
            timeWindowDate = tomorrow,
            timeWindowStart = LocalTime.of(9, 30),
            timeWindowEnd = LocalTime.of(17, 15),
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(valid is AvailabilityResolutionResult.Valid)
        val selection = (valid as AvailabilityResolutionResult.Valid).selection
        assertEquals(CampusItem.AVAILABILITY_MODE_TIME_WINDOW, selection.availabilityMode)
        assertEquals(
            ZonedDateTime.of(2026, 12, 3, 9, 30, 0, 0, istZone).toInstant().toEpochMilli(),
            selection.availableFromMillis
        )
        assertEquals(
            ZonedDateTime.of(2026, 12, 3, 17, 15, 0, 0, istZone).toInstant().toEpochMilli(),
            selection.availableUntilMillis
        )

        // End time <= start time
        val equalTimes = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            dateRangeStart = null,
            dateRangeEnd = null,
            timeWindowDate = tomorrow,
            timeWindowStart = LocalTime.of(14, 0),
            timeWindowEnd = LocalTime.of(14, 0),
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(equalTimes is AvailabilityResolutionResult.Invalid)

        val reversedTimes = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            dateRangeStart = null,
            dateRangeEnd = null,
            timeWindowDate = tomorrow,
            timeWindowStart = LocalTime.of(16, 0),
            timeWindowEnd = LocalTime.of(11, 0),
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(reversedTimes is AvailabilityResolutionResult.Invalid)

        // Today 9:00 AM - 5:00 PM when current time is 6:00 PM -> end time already passed
        val pastTodayWindow = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            dateRangeStart = null,
            dateRangeEnd = null,
            timeWindowDate = today,
            timeWindowStart = LocalTime.of(9, 0),
            timeWindowEnd = LocalTime.of(17, 0),
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(pastTodayWindow is AvailabilityResolutionResult.Invalid)

        // Missing date/time pickers
        val missingPicker = ListItemActivity.resolveAvailabilitySelection(
            mode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
            dateRangeStart = null,
            dateRangeEnd = null,
            timeWindowDate = tomorrow,
            timeWindowStart = LocalTime.of(9, 0),
            timeWindowEnd = null,
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(missingPicker is AvailabilityResolutionResult.Invalid)
    }

    @Test
    fun unknownMode_isRejectedInsteadOfSilentlyConvertingToManual() {
        val unknown = ListItemActivity.resolveAvailabilitySelection(
            mode = "CUSTOM_UNSUPPORTED",
            dateRangeStart = null,
            dateRangeEnd = null,
            timeWindowDate = null,
            timeWindowStart = null,
            timeWindowEnd = null,
            nowMillis = nowMillis,
            zoneId = istZone
        )
        assertTrue(unknown is AvailabilityResolutionResult.Invalid)
    }
}
