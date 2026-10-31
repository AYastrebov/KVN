package com.github.kvn.component

import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.percentEncode

/** The SSTP fields whose value SstpConfig would refuse, for the form to mark. */
internal enum class SstpField { USERNAME, PASSWORD, SNI, PIN, SECRET }

/**
 * Which SSTP fields hold something [SstpConfig] refuses. An empty field is
 * not marked: Save stays off for it, and red on a form just opened says
 * nothing useful.
 */
internal fun FormInput.sstpInvalidFields(): Set<SstpField> =
    buildSet {
        val user = username.trim()
        if (user.isNotEmpty() && !sstpCredentialFits(user, SstpConfig::isValidUsername)) add(SstpField.USERNAME)
        if (password.isNotEmpty() && !sstpCredentialFits(password, SstpConfig::isValidPassword)) {
            add(SstpField.PASSWORD)
        }
        if (sni.isNotBlank() && !SstpConfig.isServerName(sni.trim())) add(SstpField.SNI)
        if (!sstpPins().all(SstpConfig::isValidPin)) add(SstpField.PIN)
        if (sstpSecret().isNotEmpty() && !SstpConfig.isValidCamouflageSecret(sstpSecret())) add(SstpField.SECRET)
    }

/** [valid], and short enough for PAP when PAP is on. */
private fun FormInput.sstpCredentialFits(
    credential: String,
    valid: (String) -> Boolean,
) = valid(credential) && (!allowPap || SstpConfig.fitsPap(credential))

// As the parser reads them: a token that normalises to nothing stays, so
// the field is marked and Save held rather than the pin dropped.
private fun FormInput.sstpPins() =
    certificatePin
        .split(',')
        .filter(String::isNotBlank)
        .map(SstpConfig::normalizePin)

// Pasting the whole `https://<host>/?<secret>` the router shows works too.
private fun FormInput.sstpSecret() = camouflageSecret.trim().substringAfter('?')

internal fun FormInput.sstpLink(tag: String): String {
    val pins = sstpPins()
    val secret = sstpSecret()
    val params =
        buildList {
            if (sni.isNotBlank()) add("sni" to percentEncode(sni.trim()))
            if (pins.isNotEmpty()) add("pin" to pins.joinToString(","))
            if (secret.isNotEmpty()) add("camouflage" to percentEncode(secret))
            if (allowPap) add("pap" to "1")
        }
    val query = if (params.isEmpty()) "" else "?${params.toQuery()}"
    // The password as typed: SSTP servers take one with a space at either end,
    // and trimming it would fail every login with nothing to show why.
    return "sstp://${percentEncode(username.trim())}:${percentEncode(password)}" +
        "@${host.trim()}:$port$query#$tag"
}
