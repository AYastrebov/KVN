package com.github.kvn.androidApp.vpn

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.github.kvn.engine.VpnState
import com.github.kvn.vpn.VpnController
import kotlinx.coroutines.flow.StateFlow

private val log = Logger.withTag("KVN/Controller")

/**
 * Real Android [VpnController] — drives [KVNVpnService] over `startService`
 * intents and reads back state from [VpnStateHolder].
 *
 * Mirrors the same permission flows DebugPanel owns:
 *
 *  - [VpnService.prepare] returns `null` if the user already granted VPN
 *    consent for this app. Otherwise it returns an Intent we have to launch
 *    via an Activity-result contract; on `RESULT_OK` we proceed, on anything
 *    else we publish [VpnState.Error]. The launcher itself is created in the
 *    Compose scope by [rememberAndroidVpnController].
 *  - `POST_NOTIFICATIONS` (API 33+) is asked once on the first start so the
 *    foreground-service notification is visible. Denial is non-fatal.
 *
 * The controller does not own a coroutine scope — state is exposed directly
 * from [VpnStateHolder], which is a process-wide singleton.
 */
class AndroidVpnController internal constructor(
    private val context: Context,
    private val ensureNotificationPermission: () -> Unit,
    private val requestConsent: (vlessUrl: String, prepareIntent: Intent) -> Unit,
) : VpnController {

    override val state: StateFlow<VpnState> = VpnStateHolder.state

    override fun start(vlessUrl: String) {
        log.i { "start() — current state ${VpnStateHolder.state.value::class.simpleName}" }
        ensureNotificationPermission()
        val prep = VpnService.prepare(context)
        if (prep == null) {
            log.i { "VPN consent already granted — startService(ACTION_START)" }
            startService(context, vlessUrl)
        } else {
            log.i { "VPN consent required — launching system dialog" }
            requestConsent(vlessUrl, prep)
        }
    }

    override fun stop() {
        log.i { "stop() — startService(ACTION_STOP)" }
        // ACTION_STOP via startService — KVNVpnService runs the teardown inline,
        // because plain stopService doesn't reach onDestroy until the TUN is
        // released, and that release happens inside the teardown itself.
        context.startService(
            Intent(context, KVNVpnService::class.java).setAction(KVNVpnService.ACTION_STOP),
        )
    }

    internal companion object {
        fun startService(context: Context, vlessUrl: String) {
            VpnStateHolder.update(VpnState.Connecting)
            context.startService(
                Intent(context, KVNVpnService::class.java)
                    .setAction(KVNVpnService.ACTION_START)
                    .putExtra(KVNVpnService.EXTRA_VLESS_URL, vlessUrl),
            )
        }
    }
}

/**
 * Returns an [AndroidVpnController] with the prepare-consent and
 * notification-permission launchers wired into the surrounding Composition.
 *
 * The launchers must be Compose-scoped (so they survive recreation through
 * `rememberLauncherForActivityResult`), which is why this is a Composable
 * factory rather than a plain constructor.
 */
@Composable
fun rememberAndroidVpnController(): VpnController {
    val context = LocalContext.current
    val applicationContext = context.applicationContext

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* user choice — Toasting here is more noise than signal; service runs either way */ }

    // Holds the URL the user pressed Start with, while we wait for the system
    // consent dialog. Cleared on result.
    val pendingUrl = remember { mutableStateOf<String?>(null) }

    val prepareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val url = pendingUrl.value
        pendingUrl.value = null
        if (url == null) return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            AndroidVpnController.startService(applicationContext, url)
        } else {
            VpnStateHolder.update(VpnState.Error("VPN permission denied"))
        }
    }

    return remember(applicationContext) {
        AndroidVpnController(
            context = applicationContext,
            ensureNotificationPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        applicationContext, Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        log.i { "Requesting POST_NOTIFICATIONS" }
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            },
            requestConsent = { url, prepareIntent ->
                pendingUrl.value = url
                prepareLauncher.launch(prepareIntent)
            },
        )
    }
}
