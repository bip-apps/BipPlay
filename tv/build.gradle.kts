// BipPlay TV: the Fire TV / Android TV app. Shares :core with the phone app.
import java.util.Properties
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.bipplay.tv"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.bipplay.tv"
        minSdk = 28          // Android 9: Fire OS 7 TVs (e.g. Toshiba C350, Fire TV Stick 4K)
        targetSdk = 35
        // Set in VERSION (see gradle/bipplay-version.gradle.kts and CHANGELOG.md); never by hand here.
        versionCode = rootProject.extra["bipBuild"] as Int
        versionName = rootProject.extra["bipVersion"] as String
        manifestPlaceholders["appLabel"] = "BipPlay TV"
    }

    // Your own release key (see README "Signing"). Falls back to the debug key if not configured.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun secret(name: String): String? = System.getenv(name) ?: keystoreProps.getProperty(name)
    val hasReleaseKey = secret("BIPPLAY_KEYSTORE") != null

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(secret("BIPPLAY_KEYSTORE")!!)
                storePassword = secret("BIPPLAY_KEYSTORE_PASSWORD")
                keyAlias = secret("BIPPLAY_KEY_ALIAS")
                keyPassword = secret("BIPPLAY_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-preview"
            // -Pbipplay.debugSuffix=.local builds a side-by-side test copy with a local debug key.
            val localSuffix = project.findProperty("bipplay.debugSuffix") as String?
            applicationIdSuffix = localSuffix ?: ".debug"
            manifestPlaceholders["appLabel"] = if (localSuffix != null) "BipPlay TV Test" else "BipPlay TV"
        }
        release {
            // Kept un-minified so NewPipeExtractor's JavaScript engine (Rhino) is never stripped.
            isMinifyEnabled = false
            signingConfig = if (providers.gradleProperty("bip.publicUnsigned").orNull == "true") null
            else if (hasReleaseKey) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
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
        checkReleaseBuilds = false
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/README.md",
                "META-INF/CHANGES",
                "META-INF/COPYRIGHT",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar)

    // Engines, player, sync, likes, "For you" and shared screens (shared with the phone app).
    implementation(project(":core"))
}
