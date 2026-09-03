package com.github.kvn.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.LatencyResult
import com.github.kvn.theme.AppTheme
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.server_unreachable
import org.jetbrains.compose.resources.stringResource

private const val FAST_THRESHOLD_MS = 100L
private const val GOOD_THRESHOLD_MS = 300L
private const val SLOW_THRESHOLD_MS = 800L

/**
 * The widest reading the badge can hold, used to reserve its cell.
 *
 * It used to reserve a flat 80 dp on every row, measured value or not — and in
 * the wide pane on a landscape phone that was 80 dp of a roughly 270 dp row
 * spent on an empty box, which is most of why a server's address had nowhere to
 * go. Sized from the text now, so the reserve is what the reading actually
 * needs and no more.
 */
private const val WIDEST_LATENCY = "999 ms"

/**
 * Trailing-edge latency indicator on each server row in the bottom-sheet list.
 * Fixed 80dp slot so card layout doesn't reflow as values arrive.
 */
@Composable
fun LatencyBadge(
    result: LatencyResult,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.CenterEnd,
    ) {
        // Holds the cell open so a row does not reflow when its measurement
        // lands, and so every row's edit button sits on the same column.
        // Cleared from the semantics tree as well as painted out: a
        // transparent row still reads, and every server would announce a
        // latency of 999 ms before its real one.
        DotAndValue(
            colour = Color.Transparent,
            value = WIDEST_LATENCY,
            modifier = Modifier.alpha(0f).clearAndSetSemantics { },
        )
        when (result) {
            is LatencyResult.Healthy ->
                DotAndValue(
                    colour = latencyColour(result.latencyMs),
                    value = "${result.latencyMs} ms",
                )
            LatencyResult.Measuring ->
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                )
            // Same dot-and-value shape as Healthy rather than an icon. A glyph
            // at icon size in error red, inline with the edit and delete
            // buttons, reads as a third — destructive — action; this is a
            // passive status with no tap behaviour of its own.
            is LatencyResult.Dead ->
                DotAndValue(
                    colour = AppTheme.brand.latencyBad,
                    value = "—",
                    description = stringResource(Res.string.server_unreachable),
                )
            LatencyResult.NotMeasured -> Unit
        }
    }
}

/** The badge's one visual form: a state-coloured dot and a tabular value. */
@Composable
private fun DotAndValue(
    colour: Color,
    value: String,
    description: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        // "—" alone tells a screen reader nothing, so the states that need
        // words carry them here instead of in the visible label.
        modifier =
            if (description == null) {
                modifier
            } else {
                modifier.semantics { contentDescription = description }
            },
    ) {
        Box(
            modifier =
                Modifier
                    .size(6.dp)
                    .background(colour, CircleShape),
        )
        Text(
            text = value,
            style = AppTheme.type.readoutSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun latencyColour(ms: Long): Color {
    val brand = AppTheme.brand
    return when {
        ms <= FAST_THRESHOLD_MS -> brand.latencyFast
        ms <= GOOD_THRESHOLD_MS -> brand.latencyGood
        ms <= SLOW_THRESHOLD_MS -> brand.latencySlow
        else -> brand.latencyBad
    }
}
