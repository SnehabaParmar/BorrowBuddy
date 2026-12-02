package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.CampusPickupCategory
import com.borrowbuddy.app.model.CampusPickupLocation
import com.borrowbuddy.app.model.LocationVerificationStatus
import com.borrowbuddy.app.util.CampusLocationHelper
import com.borrowbuddy.app.util.CampusLocationResolver
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import org.junit.Assert.*
import org.junit.Test

class CampusLocationResolverTest {

    @Test
    fun resolvesAllDirectoryEntriesFromPickupLocationId() {
        val allDirectoryLocations = CampusPickupLocationDirectory.getAllLocations()
        assertEquals(10, allDirectoryLocations.size)

        allDirectoryLocations.forEach { expected ->
            val item = CampusItem(
                id = "item_${expected.id}",
                title = "Sample Item",
                pickupSpot = expected.name,
                pickupLocationId = expected.id
            )

            val resolved = CampusLocationResolver.resolveUsablePickupLocation(item)
            assertNotNull("Expected ${expected.id} to resolve", resolved)
            assertEquals(expected, resolved)
        }
    }

    @Test
    fun resolutionRejectsNullBlankUnknownUnverifiedAndInvalidIdsWithoutFallback() {
        val invalidIdItems = listOf(
            CampusItem(id = "i1", title = "A", pickupSpot = "IMBA Block", pickupLocationId = null),
            CampusItem(id = "i2", title = "B", pickupSpot = "Main Library", pickupLocationId = ""),
            CampusItem(id = "i3", title = "C", pickupSpot = "Campus Library", pickupLocationId = "   "),
            CampusItem(id = "i4", title = "D", pickupSpot = "NRS Lab", pickupLocationId = "UNKNOWN_GU_SPOT")
        )

        invalidIdItems.forEach { item ->
            assertNull(
                "Expected null for item ${item.id} with id='${item.pickupLocationId}'",
                CampusLocationResolver.resolveUsablePickupLocation(item)
            )
            assertNull(
                "Expected null distance for item ${item.id}",
                CampusLocationResolver.calculateDistanceMeters(item, 23.0365, 72.5480)
            )
        }

        val unverifiedLocation = CampusPickupLocation(
            id = "FUTURE_UNVERIFIED",
            name = "Future Spot",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.0365,
            longitude = 72.5480,
            verificationStatus = LocationVerificationStatus.UNVERIFIED
        )
        assertNull(CampusLocationResolver.calculateDistanceMeters(unverifiedLocation, 23.0365, 72.5480))

        val missingCoordsLocation = CampusPickupLocation(
            id = "FUTURE_MISSING_COORDS",
            name = "Future Missing Coords",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = null,
            longitude = null,
            verificationStatus = LocationVerificationStatus.MAP_ESTIMATED
        )
        assertNull(CampusLocationResolver.calculateDistanceMeters(missingCoordsLocation, 23.0365, 72.5480))
    }

    @Test
    fun distanceCalculationHandlesValidAndInvalidDeviceCoordinates() {
        val ksSchool = CampusPickupLocationDirectory.getLocationById("GU_KS_SCHOOL_MAIN_ENTRANCE")!!
        val centralLib = CampusPickupLocationDirectory.getLocationById("GU_CENTRAL_LIBRARY_MAIN_ENTRANCE")!!

        val itemAtLib = CampusItem(
            id = "lib_item",
            title = "DBMS Book",
            pickupSpot = centralLib.name,
            pickupLocationId = centralLib.id
        )

        // Exact same coordinates -> 0.0 m
        val zeroDistance = CampusLocationResolver.calculateDistanceMeters(
            item = itemAtLib,
            deviceLat = centralLib.latitude,
            deviceLon = centralLib.longitude
        )
        assertNotNull(zeroDistance)
        assertEquals(0.0, zeroDistance!!, 0.0)

        // Known pair: KS School -> Central Library matches CampusLocationHelper.calculateDistanceMeters
        val expectedMeters = CampusLocationHelper.calculateDistanceMeters(
            ksSchool.latitude!!,
            ksSchool.longitude!!,
            centralLib.latitude!!,
            centralLib.longitude!!
        )
        val actualMeters = CampusLocationResolver.calculateDistanceMeters(
            item = itemAtLib,
            deviceLat = ksSchool.latitude,
            deviceLon = ksSchool.longitude
        )
        assertNotNull(actualMeters)
        assertEquals(expectedMeters, actualMeters!!, 1e-6)
        assertTrue(actualMeters in 150.0..250.0)

        // Invalid / missing device coordinates -> null
        val invalidDeviceCoords = listOf(
            null to 72.5480,
            23.0365 to null,
            Double.NaN to 72.5480,
            23.0365 to Double.NaN,
            Double.POSITIVE_INFINITY to 72.5480,
            23.0365 to Double.NEGATIVE_INFINITY,
            95.0 to 72.5480,
            23.0365 to -185.0
        )
        invalidDeviceCoords.forEach { (lat, lon) ->
            assertNull(
                "Expected null distance for device coords ($lat, $lon)",
                CampusLocationResolver.calculateDistanceMeters(itemAtLib, lat, lon)
            )
        }
    }

    @Test
    fun distanceFormattingHandlesMetersKilometersAndNullOrInvalidValues() {
        assertEquals("0 m", CampusLocationResolver.formatDistanceLabel(0.0))
        assertEquals("240 m", CampusLocationResolver.formatDistanceLabel(240.4))
        assertEquals("999 m", CampusLocationResolver.formatDistanceLabel(999.4))
        assertEquals("1.0 km", CampusLocationResolver.formatDistanceLabel(999.6))
        assertEquals("1.0 km", CampusLocationResolver.formatDistanceLabel(1000.0))
        assertEquals("1.2 km", CampusLocationResolver.formatDistanceLabel(1240.0))
        assertEquals("2.5 km", CampusLocationResolver.formatDistanceLabel(2549.0))

        assertNull(CampusLocationResolver.formatDistanceLabel(null))
        assertNull(CampusLocationResolver.formatDistanceLabel(-1.0))
        assertNull(CampusLocationResolver.formatDistanceLabel(Double.NaN))
        assertNull(CampusLocationResolver.formatDistanceLabel(Double.POSITIVE_INFINITY))
        assertNull(CampusLocationResolver.formatDistanceLabel(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun sortItemsByDistanceOrdersClosestFirstAndKeepsUnresolvedItemsLastInOriginalOrder() {
        // Device standing at Gujarat University Main Gate (23.036313, 72.548543)
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        val farRollwala = CampusItem(
            id = "far_rollwala",
            title = "Far Rollwala",
            pickupSpot = "Rollwala Computer Centre",
            pickupLocationId = "GU_ROLLWALA_CC"
        )
        val legacyFirst = CampusItem(
            id = "legacy_1",
            title = "Legacy 1",
            pickupSpot = "Main Library • 2m",
            pickupLocationId = null
        )
        val midLibrary = CampusItem(
            id = "mid_lib",
            title = "Mid Library",
            pickupSpot = "Gujarat University Central Library — Main Entrance",
            pickupLocationId = "GU_CENTRAL_LIBRARY_MAIN_ENTRANCE"
        )
        val unknownIdItem = CampusItem(
            id = "unknown_1",
            title = "Unknown ID Item",
            pickupSpot = "KS School — Main Entrance",
            pickupLocationId = "INVALID_ID"
        )
        val nearestKsSchool = CampusItem(
            id = "near_ks",
            title = "Near KS School",
            pickupSpot = "KS School — Main Entrance",
            pickupLocationId = "GU_KS_SCHOOL_MAIN_ENTRANCE"
        )
        val legacySecond = CampusItem(
            id = "legacy_2",
            title = "Legacy 2",
            pickupSpot = "Unknown Building",
            pickupLocationId = null
        )

        val original = listOf(
            farRollwala,
            legacyFirst,
            midLibrary,
            unknownIdItem,
            nearestKsSchool,
            legacySecond
        )

        val sorted = CampusLocationResolver.sortItemsByDistance(
            items = original,
            deviceLat = mainGate.latitude,
            deviceLon = mainGate.longitude
        )

        assertEquals(
            listOf("near_ks", "mid_lib", "far_rollwala", "legacy_1", "unknown_1", "legacy_2"),
            sorted.map { it.id }
        )

        // Verify original CampusItem.pickupSpot values were never mutated
        assertEquals("Rollwala Computer Centre", farRollwala.pickupSpot)
        assertEquals("Main Library • 2m", legacyFirst.pickupSpot)
        assertEquals("Gujarat University Central Library — Main Entrance", midLibrary.pickupSpot)
        assertEquals("KS School — Main Entrance", nearestKsSchool.pickupSpot)
    }

    @Test
    fun sortItemsByDistancePreservesOriginalOrderWhenDeviceLocationUnavailable() {
        val itemA = CampusItem(id = "a", title = "A", pickupSpot = "Rollwala Computer Centre", pickupLocationId = "GU_ROLLWALA_CC")
        val itemB = CampusItem(id = "b", title = "B", pickupSpot = "Legacy Spot", pickupLocationId = null)
        val itemC = CampusItem(id = "c", title = "C", pickupSpot = "KS School — Main Entrance", pickupLocationId = "GU_KS_SCHOOL_MAIN_ENTRANCE")
        val original = listOf(itemA, itemB, itemC)

        assertEquals(original, CampusLocationResolver.sortItemsByDistance(original, null, null))
        assertEquals(original, CampusLocationResolver.sortItemsByDistance(original, Double.NaN, 72.548))
        assertEquals(original, CampusLocationResolver.sortItemsByDistance(original, 200.0, 72.548))
    }

    @Test
    fun zoneMatchingSupportsAllKeysAndSeparatesDirectoryVsLegacyItems() {
        val libItem = CampusItem(id = "1", title = "Book", pickupSpot = "Gujarat University Central Library — Main Entrance", pickupLocationId = "GU_CENTRAL_LIBRARY_MAIN_ENTRANCE")
        val ksItem = CampusItem(id = "2", title = "Calc", pickupSpot = "KS School — Main Entrance", pickupLocationId = "GU_KS_SCHOOL_MAIN_ENTRANCE")
        val bkOldItem = CampusItem(id = "3", title = "Notes", pickupSpot = "BK School of Business Management — Old Building", pickupLocationId = "GU_BK_SCHOOL_OLD_BLDG")
        val nrsItem = CampusItem(id = "4", title = "Multimeter", pickupSpot = "NRS Lab", pickupLocationId = "GU_NRS_LAB")
        val rollwalaItem = CampusItem(id = "5", title = "Raspberry Pi", pickupSpot = "Rollwala Computer Centre", pickupLocationId = "GU_ROLLWALA_CC")
        val canteenItem = CampusItem(id = "6", title = "Bottle", pickupSpot = "University Canteen — Public Entrance", pickupLocationId = "GU_CANTEEN_PUBLIC_ENTRANCE")
        val clockItem = CampusItem(id = "7", title = "Tripod", pickupSpot = "Clock Building — Accessible Public Meeting Point", pickupLocationId = "GU_CLOCK_BUILDING_MEETING_POINT")
        val gateItem = CampusItem(id = "8", title = "Umbrella", pickupSpot = "Gujarat University — Main Gate", pickupLocationId = "GU_MAIN_GATE")

        // LIB
        assertTrue(CampusLocationResolver.matchesZoneFilter(libItem, "LIB"))
        assertFalse(CampusLocationResolver.matchesZoneFilter(ksItem, "LIB"))

        // IMBA
        assertTrue(CampusLocationResolver.matchesZoneFilter(ksItem, "IMBA"))
        assertTrue(CampusLocationResolver.matchesZoneFilter(bkOldItem, "IMBA"))
        assertFalse(CampusLocationResolver.matchesZoneFilter(nrsItem, "IMBA"))

        // LAB
        assertTrue(CampusLocationResolver.matchesZoneFilter(nrsItem, "LAB"))
        assertTrue(CampusLocationResolver.matchesZoneFilter(rollwalaItem, "LAB"))
        assertFalse(CampusLocationResolver.matchesZoneFilter(libItem, "LAB"))

        // CANTEEN
        assertTrue(CampusLocationResolver.matchesZoneFilter(canteenItem, "CANTEEN"))
        assertTrue(CampusLocationResolver.matchesZoneFilter(clockItem, "CANTEEN"))
        assertFalse(CampusLocationResolver.matchesZoneFilter(gateItem, "CANTEEN"))

        // ALL matches everything, including entries outside the 4 zone chips
        assertTrue(CampusLocationResolver.matchesZoneFilter(gateItem, "ALL"))
        assertFalse(CampusLocationResolver.matchesZoneFilter(gateItem, "UNKNOWN_ZONE"))

        // Legacy fallback ONLY when pickupLocationId is null
        val legacyLib = CampusItem(id = "leg1", title = "Book", pickupSpot = "Main Library • 2m", pickupLocationId = null)
        val legacyScience = CampusItem(id = "leg2", title = "Coat", pickupSpot = "Science Block", pickupLocationId = null)
        val legacyCanteen = CampusItem(id = "leg3", title = "Charger", pickupSpot = "Campus Canteen", pickupLocationId = null)
        val legacyImba = CampusItem(id = "leg4", title = "Casebook", pickupSpot = "IMBA Block", pickupLocationId = null)
        assertTrue(CampusLocationResolver.matchesZoneFilter(legacyLib, "LIB"))
        assertTrue(CampusLocationResolver.matchesZoneFilter(legacyScience, "LAB"))
        assertTrue(CampusLocationResolver.matchesZoneFilter(legacyCanteen, "CANTEEN"))
        assertTrue(CampusLocationResolver.matchesZoneFilter(legacyImba, "IMBA"))

        // Non-null unknown or blank pickupLocationId must NOT silently fall back to legacy pickupSpot matching
        val unknownIdWithLibName = CampusItem(
            id = "bad1",
            title = "Book",
            pickupSpot = "Main Library",
            pickupLocationId = "NON_EXISTENT_ID"
        )
        val blankIdWithLibName = CampusItem(
            id = "bad2",
            title = "Book",
            pickupSpot = "Main Library",
            pickupLocationId = "   "
        )
        assertFalse(CampusLocationResolver.matchesZoneFilter(unknownIdWithLibName, "LIB"))
        assertFalse(CampusLocationResolver.matchesZoneFilter(blankIdWithLibName, "LIB"))
        assertTrue(CampusLocationResolver.matchesZoneFilter(unknownIdWithLibName, "ALL"))

        // Valid pickupLocationId takes precedence over conflicting pickupSpot text
        val idVsSpotConflict = CampusItem(
            id = "conflict",
            title = "Router",
            pickupSpot = "Main Library",
            pickupLocationId = "GU_NRS_LAB"
        )
        assertTrue(CampusLocationResolver.matchesZoneFilter(idVsSpotConflict, "LAB"))
        assertFalse(CampusLocationResolver.matchesZoneFilter(idVsSpotConflict, "LIB"))
    }

    @Test
    fun sanitizePickupSpotForDisplayStripsLegacyDistanceSuffixesAndPreservesFloorDetails() {
        assertEquals("University Canteen", CampusLocationResolver.sanitizePickupSpotForDisplay("University Canteen • 2m"))
        assertEquals("Main Library", CampusLocationResolver.sanitizePickupSpotForDisplay("Main Library • 1.2km"))
        assertEquals("Main Library", CampusLocationResolver.sanitizePickupSpotForDisplay("Main Library • 250m"))
        assertEquals("KS School — Main Entrance", CampusLocationResolver.sanitizePickupSpotForDisplay("KS School — Main Entrance • 240 m"))
        assertEquals("Lab 3", CampusLocationResolver.sanitizePickupSpotForDisplay("Lab 3 • 2m • 5m"))
        assertEquals("Main Library • 2nd Floor", CampusLocationResolver.sanitizePickupSpotForDisplay("Main Library • 2nd Floor"))
        assertEquals("Main Library • 2nd Floor", CampusLocationResolver.sanitizePickupSpotForDisplay("Main Library • 2nd Floor • 2m"))
        assertEquals("", CampusLocationResolver.sanitizePickupSpotForDisplay(null))
        assertEquals("", CampusLocationResolver.sanitizePickupSpotForDisplay("   "))
    }
}
