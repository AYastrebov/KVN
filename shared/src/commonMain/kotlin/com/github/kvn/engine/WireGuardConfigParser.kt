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
 * 2.0's `Jc`/`Jmin`/`Jmax`, `S1`-`S4`, `H1`-`H4`, 3.0's `I1`-`I5`,
 * `HeaderProtectionKey`, `ContentPaddingAddition`, `RekeyAfterTime`,
 * `RekeyTimeout`, `RejectAfterTime`, `KeepaliveTimeout` and
 * `MaxHandshakeAttempts`, and 3.1's `RandomTrailers` and `DisableCookies`.
 */
fun parseWireGuardConfig(
    text: String,
    tag: String? = null,
): ServerConfig {
    val (iface, peer) = parseIniSections(text)
    return buildWireGuardConfig(iface, peer, tag)
}

/**
 * The config for an `[Interface]` and a `[Peer]` section already split into
 * their keys — the INI parser's second half, shared with
 * [parseAmneziaJsonConfig], which reads the same keys out of JSON. Key names
 * are the INI ones (`PrivateKey`, `Jc`, `H1`, …).
 */
internal fun buildWireGuardConfig(
    iface: Map<String, String>,
    peer: Map<String, String>,
    tag: String?,
): ServerConfig {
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
    var peers = 0

    for (line in text.lines().map { it.trim() }) {
        when {
            line.isBlank() || line.startsWith("#") || line.startsWith(";") -> continue
            line.equals("[Interface]", ignoreCase = true) -> currentSection = iface
            line.equals("[Peer]", ignoreCase = true) -> {
                // A second [Peer] would merge into the first: one peer's
                // endpoint with another's keys. KVN carries one server.
                require(++peers == 1) { MORE_THAN_ONE_PEER }
                currentSection = peer
            }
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
    val privateKey =
        iface["PrivateKey"]
            ?: throw IllegalArgumentException("Missing PrivateKey in [Interface]")
    val addresses =
        iface["Address"]?.split(",")?.map { it.trim() }
            ?: throw IllegalArgumentException("Missing Address in [Interface]")
    val mtu = iface["MTU"]?.toIntOrNull() ?: DEFAULT_MTU
    val publicKey =
        peer["PublicKey"]
            ?: throw IllegalArgumentException("Missing PublicKey in [Peer]")
    val presharedKey = peer["PresharedKey"]
    val allowedIps =
        peer["AllowedIPs"]?.split(",")?.map { it.trim() }
            ?: listOf("0.0.0.0/0", "::/0")

    // AmneziaWG 3.0 allows a range here in place of WireGuard's scalar.
    private val keepaliveRaw = peer["PersistentKeepalive"]
    val keepalive = keepaliveRaw?.toIntOrNull()
    val keepaliveRange = keepaliveRaw?.takeIf { it.isNotBlank() && it.toIntOrNull() == null }

    val endpoint =
        parseEndpoint(
            peer["Endpoint"] ?: throw IllegalArgumentException("Missing Endpoint in [Peer]"),
        )

    fun toWireGuard() =
        WireGuardConfig(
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

    fun toAmneziaWg(iface: Map<String, String>) =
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
            h1 = iface.amneziaValue("H1"),
            h2 = iface.amneziaValue("H2"),
            h3 = iface.amneziaValue("H3"),
            h4 = iface.amneziaValue("H4"),
            i1 = iface.amneziaValue("I1"),
            i2 = iface.amneziaValue("I2"),
            i3 = iface.amneziaValue("I3"),
            i4 = iface.amneziaValue("I4"),
            i5 = iface.amneziaValue("I5"),
            headerProtectionKey = iface.amneziaValue("HeaderProtectionKey"),
            contentPaddingAddition = iface.amneziaValue("ContentPaddingAddition"),
            rekeyAfterTime = iface.amneziaValue("RekeyAfterTime"),
            rekeyTimeout = iface.amneziaValue("RekeyTimeout"),
            rejectAfterTime = iface.amneziaValue("RejectAfterTime"),
            keepaliveTimeout = iface.amneziaValue("KeepaliveTimeout"),
            maxHandshakeAttempts = iface.amneziaValue("MaxHandshakeAttempts"),
            persistentKeepaliveInterval = keepaliveRange,
            randomTrailers = iface.amneziaFlag("RandomTrailers"),
            disableCookies = iface.amneziaFlag("DisableCookies"),
            host = endpoint.first,
            port = endpoint.second,
            tag = tag,
        )
}

/** WireGuard's conventional default when the config does not say. */
private const val DEFAULT_MTU = 1280

/**
 * `[Interface]` keys that mark a config as AmneziaWG rather than WireGuard.
 *
 * Presence is enough — a key set to its off value still says the config was
 * written for an AmneziaWG peer, and an AmneziaWG outbound with every
 * parameter left at its default is byte-identical to plain WireGuard anyway.
 * All but `DisableCookies` shape the wire format; that one only decides
 * whether this end answers with a cookie reply.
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
        "RandomTrailers",
        "DisableCookies",
    )

/**
 * Reads an optional AmneziaWG parameter, treating a blank value as unset.
 *
 * amneziawg-tools writes every I-parameter it knows about, so a config that
 * uses only `I1` still carries `I2 =` through `I5 =` with nothing after the
 * `=`. To shoes those are not the same as absent: it parses the value as a
 * custom packet signature and rejects the empty string with "invalid CPS
 * chain: empty chain", which fails the whole config rather than that one
 * field. The keys still count towards AmneziaWG detection, which reads key
 * presence and never looks at the value.
 */
private fun Map<String, String>.amneziaValue(key: String): String? = this[key]?.takeIf { it.isNotBlank() }

/** `on`/`off` as amneziawg-tools writes them, plus the spellings people type. */
private val TRUE_WORDS = setOf("on", "true", "1", "yes")
private val FALSE_WORDS = setOf("off", "false", "0", "no")

/**
 * Reads an AmneziaWG 3.1 boolean out of the `[Interface]` section.
 *
 * Absent means off, which is what shoes defaults to. A value that is neither
 * fails rather than falling back: both settings shape what goes on the wire,
 * and guessing `off` for a config that meant `on` would be indistinguishable
 * from a server that never answers.
 */
private fun Map<String, String>.amneziaFlag(key: String): Boolean {
    val raw = this[key] ?: return false
    val value = raw.lowercase()
    return when {
        value in TRUE_WORDS -> true
        value in FALSE_WORDS -> false
        else -> throw IllegalArgumentException(
            "$key must be on or off (got \"$raw\")",
        )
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

/** Shared with [parseAmneziaJsonConfig], which refuses a second `peers` entry the same way. */
internal const val MORE_THAN_ONE_PEER = "More than one peer: KVN takes one server per config"
