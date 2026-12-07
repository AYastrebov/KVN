package com.github.kvn.component

import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.XhttpOptions
import com.github.kvn.engine.XhttpTransport
import com.github.kvn.engine.isVlessEncryption
import com.github.kvn.engine.parseFinalMask
import com.github.kvn.engine.percentEncode

/** How the outer layer of a VLESS connection is secured. */
internal enum class VlessSecurity(
    val label: String,
) {
    NONE("None"),
    TLS("TLS"),
    REALITY("REALITY"),
}

/** What carries a VLESS connection. */
internal enum class VlessTransport(
    val label: String,
) {
    TCP("TCP"),
    XHTTP("XHTTP"),
}

/** The VLESS fields whose text the engine can refuse. */
internal enum class VlessField { ENCRYPTION, MLDSA65, XHTTP_EXTRA, FINAL_MASK }

/** What a panel writes, and a user may type, for no encryption. */
private const val NO_ENCRYPTION = "none"

private val FormInput.encryptionOrNull: String?
    get() = vlessEncryption.trim().takeIf { it.isNotEmpty() && it != NO_ENCRYPTION }

private val FormInput.usesXhttp: Boolean get() = vlessTransport == VlessTransport.XHTTP

/** Whether ALPN changes anything: it picks XHTTP's HTTP version, and REALITY has only one. */
internal val FormInput.alpnApplies: Boolean get() = usesXhttp && vlessSecurity == VlessSecurity.TLS

/**
 * Whether XTLS Vision means anything here. It needs TLS or REALITY directly
 * around VLESS, which XHTTP comes between, or VLESS' own encryption.
 */
internal val FormInput.visionApplies: Boolean
    get() = encryptionOrNull != null || (vlessSecurity != VlessSecurity.NONE && !usesXhttp)

/** The filled-in VLESS fields that hold something the engine would refuse. */
internal fun FormInput.vlessInvalidFields(): Set<VlessField> =
    buildSet {
        if (encryptionOrNull?.let(::isVlessEncryption) == false) add(VlessField.ENCRYPTION)
        val mldsa65 = realityMldsa65.trim()
        if (vlessSecurity == VlessSecurity.REALITY && mldsa65.isNotEmpty() && !isMldsa65Key(mldsa65)) {
            add(VlessField.MLDSA65)
        }
        if (usesXhttp && refused { XhttpOptions.parse(xhttpExtra) }) add(VlessField.XHTTP_EXTRA)
        val overUdp = alpnApplies && alpn.trim() == "h3"
        if (refused { parseFinalMask(finalMask, overUdp) }) add(VlessField.FINAL_MASK)
    }

private fun isMldsa65Key(text: String): Boolean = !refused { ServerConfig.Security.Reality("", "", text) }

private fun refused(read: () -> Any): Boolean = runCatching(read).isFailure

internal fun FormInput.vlessLink(
    authority: String,
    tag: String,
): String {
    val params =
        buildList {
            when (vlessSecurity) {
                VlessSecurity.NONE -> add("security" to "none")
                VlessSecurity.TLS -> add("security" to "tls")
                VlessSecurity.REALITY -> {
                    add("security" to "reality")
                    add("pbk" to realityPublicKey.trim())
                    add("sid" to realityShortId.trim())
                    addIfSet("pqv", realityMldsa65)
                }
            }
            addIfSet("sni", sni)
            if (usesXhttp) {
                add("type" to "xhttp")
                addIfSet("path", xhttpPath)
                addIfSet("host", xhttpHost)
                if (xhttpMode != XhttpTransport.Mode.AUTO) add("mode" to xhttpMode.wireName)
                addIfSet("extra", xhttpExtra)
            }
            if (alpnApplies) addIfSet("alpn", alpn)
            encryptionOrNull?.let { add("encryption" to it) }
            addIfSet("fm", finalMask)
            if (vision && visionApplies) add("flow" to VlessConfig.VISION_FLOW)
        }
    return "vless://${uuid.trim()}@$authority?${params.toQuery()}#$tag"
}

/** A link is one line, so pasted JSON loses its line breaks; JSON allows none inside its strings. */
private fun MutableList<Pair<String, String>>.addIfSet(
    key: String,
    value: String,
) {
    if (value.isNotBlank()) add(key to percentEncode(value.trim().replace(LINE_BREAKS, " ")))
}

private val LINE_BREAKS = Regex("[\\r\\n\\t]+")
