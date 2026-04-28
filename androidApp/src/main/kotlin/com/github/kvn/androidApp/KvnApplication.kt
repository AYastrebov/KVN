package com.github.kvn.androidApp

import android.app.Application
import com.github.kvn.androidApp.vpn.VpnNotification
import com.shoesproxy.ShoesNative

/**
 * Process-wide initialization. Sets the shoes Rust engine's log level once
 * for the lifetime of the process; the native library itself is loaded
 * automatically when [ShoesNative] is first accessed.
 */
class KvnApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ShoesNative.init("info") // error / warn / info / debug / trace
        VpnNotification.ensureChannel(this)
    }
}
