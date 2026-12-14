package ru.crown.finance.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationTest {
    @Test fun orderAndEmptySelectionArePreserved() {
        assertEquals(listOf(Section.Bonuses, Section.Reports), parsePins("Bonuses,Reports"))
        assertEquals(emptyList<Section>(), parsePins(""))
    }

    @Test fun invalidSettingsCannotDisplaceFixedDestinations() {
        for (invalid in listOf(null, "Missing", "Protection", "Operations", "History,History", "Bonuses,Reports,Directory,Periods")) {
            assertEquals(defaultPins, parsePins(invalid))
        }
    }
}
