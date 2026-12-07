plugins {
    id("com.android.library")
}

android {
    namespace = "com.ys.freeform.hiddenapi"
    compileSdk = 34
    defaultConfig {
        minSdk = 27
    }
}

dependencies {
    annotationProcessor(libs.hiddenapirefineannotationprocessor)
    compileOnly(libs.hiddenapirefineannotation)
}
