package com.github.kvn.desktopApp.storage

import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.storage.ConfigStore
import com.github.kvn.storage.KSafeConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import eu.anifantakis.lib.ksafe.KSafe
import eu.anifantakis.lib.ksafe.KSafeConfig
import kotlinx.serialization.builtins.nullable
import java.io.File

/**
 * Where desktop KVN keeps its saved servers, and the KSafe shared default it
 * used to keep them in. Read off KSafe 3.3.0's JVM factory — re-check on a
 * KSafe bump, since `uninstall.sh` deletes [KEYCHAIN_SERVICE] /
 * [KEYCHAIN_ACCOUNT] by name:
 *
 * - the store file is `<baseDir>/<appNamespace>/eu_anifantakis_ksafe_datastore_<fileName>.preferences_pb`;
 * - the master key is a generic password with service
 *   `eu.anifantakis.ksafe.<appNamespace>` and account `<fileName>:__ksafe_master__`
 *   (macOS Keychain; the same namespace scopes DPAPI and the Secret Service).
 *
 * An explicit namespace rather than KSafe's default `shared` also keeps the
 * `KSAFE_APP_NAMESPACE` environment variable, which another app's setup may
 * have exported, from moving KVN's key.
 */
object DesktopKSafe {
    const val FILE_NAME = "kvn"
    const val APP_NAMESPACE = "kvn"
    const val KEYCHAIN_SERVICE = "eu.anifantakis.ksafe.$APP_NAMESPACE"
    const val KEYCHAIN_ACCOUNT = "$FILE_NAME:__ksafe_master__"

    /** KVN's own store, under the per-user directory every other KVN file is in. */
    fun open(paths: DesktopPaths): KSafe =
        KSafe(
            fileName = FILE_NAME,
            config = KSafeConfig(appNamespace = APP_NAMESPACE),
            baseDir = File(paths.root.toString()),
        )

    /**
     * Whether KSafe's shared default store exists on disk. Opening it when it
     * does not would create it — and its Keychain item, since KSafe mints the
     * master key on construction.
     */
    fun legacyStoreExists(home: String = System.getProperty("user.home").orEmpty()): Boolean {
        val dir = File(home, ".eu_anifantakis_ksafe")
        return LEGACY_FILES.any { File(dir, it).isFile }
    }

    /** The migration wired to real KSafe stores; [legacy] is opened only if needed. */
    fun configStore(
        current: KSafe,
        legacy: Lazy<KSafe>,
        legacyExists: () -> Boolean = ::legacyStoreExists,
    ): ConfigStore {
        val migration =
            ConfigStoreMigration(
                current = KSafeSnapshotSlot(current),
                legacy = { if (legacyExists()) KSafeSnapshotSlot(legacy.value) else null },
            )
        return MigratingConfigStore(
            current = KSafeConfigStore(current),
            legacy = { KSafeConfigStore(legacy.value) },
            migrate = migration::run,
        )
    }

    // The DataStore file, and the JSON file KSafe falls back to on a JVM
    // without sun.misc.Unsafe.
    private val LEGACY_FILES =
        listOf("eu_anifantakis_ksafe_datastore.preferences_pb", "eu_anifantakis_ksafe_datastore.ksafe.json")
}

/** [SnapshotSlot] over the key [KSafeConfigStore] writes. */
class KSafeSnapshotSlot(
    private val ksafe: KSafe,
) : SnapshotSlot {
    private val serializer = ConfigSnapshot.serializer().nullable

    override suspend fun read(): ConfigSnapshot? = ksafe.get(KEY, null, serializer)

    override suspend fun write(snapshot: ConfigSnapshot) = ksafe.put(KEY, snapshot, serializer)

    override suspend fun delete() = ksafe.delete(KEY)

    private companion object {
        const val KEY = KSafeConfigStore.KEY
    }
}
