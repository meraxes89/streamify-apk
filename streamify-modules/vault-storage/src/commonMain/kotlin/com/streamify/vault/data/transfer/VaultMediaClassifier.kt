package com.streamify.vault.data.transfer

import com.streamify.vault.api.MediaCategory

internal object VaultMediaClassifier {
    data class Classification(
        val mimeType: String,
        val category: MediaCategory,
    )

    fun classifyFileName(name: String): Classification {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> Classification("video/mp4", MediaCategory.VIDEO)
            "mkv" -> Classification("video/x-matroska", MediaCategory.VIDEO)
            "webm" -> Classification("video/webm", MediaCategory.VIDEO)
            "mov" -> Classification("video/quicktime", MediaCategory.VIDEO)
            "avi" -> Classification("video/x-msvideo", MediaCategory.VIDEO)

            "mp3" -> Classification("audio/mpeg", MediaCategory.AUDIO)
            "flac" -> Classification("audio/flac", MediaCategory.AUDIO)
            "m4a", "aac" -> Classification("audio/mp4", MediaCategory.AUDIO)
            "ogg", "opus" -> Classification("audio/ogg", MediaCategory.AUDIO)
            "wav" -> Classification("audio/wav", MediaCategory.AUDIO)

            "jpg", "jpeg" -> Classification("image/jpeg", MediaCategory.IMAGE)
            "png" -> Classification("image/png", MediaCategory.IMAGE)
            "webp" -> Classification("image/webp", MediaCategory.IMAGE)
            "gif" -> Classification("image/gif", MediaCategory.IMAGE)
            "heic" -> Classification("image/heic", MediaCategory.IMAGE)
            "bmp" -> Classification("image/bmp", MediaCategory.IMAGE)

            "pdf" -> Classification("application/pdf", MediaCategory.DOCUMENT)
            "txt", "lrc", "srt", "vtt", "log" -> Classification("text/plain", MediaCategory.DOCUMENT)
            "md" -> Classification("text/markdown", MediaCategory.DOCUMENT)
            "json" -> Classification("application/json", MediaCategory.DOCUMENT)
            "csv" -> Classification("text/csv", MediaCategory.DOCUMENT)
            "epub" -> Classification("application/epub+zip", MediaCategory.DOCUMENT)
            "doc", "docx" -> Classification("application/msword", MediaCategory.DOCUMENT)

            "zip" -> Classification("application/zip", MediaCategory.ARCHIVE)
            "tar" -> Classification("application/x-tar", MediaCategory.ARCHIVE)
            "gz", "tgz" -> Classification("application/gzip", MediaCategory.ARCHIVE)
            "7z" -> Classification("application/x-7z-compressed", MediaCategory.ARCHIVE)
            "rar" -> Classification("application/vnd.rar", MediaCategory.ARCHIVE)
            "apk" -> Classification("application/vnd.android.package-archive", MediaCategory.ARCHIVE)

            else -> Classification("application/octet-stream", MediaCategory.OTHER)
        }
    }
}