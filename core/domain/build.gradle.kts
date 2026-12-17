// core:domain — the accounting heart. PURE KOTLIN: zero Android dependencies
// (APPLICATION_STRUCTURE.md); the E1–E33 worked examples and P01–P12 property
// tests ported from the planning repository's verification harness are this
// module's acceptance suite and must stay green on every commit.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    // Java 17 bytecode: dexable by every modern D8, so the pure domain jar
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
    testImplementation(libs.kotlin.test.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("failed")
        showStandardStreams = true
    }
}
