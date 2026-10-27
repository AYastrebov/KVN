package com.github.kvn.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
actual fun platformName(): String = remember { "${System.getProperty("os.name")} ${System.getProperty("os.version")}" }
