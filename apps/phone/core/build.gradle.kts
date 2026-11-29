// What Pollen (:app) and Grove (:grove) share: microphone capture (audio/), the theme (ui/;
// design tokens land here once the UI audit settles them) and DiaryField, the contract between
// Grove's typed-entry field and Pollen's keyboard. No resources of its own.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "nixconf.core"
    compileSdk = 36
    // The Nix SDK is read-only: pin what it ships so AGP never tries to install.
    buildToolsVersion = "36.0.0"

    defaultConfig { minSdk = 31 }

    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    // In the API: AudioSource exposes a StateFlow, NixconfTheme is Compose Material 3.
    api(platform(libs.compose.bom))
    api(libs.compose.material3)
    api(libs.coroutines.android)
    implementation(libs.compose.ui)

    testImplementation(libs.junit)
}
