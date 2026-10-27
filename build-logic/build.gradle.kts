plugins {
    `kotlin-dsl`
    id("org.jlleitschuh.gradle.ktlint") version "12.1.2"
    id("io.gitlab.arturbosch.detekt") version "1.23.8"
}

// A toolchain rather than bare source/target compatibility: `kotlin-dsl` pins
// the Kotlin tasks' jvmTarget to the JVM running Gradle, so setting only the
// Java side left compileJava on 17 and compileKotlin on 21 and the Kotlin
// plugin warned about the mismatch on every build. One toolchain sets both.
kotlin {
    jvmToolchain(17)
}

val ktlintBuildDirPath = layout.buildDirectory.asFile.get().absolutePath + File.separator

ktlint {
    version.set("1.5.0")
    baseline.set(layout.projectDirectory.file("config/baselines/ktlint-baseline.xml"))
    filter {
        exclude { entry -> entry.file.absolutePath.startsWith(ktlintBuildDirPath) }
    }
}

detekt {
    config.setFrom(rootDir.resolve("../config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
    baseline = layout.projectDirectory.file("config/baselines/detekt-baseline.xml").asFile
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    exclude("**/build/**", "**/generated/**")
}
tasks.withType<io.gitlab.arturbosch.detekt.DetektCreateBaselineTask>().configureEach {
    exclude("**/build/**", "**/generated/**")
}

dependencies {
    testImplementation(kotlin("test"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

gradlePlugin {
    plugins {
        register("shoesBinary") {
            id = "com.github.kvn.shoes-binary"
            implementationClass = "com.github.kvn.gradle.ShoesBinaryPlugin"
        }
        register("desktopPackaging") {
            id = "com.github.kvn.desktop-packaging"
            implementationClass = "com.github.kvn.gradle.DesktopPackagingPlugin"
        }
        register("kvnVersion") {
            id = "com.github.kvn.version"
            implementationClass = "com.github.kvn.gradle.KvnVersionPlugin"
        }
    }
}
