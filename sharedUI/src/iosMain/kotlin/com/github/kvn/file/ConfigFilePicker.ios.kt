package com.github.kvn.file

import androidx.compose.runtime.Composable

/** Not yet on iOS: a `UIDocumentPickerViewController` needs Xcode to build and try. */
@Composable
actual fun rememberConfigFilePicker(): ConfigFilePicker? = null
