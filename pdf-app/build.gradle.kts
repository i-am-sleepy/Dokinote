import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.dokinote"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.dokinote.pdf"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.0"
        ndk {
            abiFilters += listOf("arm64-v8a")
            // CI smoke test only (x86_64 emulator): ./gradlew :pdf-app:assembleDebug -PextraAbi=x86_64
            (project.findProperty("extraAbi") as String?)?.let { abiFilters += it }
        }
    }

    // PUBLIC dev key (committed on purpose) so every CI build can update the previous install.
    // Never use it for real releases.
    signingConfigs {
        create("dev") {
            storeFile = rootProject.file("dev.keystore")
            storePassword = "android"
            keyAlias = "dokinote-dev"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("dev")
            // Dev APKs are for reading speed tests on the phone: a debuggable app runs Compose much slower.
            isDebuggable = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("dev")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.kotlinx.coroutines.android)
    implementation(project(":annot-model"))
    implementation(project(":annot-vault"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(project(":pdf-engine")) // exposes MuPDF via api()
}
