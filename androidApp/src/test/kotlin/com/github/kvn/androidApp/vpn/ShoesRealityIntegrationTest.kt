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
 * Integration tests for VLESS + TCP + Reality (XTLS Vision).
 *
 * Server: remote.vps.webdock.cloud:443
 * Uses the shoes KVN fork with Reality Xray-core compatibility fixes.
 */
class ShoesRealityIntegrationTest {

    companion object {
        private val SHOES_BINARY = System.getProperty("user.home") +
            "/VibeCode/shoes/target/release/shoes"

        private const val PROXY_PORT = 11092

        private val REALITY_CONFIG = """
            - address: "127.0.0.1:$PROXY_PORT"
              protocol:
                type: socks
                allow_no_auth: true
              rules:
                - mask: "0.0.0.0/0"
                  action: allow
                  client_chain:
                    address: "remote.vps.webdock.cloud:443"
                    protocol:
                      type: reality
                      public_key: "6KnHu-nr680le6vsvV1DjTcTNyml-6vDeZK1vemScFg"
                      short_id: "a4"
                      sni_hostname: "cienciadedatos.coresis.info"
                      vision: true
                      protocol:
                        type: vless
                        user_id: "6f247fa9-16bc-4a69-aaa8-d57d20fe8408"
        """.trimIndent()
    }

    private var process: Process? = null

    @Before
    fun setUp() {
        assumeTrue("shoes binary not found — skip", File(SHOES_BINARY).exists())

        val configFile = File.createTempFile("shoes-reality-test", ".yaml")
        configFile.deleteOnExit()
        configFile.writeText(REALITY_CONFIG)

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
    fun `Reality proxy changes exit IP`() {
        val directIp = fetchIp(proxy = null)
        val proxyIp = fetchIp(proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", PROXY_PORT)))

        println("Direct IP:  $directIp")
        println("Reality IP: $proxyIp")

        assertTrue(directIp.isNotBlank(), "Could not determine direct IP")
        assertTrue(proxyIp.isNotBlank(), "Could not fetch IP through Reality proxy")
        assertNotEquals(directIp, proxyIp, "Exit IP should differ through Reality")
    }

    @Test
    fun `Reality proxy can fetch HTTPS`() {
        val body = fetchBody(
            "https://httpbin.org/get",
            Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", PROXY_PORT))
        )
        assertTrue(body.contains("\"origin\""), "httpbin response should contain origin IP")
    }

    private fun fetchIp(proxy: Proxy?): String {
        val conn = URL("https://api.ipify.org").openConnection(proxy ?: Proxy.NO_PROXY)
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        return conn.getInputStream().bufferedReader().readText().trim()
    }

    private fun fetchBody(url: String, proxy: Proxy): String {
        val conn = URL(url).openConnection(proxy)
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        return conn.getInputStream().bufferedReader().readText()
    }
}
