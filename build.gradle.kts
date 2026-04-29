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
    alias(libs.plugins.composeHotReload) apply false
    alias(libs.plugins.ktlint.gradle).apply(false)
    id("com.github.kvn.shoes-binary")
}

shoesBinary {
    shoesDir.set(file("../shoes"))
}

subprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    val buildDirPath = layout.buildDirectory.asFile.get().absolutePath
    extensions.configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        version.set("1.5.0")
        baseline.set(layout.projectDirectory.file("config/baselines/ktlint-baseline.xml"))
        filter {
            exclude { entry -> entry.file.absolutePath.startsWith(buildDirPath) }
        }
    }
}
