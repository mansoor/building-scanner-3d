import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `java-library`
}

group = "com.buildingscanner"
version = "0.1.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(libs.kotlinx.serialization.json)
    api(libs.anthropic.java)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}

// Writes a small made-up scan (a furnished room) so the 3D viewer can be tried without a phone:
//   ../gradlew sampleScan --args="<output folder>"
tasks.register<JavaExec>("sampleScan") {
    group = "application"
    description = "Generates a synthetic sample scan folder."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.buildingscanner.core.sim.SampleScan")
    maxHeapSize = "2g"
}
