package com.maxrave.simpmusic.expect.ui

import androidx.compose.ui.graphics.ImageBitmap
import com.streamify.graphics.telemetry.SovereignGpuLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.time.TimeSource

/**
 * Cross-platform 128×128 pre-blurred artwork cache for Now Playing (S24 Phase 3).
 *
 * Downscales the already-decoded Coil `ImageBitmap` to 128×128, runs pure-KMP
 * integer StackBlur + subtle saturation boost (1.18×) + luminance clamp
 * (`0.12..0.72`) on `Dispatchers.Default`, and caches up to [MAX_ENTRIES]
 * results (< 400 KB total) so per-frame draw cost is ~0.05 ms across every
 * tier (including API 26–30 and `Tier4_Safe`).
 */
internal object SovereignArtBlurCache {

    const val TARGET_SIZE = 128
    const val BLUR_RADIUS = 20
    private const val MAX_ENTRIES = 6

    private val cacheMutex = Mutex()
    private val lru = LinkedHashMap<String, ImageBitmap>()

    suspend fun getOrBlur(
        key: String,
        source: ImageBitmap,
    ): ImageBitmap {
        cacheMutex.withLock {
            val hit = lru.remove(key)
            if (hit != null) {
                lru[key] = hit
                SovereignGpuLog.d("artBlur hit key=${key.takeLast(24)}")
                return hit
            }
        }

        val mark = TimeSource.Monotonic.markNow()
        val blurred = withContext(Dispatchers.Default) {
            val scaled = source.toReadableBitmap(TARGET_SIZE, TARGET_SIZE)
            val pixels = IntArray(TARGET_SIZE * TARGET_SIZE)
            scaled.readPixels(pixels)
            stackBlurAndGradeArgb(
                pixels = pixels,
                width = TARGET_SIZE,
                height = TARGET_SIZE,
                radius = BLUR_RADIUS,
            )
            argbPixelsToImageBitmap(pixels, TARGET_SIZE, TARGET_SIZE)
        }
        val elapsedMs = mark.elapsedNow().inWholeMicroseconds / 1000.0
        SovereignGpuLog.d("artBlur miss key=${key.takeLast(24)} elapsedMs=$elapsedMs")

        cacheMutex.withLock {
            lru.remove(key)
            if (lru.size >= MAX_ENTRIES) {
                val eldest = lru.keys.firstOrNull()
                if (eldest != null) lru.remove(eldest)
            }
            lru[key] = blurred
        }
        return blurred
    }

    /**
     * Pure-Kotlin integer StackBlur followed by 1.18× saturation boost and
     * `0.12..0.72` luminance clamp so white/black covers keep overlay text legible.
     */
    internal fun stackBlurAndGradeArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
        radius: Int,
    ) {
        if (radius < 1 || width <= 0 || height <= 0 || pixels.size < width * height) return

        val wm = width - 1
        val hm = height - 1
        val wh = width * height
        val div = radius + radius + 1

        val r = IntArray(wh)
        val g = IntArray(wh)
        val b = IntArray(wh)
        val vmin = IntArray(max(width, height))

        var divsum = (div + 1) shr 1
        divsum *= divsum
        val dv = IntArray(256 * divsum)
        for (i in 0 until 256 * divsum) {
            dv[i] = i / divsum
        }

        var yi = 0
        var yw = 0
        val stack = Array(div) { IntArray(3) }
        val r1 = radius + 1

        for (y in 0 until height) {
            var rinsum = 0
            var ginsum = 0
            var binsum = 0
            var routsum = 0
            var goutsum = 0
            var boutsum = 0
            var rsum = 0
            var gsum = 0
            var bsum = 0

            for (i in -radius..radius) {
                val p = pixels[yi + min(wm, max(i, 0))]
                val sir = stack[i + radius]
                sir[0] = (p and 0xff0000) shr 16
                sir[1] = (p and 0x00ff00) shr 8
                sir[2] = p and 0x0000ff
                val rbs = r1 - abs(i)
                rsum += sir[0] * rbs
                gsum += sir[1] * rbs
                bsum += sir[2] * rbs
                if (i > 0) {
                    rinsum += sir[0]
                    ginsum += sir[1]
                    binsum += sir[2]
                } else {
                    routsum += sir[0]
                    goutsum += sir[1]
                    boutsum += sir[2]
                }
            }
            var stackpointer = radius
            for (x in 0 until width) {
                r[yi] = dv[rsum]
                g[yi] = dv[gsum]
                b[yi] = dv[bsum]

                rsum -= routsum
                gsum -= goutsum
                bsum -= boutsum

                val stackstart = stackpointer - radius + div
                val sir = stack[stackstart % div]
                routsum -= sir[0]
                goutsum -= sir[1]
                boutsum -= sir[2]

                if (y == 0) {
                    vmin[x] = min(x + radius + 1, wm)
                }
                val p = pixels[yw + vmin[x]]
                sir[0] = (p and 0xff0000) shr 16
                sir[1] = (p and 0x00ff00) shr 8
                sir[2] = p and 0x0000ff

                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]

                rsum += rinsum
                gsum += ginsum
                bsum += binsum

                stackpointer = (stackpointer + 1) % div
                val sirNext = stack[stackpointer % div]
                routsum += sirNext[0]
                goutsum += sirNext[1]
                boutsum += sirNext[2]
                rinsum -= sirNext[0]
                ginsum -= sirNext[1]
                binsum -= sirNext[2]
                yi++
            }
            yw += width
        }

        for (x in 0 until width) {
            var rinsum = 0
            var ginsum = 0
            var binsum = 0
            var routsum = 0
            var goutsum = 0
            var boutsum = 0
            var rsum = 0
            var gsum = 0
            var bsum = 0
            var yp = -radius * width
            for (i in -radius..radius) {
                yi = max(0, yp) + x
                val sir = stack[i + radius]
                sir[0] = r[yi]
                sir[1] = g[yi]
                sir[2] = b[yi]
                val rbs = r1 - abs(i)
                rsum += r[yi] * rbs
                gsum += g[yi] * rbs
                bsum += b[yi] * rbs
                if (i > 0) {
                    rinsum += sir[0]
                    ginsum += sir[1]
                    binsum += sir[2]
                } else {
                    routsum += sir[0]
                    goutsum += sir[1]
                    boutsum += sir[2]
                }
                if (i < hm) {
                    yp += width
                }
            }
            yi = x
            var stackpointer = radius
            for (y in 0 until height) {
                val red = dv[rsum] / 255f
                val green = dv[gsum] / 255f
                val blue = dv[bsum] / 255f

                // 1.18x saturation boost + 0.12..0.72 luminance clamp
                val luma = 0.2126f * red + 0.7152f * green + 0.0722f * blue
                val sat = 1.18f
                var sr = (luma + (red - luma) * sat).coerceIn(0f, 1f)
                var sg = (luma + (green - luma) * sat).coerceIn(0f, 1f)
                var sb = (luma + (blue - luma) * sat).coerceIn(0f, 1f)

                val clampedLuma = (0.2126f * sr + 0.7152f * sg + 0.0722f * sb)
                if (clampedLuma > 0.72f && clampedLuma > 1e-4f) {
                    val scale = 0.72f / clampedLuma
                    sr *= scale
                    sg *= scale
                    sb *= scale
                } else if (clampedLuma < 0.12f) {
                    val boost = 0.12f - clampedLuma
                    sr = (sr + boost).coerceIn(0f, 1f)
                    sg = (sg + boost).coerceIn(0f, 1f)
                    sb = (sb + boost).coerceIn(0f, 1f)
                }

                val outR = (sr * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outG = (sg * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outB = (sb * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[yi] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB

                rsum -= routsum
                gsum -= goutsum
                bsum -= boutsum

                val stackstart = stackpointer - radius + div
                val sir = stack[stackstart % div]
                routsum -= sir[0]
                goutsum -= sir[1]
                boutsum -= sir[2]

                if (x == 0) {
                    vmin[y] = min(y + r1, hm) * width
                }
                val p = x + vmin[y]
                sir[0] = r[p]
                sir[1] = g[p]
                sir[2] = b[p]

                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]

                rsum += rinsum
                gsum += ginsum
                bsum += binsum

                stackpointer = (stackpointer + 1) % div
                val sirNext = stack[stackpointer]
                routsum += sirNext[0]
                goutsum += sirNext[1]
                boutsum += sirNext[2]
                rinsum -= sirNext[0]
                ginsum -= sirNext[1]
                binsum -= sirNext[2]
                yi += width
            }
        }
    }
}
