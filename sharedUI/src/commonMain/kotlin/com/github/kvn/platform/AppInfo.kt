package com.github.kvn.platform

import androidx.compose.runtime.Composable

/**
 * What this build calls itself, for the About section and for a bug report.
 *
 * Composable because Android reads it from the package manager through
 * `LocalContext` — the same shape as the clipboard and QR helpers next door.
 * Never throws: a build with no version metadata reports [UNKNOWN_VERSION]
 * rather than taking the Settings screen down with it.
 */
@Composable
expect fun appVersionName(): String

/** "Android 16", "iOS 18.2" — the half of a bug report the version does not cover. */
@Composable
expect fun platformName(): String

const val UNKNOWN_VERSION = "unknown"
