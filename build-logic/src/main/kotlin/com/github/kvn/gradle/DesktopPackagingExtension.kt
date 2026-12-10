package com.github.kvn.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property

/**
 * Knobs for [DesktopPackagingPlugin].
 *
 * The first three were literals inside `desktopApp/build.gradle.kts` before the
 * packaging logic moved here. They are properties now so the values stay
 * visible and overridable from the consuming script without the *logic*
 * moving back into it.
 */
abstract class DesktopPackagingExtension {
    /**
     * The app-image directory name Compose/jpackage produces, i.e. the
     * `packageName` of the produced application.
     *
     * **This must equal `nativeDistributions.packageName` in the consuming
     * build script.** Nothing enforces it: the fix-up tasks below point at
     * Compose's output layout by path, computed up front rather than read off
     * the live jpackage task (see [DesktopPackagingPlugin] for why that is not
     * possible), so a `packageName` change that is not mirrored here silently
     * makes the fix-up tasks look at a directory that does not exist. That
     * coupling is not new — it was a comment beside the hardcoded `"KVN"` in
     * the script before; only its location changed.
     *
     * Convention: `KVN`.
     */
    abstract val appName: Property<String>

    /**
     * Absolute path the Linux `.deb`/`.rpm` installs the app under — jpackage's
     * `--install-dir`, whose default for a non-root Linux package is
     * `/opt/<packageName>` lowercased. Used to locate the daemon *inside* a
     * built package when its mode is corrected.
     *
     * Convention: `/opt/kvn`.
     */
    abstract val installRoot: Property<String>

    /**
     * Name of the privileged daemon executable bundled in `app/resources`.
     *
     * Convention: `shoesd`, or `shoesd.exe` on a Windows host — set by
     * [DesktopPackagingPlugin] from [daemonBinaryFileName], which overrides the
     * `shoesd` set below.
     */
    abstract val daemonBinaryName: Property<String>

    /**
     * The application's main class — **must equal `compose.desktop.application.mainClass`**
     * in the consuming script, for the same reason [appName] must mirror
     * `packageName`. On X11 the JDK names every window's `WM_CLASS` after it
     * (dots become dashes, [awtWindowClass]), and the Linux packages' menu
     * entry must carry that as `StartupWMClass` or GNOME and KDE cannot tie
     * the running window to the entry and show a generic icon for it.
     *
     * Convention: `com.github.kvn.desktopApp.MainKt`.
     */
    abstract val mainClass: Property<String>

    /**
     * The `shoesd` release every packaged artifact must carry, checked by
     * running the bundled binary ([daemonVersionProblem]).
     *
     * Convention: the `shoes` entry in `gradle/libs.versions.toml`, set by
     * [DesktopPackagingPlugin].
     */
    abstract val expectedDaemonVersion: Property<String>

    /**
     * Whether a locally built daemon is bundled on purpose, which turns a
     * version mismatch into a warning.
     *
     * Convention: whether `-P`[LOCAL_DAEMON_PROPERTY] is set, or the daemon
     * is built from the checkout [SHOES_SOURCE_PROPERTY] names, by
     * [DesktopPackagingPlugin].
     */
    abstract val localDaemon: Property<Boolean>

    /** Files [AddFilesToDmg] puts at the root of the macOS dmg volume. */
    abstract val dmgExtraFiles: ConfigurableFileCollection

    init {
        appName.convention("KVN")
        installRoot.convention("/opt/kvn")
        daemonBinaryName.convention("shoesd")
        mainClass.convention("com.github.kvn.desktopApp.MainKt")
    }
}
