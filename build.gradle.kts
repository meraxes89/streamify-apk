import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.parcelize) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.aboutlibraries) apply false
    alias(libs.plugins.aboutlibraries.multiplatform) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.sentry.gradle) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.jetbrains.kotlin.jvm) apply false
    alias(libs.plugins.build.config) apply false
    alias(libs.plugins.osdetector) apply false
    alias(libs.plugins.conveyor) apply false
    alias(libs.plugins.compose.hotReload) apply false
    alias(libs.plugins.sqldelight) apply false
}

tasks.register<Delete>("Clean") {
    delete(rootProject.layout.buildDirectory)
}

subprojects {
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            if (project.findProperty("enableComposeCompilerReports") == "true") {
                arrayOf("reports", "metrics").forEach {
                    freeCompilerArgs.addAll(
                        listOf(
                            "-P",
                            "plugin:androidx.compose.compiler.plugins.kotlin:${it}Destination=${layout.buildDirectory.asFile.get().absolutePath}/compose_metrics",
                        ),
                    )
                }
            }
        }
    }

    // Workaround for the Gradle 9 scheduler deadlock (getsentry/sentry-android-gradle-plugin#1129):
    // the Sentry plugin registers generateSentryProguardUuid<Variant> as a finalizer of
    // merge<Variant>ComposeMapping, and that task also sits in the APK-listing finalizer chain
    // (via injectSentryDebugMetaPropertiesIntoAssets<Variant>), which deadlocks Gradle 9's
    // composite finalizer groups ("Unable to make progress running work"). Strip ONLY the Sentry
    // UUID finalizer (keep any future finalizers) and restore the ordering with mustRunAfter;
    // uploadSentryProguardMappings<Variant> already depends on both tasks. Delete this block once
    // upstream ships its fix (their #1512). No-op in modules without the Sentry plugin.
    afterEvaluate { subproject ->
        subproject.tasks
            .matching { it.name.startsWith("merge") && it.name.endsWith("ComposeMapping") }
            .configureEach { mergeTask ->
                val keep =
                    mergeTask.finalizedBy
                        .getDependencies(mergeTask)
                        .filterNot { it.name.startsWith("generateSentryProguardUuid") }
                mergeTask.setFinalizedBy(keep)
            }
        subproject.tasks
            .matching { it.name.startsWith("generateSentryProguardUuid") }
            .configureEach { uuidTask ->
                uuidTask.mustRunAfter(
                    "merge${uuidTask.name.removePrefix("generateSentryProguardUuid")}ComposeMapping",
                )
            }
    }

    // PipePipe and Brave both depend on com.github.TeamNewPipe:nanojson with different commit
    // hashes. Gradle's default resolver picks PipePipe's older 1d9e1aea... commit which lacks
    // JsonArray.streamAsJsonObjects(), causing NoSuchMethodError when Brave's fallback runs at
    // runtime. Force the latest upstream commit (newer than both libs ship) across every module
    // so the merged APK/JAR carries a nanojson with the API both extractors expect.
    configurations.all {
        resolutionStrategy {
            force("com.github.TeamNewPipe:nanojson:c7a6c1c08d16b6d5ecded34758e6415e07be2166")

            // Substitute heavy ffmpeg-kit-audio native binary with our lightweight MediaMuxer shim
            dependencySubstitution {
                substitute(module("io.github.maxrave-dev:ffmpeg-kit-audio"))
                    .using(project(":streamify-ffmpeg-compat-shim"))
                    .because("Replace 24.4MB native FFmpeg binary with native Android MediaMuxer while preserving upstream API compatibility")
            }

            // Kotaml retains Kaml's com.charleskorn.kaml package. Different Maven coordinates
            // otherwise let both copies reach DEX. Align root and platform-specific modules.
            eachDependency {
                if (requested.group == "com.charleskorn.kaml" &&
                    (requested.name == "kaml" || requested.name.startsWith("kaml-"))
                ) {
                    useTarget("io.heapy.kotaml:${requested.name.replaceFirst("kaml", "kotaml")}:${libs.versions.kotaml.get()}")
                    because("Kotaml and Kaml provide the same classes; use one YAML implementation")
                }
            }
        }
    }
}
