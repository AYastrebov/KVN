package com.github.kvn.engine

import kotlin.math.ln
import kotlin.math.pow

/**
 * Format a byte count for display. SI decimal units (1 KB = 1000 B),
 * three significant figures, capped at TB. Negative input returns "0 B".
 *
 * Examples: 999 → "999 B", 1000 → "1.00 KB", 287000000 → "287 MB",
 *           1210000000 → "1.21 GB".
 */
fun formatBytes(bytes: Long): String = formatScaled(bytes, compact = false)

/** Same as [formatBytes] but with a `/s` suffix; used for instantaneous rate. */
fun formatRate(bytesPerSec: Long): String = "${formatScaled(bytesPerSec, compact = false)}/s"

/**
 * Compact variant for the Android notification body — drops the space and one
 * decimal. "287M", "1.2G", "23K".
 */
fun formatBytesCompact(bytes: Long): String = formatScaled(bytes, compact = true)

/** Compact rate. "23K/s", "1.4M/s". */
fun formatRateCompact(bytesPerSec: Long): String = "${formatScaled(bytesPerSec, compact = true)}/s"

/**
 * Right-padded variants for stable column widths in monospace UI. Max widths
 * (regular formatter, bounded at TB):
 *   - bytes: "999 B" → "12.4 KB" → "287 MB" → "1.21 GB" → "3.45 TB"  → 7 chars
 *   - rate:  "999 B/s" → "12.4 KB/s" → "1.21 GB/s"                    → 9 chars
 */
fun formatBytesPadded(bytes: Long): String = formatBytes(bytes).padStart(BYTES_PADDED_WIDTH)

fun formatRatePadded(bytesPerSec: Long): String = formatRate(bytesPerSec).padStart(RATE_PADDED_WIDTH)

private const val BYTES_PADDED_WIDTH = 7
private const val RATE_PADDED_WIDTH = 9

private val UNITS_REGULAR = listOf("B", "KB", "MB", "GB", "TB")
private val UNITS_COMPACT = listOf("B", "K", "M", "G", "T")
private const val SCALE = 1000.0

// Sig-fig brackets at three decimal positions: ≥100 → integer, [10, 100) → 1 dp, <10 → 2 dp.
private const val THREE_DIGITS_THRESHOLD = 100.0
private const val TWO_DIGITS_THRESHOLD = 10.0

// Multipliers for integer-mantissa decimal arithmetic (avoids non-portable %f).
private const val TWO_DECIMAL_MULT = 100
private const val ONE_DECIMAL_MULT = 10

private fun formatScaled(
    bytes: Long,
    compact: Boolean,
): String {
    if (bytes <= 0L) return if (compact) "0B" else "0 B"
    val exponent = (ln(bytes.toDouble()) / ln(SCALE)).toInt().coerceIn(0, UNITS_REGULAR.size - 1)
    val unit = if (compact) UNITS_COMPACT[exponent] else UNITS_REGULAR[exponent]
    val value = bytes / SCALE.pow(exponent)

    val text =
        when {
            exponent == 0 -> bytes.toString()
            compact && value >= TWO_DIGITS_THRESHOLD -> value.toLong().toString()
            compact -> formatOneDecimal(value)
            value >= THREE_DIGITS_THRESHOLD -> value.toLong().toString()
            value >= TWO_DIGITS_THRESHOLD -> formatOneDecimal(value)
            else -> formatTwoDecimals(value)
        }

    return if (compact) "$text$unit" else "$text $unit"
}

private fun formatTwoDecimals(value: Double): String {
    val hundredths = (value * TWO_DECIMAL_MULT).toLong()
    val whole = hundredths / TWO_DECIMAL_MULT
    val frac = (hundredths % TWO_DECIMAL_MULT).toInt().toString().padStart(2, '0')
    return "$whole.$frac"
}

private fun formatOneDecimal(value: Double): String {
    val tenths = (value * ONE_DECIMAL_MULT).toLong()
    val whole = tenths / ONE_DECIMAL_MULT
    val frac = (tenths % ONE_DECIMAL_MULT).toInt().toString()
    return "$whole.$frac"
}
