package com.github.kvn.gradle

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import java.io.File
import java.util.Properties

/**
 * `true` builds shoes from source for every platform this build needs it
 * for, in place of downloading the release: Android when an APK is built,
 * the daemon when the desktop app is. Opt-in, because it needs Rust and the
 * platform's toolchain (see the `kvn/scripts/build-*.sh` that run); the
 * download stays what CI and a fresh clone get.
 */
internal const val BUILD_SHOES_PROPERTY = "kvn.shoes.build"

/**
 * A shoes checkout to build, for a change that is not tagged yet. Without
 * it the build clones the tag `kvn-<version>` of the pinned release.
 */
internal const val SHOES_SOURCE_PROPERTY = "kvn.shoes.source"

/** A rustup toolchain to build with, as `RUSTUP_TOOLCHAIN`, where `stable` is too old. */
internal const val SHOES_TOOLCHAIN_PROPERTY = "kvn.shoes.toolchain"

/**
 * A KVN setting: the Gradle property [name], or else the line of the root's
 * `local.properties` that names it — where settings for one machine belong,
 * and the only place an IDE's Gradle sync reads them from without a flag.
 */
internal fun Project.kvnSetting(name: String): Provider<String> =
    providers.gradleProperty(name).orElse(
        providers
            .fileContents(rootProject.layout.projectDirectory.file("local.properties"))
            .asText
            .map { localProperty(it, name).orEmpty() }
            .filter { it.isNotBlank() },
    )

/** The value [name] has in the text of a `local.properties`, or null. */
internal fun localProperty(
    text: String,
    name: String,
): String? = Properties().apply { load(text.reader()) }.getProperty(name)?.trim()

/** Whether [BUILD_SHOES_PROPERTY] is on. */
internal fun Project.buildsShoesFromSource(): Boolean =
    kvnSetting(BUILD_SHOES_PROPERTY).map { it.toBoolean() }.getOrElse(false)

/** The checkout [SHOES_SOURCE_PROPERTY] names, relative to the root when it is not absolute. */
internal fun Project.shoesSourceDir(): Provider<File> =
    kvnSetting(SHOES_SOURCE_PROPERTY).map { path ->
        File(path.replaceFirst(Regex("^~(?=/|$)"), System.getProperty("user.home")))
            .let { if (it.isAbsolute) it else rootProject.rootDir.resolve(path) }
    }

/**
 * Whether this build bundles a shoes that is not the pinned release: a
 * daemon from [LOCAL_DAEMON_PROPERTY], or one built from a checkout. One
 * built from the pinned tag is the release, rebuilt, and says so when asked
 * its version.
 */
internal fun Project.bundlesLocalShoes(): Boolean =
    providers.gradleProperty(LOCAL_DAEMON_PROPERTY).isPresent ||
        (buildsShoesFromSource() && shoesSourceDir().isPresent)

/** The tag of the `kvn` branch a release is published from: `kvn-0.10.4` for `v0.10.4`. */
internal fun shoesSourceTag(version: String): String = "kvn-${version.removePrefix("v")}"

/**
 * The `PATH` the build scripts run with: [inherited], after the directories
 * rustup installs `cargo` into, and before Homebrew's.
 *
 * A Gradle daemon started by an IDE has the GUI's `PATH`, which on macOS has
 * none of them; the scripts would fail on `cargo`. Where a directory holds a
 * dangling link, as `~/.cargo/bin/cargo` can after Homebrew moves rustup,
 * the shell passes over it to the next.
 */
internal fun shoesBuildPath(
    home: File,
    inherited: String?,
    exists: (File) -> Boolean = File::isDirectory,
): String {
    val rust = listOf(home.resolve(".cargo/bin"), File("/opt/homebrew/opt/rustup/bin"))
    val tools = listOf(File("/opt/homebrew/bin"), File("/usr/local/bin"))
    val own = inherited.orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() }
    return (rust.filter(exists).map { it.path } + own + tools.filter(exists).map { it.path })
        .distinct()
        .joinToString(File.pathSeparator)
}
