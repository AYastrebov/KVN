package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import com.github.kvn.desktopApp.vpn.DesktopEngine
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineEvent
import com.github.kvn.desktopApp.vpn.EngineState
import com.github.kvn.desktopApp.vpn.SessionRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import shoes.daemon.v1.StatusState

private const val EVENT_BUFFER = 16
private const val REQUESTED = "requested"
private val log = Logger.withTag("KVN/Desktop/Daemon")

/**
 * A [DesktopEngine] over the `shoesd` privileged daemon.
 *
 * The daemon reports four states and this seam has three events, so two of
 * them map to nothing: `STARTING` and `STOPPING` are intervals the
 * controller is already showing as Connecting and Disconnecting, and
 * re-announcing them would be noise. `STOPPED` splits on its reason — a
 * requested stop is not a death, and only the other kind becomes
 * [EngineEvent.Died].
 */
class ShoesDaemonEngine(
    private val client: DaemonClient,
    private val scope: CoroutineScope,
    private val statsIntervalMs: Int = DEFAULT_STATS_INTERVAL_MS,
) : DesktopEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: Flow<EngineEvent> = _events.asSharedFlow()

    private var watchers: Job? = null

    override suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    ) {
        watchers?.cancelAndJoin()
        val yaml = SystemFileSystem.source(paths.configYaml).buffered().use { it.readString() }
        client.start(
            yaml = yaml,
            exclude = listOf(session.excludeAddress),
            dns = session.dnsServers,
        )
        watchers = scope.launch { watch() }
    }

    override suspend fun stop() {
        // The watchers come down first so the STOPPED this produces is not
        // reported as a death by our own status stream.
        watchers?.cancelAndJoin()
        watchers = null
        client.stop()
    }

    override suspend fun currentState(): EngineState? =
        runCatching {
            val status = client.status()
            EngineState(
                running = status.state == StatusState.RUNNING,
                uploadBytes = status.uploadBytes,
                downloadBytes = status.downloadBytes,
            )
        }.onFailure { log.w(it) { "Could not ask the daemon for its state" } }.getOrNull()

    private suspend fun watch() {
        scope.launch {
            client.watchStats(statsIntervalMs).collect { stats ->
                _events.emit(
                    EngineEvent.Traffic(
                        uploadBytes = stats.uploadBytes,
                        downloadBytes = stats.downloadBytes,
                    ),
                )
            }
        }
        client.watchStatus().collect { status ->
            when (status.state) {
                StatusState.RUNNING -> _events.emit(EngineEvent.Running)
                StatusState.STOPPED ->
                    if (status.reason != REQUESTED && status.reason.isNotBlank()) {
                        _events.emit(EngineEvent.Died(status.reason))
                    }
                else -> Unit
            }
        }
    }

    private companion object {
        const val DEFAULT_STATS_INTERVAL_MS = 1000
    }
}
