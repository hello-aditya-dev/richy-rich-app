// Root build: version catalog + plugin declarations only; per-module build
// files stay explicit and reviewable (convention plugins arrive when the
// module count justifies them — planned with Track 2).
//
// AGP 9 provides built-in Kotlin for Android modules; the KGP version
// pinned here (via kotlin.jvm, apply false) is the version built-in Kotlin
// adopts, so the whole repository compiles with one Kotlin version.
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
}
