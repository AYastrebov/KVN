package com.github.kvn.desktopApp.daemon

import io.grpc.ManagedChannel
import io.grpc.netty.NettyChannelBuilder
import io.netty.channel.EventLoopGroup
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollDomainSocketChannel
import io.netty.channel.epoll.EpollIoHandler
import io.netty.channel.kqueue.KQueue
import io.netty.channel.kqueue.KQueueDomainSocketChannel
import io.netty.channel.kqueue.KQueueIoHandler
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.nio.NioDomainSocketChannel
import io.netty.channel.unix.DomainSocketAddress
import java.net.UnixDomainSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Builds a gRPC channel over a Unix domain socket.
 *
 * Hand-built rather than `ManagedChannelBuilder.forTarget("unix://…")`
 * because grpc-java's `UdsNettyChannelProvider` reports itself available only
 * when Netty's epoll channel type loaded. On Linux that is exactly what
 * happens and the built-in provider would work; naming the transport
 * explicitly is what lets the same code serve macOS, where the provider is
 * inert and a `unix://` target resolves and then never connects.
 *
 * The choice is made by asking Netty what loaded, not by reading `os.name`.
 * That is not a stylistic preference: `Epoll.isAvailable()` is false on a
 * Linux host whose native artifact is missing for its architecture, and an
 * OS-name branch would answer "epoll" there and fail later with something
 * unreadable. This is also why it does not count against the spec's rule that
 * one place branches on the operating system — nothing here decides what the
 * app *does*.
 *
 * `usePlaintext` is not a weakening: a Unix socket has no network hop to
 * protect, and the daemon authenticates by the socket's peer credentials
 * rather than by TLS. Adding TLS here would secure nothing and add a
 * certificate to manage.
 *
 * Every branch pins the HTTP/2 `:authority` to [AUTHORITY]. Without it
 * grpc-java derives one from the address's `toString()`, which for a Unix
 * socket is its path — and `/var/run/shoesd/shoesd.sock` is not a URI
 * authority. hyper's h2 server parses the pseudo-header as one and answers a
 * stream it cannot parse with `RST_STREAM(PROTOCOL_ERROR)` before tonic ever
 * sees the request, so every RPC — `Hello` included — failed with that error
 * and nothing reached the daemon's log. Measured against shoesd 0.8.0 on
 * Fedora, the first time this client met the real daemon; the in-process
 * grpc-java server the unit tests use accepts any authority, which is why
 * they never caught it. The NIO branch below carried the override from the
 * start for the Windows path; the native branches did not.
 *
 * The group is a `MultiThreadIoEventLoopGroup` over the transport's own
 * `IoHandlerFactory`, not the transport-named `EpollEventLoopGroup` /
 * `KQueueEventLoopGroup`. Those are Netty 4.2 deprecations — 4.2 unified every
 * transport behind one group type that takes the handler as a parameter, and
 * the named subclasses survive only as thin aliases of exactly this call.
 *
 * [open] is once-per-process: the event loop group it creates is
 * caller-supplied as far as grpc-java is concerned, so `shutdownNow` on the
 * channel never stops it — its threads die with the process, which is fine
 * for the one channel the composition root opens and a leak for anything
 * that opens more — which [openOwned] is for. A reconnect path must reuse the
 * channel (gRPC reconnects a broken transport itself), not call this again.
 */
object DaemonChannel {
    fun open(socketPath: Path): ManagedChannel = openOwned(socketPath).channel

    /**
     * A channel together with the event loop group it runs on, for a caller
     * that opens more than one: [OwnedChannel.close] shuts down both. The
     * startup update check probes the daemon once, and again every half
     * second while an updated one restarts; through [open] each probe would
     * leave a group's threads behind for the rest of the session.
     */
    fun openOwned(socketPath: Path): OwnedChannel {
        val address = DomainSocketAddress(socketPath.toFile())
        val builder = NettyChannelBuilder.forAddress(address)
        val group: EventLoopGroup
        val configured =
            when {
                Epoll.isAvailable() -> {
                    group = MultiThreadIoEventLoopGroup(EpollIoHandler.newFactory())
                    builder.eventLoopGroup(group).channelType(EpollDomainSocketChannel::class.java)
                }

                KQueue.isAvailable() -> {
                    group = MultiThreadIoEventLoopGroup(KQueueIoHandler.newFactory())
                    builder.eventLoopGroup(group).channelType(KQueueDomainSocketChannel::class.java)
                }

                else -> return openNio(socketPath)
            }
        return OwnedChannel(configured.overrideAuthority(AUTHORITY).usePlaintext().build(), group)
    }

    /**
     * The JDK's own AF_UNIX support (JDK 16+), through Netty's NIO channel.
     *
     * This is the Windows transport: Windows 10 1803 and later have AF_UNIX
     * sockets, and neither epoll nor kqueue exists there. It is also the
     * fallback on a Linux or macOS host whose native artifact did not load,
     * which used to be a hard failure here.
     *
     * A different address type from the native branches — the JDK's
     * [UnixDomainSocketAddress], not Netty's `DomainSocketAddress` — because
     * `NioDomainSocketChannel` hands the address straight to a JDK
     * `SocketChannel`. The authority override is the same one every branch
     * applies; see [open].
     *
     * Throws when the JDK cannot open an AF_UNIX channel at all — a Windows
     * older than 1803 — which `selectEngine` already turns into a refusal
     * to connect rather than a dead app.
     */
    private fun openNio(socketPath: Path): OwnedChannel {
        val group = MultiThreadIoEventLoopGroup(NioIoHandler.newFactory())
        val channel =
            NettyChannelBuilder
                .forAddress(UnixDomainSocketAddress.of(socketPath))
                .eventLoopGroup(group)
                .channelType(NioDomainSocketChannel::class.java)
                .overrideAuthority(AUTHORITY)
                .usePlaintext()
                .build()
        return OwnedChannel(channel, group)
    }

    private const val AUTHORITY = "localhost"
}

/** A channel and the event loop group only it uses; see [DaemonChannel.openOwned]. */
class OwnedChannel(
    val channel: ManagedChannel,
    internal val group: EventLoopGroup,
) : AutoCloseable {
    override fun close() {
        channel.shutdownNow()
        group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS)
    }
}
