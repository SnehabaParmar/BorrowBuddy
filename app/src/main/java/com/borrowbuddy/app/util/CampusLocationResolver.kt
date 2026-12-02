package com.borrowbuddy.app.util

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.CampusPickupCategory
import com.borrowbuddy.app.model.CampusPickupLocation
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure Kotlin location resolution, distance formatting, proximity sorting, and zone matching
 * helpers backed by [CampusPickupLocationDirectory].
 *
 * Remains strictly independent of Android UI/GPS APIs, Firestore, and persistent storage,
 * and never falls back to campus-center or mock coordinates.
 */
object CampusLocationResolver {

    const val ZONE_ALL = "ALL"
    const val ZONE_LIBRARY = "LIB"
    const val ZONE_IMBA = "IMBA"
    const val ZONE_LAB = "LAB"
    const val ZONE_CANTEEN = "CANTEEN"

    private const val METERS_PER_KILOMETER = 1000.0

    private val IMBA_LOCATION_IDS = setOf(
        "GU_KS_SCHOOL_MAIN_ENTRANCE",
        "GU_BK_SCHOOL_OLD_BLDG"
    )

    private val LAB_LOCATION_IDS = setOf(
        "GU_NRS_LAB",
        "GU_ROLLWALA_CC"
    )

    private val TRAILING_LEGACY_DISTANCE_SUFFIX_REGEX =
        Regex("""\s*•\s*\d+(?:\.\d+)?\s*(?:m|km)$""", RegexOption.IGNORE_CASE)

    /**
     * Strips trailing legacy distance suffixes (e.g. `" • 2m"`, `" • 250m"`, `" • 1.2km"`,
     * `" • 240 m"`) from [pickupSpot] for safe display without mutating any model object.
     * Preserves legitimate names and location details such as `"Main Library • 2nd Floor"`.
     */
    fun sanitizePickupSpotForDisplay(pickupSpot: String?): String {
        var current = pickupSpot?.trim().orEmpty()
        if (current.isEmpty()) return ""
        while (true) {
            val stripped = current.replace(TRAILING_LEGACY_DISTANCE_SUFFIX_REGEX, "").trimEnd()
            if (stripped == current) break
            current = stripped
        }
        return current
    }

    /**
     * Resolves [item]'s [CampusItem.pickupLocationId] to a directory location with usable
     * coordinates, or null when the ID is null/blank/unknown or its coordinates are unusable.
     *
     * Never infers a location from [CampusItem.pickupSpot] and never falls back to IMBA Block
     * or campus-center coordinates.
     */
    fun resolveUsablePickupLocation(item: CampusItem): CampusPickupLocation? {
        return resolveUsablePickupLocation(item.pickupLocationId)
    }

    /**
     * Resolves [pickupLocationId] through [CampusPickupLocationDirectory], returning it only when
     * it exists and [CampusPickupLocationDirectory.hasUsableCoordinates] is true.
     */
    fun resolveUsablePickupLocation(pickupLocationId: String?): CampusPickupLocation? {
        val location = CampusPickupLocationDirectory.getLocationById(pickupLocationId) ?: return null
        return if (CampusPickupLocationDirectory.hasUsableCoordinates(location)) location else null
    }

    /**
     * Calculates straight-line distance in meters between device coordinates ([deviceLat], [deviceLon])
     * and [item]'s resolved pickup location, or returns null when either device coordinates or
     * pickup location coordinates are missing/invalid/unusable.
     */
    fun calculateDistanceMeters(
        item: CampusItem,
        deviceLat: Double?,
        deviceLon: Double?
    ): Double? {
        val pickupLocation = resolveUsablePickupLocation(item) ?: return null
        return calculateDistanceMeters(pickupLocation, deviceLat, deviceLon)
    }

    /**
     * Calculates straight-line distance in meters between device coordinates ([deviceLat], [deviceLon])
     * and [pickupLocation], or returns null when coordinates are unavailable or invalid.
     */
    fun calculateDistanceMeters(
        pickupLocation: CampusPickupLocation?,
        deviceLat: Double?,
        deviceLon: Double?
    ): Double? {
        if (pickupLocation == null || !CampusPickupLocationDirectory.hasUsableCoordinates(pickupLocation)) {
            return null
        }
        if (!CampusLocationHelper.isValidCoordinates(deviceLat, deviceLon)) {
            return null
        }
        return CampusLocationHelper.calculateDistanceMeters(
            startLat = deviceLat!!,
            startLon = deviceLon!!,
            endLat = pickupLocation.latitude!!,
            endLon = pickupLocation.longitude!!
        )
    }

    /**
     * Formats [distanceMeters] for display:
     * - Below 1,000 meters: rounded whole meters (e.g. `"240 m"`).
     * - At least 1,000 meters (after rounding): kilometers with one decimal place (e.g. `"1.2 km"`).
     * - Null or invalid (negative/non-finite) distances return null without fabricating a label.
     */
    fun formatDistanceLabel(distanceMeters: Double?): String? {
        if (distanceMeters == null || !distanceMeters.isFinite() || distanceMeters < 0.0) {
            return null
        }
        if (distanceMeters < METERS_PER_KILOMETER) {
            val roundedMeters = distanceMeters.roundToInt()
            if (roundedMeters < METERS_PER_KILOMETER.toInt()) {
                return "$roundedMeters m"
            }
        }
        val km = CampusLocationHelper.metersToKilometers(distanceMeters)
        return String.format(Locale.US, "%.1f km", km)
    }

    /**
     * Sorts [items] closest-first when valid device coordinates ([deviceLat], [deviceLon]) are
     * available. Items whose pickup coordinates cannot be resolved are placed after resolved items
     * while preserving their original relative order. When device coordinates are unavailable or
     * invalid, returns a copy preserving the original order. Does not mutate any [CampusItem].
     */
    fun sortItemsByDistance(
        items: List<CampusItem>,
        deviceLat: Double?,
        deviceLon: Double?
    ): List<CampusItem> {
        if (items.isEmpty() || !CampusLocationHelper.isValidCoordinates(deviceLat, deviceLon)) {
            return items.toList()
        }

        val indexedWithDistance = items.mapIndexed { index, item ->
            IndexedDistanceItem(
                index = index,
                item = item,
                distanceMeters = calculateDistanceMeters(item, deviceLat, deviceLon)
            )
        }

        return indexedWithDistance
            .sortedWith { first, second ->
                when {
                    first.distanceMeters != null && second.distanceMeters != null -> {
                        val distanceCmp = first.distanceMeters.compareTo(second.distanceMeters)
                        if (distanceCmp != 0) distanceCmp else first.index.compareTo(second.index)
                    }
                    first.distanceMeters != null -> -1
                    second.distanceMeters != null -> 1
                    else -> first.index.compareTo(second.index)
                }
            }
            .map { it.item }
    }

    /**
     * Evaluates whether [item] matches [zoneKey] (`ALL`, `LIB`, `IMBA`, `LAB`, `CANTEEN`).
     *
     * - When `item.pickupLocationId` is non-null, resolves strictly via [CampusPickupLocationDirectory]
     *   and never falls back to [CampusItem.pickupSpot] even if the ID is unknown or blank.
     * - When `item.pickupLocationId` is null (legacy Firestore document), retains legacy substring
     *   matching against [CampusItem.pickupSpot].
     */
    fun matchesZoneFilter(item: CampusItem, zoneKey: String?): Boolean {
        val normalizedZone = zoneKey?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: ZONE_ALL
        if (normalizedZone == ZONE_ALL) {
            return true
        }

        val locationId = item.pickupLocationId
        if (locationId != null) {
            val directoryLocation = CampusPickupLocationDirectory.getLocationById(locationId) ?: return false
            return matchesDirectoryLocationZone(directoryLocation, normalizedZone)
        }

        return matchesLegacyPickupSpotZone(item.pickupSpot, normalizedZone)
    }

    private fun matchesDirectoryLocationZone(
        location: CampusPickupLocation,
        normalizedZone: String
    ): Boolean {
        return when (normalizedZone) {
            ZONE_LIBRARY -> location.category == CampusPickupCategory.LIBRARY
            ZONE_IMBA -> location.id in IMBA_LOCATION_IDS
            ZONE_LAB -> location.id in LAB_LOCATION_IDS
            ZONE_CANTEEN -> {
                location.category == CampusPickupCategory.CANTEEN_COMMONS ||
                    location.id == "GU_CLOCK_BUILDING_MEETING_POINT"
            }
            else -> false
        }
    }

    private fun matchesLegacyPickupSpotZone(pickupSpot: String, normalizedZone: String): Boolean {
        return when (normalizedZone) {
            ZONE_LIBRARY -> {
                pickupSpot.contains("Library", ignoreCase = true) ||
                    pickupSpot.contains("Reading", ignoreCase = true)
            }
            ZONE_IMBA -> pickupSpot.contains("IMBA", ignoreCase = true)
            ZONE_LAB -> {
                pickupSpot.contains("Lab", ignoreCase = true) ||
                    pickupSpot.contains("Science", ignoreCase = true)
            }
            ZONE_CANTEEN -> {
                pickupSpot.contains("Canteen", ignoreCase = true) ||
                    pickupSpot.contains("Clock", ignoreCase = true)
            }
            else -> false
        }
    }

    private data class IndexedDistanceItem(
        val index: Int,
        val item: CampusItem,
        val distanceMeters: Double?
    )
}
