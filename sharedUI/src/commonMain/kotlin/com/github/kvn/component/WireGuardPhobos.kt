package com.github.kvn.component

import com.github.kvn.engine.PhobosObfuscation

/*
 * The tunnel form's Phobos fields: a WireGuard server behind a Phobos
 * obfuscator is the same tunnel with one more section, so it is a section
 * of the WireGuard form rather than a protocol of its own.
 */

/** True when any Phobos field carries a value, so the section opens on it. */
internal fun WireGuardFormInput.hasPhobos(): Boolean =
    phobosKey.isNotBlank() ||
        phobosMasking != PhobosObfuscation.Masking.AUTO ||
        activePhobosNumbers().any { (_, value) -> value.isNotBlank() }

/** Seeds the Phobos fields from a saved config's obfuscation, if it has one. */
internal fun WireGuardFormInput.withPhobos(phobos: PhobosObfuscation?): WireGuardFormInput =
    if (phobos == null) {
        this
    } else {
        copy(
            phobosKey = phobos.key,
            phobosMasking = phobos.masking,
            phobosMaxDummy = phobos.maxDummy?.toString().orEmpty(),
            phobosObfuscateBytes = phobos.obfuscateBytes?.toString().orEmpty(),
            phobosMediaPt = phobos.mediaPt?.toString().orEmpty(),
            phobosMediaSsrc = phobos.mediaSsrc?.toString().orEmpty(),
            phobosMediaClock = phobos.mediaClock?.toString().orEmpty(),
        )
    }

/**
 * The obfuscation the input describes, or null for plain WireGuard. Only
 * called on input [validate] passed, so every number already fits. The RTP
 * values are kept only under MEDIA masking: the form hides them otherwise,
 * and a value nobody can see should not be saved.
 */
internal fun WireGuardFormInput.toPhobosOrNull(): PhobosObfuscation? =
    phobosKey.trim().takeIf { it.isNotEmpty() }?.let { key ->
        val media = phobosMasking == PhobosObfuscation.Masking.MEDIA
        PhobosObfuscation(
            key = key,
            masking = phobosMasking,
            maxDummy = phobosMaxDummy.longOrNull()?.toInt(),
            obfuscateBytes = phobosObfuscateBytes.longOrNull(),
            mediaPt = phobosMediaPt.longOrNull()?.toInt()?.takeIf { media },
            mediaSsrc = phobosMediaSsrc.longOrNull()?.takeIf { media },
            mediaClock = phobosMediaClock.longOrNull()?.toInt()?.takeIf { media },
        )
    }

/**
 * The bytes a full-size packet gains on the wire on top of WireGuard's own:
 * under WireGuard the Phobos frame when there is a key, under AmneziaWG the
 * S4 padding. Null when S4 is not a number yet.
 */
internal fun WireGuardFormInput.extraWireBytes(): Int? =
    if (protocol == FormProtocol.WIREGUARD) {
        if (phobosKey.isNotBlank()) phobosMasking.frameBytes else 0
    } else {
        (if (s4.isBlank()) 0 else s4.trim().toIntOrNull())?.takeIf { it >= 0 }
    }

/** Field errors for the Phobos section, merged into [validate]'s. */
internal fun WireGuardFormInput.phobosErrors(): Map<WgField, String> =
    buildMap {
        activePhobosNumbers().forEach { (field, value) ->
            val range = PHOBOS_RANGES.getValue(field)
            val number = value.longOrNull()
            if (value.isNotBlank() && (number == null || number !in range)) put(field, "${range.first}-${range.last}")
        }
        when {
            phobosKey.isBlank() && hasPhobos() -> put(WgField.PHOBOS_KEY, "Required with the other Phobos values")
            phobosKey.isNotBlank() && !PhobosObfuscation.isValidKey(phobosKey) ->
                put(WgField.PHOBOS_KEY, "At most ${PhobosObfuscation.MAX_KEY_BYTES} bytes, without #")
        }
    }

/**
 * The number fields the form shows: the RTP ones only under MEDIA masking.
 * The same list decides what is validated and what counts as "has Phobos",
 * so a value hidden by switching masking can neither block Save with an
 * error nobody can see nor demand a key for a value that will not be saved.
 */
internal fun WireGuardFormInput.activePhobosNumbers(): List<Pair<WgField, String>> =
    buildList {
        add(WgField.PHOBOS_MAX_DUMMY to phobosMaxDummy)
        add(WgField.PHOBOS_OBFUSCATE_BYTES to phobosObfuscateBytes)
        if (phobosMasking == PhobosObfuscation.Masking.MEDIA) {
            add(WgField.PHOBOS_MEDIA_PT to phobosMediaPt)
            add(WgField.PHOBOS_MEDIA_SSRC to phobosMediaSsrc)
            add(WgField.PHOBOS_MEDIA_CLOCK to phobosMediaClock)
        }
    }

/** The ranges shoes enforces at load time, from [PhobosObfuscation]. */
private val PHOBOS_RANGES =
    mapOf(
        WgField.PHOBOS_MAX_DUMMY to PhobosObfuscation.MAX_DUMMY,
        WgField.PHOBOS_OBFUSCATE_BYTES to PhobosObfuscation.OBFUSCATE_BYTES,
        WgField.PHOBOS_MEDIA_PT to PhobosObfuscation.MEDIA_PT,
        WgField.PHOBOS_MEDIA_SSRC to PhobosObfuscation.U32,
        WgField.PHOBOS_MEDIA_CLOCK to PhobosObfuscation.MEDIA_CLOCK,
    )

private fun String.longOrNull(): Long? = trim().toLongOrNull()
