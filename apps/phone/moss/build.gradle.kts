import java.util.Properties

// Moss: the phone's home screen (launcher), nixconf.moss. Type to open apps, hosts and
// commands; drawn gestures; quiet status hints pulled when home shows, never in the background.
// Design: docs/superpowers/specs/2026-12-06-moss-launcher-design.md, design/moss/.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "nixconf.moss"
    compileSdk = 36
    // The Nix SDK is read-only: pin what it ships so AGP never tries to install.
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "nixconf.moss"
        minSdk = 31
        targetSdk = 36
        // Moss's own version line: `phone-app build` passes the number of commits touching
        // apps/phone/moss and apps/phone/core as the code, "<that count>-<short rev>" as the name.
        versionCode = providers.gradleProperty("mossVersionCode").orNull?.toInt() ?: 1
        versionName = "0.1." + (providers.gradleProperty("mossVersionName").orNull ?: "dev")
    }

    // Release: Moss's own key (-PmossReleaseStoreFile/-PmossSigningProperties), none yet.
    // Alpha: the shared alpha key (-PalphaStoreFile/-PalphaSigningProperties), as Pollen α,
    // Grove α and Prune α; told apart by application id.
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
        // "Moss α": a debug build under its own application id, next to a real Moss.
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
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)

    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
