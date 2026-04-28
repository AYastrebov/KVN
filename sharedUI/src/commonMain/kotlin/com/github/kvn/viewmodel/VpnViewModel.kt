package com.github.kvn.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * Stub data class — will be replaced by the networking team with the real model.
 */
@Serializable
data class ServerConfig(
    val id: String,
    val name: String,
    val address: String,
    val port: Int,
    val uuid: String = "",
)

class VpnViewModel : ViewModel() {

    private val _vpnState = MutableStateFlow<VpnState>(VpnState.Disconnected)
    val vpnState: StateFlow<VpnState> = _vpnState.asStateFlow()

    private val _connectionSeconds = MutableStateFlow(0L)
    val connectionSeconds: StateFlow<Long> = _connectionSeconds.asStateFlow()

    private val _configs = MutableStateFlow<List<ServerConfig>>(emptyList())
    val configs: StateFlow<List<ServerConfig>> = _configs.asStateFlow()

    private val _selectedConfig = MutableStateFlow<ServerConfig?>(null)
    val selectedConfig: StateFlow<ServerConfig?> = _selectedConfig.asStateFlow()

    private var timerJob: Job? = null
    private var transitionJob: Job? = null

    fun toggleConnection() {
        transitionJob?.cancel()
        when (_vpnState.value) {
            VpnState.Disconnected, is VpnState.Error -> connect()
            VpnState.Connected -> disconnect()
            VpnState.Connecting, VpnState.Disconnecting -> { /* ignore during transition */ }
        }
    }

    private fun connect() {
        _vpnState.value = VpnState.Connecting
        transitionJob = viewModelScope.launch {
            delay(2000)
            _vpnState.value = VpnState.Connected
            startTimer()
        }
    }

    private fun disconnect() {
        _vpnState.value = VpnState.Disconnecting
        stopTimer()
        transitionJob = viewModelScope.launch {
            delay(1000)
            _vpnState.value = VpnState.Disconnected
            _connectionSeconds.value = 0L
        }
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (true) {
                delay(1000)
                _connectionSeconds.value++
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    fun addConfig(config: ServerConfig) {
        _configs.value = _configs.value + config
        if (_selectedConfig.value == null) {
            _selectedConfig.value = config
        }
    }

    fun deleteConfig(id: String) {
        _configs.value = _configs.value.filter { it.id != id }
        if (_selectedConfig.value?.id == id) {
            _selectedConfig.value = _configs.value.firstOrNull()
        }
    }

    fun selectConfig(id: String) {
        _selectedConfig.value = _configs.value.find { it.id == id }
    }
}
