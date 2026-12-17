// core:database — SQLDelight schema v0.2 (DATABASE_SCHEMA.md), queries and
// the repository implementations. The generated code is JVM-target Kotlin
// (consumable by the Android app; the android driver wiring lands with the
// app integration in Track 2 — tests run on the JDBC sqlite driver).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

sqldelight {
    databases {
        create("RichyRichDatabase") {
            packageName.set("io.github.helloadityadev.richyrich.core.database")
            dialect(libs.sqldelight.sqlite.dialect)
            // The journal is append-only: v0.2 is schema version 1; every
            // future change ships a forward .sqm migration, verified by the
            // verifyMigrations task and the migration fixture tests.
            verifyMigrations.set(true)
        }
    }
}

dependencies {
    implementation(libs.sqldelight.runtime)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.sqldelight.sqlite.driver)
}

tasks.test {
    useJUnit()
    testLogging {
        events("failed")
    }
}
