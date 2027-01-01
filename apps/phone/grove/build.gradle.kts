import java.util.Properties

// Grove: the voice diary (nixconf.grove), split out of Pollen. Local-first: capture and reading
// never need a network; entries are sealed on the phone (EntryCipher) and leave it only as
// ciphertext (Export, or the upload to diary-brain over the tailnet in sync/, once paired).
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "nixconf.grove"
    compileSdk = 36
    // The Nix SDK is read-only: pin what it ships so AGP never tries to install.
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "nixconf.grove"
        minSdk = 31
        targetSdk = 36
        // Grove's own version line, independent of Pollen's: `phone-app build` passes the
        // number of commits touching Grove (apps/phone/grove, apps/phone/core) as the code and
        // "<base>.<that count>-<short rev>" as the name; the base below is bumped by hand.
        versionCode = providers.gradleProperty("groveVersionCode").orNull?.toInt() ?: 1
        versionName = "0.1." + (providers.gradleProperty("groveVersionName").orNull ?: "dev")
    }

    // Release: Grove's own key (-PgroveReleaseStoreFile/-PgroveSigningProperties), not
    // Pollen's, so either app's key can be replaced without touching the other. Alpha: the
    // same key as Pollen α (-PalphaStoreFile/-PalphaSigningProperties); the two are told
    // apart by application id.
    fun signingProps(name: String) = providers.gradleProperty(name).orNull?.let { path ->
        Properties().apply { file(path).inputStream().use { load(it) } }
    }
    val releaseStore = providers.gradleProperty("groveReleaseStoreFile").orNull
    val releaseProps = signingProps("groveSigningProperties")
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
        // CI test builds ("Grove α"): a debug build under its own application id, installed
        // next to the real Grove, so a test build never touches its entries. No in-app
        // updater in either build yet: alpha pre-releases are installed by hand.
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
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.work.runtime)
    // CameraScreen: in-app capture into memory (ImageCapture.takePicture's OnImageCapturedCallback,
    // never to a file), PreviewView for the viewfinder.
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
