package com.maxrave.simpmusic.ui.component

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Density
import com.maxrave.simpmusic.expect.ui.argbPixelsToImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.compose.ui.unit.LayoutDirection as UiLayoutDirection

/**
 * Pre-blurred lyric-line bitmaps for API 26–30 (#538 P4, issue §4.2/§4.3).
 *
 * Live `RenderEffect` blur does not exist below API 31, so distant lines
 * would otherwise render sharp (the documented `Modifier.blur` no-op). This
 * cache paints a line's laid-out text once into a 0.25× bitmap, blurs it
 * with a plain integer box blur on `Dispatchers.Default`, and hands back a
 * small LRU of bitmaps (< 1 MB) that the panel crossfades in with plain GPU
 * alpha — zero CPU blur per frame, zero RenderScript.
 *
 * Pixels are premultiplied ARGB (what [ImageBitmap.readPixels] returns), so
 * channel-wise averaging is the correct blur: white text on transparent
 * spreads without dark fringing.
 */
internal object LyricsLineBlurCache {
    private const val MAX_ENTRIES = 24

    // Lines are painted at quarter size; the blur radius scales with it.
    private const val PAINT_SCALE = 0.25f

    private val mutex = Mutex()
    private val lru = LinkedHashMap<String, ImageBitmap>()
    private val inFlight = mutableMapOf<String, CompletableDeferred<ImageBitmap>>()

    /**
     * The blurred bitmap for [layout] at [radiusPx] (bitmap pixels), painting
     * and blurring on first request. Concurrent requests for the same key
     * share one in-flight paint. Identity is (text, measured size, style
     * fingerprint, radius) — a resized panel simply misses and repaints.
     * The bitmap is padded by [radiusPx] on every side so blur halos are
     * not sliced at the text bounds; callers outset by the same amount.
     */
    suspend fun getOrBlurText(
        layout: TextLayoutResult,
        radiusPx: Int,
    ): ImageBitmap {
        val key = lineBlurCacheKey(layout, radiusPx)
        var await: CompletableDeferred<ImageBitmap>? = null
        var compute: CompletableDeferred<ImageBitmap>? = null
        mutex.withLock {
            val hit = lru.remove(key)
            if (hit != null) {
                lru[key] = hit
                return hit
            }
            val running = inFlight[key]
            if (running != null) {
                await = running
            } else {
                val deferred = CompletableDeferred<ImageBitmap>()
                inFlight[key] = deferred
                compute = deferred
            }
        }
        await?.let { return it.await() }
        val deferred = compute!!
        try {
            val blurred =
                withContext(Dispatchers.Default) {
                    paintAndBlur(layout, radiusPx)
                }
            mutex.withLock {
                lru.remove(key)
                if (lru.size >= MAX_ENTRIES) {
                    lru.keys.firstOrNull()?.let { lru.remove(it) }
                }
                lru[key] = blurred
                inFlight.remove(key)
            }
            deferred.complete(blurred)
            return blurred
        } catch (t: Throwable) {
            mutex.withLock { inFlight.remove(key) }
            deferred.completeExceptionally(t)
            throw t
        }
    }

    private fun paintAndBlur(
        layout: TextLayoutResult,
        radiusPx: Int,
    ): ImageBitmap {
        val textWidth = (layout.size.width * PAINT_SCALE).toInt().coerceAtLeast(1)
        val textHeight = (layout.size.height * PAINT_SCALE).toInt().coerceAtLeast(1)
        val width = textWidth + radiusPx * 2
        val height = textHeight + radiusPx * 2
        val bitmap = ImageBitmap(width, height)
        val canvas = Canvas(bitmap)
        CanvasDrawScope().draw(
            Density(1f),
            UiLayoutDirection.Ltr,
            canvas,
            Size(width.toFloat(), height.toFloat()),
        ) {
            scale(PAINT_SCALE, PAINT_SCALE, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                translate(
                    left = radiusPx / PAINT_SCALE,
                    top = radiusPx / PAINT_SCALE,
                ) {
                    drawText(layout, topLeft = androidx.compose.ui.geometry.Offset.Zero)
                }
            }
        }
        val pixels = IntArray(width * height)
        bitmap.readPixels(pixels)
        boxBlurArgb(pixels, width, height, radiusPx)
        return argbPixelsToImageBitmap(pixels, width, height)
    }
}

/** Cache identity for one laid-out line at one blur radius. */
internal fun lineBlurCacheKey(
    layout: TextLayoutResult,
    radiusPx: Int,
): String {
    val style = layout.layoutInput.style
    return buildString {
        append(layout.layoutInput.text)
        append('|')
        append(layout.size.width)
        append('x')
        append(layout.size.height)
        append('|')
        append(radiusPx)
        append('|')
        append(style.fontSize.toString())
        append('|')
        append(style.fontWeight?.weight ?: 0)
        append('|')
        append(style.lineHeight.toString())
        append('|')
        append(style.hashCode())
    }
}

/**
 * Bitmap-space blur radius for a dp radius: paint scale applies, every
 * positive radius gets at least one bitmap pixel.
 */
internal fun bitmapBlurRadiusPx(blurPx: Float): Int = if (blurPx <= 0f) 0 else (blurPx * 0.25f).toInt().coerceAtLeast(1)

/**
 * Three-pass box blur over premultiplied ARGB, in place. Each pass is a
 * sliding-window average (edges clamped); three passes approximate a
 * Gaussian closely enough for depth-of-field at 0.25×.
 */
internal fun boxBlurArgb(
    pixels: IntArray,
    width: Int,
    height: Int,
    radius: Int,
) {
    if (radius <= 0 || width <= 0 || height <= 0) return
    val tmp = IntArray(pixels.size)
    repeat(3) {
        boxBlurHorizontal(pixels, tmp, width, height, radius)
        boxBlurVertical(tmp, pixels, width, height, radius)
    }
}

private fun boxBlurHorizontal(
    src: IntArray,
    dst: IntArray,
    width: Int,
    height: Int,
    radius: Int,
) {
    val window = radius * 2 + 1
    for (y in 0 until height) {
        val row = y * width
        var sumA = 0L
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        for (x in -radius..radius) {
            val p = src[row + x.coerceIn(0, width - 1)].toLong()
            sumA += (p ushr 24) and 0xFF
            sumR += (p ushr 16) and 0xFF
            sumG += (p ushr 8) and 0xFF
            sumB += p and 0xFF
        }
        for (x in 0 until width) {
            dst[row + x] =
                ((sumA / window).toInt() shl 24) or
                ((sumR / window).toInt() shl 16) or
                ((sumG / window).toInt() shl 8) or
                (sumB / window).toInt()
            val exiting = src[row + (x - radius).coerceIn(0, width - 1)].toLong()
            val entering = src[row + (x + radius + 1).coerceIn(0, width - 1)].toLong()
            sumA += ((entering ushr 24) and 0xFF) - ((exiting ushr 24) and 0xFF)
            sumR += ((entering ushr 16) and 0xFF) - ((exiting ushr 16) and 0xFF)
            sumG += ((entering ushr 8) and 0xFF) - ((exiting ushr 8) and 0xFF)
            sumB += (entering and 0xFF) - (exiting and 0xFF)
        }
    }
}

private fun boxBlurVertical(
    src: IntArray,
    dst: IntArray,
    width: Int,
    height: Int,
    radius: Int,
) {
    val window = radius * 2 + 1
    for (x in 0 until width) {
        var sumA = 0L
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        for (y in -radius..radius) {
            val p = src[y.coerceIn(0, height - 1) * width + x].toLong()
            sumA += (p ushr 24) and 0xFF
            sumR += (p ushr 16) and 0xFF
            sumG += (p ushr 8) and 0xFF
            sumB += p and 0xFF
        }
        for (y in 0 until height) {
            dst[y * width + x] =
                ((sumA / window).toInt() shl 24) or
                ((sumR / window).toInt() shl 16) or
                ((sumG / window).toInt() shl 8) or
                (sumB / window).toInt()
            val exiting = src[(y - radius).coerceIn(0, height - 1) * width + x].toLong()
            val entering = src[(y + radius + 1).coerceIn(0, height - 1) * width + x].toLong()
            sumA += ((entering ushr 24) and 0xFF) - ((exiting ushr 24) and 0xFF)
            sumR += ((entering ushr 16) and 0xFF) - ((exiting ushr 16) and 0xFF)
            sumG += ((entering ushr 8) and 0xFF) - ((exiting ushr 8) and 0xFF)
            sumB += (entering and 0xFF) - (exiting and 0xFF)
        }
    }
}