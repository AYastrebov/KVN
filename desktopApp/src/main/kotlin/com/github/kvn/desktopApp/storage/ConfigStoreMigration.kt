package com.github.kvn.desktopApp.storage

import co.touchlab.kermit.Logger
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one key a [com.github.kvn.storage.KSafeConfigStore] keeps, seen raw:
 * unlike [ConfigStore.load], a read here tells an absent value (null) from
 * one that could not be read (a throw), which is what the migration needs
 * to decide whether the legacy data may be deleted.
 */
interface SnapshotSlot {
    /** The stored snapshot, or null when there is none. Throws when unreadable. */
    suspend fun read(): ConfigSnapshot?

    suspend fun write(snapshot: ConfigSnapshot)

    suspend fun delete()
}

/** Which store this run reads and writes, as [ConfigStoreMigration.run] decided. */
enum class StoreChoice { CURRENT, LEGACY }

/**
 * Moves the saved servers out of KSafe's shared default store, which other
 * JVM apps using KSafe defaults share, into KVN's own — see
 * `docs/architecture/desktop.md`, "Saved servers".
 *
 * Copies the snapshot, reads it back, and only then deletes the one legacy
 * key; never the legacy file or its Keychain item, which are not KVN's. Any
 * failure leaves the legacy key where it was and answers [StoreChoice.LEGACY],
 * so this run still shows the user's servers and the next launch tries again.
 * Once [current] holds a snapshot the migration is a no-op, without ever
 * opening the legacy store.
 *
 * @param legacy opens the legacy store, or answers null when there is none on
 *   disk. Called at most once per run and only when [current] is empty, so a
 *   Mac that never had the shared store does not get one created.
 */
class ConfigStoreMigration(
    private val current: SnapshotSlot,
    private val legacy: () -> SnapshotSlot?,
) {
    suspend fun run(): StoreChoice {
        val existing = attempt("read the current store") { current.read() }
        return when {
            // Unreadable is not empty: copying over it could destroy data.
            // The current store is the one in use either way.
            existing.isFailure -> StoreChoice.CURRENT
            existing.getOrNull() != null -> StoreChoice.CURRENT
            else -> fromLegacy()
        }
    }

    private suspend fun fromLegacy(): StoreChoice {
        val source = attempt("open the legacy store") { legacy() }.getOrNull() ?: return StoreChoice.CURRENT
        val read = attempt("read the legacy store") { source.read() }
        val snapshot = read.getOrNull()
        return when {
            read.isFailure -> StoreChoice.LEGACY
            snapshot == null -> StoreChoice.CURRENT
            else -> copy(source, snapshot)
        }
    }

    private suspend fun copy(
        source: SnapshotSlot,
        snapshot: ConfigSnapshot,
    ): StoreChoice {
        val copied =
            attempt("copy into the current store") {
                current.write(snapshot)
                current.read() == snapshot
            }.getOrDefault(false)
        if (!copied) {
            log.w { "migration: the copy did not read back equal; keeping the legacy store for this run" }
            // A half-written copy would make the next launch see "already
            // migrated" and skip the retry.
            attempt("undo the copy") { current.delete() }
            return StoreChoice.LEGACY
        }
        attempt("delete the legacy key") { source.delete() }
            .onSuccess { log.i { "migration: moved ${snapshot.configs.size} configs into KVN's own store" } }
        // A failed delete leaves a stale duplicate in the shared store, but
        // the data is safe in the current one, so this run uses it.
        return StoreChoice.CURRENT
    }

    private suspend fun <T> attempt(
        step: String,
        block: suspend () -> T,
    ): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log.e(e) { "migration: could not $step" }
            Result.failure(e)
        }

    private companion object {
        val log = Logger.withTag("KVN/StoreMigration")
    }
}

/**
 * A [ConfigStore] that runs the migration on first use and then delegates to
 * whichever store it chose, so `main` need not block on it. [legacy] is only
 * called when the migration answered [StoreChoice.LEGACY], by which time it
 * has already opened the legacy store.
 */
class MigratingConfigStore(
    private val current: ConfigStore,
    private val legacy: () -> ConfigStore,
    private val migrate: suspend () -> StoreChoice,
) : ConfigStore {
    private val mutex = Mutex()
    private var chosen: ConfigStore? = null

    private suspend fun store(): ConfigStore =
        mutex.withLock {
            chosen ?: when (migrate()) {
                StoreChoice.CURRENT -> current
                StoreChoice.LEGACY -> legacy()
            }.also { chosen = it }
        }

    override suspend fun load(): ConfigSnapshot = store().load()

    override suspend fun save(snapshot: ConfigSnapshot) = store().save(snapshot)
}
