package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.ui.graphics.Color
import com.streamify.vault.api.MediaCategory
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal fun formatVaultBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1_024L -> {
            "$safe B"
        }
        safe < 1_048_576L -> {
            "${safe / 1_024L} KB"
        }
        safe < 1_073_741_824L -> {
            val tenths = (safe * 10L) / 1_048_576L
            "${tenths / 10L}.${tenths % 10L} MB"
        }
        else -> {
            val hundredths = (safe * 100L) / 1_073_741_824L
            "${hundredths / 100L}.${(hundredths % 100L).toString().padStart(2, '0')} GB"
        }
    }
}

/** Local wall-clock "HH:mm" for a sync timestamp; home-grown padding avoids locale-format DSL here. */
internal fun formatVaultSyncTime(epochMs: Long): String {
    val local = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(TimeZone.currentSystemDefault())
    val hour = local.hour.toString().padStart(2, '0')
    val minute = local.minute.toString().padStart(2, '0')
    return "$hour:$minute"
}

internal fun categoryDisplayName(category: MediaCategory): String =
    when (category) {
        MediaCategory.VIDEO -> "Video"
        MediaCategory.AUDIO -> "Audio"
        MediaCategory.IMAGE -> "Images"
        MediaCategory.DOCUMENT -> "Docs"
        MediaCategory.ARCHIVE -> "Archives"
        MediaCategory.OTHER -> "Other"
    }

internal fun parseVaultColorHex(
    hex: String?,
    fallback: Color,
): Color {
    if (hex.isNullOrBlank()) return fallback
    val clean = hex.trim().removePrefix("#")
    return runCatching {
        when (clean.length) {
            6 -> Color(("FF$clean").toLong(16))
            8 -> Color(clean.toLong(16))
            else -> fallback
        }
    }.getOrDefault(fallback)
}