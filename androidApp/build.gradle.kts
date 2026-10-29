import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.Properties

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.android.application)
    id("com.github.kvn.version")
}

// Read once, used for both the debug VLESS URL and the release signing material.
// Absent on a fresh clone and on CI, which every consumer below has to tolerate.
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
// source -- a CI secret store, a shell export, or the "KVN Android release
// signing" 1Password Environment (docs/architecture/android.md). Nothing here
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

android {
    namespace = "com.github.kvn.androidApp"
    compileSdk = 37

    defaultConfig {
        // libshoes.so links bionic's mallopt, which exists from API 26 on; below
        // that System.loadLibrary("shoes") fails and the app dies at launch
        // (docs/shoes-upstream-issues.md, §10).
        minSdk = 26
        targetSdk = 36

        applicationId = "com.github.kvn.androidApp"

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

        // Debug-only VLESS URL pulled from local.properties so it stays out of git.
        // The Activity reads BuildConfig.DEBUG_VLESS_URL and disables Start when blank.
        //
        // Debug-only in the strict sense: this bakes a real credential into
        // BuildConfig, so a debug APK carrying it must never be shared.
        val vlessUrl: String = localProps.getProperty("kvn.debug.vless.url", "").trim()
        // BuildConfig is generated as Java; escape backslash and double-quote
        // so the value embeds safely inside a normal Java string literal.
        val escaped = vlessUrl.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "DEBUG_VLESS_URL", "\"$escaped\"")
    }

    buildFeatures {
        buildConfig = true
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
        release {
            // Null when the keystore is absent, which leaves an unsigned APK
            // rather than a build failure -- see `releaseKeystore` above.
            signingConfig = signingConfigs.findByName("release")

            // R8 stays off. The engine is reached through JNI (ShoesNative's
            // external funs are bound by name) and config models go through
            // kotlinx.serialization, so shrinking needs keep rules that have
            // never been written or tested. Turning it on belongs in its own
            // change, with a run against a real tunnel, not in a beta build.
            isMinifyEnabled = false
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

// BackupRulesTest reads the manifest and the rule files as source. Gradle does
// not see that, so without them as inputs a change to a rule file alone leaves
// the test UP-TO-DATE. Declaring the whole xml/ directory keeps a renamed file
// covered.
tasks.withType<Test>().configureEach {
    inputs
        .files("src/main/AndroidManifest.xml", "src/main/res/xml")
        .withPropertyName("backupRules")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// The shoes AAR is a gitignored release artifact, so a fresh clone has an empty
// libs/. Without this a build would quietly produce an APK with no libshoes.so.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(rootProject.tasks.named("downloadShoesAndroid"))
}
