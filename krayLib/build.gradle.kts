import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlinx.serialization)
}

val deployVersion = findProperty("XRayDeployVersion") as String?
version = deployVersion?.removePrefix("v") ?: "0.0.1-SNAPSHOT"
group = "com.github.ayastrebov.kray"
description = "KRay VPN engine library — KMP wrapper for libXray"

// Map Kotlin/Native target to the correct XCFramework slice directory
fun xcframeworkSlice(target: KotlinNativeTarget): String {
    val xcf = project.file("libs/ios/LibXray.xcframework").absolutePath
    return when (target.konanTarget.name) {
        "ios_arm64" -> "$xcf/ios-arm64"
        "ios_simulator_arm64", "ios_x64" -> "$xcf/ios-arm64_x86_64-simulator"
        "macos_arm64", "macos_x64" -> "$xcf/macos-arm64_x86_64"
        else -> "$xcf/ios-arm64"
    }
}

kotlin {
    explicitApi()
    jvmToolchain(17)

    // Desktop (macOS/Linux/Windows) — pure JVM, uses xray-core binary via process
    jvm("desktop")

    androidTarget {
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    }

    iosArm64()
    iosSimulatorArm64()

    // Configure cinterop for iOS targets to bind libXray XCFramework
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.IOS }
        .configureEach {
            val frameworkDir = xcframeworkSlice(this)
            compilations.getByName("main") {
                cinterops {
                    val libXray by creating {
                        defFile(project.file("src/nativeInterop/cinterop/libXray.def"))
                        compilerOpts("-F$frameworkDir", "-fmodules")
                    }
                }
            }
            // Linker needs the framework path too for final binary linking
            binaries.all {
                linkerOpts("-F$frameworkDir", "-framework", "LibXray")
            }
        }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.io.core)
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.datetime)
            api(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.core)
            implementation(libs.kermit)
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

android {
    namespace = "com.github.ayastrebov.kray.lib"
    compileSdk = 36
    defaultConfig {
        minSdk = 23
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Add the local libXray AAR as a dependency for Android
dependencies {
    "androidMainImplementation"(fileTree(mapOf("dir" to "libs/android", "include" to listOf("*.aar"))))
}
