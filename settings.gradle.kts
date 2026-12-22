pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven {
            setUrl("https://jitpack.io")
            content {
                includeGroupByRegex("com\\.github\\..*")
            }
        }
        maven("https://jogamp.org/deployment/maven") {
            content {
                includeGroupByRegex("org\\.jogamp\\..*")
            }
        }
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "io.sentry.android.gradle") {
                useModule("io.sentry:sentry-android-gradle-plugin:${requested.version}")
            } else if (requested.id.id == "app.cash.sqldelight") {
                useModule("app.cash.sqldelight:gradle-plugin:${requested.version}")
            }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroupByRegex("com\\.github\\..*")
            }
        }
        maven("https://jogamp.org/deployment/maven") {
            content {
                includeGroupByRegex("org\\.jogamp\\..*")
            }
        }
        maven(url = "https://raw.githubusercontent.com/bravepipeproject/maven-repo/master/repository") {
            content {
                includeGroup("com.github.TeamNewPipe")
                includeGroup("com.github.bravepipeproject")
                includeGroup("com.github.evermind-zz")
            }
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// Core modules live in the `core` git submodule INSIDE this repo.
val coreDir = File(rootDir, "core")
val serviceDir = File(rootDir, "core/service")
val mediaDir = File(rootDir, "core/media")

rootProject.name = "Streamify"
include(
    ":androidApp",
    ":vivoAndroidApp",
    ":composeApp",
    ":desktopApp",
    ":common",
    ":data",
    ":domain",
    ":ktorExt",
    ":kotlinYtmusicScraper",
    ":spotify",
    ":aiService",
    ":autoEqService",
    ":lyricsService",
    ":media-jvm",
    ":media-jvm-ui",
    ":media3",
    ":media3-ui",
    ":crashlytics",
    ":crashlytics-empty",
    ":cast",
    ":cast-empty",
    ":lastfm",
    ":lastfm-empty",
    ":kizzy",
    ":discord",
    ":listenTogether",
    ":loginSync",
    ":room-wasm-stub",
)

// core modules
project(":common").projectDir = File(coreDir, "common")
project(":data").projectDir = File(coreDir, "data")
project(":domain").projectDir = File(coreDir, "domain")
project(":room-wasm-stub").projectDir = File(rootDir, "room-wasm-stub")

// service modules
project(":ktorExt").projectDir = File(serviceDir, "ktorExt")
project(":aiService").projectDir = File(serviceDir, "aiService")
project(":autoEqService").projectDir = File(serviceDir, "autoEqService")
project(":lyricsService").projectDir = File(serviceDir, "lyricsService")
project(":kotlinYtmusicScraper").projectDir = File(serviceDir, "kotlinYtmusicScraper")
project(":spotify").projectDir = File(serviceDir, "spotify")
project(":kizzy").projectDir = File(serviceDir, "kizzy")
project(":discord").projectDir = File(serviceDir, "discord")
project(":listenTogether").projectDir = File(serviceDir, "listenTogether")
project(":loginSync").projectDir = File(serviceDir, "loginSync")

// media modules
project(":media-jvm").projectDir = File(mediaDir, "media-jvm")
project(":media-jvm-ui").projectDir = File(mediaDir, "media-jvm-ui")
project(":media3").projectDir = File(mediaDir, "media3")
project(":media3-ui").projectDir = File(mediaDir, "media3-ui")

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

// =========================================================================
// STREAMIFY EXTENSION SUITE (Non-invasive downstream modules)
// =========================================================================
val streamifyDir = File(rootDir, "streamify-modules")
if (streamifyDir.exists()) {
    include(
        ":streamify-media-hal",
        ":streamify-lyrics-slyr",
        ":streamify-supabase",
        ":streamify-ffmpeg-compat-shim",
        ":streamify-modules:streamify-graphics",
        ":streamify-amazon-catalog",
        ":streamify-home-brain",
        ":streamify-blend",
        ":streamify-navigation",
        ":streamify-motion",
        ":streamify-notifications",
        ":streamify-sdui-contract",
        ":streamify-sdui-core",
        ":streamify-sdui-compose",
        ":streamify-search-core",
        ":streamify-vault-storage",
        ":streamify-vault-ui",
        ":streamify-playback-contract",
        ":streamify-continuity",
    )
    project(":streamify-media-hal").projectDir = File(streamifyDir, "media-hal")
    project(":streamify-lyrics-slyr").projectDir = File(streamifyDir, "lyrics-slyr")
    project(":streamify-supabase").projectDir = File(streamifyDir, "supabase")
    project(":streamify-ffmpeg-compat-shim").projectDir = File(streamifyDir, "ffmpeg-compat-shim")
    // Sovereign GPU Engine (docs/gpu/): nested Gradle path so the CI task
    // selectors in docs/gpu/CI_TESTING_SPEC.md resolve as documented.
    project(":streamify-modules:streamify-graphics").projectDir = File(streamifyDir, "streamify-graphics")
    project(":streamify-amazon-catalog").projectDir = File(streamifyDir, "amazon-catalog")
    project(":streamify-home-brain").projectDir = File(streamifyDir, "home-brain")
    project(":streamify-blend").projectDir = File(streamifyDir, "blend")
    project(":streamify-navigation").projectDir = File(streamifyDir, "navigation")
    project(":streamify-motion").projectDir = File(streamifyDir, "motion")
    project(":streamify-notifications").projectDir = File(streamifyDir, "notifications")
    project(":streamify-sdui-contract").projectDir = File(streamifyDir, "sdui-contract")
    project(":streamify-sdui-core").projectDir = File(streamifyDir, "sdui-core")
    project(":streamify-sdui-compose").projectDir = File(streamifyDir, "sdui-compose")
    project(":streamify-search-core").projectDir = File(streamifyDir, "search-core")
    project(":streamify-vault-storage").projectDir = File(streamifyDir, "vault-storage")
    project(":streamify-vault-ui").projectDir = File(streamifyDir, "vault-ui")
    project(":streamify-playback-contract").projectDir = File(streamifyDir, "playback-contract")
    project(":streamify-continuity").projectDir = File(streamifyDir, "continuity")
}
val sduiStudioDir = File(rootDir, "tools/sdui-studio")
if (sduiStudioDir.exists()) {
    include(":tools-sdui-studio")
    project(":tools-sdui-studio").projectDir = sduiStudioDir
}