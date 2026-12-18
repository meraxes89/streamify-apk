@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    android {
        namespace = "com.streamify.search"
        compileSdk = 37
        minSdk = 26
        // #625: opt in to host (JVM) unit tests for the android target, mirroring
        // the composeApp (#615) and media-hal (#619) wiring, so the commonTest
        // suite gates the Android lane (:streamify-search-core:testAndroidHostTest)
        // as well as the desktop lane's :streamify-search-core:jvmTest.
        withHostTest { }
    }
    jvm()
    wasmJs {
        browser()
    }
    listOf(
        iosArm64(),
        iosSimulatorArm64(),
    )

    sourceSets {
        commonMain {
            dependencies {
                implementation(libs.kotlin.stdlib)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
            }
        }
        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.android.get()}")
            }
        }
    }
}
// ci-status-refresh
