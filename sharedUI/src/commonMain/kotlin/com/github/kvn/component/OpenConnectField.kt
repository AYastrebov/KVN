package com.github.kvn.component

import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.percentEncode

/** The OpenConnect fields whose value OpenConnectConfig would refuse, for the form to mark. */
internal enum class OpenConnectField { USERNAME, PASSWORD, SNI, PIN, SECRET, GROUP, PATH, HOME_NETWORK }

/**
 * Which OpenConnect fields hold something [OpenConnectConfig] refuses. As
 * for SSTP, an empty field is not marked: Save stays off for a missing
 * credential, and Group and Path are optional.
 */
internal fun FormInput.openConnectInvalidFields(): Set<OpenConnectField> =
    buildSet {
        if (username.isNotEmpty() && !OpenConnectConfig.isValidCredential(username)) add(OpenConnectField.USERNAME)
        if (password.isNotEmpty() && !OpenConnectConfig.isValidCredential(password)) add(OpenConnectField.PASSWORD)
        if (sni.isNotBlank() && !SstpConfig.isServerName(sni.trim())) add(OpenConnectField.SNI)
        if (!pinsFromField().all(SstpConfig::isValidPin)) add(OpenConnectField.PIN)
        if (camouflageSecret.isNotBlank() && !SstpConfig.isValidCamouflageSecret(secretFromField())) {
            add(OpenConnectField.SECRET)
        }
        addAll(optionalInvalidFields())
    }

/** The optional fields: the group, the path and the home network. */
private fun FormInput.optionalInvalidFields(): Set<OpenConnectField> =
    buildSet {
        if (ocGroup.isNotEmpty() && !OpenConnectConfig.isValidGroup(ocGroup)) add(OpenConnectField.GROUP)
        if (ocPath.isNotBlank() && !OpenConnectConfig.isValidPath(openConnectPath())) add(OpenConnectField.PATH)
        if (homeNetworkInvalid()) add(OpenConnectField.HOME_NETWORK)
    }

/** Blank is the default, `/`; a path typed without its leading `/` gets one. */
private fun FormInput.openConnectPath(): String {
    val path = ocPath.trim()
    return when {
        path.isEmpty() -> OpenConnectConfig.DEFAULT_PATH
        path.startsWith('/') -> path
        else -> "/$path"
    }
}

internal fun FormInput.openConnectLink(tag: String): String {
    val pins = pinsFromField()
    val secret = secretFromField()
    val params =
        buildList {
            // The group as typed: like the credentials, it is the server's
            // to compare, and a space at either end may be part of it.
            if (ocGroup.isNotEmpty()) add("group" to percentEncode(ocGroup))
            if (sni.isNotBlank()) add("sni" to percentEncode(sni.trim()))
            if (pins.isNotEmpty()) add("pin" to pins.joinToString(","))
            if (secret.isNotEmpty()) add("camouflage" to percentEncode(secret))
            homeNetworkParam()?.let(::add)
        }
    val query = if (params.isEmpty()) "" else "?${params.toQuery()}"
    // Each segment encoded, so an '@' in the path cannot be taken for the
    // one before the host; the parser decodes it back.
    val path =
        openConnectPath()
            .takeUnless { it == OpenConnectConfig.DEFAULT_PATH }
            ?.split('/')
            ?.joinToString("/") { percentEncode(it) }
            .orEmpty()
    return "openconnect://${percentEncode(username)}:${percentEncode(password)}" +
        "@${host.trim()}:$port$path$query#$tag"
}
