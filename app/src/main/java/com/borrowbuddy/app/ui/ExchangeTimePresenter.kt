package com.borrowbuddy.app.ui

import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.util.TimeManagementHelper
import java.time.ZoneId
import java.util.Locale

/**
 * Presentation snapshot of an [ExchangeItem]'s timing, due deadline, overdue state, and permitted actions.
 */
data class ExchangeTimeDisplayInfo(
    val effectiveStatus: ExchangeStatus,
    val dueAtMillis: Long?,
    val formattedDueDateTime: String?,
    val countdownLabel: String?,
    val cardScheduleSummary: String?,
    val detailReturnValue: String,
    val detailStatusDescription: String?,
    val passDueDisplayText: String,
    val passAgreedDurationText: String?,
    val isOverdue: Boolean,
    val canBorrowInitiateReturn: Boolean
)

/**
 * Pure Kotlin presentation mapper coordinating [ExchangeRepository] time/status resolution with
 * [TimeManagementHelper] formatting so exchange cards, detail sheets, and pass sheets stay consistent.
 */
object ExchangeTimePresenter {

    private const val UNAVAILABLE_RETURN_FALLBACK = "Return time unavailable"
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val LEGACY_PLACEHOLDER_RETURN_TEXTS = setOf(
        "today, 5:00 pm",
        "today, 5 pm",
        "today 5:00 pm",
        "today 5 pm"
    )

    private fun isUntrustedLegacyReturnText(raw: String, requestedDurationMillis: Long?): Boolean {
        if (raw.isBlank()) return true
        val hasValidDuration = requestedDurationMillis != null && requestedDurationMillis > 0L
        if (hasValidDuration) return false
        val normalized = raw.trim().replace(WHITESPACE_REGEX, " ").lowercase(Locale.US)
        return normalized in LEGACY_PLACEHOLDER_RETURN_TEXTS
    }

    @JvmOverloads
    fun buildDisplayInfo(
        exchange: ExchangeItem,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): ExchangeTimeDisplayInfo {
        val effectiveStatus = ExchangeRepository.resolveEffectiveStatus(exchange, nowMillis)
        val dueAtMillis = ExchangeRepository.calculateEffectiveDueAtMillis(exchange)
        val formattedDueDateTime = dueAtMillis?.let { due ->
            TimeManagementHelper.formatDateTime(due, zoneId, locale).ifBlank { null }
        }

        val isBorrowedOrOverdue = effectiveStatus == ExchangeStatus.BORROWED ||
            effectiveStatus == ExchangeStatus.OVERDUE
        val countdownLabel = if (isBorrowedOrOverdue && dueAtMillis != null) {
            TimeManagementHelper.formatRemainingTime(dueAtMillis, nowMillis, showOverdueDuration = true)
        } else {
            null
        }

        val rawAgreedText = exchange.expectedReturnDate.trim()
        val agreedText = if (isUntrustedLegacyReturnText(rawAgreedText, exchange.requestedDurationMillis)) {
            ""
        } else {
            rawAgreedText
        }

        val cardScheduleSummary = when {
            isBorrowedOrOverdue && formattedDueDateTime != null -> "Due $formattedDueDateTime"
            agreedText.isNotEmpty() -> if (isBorrowedOrOverdue) "Due: $agreedText" else "Return: $agreedText"
            else -> UNAVAILABLE_RETURN_FALLBACK
        }

        val detailReturnValue = when {
            formattedDueDateTime != null && agreedText.isNotEmpty() && !agreedText.equals(formattedDueDateTime, ignoreCase = true) ->
                "$formattedDueDateTime ($agreedText)"
            formattedDueDateTime != null -> formattedDueDateTime
            agreedText.isNotEmpty() -> agreedText
            else -> UNAVAILABLE_RETURN_FALLBACK
        }

        val detailStatusDescription = when (effectiveStatus) {
            ExchangeStatus.BORROWED -> {
                val baseDue = formattedDueDateTime ?: agreedText.ifBlank { null }
                if (countdownLabel != null && baseDue != null) {
                    "Item is actively borrowed. Due $baseDue ($countdownLabel)."
                } else if (baseDue != null) {
                    "Item is actively borrowed. Expected return: $baseDue."
                } else {
                    "Item is actively borrowed. $UNAVAILABLE_RETURN_FALLBACK."
                }
            }
            ExchangeStatus.OVERDUE -> {
                when {
                    countdownLabel != null && formattedDueDateTime != null ->
                        "Return is $countdownLabel (was due $formattedDueDateTime). Please initiate return as soon as possible."
                    countdownLabel != null ->
                        "Return is $countdownLabel. Please initiate return as soon as possible."
                    else ->
                        "This item has passed the agreed return time."
                }
            }
            else -> null
        }

        val passDueDisplayText = when {
            formattedDueDateTime != null -> "Due: $formattedDueDateTime"
            agreedText.isNotEmpty() -> "Due: $agreedText"
            else -> UNAVAILABLE_RETURN_FALLBACK
        }

        val passAgreedDurationText = when {
            formattedDueDateTime != null && agreedText.isNotEmpty() -> "Agreed duration: $agreedText"
            formattedDueDateTime != null && exchange.duration.isNotBlank() -> "Agreed duration: ${exchange.duration}"
            else -> null
        }

        val canBorrowInitiateReturn = exchange.type == ExchangeType.BORROW &&
            canInitiateReturn(effectiveStatus)

        return ExchangeTimeDisplayInfo(
            effectiveStatus = effectiveStatus,
            dueAtMillis = dueAtMillis,
            formattedDueDateTime = formattedDueDateTime,
            countdownLabel = countdownLabel,
            cardScheduleSummary = cardScheduleSummary,
            detailReturnValue = detailReturnValue,
            detailStatusDescription = detailStatusDescription,
            passDueDisplayText = passDueDisplayText,
            passAgreedDurationText = passAgreedDurationText,
            isOverdue = effectiveStatus == ExchangeStatus.OVERDUE,
            canBorrowInitiateReturn = canBorrowInitiateReturn
        )
    }

    /**
     * Returns `true` when [status] permits the borrower's `Initiate Return` action (`BORROWED` or `OVERDUE`).
     */
    fun canInitiateReturn(status: ExchangeStatus): Boolean {
        return status == ExchangeStatus.BORROWED || status == ExchangeStatus.OVERDUE
    }

    /**
     * Resolves the borrow-tab primary action button label shown on exchange cards.
     */
    fun borrowCardPrimaryActionLabel(status: ExchangeStatus): String {
        return when (status) {
            ExchangeStatus.AWAITING_RESPONSE,
            ExchangeStatus.RETURN_PENDING,
            ExchangeStatus.COMPLETED,
            ExchangeStatus.RETURNED,
            ExchangeStatus.DECLINED,
            ExchangeStatus.CANCELLED -> "View Details"
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING -> "Show QR Pass"
            ExchangeStatus.BORROWED,
            ExchangeStatus.OVERDUE -> "Initiate Return"
        }
    }

    /**
     * Resolves the borrow-tab primary action button label shown on the exchange detail sheet.
     */
    fun borrowDetailPrimaryActionLabel(status: ExchangeStatus): String {
        return when (status) {
            ExchangeStatus.AWAITING_RESPONSE -> "Cancel Request"
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING -> "Show Handover QR Pass"
            ExchangeStatus.BORROWED,
            ExchangeStatus.OVERDUE -> "Initiate Return"
            ExchangeStatus.RETURN_PENDING -> "Return Awaiting Confirmation"
            ExchangeStatus.COMPLETED,
            ExchangeStatus.RETURNED,
            ExchangeStatus.DECLINED,
            ExchangeStatus.CANCELLED -> "Close"
        }
    }
}
