package com.github.kvn.platform

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
actual fun platformName(): String = remember { platformLabel() }

/** [platformName] outside a composition, for the crash entry in the engine log. */
fun platformLabel(): String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
