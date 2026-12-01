import java.util.Properties

// Prune: bulk cleanup of other apps' notification categories (channels), nixconf.prune.
// Design: docs/superpowers/specs/2026-12-01-prune-notification-cleanup-design.md. Never reads
// notification contents; the optional AI sort sends channel metadata only, to peacelily.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "nixconf.prune"
    compileSdk = 36
    // The Nix SDK is read-only: pin what it ships so AGP never tries to install.
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "nixconf.prune"
        minSdk = 31
        targetSdk = 36
        // Prune's own version line: `phone-app build` passes the number of commits touching
        // apps/phone/prune and apps/phone/core as the code, "<that count>-<short rev>" as the name.
        versionCode = providers.gradleProperty("pruneVersionCode").orNull?.toInt() ?: 1
        versionName = "0.1." + (providers.gradleProperty("pruneVersionName").orNull ?: "dev")
    }

    // Release: Prune's own key (-PpruneReleaseStoreFile/-PpruneSigningProperties), none yet.
    // Alpha: the shared alpha key (-PalphaStoreFile/-PalphaSigningProperties), as Pollen α
    // and Grove α; told apart by application id.
    fun signingProps(name: String) = providers.gradleProperty(name).orNull?.let { path ->
        Properties().apply { file(path).inputStream().use { load(it) } }
    }
    val releaseStore = providers.gradleProperty("pruneReleaseStoreFile").orNull
    val releaseProps = signingProps("pruneSigningProperties")
    val alphaStore = providers.gradleProperty("alphaStoreFile").orNull
    val alphaProps = signingProps("alphaSigningProperties")
    signingConfigs {
        for ((name, store, props) in listOf(Triple("release", releaseStore, releaseProps), Triple("alpha", alphaStore, alphaProps))) {
            if (store != null && props != null) {
                create(name) {
                    storeFile = file(store)
                    storePassword = props.getProperty("storePassword")
                    keyAlias = props.getProperty("keyAlias")
                    keyPassword = props.getProperty("keyPassword")
                }
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
        }
        // "Prune α": a debug build under its own application id, next to a real Prune.
        create("alpha") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".alpha"
            versionNameSuffix = "-alpha"
            signingConfig = signingConfigs.findByName("alpha") ?: signingConfigs.getByName("debug")
            matchingFallbacks += "debug"
        }
    }

    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)

    testImplementation(libs.junit)
}
