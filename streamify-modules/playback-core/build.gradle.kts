@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

kotlin {
    android {
        namespace = "com.streamify.playback.core"
        compileSdk = 37
        minSdk = 26
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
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
                // #663 Phase 2: PlaybackEngineActor (the shipped single-actor
                // runtime) needs kotlinx-coroutines in commonMain. The module
                // otherwise stays pure Kotlin with zero Android / ExoPlayer /
                // core/ references; the reducer itself remains dependency-free.
                implementation(libs.kotlinx.coroutines.core)
                // #649: the Phase 0 frozen contract (EpochId, SlotId, SlotRole,
                // AudioOutputLease, StreamLease, StreamPlanEvent, PlaybackDomainEvent).
                api(project(":streamify-playback-contract"))
            }
        }
        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}
