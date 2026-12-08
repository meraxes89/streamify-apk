package com.maxrave.simpmusic.ui.screen.home.wrapped

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.graphics.shapes.Morph
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class WrappedVisualsTest {
    @Test
    fun resolveWrappedPaletteAlternatesGroundsAndRespectsPureBlack() {
        val lightScheme =
            lightColorScheme(
                primaryFixed = Color(0xFFE0E8FF),
                onPrimaryFixed = Color(0xFF0A1B3D),
                tertiaryFixed = Color(0xFFFFD8E4),
                onTertiaryFixed = Color(0xFF31111D),
                secondaryFixed = Color(0xFFD8F3DC),
                onSecondaryFixed = Color(0xFF0D2818),
                primaryFixedDim = Color(0xFFAEC6FF),
                tertiaryFixedDim = Color(0xFFFFB1C8),
                surface = Color(0xFFFCFCFF),
            )

        val chapter0 = resolveWrappedPalette(lightScheme, 0)
        val chapter1 = resolveWrappedPalette(lightScheme, 1)
        val chapter2 = resolveWrappedPalette(lightScheme, 2)

        assertEquals(lightScheme.primaryFixed, chapter0.background)
        assertEquals(lightScheme.onTertiaryFixed, chapter1.background)
        assertEquals(lightScheme.secondaryFixed, chapter2.background)
        assertNotEquals(chapter0.background, chapter1.background)
        assertNotEquals(chapter1.background, chapter2.background)

        val pureBlackScheme =
            darkColorScheme(
                surface = Color.Black,
                surfaceContainer = Color.Black,
                primaryFixed = Color(0xFFE0E8FF),
                onPrimaryFixed = Color(0xFF0A1B3D),
                tertiaryFixedDim = Color(0xFFFFB1C8),
            )
        assertEquals(Color.Black, resolveWrappedPalette(pureBlackScheme, 0).background)
        assertEquals(Color.Black, resolveWrappedPalette(pureBlackScheme, 1).background)
    }

    @Test
    fun resolveWrappedPaletteUsesDarkContainersOnDarkNonPureBlackSchemes() {
        val darkScheme =
            darkColorScheme(
                surface = Color(0xFF141218),
                surfaceContainer = Color(0xFF211F26),
                primaryContainer = Color(0xFF243A61),
                onPrimaryContainer = Color(0xFFD6E2FF),
                primaryFixed = Color(0xFFE0E8FF),
                onPrimaryFixed = Color(0xFF0A1B3D),
                tertiaryFixedDim = Color(0xFFFFB1C8),
            )

        val evenChapter = resolveWrappedPalette(darkScheme, 0)
        assertEquals(darkScheme.primaryContainer, evenChapter.background)
        assertEquals(darkScheme.onPrimaryContainer, evenChapter.ink)
    }

    @Test
    fun computeMorphInscribedFitStaysWithinUnitBounds() {
        val morph = Morph(MaterialShapes.Circle, MaterialShapes.SoftBurst)
        listOf(0f, 0.5f, 1f).forEach { progress ->
            val fit = computeMorphInscribedFit(morph, progress)
            assertTrue(fit > 0f && fit <= 1f, "Expected fit in (0, 1], got $fit at $progress")
        }
        assertEquals(7, WrappedPattern.entries.size)
        assertTrue(WrappedPattern.entries.all { it.periodMillis > 0 })
    }
}
