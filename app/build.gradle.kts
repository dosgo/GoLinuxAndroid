import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

android {
    namespace = "com.dosgo.golinux"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.dosgo.golinux"
        minSdk = 30
        targetSdk = 35
        versionCode = 12
        versionName = "0.12-gvx-ebpf"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Built by scripts/build-aar.sh (gomobile bind ... -o app/libs/golinux.aar ./mobile)
    implementation(files("libs/golinux.aar"))
    // Official gfire-sigs/gvx Android SDK (librungvx.so + dev.gfire.gvx.Gvx)
    implementation(files("libs/gvx-android.aar"))
    implementation(project(":terminal-view"))
    implementation(project(":terminal-emulator"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
