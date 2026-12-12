plugins {
    alias(libs.plugins.kotlin.multiplatform).apply(false)
    alias(libs.plugins.kotlin.jvm).apply(false)
    alias(libs.plugins.compose.compiler).apply(false)
    alias(libs.plugins.compose.multiplatform).apply(false)
    alias(libs.plugins.android.application).apply(false)
    alias(libs.plugins.android.kmp.library).apply(false)
    alias(libs.plugins.kotlinx.serialization).apply(false)
    alias(libs.plugins.buildConfig).apply(false)
    alias(libs.plugins.composeHotReload) apply false
    alias(libs.plugins.ktlint.gradle).apply(false)
    alias(libs.plugins.detekt).apply(false)
    id("com.github.kvn.shoes-binary")
    id("com.github.kvn.version")
}

subprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    val buildDirPath = layout.buildDirectory.asFile.get().absolutePath + File.separator
    extensions.configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        version.set("1.8.0")
        baseline.set(layout.projectDirectory.file("config/baselines/ktlint-baseline.xml"))
        filter {
            exclude { entry -> entry.file.absolutePath.startsWith(buildDirPath) }
        }
    }

    apply(plugin = "io.gitlab.arturbosch.detekt")
    extensions.configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
        config.setFrom(rootProject.layout.projectDirectory.file("config/detekt/detekt.yml"))
        buildUponDefaultConfig = true
        baseline = layout.projectDirectory.file("config/baselines/detekt-baseline.xml").asFile
    }

    // KMP quirk: detekt 1.23.x registers a per-source-set Detekt(Create)BaselineTask
    // for every Kotlin target/source set, but they all default to the single
    // `baseline` path from the extension. Multiple tasks writing to the same file
    // race-clobber each other, so give each task its own suffixed baseline file.
    // Also wire the per-source-set tasks into the aggregate `detekt` / `detektBaseline`
    // tasks; otherwise `./gradlew detekt` is NO-SOURCE on KMP modules and checks nothing.
    //
    // The legacy `detektMetadataMain` / `detektBaselineMetadataMain` tasks are
    // redundant with `detektMetadataCommonMain` (same sources, same findings) and
    // are skipped to avoid duplicate baselines.
    val baselinesDir = layout.projectDirectory.dir("config/baselines")
    val isLegacyMetadataMain: (String) -> Boolean = { it == "detektMetadataMain" || it == "detektBaselineMetadataMain" }
    tasks.withType(io.gitlab.arturbosch.detekt.Detekt::class.java).configureEach {
        // Skip generated sources (Compose Resources, BuildConfig). Parallel to
        // the ktlint filter above, just expressed as a SourceTask exclude.
        exclude("**/build/**", "**/generated/**")
        if (name != "detekt") {
            val suffix = name.removePrefix("detekt").replaceFirstChar { it.lowercaseChar() }
            val perTaskBaseline = baselinesDir.file("detekt-baseline-$suffix.xml")
            // Only attach a baseline when one was actually generated for this source set.
            // Source sets with zero findings produce no baseline file, and detekt would
            // otherwise fail with "An input file was expected to be present".
            if (perTaskBaseline.asFile.exists()) {
                baseline.set(perTaskBaseline)
            } else {
                baseline.unset()
            }
        }
        if (isLegacyMetadataMain(name)) {
            enabled = false
        }
    }
    tasks.withType(io.gitlab.arturbosch.detekt.DetektCreateBaselineTask::class.java).configureEach {
        exclude("**/build/**", "**/generated/**")
        if (name != "detektBaseline") {
            val suffix = name.removePrefix("detektBaseline").replaceFirstChar { it.lowercaseChar() }
            baseline.set(baselinesDir.file("detekt-baseline-$suffix.xml"))
        }
        if (isLegacyMetadataMain(name)) {
            enabled = false
        }
    }
    tasks.named("detekt") {
        dependsOn(
            tasks.withType(io.gitlab.arturbosch.detekt.Detekt::class.java)
                .matching { it.name != "detekt" && !isLegacyMetadataMain(it.name) },
        )
    }
    tasks.named("detektBaseline") {
        dependsOn(
            tasks.withType(io.gitlab.arturbosch.detekt.DetektCreateBaselineTask::class.java)
                .matching { it.name != "detektBaseline" && !isLegacyMetadataMain(it.name) },
        )
    }
}

// Run build-logic baselines as a subprocess so its ktlint tasks (which the
// plugin can't serialize for the configuration cache) don't poison this
// build's cache when reached via gradle.includedBuild().
val regenerateBuildLogicBaselines = tasks.register<Exec>("regenerateBuildLogicBaselines") {
    workingDir = file("build-logic")
    // Windows has no executable `gradlew`; the wrapper there is the .bat.
    val wrapper =
        providers
            .systemProperty("os.name")
            .map { if (it.startsWith("Windows")) "../gradlew.bat" else "../gradlew" }
            .get()
    commandLine(wrapper, "ktlintGenerateBaseline", "detektBaseline")
}

tasks.register("regenerateAnalysisBaselines") {
    group = "verification"
    description = "Regenerate ktlint and detekt baselines for all modules. " +
        "Run this only when deliberately paying down lint debt."
    dependsOn(
        subprojects.map { ":${it.name}:ktlintGenerateBaseline" },
        subprojects.map { ":${it.name}:detektBaseline" },
        regenerateBuildLogicBaselines,
    )
}

val installGitHooks = tasks.register("installGitHooks") {
    group = "build setup"
    description = "Copies .githooks/pre-commit into .git/hooks/ so the hook is active locally."

    val hookSource = layout.projectDirectory.file(".githooks/pre-commit")
    val gitDir = layout.projectDirectory.dir(".git").asFile
    val hookTarget = layout.projectDirectory.file(".git/hooks/pre-commit")

    // Linked worktrees share the main checkout's hooks. A source archive has no hooks.
    onlyIf("install hooks in the main Git checkout") { gitDir.isDirectory }

    inputs.file(hookSource)
    outputs.file(hookTarget)

    doLast {
        val src = hookSource.asFile
        val dst = hookTarget.asFile
        if (!src.exists()) {
            error("Missing .githooks/pre-commit — cannot install git hook")
        }
        dst.parentFile.mkdirs()
        src.copyTo(dst, overwrite = true)
        dst.setExecutable(true, false)
        logger.lifecycle("Installed pre-commit hook → ${dst.absolutePath}")
    }
}

allprojects {
    tasks.matching { it.name in setOf("build", "check", "assemble", "test") }
        .configureEach { dependsOn(rootProject.tasks.named("installGitHooks")) }
}
