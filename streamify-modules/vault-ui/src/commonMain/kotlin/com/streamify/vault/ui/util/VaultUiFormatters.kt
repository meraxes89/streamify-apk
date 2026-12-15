package com.streamify.vault.ui.util

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultUiSection
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

/** Mirrors composeApp's formatVaultBytes rounding (integer tenths/hundredths, no locale DSL). */
fun formatVaultUiBytes(bytes: Long): String {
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

fun vaultCategoryLabel(category: MediaCategory): String =
    when (category) {
        MediaCategory.VIDEO -> "Video"
        MediaCategory.AUDIO -> "Audio"
        MediaCategory.IMAGE -> "Images"
        MediaCategory.DOCUMENT -> "Docs"
        MediaCategory.ARCHIVE -> "Archives"
        MediaCategory.OTHER -> "Other"
    }

/** Short chip label for a category (VIDEO→"Video" already short; kept distinct for FILES crumb). */
fun vaultSectionLabel(section: VaultUiSection): String =
    when (section) {
        VaultUiSection.FILES -> "My Vault"
        VaultUiSection.RECENT -> "Recent"
        VaultUiSection.STARRED -> "Starred"
        VaultUiSection.OFFLINE_READY -> "Offline Ready"
        VaultUiSection.TRASH -> "Trash"
    }

/** "18 Jul 2026" from epoch ms; "—" for unset timestamps. */
fun formatVaultUiDate(epochMs: Long): String {
    if (epochMs <= 0L) return "—"
    val local =
        kotlinx.datetime.Instant
            .fromEpochMilliseconds(epochMs)
            .toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault())
    val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    return "${local.dayOfMonth} ${months[local.month.number - 1]} ${local.year}"
}

/** Placeholder glyph until real vector icons land in phase 2 (module has no icon-font dep yet). */
fun vaultSectionGlyph(section: VaultUiSection): String =
    when (section) {
        VaultUiSection.FILES -> "⌂"
        VaultUiSection.RECENT -> "↺"
        VaultUiSection.STARRED -> "★"
        VaultUiSection.OFFLINE_READY -> "↓"
        VaultUiSection.TRASH -> "✕"
    }

/**
 * Basename-sanitizes a server-metadata file name for use as a save-dialog
 * prefill: strips path separators and control chars, caps length. The user
 * still confirms the dialog, so this is defense-in-depth, not a boundary.
 */
fun sanitizeVaultExportFileName(name: String): String {
    val clean =
        name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .map { char -> if (char.isISOControl()) '_' else char }
            .joinToString("")
            .trim()
            .take(128)
    return clean.takeIf { it.isNotBlank() } ?: "vault_export"
}

/** Falls back to octet-stream unless [mime] is a well-formed `token/token`. */
fun sanitizeVaultExportMimeType(mime: String?): String {
    val normalized = mime?.trim()?.lowercase()
    val token = "[a-z0-9.+\\-]+"
    return if (normalized != null && Regex("$token/$token").matches(normalized)) {
        normalized
    } else {
        "application/octet-stream"
    }
}