package com.github.kvn.desktopApp.daemon

import java.util.Base64

/**
 * How much of a child's output is worth putting in a dialog. Enough for a
 * systemd or SELinux complaint and its context, and for `uninstall.sh`, which
 * attempts every step and so can print several failures — each with `rm`'s
 * own line and its own "Could not remove" — before its summary: at 8 the
 * first of them could drop out. Short of a screen-filling transcript nobody
 * reads.
 */
private const val OUTPUT_TAIL_LINES = 20

/**
 * What the elevated `shoesd` is asked to do: install — first time, or over an
 * older daemon, which is how an update happens — or uninstall. [noun] is what
 * the failure messages call it.
 */
internal enum class DaemonAction(
    val verb: String,
    val noun: String,
) {
    INSTALL("install", "Installation"),
    UNINSTALL("uninstall", "Removal"),
}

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
 * An interface with one implementation per platform rather than a branch
 * inside the installer, because elevation is the one thing that genuinely
 * differs between the platforms and because every arm is then testable on
 * any of them.
 *
 * That is also why `binary` is a string and not a `Path`: the installer
 * resolves it to an absolute path once, on the host it runs on, and each arm
 * only quotes it. A `Path` here would be resolved against whichever host ran
 * the *test* — `/opt/kvn/…` becomes `C:\opt\kvn\…` on Windows, and a path
 * holding a `"` cannot be constructed there at all.
 */
internal interface Elevation {
    /** The argv to run `binary` (absolute) with [action]'s verb. Never a shell string. */
    fun command(
        binary: String,
        action: DaemonAction = DaemonAction.INSTALL,
    ): List<String>

    /** What to tell a user who has to do it themselves. */
    fun manualCommand(
        binary: String,
        action: DaemonAction = DaemonAction.INSTALL,
    ): String

    /**
     * A message for a failed [outcome], or null when it succeeded.
     *
     * Reads [RunOutcome.Exited.output] rather than taking the text as a
     * second parameter: the outcome already carries it, and two sources for
     * one string is two things that can disagree.
     */
    fun describe(
        outcome: RunOutcome,
        action: DaemonAction = DaemonAction.INSTALL,
    ): String?

    companion object {
        fun forOs(osName: String): Elevation =
            when {
                osName.startsWith("Mac") -> OsascriptElevation
                osName.startsWith("Windows") -> UacElevation
                else -> PkexecElevation
            }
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
internal fun installerSaid(output: String): String? =
    output
        .trim()
        .lines()
        .map { it.trim() }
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

    override fun command(
        binary: String,
        action: DaemonAction,
    ): List<String> = listOf("pkexec", binary, action.verb)

    override fun manualCommand(
        binary: String,
        action: DaemonAction,
    ): String = "sudo $binary ${action.verb}"

    override fun describe(
        outcome: RunOutcome,
        action: DaemonAction,
    ): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                when (outcome.code) {
                    0 -> null
                    NOT_AUTHORIZED -> "${action.noun} was not authorised — the password prompt was cancelled."
                    AUTHORIZATION_FAILED -> "The password prompt could not be shown, or the helper could not be run."
                    // Any other code came from `shoesd install` itself rather
                    // than from pkexec, so whatever it printed on its way out
                    // says more than the number does. 126 and 127 stay
                    // pkexec's own: it produces them before the helper runs,
                    // so there is nothing of the installer's to prefer.
                    else ->
                        installerSaid(outcome.output)
                            ?: "shoesd ${action.verb} exited with code ${outcome.code}."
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

    override fun command(
        binary: String,
        action: DaemonAction,
    ): List<String> = elevate("${shellQuote(binary)} ${action.verb}")

    /**
     * `osascript` running [argv] as root. Every element is shell-quoted, the
     * whole line is then AppleScript-quoted, so a path with spaces or a quote
     * in it stays one argument at both layers.
     */
    fun commandFor(argv: List<String>): List<String> = elevate(argv.joinToString(" ") { shellQuote(it) })

    private fun elevate(inner: String): List<String> =
        listOf(
            "osascript",
            "-e",
            """do shell script "${appleScriptQuote(inner)}" with administrator privileges""",
        )

    override fun manualCommand(
        binary: String,
        action: DaemonAction,
    ): String = "sudo $binary ${action.verb}"

    override fun describe(
        outcome: RunOutcome,
        action: DaemonAction,
    ): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                when {
                    outcome.code == 0 -> null
                    outcome.code == USER_CANCELLED && wasCancelled(outcome.output) -> "${action.noun} was cancelled."
                    else ->
                        installerSaid(outcome.output)
                            ?: "shoesd ${action.verb} exited with code ${outcome.code}."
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

/**
 * Windows' UAC consent prompt, raised the way an unelevated process has to:
 * `ShellExecute` with the `runas` verb, which from PowerShell is
 * `Start-Process -Verb RunAs`. There is no `pkexec`-style helper that takes
 * an argv, so — like the macOS arm — there is a script string, and the same
 * rule holds: the only value interpolated is our own bundled binary's
 * absolute path, quoted rather than trusted.
 *
 * One layer of quoting, not two. The script travels as `-EncodedCommand`
 * (base64 of UTF-16LE, as PowerShell defines it), so Windows' command-line
 * quoting — which `ProcessBuilder` applies to every argument and which
 * PowerShell then re-parses by rules of its own — never sees it. What is left
 * is a PowerShell single-quoted literal, in which nothing expands and the
 * only escape is a doubled quote.
 *
 * Two things `RunAs` takes away. The elevated child's output cannot be
 * captured: `-RedirectStandardOutput` is in a parameter set that excludes
 * `-Verb`, because the consent broker, not this process, starts the child.
 * So unlike the other arms, a failed install is described by its exit code
 * and not by what `shoesd install` printed. And a dismissed prompt is not an
 * exit code at all but an exception from `Start-Process` — a
 * `Win32Exception` with `ERROR_CANCELLED` somewhere down its chain — which
 * the script turns into [CANCELLED] rather than letting this side match the
 * message text, which is localised.
 */
internal object UacElevation : Elevation {
    /** `ERROR_CANCELLED`: the user answered No, or closed the consent prompt. */
    private const val CANCELLED = 1223

    /**
     * Printed by the script when `Start-Process` itself failed for any reason
     * other than a cancel — no consent UI on a locked-down session, a binary
     * that vanished. The installer never ran, so its exit code would be a
     * lie; the marker separates the two the way [OsascriptElevation]'s
     * cancel markers do.
     */
    private const val LAUNCH_FAILED_MARKER = "KVN-ELEVATION-FAILED:"

    override fun command(
        binary: String,
        action: DaemonAction,
    ): List<String> =
        listOf(
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-EncodedCommand",
            encode(script(binary, action)),
        )

    /**
     * The script itself, from `daemon/uac-install.ps1` with the binary's path
     * substituted. `internal` so a test can read what is about to run as an
     * administrator rather than reverse the base64.
     *
     * A resource rather than a Kotlin string so the PowerShell reads as
     * PowerShell: every `$` in it would otherwise need escaping out of
     * Kotlin's string templates, in the one script that runs elevated.
     * Its exit codes are [CANCELLED] and [LAUNCH_FAILED_MARKER]'s, and must
     * stay in step with them.
     */
    internal fun script(
        binary: String,
        action: DaemonAction = DaemonAction.INSTALL,
    ): String =
        scriptTemplate
            .replace(BINARY_PLACEHOLDER, powerShellQuote(binary))
            .replace(VERB_PLACEHOLDER, powerShellQuote(action.verb))

    private const val BINARY_PLACEHOLDER = "__BINARY__"
    private const val VERB_PLACEHOLDER = "__VERB__"

    private val scriptTemplate: String by lazy {
        val resource = "/daemon/uac-install.ps1"
        checkNotNull(UacElevation::class.java.getResourceAsStream(resource)) { "$resource is not on the classpath" }
            .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    override fun manualCommand(
        binary: String,
        action: DaemonAction,
    ): String = "Open PowerShell as Administrator and run:  & ${powerShellQuote(binary)} ${action.verb}"

    override fun describe(
        outcome: RunOutcome,
        action: DaemonAction,
    ): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                when {
                    outcome.code == 0 -> null
                    outcome.code == CANCELLED -> "${action.noun} was cancelled."
                    // The marker's own line only: PowerShell can put serialised
                    // progress records on the same merged stream around it.
                    LAUNCH_FAILED_MARKER in outcome.output ->
                        "The administrator prompt could not be shown: " +
                            outcome.output
                                .substringAfter(LAUNCH_FAILED_MARKER)
                                .lineSequence()
                                .first()
                                .trim()
                    else -> "shoesd ${action.verb} exited with code ${outcome.code}."
                }

            RunOutcome.TimedOut -> "The administrator prompt was not answered in time."
        }

    private fun powerShellQuote(value: String): String = "'" + value.replace("'", "''") + "'"

    private fun encode(script: String): String =
        Base64
            .getEncoder()
            .encodeToString(script.toByteArray(Charsets.UTF_16LE))
}
