package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShoesConfigGeneratorTest {
    private val tlsConfig =
        VlessConfig(
            uuid = "11111111-2222-3333-4444-555555555555",
            host = "srv.example.com",
            port = 443,
            security = ServerConfig.Security.Tls,
            flow = "xtls-rprx-vision",
            sni = "srv.example.com",
            fingerprint = "chrome",
            tag = "tls-vision",
        )

    private val realityConfig =
        VlessConfig(
            uuid = "6f247fa1-aaaa-bbbb-cccc-deadbeef0000",
            host = "srv.example.com",
            port = 443,
            security =
                ServerConfig.Security.Reality(
                    publicKey = "PUBLIC_KEY_VALUE",
                    shortId = "01ab",
                ),
            flow = "xtls-rprx-vision",
            sni = "www.cloudflare.com",
            fingerprint = "chrome",
            tag = "reality",
        )

    private val plainConfig =
        VlessConfig(
            uuid = "1-2-3-4-5",
            host = "h.test",
            port = 80,
            security = ServerConfig.Security.None,
        )

    @Test
    fun `TUN settings present in every output`() {
        listOf(tlsConfig, realityConfig, plainConfig).forEach { cfg ->
            val yaml = ShoesConfigGenerator.generate(cfg, tunFd = 42)
            assertTrue("device_fd: 42" in yaml, "device_fd missing for $cfg")
            assertTrue("address: \"10.0.0.2\"" in yaml)
            assertTrue("netmask: \"255.255.255.0\"" in yaml)
            assertTrue("mtu: 9000" in yaml)
        }
    }

    @Test
    fun `private IP deny rules present in every output`() {
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1)
        listOf(
            "10.0.0.0/8",
            "172.16.0.0/12",
            "192.168.0.0/16",
            "127.0.0.0/8",
            "169.254.0.0/16",
            "::1/128",
            "fc00::/7",
        ).forEach { cidr ->
            assertTrue("\"$cidr\"" in yaml, "Private CIDR $cidr missing from YAML")
        }
        assertTrue("action: block" in yaml)
    }

    @Test
    fun `IPv6 is blocked outright rather than left to the shoes default`() {
        // In shoes a /0 mask of either family matches every address of both
        // families, so the v6 catch-all must come *after* the v4 allow rule or
        // it blocks the tunnel — which it did, from 2026-10-06 until the first
        // live desktop run. See docs/known-issues-ipv6-leak.md.
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1)
        val v6Block = yaml.indexOf("- masks: \"::/0\"")
        val v4Allow = yaml.indexOf("- \"128.0.0.0/1\"")
        assertTrue(v6Block != -1, "No ::/0 rule — IPv6 reaching the tunnel would be unhandled")
        assertTrue(
            v4Allow != -1 && v4Allow < v6Block,
            "The v4 allow rule must precede the ::/0 block — a /0 matches v4 too, and the first match wins",
        )
        assertTrue(
            yaml.substring(v6Block).startsWith("- masks: \"::/0\"\n      action: block"),
            "The ::/0 rule must block; proxying v6 is a different change entirely",
        )
    }

    @Test
    fun `carrying IPv6 allows both families as halves and writes no catch-all`() {
        val dualStack =
            WireGuardConfig(
                privateKey = "priv",
                peerPublicKey = "pub",
                localAddresses = listOf("10.8.0.2/32", "fd00:8::2/128"),
                host = "wg.example.com",
                port = 51820,
            )
        val yaml = ShoesConfigGenerator.generate(dualStack, tunFd = 1, carryIpv6 = true)
        val allow = yaml.indexOf("      action: allow")
        val allowMasks = yaml.substring(yaml.lastIndexOf("    - masks:", allow), allow)
        listOf("0.0.0.0/1", "128.0.0.0/1", "::/1", "8000::/1").forEach {
            assertTrue("\"$it\"" in allowMasks, "$it missing from the allow rule: $allowMasks")
        }
        // The peer's allowed_ips legitimately names ::/0; only a *rule* on it is a catch-all.
        assertFalse("- masks: \"::/0\"" in yaml, "carrying v6 leaves nothing for a ::/0 catch-all")
        assertFalse("- masks: \"0.0.0.0/0\"" in yaml)
        assertTrue("\"fe80::/10\"" in yaml && "\"ff00::/8\"" in yaml, "link-local and multicast v6 must be blocked")
    }

    /**
     * An IP tunnel without an IPv6 side cannot deliver a v6 packet, so the
     * carrying shape is refused for it whatever the platform offers; with a
     * v6 interface address and a v6 AllowedIPs entry it is carried like any
     * other config. Proxies never have this limit.
     */
    @Test
    fun `an IP tunnel without an IPv6 side never carries IPv6`() {
        val v4Only =
            WireGuardConfig(
                privateKey = "priv",
                peerPublicKey = "pub",
                localAddresses = listOf("10.8.0.2/32"),
                allowedIps = listOf("0.0.0.0/0", "::/0"),
                host = "wg.example.com",
                port = 51820,
            )
        val dropped = ShoesConfigGenerator.generate(v4Only, tunFd = 1, carryIpv6 = true)
        assertTrue("- masks: \"::/0\"" in dropped, dropped)
        assertFalse("\"::/1\"" in dropped, dropped)
        assertFalse(v4Only.supportsIpv6())

        val dualStack = v4Only.copy(localAddresses = listOf("10.8.0.2/32", "fd00:8::2/128"))
        val carried = ShoesConfigGenerator.generate(dualStack, tunFd = 1, carryIpv6 = true)
        assertTrue("\"::/1\"" in carried && "\"8000::/1\"" in carried, carried)
        // The peer's allowed_ips legitimately names ::/0; only a *rule* on it is the dropping shape.
        assertFalse("- masks: \"::/0\"" in carried, carried)
        assertTrue(dualStack.supportsIpv6())

        val noV6Route = dualStack.copy(allowedIps = listOf("0.0.0.0/0"))
        assertFalse(noV6Route.supportsIpv6(), "a v6 address with no v6 AllowedIPs still cannot carry")
        assertFalse(plainConfig.supportsIpv6(), "a proxy's server may have no v6 egress")
        val proxyAsked = ShoesConfigGenerator.generate(plainConfig, tunFd = 1, carryIpv6 = true)
        assertTrue("- masks: \"::/0\"" in proxyAsked, proxyAsked)
        assertFalse("\"::/1\"" in proxyAsked, proxyAsked)
    }

    @Test
    fun `dropping IPv6 is the default and unchanged`() {
        assertEquals(
            ShoesConfigGenerator.generate(plainConfig, tunFd = 1),
            ShoesConfigGenerator.generate(plainConfig, tunFd = 1, carryIpv6 = false),
        )
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1)
        assertFalse("::/1" in yaml)
        assertFalse("fe80::/10" in yaml)
    }

    @Test
    fun `the allow rule never uses a zero-length mask`() {
        // `0.0.0.0/0` is not "all of IPv4" to shoes: `AddressMask::from` keeps
        // zero bits for it so that it also matches IPv6. The two /1 halves are
        // /97 masks over the IPv4-mapped range and match nothing native-v6.
        listOf(tlsConfig, realityConfig, plainConfig).forEach { cfg ->
            val yaml = ShoesConfigGenerator.generate(cfg, tunFd = 1)
            assertFalse("0.0.0.0/0" in yaml, "a /0 allow would carry IPv6 for $cfg")
            val allow = yaml.indexOf("      action: allow")
            assertTrue(allow != -1, "no allow rule for $cfg")
            val allowMasks = yaml.substring(yaml.lastIndexOf("    - masks:", allow), allow)
            assertTrue("\"0.0.0.0/1\"" in allowMasks && "\"128.0.0.0/1\"" in allowMasks, "allow masks: $allowMasks")
        }
    }

    @Test
    fun `VLESS plain TLS YAML snapshot`() {
        val yaml = ShoesConfigGenerator.generate(tlsConfig, tunFd = 7)
        val expected =
            """
            - device_fd: 7
              address: "10.0.0.2"
              netmask: "255.255.255.0"
              mtu: 9000
              tcp_enabled: true
              udp_enabled: true
              rules:
                - masks:
                    - "10.0.0.0/8"
                    - "172.16.0.0/12"
                    - "192.168.0.0/16"
                    - "127.0.0.0/8"
                    - "169.254.0.0/16"
                    - "::1/128"
                    - "fc00::/7"
                  action: block
                - masks:
                    - "0.0.0.0/1"
                    - "128.0.0.0/1"
                  action: allow
                  client_chain:
                    address: "srv.example.com:443"
                    protocol:
                      type: tls
                      sni_hostname: "srv.example.com"
                      verify: true
                      vision: true
                      protocol:
                        type: vless
                        user_id: "11111111-2222-3333-4444-555555555555"
                        udp_enabled: true
                - masks: "::/0"
                  action: block
            """.trimIndent()
        assertEquals(expected, yaml.trimEnd())
    }

    @Test
    fun `VLESS REALITY YAML snapshot`() {
        val yaml = ShoesConfigGenerator.generate(realityConfig, tunFd = 9)
        assertTrue("type: reality" in yaml, "REALITY uses its own protocol type")
        assertTrue("sni_hostname: \"www.cloudflare.com\"" in yaml)
        assertTrue("public_key: \"PUBLIC_KEY_VALUE\"" in yaml)
        assertTrue("short_id: \"01ab\"" in yaml)
        assertTrue("vision: true" in yaml, "REALITY+Vision puts vision on the reality layer")
        assertTrue("user_id: \"6f247fa1-aaaa-bbbb-cccc-deadbeef0000\"" in yaml)
        assertTrue(
            "type: tls" !in yaml,
            "REALITY is its own protocol type, not nested under tls",
        )
    }

    @Test
    fun `a blank SNI is written by omission`() {
        // `sni=` in a share link. shoes refuses an empty name, and the config with it.
        listOf(tlsConfig, realityConfig).forEach { cfg ->
            val yaml = ShoesConfigGenerator.generate(cfg.copy(sni = ""), tunFd = 42)
            assertFalse("sni_hostname" in yaml, yaml)
        }
        val hysteria2 = Hysteria2Config("pass", "203.0.113.10", 443, sni = "")
        val naive = NaiveProxyConfig("user", "pass", "203.0.113.10", 443, sni = "")
        listOf(hysteria2, naive).forEach { cfg ->
            assertTrue("sni_hostname: \"203.0.113.10\"" in ShoesConfigGenerator.generate(cfg, tunFd = 42))
        }
    }

    @Test
    fun `VLESS no-security YAML omits TLS layer`() {
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 3)
        assertTrue("type: vless" in yaml)
        assertTrue("user_id: \"1-2-3-4-5\"" in yaml)
        assertTrue("type: tls" !in yaml, "Plain config should not emit a TLS layer")
        assertTrue("type: reality" !in yaml)
        assertTrue("vision" !in yaml, "Vision requires TLS or REALITY outer layer")
    }

    @Test
    fun `Vision is omitted when flow is not xtls-rprx-vision`() {
        val noVision = tlsConfig.copy(flow = null)
        val yaml = ShoesConfigGenerator.generate(noVision, tunFd = 4)
        assertTrue("vision" !in yaml, "Without Vision flow, the field should be omitted")
        assertTrue("type: tls" in yaml, "TLS layer is still present")
    }

    @Test
    fun `DNS config emitted for Cloudflare provider`() {
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1, dns = DnsProvider.Cloudflare)
        assertTrue("dns:" in yaml, "dns section should be present")
        assertTrue("servers:" in yaml, "TUN dns block uses 'servers:' (or 'server:'), not 'dns_servers:'")
        assertTrue("\"https://1.1.1.1/dns-query\"" in yaml, "Cloudflare DoH URL")
        assertTrue("ip_strategy: ipv4_then_ipv6" in yaml)
        assertTrue("timeout_secs: 5" in yaml)
    }

    @Test
    fun `DNS config emitted for Google provider`() {
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1, dns = DnsProvider.Google)
        assertTrue("\"https://8.8.8.8/dns-query\"" in yaml, "Google DoH URL")
    }

    @Test
    fun `DNS config emitted for Quad9 provider`() {
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1, dns = DnsProvider.Quad9)
        assertTrue("\"https://9.9.9.9:5053/dns-query\"" in yaml, "Quad9 DoH URL")
    }

    @Test
    fun `DNS config omitted for System provider`() {
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1, dns = DnsProvider.System)
        assertTrue("dns:" !in yaml, "System provider should not emit dns section")
        assertTrue("servers:" !in yaml)
    }

    @Test
    fun `DNS config omitted by default`() {
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1)
        assertTrue("dns:" !in yaml, "Default (no dns param) should not emit dns section")
    }

    @Test
    fun customDotEmitsTlsUrlAndServerName() {
        val yaml =
            ShoesConfigGenerator.generate(
                plainConfig,
                tunFd = 1,
                dns = DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", tlsName = "dns.quad9.net"),
            )
        assertTrue("\"tls://9.9.9.9:853\"" in yaml, yaml)
        assertTrue("server_name: \"dns.quad9.net\"" in yaml, yaml)
        assertTrue("ip_strategy: ipv4_then_ipv6" in yaml, yaml)
    }

    @Test
    fun customPlainEmitsUdpUrlAndNoServerName() {
        val yaml =
            ShoesConfigGenerator.generate(
                plainConfig,
                tunFd = 1,
                dns = DnsChoice.Custom(CustomDnsType.PLAIN, "10.0.0.53"),
            )
        assertTrue("\"udp://10.0.0.53:53\"" in yaml, yaml)
        assertFalse("server_name" in yaml, yaml)
    }

    @Test
    fun presetSystemViaChoiceEmitsNoDnsBlock() {
        val yaml =
            ShoesConfigGenerator.generate(
                plainConfig,
                tunFd = 1,
                dns = DnsChoice.Preset(DnsProvider.System),
            )
        assertFalse("dns:" in yaml, yaml)
    }

    /** The block rule's masks, as written: everything between `rules:` and the first `action: block`. */
    private fun blockList(yaml: String) = yaml.substringAfter("  rules:").substringBefore("action: block")

    /** Every /0 mask anywhere in [yaml]: only the trailing v6 drop may be one. */
    private fun zeroMasks(yaml: String) = Regex("\"([0-9a-f.:]+/0)\"").findAll(yaml).map { it.groupValues[1] }.toList()

    @Test
    fun `a home network is carved out of the block rule`() {
        val home = HomeNetwork.parse("192.168.1.0/24")
        val yaml =
            ShoesConfigGenerator.generate(
                SstpConfig("u", "p", "h.example", homeNetworks = listOf(home)),
                tunFd = 3,
            )
        val block = blockList(yaml)
        assertFalse("- \"192.168.0.0/16\"" in block, block)
        assertTrue("- \"192.168.0.0/24\"" in block && "- \"192.168.128.0/17\"" in block, block)
        assertTrue("- \"10.0.0.0/8\"" in block && "- \"172.16.0.0/12\"" in block, block)
        assertEquals(listOf("::/0"), zeroMasks(yaml))
        assertTrue(yaml.trimEnd().endsWith("action: block"), yaml)
        assertEquals(1, Regex("client_chain:").findAll(yaml).count())
    }

    @Test
    fun `an OpenConnect home network changes only its own range`() {
        val home = HomeNetwork.parse("172.20.5.0/24")
        val config = OpenConnectConfig("u", "p", "h.example", homeNetworks = listOf(home))
        val block = blockList(ShoesConfigGenerator.generate(config, tunFd = 3))
        assertFalse("- \"172.16.0.0/12\"" in block, block)
        assertTrue("- \"172.20.4.0/24\"" in block && "- \"172.20.6.0/23\"" in block, block)
        assertTrue("- \"192.168.0.0/16\"" in block && "- \"10.0.0.0/8\"" in block, block)
        assertTrue("- \"127.0.0.0/8\"" in block && "- \"169.254.0.0/16\"" in block, block)
    }

    @Test
    fun `several home networks are each carved out and nothing else changes`() {
        val homes = HomeNetwork.parseList("192.168.1.0/24,192.168.20.0/24,10.9.0.0/16")
        val yaml = ShoesConfigGenerator.generate(SstpConfig("u", "p", "h.example", homeNetworks = homes), tunFd = 3)
        val block = blockList(yaml)
        listOf("192.168.0.0/16", "192.168.1.0/24", "192.168.20.0/24", "10.0.0.0/8", "10.9.0.0/16").forEach {
            assertFalse("- \"$it\"" in block, "$it in $block")
        }
        listOf("192.168.0.0/24", "192.168.21.0/24", "10.8.0.0/16", "10.10.0.0/15", "172.16.0.0/12").forEach {
            assertTrue("- \"$it\"" in block, "$it not in $block")
        }
        assertEquals(listOf("::/0"), zeroMasks(yaml))
        assertTrue(yaml.trimEnd().endsWith("action: block"), yaml)
        assertEquals(1, Regex("client_chain:").findAll(yaml).count())
    }

    @Test
    fun `without a home network the YAML is unchanged`() {
        listOf(SstpConfig("u", "p", "h.example"), OpenConnectConfig("u", "p", "h.example")).forEach { config ->
            val yaml = ShoesConfigGenerator.generate(config, tunFd = 3)
            assertTrue("- \"192.168.0.0/16\"" in blockList(yaml), yaml)
            assertEquals(emptyList(), config.homeNetworks)
        }
        val plain = SstpConfig("u", "p", "h.example")
        assertEquals(
            ShoesConfigGenerator.generate(plain, tunFd = 3),
            ShoesConfigGenerator.generate(plain.copy(homeNetworks = emptyList()), tunFd = 3),
        )
    }
}
