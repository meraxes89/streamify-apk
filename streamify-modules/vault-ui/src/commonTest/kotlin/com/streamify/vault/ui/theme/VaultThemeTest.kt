package com.streamify.vault.ui.theme

import androidx.compose.ui.graphics.Color
import com.streamify.vault.api.MediaCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class VaultThemeTest {
    @Test
    fun darkSchemePinsFullSurfaceLadder() {
        val scheme = VaultDarkColorScheme

        assertEquals(Color(0xFF000000), scheme.surfaceContainerLowest)
        assertEquals(Color(0xFF0E1514), scheme.surfaceContainerLow)
        assertEquals(Color(0xFF131B1A), scheme.surfaceContainer)
        assertEquals(Color(0xFF192120), scheme.surfaceContainerHigh)
        assertEquals(Color(0xFF1E2826), scheme.surfaceContainerHighest)
        assertEquals(Color(0xFF242E2C), scheme.surfaceBright)
        // Every ladder step is a distinct tone (the separation the old UI lacked).
        val ladder =
            listOf(
                scheme.surfaceContainerLowest,
                scheme.surfaceContainerLow,
                scheme.surfaceContainer,
                scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
                scheme.surfaceBright,
            )
        assertEquals(ladder.size, ladder.toSet().size)
    }

    @Test
    fun lightSchemePinsFullSurfaceLadder() {
        val scheme = VaultLightColorScheme

        assertEquals(Color(0xFFFFFFFF), scheme.surfaceContainerLowest)
        assertEquals(Color(0xFFEEF5F3), scheme.surfaceContainerLow)
        assertEquals(Color(0xFFE7F0ED), scheme.surfaceContainer)
        assertEquals(Color(0xFFE1EAE7), scheme.surfaceContainerHigh)
        assertEquals(Color(0xFFD9E5E2), scheme.surfaceContainerHighest)
    }

    @Test
    fun categoryTonesMapToDistinctRolePairs() {
        val darkTones =
            MediaCategory.entries.map { vaultCategoryTone(it, VaultDarkColorScheme).container }.toSet()
        assertEquals(MediaCategory.entries.size, darkTones.size)

        val lightTones =
            MediaCategory.entries.map { vaultCategoryTone(it, VaultLightColorScheme).container }.toSet()
        assertEquals(MediaCategory.entries.size, lightTones.size)

        assertEquals(
            VaultDarkColorScheme.tertiaryContainer,
            vaultCategoryTone(MediaCategory.VIDEO, VaultDarkColorScheme).container,
        )
        assertNotEquals(
            vaultCategoryTone(MediaCategory.IMAGE, VaultDarkColorScheme).container,
            vaultCategoryTone(MediaCategory.IMAGE, VaultLightColorScheme).container,
        )
    }
}