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
 * AmneziaWG extensions in the `[Interface]` section produce an
 * [AmneziaWgConfig] instead. Key names follow `amneziawg-tools/src/config.c`:
 * 2.0's `Jc`/`Jmin`/`Jmax`, `S1`-`S4`, `H1`-`H4`, and 3.0's `I1`-`I5`,
 * `HeaderProtectionKey`, `ContentPaddingAddition`, `RekeyAfterTime`,
 * `RekeyTimeout`, `RejectAfterTime`, `KeepaliveTimeout` and
 * `MaxHandshakeAttempts`.
 */
fun parseWireGuardConfig(
    text: String,
    tag: String? = null,
): ServerConfig {
    val (iface, peer) = parseIniSections(text)
    rejectUnsupportedAmneziaKeys(iface)

    val common = CommonFields(iface, peer, tag)

    // AmneziaWG 2.0 always carries H1-H4, but a 3.0 config may omit them (shoes
    // then uses WireGuard's 1/2/3/4) while still shaping the wire format through
    // the junk, padding, signature or header-protection parameters. Keying
    // detection on H1-H4 alone would silently downgrade such a config to plain
    // WireGuard, which cannot connect to an AmneziaWG peer.
    return if (AMNEZIA_KEYS.any { it in iface }) {
        common.toAmneziaWg(iface)
    } else {
        common.toWireGuard()
    }
}

private fun parseIniSections(text: String): Pair<Map<String, String>, Map<String, String>> {
    val iface = mutableMapOf<String, String>()
    val peer = mutableMapOf<String, String>()
    var currentSection: MutableMap<String, String>? = null

    for (line in text.lines().map { it.trim() }) {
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
    return iface to peer
}

/**
 * The fields both WireGuard and AmneziaWG need, validated once.
 *
 * Exists so the two builders below stay short enough to read; the AmneziaWG one
 * already carries twenty-odd obfuscation parameters of its own.
 */
private class CommonFields(
    iface: Map<String, String>,
    peer: Map<String, String>,
    val tag: String?,
) {
    val privateKey = iface["PrivateKey"]
        ?: throw IllegalArgumentException("Missing PrivateKey in [Interface]")
    val addresses = iface["Address"]?.split(",")?.map { it.trim() }
        ?: throw IllegalArgumentException("Missing Address in [Interface]")
    val mtu = iface["MTU"]?.toIntOrNull() ?: DEFAULT_MTU
    val publicKey = peer["PublicKey"]
        ?: throw IllegalArgumentException("Missing PublicKey in [Peer]")
    val presharedKey = peer["PresharedKey"]
    val allowedIps = peer["AllowedIPs"]?.split(",")?.map { it.trim() }
        ?: listOf("0.0.0.0/0", "::/0")

    // AmneziaWG 3.0 allows a range here in place of WireGuard's scalar.
    private val keepaliveRaw = peer["PersistentKeepalive"]
    val keepalive = keepaliveRaw?.toIntOrNull()
    val keepaliveRange = keepaliveRaw?.takeIf { it.toIntOrNull() == null }

    val endpoint = parseEndpoint(
        peer["Endpoint"] ?: throw IllegalArgumentException("Missing Endpoint in [Peer]"),
    )

    fun toWireGuard() = WireGuardConfig(
        privateKey = privateKey,
        peerPublicKey = publicKey,
        presharedKey = presharedKey,
        localAddresses = addresses,
        allowedIps = allowedIps,
        persistentKeepalive = keepalive,
        mtu = mtu,
        host = endpoint.first,
        port = endpoint.second,
        tag = tag,
    )

    fun toAmneziaWg(iface: Map<String, String>) = AmneziaWgConfig(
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
        h1 = iface["H1"],
        h2 = iface["H2"],
        h3 = iface["H3"],
        h4 = iface["H4"],
        i1 = iface["I1"],
        i2 = iface["I2"],
        i3 = iface["I3"],
        i4 = iface["I4"],
        i5 = iface["I5"],
        headerProtectionKey = iface["HeaderProtectionKey"],
        contentPaddingAddition = iface["ContentPaddingAddition"],
        rekeyAfterTime = iface["RekeyAfterTime"],
        rekeyTimeout = iface["RekeyTimeout"],
        rejectAfterTime = iface["RejectAfterTime"],
        keepaliveTimeout = iface["KeepaliveTimeout"],
        maxHandshakeAttempts = iface["MaxHandshakeAttempts"],
        persistentKeepaliveInterval = keepaliveRange,
        host = endpoint.first,
        port = endpoint.second,
        tag = tag,
    )
}

/** WireGuard's conventional default when the config does not say. */
private const val DEFAULT_MTU = 1280

/**
 * `[Interface]` keys that mark a config as AmneziaWG rather than WireGuard.
 * Any one of them changes the wire format.
 */
private val AMNEZIA_KEYS =
    listOf(
        "Jc",
        "Jmin",
        "Jmax",
        "S1",
        "S2",
        "S3",
        "S4",
        "H1",
        "H2",
        "H3",
        "H4",
        "I1",
        "I2",
        "I3",
        "I4",
        "I5",
        "HeaderProtectionKey",
        "ContentPaddingAddition",
    )

/**
 * AmneziaWG keys that shoes has no field for.
 *
 * Both shape the wire format, so a config carrying one cannot work through
 * shoes at all. Failing here names the key; ignoring it would produce a tunnel
 * that behaves exactly like an unreachable server.
 */
private val UNSUPPORTED_AMNEZIA_KEYS = listOf("RandomTrailers", "DisableCookies")

private fun rejectUnsupportedAmneziaKeys(iface: Map<String, String>) {
    val present = UNSUPPORTED_AMNEZIA_KEYS.filter { it in iface }
    require(present.isEmpty()) {
        "AmneziaWG parameter(s) ${present.joinToString(", ")} are not supported by the " +
            "shoes engine, and a config using them cannot connect. Ask for a config without them."
    }
}

private fun parseEndpoint(endpoint: String): Pair<String, Int> {
    // Handle IPv6: [::1]:51820
    val lastColon = endpoint.lastIndexOf(':')
    require(lastColon > 0) { "Invalid endpoint (missing port): $endpoint" }
    val host = endpoint.substring(0, lastColon).removeSurrounding("[", "]")
    val port =
        endpoint.substring(lastColon + 1).toIntOrNull()
            ?: throw IllegalArgumentException("Invalid port in endpoint: $endpoint")
    return host to port
}
