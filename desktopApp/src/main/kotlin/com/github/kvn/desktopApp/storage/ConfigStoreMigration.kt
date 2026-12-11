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

/** A flag kept in KVN's own store: "the migration is finished", or "the copy is verified". */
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

    /**
     * An earlier launch had copied and verified the servers but could not
     * delete the legacy key; this one deleted it, without reading or merging
     * the legacy snapshot again, and marked done.
     */
    LEGACY_KEY_DELETED,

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
 * Once a copy is verified, [copied] is set, before the legacy key is deleted.
 * A launch that finds [copied] set without [marker] only retries that delete:
 * it never reads or merges the legacy snapshot again, which would bring back
 * servers the user deleted since the copy.
 *
 * @param legacy opens the legacy store, or answers null when there is none on
 *   disk. Called only when the marker is unset, so a Mac that never had the
 *   shared store does not get one created, and a migrated one is not reopened.
 */
class ConfigStoreMigration(
    private val current: SnapshotSlot,
    private val marker: MigrationMarker,
    private val copied: MigrationMarker,
    private val legacy: () -> SnapshotSlot?,
) {
    suspend fun run(): MigrationResult {
        val done = attempt("read the migration marker") { marker.isSet() }
        return when {
            done.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            done.getOrThrow() -> MigrationResult.ALREADY_DONE
            else -> afterCopy()
        }
    }

    private suspend fun afterCopy(): MigrationResult {
        val wasCopied = attempt("read the copied marker") { copied.isSet() }
        return when {
            wasCopied.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            wasCopied.getOrThrow() -> deleteLegacyKey()
            else -> fromLegacy()
        }
    }

    /** The servers are already in [current]: only the legacy key is left to delete. */
    private suspend fun deleteLegacyKey(): MigrationResult {
        val opened = attempt("open the legacy store") { legacy() }
        val source = opened.getOrNull()
        return when {
            opened.isFailure -> MigrationResult.RETRY_NEXT_LAUNCH
            source != null && attempt("delete the legacy key") { source.delete() }.isFailure ->
                MigrationResult.RETRY_NEXT_LAUNCH
            else -> {
                log.i { "migration: deleted the legacy key left by an earlier copy" }
                finish(MigrationResult.LEGACY_KEY_DELETED)
            }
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
            else -> deleteAfterCopy(source, legacySnapshot.configs.size)
        }
    }

    private suspend fun deleteAfterCopy(
        source: SnapshotSlot,
        count: Int,
    ): MigrationResult {
        // The delete is tried even when the copied marker could not be set:
        // once the key is gone, nothing can be merged twice.
        val _ = attempt("set the copied marker") { copied.set() }
        // A failed delete leaves the completion marker unset: the next launch
        // finds the copied marker and only retries the delete.
        val deleted = attempt("delete the legacy key") { source.delete() }
        if (deleted.isFailure) return MigrationResult.RETRY_NEXT_LAUNCH
        log.i { "migration: moved $count configs into KVN's own store" }
        return finish(MigrationResult.MOVED)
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
            val _ =
                attempt("restore the current store") {
                    if (before == null) current.delete() else current.write(before)
                }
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

    override suspend fun loadOrThrow(): ConfigSnapshot = ready().loadOrThrow()

    override suspend fun save(snapshot: ConfigSnapshot) = ready().save(snapshot)
}
