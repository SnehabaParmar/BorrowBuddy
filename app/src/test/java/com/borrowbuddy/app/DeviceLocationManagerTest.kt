package com.borrowbuddy.app

import com.borrowbuddy.app.util.CampusLocationHelper
import com.borrowbuddy.app.util.DeviceLocationManager
import com.borrowbuddy.app.util.DeviceLocationResult
import com.borrowbuddy.app.util.UnavailableReason
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceLocationManagerTest {

    private class FakeLocationBackend(
        var fineGranted: Boolean = true,
        var coarseGranted: Boolean = true,
        var locationEnabled: Boolean = true,
        var playServicesAvailable: Boolean = true,
        var nowElapsedNanos: Long = 1_000_000_000_000L, // 1000 seconds uptime
        var nowTimeMillis: Long = 1_700_000_000_000L,
        var cachedResult: DeviceLocationManager.LocationSnapshot? = null,
        var cachedError: Exception? = null,
        var freshResult: DeviceLocationManager.LocationSnapshot? = null,
        var freshError: Exception? = null,
        var freshDelayMillis: Long = 0L
    ) : DeviceLocationManager.LocationBackend {

        var lastLocationCalled: Boolean = false
        var currentLocationCalled: Boolean = false
        var requestedPriority: Int? = null
        var tokenCancelled: Boolean = false

        override fun hasFineLocationPermission(): Boolean = fineGranted
        override fun hasCoarseLocationPermission(): Boolean = coarseGranted
        override fun isLocationEnabled(): Boolean = locationEnabled
        override fun isPlayServicesAvailable(): Boolean = playServicesAvailable
        override fun currentElapsedRealtimeNanos(): Long = nowElapsedNanos
        override fun currentTimeMillis(): Long = nowTimeMillis

        override suspend fun getLastLocation(): DeviceLocationManager.LocationSnapshot? {
            lastLocationCalled = true
            cachedError?.let { throw it }
            return cachedResult
        }

        override suspend fun getCurrentLocation(
            priority: Int,
            maxAgeMillis: Long,
            durationMillis: Long
        ): DeviceLocationManager.LocationSnapshot? {
            currentLocationCalled = true
            requestedPriority = priority
            try {
                if (freshDelayMillis > 0L) {
                    delay(freshDelayMillis)
                }
            } catch (ce: CancellationException) {
                tokenCancelled = true
                throw ce
            }
            freshError?.let { throw it }
            return freshResult
        }
    }

    @Test
    fun testResolveLocationPriority_respectsPermissionLevel() {
        assertEquals(
            Priority.PRIORITY_HIGH_ACCURACY,
            DeviceLocationManager.resolveLocationPriority(hasFinePermission = true, hasCoarsePermission = true)
        )
        assertEquals(
            Priority.PRIORITY_HIGH_ACCURACY,
            DeviceLocationManager.resolveLocationPriority(hasFinePermission = true, hasCoarsePermission = false)
        )
        assertEquals(
            Priority.PRIORITY_BALANCED_POWER_ACCURACY,
            DeviceLocationManager.resolveLocationPriority(hasFinePermission = false, hasCoarsePermission = true)
        )
        assertNull(
            DeviceLocationManager.resolveLocationPriority(hasFinePermission = false, hasCoarsePermission = false)
        )
    }

    @Test
    fun testPermissionDenied_returnsPermissionRequiredWithoutFallback() = runBlocking {
        val backend = FakeLocationBackend(fineGranted = false, coarseGranted = false)

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend)

        assertTrue(result is DeviceLocationResult.PermissionRequired)
        assertFalse(backend.lastLocationCalled)
        assertFalse(backend.currentLocationCalled)
    }

    @Test
    fun testCoarseOnlyPermission_usesBalancedPowerAccuracy() = runBlocking {
        val nowNanos = 1_000_000_000_000L
        val nowMillis = 1_700_000_000_000L
        val backend = FakeLocationBackend(
            fineGranted = false,
            coarseGranted = true,
            nowElapsedNanos = nowNanos,
            nowTimeMillis = nowMillis,
            cachedResult = null,
            freshResult = DeviceLocationManager.LocationSnapshot(
                latitude = 23.0411,
                longitude = 72.5512,
                accuracyMeters = 45f,
                timestampMillis = nowMillis,
                elapsedRealtimeNanos = nowNanos
            )
        )

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend)

        assertTrue(result is DeviceLocationResult.Success)
        val success = result as DeviceLocationResult.Success
        assertEquals(23.0411, success.latitude, 1e-6)
        assertEquals(72.5512, success.longitude, 1e-6)
        assertFalse(success.isCached)
        assertEquals(Priority.PRIORITY_BALANCED_POWER_ACCURACY, backend.requestedPriority)
    }

    @Test
    fun testLocationServicesDisabled_returnsDisabled() = runBlocking {
        val backend = FakeLocationBackend(locationEnabled = false)

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend)

        assertTrue(result is DeviceLocationResult.LocationServicesDisabled)
        assertFalse(backend.lastLocationCalled)
        assertFalse(backend.currentLocationCalled)
    }

    @Test
    fun testPlayServicesUnavailable_returnsUnavailable() = runBlocking {
        val backend = FakeLocationBackend(playServicesAvailable = false)

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend)

        assertTrue(result is DeviceLocationResult.Unavailable)
        val unavailable = result as DeviceLocationResult.Unavailable
        assertEquals(UnavailableReason.PLAY_SERVICES_UNAVAILABLE, unavailable.errorType)
    }

    @Test
    fun testFreshCachedLocation_usesElapsedRealtimeAndSkipsFreshRequest() = runBlocking {
        val nowNanos = 1_000_000_000_000L
        val nowMillis = 1_700_000_000_000L
        val thirtySecondsNanos = 30_000L * 1_000_000L

        val backend = FakeLocationBackend(
            nowElapsedNanos = nowNanos,
            nowTimeMillis = nowMillis,
            cachedResult = DeviceLocationManager.LocationSnapshot(
                latitude = 23.0450,
                longitude = 72.5320,
                accuracyMeters = 12f,
                timestampMillis = nowMillis - 30_000L,
                elapsedRealtimeNanos = nowNanos - thirtySecondsNanos
            )
        )

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend, maxCacheAgeMs = 120_000L)

        assertTrue(result is DeviceLocationResult.Success)
        val success = result as DeviceLocationResult.Success
        assertTrue(success.isCached)
        assertEquals(23.0450, success.latitude, 1e-6)
        assertEquals(72.5320, success.longitude, 1e-6)
        assertEquals(12f, success.accuracyMeters, 0.01f)
        assertTrue(backend.lastLocationCalled)
        assertFalse(backend.currentLocationCalled)
    }

    @Test
    fun testStaleCachedLocation_requestsFreshLocationInstead() = runBlocking {
        val nowNanos = 1_000_000_000_000L
        val nowMillis = 1_700_000_000_000L
        val fiveMinutesNanos = 300_000L * 1_000_000L

        val backend = FakeLocationBackend(
            nowElapsedNanos = nowNanos,
            nowTimeMillis = nowMillis,
            cachedResult = DeviceLocationManager.LocationSnapshot(
                latitude = 23.0100,
                longitude = 72.5100,
                accuracyMeters = 20f,
                timestampMillis = nowMillis - 300_000L,
                elapsedRealtimeNanos = nowNanos - fiveMinutesNanos
            ),
            freshResult = DeviceLocationManager.LocationSnapshot(
                latitude = 23.0525,
                longitude = 72.5610,
                accuracyMeters = 8f,
                timestampMillis = nowMillis,
                elapsedRealtimeNanos = nowNanos
            )
        )

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend, maxCacheAgeMs = 120_000L)

        assertTrue(result is DeviceLocationResult.Success)
        val success = result as DeviceLocationResult.Success
        assertFalse(success.isCached)
        assertEquals(23.0525, success.latitude, 1e-6)
        assertEquals(72.5610, success.longitude, 1e-6)
        assertTrue(backend.currentLocationCalled)
        assertEquals(Priority.PRIORITY_HIGH_ACCURACY, backend.requestedPriority)
    }

    @Test
    fun testFreshnessCheck_prefersElapsedRealtimeOverWallClock() {
        val nowNanos = 5_000_000_000_000L
        val nowMillis = 1_700_000_000_000L

        // Elapsed realtime says 3 minutes old (stale for 2-min threshold) even if wall clock matches
        val staleByElapsed = DeviceLocationManager.LocationSnapshot(
            latitude = 23.0,
            longitude = 72.5,
            accuracyMeters = 10f,
            timestampMillis = nowMillis,
            elapsedRealtimeNanos = nowNanos - (180_000L * 1_000_000L)
        )
        assertFalse(
            DeviceLocationManager.isLocationFresh(staleByElapsed, 120_000L, nowNanos, nowMillis)
        )

        // Missing elapsed realtime (0) falls back cleanly to wall-clock time
        val wallClockOnly = DeviceLocationManager.LocationSnapshot(
            latitude = 23.0,
            longitude = 72.5,
            accuracyMeters = 10f,
            timestampMillis = nowMillis - 15_000L,
            elapsedRealtimeNanos = 0L
        )
        assertTrue(
            DeviceLocationManager.isLocationFresh(wallClockOnly, 120_000L, nowNanos, nowMillis)
        )
    }

    @Test
    fun testInvalidCachedCoordinates_rejectedAndFallsBackToFreshWithoutCampusFallback() = runBlocking {
        val nowNanos = 1_000_000_000_000L
        val nowMillis = 1_700_000_000_000L
        val backend = FakeLocationBackend(
            nowElapsedNanos = nowNanos,
            nowTimeMillis = nowMillis,
            cachedResult = DeviceLocationManager.LocationSnapshot(
                latitude = 99.0, // Invalid latitude
                longitude = 72.5,
                accuracyMeters = 5f,
                timestampMillis = nowMillis,
                elapsedRealtimeNanos = nowNanos
            ),
            freshResult = DeviceLocationManager.LocationSnapshot(
                latitude = Double.NaN, // Invalid NaN
                longitude = 72.5,
                accuracyMeters = 5f,
                timestampMillis = nowMillis,
                elapsedRealtimeNanos = nowNanos
            )
        )

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend)

        assertTrue(result is DeviceLocationResult.Unavailable)
        val unavailable = result as DeviceLocationResult.Unavailable
        assertEquals(UnavailableReason.INVALID_COORDINATES, unavailable.errorType)
    }

    @Test
    fun testMissingLocationResults_returnsUnavailableAndNeverCampusCenter() = runBlocking {
        val backend = FakeLocationBackend(
            cachedResult = null,
            freshResult = null
        )

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend)

        assertTrue(result is DeviceLocationResult.Unavailable)
        val unavailable = result as DeviceLocationResult.Unavailable
        assertEquals(UnavailableReason.NO_LOCATION_AVAILABLE, unavailable.errorType)
        // Explicitly ensure no Success result containing CAMPUS_CENTER_LAT/LON was emitted
        assertNotEquals(CampusLocationHelper.CAMPUS_CENTER_LAT, (result as? DeviceLocationResult.Success)?.latitude)
    }

    @Test
    fun testStaleFreshResult_rejectedAsUnavailable() = runBlocking {
        val nowNanos = 1_000_000_000_000L
        val nowMillis = 1_700_000_000_000L
        val staleNanos = 500_000L * 1_000_000L
        val backend = FakeLocationBackend(
            nowElapsedNanos = nowNanos,
            nowTimeMillis = nowMillis,
            cachedResult = null,
            freshResult = DeviceLocationManager.LocationSnapshot(
                latitude = 23.0400,
                longitude = 72.5400,
                accuracyMeters = 10f,
                timestampMillis = nowMillis - 500_000L,
                elapsedRealtimeNanos = nowNanos - staleNanos
            )
        )

        val result = DeviceLocationManager.getCurrentLocationForTesting(backend, maxCacheAgeMs = 120_000L)

        assertTrue(result is DeviceLocationResult.Unavailable)
        assertEquals(UnavailableReason.NO_LOCATION_AVAILABLE, (result as DeviceLocationResult.Unavailable).errorType)
    }

    @Test
    fun testTimeoutHandling_cancelsTokenAndReturnsTimeoutUnavailable() = runBlocking {
        val nowNanos = 1_000_000_000_000L
        val nowMillis = 1_700_000_000_000L
        val backend = FakeLocationBackend(
            nowElapsedNanos = nowNanos,
            nowTimeMillis = nowMillis,
            cachedResult = null,
            freshDelayMillis = 500L,
            freshResult = DeviceLocationManager.LocationSnapshot(
                latitude = 23.0400,
                longitude = 72.5400,
                accuracyMeters = 10f,
                timestampMillis = nowMillis,
                elapsedRealtimeNanos = nowNanos
            )
        )

        val result = DeviceLocationManager.getCurrentLocationForTesting(
            backend = backend,
            timeoutMs = 50L
        )

        assertTrue(result is DeviceLocationResult.Unavailable)
        assertEquals(UnavailableReason.TIMEOUT, (result as DeviceLocationResult.Unavailable).errorType)
        assertTrue(backend.tokenCancelled)
    }

    @Test
    fun testCoroutineCancellation_propagatesAndCancelsUnderlyingToken() = runBlocking {
        val backend = FakeLocationBackend(
            cachedResult = null,
            freshDelayMillis = 1_000L
        )
        var capturedCancellation: CancellationException? = null
        var returnedResult: DeviceLocationResult? = null

        val job = launch {
            try {
                returnedResult = DeviceLocationManager.getCurrentLocationForTesting(
                    backend = backend,
                    timeoutMs = 5_000L
                )
            } catch (ce: CancellationException) {
                capturedCancellation = ce
                throw ce
            }
        }

        delay(40L)
        job.cancelAndJoin()

        assertNull(returnedResult)
        assertTrue(capturedCancellation != null)
        assertTrue(backend.tokenCancelled)
    }
}
