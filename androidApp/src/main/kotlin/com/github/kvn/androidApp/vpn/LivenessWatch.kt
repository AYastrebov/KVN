package com.github.kvn.androidApp.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/**
 * Notices one session of shoes ending on its own, and takes it down.
 *
 * shoes 0.8.3 has no stopped callback on Android: its JNI start says the
 * host polls, and `isRunning()` going false with the reason in
 * `getLastError()` is all an unrequested exit leaves. Without the poll the
 * app showed Connected over a TUN nobody read. One watch per session,
 * started once the session is registered and [end]ed by whoever stops it.
 *
 * Who takes the session down is decided once. A requested stop [end]s the
 * watch before it stops shoes, because shoes reports not running from then
 * on; a check that finds shoes gone takes the session the same way; exactly
 * one of the two goes on. A death goes out only after [release]: the
 * controller forgets a dead session without stopping it, and a service whose
 * TUN is still established cannot end. And a stop waits for a death being
 * reported, so the death is out before the controller can hand the engine a
 * newer session it would otherwise be taken for.
 */
internal class LivenessWatch(
    scope: CoroutineScope,
    private val isRunning: () -> Boolean,
    private val lastError: () -> String?,
    /**
     * The release a stop does, scoped to this watch's session; blocking.
     * False when a stop or a newer session got there first.
     */
    private val release: () -> Boolean,
    /** The death, with the engine's reason or null. */
    private val died: suspend (reason: String?) -> Unit,
) {
    private val taken = AtomicBoolean(false)

    /** Held while a death is reported; [end] waits on it. */
    private val reporting = Mutex()

    private val job =
        scope.launch {
            while (true) {
                delay(CHECK_INTERVAL)
                if (!isRunning()) break
            }
            reporting.withLock {
                if (taken.compareAndSet(false, true)) {
                    // Read before the release: the stop that follows must not
                    // be what the reason describes.
                    val reason = lastError()
                    if (release()) died(reason)
                }
            }
        }

    /**
     * The session is the caller's to stop: no check of it acts from now on,
     * and a death already being reported has gone out when this returns.
     * Idempotent.
     */
    suspend fun end() {
        reporting.withLock { taken.set(true) }
        job.cancel()
    }

    /** [end] for a caller that cannot wait: a death being reported may be cut short. */
    fun cancel() {
        taken.set(true)
        job.cancel()
    }

    private companion object {
        val CHECK_INTERVAL = 2.seconds
    }
}
