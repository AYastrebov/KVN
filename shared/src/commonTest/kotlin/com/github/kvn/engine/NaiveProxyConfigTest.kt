package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NaiveProxyConfigTest {

    @Test
    fun `parse naive+https share link`() {
        val config = parseShareLink("naive+https://user:pass@naive.example.com:443#My-Naive")
        val naive = assertIs<NaiveProxyConfig>(config)
        assertEquals("user", naive.username)
        assertEquals("pass", naive.password)
        assertEquals("naive.example.com", naive.host)
        assertEquals(443, naive.port)
        assertEquals("My-Naive", naive.tag)
        assertEquals(ServerConfig.Security.Tls, naive.security)
    }

    @Test
    fun `parse naive+https with percent-encoded password`() {
        val config = parseNaiveProxyUrl("naive+https://user:p%40ss%3Aw0rd@example.com:8443#tag")
        assertEquals("user", config.username)
        assertEquals("p@ss:w0rd", config.password)
        assertEquals("example.com", config.host)
        assertEquals(8443, config.port)
    }

    @Test
    fun `parse naive+https without tag`() {
        val config = parseNaiveProxyUrl("naive+https://alice:secret@srv.example.com:443")
        assertEquals("alice", config.username)
        assertEquals("secret", config.password)
        assertEquals("srv.example.com", config.host)
        assertEquals(443, config.port)
        assertEquals(null, config.tag)
    }

    @Test
    fun `YAML output wraps in TLS with ALPN h2`() {
        val config = NaiveProxyConfig(
            username = "user",
            password = "secret",
            host = "naive.example.com",
            port = 443,
        )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)
        assertTrue("type: tls" in yaml)
        assertTrue("alpn_protocols: [\"h2\"]" in yaml)
        assertTrue("type: naiveproxy" in yaml)
        assertTrue("username: \"user\"" in yaml)
        assertTrue("password: \"secret\"" in yaml)
        assertTrue("sni_hostname: \"naive.example.com\"" in yaml)
        assertTrue("naive.example.com:443" in yaml)
    }

    @Test
    fun `YAML output uses custom SNI when provided`() {
        val config = NaiveProxyConfig(
            username = "user",
            password = "secret",
            host = "1.2.3.4",
            port = 443,
            sni = "cdn.example.com",
        )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 1)
        assertTrue("sni_hostname: \"cdn.example.com\"" in yaml)
        assertTrue("1.2.3.4:443" in yaml)
    }
}
