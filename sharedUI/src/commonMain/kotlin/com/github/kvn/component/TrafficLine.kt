package com.github.kvn.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.formatBytes
import com.github.kvn.engine.formatRate
import com.github.kvn.theme.AppTheme

/**
 * The widest string each formatter can produce, used to size its cell.
 *
 * Digits are tabular, so any two of them measure the same and only the unit
 * varies; `M` is the widest of B/KB/MB/GB/TB. Rate tops out at nine characters
 * and a cumulative total at seven — the brackets are documented on
 * `formatBytes`.
 */
private const val WIDEST_RATE = "0.00 MB/s"
private const val WIDEST_TOTAL = "0.00 MB"

/**
 * A single-direction traffic line: arrow, instantaneous rate, dot separator,
 * cumulative total.
 *
 *   ↑   23 KB/s · 12.4 MB
 *   ↓  1.4 MB/s ·  287 MB
 *
 * Each number sits in a cell measured for the widest value it could ever hold,
 * so the row keeps its width and the up row and the down row meet on the
 * middot. That used to be done by padding both strings to a fixed character
 * count and rendering the row in monospace, which aligned them at the cost of
 * the widest read-out in the app: 200 dp for a line whose longest real content
 * is about 130. On a landscape phone that difference came straight out of the
 * server pane beside it.
 *
 * Tabular figures do the rest — a rate ticking 9 → 10 → 11 KB/s does not
 * shiver, because every digit shares one advance width.
 */
@Composable
fun TrafficLine(
    direction: TrafficDirection,
    rateBytesPerSec: Long,
    cumulativeBytes: Long,
    modifier: Modifier = Modifier,
) {
    val style = AppTheme.type.readoutSmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text = direction.symbol, style = style, color = color)
        MeasuredValue(
            value = formatRate(rateBytesPerSec),
            widest = WIDEST_RATE,
            alignment = Alignment.CenterEnd,
            style = style,
            color = color,
        )
        Text(text = "·", style = style, color = color)
        MeasuredValue(
            value = formatBytes(cumulativeBytes),
            widest = WIDEST_TOTAL,
            alignment = Alignment.CenterStart,
            style = style,
            color = color,
        )
    }
}

/** A value in a cell held open by an invisible copy of the longest it can be. */
@Composable
private fun MeasuredValue(
    value: String,
    widest: String,
    alignment: Alignment,
    style: TextStyle,
    color: Color,
) {
    Box(contentAlignment = alignment) {
        // clearAndSetSemantics, not just alpha(0f): a transparent Text is still
        // in the semantics tree, so a screen reader would read the placeholder
        // and then the real value — every rate announced twice, once as a
        // number nobody is looking at.
        Text(
            text = widest,
            style = style,
            maxLines = 1,
            modifier = Modifier.alpha(0f).clearAndSetSemantics { },
        )
        Text(text = value, style = style, color = color, maxLines = 1)
    }
}
