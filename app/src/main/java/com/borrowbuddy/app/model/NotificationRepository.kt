package com.borrowbuddy.app.model

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.borrowbuddy.app.ui.ExchangeTimePresenter
import com.borrowbuddy.app.util.ActivityHelper
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object NotificationRepository {

    const val COLLECTION_NOTIFICATIONS = "notifications"

    private const val TAG = "NotificationRepository"
    private const val PREFS_NAME = "borrowbuddy_notifications_prefs"
    private const val KEY_READ_IDS = "read_notification_ids"
    private const val KEY_INITIALIZED = "has_initialized_notifications"

    private val notifLock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val remoteNotifications = mutableListOf<NotificationItem>()
    private val publishedNotificationIds = mutableSetOf<String>()
    private var notificationListenerRegistration: ListenerRegistration? = null
    private var listeningUid: String? = null
    private var lastRemoteUid: String? = null
    private var listenerGeneration: Long = 0L
    private var hasRemoteSessionStarted: Boolean = false

    internal interface NotificationListenBackend {
        fun getCurrentUid(): String?
        fun attachListener(
            uid: String,
            onNotifications: (List<NotificationItem>) -> Unit,
            onError: (Exception) -> Unit
        ): ListenerRegistration?
    }

    private val defaultListenBackend = object : NotificationListenBackend {
        override fun getCurrentUid(): String? = try {
            auth?.currentUser?.uid
        } catch (_: Exception) {
            null
        }

        override fun attachListener(
            uid: String,
            onNotifications: (List<NotificationItem>) -> Unit,
            onError: (Exception) -> Unit
        ): ListenerRegistration? {
            val fs = firestore ?: return null
            return fs.collection(COLLECTION_NOTIFICATIONS)
                .whereEqualTo("recipientUid", uid)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        onError(error)
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    val parsed = snapshot.documents.mapNotNull { docToNotificationItem(it, uid) }
                    onNotifications(parsed)
                }
        }
    }

    internal enum class PublishOutcome {
        SUCCESS,
        ALREADY_EXISTS_IGNORED,
        PERMISSION_DENIED,
        TRANSIENT_ERROR
    }

    internal interface NotificationPublishBackend {
        fun createNotification(
            docId: String,
            payload: Map<String, Any>,
            onComplete: (PublishOutcome, String?, Throwable?) -> Unit
        )
    }

    internal fun classifyPublishErrorCode(
        errorCodeName: String?,
        fallbackExceptionName: String? = null
    ): Pair<PublishOutcome, String> {
        val normalized = errorCodeName?.trim()?.uppercase().orEmpty()
        return when (normalized) {
            "ALREADY_EXISTS" -> PublishOutcome.ALREADY_EXISTS_IGNORED to "ALREADY_EXISTS"
            "PERMISSION_DENIED" -> PublishOutcome.PERMISSION_DENIED to "PERMISSION_DENIED"
            "" -> PublishOutcome.TRANSIENT_ERROR to (fallbackExceptionName?.ifBlank { null } ?: "UNKNOWN")
            else -> PublishOutcome.TRANSIENT_ERROR to normalized
        }
    }

    private val defaultErrorLogger: (String, Throwable?) -> Unit = { message, error ->
        try {
            Log.e(TAG, message, error)
        } catch (_: Throwable) {
            System.err.println("$TAG: $message")
        }
    }

    private val defaultPublishBackend = object : NotificationPublishBackend {
        override fun createNotification(
            docId: String,
            payload: Map<String, Any>,
            onComplete: (PublishOutcome, String?, Throwable?) -> Unit
        ) {
            val fs = firestore
            if (fs == null) {
                onComplete(PublishOutcome.TRANSIENT_ERROR, "FIRESTORE_UNAVAILABLE", null)
                return
            }
            fs.collection(COLLECTION_NOTIFICATIONS).document(docId)
                .set(payload)
                .addOnSuccessListener {
                    onComplete(PublishOutcome.SUCCESS, null, null)
                }
                .addOnFailureListener { e ->
                    val codeName = (e as? FirebaseFirestoreException)?.code?.name
                    val (outcome, errorCode) = classifyPublishErrorCode(codeName, e?.javaClass?.simpleName)
                    onComplete(outcome, errorCode, e)
                }
        }
    }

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

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun getReadIds(context: Context): MutableSet<String> {
        val prefs = getPrefs(context)
        val stored = prefs.getStringSet(KEY_READ_IDS, null)
        return stored?.toMutableSet() ?: mutableSetOf()
    }

    private fun saveReadIds(context: Context, ids: Set<String>) {
        getPrefs(context).edit().putStringSet(KEY_READ_IDS, ids).apply()
        notifyChanges()
    }

    /**
     * Clear user-specific notification preferences, stop Firestore listener, and clear cache on logout.
     */
    fun clearSession(context: Context) {
        synchronized(notifLock) {
            stopListeningLocked()
            hasRemoteSessionStarted = false
            lastRemoteUid = null
            remoteNotifications.clear()
            publishedNotificationIds.clear()
        }
        getPrefs(context).edit().clear().apply()
        notifyChanges()
    }

    internal fun resetPublishCacheForTesting() {
        synchronized(notifLock) {
            publishedNotificationIds.clear()
        }
    }

    private fun stopListeningLocked() {
        listenerGeneration++
        notificationListenerRegistration?.remove()
        notificationListenerRegistration = null
        listeningUid = null
        publishedNotificationIds.clear()
    }

    internal fun hasActiveListenerForTesting(): Boolean = synchronized(notifLock) {
        notificationListenerRegistration != null
    }

    internal fun getListeningUidForTesting(): String? = synchronized(notifLock) {
        listeningUid
    }

    internal fun resetSessionForTesting() {
        synchronized(notifLock) {
            stopListeningLocked()
            hasRemoteSessionStarted = false
            lastRemoteUid = null
            remoteNotifications.clear()
        }
        notifyChanges()
    }

    /**
     * Starts a real-time Firestore listener for notifications addressed to the signed-in student.
     */
    fun startListening() {
        if (firestore == null) return
        startListeningInternal(defaultListenBackend, defaultErrorLogger)
    }

    internal fun startListeningForTesting(
        backend: NotificationListenBackend,
        errorLogger: (String, Throwable?) -> Unit = { _, _ -> }
    ) {
        startListeningInternal(backend, errorLogger)
    }

    private fun startListeningInternal(
        backend: NotificationListenBackend,
        errorLogger: (String, Throwable?) -> Unit
    ) {
        val currentUid = backend.getCurrentUid()
        if (currentUid.isNullOrBlank()) {
            synchronized(notifLock) {
                stopListeningLocked()
            }
            return
        }

        val myGeneration: Long
        synchronized(notifLock) {
            if (listeningUid == currentUid && notificationListenerRegistration != null) {
                return
            }
            val isNewSessionOrAccount = !hasRemoteSessionStarted || lastRemoteUid != currentUid
            stopListeningLocked()
            listeningUid = currentUid
            lastRemoteUid = currentUid
            hasRemoteSessionStarted = true
            if (isNewSessionOrAccount) {
                remoteNotifications.clear()
            }
            myGeneration = listenerGeneration
        }
        notifyChanges()

        val registration = backend.attachListener(
            uid = currentUid,
            onNotifications = { parsed ->
                val normalized = normalizeNotifications(parsed)
                val changed: Boolean
                synchronized(notifLock) {
                    if (listenerGeneration != myGeneration || listeningUid != currentUid) return@attachListener
                    changed = normalized != remoteNotifications
                    if (changed) {
                        remoteNotifications.clear()
                        remoteNotifications.addAll(normalized)
                    }
                }
                if (changed) notifyChanges()
            },
            onError = { error ->
                errorLogger(
                    "Notification snapshot listener failed for uid=$currentUid: ${error.localizedMessage ?: error.javaClass.simpleName}",
                    error
                )
                var regToRemove: ListenerRegistration? = null
                synchronized(notifLock) {
                    if (listenerGeneration != myGeneration || listeningUid != currentUid) return@attachListener
                    listenerGeneration++
                    regToRemove = notificationListenerRegistration
                    notificationListenerRegistration = null
                    listeningUid = null
                }
                regToRemove?.remove()
            }
        )

        var staleRegistration: ListenerRegistration? = null
        synchronized(notifLock) {
            if (listenerGeneration == myGeneration && listeningUid == currentUid) {
                notificationListenerRegistration = registration
            } else {
                staleRegistration = registration
            }
        }
        staleRegistration?.remove()
    }

    /**
     * Deterministic Firestore document ID preventing duplicate notifications for the same exchange transition.
     */
    fun buildNotificationDocumentId(exchangeId: String, status: ExchangeStatus): String {
        val cleanId = exchangeId.trim().replace("/", "_")
        return "notif_${cleanId}_${status.name}"
    }

    /**
     * Deterministic Firestore document ID for the owner-side completion notification so it cannot
     * collide with the borrower-side [ExchangeStatus.COMPLETED] notification.
     */
    fun buildOwnerCompletionNotificationDocumentId(exchangeId: String): String {
        val cleanId = exchangeId.trim().replace("/", "_")
        return "notif_${cleanId}_${ExchangeStatus.COMPLETED.name}_OWNER"
    }

    internal fun parseTimestampMillis(rawValue: Any?): Long? {
        return when (rawValue) {
            is Number -> rawValue.toLong()
            is Timestamp -> rawValue.toDate().time
            is Date -> rawValue.time
            else -> null
        }
    }

    private fun parseNotificationType(rawType: String?): NotificationType {
        val clean = rawType?.trim()?.uppercase().orEmpty()
        return NotificationType.entries.firstOrNull { it.name == clean } ?: NotificationType.EXCHANGE_UPDATE
    }

    private fun parseExchangeType(rawType: String?): ExchangeType? {
        val clean = rawType?.trim()?.uppercase().orEmpty()
        return ExchangeType.entries.firstOrNull { it.name == clean }
    }

    internal fun formatDateDisplay(timestampMillis: Long): String {
        return SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault()).format(Date(timestampMillis))
    }

    /**
     * Builds the Firestore notification payload for an exchange creation or status transition.
     * Returns null when the target recipient cannot be resolved or matches [actorUid].
     */
    fun buildExchangeNotificationPayload(
        exchange: ExchangeItem,
        newStatus: ExchangeStatus,
        actorUid: String,
        timestampMillis: Long = System.currentTimeMillis()
    ): Pair<String, Map<String, Any>>? {
        if (exchange.id.isBlank() || actorUid.isBlank()) return null

        val recipientUid: String
        val type: NotificationType
        val title: String
        val description: String
        val targetCategory: String
        val targetExchangeType: ExchangeType

        when (newStatus) {
            ExchangeStatus.AWAITING_RESPONSE -> {
                recipientUid = exchange.ownerUid
                type = NotificationType.BORROW_REQUEST_RECEIVED
                title = "New Borrow Request"
                description = "${exchange.borrowerName} requested to borrow \"${exchange.title}\""
                targetCategory = "INCOMING"
                targetExchangeType = ExchangeType.LEND
            }
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING -> {
                recipientUid = exchange.borrowerUid
                type = NotificationType.REQUEST_ACCEPTED
                title = "Borrow Request Accepted"
                description = "${exchange.ownerName} accepted your request for \"${exchange.title}\""
                targetCategory = "ACTIVE"
                targetExchangeType = ExchangeType.BORROW
            }
            ExchangeStatus.DECLINED -> {
                recipientUid = exchange.borrowerUid
                type = NotificationType.REQUEST_DECLINED
                title = "Borrow Request Declined"
                description = "${exchange.ownerName} was unable to lend \"${exchange.title}\""
                targetCategory = "HISTORY"
                targetExchangeType = ExchangeType.BORROW
            }
            ExchangeStatus.CANCELLED -> {
                recipientUid = exchange.ownerUid
                type = NotificationType.EXCHANGE_UPDATE
                title = "Lending Request Cancelled"
                description = "${exchange.borrowerName} cancelled request for \"${exchange.title}\""
                targetCategory = "HISTORY"
                targetExchangeType = ExchangeType.LEND
            }
            ExchangeStatus.BORROWED -> {
                val notifyBorrower = actorUid == exchange.ownerUid
                recipientUid = if (notifyBorrower) exchange.borrowerUid else exchange.ownerUid
                type = NotificationType.EXCHANGE_UPDATE
                title = if (notifyBorrower) "Item Collected" else "Handover Confirmed"
                description = if (notifyBorrower) {
                    val timeInfo = ExchangeTimePresenter.buildDisplayInfo(exchange, timestampMillis)
                    val dueDisplay = timeInfo.formattedDueDateTime ?: timeInfo.detailReturnValue
                    if (dueDisplay == "Return time unavailable") {
                        "You collected \"${exchange.title}\" from ${exchange.ownerName}."
                    } else {
                        "You collected \"${exchange.title}\" from ${exchange.ownerName}. Due $dueDisplay"
                    }
                } else {
                    "${exchange.borrowerName} confirmed collection of \"${exchange.title}\""
                }
                targetCategory = "ACTIVE"
                targetExchangeType = if (notifyBorrower) ExchangeType.BORROW else ExchangeType.LEND
            }
            ExchangeStatus.RETURN_PENDING -> {
                recipientUid = exchange.ownerUid
                type = NotificationType.RETURN_UPDATE
                title = "Return Verification Pending"
                description = "${exchange.borrowerName} initiated return for \"${exchange.title}\". Please verify and complete."
                targetCategory = "ACTIVE"
                targetExchangeType = ExchangeType.LEND
            }
            ExchangeStatus.COMPLETED,
            ExchangeStatus.RETURNED -> {
                recipientUid = exchange.borrowerUid
                type = NotificationType.RETURN_UPDATE
                title = "Item Returned Successfully"
                description = "Your return of \"${exchange.title}\" was confirmed by ${exchange.ownerName}"
                targetCategory = "HISTORY"
                targetExchangeType = ExchangeType.BORROW
            }
            ExchangeStatus.OVERDUE -> return null
        }

        if (recipientUid.isBlank() || recipientUid == actorUid) return null

        val docId = buildNotificationDocumentId(exchange.id, newStatus)
        val payload = createNotificationPayloadMap(
            docId = docId,
            exchange = exchange,
            recipientUid = recipientUid,
            senderUid = actorUid,
            type = type,
            title = title,
            description = description,
            targetCategory = targetCategory,
            targetExchangeType = targetExchangeType,
            timestampMillis = timestampMillis
        )
        return docId to payload
    }

    private fun createNotificationPayloadMap(
        docId: String,
        exchange: ExchangeItem,
        recipientUid: String,
        senderUid: String,
        type: NotificationType,
        title: String,
        description: String,
        targetCategory: String,
        targetExchangeType: ExchangeType,
        timestampMillis: Long
    ): Map<String, Any> {
        return hashMapOf(
            "id" to docId,
            "recipientUid" to recipientUid,
            "senderUid" to senderUid,
            "type" to type.name,
            "title" to title,
            "description" to description,
            "dateDisplay" to formatDateDisplay(timestampMillis),
            "category" to exchange.category.ifBlank { "TECH" },
            "exchangeId" to exchange.id,
            "itemId" to exchange.itemId,
            "isRead" to false,
            "targetTab" to 3,
            "targetCategory" to targetCategory,
            "targetExchangeType" to targetExchangeType.name,
            "timestamp" to timestampMillis
        )
    }

    internal fun buildOwnerCompletionNotificationPayload(
        exchange: ExchangeItem,
        actorUid: String,
        timestampMillis: Long = System.currentTimeMillis()
    ): Pair<String, Map<String, Any>>? {
        if (exchange.id.isBlank() || actorUid.isBlank()) return null
        if (exchange.ownerUid.isBlank() || actorUid != exchange.ownerUid) return null
        if (exchange.borrowerUid.isNotBlank() && exchange.ownerUid == exchange.borrowerUid) return null

        val docId = buildOwnerCompletionNotificationDocumentId(exchange.id)
        val payload = createNotificationPayloadMap(
            docId = docId,
            exchange = exchange,
            recipientUid = exchange.ownerUid,
            senderUid = actorUid,
            type = NotificationType.RETURN_UPDATE,
            title = "Lend Completed",
            description = "${exchange.borrowerName} completed borrow for \"${exchange.title}\"",
            targetCategory = "HISTORY",
            targetExchangeType = ExchangeType.LEND,
            timestampMillis = timestampMillis
        )
        return docId to payload
    }

    /**
     * Builds all Firestore notification payloads for an exchange creation or status transition.
     * For [ExchangeStatus.COMPLETED], emits both the borrower completion notification and the
     * owner-side completion notification when triggered by the exchange owner.
     */
    fun buildExchangeNotificationPayloads(
        exchange: ExchangeItem,
        newStatus: ExchangeStatus,
        actorUid: String,
        timestampMillis: Long = System.currentTimeMillis()
    ): List<Pair<String, Map<String, Any>>> {
        val payloads = mutableListOf<Pair<String, Map<String, Any>>>()
        buildExchangeNotificationPayload(exchange, newStatus, actorUid, timestampMillis)?.let {
            payloads.add(it)
        }
        if (newStatus == ExchangeStatus.COMPLETED) {
            buildOwnerCompletionNotificationPayload(exchange, actorUid, timestampMillis)?.let {
                payloads.add(it)
            }
        }
        return payloads
    }

    /**
     * Publishes exchange notification(s) to Firestore `notifications/{docId}` using deterministic IDs.
     * Suppresses duplicate client emissions for the same deterministic ID, treats ALREADY_EXISTS as a
     * harmless duplicate, logs PERMISSION_DENIED errors clearly, and allows retries for transient errors.
     */
    fun publishExchangeNotification(exchange: ExchangeItem, newStatus: ExchangeStatus, actorUid: String) {
        if (firestore == null) return
        publishExchangeNotificationInternal(
            exchange = exchange,
            newStatus = newStatus,
            actorUid = actorUid,
            backend = defaultPublishBackend,
            errorLogger = defaultErrorLogger
        )
    }

    internal fun publishExchangeNotificationForTesting(
        exchange: ExchangeItem,
        newStatus: ExchangeStatus,
        actorUid: String,
        backend: NotificationPublishBackend,
        errorLogger: (String, Throwable?) -> Unit = { _, _ -> }
    ) {
        publishExchangeNotificationInternal(exchange, newStatus, actorUid, backend, errorLogger)
    }

    private fun publishExchangeNotificationInternal(
        exchange: ExchangeItem,
        newStatus: ExchangeStatus,
        actorUid: String,
        backend: NotificationPublishBackend,
        errorLogger: (String, Throwable?) -> Unit
    ) {
        val payloads = buildExchangeNotificationPayloads(exchange, newStatus, actorUid)
        if (payloads.isEmpty()) return

        payloads.forEach { (docId, payload) ->
            val shouldPublish = synchronized(notifLock) {
                publishedNotificationIds.add(docId)
            }
            if (!shouldPublish) return@forEach

            backend.createNotification(docId, payload) { outcome, errorCode, error ->
                when (outcome) {
                    PublishOutcome.SUCCESS,
                    PublishOutcome.ALREADY_EXISTS_IGNORED -> Unit
                    PublishOutcome.PERMISSION_DENIED -> {
                        val codeLabel = errorCode?.takeIf { it.isNotBlank() } ?: "PERMISSION_DENIED"
                        val detail = error?.localizedMessage?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                        errorLogger(
                            "Failed to publish notification: exchangeId=${exchange.id}, notificationId=$docId, code=$codeLabel$detail",
                            error
                        )
                    }
                    PublishOutcome.TRANSIENT_ERROR -> {
                        synchronized(notifLock) {
                            publishedNotificationIds.remove(docId)
                        }
                    }
                }
            }
        }
    }

    fun mapToNotificationItem(
        id: String,
        data: Map<String, Any>?,
        expectedRecipientUid: String? = null
    ): NotificationItem? {
        if (id.isBlank() || data == null) return null

        val recipientUid = (data["recipientUid"] as? String)?.trim().orEmpty()
        if (!expectedRecipientUid.isNullOrBlank() && recipientUid.isNotBlank() && recipientUid != expectedRecipientUid) {
            return null
        }

        val title = (data["title"] as? String)?.trim().orEmpty()
        if (title.isBlank()) return null

        val description = (data["description"] as? String)?.trim().orEmpty()
        val timestamp = parseTimestampMillis(data["timestamp"]) ?: 0L
        val dateDisplay = (data["dateDisplay"] as? String)?.trim()?.ifBlank { null }
            ?: if (timestamp > 0L) formatDateDisplay(timestamp) else "Just now"
        val category = (data["category"] as? String)?.trim()?.ifBlank { null } ?: "TECH"
        val isRead = (data["isRead"] as? Boolean) ?: false
        val targetTab = (data["targetTab"] as? Number)?.toInt() ?: 3
        val targetCategory = (data["targetCategory"] as? String)?.trim()?.ifBlank { null }
        val targetExchangeType = parseExchangeType(data["targetExchangeType"] as? String)

        return NotificationItem(
            id = id,
            type = parseNotificationType(data["type"] as? String),
            title = title,
            description = description,
            dateDisplay = dateDisplay,
            timestamp = timestamp,
            category = category,
            isRead = isRead,
            targetTab = targetTab,
            targetCategory = targetCategory,
            targetExchangeType = targetExchangeType
        )
    }

    fun docToNotificationItem(doc: DocumentSnapshot, expectedRecipientUid: String? = null): NotificationItem? {
        return mapToNotificationItem(doc.id, doc.data, expectedRecipientUid)
    }

    fun normalizeNotifications(notifications: List<NotificationItem>): List<NotificationItem> {
        return notifications
            .filter { it.id.isNotBlank() && it.title.isNotBlank() }
            .distinctBy { it.id }
            .sortedByDescending { it.timestamp }
    }

    /**
     * Returns real-time Firestore notifications when signed in with Firebase,
     * falling back to local derived exchange notifications in offline/JVM test mode.
     */
    fun getNotifications(context: Context): List<NotificationItem> {
        if (isFirebaseAvailable && hasRemoteSessionStarted) {
            return synchronized(notifLock) {
                remoteNotifications.toList()
            }
        }
        return buildLocalExchangeNotifications(context)
    }

    private fun buildLocalExchangeNotifications(context: Context): List<NotificationItem> {
        val prefs = getPrefs(context)
        val readIds = getReadIds(context)
        val isFirstRun = !prefs.getBoolean(KEY_INITIALIZED, false)

        val allExchanges = ExchangeRepository.getAll()
        val notifications = mutableListOf<NotificationItem>()

        for (exchange in allExchanges) {
            val dateStr = ActivityHelper.getActivityDate(exchange)
            val timestamp = ActivityHelper.getActivityTimestampMillis(exchange)

            when (exchange.type) {
                ExchangeType.LEND -> {
                    when (exchange.status) {
                        ExchangeStatus.AWAITING_RESPONSE -> {
                            val id = "notif_lend_req_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.BORROW_REQUEST_RECEIVED,
                                    title = "New Borrow Request",
                                    description = "${exchange.borrowerName} requested to borrow \"${exchange.title}\"",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "INCOMING",
                                    targetExchangeType = ExchangeType.LEND
                                )
                            )
                        }
                        ExchangeStatus.HANDOVER_PENDING -> {
                            val id = "notif_lend_handover_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.EXCHANGE_UPDATE,
                                    title = "Handover Scheduled",
                                    description = "Meet ${exchange.borrowerName} at ${com.borrowbuddy.app.util.CampusLocationResolver.sanitizePickupSpotForDisplay(exchange.pickupSpot)} to hand over \"${exchange.title}\"",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "ACTIVE",
                                    targetExchangeType = ExchangeType.LEND
                                )
                            )
                        }
                        ExchangeStatus.RETURN_PENDING -> {
                            val id = "notif_lend_ret_pending_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.RETURN_UPDATE,
                                    title = "Return Verification Pending",
                                    description = "${exchange.borrowerName} returned \"${exchange.title}\". Please verify and complete.",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "ACTIVE",
                                    targetExchangeType = ExchangeType.LEND
                                )
                            )
                        }
                        ExchangeStatus.COMPLETED -> {
                            val id = "notif_lend_completed_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.RETURN_UPDATE,
                                    title = "Lend Completed",
                                    description = "${exchange.borrowerName} completed borrow for \"${exchange.title}\". Rating updated!",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "HISTORY",
                                    targetExchangeType = ExchangeType.LEND
                                )
                            )
                        }
                        ExchangeStatus.CANCELLED -> {
                            val id = "notif_lend_cancelled_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.EXCHANGE_UPDATE,
                                    title = "Lending Request Cancelled",
                                    description = "${exchange.borrowerName} cancelled request for \"${exchange.title}\"",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "HISTORY",
                                    targetExchangeType = ExchangeType.LEND
                                )
                            )
                        }
                        else -> Unit
                    }
                }
                ExchangeType.BORROW -> {
                    when (exchange.status) {
                        ExchangeStatus.HANDOVER_PENDING,
                        ExchangeStatus.ACCEPTED -> {
                            val id = "notif_borrow_accepted_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.REQUEST_ACCEPTED,
                                    title = "Borrow Request Accepted",
                                    description = "${exchange.ownerName} accepted your request for \"${exchange.title}\"",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "ACTIVE",
                                    targetExchangeType = ExchangeType.BORROW
                                )
                            )
                        }
                        ExchangeStatus.BORROWED -> {
                            val id = "notif_borrow_active_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.EXCHANGE_UPDATE,
                                    title = "Item Collected",
                                    description = "You collected \"${exchange.title}\" from ${exchange.ownerName}. Due ${exchange.expectedReturnDate}",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "ACTIVE",
                                    targetExchangeType = ExchangeType.BORROW
                                )
                            )
                        }
                        ExchangeStatus.DECLINED -> {
                            val id = "notif_borrow_declined_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.REQUEST_DECLINED,
                                    title = "Borrow Request Declined",
                                    description = "${exchange.ownerName} was unable to lend \"${exchange.title}\"",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "HISTORY",
                                    targetExchangeType = ExchangeType.BORROW
                                )
                            )
                        }
                        ExchangeStatus.COMPLETED,
                        ExchangeStatus.RETURNED -> {
                            val id = "notif_borrow_completed_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.RETURN_UPDATE,
                                    title = "Item Returned Successfully",
                                    description = "You returned \"${exchange.title}\" to ${exchange.ownerName}",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "HISTORY",
                                    targetExchangeType = ExchangeType.BORROW
                                )
                            )
                        }
                        ExchangeStatus.CANCELLED -> {
                            val id = "notif_borrow_cancelled_${exchange.id}"
                            notifications.add(
                                NotificationItem(
                                    id = id,
                                    type = NotificationType.EXCHANGE_UPDATE,
                                    title = "Borrow Request Cancelled",
                                    description = "Your borrow request for \"${exchange.title}\" was cancelled",
                                    dateDisplay = dateStr,
                                    timestamp = timestamp,
                                    category = exchange.category,
                                    isRead = readIds.contains(id),
                                    targetTab = 3,
                                    targetCategory = "HISTORY",
                                    targetExchangeType = ExchangeType.BORROW
                                )
                            )
                        }
                        else -> Unit
                    }
                }
            }
        }

        if (isFirstRun) {
            val initialReadIds = mutableSetOf<String>()
            notifications.forEach { notif ->
                if (notif.type == NotificationType.RETURN_UPDATE && notif.title.contains("Completed", ignoreCase = true) ||
                    notif.type == NotificationType.REQUEST_DECLINED ||
                    notif.title.contains("Cancelled", ignoreCase = true)
                ) {
                    initialReadIds.add(notif.id)
                }
            }
            prefs.edit()
                .putBoolean(KEY_INITIALIZED, true)
                .putStringSet(KEY_READ_IDS, initialReadIds)
                .apply()

            return notifications
                .map { it.copy(isRead = initialReadIds.contains(it.id)) }
                .sortedByDescending { it.timestamp }
        }

        return notifications.sortedByDescending { it.timestamp }
    }

    fun markAsRead(context: Context, notificationId: String) {
        if (notificationId.isBlank()) return

        if (isFirebaseAvailable && hasRemoteSessionStarted) {
            val fs = firestore
            var changed = false
            synchronized(notifLock) {
                val idx = remoteNotifications.indexOfFirst { it.id == notificationId }
                if (idx != -1 && !remoteNotifications[idx].isRead) {
                    remoteNotifications[idx] = remoteNotifications[idx].copy(isRead = true)
                    changed = true
                }
            }
            if (changed) notifyChanges()
            fs?.collection(COLLECTION_NOTIFICATIONS)?.document(notificationId)?.update("isRead", true)
            return
        }

        val readIds = getReadIds(context)
        if (readIds.add(notificationId)) {
            saveReadIds(context, readIds)
        }
    }

    fun markAllAsRead(context: Context) {
        if (isFirebaseAvailable && hasRemoteSessionStarted) {
            val fs = firestore
            val unreadIds = mutableListOf<String>()
            synchronized(notifLock) {
                remoteNotifications.forEachIndexed { index, item ->
                    if (!item.isRead) {
                        unreadIds.add(item.id)
                        remoteNotifications[index] = item.copy(isRead = true)
                    }
                }
            }
            if (unreadIds.isNotEmpty()) {
                notifyChanges()
                if (fs != null) {
                    val batch = fs.batch()
                    unreadIds.forEach { id ->
                        batch.update(fs.collection(COLLECTION_NOTIFICATIONS).document(id), "isRead", true)
                    }
                    batch.commit()
                }
            }
            return
        }

        val allNotifs = getNotifications(context)
        val readIds = getReadIds(context)
        var changed = false
        allNotifs.forEach {
            if (readIds.add(it.id)) {
                changed = true
            }
        }
        if (changed) {
            saveReadIds(context, readIds)
        }
    }

    fun getUnreadCount(context: Context): Int {
        return getNotifications(context).count { !it.isRead }
    }
}
