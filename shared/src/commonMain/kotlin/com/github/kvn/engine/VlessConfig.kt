package com.github.kvn.engine

/**
 * Typed representation of a VLESS server profile.
 *
 * Covers VLESS over TCP or [XHTTP][xhttp] with security = none / tls / reality.
 * Other transports (ws, grpc, h2, …) are intentionally not modeled — the URL
 * parser rejects them with `IllegalArgumentException` so we never silently
 * fall back.
 *
 * The [fingerprint] (uTLS fp from share links) is parsed from the URL but not
 * emitted in the shoes config: shoes uses rustls and has no uTLS-equivalent.
 *
 * [finalMask] and [XhttpTransport.extra] stay the JSON the link carried, so
 * that editing a server writes back the parts KVN does not use; what it does
 * use is read out of them once, here, and JSON it cannot honour is refused.
 */
data class VlessConfig(
    val uuid: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security,
    /** E.g. "xtls-rprx-vision". */
    val flow: String? = null,
    val sni: String? = null,
    /** uTLS fp, e.g. "chrome" — parsed only. */
    val fingerprint: String? = null,
    override val tag: String? = null,
    /** Null is VLESS straight over TCP. */
    val xhttp: XhttpTransport? = null,
    /**
     * VLESS' own encryption: the client's half of the pair Xray's `vlessenc`
     * generates, `mlkem768x25519plus.native.0rtt.…`. Null is none.
     */
    val encryption: String? = null,
    /** The link's `alpn`, comma-separated. Only XHTTP reads it, to choose the HTTP version. */
    val alpn: String? = null,
    /** Xray's FinalMask, as JSON. Its Sudoku masks are [sudokuMasks]. */
    val finalMask: String? = null,
) : ServerConfig {
    init {
        require(xhttp == null || !vision || encryption != null) {
            "XTLS Vision over XHTTP needs VLESS encryption"
        }
        require(encryption == null || isVlessEncryption(encryption)) { "Unsupported VLESS encryption" }
    }

    /** Whether the server expects XTLS Vision, the one flow shoes implements. */
    val vision: Boolean get() = flow == VISION_FLOW

    /**
     * Whether XHTTP runs over HTTP/3, so over QUIC and UDP. Xray's rule: TLS
     * whose ALPN is `h3` and nothing else. A list that merely offers h3 is
     * HTTP/2, and REALITY always is.
     */
    val usesHttp3: Boolean
        get() = xhttp != null && security == ServerConfig.Security.Tls && alpn?.trim() == "h3"

    /** The masks around the TCP connection, in the link's order: the last is nearest the wire. */
    val sudokuMasks: List<SudokuMask> = parseFinalMask(finalMask, overUdp = usesHttp3)

    companion object {
        const val VISION_FLOW = "xtls-rprx-vision"
    }
}

/** The key exchange every VLESS encryption string begins with; there is no other yet. */
private const val VLESS_ENCRYPTION_PREFIX = "mlkem768x25519plus."

/** Prefix, appearance, round trips and at least one key. */
private const val VLESS_ENCRYPTION_MIN_PARTS = 4

private val VLESS_ENCRYPTION_MODES = setOf("native", "xorpub", "random")
private val VLESS_ENCRYPTION_ROUND_TRIPS = setOf("0rtt", "1rtt")

/** Whether [value] has the shape shoes takes as a client's `encryption`; the keys in it are the engine's to check. */
fun isVlessEncryption(value: String): Boolean {
    val parts = value.split('.')
    return value.startsWith(VLESS_ENCRYPTION_PREFIX) &&
        parts.size >= VLESS_ENCRYPTION_MIN_PARTS &&
        parts[1] in VLESS_ENCRYPTION_MODES &&
        parts[2] in VLESS_ENCRYPTION_ROUND_TRIPS
}
