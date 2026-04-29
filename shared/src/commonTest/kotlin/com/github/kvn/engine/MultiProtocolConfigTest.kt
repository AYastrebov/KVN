package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * Tests ShoesConfigGenerator with VMess, Trojan, and Shadowsocks configs.
 */
class MultiProtocolConfigTest {

    // ---- VMess ----

    @Test
    fun vmessTlsConfig() {
        val config = VmessConfig(
            uuid = "b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4",
            host = "server.com",
            port = 443,
            security = ServerConfig.Security.Tls,
            cipher = "aes-128-gcm",
            sni = "server.com",
        )
        val yaml = ShoesConfigGenerator.generate(config, 42)
        assertContains(yaml, "device_fd: 42")
        assertContains(yaml, "type: tls")
        assertContains(yaml, "type: vmess")
        assertContains(yaml, "user_id: \"b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4\"")
        assertContains(yaml, "cipher: \"aes-128-gcm\"")
        assertContains(yaml, "sni_hostname: \"server.com\"")
        assertContains(yaml, "action: block")
    }

    @Test
    fun vmessPlainConfig() {
        val config = VmessConfig(
            uuid = "uuid",
            host = "host",
            port = 1234,
            cipher = "auto", // "auto" should NOT appear in output
        )
        val yaml = ShoesConfigGenerator.generate(config, 1)
        assertContains(yaml, "type: vmess")
        assertFalse(yaml.contains("type: tls"))
        assertFalse(yaml.contains("cipher:")) // auto is omitted
    }

    @Test
    fun vmessRejectsReality() {
        val config = VmessConfig(
            uuid = "uuid",
            host = "host",
            port = 443,
            security = ServerConfig.Security.Reality("pk", "sid"),
        )
        assertFailsWith<IllegalArgumentException> {
            ShoesConfigGenerator.generate(config, 1)
        }
    }

    // ---- Trojan ----

    @Test
    fun trojanTlsConfig() {
        val config = TrojanConfig(
            password = "secret",
            host = "trojan.example.com",
            port = 443,
            security = ServerConfig.Security.Tls,
            sni = "trojan.example.com",
        )
        val yaml = ShoesConfigGenerator.generate(config, 5)
        assertContains(yaml, "type: tls")
        assertContains(yaml, "type: trojan")
        assertContains(yaml, "password: \"secret\"")
        assertContains(yaml, "sni_hostname: \"trojan.example.com\"")
    }

    @Test
    fun trojanPlainConfig() {
        val config = TrojanConfig(
            password = "pass",
            host = "host",
            port = 1234,
            security = ServerConfig.Security.None,
        )
        val yaml = ShoesConfigGenerator.generate(config, 1)
        assertContains(yaml, "type: trojan")
        assertFalse(yaml.contains("type: tls"))
    }

    // ---- Shadowsocks ----

    @Test
    fun shadowsocksConfig() {
        val config = ShadowsocksConfig(
            method = "aes-256-gcm",
            password = "password123",
            host = "ss.example.com",
            port = 8388,
        )
        val yaml = ShoesConfigGenerator.generate(config, 10)
        assertContains(yaml, "type: shadowsocks")
        assertContains(yaml, "cipher: \"aes-256-gcm\"")
        assertContains(yaml, "password: \"password123\"")
        assertContains(yaml, "ss.example.com:8388")
        // SS has its own encryption — no TLS wrapper
        assertFalse(yaml.contains("type: tls"))
    }

    @Test
    fun shadowsocksSs2022Config() {
        val config = ShadowsocksConfig(
            method = "2022-blake3-aes-256-gcm",
            password = "base64key==",
            host = "host",
            port = 8388,
        )
        val yaml = ShoesConfigGenerator.generate(config, 1)
        assertContains(yaml, "cipher: \"2022-blake3-aes-256-gcm\"")
    }

    // ---- All protocols have private IP deny rules ----

    @Test
    fun allProtocolsHavePrivateIpRules() {
        val configs = listOf(
            VlessConfig("uuid", "h", 1, ServerConfig.Security.None),
            VmessConfig("uuid", "h", 1),
            TrojanConfig("pass", "h", 1, ServerConfig.Security.None),
            ShadowsocksConfig("aes-256-gcm", "pass", "h", 1),
        )
        for (config in configs) {
            val yaml = ShoesConfigGenerator.generate(config, 1)
            assertContains(yaml, "10.0.0.0/8", message = "${config::class.simpleName} missing 10.0.0.0/8")
            assertContains(yaml, "action: block", message = "${config::class.simpleName} missing block rule")
        }
    }

    // ---- No local listeners ----

    @Test
    fun noProtocolOpensLocalListener() {
        val configs = listOf(
            VlessConfig("uuid", "h", 1, ServerConfig.Security.None),
            VmessConfig("uuid", "h", 1),
            TrojanConfig("pass", "h", 1, ServerConfig.Security.None),
            ShadowsocksConfig("aes-256-gcm", "pass", "h", 1),
        )
        for (config in configs) {
            val yaml = ShoesConfigGenerator.generate(config, 1)
            assertFalse(yaml.contains("type: socks"), "${config::class.simpleName} has SOCKS listener")
            assertFalse(yaml.contains("type: http"), "${config::class.simpleName} has HTTP listener")
            assertFalse(yaml.contains("127.0.0.1:"), "${config::class.simpleName} binds localhost")
        }
    }
}
