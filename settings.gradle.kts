rootProject.name = "KVN"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

includeBuild("build-logic")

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