package com.github.kvn.engine

import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.protocolLabel
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fake values throughout: the shape of a Phobos panel's client `.conf`. */
class PhobosConfigTest {
    private val conf =
        """
        [Interface]
        PrivateKey = cHJpdmF0ZS1rZXktb2YtdGhlLWNsaWVudC0wMDAwMDA=
        Address = 10.25.0.4/32, fd00:25::4/128
        MTU = 1420
        DNS = 9.9.9.9

        [Peer]
        PublicKey = cHVibGljLWtleS1vZi10aGUtc2VydmVyLTAwMDAwMDA=
        PresharedKey = cHJlc2hhcmVkLWtleS1mb3ItdGhlLXBlZXItMDAwMDA=
        AllowedIPs = 0.0.0.0/0, ::/0
        PersistentKeepalive = 0
        Endpoint = 127.0.0.1:13255

        [instance]
        source-if = 127.0.0.1
        source-lport = 13255
        target = 203.0.113.9:51824
        key = not-a-real-preset-key/with+symbols=
        masking = MEDIA
        obfuscate-bytes = 16
        max-dummy = 40
        verbose = error
        idle-timeout = 300
        """.trimIndent()

    @Test
    fun `a Phobos conf dials the obfuscator target and not the loopback endpoint`() {
        val parsed = assertIs<WireGuardConfig>(parseShareLink(conf))
        assertEquals("203.0.113.9", parsed.host)
        assertEquals(51824, parsed.port)
        val phobos = assertIs<PhobosObfuscation>(parsed.phobos)
        assertEquals("not-a-real-preset-key/with+symbols=", phobos.key)
        assertEquals(PhobosObfuscation.Masking.MEDIA, phobos.masking)
        assertEquals(40, phobos.maxDummy)
        assertEquals(16L, phobos.obfuscateBytes)
        assertNull(phobos.mediaPt)
        assertNull(phobos.mediaSsrc)
        assertNull(phobos.mediaClock)
        assertEquals(1420, parsed.mtu)
        assertEquals(listOf("10.25.0.4/32", "fd00:25::4/128"), parsed.localAddresses)
    }

    @Test
    fun `the writer keeps the obfuscation and the text parses back the same`() {
        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(conf))
        val written = writeWireGuardConfig(parsed)
        assertTrue("[instance]" in written, written)
        assertTrue("target = 203.0.113.9:51824" in written, written)
        assertTrue("Endpoint = 203.0.113.9:51824" in written, written)
        assertFalse("source-lport" in written, written)
        assertEquals(parsed, parseWireGuardConfig(written))
    }

    @Test
    fun `the generator writes the phobos block with only the values the preset sets`() {
        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(conf))
        val lines = ShoesConfigGenerator.generate(parsed, tunFd = 1).lines().map(String::trim)
        assertTrue("type: wireguard" in lines)
        assertTrue("phobos:" in lines)
        assertTrue("key: \"not-a-real-preset-key/with+symbols=\"" in lines, lines.joinToString("\n"))
        assertTrue("masking: media" in lines)
        assertTrue("max_dummy: 40" in lines)
        assertTrue("obfuscate_bytes: 16" in lines)
        assertFalse(lines.any { it.startsWith("media_") }, lines.joinToString("\n"))
    }

    @Test
    fun `plain WireGuard gets no phobos block`() {
        val plain = assertIs<WireGuardConfig>(parseWireGuardConfig(conf)).copy(phobos = null)
        assertFalse("phobos:" in ShoesConfigGenerator.generate(plain, tunFd = 1))
        assertFalse("[instance]" in writeWireGuardConfig(plain))
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun phobosLink(
        text: String,
        name: String,
    ): String {
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(text.encodeToByteArray())
        return "phobos://$payload#$name"
    }

    @Test
    fun `a phobos link reads its conf and its name and drops the panel's none padding`() {
        val padded =
            conf
                .replace("MTU = 1420", "MTU = none")
                .replace("PresharedKey = cHJlc2hhcmVkLWtleS1mb3ItdGhlLXBlZXItMDAwMDA=", "PresharedKey = none")
                .replace("masking = MEDIA", "masking = NONE")
        val parsed = assertIs<WireGuardConfig>(parseShareLink(phobosLink(padded, "Mobil%20phone")))
        assertEquals("Mobil phone", parsed.tag)
        assertNull(parsed.presharedKey)
        assertEquals(1280, parsed.mtu)
        // NONE is a setting, not the panel's padding.
        assertEquals(PhobosObfuscation.Masking.NONE, parsed.phobos?.masking)
        assertEquals("203.0.113.9", parsed.host)
    }

    @Test
    fun `a phobos link named none has no name`() {
        assertNull(parseShareLink(phobosLink(conf, "none")).tag)
    }

    @Test
    fun `a phobos link without an instance section is refused`() {
        val plain = conf.substringBefore("[instance]").replace("127.0.0.1:13255", "203.0.113.9:51820")
        assertFailsWith<IllegalArgumentException> { parseShareLink(phobosLink(plain, "x")) }
    }

    @Test
    fun `a Phobos SOCKS5 client is refused since it is a local proxy`() {
        val socks =
            """
            [instance]
            mode = socks5
            role = client
            target = vpn.example.com:51824
            key = k
            masking = MEDIA

            [socks5]
            login = a
            password = b
            """.trimIndent()
        val linkError = assertFailsWith<IllegalArgumentException> { parseShareLink(phobosLink(socks, "x")) }
        assertTrue("SOCKS5" in linkError.message.orEmpty(), linkError.message)
        val withWg = conf.replace("[instance]\n", "[instance]\nmode = socks5\n")
        val error = assertFailsWith<IllegalArgumentException> { parseWireGuardConfig(withWg) }
        assertTrue("SOCKS5" in error.message.orEmpty())
    }

    @Test
    fun `AmneziaWG keys with a Phobos instance are refused`() {
        val awg = conf.replace("MTU = 1420", "MTU = 1420\nJc = 4")
        assertFailsWith<IllegalArgumentException> { parseWireGuardConfig(awg) }
    }

    @Test
    fun `a value outside the reference range is refused at import`() {
        listOf(
            "max-dummy = 40" to "max-dummy = 2000",
            "masking = MEDIA" to "masking = QUIC",
            "max-dummy = 40" to "max-dummy = lots",
        ).forEach { (from, to) ->
            assertFailsWith<IllegalArgumentException>(to) { parseWireGuardConfig(conf.replace(from, to)) }
        }
    }

    @Test
    fun `mode wg is the reference's alias for wireguard`() {
        listOf("wg", "WG", "wireguard").forEach { mode ->
            val parsed = parseWireGuardConfig(conf.replace("[instance]\n", "[instance]\nmode = $mode\n"))
            assertNotNull(assertIs<WireGuardConfig>(parsed).phobos, mode)
        }
    }

    @Test
    fun `media-ssrc reads C-style hex and octal and is kept in decimal`() {
        mapOf("0x12345678" to 305419896L, "0X1f" to 31L, "010" to 8L, "0" to 0L, "4294967295" to 4294967295L)
            .forEach { (raw, expected) ->
                val text = conf.replace("max-dummy = 40", "max-dummy = 40\nmedia-ssrc = $raw")
                val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(text))
                assertEquals(expected, parsed.phobos?.mediaSsrc, raw)
                assertTrue("media-ssrc = $expected" in writeWireGuardConfig(parsed), raw)
            }
        listOf("0x100000000", "4294967296", "09", "0xZZ").forEach { raw ->
            assertFailsWith<IllegalArgumentException>(raw) {
                parseWireGuardConfig(conf.replace("max-dummy = 40", "max-dummy = 40\nmedia-ssrc = $raw"))
            }
        }
    }

    @Test
    fun `an out-of-range number is refused rather than wrapped into range`() {
        // 4294967336 is 2^32 + 40: narrowed to Int first, it would read as 40.
        listOf("max-dummy = 4294967336", "media-pt = 4294967297", "media-clock = 4294967297").forEach { line ->
            assertFailsWith<IllegalArgumentException>(line) {
                parseWireGuardConfig(conf.replace("max-dummy = 40", line))
            }
        }
    }

    @Test
    fun `the key and obfuscate-bytes follow what shoes accepts`() {
        assertFailsWith<IllegalArgumentException> {
            parseWireGuardConfig(conf.replace("key = not-a-real-preset-key/with+symbols=", "key = " + "я".repeat(128)))
        }
        assertFailsWith<IllegalArgumentException> {
            parseWireGuardConfig(conf.replace("obfuscate-bytes = 16", "obfuscate-bytes = 2147483648"))
        }
        val _ = parseWireGuardConfig(conf.replace("obfuscate-bytes = 16", "obfuscate-bytes = 2147483647"))
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun `a standard-base64 payload ending in a slash keeps its last character`() {
        // Find a key whose conf, with the key line last, encodes in the
        // standard alphabet to a payload ending in `/`: trimming that would
        // lose the key's last bits.
        val withoutKey = conf.replace("key = not-a-real-preset-key/with+symbols=\n", "")
        val (key, payload) =
            (0..9999)
                .asSequence()
                .map { "k$it?" }
                .map { key ->
                    val text = "$withoutKey\nkey = $key"
                    key to Base64.withPadding(Base64.PaddingOption.ABSENT).encode(text.encodeToByteArray())
                }.first { (_, payload) -> payload.endsWith('/') }
        val parsed = assertIs<WireGuardConfig>(parseShareLink("phobos://$payload#x"))
        assertEquals(key, parsed.phobos?.key)
    }

    @Test
    fun `a slash an app appended to the link is dropped`() {
        val parsed = assertIs<WireGuardConfig>(parseShareLink(phobosLink(conf, "x").replace("#x", "/#x")))
        assertEquals("not-a-real-preset-key/with+symbols=", parsed.phobos?.key)
    }

    @Test
    fun `an inline comment in the instance section is cut off as the reference does`() {
        val commented =
            conf
                .replace("masking = MEDIA", "masking = MEDIA # RTP framing")
                .replace("key = not-a-real-preset-key/with+symbols=", "key = shared-secret # from the panel")
        val phobos = assertNotNull(assertIs<WireGuardConfig>(parseWireGuardConfig(commented)).phobos)
        assertEquals(PhobosObfuscation.Masking.MEDIA, phobos.masking)
        assertEquals("shared-secret", phobos.key)
    }

    @Test
    fun `a key with a hash is refused since no server can hold one`() {
        assertFailsWith<IllegalArgumentException> { PhobosObfuscation(key = "abc#def") }
    }

    @Test
    fun `tls masking frames nothing over UDP and reads as none`() {
        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(conf.replace("masking = MEDIA", "masking = tls")))
        assertEquals(PhobosObfuscation.Masking.NONE, parsed.phobos?.masking)
    }

    @Test
    fun `the obfuscation never prints its key`() {
        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(conf))
        assertFalse("not-a-real-preset-key" in parsed.phobos.toString())
    }

    @Test
    fun `the node bar names the obfuscation`() {
        assertEquals("WireGuard · Phobos", SavedConfig(id = "p", displayName = "p", shareLink = conf).protocolLabel())
    }
}
