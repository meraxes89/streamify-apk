package com.streamify.graphics.material

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.streamify.graphics.api.ManualGlassTierOverride
import com.streamify.graphics.api.SovereignGraphicsRuntime
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlassMaterialResolverTest {

    private fun srgbToLinear(c: Float): Float =
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

    private fun relativeLuminance(color: Color): Double {
        val r = srgbToLinear(color.red)
        val g = srgbToLinear(color.green)
        val b = srgbToLinear(color.blue)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun compositeOver(scrim: Color, alpha: Float, backdropLuma: Float): Color {
        val bg = backdropLuma.coerceIn(0f, 1f)
        return Color(
            red = bg * (1f - alpha) + scrim.red * alpha,
            green = bg * (1f - alpha) + scrim.green * alpha,
            blue = bg * (1f - alpha) + scrim.blue * alpha,
            alpha = 1f,
        )
    }

    @Test
    fun darkAndLightLuminanceCurvesInvertCorrectly() {
        for (tier in SovereignGlassTier.entries) {
            val darkLow = GlassMaterialResolver.resolve(
                role = GlassRole.CHROME_BAR,
                isDarkTheme = true,
                surfaceAnchor = Color(0xFF14161D),
                backdropLuma = 0.1f,
                tier = tier,
            )
            val darkHigh = GlassMaterialResolver.resolve(
                role = GlassRole.CHROME_BAR,
                isDarkTheme = true,
                surfaceAnchor = Color(0xFF14161D),
                backdropLuma = 0.85f,
                tier = tier,
            )
            assertTrue(
                darkHigh.scrimAlpha > darkLow.scrimAlpha,
                "$tier Dark Mode scrimAlpha must increase with luma (${darkLow.scrimAlpha} -> ${darkHigh.scrimAlpha})",
            )

            val lightLow = GlassMaterialResolver.resolve(
                role = GlassRole.CHROME_BAR,
                isDarkTheme = false,
                surfaceAnchor = Color(0xFFF5F5F7),
                backdropLuma = 0.1f,
                tier = tier,
            )
            val lightHigh = GlassMaterialResolver.resolve(
                role = GlassRole.CHROME_BAR,
                isDarkTheme = false,
                surfaceAnchor = Color(0xFFF5F5F7),
                backdropLuma = 0.85f,
                tier = tier,
            )
            assertTrue(
                lightLow.scrimAlpha > lightHigh.scrimAlpha,
                "$tier Light Mode frost alpha must increase as luma drops (${lightHigh.scrimAlpha} -> ${lightLow.scrimAlpha})",
            )
        }
    }

    @Test
    fun wcagContrastMatrixExceedsFourPointFiveAcrossAllTiersAndThemes() {
        val lumas = listOf(0.0f, 0.1f, 0.5f, 0.85f, 1.0f)
        for (tier in SovereignGlassTier.entries) {
            for (luma in lumas) {
                val darkMat = GlassMaterialResolver.resolve(
                    role = GlassRole.CHROME_BAR,
                    isDarkTheme = true,
                    surfaceAnchor = Color(0xFF14161D),
                    backdropLuma = luma,
                    tier = tier,
                )
                val darkSurface = compositeOver(darkMat.scrimColor, darkMat.scrimAlpha, luma)
                val darkContrast = contrastRatio(Color.White, darkSurface)
                assertTrue(
                    darkContrast >= 4.5,
                    "$tier Dark Mode contrast $darkContrast < 4.5 at luma=$luma (alpha=${darkMat.scrimAlpha})",
                )

                val lightMat = GlassMaterialResolver.resolve(
                    role = GlassRole.CHROME_BAR,
                    isDarkTheme = false,
                    surfaceAnchor = Color(0xFFF5F5F7),
                    backdropLuma = luma,
                    tier = tier,
                )
                val lightSurface = compositeOver(lightMat.scrimColor, lightMat.scrimAlpha, luma)
                val lightContrast = contrastRatio(Color.Black, lightSurface)
                assertTrue(
                    lightContrast >= 4.5,
                    "$tier Light Mode contrast $lightContrast < 4.5 at luma=$luma (alpha=${lightMat.scrimAlpha})",
                )
            }
        }
    }

    @Test
    fun activePillNeverUsesNestedFboAndUsesLuminousElevationInDarkMode() {
        val darkPill = GlassMaterialResolver.resolve(
            role = GlassRole.ACTIVE_PILL,
            isDarkTheme = true,
            surfaceAnchor = Color(0xFF14161D),
            backdropLuma = 0.2f,
            tier = SovereignGlassTier.TIER_1_FULL_GAUSSIAN,
        )
        assertFalse(darkPill.useNestedBackdropFbo)
        assertEquals(Color.White, darkPill.scrimColor)
        assertTrue(darkPill.innerGlowAlpha > 0f)
        assertEquals(0.dp, darkPill.outerShadowElevation)

        val lightPill = GlassMaterialResolver.resolve(
            role = GlassRole.ACTIVE_PILL,
            isDarkTheme = false,
            surfaceAnchor = Color(0xFFF5F5F7),
            backdropLuma = 0.5f,
            tier = SovereignGlassTier.TIER_2_SCALED_GAUSSIAN,
        )
        assertFalse(lightPill.useNestedBackdropFbo)
        assertEquals(Color.White, lightPill.scrimColor)
        assertEquals(3.dp, lightPill.outerShadowElevation)
    }

    @Test
    fun manualTierOverrideMapsAllOptionsAndResetsToAuto() {
        try {
            SovereignGraphicsRuntime.setManualTierOverride(ManualGlassTierOverride.TIER_3_KAWASE)
            assertEquals(
                SovereignGlassTier.TIER_3_KAWASE_INLINE,
                SovereignGraphicsRuntime.effectiveGlassTier(SovereignGlassTier.TIER_1_FULL_GAUSSIAN),
            )
            SovereignGraphicsRuntime.setManualTierOverride(ManualGlassTierOverride.TIER_4)
            assertEquals(
                SovereignGlassTier.TIER_4_SOLID_TINT,
                SovereignGraphicsRuntime.effectiveGlassTier(SovereignGlassTier.TIER_1_FULL_GAUSSIAN),
            )
        } finally {
            SovereignGraphicsRuntime.setManualTierOverride(ManualGlassTierOverride.AUTO)
        }
        assertEquals(
            SovereignGlassTier.TIER_1_FULL_GAUSSIAN,
            SovereignGraphicsRuntime.effectiveGlassTier(SovereignGlassTier.TIER_1_FULL_GAUSSIAN),
        )
    }

    @Test
    fun resolveMemoizesIdenticalMaterialRequestsWithoutChangingOutput() {
        val anchor = Color(0xFF14161D)
        val first = GlassMaterialResolver.resolve(
            role = GlassRole.CHROME_BAR,
            isDarkTheme = true,
            surfaceAnchor = anchor,
            backdropLuma = 0.42f,
            tier = SovereignGlassTier.TIER_2_SCALED_GAUSSIAN,
        )
        val second = GlassMaterialResolver.resolve(
            role = GlassRole.CHROME_BAR,
            isDarkTheme = true,
            surfaceAnchor = anchor,
            backdropLuma = 0.42f,
            tier = SovereignGlassTier.TIER_2_SCALED_GAUSSIAN,
        )
        assertEquals(first, second)
        kotlin.test.assertSame(first, second)

        val pillA = GlassMaterialResolver.resolve(
            role = GlassRole.ACTIVE_PILL,
            isDarkTheme = true,
            surfaceAnchor = anchor,
            backdropLuma = 0.1f,
            tier = SovereignGlassTier.TIER_1_FULL_GAUSSIAN,
        )
        val pillB = GlassMaterialResolver.resolve(
            role = GlassRole.ACTIVE_PILL,
            isDarkTheme = true,
            surfaceAnchor = anchor,
            backdropLuma = 0.9f,
            tier = SovereignGlassTier.TIER_1_FULL_GAUSSIAN,
        )
        kotlin.test.assertSame(pillA, pillB)
    }
}
