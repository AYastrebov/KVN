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
 *
 * A Phobos client `.conf` adds an `[instance]` section, the obfuscator's
 * settings, and produces a [WireGuardConfig] with [PhobosObfuscation] set:
 * the obfuscator's `target` is dialled in place of the `[Peer]` `Endpoint`.
 *
 * KVN's own `Through` in `[Peer]` is the [OuterServer] the tunnel goes through.
 */
fun parseWireGuardConfig(
    text: String,
    tag: String? = null,
): ServerConfig {
    val sections = parseIniSections(text)
    val instance = sections.instance ?: return buildWireGuardConfig(sections.iface, sections.peer, tag)
    require(AMNEZIA_KEYS.none { it in sections.iface }) { PHOBOS_ON_AMNEZIA }
    val (phobos, target) = phobosFrom(instance)
    val peer = target?.let { sections.peer + ("Endpoint" to it) } ?: sections.peer
    return CommonFields(sections.iface, peer, tag).toWireGuard().copy(phobos = phobos)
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

private class IniSections(
    val iface: Map<String, String>,
    val peer: Map<String, String>,
    val instance: Map<String, String>?,
)

private fun parseIniSections(text: String): IniSections {
    val iface = mutableMapOf<String, String>()
    val peer = mutableMapOf<String, String>()
    var instance: MutableMap<String, String>? = null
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
            line.equals("[instance]", ignoreCase = true) -> {
                require(instance == null) { "More than one [instance]: KVN takes one Phobos preset per config" }
                currentSection = mutableMapOf<String, String>().also { instance = it }
            }
            // Any other section — Phobos' [socks5] among them — is not ours,
            // and its keys must not land in the section before it.
            line.startsWith("[") && line.endsWith("]") -> currentSection = null
            currentSection != null && "=" in line ->
                currentSection.putIniValue(line, isPhobosInstance = currentSection === instance)
        }
    }
    return IniSections(iface, peer, instance)
}

/**
 * Stores one `key = value` line. In a Phobos `[instance]` the value ends at
 * its first `#`, as the reference's read_config_file cuts every line there
 * (config.c): `key = secret # shared` is the key `secret`.
 */
private fun MutableMap<String, String>.putIniValue(
    line: String,
    isPhobosInstance: Boolean,
) {
    val (key, value) = line.split("=", limit = 2).map { it.trim() }
    this[key] = if (isPhobosInstance) value.substringBefore('#').trim() else value
}

/**
 * Reads a Phobos `[instance]` section: the [PhobosObfuscation] and the
 * obfuscator's `target`, which is the server to dial. The `[Peer]`'s
 * `Endpoint` in such a file names the reference client's loopback proxy
 * instead, which shoes does not need — it applies the obfuscation itself.
 *
 * Keys follow the reference `wg-obfuscator` (`config.c`). `source-if`,
 * `source-lport`, `verbose` and `idle-timeout` configure that loopback
 * proxy and are ignored. A SOCKS5 client (`mode = socks5`) is refused: it
 * is a local proxy listener, the one thing KVN never opens.
 */
private fun phobosFrom(instance: Map<String, String>): Pair<PhobosObfuscation, String?> {
    // `wg` is the reference's alias (`config.c`: "wireguard (wg)"), and it
    // compares in lower case.
    val mode = instance["mode"]?.trim()?.lowercase()
    require(mode == null || mode == "wireguard" || mode == "wg") { PHOBOS_SOCKS5 }
    val key = instance["key"]?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("Missing key in [instance]")
    val masking =
        instance["masking"]?.let {
            PhobosObfuscation.Masking.parse(it) ?: throw IllegalArgumentException("Unknown Phobos masking \"$it\"")
        } ?: PhobosObfuscation.Masking.AUTO
    val phobos =
        PhobosObfuscation(
            key = key,
            masking = masking,
            maxDummy = instance.phobosNumber("max-dummy", PhobosObfuscation.MAX_DUMMY)?.toInt(),
            obfuscateBytes = instance.phobosNumber("obfuscate-bytes", PhobosObfuscation.OBFUSCATE_BYTES),
            mediaPt = instance.phobosNumber("media-pt", PhobosObfuscation.MEDIA_PT)?.toInt(),
            mediaSsrc = instance["media-ssrc"]?.takeIf { it.isNotBlank() }?.let(::parseSsrc),
            mediaClock = instance.phobosNumber("media-clock", PhobosObfuscation.MEDIA_CLOCK)?.toInt(),
        )
    return phobos to instance["target"]?.takeIf { it.isNotBlank() }
}

/**
 * A decimal Phobos value, checked against [range] while still a Long: an
 * out-of-range value must be refused, not narrowed to Int and wrapped into
 * a valid one (`max-dummy = 4294967336` would otherwise read as 40).
 */
private fun Map<String, String>.phobosNumber(
    key: String,
    range: LongRange,
): Long? =
    this[key]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        val value =
            raw.toLongOrNull() ?: throw IllegalArgumentException("Phobos $key must be a number (got \"$raw\")")
        require(value in range) { "Phobos $key must be ${range.first}-${range.last} (got $raw)" }
        value
    }

private const val HEX_RADIX = 16
private const val OCTAL_RADIX = 8

/**
 * `media-ssrc` as the reference reads it, a C-style unsigned 32-bit integer:
 * `0x` hex, leading-`0` octal, or decimal (awgtun's `parse_ssrc`). KVN
 * stores and writes it in decimal.
 */
private fun parseSsrc(raw: String): Long {
    val value = raw.trim()
    val parsed =
        when {
            value.startsWith("0x", ignoreCase = true) -> value.substring(2).toLongOrNull(HEX_RADIX)
            value.length > 1 && value.startsWith('0') -> value.substring(1).toLongOrNull(OCTAL_RADIX)
            else -> value.toLongOrNull()
        }
    require(parsed != null && parsed in PhobosObfuscation.U32) {
        "Phobos media-ssrc must be a 32-bit unsigned integer (got \"$raw\")"
    }
    return parsed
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

    val outer = peer[OuterServer.CONF_KEY]?.let { OuterServer.parse(percentDecode(it)) }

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
            outer = outer,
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
            outer = outer,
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

/** Shared with [parsePhobosLink], whose SOCKS5 payload has no `[Interface]` to reach here. */
internal const val PHOBOS_SOCKS5 = "Phobos SOCKS5 clients are not supported: KVN takes the WireGuard ones"

private const val PHOBOS_ON_AMNEZIA =
    "A Phobos [instance] cannot go with AmneziaWG keys: a Phobos server runs plain WireGuard"

/** Shared with [parseAmneziaJsonConfig], which refuses a second `peers` entry the same way. */
internal const val MORE_THAN_ONE_PEER = "More than one peer: KVN takes one server per config"
