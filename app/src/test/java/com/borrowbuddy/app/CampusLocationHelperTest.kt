package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.util.CampusLocationHelper
import org.junit.Assert.*
import org.junit.Test

class CampusLocationHelperTest {

    @Test
    fun testCampusZonesAreDefined() {
        assertTrue("Campus zones list should not be empty", CampusLocationHelper.CAMPUS_ZONES.isNotEmpty())
        assertTrue("Should include Library", CampusLocationHelper.CAMPUS_ZONES.any { it.name.contains("Library") })
        assertTrue("Should include Canteen", CampusLocationHelper.CAMPUS_ZONES.any { it.name.contains("Canteen") })
    }

    @Test
    fun testFindZone() {
        val lib = CampusLocationHelper.findZone("Main Library")
        assertNotNull(lib)
        assertEquals("LIB", lib?.id)

        val canteen = CampusLocationHelper.findZone("Campus Canteen")
        assertNotNull(canteen)
        assertEquals("CANTEEN", canteen?.id)

        val unknown = CampusLocationHelper.findZone("Mars Station 9")
        assertNull(unknown)
    }

    @Test
    fun testCalculateWalkMinutes_returnsSensibleDuration() {
        val minutes = CampusLocationHelper.calculateWalkMinutes(
            CampusLocationHelper.CAMPUS_CENTER_LAT,
            CampusLocationHelper.CAMPUS_CENTER_LON,
            "Main Library"
        )
        assertTrue("Walking minutes should be >= 1", minutes >= 1)
        assertTrue("Walking minutes should be <= 20", minutes <= 20)
    }

    @Test
    fun testCalculateWalkMinutes_withZoneWithDot() {
        // e.g. "Main Library • 2m"
        val minutes = CampusLocationHelper.calculateWalkMinutes(
            null,
            null,
            "Main Library • 2m"
        )
        assertTrue("Walking minutes should be parsed cleanly", minutes >= 1)
    }

    @Test
    fun testFormatZoneWithWalkTime() {
        val formatted = CampusLocationHelper.formatZoneWithWalkTime(
            null,
            null,
            "Main Library"
        )
        assertTrue(formatted.startsWith("Main Library • "))
        assertTrue(formatted.endsWith("m"))
    }

    @Test
    fun testSortItemsByProximity() {
        val item1 = CampusItem(
            id = "item_near",
            title = "Near Item",
            pickupSpot = "Main Library"
        )
        val item2 = CampusItem(
            id = "item_far",
            title = "Far Item",
            pickupSpot = "Sports Ground"
        )

        val items = listOf(item2, item1)
        val sorted = CampusLocationHelper.sortItemsByProximity(
            items,
            CampusLocationHelper.CAMPUS_CENTER_LAT,
            CampusLocationHelper.CAMPUS_CENTER_LON
        )
        assertEquals(2, sorted.size)
        // Library is closer to campus center than sports ground
        assertEquals("item_near", sorted[0].id)
    }

    @Test
    fun testCalculateDistanceMeters_identicalCoordinatesReturnsZero() {
        val lat = CampusLocationHelper.CAMPUS_CENTER_LAT
        val lon = CampusLocationHelper.CAMPUS_CENTER_LON

        assertEquals(0.0, CampusLocationHelper.calculateDistanceMeters(lat, lon, lat, lon), 0.0)
        assertEquals(0.0, CampusLocationHelper.calculateDistanceMeters(-0.0, 0.0, 0.0, -0.0), 0.0)
        assertEquals(0.0, CampusLocationHelper.calculateDistanceKm(lat, lon, lat, lon), 0.0)
    }

    @Test
    fun testCalculateDistanceMeters_knownCoordinatePairs() {
        // Campus center (23.0368, 72.5452) to Main Library (23.0380, 72.5448) ~ 140m
        val campusDist = CampusLocationHelper.calculateDistanceMeters(
            23.0368, 72.5452,
            23.0380, 72.5448
        )
        assertEquals(139.6, campusDist, 5.0)

        // ~1 degree of latitude along a meridian is ~111.19 km
        val oneDegLatMeters = CampusLocationHelper.calculateDistanceMeters(
            23.0, 72.5,
            24.0, 72.5
        )
        assertEquals(111_195.0, oneDegLatMeters, 50.0)

        // ~0.009 deg latitude is ~1.00 km
        val oneKmMeters = CampusLocationHelper.calculateDistanceMeters(
            23.0368, 72.5452,
            23.0458, 72.5452
        )
        assertEquals(1000.75, oneKmMeters, 5.0)
    }

    @Test
    fun testCalculateDistanceMeters_isSymmetric() {
        val latA = 23.0368
        val lonA = 72.5452
        val latB = 23.0685
        val lonB = 72.5800

        val aToB = CampusLocationHelper.calculateDistanceMeters(latA, lonA, latB, lonB)
        val bToA = CampusLocationHelper.calculateDistanceMeters(latB, lonB, latA, lonA)
        assertEquals(aToB, bToA, 1e-6)
    }

    @Test
    fun testKilometerAndMeterConversions() {
        assertEquals(0.0, CampusLocationHelper.metersToKilometers(0.0), 0.0)
        assertEquals(1.0, CampusLocationHelper.metersToKilometers(1000.0), 1e-9)
        assertEquals(3.45, CampusLocationHelper.metersToKilometers(3450.0), 1e-9)

        assertEquals(0.0, CampusLocationHelper.kilometersToMeters(0.0), 0.0)
        assertEquals(5000.0, CampusLocationHelper.kilometersToMeters(5.0), 1e-9)
        assertEquals(10_000.0, CampusLocationHelper.kilometersToMeters(10.0), 1e-9)

        val distKm = CampusLocationHelper.calculateDistanceKm(23.0, 72.5, 24.0, 72.5)
        assertEquals(111.195, distKm, 0.05)
    }

    @Test
    fun testNegativeDistanceConversionsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.metersToKilometers(-0.01)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.metersToKilometers(Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.metersToKilometers(Double.POSITIVE_INFINITY)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.kilometersToMeters(-1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.kilometersToMeters(Double.NaN)
        }
    }

    @Test
    fun testRadiusChecks_inclusionAndExclusion() {
        val originLat = 23.0368
        val originLon = 72.5452

        // ~890m north (0.008 deg lat)
        assertTrue(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.008, originLon, 1.0))
        // ~1.11km north (0.010 deg lat) -> outside 1 km, inside 3 km
        assertFalse(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.010, originLon, 1.0))
        assertTrue(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.010, originLon, 3.0))

        // ~3.34km north (0.030 deg lat) -> outside 3 km, inside 5 km
        assertFalse(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.030, originLon, 3.0))
        assertTrue(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.030, originLon, 5.0))

        // ~5.56km north (0.050 deg lat) -> outside 5 km, inside 10 km
        assertFalse(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.050, originLon, 5.0))
        assertTrue(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.050, originLon, 10.0))

        // ~11.12km north (0.100 deg lat) -> outside 10 km
        assertFalse(CampusLocationHelper.isWithinRadiusKm(originLat, originLon, originLat + 0.100, originLon, 10.0))

        // Meter radius boundary
        val exactMeters = CampusLocationHelper.calculateDistanceMeters(originLat, originLon, 23.0380, 72.5448)
        assertTrue(CampusLocationHelper.isWithinRadiusMeters(originLat, originLon, 23.0380, 72.5448, exactMeters))
        assertFalse(CampusLocationHelper.isWithinRadiusMeters(originLat, originLon, 23.0380, 72.5448, exactMeters - 1.0))
    }

    @Test
    fun testRadiusChecks_zeroDistanceIdenticalCoordinates() {
        val lat = 23.0368
        val lon = 72.5452

        assertTrue(CampusLocationHelper.isWithinRadiusMeters(lat, lon, lat, lon, 1.0))
        assertTrue(CampusLocationHelper.isWithinRadiusKm(lat, lon, lat, lon, 1.0))
    }

    @Test
    fun testMissingCoordinatesReturnNullWithoutDefaultSubstitution() {
        assertNull(CampusLocationHelper.calculateDistanceMetersOrNull(null, 72.5452, 23.0380, 72.5448))
        assertNull(CampusLocationHelper.calculateDistanceMetersOrNull(23.0368, null, 23.0380, 72.5448))
        assertNull(CampusLocationHelper.calculateDistanceMetersOrNull(23.0368, 72.5452, null, 72.5448))
        assertNull(CampusLocationHelper.calculateDistanceMetersOrNull(23.0368, 72.5452, 23.0380, null))

        val resolved = CampusLocationHelper.calculateDistanceMetersOrNull(23.0368, 72.5452, 23.0380, 72.5448)
        assertNotNull(resolved)
        assertEquals(139.6, resolved!!, 5.0)
    }

    @Test
    fun testCoordinateValidationAndRejection() {
        assertTrue(CampusLocationHelper.isValidCoordinates(-90.0, -180.0))
        assertTrue(CampusLocationHelper.isValidCoordinates(90.0, 180.0))
        assertFalse(CampusLocationHelper.isValidCoordinates(null, 72.5))
        assertFalse(CampusLocationHelper.isValidCoordinates(23.0, null))
        assertFalse(CampusLocationHelper.isValidCoordinates(90.001, 72.5))
        assertFalse(CampusLocationHelper.isValidCoordinates(-90.001, 72.5))
        assertFalse(CampusLocationHelper.isValidCoordinates(23.0, 180.001))
        assertFalse(CampusLocationHelper.isValidCoordinates(23.0, -180.001))
        assertFalse(CampusLocationHelper.isValidCoordinates(Double.NaN, 72.5))
        assertFalse(CampusLocationHelper.isValidCoordinates(23.0, Double.POSITIVE_INFINITY))

        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.calculateDistanceMeters(91.0, 72.5, 23.0, 72.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.calculateDistanceMeters(23.0, 181.0, 23.0, 72.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.calculateDistanceMeters(23.0, 72.5, -91.0, 72.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.calculateDistanceMeters(23.0, 72.5, 23.0, Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.calculateDistanceMetersOrNull(95.0, 72.5, 23.0, 72.5)
        }
    }

    @Test
    fun testInvalidRadiusValuesRejected() {
        val lat = 23.0368
        val lon = 72.5452

        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.isWithinRadiusMeters(lat, lon, lat, lon, 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.isWithinRadiusMeters(lat, lon, lat, lon, -100.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.isWithinRadiusMeters(lat, lon, lat, lon, Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.isWithinRadiusKm(lat, lon, lat, lon, 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.isWithinRadiusKm(lat, lon, lat, lon, -3.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CampusLocationHelper.isWithinRadiusKm(lat, lon, lat, lon, Double.POSITIVE_INFINITY)
        }
    }
}
