import com.google.protobuf.gradle.id
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.TaskAction
import org.gradle.language.jvm.tasks.ProcessResources
import org.gradle.process.ExecOperations
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import java.io.ByteArrayOutputStream
import javax.inject.Inject

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.composeHotReload)
    alias(libs.plugins.protobuf)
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
    implementation(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-aarch_64") })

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

// jpackage's own file copy preserves POSIX permissions — decompiling the JDK
// 17 jpackage module shows `jdk.jpackage.internal.IOUtils.copyFile` uses
// `Files.copy` with `COPY_ATTRIBUTES` — so it is not the culprit. The
// executable bit is lost one step earlier, inside the Compose Gradle
// plugin's own `AbstractJPackageTask.prepareWorkingDir()`: it stages
// `appResourcesRootDir` into a private `--input` tree with a plain
// `kotlin.io.FilesKt.copyTo`, which carries no file attribute, and that
// staging happens inside the same opaque task action that then invokes
// jpackage — there is no Gradle-level `doFirst`/`doLast` seam between the two
// to correct it mid-flight. A root daemon shipped at `644` cannot be exec'd
// by `pkexec`, or by anyone (`shoesd install` never even starts), so this is
// fixed on each task's own *finished* output instead — the last point still
// reachable from this build script.
//
// Real Gradle task types below, not `doLast {}` closures glued onto Compose's
// tasks: a `doLast` lambda written directly in this script captures the
// script's own instance the moment it references anything not already a
// property of the task it is attached to — `providers`, `project`, even a
// same-file top-level `fun`/`val` — because those names only resolve through
// the script's implicit receiver. The configuration cache then refuses to
// serialize the task, since that receiver behaves like a `Project` (measured
// by reading its own problems report through two failed attempts, not
// guessed). A proper task subclass has no such receiver: its only captured
// state is its own declared inputs/outputs and `@Inject`ed services, which is
// exactly what the configuration cache knows how to serialize.
//
// `createDistributable`/`createReleaseDistributable` produce a directory that
// survives after the task runs, so a plain chmod on it is enough. They are
// fixed here for their own sake (`runDistributable` and anyone shipping the
// raw app-image), but — verified with `--dry-run` — neither `packageRpm` nor
// `packageDeb` depends on or consumes this output; each invokes jpackage
// itself from `createRuntimeImage` + `prepareAppResources` directly, doing
// its own private copy of the same broken shape. Fixing the distributable
// tasks alone does not fix the installers.
//
// `appDir` is `@Internal`, not `@InputDirectory`. These tasks are finalizers,
// and a finalizer runs even when the task it finalizes *failed* — so on a
// `createDistributable` that died before writing its output directory, an
// `@InputDirectory` here fails validation first and replaces the real jpackage
// error with "specifies directory ... which doesn't exist". `@Optional` does
// not help: measured on Gradle 9.6.1, it only permits an *absent* property
// value, and a value set from `layout.buildDirectory.dir(...)` is always
// present — the directory behind it simply may not exist yet. `@Internal`
// plus an explicit existence check in the action is what actually keeps the
// underlying failure visible. Nothing is lost: a task that rewrites its own
// input in place and declares no outputs is never up to date anyway.
abstract class FixDaemonExecuteBitInAppImage : DefaultTask() {
    @get:org.gradle.api.tasks.Internal
    abstract val appDir: DirectoryProperty

    /** See `daemonRequiredInPackages` below for why an absent daemon can be fatal. */
    @get:org.gradle.api.tasks.Input
    abstract val requireDaemon: Property<Boolean>

    @TaskAction
    fun run() {
        val dir = appDir.orNull?.asFile ?: return
        if (!dir.isDirectory) return // the finalized task failed; let its own error stand
        val shoesd = dir.resolve("lib/app/resources/shoesd")
        if (!shoesd.isFile) {
            // Refusing to produce a daemon-less artifact, loudly, rather than
            // letting one ship. Without a bundled `shoesd` the installed app
            // finds no daemon, offers no install, and quietly runs
            // `SimulatedEngine` — a fake VPN that reports Connected and
            // tunnels nothing, with no way for a user to tell. Ordinarily
            // unreachable now that `prepareAppResources` depends on
            // `downloadShoesDaemon`; it still fires on a Linux host whose
            // architecture has no `shoesd` release asset, where
            // `ShoesBinaryPlugin` registers no download task at all and there
            // is therefore nothing to depend on. Duplicated verbatim in
            // FixDaemonExecuteBitInLinuxPackage rather than shared through a
            // top-level `fun`: a script-level function is only reachable
            // through the script's implicit receiver, which is what the
            // configuration cache refuses to serialize (see the note above).
            check(!requireDaemon.get()) {
                "${dir.name} carries no shoesd. A KVN built without the daemon silently falls back to " +
                    "the simulated engine, which reports a connection and tunnels nothing. Run " +
                    ":downloadShoesDaemon — if no such task exists, this host's architecture has no " +
                    "shoesd release asset (see daemonAssetName in build-logic)."
            }
            return
        }
        check(shoesd.setExecutable(true, false)) { "could not make ${shoesd.absolutePath} executable" }
    }
}

// packageRpm and packageDeb seal a finished archive in the same task action
// that builds it, so by the time anything downstream runs, the wrong mode is
// already inside the package — there is no leftover, inspectable app-image
// directory for either (jpackage manages its own scratch directory and
// deletes it). The only remaining fix is to round-trip the *finished*
// artifact, which needs a real external-process call — `ExecOperations`,
// constructor-injected by Gradle rather than reached via `project.exec` or
// `providers.exec`, for the same configuration-cache reason as above.
abstract class FixDaemonExecuteBitInLinuxPackage
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        /** `@Internal` for the same reason as [FixDaemonExecuteBitInAppImage.appDir]. */
        @get:org.gradle.api.tasks.Internal
        abstract val packageDir: DirectoryProperty

        @get:org.gradle.api.tasks.Input
        abstract val format: Property<String>

        /** See `daemonRequiredInPackages` below. */
        @get:org.gradle.api.tasks.Input
        abstract val requireDaemon: Property<Boolean>

        private fun output(vararg command: String): String {
            val out = ByteArrayOutputStream()
            execOperations.exec {
                commandLine(*command)
                standardOutput = out
            }
            return out.toString()
        }

        @TaskAction
        fun run() {
            // A finalizer runs even when the task it finalizes failed, and a
            // jpackage failure can leave no output directory at all. Returning
            // here keeps jpackage's own error the one the user reads.
            if (packageDir.orNull?.asFile?.isDirectory != true) return
            when (format.get()) {
                "deb" -> fixDeb()
                "rpm" -> fixRpm()
                else -> error("unknown format ${format.get()}")
            }
        }

        /** The same refusal as [FixDaemonExecuteBitInAppImage]; see its KDoc for why it is duplicated. */
        private fun requireNoDaemonExpected(artifact: String) {
            check(!requireDaemon.get()) {
                "$artifact carries no shoesd. A KVN built without the daemon silently falls back to " +
                    "the simulated engine, which reports a connection and tunnels nothing. Run " +
                    ":downloadShoesDaemon — if no such task exists, this host's architecture has no " +
                    "shoesd release asset (see daemonAssetName in build-logic)."
            }
        }

        // A straightforward, safe round trip through the same tool that
        // built the .deb — raw-extract (`-R`), fix the one file, rebuild
        // (`--build --root-owner-group`). No host tool beyond `dpkg-deb`,
        // already required to produce a .deb at all.
        private fun fixDeb() {
            val debFile =
                packageDir
                    .get()
                    .asFile
                    .listFiles { f -> f.extension == "deb" }
                    ?.singleOrNull() ?: return
            if ("/shoesd" !in output("dpkg-deb", "-c", debFile.absolutePath)) {
                requireNoDaemonExpected(debFile.name)
                return
            }

            val stagingDir = temporaryDir.resolve("shoesd-exec-fix-deb")
            stagingDir.deleteRecursively()
            execOperations.exec { commandLine("dpkg-deb", "-R", debFile.absolutePath, stagingDir.absolutePath) }
            val shoesd = stagingDir.resolve("opt/kvn/lib/app/resources/shoesd")
            if (shoesd.isFile) {
                check(shoesd.setExecutable(true, false)) { "could not make ${shoesd.absolutePath} executable" }
            }
            check(debFile.delete()) { "could not remove ${debFile.absolutePath} to rebuild it" }
            execOperations.exec {
                commandLine("dpkg-deb", "--build", "--root-owner-group", stagingDir.absolutePath, debFile.absolutePath)
            }
        }

        // Unlike a .deb, an .rpm bakes each file's mode into its own header,
        // not just the cpio payload underneath it — checked with
        // `rpm2cpio`/`cpio -tv` against a build made before this fix: the
        // payload entry already carried the wrong mode too, both sourced
        // from the same broken Compose copy, so patching just the payload
        // would not be enough, and hand-editing RPM's binary header is not a
        // safe "small fix". `rpmrebuild` is the standard tool for exactly
        // this: `-p` operates on a package file rather than an installed
        // one, `--change-files` (via `-m`) runs a command against a private
        // copy of the payload, and `--pug-from-fs` bakes the result's
        // permissions back into the rebuilt package (there is no rpmdb entry
        // for an uninstalled package to prefer instead). `_topdir` is
        // redirected under this task's own temp directory so the rebuild
        // does not scatter files under the build user's home directory.
        // Needs `rpmrebuild` on the build host, beyond the already-required
        // `rpmbuild` — `dnf install rpmrebuild` on Fedora.
        private fun fixRpm() {
            val rpmFile =
                packageDir
                    .get()
                    .asFile
                    .listFiles { f -> f.extension == "rpm" }
                    ?.singleOrNull() ?: return
            if ("/shoesd" !in output("rpm", "-qlp", rpmFile.absolutePath)) {
                requireNoDaemonExpected(rpmFile.name)
                return
            }

            val topDir = temporaryDir.resolve("shoesd-exec-fix-rpm")
            topDir.deleteRecursively()
            val rebuildLog =
                output(
                    "rpmrebuild",
                    "-p",
                    "-n",
                    "--pug-from-fs",
                    "-D",
                    "_topdir ${topDir.absolutePath}",
                    "-m",
                    """chmod +x "${'$'}RPM_BUILD_ROOT/opt/kvn/lib/app/resources/shoesd"""",
                    rpmFile.absolutePath,
                )
            val rebuiltPath =
                rebuildLog
                    .lineSequence()
                    .firstOrNull { it.startsWith("result: ") }
                    ?.removePrefix("result: ")
                    ?.trim()
                    ?: error("rpmrebuild did not report a result path:\n$rebuildLog")
            check(rpmFile.delete()) { "could not remove ${rpmFile.absolutePath} to replace it" }
            File(rebuiltPath).copyTo(rpmFile)
        }
    }

// Registered unconditionally, up front, with their input directories pointed
// at Compose's own well-known output layout (`main`/`main-release` under
// `compose/binaries`, matched against every build in this file so far)
// rather than read off the live jpackage task object. Two things were tried
// and measured to fail first: reading `destinationDir`/`packageName` off the
// jpackage task from *inside* its own `tasks.named(...)` configuration
// block, and doing the same from `tasks.withType<AbstractJPackageTask>()
// .configureEach {}` — both `TaskContainer.register` and even
// `NamedDomainObjectProvider.configure` on a *different*, already-registered
// task throw "cannot be executed in the current context" from inside
// another task's own realization, which locks the whole container, not just
// the task being realized. Hardcoding the path here sidesteps that
// entirely — `packageName` is "KVN", set as a literal a few lines above in
// this same file, so there is exactly one other place to update if it ever
// changes.
//
// Whether a packaged artifact from *this* host must contain the daemon. Linux
// only, deliberately: macOS's app image is `KVN.app/Contents/app/resources`,
// not the `lib/app/resources` these tasks read, so asserting there would fail
// a correct build. The Linux `.deb`/`.rpm`/app-image layout is the one this
// whole block was written against and measured on.
val daemonRequiredInPackages = System.getProperty("os.name").orEmpty().startsWith("Linux")

val fixCreateDistributableExecuteBit =
    tasks.register<FixDaemonExecuteBitInAppImage>("fixCreateDistributableExecuteBit") {
        appDir.set(layout.buildDirectory.dir("compose/binaries/main/app/KVN"))
        requireDaemon.set(daemonRequiredInPackages)
    }
val fixCreateReleaseDistributableExecuteBit =
    tasks.register<FixDaemonExecuteBitInAppImage>("fixCreateReleaseDistributableExecuteBit") {
        appDir.set(layout.buildDirectory.dir("compose/binaries/main-release/app/KVN"))
        requireDaemon.set(daemonRequiredInPackages)
    }
val fixPackageDebExecuteBit =
    tasks.register<FixDaemonExecuteBitInLinuxPackage>("fixPackageDebExecuteBit") {
        format.set("deb")
        packageDir.set(layout.buildDirectory.dir("compose/binaries/main/deb"))
        requireDaemon.set(daemonRequiredInPackages)
    }
val fixPackageRpmExecuteBit =
    tasks.register<FixDaemonExecuteBitInLinuxPackage>("fixPackageRpmExecuteBit") {
        format.set("rpm")
        packageDir.set(layout.buildDirectory.dir("compose/binaries/main/rpm"))
        requireDaemon.set(daemonRequiredInPackages)
    }

// `packageReleaseDeb`/`packageReleaseRpm` are real tasks (`:desktopApp:tasks
// --all`), writing to `main-release/{deb,rpm}`, and they stage the daemon
// through the same broken copy as their debug counterparts. Leaving them
// unwired is what would put a `shoesd` at mode 644 inside the *release*
// installer — the exact artifact a user gets, and the exact failure the block
// above exists to prevent.
val fixPackageReleaseDebExecuteBit =
    tasks.register<FixDaemonExecuteBitInLinuxPackage>("fixPackageReleaseDebExecuteBit") {
        format.set("deb")
        packageDir.set(layout.buildDirectory.dir("compose/binaries/main-release/deb"))
        requireDaemon.set(daemonRequiredInPackages)
    }
val fixPackageReleaseRpmExecuteBit =
    tasks.register<FixDaemonExecuteBitInLinuxPackage>("fixPackageReleaseRpmExecuteBit") {
        format.set("rpm")
        packageDir.set(layout.buildDirectory.dir("compose/binaries/main-release/rpm"))
        requireDaemon.set(daemonRequiredInPackages)
    }

// Nothing else made packaging wait for the daemon download, so a clean
// checkout could run `packageRpm` to completion with an empty
// `desktopApp/daemon/`: `prepareAppResources` reports NO-SOURCE, the fix tasks
// find no `shoesd` in the finished package, and the installer ships without a
// daemon. `androidApp` has had the equivalent edge since the AAR moved to a
// download (`preBuild.dependsOn(downloadShoesAndroid)`); this is desktop's.
//
// `prepareAppResources` is the single choke point — one task, shared by the
// debug and release app-image and by every `package*` task (verified in
// `:desktopApp:tasks --all`: there is no `prepareReleaseAppResources`) — so
// one edge covers all six artifacts. `tasks.matching {}` rather than
// `tasks.named(...)` because Compose registers it lazily, the same reason the
// `configureEach` below exists. `downloadShoesDaemon` is only registered where
// a `shoesd` asset exists for the host (never on Windows), hence the guard;
// `tasks.names` does not realize anything.
val shoesDaemonDownload =
    "downloadShoesDaemon"
        .takeIf { it in rootProject.tasks.names }
        ?.let { rootProject.tasks.named(it) }
if (shoesDaemonDownload != null) {
    tasks.matching { it.name == "prepareAppResources" }.configureEach {
        dependsOn(shoesDaemonDownload)
    }
}

// `finalizedBy` only, never `.configure {}` on the fix-up `TaskProvider`s
// above — declaring that edge is a mutation of *this* task (the one being
// realized), not of the other one, which is what the container allows from
// inside `configureEach`. `configureEach` tolerates these four tasks not
// existing yet at script-evaluation time, unlike `tasks.named(...)`, because
// Compose registers its packaging tasks lazily, once `nativeDistributions {}`
// above has been fully read.
tasks.withType<AbstractJPackageTask>().configureEach {
    when (name) {
        "createDistributable" -> finalizedBy(fixCreateDistributableExecuteBit)
        "createReleaseDistributable" -> finalizedBy(fixCreateReleaseDistributableExecuteBit)
        "packageDeb" -> finalizedBy(fixPackageDebExecuteBit)
        "packageRpm" -> finalizedBy(fixPackageRpmExecuteBit)
        "packageReleaseDeb" -> finalizedBy(fixPackageReleaseDebExecuteBit)
        "packageReleaseRpm" -> finalizedBy(fixPackageReleaseRpmExecuteBit)
        else -> Unit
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
