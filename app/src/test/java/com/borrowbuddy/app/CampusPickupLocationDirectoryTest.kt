package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusPickupCategory
import com.borrowbuddy.app.model.CampusPickupLocation
import com.borrowbuddy.app.model.LocationVerificationStatus
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import org.junit.Assert.*
import org.junit.Test

class CampusPickupLocationDirectoryTest {

    private data class ExpectedLocationSpec(
        val id: String,
        val name: String,
        val category: CampusPickupCategory,
        val latitude: Double,
        val longitude: Double
    )

    private val expectedLocations = listOf(
        ExpectedLocationSpec(
            id = "GU_KS_SCHOOL_MAIN_ENTRANCE",
            name = "KS School — Main Entrance",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.036473,
            longitude = 72.548051
        ),
        ExpectedLocationSpec(
            id = "GU_CENTRAL_LIBRARY_MAIN_ENTRANCE",
            name = "Gujarat University Central Library — Main Entrance",
            category = CampusPickupCategory.LIBRARY,
            latitude = 23.0382715,
            longitude = 72.5478508
        ),
        ExpectedLocationSpec(
            id = "GU_CANTEEN_PUBLIC_ENTRANCE",
            name = "University Canteen — Public Entrance",
            category = CampusPickupCategory.CANTEEN_COMMONS,
            latitude = 23.037599,
            longitude = 72.546883
        ),
        ExpectedLocationSpec(
            id = "GU_CLOCK_BUILDING_MEETING_POINT",
            name = "Clock Building — Accessible Public Meeting Point",
            category = CampusPickupCategory.LANDMARK_MEETING_POINT,
            latitude = 23.035748,
            longitude = 72.546082
        ),
        ExpectedLocationSpec(
            id = "GU_MAIN_GATE",
            name = "Gujarat University — Main Gate",
            category = CampusPickupCategory.CAMPUS_GATE,
            latitude = 23.036313,
            longitude = 72.548543
        ),
        ExpectedLocationSpec(
            id = "GU_NRS_LAB",
            name = "NRS Lab",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.037261,
            longitude = 72.547471
        ),
        ExpectedLocationSpec(
            id = "GU_PSYCHOLOGY_DEPT",
            name = "Psychology Department",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.036924,
            longitude = 72.548123
        ),
        ExpectedLocationSpec(
            id = "GU_BK_SCHOOL_OLD_BLDG",
            name = "BK School of Business Management — Old Building",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.03605125,
            longitude = 72.5480025715048
        ),
        ExpectedLocationSpec(
            id = "GU_BHASHA_BHAVAN",
            name = "School of Languages / Bhasha Bhavan",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.037778,
            longitude = 72.548333
        ),
        ExpectedLocationSpec(
            id = "GU_ROLLWALA_CC",
            name = "Rollwala Computer Centre",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.035700,
            longitude = 72.545598
        )
    )

    @Test
    fun directoryContainsAllTenLocationsWithUniqueIds() {
        val locations = CampusPickupLocationDirectory.getAllLocations()
        assertEquals(10, locations.size)

        val uniqueIds = locations.map { it.id }.toSet()
        assertEquals(10, uniqueIds.size)
        assertEquals(expectedLocations.map { it.id }, locations.map { it.id })
    }

    @Test
    fun allNamesCategoriesCoordinatesAndStatusesMatchDocumentationExactly() {
        val locations = CampusPickupLocationDirectory.getAllLocations()
        assertEquals(expectedLocations.size, locations.size)

        expectedLocations.forEachIndexed { index, expected ->
            val actual = locations[index]
            assertEquals("ID mismatch at index $index", expected.id, actual.id)
            assertEquals("Name mismatch for ${expected.id}", expected.name, actual.name)
            assertEquals("Category mismatch for ${expected.id}", expected.category, actual.category)
            assertEquals(
                "Status should be MAP_ESTIMATED for ${expected.id}",
                LocationVerificationStatus.MAP_ESTIMATED,
                actual.verificationStatus
            )
            assertNotNull("Latitude missing for ${expected.id}", actual.latitude)
            assertNotNull("Longitude missing for ${expected.id}", actual.longitude)
            assertEquals("Latitude mismatch for ${expected.id}", expected.latitude, actual.latitude!!, 0.0)
            assertEquals("Longitude mismatch for ${expected.id}", expected.longitude, actual.longitude!!, 0.0)
        }
    }

    @Test
    fun noLocationIsFieldVerifiedOrUnverified() {
        val locations = CampusPickupLocationDirectory.getAllLocations()
        assertTrue(locations.none { it.verificationStatus == LocationVerificationStatus.FIELD_VERIFIED })
        assertTrue(locations.none { it.verificationStatus == LocationVerificationStatus.UNVERIFIED })
        assertTrue(locations.all { it.verificationStatus == LocationVerificationStatus.MAP_ESTIMATED })
    }

    @Test
    fun allDirectoryCoordinatesPassValidationAndAreUsable() {
        val all = CampusPickupLocationDirectory.getAllLocations()
        assertTrue(all.all { CampusPickupLocationDirectory.hasValidCoordinates(it) })
        assertTrue(all.all { CampusPickupLocationDirectory.hasUsableCoordinates(it) })
        assertTrue(all.all { CampusPickupLocationDirectory.hasUsableCoordinates(it.id) })

        val usable = CampusPickupLocationDirectory.getLocationsWithUsableCoordinates()
        assertEquals(10, usable.size)
        assertEquals(all, usable)
    }

    @Test
    fun coordinateValidationRejectsMissingUnverifiedAndInvalidLocations() {
        val missingCoords = CampusPickupLocation(
            id = "FUTURE_MISSING",
            name = "Future Spot",
            category = CampusPickupCategory.ACADEMIC_BUILDING
        )
        assertFalse(CampusPickupLocationDirectory.hasValidCoordinates(missingCoords))
        assertFalse(CampusPickupLocationDirectory.hasUsableCoordinates(missingCoords))

        val unverifiedWithCoords = CampusPickupLocation(
            id = "FUTURE_UNVERIFIED",
            name = "Future Unverified Spot",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 23.036,
            longitude = 72.547,
            verificationStatus = LocationVerificationStatus.UNVERIFIED
        )
        assertTrue(CampusPickupLocationDirectory.hasValidCoordinates(unverifiedWithCoords))
        assertFalse(CampusPickupLocationDirectory.hasUsableCoordinates(unverifiedWithCoords))

        val invalidLat = CampusPickupLocation(
            id = "FUTURE_INVALID",
            name = "Invalid Lat Spot",
            category = CampusPickupCategory.ACADEMIC_BUILDING,
            latitude = 95.0,
            longitude = 72.547,
            verificationStatus = LocationVerificationStatus.MAP_ESTIMATED
        )
        assertFalse(CampusPickupLocationDirectory.hasValidCoordinates(invalidLat))
        assertFalse(CampusPickupLocationDirectory.hasUsableCoordinates(invalidLat))

        assertFalse(CampusPickupLocationDirectory.hasUsableCoordinates("UNKNOWN_ID"))
        assertFalse(CampusPickupLocationDirectory.hasUsableCoordinates(null as String?))
    }

    @Test
    fun coordinateValidationRejectsPartiallyMissingNonFiniteAndOutOfBoundsCoordinates() {
        val invalidCases = listOf(
            "lat present, lon null" to (23.036 as Double? to null as Double?),
            "lat null, lon present" to (null as Double? to 72.547 as Double?),
            "lat NaN" to (Double.NaN as Double? to 72.547 as Double?),
            "lon NaN" to (23.036 as Double? to Double.NaN as Double?),
            "lat +Infinity" to (Double.POSITIVE_INFINITY as Double? to 72.547 as Double?),
            "lon +Infinity" to (23.036 as Double? to Double.POSITIVE_INFINITY as Double?),
            "lat -Infinity" to (Double.NEGATIVE_INFINITY as Double? to 72.547 as Double?),
            "lon -Infinity" to (23.036 as Double? to Double.NEGATIVE_INFINITY as Double?),
            "lat below -90" to (-90.0001 as Double? to 72.547 as Double?),
            "lat above 90" to (90.0001 as Double? to 72.547 as Double?),
            "lon below -180" to (23.036 as Double? to -180.0001 as Double?),
            "lon above 180" to (23.036 as Double? to 180.0001 as Double?)
        )

        invalidCases.forEach { (label, coords) ->
            val location = CampusPickupLocation(
                id = "TEST_INVALID",
                name = "Test Invalid Location",
                category = CampusPickupCategory.ACADEMIC_BUILDING,
                latitude = coords.first,
                longitude = coords.second,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED
            )
            assertFalse("Expected hasValidCoordinates=false for $label", CampusPickupLocationDirectory.hasValidCoordinates(location))
            assertFalse("Expected hasUsableCoordinates=false for $label", CampusPickupLocationDirectory.hasUsableCoordinates(location))
        }
    }

    @Test
    fun allPredefinedLocationsHaveNonBlankSourceAndLimitationMetadata() {
        val locations = CampusPickupLocationDirectory.getAllLocations()
        assertEquals(10, locations.size)

        locations.forEach { location ->
            assertFalse(
                "Expected non-blank sourceReference for ${location.id}",
                location.sourceReference.isNullOrBlank()
            )
            assertFalse(
                "Expected non-blank limitationNote for ${location.id}",
                location.limitationNote.isNullOrBlank()
            )
        }
    }

    @Test
    fun lookupByIdReturnsExactMatchOrNullForUnknownIds() {
        expectedLocations.forEach { expected ->
            val found = CampusPickupLocationDirectory.getLocationById(expected.id)
            assertNotNull("Expected to find ${expected.id}", found)
            assertEquals(expected.name, found?.name)
        }

        assertNotNull(CampusPickupLocationDirectory.getLocationById("  GU_MAIN_GATE  "))
        assertNull(CampusPickupLocationDirectory.getLocationById("UNKNOWN_SPOT"))
        assertNull(CampusPickupLocationDirectory.getLocationById(""))
        assertNull(CampusPickupLocationDirectory.getLocationById("   "))
        assertNull(CampusPickupLocationDirectory.getLocationById(null))
    }

    @Test
    fun categoryFilteringReturnsMatchingLocations() {
        val academic = CampusPickupLocationDirectory.getLocationsByCategory(CampusPickupCategory.ACADEMIC_BUILDING)
        assertEquals(
            setOf(
                "GU_KS_SCHOOL_MAIN_ENTRANCE",
                "GU_NRS_LAB",
                "GU_PSYCHOLOGY_DEPT",
                "GU_BK_SCHOOL_OLD_BLDG",
                "GU_BHASHA_BHAVAN",
                "GU_ROLLWALA_CC"
            ),
            academic.map { it.id }.toSet()
        )

        val library = CampusPickupLocationDirectory.getLocationsByCategory(CampusPickupCategory.LIBRARY)
        assertEquals(listOf("GU_CENTRAL_LIBRARY_MAIN_ENTRANCE"), library.map { it.id })

        val canteen = CampusPickupLocationDirectory.getLocationsByCategory(CampusPickupCategory.CANTEEN_COMMONS)
        assertEquals(listOf("GU_CANTEEN_PUBLIC_ENTRANCE"), canteen.map { it.id })

        val landmark = CampusPickupLocationDirectory.getLocationsByCategory(CampusPickupCategory.LANDMARK_MEETING_POINT)
        assertEquals(listOf("GU_CLOCK_BUILDING_MEETING_POINT"), landmark.map { it.id })

        val gate = CampusPickupLocationDirectory.getLocationsByCategory(CampusPickupCategory.CAMPUS_GATE)
        assertEquals(listOf("GU_MAIN_GATE"), gate.map { it.id })
    }

    @Test
    fun campusFilteringSupportsMultiUniversityLookupWithoutFallback() {
        val guLocations = CampusPickupLocationDirectory.getLocationsByCampus(
            CampusPickupLocationDirectory.GUJARAT_UNIVERSITY_CAMPUS_ID
        )
        assertEquals(10, guLocations.size)

        assertTrue(CampusPickupLocationDirectory.getLocationsByCampus("other_university").isEmpty())
        assertTrue(CampusPickupLocationDirectory.getLocationsByCampus("").isEmpty())
        assertTrue(CampusPickupLocationDirectory.getLocationsByCampus(null).isEmpty())
    }

    @Test
    fun returnedCollectionsAreImmutableFromOutsideCallers() {
        val collectionsToCheck = listOf(
            CampusPickupLocationDirectory.getAllLocations(),
            CampusPickupLocationDirectory.getLocationsByCategory(CampusPickupCategory.ACADEMIC_BUILDING),
            CampusPickupLocationDirectory.getLocationsWithUsableCoordinates(),
            CampusPickupLocationDirectory.getLocationsByCampus(
                CampusPickupLocationDirectory.GUJARAT_UNIVERSITY_CAMPUS_ID
            )
        )

        val sample = CampusPickupLocation(
            id = "FAKE",
            name = "Fake Location",
            category = CampusPickupCategory.ACADEMIC_BUILDING
        )

        collectionsToCheck.forEach { list ->
            @Suppress("UNCHECKED_CAST")
            val mutableAttempt = list as MutableList<CampusPickupLocation>
            assertThrows(UnsupportedOperationException::class.java) {
                mutableAttempt.add(sample)
            }
            assertThrows(UnsupportedOperationException::class.java) {
                mutableAttempt.set(0, sample)
            }
            assertThrows(UnsupportedOperationException::class.java) {
                mutableAttempt.clear()
            }
        }

        assertEquals(10, CampusPickupLocationDirectory.getAllLocations().size)
    }
}
