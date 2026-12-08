// Top-level build file where you can add configuration options common to all sub-projects/modules.
@Suppress("DSL_SCOPE_VIOLATION") // TODO: Remove once KTIJ-19369 is fixed
plugins {
    alias(libs.plugins.com.android.application) apply false
    alias(libs.plugins.org.jetbrains.kotlin.android) apply false
    alias(libs.plugins.com.android.library) apply false
    alias(libs.plugins.hiddenApiRefine) apply false
    alias(libs.plugins.ksp) apply false
}
subprojects {
    plugins.withType(com.android.build.gradle.api.AndroidBasePlugin::class.java) {
        extensions.configure(com.android.build.api.dsl.CommonExtension::class.java) {
            // AGP 8.1.1 defaults to build-tools 33.0.1. Pin the version the CI
            // installs so AGP uses its direct SDK loader instead of falling back
            // to the slower full-SDK scan.
            buildToolsVersion = "34.0.0"
        }
    }
}
check(true) // Needed to make the Suppress annotation work for the plugins block