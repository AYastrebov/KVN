package com.github.kvn.desktopApp.daemon

import io.grpc.Server
import io.grpc.netty.NettyServerBuilder
import io.netty.channel.EventLoopGroup
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollEventLoopGroup
import io.netty.channel.epoll.EpollServerDomainSocketChannel
import io.netty.channel.kqueue.KQueue
import io.netty.channel.kqueue.KQueueEventLoopGroup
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

    @AfterTest
    fun cleanUp() {
        server?.shutdownNow()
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

    private fun serverGroup(): EventLoopGroup =
        if (Epoll.isAvailable()) EpollEventLoopGroup() else KQueueEventLoopGroup()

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
        val group = serverGroup()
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
