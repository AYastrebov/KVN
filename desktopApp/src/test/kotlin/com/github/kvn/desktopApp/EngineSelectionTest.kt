package com.github.kvn.desktopApp

import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertIs

/**
 * The one place that branches on the operating system. Asserted so that a
 * second branch elsewhere has to argue with a test.
 */
class EngineSelectionTest {
    // `InjectDispatcher` is about *production* code taking its dispatcher as a
    // parameter; this is test-only, and `Unconfined` is exactly the dispatcher
    // this test wants — `selectEngine` must not block waiting for one.
    @Suppress("InjectDispatcher")
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun linuxWithADaemonGetsTheRealEngine() {
        assertIs<ShoesDaemonEngine>(selectEngine("Linux", socketExists = true, scope = scope))
    }

    @Test
    fun macOsWithADaemonGetsTheRealEngine() {
        assertIs<ShoesDaemonEngine>(selectEngine("Mac OS X", socketExists = true, scope = scope))
    }

    @Test
    fun linuxWithoutADaemonFallsBackToTheSimulation() {
        // Not an error: the app must open so it can offer to install one.
        assertIs<SimulatedEngine>(selectEngine("Linux", socketExists = false, scope = scope))
    }

    @Test
    fun macOsWithoutADaemonFallsBackToTheSimulation() {
        assertIs<SimulatedEngine>(selectEngine("Mac OS X", socketExists = false, scope = scope))
    }

    @Test
    fun windowsIsAlwaysSimulated() {
        // There is no Windows daemon to talk to, and no asset to install.
        assertIs<SimulatedEngine>(selectEngine("Windows 11", socketExists = true, scope = scope))
    }
}
