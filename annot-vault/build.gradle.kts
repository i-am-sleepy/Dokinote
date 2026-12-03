import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Vault files for the annotation track (sidecar JSON, companion notes). Pure Kotlin/JVM. Added by track/pdf-notes.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(project(":annot-model"))
    testImplementation(libs.kotlin.test)
}

tasks.test {
    useJUnit()
}
