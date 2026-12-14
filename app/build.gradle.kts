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
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2"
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

    androidResources {
        noCompress += listOf("img", "vmlinuz-virt")
    }

    packaging {
        jniLibs {
            // QEMU is an ELF executable packaged as libqemu-system-aarch64.so;
            // it must be extracted to nativeLibraryDir so ProcessBuilder can exec it.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Built by scripts/build-aar.sh (gomobile bind ... -o app/libs/golinux.aar ./mobile)
    implementation(files("libs/golinux.aar"))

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
