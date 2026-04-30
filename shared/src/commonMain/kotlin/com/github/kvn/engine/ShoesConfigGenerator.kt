package com.github.kvn.engine

/**
 * Generates a shoes YAML config for any [ServerConfig] variant (VLESS, VMess,
 * Trojan, Shadowsocks) and a TUN file descriptor.
 *
 * Output: one TUN config entry as a YAML list item with private-IP deny rules
 * and a single allow rule whose client_chain routes through the proxy.
 *
 * No localhost listener is ever emitted — by design.
 */
object ShoesConfigGenerator {

    private val PRIVATE_CIDRS = listOf(
        "10.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "::1/128",
        "fc00::/7",
    )

    /** Generate shoes YAML for a VLESS config. */
    fun generate(config: VlessConfig, tunFd: Int, dns: DnsProvider = DnsProvider.System): String =
        generate(config as ServerConfig, tunFd, dns)

    /** Generate shoes YAML for any supported protocol. */
    fun generate(config: ServerConfig, tunFd: Int, dns: DnsProvider = DnsProvider.System): String = buildString {
        appendLine("- device_fd: $tunFd")
        appendLine("  address: \"10.0.0.2\"")
        appendLine("  netmask: \"255.255.255.0\"")
        appendLine("  mtu: 9000")
        appendLine("  tcp_enabled: true")
        appendLine("  udp_enabled: true")
        if (dns != DnsProvider.System) {
            appendDnsConfig(dns)
        }
        appendLine("  rules:")

        appendLine("    - masks:")
        PRIVATE_CIDRS.forEach { appendLine("        - \"$it\"") }
        appendLine("      action: block")

        appendLine("    - masks: \"0.0.0.0/0\"")
        appendLine("      action: allow")
        appendLine("      client_chain:")
        appendLine("        address: \"${config.host}:${config.port}\"")
        appendLine("        protocol:")
        appendClientChain(config, indent = "          ")
    }

    private fun StringBuilder.appendClientChain(config: ServerConfig, indent: String) {
        when (config) {
            is VlessConfig       -> appendVlessChain(config, indent)
            is VmessConfig       -> appendVmessChain(config, indent)
            is TrojanConfig      -> appendTrojanChain(config, indent)
            is ShadowsocksConfig -> appendShadowsocksChain(config, indent)
            is NaiveProxyConfig  -> appendNaiveProxyChain(config, indent)
            is WireGuardConfig   -> appendWireGuardChain(config, indent)
            is AmneziaWgConfig   -> appendAmneziaWgChain(config, indent)
        }
    }

    // --- VLESS ---

    private fun StringBuilder.appendVlessChain(config: VlessConfig, indent: String) {
        val visionRequested = config.flow == "xtls-rprx-vision"
        when (val sec = config.security) {
            ServerConfig.Security.None -> appendVlessProtocol(config, indent)
            ServerConfig.Security.Tls -> {
                appendTlsLayer(config.sni, indent, visionRequested)
                appendVlessProtocol(config, "$indent  ")
            }
            is ServerConfig.Security.Reality -> {
                appendRealityLayer(sec, config.sni, indent, visionRequested)
                appendVlessProtocol(config, "$indent  ")
            }
        }
    }

    private fun StringBuilder.appendVlessProtocol(config: VlessConfig, indent: String) {
        appendLine("${indent}type: vless")
        appendLine("${indent}user_id: \"${config.uuid}\"")
        appendLine("${indent}udp_enabled: true")
    }

    // --- VMess ---

    private fun StringBuilder.appendVmessChain(config: VmessConfig, indent: String) {
        when (val sec = config.security) {
            ServerConfig.Security.None -> appendVmessProtocol(config, indent)
            ServerConfig.Security.Tls -> {
                appendTlsLayer(config.sni, indent)
                appendVmessProtocol(config, "$indent  ")
            }
            is ServerConfig.Security.Reality ->
                throw IllegalArgumentException("VMess does not support REALITY")
        }
    }

    private fun StringBuilder.appendVmessProtocol(config: VmessConfig, indent: String) {
        appendLine("${indent}type: vmess")
        appendLine("${indent}user_id: \"${config.uuid}\"")
        if (config.cipher != "auto") {
            appendLine("${indent}cipher: \"${config.cipher}\"")
        }
    }

    // --- Trojan ---

    private fun StringBuilder.appendTrojanChain(config: TrojanConfig, indent: String) {
        when (val sec = config.security) {
            ServerConfig.Security.None -> appendTrojanProtocol(config, indent)
            ServerConfig.Security.Tls -> {
                appendTlsLayer(config.sni, indent)
                appendTrojanProtocol(config, "$indent  ")
            }
            is ServerConfig.Security.Reality ->
                throw IllegalArgumentException("Trojan does not support REALITY")
        }
    }

    private fun StringBuilder.appendTrojanProtocol(config: TrojanConfig, indent: String) {
        appendLine("${indent}type: trojan")
        appendLine("${indent}password: \"${config.password}\"")
    }

    // --- Shadowsocks ---

    private fun StringBuilder.appendShadowsocksChain(config: ShadowsocksConfig, indent: String) {
        // Shadowsocks has its own encryption — no outer TLS/REALITY needed
        appendLine("${indent}type: shadowsocks")
        appendLine("${indent}cipher: \"${config.method}\"")
        appendLine("${indent}password: \"${config.password}\"")
    }

    // --- Shared layers ---

    private fun StringBuilder.appendTlsLayer(sni: String?, indent: String, vision: Boolean = false) {
        appendLine("${indent}type: tls")
        sni?.let { appendLine("${indent}sni_hostname: \"$it\"") }
        appendLine("${indent}verify: true")
        if (vision) appendLine("${indent}vision: true")
        appendLine("${indent}protocol:")
    }

    private fun StringBuilder.appendRealityLayer(
        reality: ServerConfig.Security.Reality,
        sni: String?,
        indent: String,
        vision: Boolean = false,
    ) {
        appendLine("${indent}type: reality")
        appendLine("${indent}public_key: \"${reality.publicKey}\"")
        appendLine("${indent}short_id: \"${reality.shortId}\"")
        sni?.let { appendLine("${indent}sni_hostname: \"$it\"") }
        if (vision) appendLine("${indent}vision: true")
        appendLine("${indent}protocol:")
    }

    // --- NaiveProxy ---

    private fun StringBuilder.appendNaiveProxyChain(config: NaiveProxyConfig, indent: String) {
        // NaiveProxy requires TLS with ALPN h2 (HTTP/2 CONNECT)
        appendLine("${indent}type: tls")
        val sni = config.sni ?: config.host
        appendLine("${indent}sni_hostname: \"$sni\"")
        appendLine("${indent}verify: true")
        appendLine("${indent}alpn_protocols: [\"h2\"]")
        appendLine("${indent}protocol:")
        appendLine("${indent}  type: naiveproxy")
        appendLine("${indent}  username: \"${config.username}\"")
        appendLine("${indent}  password: \"${config.password}\"")
    }

    // --- WireGuard ---

    private fun StringBuilder.appendWireGuardChain(config: WireGuardConfig, indent: String) {
        appendLine("${indent}type: wireguard")
        appendLine("${indent}private_key: \"${config.privateKey}\"")
        appendLine("${indent}peer_public_key: \"${config.peerPublicKey}\"")
        config.presharedKey?.let { appendLine("${indent}preshared_key: \"$it\"") }
        appendAddressList("${indent}local_addresses", config.localAddresses)
        appendAddressList("${indent}allowed_ips", config.allowedIps)
        config.persistentKeepalive?.let { appendLine("${indent}persistent_keepalive: $it") }
        appendLine("${indent}mtu: ${config.mtu}")
    }

    // --- AmneziaWG ---

    private fun StringBuilder.appendAmneziaWgChain(config: AmneziaWgConfig, indent: String) {
        appendLine("${indent}type: amneziawg")
        appendLine("${indent}private_key: \"${config.privateKey}\"")
        appendLine("${indent}peer_public_key: \"${config.peerPublicKey}\"")
        config.presharedKey?.let { appendLine("${indent}preshared_key: \"$it\"") }
        appendAddressList("${indent}local_addresses", config.localAddresses)
        appendAddressList("${indent}allowed_ips", config.allowedIps)
        config.persistentKeepalive?.let { appendLine("${indent}persistent_keepalive: $it") }
        appendLine("${indent}mtu: ${config.mtu}")
        appendLine("${indent}awg:")
        appendLine("${indent}  jc: ${config.jc}")
        appendLine("${indent}  jmin: ${config.jmin}")
        appendLine("${indent}  jmax: ${config.jmax}")
        appendLine("${indent}  s1: ${config.s1}")
        appendLine("${indent}  s2: ${config.s2}")
        appendLine("${indent}  s3: ${config.s3}")
        appendLine("${indent}  s4: ${config.s4}")
        appendLine("${indent}  h1: \"${config.h1}\"")
        appendLine("${indent}  h2: \"${config.h2}\"")
        appendLine("${indent}  h3: \"${config.h3}\"")
        appendLine("${indent}  h4: \"${config.h4}\"")
    }

    private fun StringBuilder.appendAddressList(prefix: String, addresses: List<String>) {
        if (addresses.size == 1) {
            appendLine("$prefix: \"${addresses.first()}\"")
        } else {
            appendLine("$prefix:")
            addresses.forEach { appendLine("$prefix  - \"$it\"") }
        }
    }

    // --- DNS ---

    private fun StringBuilder.appendDnsConfig(dns: DnsProvider) {
        appendLine("  dns:")
        appendLine("    servers:")
        appendLine("      - url: \"${dns.dohUrl}\"")
        appendLine("        ip_strategy: ipv4_then_ipv6")
        appendLine("        timeout_secs: 5")
    }
}
