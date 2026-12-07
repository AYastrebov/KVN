package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ShareLinkParserTest {
    // ---- Router ----

    @Test
    fun routesVlessToVlessParser() {
        val config = parseShareLink("vless://uuid@host:443#tag")
        assertIs<VlessConfig>(config)
    }

    @Test
    fun routesHysteria2ToHysteria2Parser() {
        assertIs<Hysteria2Config>(parseShareLink("hy2://password@host:443#tag"))
        assertIs<Hysteria2Config>(parseShareLink("hysteria2://password@host:443#tag"))
    }

    @Test
    fun routesShadowsocksToSsParser() {
        // SIP002: ss://base64(method:password)@host:port#tag
        val userInfo =
            kotlin.io.encoding.Base64
                .encode("2022-blake3-aes-256-gcm:mypassword".encodeToByteArray())
        val config = parseShareLink("ss://$userInfo@host:8388#tag")
        assertIs<ShadowsocksConfig>(config)
    }

    @Test
    fun rejectsUnknownScheme() {
        assertFailsWith<IllegalArgumentException> { parseShareLink("http://example.com") }
    }

    // ---- Removed protocols ----

    @Test
    fun vmessReportsRemovalRatherThanUnknownScheme() {
        val error =
            assertFailsWith<RemovedProtocolException> {
                parseShareLink("vmess://anything")
            }
        assertEquals("vmess://", error.scheme)
        assertTrue("VLESS" in error.message.orEmpty(), "should point at the replacement")
    }

    @Test
    fun trojanReportsRemovalRatherThanUnknownScheme() {
        val error =
            assertFailsWith<RemovedProtocolException> {
                parseShareLink("trojan://password@host:443#tag")
            }
        assertEquals("trojan://", error.scheme)
    }

    @Test
    fun mieruReportsRemovalForBothItsLinks() {
        listOf(
            "mierus://" to "mierus://user:password@example.com?port=5000&protocol=TCP",
            "mieru://" to "mieru://CpsBCgdkZWZhdWx0ElgKBWJhb3pp",
        ).forEach { (scheme, link) ->
            val error = assertFailsWith<RemovedProtocolException> { parseShareLink(link) }
            assertEquals(scheme, error.scheme)
            assertTrue("mieru" in error.message.orEmpty())
        }
    }

    @Test
    fun removedProtocolIsStillAnIllegalArgument() {
        // Callers that only catch IllegalArgumentException must keep working.
        assertFailsWith<IllegalArgumentException> { parseShareLink("vmess://anything") }
    }

    // ---- Shadowsocks ----

    @Test
    fun ssSip002Format() {
        val userInfo =
            kotlin.io.encoding.Base64
                .encode("2022-blake3-aes-256-gcm:secret123".encodeToByteArray())
        val config = parseShadowsocksUrl("ss://$userInfo@example.com:8388#My SS")
        assertEquals("2022-blake3-aes-256-gcm", config.method)
        assertEquals("secret123", config.password)
        assertEquals("example.com", config.host)
        assertEquals(8388, config.port)
        assertEquals("My SS", config.tag)
    }

    @Test
    fun ssLegacyUrlFormat() {
        // "Legacy" here is the URL shape, not the cipher.
        val payload =
            kotlin.io.encoding.Base64.encode(
                "2022-blake3-chacha20-ietf-poly1305:password@server:8388".encodeToByteArray(),
            )
        val config = parseShadowsocksUrl("ss://$payload#Legacy")
        assertEquals("2022-blake3-chacha20-ietf-poly1305", config.method)
        assertEquals("password", config.password)
        assertEquals("server", config.host)
        assertEquals(8388, config.port)
        assertEquals("Legacy", config.tag)
    }

    @Test
    fun ssRejectsLegacyAeadCipherByName() {
        // Legacy AEAD is what the GFW's active-probing attack targets; the user
        // needs to know to ask for a 2022 link, not that KVN dropped Shadowsocks.
        listOf("aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305").forEach { cipher ->
            val userInfo =
                kotlin.io.encoding.Base64
                    .encode("$cipher:secret".encodeToByteArray())
            val error =
                assertFailsWith<IllegalArgumentException> {
                    parseShadowsocksUrl("ss://$userInfo@example.com:8388")
                }
            assertTrue(cipher in error.message.orEmpty(), "message should name the cipher")
        }
    }

    // ---- Hysteria2 ----

    @Test
    fun hysteria2WithSalamanderObfs() {
        val config =
            parseHysteria2Url(
                "hy2://s3cret@example.com:443?sni=cdn.example.com&obfs=salamander" +
                    "&obfs-password=obfspw#My%20HY2",
            )
        assertEquals("s3cret", config.password)
        assertEquals("example.com", config.host)
        assertEquals(443, config.port)
        assertEquals("cdn.example.com", config.sni)
        assertEquals("obfspw", config.obfsPassword)
        assertTrue(config.verify)
        assertEquals("My HY2", config.tag)
    }

    @Test
    fun hysteria2PortRangeBecomesPortHopping() {
        val config = parseHysteria2Url("hy2://s3cret@203.0.113.10:20000-50000")

        assertEquals("20000-50000", config.portHopping)
        // shoes never dials this once hopping is set, but the latency
        // probe and the server list still need a number.
        assertEquals(20000, config.port)
    }

    @Test
    fun hysteria2PortListAndMixedSpecsAreAccepted() {
        assertEquals(
            "1234,5678,9012",
            parseHysteria2Url("hy2://p@203.0.113.10:1234,5678,9012").portHopping,
        )

        val mixed = parseHysteria2Url("hy2://p@203.0.113.10:1234,5000-6000,7044")
        assertEquals("1234,5000-6000,7044", mixed.portHopping)
        assertEquals(1234, mixed.port)
    }

    @Test
    fun hysteria2SinglePortLeavesPortHoppingUnset() {
        assertEquals(null, parseHysteria2Url("hy2://s3cret@example.com:443").portHopping)
    }

    /**
     * shoes rejects a malformed spec at config load, which on a phone is a
     * tunnel that never starts. Failing here names the spec instead.
     */
    @Test
    fun hysteria2RejectsAMalformedPortSpec() {
        listOf(
            "hy2://p@203.0.113.10:50000-20000", // high before low
            "hy2://p@203.0.113.10:0-500", // 0 is not a port
            "hy2://p@203.0.113.10:80-99999", // above 65535
            "hy2://p@203.0.113.10:80-90-100", // not a range
            "hy2://p@203.0.113.10:http", // not numeric at all
        ).forEach { url ->
            assertFailsWith<IllegalArgumentException>("expected $url to be rejected") {
                parseHysteria2Url(url)
            }
        }
    }

    @Test
    fun ipLiteralsAreToldApartFromHostnames() {
        listOf("203.0.113.10", "0.0.0.0", "255.255.255.255", "::1", "2001:db8::1")
            .forEach { assertTrue(isIpLiteral(it), "expected $it to be an IP literal") }

        listOf("example.com", "1.2.3", "1.2.3.4.5", "999.1.1.1", "a.b.c.d", "")
            .forEach { assertFalse(isIpLiteral(it), "expected $it not to be an IP literal") }
    }

    @Test
    fun hysteria2WithoutObfs() {
        val config = parseHysteria2Url("hy2://s3cret@example.com:443")
        assertEquals(null, config.obfsPassword)
        assertEquals(null, config.sni)
    }

    @Test
    fun hysteria2InsecureDisablesVerify() {
        assertTrue(!parseHysteria2Url("hy2://pw@h:443?insecure=1").verify)
        assertTrue(!parseHysteria2Url("hy2://pw@h:443?insecure=true").verify)
    }

    @Test
    fun hysteria2RejectsNonSalamanderObfs() {
        // A silently ignored obfs is indistinguishable from an unreachable server.
        assertFailsWith<IllegalArgumentException> {
            parseHysteria2Url("hy2://pw@h:443?obfs=gecko&obfs-password=x")
        }
    }

    @Test
    fun hysteria2RequiresObfsPasswordWhenObfsRequested() {
        assertFailsWith<IllegalArgumentException> {
            parseHysteria2Url("hy2://pw@h:443?obfs=salamander")
        }
    }

    @Test
    fun ssRejectsMissingMethodPassword() {
        val payload =
            kotlin.io.encoding.Base64
                .encode("invalidformat@host:8388".encodeToByteArray())
        assertFailsWith<IllegalArgumentException> { parseShadowsocksUrl("ss://$payload") }
    }

    // ---- Helpers ----

    @Test
    fun percentDecodeWorks() {
        assertEquals("hello world", percentDecode("hello%20world"))
        assertEquals("a/b", percentDecode("a%2Fb"))
        assertEquals("a b", percentDecode("a+b")) // + → space in query strings
    }

    @Test
    fun percentDecodeReadsUtf8() {
        assertEquals("Мой сервер", percentDecode("%D0%9C%D0%BE%D0%B9%20%D1%81%D0%B5%D1%80%D0%B2%D0%B5%D1%80"))
        assertEquals("aA", percentDecode("a%41"))
        assertEquals("100%", percentDecode("100%"))
        assertEquals("%-1x", percentDecode("%-1x"))
    }

    @Test
    fun parseAuthorityHandlesIpv6() {
        val (host, port) = parseAuthority("[::1]:443")
        assertEquals("::1", host)
        assertEquals(443, port)
    }
}
