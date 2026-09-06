plugins {
    `kotlin-dsl`
    id("org.jlleitschuh.gradle.ktlint") version "12.1.2"
    id("io.gitlab.arturbosch.detekt") version "1.23.8"
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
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
    }
}
