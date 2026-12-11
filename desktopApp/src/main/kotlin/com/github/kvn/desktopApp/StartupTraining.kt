package com.github.kvn.desktopApp

import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.github.kvn.desktopApp.daemon.DaemonChannel
import com.github.kvn.desktopApp.daemon.DaemonClient
import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.storage.DesktopKSafe
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.engine.LogFileStore
import com.github.kvn.storage.ConfigStore
import com.github.kvn.storage.KSafeConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/** Set to `true` by Compose's `createAotArchive` for the one run it makes of the packaged app. */
private const val TRAINING_RUN_PROPERTY = "compose.aot.training-run"

/** KSafe's own switch: keys in a file beside the store, not in the Keychain, DPAPI or the Secret Service. */
private const val KSAFE_VAULT_PROPERTY = "ksafe.jvm.keyVault"

/** How long the window stays up once shown: long enough for the saved servers to load and be drawn. */
private val SETTLE = 3.seconds

/** The build waits for this process without a limit of its own. */
private val GIVE_UP_AFTER = 60.seconds
private const val GAVE_UP_EXIT_CODE = 2

/**
 * Whether this process is the packaging build's training run, which starts
 * the packaged app once so that the JVM can write the classes it loaded into
 * the startup archive (docs/architecture/desktop.md, "The startup archive").
 */
internal fun isTrainingRun(property: (String) -> String? = System::getProperty): Boolean =
    property(TRAINING_RUN_PROPERTY) == "true"

/**
 * Opens KVN as a user's launch does, waits for the window, and exits.
 *
 * It runs on the machine of whoever builds the package, who may well use KVN
 * there, so it shares nothing with the installed one: a directory of its own,
 * deleted afterwards, holding the store, the log and the instance lock; keys
 * in a file there and not in the system's key store; a daemon socket that
 * does not exist. No install or update is offered, and nothing is looked up
 * or probed: the one saved server is an example with latency checks off.
 *
 * The classes are still the real ones — the KSafe store and the gRPC client
 * are what a launch spends much of its class loading on — which is why this
 * is not a window over fakes.
 */
internal fun runTraining(scope: CoroutineScope) {
    giveUpAfterDeadline()
    // The build prints all of this, and the daemon that is not there is logged as an error every second.
    Logger.setMinSeverity(Severity.Assert)
    val dir = Files.createTempDirectory("kvn-training")
    // Not `finally`: leaving the last window ends the process, and nothing after it runs.
    Runtime.getRuntime().addShutdownHook(Thread { SingleInstance.removeTree(dir) })
    val paths = DesktopPaths(Path(dir.toString()))
    val instance = checkNotNull(SingleInstance.acquire(dir)) { "the training directory is already locked" }
    val session =
        openSession(
            engine = ShoesDaemonEngine(DaemonClient(DaemonChannel.open(dir.resolve("absent.sock"))), scope, paths),
            configStore = trainingStore(paths),
            store = LogFileStore(paths.logDir),
            scope = scope,
            uninstaller = null,
        )
    showWindow(session, instance) { exit ->
        println("KVN training run: window up ${sinceProcessStart()?.toMillis()} ms after the process started")
        delay(SETTLE)
        exit()
    }
}

/** KVN's own store in [paths], key and all, with one example server selected and latency checks off. */
internal fun trainingStore(paths: DesktopPaths): ConfigStore {
    val _ = System.setProperty(KSAFE_VAULT_PROPERTY, "software")
    val store = KSafeConfigStore(DesktopKSafe.open(paths))
    runBlocking { store.save(TRAINING_SNAPSHOT) }
    return store
}

internal val TRAINING_SNAPSHOT =
    ConfigSnapshot(
        configs =
            listOf(
                SavedConfig(
                    id = "training",
                    displayName = "Example",
                    shareLink =
                        "vless://00000000-0000-4000-8000-000000000000@vpn.example.com:443" +
                            "?encryption=none&security=tls&sni=vpn.example.com&type=tcp#Example",
                ),
            ),
        selectedId = "training",
        probeLatency = false,
    )

/**
 * Ends a training run whose window never came. `halt`, because the likely
 * cause is a stuck AWT, which `exit` would wait for; the exit code fails the
 * packaging task, where a hang would only look like a slow build.
 */
private fun giveUpAfterDeadline() {
    val _ =
        thread(isDaemon = true, name = "kvn-training-deadline") {
            Thread.sleep(GIVE_UP_AFTER.inWholeMilliseconds)
            System.err.println("KVN's training run did not finish in $GIVE_UP_AFTER")
            Runtime.getRuntime().halt(GAVE_UP_EXIT_CODE)
        }
}

private fun sinceProcessStart(): Duration? =
    ProcessHandle
        .current()
        .info()
        .startInstant()
        .map { Duration.between(it, Instant.now()) }
        .orElse(null)
