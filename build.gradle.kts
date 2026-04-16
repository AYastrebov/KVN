plugins {
    alias(libs.plugins.kotlin.multiplatform).apply(false)
    alias(libs.plugins.kotlin.jvm).apply(false)
    alias(libs.plugins.compose.compiler).apply(false)
    alias(libs.plugins.compose.multiplatform).apply(false)
    alias(libs.plugins.kotlin.android).apply(false)
    alias(libs.plugins.android.application).apply(false)
    alias(libs.plugins.android.kmp.library).apply(false)
    alias(libs.plugins.kotlinx.serialization).apply(false)
    alias(libs.plugins.buildConfig).apply(false)
    id("com.github.kray.shoes-binary")
}

shoesBinary {
    // Point to your local shoes checkout — skips cloning
    shoesDir.set(file("../shoes"))

    // Xray-core version for the desktop subprocess binary
    xrayCoreVersion.set("main")
}
