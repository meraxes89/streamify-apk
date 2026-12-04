package com.maxrave.simpmusic.expect.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import coil3.toBitmap
import com.maxrave.simpmusic.extension.toResizedBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

actual fun ImageBitmap.toByteArray(): ByteArray? {
    val image = Image.makeFromBitmap(this.asSkiaBitmap())
    val bytesArray =
        image.encodeToData(EncodedImageFormat.JPEG, 100)?.bytes
    return bytesArray
}

actual fun ImageBitmap.toPngByteArray(): ByteArray? {
    val image = Image.makeFromBitmap(this.asSkiaBitmap())
    return image.encodeToData(EncodedImageFormat.PNG)?.bytes
}

actual fun coil3.Image.toImageBitmap(): ImageBitmap =
    this.toBitmap().asComposeImageBitmap()

// Skia bitmaps live in memory and can always be read, so a plain resize is enough here.
actual fun ImageBitmap.toReadableBitmap(
    width: Int,
    height: Int,
): ImageBitmap = toResizedBitmap(width, height)

actual fun argbPixelsToImageBitmap(
    pixels: IntArray,
    width: Int,
    height: Int,
): ImageBitmap {
    val bmp = org.jetbrains.skia.Bitmap()
    bmp.allocPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL))
    val bytes = ByteArray(pixels.size * 4)
    for (i in pixels.indices) {
        val c = pixels[i]
        val o = i * 4
        bytes[o] = (c and 0xFF).toByte()
        bytes[o + 1] = ((c ushr 8) and 0xFF).toByte()
        bytes[o + 2] = ((c ushr 16) and 0xFF).toByte()
        bytes[o + 3] = ((c ushr 24) and 0xFF).toByte()
    }
    bmp.installPixels(bytes)
    return bmp.asComposeImageBitmap()
}
