package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusPickupCategory
import com.borrowbuddy.app.model.CampusPickupLocation
import com.borrowbuddy.app.model.LocationVerificationStatus
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import org.junit.Assert.*
import org.junit.Test

class ListItemPickupSelectionTest {

    @Test
    fun availablePickupLocationsExposesAllTenDirectoryEntries() {
        val available = ListItemActivity.availablePickupLocations()
        assertEquals(10, available.size)
        assertEquals(CampusPickupLocationDirectory.getAllLocations(), available)
        assertTrue(available.all { it.verificationStatus == LocationVerificationStatus.MAP_ESTIMATED })
    }

    @Test
    fun resolveValidPickupLocationAcceptsDirectorySelectionMatchingCanonicalName() {
        val library = CampusPickupLocationDirectory.getLocationById("GU_CENTRAL_LIBRARY_MAIN_ENTRANCE")
        assertNotNull(library)

        val resolved = ListItemActivity.resolveValidPickupLocation(library, library!!.name)
        assertNotNull(resolved)
        assertEquals("GU_CENTRAL_LIBRARY_MAIN_ENTRANCE", resolved?.id)
        assertEquals("Gujarat University Central Library — Main Entrance", resolved?.name)
        assertFalse(resolved!!.name.contains("•"))
    }

    @Test
    fun resolveValidPickupLocationRejectsMissingArbitraryAndMismatchedSelections() {
        val mainGate = CampusPickupLocationDirectory.getLocationById("GU_MAIN_GATE")!!

        assertNull(ListItemActivity.resolveValidPickupLocation(null, "Gujarat University — Main Gate"))
        assertNull(ListItemActivity.resolveValidPickupLocation(mainGate, null))
        assertNull(ListItemActivity.resolveValidPickupLocation(mainGate, ""))
        assertNull(ListItemActivity.resolveValidPickupLocation(mainGate, "Custom Arbitrary Text"))
        assertNull(ListItemActivity.resolveValidPickupLocation(mainGate, "${mainGate.name} • 2m"))

        val unrecognized = CampusPickupLocation(
            id = "CUSTOM_NON_DIRECTORY_ID",
            name = "Custom Spot",
            category = CampusPickupCategory.ACADEMIC_BUILDING
        )
        assertNull(ListItemActivity.resolveValidPickupLocation(unrecognized, "Custom Spot"))
    }

    @Test
    fun verificationDisclosureDisclosesPreliminaryMapStatus() {
        val defaultDisclosure = ListItemActivity.buildVerificationDisclosure(null)
        assertTrue(defaultDisclosure.contains("Preliminary map-based", ignoreCase = true))
        assertTrue(defaultDisclosure.contains("not yet field-verified", ignoreCase = true))

        val nrsLab = CampusPickupLocationDirectory.getLocationById("GU_NRS_LAB")!!
        val selectedDisclosure = ListItemActivity.buildVerificationDisclosure(nrsLab)
        assertTrue(selectedDisclosure.contains("Preliminary map-based", ignoreCase = true))
        assertTrue(selectedDisclosure.contains("not yet field-verified", ignoreCase = true))
    }
}
