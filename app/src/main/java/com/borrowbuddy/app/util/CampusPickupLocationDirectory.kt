package com.borrowbuddy.app.util

import com.borrowbuddy.app.model.CampusPickupCategory
import com.borrowbuddy.app.model.CampusPickupLocation
import com.borrowbuddy.app.model.LocationVerificationStatus
import java.util.Collections

/**
 * Single source of truth for predefined campus pickup locations.
 *
 * Coordinates match docs/GUJARAT_UNIVERSITY_LOCATION_VERIFICATION.md verbatim.
 * Missing or unverified locations never fall back to campus-center or mock coordinates,
 * and transient device GPS coordinates are never stored here.
 */
object CampusPickupLocationDirectory {

    const val GUJARAT_UNIVERSITY_CAMPUS_ID = CampusPickupLocation.DEFAULT_CAMPUS_ID

    private val predefinedLocations: List<CampusPickupLocation> = Collections.unmodifiableList(
        listOf(
            // Phase 1 — Initial Implementation Candidates
            CampusPickupLocation(
                id = "GU_KS_SCHOOL_MAIN_ENTRANCE",
                name = "KS School — Main Entrance",
                category = CampusPickupCategory.ACADEMIC_BUILDING,
                latitude = 23.036473,
                longitude = 72.548051,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "Mapcarta W376974757 / OpenStreetMap way/376974757",
                sourceUrl = "https://mapcarta.com/W376974757",
                limitationNote = "Building-level reference (mapped building polygon centroid), not confirmed main entrance"
            ),
            CampusPickupLocation(
                id = "GU_CENTRAL_LIBRARY_MAIN_ENTRANCE",
                name = "Gujarat University Central Library — Main Entrance",
                category = CampusPickupCategory.LIBRARY,
                latitude = 23.0382715,
                longitude = 72.5478508,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "latlong.net POI 518142",
                sourceUrl = "https://www.latlong.net/poi/gujarat-university-library-518142",
                limitationNote = "Building-level reference, not confirmed entrance"
            ),
            CampusPickupLocation(
                id = "GU_CANTEEN_PUBLIC_ENTRANCE",
                name = "University Canteen — Public Entrance",
                category = CampusPickupCategory.CANTEEN_COMMONS,
                latitude = 23.037599,
                longitude = 72.546883,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "User-selected Google Maps coordinates",
                sourceUrl = "https://www.gujaratuniversity.ac.in/Facilities/canteen",
                limitationNote = "Approximate building / nearby meeting-point estimate from Google Maps, not confirmed entrance"
            ),
            CampusPickupLocation(
                id = "GU_CLOCK_BUILDING_MEETING_POINT",
                name = "Clock Building — Accessible Public Meeting Point",
                category = CampusPickupCategory.LANDMARK_MEETING_POINT,
                latitude = 23.035748,
                longitude = 72.546082,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "Gujarat University Environmental Audit Report 2022-23 PDF",
                sourceUrl = "https://iqac.gujaratuniversity.ac.in/Downloads/Environmental%20Audit%20Report%202022-23.pdf",
                limitationNote = "Photo viewpoint, not confirmed meeting point"
            ),
            CampusPickupLocation(
                id = "GU_MAIN_GATE",
                name = "Gujarat University — Main Gate",
                category = CampusPickupCategory.CAMPUS_GATE,
                latitude = 23.036313,
                longitude = 72.548543,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "User-selected Google Maps coordinates",
                sourceUrl = "https://www.gujaratuniversity.ac.in/University/map",
                limitationNote = "Approximate gate / nearby meeting-point estimate from Google Maps, not field-verified"
            ),

            // Phase 2 — Planned Expansion Candidates
            CampusPickupLocation(
                id = "GU_NRS_LAB",
                name = "NRS Lab",
                category = CampusPickupCategory.ACADEMIC_BUILDING,
                latitude = 23.037261,
                longitude = 72.547471,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "User-selected Google Maps coordinates",
                sourceUrl = "https://www.gujaratuniversity.ac.in/Facilities/NRSLab",
                limitationNote = "Approximate building / nearby meeting-point estimate from Google Maps, not confirmed entrance"
            ),
            CampusPickupLocation(
                id = "GU_PSYCHOLOGY_DEPT",
                name = "Psychology Department",
                category = CampusPickupCategory.ACADEMIC_BUILDING,
                latitude = 23.036924,
                longitude = 72.548123,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "User-selected Google Maps coordinates",
                sourceUrl = "https://www.gujaratuniversity.ac.in/details/13",
                limitationNote = "Approximate building / nearby meeting-point estimate from Google Maps, not confirmed entrance"
            ),
            CampusPickupLocation(
                id = "GU_BK_SCHOOL_OLD_BLDG",
                name = "BK School of Business Management — Old Building",
                category = CampusPickupCategory.ACADEMIC_BUILDING,
                latitude = 23.03605125,
                longitude = 72.5480025715048,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "coordinatesfinder.com",
                sourceUrl = "https://www.coordinatesfinder.com/coordinates/488118-b-k-school-of-business-management",
                limitationNote = "Third-party building coordinate; exact old-building entrance unconfirmed"
            ),
            CampusPickupLocation(
                id = "GU_BHASHA_BHAVAN",
                name = "School of Languages / Bhasha Bhavan",
                category = CampusPickupCategory.ACADEMIC_BUILDING,
                latitude = 23.037778,
                longitude = 72.548333,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "Wikimedia Commons geotagged photograph",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:School_of_Languages_in_Gujarat_University_Ahmedabad.jpg",
                limitationNote = "Photo viewpoint, not confirmed entrance"
            ),
            CampusPickupLocation(
                id = "GU_ROLLWALA_CC",
                name = "Rollwala Computer Centre",
                category = CampusPickupCategory.ACADEMIC_BUILDING,
                latitude = 23.035700,
                longitude = 72.545598,
                verificationStatus = LocationVerificationStatus.MAP_ESTIMATED,
                campusId = GUJARAT_UNIVERSITY_CAMPUS_ID,
                sourceReference = "User-selected Google Maps coordinates",
                sourceUrl = "https://www.gujaratuniversity.ac.in/University/ComputerCentre",
                limitationNote = "Approximate building / nearby meeting-point estimate from Google Maps, not confirmed entrance"
            )
        )
    )

    private val locationsById: Map<String, CampusPickupLocation> =
        predefinedLocations.associateBy { it.id }

    init {
        require(locationsById.size == predefinedLocations.size) {
            val duplicateIds = predefinedLocations
                .groupingBy { it.id }
                .eachCount()
                .filterValues { it > 1 }
                .keys
            "Duplicate campus pickup location IDs detected: $duplicateIds"
        }
    }

    /**
     * Returns an unmodifiable list containing all registered campus pickup locations.
     */
    fun getAllLocations(): List<CampusPickupLocation> = predefinedLocations

    /**
     * Returns an unmodifiable list of pickup locations belonging to [campusId],
     * or an empty list if no locations are registered for that campus.
     */
    fun getLocationsByCampus(campusId: String?): List<CampusPickupLocation> {
        val normalized = campusId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return Collections.unmodifiableList(
            predefinedLocations.filter { it.campusId == normalized }
        )
    }

    /**
     * Returns the pickup location matching [id], or null when [id] is null, blank, or unknown.
     */
    fun getLocationById(id: String?): CampusPickupLocation? {
        val normalized = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return locationsById[normalized]
    }

    /**
     * Returns an unmodifiable list of pickup locations matching [category].
     */
    fun getLocationsByCategory(category: CampusPickupCategory): List<CampusPickupLocation> {
        return Collections.unmodifiableList(
            predefinedLocations.filter { it.category == category }
        )
    }

    /**
     * Returns true when [location] has non-null, finite, in-bounds WGS84 coordinates.
     */
    fun hasValidCoordinates(location: CampusPickupLocation): Boolean {
        return CampusLocationHelper.isValidCoordinates(location.latitude, location.longitude)
    }

    /**
     * Returns true when a location with [id] exists and has usable coordinates
     * (non-null valid coordinates and not [LocationVerificationStatus.UNVERIFIED]).
     */
    fun hasUsableCoordinates(id: String?): Boolean {
        val location = getLocationById(id) ?: return false
        return hasUsableCoordinates(location)
    }

    /**
     * Returns true when [location] can be used for coordinate-based distance calculations.
     */
    fun hasUsableCoordinates(location: CampusPickupLocation): Boolean {
        return location.verificationStatus != LocationVerificationStatus.UNVERIFIED &&
            hasValidCoordinates(location)
    }

    /**
     * Returns an unmodifiable list of pickup locations that currently have usable coordinates.
     */
    fun getLocationsWithUsableCoordinates(): List<CampusPickupLocation> {
        return Collections.unmodifiableList(
            predefinedLocations.filter(::hasUsableCoordinates)
        )
    }
}
