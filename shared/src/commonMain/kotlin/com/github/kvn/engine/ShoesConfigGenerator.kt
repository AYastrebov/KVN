package com.github.kvn.engine

/**
 * Generates a shoes YAML config string for a given [VlessConfig] and TUN fd.
 *
 * Output structure (one TUN config entry as a YAML list item):
 *  - TUN settings (`device_fd`, `address`, `netmask`, `mtu`, `tcp_enabled`, `udp_enabled`).
 *  - A `rules:` block:
 *      1. A `deny` rule covering all RFC-1918 / loopback / link-local CIDRs (SSRF prevention).
 *      2. An `allow` rule for `0.0.0.0/0` whose `client_chain` carries the VLESS server.
 *
 * Client-chain layering follows shoes' actual client format (verified against
 * `examples/reality_vision_client.yaml`, `examples/reality_client.yaml`, and
 * `CONFIG.md`):
 *
 *  - **Plain VLESS** — no outer security layer:
 *    ```yaml
 *    protocol:
 *      type: vless
 *      user_id: "..."
 *      udp_enabled: true
 *    ```
 *  - **VLESS + TLS** — `type: tls` is the outer protocol; `vision: true` lives
 *    on the TLS layer (NOT on VLESS); inner protocol nested.
 *  - **VLESS + REALITY** — `type: reality` is its own protocol type (NOT nested
 *    under `tls`); `vision: true` lives on the REALITY layer.
 *
 * The `fingerprint` field on [VlessConfig] (uTLS fp) is intentionally not
 * emitted — shoes uses rustls and has no uTLS-equivalent.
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

    fun generate(config: VlessConfig, tunFd: Int): String = buildString {
        appendLine("- device_fd: $tunFd")
        appendLine("  address: \"10.0.0.2\"")
        appendLine("  netmask: \"255.255.255.0\"")
        appendLine("  mtu: 9000")
        appendLine("  tcp_enabled: true")
        appendLine("  udp_enabled: true")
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

    private fun StringBuilder.appendClientChain(config: VlessConfig, indent: String) {
        val visionRequested = config.flow == "xtls-rprx-vision"
        when (val sec = config.security) {
            VlessConfig.Security.None -> {
                // Plain VLESS — no outer security. Vision is silently dropped
                // (it requires a TLS or REALITY outer layer).
                appendVlessProtocol(config, indent)
            }
            VlessConfig.Security.Tls -> {
                appendLine("${indent}type: tls")
                config.sni?.let { appendLine("${indent}sni_hostname: \"$it\"") }
                appendLine("${indent}verify: true")
                if (visionRequested) appendLine("${indent}vision: true")
                appendLine("${indent}protocol:")
                appendVlessProtocol(config, indent = "$indent  ")
            }
            is VlessConfig.Security.Reality -> {
                appendLine("${indent}type: reality")
                appendLine("${indent}public_key: \"${sec.publicKey}\"")
                appendLine("${indent}short_id: \"${sec.shortId}\"")
                config.sni?.let { appendLine("${indent}sni_hostname: \"$it\"") }
                if (visionRequested) appendLine("${indent}vision: true")
                appendLine("${indent}protocol:")
                appendVlessProtocol(config, indent = "$indent  ")
            }
        }
    }

    private fun StringBuilder.appendVlessProtocol(config: VlessConfig, indent: String) {
        appendLine("${indent}type: vless")
        appendLine("${indent}user_id: \"${config.uuid}\"")
        appendLine("${indent}udp_enabled: true")
    }
}
