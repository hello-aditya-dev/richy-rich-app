// core:designsystem — the Richy Rich design system (blueprint §7.3):
// semantic light/dark tokens, typography with tabular financial numerals,
// spacing/shape/motion rules and the RR* component catalogue. Material 3 is
// the FOUNDATION only (D-007) — these tokens are the product's own skin.
//
// TOKEN STATUS: PROPOSAL (per DESIGN_SYSTEM_PLAN.md / OQ-08) — the values
// below are the working proposal set from the S-004 reference audit; they
// ship as the coherent implementation while remaining marked for the
// owner's visual-direction review.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.helloadityadev.richyrich.core.designsystem"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 26
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)

    debugImplementation(libs.compose.ui.tooling) // previews in studio
    testImplementation(libs.kotlin.test.junit)
}
