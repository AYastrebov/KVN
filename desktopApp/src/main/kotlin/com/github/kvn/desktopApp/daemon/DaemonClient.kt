package com.github.kvn.desktopApp.daemon

import io.grpc.ManagedChannel
import io.grpc.StatusException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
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

private const val CLIENT_NAME = "KVN"

/**
 * The daemon's seven RPCs as suspend functions and flows, with every
 * [StatusException] turned into a [DaemonFailure].
 *
 * Owns nothing but the stub: the channel's lifetime is the caller's, because
 * the engine reconnects without rebuilding this object.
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
        call {
            stub.start(
                StartRequest
                    .newBuilder()
                    .setYaml(yaml)
                    .addAllExclude(exclude)
                    .addAllDns(dns)
                    .build(),
            )
        }
    }

    suspend fun stop(): StopReplyOutcome = call { stub.stop(StopRequest.getDefaultInstance()).outcome }

    suspend fun status(): Status = call { stub.getStatus(StatusRequest.getDefaultInstance()) }

    fun watchStatus(): Flow<Status> =
        stub
            .watchStatus(StatusRequest.getDefaultInstance())
            .catch { throw asFailure(it) }

    fun watchStats(intervalMs: Int): Flow<Stats> =
        stub
            .watchStats(StatsRequest.newBuilder().setIntervalMs(intervalMs).build())
            .catch { throw asFailure(it) }

    fun close() {
        channel.shutdownNow()
    }

    private suspend fun <T> call(body: suspend () -> T): T =
        try {
            body()
        } catch (e: StatusException) {
            throw DaemonFailure.from(e)
        }

    private fun asFailure(t: Throwable): Throwable = if (t is StatusException) DaemonFailure.from(t) else t

    private fun appVersion(): String = javaClass.`package`?.implementationVersion ?: "dev"
}
