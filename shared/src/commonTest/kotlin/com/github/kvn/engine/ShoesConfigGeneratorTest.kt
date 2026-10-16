package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShoesConfigGeneratorTest {
    private val tlsConfig = VlessConfig(
        uuid = "11111111-2222-3333-4444-555555555555",
        host = "srv.example.com",
        port = 443,
        security = ServerConfig.Security.Tls,
        flow = "xtls-rprx-vision",
        sni = "srv.example.com",
        fingerprint = "chrome",
        tag = "tls-vision",
    )

    private val realityConfig = VlessConfig(
        uuid = "6f247fa1-aaaa-bbbb-cccc-deadbeef0000",
        host = "srv.example.com",
        port = 443,
        security = ServerConfig.Security.Reality(
            publicKey = "PUBLIC_KEY_VALUE",
            shortId = "01ab",
        ),
        flow = "xtls-rprx-vision",
        sni = "www.cloudflare.com",
        fingerprint = "chrome",
        tag = "reality",
    )

    private val plainConfig = VlessConfig(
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
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
            "127.0.0.0/8", "169.254.0.0/16", "::1/128", "fc00::/7",
        ).forEach { cidr ->
            assertTrue("\"$cidr\"" in yaml, "Private CIDR $cidr missing from YAML")
        }
        assertTrue("action: block" in yaml)
    }

    @Test
    fun `IPv6 is blocked outright rather than left to the shoes default`() {
        // The allow rule is `0.0.0.0/0`, so a v6 destination matches no rule and
        // the outcome would otherwise depend on shoes' default for an unmatched
        // packet. A leak guard must not rest on that. See
        // docs/known-issues-ipv6-leak.md.
        val yaml = ShoesConfigGenerator.generate(plainConfig, tunFd = 1)
        val v6Block = yaml.indexOf("- masks: \"::/0\"")
        val v4Allow = yaml.indexOf("- masks: \"0.0.0.0/0\"")
        assertTrue(v6Block != -1, "No ::/0 rule — IPv6 reaching the tunnel would be unhandled")
        assertTrue(
            v6Block < v4Allow,
            "The ::/0 block must precede the v4 allow rule, or ordering decides the outcome",
        )
        assertTrue(
            yaml.substring(v6Block).startsWith("- masks: \"::/0\"\n      action: block"),
            "The ::/0 rule must block; proxying v6 is a different change entirely",
        )
    }

    @Test
    fun `VLESS plain TLS YAML snapshot`() {
        val yaml = ShoesConfigGenerator.generate(tlsConfig, tunFd = 7)
        val expected = """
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
                - masks: "::/0"
                  action: block
                - masks: "0.0.0.0/0"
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
        assertTrue("type: tls" !in yaml,
            "REALITY is its own protocol type, not nested under tls")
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
}
