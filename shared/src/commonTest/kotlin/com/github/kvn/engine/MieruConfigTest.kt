package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The link grammar is from mieru's own `docs/client-install.md`; the example
 * below is the one that file publishes, with its traffic-pattern blob trimmed.
 */
class MieruConfigTest {
    private val published =
        "mierus://baozi:manlianpenfen@1.2.3.4?handshake-mode=HANDSHAKE_NO_WAIT&mtu=1400" +
            "&multiplexing=MULTIPLEXING_HIGH&port=6666&port=9998-9999&port=6489&port=4896" +
            "&profile=default&protocol=TCP&protocol=TCP&protocol=UDP&protocol=UDP"

    @Test
    fun parsesThePublishedExample() {
        val config = parseMieruUrl(published)

        assertEquals("baozi", config.username)
        assertEquals("manlianpenfen", config.password)
        assertEquals("1.2.3.4", config.host)
        // First TCP pair. 9998-9999 is also TCP but comes second.
        assertEquals(6666, config.port)
        assertEquals("default", config.tag)
    }

    @Test
    fun routesThroughParseShareLink() {
        assertIs<MieruConfig>(parseShareLink(published))
    }

    /**
     * Ports and protocols pair by position, so picking a port without reading
     * the protocol beside it could hand shoes a UDP port it cannot speak.
     */
    @Test
    fun picksTheFirstTcpPortNotTheFirstPort() {
        val config =
            parseMieruUrl("mierus://u:p@example.com?profile=x&port=5000&protocol=UDP&port=6000&protocol=TCP")

        assertEquals(6000, config.port)
    }

    @Test
    fun takesTheFirstPortOfARange() {
        val config = parseMieruUrl("mierus://u:p@example.com?profile=x&port=9998-9999&protocol=TCP")

        assertEquals(9998, config.port)
    }

    /** shoes implements mieru over TCP only; its UDP transport is refused. */
    @Test
    fun rejectsAServerAdvertisingOnlyUdp() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                parseMieruUrl("mierus://u:p@example.com?profile=x&port=5000&protocol=UDP")
            }
        assertTrue("TCP" in error.message.orEmpty())
    }

    @Test
    fun rejectsMismatchedPortAndProtocolCounts() {
        assertFailsWith<IllegalArgumentException> {
            parseMieruUrl("mierus://u:p@example.com?profile=x&port=1&port=2&protocol=TCP")
        }
    }

    /** The standard link is protobuf; the message names the command that avoids it. */
    @Test
    fun refusesTheStandardBase64LinkWithAUsefulMessage() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                parseMieruUrl("mieru://CpsBCgdkZWZhdWx0ElgKBWJhb3pp")
            }
        assertTrue("mieru export config simple" in error.message.orEmpty())
    }

    @Test
    fun rejectsMalformedLinks() {
        listOf(
            "mierus://noatsign?profile=x&port=1&protocol=TCP",
            "mierus://nopassword@example.com?profile=x&port=1&protocol=TCP",
            "mierus://u:p@example.com?profile=x",
            "mierus://u:p@example.com?profile=x&port=0&protocol=TCP",
            "mierus://u:p@example.com?profile=x&port=99999&protocol=TCP",
        ).forEach { url ->
            assertFailsWith<IllegalArgumentException>("expected $url to be rejected") {
                parseMieruUrl(url)
            }
        }
    }

    /**
     * These four are local performance choices, not wire formats both ends must
     * agree on, so dropping them degrades gracefully rather than silently
     * breaking a tunnel. `multiplexing` in particular defaults to on in mieru,
     * so rejecting it would refuse nearly every real link.
     */
    @Test
    fun ignoresTheClientSideOnlyParameters() {
        val config = parseMieruUrl(published)
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)

        // The link's own values, not the substrings: the TUN block legitimately
        // carries an `mtu:` of its own for the virtual device.
        listOf("MULTIPLEXING_HIGH", "HANDSHAKE_NO_WAIT", "1400", "traffic-pattern").forEach {
            assertTrue(it !in yaml, "expected $it not to reach the shoes config")
        }
    }

    @Test
    fun emitsTheShoesMieruBlock() {
        val yaml = ShoesConfigGenerator.generate(parseMieruUrl(published), tunFd = 42)

        assertTrue("type: mieru" in yaml)
        assertTrue("username: \"baozi\"" in yaml)
        assertTrue("password: \"manlianpenfen\"" in yaml)
        // mieru owns its transport: no wrapping TLS layer, no transport line.
        assertTrue("type: tls" !in yaml)
        assertTrue("transport:" !in yaml)
    }
}
