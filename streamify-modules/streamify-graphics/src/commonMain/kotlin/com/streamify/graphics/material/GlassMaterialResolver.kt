package com.streamify.graphics.material

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.streamify.graphics.engine.adapter.GlassRenderStrategy
import com.streamify.graphics.governor.RenderTier

/**
 * Semantic role of a Liquid Glass surface. Drives polarity, shadow elevation,
 * and nested-FBO usage inside [GlassMaterialResolver].
 */
enum class GlassRole {
    /** Floating primary chrome: MiniPlayer, LiquidGlassTabBar outer capsule. */
    CHROME_BAR,

    /** Circular standalone chrome: Search FAB, floating action buttons. */
    FLOATING_FAB,

    /** Active selected indicator riding INSIDE an already-frosted CHROME_BAR (zero nested FBO). */
    ACTIVE_PILL,

    /** Secondary overlays / sheets. */
    SHEET_SURFACE,
}

/**
 * Effective optical tier used by [GlassMaterialResolver] to apply the
 * Blur-to-Opacity Compensation Law.
 */
enum class SovereignGlassTier {
    TIER_1_FULL_GAUSSIAN,
    TIER_2_SCALED_GAUSSIAN,
    TIER_3_KAWASE_INLINE,
    TIER_3_ACRYLIC_SCRIM,
    TIER_4_SOLID_TINT,
}

/**
 * Pre-resolved material contract consumed uniformly by AGSL, Skiko, and
 * AcrylicScrim engines.
 */
data class ResolvedGlassMaterial(
    val scrimColor: Color,
    val scrimAlpha: Float,
    val topRimColor: Color,
    val bottomRimColor: Color,
    val innerGlowAlpha: Float,
    val outerShadowElevation: Dp,
    val outerShadowAlpha: Float,
    val inlineKawaseRadiusDp: Float,
    val useNestedBackdropFbo: Boolean,
)

object GlassMaterialResolver {

    fun tierFor(tier: RenderTier, strategy: GlassRenderStrategy): SovereignGlassTier =
        when (strategy) {
            GlassRenderStrategy.RUNTIME_SHADER_DISPERSION -> SovereignGlassTier.TIER_1_FULL_GAUSSIAN
            GlassRenderStrategy.RUNTIME_SHADER_SINGLE_TAP,
            GlassRenderStrategy.BLUR_RENDER_EFFECT,
            -> SovereignGlassTier.TIER_2_SCALED_GAUSSIAN
            GlassRenderStrategy.RUNTIME_SHADER_KAWASE -> SovereignGlassTier.TIER_3_KAWASE_INLINE
            GlassRenderStrategy.ACRYLIC_SCRIM -> SovereignGlassTier.TIER_3_ACRYLIC_SCRIM
            GlassRenderStrategy.SOLID_TINT ->
                if (tier == RenderTier.Tier3_Legacy) {
                    SovereignGlassTier.TIER_3_ACRYLIC_SCRIM
                } else {
                    SovereignGlassTier.TIER_4_SOLID_TINT
                }
        }

    private class MaterialCacheEntry(
        val role: GlassRole,
        val isDarkTheme: Boolean,
        val anchorBits: ULong,
        val lumaBits: Int,
        val tier: SovereignGlassTier,
        val value: ResolvedGlassMaterial,
    )

    private const val CACHE_SIZE = 16
    private val cache = arrayOfNulls<MaterialCacheEntry>(CACHE_SIZE)
    private var cacheCursor = 0

    fun resolve(
        role: GlassRole,
        isDarkTheme: Boolean,
        surfaceAnchor: Color,
        backdropLuma: Float,
        tier: SovereignGlassTier,
    ): ResolvedGlassMaterial {
        val luma = backdropLuma.coerceIn(0f, 1f)
        val anchorBits = surfaceAnchor.value
        val lumaBits = if (role == GlassRole.ACTIVE_PILL) 0 else luma.toRawBits()
        for (i in 0 until CACHE_SIZE) {
            val entry = cache[i] ?: continue
            if (entry.role == role &&
                entry.isDarkTheme == isDarkTheme &&
                entry.anchorBits == anchorBits &&
                entry.lumaBits == lumaBits &&
                entry.tier == tier
            ) {
                return entry.value
            }
        }
        val resolved = resolveUncached(role, isDarkTheme, surfaceAnchor, luma, tier)
        val idx = cacheCursor % CACHE_SIZE
        cacheCursor = (idx + 1) % CACHE_SIZE
        cache[idx] = MaterialCacheEntry(role, isDarkTheme, anchorBits, lumaBits, tier, resolved)
        return resolved
    }

    private fun resolveUncached(
        role: GlassRole,
        isDarkTheme: Boolean,
        surfaceAnchor: Color,
        luma: Float,
        tier: SovereignGlassTier,
    ): ResolvedGlassMaterial {

        // ACTIVE_PILL inside CHROME_BAR: never dark-on-dark, never a second FBO.
        if (role == GlassRole.ACTIVE_PILL) {
            return if (isDarkTheme) {
                ResolvedGlassMaterial(
                    scrimColor = Color.White,
                    scrimAlpha = if (tier >= SovereignGlassTier.TIER_3_ACRYLIC_SCRIM) 0.18f else 0.15f,
                    topRimColor = Color.White.copy(alpha = 0.28f),
                    bottomRimColor = Color.White.copy(alpha = 0.06f),
                    innerGlowAlpha = 0.08f,
                    outerShadowElevation = 0.dp,
                    outerShadowAlpha = 0f,
                    inlineKawaseRadiusDp = 0f,
                    useNestedBackdropFbo = false,
                )
            } else {
                ResolvedGlassMaterial(
                    scrimColor = Color.White,
                    scrimAlpha = 0.88f,
                    topRimColor = Color.White.copy(alpha = 0.95f),
                    bottomRimColor = Color.Black.copy(alpha = 0.08f),
                    innerGlowAlpha = 0f,
                    outerShadowElevation = 3.dp,
                    outerShadowAlpha = 0.10f,
                    inlineKawaseRadiusDp = 0f,
                    useNestedBackdropFbo = false,
                )
            }
        }

        // Theme-inverted luminance curve: Dark increases with luma; Light INCREASES as luma drops.
        val lumaFactor = if (isDarkTheme) {
            smoothstep(0.12f, 0.85f, luma)
        } else {
            smoothstep(0.88f, 0.15f, luma)
        }

        // Blur-to-Opacity Compensation Law per GPU Tier (WCAG >= 4.5:1 floor).
        val (minAlpha, maxAlpha) = when (tier) {
            SovereignGlassTier.TIER_1_FULL_GAUSSIAN ->
                if (isDarkTheme) 0.30f to 0.62f else 0.62f to 0.82f
            SovereignGlassTier.TIER_2_SCALED_GAUSSIAN ->
                if (isDarkTheme) 0.34f to 0.62f else 0.66f to 0.85f
            SovereignGlassTier.TIER_3_KAWASE_INLINE ->
                if (isDarkTheme) 0.54f to 0.74f else 0.76f to 0.88f
            SovereignGlassTier.TIER_3_ACRYLIC_SCRIM ->
                if (isDarkTheme) 0.82f to 0.90f else 0.88f to 0.94f
            SovereignGlassTier.TIER_4_SOLID_TINT ->
                if (isDarkTheme) 0.84f to 0.92f else 0.90f to 0.95f
        }

        val fabBoost = if (role == GlassRole.FLOATING_FAB) 0.04f else 0f
        val finalAlpha = (lerp(minAlpha, maxAlpha, lumaFactor) + fabBoost).coerceAtMost(0.96f)

        val baseScrimRgb = if (isDarkTheme) {
            blendRgb(Color(0xFF0A0C12), surfaceAnchor, fraction = 0.25f)
        } else {
            blendRgb(Color.White, surfaceAnchor, fraction = 0.18f)
        }

        val shadowDp = when (role) {
            GlassRole.CHROME_BAR, GlassRole.FLOATING_FAB -> 8.dp
            GlassRole.SHEET_SURFACE -> 12.dp
            GlassRole.ACTIVE_PILL -> 0.dp
        }

        return ResolvedGlassMaterial(
            scrimColor = baseScrimRgb,
            scrimAlpha = finalAlpha,
            topRimColor = if (isDarkTheme) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.80f),
            bottomRimColor = if (isDarkTheme) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.12f),
            innerGlowAlpha = 0f,
            outerShadowElevation = shadowDp,
            outerShadowAlpha = if (isDarkTheme) 0.38f else 0.14f,
            inlineKawaseRadiusDp = if (tier == SovereignGlassTier.TIER_3_KAWASE_INLINE) 7.5f else 0f,
            useNestedBackdropFbo = tier <= SovereignGlassTier.TIER_3_KAWASE_INLINE,
        )
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun blendRgb(a: Color, b: Color, fraction: Float): Color = Color(
        red = lerp(a.red, b.red, fraction),
        green = lerp(a.green, b.green, fraction),
        blue = lerp(a.blue, b.blue, fraction),
        alpha = 1f,
    )
}
