// Standalone settings for the isolated `:streamify-sdui-contract` build.
//
// Pre-integration (this module is not yet wired into the root
// settings.gradle.kts), this file lets the module build and test in
// complete isolation:
//
//     cd streamify-modules/sdui-contract && ../../gradlew jvmTest
//
// It reuses the repository's version catalog so dependency versions stay
// locked to gradle/libs.versions.toml. Once the root build includes this
// module, Gradle ignores this file entirely (a nested settings script is
// only read when this directory is the build root) and the module's
// build.gradle.kts keeps working unchanged against the root catalog.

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

rootProject.name = "sdui-contract"
