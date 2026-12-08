package com.borrowbuddy.app.util

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Canonical borrowing-duration policy parsed from a listing's `maxDuration` label.
 *
 * When [isFlexible] is `true`, [maxDurationMillis] represents the standardized campus maximum
 * window ([TimeManagementHelper.FLEXIBLE_MAX_DURATION_MILLIS], 7 days) matching UI choices.
 */
data class BorrowDurationSpec(
    val canonicalLabel: String,
    val maxDurationMillis: Long?,
    val isFlexible: Boolean
)

/**
 * Effective availability state of a campus listing at a point in time.
 */
enum class ListingAvailabilityStatus {
    AVAILABLE,
    PAUSED,
    LENT_OUT,
    UPCOMING,
    EXPIRED
}

/**
 * Pure Kotlin time-management utility for BorrowBuddy.
 *
 * Covers borrowing-duration policy parsing and validation, request expiration math,
 * deadline status checks, countdown formatting, and `java.time`-based date formatting.
 *
 * Intentionally accepts explicit `nowMillis` and `ZoneId` parameters and maintains zero
 * dependencies on Android `Context`, UI classes, or Firebase.
 */
object TimeManagementHelper {

    const val MILLIS_PER_MINUTE: Long = 60_000L
    const val MILLIS_PER_HOUR: Long = 3_600_000L
    const val MILLIS_PER_DAY: Long = 86_400_000L

    /** Minimum permitted borrowing duration matching the shortest UI choice (`"2 hours"`). */
    const val MIN_BORROW_DURATION_MILLIS: Long = 2L * MILLIS_PER_HOUR

    /** Campus peer-lending upper bound represented by the `"A Few Hours"` duration chip. */
    const val FEW_HOURS_DURATION_MILLIS: Long = 6L * MILLIS_PER_HOUR

    /** Standardized maximum borrowing duration for `"Flexible"` listings (`7 days`). */
    const val FLEXIBLE_MAX_DURATION_MILLIS: Long = 7L * MILLIS_PER_DAY

    const val LABEL_A_FEW_HOURS = "A Few Hours"
    const val LABEL_ONE_DAY = "1 Day"
    const val LABEL_UP_TO_TWO_DAYS = "Up to 2 days"
    const val LABEL_UP_TO_THREE_DAYS = "Up to 3 days"
    const val LABEL_ONE_WEEK = "1 Week"
    const val LABEL_FLEXIBLE = "Flexible"

    private const val PATTERN_DATE_TIME = "dd MMM, h:mm a"
    private const val PATTERN_DATE = "dd MMM yyyy"
    private const val PATTERN_TIME = "h:mm a"

    private val WHITESPACE_REGEX = Regex("\\s+")

    private val DURATION_SPEC_BY_KEY: Map<String, BorrowDurationSpec> = mapOf(
        "a few hours" to BorrowDurationSpec(
            canonicalLabel = LABEL_A_FEW_HOURS,
            maxDurationMillis = FEW_HOURS_DURATION_MILLIS,
            isFlexible = false
        ),
        "1 day" to BorrowDurationSpec(
            canonicalLabel = LABEL_ONE_DAY,
            maxDurationMillis = 1L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "up to 1 day" to BorrowDurationSpec(
            canonicalLabel = LABEL_ONE_DAY,
            maxDurationMillis = 1L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "up to 2 days" to BorrowDurationSpec(
            canonicalLabel = LABEL_UP_TO_TWO_DAYS,
            maxDurationMillis = 2L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "2 days" to BorrowDurationSpec(
            canonicalLabel = LABEL_UP_TO_TWO_DAYS,
            maxDurationMillis = 2L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "up to 3 days" to BorrowDurationSpec(
            canonicalLabel = LABEL_UP_TO_THREE_DAYS,
            maxDurationMillis = 3L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "3 days" to BorrowDurationSpec(
            canonicalLabel = LABEL_UP_TO_THREE_DAYS,
            maxDurationMillis = 3L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "1 week" to BorrowDurationSpec(
            canonicalLabel = LABEL_ONE_WEEK,
            maxDurationMillis = 7L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "up to 1 week" to BorrowDurationSpec(
            canonicalLabel = LABEL_ONE_WEEK,
            maxDurationMillis = 7L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "7 days" to BorrowDurationSpec(
            canonicalLabel = LABEL_ONE_WEEK,
            maxDurationMillis = 7L * MILLIS_PER_DAY,
            isFlexible = false
        ),
        "flexible" to BorrowDurationSpec(
            canonicalLabel = LABEL_FLEXIBLE,
            maxDurationMillis = FLEXIBLE_MAX_DURATION_MILLIS,
            isFlexible = true
        )
    )

    // ==================== 1. BORROWING DURATION ====================

    /**
     * Parses a listing's `maxDuration` label (including aliases such as `"2 Days"` and `"3 Days"`)
     * into a [BorrowDurationSpec], or returns `null` when [durationLabel] is null, blank, or unknown.
     */
    fun parseBorrowDuration(durationLabel: String?): BorrowDurationSpec? {
        val normalizedKey = normalizeLabelKey(durationLabel) ?: return null
        return DURATION_SPEC_BY_KEY[normalizedKey]
    }

    /**
     * Returns the fixed maximum borrowing duration in milliseconds for [durationLabel], or `null`
     * when [durationLabel] is `"Flexible"` (unbounded) or invalid/unknown.
     */
    fun getMaxDurationMillis(durationLabel: String?): Long? {
        return parseBorrowDuration(durationLabel)?.maxDurationMillis
    }

    /**
     * Returns `true` when [proposedReturnAtMillis] is at least [MIN_BORROW_DURATION_MILLIS]
     * (2 hours) after [startMillis] and within the listing's [durationLabel] policy.
     *
     * Unrecognized, null, or blank duration labels, non-positive timestamps, or durations outside
     * `[2 hours, maxDurationMillis]` return `false`.
     */
    fun isReturnWithinPermittedDuration(
        durationLabel: String?,
        startMillis: Long,
        proposedReturnAtMillis: Long?
    ): Boolean {
        if (!isValidPositiveEpoch(startMillis)) return false
        if (proposedReturnAtMillis == null || !isValidPositiveEpoch(proposedReturnAtMillis)) return false
        if (proposedReturnAtMillis <= startMillis) return false

        val spec = parseBorrowDuration(durationLabel) ?: return false
        val maxDurationMillis = spec.maxDurationMillis ?: return false
        val requestedSpan = proposedReturnAtMillis - startMillis
        return requestedSpan >= MIN_BORROW_DURATION_MILLIS && requestedSpan <= maxDurationMillis
    }

    /**
     * Adds a positive [durationMillis] offset to a valid epoch [startMillis] using overflow-safe
     * arithmetic, or returns `null` when either input is missing/non-positive or addition overflows.
     */
    fun calculateDeadlineMillis(startMillis: Long?, durationMillis: Long?): Long? {
        if (startMillis == null || !isValidPositiveEpoch(startMillis)) return null
        if (durationMillis == null || !isValidPositiveEpoch(durationMillis)) return null
        return safeAddMillis(startMillis, durationMillis)
    }

    /**
     * Computes the maximum permitted return deadline epoch milliseconds from [startMillis] and
     * [durationLabel], or `null` when [durationLabel] is `"Flexible"`, unrecognized, or adding
     * the duration overflows [Long.MAX_VALUE].
     */
    fun calculateMaxReturnDeadlineMillis(startMillis: Long, durationLabel: String?): Long? {
        val maxDurationMillis = getMaxDurationMillis(durationLabel) ?: return null
        return calculateDeadlineMillis(startMillis, maxDurationMillis)
    }

    // ==================== 2. DEADLINE CALCULATIONS ====================

    /**
     * Calculates an expiration epoch timestamp from [createdAtMillis] and [expirationHours].
     * Returns `null` when [createdAtMillis] is invalid (`<= 0`), [expirationHours] is non-positive,
     * or the resulting timestamp overflows `Long.MAX_VALUE`.
     */
    fun calculateExpirationTimestampMillis(createdAtMillis: Long, expirationHours: Int): Long? {
        if (!isValidPositiveEpoch(createdAtMillis) || expirationHours <= 0) return null
        val offsetMillis = try {
            Math.multiplyExact(expirationHours.toLong(), MILLIS_PER_HOUR)
        } catch (_: ArithmeticException) {
            return null
        }
        return safeAddMillis(createdAtMillis, offsetMillis)
    }

    /**
     * Returns `true` when [proposedDeadlineAtMillis] is a valid epoch timestamp strictly in the
     * future relative to [nowMillis].
     */
    fun isDeadlineInFuture(proposedDeadlineAtMillis: Long?, nowMillis: Long): Boolean {
        if (proposedDeadlineAtMillis == null || !isValidPositiveEpoch(proposedDeadlineAtMillis)) return false
        if (nowMillis < 0L) return false
        return proposedDeadlineAtMillis > nowMillis
    }

    /**
     * Validates an optional availability window (`[availableFromMillis, availableUntilMillis)`).
     *
     * - `null` [availableFromMillis] means no start restriction.
     * - `null` [availableUntilMillis] means no end restriction.
     * - When both exist, [availableUntilMillis] must be strictly greater than [availableFromMillis].
     * - When [nowMillis] is provided and [availableUntilMillis] is non-null, the end must be strictly
     *   in the future relative to [nowMillis].
     *
     * Returns `null` when valid, or a clear validation error message otherwise.
     */
    @JvmOverloads
    fun validateAvailabilityWindow(
        availableFromMillis: Long?,
        availableUntilMillis: Long?,
        nowMillis: Long? = null
    ): String? {
        if (availableFromMillis != null && !isValidPositiveEpoch(availableFromMillis)) {
            return "Availability start time is invalid"
        }
        if (availableUntilMillis != null && !isValidPositiveEpoch(availableUntilMillis)) {
            return "Availability end time is invalid"
        }
        if (availableFromMillis != null &&
            availableUntilMillis != null &&
            availableUntilMillis <= availableFromMillis
        ) {
            return "Availability end time must be after start time"
        }
        if (nowMillis != null && availableUntilMillis != null) {
            if (!isDeadlineInFuture(availableUntilMillis, nowMillis)) {
                return "Availability end time must be in the future"
            }
        }
        return null
    }

    /**
     * Returns `true` when [validateAvailabilityWindow] succeeds for the supplied bounds.
     */
    @JvmOverloads
    fun isValidAvailabilityWindow(
        availableFromMillis: Long?,
        availableUntilMillis: Long?,
        nowMillis: Long? = null
    ): Boolean {
        return validateAvailabilityWindow(availableFromMillis, availableUntilMillis, nowMillis) == null
    }

    /**
     * Determines whether [nowMillis] falls inside the availability window `[availableFromMillis, availableUntilMillis)`.
     *
     * - `null` start means no start restriction.
     * - `null` end means no end restriction.
     * - Invalid bounds (`<= 0` or `end <= start`) or negative [nowMillis] fail safely (`false`).
     * - Inclusive at [availableFromMillis], exclusive at [availableUntilMillis].
     */
    fun isWithinAvailabilityWindow(
        availableFromMillis: Long?,
        availableUntilMillis: Long?,
        nowMillis: Long
    ): Boolean {
        if (nowMillis < 0L) return false
        if (validateAvailabilityWindow(availableFromMillis, availableUntilMillis, nowMillis = null) != null) {
            return false
        }
        if (availableFromMillis != null && nowMillis < availableFromMillis) {
            return false
        }
        if (availableUntilMillis != null && nowMillis >= availableUntilMillis) {
            return false
        }
        return true
    }

    /**
     * Converts [date] to local midnight (`00:00:00.000`) epoch milliseconds in [zoneId].
     */
    @JvmOverloads
    fun startOfLocalDayMillis(date: LocalDate, zoneId: ZoneId = ZoneId.systemDefault()): Long {
        return date.atStartOfDay(zoneId).toInstant().toEpochMilli()
    }

    /**
     * Converts [date] to the final millisecond of that local calendar day (`23:59:59.999` or
     * next local midnight minus 1ms, safe across DST shifts) in [zoneId].
     */
    @JvmOverloads
    fun endOfLocalDayMillis(date: LocalDate, zoneId: ZoneId = ZoneId.systemDefault()): Long {
        return date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
    }

    /**
     * Combines [date] and [time] in [zoneId] into epoch milliseconds.
     */
    @JvmOverloads
    fun localDateTimeMillis(
        date: LocalDate,
        time: LocalTime,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        return LocalDateTime.of(date, time).atZone(zoneId).toInstant().toEpochMilli()
    }

    /**
     * Evaluates a listing's effective availability status at [nowMillis] without external I/O.
     *
     * Precedence and boundary rules:
     * 1. [hasActiveExchange] takes precedence over all other states -> [ListingAvailabilityStatus.LENT_OUT].
     * 2. `!isAvailable` -> [ListingAvailabilityStatus.PAUSED].
     * 3. `"MANUAL"` (and unknown/legacy modes) ignore date bounds -> [ListingAvailabilityStatus.AVAILABLE].
     * 4. Scheduled modes (`"DATE_RANGE"`, `"TIME_WINDOW"`): invalid/inverted/non-positive bounds or
     *    `nowMillis >= availableUntilMillis` -> [ListingAvailabilityStatus.EXPIRED] (end is exclusive);
     *    `nowMillis < availableFromMillis` -> [ListingAvailabilityStatus.UPCOMING] (start is inclusive).
     */
    @JvmOverloads
    fun evaluateAvailabilityStatus(
        isAvailable: Boolean,
        availabilityMode: String?,
        availableFromMillis: Long?,
        availableUntilMillis: Long?,
        hasActiveExchange: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): ListingAvailabilityStatus {
        if (hasActiveExchange) {
            return ListingAvailabilityStatus.LENT_OUT
        }
        if (!isAvailable) {
            return ListingAvailabilityStatus.PAUSED
        }
        val normalizedMode = availabilityMode?.trim()?.uppercase(Locale.US)
        if (normalizedMode != "DATE_RANGE" && normalizedMode != "TIME_WINDOW") {
            return ListingAvailabilityStatus.AVAILABLE
        }
        if (nowMillis < 0L) {
            return ListingAvailabilityStatus.EXPIRED
        }
        if (availableFromMillis != null && availableFromMillis <= 0L) {
            return ListingAvailabilityStatus.EXPIRED
        }
        if (availableUntilMillis != null && availableUntilMillis <= 0L) {
            return ListingAvailabilityStatus.EXPIRED
        }
        if (availableFromMillis != null &&
            availableUntilMillis != null &&
            availableUntilMillis <= availableFromMillis
        ) {
            return ListingAvailabilityStatus.EXPIRED
        }
        if (availableUntilMillis != null && nowMillis >= availableUntilMillis) {
            return ListingAvailabilityStatus.EXPIRED
        }
        if (availableFromMillis != null && nowMillis < availableFromMillis) {
            return ListingAvailabilityStatus.UPCOMING
        }
        return ListingAvailabilityStatus.AVAILABLE
    }

    /**
     * Formats a user-facing explanation when [status] is not [ListingAvailabilityStatus.AVAILABLE].
     * Returns `null` when [status] is [ListingAvailabilityStatus.AVAILABLE].
     */
    @JvmOverloads
    fun formatAvailabilityUnavailableReason(
        status: ListingAvailabilityStatus,
        availableFromMillis: Long? = null,
        availabilityMode: String? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): String? {
        return when (status) {
            ListingAvailabilityStatus.AVAILABLE -> null
            ListingAvailabilityStatus.PAUSED -> "Paused by owner"
            ListingAvailabilityStatus.LENT_OUT -> "Currently lent out"
            ListingAvailabilityStatus.UPCOMING -> {
                val formattedStart = if (availableFromMillis != null && availableFromMillis > 0L) {
                    val mode = availabilityMode?.trim()?.uppercase(Locale.US)
                    if (mode == "DATE_RANGE") {
                        formatDate(availableFromMillis, zoneId, locale)
                    } else {
                        formatDateTime(availableFromMillis, zoneId, locale)
                    }
                } else {
                    ""
                }
                if (formattedStart.isNotEmpty()) {
                    "Available from $formattedStart"
                } else {
                    "Not available yet"
                }
            }
            ListingAvailabilityStatus.EXPIRED -> "Availability period ended"
        }
    }

    // ==================== 3. TIME STATUS ====================

    /**
     * Returns `true` when [deadlineAtMillis] is a valid epoch timestamp that has been reached or
     * passed (`nowMillis >= deadlineAtMillis`).
     *
     * Null, non-positive [deadlineAtMillis], or negative [nowMillis] return `false` so missing
     * legacy timestamps are never misclassified as overdue or expired.
     */
    fun hasDeadlinePassed(deadlineAtMillis: Long?, nowMillis: Long): Boolean {
        if (deadlineAtMillis == null || !isValidPositiveEpoch(deadlineAtMillis)) return false
        if (nowMillis < 0L) return false
        return nowMillis >= deadlineAtMillis
    }

    /**
     * Returns `true` when a request created at [createdAtMillis] with [expirationHours] has expired
     * at [nowMillis]. Returns `false` if inputs are missing or invalid.
     */
    fun isExpired(createdAtMillis: Long, expirationHours: Int, nowMillis: Long): Boolean {
        val expiresAtMillis = calculateExpirationTimestampMillis(createdAtMillis, expirationHours)
            ?: return false
        return hasDeadlinePassed(expiresAtMillis, nowMillis)
    }

    /**
     * Formats remaining or past-due time for a deadline relative to [nowMillis]:
     * - Future: `"Due in 45m"`, `"Due in 4h"`, `"Due in 1d 2h"`, `"Due in < 1m"`
     * - At/past deadline when [showOverdueDuration] is `false`: `"Expired"`
     * - At/past deadline when [showOverdueDuration] is `true`: `"Overdue"` (at exact deadline) or
     *   `"Overdue by 2h"`, `"Overdue by 45m"`, `"Overdue by 1d 2h"`, `"Overdue by < 1m"`
     *
     * Returns `null` when [deadlineAtMillis] is null/non-positive or [nowMillis] is negative.
     */
    @JvmOverloads
    fun formatRemainingTime(
        deadlineAtMillis: Long?,
        nowMillis: Long,
        showOverdueDuration: Boolean = true
    ): String? {
        return formatDeadlineRemainingInternal(
            deadlineAtMillis = deadlineAtMillis,
            nowMillis = nowMillis,
            futurePrefix = "Due in",
            showOverdueDuration = showOverdueDuration
        )
    }

    /**
     * Convenience wrapper for expiration-style deadlines (e.g., request TTL) returning `"Due in ..."`
     * while active and `"Expired"` once [deadlineAtMillis] has passed.
     */
    fun formatExpirationStatus(deadlineAtMillis: Long?, nowMillis: Long): String? {
        return formatRemainingTime(
            deadlineAtMillis = deadlineAtMillis,
            nowMillis = nowMillis,
            showOverdueDuration = false
        )
    }

    /**
     * Formats remaining validity for an expiring entity (such as a Glance Request) as
     * `"Expires in 5h"`, `"Expires in 30m"`, etc., or returns `"Expired"` once [expiresAtMillis]
     * is reached/passed. Returns `null` when timestamps are null or invalid.
     */
    fun formatExpiresInStatus(expiresAtMillis: Long?, nowMillis: Long): String? {
        return formatDeadlineRemainingInternal(
            deadlineAtMillis = expiresAtMillis,
            nowMillis = nowMillis,
            futurePrefix = "Expires in",
            showOverdueDuration = false
        )
    }

    private fun formatDeadlineRemainingInternal(
        deadlineAtMillis: Long?,
        nowMillis: Long,
        futurePrefix: String,
        showOverdueDuration: Boolean
    ): String? {
        if (deadlineAtMillis == null || !isValidPositiveEpoch(deadlineAtMillis)) return null
        if (nowMillis < 0L) return null

        val remainingMillis = deadlineAtMillis - nowMillis
        if (remainingMillis > 0L) {
            return "$futurePrefix ${formatCompactDuration(remainingMillis)}"
        }
        if (!showOverdueDuration) {
            return "Expired"
        }
        val overdueMillis = -remainingMillis
        if (overdueMillis == 0L) {
            return "Overdue"
        }
        return "Overdue by ${formatCompactDuration(overdueMillis)}"
    }

    /**
     * Formats a positive duration into compact campus-friendly units:
     * - `< 1 minute`: `"< 1m"`
     * - `< 1 hour`: `"45m"`
     * - `< 1 day`: `"4h"` or `"4h 15m"`
     * - `>= 1 day`: `"1d"` or `"1d 2h"`
     */
    fun formatCompactDuration(durationMillis: Long): String {
        require(durationMillis >= 0L) { "durationMillis must be non-negative" }

        if (durationMillis < MILLIS_PER_MINUTE) {
            return "< 1m"
        }

        val totalMinutes = TimeUnit.MILLISECONDS.toMinutes(durationMillis)
        val totalHours = totalMinutes / 60L
        val days = totalHours / 24L
        val remHours = totalHours % 24L
        val remMinutes = totalMinutes % 60L

        return when {
            days > 0L -> if (remHours > 0L) "${days}d ${remHours}h" else "${days}d"
            totalHours > 0L -> if (remMinutes > 0L) "${totalHours}h ${remMinutes}m" else "${totalHours}h"
            else -> "${remMinutes}m"
        }
    }

    // ==================== 4. DATE FORMATTING ====================

    /**
     * Formats [timestampMillis] as `"dd MMM, h:mm a"` (e.g., `"02 Dec, 5:00 PM"`), or returns
     * an empty string when [timestampMillis] is null or non-positive.
     */
    @JvmOverloads
    fun formatDateTime(
        timestampMillis: Long?,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): String {
        return formatWithPattern(timestampMillis, PATTERN_DATE_TIME, zoneId, locale)
    }

    /**
     * Formats [timestampMillis] as `"dd MMM yyyy"` (e.g., `"02 Dec 2026"`), or returns
     * an empty string when [timestampMillis] is null or non-positive.
     */
    @JvmOverloads
    fun formatDate(
        timestampMillis: Long?,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): String {
        return formatWithPattern(timestampMillis, PATTERN_DATE, zoneId, locale)
    }

    /**
     * Formats [timestampMillis] as `"h:mm a"` (e.g., `"5:00 PM"`), or returns
     * an empty string when [timestampMillis] is null or non-positive.
     */
    @JvmOverloads
    fun formatTime(
        timestampMillis: Long?,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): String {
        return formatWithPattern(timestampMillis, PATTERN_TIME, zoneId, locale)
    }

    /**
     * Formats [timestampMillis] contextually relative to [nowMillis] using calendar day comparison
     * in [zoneId] (e.g., `"Today, 5:00 PM"`, `"Tomorrow, 12:00 PM"`, `"Yesterday, 4:15 PM"`, or
     * `"02 Dec, 5:00 PM"` for further dates), never relying on string parsing.
     *
     * Returns an empty string when [timestampMillis] is null/non-positive or [nowMillis] is negative.
     */
    @JvmOverloads
    fun formatContextualDateTime(
        timestampMillis: Long?,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): String {
        if (timestampMillis == null || !isValidPositiveEpoch(timestampMillis) || nowMillis < 0L) {
            return ""
        }
        val targetZoned = Instant.ofEpochMilli(timestampMillis).atZone(zoneId)
        val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val targetDate = targetZoned.toLocalDate()
        val nowDate = nowZoned.toLocalDate()
        val timeText = formatWithPattern(timestampMillis, PATTERN_TIME, zoneId, locale)

        return when (targetDate) {
            nowDate -> "Today, $timeText"
            nowDate.plusDays(1) -> "Tomorrow, $timeText"
            nowDate.minusDays(1) -> "Yesterday, $timeText"
            else -> formatWithPattern(timestampMillis, PATTERN_DATE_TIME, zoneId, locale)
        }
    }

    // ==================== PRIVATE HELPERS ====================

    private fun normalizeLabelKey(raw: String?): String? {
        val cleaned = raw?.trim()?.replace(WHITESPACE_REGEX, " ")?.lowercase(Locale.US)
        return cleaned?.takeIf { it.isNotEmpty() }
    }

    private fun isValidPositiveEpoch(timestampMillis: Long): Boolean = timestampMillis > 0L

    private fun safeAddMillis(baseMillis: Long, deltaMillis: Long): Long? {
        return try {
            Math.addExact(baseMillis, deltaMillis)
        } catch (_: ArithmeticException) {
            null
        }
    }

    private fun formatWithPattern(
        timestampMillis: Long?,
        pattern: String,
        zoneId: ZoneId,
        locale: Locale
    ): String {
        if (timestampMillis == null || !isValidPositiveEpoch(timestampMillis)) return ""
        val formatter = DateTimeFormatter.ofPattern(pattern, locale)
        return Instant.ofEpochMilli(timestampMillis).atZone(zoneId).format(formatter)
    }
}
