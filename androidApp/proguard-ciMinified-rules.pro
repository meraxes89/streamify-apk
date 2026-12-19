# CI-only: applied solely to the ciMinified build type (see
# androidApp/build.gradle.kts), never to the shipped release build.
#
# The separately-minified androidTest APK's library code (e.g.
# androidx.test.platform.io.TestDirCalculator in AndroidJUnitRunner.onCreate)
# references kotlin-stdlib classes such as kotlin.LazyKt by their original
# names, expecting the app APK on the instrumentation DexPathList to provide
# them. App-side R8 obfuscates/shrinks kotlin.** away, so the test process
# dies before any test runs with NoClassDefFoundError: kotlin.LazyKt.
# Keeping kotlin.** unobfuscated in ciMinified only lets those references
# resolve while R8 shrinking/optimization still runs; release is untouched.
-keep class kotlin.** { *; }
