plugins {
    `kotlin-dsl`
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

gradlePlugin {
    plugins {
        register("shoesBinary") {
            id = "com.github.kvn.shoes-binary"
            implementationClass = "com.github.kvn.gradle.ShoesBinaryPlugin"
        }
    }
}
