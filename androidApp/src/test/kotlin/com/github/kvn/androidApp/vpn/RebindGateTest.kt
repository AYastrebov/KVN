package com.github.kvn.androidApp.vpn

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

class RebindGateTest {
    private var rebinds = 0
    private val gate = RebindGate { rebinds++ }

    /**
     * The sequence Android replays on registration, run through the real
     * selector: available and link properties for the active network, then a
     * backup. None of it may reach shoes.
     */
    @Test
    fun `the registration replay never rebinds`() {
        val selector =
            NetworkSelector<String>(
                onAdoptInitial = {},
                onSwitch = { _, _ -> gate.onRealChange() },
                onLost = {},
            )
        listOf<() -> Unit>(
            { selector.onAvailable("wifi") },
            { selector.onLinkChanged("wifi") },
            { selector.onAvailable("cell") },
            { selector.onLinkChanged("cell") },
        ).forEach { event -> gate.onCallback(event) }
        gate.settle()
        assertEquals(0, rebinds)
    }

    @Test
    fun `a real change during the window is paid once when it closes`() {
        gate.onCallback {}
        gate.onRealChange()
        gate.onCallback {}
        gate.onRealChange()
        assertEquals(0, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
        gate.settle()
        assertEquals(1, rebinds, "settling twice pays nothing twice")
    }

    @Test
    fun `after the window every callback rebinds`() {
        gate.settle()
        repeat(3) { gate.onCallback {} }
        gate.onRealChange()
        assertEquals(3, rebinds, "a real change is no extra rebind once callbacks pass")
    }

    @Test
    fun `a new registration holds the replay back again`() {
        gate.settle()
        gate.onCallback {}
        gate.reset()
        gate.onCallback {}
        gate.onCallback {}
        assertEquals(1, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
    }

    /**
     * Registration announced cellular first, so the selector uses it, while
     * shoes' socket follows the system default, Wi-Fi. Losing Wi-Fi while
     * settling means nothing to the selector, yet the socket is on it: a loss
     * is never replay, so it is owed.
     */
    @Test
    fun `a lost network is owed even when the selector was not using it`() {
        val selector =
            NetworkSelector<String>(
                onAdoptInitial = {},
                onSwitch = { _, _ -> gate.onRealChange() },
                onLost = {},
            )
        gate.onCallback { selector.onAvailable("cell") }
        gate.onCallback { selector.onAvailable("wifi") }
        gate.onLost { selector.onLost("wifi") }
        assertEquals(0, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
        gate.onLost { selector.onLost("cell") }
        assertEquals(2, rebinds, "after the window a loss rebinds at once")
    }

    /**
     * settle() requested on another thread while a callback is still being
     * classified must wait for it: had it run in between, the change the
     * classification found would be neither rebound (the callback was held
     * back) nor owed (settling was already over).
     */
    @Test
    fun `settling cannot fall between a callback and the change it turns out to be`() {
        val classifying = CountDownLatch(1)
        val settleRequested = CountDownLatch(1)
        val callback =
            thread {
                gate.onCallback {
                    classifying.countDown()
                    settleRequested.await(1, TimeUnit.SECONDS)
                    // Give settle() every chance to run in between, were it able to.
                    Thread.sleep(50)
                    gate.onRealChange()
                }
            }
        classifying.await(1, TimeUnit.SECONDS)
        val settler =
            thread {
                settleRequested.countDown()
                gate.settle()
            }
        callback.join(2_000)
        settler.join(2_000)
        assertEquals(1, rebinds, "the change is paid once, by settle()")
    }
}
