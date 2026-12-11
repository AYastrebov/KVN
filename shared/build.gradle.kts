@file:OptIn(ExperimentalKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.ReturnValueCheckerMode

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlinx.serialization)
}

version = "0.0.1-SNAPSHOT"
group = "com.github.ayastrebov.kvn"
description = "KVN shared models, session logic and services — no UI, no engine integration code"

kotlin {
    jvmToolchain(17)

    // The unused return value checker, for every function this module
    // declares and not only the annotated ones in the standard library: a
    // dropped result is a compiler warning. A result dropped on purpose is
    // written `val _ = call()`; a function whose result is a by-product (the
    // value it replaced, `this`) is marked `@IgnorableReturnValue`. Tests
    // stay in the default mode, which still reports a dropped result of a
    // main function but leaves the tests' own helpers alone. All four
    // modules set this.
    returnValueCheckerMode = ReturnValueCheckerMode.Full
    returnValueCheckerModeForTests = ReturnValueCheckerMode.Check

    jvm("desktop")

    android {
        namespace = "com.github.ayastrebov.kvn.shared"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26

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
            // ConfigStore's KSafe parameter is part of this module's surface,
            // and the apps construct the KSafe themselves — api.
            api(libs.ksafe)
            // PublicIpInfoFetcher's client; the engines are per platform below.
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.client.serialization)
            implementation(libs.ktor.serialization.json)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }

        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.ktor.client.okhttp)
        }

        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }

        getByName("desktopMain") {
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }
    }
}
