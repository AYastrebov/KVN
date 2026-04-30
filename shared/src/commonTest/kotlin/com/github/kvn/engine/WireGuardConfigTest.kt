package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireGuardConfigTest {

    @Test
    fun `parse standard WireGuard config`() {
        val config = """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.0.0.2/32
            DNS = 1.1.1.1
            MTU = 1280

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            PresharedKey = PPPPqqqRRRRssss0000111122223333444455556666777=
            Endpoint = wg.example.com:51820
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 25
        """.trimIndent()

        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(config, tag = "My WG"))
        assertEquals("AAAAbbbbCCCCdddd1111222233334444555566667777888=", parsed.privateKey)
        assertEquals("XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=", parsed.peerPublicKey)
        assertEquals("PPPPqqqRRRRssss0000111122223333444455556666777=", parsed.presharedKey)
        assertEquals(listOf("10.0.0.2/32"), parsed.localAddresses)
        assertEquals(listOf("0.0.0.0/0", "::/0"), parsed.allowedIps)
        assertEquals(25, parsed.persistentKeepalive)
        assertEquals(1280, parsed.mtu)
        assertEquals("wg.example.com", parsed.host)
        assertEquals(51820, parsed.port)
        assertEquals("My WG", parsed.tag)
    }

    @Test
    fun `parse AmneziaWG config with H1-H4 params`() {
        val config = """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.8.0.2/32
            MTU = 1280
            Jc = 4
            Jmin = 64
            Jmax = 256
            S1 = 32
            S2 = 32
            H1 = 1000000-1000999
            H2 = 1001000-1001999
            H3 = 1002000-1002999
            H4 = 1003000-1003999

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = awg.example.com:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()

        val parsed = assertIs<AmneziaWgConfig>(parseWireGuardConfig(config))
        assertEquals("AAAAbbbbCCCCdddd1111222233334444555566667777888=", parsed.privateKey)
        assertEquals("awg.example.com", parsed.host)
        assertEquals(51820, parsed.port)
        assertEquals(4, parsed.jc)
        assertEquals(64, parsed.jmin)
        assertEquals(256, parsed.jmax)
        assertEquals(32, parsed.s1)
        assertEquals(32, parsed.s2)
        assertEquals(0, parsed.s3)
        assertEquals(0, parsed.s4)
        assertEquals("1000000-1000999", parsed.h1)
        assertEquals("1001000-1001999", parsed.h2)
        assertEquals("1002000-1002999", parsed.h3)
        assertEquals("1003000-1003999", parsed.h4)
    }

    @Test
    fun `parse WireGuard config without optional fields`() {
        val config = """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = 1.2.3.4:51820
        """.trimIndent()

        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(config))
        assertNull(parsed.presharedKey)
        assertNull(parsed.persistentKeepalive)
        assertEquals(1280, parsed.mtu)
        assertEquals(listOf("0.0.0.0/0", "::/0"), parsed.allowedIps)
        assertEquals("1.2.3.4", parsed.host)
    }

    @Test
    fun `WireGuard config detected via parseShareLink`() {
        val config = """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = wg.example.com:51820
        """.trimIndent()

        val parsed = parseShareLink(config)
        assertIs<WireGuardConfig>(parsed)
    }

    @Test
    fun `WireGuard YAML output contains all fields`() {
        val config = WireGuardConfig(
            privateKey = "PRIVATE_KEY",
            peerPublicKey = "PUBLIC_KEY",
            presharedKey = "PSK",
            localAddresses = listOf("10.0.0.2/32"),
            allowedIps = listOf("0.0.0.0/0", "::/0"),
            persistentKeepalive = 25,
            mtu = 1280,
            host = "wg.example.com",
            port = 51820,
        )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)
        assertTrue("type: wireguard" in yaml)
        assertTrue("private_key: \"PRIVATE_KEY\"" in yaml)
        assertTrue("peer_public_key: \"PUBLIC_KEY\"" in yaml)
        assertTrue("preshared_key: \"PSK\"" in yaml)
        assertTrue("local_addresses: \"10.0.0.2/32\"" in yaml)
        assertTrue("persistent_keepalive: 25" in yaml)
        assertTrue("mtu: 1280" in yaml)
        assertTrue("wg.example.com:51820" in yaml)
    }

    @Test
    fun `AmneziaWG YAML output contains awg section`() {
        val config = AmneziaWgConfig(
            privateKey = "PRIVATE_KEY",
            peerPublicKey = "PUBLIC_KEY",
            localAddresses = listOf("10.8.0.2/32"),
            mtu = 1280,
            jc = 4, jmin = 64, jmax = 256,
            s1 = 32, s2 = 32, s3 = 16, s4 = 16,
            h1 = "1000000-1000999", h2 = "1001000-1001999",
            h3 = "1002000-1002999", h4 = "1003000-1003999",
            host = "awg.example.com",
            port = 51820,
        )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)
        assertTrue("type: amneziawg" in yaml)
        assertTrue("awg:" in yaml)
        assertTrue("jc: 4" in yaml)
        assertTrue("jmin: 64" in yaml)
        assertTrue("jmax: 256" in yaml)
        assertTrue("h1: \"1000000-1000999\"" in yaml)
        assertTrue("h2: \"1001000-1001999\"" in yaml)
    }
}
