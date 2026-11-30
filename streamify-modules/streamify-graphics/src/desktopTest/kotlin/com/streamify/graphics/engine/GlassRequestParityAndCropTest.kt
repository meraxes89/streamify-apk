package com.streamify.graphics.engine

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Phase 2 parity & sub-region UV alignment tests:
 *  - [AdaptiveLuminanceScrim] preserves custom `minScrim` / `maxScrim` bounds.
 *  - [SkikoOffscreenGlassPass] samples the exact sub-region at `(offsetX, offsetY)`
 *    when backed by a shared screen-wide backdrop snapshot, and invalidates its
 *    cache cleanly when the offset changes.
 */
class GlassRequestParityAndCropTest {

    @Test
    fun adaptiveLuminanceScrimHonorsCustomMinMaxBounds() {
        assertEquals(0.28f, AdaptiveLuminanceScrim.alphaFor(0.1f, minScrim = 0.28f, maxScrim = 0.72f), 1e-4f)
        assertEquals(0.72f, AdaptiveLuminanceScrim.alphaFor(0.9f, minScrim = 0.28f, maxScrim = 0.72f), 1e-4f)
        assertEquals(0.50f, AdaptiveLuminanceScrim.alphaFor(0.55f, minScrim = 0.28f, maxScrim = 0.72f), 1e-4f)
    }

    @Test
    fun skikoOffscreenPassCropsSubRegionByOffsetAndCachesSteadyDraws() {
        val program = assertNotNull(liquidGlassProgram)
        val pass = SkikoOffscreenGlassPass(program = program, chromaticSpread = 0f, passScale = 1.0f)

        // 128x128 backdrop: top-left quadrant red, bottom-right quadrant blue.
        val surface = Surface.makeRasterN32Premul(128, 128)
        surface.canvas.drawRect(Rect.makeXYWH(0f, 0f, 64f, 64f), Paint().apply { color = 0xFFFF2020.toInt() })
        surface.canvas.drawRect(Rect.makeXYWH(64f, 64f, 64f, 64f), Paint().apply { color = 0xFF2020FF.toInt() })
        val fullSnapshot = surface.makeImageSnapshot().toComposeImageBitmap()
        surface.close()

        val topLeft = assertNotNull(
            pass.render(
                backdrop = fullSnapshot,
                widthPx = 48,
                heightPx = 48,
                tint = Color.Transparent,
                darkenAmount = 0.12f,
                offsetX = 4f,
                offsetY = 4f,
            ),
        )
        val tlCenter = topLeft.toPixelMap()[24, 24]
        assertTrue(tlCenter.red > tlCenter.blue, "top-left glass crop must sample red quadrant, got $tlCenter")

        val cachedTopLeft = pass.render(
            backdrop = fullSnapshot,
            widthPx = 48,
            heightPx = 48,
            tint = Color.Transparent,
            darkenAmount = 0.12f,
            offsetX = 4f,
            offsetY = 4f,
        )
        assertSame(topLeft, cachedTopLeft, "steady offset must hit offscreen cache")

        val darkenedTopLeft = assertNotNull(
            pass.render(
                backdrop = fullSnapshot,
                widthPx = 48,
                heightPx = 48,
                tint = Color.Transparent,
                darkenAmount = 0.55f,
                offsetX = 4f,
                offsetY = 4f,
            ),
        )
        assertNotSame(topLeft, darkenedTopLeft, "changed darkenAmount must invalidate offscreen cache")

        val tintedTopLeft = assertNotNull(
            pass.render(
                backdrop = fullSnapshot,
                widthPx = 48,
                heightPx = 48,
                tint = Color.White.copy(alpha = 0.25f),
                darkenAmount = 0.55f,
                offsetX = 4f,
                offsetY = 4f,
            ),
        )
        assertNotSame(darkenedTopLeft, tintedTopLeft, "changed tint must invalidate offscreen cache")

        val bottomRight = assertNotNull(
            pass.render(
                backdrop = fullSnapshot,
                widthPx = 48,
                heightPx = 48,
                tint = Color.Transparent,
                darkenAmount = 0.12f,
                offsetX = 72f,
                offsetY = 72f,
            ),
        )
        assertNotSame(topLeft, bottomRight, "changed offset must invalidate offscreen cache")
        val brCenter = bottomRight.toPixelMap()[24, 24]
        assertTrue(brCenter.blue > brCenter.red, "bottom-right glass crop must sample blue quadrant, got $brCenter")

        // Tier 2 0.5x DRS pass must preserve sub-region crop alignment too.
        val halfPass = SkikoOffscreenGlassPass(
            program = program,
            chromaticSpread = 0f,
            passScale = SkikoOffscreenGlassPass.TIER2_BALANCED_SCALE,
        )
        val halfBottomRight = assertNotNull(
            halfPass.render(
                backdrop = fullSnapshot,
                widthPx = 56,
                heightPx = 56,
                tint = Color.Transparent,
                darkenAmount = 0.12f,
                offsetX = 68f,
                offsetY = 68f,
            ),
        )
        assertEquals(28, halfBottomRight.width)
        val halfCenter = halfBottomRight.toPixelMap()[14, 14]
        assertTrue(halfCenter.blue > halfCenter.red, "0.5x DRS crop must sample blue quadrant, got $halfCenter")
    }
}
