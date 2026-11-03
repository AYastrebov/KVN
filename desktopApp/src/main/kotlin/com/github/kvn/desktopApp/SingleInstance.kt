package com.github.kvn.desktopApp

import co.touchlab.kermit.Logger
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchService

/**
 * One KVN per user: a second launch brings the first one's window forward
 * and exits, instead of opening a second copy.
 *
 * KVN takes a few seconds to show its window, and a second click on the
 * Start-menu entry meanwhile used to open a second full copy — a second
 * controller watching the same daemon, a second tray icon, two windows that
 * could each start or stop the one tunnel. The first beta install did exactly
 * that.
 *
 * The first copy holds an OS lock on [LOCK_FILE] in the user's KVN directory;
 * the OS releases it when the process ends however it ends, so a killed KVN
 * leaves nothing stale behind. A later copy that cannot take the lock touches
 * [ACTIVATE_FILE] beside it and exits, and the first copy, watching that
 * directory, opens its window. A file rather than a socket because KVN never
 * opens a listener of any kind — the property it exists for.
 */
class SingleInstance private constructor(
    private val dir: Path,
    /** Held for the life of the process; null for a claim granted without a lock. */
    private val lock: FileLock?,
) {
    /**
     * The last thing an uninstall that removed the user's data does before
     * the process exits: releases the lock, then deletes the KVN directory
     * that held it. `uninstall.sh --user-data --keep-instance-lock` left the
     * lock file there, since unlinking it while held would let a second KVN
     * start beside this one; anything written after the script ran, a log
     * line, goes with it. Best-effort: a failure is logged, and the process
     * is exiting either way.
     */
    fun releaseAndRemoveDirectory() {
        try {
            lock?.channel()?.close()
        } catch (e: IOException) {
            log.w(e) { "cannot release the instance lock in $dir" }
        }
        if (held === this) held = null
        removeTree(dir)
    }

    /**
     * Calls [onActivated] from a daemon thread each time a later launch asks
     * for this copy's window. Never returns an error: a directory that cannot
     * be watched costs only the window coming forward, so it is logged.
     */
    fun onActivation(onActivated: () -> Unit) {
        val watcher = newWatcher()
        if (watcher != null) {
            val thread = Thread({ watch(watcher, onActivated) }, "kvn-single-instance")
            thread.isDaemon = true
            thread.start()
        }
    }

    private fun newWatcher(): WatchService? =
        try {
            val watcher = dir.fileSystem.newWatchService()
            dir.register(watcher, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY)
            watcher
        } catch (e: IOException) {
            log.w(e) { "cannot watch $dir; a second launch will not bring this window forward" }
            null
        }

    private fun watch(
        watcher: WatchService,
        onActivated: () -> Unit,
    ) {
        try {
            while (!Thread.currentThread().isInterrupted) {
                val key = watcher.take()
                val asked = key.pollEvents().any { (it.context() as? Path)?.toString() == ACTIVATE_FILE }
                key.reset()
                if (asked) onActivated()
            }
        } catch (_: InterruptedException) {
            // The JVM is exiting.
        } catch (_: ClosedWatchServiceException) {
            // Likewise.
        }
    }

    companion object {
        const val LOCK_FILE = "instance.lock"
        const val ACTIVATE_FILE = "activate"

        private val log = Logger.withTag("KVN/Desktop/Instance")

        /**
         * This process's claim to be the one KVN in [dir], or null when
         * another copy holds it — in which case that copy has been asked to
         * show its window, and the caller should exit.
         *
         * A lock that cannot be attempted at all (an unwritable directory) is
         * not a reason to refuse to start: the claim is granted unlocked,
         * which is what KVN did before this existed.
         *
         * A taken lock is tried again for up to [STALE_LOCK_WAIT_MS] after
         * asking for the window. Windows releases a dead process's locks
         * asynchronously — measured at about 50 ms after a forced kill — so
         * a relaunch straight after a crash found the lock still held, asked
         * a process that no longer existed for its window, and exited: KVN
         * would not start. A live owner keeps the lock, and costs the second
         * launch that wait before it exits.
         */
        fun acquire(dir: String): SingleInstance? = acquire(Path.of(dir))

        fun acquire(dir: Path): SingleInstance? {
            var attempt = tryLock(dir)
            if (attempt == Attempt.Taken) {
                askForWindow(dir)
                attempt = retryWhileTaken(dir)
            }
            return when (attempt) {
                is Attempt.Held -> SingleInstance(dir, attempt.lock).also { held = it }
                Attempt.Taken -> null
                Attempt.Unavailable -> SingleInstance(dir, lock = null)
            }
        }

        private fun retryWhileTaken(dir: Path): Attempt {
            val deadline = System.nanoTime() + STALE_LOCK_WAIT_MS * NANOS_PER_MS
            var attempt: Attempt = Attempt.Taken
            while (attempt == Attempt.Taken && System.nanoTime() < deadline) {
                Thread.sleep(STALE_LOCK_POLL_MS)
                attempt = tryLock(dir)
            }
            if (attempt is Attempt.Held) log.i { "the previous KVN had just exited; this one carries on" }
            return attempt
        }

        private const val STALE_LOCK_WAIT_MS = 1_000L
        private const val STALE_LOCK_POLL_MS = 100L
        private const val NANOS_PER_MS = 1_000_000L

        private sealed interface Attempt {
            /** This process holds the lock. */
            data class Held(
                val lock: FileLock,
            ) : Attempt

            /** Another KVN holds it. */
            data object Taken : Attempt

            /** No lock could be attempted; see [acquire]. */
            data object Unavailable : Attempt
        }

        private fun tryLock(dir: Path): Attempt {
            val channel =
                try {
                    FileChannel.open(dir.resolve(LOCK_FILE), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
                } catch (e: IOException) {
                    log.w(e) { "cannot open the instance lock in $dir; not guarding against a second copy" }
                    null
                } ?: return Attempt.Unavailable
            return try {
                channel.tryLock()?.let(Attempt::Held) ?: Attempt.Taken.also { channel.close() }
            } catch (_: OverlappingFileLockException) {
                // Held by this same JVM: another claim in-process, as in tests.
                channel.close()
                Attempt.Taken
            } catch (e: IOException) {
                log.w(e) { "cannot lock $dir/$LOCK_FILE; not guarding against a second copy" }
                channel.close()
                Attempt.Unavailable
            }
        }

        /**
         * Keeps the claim reachable for the life of the process. A caller's
         * local stops counting once the JIT sees it unused, and a collected
         * channel is a closed one -- a released lock, while KVN still runs.
         */
        @Volatile
        private var held: SingleInstance? = null

        /** Deletes [dir] and everything under it, without following a link out of it. */
        internal fun removeTree(dir: Path) {
            try {
                if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return
                Files.walk(dir).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            } catch (e: IOException) {
                log.w(e) { "cannot remove $dir" }
            } catch (e: UncheckedIOException) {
                log.w(e) { "cannot remove $dir" }
            }
        }

        private fun askForWindow(dir: Path) {
            try {
                Files.writeString(dir.resolve(ACTIVATE_FILE), System.nanoTime().toString())
                log.i { "KVN is already running; asked it to show its window" }
            } catch (e: IOException) {
                log.w(e) { "KVN is already running, and could not be asked to show its window" }
            }
        }
    }
}
