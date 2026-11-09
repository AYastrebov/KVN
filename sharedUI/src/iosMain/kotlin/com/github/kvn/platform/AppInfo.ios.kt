package com.github.kvn.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.UIKit.UIDevice
import platform.posix.uname
import platform.posix.utsname

@Composable
actual fun platformName(): String = remember { osLabel() }

private fun osLabel(): String {
    val device = UIDevice.currentDevice
    return "${device.systemName} ${device.systemVersion}"
}

/**
 * "iOS 18.2, iPhone16,2": the machine identifier from `uname`, which names
 * the model. `UIDevice.model` says only "iPhone", and `UIDevice.name` is
 * what the user called the device, which a public report must not carry.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun reportPlatformLine(): String {
    val machine =
        memScoped {
            val info = alloc<utsname>()
            if (uname(info.ptr) == 0) info.machine.toKString() else "unknown"
        }
    return "${osLabel()}, $machine"
}
