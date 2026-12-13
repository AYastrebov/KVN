package com.github.kvn.engine

/**
 * Generates a shoes YAML config for any [ServerConfig] variant and a TUN file
 * descriptor.
 *
 * Output: one TUN config entry as a YAML list item with private-IP deny rules
 * and a single allow rule whose client_chain routes through the proxy.
 *
 * No localhost listener is ever emitted — by design.
 */
object ShoesConfigGenerator {
    private val PRIVATE_CIDRS =
        listOf(
            "10.0.0.0/8",
            "172.16.0.0/12",
            "192.168.0.0/16",
            "127.0.0.0/8",
            "169.254.0.0/16",
            "::1/128",
            "fc00::/7",
        )

    /** All of IPv4 without the /0 that shoes reads as "any address of either family". */
    private val IPV4_HALVES = listOf("0.0.0.0/1", "128.0.0.0/1")

    /** All of IPv6, likewise as halves — the daemon's own route shape, in the other family. */
    private val IPV6_HALVES = listOf("::/1", "8000::/1")

    /**
     * Blocked in addition to [PRIVATE_CIDRS] when IPv6 is carried: once the
     * platform routes v6 into the tunnel, link-local and multicast arrive too,
     * and neither has any business reaching a proxy.
     */
    private val IPV6_LOCAL_CIDRS = listOf("fe80::/10", "ff00::/8")

    /**
     * The MTUs shoes takes for a WireGuard tunnel; it refuses the whole config
     * for any other. A `.conf` made for another client may hold one, so it is
     * brought into range here rather than refused.
     */
    private val WIREGUARD_MTU = MIN_WIREGUARD_MTU..MAX_WIREGUARD_MTU

    /** Generate shoes YAML for a VLESS config. */
    fun generate(
        config: VlessConfig,
        tunFd: Int,
        dns: DnsProvider = DnsProvider.System,
    ): String = generate(config as ServerConfig, tunFd, DnsChoice.Preset(dns))

    /**
     * Generate shoes YAML for any supported protocol.
     *
     * [carryIpv6] chooses between two rule shapes. `true`: IPv6 destinations
     * are proxied like IPv4 — for a platform that routes v6 into the tunnel
     * and has somewhere to send it (Android; desktop when the daemon reports
     * the `ipv6` capability). `false`: v6 is captured and dropped — desktop
     * against a daemon whose routes reject v6, where proxying it would send
     * packets the daemon's own routes never deliver.
     *
     * The platform's offer is only half of it: a WireGuard or AmneziaWG peer
     * with no IPv6 side ([ServerConfig.supportsIpv6]) cannot deliver a v6
     * packet however it arrives, so for such a config the dropping shape is
     * written even when [carryIpv6] is asked for — a blackhole that the
     * session reports as healthy is the one outcome both shapes exist to
     * avoid, and Happy Eyeballs falls back to v4 from a drop.
     */
    fun generate(
        config: ServerConfig,
        tunFd: Int,
        dns: DnsChoice = DnsChoice.Default,
        carryIpv6: Boolean = false,
    ): String = generateWithShape(config, tunFd, dns, carryIpv6 = carryIpv6 && config.supportsIpv6())

    private fun generateWithShape(
        config: ServerConfig,
        tunFd: Int,
        dns: DnsChoice,
        carryIpv6: Boolean,
    ): String =
        buildString {
            appendLine("- device_fd: $tunFd")
            appendLine("  address: \"10.0.0.2\"")
            appendLine("  netmask: \"255.255.255.0\"")
            appendLine("  mtu: 9000")
            appendLine("  tcp_enabled: true")
            appendLine("  udp_enabled: true")
            val serverDns = config.usesServerDns(dns)
            if (serverDns) {
                appendServerDnsConfig(config)
            } else if (dns !is DnsChoice.Preset || dns.provider != DnsProvider.System) {
                appendDnsConfig(dns)
            }
            appendLine("  rules:")

            // The home networks set on an SSTP or OpenConnect server are carved
            // out of this list and so falls through to the allow rule below:
            // one rule order, one client_chain, no new mask shape. Nothing
            // else is ever removed from it (HomeNetwork, AGENTS.md).
            val blocked = if (carryIpv6) PRIVATE_CIDRS + IPV6_LOCAL_CIDRS else PRIVATE_CIDRS
            appendMaskRule(config.homeNetworks.carveOut(blocked), action = "block")

            // All of IPv4, as two halves, never as `0.0.0.0/0`. In shoes a
            // zero-length prefix is special: `AddressMask::from` makes both
            // `0.0.0.0/0` and `::/0` match every address of either family
            // (masks are IPv4-mapped 128-bit values, and a /0 keeps no bits).
            // So `0.0.0.0/0` here would also allow IPv6, and a `::/0` block
            // placed before it would block IPv4 — which is what this generator
            // did from 2026-10-06 until the first live desktop run found every
            // connection reset by the engine with nothing reaching the proxy.
            // `0.0.0.0/1` and `128.0.0.0/1` are /97 masks over the mapped range
            // and cannot match a native v6 address. Same trick as the desktop
            // daemon's `::/1` + `8000::/1` routes, in the other family — and
            // when IPv6 is carried, those two halves join the allow rule, so
            // neither shape ever contains a /0.
            appendMaskRule(if (carryIpv6) IPV4_HALVES + IPV6_HALVES else IPV4_HALVES, action = "allow")
            appendLine("      client_chain:")
            appendHop(config, indent = "        ", serverDns)

            // Dropping v6: everything else — which, after the two v4 halves,
            // is every IPv6 destination — is blocked. Rules are tried in order
            // and the first match wins, so this catch-all must come last: it
            // matches v4 too (see above), and ahead of the allow rule it would
            // block the tunnel. Stating the drop rather than leaving v6 to
            // shoes' default for an unmatched packet is what makes the
            // behaviour the same on every shoes release; Happy Eyeballs then
            // falls back to v4 through the proxy. Carrying v6, there is
            // nothing left to catch and no /0 is written at all.
            // See docs/known-issues-ipv6-leak.md.
            if (!carryIpv6) {
                appendLine("    - masks: \"::/0\"")
                appendLine("      action: block")
            }
        }

    /** One `rules:` entry with a list of masks; the allow rule's `client_chain:` follows it. */
    private fun StringBuilder.appendMaskRule(
        masks: List<String>,
        action: String,
    ) {
        appendLine("    - masks:")
        masks.forEach { appendLine("        - ${yamlString(it)}") }
        appendLine("      action: $action")
    }

    /** One server to go through: where it is and how to speak to it. */
    private fun StringBuilder.appendHop(
        config: ServerConfig,
        indent: String,
        serverDns: Boolean = false,
    ) {
        appendLine("${indent}address: ${yamlString("${config.host}:${config.port}")}")
        appendLine("${indent}protocol:")
        appendClientChain(config, "$indent  ", serverDns)
        // QUIC-native protocols own their transport, so their TLS options sit
        // beside `protocol:` rather than in a wrapping layer, and shoes rejects
        // `transport:` / `tcp_settings:` for them. This is the only place
        // anything is emitted at chain level after the protocol block.
        appendQuicSettings(config, indent)
    }

    /** What carries a WireGuard tunnel's packets. shoes never sends them past it when it fails. */
    private fun StringBuilder.appendOuterServer(
        outer: OuterServer?,
        indent: String,
    ) {
        if (outer == null) return
        appendLine("${indent}peer_client_chain:")
        appendHop(outer.config, "$indent  ")
    }

    private fun StringBuilder.appendQuicSettings(
        config: ServerConfig,
        indent: String,
    ) {
        when {
            config is Hysteria2Config -> appendQuicTls(config.sniOrHost(config.sni), config.verify, indent)
            // XHTTP over HTTP/3. Hysteria2 is QUIC by its type; XHTTP has to say so.
            config is VlessConfig && config.usesHttp3 -> {
                appendLine("${indent}transport: quic")
                appendQuicTls(config.sniOrHost(config.sni), verify = true, indent)
            }
        }
    }

    private fun StringBuilder.appendQuicTls(
        sni: String,
        verify: Boolean,
        indent: String,
    ) {
        appendLine("${indent}quic_settings:")
        appendLine("$indent  sni_hostname: ${yamlString(sni)}")
        appendLine("$indent  verify: $verify")
    }

    private fun StringBuilder.appendClientChain(
        config: ServerConfig,
        indent: String,
        serverDns: Boolean,
    ) {
        when (config) {
            is VlessConfig -> appendVlessChain(config, indent)
            is ShadowsocksConfig -> appendShadowsocksChain(config, indent)
            is NaiveProxyConfig -> appendNaiveProxyChain(config, indent)
            is WireGuardConfig -> appendWireGuardChain(config, indent)
            is AmneziaWgConfig -> appendAmneziaWgChain(config, indent)
            is Hysteria2Config -> appendHysteria2Chain(config, indent)
            is SstpConfig -> appendSstpChain(config, indent, serverDns)
            is OpenConnectConfig -> appendOpenConnectChain(config, indent, serverDns)
        }
    }

    // --- Shadowsocks ---

    private fun StringBuilder.appendShadowsocksChain(
        config: ShadowsocksConfig,
        indent: String,
    ) {
        // Shadowsocks has its own encryption — no outer TLS/REALITY needed
        appendLine("${indent}type: shadowsocks")
        appendLine("${indent}cipher: ${yamlString(config.method)}")
        appendLine("${indent}password: ${yamlString(config.password)}")
    }

    // --- Hysteria2 ---

    private fun StringBuilder.appendHysteria2Chain(
        config: Hysteria2Config,
        indent: String,
    ) {
        appendLine("${indent}type: hysteria2")
        appendLine("${indent}password: ${yamlString(config.password)}")
        if (!config.udpEnabled) appendLine("${indent}udp_enabled: false")
        config.obfsPassword?.let {
            appendLine("${indent}obfs:")
            appendLine("$indent  type: salamander")
            appendLine("$indent  password: ${yamlString(it)}")
        }
        // No interval: the multi-port authority carries no place for one, and
        // shoes' own default (30 s, floor 5 s) is upstream's. Writing a number
        // we invented would be a wire-behaviour decision made by accident.
        config.portHopping?.let {
            appendLine("${indent}hopping:")
            appendLine("$indent  ports: ${yamlString(it)}")
        }
    }

    // --- SSTP ---

    /**
     * SSTP owns its transport, like Hysteria2, so its TLS options sit in the
     * protocol's own `tls:` block and there is no wrapping layer; shoes
     * refuses `transport:` for it. `mtu` is left to shoes' default, 1280: it
     * does no path MTU discovery, and a larger value stalls connections
     * behind a server whose own uplink is a tunnel.
     */
    private fun StringBuilder.appendSstpChain(
        config: SstpConfig,
        indent: String,
        serverDns: Boolean,
    ) {
        appendLine("${indent}type: sstp")
        appendLine("${indent}username: ${yamlString(config.username)}")
        appendLine("${indent}password: ${yamlString(config.password)}")
        // A list in shoes, never a scalar; MS-CHAPv2 alone is its default.
        if (config.allowPap) appendLine("${indent}auth: [\"mschapv2\", \"pap\"]")
        config.camouflageSecret?.let { appendLine("${indent}camouflage_secret: ${yamlString(it)}") }
        if (serverDns) appendLine("${indent}session_dns_alias: ${yamlString(SERVER_DNS_ALIAS)}")
        appendOwnTlsBlock(config.sni, config.certificatePins, indent)
    }

    // --- OpenConnect ---

    /**
     * Shaped like SSTP, whose `tls:` block and camouflage it shares in
     * shoes. `group` and `path` are written only when set to something but
     * shoes' default; `mtu` is left at 1280 for the reason given on
     * [appendSstpChain].
     */
    private fun StringBuilder.appendOpenConnectChain(
        config: OpenConnectConfig,
        indent: String,
        serverDns: Boolean,
    ) {
        appendLine("${indent}type: openconnect")
        appendLine("${indent}username: ${yamlString(config.username)}")
        appendLine("${indent}password: ${yamlString(config.password)}")
        config.group?.let { appendLine("${indent}group: ${yamlString(it)}") }
        if (config.path != OpenConnectConfig.DEFAULT_PATH) appendLine("${indent}path: ${yamlString(config.path)}")
        config.camouflageSecret?.let { appendLine("${indent}camouflage_secret: ${yamlString(it)}") }
        if (serverDns) appendLine("${indent}session_dns_alias: ${yamlString(SERVER_DNS_ALIAS)}")
        appendOwnTlsBlock(config.sni, config.certificatePins, indent)
    }

    /**
     * The `tls:` block of a protocol that owns its TLS (SSTP, OpenConnect),
     * left out entirely when it would hold only defaults.
     */
    private fun StringBuilder.appendOwnTlsBlock(
        sni: String?,
        certificatePins: List<String>,
        indent: String,
    ) {
        val name = sni?.takeIf { it.isNotBlank() }
        if (name == null && certificatePins.isEmpty()) return
        appendLine("${indent}tls:")
        name?.let { appendLine("$indent  sni_hostname: ${yamlString(it)}") }
        if (certificatePins.isNotEmpty()) {
            // A pin replaces the chain check: with verify on, shoes checks the
            // pin on top of the chain, which a self-signed certificate fails.
            appendLine("$indent  verify: false")
            appendLine("$indent  server_fingerprints:")
            certificatePins.forEach { appendLine("$indent    - ${yamlString(it)}") }
        }
    }

    // --- NaiveProxy ---

    private fun StringBuilder.appendNaiveProxyChain(
        config: NaiveProxyConfig,
        indent: String,
    ) {
        // NaiveProxy requires TLS with ALPN h2 (HTTP/2 CONNECT)
        appendLine("${indent}type: tls")
        appendLine("${indent}sni_hostname: ${yamlString(config.sniOrHost(config.sni))}")
        appendLine("${indent}verify: true")
        appendLine("${indent}alpn_protocols: [\"h2\"]")
        appendLine("${indent}protocol:")
        appendLine("$indent  type: naiveproxy")
        appendLine("$indent  username: ${yamlString(config.username)}")
        appendLine("$indent  password: ${yamlString(config.password)}")
    }

    // --- WireGuard ---

    private fun StringBuilder.appendWireGuardChain(
        config: WireGuardConfig,
        indent: String,
    ) {
        appendLine("${indent}type: wireguard")
        appendLine("${indent}private_key: ${yamlString(config.privateKey)}")
        appendLine("${indent}public_key: ${yamlString(config.peerPublicKey)}")
        config.presharedKey?.let { appendLine("${indent}pre_shared_key: ${yamlString(it)}") }
        appendList(indent, "addresses", config.localAddresses.onePerFamily())
        appendList(indent, "allowed_ips", config.allowedIps)
        config.persistentKeepalive?.let { appendLine("${indent}persistent_keepalive: $it") }
        appendLine("${indent}mtu: ${config.mtu.coerceIn(WIREGUARD_MTU)}")
        config.phobos?.let { appendPhobos(it, indent) }
        appendOuterServer(config.outer, indent)
    }

    /**
     * shoes' `phobos:` block (`PhobosSettings`): the reference's
     * client keys with `-` written `_`. An unset value is written by
     * omission, so shoes applies the reference default.
     */
    private fun StringBuilder.appendPhobos(
        phobos: PhobosObfuscation,
        indent: String,
    ) {
        appendLine("${indent}phobos:")
        appendLine("$indent  key: ${yamlString(phobos.key)}")
        appendLine("$indent  masking: ${phobos.masking.name.lowercase()}")
        listOf(
            "max_dummy" to phobos.maxDummy,
            "obfuscate_bytes" to phobos.obfuscateBytes,
            "media_pt" to phobos.mediaPt,
            "media_ssrc" to phobos.mediaSsrc,
            "media_clock" to phobos.mediaClock,
        ).forEach { (key, value) -> if (value != null) appendLine("$indent  $key: $value") }
    }

    // --- AmneziaWG ---

    /**
     * AmneziaWG is WireGuard with an `amnezia:` block, not a type of its own.
     *
     * shoes takes a keepalive as one number, so a 3.0 range is written as its
     * lower bound: the tunnel still holds a NAT mapping open that the server
     * asked for, on the safe side of it, and loses only the randomness.
     */
    private fun StringBuilder.appendAmneziaWgChain(
        config: AmneziaWgConfig,
        indent: String,
    ) {
        appendLine("${indent}type: wireguard")
        appendLine("${indent}private_key: ${yamlString(config.privateKey)}")
        appendLine("${indent}public_key: ${yamlString(config.peerPublicKey)}")
        config.presharedKey?.let { appendLine("${indent}pre_shared_key: ${yamlString(it)}") }
        appendList(indent, "addresses", config.localAddresses.onePerFamily())
        appendList(indent, "allowed_ips", config.allowedIps)
        val keepaliveFloor =
            config.persistentKeepaliveInterval
                ?.substringBefore('-')
                ?.trim()
                ?.toIntOrNull()
        (keepaliveFloor ?: config.persistentKeepalive)?.let { appendLine("${indent}persistent_keepalive: $it") }
        appendLine("${indent}mtu: ${config.mtu.coerceIn(WIREGUARD_MTU)}")
        appendLine("${indent}amnezia:")
        appendLine("$indent  jc: ${config.jc}")
        appendLine("$indent  jmin: ${config.jmin}")
        appendLine("$indent  jmax: ${config.jmax}")
        appendLine("$indent  s1: ${config.s1}")
        appendLine("$indent  s2: ${config.s2}")
        appendLine("$indent  s3: ${config.s3}")
        appendLine("$indent  s4: ${config.s4}")
        config.h1.ifSet { appendLine("$indent  h1: ${yamlString(it)}") }
        config.h2.ifSet { appendLine("$indent  h2: ${yamlString(it)}") }
        config.h3.ifSet { appendLine("$indent  h3: ${yamlString(it)}") }
        config.h4.ifSet { appendLine("$indent  h4: ${yamlString(it)}") }
        appendAmneziaWg3(config, "$indent  ")
        appendOuterServer(config.outer, indent)
    }

    /** [sni], or the address when there is none: a blank one is none. */
    private fun ServerConfig.sniOrHost(sni: String?): String = sni?.takeIf { it.isNotBlank() } ?: host

    /** The first IPv4 and the first IPv6 address: shoes refuses a second one of either family. */
    private fun List<String>.onePerFamily(): List<String> = distinctBy { ':' in it }

    /**
     * Emits the AmneziaWG 3.0 and 3.1 fields, each only when set — shoes treats
     * an absent field as "keep the standard WireGuard behaviour", so emitting a
     * placeholder would change the wire format rather than leave it alone.
     *
     * The 3.1 booleans follow the same rule: shoes defaults both to off, and a
     * tunnel that sets neither is byte-identical to one from before 3.1
     * existed, so `false` is written by saying nothing.
     */
    private fun StringBuilder.appendAmneziaWg3(
        config: AmneziaWgConfig,
        indent: String,
    ) {
        listOf(
            "i1" to config.i1,
            "i2" to config.i2,
            "i3" to config.i3,
            "i4" to config.i4,
            "i5" to config.i5,
            "header_protection_key" to config.headerProtectionKey,
            "content_padding_addition" to config.contentPaddingAddition,
            "rekey_after_time" to config.rekeyAfterTime,
            "rekey_timeout" to config.rekeyTimeout,
            "reject_after_time" to config.rejectAfterTime,
            "keepalive_timeout" to config.keepaliveTimeout,
            "max_handshake_attempts" to config.maxHandshakeAttempts,
        ).forEach { (key, value) ->
            value.ifSet { appendLine("$indent$key: ${yamlString(it)}") }
        }
        if (config.randomTrailers) appendLine("${indent}random_trailers: true")
        if (config.disableCookies) appendLine("${indent}disable_cookies: true")
    }

    /**
     * Emits a shoes `Vec<String>` field: a block sequence, for a single value
     * too, which shoes refuses as a scalar.
     *
     * [indent] and [key] stay separate on purpose — the sequence items are
     * indented under the key, and folding the two into one string is how they
     * once ended up prefixed with the key name, which is YAML that does not
     * parse.
     */
    private fun StringBuilder.appendList(
        indent: String,
        key: String,
        addresses: List<String>,
    ) {
        appendLine("$indent$key:")
        addresses.forEach { appendLine("$indent  - ${yamlString(it)}") }
    }

    // --- DNS ---

    /**
     * The server's own DNS ([usesServerDns]): every port-53 query, to any
     * address, is answered by shoes (`dns_hijack`), which asks the DNS server
     * the session was given, at [SERVER_DNS_ALIAS] through the same hop as
     * the allow rule. The same hop is the same session: shoes keeps one per
     * first-hop configuration, and the server may allow only one login.
     *
     * `tcp://`, since shoes refuses a chained UDP DNS server. No second
     * server: shoes pools DNS servers that share a chain and asks whichever
     * answers fastest, which would route some lookups around the router.
     * Queries never reach the rules, so the private-range block is unchanged.
     */
    private fun StringBuilder.appendServerDnsConfig(config: ServerConfig) {
        appendLine("  dns_hijack: true")
        appendLine("  dns:")
        appendLine("    servers:")
        appendLine("      - url: ${yamlString("tcp://$SERVER_DNS_ALIAS:53")}")
        appendLine("        client_chain:")
        appendHop(config, indent = "          ", serverDns = true)
        appendLine("        ip_strategy: ipv4_then_ipv6")
        appendLine("        timeout_secs: 5")
    }

    private fun StringBuilder.appendDnsConfig(dns: DnsChoice) {
        val url =
            when (dns) {
                is DnsChoice.Preset -> dns.provider.dohUrl
                is DnsChoice.Custom -> dns.shoesDnsUrl()
            }
        appendLine("  dns:")
        appendLine("    servers:")
        appendLine("      - url: ${yamlString(url)}")
        // server_name: TLS SNI when the certificate is not issued to the IP.
        // Documented DnsServerSpec field; presets never need it (their certs
        // cover their IPs).
        if (dns is DnsChoice.Custom) {
            dns.tlsName?.let { appendLine("        server_name: ${yamlString(it)}") }
        }
        appendLine("        ip_strategy: ipv4_then_ipv6")
        appendLine("        timeout_secs: 5")
    }
}

/**
 * Runs [emit] only for a value that is set to something.
 *
 * A blank is not a value shoes will take: an SNI and every optional
 * AmneziaWG field are parsed rather than passed through, and the empty
 * string fails that parse and takes the whole config down with it.
 * [parseWireGuardConfig] already drops blanks; a `vless://` link's `sni=`
 * is kept as one.
 */
internal inline fun String?.ifSet(emit: (String) -> Unit) {
    if (!isNullOrBlank()) emit(this)
}

/**
 * [value] as a YAML double-quoted scalar, escaped.
 *
 * Every value in the engine config comes from a share link or a pasted
 * config — a password, a user name, a host, an AmneziaWG signature — and was
 * once written between quotes as is. A `"` closed the scalar and a line break
 * started a new entry, so a value could write config of its own: a
 * percent-encoded `%22%0A` in a `naive+https://` or `sstp://` password, an
 * escaped `\n` in a JSON export, enough to add a top-level entry such as an
 * inbound listener, which KVN must never emit. Escaped here, at the one place
 * values meet YAML, rather than validated at each of the parsers that feed it.
 *
 * The escapes are YAML's own and JSON-compatible: backslash, quote, the C0
 * controls and DEL, and the three code points YAML 1.1 reads as line breaks
 * (U+0085, U+2028, U+2029).
 */
internal fun yamlString(value: String): String =
    buildString(value.length + 2) {
        append('"')
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else ->
                    if (c < ' ' || c in ESCAPED_CODE_POINTS) {
                        append("\\u").append(c.code.toString(HEX_RADIX).padStart(UNICODE_ESCAPE_WIDTH, '0'))
                    } else {
                        append(c)
                    }
            }
        }
        append('"')
    }

/** DEL, and the three code points YAML 1.1 reads as line breaks; the C0 controls are a range check. */
private val ESCAPED_CODE_POINTS = setOf('\u007f', '\u0085', '\u2028', '\u2029')

private const val MIN_WIREGUARD_MTU = 1280
private const val MAX_WIREGUARD_MTU = 1420

private const val HEX_RADIX = 16
private const val UNICODE_ESCAPE_WIDTH = 4

/**
 * The home networks a server carries: SSTP and OpenConnect hold those the
 * user set; no other protocol can. Exhaustive on purpose, so a protocol
 * added to [ServerConfig] must say which side it is on.
 */
val ServerConfig.homeNetworks: List<HomeNetwork>
    get() =
        when (this) {
            is SstpConfig -> homeNetworks
            is OpenConnectConfig -> homeNetworks
            is VlessConfig, is Hysteria2Config, is ShadowsocksConfig, is NaiveProxyConfig,
            is WireGuardConfig, is AmneziaWgConfig,
            -> emptyList()
        }
