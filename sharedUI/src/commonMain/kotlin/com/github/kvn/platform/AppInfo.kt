package com.github.kvn.platform

import androidx.compose.runtime.Composable
import com.github.kvn.diagnostics.ReportFacts

/**
 * What this build calls itself, for the About section and for a bug report:
 * `0.4.0 (385)`, or `0.4.0-dev+933d06d (385)` for a build that is not a
 * tagged release. One generated value for every platform ([KvnBuild], from
 * the `com.github.kvn.version` Gradle plugin), the same the store and package
 * versions come from — Android, iOS and desktop no longer each read their own.
 */
@Composable
fun appVersionName(): String = appVersionLabel()

/** [appVersionName] outside a composition, for the crash entry in the engine log. */
@Suppress("FunctionOnlyReturningConstant")
fun appVersionLabel(): String = KvnBuild.LABEL

/** "Android 16", "iOS 18.2" — the half of a bug report the version does not cover. */
@Composable
expect fun platformName(): String

/**
 * The platform line of a problem report: the OS version and what the
 * platform says about the device. The model on Android, the machine
 * identifier on iOS, the CPU architecture on desktop — never a name the
 * user gave the device, nor an identifier of this one.
 */
expect fun reportPlatformLine(): String

/** The header facts of a problem report, the same for every report of this build on this device. */
fun reportFacts(): ReportFacts =
    ReportFacts(
        appVersion = appVersionLabel(),
        platform = reportPlatformLine(),
        engineVersion = KvnBuild.SHOES_VERSION,
    )
