// Gradle's documented order for a settings script: `pluginManagement` first,
// then `plugins`, then everything else. Gradle 9.6.1 in fact accepts the
// blocks in any order here (measured — no error, and nothing under
// `--warning-mode all`), but the documented layout is the one that stays
// correct if that leniency ever tightens, and it puts the repositories that
// resolve the settings plugin above the block that needs them.
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("android.*")
            }
        }
        gradlePluginPortal()
        mavenCentral()
        maven("https://packages.jetbrains.team/maven/p/firework/dev")
    }
}

// Provisions a toolchain Gradle cannot find locally. It exists for the
// JetBrains Runtime the desktop app is pinned to (see `desktopRuntime` in
// desktopApp/build.gradle.kts): JBR is not something a machine is likely to
// have unless IntelliJ put it there, and without this a fresh clone fails
// configuration instead of fetching it. foojay serves the current build,
// 21.0.11, as `jbrsdk_jcef` — the SDK variant, which carries the jmods jlink
// needs to build the packaged runtime image.
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "KVN"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

// The convention plugins the modules apply — `com.github.kvn.shoes-binary` on
// the root project, `com.github.kvn.desktop-packaging` on desktopApp. A
// top-level `includeBuild` (rather than one inside `pluginManagement`) is
// enough for both: verified after this reordering by resolving a :desktopApp
// task, which fails outright if the plugin marker cannot be found.
includeBuild("build-logic")

dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("android.*")
            }
        }
        mavenCentral()
        maven("https://packages.jetbrains.team/maven/p/firework/dev")
    }
}
include(":shared")
include(":sharedUI")
include(":androidApp")
include(":desktopApp")
