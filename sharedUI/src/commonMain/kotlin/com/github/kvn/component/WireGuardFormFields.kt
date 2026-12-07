package com.github.kvn.component

/*
 * Per-field access to [WireGuardFormInput] for the composable, which renders
 * the obfuscation parameters from a list of (label, field) pairs rather than
 * 29 hand-written text fields.
 */

/** True when any AmneziaWG 2.0 parameter carries a value. */
internal fun WireGuardFormInput.hasAwg20(): Boolean =
    listOf(jc, jmin, jmax, s1, s2, s3, s4, h1, h2, h3, h4).any { it.isNotBlank() }

/** True when any AmneziaWG 3.0 parameter carries a value. */
internal fun WireGuardFormInput.hasAwg30(): Boolean =
    listOf(
        i1,
        i2,
        i3,
        i4,
        i5,
        headerProtectionKey,
        contentPaddingAddition,
        rekeyAfterTime,
        rekeyTimeout,
        rejectAfterTime,
        keepaliveTimeout,
        maxHandshakeAttempts,
    ).any { it.isNotBlank() }

/**
 * Sets one obfuscation field by name.
 *
 * A `when` rather than reflection, which Kotlin/Native does not have: 29
 * copy-lambdas at the call sites would be worse to read than this is.
 */
@Suppress("CyclomaticComplexMethod")
internal fun WireGuardFormInput.setAwgField(
    field: WgField,
    value: String,
): WireGuardFormInput =
    when (field) {
        WgField.JC -> copy(jc = value)
        WgField.JMIN -> copy(jmin = value)
        WgField.JMAX -> copy(jmax = value)
        WgField.S1 -> copy(s1 = value)
        WgField.S2 -> copy(s2 = value)
        WgField.S3 -> copy(s3 = value)
        WgField.S4 -> copy(s4 = value)
        WgField.H1 -> copy(h1 = value)
        WgField.H2 -> copy(h2 = value)
        WgField.H3 -> copy(h3 = value)
        WgField.H4 -> copy(h4 = value)
        WgField.I1 -> copy(i1 = value)
        WgField.I2 -> copy(i2 = value)
        WgField.I3 -> copy(i3 = value)
        WgField.I4 -> copy(i4 = value)
        WgField.I5 -> copy(i5 = value)
        WgField.HEADER_PROTECTION_KEY -> copy(headerProtectionKey = value)
        WgField.CONTENT_PADDING_ADDITION -> copy(contentPaddingAddition = value)
        WgField.REKEY_AFTER_TIME -> copy(rekeyAfterTime = value)
        WgField.REKEY_TIMEOUT -> copy(rekeyTimeout = value)
        WgField.REJECT_AFTER_TIME -> copy(rejectAfterTime = value)
        WgField.KEEPALIVE_TIMEOUT -> copy(keepaliveTimeout = value)
        WgField.MAX_HANDSHAKE_ATTEMPTS -> copy(maxHandshakeAttempts = value)
        WgField.PHOBOS_KEY -> copy(phobosKey = value)
        WgField.PHOBOS_MAX_DUMMY -> copy(phobosMaxDummy = value)
        WgField.PHOBOS_OBFUSCATE_BYTES -> copy(phobosObfuscateBytes = value)
        WgField.PHOBOS_MEDIA_PT -> copy(phobosMediaPt = value)
        WgField.PHOBOS_MEDIA_SSRC -> copy(phobosMediaSsrc = value)
        WgField.PHOBOS_MEDIA_CLOCK -> copy(phobosMediaClock = value)
        WgField.OUTER_SERVER -> copy(outerServer = value)
        WgField.NAME,
        WgField.SERVER_ADDRESS,
        WgField.PORT,
        WgField.PRIVATE_KEY,
        WgField.PEER_PUBLIC_KEY,
        WgField.PRESHARED_KEY,
        WgField.TUNNEL_ADDRESS,
        WgField.MTU,
        WgField.KEEPALIVE,
        -> this
    }

/** Reads one obfuscation field by name; the mirror of [setAwgField]. */
@Suppress("CyclomaticComplexMethod")
internal fun WireGuardFormInput.awgField(field: WgField): String =
    when (field) {
        WgField.JC -> jc
        WgField.JMIN -> jmin
        WgField.JMAX -> jmax
        WgField.S1 -> s1
        WgField.S2 -> s2
        WgField.S3 -> s3
        WgField.S4 -> s4
        WgField.H1 -> h1
        WgField.H2 -> h2
        WgField.H3 -> h3
        WgField.H4 -> h4
        WgField.I1 -> i1
        WgField.I2 -> i2
        WgField.I3 -> i3
        WgField.I4 -> i4
        WgField.I5 -> i5
        WgField.HEADER_PROTECTION_KEY -> headerProtectionKey
        WgField.CONTENT_PADDING_ADDITION -> contentPaddingAddition
        WgField.REKEY_AFTER_TIME -> rekeyAfterTime
        WgField.REKEY_TIMEOUT -> rekeyTimeout
        WgField.REJECT_AFTER_TIME -> rejectAfterTime
        WgField.KEEPALIVE_TIMEOUT -> keepaliveTimeout
        WgField.MAX_HANDSHAKE_ATTEMPTS -> maxHandshakeAttempts
        WgField.PHOBOS_KEY -> phobosKey
        WgField.PHOBOS_MAX_DUMMY -> phobosMaxDummy
        WgField.PHOBOS_OBFUSCATE_BYTES -> phobosObfuscateBytes
        WgField.PHOBOS_MEDIA_PT -> phobosMediaPt
        WgField.PHOBOS_MEDIA_SSRC -> phobosMediaSsrc
        WgField.PHOBOS_MEDIA_CLOCK -> phobosMediaClock
        WgField.OUTER_SERVER -> outerServer
        WgField.NAME -> name
        WgField.SERVER_ADDRESS -> serverAddress
        WgField.PORT -> port
        WgField.PRIVATE_KEY -> privateKey
        WgField.PEER_PUBLIC_KEY -> peerPublicKey
        WgField.PRESHARED_KEY -> presharedKey
        WgField.TUNNEL_ADDRESS -> tunnelAddress
        WgField.MTU -> mtu
        WgField.KEEPALIVE -> keepalive
    }
