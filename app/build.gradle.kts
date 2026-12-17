// app — the navigation shell (APPLICATION_STRUCTURE.md). For Track 0 this
// carries the Compose ledger-scrolling prototype (backlog 0.2); navigation,
// DI wiring and build variants arrive with Track 2.1.
//
// Kotlin comes from AGP 9's built-in Kotlin support (the KGP version is the
// one pinned at the root build). Option A (no INTERNET permission) applies
// from the first commit: this module never declares network permissions and
// CI audits the merged manifest.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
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

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)

    testImplementation(libs.kotlin.test.junit)
}
