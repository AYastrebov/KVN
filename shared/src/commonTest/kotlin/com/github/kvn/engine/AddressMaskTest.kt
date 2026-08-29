package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AddressMaskTest {
    @Test
    fun ipv4WithAndWithoutPort() {
        assertEquals("•••.•••.•••.•••", maskAddress("45.153.48.240"))
        assertEquals("•••.•••.•••.•••:•••••", maskAddress("45.153.48.240:32949"))
    }

    @Test
    fun hostnamesKeepOnlyTheirDots() {
        assertEquals("•••.•••.•••", maskAddress("vpn.example.com"))
        assertEquals("•••.•••.•••:•••••", maskAddress("vpn.example.com:443"))
        assertEquals("•••", maskAddress("localhost"))
    }

    @Test
    fun ipv6IsMaskedWhole() {
        // Unbracketed: the colons belong to the address, so no port can be
        // split off without guessing — and a wrong guess would leak a segment.
        assertEquals("•••", maskAddress("2001:db8::1"))
        assertEquals("[•••]", maskAddress("[2001:db8::1]"))
        assertEquals("[•••]:•••••", maskAddress("[2001:db8::1]:443"))
    }

    @Test
    fun segmentWidthIsIndependentOfInputLength() {
        // A length-preserving mask would still disclose the address's shape.
        assertEquals(maskAddress("1.1.1.1"), maskAddress("255.255.255.255"))
        assertEquals(maskAddress("a.example.com"), maskAddress("verylonghost.example.com"))
    }

    @Test
    fun noOriginalCharacterSurvives() {
        val masked = maskAddress("45.153.48.240:32949")
        listOf("45", "153", "48", "240", "32949").forEach {
            assertFalse(masked.contains(it), "mask must not leak '$it': $masked")
        }
    }

    @Test
    fun blankInputIsLeftAlone() {
        assertEquals("", maskAddress(""))
        assertEquals("", maskAddress("   "))
    }
}
