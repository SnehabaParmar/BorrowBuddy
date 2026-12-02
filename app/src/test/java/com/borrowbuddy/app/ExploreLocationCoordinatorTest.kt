package com.borrowbuddy.app

import com.borrowbuddy.app.adapter.TransientDistanceLabelStore
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.ui.ExploreFilterCriteria
import com.borrowbuddy.app.ui.ExploreLocationCoordinator
import com.borrowbuddy.app.ui.ExploreSortOption
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import com.borrowbuddy.app.util.DeviceLocationResult
import com.borrowbuddy.app.util.UnavailableReason
import org.junit.Assert.*
import org.junit.Test

class ExploreLocationCoordinatorTest {

    private fun buildSampleItems(): List<CampusItem> {
        val ksSchool = CampusPickupLocationDirectory.getLocationById("GU_KS_SCHOOL_MAIN_ENTRANCE")!!
        val centralLib = CampusPickupLocationDirectory.getLocationById("GU_CENTRAL_LIBRARY_MAIN_ENTRANCE")!!
        val rollwala = CampusPickupLocationDirectory.getLocationById("GU_ROLLWALA_CC")!!

        return listOf(
            CampusItem(
                id = "rollwala_1m_text",
                title = "Arduino Kit",
                // Conflicting legacy-style 1m suffix must be ignored in favor of real coordinate distance
                pickupSpot = "${rollwala.name} • 1m",
                pickupLocationId = rollwala.id,
                rating = "★ 5.0",
                createdAt = 4000L
            ),
            CampusItem(
                id = "legacy_1",
                title = "Old Physics Book",
                pickupSpot = "Main Library • 2m",
                pickupLocationId = null,
                rating = "★ 4.9",
                createdAt = 3000L
            ),
            CampusItem(
                id = "lib_no_suffix",
                title = "DBMS Book",
                pickupSpot = centralLib.name,
                pickupLocationId = centralLib.id,
                rating = "★ 5.0",
                createdAt = 2000L
            ),
            CampusItem(
                id = "ks_no_suffix",
                title = "Scientific Calculator",
                pickupSpot = ksSchool.name,
                pickupLocationId = ksSchool.id,
                rating = "★ 4.7",
                createdAt = 1000L
            ),
            CampusItem(
                id = "legacy_2",
                title = "Tripod Stand",
                pickupSpot = "Unknown Building • 1m",
                pickupLocationId = null,
                rating = "★ 4.9",
                createdAt = 500L
            )
        )
    }

    @Test
    fun nearestFirstSortsByCoordinateDistancesNotTextSuffixesAndKeepsUnresolvedLast() {
        val items = buildSampleItems()
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        val state = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(sortBy = ExploreSortOption.NEAREST_FIRST),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude
        )

        // From Main Gate: KS School (~53 m) < Central Library (~229 m) < Rollwala (~308 m),
        // despite Rollwala having a "• 1m" suffix in pickupSpot; legacy items stay after in original order.
        assertEquals(
            listOf("ks_no_suffix", "lib_no_suffix", "rollwala_1m_text", "legacy_1", "legacy_2"),
            state.displayedItems.map { it.id }
        )

        // Verify original CampusItem.pickupSpot values remain untouched
        assertEquals("Rollwala Computer Centre • 1m", state.displayedItems.first { it.id == "rollwala_1m_text" }.pickupSpot)
        assertEquals("KS School — Main Entrance", state.displayedItems.first { it.id == "ks_no_suffix" }.pickupSpot)
        assertEquals("Main Library • 2m", state.displayedItems.first { it.id == "legacy_1" }.pickupSpot)
    }

    @Test
    fun nearestFirstPreservesDefaultOrderAndClearsLabelsWhenDeviceLocationUnavailable() {
        val items = buildSampleItems()
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        val activeState = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(sortBy = ExploreSortOption.NEAREST_FIRST),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude
        )
        assertFalse(activeState.mainDistanceLabels.isEmpty())
        assertFalse(activeState.trendingDistanceLabels.isEmpty())

        val unavailableState = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(sortBy = ExploreSortOption.NEAREST_FIRST),
            deviceLat = null,
            deviceLon = null
        )

        assertEquals(items.map { it.id }, unavailableState.displayedItems.map { it.id })
        assertTrue(unavailableState.mainDistanceLabels.isEmpty())
        assertTrue(unavailableState.trendingDistanceLabels.isEmpty())
    }

    @Test
    fun distanceMapsAreComputedAndIsolatedBetweenMainAndTrendingAdapters() {
        val items = buildSampleItems()
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        val filteredState = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "Calculator",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(sortBy = ExploreSortOption.NEAREST_FIRST),
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude
        )

        // Main list filtered down to Calculator (KS School, 4.7 rating); trending shows 5.0/4.9 items
        assertEquals(listOf("ks_no_suffix"), filteredState.displayedItems.map { it.id })
        assertEquals(setOf("ks_no_suffix"), filteredState.mainDistanceLabels.keys)

        assertEquals(
            listOf("rollwala_1m_text", "legacy_1", "lib_no_suffix", "legacy_2"),
            filteredState.trendingItems.map { it.id }
        )
        assertEquals(setOf("rollwala_1m_text", "lib_no_suffix"), filteredState.trendingDistanceLabels.keys)

        // Updating separate adapter label stores prevents cross-contamination or stale keys
        val mainStore = TransientDistanceLabelStore()
        val trendingStore = TransientDistanceLabelStore()

        mainStore.updateLabels(filteredState.mainDistanceLabels, filteredState.displayedItems)
        trendingStore.updateLabels(filteredState.trendingDistanceLabels, filteredState.trendingItems)

        assertEquals(setOf("ks_no_suffix"), mainStore.snapshot().keys)
        assertEquals(setOf("rollwala_1m_text", "lib_no_suffix"), trendingStore.snapshot().keys)

        // Clearing one adapter store does not clear or corrupt the other
        mainStore.updateLabels(emptyMap(), filteredState.displayedItems)
        assertTrue(mainStore.snapshot().isEmpty())
        assertEquals(setOf("rollwala_1m_text", "lib_no_suffix"), trendingStore.snapshot().keys)
    }

    @Test
    fun zoneFilteringUsesDirectoryResolverAndRestrictsLegacyFallbackToNullId() {
        val canteen = CampusPickupLocationDirectory.getLocationById("GU_CANTEEN_PUBLIC_ENTRANCE")!!
        val clock = CampusPickupLocationDirectory.getLocationById("GU_CLOCK_BUILDING_MEETING_POINT")!!
        val items = buildSampleItems() + listOf(
            CampusItem(
                id = "canteen_1",
                title = "Flask",
                pickupSpot = canteen.name,
                pickupLocationId = canteen.id
            ),
            CampusItem(
                id = "clock_1",
                title = "Extension Cord",
                pickupSpot = clock.name,
                pickupLocationId = clock.id
            ),
            CampusItem(
                id = "unknown_with_lib_name",
                title = "Mystery Book",
                pickupSpot = "Main Library",
                pickupLocationId = "UNKNOWN_GU_ID"
            )
        )

        val lib = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(zone = "LIB"),
            deviceLat = null,
            deviceLon = null
        )
        assertEquals(setOf("lib_no_suffix", "legacy_1"), lib.displayedItems.map { it.id }.toSet())

        val imba = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(zone = "IMBA"),
            deviceLat = null,
            deviceLon = null
        )
        assertEquals(listOf("ks_no_suffix"), imba.displayedItems.map { it.id })

        val lab = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(zone = "LAB"),
            deviceLat = null,
            deviceLon = null
        )
        assertEquals(listOf("rollwala_1m_text"), lab.displayedItems.map { it.id })

        val canteenResult = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(zone = "CANTEEN"),
            deviceLat = null,
            deviceLon = null
        )
        assertEquals(setOf("canteen_1", "clock_1"), canteenResult.displayedItems.map { it.id }.toSet())

        // Non-null unknown pickupLocationId ("unknown_with_lib_name") must NOT match "LIB",
        // but must remain visible when zone == "ALL".
        val all = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = items,
            searchQuery = "",
            selectedCategory = null,
            filterCriteria = ExploreFilterCriteria(zone = "ALL"),
            deviceLat = null,
            deviceLon = null
        )
        assertTrue(all.displayedItems.any { it.id == "unknown_with_lib_name" })
    }

    @Test
    fun bannerStateHandlesAllLocationStatusesConsistentWithNearestFirstSort() {
        val success = DeviceLocationResult.Success(
            latitude = 23.036313,
            longitude = 72.548543,
            accuracyMeters = 6.0f,
            timestampMillis = 1_700_000_000_000L,
            isCached = false
        )

        // Banner stays hidden when valid location is active or when sort != NEAREST_FIRST
        assertNull(
            ExploreLocationCoordinator.resolveLocationBannerState(
                sortBy = ExploreSortOption.NEAREST_FIRST,
                result = success,
                hasValidCoordinates = true,
                isPermanentlyDenied = false
            )
        )
        assertNull(
            ExploreLocationCoordinator.resolveLocationBannerState(
                sortBy = ExploreSortOption.RECENTLY_ADDED,
                result = DeviceLocationResult.PermissionRequired,
                hasValidCoordinates = false,
                isPermanentlyDenied = false
            )
        )

        val deniedBanner = ExploreLocationCoordinator.resolveLocationBannerState(
            sortBy = ExploreSortOption.NEAREST_FIRST,
            result = DeviceLocationResult.PermissionRequired,
            hasValidCoordinates = false,
            isPermanentlyDenied = false
        )
        assertEquals("Allow", deniedBanner?.actionLabel)

        val permDeniedBanner = ExploreLocationCoordinator.resolveLocationBannerState(
            sortBy = ExploreSortOption.NEAREST_FIRST,
            result = DeviceLocationResult.PermissionRequired,
            hasValidCoordinates = false,
            isPermanentlyDenied = true
        )
        assertEquals("Open Settings", permDeniedBanner?.actionLabel)

        val disabledBanner = ExploreLocationCoordinator.resolveLocationBannerState(
            sortBy = ExploreSortOption.NEAREST_FIRST,
            result = DeviceLocationResult.LocationServicesDisabled,
            hasValidCoordinates = false,
            isPermanentlyDenied = false
        )
        assertEquals("Location Settings", disabledBanner?.actionLabel)

        val unavailableBanner = ExploreLocationCoordinator.resolveLocationBannerState(
            sortBy = ExploreSortOption.NEAREST_FIRST,
            result = DeviceLocationResult.Unavailable("Timeout", UnavailableReason.TIMEOUT),
            hasValidCoordinates = false,
            isPermanentlyDenied = false
        )
        assertEquals("Retry", unavailableBanner?.actionLabel)
    }
}
