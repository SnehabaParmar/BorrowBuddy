package com.borrowbuddy.app.util

import android.location.Location
import com.borrowbuddy.app.model.CampusItem
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class CampusZone(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val department: String = "All"
)

object CampusLocationHelper {

    const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val METERS_PER_KILOMETER = 1000.0

    val CAMPUS_ZONES = listOf(
        CampusZone("IMBA", "IMBA Block", 23.0365, 72.5450, "IMBA"),
        CampusZone("IMSC", "IMSc.IT Lab", 23.0372, 72.5462, "IMSc.IT"),
        CampusZone("LIB", "Main Library", 23.0380, 72.5448, "All"),
        CampusZone("CANTEEN", "Campus Canteen", 23.0360, 72.5458, "All"),
        CampusZone("SCI", "Science Block", 23.0390, 72.5470, "IMSc.IT"),
        CampusZone("CLOCK", "Clock Tower", 23.0375, 72.5440, "All"),
        CampusZone("GARDEN", "Campus Garden", 23.0355, 72.5445, "All"),
        CampusZone("ADMIN", "Main Office", 23.0385, 72.5435, "All"),
        CampusZone("SPORTS", "Sports Ground", 23.0350, 72.5475, "All")
    )

    // Gujarat University campus center default coordinates
    const val CAMPUS_CENTER_LAT = 23.0368
    const val CAMPUS_CENTER_LON = 72.5452

    /**
     * Returns true when [latitude] is non-null, finite, and within [-90.0, 90.0].
     */
    fun isValidLatitude(latitude: Double?): Boolean {
        return latitude != null && latitude.isFinite() && latitude in -90.0..90.0
    }

    /**
     * Returns true when [longitude] is non-null, finite, and within [-180.0, 180.0].
     */
    fun isValidLongitude(longitude: Double?): Boolean {
        return longitude != null && longitude.isFinite() && longitude in -180.0..180.0
    }

    /**
     * Returns true when both [latitude] and [longitude] are present, finite, and in valid WGS84 bounds.
     */
    fun isValidCoordinates(latitude: Double?, longitude: Double?): Boolean {
        return isValidLatitude(latitude) && isValidLongitude(longitude)
    }

    /**
     * Validates [latitude] and [longitude], throwing [IllegalArgumentException] when missing or out of bounds.
     */
    fun validateCoordinates(latitude: Double?, longitude: Double?) {
        require(isValidLatitude(latitude)) {
            "Invalid latitude: $latitude. Must be a finite value between -90.0 and 90.0."
        }
        require(isValidLongitude(longitude)) {
            "Invalid longitude: $longitude. Must be a finite value between -180.0 and 180.0."
        }
    }

    /**
     * Calculates the great-circle distance in meters between two WGS84 coordinates using the Haversine formula.
     * Rejects invalid or non-finite coordinates with [IllegalArgumentException].
     */
    fun calculateDistanceMeters(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double
    ): Double {
        validateCoordinates(startLat, startLon)
        validateCoordinates(endLat, endLon)

        if (startLat == endLat && startLon == endLon) {
            return 0.0
        }

        val dLat = Math.toRadians(endLat - startLat)
        val dLon = Math.toRadians(endLon - startLon)
        val sinHalfLat = sin(dLat / 2.0)
        val sinHalfLon = sin(dLon / 2.0)
        val a = (
            sinHalfLat * sinHalfLat +
                cos(Math.toRadians(startLat)) * cos(Math.toRadians(endLat)) *
                sinHalfLon * sinHalfLon
            ).coerceIn(0.0, 1.0)
        val c = 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
        return EARTH_RADIUS_METERS * c
    }

    /**
     * Calculates distance in meters when all coordinates are non-null.
     * Returns null when any coordinate is missing rather than substituting fallback coordinates,
     * and still rejects non-null invalid coordinates with [IllegalArgumentException].
     */
    fun calculateDistanceMetersOrNull(
        startLat: Double?,
        startLon: Double?,
        endLat: Double?,
        endLon: Double?
    ): Double? {
        if (startLat == null || startLon == null || endLat == null || endLon == null) {
            return null
        }
        return calculateDistanceMeters(startLat, startLon, endLat, endLon)
    }

    /**
     * Converts a non-negative finite distance in meters to kilometers.
     */
    fun metersToKilometers(distanceMeters: Double): Double {
        require(distanceMeters.isFinite() && distanceMeters >= 0.0) {
            "Invalid distance in meters: $distanceMeters. Must be finite and non-negative."
        }
        return distanceMeters / METERS_PER_KILOMETER
    }

    /**
     * Converts a non-negative finite distance in kilometers to meters.
     */
    fun kilometersToMeters(distanceKm: Double): Double {
        require(distanceKm.isFinite() && distanceKm >= 0.0) {
            "Invalid distance in kilometers: $distanceKm. Must be finite and non-negative."
        }
        return distanceKm * METERS_PER_KILOMETER
    }

    /**
     * Calculates the great-circle distance in kilometers between two WGS84 coordinates.
     */
    fun calculateDistanceKm(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double
    ): Double {
        return metersToKilometers(calculateDistanceMeters(startLat, startLon, endLat, endLon))
    }

    /**
     * Returns true when the destination coordinate lies within [radiusMeters] (inclusive) of the origin.
     * Rejects invalid coordinates and non-positive/non-finite radii with [IllegalArgumentException].
     */
    fun isWithinRadiusMeters(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        radiusMeters: Double
    ): Boolean {
        require(radiusMeters.isFinite() && radiusMeters > 0.0) {
            "Invalid radius in meters: $radiusMeters. Must be finite and greater than 0."
        }
        val distanceMeters = calculateDistanceMeters(startLat, startLon, endLat, endLon)
        return distanceMeters <= radiusMeters
    }

    /**
     * Returns true when the destination coordinate lies within [radiusKm] (inclusive) of the origin.
     * Rejects invalid coordinates and non-positive/non-finite radii with [IllegalArgumentException].
     */
    fun isWithinRadiusKm(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        radiusKm: Double
    ): Boolean {
        require(radiusKm.isFinite() && radiusKm > 0.0) {
            "Invalid radius in kilometers: $radiusKm. Must be finite and greater than 0."
        }
        return isWithinRadiusMeters(
            startLat = startLat,
            startLon = startLon,
            endLat = endLat,
            endLon = endLon,
            radiusMeters = kilometersToMeters(radiusKm)
        )
    }

    fun findZone(name: String): CampusZone? {
        val normalized = name.lowercase()
        return CAMPUS_ZONES.firstOrNull { 
            normalized.contains(it.name.lowercase()) || normalized.contains(it.id.lowercase()) 
        }
    }

    /**
     * Calculates walking time in minutes based on average 80 meters per minute walk speed.
     */
    fun calculateWalkMinutes(userLat: Double?, userLon: Double?, zoneName: String): Int {
        val cleanZone = if (zoneName.contains("•")) {
            zoneName.split("•").first().trim()
        } else {
            zoneName.trim()
        }
        val zone = findZone(cleanZone) ?: CAMPUS_ZONES[0]
        val lat = userLat ?: CAMPUS_CENTER_LAT
        val lon = userLon ?: CAMPUS_CENTER_LON

        val meters = try {
            val result = FloatArray(1)
            Location.distanceBetween(lat, lon, zone.latitude, zone.longitude, result)
            result[0].toDouble()
        } catch (_: Exception) {
            calculateDistanceMeters(lat, lon, zone.latitude, zone.longitude)
        }
        return (meters / 80.0).roundToInt().coerceIn(1, 20)
    }

    fun isNearby(userLat: Double?, userLon: Double?, zoneName: String, maxMinutes: Int = 5): Boolean {
        return calculateWalkMinutes(userLat, userLon, zoneName) <= maxMinutes
    }

    fun formatZoneWithWalkTime(userLat: Double?, userLon: Double?, zoneName: String): String {
        val cleanZone = if (zoneName.contains("•")) {
            zoneName.split("•").first().trim()
        } else {
            zoneName.trim()
        }
        val mins = calculateWalkMinutes(userLat, userLon, cleanZone)
        return "$cleanZone • ${mins}m"
    }

    fun sortItemsByProximity(
        items: List<CampusItem>,
        userLat: Double?,
        userLon: Double?
    ): List<CampusItem> {
        return items.sortedBy { item ->
            calculateWalkMinutes(userLat, userLon, item.pickupSpot)
        }
    }
}
