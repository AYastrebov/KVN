package com.github.kvn.qr

import androidx.compose.runtime.Composable

/** No camera scanner on desktop; the UI hides the affordance for `null`. */
@Composable
actual fun rememberQrScanner(): QrScanner? = null
