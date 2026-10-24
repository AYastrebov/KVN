package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The engine must dial the literal the platform excluded from the tunnel,
 * and a TLS server must still be greeted by its name; REALITY keeps whatever the link said.
 */
class ResolvedHostTest {
    private val vless = parseShareLink("vless://00000000-0000-0000-0000-000000000000@proxy.example:443?security=tls")

    @Test
    fun `the literal replaces the host and a TLS config keeps the name as SNI`() {
        val resolved = assertIs(vless.withResolvedHost("203.0.113.9"))
        assertEquals("203.0.113.9", resolved.host)
        assertEquals("proxy.example", resolved.sni)
        assertEquals(443, resolved.port)
    }

    @Test
    fun `an explicit SNI is kept over the hostname`() {
        val withSni =
            parseShareLink(
                "vless://00000000-0000-0000-0000-000000000000@proxy.example:443?security=tls&sni=cdn.example",
            )
        assertEquals("cdn.example", assertIs(withSni.withResolvedHost("203.0.113.9")).sni)
    }

    @Test
    fun `an explicit empty SNI counts as absent and the hostname is kept for verification`() {
        val emptySni =
            parseShareLink(
                "vless://00000000-0000-0000-0000-000000000000@proxy.example:443?security=tls&sni=",
            )
        assertEquals("", assertIs(emptySni).sni)
        assertEquals("proxy.example", assertIs(emptySni.withResolvedHost("203.0.113.9")).sni)
    }

    @Test
    fun `a Hysteria2 link with an empty SNI keeps the hostname for verification`() {
        val emptySni = parseShareLink("hy2://s3cret@proxy.example:443?sni=") as Hysteria2Config
        assertEquals("", emptySni.sni)
        val resolved = emptySni.withResolvedHost("203.0.113.9") as Hysteria2Config
        assertEquals("203.0.113.9", resolved.host)
        assertEquals("proxy.example", resolved.sni)
    }

    /**
     * REALITY's name is the camouflage site in the server's `serverNames`,
     * carried by the link's `sni=` when there is one. The proxy's own
     * hostname is never that site, so it must not be invented as the SNI
     * (it was, briefly, in #18 — the server would fall through to its
     * decoy and the handshake would never happen).
     */
    @Test
    fun `REALITY without an SNI stays without one`() {
        val reality =
            parseShareLink(
                "vless://00000000-0000-0000-0000-000000000000@proxy.example:443?security=reality&pbk=k&sid=01",
            )
        val resolved = assertIs(reality.withResolvedHost("203.0.113.9"))
        assertEquals("203.0.113.9", resolved.host)
        assertNull(resolved.sni)
    }

    @Test
    fun `a compressed IPv6 literal in the link is a literal and is left alone`() {
        val v6 = parseShareLink("vless://00000000-0000-0000-0000-000000000000@[2001:db8::1]:443?security=tls")
        // A resolver hands the same address back expanded; that is not a hostname.
        assertSame(v6, v6.withResolvedHost("2001:db8:0:0:0:0:0:1"))
        assertNull(assertIs(v6).sni)
    }

    @Test
    fun `a plain VLESS config gets no SNI from the rewrite`() {
        val plain = parseShareLink("vless://00000000-0000-0000-0000-000000000000@proxy.example:80?security=none")
        assertNull(assertIs(plain.withResolvedHost("203.0.113.9")).sni)
    }

    @Test
    fun `a WireGuard endpoint is replaced and nothing else moves`() {
        val wg =
            WireGuardConfig(
                privateKey = "priv",
                peerPublicKey = "pub",
                localAddresses = listOf("10.0.0.2/32"),
                host = "wg.example",
                port = 51820,
            )
        assertEquals(wg.copy(host = "203.0.113.9"), wg.withResolvedHost("203.0.113.9"))
    }

    @Test
    fun `a link that already names a literal is left as it is`() {
        val literal = parseShareLink("vless://00000000-0000-0000-0000-000000000000@203.0.113.9:443?security=tls")
        assertSame(literal, literal.withResolvedHost("203.0.113.9"))
        assertNull(assertIs(literal).sni)
    }

    private fun assertIs(config: ServerConfig): VlessConfig = config as VlessConfig
}
