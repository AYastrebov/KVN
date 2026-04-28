import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.github.kvn.androidApp"
    compileSdk = 36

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

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUI"))
    implementation(libs.androidx.activityCompose)
    implementation(libs.kermit)
    implementation(libs.ksafe)
    // shoes AAR — Rust VPN engine, JNI bindings via ShoesNative
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))

    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
}
