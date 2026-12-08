package com.borrowbuddy.app.util

import com.borrowbuddy.app.R
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale

object ActivityHelper {

    private const val DATE_UNAVAILABLE_LABEL = "Date unavailable"

    private val HANDOVER_ACTIVITY_STATUSES = setOf(
        ExchangeStatus.BORROWED,
        ExchangeStatus.OVERDUE,
        ExchangeStatus.RETURN_PENDING,
        ExchangeStatus.RETURNED,
        ExchangeStatus.COMPLETED
    )

    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("h:mm a", Locale.US)
    }

    private val dateFormat = ThreadLocal.withInitial {
        SimpleDateFormat("dd MMM yyyy", Locale.US)
    }

    private fun isPlaceholderJustNow(raw: String?): Boolean {
        return raw?.trim().equals("Just now", ignoreCase = true)
    }

    private fun resolveNumericActivityTimestampMillis(exchange: ExchangeItem): Long? {
        val milestone = when (exchange.status) {
            ExchangeStatus.AWAITING_RESPONSE -> exchange.createdAtMillis
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING -> exchange.acceptedAtMillis
            ExchangeStatus.BORROWED,
            ExchangeStatus.OVERDUE -> exchange.handoverAtMillis
            ExchangeStatus.RETURN_PENDING -> exchange.returnInitiatedAtMillis
            ExchangeStatus.COMPLETED,
            ExchangeStatus.RETURNED -> exchange.completedAtMillis
            ExchangeStatus.CANCELLED -> exchange.cancelledAtMillis
            ExchangeStatus.DECLINED -> exchange.declinedAtMillis
        }
        return milestone?.takeIf { it > 0L }
            ?: exchange.updatedAtMillis?.takeIf { it > 0L }
            ?: exchange.createdAtMillis?.takeIf { it > 0L }
    }

    private fun resolveLegacyDateString(exchange: ExchangeItem): String {
        if (exchange.status in HANDOVER_ACTIVITY_STATUSES &&
            exchange.handoverDate.isNotBlank() &&
            !isPlaceholderJustNow(exchange.handoverDate)
        ) {
            return exchange.handoverDate
        }
        if (exchange.requestDate.isNotBlank() && !isPlaceholderJustNow(exchange.requestDate)) {
            return exchange.requestDate
        }
        return ""
    }

    /**
     * Resolves the chronological epoch-millisecond timestamp for [exchange] in My Activities.
     * Prefers status-specific lifecycle timestamps, then numeric `updatedAtMillis` / `createdAtMillis`,
     * falling back to legacy date strings only when numeric timestamps are unavailable.
     * Never treats `"Just now"` as a real timestamp.
     */
    fun getActivityTimestampMillis(exchange: ExchangeItem): Long {
        resolveNumericActivityTimestampMillis(exchange)?.let { return it }
        val legacyDate = resolveLegacyDateString(exchange)
        return if (legacyDate.isNotEmpty()) parseActivityTimestamp(legacyDate) else 0L
    }

    fun getActivityDescription(exchange: ExchangeItem): String {
        return when (exchange.type) {
            ExchangeType.BORROW -> when (exchange.status) {
                ExchangeStatus.COMPLETED,
                ExchangeStatus.RETURNED -> "You returned this item."
                ExchangeStatus.BORROWED -> "You borrowed this item."
                ExchangeStatus.HANDOVER_PENDING,
                ExchangeStatus.ACCEPTED -> "Borrowing request accepted."
                ExchangeStatus.AWAITING_RESPONSE -> "You requested to borrow this item."
                ExchangeStatus.RETURN_PENDING -> "Return in progress."
                ExchangeStatus.DECLINED -> "Borrow request declined."
                ExchangeStatus.CANCELLED -> "Borrow request cancelled."
                ExchangeStatus.OVERDUE -> "Return overdue."
            }
            ExchangeType.LEND -> when (exchange.status) {
                ExchangeStatus.COMPLETED -> "You lent this item."
                ExchangeStatus.AWAITING_RESPONSE -> "You received a borrowing request."
                ExchangeStatus.BORROWED,
                ExchangeStatus.HANDOVER_PENDING,
                ExchangeStatus.ACCEPTED -> "You lent this item."
                ExchangeStatus.RETURN_PENDING,
                ExchangeStatus.RETURNED -> "Borrower returned this item."
                ExchangeStatus.CANCELLED -> "Lending request cancelled."
                ExchangeStatus.DECLINED -> "Lending request declined."
                ExchangeStatus.OVERDUE -> "Item return overdue."
            }
        }
    }

    @JvmOverloads
    fun getActivityDate(
        exchange: ExchangeItem,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): String {
        val numericTs = resolveNumericActivityTimestampMillis(exchange)
        if (numericTs != null) {
            val formatted = TimeManagementHelper.formatContextualDateTime(
                timestampMillis = numericTs,
                nowMillis = nowMillis,
                zoneId = zoneId,
                locale = locale
            )
            if (formatted.isNotEmpty()) {
                return formatted
            }
        }
        return resolveLegacyDateString(exchange).ifBlank { DATE_UNAVAILABLE_LABEL }
    }

    fun parseActivityTimestamp(dateStr: String): Long {
        val trimmed = dateStr.trim()
        if (trimmed.isEmpty() || isPlaceholderJustNow(trimmed)) return 0L
        val now = Calendar.getInstance()

        // 1. "Today..."
        if (trimmed.startsWith("Today", ignoreCase = true)) {
            val timePart = trimmed.substringAfter("Today").replace(",", "").trim()
            val cal = Calendar.getInstance()
            try {
                val time = timeFormat.get()?.parse(timePart)
                if (time != null) {
                    val tCal = Calendar.getInstance().apply { this.time = time }
                    cal.set(Calendar.HOUR_OF_DAY, tCal.get(Calendar.HOUR_OF_DAY))
                    cal.set(Calendar.MINUTE, tCal.get(Calendar.MINUTE))
                    cal.set(Calendar.SECOND, 0)
                    cal.set(Calendar.MILLISECOND, 0)
                    return cal.timeInMillis
                }
            } catch (_: Exception) {}
            return now.timeInMillis
        }

        // 2. "Yesterday..."
        if (trimmed.startsWith("Yesterday", ignoreCase = true)) {
            val timePart = trimmed.substringAfter("Yesterday").replace(",", "").trim()
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
            try {
                val time = timeFormat.get()?.parse(timePart)
                if (time != null) {
                    val tCal = Calendar.getInstance().apply { this.time = time }
                    cal.set(Calendar.HOUR_OF_DAY, tCal.get(Calendar.HOUR_OF_DAY))
                    cal.set(Calendar.MINUTE, tCal.get(Calendar.MINUTE))
                    cal.set(Calendar.SECOND, 0)
                    cal.set(Calendar.MILLISECOND, 0)
                    return cal.timeInMillis
                }
            } catch (_: Exception) {}
            return cal.timeInMillis
        }

        // 3. "X days ago"
        if (trimmed.contains("days ago", ignoreCase = true)) {
            val days = trimmed.split(" ").firstOrNull()?.toIntOrNull() ?: 2
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -days) }
            return cal.timeInMillis
        }

        // 4. "dd MMM yyyy" (e.g. "18 Nov 2026")
        try {
            val d = dateFormat.get()?.parse(trimmed)
            if (d != null) return d.time
        } catch (_: Exception) {}

        return 0L
    }

    fun getCategoryIcon(category: String): Int {
        return when (category.uppercase()) {
            "TECH" -> R.drawable.ic_cat_tech
            "BOOKS" -> R.drawable.ic_cat_books
            "LAB" -> R.drawable.ic_cat_lab
            "EVENT" -> R.drawable.ic_cat_event
            "STATIONERY" -> R.drawable.ic_cat_stationery
            "SPORTS" -> R.drawable.ic_cat_sports
            "BUSINESS" -> R.drawable.ic_cat_business
            "CAMPUS" -> R.drawable.ic_cat_campus
            else -> R.drawable.ic_cat_tech
        }
    }
}
