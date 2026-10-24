package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The choice that keeps the proxy's exclusion route in the family the
 * tunnel can afford — the one `ProxyAddress.choose` used to pin on Android,
 * now made once for every platform.
 */
class PreferIpv4Test {
    @Test
    fun `prefers the A record when the resolver ranks AAAA first`() {
        assertEquals("203.0.113.5", preferIpv4(listOf("2001:db8::5", "203.0.113.5")))
    }

    @Test
    fun `uses the AAAA record only when it is all there is`() {
        assertEquals("2001:db8::5", preferIpv4(listOf("2001:db8::5")))
    }

    @Test
    fun `an empty answer is no address`() {
        assertNull(preferIpv4(emptyList()))
    }
}
