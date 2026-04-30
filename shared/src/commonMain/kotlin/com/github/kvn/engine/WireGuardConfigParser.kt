package com.github.kvn.engine

/**
 * Parses standard WireGuard INI-style config files into [WireGuardConfig].
 *
 * Supports the `[Interface]` and `[Peer]` sections as used by the official
 * WireGuard app, AmneziaVPN, and other clients.
 *
 * Example input:
 * ```
 * [Interface]
 * PrivateKey = ABC123...
 * Address = 10.0.0.2/32
 * DNS = 1.1.1.1
 * MTU = 1280
 *
 * [Peer]
 * PublicKey = XYZ789...
 * PresharedKey = PSK456...
 * Endpoint = wg.example.com:51820
 * AllowedIPs = 0.0.0.0/0, ::/0
 * PersistentKeepalive = 25
 * ```
 *
 * AmneziaWG extensions (Jc, Jmin, Jmax, S1-S4, H1-H4) are also supported
 * in the `[Interface]` section, producing an [AmneziaWgConfig] instead.
 */
fun parseWireGuardConfig(text: String, tag: String? = null): ServerConfig {
    val lines = text.lines().map { it.trim() }
    val iface = mutableMapOf<String, String>()
    val peer = mutableMapOf<String, String>()
    var currentSection: MutableMap<String, String>? = null

    for (line in lines) {
        when {
            line.isBlank() || line.startsWith("#") || line.startsWith(";") -> continue
            line.equals("[Interface]", ignoreCase = true) -> currentSection = iface
            line.equals("[Peer]", ignoreCase = true) -> currentSection = peer
            currentSection != null && "=" in line -> {
                val (key, value) = line.split("=", limit = 2).map { it.trim() }
                currentSection[key] = value
            }
        }
    }

    val privateKey = iface["PrivateKey"]
        ?: throw IllegalArgumentException("Missing PrivateKey in [Interface]")
    val addresses = iface["Address"]?.split(",")?.map { it.trim() }
        ?: throw IllegalArgumentException("Missing Address in [Interface]")
    val mtu = iface["MTU"]?.toIntOrNull() ?: 1280

    val publicKey = peer["PublicKey"]
        ?: throw IllegalArgumentException("Missing PublicKey in [Peer]")
    val presharedKey = peer["PresharedKey"]
    val endpoint = peer["Endpoint"]
        ?: throw IllegalArgumentException("Missing Endpoint in [Peer]")
    val allowedIps = peer["AllowedIPs"]?.split(",")?.map { it.trim() }
        ?: listOf("0.0.0.0/0", "::/0")
    val keepalive = peer["PersistentKeepalive"]?.toIntOrNull()

    val (host, port) = parseEndpoint(endpoint)

    // Detect AmneziaWG by presence of H1-H4 params
    val h1 = iface["H1"]
    val h2 = iface["H2"]
    val h3 = iface["H3"]
    val h4 = iface["H4"]

    return if (h1 != null && h2 != null && h3 != null && h4 != null) {
        AmneziaWgConfig(
            privateKey = privateKey,
            peerPublicKey = publicKey,
            presharedKey = presharedKey,
            localAddresses = addresses,
            allowedIps = allowedIps,
            persistentKeepalive = keepalive,
            mtu = mtu,
            jc = iface["Jc"]?.toIntOrNull() ?: 0,
            jmin = iface["Jmin"]?.toIntOrNull() ?: 0,
            jmax = iface["Jmax"]?.toIntOrNull() ?: 0,
            s1 = iface["S1"]?.toIntOrNull() ?: 0,
            s2 = iface["S2"]?.toIntOrNull() ?: 0,
            s3 = iface["S3"]?.toIntOrNull() ?: 0,
            s4 = iface["S4"]?.toIntOrNull() ?: 0,
            h1 = h1, h2 = h2, h3 = h3, h4 = h4,
            host = host,
            port = port,
            tag = tag,
        )
    } else {
        WireGuardConfig(
            privateKey = privateKey,
            peerPublicKey = publicKey,
            presharedKey = presharedKey,
            localAddresses = addresses,
            allowedIps = allowedIps,
            persistentKeepalive = keepalive,
            mtu = mtu,
            host = host,
            port = port,
            tag = tag,
        )
    }
}

private fun parseEndpoint(endpoint: String): Pair<String, Int> {
    // Handle IPv6: [::1]:51820
    val lastColon = endpoint.lastIndexOf(':')
    require(lastColon > 0) { "Invalid endpoint (missing port): $endpoint" }
    val host = endpoint.substring(0, lastColon).removeSurrounding("[", "]")
    val port = endpoint.substring(lastColon + 1).toIntOrNull()
        ?: throw IllegalArgumentException("Invalid port in endpoint: $endpoint")
    return host to port
}
