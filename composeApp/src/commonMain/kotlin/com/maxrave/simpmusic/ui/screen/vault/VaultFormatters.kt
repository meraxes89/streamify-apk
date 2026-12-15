package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.streamify.vault.api.MediaCategory
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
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

private val vaultMonthNames =
    listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "12 Mar 2026" for an epoch-ms timestamp (inspector Created/Modified/Trashed rows). */
internal fun formatVaultDate(
    epochMs: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): String {
    val date = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone)
    return "${date.dayOfMonth} ${vaultMonthNames[date.month.number - 1]} ${date.year}"
}

/** Coarse relative age ("today" / "1d ago" / "12d ago") for trash timestamps. */
internal fun relativeVaultAge(
    epochMs: Long,
    nowMs: Long,
): String {
    val days = ((nowMs - epochMs) / 86_400_000L).toInt()
    return when {
        days <= 0 -> "today"
        days == 1 -> "1d ago"
        else -> "${days}d ago"
    }
}

/** Title with the first case-insensitive query match bolded (search result rows). */
internal fun highlightVaultMatch(
    name: String,
    query: String,
): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) return AnnotatedString(name)
    val start = name.indexOf(needle, ignoreCase = true)
    if (start < 0) return AnnotatedString(name)
    return buildAnnotatedString {
        append(name.substring(0, start))
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
            append(name.substring(start, start + needle.length))
        }
        append(name.substring(start + needle.length))
    }
}

/**
 * Folder icon tint clamped for contrast (#642): user-picked hexes (e.g. pale yellow at 16%
 * alpha fill) can fail 3:1 against the surface. Very light colors darken, very dark lighten;
 * mid-luminance picks keep the user's color untouched.
 */
internal fun vaultFolderIconTint(
    colorHex: String?,
    fallback: Color,
): Color {
    val color = parseVaultColorHex(colorHex, fallback)
    val luminance = color.luminance()
    return when {
        luminance > 0.65f -> {
            Color(color.red * 0.7f, color.green * 0.7f, color.blue * 0.7f, color.alpha)
        }
        luminance < 0.18f -> {
            Color(
                color.red + (1f - color.red) * 0.35f,
                color.green + (1f - color.green) * 0.35f,
                color.blue + (1f - color.blue) * 0.35f,
                color.alpha,
            )
        }
        else -> {
            color
        }
    }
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