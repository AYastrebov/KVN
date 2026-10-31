package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Cross-protocol tests for ShoesConfigGenerator: the invariants every
 * [ServerConfig] variant must satisfy, plus the Shadowsocks and Hysteria2
 * specifics.
 */
class MultiProtocolConfigTest {
    // ---- Shadowsocks ----

    @Test
    fun shadowsocksConfig() {
        val config =
            ShadowsocksConfig(
                method = "2022-blake3-aes-256-gcm",
                password = "password123",
                host = "ss.example.com",
                port = 8388,
            )
        val yaml = ShoesConfigGenerator.generate(config, 10)
        assertContains(yaml, "type: shadowsocks")
        assertContains(yaml, "cipher: \"2022-blake3-aes-256-gcm\"")
        assertContains(yaml, "password: \"password123\"")
        assertContains(yaml, "ss.example.com:8388")
        // SS has its own encryption — no TLS wrapper
        assertFalse(yaml.contains("type: tls"))
    }

    @Test
    fun shadowsocksSs2022Config() {
        val config =
            ShadowsocksConfig(
                method = "2022-blake3-aes-256-gcm",
                password = "base64key==",
                host = "host",
                port = 8388,
            )
        val yaml = ShoesConfigGenerator.generate(config, 1)
        assertContains(yaml, "cipher: \"2022-blake3-aes-256-gcm\"")
    }

    // ---- All protocols have private IP deny rules ----

    /**
     * Every [ServerConfig] variant, so the invariant tests below cannot silently
     * skip one. They previously covered four of seven, which is how a WireGuard
     * config that emitted unparseable YAML survived.
     */
    private val allProtocols: List<ServerConfig> =
        listOf(
            VlessConfig("uuid", "h", 1, ServerConfig.Security.None),
            VlessConfig("uuid", "h", 1, ServerConfig.Security.Reality("pbk", "sid")),
            ShadowsocksConfig("2022-blake3-aes-256-gcm", "pass", "h", 1),
            NaiveProxyConfig("user", "pass", "h", 1),
            Hysteria2Config("pass", "h", 1),
            Hysteria2Config("pass", "h", 1, obfsPassword = "obfs"),
            Hysteria2Config("pass", "203.0.113.10", 20000, portHopping = "20000-50000"),
            MieruConfig("user", "pass", "h", 2027),
            SstpConfig("user", "pass", "h"),
            SstpConfig(
                username = "user",
                password = "pass",
                host = "h",
                sni = "vpn.example.org",
                certificatePins = listOf("ab".repeat(32)),
                camouflageSecret = "0123abcd",
                allowPap = true,
            ),
            WireGuardConfig(
                privateKey = "priv",
                peerPublicKey = "pub",
                localAddresses = listOf("10.8.0.2/32"),
                host = "h",
                port = 1,
            ),
            AmneziaWgConfig(
                privateKey = "priv",
                peerPublicKey = "pub",
                localAddresses = listOf("10.8.0.2/32"),
                h1 = "1",
                h2 = "2",
                h3 = "3",
                h4 = "4",
                host = "h",
                port = 1,
            ),
        )

    @Test
    fun everyVariantIsCovered() {
        // Guards the fixture itself: adding a ServerConfig variant without adding
        // it here would quietly narrow every invariant test below.
        val covered = allProtocols.map { it::class.simpleName }.toSet()
        assertEquals(
            setOf(
                "VlessConfig",
                "ShadowsocksConfig",
                "NaiveProxyConfig",
                "Hysteria2Config",
                "MieruConfig",
                "SstpConfig",
                "WireGuardConfig",
                "AmneziaWgConfig",
            ),
            covered,
        )
    }

    @Test
    fun allProtocolsHavePrivateIpRules() {
        for (config in allProtocols) {
            val yaml = ShoesConfigGenerator.generate(config, 1)
            assertContains(yaml, "10.0.0.0/8", message = "${config::class.simpleName} missing 10.0.0.0/8")
            assertContains(yaml, "action: block", message = "${config::class.simpleName} missing block rule")
        }
    }

    // ---- No local listeners ----

    @Test
    fun noProtocolOpensLocalListener() {
        for (config in allProtocols) {
            val yaml = ShoesConfigGenerator.generate(config, 1)
            assertFalse(yaml.contains("type: socks"), "${config::class.simpleName} has SOCKS listener")
            assertFalse(yaml.contains("type: http"), "${config::class.simpleName} has HTTP listener")
            assertFalse(yaml.contains("127.0.0.1:"), "${config::class.simpleName} binds localhost")
        }
    }

    @Test
    fun noProtocolEmitsAKeyPrefixedSequenceItem() {
        // A YAML sequence item must be indented under its key, never prefixed by
        // it. Emitting "allowed_ips  - x" instead of an indented "- x" made every
        // WireGuard config unparseable while assertContains-style tests passed.
        for (config in allProtocols) {
            val yaml = ShoesConfigGenerator.generate(config, 1)
            yaml.lines().filter { "- " in it }.forEach { line ->
                assertTrue(
                    line.substringBefore("- ").isBlank(),
                    "${config::class.simpleName} emitted a malformed sequence item: '$line'",
                )
            }
        }
    }

    // ---- Hysteria2 port hopping ----

    @Test
    fun portHoppingEmitsTheShoesBlock() {
        val yaml =
            ShoesConfigGenerator.generate(
                Hysteria2Config("pass", "203.0.113.10", 20000, portHopping = "1234,5000-6000"),
                tunFd = 42,
            )

        assertContains(yaml, "port_hopping:")
        assertContains(yaml, "ports: \"1234,5000-6000\"")
    }

    /**
     * shoes defaults the interval to 30 s with a 5 s floor, and the multi-port
     * authority carries no interval — so writing one would be a wire-behaviour
     * choice made by accident rather than by the link.
     */
    @Test
    fun portHoppingDoesNotInventAnInterval() {
        val yaml =
            ShoesConfigGenerator.generate(
                Hysteria2Config("pass", "203.0.113.10", 20000, portHopping = "20000-50000"),
                tunFd = 42,
            )

        assertFalse("interval_ms" in yaml)
        assertFalse("min_interval_ms" in yaml)
    }

    @Test
    fun aSinglePortHysteria2ConfigEmitsNoPortHopping() {
        val yaml = ShoesConfigGenerator.generate(Hysteria2Config("pass", "h", 443), tunFd = 42)
        assertFalse("port_hopping" in yaml)
    }
}
