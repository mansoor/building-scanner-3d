plugins {
    alias(libs.plugins.android.application) apply false
    // Not applied anywhere (the Android plugin compiles Kotlin itself); listed so the
    // Kotlin compiler version comes from the version catalog.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
