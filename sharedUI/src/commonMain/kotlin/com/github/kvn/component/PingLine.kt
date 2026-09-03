package com.github.kvn.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.github.kvn.engine.LatencyResult
import com.github.kvn.theme.AppTheme

/**
 * Renders a tunnel-ping result inline after the connection timer:
 *
 *   00:02:13 · 38 ms
 *
 * A placeholder rather than an empty string while measuring or after a failed
 * probe, so the row keeps its shape. Pure, so the shape is testable.
 *
 * The leading middot is what ties the value to the clock now that the two no
 * longer share a typeface. It replaced a `⌁` glyph, which rendered
 * inconsistently at this size and read as noise.
 *
 * Unpadded: this used to be a full-width row under the traffic rates, where a
 * fixed width kept that block from shifting. Sharing a line with the timer
 * there is nothing to align to, and the padding read as a gap.
 */
internal fun formatPingLine(result: LatencyResult): String {
    val value =
        when (result) {
            is LatencyResult.Healthy -> result.latencyMs.toString()
            is LatencyResult.Dead -> "—"
            LatencyResult.Measuring, LatencyResult.NotMeasured -> "…"
        }
    return "· $value ms"
}

/**
 * Proportional — the body face, not the clock's monospace. Monospace only ever
 * held the width steady between values of the same digit count (62 → 88); a
 * change in digit count (62 → 100) reflows the centred row either way, so it
 * was buying very little and read as cramped beside the much larger clock.
 *
 * Dimmer and a size down from the timer it trails, so the clock stays the
 * primary reading on the line.
 */
@Composable
fun PingLine(
    result: LatencyResult,
    modifier: Modifier = Modifier,
) {
    Text(
        text = formatPingLine(result),
        style = AppTheme.type.readoutSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}
