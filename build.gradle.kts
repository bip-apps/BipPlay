buildscript {
    dependencies {
        // AGP 9 has Kotlin built in; this pins the Kotlin version it uses.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// The shared version (VERSION file + build number) for :app and :tv.
apply(from = "gradle/bipplay-version.gradle.kts")
