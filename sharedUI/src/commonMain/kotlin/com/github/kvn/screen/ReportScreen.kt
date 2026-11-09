package com.github.kvn.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.github.kvn.clipboard.rememberCopyWithConfirmation
import com.github.kvn.component.BackTopBar
import com.github.kvn.layout.contentWidth
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.ReportState
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.report_copied
import kvn.sharedui.generated.resources.report_copy
import kvn.sharedui.generated.resources.report_failed
import kvn.sharedui.generated.resources.report_notice
import kvn.sharedui.generated.resources.report_preparing
import kvn.sharedui.generated.resources.report_title
import org.jetbrains.compose.resources.stringResource

internal const val REPORT_TEXT_TAG = "report_text"
internal const val REPORT_FAILED_TAG = "report_failed"
internal const val REPORT_NOTICE_TAG = "report_notice"
internal const val REPORT_COPY_TAG = "report_copy"

/**
 * Shows the short problem report, redacted, and copies it.
 *
 * [state] is the report as [com.github.kvn.viewmodel.ReportViewModel] holds
 * it. Copy takes exactly the text shown, and is off while there is none.
 */
@Composable
fun ReportScreen(
    state: ReportState,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }

    Scaffold(
        topBar = { BackTopBar(title = stringResource(Res.string.report_title), onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            ReportBody(
                state = state,
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
            )

            // Only the notice and the action are capped, as on the Logs
            // screen: a wrapped log line is harder to read than a wide one.
            ReportActions(
                report = (state as? ReportState.Ready)?.text,
                snackbarHostState = snackbarHostState,
                modifier = Modifier.contentWidth().align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun ReportBody(
    state: ReportState,
    modifier: Modifier,
) {
    when (state) {
        ReportState.Preparing ->
            Text(
                text = stringResource(Res.string.report_preparing),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = modifier,
            )
        is ReportState.Ready ->
            SelectionContainer(modifier = modifier) {
                Text(
                    text = state.text,
                    style = AppTheme.type.code,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(REPORT_TEXT_TAG),
                )
            }
        ReportState.Failed ->
            Text(
                text = stringResource(Res.string.report_failed),
                color = MaterialTheme.colorScheme.error,
                modifier = modifier.testTag(REPORT_FAILED_TAG),
            )
    }
}

/** The notice of what was replaced, and Copy, which is off while there is no [report]. */
@Composable
private fun ReportActions(
    report: String?,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier,
) {
    val copy = rememberCopyWithConfirmation(snackbarHostState, stringResource(Res.string.report_copied))

    Column(modifier = modifier) {
        Text(
            text = stringResource(Res.string.report_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(REPORT_NOTICE_TAG),
        )
        Button(
            onClick = { report?.let(copy) },
            enabled = report != null,
            colors = ButtonDefaults.buttonColors(containerColor = AppTheme.brand.accent),
            modifier = Modifier.fillMaxWidth().padding(16.dp).testTag(REPORT_COPY_TAG),
        ) {
            Text(stringResource(Res.string.report_copy))
        }
    }
}
