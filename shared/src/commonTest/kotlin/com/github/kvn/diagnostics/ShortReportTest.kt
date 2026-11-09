package com.github.kvn.diagnostics

import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The short report: the header, then the newest log lines that fit one message. */
class ShortReportTest {
    private val facts =
        ReportFacts(
            appVersion = "0.9.5 (412)",
            platform = "Android 16 (API 36), Google Pixel 9",
            engineVersion = "0.9.5",
        )
    private val createdAt = LocalDateTime(2026, 11, 9, 14, 40, 12, 345_000_000)
    private val redactor = Redactor(saved(tenConfigs))

    private fun report(
        log: String,
        protocol: String? = "VLESS · REALITY",
    ) = shortReport(ReportHeader(facts, protocol, dns = "Cloudflare", createdAt), log, redactor)

    private val header =
        """
        KVN problem report
        App: KVN 0.9.5 (412)
        Platform: Android 16 (API 36), Google Pixel 9
        Engine: shoes 0.9.5
        Protocol: VLESS · REALITY
        DNS: Cloudflare
        Created: 2026-11-09T14:40:12
        """.trimIndent()

    @Test
    fun `the header comes first and the log lines follow in their order`() {
        val log =
            engineLine("AmneziaWG 2.0: initializing tunnel to awg.example.com:51820") + "\n" +
                engineLine(
                    "Failed to connect to 142.250.74.14:443: TCP connect to awg.example.com:51820 timed out after 10s",
                    "WARN",
                ) +
                "\n"

        assertEquals(
            header + "\n\nLog, last 2 lines:\n" +
                engineLine("AmneziaWG 2.0: initializing tunnel to <server-1>:51820") + "\n" +
                engineLine(
                    "Failed to connect to <ip-1>:443: TCP connect to <server-1>:51820 timed out after 10s",
                    "WARN",
                ),
            report(log),
        )
    }

    @Test
    fun `an empty log is the header and a line that says so`() {
        assertEquals("$header\n\nLog: empty", report(""))
        assertEquals("$header\n\nLog: empty", report("\n\n"))
    }

    @Test
    fun `no selected config is said in the header`() {
        assertTrue("\nProtocol: none\n" in report("", protocol = null))
    }

    @Test
    fun `a long log gives its newest lines and the text stays within one message`() {
        val lines =
            (1..400).map {
                engineLine("Failed to connect to 142.250.74.$it:443: Connection refused (os error 111) #$it", "WARN")
            }

        val text = report(lines.joinToString("\n"))

        assertTrue(text.length <= SHORT_REPORT_MAX_CHARS, "${text.length} characters")
        assertTrue(text.startsWith(header))
        // The newest line is the last one, whole, and the lines before it are
        // the ones that came before it in the log, with none left out.
        assertTrue(text.endsWith(" Connection refused (os error 111) #400"), text.takeLast(80))
        val shown = text.substringAfter(" lines:\n").lines()
        assertEquals((400 - shown.size + 1..400).map { "#$it" }, shown.map { it.substringAfterLast(' ') })
        assertTrue("Log, last ${shown.size} lines:" in text)
        // As many as fit: the next older line would not have.
        assertTrue(text.length + 1 + shown.first().length > SHORT_REPORT_MAX_CHARS, "room left for another line")
    }

    @Test
    fun `placeholders are numbered from the first line shown`() {
        val older = (1..300).map { engineLine("Failed to connect to 142.250.74.$it:443: timed out", "WARN") }
        val newest = engineLine("Failed to connect to 151.101.1.69:443: timed out", "WARN")

        val text = report((older + newest).joinToString("\n"))

        // The lines cut off above the report used up no numbers.
        assertTrue("to <ip-1>:443" in text.substringAfter(" lines:\n").lines().first(), text)
        assertFalse("142.250.74." in text)
    }

    @Test
    fun `a newest line too long for one message is named and not cut`() {
        val text = report(engineLine("ok") + "\n" + engineLine("word ".repeat(SHORT_REPORT_MAX_CHARS / 5)))

        assertEquals("$header\n\nLog: the newest line is too long for the short report", text)
    }

    @Test
    fun `no value of any of the ten config types is in a report built from a log that holds them`() {
        tenConfigs.forEach { fixture ->
            val text = report(fixture.secrets.joinToString("\n") { engineLine("value=$it end") })

            fixture.secrets.forEach { secret ->
                assertFalse(text.contains(secret, ignoreCase = true), "${fixture.name}: $secret is in the report")
            }
            // Every line is there, with a placeholder where the value was.
            assertEquals(fixture.secrets.size, text.split(engineLine("value=<")).size - 1, fixture.name)
            assertTrue(text.startsWith(header), fixture.name)
        }
    }
}
