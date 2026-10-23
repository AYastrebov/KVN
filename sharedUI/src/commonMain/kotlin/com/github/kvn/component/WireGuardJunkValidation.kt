package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig

// The AmneziaWG size bounds, as field errors.
//
// In their own file, apart from the form's own rules, because they are not
// this form's judgement: every one is a refusal at shoes' config load, read
// off the engine's own checks, with the constants and the arithmetic on
// AmneziaWgConfig where the other engine facts live. The form only decides
// where to say so.
//
// Why they block Save rather than warning the way `fragmentationHint` does:
// a fragmenting MTU is a property of the path, which only the operator
// knows, while these are values shoes will not load at all.

/** The fields the junk rules below read; `obfuscationErrors` gates on them. */
internal val JUNK_INPUTS = setOf(WgField.JC, WgField.JMIN, WgField.JMAX, WgField.S4)

/**
 * Why [value] is not a size shoes will take, or null.
 *
 * Both halves are refusals at config load rather than preferences, which is
 * why they block Save: a value past 16 bits fails to deserialize and takes
 * the whole config down, and `Jc` past the kernel module's ceiling is
 * rejected by name. Catching them here turns a tunnel that never starts
 * into a message at the field.
 */
internal fun sizeError(
    value: String,
    ceiling: Int,
): String? {
    if (value.isBlank()) return null
    val size = value.trim().toIntOrNull()
    return when {
        size == null || size < 0 -> "Must be a whole number"
        size > ceiling -> "0-$ceiling"
        else -> null
    }
}

/** How large this field may be. Only `Jc` has a ceiling of its own. */
internal fun ceilingFor(field: WgField): Int =
    if (field == WgField.JC) AmneziaWgConfig.MAX_JUNK_COUNT else AmneziaWgConfig.MAX_OBFUSCATION_SIZE

/**
 * The two junk-packet rules shoes enforces, as field errors.
 *
 * Both are gated on `Jc` being above zero, exactly as shoes gates them:
 * with junk off, neither `Jmin` nor `Jmax` is ever read, and a config whose
 * junk sizes are nonsense but unused loads and runs. A blank box is the
 * zero it will be written as.
 */
internal fun WireGuardFormInput.junkErrors(): Map<WgField, String> =
    buildMap {
        if ((jc.trim().toIntOrNull() ?: 0) <= 0) return@buildMap

        val min = jmin.trim().toIntOrNull() ?: 0
        val max = jmax.trim().toIntOrNull() ?: 0
        // Upstream does not check this and underflows computing `max - min`;
        // shoes refuses it, because junk of a fixed size is not junk.
        if (min > max) put(WgField.JMIN, "Must not exceed Jmax")

        val mtuValue = effectiveMtu() ?: return@buildMap
        val ceiling = AmneziaWgConfig.largestJunkPacket(mtuValue, s4.trim().toIntOrNull() ?: 0)
        if (max > ceiling) put(WgField.JMAX, "At most $ceiling at this MTU and S4")
    }

/**
 * The MTU this input will be written with: the box, or the default a blank
 * one becomes, and null for a box holding something that is not a size.
 */
internal fun WireGuardFormInput.effectiveMtu(): Int? =
    (if (mtu.isBlank()) DEFAULT_WG_MTU else mtu.trim().toIntOrNull())?.takeIf { it > 0 }
