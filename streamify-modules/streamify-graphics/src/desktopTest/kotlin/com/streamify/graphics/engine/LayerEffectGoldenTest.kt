package com.streamify.graphics.engine

import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import com.streamify.graphics.engine.adapter.LiquidGlassSource
import com.streamify.graphics.tokens.PrimitiveTokens
import com.streamify.graphics.tokens.SemanticTokens
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Gradient
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface

/**
 * Layer-effect seam gate (S24 Phase 7): the Skiko engine's primary lane attaches
 * the canonical `LiquidGlassCore` shader to the backdrop `GraphicsLayer` as a
 * Skia runtime-shader image filter (`ImageFilter.makeRuntimeShader(builder,
 * "backdrop", input)`), exactly like Android's AGSL
 * `createRuntimeShaderEffect(shader, "backdrop")` — the GPU evaluates the shader
 * over the layer content during `drawLayer`, with no snapshot readback.
 *
 * These goldens pin the three semantics that lane relies on, headlessly:
 *  1. **Input binding** — rendering the child-shader pipeline (backdrop bound via
 *     `builder.child("backdrop", imageShader)`, the offscreen-pass lane) and the
 *     layer-effect pipeline (same builder/uniforms, backdrop supplied as the
 *     filter input by drawing the image through a filter-installed paint) must
 *     be pixel-equivalent.
 *  2. **Blur chaining** — passing `ImageFilter.makeBlur(...)` as the filter input
 *     must feed the *blurred* backdrop into the shader's `backdrop` child,
 *     matching a reference render over a pre-blurred image.
 *  3. **Builder snapshot** — `makeRuntimeShader` copies builder state at creation:
 *     mutating the builder afterwards must not change an already-created filter
 *     (the engine's rebuild-only-on-uniform-change cache depends on this).
 *
 * The Compose conversion (`asComposeRenderEffect()`) is asserted non-null so a
 * missing ui-graphics-skiko conversion fails here rather than at app compile time
 * in a downstream target.
 */
class LayerEffectGoldenTest {

    @Test
    fun layerEffectMatchesChildShaderReference() {
        val backdrop = backdropImage()
        val darken = AdaptiveLuminanceScrim.alphaFor(0.55f)

        val reference = renderViaChildShader(backdrop, darken)
        val viaFilter = renderViaLayerEffect(backdrop, darken, blurRadiusPx = 0f)

        assertMseBelowLimit(reference, viaFilter)
        assertCleanRender(reference)
        backdrop.close()
    }

    @Test
    fun layerEffectWithBlurInputMatchesPreBlurredReference() {
        val backdrop = backdropImage()
        val darken = AdaptiveLuminanceScrim.alphaFor(0.55f)
        val blurRadiusPx = 6f

        val blurred = try {
            preBlurred(backdrop, blurRadiusPx)
        } catch (t: Throwable) {
            backdrop.close()
            throw t
        }
        val reference = renderViaChildShader(blurred, darken)
        val viaFilter = renderViaLayerEffect(backdrop, darken, blurRadiusPx = blurRadiusPx)

        assertMseBelowLimit(reference, viaFilter)
        backdrop.close()
        blurred.close()
    }

    @Test
    fun layerEffectFilterSnapshotsBuilderUniformsAtCreation() {
        val backdrop = backdropImage()
        val builder = liquidGlassBuilder()
        bindUniforms(builder, darken = 0.12f)
        val filter = ImageFilter.makeRuntimeShader(builder, "backdrop", null)

        val first = renderWithFilter(backdrop, filter)
        // Mutating the builder after filter creation must not affect the filter.
        bindUniforms(builder, darken = 0.5f)
        val second = renderWithFilter(backdrop, filter)

        var mismatches = 0
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                if (first.getColor(x, y) != second.getColor(x, y)) mismatches++
            }
        }
        assertEquals(0, mismatches, "created filter must be insulated from later builder mutation")
        filter.close()
        backdrop.close()
    }

    // ------------------------------------------------------------------
    // Render lanes
    // ------------------------------------------------------------------

    /** Reference lane: backdrop bound as an explicit child shader (offscreen pass). */
    private fun renderViaChildShader(backdrop: Image, darken: Float): Bitmap {
        val builder = liquidGlassBuilder()
        bindUniforms(builder, darken)
        builder.child(
            "backdrop",
            backdrop.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null),
        )
        val surface = Surface.makeRasterN32Premul(WIDTH, HEIGHT)
        val paint = Paint().apply { shader = builder.makeShader() }
        surface.canvas.drawRect(Rect.makeWH(WIDTH.toFloat(), HEIGHT.toFloat()), paint)
        val bitmap = Bitmap.makeFromImage(surface.makeImageSnapshot())
        surface.close()
        paint.shader?.close()
        paint.close()
        return bitmap
    }

    /** Layer-effect lane: backdrop supplied as the runtime-shader filter input. */
    private fun renderViaLayerEffect(backdrop: Image, darken: Float, blurRadiusPx: Float): Bitmap {
        val builder = liquidGlassBuilder()
        bindUniforms(builder, darken)
        val blurInput = blurRadiusPx.takeIf { it > 0f }?.let { radius ->
            val sigma = radius * 0.57735f + 0.5f
            ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP, null)
        }
        val filter = ImageFilter.makeRuntimeShader(builder, "backdrop", blurInput)
        // The Compose conversion the engine assigns to GraphicsLayer.renderEffect.
        val composeEffect: RenderEffect = filter.asComposeRenderEffect()
        assertNotNull(composeEffect, "ImageFilter must convert to a Compose RenderEffect on skiko")

        val bitmap = renderWithFilter(backdrop, filter)
        filter.close()
        blurInput?.close()
        return bitmap
    }

    private fun renderWithFilter(backdrop: Image, filter: ImageFilter): Bitmap {
        val surface = Surface.makeRasterN32Premul(WIDTH, HEIGHT)
        val paint = Paint().apply { imageFilter = filter }
        surface.canvas.drawImage(backdrop, 0f, 0f, paint)
        val bitmap = Bitmap.makeFromImage(surface.makeImageSnapshot())
        surface.close()
        paint.close()
        return bitmap
    }

    /** One-pass blurred copy of [backdrop] through a bare blur filter. */
    private fun preBlurred(backdrop: Image, blurRadiusPx: Float): Image {
        val sigma = blurRadiusPx * 0.57735f + 0.5f
        val blur = ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP, null)
        val surface = Surface.makeRasterN32Premul(WIDTH, HEIGHT)
        val paint = Paint().apply { imageFilter = blur }
        surface.canvas.drawImage(backdrop, 0f, 0f, paint)
        val image = surface.makeImageSnapshot()
        surface.close()
        paint.close()
        blur.close()
        return image
    }

    // ------------------------------------------------------------------
    // Backdrop + uniforms (mirrors KyantParityGoldenTest.renderS24 inputs)
    // ------------------------------------------------------------------

    private fun liquidGlassBuilder(): RuntimeShaderBuilder {
        val effect = RuntimeEffect.makeForShader(LiquidGlassSource.SKSL)
        return RuntimeShaderBuilder(effect)
    }

    private fun bindUniforms(builder: RuntimeShaderBuilder, darken: Float) {
        val halfMin = minOf(WIDTH, HEIGHT) * 0.5f
        builder.uniform("uSize", WIDTH.toFloat(), HEIGHT.toFloat())
        builder.uniform("uPadPx", 0f)
        builder.uniform("uCornerRadii", halfMin, halfMin, halfMin, halfMin)
        builder.uniform("uRimWidthPx", 28f)
        builder.uniform("uRefractPx", 16f)
        builder.uniform("uDispersion", 0.18f)
        builder.uniform("uInlineBlurPx", 0f)
        builder.uniform("uPressProgress", 0f)
        builder.uniform(
            "uTintColor",
            SemanticTokens.surfaceGlassMuted.red,
            SemanticTokens.surfaceGlassMuted.green,
            SemanticTokens.surfaceGlassMuted.blue,
            SemanticTokens.surfaceGlassMuted.alpha,
        )
        builder.uniform("uVibrancy", PrimitiveTokens.vibrancySaturation)
        builder.uniform("uAdaptiveDarkStrength", darken)
    }

    /** Diagonal RGB gradient backdrop (saturated class of KyantParityGoldenTest). */
    private fun backdropImage(): Image {
        val surface = Surface.makeRasterN32Premul(WIDTH, HEIGHT)
        val paint = Paint().apply {
            shader = Shader.makeLinearGradient(
                0f,
                0f,
                WIDTH.toFloat(),
                HEIGHT.toFloat(),
                Gradient(
                    Gradient.Colors(
                        arrayOf(
                            Color4f(0.85f, 0.12f, 0.18f, 1f),
                            Color4f(0.10f, 0.55f, 0.95f, 1f),
                        ),
                        null,
                        FilterTileMode.CLAMP,
                    ),
                ),
            )
        }
        surface.canvas.drawRect(Rect.makeWH(WIDTH.toFloat(), HEIGHT.toFloat()), paint)
        val image = surface.makeImageSnapshot()
        surface.close()
        paint.shader?.close()
        paint.close()
        return image
    }

    // ------------------------------------------------------------------
    // Comparisons
    // ------------------------------------------------------------------

    private fun assertMseBelowLimit(left: Bitmap, right: Bitmap) {
        var squaredErrorSum = 0.0
        var maxAlphaDelta = 0
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                val a = left.getColor(x, y)
                val b = right.getColor(x, y)
                for (shift in CHANNEL_SHIFTS) {
                    val delta = ((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)
                    squaredErrorSum += (delta * delta).toDouble()
                }
                val alphaDelta = abs(((a shr 24) and 0xFF) - ((b shr 24) and 0xFF))
                if (alphaDelta > maxAlphaDelta) maxAlphaDelta = alphaDelta
            }
        }
        val mse = squaredErrorSum / (WIDTH * HEIGHT * CHANNEL_SHIFTS.size * LSB_SQUARED)
        assertTrue(
            mse < MSE_LIMIT,
            "layer-effect render diverged from child-shader reference: MSE=$mse (limit $MSE_LIMIT)",
        )
        assertTrue(
            maxAlphaDelta <= ALPHA_TOLERANCE_LSB,
            "alpha diverged beyond quantization noise: $maxAlphaDelta LSB",
        )
    }

    private fun assertCleanRender(pixels: Bitmap) {
        val center = pixels.getColor(WIDTH / 2, HEIGHT / 2)
        val rim = pixels.getColor(RIM_X, RIM_Y)
        assertTrue(center != rim, "center and rim identical — lens math not evaluating")
        assertTrue((center ushr 24) != 0, "alpha collapsed — composite lost its backdrop")
        assertEquals(1.0, (center ushr 24) / 255.0, 0.05, "center alpha must stay opaque")
    }

    private companion object {
        private const val WIDTH = 128
        private const val HEIGHT = 128
        private const val RIM_X = 12
        private const val RIM_Y = 12

        private const val MSE_LIMIT = 1.5e-3
        private const val ALPHA_TOLERANCE_LSB = 3
        private const val LSB_SQUARED = 255f * 255f
        private val CHANNEL_SHIFTS = intArrayOf(16, 8, 0)
    }
}
