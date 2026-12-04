// Standalone settings for the isolated `:streamify-sdui-core` build.
//
// Pre-integration (this module is not yet wired into the root
// settings.gradle.kts), this file lets the module build and test in
// complete isolation:
//
//     cd streamify-modules/sdui-core && ../../gradlew jvmTest
//
// It reuses the repository's version catalog so dependency versions stay
// locked to gradle/libs.versions.toml, and mirrors the root build's project
// path for :streamify-sdui-contract so the dependency declaration in
// build.gradle.kts is identical in standalone and integrated contexts.
// Once the root build includes this module, Gradle ignores this file
// entirely (a nested settings script is only read when this directory is
// the build root).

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

rootProject.name = "sdui-core"
