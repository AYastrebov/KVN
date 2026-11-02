package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class VlessUrlParserTest {

    @Test
    fun `parses VLESS plain TLS`() {
        val cfg = parseVlessUrl(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?security=tls&sni=example.com#tag-name"
        )
        assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", cfg.uuid)
        assertEquals("example.com", cfg.host)
        assertEquals(443, cfg.port)
        assertEquals(ServerConfig.Security.Tls, cfg.security)
        assertEquals("example.com", cfg.sni)
        assertNull(cfg.flow)
        assertNull(cfg.fingerprint)
        assertEquals("tag-name", cfg.tag)
    }

    @Test
    fun `parses VLESS TLS with Vision flow and uTLS fingerprint`() {
        val cfg = parseVlessUrl(
            "vless://11111111-2222-3333-4444-555555555555@srv.test:443" +
                "?security=tls&sni=srv.test&fp=chrome&flow=xtls-rprx-vision&type=tcp#vision"
        )
        assertEquals(ServerConfig.Security.Tls, cfg.security)
        assertEquals("xtls-rprx-vision", cfg.flow)
        assertEquals("chrome", cfg.fingerprint)
        assertEquals("vision", cfg.tag)
    }

    @Test
    fun `parses VLESS REALITY`() {
        val cfg = parseVlessUrl(
            "vless://6f247fa1-aaaa-bbbb-cccc-deadbeef0000@srv.test:443" +
                "?security=reality&sni=www.cloudflare.com&fp=chrome" +
                "&pbk=PUBLIC_KEY_VALUE&sid=01ab&flow=xtls-rprx-vision#reality"
        )
        val sec = cfg.security as ServerConfig.Security.Reality
        assertEquals("PUBLIC_KEY_VALUE", sec.publicKey)
        assertEquals("01ab", sec.shortId)
        assertEquals("xtls-rprx-vision", cfg.flow)
        assertEquals("chrome", cfg.fingerprint)
    }

    @Test
    fun `parses VLESS without security defaults to None`() {
        val cfg = parseVlessUrl("vless://1-2-3-4-5@host.test:80#bare")
        assertEquals(ServerConfig.Security.None, cfg.security)
        assertEquals(80, cfg.port)
    }

    @Test
    fun `rejects unsupported transport`() {
        assertFailsWith<IllegalArgumentException> {
            parseVlessUrl("vless://u@h.test:443?type=ws&path=/x&host=h.test#ws")
        }
    }

    @Test
    fun `rejects missing scheme`() {
        assertFailsWith<IllegalArgumentException> { parseVlessUrl("u@h:443") }
    }

    @Test
    fun `rejects missing user info`() {
        assertFailsWith<IllegalArgumentException> { parseVlessUrl("vless://h.test:443") }
    }

    @Test
    fun `rejects missing port`() {
        assertFailsWith<IllegalArgumentException> { parseVlessUrl("vless://u@h.test") }
    }

    @Test
    fun `rejects REALITY without pbk`() {
        assertFailsWith<IllegalArgumentException> {
            parseVlessUrl("vless://u@h.test:443?security=reality&sid=01ab")
        }
    }

    @Test
    fun `parses VLESS TLS deeplink with alpn`() {
        val cfg = parseVlessUrl(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@srv.example.com:443" +
                "?type=tcp&encryption=none&security=tls&fp=chrome" +
                "&alpn=h3%2Ch2%2Chttp%2F1.1&sni=srv.example.com#My-Server"
        )
        assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", cfg.uuid)
        assertEquals("srv.example.com", cfg.host)
        assertEquals(443, cfg.port)
        assertEquals(ServerConfig.Security.Tls, cfg.security)
        assertEquals("srv.example.com", cfg.sni)
        assertEquals("chrome", cfg.fingerprint)
        assertEquals("My-Server", cfg.tag)
    }

    @Test
    fun `parses VLESS REALITY deeplink with vision flow`() {
        val cfg = parseVlessUrl(
            "vless://11111111-2222-3333-4444-555555555555@reality.example.com:443" +
                "?type=tcp&encryption=none&security=reality" +
                "&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "&fp=chrome&sni=www.example.org&sid=a4&spx=%2F" +
                "&flow=xtls-rprx-vision#Reality-Server"
        )
        assertEquals("11111111-2222-3333-4444-555555555555", cfg.uuid)
        assertEquals("reality.example.com", cfg.host)
        assertEquals(443, cfg.port)
        val sec = cfg.security as ServerConfig.Security.Reality
        assertEquals("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", sec.publicKey)
        assertEquals("a4", sec.shortId)
        assertEquals("xtls-rprx-vision", cfg.flow)
        assertEquals("chrome", cfg.fingerprint)
        assertEquals("www.example.org", cfg.sni)
    }

    @Test
    fun `the name is percent-decoded as 3x-ui encodes it`() {
        val cfg =
            parseVlessUrl(
                "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@srv.example.com:443" +
                    "?type=tcp&security=tls&sni=srv.example.com#Vless%2BTCP%2BReality-%D0%BC%D0%BE%D0%B9",
            )
        assertEquals("Vless+TCP+Reality-мой", cfg.tag)
    }
}
