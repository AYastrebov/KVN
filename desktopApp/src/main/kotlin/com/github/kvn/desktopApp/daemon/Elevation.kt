package com.github.kvn.desktopApp.daemon

import java.nio.file.Path

/** What running the elevated command did. */
internal sealed interface RunOutcome {
    data class Exited(
        val code: Int,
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

    /** A message for a failed [outcome], or null when it succeeded. */
    fun describe(outcome: RunOutcome): String?

    companion object {
        fun forOs(osName: String): Elevation = if (osName.startsWith("Mac")) OsascriptElevation else PkexecElevation
    }
}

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
                    else -> "The installer exited with code ${outcome.code}."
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
    /** What `osascript` returns when the user cancels the dialog — a decision, not a fault. */
    private const val USER_CANCELLED = 1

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
                when (outcome.code) {
                    0 -> null
                    USER_CANCELLED -> "Installation was cancelled."
                    else -> "The installer exited with code ${outcome.code}."
                }

            RunOutcome.TimedOut -> "The administrator dialog did not complete in time."
        }

    private fun shellQuote(value: String): String = "'" + value.replace("'", """'\''""") + "'"

    private fun appleScriptQuote(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")
}
