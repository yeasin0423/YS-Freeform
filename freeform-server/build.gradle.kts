import com.github.kr328.gradle.zygote.ZygoteLoader

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.zygoteLoader)
    alias(libs.plugins.hiddenApiRefine)
    alias(libs.plugins.kotlinAndroid)
}

android {
    namespace = "com.ys.freeform.server"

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
    implementation(libs.magic.library)
    implementation(libs.gson)
    implementation(projects.service)
    implementation(libs.hiddenapirefineruntime)
    compileOnly(projects.hiddenApi)
}

zygote {
    val moduleId = "ys-freeform"
    val moduleName = "YS-Freeform"
    val moduleDescription = "Standalone YS-Freeform system-server integration"
    val moduleAuthor = "YS-Freeform contributors"
    val moduleEntrypoint = "com.ys.freeform.server.ZygoteMain"

    packages(ZygoteLoader.PACKAGE_SYSTEM_SERVER)

    zygisk {
        id = "zygisk-$moduleId".replace('-', '_')
        name = "Zygisk - $moduleName"
    }

    all {
        author = moduleAuthor
        description = moduleDescription
        entrypoint = moduleEntrypoint
    }
}
