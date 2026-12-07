package com.github.kvn.desktopApp.tray

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation

/**
 * Gives Compose its Skia backend, for a test that draws with no application running.
 *
 * Since Compose 1.13 every bitmap, path and canvas comes from a backend that
 * has to be registered first. `application {}` does it before composing, so
 * the app never has to; there is no public call. Safe to repeat.
 */
@OptIn(InternalComposeUiApi::class)
internal fun registerComposeGraphics() = registerSkikoComposeImplementation()
