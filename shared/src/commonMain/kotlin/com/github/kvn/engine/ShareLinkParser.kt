package com.github.kvn.engine

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Share-link schemes KVN has removed, and why.
 *
 * Both were dropped as structurally unviable rather than merely unfashionable:
 * Trojan is identifiable from handshake-phase packet sizes alone (TLS-in-TLS),
 * and VLESS supersedes VMess with no case left where VMess is preferable.
 */
private val REMOVED_SCHEMES =
    mapOf(
        "vmess://" to "VMess is no longer supported — VLESS with REALITY replaces it",
        "trojan://" to "Trojan is no longer supported — it is detectable by TLS-in-TLS " +
            "analysis; use VLESS with REALITY",
    )

/**
 * The share-link schemes and their readers, matched case-sensitively in this
 * order. A table rather than branches of [parseShareLink]'s `when`, which
 * every protocol added made longer.
 */
private val LINK_PARSERS: List<Pair<String, (String) -> ServerConfig>> =
    listOf(
        "vless://" to ::parseVlessUrl,
        "ss://" to ::parseShadowsocksUrl,
        "hy2://" to ::parseHysteria2Url,
        "hysteria2://" to ::parseHysteria2Url,
        "naive+https://" to ::parseNaiveProxyUrl,
        "mierus://" to ::parseMieruUrl,
        "mieru://" to ::parseMieruUrl,
    )

/**
 * Parses any supported share link or config into a [ServerConfig].
 *
 * Supported formats:
 * - Share links: `vless://`, `ss://`, `hy2://` / `hysteria2://`, `naive+https://`,
 *   `mierus://`, and KVN's own `sstp://` (see [parseSstpUrl]) and
 *   `openconnect://` (see [parseOpenConnectUrl]), and a Phobos panel's
 *   `phobos://` (see [parsePhobosLink])
 * - WireGuard/AmneziaWG INI config (`[Interface]` first, after any comments)
 * - WireGuard/AmneziaWG JSON config as the Amnezia client exports it (starts
 *   with `{`; see [parseAmneziaJsonConfig])
 * - Amnezia `vpn://` keys for an AmneziaWG or WireGuard server (see
 *   [parseAmneziaVpnKey])
 *
 * Throws [RemovedProtocolException] for a dropped protocol, or plain
 * [IllegalArgumentException] on malformed or never-supported input.
 */
fun parseShareLink(link: String): ServerConfig {
    val trimmed = link.trim()
    REMOVED_SCHEMES.forEach { (scheme, reason) ->
        if (trimmed.startsWith(scheme, ignoreCase = true)) {
            throw RemovedProtocolException(scheme, reason)
        }
    }
    LINK_PARSERS
        .firstOrNull { (scheme, _) -> trimmed.startsWith(scheme) }
        ?.let { (_, parse) -> return parse(trimmed) }
    return when {
        trimmed.startsWith(SSTP_SCHEME, ignoreCase = true) -> parseSstpUrl(trimmed)
        trimmed.startsWith(OPENCONNECT_SCHEME, ignoreCase = true) -> parseOpenConnectUrl(trimmed)
        trimmed.startsWith(PHOBOS_SCHEME, ignoreCase = true) -> parsePhobosLink(trimmed)
        trimmed.startsWith(VPN_KEY_SCHEME, ignoreCase = true) -> parseAmneziaVpnKey(trimmed)
        isIniConfig(trimmed) -> parseWireGuardConfig(trimmed)
        trimmed.startsWith("{") -> parseAmneziaJsonConfig(trimmed)
        else -> throw IllegalArgumentException(
            "Unsupported protocol or config format",
        )
    }
}

/**
 * True when the first line that is not blank or a `#`/`;` comment is
 * `[Interface]`. Exporters head their `.conf` with comments — the Amnezia
 * Premium portal with `# VPN Key: vpn://…`, which names the subscription and
 * is not read.
 */
fun isIniConfig(text: String): Boolean =
    text
        .lineSequence()
        .map(String::trim)
        .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(";") }
        .equals("[Interface]", ignoreCase = true)

// ---------- Shadowsocks ----------

/**
 * Parses Shadowsocks share links in two formats:
 * 1. SIP002: `ss://base64(method:password)@host:port#tag`
 * 2. Legacy: `ss://base64(method:password@host:port)#tag`
 */
@OptIn(ExperimentalEncodingApi::class)
fun parseShadowsocksUrl(url: String): ShadowsocksConfig {
    require(url.startsWith("ss://")) { "Not an ss:// URL" }
    val rest = url.removePrefix("ss://")

    val (beforeFragment, tag) =
        rest
            .split('#', limit = 2)
            .let { if (it.size == 2) it[0] to percentDecode(it[1]) else it[0] to null }

    return if ('@' in beforeFragment) {
        // SIP002 format: base64(method:password)@host:port
        parseShadowsocksSip002(beforeFragment, tag)
    } else {
        // Legacy format: base64(method:password@host:port)
        parseShadowsocksLegacy(beforeFragment, tag)
    }
}

@OptIn(ExperimentalEncodingApi::class)
private fun parseShadowsocksSip002(
    encoded: String,
    tag: String?,
): ShadowsocksConfig {
    val atIdx = encoded.indexOf('@')
    val userInfoBase64 = encoded.substring(0, atIdx)
    val hostPort = encoded.substring(atIdx + 1)

    val userInfo =
        try {
            Base64.decode(padBase64(userInfoBase64)).decodeToString()
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid base64 in ss:// userinfo: ${e.message}")
        }

    val colonIdx = userInfo.indexOf(':')
    require(colonIdx > 0) { "Invalid method:password format in ss:// URL" }
    val method = userInfo.substring(0, colonIdx)
    val password = userInfo.substring(colonIdx + 1)

    requireSupportedCipher(method)
    val (host, port) = parseAuthority(hostPort)

    return ShadowsocksConfig(
        method = method,
        password = password,
        host = host,
        port = port,
        tag = tag,
    )
}

@OptIn(ExperimentalEncodingApi::class)
private fun parseShadowsocksLegacy(
    encoded: String,
    tag: String?,
): ShadowsocksConfig {
    val decoded =
        try {
            Base64.decode(padBase64(encoded)).decodeToString()
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid base64 in ss:// legacy URL: ${e.message}")
        }

    val atIdx = decoded.indexOf('@')
    require(atIdx > 0) { "Invalid format: missing @ in decoded ss:// URL" }
    val methodPassword = decoded.substring(0, atIdx)
    val hostPort = decoded.substring(atIdx + 1)

    val colonIdx = methodPassword.indexOf(':')
    require(colonIdx > 0) { "Invalid method:password in ss:// URL" }
    val method = methodPassword.substring(0, colonIdx)
    val password = methodPassword.substring(colonIdx + 1)

    requireSupportedCipher(method)
    val (host, port) = parseAuthority(hostPort)

    return ShadowsocksConfig(
        method = method,
        password = password,
        host = host,
        port = port,
        tag = tag,
    )
}

/**
 * Rejects the legacy AEAD ciphers.
 *
 * They are what the GFW's staged active-probing attack targets: a candidate is
 * classified on the first packet's length and entropy, then confirmed with
 * replay probes. Shadowsocks 2022's mandatory replay protection stops that
 * escalation. Naming the cipher in the message matters — the user needs to ask
 * their provider for a 2022 link, not conclude that KVN cannot do Shadowsocks.
 */
private fun requireSupportedCipher(method: String) {
    require(method in ShadowsocksConfig.SUPPORTED_CIPHERS) {
        "Shadowsocks cipher '$method' is not supported — it is a legacy AEAD cipher " +
            "vulnerable to active probing. Use a 2022-blake3-* cipher."
    }
}

// ---------- Hysteria2 ----------

/**
 * Parses a Hysteria2 share link:
 * `hy2://password@host:port?sni=&obfs=salamander&obfs-password=&insecure=1#tag`
 *
 * `hysteria2://` is accepted as the long form of the same scheme. The password
 * is one opaque string — a server that authenticates by user and password
 * distributes it already joined as `user:password`.
 */
fun parseHysteria2Url(url: String): Hysteria2Config {
    val rest =
        when {
            url.startsWith("hy2://") -> url.removePrefix("hy2://")
            url.startsWith("hysteria2://") -> url.removePrefix("hysteria2://")
            else -> throw IllegalArgumentException("Not a hy2:// or hysteria2:// URL")
        }

    val (beforeFragment, tag) =
        rest
            .split('#', limit = 2)
            .let { if (it.size == 2) it[0] to percentDecode(it[1]) else it[0] to null }

    val atIdx = beforeFragment.lastIndexOf('@')
    require(atIdx > 0) { "Missing password in hy2:// URL" }
    val password = percentDecode(beforeFragment.substring(0, atIdx))

    val (authority, query) =
        beforeFragment
            .substring(atIdx + 1)
            .split('?', limit = 2)
            .let { if (it.size == 2) it[0] to it[1] else it[0] to "" }

    // The multi-port form puts the range where the port goes — `host:20000-50000`
    // — rather than in a query parameter, so the authority is split by hand here
    // instead of through parseAuthority, whose port is an Int.
    val (host, port, portHopping) = parseHysteria2Authority(authority)
    val params = parseQueryParams(query)

    // shoes implements Salamander only. Rejecting an unknown obfs is the point:
    // a mismatched obfuscation produces no error on either side, so a silently
    // ignored setting is indistinguishable from an unreachable server.
    val obfs = params["obfs"]?.lowercase()
    require(obfs == null || obfs == "salamander") {
        "Unsupported Hysteria2 obfuscation '$obfs' — shoes implements salamander only"
    }
    val obfsPassword = params["obfs-password"]
    require(obfs == null || obfsPassword != null) {
        "obfs=salamander requires obfs-password"
    }

    // Present in links generated for a self-signed test server. shoes calls the
    // inverse `verify`.
    val insecure = params["insecure"] == "1" || params["insecure"].equals("true", ignoreCase = true)

    return Hysteria2Config(
        password = password,
        host = host,
        port = port,
        sni = params["sni"],
        obfsPassword = obfsPassword?.takeIf { obfs != null },
        verify = !insecure,
        portHopping = portHopping,
        tag = tag,
    )
}

/**
 * Splits a `hysteria2://` authority whose port may be a multi-port spec.
 *
 * Returns the host, a single port, and the spec when there was one. The port
 * is the spec's first value: shoes never dials it once `port_hopping` is set,
 * but the rest of the app treats every config as having one — the latency
 * probe opens a socket to it, and the server list shows it.
 */
private fun parseHysteria2Authority(authority: String): Triple<String, Int, String?> {
    val colonIdx = authority.lastIndexOf(':')
    require(colonIdx > 0 && colonIdx < authority.length - 1) { "Missing :port in authority" }
    val host = authority.substring(0, colonIdx).removeSurrounding("[", "]")
    val portPart = authority.substring(colonIdx + 1)

    portPart.toIntOrNull()?.let { return Triple(host, it, null) }

    // Known gap, not fixed here: `authority` is never trimmed of a trailing
    // path before this parses it, so `hysteria2://pw@host:443/?sni=x` folds
    // the "/" into portPart and fails below with a confusing "Port is
    // neither a number nor a port range: 443/". Pre-existing behaviour,
    // deliberately not fixed by this branch — fixing it wants a regression
    // test pinning the corrected parse, not this one.
    require(isValidPortSpec(portPart)) {
        "Port is neither a number nor a port range: $portPart"
    }
    return Triple(host, firstPortOf(portPart), portPart)
}

/** The lowest-indexed port a spec names — its first entry, or that entry's low bound. */
private fun firstPortOf(spec: String): Int = spec.substringBefore(',').substringBefore('-').toInt()

// ---------- mieru ----------

/**
 * Parses a mieru *simple* sharing link, `mierus://user:password@host?params`.
 *
 * The `s` is for simple. `mieru://` — the standard link — is base64-encoded
 * protobuf of the whole client config, which is a decoder KVN has no reason to
 * carry; it is refused with the command that produces the readable form.
 *
 * The grammar is unusual in two ways. The authority carries **no port**:
 * `port` and `protocol` are repeated query parameters, paired positionally, so
 * one link can advertise several endpoints. And `port` may be a range.
 *
 * shoes speaks mieru over TCP only, so a TCP pair is what gets picked. The
 * rest of what a link can carry — `multiplexing`, `handshake-mode`, `mtu`,
 * `traffic-pattern` — is dropped rather than rejected: each is a local
 * performance choice this client makes for itself, not a wire format both ends
 * must agree on. See [pickTcpEndpoint] for why that distinction matters here.
 */
fun parseMieruUrl(url: String): MieruConfig {
    require(!url.startsWith("mieru://")) {
        "This is a standard mieru link, which encodes the whole config as protobuf. " +
            "Run `mieru export config simple` for a mierus:// link instead."
    }
    require(url.startsWith("mierus://")) { "Not a mierus:// URL" }
    val rest = url.removePrefix("mierus://")

    val (beforeFragment, fragmentTag) =
        rest
            .split('#', limit = 2)
            .let { if (it.size == 2) it[0] to percentDecode(it[1]) else it[0] to null }

    val atIdx = beforeFragment.lastIndexOf('@')
    require(atIdx > 0) { "Missing user info (username:password@) in mierus:// URL" }
    val userInfo = beforeFragment.substring(0, atIdx)
    val colonIdx = userInfo.indexOf(':')
    require(colonIdx > 0 && colonIdx < userInfo.length - 1) {
        "Missing username:password in mierus:// URL"
    }

    val (host, query) =
        beforeFragment
            .substring(atIdx + 1)
            .split('?', limit = 2)
            .let { if (it.size == 2) it[0] to it[1] else it[0] to "" }
    require(host.isNotBlank()) { "Missing server address in mierus:// URL" }

    val params = parseRepeatedQueryParams(query)

    return MieruConfig(
        username = percentDecode(userInfo.substring(0, colonIdx)),
        password = percentDecode(userInfo.substring(colonIdx + 1)),
        host = host.removeSurrounding("[", "]"),
        port = pickTcpEndpoint(params),
        // `profile` is mieru's own name for the entry; it beats showing host:port.
        tag = fragmentTag ?: params["profile"]?.firstOrNull(),
    )
}

/**
 * The port of the first TCP endpoint a link advertises.
 *
 * `port` and `protocol` repeat and pair by position, so the Nth port is spoken
 * over the Nth protocol. shoes implements mieru's TCP transport only — its UDP
 * transport is refused rather than ignored — so a link advertising nothing but
 * UDP cannot work here, and saying so beats a tunnel that never connects.
 *
 * A port may be a range, which shoes also does not take; the range's first port
 * is used, since every port in it reaches the same server.
 */
private fun pickTcpEndpoint(params: Map<String, List<String>>): Int {
    val ports = params["port"].orEmpty()
    val protocols = params["protocol"].orEmpty()
    require(ports.isNotEmpty()) { "Missing port in mierus:// URL" }
    require(ports.size == protocols.size) {
        "mierus:// URL has ${ports.size} port(s) and ${protocols.size} protocol(s); " +
            "they pair by position and must match in number"
    }

    val tcpPort =
        ports
            .zip(protocols)
            .firstOrNull { (_, protocol) -> protocol.equals("TCP", ignoreCase = true) }
            ?.first
            ?: throw IllegalArgumentException(
                "This mieru server advertises no TCP port, and the shoes engine " +
                    "implements mieru over TCP only.",
            )

    val first = tcpPort.substringBefore('-')
    return first.toIntOrNull()?.takeIf { it in MIN_PORT..MAX_PORT }
        ?: throw IllegalArgumentException("Invalid mieru port: $tcpPort")
}

private const val MIN_PORT = 1
private const val MAX_PORT = 65535

/**
 * Query parameters keyed to every value that appeared, not just the last.
 *
 * [parseQueryParams] collapses repeats, which is right for every other link
 * KVN reads and wrong for mieru, where `port` and `protocol` repeat by design.
 */
internal fun parseRepeatedQueryParams(query: String): Map<String, List<String>> {
    if (query.isEmpty()) return emptyMap()
    val out = mutableMapOf<String, MutableList<String>>()
    query.split('&').forEach { kv ->
        val eq = kv.indexOf('=')
        if (eq > 0) {
            val values = out.getOrPut(kv.substring(0, eq)) { mutableListOf() }
            values.add(percentDecode(kv.substring(eq + 1)))
        }
    }
    return out
}

// ---------- SSTP ----------

private const val SSTP_SCHEME = "sstp://"

/**
 * Parses an SSTP link:
 * `sstp://user:password@host[:port]?sni=&pin=&camouflage=&pap=1&home=#name`.
 *
 * SSTP has no share link of its own — servers hand out a host, a username
 * and a password — so this is KVN's, written by the manual form and read
 * back from storage. The port defaults to 443. `pin` is a comma-separated
 * list of SHA-256 certificate fingerprints, with or without colons;
 * `camouflage` is a Keenetic camouflage secret; `pap=1` allows PAP after
 * MS-CHAPv2. See [SstpConfig] for what each means.
 */
fun parseSstpUrl(url: String): SstpConfig {
    require(url.startsWith(SSTP_SCHEME, ignoreCase = true)) { "Not an sstp:// URL" }
    val (beforeFragment, tag) =
        url
            .substring(SSTP_SCHEME.length)
            .split('#', limit = 2)
            .let { it[0] to it.getOrNull(1)?.let(::percentDecode)?.takeIf(String::isNotBlank) }
    val (beforeQuery, query) =
        beforeFragment.split('?', limit = 2).let { it[0] to it.getOrElse(1) { "" } }

    // The last '@': a password typed into a link by hand may carry one.
    val atIdx = beforeQuery.lastIndexOf('@')
    require(atIdx > 0) { "Missing username:password@ in sstp:// URL" }
    val userInfo = beforeQuery.substring(0, atIdx)
    val colonIdx = userInfo.indexOf(':')
    require(colonIdx > 0) { "Missing password in sstp:// URL" }

    val authority = beforeQuery.substring(atIdx + 1).removeSuffix("/")
    val (host, port) =
        if (authority.substringAfterLast(']').contains(':')) {
            parseAuthority(authority)
        } else {
            authority.removeSurrounding("[", "]") to SstpConfig.DEFAULT_PORT
        }
    require(host.isNotBlank()) { "Missing server address in sstp:// URL" }

    val params = parseQueryParams(query)
    // Blank tokens are dropped before normalising, not after: a token that
    // normalises to nothing (`SHA256 Fingerprint=` alone) was meant as a pin,
    // and is refused rather than silently lost.
    val pins =
        params["pin"]
            ?.split(',')
            ?.filter(String::isNotBlank)
            ?.map(SstpConfig::normalizePin)
            .orEmpty()
    return SstpConfig(
        username = decodeUriPart(userInfo.substring(0, colonIdx)),
        password = decodeUriPart(userInfo.substring(colonIdx + 1)),
        host = host,
        port = port,
        sni = params["sni"]?.takeIf(String::isNotBlank),
        certificatePins = pins,
        camouflageSecret = params["camouflage"]?.takeIf(String::isNotEmpty),
        allowPap = params["pap"] == "1" || params["pap"].equals("true", ignoreCase = true),
        homeNetwork = params.homeNetwork(),
        tag = tag,
    )
}

// ---------- OpenConnect ----------

private const val OPENCONNECT_SCHEME = "openconnect://"

/**
 * Parses an OpenConnect link:
 * `openconnect://user:password@host[:port][/path]?group=&sni=&pin=&camouflage=&home=#name`.
 *
 * KVN's own, like `sstp://`: servers hand out an address and an account, not
 * a link. The port defaults to 443 and the path to `/`; the path is
 * percent-decoded, and the writer encodes an `@` in it so the last `@` is
 * always the one before the host. `pin` and `camouflage` read as for SSTP.
 * See [OpenConnectConfig] for what each means.
 */
fun parseOpenConnectUrl(url: String): OpenConnectConfig {
    require(url.startsWith(OPENCONNECT_SCHEME, ignoreCase = true)) { "Not an openconnect:// URL" }
    val (beforeFragment, tag) =
        url
            .substring(OPENCONNECT_SCHEME.length)
            .split('#', limit = 2)
            .let { it[0] to it.getOrNull(1)?.let(::percentDecode)?.takeIf(String::isNotBlank) }
    val (beforeQuery, query) =
        beforeFragment.split('?', limit = 2).let { it[0] to it.getOrElse(1) { "" } }

    val atIdx = beforeQuery.substringBefore('/').lastIndexOf('@')
    require(atIdx > 0) { "Missing username:password@ in openconnect:// URL" }
    val userInfo = beforeQuery.substring(0, atIdx)
    val colonIdx = userInfo.indexOf(':')
    require(colonIdx > 0) { "Missing password in openconnect:// URL" }

    val hostAndPath = beforeQuery.substring(atIdx + 1)
    // A bracketed IPv6 literal holds no '/', so the first one starts the path.
    val slash = hostAndPath.indexOf('/')
    val authority = if (slash < 0) hostAndPath else hostAndPath.substring(0, slash)
    val path = if (slash < 0) OpenConnectConfig.DEFAULT_PATH else decodeUriPart(hostAndPath.substring(slash))
    val (host, port) =
        if (authority.substringAfterLast(']').contains(':')) {
            parseAuthority(authority)
        } else {
            authority.removeSurrounding("[", "]") to OpenConnectConfig.DEFAULT_PORT
        }
    require(host.isNotBlank()) { "Missing server address in openconnect:// URL" }

    val params = parseQueryParams(query)
    val pins =
        params["pin"]
            ?.split(',')
            ?.filter(String::isNotBlank)
            ?.map(SstpConfig::normalizePin)
            .orEmpty()
    return OpenConnectConfig(
        username = decodeUriPart(userInfo.substring(0, colonIdx)),
        password = decodeUriPart(userInfo.substring(colonIdx + 1)),
        host = host,
        port = port,
        group = params["group"]?.takeIf(String::isNotEmpty),
        path = path,
        sni = params["sni"]?.takeIf(String::isNotBlank),
        certificatePins = pins,
        camouflageSecret = params["camouflage"]?.takeIf(String::isNotEmpty),
        homeNetwork = params.homeNetwork(),
        tag = tag,
    )
}

/**
 * `home=` in KVN's own SSTP and OpenConnect links: the user's home subnet,
 * refused with [HomeNetwork]'s message when it breaks the rule. Blank is
 * absent, so a link written with the switch off and an empty value reads as
 * off.
 */
private fun Map<String, String>.homeNetwork(): HomeNetwork? =
    this["home"]?.takeIf(String::isNotBlank)?.let(HomeNetwork::parse)

// ---------- NaiveProxy ----------

/**
 * Parses NaiveProxy share links: `naive+https://username:password@host:port#tag`
 */
fun parseNaiveProxyUrl(url: String): NaiveProxyConfig {
    require(url.startsWith("naive+https://")) { "Not a naive+https:// URL" }
    val rest = url.removePrefix("naive+https://")

    val (beforeFragment, tag) =
        rest
            .split('#', limit = 2)
            .let { if (it.size == 2) it[0] to percentDecode(it[1]) else it[0] to null }

    val atIdx = beforeFragment.indexOf('@')
    require(atIdx > 0) { "Missing credentials in naive+https:// URL" }

    val userInfo = beforeFragment.substring(0, atIdx)
    val colonIdx = userInfo.indexOf(':')
    require(colonIdx > 0) { "Missing password in naive+https:// URL" }
    val username = percentDecode(userInfo.substring(0, colonIdx))
    val password = percentDecode(userInfo.substring(colonIdx + 1))

    val (host, port) = parseAuthority(beforeFragment.substring(atIdx + 1))

    return NaiveProxyConfig(
        username = username,
        password = password,
        host = host,
        port = port,
        sni = host,
        tag = tag,
    )
}

// ---------- Shared helpers ----------

/** Parses host:port from an authority string. Handles IPv6 brackets. */
internal fun parseAuthority(authority: String): Pair<String, Int> {
    val colonIdx = authority.lastIndexOf(':')
    require(colonIdx > 0 && colonIdx < authority.length - 1) { "Missing :port in authority" }
    val host = authority.substring(0, colonIdx).removeSurrounding("[", "]")
    val port =
        authority.substring(colonIdx + 1).toIntOrNull()
            ?: throw IllegalArgumentException("Port is not an integer")
    return host to port
}

/** Parses query string into a map. */
internal fun parseQueryParams(query: String): Map<String, String> {
    if (query.isEmpty()) return emptyMap()
    return query
        .split('&')
        .mapNotNull { kv ->
            val eq = kv.indexOf('=')
            if (eq <= 0) null else kv.substring(0, eq) to percentDecode(kv.substring(eq + 1))
        }.toMap()
}

/** Parses security/pbk/sid from query params — shared by VLESS, VMess, Trojan. */
internal fun parseSecurityParam(params: Map<String, String>): ServerConfig.Security =
    when (params["security"]?.lowercase()) {
        null, "", "none" -> ServerConfig.Security.None
        "tls" -> ServerConfig.Security.Tls
        "reality" -> {
            val pbk = params["pbk"] ?: throw IllegalArgumentException("REALITY requires pbk")
            val sid = params["sid"] ?: throw IllegalArgumentException("REALITY requires sid")
            ServerConfig.Security.Reality(publicKey = pbk, shortId = sid)
        }
        else -> throw IllegalArgumentException("Unsupported security: ${params["security"]}")
    }

/**
 * Percent-decodes a URI's userinfo or path, where a `+` is a `+`.
 * [percentDecode] follows the query-string rule and reads it as a space,
 * which turned a hand-written `a+b` login into `a b` (KVN's own writers
 * encode `+`, so only typed links ever carried one).
 */
internal fun decodeUriPart(s: String): String = percentDecode(s.replace("+", "%2B"))

/**
 * Percent-decoding for URL fragments and query values. A run of `%XX` is the
 * UTF-8 bytes of the text — `%D0%9C` is one Cyrillic letter, not two Latin-1
 * ones — and `+` is a space, as in a query string.
 */
internal fun percentDecode(s: String): String =
    buildString {
        val bytes = ArrayList<Byte>()
        var i = 0
        while (i < s.length) {
            val code =
                if (s[i] == '%' && i + 3 <= s.length) {
                    s.substring(i + 1, i + 3).takeIf { hex -> hex.all { it.isHexDigit() } }?.toInt(HEX)
                } else {
                    null
                }
            if (code != null) {
                bytes += code.toByte()
                i += 3
                continue
            }
            if (bytes.isNotEmpty()) {
                append(bytes.toByteArray().decodeToString())
                bytes.clear()
            }
            append(if (s[i] == '+') ' ' else s[i])
            i++
        }
        if (bytes.isNotEmpty()) append(bytes.toByteArray().decodeToString())
    }

private const val HEX = 16

private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/** Pads base64 string with '=' to make length a multiple of 4. */
private fun padBase64(s: String): String {
    val pad = (4 - s.length % 4) % 4
    return s + "=".repeat(pad)
}

/** The characters [percentEncode] escapes: everything that breaks link structure. */
private const val RESERVED_LINK_CHARS = "%:@#?&=+/ "

private const val HEX_RADIX = 16
private const val HEX_WIDTH = 2

/**
 * Minimal percent-encoding for the link writers — the inverse of [percentDecode].
 *
 * Public because the writer, `FormInput.toShareLink` in `sharedUI`, is in
 * another module. Escapes only the ASCII characters that would mis-split a
 * link (`:` and `@` in userinfo, `#` before the fragment, `?`/`&`/`=` in the
 * query, `%` itself, and `+`/space which that decoder maps to space).
 *
 * Deliberately not UTF-8: [percentDecode] turns each `%XX` into one char with
 * no byte grouping, so multi-byte encoding would not round-trip. Non-ASCII
 * passes through verbatim, which that decoder also leaves alone.
 */
fun percentEncode(s: String): String =
    buildString {
        for (c in s) {
            if (c in RESERVED_LINK_CHARS) {
                append('%')
                append(
                    c.code
                        .toString(HEX_RADIX)
                        .uppercase()
                        .padStart(HEX_WIDTH, '0'),
                )
            } else {
                append(c)
            }
        }
    }
