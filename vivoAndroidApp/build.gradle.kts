import java.util.Properties

// SimpMusic for vivo: androidApp's sources, shipped under a package vivo's Origin Island follows.
// vivo's island and music widget only follow apps on vivo's own list of package names, and a normal
// app cannot add itself to that list. This module builds androidApp unchanged under one of the listed
// names. That name must stay in Config.OFFICIAL_PACKAGE_NAMES, and the APK must be signed with our key,
// or the unofficial-build check blocks it. Built with: ./build_and_sign_apk.sh --release --full --vivo
// Everything except the package and the ABI mirrors androidApp/build.gradle.kts: keep the two in step.

val isFullBuild: Boolean =
    try {
        extra["isFullBuild"] == "true"
    } catch (e: Exception) {
        false
    }

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.sentry.gradle)
    alias(libs.plugins.compose.compiler)
}

val androidAppDir = rootProject.file("androidApp")
val abis = arrayOf("arm64-v8a", "armeabi-v7a")

android {
    namespace = "com.maxrave.simpmusic"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.soundcloud.android"
        minSdk = 26
        targetSdk = 36
        versionCode =
            libs.versions.version.code
                .get()
                .toInt()
        versionName =
            libs.versions.version.name
                .get()
        vectorDrawables.useSupportLibrary = true
        multiDexEnabled = true

        @Suppress("UnstableApiUsage")
        androidResources {
            localeFilters +=
                listOf(
                    "en",
                    "vi",
                    "it",
                    "de",
                    "ru",
                    "tr",
                    "fi",
                    "pl",
                    "pt",
                    "fr",
                    "es",
                    "zh-rCN",
                    "id",
                    "in",
                    "ar",
                    "ja",
                    "zh-rTW",
                    "uk",
                    "iw",
                    "az",
                    "hi",
                    "th",
                    "nl",
                    "ko",
                    "ca",
                    "fa",
                    "bg",
                    "sv",
                    "hr",
                )
        }

        // Kept in step with androidApp (CI crash-gate flags, Trap 1).
        buildConfigField("Boolean", "CI_FAIL_FAST", "false")
        buildConfigField("Boolean", "CI_OFFLINE_SEED", "false")
        buildConfigField("Boolean", "CI_STRICT_MODE_DEATH", "false")

        // Kept in step with androidApp: scope debug builds to a single ABI (arm64-v8a);
        // release, ciMinified, bundle, and instrumented test tasks keep all configured ABIs.
        val needsAllAbis =
            gradle.startParameter.taskNames.any {
                it.contains("Release", ignoreCase = true) ||
                    it.contains("ciMinified", ignoreCase = true) ||
                    it.contains("bundle", ignoreCase = true) ||
                    it.contains("AndroidTest", ignoreCase = true)
            }
        val requestedDebugAbi =
            providers
                .gradleProperty("android.injected.build.abi")
                .orElse(providers.gradleProperty("debugAbi"))
                .orElse("arm64-v8a")
                .get()

        ndk {
            if (needsAllAbis || requestedDebugAbi == "all") {
                abiFilters.add("arm64-v8a")
                abiFilters.add("armeabi-v7a")
            } else {
                abiFilters.addAll(
                    requestedDebugAbi
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() },
                )
            }
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = File(androidAppDir, "debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            val keystoreFile = providers.environmentVariable("KEYSTORE_FILE").orNull
            if (keystoreFile != null && file(keystoreFile).exists()) {
                storeFile = file(keystoreFile)
                storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orElse("").get()
                keyAlias = providers.environmentVariable("KEY_ALIAS").orElse("").get()
                keyPassword = providers.environmentVariable("KEY_PASSWORD").orElse("").get()
            } else {
                // Fall back to debug keystore for local / untrusted builds
                storeFile = File(androidAppDir, "debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile(File(androidAppDir, "src/main/AndroidManifest.xml"))
            // androidApp keeps its Kotlin under src/main/java; both sets point there so built-in Kotlin
            // compiles it whichever directory set it reads.
            java.srcDirs(File(androidAppDir, "src/main/java"))
            kotlin.srcDirs(File(androidAppDir, "src/main/java"))
            res.srcDirs(File(androidAppDir, "src/main/res"))
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                File(androidAppDir, "proguard-rules.pro"),
            )
            signingConfig = signingConfigs.getByName("release")
            splits {
                abi {
                    isEnable = true
                    reset()
                    isUniversalApk = true
                    include(*abis)
                }
            }
        }
        debug {
            // No ".dev" suffix: vivo matches the exact package, and a debug build is how this is tried on a vivo phone.
            isMinifyEnabled = false
            // KMP-consumed Android libraries (:media3, :media3-ui, :cast, :cast-empty)
            // publish a single unminified release variant to avoid dual Debug+Release builds.
            matchingFallbacks += listOf("release")
            signingConfig = signingConfigs.getByName("debug")
        }
        // Kept in step with androidApp: Tier 1 CI gate only (assembleRelease parity
        // is checked on ARM; vivo has no x86_64 ABI for emulators).
        create("ciMinified") {
            initWith(getByName("release"))
            // Library subprojects only declare debug/release buildTypes.
            matchingFallbacks += listOf("release")
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("Boolean", "CI_FAIL_FAST", "true")
            buildConfigField("Boolean", "CI_OFFLINE_SEED", "true")
            val strictDeath = providers.gradleProperty("ciStrictModeDeath").getOrElse("false") == "true"
            buildConfigField("Boolean", "CI_STRICT_MODE_DEATH", strictDeath.toString())
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    lint {
        // Kept in step with androidApp (crash-only gate, Trap 6).
        baseline = file("lint-baseline.xml")
        abortOnError = true
        checkReleaseBuilds = false
        fatal +=
            listOf(
                "NewApi",
                "InlinedApi",
                "MissingPermission",
                "ForegroundServiceType",
                "WrongThread",
                "CallSuper",
                "MissingSuperCall",
                "InvalidPackage",
            )
    }
    buildFeatures {
        viewBinding = true
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes +=
            listOf(
                "META-INF/META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/ASL2.0",
                "META-INF/asm-license.txt",
                "META-INF/notice",
                "META-INF/*.kotlin_module",
            )
        resources {
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            // Same reasons as androidApp: kuromoji's duplicate META-INF docs, and its dictionary is
            // downloaded on demand instead of shipped.
            excludes += "META-INF/*.md"
            excludes += "com/atilika/kuromoji/ipadic/*.bin"
            // Same as androidApp: Picnic classes are stripped by R8, so these tables are unreachable.
            excludes += "org/bouncycastle/pqc/legacy/picnic/**"
        }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugaring)
    val debugImplementation = "debugImplementation"
    debugImplementation(libs.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.core.splashscreen)
    implementation(libs.customactivityoncrash)
    implementation(libs.easypermissions)
    implementation(libs.legacy.support.v4)
    implementation(libs.coroutines.android)
    implementation(libs.glance)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)

    implementation(projects.composeApp)
    implementation(projects.data)
    // Same direct dep as androidApp: shared SimpMusicApplication wires the debug LogcatWriter.
    implementation(libs.kermit.logging)

    if (isFullBuild) {
        implementation(projects.crashlytics)
    } else {
        implementation(projects.crashlyticsEmpty)
    }
}

// Only the Full build is shipped for vivo, so androidApp's FOSS-only Sentry meta cleanup is not repeated.
sentry {
    org.set("streamify-l3")
    projectName.set("android")
    ignoredBuildTypes.set(setOf("debug"))
    autoInstallation.enabled = false
    if (isFullBuild) {
        val token =
            providers.environmentVariable("SENTRY_AUTH_TOKEN").orNull?.takeIf { it.isNotBlank() }
                ?: try {
                    val properties = Properties()
                    properties.load(rootProject.file("local.properties").inputStream())
                    properties.getProperty("SENTRY_AUTH_TOKEN")
                } catch (e: Exception) {
                    println("Failed to load SENTRY_AUTH_TOKEN from local.properties: ${e.message}")
                    null
                }
        authToken.set(token ?: "")
        includeProguardMapping.set(true)
        // Pull requests from forks get no secrets: build without uploading instead of failing on a 401.
        autoUploadProguardMapping.set(!token.isNullOrBlank())
    } else {
        includeProguardMapping.set(false)
        autoUploadProguardMapping.set(false)
        uploadNativeSymbols.set(false)
        includeDependenciesReport.set(false)
        includeSourceContext.set(false)
        includeNativeSources.set(false)
    }
    tracingInstrumentation.enabled.set(false)
    telemetry.set(false)
}
