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

    /**
     * KVN's own store, with the migration run before its first use. The app
     * never reads or writes [legacy] through this store; only the migration
     * opens it, and only while the marker is unset and its file exists.
     */
    fun configStore(
        current: KSafe,
        legacy: Lazy<KSafe>,
        legacyExists: () -> Boolean = ::legacyStoreExists,
    ): ConfigStore {
        val migration =
            ConfigStoreMigration(
                current = KSafeSnapshotSlot(current),
                marker = KSafeMigrationMarker(current),
                copied = KSafeMigrationMarker(current, KSafeMigrationMarker.COPIED_KEY),
                legacy = { if (legacyExists()) KSafeSnapshotSlot(legacy.value) else null },
            )
        return MigratingConfigStore(current = KSafeConfigStore(current), migrate = { val _ = migration.run() })
    }

    // The DataStore file, and the JSON file KSafe falls back to on a JVM
    // without sun.misc.Unsafe.
    private val LEGACY_FILES =
        listOf("eu_anifantakis_ksafe_datastore.preferences_pb", "eu_anifantakis_ksafe_datastore.ksafe.json")
}

/**
 * [SnapshotSlot] over the key [KSafeConfigStore] writes.
 *
 * KSafe 3.3.0's `get` returns the default, not a throw, for a value it cannot
 * decrypt unless the failure looks transient (`KSafeCoreReadKt.resolveFromCache`:
 * it rethrows only messages naming "Keychain", "Keystore" or "device is
 * locked", and swallows "vault unavailable" and key misses). A swallowed
 * failure would read as "absent" and get the legacy store marked migrated
 * with its servers still in it, so a null read is checked against
 * `getKeyInfo`, which is null only when the key is not stored at all.
 */
class KSafeSnapshotSlot(
    private val ksafe: KSafe,
) : SnapshotSlot {
    private val serializer = ConfigSnapshot.serializer().nullable

    override suspend fun read(): ConfigSnapshot? =
        ksafe.get(KEY, null, serializer)
            ?: if (ksafe.getKeyInfo(KEY) == null) null else error("$KEY is stored but could not be read")

    override suspend fun write(snapshot: ConfigSnapshot) = ksafe.put(KEY, snapshot, serializer)

    override suspend fun delete() = ksafe.delete(KEY)

    private companion object {
        const val KEY = KSafeConfigStore.KEY
    }
}

/** [MigrationMarker] as a boolean [key] in KVN's own store. */
class KSafeMigrationMarker(
    private val ksafe: KSafe,
    private val key: String = KEY,
) : MigrationMarker {
    // A false read of a set completion marker only reruns the migration,
    // which then finds the copied marker or no legacy key. A false read of a
    // set copied marker would merge again; KSafe swallows a failure only for
    // a value it cannot decrypt, and a boolean next to a readable one is not
    // expected to be that.
    override suspend fun isSet(): Boolean = ksafe.get(key, false)

    override suspend fun set() = ksafe.put(key, true)

    companion object {
        /** Set once the legacy key is gone: the migration is finished. */
        const val KEY = "kvn.migration.legacyKSafe.v1"

        /** Set once the copy into KVN's store is verified, before the legacy key is deleted. */
        const val COPIED_KEY = "kvn.migration.legacyKSafe.copied.v1"
    }
}
