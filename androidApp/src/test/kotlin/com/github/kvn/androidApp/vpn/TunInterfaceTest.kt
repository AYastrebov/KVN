package com.github.kvn.androidApp.vpn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * These pin the leak fix from `docs/known-issues-ipv6-leak.md`. The tunnel used
 * to carry an IPv4 default route and nothing else, which let IPv6 leave over the
 * physical interface with the device's real address while the UI said Connected.
 */
class TunInterfaceTest {
    @Test
    fun `captures both address families`() {
        val families = TunInterface.routes.map { it.address.contains(':') }.toSet()
        assertEquals(
            setOf(false, true),
            families,
            "The tunnel must route both IPv4 and IPv6. A family with no route is " +
                "not blocked, it is ignored — and ignored traffic leaves over the " +
                "physical interface carrying the real address.",
        )
    }

    @Test
    fun `both routes are default routes`() {
        // A partial route would capture some of a family and leak the rest, which
        // is harder to notice than leaking all of it.
        TunInterface.routes.forEach { route ->
            assertEquals(
                0,
                route.prefixLength,
                "Route ${route.address}/${route.prefixLength} is not a default route",
            )
        }
    }

    @Test
    fun `every routed family has an address on the interface`() {
        // VpnService rejects a route whose family the interface holds no address
        // for, so these two lists have to agree or establish() throws.
        val routed = TunInterface.routes.map { it.address.contains(':') }.toSet()
        val addressed = TunInterface.addresses.map { it.address.contains(':') }.toSet()
        assertEquals(addressed, routed, "A routed family with no interface address fails establish()")
    }

    @Test
    fun `the ipv6 address is unique-local`() {
        // Inside fc00::/7, which the generated config blocks outright. The address
        // exists so the v6 route is accepted, not so anything can be reached from it.
        assertTrue(
            TunInterface.ipv6.address.startsWith("fd") || TunInterface.ipv6.address.startsWith("fc"),
            "Expected a ULA inside fc00::/7, got ${TunInterface.ipv6.address}",
        )
    }

    @Test
    fun `the tunnel is unmetered`() {
        assertFalse(
            TunInterface.METERED,
            "A VPN of an app targeting Q or later is metered by default, so every app " +
                "behind it holds back large transfers even on Wi-Fi. Unmetered makes it " +
                "inherit meteredness from the network under it.",
        )
    }

    @Test
    fun `the ipv4 address matches the one the generated config declares`() {
        // ShoesConfigGenerator hardcodes 10.0.0.2/255.255.255.0 for the TUN entry;
        // if these drift the engine and the interface disagree about the tunnel.
        assertEquals("10.0.0.2", TunInterface.ipv4.address)
        assertEquals(24, TunInterface.ipv4.prefixLength)
    }
}
