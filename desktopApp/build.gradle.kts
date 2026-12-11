@file:OptIn(ExperimentalKotlinGradlePluginApi::class)

import com.google.protobuf.gradle.id
import org.gradle.language.jvm.tasks.ProcessResources
import org.jetbrains.compose.desktop.application.dsl.AotMode
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.reload.gradle.AbstractComposeHotRun
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.ReturnValueCheckerMode

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.composeHotReload)
    alias(libs.plugins.protobuf)
    // `BundledDaemon.VERSION` below: the shoesd release this build bundles,
    // which the app compares with the running daemon's to offer an update.
    alias(libs.plugins.buildConfig)
    // Repairs the bundled daemon's execute bit in every packaging task's
    // finished output, and makes packaging wait for `downloadShoesDaemon`.
    // See DesktopPackagingPlugin in build-logic for why neither is expressible
    // as a `doLast` here. `packageName` below must stay equal to the plugin's
    // `desktopPackaging.appName` (default "KVN").
    id("com.github.kvn.desktop-packaging")
    id("com.github.kvn.version")
}

kotlin {
    jvmToolchain(17)

    // Every function of this module must have its result used; see the
    // same line in shared/build.gradle.kts.
    returnValueCheckerMode = ReturnValueCheckerMode.Full
    returnValueCheckerModeForTests = ReturnValueCheckerMode.Check
}

// The desktop app runs on, and ships, JetBrains Runtime rather than a stock
// JDK. Only JBR reads the X11 `Xft.dpi` / XSETTINGS scale factor: every stock
// build measured — Corretto 17 and 24, Temurin 17, GraalVM 25, distro OpenJDK
// 25 — reports scale 1.0 on a fractionally-scaled Linux desktop, so Compose
// gets density 1.0 and the whole UI renders at roughly half size. JBR reports
// 2.0 there and the window comes out the size the desktop asked for. The
// reading of `Xft.dpi` is a JetBrains patch that has never been upstreamed,
// which is why this is a vendor choice and not a version one; `sun.java2d.uiScale`
// is no substitute, because X11 stores the scale as an int and silently
// truncates any fractional value to 1.
//
// This is the runtime end users get: jpackage jlinks it into the installer, so
// whatever builds the .deb/.dmg is what ships and the user's own JDK is never
// consulted.
//
// 21 rather than 25 because `sun.misc.Unsafe`'s memory-access methods are
// terminally deprecated from JDK 24 and slated for removal, and the
// `ksafe` → `datastore` chain below depends on them (see `modules` in
// nativeDistributions). 17 is not an option either: that JBR line's last
// release was 2025-02. This is deliberately independent of the Java 17 the
// project compiles against — only the runtime moves, the bytecode target does
// not.
val desktopRuntimeJdk =
    libs.versions.desktopRuntimeJdk
        .get()
        .toInt()

val desktopRuntime =
    javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(desktopRuntimeJdk)
        vendor = JvmVendorSpec.JETBRAINS
    }

// `compose.desktop`'s `javaHome` covers `run`, `jlink` and `jpackage`, but the
// hot-reload plugin's run tasks are ordinary JavaExec tasks that would
// otherwise fall back to the project toolchain (Java 17) and reproduce the
// half-size window this pins JBR to avoid. Targeting the task type rather than
// every JavaExec matters: Compose's own `run` sets `executable`, and Gradle
// rejects a task that has both `executable` and `javaLauncher`.
tasks.withType<AbstractComposeHotRun>().configureEach {
    javaLauncher.set(desktopRuntime)
}

dependencies {
    implementation(projects.shared)
    implementation(projects.sharedUI)
    implementation(compose.desktop.currentOs)
    implementation(libs.kermit)
    implementation(libs.ksafe)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.io.core)
    // grpc-netty pulls netty-handler and netty-codec-http2 transitively, and
    // pins them to whatever it was built against -- older than the version we
    // declare for the native transports. The BOM aligns every netty module on
    // one version, so a netty bump actually reaches the modules carrying the
    // published advisories rather than only the two we name directly.
    implementation(platform(libs.netty.bom))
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

    // The status indicator's Linux half: a StatusNotifierItem and
    // org.freedesktop.Notifications over the session bus. Declared on every
    // platform, like the transports above, so one build is what gets tested;
    // on macOS and Windows there is no session bus to reach and the code is
    // inert. The transport is the JDK's own AF_UNIX channel — no native
    // library, the same mechanism DaemonChannel's NIO branch uses. slf4j-nop
    // gives dbus-java's slf4j-api a provider, or it prints a warning at every
    // start; its logging is not wanted beside Kermit.
    implementation(libs.dbus.java.core)
    implementation(libs.dbus.java.transport.native.unixsocket)
    runtimeOnly(libs.slf4j.nop)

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

// The release the packaging checks hold every artifact to (the
// desktop-packaging plugin runs the bundled `shoesd --version`), so VERSION
// and the binary beside the app agree by construction -- except in a build
// with `-Pkvn.shoes.localDaemon`, or one built from a shoes checkout
// (`kvn.shoes.source`), which bundles something else on purpose.
// LOCAL_BUILD says so, and anything that would act on VERSION (the update
// offer) stands down rather than offer one version and install another.
buildConfig {
    packageName("com.github.kvn.desktopApp.daemon")
    className("BundledDaemon")
    useKotlinOutput { internalVisibility = true }
    buildConfigField("VERSION", libs.versions.shoes.get())
    buildConfigField("LOCAL_BUILD", desktopPackaging.localDaemon)
}

compose.desktop {
    application {
        mainClass = "com.github.kvn.desktopApp.MainKt"
        javaHome =
            desktopRuntime
                .get()
                .metadata
                .installationPath.asFile.absolutePath

        // What users get. Compose starts the packaged app once while it builds
        // this image and ships the classes loaded by then as a startup archive:
        // docs/architecture/desktop.md, "The startup archive". The default
        // build type cannot have one, and starts no app to be built.
        //
        // ProGuard is on by default here, and fails without a configuration
        // for the libraries KVN uses. Nothing has needed it.
        buildTypes.release {
            proguard { isEnabled = false }
            aot { mode = AotMode.AppCdsPrebuild }
        }
        // The archive names the jars where they were built. On any other
        // machine the JVM warns once per jar, at every start, that the path is
        // not there, and uses the archive all the same.
        jvmArgs("-Xlog:cds=error")

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "KVN"
            // The publisher Windows shows in Settings → Apps, and the
            // registry key the MSI writes under (`Software\KVN\KVN`). Left
            // unset it was "Unknown".
            vendor = "KVN"
            // KVN's version and build number, the same on every platform but
            // macOS's version, below (the `com.github.kvn.version` plugin,
            // docs/build.md "Versions").
            packageVersion = kvnVersion.get().version

            // KSafe (credential storage; see storage/DesktopKSafe.kt) falls back to
            // unencrypted JSON-file storage without sun.misc.Unsafe
            // (jdk.unsupported) — and Jetpack DataStore, KSafe's storage
            // backend, hard-requires that module and crashes without it, so
            // data would not persist at all. A packaged app's jlink runtime
            // is trimmed to the modules it can see used, and it cannot see
            // reflection-based JNI usage inside KSafe/DataStore, so this must
            // be listed explicitly — do not remove it as "unused".
            //
            // dbus-java authenticates to the session bus with the caller's
            // uid, read through com.sun.security.auth.module.UnixSystem in
            // jdk.security.auth — reflectively, so jlink's own scan does not
            // see it either. Without the module a packaged KVN fails the bus
            // handshake with NoClassDefFoundError and has neither tray icon
            // nor notifications on Linux. `suggestRuntimeModules` names it.
            modules("jdk.unsupported", "jdk.security.auth")

            linux {
                iconFile.set(project.file("appIcons/LinuxIcon.png"))
                // The .rpm's release and the .deb's revision: the build number,
                // so every later build upgrades the one before it. Without it
                // both were `1`, two builds of one version were the same
                // package to dnf and apt, and only a reinstall got one in.
                appRelease = kvnVersion.get().build.toString()
                // jpackage passes this to --linux-rpm-license-type and refuses
                // to build an RPM without it. MIT is the project's licence.
                rpmLicenseType = "MIT"
                debMaintainer = "ayastrebov@gmail.com"
            }
            windows {
                iconFile.set(project.file("appIcons/WindowsIcon.ico"))
                // MAJOR.MINOR.BUILD: Windows compares only these and upgrades
                // only to a higher one, so the third is the build number.
                msiPackageVersion = kvnVersion.get().msiVersion
                // A Start-menu entry and a desktop shortcut. jpackage makes
                // neither by default, and without them an installed KVN could
                // only be started by finding KVN.exe under Program Files.
                menu = true
                menuGroup = "KVN"
                shortcut = true
                // Pinned, because jpackage derives its default from the vendor
                // and the name, and an MSI only upgrades one with the same
                // code: setting `vendor` above would otherwise have orphaned
                // every installed MSI. This is the code those carried
                // (`Unknown` + `KVN`), read off KVN-0.4.404.msi.
                upgradeUuid = "886D86DB-5D12-31EB-9263-659D35AB0CFE"
            }
            macOS {
                iconFile.set(project.file("appIcons/MacosIcon.icns"))
                bundleID = "com.github.kvn.desktopApp"
                // CFBundleShortVersionString and jpackage's --app-version are
                // one value, and jpackage refuses one starting with 0 on
                // macOS: an alpha 0.4.0 goes out as 1.4.0. The dmg inherits it.
                packageVersion = kvnVersion.get().macVersion
                // CFBundleVersion: the build number, as on iOS.
                packageBuildVersion = kvnVersion.get().build.toString()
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
// Spec, matched against the absolute path, is what actually works — with
// `invariantSeparatorsPath`, not `path`: on Windows `path` has backslashes,
// the pattern never matched, and the gate failed there on exactly those
// ~100 findings.
//
// The ktlint filter is defensive only: the ktlint plugin's source-set
// discovery does not pick up the protobuf plugin's generated source root
// today (measured — its main source set sees only src/main/kotlin), so the
// filter matches nothing. It stays because a ktlint-plugin upgrade that
// starts seeing registered source roots would redden the gate on generated
// code, and this is the one line that would already be catching it.
ktlint {
    filter {
        exclude { it.file.invariantSeparatorsPath.contains("/build/generated/sources/proto/") }
    }
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    exclude { it.file.invariantSeparatorsPath.contains("/build/generated/sources/proto/") }
}

// The macOS uninstaller rides in the app's resources beside `shoesd`, so the
// app can run it from the installed bundle. It has to enter here, before
// jpackage signs the image: adding a file to a finished KVN.app would break
// its ad-hoc signature. Not into `daemon/`, which `downloadShoesDaemon` wipes
// on every download. `prepareAppResources` flattens `common/`, `<os>/` and
// `<os>-<arch>/` into the resources root, so the script lands next to `shoesd`.
if (org.gradle.internal.os.OperatingSystem
        .current()
        .isMacOsX
) {
    tasks.matching { it.name == "prepareAppResources" }.configureEach {
        (this as org.gradle.api.tasks.AbstractCopyTask).from(layout.projectDirectory.dir("packaging/macos")) {
            include("uninstall.sh")
        }
    }
}

// The macOS dmg carries the Gatekeeper readme and the uninstaller beside
// KVN.app. They are added to the dmg after jpackage (AddFilesToDmg), never to
// the signed app.
desktopPackaging {
    dmgExtraFiles.from(
        layout.projectDirectory.file("packaging/macos/Read me first.txt"),
        layout.projectDirectory.file("packaging/macos/uninstall.sh"),
    )
}
