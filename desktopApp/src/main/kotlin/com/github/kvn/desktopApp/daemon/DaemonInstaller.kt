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
     * `RedundantSuspendModifier` is a false positive here: the body's only
     * statement is a call to `withContext`, which is itself `suspend` — the
     * rule does not use full type resolution and does not credit calls
     * reached only through a trailing-lambda argument. `suspend` also carries
     * the real intent: a caller on the main dispatcher must not block for up
     * to [INSTALL_TIMEOUT_MINUTES] while a human types a password.
     */
    @Suppress("RedundantSuspendModifier")
    suspend fun install(): Result<Unit> =
        withContext(dispatcher) {
            val bundled =
                binary()
                    ?: return@withContext Result.failure(
                        IllegalStateException(
                            "No bundled daemon: run a packaged build, or install shoesd by hand.",
                        ),
                    )

            runCatching {
                val outcome = runner(elevation.command(bundled))
                val failure = elevation.describe(outcome)
                if (failure != null) {
                    // The manual command travels with every failure. A user
                    // whose desktop runs no authentication agent has no other
                    // way in, and one who cancelled may simply want to read
                    // what they are about to run first.
                    error("$failure\n\nYou can install it yourself with:\n    ${elevation.manualCommand(bundled)}")
                }
            }.onFailure { log.w(it) { "shoesd install failed" } }
        }
}

private fun runProcess(command: List<String>): RunOutcome {
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    return if (process.waitFor(INSTALL_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
        RunOutcome.Exited(process.exitValue())
    } else {
        process.destroy()
        RunOutcome.TimedOut
    }
}
