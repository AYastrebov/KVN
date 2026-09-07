package com.github.kvn.desktopApp.daemon

import io.grpc.ManagedChannel
import io.grpc.netty.NettyChannelBuilder
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollDomainSocketChannel
import io.netty.channel.epoll.EpollIoHandler
import io.netty.channel.kqueue.KQueue
import io.netty.channel.kqueue.KQueueDomainSocketChannel
import io.netty.channel.kqueue.KQueueIoHandler
import io.netty.channel.unix.DomainSocketAddress
import java.nio.file.Path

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
 * that opens more. A reconnect path must reuse the channel (gRPC reconnects
 * a broken transport itself), not call this again.
 */
object DaemonChannel {
    fun open(socketPath: Path): ManagedChannel {
        val address = DomainSocketAddress(socketPath.toFile())
        val builder = NettyChannelBuilder.forAddress(address)
        return when {
            Epoll.isAvailable() ->
                builder
                    .eventLoopGroup(MultiThreadIoEventLoopGroup(EpollIoHandler.newFactory()))
                    .channelType(EpollDomainSocketChannel::class.java)

            KQueue.isAvailable() ->
                builder
                    .eventLoopGroup(MultiThreadIoEventLoopGroup(KQueueIoHandler.newFactory()))
                    .channelType(KQueueDomainSocketChannel::class.java)

            else ->
                error(
                    "No native Unix-socket transport is available. Netty's epoll and kqueue " +
                        "artifacts are both absent or unloadable for ${System.getProperty("os.arch")}.",
                )
        }.usePlaintext().build()
    }
}
