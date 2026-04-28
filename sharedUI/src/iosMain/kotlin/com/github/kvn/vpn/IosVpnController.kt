package com.github.kvn.vpn

import com.github.kvn.engine.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Stub controller used until the iOS Network Extension wiring lands.
 *
 * Mirrors the previous in-ViewModel simulation: 2 s connect, 1 s disconnect.
 * The whole class will be replaced by an `NEVPNManager`-backed implementation
 * once the iOS engine bridge is in place.
 */
class IosVpnController : VpnController {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    override val state: StateFlow<VpnState> = _state.asStateFlow()

    private var transitionJob: Job? = null

    override fun start(vlessUrl: String) {
        transitionJob?.cancel()
        _state.value = VpnState.Connecting
        transitionJob = scope.launch {
            delay(2000.milliseconds)
            _state.value = VpnState.Connected
        }
    }

    override fun stop() {
        transitionJob?.cancel()
        _state.value = VpnState.Disconnecting
        transitionJob = scope.launch {
            delay(1.seconds)
            _state.value = VpnState.Disconnected
        }
    }
}
