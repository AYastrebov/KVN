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
 * Both [load] and [save] are suspend — the caller picks the scope. In practice
 * `viewModelScope` is fine: the disk fence completes in ~tens of milliseconds,
 * which finishes well before Activity teardown actually cancels the scope.
 */
interface ConfigStore {
    suspend fun load(): ConfigSnapshot

    suspend fun save(snapshot: ConfigSnapshot)
}

/**
 * Default implementation backed by KSafe: Android Keystore-wrapped AES-256-GCM,
 * iOS Keychain-wrapped AES-256-GCM, JVM software-backed.
 */
class KSafeConfigStore(
    private val ksafe: KSafe,
) : ConfigStore {
    override suspend fun load(): ConfigSnapshot {
        val snapshot =
            runCatching { ksafe.get(KEY, ConfigSnapshot()) }
                .onFailure { log.e(it) { "load() failed — falling back to empty" } }
                .getOrDefault(ConfigSnapshot())
        log.i { "load() → ${snapshot.configs.size} configs, selected=${snapshot.selectedId}" }
        return snapshot
    }

    override suspend fun save(snapshot: ConfigSnapshot) {
        log.i { "save() ← ${snapshot.configs.size} configs, selected=${snapshot.selectedId}" }
        runCatching { ksafe.put(KEY, snapshot) }
            .onFailure { log.e(it) { "save() failed" } }
            .onSuccess { log.i { "save() flushed" } }
    }

    companion object {
        /** The one key the snapshot lives under; desktop's store migration moves it. */
        const val KEY = "kvn.configs.v1"
        private val log = Logger.withTag("KVN/ConfigStore")
    }
}
