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

/** "The migration is finished", kept in KVN's own store. */
interface MigrationMarker {
    suspend fun isSet(): Boolean

    suspend fun set()
}

enum class MigrationResult {
    /** The marker was already set: the legacy store was not opened. */
    ALREADY_DONE,

    /** No legacy store, or one without KVN's key: marked done. */
    NOTHING_TO_MOVE,

    /** Copied (or merged), verified, the legacy key deleted, marked done. */
    MOVED,

    /** A step failed; nothing in the legacy store was changed. Retried next launch. */
    RETRY_NEXT_LAUNCH,
}

/**
 * Moves the saved servers out of KSafe's shared default store, which other
 * JVM apps using KSafe defaults share, into KVN's own — see
 * `docs/architecture/desktop.md`, "Saved servers".
 *
 * The app only ever reads and writes KVN's own store; this class is the only
 * code that touches the legacy one, and it never writes it — the one change
 * it makes there is deleting the `kvn.configs.v1` key, after the data has been
 * verified in [current]. Never the legacy file or its Keychain item, which are
 * not KVN's.
 *
 * Whether to migrate is decided by [marker], not by whether [current] has
 * data: a run whose legacy read failed starts KVN on its own, possibly empty,
 * store, and the user may add servers before a later run can read the legacy
 * ones. That later run merges ([merge]) instead of skipping.
 *
 * @param legacy opens the legacy store, or answers null when there is none on
 *   disk. Called only when the marker is unset, so a Mac that never had the
 *   shared store does not get one created, and a migrated one is not reopened.
 */
class ConfigStoreMigration(
    private val current: SnapshotSlot,
    private val marker: MigrationMarker,
    private val legacy: () -> SnapshotSlot?,
) {
    suspend fun run(): MigrationResult {
        val done = attempt("read the migration marker") { marker.isSet() }
        return when {
            done.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            done.getOrThrow() -> MigrationResult.ALREADY_DONE
            else -> fromLegacy()
        }
    }

    private suspend fun fromLegacy(): MigrationResult {
        val opened = attempt("open the legacy store") { legacy() }
        val source = opened.getOrNull()
        val read = source?.let { attempt("read the legacy store") { it.read() } }
        val snapshot = read?.getOrNull()
        return when {
            opened.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            source == null -> finish(MigrationResult.NOTHING_TO_MOVE)
            // Unreadable is not absent: the servers stay where they are, and
            // KVN starts on its own store until a later launch can read them.
            read == null || read.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            snapshot == null -> finish(MigrationResult.NOTHING_TO_MOVE)
            else -> move(source, snapshot)
        }
    }

    private suspend fun move(
        source: SnapshotSlot,
        legacySnapshot: ConfigSnapshot,
    ): MigrationResult {
        val read = attempt("read the current store") { current.read() }
        return when {
            // Unreadable is not empty: writing over it could destroy data.
            read.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            !copyInto(read.getOrNull(), legacySnapshot) -> MigrationResult.RETRY_NEXT_LAUNCH
            // A failed delete leaves the marker unset: the next launch merges
            // again (a no-op by then) and retries the delete.
            attempt("delete the legacy key") { source.delete() }.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            else -> {
                log.i { "migration: moved ${legacySnapshot.configs.size} configs into KVN's own store" }
                finish(MigrationResult.MOVED)
            }
        }
    }

    /** Writes [legacySnapshot] merged into [before], verified; on failure puts [before] back. */
    private suspend fun copyInto(
        before: ConfigSnapshot?,
        legacySnapshot: ConfigSnapshot,
    ): Boolean {
        val target = before?.let { merge(it, legacySnapshot) } ?: legacySnapshot
        val copied =
            target == before ||
                attempt("copy into the current store") {
                    current.write(target)
                    current.read() == target
                }.getOrDefault(false)
        if (!copied) {
            log.w { "migration: the copy did not read back equal; the legacy servers stay put until next launch" }
            attempt("restore the current store") { if (before == null) current.delete() else current.write(before) }
        }
        return copied
    }

    private suspend fun finish(result: MigrationResult): MigrationResult {
        val marked = attempt("set the migration marker") { marker.set() }
        return if (marked.isSuccess) result else MigrationResult.RETRY_NEXT_LAUNCH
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

    companion object {
        private val log = Logger.withTag("KVN/StoreMigration")

        /**
         * [current]'s settings and selection, with every legacy server whose
         * id it lacks appended; [current]'s copy wins on an id both have.
         * The selection falls back to [legacy]'s when [current] has none.
         */
        fun merge(
            current: ConfigSnapshot,
            legacy: ConfigSnapshot,
        ): ConfigSnapshot {
            val ids = current.configs.map { it.id }.toSet()
            return current.copy(
                configs = current.configs + legacy.configs.filter { it.id !in ids },
                selectedId = current.selectedId ?: legacy.selectedId,
            )
        }
    }
}

/**
 * A [ConfigStore] over KVN's own store that runs the migration once, before
 * the first load or save, so `main` need not block on it and nothing reads
 * the store before the legacy servers are in it.
 */
class MigratingConfigStore(
    private val current: ConfigStore,
    private val migrate: suspend () -> Unit,
) : ConfigStore {
    private val mutex = Mutex()
    private var migrated = false

    private suspend fun ready(): ConfigStore =
        mutex.withLock {
            if (!migrated) {
                migrate()
                migrated = true
            }
            current
        }

    override suspend fun load(): ConfigSnapshot = ready().load()

    override suspend fun save(snapshot: ConfigSnapshot) = ready().save(snapshot)
}
