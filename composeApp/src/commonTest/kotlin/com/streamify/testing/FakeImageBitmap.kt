package com.streamify.testing

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces

/**
 * Pixel-less [ImageBitmap] double for logic that only branches on size and
 * identity (handoff publish gates, mesh-cache keys — #615).
 *
 * The real `ImageBitmap(w, h)` factory allocates through
 * `android.graphics.Bitmap.createBitmap` on the Android actual, which is a
 * throwing stub ("not mocked") under `:composeApp:testAndroidHostTest`, so
 * size/identity logic could not run on the Android lane at all. This fake
 * touches no platform graphics: its size is exactly what the test asks for,
 * every pixel reads back as transparent black, and equality is identity —
 * the same contract the real bitmaps expose to the logic under test.
 * Pixel-dependent assertions belong on the `jvmTest` (Skia) lane instead.
 */
class FakeImageBitmap(
    override val width: Int,
    override val height: Int,
) : ImageBitmap {
    override val colorSpace: ColorSpace = ColorSpaces.Srgb
    override val hasAlpha: Boolean = true
    override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888

    override fun readPixels(
        buffer: IntArray,
        startX: Int,
        startY: Int,
        width: Int,
        height: Int,
        bufferOffset: Int,
        stride: Int,
    ) {
        for (row in 0 until height) {
            val rowStart = bufferOffset + row * stride
            buffer.fill(0, rowStart, rowStart + width)
        }
    }

    override fun prepareToDraw() = Unit
}
