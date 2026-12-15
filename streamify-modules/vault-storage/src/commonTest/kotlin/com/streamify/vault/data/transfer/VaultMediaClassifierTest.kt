package com.streamify.vault.data.transfer

import com.streamify.vault.api.MediaCategory
import kotlin.test.Test
import kotlin.test.assertEquals

class VaultMediaClassifierTest {
    @Test
    fun officeAndOpenDocumentExtensionsClassifyAsDocuments() {
        assertEquals(MediaCategory.DOCUMENT, VaultMediaClassifier.classify("report.xlsx").category)
        assertEquals(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            VaultMediaClassifier.classify("report.xlsx").mimeType,
        )
        assertEquals(MediaCategory.DOCUMENT, VaultMediaClassifier.classify("slides.ppt").category)
        assertEquals(MediaCategory.DOCUMENT, VaultMediaClassifier.classify("notes.odt").category)
        assertEquals(MediaCategory.DOCUMENT, VaultMediaClassifier.classify("sheet.ods").category)
        assertEquals(MediaCategory.DOCUMENT, VaultMediaClassifier.classify("memo.rtf").category)
    }

    @Test
    fun docxUsesOpenXmlMimeNotLegacyMsword() {
        val result = VaultMediaClassifier.classify("letter.docx")

        assertEquals(MediaCategory.DOCUMENT, result.category)
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            result.mimeType,
        )
        assertEquals("application/msword", VaultMediaClassifier.classify("letter.doc").mimeType)
    }

    @Test
    fun extendedMediaExtensionsClassify() {
        assertEquals(MediaCategory.IMAGE, VaultMediaClassifier.classify("icon.svg").category)
        assertEquals("image/svg+xml", VaultMediaClassifier.classify("icon.svg").mimeType)
        assertEquals(MediaCategory.IMAGE, VaultMediaClassifier.classify("photo.avif").category)
        assertEquals(MediaCategory.IMAGE, VaultMediaClassifier.classify("scan.tiff").category)
        assertEquals(MediaCategory.VIDEO, VaultMediaClassifier.classify("capture.ts").category)
        assertEquals("video/mp2t", VaultMediaClassifier.classify("capture.mts").mimeType)
        assertEquals(MediaCategory.VIDEO, VaultMediaClassifier.classify("clip.3gp").category)
        assertEquals(MediaCategory.VIDEO, VaultMediaClassifier.classify("old.wmv").category)
        assertEquals(MediaCategory.AUDIO, VaultMediaClassifier.classify("take.aiff").category)
    }

    @Test
    fun extendedArchiveExtensionsClassify() {
        assertEquals(MediaCategory.ARCHIVE, VaultMediaClassifier.classify("dump.bz2").category)
        assertEquals("application/x-bzip2", VaultMediaClassifier.classify("dump.bz2").mimeType)
        assertEquals(MediaCategory.ARCHIVE, VaultMediaClassifier.classify("bundle.zst").category)
        assertEquals(MediaCategory.ARCHIVE, VaultMediaClassifier.classify("disk.iso").category)
        assertEquals(MediaCategory.ARCHIVE, VaultMediaClassifier.classify("app.dmg").category)
    }

    @Test
    fun explicitMimeWinsOverExtensionExceptOctetStream() {
        // Explicit image mime on an unknown extension still classifies as image.
        val svg = VaultMediaClassifier.classify("blob.bin", "image/svg+xml")
        assertEquals(MediaCategory.IMAGE, svg.category)
        assertEquals("image/svg+xml", svg.mimeType)

        // OpenXML spreadsheet mime contains "document" -> DOCUMENT even extensionless.
        val sheet =
            VaultMediaClassifier.classify(
                "report",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            )
        assertEquals(MediaCategory.DOCUMENT, sheet.category)

        // application/octet-stream is ignored; the extension table decides.
        val song = VaultMediaClassifier.classify("song.mp3", "application/octet-stream")
        assertEquals(MediaCategory.AUDIO, song.category)
        assertEquals("audio/mpeg", song.mimeType)
    }

    @Test
    fun unknownAndExtensionlessFallBackToOther() {
        val unknown = VaultMediaClassifier.classify("mystery.xyz")
        assertEquals(MediaCategory.OTHER, unknown.category)
        assertEquals("application/octet-stream", unknown.mimeType)
        assertEquals(MediaCategory.OTHER, VaultMediaClassifier.classify("LICENSE").category)
    }
}