@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import java.time.Duration

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    android {
        namespace = "com.streamify.supabase"
        compileSdk = 37
        minSdk = 26
        // #622: opt in to host (JVM) unit tests for the android target, mirroring the
        // composeApp wiring from #615 and the media-hal wiring from #619, so the
        // commonTest suite below gates the Android lane
        // (:streamify-supabase:testAndroidHostTest) as well as the desktop lane's
        // :streamify-supabase:jvmTest.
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
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
                implementation(libs.koin.core)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.client.websockets)
                implementation(libs.ktor.serialization.kotlinx.json)
            }
        }
        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
                implementation("io.ktor:ktor-client-mock:${libs.versions.ktor.get()}")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.android.get()}")
            }
        }
        androidMain {
            dependencies {
                implementation(libs.ktor.client.cio)
                implementation("androidx.browser:browser:1.8.0")
                implementation("androidx.credentials:credentials:1.2.2")
                implementation("androidx.credentials:credentials-play-services-auth:1.2.2")
                implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
            }
        }
        jvmMain {
            dependencies {
                implementation(libs.ktor.client.cio)
            }
        }
        wasmJsMain {
            dependencies {
                implementation(libs.ktor.client.js)
                implementation("org.jetbrains.kotlinx:kotlinx-browser:0.5.0")
            }
        }
        iosMain {
            dependencies {
                implementation(libs.ktor.client.darwin)
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    timeout.set(Duration.ofMinutes(15))
    testLogging {
        events("started", "passed", "failed", "skipped")
    }
}
// ci-status-refresh
