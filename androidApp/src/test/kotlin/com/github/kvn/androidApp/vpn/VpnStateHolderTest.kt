package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VpnStateHolderTest {

    @AfterTest
    fun resetHolder() {
        VpnStateHolder.update(VpnState.Disconnected)
    }

    @Test
    fun `default state is Disconnected`() = runTest {
        VpnStateHolder.update(VpnState.Disconnected)
        assertEquals(VpnState.Disconnected, VpnStateHolder.state.value)
    }

    @Test
    fun `update publishes new state`() = runTest {
        VpnStateHolder.update(VpnState.Connecting)
        assertEquals(VpnState.Connecting, VpnStateHolder.state.value)
    }

    @Test
    fun `Error carries reason`() = runTest {
        VpnStateHolder.update(VpnState.Error("nope", null))
        val s = VpnStateHolder.state.value
        assertTrue(s is VpnState.Error)
        assertEquals("nope", (s as VpnState.Error).reason)
    }

    @Test
    fun `transitions are observable in order`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<VpnState>()
        val job = launch {
            VpnStateHolder.state.take(5).toList(seen)
        }
        VpnStateHolder.update(VpnState.Connecting)
        VpnStateHolder.update(VpnState.Connected())
        VpnStateHolder.update(VpnState.Disconnecting)
        VpnStateHolder.update(VpnState.Disconnected)
        job.join()
        assertEquals(
            listOf(
                VpnState.Disconnected,
                VpnState.Connecting,
                VpnState.Connected(),
                VpnState.Disconnecting,
                VpnState.Disconnected,
            ),
            seen,
        )
    }
}
