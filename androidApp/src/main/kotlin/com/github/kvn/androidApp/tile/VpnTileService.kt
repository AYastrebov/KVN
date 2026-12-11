package com.github.kvn.androidApp.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.github.kvn.androidApp.AppActivity
import com.github.kvn.androidApp.KvnApplication
import com.github.kvn.androidApp.R
import com.github.kvn.androidApp.vpn.KVNVpnService
import com.github.kvn.androidApp.vpn.VpnStateHolder
import com.github.kvn.engine.VpnState
import com.github.kvn.notification.NotificationStrings
import com.github.kvn.notification.loadNotificationStrings
import com.github.kvn.storage.KSafeConfigStore
import com.github.kvn.viewmodel.selectedConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The Quick Settings tile: the saved server on and off without opening KVN.
 *
 * It runs in the app's process, where [VpnStateHolder] is the tunnel's
 * state; a process Android started only for the tile has no tunnel, and the
 * holder's initial Disconnected is true. The state is followed while the
 * shade is open, between [onStartListening] and [onStopListening].
 *
 * What to connect is [KVNVpnService]'s to find, as for a start from the
 * system. The tile only checks that the start can succeed, and opens the app
 * where it can't: the consent dialog needs an activity, and an empty list
 * needs a server.
 */
class VpnTileService : TileService() {
    private val log = Logger.withTag("KVN")
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var listening: Job? = null
    private var strings: NotificationStrings? = null

    override fun onStartListening() {
        super.onStartListening()
        show(VpnStateHolder.state.value)
        listening?.cancel()
        listening =
            scope.launch {
                // Loaded on every opening, so a language change reaches a service that outlives it.
                strings = loadNotificationStrings()
                VpnStateHolder.state.collect(::show)
            }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        // TileService's own calls onStopListening when the tile is still listening.
        super.onDestroy()
        scope.cancel()
    }

    override fun onClick() {
        super.onClick()
        val tap = tileTap(VpnStateHolder.state.value, isLocked)
        log.i { "tile tapped: $tap" }
        when (tap) {
            TileTap.CONNECT -> connect()
            TileTap.DISCONNECT -> disconnect()
            TileTap.UNLOCK_TO_DISCONNECT -> unlockAndRun(::disconnect)
            TileTap.NOTHING -> Unit
        }
    }

    private fun connect() {
        val _ =
            scope.launch {
                if (VpnService.prepare(this@VpnTileService) != null || !hasServer()) {
                    openApp()
                    return@launch
                }
                try {
                    ContextCompat.startForegroundService(
                        this@VpnTileService,
                        KVNVpnService.startSavedIntent(this@VpnTileService),
                    )
                } catch (refused: IllegalStateException) {
                    // ForegroundServiceStartNotAllowedException, API 31+.
                    log.e(refused) { "Android refused the tile's start" }
                    openApp()
                }
            }
    }

    private suspend fun hasServer(): Boolean =
        KSafeConfigStore(KvnApplication.from(this).kSafe).load().selectedConfig() != null

    /** Asked again after an unlock: the session may have ended meanwhile, and a stop would start the service. */
    private fun disconnect() {
        if (tileTap(VpnStateHolder.state.value, locked = false) != TileTap.DISCONNECT) return
        val _ = startService(KVNVpnService.stopIntent(this))
    }

    // Lint wants the PendingIntent overload everywhere; it exists from API 34 on.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, AppActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun show(state: VpnState) {
        // Null once the shade has let go of the tile.
        val tile = qsTile ?: return
        val look = tileLook(state, strings)
        tile.state = look.state
        // Filled when on, outlined otherwise, as Android's own tiles do.
        val icon = if (look.state == Tile.STATE_ACTIVE) R.drawable.ic_tile_on else R.drawable.ic_tile_off
        tile.icon = Icon.createWithResource(this, icon)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = look.subtitle
        tile.updateTile()
    }
}
