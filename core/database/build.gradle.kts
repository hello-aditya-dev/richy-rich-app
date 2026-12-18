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
    implementation(project(":core:domain"))
    implementation(libs.sqldelight.runtime)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.sqldelight.sqlite.driver)
    // Track 2.3 spike: Argon2id measurements (ADR-0003); the provider is
    // also the production KDF dependency for the backup container (2.4).
    implementation(libs.bouncycastle)
}

tasks.test {
    useJUnit()
    testLogging {
        events("failed")
    }
    // MigrationBaselineTest compares the committed <version>.db baseline
    // against a freshly generated schema.
    systemProperty(
        "rr.schema.baseline",
        layout.projectDirectory
            .file("src/main/sqldelight/1.db")
            .asFile.absolutePath,
    )
}

// SQLDelight 2.4.1 registers no schema-snapshot generator, but
// verifyMigrations requires a committed `<version>.db` baseline in the
// sqldelight source folder. This task produces it from SQLDelight's own
// generated Schema object — run it whenever the schema advances and commit
// the result together with the new `.sqm` migration.
tasks.register<JavaExec>("generateSchemaSnapshot") {
    group = "sqldelight"
    description = "Writes the current schema as <version>.db into src/main/sqldelight (the verifyMigrations baseline)."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.helloadityadev.richyrich.core.database.GenerateSchemaSnapshotKt")
    args(
        layout.projectDirectory
            .dir("src/main/sqldelight")
            .asFile.absolutePath,
    )
    dependsOn(tasks.named("compileTestKotlin"))
}
