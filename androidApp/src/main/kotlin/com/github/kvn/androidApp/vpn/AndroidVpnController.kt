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
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.VpnState
import com.github.kvn.session.StartTarget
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
 * The permission flows it owns:
 *
 *  - [VpnService.prepare] returns `null` if the user already granted VPN
 *    consent for this app. Otherwise it returns an Intent we have to launch
 *    via an Activity-result contract; on `RESULT_OK` we proceed, on anything
 *    else we publish [VpnState.Error]. The launcher itself is created in the
 *    Compose scope by [rememberAndroidVpnController]. [VpnConsent] keeps
 *    the pending request across configuration changes while the dialog is open.
 *  - On API 33+, each start requests `POST_NOTIFICATIONS` if missing.
 *    Denial emits a [warnings] message and the VPN can still connect.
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
        context.startService(KVNVpnService.stopIntent(context))
    }

    internal companion object {
        fun startService(context: Context, shareLink: String, dns: DnsChoice = DnsChoice.Default) {
            VpnStateHolder.update(VpnState.Connecting)
            context.startService(KVNVpnService.startIntent(context, shareLink, dns))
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
internal fun rememberAndroidVpnController(consent: VpnConsent): VpnController {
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

    val prepareLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            when (val target = consent.resolve(result.resultCode == Activity.RESULT_OK)) {
                is StartTarget.Session ->
                    AndroidVpnController.startService(applicationContext, target.shareLink, target.dns)
                is StartTarget.Refused ->
                    VpnStateHolder.update(VpnState.Error(target.failure.message(), startFailure = target.failure))
                null -> Unit
            }
        }

    return remember(applicationContext, notificationLauncher, prepareLauncher) {
        AndroidVpnController(
            context = applicationContext,
            warningsEmitter = warningsEmitter,
            ensureNotificationPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted =
                        ContextCompat.checkSelfPermission(
                            applicationContext,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        log.i { "Requesting POST_NOTIFICATIONS" }
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            },
            requestConsent = { url, dns, prepareIntent ->
                consent.request(StartTarget.Session(url, dns))
                prepareLauncher.launch(prepareIntent)
            },
        )
    }
}
