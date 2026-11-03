package com.github.kvn.desktopApp.uninstall

import co.touchlab.kermit.Logger
import com.github.kvn.desktopApp.daemon.DaemonAction
import com.github.kvn.desktopApp.daemon.DaemonPaths
import com.github.kvn.desktopApp.daemon.OsascriptElevation
import com.github.kvn.desktopApp.daemon.RunOutcome
import com.github.kvn.desktopApp.daemon.UNINSTALL_SCRIPT
import com.github.kvn.desktopApp.daemon.installerSaid
import com.github.kvn.desktopApp.daemon.runProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

private const val LAUNCH_DAEMON_PLIST = "Library/LaunchDaemons/com.shoesproxy.daemon.plist"
private const val HELPER_BINARY = "Library/PrivilegedHelperTools/shoesd"
private const val SOCKET_DIR = "var/run/shoesd"
private const val LOG_DIR = "var/log/shoesd"
private const val DB_DIR = "var/db/shoesd"

/** The revert record `uninstall.sh` keeps on purpose; see the script's header. */
private const val REVERT_RECORD = "applied.json"

/**
 * `uninstall.sh --system`'s exit code for a removal that succeeded but kept
 * the revert record; see the script's header.
 */
internal const val RECORD_KEPT_EXIT = 3

/** `osascript`'s exit code for any AppleScript error, a failed `do shell script` among them. */
private const val OSASCRIPT_ERROR = 1

/**
 * How `do shell script` reports a non-zero exit: osascript prints
 * `<pos>: execution error: <the command's stderr, or stdout> (<status>)`.
 */
private val SHELL_STATUS = Regex("""execution error:[\s\S]*\((-?\d+)\)\s*$""")

/** `…/KVN.app/Contents/app/resources` is three levels below the bundle. */
private const val BUNDLE_DEPTH = 3

/**
 * `--system` succeeded and `--user-data` did not: the helper is gone, so the
 * failure cannot be worded as "nothing was removed".
 */
class UserDataRemovalException(
    message: String,
) : IllegalStateException(message)

/** What a successful uninstall leaves the user to know. */
data class UninstallReport(
    /**
     * The revert record was kept: routes or DNS from the last session may
     * not have been restored, and the daemon that would restore them is gone.
     */
    val routesMayRemain: Boolean = false,
)

/** Whether the user keeps their saved configs and settings through the removal. */
data class UninstallChoice(
    val keepUserData: Boolean,
)

/**
 * Removes KVN from a Mac: the root daemon, optionally the user's data, then the
 * app bundle itself.
 *
 * The bundled `uninstall.sh` runs as root behind one administrator prompt. That
 * carries the same trust as today's `shoesd install` from the bundle: the user
 * authenticates at that moment, for that script. The script is never exec'd
 * directly (it ships without the executable bit), always as `/bin/sh <script>`.
 *
 * The bundle is trashed while KVN is still running, and KVN exits straight
 * after. `Desktop.moveToTrash` needs no permission prompt, where Finder via
 * AppleScript would.
 */
internal class MacUninstaller(
    private val script: () -> Path? = { DaemonPaths.bundledResource(UNINSTALL_SCRIPT) },
    private val helperInstalled: () -> Boolean = { macHelperInstalled(Paths.get("/")) },
    private val systemCleanupPending: () -> Boolean = { macSystemCleanupPending(Paths.get("/")) },
    private val revertRecordKept: () -> Boolean = { macRevertRecordKept(Paths.get("/")) },
    private val runner: (List<String>) -> RunOutcome = ::runProcess,
    private val trash: (File) -> Boolean = ::moveToTrash,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val log = Logger.withTag("MacUninstaller")

    fun helperInstalled(): Boolean = helperInstalled.invoke()

    // withContext is the suspension; detekt's RedundantSuspendModifier does not
    // see through the lambda and flags it.
    @Suppress("RedundantSuspendModifier")
    suspend fun uninstall(choice: UninstallChoice): Result<UninstallReport> =
        withContext(dispatcher) {
            val path =
                script()?.toString()
                    ?: return@withContext Result.failure(
                        IllegalStateException("The uninstaller is missing from this copy of KVN."),
                    )
            // Not helperInstalled(): an earlier attempt can have removed the
            // plist and the binary and then failed on a directory, and a retry
            // must finish that rather than trash the app over it.
            // A retry after a kept record skips --system, so the record is
            // looked for directly then: the warning must not be lost on it.
            val routesMayRemain: Boolean
            if (systemCleanupPending()) {
                val outcome =
                    attempt { runner(OsascriptElevation.commandFor(scriptCommand(path, "--system"))) }
                        .getOrElse {
                            log.w(it) { "uninstall.sh --system could not be started" }
                            return@withContext Result.failure(
                                IllegalStateException("The uninstaller could not be started: ${it.message}", it),
                            )
                        }
                // Not describe() first: exit 3 is a success here, and only here.
                routesMayRemain = recordKept(outcome)
                if (routesMayRemain) {
                    log.w { "uninstall.sh --system kept the revert record; routes or DNS may remain" }
                } else {
                    OsascriptElevation.describe(outcome, DaemonAction.UNINSTALL)?.let {
                        log.w { "uninstall.sh --system failed: $it" }
                        return@withContext Result.failure(IllegalStateException(it))
                    }
                }
            } else {
                routesMayRemain = revertRecordKept()
            }
            if (!choice.keepUserData) {
                val failure =
                    // The running app holds instance.lock and removes it itself on exit.
                    attempt { runner(scriptCommand(path, "--user-data", "--keep-instance-lock")) }
                        .fold(::userDataFailure) { "Removing your KVN data could not be started: ${it.message}" }
                failure?.let {
                    log.w { "uninstall.sh --user-data failed: $it" }
                    return@withContext Result.failure(UserDataRemovalException(it))
                }
            }
            Result.success(UninstallReport(routesMayRemain))
        }

    /**
     * Moves the running app's bundle to the Trash. False when there is none,
     * the move fails, or the root daemon is still installed: the class never
     * trashes the app with the daemon left behind.
     */
    fun trashBundle(): Boolean {
        val bundle = appBundle(script()?.parent)
        return !helperInstalled() && bundle != null && trash(bundle.toFile())
    }

    /** Runs one step, turning a launch error into a failure; a cancellation still propagates. */
    private inline fun attempt(step: () -> RunOutcome): Result<RunOutcome> =
        runCatching(step).onFailure { if (it is CancellationException) throw it }

    private fun recordKept(outcome: RunOutcome): Boolean =
        outcome is RunOutcome.Exited &&
            (
                outcome.code == RECORD_KEPT_EXIT ||
                    outcome.code == OSASCRIPT_ERROR &&
                    shellStatus(outcome.output) == RECORD_KEPT_EXIT
            )

    private fun userDataFailure(outcome: RunOutcome): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                if (outcome.code == 0) {
                    null
                } else {
                    // Every line, not the last: that is the script's
                    // "Some steps failed" summary, and the step is above it.
                    installerSaid(outcome.output)
                        ?: "Removing your KVN data failed with code ${outcome.code}."
                }

            RunOutcome.TimedOut -> "Removing your KVN data did not finish in time."
        }
}

/**
 * `uninstall.sh` reads `KVN_ROOT` and `KVN_UID` as test hooks, and `do shell
 * script … with administrator privileges` inherits the caller's environment:
 * both are unset, so a stray value can never redirect a root run.
 */
internal fun scriptCommand(
    path: String,
    vararg args: String,
): List<String> = listOf("/usr/bin/env", "-u", "KVN_ROOT", "-u", "KVN_UID", "/bin/sh", path) + args

/** The exit status of the command behind a failed `do shell script`, or null when [output] is not one. */
internal fun shellStatus(output: String): Int? =
    SHELL_STATUS
        .find(output.trim())
        ?.groupValues
        ?.get(1)
        ?.toIntOrNull()

/** True if either of the root daemon's files exists under [root]. */
internal fun macHelperInstalled(root: Path): Boolean =
    Files.exists(root.resolve(LAUNCH_DAEMON_PLIST)) || Files.exists(root.resolve(HELPER_BINARY))

/**
 * True while `uninstall.sh --system` has something left to do under [root]:
 * the daemon's plist or binary, its socket or log directory, or anything in
 * `var/db/shoesd` besides the revert record the script keeps on purpose. A
 * `var/db/shoesd` that cannot be listed counts as pending: it cannot be shown
 * to hold only that record.
 */
internal fun macSystemCleanupPending(root: Path): Boolean =
    macHelperInstalled(root) ||
        Files.exists(root.resolve(SOCKET_DIR)) ||
        Files.exists(root.resolve(LOG_DIR)) ||
        databaseCleanupPending(root.resolve(DB_DIR))

/**
 * True when the revert record `uninstall.sh` keeps is under [root]. One that
 * cannot be seen counts as absent: an unreadable `var/db/shoesd` is already
 * pending cleanup, so `--system` runs and reports the record itself.
 */
internal fun macRevertRecordKept(root: Path): Boolean =
    runCatching { Files.exists(root.resolve(DB_DIR).resolve(REVERT_RECORD)) }.getOrDefault(false)

private fun databaseCleanupPending(db: Path): Boolean =
    Files.exists(db) &&
        runCatching {
            Files.list(db).use { entries -> entries.anyMatch { it.fileName.toString() != REVERT_RECORD } }
        }.getOrDefault(true)

/** The `.app` three parents above [resourcesDir], or null when it is not inside one. */
internal fun appBundle(resourcesDir: Path?): Path? {
    val bundle = generateSequence(resourcesDir) { it.parent }.drop(BUNDLE_DEPTH).firstOrNull()
    return bundle?.takeIf { it.fileName?.toString()?.endsWith(".app") == true }
}

internal fun moveToTrash(file: File): Boolean =
    runCatching {
        val desktop = Desktop.getDesktop()
        desktop.isSupported(Desktop.Action.MOVE_TO_TRASH) && desktop.moveToTrash(file)
    }.getOrDefault(false)
