package com.github.kvn.androidApp

import android.app.Application
import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import com.github.kvn.androidApp.vpn.AndroidLogFiles
import com.github.kvn.androidApp.vpn.VpnNotification
import com.github.kvn.platform.platformLabel
import com.shoesproxy.ShoesNative
import eu.anifantakis.lib.ksafe.KSafe
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit.MILLIS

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
        installCrashLog()
        kSafe = KSafe(this)
        ShoesNative.init("info") // error / warn / info / debug / trace
        AndroidLogFiles.attachEngine(this)
        VpnNotification.ensureChannel(this)
    }

    /**
     * A crash leaves its entry in the engine log, the file the Logs screen
     * shows and shares, before Android ends the process. Installed first, so
     * a crash in the rest of the start-up is recorded too; the log directory
     * is made on the first read of the store.
     */
    private fun installCrashLog() {
        Thread.setDefaultUncaughtExceptionHandler(
            CrashLog.handler(previous = Thread.getDefaultUncaughtExceptionHandler()) { thread, throwable ->
                AndroidLogFiles.append(this, CrashLog.format(thread, throwable, versionLine(), now()))
            },
        )
    }

    /** Local time with its offset, next to the engine's own local-time lines. */
    private fun now(): String = OffsetDateTime.now().truncatedTo(MILLIS).toString()

    private fun versionLine(): String {
        val info = packageManager.getPackageInfo(packageName, 0)
        return "KVN ${info.versionName} (${PackageInfoCompat.getLongVersionCode(info)}), ${platformLabel()}"
    }

    companion object {
        fun from(context: Context): KvnApplication = context.applicationContext as KvnApplication
    }
}
