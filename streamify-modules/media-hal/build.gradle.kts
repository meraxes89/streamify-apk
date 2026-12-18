@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

kotlin {
    android {
        namespace = "com.streamify.media.hal"
        compileSdk = 37
        minSdk = 26
        // #619: opt in to host (JVM) unit tests for the android target, mirroring
        // the composeApp wiring from #615, so the commonTest suite below gates
        // the Android lane (:streamify-media-hal:testAndroidHostTest) as well as
        // the desktop lane's :streamify-media-hal:jvmTest.
        withHostTest { }
    }
    jvm()
    wasmJs {
        browser()
    }
    listOf(
        iosArm64(),
        iosSimulatorArm64()
    )

    sourceSets {
        commonMain {
            dependencies {
                implementation(libs.kotlin.stdlib)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.koin.core)
            }
        }
        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.android.get()}")
            }
        }
        androidMain {
            dependencies {
                implementation(libs.media3.common)
                implementation(libs.media3.exoplayer)
            }
        }
    }
}
// ci-status-refresh
