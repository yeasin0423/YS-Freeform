plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.hiddenApiRefine)
    alias(libs.plugins.kotlinAndroid)
}

android {
    namespace = "com.ys.freeform.server"

    defaultConfig {
        multiDexEnabled = false
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    packaging {
        jniLibs {
            keepDebugSymbols += "**/libzygisk_loader.so"
        }
    }

    buildFeatures {
        aidl = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

dependencies {
    implementation("com.github.vova7878.ZygoteLoader:runtime:v1.1.0")
    implementation(libs.gson)
    implementation(project(":service"))
    implementation(libs.hiddenapirefineruntime)
    compileOnly(project(":hidden-api"))
}
