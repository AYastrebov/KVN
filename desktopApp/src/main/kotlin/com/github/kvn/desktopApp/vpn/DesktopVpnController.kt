package com.github.kvn.desktopApp.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.advertisedIps
import com.github.kvn.engine.parseShareLink
import com.github.kvn.engine.requirePortHoppingHasLiteralIp
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString

private val log = Logger.withTag("KVN/Desktop")

/**
 * Desktop [VpnController]: the real share-link → YAML → files pipeline, with
 * only the engine behind [DesktopEngine]. Mirrors `IosVpnController`'s
 * shape — the config is generated here and handed over as files, and an
 * engine death after a requested stop is not an error.
 *
 * `device_fd: 0` is a stand-in inherited from the mobile generator; a desktop
 * subprocess wants `device_name:`. That is the engine milestone's change to
 * `ShoesConfigGenerator`, not this class's.
 */
class DesktopVpnController(
    private val engine: DesktopEngine,
    private val paths: DesktopPaths,
    private val engineLog: EngineLog,
    private val scope: CoroutineScope,
) : VpnController {
    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    override val state: StateFlow<VpnState> = _state.asStateFlow()

    /** Desktop has no runtime permissions to warn about — never emits. */
    override val warnings: SharedFlow<VpnWarning> = MutableSharedFlow<VpnWarning>().asSharedFlow()

    /**
     * Serialises [engine]'s `start`/`stop` calls so no implementation ever
     * sees them concurrently — see the contract on [DesktopEngine]. Without
     * this, a `stop()` fired right after `start()` on a multi-threaded
     * dispatcher can interleave with it (observed with [SimulatedEngine]'s
     * non-`@Volatile` script field) — invisible in simulation, a leaked
     * subprocess or extension behind a real engine.
     */
    private val engineLock = Mutex()

    init {
        // UNDISPATCHED so the subscription is live before the constructor
        // returns — an engine event emitted right after start() must not
        // race a collector that has not subscribed yet.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            engine.events.collect(::onEvent)
        }
    }

    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) {
        _state.value = VpnState.Connecting
        val prepared = prepare(shareLink, dns) ?: return
        engineLog.append("start requested for ${prepared.host}:${prepared.port}")
        scope.launch {
            engineLock.withLock {
                // A stop() can be queued right behind this start() and win the
                // lock first, or land while this coroutine was merely waiting
                // for the lock — either way, by the time we hold it the user
                // may have already asked to disconnect. Starting the engine
                // now would leave it running while stop() (and the UI) already
                // believe the tunnel is down. isStopping() — not a stricter
                // "state is still Connecting" — is the right check: a rapid
                // re-connect legitimately queues a second start() behind the
                // first while the state has already moved past Connecting to
                // Connected, and that start must still run.
                if (isStopping()) {
                    engineLog.append("start skipped — a stop was requested first")
                    return@withLock
                }
                runCatching { engine.start(paths) }
                    .onFailure { failure ->
                        // A start failure is the routine case for a real engine — a
                        // missing binary, a missing driver, an unapproved system
                        // extension — not an exceptional one. Mirrors prepare()'s
                        // parse-failure handling: the iOS sibling keeps both under
                        // one try, this controller keeps both ending in Error.
                        log.e(failure) { "Engine failed to start" }
                        engineLog.append("engine failed to start: ${failure.message}")
                        _state.value = VpnState.Error("Failed to start: ${failure.message}", failure)
                    }
            }
        }
    }

    override fun stop() {
        if (_state.value is VpnState.Disconnected) return
        _state.value = VpnState.Disconnecting
        engineLog.append("stop requested")
        scope.launch {
            engineLock.withLock {
                runCatching { engine.stop() }
                    .onFailure { failure ->
                        // The interface documents stop() as "returns once it is
                        // down" — a throw breaks that promise, so we cannot claim
                        // Disconnected without lying. Reporting Error (rather than
                        // silently landing on Disconnected) tells the user a
                        // tunnel may still be up, which is the safer failure: a
                        // wrongly-shown Disconnected could leave them thinking
                        // they are off the VPN when they are not.
                        log.e(failure) { "Engine failed to stop" }
                        engineLog.append("engine failed to stop: ${failure.message}")
                        _state.value =
                            VpnState.Error(
                                "Failed to stop — the tunnel may still be running: ${failure.message}",
                                failure,
                            )
                        return@withLock
                    }
                _state.value = VpnState.Disconnected
            }
        }
    }

    /**
     * Parses the link, generates the config, and writes both files
     * atomically. Returns the parsed config on success, or sets
     * [VpnState.Error] and returns null on failure — kept out of [start] to
     * stay within detekt's `ReturnCount` limit.
     */
    private fun prepare(
        shareLink: String,
        dns: DnsChoice,
    ): ServerConfig? =
        runCatching {
            val config = parseShareLink(shareLink)
            requirePortHoppingHasLiteralIp(config)
            val yaml = ShoesConfigGenerator.generate(config, tunFd = 0, dns = dns)
            writeAtomically(paths.configYaml, yaml)
            writeAtomically(paths.dnsServers, dns.advertisedIps().joinToString(","))
            config
        }.getOrElse { failure ->
            log.e(failure) { "Failed to prepare the tunnel" }
            _state.value = VpnState.Error("Failed to start: ${failure.message}", failure)
            null
        }

    private fun onEvent(event: EngineEvent) {
        when (event) {
            EngineEvent.Running -> {
                // A Running event can land while stop()'s coroutine is still
                // awaiting engine.stop() — a requested disconnect must not be
                // flashed back to Connected. Same guard shape as onDied.
                if (!isStopping()) {
                    engineLog.append("engine running — connected")
                    _state.value = VpnState.Connected()
                }
            }
            is EngineEvent.Traffic ->
                if (_state.value is VpnState.Connected) {
                    _state.value = VpnState.Connected(event.uploadBytes, event.downloadBytes)
                }
            is EngineEvent.Died -> onDied(event.reason)
        }
    }

    /** Mirrors iOS's `checkForError`: a death the user asked for is not an error. */
    private fun onDied(reason: String?) {
        if (isStopping()) return
        val message = reason ?: "The engine stopped unexpectedly"
        engineLog.append("engine died: $message")
        _state.value = VpnState.Error(message)
    }

    /** True while a user-requested stop is in flight or has already landed. */
    private fun isStopping(): Boolean {
        val current = _state.value
        return current is VpnState.Disconnecting || current is VpnState.Disconnected
    }

    private fun writeAtomically(
        target: Path,
        text: String,
    ) {
        val tmp = Path(target.parent ?: paths.root, "${target.name}.tmp")
        runCatching {
            SystemFileSystem.sink(tmp, append = false).buffered().use { it.writeString(text) }
            SystemFileSystem.atomicMove(tmp, target)
        }.onFailure {
            SystemFileSystem.delete(tmp, mustExist = false)
            throw it
        }
    }
}
