package com.github.kvn.screen

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kvn.component.BackTopBar
import com.github.kvn.diagnostics.DiagnosticsLog
import com.github.kvn.layout.contentWidth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.logs
import kvn.sharedui.generated.resources.logs_clear
import kvn.sharedui.generated.resources.logs_empty
import kvn.sharedui.generated.resources.logs_share
import kvn.sharedui.generated.resources.logs_share_caution
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.seconds

/**
 * Shows the tail of the shoes engine log and hands it to the share sheet.
 *
 * Re-reads every two seconds so a live session follows. The read is bounded
 * to [VIEWER_TAIL_BYTES] and runs off the main thread in the implementation,
 * so the poll is cheap enough to keep while the screen is up.
 */
@Composable
fun LogsScreen(
    diagnosticsLog: DiagnosticsLog,
    onBack: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(diagnosticsLog) {
        while (true) {
            text = diagnosticsLog.tail(VIEWER_TAIL_BYTES)
            delay(2.seconds)
        }
    }

    FollowTail(scrollState)

    Scaffold(
        topBar = { BackTopBar(title = stringResource(Res.string.logs), onBack = onBack) },
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Text(
                text = text.ifEmpty { stringResource(Res.string.logs_empty) },
                fontFamily = if (text.isEmpty()) FontFamily.Default else FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(horizontal = 16.dp),
            )

            // Only the actions are capped: a wrapped log line is harder to read
            // than a wide one, so the text above keeps the full width.
            Column(
                modifier = Modifier.contentWidth().align(Alignment.CenterHorizontally),
            ) {
                Text(
                    text = stringResource(Res.string.logs_share_caution),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )

                LogActions(
                    onShare = { scope.launch { diagnosticsLog.share() } },
                    onClear = {
                        scope.launch {
                            diagnosticsLog.clear()
                            text = diagnosticsLog.tail(VIEWER_TAIL_BYTES)
                        }
                    },
                )
            }
        }
    }
}

/**
 * Keeps the view pinned to the newest line, unless the reader has scrolled
 * away from it.
 *
 * Keyed on [ScrollState.maxValue] rather than on the text: the bound only
 * grows once the new text has been measured, so an effect keyed on the text
 * reads the *previous* layout's bound — which on open is zero, leaving the
 * log at the top of a screen that exists to show the end of it.
 *
 * Whether the reader is following is settled when their own scroll ends, not
 * while content is arriving, so a growing log cannot quietly re-enrol someone
 * who scrolled up to read.
 */
@Composable
private fun FollowTail(scrollState: ScrollState) {
    var following by remember { mutableStateOf(true) }
    var hasScrolled by remember { mutableStateOf(false) }

    // Only a scroll that actually happened is evidence about where the reader
    // wants to be. Judging on the first composition instead would read
    // position 0 against a full log and conclude they had scrolled away,
    // before they had done anything at all.
    LaunchedEffect(scrollState.isScrollInProgress) {
        if (scrollState.isScrollInProgress) {
            hasScrolled = true
        } else if (hasScrolled) {
            following = scrollState.value >= scrollState.maxValue - FOLLOW_SLACK_PX
        }
    }

    LaunchedEffect(scrollState.maxValue) {
        if (following) scrollState.animateScrollTo(scrollState.maxValue)
    }
}

@Composable
private fun LogActions(
    onShare: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(onClick = onShare, modifier = Modifier.weight(1f)) {
            Text(stringResource(Res.string.logs_share))
        }
        OutlinedButton(onClick = onClear, modifier = Modifier.weight(1f)) {
            Text(stringResource(Res.string.logs_clear))
        }
    }
}

/**
 * What the viewer asks for, well under [DiagnosticsLog.DEFAULT_TAIL_BYTES].
 *
 * The whole tail is one soft-wrapped monospace [Text] with nothing
 * virtualising it, so every poll re-measures every wrapped line. A quarter of
 * a megabyte is thousands of them, twice a second's worth of layout on a
 * mid-range phone; 32 KiB is still hundreds of lines of scrollback and lays
 * out in a frame. Export is unaffected — it ships whole segments.
 */
private const val VIEWER_TAIL_BYTES = 32 * 1024

/**
 * How far from the bottom still counts as "following". A reader who has
 * scrolled up stops being dragged back; one who is at the bottom, or within a
 * line or two of it, keeps up with the live tail.
 */
private const val FOLLOW_SLACK_PX = 4
