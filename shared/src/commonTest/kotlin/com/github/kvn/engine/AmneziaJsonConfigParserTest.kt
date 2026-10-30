package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Strings of a key's shape only — base64 of fixed test text; nothing here is a credential. */
private const val PRIVATE = "dGVzdC1wcml2YXRlLWtleS1ub3QtcmVhbC0wMDAwMDAwMDA="
private const val PUBLIC = "dGVzdC1wdWJsaWMta2V5LW5vdC1yZWFsLTAwMDAwMDAwMDA="
private const val PRESHARED = "dGVzdC1wcmVzaGFyZWQta2V5LW5vdC1yZWFsLTAwMDAwMDA="
private const val HEADER_KEY = "dGVzdC1oZWFkZXIta2V5LW5vdC1yZWFsLTAwMDAwMDAwMDA="

/** The export's shape with every AmneziaWG 3.1 parameter present, as the Amnezia client writes it; the values are made up. */
private val AWG_JSON =
    """
    {
      "address": ["10.7.0.2/32", "fd00:7::2/128"],
      "content_padding_addition": "0-32",
      "h1": "100000-100100",
      "h2": "200000-200100",
      "h3": "300000-300100",
      "h4": "400000-400100",
      "header_protection_key": "$HEADER_KEY",
      "i1": "<b 0xdeadbeef><r 8>",
      "i2": "<r 7>",
      "i3": "<r 9><t>",
      "i4": "<r 11>",
      "i5": "<t><r 13>",
      "jc": 3,
      "jmax": 80,
      "jmin": 40,
      "keepalive_timeout": "10-20",
      "max_handshake_attempts": "7",
      "mtu": 1380,
      "peers": [
        {
          "address": "awg.example.org",
          "allowed_ips": ["0.0.0.0/0", "::/0"],
          "persistent_keepalive_interval": 15,
          "port": 40000,
          "preshared_key": "$PRESHARED",
          "public_key": "$PUBLIC"
        }
      ],
      "private_key": "$PRIVATE",
      "reject_after_time": "180-190",
      "rekey_after_time": "120-130",
      "rekey_timeout": "6",
      "s1": 20,
      "s2": 30,
      "s3": 12,
      "s4": 14,
      "tag": "awg-example",
      "type": "awg",
      "useIntegratedTun": false
    }
    """.trimIndent()

class AmneziaJsonConfigParserTest {
    @Test
    fun readsEveryAmneziaParameterOutOfTheExport() {
        val config = assertIs<AmneziaWgConfig>(parseAmneziaJsonConfig(AWG_JSON))

        assertEquals(PRIVATE, config.privateKey)
        assertEquals(listOf("10.7.0.2/32", "fd00:7::2/128"), config.localAddresses)
        assertEquals(1380, config.mtu)
        assertEquals(3, config.jc)
        assertEquals(40, config.jmin)
        assertEquals(80, config.jmax)
        assertEquals(20, config.s1)
        assertEquals(30, config.s2)
        assertEquals(12, config.s3)
        assertEquals(14, config.s4)
        assertEquals("100000-100100", config.h1)
        assertEquals("400000-400100", config.h4)
        assertEquals("<b 0xdeadbeef><r 8>", config.i1)
        assertEquals("<t><r 13>", config.i5)
        assertEquals(HEADER_KEY, config.headerProtectionKey)
        assertEquals("0-32", config.contentPaddingAddition)
        assertEquals("120-130", config.rekeyAfterTime)
        assertEquals("6", config.rekeyTimeout)
        assertEquals("180-190", config.rejectAfterTime)
        assertEquals("10-20", config.keepaliveTimeout)
        assertEquals("7", config.maxHandshakeAttempts)

        assertEquals("awg.example.org", config.host)
        assertEquals(40000, config.port)
        assertEquals(PUBLIC, config.peerPublicKey)
        assertEquals(PRESHARED, config.presharedKey)
        assertEquals(listOf("0.0.0.0/0", "::/0"), config.allowedIps)
        assertEquals(15, config.persistentKeepalive)
        assertEquals("awg-example", config.tag)
    }

    @Test
    fun theShareLinkParserRoutesAJsonObjectHere() {
        assertIs<AmneziaWgConfig>(parseShareLink("  \n$AWG_JSON\n"))
    }

    @Test
    fun aPlainWireGuardExportIsWireGuard() {
        val json =
            """
            {"type": "wireguard", "private_key": "$PRIVATE", "address": "10.0.0.2/32", "dns": ["1.1.1.1"],
             "peers": [{"address": "2001:db8::1", "port": 51820, "public_key": "$PUBLIC", "allowed_ips": ["0.0.0.0/0"]}]}
            """.trimIndent()
        val config = assertIs<WireGuardConfig>(parseAmneziaJsonConfig(json))

        assertEquals("2001:db8::1", config.host, "a v6 literal endpoint is bracketed for the INI step and unwrapped")
        assertEquals(51820, config.port)
        assertEquals(listOf("10.0.0.2/32"), config.localAddresses)
        assertNull(config.presharedKey)
        assertNull(config.tag)
    }

    /** Keeping only the first peer would drop the others without a word. */
    @Test
    fun aSecondPeerIsRefused() {
        val json =
            """
            {"private_key": "$PRIVATE", "address": "10.0.0.2/32",
             "peers": [{"endpoint": "one.example.org:1", "public_key": "$PUBLIC"},
                       {"endpoint": "two.example.org:2", "public_key": "$PUBLIC"}]}
            """.trimIndent()
        val error = assertFailsWith<IllegalArgumentException> { parseAmneziaJsonConfig(json) }
        assertEquals(MORE_THAN_ONE_PEER, error.message)
    }

    @Test
    fun anExplicitEndpointWins() {
        val json =
            """
            {"private_key": "$PRIVATE", "address": "10.0.0.2/32",
             "peers": [{"endpoint": "named.example.org:1234", "address": "ignored.example.org", "port": 9, "public_key": "$PUBLIC"}]}
            """.trimIndent()
        val config = parseAmneziaJsonConfig(json)
        assertEquals("named.example.org", config.host)
        assertEquals(1234, config.port)
    }

    @Test
    fun aBlankValueIsAbsentLikeInTheIni() {
        val json =
            """
            {"type": "awg", "private_key": "$PRIVATE", "address": "10.0.0.2/32", "jc": 4, "jmin": 10, "jmax": 50, "i2": "",
             "peers": [{"address": "awg.example.org", "port": 1, "public_key": "$PUBLIC", "preshared_key": ""}]}
            """.trimIndent()
        val config = assertIs<AmneziaWgConfig>(parseAmneziaJsonConfig(json))
        assertNull(config.i2)
        assertNull(config.presharedKey)
    }

    /** An explicit `null` is absent too — not the literal text "null" a primitive would read as. */
    @Test
    fun anExplicitNullIsAbsent() {
        val json =
            """
            {"type": "awg", "private_key": "$PRIVATE", "address": "10.0.0.2/32", "jc": 2, "jmin": 10, "jmax": 50,
             "i1": null, "header_protection_key": null, "tag": null,
             "peers": [{"endpoint": null, "address": "awg.example.org", "port": 1, "public_key": "$PUBLIC",
                        "preshared_key": null, "persistent_keepalive_interval": null}]}
            """.trimIndent()
        val config = assertIs<AmneziaWgConfig>(parseAmneziaJsonConfig(json))
        assertNull(config.i1)
        assertNull(config.headerProtectionKey)
        assertNull(config.presharedKey)
        assertNull(config.persistentKeepalive)
        assertNull(config.tag)
        assertEquals("awg.example.org", config.host, "a null endpoint falls back to address and port")
        assertEquals(1, config.port)
    }

    @Test
    fun aTagGivenByTheCallerBeatsTheExports() {
        assertEquals("mine", parseAmneziaJsonConfig(AWG_JSON, tag = "mine").tag)
    }

    @Test
    fun anotherTunnelTypeIsRefusedByName() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                parseAmneziaJsonConfig("""{"type": "openvpn", "private_key": "$PRIVATE", "peers": []}""")
            }
        assertTrue("openvpn" in error.message.orEmpty(), error.message)
    }

    @Test
    fun aMissingPeerIsRefused() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                parseAmneziaJsonConfig("""{"type": "awg", "private_key": "$PRIVATE", "address": "10.0.0.2/32"}""")
            }
        assertTrue("peers" in error.message.orEmpty(), error.message)
    }

    @Test
    fun somethingThatIsNotAJsonObjectIsRefused() {
        assertFailsWith<IllegalArgumentException> { parseAmneziaJsonConfig("{not json") }
        assertFailsWith<IllegalArgumentException> { parseAmneziaJsonConfig("[1, 2]") }
    }
}
