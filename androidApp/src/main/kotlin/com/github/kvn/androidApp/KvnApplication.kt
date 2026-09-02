package com.github.kvn.androidApp

import android.app.Application
import android.content.Context
import com.github.kvn.androidApp.vpn.AndroidLogFiles
import com.github.kvn.androidApp.vpn.VpnNotification
import com.shoesproxy.ShoesNative
import eu.anifantakis.lib.ksafe.KSafe

/**
 * Process-wide initialization. Sets the shoes Rust engine's log level once
 * for the lifetime of the process; the native library itself is loaded
 * automatically when [ShoesNative] is first accessed.
 *
 * Also owns the process-wide [KSafe] vault — the only Context-bound singleton
 * needed for encrypted persistence. Read it from any Activity via
 * `KvnApplication.from(this).kSafe` and wrap it in a `ConfigStore` at the
 * composition entry point.
 */
class KvnApplication : Application() {

    lateinit var kSafe: KSafe
        private set

    override fun onCreate() {
        super.onCreate()
        kSafe = KSafe(this)
        ShoesNative.init("info") // error / warn / info / debug / trace
        AndroidLogFiles.attachEngine(this)
        VpnNotification.ensureChannel(this)
    }

    companion object {
        fun from(context: Context): KvnApplication =
            context.applicationContext as KvnApplication
    }
}
