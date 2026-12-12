@file:OptIn(ExperimentalKotlinGradlePluginApi::class)

import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.ReturnValueCheckerMode
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.Properties

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.android.application)
    id("com.github.kvn.version")
}

// Read once, for the release signing material. Absent on a fresh clone and on
// CI, which every consumer below has to tolerate.
val localProps: Properties =
    Properties().apply {
        rootProject
            .file("local.properties")
            .takeIf { it.exists() }
            ?.inputStream()
            ?.use { load(it) }
    }

// The release keystore is deliberately not in the repository (`*.jks` is
// gitignored) and its password lives in local.properties, so a checkout alone
// cannot sign anything that claims to be KVN. A machine without it still
// builds: `release` simply comes out unsigned rather than failing configuration,
// which keeps `assembleDebug`, `test` and the gate working for everyone.
val releaseKeystore: File? =
    localProps
        .getProperty("kvn.release.storeFile")
        ?.takeIf { it.isNotBlank() }
        ?.let { rootProject.file(it) }
        ?.takeIf { it.exists() }

/** What signs `release`: the keystore file and the three secrets that open it. */
class ReleaseSigning(
    val storeFile: File,
    val storePassword: String?,
    val keyAlias: String?,
    val keyPassword: String?,
)

fun env(name: String): String? = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

// The same material from environment variables, for a machine without the
// keystore file: KVN_RELEASE_KEYSTORE_BASE64 and the three secrets, from any
// source -- a CI secret store, a shell export, or a 1Password
// Environment (docs/architecture/android.md). Nothing here
// knows or needs 1Password. The keystore is decoded under
// the root project's `.gradle/`, owner-only: gitignored, and kept by `clean`,
// so a configuration-cache hit that skips this block still finds it.
// local.properties wins when it has a keystore, so a machine that signs today
// is unaffected.
fun releaseKeystoreFromEnvironment(encoded: String): File {
    val bytes = Base64.getMimeDecoder().decode(encoded)
    val file = rootProject.file(".gradle/kvn-signing/release.jks")
    if (!file.isFile || !file.readBytes().contentEquals(bytes)) {
        file.parentFile.mkdirs()
        file.writeBytes(bytes)
        // POSIX only; on Windows the file inherits the profile's ACL.
        runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
    }
    return file
}

val releaseSigning: ReleaseSigning? =
    releaseKeystore?.let {
        ReleaseSigning(
            storeFile = it,
            storePassword = localProps.getProperty("kvn.release.storePassword"),
            keyAlias = localProps.getProperty("kvn.release.keyAlias"),
            keyPassword = localProps.getProperty("kvn.release.keyPassword"),
        )
    } ?: env("KVN_RELEASE_KEYSTORE_BASE64")?.let {
        ReleaseSigning(
            storeFile = releaseKeystoreFromEnvironment(it),
            storePassword = env("KVN_RELEASE_STORE_PASSWORD"),
            keyAlias = env("KVN_RELEASE_KEY_ALIAS"),
            keyPassword = env("KVN_RELEASE_KEY_PASSWORD"),
        )
    }

// Every function of this module must have its result used; see
// `returnValueCheckerMode` in shared/build.gradle.kts. Set on the tasks here:
// with AGP's built-in Kotlin the same property on the `kotlin { }` extension
// is accepted and has no effect (measured on AGP 9.5.3 with Kotlin 2.5.0 —
// only the standard library's functions were checked).
tasks.withType<KotlinCompile>().configureEach {
    if (!name.contains("Test")) returnValueCheckerMode.set(ReturnValueCheckerMode.Full)
}

android {
    namespace = "com.github.kvn.androidApp"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        // libshoes.so links bionic's mallopt, which exists from API 26 on; below
        // that System.loadLibrary("shoes") fails and the app dies at launch
        // (docs/shoes-upstream-issues.md, §10).
        minSdk = 26
        targetSdk = 36

        applicationId = "com.github.kvn.androidApp"
        manifestPlaceholders["kvnLabel"] = "KVN"

        // The shoes AAR carries arm64-v8a, armeabi-v7a and x86_64 -- there is
        // no 32-bit x86 slice. Other dependencies do ship one, so without this
        // filter the APK grows a lib/x86/ directory holding everything except
        // the engine, installs happily on a 32-bit x86 image, and then dies in
        // System.loadLibrary("shoes") at startup. Refusing to install is the
        // honest failure; a VPN that launches and cannot tunnel is not.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        // KVN's version and build number, the same on every platform (the
        // `com.github.kvn.version` plugin, docs/build.md "Versions").
        // versionCode is the commit count, so every later build upgrades the
        // one before it — Android refuses a lower one as a downgrade, and the
        // tester would have to uninstall and lose their saved servers. It
        // jumped from 4 to the commit count once, upwards, when this was set up.
        versionCode = kvnVersion.get().build
        versionName = kvnVersion.get().name
    }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                storeFile = releaseSigning.storeFile
                storePassword = releaseSigning.storePassword
                keyAlias = releaseSigning.keyAlias
                keyPassword = releaseSigning.keyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["kvnLabel"] = "KVN Debug"
        }
        release {
            // Null when the keystore is absent, which leaves an unsigned APK
            // rather than a build failure -- see `releaseKeystore` above.
            signingConfig = signingConfigs.findByName("release")

            // Shrunk by R8 with names and line numbers kept; proguard-rules.pro
            // and docs/architecture/android.md, "R8", say why. AGP 9 ships only
            // the optimizing default file and refuses the other, so the
            // -dontoptimize sits in proguard-rules.pro. Debug stays unshrunk,
            // so a rule is proven by assembleRelease and a device run, not by
            // the gate.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(projects.shared)
    implementation(projects.sharedUI)
    implementation(libs.androidx.activityCompose)
    implementation(libs.kermit)
    implementation(libs.ksafe)
    // shoes AAR — Rust VPN engine, JNI bindings via ShoesNative.
    // Fetched from GitHub releases by :downloadShoesAndroid (see build-logic).
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))

    // kotlin-test-junit, not bare kotlin-test: the tests import `kotlin.test.Test`,
    // which on the JVM is a typealias supplied by a framework binding. The Kotlin
    // Gradle plugin used to pick that binding through variant-aware resolution;
    // AGP 9's built-in Kotlin does not, so bare kotlin-test resolves to a variant
    // with no `Test` annotation and the test sources stop compiling.
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// InstallIdentityTest compares the two merged manifests. Only their contents
// matter to the test cache, so pass the absolute paths when starting the JVM.
class ManifestArgument(
    @get:Input val variant: String,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val manifest: Provider<RegularFile>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-Dkvn.$variant.manifest=${manifest.get().asFile}")
}

androidComponents.onVariants { variant ->
    val argument = ManifestArgument(variant.name, variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
    tasks.withType<Test>().configureEach {
        jvmArgumentProviders.add(argument)
    }
}

// BackupRulesTest reads the manifest and the backup rules as source,
// ReleaseKeepRulesTest the R8 rules, and LocaleConfigTest sharedUI's
// translations. Gradle does not see that, so without them
// as inputs a change to a rule file alone leaves the test UP-TO-DATE.
// Declaring the whole xml/ directory keeps a renamed file covered. The shoes
// AAR that test also reads is on the test classpath, so a new AAR reruns it
// without being listed here.
tasks.withType<Test>().configureEach {
    val sources =
        listOf(
            "src/main/AndroidManifest.xml",
            "src/main/res/xml",
            "proguard-rules.pro",
            "../sharedUI/src/commonMain/composeResources",
        )
    inputs
        .files(sources)
        .withPropertyName("sourceReadByTests")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// The shoes AAR is a gitignored release artifact, so a fresh clone has an empty
// libs/. Without this a build would quietly produce an APK with no libshoes.so.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(rootProject.tasks.named("downloadShoesAndroid"))
}
