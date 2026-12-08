package com.maxrave.simpmusic.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.maxrave.domain.manager.DataStoreManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class DynamicSongThemeTest {
    @Test
    fun resolveThemeSeedColorPrefersArtworkSeedOnlyWhenAlbumArtSourceActive() {
        val artwork = Color(0xFFE91E63)
        val custom = Color(0xFF4CAF50)
        val fallback = Color(0xFF8ECAE6)

        assertEquals(
            artwork,
            resolveThemeSeedColor(
                themeColorSource = THEME_COLOR_ALBUM_ART,
                customThemeColor = custom,
                artworkSeedColor = artwork,
                defaultSeed = fallback,
            ),
        )
        assertEquals(
            fallback,
            resolveThemeSeedColor(
                themeColorSource = THEME_COLOR_ALBUM_ART,
                customThemeColor = custom,
                artworkSeedColor = null,
                defaultSeed = fallback,
            ),
        )
        assertEquals(
            custom,
            resolveThemeSeedColor(
                themeColorSource = DataStoreManager.THEME_COLOR_CUSTOM,
                customThemeColor = custom,
                artworkSeedColor = artwork,
                defaultSeed = fallback,
            ),
        )
        assertEquals(
            fallback,
            resolveThemeSeedColor(
                themeColorSource = DataStoreManager.THEME_COLOR_DEFAULT,
                customThemeColor = custom,
                artworkSeedColor = artwork,
                defaultSeed = fallback,
            ),
        )
    }

    @Test
    fun resolveArtworkPaletteStyleAdaptsToSeedChroma() {
        assertEquals(PaletteStyle.Neutral, resolveArtworkPaletteStyle(Color(0xFF808080)))
        assertEquals(PaletteStyle.TonalSpot, resolveArtworkPaletteStyle(Color(0xFF5C7FA3)))
        assertEquals(PaletteStyle.Vibrant, resolveArtworkPaletteStyle(Color(0xFFFF1744)))
    }

    @Test
    fun interpolateColorSchemeBlendsTokensAndRespectsDisabledFlag() {
        val start =
            darkColorScheme(
                primary = Color(0f, 0f, 0f, 1f),
                surface = Color(0f, 0f, 0f, 1f),
                primaryContainer = Color(0f, 0f, 0f, 1f),
                surfaceContainer = Color(0f, 0f, 0f, 1f),
            )
        val end =
            darkColorScheme(
                primary = Color(1f, 0f, 0f, 1f),
                surface = Color(0f, 1f, 0f, 1f),
                primaryContainer = Color(0f, 0f, 1f, 1f),
                surfaceContainer = Color(1f, 1f, 1f, 1f),
            )

        assertSame(end, interpolateColorScheme(start, end, fraction = 0.25f, enabled = false))

        val atZero = interpolateColorScheme(start, end, fraction = 0f)
        assertEquals(start.primary, atZero.primary)
        assertEquals(start.surface, atZero.surface)

        val atHalf = interpolateColorScheme(start, end, fraction = 0.5f)
        assertEquals(0.5f, atHalf.primary.red, 0.01f)
        assertEquals(0.5f, atHalf.surface.green, 0.01f)
        assertEquals(0.5f, atHalf.primaryContainer.blue, 0.01f)
        assertEquals(0.5f, atHalf.surfaceContainer.red, 0.01f)

        val atOne = interpolateColorScheme(start, end, fraction = 1f)
        assertEquals(end.primary, atOne.primary)
        assertEquals(end.surface, atOne.surface)
    }
}
