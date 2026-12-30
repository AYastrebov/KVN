package com.github.kvn.desktopApp.daemon

import io.grpc.Server
import io.grpc.netty.NettyServerBuilder
import io.netty.channel.EventLoopGroup
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.ServerChannel
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollIoHandler
import io.netty.channel.epoll.EpollServerDomainSocketChannel
import io.netty.channel.kqueue.KQueue
import io.netty.channel.kqueue.KQueueIoHandler
import io.netty.channel.kqueue.KQueueServerDomainSocketChannel
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.nio.NioServerDomainSocketChannel
import io.netty.channel.unix.DomainSocketAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeFalse
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import java.net.SocketAddress
import java.net.UnixDomainSocketAddress
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the assertion says when no native transport loaded on a host that should have one. */
private const val NO_TRANSPORT = "neither epoll nor kqueue loaded — the classifier for this platform is missing"

/** Past gRPC's second attempt to connect, at about 1 s, and well before its third, at about 2.6 s. */
private const val OUTAGE_MS = 1400L

/**
 * The transport cannot be faked, so this is the one test that binds a real
 * Unix socket. Unlike the macOS plan's version it is not skipped off its
 * platform: grpc-java's Unix-socket support is epoll-based, so Linux is where
 * it is best supported, the same test proves the kqueue branch on a Mac, and
 * on Windows — which has neither — the JDK's own AF_UNIX channel.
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

    /**
     * Which transport this host actually loaded, resolved once.
     *
     * Mirrors `DaemonChannel.open`'s epoll → kqueue → NIO order rather than an
     * `if/else` that treats "not epoll" as "kqueue". On a host where neither
     * native transport loaded, that else-branch used to build a kqueue group
     * and die inside Netty with an `UnsatisfiedLinkError` whose text depended
     * on which library was probed first.
     *
     * Resolved once, and not per helper, so the event loop group, the channel
     * type and the address cannot disagree about which transport this is.
     */
    private enum class ServerTransport {
        EPOLL,
        KQUEUE,
        NIO,
        ;

        companion object {
            fun current(): ServerTransport =
                when {
                    Epoll.isAvailable() -> EPOLL
                    KQueue.isAvailable() -> KQUEUE
                    else -> NIO
                }
        }
    }

    private fun newServerGroup(transport: ServerTransport): EventLoopGroup =
        MultiThreadIoEventLoopGroup(
            when (transport) {
                ServerTransport.EPOLL -> EpollIoHandler.newFactory()
                ServerTransport.KQUEUE -> KQueueIoHandler.newFactory()
                ServerTransport.NIO -> NioIoHandler.newFactory()
            },
        )

    private fun serverChannelType(transport: ServerTransport): Class<out ServerChannel> =
        when (transport) {
            ServerTransport.EPOLL -> EpollServerDomainSocketChannel::class.java
            ServerTransport.KQUEUE -> KQueueServerDomainSocketChannel::class.java
            ServerTransport.NIO -> NioServerDomainSocketChannel::class.java
        }

    /** Netty's own address type for the native channels; the JDK's for NIO. */
    private fun serverAddress(transport: ServerTransport): SocketAddress =
        when (transport) {
            ServerTransport.NIO -> UnixDomainSocketAddress.of(socketPath)
            ServerTransport.EPOLL, ServerTransport.KQUEUE -> DomainSocketAddress(socketPath.toFile())
        }

    private fun serve(): Server {
        val transport = ServerTransport.current()
        val group = serverGroup ?: newServerGroup(transport).also { serverGroup = it }
        return NettyServerBuilder
            .forAddress(serverAddress(transport))
            .channelType(serverChannelType(transport))
            .bossEventLoopGroup(group)
            .workerEventLoopGroup(group)
            .addService(HelloOnly())
            .build()
            .start()
    }

    /**
     * gRPC spaces its connection attempts out while nothing listens, and fails
     * every call in between. The helper is back between two attempts here, and
     * the next call must reach it rather than wait for the later one.
     */
    @Test
    fun aDaemonThatCameBackIsReachedByTheNextCall() {
        val owned = DaemonChannel.openOwned(socketPath)
        owned.use {
            val client = DaemonClient(it.channel)
            runBlocking {
                val _ = assertFailsWith<DaemonFailure> { client.hello() }
                delay(OUTAGE_MS)
                server = serve()

                assertEquals(1, client.hello().protocol)
            }
        }
    }

    /**
     * The NIO fallback would carry a Linux or macOS host whose native
     * classifier is missing, so a dropped classifier would pass every other
     * test here and quietly cost the native transport. This is what notices.
     * Windows has no native transport to lose.
     */
    @Test
    fun aNativeTransportIsAvailableOnThisHost() {
        assumeFalse(System.getProperty("os.name").orEmpty().startsWith("Windows"))
        assertTrue(Epoll.isAvailable() || KQueue.isAvailable(), NO_TRANSPORT)
    }

    @Test
    fun connectsToAUnixSocketAndCompletesAnRpc() {
        server = serve()

        val channel = DaemonChannel.open(socketPath)
        try {
            // grpc-java's own server accepts any `:authority`, so an RPC
            // completing here says nothing about the one the daemon sees.
            // hyper's h2 does not: it resets a stream whose authority is a
            // socket path, which is what grpc-java derives from the address
            // when nothing overrides it, and that is how every RPC to shoesd
            // 0.8.0 failed on the first live run. The channel reports the
            // authority it will send, so this is the assertion that would
            // have caught it.
            assertEquals("localhost", channel.authority())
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

    /**
     * Review on #31: the update check opens a channel per probe, and through
     * `open` each left an event loop group's threads behind. An owned
     * channel takes its group down with it. Nothing connects here — a
     * channel is lazy — so no server is needed.
     */
    @Test
    fun closingAnOwnedChannelShutsItsEventLoopGroupDown() {
        val owned = DaemonChannel.openOwned(socketPath)
        assertFalse(owned.group.isShuttingDown)
        owned.close()
        assertTrue(owned.channel.isShutdown)
        assertTrue(owned.group.isShuttingDown)
    }
}
