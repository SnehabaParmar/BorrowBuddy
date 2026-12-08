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
        assertNotNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("1 Day", null, borrowerAcknowledged = true))

        // Out-of-policy option (e.g. 2 days for "A Few Hours" listing) is blocked
        val tooLongOption = BorrowConfirmBottomSheetFragment.availableDurationOptions("Up to 2 days").last()
        assertNotNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("A Few Hours", tooLongOption, borrowerAcknowledged = true))

        // Invalid listing duration blocks submission even if an arbitrary option is passed
        val validOptionElsewhere = BorrowConfirmBottomSheetFragment.availableDurationOptions("1 Day").first()
        assertNotNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("Unsupported", validOptionElsewhere, borrowerAcknowledged = true))

        // Unchecked acknowledgement blocks submission even with valid duration
        val ackError = BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("1 Day", validOptionElsewhere, borrowerAcknowledged = false)
        assertEquals(BorrowConfirmBottomSheetFragment.ACKNOWLEDGEMENT_REQUIRED_ERROR, ackError)
        assertNull(BorrowConfirmBottomSheetFragment.validateSelectionBeforeSubmit("1 Day", validOptionElsewhere, borrowerAcknowledged = true))
    }

    @Test
    fun submitBorrowRequest_dispatchesPositiveMillisAndAgreedSummaryWithoutPrematureDeadline() {
        val item = CampusItem(
            id = "confirm_test_item_1",
            title = "Casio Scientific Calculator",
            condition = "Like New",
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
            borrowerAcknowledged = true,
            dispatcher = BorrowRequestDispatcher { _, _, _, _, _, _, _ ->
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

        // Unacknowledged selection does NOT call dispatcher
        var unackCallbackSuccess = true
        var unackCallbackErr: String? = null
        val rejectedUnack = BorrowConfirmBottomSheetFragment.submitBorrowRequest(
            item = item,
            selectedOption = sixHours,
            borrowerNote = "Need for exam",
            pin = "4892",
            borrowerAcknowledged = false,
            dispatcher = BorrowRequestDispatcher { _, _, _, _, _, _, _ ->
                dispatcherCalled = true
                error("Dispatcher should not be called without borrower acknowledgement")
            }
        ) { success, err ->
            unackCallbackSuccess = success
            unackCallbackErr = err
        }
        assertNull(rejectedUnack)
        assertFalse(dispatcherCalled)
        assertFalse(unackCallbackSuccess)
        assertEquals(BorrowConfirmBottomSheetFragment.ACKNOWLEDGEMENT_REQUIRED_ERROR, unackCallbackErr)

        // Valid selection + explicit acknowledgement passes positive requestedDurationMillis & borrowerAcknowledged = true
        var capturedReturnTime: String? = null
        var capturedDurationMillis: Long? = null
        var capturedNote: String? = null
        var capturedPin: String? = null
        var capturedAcknowledged: Boolean? = null
        val recordingDispatcher = BorrowRequestDispatcher { targetItem, returnTime, note, pin, requestedDurationMillis, acknowledged, onComplete ->
            dispatcherCalled = true
            capturedReturnTime = returnTime
            capturedDurationMillis = requestedDurationMillis
            capturedNote = note
            capturedPin = pin
            capturedAcknowledged = acknowledged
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
                requestedDurationMillis = requestedDurationMillis,
                borrowerAcknowledged = acknowledged,
                borrowerAcknowledgementVersion = "1.0"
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
            borrowerAcknowledged = true,
            dispatcher = recordingDispatcher
        ) { success, _ -> submitSuccess = success }

        assertTrue(dispatcherCalled)
        assertTrue(submitSuccess)
        assertNotNull(created)
        assertEquals("Within 6 hours of pickup", capturedReturnTime)
        assertEquals(6L * MILLIS_PER_HOUR, capturedDurationMillis)
        assertEquals("Statistics practical", capturedNote)
        assertEquals("4892", capturedPin)
        assertEquals(true, capturedAcknowledged)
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
            pin = "6123",
            borrowerAcknowledged = true
        ) { success, _ -> callbackSuccess = success }

        assertTrue(callbackSuccess)
        assertNotNull(created)

        val stored = ExchangeRepository.findById(created!!.id)
        assertNotNull(stored)
        assertEquals(ExchangeStatus.AWAITING_RESPONSE, stored?.status)
        assertEquals(2L * MILLIS_PER_DAY, stored?.requestedDurationMillis)
        assertEquals("Within 2 days of pickup", stored?.expectedReturnDate)
        assertTrue(stored?.borrowerAcknowledged == true)
        assertEquals("1.0", stored?.borrowerAcknowledgementVersion)
        assertNotNull(stored?.borrowerAcknowledgedAtMillis)
        // Deadline does not start at request creation; only after confirmed handover
        assertNull(ExchangeRepository.calculateEffectiveDueAtMillis(stored!!))

        ExchangeRepository.clearSession()
    }

    @Test
    fun acknowledgementSummaryAndDurationReset_reflectsTermsAndProtectsLegacyDetailDisplay() {
        val item = CampusItem(
            id = "item_ack_ui",
            title = "Scientific Calculator",
            condition = "Like New",
            pickupSpot = "Gujarat University Central Library — Main Entrance",
            maxDuration = "1 Day",
            ownerUid = "uid_owner",
            ownerName = "Priya Patel"
        )
        val twoHours = BorrowConfirmBottomSheetFragment.availableDurationOptions(item.maxDuration).first { it.label == "2 hours" }
        val oneDay = BorrowConfirmBottomSheetFragment.availableDurationOptions(item.maxDuration).first { it.label == "1 day" }

        val unselectedSummary = BorrowConfirmBottomSheetFragment.buildAcknowledgementSummary(item, null)
        assertTrue(unselectedSummary.contains("Scientific Calculator"))
        assertTrue(unselectedSummary.contains("Like New"))
        assertTrue(unselectedSummary.contains("Priya Patel"))
        assertTrue(unselectedSummary.contains("selected borrowing duration"))
        assertTrue(unselectedSummary.contains("Central Library"))

        val twoHourSummary = BorrowConfirmBottomSheetFragment.buildAcknowledgementSummary(item, twoHours)
        assertTrue(twoHourSummary.contains("2 hours (from physical handover)"))
        assertTrue(twoHourSummary.contains("reasonable wear and tear"))

        // Changing duration after acknowledging forces re-acknowledgement
        assertTrue(BorrowConfirmBottomSheetFragment.shouldResetAcknowledgementOnDurationChange(twoHours, oneDay, true))
        assertFalse(BorrowConfirmBottomSheetFragment.shouldResetAcknowledgementOnDurationChange(twoHours, twoHours, true))
        assertFalse(BorrowConfirmBottomSheetFragment.shouldResetAcknowledgementOnDurationChange(twoHours, oneDay, false))

        // Exchange detail display: acknowledged vs legacy
        val ackExchange = ExchangeItem(
            id = "ex_detail_ack",
            itemId = item.id,
            type = com.borrowbuddy.app.model.ExchangeType.BORROW,
            title = item.title,
            ownerName = item.ownerName,
            borrowerName = "Harsh",
            pickupSpot = item.pickupSpot,
            duration = item.maxDuration,
            requestDate = "Just now",
            expectedReturnDate = "Within 2 hours of pickup",
            status = ExchangeStatus.AWAITING_RESPONSE,
            requestedDurationMillis = twoHours.durationMillis,
            borrowerAcknowledged = true,
            borrowerAcknowledgementVersion = "1.0",
            borrowerAcknowledgedAtMillis = 1733600000000L
        )
        val displayAck = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(
            ackExchange,
            zoneId = java.time.ZoneId.of("UTC"),
            locale = java.util.Locale.US
        )
        assertTrue(displayAck.isVisible)
        assertEquals("Acknowledged", displayAck.statusText)
        assertEquals("Terms & Conditions v1.0", displayAck.versionText)
        assertTrue(displayAck.timestampText.contains("Dec"))
        assertEquals("Within 2h of pickup", displayAck.agreedDurationText)

        // Legacy exchange hides proof section completely
        val legacyExchange = ackExchange.copy(
            borrowerAcknowledged = false,
            borrowerAcknowledgementVersion = "",
            borrowerAcknowledgedAtMillis = null
        )
        val displayLegacy = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(legacyExchange)
        assertFalse(displayLegacy.isVisible)
        assertEquals("", displayLegacy.statusText)
        assertEquals("", displayLegacy.timestampText)
    }

    @Test
    fun buildAcknowledgementDisplayInfo_usesRequestedDurationMillisExclusivelyAndHandlesInvalidValues() {
        val baseExchange = ExchangeItem(
            id = "ex_detail_duration_rules",
            itemId = "item_1",
            type = com.borrowbuddy.app.model.ExchangeType.BORROW,
            title = "Scientific Calculator",
            ownerName = "Priya Patel",
            borrowerName = "Harsh",
            pickupSpot = "Central Library",
            duration = "1 Week",
            requestDate = "Just now",
            expectedReturnDate = "Tomorrow, 5:00 PM",
            status = ExchangeStatus.AWAITING_RESPONSE,
            requestedDurationMillis = 6L * MILLIS_PER_HOUR,
            borrowerAcknowledged = true,
            borrowerAcknowledgementVersion = "1.0",
            borrowerAcknowledgedAtMillis = 1733600000000L
        )
        val utcZone = java.time.ZoneId.of("UTC")

        // 1. requestedDurationMillis takes precedence over conflicting expectedReturnDate & item.duration
        val conflictingDisplay = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(
            baseExchange,
            zoneId = utcZone,
            locale = java.util.Locale.US
        )
        assertTrue(conflictingDisplay.isVisible)
        assertEquals("Within 6h of pickup", conflictingDisplay.agreedDurationText)
        assertTrue(conflictingDisplay.timestampText.contains("Dec"))

        // 2. Null duration displays "Not specified" without falling back to expectedReturnDate or item.duration
        val nullDurationDisplay = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(
            baseExchange.copy(requestedDurationMillis = null),
            zoneId = utcZone,
            locale = java.util.Locale.US
        )
        assertTrue(nullDurationDisplay.isVisible)
        assertEquals("Not specified", nullDurationDisplay.agreedDurationText)
        assertTrue(nullDurationDisplay.timestampText.contains("Dec"))

        // 3. Zero duration displays "Not specified"
        val zeroDurationDisplay = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(
            baseExchange.copy(requestedDurationMillis = 0L),
            zoneId = utcZone,
            locale = java.util.Locale.US
        )
        assertEquals("Not specified", zeroDurationDisplay.agreedDurationText)

        // 4. Negative duration displays "Not specified"
        val negativeDurationDisplay = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(
            baseExchange.copy(requestedDurationMillis = -5000L),
            zoneId = utcZone,
            locale = java.util.Locale.US
        )
        assertEquals("Not specified", negativeDurationDisplay.agreedDurationText)

        // 5. Missing timestamp still uses fallback wording, and legacy exchange remains hidden
        val noTimestampDisplay = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(
            baseExchange.copy(borrowerAcknowledgedAtMillis = null),
            zoneId = utcZone,
            locale = java.util.Locale.US
        )
        assertTrue(noTimestampDisplay.isVisible)
        assertEquals("Recorded at request", noTimestampDisplay.timestampText)

        val legacyDisplay = com.borrowbuddy.app.ui.ExchangeDetailBottomSheetFragment.buildAcknowledgementDisplayInfo(
            baseExchange.copy(borrowerAcknowledged = false),
            zoneId = utcZone,
            locale = java.util.Locale.US
        )
        assertFalse(legacyDisplay.isVisible)
        assertEquals("", legacyDisplay.agreedDurationText)
        assertEquals("", legacyDisplay.timestampText)
    }
}
