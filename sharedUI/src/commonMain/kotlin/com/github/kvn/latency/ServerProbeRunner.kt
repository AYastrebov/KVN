package com.github.kvn.latency

import com.github.kvn.engine.LatencyProbe
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.isUdpTransport
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.configOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlin.concurrent.Volatile
import kotlin.time.Clock

private const val DEFAULT_TIMEOUT_MS = 5_000L
private const val DEFAULT_MAX_CONCURRENT = 32

/**
 * Orchestrates parallel TCP+TLS-handshake probes across a list of saved configs.
 *
 * Each call to [runProbeRound] is cancel-and-restart: any in-flight round is
 * cancelled before the new one launches, so a refresh-button rapid-tap doesn't
 * race two rounds in the result map.
 *
 * `probeFn` is injected so unit tests can drive synthetic timing/results
 * without touching real sockets. Default delegates to [LatencyProbe.probe].
 */
class ServerProbeRunner(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val probeFn: suspend (host: String, port: Int, timeoutMs: Long) -> LatencyResult =
        LatencyProbe::probe,
) {
    private val mutableResults = MutableStateFlow<Map<String, LatencyResult>>(emptyMap())
    val results: StateFlow<Map<String, LatencyResult>> = mutableResults.asStateFlow()

    private val mutableLastRoundCompletedAt = MutableStateFlow<Long?>(null)
    val lastRoundCompletedAt: StateFlow<Long?> = mutableLastRoundCompletedAt.asStateFlow()

    @Volatile
    private var currentRound: Job? = null

    fun runProbeRound(configs: List<SavedConfig>) {
        currentRound?.cancel()
        if (configs.isEmpty()) {
            // Trigger 2's freshness window keys off lastRoundCompletedAt — even
            // an empty round must mark "we tried" so the next disconnect doesn't
            // immediately probe an empty list again.
            mutableLastRoundCompletedAt.value = Clock.System.now().toEpochMilliseconds()
            return
        }
        // UDP-transport configs are never probed (see [isUdpTransport]), so they
        // must not flash a spinner on the way to staying blank.
        mutableResults.update { prev ->
            prev +
                configs
                    .filterNot { it.configOrNull()?.isUdpTransport == true }
                    .associate { it.id to LatencyResult.Measuring }
        }
        currentRound =
            scope.launch {
                val semaphore = Semaphore(maxConcurrent)
                val total = configs.size
                val completionMutex = Mutex()
                var completed = 0
                configs
                    .map { cfg ->
                        async {
                            semaphore.withPermit {
                                val result =
                                    cfg.configOrNull()?.let { parsed ->
                                        // NotMeasured, not Dead: we declined to
                                        // ask, which is not the same as asking
                                        // and getting no answer. It also keeps
                                        // these out of the Dead sort bucket.
                                        if (parsed.isUdpTransport) {
                                            LatencyResult.NotMeasured
                                        } else {
                                            probeFn(parsed.host, parsed.port, timeoutMs)
                                        }
                                    } ?: LatencyResult.Dead("invalid url")
                                // When the last probe finishes, publish the
                                // round-completion timestamp BEFORE the final
                                // result update so observers waiting on
                                // [results] can rely on [lastRoundCompletedAt]
                                // already being set.
                                val isLast =
                                    completionMutex.withLock {
                                        ++completed == total
                                    }
                                if (isLast) {
                                    currentCoroutineContext().ensureActive()
                                    mutableLastRoundCompletedAt.value =
                                        Clock.System.now().toEpochMilliseconds()
                                }
                                currentCoroutineContext().ensureActive()
                                mutableResults.update { it + (cfg.id to result) }
                            }
                        }
                    }.awaitAll()
            }
    }

    /**
     * Stop measuring and forget what was measured — what "turn latency off"
     * means to someone looking at the list. Cancelling alone would leave the
     * last round's values on the rows, and any row still mid-probe stuck
     * showing its spinner.
     */
    fun stopAndClear() {
        cancelOngoing()
        mutableResults.value = emptyMap()
    }

    fun cancelOngoing() {
        currentRound?.cancel()
        currentRound = null
    }
}
