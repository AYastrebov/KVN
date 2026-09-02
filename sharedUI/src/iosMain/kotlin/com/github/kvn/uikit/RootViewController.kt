package com.github.kvn.uikit

import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene

/**
 * The view controller to present from.
 *
 * `UIApplication.keyWindow` is the obvious call and the wrong one: deprecated
 * since iOS 13, and nil whenever no window is key -- which a scene-based app
 * can be while perfectly visible. A presentation guarded by `?: return` then
 * silently does nothing, and the button looks broken.
 *
 * Walks the connected window scenes for the key window first, then settles
 * for any window at all.
 */
internal fun rootViewController(): UIViewController? {
    val windows =
        UIApplication.sharedApplication.connectedScenes
            .filterIsInstance<UIWindowScene>()
            .flatMap { it.windows.filterIsInstance<UIWindow>() }
    val window = windows.firstOrNull { it.keyWindow } ?: windows.firstOrNull()
    return window?.rootViewController
}
