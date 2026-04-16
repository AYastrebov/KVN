plugins {
    `kotlin-dsl`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

gradlePlugin {
    plugins {
        register("shoesBinary") {
            id = "com.github.kray.shoes-binary"
            implementationClass = "com.github.kray.gradle.ShoesBinaryPlugin"
        }
    }
}
