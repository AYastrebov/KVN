package com.github.kvn.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import com.github.kvn.engine.formatBytesPadded
import com.github.kvn.engine.formatRatePadded

/**
 * A single-direction traffic line: arrow, instantaneous rate, dot separator,
 * cumulative total. Monospace + dimmed onSurfaceVariant so it sits below
 * timer/IP/country in visual weight.
 *
 *   ↑   23 KB/s ·  12.4 MB
 *   ↓ 1.4 MB/s ·  287 MB
 *
 * Both numeric fields are right-padded to a fixed character width so the row
 * doesn't shift horizontally as values change (monospace makes char-count
 * equal pixel-width).
 */
@Composable
fun TrafficLine(
    direction: TrafficDirection,
    rateBytesPerSec: Long,
    cumulativeBytes: Long,
    modifier: Modifier = Modifier,
) {
    Text(
        text = "${direction.symbol} ${formatRatePadded(rateBytesPerSec)} · ${formatBytesPadded(cumulativeBytes)}",
        style = MaterialTheme.typography.bodyMedium,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}
