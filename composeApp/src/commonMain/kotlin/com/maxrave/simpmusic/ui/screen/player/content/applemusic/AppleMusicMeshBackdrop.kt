package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.expect.ui.argbPixelsToImageBitmap
import com.maxrave.simpmusic.expect.ui.toReadableBitmap
import com.maxrave.simpmusic.extension.smoothScrimBrush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/*
 * The page behind the Apple Music MAIN view: the artwork's own colours reduced to a mesh and hung
 * from where the artwork stops. The colour directly under the picture is the colour the picture
 * ended on, so there is no join to hide.
 *
 * How it is built:
 *  - the artwork is averaged into a MESH_GRID square of means, read bottom-up, so row 0 is its
 *    bottom edge;
 *  - every row but row 0 is shifted sideways by a seeded amount, and mirrored half the time. A flip
 *    alone reads as a reflection on a cover with a face or a logo in it; the shift breaks that
 *    without putting any two colours side by side that were not neighbours in the artwork;
 *  - the grid is resampled in linear RGB with smoothstep and pre-blurred with a 2-pass separable
 *    clamp-to-edge Gaussian into a small aspect-matched texture (48×96 portrait / 96×48 landscape),
 *    then drawn with dithered hardware bilinear upscaling—avoiding any full-screen GPU blur pass.
 * Proportions survive on purpose: a cover that is mostly black leaves a mostly black page.
 */

/**
 * A mesh read off one artwork: a small texture, stretched by the sampler when it is drawn, how
 * bright the artwork's top band is (0..1), which sets the wash under the status bar, and that top band
 * as one row left where it stands ([topEdge]), for holding above the artwork's top edge.
 */
@Immutable
internal class AppleMusicMesh(
    val image: ImageBitmap,
    val topLuminance: Float,
    val topEdge: ImageBitmap,
)

/**
 * The mesh for [artwork], or null until one has been read. [seed] fixes the sideways shift, so the
 * same artwork always lands in the same arrangement. The previous mesh stays until the new one is
 * ready, so a skip crossfades between two colourings instead of flashing the fallback between them.
 */
private data class MeshCacheKey(
    val artwork: ImageBitmap,
    val seed: Int,
    val isLandscape: Boolean,
)

internal object AppleMusicMeshCache {
    private const val MAX_ENTRIES = 8
    private val entries = LinkedHashMap<MeshCacheKey, AppleMusicMesh>()
    private val order = ArrayDeque<MeshCacheKey>()

    fun get(
        artwork: ImageBitmap,
        seed: Int,
        isLandscape: Boolean,
    ): AppleMusicMesh? = entries[MeshCacheKey(artwork, seed, isLandscape)]

    fun put(
        artwork: ImageBitmap,
        seed: Int,
        isLandscape: Boolean,
        mesh: AppleMusicMesh,
    ) {
        val key = MeshCacheKey(artwork, seed, isLandscape)
        if (entries.containsKey(key)) {
            entries[key] = mesh
            order.remove(key)
            order.addLast(key)
            return
        }
        if (order.size >= MAX_ENTRIES) {
            order.removeFirstOrNull()?.let { entries.remove(it) }
        }
        order.addLast(key)
        entries[key] = mesh
    }
}

@Composable
internal fun rememberAppleMusicMesh(
    artwork: ImageBitmap?,
    seed: Int,
    isLandscape: Boolean = false,
): AppleMusicMesh? {
    var mesh by remember(artwork, seed, isLandscape) {
        mutableStateOf(artwork?.let { AppleMusicMeshCache.get(it, seed, isLandscape) })
    }
    LaunchedEffect(artwork, seed, isLandscape) {
        val source = artwork ?: return@LaunchedEffect
        AppleMusicMeshCache.get(source, seed, isLandscape)?.let {
            mesh = it
            return@LaunchedEffect
        }
        // No suspension inside meshOf, so nothing here can swallow a cancellation.
        val read = withContext(Dispatchers.Default) { runCatching { meshOf(source, seed, isLandscape) }.getOrNull() }
        if (read != null) {
            AppleMusicMeshCache.put(source, seed, isLandscape, read)
            mesh = read
        }
    }
    return mesh
}

/**
 * Shared cross-instance controller + offscreen 0.25x [GraphicsLayer] for [AppleMusicMeshBackdrop],
 * so 2-3 simultaneous backdrop slots record once per frame instead of N times during crossfades.
 */
internal class AppleMusicMeshBackdropState(
    internal val layer: GraphicsLayer,
) {
    var shown by mutableStateOf<AppleMusicMesh?>(null)
    var incoming by mutableStateOf<AppleMusicMesh?>(null)
    val fade = Animatable(0f)

    private val drawPaint = Paint()
    private var cachedScrimHeight: Float = -1f
    private var cachedScrimBrush: Brush? = null
    private var lastShown: AppleMusicMesh? = null
    private var lastIncoming: AppleMusicMesh? = null
    private var lastFadeValue: Float = -1f
    private var lastSeamY: Float = -1f
    private var lastTopHoldY: Float = -1f
    private var lastSize: Size = Size.Unspecified

    fun draw(
        scope: DrawScope,
        seam: Dp,
        topHold: Dp,
    ) = with(scope) {
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        if (w <= 0 || h <= 0) return
        val qSize = quantizedAmbientSize(w, h)
        val scaleYDown = qSize.height.toFloat() / size.height.coerceAtLeast(1f)
        val scaleXUp = size.width / qSize.width.toFloat().coerceAtLeast(1f)
        val scaleYUp = size.height / qSize.height.toFloat().coerceAtLeast(1f)
        val seamY = seam.toPx().coerceIn(0f, size.height)
        val topHoldY = topHold.toPx().coerceIn(0f, seamY)
        val fadeVal = fade.value
        val activeIncoming = incoming
        val activeShown = shown
        val needsRecord =
            lastSize != size ||
                lastShown !== activeShown ||
                lastIncoming !== activeIncoming ||
                (activeIncoming != null && lastFadeValue != fadeVal) ||
                lastSeamY != seamY ||
                lastTopHoldY != topHoldY
        if (needsRecord) {
            lastSize = size
            lastShown = activeShown
            lastIncoming = activeIncoming
            lastFadeValue = fadeVal
            lastSeamY = seamY
            lastTopHoldY = topHoldY
            val scrimBrush =
                if (cachedScrimBrush != null && cachedScrimHeight == size.height) {
                    cachedScrimBrush!!
                } else {
                    smoothScrimBrush(
                        from = Color.Black.copy(alpha = 0.06f),
                        to = Color.Black.copy(alpha = 0.30f),
                    ).also {
                        cachedScrimHeight = size.height
                        cachedScrimBrush = it
                    }
                }
            layer.record(size = qSize) {
                val scaledSeamY = seamY * scaleYDown
                val scaledTopHoldY = topHoldY * scaleYDown
                activeShown?.let { drawMesh(it, scaledSeamY, scaledTopHoldY, alpha = 1f, paint = drawPaint) }
                activeIncoming?.let { drawMesh(it, scaledSeamY, scaledTopHoldY, alpha = fadeVal, paint = drawPaint) }
                drawRect(brush = scrimBrush)
            }
        }
        scale(scaleXUp, scaleYUp, Offset.Zero) {
            drawLayer(layer)
        }
    }
}

@Composable
internal fun rememberAppleMusicMeshBackdropState(mesh: AppleMusicMesh?): AppleMusicMeshBackdropState {
    val graphicsContext = LocalGraphicsContext.current
    val state = remember(graphicsContext) {
        AppleMusicMeshBackdropState(graphicsContext.createGraphicsLayer())
    }
    DisposableEffect(graphicsContext, state) {
        onDispose { graphicsContext.releaseGraphicsLayer(state.layer) }
    }
    LaunchedEffect(mesh, state) {
        val next = mesh ?: return@LaunchedEffect
        state.incoming?.let { state.shown = it }
        state.incoming = null
        val current = state.shown
        if (next === current) return@LaunchedEffect
        if (current == null) {
            state.shown = next
            return@LaunchedEffect
        }
        state.incoming = next
        state.fade.snapTo(0f)
        state.fade.animateTo(1f, tween(durationMillis = MESH_FADE_MS, easing = FastOutSlowInEasing))
        state.shown = next
        state.incoming = null
    }
    return state
}

/**
 * [mesh] hung from [seam], the Y where the artwork's bottom edge sits: above it the mesh's first row
 * is held (that stretch is behind the artwork, which dissolves into it), below it the mesh fills the
 * rest of the page. A new mesh crossfades in over [MESH_FADE_MS].
 *
 * A non-zero [topHold] mirrors that at the top: down to it, the artwork's own top band is held
 * instead, for an artwork whose top edge dissolves into it. It hands over to the bottom row somewhere
 * the artwork is fully opaque, so the change never shows.
 */
@Composable
internal fun AppleMusicMeshBackdrop(
    mesh: AppleMusicMesh?,
    seam: Dp,
    modifier: Modifier = Modifier,
    topHold: Dp = 0.dp,
    sharedState: AppleMusicMeshBackdropState? = null,
) {
    if (sharedState != null) {
        Box(
            modifier =
                modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .drawBehind {
                        sharedState.draw(this, seam = seam, topHold = topHold)
                    },
        )
        return
    }
    // Two meshes rather than one animated colour: what crossfades here is a pair of pictures, and
    // the outgoing one has to stay drawable until the fade has finished with it.
    var shown by remember { mutableStateOf(mesh) }
    var incoming by remember { mutableStateOf<AppleMusicMesh?>(null) }
    val fade = remember { Animatable(0f) }

    LaunchedEffect(mesh) {
        val next = mesh ?: return@LaunchedEffect
        // A change mid-fade: what was fading in has been on screen a while, so it is what the new
        // one fades FROM. Restarting from the mesh before it would never let a quick skip settle.
        incoming?.let { shown = it }
        incoming = null
        val current = shown
        if (next === current) return@LaunchedEffect
        if (current == null) {
            shown = next
            return@LaunchedEffect
        }
        incoming = next
        fade.snapTo(0f)
        fade.animateTo(1f, tween(MESH_FADE_MS, easing = FastOutSlowInEasing))
        shown = next
        incoming = null
    }

    val drawPaint =
        remember {
            Paint().apply {
                filterQuality = FilterQuality.Low
            }
        }

    val scrimBrush =
        remember {
            smoothScrimBrush(from = Color.Black.copy(alpha = 0.06f), to = Color.Black.copy(alpha = 0.30f))
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                // Opaque floor under the drawn mesh.
                .background(MeshFallback)
                .drawWithCache {
                    val qSize = quantizedAmbientSize(size.width.roundToInt(), size.height.roundToInt())
                    val scaleYDown = qSize.height.toFloat() / size.height.coerceAtLeast(1f)
                    val scaleXUp = size.width / qSize.width.toFloat().coerceAtLeast(1f)
                    val scaleYUp = size.height / qSize.height.toFloat().coerceAtLeast(1f)
                    val ambientLayer = obtainGraphicsLayer()
                    var lastShown: AppleMusicMesh? = null
                    var lastSeamY = -1f
                    var lastTopHoldY = -1f

                    onDrawBehind {
                        val seamY = seam.toPx().coerceIn(0f, size.height)
                        val topHoldY = topHold.toPx().coerceIn(0f, seamY)
                        if (incoming != null || lastShown !== shown || lastSeamY != seamY || lastTopHoldY != topHoldY) {
                            lastShown = shown
                            lastSeamY = seamY
                            lastTopHoldY = topHoldY
                            ambientLayer.record(size = qSize) {
                                val scaledSeamY = seamY * scaleYDown
                                val scaledTopHoldY = topHoldY * scaleYDown
                                shown?.let { drawMesh(it, scaledSeamY, scaledTopHoldY, alpha = 1f, paint = drawPaint) }
                                incoming?.let { drawMesh(it, scaledSeamY, scaledTopHoldY, alpha = fade.value, paint = drawPaint) }
                                drawRect(brush = scrimBrush)
                            }
                        }
                        scale(scaleXUp, scaleYUp, Offset.Zero) {
                            drawLayer(ambientLayer)
                        }
                    }
                },
    )
}

internal fun quantizedAmbientSize(
    widthPx: Int,
    heightPx: Int,
    scale: Float = 0.25f,
    quantizeStep: Int = 16,
): IntSize {
    val rawW = (widthPx * scale).roundToInt().coerceAtLeast(1)
    val rawH = (heightPx * scale).roundToInt().coerceAtLeast(1)
    val qW = ((rawW + quantizeStep - 1) / quantizeStep) * quantizeStep
    val qH = ((rawH + quantizeStep - 1) / quantizeStep) * quantizeStep
    return IntSize(qW.coerceAtLeast(1), qH.coerceAtLeast(1))
}

internal data class MeshDrawBounds(
    val width: Int,
    val height: Int,
    val seam: Int,
    val topHold: Int,
    val bottomHeight: Int,
)

internal fun computeMeshDrawBounds(
    targetWidthPx: Float,
    targetHeightPx: Float,
    seamY: Float,
    topHoldY: Float,
): MeshDrawBounds {
    val width = targetWidthPx.roundToInt().coerceAtLeast(1)
    val height = targetHeightPx.roundToInt().coerceAtLeast(1)
    val seam = seamY.roundToInt().coerceIn(0, height)
    val topHold = topHoldY.roundToInt().coerceIn(0, seam)
    val bottomHeight = (height - seam).coerceAtLeast(1)
    return MeshDrawBounds(width = width, height = height, seam = seam, topHold = topHold, bottomHeight = bottomHeight)
}

private fun DrawScope.drawMesh(
    mesh: AppleMusicMesh,
    seamY: Float,
    topHoldY: Float,
    alpha: Float,
    paint: Paint,
) {
    if (alpha <= 0.001f) return
    val bounds = computeMeshDrawBounds(size.width, size.height, seamY, topHoldY)
    val texW = mesh.image.width
    val texH = mesh.image.height
    drawIntoCanvas { canvas ->
        paint.alpha = alpha
        if (bounds.topHold > 0) {
            canvas.drawImageRect(
                image = mesh.topEdge,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(texW, 1),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(bounds.width, bounds.topHold),
                paint = paint,
            )
        }
        if (bounds.seam > bounds.topHold) {
            canvas.drawImageRect(
                image = mesh.image,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(texW, 1),
                dstOffset = IntOffset(0, bounds.topHold),
                dstSize = IntSize(bounds.width, bounds.seam - bounds.topHold),
                paint = paint,
            )
        }
        canvas.drawImageRect(
            image = mesh.image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(texW, texH),
            dstOffset = IntOffset(0, bounds.seam),
            dstSize = IntSize(bounds.width, bounds.bottomHeight),
            paint = paint,
        )
    }
}

private fun meshOf(
    artwork: ImageBitmap,
    seed: Int,
    isLandscape: Boolean = false,
): AppleMusicMesh? {
    if (artwork.width < 1 || artwork.height < 1) return null
    // Averaged down to 36 cells, so resolution buys nothing. The height keeps the artwork's own
    // aspect: squashing one axis would reweight which part of the frame each cell is made of.
    val width = MESH_SOURCE_PX
    val height = (MESH_SOURCE_PX.toLong() * artwork.height / artwork.width).toInt().coerceIn(1, MESH_SOURCE_PX * 2)
    val pixels = IntArray(width * height)
    artwork.toReadableBitmap(width, height).readPixels(pixels)

    val cols = MESH_GRID
    val rows = MESH_GRID
    val cells = cols * rows
    val red = LongArray(cells)
    val green = LongArray(cells)
    val blue = LongArray(cells)
    val count = IntArray(cells)
    for (y in 0 until height) {
        // Flipped as it is read: row 0 of the grid is the artwork's bottom edge.
        val rowBase = ((height - 1 - y) * rows / height) * cols
        for (x in 0 until width) {
            val cell = rowBase + x * cols / width
            val pixel = pixels[y * width + x]
            red[cell] += ((pixel shr 16) and 0xFF).toLong()
            green[cell] += ((pixel shr 8) and 0xFF).toLong()
            blue[cell] += (pixel and 0xFF).toLong()
            count[cell]++
        }
    }
    val grid =
        IntArray(cells) { cell ->
            val n = count[cell].coerceAtLeast(1)
            argb((red[cell] / n).toInt(), (green[cell] / n).toInt(), (blue[cell] / n).toInt()).lifted()
        }
    // The grid's last row is the artwork's top band, read before any lifting.
    val topRow = (rows - 1) * cols until rows * cols
    val topPixels = topRow.sumOf { count[it].toLong() }.coerceAtLeast(1L)
    val topLuminance =
        (topRow.sumOf { 0.2126 * red[it] + 0.7152 * green[it] + 0.0722 * blue[it] } / topPixels / 255.0).toFloat().coerceIn(0f, 1f)

    val texW = if (isLandscape) MESH_TEX_LONG else MESH_TEX_SHORT
    val texH = if (isLandscape) MESH_TEX_SHORT else MESH_TEX_LONG

    val linearMesh = grid.rotatedBelowSeam(cols, rows, seed).resampledLinear(cols, rows, texW, texH)
    val blurredPixels = blurLinearMeshToArgb(linearMesh, texW, texH)
    val image = argbPixelsToImageBitmap(blurredPixels, texW, texH)

    // The top band before any shifting: held above the artwork's top edge, it has to meet the picture
    // colour for colour, and every row but row 0 is carried sideways below.
    val topLinear = grid.copyOfRange((rows - 1) * cols, rows * cols).resampledLinear(cols, 1, texW, 1)
    val topBlurredPixels = blurLinearMeshToArgb(topLinear, texW, 1)
    val topEdge = argbPixelsToImageBitmap(topBlurredPixels, texW, 1)
    return AppleMusicMesh(image, topLuminance, topEdge)
}

// Every row but the seam row, carried sideways by one seeded amount and mirrored half the time.
// A cyclic shift keeps each cell's neighbours, so no colour boundary is invented.
private fun IntArray.rotatedBelowSeam(
    cols: Int,
    rows: Int,
    seed: Int,
): IntArray {
    if (rows <= 1) return this
    val random = Random(seed)
    val mirror = random.nextBoolean()
    val shift = random.nextInt(cols)
    val out = copyOf()
    for (row in 1 until rows) {
        val base = row * cols
        for (x in 0 until cols) {
            val src = if (mirror) cols - 1 - x else x
            out[base + x] = this[base + (src + shift) % cols]
        }
    }
    return out
}

// Smoothstep between control points in linear RGB (srgb^2): avoids gamma-space muddy greys
// and prepares the float buffer directly for blurLinearMeshToArgb.
internal fun IntArray.resampledLinear(
    cols: Int,
    rows: Int,
    outW: Int,
    outH: Int,
): FloatArray {
    val linR = FloatArray(cols * rows)
    val linG = FloatArray(cols * rows)
    val linB = FloatArray(cols * rows)
    for (i in 0 until cols * rows) {
        val c = this[i]
        val r = ((c shr 16) and 0xFF) / 255f
        val g = ((c shr 8) and 0xFF) / 255f
        val b = (c and 0xFF) / 255f
        linR[i] = r * r
        linG[i] = g * g
        linB[i] = b * b
    }
    val out = FloatArray(outW * outH * 3)
    for (ty in 0 until outH) {
        val fy = (ty + 0.5f) / outH * rows - 0.5f
        val y0 = floor(fy).toInt().coerceIn(0, rows - 1)
        val y1 = (y0 + 1).coerceAtMost(rows - 1)
        val wy = smoothstep(fy - y0)
        for (tx in 0 until outW) {
            val fx = (tx + 0.5f) / outW * cols - 0.5f
            val x0 = floor(fx).toInt().coerceIn(0, cols - 1)
            val x1 = (x0 + 1).coerceAtMost(cols - 1)
            val wx = smoothstep(fx - x0)

            val i00 = y0 * cols + x0
            val i10 = y0 * cols + x1
            val i01 = y1 * cols + x0
            val i11 = y1 * cols + x1

            val outIdx = (ty * outW + tx) * 3
            out[outIdx] = bilerp(linR[i00], linR[i10], linR[i01], linR[i11], wx, wy)
            out[outIdx + 1] = bilerp(linG[i00], linG[i10], linG[i01], linG[i11], wx, wy)
            out[outIdx + 2] = bilerp(linB[i00], linB[i10], linB[i01], linB[i11], wx, wy)
        }
    }
    return out
}

private fun bilerp(
    c00: Float,
    c10: Float,
    c01: Float,
    c11: Float,
    wx: Float,
    wy: Float,
): Float {
    val top = c00 + (c10 - c00) * wx
    val bottom = c01 + (c11 - c01) * wx
    return top + (bottom - top) * wy
}

private fun smoothstep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/**
 * Runs a 2-pass separable clamp-to-edge Gaussian blur directly in linear RGB ([srcLinearRgb],
 * values in `0f..1f` as `srgb^2`), then converts back to sRGB (`sqrt`) and packs to ARGB_8888.
 */
internal fun blurLinearMeshToArgb(
    srcLinearRgb: FloatArray,
    w: Int = MESH_TEX_SHORT,
    h: Int = MESH_TEX_LONG,
): IntArray {
    val tmp = FloatArray(w * h * 3)
    val dst = IntArray(w * h)
    val kernel = GAUSSIAN_KERNEL

    // Pass 1: Horizontal (clamp-to-edge)
    for (y in 0 until h) {
        val rowBase = y * w
        for (x in 0 until w) {
            var r = 0f
            var g = 0f
            var b = 0f
            for (k in -BLUR_RADIUS..BLUR_RADIUS) {
                val sx = (x + k).coerceIn(0, w - 1)
                val idx = (rowBase + sx) * 3
                val weight = kernel[k + BLUR_RADIUS]
                r += srcLinearRgb[idx] * weight
                g += srcLinearRgb[idx + 1] * weight
                b += srcLinearRgb[idx + 2] * weight
            }
            val outIdx = (rowBase + x) * 3
            tmp[outIdx] = r
            tmp[outIdx + 1] = g
            tmp[outIdx + 2] = b
        }
    }

    // Pass 2: Vertical (clamp-to-edge) + Linear->sRGB (sqrt) pack to ARGB_8888
    for (y in 0 until h) {
        val rowBase = y * w
        for (x in 0 until w) {
            var r = 0f
            var g = 0f
            var b = 0f
            for (k in -BLUR_RADIUS..BLUR_RADIUS) {
                val sy = (y + k).coerceIn(0, h - 1)
                val idx = (sy * w + x) * 3
                val weight = kernel[k + BLUR_RADIUS]
                r += tmp[idx] * weight
                g += tmp[idx + 1] * weight
                b += tmp[idx + 2] * weight
            }
            val ri = (sqrt(r.coerceIn(0f, 1f)) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (sqrt(g.coerceIn(0f, 1f)) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (sqrt(b.coerceIn(0f, 1f)) * 255f + 0.5f).toInt().coerceIn(0, 255)
            dst[rowBase + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
    }
    return dst
}

private fun argb(
    red: Int,
    green: Int,
    blue: Int,
): Int = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue

// The one liberty taken with the colours: averaging greys a block (the mean of a red stripe and the
// black around it is a dull maroon), so saturation gets back roughly what averaging took, and
// lightness is floored just off pure black. Neither touches the proportions.
private fun Int.lifted(): Int {
    val r = ((this shr 16) and 0xFF) / 255f
    val g = ((this shr 8) and 0xFF) / 255f
    val b = (this and 0xFF) / 255f
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val lightness = (maxC + minC) / 2f
    val delta = maxC - minC
    if (delta == 0f) {
        val grey = (lightness.coerceAtLeast(MESH_FLOOR) * 255f).roundToInt()
        return argb(grey, grey, grey)
    }
    val saturation = delta / (1f - abs(2f * lightness - 1f))
    val hue =
        when (maxC) {
            r -> ((g - b) / delta).mod(6f)
            g -> (b - r) / delta + 2f
            else -> (r - g) / delta + 4f
        } * 60f
    val color = Color.hsl(hue, (saturation * MESH_VIBRANCE).coerceIn(0f, 1f), lightness.coerceIn(MESH_FLOOR, 1f))
    return argb((color.red * 255f).roundToInt(), (color.green * 255f).roundToInt(), (color.blue * 255f).roundToInt())
}

/** How many cells across the mesh is: enough that a cover's layout survives, few enough that nothing recognisable does. */
private const val MESH_GRID = 6

/** Aspect-matched texture dimensions (48×96 portrait, 96×48 landscape) for pre-blurred mesh. */
internal const val MESH_TEX_SHORT = 48
internal const val MESH_TEX_LONG = 96

private const val BLUR_RADIUS = 8
private const val BLUR_SIGMA = 4.2f

private val GAUSSIAN_KERNEL: FloatArray =
    FloatArray(BLUR_RADIUS * 2 + 1).also { k ->
        var sum = 0f
        val twoSigmaSq = 2f * BLUR_SIGMA * BLUR_SIGMA
        for (i in -BLUR_RADIUS..BLUR_RADIUS) {
            val w = exp(-(i * i) / twoSigmaSq)
            k[i + BLUR_RADIUS] = w
            sum += w
        }
        for (i in k.indices) k[i] /= sum
    }

/** What the artwork is read at before it is averaged — a whole multiple of [MESH_GRID]. */
private const val MESH_SOURCE_PX = 120

private const val MESH_VIBRANCE = 1.12f
private const val MESH_FLOOR = 0.045f

/** How long the page takes to change colour on a skip: long enough to read as a change, not a cut. */
private const val MESH_FADE_MS = 900

/** Drawn only until an artwork has been read. */
private val MeshFallback = Color(0xFF121212)