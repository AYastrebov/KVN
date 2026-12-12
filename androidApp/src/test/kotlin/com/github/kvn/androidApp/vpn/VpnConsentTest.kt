package com.github.kvn.androidApp.vpn

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.StartFailure
import com.github.kvn.session.StartTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VpnConsentTest {
    private val session =
        StartTarget.Session("vless://test@example.org:443", DnsChoice.Custom(CustomDnsType.DOH, "9.9.9.9"))

    @Test
    fun approvalAfterRecreationStartsTheRequestedSessionOnce() {
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { VpnConsent() } }

        fun consent() = ViewModelProvider.create(store, factory)[VpnConsent::class]

        consent().request(session)
        assertEquals(session, consent().resolve(granted = true))
        assertNull(consent().resolve(granted = true))
    }

    @Test
    fun decliningInTheAppReportsTheDeclineAndForgetsTheRequest() {
        val consent = VpnConsent()
        consent.request(session)
        assertEquals(StartTarget.Refused(StartFailure.VPN_CONSENT_DENIED), consent.resolve(granted = false))
        assertNull(consent.resolve(granted = true))
    }
}
