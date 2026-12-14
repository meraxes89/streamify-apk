package com.streamify.vault.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.streamify.vault.spi.PlatformThumbnailGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Generates compact `~20 KB` WebP thumbnails on Android for images and videos.
 */
class AndroidThumbnailGenerator(
    private val context: Context? = null,
) : PlatformThumbnailGenerator {
    override val isSupported: Boolean = true

    override suspend fun generateThumbnailBytes(
        localPath: String,
        mimeType: String,
    ): ByteArray? =
        withContext(Dispatchers.Default) {
            runCatching {
                val bitmap =
                    when {
                        mimeType.startsWith("image/") -> decodeScaledImage(localPath)
                        mimeType.startsWith("video/") -> decodeVideoFrame(localPath)
                        else -> null
                    } ?: return@withContext null

                try {
                    compressToWebpUnderCap(bitmap)
                } finally {
                    bitmap.recycle()
                }
            }.getOrNull()
        }

    private fun decodeScaledImage(path: String): Bitmap? {
        if (path.startsWith("content://")) {
            val ctx = context ?: return null
            val uri = Uri.parse(path)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, bounds)
            } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > MAX_DIM_PX * 2 || bounds.outHeight / sample > MAX_DIM_PX * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded =
                ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, opts)
                } ?: return null
            return scaleDownIfNeeded(decoded)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > MAX_DIM_PX * 2 || bounds.outHeight / sample > MAX_DIM_PX * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(path, opts) ?: return null
        return scaleDownIfNeeded(decoded)
    }

    private fun decodeVideoFrame(path: String): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (path.startsWith("content://")) {
                val ctx = context ?: return null
                retriever.setDataSource(ctx, Uri.parse(path))
            } else {
                retriever.setDataSource(path)
            }
            val raw =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_DIM_PX, MAX_DIM_PX)
                } else {
                    retriever.frameAtTime
                } ?: return null
            scaleDownIfNeeded(raw)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaleDownIfNeeded(src: Bitmap): Bitmap {
        val largest = max(src.width, src.height)
        if (largest <= MAX_DIM_PX) return src
        val ratio = MAX_DIM_PX.toFloat() / largest.toFloat()
        val dstW = (src.width * ratio).toInt().coerceAtLeast(1)
        val dstH = (src.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, dstW, dstH, true)
        if (scaled !== src) src.recycle()
        return scaled
    }

    @Suppress("DEPRECATION")
    private fun compressToWebpUnderCap(bitmap: Bitmap): ByteArray {
        val format =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
        var quality = 78
        while (quality >= 30) {
            val out = ByteArrayOutputStream()
            bitmap.compress(format, quality, out)
            val bytes = out.toByteArray()
            if (bytes.size <= TARGET_MAX_BYTES || quality == 30) {
                return bytes
            }
            quality -= 12
        }
        return ByteArray(0)
    }

    companion object {
        private const val MAX_DIM_PX = 320
        private const val TARGET_MAX_BYTES = 24 * 1024
    }
}