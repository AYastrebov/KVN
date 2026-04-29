plugins {
    `kotlin-dsl`
    id("org.jlleitschuh.gradle.ktlint") version "12.1.2"
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val ktlintBuildDirPath = layout.buildDirectory.asFile.get().absolutePath

ktlint {
    version.set("1.5.0")
    baseline.set(layout.projectDirectory.file("config/baselines/ktlint-baseline.xml"))
    filter {
        exclude { entry -> entry.file.absolutePath.startsWith(ktlintBuildDirPath) }
    }
}

gradlePlugin {
    plugins {
        register("shoesBinary") {
            id = "com.github.kvn.shoes-binary"
            implementationClass = "com.github.kvn.gradle.ShoesBinaryPlugin"
        }
    }
}
