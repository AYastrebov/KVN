package com.github.kvn.desktopApp.daemon

import io.grpc.Server
import io.grpc.netty.NettyServerBuilder
import io.netty.channel.EventLoopGroup
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollIoHandler
import io.netty.channel.epoll.EpollServerDomainSocketChannel
import io.netty.channel.kqueue.KQueue
import io.netty.channel.kqueue.KQueueIoHandler
import io.netty.channel.kqueue.KQueueServerDomainSocketChannel
import io.netty.channel.unix.DomainSocketAddress
import io.netty.channel.unix.ServerDomainSocketChannel
import kotlinx.coroutines.runBlocking
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The transport cannot be faked, so this is the one test that binds a real
 * Unix socket. Unlike the macOS plan's version it is not skipped off its
 * platform: grpc-java's Unix-socket support is epoll-based, so Linux is where
 * it is best supported, and the same test proves the kqueue branch on a Mac.
 */
class DaemonChannelTest {
    private val socketDir = Files.createTempDirectory("kvn-daemon-test")
    private val socketPath = socketDir.resolve("test.sock")
    private var server: Server? = null
    private var serverGroup: EventLoopGroup? = null

    @AfterTest
    fun cleanUp() {
        server?.shutdownNow()
        // The group is ours, not gRPC's: a caller-supplied `EventLoopGroup` is
        // never shut down by the server or channel it was handed to (the same
        // rule `DaemonChannel`'s KDoc states for the production side), so
        // without this every run of this class leaks its Netty threads for the
        // life of the test JVM.
        serverGroup?.shutdownGracefully()
        socketPath.deleteIfExists()
        socketDir.deleteIfExists()
    }

    private class HelloOnly : DaemonGrpcKt.DaemonCoroutineImplBase() {
        override suspend fun hello(request: HelloRequest): HelloReply =
            HelloReply
                .newBuilder()
                .setProtocol(1)
                .setDaemonVersion("test")
                .addAllCapabilities(listOf("routes", "dns"))
                .build()
    }

    private fun newServerGroup(): EventLoopGroup =
        MultiThreadIoEventLoopGroup(
            if (Epoll.isAvailable()) EpollIoHandler.newFactory() else KQueueIoHandler.newFactory(),
        )

    private fun serverChannelType(): Class<out ServerDomainSocketChannel> =
        if (Epoll.isAvailable()) {
            EpollServerDomainSocketChannel::class.java
        } else {
            KQueueServerDomainSocketChannel::class.java
        }

    @Test
    fun aNativeTransportIsAvailableOnThisHost() {
        assertTrue(
            Epoll.isAvailable() || KQueue.isAvailable(),
            "neither epoll nor kqueue loaded — the classifier for this platform is missing",
        )
    }

    @Test
    fun connectsToAUnixSocketAndCompletesAnRpc() {
        val group = newServerGroup().also { serverGroup = it }
        server =
            NettyServerBuilder
                .forAddress(DomainSocketAddress(socketPath.toFile()))
                .channelType(serverChannelType())
                .bossEventLoopGroup(group)
                .workerEventLoopGroup(group)
                .addService(HelloOnly())
                .build()
                .start()

        val channel = DaemonChannel.open(socketPath)
        try {
            val reply =
                runBlocking {
                    DaemonGrpcKt.DaemonCoroutineStub(channel).hello(HelloRequest.getDefaultInstance())
                }
            assertEquals(1, reply.protocol)
            assertEquals(listOf("routes", "dns"), reply.capabilitiesList)
        } finally {
            channel.shutdownNow()
        }
    }
}
