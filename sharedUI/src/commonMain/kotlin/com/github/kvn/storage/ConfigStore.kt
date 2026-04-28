package com.github.kvn.storage

import com.github.kvn.viewmodel.SavedConfig
import eu.anifantakis.lib.ksafe.KSafe
import kotlinx.serialization.Serializable

/**
 * Encrypted persistence for the user's saved server configs.
 *
 * Everything lives under one key as a single [Snapshot] blob — last-write-wins
 * is fine here because writes are coarse (whole-list) and infrequent (user edits).
 *
 * Backed by KSafe: Android Keystore-wrapped AES-256-GCM, iOS Keychain-wrapped
 * AES-256-GCM. JVM falls back to KSafe's software-backed default.
 */
class ConfigStore(private val ksafe: KSafe) {

    @Serializable
    data class Snapshot(
        val configs: List<SavedConfig> = emptyList(),
        val selectedId: String? = null,
    )

    suspend fun load(): Snapshot = ksafe.get(KEY, Snapshot())

    suspend fun save(snapshot: Snapshot) {
        ksafe.put(KEY, snapshot)
    }

    private companion object {
        const val KEY = "kvn.configs.v1"
    }
}
