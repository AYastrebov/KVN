import org.gradle.language.jvm.tasks.ProcessResources
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.composeHotReload)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUI"))
    implementation(compose.desktop.currentOs)
    implementation(libs.kermit)
    implementation(libs.ksafe)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.io.core)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// The window-icon resource Main.kt loads (`/app-icon.png`) is the same image
// as appIcons/LinuxIcon.png, the packaging asset the Linux installer icon is
// set from below. Rather than tracking two identical PNGs that would drift on
// the next icon change, the runtime resource is generated from the packaging
// asset at build time.
tasks.named<ProcessResources>("processResources") {
    from(project.file("appIcons/LinuxIcon.png")) {
        rename { "app-icon.png" }
    }
}

compose.desktop {
    application {
        mainClass = "com.github.kvn.desktopApp.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "KVN"
            packageVersion = "1.0.0"

            // KSafe (credential storage; see Main.kt's KSafe()) falls back to
            // unencrypted JSON-file storage without sun.misc.Unsafe
            // (jdk.unsupported) — and Jetpack DataStore, KSafe's storage
            // backend, hard-requires that module and crashes without it, so
            // data would not persist at all. A packaged app's jlink runtime
            // is trimmed to the modules it can see used, and it cannot see
            // reflection-based JNI usage inside KSafe/DataStore, so this must
            // be listed explicitly — do not remove it as "unused".
            modules("jdk.unsupported")

            linux {
                iconFile.set(project.file("appIcons/LinuxIcon.png"))
            }
            windows {
                iconFile.set(project.file("appIcons/WindowsIcon.ico"))
            }
            macOS {
                iconFile.set(project.file("appIcons/MacosIcon.icns"))
                bundleID = "com.github.kvn.desktopApp"
            }
            // Nothing is bundled: there is no desktop engine yet. When one
            // lands, `appResourcesRootDir` is how the binary rides along.
        }
    }
}
