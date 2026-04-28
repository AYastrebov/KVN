package com.github.kvn.qr

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

@Composable
actual fun rememberQrScanner(): QrScanner? {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
        ?: return null
    return remember(activity) { MlKitQrScanner(activity) }
}

private class MlKitQrScanner(private val activity: Activity) : QrScanner {
    override suspend fun scan(): String? {
        ensureModuleInstalled()
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        val scanner = GmsBarcodeScanning.getClient(activity, options)
        return suspendCancellableCoroutine { cont ->
            scanner.startScan()
                .addOnSuccessListener { barcode -> cont.resume(barcode.rawValue) }
                .addOnCanceledListener { cont.resume(null) }
                .addOnFailureListener { cont.resume(null) }
        }
    }

    private suspend fun ensureModuleInstalled() {
        val moduleInstallClient = ModuleInstall.getClient(activity)
        val request = ModuleInstallRequest.newBuilder()
            .addApi(GmsBarcodeScanning.getClient(activity))
            .build()
        suspendCancellableCoroutine<Unit> { cont ->
            moduleInstallClient.installModules(request)
                .addOnSuccessListener { cont.resume(Unit) }
                .addOnFailureListener { cont.resume(Unit) }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
