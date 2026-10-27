package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import kotlinx.coroutines.withTimeout
import shoes.daemon.v1.StatusState

private val log = Logger.withTag("KVN/Desktop/Update")

/** How long a startup probe of the running daemon may take before KVN gives up on it. */
private const val PROBE_TIMEOUT_MS = 3_000L

/**
 * `0.8.3` → `[0, 8, 3]`, or null when [version] is not dotted numbers. A
 * leading `v` and a pre-release or build suffix (`-rc1`, `+abc`) are ignored:
 * this only has to decide "newer", and shoes releases are plain numbers.
 */
internal fun versionParts(version: String): List<Int>? {
    val core =
        version
            .trim()
            .removePrefix("v")
            .substringBefore('-')
            .substringBefore('+')
    val parts = core.split('.').map { it.toIntOrNull() ?: return null }
    return parts.takeIf { it.isNotEmpty() }
}

/**
 * Whether [candidate] is a later release than [installed]; null when either
 * cannot be read, which is never a reason to offer anything.
 */
internal fun isNewerVersion(
    candidate: String,
    installed: String,
): Boolean? {
    val a = versionParts(candidate)
    val b = versionParts(installed)
    if (a == null || b == null) return null
    val firstDifference =
        (0 until maxOf(a.size, b.size))
            .map { a.getOrElse(it) { 0 } - b.getOrElse(it) { 0 } }
            .firstOrNull { it != 0 }
    return (firstDifference ?: 0) > 0
}

/**
 * Whether to look for an update at all: a platform with a daemon, one
 * listening, and a packaged build with one to offer. Not a build that bundles
 * a local daemon ([BundledDaemon.LOCAL_BUILD]): its [BundledDaemon.VERSION]
 * names the pin, not the binary beside the app, so an offer would promise one
 * version and install another — a downgrade, possibly, and then a wait for a
 * version that never answers.
 */
internal fun shouldLookForUpdate(
    osName: String,
    socketExists: Boolean,
    bundledBinaryPresent: Boolean,
    localBuild: Boolean,
): Boolean = hasDaemon(osName) && socketExists && bundledBinaryPresent && !localBuild

/** What a running daemon said about itself at startup. */
internal data class RunningDaemon(
    val version: String,
    /** A session is up — an adopted tunnel, since this app has started nothing yet. */
    val sessionRunning: Boolean,
)

/** What the update offer shows the user. */
internal interface UpdateDialogs {
    /** The question; true to update. */
    fun ask(running: RunningDaemon): Boolean

    /** A failure the user has to read. */
    fun report(message: String)
}

/** How an update offer ended; for the log and the tests. */
internal enum class UpdateOutcome { NOT_NEEDED, DECLINED, UPDATED, FAILED, DID_NOT_COME_UP }

/**
 * Offers to replace an older installed daemon with the one this app bundles.
 *
 * Until this existed, the app offered an install only when no daemon answered
 * at all, so an installed one never changed: KVN bundled shoes 0.8.2 while
 * 0.8.1 kept running, and the update was a hand-run `sudo shoesd install`.
 *
 * Never a downgrade, and never on a version either side cannot read. Updating
 * is `shoesd install` over the old daemon, which restarts it — and a restart
 * reverts any session — so the question says so when one is up.
 *
 * Every collaborator is a parameter, the way `awaitDaemonSocket`'s are, so
 * the decision is testable without a daemon, a dialog or a password.
 */
internal class DaemonUpdateOffer(
    private val bundledVersion: String,
    /** The running daemon, or null when it did not answer. */
    private val probe: () -> RunningDaemon?,
    private val install: () -> Result<Unit>,
    /** Waits until the daemon answers with this version; false on a timeout. */
    private val awaitVersion: (String) -> Boolean,
    private val dialogs: UpdateDialogs,
    /** Only [HelperUpdateStrings.failed] and [HelperUpdateStrings.notRunning] are read here. */
    private val strings: HelperUpdateStrings,
) {
    fun run(): UpdateOutcome {
        val running = probe()
        return when {
            running == null -> UpdateOutcome.NOT_NEEDED
            isNewerVersion(bundledVersion, running.version) != true -> UpdateOutcome.NOT_NEEDED
            else -> offerTo(running)
        }
    }

    private fun offerTo(running: RunningDaemon): UpdateOutcome {
        log.i { "shoesd ${running.version} is installed and this KVN bundles $bundledVersion" }
        if (!dialogs.ask(running)) return UpdateOutcome.DECLINED
        val installed = install()
        return when {
            installed.isFailure -> {
                dialogs.report("${strings.failed}\n\n${installed.exceptionOrNull()?.message.orEmpty()}".trim())
                UpdateOutcome.FAILED
            }
            // A successful install is not yet the new daemon answering, and the
            // socket alone cannot tell: the old daemon's may still be there.
            !awaitVersion(bundledVersion) -> {
                log.w { "shoesd was updated, but $bundledVersion never answered" }
                dialogs.report(strings.notRunning)
                UpdateOutcome.DID_NOT_COME_UP
            }
            else -> {
                log.i { "shoesd updated to $bundledVersion" }
                UpdateOutcome.UPDATED
            }
        }
    }
}

/**
 * Asks the daemon at [client] for its version and whether a session is up,
 * bounded so a daemon that accepts and never answers cannot hold the app's
 * startup. Null on any failure: no answer is not a reason to update.
 *
 * Logged at debug: after an update this is polled while the daemon restarts,
 * and a refused poll there is the expected answer, not a warning. A daemon
 * that never answers at all is reported by the engine that connects next.
 */
internal suspend fun probeRunningDaemon(client: DaemonClient): RunningDaemon? =
    runCatching {
        withTimeout(PROBE_TIMEOUT_MS) {
            val hello = client.hello()
            val status = client.status()
            RunningDaemon(hello.daemonVersion, status.state == StatusState.RUNNING)
        }
    }.onFailure { log.d(it) { "The daemon did not answer Hello and Status" } }
        .getOrNull()
