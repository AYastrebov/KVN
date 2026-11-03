package com.github.kvn.engine

/**
 * Common interface for all proxy protocol configs.
 *
 * Each protocol has its own data class implementing this interface.
 * The sealed interface ensures exhaustive when-matching.
 */
sealed interface ServerConfig {
    val host: String
    val port: Int
    val tag: String?
    val security: Security

    sealed class Security {
        data object None : Security()

        data object Tls : Security()

        data class Reality(
            val publicKey: String,
            val shortId: String,
        ) : Security()
    }
}

/**
 * Whether this protocol reaches its server over UDP rather than TCP.
 *
 * Exists because a TCP-connect probe against a UDP endpoint is not a slow
 * measurement, it is a meaningless one: nothing listens on TCP at that port, so
 * the connect always times out and the server is reported unreachable while it
 * is happily carrying traffic. Callers that speak TCP must skip these.
 *
 * Exhaustive on purpose — a protocol added to [ServerConfig] has to declare
 * which side it falls on rather than defaulting to "probe it and hope".
 */
val ServerConfig.isUdpTransport: Boolean
    get() =
        when (this) {
            is WireGuardConfig, is AmneziaWgConfig -> true
            // QUIC. shoes rejects transport:/tcp_settings: for it entirely.
            is Hysteria2Config -> true
            is VlessConfig, is ShadowsocksConfig, is NaiveProxyConfig, is MieruConfig -> false
            // L3 tunnels, but over TCP and TLS.
            is SstpConfig, is OpenConnectConfig -> false
        }

/**
 * Whether this config is known to serve an IPv6 destination when the
 * platform routes IPv6 into the tunnel. Only a WireGuard or AmneziaWG peer
 * with an IPv6 side says so: a v6 address on this side and a v6 entry in
 * `AllowedIPs`. Without either it would blackhole every v6 destination
 * while the session reports healthy.
 *
 * Proxies (VLESS, Hysteria2, Shadowsocks, NaiveProxy, mieru) carry the
 * destination in the protocol and the server dials it, so they *can* reach
 * IPv6, but only if the server has IPv6 egress, and nothing in the link
 * says whether it does. Assuming it did broke every dual-stack site through
 * an IPv4-only server (2026-11-03): apps preferred the tunnel's v6, the
 * server could not reach the destination and closed the stream, and since
 * shoes had already accepted the app's connection, the browser saw an open
 * connection close rather than a failed connect and never fell back to v4.
 * VLESS and its kin have no "destination reached" reply, so the engine
 * cannot turn that into a refused connect. Dropped instead, v6 is still
 * captured (no leak), the tunnel offers apps no v6 address, and a v6
 * connection that comes anyway is reset at once, which Happy Eyeballs does
 * fall back from. The cost is v6-only destinations through a server that
 * does have v6; a per-server opt-in is in ROADMAP.md.
 *
 * SSTP is IPv4 only in shoes, and OpenConnect is IPv4 only in KVN until it
 * can learn whether the server assigns a v6 address ([OpenConnectConfig]).
 * The generator drops v6 wherever this is false, whatever the platform
 * offers, and the controller refuses a v6 resolver for such a tunnel.
 */
fun ServerConfig.supportsIpv6(): Boolean =
    when (this) {
        is WireGuardConfig -> hasIpv6Side(localAddresses, allowedIps)
        is AmneziaWgConfig -> hasIpv6Side(localAddresses, allowedIps)
        // shoes refuses the server's IPv6CP: the tunnel has no v6 address.
        is SstpConfig -> false
        is OpenConnectConfig -> false
        // Whether the server has v6 egress is not in the link; see above.
        is VlessConfig, is Hysteria2Config, is ShadowsocksConfig, is NaiveProxyConfig, is MieruConfig -> false
    }

private fun hasIpv6Side(
    localAddresses: List<String>,
    allowedIps: List<String>,
): Boolean = localAddresses.any { ':' in it } && allowedIps.any { ':' in it }

/**
 * WireGuard tunnel profile.
 *
 * Standard WireGuard, optionally behind a [Phobos][PhobosObfuscation]
 * server's obfuscation. Uses X25519 key exchange. All keys are
 * base64-encoded 32-byte values.
 *
 * With [phobos] set, [host] and [port] are the obfuscator's preset port,
 * not WireGuard's: a Phobos server never publishes its WireGuard port.
 */
data class WireGuardConfig(
    val privateKey: String,
    val peerPublicKey: String,
    val presharedKey: String? = null,
    val localAddresses: List<String>, // e.g. ["10.0.0.2/32"]
    val allowedIps: List<String> = listOf("0.0.0.0/0", "::/0"),
    val persistentKeepalive: Int? = 25,
    val mtu: Int = 1280,
    val phobos: PhobosObfuscation? = null,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.None,
    override val tag: String? = null,
) : ServerConfig

/**
 * The obfuscation a [Phobos](https://github.com/Ground-Zerro/Phobos) server
 * puts in front of its plain WireGuard: every datagram XORed with a stream
 * derived from [key], given a random tail, and framed per [masking].
 *
 * One server preset's client keys (`[instance]` in a Phobos `.conf`), each
 * null when the preset leaves it to the reference default. [key], [masking]
 * and [obfuscateBytes] must match the preset; a mismatch is never reported,
 * the server just drops everything. shoes' `phobos:` block on the
 * `wireguard` outbound, since 0.9.4. Not on AmneziaWG: the server forwards
 * to kernel WireGuard and its decoder needs WireGuard's message types.
 */
data class PhobosObfuscation(
    val key: String,
    val masking: Masking = Masking.AUTO,
    val maxDummy: Int? = null,
    val obfuscateBytes: Long? = null,
    val mediaPt: Int? = null,
    val mediaSsrc: Long? = null,
    val mediaClock: Int? = null,
) {
    init {
        require(key.isNotBlank()) { "Phobos key is empty" }
        require(isValidKey(key)) { "Phobos key must be at most $MAX_KEY_BYTES bytes, without #" }
        requireIn("max-dummy", maxDummy, MAX_DUMMY)
        requireIn("obfuscate-bytes", obfuscateBytes, OBFUSCATE_BYTES)
        requireIn("media-pt", mediaPt, MEDIA_PT)
        requireIn("media-ssrc", mediaSsrc, U32)
        requireIn("media-clock", mediaClock, MEDIA_CLOCK)
    }

    /**
     * The reference's masking modes for a UDP client, with the frame each
     * adds to a datagram. `TLS` exists only for Phobos' SOCKS5 clients and
     * frames nothing over UDP, so it is read as [NONE].
     */
    enum class Masking(
        val frameBytes: Int,
    ) {
        AUTO(0),
        NONE(0),
        STUN(STUN_FRAME),
        MEDIA(RTP_FRAME),
        ;

        companion object {
            /** `STUN`, `media`, … in any case, as Phobos writes them; null when unknown. */
            fun parse(value: String): Masking? =
                when (val upper = value.trim().uppercase()) {
                    "TLS" -> NONE
                    else -> entries.firstOrNull { it.name == upper }
                }
        }
    }

    /** Hides [key] from logs and crash reports, which print data classes whole. */
    override fun toString(): String = "PhobosObfuscation(masking=$masking)"

    companion object {
        private const val STUN_FRAME = 24
        private const val RTP_FRAME = 12

        /** The reference's limit (`config.c`: "1-255 characters"), in UTF-8 bytes as awgtun counts. */
        const val MAX_KEY_BYTES = 255

        // The ranges awgtun's `PhobosConfig::set` enforces, mirroring the
        // reference's `config.c`. `obfuscate-bytes` is parsed as a C `int`
        // there, so its ceiling is `i32::MAX`, not the `u32` it is stored in.
        val MAX_DUMMY = 0L..1024L
        val OBFUSCATE_BYTES = 0L..Int.MAX_VALUE.toLong()
        val U32 = 0L..0xFFFF_FFFFL
        val MEDIA_PT = 0L..127L
        val MEDIA_CLOCK = 0L..1000L

        /**
         * Non-blank and within [MAX_KEY_BYTES] once trimmed, as shoes reads
         * it, and free of `#`: the reference cuts a config line at its first
         * `#`, so no server key holds one, and KVN's own `.conf` would read
         * such a key back cut short.
         */
        fun isValidKey(key: String): Boolean = key.trim().encodeToByteArray().size in 1..MAX_KEY_BYTES && '#' !in key

        private fun requireIn(
            name: String,
            value: Number?,
            range: LongRange,
        ) {
            if (value == null) return
            require(value.toLong() in range) { "Phobos $name must be ${range.first}-${range.last} (got $value)" }
        }
    }
}

/**
 * AmneziaWG 2.0 tunnel profile.
 *
 * Extends WireGuard with obfuscation: junk packets, padding, header
 * remapping. The `awg` params must match the server configuration.
 */
data class AmneziaWgConfig(
    val privateKey: String,
    val peerPublicKey: String,
    val presharedKey: String? = null,
    val localAddresses: List<String>,
    val allowedIps: List<String> = listOf("0.0.0.0/0", "::/0"),
    val persistentKeepalive: Int? = 25,
    val mtu: Int = 1280,
    // AmneziaWG 2.0 obfuscation parameters
    val jc: Int = 0, // junk packet count
    val jmin: Int = 0, // min junk size
    val jmax: Int = 0, // max junk size
    val s1: Int = 0, // padding for msg type 1
    val s2: Int = 0, // padding for msg type 2
    val s3: Int = 0, // padding for msg type 3
    val s4: Int = 0, // padding for msg type 4
    // Message-type headers replacing WireGuard's 1/2/3/4. Omit all four for the
    // standard values — an AmneziaWG 3.0 config may shape the wire format
    // through the other parameters alone.
    val h1: String? = null, // e.g. "1000000-1000999"
    val h2: String? = null,
    val h3: String? = null,
    val h4: String? = null,
    // AmneziaWG 3.0. Every field below takes either a single number ("7") or an
    // inclusive range ("5-15"), which is why they are strings rather than ints.
    // `.conf` spellings come from amneziawg-tools/src/config.c.
    val i1: String? = null, // I1 — signature packet 1
    val i2: String? = null, // I2
    val i3: String? = null, // I3
    val i4: String? = null, // I4
    val i5: String? = null, // I5
    val headerProtectionKey: String? = null, // HeaderProtectionKey
    val contentPaddingAddition: String? = null, // ContentPaddingAddition
    val rekeyAfterTime: String? = null, // RekeyAfterTime
    val rekeyTimeout: String? = null, // RekeyTimeout
    val rejectAfterTime: String? = null, // RejectAfterTime
    val keepaliveTimeout: String? = null, // KeepaliveTimeout
    val maxHandshakeAttempts: String? = null, // MaxHandshakeAttempts
    // PersistentKeepalive in [Peer], when written as a range rather than a
    // scalar — the randomized replacement for [persistentKeepalive].
    val persistentKeepaliveInterval: String? = null,
    // AmneziaWG 3.1. Two booleans, independent of the 3.0 set above: a 2.0
    // tunnel may turn either on without adopting anything from 3.0.
    //
    // [randomTrailers] appends a random number of bytes to each datagram, so a
    // message with a fixed size stops having one. It must match the server —
    // a receiver only tolerates bytes past the end of a handshake message when
    // it is on. Unlike every other wire-shaping mismatch this one is not fatal:
    // shoes flips the setting after 15 seconds without a handshake and keeps
    // alternating until one works, so disagreeing with the server costs a
    // delay rather than an outage.
    //
    // [disableCookies] withholds this peer's cookie replies. It changes only
    // what we send, so the two ends need not agree.
    val randomTrailers: Boolean = false, // RandomTrailers
    val disableCookies: Boolean = false, // DisableCookies
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.None,
    override val tag: String? = null,
) : ServerConfig {
    init {
        // Header protection reads its 12-byte ChaCha20 nonce out of the padding
        // prefix, so shoes rejects a key when any prefix is too short to carry
        // one. Catching it here turns a tunnel that looks like an unreachable
        // server into a message that says what is wrong.
        if (!headerProtectionKey.isNullOrBlank()) {
            require(listOf(s1, s2, s3, s4).all { it >= MIN_S_FOR_HEADER_PROTECTION }) {
                "HeaderProtectionKey requires S1-S4 to each be at least " +
                    "$MIN_S_FOR_HEADER_PROTECTION (got s1=$s1, s2=$s2, s3=$s3, s4=$s4)"
            }
        }
    }

    companion object {
        /** ChaCha20 nonce length; the padding prefix must be able to hold one. */
        const val MIN_S_FOR_HEADER_PROTECTION = 12

        /**
         * What a full-size packet carries past the MTU and the S4 prefix:
         * 16 transport header + 16 AEAD tag + 8 UDP + 20 IPv4.
         */
        const val WIRE_OVERHEAD = 60

        /** A standard Ethernet path; past it, a full-size packet fragments. */
        const val STANDARD_PATH_MTU = 1500

        /**
         * Bytes a full-size packet puts on the wire.
         *
         * S4 is the one obfuscation size that is never clamped against the
         * MTU -- the content padding and the random trailer are -- so it is
         * the term that can push a working config over the path MTU without
         * anything rejecting it. shoes warns at load; this is the same
         * arithmetic, early enough to say so at the field.
         */
        fun wireSize(
            mtu: Int,
            s4: Int,
        ): Int = mtu + s4 + WIRE_OVERHEAD

        /** The largest MTU that still fits a standard path at this S4. */
        fun maxMtuForS4(s4: Int): Int = STANDARD_PATH_MTU - WIRE_OVERHEAD - s4

        /**
         * The most junk packets shoes accepts before a handshake.
         *
         * The AmneziaWG kernel module's ceiling. amneziawg-go has none, so a
         * larger `Jc` works against one implementation and not the other,
         * and shoes refuses it at config load rather than letting the tunnel
         * depend on which the server runs.
         */
        const val MAX_JUNK_COUNT = 128

        /**
         * The ceiling on every 2.0 size parameter -- `Jc`, `Jmin`, `Jmax` and
         * `S1`-`S4`.
         *
         * 16-bit because that is how amneziawg-go, the kernel module and
         * amneziawg-tools all parse them, so shoes does too: a larger value
         * fails to deserialize and takes the whole config down. Not the
         * documented ranges from Amnezia, which are narrower than what real
         * servers issue -- `S2` above 255 is ordinary.
         */
        const val MAX_OBFUSCATION_SIZE = 65535

        /**
         * What a junk packet carries past the MTU and the S4 prefix: the
         * 16-byte transport header and the 16-byte AEAD tag.
         *
         * Less than [WIRE_OVERHEAD], which also counts the UDP and IPv4
         * headers. The difference is deliberate: [wireSize] asks whether a
         * datagram fits the *path*, where those headers are on the wire,
         * while this asks whether junk is larger than the tunnel's own
         * largest datagram, which is a question about the tunnel alone.
         */
        const val JUNK_OVERHEAD = 32

        /**
         * The largest junk packet shoes accepts at this MTU and S4.
         *
         * A junk packet past the size of a full transport packet is one the
         * path fragments, or drops, when nothing else does -- so unlike the
         * S4 arithmetic in [wireSize], shoes refuses this rather than
         * warning. Only when `Jc` is above zero: with junk off, `Jmax` is
         * never read.
         */
        fun largestJunkPacket(
            mtu: Int,
            s4: Int,
        ): Int = mtu + s4 + JUNK_OVERHEAD
    }
}

/**
 * Hysteria2 server profile.
 *
 * QUIC-native: it owns its transport, so it is always the only hop in a chain
 * and its TLS options live in a `quic_settings` block beside the protocol
 * rather than in a wrapping TLS layer.
 *
 * [obfsPassword] enables Salamander obfuscation. Both ends must agree on it;
 * a mismatch produces no error, because neither side can decode the other's
 * packets, so it presents exactly as an unreachable server.
 *
 * Not available through shoes: Brutal congestion control, bandwidth
 * negotiation and `gecko` obfuscation are rejected rather than ignored, so
 * this is the weaker choice on a network that throttles UDP.
 *
 * Port hopping is a third case: shoes accepts it as of 0.2.12, but this class
 * does not model it, so a server published as a port range is dialled on the
 * single port in [port]. Adding it means a `port_hopping:` block beside
 * `password:` and the constraint shoes enforces at config load — [host] must
 * then be a literal IP, since the peer address is fixed for the connection's
 * life and a hostname has nowhere to re-resolve to.
 */
data class Hysteria2Config(
    /** One opaque string. A server authenticating by user expects "user:password". */
    val password: String,
    override val host: String,
    override val port: Int,
    val sni: String? = null,
    /** Salamander obfuscation password; null disables obfs. At least 4 bytes. */
    val obfsPassword: String? = null,
    val udpEnabled: Boolean = true,
    /** Server certificate verification. Off only for a self-signed test server. */
    val verify: Boolean = true,
    /**
     * Ports to rotate the UDP source and destination across, in shoes' spelling
     * — `"20000-50000"`, `"1234,5678"`, or the two combined. Null disables
     * hopping, which is the ordinary single-port case.
     *
     * A Hysteria2 server published behind an `iptables REDIRECT` range expects
     * this; without it the client holds one 4-tuple for the connection's life,
     * which is both easier to throttle and easier to correlate.
     *
     * This *replaces* [port], which is then never dialled — upstream's
     * behaviour, and what the multi-port form of a `hysteria2://` authority
     * means. [port] is kept as the first port of the spec so the rest of the
     * app still has a number to show and to probe latency against.
     *
     * shoes refuses the combination unless the address is a literal IP: the
     * peer address is fixed for the connection's life, so a hostname has
     * nowhere to re-resolve to. KVN resolves before generating the config, so
     * this holds — see KVNVpnService.resolveHost.
     */
    val portHopping: String? = null,
    override val tag: String? = null,
) : ServerConfig {
    // QUIC always carries TLS; there is no unencrypted or REALITY variant.
    override val security: ServerConfig.Security = ServerConfig.Security.Tls

    init {
        portHopping?.let { require(isValidPortSpec(it)) { "Invalid port range: $it" } }
    }
}

/**
 * True when [spec] is a Hysteria2 multi-port list: comma-separated ports and
 * `low-high` ranges, every value a port and every range non-empty.
 *
 * Shared by the parser and the config's own guard so a spec cannot reach shoes
 * by a route that skipped the check — shoes rejects a bad one at config load,
 * which on a phone surfaces as a tunnel that never starts.
 * Public because the Hysteria2 form in `sharedUI` gates its Save button on
 * the same predicate.
 */
fun isValidPortSpec(spec: String): Boolean {
    if (spec.isBlank()) return false
    return spec.split(',').all { part ->
        val bounds = part.split('-')
        when (bounds.size) {
            1 -> bounds[0].toIntOrNull() in VALID_PORTS
            2 -> {
                val low = bounds[0].toIntOrNull()
                val high = bounds[1].toIntOrNull()
                low in VALID_PORTS && high in VALID_PORTS && low!! <= high!!
            }
            else -> false
        }
    }
}

/** The TCP/UDP port space, excluding 0 — no server is published on it. */
private val VALID_PORTS = 1..MAX_PORT

private const val MAX_PORT = 65535

/**
 * mieru server profile.
 *
 * A client-only protocol in shoes, over mieru's TCP transport. The config is
 * three fields because everything else mieru can be told is either a local
 * performance choice or a transport shoes does not implement.
 *
 * [username] is part of the key derivation, not a label: the encryption key
 * comes from the password, the username, and the current time rounded to two
 * minutes. That last part is the failure mode worth knowing — peers whose
 * clocks differ by more than about four minutes cannot agree on a key at all,
 * so a phone with an unsynchronised clock cannot connect. shoes says so rather
 * than reporting a generic authentication failure.
 *
 * UDP destinations still work: mieru carries socks5 UDP-associate inside the
 * same TCP session, so no second transport is involved.
 */
data class MieruConfig(
    val username: String,
    val password: String,
    override val host: String,
    override val port: Int,
    override val tag: String? = null,
) : ServerConfig {
    // mieru encrypts with its own AEAD; there is no TLS layer to configure.
    override val security: ServerConfig.Security = ServerConfig.Security.None
}

/**
 * SSTP server profile: Microsoft's PPP over HTTPS, as Windows RRAS, MikroTik,
 * SoftEther, accel-ppp and Keenetic routers serve it.
 *
 * A layer-3 tunnel like WireGuard, but over TCP and TLS on 443, so it reaches
 * through networks that block UDP. It is not camouflage: whoever terminates
 * the TLS can tell it is SSTP. IPv4 only — shoes refuses the server's IPv6
 * negotiation — so [supportsIpv6] is false. A network change ends the session
 * and every connection in it; the next connection opens a new one.
 *
 * [username] goes out as written: `DOMAIN\user` for a Windows domain account,
 * `HUB\user` for a SoftEther virtual hub.
 *
 * The server's certificate is verified against [sni] (the host when null).
 * [certificatePins] replace that check: a server with a self-signed
 * certificate is reached by its SHA-256 fingerprint instead, and shoes then
 * runs with `verify: false`, which it accepts only beside a pin. There is no
 * way to turn verification off without one — the credentials would go to
 * whoever answered.
 *
 * [camouflageSecret] is for a Keenetic router in camouflage mode, which shows
 * its address as `https://<host>/?<secret>` and answers SSTP only with the
 * secret: the part after `?`.
 *
 * MS-CHAPv2 is always offered. [allowPap] adds PAP after it, which sends the
 * password in the clear inside the TLS session, for a server that offers
 * nothing else.
 */
data class SstpConfig(
    val username: String,
    val password: String,
    override val host: String,
    override val port: Int = DEFAULT_PORT,
    val sni: String? = null,
    /** SHA-256 of the server certificate, as 64 lowercase hex digits. */
    val certificatePins: List<String> = emptyList(),
    val camouflageSecret: String? = null,
    val allowPap: Boolean = false,
    /** The user's home subnet, reached through this server; null when off. See [HomeNetwork]. */
    val homeNetwork: HomeNetwork? = null,
    override val tag: String? = null,
) : ServerConfig {
    override val security: ServerConfig.Security = ServerConfig.Security.Tls

    init {
        // shoes' own limits (validate_sstp), checked here so a bad entry is
        // refused where it is typed rather than as a tunnel that never starts.
        require(port in 1..MAX_PORT) { "SSTP port must be between 1 and $MAX_PORT" }
        require(isServerName(host)) { "SSTP server address is not a hostname or an IP address" }
        require(sni == null || isServerName(sni)) { "SSTP SNI is not a hostname or an IP address" }
        require(isValidUsername(username)) {
            "SSTP username must be 1 to $MAX_CREDENTIAL_LENGTH ASCII characters"
        }
        require(isValidPassword(password)) {
            "SSTP password must be 1 to $MAX_CREDENTIAL_LENGTH characters"
        }
        require(!allowPap || (fitsPap(username) && fitsPap(password))) {
            "SSTP with PAP needs a username and password of at most $MAX_PAP_BYTES bytes each"
        }
        require(certificatePins.all(::isValidPin)) {
            "SSTP certificate pin must be a SHA-256 fingerprint: 64 hex digits"
        }
        require(camouflageSecret == null || isValidCamouflageSecret(camouflageSecret)) {
            "SSTP camouflage secret must be the part after '?' in the address the router shows"
        }
    }

    companion object {
        const val DEFAULT_PORT = 443

        /** RFC 2759 §4, as shoes counts it: ASCII for the name, UTF-16 units for the password. */
        const val MAX_CREDENTIAL_LENGTH = 256

        /** PAP sends each credential behind a one-byte length (RFC 1334 §2.1.1). */
        const val MAX_PAP_BYTES = 255

        private const val MAX_ASCII = 127
        private const val SHA256_HEX_DIGITS = 64
        private const val MAX_DNS_NAME = 253
        private const val MAX_DNS_LABEL = 63

        /**
         * [pin] as the config stores it: lowercase hex without the colons or
         * spaces a certificate viewer shows it with, or the
         * `SHA256 Fingerprint=` label `openssl x509 -fingerprint` puts first.
         */
        fun normalizePin(pin: String): String =
            pin
                .substringAfterLast('=')
                .filterNot { it == ':' || it.isWhitespace() }
                .lowercase()

        fun isValidPin(pin: String) = pin.length == SHA256_HEX_DIGITS && pin.all { it in "0123456789abcdef" }

        fun isValidUsername(username: String) =
            username.length in 1..MAX_CREDENTIAL_LENGTH && username.all { it.code in 1..MAX_ASCII }

        /** [String.length] counts UTF-16 units, which is what MS-CHAPv2 hashes and shoes counts. */
        fun isValidPassword(password: String) = password.length in 1..MAX_CREDENTIAL_LENGTH

        fun fitsPap(credential: String) = credential.encodeToByteArray().size <= MAX_PAP_BYTES

        /** It goes on the request line as the query string: RFC 3986's unreserved characters. */
        fun isValidCamouflageSecret(secret: String) =
            secret.isNotEmpty() && secret.all { it.isLetterOrDigitAscii() || it in "-._~" }

        /**
         * What rustls takes as a server name, which shoes checks the SNI
         * against: an IP literal, or a DNS name of letters, digits, `-` and
         * `_` whose last label is not all digits. A URL or a `host/path`
         * pasted into the field is neither.
         */
        fun isServerName(name: String): Boolean {
            if (isStrictIpLiteral(name)) return true
            val labels = name.removeSuffix(".").split('.')
            return name.removeSuffix(".").length in 1..MAX_DNS_NAME &&
                labels.all { label ->
                    label.length in 1..MAX_DNS_LABEL &&
                        !label.startsWith('-') &&
                        !label.endsWith('-') &&
                        label.all { it.isLetterOrDigitAscii() || it == '-' || it == '_' }
                } &&
                !labels.last().all { it in '0'..'9' }
        }

        private fun Char.isLetterOrDigitAscii() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
    }
}

/**
 * OpenConnect server profile: Cisco AnyConnect's protocol as ocserv, Cisco
 * ASA gateways and Keenetic routers serve it.
 *
 * Like [SstpConfig] a layer-3 tunnel over TCP and TLS on 443, and in shoes
 * it shares SSTP's `tls:` block and camouflage, so [sni], [certificatePins]
 * and [camouflageSecret] mean what they mean there. shoes speaks the TLS
 * data path (CSTP) only, not DTLS. A network change ends the session.
 *
 * IPv4 only in KVN, so [supportsIpv6] is false. shoes carries v6 when the
 * server assigns a v6 address, but that is known only once the session is
 * up, and a v6 destination on a session without one is refused after its
 * handshake — the reset `docs/known-issues-ipv6-leak.md` describes. Until
 * KVN can learn the assignment first, v6 is dropped at the SYN instead.
 *
 * Only the username-and-password login is spoken; a server that asks for a
 * second password, a one-time code, a client certificate or SSO is refused
 * by shoes with a message naming it. [group] picks one when the server offers
 * a choice (unset takes its first), and [path] is where the login is posted:
 * ocserv can read a path other than `/` as the group's name.
 *
 * Limits are shoes' `validate_openconnect`: the credentials go into an XML
 * form, so any text but NUL, at most 256 bytes; a group at most 64.
 */
data class OpenConnectConfig(
    val username: String,
    val password: String,
    override val host: String,
    override val port: Int = DEFAULT_PORT,
    val group: String? = null,
    val path: String = DEFAULT_PATH,
    val sni: String? = null,
    /** SHA-256 of the server certificate, as 64 lowercase hex digits. */
    val certificatePins: List<String> = emptyList(),
    val camouflageSecret: String? = null,
    /** The user's home subnet, reached through this server; null when off. See [HomeNetwork]. */
    val homeNetwork: HomeNetwork? = null,
    override val tag: String? = null,
) : ServerConfig {
    override val security: ServerConfig.Security = ServerConfig.Security.Tls

    init {
        require(port in 1..MAX_PORT) { "OpenConnect port must be between 1 and $MAX_PORT" }
        require(SstpConfig.isServerName(host)) { "OpenConnect server address is not a hostname or an IP address" }
        require(sni == null || SstpConfig.isServerName(sni)) { "OpenConnect SNI is not a hostname or an IP address" }
        require(isValidCredential(username)) {
            "OpenConnect username must be 1 to $MAX_CREDENTIAL_BYTES bytes, without NUL"
        }
        require(isValidCredential(password)) {
            "OpenConnect password must be 1 to $MAX_CREDENTIAL_BYTES bytes, without NUL"
        }
        require(group == null || isValidGroup(group)) {
            "OpenConnect group must be 1 to $MAX_GROUP_BYTES bytes, without NUL"
        }
        require(isValidPath(path)) {
            "OpenConnect path must start with / and hold no spaces, '?' or '#'"
        }
        require(certificatePins.all(SstpConfig::isValidPin)) {
            "OpenConnect certificate pin must be a SHA-256 fingerprint: 64 hex digits"
        }
        require(camouflageSecret == null || SstpConfig.isValidCamouflageSecret(camouflageSecret)) {
            "OpenConnect camouflage secret must be the part after '?' in the address the server shows"
        }
    }

    companion object {
        const val DEFAULT_PORT = 443
        const val DEFAULT_PATH = "/"
        const val MAX_CREDENTIAL_BYTES = 256
        const val MAX_GROUP_BYTES = 64
        const val MAX_PATH_BYTES = 256

        private const val FIRST_VISIBLE_ASCII = 0x21
        private const val LAST_VISIBLE_ASCII = 0x7e

        /** shoes counts bytes, and the XML has no place for NUL. */
        fun isValidCredential(value: String) =
            value.isNotEmpty() && '\u0000' !in value && value.encodeToByteArray().size <= MAX_CREDENTIAL_BYTES

        fun isValidGroup(group: String) =
            group.isNotEmpty() && '\u0000' !in group && group.encodeToByteArray().size <= MAX_GROUP_BYTES

        /**
         * It goes on the request line: absolute, visible ASCII only, and no
         * query or fragment — the camouflage secret is the query.
         */
        fun isValidPath(path: String) =
            path.startsWith('/') &&
                path.length <= MAX_PATH_BYTES &&
                path.all { it.code in FIRST_VISIBLE_ASCII..LAST_VISIBLE_ASCII && it != '?' && it != '#' }
    }
}

/**
 * NaiveProxy server profile.
 *
 * NaiveProxy uses HTTP/2 CONNECT with padding for censorship resistance.
 * Requires TLS with ALPN "h2". Authentication via HTTP Basic Auth.
 */
data class NaiveProxyConfig(
    val username: String,
    val password: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.Tls,
    val sni: String? = null,
    override val tag: String? = null,
) : ServerConfig

/**
 * Shadowsocks server profile.
 *
 * A cipher plus a password. Only the 2022 ciphers are accepted — see
 * [ShadowsocksConfig.SUPPORTED_CIPHERS].
 */
data class ShadowsocksConfig(
    val method: String, // a SUPPORTED_CIPHERS entry, e.g. "2022-blake3-aes-256-gcm"
    val password: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.None,
    override val tag: String? = null,
) : ServerConfig {
    companion object {
        /**
         * Shadowsocks 2022 ciphers only.
         *
         * The legacy AEAD ciphers (`aes-128-gcm`, `aes-256-gcm`,
         * `chacha20-ietf-poly1305`) are what the GFW's staged active-probing
         * attack was built against: it classifies a candidate on the first
         * packet's length and entropy, then confirms with replay probes.
         * The 2022 edition's mandatory replay protection stops that
         * escalation, which is why it is the only form still worth offering.
         */
        val SUPPORTED_CIPHERS =
            setOf(
                "2022-blake3-aes-128-gcm",
                "2022-blake3-aes-256-gcm",
                "2022-blake3-chacha20-ietf-poly1305",
            )
    }
}
