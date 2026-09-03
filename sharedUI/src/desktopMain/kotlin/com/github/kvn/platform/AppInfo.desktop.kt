package com.github.kvn.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * `Implementation-Version` from [AppInfoMarker]'s jar manifest.
 *
 * [AppInfoMarker] lives in `sharedUI`, so this reads **sharedUI's** jar
 * manifest, not `desktopApp`'s — `sharedUI` cannot reference a `desktopApp`
 * class to anchor on the app's own jar without inverting the module
 * dependency. No build file in this repo sets `Implementation-Version` on
 * any jar today, so this always reports [UNKNOWN_VERSION], packaged build or
 * not. Wiring a real app version through is future work for whoever adds
 * that manifest entry — see the desktop UI harness's final-fix report.
 */
@Composable
actual fun appVersionName(): String =
    remember { AppInfoMarker::class.java.getPackage()?.implementationVersion ?: UNKNOWN_VERSION }

@Composable
actual fun platformName(): String = remember { "${System.getProperty("os.name")} ${System.getProperty("os.version")}" }

/** Anchors the package whose manifest version [appVersionName] reads. */
private object AppInfoMarker
