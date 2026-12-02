package com.borrowbuddy.app.model

/**
 * Semantic category describing a predefined campus pickup location.
 */
enum class CampusPickupCategory {
    ACADEMIC_BUILDING,
    LIBRARY,
    CANTEEN_COMMONS,
    LANDMARK_MEETING_POINT,
    CAMPUS_GATE
}

/**
 * Verification maturity of a pickup location's geographic coordinates.
 */
enum class LocationVerificationStatus {
    /**
     * No reliable coordinate reference exists yet.
     */
    UNVERIFIED,

    /**
     * Preliminary building-level or viewpoint estimate derived from online maps or documents.
     */
    MAP_ESTIMATED,

    /**
     * Physically verified on-site with device GPS at the exact public meeting point.
     */
    FIELD_VERIFIED
}

/**
 * Canonical definition of a predefined campus pickup spot.
 *
 * Display names are kept separate from stable [id] values, and [latitude] / [longitude]
 * remain nullable so unverified or future entries never require fabricated coordinates.
 */
data class CampusPickupLocation(
    val id: String,
    val name: String,
    val category: CampusPickupCategory,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val verificationStatus: LocationVerificationStatus = LocationVerificationStatus.UNVERIFIED,
    val campusId: String = DEFAULT_CAMPUS_ID,
    val sourceReference: String? = null,
    val sourceUrl: String? = null,
    val limitationNote: String? = null
) {
    companion object {
        const val DEFAULT_CAMPUS_ID = "gujarat_university"
    }
}
