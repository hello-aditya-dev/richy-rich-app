// Root build: version catalog + plugin declarations only; per-module build
// files stay explicit and reviewable (convention plugins arrive when the
// module count justifies them — planned with Track 2).
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}
