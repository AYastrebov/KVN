package com.github.kvn.engine

import co.touchlab.kermit.Logger
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.aSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val log = Logger.withTag("KVN/ProxyHost")

/** How long each address has to accept a TCP connection; shoes' own connect waits 10 s. */
private const val PROBE_TIMEOUT_MS = 5_000L

/**
 * The literal address the engine must be handed for the proxy, from a
 * hostname or a literal in the link — strict, where [resolveHost] is lenient.
 *
 * Every connect pipeline resolves the proxy before the tunnel is up, excludes
 * that literal from the tunnel, and hands the engine the same literal
 * ([withResolvedHost]). A name that does not resolve must therefore fail
 * here, with the platform's own reason (an `UnknownHostException` says why),
 * rather than travel on as a hostname the daemon refuses with a message
 * about its wire field, or that the engine resolves through the tunnel it
 * is bringing up. Cancellation propagates: a stop that lands during the
 * lookup must not be followed by a start.
 *
 * A literal is recognised by [isStrictIpLiteral], a real address in either
 * family — not by "contains a colon", which would wave `not:an:ip` through.
 * IPv4 is preferred among the answers; see [preferIpv4].
 *
 * With [tcpPort] set — the proxy is reached over TCP ([isUdpTransport] is
 * false) — a name with several addresses has them tried at once, and the
 * first to accept a connection is the one used ([pickProxyAddress]). Pinning
 * one literal is what lets the platform exclude it from the tunnel, but it
 * also takes away the fallback every browser has: a dead first A record
 * then fails every connect. When none answers, the choice is the
 * resolver's, as before, and the engine reports why it could not connect.
 * A UDP proxy has no connect to try, so it keeps the resolver's choice.
 *
 * iOS's [lookupHost] throws: not to be called there until it resolves.
 */
suspend fun resolveProxyHost(
    host: String,
    tcpPort: Int? = null,
): String {
    if (isStrictIpLiteral(host)) return host
    val answers = lookupHost(host)
    val preferred = preferIpv4(answers) ?: error("no address for $host")
    val picked = tcpPort?.let { port -> pickProxyAddress(answers) { tcpConnects(it, port) } }
    when {
        tcpPort == null -> Unit
        picked == null -> log.w { "$host: none of $answers accepted a connection on $tcpPort; using $preferred" }
        picked != preferred -> log.i { "$host: $picked answered first among $answers" }
    }
    return picked ?: preferred
}

/**
 * The address among [answers] to dial: IPv4 ones if there are any, else
 * IPv6 — the family [preferIpv4] would pick from, so the exclusion route
 * stays the one the platform can afford. One address is returned as it is,
 * unprobed: there is nothing to choose, and a connect would only add a
 * round trip to every start. Several are probed all at once with
 * [reachable], and the first to say yes wins; the rest are cancelled. Null
 * when none does.
 */
internal suspend fun pickProxyAddress(
    answers: List<String>,
    reachable: suspend (String) -> Boolean,
): String? {
    val family = answers.filter { ':' !in it }.ifEmpty { answers }.distinct()
    if (family.size < 2) return family.firstOrNull()
    return coroutineScope {
        val winner = CompletableDeferred<String?>()
        val probes = family.map { address -> launch { if (reachable(address)) winner.complete(address) } }
        launch {
            probes.joinAll()
            winner.complete(null)
        }
        winner.await().also { coroutineContext.cancelChildren() }
    }
}

/** Whether [address] accepts a TCP connection on [port] within [PROBE_TIMEOUT_MS]; closed at once. */
@Suppress("TooGenericExceptionCaught")
private suspend fun tcpConnects(
    address: String,
    port: Int,
): Boolean =
    // Default rather than Main: Ktor's connect does socket I/O that trips
    // Android's StrictMode, as in LatencyProbe.
    withContext(Dispatchers.Default) {
        val selector = SelectorManager(currentCoroutineContext())
        try {
            withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                aSocket(selector).tcp().connect(address, port).use { }
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.d { "$address:$port: ${e::class.simpleName}: ${e.message}" }
            false
        } finally {
            selector.close()
        }
    }
