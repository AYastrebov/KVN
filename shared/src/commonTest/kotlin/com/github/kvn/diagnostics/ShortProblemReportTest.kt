package com.github.kvn.diagnostics

import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The report as the screen asks for it: from the log and the config store as they are. */
class ShortProblemReportTest {
    private val facts =
        ReportFacts(appVersion = "0.9.5 (412)", platform = "macOS 26.1, aarch64", engineVersion = "0.9.5")
    private val createdAt = LocalDateTime(2026, 11, 9, 14, 40, 12)

    private class FakeLog(
        private val lines: String?,
    ) : DiagnosticsLog {
        /** A tail may start in the middle of a line, and of a value. The report must not read one. */
        override suspend fun tail(maxBytes: Int): String = error("the report reads whole lines only")

        override suspend fun lastLines(maxBytes: Int): String? = lines

        override suspend fun clear() = Unit

        override suspend fun share() = Unit
    }

    /** [load] hides a store that cannot be read behind an empty snapshot, as the real one does. */
    private class FakeStore(
        private val snapshot: ConfigSnapshot?,
    ) : ConfigStore {
        override suspend fun load(): ConfigSnapshot = snapshot ?: ConfigSnapshot()

        override suspend fun loadOrThrow(): ConfigSnapshot = snapshot ?: error("the store cannot be read")

        override suspend fun save(snapshot: ConfigSnapshot) = Unit
    }

    private suspend fun report(
        log: String?,
        snapshot: ConfigSnapshot?,
    ) = shortProblemReport(FakeLog(log), FakeStore(snapshot), facts, createdAt)

    @Test
    fun `the header names the selected config's protocol and the DNS provider`() =
        runTest {
            val snapshot = saved(tenConfigs).copy(selectedId = "id-1", dnsProvider = "Quad9")

            val text = report(engineLine("QUIC connect to hy.example.org:8443 failed: timed out", "WARN"), snapshot)

            assertEquals(
                """
                KVN problem report
                App: KVN 0.9.5 (412)
                Platform: macOS 26.1, aarch64
                Engine: shoes 0.9.5
                Protocol: Hysteria2
                DNS: Quad9
                Created: 2026-11-09T14:40:12

                Log, last 1 line:
                ${engineLine("QUIC connect to <server-1>:8443 failed: timed out", "WARN")}
                """.trimIndent(),
                text,
            )
        }

    @Test
    fun `a custom resolver is named Custom and its address is not shown`() =
        runTest {
            val text =
                report(
                    engineLine("DNS upstream connect to 45.90.28.77:443 timed out in 5s"),
                    saved(tenConfigs, customResolver),
                )

            assertTrue("\nDNS: Custom\n" in text, text)
            assertTrue(text.endsWith("DNS upstream connect to <dns-1>:443 timed out in 5s"), text)
        }

    @Test
    fun `no config and a config that no longer parses are told apart`() =
        runTest {
            val dead =
                ConfigSnapshot(configs = listOf(SavedConfig(id = "a", displayName = "old", shareLink = "vmess://abc")))

            assertTrue("\nProtocol: none\n" in report("", ConfigSnapshot()))
            assertTrue("\nProtocol: unknown\n" in report("", dead))
        }

    @Test
    fun `the report holds the whole lines the log gives`() =
        runTest {
            val text = report(engineLine("first") + "\n" + engineLine("second"), ConfigSnapshot())

            assertTrue(text.endsWith("Log, last 2 lines:\n${engineLine("first")}\n${engineLine("second")}"), text)
        }

    @Test
    fun `a log whose newest line is longer than the read is not called empty`() =
        runTest {
            val text = report(log = null, ConfigSnapshot())

            assertTrue(text.endsWith("\n\nLog: the newest line is too long for the short report"), text)
        }

    @Test
    fun `no report comes of a config store that cannot be read`() =
        runTest {
            // Without the saved configs a password in the log would pass for plain text.
            val log = engineLine("auth failed for manlianpenfen")

            assertFailsWith<IllegalStateException> { report(log, snapshot = null) }
        }
}
