package com.github.kvn.gradle

// The Linux packages' menu entry: where jpackage puts it, and the window
// class it has to name so the desktop can match the running app to it.

/**
 * The `WM_CLASS` the JDK's X11 toolkit gives every window of an app whose
 * main class is [mainClass]: the class name with its dots turned into dashes
 * (`com.github.kvn.desktopApp.MainKt` → `com-github-kvn-desktopApp-MainKt`),
 * as observed with `xprop` on the installed app under JBR 21.
 */
internal fun awtWindowClass(mainClass: String): String = mainClass.replace('.', '-')

/**
 * Where jpackage puts the menu entry it hands to `xdg-desktop-menu` on install:
 * `<installRoot>/lib/<appName lowercased>-<appName>.desktop`.
 */
internal fun installedDesktopEntryPath(
    installRoot: String,
    appName: String,
): String = installRoot.trimEnd('/') + "/lib/" + appName.lowercase() + "-" + appName + ".desktop"

/**
 * [entry] with `StartupWMClass=[windowClass]` as the first key of its
 * `[Desktop Entry]` group, replacing one already there. jpackage writes the
 * entry without it and Compose offers no option to add it; without it the
 * desktop matches a window to an entry by the entry's file name, which is
 * never the window's class here, and shows a generic icon in the dash and the
 * task switcher.
 */
internal fun withStartupWmClass(
    entry: String,
    windowClass: String,
): String {
    val lines = entry.lines().filterNot { it.startsWith("StartupWMClass=") }
    val group = lines.indexOfFirst { it.trim() == "[Desktop Entry]" }
    check(group >= 0) { "not a desktop entry: no [Desktop Entry] group" }
    return (lines.take(group + 1) + "StartupWMClass=$windowClass" + lines.drop(group + 1)).joinToString("\n")
}
