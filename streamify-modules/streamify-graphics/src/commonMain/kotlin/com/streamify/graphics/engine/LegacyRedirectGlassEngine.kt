package com.streamify.graphics.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import com.streamify.graphics.api.GlassRenderRequest
import com.streamify.graphics.api.SovereignGraphicsEngine
import com.streamify.graphics.material.SovereignGlassTier
import com.streamify.graphics.tokens.PrimitiveTokens
import com.streamify.graphics.tokens.SemanticTokens

/**
 * Fallback stub / legacy redirect of the Sovereign Graphics Engine.
 *
 * TECH DEBT (S24 Phase 3): Retained as the `Tier4_Safe` / `SOLID_TINT` fallback
 * object for backwards compatibility (`SkikoShaderProviderTest` / `SoftwareRasterFallbackGateTest`).
 * When [GlassRenderRequest.useMaterialResolver] is `true`, delegates to
 * [AcrylicScrimGlassEngine] at [SovereignGlassTier.TIER_4_SOLID_TINT] so Tier 4
 * renders with WCAG 4.5:1 parity instead of the legacy unblurred `0.12..0.50` redirect.
 * Remove the legacy branch below once all callers use `GlassMaterialResolver`.
 */
internal object LegacyRedirectGlassEngine : SovereignGraphicsEngine {

    override fun applyGlass(scope: DrawScope, request: GlassRenderRequest) {
        if (request.useMaterialResolver) {
            AcrylicScrimGlassEngine.applyGlass(scope, request, SovereignGlassTier.TIER_4_SOLID_TINT)
            return
        }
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
        val outlinePath = Path().apply {
            when (outline) {
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Generic -> addPath(outline.path)
            }
        }

        with(scope) {
            clipPath(outlinePath) {
                // Un-refracted, un-blurred backdrop. An unrecorded layer
                // (nothing captured yet) draws nothing — by design.
                val offset = request.sourceOffset()
                if (offset == Offset.Zero) {
                    drawLayer(request.backdrop)
                } else {
                    translate(-offset.x, -offset.y) {
                        drawLayer(request.backdrop)
                    }
                }
                if (request.tint != Color.Unspecified) {
                    drawRect(color = request.tint)
                }
                // Kyant parity (S24): the same adaptive "đục đen" floor as
                // every other lane — a plain rect keeps the failover
                // visually consistent with the premium dark-glass look
                // while introducing zero shader classes (the Tier 4
                // invariant).
                drawAdaptiveScrim(request)
            }

            // 1px optical highlight stroke along the glass rim.
            drawOutline(
                outline,
                SolidColor(SemanticTokens.specularBorderHighlight),
                style = Stroke(width = PrimitiveTokens.specularStrokeWidth.toPx()),
            )
        }
    }
}
