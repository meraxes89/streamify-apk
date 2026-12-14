package com.streamify.vault.platform

import com.streamify.vault.spi.PlatformThumbnailGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Image
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max

/**
 * Generates compact `~20 KB` scaled preview thumbnails for images on Desktop JVM.
 */
class DesktopThumbnailGenerator : PlatformThumbnailGenerator {
    override val isSupported: Boolean = true

    override suspend fun generateThumbnailBytes(
        localPath: String,
        mimeType: String,
    ): ByteArray? =
        withContext(Dispatchers.IO) {
            if (!mimeType.startsWith("image/")) return@withContext null
            runCatching {
                val src = ImageIO.read(File(localPath)) ?: return@withContext null
                val largest = max(src.width, src.height).coerceAtLeast(1)
                val scaled =
                    if (largest <= MAX_DIM_PX) {
                        src
                    } else {
                        val ratio = MAX_DIM_PX.toDouble() / largest.toDouble()
                        val w = (src.width * ratio).toInt().coerceAtLeast(1)
                        val h = (src.height * ratio).toInt().coerceAtLeast(1)
                        val tmp = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                        val g = tmp.createGraphics()
                        g.drawImage(src.getScaledInstance(w, h, Image.SCALE_SMOOTH), 0, 0, null)
                        g.dispose()
                        tmp
                    }
                compressJpegUnderCap(scaled)
            }.getOrNull()
        }

    private fun compressJpegUnderCap(image: BufferedImage): ByteArray {
        val rgb =
            if (image.type == BufferedImage.TYPE_INT_RGB) {
                image
            } else {
                BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).also { dst ->
                    val g = dst.createGraphics()
                    g.drawImage(image, 0, 0, null)
                    g.dispose()
                }
            }
        val writer = ImageIO.getImageWritersByFormatName("jpg").asSequence().firstOrNull()
        if (writer == null) {
            return ByteArrayOutputStream().also { ImageIO.write(rgb, "jpg", it) }.toByteArray()
        }
        try {
            var quality = 0.78f
            while (quality >= 0.35f) {
                val baos = ByteArrayOutputStream()
                val ios = ImageIO.createImageOutputStream(baos)
                writer.output = ios
                val param =
                    writer.defaultWriteParam.apply {
                        compressionMode = ImageWriteParam.MODE_EXPLICIT
                        compressionQuality = quality
                    }
                writer.write(null, IIOImage(rgb, null, null), param)
                ios.close()
                val bytes = baos.toByteArray()
                if (bytes.size <= TARGET_MAX_BYTES || quality <= 0.36f) {
                    return bytes
                }
                quality -= 0.14f
            }
            return ByteArray(0)
        } finally {
            writer.dispose()
        }
    }

    companion object {
        private const val MAX_DIM_PX = 320
        private const val TARGET_MAX_BYTES = 24 * 1024
    }
}