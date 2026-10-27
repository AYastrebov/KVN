package com.github.kvn.platform

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
actual fun platformName(): String = remember { "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" }
