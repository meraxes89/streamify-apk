package com.streamify.vault.ui.util

import kotlin.test.Test
import kotlin.test.assertEquals

class VaultExportSanitizeTest {
    @Test
    fun fileNameStripsPathsAndControls() {
        assertEquals("clip.mp4", sanitizeVaultExportFileName("/sdcard/Download/clip.mp4"))
        assertEquals("clip.mp4", sanitizeVaultExportFileName("C:\\Users\\x\\clip.mp4"))
        assertEquals("a_b.txt", sanitizeVaultExportFileName("a\u0001b.txt"))
    }

    @Test
    fun fileNameFallsBackWhenBlank() {
        assertEquals("vault_export", sanitizeVaultExportFileName(""))
        assertEquals("vault_export", sanitizeVaultExportFileName("   "))
        assertEquals("vault_export", sanitizeVaultExportFileName("/"))
    }

    @Test
    fun fileNameCapsLength() {
        val name = "x".repeat(200) + ".mp4"
        assertEquals(128, sanitizeVaultExportFileName(name).length)
    }

    @Test
    fun mimeTypeKeepsWellFormedTokens() {
        assertEquals("video/mp4", sanitizeVaultExportMimeType("video/mp4"))
        assertEquals("application/vnd.x-zip", sanitizeVaultExportMimeType(" Application/VND.X-Zip "))
    }

    @Test
    fun mimeTypeFallsBackForMalformed() {
        assertEquals("application/octet-stream", sanitizeVaultExportMimeType(null))
        assertEquals("application/octet-stream", sanitizeVaultExportMimeType(""))
        assertEquals("application/octet-stream", sanitizeVaultExportMimeType("not a mime"))
        assertEquals("application/octet-stream", sanitizeVaultExportMimeType("video/"))
    }
}