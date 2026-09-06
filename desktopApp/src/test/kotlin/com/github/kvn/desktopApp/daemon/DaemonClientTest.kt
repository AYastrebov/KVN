package com.github.kvn.desktopApp.daemon

import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.StartReply
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import shoes.daemon.v1.StatusState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import io.grpc.Status as GrpcStatus

class DaemonClientTest {
    private val name = InProcessServerBuilder.generateName()
    private var service: DaemonGrpcKt.DaemonCoroutineImplBase = Unimplemented()
    private val server =
        InProcessServerBuilder
            .forName(name)
            .directExecutor()
            .addService(
                object : DaemonGrpcKt.DaemonCoroutineImplBase() {
                    override suspend fun start(request: StartRequest) = service.start(request)

                    override suspend fun getStatus(request: StatusRequest) = service.getStatus(request)

                    override fun watchStatus(request: StatusRequest): Flow<Status> = service.watchStatus(request)
                },
            ).build()
            .start()
    private val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
    private val client = DaemonClient(channel)

    private open class Unimplemented : DaemonGrpcKt.DaemonCoroutineImplBase()

    @AfterTest
    fun cleanUp() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    @Test
    fun startSendsYamlExcludeAndDns() =
        runTest {
            var seen: StartRequest? = null
            service =
                object : Unimplemented() {
                    override suspend fun start(request: StartRequest): StartReply {
                        seen = request
                        return StartReply.getDefaultInstance()
                    }
                }

            client.start("- device_fd: 0", listOf("203.0.113.7"), listOf("1.1.1.1"))

            assertEquals("- device_fd: 0", seen?.yaml)
            assertEquals(listOf("203.0.113.7"), seen?.excludeList?.toList())
            assertEquals(listOf("1.1.1.1"), seen?.dnsList?.toList())
        }

    @Test
    fun anAlreadyExistsBecomesAlreadyRunning() =
        runTest {
            service =
                object : Unimplemented() {
                    override suspend fun start(request: StartRequest): StartReply =
                        throw StatusException(GrpcStatus.ALREADY_EXISTS.withDescription("a session exists"))
                }

            val failure = assertFailsWith<DaemonFailure> { client.start("x", emptyList(), emptyList()) }
            assertEquals(DaemonFailure.Kind.ALREADY_RUNNING, failure.kind)
        }

    @Test
    fun anInvalidArgumentKeepsTheDaemonsOwnMessage() =
        runTest {
            service =
                object : Unimplemented() {
                    override suspend fun start(request: StartRequest): StartReply =
                        throw StatusException(
                            GrpcStatus.INVALID_ARGUMENT.withDescription("TUN: fake_ip requires udp_enabled"),
                        )
                }

            val failure = assertFailsWith<DaemonFailure> { client.start("x", emptyList(), emptyList()) }
            assertEquals(DaemonFailure.Kind.INVALID_CONFIG, failure.kind)
            assertEquals("TUN: fake_ip requires udp_enabled", failure.message)
        }

    @Test
    fun anUnavailableFromStartBecomesNetworkWithTheDaemonsDetail() =
        runTest {
            service =
                object : Unimplemented() {
                    override suspend fun start(request: StartRequest): StartReply =
                        throw StatusException(
                            GrpcStatus.UNAVAILABLE.withDescription("route add failed: File exists"),
                        )
                }

            val failure = assertFailsWith<DaemonFailure> { client.start("x", emptyList(), emptyList()) }

            assertEquals(DaemonFailure.Kind.NETWORK, failure.kind)
            val message = failure.message.orEmpty()
            assertTrue(message.contains("Could not configure routes or DNS."), message)
            assertTrue(message.contains("route add failed: File exists"), message)
        }

    @Test
    fun watchStatusYieldsEveryTransition() =
        runTest {
            service =
                object : Unimplemented() {
                    override fun watchStatus(request: StatusRequest): Flow<Status> =
                        flowOf(
                            Status.newBuilder().setState(StatusState.STARTING).build(),
                            Status
                                .newBuilder()
                                .setState(StatusState.RUNNING)
                                .setInterface("utun4")
                                .build(),
                        )
                }

            val seen = client.watchStatus().toList()

            assertEquals(listOf(StatusState.STARTING, StatusState.RUNNING), seen.map { it.state })
            assertEquals("utun4", seen[1].getInterface())
        }
}
