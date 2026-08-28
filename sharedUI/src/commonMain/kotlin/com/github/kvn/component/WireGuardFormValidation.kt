package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig

/** ChaCha20 nonce length; a padding prefix must be able to hold one. */
private const val MIN_S_FOR_HEADER_PROTECTION = AmneziaWgConfig.MIN_S_FOR_HEADER_PROTECTION

private const val MAX_PORT = 65535

/**
 * Field errors, empty when the input is ready to save.
 *
 * The header-protection rule is here rather than left to [AmneziaWgConfig]'s
 * `init` because that one throws: reaching it means Save crashes instead of
 * telling the user which padding size is too small.
 */
internal fun WireGuardFormInput.validate(): Map<WgField, String> = identityErrors() + obfuscationErrors()

private fun WireGuardFormInput.identityErrors(): Map<WgField, String> =
    buildMap {
        if (name.isBlank()) put(WgField.NAME, "Required")
        if (serverAddress.isBlank()) put(WgField.SERVER_ADDRESS, "Required")
        if (privateKey.isBlank()) put(WgField.PRIVATE_KEY, "Required")
        if (peerPublicKey.isBlank()) put(WgField.PEER_PUBLIC_KEY, "Required")
        if (tunnelAddress.isBlank()) put(WgField.TUNNEL_ADDRESS, "Required")
        if (port.toIntOrNull() !in 1..MAX_PORT) put(WgField.PORT, "1-$MAX_PORT")
        if (mtu.isNotBlank() && mtu.toIntOrNull() == null) put(WgField.MTU, "Must be a number")
    }

private fun WireGuardFormInput.obfuscationErrors(): Map<WgField, String> =
    buildMap {
        countFields().forEach { (field, value) ->
            if (value.isNotBlank() && value.toIntOrNull()?.let { it >= 0 } != true) {
                put(field, "Must be a whole number")
            }
        }

        rangeFields().forEach { (field, value) ->
            if (value.isNotBlank() && !isNumberOrRange(value)) put(field, "A number or low-high range")
        }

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
