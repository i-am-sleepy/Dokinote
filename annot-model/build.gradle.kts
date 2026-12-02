import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM (no Android, no MuPDF): data model and text logic that must be unit-testable on any JVM.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(libs.kotlin.test)
}

tasks.test { useJUnit() }
