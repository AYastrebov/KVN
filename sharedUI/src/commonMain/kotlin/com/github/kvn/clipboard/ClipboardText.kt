package com.github.kvn.clipboard

import androidx.compose.ui.platform.Clipboard

/**
 * Read the platform clipboard's primary plain-text payload, or `null` if the
 * clipboard is empty / non-textual.
 *
 * Compose Multiplatform 1.10's [Clipboard] only exposes `getClipEntry()` in
 * commonMain — the per-platform `ClipEntry` actuals diverge on how text is
 * extracted (Android: `clipData.getItemAt(0).text`; iOS: experimental
 * `getPlainText()`). This helper hides that split.
 */
internal expect suspend fun Clipboard.readPlainText(): String?

/**
 * Put [text] on the platform clipboard as plain text.
 *
 * The mirror of [readPlainText], and split for the same reason: constructing a
 * `ClipEntry` needs the platform type on each side. Throws when the platform
 * clipboard refuses the write; [rememberCopyWithConfirmation] turns that into
 * a message.
 */
internal expect suspend fun Clipboard.writePlainText(text: String)
