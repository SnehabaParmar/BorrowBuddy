package com.borrowbuddy.app.model

import com.borrowbuddy.app.util.TimeManagementHelper
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import java.util.Date

/**
 * Repository for live peer borrow requests stored in Firestore `campus_requests`.
 */
object CampusRequestRepository {

    const val COLLECTION_CAMPUS_REQUESTS = "campus_requests"
    const val STATE_ACTIVE = "ACTIVE"
    const val STATE_FULFILLED = "FULFILLED"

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

    internal interface RequestWriteBackend {
        fun getCurrentUid(): String?
        fun allocateRequestId(): String?
        fun writeRequest(
            requestId: String,
            data: Map<String, Any>,
            onSuccess: () -> Unit,
            onFailure: (Exception) -> Unit
        )
    }

    private val defaultWriteBackend = object : RequestWriteBackend {
        override fun getCurrentUid(): String? = try {
            auth?.currentUser?.uid
        } catch (_: Exception) {
            null
        }

        override fun allocateRequestId(): String? {
            return firestore?.collection(COLLECTION_CAMPUS_REQUESTS)?.document()?.id
        }

        override fun writeRequest(
            requestId: String,
            data: Map<String, Any>,
            onSuccess: () -> Unit,
            onFailure: (Exception) -> Unit
        ) {
            val fs = firestore
            if (fs == null) {
                onFailure(IllegalStateException("Firestore unavailable"))
                return
            }
            fs.collection(COLLECTION_CAMPUS_REQUESTS)
                .document(requestId)
                .set(data)
                .addOnSuccessListener { onSuccess() }
                .addOnFailureListener { e -> onFailure(e) }
        }
    }

    fun requestToMap(request: GlanceRequest, uid: String): Map<String, Any> {
        return hashMapOf(
            "id" to request.id,
            "name" to request.name,
            "userName" to request.name,
            "location" to request.location,
            "item" to request.item,
            "avatarLetter" to request.avatarLetter,
            "description" to request.description,
            "category" to request.category,
            "quantity" to request.quantity.coerceAtLeast(1),
            "neededBy" to request.neededBy.ifBlank { "ASAP" },
            "expirationHours" to request.expirationHours.coerceAtLeast(1),
            "state" to STATE_ACTIVE,
            "uid" to uid,
            "createdAt" to request.createdAt
        )
    }

    /**
     * Validates authentication and writes a new campus request to Firestore `campus_requests/{requestId}`.
     */
    fun createRequest(
        request: GlanceRequest,
        onComplete: (Boolean, GlanceRequest?, String?) -> Unit
    ) {
        createRequestInternal(request, defaultWriteBackend, onComplete)
    }

    internal fun createRequestForTesting(
        request: GlanceRequest,
        backend: RequestWriteBackend,
        onComplete: (Boolean, GlanceRequest?, String?) -> Unit
    ) {
        createRequestInternal(request, backend, onComplete)
    }

    private fun createRequestInternal(
        request: GlanceRequest,
        backend: RequestWriteBackend,
        onComplete: (Boolean, GlanceRequest?, String?) -> Unit
    ) {
        val currentUid = backend.getCurrentUid()?.trim().orEmpty()
        if (currentUid.isBlank()) {
            onComplete(false, null, "Please sign in to broadcast a request")
            return
        }
        if (request.requesterUid.isNotBlank() && request.requesterUid != currentUid) {
            onComplete(false, null, "Cannot submit a request under another user's identity")
            return
        }
        if (request.item.isBlank() || request.location.isBlank()) {
            onComplete(false, null, "Please provide both item name and location")
            return
        }

        val requestId = request.id.trim().ifBlank { backend.allocateRequestId().orEmpty() }
        if (requestId.isBlank()) {
            onComplete(false, null, "Firestore service is unavailable")
            return
        }

        val prepared = request.copy(
            id = requestId,
            state = STATE_ACTIVE,
            requesterUid = currentUid
        )
        val payload = requestToMap(prepared, currentUid)
        backend.writeRequest(
            requestId = requestId,
            data = payload,
            onSuccess = {
                val activeUid = backend.getCurrentUid()?.trim().orEmpty()
                if (activeUid != currentUid) {
                    onComplete(false, null, "Account changed while broadcasting request")
                } else {
                    onComplete(true, prepared, null)
                }
            },
            onFailure = { e ->
                onComplete(false, null, e.localizedMessage ?: "Failed to broadcast request")
            }
        )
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

    internal fun parseQuantity(rawValue: Any?): Int {
        return when (rawValue) {
            is Number -> rawValue.toInt().coerceAtLeast(1)
            is String -> rawValue.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
            else -> 1
        }
    }

    fun mapToGlanceRequest(id: String, data: Map<String, Any>?): GlanceRequest? {
        if (id.isBlank() || data == null) return null

        val item = (data["item"] as? String)?.trim().orEmpty()
        if (item.isBlank()) return null

        val name = (data["name"] as? String)?.trim()?.ifBlank { null }
            ?: (data["userName"] as? String)?.trim()?.ifBlank { null }
            ?: "Student"

        val location = (data["location"] as? String)?.trim()?.ifBlank { null }
            ?: "Main Library"

        val avatarLetter = (data["avatarLetter"] as? String)?.trim()?.ifBlank { null }
            ?: name.firstOrNull()?.uppercase()
            ?: "S"

        val description = (data["description"] as? String)?.trim().orEmpty()
        val category = (data["category"] as? String)?.trim().orEmpty()
        val quantity = parseQuantity(data["quantity"])
        val neededBy = (data["neededBy"] as? String)?.trim()?.ifBlank { null } ?: "ASAP"
        val expirationHours = (data["expirationHours"] as? Number)?.toInt()?.coerceAtLeast(1) ?: 24
        val state = (data["state"] as? String)?.trim()?.ifBlank { null } ?: STATE_ACTIVE
        val createdAt = parseTimestampMillis(data["createdAt"]) ?: 0L
        val requesterUid = (data["uid"] as? String)?.trim()?.ifBlank { null }
            ?: (data["requesterUid"] as? String)?.trim().orEmpty()

        return GlanceRequest(
            id = id,
            name = name,
            location = location,
            item = item,
            avatarLetter = avatarLetter,
            description = description,
            category = category,
            quantity = quantity,
            neededBy = neededBy,
            expirationHours = expirationHours,
            state = state,
            createdAt = createdAt,
            requesterUid = requesterUid
        )
    }

    fun docToGlanceRequest(doc: DocumentSnapshot): GlanceRequest? {
        return mapToGlanceRequest(doc.id, doc.data)
    }

    /**
     * Calculates the epoch-millisecond expiration timestamp for [request] using
     * [TimeManagementHelper.calculateExpirationTimestampMillis].
     *
     * Returns `null` when [GlanceRequest.createdAt] is invalid (`<= 0`), [GlanceRequest.expirationHours]
     * is non-positive, or addition overflows `Long.MAX_VALUE`.
     */
    fun calculateExpirationTimestampMillis(request: GlanceRequest): Long? {
        return TimeManagementHelper.calculateExpirationTimestampMillis(
            createdAtMillis = request.createdAt,
            expirationHours = request.expirationHours
        )
    }

    /**
     * Returns `true` when [request] has reached or passed its expiration timestamp at [nowMillis].
     *
     * Legacy or malformed requests with non-positive `createdAt` or `expirationHours` return `false`
     * safely so records lacking valid timestamps do not unexpectedly disappear.
     */
    @JvmOverloads
    fun isRequestExpired(
        request: GlanceRequest,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (request.createdAt <= 0L || request.expirationHours <= 0 || nowMillis < 0L) {
            return false
        }
        return TimeManagementHelper.isExpired(
            createdAtMillis = request.createdAt,
            expirationHours = request.expirationHours,
            nowMillis = nowMillis
        )
    }

    /**
     * Returns `true` when [request] has valid ID/item fields, `ACTIVE` state, and has not expired
     * at [nowMillis].
     */
    @JvmOverloads
    fun isRequestActive(
        request: GlanceRequest,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        return request.id.isNotBlank() &&
            request.item.isNotBlank() &&
            request.state.equals(STATE_ACTIVE, ignoreCase = true) &&
            !isRequestExpired(request, nowMillis)
    }

    /**
     * Returns a compact remaining-validity label such as `"Expires in 5h"` or `"Expires in 30m"`
     * when [request] is active and unexpired with valid timestamps, or `null` when missing
     * timestamps, inactive, or already expired (never returning negative countdowns).
     */
    @JvmOverloads
    fun formatRemainingValidity(
        request: GlanceRequest,
        nowMillis: Long = System.currentTimeMillis()
    ): String? {
        if (!request.state.equals(STATE_ACTIVE, ignoreCase = true)) return null
        val expiresAtMillis = calculateExpirationTimestampMillis(request) ?: return null
        if (nowMillis < 0L || TimeManagementHelper.hasDeadlinePassed(expiresAtMillis, nowMillis)) {
            return null
        }
        return TimeManagementHelper.formatExpiresInStatus(expiresAtMillis, nowMillis)
            ?.takeUnless { it == "Expired" }
    }

    /**
     * Keeps only active, non-expired requests at [nowMillis], deduplicates by ID, and orders
     * newest-first by [GlanceRequest.createdAt].
     */
    @JvmOverloads
    fun normalizeActiveRequests(
        requests: List<GlanceRequest>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<GlanceRequest> {
        return requests
            .filter { isRequestActive(it, nowMillis) }
            .distinctBy { it.id }
            .sortedByDescending { it.createdAt }
    }

    /**
     * Inserts or updates an incoming active, non-expired request at the top of the feed without
     * reintroducing expired requests or creating duplicates.
     */
    @JvmOverloads
    fun upsertActiveRequest(
        current: List<GlanceRequest>,
        incoming: GlanceRequest,
        nowMillis: Long = System.currentTimeMillis()
    ): List<GlanceRequest> {
        if (!isRequestActive(incoming, nowMillis)) {
            return normalizeActiveRequests(current, nowMillis)
        }
        val withoutDuplicate = current.filterNot { it.id == incoming.id }
        return normalizeActiveRequests(listOf(incoming) + withoutDuplicate, nowMillis)
    }

    @JvmOverloads
    fun listenActiveRequests(
        onUpdate: (List<GlanceRequest>) -> Unit,
        onError: ((Exception) -> Unit)? = null
    ): ListenerRegistration? {
        val fs = firestore
        if (fs == null) {
            onError?.invoke(IllegalStateException("Firestore unavailable"))
            return null
        }

        return try {
            fs.collection(COLLECTION_CAMPUS_REQUESTS)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        onError?.invoke(error)
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    val requests = normalizeActiveRequests(
                        snapshot.documents.mapNotNull { docToGlanceRequest(it) }
                    )
                    onUpdate(requests)
                }
        } catch (e: Exception) {
            onError?.invoke(e)
            null
        }
    }

    /**
     * Persists request fulfillment when the authenticated user is the original requester.
     */
    fun markRequestFulfilled(request: GlanceRequest) {
        val fs = firestore ?: return
        val currentUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
        if (currentUid.isNullOrBlank() || request.id.isBlank() || request.requesterUid != currentUid) {
            return
        }

        fs.collection(COLLECTION_CAMPUS_REQUESTS)
            .document(request.id)
            .set(mapOf("state" to STATE_FULFILLED), SetOptions.merge())
    }
}
