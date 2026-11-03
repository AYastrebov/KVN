package com.github.kvn.component

import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.percentEncode

/** The SSTP fields whose value SstpConfig would refuse, for the form to mark. */
internal enum class SstpField { USERNAME, PASSWORD, SNI, PIN, SECRET, HOME_NETWORK }

/**
 * Which SSTP fields hold something [SstpConfig] refuses. An empty field is
 * not marked: Save stays off for it, and red on a form just opened says
 * nothing useful.
 */
internal fun FormInput.sstpInvalidFields(): Set<SstpField> =
    buildSet {
        if (username.isNotEmpty() && !sstpCredentialFits(username, SstpConfig::isValidUsername)) {
            add(SstpField.USERNAME)
        }
        if (password.isNotEmpty() && !sstpCredentialFits(password, SstpConfig::isValidPassword)) {
            add(SstpField.PASSWORD)
        }
        if (sni.isNotBlank() && !SstpConfig.isServerName(sni.trim())) add(SstpField.SNI)
        if (!pinsFromField().all(SstpConfig::isValidPin)) add(SstpField.PIN)
        // The field, not what is taken out of it: `https://<host>/?` was meant
        // as a secret, and an empty one would be left out of the link unmarked.
        if (camouflageSecret.isNotBlank() && !SstpConfig.isValidCamouflageSecret(secretFromField())) {
            add(SstpField.SECRET)
        }
        if (homeNetworkInvalid()) add(SstpField.HOME_NETWORK)
    }

/** [valid], and short enough for PAP when PAP is on. */
private fun FormInput.sstpCredentialFits(
    credential: String,
    valid: (String) -> Boolean,
) = valid(credential) && (!allowPap || SstpConfig.fitsPap(credential))

// As the parser reads them: a token that normalises to nothing stays, so
// the field is marked and Save held rather than the pin dropped. Shared by
// SSTP and OpenConnect, whose pin and secret fields are the same.
internal fun FormInput.pinsFromField() =
    certificatePin
        .split(',')
        .filter(String::isNotBlank)
        .map(SstpConfig::normalizePin)

// Pasting the whole `https://<host>/?<secret>` the router shows works too.
internal fun FormInput.secretFromField() = camouflageSecret.trim().substringAfter('?')

internal fun FormInput.sstpLink(tag: String): String {
    val pins = pinsFromField()
    val secret = secretFromField()
    val params =
        buildList {
            if (sni.isNotBlank()) add("sni" to percentEncode(sni.trim()))
            if (pins.isNotEmpty()) add("pin" to pins.joinToString(","))
            if (secret.isNotEmpty()) add("camouflage" to percentEncode(secret))
            if (allowPap) add("pap" to "1")
            homeNetworkParam()?.let(::add)
        }
    val query = if (params.isEmpty()) "" else "?${params.toQuery()}"
    // The credentials as typed or imported: a space at either end is part of
    // them to the server, and trimming one would fail every login with
    // nothing to show why — even on a save that only renamed the entry.
    return "sstp://${percentEncode(username)}:${percentEncode(password)}" +
        "@${host.trim()}:$port$query#$tag"
}
