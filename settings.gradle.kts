pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "building-scanner-3d"

// The engine (depth fusion, meshing, file format, question answering) is plain Kotlin and
// builds on its own; the app uses it as com.buildingscanner:core.
includeBuild("core")
include(":app")
