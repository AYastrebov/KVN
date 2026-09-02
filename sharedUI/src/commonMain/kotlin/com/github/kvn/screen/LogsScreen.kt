package com.github.kvn.screen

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kvn.component.BackTopBar
import com.github.kvn.diagnostics.DiagnosticsLog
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
 * to [DiagnosticsLog.DEFAULT_TAIL_BYTES] and runs off the main thread in the
 * implementation, so the poll is cheap enough to keep while the screen is up.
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
            text = diagnosticsLog.tail()
            delay(2.seconds)
        }
    }

    // Follow the tail: any growth scrolls to the new bottom.
    LaunchedEffect(text) {
        if (text.isNotEmpty()) scrollState.animateScrollTo(scrollState.maxValue)
    }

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

            Text(
                text = stringResource(Res.string.logs_share_caution),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { scope.launch { diagnosticsLog.share() } },
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(Res.string.logs_share)) }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            diagnosticsLog.clear()
                            text = diagnosticsLog.tail()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(Res.string.logs_clear)) }
            }
        }
    }
}
