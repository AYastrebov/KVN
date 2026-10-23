package com.github.kvn.androidApp.vpn

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The two halves of the fix for `docs/known-issues-ipv6-leak.md`, "What fix 1
 * broke": a dual-stack answer must not hand the exclusion route an IPv6
 * address when a v4 one exists, and whatever address it gets, the route must
 * be a host route of that address's own family.
 */
class ProxyAddressTest {
    private val v4 = InetAddress.getByName("203.0.113.7")
    private val v6 = InetAddress.getByName("2001:db8::7")

    @Test
    fun `prefers the A record when the resolver ranks AAAA first`() {
        // RFC 6724 ordering on a dual-stack device: the v6 answer comes first.
        assertEquals(v4, ProxyAddress.resolve("proxy.example") { arrayOf(v6, v4) })
    }

    @Test
    fun `uses the AAAA record only when it is all there is`() {
        assertEquals(v6, ProxyAddress.resolve("proxy.example") { arrayOf(v6) })
    }

    @Test
    fun `a literal passes through untouched`() {
        assertEquals(v4, ProxyAddress.resolve("203.0.113.7"))
        assertEquals(v6, ProxyAddress.resolve("2001:db8::7"))
    }

    @Test
    fun `an empty answer is an error that names the host`() {
        val failure =
            assertFailsWith<IllegalStateException> {
                ProxyAddress.resolve("nowhere.example") { emptyArray() }
            }
        assertEquals("no address for nowhere.example", failure.message)
    }

    @Test
    fun `the exclusion is a host route in the address's own family`() {
        assertEquals(32, ProxyAddress.prefixLength(v4))
        assertEquals(128, ProxyAddress.prefixLength(v6))
    }
}
