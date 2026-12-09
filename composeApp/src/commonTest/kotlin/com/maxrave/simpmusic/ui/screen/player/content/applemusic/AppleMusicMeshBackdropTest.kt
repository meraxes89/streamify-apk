package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppleMusicMeshBackdropTest {
    @Test
    fun blurLinearMeshPreservesSolidColorWithoutEdgeVignette() {
        val w = MESH_TEX_SHORT
        val h = MESH_TEX_LONG
        // Solid sRGB (0x80, 0x40, 0xC0) -> linear (srgb^2)
        val rLin = (0x80 / 255f) * (0x80 / 255f)
        val gLin = (0x40 / 255f) * (0x40 / 255f)
        val bLin = (0xC0 / 255f) * (0xC0 / 255f)
        val src = FloatArray(w * h * 3)
        for (i in 0 until w * h) {
            src[i * 3] = rLin
            src[i * 3 + 1] = gLin
            src[i * 3 + 2] = bLin
        }

        val out = blurLinearMeshToArgb(src, w, h)
        assertEquals(w * h, out.size)

        // Corner, edge, and center must all stay identical (clamp-to-edge, no dark border vignette)
        val expected = (0xFF shl 24) or (0x80 shl 16) or (0x40 shl 8) or 0xC0
        assertEquals(expected, out[0])
        assertEquals(expected, out[w - 1])
        assertEquals(expected, out[(h / 2) * w])
        assertEquals(expected, out[(h / 2) * w + w / 2])
        assertEquals(expected, out[w * h - 1])
    }

    @Test
    fun blurLinearMeshBlendsInLinearRgbWithoutMuddySeam() {
        val w = MESH_TEX_SHORT
        val h = MESH_TEX_LONG
        val src = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = (y * w + x) * 3
                if (x < w / 2) {
                    src[idx] = 1f // pure red
                } else {
                    src[idx + 2] = 1f // pure blue
                }
            }
        }

        val out = blurLinearMeshToArgb(src, w, h)
        val seamPixel = out[(h / 2) * w + (w / 2)]
        val r = (seamPixel shr 16) and 0xFF
        val g = (seamPixel shr 8) and 0xFF
        val b = seamPixel and 0xFF

        // In linear RGB, 50/50 red+blue averages to ~0.5 linear -> sqrt(0.5)*255 ~= 180 (not ~128).
        assertEquals(0xFF, (seamPixel ushr 24) and 0xFF)
        assertTrue(r >= 150 && b >= 150, "linear RGB blend should stay bright at seam, got r=$r b=$b")
        assertEquals(0, g)
    }

    @Test
    fun resampledLinearAndTopEdgeProduceExpectedSizes() {
        val cols = 6
        val rows = 6
        val grid =
            IntArray(cols * rows) { idx ->
                if (idx < cols * 3) 0xFFCC2222.toInt() else 0xFF2244CC.toInt()
            }

        val mainLinear = grid.resampledLinear(cols, rows, MESH_TEX_SHORT, MESH_TEX_LONG)
        assertEquals(MESH_TEX_SHORT * MESH_TEX_LONG * 3, mainLinear.size)
        val mainPixels = blurLinearMeshToArgb(mainLinear, MESH_TEX_SHORT, MESH_TEX_LONG)
        assertEquals(MESH_TEX_SHORT * MESH_TEX_LONG, mainPixels.size)

        val topRow = grid.copyOfRange((rows - 1) * cols, rows * cols)
        val topLinear = topRow.resampledLinear(cols, 1, MESH_TEX_SHORT, 1)
        assertEquals(MESH_TEX_SHORT * 3, topLinear.size)
        val topPixels = blurLinearMeshToArgb(topLinear, MESH_TEX_SHORT, 1)
        assertEquals(MESH_TEX_SHORT, topPixels.size)
        assertEquals(0xFF, (topPixels[0] ushr 24) and 0xFF)
    }

    @Test
    fun quantizedAmbientSizeRoundsDownToQuarterAndAlignsToStep() {
        val q = quantizedAmbientSize(widthPx = 1080, heightPx = 2400)
        // 1080 * 0.25 = 270 -> ceil-aligned to 16 = 272; 2400 * 0.25 = 600 -> ceil-aligned to 16 = 608
        assertEquals(272, q.width)
        assertEquals(608, q.height)

        val tiny = quantizedAmbientSize(widthPx = 0, heightPx = 0)
        assertEquals(16, tiny.width)
        assertEquals(16, tiny.height)
    }

    @Test
    fun appleMusicGradientStopsMatchGradientColorAtEndpointsAndMidpoint() {
        val seed = androidx.compose.ui.graphics.Color(0xFF4488CC)
        val (top, mid, bottom) = appleMusicGradientStops(seed)
        assertEquals(appleMusicGradientColorAt(seed, 0f), top)
        assertEquals(appleMusicGradientColorAt(seed, 0.48f), mid)
        assertEquals(appleMusicGradientColorAt(seed, 1f), bottom)
    }

    @Test
    fun appleMusicMeshCacheStoresAndRetrievesByArtworkSeedAndOrientation() {
        val imgA = androidx.compose.ui.graphics.ImageBitmap(4, 4)
        val imgB = androidx.compose.ui.graphics.ImageBitmap(4, 4)
        val meshA = AppleMusicMesh(image = imgA, topLuminance = 0.5f, topEdge = imgA)
        val meshB = AppleMusicMesh(image = imgB, topLuminance = 0.8f, topEdge = imgB)

        AppleMusicMeshCache.put(imgA, seed = 1, isLandscape = false, mesh = meshA)
        AppleMusicMeshCache.put(imgB, seed = 1, isLandscape = true, mesh = meshB)

        assertEquals(meshA, AppleMusicMeshCache.get(imgA, seed = 1, isLandscape = false))
        assertEquals(null, AppleMusicMeshCache.get(imgA, seed = 1, isLandscape = true))
        assertEquals(meshB, AppleMusicMeshCache.get(imgB, seed = 1, isLandscape = true))
    }

    @Test
    fun computeMeshDrawBoundsScalesIntoQuantizedLayerWithoutClippingBottom() {
        val fullW = 1080f
        val fullH = 2400f
        val q = quantizedAmbientSize(fullW.toInt(), fullH.toInt())
        val scaleYDown = q.height.toFloat() / fullH
        val seamY = 1152f
        val topHoldY = 460f

        val bounds = computeMeshDrawBounds(
            targetWidthPx = q.width.toFloat(),
            targetHeightPx = q.height.toFloat(),
            seamY = seamY * scaleYDown,
            topHoldY = topHoldY * scaleYDown,
        )

        assertEquals(q.width, bounds.width)
        assertEquals(q.height, bounds.height)
        assertTrue(bounds.seam in 1 until bounds.height)
        assertTrue(bounds.topHold in 1 until bounds.seam)
        assertEquals(bounds.height - bounds.seam, bounds.bottomHeight)
    }
}