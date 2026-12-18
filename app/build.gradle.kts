// app — the navigation shell (APPLICATION_STRUCTURE.md). Track 0 carried
// the Compose ledger-scrolling prototype (backlog 0.2); Track 2.1 adds the
// real four-tab shell, central hero-add action and Hilt wiring
// (backlog 2.1). The prototype screen remains as the Ledger tab's content
// until Track 3 replaces it with the production ledger.
//
// Kotlin comes from AGP 9's built-in Kotlin support (KGP 2.2.10); Hilt runs
// via KSP (kapt is incompatible with built-in Kotlin — see the version
// catalog note). Option A (no INTERNET permission) applies from the first
// commit: this module never declares network permissions and CI audits the
// merged manifest.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "io.github.helloadityadev.richyrich"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "io.github.helloadityadev.richyrich"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        // The AndroidX lint-vital pass is deferred to CI/Track 4 hardening;
        // on constrained machines it doubles peak memory during release
        // builds (ktlint + detekt already gate every push).
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:database"))
    implementation(project(":core:domain"))
    // Track 2.5: settings wires the Track 2.4 backup container +
    // integrity self-check into the app surface.
    implementation(project(":core:backup"))
    implementation(libs.sqldelight.runtime)
    implementation(libs.sqldelight.android.driver)
    // Track 2.7 (S-008): page-level live-DB encryption (ADR-0003 revision).
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.kotlinx.collections.immutable)
    ksp(libs.hilt.compiler)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // Track 2.5: settings/backup tests run on real SQLite like the
    // core:database suite (JournalRepositoryTest precedent).
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(project(":core:backup"))

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlin.test.junit)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
