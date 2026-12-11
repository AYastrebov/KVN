package com.github.kvn.androidApp.tile

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import co.touchlab.kermit.Logger
import com.github.kvn.androidApp.R
import com.github.kvn.androidApp.vpn.VpnStateHolder
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.launch

/**
 * Whether to offer the tile now: once, at the first connect the app sees,
 * which is the moment the tile would have been useful. Android asks the
 * user, and it says nothing when the tile is already in the shade.
 */
internal fun shouldOfferTile(
    state: VpnState,
    offered: Boolean,
): Boolean = !offered && state is VpnState.Connected

/**
 * Whether the user has had the offer: an answer, a tile already added, or
 * a dismissal (a result Android hides from apps, 3). An error, such as the
 * app leaving the foreground, leaves the offer for the next connect.
 */
internal fun tileOfferSettled(result: Int): Boolean = result in 0 until FIRST_TILE_ADD_ERROR

/** `StatusBarManager` documents every result from here on as an error; its own constant is private. */
private const val FIRST_TILE_ADD_ERROR = 1000

/**
 * Offers the Quick Settings tile through Android's own dialog
 * (`requestAddTileService`, API 33+). Nothing else tells the user the tile
 * exists. Asked while the activity is resumed, as Android requires.
 */
internal object TileOffer {
    private val log = Logger.withTag("KVN")
    private const val PREFS = "tile_offer"
    private const val OFFERED = "offered"

    fun watch(activity: ComponentActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var pending = false
        val _ =
            activity.lifecycleScope.launch {
                activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    VpnStateHolder.state.collect { state ->
                        if (pending || !shouldOfferTile(state, prefs.getBoolean(OFFERED, false))) return@collect
                        pending = true
                        offer(activity) { result ->
                            pending = false
                            log.i { "tile offer: result $result" }
                            if (tileOfferSettled(result)) prefs.edit().putBoolean(OFFERED, true).apply()
                        }
                    }
                }
            }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun offer(
        activity: ComponentActivity,
        done: (Int) -> Unit,
    ) {
        val component = ComponentName(activity, VpnTileService::class.java)
        // The tile's own label, from the manifest, so the dialog names it as the shade will.
        val label = activity.packageManager.getServiceInfo(component, 0).loadLabel(activity.packageManager)
        activity
            .getSystemService(StatusBarManager::class.java)
            .requestAddTileService(
                component,
                label,
                Icon.createWithResource(activity, R.drawable.ic_tile_on),
                activity.mainExecutor,
                done,
            )
    }
}
