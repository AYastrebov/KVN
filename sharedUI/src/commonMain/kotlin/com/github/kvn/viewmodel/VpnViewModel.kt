package com.github.kvn.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.kvn.engine.VpnState
import com.github.kvn.storage.ConfigStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch


class VpnViewModel(
    private val store: ConfigStore,
) : ViewModel() {

    private val _vpnState = MutableStateFlow<VpnState>(VpnState.Disconnected)
    val vpnState: StateFlow<VpnState> = _vpnState.asStateFlow()

    private val _connectionSeconds = MutableStateFlow(0L)
    val connectionSeconds: StateFlow<Long> = _connectionSeconds.asStateFlow()

    private val _configs = MutableStateFlow<List<SavedConfig>>(emptyList())
    val configs: StateFlow<List<SavedConfig>> = _configs.asStateFlow()

    private val _selectedConfig = MutableStateFlow<SavedConfig?>(null)
    val selectedConfig: StateFlow<SavedConfig?> = _selectedConfig.asStateFlow()

    private var timerJob: Job? = null
    private var transitionJob: Job? = null

    init {
        viewModelScope.launch {
            val snapshot = store.load()
            _configs.value = snapshot.configs
            _selectedConfig.value = snapshot.configs.firstOrNull { it.id == snapshot.selectedId }
                ?: snapshot.configs.firstOrNull()
        }
    }

    fun toggleConnection() {
        transitionJob?.cancel()
        when (_vpnState.value) {
            VpnState.Disconnected, is VpnState.Error -> connect()
            VpnState.Connected -> disconnect()
            VpnState.Connecting, VpnState.Disconnecting -> { /* ignore during transition */
            }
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

    fun addConfig(config: SavedConfig) {
        _configs.value = _configs.value + config
        if (_selectedConfig.value == null) {
            _selectedConfig.value = config
        }
        persist()
    }

    fun updateConfig(config: SavedConfig) {
        _configs.value = _configs.value.map { if (it.id == config.id) config else it }
        if (_selectedConfig.value?.id == config.id) {
            _selectedConfig.value = config
        }
        persist()
    }

    fun deleteConfig(id: String) {
        _configs.value = _configs.value.filter { it.id != id }
        if (_selectedConfig.value?.id == id) {
            _selectedConfig.value = _configs.value.firstOrNull()
        }
        persist()
    }

    fun selectConfig(id: String) {
        _selectedConfig.value = _configs.value.find { it.id == id }
        persist()
    }

    private fun persist() {
        viewModelScope.launch {
            store.save(
                ConfigStore.Snapshot(
                    configs = _configs.value,
                    selectedId = _selectedConfig.value?.id,
                ),
            )
        }
    }
}
