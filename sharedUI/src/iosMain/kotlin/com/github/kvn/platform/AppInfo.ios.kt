package com.github.kvn.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.Foundation.NSBundle
import platform.UIKit.UIDevice

@Composable
actual fun appVersionName(): String =
    remember {
        NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String
            ?: UNKNOWN_VERSION
    }

@Composable
actual fun platformName(): String =
    remember {
        val device = UIDevice.currentDevice
        "${device.systemName} ${device.systemVersion}"
    }
