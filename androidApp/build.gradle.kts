import java.util.Properties

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.github.kvn.androidApp"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
        targetSdk = 36

        applicationId = "com.github.kvn.androidApp"
        versionCode = 1
        versionName = "1.0.0"

        // Debug-only VLESS URL pulled from local.properties so it stays out of git.
        // The Activity reads BuildConfig.DEBUG_VLESS_URL and disables Start when blank.
        val vlessUrl: String = Properties().run {
            rootProject.file("local.properties")
                .takeIf { it.exists() }
                ?.inputStream()
                ?.use { load(it) }
            getProperty("kvn.debug.vless.url", "").trim()
        }
        // BuildConfig is generated as Java; escape backslash and double-quote
        // so the value embeds safely inside a normal Java string literal.
        val escaped = vlessUrl.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "DEBUG_VLESS_URL", "\"$escaped\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUI"))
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
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:${libs.versions.kotlin.get()}")
    testImplementation(libs.kotlinx.coroutines.test)
}

// The shoes AAR is a gitignored release artifact, so a fresh clone has an empty
// libs/. Without this a build would quietly produce an APK with no libshoes.so.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(rootProject.tasks.named("downloadShoesAndroid"))
}
