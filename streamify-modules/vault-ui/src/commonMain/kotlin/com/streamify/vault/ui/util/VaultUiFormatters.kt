package com.streamify.vault.ui.util

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultUiSection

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

/** Placeholder glyph until real vector icons land in phase 2 (module has no icon-font dep yet). */
fun vaultSectionGlyph(section: VaultUiSection): String =
    when (section) {
        VaultUiSection.FILES -> "⌂"
        VaultUiSection.RECENT -> "↺"
        VaultUiSection.STARRED -> "★"
        VaultUiSection.OFFLINE_READY -> "↓"
        VaultUiSection.TRASH -> "✕"
    }