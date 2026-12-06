import java.util.Properties

// Moss Lock: the companion that lets Moss's double tap lock the screen, nixconf.moss.lock.
// One accessibility service (GLOBAL_ACTION_LOCK_SCREEN) and one receiver that only Moss may
// trigger. Separate because Play Protect refuses sideloaded apps declaring an accessibility
// service: install this one over adb (`phone-app install moss-lock`). Signed with Moss's keys.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "nixconf.moss.lock"
    compileSdk = 36
    // The Nix SDK is read-only: pin what it ships so AGP never tries to install.
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "nixconf.moss.lock"
        minSdk = 31
        targetSdk = 36
        // Moss Lock's own version line: `phone-app build` passes the number of commits touching
        // apps/phone/moss-lock and apps/phone/core as the code, "<that count>-<short rev>" as the name.
        versionCode = providers.gradleProperty("mossLockVersionCode").orNull?.toInt()?.takeIf { it > 0 } ?: 1
        versionName = "0.1." + (providers.gradleProperty("mossLockVersionName").orNull ?: "dev")
    }

    // Release: Moss's key (same signer, so Moss and its companion match) (-PmossReleaseStoreFile/-PmossSigningProperties), none yet.
    // Alpha: the shared alpha key (-PalphaStoreFile/-PalphaSigningProperties), as Pollen α
    // and Grove α; told apart by application id.
    fun signingProps(name: String) = providers.gradleProperty(name).orNull?.let { path ->
        Properties().apply { file(path).inputStream().use { load(it) } }
    }
    val releaseStore = providers.gradleProperty("mossReleaseStoreFile").orNull
    val releaseProps = signingProps("mossSigningProperties")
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
        // "Moss Lock α": a debug build under its own application id, next to a real Moss Lock.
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
        buildConfig = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
}
