package com.maxrave.simpmusic.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Verifies Option A for issue #413: non-release Windows CI MSI builds must use
 * a distinct UpgradeCode and numeric packageVersion (producing a distinct
 * jpackage ProductCode) so they install side-by-side with signed release MSIs
 * without triggering Windows Installer error 1638.
 */
class WindowsMsiIdentityTest {
    @Test
    fun releaseAndCiMsiIdentitiesDiffer() {
        val repoRoot = locateRepoRoot()
        val buildGradle = Files.readString(repoRoot.resolve("desktopApp/build.gradle.kts"))
        val versionsToml = Files.readString(repoRoot.resolve("gradle/libs.versions.toml"))
        val ciDesktopWorkflow = Files.readString(repoRoot.resolve(".github/workflows/_ci-desktop.yml"))

        val packageName =
            requireNotNull(
                Regex("""packageName\s*=\s*"([^"]+)"""")
                    .find(buildGradle)
                    ?.groupValues
                    ?.get(1),
            ) { "desktopApp/build.gradle.kts must define packageName" }
        assertEquals("Streamify", packageName)

        val releaseUpgradeUuid =
            Regex("""gradleProperty\("streamify\.windows\.upgradeUuid"\)\s*\.orElse\("([^"]+)"\)""")
                .find(buildGradle)
                ?.groupValues
                ?.get(1)
        assertNotNull(releaseUpgradeUuid, "desktopApp/build.gradle.kts must define default streamify.windows.upgradeUuid")
        assertEquals(RELEASE_UPGRADE_UUID, releaseUpgradeUuid)
        assertTrue(
            buildGradle.contains("""gradleProperty("streamify.windows.packageVersion")"""),
            "desktopApp/build.gradle.kts must read streamify.windows.packageVersion",
        )

        val baseVersion =
            Regex("""(?m)^version-name\s*=\s*"([^"]+)"""")
                .find(versionsToml)
                ?.groupValues
                ?.get(1)
                ?.substringBefore('-')
        val versionCode =
            Regex("""(?m)^version-code\s*=\s*"([^"]+)"""")
                .find(versionsToml)
                ?.groupValues
                ?.get(1)
        assertNotNull(baseVersion, "gradle/libs.versions.toml must define version-name")
        assertNotNull(versionCode, "gradle/libs.versions.toml must define version-code")

        assertTrue(
            ciDesktopWorkflow.contains("""inputs.release_mode }}" != "true""""),
            "_ci-desktop.yml must gate CI-only MSI properties on release_mode != true",
        )
        val ciUpgradeUuid =
            Regex("""-Pstreamify\.windows\.upgradeUuid=([0-9a-fA-F-]+)""")
                .find(ciDesktopWorkflow)
                ?.groupValues
                ?.get(1)
        assertNotNull(ciUpgradeUuid, "_ci-desktop.yml must pass -Pstreamify.windows.upgradeUuid for non-release builds")
        assertTrue(
            ciDesktopWorkflow.contains("""-Pstreamify.windows.packageVersion=${'$'}{BASE_VERSION}.${'$'}{VERSION_CODE}"""),
            "_ci-desktop.yml must pass numeric -Pstreamify.windows.packageVersion for non-release builds",
        )

        val ciPackageVersion = "$baseVersion.$versionCode"
        assertValidWixVersion(baseVersion)
        assertValidWixVersion(ciPackageVersion)

        assertEquals(UUID.fromString(releaseUpgradeUuid), UUID.fromString(RELEASE_UPGRADE_UUID))
        val parsedCiUpgradeUuid = UUID.fromString(ciUpgradeUuid)
        assertNotEquals(UUID.fromString(releaseUpgradeUuid), parsedCiUpgradeUuid)

        val releaseProductCode = jpackageProductCode(vendor = "Unknown", name = packageName, version = baseVersion)
        val ciProductCode = jpackageProductCode(vendor = "Unknown", name = packageName, version = ciPackageVersion)
        assertNotEquals(releaseProductCode, ciProductCode)
    }

    private fun jpackageProductCode(
        vendor: String,
        name: String,
        version: String,
    ): UUID = UUID.nameUUIDFromBytes("ProductCode/$vendor/$name/$version".toByteArray(Charsets.UTF_8))

    private fun assertValidWixVersion(version: String) {
        val parts = version.split('.')
        assertTrue(parts.size in 3..4, "WiX version '$version' must have 3 or 4 numeric components")
        val nums = parts.map { it.toIntOrNull() ?: error("Non-numeric WiX version component in '$version'") }
        assertTrue(nums[0] in 0..255, "Major version out of range in '$version'")
        assertTrue(nums[1] in 0..255, "Minor version out of range in '$version'")
        assertTrue(nums[2] in 0..65535, "Build version out of range in '$version'")
        if (nums.size == 4) {
            assertTrue(nums[3] in 0..65535, "Revision version out of range in '$version'")
        }
    }

    private fun locateRepoRoot(): Path {
        var current: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (current != null) {
            if (Files.exists(current.resolve("desktopApp/build.gradle.kts"))) {
                return current
            }
            current = current.parent
        }
        error("Could not locate repository root from user.dir=${System.getProperty("user.dir")}")
    }

    private companion object {
        const val RELEASE_UPGRADE_UUID = "6b0d69b1-1f6e-4f29-9f6a-9f1f0000004b"
    }
}
