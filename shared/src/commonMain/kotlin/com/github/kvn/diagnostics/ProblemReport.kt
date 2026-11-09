package com.github.kvn.diagnostics

import com.github.kvn.engine.DNS_CHOICE_CUSTOM_NAME
import com.github.kvn.engine.DnsChoice
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.dnsChoice
import com.github.kvn.viewmodel.protocolLabel
import com.github.kvn.viewmodel.selectedConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format
import kotlinx.datetime.format.char
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/**
 * What the build and the platform know, for the header of a problem report.
 * None of it names the user, the install or a server.
 */
data class ReportFacts(
    /** `0.9.5 (412)`, the label Settings shows. */
    val appVersion: String,
    /** The OS version and the device: `Android 16 (API 36), Google Pixel 9`. */
    val platform: String,
    /** The pinned shoes release. */
    val engineVersion: String,
)

/**
 * The header of a problem report. It is not redacted: it holds nothing of
 * the user's, only [facts], two names KVN itself gives, and a time.
 */
class ReportHeader(
    private val facts: ReportFacts,
    /** The selected config's protocol label; null when no config is selected. */
    private val protocol: String?,
    /** The DNS provider's name, never the address of a custom one. */
    private val dns: String,
    /**
     * Local time. It is printed without a zone, like the engine's lines, so
     * the report does not say where the user is.
     */
    private val createdAt: LocalDateTime,
) {
    fun text(): String =
        """
        KVN problem report
        App: KVN ${facts.appVersion}
        Platform: ${facts.platform}
        Engine: shoes ${facts.engineVersion}
        Protocol: ${protocol ?: "none"}
        DNS: $dns
        Created: ${createdAt.format(TO_THE_SECOND)}
        """.trimIndent()
}

/** One Telegram message holds 4,096 characters; this leaves room for a sentence above the report. */
const val SHORT_REPORT_MAX_CHARS = 3500

/**
 * How much of the log the short report reads. Several times what it shows:
 * a line shrinks when a long key in it becomes a placeholder.
 */
private const val REPORT_TAIL_BYTES = 16 * 1024

/**
 * Builds the short problem report: [header], then as many of the newest
 * lines of [log] as fit [SHORT_REPORT_MAX_CHARS], whole lines only, redacted.
 *
 * Placeholders are numbered from the first line shown, so the lines are
 * redacted as one text once it is known which fit.
 *
 * [log] is whole lines, as [DiagnosticsLog.lastLines] gives them: null when
 * the newest line alone was longer than the read, which the report then says.
 */
fun shortReport(
    header: ReportHeader,
    log: String?,
    redactor: Redactor,
): String {
    val head = header.text()
    val lines = log?.lines()?.filter { it.isNotBlank() }
    if (lines?.isEmpty() == true) return "$head\n\nLog: empty"

    val shown = lines.orEmpty()
    // Room for the title with a count of any size.
    val budget = SHORT_REPORT_MAX_CHARS - head.length - logTitle(count = 9999).length
    // One line fewer when numbering the lines together gives a placeholder
    // one digit more than it had alone.
    return (newestThatFit(shown, budget, redactor) downTo 1).firstNotNullOfOrNull { count ->
        (head + logTitle(count) + "\n" + redactor.redact(shown.takeLast(count).joinToString("\n")))
            .takeIf { it.length <= SHORT_REPORT_MAX_CHARS }
    } ?: "$head\n\nLog: the newest line is too long for the short report"
}

private fun logTitle(count: Int): String = "\n\nLog, last $count ${if (count == 1) "line" else "lines"}:"

/**
 * Builds the short report from the newest lines of [log] and what [store]
 * holds now: the selected config names the protocol, and every saved config
 * feeds the [Redactor]. The work runs on [dispatcher], off the caller's
 * thread.
 *
 * Throws when a read or the redaction fails, a config store that cannot be
 * read included: without the saved values the redactor would let them
 * through. The caller then says that the report could not be prepared, and
 * has no text to copy.
 */
suspend fun shortProblemReport(
    log: DiagnosticsLog,
    store: ConfigStore,
    facts: ReportFacts,
    createdAt: LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): String =
    withContext(dispatcher) {
        val saved = store.loadOrThrow()
        val header =
            ReportHeader(
                facts = facts,
                protocol = saved.selectedConfig()?.let { it.protocolLabel() ?: "unknown" },
                dns = saved.dnsChoice().reportName(),
                createdAt = createdAt,
            )
        // Whole lines only: half a value is one the redactor does not know.
        shortReport(header, log.lastLines(REPORT_TAIL_BYTES), Redactor(saved))
    }

/** How many of the newest [lines] fit [budget] characters once redacted, each with its line break. */
private fun newestThatFit(
    lines: List<String>,
    budget: Int,
    redactor: Redactor,
): Int {
    var used = 0
    return lines
        .asReversed()
        .takeWhile { line ->
            used += redactor.redact(line).length + 1
            used <= budget
        }.size
}

private fun DnsChoice.reportName(): String =
    when (this) {
        is DnsChoice.Preset -> provider.label
        is DnsChoice.Custom -> DNS_CHOICE_CUSTOM_NAME
    }

private val TO_THE_SECOND =
    LocalDateTime.Format {
        date(LocalDate.Formats.ISO)
        char('T')
        hour()
        char(':')
        minute()
        char(':')
        second()
    }
