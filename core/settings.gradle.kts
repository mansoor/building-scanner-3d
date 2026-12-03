// The core engine is a plain Kotlin/JVM build so it can be compiled and tested
// without the Android SDK: `cd core && ../gradlew test`.
// The Android app pulls it in as an included build (see ../settings.gradle.kts).
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}
rootProject.name = "core"
