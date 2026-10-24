package com.github.kvn.androidApp.vpn

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.github.kvn.androidApp.BuildConfig
import com.github.kvn.net.PublicIpInfoFetcher
import com.github.kvn.engine.ShoesStats
import com.github.kvn.engine.parseShoesStats
import com.github.kvn.engine.VpnState
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * Debug-only Compose surface for the engine-integration milestone.
 *
 * Two text lines (state, public IP) and three buttons (Start, Stop, Refresh IP).
 * The before/after IP comparison is the visual proof that the tunnel works.
 *
 * Replaced by real product UI in a later milestone.
 *
 * ## Permission flows owned here
 *
 * **DO NOT DROP THESE WHEN REPLACING THIS COMPOSABLE.** Every permission
 * interaction below must be reimplemented somewhere in the production UI;
 * losing any of them silently breaks the user-visible flow.
 *
 *  1. **`VpnService.prepare(ctx)` consent flow.** Returns either `null`
 *     (already granted) or an `Intent` that must be launched via
 *     [ActivityResultContracts.StartActivityForResult]. We launch it via
 *     [prepareLauncher] from the **Start VPN** button. On `RESULT_OK` we
 *     proceed to `startService(ACTION_START)`; on any other result we publish
 *     [VpnState.Error] with reason `"VPN permission denied"`. This flow is
 *     **required by Android** before any `VpnService` can `establish()` a TUN.
 *
 *  2. **Runtime `POST_NOTIFICATIONS` (API 33+).** Without this grant, the
 *     foreground service still runs but its notification is invisible —
 *     the user can no longer see state, can no longer tap Disconnect from
 *     the shade, and won't see `Error(reason)` after backgrounding. We ask
 *     once on the first Connect tap via [notificationPermissionLauncher].
 *     Denial is non-fatal: a Toast tells the user the notification is hidden,
 *     and Connect proceeds. Manifest already declares the permission and
 *     `FOREGROUND_SERVICE_SPECIAL_USE` alongside it.
 *
 * No other runtime permissions are touched here. `INTERNET`,
 * `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, and
 * `BIND_VPN_SERVICE` are install-time / signature-style and need no UI.
 */
@Suppress("unused")
@Composable
fun DebugPanel() {
    val ctx = LocalContext.current
    val state by VpnStateHolder.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    var publicIp by remember { mutableStateOf<String?>(null) }
    var ipStamp by remember { mutableStateOf<String?>(null) }

    fun refreshIp() {
        coroutineScope.launch {
            val current = state
            publicIp = PublicIpInfoFetcher.fetch()?.ip ?: "unavailable"
            ipStamp = current::class.simpleName
        }
    }

    LaunchedEffect(Unit) { refreshIp() }
    LaunchedEffect(state) {
        when (state) {
            is VpnState.Connected, VpnState.Disconnected -> refreshIp()
            else -> Unit
        }
    }

    val prepareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpn(ctx)
        } else {
            VpnStateHolder.update(VpnState.Error("VPN permission denied"))
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                ctx,
                "VPN will run, but its notification is hidden (permission denied).",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    val urlBlank = BuildConfig.DEBUG_VLESS_URL.isBlank()

    val stateLabel = when (val s = state) {
        is VpnState.Error -> "Error — ${s.reason}"
        else -> s::class.simpleName ?: "?"
    }

    var logLevel by remember { mutableStateOf(INITIAL_LOG_LEVEL) }

    // shoes 0.2.14 reports a live connection count, which the traffic callback
    // has no equivalent for. Polled rather than latched: a null means only that
    // this read produced nothing — a build without `control-stats` returns null
    // always, but so does a momentary allocation failure, and the two are not
    // distinguishable from here.
    var stats by remember { mutableStateOf<ShoesStats?>(null) }
    LaunchedEffect(state) {
        if (state !is VpnState.Connected) {
            stats = null
            return@LaunchedEffect
        }
        while (isActive) {
            stats = parseShoesStats(ShoesNative.getStats())
            delay(STATS_POLL_INTERVAL)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Text("KVN debug panel", style = MaterialTheme.typography.titleLarge)

            Text("State: $stateLabel")

            Text(
                "Public IP: ${publicIp ?: "fetching…"}" +
                    if (ipStamp != null) " (while $ipStamp)" else ""
            )

            // Null covers three cases we cannot tell apart from here: not
            // connected, a library built without `control-stats`, and a read
            // that momentarily produced nothing. Say "unavailable" rather than
            // pick one.
            val engineLine =
                stats?.let { "${it.activeConnections} live, ${it.outbounds.size} outbound(s)" }
                    ?: "unavailable"
            Text("Engine: $engineLine")

            Spacer(Modifier.height(8.dp))

            Button(
                onClick = {
                    ensureNotificationPermission()
                    if (urlBlank) {
                        Toast.makeText(
                            ctx,
                            "Set kvn.debug.vless.url in local.properties",
                            Toast.LENGTH_LONG,
                        ).show()
                        return@Button
                    }
                    val prep = VpnService.prepare(ctx)
                    if (prep == null) startVpn(ctx) else prepareLauncher.launch(prep)
                },
                enabled = !urlBlank &&
                    (state is VpnState.Disconnected || state is VpnState.Error),
            ) { Text("Start VPN") }

            Button(
                onClick = { stopVpn(ctx) },
                enabled = state is VpnState.Connected ||
                          state is VpnState.Connecting ||
                          state is VpnState.Disconnecting,
            ) { Text("Stop VPN") }

            Button(onClick = { refreshIp() }) { Text("Refresh IP") }

            // shoes reads the level passed to init() only the first time, so
            // this is the only way to raise verbosity without restarting the
            // app. Note that release builds of shoes are compiled with
            // release_max_level_info — past "info" this changes nothing unless
            // the engine was built to keep the lower levels.
            Button(
                onClick = {
                    logLevel = LOG_LEVELS[(LOG_LEVELS.indexOf(logLevel) + 1) % LOG_LEVELS.size]
                    ShoesNative.setLogLevel(logLevel)
                },
            ) { Text("shoes log level: $logLevel") }
        }
    }
}

private fun startVpn(ctx: Context) {
    VpnStateHolder.update(VpnState.Connecting)
    ctx.startService(
        Intent(ctx, KVNVpnService::class.java)
            .setAction(KVNVpnService.ACTION_START)
            .putExtra(KVNVpnService.EXTRA_SHARE_LINK, BuildConfig.DEBUG_VLESS_URL)
    )
}

private fun stopVpn(ctx: Context) {
    // startService with ACTION_STOP, not stopService(): the service runs the
    // teardown inline in its ACTION_STOP handler. Plain stopService relies on
    // onDestroy() being called, which doesn't happen on a VpnService until
    // its TUN is released — and that release is what teardown() does. Same
    // path the notification's Disconnect action uses.
    ctx.startService(
        Intent(ctx, KVNVpnService::class.java)
            .setAction(KVNVpnService.ACTION_STOP)
    )
}

/** Levels the debug panel cycles through, in the order shoes ranks them. */
private val LOG_LEVELS = listOf("info", "debug", "trace")

/** Matches the connection timer's cadence; the counters move no faster. */
private val STATS_POLL_INTERVAL = 1.seconds

/** Must match the level [com.github.kvn.androidApp.KvnApplication] passes to `init`. */
private const val INITIAL_LOG_LEVEL = "info"
