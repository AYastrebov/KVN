package com.github.kvn.androidApp.vpn

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import co.touchlab.kermit.Logger
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.parseVlessUrl
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Started VPN service that hosts the shoes engine.
 *
 * Lifecycle:
 *   onStartCommand(ACTION_START, EXTRA_VLESS_URL=…)
 *     → connect(url): parse → establish TUN → detachFd → shoes.start
 *   onStartCommand(ACTION_STOP) → stopSelf()
 *   onDestroy / onRevoke → shoes.stop, cancel scope, release pfd
 *
 * State is published through [VpnStateHolder]. [VpnState.Error] is sticky:
 * once published, [onDestroy] does not overwrite it, so the user sees the
 * reason instead of a clean Disconnected.
 */
class KVNVpnService : VpnService() {

    private val log = Logger.withTag("KVN")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var shoesHandle: Long = 0L
    private var tunPfd: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_VLESS_URL)
                if (url.isNullOrBlank()) return stopWithError("Missing VLESS URL")
                scope.launch { connect(url) }
            }
            ACTION_STOP -> {
                log.i { "ACTION_STOP received" }
                stopSelf()
            }
            else -> log.w { "Unknown action: ${intent?.action}" }
        }
        return START_NOT_STICKY
    }

    private suspend fun connect(url: String) {
        log.i { "Connecting…" }

        val cfg = try {
            parseVlessUrl(url)
        } catch (t: Throwable) {
            return failWith("Invalid VLESS URL: ${t.message}", t)
        }

        val pfd = try {
            Builder()
                .addAddress("10.0.0.2", 24)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .setMtu(9000)
                .setBlocking(false)
                .establish()
        } catch (t: Throwable) {
            return failWith("Failed to build TUN: ${t.message}", t)
        } ?: return failWith("Builder.establish() returned null", null)

        tunPfd = pfd
        val tunFd = pfd.detachFd() // ownership → Rust per shoes' API contract

        val yaml = ShoesConfigGenerator.generate(cfg, tunFd)

        val handle = try {
            ShoesNative.start(yaml) { fd -> protect(fd) }
        } catch (t: Throwable) {
            tunPfd?.close(); tunPfd = null
            return failWith("shoes start threw: ${t.message}", t)
        }

        if (handle <= 0L) {
            // shoes returns -1 on failure (per ShoesNative.kt KDoc).
            tunPfd?.close(); tunPfd = null
            return failWith("shoes failed to start (handle = $handle)", null)
        }

        shoesHandle = handle

        // shoes parses the YAML and starts the engine on a background task,
        // *after* start() returns. A bad config makes shoes log to logcat with
        // tag "shoes" and never enter the running state. Probe isRunning() once
        // after a short delay to surface that failure as an Error.
        delay(500)
        if (!ShoesNative.isRunning()) {
            return failWith("shoes engine failed to initialize (check logcat tag=shoes)", null)
        }

        VpnStateHolder.update(VpnState.Connected)
        log.i { "Connected (handle=$handle, server=${cfg.host}:${cfg.port})" }
    }

    /**
     * Publishes [VpnState.Error] and tears the service down. Caller does not
     * need to do extra cleanup — [onDestroy] handles it.
     */
    private fun failWith(reason: String, cause: Throwable?) {
        log.e(cause) { "VPN error: $reason" }
        VpnStateHolder.update(VpnState.Error(reason, cause))
        stopSelf()
    }

    private fun stopWithError(reason: String): Int {
        failWith(reason, null)
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        log.w { "VPN revoked by system" }
        stopSelf() // teardown happens in onDestroy
        super.onRevoke()
    }

    override fun onDestroy() {
        log.i { "onDestroy — tearing down" }
        val isError = VpnStateHolder.state.value is VpnState.Error
        if (!isError) VpnStateHolder.update(VpnState.Disconnecting)

        if (shoesHandle != 0L) {
            runCatching { ShoesNative.stop(shoesHandle) }
                .onFailure { log.e(it) { "ShoesNative.stop threw" } }
            shoesHandle = 0L
        }
        runCatching { tunPfd?.close() }
            .onFailure { log.e(it) { "tunPfd.close threw" } }
        tunPfd = null
        scope.cancel()

        if (!isError) VpnStateHolder.update(VpnState.Disconnected)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START    = "com.github.kvn.action.START"
        const val ACTION_STOP     = "com.github.kvn.action.STOP"
        const val EXTRA_VLESS_URL = "com.github.kvn.extra.VLESS_URL"
    }
}
