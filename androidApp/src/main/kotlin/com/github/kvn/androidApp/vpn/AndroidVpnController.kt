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
import com.github.kvn.engine.DNS_CHOICE_CUSTOM_NAME
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.encodeToJson
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow

private val log = Logger.withTag("KVN")

/**
 * Non-identifying form of a [DnsChoice] for logcat — a preset's name, or
 * `Custom(<type>)` with no IP/TLS name, which are the user's own resolver
 * details and must not be logged.
 */
private fun DnsChoice.logLabel(): String =
    when (this) {
        is DnsChoice.Preset -> provider.name
        is DnsChoice.Custom -> "Custom($type)"
    }

/**
 * Real Android [VpnController] — drives [KVNVpnService] over `startService`
 * intents and reads back state from [VpnStateHolder].
 *
 * Mirrors the same permission flows DebugPanel used to own:
 *
 *  - [VpnService.prepare] returns `null` if the user already granted VPN
 *    consent for this app. Otherwise it returns an Intent we have to launch
 *    via an Activity-result contract; on `RESULT_OK` we proceed, on anything
 *    else we publish [VpnState.Error]. The launcher itself is created in the
 *    Compose scope by [rememberAndroidVpnController].
 *  - `POST_NOTIFICATIONS` (API 33+) is asked once on the first start so the
 *    foreground-service notification is visible. Denial is non-fatal but
 *    surfaces a [warnings] message so the UI can show a Snackbar.
 *
 * The controller does not own a coroutine scope — state is exposed directly
 * from [VpnStateHolder], which is a process-wide singleton.
 */
class AndroidVpnController internal constructor(
    private val context: Context,
    // Owned by the Compose factory so the notification-permission launcher
    // (which is also Compose-scoped) and this controller share one emitter.
    private val warningsEmitter: MutableSharedFlow<VpnWarning>,
    private val ensureNotificationPermission: () -> Unit,
    private val requestConsent: (shareLink: String, dns: DnsChoice, prepareIntent: Intent) -> Unit,
) : VpnController {

    override val state: StateFlow<VpnState> = VpnStateHolder.state
    override val warnings: SharedFlow<VpnWarning> = warningsEmitter.asSharedFlow()

    override fun start(shareLink: String, dns: DnsChoice) {
        log.i {
            "start() — current state ${VpnStateHolder.state.value::class.simpleName}, dns=${dns.logLabel()}"
        }
        ensureNotificationPermission()
        val prep = VpnService.prepare(context)
        if (prep == null) {
            log.i { "VPN consent already granted — startService(ACTION_START)" }
            startService(context, shareLink, dns)
        } else {
            log.i { "VPN consent required — launching system dialog" }
            requestConsent(shareLink, dns, prep)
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
        fun startService(context: Context, shareLink: String, dns: DnsChoice = DnsChoice.Default) {
            VpnStateHolder.update(VpnState.Connecting)
            context.startService(
                Intent(context, KVNVpnService::class.java)
                    .setAction(KVNVpnService.ACTION_START)
                    .putExtra(KVNVpnService.EXTRA_SHARE_LINK, shareLink)
                    .putExtra(
                        KVNVpnService.EXTRA_DNS_PROVIDER,
                        when (dns) {
                            is DnsChoice.Preset -> dns.provider.name
                            is DnsChoice.Custom -> DNS_CHOICE_CUSTOM_NAME
                        },
                    ).putExtra(
                        KVNVpnService.EXTRA_DNS_CUSTOM,
                        (dns as? DnsChoice.Custom)?.encodeToJson(),
                    ),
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
    val applicationContext = LocalContext.current.applicationContext

    // Lifted out of the controller so both the permission launcher and the
    // controller share one emitter. extraBufferCapacity = 1 lets a tryEmit
    // succeed even if the collector hasn't started yet (typical right after
    // process start).
    val warningsEmitter = remember {
        MutableSharedFlow<VpnWarning>(extraBufferCapacity = 1)
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            log.i { "POST_NOTIFICATIONS denied — emitting warning" }
            warningsEmitter.tryEmit(VpnWarning.NotificationPermissionDenied)
        }
    }

    // Holds the URL and DNS provider the user pressed Start with, while we
    // wait for the system consent dialog. Cleared on result.
    val pendingUrl = remember { mutableStateOf<String?>(null) }
    val pendingDns = remember { mutableStateOf<DnsChoice>(DnsChoice.Default) }

    val prepareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val url = pendingUrl.value
        val dns = pendingDns.value
        pendingUrl.value = null
        if (url == null) return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            AndroidVpnController.startService(applicationContext, url, dns)
        } else {
            VpnStateHolder.update(VpnState.Error("VPN permission denied"))
        }
    }

    return remember(applicationContext, notificationLauncher, prepareLauncher) {
        AndroidVpnController(
            context = applicationContext,
            warningsEmitter = warningsEmitter,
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
            requestConsent = { url, dns, prepareIntent ->
                pendingUrl.value = url
                pendingDns.value = dns
                prepareLauncher.launch(prepareIntent)
            },
        )
    }
}
