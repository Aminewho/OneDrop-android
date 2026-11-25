plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.chaquopy)
}

android {
    namespace = "tn.onedropmusic.app"
    // Compose 1.13 asks for API 37.1 to compile against.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "tn.onedropmusic.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            // Phones are arm64 (Android 10+ with 4 GB). Add "x86_64" to run on the emulator.
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    buildFeatures {
        prefab = true
        compose = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug") // until the release key exists
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            pickFirsts += "**/libc++_shared.so"
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.14"
        buildPython("py", "-3.14")
        pip {
            // Same yt-dlp as the desktop helper (OneDrop/tools/version.json).
            install("yt-dlp==2026.10.26")
        }
    }
}

dependencies {
    implementation(libs.onnxruntime.android)
    implementation(libs.oboe)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)

    testImplementation(libs.junit)
}
