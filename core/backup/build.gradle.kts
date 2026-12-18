// core:backup — the RICHY-BACKUP v1 container (BACKUP_AND_RESTORATION.md § 1):
// versioned plaintext header (KDF parameters, key_check, counts), Argon2id
// passphrase key derivation, AES-256-GCM payload, SHA-256 payload hash +
// GCM trailer. PURE KOTLIN: no Android dependencies — the container is
// testable on the JVM exactly like the accounting engine; the Android side
// (file pickers, scheduling) lives in feature:settings later.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    // Java 17 bytecode: dexable by every modern D8, so the pure module jar
    // stays consumable by the Android app from the first integration.
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(project(":core:domain"))
    // The integrity self-check reads the REAL SQLDelight queries
    // (integrity.sq) over the same database the app holds.
    api(project(":core:database"))
    api(libs.sqldelight.runtime)
    // Bouncy Castle: Argon2id (SECURITY_ARCHITECTURE.md § 3 "standard
    // Argon2id implementation"; no custom cryptography). Pinned version in
    // the catalog; also used by the encryption spike harness (ADR-0003).
    api(libs.bouncycastle)
    api(libs.kotlinx.serialization.json)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.sqldelight.sqlite.driver)
}

tasks.test {
    useJUnit()
    testLogging {
        events("failed")
    }
}
