package com.github.kvn.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * `Implementation-Version` from the jar manifest when the app is packaged;
 * a plain `:desktopApp:run` has no manifest and reports [UNKNOWN_VERSION].
 */
@Composable
actual fun appVersionName(): String =
    remember { AppInfoMarker::class.java.getPackage()?.implementationVersion ?: UNKNOWN_VERSION }

@Composable
actual fun platformName(): String = remember { "${System.getProperty("os.name")} ${System.getProperty("os.version")}" }

/** Anchors the package whose manifest version [appVersionName] reads. */
private object AppInfoMarker
