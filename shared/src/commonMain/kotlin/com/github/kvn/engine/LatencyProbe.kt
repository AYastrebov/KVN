package com.github.kvn.engine

import co.touchlab.kermit.Logger
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.aSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.measureTime

private val log = Logger.withTag("KVN/Latency")

/**
 * Measures TCP-connect time to a server's `host:port`.
 *
 * The number we return is **pure TCP RTT** — DNS resolution happens up front
 * (outside the timed window) so we measure SYN/SYN-ACK/ACK only. Otherwise
 * shared upstream DNS resolvers serialise parallel probes and inflate
 * measurements with their own variable response time, producing
 * suspiciously-similar values across servers and wide refresh-to-refresh
 * variance.
 *
 * This is monotonic in network distance and good enough for "sort servers by
 * latency"; it's what TCP-ping mode in v2ray-genre clients (e.g. NekoBox) does.
 * We deliberately don't measure TLS handshake: Ktor's multiplatform TLS in
 * 3.4.3 doesn't expose a clean "handshake done" signal that survives the
 * probe's narrow socket lifetime, and a bare TCP connect already
 * differentiates working / unreachable / slow servers.
 *
 * Pure suspend function, no shared state. Caller decides parallelism and
 * lifecycle.
 */
object LatencyProbe {
    private const val DEFAULT_TIMEOUT_MS = 5_000L
    private const val MAX_REASON_LEN = 60

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    suspend fun probe(
        host: String,
        port: Int,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): LatencyResult =
        // Default (not Main) — Ktor's SelectorManager + tcp().connect do
        // synchronous DNS + socket I/O which trips Android StrictMode on
        // viewModelScope's Main dispatcher. Dispatchers.IO would be ideal
        // but isn't accessible in commonMain; Default's worker pool is
        // off-Main, which is what StrictMode actually cares about.
        withContext(Dispatchers.Default) {
            val selector = SelectorManager(currentCoroutineContext())
            try {
                // Pre-resolve hostname OUTSIDE measureTime so DNS cost isn't
                // baked into the latency number. If resolution fails, the
                // resolver returns the original hostname and connect() will
                // surface DNS errors as Dead.
                val ip = resolveHost(host)
                val elapsed =
                    measureTime {
                        withTimeout(timeoutMs) {
                            aSocket(selector).tcp().connect(ip, port).use {
                                // Connection established; close immediately —
                                // we only wanted the round-trip cost.
                            }
                        }
                    }
                LatencyResult.Healthy(elapsed.inWholeMilliseconds)
            } catch (e: TimeoutCancellationException) {
                log.d { "probe $host:$port timed out after ${timeoutMs}ms" }
                LatencyResult.Dead("timeout")
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.w(e) { "probe $host:$port failed: ${e::class.simpleName}: ${e.message}" }
                LatencyResult.Dead(e.message?.take(MAX_REASON_LEN) ?: e::class.simpleName ?: "error")
            } finally {
                selector.close()
            }
        }
}
