import java.util.Properties

// kb gate (nixconf.kbgate): a throwaway measurement for kb's phone shell (C: a Kotlin shell
// around a WebView running kb's web screens, the TS core in the page). It folds a synthetic
// 25,000-event log through kb's real fold in a bare WebView and in QuickJS (quickjs-kt), runs
// the committed fold vectors through both, and opens kb's Desk and Learn pages full screen with
// their data in the page. Research and gate: docs/plans/2026-12-10-kb-phone-shell-research.md.
// The bundles come from kb's flake (`packages.kb-phone-gate`): `phone-app build kb-gate` passes
// their store path as -PkbGateAssets. Without it the app builds and says the bundles are missing.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "nixconf.kbgate"
    compileSdk = 36
    // The Nix SDK is read-only: pin what it ships so AGP never tries to install.
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "nixconf.kbgate"
        minSdk = 31
        targetSdk = 36
        // `phone-app build` passes the number of commits touching apps/phone/kb-gate as the
        // code, "<that count>-<short rev>" as the name.
        versionCode = providers.gradleProperty("kbGateVersionCode").orNull?.toInt() ?: 1
        versionName = "0.1." + (providers.gradleProperty("kbGateVersionName").orNull ?: "dev")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // No release key: a gate is never released. Alpha: the shared alpha key, as Prune α.
    fun signingProps(name: String) = providers.gradleProperty(name).orNull?.let { path ->
        Properties().apply { file(path).inputStream().use { load(it) } }
    }
    val alphaStore = providers.gradleProperty("alphaStoreFile").orNull
    val alphaProps = signingProps("alphaSigningProperties")
    signingConfigs {
        if (alphaStore != null && alphaProps != null) {
            create("alpha") {
                storeFile = file(alphaStore)
                storePassword = alphaProps.getProperty("storePassword")
                keyAlias = alphaProps.getProperty("keyAlias")
                keyPassword = alphaProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release { isMinifyEnabled = false }
        // "kb gate α": a debug build under its own application id, as the other alphas.
        create("alpha") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".alpha"
            versionNameSuffix = "-alpha"
            signingConfig = signingConfigs.findByName("alpha") ?: signingConfigs.getByName("debug")
            matchingFallbacks += "debug"
        }
    }

    // kb's gate bundle (fold.js, fold.html, log.ndjson, vectors.json, desk.html, learn.html…),
    // served to the WebView at https://appassets.androidplatform.net/assets/.
    providers.gradleProperty("kbGateAssets").orNull?.let { sourceSets.getByName("main").assets.srcDir(it) }

    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // quickjs-kt 1.1.3 is built with Kotlin 2.4 (its stdlib comes along); our compiler is
        // 2.2 (the newest nixpkgs' Gradle runs). The calls used here are plain JVM ones.
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(project(":core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.webkit)
    implementation(libs.quickjs)

    testImplementation(libs.junit)
}

// quickjs-kt 1.1.3's AAR asks consumers to compile against Android 37; AGP 8.13 (the newest
// nixpkgs' Gradle 8.14 runs) stops at 36. The AAR has no resources, only Kotlin and JNI
// (libquickjs.so), and this app calls none of API 37: the check is skipped here only.
tasks.matching { it.name.startsWith("check") && it.name.endsWith("AarMetadata") }.configureEach { enabled = false }
