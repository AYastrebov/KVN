package com.github.kvn.storage

import co.touchlab.kermit.Logger
import com.github.kvn.viewmodel.ConfigSnapshot
import eu.anifantakis.lib.ksafe.KSafe

/**
 * Encrypted persistence for the user's saved server configs.
 *
 * Storage is one [ConfigSnapshot] blob under one key — last-write-wins is fine
 * because writes are coarse (whole list) and infrequent (user edits).
 *
 * Backed by KSafe: Android Keystore-wrapped AES-256-GCM, iOS Keychain-wrapped
 * AES-256-GCM, JVM software-backed.
 *
 * Both [load] and [save] are suspend — the caller picks the scope. In practice
 * `viewModelScope` is fine: the disk fence completes in ~tens of milliseconds,
 * which finishes well before Activity teardown actually cancels the scope.
 */
class ConfigStore(
    private val ksafe: KSafe,
) {
    suspend fun load(): ConfigSnapshot {
        val snapshot =
            runCatching { ksafe.get(KEY, ConfigSnapshot()) }
                .onFailure { log.e(it) { "load() failed — falling back to empty" } }
                .getOrDefault(ConfigSnapshot())
        log.i { "load() → ${snapshot.configs.size} configs, selected=${snapshot.selectedId}" }
        return snapshot
    }

    suspend fun save(snapshot: ConfigSnapshot) {
        log.i { "save() ← ${snapshot.configs.size} configs, selected=${snapshot.selectedId}" }
        runCatching { ksafe.put(KEY, snapshot) }
            .onFailure { log.e(it) { "save() failed" } }
            .onSuccess { log.i { "save() flushed" } }
    }

    private companion object {
        const val KEY = "kvn.configs.v1"
        private val log = Logger.withTag("KVN/ConfigStore")
    }
}
