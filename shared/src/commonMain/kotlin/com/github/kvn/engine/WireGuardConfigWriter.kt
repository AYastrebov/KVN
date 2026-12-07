package com.github.kvn.engine

/**
 * Renders a tunnel config back to the INI text [parseWireGuardConfig] reads.
 *
 * The mirror of that parser, and the third place that has to honour the
 * write-by-omission rule, after the parser and [ShoesConfigGenerator]: an
 * unset field emits no line at all. shoes parses each optional value rather
 * than passing it through, and the empty string fails that parse and takes
 * the whole config down with it — not just the one field.
 *
 * The text is what KVN persists in `SavedConfig.shareLink` for these
 * protocols, so anything omitted here is lost.
 */
fun writeWireGuardConfig(config: ServerConfig): String =
    when (config) {
        is WireGuardConfig ->
            buildString {
                appendInterface(config.privateKey, config.localAddresses, config.mtu)
                appendLine()
                appendPeer(
                    peerPublicKey = config.peerPublicKey,
                    presharedKey = config.presharedKey,
                    endpoint = "${config.host}:${config.port}",
                    allowedIps = config.allowedIps,
                    keepalive = config.persistentKeepalive?.toString(),
                )
                appendOuterServer(config.outer)
                config.phobos?.let { appendPhobosInstance(it, "${config.host}:${config.port}") }
            }
        is AmneziaWgConfig ->
            buildString {
                appendInterface(config.privateKey, config.localAddresses, config.mtu)
                appendAmneziaKeys(config)
                appendLine()
                appendPeer(
                    peerPublicKey = config.peerPublicKey,
                    presharedKey = config.presharedKey,
                    endpoint = "${config.host}:${config.port}",
                    allowedIps = config.allowedIps,
                    // One `.conf` key, two model fields: the randomised range
                    // replaces the scalar rather than joining it.
                    keepalive =
                        config.persistentKeepaliveInterval?.takeIf { it.isNotBlank() }
                            ?: config.persistentKeepalive?.toString(),
                )
                appendOuterServer(config.outer)
            }
        else -> throw IllegalArgumentException("Not a tunnel config: ${config::class.simpleName}")
    }

private fun StringBuilder.appendInterface(
    privateKey: String,
    localAddresses: List<String>,
    mtu: Int,
) {
    appendLine("[Interface]")
    appendLine("PrivateKey = $privateKey")
    appendLine("Address = ${localAddresses.joinToString(", ")}")
    appendLine("MTU = $mtu")
}

/** The `[Peer]` section, identical for both tunnel protocols. */
private fun StringBuilder.appendPeer(
    peerPublicKey: String,
    presharedKey: String?,
    endpoint: String,
    allowedIps: List<String>,
    keepalive: String?,
) {
    appendLine("[Peer]")
    appendLine("PublicKey = $peerPublicKey")
    if (!presharedKey.isNullOrBlank()) appendLine("PresharedKey = $presharedKey")
    appendLine("Endpoint = $endpoint")
    appendLine("AllowedIPs = ${allowedIps.joinToString(", ")}")
    if (!keepalive.isNullOrBlank()) appendLine("PersistentKeepalive = $keepalive")
}

/** Part of `[Peer]`. Encoded, since a link holds the `=` and `#` this format gives a meaning of its own. */
private fun StringBuilder.appendOuterServer(outer: OuterServer?) {
    if (outer != null) appendLine("${OuterServer.CONF_KEY} = ${percentEncode(outer.link)}")
}

/**
 * The AmneziaWG parameters, each written only when it is set to something.
 *
 * A zero count or padding size means "off", exactly as an absent key does, so
 * both are written by omission — and a config where every one of them is off
 * is plain WireGuard, which is what lets one editor serve both protocols.
 */
private fun StringBuilder.appendAmneziaKeys(config: AmneziaWgConfig) {
    listOf(
        "Jc" to config.jc,
        "Jmin" to config.jmin,
        "Jmax" to config.jmax,
        "S1" to config.s1,
        "S2" to config.s2,
        "S3" to config.s3,
        "S4" to config.s4,
    ).forEach { (key, value) -> if (value != 0) appendLine("$key = $value") }

    listOf(
        "H1" to config.h1,
        "H2" to config.h2,
        "H3" to config.h3,
        "H4" to config.h4,
        "I1" to config.i1,
        "I2" to config.i2,
        "I3" to config.i3,
        "I4" to config.i4,
        "I5" to config.i5,
        "HeaderProtectionKey" to config.headerProtectionKey,
        "ContentPaddingAddition" to config.contentPaddingAddition,
        "RekeyAfterTime" to config.rekeyAfterTime,
        "RekeyTimeout" to config.rekeyTimeout,
        "RejectAfterTime" to config.rejectAfterTime,
        "KeepaliveTimeout" to config.keepaliveTimeout,
        "MaxHandshakeAttempts" to config.maxHandshakeAttempts,
    ).forEach { (key, value) -> if (!value.isNullOrBlank()) appendLine("$key = $value") }

    if (config.randomTrailers) appendLine("RandomTrailers = on")
    if (config.disableCookies) appendLine("DisableCookies = on")
}

/**
 * The Phobos obfuscator's settings, as the `[instance]` section of a Phobos
 * client `.conf`, so the text KVN stores is one the Phobos tools read too.
 * `target` repeats the endpoint: the reference client dials it, and points
 * WireGuard's `Endpoint` at its own loopback proxy instead.
 */
private fun StringBuilder.appendPhobosInstance(
    phobos: PhobosObfuscation,
    target: String,
) {
    appendLine()
    appendLine("[instance]")
    appendLine("target = $target")
    appendLine("key = ${phobos.key}")
    appendLine("masking = ${phobos.masking.name}")
    listOf(
        "max-dummy" to phobos.maxDummy,
        "obfuscate-bytes" to phobos.obfuscateBytes,
        "media-pt" to phobos.mediaPt,
        "media-ssrc" to phobos.mediaSsrc,
        "media-clock" to phobos.mediaClock,
    ).forEach { (key, value) -> if (value != null) appendLine("$key = $value") }
}
