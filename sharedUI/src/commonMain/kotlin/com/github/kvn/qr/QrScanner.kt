package com.github.kvn.qr

import androidx.compose.runtime.Composable

/**
 * Scans a single QR code via the platform's native scanner UI.
 *
 * The Compose layer never sees a camera preview — Android delegates to ML Kit's
 * Code Scanner Activity, iOS presents an AVFoundation view controller. Returns
 * the decoded payload, or `null` if the user cancelled / nothing was scanned.
 */
interface QrScanner {
    suspend fun scan(): String?
}

/**
 * Returns the platform's QR scanner, or `null` on platforms that don't support
 * one (e.g. JVM/Desktop). UI should hide the *Scan QR* affordance when null.
 */
@Composable
expect fun rememberQrScanner(): QrScanner?
