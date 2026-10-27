package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NotificationGateTest {
    /** The notification shade as the gate sees it: posts, foreground frames, removals and detaches, in order. */
    private class FakeShade {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

        /** Set to hold every post inside the poster until [release]. */
        @Volatile var holdPosts = false
        val postEntered = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun post(state: VpnState) {
            events += "post ${state::class.simpleName}"
            if (holdPosts) {
                postEntered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            events += "posted"
        }

        fun foreground(state: VpnState) {
            events += "foreground ${state::class.simpleName}"
        }

        fun stopForeground(keepNotification: Boolean) {
            events += if (keepNotification) "detach" else "remove"
        }
    }

    private fun gate(shade: FakeShade) =
        NotificationGate(post = shade::post, foreground = shade::foreground, stopForeground = shade::stopForeground)

    @Test
    fun `an exit waits for a post in flight before it removes the notification`() {
        val shade = FakeShade()
        val gate = gate(shade)
        val session = gate.open()
        shade.holdPosts = true

        val poster = thread { gate.refresh(VpnState.Disconnected, session) }
        assertTrue(shade.postEntered.await(5, TimeUnit.SECONDS))
        val exit = thread { gate.close(VpnState.Disconnected, keepNotification = false) }
        exit.join(200)
        assertTrue(exit.isAlive, "the exit went ahead while a post was still in flight: ${shade.events}")

        shade.release.countDown()
        poster.join()
        exit.join()
        assertEquals(listOf("post Disconnected", "posted", "remove"), shade.events)
    }

    @Test
    fun `posts waiting for the lock while the exit waits are dropped`() {
        val shade = FakeShade()
        val gate = gate(shade)
        val session = gate.open()
        shade.holdPosts = true

        val inFlight = thread { gate.refresh(VpnState.Disconnecting, session) }
        assertTrue(shade.postEntered.await(5, TimeUnit.SECONDS))
        // One post queued before the exit and one after it, so whichever
        // order the lock hands them out in, a post that wins it over the
        // exit is among them
        val before = thread { gate.refresh(VpnState.Disconnected, session) }
        awaitBlocked(before)
        val exit = thread { gate.close(VpnState.Disconnected, keepNotification = false) }
        awaitBlocked(exit)
        val after = thread { gate.refresh(VpnState.Disconnected, session) }
        awaitBlocked(after)

        shade.release.countDown()
        listOf(inFlight, before, exit, after).forEach { it.join() }
        assertEquals(listOf("post Disconnecting", "posted", "remove"), shade.events)
    }

    @Test
    fun `a stop removes the notification and nothing is posted after it`() {
        val shade = FakeShade()
        val gate = gate(shade)
        val session = gate.open()

        gate.close(VpnState.Disconnected, keepNotification = false)
        gate.refresh(VpnState.Disconnected, session)

        assertEquals(listOf("remove"), shade.events)
    }

    @Test
    fun `the next session posts and the previous session's late refresh does not`() {
        val shade = FakeShade()
        val gate = gate(shade)
        val previous = gate.open()

        gate.close(VpnState.Disconnected, keepNotification = false)
        val next = gate.open()
        gate.refresh(VpnState.Connecting, next)
        gate.refresh(VpnState.Disconnected, previous)

        assertEquals(listOf("remove", "post Connecting", "posted"), shade.events)
    }

    @Test
    fun `an Error becomes the foreground notification before it is detached`() {
        val shade = FakeShade()
        val gate = gate(shade)
        val session = gate.open()

        gate.close(VpnState.Error("refused"), keepNotification = true)
        gate.refresh(VpnState.Error("refused"), session)

        assertEquals(listOf("foreground Error", "detach"), shade.events)
    }

    /** Waits until [thread] is parked on the gate's lock. */
    private fun awaitBlocked(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != Thread.State.BLOCKED) {
            check(System.nanoTime() < deadline) { "${thread.name} never blocked on the gate" }
            Thread.yield()
        }
    }
}
