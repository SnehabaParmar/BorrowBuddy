package com.borrowbuddy.app

import com.borrowbuddy.app.adapter.TransientDistanceLabelStore
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.util.CampusLocationResolver
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import org.junit.Assert.*
import org.junit.Test

class ItemAdapterDistanceLabelTest {

    @Test
    fun displaysFormattedDistanceAlongsideCanonicalPickupName() {
        val store = TransientDistanceLabelStore()
        val ksItem = CampusItem(
            id = "item_ks",
            title = "Scientific Calculator",
            pickupSpot = "KS School — Main Entrance",
            pickupLocationId = "GU_KS_SCHOOL_MAIN_ENTRANCE"
        )
        val libItem = CampusItem(
            id = "item_lib",
            title = "DBMS Textbook",
            pickupSpot = "Gujarat University Central Library — Main Entrance",
            pickupLocationId = "GU_CENTRAL_LIBRARY_MAIN_ENTRANCE"
        )

        store.updateLabels(
            newLabels = mapOf(
                "item_ks" to "240 m",
                "item_lib" to "1.2 km"
            ),
            activeItems = listOf(ksItem, libItem)
        )

        assertEquals("KS School — Main Entrance • 240 m", store.formatSpotForItem(ksItem))
        assertEquals(
            "Gujarat University Central Library — Main Entrance • 1.2 km",
            store.formatSpotForItem(libItem)
        )
        assertEquals("KS School — Main Entrance", ksItem.pickupSpot)
        assertEquals("Gujarat University Central Library — Main Entrance", libItem.pickupSpot)
    }

    @Test
    fun missingNullBlankAndInvalidLabelsDisplayOriginalPickupSpotUnchanged() {
        val store = TransientDistanceLabelStore()
        val items = listOf(
            CampusItem(id = "missing", title = "A", pickupSpot = "NRS Lab"),
            CampusItem(id = "null_lbl", title = "B", pickupSpot = "Psychology Department"),
            CampusItem(id = "blank_lbl", title = "C", pickupSpot = "University Canteen — Public Entrance"),
            CampusItem(id = "neg_lbl", title = "D", pickupSpot = "Rollwala Computer Centre"),
            CampusItem(id = "nan_lbl", title = "E", pickupSpot = "Gujarat University — Main Gate"),
            CampusItem(id = "inf_lbl", title = "F", pickupSpot = "Clock Building — Accessible Public Meeting Point"),
            CampusItem(id = "text_lbl", title = "G", pickupSpot = "School of Languages / Bhasha Bhavan")
        )

        store.updateLabels(
            newLabels = mapOf(
                "null_lbl" to null,
                "blank_lbl" to "   ",
                "neg_lbl" to "-15 m",
                "nan_lbl" to "NaN",
                "inf_lbl" to "Infinity km",
                "text_lbl" to "nearby"
            ),
            activeItems = items
        )

        assertTrue(store.snapshot().isEmpty())
        items.forEach { item ->
            assertEquals(item.pickupSpot, store.formatSpotForItem(item))
        }
    }

    @Test
    fun updatingLabelsReplacesOldValuesAndDropsRemovedOrStaleItems() {
        val store = TransientDistanceLabelStore()
        val item1 = CampusItem(id = "item_1", title = "Calc", pickupSpot = "KS School — Main Entrance")
        val item2 = CampusItem(id = "item_2", title = "Coat", pickupSpot = "NRS Lab")
        val item3 = CampusItem(id = "item_3", title = "Book", pickupSpot = "Rollwala Computer Centre")

        // Initial update includes an ID ("ghost_id") not present in current dataset
        store.updateLabels(
            newLabels = mapOf(
                "item_1" to "120 m",
                "item_2" to "350 m",
                "ghost_id" to "50 m"
            ),
            activeItems = listOf(item1, item2)
        )
        assertEquals(setOf("item_1", "item_2"), store.snapshot().keys)
        assertEquals("KS School — Main Entrance • 120 m", store.formatSpotForItem(item1))
        assertEquals("NRS Lab • 350 m", store.formatSpotForItem(item2))

        // Second update replaces old distance for item_1, clears item_2, adds item_3
        store.updateLabels(
            newLabels = mapOf(
                "item_1" to "450 m",
                "item_3" to "1.1 km"
            ),
            activeItems = listOf(item1, item2, item3)
        )
        assertEquals(mapOf("item_1" to "450 m", "item_3" to "1.1 km"), store.snapshot())
        assertEquals("KS School — Main Entrance • 450 m", store.formatSpotForItem(item1))
        assertEquals("NRS Lab", store.formatSpotForItem(item2))
        assertEquals("Rollwala Computer Centre • 1.1 km", store.formatSpotForItem(item3))

        // Retaining only [item1] removes item_3's label
        store.retainActiveItems(listOf(item1))
        assertEquals(mapOf("item_1" to "450 m"), store.snapshot())
        assertEquals("Rollwala Computer Centre", store.formatSpotForItem(item3))
    }

    @Test
    fun neverAppendsDuplicateDistanceSuffixAcrossRepeatedBindingsOrLegacySpots() {
        val store = TransientDistanceLabelStore()
        val legacyWithSuffix = CampusItem(
            id = "leg_1",
            title = "Legacy Calculator",
            pickupSpot = "Main Library • 2m"
        )
        val alreadyFormatted = CampusItem(
            id = "fmt_1",
            title = "Tripod",
            pickupSpot = "KS School — Main Entrance • 240 m"
        )

        store.updateLabels(
            newLabels = mapOf(
                "leg_1" to "180 m",
                "fmt_1" to "240 m"
            ),
            activeItems = listOf(legacyWithSuffix, alreadyFormatted)
        )

        // Replaces trailing distance rather than appending twice, including across repeated reads
        assertEquals("Main Library • 180 m", store.formatSpotForItem(legacyWithSuffix))
        assertEquals("Main Library • 180 m", store.formatSpotForItem(legacyWithSuffix))
        assertEquals("KS School — Main Entrance • 240 m", store.formatSpotForItem(alreadyFormatted))
        assertEquals("KS School — Main Entrance • 240 m", store.formatSpotForItem(alreadyFormatted))

        // Original model pickupSpot remains completely unchanged
        assertEquals("Main Library • 2m", legacyWithSuffix.pickupSpot)
        assertEquals("KS School — Main Entrance • 240 m", alreadyFormatted.pickupSpot)
    }

    @Test
    fun integratesCleanlyWithCampusLocationResolverWithoutMutatingCampusItem() {
        val store = TransientDistanceLabelStore()
        val ksSchool = CampusPickupLocationDirectory.getLocationById("GU_KS_SCHOOL_MAIN_ENTRANCE")!!
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        val ksItem = CampusItem(
            id = "doc_ks",
            title = "Laptop Stand",
            pickupSpot = ksSchool.name,
            pickupLocationId = ksSchool.id
        )
        val legacyItem = CampusItem(
            id = "doc_leg",
            title = "Old Book",
            pickupSpot = "Unknown Legacy Spot",
            pickupLocationId = null
        )

        val items = listOf(ksItem, legacyItem)
        val computedLabels = items.associate { item ->
            item.id to CampusLocationResolver.formatDistanceLabel(
                CampusLocationResolver.calculateDistanceMeters(item, mainGate.latitude, mainGate.longitude)
            )
        }

        store.updateLabels(computedLabels, items)

        val formattedKs = store.formatSpotForItem(ksItem)
        assertTrue(formattedKs.startsWith("${ksSchool.name} • "))
        assertTrue(formattedKs.endsWith(" m"))
        assertEquals("Unknown Legacy Spot", store.formatSpotForItem(legacyItem))
        assertEquals(ksSchool.name, ksItem.pickupSpot)
        assertEquals("Unknown Legacy Spot", legacyItem.pickupSpot)
    }

    @Test
    fun legacyFakeDistanceSuffixIsStrippedEvenWhenDeviceLocationIsUnavailable() {
        val store = TransientDistanceLabelStore()
        val waterBottleLegacy = CampusItem(
            id = "bottle_1",
            title = "Insulated Water Bottle",
            pickupSpot = "University Canteen • 2m",
            pickupLocationId = null
        )
        val libraryKmLegacy = CampusItem(
            id = "lib_km",
            title = "Engineering Math",
            pickupSpot = "Main Library • 1.2km",
            pickupLocationId = null
        )
        val secondFloorItem = CampusItem(
            id = "floor_2",
            title = "Lab Manual",
            pickupSpot = "Main Library • 2nd Floor",
            pickupLocationId = null
        )
        val canonicalCanteenWithLiveDistance = CampusItem(
            id = "canteen_live",
            title = "Calculator",
            pickupSpot = "University Canteen — Public Entrance",
            pickupLocationId = "GU_CANTEEN_PUBLIC_ENTRANCE"
        )

        val items = listOf(
            waterBottleLegacy,
            libraryKmLegacy,
            secondFloorItem,
            canonicalCanteenWithLiveDistance
        )

        // Scenario A: Location permission denied / unavailable (no transient distance map)
        store.updateLabels(emptyMap(), items)
        assertEquals("University Canteen", store.formatSpotForItem(waterBottleLegacy))
        assertEquals("Main Library", store.formatSpotForItem(libraryKmLegacy))
        assertEquals("Main Library • 2nd Floor", store.formatSpotForItem(secondFloorItem))
        assertEquals(
            "University Canteen — Public Entrance",
            store.formatSpotForItem(canonicalCanteenWithLiveDistance)
        )

        // Scenario B: Location permission granted; genuine transient label shown for resolvable item
        store.updateLabels(mapOf("canteen_live" to "240 m"), items)
        assertEquals("University Canteen", store.formatSpotForItem(waterBottleLegacy))
        assertEquals("Main Library", store.formatSpotForItem(libraryKmLegacy))
        assertEquals("Main Library • 2nd Floor", store.formatSpotForItem(secondFloorItem))
        assertEquals(
            "University Canteen — Public Entrance • 240 m",
            store.formatSpotForItem(canonicalCanteenWithLiveDistance)
        )

        // Original model pickupSpot strings are never mutated
        assertEquals("University Canteen • 2m", waterBottleLegacy.pickupSpot)
        assertEquals("Main Library • 1.2km", libraryKmLegacy.pickupSpot)
        assertEquals("Main Library • 2nd Floor", secondFloorItem.pickupSpot)
        assertEquals("University Canteen — Public Entrance", canonicalCanteenWithLiveDistance.pickupSpot)
    }
}
