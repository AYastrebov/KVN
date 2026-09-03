package com.github.kvn.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.github.kvn.engine.LatencyResult
import com.github.kvn.theme.AppTheme

/**
 * Renders a tunnel-ping result inline after the exit country:
 *
 *   🇩🇰 Denmark · 38 ms
 *
 * A placeholder rather than an empty string while measuring or after a failed
 * probe, so the row keeps its shape. Pure, so the shape is testable.
 *
 * [afterLabel] says whether anything precedes it on the line. The middot is a
 * separator, so it is only earned when there are two things to separate — with
 * the country still unresolved the line would otherwise open on a stray dot.
 *
 * Unpadded: this used to be a full-width row under the traffic rates, where a
 * fixed width kept that block from shifting. Sharing a line there is nothing to
 * align to, and the padding read as a gap.
 */
internal fun formatPingLine(
    result: LatencyResult,
    afterLabel: Boolean = true,
): String {
    val value =
        when (result) {
            is LatencyResult.Healthy -> result.latencyMs.toString()
            is LatencyResult.Dead -> "—"
            LatencyResult.Measuring, LatencyResult.NotMeasured -> "…"
        }
    return if (afterLabel) "· $value ms" else "$value ms"
}

/**
 * Proportional with tabular figures — the body face, not a monospace one.
 * Monospace only ever held the width steady between values of the same digit
 * count (62 → 88); tabular digits do that much in the reading face, and a
 * change in digit count (62 → 100) reflows the centred row either way.
 *
 * Dimmer than the country it trails, so the line still reads as a place first.
 */
@Composable
fun PingLine(
    result: LatencyResult,
    modifier: Modifier = Modifier,
    afterLabel: Boolean = true,
) {
    Text(
        text = formatPingLine(result, afterLabel),
        style = AppTheme.type.readoutSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}
