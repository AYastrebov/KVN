// An included build resolves toolchains with its own settings, not the root
// build's, so the root's foojay resolver does not reach the `jvmToolchain(17)`
// in build.gradle.kts. Without this, a machine with no local JDK 17 fails
// configuring the root project here, before the root's resolver ever runs.
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "build-logic"
