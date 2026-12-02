package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.ui.BorrowConfirmBottomSheetFragment
import com.borrowbuddy.app.ui.BorrowDurationOption
import com.borrowbuddy.app.ui.BorrowRequestDispatcher
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_DAY
import com.borrowbuddy.app.util.TimeManagementHelper.MILLIS_PER_HOUR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BorrowConfirmDurationSelectionTest {

    @Test
    fun availableDurationOptions_matchesEveryListingMaximumTable() {
        val fewHours = BorrowConfirmBottomSheetFragment.availableDurationOptions("A Few Hours")
        assertEquals(listOf("2 hours", "4 hours", "6 hours"), fewHours.map { it.label })
        assertEquals(listOf(2L * MILLIS_PER_HOUR, 4L * MILLIS_PER_HOUR, 6L * MILLIS_PER_HOUR), fewHours.map { it.durationMillis })

        val oneDay = BorrowConfirmBottomSheetFragment.availableDurationOptions("1 Day")
        assertEquals(listOf("2 hours", "4 hours", "6 hours", "12 hours", "1 day"), oneDay.map { it.label })
        assertEquals(
            listOf(2L * MILLIS_PER_HOUR, 4L * MILLIS_PER_HOUR, 6L * MILLIS_PER_HOUR, 12L * MILLIS_PER_HOUR, 24L * MILLIS_PER_HOUR),
            oneDay.map { it.durationMillis }
        )

        val twoDays = BorrowConfirmBottomSheetFragment.availableDurationOptions("Up to 2 days")
        assertEquals(listOf("2 hours", "6 hours", "12 hours", "1 day", "36 hours", "2 days"), twoDays.map { it.label })
        assertEquals(
            listOf(2L * MILLIS_PER_HOUR, 6L * MILLIS_PER_HOUR, 12L * MILLIS_PER_HOUR, 24L * MILLIS_PER_HOUR, 36L * MILLIS_PER_HOUR, 48L * MILLIS_PER_HOUR),
            twoDays.map { it.durationMillis }
        )

        val threeDays = BorrowConfirmBottomSheetFragment.availableDurationOptions("Up to 3 days")
        assertEquals(listOf("2 hours", "6 hours", "12 hours", "1 day", "2 days", "3 days"), threeDays.map { it.label })
        assertEquals(
            listOf(2L * MILLIS_PER_HOUR, 6L * MILLIS_PER_HOUR, 12L * MILLIS_PER_HOUR, 24L * MILLIS_PER_HOUR, 48L * MILLIS_PER_HOUR, 72L * MILLIS_PER_HOUR),
            threeDays.map { it.durationMillis }
        )

        val oneWeek = BorrowConfirmBottomSheetFragment.availableDurationOptions("1 Week")
        assertEquals(
            listOf("2 hours", "6 hours", "12 hours", "1 day", "2 days", "3 days", "5 days", "7 days"),
            oneWeek.map { it.label }
        )
        assertEquals(
            listOf(2L * MILLIS_PER_HOUR, 6L * MILLIS_PER_HOUR, 12L * MILLIS_PER_HOUR, 1L * MILLIS_PER_DAY, 2L * MILLIS_PER_DAY, 3L * MILLIS_PER_DAY, 5L * MILLIS_PER_DAY, 7L * MILLIS_PER_DAY),
            oneWeek.map { it.durationMillis }
        )
    }

    @Test
    fun availableDurationOptions_supportsAliasesAndFlexibleAndExcludesExcessiveChoices() {
        val twoDaysCanonical = BorrowConfirmBottomSheetFragment.availableDurationOptions("Up to 2 days")
        val twoDaysAlias = BorrowConfirmBottomSheetFragment.availableDurationOptions("2 Days")
        val twoDaysMessy = BorrowConfirmBottomSheetFragment.availableDurationOptions("  2   days ")
        assertEquals(twoDaysCanonical, twoDaysAlias)
        assertEquals(twoDaysCanonical, twoDaysMessy)

        val threeDaysCanonical = BorrowConfirmBottomSheetFragment.availableDurationOptions("Up to 3 days")
        val threeDaysAlias = BorrowConfirmBottomSheetFragment.availableDurationOptions("3 Days")
        assertEquals(threeDaysCanonical, threeDaysAlias)

        val oneWeekCanonical = BorrowConfirmBottomSheetFragment.availableDurationOptions("1 Week")
        val sevenDaysAlias = BorrowConfirmBottomSheetFragment.availableDurationOptions("7 Days")
        assertEquals(oneWeekCanonical, sevenDaysAlias)

        // Flexible offers useful choices through 7 days with no fixed owner cap
        val flexible = BorrowConfirmBottomSheetFragment.availableDurationOptions("Flexible")
        assertEquals(oneWeekCanonical, flexible)
        assertEquals("Flexible (No owner limit)", BorrowConfirmBottomSheetFragment.formatMaxDurationBadgeText("Flexible"))
        assertEquals("Max: Up to 2 days", BorrowConfirmBottomSheetFragment.formatMaxDurationBadgeText("2 Days"))

        // Every returned option passes repository validation
        val allSupported = listOf("A Few Hours", "1 Day", "Up to 2 days", "2 Days", "Up to 3 days", "3 Days", "1 Week", "Flexible")
        for (policy in allSupported) {
            val opts = BorrowConfirmBottomSheetFragment.availableDurationOptions(policy)
            assertTrue("Expected non-empty options for $policy", opts.isNotEmpty())
            opts.forEach { option ->
                assertNull(
                    "Option ${option.label} must be valid for $policy",
                    ExchangeRepository.validateRequestedBorrowDuration(policy, option.durationMillis)
                )
                assertTrue(option.agreedSummary.startsWith("Within ") && option.agreedSummary.endsWith(" of pickup"))
            }
        }
    }

    @Test
    fun availableDurationOptions_invalidOrUnsupportedInputsReturnEmptyAndBlockSubmission() {
        val invalidPolicies = listOf(null, "", "   ", "2 Months", "Forever", "Same Day")
        for (bad in invalidPolicies) {
            assertTrue(
                "Expected empty options for '$bad'",
                BorrowConfirmBottomSheetFragment.availableDurationOptions(bad).isEmpty()
            )
            assertEquals("Unavailable", BorrowConfirmBottomSheetFragment.formatMaxDurationBadgeText(bad))
        }

        // Unselected duration is blocked before dispatching
        assertNotNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("1 Day", null))

        // Out-of-policy option (e.g. 2 days for "A Few Hours" listing) is blocked
        val tooLongOption = BorrowConfirmBottomSheetFragment.availableDurationOptions("Up to 2 days").last()
        assertNotNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("A Few Hours", tooLongOption))

        // Invalid listing duration blocks submission even if an arbitrary option is passed
        val validOptionElsewhere = BorrowConfirmBottomSheetFragment.availableDurationOptions("1 Day").first()
        assertNotNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("Unsupported", validOptionElsewhere))
    }

    @Test
    fun submitBorrowRequest_dispatchesPositiveMillisAndAgreedSummaryWithoutPrematureDeadline() {
        val item = CampusItem(
            id = "confirm_test_item_1",
            title = "Casio Scientific Calculator",
            pickupSpot = "Gujarat University Central Library — Main Entrance",
            maxDuration = "A Few Hours",
            ownerUid = "uid_owner",
            ownerName = "Priya"
        )

        val options = BorrowConfirmBottomSheetFragment.availableDurationOptions(item.maxDuration)
        val sixHours = options.last()
        assertEquals("6 hours", sixHours.label)
        assertEquals(6L * MILLIS_PER_HOUR, sixHours.durationMillis)
        assertEquals("Within 6 hours of pickup", sixHours.agreedSummary)

        // Null selection does NOT call dispatcher
        var dispatcherCalled = false
        var validationCallbackSuccess = true
        var validationCallbackErr: String? = null
        val rejected = BorrowConfirmBottomSheetFragment.submitBorrowRequest(
            item = item,
            selectedOption = null,
            borrowerNote = "Need for exam",
            pin = "4892",
            dispatcher = BorrowRequestDispatcher { _, _, _, _, _, _ ->
                dispatcherCalled = true
                error("Dispatcher should not be called when no duration is selected")
            }
        ) { success, err ->
            validationCallbackSuccess = success
            validationCallbackErr = err
        }
        assertNull(rejected)
        assertFalse(dispatcherCalled)
        assertFalse(validationCallbackSuccess)
        assertNotNull(validationCallbackErr)

        // Valid selection passes exact positive requestedDurationMillis & human-readable summary
        var capturedReturnTime: String? = null
        var capturedDurationMillis: Long? = null
        var capturedNote: String? = null
        var capturedPin: String? = null
        val recordingDispatcher = BorrowRequestDispatcher { targetItem, returnTime, note, pin, requestedDurationMillis, onComplete ->
            dispatcherCalled = true
            capturedReturnTime = returnTime
            capturedDurationMillis = requestedDurationMillis
            capturedNote = note
            capturedPin = pin
            val fake = ExchangeItem(
                id = "ex_recorded",
                itemId = targetItem.id,
                type = com.borrowbuddy.app.model.ExchangeType.BORROW,
                title = targetItem.title,
                ownerName = targetItem.ownerName,
                borrowerName = "Harsh",
                pickupSpot = targetItem.pickupSpot,
                duration = targetItem.maxDuration,
                requestDate = "Just now",
                expectedReturnDate = returnTime,
                borrowerNote = note,
                status = ExchangeStatus.AWAITING_RESPONSE,
                pin = pin,
                requestedDurationMillis = requestedDurationMillis
            )
            onComplete?.invoke(true, null)
            fake
        }

        var submitSuccess = false
        val created = BorrowConfirmBottomSheetFragment.submitBorrowRequest(
            item = item,
            selectedOption = sixHours,
            borrowerNote = "Statistics practical",
            pin = "4892",
            dispatcher = recordingDispatcher
        ) { success, _ -> submitSuccess = success }

        assertTrue(dispatcherCalled)
        assertTrue(submitSuccess)
        assertNotNull(created)
        assertEquals("Within 6 hours of pickup", capturedReturnTime)
        assertEquals(6L * MILLIS_PER_HOUR, capturedDurationMillis)
        assertEquals("Statistics practical", capturedNote)
        assertEquals("4892", capturedPin)
    }

    @Test
    fun submitBorrowRequest_storesDurationInExchangeRepositoryAndDefersDeadlineUntilHandover() {
        ExchangeRepository.clearSession()
        val item = CampusItem(
            id = "confirm_repo_integration_item",
            title = "Arduino Starter Kit",
            pickupSpot = "NRS Lab",
            maxDuration = "2 Days",
            ownerUid = "uid_owner",
            ownerName = "Amit"
        )
        val chosen = BorrowConfirmBottomSheetFragment.availableDurationOptions(item.maxDuration)
            .first { it.label == "2 days" }

        var callbackSuccess = false
        val created = BorrowConfirmBottomSheetFragment.submitBorrowRequest(
            item = item,
            selectedOption = chosen,
            borrowerNote = "IoT lab project",
            pin = "6123"
        ) { success, _ -> callbackSuccess = success }

        assertTrue(callbackSuccess)
        assertNotNull(created)

        val stored = ExchangeRepository.findById(created!!.id)
        assertNotNull(stored)
        assertEquals(ExchangeStatus.AWAITING_RESPONSE, stored?.status)
        assertEquals(2L * MILLIS_PER_DAY, stored?.requestedDurationMillis)
        assertEquals("Within 2 days of pickup", stored?.expectedReturnDate)
        // Deadline does not start at request creation; only after confirmed handover
        assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(stored!!))

        ExchangeRepository.clearSession()
    }
}
