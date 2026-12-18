@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    android {
        namespace = "com.streamify.vault"
        compileSdk = 37
        minSdk = 26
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
                implementation(libs.kotlinx.datetime)
                implementation(libs.koin.core)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.kotlinx.json)
                implementation(libs.okio)
                implementation(libs.sqldelight.coroutines)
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
            kotlin.srcDir("src/jvmSharedMain/kotlin")
            dependencies {
                implementation(libs.ktor.client.cio)
                implementation(libs.work.runtime.ktx)
                implementation(libs.core.ktx)
                implementation(libs.sqldelight.android.driver)
                implementation(libs.libsodium.bindings)
                implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
            }
        }
        getByName("androidHostTest") {
            kotlin.srcDir("src/jvmSharedTest/kotlin")
            dependencies {
                implementation(libs.sqldelight.sqlite.driver)
            }
        }
        jvmMain {
            kotlin.srcDir("src/jvmSharedMain/kotlin")
            dependencies {
                implementation(libs.ktor.client.cio)
                implementation(libs.sqldelight.sqlite.driver)
                implementation(libs.libsodium.bindings)
            }
        }
        jvmTest {
            kotlin.srcDir("src/jvmSharedTest/kotlin")
        }
        wasmJsMain {
            dependencies {
                implementation(libs.ktor.client.js)
            }
        }
        iosMain {
            dependencies {
                implementation(libs.ktor.client.darwin)
            }
        }
    }
}

sqldelight {
    databases {
        create("VaultDatabase") {
            packageName.set("com.streamify.vault.db")
            dialect(libs.sqldelight.sqlite.dialect)
        }
    }
}
// ci-status-refresh
