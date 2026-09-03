// A colour literal is its own name: `0xFFE85D24` says what `BRAND_ORANGE_HEX`
// would only promise, and a palette is the one place where naming each number
// adds a layer without adding meaning. Suppressed here rather than absorbed
// into the detekt baseline so the decision is visible where the colours are.
@file:Suppress("MagicNumber")

package com.github.kvn.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The colours Material's roles have no name for.
 *
 * KVN's identity is orange, and its one piece of good news — a tunnel that is
 * up — is green. Neither is a Material role: `primary` is the scheme's blue,
 * and painting the brand into `primary` would tint every selected control,
 * every focused field and every text button orange, which is exactly the
 * one-accent-on-everything look the accent is meant to escape. They live here
 * instead, and the rule for using them is scarcity: [accent] marks the one
 * action a screen is *for*, [live] marks a live tunnel, and nothing else takes
 * either.
 *
 * Every value is a light/dark pair. The single fixed colours these replaced
 * were tuned against the light theme and stayed put in the dark one.
 */
@Immutable
data class BrandColors(
    /** The brand orange: the add button, the power button at rest, active toggles. */
    val accent: Color,
    /** Its lit edge, for the power button's gradient. */
    val accentBright: Color,
    /** The same hue at glow strength, for the button's halo and the page wash. */
    val accentGlow: Color,
    /** Tunnel up. Only ever the tunnel. */
    val live: Color,
    val liveBright: Color,
    val liveGlow: Color,
    /** The power button when there is nothing to connect to. */
    val idle: Color,
    val idleBright: Color,
    /** A raised panel — the server pane, the sheet — against the page. */
    val panel: Color,
    /** Its hairline. What actually makes the panel read as a plane rather than a shadow. */
    val panelBorder: Color,
    /** A row that is the selected one. */
    val selectedRow: Color,
    /**
     * Latency verdicts, four ranks. Always paired with the value itself, so
     * colour is never the only thing carrying the reading.
     */
    val latencyFast: Color,
    val latencyGood: Color,
    val latencySlow: Color,
    val latencyBad: Color,
)

/**
 * Light: the accent at full strength on near-white, panels lifted to pure white
 * so they sit *above* the page rather than being tinted into it.
 */
internal val LightBrandColors =
    BrandColors(
        accent = Color(0xFFE85D24),
        accentBright = Color(0xFFFF9B6B),
        accentGlow = Color(0x33FF6B35),
        live = Color(0xFF1E9E45),
        liveBright = Color(0xFF6ED98A),
        liveGlow = Color(0x3334C759),
        idle = Color(0xFFBDBDBD),
        idleBright = Color(0xFFE8E8E8),
        panel = Color(0xFFFFFFFF),
        panelBorder = Color(0x14000000),
        selectedRow = Color(0x14E85D24),
        latencyFast = Color(0xFF1E9E45),
        latencyGood = Color(0xFFB08900),
        latencySlow = Color(0xFFC46A00),
        latencyBad = Color(0xFFC62828),
    )

/**
 * Dark: the same hues lifted in luminance so they clear a dark ground at the
 * contrast the light values reach on a pale one, and the panel raised *above*
 * the background rather than sunk below it.
 */
internal val DarkBrandColors =
    BrandColors(
        accent = Color(0xFFFF8A5C),
        accentBright = Color(0xFFFFB08C),
        accentGlow = Color(0x40FF6B35),
        live = Color(0xFF4ADE80),
        liveBright = Color(0xFF86EFAC),
        liveGlow = Color(0x4034C759),
        idle = Color(0xFF6B6F70),
        idleBright = Color(0xFF8A9092),
        panel = Color(0xFF23272A),
        panelBorder = Color(0x1FFFFFFF),
        selectedRow = Color(0x24FF8A5C),
        latencyFast = Color(0xFF4ADE80),
        latencyGood = Color(0xFFE8C55C),
        latencySlow = Color(0xFFF0A45C),
        latencyBad = Color(0xFFFF6B6B),
    )

val LocalBrandColors = staticCompositionLocalOf { LightBrandColors }
