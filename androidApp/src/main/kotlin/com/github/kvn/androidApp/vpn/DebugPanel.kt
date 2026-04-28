package com.github.kvn.androidApp.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.github.kvn.androidApp.net.PublicIpFetcher
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.launch

/**
 * Debug-only Compose surface for the engine-integration milestone.
 *
 * Two text lines (state, public IP) and three buttons (Start, Stop, Refresh IP).
 * The before/after IP comparison is the visual proof that the tunnel works.
 *
 * Replaced by real product UI in a later milestone.
 */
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
            publicIp = PublicIpFetcher.fetch() ?: "unavailable"
            ipStamp = current::class.simpleName
        }
    }

    LaunchedEffect(Unit) { refreshIp() }
    LaunchedEffect(state) {
        when (state) {
            VpnState.Connected, VpnState.Disconnected -> refreshIp()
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

    val urlBlank = BuildConfig.DEBUG_VLESS_URL.isBlank()

    val stateLabel = when (val s = state) {
        is VpnState.Error -> "Error — ${s.reason}"
        else -> s::class.simpleName ?: "?"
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

            Spacer(Modifier.height(8.dp))

            Button(
                onClick = {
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
                enabled = !urlBlank && state !is VpnState.Connecting,
            ) { Text("Start VPN") }

            Button(
                onClick = { stopVpn(ctx) },
                enabled = state is VpnState.Connected ||
                          state is VpnState.Connecting ||
                          state is VpnState.Disconnecting,
            ) { Text("Stop VPN") }

            Button(onClick = { refreshIp() }) { Text("Refresh IP") }
        }
    }
}

private fun startVpn(ctx: Context) {
    VpnStateHolder.update(VpnState.Connecting)
    ctx.startService(
        Intent(ctx, KVNVpnService::class.java)
            .setAction(KVNVpnService.ACTION_START)
            .putExtra(KVNVpnService.EXTRA_VLESS_URL, BuildConfig.DEBUG_VLESS_URL)
    )
}

private fun stopVpn(ctx: Context) {
    ctx.stopService(Intent(ctx, KVNVpnService::class.java))
}
