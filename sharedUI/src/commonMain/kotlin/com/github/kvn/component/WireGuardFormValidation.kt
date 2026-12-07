package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** ChaCha20 nonce length; a padding prefix must be able to hold one. */
private const val MIN_S_FOR_HEADER_PROTECTION = AmneziaWgConfig.MIN_S_FOR_HEADER_PROTECTION

private const val MAX_PORT = 65535

/** Curve25519 keys and the preshared key are all 32 bytes. */
private const val WG_KEY_BYTES = 32
private const val KEY_ERROR = "Must be a 32-byte base64 key"

/**
 * Field errors, empty when the input is ready to save.
 *
 * The header-protection rule is here rather than left to [AmneziaWgConfig]'s
 * `init` because that one throws: reaching it means Save crashes instead of
 * telling the user which padding size is too small.
 */
internal fun WireGuardFormInput.validate(): Map<WgField, String> =
    identityErrors() + outerServerErrors() +
        if (protocol == FormProtocol.WIREGUARD) phobosErrors() else obfuscationErrors()

private fun WireGuardFormInput.identityErrors(): Map<WgField, String> =
    buildMap {
        if (name.isBlank()) put(WgField.NAME, "Required")
        if (serverAddress.isBlank()) put(WgField.SERVER_ADDRESS, "Required")
        // shoes checks the decoded length at load time; catching it here turns
        // a tunnel that fails to start into a message at the field.
        keyError(privateKey, required = true)?.let { put(WgField.PRIVATE_KEY, it) }
        keyError(peerPublicKey, required = true)?.let { put(WgField.PEER_PUBLIC_KEY, it) }
        keyError(presharedKey, required = false)?.let { put(WgField.PRESHARED_KEY, it) }
        if (tunnelAddress.isBlank()) put(WgField.TUNNEL_ADDRESS, "Required")
        if (port.toIntOrNull() !in 1..MAX_PORT) put(WgField.PORT, "1-$MAX_PORT")
        if (mtu.isNotBlank() && mtu.toIntOrNull() == null) put(WgField.MTU, "Must be a number")
    }

private fun WireGuardFormInput.obfuscationErrors(): Map<WgField, String> =
    buildMap {
        countFields().forEach { (field, value) ->
            sizeError(value, ceilingFor(field))?.let { put(field, it) }
        }

        rangeFields().forEach { (field, value) ->
            if (value.isNotBlank() && !isNumberOrRange(value)) put(field, "A number or low-high range")
        }

        // The junk rules read Jc, Jmin, Jmax and S4 as numbers, so they are
        // worth checking only once each of those is a number shoes would
        // take -- otherwise the message would be about a value that already
        // has one of its own.
        if (keys.none { it in JUNK_INPUTS }) putAll(junkErrors())

        if (headerProtectionKey.isNotBlank()) {
            listOf(WgField.S1 to s1, WgField.S2 to s2, WgField.S3 to s3, WgField.S4 to s4)
                .forEach { (field, value) ->
                    val size = value.toIntOrNull() ?: 0
                    if (size < MIN_S_FOR_HEADER_PROTECTION) {
                        put(field, "At least $MIN_S_FOR_HEADER_PROTECTION with header protection")
                    }
                }
        }
    }

/**
 * A warning about a config that will fragment, or null.
 *
 * Deliberately not part of [validate]: a full-size packet reaches the wire at
 * `mtu + S4 + 60`, and whether that fits is a property of the path, not of the
 * config -- jumbo and sub-1500 paths both exist, and only the operator knows
 * theirs. shoes made the same call and warns at startup rather than refusing
 * the config. Blocking Save here would also strand anyone whose imported
 * tunnel already works, the moment they open it to edit something else.
 *
 * It earns its place because the default is a trap: Amnezia's generator pairs
 * MTU 1420 with S4 drawn up to 27, so a copied config silently fragments every
 * large packet at S4 >= 21, and the only other sign is a log line.
 */
internal fun WireGuardFormInput.fragmentationHint(): String? {
    // A blank box is the value the config will actually be written with; a box
    // holding something that is not a number has no arithmetic to offer, and
    // validate() is already saying so at the field.
    val mtuValue = effectiveMtu()
    // S4's padding and a Phobos frame both sit on top of a full-size packet.
    val extra = extraWireBytes()
    if (mtuValue == null || extra == null) return null

    val wire = AmneziaWgConfig.wireSize(mtuValue, extra)
    return if (wire <= AmneziaWgConfig.STANDARD_PATH_MTU) {
        null
    } else {
        "$wire bytes on the wire past a ${AmneziaWgConfig.STANDARD_PATH_MTU}-byte path - " +
            "large packets will fragment. Use ${AmneziaWgConfig.maxMtuForS4(extra)} or less."
    }
}

/** The AmneziaWG fields that take a single whole number. */
private fun WireGuardFormInput.countFields(): List<Pair<WgField, String>> =
    listOf(
        WgField.JC to jc,
        WgField.JMIN to jmin,
        WgField.JMAX to jmax,
        WgField.S1 to s1,
        WgField.S2 to s2,
        WgField.S3 to s3,
        WgField.S4 to s4,
    )

/** The fields that take a number or an inclusive `low-high` range. */
private fun WireGuardFormInput.rangeFields(): List<Pair<WgField, String>> =
    listOf(
        WgField.KEEPALIVE to keepalive,
        WgField.H1 to h1,
        WgField.H2 to h2,
        WgField.H3 to h3,
        WgField.H4 to h4,
        WgField.CONTENT_PADDING_ADDITION to contentPaddingAddition,
        WgField.REKEY_AFTER_TIME to rekeyAfterTime,
        WgField.REKEY_TIMEOUT to rekeyTimeout,
        WgField.REJECT_AFTER_TIME to rejectAfterTime,
        WgField.KEEPALIVE_TIMEOUT to keepaliveTimeout,
        WgField.MAX_HANDSHAKE_ATTEMPTS to maxHandshakeAttempts,
    )

/** A single number, or an inclusive `low-high` range with low <= high. */
private fun isNumberOrRange(value: String): Boolean {
    val parts = value.split('-')
    return when (parts.size) {
        1 -> parts[0].toIntOrNull()?.let { it >= 0 } == true
        2 -> {
            val low = parts[0].toIntOrNull()
            val high = parts[1].toIntOrNull()
            low != null && high != null && low >= 0 && low <= high
        }
        else -> false
    }
}

private fun keyError(
    key: String,
    required: Boolean,
): String? =
    when {
        key.isBlank() -> "Required".takeIf { required }
        key.isWgKey() -> null
        else -> KEY_ERROR
    }

@OptIn(ExperimentalEncodingApi::class)
private fun String.isWgKey(): Boolean = runCatching { Base64.decode(trim()).size == WG_KEY_BYTES }.getOrDefault(false)
