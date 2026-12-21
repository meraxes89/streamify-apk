package com.maxrave.simpmusic.ui.screen.player.content

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Guards the Apple Music side-panel dismiss affordance so both Desktop and tablet landscape
 * (hosted inside LandscapePlayerPanel with LocalPlayerSheetState == null) keep a themed,
 * status-bar-safe dismiss button instead of reverting to a bottom-sheet grabber.
 */
class AppleMusicSidePanelDismissTest {
    private fun repoFile(relativePath: String): String {
        val candidates =
            listOf(
                File(relativePath),
                File("..", relativePath),
            )
        val file =
            candidates.firstOrNull { it.isFile }
                ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun sidePanelDismissAndVideoClearanceKeyOffSheetStateNotDesktopPlatform() {
        val source =
            repoFile(
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/player/content/NowPlayingContentAppleMusic.kt",
            )

        assertTrue(
            source.contains("if (LocalPlayerSheetState.current == null)"),
            "Apple Music dismiss button must appear whenever LocalPlayerSheetState is null (Desktop and tablet landscape)",
        )
        assertTrue(
            source.contains(
                "(if (LocalPlayerSheetState.current == null) DISMISS_BUTTON_INSET + DISMISS_BUTTON_SIZE else GRABBER_HEIGHT)",
            ),
            "Video topChrome clearance must match the side-panel dismiss button on both Desktop and tablet landscape",
        )
        assertFalse(
            source.contains("if (getPlatform() == Platform.Desktop) {\n                if (viewState == AppleMusicView.MAIN)"),
            "Side-panel dismiss button must not be gated exclusively to Platform.Desktop",
        )
        assertFalse(
            source.contains(
                "(if (getPlatform() == Platform.Desktop) DISMISS_BUTTON_INSET + DISMISS_BUTTON_SIZE else GRABBER_HEIGHT)",
            ),
            "Video topChrome clearance must not be gated exclusively to Platform.Desktop",
        )
    }

    @Test
    fun sidePanelDismissButtonUsesThemeTokensAccessibilityAndStatusBarInset() {
        val source =
            repoFile(
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/player/content/NowPlayingContentAppleMusic.kt",
            )

        val dismissBlockStart = source.indexOf("if (LocalPlayerSheetState.current == null)")
        assertTrue(dismissBlockStart >= 0)
        val dismissBlock = source.substring(dismissBlockStart, (dismissBlockStart + 1200).coerceAtMost(source.length))

        assertTrue(dismissBlock.contains("AppleMusicFloatingCircleButton("))
        assertTrue(dismissBlock.contains("icon = state.dismissIcon"))
        assertTrue(dismissBlock.contains("contentDescription = stringResource(Res.string.back)"))
        assertTrue(dismissBlock.contains("WindowInsets.statusBars.getTop(localDensity)"))
        assertFalse(dismissBlock.contains("LiquidGlassIconButton("))
        assertFalse(dismissBlock.contains("MaterialTheme.colorScheme.onSurface"))
        assertFalse(source.contains("rememberBackdrop(Color.Black)"))
        assertFalse(source.contains("Modifier.layerBackdrop(panelBackdrop)"))
    }
}