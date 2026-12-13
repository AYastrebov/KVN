package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerDnsTest {
    private val router =
        OpenConnectConfig(
            username = "u",
            password = "p",
            host = "203.0.113.9",
            sni = "router.example",
            camouflageSecret = "abc",
        )

    @Test
    fun `only an SSTP or OpenConnect server at a literal with the DNS left alone uses its own DNS`() {
        assertTrue(router.usesServerDns(DnsChoice.Default))
        assertTrue(SstpConfig("u", "p", "2001:db8::9").usesServerDns(DnsChoice.Default))
        assertFalse(router.copy(host = "router.example").usesServerDns(DnsChoice.Default))
        assertFalse(router.usesServerDns(DnsChoice.Preset(DnsProvider.Cloudflare)))
        assertFalse(router.usesServerDns(DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "192.168.1.1")))
        val vless =
            VlessConfig(
                uuid = "1-2-3-4-5",
                host = "203.0.113.9",
                port = 443,
                security = ServerConfig.Security.Tls,
            )
        assertFalse(vless.usesServerDns(DnsChoice.Default))
    }

    @Test
    fun `the server's DNS is asked through the rule's own hop`() {
        assertEquals(
            """
            - device_fd: 3
              address: "10.0.0.2"
              netmask: "255.255.255.0"
              mtu: 9000
              tcp_enabled: true
              udp_enabled: true
              dns_hijack: true
              dns:
                servers:
                  - url: "tcp://192.0.2.53:53"
                    client_chain:
                      address: "203.0.113.9:443"
                      protocol:
                        type: openconnect
                        username: "u"
                        password: "p"
                        camouflage_secret: "abc"
                        session_dns_alias: "192.0.2.53"
                        tls:
                          sni_hostname: "router.example"
                    ip_strategy: ipv4_then_ipv6
                    timeout_secs: 5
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
                    address: "203.0.113.9:443"
                    protocol:
                      type: openconnect
                      username: "u"
                      password: "p"
                      camouflage_secret: "abc"
                      session_dns_alias: "192.0.2.53"
                      tls:
                        sni_hostname: "router.example"
                - masks: "::/0"
                  action: block
            """.trimIndent() + "\n",
            ShoesConfigGenerator.generate(router, tunFd = 3),
        )
    }

    @Test
    fun `an override leaves the server's DNS out and the rules as they were`() {
        val cloudflare = DnsChoice.Preset(DnsProvider.Cloudflare)
        listOf(
            ShoesConfigGenerator.generate(router, tunFd = 3, dns = cloudflare),
            ShoesConfigGenerator.generate(router.copy(host = "router.example"), tunFd = 3),
            ShoesConfigGenerator.generate(SstpConfig("u", "p", "router.example"), tunFd = 3),
        ).forEach { yaml ->
            assertFalse("dns_hijack" in yaml || "session_dns_alias" in yaml, yaml)
        }
        // The block and the allow rule are what they were; the hop only gains the alias.
        val rules = { yaml: String -> yaml.substringAfter("  rules:").lines().filterNot { "session_dns_alias" in it } }
        assertEquals(
            rules(ShoesConfigGenerator.generate(router, tunFd = 3, dns = cloudflare)),
            rules(ShoesConfigGenerator.generate(router, tunFd = 3)),
        )
    }
}
