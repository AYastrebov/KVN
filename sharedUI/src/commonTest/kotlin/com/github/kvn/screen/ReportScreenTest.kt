package com.github.kvn.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.kvn.clipboard.readPlainText
import com.github.kvn.diagnostics.DiagnosticsLog
import com.github.kvn.diagnostics.ReportFacts
import com.github.kvn.diagnostics.SHORT_REPORT_MAX_CHARS
import com.github.kvn.diagnostics.shortProblemReport
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.ReportViewModel
import com.github.kvn.viewmodel.SavedConfig
import kotlinx.coroutines.Dispatchers
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.copy_failed
import kvn.sharedui.generated.resources.report_copied
import kvn.sharedui.generated.resources.report_failed
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Report screen over its view model, against a fake log and a fake config store.
 *
 * Runs on iosSimulatorArm64 and desktopTest only; see the `Test` filter in build.gradle.kts.
 */
@OptIn(ExperimentalTestApi::class)
class ReportScreenTest {
    private val facts =
        ReportFacts(
            appVersion = "0.9.5 (412)",
            platform = "Android 16 (API 36), Google Pixel 9",
            engineVersion = "0.9.5",
        )

    private val saved =
        ConfigSnapshot(
            configs = listOf(SavedConfig("a", "Home", shareLink = "hy2://hy2-Passw0rd@hy.example.org:8443")),
            selectedId = "a",
            dnsProvider = "Cloudflare",
        )

    private val failedConnect =
        "[2026-11-09T11:45:09.871 WARN shoes::tun] Failed to connect to 142.250.74.14:443: " +
            "QUIC connect to hy.example.org:8443 failed: timed out"

    private class FakeLog(
        private val read: () -> String,
    ) : DiagnosticsLog {
        override suspend fun tail(maxBytes: Int): String = read().takeLast(maxBytes)

        override suspend fun lastLines(maxBytes: Int): String? = read()

        override suspend fun clear() = Unit

        override suspend fun share() = Unit
    }

    /** A store that cannot be read when [snapshot] is null, which [load] hides as the real one does. */
    private class FakeStore(
        private val snapshot: ConfigSnapshot?,
    ) : ConfigStore {
        override suspend fun load(): ConfigSnapshot = snapshot ?: ConfigSnapshot()

        override suspend fun loadOrThrow(): ConfigSnapshot = snapshot ?: error("the store cannot be read")

        override suspend fun save(snapshot: ConfigSnapshot) = Unit
    }

    /** Holds what was put on it, so a test never touches the machine's clipboard. */
    private class FakeClipboard(
        private val refuses: Boolean = false,
    ) : Clipboard {
        var entry: ClipEntry? = null

        override suspend fun getClipEntry(): ClipEntry? = entry

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            check(!refuses) { "another process holds the clipboard" }
            entry = clipEntry
        }
    }

    /**
     * The view model over the real report, built on the test's own thread:
     * the iOS test host does not see a state written from another one.
     */
    private fun reportOf(
        store: ConfigStore = FakeStore(saved),
        log: () -> String,
    ) = ReportViewModel { shortProblemReport(FakeLog(log), store, facts, dispatcher = Dispatchers.Unconfined) }
        .also { it.refresh() }

    @Composable
    private fun Screen(
        report: ReportViewModel,
        clipboard: Clipboard = FakeClipboard(),
    ) {
        val state by report.state.collectAsState()
        CompositionLocalProvider(LocalClipboard provides clipboard) {
            ReportScreen(state = state, onBack = {})
        }
    }

    private fun ComposeUiTest.awaitTag(tag: String) =
        waitUntil { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.awaitText(text: String) =
        waitUntil { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.shownReport(): String {
        awaitTag(REPORT_TEXT_TAG)
        val texts = onNodeWithTag(REPORT_TEXT_TAG).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
        return texts.orEmpty().joinToString("") { it.text }
    }

    @Test
    fun theReportActionOnTheLogsScreenAsksForTheReport() =
        runComposeUiTest {
            var opened = 0
            setContent { LogsScreen(FakeLog { failedConnect }, onOpenReport = { opened++ }, onBack = {}) }

            onNodeWithTag(LOGS_REPORT_TAG).assertIsDisplayed().performClick()

            assertEquals(1, opened)
        }

    @Test
    fun theReportIsShownWithTheServerAndTheAddressesReplaced() =
        runComposeUiTest {
            val report = reportOf { failedConnect }
            setContent { Screen(report) }

            val shown = shownReport()

            assertTrue(shown.startsWith("KVN problem report\nApp: KVN 0.9.5 (412)\n"), shown)
            assertTrue("\nProtocol: Hysteria2\nDNS: Cloudflare\n" in shown, shown)
            assertTrue(
                shown.endsWith(
                    "[2026-11-09T11:45:09.871 WARN shoes::tun] Failed to connect to <ip-1>:443: " +
                        "QUIC connect to <server-1>:8443 failed: timed out",
                ),
                shown,
            )
            assertFalse("hy.example.org" in shown)
            assertFalse("142.250.74.14" in shown)
        }

    @Test
    fun copyPutsExactlyTheShownTextOnTheClipboardAndConfirmsIt() =
        runComposeUiTest {
            val clipboard = FakeClipboard()
            val report = reportOf { failedConnect }
            setContent { Screen(report, clipboard) }
            val shown = shownReport()

            onNodeWithTag(REPORT_COPY_TAG).assertIsEnabled().performClick()

            waitUntil { clipboard.entry != null }
            assertEquals(shown, clipboard.readPlainText())
            awaitText(getString(Res.string.report_copied))
        }

    @Test
    fun aCopyTheClipboardRefusesIsNotConfirmed() =
        runComposeUiTest {
            val report = reportOf { failedConnect }
            setContent { Screen(report, FakeClipboard(refuses = true)) }
            awaitTag(REPORT_TEXT_TAG)

            onNodeWithTag(REPORT_COPY_TAG).performClick()

            awaitText(getString(Res.string.copy_failed))
            onNodeWithText(getString(Res.string.report_copied)).assertDoesNotExist()
        }

    @Test
    fun aReportThatCannotBePreparedIsSaidAndNothingIsCopied() =
        runComposeUiTest {
            val clipboard = FakeClipboard()
            val report = reportOf { error("the log cannot be read") }
            setContent { Screen(report, clipboard) }

            awaitTag(REPORT_FAILED_TAG)

            onNodeWithText(getString(Res.string.report_failed)).assertExists()
            onNodeWithTag(REPORT_TEXT_TAG).assertDoesNotExist()
            onNodeWithTag(REPORT_COPY_TAG).assertIsNotEnabled().performClick()
            waitForIdle()
            assertNull(clipboard.entry)
        }

    @Test
    fun noReportIsShownWhenTheSavedConfigsCannotBeRead() =
        runComposeUiTest {
            // The log names a server. Without the saved configs nothing would know it is one.
            val report = reportOf(store = FakeStore(snapshot = null)) { failedConnect }
            setContent { Screen(report) }

            awaitTag(REPORT_FAILED_TAG)

            onNodeWithTag(REPORT_TEXT_TAG).assertDoesNotExist()
            onNodeWithTag(REPORT_COPY_TAG).assertIsNotEnabled()
        }

    @Test
    fun theNoticeAndCopyStayOnScreenAtFontScale115OnASmallPhone() =
        runComposeUiTest {
            // A report as long as it gets, on a 320 x 568 dp window.
            val longLog = (1..200).joinToString("\n") { "$failedConnect #$it" }
            val report = reportOf { longLog }
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.15f)) {
                    Box(Modifier.size(width = 320.dp, height = 568.dp)) { Screen(report) }
                }
            }

            assertTrue(shownReport().length > SHORT_REPORT_MAX_CHARS - 200)

            onNodeWithTag(REPORT_NOTICE_TAG).assertIsDisplayed()
            onNodeWithTag(REPORT_COPY_TAG).assertIsDisplayed()
        }
}
