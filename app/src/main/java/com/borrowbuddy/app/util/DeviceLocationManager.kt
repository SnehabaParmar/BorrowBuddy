package com.borrowbuddy.app.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reason classification for [DeviceLocationResult.Unavailable].
 */
enum class UnavailableReason {
    PLAY_SERVICES_UNAVAILABLE,
    TIMEOUT,
    NO_LOCATION_AVAILABLE,
    INVALID_COORDINATES,
    RETRIEVAL_FAILED
}

/**
 * Result of a one-shot foreground device location lookup.
 */
sealed class DeviceLocationResult {
    data class Success(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float,
        val timestampMillis: Long,
        val isCached: Boolean
    ) : DeviceLocationResult()

    object PermissionRequired : DeviceLocationResult()

    object LocationServicesDisabled : DeviceLocationResult()

    data class Unavailable(
        val reason: String,
        val errorType: UnavailableReason = UnavailableReason.NO_LOCATION_AVAILABLE
    ) : DeviceLocationResult()
}

/**
 * Transient, lifecycle-safe, one-shot foreground device location retriever backed by
 * Google Fused Location Provider.
 *
 * PRIVACY & SAFETY GUARANTEES:
 * - One-shot foreground lookups only; no background tracking, continuous updates, or services.
 * - Does not persist device GPS coordinates to Firestore or SharedPreferences.
 * - Never substitutes campus-center or hardcoded campus zone coordinates on failure/denial.
 */
object DeviceLocationManager {

    const val DEFAULT_MAX_CACHE_AGE_MS: Long = 120_000L // 2 minutes
    const val DEFAULT_TIMEOUT_MS: Long = 10_000L        // 10 seconds

    private const val NANOS_PER_MILLISECOND = 1_000_000L

    internal data class LocationSnapshot(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float,
        val timestampMillis: Long,
        val elapsedRealtimeNanos: Long
    )

    internal interface LocationBackend {
        fun hasFineLocationPermission(): Boolean
        fun hasCoarseLocationPermission(): Boolean
        fun isLocationEnabled(): Boolean
        fun isPlayServicesAvailable(): Boolean
        fun currentElapsedRealtimeNanos(): Long
        fun currentTimeMillis(): Long
        suspend fun getLastLocation(): LocationSnapshot?
        suspend fun getCurrentLocation(
            priority: Int,
            maxAgeMillis: Long,
            durationMillis: Long
        ): LocationSnapshot?
    }

    private sealed class FetchOutcome {
        data class Completed(val snapshot: LocationSnapshot?) : FetchOutcome()
    }

    fun hasFineLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasCoarseLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasLocationPermission(context: Context): Boolean {
        return hasFineLocationPermission(context) || hasCoarseLocationPermission(context)
    }

    fun isLocationEnabled(context: Context): Boolean {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return try {
            LocationManagerCompat.isLocationEnabled(locationManager)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Resolves the Fused Location [Priority] from granted permissions, or null if neither
     * fine nor coarse permission is granted.
     */
    internal fun resolveLocationPriority(
        hasFinePermission: Boolean,
        hasCoarsePermission: Boolean
    ): Int? {
        return when {
            hasFinePermission -> Priority.PRIORITY_HIGH_ACCURACY
            hasCoarsePermission -> Priority.PRIORITY_BALANCED_POWER_ACCURACY
            else -> null
        }
    }

    /**
     * Evaluates location freshness preferring monotonic elapsed-realtime nanoseconds when available,
     * falling back to wall-clock milliseconds only if elapsed-realtime nanoseconds are absent (<= 0).
     */
    internal fun isLocationFresh(
        snapshot: LocationSnapshot,
        maxAgeMillis: Long,
        nowElapsedRealtimeNanos: Long,
        nowTimeMillis: Long
    ): Boolean {
        if (maxAgeMillis < 0L) return false

        if (snapshot.elapsedRealtimeNanos > 0L) {
            if (nowElapsedRealtimeNanos < snapshot.elapsedRealtimeNanos) {
                return false
            }
            val ageMillis = (nowElapsedRealtimeNanos - snapshot.elapsedRealtimeNanos) / NANOS_PER_MILLISECOND
            return ageMillis in 0L..maxAgeMillis
        }

        if (snapshot.timestampMillis > 0L && nowTimeMillis >= snapshot.timestampMillis) {
            val ageMillis = nowTimeMillis - snapshot.timestampMillis
            return ageMillis in 0L..maxAgeMillis
        }

        return false
    }

    internal fun isValidSnapshot(snapshot: LocationSnapshot): Boolean {
        return CampusLocationHelper.isValidCoordinates(snapshot.latitude, snapshot.longitude) &&
            snapshot.accuracyMeters.isFinite() &&
            snapshot.accuracyMeters >= 0f
    }

    /**
     * Retrieves the device's current foreground coordinates as a single transient lookup.
     *
     * Accepts either fine or coarse permission, validates that device location services and
     * Google Play Services are available, checks a sufficiently fresh cached fix first, and
     * otherwise requests a fresh fix with cancellation and timeout handling.
     */
    suspend fun getCurrentLocation(
        context: Context,
        maxCacheAgeMs: Long = DEFAULT_MAX_CACHE_AGE_MS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): DeviceLocationResult {
        val appContext = context.applicationContext
        return getCurrentLocationInternal(
            backend = PlayServicesLocationBackend(appContext),
            maxCacheAgeMs = maxCacheAgeMs,
            timeoutMs = timeoutMs
        )
    }

    internal suspend fun getCurrentLocationForTesting(
        backend: LocationBackend,
        maxCacheAgeMs: Long = DEFAULT_MAX_CACHE_AGE_MS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): DeviceLocationResult {
        return getCurrentLocationInternal(
            backend = backend,
            maxCacheAgeMs = maxCacheAgeMs,
            timeoutMs = timeoutMs
        )
    }

    private suspend fun getCurrentLocationInternal(
        backend: LocationBackend,
        maxCacheAgeMs: Long,
        timeoutMs: Long
    ): DeviceLocationResult {
        require(maxCacheAgeMs >= 0L) { "maxCacheAgeMs must be non-negative, got $maxCacheAgeMs" }
        require(timeoutMs > 0L) { "timeoutMs must be greater than 0, got $timeoutMs" }

        val priority = resolveLocationPriority(
            hasFinePermission = backend.hasFineLocationPermission(),
            hasCoarsePermission = backend.hasCoarseLocationPermission()
        ) ?: return DeviceLocationResult.PermissionRequired

        if (!backend.isLocationEnabled()) {
            return DeviceLocationResult.LocationServicesDisabled
        }

        if (!backend.isPlayServicesAvailable()) {
            return DeviceLocationResult.Unavailable(
                reason = "Google Play Services is unavailable for location retrieval",
                errorType = UnavailableReason.PLAY_SERVICES_UNAVAILABLE
            )
        }

        val cachedSnapshot = try {
            withTimeoutOrNull(timeoutMs) {
                backend.getLastLocation()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            return DeviceLocationResult.PermissionRequired
        } catch (_: Exception) {
            null
        }

        if (cachedSnapshot != null &&
            isValidSnapshot(cachedSnapshot) &&
            isLocationFresh(
                snapshot = cachedSnapshot,
                maxAgeMillis = maxCacheAgeMs,
                nowElapsedRealtimeNanos = backend.currentElapsedRealtimeNanos(),
                nowTimeMillis = backend.currentTimeMillis()
            )
        ) {
            return DeviceLocationResult.Success(
                latitude = cachedSnapshot.latitude,
                longitude = cachedSnapshot.longitude,
                accuracyMeters = cachedSnapshot.accuracyMeters,
                timestampMillis = cachedSnapshot.timestampMillis,
                isCached = true
            )
        }

        return try {
            val outcome = withTimeoutOrNull(timeoutMs) {
                val snapshot = backend.getCurrentLocation(
                    priority = priority,
                    maxAgeMillis = maxCacheAgeMs,
                    durationMillis = timeoutMs
                )
                FetchOutcome.Completed(snapshot)
            }

            if (outcome == null) {
                return DeviceLocationResult.Unavailable(
                    reason = "Timed out after ${timeoutMs}ms waiting for device location",
                    errorType = UnavailableReason.TIMEOUT
                )
            }

            val freshSnapshot = (outcome as FetchOutcome.Completed).snapshot
                ?: return DeviceLocationResult.Unavailable(
                    reason = "Device location is currently unavailable",
                    errorType = UnavailableReason.NO_LOCATION_AVAILABLE
                )

            if (!isValidSnapshot(freshSnapshot)) {
                return DeviceLocationResult.Unavailable(
                    reason = "Received invalid device coordinates",
                    errorType = UnavailableReason.INVALID_COORDINATES
                )
            }

            if (!isLocationFresh(
                    snapshot = freshSnapshot,
                    maxAgeMillis = maxCacheAgeMs,
                    nowElapsedRealtimeNanos = backend.currentElapsedRealtimeNanos(),
                    nowTimeMillis = backend.currentTimeMillis()
                )
            ) {
                return DeviceLocationResult.Unavailable(
                    reason = "Retrieved device location is stale",
                    errorType = UnavailableReason.NO_LOCATION_AVAILABLE
                )
            }

            DeviceLocationResult.Success(
                latitude = freshSnapshot.latitude,
                longitude = freshSnapshot.longitude,
                accuracyMeters = freshSnapshot.accuracyMeters,
                timestampMillis = freshSnapshot.timestampMillis,
                isCached = false
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            DeviceLocationResult.PermissionRequired
        } catch (e: Exception) {
            DeviceLocationResult.Unavailable(
                reason = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Failed to retrieve device location",
                errorType = UnavailableReason.RETRIEVAL_FAILED
            )
        }
    }

    private class PlayServicesLocationBackend(
        private val appContext: Context
    ) : LocationBackend {

        private val fusedClient by lazy {
            LocationServices.getFusedLocationProviderClient(appContext)
        }

        override fun hasFineLocationPermission(): Boolean =
            DeviceLocationManager.hasFineLocationPermission(appContext)

        override fun hasCoarseLocationPermission(): Boolean =
            DeviceLocationManager.hasCoarseLocationPermission(appContext)

        override fun isLocationEnabled(): Boolean =
            DeviceLocationManager.isLocationEnabled(appContext)

        override fun isPlayServicesAvailable(): Boolean {
            return try {
                GoogleApiAvailability.getInstance()
                    .isGooglePlayServicesAvailable(appContext) == ConnectionResult.SUCCESS
            } catch (_: Exception) {
                false
            }
        }

        override fun currentElapsedRealtimeNanos(): Long = SystemClock.elapsedRealtimeNanos()

        override fun currentTimeMillis(): Long = System.currentTimeMillis()

        @SuppressLint("MissingPermission")
        override suspend fun getLastLocation(): LocationSnapshot? {
            return fusedClient.lastLocation.awaitCancellable()?.toSnapshot()
        }

        @SuppressLint("MissingPermission")
        override suspend fun getCurrentLocation(
            priority: Int,
            maxAgeMillis: Long,
            durationMillis: Long
        ): LocationSnapshot? {
            val cancellationTokenSource = CancellationTokenSource()
            val request = CurrentLocationRequest.Builder()
                .setPriority(priority)
                .setMaxUpdateAgeMillis(maxAgeMillis)
                .setDurationMillis(durationMillis)
                .build()

            return try {
                fusedClient.getCurrentLocation(request, cancellationTokenSource.token)
                    .awaitCancellable(cancellationTokenSource)
                    ?.toSnapshot()
            } catch (e: CancellationException) {
                cancellationTokenSource.cancel()
                throw e
            }
        }
    }

    private fun Location.toSnapshot(): LocationSnapshot {
        return LocationSnapshot(
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = accuracy,
            timestampMillis = time,
            elapsedRealtimeNanos = elapsedRealtimeNanos
        )
    }

    private suspend fun <T> Task<T>.awaitCancellable(
        cancellationTokenSource: CancellationTokenSource? = null
    ): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            cancellationTokenSource?.cancel()
        }
        addOnSuccessListener { result ->
            if (continuation.isActive) {
                continuation.resume(result)
            }
        }
        addOnFailureListener { exception ->
            if (continuation.isActive) {
                continuation.resumeWithException(exception)
            }
        }
        addOnCanceledListener {
            if (continuation.isActive) {
                continuation.cancel()
            }
        }
    }
}
