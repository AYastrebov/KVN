package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A certificate fingerprint's shape only; it names no certificate. */
private val PIN = "0d4c2a9f6b1e3d5c" + "ab".repeat(24)

/**
 * The shoes side is checked against `SstpClientConfig` and `validate_sstp`
 * at v0.9.1: every key below is a field there, and `auth` is a list, never
 * a scalar.
 */
class SstpConfigTest {
    @Test
    fun aMinimalLinkTakesTheDefaults() {
        val config = assertIs<SstpConfig>(parseShareLink("sstp://alice:pw@vpn.example.org"))

        assertEquals("alice", config.username)
        assertEquals("pw", config.password)
        assertEquals("vpn.example.org", config.host)
        assertEquals(443, config.port)
        assertNull(config.sni)
        assertTrue(config.certificatePins.isEmpty())
        assertNull(config.camouflageSecret)
        assertFalse(config.allowPap)
        assertNull(config.tag)
        assertEquals(ServerConfig.Security.Tls, config.security)
    }

    @Test
    fun everyParameterIsRead() {
        val colons = PIN.chunked(2).joinToString(":").uppercase()
        val config =
            parseSstpUrl(
                "sstp://CORP%5Calice:p%40ss%3Aw%23rd@vpn.example.org:4443/" +
                    "?sni=office.example.org&pin=$colons,${"cd".repeat(32)}&camouflage=0123abcd&pap=1#My%20office",
            )

        assertEquals("CORP\\alice", config.username)
        assertEquals("p@ss:w#rd", config.password)
        assertEquals(4443, config.port)
        assertEquals("office.example.org", config.sni)
        assertEquals(listOf(PIN, "cd".repeat(32)), config.certificatePins)
        assertEquals("0123abcd", config.camouflageSecret)
        assertTrue(config.allowPap)
        assertEquals("My office", config.tag)
    }

    @Test
    fun aPlusInAHandWrittenLoginStaysAPlus() {
        val config = parseSstpUrl("sstp://a+b:p+ss@vpn.example.org")
        assertEquals("a+b", config.username)
        assertEquals("p+ss", config.password)
    }

    @Test
    fun withinTheLimitsIsAccepted() {
        assertEquals(256, parseSstpUrl("sstp://alice:${"x".repeat(256)}@vpn.example.org").password.length)
        // Without PAP the password is counted in UTF-16 units, not bytes.
        assertEquals(200, parseSstpUrl("sstp://alice:${"ж".repeat(200)}@vpn.example.org").password.length)
        assertEquals("_sstp.vpn-1.example.org", parseSstpUrl("sstp://a:p@_sstp.vpn-1.example.org").host)
    }

    /** What `openssl x509 -fingerprint -sha256` prints, pasted whole. */
    @Test
    fun aPinPastedFromOpensslIsRead() {
        val printed = "SHA256 Fingerprint=" + PIN.chunked(2).joinToString(":").uppercase()
        assertEquals(PIN, SstpConfig.normalizePin(printed))
    }

    @Test
    fun anIpv6LiteralWithoutAPortTakesTheDefault() {
        val config = parseSstpUrl("sstp://u:p@[2001:db8::1]")
        assertEquals("2001:db8::1", config.host)
        assertEquals(443, config.port)
        assertEquals(8443, parseSstpUrl("sstp://u:p@[2001:db8::1]:8443").port)
    }

    @Test
    fun whatShoesWouldRefuseIsRefusedHere() {
        for (link in listOf(
            "sstp://vpn.example.org",
            "sstp://alice@vpn.example.org",
            "sstp://alice:@vpn.example.org",
            "sstp://%D0%B0:pw@vpn.example.org",
            "sstp://alice:pw@vpn.example.org?pin=abcd",
            // A pin label with nothing after it is a pin that is wrong, not none.
            "sstp://alice:pw@vpn.example.org?pin=SHA256%20Fingerprint%3D",
            "sstp://alice:pw@vpn.example.org?pin=%3A",
            "sstp://alice:pw@203.0.113.007",
            "sstp://alice:pw@vpn.example.org?sni=%2B1.2.3.4",
            "sstp://alice:pw@vpn.example.org?camouflage=a%20b",
            "sstp://alice:pw@vpn.example.org:70000",
            "sstp://alice:pw@vpn.example.org/sstp:443",
            "sstp://alice:pw@vpn.example.org?sni=https://vpn.example.org",
            "sstp://alice:${"x".repeat(257)}@vpn.example.org",
            // PAP sends each credential behind a one-byte length: 200
            // Cyrillic letters are 400 bytes.
            "sstp://alice:${"ж".repeat(200)}@vpn.example.org?pap=1",
        )) {
            assertFailsWith<IllegalArgumentException>(link) { parseShareLink(link) }
        }
    }

    @Test
    fun aMinimalConfigWritesNoTlsBlock() {
        val yaml = ShoesConfigGenerator.generate(SstpConfig("alice", "pw", "vpn.example.org"), tunFd = 7)

        assertContains(yaml, "address: \"vpn.example.org:443\"")
        assertContains(yaml, "type: sstp")
        assertContains(yaml, "username: \"alice\"")
        assertContains(yaml, "password: \"pw\"")
        for (absent in listOf("tls:", "auth:", "camouflage_secret", "verify", "mtu: 1", "transport:")) {
            assertFalse(absent in yaml, "$absent in\n$yaml")
        }
    }

    @Test
    fun aPinTurnsTheChainCheckOff() {
        val yaml =
            ShoesConfigGenerator.generate(
                SstpConfig("alice", "pw", "vpn.example.org", certificatePins = listOf(PIN)),
                tunFd = 7,
            )
        // shoes refuses verify: false without a pin, so the two only ever come together.
        assertContains(yaml, "          tls:\n            verify: false\n            server_fingerprints:\n")
        assertContains(yaml, "              - \"$PIN\"")
    }

    @Test
    fun papSecretAndSniAreWritten() {
        val yaml =
            ShoesConfigGenerator.generate(
                SstpConfig(
                    username = "alice",
                    password = "pw",
                    host = "vpn.example.org",
                    sni = "office.example.org",
                    camouflageSecret = "0123abcd",
                    allowPap = true,
                ),
                tunFd = 7,
            )
        assertContains(yaml, "auth: [\"mschapv2\", \"pap\"]")
        assertContains(yaml, "camouflage_secret: \"0123abcd\"")
        assertContains(yaml, "tls:\n            sni_hostname: \"office.example.org\"\n")
        assertFalse("verify" in yaml, yaml)
    }

    @Test
    fun aResolvedHostKeepsTheNameForTheCertificate() {
        val resolved = SstpConfig("alice", "pw", "vpn.example.org").withResolvedHost("203.0.113.7")
        assertIs<SstpConfig>(resolved)
        assertEquals("203.0.113.7", resolved.host)
        assertEquals("vpn.example.org", resolved.sni)
        val named = SstpConfig("a", "p", "vpn.example.org", sni = "office.example.org")
        assertEquals("office.example.org", assertIs<SstpConfig>(named.withResolvedHost("203.0.113.7")).sni)
    }

    /** shoes refuses the server's IPv6CP, so v6 is dropped however the platform routes it. */
    @Test
    fun ipv6IsDroppedEvenWhenThePlatformCarriesIt() {
        val config = SstpConfig("alice", "pw", "vpn.example.org")
        assertFalse(config.supportsIpv6())
        assertFalse(config.isUdpTransport)
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 7, carryIpv6 = true)
        assertFalse("8000::/1" in yaml, yaml)
        assertContains(yaml, "- masks: \"::/0\"\n      action: block")
    }

    /** The home networks a link with [query] (`?home=…`, or nothing) reads as, joined by commas. */
    private fun home(query: String) = parseSstpUrl("sstp://u:p@h.example$query#n").homeNetworks.joinToString(",")

    @Test
    fun aHomeNetworkIsRead() = assertEquals("192.168.1.0/24", home("?home=192.168.1.0%2F24"))

    @Test
    fun hostBitsInTheLinkAreCleared() = assertEquals("192.168.1.0/24", home("?home=192.168.1.1/24"))

    @Test
    fun aLinkWithoutHomeHasNone() {
        assertEquals("", home(""))
        assertEquals("", home("?home="))
    }

    @Test
    fun severalHomeNetworksAreRead() =
        assertEquals("192.168.1.0/24,10.9.0.0/16", home("?home=192.168.1.0%2F24%2C10.9.0.0%2F16"))

    @Test
    fun overlappingHomeNetworksAreRefused() {
        val e = assertFailsWith<IllegalArgumentException> { home("?home=192.168.0.0/16,192.168.1.0/24") }
        assertContains(e.message.orEmpty(), "must not overlap each other")
    }

    @Test
    fun aPublicHomeNetworkIsRefused() {
        val e = assertFailsWith<IllegalArgumentException> { home("?home=8.8.8.0/24") }
        assertContains(e.message.orEmpty(), "must lie inside")
    }
}
