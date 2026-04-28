package com.github.kvn.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.kvn.storage.ConfigStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Owns the user's saved server configs and current selection.
 *
 * The VPN tunnel itself (state, start, stop, elapsed time) is the
 * [com.github.kvn.vpn.VpnController]'s job — that lives in Compose scope
 * because Android's prepare-consent launcher must too.
 */
class VpnViewModel(
    private val store: ConfigStore,
) : ViewModel() {

    private val _configs = MutableStateFlow<List<SavedConfig>>(emptyList())
    val configs: StateFlow<List<SavedConfig>> = _configs.asStateFlow()

    private val _selectedConfig = MutableStateFlow<SavedConfig?>(null)
    val selectedConfig: StateFlow<SavedConfig?> = _selectedConfig.asStateFlow()

    init {
        viewModelScope.launch {
            val snapshot = store.load()
            _configs.value = snapshot.configs
            _selectedConfig.value = snapshot.configs.firstOrNull { it.id == snapshot.selectedId }
                ?: snapshot.configs.firstOrNull()
        }
    }

    fun addConfig(config: SavedConfig) {
        _configs.value += config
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
