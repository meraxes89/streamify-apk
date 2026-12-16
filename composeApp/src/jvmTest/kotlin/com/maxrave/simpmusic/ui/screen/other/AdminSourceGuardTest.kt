package com.maxrave.simpmusic.ui.screen.other

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Structural guards for the #527 Admin Command Center spec: admin files must
 * not reintroduce hardcoded hex colors, raw font-size overrides, or
 * hardcoded UI copy (all copy goes through string resources).
 */
class AdminSourceGuardTest {
    private fun repoFile(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    private val adminFiles = listOf(
        "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AdminDashboardScreen.kt",
        "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AdminListenerProfileScreen.kt",
        "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AdminCommandCenterCard.kt",
    )

    @Test
    fun adminFilesContainNoHardcodedHexColors() {
        for (path in adminFiles) {
            val source = repoFile(path)
            assertFalse(source.contains("0xFF"), "$path must use theme tokens, not hex color literals")
            assertFalse(source.contains("Color(0x"), "$path must use theme tokens, not hex color literals")
        }
    }

    @Test
    fun adminFilesContainNoRawFontSizeOverrides() {
        for (path in adminFiles) {
            val source = repoFile(path)
            assertFalse(source.contains("fontSize ="), "$path must use typo() roles, not raw fontSize overrides")
            assertFalse(source.contains("fontSize="), "$path must use typo() roles, not raw fontSize overrides")
        }
    }

    @Test
    fun adminScreenCopyComesFromStringResources() {
        val screen = repoFile(adminFiles.first())
        val localizedCalls = Regex("stringResource\\(").findAll(screen).count()
        assertTrue(localizedCalls > 20, "AdminDashboardScreen should localize its copy (found $localizedCalls)")
        assertFalse(
            Regex("""Text\(\s*\"""").containsMatchIn(screen),
            "AdminDashboardScreen must not hardcode Text literals",
        )
    }

    @Test
    fun promotionUndoSnackbarMustNotExpireOnShortDuration() {
        // The Undo action is the only reversal path for a promotion; a Short
        // snackbar (~4s) can expire before a screen-reader user reaches it.
        for (path in adminFiles.take(2)) {
            val source = repoFile(path)
            assertFalse(
                source.contains("SnackbarDuration.Short"),
                "$path must use SnackbarDuration.Long when an Undo action is offered",
            )
        }
    }

    @Test
    fun listenerProfileCopyComesFromStringResources() {
        val screen = repoFile(adminFiles[1])
        val localizedCalls = Regex("stringResource\\(").findAll(screen).count()
        assertTrue(localizedCalls > 20, "AdminListenerProfileScreen should localize its copy (found $localizedCalls)")
        assertFalse(
            Regex("""Text\(\s*\"""").containsMatchIn(screen),
            "AdminListenerProfileScreen must not hardcode Text literals",
        )
    }
}
