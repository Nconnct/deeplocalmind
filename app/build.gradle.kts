import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.localmind"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.localmind"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "2.0"
        // Phones are arm64; dropping other ABIs keeps the APK smaller.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            // Minify stays off on purpose: the inference libraries use JNI/reflection.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }

    packaging {
        jniLibs {
            // Several inference libraries ship the same C++ runtime.
            pickFirsts += "**/libc++_shared.so"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // LiteRT-LM may be built with a newer Kotlin than this project.
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Engine 1: MediaPipe, runs .task models
    implementation("com.google.mediapipe:tasks-genai:0.10.27")
    // Engine 2: LiteRT-LM, runs .litertlm models
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0")
    // Engine 3: llama.cpp, runs .gguf models
    implementation("io.github.ljcamargo:llamacpp-kotlin:0.4.0")
}
