import com.google.protobuf.gradle.id
import org.gradle.language.jvm.tasks.ProcessResources
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.composeHotReload)
    alias(libs.plugins.protobuf)
    // Repairs the bundled daemon's execute bit in every packaging task's
    // finished output, and makes packaging wait for `downloadShoesDaemon`.
    // See DesktopPackagingPlugin in build-logic for why neither is expressible
    // as a `doLast` here. `packageName` below must stay equal to the plugin's
    // `desktopPackaging.appName` (default "KVN").
    id("com.github.kvn.desktop-packaging")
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
    implementation(libs.grpc.netty)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.protobuf)
    implementation(libs.grpc.kotlin.stub)
    implementation(libs.protobuf.kotlin)
    // Both macOS classifiers, for the same reason as the two Linux ones below:
    // `DaemonChannel` picks its transport by asking Netty what loaded, and on
    // an Intel Mac `KQueue.isAvailable()` is false unless this artifact is
    // present — so an Intel host with a daemon socket would find no transport
    // at all. There is no Intel macOS `shoesd` asset today, which makes that
    // narrow rather than impossible; declaring it costs a few hundred KB.
    implementation(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-aarch_64") })
    implementation(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-x86_64") })

    // Both Linux classifiers, unconditionally. The Java classes arrive
    // transitively via netty-transport-classes-epoll and cost nothing on a
    // Mac; only the .so is per-arch, and it is loaded lazily by the branch
    // that uses it. Selecting these by host OS would mean shipping a build
    // that was never the one under test.
    implementation(variantOf(libs.netty.transport.native.epoll) { classifier("linux-x86_64") })
    implementation(variantOf(libs.netty.transport.native.epoll) { classifier("linux-aarch_64") })

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.grpc.testing)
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
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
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
                // jpackage passes this to --linux-rpm-license-type and refuses
                // to build an RPM without it. MIT is the project's licence.
                rpmLicenseType = "MIT"
                debMaintainer = "ayastrebov@gmail.com"
            }
            windows {
                iconFile.set(project.file("appIcons/WindowsIcon.ico"))
            }
            macOS {
                iconFile.set(project.file("appIcons/MacosIcon.icns"))
                bundleID = "com.github.kvn.desktopApp"
            }
            // The daemon rides inside the app so an installed KVN is
            // self-contained. It is never executed from here — `shoesd
            // install` copies it to a root-owned path first, because a root
            // daemon running from a user-writable bundle is a privilege
            // escalation.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("daemon"))
        }
    }
}

protobuf {
    protoc {
        artifact =
            libs.protobuf.protoc
                .get()
                .toString()
    }
    plugins {
        id("grpc") {
            artifact =
                libs.grpc.protoc.gen.java
                    .get()
                    .toString()
        }
        id("grpckt") { artifact = "${libs.grpc.protoc.gen.kotlin.get()}:jdk8@jar" }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.plugins {
                id("grpc")
                id("grpckt")
            }
            task.builtins { id("kotlin") }
        }
    }
}

// Generated protobuf sources are machine-written and will never satisfy
// ktlint or detekt. The detekt exclude below is load-bearing: without it the
// pre-commit gate fails with ~100 findings in code nobody wrote, because the
// root project's `exclude("**/build/**", "**/generated/**")` on the Detekt
// task type does not reach these files — Gradle's Ant-style exclude patterns
// match a file's path *relative to its source root*, and the generated proto
// directory is registered as a source root in its own right, so a file inside
// it never has a "build" segment left in its relative path. A path-based
// Spec, matched against the absolute path, is what actually works.
//
// The ktlint filter is defensive only: the ktlint plugin's source-set
// discovery does not pick up the protobuf plugin's generated source root
// today (measured — its main source set sees only src/main/kotlin), so the
// filter matches nothing. It stays because a ktlint-plugin upgrade that
// starts seeing registered source roots would redden the gate on generated
// code, and this is the one line that would already be catching it.
ktlint {
    filter {
        exclude { it.file.path.contains("/build/generated/sources/proto/") }
    }
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    exclude { it.file.path.contains("/build/generated/sources/proto/") }
}
