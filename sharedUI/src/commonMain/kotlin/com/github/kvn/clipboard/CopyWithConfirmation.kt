package com.github.kvn.clipboard

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboard
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.copy_failed
import org.jetbrains.compose.resources.stringResource

private val log = Logger.withTag("KVN/Clipboard")

/**
 * Returns an action that puts a text on the clipboard and then says
 * [message] in [snackbarHostState], or that the copy failed when the
 * clipboard refused it. A clipboard can: on desktop another process may
 * hold it, and the user must not be told a text was copied that was not.
 *
 * One job, cancelled on re-tap: `showSnackbar` serialises on a mutex, so five
 * taps would otherwise queue five four-second messages.
 */
@Composable
internal fun rememberCopyWithConfirmation(
    snackbarHostState: SnackbarHostState,
    message: String,
): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val failed = stringResource(Res.string.copy_failed)
    var job by remember { mutableStateOf<Job?>(null) }
    return { text ->
        job?.cancel()
        job =
            scope.launch {
                val copied =
                    try {
                        clipboard.writePlainText(text)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (
                        @Suppress("TooGenericExceptionCaught") e: Exception,
                    ) {
                        log.w(e) { "The clipboard refused the text" }
                        false
                    }
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(if (copied) message else failed)
            }
    }
}
