package com.github.kvn.engine

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal const val PHOBOS_SCHEME = "phobos://"

/** The panel's marker for a SOCKS5 client, whose payload has no WireGuard sections. */
private val SOCKS5_MODE = Regex("""(?im)^\s*mode\s*=\s*socks5\s*$""")

/**
 * Reads a Phobos panel's `phobos://<payload>#<name>` link
 * (Ground-Zerro/Phobos `docs/phobos-link-format.md`): the payload is the
 * client's whole `.conf`, `[Interface]`, `[Peer]` and `[instance]`, in
 * base64url without padding, and the fragment is the client's name, or the
 * literal `none` when it has none.
 *
 * Before encoding, the panel writes `none` for every required key the
 * client lacks (`DNS = none`, `MTU = none`), meaning "use your default".
 * Those lines are dropped here, so each key falls back to what
 * [parseWireGuardConfig] does when it is absent — a `PresharedKey = none`
 * left in would reach shoes as a key.
 */
internal fun parsePhobosLink(link: String): ServerConfig {
    require(link.startsWith(PHOBOS_SCHEME, ignoreCase = true)) { "Not a phobos:// link" }
    val (payload, fragment) =
        link.substring(PHOBOS_SCHEME.length).split('#', limit = 2).let {
            it[0] to it.getOrNull(1)?.let(::percentDecode)?.trim()
        }
    // Copied out of a chat the link may arrive wrapped, and a hand-made one
    // may use the standard alphabet or keep its padding. A trailing `/` is
    // ambiguous: in the standard alphabet it can be the payload's last
    // character, and some apps append one to a link. The payload is read as
    // given first, and without that one `/` only when that reads as no
    // config: a decode alone is no proof, since an extra character can
    // still decode, into a junk final byte.
    val compact = payload.filterNot(Char::isWhitespace)
    val candidates = listOfNotNull(compact, compact.removeSuffix("/").takeIf { it != compact })
    val decoded = candidates.mapNotNull(::decodePhobosPayload)
    require(decoded.isNotEmpty()) { "Not a valid phobos:// link: the text after phobos:// is not base64" }
    val conf = decoded.firstOrNull { isIniConfig(it) || SOCKS5_MODE.containsMatchIn(it) } ?: decoded.first()
    require(!SOCKS5_MODE.containsMatchIn(conf)) { PHOBOS_SOCKS5 }
    require(isIniConfig(conf)) { "Not a valid phobos:// link: it holds no WireGuard config" }
    val config = parseWireGuardConfig(conf, tag = fragment?.takeUnless { it.isEmpty() || it == "none" })
    require(config is WireGuardConfig && config.phobos != null) {
        "Not a valid phobos:// link: it holds no [instance] section"
    }
    return config
}

/** The payload as text, without the panel's `none` padding; null when it is not base64. */
@OptIn(ExperimentalEncodingApi::class)
private fun decodePhobosPayload(payload: String): String? =
    runCatching {
        Base64.UrlSafe
            .withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
            .decode(payload.replace('+', '-').replace('/', '_'))
    }.getOrNull()
        ?.decodeToString()
        ?.lineSequence()
        ?.filterNot(::isNonePadding)
        ?.joinToString("\n")

/**
 * A `key = none` line the panel added for a value it does not have. Not
 * `masking = NONE`, which is a setting: the one key where `none` means
 * something other than "unset".
 */
private fun isNonePadding(line: String): Boolean {
    val (key, value) = line.split('=', limit = 2).takeIf { it.size == 2 } ?: return false
    return value.trim().equals("none", ignoreCase = true) && !key.trim().equals("masking", ignoreCase = true)
}
