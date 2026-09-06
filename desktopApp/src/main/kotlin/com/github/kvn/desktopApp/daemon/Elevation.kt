package com.github.kvn.desktopApp.daemon

import java.nio.file.Path

/**
 * How much of a child's output is worth putting in a dialog. Enough for a
 * systemd or SELinux complaint and its context; short of a screen-filling
 * transcript nobody reads.
 */
private const val OUTPUT_TAIL_LINES = 8

/** What running the elevated command did. */
internal sealed interface RunOutcome {
    /**
     * [output] is everything the child wrote — stdout and stderr merged, see
     * `runProcess`. Load-bearing rather than decorative: on macOS it is the
     * only way to tell a cancelled dialog from a failed install, since
     * `osascript` exits 1 for both.
     *
     * Defaulted for tests that are not about the text; production has exactly
     * one construction site and it always passes what the child said.
     */
    data class Exited(
        val code: Int,
        val output: String = "",
    ) : RunOutcome

    /**
     * The process was still running when the deadline passed.
     *
     * Not a hypothetical: with no polkit authentication agent registered,
     * `pkexec` falls back to prompting on the controlling terminal, and an app
     * launched from a `.desktop` file has none — so it waits forever on a
     * prompt nobody can see.
     */
    data object TimedOut : RunOutcome
}

/**
 * How this platform raises a one-off administrator prompt.
 *
 * An interface with two implementations rather than a branch inside the
 * installer, because elevation is the one thing that genuinely differs
 * between the platforms and because both arms are then testable on either.
 */
internal interface Elevation {
    /** The argv to run. Never a shell string. */
    fun command(binary: Path): List<String>

    /** What to tell a user who has to do it themselves. */
    fun manualCommand(binary: Path): String

    /**
     * A message for a failed [outcome], or null when it succeeded.
     *
     * Reads [RunOutcome.Exited.output] rather than taking the text as a
     * second parameter: the outcome already carries it, and two sources for
     * one string is two things that can disagree.
     */
    fun describe(outcome: RunOutcome): String?

    companion object {
        fun forOs(osName: String): Elevation = if (osName.startsWith("Mac")) OsascriptElevation else PkexecElevation
    }
}

/**
 * The tail of what the elevated child said, or null when it said nothing
 * usable.
 *
 * The tail, not the head: `shoesd install` runs `systemctl daemon-reload`,
 * `systemctl enable --now` and `restorecon`, so the sentence that explains a
 * failure is the last thing printed, behind however much a relabel chose to
 * narrate.
 */
private fun installerSaid(output: String): String? =
    output
        .trim()
        .lines()
        .filter { it.isNotBlank() }
        .takeLast(OUTPUT_TAIL_LINES)
        .joinToString("\n")
        .ifBlank { null }

/**
 * polkit. Used by Clash Verge Rev on Linux, and available on every
 * distribution in scope under both GNOME and KDE.
 *
 * `pkexec` takes an argv list, so unlike the macOS path there is no script
 * string and nothing to quote into. Do not reintroduce one.
 */
internal object PkexecElevation : Elevation {
    /** `pkexec(1)`: the authorization could not be obtained — dismissed, or refused. */
    private const val NOT_AUTHORIZED = 126

    /** `pkexec(1)`: authorization failed with an error, or the program could not be executed. */
    private const val AUTHORIZATION_FAILED = 127

    override fun command(binary: Path): List<String> = listOf("pkexec", binary.toAbsolutePath().toString(), "install")

    override fun manualCommand(binary: Path): String = "sudo ${binary.toAbsolutePath()} install"

    override fun describe(outcome: RunOutcome): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                when (outcome.code) {
                    0 -> null
                    NOT_AUTHORIZED -> "Installation was not authorised — the password prompt was cancelled."
                    AUTHORIZATION_FAILED -> "The password prompt could not be shown, or the helper could not be run."
                    // Any other code came from `shoesd install` itself rather
                    // than from pkexec, so whatever it printed on its way out
                    // says more than the number does. 126 and 127 stay
                    // pkexec's own: it produces them before the helper runs,
                    // so there is nothing of the installer's to prefer.
                    else ->
                        installerSaid(outcome.output)
                            ?: "The installer exited with code ${outcome.code}."
                }

            RunOutcome.TimedOut ->
                "No authentication agent answered, so no password prompt appeared. " +
                    "This happens on desktops that do not run one."
        }
}

/**
 * The macOS administrator dialog, as Clash Verge Rev, Clash Nyanpasu, Mihomo
 * Party and V2rayU all raise it.
 *
 * Two layers of quoting, both escaped rather than trusted: the inner is the
 * shell's and the outer is AppleScript's. The only value interpolated is our
 * own bundled binary's absolute path; nothing a user typed goes near it.
 */
internal object OsascriptElevation : Elevation {
    /**
     * `osascript` exits 1 for a cancelled dialog *and* for an install that
     * ran and failed: `do shell script` raises an AppleScript error whenever
     * the inner command exits non-zero, and every AppleScript error leaves
     * osascript with the same status. The code alone therefore decides
     * nothing — [CANCEL_MARKERS] in the child's output is what separates the
     * two.
     */
    private const val USER_CANCELLED = 1

    /**
     * How a real cancel identifies itself. AppleScript's own error number for
     * a dismissed dialog is -128, and osascript prints it beside the
     * "User canceled." text on stderr. An installer failure carries neither.
     */
    private val CANCEL_MARKERS = listOf("-128", "user canceled", "user cancelled")

    override fun command(binary: Path): List<String> {
        val inner = "${shellQuote(binary.toAbsolutePath().toString())} install"
        return listOf(
            "osascript",
            "-e",
            """do shell script "${appleScriptQuote(inner)}" with administrator privileges""",
        )
    }

    override fun manualCommand(binary: Path): String = "sudo ${binary.toAbsolutePath()} install"

    override fun describe(outcome: RunOutcome): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                when {
                    outcome.code == 0 -> null
                    outcome.code == USER_CANCELLED && wasCancelled(outcome.output) -> "Installation was cancelled."
                    else ->
                        installerSaid(outcome.output)
                            ?: "The installer exited with code ${outcome.code}."
                }

            RunOutcome.TimedOut -> "The administrator dialog did not complete in time."
        }

    private fun wasCancelled(output: String): Boolean {
        val lowered = output.lowercase()
        return CANCEL_MARKERS.any { it in lowered }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", """'\''""") + "'"

    private fun appleScriptQuote(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")
}
