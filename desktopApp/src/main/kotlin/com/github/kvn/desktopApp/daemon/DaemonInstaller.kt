package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

private val log = Logger.withTag("KVN/Desktop/Installer")

/**
 * How long to wait for the elevated helper.
 *
 * Generous, because a human is typing a password into it. Bounded, because
 * without a polkit agent `pkexec` waits on a terminal that does not exist and
 * would otherwise never return — the timeout is the only thing between the
 * user and a spinner that never stops.
 */
private const val INSTALL_TIMEOUT_MINUTES = 2L

/**
 * Installs `shoesd` as a privileged system daemon, once, through the
 * platform's own administrator prompt.
 *
 * The daemon then copies *itself* to a root-owned location rather than being
 * run from the app bundle, which a user can write to. That rule lives in
 * `shoesd install`; this class only raises the prompt.
 */
internal class DaemonInstaller(
    private val elevation: Elevation = Elevation.forOs(System.getProperty("os.name").orEmpty()),
    private val binary: () -> Path? = DaemonPaths::bundledBinary,
    private val runner: (List<String>) -> RunOutcome = ::runProcess,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun isInstalled(): Boolean = Files.exists(DaemonPaths.socket)

    /**
     * Installs the bundled daemon, or updates an older one: `shoesd install`
     * over an installed daemon replaces it.
     */
    suspend fun install(): Result<Unit> = run(DaemonAction.INSTALL)

    /**
     * `shoesd uninstall` through the same prompt. Run from the bundled copy:
     * the verb removes the *installed* daemon, its job and its files, and any
     * copy of the binary can ask for that.
     */
    suspend fun uninstall(): Result<Unit> = run(DaemonAction.UNINSTALL)

    /**
     * `RedundantSuspendModifier` is a false positive here: the body's only
     * statement is a call to `withContext`, which is itself `suspend` — the
     * rule does not use full type resolution and does not credit calls
     * reached only through a trailing-lambda argument. `suspend` also carries
     * the real intent: a caller on the main dispatcher must not block for up
     * to [INSTALL_TIMEOUT_MINUTES] while a human types a password.
     */
    @Suppress("RedundantSuspendModifier")
    private suspend fun run(action: DaemonAction): Result<Unit> =
        withContext(dispatcher) {
            val bundled =
                binary()
                    ?: return@withContext Result.failure(
                        IllegalStateException(
                            "No bundled daemon: run a packaged build, or run shoesd ${action.verb} by hand.",
                        ),
                    )

            runCatching {
                val absolute = bundled.toAbsolutePath().toString()
                val outcome = runner(elevation.command(absolute, action))
                val failure = elevation.describe(outcome, action)
                if (failure != null) {
                    // The manual command travels with every failure. A user
                    // whose desktop runs no authentication agent has no other
                    // way in, and one who cancelled may simply want to read
                    // what they are about to run first.
                    error("$failure\n\nYou can do it yourself with:\n    ${elevation.manualCommand(absolute, action)}")
                }
            }.onFailure { log.w(it) { "shoesd ${action.verb} failed" } }
        }
}

/**
 * How long to let a killed helper notice, before insisting.
 *
 * Only bounds the tidy-up after a timeout that has already cost two minutes;
 * nothing waits on it in the normal case.
 */
private const val KILL_GRACE_MS = 500L

/**
 * Runs the elevated command, draining what it says while it says it.
 *
 * The drain is not tidiness. `redirectErrorStream(true)` merges both streams
 * into one pipe with a kernel buffer of about 64 KiB, and a child that fills
 * it blocks in `write` until somebody reads — forever, if nobody does.
 * `shoesd install` runs `systemctl daemon-reload`, `systemctl enable --now`
 * and `restorecon`, and a `restorecon` that finds a relabel to do is chatty
 * enough to reach that. The install would then complete everywhere except in
 * this process, which would sit out the full [INSTALL_TIMEOUT_MINUTES] and
 * tell the user no authentication agent answered.
 *
 * A daemon reader thread rather than a redirect to a temp file: the text is
 * wanted in memory anyway (see [RunOutcome.Exited.output]), a temp file for a
 * root-run child raises its own ownership questions, and a daemon thread
 * cannot hold the JVM open if the read ever outlives the wait.
 */
internal fun runProcess(command: List<String>): RunOutcome {
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val collected = StringBuilder()
    val reader =
        Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine {
                    synchronized(collected) { collected.appendLine(it) }
                }
            }
        }.apply {
            isDaemon = true
            name = "shoesd-install-output"
            start()
        }

    val exited = process.waitFor(INSTALL_TIMEOUT_MINUTES, TimeUnit.MINUTES)
    if (!exited) {
        // destroy() sends SIGTERM to `pkexec`/`osascript`, never to the root
        // child they spawned — an unprivileged process cannot signal a root
        // one, and there is no handle to it here in any case. So the helper
        // may well go on to finish the install after this returns; that is
        // why a timeout is reported as "nothing answered", not as "nothing
        // happened", and why the socket is polled afterwards rather than
        // assumed absent.
        process.destroy()
        if (!process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS)) process.destroyForcibly()
    }
    reader.join(KILL_GRACE_MS)
    val output = synchronized(collected) { collected.toString() }
    return if (exited) RunOutcome.Exited(process.exitValue(), output) else RunOutcome.TimedOut
}
