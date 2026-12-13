package com.github.kvn.session

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.VlessConfig
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BY_NAME = "vless://00000000-0000-0000-0000-000000000000@proxy.example:443?security=tls"
private const val BY_LITERAL =
    "vless://00000000-0000-0000-0000-000000000000@203.0.113.9:443?security=tls&sni=proxy.example"

private val WG_V4_ONLY =
    """
    [Interface]
    PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
    Address = 10.0.0.2/32

    [Peer]
    PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
    Endpoint = 203.0.113.9:51820
    AllowedIPs = 0.0.0.0/0, ::/0
    """.trimIndent()

class TunnelPlanTest {
    private val cloudflare = DnsChoice.Preset(DnsProvider.Cloudflare)

    @Test
    fun `a plan without resolution hands the engine the host as named`() {
        val plan = TunnelPlan.of(TunnelPlan.parse(BY_NAME), cloudflare, platformCarriesIpv6 = false)
        assertEquals("proxy.example", plan.config.host)
        assertEquals("proxy.example", plan.excludeAddress)
        assertEquals("proxy.example", plan.named)
        assertEquals(cloudflare.let { listOf("1.1.1.1", "1.0.0.1") }, plan.dnsServers)
        assertTrue("address: \"proxy.example:443\"" in plan.yaml())
    }

    @Test
    fun `the YAML carries the descriptor it is asked for`() {
        val plan = TunnelPlan.of(TunnelPlan.parse(BY_NAME), cloudflare, platformCarriesIpv6 = true)
        assertTrue(plan.yaml(tunFd = 42).startsWith("- device_fd: 42"))
        assertTrue(plan.yaml().startsWith("- device_fd: 0"))
    }

    @Test
    fun `IPv6 is carried only when the platform offers it and the peer can deliver it`() {
        // A proxy's server may have no v6 egress, and nothing in the link says.
        val proxy = TunnelPlan.of(TunnelPlan.parse(BY_NAME), cloudflare, platformCarriesIpv6 = true)
        assertFalse(proxy.carryIpv6)
        assertTrue("- masks: \"::/0\"" in proxy.yaml())
        assertEquals("dropped: the server is not known to carry IPv6", proxy.ipv6Note(platformCarriesIpv6 = true))
        val dualStack = WG_V4_ONLY.replace("Address = 10.0.0.2/32", "Address = 10.0.0.2/32, fd00::2/128")
        assertTrue(TunnelPlan.of(TunnelPlan.parse(dualStack), cloudflare, platformCarriesIpv6 = true).carryIpv6)
        assertFalse(TunnelPlan.of(TunnelPlan.parse(dualStack), cloudflare, platformCarriesIpv6 = false).carryIpv6)
        val v4Peer = TunnelPlan.of(TunnelPlan.parse(WG_V4_ONLY), cloudflare, platformCarriesIpv6 = true)
        assertFalse(v4Peer.carryIpv6)
        assertEquals("dropped: the server is not known to carry IPv6", v4Peer.ipv6Note(platformCarriesIpv6 = true))
        assertEquals("dropped by the platform's routes", v4Peer.ipv6Note(platformCarriesIpv6 = false))
        assertTrue("- masks: \"::/0\"" in v4Peer.yaml())
    }

    /** A literal in the link passes the strict resolver on every target, so the resolved path is testable without DNS. */
    @Test
    fun `a resolved plan for a link naming a literal keeps the literal and the SNI`() =
        runTest {
            val plan = TunnelPlan.resolved(TunnelPlan.parse(BY_LITERAL), cloudflare, platformCarriesIpv6 = true)
            assertEquals("203.0.113.9", plan.excludeAddress)
            assertEquals("proxy.example", assertIs<VlessConfig>(plan.config).sni)
            assertEquals("203.0.113.9", plan.named)
        }

    @Test
    fun `a custom resolver is what the platform advertises`() {
        val custom = DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111")
        val plan = TunnelPlan.of(TunnelPlan.parse(BY_NAME), custom, platformCarriesIpv6 = true)
        assertEquals(listOf("2606:4700:4700::1111"), plan.dnsServers)
    }

    @Test
    fun `a router whose own DNS answers is advertised as the stand-in and an override as itself`() {
        val router = OpenConnectConfig("u", "p", "203.0.113.9")
        val own = TunnelPlan.of(router, DnsChoice.Default, platformCarriesIpv6 = false)
        assertEquals(listOf("10.0.0.1"), own.dnsServers)
        assertEquals(
            listOf("1.1.1.1", "1.0.0.1"),
            TunnelPlan.of(router, cloudflare, platformCarriesIpv6 = false).dnsServers,
        )
        val named = TunnelPlan.of(router.copy(host = "router.example"), DnsChoice.Default, platformCarriesIpv6 = false)
        assertEquals(listOf("1.1.1.1", "1.0.0.1"), named.dnsServers)
    }

    @Test
    fun `an IPv6 resolver is refused wherever IPv6 is not carried and the reason names why`() {
        val v6 = DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111")
        val dualStack =
            TunnelPlan.parse(WG_V4_ONLY.replace("Address = 10.0.0.2/32", "Address = 10.0.0.2/32, fd00::2/128"))
        assertEquals(null, TunnelPlan.refusedResolver(dualStack, v6, platformCarriesIpv6 = true))
        assertEquals(
            ResolverRefusal("2606:4700:4700::1111", ResolverRefusal.Reason.PLATFORM_DROPS_IPV6),
            TunnelPlan.refusedResolver(dualStack, v6, platformCarriesIpv6 = false),
        )
        // A proxy's server is not known to reach v6, so its resolver must be v4.
        val proxy = TunnelPlan.parse(BY_NAME)
        assertEquals(
            ResolverRefusal.Reason.PEER_HAS_NO_IPV6,
            TunnelPlan.refusedResolver(proxy, v6, platformCarriesIpv6 = true)?.reason,
        )
        val byPeer = TunnelPlan.refusedResolver(TunnelPlan.parse(WG_V4_ONLY), v6, platformCarriesIpv6 = true)
        assertEquals(ResolverRefusal.Reason.PEER_HAS_NO_IPV6, byPeer?.reason)
        assertTrue("no IPv6 address" in byPeer!!.message() && "2606:4700:4700::1111" in byPeer.message())
        assertEquals(null, TunnelPlan.refusedResolver(proxy, cloudflare, platformCarriesIpv6 = false))
    }

    @Test
    fun `a link that does not parse throws from parse and not later`() {
        assertFailsWith<IllegalArgumentException> { TunnelPlan.parse("not a share link") }
    }

    @Test
    fun `the log names a home network when one is set`() {
        val sstp = TunnelPlan.parse("sstp://u:p@203.0.113.9?home=192.168.1.0/24#n")
        assertEquals(
            "home network 192.168.1.0/24 through the tunnel",
            TunnelPlan.of(sstp, cloudflare, platformCarriesIpv6 = true).homeNetworkNote,
        )
        assertNull(TunnelPlan.of(TunnelPlan.parse(BY_NAME), cloudflare, platformCarriesIpv6 = true).homeNetworkNote)
        val two = TunnelPlan.parse("sstp://u:p@203.0.113.9?home=192.168.1.0/24,10.9.0.0/16#n")
        assertEquals(
            "home networks 192.168.1.0/24, 10.9.0.0/16 through the tunnel",
            TunnelPlan.of(two, cloudflare, platformCarriesIpv6 = true).homeNetworkNote,
        )
    }
}
