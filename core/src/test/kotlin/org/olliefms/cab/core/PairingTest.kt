package org.olliefms.cab.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PairingTest {
    private val expected = PairingLink("https://fleet.example.com", "7KQ4MX2B9T")

    @Test
    fun `reads a scanned code`() {
        assertEquals(expected, PairingLink.parse("olliefms-cab://pair?server=https%3A%2F%2Ffleet.example.com&code=7KQ4M-X2B9T"))
        assertEquals("https://example.com/fms", PairingLink.parse("olliefms-cab://pair?code=7KQ4MX2B9T&server=https%3A%2F%2Fexample.com%2Ffms%2F")?.server)
    }

    @Test
    fun `takes a typed code however it is typed`() {
        assertEquals(expected, PairingLink.typed(" fleet.example.com ", "7kq4m x2b9t"))
        assertEquals("https://trial.olliefms.com", PairingLink.typed(" Trial ", "7KQ4MX2B9T")?.server)
        assertNull(PairingLink.typed("two words", "7KQ4MX2B9T"))
        assertNull(PairingLink.typed("", "7KQ4MX2B9T"))
    }

    @Test
    fun `refuses other codes, plain http and addresses that hide something`() {
        for (text in listOf(
            "https://example.com", "", "olliefms-cab://open?server=https%3A%2F%2Fa.com&code=7KQ4MX2B9T", "olliefms-cab://pair",
            "olliefms-cab://pair?server=http%3A%2F%2Ffleet.example.com&code=7KQ4MX2B9T",
            "olliefms-cab://pair?server=https%3A%2F%2Fa%40b.com&code=7KQ4MX2B9T",
            "olliefms-cab://pair?server=https%3A%2F%2Fa.com&code=SHORT",
        )) assertNull(PairingLink.parse(text), text)
        assertNull(PairingLink.typed("a.com", "7KQ4MX2B9U"), "U is not used in codes")
    }
}
