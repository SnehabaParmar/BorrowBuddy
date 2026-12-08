package com.borrowbuddy.app.model

import android.util.Log
import com.borrowbuddy.app.util.ListingAvailabilityStatus
import com.borrowbuddy.app.util.TimeManagementHelper
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class OwnerListingBadgeStatus(val label: String) {
    AVAILABLE("Available"),
    PAUSED("Paused"),
    UPCOMING("Upcoming"),
    EXPIRED("Availability ended"),
    RESERVED("Reserved"),
    HANDOVER_IN_PROGRESS("Handover in progress"),
    LENT_OUT("Currently lent out")
}

data class OwnerListingUiState(
    val badgeStatus: OwnerListingBadgeStatus,
    val badgeLabel: String,
    val isOwner: Boolean,
    val showToggleControl: Boolean,
    val canToggleAvailability: Boolean,
    val targetIsAvailableOnToggle: Boolean,
    val toggleButtonText: String,
    val toggleDisabledReason: String?
)

/**
 * Central repository managing BorrowBuddy Item Listings in Cloud Firestore.
 *
 * DATA ARCHITECTURE & RULES:
 * 1. Single collection: `items/{itemId}` where Firestore document ID strictly equals `CampusItem.id`.
 * 2. Listing photos are hosted on Cloudinary via HTTPS (`imageUri`, `imageUris`, `imagePublicIds`),
 *    with local fallback handled by [com.borrowbuddy.app.util.ItemPhotoHelper].
 * 3. UID validation: users may only create, update or delete items matching their authenticated UID.
 * 4. Resilient serialization / deserialization with fallback defaults for all CampusItem fields.
 * 5. Shared reference-counted Firestore feed observation for Home and Explore.
 */
object ItemRepository {

    private const val TAG = "ItemRepository"
    const val COLLECTION_ITEMS = "items"

    data class FeedState(
        val items: List<CampusItem> = emptyList(),
        val isLoading: Boolean = false,
        val error: Exception? = null
    )

    internal interface SharedFeedBackend {
        fun attachAllItemsListener(
            onItems: (List<CampusItem>) -> Unit,
            onError: (Exception) -> Unit
        ): ListenerRegistration?
    }

    private val feedLock = Any()
    private val feedObservers = CopyOnWriteArrayList<(FeedState) -> Unit>()

    @Volatile
    private var sharedFeedState = FeedState()

    @Volatile
    private var sharedFeedRegistration: ListenerRegistration? = null

    @Volatile
    private var hasReceivedSnapshot = false

    private val defaultSharedFeedBackend = object : SharedFeedBackend {
        override fun attachAllItemsListener(
            onItems: (List<CampusItem>) -> Unit,
            onError: (Exception) -> Unit
        ): ListenerRegistration? {
            return listenAllItems(
                onUpdate = onItems,
                onError = onError
            )
        }
    }

    // Safe lazy accessors to prevent crashes during JVM unit testing where Firebase is uninitialized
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

    /**
     * Serializes a [CampusItem] to a complete Map suitable for Cloud Firestore storage.
     * Guaranteed to persist all listing metadata fields without omissions.
     * Note: Only valid remote HTTPS Cloudinary URLs are written; local device paths and content:// URIs are sanitized.
     * Enforces a maximum of 3 images per listing.
     */
    fun campusItemToMap(item: CampusItem): Map<String, Any> {
        // Pair each valid remote HTTPS URL with its corresponding public ID (max 3)
        val pairedImages = mutableListOf<Pair<String, String?>>()
        for ((index, rawUrl) in item.imageUris.withIndex()) {
            val trimmedUrl = rawUrl.trim()
            if (trimmedUrl.startsWith("https://", ignoreCase = true)) {
                val matchedPid = item.imagePublicIds.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
                pairedImages.add(trimmedUrl to matchedPid)
                if (pairedImages.size == 3) break
            }
        }

        val validRemoteUris = pairedImages.map { it.first }

        // Primary URL for compatibility with single-image consumers
        val primaryRemoteUri = when {
            validRemoteUris.isNotEmpty() -> validRemoteUris.first()
            item.imageUri.trim().startsWith("https://", ignoreCase = true) -> item.imageUri.trim()
            else -> ""
        }

        // Public IDs aligned to surviving valid remote URLs (max 3)
        val validPublicIds = if (pairedImages.isNotEmpty()) {
            val nonNullPids = pairedImages.mapNotNull { it.second }
            if (nonNullPids.size == validRemoteUris.size) {
                nonNullPids
            } else {
                pairedImages.map { it.second.orEmpty() }.dropLastWhile { it.isEmpty() }
            }
        } else {
            emptyList()
        }

        val normalizedAvailabilityMode = normalizeAvailabilityMode(item.availabilityMode)
        val map = hashMapOf<String, Any>(
            "title" to item.title,
            "description" to item.description,
            "category" to item.category,
            "priceLabel" to item.priceLabel,
            "isFree" to item.isFree,
            "pickupSpot" to item.pickupSpot,
            "ownerName" to item.ownerName,
            "ownerUid" to item.ownerUid,
            "rating" to item.rating,
            "imageUri" to primaryRemoteUri,
            "imageUris" to validRemoteUris,
            "imagePublicIds" to validPublicIds,
            "department" to item.department,
            "condition" to item.condition,
            "maxDuration" to item.maxDuration,
            "securityDeposit" to item.securityDeposit,
            "completedLends" to item.completedLends,
            "ownerCourse" to item.ownerCourse,
            "isAvailable" to item.isAvailable,
            "availabilityMode" to normalizedAvailabilityMode,
            "createdAt" to item.createdAt,
            "updatedAt" to item.updatedAt
        )
        item.pickupLocationId?.trim()?.takeIf { it.isNotEmpty() }?.let { trimmedLocationId ->
            map["pickupLocationId"] = trimmedLocationId
        }
        if (normalizedAvailabilityMode != CampusItem.AVAILABILITY_MODE_MANUAL) {
            item.availableFromMillis?.takeIf { it > 0L }?.let { fromMs ->
                map["availableFromMillis"] = fromMs
            }
            item.availableUntilMillis?.takeIf { it > 0L }?.let { untilMs ->
                map["availableUntilMillis"] = untilMs
            }
        }
        return map
    }

    internal fun normalizeAvailabilityMode(rawMode: String?): String {
        return when (rawMode?.trim()?.uppercase(Locale.US)) {
            CampusItem.AVAILABILITY_MODE_DATE_RANGE -> CampusItem.AVAILABILITY_MODE_DATE_RANGE
            CampusItem.AVAILABILITY_MODE_TIME_WINDOW -> CampusItem.AVAILABILITY_MODE_TIME_WINDOW
            else -> CampusItem.AVAILABILITY_MODE_MANUAL
        }
    }

    /**
     * Parses Firestore numeric, [Timestamp], or [Date] fields into epoch milliseconds.
     */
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

    private fun parsePositiveTimestampMillis(rawValue: Any?): Long? {
        return parseTimestampMillis(rawValue)?.takeIf { it > 0L }
    }

    /**
     * Evaluates a listing's effective [ListingAvailabilityStatus] at [nowMillis],
     * factoring in active exchanges alongside `isAvailable` and scheduled window bounds.
     */
    @JvmOverloads
    fun evaluateAvailability(
        item: CampusItem,
        hasActiveExchange: Boolean = !ExchangeRepository.isItemAvailable(item.id),
        nowMillis: Long = System.currentTimeMillis()
    ): ListingAvailabilityStatus {
        return TimeManagementHelper.evaluateAvailabilityStatus(
            isAvailable = item.isAvailable,
            availabilityMode = item.availabilityMode,
            availableFromMillis = item.availableFromMillis,
            availableUntilMillis = item.availableUntilMillis,
            hasActiveExchange = hasActiveExchange,
            nowMillis = nowMillis
        )
    }

    /**
     * Returns `true` only when [item] resolves to [ListingAvailabilityStatus.AVAILABLE] at [nowMillis].
     */
    @JvmOverloads
    fun isItemBorrowable(
        item: CampusItem,
        hasActiveExchange: Boolean = !ExchangeRepository.isItemAvailable(item.id),
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        return evaluateAvailability(
            item = item,
            hasActiveExchange = hasActiveExchange,
            nowMillis = nowMillis
        ) == ListingAvailabilityStatus.AVAILABLE
    }

    /**
     * Filters [items] down to listings that are currently borrowable at [nowMillis],
     * without mutating the source [CampusItem] instances.
     */
    @JvmOverloads
    fun filterBorrowableItems(
        items: List<CampusItem>,
        nowMillis: Long = System.currentTimeMillis(),
        hasActiveExchangeForItem: (CampusItem) -> Boolean = { !ExchangeRepository.isItemAvailable(it.id) }
    ): List<CampusItem> {
        return items.filter { item ->
            isItemBorrowable(
                item = item,
                hasActiveExchange = hasActiveExchangeForItem(item),
                nowMillis = nowMillis
            )
        }
    }

    /**
     * Deduplicates items by document ID and orders newest-first by [CampusItem.createdAt].
     */
    fun normalizeFeedItems(items: List<CampusItem>): List<CampusItem> {
        return items
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedByDescending { it.createdAt }
    }

    /**
     * Deserializes a raw Map and document ID into a valid [CampusItem].
     * Provides strict defaults for any missing or null fields. Returns null if title is blank.
     * Fully compatible with legacy documents containing only single `imageUri`.
     */
    fun mapToCampusItem(id: String, data: Map<String, Any>?): CampusItem? {
        if (data == null) return null

        val title = (data["title"] as? String)?.trim().orEmpty()
        if (title.isBlank()) return null

        val description = (data["description"] as? String).orEmpty()
        val category = (data["category"] as? String)?.ifBlank { "TECH" } ?: "TECH"
        val priceLabel = (data["priceLabel"] as? String)?.ifBlank { "FREE" } ?: "FREE"
        val isFree = (data["isFree"] as? Boolean) ?: (priceLabel.equals("FREE", ignoreCase = true))
        val pickupSpot = (data["pickupSpot"] as? String)?.ifBlank { "Main Library" } ?: "Main Library"
        val pickupLocationId = (data["pickupLocationId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val ownerName = (data["ownerName"] as? String)?.ifBlank { "Student" } ?: "Student"
        val ownerUid = (data["ownerUid"] as? String).orEmpty()
        val rating = (data["rating"] as? String)?.ifBlank { "★ 5.0" } ?: "★ 5.0"

        // Deserialization & aligned validation of image fields (HTTPS only, max 3)
        val rawImageUri = (data["imageUri"] as? String).orEmpty().trim()
        val sanitizedLegacyUri = if (rawImageUri.startsWith("https://", ignoreCase = true)) rawImageUri else ""

        val rawImageUriList = data["imageUris"] as? List<*>
        val rawPublicIdList = data["imagePublicIds"] as? List<*>
        val pairedImages = mutableListOf<Pair<String, String?>>()
        if (rawImageUriList != null) {
            for ((index, entry) in rawImageUriList.withIndex()) {
                val trimmedUrl = (entry as? String)?.trim().orEmpty()
                if (trimmedUrl.startsWith("https://", ignoreCase = true)) {
                    val matchedPid = (rawPublicIdList?.getOrNull(index) as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    pairedImages.add(trimmedUrl to matchedPid)
                    if (pairedImages.size == 3) break
                }
            }
        }

        // Fallback: If imageUris list is empty but legacy imageUri is a valid HTTPS URL, promote it to imageUris
        val finalImageUris = if (pairedImages.isNotEmpty()) {
            pairedImages.map { it.first }
        } else if (sanitizedLegacyUri.isNotEmpty()) {
            listOf(sanitizedLegacyUri)
        } else {
            emptyList()
        }

        val finalPublicIds = if (pairedImages.isNotEmpty()) {
            val nonNullPids = pairedImages.mapNotNull { it.second }
            if (nonNullPids.size == finalImageUris.size) {
                nonNullPids
            } else {
                pairedImages.map { it.second.orEmpty() }.dropLastWhile { it.isEmpty() }
            }
        } else {
            rawPublicIdList
                ?.mapNotNull { (it as? String)?.trim()?.takeIf { pid -> pid.isNotEmpty() } }
                ?.take(finalImageUris.size)
                .orEmpty()
        }

        val finalPrimaryImageUri = finalImageUris.firstOrNull() ?: sanitizedLegacyUri

        val department = (data["department"] as? String)?.ifBlank { "IMSc.IT" } ?: "IMSc.IT"
        val condition = (data["condition"] as? String)?.ifBlank { "Like New" } ?: "Like New"
        val maxDuration = (data["maxDuration"] as? String)?.ifBlank { "Up to 3 days" } ?: "Up to 3 days"
        val securityDeposit = (data["securityDeposit"] as? String)?.ifBlank { "None" } ?: "None"
        val completedLends = (data["completedLends"] as? Number)?.toInt() ?: 0
        val ownerCourse = (data["ownerCourse"] as? String)?.ifBlank { "IMSc.IT Sem 4" } ?: "IMSc.IT Sem 4"
        val isAvailable = (data["isAvailable"] as? Boolean) ?: true
        val availabilityMode = normalizeAvailabilityMode(data["availabilityMode"] as? String)
        val availableFromMillis = if (availabilityMode == CampusItem.AVAILABILITY_MODE_MANUAL) {
            null
        } else {
            parsePositiveTimestampMillis(data["availableFromMillis"])
        }
        val availableUntilMillis = if (availabilityMode == CampusItem.AVAILABILITY_MODE_MANUAL) {
            null
        } else {
            parsePositiveTimestampMillis(data["availableUntilMillis"])
        }
        val createdAt = parseTimestampMillis(data["createdAt"]) ?: 0L
        val updatedAt = parseTimestampMillis(data["updatedAt"]) ?: createdAt

        return CampusItem(
            id = id,
            title = title,
            description = description,
            category = category,
            priceLabel = priceLabel,
            isFree = isFree,
            pickupSpot = pickupSpot,
            ownerName = ownerName,
            ownerUid = ownerUid,
            rating = rating,
            imageUri = finalPrimaryImageUri,
            imageUris = finalImageUris,
            imagePublicIds = finalPublicIds,
            drawableRes = 0,
            department = department,
            condition = condition,
            maxDuration = maxDuration,
            securityDeposit = securityDeposit,
            completedLends = completedLends,
            ownerCourse = ownerCourse,
            createdAt = createdAt,
            isAvailable = isAvailable,
            updatedAt = updatedAt,
            pickupLocationId = pickupLocationId,
            availabilityMode = availabilityMode,
            availableFromMillis = availableFromMillis,
            availableUntilMillis = availableUntilMillis
        )
    }

    /**
     * Deserializes a Firestore [DocumentSnapshot] into a [CampusItem].
     */
    fun docToCampusItem(doc: DocumentSnapshot): CampusItem? {
        return mapToCampusItem(doc.id, doc.data)
    }

    /**
     * Publishes a new item listing to Firestore `items/{itemId}`.
     * Enforces that current user is authenticated and matches ownerUid.
     * On success, adds the item to [StudentProfileRepository] for immediate UI reactivity.
     */
    fun createItem(item: CampusItem, onComplete: (Boolean, String?) -> Unit) {
        val currentUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
        if (currentUid.isNullOrBlank()) {
            onComplete(false, "Authentication required to publish listings")
            return
        }

        val effectiveUid = if (item.ownerUid.isNotBlank()) item.ownerUid else currentUid
        if (effectiveUid != currentUid) {
            onComplete(false, "Cannot publish listing under another user's identity")
            return
        }

        val fs = firestore
        if (fs == null) {
            onComplete(false, "Firestore service is unavailable")
            return
        }

        val itemId = if (item.id.isNotBlank()) item.id else fs.collection(COLLECTION_ITEMS).document().id
        val preparedItem = item.copy(id = itemId, ownerUid = currentUid)
        val dataMap = campusItemToMap(preparedItem)

        fs.collection(COLLECTION_ITEMS).document(itemId)
            .set(dataMap)
            .addOnSuccessListener {
                val activeUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
                if (activeUid != currentUid) {
                    onComplete(false, "Account switched during publication")
                    return@addOnSuccessListener
                }
                StudentProfileRepository.addCurrentUserItem(preparedItem)
                onComplete(true, null)
            }
            .addOnFailureListener { e ->
                onComplete(false, e.localizedMessage ?: "Failed to save item to Firestore")
            }
    }

    /**
     * Retrieves a single item from Firestore by its document ID.
     */
    fun getItem(itemId: String, onComplete: (CampusItem?, Exception?) -> Unit) {
        if (itemId.isBlank()) {
            onComplete(null, IllegalArgumentException("Invalid item ID"))
            return
        }

        val fs = firestore
        if (fs == null) {
            onComplete(null, IllegalStateException("Firestore unavailable"))
            return
        }

        fs.collection(COLLECTION_ITEMS).document(itemId).get()
            .addOnSuccessListener { doc ->
                if (doc.exists()) {
                    onComplete(docToCampusItem(doc), null)
                } else {
                    onComplete(null, null)
                }
            }
            .addOnFailureListener { e ->
                onComplete(null, e)
            }
    }

    /**
     * Fetches all published items by a specific owner UID.
     */
    fun fetchItemsByOwner(ownerUid: String, onComplete: (List<CampusItem>, Exception?) -> Unit) {
        if (ownerUid.isBlank()) {
            onComplete(emptyList(), null)
            return
        }

        val fs = firestore
        if (fs == null) {
            onComplete(emptyList(), IllegalStateException("Firestore unavailable"))
            return
        }

        fs.collection(COLLECTION_ITEMS)
            .whereEqualTo("ownerUid", ownerUid)
            .get()
            .addOnSuccessListener { snapshot ->
                val items = normalizeFeedItems(snapshot.documents.mapNotNull { docToCampusItem(it) })
                onComplete(items, null)
            }
            .addOnFailureListener { e ->
                onComplete(emptyList(), e)
            }
    }

    /**
     * Fetches all published campus items ordered by creation date descending.
     */
    fun fetchAllItems(onComplete: (List<CampusItem>, Exception?) -> Unit) {
        val fs = firestore
        if (fs == null) {
            onComplete(emptyList(), IllegalStateException("Firestore unavailable"))
            return
        }

        fs.collection(COLLECTION_ITEMS)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .get()
            .addOnSuccessListener { snapshot ->
                val items = normalizeFeedItems(snapshot.documents.mapNotNull { docToCampusItem(it) })
                onComplete(items, null)
            }
            .addOnFailureListener { e ->
                onComplete(emptyList(), e)
            }
    }

    /**
     * Realtime listener for all items in the Firestore `items` collection.
     */
    @JvmOverloads
    fun listenAllItems(
        onUpdate: (List<CampusItem>) -> Unit,
        onError: ((Exception) -> Unit)? = null
    ): ListenerRegistration? {
        val fs = firestore
        if (fs == null) {
            onError?.invoke(IllegalStateException("Firestore unavailable"))
            return null
        }
        return try {
            fs.collection(COLLECTION_ITEMS)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        onError?.invoke(error)
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    val items = normalizeFeedItems(snapshot.documents.mapNotNull { docToCampusItem(it) })
                    onUpdate(items)
                }
        } catch (e: Exception) {
            onError?.invoke(e)
            null
        }
    }

    /**
     * Realtime listener for items published by a specific owner UID.
     */
    @JvmOverloads
    fun listenItemsByOwner(
        ownerUid: String,
        onUpdate: (List<CampusItem>) -> Unit,
        onError: ((Exception) -> Unit)? = null
    ): ListenerRegistration? {
        if (ownerUid.isBlank()) return null
        val fs = firestore
        if (fs == null) {
            onError?.invoke(IllegalStateException("Firestore unavailable"))
            return null
        }
        return try {
            fs.collection(COLLECTION_ITEMS)
                .whereEqualTo("ownerUid", ownerUid)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        onError?.invoke(error)
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    val items = normalizeFeedItems(snapshot.documents.mapNotNull { docToCampusItem(it) })
                    onUpdate(items)
                }
        } catch (e: Exception) {
            onError?.invoke(e)
            null
        }
    }

    /**
     * Observes the shared Firestore campus feed using a single reference-counted listener.
     * Both Home and Explore can subscribe without opening duplicate Firestore listeners.
     */
    fun observeAllItems(observer: (FeedState) -> Unit): ListenerRegistration {
        return observeAllItemsInternal(observer, defaultSharedFeedBackend)
    }

    /**
     * Forces re-attachment of the shared feed listener (e.g., after user taps Retry on error).
     */
    fun refreshSharedFeed() {
        refreshSharedFeedInternal(defaultSharedFeedBackend)
    }

    /**
     * Clears cached shared feed state and detaches the active Firestore listener (for logout/account switch).
     */
    fun clearSession() {
        synchronized(feedLock) {
            sharedFeedRegistration?.remove()
            sharedFeedRegistration = null
            hasReceivedSnapshot = false
            sharedFeedState = FeedState()
        }
        feedObservers.forEach { it.invoke(sharedFeedState) }
    }

    internal fun observeAllItemsForTesting(
        observer: (FeedState) -> Unit,
        backend: SharedFeedBackend
    ): ListenerRegistration = observeAllItemsInternal(observer, backend)

    internal fun refreshSharedFeedForTesting(backend: SharedFeedBackend) {
        refreshSharedFeedInternal(backend)
    }

    internal fun getActiveObserverCountForTesting(): Int = feedObservers.size

    private fun observeAllItemsInternal(
        observer: (FeedState) -> Unit,
        backend: SharedFeedBackend
    ): ListenerRegistration {
        val initialState: FeedState
        synchronized(feedLock) {
            if (!feedObservers.contains(observer)) {
                feedObservers.add(observer)
            }
            if (sharedFeedRegistration == null) {
                startSharedListenerLocked(backend)
            }
            initialState = sharedFeedState
        }
        observer.invoke(initialState)

        return ListenerRegistration {
            synchronized(feedLock) {
                feedObservers.remove(observer)
                if (feedObservers.isEmpty()) {
                    sharedFeedRegistration?.remove()
                    sharedFeedRegistration = null
                }
            }
        }
    }

    private fun refreshSharedFeedInternal(backend: SharedFeedBackend) {
        val stateToEmit: FeedState
        synchronized(feedLock) {
            sharedFeedRegistration?.remove()
            sharedFeedRegistration = null
            if (feedObservers.isNotEmpty()) {
                startSharedListenerLocked(backend)
            } else {
                sharedFeedState = sharedFeedState.copy(isLoading = false, error = null)
            }
            stateToEmit = sharedFeedState
        }
        feedObservers.forEach { it.invoke(stateToEmit) }
    }

    private fun startSharedListenerLocked(backend: SharedFeedBackend) {
        sharedFeedState = sharedFeedState.copy(
            isLoading = !hasReceivedSnapshot,
            error = null
        )
        val reg = backend.attachAllItemsListener(
            onItems = { remoteItems ->
                val normalized = normalizeFeedItems(remoteItems)
                val nextState: FeedState
                synchronized(feedLock) {
                    hasReceivedSnapshot = true
                    nextState = FeedState(
                        items = normalized,
                        isLoading = false,
                        error = null
                    )
                    sharedFeedState = nextState
                }
                feedObservers.forEach { it.invoke(nextState) }
            },
            onError = { e ->
                val nextState: FeedState
                synchronized(feedLock) {
                    nextState = sharedFeedState.copy(
                        isLoading = false,
                        error = e
                    )
                    sharedFeedState = nextState
                }
                feedObservers.forEach { it.invoke(nextState) }
            }
        )
        if (reg == null && sharedFeedState.error == null && !hasReceivedSnapshot) {
            sharedFeedState = sharedFeedState.copy(
                isLoading = false,
                error = IllegalStateException("Firestore unavailable")
            )
        } else {
            sharedFeedRegistration = reg
        }
    }

    /**
     * Resolves the owner management badge and pause/resume UI control state for [item]
     * at [nowMillis] without mutating Firestore or exchange records.
     */
    @JvmOverloads
    fun resolveOwnerListingUiState(
        item: CampusItem,
        currentUid: String?,
        hasActiveExchange: Boolean = !ExchangeRepository.isItemAvailable(item.id),
        activeExchangeStatus: ExchangeStatus? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): OwnerListingUiState {
        val resolvedActiveExchangeStatus = activeExchangeStatus ?: if (hasActiveExchange) {
            ExchangeRepository.getActiveExchangeStatusForItem(item.id, nowMillis)
        } else {
            null
        }
        val status = evaluateAvailability(
            item = item,
            hasActiveExchange = hasActiveExchange,
            nowMillis = nowMillis
        )
        val badgeStatus = when (status) {
            ListingAvailabilityStatus.AVAILABLE -> OwnerListingBadgeStatus.AVAILABLE
            ListingAvailabilityStatus.PAUSED -> OwnerListingBadgeStatus.PAUSED
            ListingAvailabilityStatus.UPCOMING -> OwnerListingBadgeStatus.UPCOMING
            ListingAvailabilityStatus.EXPIRED -> OwnerListingBadgeStatus.EXPIRED
            ListingAvailabilityStatus.LENT_OUT -> when (resolvedActiveExchangeStatus) {
                ExchangeStatus.ACCEPTED -> OwnerListingBadgeStatus.RESERVED
                ExchangeStatus.HANDOVER_PENDING -> OwnerListingBadgeStatus.HANDOVER_IN_PROGRESS
                ExchangeStatus.BORROWED,
                ExchangeStatus.RETURN_PENDING,
                ExchangeStatus.OVERDUE,
                null -> OwnerListingBadgeStatus.LENT_OUT
                else -> OwnerListingBadgeStatus.LENT_OUT
            }
        }
        val cleanUid = currentUid?.trim().orEmpty()
        val isOwner = item.ownerUid.isNotBlank() && cleanUid.isNotBlank() && item.ownerUid == cleanUid
        val canToggle = isOwner && !hasActiveExchange
        val targetIsAvailable = !item.isAvailable
        val toggleButtonText = when {
            !isOwner -> "Owner Only"
            hasActiveExchange -> "Exchange Active"
            item.isAvailable -> "Pause Listing"
            else -> "Resume Listing"
        }
        val disabledReason = when {
            !isOwner -> "Only the listing owner can pause or resume this listing"
            hasActiveExchange -> "Availability cannot be changed while an active exchange is in progress"
            else -> null
        }

        return OwnerListingUiState(
            badgeStatus = badgeStatus,
            badgeLabel = badgeStatus.label,
            isOwner = isOwner,
            showToggleControl = isOwner,
            canToggleAvailability = canToggle,
            targetIsAvailableOnToggle = targetIsAvailable,
            toggleButtonText = toggleButtonText,
            toggleDisabledReason = disabledReason
        )
    }

    /**
     * Pure Kotlin validation guard for owner-initiated pause/resume operations.
     * Returns `null` when allowed, or an explicit error message when blocked.
     */
    @JvmOverloads
    internal fun validateOwnerAvailabilityToggle(
        item: CampusItem,
        actorUid: String?,
        hasActiveExchange: Boolean = !ExchangeRepository.isItemAvailable(item.id)
    ): String? {
        if (item.id.isBlank()) return "Listing ID is invalid"
        val cleanActorUid = actorUid?.trim().orEmpty()
        if (cleanActorUid.isBlank()) return "Authentication required"
        if (item.ownerUid.isBlank() || item.ownerUid != cleanActorUid) {
            return "Only the listing owner can pause or resume this listing"
        }
        if (hasActiveExchange) {
            return "Cannot change availability while an active exchange is in progress"
        }
        return null
    }

    /**
     * Updates an item's `isAvailable` flag for its owner when no active exchange holds it.
     * Preserves all existing exchange records and scheduled window fields (`availableFromMillis`/`availableUntilMillis`).
     */
    @JvmOverloads
    fun updateItemAvailability(
        item: CampusItem,
        isAvailable: Boolean,
        actorUid: String? = null,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val fs = firestore
        val resolvedActorUid = actorUid ?: try {
            auth?.currentUser?.uid
        } catch (_: Exception) {
            null
        } ?: if (fs == null) {
            StudentProfileRepository.getCurrentUserProfileFast().id
        } else {
            null
        }

        val validationError = validateOwnerAvailabilityToggle(
            item = item,
            actorUid = resolvedActorUid,
            hasActiveExchange = !ExchangeRepository.isItemAvailable(item.id)
        )
        if (validationError != null) {
            onComplete(false, validationError)
            return
        }

        if (fs == null) {
            val now = System.currentTimeMillis()
            StudentProfileRepository.updateCurrentUserItemAvailability(item.id, isAvailable, now)
            onComplete(true, null)
            return
        }

        updateItemAvailability(item.id, isAvailable, onComplete)
    }

    /**
     * Updates an item's availability status in Firestore.
     */
    fun updateItemAvailability(itemId: String, isAvailable: Boolean, onComplete: (Boolean, String?) -> Unit) {
        if (itemId.isBlank()) {
            onComplete(false, "Listing ID is invalid")
            return
        }

        val currentUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
        if (currentUid.isNullOrBlank()) {
            onComplete(false, "Authentication required")
            return
        }

        val cachedOwnerItem = StudentProfileRepository.getCurrentUserItems().firstOrNull { it.id == itemId }
        if (cachedOwnerItem != null) {
            val validationError = validateOwnerAvailabilityToggle(
                item = cachedOwnerItem,
                actorUid = currentUid,
                hasActiveExchange = !ExchangeRepository.isItemAvailable(itemId)
            )
            if (validationError != null) {
                onComplete(false, validationError)
                return
            }
        } else if (!ExchangeRepository.isItemAvailable(itemId)) {
            onComplete(false, "Cannot change availability while an active exchange is in progress")
            return
        }

        val fs = firestore
        if (fs == null) {
            onComplete(false, "Firestore unavailable")
            return
        }

        val itemRef = fs.collection(COLLECTION_ITEMS).document(itemId)
        val now = System.currentTimeMillis()

        fs.runTransaction { transaction ->
            val snapshot = transaction.get(itemRef)
            if (!snapshot.exists()) {
                throw IllegalStateException("This listing no longer exists")
            }
            validateOwnerUnlockedServerItem(snapshot, currentUid, actionLabel = "change availability of")

            transaction.update(
                itemRef,
                mapOf(
                    "isAvailable" to isAvailable,
                    "updatedAt" to now
                )
            )
            null
        }.addOnSuccessListener {
            StudentProfileRepository.updateCurrentUserItemAvailability(itemId, isAvailable, now)
            onComplete(true, null)
        }.addOnFailureListener { e ->
            onComplete(
                false,
                mapItemMutationError(
                    action = "update availability",
                    itemId = itemId,
                    error = e,
                    permissionMessage = "Permission denied while updating listing availability. Verify listing ownership or whether an active exchange holds the lock.",
                    fallbackMessage = "Failed to update availability"
                )
            )
        }
    }

    /**
     * Deletes an item document from Firestore after verifying inside a transaction
     * that no active exchange holds the item lock.
     */
    fun deleteItem(itemId: String, onComplete: (Boolean, String?) -> Unit) {
        if (itemId.isBlank()) {
            onComplete(false, "Listing ID is invalid")
            return
        }

        val currentUid = try { auth?.currentUser?.uid } catch (_: Exception) { null }
        if (currentUid.isNullOrBlank()) {
            onComplete(false, "Authentication required")
            return
        }

        val fs = firestore
        if (fs == null) {
            onComplete(false, "Firestore unavailable")
            return
        }

        val itemRef = fs.collection(COLLECTION_ITEMS).document(itemId)
        fs.runTransaction { transaction ->
            val snapshot = transaction.get(itemRef)
            if (!snapshot.exists()) {
                return@runTransaction null
            }
            validateOwnerUnlockedServerItem(snapshot, currentUid, actionLabel = "delete")

            transaction.delete(itemRef)
            null
        }.addOnSuccessListener {
            onComplete(true, null)
        }.addOnFailureListener { e ->
            onComplete(
                false,
                mapItemMutationError(
                    action = "delete listing",
                    itemId = itemId,
                    error = e,
                    permissionMessage = "Permission denied while deleting listing. Verify listing ownership or whether an active exchange holds the lock.",
                    fallbackMessage = "Failed to delete item"
                )
            )
        }
    }

    /**
     * Verifies inside a Firestore transaction that [snapshot] belongs to [actorUid] and holds
     * no active exchange lock (missing or exact empty string, without trimming whitespace) before
     * permitting owner availability changes or deletion.
     */
    private fun validateOwnerUnlockedServerItem(
        snapshot: DocumentSnapshot,
        actorUid: String,
        actionLabel: String
    ) {
        val ownerUid = snapshot.getString("ownerUid").orEmpty().trim()
        if (ownerUid != actorUid) {
            throw IllegalStateException("Only the listing owner can $actionLabel this listing")
        }

        if (snapshot.contains("activeExchangeId")) {
            val rawActiveLock = snapshot.get("activeExchangeId")
            if (rawActiveLock !is String) {
                throw IllegalStateException("Cannot $actionLabel this listing because its exchange lock is invalid")
            }
            if (rawActiveLock.isNotEmpty()) {
                throw IllegalStateException("Cannot $actionLabel this listing while an active exchange is in progress")
            }
        }
    }

    private fun mapItemMutationError(
        action: String,
        itemId: String,
        error: Exception,
        permissionMessage: String,
        fallbackMessage: String
    ): String {
        val logMessage = "Failed to $action for item $itemId"
        try {
            Log.e(TAG, logMessage, error)
        } catch (_: Throwable) {
            System.err.println("$TAG: $logMessage (${error.javaClass.simpleName}: ${error.message})")
        }
        return if (error is FirebaseFirestoreException &&
            error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        ) {
            permissionMessage
        } else {
            error.localizedMessage ?: fallbackMessage
        }
    }
}
