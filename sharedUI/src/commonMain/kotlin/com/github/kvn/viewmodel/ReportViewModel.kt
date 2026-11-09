package com.github.kvn.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The problem report as the Report screen shows it: not there yet, a text, or none to be had. */
sealed interface ReportState {
    data object Preparing : ReportState

    data class Ready(
        val text: String,
    ) : ReportState

    data object Failed : ReportState
}

/**
 * Holds the problem report for the Report screen, so that what the user
 * reads is what Copy takes. A redraw shows the same report: a change of
 * theme or language makes the screen anew, and a report built by the screen
 * would then be a newer one than the user was reading.
 *
 * [build] returns the text, already redacted
 * ([com.github.kvn.diagnostics.shortProblemReport]). When it throws there is
 * no text, and Copy has nothing to take: an unredacted fallback is never an
 * option.
 */
class ReportViewModel(
    private val build: suspend () -> String,
) : ViewModel() {
    val state: StateFlow<ReportState>
        field = MutableStateFlow<ReportState>(ReportState.Preparing)

    private var building: Job? = null

    /**
     * Builds the report unless one was asked for already. The screen calls
     * it when it appears: one restored after the process died was opened by
     * no tap, and one made anew by a redraw keeps the report it had.
     */
    fun buildIfNone() {
        if (building == null) refresh()
    }

    /** Builds the report anew. The tap that opens the screen asks for it. */
    fun refresh() {
        building?.cancel()
        state.value = ReportState.Preparing
        building =
            viewModelScope.launch {
                state.value =
                    try {
                        ReportState.Ready(build())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (
                        @Suppress("TooGenericExceptionCaught") e: Throwable,
                    ) {
                        // The cause may quote the log. It goes to the platform log, not to the screen.
                        log.e(e) { "The problem report could not be prepared" }
                        ReportState.Failed
                    }
            }
    }

    private companion object {
        val log = Logger.withTag("KVN/Report")
    }
}
