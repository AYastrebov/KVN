package com.github.kvn.engine

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Strings of a key's shape only — base64 of fixed test text; nothing here is a credential. */
private const val PRIVATE = "dGVzdC1wcml2YXRlLWtleS1ub3QtcmVhbC0wMDAwMDAwMDA="
private const val PUBLIC = "dGVzdC1wdWJsaWMta2V5LW5vdC1yZWFsLTAwMDAwMDAwMDA="

/**
 * A key as the Amnezia client writes it, made with Python's `zlib` behind
 * Qt's 4-byte length: an `amnezia-awg2` container whose `last_config` is a
 * string of JSON holding the `.conf`, with the `DNS = $PRIMARY_DNS, …` line
 * Amnezia leaves in it and a blank `I2 =`. Its keys are the fake ones above
 * (and a fake preshared key); the server is `awg.example.org:41000`.
 */
private const val AWG_KEY =
    "vpn://AAADRnicfZJhb9owEIb_ysnqR0jjANMULZMioIwWWAoTWYsrZBIDkYIT2YYUEP99OodqKh8qK9Ldc6fXfi93JkkhDc-kUJ" +
        "r4sDj_z4kPhO-kOGW8yauNRxpAeLUhPpxJzrVZJoVcZ5iTMyN1wogPjCyG0gi15ol4Y0yGaaqE1hAAdZ3vDnW8-5bHmOxNZhDAXT" +
        "QdjsPpy7I3mTXgbtbv_p70rjljMlLZgRvxJI4QQDqYn9IurZJd7r38neaj2ORiRver1rNJdvPtqutW41748QWMyccEAmhjsMukfY" +
        "KN-TsE0MF4RiEAz0YeBNDC6Be1na7bpNS1wLNNrtv0rqBle1232bqCNt6DoF2DIWr8UEC__cTMA3wNY3IRCaFwLNF-lWfJZ2Np_K" +
        "h5PDbcm3dGceeQdunxNX7Qoz_hrbFICb3lSqS3o5mf-ODh-Bo_f6WCCmGeF5VIhxH-Gtex595tgO_fo4G-TMsikwYC4NXGEe98V-" +
        "bCKdTGR4vYEgmlM22ENE9ClDzPDgLn1EGnpAGMbAttJnwn6rW4kalbykIZLFvNC-4YElwqSxAYxaVGuixVYQqs7dOSXC5vDSCpWP" +
        "N9brpfbW0qdKKy0mSFxHK_fgOE8cBWpaaIqWPPFXk1wqlY9GHF6n82Qi7_AFl0AeQ"

/** zlib of a thousand zero bytes. */
private val ZLIB_ZEROS =
    byteArrayOf(120, -100, 99, 96, 24, 5, -93, 96, 20, 12, 119, 0, 0, 3, -24, 0, 1)

/** A WireGuard `.conf` with the fake keys, for the containers built below. */
private val WG_CONF =
    """
    [Interface]
    PrivateKey = $PRIVATE
    Address = 10.9.0.2/32

    [Peer]
    PublicKey = $PUBLIC
    Endpoint = wg.example.org:51820
    """.trimIndent()

private fun wgContainer(
    container: String = "amnezia-wireguard",
    endpoint: String = "wg.example.org:51820",
): String {
    val conf = WG_CONF.replace("wg.example.org:51820", endpoint).replace("\n", "\\n")
    // last_config as an object here; the AWG key above has it as a string of JSON.
    return """{"container": "$container", "wireguard": {"last_config": {"config": "$conf"}}}"""
}

/**
 * A bare zlib stream holding [data] in one stored (level 0) block, built by
 * hand: CMF/FLG `78 01`, a final stored block (`01`, LEN and its complement,
 * little-endian), the bytes, and the big-endian Adler-32 of them.
 */
private fun storedZlib(data: ByteArray): ByteArray {
    var a = 1L
    var b = 0L
    for (byte in data) {
        a = (a + byte.toUByte().toLong()) % 65521
        b = (b + a) % 65521
    }
    val adler = (b shl 16) or a
    val len = data.size
    val header =
        byteArrayOf(
            0x78,
            0x01,
            0x01,
            len.toByte(),
            (len shr 8).toByte(),
            len.inv().toByte(),
            (len.inv() shr 8).toByte(),
        )
    val trailer = ByteArray(4) { (adler shr (24 - 8 * it)).toByte() }
    return header + data + trailer
}

/** The key the Amnezia client takes without compression: base64url of the JSON itself. */
@OptIn(ExperimentalEncodingApi::class)
private fun uncompressedKey(json: String) = "vpn://" + Base64.UrlSafe.encode(json.encodeToByteArray())

class AmneziaVpnKeyParserTest {
    @Test
    fun aCompressedKeyGivesItsAmneziaWgServer() {
        val config = assertIs<AmneziaWgConfig>(parseShareLink(AWG_KEY))
        assertEquals("awg.example.org", config.host)
        assertEquals(41000, config.port)
        assertEquals("Example AWG", config.tag)
        assertEquals(PRIVATE, config.privateKey)
        assertEquals(PUBLIC, config.peerPublicKey)
        assertEquals(4, config.jc)
        assertEquals("1000-1100", config.h1)
        assertEquals("<r 16>", config.i1)
        assertNull(config.i2)
        assertEquals(25, config.persistentKeepalive)
    }

    @Test
    fun aKeyWrappedAcrossLinesInTheStandardAlphabetIsRead() {
        val payload = AWG_KEY.removePrefix("vpn://").replace('-', '+').replace('_', '/')
        val padded = payload + "=".repeat((4 - payload.length % 4) % 4)
        val wrapped = "  vpn://" + padded.chunked(64).joinToString("\n") + "\n"
        assertEquals(parseShareLink(AWG_KEY), parseShareLink(wrapped))
    }

    @Test
    fun aFragmentNamesTheServer() {
        assertEquals("My server", parseShareLink("$AWG_KEY#My%20server").tag)
    }

    @Test
    fun anUncompressedKeyIsRead() {
        val key = uncompressedKey("""{"containers": [${wgContainer()}], "description": "Plain"}""")
        val config = assertIs<WireGuardConfig>(parseShareLink(key))
        assertEquals("wg.example.org", config.host)
        assertEquals("Plain", config.tag)
    }

    /** `{"text"` has the zlib marker `x` where Qt's 4-byte prefix ends. */
    @Test
    fun anUncompressedKeyWithXAtByteFourIsNotTakenForCompressed() {
        val key = uncompressedKey("""{"text": "note", "containers": [${wgContainer()}]}""")
        assertIs<WireGuardConfig>(parseShareLink(key))
    }

    /**
     * A stored block of 30720 bytes writes its length as `00 78`: the zlib
     * marker lands at byte 4, where Qt's prefix ends, and the first four
     * bytes read as a 2 GB declared length.
     */
    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun aBareZlibKeyWithXAtByteFourIsNotTakenForQtPrefixed() {
        val json = """{"containers": [${wgContainer()}], "description": "Stored"}"""
        val padded = json.dropLast(1) + ", \"pad\": \"" + "p".repeat(30720 - json.length - 11) + "\"}"
        val stream = storedZlib(padded.encodeToByteArray())
        assertEquals(30720, padded.encodeToByteArray().size)
        assertEquals(0x78.toByte(), stream[4])

        val config = parseShareLink("vpn://" + Base64.UrlSafe.encode(stream))
        assertEquals("Stored", config.tag)
    }

    @Test
    fun theServerJsonItselfIsReadAsAConfig() {
        val config = parseShareLink("""{"containers": [${wgContainer()}]}""")
        assertIs<WireGuardConfig>(config)
        assertEquals(51820, config.port)
    }

    @Test
    fun theDefaultContainerIsTakenWhenThereAreTwo() {
        val json =
            """{"containers": [${wgContainer("amnezia-wireguard", "one.example.org:1")},
            ${wgContainer("amnezia-awg", "two.example.org:2")}], "defaultContainer": "amnezia-awg"}"""
        assertEquals("two.example.org", parseShareLink(uncompressedKey(json)).host)
    }

    @Test
    fun twoServersAndNoDefaultAreRefused() {
        val json =
            """{"containers": [${wgContainer("amnezia-wireguard", "one.example.org:1")},
            ${wgContainer("amnezia-awg", "two.example.org:2")}], "defaultContainer": "amnezia-xray"}"""
        val error = assertFailsWith<IllegalArgumentException> { parseShareLink(uncompressedKey(json)) }
        assertTrue("more than one" in error.message.orEmpty(), error.message)
    }

    @Test
    fun theOnlyWireGuardContainerIsTakenBesideOthers() {
        val json =
            """{"containers": [{"container": "amnezia-xray", "xray": {}}, ${wgContainer()}],
            "defaultContainer": "amnezia-xray"}"""
        assertIs<WireGuardConfig>(parseShareLink(uncompressedKey(json)))
    }

    @Test
    fun aKeyWithOnlyOtherProtocolsSaysWhatItHolds() {
        val json =
            """{"containers": [{"container": "amnezia-xray", "xray": {"last_config": "{}"}},
            {"container": "amnezia-openvpn", "openvpn": {}}]}"""
        val error = assertFailsWith<IllegalArgumentException> { parseShareLink(uncompressedKey(json)) }
        assertTrue("amnezia-xray, amnezia-openvpn" in error.message.orEmpty(), error.message)
    }

    @Test
    fun aSubscriptionKeyIsRefused() {
        val json = """{"api_config": {"service_type": "amnezia-premium"}, "containers": [${wgContainer()}]}"""
        val error = assertFailsWith<IllegalArgumentException> { parseShareLink(uncompressedKey(json)) }
        assertEquals(AMNEZIA_PREMIUM_REFUSED, error.message)
    }

    @Test
    fun aPremiumConfHeadedByItsKeyImportsAsItsServer() {
        // The portal's header names the subscription; the config below it is the server.
        val config = parseShareLink("# VPN Key: vpn://AAAA\n\n; more\n$WG_CONF")
        assertIs<WireGuardConfig>(config)
        assertEquals("wg.example.org", config.host)
    }

    @Test
    fun commentsAheadOfSomethingElseAreNotAConfig() {
        assertFailsWith<IllegalArgumentException> { parseShareLink("# note\nvless://a@b:1") }
    }

    @Test
    fun aSubscriptionJsonWithoutContainersIsRefusedAsOne() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                parseShareLink("""{"api_config": {"service_type": "amnezia-premium"}, "auth_data": {}}""")
            }
        assertEquals(AMNEZIA_PREMIUM_REFUSED, error.message)
    }

    @Test
    fun anUnnamedContainerIsNotTakenForAMissingDefault() {
        val unnamed = wgContainer().replace(""""container": "amnezia-wireguard", """, "")
        val json = """{"containers": [$unnamed, ${wgContainer("amnezia-awg", "two.example.org:2")}]}"""
        val error = assertFailsWith<IllegalArgumentException> { parseShareLink(uncompressedKey(json)) }
        assertTrue("more than one" in error.message.orEmpty(), error.message)
    }

    @Test
    fun aCyrillicFragmentNamesTheServer() {
        assertEquals("Мой", parseShareLink("$AWG_KEY#%D0%9C%D0%BE%D0%B9").tag)
    }

    @Test
    fun aContainerWithoutAClientConfigIsRefused() {
        val json = """{"containers": [{"container": "amnezia-awg", "awg": {"port": "1"}}]}"""
        assertFailsWith<IllegalArgumentException> { parseShareLink(uncompressedKey(json)) }
    }

    @Test
    fun aKeyAnnouncingMoreThanTheLimitIsRefusedBeforeInflating() {
        // Qt's prefix says 2 MiB; the stream behind it is zlib of "{}".
        val error = assertFailsWith<IllegalArgumentException> { parseShareLink("vpn://ACAAAHicq64FAAF1APk") }
        assertTrue("too large" in error.message.orEmpty(), error.message)
    }

    @Test
    fun aTruncatedKeyIsRefused() {
        val half = AWG_KEY.substring(0, AWG_KEY.length / 2)
        assertFailsWith<IllegalArgumentException> { parseShareLink(half) }
    }

    @Test
    fun aKeyThatIsNotBase64IsRefused() {
        assertFailsWith<IllegalArgumentException> { parseShareLink("vpn://not base64 at all!") }
    }

    @Test
    fun inflatingStopsAtTheLimit() {
        assertContentEquals(ByteArray(1000), inflateZlib(ZLIB_ZEROS, maxSize = 1000))
        assertFailsWith<IllegalArgumentException> { inflateZlib(ZLIB_ZEROS, maxSize = 999) }
    }

    @Test
    fun aCorruptStreamIsRefused() {
        // The header's check bits no longer match.
        val corrupt = ZLIB_ZEROS.copyOf().also { it[1] = 0 }
        assertFailsWith<IllegalArgumentException> { inflateZlib(corrupt, maxSize = 1000) }
    }

    @Test
    fun aTruncatedStreamIsRefused() {
        assertFailsWith<IllegalArgumentException> { inflateZlib(ZLIB_ZEROS.copyOf(10), maxSize = 1000) }
    }
}
