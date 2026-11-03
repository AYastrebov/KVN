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

/** `…/KVN.app/Contents/app/resources` is three levels below the bundle. */
private const val BUNDLE_DEPTH = 3

/**
 * `--system` succeeded and `--user-data` did not: the helper is gone, so the
 * failure cannot be worded as "nothing was removed".
 */
class UserDataRemovalException(
    message: String,
) : IllegalStateException(message)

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
    private val runner: (List<String>) -> RunOutcome = ::runProcess,
    private val trash: (File) -> Boolean = ::moveToTrash,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val log = Logger.withTag("MacUninstaller")

    fun helperInstalled(): Boolean = helperInstalled.invoke()

    // withContext is the suspension; detekt's RedundantSuspendModifier does not
    // see through the lambda and flags it.
    @Suppress("RedundantSuspendModifier")
    suspend fun uninstall(choice: UninstallChoice): Result<Unit> =
        withContext(dispatcher) {
            val path =
                script()?.toString()
                    ?: return@withContext Result.failure(
                        IllegalStateException("The uninstaller is missing from this copy of KVN."),
                    )
            // Not helperInstalled(): an earlier attempt can have removed the
            // plist and the binary and then failed on a directory, and a retry
            // must finish that rather than trash the app over it.
            if (systemCleanupPending()) {
                val outcome =
                    attempt { runner(OsascriptElevation.commandFor(scriptCommand(path, "--system"))) }
                        .getOrElse {
                            log.w(it) { "uninstall.sh --system could not be started" }
                            return@withContext Result.failure(
                                IllegalStateException("The uninstaller could not be started: ${it.message}", it),
                            )
                        }
                OsascriptElevation.describe(outcome, DaemonAction.UNINSTALL)?.let {
                    log.w { "uninstall.sh --system failed: $it" }
                    return@withContext Result.failure(IllegalStateException(it))
                }
            }
            if (!choice.keepUserData) {
                val failure =
                    attempt { runner(scriptCommand(path, "--user-data")) }
                        .fold(::userDataFailure) { "Removing your KVN data could not be started: ${it.message}" }
                failure?.let {
                    log.w { "uninstall.sh --user-data failed: $it" }
                    return@withContext Result.failure(UserDataRemovalException(it))
                }
            }
            Result.success(Unit)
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
    mode: String,
): List<String> = listOf("/usr/bin/env", "-u", "KVN_ROOT", "-u", "KVN_UID", "/bin/sh", path, mode)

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
