@file:OptIn(ExperimentalKotlinGradlePluginApi::class)

import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.ReturnValueCheckerMode
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.export.SwiftExportVisibility
import org.jetbrains.kotlin.gradle.swiftexport.ExperimentalSwiftExportDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlinx.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.buildConfig)
    id("com.github.kvn.version")
}

/** True on a macOS host — the only place an Xcode toolchain can exist. */
val isMacOsHost: Boolean =
    providers
        .systemProperty("os.name")
        .map { it.startsWith("Mac") }
        .getOrElse(false)

/**
 * The active Xcode's Developer directory, from `xcode-select -p`, or absent
 * when there is no Xcode to ask.
 *
 * Read through a provider so the configuration cache tracks it rather than
 * baking one machine's answer into a cached configuration.
 *
 * The host check is not an optimisation. `xcode-select` exists only on macOS,
 * and `providers.exec` throws when a process cannot be started at all — so
 * evaluating this on Linux or Windows fails configuration of the whole project
 * ("A problem occurred starting process 'command 'xcode-select''") rather than
 * merely leaving the Apple targets unbuildable, which is what a non-Mac host
 * should get. `isIgnoreExitValue` covers the other case: a Mac whose
 * `xcode-select` answers but has no active developer directory.
 */
val developerDir: Provider<String> =
    if (!isMacOsHost) {
        provider { null }
    } else {
        providers
            .exec {
                commandLine("xcode-select", "-p")
                isIgnoreExitValue = true
            }.standardOutput
            .asText
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

kotlin {
    jvmToolchain(17)

    // Every function of this module must have its result used; see the
    // same line in shared/build.gradle.kts.
    returnValueCheckerMode = ReturnValueCheckerMode.Full
    returnValueCheckerModeForTests = ReturnValueCheckerMode.Check

    android {
        namespace = "com.github.ayastrebov.kvn"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26

        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }

        androidResources { enable = true }

        withHostTest {}
    }

    // `export { swift { } }` replaces the `swiftExport { }` block, which is
    // deprecated in Kotlin 2.5.0, an error in 2.5.20 and gone in 2.6.0.
    //
    // Two differences beyond the rename of `flattenPackage` to `rootPackage`.
    // The Xcode integration is now explicit: the old block switched it on by
    // existing, the new one needs `xcodeIntegration`, because an exported
    // module need not be the one Xcode consumes. And configuring both blocks
    // is a build error rather than a silent winner, so this is a replacement
    // and not an addition.
    //
    // `rootPackage` is what lets Swift write `MainViewController(...)` instead
    // of `com.github.kvn.MainViewController(...)`; the module keeps its
    // derived name, `SharedUI`, which is what `iosApp.swift` imports.
    //
    // The task Xcode's build phase invokes is still
    // `:sharedUI:embedSwiftExportForXcode` — the name is composed from the
    // extension's own constant and did not move with the DSL.
    @OptIn(ExperimentalSwiftExportDsl::class)
    export {
        swift {
            rootPackage.set("com.github.kvn")
            xcodeIntegration {
                // Swift calls nothing in Compose, but an `api` dependency is
                // exported whole, and the Swift generated for Compose does not
                // compile: KT-89700 (an overridden operator, reached through
                // lifecycle-viewmodel) and KT-85660 (a member named `Type`, in
                // ui-graphics). HIDDEN leaves empty stubs for the types our own
                // public API mentions; such a declaration traps if Swift calls it.
                listOf(
                    libs.compose.runtime,
                    libs.compose.ui,
                    libs.compose.foundation,
                    libs.compose.resources,
                    libs.compose.ui.tooling.preview,
                    libs.compose.material3,
                ).forEach { configure(it, SwiftExportVisibility.HIDDEN) }
                // Transitive, but the theme's Color, TextStyle and Dp reach them.
                listOf("ui-graphics", "ui-text", "ui-unit").forEach {
                    configure("org.jetbrains.compose.ui:$it", SwiftExportVisibility.HIDDEN)
                }
            }
        }
    }

    iosArm64()
    iosSimulatorArm64()
    jvm("desktop")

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
            implementation(libs.androidx.lifecycle.viewmodel)
            implementation(libs.androidx.lifecycle.runtime)
            implementation(libs.compose.nav3)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.multiplatformSettings)
            implementation(libs.kotlinx.datetime)
            implementation(libs.materialKolor)
            implementation(libs.compose.unstyled)
            implementation(libs.material3.adaptive)
            implementation(libs.haze)
            implementation(libs.haze.blur)
            // Constructed in the iOS entry point; the store itself lives in shared.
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
            implementation(libs.androidx.activityCompose)
            implementation(libs.mlkit.code.scanner)
        }

        getByName("desktopMain") {
            dependencies {
                implementation(libs.kotlinx.coroutines.swing)
            }
        }

        getByName("desktopTest") {
            dependencies {
                // The Compose UI tests render for real on this target. The
                // Skiko native runtime that renders them ships in the
                // platform-specific desktop artifact, which sharedUI does not
                // otherwise need — test scope only.
                implementation(compose.desktop.currentOs)
            }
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
                    // Named, or the linker warns that it could not infer
                    // one and falls back to the bare `SharedUI`.
                    binaryOption("bundleId", "com.github.kvn.SharedUI")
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
            developerDir.orNull?.let { dir ->
                binaries.all {
                    linkerOpts("-L$dir/Toolchains/XcodeDefault.xctoolchain/usr/lib/swift/$swiftPlatform")
                }
            }
        }
}

dependencies {
    "androidRuntimeClasspath"(libs.compose.ui.tooling)
}

// Compose UI tests need a real renderer — skiko on the iOS/desktop targets, or
// Robolectric on Android. They can't run on the bare Android host JVM: Compose
// Multiplatform 1.11's RobolectricIdlingStrategy dereferences the (null)
// android.os.Build.FINGERPRINT and NPEs. Only the Android host-test task is
// filtered; `desktopTest` runs them for real under Skiko, and so does the
// Kotlin/Native iosSimulatorArm64Test task.
tasks
    .withType<Test>()
    .matching { it.name.contains("Android", ignoreCase = true) }
    .configureEach {
        filter {
            excludeTestsMatching("com.github.kvn.ComposeTest")
            excludeTestsMatching("com.github.kvn.component.FormSectionTest")
            excludeTestsMatching("com.github.kvn.component.FormFieldTest")
            excludeTestsMatching("com.github.kvn.screen.ReportScreenTest")
        }
    }

buildConfig {
    // The in-app version label, one value for every platform: what Settings
    // shows and a bug report quotes (`0.4.0 (385)`, `0.4.0-dev+933d06d (385)`).
    // From the `com.github.kvn.version` plugin, like the store and package
    // versions, so they can never disagree.
    packageName("com.github.kvn.platform")
    className("KvnBuild")
    useKotlinOutput { internalVisibility = true }
    buildConfigField("LABEL", kvnVersion.map { it.label })
    // The shoes release this build carries, for the header of a problem
    // report. The catalog pins it for every platform's engine artifact.
    buildConfigField("SHOES_VERSION", libs.versions.shoes.get())
}

// The second trigger for the iOS version file, after the shared schemes'
// pre-action: an Xcode build that bypasses the schemes still refreshes it,
// one build late, since Xcode has read its settings by the time this runs.
// The Xcode build phase calls embedSwiftExportForXcode (Swift Export); the
// framework task is covered too, in case the project goes back to it.
tasks
    .matching { it.name == "embedSwiftExportForXcode" || it.name == "embedAndSignAppleFrameworkForXcode" }
    .configureEach { dependsOn(":syncIosVersion") }

compose.resources {
    // desktopApp reads the tray and notification strings from the same four
    // locales; without this the generated Res class is internal to sharedUI.
    publicResClass = true
}
