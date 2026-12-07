import org.gradle.api.tasks.compile.JavaCompile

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

tasks.withType<JavaCompile>().configureEach {
    // The Refine annotation processor reports an old supported source version.
    options.compilerArgs.add("-nowarn")
}
