package com.github.kvn.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import com.github.kvn.engine.LatencyResult

/** Wide enough for a five-digit value, so the row never shifts. */
private const val PING_PADDED_WIDTH = 5

/**
 * Renders a tunnel-ping result as the third line under the traffic rows:
 *
 *   ⌁    38 ms
 *
 * A placeholder rather than an empty line while measuring or after a failed
 * probe, so the block keeps its height. Pure, so the shape is testable.
 */
internal fun formatPingLine(result: LatencyResult): String {
    val value =
        when (result) {
            is LatencyResult.Healthy -> result.latencyMs.toString()
            is LatencyResult.Dead -> "—"
            LatencyResult.Measuring, LatencyResult.NotMeasured -> "…"
        }
    return "⌁ ${value.padStart(PING_PADDED_WIDTH)} ms"
}

/** Styled to match [TrafficLine], beneath which it sits. */
@Composable
fun PingLine(
    result: LatencyResult,
    modifier: Modifier = Modifier,
) {
    Text(
        text = formatPingLine(result),
        style = MaterialTheme.typography.bodyMedium,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}
