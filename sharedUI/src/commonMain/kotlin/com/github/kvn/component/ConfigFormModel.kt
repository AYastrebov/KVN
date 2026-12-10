package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.NaiveProxyConfig
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.XhttpTransport
import com.github.kvn.engine.isValidPortSpec
import com.github.kvn.engine.parseOpenConnectUrl
import com.github.kvn.engine.parseSstpUrl
import com.github.kvn.engine.percentEncode

/** Conventional HTTPS port; VLESS and Hysteria2 both hide behind it. */
internal const val DEFAULT_TLS_PORT = 443

/** Shadowsocks' conventional default. */
internal const val DEFAULT_SHADOWSOCKS_PORT = 8388

/**
 * The protocols the manual form can express.
 *
 * Covers every protocol KVN supports. The two tunnel protocols are served by
 * [WireGuardForm] rather than [FormInput], because they serialise to `.conf`
 * text rather than a share link.
 */
internal enum class FormProtocol(
    val label: String,
    val defaultPort: Int,
) {
    VLESS("VLESS", DEFAULT_TLS_PORT),
    HYSTERIA2("Hysteria2", DEFAULT_TLS_PORT),
    SHADOWSOCKS("Shadowsocks", DEFAULT_SHADOWSOCKS_PORT),
    WIREGUARD("WireGuard", DEFAULT_WG_PORT),
    AMNEZIAWG("AmneziaWG", DEFAULT_WG_PORT),
    NAIVEPROXY("NaiveProxy", DEFAULT_TLS_PORT),
    SSTP("SSTP", SstpConfig.DEFAULT_PORT),
    OPENCONNECT("OpenConnect", OpenConnectConfig.DEFAULT_PORT),
}

/**
 * The [FormProtocol] that round-trips this config.
 *
 * Total: every parseable config has a form. The `NotEditableCard` path in
 * [ConfigForm] now triggers only for a saved link that does not parse at all
 * — a removed protocol (VMess, Trojan, mieru) or corrupt text.
 *
 * Three VLESS values are deliberately lost on edit: `fp` (parsed-only — shoes
 * uses rustls and has no uTLS equivalent, so it changes nothing KVN does),
 * `alpn` where XHTTP over TLS does not read it, and any non-vision `flow`
 * value (vision is the only flow shoes honours; the form's switch writes
 * `xtls-rprx-vision` or nothing).
 */
internal fun ServerConfig.formProtocol(): FormProtocol =
    when (this) {
        is VlessConfig -> FormProtocol.VLESS
        is Hysteria2Config -> FormProtocol.HYSTERIA2
        is ShadowsocksConfig -> FormProtocol.SHADOWSOCKS
        is WireGuardConfig -> FormProtocol.WIREGUARD
        is AmneziaWgConfig -> FormProtocol.AMNEZIAWG
        is NaiveProxyConfig -> FormProtocol.NAIVEPROXY
        is SstpConfig -> FormProtocol.SSTP
        is OpenConnectConfig -> FormProtocol.OPENCONNECT
    }

/** Everything the form collects, in one place so link building stays testable. */
internal data class FormInput(
    val protocol: FormProtocol,
    val host: String,
    val port: Int,
    val name: String,
    val uuid: String = "",
    val vlessSecurity: VlessSecurity = VlessSecurity.REALITY,
    val realityPublicKey: String = "",
    val realityShortId: String = "",
    val vision: Boolean = true,
    /** REALITY: the server's ML-DSA-65 key. Blank is none. */
    val realityMldsa65: String = "",
    val vlessTransport: VlessTransport = VlessTransport.TCP,
    val xhttpPath: String = "",
    /** XHTTP: the HTTP host. Blank is the SNI, or the address. */
    val xhttpHost: String = "",
    val xhttpMode: XhttpTransport.Mode = XhttpTransport.Mode.AUTO,
    /** XHTTP: the rest of its settings, as the JSON a link carries. */
    val xhttpExtra: String = "",
    /** VLESS' own encryption, as Xray's `vlessenc` prints it. Blank is none. */
    val vlessEncryption: String = "",
    /** VLESS: the ALPN, which chooses XHTTP's HTTP version. */
    val alpn: String = "",
    /** VLESS: Xray's FinalMask, as JSON. */
    val finalMask: String = "",
    val sni: String = "",
    val password: String = "",
    val obfsPassword: String = "",
    val ssMethod: String = "",
    val ssPassword: String = "",
    /** Hysteria2 multi-port spec, e.g. "20000-50000". Blank means no hopping. */
    val portHopping: String = "",
    /** Hysteria2: skip certificate verification. Maps to `verify = !insecure`. */
    val insecure: Boolean = false,
    /** NaiveProxy / SSTP / OpenConnect account name: all username:password protocols. */
    val username: String = "",
    /** SSTP, OpenConnect: SHA-256 certificate fingerprints, comma-separated. Blank verifies the chain. */
    val certificatePin: String = "",
    /** SSTP, OpenConnect: a camouflage secret, or the whole address the server shows. */
    val camouflageSecret: String = "",
    /** SSTP: allow PAP after MS-CHAPv2. */
    val allowPap: Boolean = false,
    /** OpenConnect: the group to pick when the server offers a choice. Blank takes its first. */
    val ocGroup: String = "",
    /** OpenConnect: where the login is posted. Blank is `/`. */
    val ocPath: String = "",
    /** SSTP, OpenConnect: whether the home network is reached through this server. */
    val homeNetworkOn: Boolean = false,
    /** SSTP, OpenConnect: the home subnets as typed, one per field; written only while [homeNetworkOn]. */
    val homeNetworks: List<String> = listOf(""),
)

/**
 * True when the input carries everything its protocol needs to produce a config
 * that can actually connect.
 *
 * The credential checks matter more than they look: a VLESS entry saved without
 * a UUID used to be given a random one, producing a server that authenticates
 * against nothing, and REALITY without a key pair fails in the parser rather
 * than at the point the user could fix it.
 */
internal fun FormInput.isComplete(): Boolean {
    if (name.isBlank() || host.isBlank()) return false
    return when (protocol) {
        FormProtocol.VLESS -> vlessComplete()
        FormProtocol.HYSTERIA2 -> hysteria2Complete()
        FormProtocol.SHADOWSOCKS -> ssPassword.isNotBlank() && ssMethod.isNotBlank()
        FormProtocol.NAIVEPROXY ->
            username.isNotBlank() && password.isNotBlank()
        FormProtocol.SSTP ->
            sstpInvalidFields().isEmpty() &&
                !homeNetworkMissing() &&
                runCatching { parseSstpUrl(toShareLink()) }.isSuccess
        FormProtocol.OPENCONNECT -> openConnectComplete()
        // Served by WireGuardFormInput; this input never carries their fields.
        FormProtocol.WIREGUARD, FormProtocol.AMNEZIAWG -> false
    }
}

/**
 * SstpConfig and OpenConnectConfig check what shoes would refuse; a link
 * they refuse would be saved as an entry that never parses. The link
 * checked is the one Save writes. A field the form marks holds Save too,
 * whatever the link would carry: an empty pin is written as `pin=`, which
 * reads back as no pin.
 *
 * OpenConnect's link also has a path, so an address typed with one —
 * `vpn.example.org/group`, the way AnyConnect profiles often name a group —
 * still parses, as a different server: the typed port lost and the path
 * `/group:4443`. So the link must read back as the host and port typed.
 */
private fun FormInput.openConnectComplete(): Boolean =
    openConnectInvalidFields().isEmpty() &&
        !homeNetworkMissing() &&
        runCatching { parseOpenConnectUrl(toShareLink()) }
            .getOrNull()
            ?.let { it.host == host.trim().removeSurrounding("[", "]") && it.port == port } == true

private fun FormInput.hysteria2Complete(): Boolean =
    password.isNotBlank() && (portHopping.isBlank() || isValidPortSpec(portHopping.trim()))

private fun FormInput.vlessComplete(): Boolean =
    uuid.isNotBlank() &&
        vlessInvalidFields().isEmpty() &&
        (
            vlessSecurity != VlessSecurity.REALITY ||
                (realityPublicKey.isNotBlank() && realityShortId.isNotBlank())
        )

/**
 * Renders the form input as the share link KVN persists.
 *
 * The link is the storage format, so anything omitted here is lost — the
 * round-trip through [com.github.kvn.engine.parseShareLink] is what the tests
 * assert.
 */
@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
internal fun FormInput.toShareLink(): String {
    val tag = name.replace("#", "").trim()
    val authority = "${host.trim()}:$port"
    return when (protocol) {
        FormProtocol.VLESS -> vlessLink(authority, tag)
        FormProtocol.HYSTERIA2 -> hysteria2Link(tag)
        FormProtocol.SHADOWSOCKS -> {
            val userInfo = "$ssMethod:${ssPassword.trim()}"
            val encoded =
                kotlin.io.encoding.Base64
                    .encode(userInfo.encodeToByteArray())
            "ss://$encoded@$authority#$tag"
        }
        FormProtocol.NAIVEPROXY ->
            // The parser splits userinfo on its first ':' and the link on its
            // first '@', so both credentials must be encoded. SNI is derived
            // from the host on parse; the link cannot carry one.
            "naive+https://${percentEncode(username.trim())}:${percentEncode(password.trim())}" +
                "@$authority#$tag"
        FormProtocol.SSTP -> sstpLink(tag)
        FormProtocol.OPENCONNECT -> openConnectLink(tag)
        FormProtocol.WIREGUARD, FormProtocol.AMNEZIAWG ->
            error("Tunnel configs serialise through WireGuardFormInput.toConfText()")
    }
}

private fun FormInput.hysteria2Link(tag: String): String {
    val params =
        buildList {
            if (sni.isNotBlank()) add("sni" to sni.trim())
            if (obfsPassword.isNotBlank()) {
                // shoes implements Salamander only, and the parser rejects
                // anything else rather than ignoring it.
                add("obfs" to "salamander")
                add("obfs-password" to obfsPassword.trim())
            }
            if (insecure) add("insecure" to "1")
        }
    // The multi-port form puts the spec where the port goes; shoes then never
    // dials the single port. parseHysteria2Authority reads this shape back,
    // deriving `port` as the spec's first value.
    val authority = "${host.trim()}:${portHopping.trim().ifBlank { port.toString() }}"
    val query = if (params.isEmpty()) "" else "?${params.toQuery()}"
    return "hy2://${percentEncode(password.trim())}@$authority$query#$tag"
}

internal fun List<Pair<String, String>>.toQuery(): String = joinToString("&") { (key, value) -> "$key=$value" }
