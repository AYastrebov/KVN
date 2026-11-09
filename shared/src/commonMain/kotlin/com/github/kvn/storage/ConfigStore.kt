package com.github.kvn.storage

import co.touchlab.kermit.Logger
import com.github.kvn.viewmodel.ConfigSnapshot
import eu.anifantakis.lib.ksafe.KSafe
import kotlinx.serialization.builtins.nullable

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
    /** The stored snapshot. A store that cannot be read answers with an empty one, so the app still starts. */
    suspend fun load(): ConfigSnapshot

    /**
     * The stored snapshot, empty when nothing is stored, or a throw when the
     * store cannot be read. For a reader that must know every saved value:
     * the problem report's redactor would let a saved password through if it
     * took an unreadable store for an empty one.
     */
    suspend fun loadOrThrow(): ConfigSnapshot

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

    /**
     * KSafe answers a value it cannot decrypt with the default, as it does
     * an absent one. Whether the key is stored tells the two apart.
     */
    override suspend fun loadOrThrow(): ConfigSnapshot =
        ksafe.get(KEY, null, ConfigSnapshot.serializer().nullable)
            ?: if (ksafe.getKeyInfo(KEY) == null) ConfigSnapshot() else error("$KEY is stored but could not be read")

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
