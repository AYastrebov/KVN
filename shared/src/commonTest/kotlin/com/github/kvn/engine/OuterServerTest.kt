package com.github.kvn.engine

import com.github.kvn.session.TunnelPlan
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.protocolLabel
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val UUID = "b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4"
private const val VLESS = "vless://$UUID@192.0.2.9:443?security=tls&sni=sni.example.com&path=%2Fa%3Db+c#My = server"
private const val HYSTERIA2 = "hy2://secret%40word@192.0.2.9:443?sni=sni.example.com#H"

class OuterServerTest {
    private val wireGuard =
        WireGuardConfig(
            privateKey = "private",
            peerPublicKey = "public",
            localAddresses = listOf("10.8.0.2/32"),
            host = "192.0.2.1",
            port = 51820,
        )

    private val amnezia =
        AmneziaWgConfig(
            privateKey = "private",
            peerPublicKey = "public",
            localAddresses = listOf("10.8.0.2/32"),
            jc = 4,
            jmin = 40,
            jmax = 70,
            host = "192.0.2.1",
            port = 51820,
        )

    private fun through(link: String): List<ServerConfig> {
        val outer = OuterServer.parse(link)
        return listOf(wireGuard.copy(outer = outer), amnezia.copy(outer = outer))
    }

    @Test
    fun `the outer server survives the conf text`() {
        (through(VLESS) + through(HYSTERIA2)).forEach { config ->
            val text = writeWireGuardConfig(config)
            assertEquals(config, parseShareLink(text))
        }
        val withPhobos = wireGuard.copy(phobos = PhobosObfuscation("key"), outer = OuterServer.parse(VLESS))
        assertEquals(withPhobos, parseShareLink(writeWireGuardConfig(withPhobos)))
    }

    @Test
    fun `a tunnel without one is written as before`() {
        assertFalse(OuterServer.CONF_KEY in writeWireGuardConfig(wireGuard))
        assertFalse("peer_client_chain" in ShoesConfigGenerator.generate(wireGuard, 0))
        assertNull(wireGuard.outerServer)
        assertEquals(wireGuard, wireGuard.entry)
    }

    @Test
    fun `the chain goes inside the tunnel's protocol`() {
        val yaml = ShoesConfigGenerator.generate(through(HYSTERIA2).first(), 0)
        val expected =
            """
            |          mtu: 1280
            |          peer_client_chain:
            |            address: "192.0.2.9:443"
            |            protocol:
            |              type: hysteria2
            |              password: "secret@word"
            |            quic_settings:
            |              sni_hostname: "sni.example.com"
            |              verify: true
            |
            """.trimMargin()
        assertTrue(expected in yaml, yaml)
        assertTrue("        address: \"192.0.2.1:51820\"\n" in yaml)
        assertTrue("          peer_client_chain:\n" in ShoesConfigGenerator.generate(through(VLESS).last(), 0))
    }

    @Test
    fun `only the outer server is kept outside the tunnel`() =
        runTest {
            through(HYSTERIA2).forEach {
                assertEquals("192.0.2.9", TunnelPlan.of(it, DnsChoice.Default, false).excludeAddress)
                val plan = TunnelPlan.resolved(it, DnsChoice.Default, false)
                assertEquals("192.0.2.9", plan.excludeAddress)
                assertEquals("192.0.2.1", plan.config.host)
            }
        }

    @Test
    fun `a server that carries no UDP is refused rather than skipped`() {
        val naive = "naive+https://user:pass@example.com:443#N"
        assertFailsWith<IllegalArgumentException> { OuterServer.parse(naive) }
        listOf(naive, "", "nonsense", writeWireGuardConfig(wireGuard)).forEach { link ->
            val text = writeWireGuardConfig(wireGuard) + "${OuterServer.CONF_KEY} = ${percentEncode(link)}\n"
            assertFailsWith<IllegalArgumentException> { parseShareLink(text) }
        }
    }

    @Test
    fun `the label names both and toString no secret`() {
        val config = assertIs<WireGuardConfig>(through(VLESS).first())
        assertEquals("VLESS · TLS → WireGuard", SavedConfig("1", "n", writeWireGuardConfig(config)).protocolLabel())
        assertFalse(UUID in config.outer.toString())
    }
}
