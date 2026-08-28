import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // kotlinx.serialization MUST be declared before compose.compiler
    // https://youtrack.jetbrains.com/issue/KT-85963
    alias(libs.plugins.kotlinx.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.buildConfig)
}

/**
 * The active Xcode's Developer directory, from `xcode-select -p`.
 *
 * Read through a provider so the configuration cache tracks it rather than
 * baking one machine's answer into a cached configuration.
 */
val developerDir: String by lazy {
    providers
        .exec { commandLine("xcode-select", "-p") }
        .standardOutput
        .asText
        .get()
        .trim()
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexplicit-backing-fields")
    }

    android {
        namespace = "com.github.ayastrebov.kvn"
        compileSdk = 37
        minSdk = 24

        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }

        androidResources { enable = true }

        withHostTest {}
    }

    swiftExport {
        flattenPackage = "com.github.kvn"
    }

    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(libs.compose.runtime)
            api(libs.compose.ui)
            implementation(libs.navigationevent.compose)
            api(libs.compose.foundation)
            api(libs.compose.resources)
            api(libs.compose.ui.tooling.preview)
            api(libs.compose.material3)
            implementation(libs.kermit)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.client.serialization)
            implementation(libs.ktor.serialization.json)
            implementation(libs.ktor.client.logging)
            implementation(libs.androidx.lifecycle.viewmodel)
            implementation(libs.androidx.lifecycle.runtime)
            implementation(libs.compose.nav3)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.multiplatformSettings)
            implementation(libs.kotlinx.datetime)
            implementation(libs.materialKolor)
            implementation(libs.compose.unstyled)
            implementation(libs.haze)
            implementation(libs.haze.materials)
            implementation(libs.ksafe)
            implementation(projects.shared)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.compose.ui.test)
            implementation(libs.kotlinx.coroutines.test)
        }

        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.mlkit.code.scanner)
        }

        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }

    targets
        .withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family.isAppleFamily }
        .configureEach {
            binaries {
                framework {
                    baseName = "SharedUI"
                    isStatic = true
                }
            }

            // cryptography-provider-cryptokit — reached through KSafe — publishes
            // a klib whose manifest hardcodes
            // `-L/Applications/Xcode.app/.../usr/lib/swift/<platform>/`. Its Swift
            // interop emits force-load references to the Swift compatibility
            // shims, so that directory has to be on the search path or the link
            // ends in `Undefined symbols: __swift_FORCE_LOAD_$_swiftCompatibility56`.
            //
            // The hardcoded path only resolves when /Applications/Xcode.app is a
            // real Xcode. A versioned install (Xcode-26.6.0.app) leaves it dangling
            // or absent, and the link fails on a machine that is otherwise set up
            // correctly. Adding the active toolchain's directory fixes it without
            // depending on where Xcode happens to live: ld searches every -L, so
            // the stale one degrades to a warning.
            val swiftPlatform =
                if (konanTarget.name.contains("simulator")) "iphonesimulator" else "iphoneos"
            binaries.all {
                linkerOpts("-L$developerDir/Toolchains/XcodeDefault.xctoolchain/usr/lib/swift/$swiftPlatform")
            }
        }
}

dependencies {
    "androidRuntimeClasspath"(libs.compose.ui.tooling)
}

// Compose UI tests need a real renderer — skiko on the iOS/desktop targets, or
// Robolectric on Android. They can't run on the bare Android host JVM: Compose
// Multiplatform 1.11's RobolectricIdlingStrategy dereferences the (null)
// android.os.Build.FINGERPRINT and NPEs. `Test` tasks are the JVM host-test
// tasks only (testAndroidHostTest); the Kotlin/Native iosSimulatorArm64Test
// task is unaffected, so these tests keep running for real on iOS.
tasks.withType<Test>().configureEach {
    filter {
        excludeTestsMatching("com.github.kvn.ComposeTest")
        excludeTestsMatching("com.github.kvn.component.FormSectionTest")
    }
}

buildConfig {
    // BuildConfig configuration here.
    // https://github.com/gmazzo/gradle-buildconfig-plugin#usage-in-kts
}
