package com.streamify.vault.spi

/**
 * Generates compact `<= 20 KB` preview thumbnails locally from images/videos before upload
 * so encrypted thumbnails can be packed alongside small files in Packfile Arena.
 */
interface PlatformThumbnailGenerator {
    val isSupported: Boolean

    suspend fun generateThumbnailBytes(
        localPath: String,
        mimeType: String,
    ): ByteArray?
}