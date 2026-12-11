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
 * The shoes side is checked against `OpenConnectClientConfig` and
 * `validate_openconnect` at v0.9.3: every key below is a field there.
 */
class OpenConnectConfigTest {
    @Test
    fun aMinimalLinkTakesTheDefaults() {
        val config = assertIs<OpenConnectConfig>(parseShareLink("openconnect://alice:pw@vpn.example.org"))

        assertEquals("alice", config.username)
        assertEquals("pw", config.password)
        assertEquals("vpn.example.org", config.host)
        assertEquals(443, config.port)
        assertEquals("/", config.path)
        assertNull(config.group)
        assertNull(config.sni)
        assertTrue(config.certificatePins.isEmpty())
        assertNull(config.camouflageSecret)
        assertNull(config.tag)
        assertEquals(ServerConfig.Security.Tls, config.security)
    }

    @Test
    fun everyParameterIsRead() {
        val colons = PIN.chunked(2).joinToString(":").uppercase()
        val config =
            parseOpenConnectUrl(
                "openconnect://al%40ice:p%40ss%3Aw%23rd@vpn.example.org:4443/staff/%40home" +
                    "?group=Route%20all&sni=office.example.org&pin=$colons&camouflage=0123abcd#My%20office",
            )

        assertEquals("al@ice", config.username)
        assertEquals("p@ss:w#rd", config.password)
        assertEquals(4443, config.port)
        assertEquals("/staff/@home", config.path)
        assertEquals("Route all", config.group)
        assertEquals("office.example.org", config.sni)
        assertEquals(listOf(PIN), config.certificatePins)
        assertEquals("0123abcd", config.camouflageSecret)
        assertEquals("My office", config.tag)
    }

    @Test
    fun aPlusInAHandWrittenPathStaysAPlus() {
        // percentDecode reads '+' as a space, the query-string rule.
        assertEquals("/eng+ops", parseOpenConnectUrl("openconnect://u:p@vpn.example.org/eng+ops").path)
        // In userinfo too: a hand-written login keeps its '+'.
        val login = parseOpenConnectUrl("openconnect://a+b:p+ss@vpn.example.org")
        assertEquals("a+b", login.username)
        assertEquals("p+ss", login.password)
        // KVN's writer encodes it, and a space stays %20.
        assertEquals("a b", parseOpenConnectUrl("openconnect://a%20b:p%2Bss@vpn.example.org").username)
        assertEquals("a b", parseOpenConnectUrl("openconnect://u:p@vpn.example.org?group=a+b").group)
    }

    @Test
    fun anIpv6LiteralTakesTheDefaultPortAndKeepsItsPath() {
        val bare = parseOpenConnectUrl("openconnect://a:b@[2001:db8::1]")
        assertEquals("2001:db8::1", bare.host)
        assertEquals(443, bare.port)
        val withPath = parseOpenConnectUrl("openconnect://a:b@[2001:db8::1]:8443/group")
        assertEquals("2001:db8::1", withPath.host)
        assertEquals(8443, withPath.port)
        assertEquals("/group", withPath.path)
    }

    @Test
    fun withinTheLimitsIsAccepted() {
        // Any text but NUL: the credentials go into an XML form.
        val config = OpenConnectConfig("алиса", "x".repeat(256), "vpn.example.org", group = "g".repeat(64))
        assertEquals("алиса", config.username)
        // shoes counts bytes: 128 Cyrillic letters are 256.
        val _ = OpenConnectConfig("a", "ж".repeat(128), "vpn.example.org")
    }

    @Test
    fun whatShoesWouldRefuseIsRefusedHere() {
        val host = "vpn.example.org"
        val refused =
            listOf(
                { OpenConnectConfig("", "pw", host) },
                { OpenConnectConfig("a", "", host) },
                { OpenConnectConfig("a\u0000", "pw", host) },
                { OpenConnectConfig("a", "ж".repeat(129), host) },
                { OpenConnectConfig("a", "pw", host, group = "") },
                { OpenConnectConfig("a", "pw", host, group = "g".repeat(65)) },
                { OpenConnectConfig("a", "pw", host, path = "group") },
                { OpenConnectConfig("a", "pw", host, path = "/a b") },
                { OpenConnectConfig("a", "pw", host, path = "/a?b") },
                { OpenConnectConfig("a", "pw", host, path = "/a#b") },
                { OpenConnectConfig("a", "pw", host, path = "/" + "p".repeat(256)) },
                { OpenConnectConfig("a", "pw", host, path = "/ж") },
                { OpenConnectConfig("a", "pw", host, port = 0) },
                { OpenConnectConfig("a", "pw", "https://vpn.example.org") },
                { OpenConnectConfig("a", "pw", host, sni = "vpn.example.org/path") },
                { OpenConnectConfig("a", "pw", host, certificatePins = listOf("abcd")) },
                { OpenConnectConfig("a", "pw", host, camouflageSecret = "not a secret") },
            )
        refused.forEachIndexed { i, build ->
            assertFailsWith<IllegalArgumentException>("case $i") { build() }
        }
    }

    @Test
    fun aMinimalConfigWritesOnlyTheAccount() {
        val yaml = ShoesConfigGenerator.generate(OpenConnectConfig("alice", "pw", "vpn.example.org"), tunFd = 7)

        assertContains(yaml, "address: \"vpn.example.org:443\"")
        assertContains(yaml, "type: openconnect")
        assertContains(yaml, "username: \"alice\"")
        assertContains(yaml, "password: \"pw\"")
        // shoes' defaults are left to shoes: path "/", mtu 1280, verify on.
        for (absent in listOf(
            "tls:",
            "group:",
            "path:",
            "camouflage_secret",
            "verify",
            "mtu: 1",
            "transport:",
            "auth:",
        )) {
            assertFalse(absent in yaml, "$absent in\n$yaml")
        }
    }

    @Test
    fun groupPathSecretSniAndPinAreWritten() {
        val yaml =
            ShoesConfigGenerator.generate(
                OpenConnectConfig(
                    username = "alice",
                    password = "pw",
                    host = "vpn.example.org",
                    group = "Route all",
                    path = "/staff",
                    sni = "office.example.org",
                    certificatePins = listOf(PIN),
                    camouflageSecret = "0123abcd",
                ),
                tunFd = 7,
            )
        assertContains(yaml, "group: \"Route all\"")
        assertContains(yaml, "path: \"/staff\"")
        assertContains(yaml, "camouflage_secret: \"0123abcd\"")
        // The same tls: block as SSTP's, which shoes shares between the two.
        assertContains(
            yaml,
            "          tls:\n            sni_hostname: \"office.example.org\"\n            verify: false\n" +
                "            server_fingerprints:\n              - \"$PIN\"",
        )
    }

    @Test
    fun aResolvedHostKeepsTheNameForTheCertificate() {
        val resolved = OpenConnectConfig("alice", "pw", "vpn.example.org").withResolvedHost("203.0.113.7")
        assertIs<OpenConnectConfig>(resolved)
        assertEquals("203.0.113.7", resolved.host)
        assertEquals("vpn.example.org", resolved.sni)
    }

    @Test
    fun ipv6IsDroppedEvenWhenThePlatformCarriesIt() {
        // shoes carries v6 only when the server assigns an address, which KVN
        // cannot know before the session is up.
        val config = OpenConnectConfig("alice", "pw", "vpn.example.org")
        assertFalse(config.supportsIpv6())
        assertFalse(config.isUdpTransport)
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 7, carryIpv6 = true)
        assertFalse("8000::/1" in yaml, yaml)
        assertContains(yaml, "- masks: \"::/0\"\n      action: block")
    }

    /** The home networks a link with [query] (`?home=…`, or nothing) reads as, joined by commas. */
    private fun home(query: String) =
        parseOpenConnectUrl("openconnect://u:p@h.example$query#n").homeNetworks.joinToString(",")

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
