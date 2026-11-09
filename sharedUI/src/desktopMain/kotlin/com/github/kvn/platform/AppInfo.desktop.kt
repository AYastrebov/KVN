package com.github.kvn.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
actual fun platformName(): String = remember { osLabel() }

private fun osLabel(): String = "${System.getProperty("os.name")} ${System.getProperty("os.version")}"

/** "Mac OS X 15.6, aarch64". */
actual fun reportPlatformLine(): String = "${osLabel()}, ${System.getProperty("os.arch")}"
