package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.ui.FilterCriteria
import com.borrowbuddy.app.ui.HomeLocationCoordinator
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import com.borrowbuddy.app.util.DeviceLocationResult
import com.borrowbuddy.app.util.UnavailableReason
import org.junit.Assert.*
import org.junit.Test

class HomeLocationCoordinatorTest {

    private fun buildSampleItems(): List<CampusItem> {
        val ksSchool = CampusPickupLocationDirectory.getLocationById("GU_KS_SCHOOL_MAIN_ENTRANCE")!!
        val centralLib = CampusPickupLocationDirectory.getLocationById("GU_CENTRAL_LIBRARY_MAIN_ENTRANCE")!!
        val rollwala = CampusPickupLocationDirectory.getLocationById("GU_ROLLWALA_CC")!!

        return listOf(
            CampusItem(
                id = "rollwala_1",
                title = "Arduino Kit",
                pickupSpot = rollwala.name,
                pickupLocationId = rollwala.id,
                createdAt = 4000L
            ),
            CampusItem(
                id = "legacy_1",
                title = "Old Physics Book",
                pickupSpot = "Main Library • 2m",
                pickupLocationId = null,
                createdAt = 3000L
            ),
            CampusItem(
                id = "lib_1",
                title = "DBMS Book",
                pickupSpot = centralLib.name,
                pickupLocationId = centralLib.id,
                createdAt = 2000L
            ),
            CampusItem(
                id = "ks_1",
                title = "Scientific Calculator",
                pickupSpot = ksSchool.name,
                pickupLocationId = ksSchool.id,
                createdAt = 1000L
            ),
            CampusItem(
                id = "legacy_2",
                title = "Lab Apron",
                pickupSpot = "Unknown Building",
                pickupLocationId = null,
                createdAt = 500L
            )
        )
    }

    @Test
    fun missingDeviceLocationUsesNoCampusCentreFallbackPreservesOrderAndShowsLegacyItems() {
        val items = buildSampleItems()
        val state = HomeLocationCoordinator.computeDisplayState(
            allItems = items,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(),
            deviceLat = null,
            deviceLon = null
        )

        // All items including legacy items stay visible in original default order
        assertEquals(items.map { it.id }, state.displayedItems.map { it.id })
        // Zero fabricated distances when device location is missing
        assertTrue(state.distanceLabels.isEmpty())
    }

    @Test
    fun validDeviceLocationComputesDistanceLabelsSortsClosestFirstAndPreservesPickupSpots() {
        val items = buildSampleItems()
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        val state = HomeLocationCoordinator.computeDisplayState(
            allItems = items,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude
        )

        // Resolved items closest-first from Main Gate, followed by legacy items in original relative order
        assertEquals(
            listOf("ks_1", "lib_1", "rollwala_1", "legacy_1", "legacy_2"),
            state.displayedItems.map { it.id }
        )

        // Distance labels computed strictly for resolved directory items, never legacy items
        assertTrue(state.distanceLabels.containsKey("ks_1"))
        assertTrue(state.distanceLabels.containsKey("lib_1"))
        assertTrue(state.distanceLabels.containsKey("rollwala_1"))
        assertFalse(state.distanceLabels.containsKey("legacy_1"))
        assertFalse(state.distanceLabels.containsKey("legacy_2"))
        assertTrue(state.distanceLabels["ks_1"]!!.endsWith(" m"))

        // Original pickupSpot strings on CampusItem remain untouched
        assertEquals("KS School — Main Entrance", state.displayedItems.first { it.id == "ks_1" }.pickupSpot)
        assertEquals("Main Library • 2m", state.displayedItems.first { it.id == "legacy_1" }.pickupSpot)
        assertEquals("Unknown Building", state.displayedItems.first { it.id == "legacy_2" }.pickupSpot)
    }

    @Test
    fun losingDeviceLocationClearsDistanceLabelsAndRestoresDefaultOrder() {
        val items = buildSampleItems()
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        val activeState = HomeLocationCoordinator.computeDisplayState(
            allItems = items,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude
        )
        assertEquals(3, activeState.distanceLabels.size)

        val clearedState = HomeLocationCoordinator.computeDisplayState(
            allItems = items,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(),
            deviceLat = null,
            deviceLon = null
        )
        assertTrue(clearedState.distanceLabels.isEmpty())
        assertEquals(items.map { it.id }, clearedState.displayedItems.map { it.id })
    }

    @Test
    fun zoneFilteringUsesCampusLocationResolverAndDoesNotTreatUnknownIdAsLegacy() {
        val items = buildSampleItems() + CampusItem(
            id = "bad_unknown",
            title = "Mystery Adapter",
            pickupSpot = "Main Library",
            pickupLocationId = "NON_EXISTENT_ID"
        )

        val libFiltered = HomeLocationCoordinator.computeDisplayState(
            allItems = items,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(zone = "LIB"),
            deviceLat = null,
            deviceLon = null
        )
        assertEquals(setOf("legacy_1", "lib_1"), libFiltered.displayedItems.map { it.id }.toSet())

        val labFiltered = HomeLocationCoordinator.computeDisplayState(
            allItems = items,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(zone = "LAB"),
            deviceLat = null,
            deviceLon = null
        )
        assertEquals(listOf("rollwala_1"), labFiltered.displayedItems.map { it.id })

        val imbaFiltered = HomeLocationCoordinator.computeDisplayState(
            allItems = items,
            query = "",
            selectedCategory = null,
            filterCriteria = FilterCriteria(zone = "IMBA"),
            deviceLat = null,
            deviceLon = null
        )
        assertEquals(listOf("ks_1"), imbaFiltered.displayedItems.map { it.id })
    }

    @Test
    fun bannerStateReflectsAllDeviceLocationOutcomes() {
        val success = DeviceLocationResult.Success(
            latitude = 23.036313,
            longitude = 72.548543,
            accuracyMeters = 8.0f,
            timestampMillis = 1_700_000_000_000L,
            isCached = false
        )
        assertNull(
            HomeLocationCoordinator.resolveLocationBannerState(
                result = success,
                hasValidCoordinates = true,
                isPermanentlyDenied = false
            )
        )

        val denied = HomeLocationCoordinator.resolveLocationBannerState(
            result = DeviceLocationResult.PermissionRequired,
            hasValidCoordinates = false,
            isPermanentlyDenied = false
        )
        assertNotNull(denied)
        assertEquals("Allow", denied?.actionLabel)

        val permDenied = HomeLocationCoordinator.resolveLocationBannerState(
            result = DeviceLocationResult.PermissionRequired,
            hasValidCoordinates = false,
            isPermanentlyDenied = true
        )
        assertNotNull(permDenied)
        assertEquals("Open Settings", permDenied?.actionLabel)
        assertTrue(permDenied!!.message.contains("App Settings", ignoreCase = true))

        val gpsDisabled = HomeLocationCoordinator.resolveLocationBannerState(
            result = DeviceLocationResult.LocationServicesDisabled,
            hasValidCoordinates = false,
            isPermanentlyDenied = false
        )
        assertNotNull(gpsDisabled)
        assertEquals("Location Settings", gpsDisabled?.actionLabel)

        val unavailable = HomeLocationCoordinator.resolveLocationBannerState(
            result = DeviceLocationResult.Unavailable("Timeout", UnavailableReason.TIMEOUT),
            hasValidCoordinates = false,
            isPermanentlyDenied = false
        )
        assertNotNull(unavailable)
        assertEquals("Retry", unavailable?.actionLabel)
    }
}
