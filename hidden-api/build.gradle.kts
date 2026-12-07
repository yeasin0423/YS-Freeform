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
    compileOnly("dev.rikka.tools.refine:annotation:4.3.0")
}
