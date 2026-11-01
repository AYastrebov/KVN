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
    fun `a session that carries ipv6 gets a v6 address`() {
        assertEquals(listOf(TunInterface.ipv4, TunInterface.ipv6), TunInterface.addresses(carryIpv6 = true))
    }

    @Test
    fun `a session that drops ipv6 gets no v6 address but keeps the v6 route`() {
        // With a v6 address apps connect over v6 first, and shoes accepts and
        // then closes what the config blocks: Chrome showed ERR_CONNECTION_RESET
        // for every dual-stack site over SSTP. The route is what keeps v6 off
        // the physical interface, so it stays; establish() takes a v6 route
        // with no v6 address (checked on API 36, 2026-11-01).
        assertEquals(listOf(TunInterface.ipv4), TunInterface.addresses(carryIpv6 = false))
        assertTrue(TunInterface.routes.any { it.address.contains(':') }, "the v6 route must stay")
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
