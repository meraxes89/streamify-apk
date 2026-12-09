package com.streamify.graphics.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import com.streamify.graphics.api.GlassRenderRequest
import com.streamify.graphics.api.SovereignGraphicsEngine
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.material.GlassMaterialResolver
import com.streamify.graphics.material.GlassRole
import com.streamify.graphics.material.SovereignGlassTier
import com.streamify.graphics.tokens.PrimitiveTokens
import com.streamify.graphics.tokens.SemanticTokens

/**
 * Tier 3 (Legacy) engine — the API 26-30 lane and the demotion target
 * (docs/gpu/ARCHITECTURE.md section 3).
 *
 * Zero shader programs, zero blur passes, zero GPU uploads: the
 * caller-captured backdrop is drawn as-is, a **cached** vertical acrylic
 * gradient scrim ([Brush.verticalGradient] built once from the frozen
 * token layer — a fixed-function 2D-canvas fill, the "Hardware 2D Canvas"
 * lane of section 1) keeps the surface legible, and the rim closes the
 * glass silhouette. This is the engine behind the hard API 27 invariant —
 * it references no platform shader class at all, so a Vivo 1712 /
 * Android 8.1 process can never fail class-linking through it.
 *
 * Kyant optical parity on this lane (S24 Track D): where AGSL cannot run
 * at all, the two pillars a 2D canvas CAN express are preserved with
 * hardware gradients —
 *  * the **directional 45° highlight** renders as a dual-stop diagonal
 *    [Brush.linearGradient] stroke (full-alpha stop at the top-left
 *    boundary, 25%-alpha ambient stop at the bottom-right — the same
 *    lit/ambient split as the shader's cosine falloff), and
 *  * the **adaptive luminance scrim floor** draws the exact same
 *    `lerp(0.12, 0.50, clamp((luminance - 0.3) / 0.5))` "đục đen" rect
 *    the shader lanes fold into `darkenAmount`, so older devices match
 *    the premium dark-glass look without a single shader class.
 *
 * Differs from [LegacyRedirectGlassEngine] (Tier 4 failover) by the scrim
 * gradient: the flat failover draws a plain tint, the legacy lane carries
 * the surface with a two-stop acrylic veil built from
 * [SemanticTokens.surfaceGlassMuted] to [SemanticTokens.legacyAcrylicScrim].
 */
internal fun acrylicBackdropTranslateOffset(
    sourceOffset: Offset,
    ownsBackdropLayer: Boolean,
    padPx: Float,
): Offset {
    val padShift = if (ownsBackdropLayer) padPx else 0f
    return Offset(-(sourceOffset.x + padShift), -(sourceOffset.y + padShift))
}

/**
 * Returns `true` when AGSL must degrade to [AcrylicScrimGlassEngine] instead of
 * running `LiquidGlassCore.sksl`: either the surface does not own its backdrop
 * crop (slot cap reached) or its dedicated crop layer has not been recorded yet
 * (`0x0`), which would otherwise sample transparent black and render solid black.
 */
internal fun shouldDegradeToAcrylicScrim(
    ownsBackdropLayer: Boolean,
    backdropPreBlurred: Boolean,
    backdropWidth: Int,
    backdropHeight: Int,
): Boolean {
    if (!ownsBackdropLayer && !backdropPreBlurred) return true
    return ownsBackdropLayer && (backdropWidth <= 0 || backdropHeight <= 0)
}

internal object AcrylicScrimGlassEngine : SovereignGraphicsEngine {

    /**
     * Cached scrim — immutable, shareable, built exactly once from the
     * frozen token layer (no per-frame allocation, no shader program).
     */
    private val scrimBrush = Brush.verticalGradient(
        colors = listOf(
            SemanticTokens.surfaceGlassMuted,
            SemanticTokens.legacyAcrylicScrim,
        ),
    )

    /**
     * Cached dual-stop directional rim gradient — the Tier 3 stand-in for
     * the shader's 45° specular sweep. `Brush.linearGradient` without
     * explicit start/end offsets spans the draw area from its top-left to
     * its bottom-right, so the lit stop lands exactly on the top-left
     * boundary and the ambient stop on the bottom-right, mirroring the
     * shader's `L = normalize(float2(-1.0, -1.0))` cosine distribution.
     */
    private val directionalRimBrush = Brush.linearGradient(
        colors = listOf(
            SemanticTokens.specularBorderHighlight,
            SemanticTokens.specularRimShaded,
        ),
    )

    private val outlinePath = Path()
    private var cachedRimTopBits: ULong = 0uL
    private var cachedRimBottomBits: ULong = 0uL
    private var cachedRimBrush: Brush? = null
    private var cachedStrokePx: Float = -1f
    private var cachedStroke: Stroke = Stroke(width = 1f)

    fun applyGlass(
        scope: DrawScope,
        request: GlassRenderRequest,
        tier: SovereignGlassTier = SovereignGlassTier.TIER_3_ACRYLIC_SCRIM,
    ) {
        if (request.ownsBackdropLayer && request.backdrop.renderEffect != null) {
            request.backdrop.renderEffect = null
        }
        val outline = request.shape.createOutline(
            size = scope.size,
            layoutDirection = scope.layoutDirection,
            density = scope,
        )

        // This Compose revision has no clipOutline on DrawScope — flatten the
        // outline to a Path (shapes resolve to exactly one of three variants)
        // and clip through the proven clipPath lane instead.
        outlinePath.reset()
        when (outline) {
            is Outline.Rectangle -> outlinePath.addRect(outline.rect)
            is Outline.Rounded -> outlinePath.addRoundRect(outline.roundRect)
            is Outline.Generic -> outlinePath.addPath(outline.path)
        }

        val resolvedMaterial = if (request.useMaterialResolver) {
            GlassMaterialResolver.resolve(
                role = request.glassRole,
                isDarkTheme = request.isDarkTheme,
                surfaceAnchor = request.surfaceAnchor,
                backdropLuma = request.luminance(),
                tier = SovereignGraphicsRuntime.effectiveGlassTier(tier),
            )
        } else {
            null
        }

        with(scope) {
            clipPath(outlinePath) {
                if (resolvedMaterial == null || request.glassRole != GlassRole.ACTIVE_PILL) {
                    // Un-refracted, un-blurred backdrop. An unrecorded layer
                    // (nothing captured yet) draws nothing — by design.
                    val translateOffset = acrylicBackdropTranslateOffset(
                        sourceOffset = request.sourceOffset(),
                        ownsBackdropLayer = request.ownsBackdropLayer,
                        padPx = request.padPx,
                    )
                    val invScale = if (request.backdropScale > 0f && request.backdropScale != 1f) {
                        1f / request.backdropScale
                    } else {
                        1f
                    }
                    translate(translateOffset.x, translateOffset.y) {
                        if (invScale != 1f) {
                            scale(invScale, invScale, pivot = Offset.Zero) {
                                drawLayer(request.backdrop)
                            }
                        } else {
                            drawLayer(request.backdrop)
                        }
                    }
                }
                if (resolvedMaterial != null) {
                    drawRect(color = resolvedMaterial.scrimColor.copy(alpha = resolvedMaterial.scrimAlpha))
                    if (resolvedMaterial.innerGlowAlpha > 0f) {
                        drawRect(color = Color.White.copy(alpha = resolvedMaterial.innerGlowAlpha))
                    }
                } else {
                    drawRect(brush = scrimBrush)
                    if (request.tint != Color.Unspecified) {
                        drawRect(color = request.tint)
                    }
                    // Kyant parity (S24 Track D): the identical luminance-adaptive
                    // "đục đen" floor the shader lanes bind as darkenAmount —
                    // a plain rect here, evaluated from the request's live
                    // backdrop luminance.
                    drawAdaptiveScrim(request)
                }
            }

            // 1px optical highlight stroke along the glass rim — the
            // dual-stop directional 45° sweep (lit top-left, ambient
            // bottom-right) instead of a flat uniform rim.
            val rimBrush = if (resolvedMaterial != null) {
                val topBits = resolvedMaterial.topRimColor.value
                val bottomBits = resolvedMaterial.bottomRimColor.value
                val existing = cachedRimBrush
                if (existing != null && cachedRimTopBits == topBits && cachedRimBottomBits == bottomBits) {
                    existing
                } else {
                    Brush.verticalGradient(
                        colors = listOf(resolvedMaterial.topRimColor, resolvedMaterial.bottomRimColor),
                    ).also {
                        cachedRimTopBits = topBits
                        cachedRimBottomBits = bottomBits
                        cachedRimBrush = it
                    }
                }
            } else {
                directionalRimBrush
            }
            val strokePx = PrimitiveTokens.specularStrokeWidth.toPx()
            val stroke = if (cachedStrokePx == strokePx) {
                cachedStroke
            } else {
                Stroke(width = strokePx).also {
                    cachedStrokePx = strokePx
                    cachedStroke = it
                }
            }
            drawOutline(
                outline,
                rimBrush,
                style = stroke,
            )
        }
    }

    override fun applyGlass(scope: DrawScope, request: GlassRenderRequest) {
        applyGlass(scope, request, SovereignGlassTier.TIER_3_ACRYLIC_SCRIM)
    }
}
