package com.github.kvn.component

import com.github.kvn.engine.PhobosObfuscation

/*
 * The tunnel form's Phobos fields: a WireGuard server behind a Phobos
 * obfuscator is the same tunnel with one more section, so it is a section
 * of the WireGuard form rather than a protocol of its own.
 */

private const val MAX_DUMMY = 1024L
private const val U32_MAX = 0xFFFF_FFFFL
private const val MEDIA_PT_MAX = 127L
private const val MEDIA_CLOCK_MAX = 1000L

/** True when any Phobos field carries a value, so the section opens on it. */
internal fun WireGuardFormInput.hasPhobos(): Boolean =
    phobosKey.isNotBlank() ||
        phobosMasking != PhobosObfuscation.Masking.AUTO ||
        phobosNumbers().any { (_, value) -> value.isNotBlank() }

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
 * the Phobos frame when there is one, AmneziaWG's S4 padding otherwise
 * (the two cannot be combined). Null when S4 is not a number yet.
 */
internal fun WireGuardFormInput.extraWireBytes(): Int? =
    if (phobosKey.isNotBlank()) {
        phobosMasking.frameBytes
    } else {
        (if (s4.isBlank()) 0 else s4.trim().toIntOrNull())?.takeIf { it >= 0 }
    }

/** Field errors for the Phobos section, merged into [validate]'s. */
internal fun WireGuardFormInput.phobosErrors(): Map<WgField, String> =
    buildMap {
        phobosNumbers().forEach { (field, value) ->
            val ceiling = PHOBOS_CEILINGS.getValue(field)
            val number = value.longOrNull()
            if (value.isNotBlank() && (number == null || number !in 0..ceiling)) put(field, "0-$ceiling")
        }
        when {
            phobosKey.isBlank() && hasPhobos() -> put(WgField.PHOBOS_KEY, "Required with the other Phobos values")
            // A Phobos server forwards to kernel WireGuard, whose decoder
            // needs WireGuard's own message types; shoes refuses the pair.
            phobosKey.isNotBlank() && (hasAwg20() || hasAwg30() || randomTrailers || disableCookies) ->
                put(WgField.PHOBOS_KEY, "Phobos runs plain WireGuard - clear the AmneziaWG values")
        }
    }

private fun WireGuardFormInput.phobosNumbers(): List<Pair<WgField, String>> =
    listOf(
        WgField.PHOBOS_MAX_DUMMY to phobosMaxDummy,
        WgField.PHOBOS_OBFUSCATE_BYTES to phobosObfuscateBytes,
        WgField.PHOBOS_MEDIA_PT to phobosMediaPt,
        WgField.PHOBOS_MEDIA_SSRC to phobosMediaSsrc,
        WgField.PHOBOS_MEDIA_CLOCK to phobosMediaClock,
    )

/** The reference's ranges (`config.c`), which shoes enforces at load time. */
private val PHOBOS_CEILINGS =
    mapOf(
        WgField.PHOBOS_MAX_DUMMY to MAX_DUMMY,
        WgField.PHOBOS_OBFUSCATE_BYTES to U32_MAX,
        WgField.PHOBOS_MEDIA_PT to MEDIA_PT_MAX,
        WgField.PHOBOS_MEDIA_SSRC to U32_MAX,
        WgField.PHOBOS_MEDIA_CLOCK to MEDIA_CLOCK_MAX,
    )

private fun String.longOrNull(): Long? = trim().toLongOrNull()
