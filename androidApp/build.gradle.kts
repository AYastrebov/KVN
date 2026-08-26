import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    // `android.builtInKotlin=false` in gradle.properties turns off AGP 9's own
    // Kotlin compilation, so the standalone Kotlin Android plugin has to supply
    // it. Without one applied, AGP compiles this module's Java only — which is
    // just the generated BuildConfig — and every .kt file here is dropped from
    // the APK while the build still reports success.
    // No version: AGP 9 already puts the Kotlin Gradle plugin on the build
    // classpath, and asking for one here fails resolution ("already on the
    // classpath with an unknown version").
    id("org.jetbrains.kotlin.android")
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

// Matches :shared and :sharedUI. Left unset, Kotlin here targets whatever JDK
// runs Gradle, which would diverge from the Java 17 declared above.
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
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

    testImplementation(kotlin("test", libs.versions.kotlin.get()))
    testImplementation(libs.kotlinx.coroutines.test)
}

// The shoes AAR is a gitignored release artifact, so a fresh clone has an empty
// libs/. Without this a build would quietly produce an APK with no libshoes.so.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(rootProject.tasks.named("downloadShoesAndroid"))
}

// ktlint-gradle can't see androidApp's Kotlin sources: it only detects a
// built-in-Kotlin Android module when android.builtInKotlin is at its AGP9
// default (JLLeitschuh/ktlint-gradle#1016), but that flag has to be `false`
// repo-wide for detekt 1.23.8 to keep working (see gradle.properties). The
// two tools' requirements conflict within one Gradle invocation, so
// androidApp's main/test .kt sources are linted directly via the ktlint CLI,
// independent of ktlint-gradle's plugin-pairing detection. Remove all of this
// once detekt ships an AGP9-compatible release and the opt-out goes away.
val ktlintCliClasspath: Configuration by configurations.creating

dependencies {
    ktlintCliClasspath("com.pinterest.ktlint:ktlint-cli:1.5.0") // keep in sync with root build.gradle.kts KtlintExtension.version
}

val ktlintBaselineFile = layout.projectDirectory.file("config/baselines/ktlint-baseline.xml")

val ktlintCheckSources by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Lints androidApp's Kotlin sources directly via the ktlint CLI (see comment above)."
    classpath = ktlintCliClasspath
    mainClass.set("com.pinterest.ktlint.Main")
    workingDir = projectDir
    inputs.files(fileTree("src") { include("**/*.kt") })
    inputs.file(ktlintBaselineFile)
    args("src/**/*.kt", "--relative", "--baseline=config/baselines/ktlint-baseline.xml")
}

tasks.named("ktlintCheck") { dependsOn(ktlintCheckSources) }

val ktlintFormatSources by tasks.registering(JavaExec::class) {
    group = "formatting"
    description = "Auto-formats androidApp's Kotlin sources directly via the ktlint CLI (see comment above)."
    classpath = ktlintCliClasspath
    mainClass.set("com.pinterest.ktlint.Main")
    workingDir = projectDir
    isIgnoreExitValue = true
    args("-F", "src/**/*.kt", "--relative", "--baseline=config/baselines/ktlint-baseline.xml")
}

tasks.named("ktlintFormat") { dependsOn(ktlintFormatSources) }

val ktlintGenerateBaselineSources by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Regenerates the .kt-file entries of androidApp's ktlint baseline via the raw CLI " +
        "(ktlint-gradle's own ktlintGenerateBaseline can't see these files either — see comment above)."
    dependsOn("ktlintGenerateBaseline")
    classpath = ktlintCliClasspath
    mainClass.set("com.pinterest.ktlint.Main")
    workingDir = projectDir
    isIgnoreExitValue = true
    // Baseline generation is an explicit, on-demand debt-paydown action — it
    // must always reflect the current sources, never a cached run.
    outputs.upToDateWhen { false }

    val baselineFile = layout.projectDirectory.file("config/baselines/ktlint-baseline.xml").asFile
    val plainReport = layout.buildDirectory.file("ktlint-baseline-source/plain.txt").get().asFile
    outputs.file(plainReport)
    doFirst { plainReport.parentFile.mkdirs() }
    args("src/**/*.kt", "--relative", "--reporter=plain,output=${plainReport.absolutePath}")

    doLast {
        val lineRegex = Regex("""^(.+?):(\d+):(\d+): .+ \(([\w.:-]+)\)$""")
        val errorsByFile = sortedMapOf<String, MutableList<Triple<Int, Int, String>>>()
        plainReport.readLines().forEach { line ->
            val match = lineRegex.matchEntire(line) ?: return@forEach
            val (file, lineNo, column, source) = match.destructured
            errorsByFile.getOrPut(file) { mutableListOf() }.add(Triple(lineNo.toInt(), column.toInt(), source))
        }

        if (baselineFile.exists()) {
            val errorRegex = Regex("""<error line="(\d+)" column="(\d+)" source="([\w.:-]+)" />""")
            Regex("""(?s)<file name="([^"]*\.kts)">(.*?)</file>""").findAll(baselineFile.readText()).forEach {
                val (file, body) = it.destructured
                errorRegex.findAll(body).forEach { e ->
                    val (lineNo, column, source) = e.destructured
                    errorsByFile.getOrPut(file) { mutableListOf() }.add(Triple(lineNo.toInt(), column.toInt(), source))
                }
            }
        }

        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
        sb.appendLine("""<baseline version="1.0">""")
        errorsByFile.forEach { (file, errors) ->
            sb.appendLine("""    <file name="$file">""")
            errors.sortedWith(compareBy({ it.first }, { it.second })).forEach { (line, column, source) ->
                sb.appendLine("""        <error line="$line" column="$column" source="$source" />""")
            }
            sb.appendLine("    </file>")
        }
        sb.appendLine("</baseline>")
        baselineFile.writeText(sb.toString())
    }
}
