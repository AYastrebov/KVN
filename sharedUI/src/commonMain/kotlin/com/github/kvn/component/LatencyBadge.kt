package com.github.kvn.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.LatencyResult
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.ic_close
import kvn.sharedui.generated.resources.server_unreachable
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

private const val FAST_THRESHOLD_MS = 100L
private const val GOOD_THRESHOLD_MS = 300L
private const val SLOW_THRESHOLD_MS = 800L

private val FAST_GREEN = Color(0xFF4CAF50)
private val GOOD_YELLOW = Color(0xFFFFC107)
private val SLOW_ORANGE = Color(0xFFFF9800)
private val BAD_RED = Color(0xFFF44336)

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
        modifier = modifier.width(80.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        when (result) {
            is LatencyResult.Healthy ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(6.dp)
                                .background(latencyColour(result.latencyMs), CircleShape),
                    )
                    Text(
                        text = "${result.latencyMs} ms",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            LatencyResult.Measuring ->
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                )
            is LatencyResult.Dead ->
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_close),
                    contentDescription = stringResource(Res.string.server_unreachable),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp),
                )
            LatencyResult.NotMeasured -> Unit
        }
    }
}

private fun latencyColour(ms: Long): Color =
    when {
        ms <= FAST_THRESHOLD_MS -> FAST_GREEN
        ms <= GOOD_THRESHOLD_MS -> GOOD_YELLOW
        ms <= SLOW_THRESHOLD_MS -> SLOW_ORANGE
        else -> BAD_RED
    }
