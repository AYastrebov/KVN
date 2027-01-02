package com.github.kvn.desktopApp.daemon

import io.grpc.ConnectivityState
import io.grpc.ManagedChannel
import io.grpc.StatusException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withTimeoutOrNull
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Stats
import shoes.daemon.v1.StatsRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import shoes.daemon.v1.StopReplyOutcome
import shoes.daemon.v1.StopRequest
import io.grpc.Status as GrpcStatus

private const val CLIENT_NAME = "KVN"

private const val CONNECT_LIMIT_MS = 500L
private const val CONNECT_CHECK_MS = 10L

/** A working daemon needs up to 20 s, to stop the engine and to put routes and DNS back. */
private const val STOP_LIMIT_MS = 30_000L

/**
 * Tries the socket again at once when the last attempt to connect failed.
 *
 * gRPC spaces its attempts out while nothing listens, up to about two
 * minutes, and fails every call in between without trying, which would keep a
 * daemon that is back unreachable for as long.
 */
@Suppress("RedundantSuspendModifier") // false positive: withTimeoutOrNull suspends
private suspend fun ManagedChannel.connectNow() {
    if (getState(false) != ConnectivityState.TRANSIENT_FAILURE) return
    resetConnectBackoff()
    val _ =
        withTimeoutOrNull(CONNECT_LIMIT_MS) {
            while (getState(false) == ConnectivityState.TRANSIENT_FAILURE) delay(CONNECT_CHECK_MS)
        }
}

/**
 * Six of the daemon's seven RPCs as suspend functions and flows, with every
 * [StatusException] turned into a [DaemonFailure]. `WatchLogs` is deliberately
 * not exposed: nothing in the UI reads the daemon's log stream yet, and a
 * typed method with no caller would only pretend otherwise.
 *
 * Holds only the stub over the caller-supplied channel. [close] is terminal,
 * not a step on a reconnect path — a reconnect reuses the channel (see
 * [DaemonChannel]'s KDoc) rather than building a new client.
 */
class DaemonClient(
    private val channel: ManagedChannel,
) {
    private val stub = DaemonGrpcKt.DaemonCoroutineStub(channel)

    suspend fun hello(): HelloReply =
        call {
            stub.hello(
                HelloRequest
                    .newBuilder()
                    .setClient(CLIENT_NAME)
                    .setClientVersion(appVersion())
                    .build(),
            )
        }

    suspend fun start(
        yaml: String,
        exclude: List<String>,
        dns: List<String>,
    ) {
        try {
            val _ =
                stub.start(
                    StartRequest
                        .newBuilder()
                        .setYaml(yaml)
                        .addAllExclude(exclude)
                        .addAllDns(dns)
                        .build(),
                )
        } catch (e: StatusException) {
            // Re-kind UNAVAILABLE here only: the daemon's contract reserves
            // UNAVAILABLE-from-Start for the routes/DNS revert path — it
            // applied routing or DNS, that failed, and it rolled the attempt
            // back. Every other call keeps the generic UNAVAILABLE ->
            // Kind.UNAVAILABLE mapping in [DaemonFailure.from].
            //
            // That reading is only safe because the transport has already
            // been proven: `ShoesDaemonEngine.start` sends `Hello` on this
            // channel immediately before this call, so a daemon that is
            // simply not there has already failed as UNAVAILABLE-meaning-
            // unreachable and never reaches here. `DaemonChannel.open` does
            // not connect eagerly and nothing else calls `hello()`, so
            // without that handshake `Start` would be the *first* RPC and a
            // stale socket left by a dead daemon would be reported as a
            // routing failure. A second caller of this method owes the same
            // handshake first.
            if (e.status.code == GrpcStatus.Code.UNAVAILABLE) {
                val detail = e.status.description.orEmpty()
                val message =
                    if (detail.isBlank()) {
                        "Could not configure routes or DNS."
                    } else {
                        "Could not configure routes or DNS. $detail"
                    }
                throw DaemonFailure(DaemonFailure.Kind.NETWORK, message, e)
            }
            throw DaemonFailure.from(e)
        }
    }

    /** Limited, since every later start and stop waits for this one. */
    suspend fun stop(): StopReplyOutcome =
        withTimeoutOrNull(STOP_LIMIT_MS) { call { stub.stop(StopRequest.getDefaultInstance()).outcome } }
            ?: throw DaemonFailure(DaemonFailure.Kind.UNAVAILABLE, "The VPN daemon did not answer.")

    suspend fun status(): Status = call { stub.getStatus(StatusRequest.getDefaultInstance()) }

    fun watchStatus(): Flow<Status> =
        stub
            .watchStatus(StatusRequest.getDefaultInstance())
            .catch { throw asFailure(it) }

    fun watchStats(intervalMs: Int): Flow<Stats> =
        stub
            .watchStats(StatsRequest.newBuilder().setIntervalMs(intervalMs).build())
            .catch { throw asFailure(it) }

    /**
     * Terminal: forwards shutdown to the caller's channel, for process end.
     * Never call this on a reconnect path — a reconnect reuses the channel
     * (gRPC reconnects a broken transport on its own; see [DaemonChannel]'s
     * KDoc), it does not tear down and rebuild the client.
     */
    fun close() {
        channel.shutdownNow()
    }

    private suspend fun <T> call(body: suspend () -> T): T =
        try {
            channel.connectNow()
            body()
        } catch (e: StatusException) {
            throw DaemonFailure.from(e)
        }

    private fun asFailure(t: Throwable): Throwable = if (t is StatusException) DaemonFailure.from(t) else t

    // `Implementation-Version` is unset in the jars this module currently
    // produces, so this reads "dev" outside a manifest-stamped build.
    private fun appVersion(): String = javaClass.`package`?.implementationVersion ?: "dev"
}
