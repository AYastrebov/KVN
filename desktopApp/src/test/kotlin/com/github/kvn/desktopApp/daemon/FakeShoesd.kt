package com.github.kvn.desktopApp.daemon

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.session.TunnelPlan
import io.grpc.ManagedChannel
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import shoes.daemon.v1.StartReply
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Stats
import shoes.daemon.v1.StatsRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import shoes.daemon.v1.StatusState
import shoes.daemon.v1.StopReply
import shoes.daemon.v1.StopRequest
import kotlin.coroutines.CoroutineContext
import io.grpc.Status as GrpcStatus

/** How [FakeShoesd] treats the calls made to it. */
internal enum class Reach { ANSWERS, REFUSES, HANGS }

/**
 * A `shoesd` that keeps one session the way the real supervisor does: a Start
 * over a session is refused, a Start reports RUNNING before it returns, and
 * every Stop reports STOPPED, also when nothing was running.
 *
 * The handlers run on [context]. With the test's own dispatcher there, every
 * call completes on the virtual clock, so a test can say what the engine shows
 * at a given millisecond. The generated server otherwise answers from
 * `Dispatchers.Default`, and virtual time runs past a reply still on its way.
 */
internal class FakeShoesd(
    context: CoroutineContext,
) : AutoCloseable {
    /** What the daemon's one session is doing. */
    var status: Status = stopped()
        private set

    /** Whether calls are answered; an open status stream is not affected, see [dropStream]. */
    var reach = Reach.ANSWERS

    /** `Start` calls that began a session. */
    var starts = 0
        private set

    private var stream: Channel<Status>? = null

    private val name = InProcessServerBuilder.generateName()
    private val server =
        InProcessServerBuilder
            .forName(name)
            .directExecutor()
            .addService(Service(context))
            .build()
            .start()
    val channel: ManagedChannel = InProcessChannelBuilder.forName(name).directExecutor().build()

    /** The session changes state, and the open status stream says so. */
    fun transition(to: Status) {
        status = to
        // A stream the client has left takes nothing any more
        val _ = stream?.trySend(to)
    }

    /** The status stream breaks; the session is whatever [status] says. */
    fun dropStream() {
        val _ = stream?.close(StatusException(GrpcStatus.UNAVAILABLE))
        stream = null
    }

    /** The daemon's process ends and takes its session with it. */
    fun die() {
        reach = Reach.REFUSES
        status = stopped()
        dropStream()
    }

    @Suppress("RedundantSuspendModifier") // false positive: awaitCancellation suspends
    private suspend fun reached() {
        when (reach) {
            Reach.ANSWERS -> Unit
            Reach.REFUSES -> throw StatusException(GrpcStatus.UNAVAILABLE)
            Reach.HANGS -> awaitCancellation()
        }
    }

    override fun close() {
        val _ = channel.shutdownNow()
        val _ = server.shutdownNow()
    }

    private inner class Service(
        context: CoroutineContext,
    ) : DaemonGrpcKt.DaemonCoroutineImplBase(context) {
        override suspend fun hello(request: HelloRequest): HelloReply {
            reached()
            return HelloReply
                .newBuilder()
                .setProtocol(PROTOCOL_VERSION)
                .setEngineVersion(MIN_ENGINE)
                .build()
        }

        override suspend fun start(request: StartRequest): StartReply {
            reached()
            if (status.state != StatusState.STOPPED) throw StatusException(GrpcStatus.ALREADY_EXISTS)
            transition(running())
            starts++
            return StartReply.getDefaultInstance()
        }

        override suspend fun stop(request: StopRequest): StopReply {
            reached()
            transition(stopped())
            return StopReply.getDefaultInstance()
        }

        override suspend fun getStatus(request: StatusRequest): Status {
            reached()
            return status
        }

        override fun watchStatus(request: StatusRequest): Flow<Status> {
            if (reach != Reach.ANSWERS) throw StatusException(GrpcStatus.UNAVAILABLE)
            return flow {
                val opened = Channel<Status>(Channel.UNLIMITED)
                stream = opened
                opened.send(status)
                emitAll(opened)
            }
        }

        override fun watchStats(request: StatsRequest): Flow<Stats> = flow { awaitCancellation() }
    }
}

/** A server named by its address, so that nothing here needs a lookup. */
internal const val LITERAL_SERVER = "vless://00000000-0000-0000-0000-000000000000@203.0.113.7:443?security=none"

/** A plan for [LITERAL_SERVER]: 203.0.113.7 to exclude, Cloudflare's pair to advertise. */
internal fun session(): TunnelPlan =
    TunnelPlan.of(
        TunnelPlan.parse(LITERAL_SERVER),
        DnsChoice.Preset(DnsProvider.Cloudflare),
        platformCarriesIpv6 = false,
    )

private fun state(state: StatusState): Status = Status.newBuilder().setState(state).build()

internal fun running(): Status = state(StatusState.RUNNING)

internal fun stopped(reason: String = "requested"): Status =
    Status
        .newBuilder()
        .setState(StatusState.STOPPED)
        .setReason(reason)
        .build()
