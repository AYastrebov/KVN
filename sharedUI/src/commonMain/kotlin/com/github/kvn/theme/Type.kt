package com.github.kvn.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The app's type scale.
 *
 * KVN reads as an instrument: a tunnel's state, its throughput, its exit
 * address. The scale is built for that — a decisive jump between ranks so the
 * phase label, the clock and the telemetry are three obviously different
 * voices, and tabular figures wherever a number changes in place.
 *
 * The families are the platform defaults. Everything else here is deliberate,
 * so bundling a real display face later is a change to [DisplayFamily] alone —
 * see `composeResources/font/`.
 */
private val DisplayFamily = FontFamily.Default
private val TextFamily = FontFamily.Default

/**
 * Digits that hold their box as they change.
 *
 * Without this the clock's `1` is narrower than its `8`, so a running timer
 * shivers, and a right-aligned rate column does not line up with the one under
 * it. It is what lets the read-out drop monospace: the alignment monospace was
 * bought for, at proportional widths — the traffic row measured 200 dp in Roboto
 * Mono and 132 dp here, and that difference is width the server pane gets back
 * on a landscape phone.
 */
private const val TABULAR_FIGURES = "tnum"

/**
 * Roles beyond Material's, for the things it has no name for: an eyebrow label,
 * a value read at a glance, a log.
 *
 * Provided through [LocalExtendedTypography] so they theme like any other token
 * rather than being assembled inline at each call site.
 */
@Immutable
data class ExtendedTypography(
    /** Small, spaced, uppercase — the caption above a value ("ACTIVE NODE"). */
    val eyebrow: TextStyle,
    /** The connection clock: the largest number on the screen. */
    val clock: TextStyle,
    /** A read-out value — exit IP, throughput. Tabular, one rank under the clock. */
    val readout: TextStyle,
    /** The supporting line of a read-out: country, cumulative totals. */
    val readoutSmall: TextStyle,
    /** Engine log and anything else that is genuinely character-gridded. */
    val code: TextStyle,
)

val LocalExtendedTypography =
    staticCompositionLocalOf {
        ExtendedTypography(
            eyebrow = TextStyle.Default,
            clock = TextStyle.Default,
            readout = TextStyle.Default,
            readoutSmall = TextStyle.Default,
            code = TextStyle.Default,
        )
    }

internal val AppTypography =
    Typography(
        // The phase label. Big, tight and confident — it is the first thing read
        // on the screen and the only word at this rank.
        headlineLarge =
            TextStyle(
                fontFamily = DisplayFamily,
                fontSize = 34.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.8).sp,
            ),
        headlineSmall =
            TextStyle(
                fontFamily = DisplayFamily,
                fontSize = 22.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.3).sp,
            ),
        // Panel and screen headers.
        titleLarge =
            TextStyle(
                fontFamily = DisplayFamily,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
            ),
        titleMedium =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        bodyLarge =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 16.sp,
                lineHeight = 22.sp,
            ),
        bodyMedium =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        bodySmall =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            ),
        labelLarge =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
            ),
        labelSmall =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.6.sp,
            ),
    )

internal val AppExtendedTypography =
    ExtendedTypography(
        eyebrow =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            ),
        // 28 rather than 30: the clock and the tunnel ping share a line, and
        // that line is the widest thing in the read-out — every sp of it is
        // width the status pane has to reserve, and on a landscape phone that
        // reservation comes out of the server pane.
        clock =
            TextStyle(
                fontFamily = DisplayFamily,
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.sp,
                fontFeatureSettings = TABULAR_FIGURES,
            ),
        readout =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = TABULAR_FIGURES,
            ),
        readoutSmall =
            TextStyle(
                fontFamily = TextFamily,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontFeatureSettings = TABULAR_FIGURES,
            ),
        code =
            TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            ),
    )
