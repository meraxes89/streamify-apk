import java.util.Properties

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

android {
    val abis = arrayOf("armeabi-v7a", "arm64-v8a", "x86_64")

    namespace = "com.maxrave.simpmusic"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.streamify.app"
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
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Allow Tier 1 emulation (_ci-emulator.yml) to target ciMinified while
        // keeping debug as the default for connectedDebugAndroidTest (nightly).
        testBuildType = providers.gradleProperty("ciTestBuildType").getOrElse("debug")
        // CI crash-gate flags (Trap 1): default false everywhere; the ciMinified
        // buildType below flips them true so minified code fails fast in emulation.
        buildConfigField("Boolean", "CI_FAIL_FAST", "false")
        buildConfigField("Boolean", "CI_OFFLINE_SEED", "false")
        buildConfigField("Boolean", "CI_STRICT_MODE_DEATH", "false")

        // Scope debug builds to a single ABI (arm64-v8a) to avoid stripping native .so
        // symbols for 3 ABIs on every PR debug APK; release, ciMinified, bundle, and
        // instrumented test tasks keep all configured ABIs. Override with -PdebugAbi=all.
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
                abiFilters.add("x86_64")
                abiFilters.add("armeabi-v7a")
                abiFilters.add("arm64-v8a")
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

    bundle {
        language {
            enableSplit = false
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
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
                storeFile = file("debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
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
            isMinifyEnabled = false
            // KMP-consumed Android libraries (:media3, :media3-ui, :cast, :cast-empty)
            // publish a single unminified release variant to avoid dual Debug+Release builds.
            matchingFallbacks += listOf("release")
            signingConfig = signingConfigs.getByName("debug")
        }
        // Tier 1 gate (see S23): release-identical R8/shrink/splits,
        // debug-signed and debuggable so it can be instrumented on an emulator.
        // Never shipped: assembleCiMinified is CI-only.
        create("ciMinified") {
            initWith(getByName("release"))
            // Library subprojects only declare debug/release buildTypes.
            matchingFallbacks += listOf("release")
            // CI-only keep (see proguard-ciMinified-rules.pro): the separately
            // minified test APK references kotlin-stdlib by original name
            // (androidx.test TestDirCalculator -> kotlin.LazyKt) and dies with
            // NoClassDefFoundError if the app APK obfuscates kotlin.** away.
            // Release keeps its own rules untouched.
            proguardFiles("proguard-ciMinified-rules.pro")
            testProguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "proguard-ciMinified-rules.pro",
            )
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("Boolean", "CI_FAIL_FAST", "true")
            buildConfigField("Boolean", "CI_OFFLINE_SEED", "true")
            // Tier 2 nightly only (-PciStrictModeDeath=true): escalate StrictMode
            // violations from penaltyLog to penaltyDeath on the minified APK.
            val strictDeath = providers.gradleProperty("ciStrictModeDeath").getOrElse("false") == "true"
            buildConfigField("Boolean", "CI_STRICT_MODE_DEATH", strictDeath.toString())
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    // enable view binding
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
            // kuromoji ships the SAME META-INF/CONTRIBUTORS.md and META-INF/LICENSE.md in both
            // kuromoji-ipadic and the kuromoji-core it depends on, and mergeDebugJavaResource
            // refuses to pick between two files at one path. Excluded by pattern rather than by
            // name: dropping only CONTRIBUTORS.md moves the failure to LICENSE.md on the next
            // build. Nothing here is code — these are documentation files.
            excludes += "META-INF/*.md"
            // kuromoji's ipadic dictionary is ~13 MB of .bin resources — the whole reason the APK
            // grew by 14.4 MB. Android fetches the same eight files on demand instead (see
            // KuromojiDictionary in lyricsService androidMain), so the classpath copies are
            // dropped here. Desktop is untouched: its jars keep the resources and kuromoji's
            // default classpath resolver keeps working there.
            excludes += "com/atilika/kuromoji/ipadic/*.bin"
            // R8 strips unused BouncyCastle Picnic classes from DEX, but Java classpath resources
            // are untouched by the resource shrinker, leaving unreferenced lowmcL*.bin.properties.
            excludes += "org/bouncycastle/pqc/legacy/picnic/**"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    lint {
        // Crash-only gate (Trap 6): fatal solely for crash-causing checks;
        // everything else stays warning-level. Pre-existing findings are
        // suppressed by lint-baseline.xml — populate it after the first
        // Tier 1 lint report with:
        //   ./gradlew :androidApp:updateLintCiMinifiedBaseline
        // then drop `continue-on-error` from the Tier 1 lint step.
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
}

dependencies {
    coreLibraryDesugaring(libs.desugaring)
    val debugImplementation = "debugImplementation"
    debugImplementation(libs.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.core.splashscreen)

    // Custom Activity On Crash
    implementation(libs.customactivityoncrash)

    // Easy Permissions
    implementation(libs.easypermissions)

    // Legacy Support
    implementation(libs.legacy.support.v4)
    // Coroutines
    implementation(libs.coroutines.android)

    // Glance
    implementation(libs.glance)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)

    implementation(projects.composeApp)
    implementation(projects.data)
    // Direct (not transitive via composeApp) so SimpMusicApplication can wire the
    // debug-only Kermit LogcatWriter; same artifact composeApp already depends on.
    implementation(libs.kermit.logging)

    if (isFullBuild) {
        implementation(projects.crashlytics)
    } else {
        implementation(projects.crashlyticsEmpty)
    }

    // #632 connected smoke matrix: the launch/tab-navigation instrumented
    // test in src/androidTest/ runs on the nightly API-34 x86_64 emulator
    // (connectedDebugAndroidTest in nightly-deep-matrix.yml).
    testImplementation(libs.junit)
    "androidTestImplementation"(libs.androidx.junit)
    "androidTestImplementation"(libs.espresso.core)
    // Tier 1/2 emulator seed fixture (androidTest/.../tier1/Tier1Seed.kt) seeds
    // Room rows and DataStore directly; room-runtime/datetime are in the app
    // APK at runtime but only `implementation`-scoped in :data/:domain, so the
    // test source set needs them on its own compile classpath. Test-only.
    "androidTestImplementation"(libs.room.runtime)
    "androidTestImplementation"(libs.kotlinx.datetime)
}

sentry {
    org.set("streamify-l3")
    projectName.set("android")
    ignoredFlavors.set(setOf("foss"))
    ignoredBuildTypes.set(setOf("debug"))
    autoInstallation.enabled = false
    if (isFullBuild) {
        val token =
            providers.environmentVariable("SENTRY_AUTH_TOKEN").orNull?.takeIf { it.isNotBlank() }
                ?: try {
                    println("Full build detected, enabling Sentry Auth Token")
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
        tracingInstrumentation.enabled.set(false)
    } else {
        includeProguardMapping.set(false)
        autoUploadProguardMapping.set(false)
        uploadNativeSymbols.set(false)
        includeDependenciesReport.set(false)
        includeSourceContext.set(false)
        includeNativeSources.set(false)
        // FOSS ships no Sentry SDK: injected AppStartMetrics calls crash it at launch.
        tracingInstrumentation.enabled.set(false)
    }
    telemetry.set(false)
}

if (!isFullBuild) {
    abstract class CleanSentryMetaTask : DefaultTask() {
        @get:InputFiles
        abstract val assetDirectories: ConfigurableFileCollection

        @get:Internal
        abstract val buildDirectory: DirectoryProperty

        @TaskAction
        fun execute() {
            assetDirectories.forEach { assetDir ->
                val sentryFile = File(assetDir, "sentry-debug-meta.properties")
                if (sentryFile.exists()) {
                    sentryFile.delete()
                    println("Deleted: ${sentryFile.absolutePath}")
                }
            }

            val dirName = "release/mergeReleaseAssets"
            val injectDirName = "release/injectSentryDebugMetaPropertiesIntoAssetsRelease"
            println("Cleaning Sentry meta files in build directories")
            println("Build directory: ${buildDirectory.asFile.get().absolutePath}")

            val buildAssetsDir = File(buildDirectory.asFile.get(), "intermediates/assets/$dirName")
            println("Checking directory buildAssetsDir: ${buildAssetsDir.absolutePath}")
            val sentryFile = File(buildAssetsDir, "sentry-debug-meta.properties")
            if (sentryFile.exists()) {
                sentryFile.delete()
                println("Deleted: ${sentryFile.absolutePath}")
            }

            val injectBuildAssetsDir = File(buildDirectory.asFile.get(), "intermediates/assets/$injectDirName")
            println("Checking directory injectBuildAssetsDir: ${injectBuildAssetsDir.absolutePath}")
            val injectSentryFile = File(injectBuildAssetsDir, "sentry-debug-meta.properties")
            if (injectSentryFile.exists()) {
                injectSentryFile.delete()
                println("Deleted: ${injectSentryFile.absolutePath}")
                val sentryFile = File(injectBuildAssetsDir, "sentry-debug-meta.properties")
                sentryFile.writeText("")
                println("✓ Overwritten: ${sentryFile.absolutePath}")
            }
        }
    }

    val cleanSentryMetaTask =
        tasks.register<CleanSentryMetaTask>("cleanSentryMetaForRelease") {
            assetDirectories.from(android.sourceSets.flatMap { it.assets.directories })
            buildDirectory.set(layout.buildDirectory)
        }
    // Lazy on purpose: whenTaskAdded creates every task as it is registered, and AGP 9.5.0's
    // Compose Preview task throws while it is created unless unit tests include Android resources.
    tasks.named { it.contains("injectSentryDebugMetaPropertiesIntoAssetsRelease") }.configureEach {
        finalizedBy(cleanSentryMetaTask)
    }
}