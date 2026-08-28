package com.github.kvn.engine

import co.touchlab.kermit.Logger
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Datagram
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.aSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.time.measureTime

private val log = Logger.withTag("KVN/TunnelPing")

/**
 * Round-trip time through the live tunnel, measured with one DNS query.
 *
 * [LatencyProbe]'s TCP connect is the wrong instrument here: a TUN-backed
 * proxy answers the SYN from its own userspace TCP stack and only then dials
 * upstream, so connect() returns in a few milliseconds whatever the path is.
 * A UDP datagram has no local handshake to short-circuit — it goes through
 * the tunnel to the far end and the reply comes back the same way — so the
 * time between sending a query and reading its answer is the real RTT.
 *
 * The query is a minimal A lookup with a random transaction ID; the reply is
 * matched on that ID and nothing else is parsed. Pure suspend function, no
 * shared state.
 */
object TunnelPing {
    private const val DEFAULT_TIMEOUT_MS = 3_000L
    private const val MAX_REASON_LEN = 60
    private const val QUERY_NAME = "cloudflare.com"
    private const val ID_RANGE = 0x10000
    private const val BYTE_MASK = 0xff
    private const val BYTE_SHIFT = 8
    private const val QR_BIT = 0x80
    private const val FLAG_RECURSION_DESIRED: Byte = 0x01
    private const val DNS_HEADER_LEN = 12
    private const val QDCOUNT_LOW_BYTE = 5

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    suspend fun probe(
        host: String,
        port: Int,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): LatencyResult =
        withContext(Dispatchers.Default) {
            val selector = SelectorManager(currentCoroutineContext())
            try {
                val id = Random.nextInt(ID_RANGE)
                val query = buildDnsQuery(id, QUERY_NAME)
                val address = InetSocketAddress(host, port)
                aSocket(selector).udp().connect(address).use { socket ->
                    val elapsed =
                        measureTime {
                            withTimeout(timeoutMs) {
                                socket.send(Datagram(Buffer().apply { write(query) }, address))
                                // Skip anything that is not our answer — a stray
                                // datagram must not be mistaken for a fast reply.
                                do {
                                    val reply = socket.receive().packet.readByteArray()
                                } while (!isDnsResponseFor(reply, id))
                            }
                        }
                    LatencyResult.Healthy(elapsed.inWholeMilliseconds)
                }
            } catch (e: TimeoutCancellationException) {
                log.d { "ping $host:$port timed out after ${timeoutMs}ms" }
                LatencyResult.Dead("timeout")
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.w(e) { "ping $host:$port failed: ${e::class.simpleName}: ${e.message}" }
                LatencyResult.Dead(e.message?.take(MAX_REASON_LEN) ?: e::class.simpleName ?: "error")
            } finally {
                selector.close()
            }
        }

    /** A standard recursive A query for [name], RFC 1035 §4.1. */
    internal fun buildDnsQuery(
        id: Int,
        name: String,
    ): ByteArray {
        // Header: ID, flags (RD), QDCOUNT = 1, AN/NS/AR = 0.
        val header = ByteArray(DNS_HEADER_LEN)
        header[0] = (id shr BYTE_SHIFT).toByte()
        header[1] = id.toByte()
        header[2] = FLAG_RECURSION_DESIRED
        header[QDCOUNT_LOW_BYTE] = 1
        val qname =
            name.split('.').flatMap { label ->
                val bytes = label.encodeToByteArray()
                listOf(bytes.size.toByte()) + bytes.toList()
            } + 0x00.toByte()
        val qtail = byteArrayOf(0x00, 0x01, 0x00, 0x01) // QTYPE = A, QCLASS = IN
        return header + qname.toByteArray() + qtail
    }

    /** True for a reply (QR bit set) carrying transaction [id]. */
    internal fun isDnsResponseFor(
        bytes: ByteArray,
        id: Int,
    ): Boolean {
        if (bytes.size < DNS_HEADER_LEN) return false
        val replyId = ((bytes[0].toInt() and BYTE_MASK) shl BYTE_SHIFT) or (bytes[1].toInt() and BYTE_MASK)
        val isResponse = bytes[2].toInt() and QR_BIT != 0
        return isResponse && replyId == id
    }
}
