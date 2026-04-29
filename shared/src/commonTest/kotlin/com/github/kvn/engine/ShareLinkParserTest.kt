package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    fun routesVmessToVmessParser() {
        // Base64 of {"v":"2","ps":"test","add":"host","port":"443","id":"uuid","aid":"0","scy":"auto","net":"tcp"}
        val json = """{"v":"2","ps":"test","add":"host","port":"443","id":"uuid","aid":"0","scy":"auto","net":"tcp"}"""
        val b64 = kotlin.io.encoding.Base64.encode(json.encodeToByteArray())
        val config = parseShareLink("vmess://$b64")
        assertIs<VmessConfig>(config)
    }

    @Test
    fun routesTrojanToTrojanParser() {
        val config = parseShareLink("trojan://password@host:443#tag")
        assertIs<TrojanConfig>(config)
    }

    @Test
    fun routesShadowsocksToSsParser() {
        // SIP002: ss://base64(method:password)@host:port#tag
        val userInfo = kotlin.io.encoding.Base64.encode("aes-256-gcm:mypassword".encodeToByteArray())
        val config = parseShareLink("ss://${userInfo}@host:8388#tag")
        assertIs<ShadowsocksConfig>(config)
    }

    @Test
    fun rejectsUnknownScheme() {
        assertFailsWith<IllegalArgumentException> { parseShareLink("http://example.com") }
    }

    // ---- VMess ----

    @Test
    fun vmessBase64JsonFormat() {
        val json = """{"v":"2","ps":"My Server","add":"example.com","port":"443","id":"b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4","aid":"0","scy":"aes-128-gcm","net":"tcp","tls":"tls","sni":"example.com"}"""
        val b64 = kotlin.io.encoding.Base64.encode(json.encodeToByteArray())
        val config = parseVmessUrl("vmess://$b64")

        assertEquals("b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4", config.uuid)
        assertEquals("example.com", config.host)
        assertEquals(443, config.port)
        assertEquals("aes-128-gcm", config.cipher)
        assertEquals(0, config.alterId)
        assertEquals(ServerConfig.Security.Tls, config.security)
        assertEquals("example.com", config.sni)
        assertEquals("My Server", config.tag)
    }

    @Test
    fun vmessUriFormat() {
        val config = parseVmessUrl("vmess://uuid@host:443?security=tls&sni=host&encryption=chacha20-poly1305#tag")
        assertEquals("uuid", config.uuid)
        assertEquals("host", config.host)
        assertEquals(443, config.port)
        assertEquals(ServerConfig.Security.Tls, config.security)
        assertEquals("chacha20-poly1305", config.cipher)
        assertEquals("tag", config.tag)
    }

    @Test
    fun vmessDefaultsToNoSecurity() {
        val json = """{"v":"2","add":"host","port":"443","id":"uuid"}"""
        val b64 = kotlin.io.encoding.Base64.encode(json.encodeToByteArray())
        val config = parseVmessUrl("vmess://$b64")
        assertEquals(ServerConfig.Security.None, config.security)
        assertEquals("auto", config.cipher)
    }

    // ---- Trojan ----

    @Test
    fun trojanBasic() {
        val config = parseTrojanUrl("trojan://mypassword@server.com:443?sni=server.com#My Trojan")
        assertEquals("mypassword", config.password)
        assertEquals("server.com", config.host)
        assertEquals(443, config.port)
        assertEquals(ServerConfig.Security.Tls, config.security) // Trojan defaults to TLS
        assertEquals("server.com", config.sni)
        assertEquals("My Trojan", config.tag)
    }

    @Test
    fun trojanExplicitNone() {
        val config = parseTrojanUrl("trojan://pass@host:1234?security=none")
        assertEquals(ServerConfig.Security.None, config.security)
    }

    @Test
    fun trojanRejectsUnsupportedTransport() {
        assertFailsWith<IllegalArgumentException> {
            parseTrojanUrl("trojan://pass@host:443?type=ws")
        }
    }

    // ---- Shadowsocks ----

    @Test
    fun ssSip002Format() {
        val userInfo = kotlin.io.encoding.Base64.encode("aes-256-gcm:secret123".encodeToByteArray())
        val config = parseShadowsocksUrl("ss://${userInfo}@example.com:8388#My SS")
        assertEquals("aes-256-gcm", config.method)
        assertEquals("secret123", config.password)
        assertEquals("example.com", config.host)
        assertEquals(8388, config.port)
        assertEquals("My SS", config.tag)
    }

    @Test
    fun ssLegacyFormat() {
        val payload = kotlin.io.encoding.Base64.encode("chacha20-ietf-poly1305:password@server:8388".encodeToByteArray())
        val config = parseShadowsocksUrl("ss://$payload#Legacy")
        assertEquals("chacha20-ietf-poly1305", config.method)
        assertEquals("password", config.password)
        assertEquals("server", config.host)
        assertEquals(8388, config.port)
        assertEquals("Legacy", config.tag)
    }

    @Test
    fun ssRejectsMissingMethodPassword() {
        val payload = kotlin.io.encoding.Base64.encode("invalidformat@host:8388".encodeToByteArray())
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
    fun parseAuthorityHandlesIpv6() {
        val (host, port) = parseAuthority("[::1]:443")
        assertEquals("::1", host)
        assertEquals(443, port)
    }
}
