package com.github.kvn.androidApp.vpn

import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Integration tests that verify shoes can route traffic through a real VLESS server.
 *
 * Runs the shoes CLI binary as a SOCKS5 proxy subprocess on the developer's machine
 * (JVM unit test, not Android instrumented test). Mirrors the macOS ShoesMacTests.
 *
 * Prerequisites:
 * - shoes binary built at ~/VibeCode/shoes/target/release/shoes
 * - Network access to vpn.example.net:443
 */
class ShoesProxyIntegrationTest {

    companion object {
        private val SHOES_BINARY = System.getProperty("user.home") +
            "/VibeCode/shoes/target/release/shoes"

        private const val PROXY_PORT = 11091

        private val PROXY_CONFIG = """
            - address: "127.0.0.1:$PROXY_PORT"
              protocol:
                type: socks
                allow_no_auth: true
              rules:
                - mask: "0.0.0.0/0"
                  action: allow
                  client_chain:
                    address: "vpn.example.net:443"
                    protocol:
                      type: tls
                      sni_hostname: "vpn.example.net"
                      alpn_protocols:
                        - "h2"
                        - "http/1.1"
                      protocol:
                        type: vless
                        user_id: "00000000-0000-4000-8000-000000000001"
        """.trimIndent()
    }

    private var process: Process? = null

    @Before
    fun setUp() {
        assumeTrue("shoes binary not found — skip", File(SHOES_BINARY).exists())

        val configFile = File.createTempFile("shoes-proxy-test", ".yaml")
        configFile.deleteOnExit()
        configFile.writeText(PROXY_CONFIG)

        process = ProcessBuilder(SHOES_BINARY, "--no-reload", configFile.absolutePath)
            .redirectErrorStream(true)
            .start()

        Thread.sleep(2000)
    }

    @After
    fun tearDown() {
        process?.destroyForcibly()
        process?.waitFor()
    }

    @Test
    fun `VLESS TLS proxy changes exit IP`() {
        val directIp = fetchIp(proxy = null)
        val proxyIp = fetchIp(proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", PROXY_PORT)))

        println("Direct IP: $directIp")
        println("Proxy IP:  $proxyIp")

        assertTrue(directIp.isNotBlank(), "Could not determine direct IP")
        assertTrue(proxyIp.isNotBlank(), "Could not fetch IP through proxy")
        assertNotEquals(directIp, proxyIp, "Exit IP should differ through VLESS proxy")
    }

    @Test
    fun `VLESS TLS proxy can fetch HTTPS`() {
        val body = fetchBody(
            "https://httpbin.org/get",
            Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", PROXY_PORT))
        )
        assertTrue(body.contains("\"origin\""), "httpbin response should contain origin IP")
    }

    private fun fetchIp(proxy: Proxy?): String {
        val conn = URL("https://api.ipify.org").openConnection(proxy ?: Proxy.NO_PROXY)
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        return conn.getInputStream().bufferedReader().readText().trim()
    }

    private fun fetchBody(url: String, proxy: Proxy): String {
        val conn = URL(url).openConnection(proxy)
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        return conn.getInputStream().bufferedReader().readText()
    }
}
