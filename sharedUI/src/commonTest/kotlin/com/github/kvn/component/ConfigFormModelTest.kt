package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.MieruConfig
import com.github.kvn.engine.NaiveProxyConfig
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigFormModelTest {
    // ---- Which configs the form may open ----

    @Test
    fun protocolsTheFormModelsRoundTripToThemselves() {
        assertEquals(
            FormProtocol.VLESS,
            VlessConfig("u", "h", 1, ServerConfig.Security.None).formProtocolOrNull(),
        )
        assertEquals(FormProtocol.HYSTERIA2, Hysteria2Config("p", "h", 1).formProtocolOrNull())
        assertEquals(
            FormProtocol.SHADOWSOCKS,
            ShadowsocksConfig("2022-blake3-aes-256-gcm", "p", "h", 1).formProtocolOrNull(),
        )
    }

    @Test
    fun formerlyReadOnlyProtocolsNowMap() {
        // These two used to return null, which showed NotEditableCard. Now
        // every parseable config has a form; NotEditableCard remains only for
        // links that do not parse at all (removed protocols).
        assertEquals(FormProtocol.NAIVEPROXY, NaiveProxyConfig("u", "p", "h", 1).formProtocolOrNull())
        assertEquals(FormProtocol.MIERU, MieruConfig("u", "p", "h", 1).formProtocolOrNull())
    }

    @Test
    fun tunnelProtocolsMapToTheTunnelForm() {
        assertEquals(
            FormProtocol.WIREGUARD,
            WireGuardConfig(
                privateKey = "priv",
                peerPublicKey = "pub",
                localAddresses = listOf("10.8.0.2/32"),
                host = "h",
                port = 1,
            ).formProtocolOrNull(),
        )
        assertEquals(
            FormProtocol.AMNEZIAWG,
            AmneziaWgConfig(
                privateKey = "priv",
                peerPublicKey = "pub",
                localAddresses = listOf("10.8.0.2/32"),
                jc = 4,
                host = "h",
                port = 1,
            ).formProtocolOrNull(),
        )
    }

    // ---- Link round-trips ----

    @Test
    fun vlessRealitySurvivesTheRoundTrip() {
        val input =
            FormInput(
                protocol = FormProtocol.VLESS,
                host = "example.com",
                port = 443,
                name = "Tokyo",
                uuid = "b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4",
                vlessSecurity = VlessSecurity.REALITY,
                realityPublicKey = "xL7GkFQZ1cVBmU0nKgYb3sVXWZfE2dPq9hRtJ4mNaCo",
                realityShortId = "0123456789abcdef",
                vision = true,
                sni = "www.microsoft.com",
            )

        val parsed = assertIs<VlessConfig>(parseShareLink(input.toShareLink()))
        assertEquals("b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4", parsed.uuid)
        assertEquals("example.com", parsed.host)
        assertEquals(443, parsed.port)
        val reality = assertIs<ServerConfig.Security.Reality>(parsed.security)
        assertEquals("xL7GkFQZ1cVBmU0nKgYb3sVXWZfE2dPq9hRtJ4mNaCo", reality.publicKey)
        assertEquals("0123456789abcdef", reality.shortId)
        assertEquals("www.microsoft.com", parsed.sni)
        assertEquals("xtls-rprx-vision", parsed.flow)
        assertEquals("Tokyo", parsed.tag)
    }

    @Test
    fun vlessTlsAndPlainSurviveTheRoundTrip() {
        val base =
            FormInput(
                protocol = FormProtocol.VLESS,
                host = "example.com",
                port = 443,
                name = "S",
                uuid = "b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4",
                sni = "example.com",
            )
        val tls =
            assertIs<VlessConfig>(
                parseShareLink(base.copy(vlessSecurity = VlessSecurity.TLS).toShareLink()),
            )
        assertEquals(ServerConfig.Security.Tls, tls.security)
        assertEquals("xtls-rprx-vision", tls.flow)

        val none =
            assertIs<VlessConfig>(
                parseShareLink(base.copy(vlessSecurity = VlessSecurity.NONE).toShareLink()),
            )
        assertEquals(ServerConfig.Security.None, none.security)
        // Vision is an XTLS flow; without a TLS-family layer it means nothing.
        assertNull(none.flow)
    }

    @Test
    fun hysteria2SalamanderObfsSurvivesTheRoundTrip() {
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "example.com",
                port = 443,
                name = "HY2",
                password = "s3cret",
                sni = "cdn.example.com",
                obfsPassword = "obfspw",
            )
        val parsed = assertIs<Hysteria2Config>(parseShareLink(input.toShareLink()))
        assertEquals("s3cret", parsed.password)
        assertEquals("cdn.example.com", parsed.sni)
        assertEquals("obfspw", parsed.obfsPassword)
    }

    @Test
    fun hysteria2WithoutObfsEmitsNoQueryString() {
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "example.com",
                port = 443,
                name = "HY2",
                password = "s3cret",
            )
        val link = input.toShareLink()
        assertFalse("?" in link, link)
        assertIs<Hysteria2Config>(parseShareLink(link))
    }

    @Test
    fun shadowsocksSurvivesTheRoundTrip() {
        val input =
            FormInput(
                protocol = FormProtocol.SHADOWSOCKS,
                host = "example.com",
                port = 8388,
                name = "SS",
                ssMethod = "2022-blake3-aes-256-gcm",
                ssPassword = "a3ZuLWhpc3RvcnktcGxhY2Vob2xkZXIta2V5LTAwMDk=",
            )
        val parsed = assertIs<ShadowsocksConfig>(parseShareLink(input.toShareLink()))
        assertEquals("2022-blake3-aes-256-gcm", parsed.method)
        assertEquals("a3ZuLWhpc3RvcnktcGxhY2Vob2xkZXIta2V5LTAwMDk=", parsed.password)
        assertEquals(8388, parsed.port)
    }

    // ---- Completeness gating ----

    @Test
    fun vlessWithoutUuidIsIncomplete() {
        // An empty UUID used to be filled with a random one, producing a server
        // that authenticates against nothing.
        val input =
            FormInput(
                protocol = FormProtocol.VLESS,
                host = "h",
                port = 443,
                name = "S",
                vlessSecurity = VlessSecurity.TLS,
            )
        assertFalse(input.isComplete())
        assertTrue(input.copy(uuid = "u").isComplete())
    }

    @Test
    fun realityWithoutKeyPairIsIncomplete() {
        val input =
            FormInput(
                protocol = FormProtocol.VLESS,
                host = "h",
                port = 443,
                name = "S",
                uuid = "u",
                vlessSecurity = VlessSecurity.REALITY,
            )
        assertFalse(input.isComplete())
        assertFalse(input.copy(realityPublicKey = "pbk").isComplete())
        assertTrue(input.copy(realityPublicKey = "pbk", realityShortId = "sid").isComplete())
    }

    @Test
    fun credentialsAreRequiredForOtherProtocols() {
        val hy2 = FormInput(FormProtocol.HYSTERIA2, "h", 443, "S")
        assertFalse(hy2.isComplete())
        assertTrue(hy2.copy(password = "p").isComplete())

        val ss = FormInput(FormProtocol.SHADOWSOCKS, "h", 8388, "S", ssMethod = "2022-blake3-aes-256-gcm")
        assertFalse(ss.isComplete())
        assertTrue(ss.copy(ssPassword = "p").isComplete())
    }

    @Test
    fun hysteria2PortHoppingAndInsecureSurviveTheRoundTrip() {
        // The field-loss bug this task fixes: both settings were silently
        // stripped by an edit that touched neither.
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "203.0.113.7",
                port = 20000,
                name = "HY2",
                password = "s3cret",
                portHopping = "20000-50000",
                insecure = true,
            )
        val link = input.toShareLink()

        assertTrue(":20000-50000" in link, link)
        val parsed = assertIs<Hysteria2Config>(parseShareLink(link))
        assertEquals("20000-50000", parsed.portHopping)
        assertEquals(20000, parsed.port)
        assertFalse(parsed.verify)
    }

    @Test
    fun hysteria2WithoutHoppingStillWritesASinglePortAuthority() {
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "example.com",
                port = 443,
                name = "HY2",
                password = "s3cret",
            )
        val parsed = assertIs<Hysteria2Config>(parseShareLink(input.toShareLink()))

        assertEquals(443, parsed.port)
        assertNull(parsed.portHopping)
        assertTrue(parsed.verify)
    }

    @Test
    fun hysteria2HostilePasswordRoundTrips() {
        // The parser percent-decodes the password; the writer must encode it
        // or a password containing @ or # mis-splits the link.
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "example.com",
                port = 443,
                name = "HY2",
                password = "p@ss:w#rd",
            )
        val parsed = assertIs<Hysteria2Config>(parseShareLink(input.toShareLink()))

        assertEquals("p@ss:w#rd", parsed.password)
    }

    @Test
    fun hysteria2InvalidPortHoppingIsIncomplete() {
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "203.0.113.7",
                port = 443,
                name = "HY2",
                password = "p",
            )
        assertTrue(input.isComplete())
        assertTrue(input.copy(portHopping = "20000-50000").isComplete())
        assertFalse(input.copy(portHopping = "not-ports").isComplete())
        assertFalse(input.copy(portHopping = "50000-20000").isComplete())
    }

    @Test
    fun naiveProxySurvivesTheRoundTrip() {
        val input =
            FormInput(
                protocol = FormProtocol.NAIVEPROXY,
                host = "example.com",
                port = 443,
                name = "Naive",
                username = "alice",
                password = "p@ss:w#rd",
            )
        val parsed = assertIs<NaiveProxyConfig>(parseShareLink(input.toShareLink()))

        assertEquals("alice", parsed.username)
        assertEquals("p@ss:w#rd", parsed.password)
        assertEquals("example.com", parsed.host)
        assertEquals(443, parsed.port)
        // The parser always derives SNI from the host; the link cannot carry
        // a divergent one, which is why the form shows no SNI field.
        assertEquals("example.com", parsed.sni)
        assertEquals("Naive", parsed.tag)
    }

    @Test
    fun mieruSurvivesTheRoundTrip() {
        val input =
            FormInput(
                protocol = FormProtocol.MIERU,
                host = "example.com",
                port = 2027,
                name = "Mieru",
                username = "bob@example.com",
                password = "s3:cr@t",
            )
        val link = input.toShareLink()

        // mieru's grammar: the port rides in the query, paired with its
        // transport; the authority is the bare host.
        assertTrue("?port=2027&protocol=TCP" in link, link)
        val parsed = assertIs<MieruConfig>(parseShareLink(link))
        assertEquals("bob@example.com", parsed.username)
        assertEquals("s3:cr@t", parsed.password)
        assertEquals("example.com", parsed.host)
        assertEquals(2027, parsed.port)
        assertEquals("Mieru", parsed.tag)
    }

    @Test
    fun naiveProxyAndMieruRequireBothCredentials() {
        val naive = FormInput(FormProtocol.NAIVEPROXY, "h", 443, "N")
        assertFalse(naive.isComplete())
        assertFalse(naive.copy(username = "u").isComplete())
        assertTrue(naive.copy(username = "u", password = "p").isComplete())

        val mieru = FormInput(FormProtocol.MIERU, "h", 443, "M")
        assertFalse(mieru.isComplete())
        assertFalse(mieru.copy(password = "p").isComplete())
        assertTrue(mieru.copy(username = "u", password = "p").isComplete())
    }

    @Test
    fun nameAndHostAreAlwaysRequired() {
        val complete = FormInput(FormProtocol.HYSTERIA2, "h", 443, "S", password = "p")
        assertTrue(complete.isComplete())
        assertFalse(complete.copy(name = "  ").isComplete())
        assertFalse(complete.copy(host = "").isComplete())
    }
}
