rootProject.name = "BipPlay"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // NewPipeExtractor and its nanojson dependency are published on JitPack
        maven(url = "https://jitpack.io")
    }
}

include(":core")   // shared: engines, player, sync, likes, "For you", common screens
include(":app")    // BipPlay for phones
include(":tv")     // BipPlay TV for Fire TV / Android TV
include(":healthcheck")
