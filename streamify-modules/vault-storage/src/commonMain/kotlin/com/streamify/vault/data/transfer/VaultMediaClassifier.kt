package com.streamify.vault.data.transfer

import com.streamify.vault.api.MediaCategory

internal object VaultMediaClassifier {
    data class Classification(
        val mimeType: String,
        val category: MediaCategory,
    )

    fun classify(
        name: String,
        explicitMimeType: String? = null,
    ): Classification {
        val fromName = classifyFileName(name)
        val normalizedExplicit = explicitMimeType?.trim()?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
        if (normalizedExplicit == null) return fromName

        val resolvedCategory =
            when {
                normalizedExplicit.startsWith("video/", ignoreCase = true) -> MediaCategory.VIDEO
                normalizedExplicit.startsWith("audio/", ignoreCase = true) -> MediaCategory.AUDIO
                normalizedExplicit.startsWith("image/", ignoreCase = true) -> MediaCategory.IMAGE
                normalizedExplicit.startsWith("text/", ignoreCase = true) ||
                    normalizedExplicit == "application/pdf" ||
                    normalizedExplicit == "application/json" ||
                    normalizedExplicit.contains("document", ignoreCase = true) ||
                    normalizedExplicit.contains("epub", ignoreCase = true) -> MediaCategory.DOCUMENT
                normalizedExplicit == "application/zip" ||
                    normalizedExplicit.contains("tar", ignoreCase = true) ||
                    normalizedExplicit.contains("gzip", ignoreCase = true) ||
                    normalizedExplicit.contains("bzip", ignoreCase = true) ||
                    normalizedExplicit.contains("zstd", ignoreCase = true) ||
                    normalizedExplicit.contains("7z", ignoreCase = true) ||
                    normalizedExplicit.contains("rar", ignoreCase = true) ||
                    normalizedExplicit.contains("iso9660", ignoreCase = true) ||
                    normalizedExplicit.contains("diskimage", ignoreCase = true) ||
                    normalizedExplicit.contains("android.package-archive", ignoreCase = true) -> MediaCategory.ARCHIVE
                else -> fromName.category
            }
        return Classification(
            mimeType = normalizedExplicit,
            category = resolvedCategory,
        )
    }

    fun classifyFileName(name: String): Classification {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> Classification("video/mp4", MediaCategory.VIDEO)
            "mkv" -> Classification("video/x-matroska", MediaCategory.VIDEO)
            "webm" -> Classification("video/webm", MediaCategory.VIDEO)
            "mov" -> Classification("video/quicktime", MediaCategory.VIDEO)
            "avi" -> Classification("video/x-msvideo", MediaCategory.VIDEO)
            "wmv" -> Classification("video/x-ms-wmv", MediaCategory.VIDEO)
            "flv" -> Classification("video/x-flv", MediaCategory.VIDEO)
            "ts", "mts", "m2ts" -> Classification("video/mp2t", MediaCategory.VIDEO)
            "mpg", "mpeg" -> Classification("video/mpeg", MediaCategory.VIDEO)
            "3gp", "3gpp" -> Classification("video/3gpp", MediaCategory.VIDEO)
            "rmvb" -> Classification("video/vnd.rn-realvideo", MediaCategory.VIDEO)

            "mp3" -> Classification("audio/mpeg", MediaCategory.AUDIO)
            "flac" -> Classification("audio/flac", MediaCategory.AUDIO)
            "m4a", "aac", "m4p" -> Classification("audio/mp4", MediaCategory.AUDIO)
            "ogg", "opus" -> Classification("audio/ogg", MediaCategory.AUDIO)
            "wav" -> Classification("audio/wav", MediaCategory.AUDIO)
            "aiff", "aif" -> Classification("audio/x-aiff", MediaCategory.AUDIO)
            "caf" -> Classification("audio/x-caf", MediaCategory.AUDIO)

            "jpg", "jpeg" -> Classification("image/jpeg", MediaCategory.IMAGE)
            "png" -> Classification("image/png", MediaCategory.IMAGE)
            "webp" -> Classification("image/webp", MediaCategory.IMAGE)
            "gif" -> Classification("image/gif", MediaCategory.IMAGE)
            "heic" -> Classification("image/heic", MediaCategory.IMAGE)
            "bmp" -> Classification("image/bmp", MediaCategory.IMAGE)
            "svg" -> Classification("image/svg+xml", MediaCategory.IMAGE)
            "avif" -> Classification("image/avif", MediaCategory.IMAGE)
            "tif", "tiff" -> Classification("image/tiff", MediaCategory.IMAGE)
            "ico" -> Classification("image/x-icon", MediaCategory.IMAGE)

            "pdf" -> Classification("application/pdf", MediaCategory.DOCUMENT)
            "txt", "lrc", "srt", "vtt", "log" -> Classification("text/plain", MediaCategory.DOCUMENT)
            "md" -> Classification("text/markdown", MediaCategory.DOCUMENT)
            "json" -> Classification("application/json", MediaCategory.DOCUMENT)
            "csv" -> Classification("text/csv", MediaCategory.DOCUMENT)
            "epub" -> Classification("application/epub+zip", MediaCategory.DOCUMENT)
            "doc" -> Classification("application/msword", MediaCategory.DOCUMENT)
            "docx" -> Classification("application/vnd.openxmlformats-officedocument.wordprocessingml.document", MediaCategory.DOCUMENT)
            "xls" -> Classification("application/vnd.ms-excel", MediaCategory.DOCUMENT)
            "xlsx" -> Classification("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", MediaCategory.DOCUMENT)
            "ppt" -> Classification("application/vnd.ms-powerpoint", MediaCategory.DOCUMENT)
            "pptx" -> Classification("application/vnd.openxmlformats-officedocument.presentationml.presentation", MediaCategory.DOCUMENT)
            "rtf" -> Classification("application/rtf", MediaCategory.DOCUMENT)
            "odt" -> Classification("application/vnd.oasis.opendocument.text", MediaCategory.DOCUMENT)
            "ods" -> Classification("application/vnd.oasis.opendocument.spreadsheet", MediaCategory.DOCUMENT)
            "odp" -> Classification("application/vnd.oasis.opendocument.presentation", MediaCategory.DOCUMENT)

            "zip" -> Classification("application/zip", MediaCategory.ARCHIVE)
            "tar" -> Classification("application/x-tar", MediaCategory.ARCHIVE)
            "gz", "tgz" -> Classification("application/gzip", MediaCategory.ARCHIVE)
            "bz2" -> Classification("application/x-bzip2", MediaCategory.ARCHIVE)
            "xz" -> Classification("application/x-xz", MediaCategory.ARCHIVE)
            "zst" -> Classification("application/zstd", MediaCategory.ARCHIVE)
            "7z" -> Classification("application/x-7z-compressed", MediaCategory.ARCHIVE)
            "rar" -> Classification("application/vnd.rar", MediaCategory.ARCHIVE)
            "iso" -> Classification("application/x-iso9660-image", MediaCategory.ARCHIVE)
            "dmg" -> Classification("application/x-apple-diskimage", MediaCategory.ARCHIVE)
            "jar" -> Classification("application/java-archive", MediaCategory.ARCHIVE)
            "cab" -> Classification("application/vnd.ms-cab-compressed", MediaCategory.ARCHIVE)
            "apk" -> Classification("application/vnd.android.package-archive", MediaCategory.ARCHIVE)

            else -> Classification("application/octet-stream", MediaCategory.OTHER)
        }
    }
}