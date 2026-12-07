package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.PhobosObfuscation
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.writeWireGuardConfig

/** Every field the tunnel form can flag, so errors can be shown at the field. */
internal enum class WgField {
    NAME,
    SERVER_ADDRESS,
    PORT,
    PRIVATE_KEY,
    PEER_PUBLIC_KEY,
    PRESHARED_KEY,
    TUNNEL_ADDRESS,
    MTU,
    KEEPALIVE,
    JC,
    JMIN,
    JMAX,
    S1,
    S2,
    S3,
    S4,
    H1,
    H2,
    H3,
    H4,
    I1,
    I2,
    I3,
    I4,
    I5,
    HEADER_PROTECTION_KEY,
    CONTENT_PADDING_ADDITION,
    REKEY_AFTER_TIME,
    REKEY_TIMEOUT,
    REJECT_AFTER_TIME,
    KEEPALIVE_TIMEOUT,
    MAX_HANDSHAKE_ATTEMPTS,
    PHOBOS_KEY,
    PHOBOS_MAX_DUMMY,
    PHOBOS_OBFUSCATE_BYTES,
    PHOBOS_MEDIA_PT,
    PHOBOS_MEDIA_SSRC,
    PHOBOS_MEDIA_CLOCK,
    OUTER_SERVER,
}

/**
 * The tunnel form's fields, held as typed by the user.
 *
 * Strings rather than Ints and nullables so a half-typed range is
 * representable: the user is mid-edit far more often than they are done, and
 * a model that cannot hold "205127846-" cannot show them what they typed.
 */
internal data class WireGuardFormInput(
    /**
     * Which of the two tunnel protocols the form is for, as the dropdown
     * shows it. It picks the sections, what is validated and what Save
     * writes: WireGuard carries the Phobos section, AmneziaWG its own three.
     * The other protocol's values stay in the input, so switching the
     * dropdown back and forth loses nothing, but they are never saved.
     */
    val protocol: FormProtocol = FormProtocol.AMNEZIAWG,
    val name: String = "",
    val serverAddress: String = "",
    val port: String = DEFAULT_WG_PORT.toString(),
    val privateKey: String = "",
    val peerPublicKey: String = "",
    val presharedKey: String = "",
    val tunnelAddress: String = "",
    val allowedIps: String = "0.0.0.0/0, ::/0",
    val mtu: String = DEFAULT_WG_MTU.toString(),
    val keepalive: String = "",
    val jc: String = "",
    val jmin: String = "",
    val jmax: String = "",
    val s1: String = "",
    val s2: String = "",
    val s3: String = "",
    val s4: String = "",
    val h1: String = "",
    val h2: String = "",
    val h3: String = "",
    val h4: String = "",
    val i1: String = "",
    val i2: String = "",
    val i3: String = "",
    val i4: String = "",
    val i5: String = "",
    val headerProtectionKey: String = "",
    val contentPaddingAddition: String = "",
    val rekeyAfterTime: String = "",
    val rekeyTimeout: String = "",
    val rejectAfterTime: String = "",
    val keepaliveTimeout: String = "",
    val maxHandshakeAttempts: String = "",
    val randomTrailers: Boolean = false,
    val disableCookies: Boolean = false,
    /** Blank is "no Phobos": the key is the one value every preset has. */
    val phobosKey: String = "",
    val phobosMasking: PhobosObfuscation.Masking = PhobosObfuscation.Masking.AUTO,
    val phobosMaxDummy: String = "",
    val phobosObfuscateBytes: String = "",
    val phobosMediaPt: String = "",
    val phobosMediaSsrc: String = "",
    val phobosMediaClock: String = "",
    /** The share link of the server the tunnel goes through. Blank is none. */
    val outerServer: String = "",
)

internal const val DEFAULT_WG_PORT = 51820
internal const val DEFAULT_WG_MTU = 1280

/** Seeds the form from a saved tunnel config; null for anything else. */
internal fun ServerConfig.toWireGuardInput(): WireGuardFormInput? =
    when (this) {
        is WireGuardConfig ->
            WireGuardFormInput(
                protocol = FormProtocol.WIREGUARD,
                serverAddress = host,
                port = port.toString(),
                privateKey = privateKey,
                peerPublicKey = peerPublicKey,
                presharedKey = presharedKey.orEmpty(),
                tunnelAddress = localAddresses.joinToString(", "),
                allowedIps = allowedIps.joinToString(", "),
                mtu = mtu.toString(),
                keepalive = persistentKeepalive?.toString().orEmpty(),
                outerServer = outer?.link.orEmpty(),
            ).withPhobos(phobos)
        is AmneziaWgConfig -> toInput()
        else -> null
    }

private fun AmneziaWgConfig.toInput(): WireGuardFormInput =
    WireGuardFormInput(
        protocol = FormProtocol.AMNEZIAWG,
        serverAddress = host,
        port = port.toString(),
        privateKey = privateKey,
        peerPublicKey = peerPublicKey,
        presharedKey = presharedKey.orEmpty(),
        tunnelAddress = localAddresses.joinToString(", "),
        allowedIps = allowedIps.joinToString(", "),
        mtu = mtu.toString(),
        keepalive = persistentKeepaliveInterval ?: persistentKeepalive?.toString().orEmpty(),
        jc = jc.blankIfZero(),
        jmin = jmin.blankIfZero(),
        jmax = jmax.blankIfZero(),
        s1 = s1.blankIfZero(),
        s2 = s2.blankIfZero(),
        s3 = s3.blankIfZero(),
        s4 = s4.blankIfZero(),
        h1 = h1.orEmpty(),
        h2 = h2.orEmpty(),
        h3 = h3.orEmpty(),
        h4 = h4.orEmpty(),
        i1 = i1.orEmpty(),
        i2 = i2.orEmpty(),
        i3 = i3.orEmpty(),
        i4 = i4.orEmpty(),
        i5 = i5.orEmpty(),
        headerProtectionKey = headerProtectionKey.orEmpty(),
        contentPaddingAddition = contentPaddingAddition.orEmpty(),
        rekeyAfterTime = rekeyAfterTime.orEmpty(),
        rekeyTimeout = rekeyTimeout.orEmpty(),
        rejectAfterTime = rejectAfterTime.orEmpty(),
        keepaliveTimeout = keepaliveTimeout.orEmpty(),
        maxHandshakeAttempts = maxHandshakeAttempts.orEmpty(),
        randomTrailers = randomTrailers,
        disableCookies = disableCookies,
        outerServer = outer?.link.orEmpty(),
    )

private fun Int.blankIfZero(): String = if (this == 0) "" else toString()

/**
 * Renders the input as the `.conf` text KVN stores.
 *
 * Always builds an [AmneziaWgConfig] and lets the writer decide: with every
 * obfuscation field at its default it emits no AmneziaWG keys, so the text
 * parses back as plain [WireGuardConfig]. Under WireGuard, a
 * [WireGuardConfig] is written instead, with the Phobos obfuscation when
 * there is a key, and whatever AmneziaWG values the input still holds are
 * left out.
 */
internal fun WireGuardFormInput.toConfText(): String =
    if (protocol == FormProtocol.WIREGUARD) {
        writeWireGuardConfig(toWireGuardConfig(toPhobosOrNull()))
    } else {
        toAmneziaConfText()
    }

private fun WireGuardFormInput.toAmneziaConfText(): String =
    writeWireGuardConfig(
        AmneziaWgConfig(
            privateKey = privateKey.trim(),
            peerPublicKey = peerPublicKey.trim(),
            presharedKey = presharedKey.blankToNull(),
            localAddresses = tunnelAddress.splitList(),
            allowedIps = allowedIps.splitList(),
            // A blank box is "unset", written by omission — not the 25 the model
            // defaults to, which would add a line the saved config never had.
            persistentKeepalive = keepalive.trim().toIntOrNull(),
            persistentKeepaliveInterval =
                keepalive.trim().takeIf { it.isNotBlank() && it.toIntOrNull() == null },
            mtu = mtu.trim().toIntOrNull() ?: DEFAULT_WG_MTU,
            jc = jc.toIntOrZero(),
            jmin = jmin.toIntOrZero(),
            jmax = jmax.toIntOrZero(),
            s1 = s1.toIntOrZero(),
            s2 = s2.toIntOrZero(),
            s3 = s3.toIntOrZero(),
            s4 = s4.toIntOrZero(),
            h1 = h1.blankToNull(),
            h2 = h2.blankToNull(),
            h3 = h3.blankToNull(),
            h4 = h4.blankToNull(),
            i1 = i1.blankToNull(),
            i2 = i2.blankToNull(),
            i3 = i3.blankToNull(),
            i4 = i4.blankToNull(),
            i5 = i5.blankToNull(),
            headerProtectionKey = headerProtectionKey.blankToNull(),
            contentPaddingAddition = contentPaddingAddition.blankToNull(),
            rekeyAfterTime = rekeyAfterTime.blankToNull(),
            rekeyTimeout = rekeyTimeout.blankToNull(),
            rejectAfterTime = rejectAfterTime.blankToNull(),
            keepaliveTimeout = keepaliveTimeout.blankToNull(),
            maxHandshakeAttempts = maxHandshakeAttempts.blankToNull(),
            randomTrailers = randomTrailers,
            disableCookies = disableCookies,
            outer = toOuterServerOrNull(),
            host = serverAddress.trim(),
            port = port.trim().toIntOrNull() ?: DEFAULT_WG_PORT,
        ),
    )

private fun WireGuardFormInput.toWireGuardConfig(phobos: PhobosObfuscation?): WireGuardConfig =
    WireGuardConfig(
        privateKey = privateKey.trim(),
        peerPublicKey = peerPublicKey.trim(),
        presharedKey = presharedKey.blankToNull(),
        localAddresses = tunnelAddress.splitList(),
        allowedIps = allowedIps.splitList(),
        persistentKeepalive = keepalive.trim().toIntOrNull(),
        mtu = mtu.trim().toIntOrNull() ?: DEFAULT_WG_MTU,
        phobos = phobos,
        outer = toOuterServerOrNull(),
        host = serverAddress.trim(),
        port = port.trim().toIntOrNull() ?: DEFAULT_WG_PORT,
    )

private fun String.splitList(): List<String> = split(',').map { it.trim() }.filter { it.isNotEmpty() }

private fun String.toIntOrZero(): Int = trim().toIntOrNull() ?: 0

private fun String.blankToNull(): String? = trim().ifBlank { null }
