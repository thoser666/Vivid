package com.vivid.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Testet den Bedienmodus (#473): robustes Parsen des gespeicherten Namens und
 * der Standard Easy fuer alles Unbekannte (aeltere Installationen haben den
 * Schluessel noch nicht, ein spaeterer Modus darf die App nicht ohne Oberflaeche
 * lassen).
 */
class UiModeTest {

    @Test
    fun `fromName liest beide Modi case-insensitive`() {
        assertEquals(UiMode.EASY, UiMode.fromName("EASY"))
        assertEquals(UiMode.EASY, UiMode.fromName("easy"))
        assertEquals(UiMode.STUDIO, UiMode.fromName("STUDIO"))
        assertEquals(UiMode.STUDIO, UiMode.fromName("Studio"))
    }

    @Test
    fun `fromName faellt auf EASY bei unbekannt oder null zurueck`() {
        assertEquals(UiMode.EASY, UiMode.fromName("PRODUCTION"))
        assertEquals(UiMode.EASY, UiMode.fromName(""))
        assertEquals(UiMode.EASY, UiMode.fromName(null))
    }
}
