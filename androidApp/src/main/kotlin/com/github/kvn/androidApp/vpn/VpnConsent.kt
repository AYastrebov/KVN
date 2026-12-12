package com.github.kvn.androidApp.vpn

import androidx.lifecycle.ViewModel
import com.github.kvn.engine.StartFailure
import com.github.kvn.session.StartTarget

/** Keeps the request across configuration changes without writing the share link to saved state. */
internal class VpnConsent : ViewModel() {
    private var pending: StartTarget.Session? = null

    fun request(session: StartTarget.Session) {
        pending = session
    }

    fun resolve(granted: Boolean): StartTarget? {
        val session = pending ?: return null
        pending = null
        return if (granted) session else StartTarget.Refused(StartFailure.VPN_CONSENT_DENIED)
    }
}
