package com.maxrave.simpmusic.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.materialkolor.PaletteStyle
import com.maxrave.domain.manager.DataStoreManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
        assertEquals(lerp(start.primary, end.primary, 0.5f), atHalf.primary)
        assertEquals(lerp(start.surface, end.surface, 0.5f), atHalf.surface)
        assertEquals(lerp(start.primaryContainer, end.primaryContainer, 0.5f), atHalf.primaryContainer)
        assertEquals(lerp(start.surfaceContainer, end.surfaceContainer, 0.5f), atHalf.surfaceContainer)
        assertTrue(atHalf.primary.red > 0f && atHalf.primary.red < 1f)

        val atOne = interpolateColorScheme(start, end, fraction = 1f)
        assertEquals(end.primary, atOne.primary)
        assertEquals(end.surface, atOne.surface)
    }

    @Test
    fun shouldKeepDynamicLightSurfacesOnlyWhenAlbumArtSeedActive() {
        val seedColor = Color(0xFF4CAF50)
        assertTrue(shouldKeepDynamicLightSurfaces(THEME_COLOR_ALBUM_ART, seedColor))
        assertFalse(shouldKeepDynamicLightSurfaces(THEME_COLOR_ALBUM_ART, null))
        assertFalse(shouldKeepDynamicLightSurfaces(DataStoreManager.THEME_COLOR_DEFAULT, seedColor))
        assertFalse(shouldKeepDynamicLightSurfaces(DataStoreManager.THEME_COLOR_CUSTOM, seedColor))
        assertFalse(shouldKeepDynamicLightSurfaces(DataStoreManager.THEME_COLOR_WALLPAPER, seedColor))
    }

    @Test
    fun artworkThemeSeedCacheNormalizesUrlsAndReturnsLatestSeed() {
        val first = Color(0xFFAA1122)
        val second = Color(0xFF22BB44)
        ArtworkThemeSeedCache.put(" https://example.com/song-a.jpg ", first)
        assertEquals(first, ArtworkThemeSeedCache.peek("https://example.com/song-a.jpg"))
        ArtworkThemeSeedCache.put("https://example.com/song-a.jpg", second)
        assertEquals(second, ArtworkThemeSeedCache.peek("https://example.com/song-a.jpg"))
    }

    @Test
    fun shouldUseWallpaperFallbackWhenAlbumArtIsIdleOrWallpaperSelected() {
        val seedColor = Color(0xFF4CAF50)
        assertTrue(shouldUseWallpaperFallback(THEME_COLOR_ALBUM_ART, null))
        assertFalse(shouldUseWallpaperFallback(THEME_COLOR_ALBUM_ART, seedColor))
        assertTrue(shouldUseWallpaperFallback(DataStoreManager.THEME_COLOR_WALLPAPER, seedColor))
        assertTrue(shouldUseWallpaperFallback(DataStoreManager.THEME_COLOR_WALLPAPER, null))
        assertFalse(shouldUseWallpaperFallback(DataStoreManager.THEME_COLOR_DEFAULT, null))
        assertFalse(shouldUseWallpaperFallback(DataStoreManager.THEME_COLOR_CUSTOM, null))
    }

    @Test
    fun colorSchemeLegibilityRejectsLowContrastAndAcceptsMaterialDefaults() {
        assertTrue(darkColorScheme().isLegible(isDark = true))
        assertTrue(lightColorScheme().isLegible(isDark = false))

        val illegibleDark =
            darkColorScheme(
                surface = Color(0xFF202020),
                onSurface = Color(0xFF262626),
            )
        assertFalse(illegibleDark.isLegible(isDark = true))

        val invertedLight =
            lightColorScheme(
                surface = Color(0xFF101010),
                onSurface = Color(0xFFFFFFFF),
            )
        assertFalse(invertedLight.isLegible(isDark = false))
    }

    @Test
    fun quantizeColorSchemeFractionCapsAt255Steps() {
        assertEquals(0f, quantizeColorSchemeFraction(-0.5f))
        assertEquals(1f, quantizeColorSchemeFraction(1.5f))
        val f1 = quantizeColorSchemeFraction(0.5001f)
        val f2 = quantizeColorSchemeFraction(0.5015f)
        assertEquals(f1, f2)
        assertEquals(128f / 255f, f1, 0.0001f)
    }

    @Test
    fun hasColorSchemeChangedUsesValueEquality() {
        val a = darkColorScheme(primary = Color(0xFF112233))
        val b = darkColorScheme(primary = Color(0xFF112233))
        val c = darkColorScheme(primary = Color(0xFF445566))
        assertFalse(hasColorSchemeChanged(a, b))
        assertTrue(hasColorSchemeChanged(a, c))
    }

    @Test
    fun artworkThemeSeedCacheEvictsEldestPastCapacity() {
        val baseUrl = "https://example.com/lru-"
        for (i in 0 until 130) {
            ArtworkThemeSeedCache.put("$baseUrl$i.jpg", Color(0xFF000000 + i))
        }
        // Eldest entries evicted, newest retained.
        assertEquals(null, ArtworkThemeSeedCache.peek("${baseUrl}0.jpg"))
        assertEquals(null, ArtworkThemeSeedCache.peek("${baseUrl}1.jpg"))
        assertEquals(Color(0xFF000000 + 129), ArtworkThemeSeedCache.peek("${baseUrl}129.jpg"))
    }
}
