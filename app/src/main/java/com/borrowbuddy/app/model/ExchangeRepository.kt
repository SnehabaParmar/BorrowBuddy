package com.borrowbuddy.app.model

import android.util.Log
import com.borrowbuddy.app.R
import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.ui.HandoverVerificationResult
import com.borrowbuddy.app.util.ListingAvailabilityStatus
import com.borrowbuddy.app.util.TimeManagementHelper
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList

object ExchangeRepository {

    private const val TAG = "ExchangeRepository"
    const val COLLECTION_EXCHANGES = "exchanges"
    const val SUBCOLLECTION_SECRETS = "secrets"
    const val DOC_HANDOVER_SECRET = "handover"

    private val repoLock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    // Unseen Activity State Tracking
    private val unseenCategories = mutableSetOf(
        "LEND_INCOMING",   // New incoming request waiting for review
        "BORROW_ACTIVE"    // New exchange update (handover pending)
    )

    private val firestore: FirebaseFirestore?
        get() = try {
            FirebaseFirestore.getInstance()
        } catch (_: Exception) {
            null
        }

    private val auth: FirebaseAuth?
        get() = try {
            FirebaseAuth.getInstance()
        } catch (_: Exception) {
            null
        }

    private val isFirebaseAvailable: Boolean
        get() = firestore != null && auth != null

    private var borrowListenerRegistration: ListenerRegistration? = null
    private var lendListenerRegistration: ListenerRegistration? = null
    private var listeningUid: String? = null
    private var hasRemoteSessionStarted: Boolean = false

    private val remoteBorrowMap = LinkedHashMap<String, Pair<Long, ExchangeItem>>()
    private val remoteLendMap = LinkedHashMap<String, Pair<Long, ExchangeItem>>()
    private val hydratedBorrowPins = mutableMapOf<String, String>()
    private val inFlightBorrowPinHydrations = mutableSetOf<String>()
    private val knownIncomingLendIds = mutableSetOf<String>()
    private val pendingSubmissionKeys = mutableSetOf<String>()
    private val pendingTransitionIds = mutableSetOf<String>()

    private val NON_SECRET_HYDRATION_TERMINAL_STATUSES = setOf(
        ExchangeStatus.COMPLETED,
        ExchangeStatus.CANCELLED,
        ExchangeStatus.DECLINED
    )

    enum class TransitionAction {
        ACCEPT,
        DECLINE,
        CANCEL,
        CONFIRM_HANDOVER,
        INITIATE_RETURN,
        CONFIRM_RETURN
    }

    internal data class TransitionSpec(
        val allowedFrom: Set<ExchangeStatus>,
        val targetStatus: ExchangeStatus,
        val targetStepIndex: Int,
        val requiredRole: ExchangeType?
    )

    private val TRANSITION_SPECS = mapOf(
        TransitionAction.ACCEPT to TransitionSpec(
            allowedFrom = setOf(ExchangeStatus.AWAITING_RESPONSE),
            targetStatus = ExchangeStatus.HANDOVER_PENDING,
            targetStepIndex = 3,
            requiredRole = ExchangeType.LEND
        ),
        TransitionAction.DECLINE to TransitionSpec(
            allowedFrom = setOf(ExchangeStatus.AWAITING_RESPONSE),
            targetStatus = ExchangeStatus.DECLINED,
            targetStepIndex = 1,
            requiredRole = ExchangeType.LEND
        ),
        TransitionAction.CANCEL to TransitionSpec(
            allowedFrom = setOf(
                ExchangeStatus.AWAITING_RESPONSE,
                ExchangeStatus.ACCEPTED,
                ExchangeStatus.HANDOVER_PENDING
            ),
            targetStatus = ExchangeStatus.CANCELLED,
            targetStepIndex = 1,
            requiredRole = ExchangeType.BORROW
        ),
        TransitionAction.CONFIRM_HANDOVER to TransitionSpec(
            allowedFrom = setOf(ExchangeStatus.ACCEPTED, ExchangeStatus.HANDOVER_PENDING),
            targetStatus = ExchangeStatus.BORROWED,
            targetStepIndex = 4,
            requiredRole = ExchangeType.LEND
        ),
        TransitionAction.INITIATE_RETURN to TransitionSpec(
            allowedFrom = setOf(ExchangeStatus.BORROWED, ExchangeStatus.OVERDUE),
            targetStatus = ExchangeStatus.RETURN_PENDING,
            targetStepIndex = 5,
            requiredRole = ExchangeType.BORROW
        ),
        TransitionAction.CONFIRM_RETURN to TransitionSpec(
            allowedFrom = setOf(ExchangeStatus.RETURN_PENDING),
            targetStatus = ExchangeStatus.COMPLETED,
            targetStepIndex = 7,
            requiredRole = ExchangeType.LEND
        )
    )

    fun hasUnseenActivity(tab: ExchangeType): Boolean {
        return when (tab) {
            ExchangeType.BORROW -> unseenCategories.any { it.startsWith("BORROW_") }
            ExchangeType.LEND -> unseenCategories.any { it.startsWith("LEND_") }
        }
    }

    fun isCategoryUnseen(categoryKey: String): Boolean {
        return unseenCategories.contains(categoryKey)
    }

    fun markCategorySeen(categoryKey: String) {
        if (unseenCategories.remove(categoryKey)) {
            notifyChanges()
        }
    }

    fun addUnseenActivity(categoryKey: String) {
        if (unseenCategories.add(categoryKey)) {
            notifyChanges()
        }
    }

    /**
     * Clear user-specific exchanges, stop active Firestore listeners, and reset state safely.
     * In JVM tests where Firebase is uninitialized, restores initial demo seed data.
     */
    fun clearSession() {
        synchronized(repoLock) {
            stopListeningLocked()
            pendingSubmissionKeys.clear()
            pendingTransitionIds.clear()
            knownIncomingLendIds.clear()
            exchangeList.clear()
            unseenCategories.clear()

            if (!isFirebaseAvailable) {
                hasRemoteSessionStarted = false
                exchangeList.addAll(createInitialSeedExchanges())
                unseenCategories.add("LEND_INCOMING")
                unseenCategories.add("BORROW_ACTIVE")
            } else {
                hasRemoteSessionStarted = false
            }
        }
        notifyChanges()
    }

    private fun currentAuthUidOrNull(): String? {
        return try {
            auth?.currentUser?.uid
        } catch (_: Exception) {
            null
        }
    }

    internal fun isMatchingActiveSession(
        expectedUid: String,
        currentAuthUid: String?,
        currentListeningUid: String?
    ): Boolean {
        val cleanExpected = expectedUid.trim()
        val cleanAuth = currentAuthUid?.trim()?.takeIf { it.isNotEmpty() }
        val cleanListening = currentListeningUid?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanExpected.isEmpty()) return false
        if (cleanAuth != null && cleanAuth != cleanExpected) return false
        if (cleanListening != null && cleanListening != cleanExpected) return false
        return cleanAuth == cleanExpected || cleanListening == cleanExpected
    }

    internal fun configureSessionForUnitTest(
        uid: String?,
        exchanges: List<ExchangeItem> = emptyList()
    ) {
        synchronized(repoLock) {
            stopListeningLocked()
            pendingSubmissionKeys.clear()
            pendingTransitionIds.clear()
            knownIncomingLendIds.clear()
            unseenCategories.clear()
            listeningUid = uid?.trim()?.takeIf { it.isNotEmpty() }
            exchangeList.clear()
            exchangeList.addAll(exchanges)
            exchanges.filter { it.type == ExchangeType.BORROW && it.borrowerUid == listeningUid }
                .forEach { item ->
                    remoteBorrowMap[item.id] = (item.createdAtMillis ?: 0L) to item
                }
        }
    }

    private fun stopListeningLocked() {
        borrowListenerRegistration?.remove()
        borrowListenerRegistration = null
        lendListenerRegistration?.remove()
        lendListenerRegistration = null
        listeningUid = null
        remoteBorrowMap.clear()
        remoteLendMap.clear()
        hydratedBorrowPins.clear()
        inFlightBorrowPinHydrations.clear()
    }

    /**
     * Starts real-time Firestore snapshot listeners for the signed-in student's outgoing
     * borrow requests (`borrowerUid == uid`) and incoming lend requests (`ownerUid == uid`).
     */
    fun startListening() {
        val fs = firestore ?: return
        val currentUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
        if (currentUid.isNullOrBlank()) {
            synchronized(repoLock) {
                stopListeningLocked()
            }
            return
        }

        val shouldAttach = synchronized(repoLock) {
            if (listeningUid == currentUid && borrowListenerRegistration != null && lendListenerRegistration != null) {
                false
            } else {
                stopListeningLocked()
                listeningUid = currentUid
                hasRemoteSessionStarted = true
                exchangeList.clear()
                unseenCategories.clear()
                knownIncomingLendIds.clear()
                true
            }
        }

        if (!shouldAttach) return
        notifyChanges()

        synchronized(repoLock) {
            if (listeningUid != currentUid) return
            borrowListenerRegistration = fs.collection(COLLECTION_EXCHANGES)
                .whereEqualTo("borrowerUid", currentUid)
                .addSnapshotListener { snapshot, error ->
                    if (error != null || snapshot == null) return@addSnapshotListener
                    val parsed = parseExchangeSnapshotEntries(snapshot.documents, currentUid)
                    val changed: Boolean
                    val exchangesNeedingPin = mutableListOf<String>()
                    synchronized(repoLock) {
                        if (listeningUid != currentUid) return@addSnapshotListener
                        remoteBorrowMap.clear()
                        remoteBorrowMap.putAll(parsed)
                        for ((_, item) in parsed.values) {
                            val cleanPin = item.pin.trim()
                            if (cleanPin.isNotEmpty() && HANDOVER_PIN_REGEX.matches(cleanPin)) {
                                hydratedBorrowPins[item.id] = cleanPin
                            } else if (item.type == ExchangeType.BORROW &&
                                item.borrowerUid == currentUid &&
                                item.status !in NON_SECRET_HYDRATION_TERMINAL_STATUSES &&
                                !hydratedBorrowPins.containsKey(item.id) &&
                                inFlightBorrowPinHydrations.add(item.id)
                            ) {
                                exchangesNeedingPin.add(item.id)
                            }
                        }
                        changed = rebuildExchangeListLocked(currentUid)
                    }
                    if (changed) notifyChanges()
                    exchangesNeedingPin.forEach { exchangeId ->
                        hydrateBorrowPinFromSecret(fs, currentUid, exchangeId)
                    }
                }

            lendListenerRegistration = fs.collection(COLLECTION_EXCHANGES)
                .whereEqualTo("ownerUid", currentUid)
                .addSnapshotListener { snapshot, error ->
                    if (error != null || snapshot == null) return@addSnapshotListener
                    val parsed = parseExchangeSnapshotEntries(snapshot.documents, currentUid)
                    val changed: Boolean
                    synchronized(repoLock) {
                        if (listeningUid != currentUid) return@addSnapshotListener
                        var hasNewIncoming = false
                        parsed.values.forEach { (_, item) ->
                            if (item.status == ExchangeStatus.AWAITING_RESPONSE && knownIncomingLendIds.add(item.id)) {
                                hasNewIncoming = true
                            }
                        }
                        if (hasNewIncoming) {
                            unseenCategories.add("LEND_INCOMING")
                        }
                        remoteLendMap.clear()
                        remoteLendMap.putAll(parsed)
                        changed = rebuildExchangeListLocked(currentUid) || hasNewIncoming
                    }
                    if (changed) notifyChanges()
                }
        }
    }

    /**
     * Resolves the sort key (`createdAt` descending) for listener snapshots, ensuring pending
     * server timestamp writes do not collapse to `0L` and sink to the bottom of the list.
     */
    internal fun resolveSnapshotSortTimestampMillis(
        exchange: ExchangeItem,
        hasPendingWrites: Boolean = false,
        previousSortTimestampMillis: Long? = null,
        fallbackNowMillis: Long = System.currentTimeMillis()
    ): Long {
        exchange.createdAtMillis?.takeIf { it > 0L }?.let { return it }
        if (hasPendingWrites) {
            return previousSortTimestampMillis?.takeIf { it > 0L }
                ?: exchange.updatedAtMillis?.takeIf { it > 0L }
                ?: fallbackNowMillis.takeIf { it > 0L }
                ?: 0L
        }
        return previousSortTimestampMillis?.takeIf { it > 0L } ?: 0L
    }

    private fun parseExchangeSnapshotEntries(
        documents: List<DocumentSnapshot>,
        currentUid: String
    ): LinkedHashMap<String, Pair<Long, ExchangeItem>> {
        val parsed = linkedMapOf<String, Pair<Long, ExchangeItem>>()
        for (doc in documents) {
            val exchange = docToExchangeItem(doc, currentUid) ?: continue
            val hasPendingWrites = try {
                doc.metadata.hasPendingWrites()
            } catch (_: Exception) {
                false
            }
            val sortTimestamp = resolveSnapshotSortTimestampMillis(
                exchange = exchange,
                hasPendingWrites = hasPendingWrites
            )
            parsed[exchange.id] = sortTimestamp to exchange
        }
        return parsed
    }

    private fun rebuildExchangeListLocked(currentUid: String): Boolean {
        val combined = mutableListOf<Pair<Long, ExchangeItem>>()
        combined.addAll(remoteBorrowMap.values)
        combined.addAll(remoteLendMap.values)

        val sortedNormalized = combined
            .sortedByDescending { it.first }
            .map { (_, item) ->
                val resolvedType = resolveExchangeType(item.ownerUid, item.borrowerUid, currentUid) ?: item.type
                val hydratedPin = if (resolvedType == ExchangeType.BORROW &&
                    item.borrowerUid == currentUid &&
                    item.pin.isBlank()
                ) {
                    hydratedBorrowPins[item.id].orEmpty()
                } else {
                    ""
                }
                if (resolvedType == item.type && hydratedPin.isEmpty()) {
                    item
                } else {
                    item.copy(
                        type = resolvedType,
                        pin = if (hydratedPin.isNotEmpty()) hydratedPin else item.pin
                    )
                }
            }
            .distinctBy { it.id }

        if (sortedNormalized == exchangeList) return false
        exchangeList.clear()
        exchangeList.addAll(sortedNormalized)
        return true
    }

    internal fun applyHydratedBorrowPinOutcome(
        expectedUid: String,
        currentAuthUid: String?,
        exchangeId: String,
        resolvedPin: String?,
        errorMessage: String? = null,
        onComplete: ((String?, String?) -> Unit)? = null
    ): Boolean {
        var changed = false
        val cleanPin = resolvedPin?.trim().orEmpty()
        val hasValidPin = HANDOVER_PIN_REGEX.matches(cleanPin)
        val sameSession = synchronized(repoLock) {
            inFlightBorrowPinHydrations.remove(exchangeId)
            if (!isMatchingActiveSession(expectedUid, currentAuthUid, listeningUid)) {
                return@synchronized false
            }
            if (hasValidPin) {
                hydratedBorrowPins[exchangeId] = cleanPin
                if (listeningUid == expectedUid) {
                    changed = rebuildExchangeListLocked(expectedUid)
                } else {
                    val idx = exchangeList.indexOfFirst {
                        it.id == exchangeId && it.borrowerUid == expectedUid && it.type == ExchangeType.BORROW
                    }
                    if (idx != -1 && exchangeList[idx].pin != cleanPin) {
                        exchangeList[idx] = exchangeList[idx].copy(pin = cleanPin)
                        changed = true
                    }
                }
            }
            true
        }
        if (!sameSession) {
            return false
        }
        if (hasValidPin) {
            if (changed) notifyChanges()
            onComplete?.invoke(cleanPin, null)
        } else {
            onComplete?.invoke(null, errorMessage ?: "Handover PIN is unavailable for this exchange.")
        }
        return true
    }

    private fun hydrateBorrowPinFromSecret(
        fs: FirebaseFirestore,
        expectedUid: String,
        exchangeId: String,
        onComplete: ((String?, String?) -> Unit)? = null
    ) {
        fs.collection(COLLECTION_EXCHANGES)
            .document(exchangeId)
            .collection(SUBCOLLECTION_SECRETS)
            .document(DOC_HANDOVER_SECRET)
            .get()
            .addOnSuccessListener { secretSnap ->
                val secretUid = secretSnap.getString("borrowerUid")?.trim().orEmpty()
                val secretPin = secretSnap.getString("pin")?.trim().orEmpty()
                if (secretSnap.exists() &&
                    secretUid == expectedUid &&
                    HANDOVER_PIN_REGEX.matches(secretPin)
                ) {
                    applyHydratedBorrowPinOutcome(
                        expectedUid = expectedUid,
                        currentAuthUid = currentAuthUidOrNull(),
                        exchangeId = exchangeId,
                        resolvedPin = secretPin,
                        onComplete = onComplete
                    )
                    return@addOnSuccessListener
                }

                val authUidBeforeLegacy = currentAuthUidOrNull()
                val stillSameSession = synchronized(repoLock) {
                    val matches = isMatchingActiveSession(expectedUid, authUidBeforeLegacy, listeningUid)
                    if (!matches) {
                        inFlightBorrowPinHydrations.remove(exchangeId)
                    }
                    matches
                }
                if (!stillSameSession) {
                    return@addOnSuccessListener
                }

                // Legacy fallback: pre-CRIT-2 exchanges stored PIN on the parent document
                fs.collection(COLLECTION_EXCHANGES)
                    .document(exchangeId)
                    .get()
                    .addOnSuccessListener { parentSnap ->
                        val parentBorrowerUid = parentSnap.getString("borrowerUid")?.trim().orEmpty()
                        val legacyPin = parentSnap.getString("pin")?.trim().orEmpty()
                        val validLegacyPin = if (parentSnap.exists() &&
                            parentBorrowerUid == expectedUid &&
                            HANDOVER_PIN_REGEX.matches(legacyPin)
                        ) {
                            legacyPin
                        } else {
                            null
                        }
                        applyHydratedBorrowPinOutcome(
                            expectedUid = expectedUid,
                            currentAuthUid = currentAuthUidOrNull(),
                            exchangeId = exchangeId,
                            resolvedPin = validLegacyPin,
                            errorMessage = "Handover PIN is unavailable for this exchange.",
                            onComplete = onComplete
                        )
                    }
                    .addOnFailureListener {
                        applyHydratedBorrowPinOutcome(
                            expectedUid = expectedUid,
                            currentAuthUid = currentAuthUidOrNull(),
                            exchangeId = exchangeId,
                            resolvedPin = null,
                            errorMessage = "Unable to load handover pass right now. Please check your connection and try again.",
                            onComplete = onComplete
                        )
                    }
            }
            .addOnFailureListener {
                applyHydratedBorrowPinOutcome(
                    expectedUid = expectedUid,
                    currentAuthUid = currentAuthUidOrNull(),
                    exchangeId = exchangeId,
                    resolvedPin = null,
                    errorMessage = "Unable to load handover pass right now. Please check your connection and try again.",
                    onComplete = onComplete
                )
            }
    }

    /**
     * Returns an already-cached handover PIN for [exchangeId] only when the signed-in user is
     * viewing their own borrow exchange, or `null` if not yet hydrated or if the user is owner.
     */
    fun getCachedBorrowPin(exchangeId: String): String? {
        val cleanId = exchangeId.trim()
        if (cleanId.isBlank()) return null
        val signedInUid = currentAuthUidOrNull()
        return synchronized(repoLock) {
            val item = exchangeList.find { it.id == cleanId }
            if (item != null) {
                if (item.type != ExchangeType.BORROW) return@synchronized null
                if (signedInUid != null && item.borrowerUid != signedInUid) return@synchronized null
                val itemPin = item.pin.trim()
                if (HANDOVER_PIN_REGEX.matches(itemPin)) return@synchronized itemPin
            }
            if (signedInUid == null && listeningUid == null) return@synchronized null
            hydratedBorrowPins[cleanId]?.takeIf { HANDOVER_PIN_REGEX.matches(it) }
        }
    }

    /**
     * Fetches or returns the cached borrower-only handover PIN for [exchangeId].
     * Never exposes the secret subdocument to item owners.
     */
    fun fetchHandoverPinForBorrower(
        exchangeId: String,
        onComplete: (String?, String?) -> Unit
    ) {
        val cleanId = exchangeId.trim()
        if (cleanId.isBlank()) {
            onComplete(null, "Exchange ID is missing")
            return
        }

        val fs = firestore
        val signedInUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
        val cachedLookup = synchronized(repoLock) {
            val currentItem = exchangeList.find { it.id == cleanId }
            if (currentItem != null) {
                if (signedInUid != null && currentItem.borrowerUid != signedInUid) {
                    return@synchronized Pair<String?, String?>(null, "Only the borrower can view the handover PIN")
                }
                if (currentItem.type == ExchangeType.LEND) {
                    return@synchronized Pair<String?, String?>(null, "Only the borrower can view the handover PIN")
                }
                val itemPin = currentItem.pin.trim()
                if (HANDOVER_PIN_REGEX.matches(itemPin)) {
                    return@synchronized Pair(itemPin, null)
                }
            }
            val cachedSecretPin = hydratedBorrowPins[cleanId]?.trim().orEmpty()
            if (HANDOVER_PIN_REGEX.matches(cachedSecretPin)) {
                return@synchronized Pair(cachedSecretPin, null)
            }
            null
        }
        if (cachedLookup != null) {
            onComplete(cachedLookup.first, cachedLookup.second)
            return
        }

        if (fs == null || signedInUid.isNullOrBlank()) {
            onComplete(null, "Handover PIN is unavailable")
            return
        }

        synchronized(repoLock) {
            inFlightBorrowPinHydrations.add(cleanId)
        }
        hydrateBorrowPinFromSecret(fs, signedInUid, cleanId, onComplete)
    }

    private fun createInitialSeedExchanges(): List<ExchangeItem> = listOf(
        // ==================== BORROW ITEMS ====================
        // 1. Pending Request
        ExchangeItem(
            id = "ex_b_pending_1",
            itemId = "c1",
            exchangeCode = "#EX-9201",
            type = ExchangeType.BORROW,
            title = "Casio fx-991ES Plus Scientific Calculator",
            category = "TECH",
            drawableRes = R.drawable.item_calculator,
            ownerName = "Rahul Dave",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_rahul",
            borrowerName = "Harsh Mistry",
            borrowerDept = "IMSc.IT Sem 4",
            borrowerUid = "mock_user_harsh",
            pickupSpot = "Main Library • 2m",
            duration = "1 Day",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "Today, 10:30 AM",
            expectedReturnDate = "Tomorrow, 10:30 AM",
            borrowerNote = "Need for Engineering Math examination today",
            status = ExchangeStatus.AWAITING_RESPONSE,
            currentStepIndex = 1,
            pin = "3821"
        ),

        // 2. Active Borrowing: Handover Pending
        ExchangeItem(
            id = "ex_b_active_1",
            itemId = "c3",
            exchangeCode = "#EX-8419",
            type = ExchangeType.BORROW,
            title = "DBMS & OS Reference Notes",
            category = "BOOKS",
            drawableRes = R.drawable.item_notes,
            ownerName = "Karan Patel",
            ownerDept = "IMSc.IT Sem 6",
            ownerUid = "mock_karan",
            borrowerName = "Harsh Mistry",
            borrowerDept = "IMSc.IT Sem 4",
            borrowerUid = "mock_user_harsh",
            pickupSpot = "IT Block Entrance • 2m",
            duration = "2 Days",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "Yesterday, 4:15 PM",
            handoverDate = "Today, 12:00 PM",
            expectedReturnDate = "Today, 5:00 PM",
            borrowerNote = "Preparing for lab viva",
            status = ExchangeStatus.HANDOVER_PENDING,
            currentStepIndex = 3,
            pin = "4892"
        ),

        // 3. Active Borrowing: Currently Borrowed (In possession)
        ExchangeItem(
            id = "ex_b_active_2",
            itemId = "c2",
            exchangeCode = "#EX-7732",
            type = ExchangeType.BORROW,
            title = "USB-C Multiport Adapter (HDMI + USB 3.0)",
            category = "TECH",
            drawableRes = R.drawable.item_dongle,
            ownerName = "Sneha Joshi",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_sneha",
            borrowerName = "Harsh Mistry",
            borrowerDept = "IMSc.IT Sem 4",
            borrowerUid = "mock_user_harsh",
            pickupSpot = "Reading Hall B • 4m",
            duration = "3 Days",
            priceLabel = "₹15/day",
            isFree = false,
            securityDeposit = "₹50 (Refundable)",
            requestDate = "2 days ago",
            handoverDate = "2 days ago",
            expectedReturnDate = "Tomorrow, 6:00 PM",
            borrowerNote = "Needed for classroom presentation",
            status = ExchangeStatus.BORROWED,
            currentStepIndex = 4,
            pin = "7154"
        ),

        // 4. Borrow History: Completed
        ExchangeItem(
            id = "ex_b_hist_1",
            itemId = "c4",
            exchangeCode = "#EX-6120",
            type = ExchangeType.BORROW,
            title = "Arduino Uno Starter Kit + Sensors",
            category = "LAB",
            drawableRes = R.drawable.item_arduino,
            ownerName = "Amit Shah",
            ownerDept = "IMSc.IT Sem 6",
            ownerUid = "mock_amit",
            borrowerName = "Harsh Mistry",
            borrowerDept = "IMSc.IT Sem 4",
            borrowerUid = "mock_user_harsh",
            pickupSpot = "Electronics Lab • 5m",
            duration = "3 Days",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "18 Nov 2026",
            handoverDate = "18 Nov 2026",
            expectedReturnDate = "21 Nov 2026",
            borrowerNote = "IoT course mini project",
            status = ExchangeStatus.COMPLETED,
            currentStepIndex = 7,
            pin = "9041"
        ),

        // 5. Borrow History: Declined
        ExchangeItem(
            id = "ex_b_hist_2",
            itemId = "c_mock_clicker",
            exchangeCode = "#EX-5541",
            type = ExchangeType.BORROW,
            title = "Logitech Wireless Presenter Clicker",
            category = "TECH",
            drawableRes = R.drawable.item_clicker,
            ownerName = "Pooja Mehta",
            ownerDept = "IMBA Sem 3",
            ownerUid = "mock_pooja",
            borrowerName = "Harsh Mistry",
            borrowerDept = "IMSc.IT Sem 4",
            borrowerUid = "mock_user_harsh",
            pickupSpot = "Management Block • 6m",
            duration = "1 Day",
            priceLabel = "₹20/day",
            isFree = false,
            securityDeposit = "None",
            requestDate = "15 Nov 2026",
            expectedReturnDate = "16 Nov 2026",
            borrowerNote = "Seminar demo",
            status = ExchangeStatus.DECLINED,
            currentStepIndex = 1,
            pin = "1124"
        ),

        // ==================== LEND ITEMS ====================
        // 1. Incoming Request: Awaiting your review
        ExchangeItem(
            id = "ex_l_in_1",
            itemId = "c9",
            exchangeCode = "#EX-9914",
            type = ExchangeType.LEND,
            title = "Yonex Carbon Badminton Racket Pair",
            category = "SPORTS",
            drawableRes = R.drawable.item_badminton,
            ownerName = "Harsh Mistry",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_user_harsh",
            borrowerName = "Meera Trivedi",
            borrowerDept = "IMSc.IT Sem 2",
            borrowerUid = "mock_meera",
            pickupSpot = "Sports Complex • 3m",
            duration = "2 Hours",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "Today, 11:15 AM",
            expectedReturnDate = "Today, 2:00 PM",
            borrowerNote = "Friendly doubles match with batchmates at court 2",
            status = ExchangeStatus.AWAITING_RESPONSE,
            currentStepIndex = 1,
            pin = "5512"
        ),

        // 2. Incoming Request: Awaiting your review (2nd)
        ExchangeItem(
            id = "ex_l_in_2",
            itemId = "c5",
            exchangeCode = "#EX-9831",
            type = ExchangeType.LEND,
            title = "White Lab Coat (Size M) Cleaned",
            category = "LAB",
            drawableRes = R.drawable.item_lab_coat,
            ownerName = "Harsh Mistry",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_user_harsh",
            borrowerName = "Devansh Parikh",
            borrowerDept = "IMSc.IT Sem 1",
            borrowerUid = "mock_devansh",
            pickupSpot = "Chemistry Lab 3 • 4m",
            duration = "1 Day",
            priceLabel = "₹10/day",
            isFree = false,
            securityDeposit = "None",
            requestDate = "Today, 9:45 AM",
            expectedReturnDate = "Tomorrow, 10:00 AM",
            borrowerNote = "Forgot mine at hostel, practical exam starts at 11 AM",
            status = ExchangeStatus.AWAITING_RESPONSE,
            currentStepIndex = 1,
            pin = "6238"
        ),

        // 3. Currently Lent: Handover Pending
        ExchangeItem(
            id = "ex_l_act_1",
            itemId = "c6",
            exchangeCode = "#EX-8902",
            type = ExchangeType.LEND,
            title = "Camera Tripod with Mobile Mount",
            category = "TECH",
            drawableRes = R.drawable.item_tripod,
            ownerName = "Harsh Mistry",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_user_harsh",
            borrowerName = "Rohan Vora",
            borrowerDept = "IMBA Sem 4",
            borrowerUid = "mock_rohan",
            pickupSpot = "Campus Canteen • 3m",
            duration = "1 Day",
            priceLabel = "₹25/day",
            isFree = false,
            securityDeposit = "₹100 (Refundable)",
            requestDate = "Yesterday, 3:30 PM",
            handoverDate = "Today, 1:00 PM",
            expectedReturnDate = "Tomorrow, 1:00 PM",
            borrowerNote = "Recording management fest promotional teaser",
            status = ExchangeStatus.HANDOVER_PENDING,
            currentStepIndex = 3,
            pin = "8831"
        ),

        // 4. Currently Lent: Return Pending (Borrower returned, needs confirmation)
        ExchangeItem(
            id = "ex_l_act_2",
            itemId = "c7",
            exchangeCode = "#EX-8411",
            type = ExchangeType.LEND,
            title = "HDMI to VGA Converter Cable",
            category = "TECH",
            drawableRes = R.drawable.item_cables,
            ownerName = "Harsh Mistry",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_user_harsh",
            borrowerName = "Neha Shah",
            borrowerDept = "IMBA Sem 2",
            borrowerUid = "mock_neha",
            pickupSpot = "Auditorium Lobby • 4m",
            duration = "4 Hours",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "Today, 8:00 AM",
            handoverDate = "Today, 8:30 AM",
            expectedReturnDate = "Today, 12:30 PM",
            borrowerNote = "Returned at IT desk counter. Ready for handover check.",
            status = ExchangeStatus.RETURN_PENDING,
            currentStepIndex = 5,
            pin = "2940"
        ),

        // 5. Lending History: Completed
        ExchangeItem(
            id = "ex_l_hist_1",
            itemId = "c8",
            exchangeCode = "#EX-6819",
            type = ExchangeType.LEND,
            title = "Database System Concepts (Korth 7th Ed)",
            category = "BOOKS",
            drawableRes = R.drawable.item_dbms_book,
            ownerName = "Harsh Mistry",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_user_harsh",
            borrowerName = "Ananya Desai",
            borrowerDept = "IMSc.IT Sem 4",
            borrowerUid = "mock_ananya",
            pickupSpot = "Main Library • 2m",
            duration = "4 Days",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "14 Nov 2026",
            handoverDate = "14 Nov 2026",
            expectedReturnDate = "18 Nov 2026",
            borrowerNote = "Studying normalization chapter",
            status = ExchangeStatus.COMPLETED,
            currentStepIndex = 7,
            pin = "4419"
        ),

        // 6. Lending History: Cancelled
        ExchangeItem(
            id = "ex_l_hist_2",
            itemId = "c_user_1",
            exchangeCode = "#EX-5901",
            type = ExchangeType.LEND,
            title = "Presentation Clicker with Red Laser",
            category = "TECH",
            drawableRes = R.drawable.item_clicker,
            ownerName = "Harsh Mistry",
            ownerDept = "IMSc.IT Sem 4",
            ownerUid = "mock_user_harsh",
            borrowerName = "Jay Patel",
            borrowerDept = "IMSc.IT Sem 4",
            borrowerUid = "mock_jay",
            pickupSpot = "IT Block Entrance • 2m",
            duration = "1 Day",
            priceLabel = "FREE",
            isFree = true,
            securityDeposit = "None",
            requestDate = "12 Nov 2026",
            expectedReturnDate = "13 Nov 2026",
            borrowerNote = "Presentation got rescheduled",
            status = ExchangeStatus.CANCELLED,
            currentStepIndex = 1,
            pin = "3310"
        )
    )

    private val exchangeList = createInitialSeedExchanges().toMutableList()

    private val ACTIVE_ITEM_STATUSES = setOf(
        ExchangeStatus.ACCEPTED,
        ExchangeStatus.HANDOVER_PENDING,
        ExchangeStatus.BORROWED,
        ExchangeStatus.RETURN_PENDING,
        ExchangeStatus.OVERDUE
    )

    internal val OPEN_REQUEST_STATUSES = setOf(
        ExchangeStatus.AWAITING_RESPONSE,
        ExchangeStatus.ACCEPTED,
        ExchangeStatus.HANDOVER_PENDING,
        ExchangeStatus.BORROWED,
        ExchangeStatus.RETURN_PENDING,
        ExchangeStatus.OVERDUE
    )

    /**
     * Resolves whether an exchange appears in the current user's BORROW or LEND view
     * from its participant UIDs. Returns null when the user is not a participant.
     */
    fun resolveExchangeType(ownerUid: String, borrowerUid: String, currentUserUid: String): ExchangeType? {
        if (currentUserUid.isBlank() || ownerUid.isBlank() || borrowerUid.isBlank()) return null
        if (ownerUid == borrowerUid) return null
        return when (currentUserUid) {
            borrowerUid -> ExchangeType.BORROW
            ownerUid -> ExchangeType.LEND
            else -> null
        }
    }

    internal fun parseTimestampMillis(rawValue: Any?): Long? {
        return when (rawValue) {
            is Double -> rawValue.takeIf { it.isFinite() }?.toLong()
            is Float -> rawValue.takeIf { it.isFinite() }?.toLong()
            is Number -> rawValue.toLong()
            is Timestamp -> rawValue.toDate().time
            is Date -> rawValue.time
            else -> null
        }
    }

    private fun parsePositiveMillis(rawValue: Any?): Long? {
        return parseTimestampMillis(rawValue)?.takeIf { it > 0L }
    }

    private fun parsePositiveDurationMillis(rawValue: Any?): Long? {
        val number = rawValue as? Number ?: return null
        val candidate = when (number) {
            is Double -> number.takeIf { it.isFinite() }?.toLong()
            is Float -> number.takeIf { it.isFinite() }?.toLong()
            else -> number.toLong()
        }
        return candidate?.takeIf { it > 0L }
    }

    /**
     * Validates a borrower's agreed [requestedDurationMillis] against a listing's [maxDurationLabel]
     * using [TimeManagementHelper] as the single source of duration policy truth.
     *
     * Enforces `[TimeManagementHelper.MIN_BORROW_DURATION_MILLIS, spec.maxDurationMillis]` (2 hours
     * minimum across all policies, 7 days maximum for `"Flexible"` and `"1 Week"`).
     */
    fun validateRequestedBorrowDuration(
        maxDurationLabel: String?,
        requestedDurationMillis: Long?
    ): String? {
        if (requestedDurationMillis == null || requestedDurationMillis <= 0L) {
            return "Select a valid borrowing duration"
        }
        if (requestedDurationMillis < TimeManagementHelper.MIN_BORROW_DURATION_MILLIS) {
            return "Borrowing duration must be at least 2 hours"
        }
        val spec = TimeManagementHelper.parseBorrowDuration(maxDurationLabel)
            ?: return "Unsupported listing borrowing duration"
        val maxMillis = spec.maxDurationMillis ?: return "Unsupported listing borrowing duration"
        if (requestedDurationMillis > maxMillis) {
            return "Requested duration exceeds the maximum allowed (${spec.canonicalLabel})"
        }
        return null
    }

    /**
     * Resolves the confirmed handover timestamp in epoch milliseconds from [exchange] while it is
     * actively `BORROWED` or `OVERDUE`.
     *
     * Prefers dedicated `handoverAtMillis`, falling back to `updatedAtMillis` only when
     * `handoverAtMillis` is absent (legacy exchanges), without mutating or fabricating
     * `handoverAtMillis`. Returns `null` for non-active statuses or when neither timestamp exists.
     */
    fun resolveHandoverAtMillis(exchange: ExchangeItem): Long? {
        if (exchange.status != ExchangeStatus.BORROWED && exchange.status != ExchangeStatus.OVERDUE) {
            return null
        }
        return exchange.handoverAtMillis?.takeIf { it > 0L }
            ?: exchange.updatedAtMillis?.takeIf { it > 0L }
    }

    /**
     * Calculates the effective return deadline (`handoverAtMillis + requestedDurationMillis`)
     * using overflow-safe arithmetic via [TimeManagementHelper].
     *
     * Returns `null` before handover, when legacy timestamps/durations are missing, or on overflow.
     */
    fun calculateEffectiveDueAtMillis(exchange: ExchangeItem): Long? {
        val handoverAtMillis = resolveHandoverAtMillis(exchange) ?: return null
        val requestedDurationMillis = exchange.requestedDurationMillis?.takeIf { it > 0L } ?: return null
        return TimeManagementHelper.calculateDeadlineMillis(handoverAtMillis, requestedDurationMillis)
    }

    /**
     * Derives the local display/effective [ExchangeStatus] for [exchange] at [nowMillis] without
     * mutating Firestore:
     * - `BORROWED` transitions effectively to `OVERDUE` once its calculated deadline passes.
     * - Existing `OVERDUE` status stays `OVERDUE`.
     * - Non-`BORROWED` statuses (`RETURN_PENDING`, `COMPLETED`, `CANCELLED`, etc.) are unchanged.
     * - Legacy exchanges lacking valid handover or duration timestamps stay `BORROWED`.
     */
    @JvmOverloads
    fun resolveEffectiveStatus(
        exchange: ExchangeItem,
        nowMillis: Long = System.currentTimeMillis()
    ): ExchangeStatus {
        if (exchange.status == ExchangeStatus.OVERDUE) {
            return ExchangeStatus.OVERDUE
        }
        if (exchange.status != ExchangeStatus.BORROWED) {
            return exchange.status
        }
        val dueAtMillis = calculateEffectiveDueAtMillis(exchange) ?: return ExchangeStatus.BORROWED
        return if (TimeManagementHelper.hasDeadlinePassed(dueAtMillis, nowMillis)) {
            ExchangeStatus.OVERDUE
        } else {
            ExchangeStatus.BORROWED
        }
    }

    fun parseStatus(rawStatus: String?): ExchangeStatus {
        val clean = rawStatus?.trim()?.uppercase().orEmpty()
        return ExchangeStatus.entries.firstOrNull { it.name == clean } ?: ExchangeStatus.AWAITING_RESPONSE
    }

    fun stepIndexForStatus(status: ExchangeStatus): Int {
        return when (status) {
            ExchangeStatus.AWAITING_RESPONSE,
            ExchangeStatus.DECLINED,
            ExchangeStatus.CANCELLED -> 1
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING -> 3
            ExchangeStatus.BORROWED,
            ExchangeStatus.OVERDUE -> 4
            ExchangeStatus.RETURN_PENDING -> 5
            ExchangeStatus.RETURNED,
            ExchangeStatus.COMPLETED -> 7
        }
    }

    @JvmOverloads
    fun exchangeToMap(
        item: ExchangeItem,
        createdAtMillis: Long = System.currentTimeMillis(),
        updatedAtMillis: Long = createdAtMillis,
        includePin: Boolean = true
    ): Map<String, Any> {
        val remoteImageUri = item.imageUri.trim().takeIf { it.startsWith("https://", ignoreCase = true) }.orEmpty()
        val map = hashMapOf<String, Any>(
            "id" to item.id,
            "exchangeCode" to item.exchangeCode,
            "itemId" to item.itemId,
            "title" to item.title,
            "category" to item.category,
            "imageUri" to remoteImageUri,
            "ownerUid" to item.ownerUid,
            "ownerName" to item.ownerName,
            "ownerDept" to item.ownerDept,
            "borrowerUid" to item.borrowerUid,
            "borrowerName" to item.borrowerName,
            "borrowerDept" to item.borrowerDept,
            "pickupSpot" to item.pickupSpot,
            "duration" to item.duration,
            "priceLabel" to item.priceLabel,
            "isFree" to item.isFree,
            "securityDeposit" to item.securityDeposit,
            "requestDate" to item.requestDate,
            "handoverDate" to item.handoverDate,
            "expectedReturnDate" to item.expectedReturnDate,
            "borrowerNote" to item.borrowerNote,
            "status" to item.status.name,
            "currentStepIndex" to item.currentStepIndex,
            "createdAt" to createdAtMillis,
            "updatedAt" to updatedAtMillis,
            "borrowerAcknowledged" to item.borrowerAcknowledged,
            "borrowerAcknowledgementVersion" to item.borrowerAcknowledgementVersion
        )
        item.borrowerAcknowledgedAtMillis?.takeIf { it > 0L }?.let { ackMs ->
            map["borrowerAcknowledgedAt"] = ackMs
        }
        if (includePin) {
            map["pin"] = item.pin
        }
        item.requestedDurationMillis?.takeIf { it > 0L }?.let { durationMs ->
            map["requestedDurationMillis"] = durationMs
        }
        return map
    }

    /**
     * Serializes a newly created remote exchange document with server-authoritative
     * `createdAt`, `updatedAt`, and `borrowerAcknowledgedAt` transforms and no plaintext
     * handover PIN or pre-seeded milestones.
     */
    internal fun exchangeToFirestoreMap(
        item: ExchangeItem,
        includePin: Boolean = false
    ): Map<String, Any> {
        val map = exchangeToMap(
            item = item.copy(handoverDate = ""),
            includePin = includePin
        ).toMutableMap()
        val serverTimestamp = FieldValue.serverTimestamp()
        map["createdAt"] = serverTimestamp
        map["updatedAt"] = serverTimestamp
        map["borrowerAcknowledged"] = item.borrowerAcknowledged
        map["borrowerAcknowledgementVersion"] = if (item.borrowerAcknowledged) {
            item.borrowerAcknowledgementVersion.trim().ifBlank { LegalDocuments.CURRENT_POLICY_VERSION }
        } else {
            item.borrowerAcknowledgementVersion.trim()
        }
        map["borrowerAcknowledgedAt"] = serverTimestamp
        return map
    }

    fun handoverSecretToMap(borrowerUid: String, pin: String): Map<String, Any> {
        return hashMapOf(
            "borrowerUid" to borrowerUid,
            "pin" to pin
        )
    }

    fun mapToExchangeItem(id: String, data: Map<String, Any>?, currentUserUid: String): ExchangeItem? {
        if (id.isBlank() || data == null) return null

        val itemId = (data["itemId"] as? String)?.trim().orEmpty()
        val title = (data["title"] as? String)?.trim().orEmpty()
        val ownerUid = (data["ownerUid"] as? String)?.trim().orEmpty()
        val borrowerUid = (data["borrowerUid"] as? String)?.trim().orEmpty()
        if (itemId.isBlank() || title.isBlank()) return null

        val resolvedType = resolveExchangeType(ownerUid, borrowerUid, currentUserUid) ?: return null
        val status = parseStatus(data["status"] as? String)
        val stepIndex = (data["currentStepIndex"] as? Number)?.toInt()?.coerceIn(1, 7)
            ?: stepIndexForStatus(status)
        val priceLabel = (data["priceLabel"] as? String)?.ifBlank { "FREE" } ?: "FREE"
        val isFree = (data["isFree"] as? Boolean) ?: priceLabel.equals("FREE", ignoreCase = true)
        val rawImageUri = (data["imageUri"] as? String)?.trim().orEmpty()
        val safeImageUri = if (rawImageUri.startsWith("https://", ignoreCase = true)) rawImageUri else ""
        val requestedDurationMillis = parsePositiveDurationMillis(data["requestedDurationMillis"])
        val createdAtMillis = parsePositiveMillis(data["createdAt"])
        val updatedAtMillis = parsePositiveMillis(data["updatedAt"])
        val acceptedAtMillis = parsePositiveMillis(data["acceptedAt"])
        val declinedAtMillis = parsePositiveMillis(data["declinedAt"])
        val handoverAtMillis = parsePositiveMillis(data["handoverAt"])
        val returnInitiatedAtMillis = parsePositiveMillis(data["returnInitiatedAt"])
        val completedAtMillis = parsePositiveMillis(data["completedAt"])
        val cancelledAtMillis = parsePositiveMillis(data["cancelledAt"])
        val borrowerAcknowledged = (data["borrowerAcknowledged"] as? Boolean) ?: false
        val borrowerAcknowledgementVersion = (data["borrowerAcknowledgementVersion"] as? String)?.trim().orEmpty()
        val borrowerAcknowledgedAtMillis = parsePositiveMillis(data["borrowerAcknowledgedAt"])

        return ExchangeItem(
            id = id,
            itemId = itemId,
            exchangeCode = (data["exchangeCode"] as? String)?.ifBlank { "#EX-0000" } ?: "#EX-0000",
            type = resolvedType,
            title = title,
            category = (data["category"] as? String)?.ifBlank { "TECH" } ?: "TECH",
            drawableRes = 0,
            imageUri = safeImageUri,
            ownerName = (data["ownerName"] as? String)?.ifBlank { "Student" } ?: "Student",
            ownerDept = (data["ownerDept"] as? String)?.ifBlank { "IMSc.IT" } ?: "IMSc.IT",
            ownerUid = ownerUid,
            borrowerName = (data["borrowerName"] as? String)?.ifBlank { "Student" } ?: "Student",
            borrowerDept = (data["borrowerDept"] as? String)?.ifBlank { "IMSc.IT" } ?: "IMSc.IT",
            borrowerUid = borrowerUid,
            pickupSpot = (data["pickupSpot"] as? String)?.ifBlank { "Main Library" } ?: "Main Library",
            duration = (data["duration"] as? String)?.ifBlank { "1 Day" } ?: "1 Day",
            priceLabel = priceLabel,
            isFree = isFree,
            securityDeposit = (data["securityDeposit"] as? String)?.ifBlank { "None" } ?: "None",
            requestDate = (data["requestDate"] as? String)?.ifBlank { "Just now" } ?: "Just now",
            handoverDate = (data["handoverDate"] as? String).orEmpty(),
            expectedReturnDate = (data["expectedReturnDate"] as? String).orEmpty(),
            borrowerNote = (data["borrowerNote"] as? String).orEmpty(),
            status = status,
            currentStepIndex = stepIndex,
            pin = (data["pin"] as? String)?.trim().orEmpty(),
            requestedDurationMillis = requestedDurationMillis,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
            acceptedAtMillis = acceptedAtMillis,
            declinedAtMillis = declinedAtMillis,
            handoverAtMillis = handoverAtMillis,
            returnInitiatedAtMillis = returnInitiatedAtMillis,
            completedAtMillis = completedAtMillis,
            cancelledAtMillis = cancelledAtMillis,
            borrowerAcknowledged = borrowerAcknowledged,
            borrowerAcknowledgementVersion = borrowerAcknowledgementVersion,
            borrowerAcknowledgedAtMillis = borrowerAcknowledgedAtMillis
        )
    }

    fun docToExchangeItem(doc: DocumentSnapshot, currentUserUid: String): ExchangeItem? {
        return mapToExchangeItem(
            doc.id,
            doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE),
            currentUserUid
        )
    }

    /**
     * Checks whether the same borrower already has an open/active request for this item.
     */
    fun hasDuplicateActiveRequest(
        exchanges: List<ExchangeItem>,
        itemId: String,
        borrowerUid: String
    ): Boolean {
        if (itemId.isBlank() || borrowerUid.isBlank()) return false
        return exchanges.any {
            it.itemId == itemId &&
                it.borrowerUid == borrowerUid &&
                it.status in OPEN_REQUEST_STATUSES
        }
    }

    /**
     * Merges borrow and lend query results for [currentUserUid], resolving each item's
     * role dynamically from participant UIDs and removing any duplicates by document ID.
     */
    fun mergeParticipantExchanges(
        borrowItems: List<ExchangeItem>,
        lendItems: List<ExchangeItem>,
        currentUserUid: String
    ): List<ExchangeItem> {
        return (borrowItems + lendItems)
            .mapNotNull { item ->
                val resolvedType = resolveExchangeType(item.ownerUid, item.borrowerUid, currentUserUid)
                    ?: return@mapNotNull null
                if (item.type == resolvedType) item else item.copy(type = resolvedType)
            }
            .distinctBy { it.id }
    }

    /**
     * Determine whether an item is available or currently committed to an active exchange.
     * An item in HANDOVER_PENDING, BORROWED, RETURN_PENDING, or ACCEPTED is unavailable.
     * Completing or cancelling the exchange restores availability.
     */
    fun isItemAvailable(itemId: String): Boolean {
        if (itemId.isBlank()) return true
        return synchronized(repoLock) {
            exchangeList.none { it.itemId == itemId && it.status in ACTIVE_ITEM_STATUSES }
        }
    }

    /**
     * Returns the effective [ExchangeStatus] of the active exchange holding [itemId] at [nowMillis],
     * or `null` when no exchange in [ACTIVE_ITEM_STATUSES] holds it.
     */
    @JvmOverloads
    fun getActiveExchangeStatusForItem(
        itemId: String,
        nowMillis: Long = System.currentTimeMillis()
    ): ExchangeStatus? {
        if (itemId.isBlank()) return null
        return synchronized(repoLock) {
            exchangeList
                .firstOrNull { it.itemId == itemId && it.status in ACTIVE_ITEM_STATUSES }
                ?.let { resolveEffectiveStatus(it, nowMillis) }
        }
    }

    fun countCompletedLends(ownerUid: String): Int {
        if (ownerUid.isBlank()) return 0
        return synchronized(repoLock) {
            exchangeList.count {
                it.type == ExchangeType.LEND &&
                    it.status == ExchangeStatus.COMPLETED &&
                    it.ownerUid == ownerUid
            }
        }
    }

    fun countCompletedBorrows(borrowerUid: String): Int {
        if (borrowerUid.isBlank()) return 0
        return synchronized(repoLock) {
            exchangeList.count {
                it.type == ExchangeType.BORROW &&
                    it.status == ExchangeStatus.COMPLETED &&
                    it.borrowerUid == borrowerUid
            }
        }
    }

    fun registerListener(listener: () -> Unit) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun unregisterListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyChanges() {
        listeners.forEach { it.invoke() }
    }

    /**
     * Returns a copy of [exchange] whose `status` reflects local overdue evaluation at [nowMillis]
     * without mutating Firestore or modifying non-`BORROWED` statuses.
     */
    @JvmOverloads
    fun applyEffectiveStatus(
        exchange: ExchangeItem,
        nowMillis: Long = System.currentTimeMillis()
    ): ExchangeItem {
        val effectiveStatus = resolveEffectiveStatus(exchange, nowMillis)
        return if (effectiveStatus == exchange.status) {
            exchange
        } else {
            exchange.copy(status = effectiveStatus)
        }
    }

    @JvmOverloads
    fun getAll(nowMillis: Long = System.currentTimeMillis()): List<ExchangeItem> = synchronized(repoLock) {
        exchangeList.map { applyEffectiveStatus(it, nowMillis) }
    }

    @JvmOverloads
    fun getBorrowItems(nowMillis: Long = System.currentTimeMillis()): List<ExchangeItem> = synchronized(repoLock) {
        val currentUid = listeningUid ?: try { auth?.currentUser?.uid } catch (_: Exception) { null }
        val filtered = if (!currentUid.isNullOrBlank()) {
            exchangeList.filter { resolveExchangeType(it.ownerUid, it.borrowerUid, currentUid) == ExchangeType.BORROW }
        } else {
            exchangeList.filter { it.type == ExchangeType.BORROW }
        }
        filtered.map { applyEffectiveStatus(it, nowMillis) }
    }

    @JvmOverloads
    fun getLendItems(nowMillis: Long = System.currentTimeMillis()): List<ExchangeItem> = synchronized(repoLock) {
        val currentUid = listeningUid ?: try { auth?.currentUser?.uid } catch (_: Exception) { null }
        val filtered = if (!currentUid.isNullOrBlank()) {
            exchangeList.filter { resolveExchangeType(it.ownerUid, it.borrowerUid, currentUid) == ExchangeType.LEND }
        } else {
            exchangeList.filter { it.type == ExchangeType.LEND }
        }
        filtered.map { applyEffectiveStatus(it, nowMillis) }
    }

    @JvmOverloads
    fun findById(id: String, nowMillis: Long = System.currentTimeMillis()): ExchangeItem? = synchronized(repoLock) {
        exchangeList.find { it.id == id }?.let { applyEffectiveStatus(it, nowMillis) }
    }

    /**
     * Evaluates whether [item] can currently receive a new borrow request at [nowMillis].
     * Returns `null` when borrowable, or a descriptive failure message when blocked.
     */
    @JvmOverloads
    internal fun evaluateBorrowEligibility(
        item: CampusItem,
        hasActiveExchange: Boolean = !isItemAvailable(item.id),
        nowMillis: Long = System.currentTimeMillis()
    ): String? {
        val status = ItemRepository.evaluateAvailability(
            item = item,
            hasActiveExchange = hasActiveExchange,
            nowMillis = nowMillis
        )
        return when (status) {
            ListingAvailabilityStatus.AVAILABLE -> null
            ListingAvailabilityStatus.LENT_OUT -> "This item is currently lent out"
            ListingAvailabilityStatus.PAUSED -> "This listing is currently paused by the owner"
            ListingAvailabilityStatus.UPCOMING -> {
                val detail = TimeManagementHelper.formatAvailabilityUnavailableReason(
                    status = status,
                    availableFromMillis = item.availableFromMillis,
                    availabilityMode = item.availabilityMode
                )
                if (detail != null) {
                    "This listing is not borrowable yet ($detail)"
                } else {
                    "This listing is not available yet"
                }
            }
            ListingAvailabilityStatus.EXPIRED -> "This listing's availability period has ended"
        }
    }

    internal fun validateRemoteBorrowDuration(
        maxDurationLabel: String?,
        requestedDurationMillis: Long?
    ): String? {
        if (requestedDurationMillis == null || requestedDurationMillis <= 0L) {
            return "Select a valid borrowing duration"
        }
        return validateRequestedBorrowDuration(maxDurationLabel, requestedDurationMillis)
    }

    internal fun validateBorrowerAcknowledgement(borrowerAcknowledged: Boolean): String? {
        return if (borrowerAcknowledged) {
            null
        } else {
            "Please review and acknowledge the item and borrowing conditions before submitting your request."
        }
    }

    internal fun validateReviewedListingMatchesLatest(
        reviewedItem: CampusItem,
        latestItem: CampusItem
    ): String? {
        val reviewedTitle = reviewedItem.title.trim()
        val latestTitle = latestItem.title.trim()
        val reviewedCondition = reviewedItem.condition.trim().ifBlank { "Like New" }
        val latestCondition = latestItem.condition.trim().ifBlank { "Like New" }
        val reviewedOwnerUid = reviewedItem.ownerUid.trim()
        val latestOwnerUid = latestItem.ownerUid.trim()
        val reviewedOwnerName = reviewedItem.ownerName.trim().ifBlank { "Student" }
        val latestOwnerName = latestItem.ownerName.trim().ifBlank { "Student" }
        val reviewedPickupSpot = reviewedItem.pickupSpot.trim().ifBlank { "Main Library" }
        val latestPickupSpot = latestItem.pickupSpot.trim().ifBlank { "Main Library" }
        val reviewedPickupLocId = reviewedItem.pickupLocationId?.trim()?.takeIf { it.isNotEmpty() }
        val latestPickupLocId = latestItem.pickupLocationId?.trim()?.takeIf { it.isNotEmpty() }
        val reviewedPriceLabel = reviewedItem.priceLabel.trim().ifBlank { "FREE" }
        val latestPriceLabel = latestItem.priceLabel.trim().ifBlank { "FREE" }
        val reviewedDeposit = reviewedItem.securityDeposit.trim().ifBlank { "None" }
        val latestDeposit = latestItem.securityDeposit.trim().ifBlank { "None" }
        val reviewedMaxDuration = reviewedItem.maxDuration.trim().ifBlank { TimeManagementHelper.LABEL_UP_TO_THREE_DAYS }
        val latestMaxDuration = latestItem.maxDuration.trim().ifBlank { TimeManagementHelper.LABEL_UP_TO_THREE_DAYS }

        val termsChanged = reviewedTitle != latestTitle ||
            reviewedCondition != latestCondition ||
            reviewedOwnerUid != latestOwnerUid ||
            reviewedOwnerName != latestOwnerName ||
            reviewedPickupSpot != latestPickupSpot ||
            reviewedPickupLocId != latestPickupLocId ||
            reviewedItem.isFree != latestItem.isFree ||
            reviewedPriceLabel != latestPriceLabel ||
            reviewedDeposit != latestDeposit ||
            reviewedMaxDuration != latestMaxDuration

        return if (termsChanged) {
            "This listing was updated by the owner since you opened the confirmation sheet. Please review the updated listing and reopen the confirmation sheet."
        } else {
            null
        }
    }

    internal fun resolveRemoteBorrowSnapshot(
        templateExchange: ExchangeItem,
        latestItem: CampusItem,
        returnTime: String,
        requestedDurationMillis: Long?,
        reviewedItem: CampusItem? = null
    ): Pair<ExchangeItem?, String?> {
        if (reviewedItem != null) {
            val staleListingError = validateReviewedListingMatchesLatest(reviewedItem, latestItem)
            if (staleListingError != null) {
                return null to staleListingError
            }
        }
        val cleanDurationLabel = latestItem.maxDuration.ifBlank { TimeManagementHelper.LABEL_UP_TO_THREE_DAYS }
        val durationError = validateRemoteBorrowDuration(cleanDurationLabel, requestedDurationMillis)
        if (durationError != null) {
            return null to durationError
        }
        val cleanReturnTime = returnTime.trim()
        if (cleanReturnTime.isEmpty()) {
            return null to "Please select a valid return schedule"
        }
        if (cleanReturnTime.length > 160) {
            return null to "Return schedule description is too long"
        }
        val remoteUrl = latestItem.primaryImageUrl.ifBlank { latestItem.imageUri }
            .trim()
            .takeIf { it.startsWith("https://", ignoreCase = true) }
            .orEmpty()
        val cleanTitle = latestItem.title.trim()
        if (cleanTitle.isEmpty()) {
            return null to "This listing is no longer available"
        }
        val acknowledged = templateExchange.borrowerAcknowledged
        val acknowledgementVersion = if (acknowledged) {
            templateExchange.borrowerAcknowledgementVersion.trim().ifBlank { LegalDocuments.CURRENT_POLICY_VERSION }
        } else {
            ""
        }
        val refreshedExchange = templateExchange.copy(
            itemId = latestItem.id,
            title = cleanTitle,
            category = latestItem.category.ifBlank { "TECH" },
            imageUri = remoteUrl,
            ownerName = latestItem.ownerName.ifBlank { "Student" },
            ownerDept = latestItem.department.ifBlank { "IMSc.IT" },
            ownerUid = latestItem.ownerUid.trim(),
            pickupSpot = latestItem.pickupSpot.ifBlank { "Main Library" },
            duration = cleanDurationLabel,
            priceLabel = latestItem.priceLabel.ifBlank { "FREE" },
            isFree = latestItem.isFree,
            securityDeposit = latestItem.securityDeposit.ifBlank { "None" },
            expectedReturnDate = cleanReturnTime,
            requestedDurationMillis = requestedDurationMillis,
            borrowerAcknowledged = acknowledged,
            borrowerAcknowledgementVersion = acknowledgementVersion
        )
        return refreshedExchange to null
    }

    @JvmOverloads
    fun addBorrowRequest(
        item: CampusItem,
        returnTime: String,
        borrowerNote: String,
        pin: String,
        requestedDurationMillis: Long? = null,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ): ExchangeItem {
        return submitBorrowRequestInternal(
            item = item,
            returnTime = returnTime,
            borrowerNote = borrowerNote,
            pin = pin,
            requestedDurationMillis = requestedDurationMillis,
            borrowerAcknowledged = false,
            onComplete = onComplete
        )
    }

    fun addBorrowRequest(
        item: CampusItem,
        returnTime: String,
        borrowerNote: String,
        pin: String,
        requestedDurationMillis: Long? = null,
        borrowerAcknowledged: Boolean,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ): ExchangeItem {
        return submitBorrowRequestInternal(
            item = item,
            returnTime = returnTime,
            borrowerNote = borrowerNote,
            pin = pin,
            requestedDurationMillis = requestedDurationMillis,
            borrowerAcknowledged = borrowerAcknowledged,
            onComplete = onComplete
        )
    }

    private fun submitBorrowRequestInternal(
        item: CampusItem,
        returnTime: String,
        borrowerNote: String,
        pin: String,
        requestedDurationMillis: Long?,
        borrowerAcknowledged: Boolean,
        onComplete: ((Boolean, String?) -> Unit)?
    ): ExchangeItem {
        val currentProfile = StudentProfileRepository.getCurrentUserProfile()
        val currentAuth = try { auth?.currentUser } catch (_: Exception) { null }
        val borrowerUid = currentAuth?.uid?.takeIf { it.isNotBlank() } ?: currentProfile.id
        val borrowerName = currentAuth?.displayName?.ifBlank { currentProfile.fullName } ?: currentProfile.fullName
        val remoteUrl = item.primaryImageUrl.ifBlank { item.imageUri }
        val now = System.currentTimeMillis()
        val effectiveDurationLabel = item.maxDuration.ifBlank { TimeManagementHelper.LABEL_UP_TO_THREE_DAYS }
        val ackVersion = if (borrowerAcknowledged) LegalDocuments.CURRENT_POLICY_VERSION else ""

        val fs = firestore
        val isRemoteSession = fs != null && isFirebaseAvailable
        val docRef = fs?.collection(COLLECTION_EXCHANGES)?.document()
        val generatedId = docRef?.id ?: ("ex_b_$now")

        val validDurationMillis = requestedDurationMillis?.takeIf { it > 0L }
        val newExchange = ExchangeItem(
            id = generatedId,
            itemId = item.id,
            exchangeCode = "#EX-" + (1000 + kotlin.random.Random.nextInt(9000)),
            type = ExchangeType.BORROW,
            title = item.title,
            category = item.category,
            drawableRes = item.drawableRes,
            imageUri = remoteUrl,
            ownerName = item.ownerName,
            ownerDept = item.department,
            ownerUid = item.ownerUid,
            borrowerName = borrowerName,
            borrowerDept = currentProfile.department,
            borrowerUid = borrowerUid,
            pickupSpot = item.pickupSpot,
            duration = effectiveDurationLabel,
            priceLabel = item.priceLabel,
            isFree = item.isFree,
            securityDeposit = item.securityDeposit,
            requestDate = "Just now",
            expectedReturnDate = returnTime,
            borrowerNote = borrowerNote,
            status = ExchangeStatus.AWAITING_RESPONSE,
            currentStepIndex = 1,
            pin = pin,
            requestedDurationMillis = validDurationMillis,
            createdAtMillis = now,
            updatedAtMillis = now,
            borrowerAcknowledged = borrowerAcknowledged,
            borrowerAcknowledgementVersion = ackVersion,
            borrowerAcknowledgedAtMillis = if (borrowerAcknowledged) now else null
        )

        if (isRemoteSession) {
            val ackError = validateBorrowerAcknowledgement(borrowerAcknowledged)
            if (ackError != null) {
                onComplete?.invoke(false, ackError)
                return newExchange
            }
            val remoteDurationError = validateRemoteBorrowDuration(effectiveDurationLabel, requestedDurationMillis)
            if (remoteDurationError != null) {
                onComplete?.invoke(false, remoteDurationError)
                return newExchange
            }
            if (returnTime.isBlank()) {
                onComplete?.invoke(false, "Please select a valid return schedule")
                return newExchange
            }
        } else if (requestedDurationMillis != null) {
            val durationError = validateRequestedBorrowDuration(effectiveDurationLabel, requestedDurationMillis)
            if (durationError != null) {
                onComplete?.invoke(false, durationError)
                return newExchange
            }
        }

        val localAvailabilityError = evaluateBorrowEligibility(
            item = item,
            hasActiveExchange = !isItemAvailable(item.id),
            nowMillis = now
        )
        if (localAvailabilityError != null) {
            onComplete?.invoke(false, localAvailabilityError)
            return newExchange
        }

        if (!isRemoteSession) {
            val duplicate = synchronized(repoLock) {
                if (hasDuplicateActiveRequest(exchangeList, item.id, borrowerUid)) {
                    true
                } else {
                    exchangeList.add(0, newExchange)
                    unseenCategories.add("BORROW_PENDING")
                    false
                }
            }
            if (duplicate) {
                onComplete?.invoke(false, "You already have an active borrow request for this item")
            } else {
                notifyChanges()
                onComplete?.invoke(true, null)
            }
            return newExchange
        }

        val signedInUid = currentAuth?.uid.orEmpty()
        if (signedInUid.isBlank()) {
            onComplete?.invoke(false, "Please sign in to borrow items")
            return newExchange
        }
        if (item.id.isBlank() || item.ownerUid.isBlank()) {
            onComplete?.invoke(false, "Listing information is incomplete")
            return newExchange
        }
        if (item.ownerUid == signedInUid) {
            onComplete?.invoke(false, "You cannot borrow your own listing")
            return newExchange
        }
        val cleanPin = newExchange.pin.trim()
        if (!HANDOVER_PIN_REGEX.matches(cleanPin)) {
            onComplete?.invoke(false, "A valid 4-digit handover PIN is required")
            return newExchange
        }

        val submissionKey = "${signedInUid}::${item.id}"
        val blockedReason = synchronized(repoLock) {
            when {
                pendingSubmissionKeys.contains(submissionKey) -> "Borrow request is already being submitted"
                hasDuplicateActiveRequest(exchangeList, item.id, signedInUid) ->
                    "You already have an active borrow request for this item"
                else -> {
                    pendingSubmissionKeys.add(submissionKey)
                    null
                }
            }
        }
        if (blockedReason != null) {
            onComplete?.invoke(false, blockedReason)
            return newExchange
        }

        // Verify the latest Firestore item document before submitting (best-effort client check; not atomic)
        fs.collection(ItemRepository.COLLECTION_ITEMS).document(item.id)
            .get()
            .addOnSuccessListener { itemSnapshot ->
                val latestItem = if (itemSnapshot.exists()) {
                    ItemRepository.docToCampusItem(itemSnapshot)
                } else {
                    null
                }
                if (latestItem == null) {
                    synchronized(repoLock) {
                        pendingSubmissionKeys.remove(submissionKey)
                    }
                    onComplete?.invoke(false, "This listing is no longer available")
                    return@addOnSuccessListener
                }

                val latestAvailabilityError = evaluateBorrowEligibility(
                    item = latestItem,
                    hasActiveExchange = !isItemAvailable(latestItem.id),
                    nowMillis = System.currentTimeMillis()
                )
                if (latestAvailabilityError != null) {
                    synchronized(repoLock) {
                        pendingSubmissionKeys.remove(submissionKey)
                    }
                    onComplete?.invoke(false, latestAvailabilityError)
                    return@addOnSuccessListener
                }

                if (latestItem.ownerUid.trim() == signedInUid) {
                    synchronized(repoLock) {
                        pendingSubmissionKeys.remove(submissionKey)
                    }
                    onComplete?.invoke(false, "You cannot borrow your own listing")
                    return@addOnSuccessListener
                }

                val (refreshedExchange, termError) = resolveRemoteBorrowSnapshot(
                    templateExchange = newExchange,
                    latestItem = latestItem,
                    returnTime = returnTime,
                    requestedDurationMillis = requestedDurationMillis,
                    reviewedItem = item
                )
                if (refreshedExchange == null || termError != null) {
                    synchronized(repoLock) {
                        pendingSubmissionKeys.remove(submissionKey)
                    }
                    onComplete?.invoke(false, termError ?: "Listing borrowing terms are unavailable")
                    return@addOnSuccessListener
                }
                val ackGuardError = validateBorrowerAcknowledgement(refreshedExchange.borrowerAcknowledged)
                if (ackGuardError != null) {
                    synchronized(repoLock) {
                        pendingSubmissionKeys.remove(submissionKey)
                    }
                    onComplete?.invoke(false, ackGuardError)
                    return@addOnSuccessListener
                }

                fs.collection(COLLECTION_EXCHANGES)
                    .whereEqualTo("borrowerUid", signedInUid)
                    .whereEqualTo("itemId", item.id)
                    .get()
                    .addOnSuccessListener { snapshot ->
                        val hasRemoteDuplicate = snapshot.documents.any { doc ->
                            val status = parseStatus(doc.getString("status"))
                            status in OPEN_REQUEST_STATUSES
                        }
                        if (hasRemoteDuplicate) {
                            synchronized(repoLock) {
                                pendingSubmissionKeys.remove(submissionKey)
                            }
                            onComplete?.invoke(false, "You already have an active borrow request for this item")
                            return@addOnSuccessListener
                        }

                        val writeNow = System.currentTimeMillis()
                        val exchangeRef = fs.collection(COLLECTION_EXCHANGES).document(refreshedExchange.id)
                        val secretRef = exchangeRef
                            .collection(SUBCOLLECTION_SECRETS)
                            .document(DOC_HANDOVER_SECRET)
                        val dataMap = exchangeToFirestoreMap(
                            refreshedExchange,
                            includePin = false
                        )
                        val secretMap = handoverSecretToMap(
                            borrowerUid = signedInUid,
                            pin = cleanPin
                        )
                        val batch = fs.batch()
                        batch.set(exchangeRef, dataMap)
                        batch.set(secretRef, secretMap)
                        batch.commit()
                            .addOnSuccessListener {
                                val storedExchange = refreshedExchange.copy(
                                    pin = cleanPin,
                                    createdAtMillis = writeNow,
                                    updatedAtMillis = writeNow,
                                    borrowerAcknowledged = true,
                                    borrowerAcknowledgementVersion = refreshedExchange.borrowerAcknowledgementVersion
                                        .ifBlank { LegalDocuments.CURRENT_POLICY_VERSION },
                                    borrowerAcknowledgedAtMillis = writeNow
                                )
                                val appliedToActiveSession = applyBorrowRequestCommitSuccess(
                                    signedInUid = signedInUid,
                                    currentAuthUid = currentAuthUidOrNull(),
                                    submissionKey = submissionKey,
                                    storedExchange = storedExchange,
                                    cleanPin = cleanPin,
                                    writeNow = writeNow
                                )
                                if (appliedToActiveSession) {
                                    NotificationRepository.publishExchangeNotification(
                                        exchange = storedExchange,
                                        newStatus = ExchangeStatus.AWAITING_RESPONSE,
                                        actorUid = signedInUid
                                    )
                                    notifyChanges()
                                    onComplete?.invoke(true, null)
                                }
                            }
                            .addOnFailureListener { e ->
                                synchronized(repoLock) {
                                    pendingSubmissionKeys.remove(submissionKey)
                                }
                                onComplete?.invoke(false, e.localizedMessage ?: "Failed to submit borrow request")
                            }
                    }
                    .addOnFailureListener { e ->
                        synchronized(repoLock) {
                            pendingSubmissionKeys.remove(submissionKey)
                        }
                        onComplete?.invoke(false, e.localizedMessage ?: "Failed to verify existing requests")
                    }
            }
            .addOnFailureListener { e ->
                synchronized(repoLock) {
                    pendingSubmissionKeys.remove(submissionKey)
                }
                onComplete?.invoke(false, e.localizedMessage ?: "Failed to verify listing availability")
            }

        return newExchange
    }

    internal fun applyBorrowRequestCommitSuccess(
        signedInUid: String,
        currentAuthUid: String?,
        submissionKey: String,
        storedExchange: ExchangeItem,
        cleanPin: String,
        writeNow: Long
    ): Boolean {
        return synchronized(repoLock) {
            pendingSubmissionKeys.remove(submissionKey)
            if (!isMatchingActiveSession(signedInUid, currentAuthUid, listeningUid)) {
                return@synchronized false
            }
            hydratedBorrowPins[storedExchange.id] = cleanPin
            if (listeningUid == signedInUid) {
                remoteBorrowMap[storedExchange.id] = writeNow to storedExchange
                rebuildExchangeListLocked(signedInUid)
            } else if (exchangeList.none { it.id == storedExchange.id }) {
                exchangeList.add(0, storedExchange)
            }
            unseenCategories.add("BORROW_PENDING")
            true
        }
    }

    internal fun validateTransition(
        action: TransitionAction,
        currentStatus: ExchangeStatus,
        ownerUid: String,
        borrowerUid: String,
        actorUid: String?
    ): String? {
        val spec = TRANSITION_SPECS[action] ?: return "Unsupported exchange action"
        if (currentStatus == spec.targetStatus) {
            return "Exchange is already ${spec.targetStatus.displayName.lowercase()}"
        }
        if (currentStatus !in spec.allowedFrom) {
            return "Cannot perform this action while status is ${currentStatus.displayName}"
        }
        if (!actorUid.isNullOrBlank()) {
            val actorRole = resolveExchangeType(ownerUid, borrowerUid, actorUid)
                ?: return "You are not a participant in this exchange"
            if (spec.requiredRole != null && actorRole != spec.requiredRole) {
                return if (spec.requiredRole == ExchangeType.LEND) {
                    "Only the item owner can perform this action"
                } else {
                    "Only the borrower can perform this action"
                }
            }
        }
        return null
    }

    private val HANDOVER_PIN_REGEX = Regex("^[0-9]{4}$")

    internal fun validateHandoverVerification(
        targetExchangeId: String,
        snapshotExchangeId: String,
        enteredPin: String,
        storedPin: String,
        currentStatus: ExchangeStatus,
        ownerUid: String,
        borrowerUid: String,
        actorUid: String?,
        verificationMethod: HandoverVerificationMethod?,
        requireStoredPinMatch: Boolean = true
    ): String? {
        if (targetExchangeId.isBlank() || snapshotExchangeId.isBlank() || targetExchangeId != snapshotExchangeId) {
            return "Exchange record does not match the verification request"
        }
        if (verificationMethod == null) {
            return "Verification method is required"
        }
        val transitionError = validateTransition(
            action = TransitionAction.CONFIRM_HANDOVER,
            currentStatus = currentStatus,
            ownerUid = ownerUid,
            borrowerUid = borrowerUid,
            actorUid = actorUid
        )
        if (transitionError != null) {
            return transitionError
        }
        if (!HANDOVER_PIN_REGEX.matches(enteredPin)) {
            return "Enter a valid 4-digit handover PIN"
        }
        if (requireStoredPinMatch) {
            val cleanStoredPin = storedPin.trim()
            if (!HANDOVER_PIN_REGEX.matches(cleanStoredPin)) {
                return "Handover PIN is unavailable for this exchange"
            }
            if (enteredPin != cleanStoredPin) {
                return "Incorrect handover PIN. Please verify the borrower's pass and try again."
            }
        }
        return null
    }

    internal fun milestoneTimestampFieldForAction(action: TransitionAction): String {
        return when (action) {
            TransitionAction.ACCEPT -> "acceptedAt"
            TransitionAction.DECLINE -> "declinedAt"
            TransitionAction.CONFIRM_HANDOVER -> "handoverAt"
            TransitionAction.INITIATE_RETURN -> "returnInitiatedAt"
            TransitionAction.CONFIRM_RETURN -> "completedAt"
            TransitionAction.CANCEL -> "cancelledAt"
        }
    }

    internal fun applyMilestoneTimestampToLocalExchange(
        item: ExchangeItem,
        action: TransitionAction,
        nowMillis: Long
    ): ExchangeItem {
        return when (action) {
            TransitionAction.ACCEPT -> item.copy(acceptedAtMillis = item.acceptedAtMillis ?: nowMillis)
            TransitionAction.DECLINE -> item.copy(declinedAtMillis = item.declinedAtMillis ?: nowMillis)
            TransitionAction.CONFIRM_HANDOVER -> item.copy(handoverAtMillis = item.handoverAtMillis ?: nowMillis)
            TransitionAction.INITIATE_RETURN -> item.copy(returnInitiatedAtMillis = item.returnInitiatedAtMillis ?: nowMillis)
            TransitionAction.CONFIRM_RETURN -> item.copy(completedAtMillis = item.completedAtMillis ?: nowMillis)
            TransitionAction.CANCEL -> item.copy(cancelledAtMillis = item.cancelledAtMillis ?: nowMillis)
        }
    }

    internal fun buildTransitionUpdates(
        action: TransitionAction,
        targetStatus: ExchangeStatus,
        targetStepIndex: Int,
        updatedAtMillis: Long,
        existingHandoverDate: String?,
        verifiedPin: String? = null,
        verificationMethod: HandoverVerificationMethod? = null
    ): Map<String, Any> {
        val updates = hashMapOf<String, Any>(
            "status" to targetStatus.name,
            "currentStepIndex" to targetStepIndex,
            "updatedAt" to updatedAtMillis
        )
        if (action == TransitionAction.CONFIRM_HANDOVER) {
            if (existingHandoverDate.isNullOrBlank()) {
                updates["handoverDate"] = "Just now"
            }
            val cleanPin = verifiedPin?.trim().orEmpty()
            if (cleanPin.isNotEmpty()) {
                updates["handoverVerifiedPin"] = cleanPin
            }
            if (verificationMethod != null) {
                updates["handoverVerificationMethod"] = verificationMethod.name
            }
        }
        return updates
    }

    /**
     * Builds a Firestore status-transition update map using `FieldValue.serverTimestamp()`
     * for both `updatedAt` and the transition's dedicated milestone field, leaving prior
     * milestone fields untouched.
     */
    internal fun buildFirestoreTransitionUpdates(
        action: TransitionAction,
        targetStatus: ExchangeStatus,
        targetStepIndex: Int,
        existingHandoverDate: String?,
        verifiedPin: String? = null,
        verificationMethod: HandoverVerificationMethod? = null
    ): Map<String, Any> {
        val updates = buildTransitionUpdates(
            action = action,
            targetStatus = targetStatus,
            targetStepIndex = targetStepIndex,
            updatedAtMillis = 0L,
            existingHandoverDate = existingHandoverDate,
            verifiedPin = verifiedPin,
            verificationMethod = verificationMethod
        ).toMutableMap()
        val serverTimestamp = FieldValue.serverTimestamp()
        updates["updatedAt"] = serverTimestamp
        updates[milestoneTimestampFieldForAction(action)] = serverTimestamp
        return updates
    }

    /**
     * Determines whether an item's Firestore `isAvailable` flag should be updated after [action]
     * succeeds from [previousStatus]. Returns `false` when marking borrowed/unavailable, `true`
     * when restoring availability, or `null` when no item document update is needed.
     */
    internal fun availabilityUpdateForTransition(
        action: TransitionAction,
        previousStatus: ExchangeStatus,
        ownerUid: String,
        actorUid: String?
    ): Boolean? {
        return when (action) {
            TransitionAction.ACCEPT -> false
            TransitionAction.CONFIRM_RETURN -> true
            TransitionAction.CANCEL -> if (previousStatus in ACTIVE_ITEM_STATUSES) true else null
            else -> null
        }
    }

    @Deprecated(
        message = "Unverified handover is disabled. Use confirmHandoverWithVerification.",
        replaceWith = ReplaceWith("confirmHandoverWithVerification(id, enteredPin, verificationMethod, onComplete)")
    )
    @JvmOverloads
    fun confirmHandover(id: String, onComplete: ((Boolean, String?) -> Unit)? = null) {
        onComplete?.invoke(false, "Handover requires QR pass or 4-digit PIN verification")
    }

    /**
     * Verifies lender ownership, exchange status, exchange ID, and exact 4-digit PIN match
     * before transitioning the exchange to [ExchangeStatus.BORROWED].
     */
    @JvmOverloads
    fun confirmHandoverWithVerification(
        exchangeId: String,
        enteredPin: String,
        verificationMethod: HandoverVerificationMethod,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        performStatusTransition(
            id = exchangeId,
            action = TransitionAction.CONFIRM_HANDOVER,
            enteredPin = enteredPin,
            verificationMethod = verificationMethod,
            onComplete = onComplete
        )
    }

    /**
     * Convenience overload accepting [HandoverVerificationResult] directly from the verification UI,
     * rejecting passes captured for a different exchange.
     */
    @JvmOverloads
    fun confirmHandoverWithVerification(
        targetExchangeId: String,
        verificationResult: HandoverVerificationResult,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        val cleanTargetId = targetExchangeId.trim()
        if (cleanTargetId.isEmpty()) {
            onComplete?.invoke(false, "Invalid exchange ID")
            return
        }
        val capturedId = verificationResult.exchangeId.trim()
        when (verificationResult.method) {
            HandoverVerificationMethod.QR_SCAN -> {
                if (capturedId.isEmpty() || capturedId != cleanTargetId) {
                    onComplete?.invoke(false, "Scanned QR pass does not match this exchange")
                    return
                }
            }
            HandoverVerificationMethod.MANUAL_OTP -> {
                if (capturedId.isNotEmpty() && capturedId != cleanTargetId) {
                    onComplete?.invoke(false, "Entered PIN verification does not match this exchange")
                    return
                }
            }
        }
        confirmHandoverWithVerification(
            exchangeId = cleanTargetId,
            enteredPin = verificationResult.pin,
            verificationMethod = verificationResult.method,
            onComplete = onComplete
        )
    }

    @JvmOverloads
    fun initiateReturn(id: String, onComplete: ((Boolean, String?) -> Unit)? = null) {
        performStatusTransition(id, TransitionAction.INITIATE_RETURN, onComplete = onComplete)
    }

    @JvmOverloads
    fun confirmReturn(id: String, onComplete: ((Boolean, String?) -> Unit)? = null) {
        performStatusTransition(id, TransitionAction.CONFIRM_RETURN, onComplete = onComplete)
    }

    @JvmOverloads
    fun acceptRequest(id: String, onComplete: ((Boolean, String?) -> Unit)? = null) {
        performStatusTransition(id, TransitionAction.ACCEPT, onComplete = onComplete)
    }

    @JvmOverloads
    fun declineRequest(id: String, onComplete: ((Boolean, String?) -> Unit)? = null) {
        performStatusTransition(id, TransitionAction.DECLINE, onComplete = onComplete)
    }

    @JvmOverloads
    fun cancelRequest(id: String, onComplete: ((Boolean, String?) -> Unit)? = null) {
        performStatusTransition(id, TransitionAction.CANCEL, onComplete = onComplete)
    }

    private fun performStatusTransition(
        id: String,
        action: TransitionAction,
        enteredPin: String? = null,
        verificationMethod: HandoverVerificationMethod? = null,
        onComplete: ((Boolean, String?) -> Unit)?
    ) {
        val spec = TRANSITION_SPECS[action] ?: run {
            onComplete?.invoke(false, "Unsupported exchange action")
            return
        }
        if (action == TransitionAction.CONFIRM_HANDOVER && (enteredPin.isNullOrBlank() || verificationMethod == null)) {
            onComplete?.invoke(false, "Handover requires QR pass or 4-digit PIN verification")
            return
        }

        val fs = firestore
        if (fs == null || !isFirebaseAvailable) {
            val validationError = synchronized(repoLock) {
                val idx = exchangeList.indexOfFirst { it.id == id }
                if (idx == -1) return@synchronized "Exchange not found"
                val item = exchangeList[idx]
                val err = if (action == TransitionAction.CONFIRM_HANDOVER) {
                    validateHandoverVerification(
                        targetExchangeId = id,
                        snapshotExchangeId = item.id,
                        enteredPin = enteredPin.orEmpty(),
                        storedPin = item.pin,
                        currentStatus = item.status,
                        ownerUid = item.ownerUid,
                        borrowerUid = item.borrowerUid,
                        actorUid = null,
                        verificationMethod = verificationMethod
                    )
                } else {
                    validateTransition(action, item.status, item.ownerUid, item.borrowerUid, null)
                }
                if (err != null) return@synchronized err
                val now = System.currentTimeMillis()
                val updatedHandoverDate = if (spec.targetStatus == ExchangeStatus.BORROWED && item.handoverDate.isBlank()) {
                    "Just now"
                } else {
                    item.handoverDate
                }
                val updatedItem = applyMilestoneTimestampToLocalExchange(
                    item = item.copy(
                        status = spec.targetStatus,
                        currentStepIndex = spec.targetStepIndex,
                        handoverDate = updatedHandoverDate,
                        updatedAtMillis = now
                    ),
                    action = action,
                    nowMillis = now
                )
                exchangeList[idx] = updatedItem
                null
            }
            if (validationError != null) {
                onComplete?.invoke(false, validationError)
            } else {
                notifyChanges()
                onComplete?.invoke(true, null)
            }
            return
        }

        val signedInUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
        if (signedInUid.isNullOrBlank()) {
            onComplete?.invoke(false, "Please sign in to update this exchange")
            return
        }

        val precheckError = synchronized(repoLock) {
            if (pendingTransitionIds.contains(id)) {
                return@synchronized "Update already in progress"
            }
            val current = exchangeList.find { it.id == id }
                ?: return@synchronized "Exchange not found"
            val err = if (action == TransitionAction.CONFIRM_HANDOVER) {
                val cachedLegacyPin = current.pin.trim()
                validateHandoverVerification(
                    targetExchangeId = id,
                    snapshotExchangeId = current.id,
                    enteredPin = enteredPin.orEmpty(),
                    storedPin = cachedLegacyPin,
                    currentStatus = current.status,
                    ownerUid = current.ownerUid,
                    borrowerUid = current.borrowerUid,
                    actorUid = signedInUid,
                    verificationMethod = verificationMethod,
                    requireStoredPinMatch = cachedLegacyPin.isNotEmpty()
                )
            } else {
                validateTransition(action, current.status, current.ownerUid, current.borrowerUid, signedInUid)
            }
            if (err != null) return@synchronized err
            pendingTransitionIds.add(id)
            null
        }
        if (precheckError != null) {
            onComplete?.invoke(false, precheckError)
            return
        }

        val exchangeRef = fs.collection(COLLECTION_EXCHANGES).document(id)
        val now = System.currentTimeMillis()
        var updatedServerExchange: ExchangeItem? = null

        fs.runTransaction { transaction ->
            val snapshot = transaction.get(exchangeRef)
            if (!snapshot.exists()) {
                throw IllegalStateException("Exchange record no longer exists")
            }

            val ownerUid = snapshot.getString("ownerUid").orEmpty().trim()
            val borrowerUid = snapshot.getString("borrowerUid").orEmpty().trim()
            val currentStatus = parseStatus(snapshot.getString("status"))
            val validationError = if (action == TransitionAction.CONFIRM_HANDOVER) {
                val serverPin = snapshot.getString("pin")?.trim().orEmpty()
                val hasLegacyServerPin = snapshot.contains("pin") && serverPin.isNotEmpty()
                validateHandoverVerification(
                    targetExchangeId = id,
                    snapshotExchangeId = snapshot.id,
                    enteredPin = enteredPin.orEmpty(),
                    storedPin = serverPin,
                    currentStatus = currentStatus,
                    ownerUid = ownerUid,
                    borrowerUid = borrowerUid,
                    actorUid = signedInUid,
                    verificationMethod = verificationMethod,
                    requireStoredPinMatch = hasLegacyServerPin
                )
            } else {
                validateTransition(action, currentStatus, ownerUid, borrowerUid, signedInUid)
            }
            if (validationError != null) {
                throw IllegalStateException(validationError)
            }

            val serverItemId = snapshot.getString("itemId").orEmpty().trim()
            val availabilityTarget = availabilityUpdateForTransition(
                action = action,
                previousStatus = currentStatus,
                ownerUid = ownerUid,
                actorUid = signedInUid
            )

            // Read item document BEFORE any writes in the transaction
            val itemRef = if (availabilityTarget != null && serverItemId.isNotBlank()) {
                fs.collection(ItemRepository.COLLECTION_ITEMS).document(serverItemId)
            } else {
                null
            }
            val itemSnap = itemRef?.let { transaction.get(it) }

            if (action == TransitionAction.ACCEPT) {
                if (serverItemId.isBlank() || itemSnap == null || !itemSnap.exists()) {
                    throw IllegalStateException("This item listing no longer exists")
                }
                val itemOwnerUid = itemSnap.getString("ownerUid").orEmpty().trim()
                if (itemOwnerUid != ownerUid) {
                    throw IllegalStateException("Listing ownership does not match this exchange")
                }
                val currentlyAvailable = if (itemSnap.contains("isAvailable")) {
                    itemSnap.get("isAvailable") as? Boolean ?: false
                } else {
                    true
                }
                if (!currentlyAvailable) {
                    throw IllegalStateException("This item is currently unavailable for borrowing")
                }
                val activeExchangeId = readValidatedActiveLockId(itemSnap)
                if (activeExchangeId.isNotEmpty()) {
                    throw IllegalStateException("This item is already locked by another active exchange")
                }
            }

            if (action == TransitionAction.CONFIRM_RETURN) {
                if (serverItemId.isBlank()) {
                    throw IllegalStateException("Listing reference is missing for this exchange")
                }
                if (itemSnap != null && itemSnap.exists()) {
                    val activeExchangeId = readValidatedActiveLockId(itemSnap)
                    if (activeExchangeId.isNotEmpty() && activeExchangeId != id) {
                        throw IllegalStateException("Cannot complete return because another active exchange holds this item's lock")
                    }
                }
            }

            val parsedItem = docToExchangeItem(snapshot, signedInUid)
            if (parsedItem != null) {
                updatedServerExchange = applyMilestoneTimestampToLocalExchange(
                    item = parsedItem.copy(
                        status = spec.targetStatus,
                        currentStepIndex = spec.targetStepIndex,
                        handoverDate = if (spec.targetStatus == ExchangeStatus.BORROWED && parsedItem.handoverDate.isBlank()) {
                            "Just now"
                        } else {
                            parsedItem.handoverDate
                        },
                        updatedAtMillis = now
                    ),
                    action = action,
                    nowMillis = now
                )
            }

            val updates = buildFirestoreTransitionUpdates(
                action = action,
                targetStatus = spec.targetStatus,
                targetStepIndex = spec.targetStepIndex,
                existingHandoverDate = snapshot.getString("handoverDate"),
                verifiedPin = enteredPin,
                verificationMethod = verificationMethod
            )
            transaction.update(exchangeRef, updates)

            // Atomically update item availability and activeExchangeId in the same transaction
            if (itemRef != null && itemSnap != null && itemSnap.exists()) {
                if (availabilityTarget == false) {
                    transaction.update(
                        itemRef,
                        mapOf(
                            "isAvailable" to false,
                            "activeExchangeId" to id,
                            "updatedAt" to now
                        )
                    )
                } else if (availabilityTarget == true) {
                    if (action == TransitionAction.CONFIRM_RETURN) {
                        val activeExchangeId = readValidatedActiveLockId(itemSnap)
                        if (signedInUid == ownerUid &&
                            (activeExchangeId.isEmpty() || activeExchangeId == id)
                        ) {
                            transaction.update(
                                itemRef,
                                mapOf(
                                    "isAvailable" to true,
                                    "activeExchangeId" to "",
                                    "updatedAt" to now
                                )
                            )
                        }
                    } else if (action == TransitionAction.CANCEL) {
                        val rawActiveLock = itemSnap.get("activeExchangeId")
                        val holdsLock = rawActiveLock is String && rawActiveLock == id
                        if (signedInUid == borrowerUid &&
                            itemSnap.getBoolean("isAvailable") == false &&
                            holdsLock
                        ) {
                            transaction.update(
                                itemRef,
                                mapOf(
                                    "isAvailable" to true,
                                    "activeExchangeId" to "",
                                    "updatedAt" to now
                                )
                            )
                        }
                    }
                }
            }
            null
        }.addOnSuccessListener {
            synchronized(repoLock) {
                pendingTransitionIds.remove(id)
                updateLocalExchangeCacheLocked(id, action, spec, updatedAtMillis = now)
            }
            updatedServerExchange?.let { updatedExchange ->
                NotificationRepository.publishExchangeNotification(
                    exchange = updatedExchange,
                    newStatus = spec.targetStatus,
                    actorUid = signedInUid
                )
            }
            notifyChanges()
            onComplete?.invoke(true, null)
        }.addOnFailureListener { e ->
            synchronized(repoLock) {
                pendingTransitionIds.remove(id)
            }
            logTransitionFailure(action, id, e)
            val message = mapTransitionFailureMessage(action, e)
            onComplete?.invoke(false, message)
        }
    }

    internal fun mapPermissionDeniedMessage(action: TransitionAction): String {
        return when (action) {
            TransitionAction.ACCEPT ->
                "Permission denied while accepting exchange. The listing may no longer be available, or another exchange may have locked it."
            TransitionAction.CONFIRM_HANDOVER ->
                "Incorrect handover PIN or verification failed."
            TransitionAction.CONFIRM_RETURN ->
                "Permission denied while completing return. Please verify listing ownership and exchange lock state."
            TransitionAction.CANCEL ->
                "Permission denied while cancelling exchange. Verify your participant permissions or listing lock state."
            else ->
                "Permission denied while updating exchange."
        }
    }

    internal fun mapTransitionFailureMessage(action: TransitionAction, error: Throwable): String {
        return if (error is FirebaseFirestoreException && error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            mapPermissionDeniedMessage(action)
        } else {
            error.localizedMessage ?: "Failed to update exchange status"
        }
    }

    /**
     * Reads `activeExchangeId` from [itemSnap] without trimming so whitespace-only values are
     * rejected consistently with Firestore rules, while treating a missing field as unlocked (`""`)
     * and rejecting explicit `null` or non-string lock fields.
     */
    private fun readValidatedActiveLockId(itemSnap: DocumentSnapshot): String {
        if (!itemSnap.contains("activeExchangeId")) {
            return ""
        }
        val rawActiveLock = itemSnap.get("activeExchangeId")
        if (rawActiveLock !is String) {
            throw IllegalStateException("This item's availability lock is in an invalid state")
        }
        return rawActiveLock
    }

    private fun logTransitionFailure(action: TransitionAction, exchangeId: String, error: Throwable) {
        val message = "Failed exchange transition $action for exchange $exchangeId"
        try {
            Log.e(TAG, message, error)
        } catch (_: Throwable) {
            System.err.println("$TAG: $message (${error.javaClass.simpleName}: ${error.message})")
        }
    }

    private fun updateLocalExchangeCacheLocked(
        id: String,
        action: TransitionAction,
        spec: TransitionSpec,
        updatedAtMillis: Long = System.currentTimeMillis()
    ) {
        val handoverValue = if (spec.targetStatus == ExchangeStatus.BORROWED) "Just now" else null

        remoteBorrowMap[id]?.let { (createdAt, item) ->
            remoteBorrowMap[id] = createdAt to applyMilestoneTimestampToLocalExchange(
                item = item.copy(
                    status = spec.targetStatus,
                    currentStepIndex = spec.targetStepIndex,
                    handoverDate = item.handoverDate.ifBlank { handoverValue.orEmpty() },
                    updatedAtMillis = updatedAtMillis
                ),
                action = action,
                nowMillis = updatedAtMillis
            )
        }
        remoteLendMap[id]?.let { (createdAt, item) ->
            remoteLendMap[id] = createdAt to applyMilestoneTimestampToLocalExchange(
                item = item.copy(
                    status = spec.targetStatus,
                    currentStepIndex = spec.targetStepIndex,
                    handoverDate = item.handoverDate.ifBlank { handoverValue.orEmpty() },
                    updatedAtMillis = updatedAtMillis
                ),
                action = action,
                nowMillis = updatedAtMillis
            )
        }

        val currentUid = listeningUid
        if (!currentUid.isNullOrBlank()) {
            rebuildExchangeListLocked(currentUid)
        } else {
            val idx = exchangeList.indexOfFirst { it.id == id }
            if (idx != -1) {
                val item = exchangeList[idx]
                exchangeList[idx] = applyMilestoneTimestampToLocalExchange(
                    item = item.copy(
                        status = spec.targetStatus,
                        currentStepIndex = spec.targetStepIndex,
                        handoverDate = if (handoverValue != null && item.handoverDate.isBlank()) {
                            handoverValue
                        } else {
                            item.handoverDate
                        },
                        updatedAtMillis = updatedAtMillis
                    ),
                    action = action,
                    nowMillis = updatedAtMillis
                )
            }
        }
    }
}
