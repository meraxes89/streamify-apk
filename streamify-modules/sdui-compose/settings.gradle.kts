// Standalone settings for the isolated `:streamify-sdui-compose` build.
//
// Pre-integration (this module is not yet wired into the root
// settings.gradle.kts), this file lets the module build and test in
// complete isolation:
//
//     cd streamify-modules/sdui-compose && ../../gradlew jvmTest
//
// It reuses the repository's version catalog so dependency versions stay
// locked to gradle/libs.versions.toml, and mirrors the root build's project
// paths for the sdui modules so dependency declarations in build.gradle.kts
// are identical in standalone and integrated contexts.

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from(files("../../gradle/libs.versions.toml"))
        }
    }
}

include(":streamify-sdui-contract")
project(":streamify-sdui-contract").projectDir = File(rootDir, "../sdui-contract")
include(":streamify-sdui-core")
project(":streamify-sdui-core").projectDir = File(rootDir, "../sdui-core")

rootProject.name = "sdui-compose"
