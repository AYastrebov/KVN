import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlinx.serialization)
}

version = "0.0.1-SNAPSHOT"
group = "com.github.ayastrebov.kvn"
description = "KVN shared models and engine logic — no UI, no engine integration code"

kotlin {
    jvmToolchain(17)

    // jvm("desktop") // desktop disabled — not a priority right now

    android {
        namespace = "com.github.ayastrebov.kvn.shared"
        compileSdk = 37
        minSdk = 24

        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }

        withHostTest {}
    }

    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.core)
            implementation(libs.kermit)
            // api, not implementation: LogFileStore's constructor takes a
            // kotlinx.io Path, so the type is part of this module's public
            // surface and every consumer needs it resolvable too.
            api(libs.kotlinx.io.core)
            implementation(libs.ktor.network)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }

        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
        }
    }
}
