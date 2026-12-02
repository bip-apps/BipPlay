// Code shared by the phone app (:app) and the TV app (:tv): engines, player, downloads,
// sync, likes, interests + "For you", settings and a few common screens.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.bipplay.core"
    compileSdk = 37

    defaultConfig {
        minSdk = 28 // Android 9: Fire OS 7 TVs
    }

    compileOptions {
        // Required by NewPipeExtractor on Android < 13
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = false
    }

    // Plain JVM unit tests (pure functions only, e.g. pairing links and certificate pins).
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar)

    api(libs.newpipe.extractor)
    api(libs.okhttp)
    api(libs.coroutines.android)

    api(libs.androidx.core)
    api(libs.androidx.activity.compose)
    api(libs.androidx.lifecycle.viewmodel.compose)
    api(libs.androidx.lifecycle.runtime.compose)

    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.material3)
    api(libs.compose.material.icons)

    api(libs.media3.exoplayer)
    api(libs.media3.dash)
    api(libs.media3.hls)
    api(libs.media3.session)
    api(libs.media3.ui)

    api(libs.coil.compose)
    api(libs.coil.okhttp)

    // QR codes for connecting another device to the home server (generation only).
    api(libs.zxing.core)

    // Unit tests (same JUnit as the healthcheck module): ./gradlew :core:testReleaseUnitTest
    testImplementation(platform("org.junit:junit-bom:5.14.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // The real org.json for plain JVM tests (android.jar only has stubs): engine rules packs are JSON.
    testImplementation("org.json:json:20240303")
}
