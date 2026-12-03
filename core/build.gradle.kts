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

// Builds the model of a scan saved by the phone again with this version of the engine, with pictures:
//   ../gradlew rebuildScan --args="<scan folder> <output folder>"
tasks.register<JavaExec>("rebuildScan") {
    group = "application"
    description = "Rebuilds the 3D model of a saved scan folder and draws pictures of it."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.buildingscanner.core.sim.RebuildScan")
    maxHeapSize = "3g"
}

// Measures how good the depth in a saved scan is, to explain a model that came out badly:
//   ../gradlew checkScan --args="<scan folder> [folder for pictures]"
tasks.register<JavaExec>("checkScan") {
    group = "application"
    description = "Reports on the depth quality of a saved scan folder."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.buildingscanner.core.sim.CheckScan")
    maxHeapSize = "3g"
}
