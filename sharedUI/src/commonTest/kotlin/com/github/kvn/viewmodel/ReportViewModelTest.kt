package com.github.kvn.viewmodel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class ReportViewModelTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `nothing is built until the screen asks`() {
        var built = 0
        val viewModel = ReportViewModel { "report ${++built}" }

        assertEquals(ReportState.Preparing, viewModel.state.value)
        assertEquals(0, built)
    }

    @Test
    fun `a screen that appears again keeps the report it had`() {
        var built = 0
        val viewModel = ReportViewModel { "report ${++built}" }

        viewModel.buildIfNone()
        // A change of theme or language makes the screen anew.
        viewModel.buildIfNone()

        assertEquals(ReportState.Ready("report 1"), viewModel.state.value)
    }

    @Test
    fun `opening the screen again builds a new report`() {
        var built = 0
        val viewModel = ReportViewModel { "report ${++built}" }
        viewModel.refresh()

        viewModel.refresh()
        viewModel.buildIfNone()

        assertEquals(ReportState.Ready("report 2"), viewModel.state.value)
    }

    @Test
    fun `a refresh takes the old report away while the new one is built`() {
        val gate = CompletableDeferred<Unit>()
        var built = 0
        val viewModel =
            ReportViewModel {
                if (++built > 1) gate.await()
                "report $built"
            }
        viewModel.refresh()

        viewModel.refresh()

        // Copy must not take a report older than the one the screen asked for.
        assertEquals(ReportState.Preparing, viewModel.state.value)

        gate.complete(Unit)

        assertEquals(ReportState.Ready("report 2"), viewModel.state.value)
    }

    @Test
    fun `a report that cannot be built is said to have failed and holds no text`() {
        val viewModel = ReportViewModel { error("the redactor failed") }

        viewModel.refresh()

        assertEquals(ReportState.Failed, viewModel.state.value)
    }
}
