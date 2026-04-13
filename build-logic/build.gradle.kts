plugins {
    `kotlin-dsl`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

gradlePlugin {
    plugins {
        register("xrayBinary") {
            id = "com.github.kray.xray-binary"
            implementationClass = "com.github.kray.gradle.XrayBinaryPlugin"
        }
    }
}
